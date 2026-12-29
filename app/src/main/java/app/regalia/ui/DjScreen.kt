package app.regalia.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
        TransitionStyle.FILTER_SWEEP_DROP -> R.string.mix_style_filter_drop
        TransitionStyle.HPF_BUILD_DROP -> R.string.mix_style_hpf_build
        TransitionStyle.VINYL_BRAKE_DROP -> R.string.mix_style_vinyl_brake
        TransitionStyle.ECHO_WASHOUT -> R.string.mix_style_echo
        TransitionStyle.SMOOTH_AMBIENT -> R.string.mix_style_smooth
        TransitionStyle.CLEAN_DROP_IN -> R.string.mix_style_drop
        TransitionStyle.MANUAL_FADE -> R.string.mix_style_manual
    }
)

@Composable internal fun ProAutoMixHud(
    mixState: SmartMixState,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val light = Ink.luminance() > 0.5f
    AnimatedVisibility(visible = mixState.active || mixState.armed, modifier = modifier) {
        val styleText = mixStyleLabel(mixState.style)
        val telemetry = remember(
            mixState.fromBpm,
            mixState.toBpm,
            mixState.fromCamelot,
            mixState.toCamelot,
            mixState.beatMatched
        ) {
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
        val hudFill = if (mixState.active) {
            lerp(Panel, Lilac, if (light) 0.05f else 0.12f)
        } else {
            lerp(Panel, Ink, if (light) 0.4f else 0.3f)
        }
        if (compact) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .bentoSurface(corner = 14.dp, selected = mixState.active, fill = hudFill)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        null,
                        Modifier.size(13.dp),
                        tint = if (mixState.active) Lilac else Quiet
                    )
                    Label(
                        title,
                        11,
                        if (mixState.active) Lilac else White,
                        FontWeight.SemiBold,
                        lines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    val compactBadge = if (mixState.fromBpm > 0 && mixState.toBpm > 0) {
                        "${mixState.fromBpm}→${mixState.toBpm} · ${styleText.uppercase()}"
                    } else styleText.uppercase()
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(Lilac.copy(alpha = if (light) 0.10f else 0.18f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            compactBadge,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Lilac,
                            maxLines = 1
                        )
                    }
                }
                if (mixState.active) {
                    LinearProgressIndicator(
                        progress = { mixState.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(2.5.dp).clip(CircleShape),
                        color = Lilac,
                        trackColor = Lilac.copy(alpha = if (light) 0.14f else 0.22f)
                    )
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .bentoSurface(corner = 16.dp, selected = mixState.active, fill = hudFill)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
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
                            .background(Lilac.copy(alpha = if (light) 0.10f else 0.18f))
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
                        trackColor = Lilac.copy(alpha = if (light) 0.14f else 0.22f)
                    )
                }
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
    val light = Ink.luminance() > 0.5f
    val set = djSt.currentSet
    Row(
        modifier
            .bentoSurface(corner = 24.dp, elevation = if (light) 3.dp else 0.dp, fill = Panel)
            .padding(start = 10.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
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
            BentoLedDot(color = Lilac, pulsing = true)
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
                .background(Lilac.copy(alpha = if (light) 0.12f else 0.20f))
                .combinedClickable(
                    onClick = { model.switchDjSet() },
                    onLongClick = { nav.overlay(Overlay.DjRequest) }
                )
                .padding(horizontal = 10.dp, vertical = 4.dp)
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
    val accent = Lilac
    val onAccent = AccentDark
    val light = Ink.luminance() > 0.5f
    val bgColor = Ink
    val hairline = bentoHairline()

    Box(
        Modifier
            .fillMaxSize()
            .background(bgColor)
            .drawBehind {
                // Ultra-subtle cool theme-accent sheen at the very top only
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = if (light) 0.06f else 0.12f), Color.Transparent),
                        center = Offset(size.width * 0.5f, 0f),
                        radius = size.width * 0.9f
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
                BentoIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    label = R.string.back,
                    size = 38.dp,
                    shape = 12.dp
                ) {
                    nav.back()
                }
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BentoHeading(stringResource(R.string.dj_title), 22, FontWeight.ExtraBold, lines = 1)
                    BentoBadge(
                        text = stringResource(if (djActive) R.string.dj_live else R.string.dj_ready),
                        accent = djActive,
                        dot = djActive,
                        pulsingDot = djActive
                    )
                }
                // Compact AutoMix toggle pill
                val mixOn = djState.autoMixEnabled
                Row(
                    Modifier
                        .height(34.dp)
                        .then(
                            if (mixOn) {
                                Modifier
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = if (light) 0.12f else 0.20f))
                                    .border(1.dp, accent.copy(alpha = 0.35f), CircleShape)
                            } else {
                                Modifier.bentoSurface(corner = 17.dp, fill = Panel)
                            }
                        )
                        .pressClick(0.95f) { model.toggleDjAutoMix(!mixOn) }
                        .padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        null,
                        Modifier.size(14.dp),
                        tint = if (mixOn) accent else Quiet
                    )
                    Label(
                        "AutoMix",
                        12,
                        if (mixOn) accent else Quiet,
                        FontWeight.Bold
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Editorial Set Header (clean typography directly on canvas, zero heavy tinted box)
                if (djState.loading && currentSet == null) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(104.dp)
                            .bentoSurface(corner = 20.dp, fill = Panel),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(Modifier.size(26.dp), color = accent, strokeWidth = 2.5.dp)
                    }
                } else if (djState.error != null && currentSet == null) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .bentoSurface(corner = 20.dp, fill = Panel)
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
                            (fadeIn(tween(if (style.motion) 220 else 0)) + slideInVertically(tween(if (style.motion) 240 else 0)) { it / 8 })
                                .togetherWith(fadeOut(tween(if (style.motion) 130 else 0)) + slideOutVertically(tween(if (style.motion) 150 else 0)) { -it / 10 })
                        },
                        label = "djEditorialHeader"
                    ) { set ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp, vertical = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                BentoEyebrow(
                                    text = stringResource(R.string.dj_set_badge, set.setNumber, stringResource(set.kind.labelRes())),
                                    color = accent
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
                            BentoHeading(set.title, 26, FontWeight.ExtraBold, lines = 2)
                            Label(set.commentary, 13, Quiet, FontWeight.Normal, lines = 3)
                        }
                    }
                }

                // Central Tactile Bento Player Card
                val activeTrack = now.track ?: currentSet?.tracks?.firstOrNull()
                if (activeTrack != null) {
                    val liked = activeTrack.id in lib.likedIds
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .bentoSurface(corner = 22.dp, elevation = if (light) 4.dp else 0.dp, fill = Panel)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            DjReactiveCover(activeTrack, now.playing, accent)
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clickable { nav.expand(true) },
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                BentoHeading(activeTrack.title, 17, FontWeight.Bold, lines = 2)
                                Label(activeTrack.artist, 13, Quiet, FontWeight.Medium, lines = 1)
                                mixProfiles[activeTrack.id]?.let { prof ->
                                    val badge = buildString {
                                        if (prof.bpm in 45f..220f) append("${prof.bpm.roundToInt()} BPM")
                                        if (prof.camelot.isNotBlank()) {
                                            if (isNotEmpty()) append(" · ")
                                            append(prof.camelot)
                                        }
                                    }
                                    if (badge.isNotBlank()) {
                                        Box(
                                            Modifier
                                                .padding(top = 3.dp)
                                                .clip(CircleShape)
                                                .background(accent.copy(alpha = if (light) 0.10f else 0.18f))
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                badge,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = accent
                                            )
                                        }
                                    }
                                }
                            }
                            Action(
                                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                if (liked) R.string.unlike else R.string.like,
                                if (liked) accent else Quiet
                            ) {
                                model.like(activeTrack)
                            }
                        }

                        // Native interactive BentoWaveform (isolates position ticks internally)
                        BentoWaveform(activeTrack)

                        // Live Pro AutoMix HUD (only visible when armed or active)
                        ProAutoMixHud(mixState)

                        // Transport controls
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BentoIconButton(Icons.Rounded.SkipPrevious, R.string.previous, size = 44.dp, shape = 22.dp) {
                                model.player.previous()
                            }
                            PlayButton(now, 60.dp)
                            BentoIconButton(Icons.Rounded.SkipNext, R.string.next, size = 44.dp, shape = 22.dp) {
                                model.player.next()
                            }
                            BentoIconButton(Icons.Rounded.Tune, R.string.sound_studio, size = 44.dp, shape = 22.dp) {
                                nav.overlay(Overlay.Eq)
                            }
                        }

                        // Compact "Mix now" action when there is an upcoming track
                        val hasNext = now.queue.isNotEmpty() && now.index in 0 until now.queue.lastIndex
                        if (hasNext && djState.autoMixEnabled) {
                            val mixingNow = mixState.active
                            val armedNow = mixState.armed
                            val enabled = !mixingNow && now.playing
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            mixingNow || armedNow -> accent.copy(alpha = if (light) 0.16f else 0.24f)
                                            else -> accent.copy(alpha = if (light) 0.10f else 0.16f)
                                        }
                                    )
                                    .border(
                                        1.dp,
                                        accent.copy(alpha = if (mixingNow || armedNow) 0.45f else 0.28f),
                                        CircleShape
                                    )
                                    .then(if (enabled) Modifier.pressClick(0.96f) { model.mixNow() } else Modifier),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (mixingNow) {
                                    CircularProgressIndicator(Modifier.size(13.dp), color = accent, strokeWidth = 1.8.dp)
                                } else {
                                    Icon(
                                        Icons.Rounded.GraphicEq,
                                        null,
                                        Modifier.size(15.dp),
                                        tint = if (enabled || armedNow) accent else Quiet
                                    )
                                }
                                Spacer(Modifier.width(7.dp))
                                Label(
                                    stringResource(if (mixingNow) R.string.dj_mixing_now else R.string.dj_mix_now),
                                    13,
                                    if (enabled || mixingNow || armedNow) accent else Quiet,
                                    FontWeight.Bold,
                                    lines = 1
                                )
                            }
                        }
                    }
                }

                // Compact Paired Action Row (48.dp height)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier
                            .weight(1.35f)
                            .height(48.dp)
                            .clip(CircleShape)
                            .background(accent)
                            .combinedClickable(
                                onClick = { model.switchDjSet() },
                                onLongClick = { nav.overlay(Overlay.DjRequest) }
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        if (djState.switching) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = onAccent, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp), tint = onAccent)
                        }
                        Spacer(Modifier.width(7.dp))
                        Label(stringResource(R.string.dj_switch_set), 14, onAccent, FontWeight.Bold, lines = 1)
                    }
                    Row(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .bentoSurface(corner = 24.dp, fill = Panel)
                            .pressClick(0.95f) { nav.overlay(Overlay.DjRequest) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.ChatBubbleOutline, null, Modifier.size(17.dp), tint = accent)
                        Spacer(Modifier.width(7.dp))
                        Label(stringResource(R.string.dj_request_title), 14, White, FontWeight.SemiBold, lines = 1)
                    }
                }

                // Upcoming set preview row
                djState.upcomingSet?.let { nextSet ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .bentoSurface(corner = 16.dp, fill = Panel)
                            .pressClick(0.97f) { model.switchDjSet() }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(16.dp), tint = accent)
                        Label(
                            stringResource(R.string.dj_up_next_set, nextSet.title),
                            13,
                            Quiet,
                            FontWeight.Medium,
                            lines = 1,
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
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(17.dp), tint = Quiet)
                    }
                }

                // Grouped Bento Tracklist Card
                if (currentSet != null && currentSet.tracks.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BentoEyebrow(
                            text = stringResource(R.string.dj_set_tracklist).uppercase(),
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                        )
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .bentoSurface(corner = cardRadius, fill = Panel)
                        ) {
                            currentSet.tracks.forEachIndexed { idx, track ->
                                val isCurrent = now.track?.id == track.id
                                val prof = mixProfiles[track.id]
                                DjSetTrackRow(
                                    index = idx,
                                    track = track,
                                    profile = prof,
                                    isCurrent = isCurrent,
                                    playing = isCurrent && now.playing,
                                    accent = accent,
                                    light = light,
                                    onClick = {
                                        val qIdx = now.queue.indexOfFirst { it.id == track.id }
                                        if (qIdx >= 0 && djActive) model.player.jump(qIdx)
                                        else model.player.playDj(currentSet.tracks, idx)
                                    }
                                )
                                if (idx < currentSet.tracks.lastIndex) {
                                    HorizontalDivider(
                                        Modifier.padding(start = 88.dp, end = 14.dp),
                                        thickness = 1.dp,
                                        color = hairline
                                    )
                                }
                            }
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
            .size(84.dp)
            .graphicsLayer {
                val s = 1f + pulse * 0.03f
                scaleX = s
                scaleY = s
            }
            .drawBehind {
                if (playing) {
                    drawCircle(
                        Brush.radialGradient(listOf(accent.copy(0.28f * pulse), Color.Transparent)),
                        radius = size.width * 0.78f
                    )
                }
            }
    ) {
        Cover(song, Modifier.matchParentSize(), 16.dp)
        Box(
            Modifier
                .matchParentSize()
                .border(1.dp, bentoHairline(), RoundedCornerShape(16.dp))
        )
    }
}

