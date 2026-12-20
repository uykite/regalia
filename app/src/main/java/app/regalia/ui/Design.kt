package app.regalia.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.domain.Track
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlin.math.*

internal val LocalVM = staticCompositionLocalOf<MusicViewModel> { error("Missing view model") }
internal val LocalActions = staticCompositionLocalOf<Actions> { error("Missing navigation") }
internal val vm @Composable get() = LocalVM.current
internal val actions @Composable get() = LocalActions.current
@Composable internal fun Modifier.glass(radius: Dp = 22.dp, fill: Color = White.copy(.059f)) =
    this.clip(RoundedCornerShape(radius)).background(fill).border(1.dp,Edge,RoundedCornerShape(radius))

@Composable internal fun Label(value: String, size: Int = 15, color: Color = White,
                              weight: FontWeight = FontWeight.Normal, lines: Int = 1,
                              modifier: Modifier = Modifier) {
    Text(value,modifier,color,size.sp,fontFamily=uiFont,fontWeight=weight,maxLines=lines,overflow=TextOverflow.Ellipsis,
        lineHeight=(size * 1.31f).sp, letterSpacing=(if(size > 20) -.81 else -.18).sp)
}
@Composable internal fun Glyph(icon: ImageVector, label: Int, tint: Color = White, size: Dp = 23.dp,
                              modifier: Modifier = Modifier) =
    Icon(LineIcons.resolve(icon),stringResource(label),modifier.size(size),tint=tint)

@Composable internal fun Action(icon: ImageVector, label: Int, tint: Color = White, size: Dp = 23.dp,
                               modifier: Modifier = Modifier, click: () -> Unit) {
    val interaction=remember { MutableInteractionSource() }
    IconButton(onClick=click,modifier=modifier.pressScale(interaction),interactionSource=interaction) {
        if (look.motion) androidx.compose.animation.Crossfade(icon,animationSpec=tween(145),label="icon") {
            Glyph(it,label,tint,size)
        } else Glyph(icon,label,tint,size)
    }
}

@Composable internal fun TitleBar(title: String, back: Boolean = false, right: @Composable RowScope.() -> Unit = {}) {
    val nav = actions
    Row(Modifier.fillMaxWidth().padding(start=if(back) 6.dp else 20.dp,end=12.dp,top=14.dp,bottom=15.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if (back) Action(Icons.AutoMirrored.Rounded.ArrowBack,R.string.back) { nav.back() }
        Label(title,if(back) 23 else 31,weight=FontWeight.Bold,modifier=Modifier.weight(1f))
        right()
    }
}
@Composable internal fun Section(title: String, more: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start=20.dp,end=14.dp,top=23.dp,bottom=13.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Label(title,22,weight=FontWeight.ExtraBold,modifier=Modifier.weight(1f),lines=2)
        if (more != null) Box(Modifier.clip(CircleShape).clickable(onClick=more).padding(horizontal=8.dp,vertical=5.dp)) {
            Label(stringResource(R.string.see_all),14,Lilac,FontWeight.Medium)
        }
    }
}

@Composable internal fun Pill(text: String, selected: Boolean = false, icon: ImageVector? = null,
                             modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg by animateColorAsState(if(selected) Lilac else White.copy(.09f),label="pill")
    val fg = if (selected) AccentDark else White
    Row(modifier.clip(CircleShape).background(bg).pressClick(.96f,onClick)
        .padding(horizontal=15.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.Center) {
        if (icon != null) { Icon(icon,null,Modifier.size(18.dp),tint=fg); Spacer(Modifier.width(6.dp)) }
        Label(text,14,fg,FontWeight.SemiBold)
    }
}

@Composable internal fun MenuLine(icon: ImageVector, text: String, sub: String? = null,
                                 tint: Color = Lilac, end: @Composable () -> Unit = {}, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=onClick).padding(horizontal=20.dp,vertical=14.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,Modifier.size(23.dp),tint=tint)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Label(text,16,weight=FontWeight.Medium,lines=2)
            if (sub != null) Label(sub,13,Quiet,lines=3,modifier=Modifier.padding(top=3.dp))
        }
        end()
    }
}

@Composable internal fun Notice(icon: ImageVector, title: Int, detail: Int? = null, retry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal=27.dp,vertical=34.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Icon(icon,null,Modifier.size(36.dp),tint=Lilac)
        Text(stringResource(title),color=White,fontWeight=FontWeight.SemiBold,fontSize=16.sp,
            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        if (detail != null) Text(stringResource(detail),color=Quiet,fontSize=14.sp,
            textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        if (retry != null) Pill(stringResource(R.string.retry),true,Icons.Rounded.Refresh,onClick=retry)
    }
}
@Composable internal fun Loading() = Box(Modifier.fillMaxWidth().padding(32.dp),contentAlignment=Alignment.Center) {
    CircularProgressIndicator(Modifier.size(25.dp),color=Lilac,strokeWidth=2.5.dp)
}

@Composable internal fun Cover(url: String, mod: Modifier, radius: Dp = 13.dp, key: String = url) {
    val color = remember(key) { Color.hsl((key.hashCode().toLong().absoluteValue % 360).toFloat(),.43f,.34f) }
    Box(mod.clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(color,Panel))),
        contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.GraphicEq,null,Modifier.fillMaxSize(.45f),tint=Color.White.copy(.45f))
        if (url.isNotBlank()) AsyncImage(url,null,Modifier.matchParentSize(),contentScale=ContentScale.Crop)
    }
}
@Composable internal fun Cover(song: Track, mod: Modifier, radius: Dp = 13.dp) = Cover(song.art,mod,radius,song.id)

