package com.taocrypt.micmask.inject

/**
 * 2.1.4-alpha.2: pure rules for target mic opening, the Bluetooth call link, and target-window summaries (no Android API, no tr() calls, JVM unit tests).
 * Log text is assembled by InjectorService; this file only handles decisions and numbers.
 */
object TargetOpenRules {
    // ---- A1: target opens the mic and is immediately silenced → take the silence path at once, without waiting for the per-second count to reach 2 s
    /** If this device's recording is silenced by the system within this window after the target opens the mic (recording count 0 → ≥1), it counts as "silenced on open" */
    const val SIL_FAST_WINDOW_MS = 2000L
    /** Extra poll interval for local silence state inside the open window (normally polled once per 1 s) */
    const val SIL_FAST_POLL_MS = 100L
    /** For this long after the most recent recording rebuild (any reason, including a watchdog read error), skip the fast path so it does not stack with the watchdog / other rebuilds */
    const val SIL_FAST_REBUILD_GAP_MS = 1000L

    /** Whether to treat this immediately as "silenced by the system for 2 s". [openAgeMs] = time since the target opened the mic; [sinceRebuildMs] = time since the last recording rebuild (pass a very large number if never rebuilt) */
    fun fastSilence(openAgeMs: Long, silenced: Boolean, sinceRebuildMs: Long): Boolean =
        silenced && openAgeMs in 0..SIL_FAST_WINDOW_MS && sinceRebuildMs >= SIL_FAST_REBUILD_GAP_MS

    // ---- A2: trim the old backlog when the target opens the mic
    /** Only use the more aggressive policy when output was all silence for this long before the mic opened */
    const val QUIET_BEFORE_MS = 1000L
    /** Floor for the aggressive policy (milliseconds) */
    const val QUIET_KEEP_MIN_MS = 150
    /** Underrun within this long after aggressive trimming → revert this voice change to the normal policy (weak-device protection) */
    const val QUIET_GUARD_MS = 2000L

    /** Where the aggressive policy pulls the near-1 s valley to: half of priming, and not below [QUIET_KEEP_MIN_MS] */
    fun quietTarget(prime: Int, sr: Int): Int = maxOf(sr * QUIET_KEEP_MIN_MS / 1000, prime / 2)

    /**
     * How many samples to keep after mic-open trimming (≥ obNow = no trim).
     * Normal policy: pull the valley back to priming, keeping at least priming + margin; aggressive policy ([quietOk]: the near-1 s before mic-open was all silence output and weak-device protection did not disable it this time):
     * pull the valley to [quietTarget], taking whichever keeps fewer. [valley] < 0 (no complete 1 s statistics yet) means no trim.
     */
    fun openKeep(obNow: Int, valley: Int, prime: Int, trimJit: Int, sr: Int, quietOk: Boolean): Int {
        if (valley < 0) return obNow
        val normal = maxOf(prime + trimJit, obNow - (valley - prime))
        if (!quietOk) return normal
        val t = quietTarget(prime, sr)
        return minOf(normal, maxOf(t, obNow - (valley - t)))
    }

    // ---- B2: the Bluetooth mic only occupies the call link while the target is recording
    /** Release the call link this long after the target stops recording (avoid frequent switching on push-to-talk) */
    const val BT_IDLE_RELEASE_MS = 3000L
    /** Reopen the call link after the target opens the mic: only switch recording to the Bluetooth mic once the communication device is already Bluetooth and this much time has passed (SCO link setup takes 0.3–1 s, with the built-in mic covering in the meantime) */
    const val BT_READY_MIN_MS = 500L
    /** Wait at most this long; at the deadline switch regardless of communication-device state (afterwards covered by the Bluetooth-mic all-zero check) */
    const val BT_READY_MAX_MS = 1500L

    fun btShouldPark(lazy: Boolean, btSelected: Boolean, fellBack: Boolean, recCount: Int, idleMs: Long, parked: Boolean): Boolean =
        lazy && btSelected && !fellBack && !parked && recCount == 0 && idleMs >= BT_IDLE_RELEASE_MS

