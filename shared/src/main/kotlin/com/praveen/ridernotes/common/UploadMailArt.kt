package com.praveen.ridernotes.common

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// Original vector artwork. The origin of the pillar box is its slot. All
// contours and metallic gradients are shared between deliveries and frames.
private data class Part(val brush: Brush, val path: Path)
private fun part(brush: Brush, path: String) = Part(brush, PathParser().parsePathString(path).toPath())
private fun paint(rgb: Long) = SolidColor(Color(rgb))
private fun metal(radius: Float, vararg colors: Long) =
    Brush.horizontalGradient(colors.map { Color(it) }, -radius, radius)

private val ruby = metal(37f, 0xFF690F29, 0xFFDE293A, 0xFFFF6550, 0xFFEE3643, 0xFFB91434, 0xFF650E2A)
private val gold = metal(40f, 0xFF995021, 0xFFFFCB60, 0xFFFFFFC7, 0xFFFFC352, 0xFFBF6822, 0xFFFFE188)
private val navy = metal(40f, 0xFF071929, 0xFF335062, 0xFF16364A, 0xFF071425)
private val rim = paint(0xFFFFDD82)
private val ivory = paint(0xFFFFF8D8)
private val port = paint(0xFF59152A)
private val ink = paint(0xFF091728)
private val postbox = listOf(
    // Turned pedestal and enamel drum
    part(navy, "M-34 51 H34 V62 Q34 67 41 70 V78 Q0 87 -41 78 V70 Q-34 67 -34 62 Z"),
    part(gold, "M-41 70 Q0 77 41 70 V73 Q0 80 -41 73 Z"),
    part(ruby, "M-35 -24 H35 V56 Q0 64 -35 56 Z"),
    part(port, "M-35 -22 H35 V-12 Q0 -17 -35 -12 Z"),
    part(gold, "M-37 52 Q0 60 37 52 V57 Q0 65 -37 57 Z"),
    part(rim, "M-35 47 Q0 54 35 47 V48 Q0 55 -35 48 Z"),
    part(paint(0x49FFFFFF), "M-29 12 H-26 V44 L-29 43 Z"),
    // Domed crown, finial, and bead edging
    part(gold, "M-6 -44 V-49 Q-14 -59 0 -64 Q14 -59 6 -49 V-44 Z"),
    part(ivory, "M-4 -57 L0 -61 L-1 -56 L-6 -53 Z"),
    part(ruby, "M-40 -27 Q-37 -45 -8 -48 Q0 -50 8 -48 Q37 -45 40 -27 Z"),
    part(paint(0x75FFF2BA), "M-32 -31 Q-24 -44 -5 -44 Q-22 -39 -23 -32 Z"),
    part(port, "M-42 -24 H42 L37 -16 Q0 -20 -37 -16 Z"),
    part(gold, "M-42 -31 Q0 -36 42 -31 Q48 -27 43 -23 Q0 -27 -43 -23 Q-48 -27 -42 -31 Z"),
    part(ivory, "M-37 -30 Q-14 -34 17 -31 Q-14 -32 -37 -29 Z"),
    // Inset letter opening
    part(port, "M-29 -10 H29 Q33 -10 32 -5 V7 Q32 12 27 12 H-27 Q-32 12 -32 7 V-5 Q-32 -10 -29 -10 Z"),
    part(gold, "M-28 -9 H28 Q31 -9 31 -6 V6 Q31 9 28 9 H-28 Q-31 9 -31 6 V-6 Q-31 -9 -28 -9 Z"),
    part(ink, "M-26 -5 H26 Q28 -5 28 -3 V3 Q28 5 26 5 H-26 Q-28 5 -28 3 V-3 Q-28 -5 -26 -5 Z"),
    part(ivory, "M-27 5 H27 L23 6 H-23 Z"),
    // Winged brass medallion
    part(gold, "M-25 23 L-10 26 V36 L-19 35 L-21 32 H-15 L-22 30 Z M25 23 L10 26 V36 L19 35 L21 32 H15 L22 30 Z"),
    part(gold, "M0 16 C19 16 19 44 0 44 C-19 44 -19 16 0 16 Z"),
    part(navy, "M0 19 C15 19 15 41 0 41 C-15 41 -15 19 0 19 Z")
)

