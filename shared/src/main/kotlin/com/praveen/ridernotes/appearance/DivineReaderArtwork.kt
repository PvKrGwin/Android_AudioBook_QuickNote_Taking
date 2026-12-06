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
import kotlin.math.*

/** Original, deliberately stylized devotional art; not a historical or photographic likeness. */
internal fun DrawScope.drawDivineReader(theme: ArtTheme) {
    val w = size.width
    val h = size.height
    val s = min(w, h)
    if (s <= 0f) return
    val c = Offset(w * .5f, h * .49f)
    val a = lerp(Color(theme.accent),Color.White,.15f)
    val gold = lerp(Color(theme.highlight),Color(0xFFFFF1C0),.28f)
    val night = Color(theme.base)
    val ganesha = theme.id == "ganesha-reading"
    val krishna = theme.id == "krishna-reading"
    val saraswati = theme.id == "saraswati-reading"
    val rama = theme.id == "rama-reading"
    val cosmic = theme.id == "vishwaroopa-elegant"
    val vishnu = theme.id == "vishnu-elegant" || cosmic
    val skin = when {
        ganesha -> Color(0xFFF2AE90)
        saraswati -> Color(0xFFF3D1AC)
        rama -> Color(0xFF82AFB4)
        else -> Color(0xFF81C7EC)
    }
    val hair = Color(0xFF282337)
    val cloth = when {
        saraswati -> Color(0xFFF6EEE2)
        ganesha -> Color(0xFFD66C55)
        rama -> Color(0xFFD9A152)
        else -> Color(0xFFE9B950)
    }
    val sash = when {
        saraswati -> Color(0xFFB084C8)
        rama -> Color(0xFFAD603B)
        else -> Color(0xFFBA656A)
    }
    fun p(x: Float, y: Float) = c + Offset(s * x, s * y)
    fun path(block: Path.() -> Unit) = Path().apply(block)
    fun Path.m(x: Float, y: Float) = moveTo(p(x,y).x,p(x,y).y)
    fun Path.l(x: Float, y: Float) = lineTo(p(x,y).x,p(x,y).y)
    fun Path.q(x: Float, y: Float, x2: Float, y2: Float) =
        quadraticBezierTo(p(x,y).x,p(x,y).y,p(x2,y2).x,p(x2,y2).y)
    fun Path.b(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) =
        cubicTo(p(x1,y1).x,p(x1,y1).y,p(x2,y2).x,p(x2,y2).y,p(x3,y3).x,p(x3,y3).y)
    fun edge(width: Float = .003f) = Stroke(max(1f, s * width))
    fun shape(form: Path, color: Color, outline: Color = gold.copy(alpha = .8f), width: Float = .003f) {
        val bounds=form.getBounds()
        if(color.alpha>.9f && bounds.height>1f && bounds.width>1f) {
            drawPath(form,Brush.linearGradient(listOf(
                lerp(color,Color.White,.23f),color,lerp(color,night,.30f)),
                start=bounds.topLeft,end=bounds.bottomRight))
        }else drawPath(form,color)
        drawPath(form,outline.copy(alpha=outline.alpha*.17f),style=edge(width*3.4f))
        drawPath(form, outline, style = edge(width))
    }
    fun dot(x: Float,y: Float,r: Float,color: Color) = drawCircle(color,r*s,p(x,y))
    fun oval(x: Float,y: Float,rx: Float,ry: Float,color: Color, outline: Color? = null) {
        val tl = p(x-rx,y-ry); val dim = Size(2*s*rx,2*s*ry)
        if(color.alpha>.9f && rx>.026f && ry>.026f) {
            drawOval(Brush.radialGradient(listOf(lerp(color,Color.White,.28f),color,lerp(color,night,.24f)),
                center=p(x-rx*.32f,y-ry*.25f),radius=s*max(rx,ry)*1.6f),tl,dim)
        } else drawOval(color,tl,dim)
        if (outline != null) drawOval(outline,tl,dim,style=edge())
    }
    fun line(x: Float,y: Float,x2: Float,y2: Float,color: Color,width: Float = .005f) =
        drawLine(color,p(x,y),p(x2,y2),s*width,StrokeCap.Round)
    fun glow(origin: Offset, r: Float, color: Color) =
        drawCircle(Brush.radialGradient(0f to lerp(color,Color.White,.26f).copy(alpha=.85f),
            .19f to color.copy(alpha=.61f),.54f to color.copy(alpha=.25f),1f to Color.Transparent,
            center=origin,radius=s*r),s*r,origin)
    fun petal(origin: Offset,r: Float, angle: Float,color: Color) {
        rotate(angle,origin) {
            val f=Path().apply {
                moveTo(origin.x,origin.y)
                cubicTo(origin.x+s*r*.35f,origin.y-s*r*.55f,origin.x+s*r*.78f,origin.y-s*r*.31f,origin.x+s*r,origin.y)
                cubicTo(origin.x+s*r*.78f,origin.y+s*r*.31f,origin.x+s*r*.35f,origin.y+s*r*.55f,origin.x,origin.y)
                close()
            }
            drawPath(f,color.copy(alpha=.17f)); drawPath(f,color.copy(alpha=.65f),style=edge(.002f))
        }
    }

    // The full-screen sacred halo, lotus pond and decorative border frame the seated reader.
    glow(p(0f,-.21f),.73f,a); glow(p(0f,.26f),.61f,gold)
    glow(p(0f,-.24f),.36f,Color(0xFFFFDE8B))
    for(i in 0..31) {
        val ang=i*2f*PI.toFloat()/32f
        val from=p(cos(ang)*.29f,-.19f+sin(ang)*.29f)
        val to=p(cos(ang)*.55f,-.19f+sin(ang)*.55f)
        drawLine(gold.copy(alpha=.22f),from,to,s*.003f)
        val dotAt=p(cos(ang)*.51f,-.19f+sin(ang)*.51f)
        drawCircle(gold.copy(alpha=.74f),s*.0045f,dotAt)
    }
    for (j in 1..4) {
        drawCircle(gold.copy(alpha=.27f),s*(.22f+j*.07f),p(0f,-.17f),style=edge(.002f))
        for (i in 0..15) petal(p(0f,-.17f),.22f+j*.062f,i*22.5f+j*7f,if(j%2==0)a else gold)
    }
    for (j in 0..4) {
        val y = .49f + j*.075f
        val ripple=path { m(-.56f,y); b(-.25f,y-.07f,.27f,y+.06f,.56f,y) }
        drawPath(ripple,a.copy(alpha=.45f-j*.065f),style=edge(.003f))
    }
    for (i in -4..4) {
        val x=i*.085f
        val lotus=path { m(x,.48f); b(x-.105f,.43f,x-.055f,.31f,x,.285f); b(x+.06f,.31f,x+.11f,.43f,x,.48f); close() }
        shape(lotus, if(i%2==0) Color(0xFFB86C92).copy(alpha=.75f) else Color(0xFF80577B).copy(alpha=.7f), gold.copy(alpha=.5f))
    }
    oval(0f,.467f,.36f,.044f,night.copy(alpha=.8f),gold.copy(alpha=.6f))

    // Silken seated posture, cross-legged with soft contours rather than icon outlines.
    val body=path { m(-.115f,-.05f); b(-.18f,.035f,-.2f,.17f,-.14f,.29f)
        q(0f,.37f,.14f,.29f); b(.2f,.17f,.18f,.035f,.115f,-.05f); close() }
    shape(body,skin,gold.copy(alpha=.7f))
    val lower=path { m(-.14f,.16f); b(-.24f,.20f,-.33f,.27f,-.31f,.35f)
        b(-.28f,.42f,-.08f,.41f,0f,.36f); b(.09f,.42f,.29f,.42f,.31f,.35f)
        b(.33f,.27f,.24f,.20f,.14f,.16f); q(0f,.21f,-.14f,.16f); close() }
    shape(lower,cloth,gold,.004f)
    for(i in 0..5) {
        val f=i*.037f
        val pleat=path { m(-.23f+f,.37f); q(-.19f+f,.28f,-.10f+f,.22f) }
        drawPath(pleat,sash.copy(alpha=.42f),style=edge(.003f))
        val right=path { m(.23f-f,.37f); q(.19f-f,.28f,.10f-f,.22f) }
        drawPath(right,sash.copy(alpha=.42f),style=edge(.003f))
    }
    val garment=path { m(-.15f,-.01f); q(-.085f,.06f,.155f,.18f)
        l(.105f,.27f); q(-.10f,.15f,-.17f,.045f); close() }
    shape(garment,sash,gold,.005f)
    val collar=path { m(-.096f,-.055f); q(0f,.10f,.096f,-.055f) }
    drawPath(collar,gold,style=edge(.013f))
    dot(0f,.049f,.018f,gold); dot(0f,.049f,.008f,a)
    if (saraswati) {
        val shawl=path { m(.10f,-.04f); b(.19f,.03f,.20f,.19f,.28f,.34f)
            q(.19f,.41f,.12f,.29f); q(.035f,.16f,-.02f,.06f); close() }
        shape(shawl,cloth,gold,.005f)
    }

    // Four-armed forms are visual interpretations of traditional attributes.
    if(vishnu || saraswati || ganesha) {
        for(sign in listOf(-1f,1f)) {
            val back=path { m(sign*.13f,.01f); q(sign*.25f,-.02f,sign*.29f,-.12f) }
            drawPath(back,skin,style=edge(.055f)); drawPath(back,gold.copy(alpha=.8f),style=edge(.005f))
            oval(sign*.29f,-.12f,.037f,.043f,skin,gold)
            dot(sign*.26f,-.065f,.020f,gold)
        }
        if(vishnu) {
            drawCircle(gold,s*.063f,p(.31f,-.17f),style=edge(.008f))
            for(i in 0..11) {
                val angle=i*PI.toFloat()/6f
                val q=p(.31f,-.17f)+Offset(cos(angle)*s*.063f,sin(angle)*s*.063f)
                drawLine(gold,p(.31f,-.17f),q,s*.003f)
            }
            dot(.31f,-.17f,.012f,a)
            val conch=path { m(-.32f,-.23f); b(-.40f,-.22f,-.38f,-.11f,-.30f,-.09f)
                q(-.27f,-.12f,-.24f,-.16f); q(-.31f,-.16f,-.32f,-.23f); close() }
            shape(conch,Color(0xFFF3E8CA))
            val spiral=path { m(-.32f,-.12f); b(-.37f,-.15f,-.36f,-.20f,-.32f,-.19f); q(-.29f,-.18f,-.32f,-.16f) }
            drawPath(spiral,gold,style=edge(.003f))
        }
        if(ganesha) {
            oval(-.29f,-.18f,.035f,.05f,Color(0xFFE6A54D),gold)
            val pen=path { m(.28f,-.1f); l(.36f,-.23f); l(.35f,-.13f); close() }
            shape(pen,cloth)
        }
        if(saraswati) {
            // Veena appears beside the open scripture; the stringed instrument stays recognizable.
            rotate(-30f,p(-.24f,.03f)) {
                oval(-.24f,.20f,.09f,.10f,Color(0xFF9D5A3C),gold)
                line(-.24f,.20f,-.24f,-.22f,Color(0xFFC7864D),.050f)
                for(i in -1..1) line(-.24f+i*.009f,.22f,-.24f+i*.009f,-.23f,gold,.002f)
                for(i in 0..9) line(-.268f,-.16f+i*.032f,-.212f,-.16f+i*.032f,gold,.002f)
                dot(-.24f,-.24f,.035f,gold)
            }
        }
    }

    // Full face and ornaments; peaceful expressive eyes.
    if(ganesha) {
        for(sign in listOf(-1f,1f)) {
            val ear=path { m(sign*.11f,-.27f); b(sign*.34f,-.39f,sign*.32f,-.07f,sign*.15f,-.105f)
                q(sign*.10f,-.17f,sign*.11f,-.27f); close() }
            shape(ear,skin,gold)
            val inner=path { m(sign*.15f,-.25f); q(sign*.27f,-.30f,sign*.20f,-.13f); q(sign*.16f,-.17f,sign*.15f,-.25f); close() }
            shape(inner,Color(0xFFD88883),gold.copy(alpha=.55f))
        }
        oval(0f,-.22f,.153f,.16f,skin,gold)
        val trunk=path { m(-.038f,-.17f); b(-.07f,-.07f,-.04f,.05f,.035f,.07f)
            b(.08f,.09f,.12f,.03f,.088f,.008f); b(.04f,.04f,.025f,-.05f,.05f,-.17f); close() }
        shape(trunk,skin,gold)
        val tusk=path { m(-.083f,-.15f); q(-.12f,-.035f,-.07f,-.10f); close() }
        shape(tusk,Color(0xFFFFF1D4),gold)
    } else {
        oval(0f,-.24f,.167f,.175f,hair,gold.copy(alpha=.5f))
        for(sign in listOf(-1f,1f)) {
            oval(sign*.146f,-.209f,.037f,.052f,skin,gold)
            dot(sign*.157f,-.168f,.023f,gold); dot(sign*.157f,-.168f,.012f,a)
            if(saraswati) {
                val lock=path { m(sign*.135f,-.29f); b(sign*.23f,-.12f,sign*.24f,.07f,sign*.18f,.17f)
                    q(sign*.13f,.03f,sign*.10f,-.19f); close() }
                shape(lock,hair,gold.copy(alpha=.45f))
            }
        }
        val face=path { m(-.132f,-.27f); b(-.14f,-.14f,-.07f,-.08f,0f,-.08f)
            b(.07f,-.08f,.14f,-.14f,.132f,-.27f); q(.10f,-.34f,0f,-.335f)
            q(-.10f,-.34f,-.132f,-.27f); close() }
        shape(face,skin,gold.copy(alpha=.75f))
        val bangs=path { m(-.133f,-.27f); b(-.145f,-.38f,-.01f,-.405f,.09f,-.34f)
            q(.152f,-.32f,.133f,-.255f); q(.09f,-.30f,.045f,-.315f)
            q(-.015f,-.25f,-.075f,-.29f); close() }
        shape(bangs,hair,gold.copy(alpha=.5f),.002f)
        val nose=path { m(.003f,-.218f); q(-.018f,-.19f,.009f,-.184f) }
        drawPath(nose,night.copy(alpha=.63f),style=edge(.003f))
        val smile=path { m(-.036f,-.154f); q(0f,-.128f,.036f,-.154f) }
        drawPath(smile,Color(0xFF9B535D),style=edge(.005f))
        for(sign in listOf(-1f,1f)) oval(sign*.081f,-.167f,.028f,.013f,Color(0xFFE6A2A4).copy(alpha=.44f))
    }
    for(sign in listOf(-1f,1f)) {
        val eye=path { m(sign*.037f,-.22f); q(sign*.067f,-.245f,sign*.105f,-.216f)
            q(sign*.068f,-.209f,sign*.037f,-.22f); close() }
        shape(eye,Color(0xFFFFF3E2),night,.0025f)
        // Gentle larger irises and two catchlights soften the reading expression.
        oval(sign*.066f,-.222f,.016f,.017f,night)
        oval(sign*.066f,-.225f,.009f,.011f,lerp(a,night,.55f))
        dot(sign*.069f,-.229f,.0055f,Color.White)
        dot(sign*.062f,-.216f,.0028f,Color.White.copy(alpha=.8f))
        val brow=path { m(sign*.04f,-.252f); q(sign*.07f,-.268f,sign*.10f,-.251f) }
        drawPath(brow,hair,style=edge(.005f))
    }
    if(vishnu || krishna || rama) {
        line(-.018f,-.283f,-.008f,-.252f,Color(0xFFFFF2D2),.006f)
        line(.018f,-.283f,.008f,-.252f,Color(0xFFFFF2D2),.006f)
        line(-.008f,-.252f,.008f,-.252f,Color(0xFFFFF2D2),.006f)
        line(0f,-.279f,0f,-.257f,Color(0xFFBA5355),.004f)
    } else if(saraswati) dot(0f,-.265f,.012f,Color(0xFFBE4455))
    else {
        line(-.016f,-.273f,.016f,-.273f,gold,.006f)
        dot(0f,-.258f,.008f,Color(0xFFC0524E))
    }

    // Crown, jeweled headpiece or peacock feather.
    if(krishna) {
        val feather=path { m(.042f,-.352f); b(.10f,-.49f,.25f,-.52f,.22f,-.405f)
            q(.15f,-.35f,.042f,-.352f); close() }
        shape(feather,Color(0xFF398D7C),gold,.004f)
        oval(.16f,-.43f,.04f,.054f,Color(0xFFD6AC64),gold)
        oval(.16f,-.43f,.025f,.034f,Color(0xFF387D9E))
        dot(.16f,-.43f,.013f,night)
        line(.045f,-.352f,.175f,-.454f,gold,.003f)
        oval(0f,-.344f,.137f,.025f,cloth,gold)
        line(-.10f,-.337f,.11f,-.337f,gold,.007f)
    } else if(saraswati) {
        val headpiece=path { m(-.13f,-.335f); q(0f,-.44f,.13f,-.335f); l(.10f,-.31f)
            q(0f,-.35f,-.10f,-.31f); close() }
        shape(headpiece,gold)
        for(i in -2..2) dot(i*.043f,-.345f,.011f,a)
    } else {
        val crown=path { m(-.135f,-.335f); l(-.10f,-.40f); l(-.05f,-.385f)
            q(0f,-.49f,.05f,-.385f); l(.10f,-.40f); l(.135f,-.335f); close() }
        shape(crown,Color(0xFFD7A649),gold,.005f)
        oval(0f,-.382f,.026f,.032f,a,gold)
        for(i in -3..3) dot(i*.032f,-.342f,.008f,Color(0xFFFDEBC2))
    }

    // Rama's bow and Krishna's flute remain beside, never in front of the book.
    if(rama) {
        val bow=path { m(.35f,-.31f); b(.50f,-.10f,.50f,.18f,.35f,.38f) }
        drawPath(bow,gold,style=edge(.012f)); line(.35f,-.31f,.35f,.38f,a,.003f)
    }
    if(krishna) {
        rotate(-20f,p(.28f,.17f)) {
            line(.20f,.17f,.45f,.17f,gold,.025f)
            for(i in 0..4) dot(.235f+i*.045f,.17f,.006f,night)
        }
    }

    // Front arms embrace a gently curved open book, with visible pages.
    for(sign in listOf(-1f,1f)) {
        val arm=path { m(sign*.125f,.035f); q(sign*.20f,.11f,sign*.17f,.22f); q(sign*.125f,.25f,sign*.085f,.24f) }
        drawPath(arm,skin,style=edge(.058f))
        dot(sign*.14f,.223f,.023f,gold)
    }
    val leftPage=path { m(0f,.20f); q(-.082f,.135f,-.21f,.164f); l(-.19f,.31f)
        q(-.07f,.275f,0f,.338f); close() }
    val rightPage=path { m(0f,.20f); q(.082f,.135f,.21f,.164f); l(.19f,.31f)
        q(.07f,.275f,0f,.338f); close() }
    glow(p(0f,.245f),.34f,Color(0xFFFFDA85))
    shape(leftPage,Color(0xFFF6E7C3),Color(0xFFD8B67B),.005f)
    shape(rightPage,Color(0xFFF7E9CD),Color(0xFFD8B67B),.005f)
    for(i in 0..4) {
        val y=.194f+i*.023f
        val lpage=path { m(-.18f,y); q(-.085f,y-.012f,-.02f,y+.035f) }
        val rpage=path { m(.18f,y); q(.085f,y-.012f,.02f,y+.035f) }
        drawPath(lpage,Color(0xFF9E805F),style=edge(.002f))
        drawPath(rpage,Color(0xFF9E805F),style=edge(.002f))
    }
    line(0f,.20f,0f,.335f,Color(0xFFB68D58),.005f)
    for(sign in listOf(-1f,1f)) {
        oval(sign*.18f,.235f,.025f,.035f,skin,gold)
        for(i in 0..2) line(sign*.175f,.218f+i*.010f,sign*.193f,.222f+i*.01f,night.copy(alpha=.38f),.002f)
    }

    // The universal form expands into an aureole of many serene forms, rather than a single head.
    if(cosmic) {
        for(i in 0..6) {
            val angle=(-160f+i*23f)*PI.toFloat()/180f
            val headPos=Offset(cos(angle)*.35f, sin(angle)*.32f-.12f)
            glow(p(headPos.x,headPos.y),.115f,gold)
            oval(headPos.x,headPos.y,.061f,.081f,skin.copy(alpha=.76f),gold)
            val crown=path { m(headPos.x-.052f,headPos.y-.055f); l(headPos.x-.026f,headPos.y-.108f); l(headPos.x,headPos.y-.087f)
                l(headPos.x+.026f,headPos.y-.108f); l(headPos.x+.052f,headPos.y-.055f); close() }
            shape(crown,gold)
            for(sign in listOf(-1f,1f)) dot(headPos.x+sign*.021f,headPos.y-.004f,.006f,night)
            val smile=path { m(headPos.x-.014f,headPos.y+.028f); q(headPos.x,headPos.y+.037f,headPos.x+.014f,headPos.y+.028f) }
            drawPath(smile,night,style=edge(.002f))
        }
        for(i in 0..11) {
            val ang=i*PI.toFloat()/6f
            val from=p(cos(ang)*.42f,sin(ang)*.42f)
            val to=p(cos(ang)*.55f,sin(ang)*.55f)
            drawLine(gold.copy(alpha=.55f),from,to,s*.003f)
        }
    }
}

