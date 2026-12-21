package com.taocrypt.micmask.link

/*
 * Link: codec for the MicYou LAN protocol (pure Kotlin, no Android dependency, testable standalone with kotlinc).
 *
 * Protocol source: reimplemented from the public source of MicYou (https://github.com/MicYou-Dev/MicYou, Copyright (C) 2026 LanRhyme,
 * GPL-3.0-or-later + MicYou Plugin Exception 1.0), without copying its code:
 *   tauri-app/crates/micyou-protocol/proto/network.proto (messages and field numbers), micyou-protocol/src/lib.rs (magic numbers, handshake strings, mDNS types),
 *   micyou-core/src/transport/{tcp,udp,session}.rs (frame format, length limits, session validation, heartbeat timeout),
 *   composeApp/.../network/Protocol.kt, audio/AudioEngine.kt (Android sender handshake and packet sending).
 * See NOTICE.md for details.
 *
 * Wire format:
 *   TCP (default 8554): the client sends ASCII "MicYouCheck1" -> the server replies "MicYouCheck2"; afterwards every message = int32 BE 0x4D696359("MicY") | int32 BE length | Protobuf MessageWrapper.
 *   UDP (TCP port + 1): each datagram = int32 BE 0x4D696355("MicU") | int32 BE length | Protobuf MessageWrapper{audioPacket}.
 */
object MicYou {
    const val HANDSHAKE_CLIENT = "MicYouCheck1"
    const val HANDSHAKE_SERVER = "MicYouCheck2"
    const val PACKET_MAGIC = 0x4D696359
    const val UDP_PACKET_MAGIC = 0x4D696355
    const val DEFAULT_PORT = 8554
    const val UDP_PORT_OFFSET = 1
    const val MDNS_TYPE = "_micyou._tcp"
    const val MAX_CONTROL_PAYLOAD = 1024 * 1024
    const val UDP_MAX_DATAGRAM = 1472
    const val MAX_AUDIO_BUFFER = 64 * 1024
    const val CODEC_PCM = 0
    const val CODEC_OPUS = 1
    /** android.media.AudioFormat.ENCODING_PCM_16BIT / 8BIT / FLOAT / 24BIT_PACKED */
    const val FMT_PCM16 = 2
    const val FMT_PCM8 = 3
    const val FMT_FLOAT = 4
    const val FMT_PCM24 = 6
    const val SR = 48000
    /** 10 ms @ 48 kHz mono = 960 bytes, plus protobuf and the 8-byte header about 1000 bytes < 1472, so no fragmentation */
    const val FRAME = 480
}

class AudioPkt(
    val seq: Int,
    val buffer: ByteArray,
    val sampleRate: Int,
    val channels: Int,
    val format: Int,
    val codec: Int,
    val timestamp: Long,
    val sessionId: Long,
    /** Non-empty fecBuffer = XOR parity packet (MicYou's FEC, group size 12); this implementation neither sends it nor uses it for recovery; received ones are dropped */
    val isFec: Boolean,
)

class ConnectMsg(val sessionId: Long, val platform: String, val transport: String)
class StatsMsg(val rttMs: Int, val jitterMs: Float, val packetLoss: Float, val latencyMs: Int)

/** Fields of MessageWrapper this implementation cares about; the rest (mute=3, pluginMessage=7) are skipped while decoding */
class Wrapper(
    val audio: AudioPkt? = null,
    val connect: ConnectMsg? = null,
    val ping: Long? = null,
    val pong: Long? = null,
    val stats: StatsMsg? = null,
    val hasMute: Boolean = false,
)

