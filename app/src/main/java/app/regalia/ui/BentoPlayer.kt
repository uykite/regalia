package app.regalia.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.Track
import app.regalia.domain.clock
import app.regalia.playback.Now

@Composable internal fun BentoFullPlayer(song: Track, now: Now, scroll: ScrollState, inset: Dp) {
    val nav = actions
    val model = vm
    val p = model.player
    val style = look
    val tactile = style.isTactileBento
    val buttons = style.player.filter { style.visible("player", it) }
    val shape = cardRadius.coerceAtMost(24.dp)
    val audioLevels by p.audioLevels.collectAsStateWithLifecycle()
    val bassPulse by animateFloatAsState(
        targetValue = if (now.playing && style.visualizer && style.motion) audioLevels.bass else 0f,
        animationSpec = if (style.motion) tween(90) else snap(),
        label = "bentoBassPulse"
    )

    @Composable fun artworkBlock(artSize: Dp) {
        val artScale by animateFloatAsState(
            if (now.playing) 1f else 0.94f,
            if (style.motion) bentoSpring() else snap(),
            label = "bentoArtScale"
        )
        val artAccent = if (tactile || style.visualizer) rememberArtAccentColor(song) else Lilac
        val pulseBoost = if (now.playing && style.visualizer) bassPulse * 0.028f else 0f
        Box(
            Modifier
                .size(artSize)
                .graphicsLayer { scaleX = artScale + pulseBoost; scaleY = artScale + pulseBoost }
                .alpha(style.coverOpacity / 100f)
                .then(
                    when {
                        tactile -> Modifier.bentoArtGlow(
                            artAccent,
                            shape,
                            intensity = if (now.playing) 1.35f + bassPulse * 0.95f else 0.65f
                        )
                        style.visualizer && now.playing -> Modifier.visualizerArtHalo(artAccent, bassPulse, shape)
                        else -> Modifier
                    }
                )
                .bentoSurface(
                    corner = shape,
                    elevation = if (now.playing) 18.dp else 6.dp,
                    fill = Panel
                )
                .playerDrag(song.id, scroll)
        ) {
            if (style.motion) {
                AnimatedContent(
                    targetState = song,
                    transitionSpec = {
                        (fadeIn(tween(220, easing = BentoEaseOut)) + scaleIn(tween(240, easing = BentoEaseOut), 0.95f))
                            .togetherWith(fadeOut(tween(150)) + scaleOut(tween(180), 1.03f))
                    },
                    modifier = Modifier.matchParentSize(),
                    label = "bentoAlbum"
                ) { Cover(it, Modifier.fillMaxSize(), shape) }
            } else Cover(song, Modifier.matchParentSize(), shape)
        }
    }

    @Composable fun controlsBlock() {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    BentoHeading(
                        text = song.title,
                        size = 23,
                        weight = FontWeight.Bold,
                        lines = 2,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = stringResource(R.string.open_track_on_artist)) {
                                nav.openArtist(song, song)
                            }
                            .padding(vertical = 2.dp)
                    )
                    Label(
                        song.artist,
                        15,
                        Quiet,
                        FontWeight.Medium,
                        modifier = Modifier
                            .padding(top = 3.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = stringResource(R.string.open_artist)) {
                                nav.openArtist(song, null)
                            }
                            .padding(vertical = 2.dp)
                    )
                }
                Row(Modifier.widthIn(max = 140.dp).horizontalScroll(rememberScrollState())) {
                    buttons.filter { style.zone(it) == 0 }.forEach { PlayerAction(it, song, now, allowDislike = true) }
                }
            }
            RecordingStatus(song, now)
            if (style.visualizer && style.spectrum) {
                Spacer(Modifier.height(10.dp))
                LiveSpectrumBar(
                    levels = audioLevels,
                    playing = now.playing,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(20.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            BentoWaveform(song)
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val left = buttons.filter { style.zone(it) == 1 }
                val right = buttons.filter { style.zone(it) == 2 }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    left.forEach { PlayerAction(it, song, now) }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    BentoIconButton(Icons.Rounded.SkipPrevious, R.string.previous, size = 46.dp, shape = 23.dp) {
                        p.previous()
                    }
                    PlayButton(now, 68.dp)
                    BentoIconButton(Icons.Rounded.SkipNext, R.string.next, size = 46.dp, shape = 23.dp) {
                        p.next()
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        right.forEach { PlayerAction(it, song, now) }
                    }
                }
            }
            val tools = buttons.filter { style.zone(it) == 3 }
            if (tools.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier
                        .bentoSurface(26.dp, fill = Panel)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tools.forEach { PlayerAction(it, song, now) }
                }
            }
            if (now.upcoming.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    BentoEyebrow(stringResource(R.string.next_up).uppercase())
                    Box(
                        Modifier
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(Panel)
                            .border(1.dp, bentoHairline(), androidx.compose.foundation.shape.CircleShape)
                            .clickable { nav.overlay(Overlay.Queue) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Label(stringResource(R.string.see_all), 11, White.copy(0.84f), FontWeight.SemiBold)
                    }
                }
                val indices = now.nextIndices.take(4)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .bentoSurface(cardRadius, fill = Panel)
                ) {
                    indices.forEachIndexed { pos, qIndex ->
                        val nextTrack = now.queue.getOrNull(qIndex) ?: return@forEachIndexed
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { p.jump(qIndex) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (tactile) {
                                Text(
                                    text = "%02d".format(pos + 1),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = Quiet,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    modifier = Modifier.width(20.dp)
                                )
                            }
                            Box(Modifier.size(42.dp)) {
                                Cover(nextTrack, Modifier.matchParentSize(), 10.dp)
                                Box(Modifier.matchParentSize().border(1.dp, bentoHairline(), RoundedCornerShape(10.dp)))
                            }
                            Column(Modifier.weight(1f)) {
                                Label(nextTrack.title, 14, White, FontWeight.SemiBold, lines = 1)
                                Label(nextTrack.artist, 12, Quiet, FontWeight.Medium, lines = 1, modifier = Modifier.padding(top = 1.dp))
                            }
                            if (nextTrack.duration > 0) {
                                Text(
                                    clock(nextTrack.duration),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = Quiet
                                )
                            }
                        }
                        if (pos < indices.lastIndex) {
                            HorizontalDivider(
                                Modifier.padding(start = 66.dp, end = 12.dp),
                                thickness = 1.dp,
                                color = bentoHairline()
                            )
                        }
                    }
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rootMaxWidth = maxWidth
        val wide = rootMaxWidth >= 680.dp
        val height = maxHeight - inset
        Column(
            Modifier
                .fillMaxSize()
                .testTag("player-scroll")
                .verticalScroll(scroll)
                .padding(top = inset)
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier
                    .widthIn(max = if (wide) 900.dp else 500.dp)
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BentoIconButton(Icons.Rounded.KeyboardArrowDown, R.string.hide_player) { nav.expand(false) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    BentoEyebrow(stringResource(R.string.now_playing).uppercase())
                    SourcePill(song, now)
                }
                BentoIconButton(Icons.Rounded.MoreHoriz, R.string.more) { nav.overlay(Overlay.Menu(song)) }
            }
            if (wide) {
                Row(
                    Modifier
                        .widthIn(max = 900.dp)
                        .fillMaxWidth()
                        .padding(top = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(28.dp)
                ) {
                    val artSize = ((height - 140.dp).coerceIn(220.dp, 360.dp) * (style.coverSize / 100f))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { artworkBlock(artSize) }
                    Box(Modifier.weight(1.1f)) { controlsBlock() }
                }
            } else {
                val containerWidth = rootMaxWidth.coerceAtMost(500.dp)
                val artSize = ((height - 390.dp).coerceIn(190.dp, (containerWidth - 48.dp).coerceAtLeast(190.dp)) * (style.coverSize / 100f))
                    .coerceAtMost(containerWidth - 40.dp)
                val breathing = ((height - artSize - 396.dp) * 0.36f).coerceIn(12.dp, 44.dp)
                Column(
                    Modifier.width(containerWidth),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(breathing))
                    artworkBlock(artSize)
                    Spacer(Modifier.height(breathing.coerceAtLeast(20.dp)))
                    controlsBlock()
                }
            }
        }
    }
}

