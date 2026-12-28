package app.regalia.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.data.Library
import app.regalia.domain.PersonalMix
import app.regalia.domain.Track
import app.regalia.domain.TrackMood
import app.regalia.domain.clock
import app.regalia.domain.waveform
import app.regalia.playback.Now

@Composable internal fun BentoHome() {
    val model = vm
    val nav = actions
    val style = look
    val lib by model.library.collectAsStateWithLifecycle()
    val feed by model.feed.collectAsStateWithLifecycle()
    val similar by model.similar.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    val personalMixes by model.personalMixes.collectAsStateWithLifecycle()
    val radar by model.discoveryRadar.collectAsStateWithLifecycle()
    val radarLoading by model.radarLoading.collectAsStateWithLifecycle()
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

    val tactile = style.isTactileBento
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
                        .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (tactile) {
                        Row(
                            Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            BentoHeading(
                                text = style.profile,
                                size = 24,
                                weight = FontWeight.ExtraBold,
                                lines = 1,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .background(Panel.copy(alpha = 0.78f))
                                    .border(1.dp, bentoHairline(), CircleShape)
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "BENTO",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.6.sp,
                                    color = Quiet,
                                    maxLines = 1
                                )
                            }
                        }
                    } else {
                        BentoHeading(
                            text = style.profile,
                            size = 24,
                            weight = FontWeight.ExtraBold,
                            lines = 1,
                            modifier = Modifier.weight(1f)
                        )
                    }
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
                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 13.dp)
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
                    it != "popular" && style.visible("home", it) && when (currentTab) {
                        2 -> it in listOf("shortcuts", "daily", "likes")
                        1 -> it != "shortcuts"
                        else -> true
                    }
                }
                val rendered = visible.filter { id ->
                    when (id) {
                        "recent" -> lib.recent.isNotEmpty()
                        "similar" -> similar.isNotEmpty()
                        "frequent" -> lib.frequent.isNotEmpty()
                        "likes" -> lib.likes.isNotEmpty()
                        else -> true
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 16.dp, bottom = bottom + 22.dp)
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
                    rendered.forEachIndexed { idx, id ->
                        val isFirst = idx == 0
                        when (id) {
                            "shortcuts" -> item("quick") {
                                if (!isFirst) Spacer(Modifier.height(if (tactile) 22.dp else 18.dp))
                                BentoHeroGrid(lib, daily, similar, now, waveRunning)
                            }
                            "recent" -> item(id) {
                                BentoShelf(R.string.recent, lib.recent.take(10), "history", idx, isFirst)
                            }
                            "daily" -> item(id) {
                                BentoPersonalMixesGrid(personalMixes, idx, isFirst)
                            }
                            "similar" -> item(id) {
                                BentoShelf(R.string.similar, similar, "similar", idx, isFirst)
                            }
                            "frequent" -> item(id) {
                                BentoShelf(R.string.frequent, lib.frequent.take(10), "frequent", idx, isFirst)
                            }
                            "likes" -> item(id) {
                                BentoShelf(R.string.likes, lib.likes.take(10), "likes", idx, isFirst)
                            }
                            "chart" -> item("bento-radar") {
                                BentoDiscoveryRadarSection(radar, radarLoading, idx, isFirst)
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
    val tactile = style.isTactileBento
    val pending by model.dailyPending.collectAsStateWithLifecycle()
    val light = Ink.luminance() > 0.5f
    val activeTrack = now.track
    val heroLead = activeTrack ?: daily.firstOrNull()
    val heroAccent = if (tactile) rememberArtAccentColor(heroLead) else Lilac
    val dailyPlaying = now.playing && now.queue == daily && daily.isNotEmpty()
    val heroPlaying = if (activeTrack != null) now.playing else dailyPlaying
    val heroHeight = if (tactile) 238.dp else 232.dp
    val stackHeight = if (tactile) 113.dp else 110.dp
    val heroInfo = when {
        activeTrack != null -> activeTrack.artist
        daily.isNotEmpty() && daily.all { it.id in lib.downloads } -> stringResource(R.string.daily_local)
        similar.isNotEmpty() -> stringResource(R.string.daily_personal)
        else -> stringResource(R.string.daily_fresh)
    }
    val accentTint = Lilac

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Left tall featured card (full-bleed art + bottom scrim + balanced title)
            Box(
                Modifier
                    .weight(1.15f)
                    .height(heroHeight)
                    .staggerReveal(0)
                    .then(if (tactile) Modifier.bentoArtGlow(heroAccent, cardRadius, intensity = 1.15f) else Modifier)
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
                                0.64f to Color.Black.copy(alpha = 0.56f),
                                1f to Color.Black.copy(alpha = if (tactile) 0.88f else 0.82f)
                            )
                        )
                )
                BentoBadge(
                    text = stringResource(if (activeTrack != null) R.string.now_playing else R.string.daily_badge),
                    accent = heroPlaying,
                    dot = heroPlaying,
                    onImage = true,
                    trailingEq = tactile && activeTrack != null,
                    eqPlaying = heroPlaying,
                    modifier = Modifier.align(Alignment.TopStart).padding(14.dp)
                )
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            BentoHeading(
                                text = activeTrack?.title ?: stringResource(R.string.daily),
                                size = 18,
                                weight = FontWeight.ExtraBold,
                                lines = 2,
                                color = Color.White
                            )
                            Spacer(Modifier.height(3.dp))
                            Label(heroInfo, 12, Color.White.copy(alpha = 0.82f), FontWeight.Medium, lines = 1)
                        }
                        Box(
                            Modifier
                                .size(42.dp)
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
                    if (tactile && activeTrack != null) {
                        BentoHeroMiniWave(activeTrack)
                    }
                }
            }

            // Right stacked cards: Aura + Liked Songs
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(stackHeight)
                        .staggerReveal(1)
                        .bentoSurface(cardRadius, selected = waveRunning || tactile, fill = Panel)
                        .pressClick(0.96f) { nav.go("wave") }
                ) {
                    if (tactile) {
                        val driftState = if (style.motion) {
                            rememberInfiniteTransition(label = "bentoAuraCard").animateFloat(
                                initialValue = 0f,
                                targetValue = 1f,
                                animationSpec = infiniteRepeatable(tween(6500, easing = BentoEaseOut), RepeatMode.Reverse),
                                label = "auraCardDrift"
                            )
                        } else remember { mutableStateOf(0.5f) }
                        val glow1 = accentTint.copy(alpha = if (light) 0.18f else 0.30f)
                        val glow2 = Color(0xFF7C5CFF).copy(alpha = if (light) 0.16f else 0.24f)
                        val glow3 = Color(0xFF38BDF8).copy(alpha = if (light) 0.13f else 0.14f)
                        Canvas(Modifier.matchParentSize()) {
                            val drift = driftState.value
                            val w = size.width
                            val h = size.height
                            drawRect(
                                Brush.radialGradient(
                                    listOf(glow1, Color.Transparent),
                                    center = Offset(w * (0.18f + drift * 0.16f), h * (0.22f + drift * 0.10f)),
                                    radius = w * 0.92f
                                )
                            )
                            drawRect(
                                Brush.radialGradient(
                                    listOf(glow2, Color.Transparent),
                                    center = Offset(w * (0.86f - drift * 0.12f), h * 0.78f),
                                    radius = w * 0.85f
                                )
                            )
                            drawRect(
                                Brush.radialGradient(
                                    listOf(glow3, Color.Transparent),
                                    center = Offset(w * 0.58f, h * (0.08f + drift * 0.12f)),
                                    radius = w * 0.72f
                                )
                            )
                        }
                    } else {
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.radialGradient(
                                        listOf(Lilac.copy(alpha = if (light) 0.14f else 0.22f), Color.Transparent),
                                        radius = 260f
                                    )
                                )
                        )
                    }
                    Column(
                        Modifier.fillMaxSize().padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Lilac.copy(alpha = if (light) 0.12f else 0.20f))
                                    .then(
                                        if (tactile) Modifier.border(1.dp, Lilac.copy(0.22f), RoundedCornerShape(9.dp))
                                        else Modifier
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(17.dp), tint = Lilac)
                            }
                            BentoBadge(
                                text = stringResource(if (waveRunning) R.string.bento_live else R.string.bento_ready),
                                accent = waveRunning || tactile,
                                dot = waveRunning || tactile,
                                pulsingDot = waveRunning
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BentoHeading(stringResource(R.string.my_wave), 15, FontWeight.Bold, lines = 1)
                            Label(stringResource(R.string.wave_subtitle), 11, Quiet, FontWeight.Medium, lines = 1)
                        }
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(stackHeight)
                        .staggerReveal(2)
                        .bentoSurface(cardRadius, fill = Panel)
                        .pressClick(0.96f) { nav.go("list/likes") }
                        .padding(14.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CollectionBadge(1, Modifier.size(30.dp), corner = 9.dp)
                        BentoBadge(text = lib.likes.size.toString(), mono = tactile)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BentoHeading(stringResource(R.string.likes), 15, FontWeight.Bold, lines = 1)
                        Label(stringResource(R.string.count, lib.likes.size), 11, Quiet, FontWeight.Medium, lines = 1)
                    }
                }
            }
        }

        // Dedicated DJ launch card directly below the hero pair
        val djRunning by model.djActive.collectAsStateWithLifecycle()
        val djSt by model.djState.collectAsStateWithLifecycle()
        Row(
            Modifier
                .fillMaxWidth()
                .staggerReveal(2)
                .bentoSurface(cardRadius.coerceAtMost(18.dp), selected = djRunning, fill = Panel)
                .pressClick(0.97f) { nav.go("dj") }
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Lilac.copy(alpha = if (light) 0.12f else if (djRunning) 0.24f else 0.14f),
                            Color.Transparent
                        )
                    )
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Lilac.copy(alpha = if (light) 0.16f else 0.22f))
                    .border(1.dp, Lilac.copy(0.32f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.GraphicEq, null, Modifier.size(20.dp), tint = Lilac)
            }
            Column(Modifier.weight(1f)) {
                BentoHeading(stringResource(R.string.dj_title), 15, FontWeight.ExtraBold, lines = 1)
                Label(
                    djSt.currentSet?.title ?: stringResource(R.string.dj_subtitle),
                    11,
                    Quiet,
                    FontWeight.Medium,
                    lines = 1
                )
            }
            BentoBadge(
                text = stringResource(if (djRunning) R.string.dj_live else R.string.dj_ready),
                accent = djRunning || tactile,
                dot = djRunning,
                pulsingDot = djRunning
            )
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
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    pair.forEachIndexed { colIdx, tile ->
                        Row(
                            Modifier
                                .weight(1f)
                                .height(66.dp)
                                .staggerReveal(3 + rowIdx * 2 + colIdx)
                                .bentoSurface(cardRadius.coerceAtMost(16.dp), fill = Panel)
                                .pressClick(0.96f) {
                                    if (tile.song != null) model.player.play(listOf(tile.song))
                                    else nav.go(tile.route)
                                }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp)
                        ) {
                            if (tile.icon != 0) CollectionBadge(tile.icon, Modifier.size(42.dp), corner = 10.dp)
                            else Box(Modifier.size(42.dp)) {
                                Cover(tile.art, Modifier.matchParentSize(), radius = 10.dp, key = tile.song?.id ?: tile.route)
                                if (tactile) {
                                    Box(Modifier.matchParentSize().border(1.dp, bentoHairline(), RoundedCornerShape(10.dp)))
                                }
                            }
                            Label(tile.title, 13, White, FontWeight.SemiBold, lines = 2, modifier = Modifier.weight(1f))
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable private fun BentoHeroMiniWave(song: Track) {
    val pos by vm.player.position.collectAsStateWithLifecycle()
    val bars = remember(song.id) { waveform(emptyList(), song.id, 18) }
    val progress = (pos.elapsed.toFloat() / pos.duration.coerceAtLeast(1)).coerceIn(0f, 1f)
    val activeColor = lerp(Lilac, Color.White, 0.25f)
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.16f)))
        Spacer(Modifier.height(7.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Canvas(Modifier.weight(1f).height(13.dp)) {
                val count = bars.size
                val gap = 2.dp.toPx()
                val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.5.dp.toPx())
                val activeCount = (progress * count).toInt()
                bars.forEachIndexed { idx, value ->
                    val bh = (size.height * value).coerceAtLeast(2.5.dp.toPx())
                    drawRoundRect(
                        color = if (idx < activeCount) activeColor else Color.White.copy(alpha = 0.28f),
                        topLeft = Offset(idx * (barW + gap), (size.height - bh) / 2f),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(barW / 2f)
                    )
                }
            }
            Text(
                text = clock(pos.elapsed),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White.copy(alpha = 0.86f),
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1
            )
        }
    }
}

