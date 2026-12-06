package com.praveen.ridernotes.appearance

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.*
import kotlin.random.Random

private fun starBrush(tint: Color): Brush = Brush.radialGradient(
    0f to lerp(tint, Color.White, .96f), .16f to lerp(tint, Color.White, .84f),
    .27f to lerp(tint, Color.White, .42f).copy(alpha = .85f), .40f to tint.copy(alpha = .43f),
    .62f to tint.copy(alpha = .16f), .80f to tint.copy(alpha = .05f), 1f to tint.copy(alpha = 0f),
    center = Offset.Zero, radius = 1f)

private fun DrawScope.drawGlow(at: Offset, radius: Float, brush: Brush, intensity: Float) {
    // Scaling a unit gradient lets a whole star field share two smooth radial shaders.
    withTransform({
        translate(at.x, at.y)
        scale(radius, radius, pivot = Offset.Zero)
    }) {
        drawCircle(brush, 1f, Offset.Zero, alpha = intensity)
    }
}

private fun DrawScope.drawRingedPlanet(center: Offset, r: Float, accent: Color, highlight: Color, base: Color) {
    val rim = lerp(accent, Color.White, .73f)
    val ringLight = lerp(highlight, Color.White, .47f)
    val atmosphere = r * 1.27f
    drawCircle(Brush.radialGradient(
        .74f to accent.copy(alpha = .60f), .80f to accent.copy(alpha = .46f),
        .89f to accent.copy(alpha = .16f), 1f to accent.copy(alpha = 0f),
        center = center, radius = atmosphere), atmosphere, center)

    fun rings(startAngle: Float) {
        rotate(-24f, center) {
            for (i in 0 until 8) {
                val rx = r * (1.27f + i * .095f)
                val ry = r * (.22f + i * .024f)
                val top = center - Offset(rx, ry)
                val bounds = Size(2f * rx, 2f * ry)
                val light = if (i % 3 == 0) rim else ringLight
                drawArc(light.copy(alpha = .18f), startAngle, 180f, false, top, bounds,
                    style = Stroke(r * .041f))
                drawArc(light.copy(alpha = .90f), startAngle, 180f, false, top, bounds,
                    style = Stroke(max(.8f, r * (if (i % 3 == 0) .012f else .007f))))
            }
        }
    }
    rings(180f)
    drawCircle(Brush.radialGradient(
        0f to lerp(highlight, Color.White, .32f), .50f to accent, .82f to lerp(base, accent, .43f),
        1f to base, center = center - Offset(r * .38f, r * .42f), radius = r * 1.64f), r, center)
    drawCircle(accent.copy(alpha = .51f), r, center, style = Stroke(r * .030f))
    drawCircle(rim, r, center, style = Stroke(max(.85f, r * .009f)))
    rings(0f)

    val moon = center - Offset(r * 1.35f, r * .94f)
    val moonRadius = r * .15f
    drawCircle(Brush.radialGradient(
        0f to highlight, .57f to accent.copy(alpha = .55f), 1f to accent.copy(alpha = 0f),
        center = moon, radius = moonRadius * 1.67f), moonRadius * 1.67f, moon)
    drawCircle(Brush.radialGradient(listOf(highlight, accent, base),
        center = moon - Offset(moonRadius * .35f, moonRadius * .39f), radius = moonRadius * 1.48f),
        moonRadius, moon)
    drawCircle(rim, moonRadius, moon, style = Stroke(max(.75f, moonRadius * .083f)))
}

