// MicMask page-swipe yielding: home horizontal paging (HorizontalPager) does not grab horizontal drags inside the
// system back-gesture areas at the left/right screen edges, letting the system back gesture win. Approach follows
// katiusu/MiuixExample (Unlicense) ui/util/PagerSwipeOverride.kt and miuix PagerGestureUtils' "decide gesture
// ownership in the Initial pass", implemented as original MicMask code (GPL-3.0): when the down point falls inside
// the left / right zones of WindowInsets.systemGestures, predominantly horizontal movement in this gesture is
// consumed in the Initial pass, and the Pager's drag detection gives up on seeing the consumed event;
// predominantly vertical movement (list scrolling) and taps are unaffected. With three-button navigation the
// system gesture area width is 0, and this modifier does nothing.
package com.taocrypt.micmask.ui2.chrome

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlin.math.abs

/** Applied to the full-screen container wrapping HorizontalPager (coordinates match the screen) */
@Composable
fun Modifier.yieldEdgeToSystemBack(enabled: Boolean = true): Modifier {
    if (!enabled) return this
    val density = LocalDensity.current
    val ld = LocalLayoutDirection.current
    val g = WindowInsets.systemGestures
    val left = g.getLeft(density, ld)
    val right = g.getRight(density, ld)
    if (left <= 0 && right <= 0) return this
    return this.pointerInput(left, right) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val x = down.position.x
            val inEdge = (left > 0 && x < left) || (right > 0 && x > size.width - right)
            if (!inEdge) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            var acc = Offset.Zero
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!c.pressed) break
                acc += c.positionChange()
                val ax = abs(acc.x)
                val ay = abs(acc.y)
                if (ay > slop && ay >= ax) break          // Vertical scrolling: stop intervening
                if (ax > slop * 0.5f && ax > ay) c.consume()  // Predominantly horizontal: yield to the system back gesture, Pager does not change page
            }
        }
    }
}
