package app.regalia.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.*
import coil.compose.AsyncImage

@Composable internal fun Avatar() {
    val nav = actions
    val style = look
    val context = LocalContext.current
    val branded=style.profile=="Regalia" && style.avatar.isEmpty()
    val tint=if(style.mode=="spotify") Color(0xFFB49BCB) else Lilac
    Box(Modifier.size(35.dp).clip(CircleShape).background(if(branded) Color(0xFFF5F6F9) else tint)
        .clickable(onClickLabel=stringResource(R.string.settings)) { nav.go("settings") },
        contentAlignment=Alignment.Center) {
        if (branded) Image(androidx.compose.ui.res.painterResource(R.drawable.ic_regalia),null,Modifier.matchParentSize())
        else Label(style.profile.take(1).uppercase(),17,tint.contrast(),FontWeight.Bold)
        if(style.avatar.isNotBlank()) AsyncImage(AppearanceFiles.file(context,style.avatar),null,
            Modifier.matchParentSize(),contentScale=ContentScale.Crop)
    }
}

@Composable internal fun MobileHeading(title: Int, extra: @Composable RowScope.() -> Unit = {}) {
    val nav = actions
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=8.dp,top=16.dp,bottom=15.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Avatar()
        Label(stringResource(title),24,White,FontWeight.ExtraBold,modifier=Modifier.weight(1f).padding(start=12.dp))
        extra()
        Action(Icons.Outlined.Settings,R.string.settings,size=24.dp) { nav.go("settings") }
    }
}

