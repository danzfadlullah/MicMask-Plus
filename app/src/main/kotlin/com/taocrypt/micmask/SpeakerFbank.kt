package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Front-end processing for the voiceprint gate (pure Kotlin, no Android dependency, can be compiled and tested on the JVM alone).
 *
 * fbank matches 3D-Speaker training: defaults of torchaudio.compliance.kaldi.fbank --
 * 16 kHz, 80 dims, 25 ms frame length / 10 ms shift, snip_edges, DC removal, pre-emphasis 0.97, povey window,
 * FFT 512 (power spectrum), Kaldi mel scale 20 Hz-8 kHz, log(max(e, eps)), dither 0;
 * then per-time mean subtraction (CMN, i.e. feature_normalize_type=global-mean in the ONNX metadata).
 * Input is float samples in [-1, 1] (metadata normalize_samples=1, no scaling by 32768).
 * Cross-checked against kaldi-native-fbank with max error about 2e-4 (float precision differences).
 */
object SpeakerFbank {
    const val SR = 16000
    const val FRAME = 400
    const val SHIFT = 160
    const val NFFT = 512
    const val MELS = 80
    private const val NB = NFFT / 2          // 256 valid frequency bins (the 257th, Nyquist, weight is 0)
    private const val EPS = 1.1920928955078125e-07   // torch.finfo(float32).eps

    private val window = DoubleArray(FRAME) { i -> (0.5 - 0.5 * cos(2 * PI * i / (FRAME - 1))).pow(0.85) }

    /** Mel triangular filters: each mel channel stores only its non-zero range [start, start+w.size) */
    private val bankStart = IntArray(MELS)
    private val bankW: Array<DoubleArray>

    // Twiddle factors and bit-reversal table for the 512-point FFT (read-only, thread-safe)
    private val twCos = DoubleArray(NFFT / 2) { cos(-2 * PI * it / NFFT) }
    private val twSin = DoubleArray(NFFT / 2) { sin(-2 * PI * it / NFFT) }
    private val rev = IntArray(NFFT).also { r ->
        val bits = 9
        for (i in 0 until NFFT) { var x = i; var y = 0; repeat(bits) { y = (y shl 1) or (x and 1); x = x shr 1 }; r[i] = y }
    }

    init {
        fun mel(f: Double) = 1127.0 * ln(1.0 + f / 700.0)
        val binW = SR.toDouble() / NFFT
        val lo = mel(20.0); val hi = mel(SR / 2.0)
        val d = (hi - lo) / (MELS + 1)
        val m = DoubleArray(NB) { mel(binW * it) }
        bankW = Array(MELS) { b ->
            val l = lo + b * d; val c = lo + (b + 1) * d; val r = lo + (b + 2) * d
            val w = DoubleArray(NB) { k -> max(0.0, min((m[k] - l) / (c - l), (r - m[k]) / (r - c))) }
            var s = 0; while (s < NB && w[s] == 0.0) s++
            var e = NB; while (e > s && w[e - 1] == 0.0) e--
            bankStart[b] = s
            w.copyOfRange(s, e)
        }
    }

    /** Number of frames cut from n samples (snip_edges) */
    fun frames(n: Int): Int = if (n < FRAME) 0 else 1 + (n - FRAME) / SHIFT

    /**
     * Compute the 80-dim log-mel fbank of [x] (16 kHz, [-1,1]) with per-time mean subtraction.
     * Returns a row-major [T x 80] FloatArray, T = [frames]; empty array if not even one frame.
     */
    fun compute(x: FloatArray): FloatArray {
        val t = frames(x.size)
        if (t == 0) return FloatArray(0)
        val out = FloatArray(t * MELS)
        val re = DoubleArray(NFFT); val im = DoubleArray(NFFT); val pw = DoubleArray(NB)
        val fr = DoubleArray(FRAME)
        val mean = DoubleArray(MELS)
        for (f in 0 until t) {
            val o = f * SHIFT
            var dc = 0.0
            for (i in 0 until FRAME) { fr[i] = x[o + i].toDouble(); dc += fr[i] }
            dc /= FRAME
            for (i in 0 until FRAME) fr[i] -= dc
            // Pre-emphasis (torchaudio: the 0th sample is differenced against itself)
            for (i in FRAME - 1 downTo 1) fr[i] -= 0.97 * fr[i - 1]
            fr[0] -= 0.97 * fr[0]
            java.util.Arrays.fill(im, 0.0)
            for (i in 0 until NFFT) re[i] = 0.0
            for (i in 0 until FRAME) re[rev[i]] = fr[i] * window[i]
            fftInPlace(re, im)
            for (k in 0 until NB) pw[k] = re[k] * re[k] + im[k] * im[k]
            for (b in 0 until MELS) {
                val w = bankW[b]; val s = bankStart[b]
                var e = 0.0
                for (j in w.indices) e += w[j] * pw[s + j]
                val v = ln(max(e, EPS))
                out[f * MELS + b] = v.toFloat(); mean[b] += v
            }
        }
        for (b in 0 until MELS) mean[b] /= t
        for (f in 0 until t) for (b in 0 until MELS) out[f * MELS + b] = (out[f * MELS + b] - mean[b]).toFloat()
        return out
    }

