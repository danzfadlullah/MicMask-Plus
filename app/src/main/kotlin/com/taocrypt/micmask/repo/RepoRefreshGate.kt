package com.taocrypt.micmask.repo

/**
 * Model repository refresh debounce: never start a second refresh while one is running; tapping again within the [cooldownMs] cooldown after a manual refresh only shows a hint without requesting;
 * refreshes after adding / editing / toggling / reordering repositories (FORCE) are not subject to the cooldown, and if one is running they coalesce into one more refresh after it ends;
 * automatic page refreshes (AUTO) only guard against concurrency and are not subject to the cooldown (original behaviour). Pure Kotlin; time is supplied by the caller.
 */
class RepoRefreshGate(private val cooldownMs: Long = COOLDOWN_MS) {
    enum class Kind { MANUAL, AUTO, FORCE }
    sealed class Decision {
        object Start : Decision()
        object Busy : Decision()
        /** Queued: refresh once more after the current one ends */
        object Queued : Decision()
        data class Cooldown(val secondsLeft: Int) : Decision()
    }

    var running = false; private set
    private var lastDone = Long.MIN_VALUE
    private var pending = false

    fun request(now: Long, kind: Kind): Decision {
        if (running) {
            if (kind == Kind.FORCE) { pending = true; return Decision.Queued }
            return Decision.Busy
        }
        if (kind == Kind.MANUAL && lastDone != Long.MIN_VALUE) {
            val left = cooldownMs - (now - lastDone)
            if (left > 0 && now >= lastDone) return Decision.Cooldown(((left + 999) / 1000).toInt())
        }
        running = true
        return Decision.Start
    }

    /** This refresh finished; returning true means a queued refresh exists and the caller should immediately start another one (FORCE) */
    fun finish(now: Long): Boolean {
        running = false; lastDone = now
        val p = pending; pending = false
        return p
    }

    companion object { const val COOLDOWN_MS = 10_000L }
}
