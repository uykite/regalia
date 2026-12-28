package app.regalia.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.DjSetKind
import app.regalia.domain.Track
import app.regalia.domain.TrackMixProfile
import app.regalia.domain.clock
import app.regalia.playback.SmartMixState
import app.regalia.playback.TransitionStyle
import kotlin.math.roundToInt

private fun DjSetKind.labelRes(): Int = when (this) {
    DjSetKind.CURRENT_VIBE -> R.string.dj_kind_vibe
    DjSetKind.FORGOTTEN_LIKES -> R.string.dj_kind_forgotten
    DjSetKind.ARTIST_SPOTLIGHT -> R.string.dj_kind_artist
    DjSetKind.FRESH_DISCOVERY -> R.string.dj_kind_discovery
    DjSetKind.TIME_OF_DAY -> R.string.dj_kind_time
    DjSetKind.ENERGY_SHIFT -> R.string.dj_kind_energy
    DjSetKind.USER_REQUEST -> R.string.dj_kind_request
}

@Composable internal fun mixStyleLabel(style: TransitionStyle): String = stringResource(
    when (style) {
        TransitionStyle.BEATMATCH_BASS_SWAP -> R.string.mix_style_beatmatch
        TransitionStyle.HARMONIC_BLEND -> R.string.mix_style_harmonic
        TransitionStyle.ECHO_WASHOUT -> R.string.mix_style_echo
        TransitionStyle.SMOOTH_AMBIENT -> R.string.mix_style_smooth
        TransitionStyle.CLEAN_DROP_IN -> R.string.mix_style_drop
        TransitionStyle.MANUAL_FADE -> R.string.mix_style_manual
    }
)

