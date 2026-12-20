package app.regalia.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
        Overlay.Import, is Overlay.Edit -> {
            val edit = layer as? Overlay.Edit
            val mix = edit?.mix
            var value by remember(layer) { mutableStateOf(mix?.name.orEmpty()) }
            val title = if (edit == null) R.string.import_link else if (mix == null) R.string.new_playlist else R.string.rename
            AlertDialog(onDismissRequest=close,title={ Text(stringResource(title)) },
                text={ OutlinedTextField(value,{ value=it },singleLine=true,shape=RoundedCornerShape(15.dp),
                    label={ Text(stringResource(if(edit==null) R.string.playlist_url else R.string.playlist_name)) },
                    placeholder={ if(edit==null) Text("https://soundcloud.com/…/sets/…") }) },
                confirmButton={
                    TextButton(onClick={
                        when {
                            edit == null -> model.importLink(value)
                            mix != null -> model.updateMix(mix.id) { it.copy(name=value.trim()) }
                            else -> model.playlist(value,listOfNotNull(edit.song))
                        }
                        close()
                    },enabled=value.isNotBlank()) { Text(stringResource(if(edit == null) R.string.import_action else R.string.save)) }
                },dismissButton={ TextButton(close) { Text(stringResource(R.string.cancel)) } })
        }
        is Overlay.Delete, is Overlay.Remove -> {
            AlertDialog(onDismissRequest=close,title={ Text(stringResource(if(layer is Overlay.Delete)
                R.string.delete_mix else R.string.remove_download)) },
                text={ Text(if(layer is Overlay.Delete) layer.mix.name else (layer as Overlay.Remove).song.title) },
                confirmButton={ TextButton({
                    if (layer is Overlay.Delete) { model.delete(layer.mix.id); nav.back() }
                    else model.audio.remove((layer as Overlay.Remove).song.id)
                    close()
                }) { Text(stringResource(R.string.delete),color=Pink) } },
                dismissButton={ TextButton(close) { Text(stringResource(R.string.cancel)) } })
        }
        else -> {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded=true)
            ModalBottomSheet(onDismissRequest=close,sheetState=sheetState,containerColor=Panel,
                contentColor=White,shape=RoundedCornerShape(topStart=29.dp,topEnd=29.dp)) {
                Column(Modifier.fillMaxWidth().padding(bottom=18.dp)) {
                    when(layer) {
                        is Overlay.Menu -> TrackMenu(layer)
                        is Overlay.Choose -> ChoosePlaylist(layer.song)
                        is Overlay.Versions -> VersionSheet(layer.song)
                        Overlay.Timer -> SleepTimer()
                        Overlay.Lyrics -> LyricsView()
                        Overlay.Eq -> EqualizerView()
                        Overlay.Queue -> Queue()
                    }
                }
            }
        }
    }
}

