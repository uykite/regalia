package app.regalia.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbDownOffAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import app.regalia.R
import app.regalia.domain.DayPart
import app.regalia.domain.Track
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveFocus
import app.regalia.domain.WaveReason
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun moodLabelRes(mood: TrackMood): Int = when (mood) {
    TrackMood.AGGRESSIVE -> R.string.mood_aggressive
    TrackMood.ENERGETIC -> R.string.mood_energetic
    TrackMood.HAPPY -> R.string.mood_happy
    TrackMood.CALM -> R.string.mood_calm
    TrackMood.SAD -> R.string.mood_sad
    TrackMood.NIGHT -> R.string.mood_night
}

internal fun moodIcon(mood: TrackMood): ImageVector = when (mood) {
    TrackMood.AGGRESSIVE -> Icons.Rounded.LocalFireDepartment
    TrackMood.ENERGETIC -> Icons.Rounded.Bolt
    TrackMood.HAPPY -> Icons.Rounded.WbSunny
    TrackMood.CALM -> Icons.Rounded.Spa
    TrackMood.SAD -> Icons.Rounded.WaterDrop
    TrackMood.NIGHT -> Icons.Rounded.NightsStay
}

internal fun moodAccent(mood: TrackMood): Color = when (mood) {
    TrackMood.AGGRESSIVE -> Color(0xFFFF4057)
    TrackMood.ENERGETIC -> Color(0xFFFF9F2E)
    TrackMood.HAPPY -> Color(0xFFF9D448)
    TrackMood.CALM -> Color(0xFF39D29F)
    TrackMood.SAD -> Color(0xFF5D9BFF)
    TrackMood.NIGHT -> Color(0xFFB17CFF)
}

internal fun characterLabelRes(char: WaveCharacter): Int = when (char) {
    WaveCharacter.DEFAULT -> R.string.wave_char_default
    WaveCharacter.UNFAMILIAR -> R.string.wave_char_unfamiliar
    WaveCharacter.FAMILIAR -> R.string.wave_char_familiar
    WaveCharacter.POPULAR -> R.string.wave_char_popular
}

internal fun focusLabelRes(focus: WaveFocus): Int = when (focus) {
    WaveFocus.CURRENT_VIBE -> R.string.wave_focus_vibe
    WaveFocus.BALANCED -> R.string.wave_focus_balanced
    WaveFocus.ALL_TIME -> R.string.wave_focus_all_time
}

internal fun dayPartLabelRes(dayPart: DayPart): Int = when (dayPart) {
    DayPart.MORNING -> R.string.daypart_morning
    DayPart.DAY -> R.string.daypart_day
    DayPart.EVENING -> R.string.daypart_evening
    DayPart.NIGHT -> R.string.daypart_night
}

@Composable
internal fun waveReasonText(reason: WaveReason?): String = when (reason) {
    is WaveReason.AnchorTrack -> stringResource(R.string.wave_reason_anchor, reason.title)
    is WaveReason.SimilarTo -> stringResource(R.string.wave_reason_similar, reason.title)
    is WaveReason.LikedNow -> stringResource(R.string.wave_reason_liked_now, reason.title)
    WaveReason.CurrentVibe -> stringResource(R.string.wave_reason_current_vibe)
    is WaveReason.TimeVibe -> stringResource(R.string.wave_reason_time_vibe, stringResource(dayPartLabelRes(reason.dayPart)))
    is WaveReason.FavoriteArtist -> stringResource(R.string.wave_reason_artist, reason.artist)
    is WaveReason.MoodMatch -> stringResource(R.string.wave_reason_mood, stringResource(moodLabelRes(reason.mood)))
    WaveReason.Discovery -> stringResource(R.string.wave_reason_discovery)
    WaveReason.Surprise -> stringResource(R.string.wave_reason_surprise)
    WaveReason.ColdStart -> stringResource(R.string.wave_reason_cold)
    null -> stringResource(R.string.wave_subtitle)
}

@RequiresApi(33)
private class WaveAuraShader(code: String) {
    private val shader = RuntimeShader(code)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: android.graphics.Canvas,
        width: Float,
        height: Float,
        center: Offset,
        scale: Float,
        primary: Color,
        secondary: Color,
        accent: Color,
        phase: Float,
        energy: Float,
        playing: Boolean,
        pulseAmount: Float,
        pulsePositive: Boolean
    ) {
        fun rgb(name: String, c: Color) = shader.setFloatUniform(name, c.red, c.green, c.blue)
        shader.setFloatUniform("resolution", width, height)
        shader.setFloatUniform("origin", center.x, center.y)
        shader.setFloatUniform("scale", scale)
        shader.setFloatUniform("time", phase)
        shader.setFloatUniform("energy", energy)
        shader.setFloatUniform("playback", if (playing) 1f else 0f)
        shader.setFloatUniform("pulseAmount", pulseAmount)
        shader.setFloatUniform("pulsePositive", if (pulsePositive) 1f else 0f)
        rgb("primary", primary)
        rgb("secondary", secondary)
        rgb("accent", accent)
        paint.shader = shader
        canvas.drawRect(0f, 0f, width, height, paint)
    }
}

