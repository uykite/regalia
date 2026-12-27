package app.regalia.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.Library
import app.regalia.domain.Track
import app.regalia.playback.Now

@Composable internal fun BentoHome() {
    val model = vm
    val nav = actions
    val style = look
    val lib by model.library.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    val similar by model.similar.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    val now by model.player.now.collectAsStateWithLifecycle()
    val waveRunning by model.waveActive.collectAsStateWithLifecycle()
    val bottom = LocalBottom.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pages = listOf(R.string.all, R.string.music, R.string.playlists)
    val listState = rememberLazyListState()
    val scrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 12 }
    }
    LaunchedEffect(tab) { listState.scrollToItem(0) }

    val headerBg by animateColorAsState(
        Ink.copy(alpha = if (scrolled) 0.92f else 0f),
        tween(if (style.motion) 200 else 0, easing = BentoEaseOut),
        label = "bentoHeaderBg"
    )
    val hairline = bentoHairline()
    val dividerColor by animateColorAsState(
        hairline.copy(alpha = if (scrolled) hairline.alpha else 0f),
        tween(if (style.motion) 200 else 0, easing = BentoEaseOut),
        label = "bentoHeaderLine"
    )

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxSize()
                .align(Alignment.TopCenter)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(headerBg)
                    .statusBarsPadding()
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BentoHeading(
                        text = style.profile,
                        size = 24,
                        weight = FontWeight.ExtraBold,
                        lines = 1,
                        modifier = Modifier.weight(1f)
                    )
                    BentoIconButton(Icons.Outlined.Search, R.string.search) {
                        model.focusSearch.value = true
                        nav.go("search")
                    }
                    BentoIconButton(Icons.Outlined.Tune, R.string.appearance) {
                        nav.go("appearance")
                    }
                }
                BentoSegmentedControl(
                    options = pages.map { stringResource(it) },
                    selectedIndex = tab,
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 11.dp)
                ) { tab = it }
                HorizontalDivider(thickness = 1.dp, color = dividerColor)
            }

            Crossfade(
                targetState = tab,
                animationSpec = tween(if (style.motion) 150 else 0, easing = BentoEaseOut),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                label = "bentoTabCrossfade"
            ) { currentTab ->
                val chart = feed.items
                val visible = style.home.filter {
                    style.visible("home", it) && when (currentTab) {
                        2 -> it in listOf("shortcuts", "daily", "likes")
                        1 -> it != "shortcuts"
                        else -> true
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 12.dp, bottom = bottom + 18.dp)
                ) {
                    if (visible.isEmpty() || (currentTab == 2 && lib.mixes.isEmpty() && visible == listOf("likes") && lib.likes.isEmpty())) {
                        item("empty-tab") {
                            BentoEmptyState(
                                icon = Icons.Rounded.LibraryMusic,
                                title = R.string.no_playlists,
                                actionLabel = R.string.create,
                                onAction = { nav.overlay(Overlay.Edit()) }
                            )
                        }
                    }
                    visible.forEach { id ->
                        when (id) {
                            "shortcuts" -> item("quick") {
                                BentoHeroGrid(lib, daily, similar, now, waveRunning)
                            }
                            "recent" -> if (lib.recent.isNotEmpty()) item(id) {
                                BentoShelf(R.string.recent, lib.recent.take(10), "history")
                            }
                            "daily" -> item(id) {
                                BentoMoodsGrid()
                            }
                            "similar" -> if (similar.isNotEmpty()) item(id) {
                                BentoShelf(R.string.similar, similar, "similar")
                            }
                            "popular" -> if (chart.isNotEmpty()) item(id) {
                                BentoShelf(R.string.popular_now, chart.distinctBy { it.artist }.take(12), "chart")
                            }
                            "frequent" -> if (lib.frequent.isNotEmpty()) item(id) {
                                BentoShelf(R.string.frequent, lib.frequent.take(10), "frequent")
                            }
                            "likes" -> if (lib.likes.isNotEmpty()) item(id) {
                                BentoShelf(R.string.likes, lib.likes.take(10), "likes")
                            }
                            "chart" -> item("bento-chart") {
                                BentoChartSection(chart, feed.loading, feed.issue, feed.genre)
                            }
                        }
                    }
                    if (currentTab == 2) {
                        item("bento-playlists") {
                            Spacer(Modifier.height(14.dp))
                            if (lib.mixes.isEmpty()) {
                                BentoEmptyState(
                                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                    title = R.string.no_playlists,
                                    actionLabel = R.string.create,
                                    onAction = { nav.overlay(Overlay.Edit()) }
                                )
                            } else {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .bentoSurface(cardRadius)
                                ) {
                                    lib.mixes.forEachIndexed { i, mix ->
                                        MenuLine(
                                            Icons.AutoMirrored.Rounded.QueueMusic,
                                            mix.name,
                                            stringResource(R.string.count, mix.tracks.size)
                                        ) { nav.go("list/" + mix.id) }
                                        if (i < lib.mixes.lastIndex) {
                                            HorizontalDivider(
                                                Modifier.padding(start = 62.dp, end = 14.dp),
                                                thickness = 1.dp,
                                                color = bentoHairline()
                                            )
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
}

private data class BentoCompactTile(
    val title: String,
    val route: String,
    val art: String = "",
    val song: Track? = null,
    val icon: Int = 0
)

@Composable private fun BentoHeroGrid(
    lib: Library,
    daily: List<Track>,
    similar: List<Track>,
    now: Now,
    waveRunning: Boolean
) {
    val model = vm
    val nav = actions
    val style = look
    val pending by model.dailyPending.collectAsStateWithLifecycle()
    val light = Ink.luminance() > 0.5f
    val activeTrack = now.track
    val heroLead = activeTrack ?: daily.firstOrNull()
    val dailyPlaying = now.playing && now.queue == daily && daily.isNotEmpty()
    val heroPlaying = if (activeTrack != null) now.playing else dailyPlaying
    val heroInfo = when {
        activeTrack != null -> activeTrack.artist
        daily.isNotEmpty() && daily.all { it.id in lib.downloads } -> stringResource(R.string.daily_local)
        similar.isNotEmpty() -> stringResource(R.string.daily_personal)
        else -> stringResource(R.string.daily_fresh)
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left tall featured card (full-bleed art + bottom scrim + balanced title)
            Box(
                Modifier
                    .weight(1.15f)
                    .height(214.dp)
                    .staggerReveal(0)
                    .bentoSurface(cardRadius, fill = Panel)
                    .pressClick(0.97f) {
                        when {
                            activeTrack != null -> nav.expand(true)
                            daily.isNotEmpty() -> nav.go("list/daily")
                            else -> model.playDaily()
                        }
                    }
            ) {
                MixArtwork(heroLead, Modifier.matchParentSize(), 0.dp)
                Box(
                    Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.25f),
                                0.35f to Color.Transparent,
                                0.72f to Color.Black.copy(alpha = 0.56f),
                                1f to Color.Black.copy(alpha = 0.80f)
                            )
                        )
                )
                BentoBadge(
                    text = stringResource(if (activeTrack != null) R.string.now_playing else R.string.daily_badge),
                    accent = heroPlaying,
                    dot = heroPlaying,
                    onImage = true,
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
                )
                Row(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        BentoHeading(
                            text = activeTrack?.title ?: stringResource(R.string.daily),
                            size = 18,
                            weight = FontWeight.ExtraBold,
                            lines = 2,
                            color = Color.White
                        )
                        Spacer(Modifier.height(2.dp))
                        Label(heroInfo, 12, Color.White.copy(alpha = 0.82f), FontWeight.Medium, lines = 1)
                    }
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Lilac)
                            .pressClick(0.88f) {
                                if (activeTrack != null) model.player.toggle()
                                else if (dailyPlaying) model.player.toggle()
                                else model.playDaily()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (pending && activeTrack == null) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = AccentDark, strokeWidth = 2.dp)
                        } else {
                            Glyph(
                                if (heroPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (heroPlaying) R.string.pause else R.string.daily_button,
                                AccentDark,
                                24.dp
                            )
                        }
                    }
                }
            }

            // Right stacked cards: Aura + Liked Songs
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(102.dp)
                        .staggerReveal(1)
                        .bentoSurface(cardRadius, selected = waveRunning, fill = Panel)
                        .background(
                            Brush.radialGradient(
                                listOf(Lilac.copy(alpha = if (light) 0.14f else 0.22f), Color.Transparent),
                                radius = 260f
                            )
                        )
                        .pressClick(0.96f) { nav.go("wave") }
                        .padding(12.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().align(Alignment.TopStart),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(Lilac.copy(alpha = if (light) 0.12f else 0.20f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(17.dp), tint = Lilac)
                        }
                        BentoBadge(
                            text = stringResource(if (waveRunning) R.string.bento_live else R.string.bento_ready),
                            accent = waveRunning,
                            dot = waveRunning
                        )
                    }
                    Column(Modifier.align(Alignment.BottomStart)) {
                        BentoHeading(stringResource(R.string.my_wave), 15, FontWeight.Bold, lines = 1)
                        Label(stringResource(R.string.wave_subtitle), 11, Quiet, FontWeight.Medium, lines = 1)
                    }
                }

                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(102.dp)
                        .staggerReveal(2)
                        .bentoSurface(cardRadius, fill = Panel)
                        .pressClick(0.96f) { nav.go("list/likes") }
                        .padding(12.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().align(Alignment.TopStart),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CollectionBadge(1, Modifier.size(30.dp), corner = 9.dp)
                        BentoBadge(text = lib.likes.size.toString())
                    }
                    Column(Modifier.align(Alignment.BottomStart)) {
                        BentoHeading(stringResource(R.string.likes), 15, FontWeight.Bold, lines = 1)
                        Label(stringResource(R.string.count, lib.likes.size), 11, Quiet, FontWeight.Medium, lines = 1)
                    }
                }
            }
        }

        // Compact secondary row(s) respecting style.rows
        val extraCount = ((style.rows - 1).coerceAtLeast(0)) * 2
        if (extraCount > 0) {
            val extras = buildList {
                style.pins.mapNotNull { id -> lib.mixes.find { it.id == id } }.forEach { mix ->
                    add(BentoCompactTile(mix.name, "list/${mix.id}", lib.entries(mix.id).firstOrNull()?.art.orEmpty()))
                }
                add(BentoCompactTile(stringResource(R.string.downloads), "list/offline", icon = 2))
                add(BentoCompactTile(stringResource(R.string.history_short), "list/history", icon = 3))
                lib.recent.take(4).forEach { add(BentoCompactTile(it.title, "", it.art, it)) }
            }.distinctBy { it.route.ifEmpty { it.song?.id.orEmpty() } }.take(extraCount)

            extras.chunked(2).forEachIndexed { rowIdx, pair ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEachIndexed { colIdx, tile ->
                        Row(
                            Modifier
                                .weight(1f)
                                .height(62.dp)
                                .staggerReveal(3 + rowIdx * 2 + colIdx)
                                .bentoSurface(cardRadius.coerceAtMost(16.dp), fill = Panel)
                                .pressClick(0.96f) {
                                    if (tile.song != null) model.player.play(listOf(tile.song))
                                    else nav.go(tile.route)
                                }
                                .padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (tile.icon != 0) CollectionBadge(tile.icon, Modifier.size(42.dp), corner = 10.dp)
                            else Cover(tile.art, Modifier.size(42.dp), radius = 10.dp, key = tile.song?.id ?: tile.route)
                            Label(tile.title, 13, White, FontWeight.SemiBold, lines = 2, modifier = Modifier.weight(1f))
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable private fun BentoMoodsGrid() {
    val nav = actions
    val info = listOf(R.string.mix_synth, R.string.mix_electro, R.string.mix_hip, R.string.mix_ambient)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BentoHeading(stringResource(R.string.made_for), 20, FontWeight.ExtraBold, lines = 1)
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoMoodCard(moods[0], info[0], Modifier.weight(1.35f).height(148.dp)) { nav.go("mood/${moods[0].id}") }
                BentoMoodCard(moods[1], info[1], Modifier.weight(1f).height(148.dp)) { nav.go("mood/${moods[1].id}") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BentoMoodCard(moods[2], info[2], Modifier.weight(1f).height(148.dp)) { nav.go("mood/${moods[2].id}") }
                BentoMoodCard(moods[3], info[3], Modifier.weight(1.35f).height(148.dp)) { nav.go("mood/${moods[3].id}") }
            }
        }
    }
}

@Composable private fun BentoMoodCard(mood: Mood, subRes: Int, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .bentoSurface(cardRadius, fill = Panel)
            .pressClick(0.96f, onClick)
    ) {
        MixArtwork(mixLead(mood.id), Modifier.matchParentSize(), 0.dp)
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.20f),
                        0.40f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.78f)
                    )
                )
        )
        BentoBadge(
            text = stringResource(mood.genre),
            onImage = true,
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
        )
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            BentoHeading(stringResource(mood.title), 16, FontWeight.Bold, lines = 1, color = Color.White)
            Label(stringResource(subRes), 11, Color.White.copy(alpha = 0.80f), FontWeight.Medium, lines = 1)
        }
    }
}

