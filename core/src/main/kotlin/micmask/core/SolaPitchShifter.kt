package micmask.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Streaming realtime pitch shift (the inverse of time-stretch without pitch change: pitch changes, duration does not), for MeanVC2 voiceprint/timbre "pitch offset" postprocessing (feat/meanvc2 P3).
 *
 * Algorithm: SOLA delay-line pitch shifting (correlation splicing). Input is written into a ring delay line; the read pointer advances at ratio r = 2^(semis/12) (4-point Hermite interpolation at fractional positions),
 * equivalent to resampling the waveform by r -> pitch x r; the read/write pointer distance (= delay) drifts along, and when it drifts out of the window the read pointer jumps back (r>1) / forward (r<1) by an integer amount.
 * Where to jump is decided by normalized cross-correlation: among [SEARCH] candidates, find the position most similar to the [CORR] samples before the current read position (~aligned to a whole number of pitch periods),
 * then crossfade the old and new read heads with a raised cosine over [xf] samples, so the splice has no phase cancellation and no "click".
 * No pitch detection, no FFT frames; the only extra delay is the delay line itself:
 *  - r<1 (pitch down): delay sawtooths within [lo, lo+SEARCH+XF_DOWN], ~0.2-23 ms, ~12 ms on average;
 *  - r>1 (pitch up): the read head catches up with the write head, so headroom is needed during crossfades, ~10-33 ms at +12 semis (~18 ms average), ~13-38 ms at +24 semis.
 * At semis = 0 it fully bypasses (output = input, sample-identical); switching between 0 and nonzero crossfades with the dry signal over [XF_MAX] samples, with no pops.
 *
 * Pure Kotlin, no Android dependencies; JVM unit test at core/src/test/.../SolaPitchShifterTest.kt. Single-threaded use (called from the inference thread).
 * Note: at r>3 (> +19 semis) reading fast at 48 kHz folds content above 8 kHz back down; MeanVC2 output bandwidth is only 8 kHz (16 kHz model upsampled), so the impact is small.
 */
class SolaPitchShifter(val sr: Int = 48000) {
    companion object {
        const val ALGO = "SOLA delay-line pitch shift (correlation splice)"
        private const val RING = 1 shl 14          // 16384 samples ~= 341 ms @48k, far above the max delay
        private const val MASK = RING - 1
        /** |semis| below this counts as 0 (bypass) */
        const val EPS = 0.01f
    }

    /** Candidate jump range (samples): 12.5 ms @48k, covering one pitch period down to 80 Hz */
    private val SEARCH = sr * 125 / 10000
    /** Cross-correlation window: 5 ms */
    private val CORR = sr * 5 / 1000
    /** Crossfade cap: 10 ms */
    private val XF_MAX = sr / 100
    /** Extra drift allowed before jumping when pitch is lowered */
    private val XF_DOWN = sr / 100
    /** Hermite interpolation reads rp-1 .. rp+2, so keep at least 4 samples of guard */
    private val GUARD = 4

    private val ring = FloatArray(RING)
    private var w = 0L                 // total samples written (next write position)
    private var rp = 0.0               // main read head (absolute position)
    private var op = 0.0               // old read head during crossfade
    private var xfLeft = 0; private var xfLen = 1

    var semis = 0f; private set
    var ratio = 1.0; private set
    private var active = false         // read head in use (not bypassed)
    /** Crossfade with the dry signal when switching bypass <-> shift: remaining samples; when >0, fadeToShift gives the direction */
    private var dryFade = 0; private var fadeToShift = true

    // Parameters at the current ratio
    private var xf = XF_MAX
    private var trig = 0.0              // r>1: jump when delay falls below this
    private var lo = 0                  // minimum delay after a jump
    private var dMax = 0.0              // r<1: jump when delay rises above this

    /** Jump count (logging / unit tests) */
    var jumps = 0L; private set
    private var dSum = 0.0; private var dN = 0L

    /** Delay range under the current setting (ms, [min, max]); 0 when bypassed */
    fun delayRangeMs(): Pair<Float, Float> {
        if (abs(semis) < EPS) return 0f to 0f
        val lo0: Double; val hi0: Double
        if (ratio > 1) { lo0 = trig - xf * (ratio - 1); hi0 = (lo + SEARCH).toDouble() } else { lo0 = lo.toDouble(); hi0 = dMax + xf * (1 - ratio) }
        return (maxOf(0.0, lo0) * 1000 / sr).toFloat() to (hi0 * 1000 / sr).toFloat()
    }

    /** Measured mean delay (ms) since the last call; returns 0 when there is no data */
    fun takeMeanDelayMs(): Float { val m = if (dN == 0L) 0.0 else dSum / dN; dSum = 0.0; dN = 0; return (m * 1000 / sr).toFloat() }

    fun setSemis(s: Float) {
        val v = if (s.isNaN()) 0f else s.coerceIn(-24f, 24f)
        if (v == semis) return
        val wasOn = abs(semis) >= EPS
        semis = v
        val on = abs(v) >= EPS
        if (on) {
            ratio = 2.0.pow(v / 12.0)
            params()
            if (!wasOn) {
                // Bypass -> shift: place the read head mid-window and fade in from the dry signal
                rp = w - (lo + SEARCH / 2).toDouble(); xfLeft = 0; active = true
                dryFade = XF_MAX; fadeToShift = true
            }
        } else if (wasOn) {
            // Shift -> bypass: keep the old read head running a while and fade out to the dry signal
            dryFade = XF_MAX; fadeToShift = false
        }
    }

