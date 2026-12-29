package app.regalia.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.CROSSFADE_OPTIONS
import app.regalia.data.Tone
import app.regalia.data.hasYoutubeAuthCookies
import app.regalia.domain.*
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Sheets(layer: Overlay) {
    val nav = actions
    val model = vm
    val close = { nav.overlay(null) }
    when (layer) {
        Overlay.YoutubeLogin -> YoutubeLoginDialog(onDone={ cookie -> model.saveYoutubeCookies(cookie); close() }, onClose=close)
        Overlay.SpotifyLogin -> SpotifyLoginDialog(onDone={ session -> model.saveSpotifySession(session); close() }, onClose=close)
        Overlay.Import, is Overlay.Edit -> {
            val edit = layer as? Overlay.Edit
            val mix = edit?.mix
            var value by remember(layer) { mutableStateOf(mix?.name.orEmpty()) }
            val title = if (edit == null) R.string.import_link else if (mix == null) R.string.new_playlist else R.string.rename
            val fieldLabel = stringResource(if (edit == null) R.string.playlist_url else R.string.playlist_name)
            val hint = if (edit == null) "SoundCloud / open.spotify.com/playlist/…" else ""
            GlassDialog(
                title = stringResource(title),
                onDismiss = close,
                confirmLabel = stringResource(if (edit == null) R.string.import_action else R.string.save),
                confirmEnabled = value.isNotBlank(),
                onConfirm = {
                    when {
                        edit == null -> {
                            val trimmed = value.trim()
                            if (parseSpotifyPlaylistId(trimmed) != null || isSpotifyShortLink(trimmed)) {
                                model.importSpotifyLink(trimmed)
                                close()
                                nav.go("spotify_import")
                                return@GlassDialog
                            } else {
                                model.importLink(trimmed)
                            }
                        }
                        mix != null -> model.updateMix(mix.id) { it.copy(name = value.trim()) }
                        else -> model.playlist(value, listOfNotNull(edit.song))
                    }
                    close()
                }
            ) {
                Label(fieldLabel, 12, Quiet, FontWeight.SemiBold, modifier = Modifier.padding(bottom = 8.dp))
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    textStyle = TextStyle(color = White, fontFamily = uiFont, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(Lilac),
                    modifier = Modifier.fillMaxWidth().frost(14.dp, base = Ink.copy(.5f))
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth()) {
                            if (value.isEmpty() && hint.isNotEmpty()) Label(hint, 14, Quiet.copy(.65f))
                            inner()
                        }
                    }
                )
            }
        }
        is Overlay.Delete, is Overlay.Remove -> {
            GlassDialog(
                title = stringResource(if (layer is Overlay.Delete) R.string.delete_mix else R.string.remove_download),
                onDismiss = close,
                confirmLabel = stringResource(R.string.delete),
                destructive = true,
                onConfirm = {
                    if (layer is Overlay.Delete) {
                        model.delete(layer.mix.id)
                        if (layer.fromDetail) nav.back()
                    } else model.audio.remove((layer as Overlay.Remove).song.id)
                    close()
                }
            ) {
                Label(if (layer is Overlay.Delete) layer.mix.name else (layer as Overlay.Remove).song.title, 15, Quiet, lines = 2)
            }
        }
        else -> {
            val bento = look.mode == "bento"
            val light = Ink.luminance() > .5f
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val sheetBg = if (bento || light) Panel else lerp(Ink, Panel, .86f)
            ModalBottomSheet(
                onDismissRequest = close,
                sheetState = sheetState,
                containerColor = sheetBg,
                contentColor = White,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                dragHandle = {
                    Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(38.dp, 4.dp)
                                .background(
                                    if (bento && light) Color.Black.copy(.16f) else White.copy(.24f),
                                    CircleShape
                                )
                        )
                    }
                }
            ) {
                Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                    when(layer) {
                        is Overlay.Menu -> TrackMenu(layer)
                        is Overlay.Choose -> ChoosePlaylist(layer.song)
                        is Overlay.Versions -> VersionSheet(layer.song)
                        Overlay.Timer -> SleepTimer()
                        Overlay.Lyrics -> Unit
                        Overlay.Eq -> EqualizerView()
                        Overlay.Queue -> Queue()
                        Overlay.WaveDislikes -> WaveDislikesSheet()
                        is Overlay.SpotifyManualMatch -> SpotifyManualMatchSheet(layer.entry)
                        Overlay.SmartRuleEditor -> SmartRuleEditorSheet()
                        Overlay.DjRequest -> DjRequestSheet(close)
                    }
                }
            }
        }
    }
}

@Composable private fun SheetTitle(text: String) {
    if (look.mode == "bento") {
        BentoHeading(text, 21, FontWeight.Bold, lines = 2, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp))
    } else {
        Label(text,22,White,FontWeight.Bold,2,Modifier.padding(horizontal=20.dp).padding(bottom=12.dp))
    }
}

