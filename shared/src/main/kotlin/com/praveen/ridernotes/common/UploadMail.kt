package com.praveen.ridernotes.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.sin

internal const val MailDurationMs = 2_350
internal const val LetterTravelMs = 1_040
internal fun letterStartMs(index: Int) = 80 + 235 * index
internal fun mailPhase(time: Float, begin: Float, end: Float) = ((time - begin) / (end - begin)).coerceIn(0f, 1f)
internal fun mailSmooth(t: Float) = t * t * (3f - 2f * t)

/** One non-persisted request per actual publish. Merely measuring a green button
 * (including after a rotation or cloud check) can never start the animation. */
internal class UploadMailState {
    var request by mutableStateOf<Any?>(null)
        private set
    var origin by mutableStateOf<Rect?>(null)
        private set
    var otherButton by mutableStateOf<Rect?>(null)
        private set

    fun show() { request = Any() }
    fun cancel() { request = null }
    fun finish(token: Any) { if (request === token) cancel() }
    fun measure(bounds: Rect?, secondary: Boolean) {
        if (secondary) otherButton = bounds else origin = bounds
    }
}

// The Android decoration can occupy a different application sub-window. Use
// screen pixels for both measurements, including clipping by scrolling parents.
private fun LayoutCoordinates.visibleOnScreen(): Rect? {
    val screen = positionOnScreen()
    if (!screen.isSpecified) return null
    return boundsInRoot().takeUnless { it.isEmpty }?.translate(screen - positionInRoot())
}

@Composable
internal fun Modifier.uploadMailOrigin(
    state: UploadMailState, green: Boolean, secondary: Boolean = false
): Modifier {
    if (!green) return this
    DisposableEffect(state, secondary) {
        onDispose {
            state.measure(null, secondary)
            if (!secondary) state.cancel()
        }
    }
    return onGloballyPositioned { state.measure(it.visibleOnScreen(), secondary) }
}

internal data class UploadMailRoute(
    val start: Offset, val slot: Offset, val unit: Float, val bend: Float
) {
    /** Three offset arcs share the same origin and converge at the mail slot. */
    fun letter(t: Float, index: Int): Offset {
        val arc = sin(PI * t).toFloat()
        val lane = (index - 1) * unit
        val x = start.x + (slot.x - start.x) * mailSmooth(t) -
            arc * (bend * (1.18f - .54f * t) + 13f * lane)
        val y = start.y + (slot.y - start.y) * (t + .092f * sin(2 * PI * t).toFloat()) + arc * 9f * lane
        return Offset(x, y)
    }
}

/** All input rectangles and the result are in layer-local pixels. Prefer the
 * lower edge. Use the top edge in a short landscape or keyboard-sized window. */
internal fun uploadMailRoute(
    width: Float, height: Float, density: Float, button: Rect, other: Rect? = null
): UploadMailRoute? {
    if (width <= 0f || height <= 0f || density <= 0f || button.isEmpty) return null
    val visible = button.intersect(Rect(0f, 0f, width, height))
    if (visible.isEmpty || visible.width < 18f * density) return null
    val below = (other?.top?.takeIf { it >= visible.bottom }?.coerceAtMost(height) ?: height) - visible.bottom
    val above = visible.top - (other?.bottom?.takeIf { it <= visible.top }?.coerceAtLeast(0f) ?: 0f)
    val down = below >= 180f * density || below >= above
    val space = if (down) below else above
    val unit = minOf(density, width / 238f, space / 204f)
    if (unit < .4f * density) return null
    val start = Offset(visible.center.x, if (down) visible.bottom else visible.top)
    val sign = if (start.x <= width * .54f) 1f else -1f
    val endX = (start.x + sign * minOf(width * .32f, 205f * unit))
        .coerceIn(65f * unit, width - 65f * unit)
    val travel = minOf(space - 108f * unit, 236f * unit)
    val slot = Offset(endX, start.y + if (down) travel else -travel)
    val room = if (sign > 0) start.x else width - start.x
    val bend = minOf(101f * unit, (room - 31f * unit).coerceAtLeast(0f))
    return UploadMailRoute(start, slot, unit, sign * bend)
}

@Composable
internal fun UploadMailOverlay(state: UploadMailState, modifier: Modifier = Modifier) {
    val request = state.request ?: return
    val clock = remember(request) { Animatable(0f) }
    var layer by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current.density
    var flight by remember(request) { mutableStateOf<UploadMailRoute?>(null) }
    LaunchedEffect(request) {
        try {
            // A worker can signal success just before the new label has been laid out.
            // Lock in one trajectory. Scrolling the second control into view should
            // update its protected rectangle, never relocate the postbox mid-flight.
            flight = withTimeoutOrNull(450L) {
                snapshotFlow {
                    val frame = layer ?: return@snapshotFlow null
                    val button = state.origin ?: return@snapshotFlow null
                    uploadMailRoute(frame.width, frame.height, density, button.translate(-frame.topLeft),
                        state.otherButton?.translate(-frame.topLeft))
                }.filterNotNull().first()
            } ?: return@LaunchedEffect
            clock.animateTo(1f, tween(MailDurationMs, easing = LinearEasing))
        } finally {
            state.finish(request)
        }
    }
    Canvas(modifier.onGloballyPositioned { layer = it.visibleOnScreen() }.graphicsLayer { }) {
        val route = flight ?: return@Canvas
        val frame = layer ?: return@Canvas
        val a = state.origin?.translate(-frame.topLeft)?.inflate(1f) ?: return@Canvas
        val b = state.otherButton?.translate(-frame.topLeft)?.inflate(1f)
        // Even a tilted envelope, shadow or particle can never cover either green control.
        clipRect(a.left, a.top, a.right, a.bottom, ClipOp.Difference) {
            if (b == null) drawUploadMail(route, clock.value * MailDurationMs)
            else clipRect(b.left, b.top, b.right, b.bottom, ClipOp.Difference) {
                drawUploadMail(route, clock.value * MailDurationMs)
            }
        }
    }
}
