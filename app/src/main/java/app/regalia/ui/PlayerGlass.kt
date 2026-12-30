package app.regalia.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import app.regalia.domain.Track
import app.regalia.playback.Now
import kotlin.math.ceil
import kotlin.math.roundToInt

@Composable internal fun PlayerSurface(song: Track,now: Now) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val inset = with(density) { WindowInsets.safeDrawing.getTop(this).toDp() }
    Box(Modifier.fillMaxSize().playerGlass(scroll,inset).background(Ink)) {
        ArtBackground(song, true, playing = now.playing)
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            FullPlayer(song,now,scroll,inset)
        }
    }
}

/**
 * The status bar shows the actual moving scene. Only a narrow strip plus the blur kernel
 * gets an offscreen surface. Layer recording shares the display list with the sharp scene.
 */
@Composable private fun Modifier.playerGlass(scroll: ScrollState,inset: Dp): Modifier {
    val scene = rememberGraphicsLayer()
    val strip = rememberGraphicsLayer()
    val shade = Ink
    return drawWithCache {
        val width = size.width.roundToInt()
        val end = (inset.toPx()+32.dp.toPx()).coerceAtMost(size.height)
        val height = (end+32.dp.toPx()).roundToInt().coerceAtMost(size.height.roundToInt())
        val bounds = Rect(0f,0f,size.width,end)
        val mask = Brush.verticalGradient(0f to Color.White,
            (inset.toPx()/end.coerceAtLeast(1f)).coerceIn(.18f,.8f) to Color.White,
            1f to Color.Transparent,endY=end)
        val tint = Brush.verticalGradient(listOf(shade.copy(.23f),shade.copy(0f)),endY=end)
        val paint = Paint()
        val radius = 13.dp.toPx()
        val blur = if (Build.VERSION.SDK_INT>=31) BlurEffect(radius,radius,TileMode.Clamp) else null
        val scale = 6.dp.toPx().coerceAtLeast(6f)
        val reduced = IntSize(ceil(width/scale).toInt().coerceAtLeast(1),
            ceil(height/scale).toInt().coerceAtLeast(1))
        val buffer by lazy { SoftwareStrip(reduced,scale) }
        onDrawWithContent {
            val amount = (scroll.value / 20.dp.toPx()).coerceIn(0f,1f)
            if (amount==0f || width<=0 || height<=0) {
                drawContent()
                return@onDrawWithContent
            }
            val canvas = drawContext.canvas
            val hardware = canvas.nativeCanvas.isHardwareAccelerated
            if (hardware) {
                scene.record { this@onDrawWithContent.drawContent() }
                drawLayer(scene)
                if (blur!=null) {
                    strip.renderEffect=blur
                    strip.record(size=IntSize(width,height)) { drawLayer(scene) }
                } else {
                    // Android 8–11 can downsample into a small GPU layer without a pixel readback.
                    strip.compositingStrategy=androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
                    strip.record(size=reduced) {
                        scale(1f/scale,1f/scale,Offset.Zero) { drawLayer(scene) }
                    }
                }
            } else {
                drawContent()
                // Software Canvas has no RenderNode. Reuse a small bitmap and blur its pixels.
                val small=buffer
                small.bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
                drawContext.canvas=small.canvas
                try { drawContent() } finally { drawContext.canvas=canvas }
                small.blur()
            }
            canvas.saveLayer(bounds,paint)
            clipRect(bottom=end) {
                if (!hardware) drawImage(buffer.image,dstSize=IntSize(width,height),filterQuality=FilterQuality.Medium)
                else if (blur!=null) drawLayer(strip)
                else scale(scale,scale,Offset.Zero) { drawLayer(strip) }
                drawRect(tint,size=Size(size.width,end))
                drawRect(mask,alpha=amount,size=Size(size.width,end),blendMode=BlendMode.DstIn)
            }
            canvas.restore()
        }
    }
}

private class SoftwareStrip(val size: IntSize,scale: Float) {
    val bitmap=Bitmap.createBitmap(size.width,size.height,Bitmap.Config.ARGB_8888)
    val image=bitmap.asImageBitmap()
    val canvas=Canvas(image).apply { scale(1f/scale,1f/scale) }
    private val a=IntArray(size.width*size.height)
    private val b=IntArray(a.size)

    fun blur() {
        val w=size.width
        val h=size.height
        bitmap.getPixels(a,0,w,0,0,w,h)
        repeat(2) {
            for(y in 0 until h) for(x in 0 until w) {
                b[y*w+x]=average(a,y*w,x,w,1)
            }
            for(y in 0 until h) for(x in 0 until w) {
                a[y*w+x]=average(b,x,y,h,w)
            }
        }
        bitmap.setPixels(a,0,w,0,0,w,h)
    }
    private fun average(data: IntArray,base: Int,pos: Int,count: Int,stride: Int): Int {
        var r=0; var g=0; var b=0
        for(k in -2..2) {
            val p=data[base+(pos+k).coerceIn(0,count-1)*stride]
            r+=p shr 16 and 255; g+=p shr 8 and 255; b+=p and 255
        }
        return android.graphics.Color.rgb(r/5,g/5,b/5)
    }
}
