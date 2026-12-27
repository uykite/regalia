package app.regalia.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import coil.compose.AsyncImage
import kotlin.math.abs

@Composable internal fun DiscoverCatalog() {
    val style=look
    val feed by vm.feed.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth()) {
        style.browse.filter { style.visible("browse",it) }.forEach { section ->
            key(section) {
                when(section) {
                    "featured" -> FeaturedMixes()
                    "genres" -> GenreCatalog()
                    "artists" -> ArtistRail(feed.items)
                    "popular" -> if(feed.items.isNotEmpty()) Shelf(R.string.popular_now,feed.items.take(12),"chart")
                }
            }
        }
    }
}

@Composable private fun ArtistRail(tracks: List<Track>) {
    val model=vm
    val artists=remember(tracks) { tracks.filter { it.artist.isNotBlank() }.distinctBy { it.artist }.take(12) }
    if(artists.isEmpty()) return
    Section(stringResource(R.string.top_artists))
    LazyRow(
        modifier = if (look.mode == "bento") Modifier.fillMaxWidth().edgeFade(16.dp) else Modifier.fillMaxWidth(),
        contentPadding=PaddingValues(horizontal=16.dp),
        horizontalArrangement=Arrangement.spacedBy(9.dp)
    ) {
        items(artists) { song ->
            Row(Modifier.frost(25.dp).clickable { model.find(song.artist,kind=Kind.ARTIST,submit=true) }
                .padding(start=4.dp,end=13.dp,top=4.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically) {
                Cover(song,Modifier.size(35.dp),18.dp)
                Label(song.artist,13,modifier=Modifier.widthIn(max=140.dp).padding(start=8.dp))
            }
        }
    }
}

@Composable private fun FeaturedMixes() {
    val pager=rememberPagerState(pageCount={ moods.size+1 })
    val moving=look.motion
    val intensity=look.lightStrength()
    val accent=Lilac
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=3.dp)) {
        val width=maxWidth-32.dp
        val wide=width>=645.dp
        val pageWidth=if(wide) (width-12.dp)/2 else width
        val h=(pageWidth*.421f).coerceIn(149.dp,210.dp)
        val shape=RoundedCornerShape(radius)
        HorizontalPager(pager,modifier=Modifier.fillMaxWidth().testTag("featured-mixes"),
            pageSize=PageSize.Fixed(pageWidth),pageSpacing=12.dp,contentPadding=PaddingValues(horizontal=16.dp)) { index ->
            val mood=moods.getOrNull(index-1)
            val model=vm
            val nav=actions
            val daily by model.daily.collectAsStateWithLifecycle()
            val pending by model.dailyPending.collectAsStateWithLifecycle()
            val now by model.player.now.collectAsStateWithLifecycle()
            val songs=if(mood==null) daily else mixFeed(mood.id).items
            val first=songs.firstOrNull()
            val current=first!=null && now.queue.firstOrNull()?.id==first.id && now.queue.take(songs.size)==songs
            val playing=current && now.playing
            val title=stringResource(mood?.title ?: R.string.daily)
            val colors=deckColors(first)
            val hue=if(intensity>0) colors.edge else Panel
            val second=if(intensity>0) colors.opposite else Panel
            val focus=LocalFocusManager.current
            val open: () -> Unit = {
                focus.clearFocus()
                if(mood!=null) nav.go("mood/"+mood.id)
                else if(songs.isNotEmpty()) nav.go("list/daily") else model.playDaily()
            }
            val play: () -> Unit = {
                focus.clearFocus()
                when {
                    current -> model.player.toggle()
                    songs.isNotEmpty() -> model.player.play(songs)
                    mood==null -> model.playDaily()
                    else -> open()
                }
            }
            val bento = look.mode == "bento"
            if (bento) {
                Box(
                    Modifier.fillMaxWidth().height(h)
                        .bentoSurface(cardRadius, fill = Panel)
                        .clickable(onClickLabel = stringResource(R.string.open_mix), onClick = open)
                ) {
                    MixArtwork(first, Modifier.matchParentSize(), 0.dp)
                    Box(
                        Modifier.matchParentSize().background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.25f),
                                0.35f to Color.Transparent,
                                0.72f to Color.Black.copy(alpha = 0.62f),
                                1f to Color.Black.copy(alpha = 0.84f)
                            )
                        )
                    )
                    BentoBadge(
                        text = stringResource(if (mood == null) R.string.made_for else mood.genre),
                        accent = playing,
                        dot = playing,
                        onImage = true,
                        modifier = Modifier.align(Alignment.TopStart).padding(14.dp)
                    )
                    Row(
                        Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            BentoHeading(title, if (mood == null) 24 else 20, FontWeight.ExtraBold, lines = 1, color = Color.White)
                            if (first != null) Label(first.artist, 12, Color.White.copy(alpha = 0.82f), FontWeight.Medium, lines = 1)
                        }
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(accent).pressClick(0.88f, play),
                            contentAlignment = Alignment.Center
                        ) {
                            if (pending && mood == null) CircularProgressIndicator(Modifier.size(18.dp), color = AccentDark, strokeWidth = 2.dp)
                            else Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(22.dp), tint = AccentDark)
                        }
                    }
                    if (!wide) Row(
                        Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        repeat(pager.pageCount) { i ->
                            Box(Modifier.size(if (i == index) 14.dp else 5.dp, 5.dp)
                                .background(Color.White.copy(if (i == index) 0.95f else 0.45f), CircleShape))
                        }
                    }
                }
                return@HorizontalPager
            }
            Box(Modifier.fillMaxWidth().height(h).graphicsLayer {
                if(moving && !wide) {
                    val distance=abs(pager.currentPage-index+pager.currentPageOffsetFraction).coerceIn(0f,1f)
                    scaleX=1f-.045f*distance
                    scaleY=scaleX
                }
            }.drawBehind {
                if(intensity>0) {
                    val p=Offset(size.width*.72f,size.height*.52f)
                    val glow=size.height*.65f
                    drawCircle(Brush.radialGradient(listOf(hue.copy(.40f*intensity),hue.copy(0f)),p,glow),glow,p)
                }
            }.clip(shape).background(Color(0xFF151418)).clickable(onClickLabel=stringResource(R.string.open_mix),onClick=open)) {
                if(first!=null && first.art.isNotBlank() && intensity>0)
                    AsyncImage(first.art,null,Modifier.matchParentSize().alpha(.20f*intensity),contentScale=ContentScale.Crop)
                Box(Modifier.matchParentSize().drawBehind {
                    drawRect(Brush.horizontalGradient(0f to Color(0xF40E0D12),.51f to Color(0xDA110F15),1f to Color(0xA4120F14)))
                    val light=Offset(size.width*.82f,size.height*.43f)
                    drawRect(Brush.radialGradient(listOf(hue.copy(.90f*intensity),hue.copy(0f)),light,size.width*.70f))
                    val shadow=Offset(size.width*.56f,size.height*1.28f)
                    drawRect(Brush.radialGradient(listOf(second.copy(.72f*intensity),second.copy(0f)),shadow,size.width*.62f))
                    drawRect(Brush.verticalGradient(listOf(Color.White.copy(.06f),Color.Transparent,Color.Black.copy(.18f))))
                })
                val side=minOf(h*.76f,pageWidth*.324f)
                val hasArt=!first?.art.isNullOrBlank()
                Box(Modifier.align(Alignment.CenterEnd).padding(end=if(hasArt) 11.dp else 22.dp).width(if(hasArt) side*1.38f else side)
                    .height(side).graphicsLayer {
                        if(moving && !wide) translationX=(pager.currentPage-index+pager.currentPageOffsetFraction)*size.width*.11f
                    }) {
                    Vinyl(Modifier.size(side*.97f).align(Alignment.CenterEnd).shadow(9.dp,CircleShape),hue)
                    if(hasArt) {
                        val jacket=RoundedCornerShape(8.dp)
                        MixArtwork(first,Modifier.size(side).shadow(13.dp,jacket)
                            .border(1.dp,Brush.linearGradient(listOf(Color.White.copy(.52f),Color.White.copy(.045f),
                                Color.White.copy(.19f))),jacket),8.dp)
                    }
                }
                val compact=pageWidth.value/LocalDensity.current.fontScale<338
                Column(Modifier.fillMaxHeight().fillMaxWidth(if(hasArt) .52f else .62f)
                    .padding(start=if(compact) 13.dp else 18.dp,top=15.dp,bottom=15.dp),
                    verticalArrangement=Arrangement.Center) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Icon(Icons.Rounded.GraphicEq,null,Modifier.size(16.dp),tint=lerp(accent,Color.White,.22f))
                        Text(stringResource(if(mood==null) R.string.made_for else mood.genre).uppercase(),
                            Modifier.padding(start=5.dp),fontFamily=uiFont,fontSize=10.sp,fontWeight=FontWeight.Bold,
                            letterSpacing=1.3.sp,lineHeight=14.sp,maxLines=1,color=Color.White.copy(.86f))
                    }
                    Label(title,if(compact) 22 else if(mood==null) 30 else 24,Color.White,FontWeight.ExtraBold,
                        modifier=Modifier.padding(top=2.dp).basicMarquee())
                    if(first!=null && !compact) Label(first.artist,13,Color.White.copy(.73f),FontWeight.Medium)
                    Spacer(Modifier.height(if(compact) 10.dp else 13.dp))
                    val label=stringResource(if(playing) R.string.pause else R.string.listen)
                    Row(Modifier.heightIn(min=36.dp).clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(Color.White.copy(.96f),Color.White.copy(.82f))))
                        .border(1.dp,Color.White.copy(.55f),CircleShape)
                        .clickable(onClick=play,role=Role.Button).padding(start=11.dp,end=15.dp,top=6.dp,bottom=6.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        if(pending && mood==null) CircularProgressIndicator(Modifier.size(18.dp),color=Color.Black,strokeWidth=2.dp)
                        else Icon(if(playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,null,Modifier.size(20.dp),tint=Color(0xFF0E0E12))
                        Label(label,13,Color(0xFF0E0E12),FontWeight.Bold,modifier=Modifier.padding(start=4.dp))
                    }
                }
                if(!wide) Row(Modifier.align(Alignment.BottomEnd).padding(end=15.dp,bottom=9.dp),
                    horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    repeat(pager.pageCount) { i ->
                        Box(Modifier.size(if(i==index) 14.dp else 4.dp,4.dp)
                            .background(Color.White.copy(if(i==index) .93f else .44f),CircleShape))
                    }
                }
                Box(Modifier.matchParentSize().border(1.dp,Brush.linearGradient(listOf(Color.White.copy(.27f),
                    Color.White.copy(.05f),Color.White.copy(.24f))),shape))
            }
        }
    }
}