/** Minimal protobuf (proto3) writer: default values (0 / empty) are not written, consistent with prost / kotlinx-serialization-protobuf */
class PbOut {
    private var b = ByteArray(64)
    var size = 0; private set
    private fun ensure(n: Int) { if (size + n > b.size) b = b.copyOf(maxOf(b.size * 2, size + n)) }
    fun raw(x: Int) { ensure(1); b[size++] = x.toByte() }
    fun varint(v0: Long) { var v = v0; ensure(10); while (true) { if (v and 0x7fL.inv() == 0L) { b[size++] = v.toByte(); return }; b[size++] = ((v and 0x7f) or 0x80).toByte(); v = v ushr 7 } }
    private fun tag(f: Int, wt: Int) = varint(((f shl 3) or wt).toLong())
    /** int32: negative values are written as 10 bytes with 64-bit sign extension (proto3 spec) */
    fun int32(f: Int, v: Int) { if (v != 0) { tag(f, 0); varint(v.toLong()) } }
    fun int64(f: Int, v: Long) { if (v != 0L) { tag(f, 0); varint(v) } }
    fun float(f: Int, v: Float) { if (v != 0f) { tag(f, 5); val x = java.lang.Float.floatToIntBits(v); ensure(4); for (i in 0 until 4) b[size++] = (x ushr (8 * i)).toByte() } }
    fun bytes(f: Int, v: ByteArray, off: Int = 0, len: Int = v.size) { if (len > 0) { tag(f, 2); varint(len.toLong()); ensure(len); System.arraycopy(v, off, b, size, len); size += len } }
    fun string(f: Int, v: String) = bytes(f, v.toByteArray(Charsets.UTF_8))
    /** Nested message: presence means "present" in proto3, so even an empty message is written (length 0) */
    fun msg(f: Int, m: PbOut) { tag(f, 2); varint(m.size.toLong()); ensure(m.size); System.arraycopy(m.b, 0, b, size, m.size); size += m.size }
    fun toBytes(): ByteArray = b.copyOf(size)
}

class PbFormatException(msg: String) : Exception(msg)

/** Minimal protobuf reader: invokes the callback per field number, unknown fields are skipped by wire type */
class PbIn(private val b: ByteArray, private var p: Int = 0, private val end: Int = b.size) {
    fun more() = p < end
    fun varint(): Long {
        var r = 0L; var s = 0
        while (true) {
            if (p >= end) throw PbFormatException("truncated varint")
            val x = b[p++].toInt() and 0xff
            r = r or ((x and 0x7f).toLong() shl s)
            if (x and 0x80 == 0) return r
            s += 7; if (s > 63) throw PbFormatException("varint too long")
        }
    }
    fun fixed32(): Int { if (p + 4 > end) throw PbFormatException("truncated fixed32"); var x = 0; for (i in 0 until 4) x = x or ((b[p++].toInt() and 0xff) shl (8 * i)); return x }
    fun lenDelim(): PbIn { val n = varint(); if (n < 0 || p + n > end) throw PbFormatException("length out of bounds"); val s = PbIn(b, p, (p + n).toInt()); p += n.toInt(); return s }
    fun bytes(): ByteArray { val n = varint(); if (n < 0 || p + n > end) throw PbFormatException("length out of bounds"); val r = b.copyOfRange(p, (p + n).toInt()); p += n.toInt(); return r }
    fun skip(wt: Int) {
        when (wt) {
            0 -> varint()
            1 -> { if (p + 8 > end) throw PbFormatException("truncated fixed64"); p += 8 }
            2 -> lenDelim()
            5 -> fixed32()
            else -> throw PbFormatException("unsupported wire type $wt")
        }
    }
    inline fun fields(on: (Int, Int) -> Boolean) {
        while (more()) {
            val t = varint().toInt()
            val f = t ushr 3; val wt = t and 7
            if (f == 0) throw PbFormatException("field number 0")
            if (!on(f, wt)) skip(wt)
        }
    }
}

object MicYouCodec {
    // ---------------------------------------------------------------- Encoding

    fun audio(seq: Int, pcm: ByteArray, off: Int, len: Int, sessionId: Long, timestamp: Long,
              sampleRate: Int = MicYou.SR, channels: Int = 1, format: Int = MicYou.FMT_PCM16, codec: Int = MicYou.CODEC_PCM): ByteArray {
        val ap = PbOut().apply { bytes(1, pcm, off, len); int32(2, sampleRate); int32(3, channels); int32(4, format); int32(5, codec) }
        val ord = PbOut().apply { int32(1, seq); msg(2, ap); int64(3, timestamp); int64(6, sessionId) }
        return PbOut().apply { msg(1, ord) }.toBytes()
    }

    /** s16 mono samples -> little-endian bytes, encoded into an audio packet */
    fun audioPcm16(seq: Int, s: ShortArray, off: Int, n: Int, sessionId: Long, timestamp: Long): ByteArray {
        val bytes = ByteArray(n * 2)
        for (i in 0 until n) { val v = s[off + i].toInt(); bytes[2 * i] = v.toByte(); bytes[2 * i + 1] = (v shr 8).toByte() }
        return audio(seq, bytes, 0, bytes.size, sessionId, timestamp)
    }

    fun connect(sessionId: Long, platform: String, transport: String): ByteArray {
        val c = PbOut().apply { int64(1, sessionId); string(2, platform); string(3, transport) }
        return PbOut().apply { msg(2, c) }.toBytes()
    }