private fun DrawScope.drawFallbackAura(
    origin: Offset,
    baseRadius: Float,
    primary: Color,
    secondary: Color,
    accent: Color,
    time: Float,
    energy: Float,
    pulseAmount: Float,
    pulsePositive: Boolean
) {
    drawCircle(
        brush = Brush.radialGradient(
            listOf(primary.copy(0.32f + energy * 0.14f), secondary.copy(0.14f), Color.Transparent),
            center = origin,
            radius = baseRadius * (1.85f + energy * 0.25f)
        ),
        radius = baseRadius * 2.1f,
        center = origin
    )

    val ringColors = listOf(primary, secondary, accent)
    repeat(3) { layer ->
        val path = Path()
        val factor = 0.72f + layer * 0.28f + energy * 0.08f + pulseAmount * (0.15f + layer * 0.07f)
        val freq = 3 + layer
        val speed = if (layer % 2 == 0) 0.55f else -0.44f
        val pts = 96
        for (i in 0..pts) {
            val t = (i * 2.0 * PI / pts).toFloat()
            val wobble = 0.08f * sin(t * freq + time * speed + layer * 1.4f) +
                0.035f * cos(t * (freq + 2) - time * 0.4f)
            val rad = baseRadius * (factor + wobble)
            val x = origin.x + rad * cos(t)
            val y = origin.y + rad * sin(t) * 1.03f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        val color = ringColors[layer]
        val brush = Brush.sweepGradient(
            0f to color.copy(0.75f),
            0.33f to ringColors[(layer + 1) % 3].copy(0.45f),
            0.66f to lerp(color, Color.White, 0.3f).copy(0.65f),
            1f to color.copy(0.75f),
            center = origin
        )
        drawPath(path, brush, alpha = 0.14f, style = Stroke(baseRadius * 0.13f, join = StrokeJoin.Round))
        drawPath(path, brush, alpha = 0.48f, style = Stroke(baseRadius * 0.014f, join = StrokeJoin.Round))
    }

    if (pulseAmount > 0.01f) {
        val pulseColor = if (pulsePositive) Color(0xFFFF88B5) else Color(0xFF61B8FF)
        drawCircle(
            color = pulseColor.copy(pulseAmount * 0.52f),
            radius = baseRadius * (0.65f + (1f - pulseAmount) * 1.35f),
            center = origin,
            style = Stroke(width = (3.dp.toPx() + 8.dp.toPx() * pulseAmount))
        )
    }
}

internal data class AuraPalette(
    val primary: Color,
    val secondary: Color,
    val accent: Color,
    val bgTop: Color,
    val bgMid: Color,
    val bgBottom: Color
)

internal data class AuraVisuals(
    val palette: AuraPalette,
    val coverArt: ImageBitmap? = null,
    val coverKey: String = ""
)

private fun hueDistance(a: Float, b: Float): Float {
    val d = abs(((a - b) % 360f + 360f) % 360f)
    return min(d, 360f - d)
}

internal fun cropCoverForPalette(bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 4 || h <= 4) return bitmap
    val side = minOf(w, h)
    val baseX = (w - side) / 2
    val baseY = (h - side) / 2
    val inset = if (side >= 32) (side * 0.08f).roundToInt() else 0
    val cropSide = (side - inset * 2).coerceAtLeast(1)
    return runCatching {
        android.graphics.Bitmap.createBitmap(bitmap, baseX + inset, baseY + inset, cropSide, cropSide)
    }.getOrDefault(bitmap)
}