    /** In-place FFT of length NFFT, input already placed in bit-reversed order */
    private fun fftInPlace(re: DoubleArray, im: DoubleArray) {
        var len = 2
        while (len <= NFFT) {
            val h = len / 2; val step = NFFT / len
            var i = 0
            while (i < NFFT) {
                for (k in 0 until h) {
                    val wr = twCos[k * step]; val wi = twSin[k * step]
                    val a = i + k; val b = a + h
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ---------------------------------------------------------------- 48k -> 16k

    /** Kaiser-sinc anti-aliasing FIR with the same design as in LiveRvc (97 taps, cutoff 0.95x8 kHz), 3:1 decimation */
    private val dk: FloatArray = run {
        val half = 48; val fc = 1.0 / 3 * 0.95; val beta = 8.0
        fun i0(x: Double): Double { var s = 1.0; var t = 1.0; for (k in 1..40) { t *= (x / (2 * k)) * (x / (2 * k)); s += t }; return s }
        val k = DoubleArray(2 * half + 1) { j ->
            val n = (j - half).toDouble()
            val sinc = if (n == 0.0) 1.0 else sin(PI * fc * n) / (PI * fc * n)
            val r = n / half; fc * sinc * i0(beta * sqrt(max(0.0, 1 - r * r))) / i0(beta)
        }
        val sum = k.sum(); FloatArray(k.size) { (k[it] / sum).toFloat() }
    }

    fun decim3(x: FloatArray): FloatArray {
        val half = dk.size / 2; val n = x.size / 3; val y = FloatArray(n)
        for (i in 0 until n) {
            val c = i * 3; var acc = 0f
            val j0 = max(0, c - half); val j1 = min(x.size - 1, c + half)
            var j = j0; while (j <= j1) { acc += x[j] * dk[j - c + half]; j++ }
            y[i] = acc
        }
        return y
    }

    // ---------------------------------------------------------------- vectors / energy

    fun normalize(v: FloatArray): FloatArray {
        var s = 0.0; for (a in v) s += a.toDouble() * a
        val n = sqrt(s); if (n < 1e-12) return v.copyOf()
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i].toDouble() * b[i]; aa += a[i].toDouble() * a[i]; bb += b[i].toDouble() * b[i] }
        val d = sqrt(aa * bb); return if (d < 1e-12) 0f else (ab / d).toFloat()
    }

    /** Result of [voicedOnly]: samples of voiced segments only, voiced duration (ms), average level of voiced segments (dBFS, -120 when there are none) */
    class Voiced(val x: FloatArray, val speechMs: Int, val levelDb: Float)

    /**
     * Strip silence (2.1.1-alpha.6, voiceprint gate): split into [segMs] segments, pick voiced ones with the same criterion as [speechMs] (>= max([floorDb], loudest segment - [relDb])),
     * concatenate in time order, keeping only the last [maxMs] milliseconds (0 = unlimited). Segment seams get a 1 ms linear fade in/out to avoid splice clicks affecting the fbank.
     * Used by both enrollment and real-time scoring, so both embeddings see only the "voiced" part with the same voiced-duration requirement.
     */
    fun voicedOnly(x: FloatArray, sr: Int, floorDb: Float, relDb: Float = 30f, segMs: Int = 20, maxMs: Int = 0): Voiced {
        val seg = sr * segMs / 1000
        if (seg <= 0 || x.size < seg) return Voiced(FloatArray(0), 0, -120f)
        val n = x.size / seg
        val db = FloatArray(n); val en = DoubleArray(n)
        var top = -200f
        for (s in 0 until n) {
            var e = 0.0; val o = s * seg
            for (i in o until o + seg) e += x[i].toDouble() * x[i]
            en[s] = e / seg
            db[s] = (10 * log10(en[s] + 1e-12)).toFloat(); if (db[s] > top) top = db[s]
        }
        val th = max(floorDb, top - relDb)
        val keep = (0 until n).filter { db[it] >= th }
        if (keep.isEmpty()) return Voiced(FloatArray(0), 0, -120f)
        val maxSeg = if (maxMs > 0) max(1, maxMs / segMs) else keep.size
        val use = if (keep.size > maxSeg) keep.subList(keep.size - maxSeg, keep.size) else keep
        val y = FloatArray(use.size * seg)
        val fade = min(seg / 2, max(1, sr / 1000))
        var eSum = 0.0
        for ((k, s) in use.withIndex()) {
            System.arraycopy(x, s * seg, y, k * seg, seg)
            eSum += en[s]
            // Fade in at the seam (not adjacent to the previous segment); fade out the previous segment's tail
            if (k > 0 && use[k - 1] != s - 1) {
                for (i in 0 until fade) {
                    val g = (i + 1).toFloat() / (fade + 1)
                    y[k * seg + i] *= g
                    y[k * seg - 1 - i] *= g
                }
            }
        }
        val lv = (10 * log10(eSum / use.size + 1e-12)).toFloat()
        return Voiced(y, use.size * segMs, lv)
    }

    /**
     * Voiced duration (ms): segment energy by [segMs]; segments with dBFS >= max([floorDb], loudest segment in window - [relDb]) count.
     * Used to judge whether a window has enough voice to score a voiceprint (the first window after speech starts is mostly silence, so similarity would be low).
     */
    fun speechMs(x: FloatArray, sr: Int, floorDb: Float, relDb: Float = 30f, segMs: Int = 20): Int {
        val seg = sr * segMs / 1000
        if (seg <= 0 || x.size < seg) return 0
        val n = x.size / seg
        val db = FloatArray(n)
        var top = -200f
        for (s in 0 until n) {
            var e = 0.0; val o = s * seg
            for (i in o until o + seg) e += x[i].toDouble() * x[i]
            db[s] = (10 * log10(e / seg + 1e-12)).toFloat(); if (db[s] > top) top = db[s]
        }
        val th = max(floorDb, top - relDb)
        return db.count { it >= th } * segMs
    }
}
