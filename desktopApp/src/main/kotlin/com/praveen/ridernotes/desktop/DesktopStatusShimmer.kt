package com.praveen.ridernotes.desktop

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.desktopStatusShimmer(
    episodes: Set<String>,
    tint: Color,
    cornerRadius: Dp
): Modifier {
    if (!LocalDesktopMotionFeedback.current) return this
    val progress = remember { Animatable(1f) }
    val seen = remember { mutableSetOf<String>() }
    LaunchedEffect(episodes) {
        val hasNewEpisode = episodes.any { it !in seen }
        seen.retainAll(episodes)
        seen.addAll(episodes)
        if (hasNewEpisode) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(durationMillis = 1_350, easing = LinearEasing))
        } else {
            progress.snapTo(1f)
        }
    }

    return drawWithCache {
        val inset = 2.5.dp.toPx()
        if (size.minDimension <= 2 * inset) return@drawWithCache onDrawWithContent { drawContent() }
        val bounds = Rect(inset, inset, size.width - inset, size.height - inset)
        val radius = CornerRadius(minOf(bounds.minDimension / 2f, cornerRadius.toPx()))
        val outline = Path().apply { addRoundRect(RoundRect(bounds, radius)) }
        val measure = PathMeasure().apply { setPath(outline, forceClosed = true) }
        val trail = Path()
        val length = measure.length
        val stroke = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)

        onDrawWithContent {
            drawContent()
            val fraction = progress.value
            if (fraction < 1f && length > 0f) {
                val opacity = minOf(1f, fraction * 6f, (1f - fraction) * 5f)
                val end = fraction * length
                val start = end - length * .09f
                trail.reset()
                if (start < 0f) measure.getSegment(length + start, length, trail, startWithMoveTo = true)
                measure.getSegment(start.coerceAtLeast(0f), end, trail, startWithMoveTo = true)
                drawPath(trail, tint.copy(alpha = .8f * opacity), style = stroke)
                for (spark in 1..2) {
                    val distance = (end - spark * .029f * length + length) % length
                    val center = measure.getPosition(distance)
                    if (center != Offset.Unspecified) {
                        drawCircle(tint.copy(alpha = opacity), radius = (1.7f - .35f * spark).dp.toPx(), center = center)
                    }
                }
            }
        }
    }
}