internal fun buildAuraPalette(
    swatches: List<Pair<FloatArray, Int>>,
    seed: String,
    ink: Color,
    mood: TrackMood?
): AuraPalette {
    val isLight = ink.luminance() > 0.5f
    val totalPop = swatches.sumOf { it.second.coerceAtLeast(0) }.coerceAtLeast(1)
    val coloredSwatches = swatches.filter { (hsl, pop) ->
        pop > 0 && hsl[1] >= 0.14f && hsl[2] in 0.06f..0.94f
    }
    val coloredShare = coloredSwatches.sumOf { it.second.coerceAtLeast(0) }.toFloat() / totalPop
    val avgLum = if (swatches.isNotEmpty()) {
        swatches.sumOf { (hsl, pop) -> hsl[2].toDouble() * pop.coerceAtLeast(0) }.toFloat() / totalPop
    } else if (isLight) 0.85f else 0.18f

    var primary: Color
    var secondary: Color
    var accent: Color
    var bgTop: Color
    var bgMid: Color
    var bgBottom: Color

    if (swatches.isEmpty() || coloredShare < 0.12f) {
        // True monochrome / B&W / near-gray cover: keep it faithful neutral charcoal/silver.
        val dominant = swatches.maxByOrNull { it.second }?.first
        val neutralHue = if (dominant != null && dominant[1] >= 0.04f) {
            ((dominant[0] % 360f) + 360f) % 360f
        } else 220f
        val neutralSat = if (dominant != null && dominant[1] >= 0.04f) {
            dominant[1].coerceAtMost(0.09f)
        } else 0.03f
        val brightnessShift = ((avgLum - 0.35f) * 0.10f).coerceIn(-0.04f, 0.07f)
        if (isLight) {
            primary = Color.hsl(neutralHue, neutralSat, 0.36f)
            secondary = Color.hsl(neutralHue, neutralSat, 0.52f)
            accent = Color.hsl(neutralHue, neutralSat, 0.28f)
            bgTop = lerp(ink, Color.hsl(neutralHue, neutralSat, (0.86f + brightnessShift * 0.4f).coerceIn(0.80f, 0.94f)), 0.72f)
            bgMid = lerp(ink, Color.hsl(neutralHue, neutralSat, (0.82f + brightnessShift * 0.4f).coerceIn(0.76f, 0.92f)), 0.76f)
            bgBottom = lerp(ink, Color.hsl(neutralHue, neutralSat, 0.88f), 0.70f)
        } else {
            primary = Color.hsl(neutralHue, neutralSat, (0.64f + brightnessShift).coerceIn(0.54f, 0.76f))
            secondary = Color.hsl(neutralHue, neutralSat, (0.48f + brightnessShift).coerceIn(0.38f, 0.62f))
            accent = Color.hsl(neutralHue, neutralSat, (0.76f + brightnessShift * 0.5f).coerceIn(0.66f, 0.86f))
            bgTop = lerp(ink, Color.hsl(neutralHue, neutralSat, (0.14f + brightnessShift * 0.6f).coerceIn(0.08f, 0.21f)), 0.88f)
            bgMid = lerp(ink, Color.hsl(neutralHue, neutralSat, (0.17f + brightnessShift * 0.6f).coerceIn(0.10f, 0.24f)), 0.90f)
            bgBottom = lerp(ink, Color.hsl(neutralHue, neutralSat, (0.09f + brightnessShift * 0.3f).coerceIn(0.05f, 0.14f)), 0.90f)
        }
    } else {
        // Area-first weighting so tiny accent stickers never hijack the cover's dominant color.
        val ranked = coloredSwatches.sortedByDescending { (hsl, pop) ->
            pop * (0.65f + hsl[1] * 0.55f)
        }
        val topEntry = ranked.first()
        val first = topEntry.first
        val dominantHue = ((first[0] % 360f) + 360f) % 360f
        val dominantSat = first[1].coerceIn(0.22f, 0.80f)
        val topPop = topEntry.second.coerceAtLeast(1)

        val partner = ranked.drop(1).firstOrNull { (hsl, pop) ->
            hueDistance(hsl[0], dominantHue) >= 18f && pop >= topPop * 0.08f
        }?.first

        val secondaryHue: Float
        val secondarySat: Float
        val secondaryLightOffset: Float
        if (partner != null) {
            secondaryHue = ((partner[0] % 360f) + 360f) % 360f
            secondarySat = partner[1].coerceIn(0.20f, 0.78f)
            secondaryLightOffset = 0f
        } else {
            // Stay in the same hue family when the artwork is monochromatic colored.
            secondaryHue = (dominantHue + 10f) % 360f
            secondarySat = (dominantSat * 0.88f).coerceIn(0.20f, 0.75f)
            secondaryLightOffset = -0.06f
        }

        val primaryLight = when {
            dominantHue in 40f..75f -> first[2].coerceIn(0.50f, 0.64f)
            else -> first[2].coerceIn(0.44f, 0.62f)
        }
        val secondaryLight = (primaryLight - 0.04f + secondaryLightOffset).coerceIn(0.36f, 0.60f)
        primary = Color.hsl(dominantHue, dominantSat, primaryLight)
        secondary = Color.hsl(secondaryHue, secondarySat, secondaryLight)
        accent = Color.hsl(dominantHue, (dominantSat * 0.92f).coerceIn(0.24f, 0.82f), (primaryLight + 0.14f).coerceIn(0.58f, 0.78f))

        val bgSat1 = if (dominantHue in 40f..78f) {
            (dominantSat * 0.62f).coerceIn(0.18f, 0.52f)
        } else {
            (dominantSat * 0.68f).coerceIn(0.18f, 0.56f)
        }
        val bgSat2 = (secondarySat * 0.62f).coerceIn(0.16f, 0.50f)

        if (isLight) {
            val lBase = (0.85f + (avgLum - 0.5f) * 0.08f).coerceIn(0.80f, 0.92f)
            val tintTop = Color.hsl(dominantHue, (bgSat1 * 0.85f).coerceIn(0.12f, 0.44f), lBase)
            val tintSec = Color.hsl(secondaryHue, (bgSat2 * 0.85f).coerceIn(0.12f, 0.42f), (lBase - 0.02f).coerceIn(0.78f, 0.90f))
            bgTop = lerp(ink, tintTop, 0.56f)
            bgMid = lerp(ink, lerp(tintTop, tintSec, 0.30f), 0.60f)
            bgBottom = lerp(ink, tintSec, 0.48f)
        } else {
            val lTop = (0.14f + (avgLum - 0.35f) * 0.06f).coerceIn(0.11f, 0.19f)
            val lMid = (0.17f + (avgLum - 0.35f) * 0.06f).coerceIn(0.13f, 0.21f)
            val tintTop = Color.hsl(dominantHue, bgSat1, lTop)
            val tintMid = Color.hsl(dominantHue, bgSat1, lMid)
            val tintSec = Color.hsl(secondaryHue, bgSat2, lMid)
            bgTop = lerp(ink, tintTop, 0.88f)
            bgMid = lerp(ink, lerp(tintMid, tintSec, 0.30f), 0.90f)
            bgBottom = lerp(ink, lerp(Color.hsl(dominantHue, bgSat1 * 0.85f, 0.09f), Color.hsl(secondaryHue, bgSat2 * 0.8f, 0.08f), 0.35f), 0.90f)
        }
    }

    if (mood != null) {
        val moodTint = moodAccent(mood)
        primary = lerp(primary, moodTint, 0.12f)
        secondary = lerp(secondary, moodTint, 0.10f)
        accent = lerp(accent, moodTint, 0.12f)
        val moodBg = if (isLight) lerp(Color.White, moodTint, 0.22f) else lerp(Color.Black, moodTint, 0.24f)
        bgTop = lerp(bgTop, moodBg, 0.06f)
        bgMid = lerp(bgMid, moodBg, 0.06f)
    }

    return AuraPalette(
        primary = primary,
        secondary = secondary,
        accent = accent,
        bgTop = bgTop,
        bgMid = bgMid,
        bgBottom = bgBottom
    )
}

@Composable
internal fun rememberAuraVisuals(song: Track?, mood: TrackMood?): AuraVisuals {
    val context = LocalContext.current
    val ink = Ink
    val state = remember {
        mutableStateOf(AuraVisuals(buildAuraPalette(emptyList(), song?.id.orEmpty(), ink, mood)))
    }
    LaunchedEffect(song?.id, song?.art, mood, ink) {
        val link = song?.art?.takeIf { it.isNotBlank() }
        if (link == null) {
            state.value = AuraVisuals(buildAuraPalette(emptyList(), song?.id.orEmpty(), ink, mood))
            return@LaunchedEffect
        }
        val bitmap = context.imageLoader.execute(
            ImageRequest.Builder(context).data(link).size(160).allowHardware(false).build()
        ).drawable?.toBitmap()
        if (bitmap == null) {
            // Keep previous visuals instead of flashing a random color on transient image failure.
            if (state.value.coverKey.isEmpty()) {
                state.value = AuraVisuals(buildAuraPalette(emptyList(), song.id, ink, mood))
            }
            return@LaunchedEffect
        }
        state.value = withContext(Dispatchers.Default) {
            val cropped = cropCoverForPalette(bitmap)
            val palette = Palette.from(cropped).maximumColorCount(24).clearFilters().generate()
            val swatches = palette.swatches.map { it.hsl.clone() to it.population }
            val coverImg = if (Build.VERSION.SDK_INT >= 31) {
                cropped.asImageBitmap()
            } else {
                soften(cropped, 48)
            }
            AuraVisuals(
                palette = buildAuraPalette(swatches, song.id, ink, mood),
                coverArt = coverImg,
                coverKey = link
            )
        }
    }
    return state.value
}

