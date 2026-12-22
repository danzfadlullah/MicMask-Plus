package com.taocrypt.micmask

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Logging: logcat (TAG = MicMask) + files (one session file per launch) + in-memory ring buffer (viewed in-App).
 *
 * - Files: files/logs/micmask-yyyyMMdd-HHmmss.log, max 8 MB per file, keep at most 12
 * - File writes happen on a dedicated thread and never block the realtime chain
 * - [exportToDownloads] zips all logs into "Downloads/MicMask" for sending to the developer
 */
object L {
    const val TAG = "MicMask"
    private const val MAX_FILE = 8L shl 20
    private const val KEEP_FILES = 12
    private const val RING = 4000

    var enabled: Boolean = true

    /** The shell process has no files directory: logs go to the injection service's ring buffer */
    @Volatile var sink: ((Char, String) -> Unit)? = null

    @Volatile private var dir: File? = null
    @Volatile private var file: File? = null
    private val q = LinkedBlockingQueue<String>(20000)
    private val ring = ArrayDeque<Entry>(RING)
    @Volatile private var seq = 0L
    /** +1 per line written; the viewer uses it to tell whether new log lines exist */
    @Volatile var version = 0L; private set

    /** One log line. cat = category (conversion/injection/TTS/audio/model/UI/service/system/other) */
    class Entry(val seq: Long, val time: String, val level: Char, val cat: String, val thread: String, val msg: String) {
        fun line() = "$time $level [$thread] {$cat} $msg"
    }

