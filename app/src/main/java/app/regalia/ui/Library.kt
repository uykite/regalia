package app.regalia.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.BuildConfig
import app.regalia.R
import app.regalia.data.UpdatePhase
import app.regalia.domain.*

@Composable internal fun LibraryScreen() {
    val nav = actions
    val model = vm
    val lib by model.library.collectAsStateWithLifecycle()
    val localTracks by model.localTracks.collectAsStateWithLifecycle()
    val smartPlaylists by model.allSmartPlaylists.collectAsStateWithLifecycle()
    val playEvents by model.playEvents.collectAsStateWithLifecycle()
    val features by model.trackFeatures.collectAsStateWithLifecycle()
    val importing by model.importing.collectAsStateWithLifecycle()
    val spotifyState by model.spotifyState.collectAsStateWithLifecycle()
    val style = look
    val glass = style.mode != "spotify"
    var gridView by rememberSaveable { mutableStateOf(true) }
    var menuMixId by remember { mutableStateOf<String?>(null) }
    val visible = style.library.filter { style.visible("library", it) }
    val groups = remember(visible) {
        val out = mutableListOf<List<String>>()
        for (item in visible) {
            if (item == "playlists") out.add(listOf(item))
            else if (out.isNotEmpty() && out.last().first() != "playlists") {
                out[out.lastIndex] = out.last() + item
            } else out.add(listOf(item))
        }
        out
    }
    fun meta(id: String) = when (id) {
        "likes" -> Triple(R.string.likes, lib.likes.size, 1)
        "offline" -> Triple(R.string.downloads, lib.downloads.size, 2)
        else -> Triple(R.string.history, lib.recent.size, 3)
    }
    @Composable fun MixMenu(mix: Mix, expanded: Boolean, onDismiss: () -> Unit) {
        val pinned = mix.id in style.pins
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            containerColor = Panel
        ) {
            DropdownMenuItem(
                text = { Label(stringResource(R.string.rename), 14) },
                leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = Quiet, modifier = Modifier.size(18.dp)) },
                onClick = { onDismiss(); nav.overlay(Overlay.Edit(mix)) }
            )
            DropdownMenuItem(
                text = { Label(stringResource(if (pinned) R.string.unpin else R.string.pin), 14) },
                leadingIcon = { Icon(Icons.Rounded.PushPin, null, tint = if (pinned) Lilac else Quiet, modifier = Modifier.size(18.dp)) },
                onClick = {
                    onDismiss()
                    model.edit {
                        appearance(style.copy(pins = if (pinned) style.pins - mix.id else (listOf(mix.id) + style.pins).take(8)))
                    }
                }
            )
            DropdownMenuItem(
                text = { Label(stringResource(R.string.delete), 14, Pink) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = Pink, modifier = Modifier.size(18.dp)) },
                onClick = { onDismiss(); nav.overlay(Overlay.Delete(mix)) }
            )
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBottom.current + 18.dp)) {
        item {
            if (glass) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (style.mode == "bento") {
                        BentoHeading(stringResource(R.string.your_library), 26, FontWeight.ExtraBold, lines = 1, modifier = Modifier.weight(1f))
                    } else {
                        Label(stringResource(R.string.your_library), 26, White, FontWeight.ExtraBold,
                            modifier = Modifier.weight(1f))
                    }
                    DeckButton(Icons.Rounded.Add, R.string.new_playlist, size = 38.dp) { nav.overlay(Overlay.Edit()) }
                    Spacer(Modifier.width(8.dp))
                    DeckButton(Icons.Outlined.Settings, R.string.settings, size = 38.dp) { nav.go("settings") }
                }
            } else {
                MobileHeading(R.string.your_library) {
                    Action(Icons.Rounded.Add, R.string.new_playlist, size = 28.dp) { nav.overlay(Overlay.Edit()) }
                }
            }
        }
        groups.forEach { group ->
            if (group.first() == "playlists") {
                item("smart-playlists-block") {
                    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (style.mode == "bento") BentoHeading(stringResource(R.string.smart_playlists), 19, FontWeight.ExtraBold, lines = 1, modifier = Modifier.weight(1f))
                            else Label(stringResource(R.string.smart_playlists), 18, White, FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                            Pill(stringResource(R.string.smart_new_rule), false, Icons.Rounded.Add) {
                                nav.overlay(Overlay.SmartRuleEditor)
                            }
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(smartPlaylists, key = { it.id }) { sp ->
                                val matches = remember(sp, lib, localTracks, playEvents, features) {
                                    evaluateSmartPlaylist(sp.rule, lib, localTracks, playEvents, features)
                                }
                                val title = if (sp.builtIn && sp.nameRes != 0) stringResource(sp.nameRes) else sp.name
                                Column(
                                    Modifier.width(148.dp)
                                        .frost(16.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                                        .clickable { nav.go("list/smart:${sp.id}") }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp), tint = Lilac)
                                        Text(
                                            matches.size.toString(),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Quiet
                                        )
                                    }
                                    Label(title, 14, White, FontWeight.Bold, lines = 1)
                                }
                            }
                        }
                    }
                }
                item("playlists-header") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (style.mode == "bento") BentoHeading(stringResource(R.string.playlists), 20, FontWeight.ExtraBold, lines = 1, modifier = Modifier.weight(1f))
                        else Label(stringResource(R.string.playlists), 19, White, FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                        if (glass) {
                            Row(
                                Modifier.clip(CircleShape)
                                    .background(White.copy(0.055f))
                                    .border(1.dp, Edge, CircleShape)
                                    .padding(3.dp)
                            ) {
                                listOf(true, false).forEach { isGrid ->
                                    val active = gridView == isGrid
                                    Box(
                                        Modifier.size(32.dp, 26.dp)
                                            .clip(CircleShape)
                                            .background(if (active) White.copy(0.14f) else Color.Transparent)
                                            .clickable { gridView = isGrid },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            if (isGrid) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.FormatListBulleted,
                                            contentDescription = stringResource(if (isGrid) R.string.grid_view else R.string.list),
                                            tint = if (active) White else Quiet,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .then(if (style.mode == "bento") Modifier.edgeFade(14.dp) else Modifier)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!glass) {
                            Pill(stringResource(R.string.create), true, Icons.Rounded.Add) { nav.overlay(Overlay.Edit()) }
                        }
                        Pill(stringResource(R.string.from_spotify), false, Icons.Rounded.LibraryAdd) { nav.go("spotify_import") }
                        Pill(stringResource(R.string.import_link), false, Icons.Rounded.Link) { nav.overlay(Overlay.Import) }
                    }
                    val showSpotifyBanner = spotifyState.active ||
                        (spotifyState.phase in listOf(ImportPhase.DONE, ImportPhase.CANCELLED) &&
                            (spotifyState.matched > 0 || spotifyState.unmatched.isNotEmpty()))
                    if (showSpotifyBanner) {
                        Spacer(Modifier.height(10.dp))
                        SpotifyStatusBanner(
                            state = spotifyState,
                            onOpen = { nav.go("spotify_import") },
                            onStop = { model.stopSpotifyImport() },
                            onDismiss = { model.dismissSpotifyReport() }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    if (importing) Loading()
                    else if (lib.mixes.isEmpty()) Notice(Icons.AutoMirrored.Rounded.QueueMusic, R.string.no_playlists)
                }
                if (glass && gridView && lib.mixes.isNotEmpty()) {
                    val rows = lib.mixes.chunked(2)
                    items(rows, key = { row -> "grid-" + row.joinToString("-") { it.id } }) { rowItems ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            rowItems.forEachIndexed { colIdx, mix ->
                                val songs = lib.entries(mix.id)
                                val isBento = style.mode == "bento"
                                val cardMod = if (isBento) {
                                    Modifier.weight(1f)
                                        .staggerReveal(colIdx)
                                        .bentoSurface(16.dp, fill = Panel)
                                        .combinedClickable(
                                            onClick = { nav.go("list/${mix.id}") },
                                            onLongClick = { menuMixId = mix.id }
                                        )
                                        .padding(8.dp)
                                } else {
                                    Modifier.weight(1f)
                                        .combinedClickable(
                                            onClick = { nav.go("list/${mix.id}") },
                                            onLongClick = { menuMixId = mix.id }
                                        )
                                }
                                Column(cardMod) {
                                    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                                        MixArtwork(songs.firstOrNull(), Modifier.matchParentSize(), if (isBento) 12.dp else 16.dp)
                                        Box(
                                            Modifier.matchParentSize().border(
                                                1.dp,
                                                if (isBento) Brush.linearGradient(listOf(bentoHairline(), bentoHairline()))
                                                else Brush.linearGradient(listOf(White.copy(0.22f), White.copy(0.05f), White.copy(0.10f))),
                                                RoundedCornerShape(if (isBento) 12.dp else 16.dp)
                                            )
                                        )
                                        Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                                            Box(
                                                Modifier.size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.Black.copy(0.46f))
                                                    .border(1.dp, Color.White.copy(0.16f), CircleShape)
                                                    .clickable { menuMixId = mix.id },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    Icons.Rounded.MoreHoriz,
                                                    contentDescription = stringResource(R.string.more),
                                                    tint = Color.White,
                                                    modifier = Modifier.size(17.dp)
                                                )
                                            }
                                            MixMenu(mix, menuMixId == mix.id) { menuMixId = null }
                                        }
                                    }
                                    Label(mix.name, 15, White, FontWeight.Bold, lines = 1, modifier = Modifier.padding(top = 8.dp, start = 2.dp))
                                    Label(stringResource(R.string.count, songs.size), 12, Quiet, modifier = Modifier.padding(top = 2.dp, start = 2.dp))
                                }
                            }
                            if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    itemsIndexed(lib.mixes, key = { _, it -> it.id }) { idx, mix ->
                        val songs = lib.entries(mix.id)
                        if (glass) {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .combinedClickable(
                                            onClick = { nav.go("list/${mix.id}") },
                                            onLongClick = { menuMixId = mix.id }
                                        )
                                        .padding(horizontal = 16.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    MixCover(songs, Modifier.size(54.dp))
                                    Column(Modifier.weight(1f).padding(horizontal = 13.dp)) {
                                        Label(mix.name, 15, White, FontWeight.SemiBold)
                                        Label(stringResource(R.string.count, songs.size), 12, Quiet, modifier = Modifier.padding(top = 2.dp))
                                    }
                                    Box {
                                        Action(Icons.Rounded.MoreHoriz, R.string.more, Quiet, size = 21.dp) {
                                            menuMixId = mix.id
                                        }
                                        MixMenu(mix, menuMixId == mix.id) { menuMixId = null }
                                    }
                                }
                                if (idx < lib.mixes.lastIndex) RowDivider(start = 83.dp)
                            }
                        } else {
                            Row(
                                Modifier.fillMaxWidth().clickable { nav.go("list/${mix.id}") }
                                    .padding(start = 19.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MixCover(songs, Modifier.size(64.dp))
                                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                    Label(mix.name, 17, weight = FontWeight.SemiBold)
                                    Label(stringResource(R.string.count, songs.size), 13, Quiet, modifier = Modifier.padding(top = 5.dp))
                                }
                                Action(Icons.Rounded.Edit, R.string.rename, Quiet, size = 19.dp) { nav.overlay(Overlay.Edit(mix)) }
                            }
                        }
                    }
                }
            } else if (!glass) {
                group.forEach { section ->
                    item(section) {
                        val (res, num, icon) = meta(section)
                        Row(
                            Modifier.fillMaxWidth().clickable { nav.go("list/$section") }
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ShortcutIcon(icon, Modifier.size(if (style.compact) 45.dp else 66.dp).clip(RoundedCornerShape(radius)))
                            Column(Modifier.weight(1f).padding(start = 13.dp)) {
                                Label(stringResource(res), 16, White, FontWeight.Bold)
                                Label(stringResource(R.string.count, num), 13, Quiet, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
            } else {
                item("collections-" + group.joinToString("-")) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(if (style.mode == "bento") 10.dp else 8.dp)
                    ) {
                        val rows = when (group.size) {
                            2 -> listOf(group)
                            else -> listOf(listOf(group.first())) + group.drop(1).chunked(2)
                        }
                        rows.forEach { rowItems ->
                            if (rowItems.size == 1) {
                                val section = rowItems.first()
                                val (res, num, icon) = meta(section)
                                val accent = collectionAccent(icon)
                                val previewArts = if (section == "likes") lib.likes.take(3) else emptyList()
                                Row(
                                    Modifier.fillMaxWidth()
                                        .frost(18.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                                        .border(1.dp, if (style.mode == "bento") bentoHairline() else accent.copy(0.22f), RoundedCornerShape(18.dp))
                                        .pressClick(0.98f) { nav.go("list/$section") }
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CollectionBadge(icon, Modifier.size(44.dp), 12.dp)
                                    Column(Modifier.weight(1f).padding(horizontal = 13.dp)) {
                                        Label(stringResource(res), 16, White, FontWeight.Bold)
                                        Label(stringResource(R.string.count, num), 12, Quiet, modifier = Modifier.padding(top = 2.dp))
                                    }
                                    if (previewArts.isNotEmpty()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy((-8).dp), modifier = Modifier.padding(end = 6.dp)) {
                                            previewArts.forEach { song ->
                                                Box(
                                                    Modifier.size(28.dp)
                                                        .clip(CircleShape)
                                                        .border(1.5.dp, Ink, CircleShape)
                                                ) {
                                                    Cover(song, Modifier.matchParentSize(), 14.dp)
                                                }
                                            }
                                        }
                                    }
                                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(19.dp), tint = Quiet)
                                }
                            } else {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (style.mode == "bento") 10.dp else 8.dp)) {
                                    rowItems.forEach { section ->
                                        val (res, num, icon) = meta(section)
                                        Row(
                                            Modifier.weight(1f)
                                                .frost(15.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                                                .pressClick(0.97f) { nav.go("list/$section") }
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            CollectionBadge(icon, Modifier.size(34.dp), 10.dp)
                                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                                val label = if (section == "history") R.string.history_short else res
                                                Label(stringResource(label), 13, White, FontWeight.SemiBold, lines = 2)
                                                Label(stringResource(R.string.count, num), 11, Quiet, modifier = Modifier.padding(top = 1.dp))
                                            }
                                        }
                                    }
                                    if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
        item("stats-and-device") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .frost(16.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                        .border(1.dp, Lilac.copy(0.28f), RoundedCornerShape(16.dp))
                        .pressClick(0.98f) { nav.go("stats") }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(11.dp))
                            .background(Lilac.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.BarChart, null, Modifier.size(20.dp), tint = Lilac)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Label(stringResource(R.string.stats_title), 15, White, FontWeight.Bold)
                        Label(stringResource(R.string.stats_wrapped_sub), 12, Quiet, modifier = Modifier.padding(top = 1.dp))
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(19.dp), tint = Quiet)
                }
                Row(
                    Modifier.fillMaxWidth()
                        .frost(16.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                        .pressClick(0.98f) { nav.go("list/local") }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(11.dp))
                            .background(Lilac.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.FolderOpen, null, Modifier.size(20.dp), tint = Lilac)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Label(stringResource(R.string.local_music), 15, White, FontWeight.SemiBold)
                        Label(
                            stringResource(R.string.count, localTracks.size),
                            12,
                            Quiet,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(19.dp), tint = Quiet)
                }
            }
        }
    }
}