@Composable private fun BentoPersonalMixesGrid(mixes: List<PersonalMix>, sectionIdx: Int, isFirst: Boolean) {
    val nav = actions
    val tactile = look.isTactileBento
    val m0 = mixes.getOrNull(0) ?: return
    val m1 = mixes.getOrNull(1) ?: return
    val m2 = mixes.getOrNull(2) ?: return
    val m3 = mixes.getOrNull(3) ?: return
    Column(Modifier.fillMaxWidth()) {
        if (tactile) {
            BentoSectionHeader(stringResource(R.string.made_for), sectionIdx, isFirst)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BentoHeading(stringResource(R.string.made_for), 20, FontWeight.ExtraBold, lines = 1)
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BentoPersonalMixCard(m0, Color(0xFF1D4ED8), Modifier.weight(1.35f).height(160.dp)) { nav.go("list/${m0.id}") }
                BentoPersonalMixCard(m1, Color(0xFF7C3AED), Modifier.weight(1f).height(160.dp)) { nav.go("list/${m1.id}") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BentoPersonalMixCard(m2, Color(0xFF0F766E), Modifier.weight(1f).height(160.dp)) { nav.go("list/${m2.id}") }
                BentoPersonalMixCard(m3, Color(0xFFBE185D), Modifier.weight(1.35f).height(160.dp)) { nav.go("list/${m3.id}") }
            }
        }
    }
}

