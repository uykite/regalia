package app.regalia.ui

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import app.regalia.playback.Now
import androidx.compose.ui.semantics.*

@Composable internal fun DesktopPlayer(song: Track,now: Now,scroll: ScrollState,inset: Dp) {
    val nav=actions
    val style=look
    val p=vm.player
    val buttons=style.player.filter { style.visible("player",it) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width=maxWidth.coerceAtMost(540.dp)
        val height=maxHeight-inset
        val side=((width*.665f).coerceAtMost((height-366.dp).coerceAtLeast(160.dp))*style.coverSize/100f)
        val gap=((height-side-377.dp)*.19f).coerceIn(12.dp,34.dp)
        Column(Modifier.width(width).align(Alignment.TopCenter).fillMaxHeight().testTag("player-scroll").verticalScroll(scroll).padding(top=inset)
            .padding(horizontal=17.dp).padding(top=9.dp,bottom=19.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                DeckButton(Icons.Rounded.KeyboardArrowDown,R.string.hide_player,size=38.dp,shape=13.dp) { nav.expand(false) }
                Spacer(Modifier.weight(1f))
                SourcePill(song,now)
                Spacer(Modifier.weight(1f))
                DeckButton(Icons.Rounded.MoreHoriz,R.string.more,size=38.dp,shape=13.dp) { nav.overlay(Overlay.Menu(song)) }
            }
            FloatingDjPill(Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(gap))
            DeckHeading(song.artist,R.string.now_playing,true,onArtistClick={ nav.openArtist(song, null) })
            Spacer(Modifier.height(gap))
            DeckArtwork(song,side,now.playing,Modifier.playerDrag(song.id,scroll))
            Spacer(Modifier.height(gap*.52f))
            Row(Modifier.fillMaxWidth().padding(horizontal=4.dp).heightIn(min=47.dp),
                horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                Swap(
                    song.title,
                    Modifier.weight(1f,fill=false)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel=stringResource(R.string.open_track_on_artist)) { nav.openArtist(song, song) }
                        .padding(horizontal=6.dp,vertical=2.dp)
                ) { title -> Text(title,fontFamily=uiFont,fontWeight=FontWeight.SemiBold,
                    fontSize=20.sp,letterSpacing=(-.48).sp,lineHeight=25.sp,maxLines=2,
                    overflow=TextOverflow.Ellipsis,color=White,textAlign=TextAlign.Center) }
                Row(Modifier.widthIn(max=144.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    buttons.filter { style.zone(it)==0 }.forEach { PlayerAction(it,song,now, allowDislike = true) }
                }
            }
            RecordingStatus(song,now)
            WaveControl(song)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                @Composable fun RowScope.zone(id: Int) {
                    Box(Modifier.weight(1f),contentAlignment=if(id==1) Alignment.CenterEnd else Alignment.CenterStart) {
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            buttons.filter { style.zone(it)==id }.forEach { key ->
                                Box(Modifier.size(40.dp).clip(CircleShape)
                                    .background(White.copy(.055f))
                                    .border(1.dp, White.copy(.10f), CircleShape),
                                    contentAlignment=Alignment.Center) { PlayerAction(key,song,now) }
                            }
                        }
                    }
                }
                zone(1)
                val space=if(width>=350.dp) 17.dp else 8.dp
                Row(Modifier.padding(horizontal=space),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(space)) {
                    DeckButton(Icons.Rounded.SkipPrevious,R.string.previous,size=42.dp) { p.previous() }
                    DeckPlay(now.playing,now.buffering,if(now.playing) R.string.pause else R.string.play,63.dp) { p.toggle() }
                    DeckButton(Icons.Rounded.SkipNext,R.string.next,size=42.dp) { p.next() }
                }
                zone(2)
            }
            Spacer(Modifier.height(16.dp))
            val tools=buttons.filter { style.zone(it)==3 }
            if(tools.isNotEmpty()) Row(Modifier.frost(28.dp).horizontalScroll(rememberScrollState())
                .padding(horizontal=8.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                tools.forEach { id ->
                    if(id=="eq") {
                        Row(Modifier.height(38.dp).clip(CircleShape).background(Lilac.copy(.16f))
                            .border(1.dp,Lilac.copy(.48f),CircleShape).clickable { nav.overlay(Overlay.Eq) }
                            .padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically) {
                            Glyph(Icons.Rounded.GraphicEq,R.string.equalizer,Lilac,18.dp)
                            Label("EQ",13,Lilac,FontWeight.Bold,modifier=Modifier.padding(start=5.dp))
                        }
                    } else Box(Modifier.size(38.dp).clip(CircleShape)
                        .background(White.copy(.05f))
                        .border(1.dp,White.copy(.09f),CircleShape),
                        contentAlignment=Alignment.Center) { PlayerAction(id,song,now) }
                }
            }
            if (now.upcoming.isNotEmpty()) {
                Spacer(Modifier.height(gap))
                Upcoming(now,emptyList())
            } else if ("queue" in buttons) {
                Spacer(Modifier.height(gap))
                Row(Modifier.fillMaxWidth().frost(16.dp).clickable { nav.overlay(Overlay.Queue) }.padding(15.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic,null,Modifier.size(21.dp),tint=Lilac)
                    Label(stringResource(R.string.queue),15,weight=FontWeight.SemiBold,modifier=Modifier.weight(1f).padding(start=11.dp))
                    Label(stringResource(R.string.count,now.queue.size),13,Quiet)
                    Icon(Icons.Rounded.ChevronRight,null,Modifier.size(19.dp),tint=Quiet)
                }
            }
        }
    }
}

