// MicMask continuous-curvature rounded corners ("Settings → Appearance → Shape → Continuous-curvature rounded corners").
// Approach follows katiusu/MiuixExample (Unlicense) ui/theme/SquircleShape.kt; paths use the miuix-squircle bundled
// with Miuix 0.9.4 (compose-miuix-ui/miuix, Apache-2.0, Copyright 2026 compose-miuix-ui contributors)
// Path.addSquircleRect (G2 continuous-curvature corners, with a cubic Bézier transition at 1.1× the radius in the
// corner region), implemented purely with paths and available on all Android versions. The MicMask parts are
// released under GPL-3.0.
package com.taocrypt.micmask.ui2.chrome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import top.yukonga.miuix.kmp.squircle.addSquircleRect

/** Whether "continuous-curvature rounded corners" is enabled in Appearance (Miuix components are separately controlled by LocalSquircleEnabled; both are provided together in V2App) */
val LocalChromeSquircle = staticCompositionLocalOf { true }

/** Rounded rectangle with the same radius on all four corners: [smooth] = true for continuous curvature (superellipse / G2), false for ordinary circular arcs */
class ChromeSquircleShape(private val radius: Dp, private val smooth: Boolean = true) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (size.width <= 0f || size.height <= 0f) return Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
        val r = with(density) { radius.toPx() }.coerceIn(0f, size.minDimension / 2f)
        if (!smooth || r <= 0f) return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r, r)))
        val p = Path()
        p.addSquircleRect(size.width, size.height, r)
        return Outline.Generic(p)
    }

    override fun equals(other: Any?): Boolean = other is ChromeSquircleShape && other.radius == radius && other.smooth == smooth
    override fun hashCode(): Int = radius.hashCode() * 31 + smooth.hashCode()
}

/** Picks a shape from Appearance settings: superellipse when continuous-curvature corners are on, ordinary rounded corners otherwise */
@Composable
fun chromeShape(radius: Dp): Shape {
    val smooth = LocalChromeSquircle.current
    return remember(radius, smooth) { ChromeSquircleShape(radius, smooth) }
}
