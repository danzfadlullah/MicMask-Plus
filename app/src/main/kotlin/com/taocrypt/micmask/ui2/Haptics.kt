package com.taocrypt.micmask.ui2

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Haptic feedback for knobs/sliders, in three levels by device capability:
 * - Android 14+: system SEGMENT_FREQUENT_TICK / SEGMENT_TICK (designed for sliders; on linear actuators a fine-grained "click", follows the system haptics toggle)
 * - Android 11–13 with primitive-capable motors: VibrationEffect composed primitives LOW_TICK / TICK / CLICK, scaled by intensity
 * - Others (mostly rotor motors): only CLOCK_TICK at detents and endpoints, no fine detents, to avoid a constant buzz
 * Fine detents are rate-limited to once every 12 ms, so fast dragging does not blur into continuous vibration.
 */
class Haptics(private val view: View) {
    private val vib: Vibrator? = runCatching {
        val c = view.context
        if (Build.VERSION.SDK_INT >= 31) (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (c.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
    }.getOrNull()
    private val prims: Boolean = Build.VERSION.SDK_INT >= 30 && runCatching {
        vib?.hasVibrator() == true && vib.areAllPrimitivesSupported(
            VibrationEffect.Composition.PRIMITIVE_LOW_TICK, VibrationEffect.Composition.PRIMITIVE_TICK, VibrationEffect.Composition.PRIMITIVE_CLICK)
    }.getOrDefault(false)
    private var lastFine = 0L

    @Suppress("DEPRECATION")
    private fun sysOn(): Boolean = runCatching {
        Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
    }.getOrDefault(true)

    private fun prim(p: Int, scale: Float) {
        if (!sysOn()) return
        // round5 lint NewApi: VibrationEffect.Composition is API 30
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching { vib?.vibrate(VibrationEffect.startComposition().addPrimitive(p, scale).compose()) }
    }

    /** A light tick for each small step (1%) */
    fun fine() {
        val now = SystemClock.uptimeMillis()
        if (now - lastFine < 12) return
        lastFine = now
        when {
            Build.VERSION.SDK_INT >= 34 -> runCatching { view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK) }
            prims -> prim(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f)
        }
    }

    /** Large detent (every 10%), crossing the default value */
    fun detent() {
        lastFine = SystemClock.uptimeMillis()
        when {
            Build.VERSION.SDK_INT >= 34 -> runCatching { view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK) }
            prims -> prim(VibrationEffect.Composition.PRIMITIVE_TICK, 0.8f)
            else -> runCatching { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        }
    }

    /** Hitting the end / double-tap to reset */
    fun edge() {
        lastFine = SystemClock.uptimeMillis()
        when {
            prims -> prim(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.7f)
            Build.VERSION.SDK_INT >= 30 -> runCatching { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
            else -> runCatching { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
        }
    }

    /**
     * How to vibrate when the value changes from old to new (0..1): crossing a 10% detent or the default value → detent, hitting 0/1 → edge, otherwise every 1% → fine.
     */
    fun onValue(old: Float, new: Float, home: Float?) {
        if (old == new) return
        val o = (old * 100).toInt(); val n = (new * 100).toInt()
        when {
            (new <= 0f || new >= 1f) && old != new && (old > 0f && old < 1f) -> edge()
            home != null && (old - home) * (new - home) < 0f -> detent()
            o / 10 != n / 10 -> detent()
            o != n -> fine()
        }
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val v = LocalView.current
    return remember(v) { Haptics(v) }
}
