// MicMask top bar ("Settings → Appearance → Top bar → Blurred top bar"): a transparent top bar + a progressive-blur
// bottom band that fades in when content scrolls under the bar + a circular glass back button in the top-left corner.
// Design references katiusu/NetPilot (Apache-2.0) sub-page top bars (AppTopAppBar / quick-actions page), whose effect
// comes from miuix-glass's GlassTopAppBar. The band gradient curve (smootherstep opacity and BandOverhang 10dp in
// TopAppBarBandBrush), the scrim tint steps above the progressive blur, and the layout approach ("measure the
// foreground first, then spread the band by foreground height + overhang") are adapted from compose-miuix-ui/miuix
// 0.9.5 miuix-glass GlassTopAppBar.kt, Copyright 2026 compose-miuix-ui contributors, Apache License 2.0 (full text in
// notices/Apache-2.0.txt). Blur is implemented by chrisbanes/haze (Apache-2.0): real blur on Android 12+, degrading
// to a semi-transparent gradient scrim below that. MicMask is released under GPL-3.0.
package com.taocrypt.micmask.ui2.chrome

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.taocrypt.micmask.tr
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronBackward
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max

private val BandOverhang = 10.dp
private val BandBlurRadius = 28.dp
private val BackButtonSize = 44.dp

/** Opacity curve for the band overhang: 0.9 × (1 − smootherstep(t)), 17 steps */
private val BandStops = List(17) { it / 16f }
private val BandOpacities = BandStops.map { t -> 0.90f * (1f - t * t * t * (t * (t * 6f - 15f) + 10f)) }

private fun bandFadeBrush(color: Color): Brush =
    Brush.verticalGradient(*BandStops.zip(BandOpacities).map { (s, a) -> s to color.copy(alpha = color.alpha * a) }.toTypedArray())

private fun bandScrimBrush(color: Color): Brush = Brush.verticalGradient(
    0f to color.copy(alpha = 0.56f), 0.25f to color.copy(alpha = 0.48f), 0.5f to color.copy(alpha = 0.34f),
    0.75f to color.copy(alpha = 0.16f), 0.9f to color.copy(alpha = 0.05f), 1f to Color.Transparent,
)

/**
 * Blurred top bar.
 * @param hazeState The page content's hazeSource state (null = no blur, gradient scrim only)
 * @param large true uses the Miuix large title (home's four tabs), false uses the small title (sub-pages)
 * @param contentScrolled Whether content has scrolled under the bar; with the large title the band also follows collapse progress
 * @param onBack When non-null, shows the circular glass back button in the top-left corner
 */
@Composable
fun ChromeTopBar(
    title: String,
    hazeState: HazeState?,
    scrollBehavior: ScrollBehavior?,
    large: Boolean,
    contentScrolled: () -> Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    val surface = MiuixTheme.colorScheme.surface
    val scrolled by remember(contentScrolled) { derivedStateOf { contentScrolled() } }
    val fade by animateFloatAsState(if (scrolled) 1f else 0f, tween(ChromeMotion.BAND_FADE_MS, easing = LinearEasing), label = "topBand")
    val band: () -> Float = if (large && scrollBehavior != null) {
        { max(scrollBehavior.state.collapsedFraction.coerceIn(0f, 1f), fade) }
    } else {
        { fade }
    }
    val fadeBrush = remember(surface) { bandFadeBrush(surface) }
    val scrimBrush = remember(surface) { bandScrimBrush(surface) }
    val nav: @Composable () -> Unit = {
        if (onBack != null) ChromeBackButton(onBack, hazeState, Modifier.padding(start = 12.dp))
    }
    Layout(
        modifier = modifier,
        content = {
            Box(
                Modifier
                    .graphicsLayer { alpha = band() }
                    .then(
                        if (hazeState != null) Modifier.hazeEffect(hazeState) {
                            backgroundColor = surface
                            blurRadius = BandBlurRadius
                            noiseFactor = 0f
                            progressive = HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f)
                            fallbackTint = HazeTint(fadeBrush)
                        } else Modifier.background(fadeBrush)
                    )
                    .drawWithContent {
                        drawContent()
                        if (hazeState != null) drawRect(scrimBrush)
                    },
            )
            Box {
                if (large) TopAppBar(title = title, color = Color.Transparent, scrollBehavior = scrollBehavior, navigationIcon = nav)
                else SmallTopAppBar(title = title, color = Color.Transparent, scrollBehavior = scrollBehavior, navigationIcon = nav)
            }
        },
    ) { measurables, constraints ->
        val fg = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val w = constraints.constrainWidth(fg.width)
        val h = constraints.constrainHeight(fg.height)
        val bandH = h + BandOverhang.roundToPx()
        val bg = measurables[0].measure(Constraints.fixed(w, bandH))
        layout(w, h) {
            bg.placeRelative(0, 0)
            fg.placeRelative(0, 0)
        }
    }
}

/** Colors of the soft-glass surface (shared by bottom bar, sidebar, back button, and dropdown popup) */
internal object SoftGlass {
    @Composable fun isDark(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f

    /** Semi-transparent background tint laid over the blur */
    @Composable fun tint(): Color = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = if (isDark()) 0.58f else 0.66f)

    /** Solid background color when there is no real blur (below Android 12) */
    @Composable fun fallback(): Color = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.97f)

    /** Soft-glass stroke around the edge: bright at top, dark at bottom */
    @Composable fun stroke(): Brush = if (isDark())
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.05f)))
    else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.95f), Color.White.copy(alpha = 0.40f)))

    val ShadowAmbient = Color.Black.copy(alpha = 0.10f)
    val ShadowSpot = Color.Black.copy(alpha = 0.16f)
}

/** Circular glass back button (44dp capsule + soft-glass stroke + spring press), referencing the top-left of NetPilot sub-pages */
@Composable
fun ChromeBackButton(onClick: () -> Unit, hazeState: HazeState?, modifier: Modifier = Modifier) {
    val surface = MiuixTheme.colorScheme.surface
    val tint = SoftGlass.tint()
    val fallback = SoftGlass.fallback()
    val stroke = SoftGlass.stroke()
    val src = remember { MutableInteractionSource() }
    Box(
        modifier
            .springPress()
            .size(BackButtonSize)
            .shadow(6.dp, CircleShape, clip = false, ambientColor = SoftGlass.ShadowAmbient, spotColor = SoftGlass.ShadowSpot)
            .clip(CircleShape)
            .then(
                if (hazeState != null) Modifier.hazeEffect(hazeState) {
                    backgroundColor = surface
                    blurRadius = 16.dp
                    tints = listOf(HazeTint(tint))
                    fallbackTint = HazeTint(fallback)
                } else Modifier.background(fallback)
            )
            .border(0.8.dp, stroke, CircleShape)
            .clickable(src, indication = null, role = Role.Button, onClickLabel = tr("Back"), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(MiuixIcons.ChevronBackward, tr("Back"), tint = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.size(26.dp).graphicsLayer { translationX = -1.dp.toPx() })
    }
}


/**
 * Height taken by the top bar when sub-page content extends below the blurred top bar (0 = content starts below
 * the top bar, the old layout). Pages that support "content scrolling under the top bar" place a [ChromeTopSpacer]
 * at the top of their scrolling column.
 */
val LocalChromeTopInset = compositionLocalOf { 0.dp }

@Composable
fun ChromeTopSpacer() {
    val h = LocalChromeTopInset.current
    if (h > 0.dp) Spacer(Modifier.height(h))
}
