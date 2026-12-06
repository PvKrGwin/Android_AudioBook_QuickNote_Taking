package com.praveen.ridernotes.appearance

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.*
import kotlin.random.Random

/** Compact visual chapters; phrases are descriptive, not fabricated quotations. */
data class StoryChapter(val heading:String, val signature:String, val note:String, val diagram:String)
object ThemeStories {
    val chapters = mapOf(
        "tesla" to StoryChapter("Wireless energy", "AC  ~  electromagnetic fields", "Wardenclyffe · induction · alternating current", "electric"),
        "einstein" to StoryChapter("Space and time", "E = mc²", "Relativity · light quanta · curved space-time", "gravity"),
        "raman" to StoryChapter("The colour of scattered light", "Δν  ·  Raman shift", "Incident light · molecular vibrations · spectra", "spectrum"),
        "chandrasekhar" to StoryChapter("The fate of stars", "M ≈ 1.4 M☉", "White dwarfs · stellar structure · mass limit", "star"),
        "khorana" to StoryChapter("The language of life", "AUG  •  UUU  •  GGC", "Genetic code · synthetic nucleic acids", "genetics"),
        "ramakrishnan" to StoryChapter("Molecular machinery", "mRNA  →  protein", "Ribosome · translation · structural biology", "ribosome"),
        "jc-bose" to StoryChapter("Invisible waves and living plants", "Radio waves · plant response", "Instruments · crescograph · experimental science", "plant"),
        "sn-bose" to StoryChapter("The statistics of light", "Bose–Einstein statistics", "Quantum states · indistinguishable particles", "quantum"),
        "bhabha" to StoryChapter("Particles from the cosmos", "e⁻  +  e⁺", "Cosmic rays · particle physics · research", "tracks"),
        "sarabhai" to StoryChapter("Space for society", "Earth  •  satellite  •  signal", "Space research · communication · education", "satellite"),
        "kalam" to StoryChapter("The flight of an idea", "Flight  →  orbit", "Aerospace engineering · students · learning", "rocket"),
        "ramanujan" to StoryChapter("The beauty of numbers", "1729 = 1³ + 12³ = 9³ + 10³", "Partitions · infinite series · notebooks", "notebook"),
        "aryabhata" to StoryChapter("Mathematics of the sky", "π ≈ 3.1416", "Astronomy · rotation · trigonometry", "astronomy"),
        "brahmagupta" to StoryChapter("The power of zero", "0  ·  negative numbers", "Arithmetic · algebra · cyclic quadrilaterals", "geometry"),
        "bhaskara" to StoryChapter("Learning through numbers", "Līlāvatī  ·  algebra", "Arithmetic problems · astronomy", "notebook"),
        "madhava" to StoryChapter("An infinity of terms", "π/4 = 1 − 1/3 + 1/5 − …", "Infinite series · trigonometry · Kerala school", "series"),
        "da-vinci" to StoryChapter("Art and observation", "Proportion  ·  invention", "Geometry · anatomy studies · flight sketches", "invention"),
        "newton" to StoryChapter("Motion and universal law", "F = ma", "Gravitation · optics · calculus", "orbit"),
        "schrodinger" to StoryChapter("Waves of possibility", "iℏ ∂ψ/∂t = Ĥψ", "Wave mechanics · quantum states", "wave"),
        "bohr" to StoryChapter("The quantum atom", "ΔE = hν", "Energy levels · spectral emission", "atom"),
        "noether" to StoryChapter("Symmetry and conservation", "Symmetry  ↔  conserved quantity", "Algebra · invariance · mathematical physics", "symmetry"),
        "euler" to StoryChapter("Mathematics in harmony", "exp(iπ) + 1 = 0", "Analysis · graphs · number theory", "graph"),
        "gauss" to StoryChapter("Measure and discover", "Gaussian distribution", "Number theory · geometry · least squares", "bell"),
        "shankara" to StoryChapter("Advaita Vedānta", "Non-duality", "Upaniṣads · commentary · inquiry", "one-light"),
        "ramanuja" to StoryChapter("Viśiṣṭādvaita Vedānta", "Qualified non-duality", "Devotion · scripture · unity with distinction", "tree"),
        "madhva" to StoryChapter("Dvaita Vedānta", "Difference and devotion", "Distinct realities · scriptural reasoning", "lamps"),
        "vyasa" to StoryChapter("A tradition of knowledge", "Veda  •  Itihāsa  •  wisdom", "Traditional sage · manuscripts · storytelling", "manuscript")
    )
    fun chapter(id:String)=chapters[id]

