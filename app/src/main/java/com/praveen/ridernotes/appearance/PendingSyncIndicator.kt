package com.praveen.ridernotes.appearance

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

private val sparkleOrbit = tween<Float>(durationMillis = 3_600, easing = LinearEasing)

@Composable
internal fun PendingSyncIndicator(episodeIds: Set<String>) {
    val orbit = remember { Animatable(1f) }
    val previousEpisodes = remember { mutableSetOf<String>() }
    LaunchedEffect(episodeIds) {
        val hasNewEpisode = episodeIds.any { it !in previousEpisodes }
        previousEpisodes.retainAll(episodeIds)
        previousEpisodes.addAll(episodeIds)
        if (hasNewEpisode && ValueAnimator.areAnimatorsEnabled()) {
            orbit.snapTo(0f)
            orbit.animateTo(1f, sparkleOrbit)
        } else {
            orbit.snapTo(1f)
        }
    }

    val gold = adaptiveStatusColor(Color(0xFF9C6F0D), Color(0xFFFFD16C))
    val yellow = adaptiveStatusColor(Color(0xFFB38722), Color(0xFFFFE89F))
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val radius = 8.dp.toPx()
            drawCircle(gold.copy(alpha = .44f), radius = radius, style = Stroke(.85.dp.toPx()))

            val progress = orbit.value
            if (progress in 0f..<1f) {
                val opacity = sparkleOpacity(progress)
                val angle = -90f + 360f * progress
                val topLeft = center - Offset(radius, radius)
                val bounds = Size(radius * 2f, radius * 2f)
                drawArc(gold.copy(alpha = .35f * opacity), angle - 58f, 58f, useCenter = false,
                    topLeft = topLeft, size = bounds, style = Stroke(1.05.dp.toPx(), cap = StrokeCap.Round))
                drawArc(yellow.copy(alpha = .94f * opacity), angle - 23f, 23f, useCenter = false,
                    topLeft = topLeft, size = bounds, style = Stroke(1.35.dp.toPx(), cap = StrokeCap.Round))

                drawSparkles(yellow, opacity) { index ->
                    val radians = Math.toRadians((angle - index * 36f).toDouble())
                    val distance = radius + 2.15.dp.toPx()
                    center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * distance
                }
            }
        }
        Text("›", fontSize = 20.sp)
    }
}

internal enum class SyncSparkleStyle(val ring: Color, val highlight: Color) {
    PENDING(Color(0xFFFF7288), Color(0xFFFFB8C2)),
    COMPLETE(Color(0xFF68EF88), Color(0xFFC2FFD0))
}

@Composable
internal fun Modifier.syncNowSparkles(style: SyncSparkleStyle?): Modifier {
    if (style == null) return this
    val orbit = remember(style) { Animatable(1f) }
    LaunchedEffect(style) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            orbit.snapTo(0f)
            orbit.animateTo(1f, sparkleOrbit)
        }
    }
    return drawWithCache {
        val inset = 4.5.dp.toPx()
        if (size.minDimension <= 2 * inset) return@drawWithCache onDrawWithContent { drawContent() }
        val rect = Rect(inset, inset, size.width - inset, size.height - inset)
        val outline = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(rect.minDimension / 2f))) }
        val measure = PathMeasure().apply { setPath(outline, forceClosed = true) }
        val perimeter = measure.length
        val trail = Path()
        val ringStroke = Stroke(.85.dp.toPx())
        val trailStroke = Stroke(1.05.dp.toPx(), cap = StrokeCap.Round)
        val highlightStroke = Stroke(1.35.dp.toPx(), cap = StrokeCap.Round)

        fun DrawScope.drawTrail(end: Float, fraction: Float, color: Color, stroke: Stroke) {
            trail.reset()
            val start = end - perimeter * fraction
            if (start < 0f) measure.getSegment(perimeter + start, perimeter, trail, startWithMoveTo = true)
            measure.getSegment(start.coerceAtLeast(0f), end, trail, startWithMoveTo = true)
            drawPath(trail, color, style = stroke)
        }

        onDrawWithContent {
            drawContent()
            drawPath(outline, style.ring.copy(alpha = .44f), style = ringStroke)
            val progress = orbit.value
            if (progress in 0f..<1f) {
                val opacity = sparkleOpacity(progress)
                val distance = progress * perimeter
                drawTrail(distance, .16f, style.ring.copy(alpha = .55f * opacity), trailStroke)
                drawTrail(distance, .064f, style.highlight.copy(alpha = .94f * opacity), highlightStroke)
                drawSparkles(style.highlight, opacity) { index ->
                    val position = (progress - index * .035f + 1f) % 1f
                    measure.getPosition(position * perimeter)
                }
            }
        }
    }
}

private fun sparkleOpacity(progress: Float): Float =
    minOf(progress * 6f, (1f - progress) * 5f, 1f)

private fun DrawScope.drawSparkles(tint: Color, opacity: Float, positionAt: (Int) -> Offset) {
    val width = .55.dp.toPx()
    repeat(3) { index ->
        val sparkle = positionAt(index)
        val extent = (1.14f - .24f * index).dp.toPx()
        val color = tint.copy(alpha = opacity * (.9f - .19f * index))
        val horizontal = Offset(extent, 0f)
        val vertical = Offset(0f, extent)
        drawLine(color, sparkle - horizontal, sparkle + horizontal, width, StrokeCap.Round)
        drawLine(color, sparkle - vertical, sparkle + vertical, width, StrokeCap.Round)
    }
}
