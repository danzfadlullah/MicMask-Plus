package com.taocrypt.micmask.link

/**
 * Gate for starting/stopping the link foreground service (alpha.31, fixes ForegroundServiceDidNotStartInTimeException). Pure logic, used only on the main thread.
 *
 * Crash cause (from reading code + user log crash-1104): auto-connect on app launch -> serviceSync(on) -> startForegroundService;
 * the peer has not enabled receive, so the connection fails after 7 ms -> serviceSync(off) -> stopService. stopService lands before the service has called startForeground,
 * and the system crashes the process for "startForegroundService without calling startForeground"; this repeats on every app launch (6 times in 40 seconds).
 *
 * Rules:
 * - Already in the foreground: send only a normal intent to refresh the notification ([Action.REFRESH]); do not call startForegroundService again.
 * - Requested but not yet in the foreground: send nothing (once the service is up, [want] decides whether it stays or stops itself).
 * - Stop requested while not yet in the foreground: do not call stopService; wait until it calls startForeground, then it stops itself ([onForegroundUp] returns [Action.STOP_SELF]).
 * - Stop requested less than [STOP_GRACE_MS] after reaching the foreground: defer the stop until [STOP_GRACE_MS] has elapsed (cancel if a start is requested again in the meantime), absorbing "connect then immediately disconnect" jitter.
 * - Consecutively short-lived (>=2 times: stopped before [SHORT_LIVED_MS] in the foreground / failed to start): back off subsequent starts by 1 s, 2 s, 4 s ... up to 30 s.
 */
class LinkFgGate {
    enum class Action { NONE, START_FG, REFRESH, STOP, STOP_SELF, SCHEDULE }

    companion object {
        const val STOP_GRACE_MS = 1500L
        const val SHORT_LIVED_MS = 3000L
        const val MAX_BACKOFF_MS = 30_000L
        /** The service has not come up this long after the request (the system dropped the request): allow re-requesting */
        const val REQUEST_STALE_MS = 15_000L
    }

    /** Desired state: true = send/receive in progress, the service should be in the foreground */
    var want = false; private set
    /** startForegroundService has been called, but the service has not yet called startForeground */
    var requested = false; private set
    /** The service is already in the foreground */
    var up = false; private set
    private var upAt = 0L
    private var requestedAt = 0L
    private var lastDownAt = Long.MIN_VALUE / 2
    var shortLived = 0; private set
    /** Time of the next scheduled action to handle (valid when [Action.SCHEDULE]): call [onTimer] when due */
    var timerAt = -1L; private set

    fun backoffMs(): Long = if (shortLived < 2) 0L else minOf(MAX_BACKOFF_MS, 1000L shl minOf(shortLived - 2, 5))

    fun onStartRequest(now: Long): Action {
        want = true
        if (up) { timerAt = -1; return Action.REFRESH }
        if (requested && now - requestedAt < REQUEST_STALE_MS) return Action.NONE
        val at = lastDownAt + backoffMs()
        if (now < at) { timerAt = at; return Action.SCHEDULE }
        timerAt = -1
        requested = true; requestedAt = now
        return Action.START_FG
    }

    fun onStopRequest(now: Long): Action {
        want = false
        if (requested && !up) { timerAt = -1; return Action.NONE }
        if (!up) { timerAt = -1; return Action.NONE }
        val at = upAt + STOP_GRACE_MS
        if (now < at) { timerAt = at; return Action.SCHEDULE }
        timerAt = -1
        return Action.STOP
    }

    /** Timer fired: decide again based on the current [want] */
    fun onTimer(now: Long): Action {
        if (timerAt < 0 || now < timerAt) return Action.NONE
        timerAt = -1
        return if (want) onStartRequest(now) else onStopRequest(now)
    }

    /** The service successfully called startForeground (first thing in onCreate / onStartCommand) */
    fun onForegroundUp(now: Long): Action {
        val first = !up
        requested = false; up = true
        if (first) upAt = now
        return if (want) Action.NONE else Action.STOP_SELF
    }

    /** startForeground failed for all types: the service will stopSelf; count it as one short-lived run and back off the next start */
    fun onForegroundFailed(now: Long) {
        requested = false; up = false
        shortLived++
        lastDownAt = now
    }

    /** Service onDestroy. Returning [Action.SCHEDULE] means the foreground is still wanted (stopped by the system): restart at [timerAt] */
    fun onDestroyed(now: Long): Action {
        if (up) shortLived = if (now - upAt < SHORT_LIVED_MS) shortLived + 1 else 0
        up = false; requested = false
        lastDownAt = now
        if (!want) { timerAt = -1; return Action.NONE }
        timerAt = now + backoffMs()
        return Action.SCHEDULE
    }
}
