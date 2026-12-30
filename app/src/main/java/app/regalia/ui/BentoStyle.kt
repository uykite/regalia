package app.regalia.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.data.Look
import app.regalia.domain.Track
import app.regalia.domain.clock
import app.regalia.domain.waveform
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Random
import kotlin.math.absoluteValue

// Motion presets inspired by easing.dev (Expo/Swift ease-out & crisp low-bounce spring)
internal val BentoEaseOut = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
internal fun <T> bentoSpring() = spring<T>(dampingRatio = 0.82f, stiffness = 540f)

@Composable internal fun Modifier.staggerReveal(index: Int): Modifier {
    if (!look.motion) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index.coerceIn(0, 6) * 45L)
        progress.animateTo(1f, tween(250, easing = BentoEaseOut))
    }
    return graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 14.dp.toPx()
    }
}

@Composable internal fun bentoHairline(selected: Boolean = false): Color = when {
    selected -> Lilac.copy(alpha = 0.55f)
    Ink.luminance() > 0.5f -> Color.Black.copy(alpha = 0.08f)
    else -> Color.White.copy(alpha = 0.09f)
}

internal val Look.isTactileBento: Boolean get() = mode == "bento" && tactile

@Composable internal fun Modifier.bentoSurface(
    corner: Dp = cardRadius,
    selected: Boolean = false,
    elevation: Dp = 0.dp,
    fill: Color = Panel
): Modifier {
    val shape = RoundedCornerShape(corner)
    val light = Ink.luminance() > 0.5f
    val tactile = look.isTactileBento
    val effElevation = when {
        elevation > 0.dp -> elevation
        tactile -> 4.dp
        else -> 0.dp
    }
    val elevated = if (effElevation > 0.dp) {
        this.shadow(
            elevation = effElevation,
            shape = shape,
            ambientColor = Color.Black.copy(if (light) (if (tactile) 0.07f else 0.08f) else (if (tactile) 0.34f else 0.32f)),
            spotColor = Color.Black.copy(if (light) (if (tactile) 0.10f else 0.12f) else (if (tactile) 0.44f else 0.42f))
        )
    } else this
    val specular = Color.White.copy(alpha = if (light) 0.88f else 0.09f)
    val base = elevated
        .clip(shape)
        .background(fill)
        .border(1.dp, bentoHairline(selected), shape)
    return if (tactile) {
        base.drawWithContent {
            drawContent()
            val inset = (corner * 0.65f).toPx().coerceAtMost(size.width * 0.35f)
            val y = 1.dp.toPx()
            drawLine(
                color = specular,
                start = Offset(inset, y),
                end = Offset(size.width - inset, y),
                strokeWidth = 1.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    } else base
}

private val artAccentCache = LruCache<String, Int>(64)

@Composable internal fun rememberArtAccentColor(song: Track?): Color {
    val fallback = if (song == null) {
        Lilac
    } else {
        remember(song.id) { Color.hsl((song.id.hashCode().toLong().absoluteValue % 360).toFloat(), 0.48f, 0.42f) }
    }
    val style = look
    val context = LocalContext.current
    val art = song?.art.orEmpty()
    val cachedColor = remember(art, style.artColors) {
        if (style.artColors && art.isNotBlank()) artAccentCache.get(art)?.let(::Color) else null
    }
    val extracted by produceState(cachedColor ?: fallback, art, style.artColors) {
        if (!style.artColors || art.isBlank()) {
            value = fallback
            return@produceState
        }
        if (cachedColor != null) {
            value = cachedColor
            return@produceState
        }
        val cached = artAccentCache.get(art)
        if (cached != null) {
            value = Color(cached)
            return@produceState
        }
        val drawable = runCatching {
            context.imageLoader.execute(
                ImageRequest.Builder(context)
                    .data(art)
                    .size(32)
                    .allowHardware(false)
                    .build()
            ).drawable
        }.getOrNull()
        if (drawable == null) {
            value = fallback
            return@produceState
        }
        val picked = withContext(Dispatchers.Default) {
            val bmp = drawable.toBitmap()
            val palette = Palette.from(bmp).maximumColorCount(8).generate()
            palette.getVibrantColor(palette.getDominantColor(fallback.toArgb()))
        }
        artAccentCache.put(art, picked)
        value = Color(picked)
    }
    val animated by animateColorAsState(
        extracted,
        tween(if (style.motion) 420 else 0, easing = BentoEaseOut),
        label = "bentoArtAccent"
    )
    return animated
}

@Composable internal fun Modifier.bentoArtGlow(
    color: Color,
    corner: Dp,
    intensity: Float = 1f
): Modifier {
    if (!look.isTactileBento) return this
    val light = Ink.luminance() > 0.5f
    val haloAlpha = (if (light) 0.30f else 0.42f) * intensity
    val ambientAlpha = (if (light) 0.40f else 0.55f) * intensity.coerceAtMost(1.2f)
    val spotAlpha = (if (light) 0.52f else 0.65f) * intensity.coerceAtMost(1.2f)
    val shape = RoundedCornerShape(corner)
    return this
        .drawBehind {
            val radius = size.maxDimension * 0.78f
            if (radius > 0f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(color.copy(alpha = haloAlpha.coerceIn(0f, 0.75f)), Color.Transparent),
                        center = Offset(size.width / 2f, size.height * 0.62f),
                        radius = radius
                    ),
                    radius = radius,
                    center = Offset(size.width / 2f, size.height * 0.62f)
                )
            }
        }
        .shadow(
            elevation = (14.dp * intensity).coerceIn(6.dp, 26.dp),
            shape = shape,
            ambientColor = color.copy(alpha = ambientAlpha.coerceIn(0f, 0.9f)),
            spotColor = color.copy(alpha = spotAlpha.coerceIn(0f, 0.95f))
        )
}

