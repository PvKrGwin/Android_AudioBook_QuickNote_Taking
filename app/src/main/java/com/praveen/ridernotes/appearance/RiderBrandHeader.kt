package com.praveen.ridernotes.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A finite, decorative signature driven by the launch clock; this owns no animation loop. */
@Composable
internal fun RiderBrandHeader(progress: State<Float>, modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onBackground
    val smoke = if (ink.luminance() > .5f) Color(0xFFE9D9AF) else Color(0xFF6D8882)
    BoxWithConstraints(modifier) {
        val titleWidthPx = constraints.maxWidth
        val titleSize = if (maxWidth < 156.dp) 20.sp else 22.sp
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth()) {
                Canvas(Modifier.matchParentSize().clipToBounds()) {
                    val p = progress.value.coerceIn(0f, 1f)
                    if (p < 1f) drawTitleSmoke(p, smoke)
                }
                ScooterReactiveTitle(
                    progress = progress,
                    availableWidthPx = titleWidthPx,
                    fontSize = titleSize,
                    ink = ink
                )
            }
            Canvas(Modifier.fillMaxWidth().height(ScooterLaneHeight).clipToBounds()) {
                val p = progress.value.coerceIn(0f, 1f)
                val gold = Color(0xFFCBAB62)
                drawLine(
                    brush = Brush.horizontalGradient(listOf(
                        gold.copy(alpha = .04f), gold.copy(alpha = .38f), gold.copy(alpha = .02f)
                    )),
                    start = Offset(0f, size.height * .79f),
                    end = Offset(size.width * .88f, size.height * .79f),
                    strokeWidth = .65.dp.toPx(),
                    cap = StrokeCap.Round
                )
                if (p > ScooterTravelStart && p < ScooterTravelEnd) {
                    val travel = scooterTravel(p)
                    val unit = size.height / 26f
                    val x = scooterLeftX(p, size.width, unit)
                    val fade = brandInterval(p, .045f, .11f) *
                        (1f - brandInterval(p, .74f, .84f))
                    drawLaneMotes(p, smoke, unit)
                    drawSignatureScooter(
                        left = x,
                        top = unit * (.5f + .35f * sin(travel * PI.toFloat() * 6f)),
                        unit = unit,
                        wheelAngle = travel * PI.toFloat() * 7f,
                        opacity = fade
                    )
                }
            }
            Text(
                text = "Designed by Praveen Kumar V",
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * One real Text node keeps the title's shaping, spacing and accessibility identity together.
 * Only this small scope reads progress during composition; the surrounding header does not.
 */
@Composable
private fun ScooterReactiveTitle(
    progress: State<Float>,
    availableWidthPx: Int,
    fontSize: TextUnit,
    ink: Color
) {
    val density = LocalDensity.current
    val style = LocalTextStyle.current.copy(color = ink, fontSize = fontSize, fontWeight = FontWeight.Bold)
    val textMeasurer = rememberTextMeasurer()
    val widthPx = availableWidthPx.coerceAtLeast(1)
    // Match the lane's rounded pixel height; the text measurer separately follows font scaling.
    val scooterUnit = with(density) { ScooterLaneHeight.roundToPx() / 26f }
    val arrivals = remember(textMeasurer, style, widthPx, scooterUnit) {
        val layout = textMeasurer.measure(
            text = AnnotatedString(BrandTitle),
            style = style,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints.fixedWidth(widthPx)
        )
        val visibleEnd = layout.getLineEnd(0, visibleEnd = true).coerceAtMost(BrandTitle.length)
        FloatArray(BrandTitle.length) { index ->
            if (index >= visibleEnd || BrandTitle[index].isWhitespace()) {
                Float.NaN
            } else {
                // This is the measured letter center, never an index-based spacing estimate.
                val centerX = layout.getBoundingBox(index).center.x
                scooterProgressAtX(centerX, widthPx.toFloat(), scooterUnit)
            }
        }
    }
    val p = progress.value.coerceIn(0f, 1f)
    val title = buildAnnotatedString {
        append(BrandTitle)
        arrivals.forEachIndexed { index, arrival ->
            val skew = letterSkew(p, arrival)
            if (skew != 0f) {
                addStyle(
                    SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 1f, skewX = skew)),
                    start = index,
                    end = index + 1
                )
            }
        }
    }
    Text(
        text = title,
        style = style,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                // The glint is masked to the letters, keeping surrounding UI untouched.
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                val glint = brandInterval(progress.value, .62f, .96f)
                if (glint > 0f && glint < 1f) {
                    val x = size.width * (-.25f + 1.5f * glint)
                    val halfWidth = 18.dp.toPx()
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFFFFE6A3).copy(alpha = .8f),
                                Color(0xFFD5A64A).copy(alpha = .65f),
                                Color.Transparent
                            ),
                            start = Offset(x - halfWidth, size.height),
                            end = Offset(x + halfWidth, 0f)
                        ),
                        blendMode = BlendMode.SrcAtop
                    )
                }
            }
    )
}

