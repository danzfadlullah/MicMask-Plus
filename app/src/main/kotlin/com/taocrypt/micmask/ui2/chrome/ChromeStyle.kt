package com.taocrypt.micmask.ui2.chrome

import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Appearance settings related to the "UI shell" (stored in prefs "ui", read/written in V2App's UiPrefs).
 * @param topBar Blurred top bar (on by default)
 * @param navStyle Bottom bar style: [NAV_SOFT] soft glass / [NAV_LIQUID] liquid glass (uiround2: the former separate
 *   "soft glass" / "liquid glass" toggles and "Gaussian blur" are merged into one dropdown; by default liquid glass
 *   is chosen when available, soft glass only when it is not)
 * @param rail Use the left sidebar instead of the bottom bar on wide screens (on by default)
 * @param blurOff Whether blur is currently off due to power saving mode (Appearance "Turn off blur in power saving
 *   mode" is on and the system is in power saving mode): the top bar / bottom bar / sidebar / dropdown panel fall
 *   back to a semi-transparent solid color, and liquid glass falls back to the solid-color soft-glass bottom bar
 * @param squircle Continuous-curvature rounded corners (on by default)
 */
@Immutable
data class ChromeStyle(
    val topBar: Boolean = true,
    val navStyle: Int = NAV_LIQUID,
    val rail: Boolean = true,
    val blurOff: Boolean = false,
    val squircle: Boolean = true,
) {
    /** Whether the soft-glass bottom bar is actually used (falls back automatically when liquid glass is unavailable or blur is off due to power saving) */
    val useSoftGlass: Boolean get() = navStyle != NAV_LIQUID || !ChromeCaps.liquidGlass || blurOff

    companion object {
        const val NAV_SOFT = 0
        const val NAV_LIQUID = 1
        /** Default bottom bar when nothing has been chosen: liquid glass when available (Android 13+), soft glass otherwise */
        val defaultNav: Int get() = if (ChromeCaps.liquidGlass) NAV_LIQUID else NAV_SOFT
    }
}

object ChromeCaps {
    /** Liquid-glass bottom bar (miuix-blur RuntimeShader background sampling) requires Android 13 (API 33) or later */
    val liquidGlass: Boolean get() = Build.VERSION.SDK_INT >= 33

    /** Real-time blur for soft glass and the blurred top bar (haze via RenderEffect) requires Android 12 (API 31) or later; below that it is a semi-transparent background color */
    val realBlur: Boolean get() = Build.VERSION.SDK_INT >= 31
}

val LocalChrome = staticCompositionLocalOf { ChromeStyle() }
