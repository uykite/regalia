package app.regalia.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*

@Composable internal fun LibraryScreen() {
    val nav = actions
    val model = vm
    val lib by model.library.collectAsStateWithLifecycle()
    val importing by model.importing.collectAsStateWithLifecycle()
    val style = look
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalBottom.current + 18.dp)) {
        item {
            MobileHeading(R.string.your_library) {
                Action(Icons.Rounded.Add,R.string.new_playlist,size=28.dp) { nav.overlay(Overlay.Edit()) }
            }
        }
        style.library.filter { style.visible("library",it) }.forEach { section ->
            if(section!="playlists") item(section) {
                val (res,num,icon) = when(section) {
                    "likes" -> Triple(R.string.likes,lib.likes.size,1)
                    "offline" -> Triple(R.string.downloads,lib.downloads.size,2)
                    else -> Triple(R.string.history,lib.recent.size,3)
                }
                Row(Modifier.fillMaxWidth().then(if(style.mode=="wave") Modifier.padding(horizontal=16.dp,vertical=4.dp).frost(15.dp) else Modifier)
                    .clickable { nav.go("list/"+section) }.padding(horizontal=if(style.mode=="wave") 11.dp else 16.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    ShortcutIcon(icon,Modifier.size(if(style.compact) 45.dp else if(style.mode=="wave") 52.dp else 66.dp).clip(RoundedCornerShape(radius)))
                    Column(Modifier.weight(1f).padding(start=13.dp)) {
                        Label(stringResource(res),16,White,FontWeight.Bold)
                        Label(stringResource(R.string.count,num),13,Quiet,modifier=Modifier.padding(top=6.dp))
                    }
                    if(style.mode=="wave") Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(20.dp),tint=Quiet)
                }
            } else {
                item {
                    Section(stringResource(R.string.playlists))
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),
                        horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                        Pill(stringResource(R.string.create),true,Icons.Rounded.Add) { nav.overlay(Overlay.Edit()) }
                        Pill(stringResource(R.string.import_action),false,Icons.Rounded.Link) { nav.overlay(Overlay.Import) }
                    }
                    Spacer(Modifier.height(15.dp))
                    if (importing) Loading()
                    else if (lib.mixes.isEmpty()) Notice(Icons.AutoMirrored.Rounded.QueueMusic,R.string.no_playlists)
                }
                items(lib.mixes,key={ it.id }) { mix ->
                    val songs = lib.entries(mix.id)
                    Row(Modifier.fillMaxWidth().clickable { nav.go("list/${mix.id}") }
                        .padding(start=19.dp,end=8.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        MixCover(songs,Modifier.size(64.dp))
                        Column(Modifier.weight(1f).padding(horizontal=14.dp)) {
                            Label(mix.name,17,weight=FontWeight.SemiBold)
                            Label(stringResource(R.string.count,songs.size),13,Quiet,modifier=Modifier.padding(top=5.dp))
                        }
                        Action(Icons.Rounded.Edit,R.string.rename,Quiet,size=19.dp) { nav.overlay(Overlay.Edit(mix)) }
                    }
                }
            }
        }
    }
}

@Composable private fun MixCover(songs: List<Track>, mod: Modifier) {
    MixArtwork(songs.firstOrNull(),mod,radius)
}

