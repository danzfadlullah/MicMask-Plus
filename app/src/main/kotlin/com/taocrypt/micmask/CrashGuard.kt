package com.taocrypt.micmask

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Startup crash guard (2.1.1-alpha.17):
 *  - Boot marker: MainActivity.onCreate writes crash/boot (with pid), deleted 5 seconds after the first frame is drawn; if it is still there at the next launch, the previous run exited during startup.
 *    On API 30+ ApplicationExitInfo cross-checks that pid's exit reason (CRASH / CRASH_NATIVE / ANR / self-exit with status != 0,
 *    the latter being how a Go runtime panic exits); user swipes and system cleanup do not count. API 26-29 has no exit reasons, so a remaining marker alone counts.
 *  - 2 consecutive startup crashes -> auto safe mode this launch; alternatively pick "Start in safe mode" from the crash prompt / home-screen long-press shortcut (crash/safe_once, one-shot).
 *    Safe mode: do not auto-start the Tailscale plugin, do not restore the floating window, audio sender does not auto-connect / receive.
 *  - Uncaught Java exceptions: synchronously write a crash report. Native crashes / ANR / abnormal exits: at the next launch (or in the :crash process) take the reason from ApplicationExitInfo plus a
 *    tombstone / traces summary (getTraceInputStream), and write a crash report together with the recent log tail.
 *  - Crash reports in three places: files/crash/ (for in-app export), Android/data/<package>/files/crash/ (no permission needed),
 *    Downloads/MicMask/crash-*.txt (API 29+ via MediaStore, no permission needed, visible to any file manager).
 *  - Component markers [enter] / [leave]: synchronously write crash/comp-<name> before high-risk steps such as plugin loading, deleted on completion; if the process dies in between, the next launch knows which one it was.
 *
 * Only the Android framework and java.* are used here, with no engine / injection / plugin / Compose access, so both the main process and the :crash process can call it safely.
 */
object CrashGuard {
    const val COMP_TAILSCALE = "tailscale"

    /** Whether this process is in safe mode (decided by the main process in MainActivity.onCreate) */
    @Volatile var safeMode = false; private set
    /** Safe mode was entered automatically because of 2 consecutive startup crashes */
    @Volatile var autoSafe = false; private set
    @Volatile private var decided = false
    @Volatile private var appCtx: Context? = null