private val stationery = listOf(
    part(paint(0x55210E23), "M-23 -12 H23 V15 Q23 18 20 18 H-20 Q-23 18 -23 15 Z"),
    part(paint(0xFFC17A33), "M-24 -13 Q-24 -16 -21 -16 H21 Q24 -16 24 -13 V13 Q24 16 21 16 H-21 Q-24 16 -24 13 Z"),
    part(paint(0xFFFFD88A), "M-23 -13 H23 V14 H-23 Z"),
    part(paint(0xFFFFF1C9), "M-23 13 L-2 -2 H2 L23 13 L22 15 H-22 Z"),
    part(paint(0xFFEBAD5D), "M-23 -13 H23 L23 -10 L2 6 H-2 L-23 -10 Z"),
    part(ivory, "M-23 -13 L-22 -15 H22 L23 -13 L2 3 Q0 5 -2 3 Z"),
    part(paint(0xFFAC2233), "M0 -3 C7 -3 7 7 0 7 C-7 7 -7 -3 0 -3 Z"),
    part(paint(0xFFF54B40), "M0 -3 C5 -3 5 4 0 4 C-5 4 -5 -3 0 -3 Z"),
    part(rim, "M0 -2 L1 0 L3 1 L1 2 L0 4 L-1 2 L-3 1 L-1 0 Z")
)
private val glint = part(ivory, "M0 -1 Q.1 -.13 .72 0 Q.1 .13 0 1 Q-.1 .13 -.72 0 Q-.1 -.13 0 -1 Z")
private val amber = Brush.radialGradient(listOf(Color(0xFFFFF4A8), Color(0xBFFFAD28),
    Color(0x00FF9000)), center = Offset.Zero, radius = 1f)

private fun DrawScope.at(point: Offset, x: Float, y: Float, angle: Float = 0f, body: DrawScope.() -> Unit) {
    if (x <= .001f || y <= .001f) return
    withTransform({
        translate(point.x, point.y)
        if (angle != 0f) rotate(angle, Offset.Zero)
        scale(x, y, Offset.Zero)
    }, body)
}

private fun DrawScope.glow(p: Offset, radius: Float, alpha: Float) = at(p, radius, radius) {
    drawCircle(amber, 1f, Offset.Zero, alpha = alpha.coerceIn(0f, 1f))
}

private fun DrawScope.twinkle(p: Offset, radius: Float, alpha: Float) {
    glow(p, radius * 2f, .52f * alpha)
    at(p, radius, radius) { drawPath(glint.path, glint.brush, alpha.coerceIn(0f, 1f)) }
}

private fun DrawScope.stars(p: Offset, u: Float, age: Float, count: Int) {
    if (age <= 0f || age >= 1f) return
    val bright = sin(PI * age).toFloat()
    repeat(count) { i ->
        val angle = i * 2.4 + .32
        val reach = u * (1f - (1f - age) * (1f - age)) * (34 + i % 4 * 12)
        val pos = p + Offset(cos(angle).toFloat() * reach, sin(angle).toFloat() * reach - age * 10f * u)
        twinkle(pos, (3f + i % 3 * 2f) * u * bright, bright)
    }
}

