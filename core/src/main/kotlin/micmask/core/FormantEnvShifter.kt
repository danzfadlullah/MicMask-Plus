package micmask.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Streaming formant shifter (true-envelope warp, experimental): moves formants only, leaving pitch and duration unchanged.
 *
 * Approach (following the algorithm description and parameters of the RVC enhancement pack's "independent formant adjustment", implemented independently in Kotlin):
 *  - STFT: Hann window, hop, window length nFft; window applied once each in analysis and synthesis; the overlap-add denominator accumulates the window square exactly per phase,
 *    giving perfect reconstruction for any (nFft, hop) without relying on a COLA constant (a constant denominator leaves a 1/hop-periodic ripple -- "electric tone" -- when the ratio is not an integer).
 *  - True envelope: cepstral lowpass of log|X| (keep cepstral orders 0..lifter); iterate [iters] rounds, each round first raising spectral valleys to the previous envelope
 *    (max(log|X|, env)) then lowpassing, so the curve climbs onto the harmonic peaks' envelope line round by round. A single cepstral pass lands in harmonic valleys and wobbles with pitch.
 *  - Warp: env'(f) = env(f/alpha), alpha = 2^(semitones/12); multiply each bin by exp(env' - env), keeping phase and excitation (harmonic structure) intact -> fundamental unchanged.
 *    Then subtract the mean of (env' - env) so overall loudness is unchanged (moving the source tilt along would cause a ten-plus-dB overall gain shift);
 *    if the frame's energy still grew (an energy-concentrated band was raised), scale the whole frame back to the original energy (attenuation only, never boost), avoiding clipping.
 *  - Shifting down (alpha<1) pushes f/alpha past Nyquist: only in the overrunning segment (0.7*alpha*Nyquist ~ alpha*Nyquist) taper the shift to 0 with a raised cosine,
 *    leaving everything above untouched so high frequencies (sibilants, unvoiced consonants) are not frozen into a flat line. Shifting up never overruns, matching plain f/alpha.
 *  - Inter-frame envelope smoothing [smooth] (first-order recursion) to suppress per-frame estimation jitter.
 *
 * 48 kHz defaults: hop = 480 (10 ms, equal to RVC's UPP; LiveRvc block lengths are all multiples of it -> no extra hop of buffering delay),
 * nFft = 1920 (4x hop, 40 ms window; same 40 ms and overlap ratio 4 as the reference pack's 1600/400 @40k), lifter = 48 (1 ms cepstral time,
 * same cepstral time as the reference pack's 40 @40k), 20 iterations, smooth 0.6. Algorithmic delay = nFft - hop = 1440 samples = 30 ms.
 * 1920 is not a power of 2, so use [MixedFft] (radices 4/2/3/5). With 2048/512: pure radix-2 would work, but the 10.67 ms hop misaligns with block lengths
 * (multiples of 480), requiring one extra hop of padding to guarantee enough output per block; delay becomes 2048 = 42.7 ms, and each frame costs more at the same frame rate;
 * with 2048/480 the overlap ratio 4.27 is non-integer (exact denominator still reconstructs perfectly), delay 32.7 ms, FFT ~7% more expensive each time -- no clear win.
 *
 * State machine:
 *  - Bypass (initial / after [reset]): when semitones ~= 0 the output equals the input sample-for-sample, with no transform (input is only recorded into a ring history, in preparation for engaging).
 *  - Engaging: when semitones leave 0, back-compute the overlapping past frames from history; output crossfades within one hop from passthrough to the "30 ms-delayed processed signal".
 *  - Semitones return to 0 while active: first pass through with pure delay (no FFT); once both this block and the pending delayed segment are quiet (< -60 dBFS), switch straight back to bypass;
 *    if it never gets quiet, crossfade back after 1 s.
 * Not thread-safe: call [process] / [reset] from a single thread; [setSemitones] may be called from any thread (takes effect next block).
 */
class FormantEnvShifter(
    val sampleRate: Int = 48000,
    val hop: Int = sampleRate / 100,
    val nFft: Int = hop * 4,
    val lifter: Int = (sampleRate / 1000.0).roundToInt().coerceAtLeast(8),
    val iters: Int = 20,
    val smooth: Double = 0.6,
) {
    init {
        require(hop in 1..nFft && nFft % 4 == 0) { "nFft must be a multiple of 4 and ≥ hop" }
        require(lifter in 1 until nFft / 4)
    }

    companion object {
        /** |semitones| below this counts as 0 (bypass) */
        const val BYPASS_EPS = 0.05f
        const val MAX_SEMIS = 12f
        /** Per-bin gain cap +/-24 dB (guards against bursts when envelope estimation goes abnormal) */
        private const val GAIN_LIM = 24.0 / 20.0 * 2.302585092994046
        private const val QUIET = 1e-3f
    }

    private val m = nFft / 2
    private val nb = m + 1
    /** Fixed delay while active (samples); equals this when the block length is a hop multiple */
    val latencySamples: Int get() = nFft - hop + extraDelay
    val latencyMs: Float get() = latencySamples * 1000f / sampleRate

    private val win = DoubleArray(nFft) { 0.5 - 0.5 * cos(2.0 * PI * it / nFft) }
    private val win2 = DoubleArray(nFft) { win[it] * win[it] }
    private val den = DoubleArray(hop).also { d ->
        var i = 0
        while (i < nFft) { for (k in 0 until minOf(hop, nFft - i)) d[k] += win2[i + k]; i += hop }
        for (k in d.indices) if (d[k] < 1e-8) d[k] = 1e-8
    }
    /** Number of past frames to back-compute on engaging: frames overlapping the "not-yet-committed output segment" */
    private val primeFrames = (nFft - hop + hop - 1) / hop

    private val rfft = RealFft(nFft)
    private val dct = Dct1(m)

    // Input ring history (written even in bypass, for back-computation on engaging)
    private val ringSize = Integer.highestOneBit(nFft + primeFrames * hop + hop) shl 1
    private val ring = FloatArray(ringSize)
    private val mask = ringSize - 1
    private var total = 0L

    // Runtime state
    private enum class Mode { BYPASS, ACTIVE }
    private var mode = Mode.BYPASS
    private var nextEnd = 0L
    private val acc = DoubleArray(nFft)
    private var outQ = FloatArray(Integer.highestOneBit(nFft) shl 2)
    private var qHead = 0
    private var qLen = 0
    private var extraDelay = 0
    private var identityHeld = 0L

    // Per-frame workspace (not allocated per frame)
    private val fr = DoubleArray(nFft)
    private val sRe = DoubleArray(nb)
    private val sIm = DoubleArray(nb)
    private val lm = DoubleArray(nb)
    private val env = DoubleArray(nb)
    private val tmp = DoubleArray(nb)
    private val cep = DoubleArray(nb)
    private val envPrev = DoubleArray(nb)
    private var envPrevOk = false
    private val nenv = DoubleArray(nb)
    private val wI0 = IntArray(nb)
    private val wFr = DoubleArray(nb)
    private var warpAlpha = Double.NaN
    private val xf = FloatArray(hop) { (0.5 - 0.5 * cos(PI * (it + 0.5) / hop)).toFloat() }

    @Volatile private var target = 0f
    /** Semitones actually in use while active (taken from [target] at block start) */
    var semitones = 0f; private set
    /** Whether not in bypass (output carries [latencySamples] of delay) */
    val active: Boolean get() = mode == Mode.ACTIVE
    /** Cumulative frames computed (including pure-delay frames) / output underflow count (can happen when block length is not a hop multiple; delay grows accordingly) */
    var frames = 0L; private set
    var underflows = 0L; private set

    fun setSemitones(st: Float) { target = if (st.isNaN()) 0f else st.coerceIn(-MAX_SEMIS, MAX_SEMIS) }

    /** Return to bypass and clear all state (call when stopping / restarting voice conversion) */
    fun reset() {
        mode = Mode.BYPASS; total = 0L; nextEnd = 0L
        ring.fill(0f); acc.fill(0.0); qHead = 0; qLen = 0; extraDelay = 0; identityHeld = 0L
        envPrevOk = false; semitones = 0f
    }

    /** Processes buf[off, off+len) in place; output length equals input length */
    fun process(buf: FloatArray, off: Int = 0, len: Int = buf.size - off) {
        if (len <= 0) return
        val st = target
        val identity = abs(st) < BYPASS_EPS
        if (mode == Mode.BYPASS) {
            if (identity) { record(buf, off, len); return }
            semitones = st; prepareWarp(st)
            activate()
            val y = runActive(buf, off, len, false)
            // Crossfade from passthrough to the processed signal within one hop
            val n = minOf(hop, len)
            for (i in 0 until len) buf[off + i] = if (i < n) fin(buf[off + i]) * (1f - xf[i * hop / n]) + y[i] * xf[i * hop / n] else y[i]
            return
        }
        // ACTIVE
        semitones = if (identity) 0f else st
        if (!identity) { identityHeld = 0L; prepareWarp(st); val y = runActive(buf, off, len, false); System.arraycopy(y, 0, buf, off, len); return }
        // Semitones back to 0: find a quiet point to switch back to bypass
        if (quiet(buf, off, len)) { record(buf, off, len); toBypass(); return }
        val y = runActive(buf, off, len, true)
        identityHeld += len
        if (identityHeld >= sampleRate) {
            val n = minOf(hop, len)
            for (i in 0 until len) buf[off + i] = if (i < n) y[i] * (1f - xf[i * hop / n]) + fin(buf[off + i]) * xf[i * hop / n] else buf[off + i]
            toBypass()
        } else System.arraycopy(y, 0, buf, off, len)
    }

    // ---------------------------------------------------------------- internals

    private fun fin(v: Float) = if (v.isNaN() || v.isInfinite()) 0f else v

    private fun record(buf: FloatArray, off: Int, len: Int) {
        var p = (total and mask.toLong()).toInt()
        for (i in 0 until len) { val v = buf[off + i]; ring[p] = fin(v); p = (p + 1) and mask }
        total += len
    }

    private fun toBypass() {
        mode = Mode.BYPASS; acc.fill(0.0); qHead = 0; qLen = 0; extraDelay = 0; identityHeld = 0L; envPrevOk = false
    }

    /** Engage: back-compute past frames overlapping the uncommitted output segment from history (their own commits are discarded -- that segment already played through) */
    private fun activate() {
        mode = Mode.ACTIVE; acc.fill(0.0); qHead = 0; qLen = 0; extraDelay = 0; identityHeld = 0L; envPrevOk = false
        for (j in primeFrames - 1 downTo 0) {
            val e = total - j.toLong() * hop
            computeFrame(e, false)
            shiftAcc(null)
        }
        nextEnd = total + hop
    }

    /** Only in the first block after the bypass -> active switch: the output segment must start one latency earlier than now */
    private var yBuf = FloatArray(0)

    private fun runActive(buf: FloatArray, off: Int, len: Int, identity: Boolean): FloatArray {
        var i = 0
        while (i < len) {
            val need = (nextEnd - total).toInt()
            val take = minOf(need, len - i)
            record(buf, off + i, take)
            i += take
            if (total == nextEnd) {
                computeFrame(nextEnd, identity)
                shiftAcc(this)
                nextEnd += hop
            }
        }
        if (yBuf.size < len) yBuf = FloatArray(len)
        if (qLen < len) {
            // Underflow: block length is not a hop multiple. Zero-pad at the front; delay permanently grows by this much (no further underflow after)
            val miss = len - qLen
            underflows++; extraDelay += miss
            for (k in 0 until miss) yBuf[k] = 0f
            pop(yBuf, miss, qLen)
        } else pop(yBuf, 0, len)
        return yBuf
    }

    private fun pop(dst: FloatArray, at: Int, n: Int) {
        val cap = outQ.size
        for (k in 0 until n) { dst[at + k] = outQ[qHead]; qHead = (qHead + 1) % cap }
        qLen -= n
    }

    /** Commit the first hop of acc and shift left; discard when sink is null (back-computing history frames) */
    private fun shiftAcc(sink: FormantEnvShifter?) {
        if (sink != null) {
            if (qLen + hop > outQ.size) growQ(qLen + hop)
            val cap = outQ.size
            var p = (qHead + qLen) % cap
            for (k in 0 until hop) {
                val v = (acc[k] / den[k]).toFloat()
                outQ[p] = if (v.isNaN()) 0f else v
                p = (p + 1) % cap
            }
            qLen += hop
        }
        System.arraycopy(acc, hop, acc, 0, nFft - hop)
        java.util.Arrays.fill(acc, nFft - hop, nFft, 0.0)
    }

    private fun growQ(need: Int) {
        var c = outQ.size; while (c < need) c = c shl 1
        val q = FloatArray(c)
        for (k in 0 until qLen) q[k] = outQ[(qHead + k) % outQ.size]
        outQ = q; qHead = 0
    }

    private fun quiet(buf: FloatArray, off: Int, len: Int): Boolean {
        for (i in 0 until len) if (abs(buf[off + i]) > QUIET) return false
        // The pending delayed segment (most recent latency samples in input history) and the OLA accumulation must also be quiet
        val d = minOf(latencySamples.toLong(), total).toInt()
        var p = ((total - d) and mask.toLong()).toInt()
        for (k in 0 until d) { if (abs(ring[p]) > QUIET) return false; p = (p + 1) and mask }
        for (k in 0 until qLen) if (abs(outQ[(qHead + k) % outQ.size]) > QUIET) return false
        return true
    }

    /** Semitones -> per-bin envelope sampling positions (recomputed only when alpha changes) */
    private fun prepareWarp(st: Float) {
        val alpha = 2.0.pow(st / 12.0)
        if (alpha == warpAlpha) return
        warpAlpha = alpha
        val lnA = ln(alpha)
        for (k in 0 until nb) {
            // In bin units: fmax = alpha*Nyquist = alpha*m
            var shift = lnA
            if (alpha < 1.0) {
                val fmax = alpha * m; val lo = 0.7 * fmax
                if (k >= fmax) shift = 0.0
                else if (k > lo) shift = lnA * (0.5 + 0.5 * cos(PI * (k - lo) / (fmax - lo)))
            }
            val pos = (k / exp(shift)).coerceIn(0.0, m.toDouble())
            val i0 = minOf(pos.toInt(), m - 1)
            wI0[k] = i0; wFr[k] = pos - i0
        }
    }

    /** Cepstral lowpass: keep orders 0..lifter (src -> dst, may be the same array) */
    private fun lowpass(src: DoubleArray, dst: DoubleArray) {
        dct.transform(src, cep)
        java.util.Arrays.fill(cep, lifter + 1, nb, 0.0)
        dct.transform(cep, dst)
        val g = 2.0 / m
        for (k in 0 until nb) dst[k] *= g
    }

    /** The frame ending at input position end, accumulated into acc (acc[0] aligns with end - nFft) */
    private fun computeFrame(end: Long, identity: Boolean) {
        frames++
        var p = ((end - nFft) and mask.toLong()).toInt()
        if (identity) {
            for (i in 0 until nFft) { acc[i] += ring[p] * win2[i]; p = (p + 1) and mask }
            envPrevOk = false
            return
        }
        for (i in 0 until nFft) { fr[i] = ring[p] * win[i]; p = (p + 1) and mask }
        rfft.forward(fr, sRe, sIm)
        for (k in 0 until nb) lm[k] = ln(sqrt(sRe[k] * sRe[k] + sIm[k] * sIm[k]) + 1e-8)
        // True envelope
        lowpass(lm, env)
        repeat(iters) {
            for (k in 0 until nb) tmp[k] = if (lm[k] > env[k]) lm[k] else env[k]
            lowpass(tmp, env)
        }
        if (smooth > 0.0) {
            if (envPrevOk) for (k in 0 until nb) env[k] = smooth * envPrev[k] + (1.0 - smooth) * env[k]
            System.arraycopy(env, 0, envPrev, 0, nb); envPrevOk = true
        }
        var mean = 0.0
        for (k in 0 until nb) {
            val i0 = wI0[k]; val f = wFr[k]
            val v = env[i0] + (env[i0 + 1] - env[i0]) * f
            nenv[k] = v; mean += v - env[k]
        }
        mean /= nb
        var ex = 0.0; var ey = 0.0
        for (k in 0 until nb) {
            val d = (nenv[k] - env[k] - mean).coerceIn(-GAIN_LIM, GAIN_LIM)
            val g = exp(d)
            val p2 = sRe[k] * sRe[k] + sIm[k] * sIm[k]
            ex += p2; ey += p2 * g * g
            tmp[k] = g
        }
        // Zeroing the log-mean only guarantees "average gain" of 0 dB; raising an energy-concentrated band makes the whole frame louder (measured: -6 semitones peak +3.8 dB -> clipping).
        // If this frame's energy grew, scale it back to the original energy (attenuation only); if it shrank, leave as is
        val cap = if (ey > ex && ey > 0.0) sqrt(ex / ey) else 1.0
        for (k in 0 until nb) { val g = tmp[k] * cap; sRe[k] *= g; sIm[k] *= g }
        // Imaginary parts at DC and Nyquist must be 0
        sIm[0] = 0.0; sIm[m] = 0.0
        rfft.inverse(sRe, sIm, fr)
        for (i in 0 until nFft) acc[i] += fr[i] * win[i]
    }
}
