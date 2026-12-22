package com.taocrypt.micmask.link

import java.io.DataInputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/*
 * Link network layer (java.net only, no Android dependency, loopback-testable on the JVM).
 * Client = sender (phone -> MicYou PC app / another MicMask device), server = receiver (MicMask acting as the "PC endpoint").
 * Behaviour follows MicYou micyou-core/src/transport/tcp.rs, udp.rs and the Android AudioEngine.kt; see the header of MicYouWire.kt.
 */

private fun now() = System.currentTimeMillis()

/** Sender: connects to a MicYou-protocol receiver, sends 48k mono PCM16, one packet every 10 ms */
class MicYouClient(
    private val host: String,
    private val port: Int = MicYou.DEFAULT_PORT,
    /** true = pure TCP (for USB/adb reverse, audio also over TCP frames); false = TCP control + UDP audio (MicYou's default "both") */
    val tcpOnly: Boolean = false,
    private val log: (String) -> Unit = {},
) {
    @Volatile var closed = false; private set
    @Volatile var closeReason = ""; private set
    @Volatile var rttMs = -1; private set
    /** Statistics sent by the receiver every second (both the MicYou desktop app and a MicMask receiver send them); null if none received yet */
    @Volatile var peerStats: StatsMsg? = null; private set
    @Volatile var lastRxMs = 0L; private set
    @Volatile var sentPackets = 0L; private set
    @Volatile var sentBytes = 0L; private set
    @Volatile var sendErrors = 0L; private set
    val sessionId: Long = (java.security.SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)

    private var sock: Socket? = null
    private var out: OutputStream? = null
    private var udp: DatagramSocket? = null
    private var udpAddr: InetSocketAddress? = null
    private var seq = 0
    private var lastPingMs = 0L
    private val pend = ShortArray(MicYou.FRAME)
    private var pendN = 0
    private val wLock = Any()

    /** Connect + handshake + connect; throws on failure (the caller shows the reason) */
    fun open(timeoutMs: Int = 3000) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), timeoutMs)
        s.soTimeout = 5000
        sock = s
        val o = s.getOutputStream(); out = o
        val inp = DataInputStream(s.getInputStream())
        o.write(MicYou.HANDSHAKE_CLIENT.toByteArray(Charsets.US_ASCII)); o.flush()
        val hs = ByteArray(MicYou.HANDSHAKE_SERVER.length)
        inp.readFully(hs)
        if (String(hs, Charsets.US_ASCII) != MicYou.HANDSHAKE_SERVER) { runCatching { s.close() }; throw IllegalStateException("handshake failed: peer is not speaking the MicYou protocol") }
        writeFrame(MicYouCodec.connect(sessionId, "android", if (tcpOnly) "tcp" else "both"))
        if (!tcpOnly) {
            udp = DatagramSocket().also { runCatching { it.sendBufferSize = 256 * 1024 } }
            udpAddr = InetSocketAddress(s.inetAddress, port + MicYou.UDP_PORT_OFFSET)
        }
        lastRxMs = now()
        Thread({ readLoop(inp) }, "link-tx-rd").apply { isDaemon = true }.start()
        log("handshake succeeded ${s.inetAddress.hostAddress}:$port ${if (tcpOnly) "TCP only" else "TCP+UDP"} session=$sessionId")
    }

    private fun readLoop(inp: DataInputStream) {
        val h = ByteArray(8)
        try {
            while (!closed) {
                try { inp.readFully(h) } catch (e: SocketTimeoutException) { if (now() - lastRxMs > HEARTBEAT_MS) throw IllegalStateException("heartbeat timeout"); continue }
                val n = MicYouCodec.tcpHeaderLen(h)
                val p = ByteArray(n); inp.readFully(p)
                lastRxMs = now()
                val w = MicYouCodec.decode(p)
                w.ping?.let { writeFrame(MicYouCodec.pong(it)) }
                w.pong?.let { val r = (now() - it).toInt(); if (r >= 0) rttMs = r }
                w.stats?.let { peerStats = it }
            }
        } catch (t: Throwable) { close(if (closed) closeReason else "Connection dropped: ${t.message ?: t.javaClass.simpleName}") }
    }

    private fun writeFrame(payload: ByteArray) {
        val f = MicYouCodec.tcpFrame(payload)
        synchronized(wLock) { val o = out ?: throw IllegalStateException("not connected"); o.write(f); o.flush() }
    }

    /** Append PCM (any length); send one packet when 10 ms is filled; also sends ping roughly every second and checks the heartbeat */
    fun send(s: ShortArray, off: Int = 0, len: Int = s.size) {
        if (closed) return
        var i = off; val end = off + len
        while (i < end) {
            val k = minOf(MicYou.FRAME - pendN, end - i)
            System.arraycopy(s, i, pend, pendN, k); pendN += k; i += k
            if (pendN == MicYou.FRAME) { sendFrame(pend); pendN = 0 }
        }
        val t = now()
        if (t - lastPingMs >= 1000) { lastPingMs = t; runCatching { writeFrame(MicYouCodec.ping(t)) }.onFailure { close("Failed to send ping: ${it.message}") } }
        if (t - lastRxMs > HEARTBEAT_MS) close("Heartbeat timeout (${HEARTBEAT_MS / 1000} s without a message from the peer)")
    }

    private fun sendFrame(f: ShortArray) {
        val payload = MicYouCodec.audioPcm16(seq, f, 0, f.size, sessionId, now())
        seq = if (seq == Int.MAX_VALUE) 0 else seq + 1
        try {
            if (tcpOnly) writeFrame(payload)
            else { val d = MicYouCodec.udpDatagram(payload); udp!!.send(DatagramPacket(d, d.size, udpAddr)) }
            sentPackets++; sentBytes += payload.size + 8; sendErrors = 0
        } catch (t: Throwable) {
            // Same circuit breaker as the MicYou Android app: disconnect after too many consecutive failures
            if (++sendErrors >= 50) close("Consecutive send failures: ${t.message}")
        }
    }

    fun close(reason: String = "Stopped") {
        if (closed) return
        closeReason = reason; closed = true
        runCatching { sock?.close() }; runCatching { udp?.close() }
        log("closed: $reason")
    }

    companion object { const val HEARTBEAT_MS = 5000L }
}

