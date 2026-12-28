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
import androidx.compose.ui.semantics.*
import app.regalia.data.Library

internal val LocalRail = compositionLocalOf { false }

@Composable internal fun DesktopRail(route: String,mod: Modifier) {
    val nav=actions
    val style=look
    val library by vm.library.collectAsStateWithLifecycle()
    Column(mod.background(lerp(Ink,Panel,.62f).copy(.95f)).statusBarsPadding().navigationBarsPadding().padding(horizontal=10.dp),
        horizontalAlignment=Alignment.CenterHorizontally) {
        if(style.avatar.isNotEmpty() || style.profile!="Regalia") Row(Modifier.fillMaxWidth().height(55.dp).padding(start=4.dp),verticalAlignment=Alignment.CenterVertically) {
            Avatar()
            Label(style.profile,17,weight=FontWeight.Bold,modifier=Modifier.padding(start=9.dp))
        }
        @Composable fun navRow(path: String,res: Int,icon: ImageVector) {
            val label=stringResource(res)
            val chosen=route==path
            Row(Modifier.padding(vertical=3.dp).fillMaxWidth().height(38.dp)
                .then(if(chosen) Modifier.frost(9.dp,true) else Modifier.clip(RoundedCornerShape(9.dp)))
                .semantics { contentDescription=label; selected=chosen }
                .clickable { if(!chosen) nav.go(path) },verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(19.dp).background(if(chosen) White else Color.Transparent,CircleShape))
                Icon(icon,null,Modifier.padding(horizontal=9.dp).size(18.dp),tint=if(chosen) White else Quiet)
                Label(label,13,if(chosen) White else Quiet,FontWeight.Medium,2,Modifier.weight(1f).padding(end=4.dp))
            }
        }
        Column(Modifier.weight(1f).padding(top=8.dp).verticalScroll(rememberScrollState())) {
            style.nav.filter { style.visible("nav",it) }.forEach { id ->
                when(id) {
                    "home" -> {
                        navRow(id,R.string.home,Icons.Outlined.Home)
                        navRow("wave",R.string.my_wave,Icons.Rounded.AutoAwesome)
                        navRow("dj",R.string.dj_title,Icons.Rounded.GraphicEq)
                    }
                    "library" -> navRow(id,R.string.library,Icons.Outlined.LibraryMusic)
                    else -> navRow(id,R.string.search,Icons.Outlined.Search)
                }
            }
            Text(stringResource(R.string.quick_access).uppercase(),fontFamily=uiFont,fontSize=10.sp,fontWeight=FontWeight.SemiBold,
                color=Quiet.copy(.73f),letterSpacing=.9.sp,modifier=Modifier.padding(start=10.dp,top=21.dp,bottom=8.dp))
            navRow("list/history",R.string.history,Icons.Outlined.History)
            navRow("list/likes",R.string.likes,Icons.Outlined.FavoriteBorder)
            navRow("list/offline",R.string.downloads,Icons.Outlined.Download)
            if (style.pins.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical=9.dp),color=Edge)
            style.pins.mapNotNull { id -> library.mixes.find { it.id==id } }.forEach { mix ->
                Row(Modifier.fillMaxWidth().clickable { nav.go("list/"+mix.id) }.padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
                    Cover(library.entries(mix.id).firstOrNull()?.art.orEmpty(),Modifier.size(27.dp),7.dp,mix.id)
                    Label(mix.name,13,modifier=Modifier.padding(start=9.dp))
                }
            }
        }
        HorizontalDivider(color=Edge)
        navRow("appearance",R.string.appearance,Icons.Outlined.Palette)
        navRow("settings",R.string.settings,Icons.Outlined.Settings)
        Spacer(Modifier.height(9.dp))
    }
}

@Composable internal fun DesktopShelf(lib: Library,chart: List<Track>) {
    val model=vm
    val nav=actions
    val style=look
    var index by rememberSaveable { mutableIntStateOf(0) }
    val entries=listOf(R.string.quick_access,R.string.likes,R.string.popular_now,R.string.playlists,R.string.downloads)
    val selection=when(index) {
        1 -> lib.likes
        2 -> chart
        4 -> lib.downloads.mapNotNull(lib.byId::get)
        else -> emptyList()
    }
    Column(Modifier.fillMaxWidth().padding(top=10.dp)) {
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),
                horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                entries.forEachIndexed { i,title ->
                    val active=i==index
                    val bg=if(active) Lilac.copy(.16f) else White.copy(.045f)
                    val rim=if(active) Lilac.copy(.48f) else Edge
                    Label(stringResource(title),12,if(active) White else Quiet,if(active) FontWeight.Bold else FontWeight.Medium,
                        modifier=Modifier.clip(CircleShape).background(bg).border(1.dp,rim,CircleShape)
                            .clickable { index=i }.padding(horizontal=13.dp,vertical=7.dp))
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            if(index==0 || index==3) {
                val mixes=if(index==0) style.pins.mapNotNull { id -> lib.mixes.find { it.id==id } } else lib.mixes
                items(mixes) { mix ->
                    DesktopTile(mix.name,{ nav.go("list/"+mix.id) }) {
                        Cover(lib.entries(mix.id).firstOrNull()?.art.orEmpty(),Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp),mix.id)
                    }
                }
            }
            when(index) {
                0 -> {
                    item { DesktopTile(stringResource(R.string.likes),{ nav.go("list/likes") }) { CollectionBadge(1,Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp)) } }
                    item { DesktopTile(stringResource(R.string.daily),{ nav.go("list/daily") }) {
                        MixArtwork(mixLead("daily"),Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp))
                    } }
                    items(lib.recent.take(style.rows*2)) { song ->
                        DesktopTile(song.title,{ model.player.play(lib.recent,lib.recent.indexOf(song)) }) {
                            Cover(song,Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp))
                        }
                    }
                    items(moods) { item -> DesktopTile(stringResource(item.title),{ nav.go("mood/"+item.id) }) {
                        MixArtwork(mixLead(item.id),Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp))
                    } }
                }
                3 -> item { DesktopTile(stringResource(R.string.create),{ nav.overlay(Overlay.Edit()) }) {
                    Icon(Icons.Rounded.Add,null,Modifier.size(34.dp),tint=Lilac)
                } }
                else -> {
                    if(selection.isEmpty()) item {
                        Label(stringResource(when(index) { 1 -> R.string.no_likes; 4 -> R.string.no_downloads; else -> R.string.no_tracks }),
                            14,Quiet,lines=2,modifier=Modifier.widthIn(max=300.dp).padding(vertical=19.dp))
                    }
                    items(selection) { item -> DesktopTile(item.title,{ model.player.play(selection,selection.indexOf(item)) }) {
                        Cover(item,Modifier.fillMaxSize(),cardRadius.coerceAtMost(14.dp))
                    } }
                }
            }
        }
    }
}

@Composable private fun DesktopTile(title: String,click: () -> Unit,art: @Composable () -> Unit) {
    val corner=cardRadius.coerceAtMost(14.dp)
    Column(Modifier.width((look.shelf*.73f).dp).clickable(onClick=click)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(corner)).background(Panel),
            contentAlignment=Alignment.Center) {
            art()
            Box(Modifier.matchParentSize().border(1.dp,White.copy(.11f),RoundedCornerShape(corner)))
        }
        Label(title,12,White.copy(.92f),FontWeight.SemiBold,modifier=Modifier.padding(top=7.dp))
    }
}
