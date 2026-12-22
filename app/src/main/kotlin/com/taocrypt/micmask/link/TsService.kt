package com.taocrypt.micmask.link

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.system.Os
import android.system.OsConstants
import com.taocrypt.micmask.CrashGuard
import com.taocrypt.micmask.ts.TsException
import com.taocrypt.micmask.ts.TsNode
import com.taocrypt.micmask.ts.TsPlugin
import com.taocrypt.micmask.ts.TsStatus
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Tailscale plugin host (2.1.1-alpha.17): the plugin .so (Go runtime + tsnet) is loaded with System.load only in the separate :ts process.
 * If the plugin crashes while loading / running (native signal, Go panic exiting via exit(2)), only the :ts process ends; the app main process is unaffected:
 * the main process receives binderDied via [RemoteTsNode], automatically disables it, and shows a prompt.
 *
 * Externally the plugin only exposes "127.0.0.1 ports" (expose forwards a tailnet port to a local port, dial opens a local proxy port), so same-uid cross-process connections still work,
 * and the voice transport protocol side (TsLinkAdapter / MmLinkNet) needs no changes.
 *
 * The :ts process redirects stderr (fd 2) to files/logs/tailscale-stderr.log: Go panic / fatal errors write only to stderr,
 * which was previously discarded on Android (one reason alpha.16 crashes produced no logs at all).
 */
class TsService : Service() {
    companion object {
        const val DESC = "com.taocrypt.micmask.ts.host"
        const val LOAD = 1; const val START = 2; const val STATUS = 3; const val EXPOSE = 4; const val UNEXPOSE = 5
        const val DIAL = 6; const val UNDIAL = 7; const val STOP = 8; const val LOGOUT = 9; const val IFACES = 10
        const val LOGFILE = 11; const val KILL = 12
    }

    @Volatile private var node: TsNode? = null

    override fun onCreate() {
        super.onCreate()
        runCatching {
            val f = File(filesDir, "logs/tailscale-stderr.log").apply { parentFile?.mkdirs() }
            if (f.length() > (2L shl 20)) f.delete()
            f.appendText("\n===== :ts process start pid=${android.os.Process.myPid()} ${java.util.Date()} =====\n")
            val fd = Os.open(f.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_APPEND, 384 /* 0600 */)
            Os.dup2(fd, 2)
            Os.close(fd)
        }
        prepareGoEnv()
    }

