package app.regalia.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.Track
import coil.compose.AsyncImage

internal data class Mood(val id: String, val title: Int, val genre: Int)
internal val moods = listOf(
    Mood("drive",R.string.drive,R.string.drive_sub),
    Mood("pulse",R.string.pulse,R.string.pulse_sub),
    Mood("rap",R.string.rap,R.string.rap_sub),
    Mood("calm",R.string.calm,R.string.calm_sub)
)

@Composable internal fun Home() = MusicHome()

@Composable internal fun DailyHero() {
    val model = vm
    val nav = actions
    val pending by model.dailyPending.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    val similar by model.similar.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val dailyPlaying = model.player.now.collectAsStateWithLifecycle().value.let { it.playing && it.queue == daily && daily.isNotEmpty() }
    val info = when {
        daily.isNotEmpty() && daily.all { it.id in lib.downloads } -> R.string.daily_local
        similar.isNotEmpty() -> R.string.daily_personal
        else -> R.string.daily_fresh
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val size = (maxWidth * .84f).coerceIn(298.dp,430.dp) + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        Box(Modifier.fillMaxWidth().height(size).background(Ink)) {
            MixArtwork(daily.firstOrNull(),Modifier.matchParentSize(),0.dp)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color(0x9E050911),.23f to Color.Transparent,.46f to Color.Transparent,
                .76f to Ink.copy(.85f),.97f to Ink)))
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(Ink.copy(.11f),Color.Transparent))))
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start=21.dp,end=12.dp,top=11.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Action(Icons.Outlined.Search,R.string.search,Color.White,size=25.dp) { model.focusSearch.value=true; nav.go("search") }
                Spacer(Modifier.weight(1f))
                Action(Icons.Outlined.Tune,R.string.appearance,Color.White,size=25.dp) { nav.go("appearance") }
                Action(Icons.Outlined.Settings,R.string.settings,Color.White,size=24.dp) { nav.go("settings") }
            }
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal=21.dp).padding(bottom=14.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable(onClickLabel=stringResource(R.string.open_mix)) {
                    if (daily.isNotEmpty()) nav.go("list/daily") else model.playDaily()
                }) {
                    Text(stringResource(R.string.daily),color=White,fontFamily=uiFont,
                        fontSize=40.sp,letterSpacing=(-1.9).sp,fontWeight=FontWeight.ExtraBold,lineHeight=49.sp)
                    Label(stringResource(info),14,Quiet,FontWeight.Medium,2,
                        Modifier.padding(top=4.dp,end=10.dp))
                }
                Box(Modifier.size(61.dp).clip(CircleShape).background(White).clickable {
                    if (dailyPlaying) model.player.toggle() else model.playDaily()
                },contentAlignment=Alignment.Center) {
                    if (pending) CircularProgressIndicator(Modifier.size(25.dp),color=Ink,strokeWidth=2.dp)
                    else Glyph(if(dailyPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if(dailyPlaying) R.string.pause else R.string.daily_button,Ink,39.dp)
                }
            }
        }
    }
}

@Composable internal fun MoodShelf() {
    val nav = actions
    Section(stringResource(R.string.moods))
    Box(Modifier.fillMaxWidth()) {
        val side = look.shelf.dp
        LazyRow(horizontalArrangement=Arrangement.spacedBy(13.dp),contentPadding=PaddingValues(horizontal=20.dp)) {
            items(moods,key={ it.id }) { mood ->
                Column(Modifier.width(side).clip(RoundedCornerShape(radius)).clickable { nav.go("mood/" + mood.id) }) {
                    Box(Modifier.size(side).clip(RoundedCornerShape(radius)).background(Panel)) {
                        MixArtwork(mixLead(mood.id),Modifier.matchParentSize())
                        Box(Modifier.matchParentSize().border(1.dp,Edge,RoundedCornerShape(radius)))
                    }
                    Label(stringResource(mood.title),16,White,FontWeight.Bold,
                        modifier=Modifier.padding(top=9.dp,start=1.dp))
                    Label(stringResource(mood.genre),13,Quiet,FontWeight.Medium,
                        modifier=Modifier.padding(top=1.dp,start=1.dp))
                }
            }
        }
    }
}

