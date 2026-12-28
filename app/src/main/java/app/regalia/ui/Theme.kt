package app.regalia.ui

import android.graphics.Typeface
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import app.regalia.R
import app.regalia.data.*
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.*
import androidx.core.graphics.drawable.toBitmap

private val LocalBaseDensity = staticCompositionLocalOf<Density?> { null }
internal val LocalLook = staticCompositionLocalOf { Look() }
internal val look @Composable get() = LocalLook.current
internal val LocalFont = staticCompositionLocalOf<FontFamily> { FontFamily.SansSerif }
internal val uiFont @Composable get() = LocalFont.current
internal val Ink @Composable get() = MaterialTheme.colorScheme.background
internal val Lilac @Composable get() = MaterialTheme.colorScheme.primary
internal val Quiet @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val White @Composable get() = MaterialTheme.colorScheme.onBackground
internal val Edge @Composable get() = White.copy(alpha=.09f)
internal val Panel @Composable get() = MaterialTheme.colorScheme.surface
internal val AccentDark @Composable get() = MaterialTheme.colorScheme.onPrimary
internal val Pink @Composable get() = MaterialTheme.colorScheme.error
internal val radius @Composable get() = look.corners.dp
internal val thumbRadius @Composable get() = radius.coerceAtMost(10.dp)
internal val cardRadius @Composable get() = radius.coerceAtMost(18.dp)
internal fun String.rgb() = Color(android.graphics.Color.parseColor(this))
internal fun Color.contrast() = if (luminance() > .19f) Color(0xFF090909) else Color.White

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variableFamily(id: Int) = FontFamily(listOf(400,500,600,700,800).map { weight ->
    Font(id, weight=FontWeight(weight),variationSettings=FontVariation.Settings(FontVariation.weight(weight)))
})
private val familyCache = mutableMapOf<String, FontFamily>()
private fun builtInFamily(key: String): FontFamily = synchronized(familyCache) {
    familyCache.getOrPut(key) {
        when (key) {
            "inter" -> variableFamily(R.font.inter)
            "manrope" -> variableFamily(R.font.manrope)
            "onest" -> variableFamily(R.font.onest)
            "nunito" -> variableFamily(R.font.nunito)
            "mono" -> FontFamily.Monospace
            "serif" -> FontFamily.Serif
            else -> FontFamily.SansSerif
        }
    }
}

@Composable internal fun ThemeProvider(value: Look, content: @Composable () -> Unit) {
    val light = value.scheme=="light" || (value.scheme=="system" && !isSystemInDarkTheme())
    val scheme = if (value.scheme=="system") value.switchScheme(if (light) "light" else "dark") else value
    val accent = value.accent.rgb()
    val bg = scheme.background.rgb()
    val card = scheme.card.rgb()
    val text = scheme.foreground.rgb()
    val sub = scheme.secondary.rgb()
    val context = LocalContext.current
    val family = remember(value.font,value.customFont) {
        if (value.font=="custom" && value.customFont.isNotEmpty()) runCatching {
            FontFamily(Typeface.createFromFile(AppearanceFiles.file(context,value.customFont)))
        }.getOrNull() ?: FontFamily.SansSerif else builtInFamily(value.font)
    }
    val colors = (if(light) lightColorScheme() else darkColorScheme()).copy(primary=accent,onPrimary=accent.contrast(),
        secondary=accent,background=bg,surface=card,surfaceContainer=card,surfaceContainerHigh=card,
        onSurface=text,onBackground=text,onSurfaceVariant=sub,surfaceVariant=card,outline=sub.copy(.55f),
        error=if(light) Color(0xFFB91C46) else Color(0xFFFF8897))
    val original = LocalBaseDensity.current ?: LocalDensity.current
    val density = remember(value.scale,value.textSize,original) {
        Density(original.density * value.scale / 100f,original.fontScale * value.textSize / 100f)
    }
    CompositionLocalProvider(LocalBaseDensity provides original,LocalLook provides value,LocalDensity provides density,LocalFont provides family) {
        MaterialTheme(colorScheme=colors,content=content)
    }
}

@Composable internal fun imageSource(context: android.content.Context, id: String): Any? =
    if(id in builtInWalls) mixLead(id)?.art?.takeIf { it.isNotBlank() } else AppearanceFiles.file(context,id)

@Composable internal fun Wallpaper(value: Look) {
    if (value.walls.isEmpty()) return
    val context = LocalContext.current
    var index by remember(value.walls) { mutableIntStateOf(0) }
    LaunchedEffect(value.walls,value.rotation,value.random) {
        if (value.walls.size > 1 && value.rotation > 0) withContext(Dispatchers.Main.immediate) {
            while(isActive) {
                delay(value.rotation * 60_000L)
                index = if (value.random) value.walls.indices.filterNot { it==index }.random()
                    else (index+1) % value.walls.size
            }
        }
    }
    val bg = imageSource(context,value.walls[index.coerceIn(value.walls.indices)]) ?: return
    val opacity = value.imageOpacity / 100f
    val amount=value.blur
    if (Build.VERSION.SDK_INT < 31 && amount > 0) {
        val bitmap by produceState<ImageBitmap?>(null,bg,value.blur) {
            delay(65)
            val result = context.imageLoader.execute(ImageRequest.Builder(context).data(bg).size(192)
                .allowHardware(false).build()).drawable?.toBitmap()
            this.value = result?.let { withContext(Dispatchers.Default) { soften(it,amount) } }
        }
        bitmap?.let { Image(it,null,Modifier.fillMaxSize().alpha(opacity),contentScale=ContentScale.Crop) }
    } else {
        AsyncImage(bg,null,Modifier.fillMaxSize().alpha(opacity)
            .then(if(value.blur>0) Modifier.blur(value.blur.dp) else Modifier),contentScale=ContentScale.Crop)
    }
    Box(Modifier.fillMaxSize().background(Ink.copy(value.dim / 100f)))
}
