package com.taocrypt.micmask

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import micmask.core.Fcpe
import micmask.core.FcpeMel
import com.taocrypt.micmask.OrtLoad.closeOwned
import micmask.core.BenchmarkSpeech
import micmask.core.CaptureWindow
import micmask.core.CpuPolicy
import micmask.core.Mel
import micmask.core.Resampler
import micmask.core.Rmvpe
import com.taocrypt.micmask.inject.MicInjector
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Streaming RVC (48k streaming model).
 *
 * One step every 0.3 s: take the most recent 1.0 s of real-mic audio -> HuBERT + RMVPE -> streaming net_g
 * (synthesizes only the last 0.35 s) -> 50 ms crossfade with the tail of the previous block -> push back to shell injection.
 * The two pipeline stages (feature thread / synthesis thread) run in parallel; throughput is whichever stage is slower.
 *
 * Model: standard name micmask_stream_d8.onnx (per-voice files are <voice>_stream_d8.onnx), inputs phone[1,100,768]
 * pitch[1,100] pitchf[1,100], output [1,1,16800] @48k.
 */
class LiveRvc(private val open0: (String) -> Any?) {
    /** Phase locking (effective on reload): swap the synthesizer for the PhaseLock-rewritten version */
    @Volatile var phaseLock = false
    /** Loudness following 0..1 (RVC rms_mix_rate takes 1-x): pull the output volume envelope toward the original voice */
    @Volatile var rmsFollow = 0f
    /** Formant shift (semitones, -6..6): pitch unchanged, shifts only the voice's formants */
    @Volatile var formant = 0f
    /** Formant algorithm: [FORMANT_PSOLA] (default, pitch-synchronous overlap-add in post(), voiced frames only) / [FORMANT_ENV] (experimental: true envelope warp,
     * see core FormantEnvShifter; includes unvoiced consonants, costs more CPU, adds 30 ms algorithm latency). Effective immediately */
    @Volatile var formantAlgo = FORMANT_PSOLA
    /** Streaming shifter for the envelope algorithm: applied in emit() to the continuous output stream after crossfade (synthesis thread) */
    private val fenv = micmask.core.FormantEnvShifter(SR)
    private var fenvBuf = FloatArray(0)
    /** Extra latency currently added by the envelope algorithm (ms, 0 when bypassed); perf() reports it to the App for the "approx. latency" figure */
    @Volatile private var fenvLatMs = 0
    private var fenvLogged = false
    /** Input/output noise reduction (TorchGate-style spectral gating, alpha.7); effective immediately */
    @Volatile var denoiseIn = false
    @Volatile var denoiseOut = false
    private val tgIn = TorchGate(SR)
    private val tgOut = TorchGate(SR)
    /** Noise-reduced input window (read/written only on the feature thread), same length and alignment as history */
    private val dnHist = FloatArray(WIN48)
    private var dnFresh = true
    /** Samples history advanced since the last submit (written by the capture thread, taken away at submit time) */
    private var sinceSub = 0
    @Volatile private var ph0Now = 0f
    private fun open(n: String): Any? {
        val f = open0(n)
        if (!phaseLock || f !is File || n == ModelStore.HUBERT || n == ModelStore.RMVPE || n == ModelStore.FCPE) return f
        // Rewrite only the synthesizer ONNX: non-.onnx files such as the retrieval index (*_stream_index.bin) pass through unchanged (previously every start reported wire 6 and re-read the whole file)
        if (!f.name.endsWith(".onnx", ignoreCase = true)) return f
        return PhaseLock.prepare(f) ?: f
    }

    /** Audio in/out: read/write the ring buffer directly in the shell process */
    interface Io { fun pull(max: Int): ShortArray; fun push(pcm: ShortArray) }
    interface BufferedIo : Io {
        fun queuedInputSamples(): Int
        fun overwrittenInputSamples(): Long
        fun silencePaceCredit(blockSamples: Int): Int = 0
        fun firstSpeechOutputSamples(): Int? = null
        /** Input queue cap ([RvcInputCap]): keep the first keepHead samples of the backlog, drop the following drop samples, fade the seam by fade samples; returns the number of samples actually dropped */
        fun dropQueuedInput(keepHead: Int, drop: Int, fade: Int): Int = 0
        /** Input backlog handling ([RvcBacklog], alpha.31): keep the first keepHead samples of the backlog, compress inter-sentence silence below thresholdDb after them, at most want samples; returns the number of samples actually removed */
        fun compressQueuedSilence(keepHead: Int, want: Int, thresholdDb: Float, fade: Int): Int = 0
    }
    @Volatile var io: Io? = null
    /**
     * Per-block completion callback (round 6, for inference-node timing points of the transit module; default null does not affect local conversion): [inEnd] = this block's input end position in the "pulled samples" counter,
     * [len] = block length (samples), [tAvailNs]/[tStartNs]/[tEndNs] = block assembled / inference started / output pushed (System.nanoTime), [gated] = silence block (no inference). Called back on the synthesis thread
     */
    @Volatile var blockTrace: ((inEnd: Long, len: Int, tAvailNs: Long, tStartNs: Long, tEndNs: Long, gated: Boolean) -> Unit)? = null
    private var pulledTotal = 0L

    // Tier is decided by the selected synthesizer: standard LEN=35 (one step every 0.3 s) / power-saving LEN=55 (one step every 0.5 s, latency +0.2 s, about 40% less compute)
    @Volatile var LEN = 35; private set
    /** after-211: manual tier but this voice has no synthesizer of that block length (measured: OnePlus selecting "advanced 0.25s" had only b50, latency 1.4 s) -> status-line hint in the UI; empty = no hint */
    @Volatile var tierNote = ""; private set
    private fun updateTierNote() {
        val blk = (LEN - XF_FR) * 10
        tierNote = when {
            (tier == 1 || tier == 3) && blk > 300 -> "此音色缺标准档（0.3 s）模型，已按 0.5 s 块长运行，延迟偏高；可重新下载该音色"
            tier == 2 && blk <= 300 -> "此音色缺省电档（0.5 s）模型，已按标准档运行"
            else -> ""
        }
        if (tierNote.isNotEmpty()) L.w("live $tierNote")
    }
    /** Advanced 0.25s: still use the standard-tier synthesizer, advance only 25 frames per step, drop the first CUT frames of output (output aligns with the window end, so the oldest part is dropped) */
    @Volatile var CUT = 0; private set
    /** Output frames actually used per block = block length + crossfade */
    val OUT get() = LEN - CUT
    val BLOCK get() = OUT - XF_FR
    val BLOCK_S get() = BLOCK * UPP
    val XF get() = XF_FR * UPP
    /** Notify the shell once the tier is fixed (pre-buffering must follow the block length) */
    var onConfig: ((blockMs: Int) -> Unit)? = null
    /** Summary of the most recent benchmark (for UI display) */
    @Volatile var benchSummary: String = ""; private set

    /** Benchmark result cache (keyed by model file size); reused directly at the next start instead of re-benchmarking each one */
    var pickCache: File? = null
    private var loadComplete = false
    /** Last feature-model benchmark (HuBERT+RMVPE+extraction), carried over when switching voices */
    @Volatile private var benchFeatMs = 0L

    /** First-sentence buffer protection (PR #9, experimental switch ai_first_speech_guard, off by default; set true by InjectorService on Snapdragon only) */
    @Volatile internal var protectFirstSpeech = false
    @Volatile private var firstSpeechBenchMs = 0L
    @Volatile private var awaitingSpeechAfterQuiet = true
    internal val firstSpeechReserveMs: Int get() =
        if (protectFirstSpeech && awaitingSpeechAfterQuiet && (firstSpeechBenchMs > 0 || lastLagMs > 0))
            (maxOf(firstSpeechBenchMs, lastLagMs) + 70L).coerceAtMost(BLOCK * 10L).toInt()
        else 0

    fun stats(): String = "特征 ${lastFeatMs}ms / 合成 ${lastSynMs}ms（预算 ${BLOCK * 10}ms）· 丢块 $dropped"


    companion object {
        /** mtknpu8 silence keep-warm: within this long after silence starts, keep running inference normally (outputting silence); only skip inference to save power beyond it */
        const val KEEP_WARM_MS = 10_000
        /** alpha.8: only after this many consecutive NPU HuBERT / pitch inference failures fall back to CPU for this block (a single fluke sends only that block to CPU) */
        const val NPU_FAIL_MAX = 3
        const val VOC_STALL_MS = 1000L
        const val VOC_STALL_WINDOW_MS = 30_000L
        const val VOC_STALL_MAX = 2
        const val VOC_PARK_MS = 30_000L
        const val VOC_PARK_MAX_MS = 240_000L
        private val v1Checks = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        /** Upper bound for waiting on the new voice's NPU vocoder to prepare during a hot switch (rt-overload): about 1 s with an existing QNN cache, first compile 5-9 s, 36 s seen in logs;
         *  the UI timeout for hot-switch audio is 60 s, leaving time to load the synthesizer and trial-run, so take 20 s. On timeout, output via ORT first and swap in when ready (original logic) */
        const val HOT_PREBUILD_WAIT_MS = 20_000L
        /** 2.1.4-alpha.2: release-count window for the wn/wdrop statistics in perf() */
        const val W_ADM = 30
        const val FEAT_THREADS = 3
        const val SYN_THREADS = 4
        /** setVocoder bitfield: low 2 bits vocoder, 4 = HuBERT NPU, 8 = pitch FCPE (alpha.27), 16 = NEON merged compute (PR #3 originally had 8, ceded to FCPE at merge) */
        const val FCPE_FLAG = 8
        /** Formant algorithm (formantAlgo): 0 = PSOLA (default), 1 = true envelope warp (experimental) */
        const val FORMANT_PSOLA = 0
        const val FORMANT_ENV = 1
        fun formantAlgoLabel(a: Int) = if (a == FORMANT_ENV) "包络（实验）" else "PSOLA"
        const val FUSED_NEON_FLAG = 16
        val NETG_FILES = ModelStore.LIVE_NETG_ALL
        const val SR = 48000
        const val T = 100                 // Streaming window frames (10 ms/frame)

        const val UPP = SR / 100          // 480
        const val XF_FR = 5               // Crossfade frames (50 ms), LEN = BLOCK + XF_FR
        const val WIN48 = (T * UPP) + 960 // 1.02 s @48k (so HuBERT yields exactly 50 frames)
        const val GATE_DB = -60f
        /** Manual gate ceiling: any higher and normal-volume speech is also treated as silence (2604FRK1EC set -30 and got 205 of 206 blocks as silence) */
        const val GATE_MAX = -40f
        /** Gate hangover: after speech appears, keep inferring for at least this many more blocks, so a trailing half-speech half-silence block is not swallowed whole (2410DPN6CC) */
        const val GATE_HOLD = 2
        /** Phase-locked models take one extra input ph0[1,1,1]; without it, unchanged. The caller closes after run (the small tensor here is released by GC) */
        /** One direct-memory tensor per thread (inference is serial on the synthesis thread); changing the buffer changes the value, no per-block allocation.
         *  Split per thread (2.1.1-alpha.10): during a hot voice switch a background benchmark and the synthesis thread run
         *  at the same time, and a shared one would overwrite each other's ph0 */
        private val phLocal = ThreadLocal<Pair<FloatBuffer, OnnxTensor>>()
        fun withPh0(env: OrtEnvironment, s: OrtSession, m: Map<String, OnnxTensor>, ph: Float): Map<String, OnnxTensor> {
            if (PhaseLock.INPUT !in s.inputNames) return m
            val p = phLocal.get() ?: run {
                val b = java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
                (b to OnnxTensor.createTensor(env, b, longArrayOf(1, 1, 1))).also { phLocal.set(it) }
            }
            p.first.put(0, ph)
            return m + (PhaseLock.INPUT to p.second)
        }

        fun modelPresent(ctx: Context) = ModelStore.voices(ctx).isNotEmpty()
    }

    private val env = OrtEnvironment.getEnvironment()
    private var hubert: OrtSession? = null
    /** Pitch session: RMVPE (default) or FCPE (2.1.1-alpha.27, optional); [kind] 0=RMVPE 1=FCPE. Session and kind are kept together and swapped at once on a hot switch */
    private class F0(val s: OrtSession, val kind: Int) { val name get() = if (kind == 1) "FCPE" else "RMVPE" }
    @Volatile private var f0: F0? = null
    /** Wanted pitch algorithm (bit 4 of setVocoder, value 8 = FCPE); the last one loaded under it (a missing/failed FCPE, falling back to RMVPE, is not retried repeatedly) */
    @Volatile var f0Want = 0; private set
    @Volatile private var f0Tried = -1
    /** Pitch portion of the last benchmark's timing (used to update the feature total when hot-switching the algorithm) */
    @Volatile private var f0Ms = 0L
    private val f0Tag get() = if (f0?.kind == 1) " f0=FCPE" else ""
    private var netG: OrtSession? = null
    /** Split-vocoder path (ORT front half + NEON fp16 or NPU dec), owner = its whole-graph session */
    private class VocPath(val owner: OrtSession, val pre: OrtSession, val split: NeonVocoder.Split, val desc: String, val kind: String,
                          val dec: (FloatArray, Int, FloatArray, FloatArray?) -> FloatArray, private val closeDec: () -> Unit,
                          val decoderPool: NeonVocoder.Dec? = null) : java.io.Closeable {
        override fun close() { runCatching { closeDec() }; runCatching { pre.closeOwned() } }
    }
    @Volatile private var voc: VocPath? = null
    /** alpha.8 (ph-1645): target recording count (reported by the InjectorService watchdog every 200 ms; -1 = unknown) and the most recent mic-open time, for backlog handling */
    @Volatile private var targetRec = -1
    @Volatile private var targetOpenNs = 0L
    fun noteTargetRec(rc: Int) { if (rc > 0 && targetRec == 0) targetOpenNs = System.nanoTime(); targetRec = rc }
    /** alpha.8: NPU vocoder single-block stall (>= [VOC_STALL_MS]). [VOC_STALL_MAX] stalls within [VOC_STALL_WINDOW_MS] -> park the NPU (parkedVoc) and switch to the ORT whole graph,
     *  switch back on the next block once the backoff expires; stall again and the backoff doubles (30 s -> at most 240 s) */
    @Volatile private var parkedVoc: VocPath? = null
    private var parkUntilNs = 0L
    private var parkBackoffMs = VOC_PARK_MS
    private val vocStalls = ArrayDeque<Long>()
    @Volatile private var lastPreMs = 0L
    @Volatile private var lastDecMs = 0L
    private val stPre = ArrayList<Long>(); private val stDec = ArrayList<Long>()
    /** Content feature dimension: v2=768 (hubert layer-12 feat), v1=256 (layer 9 + final_proj, the feat9 output of the new hubert_dyn8.onnx) */
    @Volatile private var emb = 768

    /** Judge the feature dimension from the synthesizer's ONNX metadata (JSON written by the converter under key=micmask); old models without metadata fall back to the phone input shape */
    private fun embOf(s: OrtSession): Int {
        for (k in listOf("micmask", "metadata")) runCatching {   // metadata = metadata exported by w-okada
            val j = s.metadata.customMetadata[k]
            if (!j.isNullOrBlank()) { val e = org.json.JSONObject(j).optInt("embChannels", 0); if (e == 256 || e == 768) return e }
        }
        runCatching {
            val d = ((s.inputInfo["phone"]?.info ?: s.inputInfo["feats"]?.info) as? TensorInfo)?.shape?.getOrNull(2)?.toInt() ?: 0
            if (d == 256 || d == 768) return d
        }
        return 768
    }
    // ---- Compatibility mode: whole-segment models exported by w-okada (feats/p_len/pitch/pitchf/sid -> whole-segment waveform at the model sample rate)
    /** Take the last compatFrames frames per block, resampled to 48k; manual standard tier 35 frames, otherwise 55 frames (whole-segment inference is slow, leave headroom) */
    private val compatFrames get() = if (tier == 1 || tier == 3) 35 else 55
    private class Compat(val sr: Int, val hop: Int, val up: Int, val dn: Int, val h: FloatArray) {
        /** Polyphase FIR resampling sr->48k (same design as convert_rvc.py: UP*24-tap Kaiser-sinc) */
        fun to48k(x: FloatArray): FloatArray {
            if (up == dn) return x
            val taps = h.size; val off = (taps - 1) / 2
            val n = (x.size.toLong() * up / dn).toInt(); val y = FloatArray(n)
            for (m in 0 until n) {
                val pos = m.toLong() * dn + off
                var k = maxOf(0L, Math.floorDiv(pos - taps + 1 + up - 1, up.toLong())).toInt()
                val k1 = minOf((x.size - 1).toLong(), Math.floorDiv(pos, up.toLong())).toInt()
                var acc = 0f
                while (k <= k1) { acc += x[k] * h[(pos - k.toLong() * up).toInt()]; k++ }
                y[m] = acc
            }
            return y
        }
    }
    private val compatInfo = java.util.WeakHashMap<OrtSession, Compat?>()
    private fun compatOf(s: OrtSession): Compat? = synchronized(compatInfo) {
        if (compatInfo.containsKey(s)) return compatInfo[s]
        val c = if ("feats" in s.inputInfo && "p_len" in s.inputInfo) {
            val m = runCatching { org.json.JSONObject(s.metadata.customMetadata["metadata"] ?: "{}") }.getOrNull()
            val sr = m?.optInt("samplingRate", 40000)?.takeIf { it > 0 } ?: 40000
            var g = 48000; var b = sr; while (b != 0) { val t = g % b; g = b; b = t }
            val up = 48000 / g; val dn = sr / g
            val taps = up * 24; val fc = 0.5 / maxOf(up, dn) * 0.92
            fun i0(x: Double): Double { var a = 1.0; var t = 1.0; for (k in 1..40) { t *= (x / (2 * k)) * (x / (2 * k)); a += t }; return a }
            val h = FloatArray(taps) { j ->
                val n = j - (taps - 1) / 2.0
                val sinc = if (n == 0.0) 1.0 else kotlin.math.sin(PI * 2 * fc * n) / (PI * 2 * fc * n)
                val r = 2.0 * j / (taps - 1) - 1
                (2 * fc * sinc * i0(8.0 * sqrt(maxOf(0.0, 1 - r * r))) / i0(8.0) * up).toFloat()
            }
            L.i("live 兼容模式模型：${sr}Hz → 48k（${up}/${dn}），每块取 $compatFrames 帧")
            Compat(sr, sr / 100, up, dn, h)
        } else null
        compatInfo[s] = c
        c
    }

    private fun featOut() = if (emb == 256) "feat9" else "feat"
    /** v1 voices need the new hubert (with feat9 output); without the old file, error out and ask the user to update the base model */
    private fun checkHubert() {
        val h = hubert ?: return
        if (emb == 256 && "feat9" !in h.outputNames)
            throw IllegalStateException("该音色是 RVC v1 模型，需要新版基础模型（hubert）。请在「模型」页重新下载该音色（会自动更新基础模型）")
    }

    @Volatile var semis: Float = 0f

    // ---- Advanced (adjustable on the realtime-conversion page's "Advanced")
    /** 0=auto (chosen by benchmark) 1=standard 2=power-saving 3=advanced 0.25s (infers every 0.25 s with the standard-tier model, manual selection only) */
    @Volatile var tier = 0
    /** mtknpu8 silence keep-warm switch (advanced settings, on by default) and consecutive-silence-block counter (read/written only on the featExec thread) */
    @Volatile var keepWarm = true
    /** mtknpu8: this run is auto-tier choosing 0.25s by itself based on NPU headroom ([RvcAutoCut]) */
    @Volatile private var autoCut = false
    private var quietRun = 0

    /** Silence gate threshold in dBFS: blocks quieter than this skip inference */
    @Volatile var gateDb = GATE_DB
    /** Speaker gate (optional, off by default): layered after the silence gate, blocks not from the owner are treated as silence. The model is fetched by name via open0 (sent by the shell side TX_LIVE_MODELS) */
    val spk = SpeakerGate { open0(SpeakerEmbedder.MODEL) as? File }
    /** Speaker-gate switch / threshold / enrolled speaker embedding; effective immediately */
    fun voiceprint(on: Boolean, thr: Float, emb: FloatArray?) = spk.configure(on, thr, emb)
    /** Speaker focus (Alkove, optional, off by default; set by InjectorService in the shell process only): in pumpLoop after io.pull, before other processing */
    @Volatile var focus: AlkoveFocus? = null
    @Volatile var featThreads = FEAT_THREADS
    @Volatile var synThreads = SYN_THREADS
    /** With no on-device measured config, reuse the system scheduler's thread budget; a manual thread config is used as-is. */
    @Volatile private var effF = FEAT_THREADS
    @Volatile private var effS = SYN_THREADS
    /** true = features and synthesis are serial (the next block's features wait for the previous block's synthesis), throughput is the sum of both stages */
    @Volatile var serial = false; private set
    /** Big core chosen for "pin inference to big cores" with no measured config (empty = unpinned, system scheduling); fixed at the engine's first configure, unchanged for the same engine afterwards */
    @Volatile private var pinCores: List<Int> = emptyList()
    /** Base serial mode settled by effThreads (true when pinned to big cores and the default thread count exceeds "big-core count + 1", alpha.27 behavior); returns to it when scheduling is restored at runtime */
    @Volatile private var baseSerial = false
    /** This engine's default core-pinning decision (key = the pinBig at that time) */
    private var pinPlan: Pair<Boolean, RvcDefaultPin.Plan>? = null
    /**
     * alpha.31 scheduling mode ([RvcSched]): true = PR #3 scheduling (Dimensity default), false = v27 scheduling (Snapdragon etc. default, c29129b behavior).
     * Set by the injection service at engine creation time from the "scheduling mode" setting and platform; unchanged for the same engine (changing the setting rebuilds the engine)
     */
    @Volatile var schedPr3 = CpuPin.mediaTek
    /** Input backlog handling ([RvcBacklog]): off / 1.5 blocks / 3 blocks (silence first). Effective immediately */
    @Volatile var backlogMode = RvcBacklog.OFF
    /** NPU vocoder verification grey zone (15-20 dB) falls back to NEON fp16 (rt-overload [RvcNpuGrey]): off = alpha.27 behavior (no grey-zone judgement). Effective at the next load / hot switch */
    @Volatile var npuGreyNeon = true
    private val adaptiveCpu get() = schedPr3 || profile != null
    @Volatile private var lastInputOverloadNs = 0L
    private var scheduleTrial = RvcScheduleTrial()
    private var backendTrial: RvcScheduleTrial? = RvcScheduleTrial()
    @Volatile private var useResidentOrt = false
    private val affinity = CpuPin()
    @Volatile private var profile: RvcProfile? = null
    @Volatile private var measuredStartRejected = false
    private var quick: RvcQuick? = null
    var onProfileFailure: ((String) -> Unit)? = null
    private val health = RvcProfileHealth()

    private fun resetRuntimeSchedule() {
        lastInputOverloadNs = 0L
        scheduleTrial = RvcScheduleTrial()
        backendTrial = RvcScheduleTrial()
        useResidentOrt = false
        voc?.decoderPool?.separateTrial = false
        serial = profile?.serial ?: baseSerial
    }

    private fun expireRuntimeTrial(blockMs: Int) {
        val now = System.nanoTime() / 1_000_000L
        if (backendTrial?.expire(now, blockMs) != null) {
            useResidentOrt = false; backendTrial = null; bindHintPools()
            voc?.decoderPool?.separateTrial = false
            L.i("RVC_BACKEND_TRIAL action=RESTORE active=NEON fused=${voc?.decoderPool?.fusedLayout} reason=insufficient-contiguous-blocks")
        }
        if (scheduleTrial.expire(now, blockMs) != null) {
            serial = false
            L.i("RVC_SCHEDULE action=RESTORE_PARALLEL reason=insufficient-contiguous-blocks")
        }
    }

