package com.taocrypt.micmask

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Voiceprint gate (real-time AI voice change, runs in the shell injection process): layered after the silence gate.
 *
 * Judges only blocks the silence gate passed: take the last [LOOKBACK_S] seconds (48k dry voice), strip silence ([SpeakerFbank.voicedOnly]), use only the last [WIN_S] seconds of voiced audio,
 * decimate to 16k, compute the CAM++ embedding, and take cosine similarity against the enrolled voiceprint. Decisions by [VpDecision] (2.1.1-alpha.6):
 *  - last-2-scores smoothing + dual-threshold hysteresis: smoothed score >= pass threshold (user slider, default [DEFAULT_THR]) -> user; < block threshold (pass - 0.07) -> someone else; in between, keep the previous verdict;
 *  - hold-over of [HOLD_MS] (audio time) after a user verdict;
 *  - voiced duration below [MIN_SPEECH_MS] (same per-window requirement as enrollment) -> insufficient evidence, pass;
 *  - blocks judged as someone else are no longer fully silenced; LiveRvc synthesizes them as usual and then attenuates by [ATTEN_DB] (ramped), so a mistaken user verdict does not drop words entirely.
 *  - Not every block is computed: when stably judged as the user, adjacent voiced blocks alternate "compute / reuse"; when not user-like, recompute every block (reusing the previous result if it is still running);
 *  - Computation runs on a dedicated thread (1-thread ORT) in parallel with this block's HuBERT/RMVPE; the result is collected before synthesis (waiting at most [WAIT_MS]);
 *  - Model missing / load failure -> log once and pass everything (feature unavailable, voice changing unaffected).
 * One summary log every [STAT_S] seconds; each computation's score / smoothed score / voiced duration / level goes to the detailed log (L.m).
 *
 * Threads: [feed]/[mark] on the capture thread (live-pump), [begin]/[pass] on the feature thread (live-feat, single thread), computation on live-vp.
 */
class SpeakerGate(private val modelFile: () -> File?) {
    companion object {
        const val SR = 48000
        /** Cap (seconds) on voiced audio used for scoring; each enrollment embedding window is this long too */
        const val WIN_S = 1.5f
        /** Look-back range (seconds) for finding voiced segments */
        const val LOOKBACK_S = 2.0f
        /**
         * Default pass threshold 0.35 (same as the old single threshold), block threshold = pass - 0.07 = 0.28 (hysteresis). Avoid high absolutes like 0.45:
         * measured distributions differ widely -- MT6896 (alpha.4): user 0.36-0.59, others up to 0.46; SM8650 (vivo V2329A): user down to 0.33, others up to 0.24.
         * At 0.35/0.28 on SM8650 the user is basically never attenuated and others basically always are; on MT6896 high-scoring others still leak through, so the user must raise it themselves
         */
        const val DEFAULT_THR = 0.35f
        const val HOLD_MS = 700
        /** Minimum voiced duration (both scoring and enrollment windows; same on both sides) */
        const val MIN_SPEECH_MS = 800
        /** Attenuation (dB) when judged as someone else; <= -60 counts as silence (old behavior: no synthesis, whole block silenced) */
        const val ATTEN_DB = -20f
        const val WAIT_MS = 200L
        const val THREADS = 1
        const val STAT_S = 10
        private const val WIN = (SR * WIN_S).toInt()
        private const val LOOK = (SR * LOOKBACK_S).toInt()
        private const val RING = SR * 3
        /** Previous result is reusable only if at most this many samples old (0.7 s) */
        private const val REUSE_MAX = SR * 7 / 10
        /** Results older than this (1.5 s) are discarded; the next block re-judges */
        private const val STALE = SR * 3 / 2

        /**
         * Compute per-window enrollment embeddings from a 48k recording (shared by in-App and while-changing enrollment): strip silence first, then take [WIN_S] windows at 0.5 s steps over the voiced audio;
         * each window has >= [MIN_SPEECH_MS] voiced (silence already stripped, the whole window is voiced). Returns each window's L2-normalized embedding
         */
        fun enrollEmbeddings(e: SpeakerEmbedder, x48: FloatArray, floorDb: Float): List<FloatArray> {
            val v = SpeakerFbank.voicedOnly(x48, SR, floorDb)
            val y = v.x
            val embs = ArrayList<FloatArray>()
            val minLen = SR * MIN_SPEECH_MS / 1000
            if (y.size < minLen) return embs
            val hop = SR / 2
            var s = 0
            while (s + WIN <= y.size) {
                e.embed(SpeakerFbank.decim3(y.copyOfRange(s, s + WIN)))?.let { embs += SpeakerFbank.normalize(it) }
                s += hop
            }
            // Less than one full voiced window but meets the minimum voiced duration: compute the whole segment as one
            if (embs.isEmpty()) e.embed(SpeakerFbank.decim3(y))?.let { embs += SpeakerFbank.normalize(it) }
            return embs
        }

        /** after-211: measured similarities of the user's voice after enrollment (for [VpSuggest] threshold suggestions), one instance in the shell process, survives engine rebuilds */
        val calib = VpCalib()
        /** Fingerprint of the most recently configured voiceprint ([VpCalib.keyOf]); null when there is none */
        @Volatile var calibKey: Int? = null; private set
        /** Similarities collected for the current voiceprint (sent back to the App via TX_VP_ENROLL op=3) */
        fun calibNow(): List<Float> = calibKey?.let { calib.snapshot(it) } ?: emptyList()

        /** Per-window embeddings -> (reference embedding, self-consistency) */
        fun meanRef(embs: List<FloatArray>): Pair<FloatArray, Float> {
            val mean = FloatArray(SpeakerEmbedder.DIM)
            for (v in embs) for (i in mean.indices) mean[i] += v[i] / embs.size
            val ref = SpeakerFbank.normalize(mean)
            return ref to embs.map { SpeakerFbank.cosine(it, ref) }.average().toFloat()
        }
    }