private fun DrawScope.drawSolarCorona(center: Offset, r: Float) {
    val gold = Color(0xFFFFCC20)
    val lemon = Color(0xFFFFEC44)
    val hot = Color(0xFFFFF7AE)
    val outer = r * 1.78f
    // A radial field sets the brightness at every azimuth. Fine streamers add texture to it.
    drawCircle(Brush.radialGradient(
        0f to hot, .56f to lemon, .63f to lemon.copy(alpha = .88f),
        .72f to gold.copy(alpha = .58f), .85f to gold.copy(alpha = .24f),
        1f to gold.copy(alpha = 0f), center = center, radius = outer), outer, center)
    val filaments = Path()
    fun polar(angle: Float, distance: Float) = center + Offset(cos(angle), sin(angle)) * distance
    for (i in 0 until 96) {
        val angle = 2f * PI.toFloat() * i / 96f
        val reach = 1.42f + .09f * sin(11f * angle) + .055f * cos(19f * angle)
        val bend = .022f * sin(7f * angle)
        val start = polar(angle - .018f, r * .985f)
        val middle = polar(angle + bend, r * 1.22f)
        val tip = polar(angle + bend * 2f, r * reach)
        val end = polar(angle + .018f, r * .985f)
        filaments.moveTo(start.x, start.y)
        filaments.quadraticBezierTo(middle.x, middle.y, tip.x, tip.y)
        filaments.quadraticBezierTo(middle.x, middle.y, end.x, end.y)
        filaments.close()
    }
    drawPath(filaments, Brush.radialGradient(
        .54f to hot.copy(alpha = .82f), .70f to lemon.copy(alpha = .50f),
        .91f to gold.copy(alpha = 0f), center = center, radius = outer))
    drawCircle(Brush.radialGradient(
        0f to hot, .50f to Color(0xFFFFE46A), .84f to gold, 1f to Color(0xFFFFA821),
        center = center, radius = r), r, center)
    val grains = Random(7907)
    repeat(160) {
        val p = polar(2f * PI.toFloat() * grains.nextFloat(), r * .97f * sqrt(grains.nextFloat()))
        drawCircle(hot.copy(alpha = .13f + .14f * grains.nextFloat()),
            r * (.005f + .010f * grains.nextFloat()), p)
    }
    drawCircle(lemon.copy(alpha = .70f), r, center, style = Stroke(r * .046f))
    drawCircle(hot, r, center, style = Stroke(max(.9f, r * .014f)))
}