private fun DrawScope.drawPillarBox(route: UploadMailRoute, time: Float) {
    val pop = mailPhase(time, 0f, 450f) - 1f
    val exit = mailSmooth(mailPhase(time, 1_940f, MailDurationMs.toFloat()))
    val scale = (1f + 2.4f * pop * pop * pop + 1.4f * pop * pop) * (1f - exit)
    val u = route.unit * scale
    if (u <= .001f) return
    var bounce = 0f
    repeat(3) { i ->
        val age = mailPhase(time, letterStartMs(i) + LetterTravelMs - 50f, letterStartMs(i) + LetterTravelMs + 160f)
        bounce += sin(age * PI * 2).toFloat() * (1f - age)
    }
    val center = route.slot + Offset(0f, (1f - scale) * 55f * route.unit)
    glow(center, 95f * u, .28f * (1f - exit))
    at(center, u * (1f + .048f * bounce), u * (1f - .06f * bounce)) {
        drawOval(Color(0x55091029), Offset(-46f, 74f), Size(92f, 12f))
        postbox.forEach { drawPath(it.path, it.brush) }
        val confirm = mailSmooth(mailPhase(time, 1_555f, 1_790f))
        at(Offset(0f, 30f), .31f * (1f - confirm), .31f * (1f - confirm)) {
            stationery.forEach { drawPath(it.path, it.brush) }
        }
        at(Offset(0f, 30f), confirm, confirm) {
            drawCircle(Color(0xFF02725F), 10.8f, Offset.Zero)
            drawLine(Color.White, Offset(-5.4f, 0f), Offset(-1.5f, 4f), 2.5f, StrokeCap.Round)
            drawLine(Color.White, Offset(-1.5f, 4f), Offset(5.8f, -4f), 2.5f, StrokeCap.Round)
        }
        twinkle(Offset(-27f, -30f), 7f, .84f)
        twinkle(Offset(29f, 54f), 4.5f, .84f)
    }
}

private fun DrawScope.drawFlyingLetter(route: UploadMailRoute, time: Float, i: Int) {
    val t = (time - letterStartMs(i)) / LetterTravelMs
    if (t <= 0f || t >= 1.28f) return
    val u = route.unit
    // Sample the actual flight curve so the luminous tail follows each turn.
    for (j in 1..16) {
        val earlier = t - j * .014f
        if (earlier <= 0f || earlier >= 1f) continue
        val strength = 1f - j / 17f
        val point = route.letter(earlier, i)
        val next = route.letter((earlier + .014f).coerceAtMost(1f), i)
        drawLine(Color(0xFFFFB433), point, next, u * 7f * strength, StrokeCap.Round, alpha = .3f * strength)
        drawLine(Color(0xFFFFF7BB), point, next, u * 2.1f * strength, StrokeCap.Round, alpha = .96f * strength)
        if (j % 4 == 0) twinkle(point + Offset(if (j % 8 == 0) 7f else -9f, 3f) * u,
            (2f + 3f * strength) * u, strength)
    }
    if (t >= 1f) return
    val p = route.letter(t, i)
    val appear = mailSmooth(mailPhase(t, 0f, .17f))
    val enter = mailSmooth(mailPhase(t, .81f, 1f))
    val turn = if (route.slot.x > route.start.x) 1f else -1f
    val tilt = (-20f + 40f * mailSmooth(mailPhase(t, .07f, .59f)) + 4f * (i - 1)) * turn
    val size = u * (.42f + .58f * appear) * (1f - .38f * enter)
    glow(p, u * (32f + enter * 12f), .36f + .54f * enter)
    at(p, size, size * (1f - .92f * enter), tilt * (1f - enter)) {
        stationery.forEach { drawPath(it.path, it.brush, 1f - enter * enter) }
    }
}

internal fun DrawScope.drawUploadMail(route: UploadMailRoute, time: Float) {
    if (time <= 0f || time >= MailDurationMs) return
    drawPillarBox(route, time)
    repeat(3) { i ->
        drawFlyingLetter(route, time, i)
        val start = letterStartMs(i).toFloat()
        val entry = start + LetterTravelMs
        glow(route.start, 24f * route.unit, .76f * sin(PI * mailPhase(time, start, start + 310f)).toFloat())
        val flash = sin(PI * mailPhase(time, entry - 105f, entry + 155f)).toFloat()
        if (flash > 0f) glow(route.slot, 49f * route.unit, .95f * flash)
        stars(route.slot, route.unit, mailPhase(time, entry - 35f, entry + 328f), if (i == 2) 12 else 6)
    }
    val finish = mailPhase(time, 1_905f, MailDurationMs.toFloat())
    if (finish > 0f) {
        val p = route.slot + Offset(0f, 24f * route.unit)
        val bright = sin(PI * finish).toFloat()
        glow(p, 55f * route.unit, bright * .8f)
        drawCircle(Color(0xFFFFDC7C), (15f + 48f * finish) * route.unit, p, .64f * bright,
            style = Stroke(1.6f * route.unit))
        stars(p, route.unit, finish, 13)
    }
}
