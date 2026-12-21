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
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.Track
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveReason
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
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

@Composable
internal fun waveReasonText(reason: WaveReason?): String = when (reason) {
    is WaveReason.SimilarTo -> stringResource(R.string.wave_reason_similar, reason.title)
    is WaveReason.LikedNow -> stringResource(R.string.wave_reason_liked_now, reason.title)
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

@Composable
internal fun WaveAuraBackdrop(
    song: Track?,
    playing: Boolean,
    mood: TrackMood?,
    pulseTime: Long,
    pulsePositive: Boolean,
    modifier: Modifier = Modifier,
    centerYFraction: Float = 0.40f
) {
    val context = LocalContext.current
    val style = look
    val pair = deckColors(song)
    val moodTint = mood?.let(::moodAccent)
    val targetPrimary = if (moodTint != null) lerp(pair.edge, moodTint, 0.52f) else pair.edge
    val targetSecondary = if (moodTint != null) lerp(pair.opposite, moodTint, 0.30f) else pair.opposite
    val targetAccent = lerp(Lilac, Color.White, 0.25f)

    val primary by animateColorAsState(targetPrimary, tween(if (style.motion) 720 else 0), label = "wavePrimary")
    val secondary by animateColorAsState(targetSecondary, tween(if (style.motion) 860 else 0), label = "waveSecondary")
    val accent by animateColorAsState(targetAccent, tween(if (style.motion) 620 else 0), label = "waveAccent")

    val samples by vm.wave.collectAsStateWithLifecycle()
    val position = vm.player.position.collectAsStateWithLifecycle()
    val posVal = position.value
    val sampleIdx = (posVal.elapsed.toDouble() / posVal.duration.coerceAtLeast(1L) * samples.size).toInt()
    val rawEnergy = if (playing) (samples.getOrNull(sampleIdx) ?: 0.28f) else 0.08f
    val smoothEnergy by animateFloatAsState(
        targetValue = rawEnergy,
        animationSpec = if (style.motion) tween(220, easing = EmphasizedEasing) else snap(),
        label = "auraEnergy"
    )
    val smoothPlayback by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = if (style.motion) tween(620, easing = EmphasizedEasing) else snap(),
        label = "auraPlayback"
    )

    val activeAnim = style.motion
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

    Canvas(modifier.background(Ink)) {
        val w = size.width
        val h = size.height
        val origin = Offset(w * 0.5f, h * centerYFraction)
        val scale = minOf(w, h) * 0.44f
        val native = drawContext.canvas.nativeCanvas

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
        waveState.config.mood != null || waveState.config.hideLiked

    Box(Modifier.fillMaxSize().background(Ink)) {
        WaveAuraBackdrop(
            song = song,
            playing = waveActive && now.playing,
            mood = waveState.config.mood,
            pulseTime = waveState.pulseTime,
            pulsePositive = waveState.pulsePositive,
            modifier = Modifier.fillMaxSize(),
            centerYFraction = 0.37f
        )
        // Soft readability scrim at bottom & top
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Ink.copy(0.45f),
                    0.22f to Color.Transparent,
                    0.62f to Color.Transparent,
                    0.96f to Ink.copy(0.86f)
                )
            )
        )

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
                        Label(chipText, 11, Lilac, FontWeight.SemiBold, lines = 1)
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
                        Box(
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
                                        listOf(Color.White.copy(0.38f), Color.White.copy(0.08f), Lilac.copy(0.35f))
                                    ),
                                    shape
                                )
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
                        Row(
                            Modifier
                                .clip(CircleShape)
                                .background(White.copy(0.09f))
                                .border(1.dp, White.copy(0.14f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(13.dp), tint = Lilac)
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

                    Spacer(Modifier.weight(0.5f))

                    // Track info
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Crossfade(song?.title.orEmpty(), label = "waveTitle") { t ->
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
                                modifier = Modifier.padding(top = 3.dp)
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
                        WaveControl(song, compact = true)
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
                            if (disliked) Pink.copy(0.24f) else White.copy(0.08f),
                            label = "dislikeBg"
                        )
                        val dislikeRim by animateColorAsState(
                            if (disliked) Pink.copy(0.65f) else White.copy(0.16f),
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

                        DeckPlay(
                            playing = now.playing,
                            loading = now.buffering || waveState.loading,
                            label = if (now.playing) R.string.pause else R.string.play,
                            diameter = 70.dp
                        ) {
                            if (song != null) model.player.toggle() else model.startMyWave()
                        }

                        DeckButton(Icons.Rounded.SkipNext, R.string.next, size = 44.dp) {
                            swipeDir = 1
                            model.player.next()
                        }

                        // Like button
                        val likeBg by animateColorAsState(
                            if (liked) Lilac.copy(0.26f) else White.copy(0.08f),
                            label = "likeBg"
                        )
                        val likeRim by animateColorAsState(
                            if (liked) Lilac.copy(0.70f) else White.copy(0.16f),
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
                    Row(
                        Modifier
                            .frost(28.dp, base = lerp(Ink, Panel, 0.72f))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Pill(
                            text = stringResource(R.string.wave_tune),
                            selected = hasActiveFilter,
                            icon = Icons.Rounded.Tune
                        ) { showTune = true }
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
        val sheetBg = if (Ink.luminance() > .5f) Panel else lerp(Ink, Panel, .86f)
        ModalBottomSheet(
            onDismissRequest = { showTune = false },
            sheetState = sheetState,
            containerColor = sheetBg,
            contentColor = White,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(38.dp, 4.dp).background(White.copy(.24f), CircleShape))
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
