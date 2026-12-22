package com.taocrypt.micmask.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import com.taocrypt.micmask.CrashGuard
import com.taocrypt.micmask.L
import com.taocrypt.micmask.tr
import com.taocrypt.micmask.ts.TsInterfaces
import com.taocrypt.micmask.ts.TsLinkAdapter
import com.taocrypt.micmask.ts.TsNode
import com.taocrypt.micmask.ts.TsPeer
import com.taocrypt.micmask.ts.TsPlugin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Remote connection (Tailscale, experimental) UI state */
data class TsUi(
    val enabled: Boolean = false,
    val phase: Int = LinkTailscale.OFF,
    val message: String = "",
    val progress: Float = -1f,
    val loginUrl: String? = null,
    val ips: List<String> = emptyList(),
    val selfName: String = "",
    val tailnet: String = "",
    val peers: List<TsPeer> = emptyList(),
    val pluginVersion: String = "",
    val health: List<String> = emptyList(),
    /** Hints to show even with the switch off (e.g. after the plugin crashed and auto-disabled) */
    val notice: String = "",
)

/**
 * Phone-side "Remote connection (Tailscale, experimental)" (round 5, same approach as the PC-side DeskTailscale):
 *  - The plugin is **downloaded online, not bundled**: per the GitHub Release "[PLUGIN_TAG]" manifest.json, download the android-arm64-v8a .so into the app-private directory
 *    (filesDir/plugins/tailscale/<version>/), in the same order as in-app updates (user mirror / direct connection, with candidate-mirror speed tests), verified against the SHA-256 and size in the manifest,
 *    and verified once more before loading; the manifest prefers a direct connection to GitHub, and when the direct connection fails at least two mirrors must return an identical manifest. When the Release is unpublished (404), show "plugin not yet published".
 *  - Login: the node gives a login.tailscale.com URL, opened in the system browser; a self-hosted Headscale (control-server URL) is also supported. Telemetry upload off (plugin default).
 *  - Android cannot enumerate network interfaces inside Go: after startup and on every network change, hand the java.net interface list to the plugin (setInterfaces).
 *  - Joins the shared protocol: once online, set the plugin-side shared [TsLinkAdapter] as [TsBridge.current] -> this device's tailnet address joins "local addresses" and the QR code,
 *    the receive port is exposed to the tailnet via expose, and sending to a tailnet address goes through the plugin's dialed local port; the send card lists tailnet devices (the tailnet has no multicast, so mDNS finds nothing).
 *  - The node runs in the app process, kept alive by the link foreground service; if the app is frozen / killed the tailnet connection drops (see "Android notes" in plugins/tailscale/README.md).
 *  - 2.1.1-alpha.17: the plugin .so loads only in the separate :ts process ([TsService] / [RemoteTsNode]); a plugin crash no longer takes the app down with it;
 *    alpha.16 loaded it in the main process, so any Go runtime failure crashed the whole app, and auto-loading at startup crashed it on every launch.
 */
@SuppressLint("StaticFieldLeak")
object LinkTailscale {
    /** Plugin Release tag (change here when publishing the plugin, kept consistent with the PC-side DeskTailscale.PLUGIN_TAG; while that Release does not exist the UI shows "plugin not yet published") */
    const val PLUGIN_TAG = "ts-plugin-v0.1.1"
    const val MANIFEST_GH = "https://github.com/danzfadlullah/MicMask-Plus/releases/download/$PLUGIN_TAG/manifest.json"
    const val TERMS = "https://tailscale.com/terms"
    const val PRIVACY = "https://tailscale.com/privacy-policy"

    const val OFF = 0; const val CHECKING = 1; const val NOT_PUBLISHED = 2; const val DOWNLOADING = 3; const val STARTING = 4
    const val NEEDS_LOGIN = 5; const val RUNNING = 6; const val ERROR = 7
    /** Switch on, but the node was not auto-started this launch (safe mode / this version has not yet confirmed the plugin runs normally); tap "Start" */
    const val PAUSED = 8

    private val _state = MutableStateFlow(TsUi())
    val state: StateFlow<TsUi> = _state
    private fun upd(f: (TsUi) -> TsUi) { synchronized(this) { _state.value = f(_state.value) } }

    @Volatile private var app: Context? = null
    @Volatile private var node: TsNode? = null
    /** Plugin host in the :ts process (2.1.1-alpha.17: the plugin no longer loads into the main process) */
    @Volatile private var remote: RemoteTsNode? = null
    @Volatile private var adapter: TsLinkAdapter? = null
    @Volatile private var gen = 0
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private fun log(m: String) = L.i("Link audio: Tailscale: $m")
    private fun prefs() = app?.let { com.taocrypt.micmask.Prefs.main(it) }