    @Volatile private var enabled = false
    @Volatile var threshold = DEFAULT_THR; private set
    /** Block threshold (pass threshold - 0.07) */
    val blockThreshold: Float get() = VpDecision.thresholds(threshold).second
    @Volatile private var ref: FloatArray? = null
    @Volatile private var refKey = 0
    @Volatile private var broken = false
    val active: Boolean get() = enabled && ref != null && !broken
    private val dec = VpDecision(DEFAULT_THR, VpDecision.thresholds(DEFAULT_THR).second, SR.toLong() * HOLD_MS / 1000, STALE.toLong())

    /** Switch / threshold (pass threshold) / enrolled voiceprint (null = none); adjustable anytime, takes effect immediately */
    fun configure(on: Boolean, thr: Float, emb: FloatArray?) {
        val r = emb?.takeIf { it.size == SpeakerEmbedder.DIM }?.let { SpeakerFbank.normalize(it) }
        val was = active
        enabled = on; threshold = thr.coerceIn(0.05f, 0.95f); ref = r
        if (r != null) { refKey = VpCalib.keyOf(r); calibKey = refKey }
        val (p, b) = VpDecision.thresholds(threshold); dec.passThr = p; dec.blockThr = b
        if (on && emb != null && r == null) L.w("声纹门限：声纹维度 ${emb.size} ≠ ${SpeakerEmbedder.DIM}，忽略（请重新录入）")
        if (active != was || on) L.i("声纹门限：${if (active) "开" else "关"} 放行阈值=${"%.2f".format(p)} 拦截阈值=${"%.2f".format(b)} 拖尾=${HOLD_MS}ms " +
            "压低=${ATTEN_DB.toInt()}dB 声纹=${if (r != null) "已录入" else "未录入"}${if (broken) "（模型不可用）" else ""}")
        if (active) warm()
    }

    // ---------------------------------------------------------------- dry-voice ring buffer (48k)
    private val ring = FloatArray(RING)
    private var total = 0L   // samples written so far (guarded by the ring lock)

    fun feed(pcm: ShortArray) = synchronized(ring) {
        for (v in pcm) { ring[(total % RING).toInt()] = v / 32768f; total++ }
    }
    fun mark(): Long = synchronized(ring) { total }
    private fun window(end: Long, len: Int = LOOK): FloatArray = synchronized(ring) {
        val e = minOf(end, total); val s = e - len
        FloatArray(len) { i -> val p = s + i; if (p < 0 || p < total - RING) 0f else ring[(p % RING).toInt()] }
    }

