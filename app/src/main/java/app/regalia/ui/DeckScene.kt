package app.regalia.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.domain.Track
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlin.math.*

internal val LocalCoverObscured=compositionLocalOf { false }

internal data class LightPair(val edge: Color,val opposite: Color)

@Composable internal fun deckColors(song: Track?): LightPair {
    val context=LocalContext.current
    val accent=Lilac
    val style=look
    val base=if(song==null) LightPair(Color(0xFF245FFE),Color(0xFFF55337))
        else LightPair(lerp(accent,Color(0xFFFF226E),.58f),lerp(accent,Color(0xFF8552FF),.82f))
    val target by produceState(base,song?.art,accent,style.artColors) {
        value=base
        val link=song?.art?.takeIf { it.isNotBlank() } ?: return@produceState
        if(!style.artColors) return@produceState
        val bitmap=context.imageLoader.execute(ImageRequest.Builder(context).data(link)
            .size(144).allowHardware(false).build()).drawable?.toBitmap() ?: return@produceState
        value=withContext(Dispatchers.Default) {
            val palette=Palette.from(bitmap).maximumColorCount(18).generate()
            val picks=palette.swatches.filter { it.hsl[1]>.32f && it.hsl[2] in 0.14f..0.87f }
                .sortedByDescending { it.population*(.3f+it.hsl[1]) }
            if (picks.isEmpty()) return@withContext base
            val dominant=picks.first().hsl[0]
            val second=picks.firstOrNull {
                val dist=abs(it.hsl[0]-dominant)
                min(dist,360-dist)>58f
            }?.hsl?.get(0) ?: ((dominant+316f)%360f)
            LightPair(Color.hsl(dominant,.91f,.58f),Color.hsl(second,.93f,.58f))
        }
    }
    val a by animateColorAsState(target.edge,tween(if(style.motion) 720 else 0),label="edge")
    val b by animateColorAsState(target.opposite,tween(if(style.motion) 850 else 0),label="haze")
    return LightPair(a,b)
}

@RequiresApi(33)
internal class DeckShader(code: String) {
    private val shader=RuntimeShader(code)
    private val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    fun draw(canvas: android.graphics.Canvas,center: Offset,side: Float,colors: LightPair,phase: Float,
             level: Float,playing: Boolean,intensity: Float) {
        fun rgb(name: String,c: Color) = shader.setFloatUniform(name,c.red,c.green,c.blue)
        shader.setFloatUniform("origin",center.x,center.y)
        shader.setFloatUniform("scale",side*.745f)
        shader.setFloatUniform("time",phase)
        shader.setFloatUniform("reaction",level,level*.46f,level*.34f,0f)
        shader.setFloatUniform("playback",if(playing) 1f else 0f)
        shader.setFloatUniform("lineExposure",1.58f)
        shader.setFloatUniform("fieldScale",1f+level*.045f)
        shader.setFloatUniform("contour",1f)
        rgb("primary",colors.edge)
        rgb("secondary",colors.opposite)
        rgb("highlight",lerp(colors.edge,Color.White,.53f))
        paint.shader=shader
        paint.alpha=(intensity*255).roundToInt().coerceIn(0,255)
        val r=side*1.22f
        canvas.drawRect(center.x-r,center.y-r,center.x+r,center.y+r,paint)
    }
}

