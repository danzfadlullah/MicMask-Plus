package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.cos

/**
 * Pemisah vokal MDX-Net (Kim_Vocal_2) mengikuti algoritma demix UVR:
 * mixture di-pad trim di depan + pad di belakang, chunk waveform sepanjang
 * CHUNK_LEN digeser step=(1-overlap)*chunk, STFT -> model -> iSTFT per chunk,
 * jendela Hanning + divider, trim konteks di akhir. Model memprediksi vokal;
 * vokal akhir diskalakan [COMPENSATE], instrumental = mix - vokal (dihitung pemanggil).
 */
object MdxSeparator {
    const val COMPENSATE = 1.009f
    const val OVERLAP = 0.25f

    fun interface MdxModel {
        fun run(spec: FloatArray): FloatArray
    }

    data class Plan(val starts: List<Int>, val trim: Int, val paddedLen: Int)

    fun plan(nSamples: Int, overlap: Float = OVERLAP): Plan {
        val trim = MdxStft.N_FFT / 2
        val chunk = MdxStft.CHUNK_LEN
        val gen = chunk - 2 * trim
        val pad = gen + trim - (nSamples % gen)
        val paddedLen = trim + nSamples + pad
        val step = ((1f - overlap) * chunk).toInt().coerceAtLeast(1)
        val starts = ArrayList<Int>()
        var i = 0
        while (i < paddedLen) {
            starts.add(i)
            i += step
        }
        return Plan(starts, trim, paddedLen)
    }

    private fun hann(n: Int): FloatArray =
        if (n <= 1) FloatArray(n) { 1f }
        else FloatArray(n) { (0.5f - 0.5f * cos(2.0 * PI * it / (n - 1))).toFloat() }

    /**
     * Pisahkan vokal dari mix stereo 44.1k. [onProgress] melaporkan (chunkSelesai,totalChunks)
     * secara nyata tiap chunk selesai — dipanggil dari thread yang sama.
     * Mengembalikan vokal stereo (sudah dikali [COMPENSATE]), panjang sama dengan input.
     */
    fun separateVocals(
        mixL: FloatArray,
        mixR: FloatArray,
        model: MdxModel,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): Pair<FloatArray, FloatArray> {
        require(mixL.size == mixR.size) { "L/R harus sama panjang" }
        val n = mixL.size
        val plan = plan(n)
        val paddedLen = plan.paddedLen
        val trim = plan.trim
        val chunk = MdxStft.CHUNK_LEN
        val resL = FloatArray(paddedLen)
        val resR = FloatArray(paddedLen)
        val divL = FloatArray(paddedLen)
        val divR = FloatArray(paddedLen)
        fun paddedAt(x: FloatArray, idx: Int): Float =
            if (idx in trim until trim + n) x[idx - trim] else 0f
        val total = plan.starts.size
        var done = 0
        for (start in plan.starts) {
            val actual = minOf(chunk, paddedLen - start)
            val cl = FloatArray(chunk)
            val cr = FloatArray(chunk)
            for (t in 0 until actual) {
                cl[t] = paddedAt(mixL, start + t)
                cr[t] = paddedAt(mixR, start + t)
            }
            val spec = MdxStft.stftStereo(cl, cr)
            val outSpec = model.run(spec)
            val (ol, orr) = MdxStft.istftStereo(outSpec, chunk)
            val win = hann(actual)
            for (t in 0 until actual) {
                val w = win[t]
                resL[start + t] += ol[t] * w
                resR[start + t] += orr[t] * w
                divL[start + t] += w
                divR[start + t] += w
            }
            done++
            onProgress?.invoke(done, total)
        }
        val vocL = FloatArray(n)
        val vocR = FloatArray(n)
        for (t in 0 until n) {
            val idx = trim + t
            vocL[t] = (if (divL[idx] > 1e-8f) resL[idx] / divL[idx] else 0f) * COMPENSATE
            vocR[t] = (if (divR[idx] > 1e-8f) resR[idx] / divR[idx] else 0f) * COMPENSATE
        }
        return vocL to vocR
    }

    /** Stem kedua: instrumental = mix - vokal (vokal sudah termasuk compensate). */
    fun instrumental(mixL: FloatArray, mixR: FloatArray, vocL: FloatArray, vocR: FloatArray): Pair<FloatArray, FloatArray> {
        val n = mixL.size
        val il = FloatArray(n); val ir = FloatArray(n)
        for (t in 0 until n) {
            il[t] = mixL[t] - vocL[t]
            ir[t] = mixR[t] - vocR[t]
        }
        return il to ir
    }
}
