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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import coil.compose.AsyncImage

@Composable internal fun LeadingResult(songs: List<Track>) {
    val top=songs.first()
    val nav=actions
    val model=vm
    val now by model.player.now.collectAsStateWithLifecycle()
    val current=now.track?.id==top.id
    val focus=LocalFocusManager.current
    val play: () -> Unit = {
        focus.clearFocus()
        model.rememberSearch()
        when {
            current && now.error!=null -> nav.overlay(Overlay.Versions(top))
            current -> model.player.toggle()
            else -> model.player.play(songs,0)
        }
    }
    val shape=RoundedCornerShape(22.dp)
    val color=deckColors(top).edge
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp).testTag("best-"+top.id)
        .clip(shape).background(Brush.linearGradient(listOf(lerp(Panel,color,.22f),Panel.copy(.82f),Panel.copy(.56f))))
        .border(1.dp,Brush.linearGradient(listOf(White.copy(.24f),White.copy(.06f),White.copy(.15f))),shape)
        .combinedClickable(onClick=play,onLongClick={ nav.overlay(Overlay.Menu(top)) }).padding(13.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            MixArtwork(top,Modifier.size(80.dp),12.dp)
            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                Label(stringResource(R.string.best_match),11,White.copy(.67f),FontWeight.SemiBold)
                Label(top.title,17,White,FontWeight.Bold,2,Modifier.padding(top=2.dp))
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(top.artist,13,White.copy(.86f),FontWeight.Medium,modifier=Modifier.weight(1f,fill=false))
                    if(top.verified) Icon(Icons.Rounded.Verified,null,Modifier.padding(start=5.dp).size(14.dp),tint=Lilac)
                }
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.padding(top=3.dp),
                    horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(top.album.isNotBlank()) Label(top.album,11,Quiet,modifier=Modifier.weight(1f,fill=false))
                    if(top.duration>0) Text(clock(top.duration),fontFamily=FontFamily.Monospace,fontSize=11.sp,
                        color=Quiet,fontWeight=FontWeight.Medium)
                }
            }
            Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
                DeckPlay(current && now.playing,current && now.buffering,
                    if(current && now.playing) R.string.pause else R.string.play,44.dp,play)
                Action(Icons.Rounded.MoreHoriz,R.string.more,Quiet,18.dp,Modifier.size(28.dp)) {
                    nav.overlay(Overlay.Menu(top))
                }
            }
        }
        if(top.preview || current && now.error!=null) {
            Spacer(Modifier.height(11.dp))
            Row(Modifier.fillMaxWidth().clip(CircleShape).background(Ink.copy(.32f))
                .pressClick(.975f) { focus.clearFocus(); nav.overlay(Overlay.Versions(top)) }
                .padding(start=12.dp,end=8.dp,top=9.dp,bottom=9.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Rounded.Cloud,null,Modifier.size(16.dp),tint=Lilac)
                Label(if(top.preview) "SoundCloud · "+stringResource(R.string.preview_only) else top.service(),
                    12,Quiet,modifier=Modifier.weight(1f).padding(start=6.dp))
                Label(stringResource(R.string.choose_version),12,White,FontWeight.SemiBold)
                Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=White)
            }
        }
    }
}

@Composable internal fun DesktopResults(pair: List<Track>,songs: List<Track>,columns: Int) {
    val model=vm
    val nav=actions
    val focus=LocalFocusManager.current
    val now by model.player.now.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=10.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        pair.forEach { song ->
            val current=now.track?.id==song.id
            val liked=lib.likes.any { it.id==song.id }
            val shape=RoundedCornerShape(radius)
            Box(Modifier.weight(1f).aspectRatio(1f).clip(shape).background(Panel)
                .combinedClickable(onClick={
                    focus.clearFocus()
                    model.rememberSearch()
                    if(current) model.player.toggle() else model.player.play(songs,songs.indexOf(song))
                },onLongClick={ nav.overlay(Overlay.Menu(song)) })) {
                Cover(song,Modifier.matchParentSize(),radius)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(0f to Color.Black.copy(.14f),
                    .26f to Color.Transparent,.52f to Color.Transparent,1f to Color.Black.copy(.91f)))
                    .border(if(current) 2.dp else 1.dp,if(current) Lilac else Color.White.copy(.16f),shape))
                if(song.duration>0) Label(clock(song.duration),11,Color.White,FontWeight.SemiBold,
                    modifier=Modifier.align(Alignment.TopStart).padding(9.dp).background(Color.Black.copy(.55f),CircleShape)
                        .padding(horizontal=8.dp,vertical=4.dp))
                Row(Modifier.align(Alignment.TopEnd).padding(8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    if(current) Box(Modifier.size(30.dp).background(Color.Black.copy(.64f),CircleShape),contentAlignment=Alignment.Center) {
                        Icon(if(now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,null,Modifier.size(17.dp),tint=Color.White)
                    }
                    Box(Modifier.size(30.dp).clip(CircleShape).background(Color.Black.copy(.57f)).clickable { model.like(song) },
                        contentAlignment=Alignment.Center) {
                        Glyph(if(liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if(liked) R.string.unlike else R.string.like,if(liked) Lilac else Color.White,17.dp)
                    }
                }
                Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                    Label(song.title,14,Color.White,FontWeight.Bold,2)
                    Label(song.artist,12,Color.White.copy(.73f))
                }
            }
        }
        repeat(columns-pair.size) { Spacer(Modifier.weight(1f)) }
    }
}