// Software canvas and Android 8–12 use layered, softly lit curves with the same three-lobe motion.
private fun DrawScope.drawContour(side: Float,colors: LightPair,time: Float,level: Float,intensity: Float) {
    val a=colors.edge
    val b=colors.opposite
    val angle=time*.46f
    fun ribbon(inner: Boolean): Path {
        val path=Path()
        repeat(133) { i ->
            val t=(i*2.0*PI/132).toFloat()
            val r=if(!inner) .609f+.085f*sin(t*3+angle+.4f)+.041f*sin(t*5-angle*.76f+1.6f)+
                .016f*sin(t*9+angle*.72f) else .583f+.115f*sin(t*3+angle+.9f)+.047f*cos(t*4-angle)
            val x=center.x+side*(r*(1.015f+level*.04f)*cos(t)+.026f*sin(t*3+angle))
            val y=center.y+side*(r*.917f*sin(t)+.037f*cos(t*2-angle))
            if(i==0) path.moveTo(x,y) else path.lineTo(x,y)
        }
        path.close()
        return path
    }
    val rim=Brush.sweepGradient(0f to a,.17f to lerp(a,b,.65f),.31f to b.copy(.35f),
        .49f to b,.64f to lerp(b,Color.White,.28f),.77f to a.copy(.48f),1f to a,center=center)
    val main=ribbon(false)
    val inner=ribbon(true)
    drawPath(main,rim,alpha=.108f*intensity)
    // Wide scatter, coloured falloff and a bright narrow ridge. Positions are continuous at the seam.
    for(i in 16 downTo 1) {
        val width=side*(.004f+i*i*.00145f)
        val alpha=(.016f+.16f*exp(-i*.37f))*intensity
        drawPath(main,rim,alpha=alpha,style=Stroke(width,join=StrokeJoin.Round))
        if (i%2==1) drawPath(inner,rim,alpha=alpha*.57f,style=Stroke(width*.71f,join=StrokeJoin.Round))
    }
    drawPath(main,rim,alpha=.40f*intensity,style=Stroke(side*.0045f,join=StrokeJoin.Round))
}

@Composable internal fun DeckArtwork(song: Track?,side: Dp,playing: Boolean,coverModifier: Modifier=Modifier) {
    val style=look
    val colors=deckColors(song)
    val context=LocalContext.current
    val active=style.motion && style.artColors && style.glow>0 && playing && !LocalCoverObscured.current
    val time=if(active) rememberInfiniteTransition(label="flow").animateFloat(0f,20f,
        infiniteRepeatable(tween(26500,easing=LinearEasing),RepeatMode.Reverse),label="contour")
        else remember { mutableFloatStateOf(1.34f) }
    val samples by vm.wave.collectAsStateWithLifecycle()
    val position=vm.player.position.collectAsStateWithLifecycle()
    val shader=remember {
        if(Build.VERSION.SDK_INT>=33) runCatching {
            DeckShader(context.resources.openRawResource(R.raw.deck_scene).bufferedReader().use { it.readText() })
        }.getOrNull() else null
    }
    val strength=(style.glow/100f)*(if(Ink.luminance()>.5f) .70f else 1f)
    val shape=RoundedCornerShape(radius)
    Box(Modifier.fillMaxWidth().height(side),contentAlignment=Alignment.Center) {
        if(style.artColors && strength>0) Canvas(Modifier.matchParentSize()) {
            val length=side.toPx()
            val p=position.value
            val i=(p.elapsed.toDouble()/p.duration.coerceAtLeast(1)*samples.size).toInt()
            val level=if(active) samples.getOrNull(i) ?: .18f else 0f
            val t=time.value
            fun scatter(c: Color,x: Float,y: Float,r: Float,alpha: Float) {
                val target=center+Offset(length*x,length*y)
                drawCircle(Brush.radialGradient(0f to c.copy(alpha*strength),.50f to c.copy(.15f*strength),
                    1f to Color.Transparent,center=target,radius=length*r),length*r,target)
            }
            scatter(colors.edge,.30f,-.11f,.76f,.48f)
            scatter(colors.opposite,-.28f,.13f,.72f,.41f)
            val native=drawContext.canvas.nativeCanvas
            if (Build.VERSION.SDK_INT>=33 && shader!=null && native.isHardwareAccelerated) {
                shader.draw(native,center,length,colors,t,level,active,strength)
            } else drawContour(length,colors,t,level,strength)
        }
        val deckScale by animateFloatAsState(
            if (playing) 1f else 0.93f,
            if (style.motion) smoothSpring() else snap(),
            label = "deckArtScale"
        )
        Box(Modifier.size(side).graphicsLayer { scaleX = deckScale; scaleY = deckScale }
            .then(coverModifier).shadow(if(playing) 24.dp else 12.dp,shape).clip(shape).alpha(style.coverOpacity/100f)) {
            if(style.motion) androidx.compose.animation.Crossfade(song,Modifier.matchParentSize(),tween(315),label="sleeve") {
                MixArtwork(it,Modifier.fillMaxSize())
            } else MixArtwork(song,Modifier.matchParentSize())
            Box(Modifier.matchParentSize().border(1.dp,Brush.linearGradient(listOf(Color.White.copy(.32f),
                Color.White.copy(.05f),Color.White.copy(.17f))),shape))
        }
    }
}