/** A quick approximately nine-degree lean, a small rebound, then the original upright glyph. */
private fun letterSkew(progress: Float, arrival: Float): Float {
    if (!arrival.isFinite() || progress <= arrival || progress >= arrival + .15f || progress >= 1f) return 0f
    val local = (progress - arrival) / .15f
    return when {
        local < .24f -> -.16f * brandEase(local / .24f)
        local < .68f -> -.16f + .195f * brandEase((local - .24f) / .44f)
        else -> .035f * (1f - brandEase((local - .68f) / .32f))
    }
}

/** Solve the same forward travel used to draw the scooter; no manually staggered letter timings. */
private fun scooterProgressAtX(letterCenterX: Float, width: Float, unit: Float): Float {
    var before = ScooterTravelStart
    var after = ScooterTravelEnd
    repeat(16) {
        val candidate = (before + after) * .5f
        if (scooterFrontX(candidate, width, unit) < letterCenterX) before = candidate else after = candidate
    }
    return (before + after) * .5f
}

private fun scooterTravel(progress: Float): Float =
    brandEase(brandInterval(progress, ScooterTravelStart, ScooterTravelEnd))

private fun scooterLeftX(progress: Float, width: Float, unit: Float): Float =
    -46f * unit + (width + 54f * unit) * scooterTravel(progress)

// The forward tyre's outer edge is x=35+5.2 in the scooter's own coordinate system.
private fun scooterFrontX(progress: Float, width: Float, unit: Float): Float =
    scooterLeftX(progress, width, unit) + 40.2f * unit

private const val BrandTitle = "Rider Notes"
private val ScooterLaneHeight = 20.dp
private const val ScooterTravelStart = .045f
private const val ScooterTravelEnd = .84f

