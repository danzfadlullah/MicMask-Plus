package com.taocrypt.micmask.link

import java.io.DataInputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/*
 * MicMask Link v1 network layer (java.net only, no Android dependency; shared by the phone and PC sides).
 * One session = one TCP connection (handshake, control, audio when needed) + one UDP path (audio), bidirectional: either side can send and receive, declared via CAPS.
 * Listener = server (shows the pairing code), initiator = client (enters the pairing code). See docs/link-protocol.md for the specification.
 */

private fun nowMs() = System.currentTimeMillis()

/** This endpoint's identity and preferences */
class MmLinkConfig(
    val deviceId: ByteArray,
    val name: String,
    val platform: String,
    /** Combination of MmLink.CAP_SEND / CAP_RECV; CAP_OPUS and CAP_PCM are added automatically */
    val intent: Int,
    /**
     * This endpoint's **send** preference: used when [followPeerCodec] = false (fixed codec) or the peer is 2.1.1-alpha.12 or earlier (no CAP_PREF_RX).
     * Before revision 2 (A11) it doubled as the receive preference; the receive preference is now [rxPreferCodec], and when omitted it equals this field -> old callers behave unchanged.
     */
    val preferCodec: Int = MmLink.CODEC_OPUS,
    val opusBitrate: Int = MmOpusEncoder.DEFAULT_BITRATE,
    /** Send codec follows the receiver's preference (default, "receiver preference wins"); false = always use this endpoint's [preferCodec] */
    val followPeerCodec: Boolean = true,
    /** "No encryption inside tunnels" (round 6): declare CAP_PLAIN only when this connection really is inside a VPN / tailnet tunnel ([MmNet.tunnelOf]); plaintext is used only when both sides declare it */
    val plainInTunnel: Boolean = false,
    /** Extra capability bits (round 6: CAP_MON = supports returning a monitor stream; revision 2: CAP_VOICE, CAP_STEREO_RX) */
    val extraCaps: Int = 0,
    /** Revision 2 (A11): this endpoint's **receive** preference, filled into CAPS's preferCodec (a peer with CAP_PREF_RX sends accordingly); changeable mid-session via [MmSession.setRxPrefer] */
    val rxPreferCodec: Int = preferCodec,
    /** Revision 2: capability bits that change with settings (e.g. the phone's "allow paired devices to switch this device's voice" -> CAP_VOICE_CTL), fetched fresh on every CAPS send; the upper layer calls [MmSession.resendCaps] when they change */
    val dynCaps: () -> Int = { 0 },
    /** Revision 2 (E8): whether the peer may currently switch this device's voice; when false the shared layer replies "denied" directly and never calls [MmSessionListener.onVoiceReq] */
    val voiceCtlAllowed: () -> Boolean = { false },
    /** Revision 2 (B9b): Opus bitrate for stereo sending */
    val stereoBitrate: Int = MmLink.STEREO_BITRATE,
) {
    val caps get() = capsFor(intent)
    fun capsFor(intent: Int) = MmCaps(intent or MmLink.CAP_OPUS or MmLink.CAP_PCM or MmLink.CAP_PREF_RX or extraCaps or dynCaps(), rxPreferCodec, opusBitrate)
}

/**
 * Reserved interface for a Tailscale online plugin (2.1.1-alpha.13 defines only the interface, with the default empty implementation [None]; plug-in download, library loading and implementation come from the plugin subtask, integrated last).
 * Pure Kotlin, shared by both sides. Once enabled:
 *  - [tailnetAddrs]: this device's tailnet addresses (100.64.0.0/10, fd7a:115c:a1e0::/48), merged into "local addresses" and the QR code;
 *  - [expose]: expose this device's listening port (same number for TCP + UDP) into the tailnet (needed in userspace / tsnet mode; kernel TUN mode just listens on 0.0.0.0, returns true);
 *  - [route]: give a local proxy port when connecting to a tailnet address (userspace mode has no system route); returning null = connect directly (reachable via the system route, or not a tailnet address).
 * All methods must return quickly and never throw (implementations handle their own failures internally), and may be called from any thread.
 */
interface TsBridge {
    /** Local proxy routing: TCP connects to [tcpHost]:[tcpPort]; UDP is sent to [udpHost]:[udpPort] (null = the proxy does not forward UDP, audio goes over TCP) */
    data class Route(val tcpHost: String, val tcpPort: Int, val udpHost: String?, val udpPort: Int)
    val enabled: Boolean
    fun tailnetAddrs(): List<String>
    fun expose(port: Int): Boolean
    fun unexpose(port: Int)
    fun route(host: String, port: Int): Route?

    object None : TsBridge {
        override val enabled get() = false
        override fun tailnetAddrs() = emptyList<String>()
        override fun expose(port: Int) = false
        override fun unexpose(port: Int) {}
        override fun route(host: String, port: Int): Route? = null
    }
    companion object {
        /** Current implementation; replaced after the plugin loads successfully, reset to [None] when disabled */
        @Volatile var current: TsBridge = None
    }
}

/** Session callbacks */
interface MmSessionListener {
    /** In-order, decoded (including FEC/PLC-concealed) 48 kHz mono 10 ms PCM; called back on the network thread, do not block */
    fun onPcm(s: MmSession, pcm: ShortArray) {}
    fun onCaps(s: MmSession, peer: MmCaps) {}
    /** Status sent by the peer (inference node) (round 5 M_VC) */
    fun onVc(s: MmSession, st: MmVcStat) {}
    /** Inference-node latency markers (round 6 M_VC_MARK; the requester on receiving a reply / the node on receiving a request) */
    fun onVcMark(s: MmSession, m: MmVcMark) {}
    /** Speaker-verification threshold parameters sent by the requester (round 6 M_VC_VP, received by the node) */
    fun onVcVp(s: MmSession, vp: MmVcVp) {}
    /** Monitor stream returned by the peer (round 6, AF_MON frames, decoded 10 ms): sidetone only, never injected / played out. [originTs] = the sample position in this endpoint's stream when it was originally sent */
    fun onMonitor(s: MmSession, pcm: ShortArray, originTs: Int) {}
    fun onClosed(s: MmSession, reason: String) {}
    /**
     * Revision 2 (B9b): multichannel PCM ([ch] = 2 means L/R interleaved, 480 samples per channel). Appears only when this endpoint declared CAP_STEREO_RX and the peer actually sends stereo;
     * the default implementation downmixes to mono and calls [onPcm] -> callers that do not override it (phones etc.) need no changes
     */
    fun onPcmCh(s: MmSession, pcm: ShortArray, ch: Int) { onPcm(s, if (ch == 1) pcm else MmDsp.downmix(pcm, 0, pcm.size / ch, ch)) }
    /**
     * Revision 2 (E8, controlled side): the peer's voice request. The shared layer has already checked: the session has exchanged CAPS, this endpoint allows it ([MmLinkConfig.voiceCtlAllowed]), and switching is not too frequent.
     * The implementer replies with [MmSession.sendVoiceInfo] (matching reqId). Called back on the network thread; do not block
     */
    fun onVoiceReq(s: MmSession, req: MmVoiceReq) {}
    /** Revision 2 (E8, controlling side): the peer's voice reply / push */
    fun onVoiceInfo(s: MmSession, info: MmVoiceInfo) {}
    /** Revision 2 (E8, controlled side): the shared layer denied a request on this endpoint's behalf ([result] = R_DENIED not allowed / R_TOO_FAST too frequent), for logging / display only */
    fun onVoiceDenied(s: MmSession, req: MmVoiceReq, result: Int) {}
}

