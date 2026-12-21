// Spring animations and press feedback shared by the MicMask UI shell (top bar / bottom bar / sidebar / dropdown popup).
// The spring parameters (damping + response time → stiffness conversion, and the values for each scenario) and the
// press-scale formula are adapted from compose-miuix-ui/miuix 0.9.5 miuix-glass (GlassMotion.kt / GlassPress.kt)
// and miuix-ui (MiuixEasing.kt), Copyright 2026 compose-miuix-ui contributors, Apache License 2.0 (full text in
// notices/Apache-2.0.txt). Design reference: katiusu/NetPilot (Apache-2.0). MicMask is released under GPL-3.0.
package com.taocrypt.micmask.ui2.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min

/** Springs used by the UI shell (damping ratio, response time in seconds; stiffness = (2π / response)²) */
object ChromeMotion {
    fun <T> springOf(damping: Float, response: Float, visibilityThreshold: T? = null): SpringSpec<T> {
        val k = (2.0 * PI / response).let { it * it }.toFloat()
        return spring(dampingRatio = damping, stiffness = k, visibilityThreshold = visibilityThreshold)
    }

    /** Bottom bar / sidebar indicator: fast leading edge, slow trailing edge; the capsule is stretched then pulled back while moving */
    fun <T> indicatorLead(): SpringSpec<T> = springOf(0.7f, 0.4f)
    fun <T> indicatorTrail(): SpringSpec<T> = springOf(0.75f, 0.5f)
    fun <T> edge(leading: Boolean): SpringSpec<T> = if (leading) indicatorLead() else indicatorTrail()

    /** Press / release */
    fun <T> pressDown(): SpringSpec<T> = springOf(0.99f, 0.15f)
    fun <T> pressUp(): SpringSpec<T> = springOf(0.99f, 0.3f)

    /** Dropdown popup: size and center each follow a different-speed spring, so the expansion traces an arc */
    fun arcBounds(entering: Boolean): SpringSpec<Float> = if (entering) springOf(0.8f, 0.35f) else springOf(0.8f, 0.22f)
    fun arcPosition(entering: Boolean): SpringSpec<Float> = if (entering) springOf(0.8f, 0.22f) else springOf(0.8f, 0.35f)

    /** Top bar bottom band appear / disappear */
    const val BAND_FADE_MS = 120

    /** Press scale: fixed inset [PRESS_INSET_DP]; small controls shrink more, but no less than [PRESS_SCALE_MIN]; large areas (cards) no less than [PRESS_SCALE_MIN_LARGE] */
    const val PRESS_INSET_DP = 10f
    const val PRESS_SCALE_MIN = 0.9f
    const val PRESS_SCALE_MIN_LARGE = 0.975f
    const val LARGE_SIDE_DP = 96f

    fun pressScale(shorterSidePx: Float, density: Float): Float {
        if (shorterSidePx <= 0f) return 1f
        val floor = if (shorterSidePx / density >= LARGE_SIDE_DP) PRESS_SCALE_MIN_LARGE else PRESS_SCALE_MIN
        return max((shorterSidePx - PRESS_INSET_DP * density) / shorterSidePx, floor)
    }
}

/**
 * Button press feedback: springs smaller on press, rebounds on release, with a slight dark overlay (replacing
 * Miuix's default color-only feedback). Provided as LocalIndication to the whole UI tree: Miuix's Button /
 * TextButton / clickable Card / Surface read LocalIndication by default. Only drawing changes (no layout), so it
 * does not affect the click area or layout.
 */
class SpringPressIndication(private val overlay: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Instance(interactionSource, overlay)
    override fun hashCode(): Int = overlay.hashCode()
    override fun equals(other: Any?): Boolean = other is SpringPressIndication && other.overlay == overlay

    private class Instance(private val source: InteractionSource, private val overlay: Color) : Modifier.Node(), DrawModifierNode {
        private val scale = Animatable(1f)
        private val alpha = Animatable(0f)
        private var target = 1f
        private var job: Job? = null
        private var lastShorter = 0f

        override fun onAttach() {
            coroutineScope.launch {
                val presses = mutableListOf<PressInteraction.Press>()
                source.interactions.collect { i ->
                    when (i) {
                        is PressInteraction.Press -> presses.add(i)
                        is PressInteraction.Release -> presses.remove(i.press)
                        is PressInteraction.Cancel -> presses.remove(i.press)
                    }
                    animate(presses.isNotEmpty())
                }
            }
        }

        private fun animate(pressed: Boolean) {
            val t = if (pressed) ChromeMotion.pressScale(lastShorter, requireDensity().density) else 1f
            if (t == target && pressed == (alpha.targetValue > 0f)) return
            target = t
            job?.cancel()
            job = coroutineScope.launch {
                launch { alpha.animateTo(if (pressed) 1f else 0f, if (pressed) ChromeMotion.pressDown() else ChromeMotion.pressUp()) }
                scale.animateTo(t, if (pressed) ChromeMotion.pressDown() else ChromeMotion.pressUp())
            }
            invalidateDraw()
        }

        override fun ContentDrawScope.draw() {
            lastShorter = min(size.width, size.height)
            val s = scale.value
            val a = alpha.value
            if (s == 1f && a == 0f) { drawContent(); return }
            scale(s) {
                this@draw.drawContent()
                if (a > 0f) drawRect(overlay.copy(alpha = overlay.alpha * a))
            }
        }
    }
}

/**
 * Adds spring press scaling to custom-drawn clickable elements (back button, bottom bar / sidebar items, popup
 * options). Only observes gestures without consuming them, so clicks still fire alongside clickable.
 */
fun Modifier.springPress(enabled: Boolean = true, minScale: Float = 0.9f): Modifier = if (!enabled) this else composed {
    var pressed by remember { mutableStateOf(false) }
    val s by animateFloatAsState(if (pressed) minScale else 1f,
        if (pressed) ChromeMotion.pressDown() else ChromeMotion.pressUp(), label = "springPress")
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                pressed = true
                waitForUpOrCancellation(pass = PointerEventPass.Initial)
                pressed = false
            }
        }
        .graphicsLayer { scaleX = s; scaleY = s }
}

@Composable
internal fun rememberSpringPressIndication(overlay: Color): SpringPressIndication = remember(overlay) { SpringPressIndication(overlay) }
