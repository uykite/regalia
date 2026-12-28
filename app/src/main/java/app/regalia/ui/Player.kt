package app.regalia.ui

import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now

@Composable internal fun FullPlayer(song: Track, now: Now, scroll: ScrollState, inset: Dp) {
    val nav = actions
    val model = vm
    val p = model.player
    val style = look
    if (style.mode=="wave") { DesktopPlayer(song,now,scroll,inset); return }
    if (style.mode=="bento") { BentoFullPlayer(song,now,scroll,inset); return }
    val buttons = style.player.filter { style.visible("player",it) }
    val shape = radius
    val spotify = style.mode=="spotify"
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = maxHeight - inset
        val width = maxWidth.coerceAtMost(540.dp)
        val artSize = ((height - 408.dp).coerceIn(165.dp,width.minus(48.dp).coerceAtLeast(165.dp)) * (style.coverSize/100f)).coerceAtMost(width-40.dp)
        Column(Modifier.width(width).fillMaxHeight().align(Alignment.TopCenter).testTag("player-scroll").verticalScroll(scroll).padding(top=inset)
            .padding(horizontal=20.dp).padding(bottom=14.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                Action(Icons.Rounded.KeyboardArrowDown,R.string.hide_player,size=30.dp) { nav.expand(false) }
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                    Label(stringResource(R.string.now_playing),15,weight=FontWeight.SemiBold)
                    SourcePill(song,now)
                }
                Action(Icons.Rounded.MoreHoriz,R.string.more) { nav.overlay(Overlay.Menu(song)) }
            }
            FloatingDjPill(Modifier.padding(bottom = 4.dp))
            val breathing = ((height - artSize - 420.dp)*.41f).coerceIn(8.dp,56.dp)
            Spacer(Modifier.height(breathing))
            val artScale by animateFloatAsState(
                if (now.playing) 1f else 0.91f,
                if (style.motion) smoothSpring() else snap(),
                label = "playerArtScale"
            )
            val artAccent = if (style.visualizer) rememberArtAccentColor(song) else Lilac
            ReactiveArtworkFrame(
                playing = now.playing,
                artSize = artSize,
                artScale = artScale,
                artAccent = artAccent,
                shape = shape,
                modifier = Modifier.alpha(style.coverOpacity / 100f)
                    .shadow(if (now.playing) 24.dp else 10.dp, RoundedCornerShape(shape))
                    .playerDrag(song.id, scroll)
            ) {
                if(style.motion) androidx.compose.animation.AnimatedContent(
                    targetState = song,
                    transitionSpec = {
                        (androidx.compose.animation.fadeIn(tween(260, easing = EmphasizedEasing)) + androidx.compose.animation.scaleIn(tween(300, easing = EmphasizedEasing), 0.94f))
                            .togetherWith(androidx.compose.animation.fadeOut(tween(180)) + androidx.compose.animation.scaleOut(tween(200), 1.04f))
                    },
                    modifier = Modifier.matchParentSize(),
                    label = "album"
                ) {
                    Cover(it,Modifier.fillMaxSize(),shape)
                } else Cover(song,Modifier.matchParentSize(),shape)
            }
            Spacer(Modifier.height(breathing.coerceAtLeast(24.dp)))
            Row(Modifier.fillMaxWidth().padding(start=6.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(
                        song.title, 24, White, FontWeight.Bold, 2,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = stringResource(R.string.open_track_on_artist)) {
                                nav.openArtist(song, song)
                            }.padding(horizontal = 2.dp, vertical = 1.dp)
                    )
                    Label(
                        song.artist, 16, White.copy(.73f),
                        modifier = Modifier.padding(top = 4.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = stringResource(R.string.open_artist)) {
                                nav.openArtist(song, null)
                            }.padding(horizontal = 2.dp, vertical = 1.dp)
                    )
                }
                Row(Modifier.widthIn(max=140.dp).horizontalScroll(rememberScrollState())) {
                    buttons.filter { style.zone(it)==0 }.forEach { PlayerAction(it,song,now, allowDislike = true) }
                }
            }
            RecordingStatus(song,now)
            if (style.visualizer && style.spectrum) {
                Spacer(Modifier.height(10.dp))
                LiveSpectrumSection(
                    playing = now.playing,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(20.dp)
                )
            }
            WaveControl(song)
            Row(Modifier.fillMaxWidth().padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween) {
                val left = buttons.filter { style.zone(it)==1 }
                val right = buttons.filter { style.zone(it)==2 }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { left.forEach { PlayerAction(it,song,now) } }
                Row(Modifier.weight(3.35f),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.SpaceBetween) {
                    Action(Icons.Rounded.SkipPrevious,R.string.previous,size=38.dp) { p.previous() }
                    PlayButton(now,if(spotify) 66.dp else 72.dp)
                    Action(Icons.Rounded.SkipNext,R.string.next,size=38.dp) { p.next() }
                }
                Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) { right.forEach { PlayerAction(it,song,now) } }
                }
            }
            Spacer(Modifier.height(14.dp))
            val tools = buttons.filter { style.zone(it)==3 }
            if (tools.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth()) {
                val available = maxWidth
                Row(Modifier.fillMaxWidth().then(if(spotify) Modifier else Modifier.glass(27.dp))
                    .horizontalScroll(rememberScrollState()).widthIn(min=available).padding(vertical=4.dp),
                    horizontalArrangement=Arrangement.SpaceAround,verticalAlignment=Alignment.CenterVertically) {
                    tools.forEach { PlayerAction(it,song,now) }
                }
            }
        }
    }
}