    val CATS = listOf("Voice", "Injection", "TTS", "Audio", "Model", "UI", "Service", "System", "Other")
    private val catCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun catOf(cls: String): String = catCache.getOrPut(cls) {
        val n = cls.substringAfterLast('.').substringBefore('$')
        when {
            n in setOf("LiveRvc", "VcEngine", "Recorder", "RvcEngine") || n.startsWith("Rvc") -> "Voice"
            n in setOf("MicInjector", "InjectorService", "ShellMain") -> "Injection"
            n.startsWith("Tts") || n == "RefFeatureStore" -> "TTS"
            n in setOf("SoundBoard", "SpeakerSfx", "HeadsetLoopTest", "VoiceSender", "FloatingPlayService") || n.contains("Audio") -> "Audio"
            n.startsWith("Model") -> "Model"
            n == "MainViewModel" || n == "MainActivity" || cls.contains(".ui") -> "UI"
            n.endsWith("Service") -> "Service"
            n == "L" -> "System"
            else -> "Other"
        }
    }
    private fun callerCat(): String {
        for (f in Throwable().stackTrace) { val c = f.className; if (c != "com.taocrypt.micmask.L" && !c.startsWith("com.taocrypt.micmask.L$") && !c.startsWith("java.") && !c.startsWith("dalvik.")) return catOf(c) }
        return "Other"
    }
    @Volatile private var dropped = 0L
    private val tsFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Synchronized
    fun init(ctx: Context) {
        if (dir != null) return
        val d = File(ctx.applicationContext.filesDir, "logs").apply { mkdirs() }
        dir = d
        d.listFiles()?.filter { it.name.endsWith(".log") }?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP_FILES - 1)?.forEach { it.delete() }
        newFile()
        Thread({ writerLoop() }, "micmask-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        i(header(ctx))
        // Crash: write synchronously to file, then hand back to the system
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, ex ->
            runCatching {
                e("Crash [${th.name}]", ex)
                file?.let { f -> FileWriter(f, true).use { w -> while (true) { val l = q.poll() ?: break; w.write(l); w.write("\n") } } }
            }
            prev?.uncaughtException(th, ex)
        }
        // Foreground/background switches, page create/destroy
        (ctx.applicationContext as? android.app.Application)?.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            var started = 0
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { sys('I', "UI created ${a.javaClass.simpleName}") }
            override fun onActivityStarted(a: android.app.Activity) { AppFg.fg = true; if (started++ == 0) sys('I', "App back in foreground") }
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) { if (--started <= 0) { started = 0; AppFg.fg = false; sys('I', "App moved to background") } }
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) { sys('I', "UI destroyed ${a.javaClass.simpleName}") }
        })
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val am = ctx.getSystemService(android.app.ActivityManager::class.java)
            // phone15: also record importance (foreground/foreground-service/background... when killed), pss/rss, process name and status, to tell who killed it (system power saving, vendor cleanup, low memory)
            val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            // mtknpu5: an NPU-compile "in progress" marker left by an App process that ended without crashing (user exit, swipe-away, system reclaim, ...) does not count as a crash
            runCatching {
                val crash = setOf(android.app.ApplicationExitInfo.REASON_CRASH, android.app.ApplicationExitInfo.REASON_CRASH_NATIVE, android.app.ApplicationExitInfo.REASON_ANR)
                val pids = exits.filter { it.reason !in crash }.map { it.pid }.toSet()
                MtkVocoder.clearStaleMarks(listOfNotNull(java.io.File(ctx.filesDir, "models"), ctx.getExternalFilesDir(null)?.let { java.io.File(it, "models") }), pids, "Normal exit (user exit / system reclaim)")
            }
            exits.forEach { r ->
                if (r.timestamp > System.currentTimeMillis() - 3 * 86400_000L)
                    sys(if (r.reason == android.app.ApplicationExitInfo.REASON_CRASH || r.reason == android.app.ApplicationExitInfo.REASON_ANR ||
                            r.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) 'W' else 'I',
                        "Last exit: ${exitName(r.reason)} ${SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(r.timestamp))} ${r.description ?: ""}" +
                            " | reason=${r.reason} process=${r.processName} pid=${r.pid} then=${importanceName(r.importance)}(${r.importance})" +
                            " pss=${r.pss / 1024}MB rss=${r.rss / 1024}MB status=${r.status}")
            }
        }
    }

    /**
     * A service rebuilt by the system in the background (floating window etc.) logs one line without starting a
     * new session: write normally if already initialized; otherwise append to the end of the newest session log,
     * or logcat only when no log file exists at all. No new files, no rotation/deletion, so each rebuild does not
     * squeeze out a log-retention slot (round5).
     */
    fun note(ctx: Context, msg: String) {
        if (!enabled) return
        if (dir != null) { i(msg); return }
        Log.i(TAG, msg)
        runCatching {
            val d = File(ctx.applicationContext.filesDir, "logs")
            val f = d.listFiles()?.filter { it.name.endsWith(".log") }?.maxByOrNull { it.lastModified() } ?: return
            if (f.length() > MAX_FILE) return
            FileWriter(f, true).use { w -> w.write("${tsFmt.get()!!.format(Date())} I [${Thread.currentThread().name}] {System} $msg (pid ${Process.myPid()})\n") }
        }
    }

    private fun importanceName(i: Int) = when {
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "Foreground"
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE -> "Foreground service"
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "Visible"
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE -> "Perceptible"
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "Background service"
        i <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED -> "Cached"
        else -> "Ended"
    }

    private fun exitName(r: Int) = when (r) {
        android.app.ApplicationExitInfo.REASON_CRASH -> "Crash"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
        android.app.ApplicationExitInfo.REASON_ANR -> "Not responding (ANR)"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "Killed (low memory)"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "User ended"
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "Exited itself"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "Killed by system signal"
        android.app.ApplicationExitInfo.REASON_OTHER -> "Other"
        android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "Permission change"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Excessive resource use"
        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Dependency died"
        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Initialization failure"
        11 -> "Killed while frozen (FREEZER)"
        13 -> "Package state changed"
        14 -> "Package updated"
        else -> "Reason $r"
    }

    private fun newFile() {
        val d = dir ?: return
        file = File(d, "micmask-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".log")
    }

    private fun header(ctx: Context): String {
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
        val ort = runCatching { ai.onnxruntime.OrtEnvironment.getEnvironment().version }.getOrDefault("?")
        return "===== Session start ===== app=${pi?.versionName}(${pi?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) }}) " +
            "device=${Build.MANUFACTURER} ${Build.MODEL} soc=$soc cores=${Runtime.getRuntime().availableProcessors()} " +
            "android=${Build.VERSION.RELEASE}(api ${Build.VERSION.SDK_INT}) abi=${Build.SUPPORTED_ABIS.joinToString(",")} " +
            "ram=${Runtime.getRuntime().maxMemory() shr 20}MB ort=$ort pid=${Process.myPid()}"
    }

    private fun writerLoop() {
        var w: FileWriter? = null
        var cur: File? = null
        while (true) {
            val first = try { q.take() } catch (_: InterruptedException) { return }
            try {
                val f = file ?: continue
                if (f.exists() && f.length() > MAX_FILE) { newFile() }
                if (cur != file) { runCatching { w?.close() }; cur = file; w = FileWriter(cur, true) }
                w!!.write(first); w!!.write("\n")
                var n = 0
                while (n < 500) { val s = q.poll() ?: break; w!!.write(s); w!!.write("\n"); n++ }
                if (dropped > 0) { w!!.write("[log] queue full, dropped $dropped lines\n"); dropped = 0 }
                w!!.flush()
            } catch (t: Throwable) {
                Log.e(TAG, "log write", t)
            }
        }
    }

    private fun put(level: Char, msg: String, t: Throwable? = null, cat: String = callerCat(),
                    time: String = tsFmt.get()!!.format(Date()), thread: String = Thread.currentThread().name) {
        val full = if (t != null) msg + "\n" + Log.getStackTraceString(t) else msg
        val en = synchronized(ring) {
            if (ring.size >= RING) ring.removeFirst()
            Entry(++seq, time, level, cat, thread, full).also { ring.addLast(it); version++ }
        }
        if (dir != null && !q.offer(en.line())) dropped++
    }

    private fun sys(level: Char, msg: String) { if (enabled) { Log.i(TAG, msg); put(level, msg, cat = "System") } }

    /** A whole line carried over from the injection service (shell process): "MM-dd HH:mm:ss.SSS X [shell/thread] content" */
    fun shell(line: String) {
        if (!enabled) return
        val m = Regex("^(\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3}) (\\w) \\[([^\\]]*)\\] ([\\s\\S]*)$").find(line)
        if (m == null) { put('M', line, cat = "Injection"); return }
        val (tm, lv, th, msg) = m.destructured
        val cat = when {
            msg.contains("rvc", true) || msg.contains("inference", true) || msg.contains("engine", true) -> "Voice"
            else -> "Injection"
        }
        put(lv.firstOrNull() ?: 'I', msg, cat = cat, time = tm, thread = th)
    }

    private fun out(level: Char, msg: String, t: Throwable? = null): Boolean {
        val s = sink ?: return false
        s(level, if (t != null) msg + "\n" + Log.getStackTraceString(t) else msg); return true
    }
    fun d(msg: String) { if (enabled && !out('D', msg)) { Log.d(TAG, msg); put('D', msg) } }
    fun i(msg: String) { if (enabled && !out('I', msg)) { Log.i(TAG, msg); put('I', msg) } }
    fun w(msg: String) { if (enabled && !out('W', msg)) { Log.w(TAG, msg); put('W', msg) } }
    fun e(msg: String, t: Throwable? = null) { if (enabled && !out('E', msg, t)) { Log.e(TAG, msg, t); put('E', msg, t) } }

    /** File/ring-buffer only, never logcat (for high-frequency metrics) */
    fun m(msg: String) { if (enabled && !out('M', msg)) put('M', msg) }

    fun recent(n: Int = 300): List<String> = synchronized(ring) { ring.toList().takeLast(n).map { it.line() } }
    fun entries(): List<Entry> = synchronized(ring) { ring.toList() }
    /** Clear only the in-App viewer buffer; files untouched */
    fun clearView() = synchronized(ring) { ring.clear(); version++ }

    /** Write log files + this process's logcat into one zip stream (shared by export and feedback) */
    private fun writeZip(os: java.io.OutputStream, files: List<File>, logcatLines: Int, tailBytes: Long = 0L, report: String? = null,
                         extra: List<Pair<String, File>> = emptyList()) {
        ZipOutputStream(os).use { z ->
            // Title / problem description filled in by the user (dialog before export), placed first in the package
            if (report != null) {
                z.putNextEntry(ZipEntry("report.txt"))
                z.write(report.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
            // 2.1.4: module boot diagnostics (module-diag/...)
            for ((name, f) in extra) runCatching {
                z.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            for (f in files) {
                z.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { ins ->
                    // tailBytes>0: keep only the file tail (last resort when a feedback attachment exceeds the limit)
                    if (tailBytes > 0 && f.length() > tailBytes) ins.skip(f.length() - tailBytes)
                    ins.copyTo(z)
                }
                z.closeEntry()
            }
            // Attach this process's system logcat (including native crashes and system audio errors)
            if (logcatLines > 0) runCatching {
                z.putNextEntry(ZipEntry("logcat.txt"))
                z.write(collectLogcat(logcatLines).toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
    }

    /**
     * phone15: logcat.txt was often 0 lines (measured on vivo etc.). Inferred cause: a normal App can only read
     * logs of its own uid, and some vendors disable the log buffer by default (vivo needs *#*#112#*#* on the dialer
     * to open the "log switch"); previously stderr was mixed into the output and an empty file gave no clue why.
     * round11 (rec3 triage P2): previously the shell identity was used only when this process was empty, missing
     * recorder crashes, the module, Bluetooth and more. Now:
     *  1. This process: `logcat -d --pid=<this pid>`, and when empty, without --pid for what this uid can see;
     *  2. With Shizuku / root (the injection-service set), **always** append a system logcat (main/system/crash),
     *     keeping only: this App, crashes (FATAL / DEBUG / tombstone), MicMaskZyg (the module), audio
     *     (AudioFlinger / AudioPolicy / AudioRecord / AudioService / AudioDeviceBroker...), Bluetooth
     *     (BtHelper / SCO / HFP / LE Audio), ActivityManager / lmkd, and packages in the in-process audio whitelist;
     *  3. When nothing can be captured, state the reason and related system properties instead of leaving an empty file.
     */
    private fun collectLogcat(lines: Int): String {
        val sb = StringBuilder()
        fun run(vararg cmd: String): Triple<Int, String, String> = runCatching {
            val p = ProcessBuilder(*cmd).start()
            val err = StringBuilder()
            val et = Thread { runCatching { err.append(p.errorStream.bufferedReader().readText()) } }.apply { start() }
            val out = p.inputStream.bufferedReader().readText()
            val done = p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
            et.join(1000)
            if (!done) p.destroy()
            Triple(if (done) p.exitValue() else -1, out, err.toString().trim())
        }.getOrElse { Triple(-2, "", "${it.javaClass.simpleName}: ${it.message}") }
        val pid = Process.myPid()
        var own = false
        val a = run("logcat", "-d", "-v", "threadtime", "-t", "$lines", "--pid=$pid")
        if (a.second.isNotBlank()) { sb.append("# This process (logcat --pid=$pid):\n").append(a.second); own = true }
        else {
            sb.append("# logcat --pid=$pid is empty: exit=${a.first} stderr=${a.third.ifEmpty { "(none)" }}\n")
            val b = run("logcat", "-d", "-v", "threadtime", "-t", "$lines")
            if (b.second.isNotBlank()) { sb.append("# Retried without --pid (logs visible to this app):\n").append(b.second); own = true }
            else sb.append("# logcat (without --pid) is also empty: exit=${b.first} stderr=${b.third.ifEmpty { "(none)" }}\n")
        }
        if (!sb.endsWith("\n")) sb.append('\n')
        val inj = com.taocrypt.micmask.inject.MicInjector
        val canShell = runCatching { inj.shizukuRunning() }.getOrDefault(false)
        val sh = if (!canShell) "ERR no Shizuku / root" else runCatching {
            val pkg = BuildConfig.APPLICATION_ID
            val keys = mutableListOf(" $pid ", pkg.replace(".", "\\."), "MicMask", "FATAL", "AndroidRuntime", " DEBUG ", "[Tt]ombstone", "crash_dump", "libc ",
                "AudioFlinger", "AudioPolicy", "AudioRecord", "AudioService", "AudioDeviceBroker", "AudioSystem", "APM_", "audio_hw", "BtHelper", "[Bb]luetooth.*([Ss]co|SCO|[Hh]fp|HFP|[Hh]eadset|LeAudio|LE_AUDIO)",
                "ActivityManager", "lmkd", "LowMemoryKiller", "ApplicationExitInfo")
            // Package names in the in-process audio whitelist (valid package-name characters only; dots escaped)
            com.taocrypt.micmask.inject.TargetSpec.pkgs(inj.zygTargets).filter { t -> t.isNotEmpty() && t.all { it.isLetterOrDigit() || it == '.' || it == '_' } }.take(30).forEach { keys += it.replace(".", "\\.") }
            val pat = keys.joinToString("|")
            inj.shellCmd("logcat -d -b main -b system -b crash -v threadtime -t 30000 | grep -E '$pat' | tail -n 4000")
        }.getOrElse { "ERR ${it.message}" }
        if (sh.isNotBlank() && !sh.startsWith("ERR")) {
            sb.append("\n# System logcat (captured as shell via Shizuku/root; filtered: this app, crashes, MicMaskZyg, audio, Bluetooth, ActivityManager/lmkd, allowlisted package names):\n").append(sh).append('\n')
            return sb.toString()
        }
        sb.append("# System logcat not attached: ${sh.take(200).ifEmpty { "(empty output)" }}\n")
        if (own) return sb.toString()
        val props = listOf("persist.sys.log.ctrl", "persist.log.tag", "log.tag", "persist.logd.size", "ro.logd.kernel", "persist.vivo.log.enable", "sys.vivo.log", "ro.vivo.product.release.name")
            .joinToString(" ") { k -> "$k=${run("getprop", k).second.trim().ifEmpty { "-" }}" }
        sb.append("# Inference: the system kept no logs for this app (some vendors disable logging by default; on vivo/iQOO dial *#*#112#*#* to turn on the log switch, reproduce the problem, then export again). Related properties: $props\n")
        return sb.toString()
    }

    private fun flushQueue() {
        val t0 = System.currentTimeMillis()
        while (q.isNotEmpty() && System.currentTimeMillis() - t0 < 2000) Thread.sleep(20)
    }


    /**
     * 2.1.4: module boot diagnostics exported with the logs.
     *  - Summary and log bundle (RESCUE.txt, state.txt, boots.txt, last-boots.tgz, incident-latest.tgz, exported_at)
     *    that the module's diag-export.sh delivered to the App DE private directory files/module-diag/; needs no root;
     *    [small]=true carries only the text summary (feedback attachments have a size cap)
     *  - [full]=true and that directory exists (module installed since 2.1.4): also pull the full diagnostics from
     *    /data/adb/micmask/diag via su (including KernelSU / APatch boot logs) -> module-diag/full-diag.tgz (<=16 MB);
     *    with no root or a refused grant, only the above are carried
     */
    private fun moduleDiag(ctx: Context, full: Boolean, small: Boolean = false): List<Pair<String, File>> {
      val de = runCatching { com.taocrypt.micmask.inject.ModuleRescue.deDir(ctx) }.getOrNull()
      if (de == null || !de.isDirectory) return emptyList()
      return runCatching {
        val list = de.listFiles()?.filter { it.isFile && (!small || !it.name.endsWith(".tgz")) }?.sortedBy { it.name }
            ?.map { "module-diag/${it.name}" to it }?.toMutableList() ?: mutableListOf()
        if (full) {
            val f = File(ctx.cacheDir, "module-full-diag.tgz").apply { delete() }
            val got = com.taocrypt.micmask.inject.ModuleRescue.pullFull(f)
            if (got != null) list += "module-diag/full-diag.tgz" to got
            i("Module diagnostics: DE directory ${list.size - (if (got != null) 1 else 0)} files; full diagnostics (su) ${if (got != null) "${got.length() / 1024}KB" else "not retrieved (no root or not authorized)"}")
        }
        list
      }.getOrDefault(emptyList())
    }

    /**
     * Feedback attachment: generate the log zip in cache/feedback/, guaranteeing it stays within [maxBytes].
     * When over the limit, drop from the oldest log; if only the newest remains and still exceeds, keep only its tail.
     */
    fun zipForFeedback(ctx: Context, maxBytes: Long): File {
        val d = dir ?: throw IllegalStateException("Log not initialized")
        flushQueue()
        val out = File(ctx.cacheDir, "feedback").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            .let { File(it, "micmask-logs-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip") }
        val all = d.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
        var n = all.size
        var logcat = 20000
        val md = moduleDiag(ctx, full = false, small = true)
        while (true) {
            out.outputStream().use { writeZip(it, all.take(n).reversed(), logcat, extra = md) }
            if (out.length() <= maxBytes) break
            when {
                logcat > 2000 -> logcat = 2000
                n > 1 -> n--
                else -> {
                    var tail = 4L shl 20
                    while (true) {
                        out.outputStream().use { writeZip(it, all.take(1), 0, tail) }
                        if (out.length() <= maxBytes || tail < (64L shl 10)) break
                        tail /= 2
                    }
                    break
                }
            }
        }
        i("Feedback log: ${out.name} ${out.length() / 1024}KB (${minOf(n, all.size)}/${all.size} log files)")
        return out
    }

    /** Export filename sanitizing: strip filesystem-illegal and control characters, collapse whitespace, cap length; null when empty after sanitizing (caller uses a default timestamp name) */
    fun safeExportName(title: String): String? = LogExportCheck.safeExportName(title)

    /**
     * Export and share (Settings > Logs > Export): the user first fills in a "title" and "the specific problem encountered",
     * optionally a QQ number. The sanitized title becomes the zip filename (empty uses micmask-logs-<time>); both go into
     * report.txt in the package, a marker line is appended at the end of the current log, then a copy is saved to
     * "Downloads/MicMask" as usual. Returns the zip under cache/logshare/ (shared via FileProvider) and the Downloads path (null on failure).
     */
    fun exportForShare(ctx: Context, title: String, problem: String, quick: Boolean = false, qq: String = "", kind: String = ""): Pair<File, String?> {
        val d = dir ?: throw IllegalStateException("Log not initialized")
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val base = LogExportCheck.exportBaseName(title, kind, ts)
        val name = "$base.zip"
        val t = title.trim(); val pb = problem.trim(); val q = qq.trim()
        // callfail: first import the injection process's crash / abnormal-exit records left in the shell directory into the log (skipped directly when Shizuku / Root is unavailable)
        runCatching { com.taocrypt.micmask.inject.MicInjector.importGuardLog(ctx.applicationContext) }
        // Marker line goes into the current log (at the end), making the moment the user described findable in a long log
        // quick = quick export (skips the form); the marker line and report.txt both say so, so the developer knows there is no user description
        val none = if (quick) "(quick export, not filled)" else "(not filled)"
        // latency-help: attach the most recent latency self-check and foreground/background latency statistics
        val lat = runCatching { LatencyProbe.exportText() }.getOrDefault("")
        if (lat.isNotEmpty()) i(lat.replace('\n', ' '))
        i("===== User log export: title=${t.ifEmpty { none }} specific problem encountered=${pb.replace('\n', ' ').take(200).ifEmpty { none }}${if (q.isNotEmpty()) " QQ=$q" else ""}${if (kind.isNotEmpty()) " problem type=$kind" else ""} =====")
        flushQueue()
        val report = buildString {
            append("MicMask log export\n")
            append("Time: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
            append("Version: ").append(runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { "${it.versionName} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it)})" } }.getOrDefault("?")).append('\n')
            append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            append("\nTitle: ").append(t.ifEmpty { none }).append('\n')
            append("\nSpecific problem encountered:\n").append(pb.ifEmpty { none }).append('\n')
            if (q.isNotEmpty()) append("\nQQ: ").append(q).append('\n')
            if (kind.isNotEmpty()) append("\nIssue type: ").append(kind).append('\n')
            if (lat.isNotEmpty()) append("\n").append(lat).append('\n')
        }
        val files = d.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: emptyList()
        val outDir = File(ctx.cacheDir, "logshare").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(outDir, name)
        val md = moduleDiag(ctx, full = true)
        out.outputStream().use { writeZip(it, files, 20000, report = report, extra = md) }
        val saved = runCatching {
            // round5 lint NewApi: MediaStore.Downloads is API 29; Android 8 / 9 share only, no Downloads storage
            if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("Android 9 and below do not support saving directly to the Downloads directory")
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MicMask")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException("Cannot create the file in the Downloads directory")
            ctx.contentResolver.openOutputStream(uri)!!.use { os -> out.inputStream().use { it.copyTo(os) } }
            "Download/MicMask/$name"
        }.onFailure { w("Log export: failed to save to the Downloads directory (${it.message}), share only") }.getOrNull()
        exportPlainTextCopies(ctx, d)
        i("Log exported: $name (${files.size} files, ${out.length() / 1024}KB)")
        return out to saved
    }

    /** fork: also save session logs as plain text to "Downloads/MicMask" (readable without unzipping); failures only log, ZIP export unaffected */
    private fun exportPlainTextCopies(ctx: Context, srcDir: File) {
        runCatching {
            val plainDir = File(ctx.cacheDir, "logshare/plain").apply { mkdirs() }
            val plains = LogPlainExport.writePlainTextExport(srcDir, plainDir)
            if (Build.VERSION.SDK_INT >= 29) {
                for (pf in plains) {
                    val cv = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, pf.name)
                        put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MicMask")
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: continue
                    ctx.contentResolver.openOutputStream(uri)!!.use { os -> pf.inputStream().use { it.copyTo(os) } }
                }
            }
            i("Log exported plain-text: ${plains.size} files")
        }.onFailure { w("plain-text export failed: ${it.message}") }
    }

    /** Zip all logs to "Downloads/MicMask/micmask-logs-<time>.zip"; returns the path shown to the user */
    fun exportToDownloads(ctx: Context): String {
        val d = dir ?: throw IllegalStateException("Log not initialized")
        runCatching { LatencyProbe.exportText() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { i(it.replace('\n', ' ')) }
        // Wait for the write thread to finish draining the queue
        flushQueue()
        val name = "micmask-logs-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"
        val files = d.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: emptyList()
        // round5 lint NewApi: MediaStore.Downloads is API 29
        if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("Android 9 and below do not support saving directly to the Downloads directory; use \"Share logs\" instead")
        val cv = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MicMask")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("Cannot create the file in the Downloads directory")
        val md = moduleDiag(ctx, full = true)
        ctx.contentResolver.openOutputStream(uri)!!.use { os -> writeZip(os, files, 20000, extra = md) }
        exportPlainTextCopies(ctx, d)
        i("Log exported: $name (${files.size} files)")
        return "Download/MicMask/$name"
    }
}