    fun ping(ts: Long): ByteArray = PbOut().apply { msg(5, PbOut().apply { int64(1, ts) }) }.toBytes()
    fun pong(ts: Long): ByteArray = PbOut().apply { msg(6, PbOut().apply { int64(1, ts) }) }.toBytes()
    fun stats(rttMs: Int, jitterMs: Float, packetLoss: Float, latencyMs: Int): ByteArray =
        PbOut().apply { msg(8, PbOut().apply { int32(1, rttMs); float(2, jitterMs); float(3, packetLoss); int32(4, latencyMs) }) }.toBytes()

    // ---------------------------------------------------------------- Frames

    private fun be32(b: ByteArray, o: Int, v: Int) { b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte() }
    fun rdBe32(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)

    fun tcpFrame(payload: ByteArray): ByteArray = ByteArray(8 + payload.size).also { be32(it, 0, MicYou.PACKET_MAGIC); be32(it, 4, payload.size); System.arraycopy(payload, 0, it, 8, payload.size) }
    fun udpDatagram(payload: ByteArray): ByteArray = ByteArray(8 + payload.size).also { be32(it, 0, MicYou.UDP_PACKET_MAGIC); be32(it, 4, payload.size); System.arraycopy(payload, 0, it, 8, payload.size) }

    /** TCP frame header -> payload length; throws on bad magic/length (same as the desktop parse_frame_header: negative values and values over 1 MiB are rejected) */
    fun tcpHeaderLen(h: ByteArray): Int {
        if (rdBe32(h, 0) != MicYou.PACKET_MAGIC) throw PbFormatException("bad TCP frame magic")
        val n = rdBe32(h, 4)
        if (n < 0 || n > MicYou.MAX_CONTROL_PAYLOAD) throw PbFormatException("invalid TCP frame length: $n")
        return n
    }

    /** UDP datagram -> payload range [off, off+len); returns null when invalid (same as the desktop parse_datagram, trailing extra bytes allowed) */
    fun udpPayload(d: ByteArray, len: Int): IntArray? {
        if (len < 8 || rdBe32(d, 0) != MicYou.UDP_PACKET_MAGIC) return null
        val n = rdBe32(d, 4)
        if (n < 0 || n > MicYou.MAX_AUDIO_BUFFER || 8 + n > len) return null
        return intArrayOf(8, n)
    }

    // ---------------------------------------------------------------- Decoding

    fun decode(b: ByteArray, off: Int = 0, len: Int = b.size - off): Wrapper {
        var audio: AudioPkt? = null; var connect: ConnectMsg? = null; var ping: Long? = null; var pong: Long? = null; var stats: StatsMsg? = null; var mute = false
        val p = PbIn(b, off, off + len)
        p.fields { f, wt ->
            if (wt != 2) false
            else when (f) {
                1 -> { audio = decodeOrdered(p.lenDelim()); true }
                2 -> { connect = decodeConnect(p.lenDelim()); true }
                3 -> { p.lenDelim(); mute = true; true }
                5 -> { ping = decodeTs(p.lenDelim()); true }
                6 -> { pong = decodeTs(p.lenDelim()); true }
                8 -> { stats = decodeStats(p.lenDelim()); true }
                else -> false
            }
        }
        return Wrapper(audio, connect, ping, pong, stats, mute)
    }

    private fun decodeTs(p: PbIn): Long { var t = 0L; p.fields { f, wt -> if (f == 1 && wt == 0) { t = p.varint(); true } else false }; return t }

    private fun decodeConnect(p: PbIn): ConnectMsg {
        var sid = 0L; var plat = ""; var tr = ""
        p.fields { f, wt -> when {
            f == 1 && wt == 0 -> { sid = p.varint(); true }
            f == 2 && wt == 2 -> { plat = String(p.bytes(), Charsets.UTF_8); true }
            f == 3 && wt == 2 -> { tr = String(p.bytes(), Charsets.UTF_8); true }
            else -> false } }
        return ConnectMsg(sid, plat, tr)
    }

    private fun decodeStats(p: PbIn): StatsMsg {
        var rtt = 0; var jit = 0f; var loss = 0f; var lat = 0
        p.fields { f, wt -> when {
            f == 1 && wt == 0 -> { rtt = p.varint().toInt(); true }
            f == 2 && wt == 5 -> { jit = java.lang.Float.intBitsToFloat(p.fixed32()); true }
            f == 3 && wt == 5 -> { loss = java.lang.Float.intBitsToFloat(p.fixed32()); true }
            f == 4 && wt == 0 -> { lat = p.varint().toInt(); true }
            else -> false } }
        return StatsMsg(rtt, jit, loss, lat)
    }