@Composable internal fun MusicHome() {
    if (look.mode == "bento") { BentoHome(); return }
    val model = vm
    val nav = actions
    val style = look
    val lib by model.library.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    val similar by model.similar.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    val radar by model.discoveryRadar.collectAsStateWithLifecycle()
    val radarLoading by model.radarLoading.collectAsStateWithLifecycle()
    val personalMixes by model.personalMixes.collectAsStateWithLifecycle()
    val bottom = LocalBottom.current
    val wave = style.mode=="wave"
    val art = style.mode=="art"
    var tab by rememberSaveable(style.mode) { mutableIntStateOf(0) }
    val chart = feed.items
    val pages = listOf(R.string.all,R.string.music,R.string.playlists)
    val listState = rememberLazyListState()
    LaunchedEffect(tab) { listState.scrollToItem(0) }
    Column(Modifier.fillMaxSize().then(if (art) Modifier else Modifier.statusBarsPadding())) {
        if (wave) DesktopHeader() else if (!art) Row(Modifier.fillMaxWidth().padding(start=16.dp,end=7.dp,top=13.dp,bottom=13.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                pages.forEachIndexed { i,title ->
                    Box(Modifier.clip(CircleShape).background(if(tab==i) Lilac else White.copy(.095f))
                        .clickable { tab=i }.padding(horizontal=14.dp,vertical=9.dp)) {
                        Label(stringResource(title),13,if(tab==i) AccentDark else White,FontWeight.Medium)
                    }
                }
            }
            Action(Icons.Outlined.Search,R.string.search,size=23.dp) { model.focusSearch.value=true; nav.go("search") }
            Action(Icons.Outlined.Tune,R.string.appearance,size=23.dp) { nav.go("appearance") }
        }
        LazyColumn(Modifier.fillMaxSize(),state=listState,contentPadding=PaddingValues(bottom=bottom+16.dp)) {
            if (art) item("hero") { DailyHero() }
            if (wave && style.showDeck) item("deck") { WaveDeck(daily) }
            if (tab != 2) item("aura-dj-strip") {
                val djRunning by model.djActive.collectAsStateWithLifecycle()
                val waveRunning by model.waveActive.collectAsStateWithLifecycle()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        Modifier.weight(1f).frost(15.dp, selected = waveRunning)
                            .pressClick(0.96f) { nav.go("wave") }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(19.dp), tint = Lilac)
                        Column(Modifier.weight(1f)) {
                            Label(stringResource(R.string.my_wave), 13, White, FontWeight.Bold, lines = 1)
                            Label(stringResource(if (waveRunning) R.string.bento_live else R.string.bento_ready), 10, Quiet, lines = 1)
                        }
                    }
                    Row(
                        Modifier.weight(1f).frost(15.dp, selected = djRunning)
                            .pressClick(0.96f) { nav.go("dj") }
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Icon(Icons.Rounded.GraphicEq, null, Modifier.size(19.dp), tint = Lilac)
                        Column(Modifier.weight(1f)) {
                            Label(stringResource(R.string.dj_title), 13, White, FontWeight.Bold, lines = 1)
                            Label(stringResource(if (djRunning) R.string.dj_live else R.string.dj_subtitle), 10, Quiet, lines = 1)
                        }
                    }
                }
            }
            val visible = style.home.filter { it != "popular" && style.visible("home",it) && when {
                wave || art -> true
                tab==2 -> it in listOf("shortcuts","daily","likes")
                tab==1 -> it!="shortcuts"
                else -> true
            } }
            if (visible.isEmpty() || (tab==2 && !wave && !art && lib.mixes.isEmpty() && visible==listOf("likes") && lib.likes.isEmpty()))
                item("empty-tab") { Notice(Icons.Rounded.LibraryMusic,R.string.no_playlists) }
            visible.forEach { id ->
                when(id) {
                    "shortcuts" -> item("quick") { if (wave) DesktopShelf(lib,chart) else Shortcuts(lib,chart) }
                    "recent" -> if (lib.recent.isNotEmpty()) item(id) { Shelf(R.string.recent,lib.recent.take(10),"history") }
                    "daily" -> item(id) {
                        Column(Modifier.fillMaxWidth()) {
                            Section(stringResource(R.string.made_for))
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                itemsIndexed(personalMixes) { _, mix ->
                                    val lead = mix.tracks.firstOrNull()
                                    Column(Modifier.width(152.dp).clip(RoundedCornerShape(cardRadius.coerceAtMost(14.dp)))
                                        .clickable { nav.go("list/${mix.id}") }) {
                                        MixArtwork(lead, Modifier.size(152.dp), cardRadius.coerceAtMost(14.dp))
                                        Label(stringResource(mix.titleRes), 14, White, FontWeight.Bold, modifier = Modifier.padding(top = 7.dp))
                                        Label(stringResource(mix.subtitleRes), 11, Quiet, lines = 1, modifier = Modifier.padding(top = 2.dp))
                                    }
                                }
                            }
                        }
                    }
                    "similar" -> if (similar.isNotEmpty()) item(id) { Shelf(R.string.similar,similar,"similar") }
                    "frequent" -> if(lib.frequent.isNotEmpty()) item(id) { Shelf(R.string.frequent,lib.frequent.take(10),"frequent") }
                    "likes" -> if(lib.likes.isNotEmpty()) item(id) { Shelf(R.string.likes,lib.likes.take(10),"likes") }
                    "chart" -> {
                        item("radar-title") {
                            Section(stringResource(R.string.discovery_radar)) { nav.go("list/radar") }
                        }
                        if (radarLoading && radar.isEmpty()) items(4) { Skeleton() }
                        else if (radar.isEmpty()) item {
                            Notice(Icons.Rounded.AutoAwesome, R.string.radar_empty)
                        }
                        else itemsIndexed(radar.take(15), key = { _, track -> "radar-" + track.id }) { i, song ->
                            TrackRow(song, rank = i + 1, quickLike = true) { model.player.play(radar, i) }
                        }
                    }
                }
            }
            if (tab==2 && !wave && !art) items(lib.mixes,key={ "playlist-"+it.id }) { mix ->
                MenuLine(Icons.AutoMirrored.Rounded.QueueMusic,mix.name,stringResource(R.string.count,mix.tracks.size)) {
                    nav.go("list/" + mix.id)
                }
            }
        }
    }
}

private data class Shortcut(val title: String, val route: String, val image: String? = null,
                            val song: Track? = null, val icon: Int = 0)

