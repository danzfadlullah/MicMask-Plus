package com.taocrypt.micmask

/**
 * Decision state machine for the voiceprint gate (2.1.1-alpha.6, pure Kotlin, no Android dependency, JVM-testable).
 *
 *  - Score smoothing: mean of the last [smoothN] valid similarities (within [staleSamples] of this block);
 *  - Dual threshold + hysteresis: smoothed score >= [passThr] -> judged as the user (pass); smoothed score < [blockThr] -> judged as someone else (attenuate);
 *    between them, keep the previous verdict. A single score >= passThr + [FAST_MARGIN] passes immediately (don't let smoothing lag when the user starts speaking);
 *  - Hold-over: within [holdSamples] (audio time) after the last user-judged window everything passes, so sentence tails / breaths are not attenuated;
 *  - Stale evidence (no new scores for a while, e.g. resuming after a pause): clear the smoothing window and revert to "pass", preferring to let a bit of someone else's onset through over clipping the user's words.
 * Positions are in samples (absolute positions in SpeakerGate's ring buffer). Threading: called only on the feature thread.
 */
class VpDecision(
    @Volatile var passThr: Float,
    @Volatile var blockThr: Float,
    private val holdSamples: Long,
    private val staleSamples: Long,
    private val smoothN: Int = 2,
) {
    companion object {
        /** A single score this far above the pass threshold passes immediately, without waiting for smoothing */
        const val FAST_MARGIN = 0.05f
        /** Gap between the user threshold (pass) and the block threshold */
        const val HYST = 0.07f
        /** User slider value -> (pass, block) */
        fun thresholds(user: Float): Pair<Float, Float> {
            val p = user.coerceIn(0.05f, 0.95f)
            return p to (p - HYST).coerceAtLeast(0.02f)
        }
    }

    enum class Verdict { PASS, HOLD, NO_EVIDENCE, BLOCK }

    private val posH = LongArray(smoothN.coerceAtLeast(1))
    private val simH = FloatArray(smoothN.coerceAtLeast(1))
    private var nH = 0
    /** true = currently judged as the user (pass) */
    var passing = true; private set
    var holdUntil = -1L; private set
    /** Latest smoothed score (NaN when none) */
    var smoothed = Float.NaN; private set
    private var lastPos = -1L

    fun reset() { nH = 0; passing = true; holdUntil = -1L; smoothed = Float.NaN; lastPos = -1L }

    /** Add one valid score ([end] = that window's end position); returns this round's smoothed score */
    fun add(end: Long, sim: Float): Float {
        if (lastPos >= 0 && end - lastPos > staleSamples) { nH = 0; passing = true }
        // Drop stale history
        var k = 0
        for (i in 0 until nH) if (end - posH[i] <= staleSamples) { posH[k] = posH[i]; simH[k] = simH[i]; k++ }
        nH = k
        if (nH == posH.size) { System.arraycopy(posH, 1, posH, 0, nH - 1); System.arraycopy(simH, 1, simH, 0, nH - 1); nH-- }
        posH[nH] = end; simH[nH] = sim; nH++
        lastPos = end
        var s = 0f; for (i in 0 until nH) s += simH[i]
        smoothed = s / nH
        val pass = passThr; val block = blockThr
        if (smoothed >= pass || sim >= pass + FAST_MARGIN) passing = true
        else if (smoothed < block) passing = false
        // Windows still judged as the user (incl. hysteresis-zone holds) extend the hold-over: pass for holdSamples from the last user window
        if (passing) holdUntil = maxOf(holdUntil, end + holdSamples)
        return smoothed
    }

    /** Verdict for block [end] */
    fun decide(end: Long): Verdict {
        val fresh = lastPos >= 0 && end - lastPos <= staleSamples
        return when {
            !fresh -> if (end <= holdUntil) Verdict.HOLD else Verdict.NO_EVIDENCE
            passing -> Verdict.PASS
            end <= holdUntil -> Verdict.HOLD
            else -> Verdict.BLOCK
        }
    }
}

