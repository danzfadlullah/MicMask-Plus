package com.taocrypt.micmask.link

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.taocrypt.micmask.L
import com.taocrypt.micmask.inject.FxChain
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.NetworkInterface

/** MicYou-protocol receiver discovered on the LAN: a MicYou PC app, or a MicMask phone with "receive" on */
data class LinkDevice(val name: String, val host: String, val port: Int, val phone: Boolean, val proto: Int = LinkHub.PROTO_MICYOU,
    /** Device-ID prefix in the mDNS TXT record (8 hex digits, present only for the MicMask native protocol) */
    val id: String = "",
    /** round7: capability bits in the mDNS TXT "caps" entry (MmLink.CAP_*, discovery metadata only, wire format unchanged); -1 = the peer did not broadcast (old version / PC app) */
    val caps: Int = -1)

/**
 * Saved device: a receiver we connected to when sending (ROLE_TARGET), or a sender that connected to this device's "receive" (ROLE_SENDER).
 * The native protocol identifies devices by the handshake device ID ([id], 32 hex digits), recognising them even after an address change; the MicYou-compatible protocol has no ID and is keyed by address.
 */
data class SavedDevice(
    val key: String, val id: String, val name: String, val alias: String, val host: String, val port: Int,
    val code: String, val proto: Int, val role: Int, val lastOk: Long, val phone: Boolean,
) {
    val label get() = alias.ifEmpty { name.ifEmpty { host } }
    val isTarget get() = role and LinkHub.ROLE_TARGET != 0
}

data class LinkState(
    // Sending
    val txOn: Boolean = false,
    val txConnected: Boolean = false,
    val txTarget: String = "",
    val txStatus: String = "",
    val txSource: String = "",
    val txPackets: Long = 0,
    val txKbps: Int = 0,
    val txRtt: Int = -1,
    val txPeerLoss: Float = -1f,
    val txPeerLatency: Int = -1,
    // Receiving
    val rxOn: Boolean = false,
    val rxPeer: String? = null,
    val rxStatus: String = "",
    /** 12-09: network hint on the receive card (mDNS broadcast ineffective / this device's hotspot on); empty = no hint */
    val rxNetHint: String = "",
    val rxPackets: Long = 0,
    val rxLost: Long = 0,
    val rxBufMs: Int = 0,
    val rxLatency: Int = -1,
    val rxInjecting: Boolean = false,
    val rxPlayback: Boolean = false,
    /** USB receive: the port is held by the PC app's USB mapping (adb reverse), so do not listen; instead receive audio returned by the PC on this device's sending connection to 127.0.0.1 */
    val rxUsb: Boolean = false,
    // Protocol: 0 = MicMask native (MicMask Link v1, encrypted), 1 = MicYou-compatible (plaintext)
    val proto: Int = 0,
    /** MicMask native protocol: the 6-digit pairing code shown while this device acts as the receiver */
    val code: String = "",
    val txCodec: String = "",
    /** Send stage: 0 idle, 1 connecting, 2 connected, 3 waiting for auto-reconnect */
    val txPhase: Int = 0,
    /** The most recent ending was an error (red hint) rather than a user stop */
    val txError: Boolean = false,
    val txTransport: String = "",
    val saved: List<SavedDevice> = emptyList(),
    val auto: Boolean = true,
    /** All of this device's interface addresses (including VPN / virtual interfaces) */
    val addrs: List<MmNet.LocalAddr> = emptyList(),
    /** The last search found no device at all (prompt to enter the address manually across subnets) */
    val searchEmpty: Boolean = false,
    /** Bidirectional: receive injection + send from the real microphone (opens this device's mic; some apps may be silenced by the system's concurrent-recording arbitration) */
    val biDir: Boolean = false,
    // Inference node (round 5)
    /** Weak device: currently asking the peer to voice-convert for us (automatic since alpha.25: requested only when this device's "receive" is on and the peer's "voice-convert for peer" is on; we send raw audio, the peer converts and returns it for injection) */
    val vcRemote: Boolean = false,
    /** Weak device: peer node status (one line: voice, load, temperature, inference time); empty = the peer is off / not connected */
    val vcPeer: String = "",
    /** Weak device: the peer does not have "voice-convert for peer" on, or its version is too old, so raw audio is not sent for now */
    val vcPeerMissing: Boolean = false,
    /** One-line reason when an ask-to-voice-convert request auto-stops (alpha.25: the peer turned off "voice-convert for peer" / is busy -> fall back to ordinary sending); empty = none */
    val modeNote: String = "",
    /** Powerful device: "voice-convert for peer" switch */
    val vcNode: Boolean = false,
    /** Powerful device: who is currently being voice-converted for (empty = no requester) */
    val vcServing: String = "",
    /** Powerful device: node status (loading / inference time / error) */
    val vcNodeLine: String = "",
    // Round 6
    /** End-to-end latency (ms, -1 = unknown) and its source: ask-to-voice-convert = measured by markers; link sending = monitor-stream round trip or peer estimate; receiving = local estimate */
    val e2eMs: Int = -1,
    val e2eSrc: String = "",
    /** Ask-to-voice-convert: one line of per-stage times (uplink / block assembly / inference / return buffer / downlink) */
    val vcSegLine: String = "",
    /** Encryption state of the send / receive connection (empty = not connected): "encrypted" / "unencrypted (inside a Tailscale tunnel)" */
    val txCrypto: String = "",
    val rxCrypto: String = "",
    /** Hint shown when the connection goes through a tunnel yet stays encrypted and the user has not enabled "no encryption inside tunnels" */
    val tunnelHint: String = "",
    val plainOn: Boolean = false,
    /** Sidetone: mode (LinkMonitor.MODE_*), source description, latency */
    val monMode: Int = 0,
    val monGain: Int = 0,
    val monSrc: String = "",
    val monMs: Int = -1,
    val jitterMs: Float = 0f,
    val overlay: Boolean = false,
    /** Powerful device: denoise (0 follow local, 1 on, 2 off), no inference for silence, use the peer's speaker embedding */
    val vcNodeDn: Int = 0,
    val vcNodeGate: Boolean = true,
    val vcNodeVp: Boolean = true,
    // This device
    val name: String = "",
    val ips: List<String> = emptyList(),
    val devices: List<LinkDevice> = emptyList(),
    val discovering: Boolean = false,
    /** alpha.25: "receive" switch (received audio is injected / played out). The listener ([rxOn]) runs while "receive" or "voice-convert for peer" is on */
    val rxWant: Boolean = false,
    /** alpha.25: advanced "auto-ask peer to voice-convert" (on by default) */
    val vcAuto: Boolean = true,
    /** Protocol revision 2 (E8): allow paired devices to switch this device's voice (prefs link_voice_remote, off by default) */
    val voiceRemote: Boolean = false,
    /** Protocol revision 2 (B9b): stereo sending (experimental, prefs link_stereo_tx, off by default; effective only when sending the raw microphone and the peer supports stereo) */
    val stereoTx: Boolean = false,
)

/** Unified facade for a send connection: one adapter each for MicYou-compatible (MicYouClient) and MicMask native (MmSession) */
internal interface LinkTx {
    val closed: Boolean
    val closeReason: String
    val sentPackets: Long
    val sentBytes: Long
    val rttMs: Int
    val peerLoss: Float?
    val peerJitter: Float?
    val peerLatency: Int?
    val transport: String
    val codec: String
    /** Where the actual send encoding came from (for logging, not translated); empty when undecided / not applicable */
    val codecWhy: String get() = ""
    fun send(s: ShortArray, off: Int = 0, len: Int = s.size)
    fun close(reason: String)
}

private class MicYouTx(val c: MicYouClient) : LinkTx {
    override val closed get() = c.closed
    override val closeReason get() = c.closeReason
    override val sentPackets get() = c.sentPackets
    override val sentBytes get() = c.sentBytes
    override val rttMs get() = c.rttMs
    override val peerLoss get() = c.peerStats?.packetLoss
    override val peerJitter get() = c.peerStats?.jitterMs
    override val peerLatency get() = c.peerStats?.latencyMs
    override val transport get() = if (c.tcpOnly) "TCP" else "UDP"
    override val codec get() = "PCM"
    override fun send(s: ShortArray, off: Int, len: Int) = c.send(s, off, len)
    override fun close(reason: String) = c.close(reason)
}

private class MmTx(val s: MmSession) : LinkTx {
    override val closed get() = s.closed
    override val closeReason get() = s.closeReason
    override val sentPackets get() = s.txPackets
    override val sentBytes get() = s.txBytes
    override val rttMs get() = s.rttMs
    override val peerLoss get() = s.peerStats?.loss
    override val peerJitter get() = s.peerStats?.jitterMs
    override val peerLatency get() = s.peerStats?.latencyMs
    override val transport get() = if (s.udpTx) "UDP" else "TCP"
    override val codec get() = when (s.txCodec) { MmLink.CODEC_OPUS -> "Opus"; MmLink.CODEC_PCM16 -> "PCM"; else -> "?" }
    /** This device's mmCfg always pins followPeerCodec=true: follow the peer's declared receive preference (CAP_PREF_RX) when present, otherwise an old peer follows this device's "codec preference" */
    override val codecWhy get() = s.peerCaps?.let { pc -> if (pc.prefRx) "using $codec per the peer's receive preference" else "the peer is an old version (no receive preference declared); using the local codec preference $codec" } ?: ""
    override fun send(s: ShortArray, off: Int, len: Int) = this.s.sendPcm(s, off, len)
    override fun close(reason: String) = s.close(reason)
}

/** Unified facade for the receiver side */
internal interface LinkRx {
    val packets: Long
    val lost: Long
    val reordered: Long
    val late: Long
    val jitterMs: Float
    val rttMs: Int
    val peer: String?
    val transport: String
    val rejected: Long
    /** MicYou-compatible: number of received Opus packets that could not be decoded; always 0 for the native protocol */
    val opusPackets: Long
    /** Native protocol: codec and FEC/PLC statistics */
    val extra: String
    fun stop()
}

private class MicYouRx(val s: MicYouServer) : LinkRx {
    override val packets get() = s.packets
    override val lost get() = s.lost
    override val reordered get() = s.reordered
    override val late get() = s.late
    override val jitterMs get() = s.jitterMs
    override val rttMs get() = s.rttMs
    override val peer get() = s.peer
    override val transport get() = if (s.transport == "tcp") "TCP" else "UDP"
    override val rejected get() = s.rejected
    override val opusPackets get() = s.opusPackets
    override val extra get() = ""
    override fun stop() = s.stop()
}

/** Native-protocol receive statistics: [srv] the listener's current session; [fixed] = when one session is bidirectional, audio received on the send connection (this device is the client) */
private class MmRx(val srv: MmLinkServer?, val fixed: MmSession? = null) : LinkRx {
    val c get() = fixed ?: srv?.current
    override val packets get() = c?.rxPackets ?: 0L
    override val lost get() = c?.rxLost ?: 0L
    override val reordered get() = c?.rxReordered ?: 0L
    override val late get() = c?.rxLate ?: 0L
    override val jitterMs get() = c?.jitterMs ?: 0f
    override val rttMs get() = c?.rttMs ?: -1
    override val peer get() = c?.let { "${it.peerName}（${it.peerIp.hostAddress}）" }
    override val transport get() = c?.let { if (it.lastAudioMs > 0 && it.rxCodec >= 0) (if (it.rxViaUdp) "UDP" else "TCP") else "" } ?: ""
    val tcp get() = c?.let { it.lastAudioMs > 0 && !it.rxViaUdp } ?: false
    override val rejected get() = c?.rxRejected ?: 0L
    override val opusPackets get() = 0L
    override val extra get() = c?.let { " codec=${when (it.rxCodec) { MmLink.CODEC_OPUS -> "Opus"; MmLink.CODEC_PCM16 -> "PCM"; else -> "?" }}" + (if (it.rxCodec == MmLink.CODEC_OPUS) " FEC-recovered ${it.fecFrames} PLC-concealed ${it.plcFrames}" else "") +
        (if (fixed != null) " same-connection bidirectional" else "") + " heartbeat timeout ${it.heartbeatMs / 1000.0}s" + (if (it.tcpAudioDropped > 0) " TCP backlog drops ${it.tcpAudioDropped}" else "") } ?: ""
    override fun stop() { srv?.stop() }
}

/**
 * Link (2.1.1-alpha.11, MVP): LAN audio send/receive compatible with the MicYou protocol. Everything is off by default and runs only when the user enables it on the "Link" page.
 *  - Sending: send "the audio the peer actually hears" to a MicYou PC app or another MicMask device. While voice conversion runs, take the tapBuf (TX_LINK) before shell injection; with voice conversion off, the app records the raw microphone itself.
 *  - Receiving: this device acts as the MicYou "PC endpoint" (TCP 8554 / UDP 8555 + mDNS broadcast _micyou._tcp); received PCM is injected into the target app via the real-time voice-conversion external channel (TX_LIVE_PUSH);
 *    without Shizuku/ROOT/system permission it can only play outloud. It takes over the microphone only while audio flows, and stops injection and restores the real microphone on disconnect or after 3 s without audio.
 * Networking all runs inside the app process (kept alive by the [LinkService] foreground service); no encryption, LAN only.
 */
@SuppressLint("StaticFieldLeak")
object LinkHub {
    private val _state = MutableStateFlow(LinkState())
    val state: StateFlow<LinkState> = _state
    private fun upd(f: (LinkState) -> LinkState) { synchronized(this) { _state.value = f(_state.value) } }

    @Volatile private var app: Context? = null
    /** Injection target and recording source (provided by MainViewModel, consistent with real-time voice conversion) */
    @Volatile var targetProvider: (() -> Pair<String, Int>)? = null

    const val PRIME_MS = 80
    const val SR = MicYou.SR
    const val PROTO_MM = 0
    const val PROTO_MICYOU = 1

