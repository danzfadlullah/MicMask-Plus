package com.taocrypt.micmask

internal fun rvcCanUseNeon(vocoder: Int) = vocoder == 0 || vocoder == 2

/** Both layouts use the same decoder weights. The caller serializes access to the native handle. */
internal class RvcVocoderLayout(requested: Boolean) {
    @Volatile var fused = requested; private set
    @Volatile private var verified = false
    val canCompare get() = fused && verified
    @Volatile var separateTrial = false
        set(value) { field = value && canCompare }

    fun run(infer: (Boolean) -> FloatArray, log: (String) -> Unit): FloatArray {
        if (!fused) return infer(false)
        if (separateTrial) {
            try {
                val wave = infer(false)
                check(wave.all(Float::isFinite)) { "invalid-output" }
                return wave
            } catch (e: IllegalStateException) {
                separateTrial = false
                log("FUSED separate-trial-error=${e.message}")
            }
        }
        // Loading already runs this decoder on the synthesis worker before handing it to live capture.
        val reference = if (verified) null else infer(false)
        val candidate = try { infer(true) } catch (e: IllegalStateException) {
            fused = false
            log("SEPARATE native-error=${e.message}")
            return reference ?: infer(false)
        }
        if ((reference != null && !candidate.contentEquals(reference)) || candidate.any { !it.isFinite() }) {
            fused = false
            log("SEPARATE invalid-output")
            return reference ?: infer(false)
        }
        if (reference != null) {
            verified = true
            log("FUSED matchedSamples=${candidate.size}")
        }
        return candidate
    }
}

/** Only the independent inference pump waits here. Capture and playout keep their own audio clocks. */
internal class RvcBlockOrder {
    class Block(val samples: Int, val waitNs: Long)
    private val capacity = 3
    private val slots = java.util.concurrent.Semaphore(capacity)
    val pending get() = capacity - slots.availablePermits()

    fun acquire(samples: Int): Block {
        require(samples > 0)
        if (slots.tryAcquire()) return Block(samples, 0L)
        val start = System.nanoTime()
        slots.acquire()
        return Block(samples, System.nanoTime() - start)
    }

    /** Release-27 scheduling: only proceed when in-flight is below [cap] blocks, return null when full (callers drop the block and pad silence, never wait for a slot) */
    fun tryAcquire(samples: Int, cap: Int): Block? {
        require(samples > 0)
        if (pending >= cap.coerceIn(1, capacity)) return null
        return if (slots.tryAcquire()) Block(samples, 0L) else null
    }

    fun finish() {
        check(pending > 0)
        slots.release()
    }
}

internal enum class RvcTierStep { NONE, UNCROP, LARGER_MODEL }

/** Applying a live tier can stop inference while its graph reloads. Keep edits local until applied. */
internal data class RvcTierEdit(val selected: Int, val applied: Int = selected) {
    fun choose(tier: Int, defer: Boolean, apply: (Int) -> Unit): RvcTierEdit {
        val next = copy(selected = tier)
        return if (defer) next else next.commit(apply)
    }
    fun commit(apply: (Int) -> Unit): RvcTierEdit {
        if (selected == applied) return this
        apply(selected)
        return copy(applied = selected)
    }
}

/** Access under the engine's recovery lock. */
internal class RvcPressureWindow {
    private val events = ArrayDeque<Long>()
    fun clear() = events.clear()
    fun repeated(now: Long): Boolean {
        events.addLast(now)
        while (now - events.first() > 10_000_000_000L) events.removeFirst()
        if (events.size < 3) return false
        clear()
        return true
    }
}

/** The pump samples the capture FIFO after each admission. A full but draining cold-start FIFO is healthy. */
internal class RvcInputPace(private val rate: Int) {
    init { require(rate > 0) }
    private var block = 0
    private var beginNs = 0L
    private var previousNs = 0L
    private var startDepth = 0
    private var startLost = 0L
    private var intervals = 0
    private var late = 0
    var elapsedMs = 0L; private set
    var growthSamples = 0L; private set