@Composable internal fun BentoLedDot(
    color: Color,
    pulsing: Boolean = false,
    modifier: Modifier = Modifier
) {
    val animate = pulsing && look.motion
    val alpha by if (animate) {
        rememberInfiniteTransition(label = "bentoLedPulse").animateFloat(
            initialValue = 0.48f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1900, easing = BentoEaseOut), RepeatMode.Reverse),
            label = "ledAlpha"
        )
    } else remember { mutableStateOf(1f) }
    Canvas(modifier.size(10.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
            brush = Brush.radialGradient(
                listOf(color.copy(alpha = 0.45f * alpha), Color.Transparent),
                center = c,
                radius = size.minDimension * 0.55f
            ),
            radius = size.minDimension * 0.55f,
            center = c
        )
        drawCircle(
            color = color.copy(alpha = alpha),
            radius = 3.dp.toPx(),
            center = c
        )
    }
}

@Composable internal fun BentoEqualizer(
    playing: Boolean,
    color: Color = Color(0xFF16C172),
    modifier: Modifier = Modifier
) {
    val active = playing && look.motion
    val heights: List<Float> = if (active) {
        val inf = rememberInfiniteTransition(label = "bentoEq")
        val durations = listOf(620, 850, 540, 780)
        durations.mapIndexed { idx, ms ->
            inf.animateFloat(
                initialValue = 0.28f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(ms, easing = BentoEaseOut), RepeatMode.Reverse),
                label = "eqBar$idx"
            ).value
        }
    } else listOf(0.35f, 0.55f, 0.30f, 0.45f)

    Canvas(modifier.size(width = 14.dp, height = 10.dp)) {
        val barW = 2.dp.toPx()
        val gap = 2.dp.toPx()
        val totalW = barW * 4 + gap * 3
        val startX = (size.width - totalW) / 2f
        heights.forEachIndexed { idx, hFrac ->
            val bh = (size.height * hFrac).coerceAtLeast(2.dp.toPx())
            drawRoundRect(
                color = color,
                topLeft = Offset(startX + idx * (barW + gap), size.height - bh),
                size = Size(barW, bh),
                cornerRadius = CornerRadius(barW / 2f)
            )
        }
    }
}