@Composable private fun Shortcuts(lib: Library, chart: List<Track>) {
    val nav = actions
    val model = vm
    val style = look
    val cards = buildList {
        style.pins.mapNotNull { id -> lib.mixes.find { it.id==id } }.forEach { mix ->
            add(Shortcut(mix.name,"list/"+mix.id,lib.entries(mix.id).firstOrNull()?.art))
        }
        add(Shortcut(stringResource(R.string.likes),"list/likes",icon=1))
        add(Shortcut(stringResource(R.string.daily),"list/daily"))
        lib.recent.take(4).forEach { add(Shortcut(it.title,"",it.art,it)) }
        if (style.mode=="spotify" && chart.isNotEmpty()) chart.filterNot { it.preview }.take(4).forEach { add(Shortcut(it.title,"",it.art,it)) }
        moods.forEach { add(Shortcut(stringResource(it.title),"mood/"+it.id)) }
        if (lib.downloads.isNotEmpty()) add(Shortcut(stringResource(R.string.downloads),"list/offline",icon=2))
        chart.filterNot { it.preview }.take(2).forEach { add(Shortcut(it.title,"",it.art,it)) }
        add(Shortcut(stringResource(R.string.history),"list/history",icon=3))
        add(Shortcut(stringResource(R.string.downloads),"list/offline",icon=2))
    }.distinctBy { it.route.ifEmpty { it.song?.id.orEmpty() } }.take(style.rows*2)
    val daily by model.daily.collectAsStateWithLifecycle()
    val size = if (style.compact) 48.dp else 56.dp
    Column(Modifier.padding(horizontal=16.dp).padding(top=3.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        cards.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                row.forEach { c ->
                    Row(Modifier.weight(1f).height(size).clip(RoundedCornerShape(radius.coerceAtMost(14.dp)))
                        .background(Panel.copy(if(style.walls.isEmpty()) 1f else .82f))
                        .clickable {
                            when {
                                c.song!=null -> model.player.play(listOf(c.song))
                                c.route=="list/daily" && daily.isEmpty() -> model.playDaily()
                                else -> nav.go(c.route)
                            }
                        },verticalAlignment=Alignment.CenterVertically) {
                        if (c.icon!=0) ShortcutIcon(c.icon,Modifier.size(size))
                        else if(c.route=="list/daily") MixArtwork(daily.firstOrNull(),Modifier.size(size),0.dp)
                        else if(c.route.startsWith("mood/")) MixArtwork(mixLead(c.route.substringAfter('/')),Modifier.size(size),0.dp)
                        else Cover(c.image.orEmpty(),Modifier.size(size),0.dp)
                        Label(c.title,13,White,FontWeight.Bold,2,Modifier.weight(1f).padding(horizontal=9.dp))
                    }
                }
                if (row.size==1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable internal fun ShortcutIcon(id: Int, modifier: Modifier) {
    if (look.mode != "spotify") {
        CollectionBadge(id, modifier, corner = thumbRadius)
        return
    }
    val colors = when(id) {
        1 -> listOf(Color(0xFF450AF5),Color(0xFFBBE1D8))
        2 -> listOf(Color(0xFF00563A),Color(0xFF189170))
        else -> listOf(Color(0xFF452479),Color(0xFFD07270))
    }
    Box(modifier.background(Brush.linearGradient(colors)),contentAlignment=Alignment.Center) {
        Icon(when(id) { 1 -> Icons.Rounded.Favorite; 2 -> Icons.Rounded.Download; else -> Icons.Rounded.History },
            null,Modifier.fillMaxSize(.45f),tint=Color.White)
    }
}

internal fun collectionAccent(id: Int): Color = when (id) {
    1 -> Color(0xFFFF4F79)
    2 -> Color(0xFF22C58B)
    else -> Color(0xFF8B7BFF)
}

@Composable internal fun CollectionBadge(id: Int, modifier: Modifier, corner: Dp = 14.dp) {
    val accent = collectionAccent(id)
    val icon = when (id) {
        1 -> Icons.Rounded.Favorite
        2 -> Icons.Rounded.Download
        else -> Icons.Rounded.History
    }
    val light = Ink.luminance() > .5f
    val shape = RoundedCornerShape(corner)
    val base = if (light) lerp(Panel, accent, .14f) else lerp(Ink, accent, .20f)
    Box(
        modifier
            .clip(shape)
            .background(Brush.radialGradient(listOf(accent.copy(if (light) .26f else .34f), base)))
            .border(1.dp, Brush.linearGradient(listOf(accent.copy(.55f), accent.copy(.14f), accent.copy(.30f))), shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.fillMaxSize(.46f), tint = if (light) accent else lerp(accent, Color.White, .30f))
    }
}

@Composable private fun Mixes() {
    val nav = actions
    val side = look.shelf.dp
    val waveOrArt = look.mode != "spotify"
    val colors = listOf(Color(0xFFFFB073),Color(0xFFCAB6FF),Color(0xFFE9E9E9),Color(0xFFA8E48C))
    val info = listOf(R.string.mix_synth,R.string.mix_electro,R.string.mix_hip,R.string.mix_ambient)
    Section(stringResource(R.string.made_for))
    LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        itemsIndexed(moods) { i,mood ->
            val accent = colors[i]
            if (waveOrArt) {
                val lead = mixLead(mood.id)
                val pair = deckColors(lead)
                val artCorner = cardRadius.coerceAtMost(14.dp)
                val lightStrength = look.lightStrength()
                Column(
                    Modifier.width(side).frost(cardRadius).clickable { nav.go("mood/" + mood.id) }
                        .drawBehind {
                            if (lightStrength > 0) {
                                drawCircle(
                                    Brush.radialGradient(
                                        listOf(pair.edge.copy(.26f * lightStrength), Color.Transparent),
                                        center = androidx.compose.ui.geometry.Offset(size.width * .82f, size.height * .18f),
                                        radius = size.width * .92f
                                    ),
                                    radius = size.width * .92f,
                                    center = androidx.compose.ui.geometry.Offset(size.width * .82f, size.height * .18f)
                                )
                            }
                        }
                        .padding(10.dp)
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(artCorner)).background(Panel)) {
                        MixArtwork(lead, Modifier.matchParentSize(), artCorner)
                        Box(Modifier.matchParentSize().border(1.dp,
                            Brush.linearGradient(listOf(Color.White.copy(.28f), Color.White.copy(.06f), Color.White.copy(.14f))),
                            RoundedCornerShape(artCorner)))
                    }
                    Label(stringResource(mood.title), 14, White, FontWeight.Bold, 1, Modifier.padding(top = 9.dp))
                    Label(stringResource(info[i]), 12, Quiet, FontWeight.Medium, 2, Modifier.padding(top = 2.dp))
                }
            } else {
                Column(Modifier.width(side).clickable { nav.go("mood/"+mood.id) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(radius)).background(Panel)) {
                        MixArtwork(mixLead(mood.id),Modifier.matchParentSize())
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                            0f to Color.Black.copy(.14f),.47f to Color.Transparent,1f to Color.Black.copy(.88f))))
                        Icon(Icons.Rounded.GraphicEq,null,Modifier.padding(9.dp).size(20.dp),tint=Color.White)
                        Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(bottom=14.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.size(5.dp,21.dp).background(accent))
                            Label(stringResource(mood.title),15,Color.White,FontWeight.ExtraBold,2,
                                Modifier.padding(horizontal=7.dp))
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp).background(accent))
                    }
                    Label(stringResource(info[i]),13,Quiet,FontWeight.Medium,2,Modifier.padding(top=7.dp))
                }
            }
        }
    }
}