@Composable private fun QuickTile(icon: ImageVector, label: String, tint: Color = White, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bento = look.mode == "bento"
    val surfaceMod = if (bento) modifier.bentoSurface(14.dp, fill = Ink.copy(0.65f)) else modifier.frost(14.dp)
    Column(
        surfaceMod.pressClick(.95f, onClick).padding(horizontal = 6.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Text(
            label,
            fontFamily = uiFont,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            color = White.copy(.88f),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            textAlign = TextAlign.Center
        )
    }
}

@Composable private fun TrackMenu(layer: Overlay.Menu) {
    val model = vm
    val nav = actions
    val song = layer.song
    val lib by model.library.collectAsStateWithLifecycle()
    val progress by model.audio.progress.collectAsStateWithLifecycle()
    val liked = lib.likes.any { it.id == song.id }
    val mix = lib.mixes.find { it.id == layer.mix }
    val close = { nav.overlay(null) }
    val bento = look.mode == "bento"
    val cardFill = if (bento) Ink.copy(0.65f) else Panel
    val divColor = if (bento) bentoHairline() else Edge
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().frost(16.dp, base = cardFill).clickable { model.player.play(listOf(song)); close() }
                .padding(11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Cover(song, Modifier.size(52.dp), thumbRadius)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Label(song.title, 16, White, FontWeight.Bold, 1)
                Label(song.artist, 12, Quiet, modifier = Modifier.padding(top = 2.dp))
            }
            DownloadButton(song)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickTile(
                if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                stringResource(if (liked) R.string.unlike else R.string.like),
                tint = if (liked) Pink else Lilac,
                modifier = Modifier.weight(1f)
            ) { model.like(song); close() }
            QuickTile(
                Icons.Rounded.SkipNext,
                stringResource(R.string.next),
                tint = Lilac,
                modifier = Modifier.weight(1f)
            ) { model.player.add(song, true); close(); model.notify(R.string.added_next) }
            QuickTile(
                Icons.AutoMirrored.Rounded.PlaylistAdd,
                stringResource(R.string.add_to),
                tint = Lilac,
                modifier = Modifier.weight(1f)
            ) { nav.overlay(Overlay.Choose(song)) }
            QuickTile(
                Icons.AutoMirrored.Rounded.ManageSearch,
                stringResource(R.string.choose_version),
                tint = Lilac,
                modifier = Modifier.weight(1f)
            ) { nav.overlay(Overlay.Versions(song)) }
        }
        Column(Modifier.fillMaxWidth().frost(16.dp, base = cardFill)) {
            if (!song.local) {
                MenuLine(Icons.Rounded.AutoAwesome, stringResource(R.string.wave_start_from_track)) {
                    model.startAuraFromTrack(song)
                    close()
                    nav.go("wave")
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = divColor)
            }
            MenuLine(Icons.Rounded.GraphicEq, stringResource(R.string.dj_start_from_track)) {
                model.startDjFromTrack(song)
                close()
                nav.go("dj")
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = divColor)
            MenuLine(Icons.Rounded.Person, stringResource(R.string.open_artist)) {
                nav.openArtist(song, null)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = divColor)
            MenuLine(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.add_queue)) {
                model.player.add(song, false); close(); model.notify(R.string.added_next)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = divColor)
            if (!song.local) {
                when (song.id) {
                    in progress -> MenuLine(Icons.Rounded.Close, stringResource(R.string.download_cancel)) {
                        model.audio.remove(song.id); close()
                    }
                    in lib.downloads -> MenuLine(Icons.Rounded.DeleteOutline, stringResource(R.string.remove_download)) {
                        nav.overlay(Overlay.Remove(song))
                    }
                    else -> MenuLine(Icons.Rounded.Download, stringResource(R.string.download)) {
                        nav.download(listOf(song)); close()
                    }
                }
            }
            if (mix != null) {
                val index = layer.index
                if (index > 0) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Edge)
                    MenuLine(Icons.Rounded.ArrowUpward, stringResource(R.string.move_up)) {
                        model.updateMix(mix.id) { it.copy(tracks = it.tracks.moved(index, index - 1)) }; close()
                    }
                }
                if (index < mix.tracks.lastIndex) {
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Edge)
                    MenuLine(Icons.Rounded.ArrowDownward, stringResource(R.string.move_down)) {
                        model.updateMix(mix.id) { it.copy(tracks = it.tracks.moved(index, index + 1)) }; close()
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Edge)
                MenuLine(Icons.Rounded.RemoveCircleOutline, stringResource(R.string.remove_from_mix), tint = Pink) {
                    model.updateMix(mix.id) { it.copy(tracks = it.tracks.filterIndexed { i, _ -> i != index }) }; close()
                }
            }
        }
    }
}

@Composable private fun ChoosePlaylist(song: Track) {
    val model = vm
    val nav = actions
    val lib by model.library.collectAsStateWithLifecycle()
    SheetTitle(stringResource(R.string.add_to))
    LazyColumn(
        Modifier.heightIn(max = 450.dp).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().frost(15.dp, selected = true)
                    .clickable { nav.overlay(Overlay.Edit(song = song)) }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(22.dp), tint = Lilac)
                Label(stringResource(R.string.new_playlist), 15, White, FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 12.dp))
            }
        }
        items(lib.mixes) { mix ->
            val songs = lib.entries(mix.id)
            Row(
                Modifier.fillMaxWidth().frost(15.dp)
                    .clickable { model.add(mix.id, song); nav.overlay(null) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MixArtwork(songs.firstOrNull(), Modifier.size(44.dp), thumbRadius.coerceAtMost(9.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Label(mix.name, 15, White, FontWeight.SemiBold)
                    Label(stringResource(R.string.count, mix.tracks.size), 12, Quiet)
                }
                Icon(Icons.Rounded.AddCircleOutline, null, Modifier.size(20.dp), tint = Quiet)
            }
        }
    }
}