@Composable internal fun DesktopMini(song: Track,now: Now,gesture: Modifier) {
    val d=look
    val player=vm.player
    val nav=actions
    val samples by vm.wave.collectAsStateWithLifecycle()
    val fallback=remember(song.id) { waveform(emptyList(),song.id) }
    val bars=samples.ifEmpty { fallback }
    val fg=Lilac
    val bg=White.copy(.24f)
    val color=lerp(Ink,Panel,.92f)
    val shape=RoundedCornerShape(19.dp)
    val light=Ink.luminance()>.5f
    Column(Modifier.fillMaxWidth().then(gesture).shadow(if(light) 6.dp else 14.dp,shape)
        .clip(shape).background(Brush.linearGradient(listOf(
            lerp(color,White,if(light) .25f else .065f).copy(d.miniOpacity/100f),
            color.copy(d.miniOpacity/100f))))
        .border(1.dp,Brush.linearGradient(listOf(White.copy(.24f),White.copy(.08f),White.copy(.15f))),shape)
        .clickable { nav.expand(true) }
        .padding(horizontal=11.dp).padding(top=7.dp,bottom=6.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Swap(song,Modifier.weight(1f),Alignment.CenterStart) { track ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Cover(track,Modifier.size(39.dp),radius.coerceAtMost(10.dp))
                    Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                        Label(track.title,14,White,FontWeight.SemiBold)
                        Label(track.artist,12,Quiet)
                    }
                }
            }
            Row(Modifier.widthIn(max=if(LocalRail.current) 308.dp else 158.dp).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                d.mini.filter { d.visible("mini",it) }.forEach { id ->
                    if (id=="play") DeckPlay(now.playing,now.buffering,if(now.playing) R.string.pause else R.string.play,36.dp) {
                        player.toggle()
                    } else Box(Modifier.size(34.dp),contentAlignment=Alignment.Center) { PlayerAction(id,song,now) }
                }
            }
        }
        DesktopMiniWaveBar(bars, fg, bg)
    }
}

@Composable private fun DesktopMiniWaveBar(bars: List<Float>, fg: Color, bg: Color) {
    val pos = vm.player.position.collectAsStateWithLifecycle()
    Canvas(Modifier.padding(top=4.dp).fillMaxWidth().height(9.dp)) {
        val state=pos.value
        val progress=state.elapsed.toFloat()/state.duration.coerceAtLeast(1)
        val n=maxOf(bars.size,(size.width/4.1.dp.toPx()).toInt())
        val spacing=size.width/n
        repeat(n) { index ->
            val v=bars[index*bars.size/n]
            val x=(index+.5f)*spacing
            drawLine(if (x<=progress*size.width) fg else bg,Offset(x,(1-v)*size.height),Offset(x,size.height),
                spacing*.64f,StrokeCap.Round)
        }
    }
}