    fun slowing(step: Int, depth: Int, lost: Long, nowNs: Long): Boolean {
        if (depth < step) { block = 0; return false }
        var pressured = false
        if (step == block) {
            val hopNs = step * 1_000_000_000L / rate
            if (nowNs - previousNs > hopNs) late++
            intervals++
            if (intervals == 3) {
                val elapsed = nowNs - beginNs
                elapsedMs = elapsed / 1_000_000L
                growthSamples = (depth - startDepth).toLong() + (lost - startLost)
                // Allow one capture tick of jitter. A single scheduling stall followed by recovery is not sustained.
                pressured = late >= 2 && elapsed > 3 * hopNs + 10_000_000L && growthSamples >= rate / 100
            }
        }
        if (step != block || intervals == 3) {
            block = step
            beginNs = nowNs
            startDepth = depth
            startLost = lost
            intervals = 0
            late = 0
        }
        previousNs = nowNs
        return pressured
    }
}

internal fun nextRvcTier(tier: Int, cropped: Boolean, blockMs: Int, protectStandard: Boolean = false): RvcTierStep = when {
    tier != 0 && tier != 3 && !(tier == 1 && protectStandard) -> RvcTierStep.NONE
    cropped -> RvcTierStep.UNCROP
    blockMs < 500 -> RvcTierStep.LARGER_MODEL
    else -> RvcTierStep.NONE
}

internal fun atLastRvcTier(tier: Int, blockMs: Int, noLargerModel: Boolean) =
    tier == 2 || blockMs >= 500 || noLargerModel

/** Compare completed speech at different hops. A discontinuity breaks the timing window. */
internal class RvcTierTrial(private val sampleRate: Int) {
    data class Rate(val audioMsPerSecond: Long, val lostMsPerSecond: Long, val endNs: Long)
    data class Decision(val keep: Boolean, val before: Rate, val after: Rate?, val reason: String)
    private data class Completion(val id: Long, val ns: Long, val lost: Long)
    private val window = ArrayDeque<Completion>(4)
    @Volatile private var standard: Rate? = null
    private var baseline: Rate? = null
    private var candidateStart = 0L
    private var windows = 0
    val testing get() = baseline != null

    fun reference(nowNs: Long) = standard?.takeIf { nowNs - it.endNs in 0..1_800_000_000L && it.audioMsPerSecond < 1000 }

    fun reset() {
        standard = null
        baseline = null
        candidateStart = 0L
        windows = 0
        window.clear()
    }

    fun begin(before: Rate) { reset(); baseline = before }

    fun observe(id: Long, nowNs: Long, hopMs: Int, lost: Long): Decision? {
        val before = baseline
        if ((before == null) != (hopMs == 300)) return null
        val previous = window.lastOrNull()
        if (previous != null && (id != previous.id + 1 || nowNs <= previous.ns || lost < previous.lost)) {
            window.clear()
            standard = null
        }
        if (window.size == 4) window.removeFirst()
        window.addLast(Completion(id, nowNs, lost))
        if (before != null && candidateStart == 0L) candidateStart = nowNs
        if (window.size < 4) {
            if (before != null && nowNs - candidateStart > 14_000_000L * hopMs) {
                reset()
                return Decision(false, before, null, "insufficient-contiguous-speech")
            }
            return null
        }
        val first = window.first()
        val elapsed = nowNs - first.ns
        val measured = Rate(3L * hopMs * 1_000_000_000L / elapsed,
            ((lost - first.lost).toDouble() * 1e12 / sampleRate / elapsed).toLong(), nowNs)
        if (before == null) { standard = measured; return null }
        val slowerIntervals = window.zipWithNext().count { (a, b) ->
            hopMs * 1_000_000_000L / (b.ns - a.ns) < before.audioMsPerSecond * 95 / 100
        }
        val slower = slowerIntervals >= 2 && measured.audioMsPerSecond < before.audioMsPerSecond * 95 / 100
        val faster = measured.audioMsPerSecond > before.audioMsPerSecond * 105 / 100
        val lossIncreased = measured.lostMsPerSecond > before.lostMsPerSecond
        windows++
        if (!slower && !(faster && !lossIncreased) && windows < 2) {
            window.clear(); window.addLast(Completion(id, nowNs, lost))
            return null
        }
        val keep = faster && !lossIncreased
        val reason = when { keep -> "faster"; slower -> "slower"; lossIncreased -> "capture-loss-increased"; else -> "no-clear-gain" }
        reset()
        return Decision(keep, before, measured, reason)
    }
}

