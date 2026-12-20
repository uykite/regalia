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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*

internal val genres = listOf("all-music" to R.string.all_genres,"hiphoprap" to R.string.hiphop,
    "electronic" to R.string.electronic,"pop" to R.string.pop,"rock" to R.string.rock,
    "danceedm" to R.string.dance,"indie" to R.string.indie)

@Composable internal fun Shelf(title: Int, songs: List<Track>, key: String) {
    val model = vm
    val nav = actions
    Section(stringResource(title)) { nav.go("list/$key") }
    LazyRow(contentPadding=PaddingValues(horizontal=20.dp),horizontalArrangement=Arrangement.spacedBy(13.dp)) {
        itemsIndexed(songs) { i, song ->
            Column(Modifier.width(look.shelf.dp).clip(RoundedCornerShape(radius)).combinedClickable(
                onClick={ model.player.play(songs,i) },onLongClick={ nav.overlay(Overlay.Menu(song)) })) {
                Cover(song,Modifier.fillMaxWidth().aspectRatio(1f),radius)
                Label(song.title,15,weight=FontWeight.SemiBold,modifier=Modifier.padding(top=9.dp))
                Label(song.artist,13,Quiet,modifier=Modifier.padding(top=2.dp))
            }
        }
    }
}

@Composable internal fun TrackRow(song: Track, rank: Int? = null, mix: String? = null, index: Int = -1,
                                  trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val model = vm
    val nav = actions
    val now by model.player.now.collectAsStateWithLifecycle()
    val progress by model.audio.progress.collectAsStateWithLifecycle()
    val lib by model.library.collectAsStateWithLifecycle()
    val playing = now.track?.id == song.id
    val side = if(look.compact) 42.dp else 53.dp
    val menu = { nav.overlay(Overlay.Menu(song,mix,index)) }
    Row(Modifier.fillMaxWidth().combinedClickable(onClick=onClick,onLongClick=menu)
        .padding(start=if (rank == null) 20.dp else 12.dp,end=6.dp,top=8.dp,bottom=8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if (rank != null) Box(Modifier.width(32.dp),contentAlignment=Alignment.Center) {
            Label(rank.toString().padStart(2,'0'),12,if(playing) Lilac else Quiet,FontWeight.SemiBold)
        }
        Box(contentAlignment=Alignment.Center) {
            Cover(song,Modifier.size(side),radius)
            if (playing) Box(Modifier.size(side).background(Ink.copy(.56f),RoundedCornerShape(radius)),
                contentAlignment=Alignment.Center) { Icon(Icons.Rounded.GraphicEq,null,tint=Lilac) }
        }
        Column(Modifier.padding(horizontal=12.dp).weight(1f)) {
            Label(song.title,16,if (playing) Lilac else White,FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                if (song.id in lib.downloads) {
                    Icon(Icons.Rounded.DownloadDone,null,Modifier.size(15.dp),tint=Lilac)
                    Spacer(Modifier.width(4.dp))
                }
                Label(song.artist,13,Quiet)
            }
        }
        if (trailing != null) trailing() else {
            val p = progress[song.id]
            if (p != null) Label(if (p >= 0) "$p%" else "…",12,Lilac)
            else if (song.duration > 0) Label(clock(song.duration),12,Quiet)
            Action(Icons.Rounded.MoreVert,R.string.more,Quiet,size=21.dp,click=menu)
        }
    }
}
