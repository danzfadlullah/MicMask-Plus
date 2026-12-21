package com.taocrypt.micmask

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import micmask.core.Resampler
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow

/**
 * fork: cover lagu — utilitas audio stereo 44.1k (decode, campur, tulis WAV/MP3).
 * Pemisahan vokal ada di [MdxSeparator]; konversi suara memakai engine file VC yang ada.
 */
object CoverAudio {
    const val SR = 44100

    class Stereo(val l: FloatArray, val r: FloatArray, val sampleRate: Int, val name: String) {
        val durationSec: Float get() = if (sampleRate > 0) l.size.toFloat() / sampleRate else 0f
    }

    fun interleave(l: FloatArray, r: FloatArray): FloatArray {
        val n = minOf(l.size, r.size)
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            out[i * 2] = l[i]
            out[i * 2 + 1] = r[i]
        }
        return out
    }

    fun deinterleave(x: FloatArray): Pair<FloatArray, FloatArray> {
        val n = x.size / 2
        val l = FloatArray(n); val r = FloatArray(n)
        for (i in 0 until n) {
            l[i] = x[i * 2]
            r[i] = x[i * 2 + 1]
        }
        return l to r
    }

    /** Campur instrumental + vokal hasil konversi dengan gain (dB), lalu normalisasi peak ke 0.95. */
    fun mixCover(
        instL: FloatArray, instR: FloatArray,
        vocL: FloatArray, vocR: FloatArray,
        vocGainDb: Float, instGainDb: Float,
    ): Pair<FloatArray, FloatArray> {
        val n = minOf(minOf(instL.size, instR.size), minOf(vocL.size, vocR.size))
        val vg = 10.0.pow(vocGainDb / 20.0).toFloat()
        val ig = 10.0.pow(instGainDb / 20.0).toFloat()
        val ml = FloatArray(n); val mr = FloatArray(n)
        var peak = 1e-12f
        for (i in 0 until n) {
            ml[i] = instL[i] * ig + vocL[i] * vg
            mr[i] = instR[i] * ig + vocR[i] * vg
            peak = maxOf(peak, abs(ml[i]), abs(mr[i]))
        }
        val gain = 0.95f / peak
        if (gain < 1f) for (i in 0 until n) {
            ml[i] *= gain; mr[i] *= gain
        }
        return ml to mr
    }

    fun decodeStereo44100(ctx: Context, uri: Uri): Stereo {
        val name = AudioIo.displayName(ctx, uri)
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException(tr("Can't read the selected file"))
        val isWav = bytes.size > 12 &&
            String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE"
        if (isWav) {
            val (l, r, sr) = readStereoWav(bytes)
            return Stereo(to44100(l, sr), to44100(r, sr), SR, name)
        }
        val tmp = File(ctx.cacheDir, "cover_${System.currentTimeMillis()}")
        tmp.writeBytes(bytes)
        try {
            val (l, r, sr) = decodeCodecStereo(tmp)
            return Stereo(to44100(l, sr), to44100(r, sr), SR, name)
        } finally {
            tmp.delete()
        }
    }

    private fun to44100(x: FloatArray, sr: Int): FloatArray =
        if (sr == SR) x else Resampler.convert(x, sr, SR)

    /** Baca WAV PCM (16/24/32 int, float32, 8-bit) stereo; mono digandakan, >2ch ambil 2 pertama. */
    private fun readStereoWav(bytes: ByteArray): Triple<FloatArray, FloatArray, Int> {
        var pos = 12
        var fmtCode = 1
        var channels = 1
        var sampleRate = 44100
        var bits = 16
        var dataOff = -1
        var dataLen = 0
        fun leShort(off: Int) = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
        fun leInt(off: Int) = (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or (bytes[off + 3].toInt() shl 24)
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = leInt(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    fmtCode = leShort(body); channels = leShort(body + 2)
                    sampleRate = leInt(body + 4); bits = leShort(body + 14)
                }
                "data" -> {
                    dataOff = body
                    dataLen = if (size <= 0 || body + size > bytes.size) bytes.size - body else size
                }
            }
            pos = body + size + (size and 1)
        }
        require(dataOff >= 0) { tr("data chunk not found") }
        require(sampleRate > 0 && channels > 0) { tr("Invalid fmt info") }
        val bps = bits / 8
        val frames = dataLen / (bps * channels)
        val l = FloatArray(frames); val r = FloatArray(frames)
        val bb = ByteBuffer.wrap(bytes, dataOff, dataLen).order(ByteOrder.LITTLE_ENDIAN)
        fun sample(): Float = when {
            fmtCode == 3 && bits == 32 -> bb.getFloat()
            bits == 16 -> bb.getShort().toFloat() / 32768f
            bits == 24 -> {
                val b0 = bb.get().toInt() and 0xFF
                val b1 = bb.get().toInt() and 0xFF
                val b2 = bb.get().toInt()
                ((b2 shl 16) or (b1 shl 8) or b0).toFloat() / 8388608f
            }
            bits == 32 -> bb.getInt().toFloat() / 2147483648f
            bits == 8 -> ((bb.get().toInt() and 0xFF) - 128).toFloat() / 128f
            else -> throw IllegalArgumentException(tr("Unsupported bit depth: {0}", bits))
        }
        for (f in 0 until frames) {
            var acc0 = 0f; var acc1 = 0f
            for (c in 0 until channels) {
                val v = sample()
                if (c == 0) acc0 = v else if (c == 1) acc1 = v
            }
            l[f] = acc0
            r[f] = if (channels >= 2) acc1 else acc0
        }
        return Triple(l, r, sampleRate)
    }

    /** MediaExtractor + MediaCodec ke PCM16 interleaved, lalu pisah kanal pertama+keduanya. */
    private fun decodeCodecStereo(file: File): Triple<FloatArray, FloatArray, Int> {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                trackIndex = i; format = f; break
            }
        }
        require(trackIndex >= 0 && format != null) { tr("No audio track in the file") }
        extractor.selectTrack(trackIndex)
        val mime = format!!.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = maxOf(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
        val deadline = System.currentTimeMillis() + 180_000
        var shorts = ShortArray(1 shl 18)
        var nShorts = 0
        try {
        val info = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false
        while (!sawOutputEos) {
            if (System.currentTimeMillis() > deadline) throw IllegalStateException(tr("Decode timed out"))
            if (!sawInputEos) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)!!
                    val sz = extractor.readSampleData(inBuf, 0)
                    if (sz < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEos = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, sz, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            if (outIdx >= 0) {
                val outBuf = codec.getOutputBuffer(outIdx)!!
                if (info.size > 0) {
                    val count = info.size / 2
                    if (nShorts + count > shorts.size) {
                        var cap = shorts.size
                        while (cap < nShorts + count) cap *= 2
                        shorts = shorts.copyOf(cap)
                    }
                    outBuf.position(info.offset)
                    val dup = outBuf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until count) shorts[nShorts++] = dup.getShort()
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
            }
        }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            extractor.release()
        }
        val frames = nShorts / channels
        val l = FloatArray(frames); val r = FloatArray(frames)
        for (f in 0 until frames) {
            l[f] = shorts[f * channels].toFloat() / 32768f
            r[f] = if (channels >= 2) shorts[f * channels + 1].toFloat() / 32768f else l[f]
        }
        return Triple(l, r, sampleRate)
    }

    /** Tulis WAV stereo 16-bit; peak bersama dinormalisasi ke [peak] bila lebih. */
    fun writeStereoWav(file: File, l: FloatArray, r: FloatArray, sampleRate: Int = SR, peak: Float = 0.95f) {
        val n = minOf(l.size, r.size)
        var maxAbs = 1e-12f
        for (i in 0 until n) maxAbs = maxOf(maxAbs, abs(l[i]), abs(r[i]))
        val gain = if (maxAbs > peak) peak / maxAbs else 1f
        val dataLen = n * 4
        val bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataLen)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1)
        bb.putShort(2)
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 4)
        bb.putShort(4)
        bb.putShort(16)
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataLen)
        for (i in 0 until n) {
            bb.putShort(((l[i] * gain).coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            bb.putShort(((r[i] * gain).coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        file.parentFile?.mkdirs()
        file.writeBytes(bb.array())
    }

    /**
     * Encode MP3 320kbps (frame mentah via MediaCodec audio/mpeg, tanpa muxer).
     * Throw IllegalStateException bila perangkat tidak punya encoder MP3.
     */
    fun encodeMp3(dst: File, l: FloatArray, r: FloatArray, bitRate: Int = 320_000) {
        val n = minOf(l.size, r.size)
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, SR, 2).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        }
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG)
        } catch (e: Exception) {
            throw IllegalStateException(tr("This phone has no MP3 encoder — use WAV instead"), e)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val encDeadline = System.currentTimeMillis() + 600_000
        try {
        dst.parentFile?.mkdirs()
        dst.outputStream().use { out ->
            val info = MediaCodec.BufferInfo()
            var sentFrames = 0
            var inputDone = false
            var sawEos = false
            val chunkFrames = 1024
            while (!sawEos) {
                if (System.currentTimeMillis() > encDeadline) throw IllegalStateException(tr("Encode timed out"))
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        buf.clear()
                        if (sentFrames >= n) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val cnt = minOf(chunkFrames, n - sentFrames)
                            var bytes = 0
                            for (i in 0 until cnt) {
                                buf.putShort(((l[sentFrames + i]).coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                                buf.putShort(((r[sentFrames + i]).coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                                bytes += 4
                            }
                            val ptsUs = sentFrames * 1_000_000L / SR
                            codec.queueInputBuffer(inIdx, 0, bytes, ptsUs, 0)
                            sentFrames += cnt
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val ob = codec.getOutputBuffer(outIdx)!!
                    if (info.size > 0) {
                        ob.position(info.offset)
                        val bytes = ByteArray(info.size)
                        ob.get(bytes)
                        out.write(bytes)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawEos = true
                }
            }
        }
        } finally {
            runCatching { codec.stop() }
            codec.release()
        }
    }
}
