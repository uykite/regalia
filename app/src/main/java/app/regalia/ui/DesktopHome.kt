package app.regalia.ui

import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now

@Composable internal fun Modifier.frost(r: Dp=15.dp,selected: Boolean=false,base: Color=Panel): Modifier {
    if (look.mode == "bento") {
        val fill = if (selected) lerp(base, Lilac, if (Ink.luminance() > .5f) .08f else .14f) else base
        return bentoSurface(corner = r, selected = selected, fill = fill)
    }
    val shape=RoundedCornerShape(r)
    val light=Ink.luminance()>.5f
    val shine=if(selected) .24f else if(light) .16f else .12f
    val fill=if(light) {
        Brush.linearGradient(listOf(
            lerp(base,Color.White,if(selected) .60f else .45f).copy(.90f),
            base.copy(.82f),
            lerp(base,White,.03f).copy(.86f)))
    } else {
        Brush.linearGradient(listOf(
            lerp(base,White,if(selected) .10f else .040f).copy(.84f),
            lerp(base,Ink,.32f).copy(.70f),
            base.copy(.79f)))
    }
    val rimColor=if(selected) Lilac else White
    val border=Brush.linearGradient(listOf(
        rimColor.copy(if(selected) .50f else shine*1.65f),
        rimColor.copy(if(selected) .16f else shine*.48f),
        rimColor.copy(if(selected) .32f else shine*.92f)))
    return clip(shape).background(fill).border(1.dp,border,shape)
}

@Composable internal fun DesktopHeader() {
    val nav=actions
    val model=vm
    val outline=White.copy(.14f)
    val rail=LocalRail.current
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=6.dp,bottom=4.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(43.dp).clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(White.copy(.090f),White.copy(.047f))))
            .border(1.dp,Brush.linearGradient(listOf(outline,White.copy(.04f),White.copy(.09f))),CircleShape)
            .pressClick(.98f) { model.focusSearch.value=true; nav.go("search") }.padding(horizontal=15.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Icon(LineIcons.search,null,Modifier.size(21.dp),tint=White.copy(.87f))
            Label(stringResource(R.string.search_sub),14,White.copy(.64f),modifier=Modifier.padding(start=9.dp))
        }
        Spacer(Modifier.width(8.dp))
        DeckButton(Icons.Outlined.History,R.string.history,size=38.dp) { nav.go("list/history") }
        if (!rail) {
            Spacer(Modifier.width(6.dp))
            DeckButton(Icons.Outlined.Tune,R.string.appearance,size=38.dp) { nav.go("appearance") }
        }
    }
}

@Composable internal fun DeckButton(icon: ImageVector,res: Int,active: Boolean=false,size: Dp=39.dp,
                                    shape: Dp=size/2,click: () -> Unit) {
    if (look.mode == "bento") {
        BentoIconButton(icon, res, active, size, shape, click)
        return
    }
    val tint by androidx.compose.animation.animateColorAsState(if(active) Lilac else White.copy(.92f),
        androidx.compose.animation.core.tween(if(look.motion) 180 else 0),label="tool")
    val outline=RoundedCornerShape(shape)
    val fill by androidx.compose.animation.animateColorAsState(if(active) Lilac.copy(.15f) else White.copy(.055f),
        androidx.compose.animation.core.tween(if(look.motion) 165 else 0),label="tool background")
    val rim by androidx.compose.animation.animateColorAsState(if(active) Lilac.copy(.46f) else White.copy(.11f),
        androidx.compose.animation.core.tween(if(look.motion) 165 else 0),label="tool rim")
    Box(Modifier.size(size).clip(outline).background(fill).border(1.dp,rim,outline).pressClick(onClick=click),contentAlignment=Alignment.Center) {
        Glyph(icon,res,tint,size*.53f)
    }
}