@Composable private fun DjSetTrackRow(
    index: Int,
    track: Track,
    profile: TrackMixProfile?,
    isCurrent: Boolean,
    playing: Boolean,
    accent: Color,
    light: Boolean,
    onClick: () -> Unit
) {
    val nav = actions
    val rowBg = if (isCurrent) accent.copy(alpha = if (light) 0.06f else 0.12f) else Color.Transparent
    Row(
        Modifier
            .fillMaxWidth()
            .background(rowBg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = { nav.overlay(Overlay.Menu(track)) }
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
            if (isCurrent) {
                BentoEqualizer(playing = playing, color = accent)
            } else {
                Text(
                    text = "%02d".format(index + 1),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = Quiet,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
        }
        Box(Modifier.size(44.dp)) {
            Cover(track, Modifier.matchParentSize(), 10.dp)
            Box(Modifier.matchParentSize().border(1.dp, bentoHairline(), RoundedCornerShape(10.dp)))
        }
        Column(Modifier.weight(1f)) {
            Label(
                track.title,
                14,
                if (isCurrent) accent else White,
                if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                lines = 1
            )
            Label(
                track.artist,
                12,
                Quiet,
                FontWeight.Medium,
                lines = 1,
                modifier = Modifier.padding(top = 1.dp)
            )
        }
        if (profile != null && (profile.bpm in 45f..220f || profile.camelot.isNotBlank())) {
            Column(horizontalAlignment = Alignment.End) {
                if (profile.bpm in 45f..220f) {
                    Text(
                        "${profile.bpm.roundToInt()}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isCurrent) accent else White.copy(0.82f)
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
            Text(
                clock(track.duration),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = Quiet
            )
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
                BentoHeading(stringResource(R.string.dj_request_title), 21, FontWeight.ExtraBold)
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
                .bentoSurface(corner = 16.dp, fill = Ink.copy(alpha = 0.65f))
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
