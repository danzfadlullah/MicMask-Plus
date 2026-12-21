package com.taocrypt.micmask

/**
 * Thread tuning for performance tests (non-MediaTek / pre-27 scheduling). Since 2.1.1 the main benchmark shows its result as soon as it finishes, and thread tuning runs in the background:
 * - [candidates]: the "feature / synthesis" thread groups to try under the selected vocoder (same order as alpha.31);
 * - The instance fields hold background-tuning state: tapping "Start voice conversion" during tuning does not compete with the benchmark for the injection process; instead it requests tuning to stop,
 *   waits for the current group to finish measuring, then starts automatically ([deferStart] -> [finish] returns true);
 * - Tuning only specifies threads temporarily via MicInjector.liveBench parameters and does not change global tune parameters, so starting voice conversion midway will not run with trial threads.
 */
class BenchThreadTune {
    companion object {
        /** Candidate order since alpha.31 */
        val ORDER: List<Pair<Int, Int>> = listOf(1 to 2, 2 to 2, 1 to 3, 2 to 3, 3 to 3, 3 to 4, 4 to 4, 2 to 4, 4 to 3)

        /** Both stages' total threads must not exceed [thLim]; skip the current setting itself (it is the baseline) */
        fun candidates(thLim: Int, curF: Int, curS: Int): List<Pair<Int, Int>> =
            ORDER.filter { (f, s) -> f + s <= thLim && !(f == curF && s == curS) }

        /** The user manually changed threads during tuning (setting differs from tuning start) -> do not overwrite the user's setting with the result */
        fun userChanged(startF: Int, startS: Int, nowF: Int, nowS: Int): Boolean = startF != nowF || startS != nowS
    }

    private val lock = Any()
    private var active = false
    private var cancelled = false
    private var pendingStart = false

    val isActive: Boolean get() = synchronized(lock) { active }

    /** Start background tuning; returns false if a round is already running */
    fun begin(): Boolean = synchronized(lock) {
        if (active) false else { active = true; cancelled = false; pendingStart = false; true }
    }

    /** User wants to start voice conversion: if tuning, request stop and remember "auto-start when done", returning true (caller does not start yet); returns false if not tuning */
    fun deferStart(): Boolean = synchronized(lock) {
        if (!active) false else { cancelled = true; pendingStart = true; true }
    }

    /** Stop only, without auto-starting (e.g. when the UI is destroyed) */
    fun cancel() = synchronized(lock) { if (active) cancelled = true }

    /** Asked once before each group in the tuning loop */
    fun shouldStop(): Boolean = synchronized(lock) { cancelled }

    /** Tuning thread finished (call on normal finish / interruption / error); returns whether to make up a "start voice conversion" */
    fun finish(): Boolean = synchronized(lock) {
        val p = pendingStart
        active = false; cancelled = false; pendingStart = false
        p
    }
}