@Composable internal fun ChartHeading(genre: String) {
    val model = vm
    var show by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=22.dp,bottom=9.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Label(stringResource(R.string.top_now),20,White,FontWeight.ExtraBold,modifier=Modifier.weight(1f))
        Box {
            Row(Modifier.frost(20.dp).clickable { show=true }.padding(horizontal=12.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Label(stringResource(genres.first { it.first==genre }.second),12,White.copy(.90f),FontWeight.SemiBold)
                Glyph(Icons.Rounded.KeyboardArrowDown,R.string.choose_genre,Quiet,17.dp,Modifier.padding(start=4.dp))
            }
            DropdownMenu(expanded=show,onDismissRequest={ show=false },shape=RoundedCornerShape(18.dp),
                containerColor=Panel) {
                genres.forEach { (key,title) ->
                    DropdownMenuItem(text={ Label(stringResource(title),14,if (key==genre) Lilac else White,
                        if (key==genre) FontWeight.SemiBold else FontWeight.Normal) },
                        trailingIcon={ if (key==genre) Icon(Icons.Rounded.Check,null,tint=Lilac) },
                        onClick={ show=false; if (genre!=key) model.charts(key) })
                }
            }
        }
    }
}

@Composable internal fun Skeleton() {
    if (look.mode == "bento") {
        BentoSkeletonRow()
        return
    }
    val pulse = rememberInfiniteTransition(label="load").animateFloat(.045f,.105f,
        infiniteRepeatable(tween(1100),RepeatMode.Reverse),label="opacity")
    Row(Modifier.fillMaxWidth().graphicsLayer { alpha=pulse.value }.padding(horizontal=20.dp,vertical=9.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(16.dp,9.dp).background(White,CircleShape))
        Spacer(Modifier.width(11.dp))
        Box(Modifier.size(51.dp).background(White,RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f).padding(horizontal=13.dp)) {
            Box(Modifier.fillMaxWidth(.7f).height(13.dp).background(White,CircleShape))
            Spacer(Modifier.height(9.dp))
            Box(Modifier.fillMaxWidth(.45f).height(10.dp).background(White,CircleShape))
        }
        Box(Modifier.size(31.dp,9.dp).background(White,CircleShape))
    }
}

