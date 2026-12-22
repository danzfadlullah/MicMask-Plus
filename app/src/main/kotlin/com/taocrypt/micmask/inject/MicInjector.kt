package com.taocrypt.micmask.inject

import com.taocrypt.micmask.tr

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import micmask.core.Resampler
import micmask.core.Wav
import com.taocrypt.micmask.BuildConfig
import com.taocrypt.micmask.L
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.math.roundToInt

/**
 * App side: launch [InjectorService] (shell identity) via Shizuku and "inject" audio to be sent directly into the target App's microphone.
 * No loudspeaker playback, unaffected by Bluetooth headsets, and the target App need not be in a foreground floating window.
 */
object MicInjector {

    const val DEFAULT_TARGET = "com.tencent.mobileqq,com.tencent.mm"
    private const val REQ_CODE = 7301

    enum class Phase { IDLE, CONNECTING, WAITING, PLAYING, TAIL, LIVE, ERROR }

    @Volatile var binder: IBinder? = null
        private set
    @Volatile var phase: Phase = Phase.IDLE
        private set
    @Volatile var lastMessage: String = ""
        private set

    /** State-change callback (UI / floating ball) */
    @Volatile var onPhase: ((Phase, String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val pendingAfterBind = ArrayList<() -> Unit>()
    private var bindAttempt = 0

    // ------------------------------------------------------------ Shizuku

    /** Find which packages have PLAY_AUDIO set to ignore/deny (which leaves that app completely silent). MicMask itself never writes appops; this is only a self-check */
    fun mutedByAppOps(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (mode in listOf("ignore", "deny")) {
            val r = shell("cmd appops query-op PLAY_AUDIO $mode 2>&1 || appops query-op PLAY_AUDIO $mode 2>&1")
            if (r.startsWith("ERR")) throw IllegalStateException(r)
            r.lines().map { it.trim() }.filter { Regex("^[A-Za-z][\\w.]*\\.[\\w.]+$").matches(it) }.forEach { out += it to mode }
        }
        return out.distinctBy { it.first }
    }

    /** Run a self-check once at voice-change start and only write the log */
    fun auditPlayAudio() {
        if (privMode) { L.i("Audio self-check: in system-permission mode the App cannot query other apps' appops, skipping"); return }
        if (!shizukuPermitted()) return
        val m = mutedByAppOps()
        if (m.isNotEmpty()) L.w("Audio self-check: PLAY_AUDIO is denied for these apps, so they will have no audio at all (not set by MicMask): ${m.joinToString { "${it.first}=${it.second}" }}; restore in one tap at Settings → Audio restore")
        else L.i("Audio self-check: no app has PLAY_AUDIO denied")
    }

    /**
     * One-tap restore: stop injection (unregister AudioPolicy, restore the real mic) and set every PLAY_AUDIO that was ignore/deny back to allow.
     * Result shown to the user. Requires Shizuku.
     */
    fun repairAudio(app: Context): String {
        if (privMode) { runCatching { stopLive() }; return tr("Voice changing stopped and the microphone restored (in system permission mode MicMask can't check whether other apps are blocked from playing audio)") }
        if (!shizukuPermitted()) return if (rootMode) tr("Root permission is needed to restore") else tr("Shizuku authorization is required to restore")
        runCatching { stopLive() }
        // Comments always said "clear leftover injection processes" but it was never done: keep the currently connected one and end the rest (exitstuck)
        val connected = binder?.pingBinder() == true
        if (!connected || injPid > 0) runCatching { sweepInjectors(app, "Audio restore", keep = if (connected) injPid else -1) }
        val m = mutedByAppOps()
        L.i("Audio restore: apps with PLAY_AUDIO denied ${m.ifEmpty { null }?.joinToString { "${it.first}=${it.second}" } ?: "none"}")
        val fixed = ArrayList<String>(); val failed = ArrayList<String>()
        for ((pkg, _) in m) {
            val r = shell("cmd appops set $pkg PLAY_AUDIO allow 2>&1 || appops set $pkg PLAY_AUDIO allow 2>&1")
            val now = shell("cmd appops get $pkg PLAY_AUDIO 2>&1")
            L.i("Audio restore: $pkg → ${r.ifEmpty { "ok" }} now=${now.replace('\n', ';')}")
            if (now.contains("ignore") || now.contains("deny")) failed += pkg else fixed += pkg
        }
        val names = { l: List<String> -> l.joinToString("、") { p -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) } }
        return when {
            m.isEmpty() -> tr("Stopped voice changing and restored the microphone; no apps were blocked from playing audio")
            failed.isEmpty() -> tr("Restored audio for {0}. Fully close and reopen them", names(fixed))
            else -> tr("Restored {0}; couldn't restore {1}, check in system settings", names(fixed).ifEmpty { tr("none") }, names(failed))
        }
    }

    /** In ROOT mode means su is available; in Shizuku mode means the Shizuku service is running */
    fun shizukuRunning(): Boolean = if (privMode) true else if (rootMode) rootOk else runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    // ------------------------------------------------------------ ROOT mode (2.1-alpha.8)
    /**
     * Without Shizuku: commands run via su, and the injection process takes the auto-start path (app_process runs ShellMain, su 2000 demotes to shell identity,
     * binder handed back via ShellBinderProvider). Recording as uid 0 gets the target app silenced by the system (realme/Xiaomi measured), so demotion is preferred.
     */
    @Volatile var rootMode = false
    /** Last su check result (updated by checkRoot) */
    @Volatile var rootOk = false
        private set
    /** Blocking: runs su -c id once (the first time pops the Magisk/KernelSU authorization dialog); do not call on the main thread */
    /**
     * alpha.10 (user report 12-15 17:01): recent feedback of modules bricking boot (stuck at fastboot) was basically all "Android below 13 + Magisk Alpha".
     * Android below 13 with Magisk Alpha detected returns true: either the Alpha manager is installed (io.github.vvb2060.magisk; renamed-hidden ones cannot be found),
     * or `magisk -v` contains alpha when root authorization already exists (without proactively popping a su authorization dialog). Blocking; do not call on the main thread.
     */
    fun magiskAlphaRisk(ctx: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= 33) return false
        val pkg = runCatching { ctx.packageManager.getPackageInfo("io.github.vvb2060.magisk", 0); true }.getOrDefault(false)
        val v = if (!pkg && rootOk) suExec("magisk -v 2>/dev/null; echo; magisk -V 2>/dev/null").trim() else ""
        val alpha = pkg || v.contains("alpha", ignoreCase = true)
        if (alpha) L.w("Module risk warning: Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) + Magisk Alpha (${if (pkg) "manager package name" else "magisk -v: ${v.replace("\n", " ")}"})")
        return alpha
    }