    private fun decodeOrdered(p: PbIn): AudioPkt {
        var seq = 0; var ts = 0L; var sid = 0L; var fec = false
        var buf = ByteArray(0); var sr = 0; var ch = 0; var fmt = 0; var codec = 0
        p.fields { f, wt -> when {
            f == 1 && wt == 0 -> { seq = p.varint().toInt(); true }
            f == 2 && wt == 2 -> {
                val a = p.lenDelim()
                a.fields { g, w2 -> when {
                    g == 1 && w2 == 2 -> { buf = a.bytes(); true }
                    g == 2 && w2 == 0 -> { sr = a.varint().toInt(); true }
                    g == 3 && w2 == 0 -> { ch = a.varint().toInt(); true }
                    g == 4 && w2 == 0 -> { fmt = a.varint().toInt(); true }
                    g == 5 && w2 == 0 -> { codec = a.varint().toInt(); true }
                    else -> false } }
                true
            }
            f == 3 && wt == 0 -> { ts = p.varint(); true }
            f == 4 && wt == 2 -> { fec = p.bytes().isNotEmpty(); true }
            f == 6 && wt == 0 -> { sid = p.varint(); true }
            else -> false } }
        return AudioPkt(seq, buf, sr, ch, fmt, codec, ts, sid, fec)
    }

    /** Same basic validation as the desktop validate_audio_packet: 1-2 channels, 8-192 kHz, non-empty buffer <= 64 KiB, PCM length frame-aligned */
    fun valid(a: AudioPkt): Boolean {
        if (a.channels !in 1..2 || a.sampleRate !in 8000..192000 || a.buffer.isEmpty() || a.buffer.size > MicYou.MAX_AUDIO_BUFFER) return false
        if (a.codec == MicYou.CODEC_OPUS) return true
        val bps = when (a.format) { MicYou.FMT_PCM16 -> 2; MicYou.FMT_PCM8 -> 1; MicYou.FMT_FLOAT -> 4; MicYou.FMT_PCM24 -> 3; else -> return false }
        return a.buffer.size % (bps * a.channels) == 0
    }

    // ---------------------------------------------------------------- PCM

