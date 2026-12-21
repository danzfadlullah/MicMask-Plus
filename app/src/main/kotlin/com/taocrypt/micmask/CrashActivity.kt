package com.taocrypt.micmask

import android.app.Activity
import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Crash prompt / log export / safe mode (2.1.1-alpha.17). Runs in a separate lightweight :crash process (see AndroidManifest),
 * without initializing the engine, injection, plugins, Compose, or Beacon; it can still open even if the main process crashes on startup (the home-screen long-press static shortcut leads here directly, and it works after force-stop too).
 *
 * mode: prompt = last launch crashed (forwarded by MainActivity); export = shortcut "Export logs"; safe = shortcut "Safe mode"; anything else = menu.
 */
class CrashActivity : Activity() {
    companion object {
        const val EXTRA_MODE = "mode"
        fun open(ctx: Context, mode: String) {
            ctx.startActivity(Intent(ctx, CrashActivity::class.java).putExtra(EXTRA_MODE, mode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { I18n.init(applicationContext) }
        val mode = intent?.getStringExtra(EXTRA_MODE) ?: "menu"
        if (mode == "safe") { startSafe(); return }
        // If the main process crashes on startup it has no time to collect this itself: do it here too (deduplicated by timestamp)
        runCatching { CrashGuard.collectExits(applicationContext) }
        val pend = if (mode == "prompt") CrashGuard.pending(applicationContext) else null
        val auto = pend?.optBoolean("autoSafe") == true
        val rep = CrashGuard.lastReport(applicationContext)
        val repFile = rep?.first?.let { File(CrashGuard.dir(this), it) }?.takeIf { it.isFile }

        val dp = { v: Int -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt() }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(18), dp(20), dp(12)) }
        root.addView(TextView(this).apply {
            text = if (mode == "prompt") tr("MicMask crashed last time") else tr("MicMask logs & safe mode")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); setTypeface(typeface, Typeface.BOLD)
        })
        val msg = buildString {
            if (mode == "prompt") {
                append(tr("MicMask quit while starting last time.")).append('\n')
                if (auto) append(tr("Crashed {0} launches in a row: both \"Start in safe mode\" and \"Ignore\" will start in safe mode (no plugins or experimental features, no auto-connect).", pend?.optInt("streak") ?: 2)).append('\n')
            } else append(tr("If the app will not open or keeps crashing, export logs here for the developer, or start in safe mode (no plugins or experimental features, no auto-connect this time).")).append('\n')
            if (repFile != null) {
                val head = runCatching { repFile.readLines().dropWhile { !it.startsWith("类型：") }.take(8) }.getOrDefault(emptyList())
                val brief = head.filter { it.startsWith("类型：") || it.startsWith("组件：") || it.startsWith("摘要：") || it.startsWith("信号：") || it.startsWith("时间：") }
                if (brief.isNotEmpty()) append('\n').append(tr("Latest record:")).append('\n').append(brief.joinToString("\n") { localize(it) }).append('\n')
                append('\n').append(tr("Crash record saved (reachable with any file manager):")).append('\n').append(rep.second.joinToString("\n") { "· " + localizePath(it) })
            } else if (mode == "prompt") append('\n').append(tr("The system left no crash reason (exit reasons need Android 11+). Exported logs can still help."))
        }
        root.addView(ScrollView(this).apply {
            addView(TextView(this@CrashActivity).apply { text = msg; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setPadding(0, dp(10), 0, dp(10)); setTextIsSelectable(true) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        status = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        root.addView(status)
        fun btn(t: String, on: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { if (!busy) on() } }
            .also { root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        btn(tr("Export logs")) { export() }
        btn(tr("Start in safe mode")) { startSafe() }
        btn(if (mode == "prompt") tr("Ignore") else tr("Start normally")) {
            CrashGuard.clearPending(applicationContext)
            launchMain()
        }
        setContentView(root)
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (mode == "export") export()
    }

    private fun localize(line: String): String = if (!I18n.english && !I18n.indonesian) line else line
        .replace("类型：", "Type: ").replace("组件：", "Component: ").replace("摘要：", "Summary: ").replace("信号：", "Signal: ").replace("时间：", "Time: ")
        .replace("Java 未捕获异常", "uncaught Java exception").replace("Java 崩溃", "Java crash").replace("原生崩溃", "native crash")
        .replace("无响应（ANR）", "ANR").replace("异常退出", "abnormal exit").replace("Tailscale 插件", "Tailscale plugin").replace("未知", "unknown")

    private fun localizePath(p: String) = if (I18n.english || I18n.indonesian) p.replace("下载/", "Download/") else p

    private fun startSafe() {
        CrashGuard.requestSafeOnce(applicationContext)
        CrashGuard.clearPending(applicationContext)
        Toast.makeText(this, tr("Starting in safe mode: no plugins or experimental features, no auto-connect this time"), Toast.LENGTH_LONG).show()
        launchMain(killOthers = true)
    }

    /** Safe mode must start from a fresh process: stop this app's other processes (main process, :ts) first, then open the main UI */
    private fun launchMain(killOthers: Boolean = false) {
        if (killOthers) runCatching {
            getSystemService(ActivityManager::class.java)?.runningAppProcesses?.forEach { p -> if (p.pid != Process.myPid() && p.uid == Process.myUid()) Process.killProcess(p.pid) }
        }
        main.postDelayed({
            runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
            finish()
        }, if (killOthers) 300 else 0)
    }

    private fun export() {
        busy = true
        status.text = tr("Packing logs…")
        val ctx = applicationContext
        Thread({
            val r = runCatching { exportZip(ctx) }
            main.post {
                busy = false
                r.onSuccess { (zip, saved) ->
                    status.text = if (saved != null) tr("Saved to {0}", localizePath(saved)) else tr("Packed (could not save to Downloads; share it instead)")
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.crashfiles", zip)
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Share logs")))
                    }.onFailure { status.append("\n" + tr("Share failed: {0}", it.message ?: "")) }
                }.onFailure { status.text = tr("Export failed: {0}", it.message ?: it.javaClass.simpleName) }
            }
        }, "mm-crash-export").start()
    }

    /** Package: log files (the 8 most recent), crash records, this uid's logcat, and device info. Returns the zip and its location in "Downloads" (null on failure) */
    private fun exportZip(c: Context): Pair<File, String?> {
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "micmask-crashlogs-$ts.zip"
        val outDir = File(c.cacheDir, "logshare").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(outDir, name)
        val logs = File(c.filesDir, "logs").listFiles()?.filter { it.isFile && it.length() < (24L shl 20) }?.sortedByDescending { it.lastModified() }?.take(8)?.reversed() ?: emptyList()
        val crash = CrashGuard.dir(c).listFiles()?.filter { it.isFile && (it.name.startsWith("crash-") || it.name == "java-last.txt") } ?: emptyList()
        ZipOutputStream(out.outputStream()).use { z ->
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() }
            put("exit-history.txt", CrashGuard.exitSnapshot(c).toByteArray())
            put("info.txt", buildString {
                append("MicMask 日志导出（崩溃 / 安全模式页）\n时间：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())).append('\n')
                append("版本：").append(CrashGuard.verName(c)).append('\n')
                append("入口：").append(intent?.getStringExtra(EXTRA_MODE) ?: "menu")
                    .append("；已保存的崩溃记录数：").append(crash.size).append('\n')
                append("设备：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            }.toByteArray())
            logs.forEach { f -> z.putNextEntry(ZipEntry("logs/" + f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            crash.forEach { f -> z.putNextEntry(ZipEntry("crash/" + f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            put("logcat.txt", logcat().toByteArray())
        }
        val saved = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/MicMask")
                }
                val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException("insert")
                c.contentResolver.openOutputStream(uri)!!.use { os -> out.inputStream().use { it.copyTo(os) } }
                "下载/MicMask/$name"
            } else {
                val d = File(c.getExternalFilesDir(null), "crash").apply { mkdirs() }
                out.copyTo(File(d, name), true)
                "Android/data/${c.packageName}/files/crash/$name"
            }
        }.getOrNull()
        return out to saved
    }

    /** This uid's visible logcat (without --pid: the main process is already dead, and its logs are exactly what we want) */
    private fun logcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "8000").redirectErrorStream(true).start()
        val t = Thread { runCatching { p.waitFor() } }
        val s = p.inputStream.bufferedReader().readText()
        t.start(); t.join(5000)
        s.ifBlank { "# logcat 为空（部分厂商默认关闭日志缓冲）" }
    }.getOrElse { "# logcat 失败：${it.message}" }
}

/** The :crash process's own FileProvider (the main process's FileProvider lives in the main process; sharing would fail if it cannot start) */
class CrashFileProvider : androidx.core.content.FileProvider()