@Composable private fun BentoPersonalMixCard(
    mix: PersonalMix,
    fallbackTint: Color,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val lead = mix.tracks.firstOrNull()
    val artistsPreview = remember(mix.tracks) {
        mix.tracks.map { it.artist.trim() }.filter { it.isNotBlank() }.distinct().take(2).joinToString(", ")
    }
    Box(
        modifier
            .bentoSurface(cardRadius, fill = Panel)
            .background(Brush.linearGradient(listOf(fallbackTint.copy(0.65f), fallbackTint.copy(0.22f))))
            .pressClick(0.96f, onClick)
    ) {
        if (lead != null) {
            MixArtwork(lead, Modifier.matchParentSize(), 0.dp)
        }
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.22f),
                        0.40f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.84f)
                    )
                )
        )
        BentoBadge(
            text = stringResource(mix.badgeRes),
            onImage = true,
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp)
        )
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BentoHeading(stringResource(mix.titleRes), 16, FontWeight.Bold, lines = 1, color = Color.White)
            Label(
                artistsPreview.ifBlank { stringResource(mix.subtitleRes) },
                11,
                Color.White.copy(alpha = 0.82f),
                FontWeight.Medium,
                lines = 1
            )
        }
    }
}

@Composable private fun BentoShelf(title: Int, songs: List<Track>, key: String, sectionIdx: Int, isFirst: Boolean) {
    val model = vm
    val nav = actions
    val style = look
    val tactile = style.isTactileBento
    val now by model.player.now.collectAsStateWithLifecycle()
    val side = style.shelf.dp
    val artCorner = cardRadius.coerceAtMost(14.dp)
    BentoSectionHeader(stringResource(title), sectionIdx, isFirst) { nav.go("list/$key") }
    LazyRow(
        modifier = Modifier.fillMaxWidth().edgeFade(16.dp),
        contentPadding = if (tactile) PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
        else PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(songs) { i, song ->
            val isCurrent = tactile && now.track?.id == song.id
            Column(
                Modifier
                    .width(side)
                    .bentoSurface(cardRadius, selected = isCurrent, fill = Panel)
                    .combinedClickable(
                        onClick = { model.player.play(songs, i) },
                        onLongClick = { nav.overlay(Overlay.Menu(song)) }
                    )
                    .padding(10.dp)
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .then(if (tactile) Modifier.bentoArtGlow(rememberArtAccentColor(song), artCorner, 0.8f) else Modifier)
                ) {
                    Cover(song, Modifier.matchParentSize(), artCorner)
                    Box(Modifier.matchParentSize().border(1.dp, bentoHairline(), RoundedCornerShape(artCorner)))
                }
                Label(song.title, 13, White, FontWeight.SemiBold, lines = 1, modifier = Modifier.padding(top = 9.dp))
                if (tactile && song.duration > 0) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Label(song.artist, 11, Quiet, FontWeight.Medium, lines = 1, modifier = Modifier.weight(1f))
                        Text(
                            text = clock(song.duration),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = Quiet,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                } else {
                    Label(song.artist, 11, Quiet, FontWeight.Medium, lines = 1, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

@Composable private fun BentoDiscoveryRadarSection(
    tracks: List<Track>,
    loading: Boolean,
    sectionIdx: Int,
    isFirst: Boolean
) {
    val model = vm
    val nav = actions
    val tactile = look.isTactileBento
    val features by model.trackFeatures.collectAsStateWithLifecycle()
    var selectedMood by rememberSaveable { mutableStateOf("") }
    val moodFilter = selectedMood.takeIf { it.isNotEmpty() }?.let(TrackMood::fromId)
    val filtered = remember(tracks, features, moodFilter) {
        if (moodFilter == null) tracks
        else tracks.filter { song ->
            val feat = features[song.id] ?: model.quickTrackFeatures(song)
            moodFilter in feat.moodSet()
        }.ifEmpty { tracks }
    }
    Column(Modifier.fillMaxWidth()) {
        if (tactile) {
            BentoSectionHeader(stringResource(R.string.discovery_radar), sectionIdx, isFirst) { nav.go("list/radar") }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BentoHeading(stringResource(R.string.discovery_radar), 20, FontWeight.ExtraBold, lines = 1, modifier = Modifier.weight(1f))
                BentoIconButton(Icons.Rounded.Refresh, R.string.wave_reload, size = 34.dp, shape = 10.dp) {
                    model.refreshRadar(force = true)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .edgeFade(16.dp)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BentoChip(stringResource(R.string.wave_mood_any), selected = selectedMood.isEmpty(), onClick = {
                selectedMood = ""
            })
            listOf(TrackMood.ENERGETIC, TrackMood.NIGHT, TrackMood.CALM, TrackMood.AGGRESSIVE).forEach { mood ->
                BentoChip(stringResource(moodLabelRes(mood)), selected = selectedMood == mood.id, onClick = {
                    selectedMood = if (selectedMood == mood.id) "" else mood.id
                })
            }
        }
        when {
            loading && filtered.isEmpty() -> Column(Modifier.padding(horizontal = 16.dp).bentoSurface(cardRadius)) {
                repeat(4) { idx ->
                    BentoSkeletonRow()
                    if (idx < 3) HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = 1.dp, color = bentoHairline())
                }
            }
            filtered.isEmpty() -> BentoEmptyState(
                icon = Icons.Rounded.AutoAwesome,
                title = R.string.radar_empty,
                actionLabel = R.string.start_wave,
                onAction = { model.startMyWave(); nav.go("wave") }
            )
            else -> Column(Modifier.padding(horizontal = 16.dp).bentoSurface(cardRadius)) {
                filtered.take(15).forEachIndexed { i, song ->
                    TrackRow(song, rank = i + 1, quickLike = true) { model.player.play(filtered, i) }
                    if (i < minOf(filtered.lastIndex, 14)) {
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