@Composable private fun SleepTimer() {
    val nav = actions
    val p = vm.player
    val pos by p.position.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(stringResource(R.string.sleep), 22, White, FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp))
        pos.remaining?.let {
            Row(
                Modifier.fillMaxWidth().frost(15.dp, selected = true).padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Bedtime, null, Modifier.size(20.dp), tint = Lilac)
                Label(stringResource(R.string.timer_active, clock(it)), 15, Lilac, FontWeight.Bold,
                    modifier = Modifier.padding(start = 10.dp))
            }
        }
        listOf(15, 30, 45, 60).chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { n ->
                    Row(
                        Modifier.weight(1f).frost(16.dp).pressClick(.96f) { p.sleep(n); nav.overlay(null) }
                            .padding(vertical = 16.dp, horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.Bedtime, null, Modifier.size(18.dp), tint = Lilac)
                        Label(stringResource(R.string.minutes, n), 15, White, FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().frost(15.dp).clickable { p.sleep(-1); nav.overlay(null) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.MusicNote, null, Modifier.size(21.dp), tint = Lilac)
            Label(stringResource(R.string.end_track), 15, White, FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
        }
        if (pos.remaining != null || pos.endOfTrack) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                    .background(Pink.copy(.14f)).border(1.dp, Pink.copy(.40f), RoundedCornerShape(15.dp))
                    .clickable { p.sleep(0); nav.overlay(null) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Rounded.TimerOff, null, Modifier.size(20.dp), tint = Pink)
                Label(stringResource(R.string.turn_off), 15, Pink, FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
}

@Composable private fun Queue() {
    val model = vm
    val p = model.player
    val now by p.now.collectAsStateWithLifecycle()
    val state = rememberLazyListState(initialFirstVisibleItemIndex=(now.index-1).coerceAtLeast(0))
    val queue by rememberUpdatedState(now.queue)
    var dragged by remember { mutableIntStateOf(-1) }
    var offset by remember { mutableFloatStateOf(0f) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(stringResource(R.string.queue), 22, White, FontWeight.Bold, modifier = Modifier.weight(1f))
        if (now.queue.isNotEmpty()) {
            Pill(stringResource(R.string.queue_save), false, Icons.Rounded.LibraryAdd, modifier = Modifier.padding(end = 8.dp)) {
                val label = now.track?.title?.let { "$it · Mix" } ?: "Queue"
                model.playlist(label, now.queue)
            }
            Box(Modifier.frost(16.dp).padding(horizontal = 10.dp, vertical = 4.dp)) {
                Text(now.queue.size.toString(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Lilac, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (now.queue.isEmpty()) Notice(Icons.AutoMirrored.Rounded.QueueMusic,R.string.no_queue)
    LazyColumn(Modifier.fillMaxHeight(.73f),state=state) {
        itemsIndexed(now.queue) { index, track ->
            Row(Modifier.fillMaxWidth().graphicsLayer { translationY = if (dragged==index) offset else 0f }
                .background(if (dragged==index) Panel else Color.Transparent),
                verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TrackRow(track,trailing={
                        Action(Icons.Rounded.Close,R.string.remove,Quiet,19.dp) { p.remove(index) }
                    }) { p.jump(index) }
                }
                Glyph(Icons.Rounded.DragHandle,R.string.move,Quiet,24.dp,Modifier
                    .padding(end=14.dp).pointerInput(index) {
                        detectDragGesturesAfterLongPress(onDragStart={ dragged=index; offset=0f },
                            onDragEnd={ dragged=-1; offset=0f },onDragCancel={ dragged=-1; offset=0f }) { change, delta ->
                            change.consume()
                            offset += delta.y
                            val row = state.layoutInfo.visibleItemsInfo.find { it.index == dragged }
                            val height = row?.size?.toFloat() ?: 67.dp.toPx()
                            if (abs(offset) > height * .54f) {
                                val direction = offset.sign.toInt()
                                val dest = dragged + direction
                                if (dest in queue.indices) {
                                    p.move(dragged,dest)
                                    dragged = dest
                                    offset -= direction * height
                                    if (dest == state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ||
                                        dest == state.firstVisibleItemIndex) state.dispatchRawDelta(direction * height)
                                }
                            }
                        }
                    })
            }
        }
    }
}

@Composable private fun EqualizerView() {
    val model = vm
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val limited by model.player.fxLimited.collectAsStateWithLifecycle()
    val loop by model.player.loop.collectAsStateWithLifecycle()
    val pos by model.player.position.collectAsStateWithLifecycle()
    val now by model.player.now.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(if (loop.startMs != null && !prefs.tone.hasActiveAudioFx) 3 else 0) }
    var tone by remember { mutableStateOf(prefs.tone) }
    LaunchedEffect(prefs.tone) { tone = prefs.tone }
    val latestTone by rememberUpdatedState(tone)
    fun save(t: Tone) { tone = t; model.edit { tone(t) } }
    val accent = Lilac
    val light = Ink.luminance() > .5f
    val eqTrackBg = White.copy(.14f)
    val eqThumbFill = if (light) Color.White else lerp(Ink, Color.White, .96f)
    val bodyHeight = (LocalConfiguration.current.screenHeightDp * 0.48f).dp.coerceIn(330.dp, 460.dp)
    val tabs = listOf(
        stringResource(R.string.studio_tab_eq),
        stringResource(R.string.studio_tab_mix),
        stringResource(R.string.studio_tab_vibe),
        stringResource(R.string.studio_tab_loop)
    )
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(stringResource(R.string.sound_studio), 22, White, FontWeight.Bold, modifier = Modifier.weight(1f))
                if (tab == 0) GlassSwitch(tone.enabled, { save(tone.copy(enabled = it)) })
                else if (tab == 2 && tone.hasVibe) Pill(stringResource(R.string.reset), false) {
                    save(tone.copy(speed = 1f, pitch = 1f, reverb = 0f, vibePreset = 0))
                }
                else if (tab == 3 && (loop.startMs != null || loop.endMs != null)) Pill(stringResource(R.string.clear), false) {
                    model.player.clearLoop()
                }
            }
            SegmentedControl(tabs, tab) { tab = it }
        }
        val motionEnabled = look.motion
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.fillMaxWidth().height(bodyHeight),
            transitionSpec = {
                val dir = if (targetState > initialState) 1 else -1
                if (motionEnabled) {
                    (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { dir * it / 8 })
                        .togetherWith(fadeOut(tween(130)) + slideOutHorizontally(tween(160)) { -dir * it / 10 })
                } else {
                    fadeIn(tween(0)).togetherWith(fadeOut(tween(0)))
                }
            },
            label = "soundStudioTab"
        ) { activeTab ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp).padding(top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (activeTab) {
                    0 -> {
                val eqLevels = app.regalia.data.upsampleEqTo8(tone.levels)
                val presets = listOf(
                    R.string.flat to listOf(0, 0, 0, 0, 0, 0, 0, 0),
                    R.string.preset_club to listOf(7, 6, 2, -1, 1, 3, 4, 3),
                    R.string.deep to listOf(8, 6, 3, 0, -1, 0, 1, 2),
                    R.string.vocal to listOf(-2, -1, 1, 3, 4, 3, 2, 1),
                    R.string.preset_rock to listOf(4, 2, -1, 1, 3, 4, 3, 2),
                    R.string.bright to listOf(-1, 0, 0, 1, 2, 4, 6, 6)
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEachIndexed { index, pair ->
                        Pill(stringResource(pair.first), tone.preset == index) {
                            save(tone.copy(enabled = true, preset = index, levels = pair.second))
                        }
                    }
                    if (tone.preset < 0) Box(Modifier.frost(20.dp, selected = true).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Label(stringResource(R.string.custom), 13, Lilac, FontWeight.SemiBold)
                    }
                }
                val bands = listOf("40", "100", "250", "630", "1.6k", "4k", "8k", "14k")
                Box(Modifier.fillMaxWidth().frost(20.dp).padding(horizontal = 6.dp, vertical = 14.dp)) {
                    val gridColor = White.copy(.09f)
                    val centerLineColor = White.copy(.20f)
                    Canvas(Modifier.fillMaxWidth().height(152.dp).align(Alignment.Center).padding(horizontal = 10.dp)) {
                        val w = size.width
                        val h = size.height
                        drawLine(gridColor, Offset(0f, 0f), Offset(w, 0f), 1.dp.toPx())
                        drawLine(centerLineColor, Offset(0f, h / 2f), Offset(w, h / 2f), 1.dp.toPx())
                        drawLine(gridColor, Offset(0f, h), Offset(w, h), 1.dp.toPx())
                        val pts = eqLevels.mapIndexed { i, db ->
                            val x = w * (i + .5f) / bands.size
                            val ratio = ((db + 12f) / 24f).coerceIn(0f, 1f)
                            val y = (1f - ratio) * h
                            Offset(x, y)
                        }
                        if (pts.size >= 2) {
                            val curve = Path().apply {
                                moveTo(pts.first().x, pts.first().y)
                                for (i in 0 until pts.lastIndex) {
                                    val p0 = pts[i]
                                    val p1 = pts[i + 1]
                                    val cx = (p0.x + p1.x) / 2f
                                    cubicTo(cx, p0.y, cx, p1.y, p1.x, p1.y)
                                }
                            }
                            val fillPath = Path().apply {
                                addPath(curve)
                                lineTo(pts.last().x, h)
                                lineTo(pts.first().x, h)
                                close()
                            }
                            val alpha = if (tone.enabled) 1f else .35f
                            drawPath(
                                fillPath,
                                Brush.verticalGradient(listOf(accent.copy(.26f * alpha), Color.Transparent))
                            )
                            drawPath(
                                curve,
                                accent.copy(.78f * alpha),
                                style = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        bands.forEachIndexed { i, label ->
                            val db = eqLevels[i]
                            val ratio = ((db + 12f) / 24f).coerceIn(0f, 1f)
                            Column(
                                Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    if (db > 0) "+$db" else "$db",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (tone.enabled && db != 0) Lilac else Quiet
                                )
                                Spacer(Modifier.height(6.dp))
                                Box(
                                    Modifier.fillMaxWidth().height(152.dp).pointerInput(i) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown()
                                            down.consume()
                                            val pad = 10.dp.toPx()
                                            val usable = (size.height - pad * 2).coerceAtLeast(1f)
                                            fun updateFromY(y: Float) {
                                                val norm = (1f - ((y - pad) / usable)).coerceIn(0f, 1f)
                                                val nextDb = (norm * 24f - 12f).roundToInt().coerceIn(-12, 12)
                                                val current = latestTone
                                                val current8 = app.regalia.data.upsampleEqTo8(current.levels)
                                                if (current8[i] != nextDb || !current.enabled || current.levels.size != 8) {
                                                    val updated = current.copy(
                                                        enabled = true,
                                                        preset = -1,
                                                        levels = current8.toMutableList().apply { set(i, nextDb) }
                                                    )
                                                    tone = updated
                                                    model.edit { tone(updated) }
                                                }
                                            }
                                            updateFromY(down.position.y)
                                            do {
                                                val ev = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                                ev.consume()
                                                updateFromY(ev.position.y)
                                            } while (ev.pressed)
                                        }
                                    }
                                ) {
                                    Canvas(Modifier.fillMaxSize()) {
                                        val cx = size.width / 2f
                                        val pad = 10.dp.toPx()
                                        val usable = (size.height - pad * 2).coerceAtLeast(1f)
                                        val midY = pad + usable / 2f
                                        val thumbY = pad + (1f - ratio) * usable
                                        val trackW = 3.5.dp.toPx()
                                        drawRoundRect(
                                            eqTrackBg,
                                            Offset(cx - trackW / 2f, pad),
                                            Size(trackW, usable),
                                            CornerRadius(trackW / 2f)
                                        )
                                        val topBar = min(midY, thumbY)
                                        val barH = abs(midY - thumbY)
                                        if (barH > 1f) {
                                            drawRoundRect(
                                                accent.copy(if (tone.enabled) 1f else .35f),
                                                Offset(cx - trackW / 2f, topBar),
                                                Size(trackW, barH),
                                                CornerRadius(trackW / 2f)
                                            )
                                        }
                                        if (tone.enabled) {
                                            drawCircle(
                                                Brush.radialGradient(listOf(accent.copy(.35f), Color.Transparent), Offset(cx, thumbY), 12.dp.toPx()),
                                                12.dp.toPx(), Offset(cx, thumbY)
                                            )
                                        }
                                        drawCircle(eqThumbFill, 6.5.dp.toPx(), Offset(cx, thumbY))
                                        drawCircle(accent.copy(if (tone.enabled) .9f else .35f), 6.5.dp.toPx(), Offset(cx, thumbY), style = Stroke(2.dp.toPx()))
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Label(label, 10, Quiet, FontWeight.Medium, lines = 1)
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(stringResource(R.string.bass), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            "${tone.bass / 10}%",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = if (tone.enabled && tone.bass > 0) Lilac else Quiet,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Label(stringResource(R.string.bass_dsp_info), 11, Quiet, lines = 1, modifier = Modifier.padding(top = 1.dp))
                    Spacer(Modifier.height(4.dp))
                    GlassSlider(tone.bass.toFloat(), { save(tone.copy(enabled = true, bass = it.roundToInt())) }, valueRange = 0f..1000f)
                }
                Column(Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(stringResource(R.string.clarity_label), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            "${(tone.clarity * 100f).roundToInt()}%",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = if (tone.clarity > 0.01f) Lilac else Quiet,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Label(stringResource(R.string.clarity_info), 11, Quiet, lines = 1, modifier = Modifier.padding(top = 1.dp))
                    Spacer(Modifier.height(4.dp))
                    GlassSlider(tone.clarity, { save(tone.copy(clarity = it.coerceIn(0f, 1f))) }, valueRange = 0f..1f)
                }
                Row(
                    Modifier.fillMaxWidth().frost(16.dp).clickable { save(tone.copy(normalize = !tone.normalize)) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Label(stringResource(R.string.loudness_normalize), 14, White, FontWeight.SemiBold)
                        Label(stringResource(R.string.loudness_normalize_info), 11, Quiet, lines = 2, modifier = Modifier.padding(top = 2.dp))
                    }
                    GlassSwitch(tone.normalize, { save(tone.copy(normalize = it)) })
                }
            }
            1 -> {
                Column(
                    Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val mode = prefs.crossfadeMode
                    val modeBadge = when (mode) {
                        app.regalia.data.CrossfadeMode.OFF -> stringResource(R.string.crossfade_off)
                        app.regalia.data.CrossfadeMode.SMART -> stringResource(R.string.smart_mix_mode_smart)
                        app.regalia.data.CrossfadeMode.CLUB_DJ -> stringResource(R.string.smart_mix_mode_dj)
                        app.regalia.data.CrossfadeMode.SMOOTH -> stringResource(R.string.smart_mix_mode_smooth)
                        app.regalia.data.CrossfadeMode.MANUAL -> stringResource(R.string.crossfade_seconds, prefs.crossfadeSec.coerceAtLeast(2))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(stringResource(R.string.smart_mix_title), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            modeBadge,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (mode != app.regalia.data.CrossfadeMode.OFF) Lilac else Quiet
                        )
                    }
                    val modeDescRes = when (mode) {
                        app.regalia.data.CrossfadeMode.OFF -> R.string.smart_mix_desc_off
                        app.regalia.data.CrossfadeMode.SMART -> R.string.smart_mix_desc_smart
                        app.regalia.data.CrossfadeMode.CLUB_DJ -> R.string.smart_mix_desc_dj
                        app.regalia.data.CrossfadeMode.SMOOTH -> R.string.smart_mix_desc_smooth
                        app.regalia.data.CrossfadeMode.MANUAL -> R.string.smart_mix_desc_manual
                    }
                    Label(stringResource(modeDescRes), 11, Quiet, lines = 2)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            app.regalia.data.CrossfadeMode.OFF to R.string.crossfade_off,
                            app.regalia.data.CrossfadeMode.SMART to R.string.smart_mix_mode_smart,
                            app.regalia.data.CrossfadeMode.CLUB_DJ to R.string.smart_mix_mode_dj,
                            app.regalia.data.CrossfadeMode.SMOOTH to R.string.smart_mix_mode_smooth,
                            app.regalia.data.CrossfadeMode.MANUAL to R.string.smart_mix_mode_manual
                        ).forEach { (m, labelRes) ->
                            Pill(stringResource(labelRes), mode == m) { model.edit { crossfadeMode(m) } }
                        }
                    }
                    if (mode == app.regalia.data.CrossfadeMode.MANUAL) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            app.regalia.data.MANUAL_CROSSFADE_OPTIONS.forEach { sec ->
                                Pill(stringResource(R.string.crossfade_seconds, sec), prefs.crossfadeSec == sec) {
                                    model.edit { crossfade(sec) }
                                }
                            }
                        }
                    }
                    if (mode == app.regalia.data.CrossfadeMode.SMART) {
                        val lengths = listOf(
                            app.regalia.data.SmartMixLength.SHORT,
                            app.regalia.data.SmartMixLength.BALANCED,
                            app.regalia.data.SmartMixLength.LONG_DJ
                        )
                        val lenLabels = listOf(
                            stringResource(R.string.smart_mix_len_short),
                            stringResource(R.string.smart_mix_len_balanced),
                            stringResource(R.string.smart_mix_len_long)
                        )
                        Label(stringResource(R.string.smart_mix_length_label), 12, Quiet, FontWeight.Medium)
                        SegmentedControl(lenLabels, lengths.indexOf(prefs.smartMixLength).coerceAtLeast(1)) { i ->
                            model.edit { smartMixLength(lengths[i]) }
                        }
                        val chars = listOf(
                            app.regalia.data.SmartMixCharacter.CLEAN,
                            app.regalia.data.SmartMixCharacter.CREATIVE
                        )
                        val charLabels = listOf(
                            stringResource(R.string.smart_mix_char_clean),
                            stringResource(R.string.smart_mix_char_creative)
                        )
                        Label(stringResource(R.string.smart_mix_char_label), 12, Quiet, FontWeight.Medium)
                        SegmentedControl(charLabels, chars.indexOf(prefs.smartMixCharacter).coerceAtLeast(0)) { i ->
                            model.edit { smartMixCharacter(chars[i]) }
                        }
                    }
                    if (mode != app.regalia.data.CrossfadeMode.OFF) {
                        Row(
                            Modifier.fillMaxWidth().clickable { model.edit { gaplessAlbums(!prefs.gaplessAlbums) } }
                                .padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Label(stringResource(R.string.smart_mix_gapless_albums), 13, White, FontWeight.Medium, modifier = Modifier.weight(1f))
                            GlassSwitch(prefs.gaplessAlbums, { model.edit { gaplessAlbums(it) } })
                        }
                        Row(
                            Modifier.fillMaxWidth().clickable { model.edit { smoothManualSkip(!prefs.smoothManualSkip) } },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Label(stringResource(R.string.smart_mix_smooth_skip), 13, White, FontWeight.Medium, modifier = Modifier.weight(1f))
                            GlassSwitch(prefs.smoothManualSkip, { model.edit { smoothManualSkip(it) } })
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val qModes = listOf(
                        app.regalia.data.AudioQuality.SAVER,
                        app.regalia.data.AudioQuality.STANDARD,
                        app.regalia.data.AudioQuality.MAX_HQ
                    )
                    val qLabels = listOf(
                        stringResource(R.string.audio_quality_saver),
                        stringResource(R.string.audio_quality_standard),
                        stringResource(R.string.audio_quality_hq)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(stringResource(R.string.audio_quality_title), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            qLabels[qModes.indexOf(prefs.audioQuality).coerceAtLeast(2)],
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Lilac
                        )
                    }
                    SegmentedControl(qLabels, qModes.indexOf(prefs.audioQuality).coerceAtLeast(2)) { i ->
                        model.edit { audioQuality(qModes[i]) }
                    }
                    if (prefs.audioQuality == app.regalia.data.AudioQuality.MAX_HQ) {
                        Row(
                            Modifier.fillMaxWidth().clickable { model.edit { preferYoutubeHq(!prefs.preferYoutubeHq) } }
                                .padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Label(stringResource(R.string.prefer_yt_hq_title), 13, White, FontWeight.Medium)
                                Label(stringResource(R.string.prefer_yt_hq_info), 11, Quiet, lines = 2)
                            }
                            GlassSwitch(prefs.preferYoutubeHq, { model.edit { preferYoutubeHq(it) } })
                        }
                    }
                }
            }
            2 -> {
                data class VibePreset(val id: Int, val labelRes: Int, val speed: Float, val pitch: Float, val reverb: Float)
                val vibes = listOf(
                    VibePreset(0, R.string.vibe_normal, 1.0f, 1.0f, 0.0f),
                    VibePreset(1, R.string.vibe_slowed, 0.84f, 0.84f, 0.58f),
                    VibePreset(2, R.string.vibe_nightcore, 1.22f, 1.18f, 0.08f),
                    VibePreset(3, R.string.vibe_deep, 0.78f, 0.74f, 0.42f)
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    vibes.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { v ->
                                val selected = tone.vibePreset == v.id
                                Box(
                                    Modifier.weight(1f)
                                        .frost(16.dp, selected = selected)
                                        .pressClick(.96f) {
                                            save(tone.copy(speed = v.speed, pitch = v.pitch, reverb = v.reverb, vibePreset = v.id))
                                        }
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Label(
                                        stringResource(v.labelRes),
                                        13,
                                        if (selected) Lilac else White,
                                        if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                        lines = 1
                                    )
                                }
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().frost(18.dp).padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Label(stringResource(R.string.speed_label), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(
                                "%.2f×".format(tone.speed),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = if (abs(tone.speed - 1f) > 0.005f) Lilac else Quiet,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        GlassSlider(
                            tone.speed,
                            { raw ->
                                val snapped = ((raw * 50f).roundToInt() / 50f).coerceIn(0.5f, 2.0f)
                                save(tone.copy(speed = snapped, vibePreset = -1))
                            },
                            valueRange = 0.5f..2.0f
                        )
                    }
                    HorizontalDivider(color = White.copy(.08f))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Label(stringResource(R.string.pitch_label), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(
                                "%.2f×".format(tone.pitch),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = if (abs(tone.pitch - 1f) > 0.005f) Lilac else Quiet,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        GlassSlider(
                            tone.pitch,
                            { raw ->
                                val snapped = ((raw * 50f).roundToInt() / 50f).coerceIn(0.5f, 2.0f)
                                save(tone.copy(pitch = snapped, vibePreset = -1))
                            },
                            valueRange = 0.5f..2.0f
                        )
                    }
                    HorizontalDivider(color = White.copy(.08f))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Label(stringResource(R.string.reverb_label), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(
                                "${(tone.reverb * 100f).roundToInt()}%",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                color = if (tone.reverb > 0.01f) Lilac else Quiet,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        GlassSlider(
                            tone.reverb,
                            { raw ->
                                val clamped = raw.coerceIn(0f, 1f)
                                save(tone.copy(reverb = clamped, vibePreset = -1))
                            },
                            valueRange = 0f..1f
                        )
                    }
                }
            }
            3 -> {
                val track = now.track
                val length = pos.duration.coerceAtLeast(0L)
                if (track == null || length <= 0L) {
                    Notice(Icons.Rounded.Repeat, R.string.loop_no_track)
                } else {
                    Column(
                        Modifier.fillMaxWidth().frost(18.dp).padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val hint = if (loop.active) {
                            stringResource(R.string.loop_active_hint, clock(loop.startMs!!), clock(loop.endMs!!))
                        } else {
                            stringResource(R.string.loop_idle_hint)
                        }
                        Label(hint, 12, if (loop.active) Lilac else Quiet, FontWeight.Medium, lines = 2)
                        val playheadColor = White
                        Canvas(Modifier.fillMaxWidth().height(34.dp)) {
                            val cy = size.height / 2f
                            val trackH = 6.dp.toPx()
                            drawRoundRect(
                                eqTrackBg,
                                Offset(0f, cy - trackH / 2f),
                                Size(size.width, trackH),
                                CornerRadius(trackH / 2f)
                            )
                            val denom = length.coerceAtLeast(1L).toFloat()
                            val aX = loop.startMs?.let { (it / denom).coerceIn(0f, 1f) * size.width }
                            val bX = loop.endMs?.let { (it / denom).coerceIn(0f, 1f) * size.width }
                            if (aX != null && bX != null && loop.active) {
                                drawRoundRect(
                                    accent.copy(0.32f),
                                    Offset(min(aX, bX), cy - 9.dp.toPx()),
                                    Size(abs(bX - aX), 18.dp.toPx()),
                                    CornerRadius(6.dp.toPx())
                                )
                            }
                            if (aX != null) {
                                drawLine(accent, Offset(aX, 2.dp.toPx()), Offset(aX, size.height - 2.dp.toPx()), 2.5.dp.toPx(), cap = StrokeCap.Round)
                            }
                            if (bX != null) {
                                drawLine(accent, Offset(bX, 2.dp.toPx()), Offset(bX, size.height - 2.dp.toPx()), 2.5.dp.toPx(), cap = StrokeCap.Round)
                            }
                            val playX = (pos.elapsed / denom).coerceIn(0f, 1f) * size.width
                            drawCircle(playheadColor, 5.dp.toPx(), Offset(playX, cy))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(clock(pos.elapsed), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Quiet)
                            Text(clock(length), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Quiet)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(
                            Modifier.weight(1f).frost(16.dp, selected = loop.startMs != null)
                                .pressClick(.96f) { model.player.setLoopA(pos.elapsed) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Label(stringResource(R.string.loop_set_a), 14, if (loop.startMs != null) Lilac else White, FontWeight.Bold)
                            Text(
                                loop.startMs?.let { clock(it) } ?: "—:—",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = Quiet
                            )
                        }
                        Column(
                            Modifier.weight(1f).frost(16.dp, selected = loop.endMs != null)
                                .pressClick(.96f) { model.player.setLoopB(pos.elapsed) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Label(stringResource(R.string.loop_set_b), 14, if (loop.endMs != null) Lilac else White, FontWeight.Bold)
                            Text(
                                loop.endMs?.let { clock(it) } ?: "—:—",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = Quiet
                            )
                        }
                    }
                    if (loop.startMs != null || loop.endMs != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                            ) {
                                if (loop.startMs != null) {
                                    Pill("-1s", false) { model.player.setLoopA((loop.startMs!! - 1000L).coerceAtLeast(0L)) }
                                    Pill("+1s", false) { model.player.setLoopA((loop.startMs!! + 1000L).coerceAtMost(length)) }
                                }
                            }
                            Row(
                                Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                            ) {
                                if (loop.endMs != null) {
                                    Pill("-1s", false) { model.player.setLoopB((loop.endMs!! - 1000L).coerceAtLeast(0L)) }
                                    Pill("+1s", false) { model.player.setLoopB((loop.endMs!! + 1000L).coerceAtMost(length)) }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                                .background(Pink.copy(.14f)).border(1.dp, Pink.copy(.40f), RoundedCornerShape(15.dp))
                                .clickable { model.player.clearLoop() }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.Close, null, Modifier.size(18.dp), tint = Pink)
                            Label(stringResource(R.string.loop_clear), 14, Pink, FontWeight.Bold, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
                }
            }
        }
    }
}

@Composable private fun SmartRuleEditorSheet() {
    val model = vm
    val nav = actions
    var name by remember { mutableStateOf("") }
    var mood by remember { mutableStateOf("") }
    var bpmPreset by remember { mutableIntStateOf(0) } // 0=any, 1=<100, 2=100-130, 3=130+
    var onlyLikes by remember { mutableStateOf(false) }
    var unplayedOnly by remember { mutableStateOf(false) }
    var recentDays by remember { mutableIntStateOf(0) } // 0=all, 7, 30
    var sortBy by remember { mutableStateOf("recent") }

    val (minBpm, maxBpm) = when (bpmPreset) {
        1 -> 0 to 99
        2 -> 100 to 130
        3 -> 130 to 0
        else -> 0 to 0
    }
    val rule = SmartRule(
        mood = mood,
        minBpm = minBpm,
        maxBpm = maxBpm,
        onlyLikes = onlyLikes,
        unplayedOnly = unplayedOnly,
        recentDays = recentDays,
        sortBy = sortBy
    )
    val lib by model.library.collectAsStateWithLifecycle()
    val local by model.localTracks.collectAsStateWithLifecycle()
    val events by model.playEvents.collectAsStateWithLifecycle()
    val features by model.trackFeatures.collectAsStateWithLifecycle()
    val matchCount = remember(rule, lib, local, events, features) {
        evaluateSmartPlaylist(rule, lib, local, events, features).size
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).padding(bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Label(stringResource(R.string.smart_rule_title), 21, White, FontWeight.Bold)
        BasicTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            singleLine = true,
            textStyle = TextStyle(color = White, fontFamily = uiFont, fontSize = 15.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(Lilac),
            modifier = Modifier.fillMaxWidth().frost(14.dp, base = Ink.copy(0.55f)).padding(horizontal = 14.dp, vertical = 12.dp),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth()) {
                    if (name.isEmpty()) Label(stringResource(R.string.smart_rule_name), 14, Quiet.copy(0.7f))
                    inner()
                }
            }
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(stringResource(R.string.wave_mood), 12, Quiet, FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Pill(stringResource(R.string.wave_mood_any), mood.isEmpty()) { mood = "" }
                TrackMood.entries.forEach { m ->
                    Pill(stringResource(moodLabelRes(m)), mood == m.id) { mood = if (mood == m.id) "" else m.id }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label("BPM", 12, Quiet, FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(
                    0 to R.string.smart_bpm_any,
                    1 to R.string.smart_bpm_slow,
                    2 to R.string.smart_bpm_mid,
                    3 to R.string.smart_bpm_fast
                ).forEach { (id, res) ->
                    Pill(stringResource(res), bpmPreset == id) { bpmPreset = id }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(stringResource(R.string.smart_period), 12, Quiet, FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Pill(stringResource(R.string.stats_all), recentDays == 0) { recentDays = 0 }
                Pill(stringResource(R.string.stats_7d), recentDays == 7) { recentDays = 7 }
                Pill(stringResource(R.string.stats_30d), recentDays == 30) { recentDays = 30 }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(stringResource(R.string.smart_sort), 12, Quiet, FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(
                    "recent" to R.string.smart_sort_recent,
                    "plays_desc" to R.string.smart_sort_plays,
                    "bpm_desc" to R.string.smart_sort_bpm,
                    "liked_desc" to R.string.smart_sort_liked
                ).forEach { (id, res) ->
                    Pill(stringResource(res), sortBy == id) { sortBy = id }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().frost(14.dp).clickable { onlyLikes = !onlyLikes }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Label(stringResource(R.string.smart_only_likes), 14, White, FontWeight.Medium, modifier = Modifier.weight(1f))
            GlassSwitch(onlyLikes, { onlyLikes = it })
        }
        Row(
            Modifier.fillMaxWidth().frost(14.dp).clickable { unplayedOnly = !unplayedOnly }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Label(stringResource(R.string.smart_unplayed_only), 14, White, FontWeight.Medium, modifier = Modifier.weight(1f))
            GlassSwitch(unplayedOnly, { unplayedOnly = it })
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Label(stringResource(R.string.smart_matches, matchCount), 13, Lilac, FontWeight.Bold)
            Pill(stringResource(R.string.create), name.isNotBlank(), Icons.Rounded.Add) {
                if (name.isNotBlank()) {
                    model.saveSmartPlaylist(name.trim(), rule)
                    nav.overlay(null)
                }
            }
        }
    }
}

@Composable private fun WaveDislikesSheet() {
    val model = vm
    val disliked by model.dislikedTracks.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Label(stringResource(R.string.wave_dislikes), 22, White, FontWeight.Bold, modifier = Modifier.weight(1f))
            if (disliked.isNotEmpty()) {
                Pill(stringResource(R.string.clear), false) { model.clearDislikes() }
            }
        }
        if (disliked.isEmpty()) {
            Notice(Icons.Rounded.ThumbDownOffAlt, R.string.wave_dislikes_empty)
        } else {
            LazyColumn(
                Modifier.heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp)
            ) {
                items(disliked, key = { it.id }) { track ->
                    Row(
                        Modifier.fillMaxWidth().frost(15.dp).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Cover(track, Modifier.size(44.dp), thumbRadius.coerceAtMost(9.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Label(track.title, 14, White, FontWeight.SemiBold)
                            Label(track.artist, 12, Quiet, modifier = Modifier.padding(top = 2.dp))
                        }
                        Pill(stringResource(R.string.wave_restore), false) {
                            model.unDislike(track.id)
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable private fun YoutubeLoginDialog(onDone: (String) -> Unit, onClose: () -> Unit) {
    var captured by remember { mutableStateOf(false) }
    val latestDone by rememberUpdatedState(onDone)
    Dialog(onDismissRequest=onClose, properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxSize().background(Ink).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp, vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Action(Icons.Rounded.Close, R.string.close) { onClose() }
                Label(stringResource(R.string.yt_sign_in), 19, White, FontWeight.Bold,
                    modifier=Modifier.weight(1f).padding(start=8.dp))
            }
            AndroidView(
                modifier=Modifier.fillMaxWidth().weight(1f),
                factory={ ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                        fun checkCookies() {
                            if (captured) return
                            val ytCookie = cm.getCookie("https://www.youtube.com").orEmpty()
                            val musicCookie = cm.getCookie("https://music.youtube.com").orEmpty()
                            val chosen = when {
                                hasYoutubeAuthCookies(musicCookie) -> musicCookie
                                hasYoutubeAuthCookies(ytCookie) -> ytCookie
                                else -> ""
                            }
                            if (chosen.isNotEmpty()) {
                                captured = true
                                cm.flush()
                                latestDone(chosen)
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) { checkCookies() }
                            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) { checkCookies() }
                        }
                        loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
                    }
                },
                onRelease={ view ->
                    runCatching {
                        view.stopLoading()
                        view.destroy()
                    }
                }
            )
        }
    }
}
