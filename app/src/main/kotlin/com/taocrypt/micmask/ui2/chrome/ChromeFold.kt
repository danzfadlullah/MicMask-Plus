// MicMask shared expand/collapse components: content uses AnimatedVisibility (expands downward + fades in /
// collapses upward + fades out, spring), the arrow rotates 0→180°, and containers whose height changes use
// animateContentSize. When the system "remove animations" setting is on (animation duration scale = 0), content
// is shown/hidden directly without a transition. Power saving mode does not affect this.
// Original MicMask code, GPL-3.0.
package com.taocrypt.micmask.ui2.chrome

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon

object FoldMotion {
    /** Height: lightly damped spring (no overshoot rebound), settles in ~250–300 ms */
    val size: FiniteAnimationSpec<IntSize> = spring(dampingRatio = 0.92f, stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntSize(1, 1))
    val fadeIn: FiniteAnimationSpec<Float> = tween(220, delayMillis = 40)
    val fadeOut: FiniteAnimationSpec<Float> = tween(150)
    val rotate: FiniteAnimationSpec<Float> = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)
}

/** Collapsible content: expands downward / collapses upward when [visible] changes */
@Composable
fun FoldContent(visible: Boolean, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (rememberAnimationsOff()) {
        if (visible) Column(modifier, content = content)
        return
    }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(FoldMotion.size, expandFrom = Alignment.Top) + fadeIn(FoldMotion.fadeIn),
        exit = shrinkVertically(FoldMotion.size, shrinkTowards = Alignment.Top) + fadeOut(FoldMotion.fadeOut),
    ) { Column(content = content) }
}

/** Expand arrow: points down when collapsed, rotates to point up when expanded (0→180°) */
@Composable
fun FoldArrow(open: Boolean, tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp, contentDescription: String? = null) {
    val off = rememberAnimationsOff()
    val target = if (open) 180f else 0f
    val rot by animateFloatAsState(target, if (off) tween(0) else FoldMotion.rotate, label = "foldArrow")
    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription, tint = tint,
        modifier = modifier.size(size).graphicsLayer { rotationZ = rot })
}

/** Container whose height changes with expanded content: smoothly animates height (skipped when animations are removed) */
@Composable
fun Modifier.foldContentSize(): Modifier =
    if (rememberAnimationsOff()) this else this.animateContentSize(FoldMotion.size)