@Composable private fun Popular(chart: List<Track>, loading: Boolean) {
    val nav = actions
    val model = vm
    val side = look.shelf.dp
    val artCorner = cardRadius.coerceAtMost(14.dp)
    val tracks = remember(chart) { chart.distinctBy { it.artist }.take(12) }
    if (tracks.isEmpty() && !loading) return
    Section(stringResource(R.string.popular_now))
    LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if (tracks.isEmpty()) items(3) {
            Box(Modifier.size(side).background(Panel,RoundedCornerShape(artCorner)))
        } else itemsIndexed(tracks) { i,track ->
            Column(Modifier.width(side).combinedClickable(onClick={ model.player.play(tracks,i) },
                onLongClick={ nav.overlay(Overlay.Menu(track)) })) {
                Box(Modifier.size(side)) {
                    Cover(track,Modifier.matchParentSize(),artCorner)
                    Box(Modifier.matchParentSize().border(1.dp,White.copy(.10f),RoundedCornerShape(artCorner)))
                }
                Label(track.title,14,White,FontWeight.SemiBold,modifier=Modifier.padding(top=8.dp))
                Label(track.artist,12,Quiet,modifier=Modifier.padding(top=2.dp))
            }
        }
    }
}

@Composable internal fun PreviewWave(song: Track?, begin: () -> Unit) {
    val model=vm
    val bars by produceState(waveform(emptyList(),song?.id ?: "daily"),song?.id) {
        if (song!=null) value=model.waveformFor(song)
    }
    val color=White.copy(.29f)
    Box(Modifier.fillMaxWidth().height(42.dp).frost(23.dp).clickable(onClick=begin),
        contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(horizontal=13.dp,vertical=6.dp)) {
            val spacing=size.width/bars.size
            bars.forEachIndexed { i,v ->
                val x=(i+.5f)*spacing
                drawLine(color,androidx.compose.ui.geometry.Offset(x,(1-v)*size.height/2),
                    androidx.compose.ui.geometry.Offset(x,(1+v)*size.height/2),spacing*.55f,StrokeCap.Round)
            }
        }
        if (song!=null && song.duration>0) DeckTime(0L,song.duration)
    }
}