/** A model/tier may change while this capture block is in flight. Both windows end at the same sample. */
internal fun fitRvcOutput(wave: FloatArray, needed: Int): FloatArray = when {
    wave.size == needed -> wave
    wave.size > needed -> wave.copyOfRange(wave.size - needed, wave.size)
    else -> FloatArray(needed).also { wave.copyInto(it, needed - wave.size) }
}

/**
 * Input queue cap (rt-overload, 2026-12-03): PR #3 replaced "drop block and pad silence when in-flight is full" with [RvcBlockOrder] backpressure + recording FIFO queueing,
 * under thermal throttling the queue grew all the way to 1.5-3 s, finally overwriting the recording ring (3 s) and randomly swallowing about 300 ms of original audio (RVC_CAPTURE_OVERRUN).
 * Here, once a block is assembled and takes an in-flight slot, look at untaken recording backlog: beyond [MAX_QUEUE_PERMILLE] per-mille of block length, drop whole blocks from the backlog front (oldest)
 * with [FADE_MS] ms fade-out / fade-in on both seam sides, never waiting until the recording ring is overwritten.
 *
 * The 1.5-block cap rationale (300 ms block = 450 ms, 500 ms block = 750 ms):
 *  - In steady pipeline operation pulls barely wait; at block assembly the backlog is only one recording callback (10-20 ms); 3-block in-flight backpressure occasionally makes a pull wait one extra block, backlog <= 1 block is normal;
 *  - Dropping at 1 block would turn single spikes (GC, core contention, occasional 466 ms synthesis in logs) into sentence breaks too; at 2+ blocks users already clearly hear "half a beat late";
 *  - 1.5 blocks + at most ~2 blocks in flight ≈ worst-case latency 1.1-1.4 s, below alpha.28/29 measured p95 1.5-1.8 s, and far from the 3 s recording ring.
 * Nothing is dropped within [GRACE_MS] ms of starting (cold-start first blocks are often slow, consistent with alpha.26's "allow 1 extra block within 2 s of start").
 * Each drop removes whole blocks: one pass pulls latency back within the cap without repeatedly nibbling small segments (each nibble is a seam).
 */
internal object RvcInputCap {
    const val MAX_QUEUE_PERMILLE = 1500
    const val FADE_MS = 10
    const val GRACE_MS = 2000L

    fun limitSamples(block: Int) = (block.toLong() * MAX_QUEUE_PERMILLE / 1000).toInt()

    /** Returns samples to drop (multiple of a whole block), 0 = drop nothing. [queued] = samples in the recording FIFO not yet taken */
    fun drop(queued: Int, block: Int, rate: Int, sinceStartMs: Long): Int {
        if (block <= 0 || rate <= 0 || sinceStartMs < GRACE_MS) return 0
        val limit = limitSamples(block)
        if (queued <= limit) return 0
        val fade = rate * FADE_MS / 1000
        var k = ((queued - limit + block - 1) / block).coerceAtLeast(1)
        // Leave fade samples before the seam for fade-out, at least fade samples after for fade-in
        while (k > 0 && queued - k.toLong() * block < 2L * fade) k--
        return k * block
    }
}

/**
 * NPU vocoder verification gray zone (rt-overload): when QnnVocoder's SNR falls in [LOW_DB, HIGH_DB) and is judged unavailable,
 * no longer fall straight back to the ORT int8 full graph (host-measured QDQ dec vs fp32 is only 0.2-13.5 dB); try NEON fp16 first (about 51-55 dB against fp32):
 * use it only when the NEON synthesis time measured at load fits the budget, otherwise still ORT. Below [LOW_DB] keep the original logic (auto follows benchmark, specified NPU falls to ORT).
 */
