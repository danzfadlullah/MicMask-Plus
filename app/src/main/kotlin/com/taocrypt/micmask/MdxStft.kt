package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.cos

/**
 * STFT/iSTFT untuk MDX-Net Kim_Vocal_2 (parameter dari manifest mirror aaatmy/uvr-mdx-net-onnx):
 * sr 44100 stereo, n_fft 7680, hop 1024, dim_f 3072, dim_t 256, Hann periodik, center=True
 * (reflect pad). Input/iSTFT bekerja per chunk waveform sepanjang [CHUNK_LEN];
 * chunking + overlap-add antar-chunk adalah tugas MdxSeparator (meniru demix UVR).
 * Spektrum dikemas [4][DIM_F][DIM_T] = (reL, imL, reR, imR), bin 0..2 dinolkan seperti UVR.
 */
object MdxStft {
    const val N_FFT = 7680
    const val HOP = 1024
    const val DIM_F = 3072
    const val DIM_T = 256
    const val CHUNK_LEN = HOP * (DIM_T - 1) // 261120

    val WINDOW: FloatArray = hannPeriodic(N_FFT)

    fun hannPeriodic(n: Int): FloatArray =
        FloatArray(n) { 0.5f - 0.5f * cos(2.0 * PI * it / n).toFloat() }

    /** Indeks refleksi (reflect101 ala torch center pad) ke dalam array chunk. */
    private fun sampleAt(x: FloatArray, idx: Int): Float {
        val n = x.size
        if (n <= 1) return if (n == 1) x[0] else 0f
        val period = 2 * (n - 1)
        var i = idx % period
        if (i < 0) i += period
        if (i >= n) i = period - i
        return x[i]
    }

    /** l/r harus tepat [CHUNK_LEN]. Hasil: FloatArray(4*DIM_F*DIM_T), plane-major. */
    fun stftStereo(l: FloatArray, r: FloatArray): FloatArray {
        require(l.size == CHUNK_LEN && r.size == CHUNK_LEN) { "chunk harus $CHUNK_LEN sampel" }
        val out = FloatArray(4 * DIM_F * DIM_T)
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        for (ch in 0..1) {
            val x = if (ch == 0) l else r
            for (f in 0 until DIM_T) {
                val start = f * HOP - N_FFT / 2
                for (t in 0 until N_FFT) {
                    re[t] = sampleAt(x, start + t) * WINDOW[t]
                    im[t] = 0f
                }
                Fft7680.fft(re, im, inverse = false)
                val baseRe = (ch * 2) * DIM_F * DIM_T
                val baseIm = (ch * 2 + 1) * DIM_F * DIM_T
                for (b in 0 until DIM_F) {
                    out[baseRe + b * DIM_T + f] = re[b]
                    out[baseIm + b * DIM_T + f] = im[b]
                }
            }
        }
        // UVR: tiga bin pertama dinolkan
        for (p in 0 until 4) {
            val base = p * DIM_F * DIM_T
            for (b in 0 until 3) for (f in 0 until DIM_T) out[base + b * DIM_T + f] = 0f
        }
        return out
    }

    /** Kebalikan stftStereo untuk satu chunk; panjang keluaran = [chunkLen] (biasanya CHUNK_LEN). */
    fun istftStereo(spec: FloatArray, chunkLen: Int): Pair<FloatArray, FloatArray> {
        require(spec.size == 4 * DIM_F * DIM_T) { "spec harus ${4 * DIM_F * DIM_T}" }
        val outs = Array(2) { FloatArray(chunkLen) }
        val envs = Array(2) { FloatArray(chunkLen) }
        val re = FloatArray(N_FFT)
        val im = FloatArray(N_FFT)
        val half = N_FFT / 2
        for (ch in 0..1) {
            val baseRe = (ch * 2) * DIM_F * DIM_T
            val baseIm = (ch * 2 + 1) * DIM_F * DIM_T
            for (f in 0 until DIM_T) {
                for (b in 0..half) {
                    if (b < DIM_F) {
                        re[b] = spec[baseRe + b * DIM_T + f]
                        im[b] = spec[baseIm + b * DIM_T + f]
                    } else {
                        re[b] = 0f; im[b] = 0f
                    }
                }
                for (b in half + 1 until N_FFT) {
                    re[b] = re[N_FFT - b]
                    im[b] = -im[N_FFT - b]
                }
                Fft7680.fft(re, im, inverse = true)
                val start = f * HOP - N_FFT / 2
                for (t in 0 until N_FFT) {
                    val idx = start + t
                    if (idx in 0 until chunkLen) {
                        val w = WINDOW[t]
                        outs[ch][idx] += re[t] * w
                        envs[ch][idx] += w * w
                    }
                }
            }
            for (i in 0 until chunkLen) {
                if (envs[ch][i] > 1e-8f) outs[ch][i] /= envs[ch][i]
            }
        }
        return outs[0] to outs[1]
    }
}