/** A deliberately imagined scholar illustration where no reliable likeness was identified. */
internal fun DrawScope.drawAncientScholar(theme: ArtTheme) {
    val s = min(size.width,size.height)
    if(s <= 0f) return
    val center = Offset(size.width*.72f,size.height*.69f)
    val a = Color(theme.accent)
    val gold = Color(theme.highlight)
    val dark = Color(theme.base)
    val skin = Color(0xFFD8B18F)
    val cloth = if(theme.id == "bhaskara") Color(0xFFB9885A) else Color(0xFF739D97)
    fun p(x:Float,y:Float) = center + Offset(x*s,y*s)
    fun shape(form:Path,fill:Color,outline:Color=gold) {
        drawPath(form,fill)
        drawPath(form,outline.copy(alpha=.68f),style=Stroke(max(1f,s*.003f)))
    }
    fun oval(x:Float,y:Float,rx:Float,ry:Float,color:Color) =
        drawOval(color,p(x-rx,y-ry),Size(rx*s*2f,ry*s*2f))
    drawCircle(Brush.radialGradient(listOf(a.copy(alpha=.42f),Color.Transparent),center=center,radius=s*.46f),s*.46f,center)
    drawCircle(gold.copy(alpha=.42f),s*.29f,center,style=Stroke(s*.002f))
    val robe = Path().apply {
        moveTo(p(-.11f,.07f).x,p(-.11f,.07f).y)
        cubicTo(p(-.24f,.13f).x,p(-.24f,.13f).y,p(-.27f,.24f).x,p(-.27f,.24f).y,p(-.29f,.30f).x,p(-.29f,.30f).y)
        quadraticBezierTo(p(0f,.38f).x,p(0f,.38f).y,p(.29f,.30f).x,p(.29f,.30f).y)
        quadraticBezierTo(p(.23f,.13f).x,p(.23f,.13f).y,p(.11f,.07f).x,p(.11f,.07f).y)
        close()
    }
    shape(robe,cloth.copy(alpha=.92f))
    oval(0f,-.044f,.122f,.15f,skin)
    val turban = Path().apply {
        moveTo(p(-.13f,-.085f).x,p(-.13f,-.085f).y)
        cubicTo(p(-.21f,-.24f).x,p(-.21f,-.24f).y,p(.15f,-.29f).x,p(.15f,-.29f).y,p(.143f,-.09f).x,p(.143f,-.09f).y)
        quadraticBezierTo(p(0f,-.13f).x,p(0f,-.13f).y,p(-.13f,-.085f).x,p(-.13f,-.085f).y);close()
    }
    shape(turban,cloth)
    val beard = Path().apply {
        moveTo(p(-.105f,.006f).x,p(-.105f,.006f).y)
        quadraticBezierTo(p(-.095f,.125f).x,p(-.095f,.125f).y,p(0f,.175f).x,p(0f,.175f).y)
        quadraticBezierTo(p(.095f,.125f).x,p(.095f,.125f).y,p(.105f,.006f).x,p(.105f,.006f).y)
        quadraticBezierTo(p(0f,.06f).x,p(0f,.06f).y,p(-.105f,.006f).x,p(-.105f,.006f).y);close()
    }
    shape(beard,Color(0xFF60514C),a)
    for(sign in listOf(-1f,1f)) {
        oval(sign*.052f,-.044f,.021f,.008f,dark)
        oval(sign*.118f,-.013f,.018f,.033f,skin)
    }
    val nose=Path().apply { moveTo(p(.003f,-.043f).x,p(.003f,-.043f).y)
        quadraticBezierTo(p(-.018f,-.009f).x,p(-.018f,-.009f).y,p(.012f,-.007f).x,p(.012f,-.007f).y) }
    drawPath(nose,dark.copy(alpha=.6f),style=Stroke(s*.003f))
    val manuscript = Path().apply {
        moveTo(p(-.24f,.24f).x,p(-.24f,.24f).y);lineTo(p(.24f,.24f).x,p(.24f,.24f).y)
        lineTo(p(.21f,.31f).x,p(.21f,.31f).y);lineTo(p(-.21f,.31f).x,p(-.21f,.31f).y);close()
    }
    shape(manuscript,Color(0xFFE2C699))
    for(i in 1..3) drawLine(dark.copy(alpha=.45f),p(-.18f,.245f+i*.014f),p(.18f,.245f+i*.014f),s*.002f)
}
