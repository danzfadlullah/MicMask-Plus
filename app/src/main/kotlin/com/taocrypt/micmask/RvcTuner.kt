package com.taocrypt.micmask

import ai.onnxruntime.OrtEnvironment
import android.os.Build
import micmask.core.CpuPolicy
import micmask.core.CpuTopology
import java.io.File
import java.util.Locale
import java.util.concurrent.CancellationException

object RvcTuner {
    data class Result(val winner: RvcProfile?, val report: String)

    /**
     * Benchmark/inference code scheme version: increment only when code changes that invalidate old benchmark results (scheduling, vocoder, block processing, benchmark method).
     * Keys previously carried versionName / versionCode, forcing a full re-benchmark on every app upgrade (sidefx fix, after 2.1.1-alpha.28).
     */
    const val CAL_LOGIC = "cal-logic-1"
    /**
     * After "pin to big cores by default" was restored (non-MediaTek models without a benchmark configuration normally pin to big cores): those models' old benchmark configurations were never compared against this default baseline,
     * and benchmark candidates also gained the baseline ([RvcDefaultPin.calBaseline]), so increment the scheme and invalidate old configurations for re-benchmarking. MediaTek and non-pinning cases keep the scheme unchanged and their original configurations still apply.
     */
    const val CAL_LOGIC_PINNED = "cal-logic-2"

    /** [defaultPinned] = whether this machine normally pins to big cores with no benchmark configuration (the result of [RvcDefaultPin.plan]) */
    fun calLogic(defaultPinned: Boolean) = if (defaultPinned) CAL_LOGIC_PINNED else CAL_LOGIC

