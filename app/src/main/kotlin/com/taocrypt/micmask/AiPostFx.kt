package com.taocrypt.micmask

import com.taocrypt.micmask.inject.FxChain

/**
 * after-211: "post-processing effects" for AI real-time voice conversion -- apply another effects chain after the AI output (injection thread ext -> fxBuf -> FxChain).
 * No separate parameters: directly reuse the normal voice-conversion timbre parameters (st.fx, FxChain only, excluding pitch / PitchShifter) or the virtual sound card's rack parameters (st.fxCard).
 * Pure functions with no Android dependencies, easy to unit test.
 */
object AiPostFx {
    const val NONE = 0
    /** Normal voice-conversion timbre (the FxChain part, excluding pitch) */
    const val NORMAL = 1
    /** Virtual sound card */
    const val CARD = 2

    const val KEY = "ai_postfx"
    /** Source returned to when the floating window "post" toggle is turned on (the last selected non-"None" source) */
    const val KEY_LAST = "ai_postfx_last"

    fun sanitize(v: Int): Int = if (v in NONE..CARD) v else NONE
    fun sanitizeLast(v: Int): Int = if (v == NORMAL || v == CARD) v else NORMAL

    /**
     * Effect parameters sent to the injection thread in AI mode.
     * - None: neutral effects chain, P_OUT = AI volume gain (exactly as before the change)
     * - Normal timbre: all FxChain parameters from st.fx, P_OUT = preset output + AI volume gain (without stacking the normal voice-conversion volume gain pitchGain:
     *   that gain tunes the volume of the original voice + PitchShifter output on the normal page, while AI output loudness is controlled by the AI page's own volume gain; stacking both would double-compensate)
     * - Sound card: st.fxCard, P_OUT = rack output + AI volume gain
     * If the array length is wrong (which should not happen), treat it as "None". FxChain internally clamps P_OUT to +/-24 dB.
     */
    fun compose(src: Int, aiGain: Float, fx: FloatArray, fxCard: FloatArray): FloatArray {
        val base = when (src) {
            NORMAL -> fx
            CARD -> fxCard
            else -> null
        }
        if (base == null || base.size != FxChain.N) return FxChain.neutral().also { it[FxChain.P_OUT] = aiGain }
        return base.copyOf().also { it[FxChain.P_OUT] += aiGain }
    }

    /** When parameters are changed on the normal voice-conversion / sound-card page (editedMode = 1 / 2), whether the running AI voice conversion should immediately follow via setFx */
    fun follows(liveOn: Boolean, liveMode: Int, src: Int, editedMode: Int): Boolean =
        liveOn && liveMode == 0 && src != NONE && src == editedMode

    /** Whether the selected source's noise gate is on (same as FxChain: threshold > -79 dB counts as on, -80 = off); "None" returns null */
    fun gateDb(src: Int, fx: FloatArray, fxCard: FloatArray): Float? {
        val p = when (src) { NORMAL -> fx; CARD -> fxCard; else -> return null }
        if (p.size != FxChain.N) return null
        val g = p[FxChain.P_GATE]
        return if (g > -79f) g else null
    }

    /** Floating-window toggle: on -> off; off -> last selected source. Returns (new source, new last) */
    fun toggle(cur: Int, last: Int): Pair<Int, Int> =
        if (sanitize(cur) != NONE) NONE to sanitizeLast(cur) else sanitizeLast(last) to sanitizeLast(last)

    /** Floating-window button: None -> normal voice conversion -> virtual sound card -> None, cycling */
    fun cycle(cur: Int): Int = when (sanitize(cur)) { NONE -> NORMAL; NORMAL -> CARD; else -> NONE }

    /** last after selecting a source: remember it if a non-"None" source was chosen; choosing "None" keeps the original last */
    fun nextLast(src: Int, last: Int): Int = if (src == NORMAL || src == CARD) src else sanitizeLast(last)

    /** Label used for logs (not translated; logs are uniformly in Chinese) */
    fun logLabel(src: Int): String = when (src) { NORMAL -> "Normal timbre"; CARD -> "Sound card"; NONE -> "None"; else -> "—" }
}