@Composable internal fun BentoMiniPlayer(song: Track, now: Now, gesture: Modifier) {
    val model = vm
    val nav = actions
    val style = look
    val tactile = style.isTactileBento
    val accent = Lilac
    val trackColor = bentoHairline()
    val coverAccent = if (tactile) rememberArtAccentColor(song) else Lilac
    val miniAlpha = if (tactile) (style.miniOpacity / 100f).coerceAtMost(0.92f) else style.miniOpacity / 100f
    Box(
        Modifier
            .fillMaxWidth()
            .bentoSurface(20.dp, elevation = if (tactile) 12.dp else 6.dp, fill = Panel.copy(alpha = miniAlpha))
            .clickable { nav.expand(true) }
            .then(gesture)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .then(if (tactile) Modifier.bentoArtGlow(coverAccent, 12.dp, 0.75f) else Modifier)
            ) {
                Cover(song, Modifier.matchParentSize(), 12.dp)
                Box(Modifier.matchParentSize().border(1.dp, trackColor, RoundedCornerShape(12.dp)))
            }
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                if (tactile && now.playing) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(
                            song.title,
                            14,
                            White,
                            FontWeight.SemiBold,
                            lines = 1,
                            modifier = Modifier.weight(1f, fill = false).then(if (style.motion) Modifier.basicMarquee() else Modifier)
                        )
                        Spacer(Modifier.width(6.dp))
                        BentoEqualizer(playing = true, color = Lilac)
                    }
                } else {
                    Label(
                        song.title,
                        14,
                        White,
                        FontWeight.SemiBold,
                        lines = 1,
                        modifier = if (style.motion) Modifier.basicMarquee() else Modifier
                    )
                }
                Label(song.artist, 12, Quiet, FontWeight.Medium, lines = 1)
            }
            Row(
                Modifier.widthIn(max = 160.dp).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                style.mini.filter { style.visible("mini", it) }.forEach { key ->
                    PlayerAction(key, song, now)
                }
            }
        }
        val state = model.player.position.collectAsStateWithLifecycle()
        Canvas(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(2.dp)
        ) {
            val p = state.value
            drawRect(trackColor)
            val progress = (p.elapsed / p.duration.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            drawRect(accent, size = size.copy(width = size.width * progress))
        }
    }
}
