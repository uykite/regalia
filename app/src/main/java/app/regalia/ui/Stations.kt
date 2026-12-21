package app.regalia.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now

@Composable internal fun StationTabs(stations: List<String>,station: String,pick: (String) -> Unit,
                                    expanded: Boolean,settings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            stations.forEach { id ->
                val res=when(id) { "wave" -> R.string.current_wave; "similar" -> R.string.station_likes; else -> R.string.station_discover }
                val selected=id==station
                val size by animateIntAsState(if(selected) 21 else 14,tween(if(look.motion) 220 else 0),label="station")
                val color by animateColorAsState(if(selected) White else Quiet,tween(if(look.motion) 190 else 0),label="station ink")
                Label(stringResource(res),size,color,if(selected) FontWeight.Bold else FontWeight.Medium,
                    modifier=Modifier.pressClick(.96f) { pick(id) }.padding(vertical=6.dp))
            }
        }
        DeckButton(Icons.Rounded.Tune,R.string.wave_settings,expanded,33.dp,11.dp,settings)
    }
}

@Composable internal fun StationTrack(item: Track,current: Boolean,playing: Boolean,click: () -> Unit) {
    val nav=actions
    val style=look
    val corner=thumbRadius.coerceAtMost(9.dp)
    Row(Modifier.padding(bottom=6.dp).fillMaxWidth().frost(13.dp,current)
        .combinedClickable(onLongClick={ nav.overlay(Overlay.Menu(item)) },onClick=click)
        .padding(start=9.dp,end=12.dp,top=8.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(contentAlignment=Alignment.Center) {
            Cover(item,Modifier.size(if(style.compact) 36.dp else 43.dp),corner)
            Box(Modifier.size(if(style.compact) 36.dp else 43.dp).border(1.dp,White.copy(.10f),RoundedCornerShape(corner)))
            if(current) Box(Modifier.matchParentSize().background(Color.Black.copy(.42f),RoundedCornerShape(corner)),
                contentAlignment=Alignment.Center) {
                Icon(if(playing) Icons.Rounded.GraphicEq else Icons.Rounded.PlayArrow,null,Modifier.size(19.dp),tint=Color.White)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
            Label(item.title,14,if(current) Lilac else White,FontWeight.SemiBold)
            Label(item.artist,12,Quiet,modifier=Modifier.padding(top=2.dp))
        }
        if(current) Icon(Icons.Rounded.GraphicEq,null,Modifier.padding(end=8.dp).size(16.dp),tint=Lilac)
        if(item.duration>0) Text(clock(item.duration),fontFamily=FontFamily.Monospace,fontSize=11.sp,
            color=Quiet,fontWeight=FontWeight.Medium)
    }
}

@Composable internal fun Upcoming(now: Now,picks: List<Track>) {
    val nav=actions
    val model=vm
    Row(Modifier.fillMaxWidth().padding(top=4.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically) {
        Label(stringResource(R.string.next_up),18,weight=FontWeight.Bold,modifier=Modifier.weight(1f))
        if (now.track!=null) Row(
            Modifier.frost(18.dp).clickable { nav.overlay(Overlay.Queue) }
                .padding(horizontal=10.dp,vertical=5.dp),
            verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp)
        ) {
            Icon(Icons.AutoMirrored.Rounded.QueueMusic,null,Modifier.size(15.dp),tint=Lilac)
            Label(stringResource(R.string.queue),12,White.copy(.90f),FontWeight.SemiBold)
            if (now.queue.size > 1) {
                Text(now.queue.size.toString(),fontFamily=FontFamily.Monospace,fontSize=11.sp,
                    color=Lilac,fontWeight=FontWeight.Bold)
            }
        }
    }
    if(now.track!=null) now.nextIndices.forEach { i ->
        now.queue.getOrNull(i)?.let { track -> StationTrack(track,false,false) { model.player.jump(i) } }
    } else picks.drop(1).take(3).forEachIndexed { index,item -> StationTrack(item,false,false) { model.player.play(picks,index+1) } }
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun WaveFilters(fresh: Boolean,hide: Boolean,genre: String,toggleFresh: () -> Unit,
                                    toggleHide: () -> Unit,choose: (String) -> Unit,refresh: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom=9.dp).fillMaxWidth().frost(15.dp).padding(horizontal=12.dp).padding(bottom=12.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Icon(LineIcons.sliders,null,Modifier.size(18.dp),tint=Quiet)
            Label(stringResource(R.string.wave_settings),14,White,FontWeight.SemiBold,modifier=Modifier.weight(1f).padding(start=8.dp))
            Action(Icons.Rounded.Refresh,R.string.wave_reload,Quiet,19.dp,Modifier.size(38.dp),refresh)
        }
        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            @Composable fun chip(id: Int,checked: Boolean,action: () -> Unit) {
                val thumb by animateDpAsState(if(checked) 7.dp else 0.dp,tween(if(look.motion) 180 else 0),label="switch")
                val wash by animateColorAsState(if(checked) Lilac.copy(.16f) else White.copy(.05f),tween(if(look.motion) 150 else 0),label="filter")
                Row(Modifier.height(33.dp).clip(CircleShape).background(wash)
                    .border(1.dp,if(checked) Lilac.copy(.47f) else Edge,CircleShape).clickable(onClick=action)
                    .padding(horizontal=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    Label(stringResource(id),12,if(checked) Lilac else White,FontWeight.Medium)
                    Box(Modifier.padding(start=5.dp).size(18.dp,11.dp).background(if(checked) Lilac else Quiet.copy(.38f),CircleShape)
                        .padding(2.dp)) { Box(Modifier.align(Alignment.CenterStart).offset(x=thumb)
                        .size(7.dp).background(Color.White,CircleShape)) }
                }
            }
            chip(R.string.fresh_wave,fresh,toggleFresh)
            chip(R.string.no_likes_wave,hide,toggleHide)
            Box {
                Row(Modifier.height(33.dp).frost(17.dp).clickable { menu=true }.padding(horizontal=9.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Label(stringResource(genres.first { it.first==genre }.second),12)
                    Icon(Icons.Rounded.KeyboardArrowDown,null,Modifier.size(15.dp),tint=Quiet)
                }
                DropdownMenu(menu,{menu=false},containerColor=Panel) {
                    genres.forEach { (key,title) -> DropdownMenuItem(text={ Label(stringResource(title),14) },
                        onClick={ choose(key); menu=false }) }
                }
            }
        }
    }
}

@Composable internal fun MoodStations() {
    val nav=actions
    val model=vm
    val daily by model.daily.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    if(feed.issue!=null && daily.isEmpty()) {
        Row(Modifier.fillMaxWidth().padding(bottom=7.dp).frost(13.dp).clickable { model.charts() }
            .padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.CloudOff,null,Modifier.size(18.dp),tint=Quiet)
            Label(stringResource(R.string.no_internet_mix),13,Quiet,lines=2,modifier=Modifier.weight(1f).padding(horizontal=10.dp))
            Label(stringResource(R.string.retry),13,Lilac,FontWeight.SemiBold)
        }
    }
    moods.take(3).forEach { mood ->
        Row(Modifier.padding(bottom=6.dp).fillMaxWidth().frost(13.dp).clickable { nav.go("mood/"+mood.id) }.padding(9.dp),
            verticalAlignment=Alignment.CenterVertically) {
            MixArtwork(mixLead(mood.id),Modifier.size(41.dp),8.dp)
            Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
                Label(stringResource(mood.title),14,White,FontWeight.SemiBold)
                Label(stringResource(mood.genre),12,Quiet,modifier=Modifier.padding(top=2.dp))
            }
            Icon(Icons.Rounded.ChevronRight,null,Modifier.size(19.dp),tint=Quiet)
        }
    }
}