@Composable internal fun BentoSectionHeader(
    title: String,
    index: Int,
    isFirst: Boolean,
    more: (() -> Unit)? = null
) {
    if (!look.isTactileBento) {
        Section(title, more)
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = if (isFirst) 4.dp else 22.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "%02d".format(index + 1),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Lilac,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
        Spacer(Modifier.width(7.dp))
        BentoHeading(title, 19, FontWeight.ExtraBold, lines = 2, modifier = Modifier.weight(1f))
        if (more != null) {
            Box(
                Modifier
                    .bentoSurface(corner = 99.dp, fill = Panel)
                    .clickable(onClick = more)
                    .padding(horizontal = 11.dp, vertical = 5.dp)
            ) {
                Label(stringResource(R.string.see_all), 12, White.copy(0.88f), FontWeight.SemiBold)
            }
        }
    }
}

@Composable internal fun Modifier.edgeFade(fadeWidth: Dp = 18.dp): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            val w = size.width
            if (w <= 0f) return@drawWithContent
            val fraction = (fadeWidth.toPx() / w).coerceIn(0f, 0.25f)
            if (fraction <= 0f) return@drawWithContent
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    fraction to Color.Black,
                    (1f - fraction) to Color.Black,
                    1f to Color.Transparent
                ),
                blendMode = BlendMode.DstIn
            )
        }

private val bentoGrainShader: ShaderBrush by lazy {
    val size = 64
    val random = Random(42L)
    val pixels = IntArray(size * size)
    for (i in pixels.indices) {
        val v = if (random.nextBoolean()) 255 else 0
        val a = 7 + random.nextInt(6)
        pixels[i] = android.graphics.Color.argb(a, v, v, v)
    }
    val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

internal fun bentoGrainBrush(): ShaderBrush = bentoGrainShader

private val bentoDotBrushCache = LruCache<Long, ShaderBrush>(8)

private fun bentoDotPatternBrush(spacingPx: Int, dotRadiusPx: Float, dotColorArgb: Int): ShaderBrush {
    val safeSpacing = spacingPx.coerceIn(12, 160)
    val key = (safeSpacing.toLong() shl 32) xor (dotColorArgb.toLong() and 0xFFFFFFFFL)
    bentoDotBrushCache.get(key)?.let { return it }
    val bmp = Bitmap.createBitmap(safeSpacing, safeSpacing, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = dotColorArgb
    }
    canvas.drawCircle(safeSpacing * 0.5f, safeSpacing * 0.5f, dotRadiusPx, paint)
    val brush = ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
    bentoDotBrushCache.put(key, brush)
    return brush
}

@Composable internal fun BentoBackdrop(primary: Color, secondary: Color, phaseProvider: () -> Float, full: Boolean) {
    val style = look
    val light = Ink.luminance() > 0.5f
    val accent = Lilac
    Box(Modifier.fillMaxSize().background(Ink)) {
        Wallpaper(style)
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (style.artColors) {
                val baseAlpha = when {
                    full && light -> 0.24f
                    full -> 0.34f
                    light -> 0.12f
                    else -> 0.19f
                }
                val warmTint = if (light) Color(0xFFFFD8C2) else Color(0xFF4F46E5)
                val drift = phaseProvider() * 0.18f
                drawRect(
                    Brush.radialGradient(
                        listOf(primary.copy(alpha = baseAlpha * 1.18f), Color.Transparent),
                        center = Offset(w * (0.18f + drift), h * 0.12f),
                        radius = w * 1.02f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(secondary.copy(alpha = baseAlpha * 1.05f), Color.Transparent),
                        center = Offset(w * (0.88f - drift * 0.7f), h * (if (full) 0.42f else 0.22f)),
                        radius = w * 0.90f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(accent.copy(alpha = baseAlpha * 0.65f), Color.Transparent),
                        center = Offset(w * 0.50f, h * (if (full) 0.78f else 0.04f)),
                        radius = w * 0.82f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(warmTint.copy(alpha = baseAlpha * (if (light) 0.82f else 0.48f)), Color.Transparent),
                        center = Offset(w * 0.92f, h * 0.88f),
                        radius = w * 0.78f
                    )
                )
            }
            if (!full) {
                val spacingPx = 22.dp.toPx().toInt().coerceAtLeast(12)
                val dotRadius = 1.dp.toPx()
                val dotColor = if (light) Color.Black.copy(alpha = 0.042f) else Color.White.copy(alpha = 0.052f)
                drawRect(bentoDotPatternBrush(spacingPx, dotRadius, dotColor.toArgb()))
            }
            drawRect(bentoGrainShader, alpha = if (light) 0.45f else 0.35f)
        }
    }
}