    fun checkRoot(): Boolean {
        val out = runCatching {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val done = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
            if (!done) { p.destroy(); "timeout" } else p.inputStream.bufferedReader().readText().trim()
        }.getOrElse { "ERR ${it.message}" }
        rootOk = out.contains("uid=0")
        L.i("ROOT check: ${if (rootOk) "obtained" else "not obtained"} ($out)")
        if (rootOk) L.i("ROOT environment: " + suExec("for d in /data/adb/magisk /data/adb/ksu /data/adb/ap; do [ -e \$d ] && echo -n \"\$d \"; done; su -v 2>&1 | head -1; echo; su 2000 -c id 2>&1 | head -1; getenforce").replace("\n", " | "))
        return rootOk
    }
    /**
     * round10 P1 (module 2.0): apps running in the in-process-supply allowlist whose main process started before being added to the allowlist (Zygisk reads the allowlist only at fork; these main processes were never loaded).
     * addedAt: package name → time added to the allowlist (System.currentTimeMillis). Requires root; empty when unreadable.
     */
    fun zygStaleRunning(addedAt: Map<String, Long>): List<String> {
        if (addedAt.isEmpty()) return emptyList()
        val pkgs = addedAt.keys.filter { it.matches(Regex("[A-Za-z0-9_.]+")) }
        if (pkgs.isEmpty()) return emptyList()
        val out = suExec("for n in ${pkgs.joinToString(" ")}; do for p in \$(pidof \$n 2>/dev/null); do echo \"P|\$n|\$(cat /proc/\$p/stat 2>/dev/null)\"; done; done; echo \"U|\$(cut -d' ' -f1 /proc/uptime)\"")
        val up = out.lineSequence().firstOrNull { it.startsWith("U|") }?.removePrefix("U|")?.trim()?.toDoubleOrNull() ?: return emptyList()
        val tck = runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L).coerceAtLeast(1L)
        val now = System.currentTimeMillis()
        // Hooked target processes: ask the injection service first (it can read /dev/micmask/stat), then read directly in the App process if that fails
        val hooked = HashSet<Int>()
        Regex("\\(pid (\\d+)\\) Hooked").findAll(runCatching { zygConsumers() }.getOrDefault("")).forEach { m -> m.groupValues[1].toIntOrNull()?.let { hooked += it } }
        if (hooked.isEmpty()) runCatching { if (ShmSink.available()) ShmSink.consumers().filter { it.stage == 3 && it.alive }.forEach { hooked += it.pid } }
        val res = LinkedHashSet<String>()
        for (l in out.lineSequence().filter { it.startsWith("P|") }) {
            val a = l.split('|', limit = 3); if (a.size < 3) continue
            // /proc/pid/stat: comm is in parentheses, the 20th field after it (22nd overall) is the start time (clock ticks since boot)
            val tail = a[2].substringAfterLast(')').trim().split(' ')
            val st = tail.getOrNull(19)?.toLongOrNull() ?: continue
            val startWall = now - ((up - st.toDouble() / tck) * 1000).toLong()
            val added = addedAt[a[1]] ?: continue
            // round11: already-connected ones (this pid is in the shared stats slot and hooked) are not hinted; added-at 0 = selected before an upgrade with unknown time, treated as already effective
            val pid = a[2].trim().substringBefore(' ').toIntOrNull()
            if (pid != null && pid in hooked) continue
            if (added > 0 && startWall < added - 2000) res += a[1]
        }
        L.i("In-process feed: checking running targets, ${pkgs.size} → need restart: ${res.joinToString().ifEmpty { "none" }}")
        return res.toList()
    }
    /** round10: end (am force-stop) these apps via root, returns a failure description (null = success) */
    fun forceStopPkgs(pkgs: Collection<String>): String? {
        val ok = pkgs.filter { it.matches(Regex("[A-Za-z0-9_.]+")) }
        if (ok.isEmpty()) return null
        val out = suExec(ok.joinToString("; ") { "am force-stop $it" } + "; echo MM_OK")
        L.i("In-process feed: one-tap restart (am force-stop) ${ok.joinToString()} → ${out.replace("\n", " ").take(200)}")
        return if (out.contains("MM_OK")) null else out.take(200)
    }
    private fun suExec(cmd: String): String = runCatching {
        val p = ProcessBuilder("su", "-c", cmd).start()
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor(); out.trim()
    }.getOrElse { "ERR ${it.javaClass.simpleName}: ${it.message}" }

    /** The user selected "normal mode" in settings: work in loudspeaker mode even when Shizuku is authorized */
    @Volatile var forceNormal = false
    /** Setting "compatible recording": the shell side skips the standard AudioRecord and forces the native_setup fallback (for testing / troubleshooting) */
    @Volatile var recCompat = false
    /** Effective scope: true=auto-detect (any app recording with a mic/call recording source is taken over, no app selection needed), false=applies only to "target apps" */
    @Volatile var scopeAuto = false
    fun loadScope(sp: android.content.SharedPreferences) {
        // Existing users keep manual (they selected target apps); fresh installs default to auto
        scopeAuto = sp.getBoolean("scope_auto", sp.getString("qqInjectTarget", null) == null)
    }

    fun notReadyMsg(): String = if (privMode) tr("System permission unavailable: make sure the MicMask system permission module is installed and reboot the phone")
        else if (rootMode) tr("Couldn't get root. Allow MicMask in Magisk / KernelSU / APatch")
        else if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) tr("Shizuku not authorized yet") else tr("Shizuku is not running")

    /** Whether voice change goes through Shizuku injection (authorized and the user did not select normal mode) */
    fun shizukuGranted(): Boolean = shizukuPermitted() // fork: normal mode removed, forceNormal no longer consulted

    /** Whether Shizuku itself is authorized (ignoring the user's selected mode; used by audio restore / self-check / authorization page) */
    fun shizukuPermitted(): Boolean = if (privMode) true else if (rootMode) rootOk else runCatching {
        shizukuRunning() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestShizuku(ctx: Context? = null, onResult: (Boolean) -> Unit) {
        val appC = ctx?.applicationContext ?: appCtx
        if (privMode) { onResult(true); return }
        if (rootMode) { Thread { onResult(checkRoot()) }.start(); return }
        if (!shizukuRunning()) { onResult(false); return }
        if (shizukuPermitted()) { onResult(true); return }
        val l = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                if (requestCode != REQ_CODE) return
                Shizuku.removeRequestPermissionResultListener(this)
                // alpha.32: Shizuku re-authorized (mostly swapped to the official build) → clear the "third-party compatible build" record and re-detect next time
                if (grantResult == PackageManager.PERMISSION_GRANTED) appC?.let { app -> runCatching { if (shizukuCompatStore(app).get() != null) { clearShizukuCompat(app); L.i("MicInjector Shizuku re-authorized: cleared the third-party Shizuku compat record, re-detecting next time") } } }
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        Shizuku.addRequestPermissionResultListener(l)
        Shizuku.requestPermission(REQ_CODE)
    }

    private val conn: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            binder = service
            val pg = runCatching { ping() }.getOrDefault("")
            // A root Shizuku user service runs as uid 0: use su 2000 auto-start instead (tried once; on failure the fast auto-start watchdog falls back)
            if (pg.startsWith("uid=0 ") && rootAsShell && !selfLaunched && appCtx != null) {
                L.i("MicInjector injector service is running as root ($pg), auto-starting as shell instead")
                binder = null
                val app = appCtx!!
                selfLaunched = true
                Thread {
                    runCatching { Shizuku.unbindUserService(args(app), conn, true) }
                    selfLaunch(app)
                    Thread.sleep(8000)
                    if (binder?.pingBinder() != true) {
                        L.w("MicInjector su 2000 auto-start did not hand back a binder: " + shell("tail -n 20 /data/local/tmp/micmask-models/shellmain.log"))
                        rootAsShell = false; selfLaunched = false
                        main.post { doBind(app) }
                    }
                }.start()
                return
            }
            // 2.1.4-alpha.9: the injection process's build identity differs from this App's (an old injection process survived an App upgrade and got reconnected — Shizuku will not restart it by version for test builds with
            // the same versionCode) → do not use it: let it self-clean and exit, clear leftover processes, and relaunch by the current mode. At most one restart per App process, to prevent loops
            if (service != null && service !is InjectorService && !buildRestarted) {
                val theirs = runCatching { buildIdOf(service) }.getOrNull()
                if (theirs != InjectorService.BUILD_ID) {
                    buildRestarted = true
                    binder = null
                    L.w("MicInjector injector version mismatch (injector ${theirs ?: "old version, no report"}, App ${InjectorService.BUILD_ID}): making the old injector exit and restarting it")
                    val app = appCtx
                    Thread {
                        exitInjector(service, "Injector version mismatch with the App")
                        if (app != null) {
                            if (!rootMode) runCatching { Shizuku.unbindUserService(args(app), conn, true) }
                            sweepInjectors(app, "Injector version mismatch")
                            main.post { selfLaunched = false; setPhase(Phase.CONNECTING, tr("Starting inject service…")); if (rootMode) startRoot(app) else startConnect(app) }
                        }
                    }.start()
                    return
                }
            }
            val prev = binder
            binder = service
            // alpha.32: whether this connection went through the Shizuku user service (the compatible-build launcher exists only on this path)
            connSelf = nextConnSelf || service is InjectorService; nextConnSelf = false
            // exitstuck: a new injection process's log sequence starts at 0; previously the previous process's sequence was continued, and the new process's logs appeared only once they passed the old sequence (looking like "no new process" in the log)
            shellSeq = 0L
            injPid = -1
            connWallMs = System.currentTimeMillis(); connElapsed = android.os.SystemClock.elapsedRealtime(); deadNoted = false; lastTx = 0
            if (service != null && service !is InjectorService) {
                // Register the App main-process pid and token: when the App is cleaned up / force-stopped / no longer manages it, the injection process unregisters injection, restores, and exits itself
                runCatching {
                    call(InjectorService.TX_GUARD, { it.writeInt(1); it.writeInt(android.os.Process.myPid()); it.writeStrongBinder(appToken) }) { r ->
                        if (r.dataAvail() >= 8 && r.readInt() == InjectorService.GUARD_MAGIC) injPid = r.readInt()
                    }
                }
                if (prev != null && prev !== service && runCatching { prev.pingBinder() }.getOrDefault(false)) {
                    // Both connection paths handed back a binder (e.g. after fast auto-start timed out and fell back to Shizuku, the auto-started process handed back late too): keep only the new one and let the old one self-clean and exit
                    L.w("MicInjector: another injector service is still alive, making the old one unregister injection and exit")
                    Thread { exitInjector(prev, "Replaced by a newer injector service") }.start()
                }
            }
            L.i("MicInjector injector service connected: $pg${if (injPid > 0) " pid=$injPid" else ""}")
            appCtx?.let { app -> Thread { importGuardLog(app) }.start() }
            startShellLogPump()
            bindAttempt = 0
            val todo = synchronized(pendingAfterBind) { pendingAfterBind.toList().also { pendingAfterBind.clear() } }
            todo.forEach { it() }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            noteDisconnect()
            setPhase(Phase.IDLE, tr("Inject service disconnected"))
        }
    }

    private fun args(ctx: Context) = Shizuku.UserServiceArgs(
        ComponentName(ctx.packageName, InjectorService::class.java.name)
    ).daemon(false)  // 1.10 used the daemon and upgrading then stuck at connection, reverted
        .processNameSuffix("injector")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private fun ensureBound(ctx: Context, then: () -> Unit) {
        if (binder?.pingBinder() == true) { then(); return }
        if (!shizukuPermitted()) {
            setPhase(Phase.ERROR, notReadyMsg())
            return
        }
        // alpha.32: this device is already remembered as a third-party Shizuku compatible build and auto-start fails too → stop launching injection processes (entrances that bypass the toggleLive UI, such as live recording voice change and model transfer)
        if (shizukuCompatBlocked(ctx)) {
            setPhase(Phase.ERROR, tr("Failed to start: {0}", tr("This Shizuku isn't the official one")))
            main.post { onShizukuCompat?.invoke(true) }
            return
        }
        val first = synchronized(pendingAfterBind) { pendingAfterBind.add(then); pendingAfterBind.size == 1 }
        if (!first) return   // Already connecting, queue up
        setPhase(Phase.CONNECTING, tr("Starting inject service…"))
        bindAttempt = 0; selfLaunched = false
        val app = ctx.applicationContext
        appCtx = app
        if (privMode) {
            // System-permission mode: the App itself has MODIFY_AUDIO_ROUTING, so the injection service is instantiated directly in the App process and no shell process starts
            Thread { startLocal(app) }.start()
            return
        }
        if (rootMode) {
            // ROOT mode: do not touch Shizuku; clear leftover processes and auto-start directly
            staleCleared = true
            Thread { killStaleInjector(app); main.post { startRoot(app) } }.start()
            return
        }
        if (!staleCleared) {
            // After an App restart, the previous process's leftover injection service may not have exited cleanly yet, and binding directly gets stuck (1.13 log: stuck loading after a restart, fixed only by re-authorizing)
            staleCleared = true
            L.i("MicInjector cold start: cleaning up the old injector service first, peek=${runCatching { Shizuku.peekUserService(args(app), conn) }.getOrDefault(-99)}")
            Thread {
                runCatching { Shizuku.unbindUserService(args(app), conn, true) }.onFailure { L.w("Cleaning up the old service: ${it.message}") }
                killStaleInjector(app)
                main.post { startConnect(app) }
            }.start()
        } else startConnect(app)
    }
    @Volatile private var appCtx: Context? = null
    private fun selfPref(app: Context) = app.getSharedPreferences("live", 0)

    /** Auto-start directly when it succeeded last time (saving the 5 s wait for Shizuku); fall back to Shizuku when that fails */
    private fun startConnect(app: Context) {
        // alpha.32: a third-party Shizuku compatible build was detected (its user-service launcher crashes the injection process) → use auto-start instead of its user service
        val compat = shizukuCompatCheck(app) == ShizukuCompatGate.Check.SELF
        if (!compat && !selfPref(app).getBoolean("self_ok", false)) { doBind(app); return }
        val attempt = ++bindAttempt
        selfLaunched = true
        L.i(if (compat) "MicInjector third-party Shizuku compat build: using an auto-started injector instead (not its user service)" else "MicInjector fast start: auto-starting the injector directly (last auto-start succeeded)")
        Thread { selfLaunch(app) }.start()
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun check() {
            if (binder?.pingBinder() == true || bindAttempt != attempt) return
            val waited = (android.os.SystemClock.elapsedRealtime() - t0) / 1000
            // Compatible build: auto-start is the only path, wait a bit longer (the first auto-start may need to verify the dex); ordinary fast auto-start falls back to the Shizuku user service after 8 s without success
            if (waited >= (if (compat) 25 else 8)) {
                Thread { L.w("MicInjector auto-start log: " + shell("tail -n 20 /data/local/tmp/micmask-models/shellmain.log")) }.start()
                selfPref(app).edit().putBoolean("self_ok", false).apply()
                selfLaunched = false
                if (compat && ShizukuCompatGate.onSelfFailed(shizukuCompatStore(app), shizukuCompatKey(app))) {
                    // The compatible build's user service is known to crash the injection process and auto-start fails too: no further fallback, remember it and show an explanation
                    L.w("MicInjector third-party Shizuku compat build: auto-start ${waited}s did not hand back a binder, remembering (${shizukuCompatKey(app)}); in this mode, tapping Start will show the explanation directly and not start injection")
                    synchronized(pendingAfterBind) { pendingAfterBind.clear() }
                    setPhase(Phase.ERROR, tr("Failed to start: {0}", tr("This Shizuku isn't the official one")))
                    main.post { onShizukuCompat?.invoke(true) }
                    return
                }
                L.w("MicInjector fast auto-start ${waited}s did not hand back a binder, falling back to the Shizuku user service")
                doBind(app)
            } else main.postDelayed({ check() }, 1000)
        }
        main.postDelayed({ check() }, 1000)
    }
    private var staleCleared = false

    /** Called when switching Shizuku/ROOT: disconnect the current injection service and relaunch by the new mode next time */
    fun resetBackend() {
        val b = binder
        binder = null; staleCleared = false; selfLaunched = false; rootAsShell = true; bindAttempt++
        synchronized(pendingAfterBind) { pendingAfterBind.clear() }
        if (b != null) { expectExit("Switching run mode"); L.i("MicInjector switching run mode: disconnecting the current injector service") }
        // The system-permission-mode service lives in this process: there is no process to kill, so unregister the policy and restore the real mic first (in shell mode b is a BinderProxy and never reaches here)
        if (b is InjectorService) runCatching { val d = Parcel.obtain(); val r = Parcel.obtain(); try { b.transact(InjectorService.TX_DISARM, d, r, 0) } finally { d.recycle(); r.recycle() } }
        appCtx?.let { app -> Thread { killStaleInjector(app) }.start() }
    }

    /** ROOT-mode start: first su 2000 demoted auto-start; when no binder is handed back within 12 s, switch to root-identity auto-start (the target app may be silenced; logged) */
    private fun startRoot(app: Context) {
        val attempt = ++bindAttempt
        selfLaunched = true
        setPhase(Phase.CONNECTING, tr("Starting injection service (root)…"))
        Thread { selfLaunch(app) }.start()
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun check() {
            if (binder?.pingBinder() == true || bindAttempt != attempt) return
            val waited = (android.os.SystemClock.elapsedRealtime() - t0) / 1000
            if (waited < 12) { main.postDelayed({ check() }, 1000); return }
            Thread { L.w("MicInjector Root auto-start ${waited}s did not hand back a binder (dropped privileges=${rootAsShell}): " + shell("tail -n 30 /data/local/tmp/micmask-models/shellmain.log")) }.start()
            if (rootAsShell) {
                L.w("MicInjector su 2000 privilege drop failed, starting the injector as root instead (on some models target apps get muted by the system)")
                rootAsShell = false
                startRoot(app)
            } else {
                synchronized(pendingAfterBind) { pendingAfterBind.clear() }
                selfLaunched = false
                setPhase(Phase.ERROR, tr("Root mode couldn't start the injection service. Please export logs and report"))
            }
        }
        main.postDelayed({ check() }, 1000)
    }

    /** Hand to ShellMain for death watching: when the App process is gone, the shell side exits itself */
    val appToken = android.os.Binder()
    @Volatile private var selfLaunched = false

    /** Binder handed back by ShellMain, equivalent to onServiceConnected */
    fun onShellBinder(b: android.os.IBinder): Boolean {
        // Not received: ShellBinderProvider returned null and the auto-started process (which has not registered any injection yet) exits immediately, leaving no orphan
        if (binder?.pingBinder() == true) { L.w("MicInjector: an injector service already exists, rejecting the auto-started process's binder (it will exit on its own)"); return false }
        L.i("MicInjector auto-started injector handed back its binder")
        appCtx?.let { selfPref(it).edit().putBoolean("self_ok", true).apply() }
        runCatching { b.linkToDeath({ main.post { if (binder === b) conn.onServiceDisconnected(null) } }, 0) }
        nextConnSelf = true
        if (!privMode && !rootMode) appCtx?.let { app ->
            when {
                ShizukuCompatGate.onSelfOk(shizukuCompatStore(app), shizukuCompatKey(app)) -> L.w("MicInjector third-party Shizuku compat build: the auto-started injector handed back its binder late after a timeout, clearing the \"auto-start also fails\" record and continuing with auto-start")
                shizukuCompatCheck(app) == ShizukuCompatGate.Check.SELF -> L.i("MicInjector third-party Shizuku compat build: auto-started injector handed back its binder (successfully bypassing the compat build's user service)")
            }
        }
        main.post { conn.onServiceConnected(null, b) }
        return true
    }

    /** Without the Shizuku UserService, use newProcess to start app_process running ShellMain */
    private fun selfLaunch(app: Context) {
        val apk = app.applicationInfo.sourceDir
        val pkg = app.packageName
        val dir = "/data/local/tmp/micmask-models"
        val logF = "$dir/shellmain.log"
        val run = "CLASSPATH='$apk' exec app_process -Djava.class.path='$apk' /system/bin --nice-name=$pkg:injector com.taocrypt.micmask.inject.ShellMain $pkg"
        // Shizuku started by root: demote the injection process to a real shell identity with su 2000.
        // Recording as uid 0 keeps the target app (TT voice, measured on realme/Xiaomi) silenced by the system throughout; adb-started machines (uid 2000) are normal.
        val root = rootAsShell && shell("id -u") == "0"
        val cmd = if (root)
            "rm -rf /data/local/tmp/andrvc-models; mkdir -p $dir; chown -R 2000:2000 $dir; " +
            "printf '%s\\n' \"$run\" > $dir/start.sh; chown 2000:2000 $dir/start.sh; " +
            "setsid nohup su 2000 -c 'sh $dir/start.sh' >$logF 2>&1 </dev/null &"
        else "rm -rf /data/local/tmp/andrvc-models; mkdir -p $dir; " +
            "setsid nohup sh -c \"$run\" >$logF 2>&1 </dev/null &"
        // exitstuck: only one injection process at a time. A new process also clears on its own at startup (InjectorGuard); clear once on the App side here first and log it
        sweepInjectors(app, "Before starting a new injector process")
        L.i("MicInjector using an auto-started injector (bypassing the Shizuku user service)${if (root) ", root → su 2000 dropped to shell" else ""}")
        L.i("MicInjector auto-start result: ${shell(cmd).ifEmpty { "sent" }}")
    }

    /** Debug toggle: under root, demote the injection process to shell(2000). When demotion fails (no binder handed back within 8 s) it disables itself automatically and falls back to the root user service */
    @Volatile var rootAsShell = true

    // ------------------------------------------------------------ system-permission mode (priv-app)
    /**
     * For models that are ROOTed but whose shell lacks MODIFY_AUDIO_ROUTING (Xiaomi Android 11 measured): flash the module in tools/magisk-module,
     * mount MicMask as /product/priv-app and grant MODIFY_AUDIO_ROUTING / CAPTURE_AUDIO_OUTPUT in privapp-permissions
     * (idea from VirtuMic's systemless-overlay-module, MIT). Afterwards the App process itself can register AudioPolicy,
     * the injection service [InjectorService] is instantiated directly in the App process, and transactions use the same binder interface (local Binder; transact calls onTransact directly).
     * True only when [privGranted] is true and the user selected (or auto-selected on first run) system-permission mode; when false, Shizuku / ROOT / normal modes are unchanged.
     */
    @Volatile var privMode = false
    @Volatile private var localSvc: InjectorService? = null

    // ------------------------------------------------------------ in-process supply (the module's Zygisk part)

    /** Environment variable the module's Zygisk loader sets at MicMask process start (value = Zygisk-part version); null = the Zygisk part is not in effect */
    fun zygiskVersion(): String? = runCatching { android.system.Os.getenv("MICMASK_ZYGISK") }.getOrNull()?.takeIf { it.isNotBlank() }
    /**
     * round11: build number of the module matching this App version (= module module.prop versionCode = the loader-set MICMASK_ZYGISK).
     * 4 since 2.1.4 (boot-stuck self-rescue + boot diagnostics + hard refusal of critical processes), 5 since 2.1.4-alpha.9 (in-process supply filters clones by "package name@user id", targets_fmt=2); micmask_shm.h's MM_MODULE_BUILD is the build number in the shared-memory stats header, still 3 since the layout is unchanged, used only for logging.
     */
    const val MODULE_BUILD = 5
    /**
     * round11: the on-device module version differs from the App (mostly: the module was not reflashed after an App upgrade) → hint shown to the user; consistent / no module installed → null.
     * Basis: the loader-set MICMASK_ZYGISK (the actually loaded Zygisk part) and module_code written by post-fs-data (legacy modules lack this line). Unchanged after boot, computed once and cached.
     */
    val zygModuleMismatch: String? by lazy {
        runCatching {
            val zyg = zygiskVersion()
            val present = ShmSink.present()
            val code = if (present) ShmSink.moduleCode() else null
            val got = when {
                zyg != null && zyg != MODULE_BUILD.toString() -> "Zygisk $zyg"
                present && code == null -> ShmSink.moduleName().ifEmpty { "?" }
                present && code != MODULE_BUILD -> "versionCode $code"
                else -> null
            }
            got?.let { tr("The module doesn't match this app version (module on phone: {0}, app needs: {1}). Re-flash the module from the same release as the app and reboot.", it, MODULE_BUILD) }
        }.getOrNull()
    }
    /** In-process supply available: Zygisk loader in effect + shared channel present */
    fun zygAvailable(): Boolean = zygiskVersion() != null && ShmSink.present()
    /** Reason when unavailable (log / UI) */
    fun zygUnavailableWhy(): String = when {
        // 2.1.4: the module did not finish booting last time and automatically turned off in-process supply (zygisk → zygisk.off)
        ShmSink.status().lineSequence().any { it == "mode=soft" || it == "mode=partial" } && zygiskVersion() == null ->
            tr("The last boot failed, so the module turned off in-process audio automatically. Restore it under Settings → Run mode → Module rescue")
        zygiskVersion() == null && !ShmSink.present() -> tr("New MicMask module not detected (flash the module with in-process audio and reboot)")
        zygiskVersion() == null -> tr("Module installed but Zygisk is not active: enable Zygisk in Magisk; KernelSU / APatch need Zygisk Next or similar")
        !ShmSink.present() -> tr("Zygisk is active but the shared channel /dev/micmask is missing: please reboot")
        else -> ""
    }
    /** The user enabled in-process supply (Settings "running mode") */
    @Volatile var zygMode = false
    /** Target-app allowlist for in-process supply (separate from AudioPolicy's "target apps", empty by default) */
    @Volatile var zygTargets: Set<String> = emptySet()
    /** Audio supply method actually used by the most recent live voice-change session (log / status line): "shm" / "policy" / "" */
    @Volatile var sinkNow = ""

    /** Write the allowlist: the App writes /dev/micmask/targets.txt directly, via the injection service on failure; returns null = success */
    fun pushZygTargets(): String? {
        // 2.1.4: critical system processes (SystemUI, launcher, GMS…) are not written into the allowlist (the module loader also hard-refuses them)
        val text = TargetSpec.zygText(ZygDeny.allowed(zygTargets))
        val direct = ShmSink.writeTargets(text) ?: return null
        if (binder == null) return direct
        return runCatching {
            call(InjectorService.TX_SINK, { it.writeInt(2); it.writeString(text) }) { r -> if (r.readInt() == InjectorService.SINK_MAGIC) r.readString() else tr("Injection service is too old") }
        }.getOrElse { it.message ?: direct }
    }

    /** Reader-side status (one target process per line); empty when the service does not support it */
    fun zygConsumers(): String = runCatching {
        call(InjectorService.TX_SINK, { it.writeInt(3) }) { r -> if (r.readInt() == InjectorService.SINK_MAGIC) r.readString().orEmpty() else "" }
    }.getOrDefault("")

    /** Select the audio supply method before a live voice-change session starts (called on the injection-service thread): fall back to AudioPolicy when in-process supply conditions are unmet, logging the reason */
    private fun selectSink() {
        val want = zygMode
        val why = when {
            !want -> null
            !zygAvailable() -> zygUnavailableWhy()
            ZygDeny.allowed(zygTargets).isEmpty() -> tr("The in-process audio target list is empty")
            else -> null
        }
        val wantShm = want && why == null
        val text = if (wantShm) TargetSpec.zygText(ZygDeny.allowed(zygTargets)) else null
        if (wantShm) ShmSink.writeTargets(text!!)?.let { L.w("In-process feed: App failed to write the whitelist directly ($it), leaving it to the injector service") }
        val res = runCatching {
            call(InjectorService.TX_SINK, { it.writeInt(1); it.writeInt(if (wantShm) 1 else 0); it.writeString(text) }) { r ->
                if (r.readInt() != InjectorService.SINK_MAGIC) null else (r.readInt() to r.readString())
            }
        }.getOrNull()
        sinkNow = when {
            res == null -> { if (want) L.w("In-process feed: injector service too old (does not know feed modes), falling back to AudioPolicy injection"); "policy" }
            res.first == 1 -> {
                L.i("Feed mode: in-process feed (Zygisk module ${zygiskVersion()}), targets: ${zygTargets.sorted().joinToString()}")
                zygModuleMismatch?.let { L.w("In-process feed: $it") }
                // round5: per-user allowlists (package name@userId) need a new module loader to be recognized; legacy modules recognize only bare package names = load for all users of that package
                if (zygTargets.any { it.contains('@') } && !ShmSink.status().lineSequence().any { it.trim() == "targets_fmt=2" })
                    L.w("In-process feed: the module on this phone cannot distinguish users (status has no targets_fmt=2); checked apps load in every clone; takes effect after flashing this module version")
                "shm"
            }
            else -> { if (want) L.w("In-process feed unavailable, falling back to AudioPolicy injection: ${why ?: res.second ?: "?"}"); "policy" }
        }
    }

    /** Whether the App itself was granted MODIFY_AUDIO_ROUTING by the system (only when installed as a priv-app via the system-permission module) */
    fun privGranted(ctx: Context): Boolean = android.os.Build.VERSION.SDK_INT >= 29 &&
        ctx.checkSelfPermission("android.permission.MODIFY_AUDIO_ROUTING") == PackageManager.PERMISSION_GRANTED

    private fun startLocal(app: Context) {
        try {
            if (!privGranted(app)) { synchronized(pendingAfterBind) { pendingAfterBind.clear() }; setPhase(Phase.ERROR, notReadyMsg()); return }
            if (localSvc == null) {
                val ex = privHiddenApi()
                val cap = app.checkSelfPermission("android.permission.CAPTURE_AUDIO_OUTPUT") == PackageManager.PERMISSION_GRANTED
                val ai = app.applicationInfo
                L.i("MicInjector system-permission mode: uid=${android.os.Process.myUid()} routing permission=yes CAPTURE_AUDIO_OUTPUT=${if (cap) "yes" else "none"} " +
                    "system app=${(ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0} updated=${(ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0} hiddenAPI=$ex apk=${ai.sourceDir}")
                localSvc = InjectorService(app, true)
            }
            val s = localSvc!!
            main.post { conn.onServiceConnected(null, s) }
        } catch (t: Throwable) {
            L.e("MicInjector failed to start the injector service in system-permission mode", t)
            synchronized(pendingAfterBind) { pendingAfterBind.clear() }
            setPhase(Phase.ERROR, tr("Failed to start inject service: {0}", t.message))
        }
    }

    /**
     * Lift this process's hidden-API restrictions (AudioSystem.setA11yServicesUids etc. are not SystemApi).
     * The module already added the package to hidden-api-whitelisted-app (effective for system apps); this is only a fallback: meta-reflection on Android 9~10. Returns an explanatory text for the log
     */
    private fun privHiddenApi(): String {
        val direct = runCatching {
            val vm = Class.forName("dalvik.system.VMRuntime")
            val rt = vm.getMethod("getRuntime").invoke(null)
            vm.getMethod("setHiddenApiExemptions", Array<String>::class.java).invoke(rt, arrayOf("L"))
        }
        if (direct.isSuccess) return "Unlocked"
        val meta = runCatching {
            val forName = Class::class.java.getDeclaredMethod("forName", String::class.java)
            val getDm = Class::class.java.getDeclaredMethod("getDeclaredMethod", String::class.java, arrayOf<Class<*>>()::class.java)
            val vm = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
            val getRt = getDm.invoke(vm, "getRuntime", null) as java.lang.reflect.Method
            val setEx = getDm.invoke(vm, "setHiddenApiExemptions", arrayOf(Array<String>::class.java)) as java.lang.reflect.Method
            setEx.invoke(getRt.invoke(null), arrayOf("L") as Any)
        }
        return if (meta.isSuccess) "Unlocked (meta reflection)" else "Not unlocked (${direct.exceptionOrNull()?.javaClass?.simpleName}; depends on the module's allowlist)"
    }

    /** System-permission mode: run commands under the App's own identity (no shell/root privileges; diagnostics only) */
    private fun localExec(cmd: String): String = runCatching {
        val p = ProcessBuilder("sh", "-c", cmd).start()
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor(); out.trim()
    }.getOrElse { "ERR ${it.javaClass.simpleName}: ${it.message}" }

    /** For the settings page: run one command as shell (or root) identity and return the output */
    fun shellCmd(cmd: String): String = shell(cmd)

    /** Run a command as shell identity via Shizuku (newProcess is private in API 13, called by reflection) */
    private fun shell(cmd: String): String = if (privMode) localExec(cmd) else if (rootMode) suExec(cmd) else runCatching {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor(); out.trim()
    }.getOrElse { "ERR ${it.javaClass.simpleName}: ${it.message}" }

    /**
     * After an App restart, the leftover ":injector" shell process from the previous process sometimes stays alive and Shizuku's remove cannot clear it,
     * so the new bind waits forever for a callback (1.15 log: 3 failed connections, fixed only by re-authorizing). Clean up by process name directly.
     */
    private fun killStaleInjector(app: Context) { sweepInjectors(app, "Cold start / mode switch") }

    /** Current injection process's pid (reported by the injection process on TX_GUARD registration; -1 = unknown or legacy) */
    @Volatile var injPid = -1
        private set
    private val sweepLock = Any()

    /**
     * Clean up injection processes (exitstuck): find all <package name>:injector processes (except [keep]), first write a stop request (DIR/stop.<pid>,
     * the injection process watchdog unregisters injection and restores accessibility uids within ≤0.5 s, then kills itself), kill -9 after 2.5 s if still alive (AudioPolicy is unregistered by the system when the process dies).
     * Every pid, reason, and result is logged. Requires Shizuku / Root; system-permission mode has no separate process and returns directly. Summary shown to the user.
     */
    fun sweepInjectors(app: Context?, why: String, keep: Int = -1): String = synchronized(sweepLock) {
        if (privMode) return tr("System-permission mode has no separate injector process")
        if (!shizukuPermitted()) return if (rootMode) tr("Root access is required to stop injector processes") else tr("Shizuku authorization is required to stop injector processes")
        val pkg = app?.packageName ?: BuildConfig.APPLICATION_ID
        val dir = InjectorGuard.DIR
        val ps = shell("ps -A -o PID,USER,NAME | grep -F '$pkg:injector' | grep -v grep")
        if (ps.startsWith("ERR")) { L.w("Cleaning up injector processes [$why]: failed to list processes $ps"); return tr("Couldn't list processes: {0}", ps) }
        val rows = ps.lines().mapNotNull { l -> l.trim().split(Regex("\\s+")).takeIf { it.size >= 2 }?.let { a -> a[0].toIntOrNull()?.let { it to a[1] } } }
        val pids = rows.filter { it.first != keep }.map { it.first }
        if (pids.isEmpty()) {
            L.i("Cleaning up injector processes [$why]: no ${if (keep > 0) " (keeping current pid=$keep)" else ""}other injector processes")
            importGuardLog(app)
            return tr("No leftover injector processes")
        }
        expectExit("Cleaning up injector processes [$why]")
        L.w("Cleaning up injector processes [$why]: found ${rows.filter { it.first != keep }.joinToString { "pid=${it.first}(${it.second})" }}${if (keep > 0) ", keeping current pid=$keep" else ""}; sending a stop request first")
        shell("mkdir -p $dir; for p in ${pids.joinToString(" ")}; do echo app-sweep > $dir/stop.\$p; done")
        val t0 = android.os.SystemClock.elapsedRealtime()
        var left = pids
        while (left.isNotEmpty() && android.os.SystemClock.elapsedRealtime() - t0 < 2500) {
            Thread.sleep(250)
            val alive = shell("for p in ${left.joinToString(" ")}; do [ -d /proc/\$p ] && echo \$p; done").lines().mapNotNull { it.trim().toIntOrNull() }.toSet()
            left = left.filter { it in alive }
        }
        val graceful = pids - left.toSet()
        if (graceful.isNotEmpty()) L.i("Cleaning up injector processes [$why]: $graceful exited on its own after unregistering injection in response to the stop request (${android.os.SystemClock.elapsedRealtime() - t0}ms)")
        if (left.isNotEmpty()) {
            val r = shell("kill -9 ${left.joinToString(" ")} 2>&1")
            Thread.sleep(200)
            val still = shell("for p in ${left.joinToString(" ")}; do [ -d /proc/\$p ] && echo \$p; done").lines().mapNotNull { it.trim().toIntOrNull() }
            L.w("Cleaning up injector processes [$why]: $left did not exit within 2.5 s (old version or stuck), kill -9 sent ${r.ifEmpty { "ok" }}${if (still.isNotEmpty()) "; still alive: $still" else ""}")
        }
        shell("rm -f ${pids.joinToString(" ") { "$dir/stop.$it" }}")
        importGuardLog(app)
        if (keep < 0 || injPid in pids) { injPid = -1 }
        return tr("Stopped {0} injector process(es)", pids.size)
    }

    /**
     * Import cleanup records the injection process landed in files (records of its self-cleanup exits while the App was absent), clearing them after import;
     * callfail: also import crash records crash-<pid>.txt (Java uncaught exceptions, the previous abnormally-ended injection process's shell-side logcat), deleting them after import.
     * Called when the App connects to the injection service, at startup checks, on cleanup, and before log export.
     */
    fun importGuardLog(app: Context?) {
        if (privMode || !shizukuPermitted()) return
        val f = InjectorGuard.LOG
        val t = shell("[ -s $f ] && cat $f && : > $f")
        if (t.isNotBlank() && !t.startsWith("ERR")) t.lines().filter { it.isNotBlank() }.takeLast(100).forEach { L.i("Injector cleanup record: $it") }
        val dir = InjectorGuard.DIR
        val c = shell("for f in $dir/crash-*.txt; do [ -s \"\$f\" ] && { echo \"=== \$f\"; tail -n 400 \"\$f\"; }; rm -f \"\$f\"; done")
        if (c.isNotBlank() && !c.startsWith("ERR")) L.w("Injector crash / unclean-exit record (shell side):\n" + c.lines().takeLast(500).joinToString("\n"))
    }

    // ------------------------------------------------------------ callfail: injection-process death diagnostics (App side)

    /** Time of this connection (wall clock / boot clock), the most recent App → injection-service transaction code and its start time */
    @Volatile private var connWallMs = 0L
    @Volatile private var connElapsed = 0L
    @Volatile private var lastTx = 0
    @Volatile private var lastTxAt = 0L
    @Volatile private var deadNoted = false
    /** Set when the App itself lets the injection process exit / cleans up (disconnects within 5 s after this do not count as abnormal) */
    @Volatile private var expectExitUntil = 0L
    @Volatile private var expectWhy = ""
    private fun expectExit(why: String) { expectWhy = why; expectExitUntil = android.os.SystemClock.elapsedRealtime() + 5000 }

    /** Transaction code → name (TX_* constants in InjectorService's companion object, taken once by reflection) */
    private val txNames: Map<Int, String> by lazy {
        runCatching {
            InjectorService::class.java.declaredFields.filter { it.name.startsWith("TX_") && java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
                .associate { it.isAccessible = true; it.getInt(null) to it.name }
        }.getOrDefault(emptyMap())
    }
    private fun txName(code: Int) = if (code == 0) "(none)" else txNames[code] ?: "TX#$code"

    /** transact in call() threw DeadObjectException: record which transaction (detailed only once per connection) */
    private fun noteDead(code: Int, e: Throwable) {
        if (deadNoted) return
        deadNoted = true
        val since = if (connElapsed > 0) android.os.SystemClock.elapsedRealtime() - connElapsed else -1
        L.w("MicInjector call to ${txName(code)} failed: ${e.javaClass.simpleName}${e.message?.let { " ($it)" } ?: ""} — injector process is gone (pid=$injPid, connected for ${since}ms)")
    }

    /** Injection service disconnected: record the scene; when the App did not end it proactively, capture shell-side logcat / stdio / /proc in the background to judge how it died */
    private fun noteDisconnect() {
        val now = android.os.SystemClock.elapsedRealtime()
        val pid = injPid
        val expected = now < expectExitUntil
        val since = if (connElapsed > 0) now - connElapsed else -1
        L.w("MicInjector injector disconnect details: pid=$pid connected for ${since}ms, last call=${txName(lastTx)} (${if (lastTxAt > 0) "${now - lastTxAt}ms ago" else "-"})" +
            (if (expected) " expected ($expectWhy)" else " not ended by the App"))
        if (expected || privMode || connWallMs == 0L) return
        val since0 = connWallMs - 5000
        connWallMs = 0L
        val app = appCtx
        val viaShizuku = !connSelf && !rootMode
        Thread({ diagnoseDeath(app, pid, since0, viaShizuku) }, "injector-death").apply { isDaemon = true; start() }
    }

    private fun diagnoseDeath(app: Context?, pid: Int, sinceWallMs: Long, viaShizuku: Boolean = false) {
        runCatching {
            Thread.sleep(1200)   // Leave time for crash_dump / tombstoned to finish writing and lmkd to emit its log
            val dir = InjectorGuard.DIR
            val proc = if (pid > 0) shell("if [ -d /proc/$pid ]; then echo still_present; grep -E '^(Name|State|PPid|Uid)' /proc/$pid/status; else echo gone; fi").replace('\n', ' ') else "pid unknown (died before TX_GUARD)"
            val lc = shell(InjectorGuard.crashLogCmd(pid, sinceWallMs))
            val so = if (pid > 0) shell("tail -n 60 $dir/stdio.$pid.log 2>/dev/null") else ""
            val n = lc.lines().count { it.isNotBlank() && !it.startsWith("ERR") }
            L.w("MicInjector injector death diagnostics: pid=$pid /proc: $proc\n--- shell-side logcat ($n lines) ---\n" + lc.ifBlank { " (no match: no tombstone / lmkd / avc records; possibly kill -9 or the log buffer rolled)" } +
                (if (so.isNotBlank() && !so.startsWith("ERR")) "\n--- injector stdout/stderr tail ---\n$so" else ""))
            // alpha.32: an injection process started via the Shizuku user service died carrying a third-party compatible build's traits → remember it and use auto-start next time (show an explanation when auto-start fails too)
            if (viaShizuku && app != null && ShizukuCompatGate.isCompatDeath(lc + "\n" + so)) onCompatDeath(app)
            // Already captured by the App: delete its startup registration and stdio so the next injection process does not capture again
            if (pid > 0) shell("rm -f $dir/inj.$pid.start $dir/stdio.$pid.log")
            importGuardLog(app)
        }.onFailure { L.w("MicInjector injector death diagnostics failed: ${it.message}") }
    }

    /** Whether this App process already restarted the injection process over a build-identity mismatch (restart only once) */
    @Volatile private var buildRestarted = false

    /** Build identity reported by the injection process (TX_GUARD op 5); legacy versions do not know op 5 → null */
    private fun buildIdOf(b: IBinder): String? {
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            d.writeInt(5)
            if (!b.transact(InjectorService.TX_GUARD, d, r, 0)) return null
            r.readException()
            if (r.dataAvail() < 8 || r.readInt() != InjectorService.GUARD_MAGIC) return null
            r.readInt()
            return if (r.dataAvail() > 0) r.readString() else null
        } finally { d.recycle(); r.recycle() }
    }

    /** Let an injection process self-clean and exit (TX_GUARD EXIT); legacy versions that do not know it get TX_DISARM */
    private fun exitInjector(b: IBinder, why: String) {
        expectExit(why)
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            d.writeInt(2); d.writeString(why)
            b.transact(InjectorService.TX_GUARD, d, r, 0)
            r.readException()
            if (r.dataAvail() >= 8 && r.readInt() == InjectorService.GUARD_MAGIC) { L.i("MicInjector injector pid=${r.readInt()} self-cleaned and exited: $why"); return }
        } catch (t: Throwable) { L.w("MicInjector failed to ask the injector to exit: ${t.message}") } finally { d.recycle(); r.recycle() }
        runCatching { val d2 = Parcel.obtain(); val r2 = Parcel.obtain(); try { b.transact(InjectorService.TX_DISARM, d2, r2, 0) } finally { d2.recycle(); r2.recycle() } }
    }

    /**
     * At App start: injection processes left by the previous App process are all orphans (normally they exit themselves when the App dies); clear them and import cleanup records.
     * Wait at most about 8 s for the Shizuku binder / Root check to be ready; skip when the user has already started connecting to the injection service meanwhile (the connection flow clears them itself).
     */
    fun startupSweep(app: Context) {
        if (privMode || forceNormal) return
        Thread {
            var n = 0
            while (n++ < 32 && !shizukuPermitted()) Thread.sleep(250)
            if (!shizukuPermitted()) { L.i("Startup injector check: no ${if (rootMode) "Root" else "Shizuku"} authorization, skipping"); return@Thread }
            val go = java.util.concurrent.CountDownLatch(1)
            var run = false
            main.post {
                run = !staleCleared && binder == null && synchronized(pendingAfterBind) { pendingAfterBind.isEmpty() }
                if (run) staleCleared = true
                go.countDown()
            }
            go.await(2, java.util.concurrent.TimeUnit.SECONDS)
            if (run) sweepInjectors(app, "Checking leftovers at App startup") else L.i("Startup injector check: already connecting to the injector service, leaving cleanup to the connection flow")
        }.start()
    }

    /**
     * round11 P1-c: Settings "clear source-switch records". When an injection process is running, have it delete them (also clearing in-memory records); then delete the files again as shell identity (Shizuku / root) or in the App process (system-permission mode),
     * so it works even when no injection process is running. Result shown to the user.
     */
    fun clearSwitchRecords(app: Context): String {
        val names = listOf("tgt_silence_fail.txt", "voip_silence.txt")
        val viaSvc = if (binder == null) null else runCatching {
            call(InjectorService.TX_GUARD, { it.writeInt(4) }) { r -> if (r.dataAvail() >= 8 && r.readInt() == InjectorService.GUARD_MAGIC) { r.readInt(); if (r.dataAvail() > 0) r.readString() else null } else null }
        }.getOrNull()
        // System-permission mode: the injection service lives in the App process, records in no_backup/injector-models
        runCatching { names.forEach { File(File(app.noBackupFilesDir, "injector-models"), it).delete() } }
        val viaShell = if (!privMode && shizukuPermitted()) runCatching {
            shell("rm -f " + names.joinToString(" ") { "/data/local/tmp/micmask-models/$it" } + " && echo ok").trim()
        }.getOrNull() else null
        runCatching { clearShellNoRoute(app) }
        runCatching { clearShizukuCompat(app) }
        L.i("Clear source-switch records: injector=${viaSvc ?: "not connected / old version"} shell=${viaShell ?: "unavailable"}")
        return if (viaSvc != null || viaShell?.endsWith("ok") == true || privMode) tr("Sources reset; they'll be re-detected next time")
            else tr("No Shizuku / Root permission; can't reset sources")
    }

    /** Setting "stop injection": let the current one self-clean and exit first, then clear all injection processes (including stuck ones) */
    fun forceKillAll(app: Context): String {
        liveOn = false; micMuted = false; perfLine = ""; perfDetail = ""
        val b = binder
        if (b != null && b !is InjectorService) exitInjector(b, "User force-stop")
        else if (b is InjectorService) runCatching { call(InjectorService.TX_DISARM) { } }
        val r = sweepInjectors(app, "User force-stop")
        setPhase(Phase.IDLE, tr("Injection stopped; real microphone restored"))
        return r
    }

    /** Bind watchdog: when no connection within 8 s, forcibly remove the old service process (including legacy resident processes) and bind once more */
    private fun doBind(app: Context) {
        val attempt = ++bindAttempt
        L.i("MicInjector binding injector service, attempt ${attempt} version=${BuildConfig.VERSION_CODE}")
        runCatching { logShizukuServer(app) }
        runCatching { Shizuku.bindUserService(args(app), conn) }
            .onFailure { L.e("bindUserService", it); setPhase(Phase.ERROR, tr("Failed to start inject service: {0}", it.message)); return }
        // The first shell-process start after a fresh install/upgrade must compile-verify the whole APK's dex, possibly far beyond 5 s.
        // 1.15~1.17 removed and retried every 5 s, repeatedly killing the process that was starting → never connecting.
        // Now: keep waiting as long as the process exists (at most 40 s); rebind only when there is no process at all.
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun check(n: Int) {
            if (binder?.pingBinder() == true || bindAttempt != attempt) return
            Thread {
                val ps = shell("ps -A -o PID,NAME,S | grep -F '${app.packageName}:injector' | grep -v grep").replace('\n', ';')
                val waited = (android.os.SystemClock.elapsedRealtime() - t0) / 1000
                main.post {
                    if (binder?.pingBinder() == true || bindAttempt != attempt) return@post
                    L.i("MicInjector waiting for injector service ${waited}s processes: ${ps.ifEmpty { "none" }}")
                    when {
                        waited >= 30 || (ps.isEmpty() && waited >= 12 && selfLaunched) -> {
                            L.w("MicInjector injector service did not connect (attempt ${attempt}, ${waited}s)")
                            synchronized(pendingAfterBind) { pendingAfterBind.clear() }
                            setPhase(Phase.ERROR, tr("Can't connect to the inject service: stop and restart the service in Shizuku, then retry"))
                            Thread { val sl = shell("tail -n 40 /data/local/tmp/micmask-models/shellmain.log"); L.w("MicInjector auto-start log: $sl"); val spid = Regex("pid=(\\d+)").find(sl)?.groupValues?.get(1); if (spid != null) L.w("MicInjector auto-started process system log:\n" + shell("logcat -d -t 2000 | grep -E ' $spid |$spid\\]|pid=$spid|pid $spid|\\($spid\\)' | tail -n 60")); L.w("MicInjector system log:\n" + shell("logcat -d -t 400 | grep -i -E 'shizuku|micmask|injector|app_process|UserService|AndroidRuntime' | tail -n 80")) }.start()
                        }
                        ps.isEmpty() && waited >= 4 && !selfLaunched -> {
                            L.w("MicInjector ${waited}s and Shizuku did not start the injector, switching to auto-start")
                            selfLaunched = true
                            runCatching { Shizuku.unbindUserService(args(app), conn, true) }
                            Thread { selfLaunch(app) }.start()
                            main.postDelayed({ check(n + 1) }, 2500)
                        }
                        else -> {
                            if (n == 1) setPhase(Phase.CONNECTING, tr("First start of the inject service is slow, please wait…"))
                            main.postDelayed({ check(n + 1) }, 2500)
                        }
                    }
                }
            }.start()
        }
        main.postDelayed({ check(0) }, 2500)
    }

    // ------------------------------------------------------------ external

    /** Target App's uid; -1 when not installed */
    fun uidOf(ctx: Context, pkg: String): Int = runCatching {
        ctx.packageManager.getApplicationInfo(pkg, 0).uid
    }.getOrDefault(-1)

    /** round5: a package's appId (findable even when not installed in the primary space, only in a clone: MATCH_UNINSTALLED_PACKAGES); -1 when not found */
    fun appIdOf(ctx: Context, pkg: String): Int {
        val u = uidOf(ctx, pkg).takeIf { it >= 0 }
            ?: runCatching { ctx.packageManager.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES).uid }.getOrDefault(-1)
        return if (u < 0) -1 else CloneUids.appId(u)
    }
    /** The user the App itself is in ("primary space") */
    fun myUserId(): Int = CloneUids.userId(android.os.Process.myUid())

    /** round5: target-configuration parse result: uids to send to the injection side, user filter (appId → allowed users, null = unrestricted), entries not found */
    class Targets(val uids: IntArray, val filter: Map<Int, Set<Int>?>, val missing: List<String>)

    /** Target configuration (comma-separated: package name / package name@userId, see [TargetSpec]) → uid list + user filter */
    fun resolveTargets(ctx: Context, spec: String): Targets {
        val me = myUserId()
        val uids = LinkedHashSet<Int>(); val filter = LinkedHashMap<Int, Set<Int>?>(); val missing = ArrayList<String>()
        for ((pkg, users) in TargetSpec.userFilter(TargetSpec.tokens(spec))) {
            val aid = appIdOf(ctx, pkg)
            if (aid < 0) { missing += pkg; continue }
            if (users == null) {
                // Legacy config (bare package names): primary-space uids, with the injection side topping up all clones by package name (same as before round5)
                uids += uidOf(ctx, pkg).takeIf { it >= 0 } ?: CloneUids.uidOf(me, aid)
                filter[aid] = null
            } else {
                users.sorted().forEach { uids += CloneUids.uidOf(it, aid) }
                filter[aid] = if (filter.containsKey(aid) && filter[aid] == null) null else (filter[aid].orEmpty() + users)
            }
        }
        return Targets(uids.toIntArray(), filter, missing)
    }

    /** Send the user filter (for the next arm); ignored when a legacy injection service does not recognize it */
    private fun sendTargetUsers(filter: Map<Int, Set<Int>?>) {
        runCatching { call(InjectorService.TX_TARGET_USERS, { p ->
            p.writeInt(filter.size)
            filter.forEach { (aid, us) -> p.writeInt(aid); if (us == null) p.writeInt(-1) else { p.writeInt(us.size); us.forEach { p.writeInt(it) } } }
        }) { } }.onFailure { L.w("MicInjector failed to send the target user filter: ${it.message}") }
    }

    /** Truncate target uids on the App side (injection-side cap [TargetWire.MAX]): log and Toast a hint when exceeded */
    private fun clampUids(app: Context, uids: IntArray): IntArray {
        val (keep, cut) = TargetWire.clamp(uids)
        if (cut > 0) {
            L.w("MicInjector target uids ${uids.size} items, exceeding the limit ${TargetWire.MAX}, taking over only the first ${keep.size} (dropped $cut)")
            main.post { android.widget.Toast.makeText(app, tr("Too many target apps ({0}); only the first {1} are taken over. Consider using \"Auto detect\"", uids.size, keep.size), android.widget.Toast.LENGTH_LONG).show() }
        }
        return keep
    }

    /** round5: installed apps of each user other than the primary space, for the "specified app" clone listing. [UserApps.kind] — see [CloneUids.userKind] */
    class UserApps(val id: Int, val kind: Int, val pkgs: List<String>)

    /**
     * Ask the injection service first (shell / root can query across users, including MIUI dual-app 999), then top up same-profile-group users via LauncherApps (work profiles, AOSP clone profiles).
     * Only the latter is available when the injection service is not connected. Blocking call; do not use on the main thread.
     */
    fun userApps(ctx: Context): List<UserApps> {
        val me = myUserId()
        val m = LinkedHashMap<Int, Pair<Int, LinkedHashSet<String>>>()
        // Authorized but the injection service has not connected yet: connect once (wait at most 4 s); users outside a profile group such as MIUI dual-app 999 are visible only to the injection service
        if (binder == null && shizukuGranted()) runCatching {
            val l = java.util.concurrent.CountDownLatch(1)
            ensureBound(ctx.applicationContext) { l.countDown() }
            l.await(4, java.util.concurrent.TimeUnit.SECONDS)
        }
        if (binder != null) runCatching {
            call(InjectorService.TX_USER_APPS, { it.writeInt(me) }) { r ->
                if (r.dataAvail() >= 8 && r.readInt() == InjectorService.USER_APPS_MAGIC) {
                    repeat(r.readInt()) {
                        val id = r.readInt(); val flags = r.readInt(); val type = r.readString(); val name = r.readString()
                        val n = r.readInt(); val pk = LinkedHashSet<String>(); repeat(n) { r.readString()?.let { pk += it } }
                        m[id] = CloneUids.userKind(id, me, flags, type, name) to pk
                    }
                }
            }
        }.onFailure { L.w("MicInjector failed to query clone apps from the injector service: ${it.message}") }
        runCatching {
            val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
            val um = ctx.getSystemService(Context.USER_SERVICE) as android.os.UserManager
            for (h in um.userProfiles) {
                val id = h.hashCode(); if (id == me) continue
                val type = if (android.os.Build.VERSION.SDK_INT >= 35) runCatching { la.getLauncherUserInfo(h)?.userType }.getOrNull() else null
                val pk = la.getActivityList(null, h).map { it.applicationInfo.packageName }
                val cur = m[id]
                if (cur == null) m[id] = CloneUids.userKind(id, me, 0, type, null) to LinkedHashSet(pk)
                else cur.second += pk
            }
        }.onFailure { L.w("MicInjector LauncherApps profile-app query failed: ${it.message}") }
        return m.map { (id, v) -> UserApps(id, v.first, v.second.toList()) }
    }

    /**
     * Load [wav] and take over the target App's microphone. Playback starts automatically when the target starts recording, and the real microphone is restored automatically when recording ends.
     * Returns immediately; the result goes through [onPhase].
     */
    fun inject(ctx: Context, wav: File, targetPkg: String, timeoutMs: Long = 60_000L) {
        val app = ctx.applicationContext
        val tg = resolveTargets(app, targetPkg)
        val uids = if (scopeAuto) IntArray(0) else clampUids(app, tg.uids)
        if (uids.isEmpty() && !scopeAuto) { setPhase(Phase.ERROR, tr("Couldn't find target app: {0}", targetPkg)); return }
        ensureBound(app) {
            Thread {
                try {
                    val raw = toPcm48kStereo(app, wav)
                    val loaded = loadPcm(raw)
                    raw.delete()
                    if (loaded <= 0) { setPhase(Phase.ERROR, tr("Failed to load voice")); return@Thread }
                    if (!scopeAuto) sendTargetUsers(tg.filter)
                    val err = arm(uids, timeoutMs, auto = true)
                    if (err != null) { setPhase(Phase.ERROR, err); return@Thread }
                    setPhase(Phase.WAITING, tr("Took over the microphone ({0} apps). Now hold to talk", uids.size))
                    pollUntilIdle()
                } catch (t: Throwable) {
                    L.e("MicInjector injection failed", t)
                    setPhase(Phase.ERROR, tr("Injection failed: {0}", t.message))
                }
            }.start()
        }
    }

    // ------------------------------------------------------------ live voice change

    @Volatile var liveOn = false
        private set

    /** Start live voice change: real mic → pitch shift → continuously inject [targetPkg] (multiple packages comma-separated). [status] reports running-state text. */
    fun startLive(ctx: Context, targetPkg: String, semis: Float, source: Int, external: Boolean = false, primeMs: Int = 100, rvcInShell: Boolean = false, linkRx: Boolean = false, status: (String) -> Unit) {
        val app = ctx.applicationContext
        // round5: targets may carry a user (package name@userId, per-user clone selection); a legacy bare package name = primary space + all clones
        val tg = resolveTargets(app, targetPkg)
        if (tg.missing.isNotEmpty() && !scopeAuto) L.i("MicInjector target apps not installed on this device: ${tg.missing.joinToString()}")
        val uids0 = if (scopeAuto) IntArray(0) else tg.uids
        // round7 N12: system apps (system telephony com.android.phone / incallui etc., uid < 10000) cannot be taken over by injection; filter them on the App side first with a plain-language hint
        val sys = uids0.filter { CloneUids.appId(it) < 10000 }
        val uids = clampUids(app, uids0.filter { CloneUids.appId(it) >= 10000 }.toIntArray())
        if (sys.isNotEmpty()) L.w("MicInjector targets contain system apps uid=${sys.joinToString()} (e.g. the system dialer); voice changing is unsupported, skipped")
        if (uids.isEmpty() && !scopeAuto) {
            val msg = if (sys.isNotEmpty()) tr("System apps such as the phone dialer (carrier calls) cannot be voice-changed; only internet voice in apps like WeChat, QQ and games is supported") else tr("Couldn't find target app: {0}", targetPkg)
            L.w("MicInjector live voice changing did not start: $msg")
            status(tr("Failed to start: {0}", msg)); return
        }
        if (!shizukuGranted()) { status(notReadyMsg()); return }
        // alpha.32: this device's shell is already remembered to lack audio-routing permission (same device + same authorization mode + same version) → do not start injection again; show an explanation (entrances such as link receive that bypass the toggleLive UI)
        if (shellRouteBlocked(app)) {
            L.i("MicInjector live voice changing did not start: remembered that this device's shell lacks MODIFY_AUDIO_ROUTING (${routeGateMode()}); injection will not be started")
            main.post { onShellNoRoute?.invoke() }
            status(tr("Failed to start: {0}", tr("This phone's system doesn't allow Shizuku / adb to inject into the microphone"))); return
        }
        if (shizukuCompatBlocked(app)) {
            L.i("MicInjector live voice changing did not start: remembered that this device uses a third-party Shizuku compat build and auto-start also fails (${shizukuCompatKey(app)}); injection will not be started")
            main.post { onShizukuCompat?.invoke(true) }
            status(tr("Failed to start: {0}", tr("This Shizuku isn't the official one"))); return
        }
        // System-permission mode records the real mic in the App process and needs the App's own recording permission (Shizuku/ROOT modes record via shell and do not need it)
        if (privMode && app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status(tr("System permission mode needs the microphone permission: allow MicMask to use the microphone in system settings")); return
        }
        ensureBound(app) {
            Thread {
                // The link-receive toggle is sent every time (a legacy shell ignores it), ensuring ordinary / AI voice change does not reuse the previous receive setting
                runCatching { call(InjectorService.TX_LINK, { it.writeInt(1); it.writeInt(if (linkRx) 1 else 0) }) { } }
                selectSink()
                if (!scopeAuto) sendTargetUsers(tg.filter)
                val err = runCatching {
                    call(InjectorService.TX_LIVE_START, {
                        // round5: the header (uid list + semis / recording source / AI flag) is uniformly encoded with TargetWire; the injection side reads all n of them
                        TargetWire.writeLiveHead(ParcelWire(it), TargetWire.LiveHead(uids, semis, source or (if (recCompat) InjectorService.REC_COMPAT_FLAG else 0), external, primeMs, rvcInShell))
                        writeTune(it)
                    }) { r -> r.readString() }
                }.getOrElse { it.message ?: tr("Call failed") }
                if (err != null) {
                    if (ShellRouteGate.isRoutingErr(err) && !privMode) rememberShellNoRoute(app)
                    main.post { status(tr("Failed to start: {0}", err)) }; setPhase(Phase.ERROR, tr("Live voice changing failed to start: {0}", err)); return@Thread
                }
                recPathNow = ""; underNow = -1L; stuckFired = false; echoFired = false
                latReset()
                liveOn = true
                if (muteCarry && android.os.SystemClock.elapsedRealtime() - muteCarryAt > 5000) muteCarry = false
                if (muteCarry) { muteCarry = false; setMicMute(true)?.let { L.w("Mic temp mute: failed to carry over after restarting voice change ($it)") } ?: L.i("Mic temp mute: internal voice-change restart, mute carried over") }
                var lastBench = ""
                setPhase(Phase.LIVE, tr("Live voice changing"))
                while (liveOn) {
                    val s = status()
                    val kv = s.split("|").mapNotNull { p -> p.split("=", limit = 2).takeIf { it.size == 2 } }
                        .associate { it[0] to it[1] }
                    if (kv["phase"] != "LIVE") {
                        liveOn = false; micMuted = false; perfLine = ""; perfDetail = ""
                        val e = kv["err"].orEmpty()
                        main.post { status(if (e.isNotEmpty()) tr("Stopped: {0}", e) else tr("Stopped")) }
                        setPhase(if (e.isNotEmpty()) Phase.ERROR else Phase.IDLE, if (e.isNotEmpty()) e else tr("Live voice changing stopped"))
                        break
                    }
                    engGen = kv["gen"]?.toIntOrNull() ?: -1
                    kv["muted"]?.let { micMuted = it == "1" }
                    engState = kv["eng"].orEmpty()
                    noteCorrupt(engState)
                    // round7 R1: the injection process reports inference loading stuck (engineLock without progress for 30 s) → hand over to the UI to auto-restart the injection process (triggered once per voice-change session)
                    // Loudspeaker-echo risk (judged by shell, at most once per voice-change session) → UI dialog / Toast ("do not hint again" is managed by the UI)
                    if (kv["echo"] == "1" && !echoFired) { echoFired = true; L.i("MicInjector injector reported loudspeaker echo risk"); main.post { onEchoRisk?.invoke() } }
                    if (kv["stuck"] == "1" && !stuckFired) { stuckFired = true; L.w("MicInjector injector reported stuck inference loading; restarting the injector automatically"); main.post { onEngineStuck?.invoke() } }
                    benchNow = kv["bench"].orEmpty()
                    kv["recPath"]?.takeIf { it.isNotEmpty() }?.let { recPathNow = it }
                    kv["under"]?.toLongOrNull()?.let { underNow = it }
                    kv["bench"]?.takeIf { it.isNotEmpty() && it != lastBench }?.let { b -> lastBench = b; onBench?.invoke(b) }
                    perfOf(kv)
                    main.post { status((modeLabel ?: if (external) tr("AI Voice") else tr("Basic Voice")) + (if (kv["sink"] == "shm") tr(" · in-process audio") else "") + tr(" · Mic level {0} · Target recording={1} · Buffer {2} ms · Underruns {3}", kv["live"], kv["recs"], (kv["outBuf"]?.toIntOrNull() ?: 0) / 48, kv["under"]) + (kv["eng"]?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: statusExtra?.invoke()?.let { " · $it" } ?: "") +
                        // Shell-side micHint strings verbatim (for i18n_check): tr("No microphone data, rebuilding the recorder") tr("Captured pure silence (the mic may be muted by the system or in use)") tr("Mic muted by the system (another app may be recording)") tr("A call app took over the noise-reduction mic; switched to the raw mic automatically") tr("The mic is only picking up silence; switching recording method") tr("The mic is only picking up silence: check the system mic permission/privacy toggle, or change the recording method in Settings")
                        // alpha.18 source-switch hints: tr("Target app was muted by the system; switched to: raw mic + accessibility registration") tr("Target app was muted by the system; switched to: accessibility recording") tr("Target app was muted by the system; switched to: unprocessed mic + accessibility registration") tr("Target app was muted by the system; switched to: raw mic") tr("Target app is still muted by the system: none of the recording methods tried could lift it") tr("This phone's recording was routed into the injection channel; switched to the raw mic")
                        // round11（alpha.23）：tr("Bluetooth headset mic is silent; rebuilding") tr("Bluetooth headset mic is silent (the system didn't open the call link); switched to the phone mic")
                        // round9（alpha.21）：tr("This phone's system recorder is muted by the system while MicMask uses the mic; use Link instead (PC sends the changed voice, phone only receives and injects)") tr("This app is muted by the system while MicMask uses the mic (switching recording methods doesn't help); use Link instead (PC sends the changed voice, phone only receives and injects)")
                        (if (sinkNow == "shm") zygModuleMismatch?.let { "\n⚠ $it" } ?: "" else "") +
                        (kv["mic"]?.takeIf { it.isNotEmpty() }?.let { "\n⚠ " + if (it.startsWith(InjectorService.ZYG_HINT_PREFIX)) tr("{0} is recording but not connected to the in-process feed: restart these apps (Settings › In-process feed target apps can restart them in one tap)", it.removePrefix(InjectorService.ZYG_HINT_PREFIX)) else tr(it) + (if (it.contains("use Link instead")) tr(" (If this is wrong, e.g. after changing headsets or updating the system: Settings › Other › Reset sources)") else "") } ?: "") +
                        // Shell-side note strings verbatim (2.1.1-alpha.6, for i18n_check): tr("The injection channel stopped taking audio (maybe taken over by a game or the system); rebuilding") tr("Voice focus: this device is not fast enough; downgraded") tr("This voice has no Standard (0.3 s) model; running with 0.5 s blocks, so latency is higher. Re-download the voice to fix it") tr("This voice has no Power-saving (0.5 s) model; running at Standard")
                        (kv["note"]?.takeIf { it.isNotEmpty() }?.let { "\n⚠ " + tr(it) } ?: "")) }
                    Thread.sleep(300)
                }
            }.start()
        }
    }

    /** round7 R1: handling for stuck inference loading (UI setting: restart the injection process and restart voice change) */
    @Volatile var onEngineStuck: (() -> Unit)? = null
    /** Loudspeaker-echo risk (loudspeaker + target continuously recording + another app playing): callback at most once per voice-change session */
    @Volatile var onEchoRisk: (() -> Unit)? = null

    // ------------------------------------------------------------ memory of "shell lacks audio-routing permission" (alpha.32)

    /** Callback (main thread) when "shell lacks MODIFY_AUDIO_ROUTING" is first detected, or blocked again after being remembered; the UI shows an explanation */
    @Volatile var onShellNoRoute: (() -> Unit)? = null

    private fun routeStore(ctx: Context) = object : ShellRouteGate.Store {
        private val sp = com.taocrypt.micmask.Prefs.main(ctx)
        override fun get(): String? = sp.getString(ShellRouteGate.PREF, null)
        override fun set(v: String?) { if (v == null) sp.edit().remove(ShellRouteGate.PREF).apply() else sp.edit().putString(ShellRouteGate.PREF, v).apply() }
    }

    /** Current authorization mode (priv / root / shizuku, plus +shm when in-process supply is on), consistent with [selectSink]'s judgment */
    fun routeGateMode(): String = ShellRouteGate.mode(privMode, rootMode, zygMode && zygTargets.isNotEmpty() && zygAvailable())

    private fun routeGateKey(): String = ShellRouteGate.key(android.os.Build.FINGERPRINT.orEmpty(), routeGateMode(), BuildConfig.VERSION_CODE)

    /** This device is already remembered to lack shell audio-routing permission under the current mode → true; clears and logs one line when the record has expired (mode change / upgrade / system upgrade) */
    fun shellRouteBlocked(ctx: Context): Boolean {
        val key = routeGateKey()
        val store = routeStore(ctx.applicationContext ?: ctx)
        val old = store.get()
        return when (ShellRouteGate.check(store, key)) {
            ShellRouteGate.Check.BLOCKED -> true
            ShellRouteGate.Check.CLEARED -> { L.i("MicInjector authorization mode or version changed ($old → $key), cleared the \"shell lacks audio routing permission\" record, re-detecting"); false }
            ShellRouteGate.Check.NONE -> false
        }
    }

    private fun rememberShellNoRoute(ctx: Context) {
        val key = routeGateKey()
        if (!ShellRouteGate.gated(routeGateMode())) return
        ShellRouteGate.remember(routeStore(ctx.applicationContext ?: ctx), key)
        L.w("MicInjector remembered: this device's shell lacks MODIFY_AUDIO_ROUTING ($key); in this mode tapping Start will show the explanation directly and not start injection; re-detected after changing authorization mode or upgrading the App")
        main.post { onShellNoRoute?.invoke() }
    }

    /** Also cleared by the Settings "reset source switching" action (gives the user a manual re-detection entrance) */
    fun clearShellNoRoute(ctx: Context) { ShellRouteGate.clear(routeStore(ctx.applicationContext ?: ctx)) }

    // ------------------------------------------------------------ third-party Shizuku compatible builds (alpha.32)

    /** Callback (main thread) when a compatible build is detected: false = just detected, use auto-start next time (the UI hints to tap once more); true = auto-start fails too, show an explanation */
    @Volatile var onShizukuCompat: ((blocked: Boolean) -> Unit)? = null
    /** The next onServiceConnected comes from auto-start (ShellBinderProvider); whether the current connection came from auto-start / in-App-process */
    @Volatile private var nextConnSelf = false
    @Volatile private var connSelf = false

    private fun shizukuCompatStore(ctx: Context) = object : ShellRouteGate.Store {
        private val sp = com.taocrypt.micmask.Prefs.main(ctx.applicationContext ?: ctx)
        override fun get(): String? = sp.getString(ShizukuCompatGate.PREF, null)
        override fun set(v: String?) { if (v == null) sp.edit().remove(ShizukuCompatGate.PREF).apply() else sp.edit().putString(ShizukuCompatGate.PREF, v).apply() }
    }

    /** Official Shizuku manager's install stamp (versionCode@install/update time; none when not installed): when swapped to the official build the key changes and the record expires */
    private fun shizukuManagerStamp(ctx: Context): String = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ShizukuCompatGate.OFFICIAL_PKG, 0)
        "${if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()}@${pi.lastUpdateTime}"
    }.getOrDefault("none")

    private fun shizukuCompatKey(ctx: Context): String = ShizukuCompatGate.key(android.os.Build.FINGERPRINT.orEmpty(),
        ShizukuCompatGate.mode(privMode, rootMode), BuildConfig.VERSION_CODE, shizukuManagerStamp(ctx))

    private fun shizukuCompatCheck(ctx: Context): ShizukuCompatGate.Check {
        val store = shizukuCompatStore(ctx)
        val old = store.get()
        val key = shizukuCompatKey(ctx)
        return ShizukuCompatGate.check(store, key).also {
            if (it == ShizukuCompatGate.Check.CLEARED) L.i("MicInjector authorization mode, App version or Shizuku changed ($old → $key), cleared the third-party Shizuku compat record, re-detecting")
        }
    }

    /** This device is already remembered as a third-party Shizuku compatible build and auto-start fails too → true (same device + Shizuku mode + same version + same Shizuku manager) */
    fun shizukuCompatBlocked(ctx: Context): Boolean = !privMode && !rootMode && shizukuCompatCheck(ctx) == ShizukuCompatGate.Check.BLOCKED

    private fun onCompatDeath(ctx: Context) {
        val key = shizukuCompatKey(ctx)
        val store = shizukuCompatStore(ctx)
        val before = ShizukuCompatGate.check(store, key)
        val now = ShizukuCompatGate.onCompatDeath(store, key)
        if (now == ShizukuCompatGate.Check.SELF && before != ShizukuCompatGate.Check.SELF) {
            L.w("MicInjector detected a third-party Shizuku compat build (its launcher UserServiceStarter exits when it cannot read moe.shizuku.api.BinderContainer after handing back the binder, ending the injector): remembering ($key); next time use an auto-started injector to bypass its user service; if auto-start also fails, show the explanation")
            main.post { onShizukuCompat?.invoke(false) }
        } else L.i("MicInjector injector ended with third-party Shizuku compat-build characteristics (recorded stage: $now)")
    }

    fun clearShizukuCompat(ctx: Context) { ShizukuCompatGate.clear(shizukuCompatStore(ctx)) }

    @Volatile private var shzInfoLogged = false
    /** Diagnostics: Shizuku server info (a compatible build may copy these values; not used for judgment, log only; once per App process) */
    private fun logShizukuServer(ctx: Context) {
        if (shzInfoLogged) return
        shzInfoLogged = true
        val v = runCatching { Shizuku.getVersion() }.getOrDefault(-1)
        val patch = runCatching { Shizuku.getServerPatchVersion() }.getOrDefault(-1)
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        val se = runCatching { Shizuku.getSELinuxContext() }.getOrNull() ?: "?"
        L.i("MicInjector Shizuku server: version=$v patch=$patch uid=$uid selinux=$se official manager (${ShizukuCompatGate.OFFICIAL_PKG})=${shizukuManagerStamp(ctx)}")
    }
    @Volatile private var echoFired = false
    @Volatile private var stuckFired = false
    /** round7 N14: notify the UI when the injection process reports "model file corrupted: <file name>" (once per file) */
    @Volatile var onModelCorrupt: ((String) -> Unit)? = null
    private val corruptSeen = java.util.Collections.synchronizedSet(HashSet<String>())
    fun noteCorrupt(text: String?) {
        val name = Regex("Model file corrupted:\\s*([^,\\s]+)").find(text ?: return)?.groupValues?.get(1) ?: return
        if (corruptSeen.add(name)) { L.w("MicInjector model file corrupt: $name"); main.post { onModelCorrupt?.invoke(name) } }
    }

    /**
     * round7 R1: inference loading stuck → let the current injection process self-clean and exit, clearing all injection processes; the UI then restarts voice change (launching a new injection process).
     * Blocking call; do not use on the main thread.
     */
    fun recycleStuck(app: Context, why: String) {
        liveOn = false; micMuted = false; perfLine = ""; perfDetail = ""
        val b = binder
        binder = null
        if (b != null && b !is InjectorService) exitInjector(b, why) else if (b is InjectorService) runCatching { val d = Parcel.obtain(); val r = Parcel.obtain(); try { b.transact(InjectorService.TX_DISARM, d, r, 0) } finally { d.recycle(); r.recycle() } }
        if (!privMode) sweepInjectors(app, why)
        setPhase(Phase.IDLE, tr("Inference got stuck; the injection service was restarted"))
    }

    /** Status-line performance summary (approx. latency / real-time rate, criteria in perfOf) and the expanded per-stage details; empty in non-AI modes */
    @Volatile var perfLine = ""
    @Volatile var perfDetail = ""
    /** latency-help: block length / real-time rate (-1 = no inference blocks) / approx. latency of the most recent status, plus "smooth / slow" (null = no data) */
    @Volatile var perfBlk = 0L
    @Volatile var perfRtf = -1f
    @Volatile var perfEst = 0L
    @Volatile var perfFluent: Boolean? = null
    /** latency-help: latency statistics of this voice-change session (kept after stopping until the next start), accumulated separately for App foreground / background */
    val latStats = com.taocrypt.micmask.LatencyStats()
    @Volatile private var latFg: Boolean? = null
    private fun latFeed(blk: Long, est: Long, rtf: Float, p: Map<String, Long>, kv: Map<String, String>) {
        val fg = com.taocrypt.micmask.AppFg.fg
        val now = System.currentTimeMillis()
        val prev = latFg
        if (prev != null && prev != fg) L.i("Latency stats ${if (prev) "foreground→background" else "background→foreground"}: foreground=${com.taocrypt.micmask.LatencyAdvisor.phase(latStats.phase(true))} background=${com.taocrypt.micmask.LatencyAdvisor.phase(latStats.phase(false))}")
        latFg = fg
        latStats.add(now, fg, est, rtf, p["drop"] ?: -1L, kv["under"]?.toLongOrNull() ?: -1L)
        perfBlk = blk; perfRtf = rtf; perfEst = est
        perfFluent = if (rtf < 0f) null else com.taocrypt.micmask.LatencyAdvisor.fluent(rtf, latStats.recentDrops(now))
    }
    /** Clear foreground/background statistics when a new live voice-change session starts */
    private fun latReset() { latStats.reset(); latFg = null; perfBlk = 0L; perfRtf = -1f; perfEst = 0L; perfFluent = null }
    /** 2.1.4-alpha.2: target app reported by the injection service as "dropping many blocks and frequency-limited" (status field slow=), null when none */
    @Volatile var slowApp: com.taocrypt.micmask.SlowAppInfo? = null
    private var slowLogged = ""
    /** Package name → app name (falls back to the package name when unavailable) */
    private val labelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun appLabel(pkg: String): String = labelCache[pkg] ?: runCatching {
        val pm = appCtx?.packageManager ?: return pkg
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg }
    }.getOrDefault(pkg).also { labelCache[pkg] = it }
    private fun perfOf(kv: Map<String, String>) {
        val sa = com.taocrypt.micmask.SlowAppInfo.parse(kv["slow"])
        slowApp = sa
        val sk = kv["slow"].orEmpty()
        if (sk != slowLogged) { slowLogged = sk; if (sa != null) L.w("Throttling hint: ${sa.pkg} drops blocks while recording in the foreground: ${sa.dropPct}%, big cores ~${sa.bigMhz} MHz (% of peak ${sa.freqPct}%), scheduling=${if (sa.sched27) "v27" else "PR #3"}") else L.i("Throttling hint: cleared") }
        val slowTail = sa?.let { " · " + tr("{0} is throttled while recording, tap \"Latency too high?\"", appLabel(it.pkg)) }.orEmpty()
        val p = kv["perf"].orEmpty().split(";").mapNotNull { it.split(":", limit = 2).takeIf { a -> a.size == 2 } }.associate { it[0] to (it[1].toLongOrNull() ?: 0L) }
        val ob = (kv["outBuf"]?.toIntOrNull() ?: 0) / 48
        val blk = p["blk"] ?: 0L
        if (blk <= 0L) { perfLine = ""; perfDetail = ""; perfRtf = -1f; perfFluent = null; return }
        if ((p["n"] ?: 0L) == 0L) {
            latFeed(blk, 0L, -1f, p, kv)
            perfLine = tr("Waiting for speech… · Block {0} ms", blk) + slowTail
            perfDetail = tr("Output buffer {0} ms · Underruns {1} · Mic {2} · Recording apps {3}", ob, kv["under"], kv["live"], kv["recs"])
            return
        }
        val feat = p["feat"] ?: 0L; val syn = p["syn"] ?: 0L; val lag = p["lag"] ?: 0L
        val work = p["work"] ?: maxOf(feat, syn)
        // 2.1.4-alpha.2: v27 scheduling corrects dropped blocks when in-flight is full by "processed / required" (legacy services do not report wn/wdrop → original criteria)
        val rtf = com.taocrypt.micmask.LatencyAdvisor.effectiveRtf(work, blk, p["wn"] ?: 0L, p["wdrop"] ?: 0L)
        val pending = kv["pendingAudioSamples"]?.toLongOrNull()?.takeIf { it >= 0 }
        // ui/merge-29: the first line returns to alpha.27's plain wording "approx. latency · real-time rate", but computed from PR #3's new data:
        // approx. latency = block length + block-ready-to-push + to-mixer queued (use the output buffer instead when a legacy service does not report queued); real-time rate = stage load ÷ block length. New-version details go into the first line of the expanded details
        // after-212a6: "to-mixer queued" is the "recorded − played" computed from the mic-open start point, already including block length and processing time, so adding blk+lag double-counts (vivo measured showing 1100,
        // after a hot-switch the generation mismatch fell back to output-buffer criteria and showed 700+, looking like "hot-switch lowered latency"). Unified as block length + ready-to-push + output buffer, same criteria for cold start and hot-switch
        // The formant "envelope (experimental)" adds 30 ms of algorithm latency before pushing (fmLat, 0 when bypassed and not reported)
        val fmLat = p["fmLat"] ?: 0L
        val est = blk + lag + ob.toLong() + fmLat
        latFeed(blk, est, rtf, p, kv)
        perfLine = tr("Latency ≈{0} ms · RTF {1}", est, "%.2f".format(rtf)) + (if (rtf > 0.9f) " ⚠" else "") + slowTail
        perfDetail = listOf(
            if (pending != null) tr("{0} ms pending before mixer · Stage load {1} ms ({2}× block)", pending / 48, work, "%.2f".format(rtf))
            else tr("Stage load {0} ms · Block {1} ms", work, blk),
            tr("Features {0} / {1} ms (median/p95)", feat, p["fp95"]),
            tr("Synthesis {0} / {1} ms (median/p95)", syn, p["sp95"]),
            tr("Block ready to output queue {0} / {1} ms (median/p95) · Block {2} ms", lag, p["lp95"], blk),
            if (fmLat > 0L) tr("Formant (envelope) algorithm latency {0} ms, included in the latency estimate", fmLat) else "",
            tr("Over budget {0}/{1} blocks · Dropped {2} · Silent {3}", p["over"], p["n"], p["drop"], p["gated"]),
            if ((p["wdrop"] ?: 0L) > 0L) tr("{1} of the last {0} blocks were dropped; RTF counts the share that couldn't be processed", (p["wn"] ?: 0L) + (p["wdrop"] ?: 0L), p["wdrop"] ?: 0L) else "",
            tr("Output buffer {0} ms · Underruns {1} · Mic {2} · Recording apps {3}", ob, kv["under"], kv["live"], kv["recs"]),
            kv["micQueued"]?.toLongOrNull()?.let { tr("Capture queue {0} ms · Input overwritten this session {1} ms", it / 48, (kv["micLost"]?.toLongOrNull() ?: 0) / 48) }.orEmpty(),
            tr("Latency ≈ block + block ready to output queue + output buffer; RTF = stage load ÷ block, near 1 means dropouts"),
            sa?.let { tr("While {0} records in the foreground: dropped blocks {1}%, big cores about {2} MHz (peak share {3}%); the system seems to throttle it", appLabel(it.pkg), it.dropPct, it.bigMhz, it.freqPct) }.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** Additional status (live RVC engine timings, etc.) */
    @Volatile var statusExtra: (() -> String)? = null
    /** Benchmark summary reported by the engine after a live voice-change start (once per voice, for the status line) */
    @Volatile var onBench: ((String) -> Unit)? = null
    /** Engine generation in the injection service's most recent status (-1=legacy service does not report), engine state, benchmark summary; used while hot-switching voices to wait for the new voice to really take effect */
    @Volatile var engGen = -1
    @Volatile var engState = ""
    @Volatile var benchNow = ""
    /** This live voice-change session's recording path (shell status recPath=), stream-break count (under=); for statistics, ""/-1 when unavailable */
    @Volatile var recPathNow = ""
    @Volatile var underNow = -1L
    /** Mode name shown in the status bar (AI voice change / ordinary voice change / virtual sound card), set by the UI at start */
    @Volatile var modeLabel: String? = null

    /** Hand model file descriptors to the shell process (it cannot read the App's private directory); mmap on the shell side */
    fun sendLiveModels(ctx: Context, names: List<String>): String? {
        val files = names.mapNotNull { n -> com.taocrypt.micmask.ModelStore.locate(ctx, n)?.let { n to it } }
        if (files.isEmpty()) return tr("No models")
        // When not connected to the injection service and without Shizuku / Root permission, ensureBound never calls back: do not wait a full 90 s and then report "model transfer timed out"
        if (binder?.pingBinder() != true && !shizukuPermitted()) return notReadyMsg() + tr(" (the performance test needs Shizuku or ROOT mode)")
        var err: String? = tr("Not connected")
        val done = java.util.concurrent.CountDownLatch(1)
        val ph0 = errSeq
        ensureBound(ctx.applicationContext) { Thread {
            err = runCatching {
                val pfds = files.map { (n, f) -> n to android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY) }
                try {
                    call(InjectorService.TX_LIVE_MODELS, { p ->
                        p.writeInt(pfds.size); pfds.forEach { (n, fd) -> p.writeString(com.taocrypt.micmask.ModelStore.canonicalName(n)); p.writeFileDescriptor(fd.fileDescriptor) }
                    }) { r -> r.readString() }
                } finally { pfds.forEach { runCatching { it.second.close() } } }
            }.getOrElse { it.message ?: tr("Call failed") }
            done.countDown()
        }.start() }
        // The first time, about 360 MB of models must be copied into the shell directory; on injection-service start failure (reporting ERROR), return that reason immediately
        // alpha.10 (user screenshot 12-15: about 70 s after switching to the background, two consecutive "model transfer timed out" reports):
        // ① relax the limit by total model size (90 s minimum, copy estimated at 4 MB/s, at most 300 s);
        // ② when the App is frozen / frequency-reduced by the system, this wait also pauses, and nanoTime jumps past the limit on wakeup → false alarm. When a single wait runs clearly long (>2 s), add the paused time back to the limit;
        // ③ after the limit, 5 s of grace: no timeout counted when the injection service just finished copying
        val totalMb = files.sumOf { it.second.length() } shr 20
        var until = System.nanoTime() + (90L + totalMb / 4).coerceAtMost(300L) * 1_000_000_000L
        var last = System.nanoTime(); var frozenMs = 0L
        while (!done.await(250, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            if (errSeq != ph0) return lastErr.ifEmpty { tr("Failed to start the injection service") }
            val now = System.nanoTime()
            val gap = now - last; last = now
            if (gap > 2_000_000_000L) { until += gap; frozenMs += gap / 1_000_000 }
            if (now > until) {
                if (done.await(5, java.util.concurrent.TimeUnit.SECONDS)) break
                L.w("MicInjector model transfer timed out: ${files.size} models, ${totalMb}MB total; the App was suspended for ~${frozenMs}ms, binder=${binder?.pingBinder()}")
                return tr("Model transfer timed out: the injection service hasn't responded for a long time. Bring the app to the foreground and tap Start again; if it still fails, reactivate Shizuku (or restart your phone) and try again.")
            }
        }
        if (frozenMs > 0) L.i("MicInjector: the App was suspended for ~${frozenMs}ms during model transfer; added back to the wait budget")
        return err?.let { modelDirHuman(it) }
    }

    /** round5: the injection process cannot create /data/local/tmp/micmask-models (previously the UI showed only "ENOENT") → reworded into plain language, original text kept in the log */
    fun modelDirHuman(err: String): String {
        if (!ModelDirDiag.isModelDirError(err)) return err
        L.w("MicInjector injector model dir unavailable: $err")
        return tr("The injection service can't create its model folder in /data/local/tmp on this phone, so the models can't be handed over (your imported models are fine). Restart the phone and re-activate Shizuku, or switch to Root mode; if it still fails, export the logs and report it. Details: {0}", ModelDirDiag.extract(err))
    }

    /**
     * Performance test: hand the models to shell, then re-benchmark and re-tier, returning a summary; blocking call, do not use on the main thread.
     * [tier] / [voc] / [feat] / [syn] apply only to this benchmark (they do not change global tune parameters), for temporary specification by performance tests and background-thread optimization
     */
    fun liveBench(ctx: Context, names: List<String>, tier: Int = tuneTier, voc: Int = tuneVoc, feat: Int = tuneFeat, syn: Int = tuneSyn): String {
        sendLiveModels(ctx, names)?.let { return "Failed: $it" }
        return (runCatching { call(InjectorService.TX_LIVE_BENCH, { d -> writeTune(d, tier, voc, feat, syn) }) { r -> r.readString() } ?: "" }.getOrElse { "Failed: ${it.message}" }).also { noteCorrupt(it) }
    }

    fun calibrate(ctx: Context, names: List<String>, semitones: Float) = calibration(ctx, names, semitones, clear = false)
    fun clearCalibration(ctx: Context, names: List<String>, semitones: Float) = calibration(ctx, names, semitones, clear = true)

    private fun calibration(ctx: Context, names: List<String>, semitones: Float, clear: Boolean): String {
        if (liveOn) return "Failed: stop voice changing first"
        sendLiveModels(ctx, names)?.let { return "Failed: $it" }
        return runCatching {
            call(InjectorService.TX_RVC_CALIBRATE, { d ->
                d.writeInt(if (clear) 1 else 0)
                d.writeFloat(semitones)
                writeTune(d)
            }) { r -> r.readString() } ?: "Failed: the test service returned no result"
        }.getOrElse { "Failed: ${it.message}" }
    }

    /** External mode: pull real-mic PCM (48k mono); empty array when none */
    fun livePull(max: Int): ShortArray {
        val bytes = runCatching { call(InjectorService.TX_LIVE_PULL, { it.writeInt(max) }) { r -> r.createByteArray() } }
            .getOrNull() ?: return ShortArray(0)
        return ShortArray(bytes.size / 2) { i -> ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort() }
    }

    /** External mode: push processed PCM (48k mono) */
    fun livePush(pcm: ShortArray) {
        val bytes = ByteArray(pcm.size * 2)
        for (i in pcm.indices) { val v = pcm[i].toInt(); bytes[2 * i] = v.toByte(); bytes[2 * i + 1] = (v shr 8).toByte() }
        runCatching { call(InjectorService.TX_LIVE_PUSH, { it.writeByteArray(bytes) }) { } }
    }

    /** Link-send tap toggle (shell copies a copy of the pre-injection tapBuf); returns whether shell supports it */
    fun linkTap(on: Boolean): Boolean = runCatching {
        call(InjectorService.TX_LINK, { it.writeInt(2); it.writeInt(if (on) 1 else 0) }) { r -> r.dataAvail() >= 4 && r.readInt() == InjectorService.LINK_MAGIC }
    }.getOrDefault(false)

    /** Link receive: adapt shell-side pre-buffer by link state (ms); returns whether shell supports it */
    fun linkPrime(ms: Int): Boolean = runCatching {
        call(InjectorService.TX_LINK, { it.writeInt(4); it.writeInt(ms) }) { r -> r.dataAvail() >= 8 && r.readInt() == InjectorService.LINK_MAGIC && r.readInt() == 1 }
    }.getOrDefault(false)

    /** Link-send tap source: true = real mic recorded by shell (for receive injection, to prevent loopback), false = pre-injection output; returns whether shell supports it */
    fun linkTapMic(on: Boolean): Boolean = runCatching {
        call(InjectorService.TX_LINK, { it.writeInt(5); it.writeInt(if (on) 1 else 0) }) { r -> r.dataAvail() >= 8 && r.readInt() == InjectorService.LINK_MAGIC && r.readInt() == 1 }
    }.getOrDefault(false)

    /** Link: pull tap PCM (48k mono); null when unsupported / not connected, empty array when no data yet */
    fun linkPull(max: Int): ShortArray? = runCatching {
        call(InjectorService.TX_LINK, { it.writeInt(3); it.writeInt(max) }) { r ->
            if (r.dataAvail() < 4 || r.readInt() != InjectorService.LINK_MAGIC) null
            else { val b = r.createByteArray() ?: ByteArray(0); ShortArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort() } }
        }
    }.getOrNull()

    /** Switch voice mid-session: first [sendLiveModels] delivers the new synthesizer, then call this to make shell restart inference; returns whether it took effect */
    /** Current engine generation: ask the status directly once, without waiting for polling */
    fun engGenNow(): Int {
        val kv = status().split("|").mapNotNull { p -> p.split("=", limit = 2).takeIf { it.size == 2 } }.associate { it[0] to it[1] }
        kv["eng"]?.let { engState = it }
        kv["bench"]?.let { benchNow = it }
        return kv["gen"]?.toIntOrNull()?.also { engGen = it } ?: -1
    }

    fun reloadLive(): Boolean = liveOn && runCatching { call(InjectorService.TX_LIVE_RELOAD) { r -> r.readInt() == 1 } }.getOrDefault(false)

    fun setLiveSemis(semis: Float) {
        if (!liveOn) return
        runCatching { call(InjectorService.TX_LIVE_SET, { it.writeFloat(semis) }) { } }
    }

    /** (ms since last voiced output, output buffer ms); null when not connected */
    fun outState(): Pair<Int, Int>? = if (!liveOn) null else runCatching {
        call(InjectorService.TX_OUT_STATE) { r -> r.readInt() to r.readInt() }
    }.getOrNull()

    class SysStat(val cpu: Float, val temp: Float, val rssMb: Int, val underruns: Long)
    /** Requires the injection service connected (live voice change on or just stopped); null on failure */
    fun sysStat(): SysStat? = runCatching {
        call(InjectorService.TX_SYS_STAT) { r -> SysStat(r.readFloat(), r.readFloat(), r.readInt(), r.readLong()) }
    }.getOrNull()

    /** Live AI advanced parameters (from prefs, set by MainViewModel) */
    @Volatile var tuneTier = 0
    @Volatile var tuneGate = -50f
    @Volatile var tuneFeat = 3
    @Volatile var tuneSyn = 4
    @Volatile var tunePin = true
    @Volatile var tuneIdx = 0.3f
    /** Voiceless-segment protection (RVC protect) 0..0.5, 0.5 = off; 0.33 by default */
    @Volatile var tuneProtect = 0.33f
    /** Vocoder 0=auto 1=ORT whole graph 2=NEON fp16 3=NPU; +4 = HuBERT on NPU; +8 = pitch via FCPE */
    @Volatile var tuneVoc = 0
    @Volatile var tuneRms = 0f
    @Volatile var tuneFormant = 0f
    /** Formant algorithm 0 = PSOLA (default), 1 = envelope (experimental, LiveRvc.FORMANT_ENV) */
    @Volatile var tuneFormantAlgo = 0
    @Volatile var tunePl = false
    @Volatile var tuneDnIn = false
    @Volatile var tuneDnOut = false
    /** Input microphone 0=auto (headset mic when present) 1=body mic 2=headset mic (USB/wired) */
    @Volatile var tuneMic = 0
    /** Voiceprint threshold: toggle, threshold, enrolled voiceprint embedding (null = not enrolled, shell does not gate) */
    @Volatile var tuneVpOn = false
    @Volatile var tuneVpThr = com.taocrypt.micmask.SpeakerGate.DEFAULT_THR
    @Volatile var tuneVpEmb: FloatArray? = null
    /** Software echo cancellation (WebRTC AEC3) 0=off 1=on; off by default */
    @Volatile var tuneAec = 0
    /** Voiceprint focusing (Alkove) 0=off 1=on (mutually exclusive with the voiceprint threshold; the App side guarantees only one is on); voiceprint JSON (null = not registered, use nearest voice) */
    @Volatile var tuneFocus = 0
    @Volatile var tuneFocusPrint: String? = null
    /** Auto re-takeover during calls (2.1.1-alpha.3's cyclePolicy): on by default */
    @Volatile var tuneCallRecycle = true
    /** ADPF target (rt-overload): true = block length × 60% (default), false = whole block (alpha.27/28 behavior) */
    @Volatile var tuneAdpf = true
    /** alpha.31 scheduling diagnostics (RvcSched.pack: scheduling mode + input backlog handling + NPU overload falls back to NEON); 0 = not sent (shell uses auto + platform defaults) */
    @Volatile var tuneSched = 0
    /** 2.1.4-alpha.2: the Bluetooth mic occupies the call link only while the target is recording (effective only when the input channel = Bluetooth headset); off by default */
    @Volatile var tuneBtLazy = false
    /** First-sentence buffer protection (PR #9, experimental, off by default; Snapdragon only) */
    @Volatile var tuneFirstSpeechGuard = false
    private fun writeTune(d: android.os.Parcel, tier: Int = tuneTier, voc: Int = tuneVoc, feat: Int = tuneFeat, syn: Int = tuneSyn) { d.writeInt(tier); d.writeFloat(tuneGate); d.writeInt(feat); d.writeInt(syn); d.writeInt(if (tunePin) 1 else 0); d.writeFloat(tuneIdx); d.writeInt(voc); d.writeFloat(tuneRms); d.writeFloat(tuneFormant); d.writeInt(if (tunePl) 1 else 0); d.writeInt(if (tuneDnIn) 1 else 0); d.writeInt(if (tuneDnOut) 1 else 0); d.writeInt(tuneMic)
        // Voiceprint threshold (appended at the end; a legacy shell stops after reading tuneMic, compatible)
        val e = tuneVpEmb
        d.writeInt(if (tuneVpOn) 1 else 0); d.writeFloat(tuneVpThr); d.writeInt(e?.size ?: 0); e?.forEach { d.writeFloat(it) }
        // Software echo cancellation (AEC3): appended after the voiceprint threshold; a legacy shell stops after the voiceprint segment and ignores this field
        d.writeInt(tuneAec)
        // Voiceprint focusing (Alkove): appended after AEC; a legacy shell stops after reading aecMode and ignores this segment. JSON is always included (regardless of the toggle); shell persists by it
        d.writeInt(tuneFocus); d.writeString(tuneFocusPrint)
        // Auto re-takeover during calls: appended after voiceprint focusing; a legacy shell stops after the focusing segment and ignores this field (treated as on)
        d.writeInt(if (tuneCallRecycle) 1 else 0)
        // Voiceless-segment protection: appended after call takeover; a legacy shell stops after reading call takeover and ignores this field
        d.writeFloat(tuneProtect)
        // ADPF target (rt-overload): appended after voiceless-segment protection; a legacy shell stops after reading protection and ignores this field
        d.writeInt(if (tuneAdpf) 1 else 0)
        // Scheduling diagnostics (alpha.31): appended after ADPF; a legacy shell stops after reading ADPF and ignores this field
        d.writeInt(tuneSched)
        // On-demand occupation (2.1.4-alpha.2): appended after the scheduling diagnostics; a legacy shell stops after reading the diagnostics and ignores this field
        d.writeInt(if (tuneBtLazy) 1 else 0)
        // Formant algorithm (2.1.4-alpha.3 draft): appended after on-demand occupation; a legacy shell stops after reading on-demand occupation and ignores this field (= PSOLA)
        d.writeInt(tuneFormantAlgo)
        // First-sentence buffer protection (PR #9, experimental): appended after the formant algorithm; a legacy shell stops after reading the formant algorithm and ignores this field (= off)
        d.writeInt(if (tuneFirstSpeechGuard) 1 else 0)
    }
    /** Progress / result of enrolling a voiceprint threshold during a voice-change session (TX_VP_ENROLL reply); state — see InjectorService.TX_VP_ENROLL */
    class VpEnroll(val state: Int, val sec: Int, val levelDb: Float, val err: Int, val detail: String,
                   val consistency: Float = 0f, val windows: Int = 0, val emb: FloatArray? = null)
    /** op: 1 start, 0 cancel, 2 query. Null when the injection service is too old (does not recognize this transaction) */
    fun vpEnroll(op: Int, secs: Int = 0): VpEnroll? = runCatching {
        call(InjectorService.TX_VP_ENROLL, { d -> d.writeInt(op); if (op == 1) d.writeInt(secs) }) { r ->
            if (r.dataAvail() < 4 || r.readInt() != InjectorService.VP_ENROLL_MAGIC) null
            else {
                val st = r.readInt(); val sec = r.readInt(); val lv = r.readFloat(); val err = r.readInt(); val det = r.readString().orEmpty()
                if (st == 3) {
                    val c = r.readFloat(); val w = r.readInt(); val n = r.readInt()
                    VpEnroll(st, sec, lv, err, det, c, w, if (n in 1..1024) FloatArray(n) { r.readFloat() } else null)
                } else VpEnroll(st, sec, lv, err, det)
            }
        }
    }.getOrNull()

    /**
     * after-211: fetch the similarities measured live in shell after the current voiceprint enrollment (TX_VP_ENROLL op=3). Null when the injection service is too old or not in a voice-change session
     */
    fun vpScores(): List<Float>? = runCatching {
        call(InjectorService.TX_VP_ENROLL, { d -> d.writeInt(3) }) { r ->
            if (r.dataAvail() < 4 || r.readInt() != InjectorService.VP_ENROLL_MAGIC) return@call null
            val st = r.readInt(); r.readInt(); r.readFloat(); r.readInt(); r.readString()
            if (st == 3) { r.readFloat(); r.readInt(); val n = r.readInt(); if (n in 1..1024) repeat(n) { r.readFloat() } }
            if (r.dataAvail() < 8 || r.readInt() != InjectorService.VP_SCORES_MAGIC) return@call null
            val n = r.readInt()
            if (n !in 0..1024) null else List(n) { r.readFloat() }
        }
    }.getOrNull()

    fun pushTune() {
        if (!liveOn) return
        runCatching { call(InjectorService.TX_LIVE_TUNE, { d -> writeTune(d) }) { } }
    }

    /** round7 N9: while an injection process is running (link-receive injection / send tap) but not voice-changing, still push the parameters over (currently used for the input microphone);
     * with no engine on the shell side, readTune only updates fields and does not reload */
    fun pushTuneIfAlive() {
        if (liveOn) return pushTune()
        val b = binder ?: return
        if (!runCatching { b.pingBinder() }.getOrDefault(false)) return
        runCatching { call(InjectorService.TX_LIVE_TUNE, { d -> writeTune(d) }) { } }
    }

    /** postFx: after-211 AI post-processing source (0 none / 1 ordinary voice / 2 sound card), -1 = not AI mode; appended after the parameters, used by the injection process only for logging */
    fun setFx(a: FloatArray, postFx: Int = -1) {
        if (!liveOn) return
        runCatching { call(InjectorService.TX_LIVE_FX, { d -> d.writeInt(a.size); a.forEach { d.writeFloat(it) }; d.writeInt(postFx) }) { } }
    }

    /** Voice packet: hand a 48k mono s16le file to the injection process to mix into the microphone channel. Returns the sample count, -1 on failure */
    fun playSfx(f: File, gain: Float, loop: Boolean): Int = runCatching {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            call(InjectorService.TX_SFX_PLAY, { d -> d.writeFileDescriptor(pfd.fileDescriptor); d.writeFloat(gain); d.writeInt(if (loop) 1 else 0) }) { it.readInt() }
        }
    }.getOrDefault(-1)

    fun stopSfx() { runCatching { call(InjectorService.TX_SFX_STOP) { } } }

    /** round5: temporary microphone mute (the injection process zeros the voice; the injection channel, sound-effect packets / local audio proceed as usual). Auto-resets when voice change stops */
    @Volatile var micMuted = false
    /** Mute carried over during an internal voice-change restart (re-sent once after the next startLive succeeds) */
    @Volatile private var muteCarry = false
    /** Carried over only when restarting within 5 s (after an internal stop such as link end, starting again after a while must not still be muted) */
    @Volatile private var muteCarryAt = 0L
    /** Set mute; returns null = success, otherwise the failure reason (legacy injection service / not in a voice-change session) */
    fun setMicMute(on: Boolean): String? {
        if (!liveOn) return tr("Voice changer is not running")
        val r = runCatching { call(InjectorService.TX_MIC_MUTE, { it.writeInt(1); it.writeInt(if (on) 1 else 0) }) { p ->
            if (p.dataAvail() >= 8 && p.readInt() == InjectorService.MUTE_MAGIC) p.readInt() == 1 else null } }.getOrNull()
        if (r == null) { L.w("Mic temp mute: injector service does not support it (too old)"); return tr("The injection service is outdated; stop the voice changer and start it again") }
        micMuted = r
        L.i("Mic temp mute → ${if (r) "on" else "off"}")
        return null
    }

    fun setMonitor(on: Boolean) {
        if (!liveOn) return
        runCatching { call(InjectorService.TX_LIVE_MONITOR, { it.writeInt(if (on) 1 else 0) }) { } }
    }

    /** Returns [tail ms, playback duration ms] (meaningful only for sec=0); reads 0 when a legacy shell service sends no reply */
    fun capturePreview(sec: Int): IntArray {
        if (!liveOn) return intArrayOf(0, 0)
        return runCatching { call(InjectorService.TX_LIVE_CAPTURE, { it.writeInt(sec) }) { r ->
            if (r.dataAvail() >= 8) intArrayOf(r.readInt(), r.readInt(), if (r.dataAvail() >= 4) r.readInt() else 0)
            else intArrayOf(0, 0) } }.getOrDefault(intArrayOf(0, 0))
    }

    /**
     * Stop live voice change. Non-null [app] = the user pressed "stop" (main button / floating window / notification): after DISARMing the current injection process,
     * clear all other injection processes (orphans) in the background; when the current process's DISARM fails or it is not connected, end it together with them (exitstuck).
     * Internal switches (restarting voice change after a settings change, link mode, etc.) do not pass [app] and keep the current process, avoiding a model reload every time.
     */
    fun stopLive(app: Context? = null) {
        // round5: internal restarts (restarting voice change after a settings change, app == null) carry the mute over, so changing noise suppression does not suddenly open the mic; a user stop resets it
        muteCarry = app == null && liveOn && micMuted
        muteCarryAt = android.os.SystemClock.elapsedRealtime()
        liveOn = false; micMuted = false; perfLine = ""; perfDetail = ""
        val b = binder
        val ok = b != null && runCatching { call(InjectorService.TX_DISARM) { }; true }.getOrDefault(false)
        setPhase(Phase.IDLE, tr("Live voice changing stopped, real microphone restored"))
        if (app != null && !privMode && !forceNormal) {
            val keep = if (ok) injPid.takeIf { it > 0 } else -1
            if (ok && keep == null) return   // The current injection process is a legacy version (does not report pid): cannot tell which one it is, leave it alone
            Thread { runCatching { sweepInjectors(app, if (ok) "Stop: cleaning up other injector processes" else if (b == null) "Stop: not connected to the injector service, ending all injector processes" else "Stop: current injector service not responding, ending all", keep ?: -1) } }.start()
        }
    }

    fun stop() {
        runCatching { call(InjectorService.TX_DISARM) { } }
        setPhase(Phase.IDLE, tr("Real microphone restored"))
    }

    val active: Boolean get() = phase == Phase.WAITING || phase == Phase.PLAYING || phase == Phase.CONNECTING

    fun ping(): String = runCatching {
        call(InjectorService.TX_PING) { r -> tr("uid={0} routing permission={1}", r.readInt(), if (r.readInt() == 1) tr("yes") else tr("none")) }
    }.getOrElse { tr("Not connected") }

    fun status(): String = runCatching { call(InjectorService.TX_STATUS) { it.readString() ?: "" } }
        .getOrElse { tr("Not connected") }

    /** fork: progres kalibrasi real-time dari shell selama calibrate() aktif (kosong jika tidak sedang kalibrasi). */
    fun calStatus(): String {
        val s = runCatching { call(InjectorService.TX_STATUS) { it.readString() ?: "" } }.getOrDefault("")
        if (s.isEmpty()) return ""
        return s.split('|').firstOrNull { it.startsWith("cal=") }?.removePrefix("cal=").orEmpty()
    }

    // ------------------------------------------------------------ internal

    private fun pollUntilIdle() {
        while (true) {
            Thread.sleep(200)
            val s = status()
            val kv = s.split("|").mapNotNull { p -> p.split("=", limit = 2).takeIf { it.size == 2 } }
                .associate { it[0] to it[1] }
            when (kv["phase"]) {
                "PLAYING", "LEAD" -> if (phase != Phase.PLAYING) setPhase(Phase.PLAYING, tr("Injecting…"))
                // Speech finished playing, the target is still recording: keep padding noise floor to stay taken over, waiting for the user to release; the UI treats this as finished
                "TAIL" -> if (phase != Phase.TAIL) setPhase(Phase.TAIL, tr("Playback finished, you can release to send"))
                "WAITING" -> {}
                else -> {
                    val err = kv["err"].orEmpty()
                    if (err.isNotEmpty()) setPhase(Phase.ERROR, tr("Injection interrupted: {0}", err))
                    else setPhase(Phase.IDLE, if (kv["seenRec"] == "1") tr("Injected (trigger={0}), real microphone restored", kv["trig"])
                        else tr("No target recording seen in 60 seconds, restored (recs={0})", kv["recs"]))
                    return
                }
            }
        }
    }

    private fun arm(uids: IntArray, timeoutMs: Long, auto: Boolean): String? = call(InjectorService.TX_ARM, {
        it.writeInt(uids.size); uids.forEach { u -> it.writeInt(u) }
        it.writeInt(if (auto) 1 else 0); it.writeLong(timeoutMs)
    }) { r -> r.readString() }

    // ------------------------------------------------------------ self-check

    /**
     * Injection self-check: make this App itself the target, inject a 1 kHz test tone, then record for 3 seconds with AudioRecord to see what was captured.
     * Test both VOICE_COMMUNICATION (common for QQ/WeChat voice) and MIC sources.
     * Result text is called back to [done] (main thread).
     */
    fun selfTest(ctx: Context, done: (String) -> Unit) {
        val app = ctx.applicationContext
        if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            done(tr("Self-test needs recording permission. Record once on the Voice Changing page to grant it")); return
        }
        if (!shizukuPermitted()) { done(notReadyMsg()); return }
        main.postDelayed({ if (binder == null) done(if (rootMode) tr("Injection service didn't connect within 10 s (root launch failed)") else tr("Inject service didn't connect in 10 seconds (Shizuku failed to launch it)")) }, 10_000)
        ensureBound(app) {
            Thread {
                val sb = StringBuilder()
                sb.append(tr("Service: ")).append(ping()).append('\n')
                for ((name, src) in listOf(
                    "VOICE_COMMUNICATION" to android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    "MIC" to android.media.MediaRecorder.AudioSource.MIC,
                )) {
                    sb.append(name).append("：").append(runCatching { testOnce(app, src) }
                        .getOrElse { tr("Error {0}", it.message) }).append('\n')
                }
                runCatching { call(InjectorService.TX_DISARM) { } }
                phase = Phase.IDLE
                val r = sb.toString().trim()
                L.i("MicInjector self-check result:\n$r")
                main.post { done(r) }
            }.start()
        }
    }

    private fun testOnce(app: Context, source: Int): String {
        val sr = 48000
        // 2.5 seconds of 1 kHz test tone (-12 dBFS)
        val n = sr * 5 / 2
        val pcm = ByteArray(n * 4)
        for (i in 0 until n) {
            val v = (Math.sin(2 * Math.PI * 1000.0 * i / sr) * 8000).toInt()
            val lo = (v and 0xff).toByte(); val hi = ((v shr 8) and 0xff).toByte()
            pcm[i * 4] = lo; pcm[i * 4 + 1] = hi; pcm[i * 4 + 2] = lo; pcm[i * 4 + 3] = hi
        }
        val f = File(app.cacheDir, "selftest.pcm").apply { writeBytes(pcm) }
        loadPcm(f); f.delete()
        val err = arm(intArrayOf(android.os.Process.myUid()), 8000L, auto = true)
        if (err != null) return tr("ARM failed: {0}", err)
        Thread.sleep(200)
        val minBuf = android.media.AudioRecord.getMinBufferSize(sr,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
        @Suppress("MissingPermission")
        val rec = android.media.AudioRecord(source, sr, android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr / 5 * 2))
        if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) {
            call(InjectorService.TX_DISARM) { }; return tr("AudioRecord initialization failed")
        }
        val buf = ShortArray(sr * 3)
        var got = 0
        rec.startRecording()
        val dev = runCatching { rec.routedDevice?.let { "${it.type}/${it.productName}" } }.getOrNull() ?: "?"
        while (got < buf.size) {
            val r = rec.read(buf, got, minOf(2048, buf.size - got))
            if (r <= 0) break
            got += r
        }
        rec.stop(); rec.release()
        val st = status()
        call(InjectorService.TX_DISARM) { }
        Thread.sleep(300)
        // Skip the first 0.4 seconds and compute overall energy and the 1 kHz energy ratio (Goertzel)
        val from = minOf(got, sr * 2 / 5)
        var e = 0.0
        for (i in from until got) e += buf[i].toDouble() * buf[i]
        val cnt = (got - from).coerceAtLeast(1)
        val rms = Math.sqrt(e / cnt)
        val db = if (rms < 1e-9) -120.0 else 20 * Math.log10(rms / 32768.0)
        val k = 2 * Math.cos(2 * Math.PI * 1000.0 / sr)
        var s1 = 0.0; var s2 = 0.0
        for (i in from until got) { val s0 = buf[i] + k * s1 - s2; s2 = s1; s1 = s0 }
        val pTone = (s1 * s1 + s2 * s2 - k * s1 * s2) * 2 / cnt / cnt
        val ratio = if (e <= 0) 0.0 else (pTone / (e / cnt)).coerceIn(0.0, 1.0)
        val verdict = when {
            db < -70 -> tr("Recorded silence → the mic was taken over, but the injected audio didn't get through")
            ratio > 0.4 -> tr("✅ Test tone recorded, injection works")
            else -> tr("❌ Recorded real ambient sound → not taken over")
        }
        return tr("{0} (%.0f dBFS, test tone %.0f%%, device {1}, {2})", verdict, dev, st).format(db, ratio * 100)
    }

    private fun loadPcm(f: File): Int {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            return call(InjectorService.TX_LOAD, { it.writeFileDescriptor(pfd.fileDescriptor) }) { it.readInt() }
        }
    }

    private fun <T> call(code: Int, reader: (Parcel) -> T): T = call(code, {}, reader)

    private fun <T> call(code: Int, writer: (Parcel) -> Unit, reader: (Parcel) -> T): T {
        val b = binder ?: throw IllegalStateException(tr("Inject service not connected"))
        val d = Parcel.obtain(); val r = Parcel.obtain()
        try {
            writer(d)
            lastTx = code; lastTxAt = android.os.SystemClock.elapsedRealtime()
            val ok = try { b.transact(code, d, r, 0) } catch (e: android.os.DeadObjectException) { noteDead(code, e); throw e }
            if (!ok && code == InjectorService.TX_RVC_CALIBRATE)
                throw IllegalStateException(tr("The injection service is an older version without speech calibration. Go to Settings → Other, tap Stop injection, then try again"))
            r.readException()
            return reader(r)
        } finally { d.recycle(); r.recycle() }
    }

    /** WAV → 48k stereo PCM16LE raw data (written to cache) */
    private fun toPcm48kStereo(ctx: Context, wav: File): File {
        val d = Wav.read(wav)
        val mono = if (d.sampleRate == 48000) d.samples else Resampler.convert(d.samples, d.sampleRate, 48000)
        val out = ByteArray(mono.size * 4)
        var o = 0
        for (x in mono) {
            val s = (x.coerceIn(-1f, 1f) * 32767f).roundToInt()
            val lo = (s and 0xff).toByte(); val hi = ((s shr 8) and 0xff).toByte()
            out[o++] = lo; out[o++] = hi; out[o++] = lo; out[o++] = hi
        }
        val f = File(ctx.cacheDir, "inject_${System.currentTimeMillis()}.pcm")
        f.writeBytes(out)
        return f
    }

    // ------------------------------------------------------------ shell-log relay

    @Volatile private var shellSeq = 0L
    @Volatile private var logPump: Thread? = null

    /** Move logs from the injection service (shell process) into the App log file once per second */
    private fun startShellLogPump() {
        if (logPump?.isAlive == true) return
        logPump = Thread({
            while (binder != null) {
                pullShellLogs()
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }, "shell-log").apply { isDaemon = true; start() }
    }

    fun pullShellLogs() {
        runCatching {
            call(InjectorService.TX_LOG_DUMP, { it.writeLong(shellSeq) }) { r ->
                val next = r.readLong(); val lines = r.createStringArray() ?: emptyArray()
                shellSeq = next
                for (l in lines) L.shell(l)
            }
        }
    }

    /** +1 per entry into ERROR (blocking calls such as sendLiveModels return early on this) */
    @Volatile private var errSeq = 0
    @Volatile private var lastErr = ""
    private fun setPhase(p: Phase, msg: String) {
        if (p == Phase.ERROR) { lastErr = msg; errSeq++ }
        phase = p
        lastMessage = msg
        L.i("MicInjector [$p] $msg")
        main.post { onPhase?.invoke(p, msg) }
    }
}
