package com.taocrypt.micmask.link

/*
 * Phone-side decision for remotely switching voices (protocol revision 2, E8): pure Kotlin, no Android dependency, no tr() calls, easy to unit-test on the JVM.
 * Not part of the six shared protocol pieces (the desktop side does not need it). The shared layer (MmSession) already handles: CAPS exchanged for the session, local toggle (allow / deny), per-session 1.5 s rate limiting;
 * here we check the whole-device state once more (multiple simultaneous connection requests still resolve to just one).
 */
object VoiceRemote {
    /**
     * Result code for a "switch to [id]" request ([MmVoiceInfo.R_*]):
     *  not allowed -> R_DENIED; UI not ready / no voices -> R_UNAVAILABLE; does not exist -> R_NO_SUCH; same as current -> R_OK (no switch);
     *  switching / speed-testing / background probe thread -> R_BUSY; less than [MmVoiceInfo.SWITCH_MIN_MS] since the last remote switch -> R_TOO_FAST; otherwise -> R_STARTED (switch may begin).
     */
    fun gateSwitch(id: String, allowed: Boolean, ready: Boolean, voices: Collection<String>, current: String, busy: Boolean, lastSwitchMs: Long, nowMs: Long): Int = when {
        !allowed -> MmVoiceInfo.R_DENIED
        !ready || voices.isEmpty() -> MmVoiceInfo.R_UNAVAILABLE
        id !in voices -> MmVoiceInfo.R_NO_SUCH
        id == current -> MmVoiceInfo.R_OK
        busy -> MmVoiceInfo.R_BUSY
        lastSwitchMs > 0 && nowMs - lastSwitchMs < MmVoiceInfo.SWITCH_MIN_MS -> MmVoiceInfo.R_TOO_FAST
        else -> MmVoiceInfo.R_STARTED
    }

    /** vflags for a list item */
    fun itemFlags(id: String, builtin: Boolean, hasCfg: Boolean, current: String): Int =
        (if (builtin) MmVoiceInfo.VF_BUILTIN else 0) or (if (hasCfg) MmVoiceInfo.VF_CFG else 0) or (if (id == current) MmVoiceInfo.VF_CURRENT else 0)

    /** state bits: AI real-time voice changing is running (hot switch) / the "voice change for the other party" node is running (switching restarts the node and reloads the model) */
    fun stateBits(live: Boolean, node: Boolean): Int = (if (live) MmVoiceInfo.ST_LIVE else 0) or (if (node) MmVoiceInfo.ST_NODE else 0)

    /** Chinese description of the result code (logs only; the display side provides its own UI copy) */
    fun resultText(r: Int): String = when (r) {
        MmVoiceInfo.R_OK -> "Success"
        MmVoiceInfo.R_STARTED -> "Switch started"
        MmVoiceInfo.R_DENIED -> "Not allowed on this device"
        MmVoiceInfo.R_NO_SUCH -> "No such voice"
        MmVoiceInfo.R_BUSY -> "Busy"
        MmVoiceInfo.R_FAILED -> "Failed (keeping the original voice)"
        MmVoiceInfo.R_TOO_FAST -> "Too frequent"
        MmVoiceInfo.R_UNAVAILABLE -> "Unavailable (UI not ready or no voices)"
        else -> "Unknown ($r)"
    }
}