@Composable internal fun BentoWaveform(song: Track, modifier: Modifier = Modifier) {
    val player = vm.player
    val nav = actions
    val wave by vm.wave.collectAsStateWithLifecycle()
    val pos by player.position.collectAsStateWithLifecycle()
    val loop by player.loop.collectAsStateWithLifecycle()
    val fallback = remember(song.id) { waveform(emptyList(), song.id) }
    val bars = wave.ifEmpty { fallback }
    val length = pos.duration.coerceAtLeast(1)
    val ratio = (pos.elapsed.toFloat() / length).coerceIn(0f, 1f)
    var scrub by remember(song.id) { mutableStateOf<Float?>(null) }
    val smooth by animateFloatAsState(
        ratio,
        tween(if (look.motion) 235 else 0, easing = LinearEasing),
        label = "bentoWaveProgress"
    )
    val label = stringResource(R.string.seek)
    val accent = Lilac
    val light = Ink.luminance() > 0.5f
    val idleBar = if (light) Color.Black.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.22f)
    val scrubLine = White

    Column(
        modifier = modifier
            .fillMaxWidth()
            .bentoSurface(18.dp, fill = Panel)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(40.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(ratio, 0f..1f)
                    setProgress { player.seek((length * it.coerceIn(0f, 1f)).toLong()); true }
                }
                .pointerInput(song.id, length) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        scrub = (down.position.x / size.width).coerceIn(0f, 1f)
                        do {
                            val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            scrub = (point.position.x / size.width).coerceIn(0f, 1f)
                            point.consume()
                        } while (point.pressed)
                        scrub?.let { player.seek((length * it).toLong()) }
                        scrub = null
                    }
                }
        ) {
            val step = size.width / bars.size
            val barW = (step * 0.58f).coerceAtLeast(1.5.dp.toPx())
            val progressX = (scrub ?: smooth) * size.width
            fun drawBars(color: Color) {
                bars.forEachIndexed { index, v ->
                    val h = maxOf(3.dp.toPx(), size.height * v * 0.92f)
                    drawRoundRect(
                        color = color,
                        topLeft = Offset((index + 0.5f) * step - barW / 2f, (size.height - h) / 2f),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(barW / 2f)
                    )
                }
            }
            drawBars(idleBar)
            clipRect(right = progressX) { drawBars(accent) }
            if (length > 1) {
                val aX = loop.startMs?.let { (it.toFloat() / length).coerceIn(0f, 1f) * size.width }
                val bX = loop.endMs?.let { (it.toFloat() / length).coerceIn(0f, 1f) * size.width }
                if (aX != null && bX != null && loop.active) {
                    drawRoundRect(
                        color = accent.copy(alpha = 0.20f),
                        topLeft = Offset(minOf(aX, bX), 0f),
                        size = Size(kotlin.math.abs(bX - aX), size.height),
                        cornerRadius = CornerRadius(4.dp.toPx())
                    )
                }
                if (aX != null) drawLine(accent, Offset(aX, 0f), Offset(aX, size.height), 2.dp.toPx())
                if (bX != null) drawLine(accent, Offset(bX, 0f), Offset(bX, size.height), 2.dp.toPx())
            }
            if (scrub != null) {
                drawLine(scrubLine, Offset(progressX, 0f), Offset(progressX, size.height), 2.dp.toPx())
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val shown = scrub?.let { (it * length).toLong() } ?: pos.elapsed
            Text(
                clock(shown),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
            if (loop.startMs != null) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(accent.copy(alpha = if (loop.active) 0.18f else 0.10f))
                        .border(1.dp, accent.copy(alpha = 0.40f), CircleShape)
                        .clickable { nav.overlay(Overlay.Eq) }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        if (loop.active) "A–B" else "A–",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
            }
            Text(
                clock(pos.duration),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = Quiet
            )
        }
    }
}