@Composable private fun SheetTitle(text: String) {
    Label(text,23,White,FontWeight.Bold,2,Modifier.padding(horizontal=20.dp).padding(bottom=14.dp))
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
    Column(Modifier.verticalScroll(rememberScrollState())) {
        TrackRow(song,trailing={ DownloadButton(song) }) { model.player.play(listOf(song)); close() }
        HorizontalDivider(Modifier.padding(horizontal=19.dp,vertical=8.dp),color=Edge)
        MenuLine(if(liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            stringResource(if(liked) R.string.unlike else R.string.like),tint=if(liked) Pink else Lilac) {
            model.like(song); close()
        }
        MenuLine(Icons.AutoMirrored.Rounded.ManageSearch,stringResource(R.string.choose_version)) { nav.overlay(Overlay.Versions(song)) }
        MenuLine(Icons.AutoMirrored.Rounded.PlaylistAdd,stringResource(R.string.add_to)) { nav.overlay(Overlay.Choose(song)) }
        MenuLine(Icons.Rounded.SkipNext,stringResource(R.string.play_next)) {
            model.player.add(song,true); close(); model.notify(R.string.added_next)
        }
        MenuLine(Icons.AutoMirrored.Rounded.QueueMusic,stringResource(R.string.add_queue)) {
            model.player.add(song,false); close(); model.notify(R.string.added_next)
        }
        when (song.id) {
            in progress -> MenuLine(Icons.Rounded.Close,stringResource(R.string.download_cancel)) {
                model.audio.remove(song.id); close()
            }
            in lib.downloads -> MenuLine(Icons.Rounded.DeleteOutline,stringResource(R.string.remove_download)) {
                nav.overlay(Overlay.Remove(song))
            }
            else -> MenuLine(Icons.Rounded.Download,stringResource(R.string.download)) {
                nav.download(listOf(song)); close()
            }
        }
        if (mix != null) {
            val index = layer.index
            if (index > 0) MenuLine(Icons.Rounded.ArrowUpward,stringResource(R.string.move_up)) {
                model.updateMix(mix.id) { it.copy(tracks=it.tracks.moved(index,index-1)) }; close()
            }
            if (index < mix.tracks.lastIndex) MenuLine(Icons.Rounded.ArrowDownward,stringResource(R.string.move_down)) {
                model.updateMix(mix.id) { it.copy(tracks=it.tracks.moved(index,index+1)) }; close()
            }
            MenuLine(Icons.Rounded.RemoveCircleOutline,stringResource(R.string.remove_from_mix),tint=Pink) {
                model.updateMix(mix.id) { it.copy(tracks=it.tracks.filterIndexed { i,_ -> i != index }) }; close()
            }
        }
    }
}

@Composable private fun ChoosePlaylist(song: Track) {
    val model = vm
    val nav = actions
    val lib by model.library.collectAsStateWithLifecycle()
    SheetTitle(stringResource(R.string.add_to))
    LazyColumn(Modifier.heightIn(max=450.dp)) {
        item { MenuLine(Icons.Rounded.Add,stringResource(R.string.new_playlist)) { nav.overlay(Overlay.Edit(song=song)) } }
        items(lib.mixes) { mix ->
            MenuLine(Icons.Rounded.LibraryMusic,mix.name,stringResource(R.string.count,mix.tracks.size)) {
                model.add(mix.id,song); nav.overlay(null)
            }
        }
    }
}

@Composable private fun SleepTimer() {
    val nav = actions
    val p = vm.player
    val pos by p.position.collectAsStateWithLifecycle()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        SheetTitle(stringResource(R.string.sleep))
        pos.remaining?.let { Label(stringResource(R.string.timer_active,clock(it)),18,Lilac,
            modifier=Modifier.padding(horizontal=21.dp,vertical=6.dp)) }
        listOf(15,30,45,60).forEach { n ->
            MenuLine(Icons.Rounded.Bedtime,stringResource(R.string.minutes,n)) { p.sleep(n); nav.overlay(null) }
        }
        MenuLine(Icons.Rounded.MusicNote,stringResource(R.string.end_track)) { p.sleep(-1); nav.overlay(null) }
        if (pos.remaining != null || pos.endOfTrack) MenuLine(Icons.Rounded.TimerOff,stringResource(R.string.turn_off),tint=Pink) {
            p.sleep(0); nav.overlay(null)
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
    Label(song.title + "  ·  " + song.artist,14,Lilac,modifier=Modifier.padding(horizontal=21.dp).padding(bottom=12.dp))
    when {
        words.error -> Notice(Icons.Rounded.CloudOff,R.string.network_error) { model.lyrics(song,true) }
        lyrics == null -> Loading()
        lyrics.lines.isNotEmpty() -> {
            val scroll = rememberLazyListState()
            val active = lyricIndex(lyrics.lines,pos.elapsed)
            LaunchedEffect(active) { if (active >= 0) scroll.animateScrollToItem((active-2).coerceAtLeast(0)) }
            LazyColumn(Modifier.fillMaxHeight(.72f),state=scroll,contentPadding=PaddingValues(bottom=110.dp)) {
                itemsIndexed(lyrics.lines) { i,line ->
                    val color = if(i==active) Lilac else if (i<active) Quiet.copy(.58f) else White.copy(.72f)
                    Text(line.words,Modifier.fillMaxWidth().clickable { model.player.seek(line.time) }
                        .padding(horizontal=21.dp,vertical=11.dp),color,fontSize=23.sp,
                        fontWeight=FontWeight.Bold,lineHeight=30.sp)
                }
            }
        }
        lyrics.plain.isNotBlank() -> Text(lyrics.plain,Modifier.verticalScroll(rememberScrollState()).padding(21.dp),
            color=White,fontSize=20.sp,lineHeight=29.sp)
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
    SheetTitle(stringResource(R.string.queue))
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
    fun save(t: Tone) { tone = t; model.edit { tone(t) } }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=20.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Label(stringResource(R.string.equalizer),23,White,FontWeight.Bold,modifier=Modifier.weight(1f))
            Switch(tone.enabled,{ save(tone.copy(enabled=it)) })
        }
        if(limited) Label(stringResource(R.string.fx_unavailable),13,Pink,lines=2)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical=13.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            presets.forEachIndexed { index, pair ->
                Pill(stringResource(pair.first),tone.preset==index) {
                    save(tone.copy(enabled=true,preset=index,levels=pair.second))
                }
            }
            if (tone.preset < 0) Label(stringResource(R.string.custom),14,Lilac,modifier=Modifier.padding(9.dp))
        }
        listOf("60 Hz","230 Hz","910 Hz","3.6 kHz","14 kHz").forEachIndexed { i, label ->
            Row(verticalAlignment=Alignment.CenterVertically) {
                Label(label,13,Quiet,modifier=Modifier.width(64.dp))
                Slider(tone.levels[i].toFloat(),{ v ->
                    tone=tone.copy(enabled=true,preset=-1,levels=tone.levels.toMutableList().apply { set(i,v.roundToInt()) })
                    model.edit { tone(tone) }
                },Modifier.weight(1f),valueRange=-12f..12f,steps=23)
                Label("${tone.levels[i]} dB",12,modifier=Modifier.width(52.dp).padding(start=6.dp))
            }
        }
        Label(stringResource(R.string.bass) + "  ·  ${tone.bass/10}%",15,Lilac,FontWeight.Medium,
            modifier=Modifier.padding(top=9.dp))
        Slider(tone.bass.toFloat(),{ save(tone.copy(enabled=true,bass=it.roundToInt())) },valueRange=0f..1000f)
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