@Composable private fun MixCover(songs: List<Track>, mod: Modifier) {
    MixArtwork(songs.firstOrNull(), mod, thumbRadius)
}

private enum class LikesSort(val labelRes: Int) {
    RECENT(R.string.likes_sort_recent),
    ARTIST(R.string.likes_sort_artist),
    TITLE(R.string.likes_sort_title),
    FREQUENT(R.string.likes_sort_frequent)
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
    val localTracks by model.localTracks.collectAsStateWithLifecycle()
    val localScanning by model.localScanning.collectAsStateWithLifecycle()
    val personalMixes by model.personalMixes.collectAsStateWithLifecycle()
    val radar by model.discoveryRadar.collectAsStateWithLifecycle()
    val smartPlaylists by model.allSmartPlaylists.collectAsStateWithLifecycle()
    val playEvents by model.playEvents.collectAsStateWithLifecycle()
    val trackFeatures by model.trackFeatures.collectAsStateWithLifecycle()
    val analyzingLikes by model.analyzingLikes.collectAsStateWithLifecycle()
    val style = look
    val isLikes = key == "likes"
    val isLocal = key == "local"
    var localPermGranted by remember { mutableStateOf(model.hasLocalAudioPermission()) }
    val localPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        localPermGranted = granted || model.hasLocalAudioPermission()
        if (localPermGranted) model.refreshLocalAudio()
    }
    LaunchedEffect(isLocal, localPermGranted) {
        if (isLocal && localPermGranted && localTracks.isEmpty() && !localScanning) {
            model.refreshLocalAudio()
        }
    }
    val mix = lib.mixes.find { it.id == key }
    val personalMix = personalMixes.find { it.id == key }
    val isSmart = key.startsWith("smart:")
    val smartId = if (isSmart) key.removePrefix("smart:") else ""
    val smartPlaylist = if (isSmart) smartPlaylists.find { it.id == smartId } else null
    val isSavableVirtual = personalMix != null || key == "radar" || smartPlaylist != null
    val collection = remote.takeIf { key == "remote" }
    val (title, rawSongs) = when {
        personalMix != null -> stringResource(personalMix.titleRes) to personalMix.tracks
        smartPlaylist != null -> {
            val sTitle = if (smartPlaylist.builtIn && smartPlaylist.nameRes != 0) stringResource(smartPlaylist.nameRes) else smartPlaylist.name
            val sTracks = evaluateSmartPlaylist(smartPlaylist.rule, lib, localTracks, playEvents, trackFeatures)
            sTitle to sTracks
        }
        key == "radar" -> stringResource(R.string.discovery_radar) to radar
        key == "daily" -> stringResource(R.string.daily) to daily
        key == "chart" -> stringResource(R.string.popular_now) to feed.items
        key == "likes" -> stringResource(R.string.likes) to lib.likes
        key == "local" -> stringResource(R.string.local_music) to localTracks
        key == "offline" -> stringResource(R.string.downloads) to
            (lib.downloads + progress.keys).mapNotNull(lib.byId::get)
        key == "history" -> stringResource(R.string.history) to lib.recent
        key == "frequent" -> stringResource(R.string.frequent) to lib.frequent
        key == "similar" -> stringResource(R.string.similar) to similar
        key == "remote" -> collection?.title.orEmpty() to collection?.items.orEmpty()
        else -> mix?.name.orEmpty() to lib.entries(key)
    }

    var likesQuery by rememberSaveable { mutableStateOf("") }
    var likesSortId by rememberSaveable { mutableStateOf(LikesSort.RECENT.name) }
    var selectedMoodId by rememberSaveable { mutableStateOf("") }
    var selectedGenre by rememberSaveable { mutableStateOf("") }
    var selectedFolder by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }

    val likesSort = LikesSort.entries.firstOrNull { it.name == likesSortId } ?: LikesSort.RECENT
    val selectedMood = selectedMoodId.takeIf { it.isNotEmpty() }?.let(TrackMood::fromId)

    val moodCounts = remember(rawSongs, trackFeatures, isLikes) {
        if (!isLikes) emptyMap()
        else buildMap<TrackMood, Int> {
            rawSongs.forEach { song ->
                val feat = trackFeatures[song.id] ?: model.quickTrackFeatures(song)
                feat.moodSet().forEach { m -> put(m, (get(m) ?: 0) + 1) }
            }
        }
    }
    val topGenres = remember(rawSongs, trackFeatures, isLikes) {
        if (!isLikes) emptyList()
        else rawSongs.mapNotNull { song ->
            val feat = trackFeatures[song.id] ?: model.quickTrackFeatures(song)
            feat.genre.trim().takeIf { it.isNotBlank() }
        }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }
            .take(5)
            .map { it.key }
    }
    val playCounts = remember(lib.rows, isLikes) {
        if (!isLikes) emptyMap() else lib.rows.associate { it.track.id to it.plays }
    }
    val localFolders = remember(rawSongs, isLocal) {
        if (!isLocal) emptyList()
        else rawSongs.mapNotNull { it.folder.takeIf { f -> f.isNotBlank() } }
            .groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key to it.value }
    }
    val songs = remember(rawSongs, trackFeatures, isLikes, isLocal, likesQuery, likesSort, selectedMood, selectedGenre, selectedFolder, playCounts) {
        when {
            isLocal -> {
                val q = normalized(likesQuery)
                rawSongs.filter { song ->
                    val folderOk = selectedFolder.isEmpty() || song.folder.equals(selectedFolder, ignoreCase = true)
                    val queryOk = q.isEmpty() ||
                        normalized(song.title).contains(q) ||
                        normalized(song.artist).contains(q) ||
                        normalized(song.album).contains(q)
                    folderOk && queryOk
                }
            }
            !isLikes -> rawSongs
            else -> {
                val q = normalized(likesQuery)
                val filtered = rawSongs.filter { song ->
                    val feat = trackFeatures[song.id] ?: model.quickTrackFeatures(song)
                    val moodOk = selectedMood == null || selectedMood in feat.moodSet()
                    val genreOk = selectedGenre.isEmpty() || feat.genre.equals(selectedGenre, ignoreCase = true)
                    val queryOk = q.isEmpty() ||
                        normalized(song.title).contains(q) ||
                        normalized(song.artist).contains(q)
                    moodOk && genreOk && queryOk
                }
                when (likesSort) {
                    LikesSort.RECENT -> filtered
                    LikesSort.ARTIST -> filtered.sortedBy { it.artist.lowercase() }
                    LikesSort.TITLE -> filtered.sortedBy { it.title.lowercase() }
                    LikesSort.FREQUENT -> filtered.sortedByDescending { playCounts[it.id] ?: 0 }
                }
            }
        }
    }

    val badgeId = when (key) {
        "likes" -> 1
        "offline" -> 2
        "history" -> 3
        else -> 0
    }
    val artist = collection?.hit?.takeIf { it.kind == Kind.ARTIST }
    val albumHit = collection?.hit?.takeIf { it.kind == Kind.ALBUM }
    val artistAlbums = if (artist != null) collection.albums else emptyList()
    val goBack: () -> Unit = {
        if (key != "remote" || !model.popRemote()) nav.back()
    }
    BackHandler(enabled = key == "remote" && model.canPopRemote()) {
        model.popRemote()
    }
    val heroSubtitle = when {
        artist != null -> null
        albumHit != null -> listOfNotNull(
            albumHit.by.takeIf { it.isNotBlank() },
            albumHit.year.takeIf { it.isNotBlank() },
            stringResource(R.string.count, songs.size)
        ).joinToString(" · ")
        else -> stringResource(R.string.count, songs.size)
    }
    val rightButtons: @Composable RowScope.() -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (mix != null) {
                val pinned = mix.id in style.pins
                DeckButton(Icons.Rounded.PushPin, if (pinned) R.string.unpin else R.string.pin,
                    active = pinned, size = 38.dp, shape = 13.dp) {
                    model.edit { appearance(style.copy(pins = if (pinned) style.pins - mix.id else (listOf(mix.id) + style.pins).take(8))) }
                }
                DeckButton(Icons.Rounded.Edit, R.string.rename, size = 38.dp, shape = 13.dp) { nav.overlay(Overlay.Edit(mix)) }
                DeckButton(Icons.Rounded.DeleteOutline, R.string.delete, size = 38.dp, shape = 13.dp) {
                    nav.overlay(Overlay.Delete(mix, fromDetail = true))
                }
            } else if (key == "daily" || key == "mix_daily") {
                DeckButton(Icons.Rounded.Refresh, R.string.wave_reload, size = 38.dp, shape = 13.dp) {
                    model.refreshDaily()
                }
                if (rawSongs.isNotEmpty()) {
                    DeckButton(Icons.Rounded.LibraryAdd, R.string.save_playlist, active = true, size = 38.dp, shape = 13.dp) {
                        model.playlist(title, rawSongs)
                    }
                }
            } else if (key == "radar") {
                DeckButton(Icons.Rounded.Refresh, R.string.wave_reload, size = 38.dp, shape = 13.dp) {
                    model.refreshRadar(force = true)
                }
                if (rawSongs.isNotEmpty()) {
                    DeckButton(Icons.Rounded.LibraryAdd, R.string.save_playlist, active = true, size = 38.dp, shape = 13.dp) {
                        model.playlist(title, rawSongs)
                    }
                }
            } else if (isSavableVirtual) {
                if (rawSongs.isNotEmpty()) {
                    DeckButton(Icons.Rounded.LibraryAdd, R.string.save_playlist, active = true, size = 38.dp, shape = 13.dp) {
                        model.playlist(title, rawSongs)
                    }
                }
                if (smartPlaylist != null && !smartPlaylist.builtIn) {
                    DeckButton(Icons.Rounded.DeleteOutline, R.string.delete, size = 38.dp, shape = 13.dp) {
                        model.deleteSmartPlaylist(smartPlaylist.id)
                        nav.back()
                    }
                }
            } else if (isLocal && localPermGranted) {
                DeckButton(Icons.Rounded.Refresh, R.string.wave_reload, size = 38.dp, shape = 13.dp) {
                    model.refreshLocalAudio()
                }
            } else if (key == "remote" && rawSongs.isNotEmpty()) {
                DeckButton(Icons.Rounded.LibraryAdd, R.string.save_playlist, active = true, size = 38.dp, shape = 13.dp) {
                    model.playlist(title, rawSongs)
                }
            }
        }
    }
    if (isLocal && !localPermGranted) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TitleBar(title, true, onBack = goBack, right = rightButtons)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(Lilac.copy(0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.size(28.dp), tint = Lilac)
                }
                Label(stringResource(R.string.local_permission_title), 17, White, FontWeight.Bold)
                Label(stringResource(R.string.local_permission_detail), 13, Quiet, lines = 3)
                Spacer(Modifier.height(4.dp))
                Pill(stringResource(R.string.local_permission_grant), true, Icons.Rounded.LockOpen) {
                    localPermLauncher.launch(model.localAudio.permissionName)
                }
            }
        }
    } else if (collection?.loading == true || collection?.issue != null || (isLocal && localScanning && rawSongs.isEmpty()) || (rawSongs.isEmpty() && artistAlbums.isEmpty())) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            TitleBar(title, true, onBack = goBack, right = rightButtons)
            when {
                collection?.loading == true || (isLocal && localScanning) -> Loading()
                collection?.issue != null -> Notice(Icons.Rounded.CloudOff, collection.issue) { model.retryRemote() }
                else -> Notice(Icons.Rounded.MusicNote, when (key) {
                    "likes" -> R.string.no_likes
                    "local" -> R.string.local_empty
                    "offline" -> R.string.no_downloads
                    "history", "frequent" -> R.string.no_history
                    "radar" -> R.string.radar_empty
                    "remote" -> R.string.no_results
                    else -> if (isSmart) R.string.smart_empty else R.string.no_tracks
                })
            }
        }
    } else {
        val listState = rememberLazyListState()
        var highlightedId by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(key, collection?.hit?.id, collection?.focusTrackId, collection?.loading) {
            if (key == "remote" && collection != null && !collection.loading && collection.focusTrackId != null) {
                val targetId = collection.focusTrackId
                val idx = songs.indexOfFirst { it.id == targetId }
                model.clearRemoteFocus()
                if (idx >= 0) {
                    highlightedId = targetId
                    val itemIdx = remoteTrackListIndex(idx, songs.size, artist != null && artistAlbums.isNotEmpty())
                    if (itemIdx >= 0) {
                        if (style.motion) listState.animateScrollToItem(itemIdx, -140)
                        else listState.scrollToItem(itemIdx, -140)
                    }
                    kotlinx.coroutines.delay(2400L)
                    if (highlightedId == targetId) highlightedId = null
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = LocalBottom.current + 18.dp)) {
            item("hero") {
                CollectionHero(
                    title = title,
                    subtitle = heroSubtitle,
                    songs = songs,
                    accentOverride = if (badgeId != 0) collectionAccent(badgeId) else null,
                    badgeId = badgeId,
                    artist = artist,
                    playLabel = R.string.play_all,
                    showDownload = key != "offline" && !isLocal,
                    onBack = goBack,
                    rightActions = rightButtons
                )
            }
            if (songs.size >= 3) {
                item("dj-mix-order") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Pill(
                            text = stringResource(R.string.dj_order_action),
                            selected = false,
                            icon = Icons.Rounded.GraphicEq
                        ) {
                            model.playWithDjOrder(songs)
                        }
                    }
                }
            }
            if (isLocal && localFolders.isNotEmpty()) {
                item("local-folders") {
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Pill(stringResource(R.string.local_all_folders), selectedFolder.isEmpty()) {
                            selectedFolder = ""
                        }
                        localFolders.forEach { (folder, count) ->
                            Pill("$folder · $count", selectedFolder.equals(folder, ignoreCase = true)) {
                                selectedFolder = if (selectedFolder.equals(folder, ignoreCase = true)) "" else folder
                            }
                        }
                    }
                }
            }
            if (isLikes) {
                item("likes-filters") {
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                Modifier.weight(1f).height(42.dp).frost(14.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = Quiet)
                                Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                    if (likesQuery.isEmpty()) {
                                        Label(stringResource(R.string.likes_search), 13, Quiet.copy(0.7f))
                                    }
                                    BasicTextField(
                                        value = likesQuery,
                                        onValueChange = { likesQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(color = White, fontFamily = uiFont, fontSize = 13.sp),
                                        cursorBrush = SolidColor(Lilac),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (likesQuery.isNotEmpty()) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.clear),
                                        tint = Quiet,
                                        modifier = Modifier.size(17.dp).clickable { likesQuery = "" }
                                    )
                                }
                            }
                            Box {
                                Row(
                                    Modifier.height(42.dp).frost(14.dp, base = if (style.mode == "bento") Panel else lerp(Ink, Panel, .55f))
                                        .clickable { sortMenu = true }
                                        .padding(horizontal = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Sort, null, Modifier.size(17.dp), tint = Lilac)
                                    Label(stringResource(likesSort.labelRes), 12, White, FontWeight.SemiBold, lines = 1)
                                }
                                DropdownMenu(
                                    expanded = sortMenu,
                                    onDismissRequest = { sortMenu = false },
                                    containerColor = Panel
                                ) {
                                    LikesSort.entries.forEach { opt ->
                                        DropdownMenuItem(
                                            text = { Label(stringResource(opt.labelRes), 14, if (opt == likesSort) Lilac else White) },
                                            trailingIcon = { if (opt == likesSort) Icon(Icons.Rounded.Check, null, tint = Lilac) },
                                            onClick = { likesSortId = opt.name; sortMenu = false }
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            Modifier.fillMaxWidth()
                                .then(if (style.mode == "bento") Modifier.edgeFade(16.dp) else Modifier)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val allSelected = selectedMood == null && selectedGenre.isEmpty()
                            Pill(stringResource(R.string.all), allSelected) {
                                selectedMoodId = ""
                                selectedGenre = ""
                            }
                            TrackMood.entries.forEach { mood ->
                                val count = moodCounts[mood] ?: 0
                                if (count > 0 || selectedMood == mood) {
                                    val label = if (count > 0) "${stringResource(moodLabelRes(mood))} · $count"
                                    else stringResource(moodLabelRes(mood))
                                    Pill(
                                        text = label,
                                        selected = selectedMood == mood,
                                        icon = moodIcon(mood)
                                    ) {
                                        selectedMoodId = if (selectedMood == mood) "" else mood.id
                                    }
                                }
                            }
                            topGenres.forEach { g ->
                                Pill(text = g, selected = selectedGenre.equals(g, ignoreCase = true)) {
                                    selectedGenre = if (selectedGenre.equals(g, ignoreCase = true)) "" else g
                                }
                            }
                        }

                        analyzingLikes?.let { (done, total) ->
                            if (total > 0) {
                                Row(
                                    Modifier.padding(horizontal = 16.dp)
                                        .clip(CircleShape)
                                        .background(Lilac.copy(0.12f))
                                        .border(1.dp, Lilac.copy(0.28f), CircleShape)
                                        .padding(horizontal = 11.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    CircularProgressIndicator(Modifier.size(12.dp), color = Lilac, strokeWidth = 1.6.dp)
                                    Label(stringResource(R.string.likes_analyzing, done, total), 11, Lilac, FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
            if (artist != null && artistAlbums.isNotEmpty()) {
                val topSongs = songs.take(5)
                val restSongs = songs.drop(5)
                if (topSongs.isNotEmpty()) {
                    item("artist-top-header") {
                        Section(stringResource(R.string.artist_top_tracks))
                    }
                }
                itemsIndexed(topSongs) { i, song ->
                    TrackRow(song, rank = i + 1, highlighted = song.id == highlightedId) { model.player.play(songs, i) }
                }
                item("artist-albums") {
                    Section(stringResource(R.string.artist_albums))
                    LazyRow(
                        modifier = if (style.mode == "bento") Modifier.fillMaxWidth().edgeFade(16.dp) else Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(artistAlbums, key = Hit::id) { alb ->
                            Column(
                                Modifier.width(138.dp).pressClick(0.95f) {
                                    model.open(alb, push = true)
                                }
                            ) {
                                Box(Modifier.size(138.dp)) {
                                    Cover(alb.art, Modifier.matchParentSize(), 14.dp, alb.id)
                                    Box(Modifier.matchParentSize().border(1.dp, White.copy(.12f), RoundedCornerShape(14.dp)))
                                }
                                Label(alb.name, 14, White, FontWeight.SemiBold, lines = 2, modifier = Modifier.padding(top = 8.dp))
                                val meta = listOfNotNull(
                                    alb.year.takeIf { it.isNotBlank() },
                                    alb.trackCount.takeIf { it > 0 }?.let { stringResource(R.string.count, it.toInt()) }
                                ).joinToString(" · ")
                                if (meta.isNotBlank()) {
                                    Label(meta, 11, Quiet, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                }
                if (restSongs.isNotEmpty()) {
                    item("artist-more-header") {
                        Section(stringResource(R.string.artist_more_tracks))
                    }
                    itemsIndexed(restSongs) { idx, song ->
                        val realIndex = idx + 5
                        TrackRow(song, highlighted = song.id == highlightedId) { model.player.play(songs, realIndex) }
                    }
                }
            } else if (isLikes && songs.isEmpty()) {
                item("likes-empty-filter") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Notice(Icons.Rounded.FilterAltOff, R.string.likes_no_matches)
                        Pill(stringResource(R.string.likes_reset_filters), true) {
                            likesQuery = ""
                            selectedMoodId = ""
                            selectedGenre = ""
                        }
                    }
                }
            } else {
                itemsIndexed(songs) { i, song ->
                    TrackRow(song, mix = mix?.id, index = i, rank = if (albumHit != null) i + 1 else null, highlighted = song.id == highlightedId) { model.player.play(songs, i) }
                }
            }
        }
    }
}

@Composable internal fun SettingsScreen() {
    val model = vm
    val nav = actions
    val context = LocalContext.current
    val prefs by model.prefs.collectAsStateWithLifecycle()
    val updateState by model.updateState.collectAsStateWithLifecycle()
    val used by model.cache.collectAsStateWithLifecycle()
    val disliked by model.dislikedTracks.collectAsStateWithLifecycle()
    val ytSignedIn by model.youtubeSignedIn.collectAsStateWithLifecycle()
    val spSignedIn by model.spotifySignedIn.collectAsStateWithLifecycle()
    val spName by model.spotifyProfile.collectAsStateWithLifecycle()
    var restore by remember { mutableStateOf<Uri?>(null) }
    var confirmResetWave by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        it?.let { model.backup(it, false) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restore = it }
    LaunchedEffect(prefs.gb) { model.refreshCache() }
    Column(Modifier.fillMaxSize()) {
        TitleBar(stringResource(R.string.settings), true)
        Column(
            Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = LocalBottom.current + 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            val style = look
            Column(Modifier.fillMaxWidth().frost(18.dp, base = lerp(Ink, Panel, .55f))) {
                MenuLine(
                    Icons.Rounded.Palette,
                    stringResource(R.string.appearance),
                    stringResource(R.string.appearance_hint),
                    end = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet) }
                ) { nav.go("appearance") }
                RowDivider()
                MenuLine(
                    Icons.Rounded.Widgets,
                    stringResource(R.string.widget_studio_title),
                    stringResource(R.string.widget_studio_hint),
                    end = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet) }
                ) { nav.go("widgets") }
                if (style.mode == "bento") {
                    RowDivider()
                    Box(Modifier.testTag("settings-bento-tactile")) {
                        MenuLine(
                            Icons.Rounded.Layers,
                            stringResource(R.string.bento_tactile),
                            stringResource(R.string.bento_tactile_info),
                            end = {
                                GlassSwitch(style.tactile, { checked ->
                                    model.edit { appearance(style.copy(tactile = checked)) }
                                })
                            }
                        ) { model.edit { appearance(style.copy(tactile = !style.tactile)) } }
                    }
                }
                if (!style.visible("nav", "search")) {
                    RowDivider()
                    MenuLine(Icons.Rounded.Search, stringResource(R.string.search)) { nav.go("search") }
                }
                if (!style.visible("nav", "library")) {
                    RowDivider()
                    MenuLine(Icons.Rounded.LibraryMusic, stringResource(R.string.library)) { nav.go("library") }
                }
            }

            SettingsSection(R.string.my_wave) {
                MenuLine(
                    Icons.Rounded.ThumbDownOffAlt,
                    stringResource(R.string.wave_dislikes),
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (disliked.isNotEmpty()) StatusBadge(disliked.size.toString(), true)
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet)
                        }
                    }
                ) { nav.overlay(Overlay.WaveDislikes) }
                RowDivider()
                MenuLine(
                    Icons.Rounded.RestartAlt,
                    stringResource(R.string.wave_reset_taste),
                    tint = Pink
                ) { confirmResetWave = true }
            }

            SettingsSection(R.string.settings_playback) {
                MenuLine(
                    Icons.Rounded.GraphicEq,
                    stringResource(R.string.sound_studio),
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusBadge(
                                stringResource(if (prefs.tone.hasActiveAudioFx) R.string.settings_on else R.string.settings_off),
                                prefs.tone.hasActiveAudioFx
                            )
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet)
                        }
                    }
                ) { nav.overlay(Overlay.Eq) }
                RowDivider()
                MenuLine(
                    Icons.Rounded.Equalizer,
                    stringResource(R.string.loudness_normalize),
                    stringResource(R.string.loudness_normalize_info),
                    end = {
                        GlassSwitch(prefs.tone.normalize, { checked ->
                            model.edit { tone(prefs.tone.copy(normalize = checked)) }
                        })
                    }
                ) { model.edit { tone(prefs.tone.copy(normalize = !prefs.tone.normalize)) } }
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val mode = prefs.crossfadeMode
                    val modeBadge = when (mode) {
                        app.regalia.data.CrossfadeMode.OFF -> stringResource(R.string.crossfade_off)
                        app.regalia.data.CrossfadeMode.SMART -> stringResource(R.string.smart_mix_mode_smart)
                        app.regalia.data.CrossfadeMode.CLUB_DJ -> stringResource(R.string.smart_mix_mode_dj)
                        app.regalia.data.CrossfadeMode.SMOOTH -> stringResource(R.string.smart_mix_mode_smooth)
                        app.regalia.data.CrossfadeMode.MANUAL -> stringResource(R.string.crossfade_seconds, prefs.crossfadeSec.coerceAtLeast(2))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.SyncAlt, null, Modifier.size(20.dp), tint = Lilac)
                        Label(stringResource(R.string.smart_mix_title), 15, White, FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Text(
                            modeBadge,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (mode != app.regalia.data.CrossfadeMode.OFF) Lilac else Quiet
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    val modes = listOf(
                        app.regalia.data.CrossfadeMode.OFF,
                        app.regalia.data.CrossfadeMode.SMART,
                        app.regalia.data.CrossfadeMode.CLUB_DJ,
                        app.regalia.data.CrossfadeMode.SMOOTH,
                        app.regalia.data.CrossfadeMode.MANUAL
                    )
                    val modeLabels = listOf(
                        stringResource(R.string.crossfade_off),
                        stringResource(R.string.smart_mix_mode_smart),
                        stringResource(R.string.smart_mix_mode_dj),
                        stringResource(R.string.smart_mix_mode_smooth),
                        stringResource(R.string.smart_mix_mode_manual)
                    )
                    val modeIdx = modes.indexOf(mode).coerceAtLeast(0)
                    SegmentedControl(modeLabels, modeIdx) { selected ->
                        model.edit { crossfadeMode(modes[selected]) }
                    }
                    if (mode == app.regalia.data.CrossfadeMode.MANUAL) {
                        Spacer(Modifier.height(8.dp))
                        val cfOptions = app.regalia.data.MANUAL_CROSSFADE_OPTIONS
                        val cfLabels = cfOptions.map { sec -> stringResource(R.string.crossfade_seconds, sec) }
                        val cfIdx = cfOptions.indexOf(prefs.crossfadeSec).coerceAtLeast(0)
                        SegmentedControl(cfLabels, cfIdx) { selected ->
                            model.edit { crossfade(cfOptions[selected]) }
                        }
                    }
                    if (mode == app.regalia.data.CrossfadeMode.SMART) {
                        Spacer(Modifier.height(10.dp))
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
                        Label(stringResource(R.string.smart_mix_length_label), 12, Quiet, FontWeight.Medium, modifier = Modifier.padding(bottom = 6.dp))
                        SegmentedControl(lenLabels, lengths.indexOf(prefs.smartMixLength).coerceAtLeast(1)) { i ->
                            model.edit { smartMixLength(lengths[i]) }
                        }
                        Spacer(Modifier.height(8.dp))
                        val chars = listOf(
                            app.regalia.data.SmartMixCharacter.CLEAN,
                            app.regalia.data.SmartMixCharacter.CREATIVE
                        )
                        val charLabels = listOf(
                            stringResource(R.string.smart_mix_char_clean),
                            stringResource(R.string.smart_mix_char_creative)
                        )
                        Label(stringResource(R.string.smart_mix_char_label), 12, Quiet, FontWeight.Medium, modifier = Modifier.padding(bottom = 6.dp))
                        SegmentedControl(charLabels, chars.indexOf(prefs.smartMixCharacter).coerceAtLeast(0)) { i ->
                            model.edit { smartMixCharacter(chars[i]) }
                        }
                    }
                }
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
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
                        Icon(Icons.Rounded.HighQuality, null, Modifier.size(20.dp), tint = Lilac)
                        Label(stringResource(R.string.audio_quality_title), 15, White, FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Text(
                            qLabels[qModes.indexOf(prefs.audioQuality).coerceAtLeast(2)],
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Lilac
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    SegmentedControl(qLabels, qModes.indexOf(prefs.audioQuality).coerceAtLeast(2)) { i ->
                        model.edit { audioQuality(qModes[i]) }
                    }
                    if (prefs.audioQuality == app.regalia.data.AudioQuality.MAX_HQ) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            Modifier.fillMaxWidth().clickable { model.edit { preferYoutubeHq(!prefs.preferYoutubeHq) } }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                                Label(stringResource(R.string.prefer_yt_hq_title), 13, White, FontWeight.Medium)
                                Label(stringResource(R.string.prefer_yt_hq_info), 11, Quiet, lines = 2)
                            }
                            GlassSwitch(prefs.preferYoutubeHq, { model.edit { preferYoutubeHq(it) } })
                        }
                    }
                }
                if (prefs.crossfadeMode != app.regalia.data.CrossfadeMode.OFF) {
                    RowDivider()
                    MenuLine(
                        Icons.Rounded.Album,
                        stringResource(R.string.smart_mix_gapless_albums),
                        stringResource(R.string.smart_mix_gapless_albums_info),
                        end = {
                            GlassSwitch(prefs.gaplessAlbums, { checked ->
                                model.edit { gaplessAlbums(checked) }
                            })
                        }
                    ) { model.edit { gaplessAlbums(!prefs.gaplessAlbums) } }
                    RowDivider()
                    MenuLine(
                        Icons.Rounded.SkipNext,
                        stringResource(R.string.smart_mix_smooth_skip),
                        stringResource(R.string.smart_mix_smooth_skip_info),
                        end = {
                            GlassSwitch(prefs.smoothManualSkip, { checked ->
                                model.edit { smoothManualSkip(checked) }
                            })
                        }
                    ) { model.edit { smoothManualSkip(!prefs.smoothManualSkip) } }
                }
                RowDivider()
                MenuLine(
                    Icons.Rounded.AllInclusive,
                    stringResource(R.string.radio),
                    stringResource(R.string.radio_info),
                    end = { GlassSwitch(prefs.radio, { model.edit { radio(it) } }) }
                ) { model.edit { radio(!prefs.radio) } }
            }

            SettingsSection(R.string.settings_accounts) {
                MenuLine(
                    Icons.Rounded.SmartDisplay,
                    "YouTube",
                    stringResource(if (ytSignedIn) R.string.yt_signed_in else R.string.yt_sign_in_info),
                    tint = Color(0xFFFF5E62),
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusBadge(
                                stringResource(if (ytSignedIn) R.string.settings_connected else R.string.settings_not_connected),
                                ytSignedIn
                            )
                            Icon(
                                if (ytSignedIn) Icons.AutoMirrored.Rounded.Logout else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                null,
                                tint = Quiet,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                ) {
                    if (ytSignedIn) model.signOutYoutube() else nav.overlay(Overlay.YoutubeLogin)
                }
                RowDivider()
                MenuLine(
                    Icons.Rounded.LibraryMusic,
                    "Spotify",
                    if (spSignedIn) spName.ifBlank { stringResource(R.string.spotify_signed_in) }
                    else stringResource(R.string.spotify_sign_in_info),
                    tint = Color(0xFF1ED760),
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusBadge(
                                stringResource(if (spSignedIn) R.string.settings_connected else R.string.settings_not_connected),
                                spSignedIn
                            )
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet)
                        }
                    }
                ) {
                    if (spSignedIn) nav.go("spotify_import") else nav.overlay(Overlay.SpotifyLogin)
                }
                if (spSignedIn) {
                    RowDivider()
                    MenuLine(
                        Icons.AutoMirrored.Rounded.Logout,
                        stringResource(R.string.spotify_sign_out),
                        tint = Quiet
                    ) { model.signOutSpotify() }
                }
            }

            SettingsSection(R.string.language) {
                val current = AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-')
                val tags = listOf("", "ru", "en")
                val labels = listOf(stringResource(R.string.system), "Русский", "English")
                val idx = tags.indexOf(current).coerceAtLeast(0)
                Box(Modifier.padding(10.dp)) {
                    SegmentedControl(labels, idx) { selected ->
                        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags[selected]))
                    }
                }
            }

            SettingsSection(R.string.settings_storage) {
                val sizes = listOf(1, 2, 5)
                val labels = sizes.map { stringResource(R.string.gb, it) }
                val idx = sizes.indexOf(prefs.gb).coerceAtLeast(0)
                Box(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
                    SegmentedControl(labels, idx) { selected ->
                        model.edit { size(sizes[selected]) }
                    }
                }
                RowDivider(start = 16.dp)
                MenuLine(
                    Icons.Rounded.CleaningServices,
                    stringResource(R.string.clear_cache),
                    stringResource(R.string.cache_info),
                    end = {
                        Box(
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(White.copy(0.06f))
                                .border(1.dp, Edge, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                stringResource(R.string.mb, used shr 20),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = Quiet,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                ) { model.refreshCache(true) }
            }

            SettingsSection(R.string.data) {
                MenuLine(Icons.Rounded.IosShare, stringResource(R.string.export)) { export.launch("Regalia.json") }
                RowDivider()
                MenuLine(Icons.Rounded.FileOpen, stringResource(R.string.restore)) {
                    open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
            }

            SettingsSection(R.string.settings_updates) {
                MenuLine(
                    Icons.Rounded.CloudDownload,
                    stringResource(R.string.update_auto),
                    stringResource(R.string.update_auto_info),
                    end = { GlassSwitch(prefs.autoUpdate, { model.edit { autoUpdate(it) } }) }
                ) { model.edit { autoUpdate(!prefs.autoUpdate) } }
                RowDivider()
                val rel = updateState.release
                val currentVer = BuildConfig.VERSION_NAME
                val subtitle = when (updateState.phase) {
                    UpdatePhase.CHECKING -> stringResource(R.string.update_checking)
                    UpdatePhase.UP_TO_DATE -> stringResource(R.string.update_up_to_date, currentVer)
                    UpdatePhase.AVAILABLE -> stringResource(R.string.update_available, rel?.version.orEmpty())
                    UpdatePhase.DOWNLOADING -> stringResource(R.string.update_downloading, (updateState.progress * 100f).toInt())
                    UpdatePhase.READY -> stringResource(R.string.update_ready_sub, rel?.version.orEmpty())
                    UpdatePhase.ERROR -> stringResource(updateState.errorRes ?: R.string.update_check_failed)
                    UpdatePhase.IDLE -> stringResource(R.string.update_version, currentVer)
                }
                val badgeText = when (updateState.phase) {
                    UpdatePhase.AVAILABLE -> stringResource(R.string.update_badge_new)
                    UpdatePhase.READY -> stringResource(R.string.update_badge_ready)
                    else -> null
                }
                MenuLine(
                    Icons.Rounded.SystemUpdate,
                    stringResource(R.string.update_check),
                    subtitle,
                    end = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            when {
                                updateState.phase == UpdatePhase.CHECKING ->
                                    CircularProgressIndicator(Modifier.size(16.dp), color = Lilac, strokeWidth = 2.dp)
                                badgeText != null -> StatusBadge(badgeText, true)
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Quiet)
                        }
                    }
                ) {
                    when (updateState.phase) {
                        UpdatePhase.READY -> model.installUpdate(context)
                        UpdatePhase.AVAILABLE -> model.downloadUpdate()
                        UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING -> Unit
                        else -> model.checkForUpdates(manual = true)
                    }
                }
                if (updateState.phase == UpdatePhase.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { updateState.progress },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
                            .height(4.dp).clip(CircleShape),
                        color = Lilac,
                        trackColor = White.copy(.12f)
                    )
                }
            }
        }
    }
    restore?.let { uri ->
        GlassDialog(
            title = stringResource(R.string.restore_title),
            onDismiss = { restore = null },
            confirmLabel = stringResource(R.string.restore),
            onConfirm = { model.backup(uri, true); restore = null }
        ) {
            Label(stringResource(R.string.restore_note), 14, Quiet, lines = 4)
        }
    }
    if (confirmResetWave) {
        GlassDialog(
            title = stringResource(R.string.wave_reset_title),
            onDismiss = { confirmResetWave = false },
            confirmLabel = stringResource(R.string.reset),
            destructive = true,
            onConfirm = { model.resetWaveTaste(); confirmResetWave = false }
        ) {
            Label(stringResource(R.string.wave_reset_note), 14, Quiet, lines = 4)
        }
    }
}