internal object RvcNpuGrey {
    const val LOW_DB = 15.0
    const val HIGH_DB = 20.0
    /** Parallel: synthesis <= block length x 75%; serial: feature + synthesis <= block length x 90%. Load-time benchmarks read optimistic (cold, exclusive), so leave 25% headroom */
    const val NEON_PARALLEL_PERMILLE = 750
    const val NEON_SERIAL_PERMILLE = 900

    enum class Choice { NOT_GREY, NEON, ORT }

    fun grey(snr: Double?) = snr != null && !snr.isNaN() && snr >= LOW_DB && snr < HIGH_DB

    fun keepsUp(neonMs: Long?, featMs: Long, blockMs: Int, serial: Boolean): Boolean {
        if (neonMs == null || neonMs <= 0 || blockMs <= 0) return false
        return if (serial) (featMs + neonMs) * 1000 <= blockMs.toLong() * NEON_SERIAL_PERMILLE
               else neonMs * 1000 <= blockMs.toLong() * NEON_PARALLEL_PERMILLE
    }

    fun choose(snr: Double?, neonMs: Long?, featMs: Long, blockMs: Int, serial: Boolean): Choice = when {
        !grey(snr) -> Choice.NOT_GREY
        keepsUp(neonMs, featMs, blockMs, serial) -> Choice.NEON
        else -> Choice.ORT
    }
}

/**
 * ADPF (PerformanceHint) target (rt-overload): alpha.27/PR #3 set the target to a whole block (300 ms), while the actual critical path is only about 190 ms,
 * the system seeing "1/3 headroom left" may actively downclock, and under thermal throttling the headroom is eaten first. Default changed to block length x [TIGHT_PERMILLE] per-mille:
 * measured feature-time p95/p50 ≈ 1.7 (170/294 ms), p50 landing at 60% of block length puts p95 just inside the block length, hence 60% (review report suggested 0.6).
 * No real-device A/B, so made reversible: advanced switch off = old behavior (target = whole block).
 */
internal object RvcAdpf {
    const val TIGHT_PERMILLE = 600
    fun targetNs(blockMs: Int, tight: Boolean): Long =
        if (blockMs <= 0) 0L else blockMs * 1_000_000L * (if (tight) TIGHT_PERMILLE else 1000) / 1000
    fun label(tight: Boolean) = if (tight) "block length ×${TIGHT_PERMILLE / 10}%" else "whole block"
}

/** "Actual vocoder backend" in the every-20-blocks summary (rt-overload): NPU / NEON fp16 / ORT int8 full graph (qdq) / ORT full graph (fp32, d8, compat) */
internal fun rvcBackendLabel(vocKind: String?, residentOrt: Boolean, graph: String?): String = when {
    vocKind == "NPU" && !residentOrt -> "NPU"
    vocKind == "NEON" && !residentOrt -> "NEON fp16"
    graph != null && graph.endsWith("_qdq.onnx") -> "ORT int8 full graph"
    else -> "ORT full graph"
}

/**
 * Scheduling method (alpha.31): auto = MediaTek uses PR #3 scheduling (system scheduling + joint-benchmark configuration + backlog/start handling + overload protection),
 * other models (Snapdragon, etc.) use alpha.27 scheduling (c29129b: pin to big cores, drop blocks by in-flight count, does not read PR #3 benchmark configurations, injection side does no PR #3 input trimming/start buffering).
 * Diagnostics: force release-27 / PR #3 under "AI -> Advanced -> Experimental". The defaults of the items below all follow the "actually effective scheduling method".
 */
object RvcSched {
    const val AUTO = 0
    const val A27 = 1
    const val PR3 = 2
    private const val MAGIC = 0x5A31