class MmSession internal constructor(
    private val sock: Socket,
    private val inp: DataInputStream,
    val isClient: Boolean,
    private val keys: MmKeys,
    val peerHello: MmHello,
    val connId: Int,
    val version: Int,
    private val cfg: MmLinkConfig,
    private val tcpOnly: Boolean,
    private val listener: MmSessionListener,
    private val log: (String) -> Unit,
) {
    val peerName get() = peerHello.name
    /** Peer device ID (16 bytes in HELLO, 32 hex digits): recognisable as the same device even when its address changed */
    val peerId: String get() = MmNet.hex(peerHello.deviceId)
    val peerPlatform get() = peerHello.platform
    val peerIp: InetAddress = sock.inetAddress
    @Volatile var peerCaps: MmCaps? = null; private set
    @Volatile var closed = false; private set
    @Volatile var closeReason = ""; private set
    @Volatile var rttMs = -1; private set
    @Volatile var peerStats: MmStats? = null; private set
    /** The most recent status from the peer (inference node); absent = the peer is not a node or is an old version */
    @Volatile var peerVc: MmVcStat? = null; private set
    @Volatile var peerVcMs = 0L; private set
    @Volatile var lastRxMs = nowMs(); private set
    /** This endpoint sends audio over UDP (true) or TCP */
    @Volatile var udpTx = false; private set
    @Volatile var txCodec = -1; private set
    @Volatile var rxCodec = -1; private set
    /** Revision 2 (A11): this endpoint's current receive preference (filled into CAPS); resend CAPS after [setRxPrefer] changes it */
    @Volatile var rxPrefer = cfg.rxPreferCodec; private set
    /** Revision 2 (A11): this endpoint's current send preference (used for a fixed codec / when the peer is an older version); changed via [setTxPrefer] */
    @Volatile var txPrefer = cfg.preferCodec; private set
    /** Revision 2 (A11): send-codec lock (-1 = unlocked, by rule; 0/1 = fixed PCM / Opus, a peer CAPS resend does not change it) */
    @Volatile var txLock = -1; private set
    /** Revision 2 (B9b): channel count of the most recently sent audio frame (1 / 2) */
    @Volatile var txChannels = 1; private set
    /** Revision 2 (B9b): channel count of the most recently received (non-monitor-stream) audio frame */
    @Volatile var rxChannels = 1; private set
    /** Intent currently declared by this endpoint (CAP_SEND / CAP_RECV); changeable mid-session via [updateIntent] (bidirectional on one session) */
    @Volatile var intent = cfg.intent; private set
    /** The most recently received audio frame arrived over UDP (true) or over TCP inner AUDIO (false) */
    @Volatile var rxViaUdp = false; private set
    /** Number of old audio frames dropped when the TCP send queue backlogs (so latency does not keep growing when the link stalls) */
    @Volatile var tcpAudioDropped = 0L; private set
    /** Current heartbeat timeout (ms): max(5 s, 8 x the largest RTT of the last 30 s), at least 10 s when audio runs over TCP, at most 20 s */
    @Volatile var heartbeatMs = HEARTBEAT_MS; private set
    @Volatile var udpProbesTx = 0L; private set
    @Volatile var udpProbesRx = 0L; private set
    /** Tunnel this connection is in (Tailscale / ZeroTier / EasyTier / VPN), empty = LAN / direct public connection (round 6) */
    val tunnel: String = testTunnel ?: runCatching { MmNet.tunnelOf(sock.inetAddress, sock.localAddress) }.getOrDefault("")
    /** This endpoint declared CAP_PLAIN (the user allows it + really in a tunnel) */
    val plainAllowed get() = cfg.plainInTunnel && tunnel.isNotEmpty()
    /** Audio actually runs in plaintext: both sides declared CAP_PLAIN */
    val plain get() = plainAllowed && peerCaps?.let { it.flags and MmLink.CAP_PLAIN != 0 } == true
    val encrypted get() = !plain
    /** Sample position just after the most recently sent frame of this endpoint (sender ts) */
    val txPos get() = tsSamples
    /** End position of the frame most recently handed to [MmSessionListener.onPcm] (the peer sender's ts; PLC-concealed frames are extrapolated at +10 ms) */
    @Volatile var rxPos = 0; private set
    /** Called back for every sent frame (send thread, [pos] = this frame's start position): for inference-node markers, do not block */
    @Volatile var txHook: ((pos: Int, tMs: Long) -> Unit)? = null
    /** Monitor-stream (sidetone) round trip: this endpoint sent it -> the peer's return arrived (ms, latest value); -1 when absent */
    @Volatile var monLatencyMs = -1; private set
    @Volatile var monFrames = 0L; private set
    @Volatile var monTxFrames = 0L; private set

    // Statistics
    @Volatile var txPackets = 0L; private set
    @Volatile var txBytes = 0L; private set
    @Volatile var rxPackets = 0L; private set
    @Volatile var rxBytes = 0L; private set
    @Volatile var rxRejected = 0L; private set
    @Volatile var lastAudioMs = 0L; private set
    val rxLost get() = reorder.lost
    val rxLate get() = reorder.late
    val rxReordered get() = reorder.reordered
    val jitterMs get() = jitter.jitterMs
    val plcFrames get() = opusDec?.plcFrames ?: 0L
    val fecFrames get() = opusDec?.fecFrames ?: 0L
    /** Set by the upper layer: this endpoint's receive buffer (ms), reported back to the sender via STATS */
    @Volatile var localBufMs: () -> Int = { 0 }

    private val out: OutputStream = sock.getOutputStream()
    private val wLock = Any()
    // TCP send queue: the caller (audio thread) only enqueues and never blocks; the writer thread writes to the socket; audio backlog beyond TCP_AUDIO_Q frames drops the oldest audio
    private class OutFrame(val b: ByteArray, val audio: Boolean)
    private val outQ = java.util.ArrayDeque<OutFrame>()
    private val qLock = Object()
    private var outAudioN = 0
    @Volatile private var writer: Thread? = null
    private val closing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val rttHist = java.util.ArrayDeque<Pair<Long, Int>>()
    private var ctrlCtr = 0L
    private val ctrlReplay = ReplayWindow()
    private val udpReplay = ReplayWindow()
    private var udpPn = 0
    private var seq = 0
    private var tsSamples = 0
    private val pend = ShortArray(MmLink.FRAME)
    private var pendN = 0
    private var opusEnc: MmOpusEncoder? = null
    @Volatile private var opusDec: MmOpusDecoder? = null
    private val reorder = SeqReorder<MmAudio>()
    private val jitter = JitterMeter()
    private val rxLock = Any()

    // UDP: the client's own socket; the server shares the listening socket (udpShared)
    internal var udp: DatagramSocket? = null
    @Volatile internal var udpPeer: SocketAddress? = null
    @Volatile private var probeAcked = false
    private val startMs = nowMs()
    /** Client: most recent probe reply received; server: most recent probe received */
    @Volatile private var lastProbeRxMs = 0L
    /** Server: probes received after UDP_OK (new clients keep probing to stay alive; old clients stop probing once through, so this cannot be used to judge that UDP died) */
    @Volatile private var probesAfterOk = 0
    @Volatile private var udpFallbackLogged = false
    @Volatile private var oversizeLogged = false
    @Volatile private var plainLogged = false

    internal fun start(clientUdp: DatagramSocket?, serverUdpAddr: SocketAddress?) {
        sock.soTimeout = 1000
        if (isClient && !tcpOnly && clientUdp != null) { udp = clientUdp; udpPeer = serverUdpAddr; Thread({ clientUdpLoop(clientUdp) }, "mml-udp").apply { isDaemon = true }.start() }
        writer = Thread({ writeLoop() }, "mml-wr").apply { isDaemon = true; start() }
        sendCtrl(myCaps(intent).encode())
        if (cfg.plainInTunnel) log(if (tunnel.isNotEmpty()) "connection is inside a tunnel ($tunnel); this side allows unencrypted audio (waiting for the peer to allow it too)" else "connection is not inside a VPN tunnel: unencrypted audio not allowed, audio stays encrypted")
        Thread({ readLoop() }, "mml-rd").apply { isDaemon = true }.start()
        Thread({ tick() }, "mml-tick").apply { isDaemon = true }.start()
    }

    // ------------------------------------------------------------------ Control

    private fun sendCtrl(inner: ByteArray, audio: Boolean = false) {
        synchronized(wLock) {
            if (closed) return
            val f = MmWire.seal(keys.txCtrl, ctrlCtr++, inner)
            synchronized(qLock) {
                if (audio && outAudioN >= TCP_AUDIO_Q) {
                    val it = outQ.iterator()
                    while (it.hasNext()) { if (it.next().audio) { it.remove(); outAudioN--; tcpAudioDropped++; break } }
                }
                outQ.addLast(OutFrame(f, audio)); if (audio) outAudioN++
                qLock.notifyAll()
            }
        }
    }

    /** Writer thread: writes to the socket in enqueue order (so the SEALED counter stays monotonically increasing; dropped audio frames only create counter gaps, which the receiver's sliding window accepts) */
    private fun writeLoop() {
        try {
            while (true) {
                val f = synchronized(qLock) {
                    if (outQ.isEmpty()) { if (closed) return; qLock.wait(200) }
                    outQ.pollFirst()?.also { if (it.audio) outAudioN-- }
                } ?: continue
                out.write(f.b)
                if (synchronized(qLock) { outQ.isEmpty() }) out.flush()
            }
        } catch (t: Throwable) {
            if (!closed) close("Send failed: ${t.message ?: t.javaClass.simpleName}", sendBye = false)
        }
    }

    /** Change this endpoint's intent mid-session (e.g. "receive" enabled while sending -> also receive on the same session); resend CAPS. An old peer receiving a second CAPS merely updates its capabilities */
    fun updateIntent(newIntent: Int) {
        if (closed || newIntent == intent) return
        intent = newIntent
        resendCaps()
        log("local intent changed to: ${intentText(newIntent)}")
    }

    /**
     * Revision 2: resend CAPS even when the intent is unchanged (the receive preference / dynamic capability bits changed). An old peer receiving a second CAPS merely updates peerCaps and recomputes the send codec
     * (senders since 2.1.1-alpha.13 switch codec immediately on this, measured by probe T3)
     */
    fun resendCaps() { if (!closed) runCatching { sendCtrl(myCaps(intent).encode()) } }

    /** Revision 2 (A11): change this endpoint's receive preference mid-session -> resend CAPS; the peer (since 2.1.1-alpha.13) switches to sending with it immediately. Returns whether it actually changed */
    fun setRxPrefer(c: Int): Boolean {
        val v = if (c == MmLink.CODEC_PCM16) MmLink.CODEC_PCM16 else MmLink.CODEC_OPUS
        if (closed || v == rxPrefer) return false
        rxPrefer = v
        resendCaps()
        log("local receive preference changed to ${codecName(v)}; capabilities re-sent${peerCaps?.let { if (it.prefRx) " (peer sends per it)" else " (peer is an old version, still sends per its own preference)" } ?: ""}")
        return true
    }

    /** Revision 2 (A11): change this endpoint's send preference mid-session (takes effect only with a fixed codec and no lock, or when the peer is an older version); recompute the send codec immediately */
    fun setTxPrefer(c: Int) {
        val v = if (c == MmLink.CODEC_PCM16) MmLink.CODEC_PCM16 else MmLink.CODEC_OPUS
        if (closed || v == txPrefer) return
        txPrefer = v
        recomputeTx("local send preference changed to ${codecName(v)}")
    }

    /**
     * Revision 2 (A11): lock this session's send codec ([codec] = 0/1); a later peer CAPS resend does not change it; -1 = unlock and recompute by rule (follow the receiver / send preference).
     * Locking Opus when the peer does not support Opus is effectively PCM. Returns the codec actually in effect
     */
    fun lockTxCodec(codec: Int): Int {
        if (codec < 0) { txLock = -1; recomputeTx("send codec unlocked"); return txCodec }
        val want = if (codec == MmLink.CODEC_OPUS) MmLink.CODEC_OPUS else MmLink.CODEC_PCM16
        txLock = want
        val c = if (want == MmLink.CODEC_OPUS && peerCaps?.opus != false) MmLink.CODEC_OPUS else MmLink.CODEC_PCM16
        if (c != txCodec) { txCodec = c; log("send codec changed to ${codecName(c)} (session locked)") }
        return c
    }

    private fun recomputeTx(why: String) {
        val pc = peerCaps ?: return
        val c = MmCaps.pickCodec(txPrefer, true, pc, cfg.followPeerCodec, txLock)
        if (c != txCodec) { txCodec = c; log("$why: send codec changed to ${codecName(c)}") }
    }

    // ------------------------------------------------------------------ Revision 2 (E8): voice control

    /** The peer understands voice-control messages */
    val peerVoice get() = peerCaps?.voice == true
    /** The peer allows this endpoint to switch its voice */
    val peerVoiceCtl get() = peerCaps?.voiceCtl == true
    @Volatile private var voiceSwitchMs = 0L

    /** Controlling side: send a voice request. Not sent (returns false) when the peer did not declare CAP_VOICE (old version) */
    fun sendVoiceReq(req: MmVoiceReq): Boolean {
        if (closed || !peerVoice) return false
        return runCatching { sendCtrl(req.encode()) }.isSuccess
    }

    /** Controlled side: send a voice reply / push (automatically truncated via [MmVoiceInfo.fit]). Not sent (returns false) when the peer did not declare CAP_VOICE */
    fun sendVoiceInfo(info: MmVoiceInfo): Boolean {
        if (closed || !peerVoice) return false
        return runCatching { sendCtrl(info.fit().encode()) }.isSuccess
    }

    private fun onVoiceReqIn(r: MmVoiceReq) {
        if (peerCaps == null) return   // Capabilities not exchanged yet: do nothing
        fun deny(code: Int) {
            runCatching { listener.onVoiceDenied(this, r, code) }   // Log first, then reply, so our log line is already written when the reply reaches the peer
            runCatching { sendCtrl(MmVoiceInfo(MmVoiceInfo.KIND_REPLY, r.reqId, code).encode()) }
        }
        if (!runCatching { cfg.voiceCtlAllowed() }.getOrDefault(false)) { deny(MmVoiceInfo.R_DENIED); return }
        if (r.op == MmVoiceReq.OP_SWITCH) {
            val now = nowMs()
            if (now - voiceSwitchMs < MmVoiceInfo.SWITCH_MIN_MS) { deny(MmVoiceInfo.R_TOO_FAST); return }
            voiceSwitchMs = now
        }
        listener.onVoiceReq(this, r)
    }

    /** Inference node (round 5): send status to the requester. An old peer ignores this message */
    fun sendVc(st: MmVcStat) { if (!closed) runCatching { sendCtrl(st.encode()) } }
    /** Inference-node latency markers / replies (round 6) */
    fun sendVcMark(m: MmVcMark) { if (!closed) runCatching { sendCtrl(m.encode()) } }
    /** Requester's speaker-verification threshold parameters (round 6) */
    fun sendVcVp(v: MmVcVp) { if (!closed) runCatching { sendCtrl(v.encode()) } }

    /** This endpoint's CAPS: intent + codec capabilities + extra capabilities + CAP_PLAIN when plaintext is allowed */
    private fun myCaps(i: Int): MmCaps = cfg.capsFor(i).copy(preferCodec = rxPrefer).let { if (plainAllowed) it.copy(flags = it.flags or MmLink.CAP_PLAIN) else it }

    /**
     * Change the send codec (e.g. the upper layer wants to pin PCM / Opus); when the peer does not support Opus only PCM is possible. Returns the codec actually in effect.
     * Since revision 2 (A11) the semantics are "lock" (= [lockTxCodec]): previously a later peer CAPS resend reverted it (probe T4); now it is kept
     */
    fun setTxCodec(codec: Int): Int = lockTxCodec(if (codec == MmLink.CODEC_OPUS) MmLink.CODEC_OPUS else MmLink.CODEC_PCM16)

    private fun readLoop() {
        try {
            while (!closed) {
                val (t, body) = try { MmWire.readFrame(inp) } catch (_: SocketTimeoutException) { continue }
                lastRxMs = nowMs()
                when (t) {
                    MmLink.T_SEALED -> onCtrl(MmWire.open(keys.rxCtrl, body, ctrlReplay))
                    MmLink.T_PLAIN_AUDIO -> if (plainAllowed) { val i = BIn(body); i.u8(); rxViaUdp = false; onAudio(MmWire.tcpAudioDecode(i)) } else rxRejected++
                    MmLink.T_ERROR -> { val i = BIn(body); val c = i.u8(); throw MmLinkException(c, "peer error: ${runCatching { i.str8() }.getOrDefault("")}") }
                    else -> throw MmLinkException(MmLink.E_PROTOCOL, "unknown frame $t after handshake")
                }
            }
        } catch (t: Throwable) { close(if (closed) closeReason else "Connection dropped: ${t.message ?: t.javaClass.simpleName}", sendBye = false) }
    }

    private fun onCtrl(m: ByteArray) {
        val i = BIn(m)
        when (i.u8()) {
            MmLink.M_CAPS -> {
                val c = MmCaps.decode(i); val wasPlain = plain; peerCaps = c
                val lock = txLock
                txCodec = MmCaps.pickCodec(txPrefer, true, c, cfg.followPeerCodec, lock)
                if (plain != wasPlain || (plainAllowed && peerCaps != null && !plain && !plainLogged)) { plainLogged = true
                    log(if (plain) "both sides allow unencrypted: audio switches to plaintext (tunnel $tunnel; handshake and control messages stay encrypted)" else "peer does not allow unencrypted (or is an old version); audio stays encrypted") }
                log("peer capabilities: ${intentText(c.flags)} preference=${codecName(c.preferCodec)}${if (c.prefRx) " (receive preference)" else " (old version)"}${revText(c)}; " +
                    "local send codec=${codecName(txCodec)}${if (lock >= 0) "" else if (cfg.followPeerCodec && c.prefRx) " (following the receiver)" else ""}")
                if (lock >= 0) log("send codec kept fixed at ${codecName(txCodec)} (session locked; peer re-sent capabilities do not change it)")
                listener.onCaps(this, c)
            }
            MmLink.M_PING -> sendCtrl(BOut().u8(MmLink.M_PONG).u64(i.u64()).toBytes())
            MmLink.M_PONG -> { val r = (nowMs() - i.u64()).toInt(); if (r in 0..60_000) { rttMs = r; synchronized(rttHist) { rttHist.addLast(nowMs() to r) } } }
            MmLink.M_STATS -> peerStats = MmStats.decode(i)
            MmLink.M_BYE -> close("Peer disconnected: ${runCatching { i.str8() }.getOrDefault("")}", sendBye = false)
            MmLink.M_AUDIO -> { rxViaUdp = false; onAudio(MmWire.tcpAudioDecode(i)) }
            MmLink.M_VC -> { val v = MmVcStat.decode(i); peerVc = v; peerVcMs = nowMs(); listener.onVc(this, v) }
            MmLink.M_VC_MARK -> listener.onVcMark(this, MmVcMark.decode(i))
            MmLink.M_VC_VP -> listener.onVcVp(this, MmVcVp.decode(i))
            MmLink.M_VOICE_REQ -> runCatching { MmVoiceReq.decode(i) }.getOrNull()?.let { onVoiceReqIn(it) }   // Bad format: ignore (do not disconnect)
            MmLink.M_VOICE_INFO -> runCatching { MmVoiceInfo.decode(i) }.getOrNull()?.let { listener.onVoiceInfo(this, it) }
            MmLink.M_UDP_OK -> { if (!isClient && udpPeer != null && !udpTx) { udpTx = true; probesAfterOk = 0; lastProbeRxMs = nowMs(); log("UDP is bidirectional; audio switches to UDP") } }
            else -> {}  // Unknown message: ignore (forward compatibility)
        }
    }

    /** Every second: ping, reply STATS to the sender, heartbeat check, client UDP probing */
    private fun tick() {
        var n = 0
        while (!closed) {
            try { Thread.sleep(250) } catch (_: InterruptedException) { break }
            n++
            if (isClient && !tcpOnly) clientProbeTick(n)
            if (!isClient && udpTx && probesAfterOk >= 2 && nowMs() - lastProbeRxMs > MmLink.UDP_DEAD_MS) {
                udpTx = false; probesAfterOk = 0
                log("no UDP probes on the UDP path for ${MmLink.UDP_DEAD_MS / 1000.0} s; audio switches to TCP (auto-switches back when UDP recovers)")
            }
            if (n % 4 != 0) continue
            runCatching {
                sendCtrl(BOut().u8(MmLink.M_PING).u64(nowMs()).toBytes())
                if (rxPackets > 0) {
                    val total = rxPackets + rxLost
                    val buf = localBufMs()
                    sendCtrl(MmStats(rttMs.coerceAtLeast(0), jitter.jitterMs, if (total > 0) rxLost.toFloat() / total else 0f, buf, buf + rttMs.coerceAtLeast(0) / 2 + 10).encode())
                }
            }.onFailure { close("Failed to send control message: ${it.message}", sendBye = false) }
            heartbeatMs = adaptiveHeartbeat()
            if (nowMs() - lastRxMs > heartbeatMs) close("Heartbeat timeout (${heartbeatMs / 1000.0} s without a message from the peer, latest RTT ${rttMs} ms)", sendBye = false)
        }
    }

    // ------------------------------------------------------------------ UDP

    /** Heartbeat timeout adapts to the link: occasional RTT spikes (tunnel retransmissions) do not disconnect; a real break is detected within at most 20 s */
    private fun adaptiveHeartbeat(): Long {
        val now = nowMs()
        val maxRtt = synchronized(rttHist) { while (rttHist.isNotEmpty() && now - rttHist.first().first > 30_000) rttHist.removeFirst(); rttHist.maxOfOrNull { it.second } ?: 0 }
        val tcpAudio = (lastAudioMs > 0 && !rxViaUdp) || (txPackets > 0 && !udpTx)
        return heartbeatFor(maxRtt, tcpAudio)
    }

    /**
     * Client probe cadence (called every 250 ms): before success, every 0.5 s for the first 1.5 s, then every 2 s (audio keeps running over TCP, uninterrupted);
     * after success, a keepalive probe every 1 s; if no reply arrives for a continuous UDP_DEAD_MS, switch back to TCP, and switch back to UDP once replies resume (resend UDP_OK).
     */
    private fun clientProbeTick(n: Int) {
        val now = nowMs()
        if (!probeAcked) {
            val early = now - startMs < MmLink.UDP_FALLBACK_MS
            if (!early && !udpFallbackLogged) { udpFallbackLogged = true; log("UDP got no reply within ${MmLink.UDP_FALLBACK_MS / 1000.0} s (sent $udpProbesTx probes, received $udpProbesRx; target $udpPeer); audio over TCP (keeps probing at a low rate, auto-switches to UDP when it works)") }
            if (if (early) n % 2 == 0 else n % 8 == 0) sendProbe(false)
        } else {
            if (n % 4 == 0) sendProbe(false)
            if (udpTx && now - lastProbeRxMs > MmLink.UDP_DEAD_MS) {
                udpTx = false
                log("UDP path got no reply for ${MmLink.UDP_DEAD_MS / 1000.0} s (tunnel switch / expired NAT mapping?); audio switches to TCP")
            }
        }
    }

    private fun sendProbe(ack: Boolean) {
        val u = udp ?: return; val a = udpPeer ?: return
        val d = synchronized(wLock) { MmWire.udpProbe(keys.txAudio, connId, udpPn++, ack, nowMs()) }
        runCatching { u.send(DatagramPacket(d, d.size, a)); udpProbesTx++ }.onFailure { if (udpProbesTx == 0L) log("UDP probe send failed ($a): ${it.message}") }
    }

    private fun clientUdpLoop(u: DatagramSocket) {
        val buf = ByteArray(2048); val dp = DatagramPacket(buf, buf.size)
        u.soTimeout = 1000
        while (!closed) {
            try { dp.setData(buf); u.receive(dp) } catch (_: SocketTimeoutException) { continue } catch (t: Throwable) { if (!closed) log("UDP receive error: ${t.message}"); break }
            onDatagram(buf, dp.length, dp.socketAddress)
        }
    }

    /** Called by the server dispatcher or the client UDP thread */
    internal fun onDatagram(d: ByteArray, len: Int, from: SocketAddress) {
        val h = MmWire.udpPeek(d, len) ?: return
        if (h.second != connId) { rxRejected++; return }
        val pn = h.third.toLong() and 0xffffffffL
        when (h.first) {
            MmLink.U_AUDIO, MmLink.U_AUDIO_PLAIN -> {
                val a = (if (h.first == MmLink.U_AUDIO_PLAIN) { if (!plainAllowed) { rxRejected++; return }; MmWire.udpOpenAudioPlain(d, len) }
                         else MmWire.udpOpenAudio(keys.rxAudio, d, len)) ?: run { rxRejected++; return }
                if (!udpReplay.accept(pn)) { rxRejected++; return }
                if (!isClient) udpPeer = from
                lastRxMs = nowMs(); rxViaUdp = true
                onAudio(a)
            }
            MmLink.U_PROBE, MmLink.U_PROBE_ACK -> {
                MmWire.udpOpenProbe(keys.rxAudio, d, len) ?: run { rxRejected++; return }
                if (!udpReplay.accept(pn)) { rxRejected++; return }
                udpProbesRx++; lastRxMs = nowMs()
                if (!isClient && h.first == MmLink.U_PROBE) {
                    val first = udpPeer == null; udpPeer = from; lastProbeRxMs = nowMs(); if (udpTx) probesAfterOk++
                    sendProbe(true)
                    if (first) log("received UDP probe $from${if ((from as? InetSocketAddress)?.address != peerIp) " (source differs from the TCP peer ${peerIp.hostAddress}: the tunnel/proxy changed the TCP source address; accepting per authentication, replies go to $from)" else ""}")
                }
                if (isClient && h.first == MmLink.U_PROBE_ACK) {
                    lastProbeRxMs = nowMs()
                    if (!probeAcked || !udpTx) {
                        val again = probeAcked
                        probeAcked = true; udpTx = true
                        runCatching { sendCtrl(byteArrayOf(MmLink.M_UDP_OK.toByte())) }
                        log(if (again) "UDP recovered; audio switches back to UDP" else "UDP is bidirectional (${nowMs() - startMs} ms); audio over UDP")
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Receive

    /** Revision 2: this endpoint declared CAP_STEREO_RX (stereo is decoded as stereo and handed to [MmSessionListener.onPcmCh]) */
    val stereoRxOn get() = (cfg.extraCaps or runCatching { cfg.dynCaps() }.getOrDefault(0)) and MmLink.CAP_STEREO_RX != 0

    /** Channel count this frame is handled as: 2 only for a non-monitor-stream frame carrying AF_STEREO while this endpoint declared CAP_STEREO_RX; otherwise 1 (old behaviour: stereo Opus packets decoded with a mono decoder into a downmix) */
    private fun rxChOf(a: MmAudio) = if (a.flags and MmLink.AF_STEREO != 0 && a.flags and MmLink.AF_MON == 0 && stereoRxOn) 2 else 1

    private fun onAudio(a: MmAudio) {
        synchronized(rxLock) {
            if (closed) return
            val ch = rxChOf(a)
            if (a.samples != MmLink.FRAME || (a.codec != MmLink.CODEC_PCM16 && a.codec != MmLink.CODEC_OPUS) || (a.codec == MmLink.CODEC_PCM16 && a.data.size != MmLink.FRAME * 2 * ch)) { rxRejected++; return }
            if (a.flags and MmLink.AF_MON != 0) { onMonAudio(a); return }
            rxPackets++; rxBytes += a.data.size
            val t = nowMs(); lastAudioMs = t
            if (rxCodec != a.codec) { rxCodec = a.codec; if (a.codec == MmLink.CODEC_OPUS && opusDec == null) opusDec = MmOpusDecoder(ch) }
            // Revision 2: the channel count changed (the peer enabled / disabled stereo) -> rebuild the decoder (may cost 1 PLC frame)
            if (a.codec == MmLink.CODEC_OPUS && opusDec?.channels != ch) opusDec = MmOpusDecoder(ch)
            if (ch != rxChannels) { rxChannels = ch; log("received audio changed to ${if (ch == 2) "stereo" else "mono"}") }
            jitter.observe(t, (a.ts.toLong() and 0xffffffffL) / (MmLink.SR / 1000), 10)
            reorder.push(a.seq, a, ::deliver) { lost, next ->
                if (next.codec == MmLink.CODEC_OPUS) opusDec?.let { d -> d.conceal(lost, next.data).forEach { rxPos += MmLink.FRAME; emitPcm(it, d.channels) } }
            }
        }
    }

    /** 12-09: cumulative count of Opus decode errors (the decoder was rebuilt) */
    @Volatile var rxCodecErrors = 0L; private set
    private var decWarnMs = 0L

    private fun emitPcm(pcm: ShortArray, ch: Int) { if (ch == 1) listener.onPcm(this, pcm) else listener.onPcmCh(this, pcm, ch) }

    private fun deliver(a: MmAudio) {
        val ch = rxChOf(a)
        val pcm = if (a.codec == MmLink.CODEC_OPUS) runCatching { opusDec!!.decode(a.data) }.getOrElse { t ->
            if (t is VirtualMachineError) throw t
            // 12-09: after a decode exception (bad packet / Concentus assertion) the decoder state may be corrupt -> rebuild; rate-limited W logs, do not disconnect (previously only rxRejected was counted and the old decoder kept being used)
            rxRejected++; opusDec?.reset(); rxCodecErrors++
            val now = nowMs()
            if (now - decWarnMs >= ENC_WARN_MS) { decWarnMs = now; log("Opus decode error (${t.javaClass.simpleName}${t.message?.let { ": $it" } ?: ""}, $rxCodecErrors total): decoder rebuilt, this frame dropped, session continues") }
            return
        } else MmWire.bytesToPcm(a.data)
        rxPos = a.ts + MmLink.FRAME
        if (pcm.isNotEmpty()) emitPcm(pcm, if (a.codec == MmLink.CODEC_OPUS) (opusDec?.channels ?: 1) else ch)
    }

    // ------------------------------------------------------------------ Monitor stream (round 6, sidetone)

    private val monReorder = SeqReorder<MmAudio>()
    @Volatile private var monDec: MmOpusDecoder? = null
    private var monEnc: MmOpusEncoder? = null
    private var monSeq = 0
    private val monLock = Any()
    /** Frames sent by this endpoint: ts -> send time (ring, about 5 s), used to compute the monitor-stream round trip */
    private val txTimes = LongArray(512)
    private val txTsAt = IntArray(512) { -1 }

    private fun onMonAudio(a: MmAudio) {
        monReorder.push(a.seq, a, { m ->
            val pcm = if (m.codec == MmLink.CODEC_OPUS) runCatching { (monDec ?: MmOpusDecoder().also { monDec = it }).decode(m.data) }.onFailure { monDec = null }.getOrNull() else MmWire.bytesToPcm(m.data)
            if (pcm != null && pcm.isNotEmpty()) {
                val slot = (m.ts / MmLink.FRAME and 0x7fffffff) % txTimes.size
                if (txTsAt[slot] == m.ts) monLatencyMs = (nowMs() - txTimes[slot]).toInt()
                monFrames++
                listener.onMonitor(this, pcm, m.ts)
            }
        }) { _, _ -> }
    }

    /** The peer requested a monitor stream (CAP_MON_REQ): return it only if this endpoint is willing and declared CAP_MON */
    val peerWantsMonitor get() = peerCaps?.let { it.flags and MmLink.CAP_MON_REQ != 0 } == true && cfg.extraCaps and MmLink.CAP_MON != 0

    /**
     * Return one monitor-stream frame (10 ms, 48 kHz mono): [originTs] = this audio's position in the peer's send stream ([rxPos] when received - 480).
     * Independent seq, low-bitrate Opus (PCM when the peer does not support Opus), not subject to this endpoint's intent; does nothing when the peer did not request it.
     */
    fun sendMonitor(pcm: ShortArray, originTs: Int) {
        if (closed || !peerWantsMonitor || pcm.size != MmLink.FRAME) return
        val a = synchronized(monLock) {
            val opus = peerCaps?.opus == true
            val data = (if (opus) (monEnc ?: MmOpusEncoder(MmLink.MON_BITRATE).also { monEnc = it }).encodeSafe(pcm) else MmWire.pcmToBytes(pcm, 0, MmLink.FRAME)) ?: return
            MmAudio(monSeq, originTs, if (opus) MmLink.CODEC_OPUS else MmLink.CODEC_PCM16, MmLink.AF_MON, MmLink.FRAME, data).also { monSeq = if (monSeq == Int.MAX_VALUE) 0 else monSeq + 1 }
        }
        runCatching { sendAudio(a) }
        monTxFrames++
    }

    /** Send one audio frame (UDP when up, otherwise TCP; plaintext when both sides allow unencrypted) */
    private fun sendAudio(a: MmAudio) {
        val u = udp; val dst = udpPeer
        val pl = plain
        if (udpTx && u != null && dst != null) {
            val d = synchronized(wLock) { if (pl) MmWire.udpAudioPlain(connId, udpPn++, a) else MmWire.udpAudio(keys.txAudio, connId, udpPn++, a) }
            if (d.size <= MmLink.MAX_UDP_DATAGRAM) { u.send(DatagramPacket(d, d.size, dst)); txBytes += d.size; return }
            if (!oversizeLogged) { oversizeLogged = true; log("audio datagram of ${d.size} bytes exceeds ${MmLink.MAX_UDP_DATAGRAM} (tunnel MTU protection); such frames go over TCP") }
        }
        if (pl) sendRaw(MmWire.tcpPlainAudio(a)) else sendCtrl(MmWire.tcpAudio(a), audio = true)
        txBytes += a.data.size + 40
    }

    /** Plaintext TCP audio frames go straight into the send queue (the same queue and drop-oldest rule as SEALED frames) */
    private fun sendRaw(f: ByteArray) {
        synchronized(qLock) {
            if (closed) return
            if (outAudioN >= TCP_AUDIO_Q) { val it = outQ.iterator(); while (it.hasNext()) { if (it.next().audio) { it.remove(); outAudioN--; tcpAudioDropped++; break } } }
            outQ.addLast(OutFrame(f, true)); outAudioN++
            qLock.notifyAll()
        }
    }

    // ------------------------------------------------------------------ Send

    /** Actually send only when the peer declared it wants to receive (CAP_RECV) */
    val peerWantsAudio get() = peerCaps?.wantsRecv == true
    /** The peer declared it will send (CAP_SEND): its audio will arrive on this same session */
    val peerSends get() = peerCaps?.sends == true

    /** Append 48 kHz mono PCM (any length); encode and send when 10 ms is filled (not sent without CAP_SEND in this endpoint's intent) */
    fun sendPcm(s: ShortArray, off: Int = 0, len: Int = s.size) {
        if (closed || !peerWantsAudio || intent and MmLink.CAP_SEND == 0) return
        if (pend2N > 0) pend2N = 0   // Switched back from stereo to mono: drop the stereo tail shorter than 10 ms
        var i = off; val end = off + len
        while (i < end) {
            val k = minOf(MmLink.FRAME - pendN, end - i)
            System.arraycopy(s, i, pend, pendN, k); pendN += k; i += k
            if (pendN == MmLink.FRAME) { sendFrame(pend); pendN = 0 }
        }
    }

    /** Revision 2 (B9b): the peer declared it can receive stereo */
    val peerStereoRx get() = peerCaps?.stereoRx == true
    private val pend2 = ShortArray(MmLink.FRAME * 2)
    private var pend2N = 0
    private var opusEnc2: MmOpusEncoder? = null

    /**
     * Revision 2 (B9b): append interleaved PCM of [ch] channels ([len] = total interleaved samples). [ch] = 2 and the peer declared CAP_STEREO_RX -> send as stereo frames ([MmLink.AF_STEREO]);
     * otherwise downmix to mono first and go through [sendPcm] (exactly as in revision 1). A session may switch between the two at any time, with continuous ts / seq
     */
    fun sendPcmCh(s: ShortArray, off: Int = 0, len: Int = s.size - off, ch: Int = 2) {
        if (ch == 1) { sendPcm(s, off, len); return }
        if (closed || !peerWantsAudio || intent and MmLink.CAP_SEND == 0) return
        val frames = len / ch
        if (ch != 2 || !peerStereoRx) { sendPcm(MmDsp.downmix(s, off, frames, ch)); return }
        if (pendN > 0) pendN = 0     // Switched from mono to stereo: drop the mono tail shorter than 10 ms
        var i = off; val end = off + frames * 2
        while (i < end) {
            val k = minOf(pend2.size - pend2N, end - i)
            System.arraycopy(s, i, pend2, pend2N, k); pend2N += k; i += k
            if (pend2N == pend2.size) { sendFrame(pend2, 2); pend2N = 0 }
        }
    }

    private var sendErrors = 0
    /** 12-09: cumulative count of Opus encode errors (the encoder was rebuilt, this frame sent as silence / skipped) and the most recent time (the window judges "consecutive errors") */
    @Volatile var txCodecErrors = 0L; private set
    private val encErrTimes = java.util.ArrayDeque<Long>()
    private var encWarnMs = 0L
    private var encWarnSkipped = 0

    /**
     * Encode one frame; when the encoder throws (a Concentus internal AssertionError etc.), [MmOpusEncoder.encodeSafe] rebuilds the encoder and this frame is filled with silence (if even silence cannot be encoded -> null, skip).
     * Logs at W level (the first immediately, then at most one per [ENC_WARN_MS] with the count in between); only when errors reach [ENC_ERR_MAX] within [ENC_ERR_WINDOW_MS] is the session ended with the reason stated.
     */
    /** Test only: force the next N frames' encoding to fail (even silence cannot be encoded, simulating a persistent failure) */
    internal var testEncFail = 0

    private fun encodeOpus(e: MmOpusEncoder, f: ShortArray): ByteArray? {
        if (testEncFail > 0) { testEncFail--; e.testFailNext = 2 }
        val before = e.errors
        val d = e.encodeSafe(f)
        if (e.errors == before) return d
        txCodecErrors++
        val t = nowMs()
        encErrTimes.addLast(t)
        while (encErrTimes.isNotEmpty() && t - encErrTimes.first() > ENC_ERR_WINDOW_MS) encErrTimes.removeFirst()
        val err = e.lastError?.let { it.javaClass.simpleName + (it.message?.let { m -> ": $m" } ?: "") } ?: "?"
        if (encErrTimes.size >= ENC_ERR_MAX) {
            log("Opus encode error: ${encErrTimes.size} times within ${ENC_ERR_WINDOW_MS / 1000} s ($err); ending send")
            close("Repeated Opus encode errors (${encErrTimes.size} times within ${ENC_ERR_WINDOW_MS / 1000} s: $err)")
            return null
        }
        if (t - encWarnMs >= ENC_WARN_MS) {
            log("Opus encode error ($err, ${if (e.channels == 2) "stereo" else "mono"}, $txCodecErrors total${if (encWarnSkipped > 0) ", another $encWarnSkipped since the last log" else ""}): encoder rebuilt, this frame ${if (d != null) "filled with silence" else "skipped"}, session continues")
            encWarnMs = t; encWarnSkipped = 0
        } else encWarnSkipped++
        return d
    }

    private fun sendFrame(f: ShortArray, ch: Int = 1) {
        if (closed) return
        val codec = txCodec.takeIf { it >= 0 } ?: MmLink.CODEC_PCM16
        val data = if (codec == MmLink.CODEC_OPUS) {
            if (ch == 2) encodeOpus(opusEnc2 ?: MmOpusEncoder(cfg.stereoBitrate, channels = 2).also { opusEnc2 = it }, f)
            else encodeOpus(opusEnc ?: MmOpusEncoder(cfg.opusBitrate).also { opusEnc = it }, f)
        } else MmWire.pcmToBytes(f, 0, MmLink.FRAME * ch)
        if (data == null) {
            // This frame was not encoded: do not send it, but seq / ts still advance (the receiver conceals it as packet loss via PLC / FEC, keeping the timeline intact)
            if (closed) return
            seq = if (seq == Int.MAX_VALUE) 0 else seq + 1
            tsSamples += MmLink.FRAME
            return
        }
        if (ch != txChannels) { txChannels = ch; log(if (ch == 2) "send changed to stereo (${codecName(codec)}${if (codec == MmLink.CODEC_OPUS) " ${cfg.stereoBitrate / 1000} kbps" else ", stereo PCM exceeds the UDP limit, over TCP"})" else "send changed to mono") }
        val a = MmAudio(seq, tsSamples, codec, if (ch == 2) MmLink.AF_STEREO else 0, MmLink.FRAME, data)
        seq = if (seq == Int.MAX_VALUE) 0 else seq + 1
        val pos = tsSamples
        tsSamples += MmLink.FRAME
        try {
            val t = nowMs()
            val slot = (pos / MmLink.FRAME and 0x7fffffff) % txTimes.size
            txTimes[slot] = t; txTsAt[slot] = pos
            sendAudio(a)
            txHook?.let { h -> runCatching { h(pos, t) } }
            txPackets++; sendErrors = 0
        } catch (t: Throwable) {
            if (++sendErrors >= 50) close("Consecutive send failures: ${t.message}")
        }
    }

    /**
     * Revision 2 (B9a): handshake succeeded but not joining (server full): synchronously write a SEALED BYE then close the socket. Starts no read/write threads and never calls the listener
     * (the upper layer never saw this session). The peer sees "peer disconnected: [reason]"
     */
    internal fun reject(reason: String) {
        if (!closing.compareAndSet(false, true)) return
        runCatching { synchronized(wLock) { out.write(MmWire.seal(keys.txCtrl, ctrlCtr++, BOut().u8(MmLink.M_BYE).str8(reason).toBytes())); out.flush() } }
        closeReason = reason; closed = true
        // First half-close the write side, then drain what the peer already sent (e.g. its CAPS) until EOF / 500 ms: closing directly with unread data sends an RST, and the peer might not read the BYE in time
        runCatching { sock.shutdownOutput(); sock.soTimeout = 500; val t0 = nowMs(); val b = ByteArray(4096); while (nowMs() - t0 < 500 && inp.read(b) >= 0) {} }
        runCatching { sock.close() }
        log("rejected: $reason")
    }

    fun close(reason: String = "Stopped", sendBye: Boolean = true) {
        if (!closing.compareAndSet(false, true)) return
        if (sendBye) {
            runCatching { synchronized(qLock) { val it = outQ.iterator(); while (it.hasNext()) if (it.next().audio) it.remove(); outAudioN = 0 } }
            runCatching { sendCtrl(BOut().u8(MmLink.M_BYE).str8(reason).toBytes()) }
        }
        closeReason = reason; closed = true
        synchronized(qLock) { qLock.notifyAll() }
        // Wait for the writer thread to write the BYE out (at most 300 ms; a close from the writer thread itself does not wait)
        val w = writer
        if (sendBye && w != null && w !== Thread.currentThread()) runCatching { w.join(300) }
        runCatching { sock.close() }
        if (isClient) runCatching { udp?.close() }
        log("session ended: $reason")
        listener.onClosed(this, reason)
    }

    companion object {
        /** Chinese explanation of intent / capability bits (for logging): send, receive, voice-convert-for-peer (node), ask-peer-to-voice-convert */
        fun intentText(f: Int): String = (if (f and MmLink.CAP_SEND != 0) "send" else "") + (if (f and MmLink.CAP_RECV != 0) "recv" else "") +
            (if (f and MmLink.CAP_VC_NODE != 0) "+voice-convert-for-peer" else "") + (if (f and MmLink.CAP_VC_REQ != 0) "+ask-peer-to-voice-convert" else "")
        const val HEARTBEAT_MS = 5000L
        /** 12-09: minimum interval between W logs for Opus encode errors; the session ends only after [ENC_ERR_MAX] errors within [ENC_ERR_WINDOW_MS] */
        const val ENC_WARN_MS = 5000L
        const val ENC_ERR_WINDOW_MS = 5000L
        const val ENC_ERR_MAX = 50
        /** Log lines emitted by the shared layer that should be recorded at W level (each side's log callback chooses the level from this; the PC side logs W for lines containing the "error" wording as before) */
        fun isWarn(msg: String) = msg.startsWith("Opus encode error") || msg.startsWith("Opus decode error")
        fun codecName(c: Int) = if (c == MmLink.CODEC_OPUS) "Opus" else "PCM"
        /** Peer revision number (for logging): old versions lack this byte */
        fun revText(c: MmCaps) = if (c.rev >= 2) " revision ${c.rev}" else ""
        /** Unit-test hook: force every new session to be treated as in this tunnel (null = judge by address) */
        @Volatile var testTunnel: String? = null
        /** Maximum audio frames backlogged in the TCP send queue (10 ms/frame); beyond that, drop the oldest */
        const val TCP_AUDIO_Q = 20
        /** Heartbeat timeout: max(5 s, 8 x the largest RTT of the last 30 s); at least 10 s when audio runs over TCP (tunnel / UDP unavailable); capped at 20 s */
        fun heartbeatFor(maxRttMs: Int, tcpAudio: Boolean): Long =
            maxOf(HEARTBEAT_MS, 8L * maxRttMs, if (tcpAudio) 10_000L else 0L).coerceAtMost(20_000L)
    }
}

/** Handshake (shared by both sides). Returns the session on success; throws MmLinkException(E_BAD_CODE) on a wrong pairing code */
internal object MmHandshake {
    private val AAD = "MicMask Link v1".toByteArray()

    private fun send(o: OutputStream, f: ByteArray) { o.write(f); o.flush() }
    private fun expect(inp: DataInputStream, type: Int): ByteArray {
        val (t, b) = MmWire.readFrame(inp)
        if (t == MmLink.T_ERROR) { val i = BIn(b); val c = i.u8(); throw MmLinkException(c, runCatching { i.str8() }.getOrDefault("peer rejected")) }
        if (t != type) throw MmLinkException(MmLink.E_PROTOCOL, "bad handshake order: expected $type, got $t")
        return b
    }

    fun client(s: Socket, cfg: MmLinkConfig, code: String, tcpOnly: Boolean, listener: MmSessionListener, log: (String) -> Unit): MmSession {
        val o = s.getOutputStream(); val inp = DataInputStream(s.getInputStream())
        val my = MmHello(MmLink.MIN_VERSION, MmLink.VERSION, cfg.deviceId, cfg.name, cfg.platform, MmCrypto.random(16))
        send(o, MmWire.frame(MmLink.T_HELLO, my.encode()))
        val peer = MmHello.decode(expect(inp, MmLink.T_HELLO))
        val v = MmHello.negotiate(my, peer)
        if (v < 0) { runCatching { send(o, MmWire.error(MmLink.E_VERSION, "Incompatible version")) }; throw MmLinkException(MmLink.E_VERSION, "incompatible versions: local ${my.minVer}–${my.maxVer}, peer ${peer.minVer}–${peer.maxVer}") }
        val sp = Spake2(true, my.deviceId, peer.deviceId, MmCrypto.pairingW(code))
        send(o, MmWire.frame(MmLink.T_PAKE, sp.myMsg))
        val r = sp.finish(expect(inp, MmLink.T_PAKE), AAD)
        send(o, MmWire.frame(MmLink.T_CONFIRM, r.myConfirm))
        val cb = expect(inp, MmLink.T_CONFIRM)
        if (!MmCrypto.ctEquals(cb, r.peerConfirm)) throw MmLinkException(MmLink.E_BAD_CODE, "bad peer confirm value (pairing code mismatch or MITM)")
        val keys = MmKeys.derive(r.ke, my.nonce, peer.nonce, isClient = true)
        log("handshake succeeded ${s.inetAddress.hostAddress} (local ${s.localAddress.hostAddress}) peer=${peer.name} (${peer.platform}, ID ${MmNet.hex(peer.deviceId).take(8)}) v$v")
        return MmSession(s, inp, true, keys, peer, peer.connId, v, cfg, tcpOnly, listener, log)
    }

    fun server(s: Socket, cfg: MmLinkConfig, code: String, connId: Int, listener: MmSessionListener, log: (String) -> Unit): MmSession {
        val o = s.getOutputStream(); val inp = DataInputStream(s.getInputStream())
        val peer = MmHello.decode(expect(inp, MmLink.T_HELLO))
        val my = MmHello(MmLink.MIN_VERSION, MmLink.VERSION, cfg.deviceId, cfg.name, cfg.platform, MmCrypto.random(16), connId, true)
        val v = MmHello.negotiate(peer, my)
        if (v < 0) { runCatching { send(o, MmWire.error(MmLink.E_VERSION, "Incompatible version")) }; throw MmLinkException(MmLink.E_VERSION, "incompatible versions: peer ${peer.minVer}–${peer.maxVer}") }
        send(o, MmWire.frame(MmLink.T_HELLO, my.encode()))
        val sp = Spake2(false, peer.deviceId, my.deviceId, MmCrypto.pairingW(code))
        val pa = expect(inp, MmLink.T_PAKE)
        send(o, MmWire.frame(MmLink.T_PAKE, sp.myMsg))
        val r = sp.finish(pa, AAD)
        val ca = expect(inp, MmLink.T_CONFIRM)
        if (!MmCrypto.ctEquals(ca, r.peerConfirm)) { runCatching { send(o, MmWire.error(MmLink.E_BAD_CODE, "Wrong pairing code")) }; throw MmLinkException(MmLink.E_BAD_CODE, "wrong pairing code") }
        send(o, MmWire.frame(MmLink.T_CONFIRM, r.myConfirm))
        val keys = MmKeys.derive(r.ke, peer.nonce, my.nonce, isClient = false)
        log("handshake succeeded ${s.inetAddress.hostAddress} → local ${s.localAddress.hostAddress} peer=${peer.name} (${peer.platform}, ID ${MmNet.hex(peer.deviceId).take(8)}) v$v")
        return MmSession(s, inp, false, keys, peer, connId, v, cfg, false, listener, log)
    }
}

/** Client: connect to the listener */
object MmLinkClient {
    /**
     * Connect + handshake. [tcpOnly] = audio also runs over TCP when USB (adb reverse forwards TCP only).
     * Throws on failure: protocol errors are MmLinkException (code distinguishes version / pairing code / busy / protocol), network errors are MmConnectFail (kind per MmNet.F_*, message in plain language).
     * [timeoutMs] TCP connect timeout; [handshakeTimeoutMs] timeout for waiting on the peer's handshake reply after connecting (the first packet over a tunnel / relay may take seconds).
     */
    fun connect(host: String, port: Int, cfg: MmLinkConfig, code: String, tcpOnly: Boolean, listener: MmSessionListener, log: (String) -> Unit = {}, timeoutMs: Int = 3000,
                handshakeTimeoutMs: Int = 8000): MmSession {
        val s = Socket()
        var stage = 0
        try {
            s.tcpNoDelay = true
            val route = runCatching { TsBridge.current.takeIf { it.enabled }?.route(host, port) }.getOrNull()
            if (route != null) log("via the Tailscale plugin proxy: TCP ${route.tcpHost}:${route.tcpPort}" + (route.udpHost?.let { ", UDP $it:${route.udpPort}" } ?: ", UDP not forwarded (audio over TCP)"))
            val addr = if (route != null) InetSocketAddress(route.tcpHost, route.tcpPort) else InetSocketAddress(host, port)
            if (addr.isUnresolved) throw java.net.UnknownHostException(host)
            s.connect(addr, timeoutMs)
            stage = 1
            log("TCP connected to ${addr.address.hostAddress}:$port (local ${s.localAddress.hostAddress}); starting the handshake")
            s.soTimeout = handshakeTimeoutMs
            val noUdp = tcpOnly || (route != null && route.udpHost == null)
            val ses = MmHandshake.client(s, cfg, code, noUdp, listener, log)
            val u = if (noUdp) null else DatagramSocket().also { runCatching { it.sendBufferSize = 256 * 1024; it.receiveBufferSize = 256 * 1024 } }
            ses.start(u, if (route?.udpHost != null) InetSocketAddress(route.udpHost, route.udpPort) else InetSocketAddress(s.inetAddress, port))
            return ses
        } catch (t: Throwable) {
            runCatching { s.close() }
            if (t is MmLinkException) { log("connection to $host:$port failed (protocol, error code ${t.code}): ${t.message}"); throw t }
            val kind = classify(t, stage)
            val msg = MmNet.failText(kind, host, port).let { if (kind == MmNet.F_OTHER) "$it：${t.message ?: t.javaClass.simpleName}" else it }
            log("connection to $host:$port failed (${if (stage == 0) "TCP connect" else "handshake"} stage, ${t.javaClass.simpleName}: ${t.message}) → $msg")
            throw MmConnectFail(kind, stage, msg, t)
        }
    }

    /** Classify java.net exceptions into MmNet.F_* ([stage] 0 = TCP connect, 1 = handshake) */
    fun classify(t: Throwable, stage: Int): Int {
        val m = (t.message ?: "").lowercase()
        return when {
            t is MmConnectFail -> t.kind
            stage == 1 && t is SocketTimeoutException -> MmNet.F_HS_TIMEOUT
            stage == 1 && (t is java.io.EOFException || t is java.net.SocketException) -> MmNet.F_CLOSED
            t is SocketTimeoutException || "timed out" in m || "etimedout" in m -> MmNet.F_TIMEOUT
            t is java.net.ConnectException && ("refused" in m || "econnrefused" in m) -> MmNet.F_REFUSED
            t is java.net.NoRouteToHostException || t is java.net.UnknownHostException || "unreachable" in m || "no route" in m || "enetunreach" in m || "ehostunreach" in m -> MmNet.F_UNREACHABLE
            t is java.net.ConnectException -> MmNet.F_REFUSED
            stage == 1 -> MmNet.F_CLOSED
            else -> MmNet.F_OTHER
        }
    }
}

/**
 * Server: listens on the same port number for TCP/UDP. Five consecutive wrong pairing codes lock for 60 seconds (limiting online code guessing).
 * Session count (revision 2, B9a): when [maxSessions] returns 1 (the default) behaviour is line-for-line identical to before - one session at a time, a new connection takes over the old one (reason "taken over by a new connection");
 * when it returns N > 1: an old session from the same device ID is closed first ("same device reconnected") before joining; different devices coexist up to N; when full, a new connection sends BYE right after the handshake
 * "receiver full (at most N devices)" and disconnects, **without kicking those already in use** (an old phone seeing "peer disconnected" -> prompts that the peer stopped receiving and does not auto-reconnect).
 * [maxSessions] is a lambda: the upper layer can change the setting without reopening the port, effective from the next new connection.
 */
class MmLinkServer(
    private val port: Int,
    private val cfg: MmLinkConfig,
    private val code: () -> String,
    private val listenerFor: () -> MmSessionListener,
    private val onSession: (MmSession) -> Unit,
    private val log: (String) -> Unit = {},
    private val maxSessions: () -> Int = { 1 },
) {
    @Volatile var running = false; private set
    /** The most recently joined session (the only one in single-session mode) */
    @Volatile var current: MmSession? = null; private set
    /** Revision 2 (B9a): all live sessions (in join order) */
    fun sessions(): List<MmSession> = synchronized(live) { live.filter { !it.closed } }
    private val live = ArrayList<MmSession>()
    private var ss: ServerSocket? = null
    private var us: DatagramSocket? = null
    private val byConn = ConcurrentHashMap<Int, MmSession>()
    private val rnd = java.security.SecureRandom()
    private var badCount = 0
    private var lockUntil = 0L
    /** Unit-test hook: drop all received UDP (simulating a tunnel / firewall that does not pass UDP) */
    @Volatile internal var testDropUdp = false
    val boundPort get() = ss?.localPort ?: port

    /** Listen on 0.0.0.0 (dual-stack IPv4 + IPv6, all interfaces: Wi-Fi, hotspot, USB, VPN / EasyTier / Tailscale / ZeroTier virtual interfaces) */
    fun start() {
        val s = ServerSocket(); s.reuseAddress = true; s.bind(InetSocketAddress(port)); ss = s
        val u = try { DatagramSocket(null as SocketAddress?).also { it.reuseAddress = true; it.bind(InetSocketAddress(s.localPort)); runCatching { it.receiveBufferSize = 256 * 1024; it.sendBufferSize = 256 * 1024 } } }
            catch (t: Throwable) { runCatching { s.close() }; throw t }
        us = u; running = true
        runCatching { TsBridge.current.takeIf { it.enabled }?.let { if (it.expose(s.localPort)) log("Tailscale plugin: port ${s.localPort} exposed to the tailnet") } }
        Thread({ acceptLoop(s) }, "mml-accept").apply { isDaemon = true }.start()
        Thread({ udpLoop(u) }, "mml-sudp").apply { isDaemon = true }.start()
        log("listening on TCP/UDP ${s.localPort} (all interfaces), local addresses: ${MmNet.localAddrs().joinToString { "${it.ip} (${it.iface}${if (it.vpn.isNotEmpty()) " " + it.vpn else ""})" }.ifEmpty { "none" }}")
    }

    fun stop() {
        running = false
        runCatching { TsBridge.current.takeIf { it.enabled }?.unexpose(boundPort) }
        current?.close("Receiver closed"); current = null
        synchronized(live) { live.toList().also { live.clear() } }.forEach { it.close("Receiver closed") }
        runCatching { ss?.close() }; runCatching { us?.close() }
        byConn.clear()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val c = try { s.accept() } catch (t: Throwable) { if (running) log("accept failed: ${t.message}"); break }
            Thread({ handle(c) }, "mml-hs").apply { isDaemon = true }.start()
        }
    }

    private fun handle(c: Socket) {
        try {
            c.tcpNoDelay = true; c.soTimeout = 10_000
            if (nowMs() < lockUntil) { runCatching { c.getOutputStream().write(MmWire.error(MmLink.E_BUSY, "Too many wrong pairing codes; try again in 1 minute")) }; c.close(); return }
            var cid: Int; do { cid = rnd.nextInt() } while (cid == 0 || byConn.containsKey(cid))
            val ses = try { MmHandshake.server(c, cfg, code(), cid, listenerFor(), log) } catch (e: MmLinkException) {
                if (e.code == MmLink.E_BAD_CODE) synchronized(this) { if (++badCount >= 5) { lockUntil = nowMs() + 60_000; badCount = 0; log("wrong pairing code 5 times in a row; locked for 60 s") } }
                throw e
            }
            synchronized(this) { badCount = 0 }
            val max = runCatching { maxSessions() }.getOrDefault(1).coerceAtLeast(1)
            if (max == 1) {
                current?.let { log("new connection took over the old one ${it.peerName}"); it.close("Taken over by a new connection") }
            } else {
                val (same, full) = synchronized(live) {
                    live.removeAll { it.closed }
                    val same = live.filter { it.peerId == ses.peerId }
                    same to (live.size - same.size >= max)
                }
                if (full) {
                    log("receiver full (at most $max devices); rejecting ${ses.peerName} (ID ${ses.peerId.take(8)})")
                    ses.reject("Receiver full (at most $max devices)")
                    return
                }
                same.forEach { log("same device reconnected; replacing the old session ${it.peerName}"); it.close("Same device reconnected") }
            }
            synchronized(live) { live.removeAll { it.closed }; live.add(ses) }
            byConn[cid] = ses; current = ses
            ses.udp = us
            ses.start(null, null)
            onSession(ses)
            // Cleanup after the session ends
            Thread({ while (!ses.closed) try { Thread.sleep(500) } catch (_: InterruptedException) { break }; byConn.remove(cid); synchronized(live) { live.remove(ses) }
                if (current === ses) current = synchronized(live) { live.lastOrNull { !it.closed } } }, "mml-reap").apply { isDaemon = true }.start()
        } catch (t: Throwable) {
            // 12-09: the peer connected over TCP only and disconnected without a handshake (the PC side probing saved devices / TCP connectivity checks) -> a separate message, do not treat it as a handshake failure
            log(if (t is java.io.EOFException) "connection ${c.inetAddress.hostAddress} disconnected before the handshake (peer probing the port, normal)" else "connection ${c.inetAddress.hostAddress} handshake failed: ${t.message ?: t.javaClass.simpleName}")
            runCatching { c.close() }
        }
    }

    private fun udpLoop(u: DatagramSocket) {
        val buf = ByteArray(2048); val dp = DatagramPacket(buf, buf.size)
        while (running) {
            try {
                dp.setData(buf); u.receive(dp)
                if (testDropUdp) continue
                val h = MmWire.udpPeek(buf, dp.length) ?: continue
                val ses = byConn[h.second] ?: continue
                // 2.1.1-alpha.13: the source IP is no longer required to equal the TCP peer. EasyTier / Tailscale userspace and similar proxy TCP (the server sees the TCP source as this device or a gateway address),
                // while UDP keeps the original source; the old rule dropped all of those, showing as "UDP never comes up, TCP the whole way". Datagrams themselves carry connId + AES-GCM authentication + a replay window,
                // anything failing authentication is still dropped (rxRejected), and replies go to the most recent authenticated source address.
                ses.onDatagram(buf, dp.length, dp.socketAddress)
            } catch (t: Throwable) { if (running) log("UDP receive error: ${t.message}") }
        }
    }
}