@Composable
internal fun rememberAuraPalette(song: Track?, mood: TrackMood?): AuraPalette =
    rememberAuraVisuals(song, mood).palette

@Composable
internal fun WaveAuraBackdrop(
    song: Track?,
    playing: Boolean,
    mood: TrackMood?,
    pulseTime: Long,
    pulsePositive: Boolean,
    modifier: Modifier = Modifier,
    centerYFraction: Float = 0.40f,
    palette: AuraPalette? = null,
    coverArt: ImageBitmap? = null,
    showCoverBackdrop: Boolean = true
) {
    val context = LocalContext.current
    val style = look
    val visuals = if (palette == null || (showCoverBackdrop && coverArt == null && !song?.art.isNullOrBlank())) {
        rememberAuraVisuals(song, mood)
    } else null
    val resolved = palette ?: visuals?.palette ?: buildAuraPalette(emptyList(), song?.id.orEmpty(), Ink, mood)
    val resolvedCover = if (showCoverBackdrop) coverArt ?: visuals?.coverArt else null
    val isLight = Ink.luminance() > 0.5f
    val animSpec = tween<Color>(if (style.motion) 920 else 0, easing = FastOutSlowInEasing)

    val primary by animateColorAsState(resolved.primary, animSpec, label = "wavePrimary")
    val secondary by animateColorAsState(resolved.secondary, animSpec, label = "waveSecondary")
    val accent by animateColorAsState(resolved.accent, animSpec, label = "waveAccent")
    val bgTop by animateColorAsState(resolved.bgTop, animSpec, label = "waveBgTop")
    val bgMid by animateColorAsState(resolved.bgMid, animSpec, label = "waveBgMid")
    val bgBottom by animateColorAsState(resolved.bgBottom, animSpec, label = "waveBgBottom")

    val samples by vm.wave.collectAsStateWithLifecycle()
    val smoothPlayback by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = if (style.motion) tween(620, easing = EmphasizedEasing) else snap(),
        label = "auraPlayback"
    )

    val activeAnim = style.motion && playing
    val phase = if (activeAnim) {
        rememberInfiniteTransition(label = "waveAura").animateFloat(
            initialValue = 0f,
            targetValue = 40f,
            animationSpec = infiniteRepeatable(tween(42000, easing = LinearEasing), RepeatMode.Reverse),
            label = "wavePhase"
        )
    } else remember { mutableFloatStateOf(2.4f) }

    val pulse = remember { Animatable(0f) }
    LaunchedEffect(pulseTime) {
        if (pulseTime > 0L && style.motion) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(820, easing = FastOutSlowInEasing))
        }
    }

    val shader = remember {
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching {
                WaveAuraShader(context.resources.openRawResource(R.raw.wave_aura).bufferedReader().use { it.readText() })
            }.getOrNull()
        } else null
    }

    Box(modifier) {
        // Base color-matched gradient
        Box(
            Modifier.matchParentSize().drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to bgTop,
                        0.48f to bgMid,
                        1f to bgBottom
                    )
                )
            }
        )
        // Blurred ambient cover backdrop so the background genuinely mirrors the artwork
        if (showCoverBackdrop) {
            Crossfade(
                targetState = resolvedCover,
                animationSpec = tween(if (style.motion) 700 else 0, easing = FastOutSlowInEasing),
                modifier = Modifier.matchParentSize(),
                label = "waveCoverBackdrop"
            ) { img ->
                if (img != null) {
                    val coverModifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.28f
                            scaleY = 1.28f
                        }
                        .then(if (Build.VERSION.SDK_INT >= 31) Modifier.blur(68.dp) else Modifier)
                        .alpha(if (isLight) 0.24f else 0.36f)
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = coverModifier
                    )
                }
            }
            // Subtle contrast scrim over the blurred artwork
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to bgTop.copy(if (isLight) 0.45f else 0.34f),
                        0.45f to Color.Transparent,
                        1f to bgBottom.copy(if (isLight) 0.62f else 0.56f)
                    )
                )
            )
        }
        // Reactive aurora rings overlay isolated so 30fps audio levels never recompose backdrop/controls
        AuraReactiveCanvas(
            samples = samples,
            playing = playing,
            smoothPlayback = smoothPlayback,
            centerYFraction = centerYFraction,
            shader = shader,
            primary = primary,
            secondary = secondary,
            accent = accent,
            phase = phase,
            pulse = pulse,
            pulsePositive = pulsePositive,
            modifier = Modifier.matchParentSize()
        )
    }
}

