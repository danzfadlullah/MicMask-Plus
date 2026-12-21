package com.taocrypt.micmask

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import java.io.File

/**
 * Sound-pack playback in speaker mode (the fallback without Shizuku): clips play straight out of the speaker and are picked up by the target App's mic.
 * Voice changing in speaker mode uses record-and-play (see MainViewModel.clipStop), not this.
 */
object SpeakerSfx {
    private const val SR = 48000
    private const val HOP = SR / 100

    // Sound pack
    @Volatile private var sfx: ShortArray? = null
    @Volatile private var sfxPos = 0
    @Volatile private var sfxGain = 1f
    @Volatile private var sfxLoop = false
    @Volatile private var sfxTrack: Thread? = null

    /** Play a sound-pack clip out of the speaker (48k mono s16le) */
    fun playSfx(f: File, gain: Float, loop: Boolean): Int {
        val b = runCatching { f.readBytes() }.getOrNull() ?: return -1
        val a = ShortArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort() }
        sfxPos = 0; sfxGain = gain; sfxLoop = loop; sfx = a
        if (sfxTrack == null) sfxTrack = Thread({ sfxOnly() }, "speaker-sfx").also { it.start() }
        return a.size
    }

    fun stopSfx() { sfx = null }

    private fun newTrack(bufMs: Int): AudioTrack {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val fmt = AudioFormat.Builder().setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val min = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val b = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(min, SR * bufMs / 1000 * 2))
        if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        return b.build()
    }

    private fun mixSfx(buf: FloatArray, n: Int) {
        val a = sfx ?: return
        var p = sfxPos; val g = sfxGain / 32768f
        for (i in 0 until n) {
            if (p >= a.size) { if (sfxLoop) p = 0 else { sfx = null; break } }
            val y = buf[i] + a[p++] * g
            buf[i] = if (y > 0.9f || y < -0.9f) kotlin.math.tanh(y) else y
        }
        sfxPos = p
    }

    private fun toPcm(buf: FloatArray, out: ShortArray, n: Int) {
        for (i in 0 until n) out[i] = (buf[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
    }

    private fun sfxOnly() {
        val t = runCatching { newTrack(120) }.getOrNull()
        try {
            t ?: return
            t.play()
            val buf = FloatArray(HOP); val pcm = ShortArray(HOP)
            while (sfx != null) {
                java.util.Arrays.fill(buf, 0f); mixSfx(buf, HOP); toPcm(buf, pcm, HOP)
                if (t.write(pcm, 0, HOP) < 0) break
            }
        } catch (e: Throwable) { L.e("loudspeaker voice pack playback failed", e) }
        finally { runCatching { t?.stop() }; runCatching { t?.release() }; sfxTrack = null }
    }

}
