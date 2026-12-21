package com.taocrypt.micmask

import android.content.Context
import java.io.File

/**
 * MeanVC2 preview material and WAV output (for preview on the "extract voice" page).
 * Input: built-in CC0 male voice (assets/meanvc2/src_male16.pcm, 16 kHz mono int16 LE).
 * The old P0 "Experimental: MeanVC2 benchmark" (MeanVc2Bench) was deleted together with its Settings entry; only the two functions still used by preview remain here.
 */
object MeanVc2Clip {
    internal fun source(ctx: Context): FloatArray {
        val b = ctx.assets.open("meanvc2/src_male16.pcm").use { it.readBytes() }
        return FloatArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort() / 32768f }
    }

    internal fun writeWav(f: File, pcm: ByteArray) {
        val sr = MeanVc2Stream.SR
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVEfmt ".toByteArray()); h.putInt(16)
        h.putShort(1); h.putShort(1); h.putInt(sr); h.putInt(sr * 2); h.putShort(2); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(pcm.size)
        f.outputStream().use { it.write(h.array()); it.write(pcm) }
    }
}
