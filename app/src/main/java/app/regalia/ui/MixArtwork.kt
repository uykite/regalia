package app.regalia.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.data.Look
import app.regalia.domain.Track
import app.regalia.domain.highResArtworkUrl
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable internal fun mixFeed(id: String): Feed {
    val model=vm
    val feed by remember(model,id) { model.mixState(id) }.collectAsStateWithLifecycle()
    LaunchedEffect(model,id) { model.openMood(id) }
    return feed
}

@Composable internal fun mixLead(id: String): Track? =
    if(id=="daily") vm.daily.collectAsStateWithLifecycle().value.firstOrNull() else mixFeed(id).items.firstOrNull()

// Never use a later track, a stock picture or the uploader's avatar as the cover of a mix.
@Composable internal fun MixArtwork(lead: Track?,mod: Modifier,corner: Dp=radius) {
    val surface=Panel
    val tint=Lilac
    Box(mod.testTag("mix-cover-"+(lead?.id ?: "empty")).clip(RoundedCornerShape(corner))
        .background(Brush.linearGradient(listOf(lerp(surface,tint,.16f),surface,lerp(surface,Ink,.56f)))),
        contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.Album,null,Modifier.fillMaxSize(.38f),tint=White.copy(.22f))
        if(!lead?.art.isNullOrBlank()) key(lead.art) {
            val context=LocalContext.current
            val upgraded = remember(lead.art) { highResArtworkUrl(lead.art) }
            // Every copy of the sleeve uses the same Coil key and high-res bitmap with original fallback.
            // A transient CDN error should not leave the main cover blank until the user taps Play.
            val image by produceState<ImageBitmap?>(null, upgraded, lead.art) {
                val urls = listOf(upgraded, lead.art).filter { it.isNotBlank() }.distinct()
                for (candidate in urls) {
                    val request = ImageRequest.Builder(context)
                        .data(candidate)
                        .size(512)
                        .allowHardware(false)
                        .build()
                    repeat(2) { attempt ->
                        if (attempt > 0) delay(700)
                        val result = context.imageLoader.execute(request).drawable
                        if (result != null) {
                            value = withContext(Dispatchers.Default) {
                                result.toBitmap().asImageBitmap()
                            }
                            return@produceState
                        }
                    }
                }
            }
            image?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    modifier = Modifier.matchParentSize().testTag("loaded-cover-"+lead.id),
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High
                )
            }
        }
    }
}

internal fun Look.lightStrength() = if(artColors) glow/100f else 0f

@Composable internal fun EdgeLighting(strong: Boolean) {
    val accent=Lilac
    val dark=Ink.luminance()<.42f
    val targetIntensity=look.lightStrength()*(if(dark) 1f else .50f)*
        (if(look.walls.isEmpty()) 1f else .45f)*(if(strong) 1f else .62f)
    val intensity by animateFloatAsState(
        targetValue = targetIntensity,
        animationSpec = if (look.motion) tween(420, easing = FastOutSlowInEasing) else snap(),
        label = "edgeLight"
    )
    if(intensity<=0.005f) return
    Canvas(Modifier.fillMaxSize()) {
        val w=size.width
        val spread=minOf(w,548.dp.toPx())
        fun light(c: Color,x: Float,y: Float,r: Float,alpha: Float) {
            val anchor=Offset(x*w,y*spread)
            drawCircle(Brush.radialGradient(0f to c.copy(alpha*intensity),
                .45f to c.copy(alpha*.39f*intensity),1f to c.copy(0f),center=anchor,radius=r*spread),
                r*spread,anchor)
        }
        light(accent,.06f,-.05f,.79f,.38f)
        light(lerp(accent,Color(0xFF992761),.64f),.7f,-.28f,.88f,.24f)
        light(Color(0xFF6655BA),1.04f,.46f,.64f,.16f)
    }
}

// The grooves and reflections belong to the record behind the real cover, not to the image itself.
@Composable internal fun Vinyl(mod: Modifier,tint: Color) {
    Canvas(mod) {
        val r=size.minDimension*.5f
        val black=Color(0xFF08080B)
        drawCircle(Brush.sweepGradient(0f to black,.085f to Color(0xFF29282C),.14f to Color(0xFF111116),
            .33f to black,.55f to Color(0xFF37353C),.68f to black,.8f to Color(0xFF191A20),
            .87f to Color(0xFF57555E),.94f to Color(0xFF16151A),1f to black))
        for(i in 0 until 29) drawCircle(Color.White.copy(if(i%6==0) .16f else .064f),
            r*(.96f-i*.0205f),style=Stroke(r*.0068f))
        drawCircle(Color.White.copy(.31f),r*.991f,style=Stroke(r*.012f))
        drawCircle(tint,r*.328f)
        drawCircle(black,r*.061f)
    }
}
