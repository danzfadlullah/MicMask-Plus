package com.taocrypt.micmask

import kotlin.math.roundToInt

/**
 * "Pin to big cores during inference" (ai_pin, on by default) when there is no benchmark configuration: restores the alpha.27 behavior.
 *
 * alpha.27 used `taskset -ap` in the injection process (uid 2000) after every load / hot switch to pin the whole process to big cores; since alpha.28 (PR #3)
 * without a benchmark configuration everything used system scheduling, so default behavior changed on Snapdragon and similar models. This restores only the non-MediaTek, no-benchmark-configuration path,
 * and switches to [CpuPin]'s per-thread affinity: pin only the feature / synthesis threads and the ORT / NEON helper threads they spawn,
 * capture, playback and Binder threads stay as-is (the PR #3 convention), restored when the engine is released.
 * MediaTek still uses system scheduling + runtime adaptation; with a benchmark configuration, its core assignment wins. Pure logic, unit-testable.
 */
object RvcDefaultPin {
    data class Plan(val cores: List<Int>, val reason: String) {
        val pinned get() = cores.isNotEmpty()
    }

    fun plan(mediaTek: Boolean, measured: Boolean, pinBig: Boolean, shell: Boolean,
             affinityJni: Boolean, bigCores: () -> List<Int>): Plan {
        if (measured) return Plan(emptyList(), "Benchmark configuration provides its own core assignment")
        if (mediaTek) return Plan(emptyList(), "MediaTek models: left to system scheduling")
        if (!pinBig) return Plan(emptyList(), "Switch is off; left to system scheduling")
        // alpha.27's pinSelf only took effect in shell (uid 2000); the app process (including in-process injection and file conversion) is not pinned
        if (!shell) return Plan(emptyList(), "Not in the shell injection process")
        if (!affinityJni) return Plan(emptyList(), "Thread affinity interface unavailable")
        val big = bigCores().distinct().sorted()
        if (big.size < 2) return Plan(emptyList(), "Cannot distinguish big/little cores, or all are performance cores")
        return Plan(big, "Pin to big cores")
    }

    /**
     * alpha.27 CpuPin.bigCores: first exclude little cores by CPU microarchitecture; when microarchitecture cannot be fully read, frequency >= 1.8 GHz or >= 70% of the max frequency counts as big.
     * Returns empty when everything is performance cores, or only 1 remains (= no pinning). Descending by max frequency.
     */
    fun legacyBig(maxKhz: Map<Int, Long>, parts: Map<Int, Int>, littleParts: Set<Int>): List<Int> {
        if (maxKhz.isEmpty()) return emptyList()
        val top = maxKhz.values.max()
        val pick = if (parts.isNotEmpty() && maxKhz.keys.all { parts.containsKey(it) }) {
            maxKhz.filterKeys { parts[it] !in littleParts }
        } else {
            if (maxKhz.values.distinct().size < 2) return emptyList()
            maxKhz.filterValues { it >= 1_800_000L || it * 10 >= top * 7 }
        }
        if (pick.size == maxKhz.size || pick.size < 2) return emptyList()
        return pick.entries.sortedByDescending { it.value }.map { it.key }
    }

    data class Threads(val feat: Int, val syn: Int, val serial: Boolean)

    /**
     * alpha.27 thread counts when pinned to big cores (n = big-core count):
     * - Default 3/4: total <= n+1 runs parallel as-is; above that serialize, feature / synthesis each use n threads;
     * - Manual settings: when total > n+1 scale down proportionally to a total of n+1 and still run parallel, otherwise as-is.
     */
    fun threads(feat: Int, syn: Int, defaultFeat: Int, defaultSyn: Int, big: Int): Threads {
        if (feat != defaultFeat || syn != defaultSyn) {
            if (big >= 2 && feat + syn > big + 1) {
                val total = big + 1
                val f = (total * feat.toFloat() / (feat + syn)).roundToInt().coerceIn(1, total - 1)
                return Threads(f, total - f, false)
            }
            return Threads(feat, syn, false)
        }
        if (big < 2 || feat + syn <= big + 1) return Threads(feat, syn, false)
        return Threads(big, big, true)
    }

    /**
     * The "pin to big cores by default" baseline in benchmarks ("CPU/NEON experimental benchmark" / MediaTek joint benchmark): the set that would actually run with no benchmark configuration
     * ([plan] pinned to big cores + [threads]' thread/serialization rules). Only when the baseline's big cores exactly equal a FAST core group the benchmark can express is it exactly reproducible,
     * otherwise return null (log explains the skip). On MediaTek, when the switch is off, when not in shell, or when big/little cores cannot be told apart, [plan] does not pin anyway -> no baseline (system scheduling is already a candidate).
     */
    fun calBaseline(plan: Plan, fast: List<Int>, feat: Int, syn: Int, defaultFeat: Int, defaultSyn: Int): Threads? {
        if (!plan.pinned || plan.cores.toSet() != fast.toSet()) return null
        val t = threads(feat, syn, defaultFeat, defaultSyn, plan.cores.size)
        return Threads(t.feat.coerceIn(1, 8), t.syn.coerceIn(1, 8), t.serial)
    }

    /**
     * Per-block time when the old performance test (non-MediaTek "performance test") compares thread combinations: parallel = slower of the two segments, serial = sum of both.
     * Default 3/4 serializes by alpha.27 rules when big cores are few ([threads]); previously always counting as parallel made the serial baseline look too fast.
     */
    fun benchCost(featMs: Int, synMs: Int, serial: Boolean): Int = if (serial) featMs + synMs else maxOf(featMs, synMs)

    /** A candidate is clearly faster than the current best (over 5 ms faster per block), or within 5 ms but saving over 5 ms across both segments combined */
    fun benchBetter(cost: Int, sum: Int, bestCost: Int, bestSum: Int): Boolean =
        cost < bestCost - 5 || (cost <= bestCost + 5 && sum < bestSum - 5)
}