    fun usePr3(mode: Int, mediaTek: Boolean): Boolean = when (mode) { A27 -> false; PR3 -> true; else -> mediaTek }
    fun label(mode: Int): String = when (mode) { A27 -> "release-27 scheduling"; PR3 -> "PR #3 scheduling"; else -> "Auto" }
    fun pathLabel(pr3: Boolean): String = if (pr3) "PR #3 scheduling" else "release-27 scheduling"
    /** Input-backlog handling default: PR #3 path 3 blocks (silence first), release-27 path off (alpha.27 dropped no backlog) */
    fun defaultBacklog(pr3: Boolean): Int = if (pr3) RvcBacklog.CAP_3 else RvcBacklog.OFF
    /** ADPF tightening target default: PR #3 path on (block length 60%), release-27 path off (whole block, alpha.27 behavior) */
    fun defaultAdpfTight(pr3: Boolean): Boolean = pr3
    /** NPU verification gray-zone NEON fallback default: PR #3 path on, release-27 path off (alpha.27 had no such step) */
    fun defaultNpuGrey(pr3: Boolean): Boolean = pr3

    /** One int at the end of the tune Parcel: magic number + scheduling method + backlog handling + NPU-to-NEON fallback. Old shells do not read it, old apps do not send it -> all defaults */
    fun pack(mode: Int, backlog: Int, npuGrey: Boolean): Int =
        (MAGIC shl 16) or ((if (npuGrey) 1 else 0) shl 4) or ((backlog and 3) shl 2) or (mode and 3)
    /** Returns (scheduling method, backlog handling, NPU-to-NEON fallback); null when not this format */
    fun unpack(v: Int): Triple<Int, Int, Boolean>? {
        if (v ushr 16 != MAGIC) return null
        val mode = v and 3; val backlog = (v shr 2) and 3
        if (mode > PR3 || !RvcBacklog.valid(backlog)) return null
        return Triple(mode, backlog, (v shr 4) and 1 != 0)
    }
}

/**
 * Input backlog handling (alpha.31, replacing alpha.30's fixed "drop oldest over 1.5 blocks" [RvcInputCap]):
 * when recording backlog exceeds 1.5 blocks ([silenceTrigger]) (1) first compress inter-sentence silence inside the backlog (below the silence threshold, continuous >= [MIN_RUN_MS] segments, keeping [KEEP_MS] at both ends), targeting leveling to 1 block;
 * (2) if still over the cap after compression, drop speech segments (oldest whole blocks in the backlog, seam fade-out/fade-in), counted and logged separately.
 * Modes: [OFF] no handling (alpha.27 behavior) / [CAP_1_5] cap 1.5 blocks / [CAP_3] cap 3 blocks (silence first). No handling within [GRACE_MS] of start.
 */
object RvcBacklog {
    const val OFF = 0
    const val CAP_1_5 = 1
    const val CAP_3 = 2
    const val FADE_MS = 10
    const val GRACE_MS = 2000L
    const val FRAME_MS = 10
    /** Compress only silence segments >=200 ms (inter-sentence pauses); short inter-word pauses untouched */
    const val MIN_RUN_MS = 200
    /** Keep 60 ms at both ends of each silence segment: the compressed pause is at least ~120 ms, so two sentences never glue together */
    const val KEEP_MS = 60

    /** alpha.8 (ph-1645): when the target app is not recording, or within [HOLD_AFTER_OPEN_MS] after mic-open, relax the speech-segment cap to [HOLD_LIMIT_MS] (compress silence only, never drop speech),
     * so words spoken before pressing the voice key are not dropped as "oldest backlog"; beyond this still drop (preventing unbounded backlog) */
    const val HOLD_LIMIT_MS = 2500   // The input ring micRing is only 3 s; larger becomes ring-overwrite dropping the oldest
    const val HOLD_AFTER_OPEN_MS = 2000L
    fun holdSamples(rate: Int): Int = rate * HOLD_LIMIT_MS / 1000
    /** [rec] target recording count (-1 = unknown / not applicable); [sinceOpenMs] milliseconds since the most recent mic-open (0->>=1), Long.MAX_VALUE when none */
    fun hold(rec: Int, sinceOpenMs: Long): Boolean = rec == 0 || (rec > 0 && sinceOpenMs < HOLD_AFTER_OPEN_MS)