/**
 * Suggested pass threshold for the voiceprint gate (after-211, pure Kotlin, unit-testable).
 *
 * Background (kadun-0000): the user set the pass threshold at 0.7 while their own similarity on the live chain was only 0.4-0.6, attenuating their own voice for 165 blocks over one evening.
 * Suggestion from the "measured similarities while the user speaks after enrollment" ([VpCalib] collects them):
 *   suggested pass threshold = user's similarity [PCT_PERMILLE] permille percentile (P10) - margin [MARGIN], floored to slider step [STEP], clamped to [LO]-[HI].
 *  - Low percentile instead of the mean: occasional low scores of the user must still pass; the verdict is two smoothed scores + block threshold (pass - 0.07), so at P10 - 0.05
 *    the user is attenuated only after two consecutive scores below P10 - 0.12;
 *  - Lower bound [LO]=0.25 (block 0.18): lower than that barely blocks bystanders (on MT6896 bystanders reach 0.46), so at the bound the UI suggests re-enrolling;
 *  - Upper bound [HI]=0.70: slider maximum;
 *  - At least [MIN_SAMPLES] valid scores before suggesting. Suggest only, never auto-change the user's threshold (one-tap adopt in the UI).
 */
object VpSuggest {
    const val MIN_SAMPLES = 20
    const val MAX_SAMPLES = 120
    const val PCT_PERMILLE = 100
    const val MARGIN = 0.05f
    const val LO = 0.25f
    const val HI = 0.70f
    const val STEP = 0.05f

    /** [clamp]: -1 hit the lower bound, 1 hit the upper bound, 0 not clamped */
    data class Result(val thr: Float, val low: Float, val median: Float, val n: Int, val clamp: Int)

    fun percentile(sorted: List<Float>, permille: Int): Float {
        require(sorted.isNotEmpty())
        val i = ((sorted.size - 1) * permille.toLong() / 1000).toInt().coerceIn(0, sorted.size - 1)
        return sorted[i]
    }

    fun suggest(sims: List<Float>): Result? {
        val v = sims.filter { it.isFinite() }.sorted()
        if (v.size < MIN_SAMPLES) return null
        val low = percentile(v, PCT_PERMILLE)
        val med = percentile(v, 500)
        val raw = low - MARGIN
        // Floor to the slider step (0.05): prefer slightly low over higher than computed; +1e-4 guards against float turning 0.35 into 0.3499
        val stepped = Math.floor((raw + 1e-4) / STEP).toFloat() * STEP
        val clamp = when { stepped < LO -> -1; stepped > HI -> 1; else -> 0 }
        val thr = (Math.round(stepped.coerceIn(LO, HI) * 100f) / 100f)
        return Result(thr, low, med, v.size, clamp)
    }
}

/**
 * Collects measured similarities of the current voiceprint (one instance in the shell process, survives engine rebuilds; after-211). [key] = voiceprint-embedding fingerprint; a new voiceprint (re-enrollment) clears and restarts;
 * keeps only the first [cap] valid scores after the voiceprint change (this period after enrollment is the user speaking by default). Thread-safe.
 */
class VpCalib(private val cap: Int = VpSuggest.MAX_SAMPLES) {
    private var key = 0
    private var have = false
    private val sims = ArrayList<Float>()

    /** Record one score; returns the new count (0 if not recorded, also 0 when full) */
    @Synchronized fun note(k: Int, sim: Float): Int {
        if (!have || k != key) { key = k; have = true; sims.clear() }
        if (!sim.isFinite() || sims.size >= cap) return 0
        sims += sim
        return sims.size
    }

    @Synchronized fun snapshot(k: Int): List<Float> = if (have && k == key) sims.toList() else emptyList()

    companion object {
        /** Voiceprint fingerprint: hash of the embedding quantized at 1e-4 (App and shell normalize separately, last digits may differ) */
        fun keyOf(emb: FloatArray): Int {
            var h = 17
            for (x in emb) h = h * 31 + Math.round(x * 10000f)
            return h
        }
    }
}
