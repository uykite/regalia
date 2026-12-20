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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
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
    Row(Modifier.fillMaxWidth().padding(start=20.dp,end=12.dp,top=25.dp,bottom=7.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Label(stringResource(R.string.top_now),22,White,FontWeight.ExtraBold,modifier=Modifier.weight(1f))
        Box {
            Row(Modifier.clip(CircleShape).clickable { show=true }.padding(horizontal=6.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Label(stringResource(genres.first { it.first==genre }.second),13,Quiet,FontWeight.SemiBold)
                Glyph(Icons.Rounded.KeyboardArrowDown,R.string.choose_genre,Quiet,18.dp,Modifier.padding(start=4.dp))
            }
            DropdownMenu(expanded=show,onDismissRequest={ show=false },shape=RoundedCornerShape(19.dp),
                containerColor=Panel) {
                genres.forEach { (key,title) ->
                    DropdownMenuItem(text={ Label(stringResource(title),15,if (key==genre) Lilac else White) },
                        trailingIcon={ if (key==genre) Icon(Icons.Rounded.Check,null,tint=Lilac) },
                        onClick={ show=false; if (genre!=key) model.charts(key) })
                }
            }
        }
    }
}

@Composable internal fun Skeleton() {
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

@Composable internal fun MoodDetail(id: String) {
    val mood = moods.firstOrNull { it.id==id }
        ?: genres.drop(1).firstOrNull { it.first==id }?.let { Mood(id,it.second,R.string.regalia_mix) }
        ?: return
    val nav = actions
    val model = vm
    val feed = mixFeed(id)
    val tracks = feed.items
    val title = stringResource(mood.title)
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalBottom.current + 15.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(315.dp)) {
                MixArtwork(tracks.firstOrNull(),Modifier.matchParentSize(),0.dp)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Ink.copy(.35f),.28f to Color.Transparent,1f to Ink)))
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(13.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                    Action(Icons.AutoMirrored.Rounded.ArrowBack,R.string.back,modifier=Modifier.glass(26.dp,Ink.copy(.46f))) { nav.back() }
                    if (tracks.isNotEmpty()) Action(Icons.Rounded.LibraryAdd,R.string.save_playlist,
                        modifier=Modifier.glass(26.dp,Ink.copy(.46f))) { model.playlist(title,tracks) }
                }
                Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
                    Label(stringResource(mood.genre),14,White.copy(.82f),FontWeight.Bold)
                    Label(title,34,White,FontWeight.ExtraBold)
                    if (tracks.isNotEmpty()) Row(Modifier.padding(top=14.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Pill(stringResource(R.string.play),true,Icons.Rounded.PlayArrow) { model.player.play(tracks) }
                        Pill(stringResource(R.string.download_all),false,Icons.Rounded.Download) { nav.download(tracks) }
                    }
                }
            }
        }
        when {
            feed.loading -> items(5) { Skeleton() }
            feed.issue!=null -> item { Notice(Icons.Rounded.CloudOff,feed.issue) { model.openMood(id,retry=true) } }
            tracks.isEmpty() -> item { Notice(Icons.Rounded.MusicOff,R.string.no_results) }
            else -> itemsIndexed(tracks) { i,song -> TrackRow(song) { model.player.play(tracks,i) } }
        }
    }
}