    fun valid(mode: Int) = mode in OFF..CAP_3
    fun label(mode: Int): String = when (mode) { CAP_1_5 -> "1.5 blocks"; CAP_3 -> "3 blocks (silence only first)"; else -> "Off" }
    fun limitSamples(mode: Int, block: Int): Int = when (mode) { CAP_1_5 -> block * 3 / 2; CAP_3 -> block * 3; else -> Int.MAX_VALUE }

    /**
     * Backlog at which silence compression starts: 1.5 blocks. "3 blocks (silence only first)" compresses silence only between 1.5-3 blocks without dropping speech, dropping speech only beyond 3 blocks;
     * "1.5 blocks" uses 1.5 blocks for both. (If silence were compressed only at the cap, a sentence longer than the cap leaves the backlog all speech, leaving nothing to compress but dropping speech.)
     */
    fun silenceTrigger(mode: Int, block: Int): Int = minOf(limitSamples(mode, block), block * 3 / 2)

    /** Amount of silence to compress (level back to 1 block when backlog exceeds [silenceTrigger]); 0 = no handling */
    fun silenceWant(mode: Int, queued: Int, block: Int, sinceStartMs: Long): Int {
        if (mode == OFF || block <= 0 || sinceStartMs < GRACE_MS || queued <= silenceTrigger(mode, block)) return 0
        return queued - block
    }

    /** Backlog still [queued] after silence compression: speech samples to drop (whole-block multiple); 0 when within cap or no room for fade-in/fade-out */
    fun speechDrop(mode: Int, queued: Int, block: Int, rate: Int, sinceStartMs: Long, hold: Boolean = false): Int {
        if (mode == OFF || block <= 0 || rate <= 0 || sinceStartMs < GRACE_MS) return 0
        val limit = if (hold) maxOf(limitSamples(mode, block), holdSamples(rate)) else limitSamples(mode, block)
        if (queued <= limit) return 0
        val fade = rate * FADE_MS / 1000
        var k = ((queued - limit + block - 1) / block).coerceAtLeast(1)
        while (k > 0 && queued - k.toLong() * block < 2L * fade) k--
        return k * block
    }

    /**
     * Find compressible silence segments in pcm[keepHead, size). Per [frame]-sample frame compute mean-square energy (dBFS, same scheme as the silence threshold),
     * segments whose continuous silent frames total >= [minRun] drop their middle part after removing [keep] at both ends; oldest segments compress first, total never exceeds [want].
     * Returns ascending, non-overlapping [start, end) (pcm indices)
     */
    fun planSilence(pcm: ShortArray, keepHead: Int, want: Int, frame: Int, thresholdDb: Float, minRun: Int, keep: Int): List<IntRange> {
        require(frame > 0 && minRun >= 0 && keep >= 0 && keepHead >= 0)
        if (want <= 0 || pcm.size - keepHead < minRun) return emptyList()
        val thr = Math.pow(10.0, thresholdDb / 10.0) * 32768.0 * 32768.0
        val cuts = ArrayList<IntRange>()
        var left = want
        var pos = keepHead
        var runStart = -1
        fun close(end: Int) {
            if (runStart < 0) return
            val len = end - runStart
            if (len >= minRun && len > 2 * keep && left > 0) {
                val a = runStart + keep
                val b = minOf((end - keep).toLong(), a.toLong() + left).toInt()
                if (b > a) { cuts += a until b; left -= b - a }
            }
            runStart = -1
        }
        while (pos + frame <= pcm.size && left > 0) {
            var e = 0.0
            for (i in pos until pos + frame) { val x = pcm[i].toDouble(); e += x * x }
            if (e / frame < thr) { if (runStart < 0) runStart = pos } else close(pos)
            pos += frame
        }
        close(pos)
        return cuts
    }

