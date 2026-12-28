package app.regalia.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*

@Composable internal fun Search() {
    val model=vm
    val state by model.search.collectAsStateWithLifecycle()
    val history by model.queries.collectAsStateWithLifecycle()
    val localTracks by model.localTracks.collectAsStateWithLifecycle()
    val nav=actions
    val focus=LocalFocusManager.current
    val bottom=LocalBottom.current
    val keyboard=WindowInsets.ime.getBottom(LocalDensity.current)>0
    var showFilters by rememberSaveable { mutableStateOf(true) }
    val songs=remember(state.hits) { state.hits.mapNotNull(Hit::track) }
    val term=state.query.isNotBlank()
    val localMatches = remember(state.query, localTracks) {
        val q = state.query.trim().lowercase()
        if (q.isEmpty()) emptyList()
        else localTracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }.take(6)
    }
    val motion=look.motion
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=700.dp
        val short=maxHeight<445.dp
        val canShowFilters=!keyboard || maxHeight>=250.dp
        Column(Modifier.fillMaxSize()) {
            if (!short && !keyboard && !LocalRail.current) {
                Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=8.dp,bottom=7.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Label(stringResource(R.string.search),24,White,FontWeight.ExtraBold,
                        modifier=Modifier.weight(1f))
                    DeckButton(Icons.Outlined.History,R.string.history,size=36.dp) { nav.go("list/history") }
                    Spacer(Modifier.width(7.dp))
                    DeckButton(Icons.Outlined.Settings,R.string.settings,size=36.dp) { nav.go("settings") }
                }
            } else Spacer(Modifier.height(8.dp))

            Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                SearchField(state,Modifier.weight(1f),showFilters) { showFilters=!showFilters }
                if(wide && showFilters) {
                    Spacer(Modifier.width(14.dp))
                    SourceSwitch(state.source,Modifier.width(310.dp))
                }
            }
            FilterReveal(showFilters && canShowFilters) {
                Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
                    if(!wide) SourceSwitch(state.source,Modifier.fillMaxWidth().padding(top=8.dp))
                    KindTabs(state.kind)
                }
            }
            if(!showFilters) Spacer(Modifier.height(4.dp))
            // The empty landing page keeps its scroll and carousel position when changing services.
            key(term,if(term) state.kind else null,if(term) state.source else null) {
                val list=rememberLazyListState()
                val visibleKey=state.hits.firstOrNull()?.id
                var shownKey by rememberSaveable { mutableStateOf<String?>(null) }
                val reveal=remember { Animatable(1f) }
                LaunchedEffect(visibleKey) {
                    if (visibleKey!=null && visibleKey!=shownKey) {
                        shownKey=visibleKey
                        list.scrollToItem(0)
                        if (motion) {
                            reveal.snapTo(0f)
                            reveal.animateTo(1f,tween(230,easing=FastOutSlowInEasing))
                        } else reveal.snapTo(1f)
                    }
                }
                if (state.loading && state.hits.isNotEmpty())
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),color=Lilac,trackColor=Color.Transparent)
                LaunchedEffect(list) {
                    list.interactionSource.interactions.collect { if(it is DragInteraction.Start) focus.clearFocus() }
                }
                LazyColumn(Modifier.fillMaxSize().graphicsLayer {
                    alpha=if(state.loading && state.hits.isNotEmpty()) .66f else .62f+.38f*reveal.value
                    translationY=(1f-reveal.value)*10.dp.toPx()
                },state=list,contentPadding=PaddingValues(top=12.dp,bottom=bottom+16.dp)) {
                    when {
                        !term -> {
                            if(history.isNotEmpty()) item("queries") { RecentQueries(history) }
                            item("discover") { DiscoverCatalog() }
                        }
                        else -> {
                            if (localMatches.isNotEmpty()) {
                                item("local-header") {
                                    Label(
                                        stringResource(R.string.local_music),
                                        16, White, FontWeight.Bold,
                                        modifier = Modifier.padding(start = 18.dp, top = 4.dp, bottom = 6.dp)
                                    )
                                }
                                itemsIndexed(localMatches, key = { _, t -> "local-res-${t.id}" }) { idx, track ->
                                    TrackRow(track, quickLike = true) {
                                        focus.clearFocus()
                                        model.rememberSearch()
                                        model.recordManualPick(track)
                                        model.player.play(localMatches, idx)
                                    }
                                }
                            }
                            when {
                                state.loading && state.hits.isEmpty() -> items(4) { Skeleton() }
                                state.issue!=null -> item { Notice(Icons.Rounded.CloudOff,state.issue!!) { model.find(submit=true) } }
                                state.hits.isEmpty() && localMatches.isEmpty() -> item { Notice(Icons.Rounded.SearchOff,R.string.no_results) }
                                songs.isNotEmpty() -> {
                                    item("best-"+songs.first().id) { LeadingResult(songs) }
                                    if (songs.size>1) item("more-tracks") {
                                        Label(stringResource(R.string.search_results),18,White,FontWeight.Bold,
                                            modifier=Modifier.padding(start=18.dp,top=18.dp,bottom=12.dp))
                                    }
                                    itemsIndexed(songs.drop(1),key={ _,track -> track.id }) { i,track ->
                                        TrackRow(track,quickLike=true) {
                                            focus.clearFocus()
                                            model.rememberSearch()
                                            model.recordManualPick(track)
                                            model.player.play(songs,i+1)
                                        }
                                    }
                                }
                                state.hits.isNotEmpty() -> items(state.hits, key = Hit::id) { hit ->
                                    val isAlbum = hit.kind == Kind.ALBUM
                                    Row(Modifier.padding(horizontal=16.dp,vertical=4.dp).fillMaxWidth()
                                        .frost(16.dp).pressClick(.97f) {
                                            focus.clearFocus()
                                            model.rememberSearch()
                                            model.open(hit)
                                            nav.go("remote")
                                        }
                                        .padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Cover(hit.art,Modifier.size(54.dp),if(hit.kind==Kind.ARTIST) 28.dp else 12.dp,hit.id)
                                        Column(Modifier.weight(1f).padding(horizontal=13.dp)) {
                                            if(hit.kind == Kind.ARTIST) ArtistIdentity(hit)
                                            else {
                                                Label(hit.name,16,weight=FontWeight.SemiBold)
                                                val sub = if (isAlbum) {
                                                    listOfNotNull(
                                                        hit.by.takeIf { it.isNotBlank() },
                                                        hit.year.takeIf { it.isNotBlank() },
                                                        hit.trackCount.takeIf { it > 0 }?.let { stringResource(R.string.count, it.toInt()) }
                                                    ).joinToString(" · ")
                                                } else hit.by
                                                if(sub.isNotBlank()) Label(sub,12,Quiet,modifier=Modifier.padding(top=2.dp))
                                            }
                                        }
                                        if (isAlbum) {
                                            Box(Modifier.padding(end=6.dp)) {
                                                StatusBadge(stringResource(R.string.album_badge), false)
                                            }
                                        }
                                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight,null,tint=Quiet)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun SearchField(state: SearchState,mod: Modifier,expanded: Boolean,filters: () -> Unit) {
    val model=vm
    val focus=LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val request=remember { FocusRequester() }
    val fromHome by model.focusSearch.collectAsStateWithLifecycle()
    LaunchedEffect(fromHome) {
        if(fromHome) {
            request.requestFocus()
            model.focusSearch.value=false
        }
    }
    val bento = look.mode == "bento"
    val light = Ink.luminance() > 0.5f
    val shape=RoundedCornerShape(15.dp)
    val fg=White
    val accent=Lilac
    val hint=stringResource(R.string.search_sub)
    val rim by animateColorAsState(
        when {
            bento && focused -> accent
            bento -> bentoHairline()
            focused -> accent.copy(.84f)
            else -> fg.copy(.27f)
        },
        tween(170, easing = if (bento) BentoEaseOut else FastOutSlowInEasing),
        label="searchBorder"
    )
    val fieldMod = if (bento) {
        mod.clip(shape)
            .background(Panel)
            .border(if (focused) 2.dp else 1.dp, rim, shape)
            .heightIn(min=46.dp)
            .padding(start=14.dp,end=2.dp)
    } else {
        mod.clip(shape)
            .background(Brush.linearGradient(listOf(Panel.copy(.64f),Panel.copy(.46f))))
            .background(Brush.verticalGradient(listOf(fg.copy(.062f),fg.copy(.020f))))
            .border(1.dp,Brush.linearGradient(listOf(rim,rim.copy(alpha=rim.alpha*.34f),rim.copy(alpha=rim.alpha*.69f))),shape)
            .heightIn(min=44.dp).padding(start=14.dp,end=2.dp)
    }
    Row(fieldMod,verticalAlignment=Alignment.CenterVertically) {
        Icon(LineIcons.search,null,Modifier.size(21.dp),tint=if(focused) accent else fg.copy(.88f))
        BasicTextField(state.query,{ model.find(it) },Modifier.weight(1f).padding(start=10.dp)
            .focusRequester(request).onFocusChanged { focused=it.hasFocus }.semantics { contentDescription=hint },
            singleLine=true,textStyle=TextStyle(color=fg,fontFamily=uiFont,fontSize=15.sp,fontWeight=FontWeight.Medium),
            cursorBrush=SolidColor(accent),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={ focus.clearFocus(); model.find(submit=true) }),
            decorationBox={ inner ->
                Box(Modifier.fillMaxWidth().heightIn(min=45.dp),contentAlignment=Alignment.CenterStart) {
                    if(state.query.isEmpty()) Label(hint,14,fg.copy(.63f),FontWeight.Medium)
                    inner()
                }
            })
        if(state.query.isNotEmpty()) Action(Icons.Rounded.Close,R.string.clear,Quiet,20.dp,Modifier.size(35.dp)) { model.find("") }
        Box(Modifier.width(1.dp).height(18.dp).background(if (bento) bentoHairline() else fg.copy(.14f)))
        Action(Icons.Outlined.Tune,R.string.search_filter,if(expanded) fg.copy(.87f) else accent,20.dp,
            Modifier.size(42.dp).semantics { selected=expanded },click=filters)
    }
}

@Composable private fun SourceSwitch(current: Source,mod: Modifier) {
    val model=vm
    val bento=look.mode=="bento"
    val light=Ink.luminance()>.5f
    if (bento) {
        val trackFill = if (light) Color.Black.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.06f)
        Row(
            mod.clip(RoundedCornerShape(14.dp))
                .background(trackFill)
                .border(1.dp, bentoHairline(), RoundedCornerShape(14.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Source.entries.forEach { source ->
                val active = source == current
                val sc = source == Source.SC
                val brand = if (sc) Color(0xFFFF5500) else Color(0xFFFF3049)
                val bg by animateColorAsState(
                    if (active) Panel else Color.Transparent,
                    tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
                    label = "bentoSrcBg"
                )
                val fg by animateColorAsState(
                    if (active) White else Quiet,
                    tween(if (look.motion) 160 else 0, easing = BentoEaseOut),
                    label = "bentoSrcFg"
                )
                Row(
                    Modifier.weight(1f).heightIn(min = 34.dp)
                        .then(if (active) Modifier.bentoSurface(11.dp, elevation = if (light) 2.dp else 0.dp, fill = bg) else Modifier.clip(RoundedCornerShape(11.dp)))
                        .semantics { selected = active }
                        .clickable(role = Role.Tab) { if (!active) model.find(source = source) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        painterResource(if (sc) R.drawable.ic_soundcloud else R.drawable.ic_youtube),
                        null,
                        Modifier.size(if (sc) 20.dp else 17.dp, 14.dp),
                        tint = if (active) brand else brand.copy(alpha = 0.55f)
                    )
                    Spacer(Modifier.width(6.dp))
                    Label(if (sc) "SoundCloud" else "YouTube", 13, fg, if (active) FontWeight.SemiBold else FontWeight.Medium)
                }
            }
        }
        return
    }
    val shape=RoundedCornerShape(20.dp)
    Row(mod.clip(shape).background(Ink.copy(.56f)).border(1.dp,White.copy(.10f),shape).padding(2.dp)) {
        Source.entries.forEach { source ->
            val active=source==current
            val sc=source==Source.SC
            val brand=if(sc) Color(0xFFFF6319) else Color(0xFFFF3049)
            val wash by animateColorAsState(if(active) brand.copy(.18f) else Color.Transparent,tween(200),label="service")
            val rim by animateColorAsState(if(active) brand.copy(.54f) else Color.Transparent,tween(200),label="serviceRim")
            Row(Modifier.weight(1f).heightIn(min=32.dp).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(wash,wash.copy(alpha=wash.alpha*.46f))))
                .border(1.dp,Brush.linearGradient(listOf(rim,rim.copy(alpha=rim.alpha*.27f),rim.copy(alpha=rim.alpha*.45f))),CircleShape)
                .semantics { selected=active }.clickable(role=Role.Tab) { if(!active) model.find(source=source) }
                .padding(horizontal=5.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.Center) {
                Icon(painterResource(if(sc) R.drawable.ic_soundcloud else R.drawable.ic_youtube),null,
                    Modifier.size(if(sc) 22.dp else 18.dp,15.dp),tint=if(active) brand else lerp(brand,White,.22f))
                Spacer(Modifier.width(6.dp))
                Label(if(sc) "SoundCloud" else "YouTube",13,if(active) White else Quiet,
                    if(active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable private fun KindTabs(chosen: Kind) {
    val model=vm
    val accent=Lilac
    val bento=look.mode=="bento"
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top=if (bento) 8.dp else 6.dp,bottom=2.dp)) {
        val showIcons = maxWidth.value / LocalDensity.current.fontScale >= 400
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(if (bento) 6.dp else 5.dp)) {
            Kind.entries.forEach { kind ->
                val active=kind==chosen
                val fg by animateColorAsState(
                    when {
                        bento && active -> AccentDark
                        active -> White
                        else -> Quiet
                    },
                    tween(if (bento) 160 else 180),
                    label="tab"
                )
                val fill by animateColorAsState(
                    when {
                        bento && active -> accent
                        bento -> Panel
                        active -> accent.copy(.18f)
                        else -> White.copy(.045f)
                    },
                    tween(if (bento) 160 else 180),
                    label="tabFill"
                )
                val rim by animateColorAsState(
                    when {
                        bento && active -> accent
                        bento -> bentoHairline()
                        active -> accent.copy(.52f)
                        else -> Edge
                    },
                    tween(if (bento) 160 else 180),
                    label="tabRim"
                )
                val label=stringResource(when(kind) {
                    Kind.TRACK -> R.string.tracks
                    Kind.ALBUM -> R.string.albums
                    Kind.ARTIST -> R.string.artists
                    Kind.PLAYLIST -> R.string.playlists
                })
                val icon=when(kind) {
                    Kind.TRACK -> Icons.Rounded.GraphicEq
                    Kind.ALBUM -> Icons.Rounded.Album
                    Kind.ARTIST -> Icons.Outlined.Person
                    Kind.PLAYLIST -> Icons.AutoMirrored.Rounded.QueueMusic
                }
                val tabWeight = when (kind) {
                    Kind.PLAYLIST -> 1.18f
                    Kind.ALBUM -> 1.06f
                    Kind.ARTIST -> 1.04f
                    Kind.TRACK -> 0.88f
                }
                Row(Modifier.weight(tabWeight).heightIn(min=32.dp)
                    .clip(CircleShape)
                    .background(fill)
                    .border(1.dp,rim,CircleShape)
                    .semantics { selected=active }
                    .pressClick(.95f) { if(!active) model.find(kind=kind) }
                    .padding(horizontal=5.dp,vertical=6.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                    if(showIcons) {
                        Icon(icon,null,Modifier.size(15.dp),tint=if(bento && active) AccentDark else if(active) accent else fg)
                        Spacer(Modifier.width(4.dp))
                    }
                    Label(label,if(showIcons) 12 else 11,fg,if(active) FontWeight.Bold else FontWeight.Medium,1)
                }
            }
        }
    }
}

@Composable private fun RecentQueries(history: List<String>) {
    val model=vm
    val focus=LocalFocusManager.current
    Column(Modifier.padding(bottom=6.dp)) {
        Row(Modifier.padding(start=16.dp,end=12.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Label(stringResource(R.string.recent_search),16,weight=FontWeight.Bold,modifier=Modifier.weight(1f))
            TextButton(onClick=model::clearSearch) { Label(stringResource(R.string.clear),13,Quiet,FontWeight.Medium) }
        }
        LazyRow(
            modifier = if (look.mode == "bento") Modifier.fillMaxWidth().edgeFade(16.dp) else Modifier.fillMaxWidth(),
            horizontalArrangement=Arrangement.spacedBy(8.dp),
            contentPadding=PaddingValues(horizontal=16.dp)
        ) {
            items(history) { term ->
                Row(Modifier.frost(18.dp).clickable { focus.clearFocus(); model.find(term,submit=true) }
                    .padding(horizontal=11.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Outlined.History,null,Modifier.size(15.dp),tint=Quiet)
                    Label(term,13,modifier=Modifier.padding(start=6.dp).widthIn(max=180.dp))
                }
            }
        }
    }
}
