package com.taocrypt.micmask.inject

import kotlin.math.floor

/**
 * round7 N6: continuous rate tracking (adaptive resampling) for Transsion receive injection.
 *
 * QQ call log (Xiaomi 25102RKBEC, receive-only): the PC sends packets in real time, but the phone's injection channel consumes about 6.5% slower than wall-clock time,
 * so the receive buffer gains 60–70 ms per second and could only be kept in balance by "trimming once a second" + padding underruns with silence, while QQ's AGC pumped up and down.
 * Here, based on how far the output buffer's near-1 s valley sits from the target, PI control continuously adjusts the read rate (±[MAX], default ±8%) with linear-interpolation resampling:
 * on a normal device the clock skew is < 0.1% and the rate is almost constantly 1 (when the interpolation position is integral, output is sample-identical to input); when persistently slow, the rate rises smoothly to 1.0x instead of hard trimming.
 * Only used on InjectorService's liveLoop thread (single-threaded).
 */
class RxRateTracker(private val src: ShortRing, private val sr: Int = 48000) {
    companion object {
        const val MAX = 0.08
        /** Proportional term: valley 100 ms above target → rate +3% */
        const val KP = 0.3
        /** Integral term: valley persistently 100 ms high adds +1.5% rate per second (absorbs a constant rate skew) */
        const val KI = 0.15
        /** Rate changes by at most 0.1% per frame (10 ms), avoiding pitch jitter */
        const val SLEW = 0.001
    }

    private val buf = FloatArray(4096)
    private val tmp = ShortArray(2048)
    private var have = 0
    private var pos = 0.0
    @Volatile var ratio = 1.0; private set
    private var target = 1.0
    private var integ = 0.0
    // Statistics (for logs; cleared when taken)
    private var sumR = 0.0; private var nR = 0; private var minR = 9.0; private var maxR = 0.0
    var consumedIn = 0L; private set
    var produced = 0L; private set

    /** Input samples not yet emitted (counted in the buffer level) */
    fun buffered(): Int = (have - floor(pos).toInt()).coerceAtLeast(0)

    /** Call on underrun / re-priming / session change; [keepDrift] = keep the learned rate skew (integral term) */
    fun reset(keepDrift: Boolean) {
        have = 0; pos = 0.0
        if (!keepDrift) integ = 0.0
        target = (1.0 + integ).coerceIn(1 - MAX, 1 + MAX); ratio = target
    }

    /** Once per second: [valley] = near-1 s output-buffer valley (samples), [want] = target level (samples) */
    fun update(valley: Int, want: Int) {
        val e = (valley - want).toDouble() / sr
        integ = (integ + e * KI).coerceIn(-MAX, MAX)
        target = (1.0 + integ + e * KP).coerceIn(1 - MAX, 1 + MAX)
    }

    /** Read [n] output samples into [out], returning the actual count (< n = insufficient input, underrun) */
    fun read(out: ShortArray, n: Int): Int {
        ratio += (target - ratio).coerceIn(-SLEW, SLEW)
        val r = ratio
        val need = floor(pos + (n - 1) * r).toInt() + 2
        if (have < need) {
            val drop = floor(pos).toInt().coerceAtMost(have)
            if (drop > 0) { System.arraycopy(buf, drop, buf, 0, have - drop); have -= drop; pos -= drop }
            val want = (need - have).coerceAtMost(minOf(tmp.size, buf.size - have))
            val k = src.read(tmp, 0, want)
            for (i in 0 until k) buf[have + i] = tmp[i].toFloat()
            have += k
        }
        var o = 0
        val p0 = pos
        while (o < n) {
            val i0 = floor(pos).toInt()
            if (i0 + 1 >= have) break
            val f = pos - i0
            out[o++] = (buf[i0] + (buf[i0 + 1] - buf[i0]) * f).toInt().coerceIn(-32768, 32767).toShort()
            pos += r
        }
        consumedIn += floor(pos).toLong() - floor(p0).toLong()
        produced += o
        sumR += r; nR++; if (r < minR) minR = r; if (r > maxR) maxR = r
        return o
    }

    /** Take the statistics: mean / minimum / maximum rate; returns null when there is no data */
    fun takeStats(): Triple<Double, Double, Double>? {
        if (nR == 0) return null
        val t = Triple(sumR / nR, minR, maxR)
        sumR = 0.0; nR = 0; minR = 9.0; maxR = 0.0
        return t
    }
}