    /**
     * Round 6 (alpha.17 real-device test: every start panicked with "no safe place found to store log state", logpolicy.LogsDir):
     * Android has no HOME / XDG directories and the working directory is /, so tailscale cannot find a place to store log state.
     *  1. Set environment variables TS_LOGS_DIR / HOME / XDG_CACHE_HOME / XDG_CONFIG_HOME / TMPDIR (creating the directories first). Note: the Go c-shared runtime on Android
     *     only receives an empty envp at runtime (rt0_android_lib), so these variables are invisible to the 0.1.0 plugin's os.Getenv; a plugin-side patch will fill them in itself at doStart,
     *     and here we set them for future plugins / child processes;
     *  2. What actually stops 0.1.0 from panicking is chdir: LogsDir falls back to "the current directory (not /)" when TS_LOGS_DIR and UserCacheDir are unavailable.
     *     Before loading the plugin, use the app's bundled native library (libmicmask_vocoder, depending only on liblog) to change the :ts process working directory to files/plugins/tailscale/logs.
     */
    private fun prepareGoEnv() {
        val err = File(filesDir, "logs/tailscale-stderr.log")
        fun note(m: String) = runCatching { err.appendText("[MicMask] $m\n") }
        runCatching {
            val base = File(filesDir, "plugins/tailscale").apply { mkdirs() }
            val logs = File(base, "logs").apply { mkdirs() }
            val cache = File(cacheDir, "tailscale").apply { mkdirs() }
            val conf = File(base, "config").apply { mkdirs() }
            val tmp = File(cacheDir, "tailscale/tmp").apply { mkdirs() }
            Os.setenv("TS_LOGS_DIR", logs.path, true); Os.setenv("HOME", base.path, true)
            Os.setenv("XDG_CACHE_HOME", cache.path, true); Os.setenv("XDG_CONFIG_HOME", conf.path, true); Os.setenv("TMPDIR", tmp.path, true)
            System.loadLibrary("micmask_vocoder")
            val r = TsProc.chdir(logs.path)
            note(if (r == 0) "Working directory → ${TsProc.getcwd()} (for logpolicy fallback); set TS_LOGS_DIR=${logs.path} HOME=${base.path}" else "chdir failed errno=${-r}")
        }.onFailure { note("Failed to prepare plugin environment: ${it.javaClass.simpleName}: ${it.message}") }
    }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code < LOAD || code > KILL) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESC)
            try {
                val out: String? = handle(code, data)
                reply?.writeInt(0); reply?.writeString(out)
            } catch (t: Throwable) {
                reply?.writeInt(1); reply?.writeString(t.message ?: t.javaClass.simpleName)
            }
            return true
        }
    }

    private fun n(): TsNode = node ?: throw IllegalStateException("plugin not loaded")

    private fun handle(code: Int, d: Parcel): String? = when (code) {
        LOAD -> {
            val inst = TsPlugin.Installed(d.readString()!!, d.readString()!!, d.readString()!!, File(d.readString()!!))
            // Marker: if the process dies in System.load / runtime initialization, the main process will know next time (see CrashGuard.diedIn)
            CrashGuard.enter(this, CrashGuard.COMP_TAILSCALE, "load ${inst.version} ${inst.file.name}")
            val b = TsPlugin.load(inst)
            val v = runCatching { b.pluginVersion }.getOrDefault("?")
            CrashGuard.leave(this, CrashGuard.COMP_TAILSCALE)
            node = b; v
        }
        START -> {
            val dir = d.readString()!!; val host = d.readString()!!; val key = d.readString(); val ctl = d.readString()
            val eph = d.readInt() == 1; val wait = d.readInt()
            CrashGuard.enter(this, CrashGuard.COMP_TAILSCALE, "start")
            val url = n().start(dir, host, key, ctl, eph, wait)
            CrashGuard.leave(this, CrashGuard.COMP_TAILSCALE)
            url
        }
        STATUS -> { n(); String(com.taocrypt.micmask.ts.TsNative.statusJson(d.readInt() == 1), Charsets.UTF_8) }
        EXPOSE -> { val p = d.readInt(); val udp = d.readInt() == 1; val lp = d.readInt(); n().expose(p, udp, lp); null }
        UNEXPOSE -> { val p = d.readInt(); n().unexpose(p, d.readInt() == 1); null }
        DIAL -> { val h = d.readString()!!; val p = d.readInt(); n().dial(h, p, d.readInt() == 1).toString() }
        UNDIAL -> { val p = d.readInt(); n().undial(p, d.readInt() == 1); null }
        STOP -> { n().stop(); null }
        LOGOUT -> { n().logout(d.readInt() == 1); null }
        IFACES -> { n().setInterfaces(d.readString()!!); null }
        LOGFILE -> { n().setLogFile(d.readString()); null }
        KILL -> { Thread { Thread.sleep(150); android.os.Process.killProcess(android.os.Process.myPid()) }.start(); null }
        else -> null
    }

    override fun onBind(intent: Intent?): IBinder = binder
}

/** Small utilities for the :ts process (JNI in proc/jni_proc.cpp of libmicmask_vocoder) */
object TsProc {
    /** 0 = success, otherwise -errno */
    @JvmStatic external fun chdir(path: String): Int
    @JvmStatic external fun getcwd(): String?

    /**
     * Read the crash cause after the last :ts process start from tailscale-stderr.log (Go `panic: …` / `fatal error: …` lines, with the first tailscale source location).
     * Returns null if there is none. The main process shows the specific cause when the plugin process exits unexpectedly.
     */
    fun lastPanic(filesDir: File): String? = runCatching {
        val f = File(filesDir, "logs/tailscale-stderr.log")
        if (!f.exists()) return null
        val text = f.readText().let { it.substring(maxOf(0, it.length - 64 * 1024)) }
        val seg = text.substringAfterLast("===== :ts process start")
        val lines = seg.lines()
        val i = lines.indexOfLast { it.startsWith("panic: ") || it.startsWith("fatal error: ") }
        if (i < 0) return null
        val msg = lines[i].trim()
        val at = lines.drop(i + 1).firstOrNull { it.trim().startsWith("tailscale.com") && it.contains(".go:") }?.trim()?.substringBefore(" +")?.substringAfterLast('/')
        if (at != null) "$msg（$at）" else msg
    }.getOrNull()
}