private fun DrawScope.drawTitleSmoke(progress: Float, color: Color) {
    val scooterUnit = ScooterLaneHeight.roundToPx() / 26f
    repeat(14) { index ->
        val birth = .10f + index * .038f
        val age = (progress - birth) / .27f
        if (age <= 0f || age >= 1f) return@repeat
        val drift = sin((index * .9f + age * 2f).toDouble()).toFloat() * 3.dp.toPx()
        val center = Offset(
            scooterLeftX(birth, size.width, scooterUnit) + 3f * scooterUnit - age * 9.dp.toPx() + drift,
            size.height + 5.dp.toPx() - age * (size.height + 15.dp.toPx())
        )
        val radius = (2.5f + age * 7f).dp.toPx()
        val alpha = sin(age * PI.toFloat()) * .24f
        drawCircle(
            brush = Brush.radialGradient(
                listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * .25f), Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        // A few restrained gold flecks follow the softer plume.
        if (index % 3 == 0) {
            drawCircle(
                Color(0xFFE6BD67).copy(alpha = alpha * 1.6f),
                radius = .6.dp.toPx(),
                center = center + Offset(radius * .6f, -radius * .5f)
            )
        }
    }
}

private fun DrawScope.drawLaneMotes(progress: Float, color: Color, unit: Float) {
    repeat(9) { index ->
        val birth = .12f + index * .057f
        val age = (progress - birth) / .19f
        if (age <= 0f || age >= 1f) return@repeat
        val center = Offset(
            scooterLeftX(birth, size.width, unit) + 3f * unit - age * 12f * unit,
            size.height * .55f - age * 6f * unit
        )
        val radius = (1.4f + age * 4f) * unit
        drawCircle(
            brush = Brush.radialGradient(
                listOf(color.copy(alpha = (1f - age) * .30f), Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
    }
}

/** A small side-profile motor scooter, drawn in a 44 by 25 unit coordinate system. */
internal fun DrawScope.drawSignatureScooter(
    left: Float,
    top: Float,
    unit: Float,
    wheelAngle: Float,
    opacity: Float
) {
    val gold = Color(0xFFE6BE68).copy(alpha = opacity)
    val chrome = Color(0xFFFFEDB6).copy(alpha = opacity)
    val tyre = Color(0xFF163638).copy(alpha = opacity)
    withTransform({
        translate(left, top)
        scale(unit, unit, pivot = Offset.Zero)
    }) {
        drawOval(
            Color(0xFF244441).copy(alpha = opacity * .12f),
            topLeft = Offset(2f, 22f), size = Size(39f, 2f)
        )
        listOf(Offset(9f, 18f), Offset(35f, 18f)).forEach { center ->
            drawCircle(tyre, radius = 5.2f, center = center)
            drawCircle(gold, radius = 3.8f, center = center, style = Stroke(.9f))
            drawCircle(chrome, radius = 1.2f, center = center)
            val spoke = Offset(cos(wheelAngle) * 2.6f, sin(wheelAngle) * 2.6f)
            drawLine(gold.copy(alpha = opacity * .75f), center - spoke, center + spoke, .7f)
        }
        val body = Path().apply {
            moveTo(2.5f, 14f)
            cubicTo(2.5f, 9.5f, 8f, 8.5f, 14.5f, 8.5f)
            cubicTo(19.5f, 8.5f, 20.5f, 12f, 21.5f, 15.3f)
            lineTo(29.5f, 15.3f)
            lineTo(27.5f, 8.5f)
            quadraticTo(27f, 6f, 29.5f, 5.5f)
            quadraticTo(33.5f, 6f, 36f, 13f)
            lineTo(38f, 15.7f)
            lineTo(33f, 16.8f)
            lineTo(29.5f, 18f)
            lineTo(18.5f, 18f)
            quadraticTo(15.5f, 12.5f, 9f, 12.5f)
            quadraticTo(5.5f, 12.5f, 3f, 15f)
            close()
        }
        drawPath(
            body,
            Brush.linearGradient(
                listOf(Color(0xFF48B8A7).copy(alpha = opacity), Color(0xFF075F60).copy(alpha = opacity)),
                start = Offset(10f, 7f), end = Offset(18f, 19f)
            )
        )
        drawPath(body, gold.copy(alpha = opacity * .85f), style = Stroke(.75f))
        drawLine(gold, Offset(19.5f, 17.5f), Offset(29f, 17.5f), 1.2f, StrokeCap.Round)
        drawLine(chrome.copy(alpha = opacity * .8f), Offset(6f, 11f), Offset(14f, 10.6f), .8f, StrokeCap.Round)
        drawLine(tyre, Offset(10f, 7.3f), Offset(22f, 7.3f), 3f, StrokeCap.Round)
        drawLine(gold, Offset(14f, 8f), Offset(14f, 9.5f), 1.2f, StrokeCap.Round)
        drawLine(gold, Offset(29.2f, 6f), Offset(29.5f, 3f), 1.2f, StrokeCap.Round)
        drawLine(tyre, Offset(26.5f, 2.9f), Offset(33f, 2.9f), 1.8f, StrokeCap.Round)
        drawLine(gold, Offset(30.8f, 2.8f), Offset(32.4f, .7f), .7f, StrokeCap.Round)
        drawOval(tyre, topLeft = Offset(31.3f, -.2f), size = Size(3.2f, 1.8f))
        drawCircle(gold, radius = 2.4f, center = Offset(33.9f, 6.7f))
        drawCircle(chrome, radius = 1.6f, center = Offset(34.4f, 6.5f))
        drawCircle(Color.White.copy(alpha = opacity * .9f), radius = .65f, center = Offset(34.9f, 6f))
        drawLine(Color(0xFFFFB375).copy(alpha = opacity), Offset(3f, 12.5f), Offset(3.5f, 14f), 1.2f, StrokeCap.Round)
    }
}

private fun brandInterval(value: Float, start: Float, end: Float): Float =
    ((value - start) / (end - start)).coerceIn(0f, 1f)

private fun brandEase(value: Float): Float = value * value * (3f - 2f * value)
