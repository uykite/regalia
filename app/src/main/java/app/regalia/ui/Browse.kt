package app.regalia.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*

internal val genres = listOf("all-music" to R.string.all_genres,"hiphoprap" to R.string.hiphop,
    "electronic" to R.string.electronic,"pop" to R.string.pop,"rock" to R.string.rock,
    "danceedm" to R.string.dance,"indie" to R.string.indie)

@Composable internal fun Shelf(title: Int, songs: List<Track>, key: String) {
    val model = vm
    val nav = actions
    val artCorner = cardRadius.coerceAtMost(14.dp)
    Section(stringResource(title)) { nav.go("list/$key") }
    LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        itemsIndexed(songs) { i, song ->
            Column(Modifier.width(look.shelf.dp).clip(RoundedCornerShape(artCorner)).combinedClickable(
                onClick={ model.player.play(songs,i) },onLongClick={ nav.overlay(Overlay.Menu(song)) })) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                    Cover(song,Modifier.matchParentSize(),artCorner)
                    Box(Modifier.matchParentSize().border(1.dp,White.copy(.10f),RoundedCornerShape(artCorner)))
                }
                Label(song.title,14,weight=FontWeight.SemiBold,modifier=Modifier.padding(top=8.dp))
                Label(song.artist,12,Quiet,modifier=Modifier.padding(top=2.dp))
            }
        }
    }
}

@Composable internal fun TrackRow(song: Track, rank: Int? = null, mix: String? = null, index: Int = -1,
                                  quickLike: Boolean = false, highlighted: Boolean = false,
                                  trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val model = vm
    val nav = actions
    val now by model.player.now.collectAsStateWithLifecycle()
    val progress by model.audio.progress.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val playing = now.track?.id == song.id
    val liked = if (quickLike) lib.likes.any { it.id == song.id } else false
    val side = if(look.compact) 42.dp else 50.dp
    val corner = thumbRadius
    val menu = { nav.overlay(Overlay.Menu(song,mix,index)) }
    val rowFrame = if (playing || highlighted) {
        Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Lilac.copy(if (highlighted) .18f else .11f))
            .border(1.dp, Lilac.copy(if (highlighted) .65f else .28f), RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = menu)
            .padding(start = if (rank == null) 10.dp else 4.dp, end = 4.dp, top = 7.dp, bottom = 7.dp)
    } else {
        Modifier.combinedClickable(onClick = onClick, onLongClick = menu)
            .padding(start = if (rank == null) 16.dp else 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp)
    }
    Row(Modifier.fillMaxWidth().then(rowFrame), verticalAlignment=Alignment.CenterVertically) {
        if (rank != null) Box(Modifier.width(28.dp),contentAlignment=Alignment.Center) {
            Text(rank.toString().padStart(2,'0'),fontFamily=FontFamily.Monospace,fontSize=12.sp,
                color=if(playing) Lilac else Quiet,fontWeight=FontWeight.SemiBold)
        }
        Box(contentAlignment=Alignment.Center) {
            Cover(song,Modifier.size(side),corner)
            Box(Modifier.size(side).border(1.dp,White.copy(.09f),RoundedCornerShape(corner)))
            if (playing) Box(Modifier.size(side).background(Color.Black.copy(.48f),RoundedCornerShape(corner)),
                contentAlignment=Alignment.Center) { Icon(Icons.Rounded.GraphicEq,null,Modifier.size(20.dp),tint=Lilac) }
        }
        Column(Modifier.padding(horizontal=12.dp).weight(1f)) {
            Label(song.title,15,if (playing) Lilac else White,FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                if (song.id in lib.downloads) {
                    Icon(Icons.Rounded.DownloadDone,null,Modifier.size(14.dp),tint=Lilac)
                    Spacer(Modifier.width(4.dp))
                }
                Label(song.artist,12,Quiet)
            }
        }
        if (trailing != null) trailing() else {
            if (quickLike) {
                Action(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (liked) R.string.unlike else R.string.like,
                    if (liked) Lilac else Quiet, size = 19.dp, modifier = Modifier.size(34.dp)) {
                    model.like(song)
                }
            }
            val p = progress[song.id]
            if (p != null) Text(if (p >= 0) "$p%" else "…",fontFamily=FontFamily.Monospace,fontSize=11.sp,color=Lilac)
            else if (song.duration > 0) Text(clock(song.duration),fontFamily=FontFamily.Monospace,fontSize=11.sp,color=Quiet)
            Action(Icons.Rounded.MoreVert,R.string.more,Quiet,size=20.dp,modifier=Modifier.size(36.dp),click=menu)
        }
    }
}