/**
 * Receiver: minimal MicYou-protocol server (TCP 8554 handshake + control, UDP 8555 audio). Serves only one sender at a time; a new connection takes over from the old one (same as the MicYou desktop app).
 * Decodes PCM only; Opus packets are counted and discarded ([opusPackets]).
 */
class MicYouServer(
    private val port: Int = MicYou.DEFAULT_PORT,
    /** PCM already reordered by sequence number and converted to 48k mono (called back on the UDP/TCP read thread; do not block long inside the callback) */
    private val onPcm: (ShortArray) -> Unit,
    /** Connection state change: peer=null means disconnected */
    private val onPeer: (peer: String?, reason: String) -> Unit,
    private val log: (String) -> Unit = {},
    /** "Receive buffer ms" sent back to the sender (for latency estimation), provided by the upper layer */
    private val bufMs: () -> Int = { 0 },
) {
    @Volatile var running = false; private set
    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    @Volatile private var cur: Conn? = null
    private val reorder = SeqReorder<ShortArray>()
    private val jitter = JitterMeter()
    private val rxLock = Any()

    @Volatile var packets = 0L; private set
    @Volatile var bytes = 0L; private set
    @Volatile var opusPackets = 0L; private set
    @Volatile var rejected = 0L; private set
    @Volatile var lastAudioMs = 0L; private set
    val lost get() = reorder.lost
    val late get() = reorder.late
    val reordered get() = reorder.reordered
    val jitterMs get() = jitter.jitterMs
    val rttMs get() = cur?.rttMs ?: -1
    val peer get() = cur?.peerIp?.hostAddress
    val transport get() = cur?.transport ?: ""

    private inner class Conn(val s: Socket, val peerIp: InetAddress, val sessionId: Long, val bound: Boolean, val transport: String) {
        @Volatile var alive = true
        @Volatile var rttMs = -1
        @Volatile var boundSession = sessionId
        @Volatile var isBound = bound
        val out: OutputStream = s.getOutputStream()
        fun write(p: ByteArray) { val f = MicYouCodec.tcpFrame(p); synchronized(this) { out.write(f); out.flush() } }
        fun close() { alive = false; runCatching { s.close() } }
    }

    /** Bind the port and start listening; throws on failure such as the port already being in use */
    fun start() {
        val ss = ServerSocket(); ss.reuseAddress = true; ss.bind(InetSocketAddress(port)); server = ss
        if (ss.localPort != port) { runCatching { ss.close() }; throw IllegalStateException("TCP port $port bind error") }
        // Note: do not write port directly inside DatagramSocket.apply {} (it resolves to DatagramSocket.getPort() = -1)
        val udpPort = port + MicYou.UDP_PORT_OFFSET
        val us = try { DatagramSocket(null as java.net.SocketAddress?).also { it.reuseAddress = true; it.bind(InetSocketAddress(udpPort)); runCatching { it.receiveBufferSize = 256 * 1024 } } }
            catch (t: Throwable) { runCatching { ss.close() }; throw t }
        udp = us
        running = true
        Thread({ acceptLoop(ss) }, "link-rx-accept").apply { isDaemon = true }.start()
        Thread({ udpLoop(us) }, "link-rx-udp").apply { isDaemon = true }.start()
        log("listening on TCP $port / UDP ${port + MicYou.UDP_PORT_OFFSET}")
    }

    fun stop() {
        running = false
        cur?.close(); cur = null
        runCatching { server?.close() }; runCatching { udp?.close() }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s = try { ss.accept() } catch (t: Throwable) { if (running) log("accept failed: ${t.message}"); break }
            Thread({ handle(s) }, "link-rx-conn").apply { isDaemon = true }.start()
        }
    }

    private fun handle(s: Socket) {
        val ip = s.inetAddress
        try {
            s.tcpNoDelay = true
            s.soTimeout = 5000
            val inp = DataInputStream(s.getInputStream())
            val hs = ByteArray(MicYou.HANDSHAKE_CLIENT.length)
            inp.readFully(hs)
            if (String(hs, Charsets.US_ASCII) != MicYou.HANDSHAKE_CLIENT) { log("rejected ${ip.hostAddress}: bad handshake string"); s.close(); return }
            s.getOutputStream().apply { write(MicYou.HANDSHAKE_SERVER.toByteArray(Charsets.US_ASCII)); flush() }
            s.soTimeout = 10_000
            val h = ByteArray(8)
            inp.readFully(h)
            val first = ByteArray(MicYouCodec.tcpHeaderLen(h)); inp.readFully(first)
            val w = MicYouCodec.decode(first)
            val c = w.connect
            val conn = Conn(s, ip, c?.sessionId ?: 0L, c != null, c?.transport?.lowercase() ?: "")
            // New connection takes over from the old one
            synchronized(rxLock) {
                cur?.let { log("new connection took over the old one ${it.peerIp.hostAddress}"); it.close() }
                cur = conn
                reorder.reset(); jitter.reset()
            }
            log("handshake succeeded ${ip.hostAddress} platform=${c?.platform?.ifEmpty { "?" } ?: "old version"} transport=${conn.transport.ifEmpty { "both" }} session=${conn.sessionId}")
            onPeer(ip.hostAddress, "")
            handleMsg(conn, w)
            val pinger = Thread({
                var tick = 0
                while (conn.alive && running) {
                    try { Thread.sleep(500) } catch (_: InterruptedException) { break }
                    runCatching {
                        conn.write(MicYouCodec.ping(now()))
                        if (++tick % 2 == 0) {
                            val total = packets + lost
                            val loss = if (total > 0) lost.toFloat() / total else 0f
                            conn.write(MicYouCodec.stats(conn.rttMs.coerceAtLeast(0), jitter.jitterMs, loss, bufMs() + conn.rttMs.coerceAtLeast(0) / 2))
                        }
                    }.onFailure { conn.close() }
                }
            }, "link-rx-ping").apply { isDaemon = true }
            pinger.start()
            while (conn.alive && running) {
                inp.readFully(h)
                val p = ByteArray(MicYouCodec.tcpHeaderLen(h)); inp.readFully(p)
                handleMsg(conn, MicYouCodec.decode(p))
            }
        } catch (t: Throwable) {
            if (running && cur?.s === s) log("connection ${ip.hostAddress} ended: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { s.close() }
            var was = false
            synchronized(rxLock) { if (cur?.s === s) { cur = null; was = true } }
            if (was) onPeer(null, if (running) "Sender disconnected" else "Stopped")
        }
    }

    private fun handleMsg(c: Conn, w: Wrapper) {
        w.ping?.let { runCatching { c.write(MicYouCodec.pong(it)) } }
        w.pong?.let { val r = (now() - it).toInt(); if (r >= 0) c.rttMs = r }
        w.audio?.let { onAudio(c, c.peerIp, it, true) }
    }

    private fun udpLoop(us: DatagramSocket) {
        val buf = ByteArray(65535)
        val dp = DatagramPacket(buf, buf.size)
        while (running) {
            try {
                dp.setData(buf)
                us.receive(dp)
                val r = MicYouCodec.udpPayload(buf, dp.length) ?: continue
                val w = runCatching { MicYouCodec.decode(buf, r[0], r[1]) }.getOrNull() ?: continue
                val a = w.audio ?: continue
                val c = cur ?: continue
                onAudio(c, dp.address, a, false)
            } catch (t: Throwable) { if (running) log("UDP receive error: ${t.message}") }
        }
    }

    /** Session validation, same as MicYou udp.rs try_accept_audio_packet: the source IP must be the TCP peer; with connect(), bound by sessionId; old clients are bound by the sessionId of the first few packets */
    private fun onAudio(c: Conn, from: InetAddress, a: AudioPkt, viaTcp: Boolean) {
        if (!MicYouCodec.valid(a)) { rejected++; return }
        if (!viaTcp && from != c.peerIp) { rejected++; return }
        if (c.isBound) { if (a.sessionId != c.boundSession) { rejected++; return } }
        else { if (a.seq !in 0..4) { rejected++; return }; c.boundSession = a.sessionId; c.isBound = true }
        if (a.isFec) return
        synchronized(rxLock) {
            if (cur !== c) return
            packets++; bytes += a.buffer.size
            val t = now(); lastAudioMs = t
            if (a.codec != MicYou.CODEC_PCM) { opusPackets++; return }
            val pcm = MicYouCodec.toMono48k(a) ?: run { rejected++; return }
            jitter.observe(t, a.timestamp, pcm.size * 1000 / MicYou.SR)
            reorder.push(a.seq, pcm, onPcm)
        }
    }
}