@Composable internal fun BentoHeading(
    text: String,
    size: Int = 20,
    weight: FontWeight = FontWeight.Bold,
    lines: Int = 2,
    color: Color = White,
    textAlign: TextAlign = TextAlign.Start,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontFamily = uiFont,
        fontSize = size.sp,
        fontWeight = weight,
        lineHeight = (size * 1.24f).sp,
        letterSpacing = if (size >= 22) (-0.75).sp else (-0.25).sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        style = TextStyle(lineBreak = LineBreak.Heading)
    )
}

@Composable internal fun BentoEyebrow(
    text: String,
    color: Color = Quiet,
    modifier: Modifier = Modifier
) {
    val tactile = look.isTactileBento
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontFamily = if (tactile) FontFamily.Monospace else uiFont,
        fontSize = if (tactile) 10.sp else 11.sp,
        fontWeight = if (tactile) FontWeight.Bold else FontWeight.SemiBold,
        letterSpacing = if (tactile) 1.1.sp else 0.6.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable internal fun BentoBadge(
    text: String,
    accent: Boolean = false,
    dot: Boolean = false,
    onImage: Boolean = false,
    mono: Boolean = false,
    pulsingDot: Boolean = false,
    trailingEq: Boolean = false,
    eqPlaying: Boolean = false,
    modifier: Modifier = Modifier
) {
    val light = Ink.luminance() > 0.5f
    val tactile = look.isTactileBento
    val bg = when {
        onImage -> Color.Black.copy(alpha = 0.52f)
        accent -> Lilac.copy(alpha = if (light) 0.12f else 0.20f)
        else -> if (light) Color.Black.copy(alpha = 0.055f) else Color.White.copy(alpha = 0.08f)
    }
    val fg = when {
        onImage -> Color.White
        accent -> Lilac
        else -> Quiet
    }
    val rim = when {
        onImage -> Color.White.copy(alpha = 0.18f)
        accent -> Lilac.copy(alpha = 0.35f)
        else -> bentoHairline()
    }
    val dotColor = when {
        onImage && accent -> if (tactile) Color(0xFF16C172) else Color(0xFF4ADE80)
        onImage -> Color.White
        else -> Lilac
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, rim, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dot) {
            if (tactile) BentoLedDot(dotColor, pulsing = pulsingDot)
            else Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
        }
        Text(
            text = text,
            color = fg,
            fontFamily = if (tactile && mono) FontFamily.Monospace else uiFont,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = if (tactile && mono) TextStyle(fontFeatureSettings = "tnum") else TextStyle.Default,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (tactile && trailingEq) {
            BentoEqualizer(playing = eqPlaying, color = if (onImage) Color(0xFF22E58B) else Lilac)
        }
    }
}

@Composable internal fun BentoChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg by animateColorAsState(
        if (selected) Lilac else Panel,
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoChipBg"
    )
    val fg by animateColorAsState(
        if (selected) AccentDark else White.copy(alpha = 0.86f),
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoChipFg"
    )
    val rim = if (selected) Lilac else bentoHairline()
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, rim, CircleShape)
            .pressClick(0.95f, onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontFamily = uiFont,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable internal fun BentoIconButton(
    icon: ImageVector,
    label: Int,
    active: Boolean = false,
    size: Dp = 38.dp,
    shape: Dp = 12.dp,
    onClick: () -> Unit
) {
    val light = Ink.luminance() > 0.5f
    val fill by animateColorAsState(
        if (active) Lilac.copy(alpha = if (light) 0.12f else 0.18f) else Panel,
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoBtnFill"
    )
    val tint by animateColorAsState(
        if (active) Lilac else White.copy(alpha = 0.90f),
        tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
        label = "bentoBtnTint"
    )
    Box(
        modifier = Modifier
            .size(size)
            .bentoSurface(corner = shape, selected = active, fill = fill)
            .pressClick(0.92f, onClick),
        contentAlignment = Alignment.Center
    ) {
        Glyph(icon, label, tint, size * 0.52f)
    }
}

@Composable internal fun BentoSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit
) {
    val light = Ink.luminance() > 0.5f
    val count = options.size.coerceAtLeast(1)
    val safeIndex = selectedIndex.coerceIn(0, count - 1)
    val trackFill = if (light) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.06f)
    val thumbFill = if (light) Panel else Lilac
    val selectedFg = if (light) White else AccentDark
    val idleFg = Quiet

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(trackFill)
            .border(1.dp, bentoHairline(), RoundedCornerShape(13.dp))
            .padding(3.dp)
    ) {
        val segWidth = maxWidth / count
        val offset by animateDpAsState(
            targetValue = segWidth * safeIndex,
            animationSpec = if (look.motion) bentoSpring() else snap(),
            label = "bentoSegThumb"
        )
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .offset(x = offset)
                    .width(segWidth)
                    .fillMaxHeight()
                    .bentoSurface(
                        corner = 10.dp,
                        selected = !light,
                        elevation = if (light) 2.dp else 0.dp,
                        fill = thumbFill
                    )
            )
        }
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEachIndexed { i, label ->
                val isSelected = i == safeIndex
                val fg by animateColorAsState(
                    if (isSelected) selectedFg else idleFg,
                    tween(if (look.motion) 150 else 0, easing = BentoEaseOut),
                    label = "bentoSegFg"
                )
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { this.selected = isSelected; role = Role.RadioButton }
                        .pressClick(0.96f) { onSelect(i) }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = fg,
                        fontFamily = uiFont,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable internal fun BentoSkeletonRow() {
    val light = Ink.luminance() > 0.5f
    val tone = if (light) Color.Black.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.08f)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(20.dp, 10.dp).background(tone, CircleShape))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.size(46.dp).background(tone, RoundedCornerShape(10.dp)))
        Column(
            Modifier.weight(1f).padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.fillMaxWidth(0.68f).height(12.dp).background(tone, CircleShape))
            Box(Modifier.fillMaxWidth(0.42f).height(10.dp).background(tone, CircleShape))
        }
        Box(Modifier.size(28.dp, 10.dp).background(tone, CircleShape))
    }
}

@Composable internal fun BentoEmptyState(
    icon: ImageVector,
    title: Int,
    detail: Int? = null,
    actionLabel: Int? = null,
    onAction: (() -> Unit)? = null
) {
    val light = Ink.luminance() > 0.5f
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .bentoSurface(cardRadius, fill = Panel)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Lilac.copy(alpha = if (light) 0.10f else 0.16f))
                    .border(1.dp, Lilac.copy(alpha = 0.25f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, Modifier.size(24.dp), tint = Lilac)
            }
            BentoHeading(
                text = stringResource(title),
                size = 16,
                weight = FontWeight.SemiBold,
                lines = 2,
                textAlign = TextAlign.Center
            )
            if (detail != null) {
                Text(
                    text = stringResource(detail),
                    color = Quiet,
                    fontFamily = uiFont,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(4.dp))
                Pill(
                    text = stringResource(actionLabel),
                    selected = true,
                    icon = if (actionLabel == app.regalia.R.string.retry) Icons.Rounded.Refresh else null,
                    onClick = onAction
                )
            }
        }
    }
}
