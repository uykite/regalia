package app.regalia.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import app.regalia.R
import app.regalia.data.*
import coil.compose.AsyncImage
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.zIndex

@Composable internal fun FontEditor(d: Look, update: (Look) -> Unit, load: () -> Unit) {
    PanelGroup(R.string.font,Icons.Rounded.TextFields) {
        fonts.filter { it!="custom" || d.customFont.isNotEmpty() }.forEach { font ->
            ThemeProvider(d.copy(font=font,scale=100,textSize=100)) {
                Row(Modifier.fillMaxWidth().clickable { update(d.copy(font=font)) }.padding(horizontal=16.dp,vertical=13.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    val title=when(font) {
                        "system" -> stringResource(R.string.system)
                        "custom" -> stringResource(R.string.loaded_font)
                        else -> font.replaceFirstChar { it.uppercase() }
                    }
                    Label("Аа",20,weight=FontWeight.Bold,modifier=Modifier.width(47.dp))
                    Label(title,16,modifier=Modifier.weight(1f))
                    if (d.font==font) Icon(Icons.Rounded.CheckCircle,null,tint=Lilac)
                }
            }
        }
        MenuLine(Icons.Rounded.FileUpload,stringResource(R.string.font_import),onClick=load)
    }
    PanelGroup(R.string.edit_dimensions,Icons.Rounded.FormatSize) {
        TuneRow(R.string.text_size,d.textSize,85..125) { update(d.copy(textSize=it)) }
        TuneRow(R.string.ui_scale,d.scale,85..115) { update(d.copy(scale=it)) }
    }
}

@Composable internal fun WallpaperEditor(d: Look, update: (Look) -> Unit, add: () -> Unit) {
    val context=LocalContext.current
    PanelGroup(R.string.walls,Icons.Rounded.Wallpaper) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(14.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            (d.walls+builtInWalls).distinct().forEachIndexed { index,id ->
                val selected=id in d.walls
                Box(Modifier.size(78.dp,104.dp).clip(RoundedCornerShape(13.dp)).background(Panel)
                    .border(if(selected) 2.dp else 1.dp,if(selected) Lilac else Edge,RoundedCornerShape(13.dp))
                    .clickable {
                        if (selected) update(d.copy(walls=d.walls-id))
                        else if (d.walls.size<12) update(d.copy(walls=d.walls+id))
                    }.padding(4.dp)) {
                    if (id in builtInWalls) {
                        MixArtwork(mixLead(id),Modifier.matchParentSize(),10.dp)
                        val desc=stringResource(R.string.edit_image,index+1)
                        Box(Modifier.matchParentSize().semantics { contentDescription=desc })
                        val title=if(id=="daily") R.string.daily else moods.first { it.id==id }.title
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(.65f)).padding(4.dp)) {
                            Label(stringResource(title),10,Color.White,FontWeight.SemiBold,2)
                        }
                    } else AsyncImage(imageSource(context,id),stringResource(R.string.edit_image,index+1),
                        Modifier.matchParentSize().clip(RoundedCornerShape(10.dp)),contentScale=ContentScale.Crop)
                    if (selected) Icon(Icons.Rounded.Check,null,Modifier.align(Alignment.TopEnd).padding(5.dp)
                        .size(22.dp).background(Lilac,CircleShape).padding(3.dp),tint=AccentDark)
                }
            }
        }
        EditorHint(if (d.walls.size>=12) R.string.edit_limit else R.string.edit_wall_hint)
        if (d.walls.size<12) MenuLine(Icons.Rounded.AddPhotoAlternate,stringResource(R.string.add_wall),onClick=add)
        if(d.walls.isNotEmpty()) {
            MenuLine(Icons.Rounded.HideImage,stringResource(R.string.remove_wall)) { update(d.copy(walls=emptyList())) }
            TuneRow(R.string.opacity,d.imageOpacity,0..100) { update(d.copy(imageOpacity=it)) }
            TuneRow(R.string.dim,d.dim,0..95) { update(d.copy(dim=it)) }
            TuneRow(R.string.blur,d.blur,0..50," dp") { update(d.copy(blur=it)) }
        }
        if (d.walls.size>1) {
            ToggleRow(stringResource(R.string.slideshow),d.rotation>0) { update(d.copy(rotation=if(it) 5 else 0)) }
            if (d.rotation>0) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=10.dp),
                    horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    listOf(1,5,15,30,60,180,1440).forEach { t ->
                        Pill(stringResource(R.string.minutes,t),d.rotation==t) { update(d.copy(rotation=t)) }
                    }
                }
                ToggleRow(stringResource(R.string.rotate_random),d.random) { update(d.copy(random=it)) }
            }
        }
    }
    PanelGroup(R.string.background,Icons.Rounded.BlurOn) {
        ToggleRow(stringResource(R.string.show_arts),d.artColors) { update(d.copy(artColors=it)) }
        if (d.artColors) {
            ToggleRow(stringResource(R.string.animation),d.motion) { update(d.copy(motion=it)) }
            TuneRow(R.string.glow,d.glow,0..100) { update(d.copy(glow=it)) }
        }
        ToggleRow(stringResource(R.string.live_visualizer),d.visualizer) { update(d.copy(visualizer=it)) }
        if (d.visualizer) {
            ToggleRow(stringResource(R.string.player_spectrum),d.spectrum) { update(d.copy(spectrum=it)) }
        }
    }
}

