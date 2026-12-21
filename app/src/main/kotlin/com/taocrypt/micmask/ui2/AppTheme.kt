package com.taocrypt.micmask.ui2

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

// ------------------------------------------------------------------ App theme (appearance settings stored in prefs "ui"), shared by the App itself and the floating window

/** Primary color candidates (Settings → Appearance → Primary color); item 0 "Wallpaper color extraction" = no primary color specified, use system dynamic color extraction */
internal val KeyColors get() = listOf(tr("Wallpaper") to null, tr("Blue") to Color(0xFF3482FF), tr("Green") to Color(0xFF36D167),
    tr("Purple") to Color(0xFF7C4DFF), tr("Orange") to Color(0xFFFF5722), tr("Pink") to Color(0xFFE91E63), tr("Cyan") to Color(0xFF00BCD4))

/** Decides the Miuix theme from appearance settings: [mode] 0 follow system 1 light 2 dark; [monet] dynamic color extraction; [key] primary color index (see [KeyColors]) */
internal fun micMaskThemeController(mode: Int, monet: Boolean, key: Int): ThemeController {
    val m = when (mode) {
        1 -> if (monet) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
        2 -> if (monet) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
        else -> if (monet) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
    }
    return if (monet) ThemeController(m, keyColor = KeyColors.getOrNull(key)?.second, paletteStyle = ThemePaletteStyle.TonalSpot)
    else ThemeController(m)
}

/** When dark + pure black is enabled, replace background/surface with #000 and use very dark gray for cards to keep hierarchy (OLED power saving) */
@Composable
internal fun OledTheme(controller: ThemeController, oled: Boolean, content: @Composable () -> Unit) {
    MiuixTheme(controller = controller) {
        val base = MiuixTheme.colorScheme
        // uiround3: previously, when "pure black and dark", content was wrapped in an inner MiuixTheme, otherwise content() was called directly — the two branches are different call sites,
        // switching light/dark or pure black destroys and rebuilds the whole UI subtree, losing all rememberSaveable state (current second-level page, tab, scroll position) and falling back to the home page.
        // Now always wrap with the same inner MiuixTheme and only change colors (the colors variant of MiuixTheme only overrides color / font / press / rebound, same values as the outer layer), keeping the composition structure unchanged.
        val black = Color.Black
        val colors = if (oled && base.background.luminance() < 0.5f) base.copy(background = black, surface = black, surfaceVariant = black,
            surfaceContainer = Color(0xFF121212), surfaceContainerHigh = Color(0xFF1A1A1A),
            surfaceContainerHighest = Color(0xFF222222)) else base
        MiuixTheme(colors = colors, content = content)
    }
}

/**
 * For UI not in [V2App] (such as the floating window in Service): reads the same appearance settings and applies a Miuix theme consistent with the App (light/dark, dynamic color extraction, primary color, pure black).
 * Settings are read once when the floating window opens; changing the appearance while it is open takes effect the next time it opens.
 */
@Composable
fun MicMaskTheme(ctx: Context, content: @Composable () -> Unit) {
    val sp = remember { ctx.getSharedPreferences("ui", 0) }
    val mode = sp.getInt("mode", 0); val monet = sp.getBoolean("monet", true); val key = sp.getInt("key", 0); val oled = sp.getBoolean("oled", false)
    val controller = remember(mode, monet, key) { micMaskThemeController(mode, monet, key) }
    OledTheme(controller, oled, content)
}
