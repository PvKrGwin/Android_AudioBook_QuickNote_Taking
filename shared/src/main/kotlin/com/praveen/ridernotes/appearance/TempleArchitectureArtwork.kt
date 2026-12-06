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
import kotlin.math.*

/** Architecture-inspired original illustration. Not an archaeological survey of a named temple. */
internal fun DrawScope.drawTempleArchitecture(theme: ArtTheme) {
    val w = size.width
    val h = size.height
    val s = min(w,h)
    if(s <= 0f) return
    val origin = Offset(w*.5f,h*.52f)
    val stone = lerp(Color(theme.accent),Color.White,.14f)
    val gold = lerp(Color(theme.highlight),Color(0xFFFFE6A7),.20f)
    val dark = Color(theme.base)
    val shade = Color(0xFF171D25)
    fun p(x:Float,y:Float) = origin + Offset(x*s,y*s)
    fun path(block:Path.()->Unit) = Path().apply(block)
    fun Path.m(x:Float,y:Float) = moveTo(p(x,y).x,p(x,y).y)
    fun Path.l(x:Float,y:Float) = lineTo(p(x,y).x,p(x,y).y)
    fun Path.q(x:Float,y:Float, x2:Float,y2:Float) = quadraticBezierTo(p(x,y).x,p(x,y).y,p(x2,y2).x,p(x2,y2).y)
    fun Path.b(x1:Float,y1:Float,x2:Float,y2:Float,x3:Float,y3:Float) =
        cubicTo(p(x1,y1).x,p(x1,y1).y,p(x2,y2).x,p(x2,y2).y,p(x3,y3).x,p(x3,y3).y)
    fun stroke(v:Float=.0025f)=Stroke(max(1f,s*v))
    fun line(x:Float,y:Float,x2:Float,y2:Float,color:Color=gold,width:Float=.003f) =
        drawLine(color,p(x,y),p(x2,y2),s*width,StrokeCap.Round)
    fun shape(form:Path,fill:Color,edge:Color=gold.copy(alpha=.65f),width:Float=.003f) {
        val bounds=form.getBounds()
        if(bounds.width>1f && bounds.height>1f && fill.alpha>.65f) {
            drawPath(form,Brush.linearGradient(listOf(lerp(fill,stone,.27f),fill,lerp(fill,shade,.24f)),
                start=bounds.topLeft,end=bounds.bottomRight))
        }else drawPath(form,fill)
        drawPath(form,edge.copy(alpha=edge.alpha*.15f),style=stroke(width*3f))
        drawPath(form,edge,style=stroke(width))
    }
    fun box(x:Float,y:Float,ww:Float,hh:Float,fill:Color,edge:Color=gold.copy(alpha=.55f)) {
        if(ww<=0f || hh<=0f) return
        drawRect(fill,p(x,y),Size(ww*s,hh*s))
        drawRect(edge,p(x,y),Size(ww*s,hh*s),style=stroke())
        if(ww>.035f && hh>.015f) line(x+.002f,y+.003f,x+ww-.002f,y+.003f,
            lerp(edge,Color.White,.20f).copy(alpha=.54f),.0014f)
    }
    fun oval(x:Float,y:Float,rx:Float,ry:Float,fill:Color,edge:Color?=null) {
        if(rx<=0f||ry<=0f) return
        drawOval(fill,p(x-rx,y-ry),Size(2*rx*s,2*ry*s))
        if(edge!=null)drawOval(edge,p(x-rx,y-ry),Size(2*rx*s,2*ry*s),style=stroke())
    }
    fun glow(x:Float,y:Float,r:Float,color:Color) {
        drawCircle(Brush.radialGradient(0f to lerp(color,Color.White,.28f).copy(alpha=.86f),
            .18f to color.copy(alpha=.67f),.51f to color.copy(alpha=.27f),1f to Color.Transparent,
            center=p(x,y),radius=s*r),s*r,p(x,y))
    }
    fun rosette(x:Float,y:Float,r:Float,detail:Int=8) {
        for(i in 0 until detail) {
            val a=i*2f*PI.toFloat()/detail
            oval(x+cos(a)*r*.58f,y+sin(a)*r*.58f,r*.34f,r*.34f,stone.copy(alpha=.28f),gold.copy(alpha=.75f))
        }
        drawCircle(gold.copy(alpha=.85f),r*s*.22f,p(x,y))
    }
    fun frieze(y:Float,half:Float,height:Float,count:Int,lotus:Boolean=false) {
        box(-half,y,2*half,height,dark.copy(alpha=.9f))
        for(i in 0 until count) {
            val x=-half+(i+.5f)*2*half/count
            if(lotus) rosette(x,y+height*.5f,min(height*.37f,half/count*.66f),6)
            else {
                val arch=path { m(x-half/count*.74f,y+height*.82f); l(x-half/count*.74f,y+height*.44f)
                    q(x,y+height*.02f,x+half/count*.74f,y+height*.44f)
                    l(x+half/count*.74f,y+height*.82f);close() }
                shape(arch,stone.copy(alpha=.26f),gold.copy(alpha=.65f),.0018f)
                oval(x,y+height*.51f,min(half/count*.22f,height*.14f),height*.17f,gold.copy(alpha=.5f))
            }
        }
        line(-half,y,half,y,stone.copy(alpha=.9f),.004f)
        line(-half,y+height,half,y+height,gold.copy(alpha=.8f),.003f)
    }
    fun pillar(x:Float,top:Float,bottom:Float,width:Float) {
        val hh=bottom-top
        box(x-width*.67f,top,width*1.34f,hh*.075f,stone.copy(alpha=.83f))
        box(x-width*.53f,top+hh*.075f,width*1.06f,hh*.09f,dark)
        val shaft=path { m(x-width*.38f,top+hh*.16f); q(x-width*.5f,top+hh*.48f,x-width*.34f,bottom-hh*.17f)
            l(x+width*.34f,bottom-hh*.17f);q(x+width*.5f,top+hh*.48f,x+width*.38f,top+hh*.16f);close() }
        drawPath(shaft,Brush.horizontalGradient(listOf(shade,stone.copy(alpha=.9f),dark),p(x-width*.5f,0f).x,p(x+width*.5f,0f).x))
        drawPath(shaft,gold.copy(alpha=.6f),style=stroke())
        for(i in 1..5) line(x-width*.27f+i*width*.09f,top+hh*.19f,x-width*.27f+i*width*.09f,bottom-hh*.2f,gold.copy(alpha=.23f),.0018f)
        for(i in 0..3) {
            box(x-width*(.42f+i*.052f),bottom-hh*.17f+i*hh*.04f,width*(.84f+i*.104f),hh*.04f,stone.copy(alpha=.58f))
        }
        rosette(x,top+hh*.12f,width*.23f,6)
    }
    fun niche(x:Float,top:Float,ww:Float,hh:Float,lit:Boolean=false) {
        val arch=path { m(x-ww*.5f,top+hh); l(x-ww*.5f,top+hh*.4f)
            b(x-ww*.47f,top+hh*.18f,x-ww*.18f,top+hh*.09f,x,top)
            b(x+ww*.18f,top+hh*.09f,x+ww*.47f,top+hh*.18f,x+ww*.5f,top+hh*.4f)
            l(x+ww*.5f,top+hh);close() }
        shape(arch,if(lit) dark.copy(alpha=.9f) else shade.copy(alpha=.85f),gold.copy(alpha=.83f),.0035f)
        if(lit) {
            glow(x,top+hh*.67f,ww*.78f,gold)
            val lamp=path { m(x-ww*.26f,top+hh*.79f); q(x,top+hh*.99f,x+ww*.26f,top+hh*.79f);close() }
            shape(lamp,stone)
            val flame=path { m(x,top+hh*.84f);b(x-ww*.15f,top+hh*.69f,x+ww*.03f,top+hh*.63f,x,top+hh*.5f)
                b(x+ww*.18f,top+hh*.66f,x+ww*.15f,top+hh*.80f,x,top+hh*.84f);close() }
            shape(flame,Color(0xFFFFCF78),Color(0xFFFFE9B1),.0015f)
        } else {
            oval(x,top+hh*.38f,ww*.15f,hh*.15f,stone.copy(alpha=.66f),gold.copy(alpha=.45f))
            val figure=path { m(x,top+hh*.5f); q(x-ww*.25f,top+hh*.65f,x-ww*.22f,top+hh*.86f)
                l(x+ww*.22f,top+hh*.86f);q(x+ww*.25f,top+hh*.65f,x,top+hh*.5f);close() }
            shape(figure,stone.copy(alpha=.5f),gold.copy(alpha=.5f),.0016f)
        }
    }

    val corridor = theme.id in setOf("temple-mandapa","temple-lamps","temple-sanctum")
    glow(0f,-.38f,.78f,gold)
    glow(0f,.26f,.68f,stone)
    if (corridor) {
        // Perspective corridor: converging floor/ceiling lines, receding stone pillars.
        val vanish= -.03f
        val floor=path { m(-.7f,.73f);l(-.07f,vanish);l(.07f,vanish);l(.7f,.73f);close() }
        drawPath(floor,Brush.verticalGradient(listOf(dark,stone.copy(alpha=.5f),shade),p(0f,vanish).y,p(0f,.73f).y))
        for(i in -7..7) line(i*.13f,.76f,i*.012f,vanish,gold.copy(alpha=.37f),.0025f)
        for(i in 1..11) {
            val t=i/11f;val d=t*t
            line(-.7f*d,vanish+.79f*d,.7f*d,vanish+.79f*d,gold.copy(alpha=.39f),.002f)
        }
        val ceiling=path { m(-.72f,-.94f);l(-.065f,-.14f);l(.065f,-.14f);l(.72f,-.94f);close() }
        drawPath(ceiling,Brush.verticalGradient(listOf(shade,stone.copy(alpha=.36f),dark),p(0f,-.94f).y,p(0f,-.14f).y))
        for(i in -7..7) line(i*.115f,-.94f,i*.01f,-.14f,stone.copy(alpha=.52f),.003f)
        // Shrine portal at the end of the hall.
        val sw=if(theme.id=="temple-sanctum").29f else .18f
        val sh=if(theme.id=="temple-sanctum").51f else .32f
        niche(0f,-sh*.74f,sw,sh,true)
        for(i in 0..3) {
            val radius=sw*(.57f+.14f*i)
            val frame=path { m(-radius,.12f+i*.028f);l(-radius,-sh*.34f)
                q(0f,-sh*(.85f+.14f*i),radius,-sh*.34f);l(radius,.12f+i*.028f) }
            drawPath(frame,gold.copy(alpha=.64f),style=stroke(.007f))
        }
        for(i in 0..3) box(-sw*(.62f+i*.12f),.14f+i*.024f,sw*(1.24f+i*.24f),.024f,stone.copy(alpha=.44f))
        for(i in 5 downTo 0) {
            val depth=1f-i*.145f
            val x=.055f+.43f*depth
            val top=-.14f-.68f*depth
            val bottom=.02f+.62f*depth
            val width=.025f+.087f*depth
            for(sign in listOf(-1f,1f)) pillar(sign*x,top,bottom,width)
            val beamHeight=.025f+.05f*depth
            box(-x-width*.7f,top-beamHeight,2*(x+width*.7f),beamHeight,stone.copy(alpha=.76f))
            rosette(0f,top-beamHeight*.55f,beamHeight*.30f,8)
            if(theme.id=="temple-lamps" || theme.id=="temple-sanctum") {
                for(sign in listOf(-1f,1f)) {
                    val lx=sign*(x-width*1.1f); val ly=bottom-.06f
                    glow(lx,ly-.035f,.09f+depth*.09f,gold)
                    oval(lx,ly,width*.46f,width*.17f,stone,gold)
                    val flame=path { m(lx,ly);q(lx-width*.30f,ly-width*.32f,lx,ly-width*.80f)
                        q(lx+width*.30f,ly-width*.30f,lx,ly);close() }
                    shape(flame,Color(0xFFFFCA75),Color(0xFFFFE5A4),.002f)
                }
            }
        }
        if(theme.id=="temple-mandapa") for(i in 1..6) {
            val r=.035f+i*.026f
            drawCircle(gold.copy(alpha=.52f),r*s,p(0f,-.49f),style=stroke())
            for(j in 0..7) {
                val angle=j*PI.toFloat()/4f
                rosette(cos(angle)*r,-.49f+sin(angle)*r*.6f,.012f,6)
            }
        }
    } else {
        val bottom=.51f
        // Layered platform and steps; broad landscape silhouette behind architecture.
        for(i in 0..3) {
            val y=bottom+.035f*i
            box(-.40f-i*.027f,y,.80f+i*.054f,.038f,stone.copy(alpha=.48f-i*.05f))
        }
        val baseY=.41f
        if(theme.id=="temple-hoysala") {
            // Alternating projections represent the stellate plan and horizontally stacked friezes.
            val star=path {
                for(i in 0..23) {
                    val angle=i*2f*PI.toFloat()/24f
                    val r=if(i%2==0).47f else .36f
                    val x=cos(angle)*r;val y=.43f+sin(angle)*r*.21f
                    if(i==0)m(x,y)else l(x,y)
                };close()
            }
            shape(star,stone.copy(alpha=.36f),gold,.004f)
            for(i in 0..5) frieze(.24f+i*.037f,.40f-i*.006f,.034f,15,i%2==0)
            for(i in -2..2) {
                val x=i*.137f
                pillar(x,.03f,.25f,.074f)
                niche(x,.055f,.077f,.145f)
            }
            frieze(-.005f,.39f,.045f,13,true)
            for(side in listOf(-1f,0f,1f)) {
                val tx=side*.24f;val scale=if(side==0f)1f else .68f
                for(i in 0..5) {
                    val half=(.12f-i*.017f)*scale
                    val y=-.006f-(i+1)*.067f*scale
                    val tier=path { m(tx-half,y+.063f*scale);l(tx-half*.76f,y)
                        l(tx+half*.76f,y);l(tx+half,y+.063f*scale);close() }
                    shape(tier,stone.copy(alpha=.55f),gold.copy(alpha=.8f))
                    for(j in -1..1) niche(tx+j*half*.52f,y+.014f*scale,half*.38f,.041f*scale)
                }
                oval(tx,-.43f*scale,.043f*scale,.025f*scale,stone,gold)
                line(tx,-.43f*scale,tx,-.47f*scale,gold,.004f)
            }
        } else if(theme.id=="temple-nagara") {
            frieze(.32f,.34f,.09f,9,true)
            for(x in listOf(-.24f,.24f)) pillar(x,.04f,.32f,.085f)
            niche(0f,.075f,.18f,.255f,true)
            val shikhara=path { m(-.32f,.05f);b(-.31f,-.20f,-.17f,-.44f,-.07f,-.63f)
                l(.07f,-.63f);b(.17f,-.44f,.31f,-.20f,.32f,.05f);close() }
            drawPath(shikhara,Brush.horizontalGradient(listOf(dark,stone.copy(alpha=.80f),dark),p(-.34f,0f).x,p(.34f,0f).x))
            drawPath(shikhara,gold,style=stroke(.005f))
            for(i in -4..4) {
                val scale=i/4f
                val rib=path { m(scale*.30f,.045f); b(scale*.28f,-.18f,scale*.16f,-.43f,scale*.063f,-.63f) }
                drawPath(rib,gold.copy(alpha=.66f),style=stroke(.004f))
            }
            for(i in 0..8) {
                val t=i/9f;val y=.04f-t*.66f;val half=.30f*(1f-t*.80f)
                val arch=path { m(-half,y); q(0f,y-.05f,half,y) }
                drawPath(arch,stone.copy(alpha=.85f),style=stroke(.005f))
            }
            oval(0f,-.66f,.11f,.039f,stone,gold)
            for(i in -5..5) line(i*.017f,-.685f,i*.019f,-.640f,gold.copy(alpha=.75f),.002f)
            oval(0f,-.715f,.027f,.032f,gold)
            line(0f,-.74f,0f,-.78f,gold,.004f)
        } else {
            val gopuram=theme.id=="temple-gopuram"
            frieze(.34f,.37f,.077f,11,true)
            niche(0f,.025f,.19f,.32f,true)
            for(x in listOf(-.27f,-.14f,.14f,.27f)) pillar(x,.045f,.34f,.064f)
            val levels=if(gopuram)8 else 7
            for(i in 0 until levels) {
                val t=i/levels.toFloat()
                val half=.39f*(1f-.76f*t)
                val y=.032f-(i+1)*.091f
                val topHalf=half*.85f
                val tier=path { m(-half,y+.081f);l(-topHalf,y);l(topHalf,y);l(half,y+.081f);close() }
                shape(tier,stone.copy(alpha=.45f+.16f*(i%2)),gold.copy(alpha=.85f),.003f)
                line(-half,y+.081f,half,y+.081f,gold,.005f)
                val count=max(3,13-i)
                for(j in 0 until count) {
                    val x=-topHalf+(j+.5f)*topHalf*2f/count
                    niche(x,y+.011f,topHalf*1.65f/count,.057f)
                }
            }
            val topY=.032f-levels*.091f
            if(gopuram) {
                val crown=path { m(-.13f,topY);q(-.15f,topY-.07f,-.10f,topY-.115f)
                    q(0f,topY-.08f,.10f,topY-.115f);q(.15f,topY-.07f,.13f,topY);close() }
                shape(crown,stone,gold,.005f)
                for(i in -3..3) {oval(i*.032f,topY-.105f,.014f,.021f,gold);line(i*.032f,topY-.12f,i*.032f,topY-.15f,gold,.002f)}
            } else {
                val crown=path { m(-.12f,topY);q(-.14f,topY-.05f,-.07f,topY-.10f)
                    q(0f,topY-.17f,.07f,topY-.10f);q(.14f,topY-.05f,.12f,topY);close() }
                shape(crown,stone,gold,.005f)
                oval(0f,topY-.145f,.025f,.033f,gold)
            }
        }
        // Tiny decorative foreground lamps, never animated.
        for(sign in listOf(-1f,1f)) {
            val lx=sign*.39f
            glow(lx,.5f,.14f,gold)
            oval(lx,.54f,.042f,.013f,stone,gold)
            val flame=path { m(lx,.54f);q(lx-.02f,.51f,lx,.465f);q(lx+.025f,.51f,lx,.54f);close() }
            shape(flame,Color(0xFFFFD18B),gold)
        }
    }
    // Quiet architectural frame and ornamentation that extend into margins.
    for(sign in listOf(-1f,1f)) {
        val x=sign*.46f
        line(x,-.78f,x,-.58f,stone.copy(alpha=.54f),.0025f)
        rosette(x,-.56f,.025f,8)
        line(x,.70f,x,.84f,stone.copy(alpha=.54f),.0025f)
    }
}