@Composable
private fun AuraReactiveCanvas(
    samples: List<Float>,
    playing: Boolean,
    smoothPlayback: Float,
    centerYFraction: Float,
    shader: WaveAuraShader?,
    primary: Color,
    secondary: Color,
    accent: Color,
    phase: androidx.compose.runtime.State<Float>,
    pulse: Animatable<Float, *>,
    pulsePositive: Boolean,
    modifier: Modifier = Modifier
) {
    val style = look
    val position = vm.player.position.collectAsStateWithLifecycle()
    val audioLevels by vm.player.audioLevels.collectAsStateWithLifecycle()
    val posVal = position.value
    val sampleIdx = (posVal.elapsed.toDouble() / posVal.duration.coerceAtLeast(1L) * samples.size).toInt()
    val visualizerOn = style.visualizer && style.motion
    val hasLiveAudio = visualizerOn && (audioLevels.rms > 0.005f || audioLevels.bass > 0.005f)
    val rawEnergy = liveAuraEnergy(
        playing = playing,
        visualizerOn = visualizerOn,
        levels = audioLevels,
        fallbackSample = samples.getOrNull(sampleIdx) ?: 0.28f
    )
    val smoothEnergy by animateFloatAsState(
        targetValue = rawEnergy,
        animationSpec = if (style.motion) {
            tween(if (hasLiveAudio) 85 else 220, easing = if (hasLiveAudio) LinearEasing else EmphasizedEasing)
        } else snap(),
        label = "auraEnergy"
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val origin = Offset(w * 0.5f, h * centerYFraction)
        val scale = minOf(w, h) * 0.44f
        val native = drawContext.canvas.nativeCanvas

        drawRect(
            brush = Brush.radialGradient(
                listOf(primary.copy(0.20f), secondary.copy(0.11f), Color.Transparent),
                center = origin,
                radius = maxOf(w, h) * 0.78f
            )
        )

        if (Build.VERSION.SDK_INT >= 33 && shader != null && native.isHardwareAccelerated) {
            shader.draw(
                canvas = native,
                width = w,
                height = h,
                center = origin,
                scale = scale,
                primary = primary,
                secondary = secondary,
                accent = accent,
                phase = phase.value,
                energy = smoothEnergy,
                playing = smoothPlayback > 0.05f,
                pulseAmount = pulse.value,
                pulsePositive = pulsePositive
            )
        } else {
            drawFallbackAura(
                origin = origin,
                baseRadius = scale,
                primary = primary,
                secondary = secondary,
                accent = accent,
                time = phase.value,
                energy = smoothEnergy,
                pulseAmount = pulse.value,
                pulsePositive = pulsePositive
            )
        }
    }
}

