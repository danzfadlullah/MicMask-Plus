package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spectral-gate denoising, following TorchGate's (MIT, RVC realtime_gui input/output denoise) "stationary + noise sample" mode:
 * STFT -> per-bin noise dB mean + nStd (2.5; synthetic harmonics+white-noise test: noise floor -17 dB, voice-segment SNR 17.4->12.2) standard deviations as the threshold -> keep bins above threshold -> mask decays by prop
 * -> triangular-kernel smoothing over frequency and time -> multiply back into the spectrum -> iSTFT.
 * Without a noise sample the original uses "this segment itself" mean/std: when voice takes over 40% of the segment the threshold rises above the voice and suppresses it together with the noise
 * (synthetic-harmonics test SNR 15->3 dB). Here the noise spectrum is tracked persistently across calls instead: follow fast when below the estimate, rise slowly when above (about 5 s), variance tracked likewise.
 * Differences from the original: n_fft 2048 (original RVC realtime uses 4x480=1920; a power of two here avoids Bluestein), hop 512;
 * the smoothing kernel is separable, applied as two 1-D convolutions along rows then columns.
 * Not thread-safe: one instance per processing thread.
 */
class TorchGate(
    private val sr: Int = 48000,
    private val nFft: Int = 2048,
    private val prop: Float = 0.9f,
    private val nStd: Float = 2.5f,
    freqSmoothHz: Float = 100f,
    timeSmoothMs: Float = 50f,
) {
    private val hop = nFft / 4
    private val nBin = nFft / 2 + 1
    private val win = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }   // periodic Hann, same as torch.hann_window
    private val kF = tri((freqSmoothHz / (sr / (nFft / 2f))).toInt())
    private val kT = tri((timeSmoothMs / (hop * 1000f / sr)).toInt())
    private val cosT = DoubleArray(nFft / 2) { cos(-2 * PI * it / nFft) }
    private val sinT = DoubleArray(nFft / 2) { sin(-2 * PI * it / nFft) }
    /** Noise spectrum: per-bin dB mean and mean square (tracked persistently); null = no estimate yet */
    private var nMean: FloatArray? = null
    private val nVar = FloatArray(nBin) { 30f }
    private val rev = IntArray(nFft).also { r ->
        val bits = Integer.numberOfTrailingZeros(nFft)
        for (i in 0 until nFft) r[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** torch: cat(linspace(0,1,n+1), linspace(1,0,n+2))[1:-1], the 1-D triangular kernel before normalization (outer product then whole normalization = each 1-D kernel normalized separately) */
    private fun tri(n: Int): FloatArray {
        if (n < 1) return floatArrayOf(1f)
        val a = FloatArray(n + 1) { it.toFloat() / n } + FloatArray(n + 2) { 1f - it.toFloat() / (n + 1) }
        val k = a.copyOfRange(1, a.size - 1)
        val s = k.sum(); for (i in k.indices) k[i] /= s
        return k
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inv: Boolean) {
        val n = nFft
        for (i in 0 until n) { val j = rev[i]; if (j > i) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t } }
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len
            var i = 0
            while (i < n) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = if (inv) -sinT[k * step] else sinT[k * step]
                    val a = i + k; val b = a + half
                    val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
    }

    private inner class Workspace(val length: Int) {
        val frames = 1 + length / hop
        val padded = FloatArray(length + nFft)
        val spectrumRe = Array(frames) { FloatArray(nBin) }
        val spectrumIm = Array(frames) { FloatArray(nBin) }
        val mask = Array(frames) { FloatArray(nBin) }
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)
        val row = FloatArray(nBin)
        val output = DoubleArray(padded.size)
        // For a fixed input length every block overlaps the exact same windows.
        val windowSum = DoubleArray(padded.size).also { sum ->
            for (f in 0 until frames) for (i in win.indices) sum[f * hop + i] += (win[i] * win[i]).toDouble()
        }
    }
    private var workspace: Workspace? = null

    fun reset() { nMean = null; nVar.fill(30f) }

    /** Returns a new denoised array with the same length as x. learnFrom: only frames from this sample position on update the noise spectrum (the part before is already-learned context) */
    fun process(x: FloatArray, learnFrom: Int = 0): FloatArray = process(x, learnFrom, FloatArray(x.size))

    /** All reads of x finish before reconstruction writes output, so the live synth can filter its owned wave in place. */
    fun process(x: FloatArray, learnFrom: Int = 0, output: FloatArray): FloatArray {
        val n = x.size
        require(output.size == n)
        if (n < nFft / 2 + 1) {
            if (x !== output) x.copyInto(output)
            return output
        }
        val pad = nFft / 2
        val work = workspace?.takeIf { it.length == n } ?: Workspace(n).also { workspace = it }
        // center=True, reflect padding
        val xp = work.padded
        x.copyInto(xp, pad)
        for (i in 0 until pad) {
            xp[i] = x[pad - i]
            xp[pad + n + i] = x[n - 2 - i]
        }
        val nFr = work.frames
        val sRe = work.spectrumRe; val sIm = work.spectrumIm
        val mask = work.mask   // Each dB row is consumed once, then overwritten with its mask.
        val re = work.re; val im = work.im
        for (f in 0 until nFr) {
            val o = f * hop
            for (i in 0 until nFft) { re[i] = (xp[o + i] * win[i]).toDouble(); im[i] = 0.0 }
            fft(re, im, false)
            for (k in 0 until nBin) {
                sRe[f][k] = re[k].toFloat(); sIm[f][k] = im[k].toFloat()
                val a = sqrt(re[k] * re[k] + im[k] * im[k])
                val d = (20 * log10(a + 1.1920929e-7)).toFloat()
                mask[f][k] = d
            }
        }
        // Noise spectrum: first initialized from the lowest 20% of frames per bin in this segment; afterwards per frame (new frames only) follow fast below the mean, rise slowly above it
        val mean = nMean ?: run {
            val sorted = FloatArray(nFr)
            FloatArray(nBin) { k ->
                for (f in 0 until nFr) sorted[f] = mask[f][k]
                sorted.sort()
                sorted[nFr / 5]
            }.also { nMean = it }
        }
        val f0 = ((learnFrom + pad - nFft / 2) / hop).coerceIn(0, nFr)
        for (f in 0 until nFr) {
            val row = mask[f]
            for (k in 0 until nBin) {
                val d = row[k]
                val th = mean[k] + nStd * sqrt(nVar[k])
                row[k] = prop * ((if (d > th) 1f else 0f) - 1f) + 1f
                if (f >= f0) {
                    val e = d - mean[k]
                    val a = if (e < 0) 0.1f else 0.002f   // frame ~10.7 ms: follow-down ~0.1 s, rise ~5 s
                    mean[k] += a * e
                    if (e < 12f) nVar[k] += 0.02f * (e * e - nVar[k]).coerceIn(-50f, 50f)
                }
            }
        }
        // Smoothing: frequency first, then time. The original conv2d zero padding drags down masks at segment edges and band extremes; in streaming segment processing those edges are exactly block boundaries, so use edge replication instead
        val tmp = work.row; val hf = kF.size / 2
        for (f in 0 until nFr) {
            val row = mask[f]
            tmp.fill(0f)
            for (j in kF.indices) {
                val offset = j - hf
                val first = (-offset).coerceIn(0, nBin)
                val end = (nBin - offset).coerceIn(0, nBin)
                val w = kF[j]
                for (k in 0 until first) tmp[k] += row[0] * w
                for (k in first until end) tmp[k] += row[k + offset] * w
                for (k in end until nBin) tmp[k] += row[nBin - 1] * w
            }
            tmp.copyInto(row)
        }
        // iSTFT: windowed overlap-add, divided by the window-square sum
        val out = work.output; out.fill(0.0)
        val wsum = work.windowSum
        val ht = kT.size / 2
        for (f in 0 until nFr) {
            tmp.fill(0f)
            for (j in kT.indices) {
                val row = mask[(f + j - ht).coerceIn(0, nFr - 1)]
                val w = kT[j]
                for (k in 0 until nBin) tmp[k] += row[k] * w
            }
            for (k in 0 until nBin) { val m = tmp[k]; re[k] = (sRe[f][k] * m).toDouble(); im[k] = (sIm[f][k] * m).toDouble() }
            for (k in 1 until nFft / 2) { re[nFft - k] = re[k]; im[nFft - k] = -im[k] }
            im[0] = 0.0; im[nFft / 2] = 0.0
            fft(re, im, true)
            val o = f * hop
            for (i in 0 until nFft) out[o + i] += re[i] / nFft * win[i]
        }
        for (i in output.indices) {
            val j = i + pad
            output[i] = if (wsum[j] > 1e-8) (out[j] / wsum[j]).toFloat() else 0f
        }
        return output
    }
}