internal fun DrawScope.paintTheme(theme: ArtTheme) {
    val w = size.width
    val h = size.height
    val s = min(w, h)
    if (s <= 0f) return
    val center = Offset(w * .54f, h * .48f)
    // Brighter, saturated highlights are still under the independent protective scrim.
    val a = lerp(Color(theme.accent), Color.White, .12f)
    val b = lerp(Color(theme.highlight), Color.White, .10f)
    val base = Color(theme.base)
    val spaceSky = theme.category == ThemeCatalog.SPACE
    val accentStar by lazy(LazyThreadSafetyMode.NONE) { starBrush(a) }
    val highlightStar by lazy(LazyThreadSafetyMode.NONE) { starBrush(b) }
    val rng = Random(theme.id.hashCode())
    fun pos(angle: Float, radius: Float, origin: Offset = center): Offset =
        origin + Offset(cos(angle) * radius, sin(angle) * radius)
    fun stroke(width: Float = .0025f) = Stroke(max(1f, s * width))
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Color = a, width: Float = .003f) =
        drawLine(color, Offset(x1, y1), Offset(x2, y2), s * width, StrokeCap.Round)
    fun halo(origin: Offset, r: Float, color: Color) {
        drawCircle(Brush.radialGradient(
            0f to color.copy(alpha = .86f),
            .20f to color.copy(alpha = .52f),
            .50f to color.copy(alpha = .19f),
            .81f to color.copy(alpha = .055f),
            1f to Color.Transparent, center = origin, radius = r), r, origin)
        drawCircle(Brush.radialGradient(listOf(lerp(color,Color.White,.45f).copy(alpha=.36f), Color.Transparent),
            center=origin,radius=r*.24f),r*.24f,origin)
    }
    fun ellipse(origin: Offset, rx: Float, ry: Float, color: Color, width: Float = .002f) =
        drawOval(color, Offset(origin.x - rx, origin.y - ry), Size(rx * 2, ry * 2), style = stroke(width))
    fun wave(origin: Offset, amplitude: Float, cycles: Float, phase: Float, color: Color, width: Float = .003f) {
        val path = Path()
        for (i in 0..180) {
            val f = i / 180f
            val point = Offset(origin.x + (f - .5f) * s * 1.15f,
                origin.y + sin(f * cycles * 2f * PI.toFloat() + phase) * amplitude)
            if (i == 0) path.moveTo(point.x, point.y) else path.lineTo(point.x, point.y)
        }
        drawPath(path, color.copy(alpha=.13f), style = stroke(width*4.4f))
        drawPath(path, color.copy(alpha=.36f), style = stroke(width*2.0f))
        drawPath(path, color, style = stroke(width))
    }
    fun petal(origin: Offset, radius: Float, angle: Float, color: Color) {
        rotate(angle * 180f / PI.toFloat(), origin) {
            val path = Path().apply {
                moveTo(origin.x, origin.y)
                cubicTo(origin.x + radius * .43f, origin.y - radius * .52f,
                    origin.x + radius * .85f, origin.y - radius * .36f, origin.x + radius, origin.y)
                cubicTo(origin.x + radius * .85f, origin.y + radius * .36f,
                    origin.x + radius * .43f, origin.y + radius * .52f, origin.x, origin.y)
                close()
            }
            drawPath(path, color.copy(alpha = .15f))
            drawPath(path, color.copy(alpha = .78f), style = stroke())
        }
    }
    fun mandala(origin: Offset, radius: Float, count: Int) {
        for (j in 1..4) {
            val r = radius * j / 4f
            drawCircle(a.copy(alpha = .55f), r, origin, style = stroke())
            for (i in 0 until count) {
                val angle = 2f * PI.toFloat() * i / count + j * .13f
                petal(origin, r, angle, if (j % 2 == 0) b else a)
            }
        }
        drawCircle(b, radius * .055f, origin)
    }
    fun lotus(origin: Offset, radius: Float) {
        for (j in 0..2) for (i in 0..8) {
            val angle = -PI.toFloat() + i * PI.toFloat() / 8f
            petal(origin, radius * (1f - .18f * j), angle, if (j == 1) a else b)
        }
        ellipse(origin, radius, radius * .12f, b, .004f)
    }
    fun orbit(origin: Offset, radius: Float, count: Int = 5) {
        for (j in 0 until count) {
            rotate(j * 180f / count, origin) {
                ellipse(origin, radius, radius * (.22f + .035f * j), a.copy(alpha = .72f), .003f)
                drawCircle(b, s * .012f, origin + Offset(radius * .84f, radius * .12f))
            }
        }
        halo(origin, radius * .43f, b)
        drawCircle(b, s * .028f, origin)
    }
    fun contourGrid(origin: Offset) {
        for (i in -9..9) {
            val p = Path()
            for (j in 0..60) {
                val x = (j / 60f - .5f) * w
                val yy = i * h / 21f + .13f * h * exp(-x * x / (s * s * .06f)) *
                    (1f - abs(i) / 10f)
                if (j == 0) p.moveTo(origin.x + x, origin.y + yy) else p.lineTo(origin.x + x, origin.y + yy)
            }
            drawPath(p, a.copy(alpha = .5f), style = stroke(.0018f))
        }
        for (i in -7..7) {
            line(origin.x + i * w / 15f, h * .10f, origin.x + i * w / 15f, h * .92f, a.copy(alpha = .26f), .0015f)
        }
    }

    if (theme.motif != ArtMotif.INDIAN_ARCHITECTURE) {
        if (spaceSky) {
            // Keep the sky behind the stars dark enough to resolve their colored halos.
            drawRect(Brush.verticalGradient(listOf(base, lerp(base, a, .16f), base, lerp(base, b, .12f), base)))
        } else {
            drawRect(Brush.verticalGradient(listOf(base, a.copy(alpha = .65f), base, b.copy(alpha = .44f), base)))
            halo(Offset(w * .82f, h * .23f), s * .92f, a)
            halo(Offset(w * .15f, h * .82f), s * .76f, b)
        }
        // Fine-grained deterministic star and dust layers add definition without bitmap scaling.
        for(i in 0 until 260) {
            val pt=Offset(rng.nextFloat()*w,rng.nextFloat()*h)
            val r=s*(.0007f+rng.nextFloat()*.0018f)
            val tint = if (i % 4 == 0) b else a
            if (spaceSky) {
                drawGlow(pt, r * 3.65f, if (i % 4 == 0) highlightStar else accentStar, .78f)
            } else {
                drawCircle(tint.copy(alpha = if (i % 4 == 0) .42f else .22f), r, pt)
            }
        }
        for (i in 0 until 175) {
            val point = Offset(rng.nextFloat() * w, rng.nextFloat() * h)
            val r = (.0015f + rng.nextFloat() * .004f) * s
            val tint = if (i % 7 == 0) b else a
            val magnitude = rng.nextFloat()
            if (spaceSky) {
                drawGlow(point, r * 3.85f, if (i % 7 == 0) highlightStar else accentStar, .71f + .29f * magnitude)
            } else {
                drawCircle(tint.copy(alpha = .2f + magnitude * .7f), r, point)
            }
            if (i % 19 == 0) {
                halo(point,r*7f,b)
                line(point.x - r * 2.8f, point.y, point.x + r * 2.8f, point.y, b.copy(alpha = .8f), .0016f)
                line(point.x, point.y - r * 2.8f, point.x, point.y + r * 2.8f, b.copy(alpha = .8f), .0016f)
                drawCircle(Color.White.copy(alpha=.85f),r*.65f,point)
            }
        }
    }

    when (theme.motif) {
        ArtMotif.NEBULA -> {
            fun nebulaDust(tint: Color) = Brush.radialGradient(
                0f to lerp(tint, Color.White, .18f), .26f to tint.copy(alpha = .78f),
                .65f to tint.copy(alpha = .23f), 1f to tint.copy(alpha = 0f), center = Offset.Zero, radius = 1f)
            val accentDust = if (spaceSky) nebulaDust(a) else null
            val highlightDust = if (spaceSky) nebulaDust(b) else null
            val armStars = mutableListOf<Offset>()
            for (i in 0..340) {
                val angle = i * .12f
                val radius = s * (.025f + i / 340f * .57f)
                val p = center + Offset(cos(angle) * radius, sin(angle) * radius * .61f)
                val opacity = .18f + rng.nextFloat() * .5f
                val dustRadius = s * (.003f + rng.nextFloat() * .018f)
                val dust = if (i % 3 == 0) highlightDust else accentDust
                if (dust != null) {
                    drawGlow(p, s * .020f + dustRadius * 1.9f + radius * .025f, dust, .35f + opacity * .65f)
                    if (i % 7 == 0) armStars.add(p)
                } else {
                    drawCircle((if (i % 3 == 0) b else a).copy(alpha = opacity), dustRadius, p)
                }
            }
            halo(center, s * .18f, b)
            armStars.forEach { drawGlow(it, s * .016f, highlightStar, .98f) }
        }
        ArtMotif.STARS -> {
            val points = List(12) { Offset(w * (.1f + .8f * rng.nextFloat()), h * (.15f + .7f * rng.nextFloat())) }
            points.zipWithNext().forEach { (p, q) ->
                drawLine(a.copy(alpha = .17f), p, q, s * .008f, StrokeCap.Round)
                drawLine(lerp(a, Color.White, .35f).copy(alpha = .72f), p, q, max(.7f, s * .0023f))
            }
            points.forEach {
                halo(it, s * .051f, b)
                drawGlow(it, s * .033f, highlightStar, 1f)
            }
        }
        ArtMotif.PLANET -> drawRingedPlanet(center, s * .255f, a, b, base)
        ArtMotif.SOLAR -> drawSolarCorona(center, s * .25f)
        ArtMotif.STAR_CORE -> {
            val r = s * .29f
            halo(center, r * 1.9f, b)
            drawCircle(Brush.radialGradient(listOf(b, a, base), center = center - Offset(r * .25f, r * .3f),
                radius = r * 1.5f), r, center)
            for (i in 0..95) {
                val angle = i * 2f * PI.toFloat() / 96f
                drawLine(b.copy(alpha = .38f), pos(angle, r), pos(angle + .045f, r * (1.16f + rng.nextFloat() * .65f)),
                    s * .003f)
            }
            for (i in 1..5) ellipse(center, r * (.3f + i * .13f), r * (.3f + i * .13f), b.copy(alpha = .45f))
        }
        ArtMotif.SKY -> {
            for (j in 0..4) {
                val path = Path().apply {
                    moveTo(0f, h)
                    lineTo(0f, h * (.60f + .07f * j))
                    for (i in 0..12) {
                        val x = w * i / 12f
                        val y = h * (.65f + .065f * j) - s * rng.nextFloat() * .15f
                        lineTo(x, y)
                    }
                    lineTo(w, h); close()
                }
                drawPath(path, base.copy(alpha = .3f + j * .14f))
            }
            halo(Offset(w * .7f, h * .32f), s * .25f, b)
        }
        ArtMotif.SPECTRUM -> {
            val p = center - Offset(s * .12f, 0f)
            val prism = Path().apply {
                moveTo(p.x, p.y - s * .23f); lineTo(p.x - s * .21f, p.y + s * .17f)
                lineTo(p.x + s * .21f, p.y + s * .17f); close()
            }
            drawPath(prism, a.copy(alpha = .20f)); drawPath(prism, b, style = stroke(.005f))
            line(0f, p.y + s * .02f, p.x - s * .08f, p.y, Color.White, .008f)
            val hues = listOf(0xFFFF7979L, 0xFFFFBF64L, 0xFFFFF19BL, 0xFF91F5B1L, 0xFF7CD8FFL, 0xFFA8A4FFL, 0xFFE6A5FFL)
            hues.forEachIndexed { i, col ->
                line(p.x + s * .10f, p.y + s * .04f, w, p.y + (i - 3) * s * .085f, Color(col), .010f)
            }
            for (i in 0..5) wave(Offset(w * .5f, h * (.73f + .027f * i)), s * .028f, 3f, i * .5f, a.copy(alpha = .55f))
        }
        ArtMotif.DNA -> {
            val c = center.x
            val amp = s * .21f
            val first = Path(); val second = Path()
            for (i in 0..200) {
                val t = i / 200f
                val y = h * (.13f + t * .74f)
                val x = sin(t * PI.toFloat() * 7f) * amp
                if (i == 0) { first.moveTo(c + x, y); second.moveTo(c - x, y) }
                else { first.lineTo(c + x, y); second.lineTo(c - x, y) }
                if (i % 8 == 0) {
                    line(c - x, y, c + x, y, b.copy(alpha = .76f), .006f)
                    drawCircle(b, s * .014f, Offset(c - x, y))
                    drawCircle(a, s * .014f, Offset(c + x, y))
                }
            }
            drawPath(first, a, style = stroke(.012f)); drawPath(second, b, style = stroke(.012f))
        }
        ArtMotif.RIBOSOME -> {
            val points = List(50) { pos(rng.nextFloat() * 2f * PI.toFloat(), s * (.08f + rng.nextFloat() * .28f)) }
            points.forEachIndexed { i, p ->
                points.drop(i + 1).take(4).forEach { q -> drawLine(a.copy(alpha = .30f), p, q, s * .002f) }
                drawCircle(if (i % 3 == 0) b else a, s * (.014f + rng.nextFloat() * .026f), p)
            }
            wave(center + Offset(0f, s * .36f), s * .05f, 5f, 0f, b, .008f)
        }
        ArtMotif.RADIO, ArtMotif.COIL -> {
            if (theme.id == "tesla") {
                // A stylized Wardenclyffe lattice tower with its cupola.
                // Lightning is imaginative artwork, not a reconstruction of actual operation.
                // The tower has its own left-side space; the portrait is lower-right.
                val x = w * .32f
                val top = h * .34f
                val bottom = h * .80f
                val crown = Offset(x, top)
                val narrow = s * .075f
                val wide = s * .24f
                val dome = s * .17f
                val blue = Color(0xFF69CFFF)
                val violet = Color(0xFFCB9BFF)
                val ice = Color(0xFFF2F8FF)

                // A fixed seed and static paths: no flashing, motion, or distracting animation.
                halo(crown, s * .74f, blue)
                halo(crown + Offset(-s * .12f, -s * .05f), s * .58f, violet)
                halo(crown, s * .20f, ice)

                fun discharge(from: Offset, to: Offset, scale: Float, color: Color, branches: Boolean) {
                    val delta = to - from
                    val length = delta.getDistance().coerceAtLeast(1f)
                    val perpendicular = Offset(-delta.y / length, delta.x / length)
                    val points = ArrayList<Offset>()
                    points.add(from)
                    val steps = 18
                    for (i in 1 until steps) {
                        val t = i.toFloat() / steps
                        val jagged = (rng.nextFloat() - .5f) * s * scale * sin(t * PI.toFloat())
                        points.add(from + delta * t + perpendicular * jagged)
                    }
                    points.add(to)
                    val p = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        points.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    drawPath(p, color.copy(alpha = .10f), style = stroke(.083f * scale / .12f))
                    drawPath(p, color.copy(alpha = .20f), style = stroke(.043f * scale / .12f))
                    drawPath(p, color.copy(alpha = .58f), style = stroke(.016f * scale / .12f))
                    drawPath(p, ice, style = stroke(.0048f * scale / .12f))
                    if(branches) {
                        for(q in points.filterIndexed { index,_ -> index%5==0 }) {
                            drawCircle(Brush.radialGradient(listOf(color.copy(alpha=.46f),Color.Transparent),
                                center=q,radius=s*.06f),s*.06f,q)
                        }
                    }
                    if (branches) for (i in listOf(5, 10, 14)) {
                        val q = points[i]
                        val sign = if (rng.nextBoolean()) 1f else -1f
                        val end = q + delta * (.12f + rng.nextFloat() * .12f) +
                            perpendicular * (sign * s * (.10f + rng.nextFloat() * .16f))
                        discharge(q, end, scale * .55f, color, false)
                    }
                }
                listOf(
                    Offset(w * -.12f, h * .09f),
                    Offset(w * .25f, h * .02f),
                    Offset(w * .98f, h * .06f),
                    Offset(w * 1.12f, h * .29f),
                    Offset(w * .02f, h * .53f),
                    Offset(w * .95f, h * .55f)
                ).forEachIndexed { index, end ->
                    discharge(crown, end, .12f, if (index % 2 == 0) blue else violet, true)
                }
                // Wireless signal rings and alternating-current traces.
                for (i in 1..5) ellipse(crown, s * (.20f + i * .12f), s * (.05f + i * .027f),
                    blue.copy(alpha = .28f), .0025f)
                for (i in 0..3) wave(Offset(w * .5f, h * (.89f + .024f * i)),
                    s * .025f, 4f, i * .65f, violet.copy(alpha = .48f), .0025f)

                // Cross-braced tapered tower shaft and the narrow central stair.
                val shaft = Path().apply {
                    moveTo(x - narrow, top); lineTo(x + narrow, top)
                    lineTo(x + wide, bottom); lineTo(x - wide, bottom); close()
                }
                drawPath(shaft, base.copy(alpha = .78f))
                drawPath(shaft, blue.copy(alpha = .92f), style = stroke(.006f))
                val levels = 9
                for (i in 0 until levels) {
                    val t0 = i / levels.toFloat()
                    val t1 = (i + 1) / levels.toFloat()
                    val y0 = top + (bottom - top) * t0
                    val y1 = top + (bottom - top) * t1
                    val r0 = narrow + (wide - narrow) * t0
                    val r1 = narrow + (wide - narrow) * t1
                    line(x - r0, y0, x + r0, y0, a.copy(alpha = .88f), .0045f)
                    line(x - r0, y0, x + r1, y1, b.copy(alpha = .78f), .0038f)
                    line(x + r0, y0, x - r1, y1, a.copy(alpha = .80f), .0038f)
                    for (sign in listOf(-1f, 1f)) {
                        line(x + sign * r0 * .47f, y0, x + sign * r1 * .47f, y1,
                            blue.copy(alpha = .56f), .0032f)
                    }
                }

                // Open lattice cupola: characteristic rounded top, ring and curved ribs.
                val cap = Path().apply {
                    moveTo(x - dome, top)
                    cubicTo(x - dome, top - dome * 1.05f, x + dome, top - dome * 1.05f, x + dome, top)
                    quadraticBezierTo(x, top + dome * .34f, x - dome, top); close()
                }
                drawPath(cap, Brush.verticalGradient(listOf(blue.copy(alpha = .7f),
                    base.copy(alpha = .9f), violet.copy(alpha = .52f)), top - dome, top + dome * .35f))
                drawPath(cap, ice.copy(alpha = .86f), style = stroke(.0055f))
                for (i in -4..4) {
                    val offset = dome * i / 4f
                    val rib = Path().apply {
                        moveTo(x + offset, top)
                        quadraticBezierTo(x + offset * .9f, top - dome * .66f, x, top - dome * .79f)
                    }
                    drawPath(rib, blue.copy(alpha = .74f), style = stroke(.003f))
                }
                ellipse(crown, dome, dome * .23f, ice, .0055f)
                ellipse(crown, dome*1.03f, dome * .27f, violet.copy(alpha=.62f), .009f)
                for(i in 0..11) {
                    val point=Offset(x + dome*(-.88f+1.76f*i/11f),top)
                    drawCircle(Brush.radialGradient(listOf(ice.copy(alpha=.74f),Color.Transparent),
                        center=point,radius=s*.045f),s*.045f,point)
                }
                for (i in 1..3) ellipse(Offset(x, top - i * dome * .18f),
                    dome * (1f - .17f * i), dome * .12f, blue.copy(alpha = .65f), .0025f)

                // Low laboratory silhouette at the foot of the tower.
                val roofY = bottom - s * .095f
                val lab = Path().apply {
                    moveTo(x - s * .34f, bottom)
                    lineTo(x - s * .34f, roofY)
                    lineTo(x - s * .24f, roofY - s * .056f)
                    lineTo(x + s * .24f, roofY - s * .056f)
                    lineTo(x + s * .34f, roofY)
                    lineTo(x + s * .34f, bottom); close()
                }
                drawPath(lab, base.copy(alpha = .98f))
                drawPath(lab, a.copy(alpha = .70f), style = stroke(.004f))
                for (i in -4..4) {
                    val windowX = x + s * .069f * i
                    val ww = s * .029f
                    val window = Path().apply {
                        moveTo(windowX - ww / 2f, bottom - s * .022f)
                        lineTo(windowX - ww / 2f, bottom - s * .066f)
                        quadraticBezierTo(windowX, bottom - s * .086f, windowX + ww / 2f, bottom - s * .066f)
                        lineTo(windowX + ww / 2f, bottom - s * .022f); close()
                    }
                    drawPath(window, blue.copy(alpha = .38f))
                    drawPath(window, violet.copy(alpha = .8f), style = stroke(.002f))
                }
                line(0f, bottom, w, bottom, blue.copy(alpha = .55f), .004f)
            } else {
            for (i in 0..9) {
                val r = s * (.05f + i * .055f)
                ellipse(center, r, r * .75f, a.copy(alpha = .75f - i * .045f), .004f)
            }
            for (i in 0..4) wave(center + Offset(0f, s * (.35f + .04f * i)), s * .045f, 4f, i * .5f, b, .004f)
            line(center.x, center.y - s * .26f, center.x, center.y + s * .28f, b, .009f)
            halo(center, s * .12f, b)
            }
        }
        ArtMotif.ATOM, ArtMotif.ORBIT, ArtMotif.GRAVITY -> {
            if (theme.motif == ArtMotif.GRAVITY) contourGrid(center)
            orbit(center, s * .36f)
            for (i in 0..3) drawCircle(a.copy(alpha = .36f), s * (.17f + i * .13f), center, style = stroke())
        }
        ArtMotif.WAVE, ArtMotif.QUANTUM -> {
            for (j in 0..12) wave(center + Offset(0f, (j - 6) * s * .072f), s * (.045f + j * .003f),
                2.5f + j * .13f, j * .56f, if (j % 3 == 0) b.copy(alpha = .75f) else a.copy(alpha = .52f))
            halo(center, s * .22f, b)
        }
        ArtMotif.RELATIVITY -> { contourGrid(center); halo(center, s * .24f, b); orbit(center, s * .18f, 3) }
        ArtMotif.ROCKET, ArtMotif.BLUEPRINT -> {
            contourGrid(center)
            val r = s * .31f
            val p = Path().apply {
                moveTo(center.x, center.y - r * 1.4f)
                quadraticBezierTo(center.x + r * .45f, center.y - r * .6f, center.x + r * .27f, center.y + r * .55f)
                lineTo(center.x + r * .66f, center.y + r * 1.1f); lineTo(center.x + r * .18f, center.y + r * .78f)
                lineTo(center.x - r * .18f, center.y + r * .78f); lineTo(center.x - r * .66f, center.y + r * 1.1f)
                lineTo(center.x - r * .27f, center.y + r * .55f)
                quadraticBezierTo(center.x - r * .45f, center.y - r * .6f, center.x, center.y - r * 1.4f); close()
            }
            if (theme.motif == ArtMotif.ROCKET) {
                drawPath(p, a.copy(alpha = .42f)); drawPath(p, b, style = stroke(.005f))
                drawCircle(b, r * .14f, center - Offset(0f, r * .25f))
                halo(center + Offset(0f, r), r * .8f, b)
            } else {
                drawCircle(b, r, center, style = stroke(.004f))
                drawRect(a.copy(alpha = .7f), center - Offset(r * .75f, r * .75f), Size(r * 1.5f, r * 1.5f), style = stroke())
                for (i in 0..11) drawLine(b.copy(alpha = .55f), center, pos(i * PI.toFloat() / 6f, r), s * .002f)
            }
        }
        ArtMotif.NUMBER, ArtMotif.GEOMETRY -> {
            contourGrid(center)
            for (i in 0..7) {
                val r = s * (.08f + .047f * i)
                val sides = 3 + i
                val p = Path()
                for (j in 0 until sides) {
                    val pt = pos(j * 2f * PI.toFloat() / sides + i * .23f, r)
                    if (j == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
                }
                p.close(); drawPath(p, if (i % 2 == 0) a else b, style = stroke(.003f))
            }
        }
        ArtMotif.MANDALA, ArtMotif.COSMIC_FORM -> {
            mandala(center, s * .46f, if (theme.motif == ArtMotif.COSMIC_FORM) 16 else 12)
            lotus(center + Offset(0f, s * .48f), s * .32f)
            if (theme.motif == ArtMotif.COSMIC_FORM) for (i in 0..7) {
                val p = pos(i * PI.toFloat() / 4f, s * .36f)
                halo(p, s * .09f, b); mandala(p, s * .07f, 8)
            }
        }
        ArtMotif.CONCH -> {
            mandala(center, s * .38f, 8)
            val path = Path()
            for (i in 0..200) {
                val t = i / 200f
                val angle = t * 5f * PI.toFloat()
                val p = pos(angle, s * (.02f + t * .32f), center - Offset(0f, s * .03f))
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(path, b, style = stroke(.011f))
            lotus(center + Offset(0f, s * .49f), s * .32f)
        }
        ArtMotif.FLUTE -> {
            for (i in 0..10) {
                rotate(-40f + i * 8f, center) {
                    ellipse(center - Offset(0f, s * .15f), s * .11f, s * .36f, a.copy(alpha = .64f), .005f)
                    drawOval(a.copy(alpha = .25f), center - Offset(s * .065f, s * .37f), Size(s * .13f, s * .21f))
                    ellipse(center - Offset(0f, s * .25f), s * .05f, s * .10f, b, .005f)
                }
            }
            rotate(-26f, center) {
                line(center.x - s * .39f, center.y + s * .19f, center.x + s * .39f, center.y + s * .19f, b, .03f)
                for (i in 0..6) drawCircle(base, s * .009f, Offset(center.x + (i - 3) * s * .085f, center.y + s * .19f))
            }
        }
        ArtMotif.BOW -> {
            mandala(center, s * .42f, 12)
            val p = Path().apply {
                moveTo(center.x - s * .14f, center.y - s * .42f)
                cubicTo(center.x + s * .44f, center.y - s * .20f, center.x + s * .44f, center.y + s * .20f,
                    center.x - s * .14f, center.y + s * .42f)
            }
            drawPath(p, b, style = stroke(.012f))
            line(center.x - s * .14f, center.y - s * .42f, center.x - s * .14f, center.y + s * .42f, a, .004f)
            line(center.x - s * .38f, center.y, center.x + s * .42f, center.y, b, .006f)
            lotus(center + Offset(0f, s * .51f), s * .25f)
        }
        ArtMotif.ELEPHANT, ArtMotif.LION -> {
            mandala(center, s * .45f, if (theme.motif == ArtMotif.LION) 18 else 10)
            val r = s * .20f
            val head = Path().apply {
                moveTo(center.x - r, center.y + r * .45f)
                cubicTo(center.x - r * 1.1f, center.y - r * 1.6f, center.x + r * 1.1f, center.y - r * 1.6f,
                    center.x + r, center.y + r * .45f)
                quadraticBezierTo(center.x, center.y + r * 1.4f, center.x - r, center.y + r * .45f)
            }
            drawPath(head, b.copy(alpha = .7f), style = stroke(.008f))
            if (theme.motif == ArtMotif.ELEPHANT) {
                ellipse(center - Offset(r, 0f), r * .62f, r * .83f, b, .008f)
                ellipse(center + Offset(r, 0f), r * .62f, r * .83f, b, .008f)
                val trunk = Path().apply {
                    moveTo(center.x, center.y)
                    cubicTo(center.x - r * .30f, center.y + r * .6f, center.x - r * .4f, center.y + r * 1.5f,
                        center.x + r * .65f, center.y + r * 1.25f)
                }
                drawPath(trunk, b, style = stroke(.014f))
            } else {
                for (i in 0..20) petal(center, s * .33f, i * 2f * PI.toFloat() / 21f, b)
                drawPath(head, b, style = stroke(.01f))
            }
            lotus(center + Offset(0f, s * .52f), s * .30f)
        }
        ArtMotif.TEMPLE, ArtMotif.MANUSCRIPT, ArtMotif.MEDITATION, ArtMotif.LOTUS -> {
            mandala(center - Offset(0f, s * .15f), s * .35f, 12)
            if (theme.motif == ArtMotif.TEMPLE) {
                for (i in 0..6) {
                    val half = s * (.32f - i * .04f)
                    val top = center.y + s * .30f - i * s * .085f
                    val p = Path().apply {
                        moveTo(center.x - half, top + s * .07f); lineTo(center.x - half * .8f, top)
                        lineTo(center.x + half * .8f, top); lineTo(center.x + half, top + s * .07f); close()
                    }
                    drawPath(p, a.copy(alpha = .34f)); drawPath(p, b, style = stroke())
                }
            } else if (theme.motif == ArtMotif.MANUSCRIPT) {
                for (i in 0..10) {
                    val y = center.y + s * (.07f + i * .035f)
                    line(center.x - s * .38f, y, center.x + s * .38f, y, b.copy(alpha = .6f), .0025f)
                    for (j in 0..8) ellipse(Offset(center.x + (j - 4) * s * .077f, y), s * .021f, s * .01f, a, .002f)
                }
            } else {
                drawCircle(b, s * .045f, center - Offset(0f, s * .03f))
                val body = Path().apply {
                    moveTo(center.x, center.y + s * .035f)
                    quadraticBezierTo(center.x - s * .12f, center.y + s * .16f, center.x - s * .25f, center.y + s * .25f)
                    quadraticBezierTo(center.x, center.y + s * .37f, center.x + s * .25f, center.y + s * .25f)
                    quadraticBezierTo(center.x + s * .12f, center.y + s * .16f, center.x, center.y + s * .035f)
                }
                drawPath(body, b.copy(alpha = .65f), style = stroke(.007f))
            }
            lotus(center + Offset(0f, s * .49f), s * .34f)
        }
        ArtMotif.DEVOTIONAL_READING -> drawDivineReader(theme)
        ArtMotif.INDIAN_ARCHITECTURE -> drawTempleArchitecture(theme)
        ArtMotif.CUSTOM -> { mandala(center, s * .38f, 12); lotus(center + Offset(0f, s * .48f), s * .28f) }
        ArtMotif.NONE -> Unit
    }
    // A restrained frame extends the artwork over the entire display.
    drawRect(b.copy(alpha = .26f), Offset(s * .035f, s * .035f),
        Size(w - s * .07f, h - s * .07f), style = stroke(.002f))
}