@Composable internal fun CollectionHero(
    title: String,
    subtitle: String? = null,
    songs: List<Track>,
    accentOverride: Color? = null,
    badgeId: Int = 0,
    artist: app.regalia.domain.Hit? = null,
    genreIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    genreColors: Pair<Color, Color>? = null,
    playLabel: Int = R.string.play_all,
    showDownload: Boolean = true,
    onBack: (() -> Unit)? = null,
    rightActions: @Composable RowScope.() -> Unit = {}
) {
    val nav = actions
    val model = vm
    val lead = songs.firstOrNull()
    val pair = deckColors(lead)
    val glowA = genreColors?.first ?: accentOverride ?: if (lead != null) pair.edge else Lilac
    val glowB = genreColors?.second ?: if (lead != null) pair.opposite else lerp(Lilac, Color(0xFF6C5CE7), .5f)
    val bento = look.mode == "bento"
    val light = Ink.luminance() > .5f
    val glowAlpha = when {
        bento && light -> .12f
        bento -> .18f
        light -> .20f
        else -> .34f
    }
    val fadeInk = Ink

    Box(Modifier.fillMaxWidth()) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                Brush.radialGradient(
                    listOf(glowA.copy(glowAlpha), Color.Transparent),
                    center = Offset(w * .25f, h * .18f),
                    radius = w * .95f
                )
            )
            drawRect(
                Brush.radialGradient(
                    listOf(glowB.copy(glowAlpha * .82f), Color.Transparent),
                    center = Offset(w * .85f, h * .42f),
                    radius = w * .85f
                )
            )
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, fadeInk.copy(.55f), fadeInk)))
        }
        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DeckButton(Icons.AutoMirrored.Rounded.ArrowBack, R.string.back, size = 38.dp, shape = 13.dp) {
                    onBack?.invoke() ?: nav.back()
                }
                Spacer(Modifier.weight(1f))
                rightActions()
            }
            Spacer(Modifier.height(6.dp))
            when {
                artist != null && artist.art.isNotBlank() -> {
                    Box(Modifier.size(136.dp).shadow(20.dp, CircleShape)) {
                        Cover(artist.art, Modifier.matchParentSize(), 68.dp, artist.id)
                        Box(Modifier.matchParentSize().border(1.5.dp,
                            Brush.linearGradient(listOf(Color.White.copy(.42f), Color.White.copy(.08f), glowA.copy(.35f))),
                            CircleShape))
                    }
                }
                badgeId != 0 -> {
                    CollectionBadge(badgeId, Modifier.size(104.dp).shadow(18.dp, RoundedCornerShape(26.dp)), 26.dp)
                }
                genreIcon != null && genreColors != null && lead == null -> {
                    GenreIconBadgeHero(genreColors.first, genreColors.second, genreIcon, Modifier.size(120.dp))
                }
                else -> {
                    val coverCorner = cardRadius.coerceAtMost(18.dp)
                    Box(Modifier.size(156.dp).shadow(22.dp, RoundedCornerShape(coverCorner))) {
                        MixArtwork(lead, Modifier.matchParentSize(), coverCorner)
                        Box(Modifier.matchParentSize().border(1.dp,
                            Brush.linearGradient(listOf(Color.White.copy(.36f), Color.White.copy(.06f), Color.White.copy(.18f))),
                            RoundedCornerShape(coverCorner)))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (artist != null) {
                if (bento) BentoEyebrow("${stringResource(R.string.collection)} / ${stringResource(R.string.artists)}", modifier = Modifier.padding(bottom = 4.dp))
                Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ArtistIdentity(artist, title, large = true)
                }
            } else if (bento) {
                BentoEyebrow("${stringResource(R.string.collection)} / $title", modifier = Modifier.padding(bottom = 4.dp, start = 24.dp, end = 24.dp))
                BentoHeading(
                    text = title,
                    size = 26,
                    weight = FontWeight.ExtraBold,
                    lines = 2,
                    color = White,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            } else {
                Text(
                    title,
                    fontFamily = uiFont,
                    fontSize = 26.sp,
                    lineHeight = 31.sp,
                    letterSpacing = (-0.8).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = White,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )
            }
            if (!subtitle.isNullOrBlank()) {
                Label(
                    subtitle,
                    13,
                    Quiet,
                    FontWeight.Medium,
                    lines = 1,
                    modifier = Modifier.padding(top = 5.dp, start = 24.dp, end = 24.dp)
                )
            }
            if (songs.isNotEmpty()) {
                Row(
                    Modifier.padding(top = 18.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Pill(stringResource(playLabel), true, Icons.Rounded.PlayArrow) { model.player.play(songs) }
                    DeckButton(Icons.Rounded.Shuffle, R.string.shuffle, size = 40.dp) { model.player.play(songs.shuffled()) }
                    if (showDownload) {
                        Pill(stringResource(R.string.download_all), false, Icons.Rounded.Download) {
                            nav.download(songs)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun GenreIconBadgeHero(primary: Color, secondary: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, mod: Modifier) {
    val light = Ink.luminance() > .5f
    val shape = RoundedCornerShape(28.dp)
    val base = if (light) lerp(Panel, primary, .14f) else lerp(Ink, primary, .22f)
    Box(
        mod.shadow(20.dp, shape).clip(shape)
            .background(Brush.radialGradient(listOf(primary.copy(if (light) .28f else .42f), base)))
            .border(1.5.dp, Brush.linearGradient(listOf(primary.copy(.65f), secondary.copy(.24f))), shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, Modifier.fillMaxSize(.48f), tint = if (light) primary else lerp(primary, Color.White, .36f))
    }
}

@Composable internal fun MoodDetail(id: String) {
    val mood = moods.firstOrNull { it.id==id }
        ?: genres.drop(1).firstOrNull { it.first==id }?.let { Mood(id,it.second,R.string.regalia_mix) }
        ?: return
    val nav = actions
    val model = vm
    val feed = mixFeed(id)
    val tracks = feed.items
    val title = stringResource(mood.title)
    val visual = genreVisual(id)
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalBottom.current + 15.dp)) {
        item {
            CollectionHero(
                title = title,
                subtitle = if (tracks.isNotEmpty()) stringResource(mood.genre) + " · " + stringResource(R.string.count, tracks.size)
                else stringResource(mood.genre),
                songs = tracks,
                genreIcon = visual.icon,
                genreColors = visual.primary to visual.secondary,
                playLabel = R.string.play,
                rightActions = {
                    if (tracks.isNotEmpty()) {
                        DeckButton(Icons.Rounded.LibraryAdd, R.string.save_playlist, size = 38.dp, shape = 13.dp) {
                            model.playlist(title, tracks)
                        }
                    }
                }
            )
        }
        when {
            feed.loading -> items(5) { Skeleton() }
            feed.issue!=null -> item { Notice(Icons.Rounded.CloudOff,feed.issue) { model.openMood(id,retry=true) } }
            tracks.isEmpty() -> item { Notice(Icons.Rounded.MusicOff,R.string.no_results) }
            else -> itemsIndexed(tracks) { i,song -> TrackRow(song) { model.player.play(tracks,i) } }
        }
    }
}
