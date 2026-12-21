package micmask.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Band-limited (Kaiser-windowed sinc) resampler.
 *
 * The PC-side reference uses ffmpeg swr (also windowed-sinc family); this is an equivalent-quality implementation
 * that keeps HuBERT/pitch features from degrading after 44.1k->16k conversion.
 */
class Resampler(val srcRate: Int, val dstRate: Int, tapsPerZero: Int = 16) {

    private val taps = tapsPerZero
    private val ratio = dstRate.toDouble() / srcRate
    private val up = dstRate >= srcRate

    // Anti-alias cutoff (relative to source Nyquist)
    private val cutoff = if (up) 1.0 else ratio
    private val beta = kaiserBeta(8.0)
    private val kernelHalf: Double = if (up) taps.toDouble() else (taps / ratio)
    // fork: compute I0(beta) once only (the old implementation recomputed the whole series per tap, making full-song resampling tens of times slower)
    private val besselBeta: Double = besselI0(beta)

    /**
     * fork: polyphase table version -- after reducing dst/src there are only p phases (p=160 for 44100->16000),
     * and each phase's Kaiser-sinc weights are computed once, leaving only multiply-adds in the main loop. Mathematically identical to per-sample computation
     * (including edges: out-of-range tap weights still count toward the wsum normalization, as in the old implementation).
     * Falls back to per-sample computation when the phase period is too large (unconventional sample rates).
     */
    fun resample(x: FloatArray): FloatArray {
        val outLen = (x.size.toLong() * dstRate / srcRate).toInt()
        val out = FloatArray(max(outLen, 1))
        if (outLen <= 0) return out
        val g = gcd(srcRate, dstRate)
        val p = dstRate / g
        val q = srcRate / g
        if (p > 4096) return resampleDirect(x, out, outLen)
        // Build table: phase ph corresponds to fractional part f = ph/p, center taken as f (integer part 0), relative tap offset rel = j - floor(center)
        val relStart = IntArray(p)
        val weights = Array(p) { DoubleArray(0) }
        val wsums = DoubleArray(p)
        for (ph in 0 until p) {
            val f = ph.toDouble() / p
            val i0 = kotlin.math.ceil(f - kernelHalf).toInt()
            val i1 = kotlin.math.floor(f + kernelHalf).toInt()
            relStart[ph] = i0
            val w = DoubleArray(i1 - i0 + 1)
            var sum = 0.0
            for (k in w.indices) {
                val d = f - (i0 + k) // center - j
                val weight = cutoff * sinc(cutoff * d) * kaiserWindow(d / kernelHalf)
                w[k] = weight
                sum += weight
            }
            weights[ph] = w
            wsums[ph] = sum
        }
        for (i in 0 until outLen) {
            val num = i.toLong() * q // center = num / p
            val n = (num / p).toInt()
            val ph = (num % p).toInt()
            val w = weights[ph]
            val start = relStart[ph] + n
            var acc = 0.0
            for (k in w.indices) {
                val j = start + k
                if (j in 0 until x.size) acc += x[j] * w[k]
            }
            val wsum = wsums[ph]
            out[i] = (if (wsum != 0.0) acc / wsum else acc).toFloat()
        }
        return out
    }

    /** Per-sample computation (fallback when the phase period is too large); same as the old implementation but uses precomputed I0(beta). */
    private fun resampleDirect(x: FloatArray, out: FloatArray, outLen: Int): FloatArray {
        val invRatio = 1.0 / ratio
        for (i in 0 until outLen) {
            val center = i * invRatio
            val i0 = kotlin.math.ceil(center - kernelHalf).toInt()
            val i1 = kotlin.math.floor(center + kernelHalf).toInt()
            var acc = 0.0
            var wsum = 0.0
            var j = i0
            while (j <= i1) {
                val d = center - j
                val w = cutoff * sinc(cutoff * d) * kaiserWindow(d / kernelHalf)
                val s = if (j < 0 || j >= x.size) 0.0 else x[j].toDouble()
                acc += s * w
                wsum += w
                j++
            }
            out[i] = (if (wsum != 0.0) acc / wsum else acc).toFloat()
        }
        return out
    }

    private fun sinc(v: Double): Double {
        if (abs(v) < 1e-9) return 1.0
        val p = PI * v
        return sin(p) / p
    }

    private fun kaiserWindow(t: Double): Double {
        val x = 1.0 - t * t
        if (x <= 0.0) return 0.0
        return besselI0(beta * sqrt(x)) / besselBeta
    }

    companion object {
        private fun gcd(a: Int, b: Int): Int {
            var x = abs(a); var y = abs(b)
            while (y != 0) { val r = x % y; x = y; y = r }
            return if (x == 0) 1 else x
        }
        private fun kaiserBeta(atten: Double): Double {
            // Empirical formula: 8 dB margin, atten ~= 80 dB -> beta ~= 8
            return if (atten > 50) 0.1102 * (atten - 8.7) else 0.0
        }

        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            var k = 1
            while (k < 64) {
                term *= (x / (2.0 * k)) * (x / (2.0 * k))
                sum += term
                if (term < 1e-16 * sum) break
                k++
            }
            return sum
        }

        /** Convenience: arbitrary source sample rate -> target sample rate */
        fun convert(x: FloatArray, srcRate: Int, dstRate: Int): FloatArray =
            if (srcRate == dstRate) x else Resampler(srcRate, dstRate).resample(x)
    }
}

/**
 * Linear interpolation to a target length. Corresponds to torch's F.interpolate(mode="linear");
 * here used to align f0 from the 100Hz grid to the feature-frame grid (in this pipeline f0 already matches the feature frame rate,
 * so this is mainly a fallback alignment).
 */
object LinearInterp {
    fun toLength(x: FloatArray, n: Int): FloatArray {
        if (x.isEmpty() || n <= 0) return FloatArray(0)
        if (x.size == n) return x.copyOf()
        val out = FloatArray(n)
        val scale = (x.size - 1).toDouble() / max(1, n - 1).toDouble()
        for (i in 0 until n) {
            val p = i * scale
            val i0 = p.toInt()
            val i1 = min(i0 + 1, x.size - 1)
            val f = p - i0
            out[i] = (x[i0] * (1 - f) + x[i1] * f).toFloat()
        }
        return out
    }

    @Suppress("unused")
    private fun unusedRound(v: Double): Long = v.roundToLong()
}