private val rowTitles=mapOf(
    "home" to R.string.home,"search" to R.string.search,"library" to R.string.library,
    "featured" to R.string.section_mix,"genres" to R.string.genre_title,"artists" to R.string.top_artists,
    "shortcuts" to R.string.quick_access,"recent" to R.string.recent,"daily" to R.string.made_for,
    "popular" to R.string.popular_now,"similar" to R.string.similar,"frequent" to R.string.frequent,
    "chart" to R.string.trending,"likes" to R.string.likes,"offline" to R.string.downloads,
    "history" to R.string.history,"playlists" to R.string.playlists,"wave" to R.string.current_wave,
    "discover" to R.string.station_discover,"like" to R.string.like,"shuffle" to R.string.shuffle,
    "repeat" to R.string.edit_repeat,"lyrics" to R.string.lyrics,"download" to R.string.download,
    "eq" to R.string.equalizer,"timer" to R.string.sleep,"queue" to R.string.queue,
    "add" to R.string.add_to,"play" to R.string.play,"next" to R.string.next,"previous" to R.string.previous
)
private val zones=listOf(R.string.zone_title,R.string.zone_left,R.string.zone_right,R.string.zone_bottom)

@Composable internal fun LayoutEditor(d: Look, update: (Look) -> Unit) {
    val model=vm
    val groups = buildList {
        add("home" to R.string.home)
        if (d.mode=="wave") add("stations" to R.string.edit_stations)
        add("player" to R.string.full_player)
        add("mini" to R.string.mini_player)
        add("nav" to R.string.nav_dock)
        add("library" to R.string.library)
        add("browse" to R.string.search)
    }
    var selected by rememberSaveable { mutableStateOf("home") }
    val group=groups.firstOrNull { it.first==selected } ?: groups.first()
    val key=group.first
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        groups.forEach { (id,title) -> Pill(stringResource(title),id==key) { selected=id } }
    }
    val order=when(key) {
        "player" -> d.player
        "mini" -> d.mini
        "nav" -> d.nav
        "browse" -> d.browse
        "library" -> d.library
        "stations" -> d.stations
        else -> d.home
    }
    fun setOrder(start: Look, rows: List<String>) = when(key) {
        "player" -> start.copy(player=rows)
        "mini" -> start.copy(mini=rows)
        "nav" -> start.copy(nav=rows)
        "browse" -> start.copy(browse=rows)
        "library" -> start.copy(library=rows)
        "stations" -> start.copy(stations=rows)
        else -> start.copy(home=rows)
    }
    fun move(id: String, delta: Int) {
        val next=order.toMutableList()
        val index=next.indexOf(id)
        val target=(index+delta).coerceIn(order.indices)
        if (index!=target) { next.add(target,next.removeAt(index)); update(setOrder(d,next)) }
    }
    if(key in setOf("player","mini","nav")) LayoutPreview(d,key)
    PanelGroup(group.second,Icons.Rounded.Reorder) {
        EditorHint(R.string.layout_tip)
        if (key=="nav") EditorHint(R.string.edit_dock_tip)
        order.forEachIndexed { index,id ->
            key(key,id) {
                val visible=d.visible(key,id)
                val label=stringResource(if(key=="stations" && id=="similar") R.string.station_likes else rowTitles.getValue(id))
                val up=stringResource(R.string.move_up)
                val down=stringResource(R.string.move_down)
                val moveLabel=stringResource(R.string.move)
                var drag by remember { mutableFloatStateOf(0f) }
                var menu by remember { mutableStateOf(false) }
                val handler by rememberUpdatedState<(Int) -> Unit> { delta -> move(id,delta) }
                val height=if(key=="player") 66.dp else 54.dp
                Row(Modifier.fillMaxWidth().height(height).zIndex(if(drag!=0f) 2f else 0f)
                    .graphicsLayer { translationY=drag }
                    .background(if(drag!=0f) Panel else Color.Transparent,RoundedCornerShape(12.dp))
                    .padding(end=6.dp),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).semantics {
                        contentDescription="$moveLabel · $label"
                        customActions=buildList {
                            if(index>0) add(CustomAccessibilityAction(up) { handler(-1); true })
                            if(index<order.lastIndex) add(CustomAccessibilityAction(down) { handler(1); true })
                        }
                    }.pointerInput(key,id,index) {
                        val step=height.toPx()
                        detectDragGestures(onDragCancel={ drag=0f },onDragEnd={
                            val offset=(drag/step).roundToInt()
                            drag=0f
                            handler(offset)
                        }) { change,amount ->
                            change.consume()
                            drag=(drag+amount.y).coerceIn(-step*index,step*(order.lastIndex-index))
                        }
                    },contentAlignment=Alignment.Center) {
                        Icon(Icons.Rounded.DragIndicator,null,tint=Quiet)
                    }
                    Column(Modifier.weight(1f).clickable(enabled=key=="player") { menu=true }) {
                        Label(label,15,if(visible) White else Quiet,FontWeight.Medium,2)
                        if (key=="player") Label(stringResource(zones[d.zone(id)]),12,Quiet)
                    }
                    if (key=="player") Box {
                        Action(Icons.Rounded.UnfoldMore,R.string.zone_switch,Quiet) { menu=true }
                        DropdownMenu(menu,{ menu=false },containerColor=Panel) {
                            zones.forEachIndexed { i,name ->
                                DropdownMenuItem(text={ Label(stringResource(name),14) },onClick={
                                    update(d.copy(zones=d.zones + (id to i))); menu=false
                                },trailingIcon={ if (d.zone(id)==i) Icon(Icons.Rounded.Check,null,tint=Lilac) })
                            }
                        }
                    }
                    if ((key=="mini" && id=="play") || (key=="nav" && id=="home"))
                        Icon(Icons.Rounded.Lock,null,Modifier.padding(horizontal=15.dp).size(18.dp),tint=Quiet)
                    else Action(if(visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        if(visible) R.string.hide else R.string.show,if(visible) White else Quiet,21.dp) {
                        val name="$key.$id"
                        val next=d.copy(hidden=if(visible) d.hidden+name else d.hidden-name)
                        if(runCatching { next.checked() }.isSuccess) update(next) else model.notify(R.string.edit_minimum)
                    }
                }
            }
        }
        HorizontalDivider(color=Edge)
        MenuLine(Icons.Rounded.RestartAlt,stringResource(R.string.edit_reset_order)) {
            val base=Look().style(d.mode)
            val rows=when(key) {
                "player" -> base.player
                "mini" -> base.mini
                "nav" -> base.nav
                "browse" -> base.browse
                "library" -> base.library
                "stations" -> base.stations
                else -> base.home
            }
            update(setOrder(d,rows).copy(genreList=if(key=="browse") base.genreList else d.genreList,
                zones=if(key=="player") base.zones else d.zones,
                hidden=d.hidden.filterNot { it.startsWith("$key.") }.toSet()+base.hidden.filter { it.startsWith("$key.") }))
        }
    }
    if(key!="stations") PanelGroup(R.string.customize,Icons.Rounded.Tune) {
        when (key) {
            "home" -> {
                if(d.mode=="wave") ToggleRow(stringResource(R.string.edit_hide_deck),d.showDeck) { update(d.copy(showDeck=it)) }
                TuneRow(R.string.quick_rows,d.rows,1..4,"") { update(d.copy(rows=it)) }
                TuneRow(R.string.shelf_size,d.shelf,110..195," dp") { update(d.copy(shelf=it)) }
                TuneRow(R.string.rounding,d.corners,0..32," dp") { update(d.copy(corners=it)) }
                ToggleRow(stringResource(R.string.edit_density),d.compact) { update(d.copy(compact=it)) }
            }
            "player" -> {
                TuneRow(R.string.cover_size,d.coverSize,65..105) { update(d.copy(coverSize=it)) }
                TuneRow(R.string.cover_opacity,d.coverOpacity,25..100) { update(d.copy(coverOpacity=it)) }
            }
            "browse" -> ToggleRow(stringResource(R.string.genre_list),d.genreList) { update(d.copy(genreList=it)) }
            "mini" -> TuneRow(R.string.opacity,d.miniOpacity,35..100) { update(d.copy(miniOpacity=it)) }
            "nav" -> {
                ToggleRow(stringResource(R.string.floating),d.floating) { update(d.copy(floating=it)) }
                ToggleRow(stringResource(R.string.dock_labels),d.labels) { update(d.copy(labels=it)) }
            }
            else -> ToggleRow(stringResource(R.string.edit_density),d.compact) { update(d.copy(compact=it)) }
        }
    }
}