    private val tsName = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    private fun now(fmt: String = "yyyy-MM-dd HH:mm:ss") = SimpleDateFormat(fmt, Locale.US).format(Date())

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, "crash").apply { mkdirs() }
    private fun f(ctx: Context, n: String) = File(dir(ctx), n)
    private fun write(file: File, s: String) = runCatching {
        java.io.FileOutputStream(file).use { o -> o.write(s.toByteArray(Charsets.UTF_8)); o.fd.sync() }
    }
    private fun read(file: File): String? = runCatching { if (file.isFile) file.readText() else null }.getOrNull()

    // ------------------------------------------------------------ Main-process entry points

    /** Called first from MicMaskApp.onCreate (main process): installs the uncaught-exception handler and collects the previous exit (safe mode is decided in [onLaunch], not here) */
    fun onAppCreate(ctx: Context) {
        appCtx = ctx.applicationContext
        runCatching { installJavaHandler(ctx.applicationContext) }
        runCatching { collectExits(ctx.applicationContext) }
    }

    /**
     * Called first from MainActivity.onCreate (before setContent). Returns true = go to the crash prompt page first (:crash process); the caller should finish.
     * Also decides whether this process is in safe mode, and writes a fresh boot marker.
     */
    fun onLaunch(ctx: Context): Boolean = runCatching {
        val c = ctx.applicationContext
        val boot = f(c, "boot")
        // Main UI recreated in the same process (returning from the prompt page, recreation other than rotation): only top up the boot marker
        if (decided) { if (!boot.exists()) write(boot, "pid=${Process.myPid()} t=${System.currentTimeMillis()} ver=${verName(c)}"); return@runCatching false }
        decided = true
        val prev = read(boot)
        var streak = read(f(c, "streak"))?.trim()?.toIntOrNull() ?: 0
        val crashed = prev != null && prevBootCrashed(c, prev)
        streak = if (crashed) streak + 1 else 0
        write(f(c, "streak"), streak.toString())
        if (f(c, "safe_once").let { it.exists() && it.delete() }) safeMode = true
        if (streak >= 2) { safeMode = true; autoSafe = true }
        if (safeMode) L.w("Safe mode start: ${if (autoSafe) "auto-entered after $streak consecutive startup crashes" else "user selected"}; this time plugins will not auto-start, the floating window will not be restored, and audio link will not auto-connect")
        val prompt = crashed && !f(c, "prompted_${prev.hashCode()}").exists()
        if (prompt) {
            write(f(c, "prompted_${prev.hashCode()}"), "1")
            dir(c).listFiles()?.filter { it.name.startsWith("prompted_") && System.currentTimeMillis() - it.lastModified() > 7 * 86400_000L }?.forEach { it.delete() }
            write(f(c, "pending"), JSON(prev, streak))
            boot.delete()          // Going to the prompt page is not a crash; do not let the next launch misjudge it
            return@runCatching true
        }
        write(boot, "pid=${Process.myPid()} t=${System.currentTimeMillis()} ver=${verName(c)}")
        false
    }.getOrDefault(false)

    private fun JSON(prev: String, streak: Int) = org.json.JSONObject().put("boot", prev).put("streak", streak).put("autoSafe", autoSafe).toString()

    /** Called after the first frame is drawn: delete the boot marker after 5 seconds (background init such as plugins often crashes after the first frame, so leave a margin) */
    fun onFirstFrame(ctx: Context) {
        val c = ctx.applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { f(c, "boot").delete(); write(f(c, "streak"), "0") }
        }, 5000)
    }

    /** "Start in safe mode" chosen on the prompt page, or via shortcut: use safe mode once at the next main-process onLaunch */
    fun requestSafeOnce(ctx: Context) { write(f(ctx, "safe_once"), now()) }
    fun pending(ctx: Context): org.json.JSONObject? = read(f(ctx, "pending"))?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
    fun clearPending(ctx: Context) { f(ctx, "pending").delete() }

    private fun prevBootCrashed(c: Context, prev: String): Boolean {
        val pid = Regex("pid=(\\d+)").find(prev)?.groupValues?.get(1)?.toIntOrNull() ?: return true
        if (Build.VERSION.SDK_INT < 30) return true
        val am = c.getSystemService(ActivityManager::class.java) ?: return true
        val r = runCatching { am.getHistoricalProcessExitReasons(c.packageName, pid, 1).firstOrNull() }.getOrNull() ?: return true
        return isCrash(r.reason, r.status)
    }

    private fun isCrash(reason: Int, status: Int): Boolean = Build.VERSION.SDK_INT >= 30 && (reason == ApplicationExitInfo.REASON_CRASH ||
        reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR ||
        reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE ||
        (reason == ApplicationExitInfo.REASON_EXIT_SELF && status != 0))

    // ------------------------------------------------------------ Component markers

    /** Before a high-risk step (synchronously flushed): if the process dies before [leave], the next [diedIn] returns true */
    fun enter(ctx: Context, comp: String, what: String) { write(f(ctx, "comp-$comp"), "${now()} pid=${Process.myPid()} $what") }
    fun leave(ctx: Context, comp: String) { f(ctx, "comp-$comp").delete() }
    /** Last time the process died midway through a high-risk step in [comp] (returns the marker content and clears it) */
    fun diedIn(ctx: Context, comp: String): String? = f(ctx, "comp-$comp").let { m -> read(m)?.also { m.delete() } }

    // ------------------------------------------------------------ Java exceptions

    private fun installJavaHandler(c: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, ex ->
            runCatching {
                val sw = StringWriter(); ex.printStackTrace(PrintWriter(sw))
                val body = buildString {
                    append("Type: uncaught Java exception\nThread: ").append(th.name).append('\n')
                    append("Component: ").append(componentOf(sw.toString())).append('\n')
                    append("Summary: ").append(ex.javaClass.name).append(": ").append(ex.message ?: "").append('\n')
                    append("\n--- Stack trace ---\n").append(sw.toString().take(48_000))
                }
                write(f(c, "java-last.txt"), "${now()}\n$body")
                saveReport(c, "java", body)
            }
            prev?.uncaughtException(th, ex)
        }
    }

    // ------------------------------------------------------------ Exit reasons (native crash / ANR / abnormal exit)

    /** Write abnormal exits added since last seen as crash reports (called once at main-process launch and once when the :crash process opens; deduplicated by timestamp) */
    @Synchronized
    fun collectExits(c: Context): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = c.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val seenF = f(c, "seen_exit")
        val seen = read(seenF)?.trim()?.toLongOrNull() ?: (System.currentTimeMillis() - 3 * 86400_000L)
        val list = runCatching { am.getHistoricalProcessExitReasons(c.packageName, 0, 16) }.getOrDefault(emptyList())
            .filter { it.timestamp > seen }.sortedBy { it.timestamp }
        if (list.isEmpty()) return emptyList()
        write(seenF, list.maxOf { it.timestamp }.toString())
        val out = ArrayList<String>()
        for (r in list) {
            if (!isCrash(r.reason, r.status)) continue
            // The injection service (Shizuku shell) is not a process of this uid; only the app's own processes appear here (main / :ts / :crash)
            val trace = runCatching { r.traceInputStream?.use { readCapped(it, 2 shl 20) } }.getOrNull()
            val summary = when {
                trace == null -> ""
                r.reason == ApplicationExitInfo.REASON_ANR -> String(trace, Charsets.UTF_8).lineSequence().take(120).joinToString("\n")
                else -> tombstoneStrings(trace)
            }
            val javaLast = if (r.reason == ApplicationExitInfo.REASON_CRASH) read(f(c, "java-last.txt")) else null
            val comp = componentOf(summary + (javaLast ?: "") + (r.description ?: ""))
            val body = buildString {
                append("Type: ").append(exitName(r.reason)).append(if (r.reason == ApplicationExitInfo.REASON_EXIT_SELF) " (status=${r.status}; Go runtime panics and similar exit this way)" else "").append('\n')
                append("Process: ").append(r.processName).append(" pid=").append(r.pid).append('\n')
                append("Time: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(r.timestamp))).append('\n')
                append("Component: ").append(comp).append('\n')
                append("System description: ").append(r.description ?: "(none)").append('\n')
                append("status=").append(r.status).append(" importance=").append(r.importance).append(" pss=").append(r.pss / 1024).append("MB rss=").append(r.rss / 1024).append("MB\n")
                signalLine(summary)?.let { append("Signal: ").append(it).append('\n') }
                if (javaLast != null) append("\n--- Java exception (same run) ---\n").append(javaLast.take(24_000)).append('\n')
                if (summary.isNotEmpty()) append("\n--- ").append(if (r.reason == ApplicationExitInfo.REASON_ANR) "ANR traces (first 120 lines)" else "tombstone summary (readable strings)").append(" ---\n").append(summary).append('\n')
                else if (r.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) append("\n(The system did not provide a tombstone: Android 12 or lower, or disabled by the vendor)\n")
            }
            out += body
            // Java crashes already produced a report in the uncaught-exception handler (with the full stack); do not duplicate it here
            if (r.reason == ApplicationExitInfo.REASON_CRASH && javaLast != null) continue
            saveReport(c, if (r.reason == ApplicationExitInfo.REASON_ANR) "anr" else "native", body)
        }
        return out
    }

    private fun readCapped(ins: java.io.InputStream, max: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream(); val b = ByteArray(16384)
        while (o.size() < max) { val n = ins.read(b); if (n < 0) break; o.write(b, 0, n) }
        return o.toByteArray()
    }

    /** A tombstone is protobuf: without pulling in a parser library, extract readable strings (signal names, abort info, stack-frame function names / library paths), deduplicate preserving order, and take the first 160 */
    fun tombstoneStrings(b: ByteArray): String {
        val out = LinkedHashSet<String>(); val sb = StringBuilder()
        fun flush() { if (sb.length >= 5) out += sb.toString().trim(); sb.setLength(0) }
        var i = 0
        while (i < b.size && out.size < 400) {
            val x = b[i].toInt() and 0xff
            if (x in 0x20..0x7e) sb.append(x.toChar()) else flush()
            i++
        }
        flush()
        // Priority: signals / abort / this app's and plugins' libraries
        val pri = out.filter { s -> s.startsWith("SIG") || s.contains("abort", true) || s.contains("micmask") || s.contains("fatal", true) || s.contains("panic", true) || s.contains("Cause", true) }
        return (pri + out.filterNot { it in pri }).take(160).joinToString("\n")
    }

    private fun signalLine(s: String): String? = Regex("\\b(SIG[A-Z]{2,6})\\b").find(s)?.value?.let { sig ->
        val code = Regex("\\b((SEGV|BUS|ILL|FPE|SI|TRAP)_[A-Z_]+)\\b").find(s)?.value
        if (code != null) "$sig $code" else sig
    }

    /** Guess the component involved from stack / tombstone strings */
    fun componentOf(s: String): String = when {
        s.contains("libmicmask_tailscale") || s.contains("micmask.ts.") || s.contains("LinkTailscale") || s.contains("tailscale", true) -> "Tailscale plugin"
        s.contains("libmicmask_vocoder") || s.contains("NeonVocoder") -> "NEON vocoder"
        s.contains("libQnn") || s.contains("Qnn") -> "QNN NPU"
        s.contains("onnxruntime") -> "ONNX Runtime"
        s.contains("alkove", true) -> "Voiceprint focus (Alkove)"
        s.contains("aec3", true) || s.contains("webrtc", true) -> "Software echo cancellation (AEC3)"
        s.contains("micmask.link.") -> "Link audio"
        s.contains("micmask.inject.") -> "Injection"
        s.contains("micmask.ui2.") || s.contains("androidx.compose") -> "UI"
        else -> "Unknown"
    }

    fun exitSnapshot(c: Context): String {
        if (Build.VERSION.SDK_INT < 30) return "This Android version does not provide exit history"
        return try {
            val am = c.getSystemService(ActivityManager::class.java) ?: return "System exit records unavailable"
            val exits = am.getHistoricalProcessExitReasons(c.packageName, 0, 8)
            exits.joinToString("\n") { r ->
                "timeMs=${r.timestamp} process=${r.processName} pid=${r.pid} reason=${r.reason} status=${r.status}"
            }.ifEmpty { "The system returned no exit records for this app" }
        } catch (e: RuntimeException) { "Failed to read this app's exit history ${e.javaClass.simpleName}" }
    }

    private fun exitName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "Java crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
        ApplicationExitInfo.REASON_ANR -> "Not responding (ANR)"
        ApplicationExitInfo.REASON_EXIT_SELF -> "Abnormal exit"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Initialization failure"
        else -> "Reason $r"
    }

    // ------------------------------------------------------------ Crash report persistence

    /** Write a crash report (with device info and the recent log tail): private dir + Android/data + Downloads/MicMask (API 29+). Returns the user-visible locations */
    fun saveReport(c: Context, kind: String, body: String): List<String> {
        val name = "crash-${tsName.format(Date())}-$kind.txt"
        val text = buildString {
            append("MicMask crash report\n")
            append("Recorded at: ").append(now("yyyy-MM-dd HH:mm:ss Z")).append('\n')
            append("Version: ").append(verName(c)).append('\n')
            append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            append("ABI: ").append(Build.SUPPORTED_ABIS.joinToString(",")).append("\n\n")
            append(body).append('\n')
            append("\n--- Recent logs (tail) ---\n").append(logTail(c, 200)).append('\n')
            tsTail(c)?.let { append("\n--- Tailscale plugin process stderr / logs (tail) ---\n").append(it).append('\n') }
        }
        val where = ArrayList<String>()
        val d = dir(c)
        runCatching { File(d, name).writeText(text); where += "files/crash/$name" }
        d.listFiles()?.filter { it.name.startsWith("crash-") }?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
        runCatching {
            val ext = File(c.getExternalFilesDir(null) ?: throw IllegalStateException("no ext"), "crash").apply { mkdirs() }
            File(ext, name).writeText(text)
            ext.listFiles()?.filter { it.name.startsWith("crash-") }?.sortedByDescending { it.lastModified() }?.drop(10)?.forEach { it.delete() }
            where += "Android/data/${c.packageName}/files/crash/$name"
        }
        if (Build.VERSION.SDK_INT >= 29) runCatching {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MicMask")
            }
            val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException("insert")
            c.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            where += "Download/MicMask/$name"
        }
        runCatching { write(f(c, "last_report"), (listOf(name) + where).joinToString("\n")) }
        return where
    }

    fun lastReport(c: Context): Pair<String, List<String>>? = read(f(c, "last_report"))?.lines()?.filter { it.isNotBlank() }
        ?.takeIf { it.isNotEmpty() }?.let { it.first() to it.drop(1) }

    private fun logTail(c: Context, lines: Int): String = runCatching {
        val lf = File(c.filesDir, "logs").listFiles()?.filter { it.name.startsWith("micmask-") && it.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
        // The current session file may have just been created and be nearly empty: take the two most recent
        lf.take(2).reversed().joinToString("\n") { f -> "## ${f.name}\n" + tail(f, lines) }
    }.getOrDefault("(could not read logs)")

    private fun tsTail(c: Context): String? = listOf("tailscale-stderr.log", "tailscale-plugin.log").mapNotNull { n ->
        File(File(c.filesDir, "logs"), n).takeIf { it.isFile && it.length() > 0 }?.let { "## $n\n" + tail(it, 80) }
    }.joinToString("\n").ifEmpty { null }

    fun tail(f: File, lines: Int): String = runCatching {
        java.io.RandomAccessFile(f, "r").use { raf ->
            val len = raf.length(); val start = maxOf(0L, len - 64 * 1024)
            raf.seek(start); val b = ByteArray((len - start).toInt()); raf.readFully(b)
            String(b, Charsets.UTF_8).lines().takeLast(lines).joinToString("\n")
        }
    }.getOrDefault("")

    fun verName(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).let { "${it.versionName} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it)})" }
    }.getOrDefault("?")

    fun versionCode(c: Context): Long = runCatching {
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(c.packageManager.getPackageInfo(c.packageName, 0))
    }.getOrDefault(0L)
}