@Composable internal fun DeckPlay(playing: Boolean,loading: Boolean,label: Int,diameter: Dp=58.dp,click: () -> Unit) {
    val accent=Lilac
    val fg=if(look.accent.equals("#ff5500",true)) Color.White else AccentDark
    Box(Modifier.size(diameter).drawBehind {
        val halo=size.width*.9f
        drawCircle(Brush.radialGradient(listOf(accent.copy(.33f),Color.Transparent),radius=halo),halo)
    }.clip(CircleShape).pressClick(.88f,click).background(Brush.verticalGradient(listOf(lerp(accent,Color.White,.11f),accent,lerp(accent,Color.Black,.06f))))
        .border(1.dp,Brush.verticalGradient(listOf(Color.White.copy(.65f),Color.White.copy(.17f))),CircleShape),
        contentAlignment=Alignment.Center) {
        if (loading) CircularProgressIndicator(Modifier.size(diameter*.42f),color=fg,strokeWidth=2.dp)
        else androidx.compose.animation.AnimatedContent(
            targetState = playing,
            transitionSpec = {
                (androidx.compose.animation.scaleIn(bouncySpring(), 0.62f) + androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(120)))
                    .togetherWith(androidx.compose.animation.scaleOut(androidx.compose.animation.core.tween(95), 0.72f) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90)))
            },
            label = "deckPlayIcon"
        ) { Glyph(if(it) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,label,fg,diameter*.55f) }
    }
}

@Composable internal fun DeckHeading(artist: String,status: Int,large: Boolean=false,onArtistClick: (() -> Unit)?=null) {
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Text(stringResource(status).uppercase(),fontFamily=uiFont,fontSize=10.sp,lineHeight=14.sp,
            color=White.copy(.60f),letterSpacing=1.48.sp,fontWeight=FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        val nameMod = if (onArtistClick != null) {
            Modifier.clip(RoundedCornerShape(10.dp))
                .clickable(onClickLabel = stringResource(R.string.open_artist), onClick = onArtistClick)
                .padding(horizontal = 8.dp)
        } else Modifier
        Swap(artist, mod = nameMod) { name -> Text(name,modifier=if(look.motion) Modifier.basicMarquee() else Modifier,fontFamily=uiFont,color=White,maxLines=1,
            fontWeight=FontWeight.SemiBold,fontSize=if(large) 35.sp else 31.sp,lineHeight=38.sp,
            letterSpacing=(-1.28).sp,textAlign=TextAlign.Center) }
    }
}