internal data class GenreVisual(val primary: Color, val secondary: Color, val icon: ImageVector)

internal fun genreVisual(id: String): GenreVisual = when (id) {
    "hiphoprap", "rap" -> GenreVisual(Color(0xFFFF6B2B), Color(0xFFC43E78), Icons.Rounded.Mic)
    "electronic", "pulse" -> GenreVisual(Color(0xFF2EC4FF), Color(0xFF6C5CE7), Icons.Rounded.GraphicEq)
    "pop" -> GenreVisual(Color(0xFFFF4D8D), Color(0xFFA855F7), Icons.Rounded.AutoAwesome)
    "rock", "drive" -> GenreVisual(Color(0xFFFF3B4E), Color(0xFFF59E0B), Icons.Rounded.Bolt)
    "danceedm" -> GenreVisual(Color(0xFFA855F7), Color(0xFF38BDF8), Icons.Rounded.Album)
    "indie", "calm" -> GenreVisual(Color(0xFF2DD4BF), Color(0xFF3B82F6), Icons.Rounded.Headphones)
    else -> GenreVisual(Color(0xFF8B7BFF), Color(0xFFFF6B2B), Icons.Rounded.MusicNote)
}

@Composable private fun GenreCatalog() {
    val model=vm
    val style=look
    val bento=style.mode=="bento"
    val list=style.genreList
    val nav=actions
    val focus=LocalFocusManager.current
    Row(Modifier.padding(start=16.dp,end=16.dp,top=if(bento) 20.dp else 12.dp,bottom=10.dp).fillMaxWidth(),
        verticalAlignment=Alignment.CenterVertically) {
        if (bento) BentoHeading(stringResource(R.string.genre_title),20,FontWeight.ExtraBold,lines=1,modifier=Modifier.weight(1f))
        else Label(stringResource(R.string.genre_title),18,weight=FontWeight.ExtraBold,modifier=Modifier.weight(1f))
        Row(Modifier.frost(22.dp).padding(3.dp)) {
            listOf(false,true).forEach { rows ->
                val selected=rows==list
                Box(Modifier.size(34.dp,28.dp).clip(CircleShape)
                    .background(if(selected) { if(bento) Lilac.copy(if(Ink.luminance()>.5f) .14f else .22f) else White.copy(.14f) } else Color.Transparent)
                    .semantics { this.selected=selected }.clickable(role=Role.Tab) {
                        if(!selected) model.edit { appearance(style.copy(genreList=rows)) }
                    },contentAlignment=Alignment.Center) {
                    Glyph(if(rows) Icons.AutoMirrored.Rounded.FormatListBulleted else Icons.Rounded.GridView,
                        if(rows) R.string.list else R.string.grid_view,if(selected) { if(bento) Lilac else White } else Quiet,17.dp)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
        val gap = if (bento) 12.dp else 10.dp
        val columns=when { list -> 1; maxWidth>=935.dp -> 6; maxWidth>=530.dp -> 3; else -> 2 }
        val rowHeight=if(list) 60.dp else (((maxWidth-gap*(columns-1))/columns)*.50f).coerceIn(78.dp,112.dp)
        val compact=maxWidth.value/columns/LocalDensity.current.fontScale<165f
        Column(verticalArrangement=Arrangement.spacedBy(gap)) {
            genres.drop(1).chunked(columns).forEach { group ->
                Row(horizontalArrangement=Arrangement.spacedBy(gap),modifier=Modifier.fillMaxWidth()) {
                    group.forEach { (id,title) ->
                        key(id) {
                            val visual=genreVisual(id)
                            val text=stringResource(title)
                            val open: () -> Unit = { focus.clearFocus(); nav.go("mood/$id") }
                            val mod=Modifier.weight(1f).height(rowHeight).testTag("genre-$id")
                            if(list) Row(mod.frost(cardRadius).clickable(onClick=open).padding(horizontal=11.dp,vertical=9.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                GenreIconBadge(visual,Modifier.size(46.dp),13.dp)
                                Label(text,15,White,FontWeight.Bold,modifier=Modifier.weight(1f).padding(horizontal=13.dp))
                                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,Modifier.size(19.dp),tint=Quiet)
                            } else GenreTile(visual,text,mod,compact,open)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun GenreIconBadge(visual: GenreVisual, mod: Modifier, corner: Dp = 11.dp) {
    val light=Ink.luminance()>.5f
    val shape=RoundedCornerShape(corner)
    val base=if(light) lerp(Panel,visual.primary,.12f) else lerp(Ink,visual.primary,.18f)
    Box(mod.clip(shape)
        .background(Brush.radialGradient(listOf(visual.primary.copy(if(light) .24f else .34f),base)))
        .border(1.dp,Brush.linearGradient(listOf(visual.primary.copy(.55f),visual.secondary.copy(.18f))),shape),
        contentAlignment=Alignment.Center) {
        Icon(visual.icon,null,Modifier.fillMaxSize(.52f),tint=if(light) visual.primary else lerp(visual.primary,Color.White,.35f))
    }
}

@Composable private fun GenreTile(visual: GenreVisual,title: String,mod: Modifier,compact: Boolean,open: () -> Unit) {
    val bento=look.mode=="bento"
    val light=Ink.luminance()>.5f
    if (bento) {
        Box(mod.bentoSurface(cardRadius, fill = Panel).pressClick(0.96f, open)) {
            Canvas(Modifier.matchParentSize()) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(visual.primary.copy(if (light) 0.14f else 0.22f), Color.Transparent),
                        center = Offset(size.width * 0.88f, size.height * 0.18f),
                        radius = size.width * 0.78f
                    ),
                    radius = size.width * 0.78f,
                    center = Offset(size.width * 0.88f, size.height * 0.18f)
                )
            }
            Column(
                Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                GenreIconBadge(visual, Modifier.size(30.dp), 9.dp)
                BentoHeading(title, if (compact) 14 else 15, FontWeight.Bold, lines = 2)
            }
        }
        return
    }
    val shape=RoundedCornerShape(cardRadius)
    val base=if(light) lerp(Panel,visual.primary,.08f) else lerp(Ink,Panel,.72f)
    val glowStrength=if(light) .18f else .24f
    Box(mod.clip(shape).background(base).clickable(onClick=open)) {
        Canvas(Modifier.matchParentSize()) {
            val w=size.width
            val h=size.height
            drawCircle(
                Brush.radialGradient(
                    listOf(visual.primary.copy(glowStrength), Color.Transparent),
                    center=Offset(w*.82f,h*.18f),
                    radius=w*.88f
                ),
                radius=w*.88f,
                center=Offset(w*.82f,h*.18f)
            )
            drawCircle(
                Brush.radialGradient(
                    listOf(visual.secondary.copy(glowStrength*.78f), Color.Transparent),
                    center=Offset(w*.14f,h*.95f),
                    radius=w*.72f
                ),
                radius=w*.72f,
                center=Offset(w*.14f,h*.95f)
            )
            val arcCenter=Offset(w*.92f,h*.22f)
            val lineTint=if(light) visual.primary.copy(.14f) else Color.White.copy(.09f)
            listOf(.30f,.50f,.70f).forEach { factor ->
                drawCircle(lineTint,h*factor,arcCenter,style=Stroke(1.dp.toPx()))
            }
        }
        Box(Modifier.matchParentSize().border(1.dp,
            Brush.linearGradient(listOf(visual.primary.copy(if(light) .34f else .28f),
                White.copy(.06f),visual.secondary.copy(.20f))),shape))
        GenreIconBadge(visual,Modifier.align(Alignment.TopStart).padding(10.dp).size(28.dp),9.dp)
        Label(title,if(compact) 13 else 15,White,FontWeight.Bold,2,
            Modifier.align(Alignment.BottomStart).padding(horizontal=11.dp,vertical=9.dp))
    }
}
