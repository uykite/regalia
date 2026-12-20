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
    val nav=actions
    val focus=LocalFocusManager.current
    val bottom=LocalBottom.current
    val keyboard=WindowInsets.ime.getBottom(LocalDensity.current)>0
    var showFilters by rememberSaveable { mutableStateOf(true) }
    val wave=look.mode=="wave"
    val songs=remember(state.hits) { state.hits.mapNotNull(Hit::track) }
    val term=state.query.isNotBlank()
    val motion=look.motion
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=700.dp
        val short=maxHeight<445.dp
        val canShowFilters=!keyboard || maxHeight>=250.dp
        val columns=when { maxWidth>=880.dp -> 5; maxWidth>=680.dp -> 4; maxWidth>=540.dp -> 3; else -> 2 }
        Column(Modifier.fillMaxSize()) {
            if (!short && !keyboard && !LocalRail.current) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=13.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Label(stringResource(R.string.search),27,White,FontWeight.ExtraBold,
                        modifier=Modifier.weight(1f))
                    DeckButton(Icons.Outlined.History,R.string.history,size=38.dp) { nav.go("list/history") }
                    Spacer(Modifier.width(9.dp))
                    DeckButton(Icons.Outlined.Settings,R.string.settings,size=38.dp) { nav.go("settings") }
                }
            } else Spacer(Modifier.height(9.dp))

            Row(Modifier.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
                SearchField(state,Modifier.weight(1f),showFilters) { showFilters=!showFilters }
                if(wide && showFilters) {
                    Spacer(Modifier.width(14.dp))
                    SourceSwitch(state.source,Modifier.width(310.dp))
                }
            }
            FilterReveal(showFilters && canShowFilters) {
                Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
                    if(!wide) SourceSwitch(state.source,Modifier.fillMaxWidth().padding(top=10.dp))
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
                        state.loading && state.hits.isEmpty() -> items(4) { Skeleton() }
                        state.issue!=null -> item { Notice(Icons.Rounded.CloudOff,state.issue!!) { model.find(submit=true) } }
                        state.hits.isEmpty() -> item { Notice(Icons.Rounded.SearchOff,R.string.no_results) }
                        songs.isNotEmpty() -> {
                            item("best-"+songs.first().id) { LeadingResult(songs) }
                            if (songs.size>1) item("more-tracks") {
                                Label(stringResource(R.string.search_results),18,White,FontWeight.Bold,
                                    modifier=Modifier.padding(start=18.dp,top=18.dp,bottom=12.dp))
                            }
                            if (wave) items(songs.drop(1).chunked(columns),key={ it.first().id }) { row ->
                                DesktopResults(row,songs,columns)
                            } else itemsIndexed(songs.drop(1),key={ _,track -> track.id }) { i,track ->
                                TrackRow(track) {
                                    focus.clearFocus()
                                    model.rememberSearch()
                                    model.player.play(songs,i+1)
                                }
                            }
                        }
                        else -> items(state.hits, key = Hit::id) { hit ->
                            Row(Modifier.padding(horizontal=16.dp,vertical=4.dp).fillMaxWidth()
                                .frost(16.dp).pressClick(.98f) {
                                    focus.clearFocus()
                                    model.rememberSearch()
                                    model.open(hit)
                                    nav.go("remote")
                                }
                                .padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
                                Cover(hit.art,Modifier.size(54.dp),if(hit.kind==Kind.ARTIST) 28.dp else 10.dp,hit.id)
                                Column(Modifier.weight(1f).padding(horizontal=13.dp)) {
                                    if(hit.kind == Kind.ARTIST) ArtistIdentity(hit)
                                    else {
                                        Label(hit.name,16,weight=FontWeight.SemiBold)
                                        if(hit.by.isNotBlank()) Label(hit.by,13,Quiet)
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
    val shape=RoundedCornerShape(17.dp)
    val fg=White
    val accent=Lilac
    val hint=stringResource(R.string.search_sub)
    val rim by animateColorAsState(if(focused) accent.copy(.84f) else fg.copy(.27f),tween(170),label="searchBorder")
    Row(mod.clip(shape)
        .background(Brush.linearGradient(listOf(Panel.copy(.60f),Panel.copy(.42f))))
        .background(Brush.verticalGradient(listOf(fg.copy(.060f),fg.copy(.023f))))
        .border(1.dp,Brush.linearGradient(listOf(rim,rim.copy(alpha=rim.alpha*.34f),rim.copy(alpha=rim.alpha*.69f))),shape)
        .heightIn(min=51.dp).padding(start=15.dp,end=3.dp),verticalAlignment=Alignment.CenterVertically) {
        Icon(LineIcons.search,null,Modifier.size(23.dp),tint=if(focused) accent else fg.copy(.88f))
        BasicTextField(state.query,{ model.find(it) },Modifier.weight(1f).padding(start=10.dp)
            .focusRequester(request).onFocusChanged { focused=it.hasFocus }.semantics { contentDescription=hint },
            singleLine=true,textStyle=TextStyle(color=fg,fontFamily=uiFont,fontSize=16.sp,fontWeight=FontWeight.Medium),
            cursorBrush=SolidColor(accent),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={ focus.clearFocus(); model.find(submit=true) }),
            decorationBox={ inner ->
                Box(Modifier.fillMaxWidth().heightIn(min=49.dp),contentAlignment=Alignment.CenterStart) {
                    if(state.query.isEmpty()) Label(hint,15,fg.copy(.63f),FontWeight.Medium)
                    inner()
                }
            })
        if(state.query.isNotEmpty()) Action(Icons.Rounded.Close,R.string.clear,Quiet,20.dp,Modifier.size(37.dp)) { model.find("") }
        Box(Modifier.width(1.dp).height(19.dp).background(fg.copy(.15f)))
        Action(Icons.Outlined.Tune,R.string.search_filter,if(expanded) fg.copy(.87f) else accent,21.dp,
            Modifier.size(44.dp).semantics { selected=expanded },click=filters)
    }
}

@Composable private fun SourceSwitch(current: Source,mod: Modifier) {
    val model=vm
    val shape=RoundedCornerShape(23.dp)
    Row(mod.clip(shape).background(Ink.copy(.56f)).border(1.dp,White.copy(.10f),shape).padding(3.dp)) {
        Source.entries.forEach { source ->
            val active=source==current
            val sc=source==Source.SC
            val brand=if(sc) Color(0xFFFF6319) else Color(0xFFFF3049)
            val wash by animateColorAsState(if(active) brand.copy(.17f) else Color.Transparent,tween(220),label="service")
            val rim by animateColorAsState(if(active) brand.copy(.53f) else Color.Transparent,tween(220),label="serviceRim")
            Row(Modifier.weight(1f).heightIn(min=37.dp).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(wash,wash.copy(alpha=wash.alpha*.46f))))
                .border(1.dp,Brush.linearGradient(listOf(rim,rim.copy(alpha=rim.alpha*.27f),rim.copy(alpha=rim.alpha*.45f))),CircleShape)
                .semantics { selected=active }.clickable(role=Role.Tab) { if(!active) model.find(source=source) }
                .padding(horizontal=5.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.Center) {
                Icon(painterResource(if(sc) R.drawable.ic_soundcloud else R.drawable.ic_youtube),null,
                    Modifier.size(if(sc) 24.dp else 19.dp,17.dp),tint=if(active) brand else lerp(brand,White,.19f))
                Spacer(Modifier.width(7.dp))
                Label(if(sc) "SoundCloud" else "YouTube",14,if(active) White else Quiet,
                    if(active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable private fun KindTabs(chosen: Kind) {
    val model=vm
    val accent=Lilac
    val edge=Edge
    val light=look.lightStrength()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact=maxWidth.value/LocalDensity.current.fontScale<338
        Row(Modifier.fillMaxWidth().drawBehind { drawLine(edge,Offset(0f,size.height),Offset(size.width,size.height),1.dp.toPx()) },
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly) {
            Kind.entries.forEach { kind ->
                val active=kind==chosen
                val fg by animateColorAsState(if(active) White else Quiet,tween(180),label="tab")
                val label=stringResource(when(kind) {
                    Kind.TRACK -> R.string.tracks
                    Kind.ARTIST -> R.string.artists
                    Kind.PLAYLIST -> R.string.playlists
                })
                val icon=when(kind) {
                    Kind.TRACK -> Icons.Rounded.GraphicEq
                    Kind.ARTIST -> Icons.Outlined.Person
                    Kind.PLAYLIST -> Icons.AutoMirrored.Rounded.QueueMusic
                }
                Row(Modifier.weight(if(kind==Kind.PLAYLIST) 1.16f else 1f).heightIn(min=46.dp)
                    .semantics { selected=active }.clickable(role=Role.Tab) { if(!active) model.find(kind=kind) }
                    .drawBehind {
                        if(active) {
                            val r=size.width.coerceAtMost(128.dp.toPx())*.37f
                            val mid=Offset(center.x,size.height)
                            if(light>0) drawRect(Brush.radialGradient(listOf(accent.copy(.22f*light),Color.Transparent),mid,r))
                            drawLine(accent,mid.copy(x=center.x-r*.77f),mid.copy(x=center.x+r*.77f),2.5.dp.toPx(),StrokeCap.Round)
                        }
                    }.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
                    if(!compact) {
                        Icon(icon,null,Modifier.size(18.dp),tint=if(active) accent else fg)
                        Spacer(Modifier.width(6.dp))
                    }
                    Label(label,if(compact) 13 else 14,fg,if(active) FontWeight.Bold else FontWeight.Medium,2)
                }
            }
        }
    }
}

@Composable private fun RecentQueries(history: List<String>) {
    val model=vm
    val focus=LocalFocusManager.current
    Column(Modifier.padding(bottom=12.dp)) {
        Row(Modifier.padding(start=16.dp,end=12.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Label(stringResource(R.string.recent_search),17,weight=FontWeight.Bold,modifier=Modifier.weight(1f))
            TextButton(onClick=model::clearSearch) { Label(stringResource(R.string.clear),13,Quiet,FontWeight.Medium) }
        }
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(horizontal=16.dp)) {
            items(history) { term ->
                Row(Modifier.frost(20.dp).clickable { focus.clearFocus(); model.find(term,submit=true) }
                    .padding(horizontal=12.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Outlined.History,null,Modifier.size(16.dp),tint=Quiet)
                    Label(term,14,modifier=Modifier.padding(start=6.dp).widthIn(max=190.dp))
                }
            }
        }
    }
}