    private fun observeRuntimeSchedule(id: Long, finishedNs: Long, blockMs: Int, serialBlock: Boolean) {
        if (!adaptiveCpu || !running || profile != null || offlineMode || replay != null || shifting ||
            blockMs != BLOCK * 10) return
        val source = io as? BufferedIo ?: return
        if (!noB50Logged && (blockMs == 300 || tierTrial.testing)) {
            val lost = source.overwrittenInputSamples() + capDroppedSamples
            val decision = synchronized(trouble) {
                if (!running || shifting) return
                tierTrial.observe(id, finishedNs, blockMs, lost)?.also {
                    if (!it.keep && !RvcTierOverload.hold(it.reason, trialEvidence)) { noB50Logged = true; shifting = true }
                }
            }
            if (decision != null) {
                val after = decision.after
                val evidence = trialEvidence
                trialEvidence = null
                // after-211: consecutive speech during the trial period was insufficient (evidence lacking), but the original tier was already sustained over budget before the trial -> do not revoke, keep the larger block length
                val hold = !decision.keep && RvcTierOverload.hold(decision.reason, evidence)
                val action = if (decision.keep || hold) "KEEP" else "REQUEST_RESTORE"
                val reason = if (hold) "${RvcTierOverload.REASON} trialReason=${decision.reason}" else decision.reason
                L.i("RVC_TIER_TRIAL action=$action reason=$reason " +
                    "standardAudioMsPerSecond=${decision.before.audioMsPerSecond} trialAudioMsPerSecond=${after?.audioMsPerSecond} " +
                    "standardLostMsPerSecond=${decision.before.lostMsPerSecond} trialLostMsPerSecond=${after?.lostMsPerSecond}" +
                    (evidence?.let { " ${it.line()}" } ?: ""))
                if (hold && evidence != null) L.w("live 大块长试用期间连续说话不够（证据不足），但原档 ${evidence.blockMs}ms 试用前已持续超预算" +
                    "（最近 ${evidence.samples} 块推理中 ${evidence.overBudget} 块超预算，关键路径中位 ${evidence.workP50}ms，近 60 s 断流/丢块 ${evidence.troubles} 次）→ 保留大块长，不切回原档")
                if (decision.keep || hold) { discardStandard(); rememberKept() } else changeTier("大块长未改善持续产出", restore = true)
            }
            if (tierTrial.testing || decision != null) return
        }
        if (!atLastRvcTier(tier, blockMs, noB50Logged)) return
        val signal = lastInputOverloadNs
        val pressure = signal != 0L && finishedNs - signal in 0L..6_000_000L * blockMs
        val backend = backendTrial
        val decoder = voc?.decoderPool
        val layoutTrial = decoder?.takeIf { vocoder == 2 && it.canTrySeparate }
        if (backend != null && (vocoder == 0 || layoutTrial != null) && voc?.kind == "NEON" && !serial && !serialBlock && !scheduleTrial.testing) {
            val synthPressure = pressure && lastSynMs > blockMs && lastSynMs >= lastFeatMs
            val inTrial = layoutTrial?.separateTrial ?: useResidentOrt
            val result = backend.observe(id, finishedNs / 1_000_000L, blockMs, inTrial,
                source.overwrittenInputSamples() + capDroppedSamples, synthPressure)
            if (result != null) {
                val candidate = result.action != RvcScheduleTrial.Action.RESTORE
                if (layoutTrial != null) layoutTrial.separateTrial = candidate else {
                    useResidentOrt = candidate
                    bindHintPools()
                }
                if (!candidate) backendTrial = null
                L.i("RVC_BACKEND_TRIAL action=${result.action} active=${if (useResidentOrt) "ORT" else "NEON"} " +
                    "candidate=${if (layoutTrial != null) "NEON_SEPARATE" else "ORT"} fused=${!useResidentOrt && decoder?.fusedLayout == true} " +
                    "baselineIntervalMs=${result.baselineMs} candidateIntervalMs=${result.observedMs} reason=${result.reason}")
            }
            if (synthPressure || inTrial || result != null) return
        }
        if (effF <= 1 || effS <= 1) return
        val result = scheduleTrial.observe(id, finishedNs / 1_000_000L, blockMs, serialBlock,
            source.overwrittenInputSamples() + capDroppedSamples, pressure) ?: return
        serial = result.action != RvcScheduleTrial.Action.RESTORE
        val action = when (result.action) {
            RvcScheduleTrial.Action.TRY -> "TRY_SERIAL"
            RvcScheduleTrial.Action.KEEP -> "KEEP_SERIAL"
            RvcScheduleTrial.Action.RESTORE -> "RESTORE_PARALLEL"
        }
        val measured = result.observedMs.takeIf { it > 0 }?.toString() ?: "unmeasured"
        L.i("RVC_SCHEDULE action=$action reason=${result.reason} block=$id blockMs=$blockMs threads=$effF/$effS " +
            "parallelIntervalMs=${result.baselineMs} serialIntervalMs=$measured sessionOnly=true")
    }