@Composable internal fun ReactiveArtworkFrame(
    playing: Boolean,
    artSize: Dp,
    artScale: Float,
    artAccent: Color,
    shape: Dp,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val style = look
    val audioLevels by vm.player.audioLevels.collectAsStateWithLifecycle()
    val bassPulse by animateFloatAsState(
        targetValue = if (playing && style.visualizer && style.motion) audioLevels.bass else 0f,
        animationSpec = if (style.motion) tween(90) else snap(),
        label = "reactiveBassPulse"
    )
    val pulseBoost = if (playing && style.visualizer) bassPulse * 0.028f else 0f
    Box(
        Modifier
            .size(artSize)
            .graphicsLayer { scaleX = artScale + pulseBoost; scaleY = artScale + pulseBoost }
            .then(if (playing && style.visualizer) Modifier.visualizerArtHalo(artAccent, bassPulse, shape) else Modifier)
            .then(modifier),
        content = content
    )
}

@Composable internal fun LiveSpectrumSection(
    playing: Boolean,
    modifier: Modifier = Modifier
) {
    val audioLevels by vm.player.audioLevels.collectAsStateWithLifecycle()
    LiveSpectrumBar(
        levels = audioLevels,
        playing = playing,
        modifier = modifier
    )
}

@Composable internal fun PlayerAction(id: String, song: Track, now: Now, allowDislike: Boolean = false) {
    val model = vm
    val nav = actions
    val p = model.player
    when(id) {
        "like" -> {
            val lib by model.library.collectAsStateWithLifecycle()
            val waveOn by model.waveActive.collectAsStateWithLifecycle()
            val liked = song.id in lib.likedIds
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (allowDislike && waveOn) Action(Icons.Rounded.ThumbDownOffAlt, R.string.wave_dislike, White.copy(.85f), 22.dp) {
                    model.waveDislike(song)
                }
                Action(if(liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if(liked) R.string.unlike else R.string.like,if(liked) Lilac else White,25.dp) {
                    if (waveOn && !liked) model.waveLike(song) else model.like(song)
                }
            }
        }
        "play" -> Action(if(now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            if(now.playing) R.string.pause else R.string.play,size=29.dp) { p.toggle() }
        "previous" -> Action(Icons.Rounded.SkipPrevious,R.string.previous,size=27.dp) { p.previous() }
        "next" -> Action(Icons.Rounded.SkipNext,R.string.next,size=27.dp) { p.next() }
        "add" -> Action(Icons.Rounded.AddCircleOutline,R.string.add_to) { nav.overlay(Overlay.Choose(song)) }
        "shuffle" -> Action(Icons.Rounded.Shuffle,R.string.shuffle,if(now.shuffle) Lilac else Quiet) { p.shuffle() }
        "repeat" -> Action(if(now.repeat==Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            when(now.repeat) {
                Player.REPEAT_MODE_ONE -> R.string.repeat_one
                Player.REPEAT_MODE_ALL -> R.string.repeat_all
                else -> R.string.repeat_off
            },if(now.repeat != Player.REPEAT_MODE_OFF) Lilac else Quiet) { p.repeat() }
        "lyrics" -> Action(Icons.Rounded.Lyrics,R.string.lyrics) { nav.overlay(Overlay.Lyrics) }
        "download" -> DownloadButton(song)
        "eq" -> {
            val prefs by model.prefs.collectAsStateWithLifecycle()
            val loop by p.loop.collectAsStateWithLifecycle()
            val active = prefs.tone.hasActiveAudioFx || loop.active
            Action(Icons.Rounded.Tune, R.string.sound_studio, if (active) Lilac else White) { nav.overlay(Overlay.Eq) }
        }
        "timer" -> TimerIndicator()
        "queue" -> Action(Icons.AutoMirrored.Rounded.QueueMusic,R.string.queue) { nav.overlay(Overlay.Queue) }
    }
}

@Composable private fun TimerIndicator() {
    val nav = actions
    val remaining by vm.player.sleepRemaining.collectAsStateWithLifecycle()
    if (remaining != null) Column(Modifier.clip(CircleShape).clickable { nav.overlay(Overlay.Timer) }
        .padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Glyph(Icons.Rounded.Bedtime,R.string.sleep,Lilac,17.dp)
        Label(clock(remaining!!),10,Lilac)
    } else Action(Icons.Rounded.Bedtime,R.string.sleep) { nav.overlay(Overlay.Timer) }
}

@Composable internal fun DownloadButton(song: Track) {
    if (song.local) return
    val model = vm
    val nav = actions
    val progress by model.audio.progress.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val pending = progress[song.id]
    when {
        pending != null -> Box(Modifier.size(44.dp).clip(CircleShape).clickable { model.audio.remove(song.id) },
            contentAlignment=Alignment.Center) {
            if(pending < 0) CircularProgressIndicator(Modifier.size(28.dp),color=Lilac,strokeWidth=2.dp)
            else CircularProgressIndicator({ pending / 100f },Modifier.size(32.dp),color=Lilac,strokeWidth=2.dp)
            Glyph(Icons.Rounded.Close,R.string.download_cancel,Lilac,15.dp)
        }
        song.id in lib.downloads -> Action(Icons.Rounded.OfflinePin,R.string.remove_download,Lilac) {
            nav.overlay(Overlay.Remove(song))
        }
        else -> Action(Icons.Rounded.Download,R.string.download) { nav.download(listOf(song)) }
    }
}

@Composable internal fun WaveControl(song: Track, compact: Boolean = false) {
    val player = vm.player
    val wave by vm.wave.collectAsStateWithLifecycle()
    val pos by player.position.collectAsStateWithLifecycle()
    val loop by player.loop.collectAsStateWithLifecycle()
    val fallback = remember(song.id) { waveform(emptyList(),song.id) }
    val bars = wave.ifEmpty { fallback }
    val length = pos.duration.coerceAtLeast(1)
    val ratio = (pos.elapsed.toFloat() / length).coerceIn(0f,1f)
    var scrub by remember(song.id) { mutableStateOf<Float?>(null) }
    val smooth by animateFloatAsState(ratio,tween(if(look.motion) 235 else 0,easing=LinearEasing),label="progress")
    val label = stringResource(R.string.seek)
    val accent = Lilac
    val textColor = White
    val desktop = look.mode=="wave" || compact
    val waveModifier=if (desktop) Modifier.fillMaxWidth().padding(top=if(compact) 0.dp else 15.dp)
        .height(if(compact) 42.dp else 46.dp).frost(24.dp).padding(horizontal=13.dp,vertical=6.dp)
        else Modifier.fillMaxWidth().padding(horizontal=6.dp).padding(top=13.dp).height(63.dp)
    Box(contentAlignment=Alignment.Center) {
    Canvas(waveModifier
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(ratio,0f..1f)
            setProgress { player.seek((length*it.coerceIn(0f,1f)).toLong()); true }
        }
        .pointerInput(song.id,length) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                scrub = (down.position.x / size.width).coerceIn(0f,1f)
                do {
                    val point = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    scrub = (point.position.x / size.width).coerceIn(0f,1f)
                    point.consume()
                } while (point.pressed)
                scrub?.let { player.seek((length * it).toLong()) }
                scrub = null
            }
        }) {
        val step = size.width / bars.size
        val w = step * .61f
        val progress = (scrub ?: smooth) * size.width
        fun paint(color: Color) {
            bars.forEachIndexed { index, v ->
                val height = maxOf(2.dp.toPx(),size.height * v * .90f)
                drawRoundRect(color,Offset((index+.5f)*step-w/2,(size.height-height)/2),
                    Size(w,height),CornerRadius(w/2))
            }
        }
        paint(textColor.copy(.27f))
        clipRect(right=progress) { paint(accent) }
        if (length > 1) {
            val aX = loop.startMs?.let { (it.toFloat() / length).coerceIn(0f, 1f) * size.width }
            val bX = loop.endMs?.let { (it.toFloat() / length).coerceIn(0f, 1f) * size.width }
            if (aX != null && bX != null && loop.active) {
                drawRect(
                    color = accent.copy(0.20f),
                    topLeft = Offset(minOf(aX, bX), 0f),
                    size = Size(kotlin.math.abs(bX - aX), size.height)
                )
            }
            if (aX != null) drawLine(accent, Offset(aX, 0f), Offset(aX, size.height), 2.dp.toPx())
            if (bX != null) drawLine(accent, Offset(bX, 0f), Offset(bX, size.height), 2.dp.toPx())
        }
        if (scrub != null) drawLine(textColor,Offset(progress,0f),Offset(progress,size.height),2.dp.toPx())
    }
    if(desktop) Box(Modifier.padding(top=if(compact) 0.dp else 15.dp)) {
        DeckTime(scrub?.let { (it*length).toLong() } ?: pos.elapsed,pos.duration)
    }
    }
    if (!desktop) Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=3.dp),horizontalArrangement=Arrangement.SpaceBetween) {
        Label(clock(scrub?.let { (it * length).toLong() } ?: pos.elapsed),12,Lilac,FontWeight.Medium)
        Label(clock(pos.duration),12,Quiet)
    }
}
