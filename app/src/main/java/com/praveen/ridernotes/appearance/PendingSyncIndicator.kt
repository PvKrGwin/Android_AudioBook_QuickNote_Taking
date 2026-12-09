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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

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
            orbit.animateTo(1f, tween(durationMillis = 3_600, easing = LinearEasing))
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
                val opacity = minOf(progress * 6f, (1f - progress) * 5f, 1f)
                val angle = -90f + 360f * progress
                val topLeft = center - Offset(radius, radius)
                val bounds = Size(radius * 2f, radius * 2f)
                drawArc(gold.copy(alpha = .35f * opacity), angle - 58f, 58f, useCenter = false,
                    topLeft = topLeft, size = bounds, style = Stroke(1.05.dp.toPx(), cap = StrokeCap.Round))
                drawArc(yellow.copy(alpha = .94f * opacity), angle - 23f, 23f, useCenter = false,
                    topLeft = topLeft, size = bounds, style = Stroke(1.35.dp.toPx(), cap = StrokeCap.Round))

                repeat(3) { index ->
                    val radians = Math.toRadians((angle - index * 36f).toDouble())
                    val distance = radius + 2.15.dp.toPx()
                    val sparkle = center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * distance
                    val extent = (1.14f - .24f * index).dp.toPx()
                    val color = yellow.copy(alpha = opacity * (.9f - .19f * index))
                    val horizontal = Offset(extent, 0f)
                    val vertical = Offset(0f, extent)
                    val width = .55.dp.toPx()
                    drawLine(color, sparkle - horizontal, sparkle + horizontal, width, StrokeCap.Round)
                    drawLine(color, sparkle - vertical, sparkle + vertical, width, StrokeCap.Round)
                }
            }
        }
        Text("›", fontSize = 20.sp)
    }
}
