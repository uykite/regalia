package app.regalia.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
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
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            val sheetBg = if (Ink.luminance() > .5f) Panel else lerp(Ink, Panel, .86f)
            ModalBottomSheet(
                onDismissRequest = close,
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
                Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                    when(layer) {
                        is Overlay.Menu -> TrackMenu(layer)
                        is Overlay.Choose -> ChoosePlaylist(layer.song)
                        is Overlay.Versions -> VersionSheet(layer.song)
                        Overlay.Timer -> SleepTimer()
                        Overlay.Lyrics -> LyricsView()
                        Overlay.Eq -> EqualizerView()
                        Overlay.Queue -> Queue()
                        Overlay.WaveDislikes -> WaveDislikesSheet()
                        is Overlay.SpotifyManualMatch -> SpotifyManualMatchSheet(layer.entry)
                    }
                }
            }
        }
    }
}

@Composable private fun SheetTitle(text: String) {
    Label(text,22,White,FontWeight.Bold,2,Modifier.padding(horizontal=20.dp).padding(bottom=12.dp))
}

@Composable private fun QuickTile(icon: ImageVector, label: String, tint: Color = White, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.frost(14.dp).pressClick(.95f, onClick).padding(horizontal = 6.dp, vertical = 11.dp),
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
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().frost(16.dp).clickable { model.player.play(listOf(song)); close() }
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
        Column(Modifier.fillMaxWidth().frost(16.dp)) {
            MenuLine(Icons.Rounded.Person, stringResource(R.string.open_artist)) {
                nav.openArtist(song, null)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Edge)
            MenuLine(Icons.AutoMirrored.Rounded.QueueMusic, stringResource(R.string.add_queue)) {
                model.player.add(song, false); close(); model.notify(R.string.added_next)
            }
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = Edge)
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

@Composable private fun LyricsView() {
    val model = vm
    val now by model.player.now.collectAsStateWithLifecycle()
    val song = now.track ?: return
    val words by model.words.collectAsStateWithLifecycle()
    val pos by model.player.position.collectAsStateWithLifecycle()
    val lyrics = words.lyrics
    LaunchedEffect(song.id) { model.lyrics(song) }
    SheetTitle(stringResource(R.string.lyrics))
    Row(
        Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp).frost(20.dp)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.MusicNote, null, Modifier.size(15.dp), tint = Lilac)
        Label(song.title + "  ·  " + song.artist, 13, White.copy(.90f), FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp))
    }
    when {
        words.error -> Notice(Icons.Rounded.CloudOff,R.string.network_error) { model.lyrics(song,true) }
        lyrics == null -> Loading()
        lyrics.lines.isNotEmpty() -> {
            val scroll = rememberLazyListState()
            val active = lyricIndex(lyrics.lines,pos.elapsed)
            LaunchedEffect(active) { if (active >= 0) scroll.animateScrollToItem((active-2).coerceAtLeast(0)) }
            LazyColumn(Modifier.fillMaxHeight(.72f),state=scroll,contentPadding=PaddingValues(bottom=110.dp)) {
                itemsIndexed(lyrics.lines) { i,line ->
                    val isCurrent = i == active
                    val color = if (isCurrent) White else if (i < active) Quiet.copy(.45f) else White.copy(.62f)
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)
                            .then(if (isCurrent) Modifier.clip(RoundedCornerShape(14.dp)).background(Lilac.copy(.14f)) else Modifier)
                            .clickable { model.player.seek(line.time) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            line.words,
                            color = color,
                            fontFamily = uiFont,
                            fontSize = if (isCurrent) 22.sp else 20.sp,
                            fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.SemiBold,
                            lineHeight = 29.sp
                        )
                    }
                }
            }
        }
        lyrics.plain.isNotBlank() -> Text(lyrics.plain,Modifier.verticalScroll(rememberScrollState()).padding(21.dp),
            color=White,fontFamily=uiFont,fontSize=19.sp,lineHeight=29.sp)
        else -> Notice(Icons.Rounded.Lyrics,R.string.no_lyrics)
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
        if (now.queue.isNotEmpty()) Box(Modifier.frost(16.dp).padding(horizontal = 10.dp, vertical = 4.dp)) {
            Text(now.queue.size.toString(), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Lilac, fontWeight = FontWeight.Bold)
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
    val presets = listOf(R.string.flat to listOf(0,0,0,0,0),R.string.deep to listOf(7,4,0,-1,1),
        R.string.vocal to listOf(-3,0,4,3,1),R.string.bright to listOf(-2,-1,0,3,6))
    var tone by remember { mutableStateOf(prefs.tone) }
    val latestTone by rememberUpdatedState(tone)
    fun save(t: Tone) { tone = t; model.edit { tone(t) } }
    val accent = Lilac
    val light = Ink.luminance() > .5f
    val eqTrackBg = White.copy(.14f)
    val eqThumbFill = if (light) Color.White else lerp(Ink, Color.White, .96f)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Label(stringResource(R.string.equalizer),22,White,FontWeight.Bold,modifier=Modifier.weight(1f))
            GlassSwitch(tone.enabled,{ save(tone.copy(enabled=it)) })
        }
        if(limited) Label(stringResource(R.string.fx_unavailable),12,Pink,lines=2)
        Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            presets.forEachIndexed { index, pair ->
                Pill(stringResource(pair.first),tone.preset==index) {
                    save(tone.copy(enabled=true,preset=index,levels=pair.second))
                }
            }
            if (tone.preset < 0) Box(Modifier.frost(20.dp, selected = true).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Label(stringResource(R.string.custom),13,Lilac,FontWeight.SemiBold)
            }
        }
        val bands = listOf("60 Hz","230 Hz","910 Hz","3.6 kHz","14 kHz")
        Box(Modifier.fillMaxWidth().frost(20.dp).padding(horizontal = 10.dp, vertical = 14.dp)) {
            val gridColor = White.copy(.09f)
            val centerLineColor = White.copy(.20f)
            Canvas(Modifier.fillMaxWidth().height(152.dp).align(Alignment.Center).padding(horizontal = 14.dp)) {
                val w = size.width
                val h = size.height
                drawLine(gridColor, Offset(0f, 0f), Offset(w, 0f), 1.dp.toPx())
                drawLine(centerLineColor, Offset(0f, h / 2f), Offset(w, h / 2f), 1.dp.toPx())
                drawLine(gridColor, Offset(0f, h), Offset(w, h), 1.dp.toPx())
                val pts = tone.levels.mapIndexed { i, db ->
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
                    val db = tone.levels[i]
                    val ratio = ((db + 12f) / 24f).coerceIn(0f, 1f)
                    Column(
                        Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            if (db > 0) "+$db" else "$db",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (tone.enabled && db != 0) Lilac else Quiet
                        )
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier.width(44.dp).height(152.dp).pointerInput(i) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    down.consume()
                                    val pad = 10.dp.toPx()
                                    val usable = (size.height - pad * 2).coerceAtLeast(1f)
                                    fun updateFromY(y: Float) {
                                        val norm = (1f - ((y - pad) / usable)).coerceIn(0f, 1f)
                                        val nextDb = (norm * 24f - 12f).roundToInt().coerceIn(-12, 12)
                                        val current = latestTone
                                        if (current.levels[i] != nextDb || !current.enabled) {
                                            val updated = current.copy(
                                                enabled = true,
                                                preset = -1,
                                                levels = current.levels.toMutableList().apply { set(i, nextDb) }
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
                                val trackW = 4.dp.toPx()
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
                                        Brush.radialGradient(listOf(accent.copy(.35f), Color.Transparent), Offset(cx, thumbY), 14.dp.toPx()),
                                        14.dp.toPx(), Offset(cx, thumbY)
                                    )
                                }
                                drawCircle(eqThumbFill, 7.5.dp.toPx(), Offset(cx, thumbY))
                                drawCircle(accent.copy(if (tone.enabled) .9f else .35f), 7.5.dp.toPx(), Offset(cx, thumbY), style = Stroke(2.dp.toPx()))
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Label(label, 11, Quiet, FontWeight.Medium)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().frost(16.dp).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(stringResource(R.string.bass), 14, White, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("${tone.bass / 10}%", fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    color = if (tone.enabled) Lilac else Quiet, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(4.dp))
            GlassSlider(tone.bass.toFloat(), { save(tone.copy(enabled = true, bass = it.roundToInt())) }, valueRange = 0f..1000f)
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