    private fun sessionOptions(threads: Int, feature: Boolean = false) = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(threads)
        setInterOpNumThreads(1)
        // Each graph owns a pool. Leave spinning within Run enabled, but release idle workers after it returns.
        if (adaptiveCpu) addConfigEntry("session.force_spinning_stop", "1")
        affinity.ortWorkers(feature, threads)?.let { addConfigEntry("session.intra_op_thread_affinities", it) }
    }

    fun configureTrial(config: RvcProfile) {
        check(!running && netG == null && hubert == null && f0 == null) { "配置改变需要新建推理引擎" }
        require(config.model in NETG_FILES && config.backend in setOf("ORT", "NEON"))
        require(config.blockMs in setOf(250, 300, 500) && config.featThreads >= 1 && config.synThreads >= 1)
        profile = config
        // Compatibility models use the selected block size when cropping their full-length output.
        tier = when (config.blockMs) { 250 -> 3; 300 -> 1; else -> 2 }
        setVocoder((if (config.backend == "NEON") 2 else 1) or (if (fusedNeon) FUSED_NEON_FLAG else 0) or (if (f0Want == 1) FCPE_FLAG else 0))
    }

    fun quickTrial(): RvcQuick {
        check(profile != null && affinity.verified()) { "未核实实际线程亲和性：${affinity.report()}" }
        return checkNotNull(quick) { "候选尚未加载" }
    }

    /** Pure reads on the mixer thread. Pool affinity and the cached device/model identity were checked at load. */
    internal fun measuredStartupHoldMs(blockMs: Int): Int {
        val p = profile ?: return 0
        if (!running || measuredStartRejected || !adaptiveCpu || p.blockMs != blockMs || blockMs != BLOCK * 10 ||
            p.model != curName || p.backend != (voc?.kind ?: "ORT") || p.featThreads != effF ||
            p.synThreads != effS || p.serial != serial) return 0
        return p.startupHoldMs ?: 0
    }

    internal fun rejectMeasuredStart() { measuredStartRejected = true }

    private fun effThreads() {
        baseSerial = false
        profile?.let { effF = it.featThreads; effS = it.synThreads; serial = it.serial; return }
        effF = featThreads; effS = synThreads; serial = false
        if (pinCores.isNotEmpty()) {
            val n = pinCores.size
            val t = RvcDefaultPin.threads(featThreads, synThreads, FEAT_THREADS, SYN_THREADS, n)
            effF = t.feat; effS = t.syn; serial = t.serial; baseSerial = t.serial
            L.i(when {
                t.serial -> "线程 $featThreads/$synThreads 超过大核数 $n → 串行推理，特征/合成各用 $n 线程（绑大核，避免抢核）"
                t.feat != featThreads || t.syn != synThreads -> "线程：手动设置 $featThreads/$synThreads 超过大核数 $n（两段并行合计 ${featThreads + synThreads} 线程会抢核），降为 $effF/$effS 并行（绑大核）"
                else -> "线程：$featThreads/$synThreads 并行（绑大核，大核 $n 个）"
            })
            return
        }
        val topology = CpuPin.topology()
        val cores = topology.allowed.size.takeIf { it > 0 } ?: Runtime.getRuntime().availableProcessors()
        if (featThreads != FEAT_THREADS || synThreads != SYN_THREADS) {
            L.i("线程：手动设置 $featThreads/$synThreads，照用（不自适应）")
            if (featThreads + synThreads > cores) L.w("手动并行线程 $featThreads/$synThreads 合计超过可用 CPU $cores，建议用同段人声流水线测速比较线程组合")
            return
        }
        val n = CpuPin.bigCores(topology).size
        // Unpinned to big cores: when big cores are distinguishable, "big cores + 1" caps the two stages combined; when all cores are performance cores / indistinguishable, the core count caps it
        val budget = if (n in 2 until cores) n + 1 else cores
        val (f, sy) = when {
            budget >= 7 -> FEAT_THREADS to SYN_THREADS
            budget == 6 -> 3 to 3
            budget == 5 -> 2 to 3
            budget == 4 -> 2 to 2
            budget == 3 -> 1 to 2
            else -> 1 to 1
        }
        effF = f; effS = sy
        L.i("线程自适应：默认 $featThreads/$synThreads，核心 $cores（大核 ${if (n in 2 until cores) "$n 个" else "不可区分"}），未绑大核 → 特征/合成 $f/$sy 并行" +
            if (f != featThreads || sy != synThreads) "（两段合计 ≤ ${budget}，避免挤到小核）" else "（不变）")
    }
    /** ADPF (PerformanceHint): Context provider set by InjectorService on the shell side; unused when unset or unsupported by the system */
    @Volatile var hintCtx: (() -> Context?)? = null
    private val hint = PerfHint { hintCtx?.invoke() }
    private data class HintPools(val ort: List<Int> = emptyList(), val split: List<Int> = emptyList())
    private var hintPools = HintPools()
    private fun tracksHintPools() = hintCtx != null && android.os.Build.VERSION.SDK_INT >= 31
    // Resolve the active and fallback graphs before handing either one to the synthesis executor.
    private fun snapshotHintPools(graph: OrtSession, split: VocPath?, feature: OrtSession? = hubert): HintPools {
        if (!tracksHintPools()) return HintPools()
        return HintPools(affinity.helperTids(feature, f0?.s, graph),
            if (split == null) emptyList() else affinity.helperTids(feature, f0?.s, split.pre, split.decoderPool))
    }
    private fun activeHintHelpers() = if (voc == null || useResidentOrt) hintPools.ort else hintPools.split
    private fun bindHintPools(pools: HintPools = hintPools) {
        hintPools = pools
        hint.update(affinity.stageTids, activeHintHelpers(), RvcAdpf.targetNs(BLOCK * 10, adpfTight))
    }
    /** Output gain when the speaker gate judges someone else (ramped), read/written only on the synthesis thread */
    private var outGain = 1f
    private val attenGain = Math.pow(10.0, SpeakerGate.ATTEN_DB / 20.0).toFloat()
    /** Ramp y's gain from the previous block's [outGain] to [g] (linear over the first 100 ms), called on the synthesis thread */
    private fun applyGain(y: FloatArray, g: Float) {
        val g0 = outGain
        if (g0 == 1f && g == 1f) return
        val ramp = minOf(y.size, SR / 10)
        for (i in y.indices) y[i] *= if (i < ramp) g0 + (g - g0) * (i + 1) / ramp else g
        outGain = g
    }
    /** Retrieval mixing ratio (RVC index_rate); 0 = unused. Effective only when the voice ships a <voice>_stream_index.bin */
    @Volatile var indexRate = 0.3f
    /** Unvoiced-segment protection (RVC protect, 2.1.1-alpha.27): with retrieval on, unvoiced frames (f0=0) keep the retrieved features at this ratio and use the raw features for the rest; 0.5 = off. Effective immediately */
    @Volatile var protect = 0.33f
    @Volatile private var index: micmask.core.FaissIvfIndex? = null
    private fun loadIndex(dim: Int) = (open(ModelStore.LIVE_INDEX) as? File)?.let { file ->
        runCatching { micmask.core.FaissIvfIndex.load(file, dim) }
            .onFailure { L.w("live 检索索引已跳过：${it.message}") }.getOrNull()
    }
    @Volatile private var hubNpuNote = ""
    /** Pin inference to big cores (ai_pin, on by default): non-Dimensity models without a measured config pin to big cores per alpha.27; during benchmarks, comparing faster cores / per-stage pinning is allowed */
    @Volatile var pinBig = true
    /** Vocoder: 0=auto (on-device measurement picks the fastest: ORT whole graph / NEON fp16 / NPU) 1=ORT whole graph 2=NEON fp16 (when supported) 3=Snapdragon NPU (when available) */
    @Volatile var vocoder = 0; private set
    /** Returns true = changed, reload required */
    /** Also try HuBERT on the NPU (bit 3 of setVocoder, value 4) */
    @Volatile var hubWant = false; private set
    /** "Vocoder; HuBERT-on-NPU" config chosen by the most recent benchmark; the performance test adopts it automatically from this */
    @Volatile var benchCfg = ""
    /** This load had a split-vocoder path trial-run/preparation error (as opposed to "measured but not faster") */
    @Volatile var vocTrialFailed = false
    @Volatile private var fusedNeon = false
    fun setVocoder(v: Int): Boolean {
        val backend = v and 3
        val hubNpu = v and 4 != 0
        val fused = rvcCanUseNeon(backend) && (v and FUSED_NEON_FLAG) != 0
        val changed = backend != vocoder || hubNpu != hubWant || fused != fusedNeon
        vocoder = backend; hubWant = hubNpu; fusedNeon = fused
        // Bit 4 (value 8 = FCPE_FLAG) = pitch uses FCPE. Only the pitch session is swapped (loaded in the background, swapped on the feature thread); HuBERT / synthesizer are not reloaded
        setPitch(v and FCPE_FLAG != 0)
        return changed
    }
    /** Pitch algorithm (alpha.27): independent of vocoder/benchmark config, hot-switchable mid-conversion */
    fun setPitch(fcpe: Boolean) {
        val fk = if (fcpe) 1 else 0
        if (fk != f0Want) { f0Want = fk; if (f0 != null) swapF0Async() }
    }
    /** Get the QNN library directory (set only inside the injection process; null return = no NPU) */
    @Volatile var qnnDirProvider: (() -> File?)? = null
    /** Apply tuning parameters; returns true when a model reload is needed for effect (tier/threads changed) */
    /** Change only the silence gate (used with a measured config: tier / threads belong to the config, gate is effective immediately) */
    fun setGate(gate: Float) { gateDb = gate.coerceIn(-80f, GATE_MAX) }
    fun tune(t: Int, gate: Float, fth: Int, sth: Int): Boolean {
        gateDb = gate.coerceIn(-80f, GATE_MAX)
        val nt = t.coerceIn(0, 3); val nf = fth.coerceIn(1, 8); val ns = sth.coerceIn(1, 8)
        val changed = nt != tier || nf != featThreads || ns != synThreads
        tier = nt; featThreads = nf; synThreads = ns
        return changed
    }
    @Volatile private var running = false
    private var pump: Thread? = null
    private val featExec = Executors.newSingleThreadExecutor { r -> Thread({
        boost(); affinity.featureWorker { r.run() }
    }, "live-feat") }
    private val synExec = Executors.newSingleThreadExecutor { r -> Thread({ boost(); affinity.synthWorker { r.run() } }, "live-syn") }
    private fun <T> java.util.concurrent.ExecutorService.measure(work: () -> T): T {
        val task = submit(java.util.concurrent.Callable(work))
        return awaitNativeWork { task.get() }
    }
    private fun boost() { runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }.onFailure { runCatching { android.os.Process.setThreadPriority(-10) } } }
    private val blockOrder = RvcBlockOrder()

    @Volatile var lastFeatMs = 0L; private set
    @Volatile var lastSynMs = 0L; private set
    @Volatile var dropped = 0L; private set
    /** Blocks / samples dropped by the input queue cap (cumulative this run, [RvcInputCap]); sample counts also count toward each trial run's "lost" */
    @Volatile private var capDrops = 0L
    @Volatile private var capDroppedSamples = 0L
    /** alpha.31 backlog handling: inter-sentence silence samples compressed away (cumulative this run; not counted as dropped blocks) and this window in ms; dropped speech segments still count in capDrops / capDroppedSamples */
    @Volatile private var silenceTrimmedSamples = 0L
    private var stSilMs = 0L
    /** v27 scheduling: blocks dropped because in-flight was full (alpha.27 "dropped blocks"; speech segments are dropped too, dropped silence blocks are not counted) */
    @Volatile private var admitDrops = 0L
    /** Time of this start() (for the input cap's opening grace period; startT resets on tier change / hot switch, this does not) */
    @Volatile private var runStartNs = 0L
    /** Every 20 blocks: recording backlog when the block was assembled (ms), time waiting for an in-flight slot (ms), blocks dropped by the cap in this window and their ms, latency including input queuing */
    private val stQueue = ArrayList<Long>(); private val stWait = ArrayList<Long>(); private val stLagIn = ArrayList<Long>()
    private var stCapDrops = 0L; private var stCapMs = 0L
    /** ADPF target: true = block length x 60% (default, [RvcAdpf]), false = whole block (alpha.27/28 behavior). Mid-conversion switch in Advanced, effective immediately */
    @Volatile var adpfTight = true
    /** Time from the most recent block becoming ready to being written to the output queue; silence blocks are delayed by it when sent out */
    @Volatile private var lastLagMs = 0L
    /** Milliseconds from the most recent block's input being complete to being written to the output queue, for transit-module inference-node reporting. */
    val lagMs: Long get() = lastLagMs
    private var blkSeq = 0L
    private var gated = 0L
    /** Remaining hangover blocks (read/written only on the single featExec thread) */
    private val speechGate = RvcSpeechGate(SR / 200, GATE_HOLD)
    private val stFeat = ArrayList<Long>(); private val stSyn = ArrayList<Long>(); private val stLag = ArrayList<Long>()
    private var pulls = 0; private var pullSamples = 0L; private var pullGapMax = 0L; private var lastPullT = 0L; private var pumpStatT = 0L

    private fun pct(a: List<Long>, p: Double): Long = RvcReplayClock.percentile(a, p)

    // Rolling window for the status line (last 30 blocks), kept separate from the log summary (cleared every 20 blocks)
    private val wWork = ArrayDeque<Long>()
    private val wFeat = ArrayDeque<Long>(); private val wSyn = ArrayDeque<Long>(); private val wLag = ArrayDeque<Long>()
    private var nBlocks = 0L; private var nOver = 0L
    @Volatile private var lastOverWarn = 0L
    /** For the UI status line: blk block length / feat syn lag median / fp95 sp95 lp95 / over over-budget blocks / n inference blocks / drop dropped blocks / gated silence blocks (key:value;) */
    @Synchronized fun perf(): String {
        mv2?.takeIf { it.loaded }?.let { return it.perf() }
        if (wLag.isEmpty()) return "blk:${BLOCK * 10};n:0;gated:$gated;drop:$dropped"
        return "blk:${BLOCK * 10};feat:${pct(wFeat.toList(), .5)};syn:${pct(wSyn.toList(), .5)};lag:${pct(wLag.toList(), .5)};" +
            "fp95:${pct(wFeat.toList(), .95)};sp95:${pct(wSyn.toList(), .95)};lp95:${pct(wLag.toList(), .95)};work:${pct(wWork.toList(), .5)};over:$nOver;n:$nBlocks;drop:$dropped;gated:$gated" +
            // 2.1.4-alpha.2: among the last 30 v27-scheduling releases, blocks processed / dropped because in-flight was full (the App corrects the realtime factor from this: dropping means saturated)
            ";wn:${wAdm.count { !it }};wdrop:${wAdm.count { it }}" +
            // Algorithm latency of the formant "envelope (experimental)" (0 and unreported when bypassed)
            (if (fenvLatMs > 0) ";fmLat:$fenvLatMs" else "")
    }
    /** 2.1.4-alpha.2: result of the last [W_ADM] releases under v27 scheduling (false = processed, true = dropped because in-flight was full); PR #3 scheduling has only false */
    private val wAdm = ArrayDeque<Boolean>()
    private fun noteAdmit(drop: Boolean) { wAdm.addLast(drop); while (wAdm.size > W_ADM) wAdm.removeFirst() }

    // ---- 2.1.4-alpha.2 (Kuaishou dropped mid-word F1): target recording-window summary, called by the injection service when the target opens/closes the mic
    private val twFeat = ArrayList<Long>(); private val twSyn = ArrayList<Long>()
    private var twOn = false; private var twDrop0 = 0L; private var twGated0 = 0L; private var twN = 0L
    /** v27 scheduling (true) vs PR #3 scheduling / measured config present (false) */
    val sched27: Boolean get() = !adaptiveCpu
    @Synchronized fun targetWindowBegin() { twFeat.clear(); twSyn.clear(); twOn = true; twDrop0 = dropped; twGated0 = gated; twN = 0 }
    /** [inference blocks, dropped blocks, silence blocks, feature p50, synthesis p50, block length ms]; null when no window is open */
    @Synchronized fun targetWindowEnd(): LongArray? {
        if (!twOn) return null
        twOn = false
        return longArrayOf(twN, (dropped - twDrop0).coerceAtLeast(0), (gated - twGated0).coerceAtLeast(0),
            if (twFeat.isEmpty()) -1 else pct(twFeat, .5), if (twSyn.isEmpty()) -1 else pct(twSyn, .5), BLOCK * 10L)
    }
    /** v27 scheduling (alpha.27 phone15): how often an extra in-flight block was allowed for occasional spikes */
    @Volatile private var spikeTolerated = 0L
    /** v27 scheduling: steady-state headroom (recent >=8 blocks with both feature / synthesis medians <= 75% of block length, alpha.27 steadyHeadroom verbatim) */
    @Synchronized private fun steadyHeadroom(): Boolean =
        Rvc27Admit.headroom(pct(wFeat.toList(), .5), pct(wSyn.toList(), .5), wLag.size, BLOCK * 10)
    @Synchronized private fun record(feat: Long, syn: Long, lag: Long, blockMs: Int, work: Long, lagIn: Long = lag) {
        wWork.addLast(work); wFeat.addLast(feat); wSyn.addLast(syn); wLag.addLast(lag)
        while (wLag.size > 30) { wWork.removeFirst(); wFeat.removeFirst(); wSyn.removeFirst(); wLag.removeFirst() }
        noteAdmit(false)
        if (twOn) { twN++; if (twFeat.size < 4000) { twFeat.add(feat); twSyn.add(syn) } }
        nBlocks++; if (work > blockMs) nOver++
        if (replay == null) tierOverload.block(System.nanoTime() / 1_000_000L, blockMs, work)
        stFeat.add(feat); stSyn.add(syn); stLag.add(lag); stLagIn.add(lagIn)
        if (stLag.size >= 20) {
            L.i("live 汇总(20块) 特征 p50=${pct(stFeat, .5)} p95=${pct(stFeat, .95)} max=${stFeat.max()}ms | 合成 p50=${pct(stSyn, .5)} p95=${pct(stSyn, .95)} max=${stSyn.max()}ms | " +
                "就绪到推送 p50=${pct(stLag, .5)} p95=${pct(stLag, .95)}ms | 预算 ${BLOCK * 10}ms | 丢块累计 $dropped 静音块累计 $gated" +
                (if (spk.active) " 声纹压低累计 ${spk.blocked}" else "") +
                (if (stDec.isNotEmpty()) " | 声码器 ${voc?.kind ?: "?"} 前半图 p50=${pct(stPre, .5)} 声码器 p50=${pct(stDec, .5)} p95=${pct(stDec, .95)} max=${stDec.max()}ms" else " | 声码器 ORT 整图") +
                // rt-overload: actual backend, input queuing and cap drops, latency including input queuing, big-core frequency, ADPF target
                " | 后端 ${rvcBackendLabel(voc?.kind, useResidentOrt, curName)}" +
                (if (stQueue.isNotEmpty()) " | 输入排队 p50=${pct(stQueue, .5)} p95=${pct(stQueue, .95)} max=${stQueue.max()}ms 等名额 max=${stWait.max()}ms" else "") +
                // alpha.31: backlog handling records "silence compression" and "speech-segment drops" separately; v27 scheduling also records in-flight-full drops
                " 积压处理 ${RvcBacklog.label(backlogMode)}：静音压缩 ${stSilMs}ms（累计 ${silenceTrimmedSamples * 1000 / SR}ms）说话段丢弃 ${stCapDrops} 块/${stCapMs}ms" +
                "（累计 $capDrops 块/${capDroppedSamples * 1000 / SR}ms，说话段丢弃样本 $capDroppedSamples，上限 ${if (backlogMode == RvcBacklog.OFF) "无" else "${RvcBacklog.limitSamples(backlogMode, BLOCK_S) * 1000 / SR}ms"}）" +
                (if (!adaptiveCpu) " 在途满丢块累计 $admitDrops" else "") +
                " | 含输入排队 p50=${pct(stLagIn, .5)} p95=${pct(stLagIn, .95)}ms" +
                " | 大核MHz(当前/上限) ${CpuFreq.bigLine()} | ADPF 目标 ${RvcAdpf.targetNs(BLOCK * 10, adpfTight) / 1_000_000}ms（${RvcAdpf.label(adpfTight)}）" +
                fenvSummary())
            stFeat.clear(); stSyn.clear(); stLag.clear(); stPre.clear(); stDec.clear(); stQueue.clear(); stWait.clear(); stLagIn.clear(); stCapDrops = 0; stCapMs = 0; stSilMs = 0
        }
    }

    private val history = CaptureWindow(WIN48)
    private var fresh = 0
    private var prevTail: FloatArray? = null
    private val decimator = LiveDecimator()
    private val streamMel = Mel.Sliding()
    private val fadeIn = FloatArray(XF_FR * UPP) { i -> (0.5 - 0.5 * cos(PI * (i + 0.5) / (XF_FR * UPP))).toFloat() }

    /** Selection cache key: model file + system fingerprint + ORT version + CPU topology + settings. Since v4 it excludes versionCode (App upgrades no longer re-benchmark; bump the v number manually when the selection rules change) */
    private fun pickKey() = (NETG_FILES + listOf(ModelStore.HUBERT, ModelStore.RMVPE, ModelStore.LIVE_INDEX)).joinToString(",") { n ->
        "$n:" + ((open(n) as? File)?.let { "${it.absolutePath}/${it.length()}@${it.lastModified()}" } ?: "-")
    } + "|v4/${android.os.Build.FINGERPRINT}/${env.version}/${CpuPin.topology().key}" +
        "|t$tier f$effF s$effS serial=$serial voc=$vocoder fused=$fusedNeon hub=$hubWant pl=$phaseLock" + (if (f0Want == 1) "|fcpe" else "")

    private fun pickRows() = pickCache?.takeIf { it.isFile && it.length() <= 256 * 1024 }
        ?.readLines()?.chunked(4).orEmpty().filter { it.size == 4 }

    private fun cachedPick(key: String): RvcGraphScreen? = runCatching {
        val row = pickRows().firstOrNull { it[0] == key } ?: return@runCatching null
        val frames = row[3].toInt()
        RvcGraphScreen.fromCache(row[1], row[2], (frames - XF_FR) * 10)?.takeIf {
            it.name in NETG_FILES && frames in (XF_FR + 1)..T && open(it.name) != null
        }
    }.getOrNull()

    private fun openV1Head(): OrtSession? {
        val source = open(ModelStore.HUBERT) as? File ?: return null
        val key = "$effF/${profile?.placement ?: CpuPolicy.SYSTEM}/${affinity.ortWorkers(true, effF)}"
        val checked = v1Checks[key]
        if (checked == false) return null
        var session: OrtSession? = null
        try {
            val head = RvcHubertV1.model(source) ?: return null
            val sample = BenchmarkSpeech.read48k()
            val offset = (sample.size - WIN48) / 2
            val input = FloatArray(WIN48 / 3) { i ->
                val j = offset + 3 * i
                (sample[j].toInt() + sample[j + 1] + sample[j + 2]) / (3f * 32768)
            }
            val reference = if (checked == true) null else {
                val resident = hubert?.takeIf { !hubertNpu && "feat" in it.outputNames && "feat9" in it.outputNames }
                val full = resident ?: affinity.featurePool(effF) { OrtLoad.create(env, source) { sessionOptions(effF, true) } }
                try { runHubert(input, s = full, dimension = 256).first } finally { if (resident == null) full.closeOwned() }
            }
            val candidate = affinity.featurePool(effF) { OrtLoad.create(env, head.absolutePath) { sessionOptions(effF, true) } }
            session = candidate
            val phone = runHubert(input, s = candidate, dimension = 256).first
            check(phone.size == T * 256 && phone.all(Float::isFinite)) { "HuBERT v1 试跑失败" }
            if (reference != null) {
                val match = reference.contentEquals(phone)
                v1Checks[key] = match
                check(match) { "同一段人声与完整 HuBERT 输出不一致" }
            }
            L.i("RVC_HUBERT head=feat9 weights=verified speech=${if (reference == null) "cached" else "matched"} threads=$effF")
            return candidate
        } catch (e: Throwable) {
            session?.closeOwned()
            if (e is InterruptedException || e is java.util.concurrent.CancellationException ||
                (e !is Exception && e !is OutOfMemoryError && e !is LinkageError)) throw e
            L.w("RVC_HUBERT fallback=full reason=" + e.message)
            return null
        }
    }

    // ---------------------------------------------------------------- MeanVC2（feat/meanvc2 P1）
    /** Speaker-voice (the shell received mv2_voice.emb): inference is hosted by [MeanVc2Live] instead; null for RVC voices */
    private var mv2: MeanVc2Live? = null
    /** The incoming voice is currently a speaker voice */
    val mv2Voice: Boolean get() = open0(MeanVc2Stream.SHELL_EMB) is File
    val mv2Active: Boolean get() = mv2?.loaded == true

    private fun mv2Load(onLog: (String) -> Unit) {
        // Close the RVC synthesizer first to save memory (keep HuBERT / pitch; switching back to an RVC voice reloads only the synthesizer)
        if (netG != null || voc != null || parkedVoc != null) {
            // Merge alpha.8: also close the NPU vocoder parked by stall backoff (parkedVoc)
            runCatching { voc?.close() }; voc = null; runCatching { parkedVoc?.close() }; parkedVoc = null; runCatching { netG?.closeOwned() }; netG = null
            curName = null; loadComplete = false; index = null
            L.i("live 切到 MeanVC2 声纹音色：关闭 RVC 合成器")
        }
        val m = mv2 ?: MeanVc2Live(2).also { mv2 = it }
        m.load({ g -> MeanVc2Stream.SHELL[g]?.let { open0(it) as? File } }, open0(MeanVc2Stream.SHELL_EMB) as File, onLog)
        // Injection service pre-buffer = callback value + 80 ms -> opening volume MeanVc2Live.PRIME_MS (P1 stream-break fix: 200 -> 300 ms)
        onConfig?.invoke(MeanVc2Live.PRIME_MS - 80)
    }

    private fun mv2Drop() { mv2?.let { it.release(); mv2 = null; L.i("live 切回 RVC 音色：释放 MeanVC2") } }

    /** force=true: ignore the cache and re-benchmark ("Performance test" button) */
    fun load(onLog: (String) -> Unit, force: Boolean = false) {
        val loadStart = System.nanoTime()
        if (!running && pump != null) awaitStoppedWork()
        if (mv2Voice) { check(!running) { "推理运行中不能重载" }; mv2Load(onLog); return }
        mv2Drop()
        // after-211: the session downgrade record reused a larger block length while the record was cleared (restarted after stopping conversion) -> reload back to the benchmark-chosen tier
        if (netG != null && loadComplete && !force && !temporaryTier && !(resumedTier && sessionTier == null)) {
            if (CpuPin.qualcomm) L.i("RVC_STARTUP path=resident-reuse loadMs=${(System.nanoTime() - loadStart) / 1_000_000}")
            return
        }
        check(!running) { "推理运行中不能重载" }
        if (netG != null || temporaryTier || force) {
            runCatching { voc?.close() }; voc = null
            runCatching { netG?.closeOwned() }; netG = null
            temporaryTier = false
        }
        resumedTier = false
        loadComplete = false
        val fixed = profile
        check(pinBig || fixed == null || fixed.placement == CpuPolicy.SYSTEM) { "已关闭绑核" }
        if (hubert == null && f0 == null) {
            // No measured config, non-Dimensity, switch on: restore alpha.27's "pin inference to big cores" (RvcDefaultPin); with a measured config, the config's core allocation wins
            // Decided only once per engine (on a retry after a mid-load failure CpuPin is already running, the policy must not change)
            val pin = pinPlan?.takeIf { fixed == null && it.first == pinBig }?.second
                ?: RvcDefaultPin.plan(schedPr3, fixed != null, pinBig, android.os.Process.myUid() == 2000,
                    NeonVocoder.available()) { CpuPin.legacyBigCores(affinity.layout) }.also { if (fixed == null) pinPlan = pinBig to it }
            pinCores = emptyList()
            if (pin.pinned && affinity.configure(CpuPolicy.FAST, cores = pin.cores)) {
                pinCores = pin.cores
                L.i("绑大核（无测速配置）：特征/合成线程及其辅助线程 → cpu ${pin.cores.joinToString(",")}")
            } else if (pin.pinned) {
                pinPlan = pinBig to RvcDefaultPin.Plan(emptyList(), "设置亲和性不可用")
                L.w("绑大核（无测速配置）：设置亲和性不可用，改用系统调度：${affinity.report()}")
                check(affinity.configure(CpuPolicy.SYSTEM, inspectSystem = tracksHintPools())) { "调度策略不可用：${affinity.report()}" }
            } else {
                if (fixed == null && !schedPr3) L.i("绑大核：跳过（${pin.reason}），系统调度")
                check(affinity.configure(fixed?.placement ?: CpuPolicy.SYSTEM, inspectSystem = fixed != null || tracksHintPools())) { "调度策略不可用：${affinity.report()}" }
            }
            // Start both inference executors from this unrestricted control thread, before creating any pool.
            featExec.submit {}.get(); synExec.submit {}.get()
        }
        quick = null
        effThreads()
        fun need(n: String): Any = open(n) ?: throw IllegalStateException("缺模型 $n，请先导入")
        fun load(label: String, n: String): OrtSession {
            onLog("加载 $label …")
            val f = need(n); val t = System.nanoTime()
            val feature = n == ModelStore.HUBERT || n == ModelStore.RMVPE || n == ModelStore.FCPE
            val th = if (feature) effF else effS
            val create = { when (f) {
                is File -> OrtLoad.create(env, f) { sessionOptions(th, feature) }
                else -> OrtLoad.create(env, f.toString()) { sessionOptions(th, feature) }
            } }
            val sess = try {
                if (feature) affinity.featurePool(th, create) else affinity.synthPool(th, create)
            } catch (e: Exception) {
                if (f !is File || !OrtLoad.corrupt(e)) throw e
                val quarantined = f.renameTo(File(f.path + ".bad"))
                L.w("live 模型文件损坏：${f.name}，隔离为 .bad=$quarantined")
                throw IllegalStateException(OrtLoad.corruptMsg(n), e)
            }
            val mb = when (f) { is File -> f.length(); else -> 0L } shr 20
            L.i("live 加载 $n ${mb}MB 用时 ${(System.nanoTime() - t) / 1_000_000}ms 输入=${sess.inputInfo.map { (k, v) -> k + (v.info as? TensorInfo)?.shape?.contentToString() }}")
            return sess
        }
        L.i("live 配置：T=$T LEN=$LEN BLOCK=${BLOCK * 10}ms XF=${XF * 1000 / SR}ms WIN=${WIN48 * 1000 / SR}ms featThreads=$effF synThreads=$effS gate=${gateDb}dB tier=$tier ortStopIdleSpin=$adaptiveCpu")
        if (fixed != null) {
            netG = load("指定合成器", fixed.model)
        }
        fun phFor(s: OrtSession) = java.util.Random(11).let { r -> FloatArray(T * embOf(s)) { r.nextFloat() - 0.5f } }
        val pi = LongArray(T) { 120 }; val pf = FloatArray(T) { 300f }
        val key = if (fixed == null) pickKey() else ""
        var resident: String? = fixed?.model
        val cached = if (force || fixed != null) null else cachedPick(key)?.takeIf { pick ->
            try {
                netG = load("流式合成器", pick.name)
                val samples = synExec.measure { runNetG(phFor(netG!!), pi, pf).size }
                check(samples == (pick.blockMs / 10 + XF_FR) * UPP) { "缓存块长 ${pick.blockMs} ms，实际输出 $samples 个采样" }
                resident = pick.name
                true
            } catch (e: Throwable) {
                runCatching { netG?.closeOwned() }; netG = null
                if (e is java.util.concurrent.CancellationException || e is InterruptedException || (e !is Exception && e !is LinkageError)) throw e
                L.w("live 缓存合成器试跑失败，重新筛选：${pick.name} ${e.message}")
                false
            }
        }
        var measuredDim: Int? = null
        var featMs = 0L
        fun prepareFeatures(dim: Int) {
            if (measuredDim == dim) return
            measuredDim = dim
            val previousDim = emb
            emb = dim
            val v1 = dim == 256 && !hubWant
            // Switch feature weights only after previous work has drained. Cross-version voices reload at a block boundary.
            val current = hubert
            if (current != null && ((current.outputNames == setOf("feat9") && !v1) ||
                    (v1 && previousDim != dim) || (hubertNpu && previousDim != dim))) {
                current.closeOwned()
                hubert = null; hubertNpu = false; benchFeatMs = 0L
            }
            var reusedFeatures = hubert != null && previousDim == dim
            if (hubert == null && v1) hubert = openV1Head()
            if (hubert == null || (dim == 256 && "feat9" !in hubert!!.outputNames)) {
                hubert?.closeOwned(); hubert = null; reusedFeatures = false
                hubert = load("HuBERT", ModelStore.HUBERT)
            }
            checkHubert()
            // Pitch algorithm changed (and this choice has not been tried yet): swap only the pitch session and re-benchmark the features (alpha.27)
            if (f0 != null && f0Tried != f0Want) { L.i("live 音高算法 → ${if (f0Want == 1) "FCPE" else "RMVPE"}，重新加载音高模型"); runCatching { f0?.s?.closeOwned() }; f0 = null; benchFeatMs = 0 }
            val featWarm = reusedFeatures && f0 != null && benchFeatMs > 0 && !force
            if (f0 == null) { f0Tried = f0Want; f0 = openF0(f0Want) { l, n -> load(l, n) } }
            onLog("预热特征模型 …")
            // Warm up + benchmark the feature model (on a voice switch the feature model is untouched, reuse the last result and save over half a second)
            if (featWarm) {
                featMs = benchFeatMs
                // Even reusing a benchmark must run it once: after a long idle stretch (especially entering a game), mmap'd weight pages may have been reclaimed and big cores throttled,
                // so the first block would be several times slower (measured hubert 219 + rmvpe 362ms, 1 block dropped, the first sentence swallowed for about half a second). Run it hot first here
                val w = featExec.measure { warmFeat(2) }
                L.i("live 特征模型已在内存，沿用测速 ${featMs}ms（预热 $w）")
            }
            else runCatching { featExec.measure {
                val r = java.util.Random(7)
                val z = FloatArray(16320) { (r.nextFloat() - 0.5f) * 0.1f }
                runHubert(z); runF0(z)
                var th = 0L; var tr = 0L
                // The saved graph already passed a real output check. Its selection needs no new feature average.
                val runs = if (cached != null && !hubWant) 1 else 3
                repeat(runs) {
                    val a = System.nanoTime(); runHubert(z); val b = System.nanoTime(); runF0(z); val c = System.nanoTime()
                    th += b - a; tr += c - b
                }
                val t = System.nanoTime(); decimator.process(FloatArray(WIN48)); val td = System.nanoTime() - t
                val divisor = runs * 1_000_000L
                featMs = th / divisor + tr / divisor + td / 1_000_000
                benchFeatMs = featMs
                hubMs = th / divisor; f0Ms = tr / divisor
                lastFeatT = System.nanoTime()
                L.i("live 测速 hubert=${th / divisor}ms rmvpe=${tr / divisor}ms$f0Tag 抽取=${td / 1_000_000}ms 特征合计≈${featMs}ms repeats=$runs")
            } }.onFailure { L.e("live 特征预热失败", it); if (fixed != null) throw it }
        }
        // Streaming synthesizer: benchmark every version there is and use the fastest
        // Per candidate: measure synthesis time + read out its block length; pick the lowest-latency one among those with "features and synthesis both within 80% of block length", otherwise the most comfortable one
        fun bench(vp: VocPath, phone: FloatArray, frames: Int, runs: Int = 3, screened: Long? = null): Long? = try {
            synExec.measure {
                fun infer(times: LongArray?) {
                    val y = runSplit(vp, phone, pi, pf, rec = false, ms = times)
                    check(y.size == frames * UPP) { "${vp.kind} 输出长度与整图不一致" }
                }
                infer(null)
                screened ?: run {
                    val times = LongArray(2)
                    repeat(runs) { infer(times) }
                    val ms = ((times[0] + times[1]) / runs).coerceAtLeast(1)
                    L.i("live 声码器测速：${vp.kind} 前半图 ${times[0] / runs}ms + 声码器 ${times[1] / runs}ms = ${ms}ms（${vp.desc}）")
                    ms
                }
            }
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException || t is InterruptedException || (t !is Exception && t !is LinkageError)) throw t
            vocTrialFailed = true; L.e("live 声码器 ${vp.kind} 试跑失败", t); null
        }
        var chosen: RvcGraphScreen? = fixed?.let { RvcGraphScreen(it.model, -1, it.blockMs) } ?: cached
        if (chosen != null) {
            if (fixed == null) L.i("live 用首次测速结果：${chosen!!.name}（整图 ${chosen!!.ortMs}ms/块，块长 ${chosen!!.blockMs}ms）")
        } else {
            val cands = ArrayList<RvcGraphScreen>()
            var badFile = false
            val files = NETG_FILES.filter { open(it) != null }
            val joint = adaptiveCpu && tier == 0 && vocoder in listOf(0, 2) && files.size > 1 && NeonVocoder.fp16Supported()
            val screenedHops = mutableSetOf<Int>()
            for (n in files) {
                netG?.closeOwned(); netG = null; resident = null
                val s = try { load("测速 $n", n) } catch (t: Throwable) {
                    if (t is java.util.concurrent.CancellationException || t is InterruptedException) throw t
                    L.e("live 加载 $n 失败", t)
                    // File exists but cannot be read (protobuf parse failure, wrong format): most likely a corrupt voice file or an unsupported file was imported
                    if (t is ai.onnxruntime.OrtException) badFile = true
                    continue
                }
                netG = s
                val ph = phFor(s)
                runCatching { synExec.measure {
                    val len = runNetG(ph, pi, pf).size / UPP
                    val t = System.nanoTime(); repeat(3) { runNetG(ph, pi, pf) }
                    RvcGraphScreen(n, ((System.nanoTime() - t) / 3_000_000).coerceAtLeast(1L), (len - XF_FR) * 10)
                } }.onSuccess { c ->
                    resident = n
                    if (measuredDim == null) prepareFeatures(embOf(s))
                    // Screen one viable NEON path per native graph duration before selecting the graph.
                    val neon = if (joint && c.blockMs in listOf(300, 500) && c.blockMs !in screenedHops) {
                        onLog("验证 $n NEON …")
                        try {
                            buildVoc(open(n), s)?.use { bench(it, ph, c.blockMs / 10 + XF_FR, runs = 2) }
                        } catch (t: Throwable) {
                            if (t is java.util.concurrent.CancellationException || t is InterruptedException || (t !is Exception && t !is LinkageError)) throw t
                            L.e("live NEON 初筛失败 $n", t); null
                        }
                    } else null
                    if (neon != null) screenedHops += c.blockMs
                    cands += c.copy(neonMs = neon)
                    L.i("live 测速 $n ORT=${c.ortMs}ms NEON=${neon ?: "-"}ms 块长 ${c.blockMs}ms")
                }.onFailure {
                    s.closeOwned(); netG = null
                    if (it is java.util.concurrent.CancellationException || it is InterruptedException) throw it
                    L.e("live 测速 $n 失败", it)
                }
            }
            // Manual tier: choose only within the matching block length, falling back to all candidates when there is none
            val pool = when (tier) {
                1, 3 -> cands.filter { it.blockMs <= 300 }   // blockMs is in milliseconds (mistakenly written as a frame count since alpha33, the standard tier never matched)
                2 -> cands.filter { it.blockMs > 300 }
                else -> cands
            }.ifEmpty { if (tier != 0) L.w("live 本音色没有${if (tier == 2) "省电" else "标准"}档模型，改为自动"); cands }
            chosen = RvcGraphScreen.choose(pool, featMs, serial, tier == 0, vocoder == 2)
                ?: throw IllegalStateException(if (badFile) "音色文件损坏或格式不对，请删除该音色后重新下载或导入" else "缺流式合成器模型，请导入实时变声模型包")
        }
        // after-211: this conversion session already downgraded successfully (parameter-change reload / reload), so auto tier uses the downgraded block length directly instead of starting from the original tier and retrying
        val session = sessionTier
        val resume = session != null && session.applies(chosen?.name, tier, fixed != null, force, open(session.to) != null)
        if (resume && session != null) {
            L.i("RVC_TIER_RESUME from=${session.from} to=${session.to} toMs=${session.toBlockMs} reason=session-downshift-kept" +
                "（本次变声会话已降档成功，重载后直接沿用 ${session.toBlockMs}ms，不再从 ${chosen?.blockMs}ms 起；停止变声后清除）")
            chosen = RvcGraphScreen(session.to, -1, session.toBlockMs)
        }
        resumedTier = resume
        val pick = chosen!!
        val sameSession = resident == pick.name
        if (!sameSession) {
            netG?.closeOwned(); netG = null
            netG = load("流式合成器", pick.name)
        }
        curName = pick.name
        prepareFeatures(embOf(netG!!))
        index = null   // round7 N2: release the old index first (about 30 MB) before reading the new one, avoiding both on the heap at once
        index = loadIndex(emb)
        index?.let { L.i("live 检索索引：${it.ntotal} 条 × ${it.d} 维，${it.nlist} 簇，比例 $indexRate") }
        L.i("live 特征维度 $emb（${if (emb == 256) "RVC v1" else "RVC v2"}）${if (compatOf(netG!!) != null) " 兼容模式" else ""}")
        hubNpuNote = ""
        // mtknpu5: the first build + compile of the NPU HuBERT / pitch on the phone (9400+ measured about 12.5 s, 9500 about 36 s) produces no audio meanwhile; show a status-bar hint
        if (hubWant) onLog("准备 NPU 特征模型（首次约 10–40 秒）…")
        if (!hubWant && mtkHub != null) { runCatching { mtkHub?.close() }; mtkHub = null }
        // mtknpu8: on Dimensity, the pitch first compile and the HuBERT first compile run in parallel (each writes its own cache; precompile returns directly when a cache exists)
        val rmPre = if (hubWant && !hubertNpu && f0?.kind == 0 && MtkVocoder.supported && mtkRm == null)
            (open(ModelStore.RMVPE) as? File)?.let { rf -> Thread({
                runCatching {
                    val mels = mtkHubSamples().map { Rmvpe.padMel(Mel.logMel(it)) }
                    MtkRmvpe.precompile(rf, mels[0].second)
                }.onFailure { L.w("天玑 NPU 音高预编译出错（${it.message}），稍后按原流程再试") }
            }, "live-rmvpe-pre").also { it.start() } } else null
        if (hubWant && !hubertNpu) runCatching { featMs = tryNpuHubert(featMs) }.onFailure { L.e("live NPU HuBERT 失败，留在 CPU", it) }
        rmPre?.let { th -> runCatching { th.join(90_000) }; if (th.isAlive) L.w("天玑 NPU 音高预编译 90 s 还没完，先按原流程继续") }
        // alpha.7: on Dimensity, "HuBERT / pitch on NPU" also puts RMVPE's convolution part on the NPU (GRU stays on CPU)
        if (!hubWant && mtkRm != null) { runCatching { mtkRm?.close() }; mtkRm = null }
        // mtknpu5: Snapdragon likewise (same switch): the convolution stage goes to QNN HTP, the GRU tail stays on CPU
        if (hubWant && f0?.kind == 0 && (MtkVocoder.supported || qnnDirProvider != null))
            runCatching { featMs = tryMtkRmvpe(featMs) }.onFailure { L.e("live NPU 音高失败，留在 CPU", it) }
        LEN = if (sameSession && fixed == null) pick.blockMs / 10 + XF_FR
              else synExec.measure { runNetG(phFor(netG!!), pi, pf).size / UPP }
        CUT = if (tier == 3 && LEN == 35) 5 else 0
        updateTierNote()
        if (fixed != null && fixed.blockMs != BLOCK * 10) throw RvcBlockMismatch(BLOCK * 10)
        if (tier == 3 && CUT == 0) L.w("live 高级 0.25s 需要标准档（0.3 s）合成器，当前块长 ${(LEN - XF_FR) * 10}ms，按原块长运行")
        // Vocoder: ORT front half + native NEON fp16 / Snapdragon NPU running dec (stay on the ORT whole graph when it fails or is not worth it)
        onLog("验证声码器 …")
        var synMs = pick.ortMs
        var vocNote = ""
        voc?.close(); voc = null
        val ph0 = phFor(netG!!)
        val screenedOrt = fixed == null && cached == null && pick.ortMs > 0 && pick.blockMs == (LEN - XF_FR) * 10
        val ortMs = when {
            screenedOrt -> pick.ortMs
            (fixed == null && vocoder == 1 && !resume) || fixed?.backend == "NEON" -> -1L
            else -> runCatching { synExec.measure {
                fun infer() = compatOf(netG!!)?.let { runCompat(netG!!, it, ph0, pi, pf) } ?: runOrt(netG!!, ph0, pi, pf)
                if (fixed != null) infer()  // Calibration retains its own warm-up and three timed trials.
                val t = System.nanoTime(); repeat(3) { infer() }; (System.nanoTime() - t) / 3_000_000
            } }.onFailure { if (fixed != null) throw it }.getOrDefault(-1L)
        }
        if (fixed != null || ortMs > 0) synMs = ortMs
        val cands = ArrayList<Pair<VocPath, Long>>()
        vocTrialFailed = false
        if (vocoder == 0 || vocoder == 2) runCatching { buildVoc(open(pick.name), netG!!) }.onFailure { L.e("live NEON 声码器准备失败", it) }.getOrNull()
            ?.let { vp -> bench(vp, ph0, LEN, screened = pick.neonMs)?.let { cands += vp to it } ?: vp.close() }
        if (vocoder == 0 || vocoder == 3) runCatching { buildNpu(open(pick.name), netG!!, ph0, pi, pf) }.onFailure { vocTrialFailed = true; L.e("live NPU 声码器准备失败", it) }.getOrNull()
            ?.let { vp -> bench(vp, ph0, LEN)?.let { cands += vp to it } ?: vp.close() }
        if (ortMs >= 0) L.i("live 声码器测速：ORT 整图 ${ortMs}ms")
        // rt-overload: NPU verification SNR fell in the grey zone (15-20 dB) and failed -> try NEON fp16 first (use it when it keeps up), only then the ORT int8 whole graph
        val grey = if (fixed == null && (vocoder == 0 || vocoder == 3) && cands.none { it.first.kind == "NPU" })
            npuGrey.get()?.takeIf { RvcNpuGrey.grey(it) } else null
        var greyPick: VocPath? = null
        if (grey != null) {
            var neon = cands.firstOrNull { it.first.kind == "NEON" }
            if (neon == null) runCatching { buildVoc(open(pick.name), netG!!) }.onFailure { L.e("live NEON 声码器准备失败（NPU 灰区退路）", it) }.getOrNull()
                ?.let { vp -> bench(vp, ph0, LEN)?.let { ms -> neon = vp to ms; cands += vp to ms } ?: vp.close() }
            val choice = RvcNpuGrey.choose(grey, neon?.second, featMs, BLOCK * 10, serial)
            L.w("RVC_NPU_GREY snr=${"%.1f".format(grey)} neonMs=${neon?.second ?: "-"} featMs=$featMs blockMs=${BLOCK * 10} serial=$serial choice=$choice" +
                "（NPU 声码器校验在 ${RvcNpuGrey.LOW_DB.toInt()}–${RvcNpuGrey.HIGH_DB.toInt()} dB 灰区未通过：${if (choice == RvcNpuGrey.Choice.NEON) "改用 NEON fp16" else "NEON 跟不上，按原逻辑，音质可能下降"}）")
            if (choice == RvcNpuGrey.Choice.NEON) greyPick = neon?.first
        }
        val forced = cands.firstOrNull { it.first === greyPick } ?: cands.firstOrNull { (vocoder == 2 && it.first.kind == "NEON") || (vocoder == 3 && it.first.kind == "NPU") }
        val best = forced ?: cands.minByOrNull { it.second }?.takeIf { ortMs < 0 || it.second * 100 < ortMs * 95 }
        for ((vp, _) in cands) if (vp !== best?.first) vp.close()
        if (best != null) {
            voc = best.first; synMs = best.second; vocNote = if (best.first.kind == "NPU") " · NPU 声码器" else " · NEON 声码器"
            if (grey != null) vocNote += greyNote(grey, best.first.kind)
            L.i("live 声码器：用 ${best.first.kind}${if (greyPick != null && best.first === greyPick) "（NPU 灰区退路）" else if (forced != null) "（设置指定）" else "（${best.second}ms，ORT 整图 ${ortMs}ms）"}")
        } else if (vocoder != 1) {
            if (grey != null) vocNote = " · ORT 整图" + greyNote(grey, "ORT")
            L.i("live 声码器：用 ORT 整图（${ortMs}ms）${if (cands.isNotEmpty()) "，拆分通路不更快" else ""}")
        }
        // A session-downgrade carry-over is not the benchmark-chosen tier, so do not write the selection cache (the next start still follows the benchmark result)
        if (fixed == null && !resume) runCatching {
            val f = pickCache ?: return@runCatching
            val old = pickRows().filter { it[0] != key }
            val ms = ortMs.takeIf { it > 0 } ?: pick.ortMs
            writeAtomic(f.absoluteFile) { tmp ->
                val timing = "$ms|${best?.first?.kind ?: "ORT"}"
                tmp.writeText((listOf(listOf(key, pick.name, timing, "$LEN")) + old).take(16).flatten().joinToString("\n"))
            }
        }.onFailure { L.w("live 选档缓存未保存：${it.message}") }
        // mtknpu8: auto tier + features (HuBERT/pitch) and vocoder all on the NPU with enough headroom -> use advanced 0.25s directly (the standard-tier synthesizer walks 5 fewer frames per step).
        // When it cannot keep up, the existing logic (UNCROP) automatically falls back to standard 0.3s; effective for this run, re-judged at the next start
        autoCut = false
        val npuFeat = mtkHub != null || hubertNpu
        if (tier == 0 && fixed == null && !resume && LEN == 35 && CUT == 0 && compatOf(netG!!) == null && npuFeat && voc?.kind == "NPU" &&
            RvcAutoCut.fits(featMs, synMs, serial)) {
            CUT = 5; autoCut = true
            L.i("live 自动档：特征 ${featMs}ms + 合成 ${synMs}ms 都在 NPU 上且余量足，改用高级 0.25s（跟不上会自动退回 0.3s）")
        }
        firstSpeechBenchMs = if (featMs > 0 && synMs > 0) featMs + synMs else 0L
        val tier = if (BLOCK <= 25) "高级" else if (BLOCK <= 30) "标准" else "省电"
        benchSummary = (if (compatOf(netG!!) != null) "兼容模式·" else "") + "${tier}档：每步 ${BLOCK * 10}ms · 特征 ${featMs}ms · 合成 ${synMs}ms · 初筛估算负载 ${"%.0f".format((if (serial) synMs + featMs else maxOf(synMs, featMs)) * 100.0 / (BLOCK * 10))}%${if (serial) " · 串行" else ""}${if (f0?.kind == 1) " · 音高 FCPE" else ""}$vocNote" +
            (if (hubNpuNote.isEmpty()) "" else " · $hubNpuNote") + (if (resume) " · 沿用本次降档" else "")
        L.i("live 选用 ${pick.name} → $benchSummary")
        // phone15: the third segment "fail" = a split path (NPU/NEON) did not run "slower" but "errored on trial" (e.g. QNN 6031/6033, NPU busy or context not released).
        // The performance test thus does not pin "ORT whole graph" as the user setting (at 11-28 21:42 it was pinned to ORT exactly this way, and the NPU vocoder was never used afterwards)
        benchCfg = "${best?.first?.kind ?: "ORT"};${if (hubertNpu) 1 else 0}" + if (best == null && vocTrialFailed) ";fail" else ""
        if ((if (serial) synMs + featMs else maxOf(synMs, featMs)) > BLOCK * 10) L.w("live 本机最快的档位也超预算，会断音")
        if (fixed != null) {
            check(fixed.model == curName && fixed.blockMs == BLOCK * 10 && fixed.backend == (voc?.kind ?: "ORT")) {
                "候选不可用：${fixed.model}/${fixed.blockMs}/${fixed.backend}，实际 $curName/${BLOCK * 10}/${voc?.kind ?: "ORT"}"
            }
            check(affinity.verified()) { "亲和性未核实：${affinity.report()}" }
            check(featMs > 0 && synMs >= 0)
            quick = RvcQuick(featMs, synMs.coerceAtLeast(1))
        }
        L.i("RVC_CONFIG model=$curName backend=${voc?.kind ?: "ORT"} blockMs=${BLOCK * 10} featThreads=$effF synThreads=$effS serial=$serial fusedNeon=${voc?.decoderPool?.fusedLayout ?: false} affinity=${affinity.report()}")
        onConfig?.invoke(BLOCK * 10)
        loadComplete = true
        if (CpuPin.qualcomm || fixed == null) {
            val path = if (!CpuPin.qualcomm) "" else when {
                fixed != null -> "path=profile "
                cached != null -> "path=pick-cache "
                else -> "path=screen "
            }
            L.i("RVC_STARTUP ${path}pickCache=${cached != null} resident=$sameSession reusedOrtTrial=$screenedOrt loadMs=${(System.nanoTime() - loadStart) / 1_000_000}")
        }
        onLog("模型就绪")
    }

    // ---- Auto downgrade: dropped blocks / stream breaks >=3 within 10 s -> hot-switch to the power-saving tier (this run only, no benchmark-cache write)
    private val trouble = RvcPressureWindow()
    @Volatile private var shifting = false
    @Volatile private var shiftWorker: Thread? = null
    @Volatile private var startT = 0L
    @Volatile private var noB50Logged = false
    @Volatile private var temporaryTier = false
    private class TierGraph(val session: OrtSession, val split: VocPath?, val name: String, val frames: Int, val hints: HintPools) {
        fun close() { runCatching { split?.close() }; runCatching { session.closeOwned() } }
    }
    private data class StandardGraph(val name: String, val frames: Int)
    @Volatile private var originalStandard: StandardGraph? = null
    // Only the synthesis executor transfers the retained graph. Native teardown runs off the audio path.
    private var heldStandard: TierGraph? = null
    private var tierCleanup = java.util.concurrent.CompletableFuture.completedFuture<Void>(null)
    private fun discardStandard() {
        val old = heldStandard ?: return
        heldStandard = null
        tierCleanup = tierCleanup.thenRunAsync { old.close() }
    }
    private val tierTrial = RvcTierTrial(SR)
    /** after-211: original tier's over-budget / stream-break statistics ([RvcTierOverload]), snapshotted as [trialEvidence] when the trial starts */
    private val tierOverload = RvcTierOverload()
    @Volatile private var trialEvidence: RvcTierOverload.Snapshot? = null
    /** after-211: record that this conversion session downgraded successfully (kept across engine rebuilds by the injection service, cleared when conversion stops); on load, auto tier uses the downgraded block length from this directly */
    @Volatile internal var sessionTier: RvcSessionTier? = null
    /** Called when a downgrade is kept (trial KEEP, or insufficient evidence but the original tier sustained over-budget), for the injection service to record */
    internal var onTierKept: ((RvcSessionTier) -> Unit)? = null
    /** The current synthesizer directly carries over the downgraded block length per [sessionTier] */
    @Volatile private var resumedTier = false
    private fun rememberKept() {
        val from = originalStandard?.name ?: return
        val to = curName ?: return
        val st = RvcSessionTier(from, to, BLOCK * 10)
        sessionTier = st
        runCatching { onTierKept?.invoke(st) }.onFailure { L.e("live 降档记录回调失败", it) }
    }
    private class TierBoundary(val samples: Int) {
        val captureReady = java.util.concurrent.CompletableFuture<Void>()
    }
    @Volatile private var tierBoundary: TierBoundary? = null
    private var offlineMode = false

    /** Called on a dropped block or a shell output stream break */
    fun noteTrouble(src: String) {
        if (running && ("断流" in src || "丢块" in src)) tierOverload.trouble(System.nanoTime() / 1_000_000L)
        considerRecovery(src, sustained = false)
    }

    @Volatile private var largerHeldLogNs = 0L
    private fun considerRecovery(src: String, sustained: Boolean, inputOverload: Boolean = false) {
        if (!running || shifting || replay != null || offlineMode) return
        val protectStandard = inputOverload && adaptiveCpu
        val next = nextRvcTier(tier, CUT > 0, BLOCK * 10, protectStandard)
        if (profile == null && (next == RvcTierStep.NONE || noB50Logged)) return
        val now = System.nanoTime()
        // Capture debt can trigger a wider graph from auto or from an uncropped 250 ms tier as well.
        // Compare against actual 300 ms completions at this voice before paying to load another graph.
        val compareWide = profile == null && adaptiveCpu && io is BufferedIo &&
            next == RvcTierStep.LARGER_MODEL && BLOCK * 10 == 300
        val before = if (compareWide) {
            val rate = tierTrial.reference(now) ?: return
            // 2.1.4-alpha.1: on Dimensity, try a longer block only under sustained overload (a few breaks from a transient stall do not count), at most one record per 10 s
            if (CpuPin.mediaTek && !tierOverload.canTryLarger(now / 1_000_000L, BLOCK * 10, inputOverload)) {
                if (now - largerHeldLogNs >= 10_000_000_000L) {
                    largerHeldLogNs = now
                    L.i("live 换长块暂缓：未持续过载（$src）${tierOverload.snapshot(now / 1_000_000L, BLOCK * 10).line()}")
                }
                return
            }
            rate
        } else null
        synchronized(trouble) {
            // A multi-block measurement of growing capture debt already excludes a one-off cold-start stall.
            if (!running || shifting || (!protectStandard && now - startT < 5_000_000_000L)) return
            if (!sustained && !trouble.repeated(now)) return
            trouble.clear()
            if (profile == null) shifting = true
        }
        val reason = if (sustained) src else "10 秒内累计至少三次丢块或输出断流（最近：$src）"
        when {
            profile != null -> profileFault(reason)
            next == RvcTierStep.UNCROP -> upBlock(reason)
            else -> changeTier(reason, before)
        }
    }

    /** Advanced 0.25s cannot keep up: clear CUT on the synthesis thread and return to standard 0.3s (effective for this run) */
    private fun upBlock(src: String) {
        L.w("live 高级 0.25s：$src → 退回标准 0.3s")
        synExec.execute {
            try {
                if (!running) return@execute
                CUT = 0
                resetRuntimeSchedule()
                benchSummary = "标准档(高级跟不上自动退回)：每步 ${BLOCK * 10}ms"
                L.i("live 已退回标准档，每步 ${BLOCK * 10}ms（本次运行有效）")
                health.reset(); startT = System.nanoTime()
                onConfig?.invoke(BLOCK * 10)
            } finally { shifting = false }
        }
    }

    /** Synthesizer currently in use (standard name) */
    @Volatile private var curName: String? = null

    /** Reason prepareLargerGraph returned null (for logs; before rt-overload it was always written as "no larger block length available", conflated with "keep the NPU vocoder") */
    @Volatile private var largerMiss = ""

    private fun prepareLargerGraph(): TierGraph? {
        largerMiss = "没有块长更大的合成器"
        var best: OrtSession? = null
        var prepared: VocPath? = null
        try {
            fun opts() = sessionOptions(effS)
            val ph = FloatArray(T * emb)
            val pi = LongArray(T) { 120 }; val pf = FloatArray(T) { 300f }
            var bestName = ""; var bestFile: Any? = null; var bestLen = Int.MAX_VALUE
            for (n in NETG_FILES) {
                if (!running) return null
                if (n == curName || n.endsWith("_compat.onnx")) continue
                val f = open(n) ?: continue
                val sess = runCatching {
                    affinity.synthPool(effS) {
                        if (f is File) OrtLoad.create(env, f, ::opts) else OrtLoad.create(env, f.toString(), ::opts)
                    }
                }.onFailure { L.e("live 加载 $n 失败", it) }.getOrNull() ?: continue
                val len = runCatching {
                    check(embOf(sess) == emb)
                    val compatible = compatOf(sess)
                    (if (compatible == null) runOrt(sess, ph, pi, pf) else runCompat(sess, compatible, ph, pi, pf)).size / UPP
                }.onFailure { L.e("live 降档候选 $n 后台试跑失败", it) }.getOrDefault(-1)
                if (len > LEN && len < bestLen) {
                    best?.closeOwned()
                    best = sess; bestLen = len; bestName = n; bestFile = f
                } else sess.closeOwned()
            }
            val newSynth = best ?: return null
            if (running && voc != null) {
                // rt-overload: when the current vocoder is an NPU vocoder, first prepare an NPU vocoder for the larger-block synthesizer (the QNN graph has a fixed shape per block length, a tier change needs another graph,
                // about 5-9 s compile the first time, then read from cache). Previously only NEON was prepared here, then NEON was compared against the NPU in use -> "keep NPU" forever,
                // while the log said "this voice has no larger block length available" (7 times in a Xiaomi 14 log), and b50 + NPU (load 27-31%) was never even a candidate
                if (voc?.kind == "NPU" && (vocoder == 0 || vocoder == 3)) {
                    prepared = runCatching { buildNpu(bestFile, newSynth, ph, pi, pf) }
                        .onFailure { L.e("live 换档：更大块长的 NPU 声码器准备失败", it) }.getOrNull()
                    if (prepared == null) L.w("live 换档：块长 ${(bestLen - XF_FR) * 10}ms 的 NPU 声码器不可用，改试 NEON")
                    else L.i("live 换档：块长 ${(bestLen - XF_FR) * 10}ms 的 NPU 声码器已就绪（旧档一直出声）")
                }
                if (prepared == null) prepared = runCatching { buildVoc(bestFile, newSynth) }
                    .onFailure { L.e("live 换档后声码器准备失败，用 ORT 整图", it) }.getOrNull()
                prepared?.let { v ->
                    if (runCatching { check(runSplit(v, ph, pi, pf, rec = false).size == bestLen * UPP) }.isFailure) {
                        v.close(); prepared = null
                        L.w("live 降档后声码器试跑失败，用已验证的 ORT 整图")
                    }
                }
            }
            // A larger graph cannot retain the QNN vocoder. Verify the replacement has headroom
            // before giving up the working accelerator. CPU-only graph changes use the live tier trial.
            if (voc?.kind == "NPU") {
                val nextBlockMs = (bestLen - XF_FR) * 10
                val currentBlockMs = BLOCK * 10
                val currentSynMs = lastSynMs
                val split = prepared
                val compatible = compatOf(newSynth)
                fun infer() = when {
                    split != null -> runSplit(split, ph, pi, pf, rec = false)
                    compatible != null -> runCompat(newSynth, compatible, ph, pi, pf)
                    else -> runOrt(newSynth, ph, pi, pf)
                }
                infer()
                val start = System.nanoTime()
                repeat(2) { infer() }
                val ms = (System.nanoTime() - start) / 2_000_000.0
                // alpha.8: when features cannot keep up (e.g. NPU HuBERT fell back to CPU, throttling), a longer block runs features less often, so switch whenever the candidate synthesis has headroom,
                // no longer comparing synthesis time alone (12-13 Xiaomi MT6991: with features at 300-1100ms per 300ms block, the NPU was kept because synthesis was 109 vs 228ms, backlog grew to seconds)
                val featOver = lastFeatMs >= currentBlockMs * 0.8
                if (currentSynMs <= 0 || ms > nextBlockMs * 0.6 || (!featOver && ms * currentBlockMs >= currentSynMs * nextBlockMs.toDouble())) {
                    L.w("live 保留 NPU 声码器：当前 ${currentSynMs}ms/${currentBlockMs}ms，候选（${split?.kind ?: "ORT 整图"}）${"%.0f".format(ms)}ms/${nextBlockMs}ms")
                    largerMiss = "块长 ${nextBlockMs}ms 的候选（${split?.kind ?: "ORT 整图"}）不比当前 NPU 划算"
                    return null
                }
                L.i("live 换档候选：块长 ${nextBlockMs}ms ${split?.kind ?: "ORT 整图"} 合成 ${"%.0f".format(ms)}ms（负载 ${"%.0f".format(ms * 100 / nextBlockMs)}%），当前 ${currentSynMs}ms/${currentBlockMs}ms" +
                    if (featOver) "；特征 ${lastFeatMs}ms 跟不上，换长块" else "")
            }
            return TierGraph(newSynth, prepared, bestName, bestLen, snapshotHintPools(newSynth, prepared)).also {
                best = null; prepared = null
            }
        } finally { runCatching { prepared?.close() }; runCatching { best?.closeOwned() } }
    }

    private fun changeTier(src: String, before: RvcTierTrial.Rate? = null, restore: Boolean = false) {
        L.w("live $src → " + if (restore) "切回已保留的原档" else "查找块长更大的档位")
        val boundary = if (restore) TierBoundary((checkNotNull(originalStandard).frames - XF_FR) * UPP) else null
        val worker = Thread({
            val started = System.nanoTime()
            var prepared: TierGraph? = null
            var retired: TierGraph? = null
            try {
                fun commit() {
                    if (!running) return
                    val next = checkNotNull(if (restore) heldStandard else prepared)
                    val old = TierGraph(checkNotNull(netG), voc, checkNotNull(curName), LEN, hintPools)
                    if (before != null) {
                        check(heldStandard == null)
                        heldStandard = old; originalStandard = StandardGraph(old.name, old.frames)
                        tierTrial.begin(before)
                        val evidence = tierOverload.snapshot(System.nanoTime() / 1_000_000L, BLOCK * 10)
                        trialEvidence = evidence
                        L.i("RVC_TIER_TRIAL action=TRY tier=$tier fromMs=${BLOCK * 10} toMs=${(next.frames - XF_FR) * 10} standardAudioMsPerSecond=${before.audioMsPerSecond} ${evidence.line()}")
                    } else retired = old
                    netG = next.session; voc = next.split; LEN = next.frames; curName = next.name
                    if (restore) heldStandard = null else prepared = null
                    temporaryTier = !restore
                    bindHintPools(next.hints)
                    resetRuntimeSchedule()
                    benchSummary = (if (restore) "标准档(已恢复)" else "省电档(自动)") + "：每步 ${BLOCK * 10}ms" +
                        (voc?.let { " · ${it.kind} 声码器" } ?: "")
                    if (restore) L.i("RVC_TIER_TRIAL action=RESTORED model=$curName blockMs=${BLOCK * 10} backend=${voc?.kind ?: "ORT"} source=resident requestToCommitMs=${(System.nanoTime() - started) / 1_000_000}")
                    else L.i("live 已自动降档到 $curName，每步 ${BLOCK * 10}ms（本次运行有效，下次开始仍按测速结果）")
                    runCatching { onConfig?.invoke(BLOCK * 10) }.onFailure { L.e("live 降档通知失败", it) }
                }
                if (boundary != null) {
                    // All old features enqueue their synthesis before this marker. New features can run while old synthesis finishes.
                    val committed = boundary.captureReady.thenRunAsync({}, featExec).thenRunAsync(::commit, synExec)
                    synchronized(trouble) {
                        if (running) tierBoundary = boundary else boundary.captureReady.complete(null)
                    }
                    committed.join()
                } else {
                    prepared = prepareLargerGraph()
                    if (prepared == null) {
                        if (running) { noB50Logged = true; L.w("live 更大块长不可用（$largerMiss），本次保留当前档位") }
                        return@Thread
                    }
                    synExec.measure { commit() }
                }
            } catch (t: Throwable) { L.e("live 自动降档失败", t) }
            finally {
                if (boundary != null) tierBoundary = null
                retired?.close(); prepared?.close()
                runCatching { phLocal.get()?.second?.close() }; phLocal.remove()
                shifting = false
            }
        }, "live-downshift")
        synchronized(trouble) {
            if (!running) { shifting = false; return }
            shiftWorker = worker
            worker.start()
        }
    }

    fun start() {
        if (running) return
        if (pump != null) awaitStoppedWork()
        mv2?.takeIf { it.loaded }?.let { m ->
            val o = checkNotNull(io) { "没有音频接口" }
            running = true; startT = System.nanoTime()
            m.start(o, { gateDb }, { semis })
            return
        }
        if (temporaryTier) load({})
        originalStandard = null; tierTrial.reset(); trialEvidence = null; tierOverload.clear()
        // A prepared graph may have waited idle before this start. Verify its workers on the control thread.
        netG?.let { hintPools = snapshotHintPools(it, voc) }
        resetRuntimeSchedule()
        running = true
        health.reset(); noB50Logged = false; speechGate.reset(); phAcc = 0f; lastLagMs = 0
        awaitingSpeechAfterQuiet = true
        startT = System.nanoTime(); synchronized(trouble) { trouble.clear() }
        // The last run's advanced 0.25s could not keep up and fell back to standard: restore on restart
        if ((tier == 3 || autoCut) && LEN == 35 && CUT == 0 && netG != null) { CUT = 5; L.i("live 高级 0.25s：恢复每步 ${BLOCK * 10}ms"); onConfig?.invoke(BLOCK * 10) }
        history.clear(); fresh = 0; sinceSub = 0; pulledTotal = 0; dnFresh = true; tgIn.reset(); tgOut.reset(); prevTail = null; fenv.reset(); fenvLatMs = 0; synchronized(stFenv) { stFenv.clear() }; dropped = 0; gated = 0; blkSeq = 0; synchronized(this) { wWork.clear(); wFeat.clear(); wSyn.clear(); wLag.clear(); stFeat.clear(); stSyn.clear(); stLag.clear(); stPre.clear(); stDec.clear(); nBlocks = 0; nOver = 0
            stQueue.clear(); stWait.clear(); stLagIn.clear(); stCapDrops = 0; stCapMs = 0; capDrops = 0; capDroppedSamples = 0
            stSilMs = 0; silenceTrimmedSamples = 0; admitDrops = 0; wAdm.clear(); twDrop0 = 0; twGated0 = 0 }
        runStartNs = System.nanoTime()
        // alpha.31: one line records this run's effective scheduling (feedback logs show at a glance which path was taken)
        L.i("RVC_SCHED 调度方式=${RvcSched.pathLabel(adaptiveCpu)}${if (profile != null && !schedPr3) "（有测速配置）" else ""} 积压处理=${RvcBacklog.label(backlogMode)} " +
            "ADPF=${RvcAdpf.label(adpfTight)} 绑核=${if (pinCores.isNotEmpty()) "大核 cpu${pinCores.joinToString(",")}" else if (profile != null) "测速配置 ${profile?.placement}" else "系统调度"} " +
            "NPU退NEON=${if (npuGreyNeon) "开" else "关"} 块长=${BLOCK * 10}ms 线程=$effF/$effS${if (serial) " 串行" else ""} " +
            "平台=${if (CpuPin.mediaTek) "天玑" else "非天玑"} 在途上限=${if (adaptiveCpu) "3（排队等名额）" else "2–3（满则丢块，alpha.27）"}")
        spk.reset(); focus?.reset()
        synExec.execute { outGain = 1f; hint.start(affinity.stageTids, activeHintHelpers(), RvcAdpf.targetNs(BLOCK * 10, adpfTight), RvcAdpf.label(adpfTight)) }
        // Restarted after a pause without reloading: warm up on the feature thread before the first block arrives, in parallel with the first block's recording
        if (hubert != null && f0 != null && System.nanoTime() - lastFeatT > 10_000_000_000L) featExec.execute {
            if (running) runCatching { L.i("live 开始前预热特征模型（闲置 ${(System.nanoTime() - lastFeatT) / 1_000_000_000}s）：${warmFeat(1)}") }
        }
        L.i("live 开始，semis=$semis inputBackpressure=${if (io is BufferedIo) "source-fifo" else "caller-paced"}" +
            if (spk.active) "，声纹门限 放行阈值=${"%.2f".format(spk.threshold)} 拦截阈值=${"%.2f".format(spk.blockThreshold)}" else "")
        pump = Thread({
            try { boost(); pumpLoop() }
            catch (_: InterruptedException) { /* stop interrupts an idle reader */ }
            catch (e: Exception) { L.e("live 音频泵", e); profileFault("音频泵失败：${e.message}"); running = false }
            finally { synchronized(trouble) { tierBoundary?.captureReady?.complete(null) } }
        }, "live-pump").apply { start() }
    }

    private data class ReplaySample(
        val lag: Long, val feat: Long, val syn: Long, val inputWait: Long, val synthWait: Long,
        val resample: Long, val hubertAndIndex: Long, val rmvpe: Long, val emit: Long, val pre: Long, val dec: Long
    )
    private val replaySamples = ArrayList<ReplaySample>()
    @Volatile private var replay: RvcReplayClock? = null
    @Volatile private var replayError: String? = null

    private fun profileFault(reason: String) {
        if (profile == null) return
        measuredStartRejected = true
        if (replay != null) { replayError = reason; return }
        if (running && health.firstFailure()) {
            L.w("RVC_PROFILE_FALLBACK reason=$reason")
            onProfileFailure?.invoke(reason)
        }
    }

    /** Replay precisely the same speech through the live pump, bounded in-flight stages and overlap/add. */
    fun replayTrial(cancelled: () -> Boolean = { false }): RvcReplay =
        replaySpeech(BenchmarkSpeech.read48k(), 2, "bench-speech-6sx2", cancelled = cancelled)

    internal fun replaySpeech(speech: ShortArray, repetitions: Int, label: String,
                              produced: ((ShortArray) -> Unit)? = null, mixed: ((ShortArray) -> Unit)? = null,
                              cancelled: () -> Boolean = { false }): RvcReplay {
        val cfg = checkNotNull(profile)
        check(!running && quickTrial().featMs > 0)
        // An asynchronous focus filter retains input. Feed a bounded tail to flush the final speech block.
        val clock = RvcReplayClock(speech, BLOCK_S, if (focus?.enabled == true) SR else 0, repetitions, mixed,
            startupHoldMs = if (adaptiveCpu && !measuredStartRejected) cfg.startupHoldMs ?: 0 else 0)
        val old = io
        check(!cancelled()) { "测速已取消" }
        io = object : BufferedIo {
            override fun pull(max: Int) = clock.pull(max)
            override fun push(pcm: ShortArray) { clock.push(pcm); produced?.invoke(pcm) }
            override fun queuedInputSamples() = clock.queuedInputSamples()
            override fun overwrittenInputSamples() = clock.inputLostSamples
            override fun silencePaceCredit(blockSamples: Int) = clock.silencePaceCredit(blockSamples)
        }
        replaySamples.clear(); replayError = null; replay = clock
        try {
            start()
            val deadline = clock.readyNs(clock.blocks.toLong()) + 10_000_000_000L
            while (clock.writes < clock.blocks || blockOrder.pending != 0) {
                check(!cancelled() && running) { "测速已取消" }
                clock.queuedInputSamples()
                check(clock.inputLostSamples == 0L) { "重放输入环覆写 ${clock.inputLostSamples} 个采样" }
                replayError?.let { error(it) }
                check(System.nanoTime() < deadline) { "重放尾部排空超时" }
                Thread.sleep(10)
            }
            stop(); awaitStoppedWork()
            replayError?.let { error(it) }
            check(affinity.verified() && cfg.backend == (voc?.kind ?: "ORT")) { "重放的实际后端或调度发生变化" }
            val minInferences = if (mixed != null) 1 else 4
            check(clock.writes == clock.blocks && clock.signal && replaySamples.size >= minInferences) { "人声重放没有足够的有效推理输出" }
            fun p(f: (ReplaySample) -> Long, quantile: Double = .95) = RvcReplayClock.percentile(replaySamples.map(f), quantile)
            val elapsed = clock.elapsedMs().coerceAtLeast(1)
            val lost = dropped.toInt() + ((clock.clippedFrames + BLOCK_S - 1) / BLOCK_S).toInt()
            val actual = clock.blocks - lost
            val detail = "speech=$label model=${cfg.model} backend=${cfg.backend} blockMs=${cfg.blockMs} featThreads=$effF synThreads=$effS serial=$serial" +
                " fusedNeon=${voc?.decoderPool?.fusedLayout ?: false}" +
                " placement=${cfg.placement} inferred=${replaySamples.size} gated=$gated primeMs=${cfg.blockMs + 80} clippedSamples=${clock.clippedFrames}" +
                " startupPadSamples=${clock.startupPadSamples} rebufferPadSamples=${clock.rebufferPadSamples} playoutReadSamples=${clock.readSamples}" +
                " featP50Ms=${p({it.feat}, .5)} featP95Ms=${p({it.feat})} synP50Ms=${p({it.syn}, .5)} synP95Ms=${p({it.syn})}" +
                " inputWaitP95Ms=${p({it.inputWait})} synthWaitP95Ms=${p({it.synthWait})} resampleP95Ms=${p({it.resample})}" +
                " hubertIndexP95Ms=${p({it.hubertAndIndex})} rmvpeP95Ms=${p({it.rmvpe})} emitP95Ms=${p({it.emit})}" +
                " preP95Ms=${p({it.pre})} decP95Ms=${p({it.dec})} affinity=${affinity.report()}"
            val result = RvcReplay(clock.blocks, actual.coerceAtLeast(0), elapsed, p({it.lag}, .5), p({it.lag}),
                clock.queueP95Ms(), lost, clock.underruns, detail, outputSpanMs = clock.outputSpanMs(),
                pendingAtMixerP95Ms = clock.pendingAtMixerP95Ms())
            val startup = if (adaptiveCpu && result.continuous(cfg.blockMs) && replaySamples.size >= clock.blocks / 2)
                clock.compareStartup() else null
            if (startup != null) L.i("RVC_PRIME_REPLAY model=${cfg.model} blockMs=${cfg.blockMs} backend=${cfg.backend} " +
                "validationBlocks=${startup.validationBlocks} holdMs=${startup.holdMs} legacyStartMs=${startup.legacy.startMs} " +
                "trialStartMs=${startup.trial.startMs} legacyUnderruns=${startup.legacy.underruns} trialUnderruns=${startup.trial.underruns} " +
                "trialLowWaterMs=${startup.trial.lowWaterTicks * 10} passed=${startup.passed}")
            L.i("RVC_REPLAY blocks=${clock.blocks} outputBlocks=$actual elapsedMs=$elapsed lagP50Ms=${result.lagP50Ms} lagP95Ms=${result.lagP95Ms}" +
                " outputSpanMs=${result.outputSpanMs} queueP95Ms=${result.queueP95Ms} pendingAtMixerP95Ms=${result.pendingAtMixerP95Ms} drops=$lost underruns=${clock.underruns} $detail")
            return if (startup == null) result else result.copy(startupExperiment = startup.report(),
                acceptedStartupHoldMs = startup.holdMs.takeIf { startup.passed })
        } finally {
            stop(); if (pump != null) awaitStoppedWork()
            if (mixed != null) L.i("RVC_LISTEN residualSamples=${clock.finishListening()}")
            io = old; replay = null
        }
    }

    /**
     * Offline conversion of a whole segment (for record-play mode): feed block by block, waiting for the previous
     * block to finish before feeding the next, dropping nothing. [pcm48] is 48 kHz mono; returns same-rate audio.
     * Requires [load] first. Blocking call.
     */
    fun offline(pcm48: ShortArray, progress: (Float) -> Unit): ShortArray {
        // Speaker voice (MeanVC2): a different engine, going through MeanVc2Live's offline path (previously it fell straight into the RVC branch and reported "missing streaming synthesizer model")
        mv2?.takeIf { it.loaded && mv2Voice }?.let { m -> check(!running) { "推理运行中不能录播转换" }; return m.offline(pcm48, semis, progress) }
        val tail = SR                                     // Pad 1 s of silence at the end to flush the blocks inside the pipeline
        val total = pcm48.size + tail
        val out = java.io.ByteArrayOutputStream(total * 2)
        var pos = 0
        val inputConsumed = java.util.concurrent.CountDownLatch(1)
        val old = io
        offlineMode = true
        io = object : Io {
            override fun pull(max: Int): ShortArray {
                if (pos >= total) { inputConsumed.countDown(); return ShortArray(0) }
                while (blockOrder.pending > 0 && running) Thread.sleep(3)
                val n = minOf(BLOCK_S, total - pos)
                val a = ShortArray(n) { i -> val j = pos + i; if (j < pcm48.size) pcm48[j] else 0 }
                pos += n; progress(pos.toFloat() / total)
                return a
            }
            override fun push(pcm: ShortArray) {
                synchronized(out) { for (v in pcm) { out.write(v.toInt() and 0xff); out.write((v.toInt() shr 8) and 0xff) } }
            }
        }
        try {
            start()
            while (!inputConsumed.await(100, java.util.concurrent.TimeUnit.MILLISECONDS))
                check(running && pump?.isAlive == true) { "录播输入中断" }
            // The pump has requested more input after submitting every complete source block.
            featExec.submit {}.get()
            synExec.submit {}.get()
        } finally { stop(); awaitStoppedWork(); offlineMode = false; io = old }
        val b = synchronized(out) { out.toByteArray() }
        val y = ShortArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort() }
        // Streaming has about one block of latency: strip the latency segment at the head and align the length with the input
        val lead = minOf(maxOf(0, y.size - pcm48.size), XF)
        return y.copyOfRange(minOf(lead, y.size), minOf(y.size, lead + pcm48.size))
    }

    /** Whether the inference pipeline is running (required for a hot voice switch) */
    val isRunning get() = running

    /**
     * Hot-switch the voice mid-conversion (2.1.1-alpha.10). Previously switching voices required stopping inference
     * and reloading, during which the output buffer drained empty (stream breaks, pops), and a new voice's first NPU
     * use still waited 4-9 s for compilation before audio. Now:
     * 1. The old synthesizer keeps producing audio while this thread loads the new synthesizer (benchmark-cache hits
     *    are used as-is; on a miss, reuse the current filename/block length instead of a full re-benchmark mid-conversion) and trial-runs it once;
     * 2. Swap atomically at a block boundary: the feature thread switches feature dimension/retrieval index first,
     *    then the synthesis thread swaps the synthesizer, keeping block order intact; the new voice's first block and
     *    the old voice's tail still crossfade by 50 ms as usual. Output via the ORT whole graph first, then the [onLive] callback;
     * 3. Prepare NEON / NPU vocoders in the background per settings (including first-compile), and swap in on the synthesis thread when ready; abandon when [stale] is true (switched again / stopped).
     * Returning null = already swapped in; "" = superseded by a newer switch, nothing to do; other = reason a hot switch is impossible, the caller falls back to "stop and reload".
     */
    fun hotSwap(onLog: (String) -> Unit, onLive: () -> Unit, stale: () -> Boolean): String? {
        // P3: speaker voice -> speaker voice only swaps the target speaker (setTarget on the inference thread, fed to avoid stream breaks); RVC <-> speaker voice are different engines and cold-start
        val m = mv2
        if (m != null || mv2Voice) {
            if (m == null || !m.loaded) return "RVC → MeanVC2 声纹音色需要换引擎，停下重载"
            val f = open0(MeanVc2Stream.SHELL_EMB) as? File ?: return "MeanVC2 声纹 → RVC 音色需要换引擎，停下重载"
            if (!running) return "推理没在运行"
            if (stale()) return ""
            onLog("切换声纹音色 …")
            val t0 = System.nanoTime()
            m.swap(f)
            L.i("live 热切换：声纹音色已换上，用时 ${(System.nanoTime() - t0) / 1_000_000}ms")
            onLive()
            return null
        }
        if (!running || netG == null || hubert == null || f0 == null) return "推理没在运行"
        val deadline = System.nanoTime() + 8_000_000_000L
        while (true) {
            if (stale() || !running) return ""
            val reserved = synchronized(trouble) { if (shifting) false else { shifting = true; true } }
            if (reserved) break
            if (System.nanoTime() >= deadline) return "等待自动换档超时"
            Thread.sleep(50)
        }
        try { return hotSwap0(onLog, onLive, stale) } finally { shifting = false }
    }

    private fun hotSwap0(onLog: (String) -> Unit, onLive: () -> Unit, stale: () -> Boolean): String? {
        val t0 = System.nanoTime()
        fun ms(t: Long) = (System.nanoTime() - t) / 1_000_000
        fun opts() = sessionOptions(effS)
        val key = pickKey()
        val previousVoiceStandard = originalStandard
        // With a measured config (sidefx correction): reuse the current config's synthesizer slot, block length, threads and backend instead of consulting the per-voice selection cache
        val fixed = profile
        val savedPick = if (fixed != null) null else cachedPick(key)
        var name = fixed?.model?.takeIf { open(it) != null } ?: savedPick?.name
        if (fixed != null && name == null) return "测速配置的合成器 ${fixed.model} 新音色没有"
        val cached = savedPick != null
        if (name == null) name = (previousVoiceStandard?.name ?: curName)?.takeIf { open(it) != null }
            ?: NETG_FILES.firstOrNull { !it.endsWith("_compat.onnx") && open(it) != null } ?: NETG_FILES.firstOrNull { open(it) != null }
        val pick = name ?: return "缺流式合成器模型"
        onLog("加载合成器 …")
        val f = open(pick) ?: return "缺模型 $pick"
        val tl = System.nanoTime()
        val ns = try { affinity.synthPool(effS) { if (f is File) OrtLoad.create(env, f, ::opts) else OrtLoad.create(env, f.toString(), ::opts) } }
                 catch (t: Throwable) { L.e("live 热切换：加载 $pick 失败", t); return "加载 $pick 失败" }
        var owned = false   // ns is handed to the pipeline, which then owns closing it
        var newHub: OrtSession? = null
        var newMtkHub: MtkHubert.Hub? = null
        var oldHub: OrtSession? = null
        try {
            L.i("live 热切换：加载 $pick ${((f as? File)?.length() ?: 0L) shr 20}MB 用时 ${ms(tl)}ms（${if (fixed != null) "沿用当前测速配置 ${fixed.label()}" else if (cached) "测速缓存" else "无测速缓存，沿用当前块长对应文件"}）")
            val ne = embOf(ns)
            val wanted = if (ne == 256) "feat9" else "feat"
            if (ne != emb && ne == 256 && !hubWant) newHub = openV1Head()
            // mtknpu7: when a voice switch crosses v1/v2, swap in the new dimension's NPU HuBERT on the spot if it was already generated (cache load < 1 s); if never generated, use CPU first
            // and generate it at the next conversion start (previously a hot switch across dimensions stayed on CPU until conversion restarted; 12-13 8 Gen3 measured features 45 -> 120 ms)
            var newHubNpu = false
            if (ne != emb && hubWant) {
                val hf = open(ModelStore.HUBERT) as? File
                if (hf != null && MtkVocoder.supported) {
                    if (MtkHubert.ready(hf, ne)) newMtkHub = runCatching { MtkHubert.open(hf, ne, mtkHubSamples()) { error("热切换不做校验") } }
                        .onFailure { L.e("live 热切换：天玑 NPU HuBERT 换维度失败，用 CPU", it) }.getOrNull()
                    L.i("live 热切换：特征维度 $emb → $ne，天玑 NPU HuBERT ${if (newMtkHub != null) "已换上（${newMtkHub?.desc}）" else "这一维度还没编译过，先用 CPU，下次开始变声时编译"}")
                } else if (hf != null) {
                    val dir = runCatching { qnnDirProvider?.invoke() }.getOrNull()
                    if (dir != null && QnnHubStatic.ready(hf, ne) && QnnVocoder.init(dir)) {
                        newHub = runCatching { QnnHubStatic.open(env, dir, hf, ne, mtkHubSamples()) { error("热切换不做校验") }?.session }
                            .onFailure { L.e("live 热切换：骁龙 NPU HuBERT 换维度失败，用 CPU", it) }.getOrNull()
                        newHubNpu = newHub != null
                    }
                    L.i("live 热切换：特征维度 $emb → $ne，骁龙 NPU HuBERT ${if (newHubNpu) "已换上（缓存）" else "这一维度还没生成过，先用 CPU，下次开始变声时生成"}")
                }
            }
            if (newHub == null && ne != emb && (hubertNpu || wanted !in hubert!!.outputNames)) {
                val source = open(ModelStore.HUBERT) ?: return "缺 HuBERT 基础模型"
                newHub = affinity.featurePool(effF) {
                    if (source is File) OrtLoad.create(env, source) { sessionOptions(effF, true) }
                    else OrtLoad.create(env, source.toString()) { sessionOptions(effF, true) }
                }
                if (wanted !in newHub.outputNames) return "基础模型缺 $wanted 输出"
                val test = runHubert(FloatArray(WIN48 / 3), s = newHub, dimension = ne).first
                if (test.size != T * ne || !test.all(Float::isFinite)) return "备用 HuBERT 试跑失败"
            }
            if (ne == 256 && wanted !in (newHub ?: hubert!!).outputNames) return "RVC v1 音色需要新版基础模型"
            val ph = FloatArray(T * ne) { (Math.random().toFloat() - 0.5f) }
            val pi = LongArray(T) { 120 }; val pf = FloatArray(T) { 300f }
            val cp = compatOf(ns)
            // Trial run: take the block length, and warm the weight pages along the way (the first block will not be slow from a cold start)
            val tr = System.nanoTime()
            val nl = runCatching { (if (cp != null) runCompat(ns, cp, ph, pi, pf) else runOrt(ns, ph, pi, pf)).size / UPP }
                .onFailure { L.e("live 热切换：试跑 $pick 失败", it) }.getOrDefault(-1)
            val ortMs1 = ms(tr)
            if (nl <= XF_FR) return "试跑新合成器失败"
            if (previousVoiceStandard != null && nl != previousVoiceStandard.frames) return "新音色需要按手动标准档重载"
            if (fixed != null && nl != LEN) return "新音色块长与测速配置不同"
            val ix = loadIndex(ne)
            if (stale()) { L.i("live 热切换：已被新的切换取代，不换 $pick"); return "" }
            // The live capture clock keeps advancing while shadow benchmarks compete with actual speech.
            val liveBackend = if (adaptiveCpu) RvcGraphScreen.liveBackend(vocoder, savedPick, (nl - XF_FR) * 10) else null
            val wantVoc = vocoder != 1 && liveBackend != "ORT" && cp == null && f is File
            fun bench(vp: VocPath): Long? = runCatching {
                val runs = if (liveBackend == null) 3 else 1
                if (liveBackend == null) runSplit(vp, ph, pi, pf, rec = false)
                val m = LongArray(2)
                repeat(runs) { runSplit(vp, ph, pi, pf, rec = false, ms = m) }
                L.i("live 声码器试跑：${vp.kind} 前半图 ${m[0] / runs}ms + 声码器 ${m[1] / runs}ms，次数=$runs")
                (m[0] + m[1]) / runs
            }.onFailure { L.e("live 声码器 ${vp.kind} 试跑失败", it) }.getOrNull()
            // rt-overload: when set to NPU (or a Dimensity cache selected the NPU), first prepare the new voice's NPU vocoder in the background while the old voice keeps producing audio,
            // then swap the synthesizer and the NPU vocoder together when ready, instead of switching to the ORT int8 whole graph first (formerly a rough 1-36 s transition).
            // Wait at most HOT_PREBUILD_WAIT_MS (UI switch timeout 60 s); on timeout, output via ORT first as before and swap in when ready. NPU grey-zone fallback to NEON also happens here
            val npuFirst = wantVoc && (vocoder == 3 || (vocoder == 0 && liveBackend == "NPU"))
            val prep = if (npuFirst) java.util.concurrent.CompletableFuture<HotVoc>().also { fut ->
                Thread({
                    // mtknpu8: drop the background preparation (QNN first compile can reach 17 s) to background priority, so it does not contend for big cores with the old voice's inference (12-09 switching to a voice: synthesis 511ms, dropped block)
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    fut.complete(runCatching { prepareHotNpu(f, ns, ph, pi, pf, nl, ::bench) }
                        .onFailure { L.e("live 热切换：后台准备 NPU 声码器出错", it) }.getOrDefault(HotVoc(null, 0, null)))
                }, "live-hot-voc").start()
            } else null
            var early: HotVoc? = null
            if (prep != null) {
                onLog("准备新音色的 NPU 声码器 …")
                val tp = System.nanoTime()
                val until = tp + HOT_PREBUILD_WAIT_MS * 1_000_000L
                while (!prep.isDone && !stale() && System.nanoTime() < until) runCatching { prep.get(200, java.util.concurrent.TimeUnit.MILLISECONDS) }
                if (stale()) {
                    prep.thenAccept { it.vp?.close() }
                    L.i("live 热切换：准备 NPU 声码器时被新的切换/停止取代，不换 $pick"); return ""
                }
                if (prep.isDone) {
                    val got = prep.get()
                    early = got
                    val gv = got.vp
                    if (gv == null) L.i("live 热切换：新音色 NPU 声码器不可用（${ms(tp)}ms），按原逻辑先用 ORT 整图")
                    else L.i("live 热切换：新音色 ${gv.kind} 声码器已在后台准备好（${ms(tp)}ms，期间旧音色一直出声）")
                } else L.w("live 热切换：NPU 声码器 ${HOT_PREBUILD_WAIT_MS}ms 内没准备好，先用 ORT 整图出声，准备好再换上")
            }
            val earlyVoc = early?.vp
            // Swap in: the feature thread switches dimension/index first (later blocks extract features at the new dimension), then queue onto the synthesis thread (after all earlier blocks' synthesis)
            val st = java.util.concurrent.atomic.AtomicInteger(0)   // 0 waiting 1 swapped in 2 caller gave up waiting
            val done = java.util.concurrent.CountDownLatch(1)
            var oldS: OrtSession? = null; var oldV: VocPath? = null
            val ortHints = snapshotHintPools(ns, earlyVoc, newHub ?: hubert)
            featExec.execute {
                if (newHub != null) { oldHub = hubert; hubert = newHub; hubertNpu = newHubNpu; benchFeatMs = 0 }
                if (newMtkHub != null) { val om = mtkHub; mtkHub = newMtkHub; hubNpuFails.set(0); runCatching { om?.close() } }
                if (ne != emb && hubWant) hubNpuNote = if (newHubNpu || newMtkHub != null) "HuBERT NPU（${if (ne == 256) "v1" else "v2"}）" else "HuBERT NPU：新维度先用 CPU"
                emb = ne; index = ix
                synExec.execute {
                    val os = netG; val ov = voc
                    netG = ns; voc = earlyVoc; curName = pick; noB50Logged = false
                    if (previousVoiceStandard != null) temporaryTier = false
                    resumedTier = false; trialEvidence = null
                    discardStandard(); originalStandard = null; tierTrial.reset()
                    resetRuntimeSchedule()
                    val blk0 = BLOCK
                    LEN = nl; CUT = if ((tier == 3 || autoCut) && nl == 35) 5 else 0
                    updateTierNote()
                    bindHintPools(ortHints)
                    health.reset(); startT = System.nanoTime(); synchronized(trouble) { trouble.clear() }
                    if (BLOCK != blk0) onConfig?.invoke(BLOCK * 10)
                    if (st.compareAndSet(0, 1)) { oldS = os; oldV = ov } else {
                        runCatching { ov?.close() }; runCatching { os?.closeOwned() }; runCatching { oldHub?.closeOwned() }
                    }
                    done.countDown()
                }
            }
            owned = true
            if (!done.await(10, java.util.concurrent.TimeUnit.SECONDS) && st.compareAndSet(0, 2)) {
                L.w("live 热切换：流水线 10 s 没轮到换合成器（会在轮到时换上）")
                return null
            }
            awaitNativeWork { done.await() }
            runCatching { oldV?.close() }; runCatching { oldS?.closeOwned() }; runCatching { oldHub?.closeOwned() }
            if (index != null) L.i("live 检索索引：${ix?.ntotal} 条 × ${ix?.d} 维，${ix?.nlist} 簇，比例 $indexRate")
            L.i("live 特征维度 $emb（${if (emb == 256) "RVC v1" else "RVC v2"}）${if (cp != null) " 兼容模式" else ""}")
            if (adaptiveCpu) L.i("RVC_HOT_BACKEND requested=$vocoder cached=${savedPick?.preparedBackend} selected=${if (wantVoc) liveBackend else "ORT"}")
            if (earlyVoc != null) {
                val e = checkNotNull(early)
                val note = (if (earlyVoc.kind == "NPU") " · NPU 声码器" else " · NEON 声码器") + (e.grey?.let { greyNote(it, earlyVoc.kind) } ?: "")
                benchSummary = hotSummary(e.ms, false, note)
                benchCfg = "${earlyVoc.kind};${if (hubertNpu) 1 else 0}"
                L.i("live 热切换：已换上 $pick + ${earlyVoc.kind} 声码器（块长 ${BLOCK * 10}ms，没有 ORT 过渡），从开始切换到出声 ${ms(t0)}ms，旧音色一直出声到换上为止")
                onLive()
                return null
            }
            benchSummary = hotSummary(ortMs1, cp != null, early?.grey?.let { greyNote(it, "ORT") } ?: "") + if (wantVoc && early == null) " · 声码器准备中" else ""
            benchCfg = "ORT;${if (hubertNpu) 1 else 0}"
            L.i("live 热切换：已换上 $pick（ORT 整图出声，块长 ${BLOCK * 10}ms），从开始切换到出声 ${ms(t0)}ms，旧音色一直出声到换上为止")
            onLive()
            if (!wantVoc) return null
            // Already prepared in the background (npuFirst) with an "unavailable" result: the original logic simply stayed on the ORT whole graph, do not retry once more.
            // Exception: failures from insufficient Java heap (old and new voices coexisting) -- the old voice is released by now, retry once (12-13 iQOO Neo9 Pro hot-switch noise)
            val oomRetry = early?.oom == true && !stale()
            if (early != null && !oomRetry) return null
            if (oomRetry) {
                System.gc()
                L.i("live 热切换：旧音色已释放（${NeonVocoder.heapLine()}），重试新音色的 NPU 声码器，期间 ORT 整图出声")
                onLog("重试 NPU 声码器 …")
            }
            // ---- Stage 2: prepare the NEON / NPU vocoder in the background (in parallel with inference; both sides equally slow-biased in benchmarks)
            val tv = System.nanoTime()
            val ortMs = if (liveBackend == null && vocoder == 0 && !stale()) runCatching {
                runOrt(ns, ph, pi, pf); val t = System.nanoTime(); repeat(3) { runOrt(ns, ph, pi, pf) }; (System.nanoTime() - t) / 3_000_000
            }.getOrDefault(-1L) else ortMs1
            val cands = ArrayList<Pair<VocPath, Long>>()
            var grey: Double? = null
            var greyPick: VocPath? = null
            if (prep != null && !oomRetry) {
                // Background preparation not waited for within the timeout: wait for it to finish, then swap in the original way (ORT whole graph outputs meanwhile)
                val r = awaitNativeWork { prep.get() }
                r.vp?.let { vp -> cands += vp to r.ms; if (r.grey != null) greyPick = vp }
                grey = r.grey
            } else {
                if ((vocoder == 0 || vocoder == 2) && (liveBackend == null || liveBackend == "NEON") && !stale()) runCatching { buildVoc(f, ns) }.onFailure { L.e("live NEON 声码器准备失败", it) }.getOrNull()
                    ?.let { vp -> bench(vp)?.let { cands += vp to it } ?: vp.close() }
                if ((vocoder == 0 || vocoder == 3) && (liveBackend == null || liveBackend == "NPU") && !stale()) runCatching { buildNpu(f, ns, ph, pi, pf) }.onFailure { L.e("live NPU 声码器准备失败", it) }.getOrNull()
                    ?.let { vp -> bench(vp)?.let { cands += vp to it } ?: vp.close() }
                // Auto: NPU grey zone failed and NEON keeps up -> use NEON (rt-overload)
                if (vocoder == 0 && cands.none { it.first.kind == "NPU" }) npuGrey.get()?.takeIf { RvcNpuGrey.grey(it) }?.let { snr ->
                    grey = snr
                    val neon = cands.firstOrNull { it.first.kind == "NEON" }
                    val choice = RvcNpuGrey.choose(snr, neon?.second, lastFeatMs.takeIf { it > 0 } ?: benchFeatMs, (nl - XF_FR) * 10, serial)
                    L.w("RVC_NPU_GREY snr=${"%.1f".format(snr)} neonMs=${neon?.second ?: "-"} blockMs=${(nl - XF_FR) * 10} choice=$choice（热切换）")
                    if (choice == RvcNpuGrey.Choice.NEON) greyPick = neon?.first
                }
            }
            val forced = cands.firstOrNull { it.first === greyPick } ?: cands.firstOrNull { it.first.kind == liveBackend || (vocoder == 2 && it.first.kind == "NEON") || (vocoder == 3 && it.first.kind == "NPU") }
            val best = forced ?: cands.minByOrNull { it.second }?.takeIf { ortMs < 0 || it.second * 100 < ortMs * 95 }
            for ((vp, _) in cands) if (vp !== best?.first) vp.close()
            if (best == null || stale()) {
                best?.first?.close()
                benchSummary = hotSummary(ortMs, false, grey?.let { greyNote(it, "ORT") } ?: "")
                L.i(if (stale()) "live 热切换：声码器准备被新的切换/停止取代，留在 ORT 整图" else "live 声码器：用 ORT 整图（${ortMs}ms）${if (cands.isNotEmpty()) "，拆分通路不更快" else ""}")
                return null
            }
            val ok = java.util.concurrent.CountDownLatch(1)
            val put = AtomicInteger(0) // 0 pending, 1 owned by synth, 2 abandoned by caller
            val splitHints = snapshotHintPools(ns, best.first)
            synExec.execute {
                if (netG === ns && running && !stale() && put.compareAndSet(0, 1)) {
                    voc = best.first; startT = System.nanoTime(); synchronized(trouble) { trouble.clear() }
                    bindHintPools(splitHints)
                }
                ok.countDown()
            }
            runCatching { ok.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            if (put.compareAndSet(0, 2)) { best.first.close(); benchSummary = hotSummary(ortMs, false, ""); L.i("live 热切换：新声码器已作废"); return null }
            val note = (if (best.first.kind == "NPU") " · NPU 声码器" else " · NEON 声码器") + (grey?.let { greyNote(it, best.first.kind) } ?: "")
            benchSummary = hotSummary(best.second, false, note)
            benchCfg = "${best.first.kind};${if (hubertNpu) 1 else 0}"
            L.i("live 热切换：声码器换成 ${best.first.kind}${if (liveBackend != null && vocoder == 0) "（复用准备结果）" else if (forced != null) "（设置指定）" else "（${best.second}ms，ORT 整图 ${ortMs}ms）"}，后台准备用时 ${ms(tv)}ms（期间 ORT 整图出声）")
            return null
        } finally { if (!owned) { runCatching { newHub?.closeOwned() }; runCatching { newMtkHub?.close() }; runCatching { ns.closeOwned() } } }
    }

    /** Vocoder prepared in the background for a hot switch (rt-overload): [vp] = null means unavailable; [grey] = verification SNR when the NPU grey zone fell back to NEON / ORT */
    private class HotVoc(val vp: VocPath?, val ms: Long, val grey: Double?, val oom: Boolean = false)

    /**
     * Before a hot switch, prepare and trial-run the new voice's NPU vocoder in the background (live-hot-voc thread);
     * when NPU verification lands in the grey zone, try NEON fp16 instead and use it only if it keeps up.
     * The old voice keeps inferring meanwhile (two QNN sessions coexist; unverified on real hardware).
     */
    private fun prepareHotNpu(f: Any?, ns: OrtSession, ph: FloatArray, pi: LongArray, pf: FloatArray, frames: Int,
                              bench: (VocPath) -> Long?): HotVoc {
        val blockMs = (frames - XF_FR) * 10
        NeonVocoder.lastOom = false
        var oom = false
        val npu = runCatching { buildNpu(f, ns, ph, pi, pf) }.onFailure {
            if (it is OutOfMemoryError) oom = true
            L.e("live NPU 声码器准备失败${if (it is OutOfMemoryError) "（内存不足：${NeonVocoder.heapLine()}，旧音色释放后重试）" else ""}", it)
        }.getOrNull()
        if (NeonVocoder.lastOom) oom = true
        if (npu == null && oom) return HotVoc(null, 0, null, oom = true)
        if (npu != null) {
            val ms = bench(npu) ?: run { npu.close(); return HotVoc(null, 0, null) }
            return HotVoc(npu, ms, null)
        }
        val snr = npuGrey.get()?.takeIf { RvcNpuGrey.grey(it) } ?: return HotVoc(null, 0, null)
        val neon = runCatching { buildVoc(f, ns) }.onFailure { L.e("live NEON 声码器准备失败（NPU 灰区退路）", it) }.getOrNull()
        val neonMs = neon?.let(bench)
        val choice = RvcNpuGrey.choose(snr, neonMs, lastFeatMs.takeIf { it > 0 } ?: benchFeatMs, blockMs, serial)
        L.w("RVC_NPU_GREY snr=${"%.1f".format(snr)} neonMs=${neonMs ?: "-"} blockMs=$blockMs serial=$serial choice=$choice（热切换，后台准备）")
        if (choice == RvcNpuGrey.Choice.NEON && neon != null && neonMs != null) return HotVoc(neon, neonMs, snr)
        neon?.close()
        return HotVoc(null, 0, snr)
    }

    /** Benchmark summary in the same format as the end of [load] (for hot switches; feature timing carries over from the last benchmark) */
    private fun hotSummary(synMs: Long, compat: Boolean, vocNote: String): String {
        val featMs = benchFeatMs
        val tn = if (BLOCK <= 25) "高级" else if (BLOCK <= 30) "标准" else "省电"
        return (if (compat) "兼容模式·" else "") + "${tn}档：每步 ${BLOCK * 10}ms · 特征 ${featMs}ms · 合成 ${synMs}ms · 初筛估算负载 ${"%.0f".format((if (serial) synMs + featMs else maxOf(synMs, featMs)) * 100.0 / (BLOCK * 10))}%${if (serial) " · 串行" else ""}${if (f0?.kind == 1) " · 音高 FCPE" else ""}$vocNote"
    }

    fun stop() {
        mv2?.let { m -> if (m.loaded) { m.stop(); running = false; return } }
        if (running) L.i("live 停止：共 $blkSeq 块，丢 $dropped，静音 $gated" + if (spk.blocked > 0) "，声纹压低 ${spk.blocked}" else "")
        synchronized(trouble) {
            if (running) {
                running = false
                tierBoundary?.captureReady?.complete(null)
                synExec.execute { hint.close(); discardStandard(); originalStandard = null; tierTrial.reset() }
            }
        }
        pump?.interrupt()
    }

    private fun awaitStoppedWork() {
        awaitNativeWork { pump?.join() }
        awaitNativeWork { shiftWorker?.join() }
        // Features enqueue synth work; drain in producer order before swapping I/O or freeing native handles.
        featExec.measure {}
        synExec.measure { discardStandard(); tierCleanup }.join()
        pump = null; shiftWorker = null
    }

    /**
     * Switch voices: close only the synthesizer session and keep HuBERT/RMVPE (the next [load] loads only the new
     * synthesizer, so switching is fast and the memory peak is low). If running, stop first and close after in-flight blocks finish.
     */
    fun dropSynth() {
        stop()
        // A first voice selection can mark a brand-new engine dirty before its affinity policy is configured.
        if (pump == null && shiftWorker == null && netG == null && voc == null) return
        awaitStoppedWork()
        runCatching { voc?.close() }; voc = null; runCatching { parkedVoc?.close() }; parkedVoc = null; runCatching { netG?.closeOwned() }; netG = null
        curName = null; noB50Logged = false; temporaryTier = false; resumedTier = false; index = null
        L.i("live 换音色：保留特征模型，只重载合成器")
    }

    fun release() {
        mv2Drop()
        if (featExec.isShutdown) {
            check(affinity.verifyReleased()) { "释放后线程亲和性核验失败：${affinity.report()}" }
            return
        }
        stop()
        awaitStoppedWork()
        synExec.measure { hint.close(); phLocal.get()?.second?.close(); phLocal.remove() }
        spk.close()
        runCatching { hubert?.closeOwned() }; runCatching { f0?.s?.closeOwned() }; runCatching { voc?.close() }; runCatching { netG?.closeOwned() }
        hubert = null; f0 = null; voc = null; netG = null; hubertNpu = false
        runCatching { mtkHub?.close() }; mtkHub = null
        runCatching { mtkRm?.close() }; mtkRm = null
        index = null
        featExec.shutdown(); synExec.shutdown()
        awaitNativeWork { featExec.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS) }
        awaitNativeWork { synExec.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS) }
        check(affinity.verifyReleased()) { "释放后线程亲和性核验失败：${affinity.report()}" }
    }

    /** Release the optional retrieval index under heap pressure; the current block retains its own reference. */
    fun trimMemory(): String {
        val ix = index ?: return ""
        index = null
        L.w("live 内存吃紧：释放检索索引（${ix.ntotal} 条 × ${ix.d} 维），本次跳过检索")
        return "检索索引 ${ix.ntotal}×${ix.d}"
    }

    private fun pumpLoop() {
        val inputPace = RvcInputPace(SR)
        var previousOverwrite = (io as? BufferedIo)?.overwrittenInputSamples() ?: 0
        fun nextStep(): Int {
            val boundary = tierBoundary ?: return BLOCK_S
            if (!boundary.captureReady.isDone) {
                L.i("RVC_TIER_TRIAL action=CAPTURE_SWITCH toMs=${boundary.samples * 1000 / SR}")
                boundary.captureReady.complete(null)
            }
            return boundary.samples
        }
        var collecting = BLOCK_S
        while (running) {
            val tp = System.nanoTime()
            if (fresh == 0) collecting = nextStep()
            val raw = io?.pull(collecting - fresh) ?: ShortArray(0)
            val pullMs = (System.nanoTime() - tp) / 1_000_000
            if (lastPullT != 0L && raw.isNotEmpty()) pullGapMax = maxOf(pullGapMax, (tp - lastPullT) / 1_000_000)
            if (raw.isNotEmpty()) { lastPullT = tp; pulls++; pullSamples += raw.size }
            // Speaker focus (Alkove): AEC is already done on the shell recording thread (micRing holds AEC-processed audio); here it is processed before the history window / input noise reduction /
            // speaker gate / RVC. Output contains only ready samples (about one hop less at the head); on error AlkoveFocus bypasses to raw PCM itself
            // 2.1.1-alpha.6: focus runs on a dedicated thread; here we only enqueue and take already-processed samples, no longer waiting synchronously; when off, drain what remains in its queue
            val fc = focus
            val got = if (fc != null && raw.isNotEmpty() && (fc.enabled || fc.pending())) fc.process(raw) else raw
            if (pullMs > 30) L.w("live 拉取慢：${pullMs}ms")
            if (tp - pumpStatT > 5_000_000_000L) {
                if (pumpStatT != 0L) L.m("live 拉取/5s 次数=$pulls 样本=${pullSamples * 1000 / SR}ms 最大间隔=${pullGapMax}ms 在途=${blockOrder.pending}")
                pumpStatT = tp; pulls = 0; pullSamples = 0; pullGapMax = 0
            }
            if (raw.isEmpty()) { try { Thread.sleep(15) } catch (_: InterruptedException) { return }; continue }
            if (got.isEmpty()) continue   // Focus: samples are still in the processing thread / Alkove's 16 ms hop
            if (spk.active) spk.feed(got)
            val voiceEnd = spk.mark()
            var pos = 0
            while (pos < got.size && running) {
                val measured = replay
                if (measured != null && blkSeq >= measured.blocks) break
                if (fresh == 0) collecting = nextStep()
                val step = collecting
                val take = minOf(step - fresh, got.size - pos)
                history.append(got, pos, take)
                pos += take; fresh += take; sinceSub += take; pulledTotal += take
                if (fresh < step) break
                fresh = 0
                val id = ++blkSeq
                val readyNs = replay?.readyNs(id) ?: System.nanoTime()
                // v27 scheduling (alpha.27 c29129b verbatim): drop this block when in-flight is full and pad a silence block instead, no queuing for a slot
                val legacyAdmit = !adaptiveCpu && replay == null && !offlineMode
                val block = if (!legacyAdmit) blockOrder.acquire(step) else {
                    val cap = Rvc27Admit.cap(System.nanoTime() - startT, steadyHeadroom())
                    if (cap == 3 && blockOrder.pending == 2 && System.nanoTime() - startT >= 2_000_000_000L) {
                        spikeTolerated++
                        if (spikeTolerated % 20 == 1L) L.i("live 块#$id 尖峰容忍：在途 2 块但稳态有余量，多排 1 块不丢（累计 $spikeTolerated 次）")
                    }
                    blockOrder.tryAcquire(step, cap) ?: run {
                        synchronized(this) { dropped++; admitDrops++; noteAdmit(true) }
                        L.w("live 块#$id 丢弃：处理跟不上（在途 ${blockOrder.pending}），按顺序补静音 ${step * 1000 / SR}ms（淡出/淡入）")
                        // after-212a3: previously an all-zero block was pushed directly here -- the 2-3 in-flight blocks had not been sent yet, so silence would insert ahead of them (wrong order),
                        // with hard cuts on both sides, the "electric tone" users heard. Now sent in order behind the in-flight blocks and through emit(): previous tail fades out, next head fades in (XF)
                        runCatching { featExec.execute { runCatching { synExec.execute { try { if (running) emit(FloatArray(step + XF)) } catch (e: Exception) { L.e("丢块补静音失败", e) } } } } }
                        noteTrouble("丢块")
                        null
                    }
                }
                if (block == null) continue
                val buffered = io as? BufferedIo
                val queued0 = buffered?.queuedInputSamples() ?: 0
                val overwrite = buffered?.overwrittenInputSamples() ?: 0L
                val blockMs = step * 1000 / SR
                if (block.waitNs > 0) {
                    L.m("RVC_BACKPRESSURE block=$id waitMs=${block.waitNs / 1_000_000} inputQueuedSamples=$queued0 blockMs=$blockMs")
                }
                if (overwrite > previousOverwrite) {
                    L.w("RVC_CAPTURE_OVERRUN block=$id lostSamples=${overwrite - previousOverwrite} totalSamples=$overwrite")
                }
                previousOverwrite = overwrite
                // Input backlog handling (alpha.31, RvcBacklog; replaces alpha.30's fixed 1.5-block drop-oldest): when the backlog exceeds the cap,
                // (1) first compress inter-sentence silence in the backlog (long pauses below the silence gate), catching up to 1 block; (2) still over the cap, drop speech segments (oldest whole block, faded in/out), counted separately.
                // Benchmark replay / offline / tier-switch boundary blocks are not handled (replay must measure the real backlog; boundary blocks' lengths differ from capture-rounded ones)
                var capDrop = 0
                var silCut = 0
                val mode = backlogMode
                if (buffered != null && replay == null && !offlineMode && step == BLOCK_S && mode != RvcBacklog.OFF) {
                    val since = (System.nanoTime() - runStartNs) / 1_000_000
                    val fade = SR * RvcBacklog.FADE_MS / 1000
                    val silWant = RvcBacklog.silenceWant(mode, queued0, step, since)
                    if (silWant > 0) {
                        silCut = buffered.compressQueuedSilence(fade, silWant, gateDb, fade)
                        if (silCut > 0) {
                            synchronized(this) { silenceTrimmedSamples += silCut; stSilMs += silCut * 1000L / SR }
                            L.i("RVC_BACKLOG_SILENCE block=$id trimmedMs=${silCut * 1000 / SR} queuedMs=${queued0 * 1000 / SR} limitMs=${RvcBacklog.limitSamples(mode, step) * 1000 / SR} " +
                                "gateDb=${gateDb} totalMs=${silenceTrimmedSamples * 1000 / SR}（积压超过上限，先压缩句间静音）")
                        }
                    }
                    val left = (queued0 - silCut).coerceAtLeast(0)
                    val hold = RvcBacklog.hold(targetRec, if (targetOpenNs == 0L) Long.MAX_VALUE else (System.nanoTime() - targetOpenNs) / 1_000_000)
                    val want = RvcBacklog.speechDrop(mode, left, step, SR, since, hold)
                    if (want > 0) {
                        capDrop = buffered.dropQueuedInput(fade, want, fade)
                        if (capDrop > 0) {
                            val blocks = (capDrop + step - 1) / step
                            synchronized(this) { dropped += blocks; capDrops += blocks; capDroppedSamples += capDrop; stCapDrops += blocks; stCapMs += capDrop * 1000L / SR }
                            L.w("RVC_INPUT_CAP block=$id droppedMs=${capDrop * 1000 / SR} queuedMs=${queued0 * 1000 / SR} afterSilenceMs=${left * 1000 / SR} " +
                                "limitMs=${RvcBacklog.limitSamples(mode, step) * 1000 / SR} mode=${RvcBacklog.label(mode)} fadeMs=${RvcBacklog.FADE_MS} inFlight=${blockOrder.pending} " +
                                "totalDrops=$capDrops totalDroppedMs=${capDroppedSamples * 1000 / SR} speechDroppedSamples=$capDroppedSamples targetRec=$targetRec hold=$hold" +
                                "（压缩静音后积压仍超过上限，丢掉最旧 ${capDrop * 1000 / SR}ms 说话段）")
                            // With no measured config, counted like alpha.26's "dropped blocks" toward the 3-in-10s load-shedding judgement (considerRecovery -> larger block length).
                            // With a measured config (Dimensity) it is not counted: config deactivation still follows its original health judgement and is not triggered early by drops added here
                            if (profile == null) noteTrouble("输入积压超上限丢块")
                        }
                    }
                }
                val queued = queued0 - silCut
                val qMs = (queued - capDrop).coerceAtLeast(0) * 1000L / SR
                synchronized(this) { stQueue.add(queued0 * 1000L / SR); stWait.add(block.waitNs / 1_000_000) }
                if (buffered != null && replay == null && !offlineMode && step == BLOCK_S) {
                    val now = System.nanoTime()
                    // Dropped recording counts as "lost" just like overwritten audio: otherwise once the cap holds the backlog down, sustained overload would no longer trigger a tier downgrade
                    // Compressed-away silence also counts as "lost": sustained overload must still be able to trigger a downgrade
                    if (inputPace.slowing(step, queued - capDrop, overwrite + capDroppedSamples + silenceTrimmedSamples, now)) {
                        lastInputOverloadNs = now
                        L.m("RVC_INPUT_PRESSURE block=$id blockMs=$blockMs admittedMs=${3 * blockMs} " +
                            "elapsedMs=${inputPace.elapsedMs} queuedMs=${queued * 1000 / SR} " +
                            "growthMs=${inputPace.growthSamples * 1000 / SR}")
                        considerRecovery("采集积压持续增长：接收 ${3 * blockMs}ms 音频用时 ${inputPace.elapsedMs}ms",
                            sustained = true, inputOverload = true)
                    }
                }
                val win = history.snapshot()
                val adv = sinceSub; sinceSub = 0
                submit(block, win, id, readyNs, adv, voiceEnd - (got.size - pos), pulledTotal, qMs)
            }
        }
    }

    /** Input noise reduction: process only the newly arrived adv samples (with 2048 samples of context ahead), appended to the end of dnHist; returns the denoised window */
    private fun denoiseWindow(win48: FloatArray, adv: Int): FloatArray {
        val ctxN = 2048
        val a = if (dnFresh) WIN48 - ctxN else adv.coerceIn(1, WIN48 - ctxN)
        val s0 = WIN48 - a - ctxN
        val y = tgIn.process(win48.copyOfRange(s0, WIN48), ctxN)
        System.arraycopy(dnHist, a, dnHist, 0, WIN48 - a)
        System.arraycopy(y, ctxN, dnHist, WIN48 - a, a)
        if (dnFresh) System.arraycopy(y, 0, dnHist, s0, ctxN)
        dnFresh = false
        return dnHist
    }

    /** Blocks that skip inference (silence gate / speaker gate): send one silence block, delayed by the most recent real inference's latency */
    private fun emitSilence(block: RvcBlockOrder.Block, tAvail: Long, inEnd: Long = -1L, tStart: Long = tAvail,
                            gateQuiet: Boolean = false) {
        // Silence blocks must also be sent out at real inference latency: otherwise on silence->speech the output timeline jumps back by one inference latency (~360ms),
        // and the shell side breaks the stream first and then backlogs; a trimmed backlog is "swallowed mid-sentence" (alpha103 real-device log)
        synExec.execute {
            try {
                if (protectFirstSpeech && gateQuiet) awaitingSpeechAfterQuiet = true
                val cold = protectFirstSpeech && gateQuiet && lastLagMs == 0L
                val target = if (cold) firstSpeechBenchMs else lastLagMs
                val elapsedMs = (System.nanoTime() - tAvail) / 1_000_000
                val credit = if (adaptiveCpu && target > elapsedMs)
                    (io as? BufferedIo)?.silencePaceCredit(block.samples) ?: 0 else 0
                val plannedMs = minOf(target - elapsedMs, block.samples * 2000L / SR) - credit * 1000L / SR
                val outputSamples = if (cold && plannedMs > 0) (io as? BufferedIo)?.firstSpeechOutputSamples() else null
                val waitMs = rvcSilenceWaitMs(plannedMs, outputSamples, SR)
                if (running && waitMs > 0) Thread.sleep(waitMs)
                if (credit > 0 && L.enabled) L.m("RVC_SILENCE_PACE creditSamples=$credit waitMs=${waitMs.coerceAtLeast(0L)}")
                outGain = 1f
                emit(FloatArray(block.samples + XF))
                expireRuntimeTrial(block.samples * 1000 / SR)
                if (inEnd >= 0) blockTrace?.let { cb -> runCatching { cb(inEnd, block.samples, tAvail, tStart, System.nanoTime(), true) } }
                health.overBudget(false)
            } catch (_: InterruptedException) {
            } finally { blockOrder.finish() }
        }
    }

    private fun inferGap(id: Long, stage: String, blockMs: Int) {
        if (!running) return
        synchronized(this) { dropped++ }
        L.w("live 块#$id 丢弃：$stage 失败，补静音 ${blockMs}ms")
        noteTrouble("$stage 失败")
    }

    /** [vpEnd] = this block's end position in the speaker-gate buffer (SpeakerGate.mark) */
    private fun submit(block: RvcBlockOrder.Block, win48raw: FloatArray, id: Long, tAvail: Long, adv: Int, vpEnd: Long, inEnd: Long, inQueueMs: Long = 0L) {
        val blockMs = block.samples * 1000 / SR
        val sh = semis
        featExec.execute {
            try {
                val serialBlock = serial
                val t0 = System.nanoTime()
                val waitFeat = (t0 - tAvail) / 1_000_000
                val trace = L.enabled
                val cleanInput = denoiseIn
                // Gates judge on the original audio (denoising would also suppress quiet speech); inference uses the denoised window. Relearn the noise spectrum from scratch when toggled off and on again
                val win48 = if (cleanInput) runCatching { denoiseWindow(win48raw, adv) }.getOrElse { L.e("输入降噪失败", it); denoiseIn = false; win48raw }
                            else { if (!dnFresh) { dnFresh = true; tgIn.reset() }; win48raw }
                val inputDenoiseUs = if (trace && cleanInput) (System.nanoTime() - t0) / 1000 else 0L
                val threshold = gateDb
                val decision = speechGate.inspect(win48raw, block.samples, threshold)
                val db = speechGate.peakDb
                val zeroTail = decision == RvcSpeechGate.Decision.TAIL && hasZeroTail(win48raw, block.samples, XF)
                val quiet = decision == RvcSpeechGate.Decision.QUIET || zeroTail
                if (quiet) quietRun++ else quietRun = 0
                // mtknpu8 silence keep-warm: for an initial stretch of silence (within KEEP_WARM_MS) keep inferring normally but output silence, so big cores / NPU do not downclock,
                // and the first speaking block no longer cold-starts (MT6991 measured: first block after silence hubert 150 / rmvpe 85 / front half 130 ms, versus 45 / 20 / 25 normally; 9 of 14 stream breaks were this)
                val warm = quiet && keepWarm && quietRun * blockMs <= KEEP_WARM_MS && !spk.active
                if (quiet && !warm) {
                    gated++
                    if (L.enabled) L.m("live 块#$id 静音（${"%.0f".format(db)}dB < $threshold）跳过推理 gate=QUIET blockMs=$blockMs zeroTail=$zeroTail")
                    emitSilence(block, tAvail, inEnd, t0, gateQuiet = true)
                    return@execute
                }
                if (warm) { gated++; if (protectFirstSpeech) awaitingSpeechAfterQuiet = true }
                // Speaker gate: blocks passed by the silence gate run speaker embedding in parallel with HuBERT/RMVPE (about every 2 blocks), result taken before synthesis
                if (spk.active) spk.begin(vpEnd, decision != RvcSpeechGate.Decision.TAIL, threshold)
                val beforeResample = if (trace) System.nanoTime() else 0L
                val a16 = decimator.process(win48, adv)
                val tH = System.nanoTime()
                val pr = protect
                val keepRaw = index != null && indexRate > 0.01f && pr < 0.5f
                val hub = runHubert(a16, index, indexRate, keepRaw = keepRaw)
                val phone = hub.phone; val idxMs = hub.indexMs
                val tR = System.nanoTime()
                val f0All = runF0(a16, if (adv % 3 == 0) adv / 3 else 0)
                check(f0All.isNotEmpty() && f0All.all { it.isFinite() && it >= 0f }) { "基频输出无效" }
                val tE = System.nanoTime()
                lastFeatT = tE
                val f0 = FloatArray(T) { i -> f0All[minOf(i + 1, f0All.size - 1)] }
                // phone frame i corresponds to f0[i] (= f0All[i+1]); unvoiced frames mix the unretrieved raw features back in per protect (same convention as file conversion RvcPipeline)
                val nProt = hub.raw?.let { micmask.core.Protect.applyFlat(phone, it, emb, T, f0, pr) } ?: -1
                val (pitch, pitchf) = Rmvpe.f0ToPitch(f0, sh)
                lastFeatMs = (System.nanoTime() - t0) / 1_000_000
                val featMs = lastFeatMs
                val tQ = System.nanoTime()
                val voiced = if (trace) f0.count { it > 0f } else 0
                // 2.1.1-alpha.6: blocks judged as someone else are no longer silenced whole; synthesize normally then attenuate by SpeakerGate.ATTEN_DB (ramped); ATTEN_DB <= -60 reverts to the old behavior
                val vpLow = spk.active && !spk.pass(vpEnd)
                if (vpLow && SpeakerGate.ATTEN_DB <= -60f) {
                    if (spk.blocked % 10 == 1L) L.m("live 块#$id 声纹不符（放行阈值 ${"%.2f".format(spk.threshold)}），跳过合成、输出静音")
                    emitSilence(block, tAvail, inEnd, t0)
                    return@execute
                }
                if (vpLow && spk.blocked % 10 == 1L) L.m("live 块#$id 声纹不符（放行阈值 ${"%.2f".format(spk.threshold)} / 拦截 ${"%.2f".format(spk.blockThreshold)}），压低 ${SpeakerGate.ATTEN_DB.toInt()}dB")
                // Serial: wait for this block's synthesis to finish before featExec takes the next, so the stages never contend for big cores at once
                val done = if (serialBlock) java.util.concurrent.CountDownLatch(1) else null
                synExec.execute {
                    try {
                        val t1 = System.nanoTime()
                        val usedVoc = !useResidentOrt && voc?.owner === netG
                        val pl = phaseLock; if (pl) ph0Now = phAcc
                        val y = fitRvcOutput(runNetG(phone, pitch, pitchf), block.samples + XF)
                        val afterModel = if (trace) System.nanoTime() else 0L
                        if (pl) { var a = phAcc.toDouble(); val o = T - y.size / UPP; for (j in 0 until block.samples / UPP) { val r = pitchf[o + j] / 100.0 + 0.5; a += r - Math.floor(r) - 0.5 }; phAcc = (a - Math.floor(a)).toFloat() }
                        post(y, win48raw, pitchf)
                        val cleanOutput = denoiseOut
                        val beforeDenoise = if (trace && cleanOutput) System.nanoTime() else 0L
                        if (cleanOutput) runCatching { tgOut.process(y, output = y) }.onFailure { L.e("输出降噪失败", it); denoiseOut = false }
                        val outputDenoiseUs = if (trace && cleanOutput) (System.nanoTime() - beforeDenoise) / 1000 else 0L
                        applyGain(y, if (vpLow) attenGain else 1f)
                        if (warm) java.util.Arrays.fill(y, 0f)
                        val t2 = System.nanoTime()
                        lastSynMs = (t2 - t1) / 1_000_000
                        val emitted = emit(y)
                        val t3 = System.nanoTime()
                        blockTrace?.let { cb -> runCatching { cb(inEnd, block.samples, tAvail, t0, t3, warm) } }
                        val lag = (t3 - tAvail) / 1_000_000
                        if (trace) {
                            val tailLevels = if (decision == RvcSpeechGate.Decision.TAIL && emitted != null)
                                " " + tailPcmLevels(win48raw, emitted, XF) else ""
                            val vocTag = if (usedVoc && voc != null) "(前半${lastPreMs}+${voc?.kind}声码器${lastDecMs})" else ""
                            var pk = 0f; for (v in y) pk = maxOf(pk, kotlin.math.abs(v))
                            L.m("live 块#$id in=${"%.0f".format(db)}dB 等待=${waitFeat}ms 重采样=${(tH - t0) / 1_000_000} hubert=${(tR - tH) / 1_000_000}${if (idxMs > 0) "(检索 $idxMs)" else ""} rmvpe=${(tE - tR) / 1_000_000}$f0Tag 特征=${featMs}${if (nProt >= 0) " 保护=$nProt" else ""} " +
                                "排队=${(t1 - tQ) / 1_000_000} 合成=$lastSynMs$vocTag 推送=${(t3 - t2) / 1_000_000} 就绪到推送=${lag}ms 浊音帧=$voiced/$T 峰值=${"%.2f".format(pk)} 在途=${blockOrder.pending} blockMs=$blockMs gate=${if (warm) "WARM" else decision} " +
                                "inputDenoiseUs=$inputDenoiseUs decimateUs=${(tH - beforeResample) / 1000} synthModelUs=${(afterModel - t1) / 1000} synthTailUs=${(t2 - afterModel) / 1000} outputDenoiseUs=$outputDenoiseUs$tailLevels")
                        }
                        // Features and synthesis pipeline on separate threads; throughput only depends on whether the slower stage exceeds the block length; end-to-end is just latency, warn only beyond 2x block length. At most one line per 5 s
                        val slow = if (serialBlock) featMs + lastSynMs else maxOf(featMs, lastSynMs)
                        val nowW = System.currentTimeMillis()
                        if (!warm && (slow > blockMs || lag > blockMs * 2) && nowW - lastOverWarn > 5000) {
                            lastOverWarn = nowW
                            if (slow > blockMs) L.w("live 块#$id 吞吐超预算：${if (serialBlock) "特征+合成" else if (featMs >= lastSynMs) "特征" else "合成"} ${slow}ms > 块长 ${blockMs}ms，会积压/断音")
                            else L.w("live 块#$id 延迟偏高：就绪到推送 ${lag}ms（块长 ${blockMs}ms）")
                        }
                        lastLagMs = lag
                        if (protectFirstSpeech && emitted != null && decision == RvcSpeechGate.Decision.ACTIVE) awaitingSpeechAfterQuiet = false
                        if (!warm) record(featMs, lastSynMs, lag, blockMs, slow, lag + inQueueMs)
                        if (warm) { /* Keep-warm blocks are excluded from statistics / downgrade judgement */ } else if (replay != null) {
                            replaySamples += ReplaySample(lag, featMs, lastSynMs, waitFeat, (t1 - tQ) / 1_000_000,
                                (tH - t0) / 1_000_000, (tR - tH) / 1_000_000, (tE - tR) / 1_000_000,
                                (t3 - t2) / 1_000_000, if (usedVoc) lastPreMs else 0, if (usedVoc) lastDecMs else 0)
                        } else if (blockMs == BLOCK * 10 && t3 - startT >= 5_000_000_000L && health.overBudget(slow > blockMs)) {
                            considerRecovery("暖机后连续五块超预算", sustained = true)
                        }
                        // ADPF: critical path (serial = sum of both stages, parallel = slower stage), target defaults to block length x 60% (RvcAdpf; switch off = whole block)
                        hint.report(slow * 1_000_000L, RvcAdpf.targetNs(blockMs, adpfTight), affinity.stageTids, activeHintHelpers())
                        if (decision == RvcSpeechGate.Decision.TAIL || warm) expireRuntimeTrial(blockMs)
                        else observeRuntimeSchedule(id, t3, blockMs, serialBlock)
                    } catch (t: Throwable) {
                        L.e("live netg", t)
                        inferGap(id, "合成", blockMs)
                        profileFault("合成失败：${t.message}")
                        if (running) emit(FloatArray(block.samples + XF))
                    } finally { blockOrder.finish(); done?.countDown() }
                }
                done?.let { runCatching { it.await() } }
            } catch (t: Throwable) {
                L.e("live feat", t)
                inferGap(id, "特征", blockMs)
                profileFault("特征失败：${t.message}")
                emitSilence(block, tAvail)
            }
        }
    }

    @Volatile private var phAcc = 0f

    /**
     * Post-synthesis processing: formant shift (pitch-synchronous overlap-add by f0, PSOLA) -> loudness following. y aligns with the end of win48.
     * When formants use "envelope (experimental)", no PSOLA is done here; instead emit() applies a true envelope warp to the continuous output stream after crossfade:
     * y's head XF overlaps the previous block's tail, and a stateful streaming STFT can only attach to a non-overlapping continuous stream (still after conversion, after loudness following / output denoising)
     */
    private fun post(y: FloatArray, win48: FloatArray, pitchf: FloatArray) {
        val fm = formant; val rf = rmsFollow
        val n = y.size; val fr = n / UPP; val o = T - fr
        if (formantAlgo != FORMANT_ENV && kotlin.math.abs(fm) >= 0.05f && o >= 0) {
            val r = Math.pow(2.0, fm / 12.0)
            val src = y.copyOf(); val acc = FloatArray(n); val ws = FloatArray(n)
            var m = 0.0
            while (m < n) {
                val f = pitchf[o + minOf(fr - 1, (m / UPP).toInt())]
                if (f !in 50f..(SR / 2f)) { m += UPP / 2; continue }
                val p = SR / f; val c = m.toInt(); val h = (p / r).toInt().coerceAtLeast(2)
                for (k in -h..h) {
                    val t = c + k; if (t < 0 || t >= n) continue
                    val sp = c + k * r; val i0 = Math.floor(sp).toInt(); val fr2 = (sp - i0).toFloat()
                    val a = src.getOrElse(i0) { 0f }; val b = src.getOrElse(i0 + 1) { 0f }
                    val w = (0.5 + 0.5 * cos(PI * k / (h + 1))).toFloat()
                    acc[t] += (a + (b - a) * fr2) * w; ws[t] += w
                }
                m += p
            }
            for (i in 0 until n) {
                val f = pitchf[o + minOf(fr - 1, i / UPP)]
                if (f >= 50f && ws[i] > 0.3f) y[i] = acc[i] / ws[i]
            }
        }
        if (rf > 0.01f && win48.size >= n) {
            val off = win48.size - n
            fun env(x: FloatArray, base: Int, len: Int): FloatArray = FloatArray(fr + 1) { j ->
                val c = j * UPP; val a = maxOf(0, c - 2 * UPP); val b = minOf(len, c + 2 * UPP)
                var e = 0.0; for (i in a until b) { val v = x[base + i]; e += v * v }
                sqrt(e / maxOf(1, b - a)).toFloat()
            }
            val e1 = env(win48, off, n); val e2 = env(y, 0, n)
            for (i in 0 until n) {
                val j = i / UPP; val t = (i % UPP).toFloat() / UPP; val jn = minOf(fr, j + 1)
                val r1 = e1[j] + (e1[jn] - e1[j]) * t; val r2 = e2[j] + (e2[jn] - e2[j]) * t
                y[i] *= Math.pow((r1 / maxOf(r2, 1e-3f)).toDouble(), rf.toDouble()).toFloat().coerceAtMost(8f)
            }
        }
    }

    /** Input includes the overlap. Its emitted duration belongs to the captured block. */
    private fun emit(y: FloatArray): ShortArray? {
        if (!running) return null
        val samples = y.size - XF
        val out = ShortArray(samples)
        val tail = prevTail
        val env = formantAlgo == FORMANT_ENV
        if (env || fenv.active) {
            // Formant "envelope (experimental)": continuous stream after crossfade -> streaming true envelope warp (when switching back to PSOLA / 0 the shifter finds a quiet point itself and bypasses)
            if (fenvBuf.size < samples) fenvBuf = FloatArray(samples)
            val b = fenvBuf
            for (i in 0 until samples) {
                var v = y[i]
                if (i < XF) { val p = tail?.get(i) ?: 0f; v = p * (1f - fadeIn[i]) + v * fadeIn[i] }
                b[i] = v
            }
            fenv.setSemitones(if (env) formant else 0f)
            val t0 = System.nanoTime()
            fenv.process(b, 0, samples)
            val us = (System.nanoTime() - t0) / 1000
            fenvLatMs = if (fenv.active) Math.round(fenv.latencyMs) else 0
            if (fenv.active) {
                synchronized(stFenv) { stFenv.add(us) }
                if (!fenvLogged) { fenvLogged = true; L.i("live 共振峰算法=包络（实验）启用：${"%+.1f".format(formant)} 半音，n_fft ${fenv.nFft} / 帧移 ${fenv.hop} / lifter ${fenv.lifter} / 真包络 ${fenv.iters} 轮，算法延迟 ${fenvLatMs}ms，首块 ${us / 1000.0}ms") }
            } else fenvLogged = false
            for (i in 0 until samples) out[i] = (b[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        } else for (i in out.indices) {
            var v = y[i]
            if (i < XF) {
                val p = tail?.get(i) ?: 0f
                v = p * (1f - fadeIn[i]) + v * fadeIn[i]
            }
            out[i] = (v * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        prevTail = y.copyOfRange(samples, y.size)
        io?.push(out)
        return out
    }

    /** Per-block envelope-algorithm time (us), cleared at each 20-block summary */
    private val stFenv = ArrayList<Long>()
    private fun fenvSummary(): String = synchronized(stFenv) {
        if (stFenv.isEmpty()) "" else {
            val s = " | 共振峰 包络（实验）${"%+.1f".format(formant)} 半音 每块 p50=${"%.1f".format(RvcReplayClock.percentile(stFenv, .5) / 1000.0)} max=${"%.1f".format(stFenv.max() / 1000.0)}ms 延迟 +${fenvLatMs}ms（${stFenv.size} 块）"
            stFenv.clear(); s
        }
    }
    @Volatile private var hubertNpu = false
    private var hubMs = 0L
    /** Timing of the most recent feature-model inference (including benchmarks / warm-up) */
    @Volatile private var lastFeatT = 0L

    /**
     * Feature-model warm-up: run hubert + rmvpe on weak noise (no output), at most [maxRuns] times;
     * run a second time only when the first is clearly slower than the benchmark (>1.5x). Returns a timing note per run.
     */
    private fun warmFeat(maxRuns: Int): String {
        val z = java.util.Random(7).let { r -> FloatArray(16320) { (r.nextFloat() - 0.5f) * 0.01f } }
        val parts = ArrayList<String>()
        try {
            for (k in 0 until maxRuns) {
                val a = System.nanoTime(); runHubert(z); val b = System.nanoTime(); runF0(z); val c = System.nanoTime()
                val h = (b - a) / 1_000_000; val r = (c - b) / 1_000_000
                parts += "hubert=${h} ${if (f0?.kind == 1) "fcpe" else "rmvpe"}=${r}ms"
                lastFeatT = c
                if (benchFeatMs > 0 && h + r <= benchFeatMs * 3 / 2) break
            }
        } catch (t: Throwable) { L.e("live 特征预热失败", t); parts += "失败" }
        return parts.joinToString("，")
    }

    /** Snapdragon NPU running HuBERT: on success replace the CPU session and return the new feature timing */
    private fun tryNpuHubert(featMs: Long): Long {
        if (MtkVocoder.supported) return tryMtkHubert(featMs)
        val dir = runCatching { qnnDirProvider?.invoke() }.getOrNull() ?: return featMs
        val f = open(ModelStore.HUBERT) as? File ?: return featMs
        if (!QnnVocoder.init(dir)) return featMs
        val cpu = hubert ?: return featMs
        val t = System.nanoTime()
        // alpha.7 v6: try the static graph first (QnnHubStatic, same approach as pitch); only when unavailable take the v1 rewrite (already judged unsupported on most devices)
        val want = featOut()
        if (want !in cpu.outputNames) { L.w("live 骁龙 NPU HuBERT：当前 CPU HuBERT 没有 $want 输出，跳过"); return featMs }
        val samples = mtkHubSamples()
        var stDesc = ""
        val st = runCatching { QnnHubStatic.open(env, dir, f, emb, samples) { x -> ortHubertFlat(cpu, x, want).first } }
            .onFailure { L.e("骁龙 NPU HuBERT 静态图失败", it) }.getOrNull()
        val s = st?.also { stDesc = it.desc }?.session
            ?: QnnHubert.open(env, dir, f, 16320, cpu, want) ?: run { hubNpuNote = if (QnnHubert.knownBad(f) != null) "HuBERT NPU：本机不支持" else "HuBERT NPU：本机不可用"; return featMs }
        val z = samples.first()
        var ms = 0L
        // phone15: on a trial-run error (e.g. QNN 6033) this QNN session must be closed before throwing. Previously it threw directly, leaking the session and never releasing HTP resources,
        // so the immediately following NPU vocoder trial-run reported 6031 (11-28 21:42 performance test), and the performance test pinned the vocoder to the ORT whole graph
        try {
            QnnHubert.run(env, s, z, featOut())
            repeat(3) { val a = System.nanoTime(); QnnHubert.run(env, s, z, featOut()); ms += System.nanoTime() - a }
        } catch (e: Throwable) {
            runCatching { s.close() }
            if (st == null) QnnHubert.markBad(f, "试跑出错：${e.message ?: e.javaClass.simpleName}")
            hubNpuNote = "HuBERT NPU：本机不支持"; throw e
        }
        ms /= 3_000_000
        L.i("live ${if (st != null) "骁龙 NPU HuBERT（静态图）" else "NPU HuBERT"} 就绪：${ms}ms（CPU ${hubMs}ms），用时 ${(System.nanoTime() - t) / 1_000_000}ms${if (stDesc.isNotEmpty()) "；$stDesc" else ""}")
        // The user explicitly chose the NPU: use it when not clearly slower (same as Dimensity; in realtime conversion CPU HuBERT contends with synthesis for cores)
        if (hubMs > 0 && ms >= hubMs * 2) { L.w("live NPU HuBERT 比 CPU 慢一倍以上，不用"); s.close(); hubNpuNote = "HuBERT NPU：比 CPU 慢，未用"; return featMs }
        hubert = s; hubertNpu = true; runCatching { cpu.closeOwned() }
        hubNpuNote = "HuBERT 骁龙 NPU ${ms}ms"
        val nf = if (hubMs > 0) featMs - hubMs + ms else featMs
        benchFeatMs = nf; hubMs = ms
        return nf
    }

    /** Dimensity NPU HuBERT (alpha.7, in testing); the CPU hubert session is still kept (used directly on error, and for v1/v2 switching) */
    @Volatile private var mtkHub: MtkHubert.Hub? = null
    /** alpha.8: consecutive NPU HuBERT / pitch inference failure count (reset on success; only at [NPU_FAIL_MAX] fall back to CPU for the whole run) */
    private val hubNpuFails = java.util.concurrent.atomic.AtomicInteger()
    private val rmNpuFails = java.util.concurrent.atomic.AtomicInteger()
    /** Scene at an NPU failure: block length, recent feature/synthesis timings, big-core frequency (the foreground App sees the concurrent "background diagnosis" line; check whether another App grabbed the NPU / throttling) */
    private fun npuFailCtx(): String = runCatching {
        "块长 ${BLOCK * 10}ms 最近特征 ${lastFeatMs}ms 合成 ${lastSynMs}ms · 大核MHz ${CpuFreq.bigLine()}"
    }.getOrElse { "现场读取失败：${it.javaClass.simpleName}" }

    /** For verification: take 3 segments of 1.02 s from benchmark speech, downsampled to 16 kHz (same method as the v1 head verification); weak noise when unreadable */
    private fun mtkHubSamples(): List<FloatArray> {
        val s = runCatching { BenchmarkSpeech.read48k() }.getOrNull()
        val n48 = MtkHubert.N_IN * 3
        if (s == null || s.size < n48) return listOf(java.util.Random(7).let { r -> FloatArray(MtkHubert.N_IN) { (r.nextFloat() - 0.5f) * 0.1f } })
        return listOf(1, 2, 3).map { q ->
            val off = (s.size - n48) * q / 4
            FloatArray(MtkHubert.N_IN) { i -> val j = off + 3 * i; (s[j].toInt() + s[j + 1] + s[j + 2]) / (3f * 32768) }
        }
    }

    /** Dimensity NPU running HuBERT: on success replace the CPU session in runHubert and return the new feature timing */
    private fun tryMtkHubert(featMs: Long): Long {
        val dim = emb
        if (mtkHub?.dim == dim) return featMs
        runCatching { mtkHub?.close() }; mtkHub = null
        val f = open(ModelStore.HUBERT) as? File ?: return featMs
        val cpu = hubert ?: return featMs
        val want = if (dim == 256) "feat9" else "feat"
        if (want !in cpu.outputNames) { L.w("live 天玑 NPU HuBERT：当前 CPU HuBERT 没有 $want 输出，跳过"); return featMs }
        val t = System.nanoTime()
        val samples = mtkHubSamples()
        val h = MtkHubert.open(f, dim, samples) { x -> ortHubertFlat(cpu, x, want).first }
            ?: run { hubNpuNote = "HuBERT NPU：本机不可用"; return featMs }
        var ms = 0L
        try {
            val x = samples.first(); h.run(x)
            repeat(3) { val a = System.nanoTime(); h.run(x); ms += System.nanoTime() - a }
        } catch (e: Throwable) { runCatching { h.close() }; hubNpuNote = "HuBERT NPU：试跑出错"; throw e }
        ms /= 3_000_000
        L.i("live 天玑 NPU HuBERT 就绪：${ms}ms（CPU ${hubMs}ms），用时 ${(System.nanoTime() - t) / 1_000_000}ms；${h.desc}")
        // The user explicitly chose the NPU: use it when not clearly slower (in realtime conversion CPU HuBERT contends with synthesis for cores, measured 1.5-2.5x slower than standalone benchmarks)
        if (hubMs > 0 && ms >= hubMs * 2) { L.w("live 天玑 NPU HuBERT 比 CPU 慢一倍以上，不用"); h.close(); hubNpuNote = "HuBERT NPU：比 CPU 慢，未用"; return featMs }
        mtkHub = h; hubNpuFails.set(0); hubNpuNote = "HuBERT 天玑 NPU ${ms}ms"
        val nf = if (hubMs > 0) featMs - hubMs + ms else featMs
        benchFeatMs = nf; hubMs = ms
        return nf
    }

    /** Dimensity NPU RMVPE (alpha.7, in testing): convolution stage on the NPU, GRU tail is a separate small ORT session; the CPU RMVPE session f0 is still kept */
    @Volatile private var mtkRm: NpuRmvpe? = null
    @Volatile private var mtkRmWarnT = -1

    private fun noteRm(s: String) { hubNpuNote = listOf(hubNpuNote, s).filter { it.isNotEmpty() }.joinToString(" · ") }

    /** ORT running the full RMVPE: [mel] after padMel [frames] -> salience [t*360] */
    private fun ortRmvpeFlat(s: OrtSession, flat: FloatArray, total: Int): FloatArray {
        OnnxTensor.createTensor(env, RvcFeatureInput.fill(flat), longArrayOf(1, 128, total.toLong())).use { tin ->
            s.run(mapOf(s.inputNames.first() to tin)).use { res -> return (res.get(0) as OnnxTensor).floatBuffer.takeCopiedFloats() }
        }
    }

    /** Dimensity NPU running the RMVPE convolution stage: on success replace the CPU session in runRmvpe (when the frame count matches) and return the new feature timing */
    private fun tryMtkRmvpe(featMs: Long): Long {
        val cpu = f0?.takeIf { it.kind == 0 }?.s ?: return featMs
        val samples = mtkHubSamples()
        val mels = samples.map { Rmvpe.padMel(Mel.logMel(it)) }
        val frames = Mel.logMel(samples[0])[0].size
        val t = mels[0].second
        // Reuse the last NPU pitch (conversion restart / voice switch): still noted in the log summary
        if (mtkRm?.t == t) { noteRm("音高${if (MtkVocoder.supported) "天玑" else "骁龙"} NPU（沿用）"); return featMs }
        runCatching { mtkRm?.close() }; mtkRm = null
        val f = open(ModelStore.RMVPE) as? File ?: return featMs
        val t0 = System.nanoTime()
        val refF: (FloatArray) -> FloatArray = { flat -> ortRmvpeFlat(cpu, flat, t) }
        val mkTail: (File) -> OrtSession = { tf -> affinity.featurePool(effF) { OrtLoad.create(env, tf.absolutePath) { sessionOptions(effF, true) } } }
        val closeTail: (OrtSession) -> Unit = { s -> s.closeOwned() }
        val who = if (MtkVocoder.supported) "天玑" else "骁龙"
        val rm: NpuRmvpe = (if (MtkVocoder.supported) MtkRmvpe.open(f, t, env, mels.map { it.first }, frames, refF, mkTail, closeTail)
            else {
                val dir = runCatching { qnnDirProvider?.invoke() }.getOrNull()
                if (dir == null || !QnnVocoder.init(dir)) { noteRm("音高 NPU：还没有 NPU 组件"); return featMs }
                QnnRmvpe.open(env, dir, f, t, mels.map { it.first }, frames, refF, mkTail, closeTail)
            }) ?: run { noteRm("音高 NPU：本机不可用"); return featMs }
        mtkRm = rm; rmNpuFails.set(0)
        var ms = 0L
        try {
            val x = samples[0]; runF0(x)
            repeat(3) { val a = System.nanoTime(); runF0(x); ms += System.nanoTime() - a }
        } catch (e: Throwable) { mtkRm = null; runCatching { rm.close() }; noteRm("音高 NPU：试跑出错"); throw e }
        if (mtkRm !== rm) { noteRm("音高 NPU：试跑出错"); return featMs }
        ms /= 3_000_000
        L.i("live ${who} NPU 音高（RMVPE）就绪：${ms}ms（含 mel；CPU ${f0Ms}ms），用时 ${(System.nanoTime() - t0) / 1_000_000}ms；${rm.desc}")
        if (f0Ms > 0 && ms >= f0Ms * 2) { L.w("live ${who} NPU 音高比 CPU 慢一倍以上，不用"); mtkRm = null; rm.close(); noteRm("音高 NPU：比 CPU 慢，未用"); return featMs }
        noteRm("音高${who} NPU ${ms}ms")
        val nf = if (f0Ms > 0) featMs - f0Ms + ms else featMs
        benchFeatMs = nf; f0Ms = ms
        return nf
    }

    /** HuBERT result: [phone] is already aligned to the streaming window (possibly retrieval-mixed); [raw] gives same-layout unretrieved features only when keepRaw and retrieval were used (for unvoiced-segment protection) */
    private class HubertOut(val phone: FloatArray, val indexMs: Long, val raw: FloatArray?) { val first get() = phone }

    private fun runHubert(x: FloatArray, ix: micmask.core.FaissIvfIndex? = null, rate: Float = 0f,
                          s: OrtSession = hubert!!, dimension: Int = emb, keepRaw: Boolean = false): HubertOut {
        // alpha.7: Dimensity NPU HuBERT (present only when "HuBERT on NPU" is on and compile + verification both passed)
        // alpha.8: a single failure sends only that block to CPU and the next block tries the NPU again; only after NPU_FAIL_MAX consecutive failures is it closed and CPU used for this run
        // (12-13 Xiaomi MT6991: an occasional one-off invoke failure while QQ throttled; falling back to CPU for the whole run then could not keep up, 1748 ms / 35 dropped blocks)
        val mh = mtkHub
        val npuFlat = if (mh != null && s === hubert && mh.dim == dimension && x.size == mh.n) runCatching { mh.run(x) }
            .onSuccess { hubNpuFails.set(0) }
            .onFailure { e ->
                val n = hubNpuFails.incrementAndGet()
                if (n >= NPU_FAIL_MAX) {
                    L.e("live 天玑 NPU HuBERT 连续 $n 次推理出错，改用 CPU（本次运行）", e)
                    if (mtkHub === mh) mtkHub = null
                    runCatching { mh.close() }; hubNpuNote = "HuBERT NPU：连续出错，已改用 CPU"
                } else if (n == 1) L.e("live 天玑 NPU HuBERT 推理出错（第 $n 次），这块用 CPU，下块重试 NPU；${npuFailCtx()}", e)
                else L.w("live 天玑 NPU HuBERT 推理出错（连续第 $n 次，${e.javaClass.simpleName}: ${e.message}），这块用 CPU")
            }.getOrNull() else null
        val flat: FloatArray; val d: Int
        if (npuFlat != null) { flat = npuFlat; d = dimension }
        else {
            val want = (if (dimension == 256) "feat9" else "feat").takeIf { it in s.outputNames } ?: s.outputNames.first()
            val r = ortHubertFlat(s, x, want); flat = r.first; d = r.second
        }
        val t = flat.size / d
        require(flat.size.toLong() == t.toLong() * d) { "HuBERT 输出形状异常" }
        var indexMs = 0L
        val mixed = if (ix != null && rate > 0.01f) {
            val rows = Array(t) { i -> flat.copyOfRange(i * d, (i + 1) * d) }
            val started = System.nanoTime()
            ix.mix(rows, rate).also { indexMs = (System.nanoTime() - started) / 1_000_000 }
        } else null
        val raw = if (keepRaw && mixed != null) packHubertPhone(flat, d, T, dimension) else null
        return HubertOut(packHubertPhone(flat, d, T, dimension, mixed), indexMs, raw)
    }

    /** ORT running HuBERT, returns flattened [T*D] output and D */
    private fun ortHubertFlat(s: OrtSession, x: FloatArray, want: String): Pair<FloatArray, Int> {
        val name = s.inputNames.first()
        OnnxTensor.createTensor(env, RvcFeatureInput.fill(x), longArrayOf(1, x.size.toLong())).use { tin ->
            s.run(mapOf(name to tin), setOf(want)).use { res ->
                val o = res.get(0) as OnnxTensor
                val sh = (o.info as TensorInfo).shape
                val t = sh[1].toInt(); val d = sh[2].toInt()
                val flat = o.floatBuffer.takeCopiedFloats()
                require(flat.size.toLong() == t.toLong() * d) { "HuBERT 输出形状异常" }
                return flat to d
            }
        }
    }

    /** Pitch: route through RMVPE or FCPE by the current pitch session; output is f0 at 100 frames/second either way (Hz, 0 = unvoiced), 103 frames for a 1.02 s window */
    private fun runF0(x16: FloatArray, advance: Int = 0): FloatArray {
        val p = f0!!
        return if (p.kind == 1) runFcpe(p.s, x16) else runRmvpe(p.s, x16, advance)
    }

    /** Load the pitch session: fall back to RMVPE with a warning when FCPE was wanted but its file is missing or loading failed */
    private fun openF0(want: Int, mk: (String, String) -> OrtSession): F0 {
        if (want == 1) {
            val r = runCatching {
                if (open(ModelStore.FCPE) == null) throw IllegalStateException("没有 ${ModelStore.FCPE}（未下载，或下载后还没重新开始变声）")
                mk("FCPE", ModelStore.FCPE)
            }
            r.getOrNull()?.let { return F0(it, 1) }
            L.w("live FCPE 不可用（${r.exceptionOrNull()?.message ?: r.exceptionOrNull()?.javaClass?.simpleName}），用 RMVPE")
        }
        return F0(mk("RMVPE", ModelStore.RMVPE), 0)
    }

    /** Switch the pitch algorithm mid-conversion: build the new session on a background thread, then swap out the old one on the feature thread and benchmark it (no stream stop, no HuBERT / synthesizer reload) */
    private fun swapF0Async() {
        val want = f0Want
        Thread({
            val t0 = System.nanoTime()
            var made: F0? = null
            try {
                val th = effF
                // PR #3 merge: pitch sessions are also created with the feature pool's CPU affinity (consistent with the feature models in load()), closed with closeOwned to release session options
                val nf = openF0(want) { _, n ->
                    val f = open(n) ?: throw IllegalStateException("缺模型 $n")
                    affinity.featurePool(th) {
                        when (f) { is File -> OrtLoad.create(env, f) { sessionOptions(th, true) }; else -> OrtLoad.create(env, f.toString()) { sessionOptions(th, true) } }
                    }
                }
                made = nf
                if (want != f0Want) { runCatching { nf.s.closeOwned() }; return@Thread }   // Switched back again
                featExec.execute {
                    if (hubert == null || want != f0Want) { runCatching { nf.s.closeOwned() }; return@execute }
                    val old = f0
                    f0 = nf; f0Tried = want
                    runCatching { old?.s?.closeOwned() }
                    runCatching {
                        val z = java.util.Random(7).let { r -> FloatArray(16320) { (r.nextFloat() - 0.5f) * 0.01f } }
                        runF0(z); var t = 0L
                        repeat(3) { val a = System.nanoTime(); runF0(z); t += System.nanoTime() - a }
                        val ms = t / 3_000_000
                        if (benchFeatMs > 0) benchFeatMs = (benchFeatMs - f0Ms + ms).coerceAtLeast(1)
                        f0Ms = ms
                        L.i("live 音高算法热切换 → ${nf.name}：用时 ${(System.nanoTime() - t0) / 1_000_000}ms，音高 ${ms}ms，特征合计≈${benchFeatMs}ms")
                    }.onFailure { L.e("live 音高算法热切换后测速失败", it) }
                }
            } catch (t: Throwable) {
                made?.let { m -> if (f0 !== m) runCatching { m.s.closeOwned() } }
                L.e("live 音高算法热切换失败（保留 ${f0?.name}）", t)
            }
        }, "live-f0swap").apply { isDaemon = true; start() }
    }

    /** FCPE: Slaney log-mel [1,T,128] -> salience [1,T,360] -> local_argmax (threshold 0.006) */
    private fun runFcpe(s: OrtSession, x16: FloatArray): FloatArray {
        val mel = FcpeMel.logMel(x16)
        val t = FcpeMel.frames(x16.size)
        OnnxTensor.createTensor(env, RvcFeatureInput.fill(mel), longArrayOf(1, t.toLong(), FcpeMel.N_MELS.toLong())).use { tin ->
            s.run(mapOf(s.inputInfo.keys.first() to tin)).use { res ->
                val o = res.get(0) as OnnxTensor
                val sh = (o.info as TensorInfo).shape
                val tt = sh[1].toInt(); val d = sh[2].toInt()
                val all = FloatArray(tt * d); o.floatBuffer.get(all)
                return Fcpe.decode(all, tt)
            }
        }
    }

    private fun runRmvpe(s: OrtSession, x16: FloatArray, advance: Int = 0): FloatArray {
        val mel = if (advance > 0) streamMel.logMel(x16, advance) else Mel.logMel(x16)
        val nMels = mel.size
        val frames = mel[0].size
        val (flat, total) = Rmvpe.padMel(mel)
        // alpha.7: Dimensity NPU pitch (when the frame count matches the graph); on error close it and use the CPU session for this and later blocks
        val rm = mtkRm
        if (rm != null) {
            if (rm.t == total) {
                // alpha.8: same as HuBERT, close only after NPU_FAIL_MAX consecutive failures
                val r = runCatching { rm.run(flat) }.onSuccess { rmNpuFails.set(0) }.onFailure { e ->
                    val n = rmNpuFails.incrementAndGet()
                    if (n >= NPU_FAIL_MAX) {
                        L.e("live NPU 音高连续 $n 次推理出错，改用 CPU（本次运行）", e)
                        if (mtkRm === rm) mtkRm = null
                        runCatching { rm.close() }; noteRm("音高 NPU：连续出错，已改用 CPU")
                    } else if (n == 1) L.e("live NPU 音高推理出错（第 $n 次），这块用 CPU，下块重试 NPU；${npuFailCtx()}", e)
                    else L.w("live NPU 音高推理出错（连续第 $n 次，${e.javaClass.simpleName}: ${e.message}），这块用 CPU")
                }.getOrNull()
                if (r != null) return Rmvpe.decode(r, frames, 360)
            } else if (mtkRmWarnT != total) { mtkRmWarnT = total; L.w("live 天玑 NPU 音高：本次 ${total} 帧与图（${rm.t} 帧）不同，这段用 CPU") }
        }
        val name = s.inputNames.first()
        OnnxTensor.createTensor(env, RvcFeatureInput.fill(flat), longArrayOf(1, nMels.toLong(), total.toLong())).use { tin ->
            s.run(mapOf(name to tin)).use { res ->
                val o = res.get(0) as OnnxTensor
                val d = (o.info as TensorInfo).shape[2].toInt()
                val all = o.floatBuffer.takeCopiedFloats()
                require(all.size.toLong() >= total.toLong() * d) { "RMVPE 输出长度不足" }
                return Rmvpe.decode(all, frames, d)
            }
        }
    }

    private fun runNetG(phone: FloatArray, pitch: LongArray, pitchf: FloatArray): FloatArray {
        val s = netG!!
        compatOf(s)?.let { return runCompat(s, it, phone, pitch, pitchf).also { y -> check(RvcReplayClock.validWave(y)) { "兼容合成输出无效" } } }
        parkedVoc?.let { pv ->
            if (voc != null || pv.owner !== s) {
                // Voice was switched while stall-parked / another vocoder already exists: the parked one is no longer used
                parkedVoc = null; runCatching { pv.close() }
            } else if (System.nanoTime() >= parkUntilNs) {
                parkedVoc = null; voc = pv; bindHintPools()
                L.i("live 声码器：卡顿退避结束，换回 ${pv.kind} 再试（下次再卡退避 ${parkBackoffMs / 1000}s）")
            }
        }
        val v = voc
        if (v != null && v.owner === s) {
            if (useResidentOrt) {
                try { return runOrt(s, phone, pitch, pitchf) } catch (e: Exception) {
                    useResidentOrt = false; backendTrial = null
                    bindHintPools()
                    L.w("RVC_BACKEND_TRIAL action=RESTORE active=NEON reason=ort-error ${e.message}")
                }
            }
            val layoutTrial = v.decoderPool?.takeIf { it.separateTrial }
            try {
                val wave = runSplit(v, phone, pitch, pitchf)
                if (v.kind == "NPU" && lastDecMs >= VOC_STALL_MS) noteVocStall(v)
                if (layoutTrial != null && !layoutTrial.separateTrial) {
                    backendTrial = null
                    L.w("RVC_BACKEND_TRIAL action=RESTORE active=NEON fused=${layoutTrial.fusedLayout} reason=layout-error")
                }
                return wave
            } catch (t: Throwable) {
                // Native path errored: fall back to the ORT whole graph for this run, audio output unaffected
                L.e("live 声码器 ${v.kind} 运行出错，退回 ORT 整图", t)
                if (voc === v) {
                    voc = null
                    bindHintPools()
                    runCatching { v.close() }
                }
                profileFault("${v.kind} 运行失败，回退 ORT")
            }
        }
        return runOrt(s, phone, pitch, pitchf)
    }

    /** alpha.8 (ph-1645 Xiaomi MT6991: the Dimensity NPU vocoder normally takes 47 ms, with occasional single blocks at 2.4-2.8 s, backlog overrunning and dropping speech segments). Not an error; npuretry cannot cover it */
    private fun noteVocStall(v: VocPath) { synchronized(vocStalls) {
        val now = System.nanoTime()
        while (vocStalls.isNotEmpty() && now - vocStalls.first() > VOC_STALL_WINDOW_MS * 1_000_000) vocStalls.removeFirst()
        vocStalls.addLast(now)
        L.w("live NPU 声码器卡顿：这块 ${lastDecMs}ms（${VOC_STALL_WINDOW_MS / 1000}s 内第 ${vocStalls.size} 次）；${npuFailCtx()}")
        if (vocStalls.size < VOC_STALL_MAX || voc !== v) return
        vocStalls.clear()
        voc = null; parkedVoc = v
        parkUntilNs = now + parkBackoffMs * 1_000_000
        L.w("live NPU 声码器 ${VOC_STALL_WINDOW_MS / 1000}s 内卡顿 $VOC_STALL_MAX 次：暂停 ${parkBackoffMs / 1000}s，改 ORT 整图，到时在下一块换回")
        parkBackoffMs = minOf(parkBackoffMs * 2, VOC_PARK_MAX_MS)
        bindHintPools()
    } }

    private fun runOrt(s: OrtSession, phone: FloatArray, pitch: LongArray, pitchf: FloatArray): FloatArray {
        withStreamResult(s, phone, pitch, pitchf) { res ->
            val y = (res.get(0) as OnnxTensor).floatBuffer.takeCopiedFloats()
            check(RvcReplayClock.validWave(y)) { "ORT 合成输出长度或数值异常" }
            return y
        }
    }

    private data class PreOut(val z: FloatArray, val zl: Int, val har: FloatArray, val cond: FloatArray?)

    private fun preRun(v: VocPath, phone: FloatArray, pitch: LongArray, pitchf: FloatArray): PreOut {
        withStreamResult(v.pre, phone, pitch, pitchf) { res ->
            fun get(n: String): OnnxTensor = res.get(n).orElseThrow { IllegalStateException("前半图缺输出 $n") } as OnnxTensor
            val zt = get(v.split.z); val zl = (zt.info as TensorInfo).shape[2].toInt()
            return PreOut(zt.floatBuffer.takeCopiedFloats(), zl, get(v.split.har).floatBuffer.takeCopiedFloats(),
                v.split.cond?.let { get(it).floatBuffer.takeCopiedFloats() })
        }
    }

    private inline fun <R> withStreamResult(s: OrtSession, phone: FloatArray, pitch: LongArray,
            pitchf: FloatArray, read: (OrtSession.Result) -> R): R {
        val buf = RvcSynthInputs.fill(phone, pitch, pitchf)
        val frames = longArrayOf(1, T.toLong())
        OnnxTensor.createTensor(env, buf.phone, longArrayOf(1, T.toLong(), (phone.size / T).toLong())).use { a ->
            OnnxTensor.createTensor(env, buf.pitch, frames).use { b ->
                OnnxTensor.createTensor(env, buf.pitchf, frames).use { c ->
                    return s.run(withPh0(env, s, mapOf("phone" to a, "pitch" to b, "pitchf" to c), ph0Now)).use(read)
                }
            }
        }
    }

    /** ORT front half (z / har / cond) -> NEON / NPU vocoder -> 48k waveform */
    /** [rec]=false: for benchmarks (runs in parallel with inference during hot switches), does not change lastPreMs/lastDecMs and is not counted in statistics; timings go into [ms] (front half, vocoder) */
    private fun runSplit(v: VocPath, phone: FloatArray, pitch: LongArray, pitchf: FloatArray, rec: Boolean = true, ms: LongArray? = null): FloatArray {
        val t0 = System.nanoTime()
        val p = preRun(v, phone, pitch, pitchf)
        val t1 = System.nanoTime()
        val y = v.dec(p.z, p.zl, p.har, p.cond)
        val expected = if (rec && v.owner === netG && !shifting) LEN * UPP else null
        check(RvcReplayClock.validWave(y, expected)) { "${v.kind} 合成输出长度或数值异常" }
        val t2 = System.nanoTime()
        ms?.let { it[0] += (t1 - t0) / 1_000_000; it[1] += (t2 - t1) / 1_000_000 }
        if (!rec) return y
        lastPreMs = (t1 - t0) / 1_000_000; lastDecMs = (t2 - t1) / 1_000_000
        if (running) synchronized(this) { stPre.add(lastPreMs); stDec.add(lastDecMs) }
        return y
    }

    /** Split (the model is processed on first use) + front-half session; null when unsupported */
    private fun splitFor(f: Any?, owner: OrtSession): Pair<NeonVocoder.Split, OrtSession>? {
        if (f !is File) return null
        if (compatOf(owner) != null) return null
        if (!NeonVocoder.available()) { L.w("live 声码器：原生库不可用（${NeonVocoder.loadError}）"); return null }
        val sp = NeonVocoder.prepare(env, f, effS) ?: return null
        val pre = affinity.synthPool(effS) { OrtLoad.create(env, sp.pre) {
            sessionOptions(effS).apply {
                // The vocoder runs right after the front half finishes; the ORT thread should not spin and contend for cores
                addConfigEntry("session.intra_op.allow_spinning", "0")
            }
        } }
        return sp to pre
    }

    /** SNR of this thread's most recent [buildNpu] rejection for insufficient verification SNR (for the grey-zone fallback, rt-overload) */
    private val npuGrey = ThreadLocal<Double?>()

    /** Grey-zone note in the summary. The UI recognizes "NPU verification" and shows one explanatory line (V2App) */
    private fun greyNote(snr: Double, kind: String) =
        "（NPU 校验 ${"%.1f".format(snr)} dB 未过" + (if (kind == "NEON") "，已改用 NEON fp16）" else "，音质可能下降）")

    /** NEON fp16 vocoder path */
    private fun buildVoc(f: Any?, owner: OrtSession): VocPath? {
        if (f !is File) return null
        if (!NeonVocoder.fp16Supported()) { L.w("live 声码器：CPU 不支持 ARMv8.2 fp16（asimdhp），不用 NEON"); return null }
        val t = System.nanoTime()
        val (sp, pre) = splitFor(f, owner) ?: return null
        val dec = try { affinity.synthPool(effS) { NeonVocoder.open(sp.blob, effS, true, fusedNeon) } } catch (e: Throwable) { pre.closeOwned(); throw e }
        L.i("live NEON 声码器就绪 ${f.name}：${dec.desc}，请求合并计算=$fusedNeon，用时 ${(System.nanoTime() - t) / 1_000_000}ms")
        return VocPath(owner, pre, sp, dec.desc, "NEON", { z, zl, h, c -> dec.run(z, zl, h, c) }, { dec.close() }, dec)
    }

    /** Snapdragon NPU vocoder path: the QNN libraries exist only inside the injection process (qnnDir) */
    private fun buildNpu(f: Any?, owner: OrtSession, ph: FloatArray, pi: LongArray, pf: FloatArray): VocPath? {
        npuGrey.set(null)
        if (MtkVocoder.supported) return buildMtk(f, owner, ph, pi, pf)
        val dir = runCatching { qnnDirProvider?.invoke() }.onFailure { L.e("live NPU：取 QNN 组件失败", it) }.getOrNull() ?: run { if (vocoder == 3) L.w("live NPU 声码器：没有 QNN 组件（在 AI 页「高级」里下载）或本机不支持"); return null }
        if (f !is File) return null
        if (!QnnVocoder.init(dir)) return null
        val t = System.nanoTime()
        val (sp, pre) = splitFor(f, owner) ?: return null
        try {
            // Run the front half once: get z's frame count (the NPU graph needs fixed shapes); first verification uses 3 fixed-seed inputs (the same voice always judges consistently)
            val probe = VocPath(owner, pre, sp, "", "probe", { _, _, _, _ -> FloatArray(0) }, {})
            val zl = preRun(probe, ph, pi, pf).zl
            val samples = checkInputs(ph.size).map { (cp, cpi, cpf) ->
                val o = preRun(probe, cp, cpi, cpf)
                check(o.zl == zl) { "前半图 z 帧数不一致 ${o.zl} != $zl" }
                Triple(o.z, o.har, o.cond)
            }
            var ref: NeonVocoder.Dec? = null
            val dec = try {
                QnnVocoder.open(env, dir, sp, zl, samples) { a, b, c, d ->
                    (ref ?: NeonVocoder.open(sp.blob, effS, false).also { ref = it }).run(a, b, c, d)
                }
            } finally { runCatching { ref?.close() } }
            // alpha.31: when "NPU overload falls back to NEON" is off, no grey-zone SNR is recorded -> downstream follows alpha.27 logic (no grey-zone judgement)
            if (dec == null) { npuGrey.set(if (npuGreyNeon) QnnVocoder.lastRejectSnr() else null); pre.closeOwned(); return null }
            L.i("live NPU 声码器就绪 ${f.name}：${dec.desc}，用时 ${(System.nanoTime() - t) / 1_000_000}ms")
            return VocPath(owner, pre, sp, dec.desc, "NPU", { a, b, c, d -> dec.run(a, b, c, d) }, { dec.close() })
        } catch (e: Throwable) { pre.closeOwned(); throw e }
    }

    @Volatile private var mtkAutoNoted = false

    /** Dimensity NPU vocoder path (LiteRT, 2.1.4-alpha.7, in testing): used only when the vocoder is set to NPU; auto mode does not try it */
    private fun buildMtk(f: Any?, owner: OrtSession, ph: FloatArray, pi: LongArray, pf: FloatArray): VocPath? {
        if (vocoder != 3) {
            if (!mtkAutoNoted) { mtkAutoNoted = true; L.i("live 天玑 NPU 声码器：测试阶段只在「声码器」设为 NPU 时使用，自动模式不试") }
            return null
        }
        if (f !is File) return null
        val t = System.nanoTime()
        val (sp, pre) = splitFor(f, owner) ?: return null
        try {
            val probe = VocPath(owner, pre, sp, "", "probe", { _, _, _, _ -> FloatArray(0) }, {})
            val zl = preRun(probe, ph, pi, pf).zl
            val samples = checkInputs(ph.size).map { (cp, cpi, cpf) ->
                val o = preRun(probe, cp, cpi, cpf)
                check(o.zl == zl) { "前半图 z 帧数不一致 ${o.zl} != $zl" }
                Triple(o.z, o.har, o.cond)
            }
            var ref: NeonVocoder.Dec? = null
            val dec = try {
                MtkVocoder.open(sp, zl, samples) { a, b, c, d ->
                    (ref ?: NeonVocoder.open(sp.blob, effS, false).also { ref = it }).run(a, b, c, d)
                }
            } finally { runCatching { ref?.close() } }
            if (dec == null) { npuGrey.set(if (npuGreyNeon) MtkVocoder.lastRejectSnr() else null); pre.closeOwned(); return null }
            L.i("live 天玑 NPU 声码器就绪 ${f.name}：${dec.desc}，用时 ${(System.nanoTime() - t) / 1_000_000}ms")
            return VocPath(owner, pre, sp, dec.desc, "NPU", { a, b, c, d -> dec.run(a, b, c, d) }, { dec.close() })
        } catch (e: Throwable) { pre.closeOwned(); throw e }
    }

    /** NPU vocoder verification inputs: fixed seed (voice-independent), 3 different pitches (about 110 / 220 / 330 Hz), reproducible */
    private fun checkInputs(n: Int): List<Triple<FloatArray, LongArray, FloatArray>> =
        listOf(110f, 220f, 330f).mapIndexed { k, hz ->
            val r = java.util.Random(0x4D4D4E50L + k)
            val coarse = (1127.0 * kotlin.math.ln(1 + hz / 700.0)).let { m ->
                val lo = 1127.0 * kotlin.math.ln(1 + 50 / 700.0); val hi = 1127.0 * kotlin.math.ln(1 + 1100 / 700.0)
                ((m - lo) * 254 / (hi - lo) + 1).toLong().coerceIn(1, 255)
            }
            Triple(FloatArray(n) { r.nextFloat() - 0.5f }, LongArray(T) { coarse }, FloatArray(T) { hz })
        }

    private fun runCompat(s: OrtSession, c: Compat, phone: FloatArray, pitch: LongArray, pitchf: FloatArray): FloatArray {
        val d = (phone.size / T).toLong(); val n = T.toLong()
        val buf = RvcSynthInputs.fill(phone, pitch, pitchf)
        val ins = LinkedHashMap<String, OnnxTensor>()
        try {
            ins["feats"] = OnnxTensor.createTensor(env, buf.phone, longArrayOf(1, n, d))
            ins["p_len"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(n)), longArrayOf(1))
            ins["pitch"] = OnnxTensor.createTensor(env, buf.pitch, longArrayOf(1, n))
            ins["pitchf"] = OnnxTensor.createTensor(env, buf.pitchf, longArrayOf(1, n))
            if ("sid" in s.inputNames) ins["sid"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0)), longArrayOf(1))
            s.run(ins).use { res ->
                val y = (res.get(0) as OnnxTensor).floatBuffer.takeCopiedFloats()
                val lc = compatFrames
                val seg = y.copyOfRange(maxOf(0, y.size - (lc + 4) * c.hop), y.size)   // Take 4 extra frames for the filter
                val r = c.to48k(seg)
                val want = lc * UPP
                return if (r.size >= want) r.copyOfRange(r.size - want, r.size) else FloatArray(want - r.size) + r
            }
        } finally { ins.values.forEach { runCatching { it.close() } } }
    }

    @Suppress("unused") private fun rms(x: FloatArray) = sqrt(x.sumOf { (it * it).toDouble() } / x.size)
}

/** Quiet PCM is ready. Leave one mixer tick before the remaining audio runs out. */
internal fun rvcSilenceWaitMs(plannedMs: Long, outputSamples: Int?, sampleRate: Int): Long {
    if (plannedMs <= 0 || outputSamples == null) return plannedMs
    return minOf(plannedMs, (outputSamples * 1000L / sampleRate - 10L).coerceAtLeast(0))
}