@Composable internal fun Detail(key: String) {
    val model = vm
    val nav = actions
    val lib by model.library.collectAsStateWithLifecycle()
    val remote by model.remote.collectAsStateWithLifecycle()
    val similar by model.similar.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    val progress by model.audio.progress.collectAsStateWithLifecycle()
    val style = look
    val mix = lib.mixes.find { it.id == key }
    val collection = remote.takeIf { key == "remote" }
    val (title,songs) = when (key) {
        "daily" -> stringResource(R.string.daily) to daily
        "chart" -> stringResource(R.string.popular_now) to feed.items
        "likes" -> stringResource(R.string.likes) to lib.likes
        "offline" -> stringResource(R.string.downloads) to
            (lib.downloads + progress.keys).mapNotNull(lib.byId::get)
        "history" -> stringResource(R.string.history) to lib.recent
        "frequent" -> stringResource(R.string.frequent) to lib.frequent
        "similar" -> stringResource(R.string.similar) to similar
        "remote" -> collection?.title.orEmpty() to collection?.items.orEmpty()
        else -> mix?.name.orEmpty() to lib.entries(key)
    }
    Column(Modifier.fillMaxSize()) {
        TitleBar(title,true) {
            if (mix != null) {
                val pinned = mix.id in style.pins
                Action(Icons.Rounded.PushPin,if(pinned) R.string.unpin else R.string.pin,if(pinned) Lilac else Quiet) {
                    model.edit { appearance(style.copy(pins=if(pinned) style.pins - mix.id else (listOf(mix.id)+style.pins).take(8))) }
                }
                Action(Icons.Rounded.Edit,R.string.rename) { nav.overlay(Overlay.Edit(mix)) }
                Action(Icons.Rounded.DeleteOutline,R.string.delete,Quiet) { nav.overlay(Overlay.Delete(mix)) }
            } else if (key == "remote" && songs.isNotEmpty()) {
                Action(Icons.Rounded.LibraryAdd,R.string.save_playlist,Lilac) { model.playlist(title,songs) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalBottom.current + 18.dp)) {
            when {
                collection?.loading == true -> item { Loading() }
                collection?.issue != null -> item {
                    Notice(Icons.Rounded.CloudOff,collection.issue) { model.open(collection.hit) }
                }
                songs.isEmpty() -> item {
                    Notice(Icons.Rounded.MusicNote,when (key) {
                        "likes" -> R.string.no_likes
                        "offline" -> R.string.no_downloads
                        "history","frequent" -> R.string.no_history
                        "remote" -> R.string.no_results
                        else -> R.string.no_tracks
                    })
                }
                else -> {
                    item {
                        if (mix != null || key == "remote") {
                            Row(Modifier.padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                                val artist=collection?.hit?.takeIf { it.kind == Kind.ARTIST }
                                if (artist != null && artist.art.isNotBlank())
                                    Cover(artist.art,Modifier.size(105.dp),53.dp,artist.id)
                                else MixCover(songs,Modifier.size(105.dp))
                                Column(Modifier.weight(1f).padding(start=16.dp)) {
                                    if (artist != null) ArtistIdentity(artist,title,large=true)
                                    else Label(title,21,weight=FontWeight.Bold,lines=3)
                                    Label(stringResource(R.string.count,songs.size),14,Quiet,modifier=Modifier.padding(top=6.dp))
                                }
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=19.dp,vertical=14.dp),
                            horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            Pill(stringResource(R.string.play_all),true,Icons.Rounded.PlayArrow) { model.player.play(songs) }
                            if (key != "offline") Pill(stringResource(R.string.download_all),false,Icons.Rounded.Download) {
                                nav.download(songs)
                            }
                        }
                    }
                    itemsIndexed(songs) { i,song ->
                        TrackRow(song,mix=mix?.id,index=i) { model.player.play(songs,i) }
                    }
                }
            }
        }
    }
}

@Composable internal fun SettingsScreen() {
    val model = vm
    val nav = actions
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val used by model.cache.collectAsStateWithLifecycle()
    var restore by remember { mutableStateOf<Uri?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let { model.backup(it,false) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restore=it }
    LaunchedEffect(prefs.gb) { model.refreshCache() }
    Column(Modifier.fillMaxSize()) {
        TitleBar(stringResource(R.string.settings),true)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal=16.dp).padding(bottom=LocalBottom.current + 24.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Column(Modifier.fillMaxWidth().glass(16.dp,lerp(Ink,Panel,.44f))) {
                MenuLine(Icons.Rounded.Palette,stringResource(R.string.appearance),stringResource(R.string.appearance_hint),
                    end={ Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Quiet) }) { nav.go("appearance") }
                if (!look.visible("nav","search")) MenuLine(Icons.Rounded.Search,stringResource(R.string.search)) { nav.go("search") }
                if (!look.visible("nav","library")) MenuLine(Icons.Rounded.LibraryMusic,stringResource(R.string.library)) { nav.go("library") }
            }
            PanelGroup(R.string.language,Icons.Rounded.Language) {
                val current = AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-')
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=10.dp),
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf("" to stringResource(R.string.system),"ru" to "Русский","en" to "English").forEach { (tag,label) ->
                        Pill(label,current == tag) { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag)) }
                    }
                }
            }
            PanelGroup(R.string.audio,Icons.Rounded.GraphicEq) {
                MenuLine(Icons.Rounded.Tune,stringResource(R.string.equalizer),end={
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Quiet)
                }) { nav.overlay(Overlay.Eq) }
                MenuLine(Icons.Rounded.AllInclusive,stringResource(R.string.radio),stringResource(R.string.radio_info),
                    end={ Switch(prefs.radio,{ model.edit { radio(it) } }) }) { model.edit { radio(!prefs.radio) } }
            }
            PanelGroup(R.string.yt_account,Icons.Rounded.SmartDisplay) {
                val ytSignedIn by model.youtubeSignedIn.collectAsStateWithLifecycle()
                if (ytSignedIn) {
                    MenuLine(Icons.AutoMirrored.Rounded.Logout,stringResource(R.string.yt_sign_out),stringResource(R.string.yt_signed_in)) {
                        model.signOutYoutube()
                    }
                } else {
                    MenuLine(Icons.AutoMirrored.Rounded.Login,stringResource(R.string.yt_sign_in),stringResource(R.string.yt_sign_in_info),
                        end={ Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Quiet) }) {
                        nav.overlay(Overlay.YoutubeLogin)
                    }
                }
            }
            PanelGroup(R.string.cache,Icons.Rounded.Storage) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=14.dp).padding(top=14.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    listOf(1,2,5).forEach { value -> Pill(stringResource(R.string.gb,value),prefs.gb == value) {
                        model.edit { size(value) }
                    } }
                }
                MenuLine(Icons.Rounded.CleaningServices,stringResource(R.string.clear_cache),
                    stringResource(R.string.cache_info),end={
                        Label(stringResource(R.string.mb,used shr 20),13,Quiet,modifier=Modifier.padding(start=9.dp))
                    }) { model.refreshCache(true) }
            }
            PanelGroup(R.string.data,Icons.Rounded.FolderOpen) {
                MenuLine(Icons.Rounded.IosShare,stringResource(R.string.export)) { export.launch("Regalia.json") }
                MenuLine(Icons.Rounded.FileOpen,stringResource(R.string.restore)) { open.launch(arrayOf("application/json","text/plain","application/octet-stream")) }
            }
        }
    }
    restore?.let { uri ->
        AlertDialog(onDismissRequest={ restore=null }, title={ Text(stringResource(R.string.restore_title)) },
            text={ Text(stringResource(R.string.restore_note)) },
            confirmButton={ TextButton({ model.backup(uri,true); restore=null }) { Text(stringResource(R.string.restore)) } },
            dismissButton={ TextButton({ restore=null }) { Text(stringResource(R.string.cancel)) } })
    }
}