    /** PCM (16/8/float/24-bit, mono/stereo, any sample rate) -> 48 kHz mono s16. Stereo is averaged; different sample rates use linear interpolation (per packet, enough for the MVP). Opus returns null */
    fun toMono48k(a: AudioPkt): ShortArray? {
        if (a.codec != MicYou.CODEC_PCM) return null
        val ch = a.channels.coerceAtLeast(1)
        val b = a.buffer
        val bps = when (a.format) { MicYou.FMT_PCM16 -> 2; MicYou.FMT_PCM8 -> 1; MicYou.FMT_FLOAT -> 4; MicYou.FMT_PCM24 -> 3; else -> return null }
        val frames = b.size / (bps * ch)
        // Common case (MicMask sender): 48 kHz mono 16-bit, copied directly, lossless
        if (a.format == MicYou.FMT_PCM16 && ch == 1 && a.sampleRate == MicYou.SR)
            return ShortArray(frames) { i -> ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort() }
        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var acc = 0f
            for (c in 0 until ch) {
                val o = (i * ch + c) * bps
                acc += when (a.format) {
                    MicYou.FMT_PCM16 -> ((b[o].toInt() and 0xff) or (b[o + 1].toInt() shl 8)).toShort() / 32768f
                    MicYou.FMT_PCM8 -> ((b[o].toInt() and 0xff) - 128) / 128f
                    MicYou.FMT_FLOAT -> java.lang.Float.intBitsToFloat((b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or (b[o + 3].toInt() shl 24)).let { if (it.isFinite()) it else 0f }
                    else -> ((b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or (b[o + 2].toInt() shl 16)) / 8388608f
                }
            }
            mono[i] = acc / ch
        }
        val out = if (a.sampleRate == MicYou.SR || frames == 0) mono else {
            val n = (frames.toLong() * MicYou.SR / a.sampleRate).toInt().coerceAtLeast(1)
            val step = a.sampleRate.toDouble() / MicYou.SR
            FloatArray(n) { j -> val x = j * step; val i0 = x.toInt().coerceAtMost(frames - 1); val i1 = minOf(i0 + 1, frames - 1); val t = (x - i0).toFloat(); mono[i0] * (1 - t) + mono[i1] * t }
        }
        return ShortArray(out.size) { (out[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
    }
}

/**
 * Receiver-side reordering by sequence number: consecutive packets are delivered immediately; out-of-order packets are buffered until [gapWait] packets past the gap have arrived, only then is the gap declared lost packet loss and skipped (same idea as the desktop jitter_buffer's "5 packets late", here 3 packets = 30 ms, latency first).
 * Packets earlier than the expected sequence number (late / duplicate) are dropped; a sudden large sequence jump (the peer restarted its counter) triggers resynchronisation.
 * Generic T: the MicYou-compatible path stores decoded PCM (ShortArray); MicMask Link stores encoded packets and, when skipping a gap, reports via onGap how many frames were lost and the first packet after the gap (Opus uses it for FEC/PLC).
 */
class SeqReorder<T>(private val gapWait: Int = 3, private val maxHold: Int = 64) {
    private val held = java.util.TreeMap<Int, T>()
    private var expected = 0
    private var maxSeen = 0
    private var init = false
    var received = 0L; private set
    var lost = 0L; private set
    var late = 0L; private set
    var reordered = 0L; private set
    var resyncs = 0L; private set

    fun reset() { held.clear(); init = false }

    fun push(seq: Int, item: T, out: (T) -> Unit, onGap: (lost: Int, next: T) -> Unit = { _, _ -> }) {
        received++
        if (!init) { expected = seq; maxSeen = seq; init = true }
        if (seq < expected) {
            // The peer restarted its counter (a new session starts from 0): if the difference is far off, treat it as a restart
            if (expected - seq > 1000) { resyncs++; held.clear(); expected = seq; maxSeen = seq } else { late++; return }
        }
        if (seq > expected + 1000) { resyncs++; held.clear(); expected = seq; maxSeen = seq }
        if (seq < maxSeen) reordered++ else maxSeen = seq
        held[seq] = item
        drain(out, onGap)
    }

    private fun drain(out: (T) -> Unit, onGap: (Int, T) -> Unit) {
        while (held.isNotEmpty()) {
            val first = held.firstKey()
            if (first == expected) { out(held.remove(first)!!); expected++; continue }
            val last = held.lastKey()
            if (last >= expected + gapWait || held.size > maxHold) { val n = first - expected; lost += n.toLong(); onGap(n, held[first]!!); expected = first; continue }
            return
        }
    }
}

/**
 * Jitter buffer for speaker playback (normal-mode receive, or when injection is unavailable): playback starts only after [primeN] is buffered; reading empty = a gap, re-buffer;
 * when the level exceeds [maxN], drop the oldest back to [primeN] (absorbs clock drift and burst backlog). Thread-safe.
 */
class PlayoutBuffer(private val primeN: Int, private val maxN: Int, cap: Int = MicYou.SR) {
    private val buf = ShortArray(cap)
    private var r = 0; private var n = 0
    private var primed = false
    var underruns = 0L; private set
    var trimmed = 0L; private set
    @Synchronized fun size() = n
    @Synchronized fun clear() { r = 0; n = 0; primed = false }
    @Synchronized fun write(s: ShortArray, off: Int = 0, len: Int = s.size) {
        for (i in 0 until len) { buf[(r + n) % buf.size] = s[off + i]; if (n < buf.size) n++ else r = (r + 1) % buf.size }
        if (n > maxN) { val drop = n - primeN; r = (r + drop) % buf.size; n -= drop; trimmed += drop }
    }
    /** Always fills [len] (zero-padding when short) and returns the number of real audio samples among them */
    @Synchronized fun read(dst: ShortArray, len: Int): Int {
        if (!primed && n >= primeN) primed = true
        val k = if (primed) minOf(len, n) else 0
        for (i in 0 until k) { dst[i] = buf[r]; r = (r + 1) % buf.size }
        n -= k
        for (i in k until len) dst[i] = 0
        if (primed && k < len) { primed = false; underruns++ }
        return k
    }
}

/** RFC 3550-style arrival-jitter estimate: D = (arrival interval) - (send-timestamp interval), J += (|D| - J) / 16; when the timestamp is missing (0), estimate 10 ms per packet */
class JitterMeter {
    private var lastArr = -1L; private var lastTs = 0L
    var jitterMs = 0f; private set
    fun observe(arrivalMs: Long, senderTs: Long, frameMs: Int) {
        if (lastArr >= 0) {
            val dTs = if (senderTs > 0 && lastTs > 0) senderTs - lastTs else frameMs.toLong()
            val d = (arrivalMs - lastArr) - dTs
            jitterMs += (kotlin.math.abs(d.toFloat()) - jitterMs) / 16f
        }
        lastArr = arrivalMs; lastTs = senderTs
    }
    fun reset() { lastArr = -1L; lastTs = 0L; jitterMs = 0f }
}