@Composable
internal fun MyWaveHomeCard(modifier: Modifier = Modifier) {
    val model = vm
    val nav = actions
    val waveActive by model.waveActive.collectAsStateWithLifecycle()
    val waveState by model.waveState.collectAsStateWithLifecycle()
    val now by model.player.now.collectAsStateWithLifecycle()
    val isPlayingWave = waveActive && now.playing
    val currentTrack = if (waveActive) now.track else null
    val subtitle = when {
        currentTrack != null -> stringResource(R.string.wave_playing_sub, currentTrack.title)
        waveState.config.mood != null -> stringResource(
            R.string.wave_reason_mood,
            stringResource(moodLabelRes(waveState.config.mood!!))
        )
        else -> stringResource(R.string.wave_subtitle)
    }

    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 6.dp)
            .height(92.dp)
            .clip(RoundedCornerShape(cardRadius.coerceAtLeast(18.dp)))
            .border(
                1.dp,
                Brush.linearGradient(listOf(Lilac.copy(0.45f), White.copy(0.10f), Lilac.copy(0.22f))),
                RoundedCornerShape(cardRadius.coerceAtLeast(18.dp))
            )
            .clickable { nav.go("wave") }
    ) {
        WaveAuraBackdrop(
            song = currentTrack,
            playing = isPlayingWave,
            mood = waveState.config.mood,
            pulseTime = waveState.pulseTime,
            pulsePositive = waveState.pulsePositive,
            modifier = Modifier.matchParentSize(),
            centerYFraction = 0.52f
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(
                    listOf(Ink.copy(0.55f), Ink.copy(0.22f), Ink.copy(0.48f))
                )
            )
        )
        Row(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = Lilac)
                    Text(
                        stringResource(R.string.my_wave),
                        color = White,
                        fontFamily = uiFont,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Label(
                    subtitle,
                    12,
                    White.copy(0.78f),
                    FontWeight.Medium,
                    lines = 1,
                    modifier = Modifier.padding(top = 4.dp, end = 12.dp)
                )
            }
            Box(
                Modifier
                    .size(48.dp)
                    .shadow(12.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(lerp(Lilac, Color.White, 0.14f), Lilac)))
                    .border(1.dp, Color.White.copy(0.45f), CircleShape)
                    .clickable {
                        if (isPlayingWave) nav.go("wave")
                        else {
                            model.startMyWave()
                            nav.go("wave")
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (isPlayingWave) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.start_wave),
                    tint = Lilac.contrast(),
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MyWaveScreen() {
    val model = vm
    val nav = actions
    val now by model.player.now.collectAsStateWithLifecycle()
    val waveActive by model.waveActive.collectAsStateWithLifecycle()
    val waveState by model.waveState.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val feedback by model.waveFeedback.collectAsStateWithLifecycle()
    val uiScope = rememberCoroutineScope()
    val style = look
    var showTune by remember { mutableStateOf(false) }
    var swipeDir by remember { mutableIntStateOf(1) }
    val likePop = remember { Animatable(1f) }
    val dislikePop = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        if (!waveActive || now.queue.isEmpty()) {
            model.startMyWave()
        }
    }

    val song = if (waveActive) now.track else null
    val liked = song != null && lib.likes.any { it.id == song.id }
    val disliked = song != null && feedback.any { it.trackId == song.id && it.disliked }
    val currentReason = song?.let { waveState.reasons[it.id] }
    val hasActiveFilter = waveState.config.character != WaveCharacter.DEFAULT ||
        waveState.config.mood != null || waveState.config.hideLiked ||
        waveState.config.focus != WaveFocus.CURRENT_VIBE
    val auraVisuals = rememberAuraVisuals(song, waveState.config.mood)
    val auraPalette = auraVisuals.palette
    val auraAnim = tween<Color>(if (style.motion) 920 else 0, easing = FastOutSlowInEasing)
    val scrimTop by animateColorAsState(auraPalette.bgTop, auraAnim, label = "auraScrimTop")
    val scrimBottom by animateColorAsState(auraPalette.bgBottom, auraAnim, label = "auraScrimBottom")
    val auraAccent by animateColorAsState(auraPalette.accent, auraAnim, label = "auraUiAccent")

    val bento = style.mode == "bento"
    val tactile = style.isTactileBento
    val light = Ink.luminance() > 0.5f
    val accentTint = Lilac
    val baseBg = if (bento) Ink else scrimBottom
    Box(Modifier.fillMaxSize().background(baseBg)) {
        if (bento) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val bloomAlpha = if (light) 0.22f else 0.30f
                drawRect(
                    Brush.radialGradient(
                        listOf(auraPalette.primary.copy(alpha = bloomAlpha), Color.Transparent),
                        center = Offset(w * 0.25f, h * 0.28f),
                        radius = w * 0.98f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(auraPalette.secondary.copy(alpha = bloomAlpha * 0.90f), Color.Transparent),
                        center = Offset(w * 0.85f, h * 0.42f),
                        radius = w * 0.92f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(accentTint.copy(alpha = bloomAlpha * 0.55f), Color.Transparent),
                        center = Offset(w * 0.50f, h * 0.78f),
                        radius = w * 0.85f
                    )
                )
                drawRect(bentoGrainBrush(), alpha = if (light) 0.45f else 0.35f)
            }
        } else {
            WaveAuraBackdrop(
                song = song,
                playing = waveActive && now.playing,
                mood = waveState.config.mood,
                pulseTime = waveState.pulseTime,
                pulsePositive = waveState.pulsePositive,
                modifier = Modifier.fillMaxSize(),
                centerYFraction = 0.37f,
                palette = auraPalette,
                coverArt = auraVisuals.coverArt,
                showCoverBackdrop = true
            )
            // Soft readability scrim at bottom & top
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to scrimTop.copy(0.42f),
                        0.24f to Color.Transparent,
                        0.62f to Color.Transparent,
                        0.96f to scrimBottom.copy(0.84f)
                    )
                )
            )
        }

        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top chrome — pixel-symmetric: Back on left, centered title, Queue on right
            Box(Modifier.fillMaxWidth().height(44.dp)) {
                Box(Modifier.align(Alignment.CenterStart)) {
                    DeckButton(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        R.string.back,
                        size = 40.dp,
                        shape = 14.dp
                    ) { nav.back() }
                }
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 52.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        stringResource(R.string.my_wave),
                        color = White,
                        fontFamily = uiFont,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.4).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (hasActiveFilter) {
                        val chipText = buildString {
                            if (waveState.config.mood != null) append(stringResource(moodLabelRes(waveState.config.mood!!)))
                            if (waveState.config.character != WaveCharacter.DEFAULT) {
                                if (isNotEmpty()) append(" · ")
                                append(stringResource(characterLabelRes(waveState.config.character)))
                            }
                            if (isEmpty() && waveState.config.hideLiked) append(stringResource(R.string.no_likes_wave))
                        }
                        if (tactile) {
                            Text(
                                text = chipText,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Lilac,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Label(chipText, 11, Lilac, FontWeight.SemiBold, lines = 1)
                        }
                    }
                }
                Box(Modifier.align(Alignment.CenterEnd)) {
                    DeckButton(
                        Icons.AutoMirrored.Rounded.QueueMusic,
                        R.string.queue,
                        size = 40.dp,
                        shape = 14.dp
                    ) { nav.overlay(Overlay.Queue) }
                }
            }

            AnimatedVisibility(visible = waveState.anchorTrack != null) {
                waveState.anchorTrack?.let { anchor ->
                    Row(
                        Modifier
                            .padding(top = 6.dp)
                            .clip(CircleShape)
                            .background(Lilac.copy(if (bento && light) 0.14f else 0.22f))
                            .border(1.dp, Lilac.copy(0.45f), CircleShape)
                            .clickable { model.clearAuraAnchor() }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(13.dp), tint = Lilac)
                        Label(
                            stringResource(R.string.wave_reason_anchor, anchor.title),
                            11,
                            White,
                            FontWeight.SemiBold,
                            lines = 1,
                            modifier = Modifier.widthIn(max = 220.dp)
                        )
                        Icon(Icons.Rounded.Close, stringResource(R.string.close), Modifier.size(14.dp), tint = White.copy(0.75f))
                    }
                }
            }

            when {
                waveState.loading && song == null -> {
                    Spacer(Modifier.weight(1f))
                    CircularProgressIndicator(Modifier.size(42.dp), color = Lilac, strokeWidth = 3.dp)
                    Spacer(Modifier.height(16.dp))
                    Label(stringResource(R.string.wave_loading), 15, White.copy(0.85f), FontWeight.SemiBold)
                    Spacer(Modifier.weight(1.2f))
                }
                waveState.error != null && song == null -> {
                    Spacer(Modifier.weight(1f))
                    Notice(Icons.Rounded.AutoAwesome, waveState.error!!) { model.startMyWave(forceRefresh = true) }
                    Spacer(Modifier.weight(1.2f))
                }
                else -> {
                    Spacer(Modifier.weight(0.55f))

                    // Center artwork with breathing scale & spring swipe-to-skip
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val artSide = (maxWidth * 0.66f).coerceIn(190.dp, 286.dp)
                        val dragX = remember(song?.id) { Animatable(0f) }
                        val coverScale by animateFloatAsState(
                            targetValue = if (now.playing) 1f else 0.90f,
                            animationSpec = if (style.motion) smoothSpring() else snap(),
                            label = "waveCoverBreath"
                        )
                        val coverElevation by animateDpAsState(
                            targetValue = if (now.playing) 28.dp else 10.dp,
                            animationSpec = if (style.motion) smoothSpring() else snap(),
                            label = "waveCoverShadow"
                        )
                        val shape = RoundedCornerShape(cardRadius.coerceAtLeast(22.dp))
                        val artFrameMod = if (bento) {
                            Modifier
                                .size(artSide)
                                .offset { IntOffset(dragX.value.roundToInt(), 0) }
                                .graphicsLayer {
                                    scaleX = coverScale
                                    scaleY = coverScale
                                    rotationZ = (dragX.value / 34f).coerceIn(-8f, 8f)
                                }
                                .then(
                                    if (tactile) Modifier.bentoArtGlow(
                                        auraPalette.primary,
                                        cardRadius.coerceAtLeast(22.dp),
                                        intensity = if (now.playing) 1.35f else 0.7f
                                    ) else Modifier
                                )
                                .bentoSurface(
                                    corner = cardRadius.coerceAtLeast(22.dp),
                                    elevation = if (now.playing) 20.dp else 6.dp,
                                    fill = Panel
                                )
                        } else {
                            Modifier
                                .size(artSide)
                                .offset { IntOffset(dragX.value.roundToInt(), 0) }
                                .graphicsLayer {
                                    scaleX = coverScale
                                    scaleY = coverScale
                                    rotationZ = (dragX.value / 34f).coerceIn(-8f, 8f)
                                }
                                .shadow(coverElevation, shape)
                                .clip(shape)
                                .border(
                                    1.5.dp,
                                    Brush.linearGradient(
                                        listOf(Color.White.copy(0.38f), Color.White.copy(0.08f), auraAccent.copy(0.45f))
                                    ),
                                    shape
                                )
                        }
                        Box(
                            artFrameMod
                                .pointerInput(song?.id) {
                                    detectHorizontalDragGestures(
                                        onDragEnd = {
                                            uiScope.launch {
                                                when {
                                                    dragX.value < -120f -> {
                                                        swipeDir = 1
                                                        dragX.animateTo(-420f, tween(170, easing = EmphasizedEasing))
                                                        model.player.next()
                                                    }
                                                    dragX.value > 120f -> {
                                                        swipeDir = -1
                                                        dragX.animateTo(420f, tween(170, easing = EmphasizedEasing))
                                                        model.player.previous()
                                                    }
                                                    else -> dragX.animateTo(0f, smoothSpring())
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            uiScope.launch { dragX.animateTo(0f, smoothSpring()) }
                                        }
                                    ) { change, delta ->
                                        change.consume()
                                        uiScope.launch { dragX.snapTo(dragX.value + delta) }
                                    }
                                }
                        ) {
                            AnimatedContent(
                                targetState = song,
                                transitionSpec = {
                                    val dir = swipeDir
                                    (slideInHorizontally(tween(300, easing = EmphasizedEasing)) { (it * 0.28f * dir).roundToInt() } +
                                        scaleIn(tween(300, easing = EmphasizedEasing), 0.92f) +
                                        fadeIn(tween(240, easing = EmphasizedEasing)))
                                        .togetherWith(
                                            slideOutHorizontally(tween(220, easing = EmphasizedEasing)) { (-it * 0.28f * dir).roundToInt() } +
                                                scaleOut(tween(220), 0.92f) +
                                                fadeOut(tween(170))
                                        )
                                },
                                modifier = Modifier.matchParentSize(),
                                label = "waveArt"
                            ) { t ->
                                MixArtwork(t, Modifier.fillMaxSize(), cardRadius.coerceAtLeast(22.dp))
                            }
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    // Live reason or feedback pill
                    AnimatedVisibility(visible = waveState.feedbackNotice != null, enter = fadeIn(), exit = fadeOut()) {
                        waveState.feedbackNotice?.let { noticeRes ->
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .background(if (waveState.pulsePositive) Lilac.copy(0.22f) else Pink.copy(0.22f))
                                    .border(
                                        1.dp,
                                        if (waveState.pulsePositive) Lilac.copy(0.55f) else Pink.copy(0.55f),
                                        CircleShape
                                    )
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Label(stringResource(noticeRes), 12, White, FontWeight.Bold)
                            }
                        }
                    }
                    AnimatedVisibility(visible = waveState.feedbackNotice == null, enter = fadeIn(), exit = fadeOut()) {
                        if (bento) {
                            BentoBadge(
                                text = waveReasonText(currentReason),
                                accent = hasActiveFilter,
                                dot = waveActive && now.playing,
                                pulsingDot = tactile && waveActive && now.playing,
                                modifier = Modifier.widthIn(max = 280.dp)
                            )
                        } else {
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(White.copy(0.09f))
                                    .border(1.dp, White.copy(0.14f), CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(13.dp), tint = auraAccent)
                                Label(
                                    waveReasonText(currentReason),
                                    12,
                                    White.copy(0.86f),
                                    FontWeight.Medium,
                                    lines = 1,
                                    modifier = Modifier.widthIn(max = 260.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.weight(0.5f))

                    // Track info
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Crossfade(
                                song?.title.orEmpty(),
                                modifier = if (song != null) {
                                    Modifier.clip(RoundedCornerShape(8.dp))
                                        .clickable(onClickLabel = stringResource(R.string.open_track_on_artist)) {
                                            nav.openArtist(song, song)
                                        }.padding(horizontal = 2.dp, vertical = 1.dp)
                                } else Modifier,
                                label = "waveTitle"
                            ) { t ->
                                Text(
                                    t.ifBlank { stringResource(R.string.my_wave) },
                                    color = White,
                                    fontFamily = uiFont,
                                    fontSize = 23.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-0.6).sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Label(
                                song?.artist.orEmpty(),
                                15,
                                White.copy(0.72f),
                                FontWeight.Medium,
                                modifier = Modifier.padding(top = 3.dp).then(
                                    if (song != null) {
                                        Modifier.clip(RoundedCornerShape(8.dp))
                                            .clickable(onClickLabel = stringResource(R.string.open_artist)) {
                                                nav.openArtist(song, null)
                                            }.padding(horizontal = 2.dp, vertical = 1.dp)
                                    } else Modifier
                                )
                            )
                        }
                        if (song != null) {
                            DeckButton(Icons.Rounded.MoreHoriz, R.string.more, size = 38.dp) {
                                nav.overlay(Overlay.Menu(song))
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    if (song != null) {
                        if (bento) BentoWaveform(song) else WaveControl(song, compact = true)
                    }

                    Spacer(Modifier.height(18.dp))

                    // Primary transport with prominent Dislike & Like
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        // Dislike button
                        val dislikeBg by animateColorAsState(
                            when {
                                disliked -> Pink.copy(if (bento && light) 0.14f else 0.24f)
                                bento -> Panel
                                else -> White.copy(0.08f)
                            },
                            label = "dislikeBg"
                        )
                        val dislikeRim by animateColorAsState(
                            when {
                                disliked -> Pink.copy(0.65f)
                                bento -> bentoHairline()
                                else -> White.copy(0.16f)
                            },
                            label = "dislikeRim"
                        )
                        Box(
                            Modifier
                                .size(50.dp)
                                .graphicsLayer {
                                    scaleX = dislikePop.value
                                    scaleY = dislikePop.value
                                    rotationZ = (1f - dislikePop.value) * -28f
                                }
                                .clip(CircleShape)
                                .background(dislikeBg)
                                .border(1.dp, dislikeRim, CircleShape)
                                .pressClick(0.88f) {
                                    swipeDir = 1
                                    if (style.motion) uiScope.launch {
                                        dislikePop.snapTo(0.80f)
                                        dislikePop.animateTo(1f, bouncySpring())
                                    }
                                    song?.let { model.waveDislike(it) }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (disliked) Icons.Rounded.ThumbDown else Icons.Rounded.ThumbDownOffAlt,
                                contentDescription = stringResource(R.string.wave_dislike),
                                tint = if (disliked) Pink else White.copy(0.92f),
                                modifier = Modifier.size(23.dp)
                            )
                        }

                        DeckButton(Icons.Rounded.SkipPrevious, R.string.previous, size = 44.dp) {
                            swipeDir = -1
                            model.player.previous()
                        }

                        if (bento) {
                            PlayButton(now, 68.dp)
                        } else {
                            DeckPlay(
                                playing = now.playing,
                                loading = now.buffering || waveState.loading,
                                label = if (now.playing) R.string.pause else R.string.play,
                                diameter = 70.dp
                            ) {
                                if (song != null) model.player.toggle() else model.startMyWave()
                            }
                        }

                        DeckButton(Icons.Rounded.SkipNext, R.string.next, size = 44.dp) {
                            swipeDir = 1
                            model.player.next()
                        }

                        // Like button
                        val likeBg by animateColorAsState(
                            when {
                                liked -> Lilac.copy(if (bento && light) 0.14f else 0.26f)
                                bento -> Panel
                                else -> White.copy(0.08f)
                            },
                            label = "likeBg"
                        )
                        val likeRim by animateColorAsState(
                            when {
                                liked -> Lilac.copy(0.70f)
                                bento -> bentoHairline()
                                else -> White.copy(0.16f)
                            },
                            label = "likeRim"
                        )
                        Box(
                            Modifier
                                .size(50.dp)
                                .graphicsLayer { scaleX = likePop.value; scaleY = likePop.value }
                                .clip(CircleShape)
                                .background(likeBg)
                                .border(1.dp, likeRim, CircleShape)
                                .pressClick(0.88f) {
                                    if (style.motion) uiScope.launch {
                                        likePop.snapTo(1.32f)
                                        likePop.animateTo(1f, bouncySpring())
                                    }
                                    song?.let { if (liked) model.like(it) else model.waveLike(it) }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = stringResource(if (liked) R.string.unlike else R.string.like),
                                tint = if (liked) Lilac else White.copy(0.92f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(22.dp))

                    // Bottom frosted action bar
                    val barMod = if (bento) {
                        Modifier.bentoSurface(28.dp, elevation = 6.dp, fill = Panel)
                    } else {
                        Modifier.frost(28.dp, base = lerp(scrimBottom, Panel, 0.54f))
                    }
                    Row(
                        barMod.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Pill(
                            text = stringResource(R.string.wave_tune),
                            selected = hasActiveFilter,
                            icon = Icons.Rounded.Tune
                        ) { showTune = true }
                        DeckButton(Icons.Rounded.Refresh, R.string.wave_shift_vibe, size = 38.dp) {
                            model.shiftWaveVibe()
                        }
                        DeckButton(Icons.Rounded.Lyrics, R.string.lyrics, size = 38.dp) {
                            nav.overlay(Overlay.Lyrics)
                        }
                        if (song != null) {
                            DeckButton(Icons.Rounded.AddCircleOutline, R.string.add_to, size = 38.dp) {
                                nav.overlay(Overlay.Choose(song))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    if (showTune) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val sheetBg = if (bento || light) Panel else lerp(Ink, Panel, .86f)
        ModalBottomSheet(
            onDismissRequest = { showTune = false },
            sheetState = sheetState,
            containerColor = sheetBg,
            contentColor = White,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            dragHandle = {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp, 4.dp).background(if (bento && light) Color.Black.copy(.16f) else White.copy(.24f), CircleShape))
                }
            }
        ) {
            WaveTuneSheet(
                config = waveState.config,
                onChange = { model.updateWaveConfig(it) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WaveTuneSheet(config: WaveConfig, onChange: (WaveConfig) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Label(stringResource(R.string.wave_tune), 22, White, FontWeight.Bold)

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label(stringResource(R.string.wave_focus), 13, Quiet, FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WaveFocus.entries.forEach { focus ->
                    Pill(
                        text = stringResource(focusLabelRes(focus)),
                        selected = config.focus == focus
                    ) { onChange(config.copy(focus = focus)) }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label(stringResource(R.string.wave_character), 13, Quiet, FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WaveCharacter.entries.forEach { character ->
                    Pill(
                        text = stringResource(characterLabelRes(character)),
                        selected = config.character == character
                    ) { onChange(config.copy(character = character)) }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Label(stringResource(R.string.wave_mood), 13, Quiet, FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Pill(
                    text = stringResource(R.string.wave_mood_any),
                    selected = config.mood == null
                ) { onChange(config.copy(mood = null)) }
                TrackMood.entries.forEach { mood ->
                    Pill(
                        text = stringResource(moodLabelRes(mood)),
                        selected = config.mood == mood,
                        icon = moodIcon(mood)
                    ) { onChange(config.copy(mood = if (config.mood == mood) null else mood)) }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .frost(16.dp, base = lerp(Ink, Panel, 0.55f))
                .clickable { onChange(config.copy(hideLiked = !config.hideLiked)) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Label(stringResource(R.string.no_likes_wave), 15, White, FontWeight.Medium, modifier = Modifier.weight(1f))
            GlassSwitch(config.hideLiked, { onChange(config.copy(hideLiked = it)) })
        }
    }
}