    /** Lower-right on both aspect ratios; retain earlier approximate visual scale. */
    fun portraitWidth(wide:Boolean)=if(wide) .56f else .78f
    fun portraitHeight(wide:Boolean)=if(wide) .69f else .59f
    const val PORTRAIT_OPACITY=.73f
    const val DIVINE_OPACITY=.86f
}

/** Independent secondary art, in the wallpaper only. No UI, hit targets, or moving effects. */
internal fun DrawScope.drawStoryChapter(theme:ArtTheme, measurer:TextMeasurer) {
    val story = ThemeStories.chapter(theme.id) ?: return
    val w=size.width
    val h=size.height
    val s=min(w,h)
    if(s<12f) return
    val wide=w>h*1.12f
    val ink=Color(theme.accent)
    val gold=Color(theme.highlight)
    val ice=Color(0xFFF2F7FF)
    val base=Color(theme.base)
    val ox=w*if(wide).29f else .33f
    val oy=h*if(wide).56f else .40f
    val d=s*if(wide).38f else .46f
    fun p(x:Float,y:Float)=Offset(ox+x*d,oy+y*d)
    fun stroke(v:Float)=Stroke(max(1f,s*v),cap=StrokeCap.Round)
    fun line(x:Float,y:Float,x2:Float,y2:Float,col:Color=ink,width:Float=.0028f) {
        drawLine(col,p(x,y),p(x2,y2),s*width,StrokeCap.Round)
    }
    fun glow(origin:Offset,r:Float,col:Color) {
        drawCircle(Brush.radialGradient(listOf(col.copy(alpha=.6f),col.copy(alpha=.13f),Color.Transparent),
            center=origin,radius=s*r),s*r,origin)
    }
    fun luminous(path:Path,col:Color=ink,width:Float=.0035f) {
        drawPath(path,col.copy(alpha=.14f),style=stroke(width*5f))
        drawPath(path,col.copy(alpha=.38f),style=stroke(width*2.2f))
        drawPath(path,col.copy(alpha=.96f),style=stroke(width))
    }
    fun curve(points:List<Offset>,col:Color=ink,width:Float=.0035f) {
        if(points.isEmpty())return
        val path=Path().apply { moveTo(points[0].x,points[0].y);points.drop(1).forEach { lineTo(it.x,it.y) } }
        luminous(path,col,width)
    }
    fun circle(x:Float,y:Float,r:Float,col:Color=gold) {
        glow(p(x,y),r*d/s*2.4f,col)
        drawCircle(col,r*d,p(x,y))
    }
    fun rings(x:Float,y:Float,r:Float,count:Int,col:Color=ink) {
        for(i in 1..count) drawCircle(col.copy(alpha=.25f+.55f*i/count),r*d*i/count,p(x,y),style=stroke(.002f))
    }
    fun ell(x:Float,y:Float,rx:Float,ry:Float,col:Color) {
        drawOval(col.copy(alpha=.76f),p(x-rx,y-ry),Size(rx*2*d,ry*2*d),style=stroke(.0025f))
    }
    fun label(value:String, x:Float,y:Float,font:Float,col:Color,alpha:Float=1f,weight:FontWeight=FontWeight.Normal) {
        val fs=max(7f,font*s/density/fontScale)
        val style=TextStyle(color=col.copy(alpha=alpha),fontSize=fs.sp,fontWeight=weight)
        drawText(measurer,value,topLeft=Offset(x,y),style=style,softWrap=false,maxLines=1)
    }
    val rng=Random(theme.id.hashCode()+87)
    // Local wash connects the portrait to the diagram without an opaque rectangular plate.
    glow(Offset(w*.78f,h*.77f),.68f,ink)
    glow(p(-.28f,-.2f),.48f,gold.copy(alpha=.7f))
    when(story.diagram) {
        "electric" -> {
            // The main Wardenclyffe structure is painted by paintTheme. Add coils and AC trace.
            for(i in 0..8) ell(-.22f,.72f,.28f,.07f+i*.014f,ink)
            curve((0..180).map { val t=it/180f;p(-.72f+1.44f*t,.94f+.105f*sin(t*7f*PI.toFloat())) },gold,.004f)
            for(i in 0..5) circle(-.55f+i*.15f,.67f,.012f,ice)
        }
        "gravity","orbit","astronomy","satellite" -> {
            val star=if(story.diagram=="satellite")Color(0xFF66C9E9)else gold
            glow(p(-.20f,.02f),.27f,star)
            drawCircle(Brush.radialGradient(listOf(ice,star,base),center=p(-.23f,-.04f),radius=d*.28f),d*.16f,p(-.20f,.02f))
            for(i in 1..5) ell(-.2f,.02f,.16f+i*.12f,.09f+i*.052f,ink)
            val a=.5f
            circle(.34f,-.25f,.046f,ice)
            if(story.diagram=="satellite") {
                val c=p(.34f,-.25f)
                drawRect(gold,c-Offset(d*.035f,d*.055f),Size(d*.07f,d*.11f))
                for(sign in listOf(-1f,1f)) {
                    drawRect(ink.copy(alpha=.8f),c+Offset(sign*d*.08f-d*.055f,-d*.04f),Size(d*.11f,d*.08f))
                    for(j in 0..3)line(.34f+sign*.08f-.045f+j*.03f,-.29f,.34f+sign*.08f-.045f+j*.03f,-.21f,ice,.0015f)
                }
                rings(.34f,-.25f,.35f,4,gold)
            } else if(story.diagram=="orbit") {
                // Apple and curved trajectory are iconographic, not a reconstruction.
                drawCircle(Color(0xFFFF7754),d*.055f,p(-.52f,-.48f))
                line(-.52f,-.52f,-.50f,-.59f,gold,.004f)
                curve((0..50).map { val t=it/50f;p(-.52f+.18f*t,-.45f+.55f*t*t) },gold,.003f)
            } else if(story.diagram=="gravity") {
                for(i in -4..4) curve((0..100).map {
                    val t=it/100f; val x=-.77f+1.54f*t
                    p(x,.40f+i*.085f+.23f*exp(-x*x*10f)*(1f-abs(i)/6f))
                },ink.copy(alpha=.7f),.0019f)
            }
        }
        "spectrum" -> {
            for(i in 0..6) {
                val colors=listOf(Color(0xFFFF637A),Color(0xFFFFAD67),Color(0xFFFFE675),Color(0xFF86F7B1),Color(0xFF69E3FF),Color(0xFF9EADFF),Color(0xFFE0A0FF))
                val x=-.64f+i*.20f
                line(x,.51f,x,.84f-(i%3)*.06f,colors[i],.008f)
                glow(p(x,.62f),.095f,colors[i])
            }
            line(-.74f,.85f,.74f,.85f,ice,.002f)
            line(-.74f,.46f,-.74f,.85f,ice,.002f)
        }
        "star" -> {
            for(i in 0..4) {
                val x=-.68f+i*.31f;val r=.125f-i*.013f
                glow(p(x,.63f),.14f,if(i<2)gold else ink)
                drawCircle(Brush.radialGradient(listOf(ice,if(i<2)gold else ink,base),center=p(x,.63f),radius=d*r),d*r,p(x,.63f))
                if(i<4) line(x+r,.63f,x+.31f-r,.63f,ice,.002f)
            }
        }
        "genetics","ribosome" -> {
            for(i in 0..6) {
                val x=-.71f+i*.23f
                val col=if(i%2==0)ink else gold
                drawCircle(col.copy(alpha=.35f),d*.075f,p(x,.64f))
                circle(x,.64f,.026f,col)
                if(i<6)line(x,.64f,x+.23f,.64f,ice,.002f)
            }
            if(story.diagram=="ribosome") {
                ell(-.12f,.62f,.34f,.23f,gold)
                ell(-.12f,.70f,.45f,.13f,ink)
                curve((0..120).map{val t=it/120f;p(-.75f+1.5f*t,.81f+sin(t*12f)*.04f)},gold,.003f)
            } else for(i in 0..4) {
                line(-.60f+i*.28f,.49f,-.60f+i*.28f,.79f,gold.copy(alpha=.75f),.003f)
            }
        }
        "plant" -> {
            val stem=Path().apply{moveTo(p(-.12f,.85f).x,p(-.12f,.85f).y);quadraticBezierTo(p(-.42f,.4f).x,p(-.42f,.4f).y,p(.15f,.07f).x,p(.15f,.07f).y)}
            luminous(stem,Color(0xFF7CFFC2),.006f)
            for(i in 0..3) {
                val x=-.18f+i*.09f;val y=.67f-i*.14f; val sign=if(i%2==0)-1f else 1f
                val leaf=Path().apply{moveTo(p(x,y).x,p(x,y).y);quadraticBezierTo(p(x+sign*.35f,y-.23f).x,p(x+sign*.35f,y-.23f).y,p(x+sign*.40f,y-.09f).x,p(x+sign*.40f,y-.09f).y);quadraticBezierTo(p(x+sign*.23f,y+.08f).x,p(x+sign*.23f,y+.08f).y,p(x,y).x,p(x,y).y);close()}
                drawPath(leaf,Color(0xFF68CFA0).copy(alpha=.36f));luminous(leaf,ink,.0025f)
            }
            curve((0..80).map {val t=it/80f;p(-.7f+1.4f*t,.91f-.17f*t-.05f*sin(t*15))},gold)
        }
        "quantum","tracks","atom" -> {
            for(i in 0..4) {
                val ang=i*PI.toFloat()/5f
                curve((0..90).map {j->val t=j*2f*PI.toFloat()/90f;val x=cos(t)*.67f;val y=sin(t)*.23f
                    p(cos(ang)*x-sin(ang)*y,sin(ang)*x+cos(ang)*y+.1f)},if(i%2==0)ink else gold,.0027f)
            }
            circle(0f,.1f,.075f,gold)
            if(story.diagram=="tracks")for(i in 0..5) {
                val angle=rng.nextFloat()*2*PI.toFloat()
                curve((0..45).map {j-> val t=j/45f; p(cos(angle+t*.7f)*t*.8f,sin(angle+t*.7f)*t*.8f+.1f)},if(i%2==0)ice else ink,.0022f)
            }
        }
        "rocket" -> {
            val points=(0..60).map {val t=it/60f;p(-.63f+.8f*t,-.1f+.82f*(1-t)*(1-t))}
            curve(points,gold,.004f)
            val tip=p(.17f,-.1f)
            drawCircle(ice,d*.04f,tip);glow(tip,.16f,ice)
            for(i in 0..5) circle(-.63f+i*.09f,.78f-i*.075f,.012f,gold)
        }
        "notebook","manuscript","invention" -> {
            val page=Path().apply{
                moveTo(p(-.73f,.45f).x,p(-.73f,.45f).y)
                quadraticBezierTo(p(-.32f,.31f).x,p(-.32f,.31f).y,p(0f,.53f).x,p(0f,.53f).y)
                quadraticBezierTo(p(.31f,.31f).x,p(.31f,.31f).y,p(.73f,.45f).x,p(.73f,.45f).y)
                lineTo(p(.65f,.91f).x,p(.65f,.91f).y)
                quadraticBezierTo(p(.32f,.80f).x,p(.32f,.80f).y,p(0f,.99f).x,p(0f,.99f).y)
                quadraticBezierTo(p(-.32f,.80f).x,p(-.32f,.80f).y,p(-.65f,.91f).x,p(-.65f,.91f).y);close()
            }
            drawPath(page,gold.copy(alpha=.12f));luminous(page,gold,.0029f)
            line(0f,.53f,0f,.99f,gold,.003f)
            for(i in 0..5) for(sign in listOf(-1f,1f)) {
                line(sign*.57f,.49f+i*.06f,sign*.10f,.55f+i*.06f,ice.copy(alpha=.58f),.0016f)
            }
            if(story.diagram=="invention"){
                rings(0f,-.04f,.48f,3,gold)
                for(i in 0..7){ val angle=i*PI.toFloat()/4f;line(0f,-.04f,cos(angle)*.48f,sin(angle)*.48f-.04f,ice,.002f) }
            }
        }
        "geometry","symmetry","graph" -> {
            val points=listOf(p(-.58f,-.3f),p(.55f,-.18f),p(.64f,.59f),p(-.36f,.79f),p(-.58f,-.3f))
            curve(points,gold,.004f)
            for(i in 0..3) { circle((points[i].x-ox)/d,(points[i].y-oy)/d,.023f,ice)
                for(j in i+1..3)drawLine(ink.copy(alpha=.7f),points[i],points[j],s*.0025f) }
            if(story.diagram=="symmetry") {line(0f,-.69f,0f,.91f,gold,.003f);for(i in 1..4)ell(0f,.08f,i*.13f,i*.16f,ink)}
        }
        "series","wave","bell" -> {
            line(-.75f,.8f,.75f,.8f,ice,.002f);line(-.75f,-.38f,-.75f,.8f,ice,.002f)
            for(i in 0..2) curve((0..160).map {j->
                val t=j/160f;val x=1.5f*t-.75f
                val y=when(story.diagram){
                    "bell"->.8f-.8f*exp(-x*x*(5f+i*3f))
                    "series"->.1f+.55f*exp(-t*(1f+i))*cos(t*PI.toFloat()*(4f+i))
                    else->.15f+.26f*sin(t*(7f+i)*PI.toFloat())*exp(-x*x*(2f+i))
                };p(x,y)
            },if(i==1)gold else ink,.003f)
        }
        "one-light","lamps","tree" -> {
            fun lamp(x:Float,y:Float,r:Float) {
                glow(p(x,y-r*.55f),r*d/s*3f,gold)
                val flame=Path().apply{moveTo(p(x,y).x,p(x,y).y)
                    quadraticBezierTo(p(x-r*.5f,y-r*.45f).x,p(x-r*.5f,y-r*.45f).y,p(x,y-r*1.35f).x,p(x,y-r*1.35f).y)
                    quadraticBezierTo(p(x+r*.5f,y-r*.4f).x,p(x+r*.5f,y-r*.4f).y,p(x,y).x,p(x,y).y);close()}
                drawPath(flame,Brush.verticalGradient(listOf(ice,gold,Color(0xFFFF9E65)),p(x,y-r*1.4f).y,p(x,y).y))
                ell(x,y+.04f,r*.8f,r*.2f,gold)
            }
            if(story.diagram=="one-light") {
                lamp(0f,.48f,.19f)
                for(i in 1..4)ell(0f,.75f,.12f*i,.036f*i,gold.copy(alpha=.7f))
                for(i in -4..4)line(0f,.15f,i*.15f,-.4f,ink.copy(alpha=.55f),.002f)
            }else if(story.diagram=="lamps") {
                lamp(-.43f,.67f,.13f);lamp(0f,.42f,.16f);lamp(.43f,.67f,.13f)
                line(-.43f,.78f,.43f,.78f,gold,.003f)
            }else{
                line(0f,.8f,0f,-.12f,gold,.009f)
                for(i in -3..3) {
                    val x=i*.22f;line(0f,.3f,x,-.32f+abs(i)*.055f,gold,.0035f)
                    circle(x,-.35f+abs(i)*.055f,.045f,ink)
                }
                rings(0f,.1f,.68f,3,gold)
            }
        }
    }
    // A restrained, glowing inscription in the upper-left; these are background art, not app controls.
    // Font size scales to the shorter dimension so neither tiny previews nor wide windows clip.
    val x=w*.07f
    val y=h*.14f
    label(story.heading,x,y,.045f,gold,.86f,FontWeight.SemiBold)
    val signatureSize=if(story.signature.length>25).043f else if(story.signature.length>15).055f else .076f
    glow(Offset(w*.26f,y+s*.12f),.28f,ink.copy(alpha=.65f))
    label(story.signature,x,y+s*.074f,signatureSize,ice,.96f,FontWeight.Bold)
    label(story.note,x,y+s*(.09f+signatureSize),.027f,ink,.77f)
}
