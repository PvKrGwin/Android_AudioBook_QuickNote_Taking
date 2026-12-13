package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View

/** Native dialog buttons/rows keep their original click action and accessibility behavior. */
internal fun emitNativeViewStars(view: View) {
    // Decoration must never prevent a dialog action, even if it is already detaching.
    runCatching {
        if (!ValueAnimator.areAnimatorsEnabled() || !view.isAttachedToWindow ||
            !view.isShown || view.width <= 0 || view.height <= 0) return@runCatching

        val rootVisible = Rect()
        if (!view.getGlobalVisibleRect(rootVisible)) return@runCatching
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        val viewBounds = RectF(left, top, left + view.width, top + view.height)
        val rootLocation = IntArray(2)
        view.rootView.getLocationInWindow(rootLocation)
        val visibleBounds = RectF(rootVisible).apply {
            // Android's global visible rectangle uses root-view coordinates.
            // Convert it into the same window space as the control's border.
            offset(rootLocation[0].toFloat(), rootLocation[1].toFloat())
        }
        if (!visibleBounds.intersect(viewBounds) || visibleBounds.isEmpty) return@runCatching

        val borderBounds = RectF(viewBounds)
        var radius = minOf(view.width, view.height) * .5f
        val outline = Outline()
        val outlineBounds = Rect()
        view.outlineProvider?.getOutline(view, outline)
        if (outline.getRect(outlineBounds) && !outlineBounds.isEmpty && outline.radius >= 0f) {
            borderBounds.set(outlineBounds)
            borderBounds.offset(left, top)
            radius = outline.radius
        } else {
            radius = minOf(radius, 12f * view.resources.displayMetrics.density)
        }
        val border = Path().apply {
            addRoundRect(borderBounds, radius, radius, Path.Direction.CW)
        }
        ButtonStarBurst.emit(view, border, visibleBounds)
    }
}