    /** Remove [cuts], fading out [fade] samples before each seam and in [fade] samples after (seams sit in silence, the fade only guards against accidental clicks) */
    fun applyCuts(pcm: ShortArray, cuts: List<IntRange>, fade: Int): ShortArray {
        if (cuts.isEmpty()) return pcm
        val removed = cuts.sumOf { it.last - it.first + 1 }
        val out = ShortArray(pcm.size - removed)
        var src = 0; var dst = 0
        val joins = ArrayList<Int>()
        for (c in cuts) {
            val n = c.first - src
            System.arraycopy(pcm, src, out, dst, n); dst += n
            joins += dst
            src = c.last + 1
        }
        System.arraycopy(pcm, src, out, dst, pcm.size - src)
        for (j in joins) {
            for (i in 0 until fade) {
                val o = j - fade + i
                if (o >= 0) out[o] = (out[o] * (fade - i) / (fade + 1)).toShort()
                val p = j + i
                if (p < out.size) out[p] = (out[p] * (i + 1) / (fade + 1)).toShort()
            }
        }
        return out
    }
}

/**
 * alpha.27 in-flight block cap (c29129b pumpLoop, reused verbatim by "release-27 scheduling"): within 2 s of start, or with steady-state headroom, allow 3 blocks in flight, otherwise 2;
 * when in-flight is full, drop this block and pad one block of silence (never queue waiting for a slot, so latency never piles up further)
 */
internal object Rvc27Admit {
    fun cap(sinceStartNs: Long, steadyHeadroom: Boolean): Int = if (sinceStartNs < 2_000_000_000L || steadyHeadroom) 3 else 2
    /** Steady-state headroom: recent-window (>=8 blocks) feature / synthesis medians both at most 75% of block length */
    fun headroom(featP50: Long, synP50: Long, samples: Int, blockMs: Int): Boolean =
        samples >= 8 && featP50 <= blockMs * 3 / 4 && synP50 <= blockMs * 3 / 4
}

/**
 * Retained judgement when a downgrade trial ends on "insufficient evidence" (after-211).
 *
 * Background (kadun-0000, Xiaomi 23046PNC9C MediaTek MT6896): 300 ms tier synthesis p50≈340 ms, continuously over budget and breaking streams, auto-downgraded to 500 ms, but
 * the user happened not to speak continuously, [RvcTierTrial] could not gather 4 consecutive completed blocks, and after 14 block lengths it reverted to 300 ms on insufficient-contiguous-speech,
 * so it stayed all night on the 300 ms tier it could not keep up with. Here, at the moment the trial starts, snapshot the original tier's over-budget / stream-break state: when the trial ends on insufficient evidence
 * while the original tier was already continuously over budget before the trial, do not revert -- keep the larger block length (reason=[REASON]). Still revert normally when measured "slower / no gain / more breaks".
 *
 * Judgement (original tier's inference blocks only, silence-skipped blocks excluded):
 *  - Samples: the most recent [MAX_BLOCKS] inference blocks within [MAX_AGE_MS], at least [MIN_BLOCKS] of them;
 *  - Over-budget block = critical path (parallel takes slower of feature/synthesis, serial takes sum, same scheme as "throughput over budget") > block length;
 *  - Continuously over budget: over-budget block share >= [OVER_PERMILLE] per-mille (i.e. critical-path median already exceeds block length);
 *  - Or: stream breaks / dropped blocks >= [MIN_TROUBLES] within the recent [TROUBLE_WINDOW_MS] ms, and over-budget share >= [TROUBLE_OVER_PERMILLE] per-mille.
 */
internal class RvcTierOverload {
    data class Snapshot(val blockMs: Int, val samples: Int, val overBudget: Int, val workP50: Long, val troubles: Int) {
        val overloaded: Boolean get() = overloaded(samples, overBudget, troubles)
        fun line() = "standardBlockMs=$blockMs standardBlocks=$samples standardOverBudget=$overBudget standardWorkP50Ms=$workP50 " +
            "standardTroubles60s=$troubles standardOverloaded=$overloaded"
    }