@Composable private fun BentoShelf(title: Int, songs: List<Track>, key: String) {
    val model = vm
    val nav = actions
    val side = look.shelf.dp
    val artCorner = cardRadius.coerceAtMost(14.dp)
    Section(stringResource(title)) { nav.go("list/$key") }
    LazyRow(
        modifier = Modifier.fillMaxWidth().edgeFade(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(songs) { i, song ->
            Column(
                Modifier
                    .width(side)
                    .bentoSurface(cardRadius, fill = Panel)
                    .combinedClickable(
                        onClick = { model.player.play(songs, i) },
                        onLongClick = { nav.overlay(Overlay.Menu(song)) }
                    )
                    .padding(8.dp)
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                    Cover(song, Modifier.matchParentSize(), artCorner)
                    Box(Modifier.matchParentSize().border(1.dp, bentoHairline(), RoundedCornerShape(artCorner)))
                }
                Label(song.title, 13, White, FontWeight.SemiBold, lines = 1, modifier = Modifier.padding(top = 8.dp))
                Label(song.artist, 11, Quiet, FontWeight.Medium, lines = 1, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

@Composable private fun BentoChartSection(chart: List<Track>, loading: Boolean, issue: Int?, genre: String) {
    val model = vm
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BentoHeading(stringResource(R.string.top_now), 20, FontWeight.ExtraBold, lines = 1)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .edgeFade(16.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            genres.forEach { (key, titleRes) ->
                BentoChip(stringResource(titleRes), selected = key == genre, onClick = {
                    if (genre != key) model.charts(key)
                })
            }
        }
        when {
            loading -> Column(Modifier.padding(horizontal = 16.dp).bentoSurface(cardRadius)) {
                repeat(4) { idx ->
                    BentoSkeletonRow()
                    if (idx < 3) HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = 1.dp, color = bentoHairline())
                }
            }
            issue != null && chart.isEmpty() -> BentoEmptyState(
                icon = Icons.Rounded.CloudOff,
                title = issue,
                actionLabel = R.string.retry,
                onAction = { model.charts(genre) }
            )
            else -> Column(Modifier.padding(horizontal = 16.dp).bentoSurface(cardRadius)) {
                chart.forEachIndexed { i, song ->
                    TrackRow(song, rank = i + 1) { model.player.play(chart, i) }
                    if (i < chart.lastIndex) {
                        HorizontalDivider(
                            Modifier.padding(start = 52.dp, end = 14.dp),
                            thickness = 1.dp,
                            color = bentoHairline()
                        )
                    }
                }
            }
        }
    }
}
