/*
 * MicMask — GPL-3.0-or-later
 *
 * Speaker echo (mutual echo: both devices play out loud and both users open their mics at the same time → the other side's voice is picked up by this device's mic, voice-changed and sent back,
 * getting pitch-shifted once more each round trip and increasingly shrill) detection logic. Pure logic only (no android.* dependency) for easy unit testing;
 * Reading device / playback configuration, changing gain, and writing logs all live in InjectorService.
 *
 *  - [EchoPolicy.outKind]: AudioDeviceInfo type → speaker / earpiece / wired / Bluetooth / USB (for logging and decisions)
 *  - [EchoPolicy.sysAecBypass]: for recording source 7, bypass software AEC3 only when the system AcousticEchoCanceler was really created and is enabled
 *    (vivo Android 16 measured: system AEC creation fails with status -1, already-enabled=null; previously still bypassed on the assumption that "source 7 already has system echo cancellation")
 *  - [EchoPolicy.agcMaxDb]: automatic gain cap on loudspeaker is +6 dB (echo would be amplified together with the voice); other outputs remain +30 dB
 *  - [EchoHint]: loudspeaker + target continuously recording + another app playing → show the hint at most once per voice-change session
 *  - [FocusGateFallback]: on loudspeaker, voiceprint focusing repeatedly degrades due to insufficient compute → when an enrolled voiceprint threshold exists, switch to the voiceprint threshold
 */
package com.taocrypt.micmask.inject

object EchoPolicy {
    /** Automatic gain cap (dB) on loudspeaker */
    const val AGC_MAX_SPEAKER_DB = 6f
    /** Automatic gain cap (dB) for other outputs (headphones etc.), same as the original SoftAgc default */
    const val AGC_MAX_DEFAULT_DB = 30f
    /** Seconds the hint condition (loudspeaker + target recording + another app playing) must hold continuously */
    const val HINT_SUSTAIN_S = 8
    /** This many focusing degradations due to insufficient compute on loudspeaker (within this voice-change session) → switch to the voiceprint threshold */
    const val FOCUS_DROPS_FOR_GATE = 2

    // AudioDeviceInfo.TYPE_* (numeric values, so unit tests do not depend on android.jar)
    const val T_EARPIECE = 1
    const val T_SPEAKER = 2
    const val T_WIRED_HEADSET = 3
    const val T_WIRED_HEADPHONES = 4
    const val T_BT_SCO = 7
    const val T_BT_A2DP = 8
    const val T_USB_DEVICE = 11
    const val T_USB_ACCESSORY = 12
    const val T_USB_HEADSET = 22
    const val T_HEARING_AID = 23
    const val T_SPEAKER_SAFE = 24
    const val T_BLE_HEADSET = 26
    const val T_BLE_SPEAKER = 27
    const val T_BLE_BROADCAST = 30
    /** AudioPlaybackConfiguration.PLAYER_STATE_STARTED */
    const val PLAYER_STARTED = 2

    enum class Out(val label: String) { SPEAKER("Speaker"), EARPIECE("Earpiece"), WIRED("Wired"), BT("Bluetooth"), USB("USB"), OTHER("Other"), UNKNOWN("Unknown") }

    fun outKind(type: Int): Out = when (type) {
        T_SPEAKER, T_SPEAKER_SAFE -> Out.SPEAKER
        T_EARPIECE -> Out.EARPIECE
        T_WIRED_HEADSET, T_WIRED_HEADPHONES -> Out.WIRED
        T_BT_SCO, T_BT_A2DP, T_HEARING_AID, T_BLE_HEADSET, T_BLE_SPEAKER, T_BLE_BROADCAST -> Out.BT
        T_USB_DEVICE, T_USB_ACCESSORY, T_USB_HEADSET -> Out.USB
        else -> Out.OTHER
    }

    /**
     * When no actual route can be read (no monitor-back, not in a call), infer from connected output devices: Bluetooth > USB > wired > loudspeaker
     * (same priority as the system default media route; unreadable device list → unknown)
     */
    fun guessFromConnected(types: Collection<Int>): Out {
        if (types.isEmpty()) return Out.UNKNOWN
        val k = types.map(::outKind).toSet()
        return when {
            Out.BT in k -> Out.BT
            Out.USB in k -> Out.USB
            Out.WIRED in k -> Out.WIRED
            Out.SPEAKER in k -> Out.SPEAKER
            Out.EARPIECE in k -> Out.EARPIECE
            else -> Out.OTHER
        }
    }

    /** Recording source 7 (VOICE_COMMUNICATION) with system AEC created and enabled → bypass software AEC3; otherwise software AEC3 runs as usual */
    fun sysAecBypass(source: Int, sysAecOn: Boolean): Boolean = source == 7 && sysAecOn

    fun agcMaxDb(out: Out): Float = if (out == Out.SPEAKER) AGC_MAX_SPEAKER_DB else AGC_MAX_DEFAULT_DB

    /** Whether one playback configuration counts as "another app playing": already playing, a normal app uid (≥ 10000), not ourselves */
    fun isOtherPlayer(uid: Int, state: Int, mine: Set<Int>): Boolean = state == PLAYER_STARTED && uid >= 10000 && uid !in mine
}

/** Loudspeaker-echo hint: steps once per second via [step]; returns true when the condition has held continuously for [EchoPolicy.HINT_SUSTAIN_S] seconds (at most once per voice-change session) */
class EchoHint(private val sustainS: Int = EchoPolicy.HINT_SUSTAIN_S) {
    var fired = false; private set
    private var sec = 0
    fun reset() { fired = false; sec = 0 }
    fun step(speaker: Boolean, targetRecording: Boolean, otherPlaying: Boolean): Boolean {
        if (fired) return false
        sec = if (speaker && targetRecording && otherPlaying) sec + 1 else 0
        if (sec >= sustainS) { fired = true; return true }
        return false
    }
}

/**
 * Fallback for insufficient compute in voiceprint focusing on loudspeaker: focusing in this voice-change session degrades (enrolled → nearest voice / bypass) because it cannot keep up in real time, reaching
 * [EchoPolicy.FOCUS_DROPS_FOR_GATE] times, and still on loudspeaker → use the voiceprint threshold if one was enrolled ([Act.TO_GATE]),
 * otherwise only record it once ([Act.NO_PRINT]) and do not change anything; no longer on loudspeaker or focusing turned off → restore ([Act.RESTORE]). Headphone users are unaffected.
 */
class FocusGateFallback(private val drops: Int = EchoPolicy.FOCUS_DROPS_FOR_GATE) {
    enum class Act { NONE, TO_GATE, NO_PRINT, RESTORE }
    var active = false; private set
    private var noPrintSaid = false
    fun reset() { active = false; noPrintSaid = false }
    fun step(speaker: Boolean, focusOn: Boolean, perfDrops: Int, gateReady: Boolean): Act {
        if (active) {
            if (!speaker || !focusOn) { active = false; return Act.RESTORE }
            return Act.NONE
        }
        if (!speaker || !focusOn || perfDrops < drops) return Act.NONE
        if (gateReady) { active = true; return Act.TO_GATE }
        if (!noPrintSaid) { noPrintSaid = true; return Act.NO_PRINT }
        return Act.NONE
    }
}