    /** Current protocol (prefs link_proto, MicMask native by default); cannot be switched while sending/receiving is active */
    @Volatile var proto = PROTO_MM; private set

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        migrateLayout()
        rxInj = rxWanted()
        proto = prefs()?.getInt("link_proto", PROTO_MM)?.takeIf { it == PROTO_MM || it == PROTO_MICYOU } ?: PROTO_MM
        upd { it.copy(name = deviceName(), proto = proto, code = if (proto == PROTO_MM) pairCode() else "", saved = loadSaved(), auto = autoOn(),
            vcRemote = false, vcNode = prefs()?.getBoolean("link_vc_node", false) ?: false, rxWant = rxInj, vcAuto = vcAutoOn(),
            plainOn = plainOn(), monMode = monMode(), monGain = monGain(), overlay = prefs()?.getBoolean("link_overlay", false) ?: false,
            vcNodeDn = prefs()?.getInt("link_vc_dn", 0) ?: 0, vcNodeGate = prefs()?.getBoolean("link_vc_gate", true) ?: true, vcNodeVp = prefs()?.getBoolean("link_vc_vp", true) ?: true,
            voiceRemote = voiceRemoteOn(), stereoTx = stereoTxOn()) }
        LinkMonitor.mode = monMode()
        LinkMonitor.gainDb = monGain() * 6
        // Remote connection (Tailscale, experimental, round 5): it was on last time and the plugin is downloaded -> start the node in the background
        runCatching { LinkTailscale.init(ctx) }.onFailure { L.w("Link audio: Tailscale init failed: ${it.message}") }
    }

    // ================================================================= Device name

    fun defaultDeviceName(): String = "MicMask-" + (Build.MODEL ?: "Android").replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "Android" }.take(24)

    /** Keep only letters (including CJK), digits, spaces, and _ . -; at most 24 characters and at most 60 UTF-8 bytes (the mDNS instance-name limit is 63) */
    fun sanitizeName(raw: String): String {
        var n = raw.replace(Regex("[^\\p{L}\\p{N} _.-]"), "").replace(Regex("\\s+"), " ").trim().take(24)
        while (n.toByteArray(Charsets.UTF_8).size > 60) n = n.dropLast(1)
        return n.trim()
    }

    /** Custom device name (empty = restore default). When receive is on and nobody is connected, immediately reopen receive so the mDNS broadcast and handshake use the new name */
    fun setDeviceName(raw: String): String {
        val n = sanitizeName(raw)
        prefs()?.edit()?.apply { if (n.isEmpty() || n == defaultDeviceName()) remove("link_dev_name") else putString("link_dev_name", n) }?.apply()
        val shown = deviceName()
        upd { it.copy(name = shown) }
        L.i("Link audio: device name → $shown")
        if (rxRun && server?.peer == null) { stopReceive(user = false); startReceive(user = false) }
        return shown
    }

    // ================================================================= Saved devices

    const val ROLE_TARGET = 1
    const val ROLE_SENDER = 2

    private fun loadSaved(): List<SavedDevice> = runCatching {
        val a = org.json.JSONArray(prefs()?.getString("link_saved", "[]") ?: "[]")
        (0 until a.length()).map { i -> a.getJSONObject(i).let { o ->
            SavedDevice(o.optString("key"), o.optString("id"), o.optString("name"), o.optString("alias"), o.optString("host"), o.optInt("port"),
                o.optString("code"), o.optInt("proto"), o.optInt("role"), o.optLong("last"), o.optBoolean("phone"))
        } }.filter { it.key.isNotEmpty() }
    }.getOrDefault(emptyList())

    private fun storeSaved(l: List<SavedDevice>) {
        val a = org.json.JSONArray()
        l.forEach { d -> a.put(org.json.JSONObject().put("key", d.key).put("id", d.id).put("name", d.name).put("alias", d.alias).put("host", d.host).put("port", d.port)
            .put("code", d.code).put("proto", d.proto).put("role", d.role).put("last", d.lastOk).put("phone", d.phone)) }
        prefs()?.edit()?.putString("link_saved", a.toString())?.apply()
        upd { it.copy(saved = l) }
    }

    private val savedLock = Any()

    /** Remember / update a device: merge by ID when there is one (also merging away the ID-less record at the same address), otherwise by address */
    private fun upsertSaved(id: String, name: String, host: String, port: Int, code: String, p: Int, role: Int, phone: Boolean): SavedDevice = synchronized(savedLock) {
        val l = _state.value.saved.toMutableList()
        val addrKey = "addr:$p:$host:$port"
        val i = l.indexOfFirst { if (id.isNotEmpty()) it.id == id else it.key == addrKey }
        val old = if (i >= 0) l.removeAt(i) else null
        if (id.isNotEmpty() && role == ROLE_TARGET) l.removeAll { it.id.isEmpty() && it.key == addrKey }
        if (old != null && id.isNotEmpty() && (old.host != host || old.port != port) && host.isNotEmpty()) L.i("Link audio: auto-connect: saved device '${old.label}' (ID ${id.take(8)}) address ${old.host}:${old.port} → $host:$port")
        val d = SavedDevice(old?.key ?: (if (id.isNotEmpty()) id else addrKey), id, name.ifEmpty { old?.name ?: "" }, old?.alias ?: "",
            if (role == ROLE_TARGET || old == null || !old.isTarget) host else old.host, if (role == ROLE_TARGET || old == null || !old.isTarget) port else old.port,
            code.ifEmpty { old?.code ?: "" }, p, (old?.role ?: 0) or role, System.currentTimeMillis(), phone)
        l.add(0, d)
        storeSaved(l.take(30))
        d
    }

    fun renameSaved(key: String, alias: String) = synchronized(savedLock) {
        val a = sanitizeName(alias)
        storeSaved(_state.value.saved.map { if (it.key == key) it.copy(alias = if (a == it.name) "" else a) else it })
        L.i("Link audio: saved device renamed → ${a.ifEmpty { "(default)" }}")
    }

    fun deleteSaved(key: String) = synchronized(savedLock) {
        val d = _state.value.saved.firstOrNull { it.key == key }
        storeSaved(_state.value.saved.filterNot { it.key == key })
        d?.let { L.i("Link audio: deleted saved device '${it.label}'") }
    }

    /** Which saved device a discovered device corresponds to: native protocol by ID prefix, otherwise by name + protocol */
    fun savedFor(d: LinkDevice): SavedDevice? = _state.value.saved.firstOrNull { d.id.isNotEmpty() && it.id.startsWith(d.id) }
        ?: _state.value.saved.firstOrNull { it.name == d.name && it.proto == d.proto }

    /** The pairing code remembered for this device (saved devices -> old versions keyed by name) */
    fun codeFor(d: LinkDevice): String = savedFor(d)?.code?.takeIf { it.length == 6 } ?: savedCode(d.name)

    // ================================================================= Auto-connect

    fun autoOn(): Boolean = prefs()?.getBoolean("link_auto", true) ?: true
    fun setAuto(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_auto", on)?.apply()
        upd { it.copy(auto = on) }
        L.i("Link audio: auto-connect ${if (on) "on" else "off"}")
    }
    private fun rxWanted(): Boolean = prefs()?.getBoolean("link_rx_want", false) ?: false
    private fun setRxWanted(v: Boolean) { prefs()?.edit()?.putBoolean("link_rx_want", v)?.apply(); rxInj = v; upd { it.copy(rxWant = v) }; writeLegacy() }
    /** alpha.25: "receive" is on (cached, read for every packet on the network thread): received audio is then injected / played out; with only "voice-convert for peer" on, the listener still runs but does not inject others' audio */
    @Volatile private var rxInj = false
    /** Whether the listener should run: "receive" or "voice-convert for peer" either one on */
    private fun listenWanted() = rxWanted() || vcNodeOn()
    /** alpha.25: whether auto-connect should initiate sending (the user connected manually = yes; the user tapped stop manually = no). Replaces the alpha.19 mode layer's "sending-type modes" */
    private fun txWanted(): Boolean = prefs()?.getBoolean("link_tx_want", true) ?: true
    private fun setTxWanted(v: Boolean) { if (txWanted() != v) { prefs()?.edit()?.putBoolean("link_tx_want", v)?.apply(); writeLegacy() } }

    /** The user tapped "Stop sending" manually: do not auto-initiate again in this process until the user starts manually again */
    @Volatile private var userStoppedTx = false
    /** Before this time, an mDNS-discovered paired device auto-connects (20 seconds after opening the app / the Link page) */
    @Volatile private var autoWindowUntil = 0L
    @Volatile private var lastKickMs = 0L

    /** The app returned to the foreground (MainActivity.onResume): triggered at most once per 30 seconds */
    fun onForeground() {
        if (app == null) return
        val now = System.currentTimeMillis()
        if (now - lastKickMs < 30_000) return
        lastKickMs = now
        autoKick("App opened")
    }

    /**
     * Auto-connect entry point:
     *  - Receive: "receive" was on last time (the user did not turn it off manually) -> reopen the listener;
     *  - Send: with a paired receiver -> try the last address in turn (most recently successful first, at most 3 devices), while searching mDNS for 20 seconds and recognising address-changed devices by device ID.
     * Called only while the app is in the foreground (Android does not allow starting a new microphone foreground service in the background).
     */
    fun autoKick(reason: String) {
        if (app == null || !autoOn()) return
        if (listenWanted() && !rxOpen) { rxRetryN = 0; L.i("Link audio: auto-connect: resuming ${if (rxWanted()) "receive" else "listen-only (for peer voice change)"} ($reason)"); startReceive(user = false) }
        if (txRun || userStoppedTx || !txWanted()) return
        // alpha.25: restore alpha.17's "send" and "receive" cards both being openable at once: while receive injection runs, also auto-connect saved devices to send (real microphone, preventing loopback), no longer skipping the same device that is sending audio to us
        val cands = savedTargets()
        if (cands.isEmpty()) return
        if (!hasMic() && !MicInjector.liveOn) { L.i("Link audio: auto-connect: skipping send, no recording permission"); return }
        autoWindowUntil = System.currentTimeMillis() + 20_000
        if (proto == PROTO_MM && cands.any { it.id.isNotEmpty() }) discoverFor(20_000)
        L.i("Link audio: auto-connect ($reason): trying ${cands.size} saved device(s): ${cands.joinToString { "${it.label}@${it.host}:${it.port}" }}")
        launchTx(cands, auto = true)
    }

    private fun savedTargets(): List<TxTarget> = _state.value.saved
        .filter { it.isTarget && it.proto == proto && it.host.isNotEmpty() && (proto != PROTO_MM || it.code.length == 6) }
        .sortedByDescending { it.lastOk }.take(3)
        .map { TxTarget(it.host, it.port, it.label, it.code, it.id) }

    /** An mDNS-discovered device: update the address of a saved one; auto-connect within the auto-connect window when not currently sending */
    private fun onDiscovered(d: LinkDevice) {
        val sv = savedFor(d) ?: return
        if (sv.id.isNotEmpty() && d.id.isNotEmpty() && (sv.host != d.host || sv.port != d.port) && sv.isTarget) synchronized(savedLock) {
            L.i("Link audio: auto-connect: mDNS recognized saved device '${sv.label}' (ID ${sv.id.take(8)}) at a new address ${d.host}:${d.port} (was ${sv.host}:${sv.port})")
            storeSaved(_state.value.saved.map { if (it.key == sv.key) it.copy(host = d.host, port = d.port) else it })
        }
        if (autoOn() && !txRun && !userStoppedTx && txWanted() && deviceFits(d) && System.currentTimeMillis() < autoWindowUntil && sv.isTarget && sv.proto == proto && (proto != PROTO_MM || sv.code.length == 6)) {
            L.i("Link audio: auto-connect: mDNS discovered paired device '${sv.label}' → connecting to ${d.host}:${d.port}")
            launchTx(listOf(TxTarget(d.host, d.port, sv.label, sv.code, sv.id)), auto = true)
        }
    }

    private fun prefs() = app?.let { com.taocrypt.micmask.Prefs.main(it) }

    /** Switch protocol: allowed only while both sending and receiving are stopped */
    fun setProto(p: Int): Boolean {
        if (busy || (p != PROTO_MM && p != PROTO_MICYOU)) return false
        if (rxViaTx) stopReceive(user = false)   // USB receive only makes sense under the native protocol
        stopDiscovery()
        proto = p
        prefs()?.edit()?.putInt("link_proto", p)?.apply()
        upd { it.copy(proto = p, devices = emptyList(), txStatus = "", rxStatus = "", code = if (p == PROTO_MM) pairCode() else "") }
        L.i("Link audio: protocol → ${if (p == PROTO_MM) "MicMask native" else "MicYou-compatible"}")
        return true
    }

    /** This device's ID (16 bytes, randomly generated and saved on first use) */
    fun deviceId(): ByteArray {
        val sp = prefs() ?: return MmCrypto.random(16)
        val h = sp.getString("link_dev_id", null)
        if (h != null && h.length == 32) return P256.hex(h)
        val id = MmCrypto.random(16)
        sp.edit().putString("link_dev_id", id.joinToString("") { "%02x".format(it) }).apply()
        return id
    }

    /** Pairing code shown while this device acts as the receiver (6 digits, saved; the user can change it on the page) */
    fun pairCode(): String {
        val sp = prefs() ?: return "000000"
        sp.getString("link_code", null)?.takeIf { it.length == 6 && it.all(Char::isDigit) }?.let { return it }
        return MmCrypto.newPairingCode().also { sp.edit().putString("link_code", it).apply() }
    }

    fun regenCode() {
        val c = MmCrypto.newPairingCode()
        prefs()?.edit()?.putString("link_code", c)?.apply()
        upd { it.copy(code = c) }
        L.i("Link audio: pairing code changed")
    }

    /** The sender remembers each receiver's pairing code (by device name) and autofills it next time */
    fun savedCode(key: String): String = prefs()?.getString("link_peer_code_$key", "") ?: ""
    fun saveCode(key: String, code: String) { prefs()?.edit()?.putString("link_peer_code_$key", code)?.apply() }

    /**
     * MicMask native protocol codec preference: 0 = Opus (default, saves bandwidth, loss-resistant), 1 = PCM (USB/hotspot, one fewer codec pass).
     * Since 2.1.1-alpha.13 "receiver preference wins": while receiving, tell the peer to send with this codec; while sending, follow the receiver's preference (this setting is used only when the peer is an old version).
     * 12-08: phone -> PC sends per the PC app's "receive codec" (the PC app used to hard-code Opus, and users mistook the phone's PCM choice being switched back to Opus); the protocol default is unchanged,
     * only the UI text was clarified, and the send log states where the actual codec came from ([codecWhy]).
     */
    fun codecPref(): Int = prefs()?.getInt("link_codec", 0) ?: 0
    /**
     * Protocol revision 2 (A11): also changeable while sending/receiving is active. Afterwards, resend capabilities to live connections (the receiver-side session + the send session),
     * and the peer (since 2.1.1-alpha.13) immediately sends to this device per the new receive preference; an older peer uses its own setting (as before)
     */
    fun setCodecPref(v: Int) {
        prefs()?.edit()?.putInt("link_codec", v)?.apply()
        val c = if (v == 1) MmLink.CODEC_PCM16 else MmLink.CODEC_OPUS
        val ss = liveMmSessions()
        var n = 0
        for (x in ss) { x.setTxPrefer(c); if (x.setRxPrefer(c)) n++ }
        L.i("Link audio: codec preference → ${if (v == 1) "PCM" else "Opus"}, notified $n connected device(s) (peers from 2.1.1-alpha.13 send per it immediately)")
    }

    /** All live native-protocol sessions of this device (send connections + receiver-side sessions, deduplicated) */
    private fun liveMmSessions(): List<MmSession> = (listOfNotNull((client as? MmTx)?.s) + ((server as? MmRx)?.srv?.sessions() ?: emptyList()) +
        listOfNotNull((server as? MmRx)?.c)).filter { !it.closed }.distinct()

    private fun mmCfg(intent: Int) = MmLinkConfig(deviceId(), deviceName(), "android", intent,
        if (codecPref() == 1) MmLink.CODEC_PCM16 else MmLink.CODEC_OPUS, followPeerCodec = true, plainInTunnel = plainOn(), extraCaps = MmLink.CAP_MON or MmLink.CAP_VOICE,
        dynCaps = { if (voiceRemoteOn()) MmLink.CAP_VOICE_CTL else 0 }, voiceCtlAllowed = { voiceRemoteOn() })

    /** Intent of the send connection: send; while "receive" is also on (native protocol) additionally declare receive - if the peer is also sending, it can return audio directly on this connection (one bidirectional session) */
    private fun txIntent() = MmLink.CAP_SEND or (if ((rxOpen && rxInj && rxProto == PROTO_MM) || vcReqNow) MmLink.CAP_RECV else 0) or (if (vcReqNow) MmLink.CAP_VC_REQ else 0) or
        (if (monWanted()) MmLink.CAP_MON_REQ else 0)
    /**
     * Round 6: when what this device sends is neither converted output (not voice-converting locally) nor ask-to-voice-convert (which returns anyway), ask the peer to return a monitor stream as sidetone.
     * alpha.25: do not request during receive injection (sending takes the real microphone via tapmic): what enters the target app is the received stream, and sidetone plays that directly ([onRxPcmFrom]) instead of asking the peer to return another copy
     */
    private fun monWanted() = LinkMonitor.mode != LinkMonitor.MODE_OFF && !vcReqNow && txSrcNow != "tap" && txSrcNow != "tapmic"
    @Volatile private var txSrcNow = ""

    /** Sync a "receive" switch change to the sending connection (resend CAPS) */
    private fun syncTxIntent() { ((client as? MmTx)?.s)?.takeIf { !it.closed }?.updateIntent(txIntent()) }

    /** QR-code content of the receive page: all of this device's addresses + port + pairing code + device ID + name */
    /** Receiver-side QR-code content: compact spelling (h + c only, see [MmPairUri.encodeQr]); old scanning ends still parse it */
    fun pairUri(): String = MmPairUri(_state.value.addrs.map { it.ip }.ifEmpty { localIps() }, MmLink.DEFAULT_PORT, pairCode(), MmNet.hex(deviceId()), deviceName()).encodeQr()

    /** QR-code connection: try the QR code's addresses in the order "same subnet > LAN > tunnel > IPv6"; remember the device once connected (including pairing code and device ID) */
    fun connectScanned(text: String): Boolean {
        val u = MmPairUri.parse(text) ?: return false
        if (proto != PROTO_MM && !setProto(PROTO_MM)) { upd { it.copy(txStatus = tr("Can't switch protocol while sending or receiving; stop first"), txError = true) }; return true }
        val order = MmNet.orderHosts(u.hosts, MmNet.localAddrs().map { it.ip })
        L.i("Link audio: QR-code connect" + (if (u.name.isNotEmpty()) " \"${u.name}\"" else "") + (if (u.id.isNotEmpty()) " (ID ${u.id.take(8)})" else "") + " address ${order.joinToString()} port ${u.port}")
        userStoppedTx = false
        launchTx(order.map { TxTarget(it, u.port, u.name, u.code, u.id) }, auto = false)
        return true
    }

    /** This device's name: customised in settings, otherwise "MicMask-<model>". Used for mDNS broadcast and handshake display */
    fun deviceName(): String = prefs()?.getString("link_dev_name", null)?.let { sanitizeName(it) }?.takeIf { it.isNotEmpty() } ?: defaultDeviceName()

    /** All of this device's IPv4 addresses (Wi-Fi/hotspot/USB first, including VPN virtual interfaces such as EasyTier/Tailscale/ZeroTier, cellular last) */
    fun localIps(): List<String> = MmNet.localAddrs(includeV6 = false).map { it.ip }

    fun refreshIps() { val a = MmNet.localAddrs(); upd { it.copy(ips = a.filter { x -> !x.v6 }.map { x -> x.ip }, addrs = a) } }

    val rxInjecting get() = _state.value.rxInjecting
    val busy get() = _state.value.txOn || _state.value.rxOn

    // ================================================================= Discovery (NsdManager)

    private var nsd: NsdManager? = null
    private var discL: NsdManager.DiscoveryListener? = null
    private val resolveQ = ArrayDeque<NsdServiceInfo>()
    @Volatile private var resolving = false
    @Volatile private var myServiceName: String? = null

    fun startDiscovery() = startDiscovery(0)

    private fun startDiscovery(attempt: Int) {
        val c = app ?: return
        if (discL != null) return
        val m = c.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsd = m
        if (attempt == 0) upd { it.copy(discovering = true, devices = emptyList(), searchEmpty = false) }
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) { started.set(true); L.i("Link audio: discovery started $t${if (attempt > 0) " (attempt ${attempt + 1})" else ""}") }
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {
                started.set(true); L.w("Link audio: discovery failed err=$e (attempt ${attempt + 1})")
                main.post { if (discL === this) { discL = null; discRetry(attempt, "discovery failed err=$e") } }
            }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onServiceFound(si: NsdServiceInfo) {
                if (si.serviceName == myServiceName) return
                synchronized(resolveQ) { resolveQ.addLast(si) }
                pumpResolve()
            }
            override fun onServiceLost(si: NsdServiceInfo) {
                upd { s -> s.copy(devices = s.devices.filterNot { it.name == si.serviceName }) }
            }
        }
        discL = l
        val p = proto
        runCatching { m.discoverServices(if (p == PROTO_MM) MmLink.MDNS_TYPE else MicYou.MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { L.w("Link audio: discoverServices failed ${it.message}"); discL = null; discRetry(attempt, "discoverServices threw ${it.javaClass.simpleName}"); return }
        // 12-09: when the system NSD is stuck, not even "discovery started" is called back -> stop after 5 s without a callback and retry with a fresh listener
        main.postDelayed({
            if (discL !== l || started.get()) return@postDelayed
            L.w("Link audio: discovery got no callback for ${NSD_TIMEOUT_MS / 1000} s (attempt ${attempt + 1}; system NSD may be stuck); stopping and rediscovering")
            discL = null
            runCatching { m.stopServiceDiscovery(l) }
            discRetry(attempt, "no callback for ${NSD_TIMEOUT_MS / 1000} s")
        }, NSD_TIMEOUT_MS)
    }

    /** Main thread: back off and retry after a discovery start failure / timeout; when attempts run out, end the search (the UI shows "nothing found... enter the IP manually") */
    private fun discRetry(attempt: Int, why: String) {
        if (!_state.value.discovering) return
        if (attempt >= NSD_RETRY_S.size) {
            L.w("Link audio: discovery still did not start after ${NSD_RETRY_S.size} retries ($why); scan the QR code or enter the peer IP manually")
            stopDiscovery(); return
        }
        val w = NSD_RETRY_S[attempt]
        L.i("Link audio: retrying discovery in ${w}s (attempt ${attempt + 2}, reason: $why)")
        main.postDelayed({ if (_state.value.discovering && discL == null) startDiscovery(attempt + 1) }, w * 1000L)
    }

    /** Old Android versions resolve only one service at a time, so resolve them one by one in a queue */
    private fun pumpResolve() {
        val m = nsd ?: return
        val si = synchronized(resolveQ) { if (resolving) return; resolveQ.removeFirstOrNull()?.also { resolving = true } } ?: return
        @Suppress("DEPRECATION")
        runCatching {
            m.resolveService(si, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, e: Int) { resolving = false; pumpResolve() }
                override fun onServiceResolved(s: NsdServiceInfo) {
                    resolving = false
                    val host = s.host?.hostAddress
                    if (host != null && host.contains('.')) {
                        val attr = { k: String -> runCatching { s.attributes[k]?.let { String(it) } }.getOrNull() }
                        val mm = s.serviceType?.contains("micmask") == true || attr("v") != null && attr("app") == "micmask" && attr("plat") != null
                        val phone = if (mm) attr("plat") != "windows" else (s.serviceName.startsWith("MicMask") || attr("app") == "micmask")
                        val d = LinkDevice(s.serviceName, host, s.port, phone, if (mm) PROTO_MM else PROTO_MICYOU, if (mm) attr("id")?.lowercase()?.filter { it in "0123456789abcdef" } ?: "" else "",
                            if (mm) attr("caps")?.trim()?.toIntOrNull() ?: -1 else -1)
                        if (host !in localIps()) {
                            upd { st -> st.copy(devices = (st.devices.filterNot { it.name == d.name } + d).sortedBy { it.name }) }
                            runCatching { onDiscovered(d) }
                        }
                    }
                    pumpResolve()
                }
            })
        }.onFailure { resolving = false }
    }

    fun stopDiscovery() {
        val m = nsd; val l = discL
        discL = null
        if (m != null && l != null) runCatching { m.stopServiceDiscovery(l) }
        synchronized(resolveQ) { resolveQ.clear() }
        val was = _state.value.discovering
        upd { it.copy(discovering = false, searchEmpty = was && it.devices.isEmpty()) }
        if (was && _state.value.devices.isEmpty()) L.i("Link audio: LAN search finished, no devices found (mDNS is unreachable across subnets / VPN setups; enter the peer IP manually)")
    }

    @Volatile private var discGen = 0
    /** Stop automatically after [ms] milliseconds of searching (shared by the page "Search" button and auto-connect) */
    fun discoverFor(ms: Long) {
        val g = ++discGen
        startDiscovery()
        main.postDelayed({ if (g == discGen) stopDiscovery() }, ms)
    }

    // ================================================================= Wi-Fi low-latency lock

    private var wifiLock: WifiManager.WifiLock? = null
    private fun holdWifi(on: Boolean) {
        val c = app ?: return
        if (on) {
            if (wifiLock?.isHeld == true) return
            runCatching {
                val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "MicMask:link").apply { setReferenceCounted(false); acquire() }
            }.onFailure { L.w("Link audio: Wi-Fi low-latency lock failed ${it.message}") }
        } else { runCatching { wifiLock?.release() }; wifiLock = null }
    }

    /**
     * phone15: while link send/receive is active, also hold a CPU wake lock (PARTIAL). A foreground service only guarantees process priority; after the screen turns off the CPU may still be deep-slept / suspended by vendor power saving,
     * and stalled network threads would time out the heartbeat and disconnect (the Wi-Fi low-latency lock only governs the NIC). Released when both sending and receiving stop.
     */
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private fun holdWake(on: Boolean) {
        val c = app ?: return
        if (on) {
            if (wakeLock?.isHeld == true) return
            runCatching {
                val pm = c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MicMask:link").apply { setReferenceCounted(false); acquire() }
                L.i("Link audio: holding CPU wake lock + Wi-Fi low-latency lock (send/receive in progress)")
            }.onFailure { L.w("Link audio: CPU wake lock failed ${it.message}") }
        } else if (wakeLock != null) { runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }; wakeLock = null; L.i("Link audio: CPU wake lock released") }
    }

    private fun serviceSync() {
        val c = app ?: return
        val on = _state.value.txOn || _state.value.rxOn
        holdWifi(on); holdWake(on)
        if (on) LinkService.start(c) else LinkService.stop(c)
        LinkOverlayService.sync(c)
    }

    // ================================================================= Sending

    @Volatile private var txThread: Thread? = null
    @Volatile private var txRun = false
    @Volatile private var client: LinkTx? = null
    /** Voice conversion is about to start: release the app's own recording first to avoid competing with the shell for the microphone (called by MainViewModel) */
    @Volatile private var micYield = false

    fun onLiveStarting() { micYield = true }

    fun hasMic(): Boolean = app?.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** One connection target: address, display name, pairing code, device ID (native protocol, 32 hex digits; used to recognise the device after an address change) */
    internal data class TxTarget(val host: String, val port: Int, val label: String, val code: String, val id: String = "")

    /** Result of one connection (including the whole send after connecting) */
    private class TxEnd(val msg: String, val connected: Boolean, val retry: Boolean, val log: String, val durMs: Long = 0)

    private val BACKOFF = intArrayOf(1, 2, 4, 8, 15, 30)

    /** The user manually starts sending (taps a device, a saved device, or enters an address manually) */
    fun startSend(host: String, port: Int, label: String, code: String = "", devId: String = "") {
        userStoppedTx = false
        launchTx(listOf(TxTarget(host.trim(), port, label, code.filter(Char::isDigit), devId)), auto = false)
    }

    private val txLock = Any()

    private fun launchTx(cands: List<TxTarget>, auto: Boolean) {
        val c = app ?: return
        val first = cands.firstOrNull() ?: return
        synchronized(txLock) {
            if (txRun) return
            if (first.host.isEmpty()) { upd { it.copy(txStatus = tr("Pick a device or enter the other side's IP first"), txError = true) }; return }
            val p = proto
            if (p == PROTO_MM && first.code.length != 6) { upd { it.copy(txStatus = tr("Enter the 6-digit pairing code shown on the receiver"), txError = true) }; return }
            txRun = true; micYield = false
            if (!auto) setTxWanted(true)
            upd { it.copy(biDir = false, txOn = true, txConnected = false, txPhase = 1, txError = false, txTarget = first.label.ifEmpty { "${first.host}:${first.port}" },
                txStatus = tr("Connecting to {0}…", first.label.ifEmpty { "${first.host}:${first.port}" }), txPackets = 0, txKbps = 0, txRtt = -1, txPeerLoss = -1f, txPeerLatency = -1, txTransport = "") }
            serviceSync()
            txThread = Thread({ txSupervisor(c, cands, p, auto) }, "link-tx").apply { start() }
        }
    }

    /** Device ID of the peer of the current "receive" session (present only after a native-protocol handshake; empty with no receive session) */
    @Volatile private var rxPeerId = ""

    fun stopSend() {
        userStoppedTx = true
        setTxWanted(false)
        txRun = false
        client?.close(tr("Stopped"))
        txThread?.interrupt()
    }

    private fun sleepWhileRun(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (txRun && System.currentTimeMillis() < end) Thread.sleep(100)
        return txRun
    }

    /** Refresh the address before reconnecting: freshly mDNS-discovered (by device ID) > updated in saved devices > the original address */
    private fun refreshTarget(t: TxTarget): TxTarget {
        if (t.id.isEmpty()) return t
        _state.value.devices.firstOrNull { it.id.isNotEmpty() && t.id.startsWith(it.id) }?.let { return t.copy(host = it.host, port = it.port) }
        _state.value.saved.firstOrNull { it.id == t.id && it.host.isNotEmpty() }?.let { return t.copy(host = it.host, port = it.port) }
        return t
    }

    /**
     * Send main thread: try candidates in turn first (manual = 1; automatic = at most 3 saved devices), then send once connected;
     * after a disconnect (auto-connect on, and not an error where retrying is useless such as a wrong pairing code / version), reconnect with 1, 2, 4, 8, 15, 30 second backoff, resetting the backoff only after a connection lasts over 30 seconds.
     */
    private fun txSupervisor(c: Context, cands: List<TxTarget>, p: Int, auto: Boolean) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
        var endMsg = tr("Stopped"); var err = false
        try {
            var r: TxEnd? = null
            var cur: TxTarget? = null
            for (t in cands) {
                if (!txRun) break
                if (auto) L.i("Link audio: auto-connect: trying '${t.label}' ${t.host}:${t.port}")
                upd { it.copy(txPhase = 1, txTarget = t.label.ifEmpty { "${t.host}:${t.port}" }, txStatus = if (auto) tr("Auto-connecting to {0}…", t.label.ifEmpty { t.host }) else tr("Connecting to {0}…", t.label.ifEmpty { "${t.host}:${t.port}" })) }
                r = txOnce(c, t, p, auto)
                cur = t
                if (r.connected) break
                if (auto) L.i("Link audio: auto-connect: '${t.label}' unavailable: ${r.log}")
            }
            var tries = 0
            while (txRun && r != null) {
                if (!r.connected && tries == 0) { endMsg = if (auto) tr("Auto-connect: none of the saved devices are reachable right now (tap a device to retry)") else r.msg; err = !auto; break }
                if (!autoOn() || !r.retry) { endMsg = r.msg; err = true; break }
                if (r.connected && r.durMs >= 30_000) tries = 0
                val t0 = cur ?: break
                val wait = BACKOFF[minOf(tries, BACKOFF.size - 1)]; tries++
                val rm = r.msg
                upd { it.copy(txConnected = false, txPhase = 3, txStatus = tr("{0}; reconnecting in {1} s (attempt {2})", rm, wait, tries)) }
                L.i("Link audio: auto-connect: reconnecting to '${t0.label}' ${t0.host}:${t0.port} in ${wait}s (attempt $tries), reason: ${r.log}")
                if (p == PROTO_MM && t0.id.isNotEmpty() && tries >= 2) discoverFor(15_000)
                if (!sleepWhileRun(wait * 1000L)) break
                val t = refreshTarget(t0)
                if (t.host != t0.host || t.port != t0.port) L.i("Link audio: auto-connect: address of '${t.label}' changed to ${t.host}:${t.port}")
                cur = t
                upd { it.copy(txPhase = 1, txStatus = tr("Reconnecting to {0}… (attempt {1})", t.label.ifEmpty { t.host }, tries)) }
                r = txOnce(c, t, p, true)
                if (r.connected) L.i("Link audio: auto-connect: ended again right after reconnecting: ${r.log}")
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            endMsg = tr("Send error: {0}", t.message ?: t.javaClass.simpleName); err = true
            L.e("Link audio: send", t)
        } finally {
            client?.close(endMsg); client = null
            txRun = false; micYield = false
            vcReqNow = false; vcReqBlocked = null
            L.i("Link audio: send ended ($endMsg)")
            upd { it.copy(vcRemote = false, biDir = false, txOn = false, txConnected = false, txPhase = 0, txError = err, txStatus = endMsg, vcPeer = "", vcPeerMissing = false) }
            serviceSync()
        }
    }

    /** Translate a connection exception into plain language; the second item = whether an automatic retry is worthwhile */
    private fun describeFail(t: Throwable, host: String, port: Int): Pair<String, Boolean> {
        if (t is MmLinkException) return when (t.code) {
            MmLink.E_BAD_CODE -> tr("Wrong pairing code: check the 6 digits on the receiver") to false
            MmLink.E_BUSY -> tr("Too many wrong codes; the receiver is locked for 1 minute. Try again later") to false
            MmLink.E_VERSION -> tr("Versions are incompatible: update both sides to the latest version") to false
            else -> tr("The other side isn't a MicMask receiver (for MicYou, switch the protocol under Advanced)") to false
        }
        val kind = if (t is MmConnectFail) t.kind else MmLinkClient.classify(t, if ((t.message ?: "").startsWith("handshake failed")) 1 else 0)
        if (t !is MmConnectFail && (t.message ?: "").startsWith("handshake failed")) return tr("The other side isn't a MicYou receiver") to false
        return when (kind) {
            MmNet.F_TIMEOUT -> tr("Timed out: no response. Make sure Receive is on over there; with EasyTier, Tailscale, etc. also check that its firewall allows port {0}", port) to true
            MmNet.F_REFUSED -> tr("Connection refused: the device is online but Receive is off (or the protocols differ)") to true
            MmNet.F_UNREACHABLE -> tr("Can't reach {0}: wrong address, different network, or the VPN isn't connected", host) to true
            MmNet.F_HS_TIMEOUT -> tr("Connected, but no reply: this port may not be MicMask, or the protocol is wrong") to true
            MmNet.F_CLOSED -> tr("The other side dropped the connection: it may not be MicMask, or a firewall blocked it") to true
            else -> tr("Connection failed: {0}", t.message ?: t.javaClass.simpleName) to true
        }
    }

    /** Remember the connected device (the native protocol carries device ID and pairing code) */
    private fun onTxConnected(t: TxTarget, ses: MmSession?, p: Int) {
        val sv = if (ses != null) upsertSaved(ses.peerId, ses.peerName, t.host, t.port, t.code, p, ROLE_TARGET, ses.peerPlatform != "windows")
                 else upsertSaved("", t.label.takeIf { it.isNotEmpty() && !it.contains(':') } ?: "", t.host, t.port, "", p, ROLE_TARGET, false)
        if (ses != null) saveCode(t.label.ifEmpty { t.host }, t.code)
        upd { it.copy(txTarget = sv.label) }
    }

    /** Connect once and send until the end */
    private fun txOnce(c: Context, t: TxTarget, p: Int, auto: Boolean): TxEnd {
        val host = t.host; val port = t.port; val code = t.code
        // 127.0.0.1 = USB (the PC app runs adb reverse): adb reverse forwards TCP only, so audio goes over TCP frames
        val tcpOnly = host == "127.0.0.1" || host == "localhost"
        val remote = MmNet.looksRemote(host)
        val cto = if (auto) (if (remote) 4000 else 1500) else (if (remote) 6000 else 3000)
        var rec: AudioRecord? = null
        var tapOn = false
        var endMsg = tr("Stopped")
        var connectedAt = 0L
        var retry = false
        var why = ""
        try {
            // alpha.25: automatic ask-to-voice-convert request - when this device's "receive" is on and the peer broadcast "voice-convert for peer" in mDNS, carry CAP_VC_REQ from the start of the connection; after the handshake, decide by the peer's CAPS (see the send loop)
            vcReqBlocked = null
            vcReqNow = p == PROTO_MM && rxInj && vcAutoOn() && targetCaps(t) and MmLink.CAP_VC_NODE != 0
            if (vcReqNow) L.i("Link audio: peer voice change: '${t.label}' advertised 'change voice for the peer' over mDNS and local receive is on → requesting peer voice change when connecting")
            val cl: LinkTx = try {
                if (p == PROTO_MM) {
                    val ses = MmLinkClient.connect(host, port, mmCfg(txIntent()), code, tcpOnly, object : MmSessionListener {
                        // One bidirectional session: while this device's "receive" is on, audio the peer sends on this connection is handled as receive
                        override fun onPcm(s: MmSession, pcm: ShortArray) {
                            // Ask-to-voice-convert: the return is this device's own converted speech -> log the marker as "received" and play it as sidetone (previously only injected, never heard in remote mode)
                            if (s.peerCaps?.vcNode == true && vcReqNow) {
                                val now = System.currentTimeMillis()
                                vcTiming.onRx(s.rxPos, now)
                                LinkMonitor.remote(pcm, LinkMonitor.SRC_VC, vcTiming.currentMs(now), s.jitterMs, !s.rxViaUdp)
                            }
                            onRxPcmFrom(pcm, s)
                        }
                        override fun onVcMark(s: MmSession, m: MmVcMark) { if (m.kind == 1) vcTiming.onReply(m, System.currentTimeMillis()) }
                        override fun onMonitor(s: MmSession, pcm: ShortArray, originTs: Int) = LinkMonitor.remote(pcm, LinkMonitor.SRC_MON, s.monLatencyMs, s.jitterMs, !s.udpTx)
                        override fun onVoiceReq(s: MmSession, req: MmVoiceReq) = onVoiceReqIn(s, req)
                        override fun onVoiceDenied(s: MmSession, req: MmVoiceReq, result: Int) = onVoiceDeniedIn(s, req, result)
                    }, { if (MmSession.isWarn(it)) L.w("Link audio: send $it") else L.i("Link audio: send $it") }, cto, if (remote) 8000 else 5000)
                    ses.localBufMs = { _state.value.rxBufMs }
                    onTxConnected(t, ses, p)
                    MmTx(ses)
                } else {
                    val mc = MicYouClient(host, port, tcpOnly) { L.i("Link audio: send $it") }
                    mc.open(cto); onTxConnected(t, null, p); MicYouTx(mc)
                }
            } catch (e: Throwable) {
                if (e is InterruptedException) throw e
                val (msg, rt) = describeFail(e, host, port)
                L.w("Link audio: send connection to $host:$port failed (${if (auto) "auto" else "manual"}, ${if (remote) "cross-subnet/tunnel address" else "LAN address"}, timeout ${cto}ms): ${e.message ?: e.javaClass.simpleName} → $msg")
                return TxEnd(msg, false, rt, e.message ?: e.javaClass.simpleName)
            }
            client = cl
            connectedAt = System.currentTimeMillis()
            upd { it.copy(txConnected = true, txPhase = 2, txError = false, txStatus = tr("Connected"), txCodec = if (p == PROTO_MM) "" else "PCM", txTransport = cl.transport) }
            // USB receive: once connected to 127.0.0.1 (via adb reverse to the PC), the receive card switches to "already connected to the PC over the send connection"
            if (rxViaTx) { L.i("Link audio: USB receive: send connection established to $host:$port; audio returned by the PC is received on this connection (bidirectional on one connection)"); usbRxStatus() }
            L.i("Link audio: send started → $host:$port protocol=${if (p == PROTO_MM) "MicMask native (encrypted)" else "MicYou-compatible"} ${if (tcpOnly) "TCP only (USB)" else "TCP+UDP"}")
            val buf = ShortArray(MicYou.FRAME)
            var src = ""          // "tap" / "mic"
            var lastStat = System.currentTimeMillis(); var lastPk = 0L; var lastBytes = 0L
            var firstLog = true
            var tapMiss = 0
            var lastWant = ""
            var shortReads = 0L
            var txDropped = 0L
            var lastUiTick = 0L
            var codecLogged = ""
            // Protocol revision 2 (B9b): stereo capture state (the channel count of app recording, no more tries on this connection when stereo cannot open, log deduplication)
            var recCh = 1
            var stFailed = false
            var stLogged = ""
            val buf2 = ShortArray(MicYou.FRAME * 2)
            while (txRun && !cl.closed) {
                // Audio source (clarified in 2.1.1-alpha.13):
                //  - Link receive is injecting (the shell's output is the peer's audio) -> take the real microphone the shell recorded (tapmic), never the pre-injection output, or the received audio would be sent back as a loopback;
                //  - Our own voice conversion is running -> take the pre-injection output (tap, what the peer hears is the converted audio);
                //  - Neither on -> the app records the raw microphone itself (mic).
                val rxLive = linkRxActive
                // Round 5: asking the peer to voice-convert for us -> what is sent must be raw audio (real microphone), and the returned converted result goes through receive injection.
                // alpha.25: no longer a user-selected mode but automatic: request only when this device's "receive" is on + the peer has "voice-convert for peer" on (CAPS after the handshake, mDNS before it);
                // when the peer withdraws "voice-convert for peer" (off / busy / inference failed) -> this connection stops requesting and switches to ordinary sending (the former round8 "switch back to sending converted audio after 3 s")
                val mses = (cl as? MmTx)?.s
                if (p == PROTO_MM && mses != null) {
                    val pc = mses.peerCaps
                    val v = mses.peerVc?.takeIf { System.currentTimeMillis() - mses.peerVcMs < 6000 }
                    // 3 s grace after the handshake: the node's CAPS may initially lack "voice-convert for peer" and add it later (onSession -> updateIntent), so do not judge within the grace period
                    val grace = System.currentTimeMillis() - connectedAt < 3000
                    if (vcReqNow && vcReqBlocked !== mses && pc != null && ((!pc.vcNode && !grace) || v?.state == MmVcStat.BUSY || v?.state == MmVcStat.FAILED)) {
                        vcReqBlocked = mses
                        val nm = mses.peerName.ifEmpty { t.label }
                        val note = if (v?.state == MmVcStat.FAILED) tr("\"{0}\" failed to start inference; switched to normal sending (no longer asking it to change your voice)", nm)
                            else tr("\"{0}\" hasn't turned on \"Change voice for others\" or is busy; switched to normal sending (no longer asking it to change your voice)", nm)
                        L.w("Link audio: peer voice change: peer no longer offers it (platform=${mses.peerPlatform} caps=${pc.flags} state=${v?.state}) → this connection no longer requests it: $note")
                        upd { it.copy(modeNote = note) }
                    }
                    val want = rxInj && vcAutoOn() && vcReqBlocked !== mses && when {
                        pc == null -> targetCaps(t) and MmLink.CAP_VC_NODE != 0
                        !pc.vcNode && grace && vcReqNow -> true
                        else -> pc.vcNode
                    }
                    if (want != vcReqNow) {
                        vcReqNow = want
                        if (want) upd { it.copy(modeNote = "") }
                        L.i(if (want) "Link audio: peer voice change: '${mses.peerName}' has 'change voice for the peer' on and local receive is on → requesting peer voice change (send raw voice, return is injected)" else "Link audio: peer voice change: stopped requesting (${if (!rxInj) "local receive is off" else if (!vcAutoOn()) "\"auto-ask peer to change voice\" is off" else "peer does not offer it"}); falling back to a normal send")
                        syncTxIntent()
                    }
                }
                val vcReq = p == PROTO_MM && vcReqNow
                if (vcReq != _state.value.vcRemote) upd { it.copy(vcRemote = vcReq, vcPeer = if (vcReq) it.vcPeer else "", vcPeerMissing = false) }
                if (vcReq) {
                    if (mses != null && mses.txHook == null) {
                        // Round 6: end-to-end markers (about one every 200 ms) + hand this device's speaker-verification threshold parameters to the node (the node filters bystanders with them before inference)
                        vcTiming.reset()
                        mses.txHook = { pos, t -> vcTiming.onSend(pos, t)?.let { mk -> mses.sendVcMark(mk) } }
                        val vp = runCatching { vcVoiceprint?.invoke() }.getOrNull()
                        mses.sendVcVp(vp ?: MmVcVp(false, 0f, FloatArray(0)))
                        L.i("Link audio: peer voice change: starting markers; voiceprint threshold params${if (vp?.on == true) " sent to the peer (threshold ${"%.2f".format(vp.thr)})" else ": local voiceprint threshold is off, not sending"}")
                    }
                    vcStatTick(mses, System.currentTimeMillis())
                } else {
                    if (mses?.txHook != null) mses.txHook = null
                }
                if (src != txSrcNow) { txSrcNow = src; LinkMonitor.shellActive(src == "tap"); syncTxIntent() }
                // Audio source: during receive injection / asking the peer to voice-convert -> the real microphone recorded by the injection service (tapmic, loopback prevention); while this device is voice-converting -> the converted output (tap); neither -> the app records the raw microphone.
                // alpha.25: removed phone15's "pause auto-connect sends during receive injection" (hold), bidirectional directly, as in alpha.17
                val want = when { vcReq && MicInjector.liveOn -> "tapmic"; rxLive && MicInjector.liveOn -> "tapmic"; MicInjector.liveOn && !rxLive -> "tap"; else -> "" }
                val bi = rxLive && src == "tapmic"
                if (bi != _state.value.biDir) upd { it.copy(biDir = bi) }
                if (want != lastWant) { lastWant = want; tapMiss = 0 }
                if (want.isNotEmpty() && src != want && tapMiss == 0) {
                    rec?.let { runCatching { it.stop() }; it.release(); micBtRestore() }; rec = null
                    val okSrc = MicInjector.linkTapMic(want == "tapmic")
                    tapOn = (okSrc || want == "tap") && MicInjector.linkTap(true)
                    if (tapOn) {
                        src = want; micYield = false
                        if (want == "tap") { upd { it.copy(txSource = tr("Voice changer output (what others hear)")) }; L.i("Link audio: source → voice-changer output (tapped before shell injection)") }
                        else if (vcReq) { upd { it.copy(txSource = tr("Raw voice (remote voice change)")) }; L.i("Link audio: source → real mic (peer changes the voice; taken via the injection service)") }
                        else { upd { it.copy(txSource = tr("Raw microphone (receiving is injecting; received audio is not sent back)")) }; L.i("Link audio: source → real mic (receive is injecting; taken via the injection service to avoid a loop)") }
                    } else if (++tapMiss == 1) L.w("Link audio: injection service does not support tapping (version mismatch?); using the raw microphone")
                }
                if (want != src && (src == "tap" || src == "tapmic")) { MicInjector.linkTap(false); MicInjector.linkTapMic(false); tapOn = false; src = "" }
                if (src == "tap" || src == "tapmic") {
                    val p = MicInjector.linkPull(SR / 2)
                    if (p == null) { src = ""; tapOn = false; continue }
                    // When the app is stalled by the system it catches up with a big chunk at once: beyond 120 ms send only the newest 40 ms, without turning backlog into latency
                    val keep = SR * 40 / 1000
                    if (p.size > SR * 120 / 1000) { txDropped += p.size - keep; cl.send(p, p.size - keep, keep) }
                    else if (p.isNotEmpty()) cl.send(p) else cl.send(p, 0, 0)
                    if (src == "tapmic" && p.isNotEmpty()) LinkMonitor.local(p, maxOf(0, p.size - keep), minOf(p.size, keep))
                    Thread.sleep(10)
                } else if (micYield) {
                    // Voice conversion is about to start: do not record yet, wait until liveOn before switching to the tap (at most 5 s)
                    rec?.let { runCatching { it.stop() }; it.release(); micBtRestore() }; rec = null
                    Thread.sleep(20)
                    if (!MicInjector.liveOn) { if (++shortReads > 250) { micYield = false; shortReads = 0 } }
                    cl.send(buf, 0, 0)
                } else {
                    // Protocol revision 2 (B9b): stereo capture (experimental): with "stereo sending" on, the peer declares stereo reception (CAP_STEREO_RX), and not asking the peer to voice-convert, app recording switches to stereo
                    val stOn = mses != null && stereoTxOn() && !vcReq
                    val stWant = stOn && mses!!.peerStereoRx
                    val stLine = if (!stOn) "" else if (stWant) "on" else if (mses!!.peerCaps == null) "" else "peer does not support"
                    if (stLine != stLogged) { stLogged = stLine
                        if (stLine == "on") L.i("Link audio: send: stereo capture on (raw voice; peer ${mses!!.peerName} supports stereo)")
                        else if (stLine.isNotEmpty()) L.i("Link audio: send: stereo sending is on, but peer ${mses!!.peerName} does not support stereo (old version / phone); sending mono") }
                    if (rec != null && stWant != (recCh == 2) && !(stWant && stFailed)) {
                        L.i("Link audio: send: stereo capture ${if (stWant) "mono → stereo" else "stereo → mono"}; reopening the microphone")
                        runCatching { rec!!.stop() }; rec!!.release(); micBtRestore(); rec = null
                    }
                    if (rec == null) {
                        if (!hasMic()) { return TxEnd(tr("Microphone permission needed: allow it for MicMask in system settings"), true, false, "no mic permission") }
                        rec = openMic(stWant && !stFailed)
                        if (rec == null) { return TxEnd(tr("Couldn't open the microphone: another app may be using it"), true, false, "openMic failed") }
                        recCh = if (rec.channelCount == 2) 2 else 1
                        if (stWant && recCh == 1) { stFailed = true; L.w("Link audio: send: stereo capture cannot open stereo (device unsupported / Bluetooth headset mic); sending mono") }
                        src = "mic"
                        upd { it.copy(txSource = if (vcReq) tr("Raw voice (remote voice change)") else if (recCh == 2) tr("Raw mic · stereo (voice changer off)") else tr("Raw microphone (voice changer off)")) }
                        L.i("Link audio: source → raw microphone (app recording, voice changer off${if (recCh == 2) ", stereo" else ""})")
                    }
                    if (recCh == 2 && mses != null) {
                        val k = rec.read(buf2, 0, buf2.size) and 1.inv()
                        if (k > 0) { mses.sendPcmCh(buf2, 0, k, 2); val mono = MmDsp.downmix(buf2, 0, k / 2, 2); LinkMonitor.local(mono, 0, mono.size) } else Thread.sleep(5)
                    } else {
                        val k = rec.read(buf, 0, buf.size)
                        if (k > 0) { cl.send(buf, 0, k); LinkMonitor.local(buf, 0, k) } else Thread.sleep(5)
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastStat >= (if (firstLog) 5000 else 10000)) {
                    val dt = (now - lastStat).coerceAtLeast(1)
                    val kbps = ((cl.sentBytes - lastBytes) * 8 / dt).toInt()
                    upd { it.copy(txPackets = cl.sentPackets, txKbps = kbps, txRtt = cl.rttMs, txPeerLoss = cl.peerLoss ?: -1f, txPeerLatency = cl.peerLatency ?: -1, txCodec = cl.codec, txTransport = cl.transport) }
                    mses?.let { m -> if (m.plainAllowed || m.plain) L.i("Link audio: send encryption state: ${cryptoText(m)}") }
                    L.i("Link audio: send → $host:$port (${cl.transport}, ${if (p == PROTO_MM) "native protocol ${cl.codec}${if (mses?.txChannels == 2) " stereo" else ""}" else "MicYou PCM"}), source=${when (src) { "tap" -> "voice-changer output"; "tapmic" -> "real mic (via injection service, receive injecting)"; else -> "raw microphone" }} packets ${cl.sentPackets} (+${cl.sentPackets - lastPk})" +
                        " bitrate $kbps kbps RTT ${cl.rttMs}ms local dropped backlog ${txDropped * 1000 / SR}ms" + (if (cl.peerLoss != null) " | peer stats loss ${"%.1f".format(cl.peerLoss!! * 100)}% jitter ${"%.1f".format(cl.peerJitter ?: 0f)}ms latency estimate ${cl.peerLatency}ms" else " | peer sent no stats"))
                    lastStat = now; lastPk = cl.sentPackets; lastBytes = cl.sentBytes; firstLog = false
                } else if (now - lastStat >= 1000 && cl.sentPackets - lastPk > 0) {
                    upd { it.copy(txPackets = cl.sentPackets, txRtt = cl.rttMs, txPeerLoss = cl.peerLoss ?: -1f, txPeerLatency = cl.peerLatency ?: -1, txCodec = cl.codec, txTransport = cl.transport,
                        txKbps = if (it.txKbps == 0) ((cl.sentBytes - lastBytes) * 8 / (now - lastStat)).toInt() else it.txKbps) }
                }
                if (now - lastUiTick >= 1000) {
                    lastUiTick = now; txUiTick(mses, now)
                    // 12-08: log one line when the encoding is settled / changes (this device's "codec preference" governs only this device's receiving; sending follows the receiver's preference)
                    val why = cl.codecWhy
                    if (why.isNotEmpty() && why != codecLogged) { codecLogged = why; L.i("Link audio: send codec → $host:$port $why (local codec preference ${if (codecPref() == 1) "PCM" else "Opus"} only decides what others send to this device)") }
                }
            }
            if (cl.closed && txRun) {
                why = cl.closeReason
                if (why.contains("Receiver full")) L.w("Link audio: send: peer receiver is full ($why); not auto-reconnecting")
                endMsg = when {
                    why.startsWith("Heartbeat timeout") -> tr("Disconnected: no reply for 5 s (network dropped or the other app was frozen)")
                    // Protocol revision 2 (B9a): the PC enabled "receive on multiple devices at once" and is full, so new arrivals are rejected (those in use are not kicked)
                    why.startsWith("Peer disconnected:") && why.contains("Receiver full") -> tr("The PC is full and did not accept this phone")
                    why.startsWith("Peer disconnected:") -> tr("The other side stopped receiving")
                    why.startsWith("Taken over by a new connection") -> tr("Another device took over the receiver")
                    else -> tr("Disconnected")
                }
                // Do not automatically grab back when the peer stops actively / is taken over by another device
                retry = !why.startsWith("Peer disconnected:") && !why.startsWith("Taken over by a new connection")
            }
        } finally {
            val c0 = client
            if (c0 != null && !c0.closed) c0.close(endMsg)
            // One bidirectional connection: when this send connection drops, the receive display must also reset (leave it alone when the listener has its own session)
            val ms0 = (c0 as? MmTx)?.s
            if (ms0 != null && rxSrc === ms0) { rxSrc = null; if (server?.peer == null) onRxPeer(null, endMsg) }
            client = null
            if (rxViaTx && !rxRun) usbRxStatus()
            rec?.let { runCatching { it.stop() }; it.release(); micBtRestore() }
            if (tapOn) { MicInjector.linkTap(false); MicInjector.linkTapMic(false) }
            txSrcNow = ""; LinkMonitor.shellActive(false); LinkMonitor.stop()
            upd { it.copy(txCrypto = "", e2eMs = if (it.rxOn) it.e2eMs else -1, e2eSrc = if (it.rxOn) it.e2eSrc else "", vcSegLine = "", monSrc = "", monMs = -1, tunnelHint = "") }
        }
        return TxEnd(endMsg, true, retry, why.ifEmpty { endMsg }, System.currentTimeMillis() - connectedAt)
    }

    @SuppressLint("MissingPermission")
    private fun openMic(stereo: Boolean = false): AudioRecord? = runCatching {
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // round7 N9: pick the device per the "input microphone" setting (0 auto, 1 body mic, 2 headset mic, 3 Bluetooth headset), same rule as the injection process's pickMic
        val sel = prefs()?.getInt("ai_mic", 0)?.coerceIn(0, 3) ?: 0
        val am = app?.getSystemService(android.media.AudioManager::class.java)
        val mics = runCatching { am?.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)?.toList() }.getOrNull().orEmpty()
        val head = mics.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET }
        val builtin = mics.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
        val bt = if (sel == 3) mics.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == 26 } else null
        val dev = when (sel) { 1 -> builtin ?: head; 2 -> head ?: builtin; 3 -> bt ?: head ?: builtin; else -> null }
        if (sel == 3 && bt == null) L.w("Link audio: input mic: Bluetooth headset selected but no Bluetooth headset mic (SCO/LE) found → falling back to auto")
        // Bluetooth SCO must first switch the communication device to the Bluetooth headset (Android 12+), otherwise the system only gives the body mic
        if (bt != null && Build.VERSION.SDK_INT >= 31 && am != null) runCatching {
            val out = am.availableCommunicationDevices.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == 26 }
            if (out != null && am.setCommunicationDevice(out)) { micBtComm = true; L.i("Link audio: switched the communication device to Bluetooth headset ${out.productName}") }
        }
        val src = if (bt != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
        // Protocol revision 2 (B9b): stereo capture (a Bluetooth headset mic is mono, do not try); fall back to mono when stereo cannot open
        val r = (if (stereo && bt == null) runCatching {
            val min2 = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            AudioRecord(src, SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min2, SR / 25 * 4)).let { a ->
                if (a.state == AudioRecord.STATE_INITIALIZED && a.channelCount == 2) a else { a.release(); null } }
        }.getOrNull() else null) ?: AudioRecord(src, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SR / 25 * 2))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); micBtRestore(); null } else {
            if (dev != null) runCatching { r.setPreferredDevice(dev) }
            r.startRecording()
            L.i("Link audio: mic opened ${if (r.channelCount == 2) "stereo " else ""}input mic=${listOf("auto", "built-in mic", "headset mic", "Bluetooth headset")[sel]} requested=${dev?.let { "${it.type}/${it.productName}" } ?: "none"} actual=${runCatching { r.routedDevice?.let { "${it.type}/${it.productName}" } }.getOrNull() ?: "?"}")
            r
        }
    }.getOrNull()
    @Volatile private var micBtComm = false
    private fun micBtRestore() {
        if (!micBtComm) return
        micBtComm = false
        if (Build.VERSION.SDK_INT >= 31) runCatching { app?.getSystemService(android.media.AudioManager::class.java)?.clearCommunicationDevice() }
        L.i("Link audio: communication device restored")
    }

    // ================================================================= Receiving

    @Volatile private var server: LinkRx? = null
    @Volatile private var rxStatThread: Thread? = null
    @Volatile private var rxRun = false
    private var nsdRegL: NsdManager.RegistrationListener? = null
    @Volatile private var rxProto = PROTO_MM
    /** Speaker playback (normal mode, or while voice conversion holds the injection channel): adaptive jitter buffer (drift trimming + PLC) + AudioTrack thread */
    private val playBuf = MmPlayout(PRIME_MS)
    /** Receive-buffer target level: adapts to jitter, transport (higher over TCP), and gaps (2.1.1-alpha.13) */
    private val rxTarget = MmBufTarget(udpMin = 60, udpMax = 140, tcpMin = 100, tcpMax = 200)
    /** Drift trimming on the injection path (drop / fill before pushing to the shell: whole low-energy frames, smooth splices in voiced segments, round 5) */
    private val rxDrift = MmDriftCtl(PRIME_MS)
    private val rxPush = MmDriftPush(rxDrift)
    @Volatile private var rxTargetMs = PRIME_MS
    @Volatile private var shellPrimeMs = PRIME_MS
    /** True from takeover start to stop during link-receive injection (the sender switches to the real microphone on this basis, preventing loopback) */
    @Volatile private var linkRxActive = false
    /** Current receive source (listener session / the bidirectional send session of the same connection / MicYou): when both streams carry audio, only the one currently sounding is used */
    @Volatile private var rxSrc: Any? = null
    @Volatile private var rxSrcMs = 0L
    @Volatile private var rxFadeIn = false
    /** Play outloud instead while voice conversion holds the injection channel (hinted once) */
    @Volatile private var rxSpeakerFallback = false
    @Volatile private var playThread: Thread? = null
    @Volatile private var injectStarting = false
    @Volatile private var injected = false
    @Volatile private var lastPushMs = 0L
    /** Do not retry within 5 s after an injection start failure (otherwise retried once per packet) */
    @Volatile private var injectFailMs = 0L
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var shizukuMode = false

    @Volatile private var rxRetryGen = 0
    /** Number of automatic retries of the receive port (this round: cleared on a manual open / successful open / entering USB receive) */
    @Volatile private var rxRetryN = 0
    private val RX_RETRY_S = intArrayOf(5, 10, 30, 60)
    private const val RX_RETRY_MAX = 10
    /** 12-09: callback timeouts for mDNS broadcast / discovery, with backoff after timeouts / failures (seconds; give up and hint when attempts run out) */
    private const val NSD_TIMEOUT_MS = 5000L
    private val NSD_RETRY_S = intArrayOf(1, 3)

    /**
     * USB receive (2.1.4-alpha.3): the PC app's one-click USB connection ran adb reverse tcp:47310 on the phone, adbd on the phone holds 47310, so this device's "receive" can never bind (EADDRINUSE).
     * In that case do not listen; set [rxViaTx]: on this device's send connection to 127.0.0.1 (via USB to the PC), audio returned by the PC is handled as receive and injected (one bidirectional connection, the send connection declares CAP_RECV).
     * Detection: after an EADDRINUSE bind failure, connect to 127.0.0.1:47310 once in the background (300 ms, close immediately on connect); connectable = someone listens on this port on loopback = USB mapping (this device's own listener is not running then).
     * Never opens the mic to send on its own initiative; after the USB is unplugged / the mapping is revoked ([startUsbWatch] tries to bind the port every 3 s) it automatically switches back to ordinary listening.
     */
    @Volatile private var rxViaTx = false
    /** Whether the receive side is receiving: ordinary listening ([rxRun]) or USB receive ([rxViaTx]) */
    private val rxOpen: Boolean get() = rxRun || rxViaTx
    /** Generation number of the USB probe / port-watch thread: incremented when leaving USB receive, closing receive, or re-probing; old threads exit on it */
    @Volatile private var usbGen = 0

    /** [user] = the user opened it manually (remember "want to receive", auto-restored next app launch); false when called by auto-connect */
    fun startReceive(user: Boolean = true) {
        val c = app ?: return
        if (user) { setRxWanted(true); rxRetryGen++; rxRetryN = 0 }
        if (rxRun) { if (user) { reAdvertise(); syncTxIntent(); upd { it.copy(rxStatus = if (it.rxPeer != null) tr("Connected to {0}, waiting for audio…", it.rxPeer) else tr("Waiting for a sender…")) } }; return }
        val p = proto
        val port = if (p == PROTO_MM) MmLink.DEFAULT_PORT else MicYou.DEFAULT_PORT
        val srv: LinkRx = try {
            if (p == PROTO_MM) {
                val code = pairCode()
                val ms = MmLinkServer(port, mmCfg(MmLink.CAP_RECV), { pairCode() },
                    listenerFor = { object : MmSessionListener {
                        override fun onPcm(s: MmSession, pcm: ShortArray) = onRxPcmFrom(pcm, s)
                        override fun onCaps(s: MmSession, peer: MmCaps) = onRxCaps(s, peer)
                        override fun onClosed(s: MmSession, reason: String) { if (vcNode?.ses === s) stopVcNode(tr("The other device disconnected")); onRxPeer(null, reason) }
                        override fun onVcMark(s: MmSession, m: MmVcMark) { if (m.kind == 0) vcNode?.takeIf { it.ses === s }?.timing?.onReq(m, System.currentTimeMillis()) }
                        override fun onVcVp(s: MmSession, vp: MmVcVp) { peerVp = vp; vcNode?.takeIf { it.ses === s }?.let { applyNodeCfg(it) } }
                        override fun onVoiceReq(s: MmSession, req: MmVoiceReq) = onVoiceReqIn(s, req)
                        override fun onVoiceDenied(s: MmSession, req: MmVoiceReq, result: Int) = onVoiceDeniedIn(s, req, result)
                    } },
                    onSession = { ses -> ses.localBufMs = { _state.value.rxBufMs }; if (vcNodeOn()) ses.updateIntent(nodeIntent(ses)); onRxPeer("${rememberSender(ses)}（${ses.peerIp.hostAddress}）", "") },
                    log = { if (MmSession.isWarn(it)) L.w("Link audio: receive $it") else L.i("Link audio: receive $it") })
                ms.start(); upd { it.copy(code = code) }; MmRx(ms)
            } else {
                val mc = MicYouServer(port, onPcm = ::onRxPcm, onPeer = ::onRxPeer, log = { L.i("Link audio: receive $it") }, bufMs = { _state.value.rxBufMs })
                mc.start(); MicYouRx(mc)
            }
        } catch (t: Throwable) {
            L.w("Link audio: failed to open receive port $port: ${t.message}")
            if (addrInUse(t)) { onPortBusy(port, p); return }
            if (rxViaTx) { usbRxStatus(); startUsbWatch(port); return }   // In USB receive: stay, keep watching the port
            upd { it.copy(rxOn = false, rxStatus = tr("Couldn't open port {0}, can't receive: {1}", port, t.message ?: t.javaClass.simpleName)) }
            scheduleRxRetry(port)
            return
        }
        // The port freed up (USB unplugged / mapping revoked): switch from USB receive back to ordinary listening
        if (rxViaTx) leaveUsbRx("port $port is bindable again; back to normal listening")
        rxRetryN = 0
        if (!rxInj) L.i("Link audio: listen-only (for peer voice change); received ordinary audio is not injected")
        server = srv; rxRun = true; rxProto = p
        shizukuMode = MicInjector.shizukuGranted()
        val addrs = MmNet.localAddrs()
        upd { it.copy(rxOn = true, rxPeer = null, rxPackets = 0, rxLost = 0, rxBufMs = 0, rxLatency = -1, rxInjecting = false, rxPlayback = false, ips = addrs.filter { a -> !a.v6 }.map { a -> a.ip }, addrs = addrs,
            rxStatus = if (shizukuMode) tr("Waiting for a sender…") else tr("Waiting for a sender… (basic mode: speaker playback only, no injection)")) }
        registerNsd(c)
        serviceSync()
        L.i("Link audio: receive on (${if (shizukuMode) "injection mode" else "normal mode, speaker playback"}), protocol=${if (p == PROTO_MM) "MicMask native (encrypted, pairing code)" else "MicYou-compatible"}, this device ${addrs.joinToString { a -> "${a.ip} (${a.iface}${if (a.vpn.isNotEmpty()) " " + a.vpn else ""})" }} listening on 0.0.0.0 port " +
            if (p == PROTO_MM) "$port（TCP/UDP）" else "$port/${port + 1}")
        startRxMonitor()
        syncTxIntent()
    }

    /** Statistics thread: assign before starting (the thread uses rxStatThread === itself to judge whether to exit; the old one ends naturally) */
    private fun startRxMonitor() {
        val t = Thread({ rxMonitor() }, "link-rx-stat"); t.isDaemon = true
        rxStatThread = t; t.start()
    }

    private fun addrInUse(t: Throwable): Boolean {
        var e: Throwable? = t; var n = 0
        while (e != null && n++ < 5) {
            val m = e.message ?: ""
            if (m.contains("EADDRINUSE") || m.contains("Address already in use", ignoreCase = true)) return true
            e = e.cause
        }
        return t is java.net.BindException && (t.message ?: "").isEmpty()
    }

    /** Whether someone listens on this port on this device's loopback (connect and close at once, sending no data) */
    private fun loopbackListening(port: Int): Boolean = runCatching {
        java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), port), 300) }
        true
    }.getOrDefault(false)

    /** Whether the port can be bound now (close immediately after a trial bind, reuseAddress + 0.0.0.0 same as MmLinkServer) */
    private fun portBindable(port: Int): Boolean = runCatching {
        java.net.ServerSocket().use { s -> s.reuseAddress = true; s.bind(java.net.InetSocketAddress(port)) }
        true
    }.getOrDefault(false)

    /** EADDRINUSE on bind: with the native protocol + receive wanted, probe in the background whether it is a USB mapping; if so enter USB receive, otherwise treat it as ordinary occupancy (backoff retry) */
    private fun onPortBusy(port: Int, p: Int) {
        if (rxViaTx) { usbRxStatus(); startUsbWatch(port); return }   // Already in USB receive: stay, restart port watching
        if (p != PROTO_MM || !rxWanted()) { portBusyFail(port); return }
        val g = ++usbGen
        upd { it.copy(rxOn = false, rxStatus = tr("Port {0} is in use; checking whether it's the desktop app's USB mapping…", port)) }
        Thread({
            val usb = loopbackListening(port)
            L.i("Link audio: receive port $port is in use; probing 127.0.0.1:$port ${if (usb) "connectable → judged a USB mapping (adb reverse)" else "not connectable → not a USB mapping"}")
            main.post {
                // The user turned receive off / switched protocol / re-probed during probing: discard
                if (g == usbGen && !rxRun && !rxViaTx && rxWanted() && proto == PROTO_MM) { if (usb) enterUsbRx(port) else portBusyFail(port) }
            }
        }, "link-rx-usbprobe").apply { isDaemon = true; start() }
    }

    private fun portBusyFail(port: Int) {
        upd { it.copy(rxOn = false, rxUsb = false, rxStatus = tr("Port {0} is in use, can't receive: it may be the desktop app's USB mapping (adb reverse), or another program / another MicMask on this phone", port)) }
        scheduleRxRetry(port)
    }

    private fun enterUsbRx(port: Int) {
        rxViaTx = true; rxProto = PROTO_MM; rxRetryN = 0; rxRetryGen++
        rxSrc = null; rxIgnoreLogged = false
        shizukuMode = MicInjector.shizukuGranted()
        L.i("Link audio: USB receive on: port $port is held by a USB mapping, not listening; receiving audio returned by the PC on the local send connection to 127.0.0.1 (bidirectional on one connection, ${if (shizukuMode) "injection mode" else "normal mode, speaker playback"})")
        upd { it.copy(rxUsb = true, rxOn = false, rxPeer = null, rxPackets = 0, rxLost = 0, rxBufMs = 0, rxLatency = -1, rxInjecting = false, rxPlayback = false) }
        usbRxStatus()
        startRxMonitor()
        startUsbWatch(port)
        syncTxIntent()
    }

    /** Leave USB receive (clear only the USB path's state; the caller then switches back to ordinary listening or closes receive) */
    private fun leaveUsbRx(why: String) {
        if (!rxViaTx) return
        rxViaTx = false; usbGen++; rxStatThread = null
        L.i("Link audio: USB receive ended ($why)")
        stopInject(why); stopPlayback()
        rxSrc = null; rxSpeakerFallback = false
        upd { it.copy(rxUsb = false, rxPeer = null, rxInjecting = false, rxPlayback = false) }
    }

    /** During USB receive, try binding the port every 3 s: bindable = mapping revoked / USB unplugged, switch back to ordinary listening */
    private fun startUsbWatch(port: Int) {
        val g = ++usbGen
        Thread({
            while (true) {
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return@Thread }
                if (g != usbGen || !rxViaTx || rxRun) return@Thread
                if (portBindable(port)) {
                    main.post { if (g == usbGen && rxViaTx && !rxRun) { L.i("Link audio: USB receive: port $port is free again (USB mapping revoked or USB unplugged) → back to normal listening"); startReceive(user = false) } }
                    return@Thread
                }
            }
        }, "link-rx-usbwatch").apply { isDaemon = true; start() }
    }

    /** Whether this device's send connection is currently connected to 127.0.0.1 (USB) */
    private fun usbTxUp(): Boolean = (client as? MmTx)?.s?.let { !it.closed && it.peerIp.isLoopbackAddress } == true

    private fun usbHint(): String = if (usbTxUp()) tr("USB receive: connected to the PC through Send; audio from the PC is received on that connection")
        else tr("The USB mapping is using port {0}: connect to 127.0.0.1 in Send, and audio from the PC will come back on the same connection", MmLink.DEFAULT_PORT)

    private fun usbRxStatus() { if (rxViaTx) { val h = usbHint(); upd { it.copy(rxStatus = h) } } }

    /**
     * Port-open failure with "want to receive" + auto-connect on: schedule one retry per failure, backoff 5, 10, 30, 60 seconds (60 seconds thereafter),
     * stopping with a hint after [RX_RETRY_MAX] consecutive attempts (re-counted when the user closes and reopens "receive", or next app launch).
     */
    private fun scheduleRxRetry(port: Int) {
        if (!autoOn() || !listenWanted()) return
        if (rxRetryN >= RX_RETRY_MAX) {
            L.w("Link audio: auto-connect: receive port $port failed to open $RX_RETRY_MAX times in a row; stopping auto-retry")
            upd { it.copy(rxStatus = tr("Port {0} is still in use; stopped retrying automatically (after {1} tries). Unplug the USB cable or close the program using it, then turn Receive off and on to retry", port, RX_RETRY_MAX)) }
            return
        }
        val n = ++rxRetryN
        val w = RX_RETRY_S[minOf(n - 1, RX_RETRY_S.size - 1)]
        val g = ++rxRetryGen
        L.i("Link audio: auto-connect: failed to open the receive port; retrying in ${w}s (attempt $n/$RX_RETRY_MAX)")
        Thread({
            try { Thread.sleep(w * 1000L) } catch (_: InterruptedException) { return@Thread }
            main.post { if (g == rxRetryGen && !rxOpen && autoOn() && listenWanted()) startReceive(user = false) }
        }, "link-rx-retry").apply { isDaemon = true; start() }
    }

    /** Remember a sender connected to this device (by device ID), returning the display name (the alias when renamed); log a known device reconnecting */
    private fun rememberSender(ses: MmSession): String {
        val old = _state.value.saved.firstOrNull { it.id == ses.peerId }
        val ip = ses.peerIp.hostAddress ?: ""
        val d = upsertSaved(ses.peerId, ses.peerName, ip, MmLink.DEFAULT_PORT, "", PROTO_MM, ROLE_SENDER, ses.peerPlatform != "windows")
        rxPeerId = ses.peerId
        if (old != null) L.i("Link audio: auto-connect: known device '${d.label}' (ID ${ses.peerId.take(8)}) connected to this device from $ip${if (old.host != ip && old.host.isNotEmpty()) " (last time ${old.host})" else ""}")
        return d.label
    }

    /** [user] = the user closed it manually (receive is no longer auto-restored) */
    fun stopReceive(user: Boolean = true) {
        if (user) { setRxWanted(false); rxRetryGen++ }
        usbGen++
        if (!rxOpen) return
        val usb = rxViaTx
        rxRun = false; rxViaTx = false; rxPeerId = ""; rxIgnoreLogged = false
        stopVcNode(tr("Receive turned off"))
        unregisterNsd()
        server?.stop(); server = null
        stopInject(tr("Receive turned off"))
        stopPlayback()
        upd { it.copy(rxOn = false, rxUsb = false, rxPeer = null, rxInjecting = false, rxPlayback = false, rxStatus = tr("Off"), rxNetHint = "") }
        L.i(if (usb) "Link audio: receive off (USB receive)" else "Link audio: receive off")
        rxSrc = null; rxSpeakerFallback = false
        syncTxIntent()
        serviceSync()
    }

    /** 12-09: generation of mDNS broadcast registration (incremented on every register / unregister, timeout checks judge sameness by it) and this round's retry count */
    @Volatile private var nsdRegGen = 0
    @Volatile private var nsdRegTry = 0

    private fun registerNsd(c: Context, attempt: Int = 0) {
        val m = c.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val mm = rxProto == PROTO_MM
        val si = NsdServiceInfo().apply {
            serviceName = deviceName(); serviceType = if (mm) MmLink.MDNS_TYPE else MicYou.MDNS_TYPE; port = if (mm) MmLink.DEFAULT_PORT else MicYou.DEFAULT_PORT
            runCatching { setAttribute("app", "micmask") }
            if (mm) runCatching {
                setAttribute("v", MmLink.VERSION.toString()); setAttribute("plat", "android")
                setAttribute("id", deviceId().copyOf(4).joinToString("") { "%02x".format(it) })
                // round7: broadcast capability bits (receive + whether "voice-convert for peer" is on); the sender filters the device list by mode; old senders ignore this key
                // alpha.25: with "receive" off and only "voice-convert for peer" on, do not broadcast CAP_RECV (the sender then knows this device only helps convert, without injecting)
                setAttribute("caps", ((if (rxInj) MmLink.CAP_RECV else 0) or (if (vcNodeOn()) MmLink.CAP_VC_NODE else 0)).toString())
            }
        }
        if (attempt == 0) nsdRegTry = 0
        val g = ++nsdRegGen
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(s: NsdServiceInfo) {
                answered.set(true); myServiceName = s.serviceName
                L.i("Link audio: mDNS advertised '${s.serviceName}'${if (attempt > 0) " (registration attempt ${attempt + 1})" else ""}")
                if (g == nsdRegGen) main.post { if (g == nsdRegGen) setNetHint(false) }
            }
            override fun onRegistrationFailed(s: NsdServiceInfo, e: Int) {
                answered.set(true)
                L.w("Link audio: mDNS advertisement failed err=$e (registration attempt ${attempt + 1}; the peer can scan the QR code or enter the IP manually)")
                main.post { if (g == nsdRegGen) { if (nsdRegL === this) nsdRegL = null; nsdRetry(c, attempt, "registration failed err=$e") } }
            }
            override fun onServiceUnregistered(s: NsdServiceInfo) {}
            override fun onUnregistrationFailed(s: NsdServiceInfo, e: Int) {}
        }
        nsdRegL = l
        if (attempt == 0) setNetHint(false)
        runCatching { m.registerService(si, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure {
            L.w("Link audio: registerService failed ${it.message}"); nsdRegL = null
            nsdRetry(c, attempt, "registerService threw ${it.javaClass.simpleName}")
            return
        }
        // 12-09 on a real device: when the system NSD is stuck it calls back neither success nor failure (6 receive opens since 22:18 had no callback) -> after 5 s without a callback, unregister the old one and re-register with a fresh listener
        main.postDelayed({
            if (g != nsdRegGen || nsdRegL !== l || answered.get() || !rxRun) return@postDelayed
            L.w("Link audio: mDNS got no callback for ${NSD_TIMEOUT_MS / 1000} s (registration attempt ${attempt + 1}; system NSD may be stuck); unregistering and re-registering")
            nsdRegL = null
            runCatching { m.unregisterService(l) }
            nsdRetry(c, attempt, "no callback for ${NSD_TIMEOUT_MS / 1000} s")
        }, NSD_TIMEOUT_MS)
    }

    /** Main thread: after a broadcast registration failure / timeout, retry after [NSD_RETRY_S] seconds of backoff; when attempts run out, hint QR-scan / manual IP entry on the receive card */
    private fun nsdRetry(c: Context, attempt: Int, why: String) {
        if (!rxRun) return
        if (attempt >= NSD_RETRY_S.size) {
            L.w("Link audio: mDNS advertisement still not working after ${NSD_RETRY_S.size} retries ($why); the PC cannot find this device: scan the QR code or enter this device IP manually")
            setNetHint(true)
            return
        }
        nsdRegTry = attempt + 1
        val g = nsdRegGen
        val w = NSD_RETRY_S[attempt]
        L.i("Link audio: re-registering mDNS in ${w}s (attempt ${attempt + 2}, reason: $why)")
        main.postDelayed({ if (g == nsdRegGen && rxRun && nsdRegL == null) registerNsd(c, attempt + 1) }, w * 1000L)
    }

    /**
     * Network hint on the receive card: [nsdBad] = the broadcast did not take effect; also hinted while this device's hotspot is on (mDNS is often unstable when a PC joins the phone hotspot, 12-09 real device).
     * Cleared when neither applies. Meaningful only while receive is on ([stopReceive] clears it when receive closes).
     */
    private fun setNetHint(nsdBad: Boolean) {
        val c = app
        val hs = c != null && hotspotOn(c)
        val h = when {
            nsdBad -> tr("LAN broadcast (mDNS) isn't working; on the PC, scan the QR code or enter this phone's IP manually")
            hs -> tr("This phone's hotspot is on: when the PC is on this hotspot, LAN broadcast may not work; on the PC, scan the QR code or enter this phone's IP manually")
            else -> ""
        }
        if (hs && !hotspotLogged) { hotspotLogged = true; L.i("Link audio: this device has a hotspot on; the receive card tells the PC to scan the QR code / enter this device IP manually") }
        if (_state.value.rxNetHint != h) upd { it.copy(rxNetHint = h) }
    }
    @Volatile private var hotspotLogged = false

    /** Whether this device's hotspot is on: the system API (needs ACCESS_WIFI_STATE; some ROMs may not provide it), or an interface name (ap* / swlan* / softap* / wlan1), or a Wi-Fi interface address exists but the system has no Wi-Fi network (vivo hotspots are wlan2) */
    private fun hotspotOn(c: Context): Boolean {
        runCatching {
            val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val r = WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wm) as? Boolean
            if (r == true) return true
        }
        val addrs = MmNet.localAddrs(false)
        if (addrs.any { it.kind == "hotspot" }) return true
        val wlan = addrs.filter { it.kind == "wifi" && it.iface.startsWith("wlan") }
        if (wlan.isEmpty()) return false
        return runCatching {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            @Suppress("DEPRECATION")
            val wifiNets = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n)?.takeIf { it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) }?.let { cm.getLinkProperties(n)?.interfaceName } }
            wlan.any { it.iface !in wifiNets }
        }.getOrDefault(false)
    }

    private fun unregisterNsd() {
        nsdRegGen++
        val c = app ?: return; val l = nsdRegL ?: return
        nsdRegL = null; myServiceName = null
        runCatching { (c.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) }
    }

    private fun onRxPeer(peer: String?, why: String) {
        if (peer == null) rxPeerId = ""
        if (peer != null) {
            upd { it.copy(rxPeer = peer, rxStatus = tr("Connected to {0}, waiting for audio…", peer)) }
        } else {
            stopInject(tr("Sender disconnected; real microphone restored"))
            stopPlayback()
            val st = when { rxRun -> tr("Sender disconnected, waiting for it to reconnect…"); rxViaTx -> usbHint(); else -> tr("Off") }
            upd { it.copy(rxPeer = null, rxInjecting = false, rxPlayback = false, rxStatus = st) }
        }
    }

    /** MicYou-compatible receive (only one stream) */
    private fun onRxPcm(pcm: ShortArray) = onRxPcmFrom(pcm, "micyou")

    /** Statistics view of the current receive source: the send session when one connection is bidirectional, otherwise the listener */
    private fun rxView(): LinkRx? {
        val src = rxSrc
        val srv = server
        if (src is MmSession && !src.closed && (srv as? MmRx)?.c !== src && System.currentTimeMillis() - rxSrcMs < 3000) return MmRx(null, src)
        return srv
    }

    /**
     * Network-thread callback: 10 ms PCM per packet, [src] = the source session. When both streams carry audio (the peer both connected to this device's "receive" and returns on this device's send connection),
     * use only the stream currently sounding (switch to the other only after 300 ms without new packets), avoiding the same audio playing twice.
     */
    private fun onRxPcmFrom(pcm: ShortArray, src: Any) {
        // Inference node: the requester sends raw audio; run local inference and return it on the same session, never inject / play out
        vcNode?.let { n -> if (src === n.ses) { val t = System.currentTimeMillis(); n.eng.feed(pcm, n.ses.rxPos); n.timing.onIn(n.ses.rxPos, t); n.lastInMs = t; n.inFrames++; return } }
        // alpha.25: with only "voice-convert for peer" on (receive off), convert for others without injecting / playing out their audio
        if (!rxInj) { if (src is MmSession && !rxIgnoreLogged) { rxIgnoreLogged = true; L.i("Link audio: received audio from '${src.peerName}', but local receive is off (only peer voice change is on); not injecting") }; return }
        // Round 6: the sender requested a monitor stream (it has no converted result of its own to hear) -> return the received audio to it at a low bitrate as sidetone
        if (src is MmSession && src.peerWantsMonitor && pcm.size == MmLink.FRAME) src.sendMonitor(pcm, src.rxPos - MmLink.FRAME)
        // The peer requested "voice-convert for us" (what it sent is raw audio) but this device's node is not running (load failed / off): raw audio is neither injected nor played out
        if (src is MmSession && src.peerCaps?.vcReq == true) return
        if (!rxOpen) return
        rxLevelAcc(pcm)
        val now = System.currentTimeMillis()
        val cur = rxSrc
        if (cur != null && cur !== src && now - rxSrcMs < 300) return
        if (cur !== src) {
            rxSrc = src
            if (src is MmSession && src !== (server as? MmRx)?.c) {
                L.i("Link audio: receive ← bidirectional on the same connection (${src.peerName}, audio returned on this device send connection)")
                upd { it.copy(rxPeer = tr("{0} (same connection)", src.peerName), rxStatus = tr("Connected to {0}, waiting for audio…", src.peerName)) }
            }
        }
        if (now - lastPushMs > 60) rxFadeIn = true
        rxSrcMs = now
        lastPushMs = now
        // Voice conversion running (holding the injection channel): remote audio cannot be injected, play it outloud instead, lest "nothing is heard at all"
        val voiceChangerBusy = shizukuMode && MicInjector.liveOn && !injected && !injectStarting && !linkRxActive
        if (shizukuMode && !voiceChangerBusy) {
            if (rxSpeakerFallback) { rxSpeakerFallback = false; stopPlayback() }
            if (injected && MicInjector.liveOn) { pushInject(pcm); earback(pcm, src); return }
            if (!injected && !injectStarting && now - injectFailMs > 5000) {
                injectStarting = true
                main.post { injectStarting = false; startInject() }   // Binding the Shizuku service etc. must happen on the main thread
            }
        } else {
            if (voiceChangerBusy && !rxSpeakerFallback) {
                rxSpeakerFallback = true
                L.i("Link audio: voice changer is running; received audio cannot be injected, playing it on the speaker instead")
                upd { it.copy(rxStatus = tr("Voice changer is running: received audio plays on the speaker instead (switches back to injection after you stop the voice changer)")) }
            }
            if (playThread == null) startPlayback()
            playBuf.write(pcm)
        }
    }

    @Volatile private var rxIgnoreLogged = false

    // after-212a2: level of received audio (reported once per receive-statistics line: peak / voiced-segment mean dBFS), used to tell "arrived quiet from the peer" apart from "made smaller locally"
    private var rxLvPk = 0; private var rxLvSq = 0.0; private var rxLvN = 0L; private var rxLvVoicedSq = 0.0; private var rxLvVoicedN = 0L
    @Synchronized private fun rxLevelAcc(pcm: ShortArray) {
        var pk = 0; var sq = 0.0
        for (v in pcm) { val a = if (v < 0) -v.toInt() else v.toInt(); if (a > pk) pk = a; sq += v.toDouble() * v }
        if (pk > rxLvPk) rxLvPk = pk
        rxLvSq += sq; rxLvN += pcm.size
        if (pk > 1036) { rxLvVoicedSq += sq; rxLvVoicedN += pcm.size }   // A frame peak > -30 dBFS counts as voiced
    }
    @Synchronized private fun rxLevelTake(): String {
        fun db(x: Double) = if (x <= 1e-12) "-∞" else "%.0f".format(10 * Math.log10(x))
        val pk = if (rxLvPk > 0) db((rxLvPk / 32768.0).let { it * it }) else "-∞"
        val all = if (rxLvN > 0) db(rxLvSq / rxLvN / 32768.0 / 32768.0) else "-∞"
        val vo = if (rxLvVoicedN > 0) db(rxLvVoicedSq / rxLvVoicedN / 32768.0 / 32768.0) else "none"
        rxLvPk = 0; rxLvSq = 0.0; rxLvN = 0; rxLvVoicedSq = 0.0; rxLvVoicedN = 0
        return "Level peak ${pk}dBFS mean ${all}dBFS voiced ${vo}dBFS "
    }

    /**
     * alpha.25 sidetone rule: sidetone = the stream finally sent into the target app. During receive injection, play the received-and-injected stream (e.g. audio transformed by third-party voice-conversion software on a PC and sent back),
     * not this device's converted / raw audio. The ask-to-voice-convert return stream was already fed as SRC_VC (with marker latency) in the send connection's onPcm; do not repeat it here.
     */
    private fun earback(pcm: ShortArray, src: Any) {
        if (LinkMonitor.mode == LinkMonitor.MODE_OFF) return
        val ms = src as? MmSession
        if (ms != null && vcReqNow && ms.peerCaps?.vcNode == true && (client as? MmTx)?.s === ms) return
        LinkMonitor.remote(pcm, LinkMonitor.SRC_RX, ms?.rttMs?.takeIf { it >= 0 }?.let { it / 2 + 10 } ?: -1, ms?.jitterMs ?: 0f, ms?.let { !it.rxViaUdp } ?: false)
    }

    /**
     * Injection path: drift trimming + fade-in on gap recovery, then push to the shell. Round 5: while continuously voiced (music, continuous speech) no longer wait 1.5 s before a hard 10 ms drop,
     * but shorten the wait by the deviation and smoothly drop / fill 5-15 ms in the voiced segment with a WSOLA-style splice (MmDriftPush), so the shell buffer no longer keeps accumulating under continuous music.
     */
    private fun pushInject(pcm: ShortArray) {
        if (pcm.size != MmLink.FRAME) { MicInjector.livePush(pcm); return }
        rxPush.process(pcm) { o ->
            val f = if (rxFadeIn) o.copyOf().also { MmDsp.fadeIn(it, 0, minOf(it.size, SR * 5 / 1000)); rxFadeIn = false } else o
            MicInjector.livePush(f)
        }
    }

    private fun startInject() {
        val c = app ?: return
        if (!rxOpen || (server?.peer == null && rxSrc !is MmSession)) return
        if (MicInjector.liveOn) {
            injectFailMs = System.currentTimeMillis()
            upd { it.copy(rxStatus = tr("Voice changer is running: stop it first so received audio can be injected")) }
            return
        }
        val (target, source) = targetProvider?.invoke() ?: (MicInjector.DEFAULT_TARGET to MediaRecorder.AudioSource.MIC)
        injectStarting = true
        MicInjector.modeLabel = tr("Link receive")
        val prime = rxTargetMs
        L.i("Link audio: starting injection of remote audio, target=${if (MicInjector.scopeAuto) "auto-detect" else target}, pre-buffer ${prime}ms (link-adaptive)")
        upd { it.copy(rxStatus = tr("Taking over the microphone…")) }
        linkRxActive = true; shellPrimeMs = prime; rxPush.reset(); rxDrift.targetMs = prime
        MicInjector.startLive(c, target, 0f, source, external = true, primeMs = prime, rvcInShell = false, linkRx = true) { msg ->
            if (MicInjector.liveOn && !injected) {
                injected = true; injectStarting = false
                // Remote audio is already processed by the peer: effect chain bypassed, sidetone off
                Thread { runCatching { MicInjector.setFx(FxChain.neutral()); MicInjector.setMonitor(false) } }.start()
                upd { it.copy(rxInjecting = true, rxStatus = tr("Injecting: the sender's voice replaces your microphone")) }
            }
            if (!MicInjector.liveOn) {
                val was = injected
                if (!was) injectFailMs = System.currentTimeMillis()
                injected = false; injectStarting = false; linkRxActive = false
                if (was || msg.isNotEmpty()) upd { it.copy(rxInjecting = false, rxStatus = if (rxOpen) msg else it.rxStatus) }
            }
        }
    }

    private fun stopInject(why: String) {
        if (!injected && !injectStarting) { linkRxActive = false; return }
        injected = false; injectStarting = false; linkRxActive = false
        if (MicInjector.liveOn) MicInjector.stopLive()
        MicInjector.modeLabel = null
        L.i("Link audio: stopped injection ($why)")
        upd { it.copy(rxInjecting = false) }
    }

    private fun startPlayback() {
        playBuf.clear()
        val t = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
            val min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val at = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, SR / 25 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
            }.getOrNull() ?: return@Thread
            at.play()
            upd { it.copy(rxPlayback = true, rxStatus = if (rxSpeakerFallback) tr("Voice changer is running: received audio plays on the speaker instead (switches back to injection after you stop the voice changer)") else tr("Playing on speaker (basic mode cannot inject)")) }
            val b = ShortArray(MicYou.FRAME)
            try {
                while (rxOpen && playThread === Thread.currentThread()) {
                    playBuf.read(b, b.size)
                    at.write(b, 0, b.size)
                }
            } finally { runCatching { at.stop() }; at.release() }
        }, "link-rx-play")
        playThread = t; t.start()
    }

    private fun stopPlayback() { playThread = null; playBuf.clear(); upd { it.copy(rxPlayback = false) } }

    /** Refresh UI statistics every second, write one log line every 5-10 s; stop injection and restore the real microphone after 3 s without audio */
    private fun rxMonitor() {
        var lastLog = System.currentTimeMillis(); var firstLog = true; var lastPk = 0L; var lastLost = 0L
        var tick = 0
        var lastTargetLog = 0
        val me = Thread.currentThread()
        while (rxOpen && rxStatThread === me) {
            // Every 250 ms: sample the injection buffer level into drift trimming and update the adaptive target; refresh the UI every second, log every 5-10 s
            try { Thread.sleep(250) } catch (_: InterruptedException) { break }
            tick++
            if (server == null && !rxViaTx) break
            val s = rxView()
            if (s == null) {
                // USB receive: no listener, and rxView is empty when the send connection has had no audio for 3 s - still do gap protection (stop injection / playback)
                if (!rxViaTx) break
                if (tick % 4 == 0) rxIdleCheck(System.currentTimeMillis())
                continue
            }
            val now = System.currentTimeMillis()
            val level = when {
                injected -> MicInjector.outState()?.second ?: -1
                playThread != null -> playBuf.sizeMs()
                else -> -1
            }
            if (injected && level >= 0) rxDrift.report(level, now)
            // Adaptive target: higher over TCP (UDP unavailable / tunnel)
            val tcp = (s as? MmRx)?.tcp ?: (s.transport == "TCP")
            val under = if (injected) MicInjector.underNow.coerceAtLeast(0) else playBuf.underruns
            val target = rxTarget.update(s.jitterMs, tcp, s.rttMs.coerceAtLeast(0), under, now)
            rxTargetMs = target
            playBuf.targetMs = target
            rxDrift.targetMs = target
            if (injected && kotlin.math.abs(target - shellPrimeMs) >= 10) {
                if (MicInjector.linkPrime(target)) shellPrimeMs = target
                else shellPrimeMs = target   // An old shell does not support it: no more repeated attempts (the target is still used for app-side trimming)
            }
            if (kotlin.math.abs(target - lastTargetLog) >= 20) {
                L.i("Link audio: receive buffer target → ${target}ms (${if (tcp) "TCP" else "UDP"}, jitter ${"%.1f".format(s.jitterMs)}ms, RTT ${s.rttMs}ms, underrun compensation ${rxTarget.boostMs}ms)")
                lastTargetLog = target
            }
            if (tick % 4 != 0) continue
            rxIdleCheck(now)
            // STATS.bufMs = the trough of the to-play queue over the last 1 s (injection: shell output buffer; playback: playout buffer)
            val bufMs = when {
                injected -> rxDrift.lowWaterMs.takeIf { it >= 0 } ?: level.coerceAtLeast(0)
                playThread != null -> playBuf.lowWaterMs()
                else -> 0
            }
            val rtt = s.rttMs
            val lat = if (s.packets > 0) bufMs + (if (rtt >= 0) rtt / 2 else 0) + 10 else -1
            if (rxProto == PROTO_MICYOU && s.opusPackets > 0 && s.opusPackets == s.packets && s.packets % 50 == 0L)
                upd { it.copy(rxStatus = tr("The sender uses Opus; this version only supports PCM (send from MicMask)")) }
            val rxSes = (s as? MmRx)?.c
            upd { it.copy(rxPackets = s.packets, rxLost = s.lost, rxBufMs = bufMs, rxLatency = lat, rxCrypto = rxSes?.let { m -> cryptoText(m) } ?: "",
                e2eMs = if (it.txOn) it.e2eMs else lat, e2eSrc = if (it.txOn) it.e2eSrc else tr("local estimate"), jitterMs = if (it.txOn) it.jitterMs else s.jitterMs) }
            if (s.peer != null && now - lastLog >= (if (firstLog) 5000 else 10000)) {
                val total = s.packets + s.lost
                L.i("Link audio: receive ← ${s.peer} (${s.transport.ifEmpty { "?" }}, ${if (rxProto == PROTO_MM) "native protocol" else "MicYou"}${s.extra}) packets ${s.packets} (+${s.packets - lastPk}) lost ${s.lost} (+${s.lost - lastLost}," +
                    "${if (total > 0) "%.1f".format(s.lost * 100.0 / total) else "0.0"}% ) reordered ${s.reordered} late ${s.late} jitter ${"%.1f".format(s.jitterMs)}ms " +
                    "buffer ${bufMs}ms (target $target) RTT ${rtt}ms latency estimate ${lat}ms " + rxLevelTake() +
                    (if (injected) "injected=yes underruns ${MicInjector.underNow} drift-drop ${rxPush.droppedSamples / 48}ms insert ${rxPush.insertedSamples / 48}ms (voiced-segment smoothing ${rxDrift.forced}x)" else if (playThread != null) "speaker${if (rxSpeakerFallback) " (voice changer holds injection)" else ""} underruns ${playBuf.underruns} trimmed ${playBuf.trimmedMs}ms inserted ${playBuf.insertedMs}ms (smoothing ${playBuf.smoothOps}x) PLC ${playBuf.plcFrames}" else "injected=no") +
                    (if (s.opusPackets > 0) " Opus packets (undecoded) ${s.opusPackets}" else "") + (if (s.rejected > 0) " rejected ${s.rejected}" else ""))
                lastLog = now; firstLog = false; lastPk = s.packets; lastLost = s.lost
            }
        }
    }

    /** No audio received for 3 s: stop injection (restore the real microphone) / stop playback */
    private fun rxIdleCheck(now: Long) {
        if ((injected || injectStarting) && now - lastPushMs > 3000) {
            stopInject(tr("No audio for 3 s; real microphone restored"))
            upd { it.copy(rxStatus = tr("Audio stopped; real microphone restored. It takes over again automatically when audio returns")) }
        }
        if (playThread != null && now - lastPushMs > 3000) stopPlayback()
    }

    // ================================================================= Inference node (round 5: a powerful device voice-converting for a weaker one)

    /**
     * Real-time voice-conversion engine inside the app process (provided by MainViewModel per the current voice and AI settings; LinkHub does not depend on model code).
     * Input is raw audio from the requester (48 kHz mono), output is called back block by block (block length = the current tier, about 250-500 ms).
     */
    interface VcEngine {
        /** Load the model and start; blocks until started (or throws). [out] is called back with converted results on the synthesis thread */
        fun start(onStage: (String) -> Unit, out: (ShortArray) -> Unit)
        /** [endPos] = this frame's end sample position in the requester's send stream (for marker alignment) */
        fun feed(pcm: ShortArray, endPos: Int)
        fun stop()
        /**
         * Pre-inference gate (round 6): [denoise] input denoise (local TorchGate); [gateOn] no inference for silence (local silence threshold, silent blocks return silence directly);
         * [vp] the requester's speaker-verification threshold (null / off = unused). Returns the effective description (log / UI)
         */
        fun configure(denoise: Boolean, gateOn: Boolean, vp: MmVcVp?): String
        /** Called back when each block's inference completes: requester positions [inStart, inEnd), start / end times (ms), whether a silent block, this block output's write start (engine output counter) */
        var onBlock: ((inStart: Long, inEnd: Long, t0: Long, t1: Long, gated: Boolean, outW: Long) -> Unit)?
        /** Inference latency from input to output of the most recent block (ms) */
        val lagMs: Int
        /** Duration of each block (ms) */
        val blockMs: Int
        val voice: String
    }
    @Volatile var vcEngineFactory: (() -> VcEngine?)? = null

    private class VcNode(val ses: MmSession, val eng: VcEngine) {
        @Volatile var run = true
        @Volatile var state = MmVcStat.LOADING
        /** Inference output arrives block by block (bursty); return it at a steady 10 ms cadence; level = block length + 80 ms (the same rule as local voice-conversion pre-buffering), clock drift handled by the shared drift trimming */
        val out = MmPlayout(targetMs = 380, hardMs = 900)
        @Volatile var inFrames = 0L
        @Volatile var outFrames = 0L
        val t0 = System.currentTimeMillis()
        /** Round 6: latency markers, samples written into the return buffer, time the most recent raw audio arrived (idle timeout) */
        val timing = MmVcNodeTiming()
        @Volatile var written = 0L
        @Volatile var lastInMs = System.currentTimeMillis()
        @Volatile var cfgLine = ""
    }
    /** Speaker-verification threshold parameters most recently sent by the requester (round 6) */
    @Volatile private var peerVp: MmVcVp? = null
    /** Weak device: this device's speaker-verification threshold parameters (provided by MainViewModel; null when off / not enrolled) */
    @Volatile var vcVoiceprint: (() -> MmVcVp?)? = null
    /** Weak device: end-to-end markers (round 6) */
    private val vcTiming = MmVcTiming()
    /** Powerful device: end the node, release the lock and model when the peer has sent no raw audio for this long */
    const val NODE_IDLE_MS = 60_000L
    @Volatile private var vcNode: VcNode? = null

    fun vcNodeOn() = prefs()?.getBoolean("link_vc_node", false) ?: false
    /** alpha.25: "auto-ask peer to voice-convert" (advanced, on by default): while this device's "receive" is on, connecting to a device with "voice-convert for peer" on automatically asks it to voice-convert for us */
    fun vcAutoOn() = prefs()?.getBoolean("link_vc_auto", true) ?: true
    fun setVcAuto(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_vc_auto", on)?.apply()
        upd { it.copy(vcAuto = on) }
        L.i("Link audio: auto-ask peer to change voice ${if (on) "on" else "off"}")
    }
    /** Whether the current send connection is requesting ask-to-voice-convert (maintained by the send thread; used by txIntent) */
    @Volatile private var vcReqNow = false
    /** The peer withdrew "voice-convert for peer" on this session (busy / failed / off): do not request again in this session, avoiding flip-flopping */
    @Volatile private var vcReqBlocked: MmSession? = null
    /** Capability bits the send target broadcasts in mDNS (matched by device-ID prefix; 0 when not discovered) */
    private fun targetCaps(t: TxTarget): Int = _state.value.devices.firstOrNull { it.proto == PROTO_MM && it.id.isNotEmpty() && t.id.isNotEmpty() && t.id.startsWith(it.id) }?.caps?.takeIf { it >= 0 }
        ?: _state.value.devices.firstOrNull { it.proto == PROTO_MM && it.host == t.host && it.port == t.port }?.caps?.takeIf { it >= 0 } ?: 0
    private fun nodeIntent(s: MmSession) = MmLink.CAP_RECV or MmLink.CAP_VC_NODE or (if (s.peerCaps?.vcReq == true) MmLink.CAP_SEND else 0)

    // ================================================================= Link switches (alpha.25: restore alpha.17's "send" and "receive" cards, dropping round7's four-way mode layer)

    /** Mode numbers of alpha.19-24, used only to migrate old settings and write back (so downgrading to an old version still has a sensible mode) */
    private const val MODE_SEND = 0
    private const val MODE_RECV = 1
    private const val MODE_VC_REQ = 2
    private const val MODE_VC_NODE = 3
    private const val LAYOUT = 25

    /**
     * Migrate an old setting once (prefs link_layout < 25):
     *  - alpha.19-24 (with link_mode): send-voice-conversion -> send; receive-injection -> receive; ask-peer-to-voice-convert -> send + receive (ask-to-voice-convert becomes automatic); voice-convert-for-peer -> only "voice-convert for peer" on, receive off;
     *  - alpha.18 and earlier (no link_mode): keep link_rx_want / link_vc_node, the old "ask-peer-to-voice-convert" switch -> receive also on.
     */
    private fun migrateLayout() {
        val sp = prefs() ?: return
        if (sp.getInt("link_layout", 0) >= LAYOUT) return
        var tx = true; var rx = sp.getBoolean("link_rx_want", false); var node = sp.getBoolean("link_vc_node", false)
        val from: String
        if (sp.contains("link_mode")) {
            val m = sp.getInt("link_mode", MODE_SEND).coerceIn(0, 3)
            from = listOf("send voice change", "receive injection", "ask peer to voice change", "voice change for peer")[m]
            when (m) {
                MODE_SEND -> { tx = true; rx = false; node = false }
                MODE_RECV -> { tx = false; rx = true; node = false }
                MODE_VC_REQ -> { tx = true; rx = true; node = false }
                else -> { tx = false; rx = false; node = true }
            }
        } else {
            from = "legacy switches (rx=$rx node=$node req=${sp.getBoolean("link_vc_req", false)})"
            if (sp.getBoolean("link_vc_req", false)) rx = true
        }
        sp.edit().putBoolean("link_tx_want", tx).putBoolean("link_rx_want", rx).putBoolean("link_vc_node", node).putInt("link_layout", LAYOUT).apply()
        L.i("Link audio: settings migrated $from → send${if (tx) " on" else " off"} · receive${if (rx) " on" else " off"} · peer voice change${if (node) " on" else " off"}")
        writeLegacy()
    }

    /** Write back the link_mode / link_vc_req / link_vc_node that alpha.19-24 recognise, so downgrading to an old version still has a sensible mode (the new version itself no longer reads link_mode) */
    private fun writeLegacy() {
        val sp = prefs() ?: return
        val rx = sp.getBoolean("link_rx_want", false); val node = sp.getBoolean("link_vc_node", false); val tx = sp.getBoolean("link_tx_want", true)
        val m = when { node && !rx -> MODE_VC_NODE; rx -> MODE_RECV; else -> MODE_SEND }
        if (sp.getInt("link_mode", -1) != m || sp.getBoolean("link_vc_req", true)) sp.edit().putInt("link_mode", m).putBoolean("link_vc_req", false).apply()
        if (tx && rx) { /* Old versions have no "send and receive at once": write back as receive injection (an old version opening this only receives) */ }
    }

    /** "Receive" switch (UI): on = open the listener and inject / play out received audio; off = stop injecting (the listener keeps running while "voice-convert for peer" is on) */
    fun setReceive(on: Boolean) {
        if (on) { startReceive(user = true); return }
        setRxWanted(false); rxRetryGen++; usbGen++
        if (!rxRun) { if (rxViaTx) stopReceive(user = false) else upd { it.copy(rxStatus = "") }; return }   // Clear the port-occupied hint together with turning the switch off
        if (vcNodeOn()) {
            stopInject(tr("Receive turned off")); stopPlayback()
            upd { it.copy(rxInjecting = false, rxPlayback = false, rxStatus = "") }
            L.i("Link audio: receive off ('change voice for the peer' is on; the listener keeps running but no longer injects received audio)")
            reAdvertise(); syncTxIntent()
        } else stopReceive(user = true)
    }

    /** Device list on the send page: devices that can receive or "voice-convert for peer" (mDNS capability bits; not broadcast old / PC versions are listed too) */
    fun deviceFits(d: LinkDevice): Boolean = d.caps < 0 || d.caps and (MmLink.CAP_RECV or MmLink.CAP_VC_NODE) != 0

    /** "Voice-convert for peer" switch changed while receive is on: rebroadcast mDNS so the sender sees the latest capability bits */
    private fun reAdvertise() {
        val c = app ?: return
        if (!rxRun || rxProto != PROTO_MM) return
        unregisterNsd(); registerNsd(c)
    }

    /** Powerful device: "voice-convert for peer" switch. While on, a device connected to this device's "receive" that requests ask-to-voice-convert is inferred with this device's current voice and returned */
    fun setVcNode(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_vc_node", on)?.apply()
        writeLegacy()
        upd { it.copy(vcNode = on, vcNodeLine = if (on) it.vcNodeLine else "", vcServing = if (on) it.vcServing else "") }
        L.i("Link audio: peer voice change ${if (on) "on" else "off"}${if (on && MicInjector.liveOn) " (this device is changing voice too: two inference streams will compete for compute)" else ""}")
        // alpha.25: "voice-convert for peer" moved to the advanced area, independent of "receive": turning it on only opens the listener (without injecting others' audio)
        if (on && !rxRun) { startReceive(user = false); return }
        val s = (server as? MmRx)?.c
        if (on) { if (s != null && !s.closed) { s.updateIntent(nodeIntent(s)); if (s.peerCaps?.vcReq == true) startVcNode(s) } }
        else {
            stopVcNode(tr("Voice change for others turned off")); if (s != null && !s.closed) s.updateIntent(MmLink.CAP_RECV)
            if (!rxWanted() && rxRun) { stopReceive(user = false); return }
        }
        reAdvertise()
    }

    private fun onRxCaps(s: MmSession, c: MmCaps) {
        if (!vcNodeOn()) { if (c.vcReq) L.i("Link audio: '${s.peerName}' requested peer voice change, but 'change voice for the peer' is off on this device"); return }
        s.updateIntent(nodeIntent(s))
        if (c.vcReq) startVcNode(s) else if (vcNode?.ses === s) stopVcNode(tr("The other device cancelled remote voice change"))
    }

    private fun startVcNode(s: MmSession) {
        if (vcNode?.ses === s) return
        stopVcNode(tr("Switched to another requester"))
        val (cpu, temp, th) = sysLoad()
        // alpha.25: no longer refusing while this device is also voice-converting (the user's decision "hint, do not forbid"): two inference streams at once compete for compute, hinted in the advanced UI area
        if (MicInjector.liveOn && !linkRxActive) L.w("Link audio: peer voice change: local realtime voice change is also running; two inference streams at once may stutter (warning only, not rejected)")
        val eng = runCatching { vcEngineFactory?.invoke() }.getOrNull()
        if (eng == null) {
            s.sendVc(MmVcStat(MmVcStat.FAILED, cpu, temp, 0, 0, "", th))
            upd { it.copy(vcServing = s.peerName, vcNodeLine = tr("No voice available on this phone yet: download or import one on the Voice page")) }
            s.updateIntent(MmLink.CAP_RECV)
            L.w("Link audio: peer voice change failed: no available voice")
            return
        }
        val n = VcNode(s, eng); vcNode = n
        n.timing.reset()
        holdNode(true, s.peerName)
        Thread({ vcNodeLoop(n) }, "link-vc-node").apply { start() }
    }

    private fun stopVcNode(why: String) {
        val n = vcNode ?: return
        vcNode = null; n.run = false
        holdNode(false, "")
        runCatching { n.ses.sendVc(MmVcStat(MmVcStat.OFF, 0, -1000, 0, 0, n.eng.voice)) }
        upd { it.copy(vcServing = "", vcNodeLine = why) }
        L.i("Link audio: peer voice change ended ($why); received ${n.inFrames * 10 / 1000}s of raw voice, returned ${n.outFrames * 10 / 1000}s")
    }

    private fun vcNodeLoop(n: VcNode) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val peer = n.ses.peerName
        L.i("Link audio: peer voice change started: '$peer', voice ${n.eng.voice}")
        upd { it.copy(vcServing = peer, vcNodeLine = tr("Loading models…")) }
        Thread({
            var lastLog = 0L
            while (n.run && !n.ses.closed) {
                val (cpu, temp, th) = sysLoad()
                val st = MmVcStat(n.state, cpu, temp, n.eng.lagMs, n.out.sizeMs(), n.eng.voice, th)
                n.ses.sendVc(st)
                if (n.state == MmVcStat.RUNNING) upd { it.copy(vcNodeLine = tr("Inference {0} ms · return buffer {1} ms · CPU {2}% · {3}", st.inferMs, st.bufMs, cpu, tempText(temp, th))) }
                val now = System.currentTimeMillis()
                if (n.state == MmVcStat.RUNNING && now - n.lastInMs > NODE_IDLE_MS) {
                    L.i("Link audio: peer voice change idle timeout ('$peer' sent no raw voice for ${NODE_IDLE_MS / 1000}s); ending and releasing the wake lock / model")
                    stopVcNode(tr("Idle timeout: no audio from the peer for {0} s", NODE_IDLE_MS / 1000)); break
                }
                if (now - lastLog >= 10_000) {
                    lastLog = now
                    L.i("Link audio: peer voice change → '$peer' state=${n.state} voice ${n.eng.voice} block ${n.eng.blockMs}ms inference latency ${st.inferMs}ms return buffer ${st.bufMs}ms (target ${n.out.targetMs}, underruns ${n.out.underruns} trimmed ${n.out.trimmedMs}ms inserted ${n.out.insertedMs}ms)" +
                        " received ${n.inFrames} frames sent ${n.outFrames} frames RTT ${n.ses.rttMs}ms CPU ${cpu}% ${tempText(temp, th)}")
                }
                try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
            }
        }, "link-vc-stat").apply { isDaemon = true; start() }
        try {
            n.eng.onBlock = { a, b, t0, t1, g, w -> n.timing.onBlock(a, b, t0, t1, g, w) }
            applyNodeCfg(n)
            n.eng.start({ stage -> upd { it.copy(vcNodeLine = stage) } }) { pcm -> n.out.write(pcm); n.written += pcm.size }
            n.out.targetMs = n.eng.blockMs + 80
            n.lastInMs = System.currentTimeMillis()
            n.state = MmVcStat.RUNNING
            L.i("Link audio: peer voice change: model ready (${(System.currentTimeMillis() - n.t0) / 1000.0}s), block ${n.eng.blockMs}ms, return buffer target ${n.out.targetMs}ms")
            val f = ShortArray(MmLink.FRAME)
            var next = System.nanoTime()
            while (n.run && !n.ses.closed) {
                n.out.read(f, f.size)
                n.ses.sendPcm(f); n.outFrames++
                for (mk in n.timing.onSent(n.written - n.out.size(), n.ses.txPos)) n.ses.sendVcMark(mk)
                next += 10_000_000L
                val w = next - System.nanoTime()
                if (w > 0) Thread.sleep(w / 1_000_000, (w % 1_000_000).toInt()) else if (w < -200_000_000L) next = System.nanoTime()
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            n.state = MmVcStat.FAILED
            val (cpu, temp, th) = sysLoad()
            runCatching { n.ses.sendVc(MmVcStat(MmVcStat.FAILED, cpu, temp, 0, 0, n.eng.voice, th)) }
            upd { it.copy(vcNodeLine = tr("Inference failed to start: {0}", t.message ?: t.javaClass.simpleName)) }
            runCatching { if (!n.ses.closed) n.ses.updateIntent(MmLink.CAP_RECV) }
            L.e("Link audio: peer voice change inference failed", t)
        } finally {
            runCatching { n.eng.stop() }
            if (vcNode === n) { vcNode = null; upd { it.copy(vcServing = "") } }
        }
    }

    /** Weak device: refresh the peer node status every second, write one latency-statistics log line every 10 s */
    private var vcLastUi = 0L
    private var vcLastLog = 0L
    private fun vcStatTick(s: MmSession?, now0: Long) {
        if (s == null || now0 - vcLastUi < 1000) return
        vcLastUi = now0
        val v = s.peerVc?.takeIf { now0 - s.peerVcMs < 6000 }
        val line = when {
            v == null -> if (s.peerCaps?.vcNode == true) tr("The other device has \"Change voice for others\" on, waiting for status…") else ""
            v.state == MmVcStat.LOADING -> tr("The other device is loading its voice…")
            v.state == MmVcStat.BUSY -> tr("The other device is running its own voice changer and can't help right now")
            v.state == MmVcStat.FAILED -> tr("The other device failed to start inference (no voice or model error)")
            v.state == MmVcStat.OFF -> tr("The other device stopped changing your voice")
            else -> tr("{0} · inference {1} ms · their CPU {2}% · {3}", v.voice.ifEmpty { "?" }, v.inferMs, v.cpuPct, tempText(v.tempDeci, v.thermal))
        }
        if (line != _state.value.vcPeer) upd { it.copy(vcPeer = line) }
        if (now0 - vcLastLog >= 10_000 && v != null) {
            vcLastLog = now0
            val rtt = s.rttMs.coerceAtLeast(0)
            val rxBuf = _state.value.rxBufMs
            // End-to-end estimate: local capture 10 + uplink RTT/2 + peer inference latency (including block length) + peer return buffer + downlink RTT/2 + local receive / injection buffer
            val e2e = 10 + rtt + v.inferMs + v.bufMs + rxBuf
            L.i("Link audio: peer voice change latency: estimated end-to-end ${e2e}ms = capture 10 + RTT $rtt + peer inference ${v.inferMs} + peer return buffer ${v.bufMs} + local receive buffer $rxBuf;" +
                "peer state=${v.state} voice ${v.voice} CPU ${v.cpuPct}% ${tempText(v.tempDeci, v.thermal)}; this device sent ${s.txPackets} frames received ${s.rxPackets} frames lost ${s.rxLost}")
            // Round 6: measured by markers (requester sent -> requester received the return; excluding local capture 10 ms and the receive / injection buffer)
            L.i("Link audio: peer voice change measured ${vcTiming.summary()}; to the target app ≈ measured + capture 10 + local receive buffer $rxBuf; sidetone ${LinkMonitor.label()} ${LinkMonitor.latencyMs}ms")
        }
    }

    // ================================================================= Round 6: encryption state, end-to-end, sidetone, node gates and keepalive

    /** No encryption inside tunnels (prefs link_plain, off by default) */
    fun plainOn() = prefs()?.getBoolean("link_plain", false) ?: false
    fun setPlain(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_plain", on)?.apply()
        upd { it.copy(plainOn = on) }
        L.i("Link audio: plaintext inside tunnels ${if (on) "on (only for connections via a VPN/tailnet tunnel; plaintext only when both sides enable it)" else "off"} (applies from the next connection)")
    }
    // ================================================================= Protocol revision 2: remote voice switching (E8), stereo sending (B9b)

    /** Stereo sending (experimental, off by default): effective only when sending the raw microphone (voice conversion off, not asking the peer to voice-convert) and the peer declares stereo reception */
    fun stereoTxOn() = prefs()?.getBoolean("link_stereo_tx", false) ?: false
    fun setStereoTx(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_stereo_tx", on)?.apply()
        upd { it.copy(stereoTx = on) }
        L.i("Link audio: stereo sending${if (on) " on (only when sending the raw mic and the peer supports stereo; otherwise mono)" else " off"}")
    }

    /**
     * Provider of this device's voices (set by MainViewModel; LinkHub does not depend on model code). All methods may be called from any thread and must return quickly.
     * When unset (the UI is not built yet) a remote request replies "unavailable".
     */
    interface VoiceCtl {
        /** This device's voice list (display order) */
        fun list(): List<MmVoiceItem>
        /** Current voice id and display name */
        fun current(): Pair<String, String>
        /** Switching / speed-testing / background trial thread running (in these three cases a local switch silently does nothing) */
        fun busy(): Boolean
        /** AI real-time voice conversion running (switching is a hot switch) */
        fun live(): Boolean
        /** Switch to [id]; on completion the result code (MmVoiceInfo.R_OK / R_FAILED / R_BUSY) is called back on an arbitrary thread */
        fun switch(id: String, done: (Int) -> Unit)
    }
    @Volatile var voiceCtl: VoiceCtl? = null

    /** Allow paired devices to switch this device's voice (prefs link_voice_remote, off by default): when off the shared layer replies "denied" directly and does not even provide the list */
    fun voiceRemoteOn() = prefs()?.getBoolean("link_voice_remote", false) ?: false
    fun setVoiceRemote(on: Boolean) {
        prefs()?.edit()?.putBoolean("link_voice_remote", on)?.apply()
        upd { it.copy(voiceRemote = on) }
        val ss = liveMmSessions()
        ss.forEach { it.resendCaps() }
        L.i("Link audio: allow paired devices to switch this device voice ${if (on) "on" else "off"} (notified ${ss.size} connection(s))")
        if (on) onLocalVoiceChanged()
    }

    @Volatile private var voiceLastSwitchMs = 0L
    @Volatile private var voiceRemotePending = false

    private fun voiceToast(msg: String) { val c = app ?: return; main.post { runCatching { android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show() } } }

    private fun voiceInfo(kind: Int, reqId: Int, result: Int, withList: Boolean): MmVoiceInfo {
        val vc = voiceCtl
        val (cur, curL) = runCatching { vc?.current() }.getOrNull() ?: ("" to "")
        val st = VoiceRemote.stateBits(runCatching { vc?.live() }.getOrDefault(false) == true, vcNode != null)
        return MmVoiceInfo(kind, reqId, result, st, cur, curL, if (withList) runCatching { vc?.list() }.getOrNull().orEmpty() else emptyList())
    }

    /** The shared layer has already judged "allowed + per-session rate limit"; here, on a background thread, handle by whole-device state (reading the list from files, switching must wait for the engine) */
    private fun onVoiceReqIn(s: MmSession, req: MmVoiceReq) { Thread({ runCatching { handleVoiceReq(s, req) }.onFailure { L.w("Link audio: remote voice: failed to handle the request: ${it.message}") } }, "link-voice").start() }

    private fun onVoiceDeniedIn(s: MmSession, req: MmVoiceReq, result: Int) {
        if (result == MmVoiceInfo.R_DENIED) L.i("Link audio: remote voice: rejected '${s.peerName}': not allowed on this device (allow paired devices to switch this device voice = off)")
        else L.i("Link audio: remote voice ← '${s.peerName}' switched to ${req.id}: result=${VoiceRemote.resultText(result)} (rate-limited by the shared layer)")
    }

    private fun handleVoiceReq(s: MmSession, req: MmVoiceReq) {
        val vc = voiceCtl
        val peer = s.peerName
        if (req.op != MmVoiceReq.OP_SWITCH) {
            val r = if (vc == null) MmVoiceInfo.R_UNAVAILABLE else MmVoiceInfo.R_OK
            val info = voiceInfo(MmVoiceInfo.KIND_REPLY, req.reqId, r, req.op == MmVoiceReq.OP_LIST && vc != null)
            s.sendVoiceInfo(info)
            L.i("Link audio: remote voice ← '$peer' requested${if (req.op == MmVoiceReq.OP_LIST) " the list (${info.items.size} item(s), current ${info.cur})" else " the current voice (${info.cur})"}${if (vc == null) ": UI not ready, replying temporarily unavailable" else ""}")
            return
        }
        val list = runCatching { vc?.list() }.getOrNull().orEmpty()
        val cur = runCatching { vc?.current()?.first }.getOrNull() ?: ""
        val busy = voiceRemotePending || runCatching { vc?.busy() }.getOrDefault(false) == true
        val now = System.currentTimeMillis()
        val g = VoiceRemote.gateSwitch(req.id, voiceRemoteOn(), vc != null, list.map { it.id }, cur, busy, voiceLastSwitchMs, now)
        if (g != MmVoiceInfo.R_STARTED) {
            s.sendVoiceInfo(voiceInfo(MmVoiceInfo.KIND_REPLY, req.reqId, g, false))
            L.i("Link audio: remote voice ← '$peer' switched to ${req.id}: result=${VoiceRemote.resultText(g)}")
            if (g == MmVoiceInfo.R_NO_SUCH || g == MmVoiceInfo.R_BUSY || g == MmVoiceInfo.R_UNAVAILABLE)
                voiceToast(tr("\"{0}\" failed to switch the voice: {1}", peer, when (g) { MmVoiceInfo.R_NO_SUCH -> tr("this voice isn't on this phone"); MmVoiceInfo.R_BUSY -> tr("busy switching or benchmarking"); else -> tr("open MicMask once first") }))
            return
        }
        voiceLastSwitchMs = now; voiceRemotePending = true
        val label = list.firstOrNull { it.id == req.id }?.label ?: req.id
        val hot = runCatching { vc!!.live() }.getOrDefault(false)
        s.sendVoiceInfo(voiceInfo(MmVoiceInfo.KIND_REPLY, req.reqId, MmVoiceInfo.R_STARTED, false))
        L.i("Link audio: remote voice ← '$peer' requested a switch to ${req.id} (current $cur, hot switch=${if (hot) "yes" else "no"})")
        val t0 = System.currentTimeMillis()
        vc!!.switch(req.id) { r ->
            voiceRemotePending = false
            val node = vcNode
            val nodeRestart = r == MmVoiceInfo.R_OK && node != null && !node.ses.closed
            L.i("Link audio: remote voice ← '$peer' switched to ${req.id}: result=${VoiceRemote.resultText(r)} (${System.currentTimeMillis() - t0} ms, hot switch=${if (hot) "yes" else "no"}, peer voice change restarted=${if (nodeRestart) "yes" else "no"})")
            if (r == MmVoiceInfo.R_OK) voiceToast(tr("\"{0}\" switched the voice to {1}", peer, label))
            else voiceToast(tr("\"{0}\" failed to switch the voice: {1}", peer, if (r == MmVoiceInfo.R_BUSY) tr("busy switching or benchmarking") else tr("kept the previous voice")))
            // The "voice-convert for peer" engine pins its voice at creation: when the voice changes, restart the node (reload the model, a few seconds of silence; the PC side confirms before switching)
            if (nodeRestart) { val ns = node!!.ses; stopVcNode(tr("Voice changed")); if (!ns.closed && vcNodeOn() && ns.peerCaps?.vcReq == true) startVcNode(ns) }
            // Send the switch result (kind=1 push, with result code) to every connection that understands voice messages, including the requesting one
            pushVoiceInfo(force = true, result = r)
        }
    }

    /** This device's voice changed (local manual switch / remote switch completed / list refreshed): actively push to connections that declared CAP_VOICE. Not pushed when this device does not allow it (voice names must not leak) */
    fun onLocalVoiceChanged() { if (voiceRemoteOn() && voiceCtl != null) Thread({ runCatching { pushVoiceInfo() } }, "link-voice-push").start() }

    private fun pushVoiceInfo(force: Boolean = false, result: Int = MmVoiceInfo.R_OK) {
        if (!voiceRemoteOn()) return
        val ss = liveMmSessions().filter { it.peerVoice }
        if (ss.isEmpty()) return
        val info = voiceInfo(MmVoiceInfo.KIND_PUSH, 0, result, false)
        val send = synchronized(pushLock) {
            // List refreshes are frequent (refreshVoices): if the current voice did not change and these connections were already pushed, do not push again
            val fresh = ss.filter { it !in pushedTo }
            val l = if (force || info.cur != lastPushedVoice) ss else fresh
            lastPushedVoice = info.cur; pushedTo.addAll(ss)
            l
        }
        send.forEach { it.sendVoiceInfo(info) }
    }
    private val pushLock = Any()
    private var lastPushedVoice = ""
    private val pushedTo = java.util.Collections.newSetFromMap(java.util.WeakHashMap<MmSession, Boolean>())

    /** Sidetone mode (prefs link_mon; when never set, follows the "real-time sidetone" switch: on -> auto, off -> off) */
    fun monMode(): Int = prefs()?.let { p -> if (p.contains("link_mon")) p.getInt("link_mon", 0).coerceIn(0, 2) else if (p.getBoolean("monitor", false)) LinkMonitor.MODE_AUTO else LinkMonitor.MODE_OFF } ?: 0
    /** Sidetone volume tier (prefs link_mon_gain: 0=as-is, 1=+6 dB, 2=+12 dB, 3=+18 dB) */
    fun monGain(): Int = prefs()?.getInt("link_mon_gain", 0)?.coerceIn(0, 3) ?: 0
    fun setMonGain(g: Int) {
        prefs()?.edit()?.putInt("link_mon_gain", g)?.apply()
        LinkMonitor.gainDb = g * 6
        upd { it.copy(monGain = g) }
        L.i("Link audio: sidetone volume → ${if (g == 0) "unchanged" else "+${g * 6} dB (soft limiting)"}")
    }
    fun setMonMode(m: Int) {
        prefs()?.edit()?.putInt("link_mon", m)?.apply()
        LinkMonitor.mode = m; if (m == LinkMonitor.MODE_OFF) LinkMonitor.stop()
        upd { it.copy(monMode = m) }
        L.i("Link audio: sidetone → ${when (m) { 1 -> "auto (remote return preferred, local raw voice otherwise)"; 2 -> "remote return only"; else -> "off" }}")
        syncTxIntent()
    }
    fun setOverlay(on: Boolean) { prefs()?.edit()?.putBoolean("link_overlay", on)?.apply(); upd { it.copy(overlay = on) } }
    fun setVcNodeCfg(dn: Int = _state.value.vcNodeDn, gate: Boolean = _state.value.vcNodeGate, vp: Boolean = _state.value.vcNodeVp) {
        prefs()?.edit()?.putInt("link_vc_dn", dn)?.putBoolean("link_vc_gate", gate)?.putBoolean("link_vc_vp", vp)?.apply()
        upd { it.copy(vcNodeDn = dn, vcNodeGate = gate, vcNodeVp = vp) }
        vcNode?.let { applyNodeCfg(it) }
    }
    /** This device's input-denoise setting (provided by MainViewModel, used by "follow local") */
    @Volatile var localDenoise: (() -> Boolean)? = null

    private fun applyNodeCfg(n: VcNode) {
        val st = _state.value
        val dn = when (st.vcNodeDn) { 1 -> true; 2 -> false; else -> localDenoise?.invoke() ?: false }
        val vp = peerVp?.takeIf { st.vcNodeVp && it.on && it.emb.isNotEmpty() }
        val line = runCatching { n.eng.configure(dn, st.vcNodeGate, vp) }.getOrElse { "Configure failed: ${it.message}" }
        n.cfgLine = line
        L.i("Link audio: peer voice change pre-inference processing: $line")
    }

    /** Encryption-state description */
    fun cryptoText(s: MmSession): String = if (s.plain) tr("Not encrypted (inside {0} tunnel)", s.tunnel) else tr("Encrypted")

    /** Send side every second: encryption state, end-to-end, sidetone */
    private fun txUiTick(m: MmSession?, now: Long) {
        if (m == null) return
        val vc = vcReqNow && m.peerCaps?.vcNode == true
        val (e2e, src) = when {
            vc -> vcTiming.currentMs(now).let { if (it >= 0) (it + 10 + _state.value.rxBufMs) to tr("measured (remote voice change)") else -1 to "" }
            m.monLatencyMs >= 0 && now - m.lastAudioMs < 3000 -> m.monLatencyMs / 2 + 10 to tr("monitor round trip / 2")
            else -> (m.peerStats?.latencyMs ?: -1).let { if (it >= 0) (it + 10) to tr("peer estimate") else -1 to "" }
        }
        val seg = if (vc) vcTiming.window().filter { now - it.atMs < 3000 }.let { w -> if (w.isEmpty()) "" else
            tr("Up {0} · block wait {1} · inference {2} · return buffer {3} · down {4} ms", mmPct(w.map { it.up }, .5), mmPct(w.map { it.wait }, .5), mmPct(w.map { it.infer }, .5), mmPct(w.map { it.outBuf }, .5), mmPct(w.map { it.down }, .5)) } else ""
        val hint = if (m.tunnel.isNotEmpty() && !m.plain && !plainOn()) tr("This connection goes through a {0} tunnel: turn on \"No encryption inside tunnels\" under Advanced to skip audio encryption", m.tunnel)
            else if (plainOn() && m.tunnel.isEmpty()) tr("This connection is not inside a VPN tunnel (LAN / direct internet), so it stays encrypted") else ""
        upd { it.copy(txCrypto = cryptoText(m), e2eMs = e2e, e2eSrc = src, vcSegLine = seg, monSrc = if (LinkMonitor.src != LinkMonitor.SRC_NONE) LinkMonitor.label() else "",
            monMs = LinkMonitor.latencyMs, jitterMs = m.jitterMs, tunnelHint = hint) }
    }

    @Volatile private var nodeWake: android.os.PowerManager.WakeLock? = null
    @Volatile private var nodeWifi: WifiManager.WifiLock? = null
    /**
     * Powerful-device keepalive (round 6): while acting as a node, additionally hold a CPU wake lock + Wi-Fi high-performance lock (inference and return must not be interrupted by sleep), and refresh the foreground-service notification
     * "voice-converting for X"; released immediately when the node ends (disconnect, idle timeout, switch off).
     */
    private fun holdNode(on: Boolean, peer: String) {
        val c = app ?: return
        if (on) {
            runCatching {
                if (nodeWake == null) nodeWake = (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MicMask:vcnode").apply { setReferenceCounted(false); acquire(4 * 3600_000L) }
                if (nodeWifi == null) nodeWifi = (c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                    .createWifiLock(if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MicMask:vcnode").apply { setReferenceCounted(false); acquire() }
                L.i("Link audio: peer voice change keepalive: holding wake lock + Wi-Fi lock (changing voice for '$peer')")
            }.onFailure { L.w("Link audio: peer voice change keepalive lock failed: ${it.message}") }
        } else {
            nodeWake?.let { w -> runCatching { if (w.isHeld) w.release() } }; nodeWake = null
            nodeWifi?.let { w -> runCatching { if (w.isHeld) w.release() } }; nodeWifi = null
            L.i("Link audio: peer voice change keepalive lock released")
        }
        LinkService.start(c)   // Refresh the notification (voice-converting for X / back to ordinary)
    }

    private fun tempText(tempDeci: Int, thermal: Int): String =
        (if (tempDeci > -1000) tr("battery {0}°C", "%.1f".format(tempDeci / 10f)) else tr("temperature unknown")) +
            (if (thermal >= 0) " · " + when (thermal) { 0 -> tr("thermal normal"); 1 -> tr("slightly warm"); 2 -> tr("thermal moderate"); 3 -> tr("thermal severe"); else -> tr("thermal critical") } else "")

    private var cpuT0 = 0L; private var wallT0 = 0L; private var cpuLast = 0
    /** This device's load: app-process CPU usage (one core = 100%), battery temperature x10, system thermal state (API 29+, otherwise -1) */
    @Synchronized fun sysLoad(): Triple<Int, Int, Int> {
        val c = app ?: return Triple(0, -1000, -1)
        val cpu = android.os.Process.getElapsedCpuTime(); val wall = android.os.SystemClock.elapsedRealtime()
        if (wallT0 > 0 && wall - wallT0 >= 500) { cpuLast = ((cpu - cpuT0) * 100 / (wall - wallT0)).toInt(); cpuT0 = cpu; wallT0 = wall }
        else if (wallT0 == 0L) { cpuT0 = cpu; wallT0 = wall }
        val temp = runCatching { c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) }.getOrNull()
            ?.takeIf { it != Int.MIN_VALUE } ?: -1000
        val th = if (Build.VERSION.SDK_INT >= 29) runCatching { (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).currentThermalStatus }.getOrDefault(-1) else -1
        return Triple(cpuLast, temp, th)
    }
    /** Powerful-device UI: one line of this device's load */
    fun loadText(): String { val (cpu, t, th) = sysLoad(); return tr("This phone CPU {0}% · {1}", cpu, tempText(t, th)) }

    /** Stop everything (app exit, "Stop" in the notification shade) */
    fun stopAll() { stopSend(); stopReceive(); stopDiscovery() }

    /** Find a 6-digit pairing code in clipboard text (allowing "123 456" / "123-456" spellings); empty when not found */
    fun findCode(text: CharSequence?): String {
        if (text.isNullOrEmpty() || text.length > 200) return ""
        return Regex("(?<!\\d)(\\d{3})[ -]?(\\d{3})(?!\\d)").find(text)?.let { it.groupValues[1] + it.groupValues[2] } ?: ""
    }
}
