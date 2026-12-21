package com.taocrypt.micmask.link

import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import io.github.jaredmdobson.concentus.OpusSignal

/*
 * MicMask Link Opus codec (Concentus 1.0.2: a pure-Java port of libopus, BSD-3-Clause, shared by phone and PC).
 * 48 kHz mono, 10 ms frames (480 samples), VOIP mode, in-band FEC on, DTX off (silent segments still produce packets, which simplifies gap detection at the receiver).
 * Protocol revision 2 (B9b stereo): [channels] = 2 uses AUDIO mode + MUSIC signal (music / live streaming), data is L/R interleaved, still 480 samples per channel;
 * mono (the default) parameters are item-for-item identical to before.
 */
class MmOpusEncoder(bitrate: Int = DEFAULT_BITRATE, complexity: Int = 5, val channels: Int = 1) {
    // Constructor parameters are stored separately as kbps / cx: naming a val bitrate would be shadowed by OpusEncoder's own bitrate / complexity properties in apply below (hit in sandbox unit tests)
    private val kbps = bitrate
    private val cx = complexity
    private var enc = make()
    private fun make() = OpusEncoder(MmLink.SR, channels, if (channels == 2) OpusApplication.OPUS_APPLICATION_AUDIO else OpusApplication.OPUS_APPLICATION_VOIP).apply {
        setBitrate(kbps)
        setComplexity(cx)
        setUseInbandFEC(true)
        setPacketLossPercent(10)
        setUseDTX(false)
        setSignalType(if (channels == 2) OpusSignal.OPUS_SIGNAL_MUSIC else OpusSignal.OPUS_SIGNAL_VOICE)
    }
    private val out = ByteArray(1500)
    private val silence = ShortArray(MmLink.FRAME * channels)

    /** Cumulative count of encode errors ([encodeSafe] caught them and rebuilt the encoder) */
    var errors = 0L; private set
    /** The most recent encode-error exception (for logging) */
    @Volatile var lastError: Throwable? = null; private set
    /** Test only: the next N calls to [encode] throw AssertionError directly (simulating a Concentus internal assertion) */
    internal var testFailNext = 0

    /** Encode one frame (must be exactly 480 samples / channel; in stereo, [pcm] from [off] is 960 interleaved samples) -> Opus packet. Throws on error (see [encodeSafe]) */
    fun encode(pcm: ShortArray, off: Int = 0): ByteArray {
        if (testFailNext > 0) { testFailNext--; throw AssertionError("test") }
        val n = enc.encode(pcm, off, MmLink.FRAME, out, 0, out.size)
        return out.copyOf(n)
    }

    /**
     * 12-09 on a real device: Concentus leaves libopus's debug-only internal assertions (silk_assert) always on; certain inputs (loud audio, the first block after a voice-conversion engine restart, etc.) make
     * encoding throw java.lang.AssertionError (PitchAnalysisCore / Filters.silk_prefilter), and after an error the encoder's internal state is corrupt, so every subsequent frame throws too (reproduced in the sandbox).
     * Here we catch any Throwable (including Error; only letting VirtualMachineError such as out-of-memory through) -> discard the old encoder, create a new one, and encode one frame of silence with the new encoder for this frame
     * (the receiver still gets a continuous packet stream, just silent for these 10 ms); if even silence cannot be encoded, return null (the caller skips this frame and the receiver conceals it as packet loss).
     * In the normal case this is identical to [encode].
     */
    fun encodeSafe(pcm: ShortArray, off: Int = 0): ByteArray? = try { encode(pcm, off) } catch (t: Throwable) {
        if (t is VirtualMachineError) throw t
        errors++; lastError = t
        runCatching { enc = make() }
        runCatching { encode(silence, 0) }.getOrNull()
    }

    companion object { const val DEFAULT_BITRATE = 48_000 }
}

/** [channels] = 2 outputs L/R interleaved (480 x 2); a mono decoder can also decode stereo packets (downmixing them, old behaviour, probe T5a) */
class MmOpusDecoder(val channels: Int = 1) {
    private var dec = OpusDecoder(MmLink.SR, channels)
    var plcFrames = 0L; private set
    var fecFrames = 0L; private set

    /** Cumulative count of decode errors (after [decode] throws, the caller [reset]s and rebuilds) */
    var errors = 0L; private set
    /** Test only: the next N calls to [decode] throw AssertionError directly */
    internal var testFailNext = 0

    /** Call after a decode error: discard internal state and create a new decoder (state may be corrupt after a Concentus assertion / bad packet, same as on the encode side) */
    fun reset() { errors++; runCatching { dec = OpusDecoder(MmLink.SR, channels) } }

    fun decode(pkt: ByteArray): ShortArray {
        if (testFailNext > 0) { testFailNext--; throw AssertionError("test") }
        val o = ShortArray(MmLink.FRAME * channels)
        val n = dec.decode(pkt, 0, pkt.size, o, 0, MmLink.FRAME, false)
        return if (n == MmLink.FRAME) o else o.copyOf((n * channels).coerceAtLeast(0))
    }

    /**
     * [lost] frames were lost and the next packet is [next]: recover the last frame from the in-band FEC in next, conceal earlier ones with PLC; conceal at most [maxConceal] frames (after that the jitter buffer treats it as a gap).
     */
    fun conceal(lost: Int, next: ByteArray?, maxConceal: Int = 5): List<ShortArray> {
        val k = lost.coerceAtMost(maxConceal)
        val r = ArrayList<ShortArray>(k)
        for (i in 0 until k) {
            val o = ShortArray(MmLink.FRAME * channels)
            val useFec = i == k - 1 && next != null
            runCatching {
                if (useFec) { dec.decode(next, 0, next.size, o, 0, MmLink.FRAME, true); fecFrames++ }
                else { dec.decode(null, 0, 0, o, 0, MmLink.FRAME, false); plcFrames++ }
            }.onFailure { if (it is VirtualMachineError) throw it; reset() }
            r.add(o)
        }
        return r
    }
}