    private fun params() {
        val r = ratio
        if (r > 1) {
            // During a crossfade the read head catches up an extra xf*(r-1): shorten the fade at high ratios to control delay
            xf = minOf(XF_MAX, maxOf(sr / 400, (sr * 0.0125 / (r - 1)).toInt()))
            trig = xf * (r - 1) + GUARD + r
            lo = maxOf((trig + xf * (r - 1)).toInt() + 1, GUARD)
        } else {
            xf = XF_MAX
            lo = GUARD + 2
            dMax = (lo + SEARCH + XF_DOWN).toDouble()
        }
    }

    /** Clears the delay line (call between two pieces of audio that should not be joined, e.g. after MeanVC2 silence) */
    fun reset() {
        ring.fill(0f); w = 0; xfLeft = 0; dryFade = 0
        active = abs(semis) >= EPS
        if (active) rp = -(lo + SEARCH / 2).toDouble()
    }

    private fun at(i: Long): Float = ring[(i and MASK.toLong()).toInt()]

    /** 4-point Hermite (Catmull-Rom) interpolation */
    private fun read(p: Double): Float {
        val i = floor(p).toLong(); val t = (p - i).toFloat()
        val y0 = at(i - 1); val y1 = at(i); val y2 = at(i + 1); val y3 = at(i + 2)
        val c1 = 0.5f * (y2 - y0)
        val c2 = y0 - 2.5f * y1 + 2f * y2 - 0.5f * y3
        val c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2)
        return ((c3 * t + c2) * t + c1) * t + y1
    }

    /** Among integer shifts in [jLo, jHi], find the position most similar to the CORR samples before rp; sign=-1 searches backward (increases delay), +1 forward */
    private fun bestShift(jLo: Int, jHi: Int, sign: Int): Int {
        if (jHi <= jLo) return jLo
        val base = floor(rp).toLong() - CORR
        val ref = FloatArray(CORR) { at(base + it) }
        var eRef = 0.0; for (v in ref) eRef += v * v
        if (eRef < 1e-9) return (jLo + jHi) / 2   // Silence: jump anywhere, take the middle
        var best = jLo; var bestC = -2.0
        // Sliding candidate-window energy
        val start0 = base + sign * jLo
        var e = 0.0; for (k in 0 until CORR) { val v = at(start0 + k); e += v * v }
        var j = jLo
        while (true) {
            val st = base + sign * j
            var c = 0.0
            for (k in 0 until CORR) c += ref[k] * at(st + k)
            val n = c / sqrt(eRef * e + 1e-12)
            if (n > bestC) { bestC = n; best = j }
            if (j == jHi) break
            // Move window to j+1: for sign=-1 the window shifts one step earlier (older samples)
            if (sign < 0) { val add = at(st - 1); val sub = at(st + CORR - 1); e += add * add - sub * sub }
            else { val add = at(st + CORR); val sub = at(st); e += add * add - sub * sub }
            if (e < 0) e = 0.0
            j++
        }
        return best
    }

    private fun jump() {
        val d = w - rp
        val shift: Double
        if (ratio > 1) {
            // Jump backward: new delay in [lo, lo+SEARCH]
            val jLo = maxOf(1, (lo - d).toInt() + 1)
            val j = bestShift(jLo, jLo + SEARCH, -1)
            shift = -j.toDouble()
        } else {
            // Jump forward: new delay in [lo, lo+SEARCH]
            val jHi = (d - lo).toInt()
            val jLo = maxOf(1, jHi - SEARCH)
            val j = bestShift(jLo, maxOf(jLo, jHi), +1)
            shift = j.toDouble()
        }
        op = rp; rp += shift
        xfLen = xf; xfLeft = xf
        jumps++
    }

    /** Processes any length; output length equals input length */
    fun process(x: FloatArray): FloatArray {
        val on = abs(semis) >= EPS
        if (!on && dryFade == 0) {
            // Bypass: only write the delay line (so shifting can resume anytime), output unchanged
            for (v in x) { ring[(w and MASK.toLong()).toInt()] = v; w++ }
            active = false
            return x.copyOf()
        }
        val out = FloatArray(x.size)
        val r = ratio
        for (i in x.indices) {
            ring[(w and MASK.toLong()).toInt()] = x[i]; w++
            var y = read(rp)
            if (xfLeft > 0) {
                val t = (xfLen - xfLeft + 0.5) / xfLen
                val a = (0.5 - 0.5 * cos(PI * t)).toFloat()
                y = a * y + (1 - a) * read(op)
                op += r; xfLeft--
            }
            rp += r
            val d = w - rp
            dSum += d; dN++
            if (xfLeft == 0) {
                if (r > 1 && d < trig) jump()
                else if (r < 1 && d > dMax) jump()
            }
            if (dryFade > 0) {
                val t = (XF_MAX - dryFade + 0.5) / XF_MAX
                val a = (0.5 - 0.5 * cos(PI * t)).toFloat()   // 0 → 1
                val g = if (fadeToShift) a else 1 - a          // shifted-signal share
                y = g * y + (1 - g) * x[i]
                dryFade--
            }
            out[i] = y
        }
        if (!on && dryFade == 0) { active = false; xfLeft = 0 }
        return out
    }
}
