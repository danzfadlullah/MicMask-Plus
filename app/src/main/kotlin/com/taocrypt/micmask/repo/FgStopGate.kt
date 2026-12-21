package com.taocrypt.micmask.repo

/**
 * Pairing rules for a foreground service that "starts and then stops very quickly" (round5; pure logic, JVM unit test FgStopGateTest).
 *
 * Measured on a vivo V2329A on 12-15: downloading MeanVC2 with no repository enabled made the download code throw immediately, and stopService in finally ran before the service's onStartCommand /
 * startForeground; the system then threw ForegroundServiceDidNotStartInTimeException for "startForegroundService without a following startForeground",
 * crashing the main thread. Any download that "fails / finishes shortly after starting" hits this.
 * Now: do not stopService before the service has called startForeground; only record a "pending stop"; onStartCommand calls startForeground first, then stopSelf if a pending stop is recorded.
 */
class FgStopGate {
    @Volatile private var fg = false
    @Volatile private var pendingStop = false

    /** Before calling startForegroundService: a new round */
    @Synchronized fun onStartRequested() { pendingStop = false; fg = false }

    /** Called after startForeground succeeds in the service's onStartCommand: returns true = a stop was already requested, stopSelf now */
    @Synchronized fun onForeground(): Boolean { fg = true; return pendingStop }

    /** Request stop: returns true = the service has already called startForeground and can be stopService'd directly; false = record it first and wait for onStartCommand to stop */
    @Synchronized fun onStopRequested(): Boolean { pendingStop = true; return fg }

    /** Service destroyed */
    @Synchronized fun onDestroyed() { fg = false; pendingStop = false }
}