/**
 * [TsNode] in the main process: all calls go over Binder to the :ts process (blocking calls; as before, do not use on the main thread).
 * After the :ts process dies, calls throw [TsException] and invoke [onDied] (only once).
 */
class RemoteTsNode private constructor(private val ctx: Context, private val conn: ServiceConnection, private val b: IBinder, private val onDied: () -> Unit) : TsNode {
    @Volatile var dead = false; private set
    @Volatile private var ver = "?"

    companion object {
        /** Bind to the :ts process (starting it if needed); throws if it cannot connect within 10 seconds */
        fun connect(ctx: Context, onDied: () -> Unit): RemoteTsNode {
            val app = ctx.applicationContext
            val latch = CountDownLatch(1)
            var got: IBinder? = null
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) { got = service; latch.countDown() }
                override fun onServiceDisconnected(name: ComponentName?) {}
            }
            if (!app.bindService(Intent(app, TsService::class.java), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT))
                throw TsException("cannot bind plugin host process")
            if (!latch.await(10, TimeUnit.SECONDS) || got == null) { runCatching { app.unbindService(conn) }; throw TsException("plugin host process did not start") }
            var r: RemoteTsNode? = null
            r = RemoteTsNode(app, conn, got!!, onDied)
            runCatching { got!!.linkToDeath({ r?.died() }, 0) }.onFailure { r.died() }
            return r
        }
    }

    private fun died() {
        if (dead) return
        dead = true
        runCatching { ctx.unbindService(conn) }
        onDied()
    }

    private fun call(code: Int, w: (Parcel) -> Unit = {}): String? {
        if (dead) throw TsException("plugin process exited")
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            d.writeInterfaceToken(TsService.DESC); w(d)
            try { b.transact(code, d, r, 0) } catch (e: android.os.RemoteException) { died(); throw TsException("plugin process exited (possible crash)") }
            val st = r.readInt(); val s = r.readString()
            if (st != 0) throw TsException(s ?: "error")
            return s
        } finally { d.recycle(); r.recycle() }
    }

    fun load(inst: TsPlugin.Installed): String {
        ver = call(TsService.LOAD) { it.writeString(inst.version); it.writeString(inst.platform); it.writeString(inst.sha256); it.writeString(inst.file.absolutePath) } ?: "?"
        return ver
    }

    /** Make the :ts process exit (used after logout deletes the plugin; enabling the toggle next time relaunches it and loads the new file) */
    fun kill() { runCatching { call(TsService.KILL) }; dead = true; runCatching { ctx.unbindService(conn) } }

    override val pluginVersion: String get() = ver
    override fun start(stateDir: String, hostname: String, authKey: String?, controlUrl: String?, ephemeral: Boolean, waitMs: Int): String? =
        call(TsService.START) { it.writeString(stateDir); it.writeString(hostname); it.writeString(authKey); it.writeString(controlUrl); it.writeInt(if (ephemeral) 1 else 0); it.writeInt(waitMs) }
    override fun status(withPeers: Boolean): TsStatus = TsStatus.parse(call(TsService.STATUS) { it.writeInt(if (withPeers) 1 else 0) } ?: "{}")
    override fun expose(port: Int, udp: Boolean, localPort: Int) { call(TsService.EXPOSE) { it.writeInt(port); it.writeInt(if (udp) 1 else 0); it.writeInt(localPort) } }
    override fun unexpose(port: Int, udp: Boolean) { call(TsService.UNEXPOSE) { it.writeInt(port); it.writeInt(if (udp) 1 else 0) } }
    override fun dial(host: String, port: Int, udp: Boolean): Int = call(TsService.DIAL) { it.writeString(host); it.writeInt(port); it.writeInt(if (udp) 1 else 0) }!!.toInt()
    override fun undial(localPort: Int, udp: Boolean) { call(TsService.UNDIAL) { it.writeInt(localPort); it.writeInt(if (udp) 1 else 0) } }
    override fun stop() { call(TsService.STOP) }
    override fun logout(wipe: Boolean) { call(TsService.LOGOUT) { it.writeInt(if (wipe) 1 else 0) } }
    override fun setInterfaces(json: String) { call(TsService.IFACES) { it.writeString(json) } }
    override fun setLogFile(path: String?) { call(TsService.LOGFILE) { it.writeString(path) } }
}
