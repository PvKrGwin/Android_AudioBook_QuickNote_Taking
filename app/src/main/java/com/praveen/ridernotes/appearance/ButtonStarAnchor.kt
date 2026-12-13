package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.praveen.ridernotes.common.ButtonClickEffect

/** Geometry only: the existing button still owns gestures, semantics and the accepted click. */
@Composable
internal fun rememberButtonStarEffect(shape: Shape): ButtonClickEffect {
    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val anchor = remember(view) { ButtonStarAnchor(view, shape, density, direction) }
    SideEffect {
        anchor.shape = shape
        anchor.density = density
        anchor.direction = direction
    }
    DisposableEffect(anchor) {
        // A burst already emitted owns its snapshot and can finish across navigation.
        onDispose { anchor.coordinates = null }
    }
    return remember(anchor) {
        ButtonClickEffect(
            modifier = Modifier.onGloballyPositioned { anchor.coordinates = it },
            emit = { runCatching { anchor.emit() }; Unit }
        )
    }
}

private class ButtonStarAnchor(
    private val view: View,
    var shape: Shape,
    var density: Density,
    var direction: LayoutDirection
) {
    var coordinates: LayoutCoordinates? = null

    fun emit() {
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow || !view.isShown) return
        val layout = coordinates?.takeIf { it.isAttached } ?: return
        val width = layout.size.width.toFloat()
        val height = layout.size.height.toFloat()
        if (width <= 0f || height <= 0f) return
        // Read the current transform at activation, including press scale and scrolling.
        val points = listOf(Offset.Zero, Offset(width, 0f), Offset(width, height), Offset(0f, height))
            .map(layout::localToWindow)
        if (points.any { !it.x.isFinite() || !it.y.isFinite() }) return
        val transformed = FloatArray(8) { index ->
            if (index % 2 == 0) points[index / 2].x else points[index / 2].y
        }
        val transform = Matrix()
        if (!transform.setPolyToPoly(floatArrayOf(0f, 0f, width, 0f, width, height, 0f, height),
                0, transformed, 0, 4)) return
        val border = shape.createOutline(Size(width, height), direction, density).androidBorder()
        border.transform(transform)
        val visible = layout.boundsInWindow()
        if (visible.isEmpty || !visible.left.isFinite() || !visible.top.isFinite() ||
            !visible.right.isFinite() || !visible.bottom.isFinite()) return
        ButtonStarBurst.emit(view, border,
            RectF(visible.left, visible.top, visible.right, visible.bottom))
    }
}

private fun Outline.androidBorder(): Path = when (this) {
    is Outline.Rectangle -> Path().apply {
        addRect(rect.left, rect.top, rect.right, rect.bottom, Path.Direction.CW)
    }
    is Outline.Rounded -> Path().apply {
        val r = roundRect
        addRoundRect(RectF(r.left, r.top, r.right, r.bottom), floatArrayOf(
            r.topLeftCornerRadius.x, r.topLeftCornerRadius.y,
            r.topRightCornerRadius.x, r.topRightCornerRadius.y,
            r.bottomRightCornerRadius.x, r.bottomRightCornerRadius.y,
            r.bottomLeftCornerRadius.x, r.bottomLeftCornerRadius.y
        ), Path.Direction.CW)
    }
    is Outline.Generic -> Path(path.asAndroidPath())
}