    val consented: Boolean get() = prefs()?.getBoolean("ts_consent", false) ?: false
    fun setConsented(v: Boolean) { prefs()?.edit()?.putBoolean("ts_consent", v)?.apply() }
    val controlUrl: String get() = prefs()?.getString("ts_control", "") ?: ""
    fun setControlUrl(v: String) { prefs()?.edit()?.putString("ts_control", v.trim())?.apply() }
    private val dir: File get() = File(app!!.filesDir, "plugins/tailscale").apply { mkdirs() }
    private val stateDir get() = File(dir, "state")

    /** Whether this device can use it (only arm64 phones have a plugin build) */
    fun supported(): Boolean = TsPlugin.platformId() != null

    /**
     * App startup (LinkHub.init). Since 2.1.1-alpha.17:
     *  - The plugin crashed the process while loading / starting last time (component marker left by the :ts process) -> turn the switch off automatically and show a hint;
     *  - Safe mode, or this app version + this plugin have not yet been confirmed to run normally (ts_ok) -> do not auto-start, only show "Start";
     *    alpha.16 installing the plugin then overwriting with a new version takes this path, guaranteeing the app still opens (no data wipe needed);
     *  - Otherwise start in the :ts process after a 3-second delay (no native library is loaded on the main-process startup path).
     */
    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        var on = prefs()?.getBoolean("ts_on", false) ?: false
        CrashGuard.diedIn(ctx, CrashGuard.COMP_TAILSCALE)?.let { m ->
            L.w("Link audio: Tailscale: the plugin crashed while loading/starting last time ($m); remote connection auto-disabled")
            if (on) { prefs()?.edit()?.putBoolean("ts_on", false)?.putString("ts_ok", "")?.apply(); on = false }
            val why = TsProc.lastPanic(ctx.filesDir)?.let { reasonText(it) }
            upd { it.copy(notice = if (why != null) tr("The Tailscale plugin crashed last time, so remote connection was turned off. Reason: {0}", why) else tr("The Tailscale plugin crashed while loading last time, so remote connection was turned off. Export logs in Settings › Logs and send them to the developer; turn it back on after a plugin update.")) }
            toastLater(tr("The Tailscale plugin crashed last time; remote connection was turned off"))
        }
        upd { it.copy(enabled = on) }
        val inst = TsPlugin.installed(dir)
        if (!on || inst == null) return
        val okKey = "${CrashGuard.versionCode(ctx)}:${inst.sha256}"
        when {
            CrashGuard.safeMode -> upd { it.copy(phase = PAUSED, message = tr("Safe mode: the plugin was not started automatically")) }
            prefs()?.getString("ts_ok", "") != okKey -> {
                log("this version has not confirmed the plugin runs correctly; not auto-starting (tap Start)")
                upd { it.copy(phase = PAUSED, message = tr("App updated: the plugin was not started automatically to be safe. Tap \"Start\"")) }
            }
            else -> { val g = ++gen; Thread({ runCatching { Thread.sleep(3000); if (g == gen) bringUp(g, false) }.onFailure { fail(g, it) } }, "mm-ts").apply { isDaemon = true; start() } }
        }
    }

    /** Plain-language explanation of known crash causes (everything else is shown as the raw panic line) */
    private fun reasonText(panic: String): String = when {
        "no safe place found to store log state" in panic -> tr("The plugin could not find a writable log directory ({0}). This version prepares the directories before starting the plugin; tap Retry, and export logs if it still fails", panic)
        else -> panic
    }

    private fun toastLater(m: String) {
        val c = app ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ runCatching { android.widget.Toast.makeText(c, m, android.widget.Toast.LENGTH_LONG).show() } }, 1500)
    }

    /** The :ts process died (plugin crash / killed by the system): the main process is unaffected; dying during loading/startup auto-turns the switch off */
    private fun onHostDied(r: RemoteTsNode) {
        if (remote !== r) return
        remote = null
        val ctx = app ?: return
        val inLoad = CrashGuard.diedIn(ctx, CrashGuard.COMP_TAILSCALE)
        L.w("Link audio: Tailscale: plugin process exited${if (inLoad != null) "(while loading/starting: $inLoad)" else ""}")
        val wasOn = _state.value.enabled
        gen++
        node = null
        dropAdapter(); unwatchNet()
        LinkHub.refreshIps()
        // Round 6: read the last panic line of :ts's stderr and give the concrete cause (alpha.17 measured: logpolicy "no safe place found to store log state")
        val why = TsProc.lastPanic(ctx.filesDir)
        if (why != null) L.w("Link audio: Tailscale: plugin crash reason: $why")
        val whyUi = why?.let { reasonText(it) }
        if (inLoad != null) {
            prefs()?.edit()?.putBoolean("ts_on", false)?.putString("ts_ok", "")?.apply()
            upd { TsUi(enabled = false, pluginVersion = it.pluginVersion, notice = if (whyUi != null) tr("The Tailscale plugin crashed, so remote connection was turned off (the app was not affected). Reason: {0}", whyUi)
                else tr("The Tailscale plugin crashed while loading, so remote connection was turned off (the app itself is fine). Export logs in Settings › Logs and send them to the developer.")) }
            if (wasOn) toastLater(tr("The Tailscale plugin crashed; remote connection was turned off"))
        } else if (wasOn) upd { it.copy(phase = ERROR, progress = -1f, loginUrl = null, message = if (whyUi != null) tr("Plugin crashed: {0}. Tap Retry to start again", whyUi) else tr("The plugin process quit unexpectedly (possibly a crash). Tap \"Retry\" to start it again")) }
        // The system takes a moment to record the exit reason: shortly after, assemble it into a crash report (including the tail of :ts's stderr)
        Thread({ runCatching { Thread.sleep(2000); CrashGuard.collectExits(ctx) } }, "mm-ts-exit").apply { isDaemon = true; start() }
    }

    /** Obtain (starting if needed) the :ts process and load the plugin */
    private fun host(inst: TsPlugin.Installed): TsNode {
        val ctx = app ?: throw IllegalStateException("not initialized")
        val r = remote?.takeIf { !it.dead } ?: RemoteTsNode.connect(ctx) { remote?.let { onHostDied(it) } }.also { remote = it }
        log("loading plugin ${inst.file.name} (${inst.version}) in a separate :ts process")
        r.load(inst)
        return r
    }

    /** Tailnet address or name (rules live in the shared adapter layer) */
    fun isTailnet(host: String): Boolean = TsLinkAdapter.isTailnet(host, _state.value.peers)

    /** User turned the switch on (notes already accepted): download the plugin if absent, then start the node */
    fun enable() {
        if (app == null) return
        prefs()?.edit()?.putBoolean("ts_on", true)?.apply()
        upd { it.copy(enabled = true, phase = CHECKING, message = tr("Checking the plugin…"), notice = "") }
        val g = ++gen
        Thread({ runCatching { bringUp(g, true) }.onFailure { fail(g, it) } }, "mm-ts").apply { isDaemon = true; start() }
    }

    /** Turn off: stop the node (keep login state and plugin; next time neither re-download nor re-login is needed) */
    fun disable() {
        prefs()?.edit()?.putBoolean("ts_on", false)?.apply(); gen++
        val b = node
        dropAdapter(); unwatchNet()
        upd { TsUi(enabled = false, pluginVersion = it.pluginVersion) }
        LinkHub.refreshIps()
        if (b != null) Thread({ runCatching { b.stop() }.onFailure { log("stop failed: ${it.message}") }; log("stopped (login state kept)") }, "mm-ts-stop").apply { isDaemon = true; start() }
    }

    /** Log out of the tailnet and delete the plugin and state files (a loaded .so is removed from disk only after an app restart) */
    fun logoutAndRemove() {
        val b = node
        disable()
        setConsented(false)
        Thread({
            runCatching { b?.logout(true) }.onFailure { log("logout failed: ${it.message}") }
            // End the :ts process: the loaded .so is unloaded with it, so after deleting the files re-enabling the switch re-downloads without an app restart
            remote?.let { r -> remote = null; r.kill() }
            node = null
            runCatching { TsPlugin.uninstall(dir, keepState = false) }
            log("logged out and deleted the plugin file")
        }, "mm-ts-logout").apply { isDaemon = true; start() }
    }

    private fun fail(g: Int, t: Throwable) {
        if (g != gen) return
        upd { it.copy(phase = ERROR, progress = -1f, message = t.message ?: t.javaClass.simpleName) }
        L.w("Link audio: Tailscale: error: ${t.javaClass.simpleName}: ${t.message}")
    }

    private fun dropAdapter() {
        TsBridge.current = TsBridge.None
        adapter?.clear(); adapter = null
    }

    class NotPublished : Exception("not published")

    private fun bringUp(g: Int, allowDownload: Boolean) {
        val ctx = app ?: return
        var b: TsNode? = node?.takeIf { remote?.dead == false }
        if (b == null) {
            val have = TsPlugin.installed(dir)
            if (have != null && !allowDownload) b = host(have)
            else {
                upd { it.copy(phase = CHECKING, message = tr("Checking the plugin…")) }
                val m = try { fetchManifest() } catch (e: NotPublished) {
                    if (have != null) null else {
                        if (g == gen) upd { it.copy(phase = NOT_PUBLISHED, message = tr("The plugin hasn't been released yet ({0}). Turn this switch on again after it's released to download it.", PLUGIN_TAG)) }
                        log("manifest 404: plugin not published yet"); return
                    }
                }
                if (g != gen) return
                b = if (m == null) host(have!!) else {
                    val a = m.forThisDevice() ?: throw IllegalStateException(tr("The plugin has no build for this phone ({0}; only 64-bit arm64 is supported)", System.getProperty("os.arch") ?: "?"))
                    if (have != null && have.version == m.version && have.sha256 == a.sha256) host(have) else {
                        upd { it.copy(phase = DOWNLOADING, progress = 0f, message = tr("Testing speed…")) }
                        val order = runCatching { kotlinx.coroutines.runBlocking { com.taocrypt.micmask.update.Updater.plan(ctx, a.urls.first()) } }.getOrDefault(listOf(null))
                        val urls = (order.map { com.taocrypt.micmask.update.Updater.mirrorUrl(it, a.urls.first()) } + a.urls).distinct()
                        log("downloading plugin ${a.file} (${a.size} bytes, sha256 ${a.sha256.take(12)}…), ${urls.size} source(s)")
                        upd { it.copy(message = tr("Downloading the plugin (about {0} MB)…", "%.1f".format(a.size / 1048576.0))) }
                        val inst = TsPlugin.install(dir, m, a.copy(urls = urls), { done, total -> upd { it.copy(progress = if (total > 0) done.toFloat() / total else -1f) } }, { g == gen })
                        log("plugin downloaded and SHA-256 verified: ${inst.file.name} (${inst.version})")
                        host(inst)
                    }
                }
            }
        }
        if (g != gen) return
        node = b
        val ver = runCatching { b.pluginVersion }.getOrDefault("?")
        runCatching { b.setLogFile(File(ctx.filesDir, "logs/tailscale-plugin.log").also { it.parentFile?.mkdirs() }.path) }
        upd { it.copy(phase = STARTING, progress = -1f, pluginVersion = ver, message = tr("Starting the node…")) }
        val host = TsLinkAdapter.hostName(LinkHub.deviceName(), "micmask-phone")
        // Hand over the interface list once before starting: the plugin's netmon uses the real list from the outset instead of a synthetic interface guessed by "dialing 8.8.8.8"
        runCatching { b.setInterfaces(TsInterfaces.currentJson()) }
        val url = b.start(stateDir.path, host, null, controlUrl.ifBlank { null }, ephemeral = false, waitMs = 15_000)
        runCatching { b.setInterfaces(TsInterfaces.currentJson()) }
        watchNet(b)
        log("node starting (plugin $ver, hostname $host${if (controlUrl.isNotBlank()) ", control server $controlUrl" else ""}, telemetry upload off)" + (if (url != null) ", login required" else ""))
        poll(g, b)
    }

    /** Hand the interface list to the plugin on network changes (Go cannot enumerate interfaces itself on Android) */
    private fun watchNet(b: TsNode) {
        val cm = app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        unwatchNet()
        val cb = object : ConnectivityManager.NetworkCallback() {
            private fun push() { runCatching { b.setInterfaces(TsInterfaces.currentJson()) }; LinkHub.refreshIps() }
            override fun onAvailable(network: Network) = push()
            override fun onLost(network: Network) = push()
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = push()
        }
        runCatching { cm.registerDefaultNetworkCallback(cb); netCb = cb }.onFailure { log("network callback registration failed: ${it.message}") }
    }

    private fun unwatchNet() {
        val cb = netCb ?: return; netCb = null
        runCatching { (app?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.unregisterNetworkCallback(cb) }
    }

    /** Status polling: every 2 seconds before login, every 5 seconds once online (including peers) */
    private fun poll(g: Int, b: TsNode) {
        var wasRunning = false
        var okMarked = false
        while (g == gen) {
            val st = runCatching { b.status(withPeers = true) }.getOrElse { fail(g, it); return }
            if (g != gen) return
            if (!okMarked && (st.running || st.loginUrl != null)) {
                okMarked = true
                // This app version + this plugin run normally: auto-start on later app launches from now on
                runCatching { val ctx = app!!; TsPlugin.installed(dir)?.let { prefs()?.edit()?.putString("ts_ok", "${CrashGuard.versionCode(ctx)}:${it.sha256}")?.apply() } }
            }
            val peers = st.peers.sortedWith(compareByDescending<TsPeer> { it.online }.thenBy { it.name })
            upd { it.copy(ips = st.ips, selfName = st.self ?: "", tailnet = st.tailnet ?: "", health = st.health, peers = peers) }
            when {
                st.running -> {
                    upd { it.copy(phase = RUNNING, loginUrl = null, message = "") }
                    if (!wasRunning) { wasRunning = true; onRunning(b) }
                }
                st.loginUrl != null -> upd { it.copy(phase = NEEDS_LOGIN, loginUrl = st.loginUrl, message = tr("Tailscale sign-in needed: tap \"Log in in browser\"")) }
                else -> upd { it.copy(phase = STARTING, message = st.error ?: tr("Connecting to the control server ({0})…", st.state)) }
            }
            if (wasRunning && !st.running) { wasRunning = false; dropAdapter(); LinkHub.refreshIps(); log("disconnected (${st.state})") }
            try { Thread.sleep(if (!st.running) 2000 else 5000) } catch (_: InterruptedException) { return }
        }
    }

    private fun onRunning(b: TsNode) {
        dropAdapter()
        val a = TsLinkAdapter(b, running = { _state.value.phase == RUNNING }, ips = { _state.value.ips }, peers = { _state.value.peers }, log = { log(it) })
        adapter = a
        TsBridge.current = a
        val s = _state.value
        log("online: tailnet ${s.tailnet.ifEmpty { "?" }}, this device ${s.ips.joinToString()} (${s.selfName}), peers ${s.peers.size}")
        LinkHub.refreshIps()
        // Receive already open (the port listened before the plugin): expose once more; later receive starts call expose via the shared protocol's MmLinkServer.start
        if (LinkHub.state.value.rxOn && LinkHub.proto == LinkHub.PROTO_MM)
            runCatching { if (a.expose(MmLink.DEFAULT_PORT)) log("port ${MmLink.DEFAULT_PORT} exposed to the tailnet (TCP + UDP)") }.onFailure { log("port expose failed: ${it.message}") }
    }

    // ------------------------------------------------------------ Manifest

    private fun get(url: String, timeoutMs: Int): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "MicMask-Android/${com.taocrypt.micmask.BuildConfig.VERSION_NAME}")
        try {
            val code = c.responseCode
            if (code != 200) return code to ""
            if (c.contentType?.startsWith("text/html") == true) return -2 to ""
            return code to c.inputStream.use { ins -> val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192); while (o.size() < (1 shl 20)) { val n = ins.read(buf); if (n < 0) break; o.write(buf, 0, n) }; String(o.toByteArray(), Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    /** Fetch the manifest directly from GitHub; 404 = unpublished. When the direct connection fails, two different mirrors must return identical content (to stop a single mirror tampering with the sha256) */
    private fun fetchManifest(gh: String = MANIFEST_GH): TsPlugin.Manifest {
        val ctx = app!!
        val direct = runCatching { get(gh, 8000) }
        direct.getOrNull()?.let { (code, body) ->
            if (code == 200) return TsPlugin.parseManifest(body)
            if (code == 404) throw NotPublished()
        }
        log("fetching manifest directly failed (${direct.exceptionOrNull()?.message ?: "HTTP " + direct.getOrNull()?.first}); falling back to mirrors (both mirrors must agree)")
        val got = ConcurrentHashMap<String, String>()
        val mirrors = (com.taocrypt.micmask.update.Updater.userMirrors(ctx) +
            runCatching { kotlinx.coroutines.runBlocking { com.taocrypt.micmask.update.Updater.mirrorCandidates(ctx) } }.getOrDefault(com.taocrypt.micmask.update.Updater.BUILTIN_MIRRORS)).distinct()
        val ts = mirrors.map { m -> Thread({ runCatching { get(com.taocrypt.micmask.update.Updater.mirrorUrl(m, gh), 8000) }.getOrNull()?.let { (c, b) -> if (c == 200 && b.isNotBlank()) got[m] = b else if (c == 404) got[m] = "404" } }, "mm-ts-mf").apply { isDaemon = true; start() } }
        ts.forEach { it.join(10_000) }
        val best = got.values.groupingBy { it }.eachCount().maxByOrNull { it.value }
        if (best != null && best.value >= 2) { if (best.key == "404") throw NotPublished(); return TsPlugin.parseManifest(best.key) }
        throw IllegalStateException(tr("Couldn't get the plugin manifest: GitHub is unreachable and mirror results aren't enough to confirm it ({0} mirrors responded)", got.size))
    }
}