@Composable internal fun ProAutoMixHud(
    mixState: SmartMixState,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(visible = mixState.active || mixState.armed, modifier = modifier) {
        val styleText = mixStyleLabel(mixState.style)
        val telemetry = remember(mixState.fromBpm, mixState.toBpm, mixState.fromCamelot, mixState.toCamelot, mixState.beatMatched) {
            buildList {
                when {
                    mixState.fromBpm > 0 && mixState.toBpm > 0 && mixState.fromBpm != mixState.toBpm ->
                        add("${mixState.fromBpm}→${mixState.toBpm} BPM")
                    mixState.fromBpm > 0 -> add("${mixState.fromBpm} BPM")
                    mixState.toBpm > 0 -> add("${mixState.toBpm} BPM")
                }
                if (mixState.fromCamelot.isNotBlank() && mixState.toCamelot.isNotBlank()) {
                    add("${mixState.fromCamelot} → ${mixState.toCamelot}")
                }
                if (mixState.beatMatched) add("SYNC")
            }.joinToString(" · ")
        }
        val title = if (mixState.active) {
            stringResource(R.string.mix_active_label, mixState.toTitle.ifBlank { "Next" })
        } else {
            stringResource(R.string.mix_armed_label, mixState.toTitle.ifBlank { "Next" })
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp)
                .frost(16.dp, selected = mixState.active)
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Rounded.GraphicEq,
                    null,
                    Modifier.size(14.dp),
                    tint = if (mixState.active) Lilac else Quiet
                )
                Label(
                    title,
                    12,
                    if (mixState.active) Lilac else White,
                    FontWeight.Bold,
                    lines = 1,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(Lilac.copy(alpha = if (mixState.active) 0.22f else 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        styleText.uppercase(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Lilac
                    )
                }
            }
            if (telemetry.isNotBlank()) {
                Text(
                    telemetry,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = Quiet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (mixState.active) {
                LinearProgressIndicator(
                    progress = { mixState.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                    color = Lilac,
                    trackColor = White.copy(0.14f)
                )
            }
        }
    }
}

@Composable internal fun FloatingDjPill(modifier: Modifier = Modifier) {
    val model = vm
    val nav = actions
    val djOn by model.djActive.collectAsStateWithLifecycle()
    val djSt by model.djState.collectAsStateWithLifecycle()
    if (!djOn) return
    val set = djSt.currentSet
    Row(
        modifier
            .clip(CircleShape)
            .background(Panel.copy(0.92f))
            .border(1.dp, Lilac.copy(0.45f), CircleShape)
            .padding(start = 11.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            Modifier
                .clip(CircleShape)
                .clickable { nav.expand(false); nav.go("dj") }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Lilac))
            Label(
                "DJ · ${set?.title ?: stringResource(R.string.dj_title)}",
                12,
                White,
                FontWeight.Bold,
                lines = 1,
                modifier = Modifier.widthIn(max = 170.dp)
            )
        }
        Box(
            Modifier
                .clip(CircleShape)
                .background(Lilac.copy(0.20f))
                .combinedClickable(
                    onClick = { model.switchDjSet() },
                    onLongClick = { nav.overlay(Overlay.DjRequest) }
                )
                .padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            if (djSt.switching) {
                CircularProgressIndicator(Modifier.size(12.dp), color = Lilac, strokeWidth = 1.6.dp)
            } else {
                Label(stringResource(R.string.dj_pill_switch), 11, Lilac, FontWeight.Bold)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun DjScreen() {
    val model = vm
    val nav = actions
    val style = look
    val djState by model.djState.collectAsStateWithLifecycle()
    val djActive by model.djActive.collectAsStateWithLifecycle()
    val now by model.player.now.collectAsStateWithLifecycle()
    val mixState by model.player.smartMixState.collectAsStateWithLifecycle()
    val mixProfiles by model.mixProfiles.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (!djActive || djState.currentSet == null) {
            model.startDj(forceRestart = false)
        }
    }

    val currentSet = djState.currentSet
    val lilacColor = Lilac
    val accent = remember(currentSet?.accentArgb, lilacColor) {
        currentSet?.let { Color(it.accentArgb) } ?: lilacColor
    }
    val smoothAccent by animateColorAsState(accent, tween(if (style.motion) 550 else 0), label = "djAccent")
    val light = Ink.luminance() > 0.5f
    val bgColor = Ink

    Box(
        Modifier
            .fillMaxSize()
            .background(bgColor)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(smoothAccent.copy(alpha = if (light) 0.18f else 0.30f), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.18f),
                        radius = size.width * 0.95f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(lilacColor.copy(alpha = if (light) 0.08f else 0.14f), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.78f),
                        radius = size.width * 0.85f
                    )
                )
            }
    ) {
        Column(
            Modifier
                .widthIn(max = 620.dp)
                .fillMaxSize()
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DeckButton(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, size = 38.dp, shape = 13.dp) {
                    nav.back()
                }
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Label(stringResource(R.string.dj_title), 22, White, FontWeight.ExtraBold)
                        Box(
                            Modifier
                                .clip(CircleShape)
                                .background(smoothAccent.copy(alpha = 0.22f))
                                .border(1.dp, smoothAccent.copy(alpha = 0.45f), CircleShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                stringResource(if (djActive) R.string.dj_live else R.string.dj_ready),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = smoothAccent
                            )
                        }
                    }
                    Label(stringResource(R.string.dj_subtitle), 11, Quiet, FontWeight.Medium)
                }
                // AutoMix toggle chip
                Row(
                    Modifier
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(if (djState.autoMixEnabled) Lilac.copy(0.20f) else Panel)
                        .border(1.dp, if (djState.autoMixEnabled) Lilac.copy(0.55f) else Edge, CircleShape)
                        .pressClick(0.95f) { model.toggleDjAutoMix(!djState.autoMixEnabled) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.GraphicEq, null, Modifier.size(14.dp), tint = if (djState.autoMixEnabled) Lilac else Quiet)
                    Label(
                        "Mix",
                        12,
                        if (djState.autoMixEnabled) Lilac else Quiet,
                        FontWeight.Bold
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Visual Host Card
                if (djState.loading && currentSet == null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .frost(22.dp, selected = true),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), color = Lilac, strokeWidth = 2.5.dp)
                    }
                } else if (djState.error != null && currentSet == null) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .frost(22.dp)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Label(stringResource(djState.error!!), 14, Quiet, FontWeight.Medium, lines = 3)
                        Pill(stringResource(R.string.retry), selected = true, icon = Icons.Rounded.Refresh) {
                            model.startDj(forceRestart = true)
                        }
                    }
                } else if (currentSet != null) {
                    AnimatedContent(
                        targetState = currentSet,
                        transitionSpec = {
                            (fadeIn(tween(240)) + slideInVertically(tween(260)) { it / 6 })
                                .togetherWith(fadeOut(tween(150)) + slideOutVertically(tween(180)) { -it / 8 })
                        },
                        label = "djHostCard"
                    ) { set ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            smoothAccent.copy(alpha = if (light) 0.16f else 0.24f),
                                            Panel.copy(alpha = 0.94f)
                                        )
                                    )
                                )
                                .border(1.dp, smoothAccent.copy(alpha = 0.35f), RoundedCornerShape(24.dp))
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    stringResource(R.string.dj_set_badge, set.setNumber, stringResource(set.kind.labelRes())),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                    color = smoothAccent
                                )
                                if (set.bpmSummary.isNotBlank()) {
                                    Text(
                                        set.bpmSummary,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Quiet
                                    )
                                }
                            }
                            Label(set.title, 22, White, FontWeight.ExtraBold, lines = 2)
                            Label(set.commentary, 14, White.copy(alpha = 0.80f), FontWeight.Normal, lines = 4)
                        }
                    }
                }

                // Active Track Deck (isolated audioLevels halo + isolated progress bar)
                val activeTrack = now.track ?: currentSet?.tracks?.firstOrNull()
                if (activeTrack != null) {
                    val liked = activeTrack.id in lib.likedIds
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .frost(24.dp)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            DjReactiveCover(activeTrack, now.playing, smoothAccent)
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clickable { nav.expand(true) }
                            ) {
                                Label(activeTrack.title, 17, White, FontWeight.Bold, lines = 2)
                                Label(activeTrack.artist, 13, Quiet, FontWeight.Medium, lines = 1, modifier = Modifier.padding(top = 2.dp))
                                mixProfiles[activeTrack.id]?.let { prof ->
                                    val badge = buildString {
                                        if (prof.bpm in 45f..220f) append("${prof.bpm.roundToInt()} BPM")
                                        if (prof.camelot.isNotBlank()) {
                                            if (isNotEmpty()) append(" · ")
                                            append(prof.camelot)
                                        }
                                    }
                                    if (badge.isNotBlank()) {
                                        Text(
                                            badge,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = smoothAccent,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                }
                            }
                            Action(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                if (liked) R.string.unlike else R.string.like,
                                if (liked) Lilac else White
                            ) {
                                model.like(activeTrack)
                            }
                        }

                        // Isolated position progress bar
                        DjTrackProgressBar(smoothAccent)

                        // Live Pro AutoMix HUD
                        ProAutoMixHud(mixState)

                        // Transport controls
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            DeckButton(Icons.Rounded.SkipPrevious, R.string.previous, size = 44.dp) {
                                model.player.previous()
                            }
                            PlayButton(now, 62.dp)
                            DeckButton(Icons.Rounded.SkipNext, R.string.next, size = 44.dp) {
                                model.player.next()
                            }
                            DeckButton(Icons.Rounded.Tune, R.string.sound_studio, size = 44.dp) {
                                nav.overlay(Overlay.Eq)
                            }
                        }
                    }
                }

                // Signature Spotify-style DJ Pivot Controls
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(60.dp)
                            .clip(RoundedCornerShape(30.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(smoothAccent, lerp(smoothAccent, Lilac, 0.45f))
                                )
                            )
                            .combinedClickable(
                                onClick = { model.switchDjSet() },
                                onLongClick = { nav.overlay(Overlay.DjRequest) }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            if (djState.switching) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = smoothAccent.contrast(), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp), tint = smoothAccent.contrast())
                            }
                            Column {
                                Label(
                                    stringResource(R.string.dj_switch_set),
                                    14,
                                    smoothAccent.contrast(),
                                    FontWeight.ExtraBold
                                )
                                Label(
                                    stringResource(R.string.dj_switch_hint),
                                    10,
                                    smoothAccent.contrast().copy(alpha = 0.78f),
                                    FontWeight.Medium
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .background(Panel)
                            .border(1.dp, Edge, CircleShape)
                            .pressClick(0.92f) { nav.overlay(Overlay.DjRequest) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.ChatBubbleOutline, stringResource(R.string.dj_request_title), Modifier.size(23.dp), tint = White)
                    }
                }

                // Upcoming set preview chip
                djState.upcomingSet?.let { nextSet ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .frost(16.dp)
                            .clickable { model.switchDjSet() }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(16.dp), tint = Color(nextSet.accentArgb))
                        Label(
                            stringResource(R.string.dj_up_next_set, nextSet.title),
                            12,
                            Quiet,
                            FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (nextSet.bpmSummary.isNotBlank()) {
                            Text(
                                nextSet.bpmSummary,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = Quiet
                            )
                        }
                    }
                }

                // Tracklist of current DJ set
                if (currentSet != null && currentSet.tracks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(
                            stringResource(R.string.dj_set_tracklist),
                            14,
                            White,
                            FontWeight.Bold,
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                        )
                        currentSet.tracks.forEachIndexed { idx, track ->
                            val isCurrent = now.track?.id == track.id
                            val prof = mixProfiles[track.id]
                            DjSetTrackRow(
                                track = track,
                                profile = prof,
                                isCurrent = isCurrent,
                                playing = isCurrent && now.playing,
                                accent = smoothAccent,
                                onClick = {
                                    val qIdx = now.queue.indexOfFirst { it.id == track.id }
                                    if (qIdx >= 0 && djActive) model.player.jump(qIdx)
                                    else model.player.playDj(currentSet.tracks, idx)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun DjReactiveCover(song: Track, playing: Boolean, accent: Color) {
    val levels by vm.player.audioLevels.collectAsStateWithLifecycle()
    val pulse by animateFloatAsState(
        targetValue = if (playing && look.motion) levels.bass else 0f,
        animationSpec = if (look.motion) tween(90) else snap(),
        label = "djCoverPulse"
    )
    Box(
        Modifier
            .size(72.dp)
            .graphicsLayer {
                val s = 1f + pulse * 0.05f
                scaleX = s
                scaleY = s
            }
            .drawBehind {
                if (playing) {
                    drawCircle(
                        Brush.radialGradient(listOf(accent.copy(0.45f * pulse), Color.Transparent)),
                        radius = size.width * 0.78f
                    )
                }
            }
    ) {
        Cover(song, Modifier.matchParentSize(), 16.dp)
    }
}

@Composable private fun DjTrackProgressBar(accent: Color) {
    val pos by vm.player.position.collectAsStateWithLifecycle()
    val dur = pos.duration.coerceAtLeast(1L)
    val ratio = (pos.elapsed.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LinearProgressIndicator(
            progress = { ratio },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            color = accent,
            trackColor = White.copy(0.14f)
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clock(pos.elapsed), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Quiet)
            Text(clock(pos.duration), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Quiet)
        }
    }
}

@Composable private fun DjSetTrackRow(
    track: Track,
    profile: TrackMixProfile?,
    isCurrent: Boolean,
    playing: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    val nav = actions
    Row(
        Modifier
            .fillMaxWidth()
            .frost(14.dp, selected = isCurrent)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { nav.overlay(Overlay.Menu(track)) }
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            Cover(track, Modifier.matchParentSize(), 10.dp)
            if (isCurrent) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(0.45f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (playing) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,
                        null,
                        Modifier.size(18.dp),
                        tint = Color.White
                    )
                }
            }
        }
        Column(Modifier.weight(1f)) {
            Label(track.title, 14, if (isCurrent) accent else White, FontWeight.SemiBold, lines = 1)
            Label(track.artist, 12, Quiet, FontWeight.Medium, lines = 1)
        }
        if (profile != null && (profile.bpm in 45f..220f || profile.camelot.isNotBlank())) {
            Column(horizontalAlignment = Alignment.End) {
                if (profile.bpm in 45f..220f) {
                    Text(
                        "${profile.bpm.roundToInt()}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isCurrent) accent else White.copy(0.8f)
                    )
                }
                if (profile.camelot.isNotBlank()) {
                    Text(
                        profile.camelot,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.5.sp,
                        color = Quiet
                    )
                }
            }
        } else if (track.duration > 0L) {
            Text(clock(track.duration), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Quiet)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DjRequestSheet(onDismiss: () -> Unit) {
    val model = vm
    var prompt by remember { mutableStateOf("") }
    val presets = listOf(
        R.string.dj_preset_energy,
        R.string.dj_preset_calm,
        R.string.dj_preset_night,
        R.string.dj_preset_throwback,
        R.string.dj_preset_fresh,
        R.string.dj_preset_instrumental
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Label(stringResource(R.string.dj_request_title), 21, White, FontWeight.ExtraBold)
                Label(stringResource(R.string.dj_request_sub), 12, Quiet, lines = 2)
            }
            Action(Icons.Rounded.Close, R.string.close, Quiet) { onDismiss() }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            presets.forEach { labelRes ->
                val text = stringResource(labelRes)
                Pill(text, selected = false) {
                    model.requestDjVibe(text)
                    onDismiss()
                }
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .frost(16.dp)
                .padding(horizontal = 14.dp, vertical = 13.dp)
        ) {
            if (prompt.isEmpty()) {
                Label(stringResource(R.string.dj_request_placeholder), 14, Quiet, lines = 1)
            }
            BasicTextField(
                value = prompt,
                onValueChange = { prompt = it },
                singleLine = true,
                textStyle = TextStyle(
                    fontFamily = uiFont,
                    fontSize = 14.sp,
                    color = White,
                    fontWeight = FontWeight.Medium
                ),
                cursorBrush = SolidColor(Lilac),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(CircleShape)
                .background(if (prompt.isNotBlank()) Lilac else Panel)
                .pressClick(0.96f) {
                    if (prompt.isNotBlank()) {
                        model.requestDjVibe(prompt)
                        onDismiss()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Label(
                stringResource(R.string.dj_request_send),
                14,
                if (prompt.isNotBlank()) AccentDark else Quiet,
                FontWeight.Bold
            )
        }
    }
}