    companion object {
        const val MAX_BLOCKS = 30
        const val MAX_AGE_MS = 120_000L
        const val MIN_BLOCKS = 8
        const val OVER_PERMILLE = 500
        const val TROUBLE_WINDOW_MS = 60_000L
        const val MIN_TROUBLES = 3
        const val TROUBLE_OVER_PERMILLE = 250
        const val INSUFFICIENT = "insufficient-contiguous-speech"
        const val REASON = "insufficient-speech-standard-overloaded"

        fun overloaded(samples: Int, overBudget: Int, troubles: Int): Boolean =
            samples >= MIN_BLOCKS && (overBudget * 1000L >= samples.toLong() * OVER_PERMILLE ||
                (troubles >= MIN_TROUBLES && overBudget * 1000L >= samples.toLong() * TROUBLE_OVER_PERMILLE))

        /** When a trial ends with [reason] asking for revert: true = keep the larger block length */
        fun hold(reason: String, before: Snapshot?): Boolean = reason == INSUFFICIENT && before?.overloaded == true
    }

    private class Done(val ms: Long, val blockMs: Int, val workMs: Long)
    private val blocks = ArrayDeque<Done>()
    private val troubles = ArrayDeque<Long>()

    @Synchronized fun clear() { blocks.clear(); troubles.clear() }

    /** One inference block completed: [workMs] = critical-path time */
    @Synchronized fun block(nowMs: Long, blockMs: Int, workMs: Long) {
        blocks.addLast(Done(nowMs, blockMs, workMs))
        while (blocks.size > 4 * MAX_BLOCKS) blocks.removeFirst()
    }

    /** One stream break / dropped block */
    @Synchronized fun trouble(nowMs: Long) {
        troubles.addLast(nowMs)
        while (troubles.size > 64) troubles.removeFirst()
    }

    /**
     * 2.1.4-alpha.1 (see PR #5): MediaTek requires "sustained overload" before swapping from 300 ms to a longer block -- recording backlog growing, or [snapshot] judging overloaded.
     * A few breaks from a burst of foreground preemption / cold-start jank no longer directly load a longer-block model (loading itself janks briefly, latency ~200 ms higher after swapping).
     */
    fun canTryLarger(nowMs: Long, blockMs: Int, captureGrowing: Boolean): Boolean =
        captureGrowing || snapshot(nowMs, blockMs).overloaded

    @Synchronized fun snapshot(nowMs: Long, blockMs: Int): Snapshot {
        val recent = blocks.filter { it.blockMs == blockMs && nowMs - it.ms in 0..MAX_AGE_MS }.takeLast(MAX_BLOCKS)
        val works = recent.map { it.workMs }.sorted()
        val p50 = if (works.isEmpty()) 0L else works[works.size / 2]
        val t = troubles.count { nowMs - it in 0..TROUBLE_WINDOW_MS }
        return Snapshot(blockMs, recent.size, recent.count { it.workMs > blockMs }, p50, t)
    }
}

/**
 * Record of a successful in-session downgrade (trial KEEP, or [RvcTierOverload] judged retained) in the same voice-conversion session (after-211): [from] = original tier synthesizer, [to] = downgraded synthesizer.
 * The injection service keeps it until the user stops conversion (or changes voice/timbre); when parameters change and reload the model meanwhile, auto tier would originally pick [from], so swap directly to [to] instead of retrying from 300 ms.
 */
internal data class RvcSessionTier(val from: String, val to: String, val toBlockMs: Int) {
    /** Whether, when this load originally selected [chosen] (auto tier, no benchmark configuration, not a performance test), to use [to] instead */
    fun applies(chosen: String?, tier: Int, fixedProfile: Boolean, force: Boolean, toAvailable: Boolean): Boolean =
        chosen == from && to != from && tier == 0 && !fixedProfile && !force && toAvailable
}

/**
 * mtknpu8: when auto tier directly uses advanced 0.25s. Benchmark values are post-warmup standalone measurements (in realtime other threads still contend), so leave half headroom:
 * parallel (feature/synthesis on separate threads) looks at slower segment <= 50% of the 250 ms block length; serial looks at sum of both <= 70%. Missing benchmark values (<= 0) change nothing.
 */
internal object RvcAutoCut {
    const val BLOCK_MS = 250
    fun fits(featMs: Long, synMs: Long, serial: Boolean): Boolean {
        if (featMs <= 0 || synMs <= 0) return false
        return if (serial) featMs + synMs <= BLOCK_MS * 7 / 10 else maxOf(featMs, synMs) <= BLOCK_MS / 2
    }
}