@Composable internal fun DeckTime(current: Long,duration: Long) {
    Row(Modifier.glass(10.dp,Ink.copy(.90f)).padding(horizontal=9.dp,vertical=3.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        val mono=androidx.compose.ui.text.font.FontFamily.Monospace
        Text(clock(current),fontFamily=mono,color=White,fontSize=13.sp,lineHeight=16.sp)
        Text("/",fontSize=12.sp,lineHeight=16.sp,color=Quiet)
        Text(clock(duration),fontFamily=mono,color=White,fontSize=13.sp,lineHeight=16.sp)
    }
}

@Composable internal fun WaveDeck(daily: List<Track>) {
    val model=vm
    val nav=actions
    val style=look
    val now by model.player.now.collectAsStateWithLifecycle()
    val related by model.similar.collectAsStateWithLifecycle()
    val library by model.library.collectAsStateWithLifecycle()
    val pending by model.dailyPending.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    val stations=style.stations.filter { style.visible("stations",it) }
    var selected by rememberSaveable { mutableStateOf(stations.first()) }
    var hideLikes by rememberSaveable { mutableStateOf(false) }
    var fresh by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var genre by rememberSaveable { mutableStateOf("all-music") }
    var shift by rememberSaveable { mutableIntStateOf(0) }
    val station=selected.takeIf { it in stations } ?: stations.first()
    val source=if (genre=="all-music") daily else feed.items.filterNot { it.preview }
    val picks=remember(station,source,related,library,hideLikes,fresh,shift) {
        val tracks=when(station) {
            "discover" -> source.filterNot { it.id in library.byId }.ifEmpty { source }.reversed()
            "similar" -> related.ifEmpty { library.likes }
            else -> source
        }.filterNot { song ->
            (hideLikes && library.likes.any { it.id==song.id }) || (fresh && library.recent.any { it.id==song.id })
        }
        if (tracks.isEmpty()) tracks else tracks.drop(shift%tracks.size)+tracks.take(shift%tracks.size)
    }
    val current=now.track
    val song=current ?: picks.firstOrNull()
    val noLikes=station=="similar" && picks.isEmpty()
    val begin: () -> Unit = {
        when {
            noLikes -> nav.go("search")
            picks.isNotEmpty() -> model.player.play(picks)
            fresh || hideLikes -> { fresh=false; hideLikes=false }
            genre!="all-music" -> model.charts(genre)
            else -> model.playDaily()
        }
    }
    val toggle: (String) -> Unit = { id -> selected=id; shift=0 }
    val stationTracks: @Composable () -> Unit = {
        Column {
            StationTabs(stations,station,toggle,showFilters) { showFilters=!showFilters }
            FilterReveal(showFilters) { WaveFilters(fresh,hideLikes,genre,{ fresh=!fresh },{ hideLikes=!hideLikes },{
                genre=it
                if(it!=feed.genre) model.charts(it)
            }) {
                if (station == "wave" && genre == "all-music") { shift = 0; model.refreshDaily() }
                else { shift++; if(picks.isEmpty()) model.charts(genre) }
            } }
            if (picks.isNotEmpty()) picks.take(5).forEachIndexed { index,item ->
                StationTrack(item,item.id==song?.id,now.playing) {
                    if(current?.id==item.id) model.player.toggle() else model.player.play(picks,index)
                }
            } else if (noLikes) EditorHint(R.string.edit_unavailable)
            else if (source.isNotEmpty() && (fresh || hideLikes)) Notice(Icons.Rounded.LibraryMusic,R.string.no_results) { fresh=false; hideLikes=false }
            else MoodStations()
        }
    }
    val transport: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
            Spacer(Modifier.height(14.dp))
            DeckHeading(song?.artist ?: stringResource(if(noLikes) R.string.station_likes else R.string.my_wave),
                if(current!=null) R.string.now_playing else R.string.mix_preview,
                onArtistClick = song?.let { s -> { nav.openArtist(s, null) } })
            Spacer(Modifier.height(15.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val side=(maxWidth*(if(LocalRail.current) .65f else .54f)).coerceIn(144.dp,252.dp)*style.coverSize/100f
                DeckArtwork(song,side,now.playing,Modifier.clickable(
                    onClickLabel=stringResource(if(current!=null) R.string.open_player else R.string.edit_start)) {
                    if(current!=null) nav.expand(true) else begin()
                })
            }
            Row(Modifier.fillMaxWidth().padding(top=8.dp,bottom=5.dp).heightIn(min=37.dp),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                val title=song?.title ?: stringResource(if(noLikes) R.string.edit_unavailable else R.string.daily)
                Swap(title,Modifier.weight(1f,fill=false)) { name -> Text(name,Modifier.padding(start=6.dp,end=4.dp).clickable {
                    if(current!=null) nav.expand(true) else begin()
                },fontFamily=uiFont,fontSize=18.sp,lineHeight=22.sp,letterSpacing=(-.45).sp,
                    color=White,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center) }
                if (song!=null) {
                    Action(Icons.Rounded.MoreHoriz,R.string.more,Quiet,20.dp,Modifier.size(33.dp)) { nav.overlay(Overlay.Menu(song)) }
                    Action(Icons.Rounded.AddCircleOutline,R.string.add_to,Quiet,19.dp,Modifier.size(33.dp)) { nav.overlay(Overlay.Choose(song)) }
                }
            }
            if (current!=null) {
                RecordingStatus(current,now)
                WaveControl(current,compact=true)
            } else PreviewWave(song,begin)
            Row(Modifier.fillMaxWidth().padding(top=11.dp,bottom=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(15.dp,Alignment.CenterHorizontally)) {
                DeckButton(Icons.Rounded.Shuffle,R.string.shuffle,now.shuffle) { model.player.shuffle() }
                DeckButton(Icons.Rounded.SkipPrevious,R.string.previous) {
                    if(current!=null) model.player.previous() else if(picks.isNotEmpty()) shift+=picks.size-1 else begin()
                }
                DeckPlay(now.playing,now.buffering || pending,
                    if(current==null) R.string.start_wave else if (now.playing) R.string.pause else R.string.play) {
                    if(current!=null) model.player.toggle() else begin()
                }
                DeckButton(Icons.Rounded.SkipNext,R.string.next) {
                    if(current!=null) model.player.next() else if(picks.isNotEmpty()) shift++ else begin()
                }
                DeckButton(if(now.repeat==1) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    R.string.edit_repeat,now.repeat!=0) { model.player.repeat() }
            }
            DeckTools(song,now)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
        val wide=maxWidth>=780.dp
        if(wide) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(20.dp)) {
            Box(Modifier.weight(1f).padding(top=37.dp)) { stationTracks() }
            Box(Modifier.weight(1.28f)) { transport() }
            Column(Modifier.weight(1f).padding(top=37.dp)) {
                Upcoming(now,picks)
                if (!showFilters) WaveFilters(fresh,hideLikes,genre,{ fresh=!fresh },{ hideLikes=!hideLikes },{
                    genre=it; if(it!=feed.genre) model.charts(it)
                }) { shift++ }
            }
        } else Column(Modifier.widthIn(max=490.dp).fillMaxWidth().align(Alignment.TopCenter)) {
            transport()
            Spacer(Modifier.height(17.dp))
            HorizontalDivider(color=Edge)
            if(current!=null && now.upcoming.isNotEmpty() && station=="wave" && !showFilters) {
                StationTabs(stations,station,toggle,showFilters) { showFilters=true }
                now.nextIndices.forEach { index ->
                    now.queue.getOrNull(index)?.let { track -> StationTrack(track,false,false) { model.player.jump(index) } }
                }
            } else stationTracks()
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable private fun DeckTools(song: Track?,now: Now) {
    val model=vm
    val nav=actions
    val lib by model.library.collectAsStateWithLifecycle()
    val liked=lib.likes.any { it.id==song?.id }
    val size=35.dp
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterHorizontally),
        verticalAlignment=Alignment.CenterVertically) {
        DeckButton(if(liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            if(song==null) R.string.open_likes else if(liked) R.string.unlike else R.string.like,liked,size) {
            if(song!=null) model.like(song) else nav.go("list/likes")
        }
        Row(Modifier.height(size).clip(CircleShape).background(Lilac.copy(.13f)).border(1.dp,Lilac.copy(.39f),CircleShape)
            .clickable { nav.overlay(Overlay.Eq) }.padding(horizontal=11.dp),verticalAlignment=Alignment.CenterVertically) {
            Glyph(Icons.Rounded.GraphicEq,R.string.equalizer,Lilac,17.dp)
            Label("EQ",12,Lilac,FontWeight.Bold,modifier=Modifier.padding(start=5.dp))
        }
        if (now.track!=null) {
            DeckButton(Icons.Outlined.Lyrics,R.string.lyrics,size=size) { nav.overlay(Overlay.Lyrics) }
            DeckButton(Icons.Outlined.Bedtime,R.string.sleep,size=size) { nav.overlay(Overlay.Timer) }
            DeckButton(Icons.AutoMirrored.Rounded.QueueMusic,R.string.queue,size=size) { nav.overlay(Overlay.Queue) }
        } else {
            DeckButton(Icons.Rounded.LibraryMusic,R.string.your_library,size=size) { nav.go("library") }
            DeckButton(Icons.Rounded.Download,R.string.downloads,size=size) { nav.go("list/offline") }
            DeckButton(Icons.AutoMirrored.Rounded.QueueMusic,R.string.open_mix,size=size) {
                if(model.daily.value.isNotEmpty()) nav.go("list/daily") else model.playDaily()
            }
        }
    }
}