private fun buttonIcon(id: String): ImageVector = when(id) {
    "like" -> Icons.Rounded.FavoriteBorder
    "shuffle" -> Icons.Rounded.Shuffle
    "repeat" -> Icons.Rounded.Repeat
    "lyrics" -> Icons.Rounded.Lyrics
    "download" -> Icons.Rounded.Download
    "eq" -> Icons.Rounded.Tune
    "timer" -> Icons.Rounded.Bedtime
    "queue" -> Icons.AutoMirrored.Rounded.QueueMusic
    "add" -> Icons.Rounded.AddCircleOutline
    "play" -> Icons.Rounded.PlayArrow
    "next" -> Icons.Rounded.SkipNext
    "previous" -> Icons.Rounded.SkipPrevious
    "home" -> Icons.Rounded.Home
    "search" -> Icons.Rounded.Search
    else -> Icons.Rounded.LibraryMusic
}

@Composable private fun LayoutPreview(d: Look, group: String) {
    val now by vm.player.now.collectAsState()
    val sample=now.track ?: mixLead("daily")
    val buttons=d.player.filter { d.visible("player",it) }
    val dark=d.mode=="spotify"
    val playColor=if(dark) White else Lilac
    @Composable fun icons(items: List<String>,modifier: Modifier=Modifier) {
        Row(modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            items.forEach { id ->
                Icon(buttonIcon(id),null,Modifier.size(if(id=="play") 26.dp else 19.dp),tint=White)
            }
        }
    }
    Column(Modifier.fillMaxWidth().frost(if(group=="nav" && d.floating) 32.dp else 18.dp,
        base=Panel.copy(if(group=="mini") d.miniOpacity/100f else .88f)).padding(14.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if (group=="nav") {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceAround) {
                d.nav.filter { d.visible(group,it) }.forEach { id ->
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Icon(buttonIcon(id),null,Modifier.size(21.dp),tint=if(id=="home") White else Quiet)
                        if (d.labels) Label(stringResource(rowTitles.getValue(id)),11,if(id=="home") White else Quiet)
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                MixArtwork(sample,Modifier.size(if(group=="mini") 42.dp else (54*d.coverSize/100).dp)
                    .alpha(if(group=="player") d.coverOpacity/100f else 1f),radius.coerceAtMost(16.dp))
                Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
                    Label(sample?.title ?: stringResource(R.string.daily),15,weight=FontWeight.Bold)
                    Label(sample?.artist ?: d.profile,12,Quiet)
                }
                icons(if (group=="mini") d.mini.filter { d.visible(group,it) } else buttons.filter { d.zone(it)==0 },
                    Modifier.widthIn(max=144.dp))
            }
            if (group=="player") {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    icons(buttons.filter { d.zone(it)==1 },Modifier.weight(1f))
                    Icon(Icons.Rounded.SkipPrevious,null,Modifier.size(26.dp),tint=White)
                    Icon(Icons.Rounded.PlayArrow,null,Modifier.padding(horizontal=16.dp).size(40.dp)
                        .background(playColor,CircleShape).padding(6.dp),tint=playColor.contrast())
                    Icon(Icons.Rounded.SkipNext,null,Modifier.size(26.dp),tint=White)
                    Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd) {
                        icons(buttons.filter { d.zone(it)==2 })
                    }
                }
                val bottom=buttons.filter { d.zone(it)==3 }
                if (bottom.isNotEmpty()) {
                    HorizontalDivider(color=Edge)
                    icons(bottom)
                }
            }
        }
    }
}
