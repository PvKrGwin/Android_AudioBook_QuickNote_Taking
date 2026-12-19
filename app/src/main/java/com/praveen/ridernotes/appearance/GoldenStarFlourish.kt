package com.praveen.ridernotes.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * A finite, decorative flourish driven by the caller's 5.2-second entrance clock.
 * Three upward traces fork into nine branches. The seed and 48 possible star locations
 * are fixed for this entrance, so no frame-to-frame random flashing or persistent work.
 * Reduced motion and whether this entrance has already played are owned by the caller.
 */
@Composable
internal fun GoldenStarFlourish(progress: State<Float>, modifier: Modifier = Modifier) {
    val finished by remember(progress) { derivedStateOf { progress.value >= 1f } }
    if (finished) return
    val pattern = remember { createGoldenPattern(Random(Random.nextLong())) }
    val fourPointStar = remember { goldenStarShape(4, .20f) }
    val fivePointStar = remember { goldenStarShape(5, .43f) }
    // Keep shader geometry fixed. Only the transform and opacity change for each glow.
    val starGlow = remember { goldenGlow(Color(0xFFFFCE6B)) }
    val trailGlow = remember { goldenGlow(Color(0xFFFFCF78)) }

    // Prepare the overlay with the first layout. Stars invalidate their own layer
    // without re-recording the underlying screen or adding a canvas mid-entrance.
    Canvas(modifier.fillMaxSize().graphicsLayer { }) {
        val t = progress.value
        if (t < .36f || t >= 1f || size.width <= 0f || size.height <= 0f) return@Canvas
        val reveal = goldenPhase(t, .36f, .80f)
        val fade = 1f - goldenSmoothPhase(t, .80f, 1f)
        val entrance = goldenSmoothPhase(t, .36f, .40f)
        val visibility = fade * entrance
        if (visibility <= 0f) return@Canvas

        pattern.trails.forEach { trail ->
            drawGoldenTrail(trail, reveal, visibility)
            val first = goldenLevel(trail.points.first())
            val last = goldenLevel(trail.points.last())
            if (reveal in first..last) {
                val tip = goldenPointAt(trail.points, (reveal - first) / (last - first))
                val position = Offset(tip.x * size.width, tip.y * size.height)
                // A quiet warm hue travels with the head; no screen-wide opaque flash.
                if (trail.main) {
                    drawGoldenGlow(trailGlow, position, 42.dp.toPx(), .065f * visibility)
                }
                drawGoldenStar(
                    position, if (trail.main) 3.8.dp.toPx() else 2.7.dp.toPx(),
                    visibility * if (trail.main) .85f else .65f,
                    fourPointStar, starGlow, rotation = trail.starRotation
                )
            }
        }

        pattern.stars.forEach { star ->
            val age = (reveal - star.level) / .20f
            if (age <= 0f || age >= 1f) return@forEach
            // Each star opens once, drifts upward, then dissolves. No rapid twinkle loop.
            val glow = sin(age * PI).toFloat().coerceAtLeast(0f) * visibility
            val position = Offset(
                (star.position.x + star.driftX * age) * size.width,
                (star.position.y - .035f * age) * size.height
            )
            drawGoldenStar(
                position, star.radiusDp.dp.toPx() * (.65f + .35f * glow),
                glow * star.brightness,
                if (star.fivePoint) fivePointStar else fourPointStar, starGlow,
                rotation = star.rotation + 12f * age
            )
        }
    }
}

private data class GoldenTrail(
    val points: List<Offset>,
    val main: Boolean,
    val starRotation: Float
)

private data class GoldenStar(
    val position: Offset,
    val level: Float,
    val radiusDp: Float,
    val brightness: Float,
    val rotation: Float,
    val driftX: Float,
    val fivePoint: Boolean
)

private data class GoldenPattern(val trails: List<GoldenTrail>, val stars: List<GoldenStar>)

private fun createGoldenPattern(random: Random): GoldenPattern {
    val trails = ArrayList<GoldenTrail>(12)
    repeat(3) { trunkIndex ->
        val startX = .18f + trunkIndex * .32f + random.between(-.045f, .045f)
        val endX = (.24f + trunkIndex * .26f + random.between(-.12f, .12f)).coerceIn(.08f, .92f)
        val swayPhase = random.between(0f, (PI * 2).toFloat())
        val trunk = List(19) { index ->
            val fraction = index / 18f
            val sway = sin(fraction * PI).toFloat() *
                sin(fraction * PI * 2 + swayPhase).toFloat() * .075f
            val jitter = if (index == 0 || index == 18) 0f else random.between(-.031f, .031f)
            Offset(
                (startX + (endX - startX) * fraction + sway + jitter).coerceIn(.025f, .975f),
                1.04f - 1.10f * fraction
            )
        }
        trails += GoldenTrail(trunk, main = true, starRotation = random.between(-20f, 20f))

        repeat(3) { forkIndex ->
            val originFraction = .23f + .22f * forkIndex + random.between(-.025f, .025f)
            // Share the precise point on the parent. Revealing by height makes the fork
            // start only when its parent tip reaches that junction.
            val origin = goldenPointAt(trunk, originFraction)
            val direction = if ((trunkIndex + forkIndex) % 2 == 0) -1f else 1f
            val end = Offset(
                (origin.x + direction * random.between(.13f, .26f)).coerceIn(.025f, .975f),
                max(-.06f, origin.y - random.between(.30f, .49f))
            )
            val branch = List(9) { index ->
                val fraction = index / 8f
                val jitter = if (index == 0 || index == 8) 0f else random.between(-.023f, .023f)
                Offset(
                    (origin.x + (end.x - origin.x) * fraction + jitter).coerceIn(.025f, .975f),
                    origin.y + (end.y - origin.y) * fraction
                )
            }
            trails += GoldenTrail(branch, main = false, starRotation = random.between(-35f, 35f))
        }
    }
    val stars = trails.flatMap { trail ->
        List(3) { index ->
            val position = goldenPointAt(trail.points, .19f + .28f * index + random.between(-.07f, .07f))
            GoldenStar(
                position = position,
                level = goldenLevel(position),
                radiusDp = random.between(1.7f, if (trail.main) 3.5f else 2.8f),
                brightness = random.between(.48f, .82f),
                rotation = random.between(-35f, 35f),
                driftX = random.between(-.014f, .014f),
                fivePoint = random.nextInt(3) == 0
            )
        }
    }
    return GoldenPattern(trails, stars)
}