    // ---------------------------------------------------------------- compute thread
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "live-vp").apply { isDaemon = true } }
    private var emb: SpeakerEmbedder? = null   // used only on the live-vp thread

    private fun warm() { if (emb == null && !broken) runCatching { exec.execute { load() } } }
    private fun load(): SpeakerEmbedder? {
        emb?.let { return it }
        if (broken) return null
        val f = modelFile()
        if (f == null || !f.isFile) { broken = true; L.w("声纹门限：缺模型 ${SpeakerEmbedder.MODEL}（在设置里打开声纹门限会自动下载），本次不拦截"); return null }
        return runCatching {
            val t = System.nanoTime()
            SpeakerEmbedder(f, THREADS).also { emb = it; L.i("声纹门限：模型已加载 ${f.length() shr 20}MB 用时 ${(System.nanoTime() - t) / 1_000_000}ms 线程=$THREADS") }
        }.onFailure { broken = true; L.e("声纹门限：模型加载失败，本次不拦截", it) }.getOrNull()
    }

    /** One computation's result: sim=null means insufficient voiced duration (no evidence); [levelDb] = voiced-segment level */
    class Res(val end: Long, val sim: Float?, val speechMs: Int, val costMs: Long, val levelDb: Float)

    // ---------------------------------------------------------------- decision state (read/written only on the feature thread)
    private var pending: Future<Res>? = null
    private var lastSim = Float.NaN
    private var lastPos = -1L
    private var justComputed = false
    // summary
    private var stT = 0L
    private val stSim = ArrayList<Float>(); private val stCost = ArrayList<Long>(); private val stLv = ArrayList<Float>()
    private var stPass = 0; private var stHold = 0; private var stBlock = 0; private var stOnset = 0; private var stNoEv = 0
    var blocked = 0L; private set

    fun reset() {
        pending = null; lastSim = Float.NaN; lastPos = -1L; justComputed = false; dec.reset()
        synchronized(ring) { total = 0L; java.util.Arrays.fill(ring, 0f) }
        stT = System.nanoTime(); stSim.clear(); stCost.clear(); stLv.clear(); stPass = 0; stHold = 0; stBlock = 0; stOnset = 0; stNoEv = 0; blocked = 0
        // Model was missing: look again on restart (may have just finished downloading / just been transferred in)
        if (broken && emb == null) broken = false
        if (active) warm()
    }

    /**
     * Called when a block starts processing (silence gate already passed it). [end] = this block's end position on [mark], [loud] = this block really has voice (not a silence hold-over),
     * [floorDb] = silence threshold, used to strip silence and count voiced duration. Submits to live-vp when computation is needed, otherwise reuses the last result.
     */
    fun begin(end: Long, loud: Boolean, floorDb: Float) {
        if (!active) return
        pending?.let { p -> if (!p.isDone) return }   // previous computation still running: reuse for this block
        pending?.let { p -> runCatching { p.get() }.getOrNull()?.let { apply(it) } }; pending = null
        // Reuse only right after a fresh computation judged as the user; recompute every block when not user-like
        val reuse = justComputed && lastPos >= 0 && end - lastPos <= REUSE_MAX && dec.passing && lastSim >= dec.passThr
        if (!loud || reuse) { justComputed = false; return }
        justComputed = true
        val thr = floorDb
        pending = runCatching {
            exec.submit<Res> {
                val t0 = System.nanoTime()
                val v = SpeakerFbank.voicedOnly(window(end), SR, thr, maxMs = (WIN_S * 1000).toInt())
                if (v.speechMs < MIN_SPEECH_MS) return@submit Res(end, null, v.speechMs, (System.nanoTime() - t0) / 1_000_000, v.levelDb)
                val e = load()?.embed(SpeakerFbank.decim3(v.x))
                val r = ref
                val sim = if (e != null && r != null) SpeakerFbank.cosine(r, e) else null
                Res(end, sim, v.speechMs, (System.nanoTime() - t0) / 1_000_000, v.levelDb)
            }
        }.getOrNull()
    }

    private fun apply(r: Res) {
        if (r.sim == null) {
            stOnset++
            L.m("声纹 计算：证据不足 有声=${r.speechMs}ms 电平=${"%.0f".format(r.levelDb)}dB 耗时=${r.costMs}ms")
            return
        }
        lastSim = r.sim; lastPos = r.end
        val sm = dec.add(r.end, r.sim)
        stSim += r.sim; stCost += r.costMs; stLv += r.levelDb
        val n = calib.note(refKey, r.sim)
        if (n == VpSuggest.MIN_SAMPLES || n == 60 || n == VpSuggest.MAX_SAMPLES) VpSuggest.suggest(calib.snapshot(refKey))?.let { sg ->
            L.i("声纹 建议阈值：录入后实测 ${sg.n} 次相似度 低分位P10=${"%.2f".format(sg.low)} 中位=${"%.2f".format(sg.median)} → 建议放行阈值 ${"%.2f".format(sg.thr)}" +
                "${if (sg.clamp < 0) "（已到下限 ${VpSuggest.LO}）" else if (sg.clamp > 0) "（已到上限 ${VpSuggest.HI}）" else ""}，当前放行阈值 ${"%.2f".format(dec.passThr)}（不自动修改，在声纹设置里一键采用）")
        }
        L.m("声纹 计算：分数=${"%.2f".format(r.sim)} 平滑=${"%.2f".format(sm)} 判定=${if (dec.passing) "本人" else "他人"} 有声=${r.speechMs}ms " +
            "电平=${"%.0f".format(r.levelDb)}dB 耗时=${r.costMs}ms（放行 ${"%.2f".format(dec.passThr)} / 拦截 ${"%.2f".format(dec.blockThr)}）")
    }

    /** Called before synthesis: true = pass (normal level), false = judged as someone else (attenuate). [end] as in [begin] */
    fun pass(end: Long): Boolean {
        if (!active) return true
        pending?.let { p ->
            val r = runCatching { p.get(WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            if (r != null) { apply(r); pending = null }
            else if (p.isDone) pending = null   // computation threw
        }
        val ok = when (dec.decide(end)) {
            VpDecision.Verdict.PASS -> { stPass++; true }
            VpDecision.Verdict.HOLD -> { stHold++; true }
            VpDecision.Verdict.NO_EVIDENCE -> { stNoEv++; true }   // insufficient evidence / not computed yet: pass
            VpDecision.Verdict.BLOCK -> { stBlock++; blocked++; false }
        }
        summary()
        return ok
    }

    private fun summary() {
        val now = System.nanoTime()
        if (now - stT < STAT_S * 1_000_000_000L) return
        stT = now
        if (stPass + stHold + stBlock + stNoEv == 0) return
        val c = stCost.sorted()
        L.i("声纹 ${STAT_S}s：相似度 均值=${if (stSim.isEmpty()) "-" else "%.2f".format(stSim.average())} 最低=${stSim.minOrNull()?.let { "%.2f".format(it) } ?: "-"} " +
            "最高=${stSim.maxOrNull()?.let { "%.2f".format(it) } ?: "-"} 放行阈值=${"%.2f".format(dec.passThr)} 拦截阈值=${"%.2f".format(dec.blockThr)} " +
            "有声电平 均值=${if (stLv.isEmpty()) "-" else "%.0f".format(stLv.average())}dB | 计算 ${c.size} 次 耗时 p50=${c.getOrNull(c.size / 2) ?: 0}ms 最大=${c.lastOrNull() ?: 0}ms | " +
            "放行 ${stPass + stNoEv} 块（拖尾 $stHold，无新分数 $stNoEv） 压低 $stBlock 块 证据不足 $stOnset 次 | 压低累计 $blocked")
        stSim.clear(); stCost.clear(); stLv.clear(); stPass = 0; stHold = 0; stBlock = 0; stOnset = 0; stNoEv = 0
    }

    fun close() {
        // A native embed call may outlive WAIT_MS, especially when many candidate engines load in succession.
        exec.shutdown()
        awaitNativeWork { exec.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS) }
        runCatching { emb?.close() }; emb = null
    }
}