    /** [rename] non-empty: compute the key by pre-rename model/file names (used to migrate old benchmark configurations after synthesizer standard-name renames, see [SynthNames.legacyName]) */
    fun cacheKey(models: Map<String, File>, topology: CpuTopology, settings: String, logic: String = CAL_LOGIC, rename: ((String) -> String)? = null): String {
        val parts = mutableListOf(Build.FINGERPRINT, Build.HARDWARE, Build.MODEL, Build.SUPPORTED_ABIS.joinToString(),
            BuildConfig.APPLICATION_ID, logic,
            OrtEnvironment.getEnvironment().version, "fp16=${NeonVocoder.fp16Supported()}",
            topology.key,
            Runtime.getRuntime().availableProcessors().toString())
        if (Build.VERSION.SDK_INT >= 31) parts += listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL)
        return RvcProfileCache.key(parts, models, settings, rename)
    }

    fun readCache(dir: File, key: String) = RvcProfileCache.read(dir, key)
    fun writeCache(dir: File, key: String, profile: RvcProfile) = RvcProfileCache.write(dir, key, profile)
    fun forget(dir: File, key: String) = RvcProfileCache.forget(dir, key)

    @JvmOverloads fun benchmark(
        models: Map<String, File>, topology: CpuTopology, allowPin: Boolean, newEngine: () -> LiveRvc,
        cancelled: () -> Boolean, log: (String) -> Unit, progress: RvcTrialProgress? = null,
        defaultPin: RvcDefaultPin.Threads? = null,
        onStage: ((phase: String, done: Int, total: Int) -> Unit)? = null,
    ): Result {
        fun <T> measure(profile: RvcProfile, run: (LiveRvc) -> T): T {
            val engine = newEngine()
            return try {
                engine.configureTrial(profile)
                engine.load({ })
                if (cancelled()) throw CancellationException("Benchmark terminated by a new operation")
                run(engine)
            } finally {
                try {
                    engine.release()
                } catch (e: Exception) {
                    if (e is InterruptedException) Thread.currentThread().interrupt()
                    val reason = "Benchmark engine release verification failed: ${e.message}"
                    log("RVC-CAL abort ${profile.label()} $reason")
                    throw CancellationException(reason).also { it.initCause(e) }
                }
            }
        }

        val cores = topology.allowed.size.takeIf { it > 0 } ?: Runtime.getRuntime().availableProcessors()
        val fast = if (allowPin && topology.supports(CpuPolicy.FAST)) topology.fast.size else 0
        val staged = if (allowPin && topology.supports(CpuPolicy.STAGED))
            topology.pools(CpuPolicy.STAGED).let { it.first.size to it.second.size } else null
        val names = ModelStore.LIVE_NETG_ALL.filter { models[it]?.isFile == true }
        fun stats(p: RvcProfile, r: RvcReplay) =
            "outputBlocks=${r.outputBlocks}/${r.blocks} elapsedMs=${r.elapsedMs} outputSpanMs=${r.outputSpanMs} throughput=${"%.3f".format(Locale.ROOT, r.throughput(p.blockMs))}x " +
                "lagP50Ms=${r.lagP50Ms} lagP95Ms=${r.lagP95Ms} queueP95Ms=${r.queueP95Ms} drops=${r.drops} underruns=${r.underruns} " +
                "pendingAtMixerP95Ms=${r.pendingAtMixerP95Ms ?: "unmeasured"}"
        val (quickCount, replay) = RvcTuning.run(RvcTuning.anchors(names, NeonVocoder.fp16Supported(), cores),
            cores, fast, staged,
            quickTrial = { p -> measure(p) { it.quickTrial() }.also { r ->
                log("RVC-CAL quick ${p.label()} featMs=${r.featMs} synMs=${r.synMs} load=${"%.3f".format(Locale.ROOT, r.load(p))}")
            } },
            replayTrial = { p -> measure(p) { it.replayTrial(cancelled) }.also { r ->
                log("RVC-CAL replay ${p.label()} ${stats(p, r)} ${r.detail}")
            } }, cancelled = cancelled, log = log, progress = progress, capacityBudget = topology.capacityBudget,
            defaultPin = defaultPin.takeIf { fast > 0 }, onStage = onStage)
        val winner = RvcTuning.winner(replay)
        if (winner == null) {
            log("RVC-CAL winner none quick=$quickCount replay=${replay.size}")
            return Result(null, "No configuration this round passed both continuous-audio and backlog measurements; keeping the previous configuration. ${quickCount} valid quick-screen groups, ${replay.size} voice playback groups completed.")
        }
        val r = replay.getValue(winner)
        val target = if (r.meetsMixerTarget()) "target met" else "lowest backlog among this round's continuous configurations, still below target"
        log("RVC-CAL winner ${winner.label()} ${stats(winner, r)} mixerTargetMs=${RvcTuning.MIXER_TARGET_MS} mixerTargetMet=${r.meetsMixerTarget()}")
        val selected = winner.copy(startupHoldMs = r.acceptedStartupHoldMs)
        log("RVC-CAL startup ${winner.label()} measuredHoldMs=${selected.startupHoldMs ?: "normal"}")
        return Result(selected, "Speed-test result for this voice\n${winner.label()}\n" +
            "Block ready to push p50/p95 ${r.lagP50Ms}/${r.lagP95Ms} ms, output queue p95 ${r.queueP95Ms} ms\n" +
            "This round's voice playback (normal startup) pre-mixer backlog p95 ${r.pendingAtMixerP95Ms} ms (target < ${RvcTuning.MIXER_TARGET_MS} ms, $target)\n" +
            "Playback throughput ${"%.3f".format(Locale.ROOT, r.throughput(winner.blockMs))}×, dropped blocks ${r.drops}, simulated playback output gaps ${r.underruns}\n" +
            "${quickCount} valid quick-screen groups, ${replay.size} voice playback groups completed. End-to-end latency awaits external recording measurement." +
            if (r.startupExperiment.isEmpty()) "" else "\n${r.startupExperiment}" +
                (selected.startupHoldMs?.let { " This configuration enables measured startup; the first output gap falls back to the normal prebuffer." } ?: ""))
    }
}