private fun DrawScope.drawGoldenTrail(trail: GoldenTrail, reveal: Float, visibility: Float) {
    val strength = visibility * if (trail.main) 1f else .67f
    val width = if (trail.main) 1f else .72f
    for (index in 0 until trail.points.lastIndex) {
        val a = trail.points[index]
        val b = trail.points[index + 1]
        val startLevel = goldenLevel(a)
        val endLevel = goldenLevel(b)
        if (reveal <= startLevel) break
        val reached = ((reveal - startLevel) / (endLevel - startLevel)).coerceIn(0f, 1f)
        val end = a + (b - a) * reached
        val age = reveal - (startLevel + (endLevel - startLevel) * reached * .5f)
        val tail = (1f - age / .30f).coerceIn(0f, 1f)
        if (tail <= 0f) continue
        val alpha = strength * tail * tail
        val from = Offset(a.x * size.width, a.y * size.height)
        val to = Offset(end.x * size.width, end.y * size.height)
        // Amber gives definition on light themes; a pale gold core stays visible on dark.
        drawLine(Color(0xFFFFC45B).copy(alpha = .055f * alpha), from, to,
            strokeWidth = (7f * width).dp.toPx(), cap = StrokeCap.Round)
        drawLine(Color(0xFFD59B2C).copy(alpha = .43f * alpha), from, to,
            strokeWidth = (1.3f * width).dp.toPx(), cap = StrokeCap.Round)
        drawLine(Color(0xFFFFE9AC).copy(alpha = .70f * alpha), from, to,
            strokeWidth = (.55f * width).dp.toPx(), cap = StrokeCap.Round)
    }
}

private fun goldenGlow(color: Color) =
    Brush.radialGradient(listOf(color, Color.Transparent), center = Offset.Zero, radius = 1f)

private fun DrawScope.drawGoldenGlow(brush: Brush, center: Offset, radius: Float, alpha: Float) {
    withTransform({
        translate(center.x, center.y)
        scale(radius, radius, pivot = Offset.Zero)
    }) {
        drawCircle(brush = brush, radius = 1f, center = Offset.Zero, alpha = alpha)
    }
}

private fun DrawScope.drawGoldenStar(
    center: Offset,
    radius: Float,
    alpha: Float,
    shape: Path,
    glow: Brush,
    rotation: Float
) {
    if (alpha <= 0f || radius <= 0f) return
    drawGoldenGlow(glow, center, radius * 4f, .19f * alpha)
    withTransform({
        translate(center.x, center.y)
        rotate(rotation, pivot = Offset.Zero)
        scale(radius * 1.16f, radius * 1.16f, pivot = Offset.Zero)
    }) {
        drawPath(shape, Color(0xFFBB831B).copy(alpha = .45f * alpha))
    }
    withTransform({
        translate(center.x, center.y)
        rotate(rotation, pivot = Offset.Zero)
        scale(radius, radius, pivot = Offset.Zero)
    }) {
        drawPath(shape, Color(0xFFFFDF8B).copy(alpha = alpha))
    }
    drawCircle(Color(0xFFFFF8DF).copy(alpha = .9f * alpha), radius * .18f, center)
}

private fun goldenStarShape(points: Int, innerRadius: Float): Path = Path().apply {
    repeat(points * 2) { index ->
        val angle = -PI / 2 + index * PI / points
        val radius = if (index % 2 == 0) 1f else innerRadius
        val x = cos(angle).toFloat() * radius
        val y = sin(angle).toFloat() * radius
        if (index == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun goldenPointAt(points: List<Offset>, fraction: Float): Offset {
    val position = fraction.coerceIn(0f, 1f) * points.lastIndex
    val index = position.toInt().coerceAtMost(points.lastIndex - 1)
    return points[index] + (points[index + 1] - points[index]) * (position - index)
}

private fun goldenLevel(point: Offset): Float = (1.04f - point.y) / 1.10f

private fun goldenPhase(t: Float, start: Float, end: Float): Float =
    ((t - start) / (end - start)).coerceIn(0f, 1f)

private fun goldenSmoothPhase(t: Float, start: Float, end: Float): Float {
    val value = goldenPhase(t, start, end)
    return value * value * (3f - 2f * value)
}

private fun Random.between(start: Float, end: Float): Float = start + nextFloat() * (end - start)
