package com.taocrypt.micmask

/**
 * 2.1.4-alpha.4: whether "play to speaker while sending to mic" should also play a copy via the media stream in the App for the user to hear (pure rules, no tr() call, has JVM tests).
 *
 * Since alpha.58 the injection service's ear monitor / recording preview takes voice only (InjectorService.voiceTap runs before mixSfx), and sound effects go only into the mic,
 * so effects are inaudible even with the ear monitor on. The old logic "ear monitor on + sending to mic -> skip local speaker playback" left both ends inaudible (verified on device 12-08).
 * Now only the switch itself is checked; [MONITOR_HAS_SFX] becomes true only if the ear monitor really mixes in sound effects in the future, at which point skipping is needed to avoid double playback.
 */
object SfxMonitorRule {
    /** Whether the injection service's ear monitor contains sound effects: not since alpha.58 (voiceTap runs before mixSfx) */
    const val MONITOR_HAS_SFX = false

    /**
     * [monSwitch] the "play to speaker while sending to mic" switch for the current clip (one per sound pack / local audio);
     * [earMonitor] real-time ear-monitor switch; [injLive] injection channel running (sending to mic). Returns true = play another copy locally
     */
    fun playLocal(monSwitch: Boolean, earMonitor: Boolean, injLive: Boolean): Boolean =
        monSwitch && !(MONITOR_HAS_SFX && earMonitor && injLive)

    /** For logging: how the sound effect is heard locally */
    fun localPath(monSwitch: Boolean, earMonitor: Boolean, injLive: Boolean): String = when {
        playLocal(monSwitch, earMonitor, injLive) -> "App media-stream speaker"
        monSwitch -> "Ear monitor"
        else -> "None (speaker off while feeding the mic)"
    }
}