    fun btSwitchNow(elapsedMs: Long, commIsBt: Boolean): Boolean =
        (commIsBt && elapsedMs >= BT_READY_MIN_MS) || elapsedMs >= BT_READY_MAX_MS
}

/** 2.1.4-alpha.2 (Kuaishou swallowing every other syllable, F1): statistics for one target recording window (target recording count ≥1 → 0) */
data class TargetWindow(
    val pkg: String,
    val durMs: Long,
    /** Inference blocks (excluding blocks skipped as silence) */
    val blocks: Long,
    val drops: Long,
    val gated: Long,
    val under: Long,
    val featP50: Long,
    val synP50: Long,
    val blockMs: Int,
    /** Median of per-second samples of big-core current frequency within the window (max across big cores), MHz; -1 = unreadable */
    val bigMhz: Int,
    /** Median of the above ÷ cpuinfo_max_freq; < 0 = unreadable */
    val bigRatio: Float,
    val fg: String,
    val sched27: Boolean,
) {
    val dropPct: Int get() = if (blocks + drops <= 0) 0 else (drops * 100 / (blocks + drops)).toInt()
}

/**
 * Per target app, remember whether the most recent window had "many dropped blocks and frequency throttling", for the status line / "latency too high?" hint.
 * Criteria: drops ≥ [MIN_DROPS] and drop rate ≥ [SLOW_DROP_PCT]%, and the big-core current-frequency median ≤ [SLOW_FREQ_RATIO] of peak.
 * A later window for the same app with drop rate < [CLEAR_DROP_PCT]% (and enough inference blocks) clears the hint. Thread-safe.
 */
class SlowAppTracker {
    companion object {
        const val MIN_DROPS = 3L
        const val SLOW_DROP_PCT = 20
        const val SLOW_FREQ_RATIO = 0.5f
        const val CLEAR_DROP_PCT = 10
        const val CLEAR_MIN_BLOCKS = 6L

        fun slow(w: TargetWindow): Boolean =
            w.drops >= MIN_DROPS && w.dropPct >= SLOW_DROP_PCT && w.bigRatio >= 0f && w.bigRatio <= SLOW_FREQ_RATIO

        fun clean(w: TargetWindow): Boolean = w.blocks >= CLEAR_MIN_BLOCKS && w.dropPct < CLEAR_DROP_PCT

        /** Median (empty = -1) */
        fun median(v: List<Int>): Int = if (v.isEmpty()) -1 else v.sorted()[v.size / 2]
        fun medianF(v: List<Float>): Float = if (v.isEmpty()) -1f else v.sorted()[v.size / 2]
        /** Most frequent value (empty = "?") */
        fun mode(v: List<String>): String = v.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "?"
    }

    private val slowPkgs = LinkedHashMap<String, TargetWindow>()

    /** Record one window; returns this assessment (true = hint shown) */
    @Synchronized fun update(w: TargetWindow): Boolean {
        if (w.pkg.isEmpty()) return false
        return when {
            slow(w) -> { slowPkgs.remove(w.pkg); slowPkgs[w.pkg] = w; true }
            clean(w) -> { slowPkgs.remove(w.pkg); false }
            else -> w.pkg in slowPkgs
        }
    }

    /** Most recent app judged as "many dropped blocks and frequency throttling" (null if none) */
    @Synchronized fun latest(): TargetWindow? = slowPkgs.values.lastOrNull()

    @Synchronized fun clear() = slowPkgs.clear()

    /** Value of the status field slow=: package name, drop rate, big-core MHz, frequency ratio %, v27 scheduling (1/0); empty when none */
    @Synchronized fun statusValue(): String = latest()?.let {
        "${it.pkg},${it.dropPct},${it.bigMhz},${if (it.bigRatio < 0f) -1 else (it.bigRatio * 100).toInt()},${if (it.sched27) 1 else 0}"
    } ?: ""
}