private data class Artwork(val color: Color, val second: Color, val blurred: ImageBitmap? = null)
private val DefaultArt = Artwork(Color(0xFF203864),Color(0xFF21263C))

// The pre-Android 12 path works on a bounded texture, preserving the original aspect ratio.
internal fun soften(bitmap: Bitmap, amount: Int = 50): ImageBitmap {
    val strength = amount.coerceIn(1,50)
    val ratio = (224f-strength*3.1f)/max(bitmap.width,bitmap.height)
    val width = (bitmap.width*ratio).roundToInt().coerceAtLeast(1)
    val height = (bitmap.height*ratio).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createScaledBitmap(bitmap,width,height,true).copy(Bitmap.Config.ARGB_8888,true)
    val radius = 1+strength/7
    val count = radius*2+1
    var pixels = IntArray(width*height)
    small.getPixels(pixels,0,width,0,0,width,height)
    repeat(4) { pass ->
        val old = pixels
        pixels = IntArray(old.size) { i ->
            var r = 0; var g = 0; var b = 0
            for (k in -radius..radius) {
                val x = (i % width + if (pass % 2 == 0) k else 0).coerceIn(0,width-1)
                val y = (i / width + if (pass % 2 == 1) k else 0).coerceIn(0,height-1)
                val p = old[y * width + x]
                r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
            }
            android.graphics.Color.rgb(r/count,g/count,b/count)
        }
    }
    small.setPixels(pixels,0,width,0,0,width,height)
    return small.asImageBitmap()
}

@Composable internal fun ArtBackground(song: Track?, full: Boolean) {
    val context = LocalContext.current
    val style = look
    val accent = Lilac
    val art by produceState(DefaultArt,song?.art,style.artColors) {
        if (!style.artColors) { value=DefaultArt; return@produceState }
        val link = song?.art?.takeIf { it.isNotBlank() } ?: run { value = DefaultArt; return@produceState }
        val bitmap = context.imageLoader.execute(ImageRequest.Builder(context).data(link)
            .size(144).allowHardware(false).build()).drawable?.toBitmap() ?: run { value=DefaultArt; return@produceState }
        value = withContext(Dispatchers.Default) {
            val p = Palette.from(bitmap).maximumColorCount(12).generate()
            val primary = Color(p.getDominantColor(DefaultArt.color.toArgb()))
            Artwork(primary,Color(p.getVibrantColor(p.getMutedColor(DefaultArt.second.toArgb()))),
                if (Build.VERSION.SDK_INT < 31) soften(bitmap) else null)
        }
    }
    val primary by animateColorAsState(art.color,tween(if(style.motion) 950 else 0),label="dominant")
    val secondary by animateColorAsState(art.second,tween(if(style.motion) 1150 else 0),label="secondary")
    val motion = rememberInfiniteTransition(label="ambient")
    val phase = if (style.motion && style.artColors && song != null) motion.animateFloat(0f,1f,infiniteRepeatable(tween(11000,easing=FastOutSlowInEasing),
        RepeatMode.Reverse),label="drift") else remember { mutableFloatStateOf(.1f) }
    Box(Modifier.fillMaxSize().background(Ink)) {
        Wallpaper(style)
        if (!style.artColors || (song==null && style.mode!="art")) return@Box
        if (full && Build.VERSION.SDK_INT < 31) art.blurred?.let {
            Image(it,null,Modifier.matchParentSize().alpha(.26f),contentScale=ContentScale.Crop)
        }
        Canvas(Modifier.matchParentSize().then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(62.dp) else Modifier)) {
            val d = phase.value
            val h = size.height
            val w = size.width
            fun glow(color: Color, x: Float, y: Float, radius: Float, strength: Float) {
                drawRect(Brush.radialGradient(listOf(color.copy(alpha=strength),Color.Transparent),
                    center=Offset(x*w,y*h),radius=w*radius))
            }
            glow(if(song==null) accent else primary,.15f+d*.42f,.08f,1.05f,if(full) .48f else .14f)
            glow(secondary,.96f-d*.24f,if(full) .44f else .1f,.88f,if(full) .48f else .105f)
            if (full) glow(primary,.2f,.81f,.82f,.24f)
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(if(full) Ink.copy(.32f) else Color.Transparent,Ink.copy(if(full) .60f else if (style.walls.isNotEmpty()) .05f else .9f)))))
    }
}
