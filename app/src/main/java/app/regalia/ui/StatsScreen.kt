package app.regalia.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.regalia.R
import app.regalia.domain.*
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun StatsScreen() {
    val model = vm
    val nav = actions
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lib by model.library.collectAsStateWithLifecycle()
    val events by model.playEvents.collectAsStateWithLifecycle()
    val features by model.trackFeatures.collectAsStateWithLifecycle()
    val currentVibe by model.currentVibe.collectAsStateWithLifecycle()

    var periodIndex by remember { mutableIntStateOf(1) }
    val periods = listOf(StatsPeriod.DAYS_7, StatsPeriod.DAYS_30, StatsPeriod.ALL_TIME)
    val periodLabels = listOf(
        stringResource(R.string.stats_7d),
        stringResource(R.string.stats_30d),
        stringResource(R.string.stats_all)
    )
    val activePeriod = periods[periodIndex]
    val summary = remember(activePeriod, lib, events, features) {
        computeListeningStats(activePeriod, lib, events, features)
    }

    var showWrappedDialog by remember { mutableStateOf(false) }
    val topMood = summary.moodBreakdown.firstOrNull()?.first
    val topMoodLabel = topMood?.let { stringResource(moodLabelRes(it)) } ?: ""
    val auraPalette = rememberAuraVisuals(summary.topTracks.firstOrNull()?.first, topMood).palette

    Column(Modifier.fillMaxSize()) {
        TitleBar(stringResource(R.string.stats_title), back = true) {
            if (summary.totalPlays > 0) {
                DeckButton(Icons.Rounded.IosShare, R.string.stats_share_wrapped, active = true, size = 38.dp, shape = 13.dp) {
                    showWrappedDialog = true
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = 6.dp,
                bottom = LocalBottom.current + 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item("period") {
                SegmentedControl(periodLabels, periodIndex) { periodIndex = it }
            }
            if (currentVibe.confidence >= 0.15f) {
                item("current-vibe") {
                    val moodColor = currentVibe.dominantMood?.let(::moodAccent) ?: Lilac
                    val moodText = currentVibe.dominantMood?.let { stringResource(moodLabelRes(it)) }
                        ?: stringResource(R.string.wave_mood_any)
                    val timeLabel = stringResource(dayPartLabelRes(currentVibe.dayPart))
                    val soundBits = buildList {
                        if (currentVibe.targetEnergy >= 0.68f) add(stringResource(R.string.vibe_energy_high))
                        else if (currentVibe.targetEnergy in 0f..0.44f) add(stringResource(R.string.vibe_energy_calm))
                        if (currentVibe.targetBass >= 0.64f) add(stringResource(R.string.vibe_bass_heavy))
                        if (currentVibe.targetBpm in 45..220) add("${currentVibe.targetBpm} BPM")
                    }.joinToString(" · ")
                    Column(
                        Modifier.fillMaxWidth().frost(18.dp, base = Panel)
                            .clickable { model.startMyWave(); nav.go("wave") }
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(18.dp), tint = moodColor)
                            Spacer(Modifier.width(8.dp))
                            Label(stringResource(R.string.stats_current_vibe), 15, White, FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(
                                timeLabel,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = moodColor
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.clip(CircleShape)
                                    .background(moodColor.copy(0.20f))
                                    .border(1.dp, moodColor.copy(0.45f), CircleShape)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Label(moodText, 12, White, FontWeight.SemiBold)
                            }
                            if (soundBits.isNotBlank()) {
                                Label(soundBits, 12, Quiet, FontWeight.Medium, lines = 1)
                            }
                        }
                        if (currentVibe.topDisplayArtistsNow.isNotEmpty()) {
                            Label(
                                currentVibe.topDisplayArtistsNow.take(3).joinToString(" · "),
                                12,
                                White.copy(0.80f),
                                FontWeight.Medium,
                                lines = 1
                            )
                        }
                    }
                }
            }
            if (summary.totalPlays == 0) {
                item("empty") {
                    Notice(Icons.Rounded.BarChart, R.string.stats_empty)
                }
            } else {
                item("metrics") {
                    val hrs = summary.totalMinutes / 60L
                    val mins = summary.totalMinutes % 60L
                    val timeLabel = if (hrs > 0) "${hrs}ч ${mins}м" else "${mins} мин"
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            StatTile(stringResource(R.string.stats_time), timeLabel, Icons.Rounded.Schedule, Modifier.weight(1f))
                            StatTile(stringResource(R.string.stats_plays), summary.totalPlays.toString(), Icons.Rounded.PlayArrow, Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            StatTile(stringResource(R.string.stats_unique_artists), summary.uniqueArtists.toString(), Icons.Rounded.People, Modifier.weight(1f))
                            StatTile(stringResource(R.string.stats_streak), stringResource(R.string.stats_days_short, summary.streakDays), Icons.Rounded.LocalFireDepartment, Modifier.weight(1f))
                        }
                    }
                }
                item("activity") {
                    val accent = Lilac
                    val idleBar = White.copy(0.10f)
                    val maxCount = (summary.dailyCounts.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
                    Column(
                        Modifier.fillMaxWidth().frost(18.dp, base = Panel).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Label(stringResource(R.string.stats_activity), 15, White, FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (summary.avgBpm > 0) {
                                Text(
                                    stringResource(R.string.stats_avg_bpm, summary.avgBpm),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Lilac
                                )
                            }
                        }
                        Canvas(Modifier.fillMaxWidth().height(92.dp)) {
                            val list = summary.dailyCounts
                            val count = list.size.coerceAtLeast(1)
                            val gap = 6.dp.toPx()
                            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(4.dp.toPx())
                            list.forEachIndexed { idx, (_, c) ->
                                val h = if (c > 0) maxOf(6.dp.toPx(), (c.toFloat() / maxCount) * size.height) else 4.dp.toPx()
                                drawRoundRect(
                                    color = if (c > 0) accent else idleBar,
                                    topLeft = Offset(idx * (barW + gap), size.height - h),
                                    size = Size(barW, h),
                                    cornerRadius = CornerRadius(barW / 2f)
                                )
                            }
                        }
                    }
                }
                if (summary.moodBreakdown.isNotEmpty()) {
                    item("moods") {
                        Column(
                            Modifier.fillMaxWidth().frost(18.dp, base = Panel).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Label(stringResource(R.string.stats_mood_profile), 15, White, FontWeight.Bold)
                            summary.moodBreakdown.take(4).forEach { (mood, frac) ->
                                val color = moodAccent(mood)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Label(stringResource(moodLabelRes(mood)), 13, White, FontWeight.Medium, modifier = Modifier.width(108.dp))
                                    Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(White.copy(0.08f))) {
                                        Box(Modifier.fillMaxHeight().fillMaxWidth(frac.coerceIn(0.04f, 1f)).clip(CircleShape).background(color))
                                    }
                                    Text(
                                        "${(frac * 100).toInt()}%",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = Quiet,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.width(34.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                if (summary.topArtists.isNotEmpty()) {
                    item("artists") {
                        Column(
                            Modifier.fillMaxWidth().frost(18.dp, base = Panel).padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Label(stringResource(R.string.your_artists), 15, White, FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                            summary.topArtists.take(5).forEachIndexed { idx, artist ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable { artist.sampleTrack?.let { nav.openArtist(it, null) } }
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        "0${idx + 1}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Lilac
                                    )
                                    if (artist.sampleTrack != null) {
                                        Cover(artist.sampleTrack, Modifier.size(38.dp), 19.dp)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Label(artist.name, 14, White, FontWeight.SemiBold)
                                        Label(stringResource(R.string.stats_plays_count, artist.plays), 11, Quiet)
                                    }
                                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Quiet)
                                }
                            }
                        }
                    }
                }
                if (summary.topTracks.isNotEmpty()) {
                    item("tracks-header") {
                        Label(stringResource(R.string.tracks), 17, White, FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                    }
                    val trackList = summary.topTracks.map { it.first }
                    itemsIndexed(summary.topTracks, key = { _, pair -> "stat-${pair.first.id}" }) { idx, (song, plays) ->
                        TrackRow(
                            song = song,
                            rank = idx + 1,
                            trailing = {
                                Text(
                                    "${plays}×",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Lilac,
                                    modifier = Modifier.padding(end = 10.dp)
                                )
                            }
                        ) { model.player.play(trackList, idx) }
                    }
                }
                item("share-cta") {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp))
                            .background(Lilac)
                            .clickable { showWrappedDialog = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(20.dp), tint = AccentDark)
                        Spacer(Modifier.width(8.dp))
                        Label(stringResource(R.string.stats_share_wrapped), 15, AccentDark, FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showWrappedDialog) {
        val periodLabel = periodLabels[periodIndex]
        val topTrack = summary.topTracks.firstOrNull()?.first
        var wrappedBmp by remember { mutableStateOf<Bitmap?>(null) }

        LaunchedEffect(summary, periodLabel, auraPalette) {
            val coverBmp = topTrack?.art?.takeIf { it.isNotBlank() }?.let { url ->
                withContext(Dispatchers.IO) {
                    runCatching {
                        context.imageLoader.execute(
                            ImageRequest.Builder(context).data(url).size(256).allowHardware(false).build()
                        ).drawable?.toBitmap()
                    }.getOrNull()
                }
            }
            wrappedBmp = withContext(Dispatchers.Default) {
                renderWrappedCardBitmap(
                    summary = summary,
                    periodLabel = periodLabel,
                    topMoodLabel = topMoodLabel,
                    topTrackCover = coverBmp,
                    palette = auraPalette
                )
            }
        }

        Dialog(
            onDismissRequest = { showWrappedDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(0.86f))
                    .statusBarsPadding().navigationBarsPadding().padding(18.dp)
            ) {
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.stats_wrapped_title),
                            color = Color.White,
                            fontFamily = uiFont,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showWrappedDialog = false }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = Color.White)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val bmp = wrappedBmp
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.stats_wrapped_title),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxHeight()
                                    .aspectRatio(1080f / 1350f, matchHeightConstraintsFirst = true)
                                    .clip(RoundedCornerShape(22.dp))
                                    .border(1.dp, Color.White.copy(0.16f), RoundedCornerShape(22.dp))
                            )
                        } else CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp))
                                .background(Color.White.copy(0.14f))
                                .border(1.dp, Color.White.copy(0.20f), RoundedCornerShape(16.dp))
                                .clickable(enabled = wrappedBmp != null) {
                                    wrappedBmp?.let { bmp ->
                                        scope.launch {
                                            val ok = withContext(Dispatchers.IO) {
                                                saveQuoteCardToGallery(
                                                    context,
                                                    bmp,
                                                    topTrack ?: Track("local:wrapped", "Regalia Wrapped", "Regalia", "file:///wrapped")
                                                )
                                            }
                                            model.notify(if (ok) R.string.quote_saved else R.string.quote_save_failed)
                                        }
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(19.dp), tint = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.save_image), color = Color.White, fontFamily = uiFont, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(
                            Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .clickable(enabled = wrappedBmp != null) {
                                    wrappedBmp?.let { bmp ->
                                        scope.launch {
                                            val file = withContext(Dispatchers.IO) { saveQuoteCardPng(context, bmp) }
                                            shareQuoteCard(
                                                context,
                                                file,
                                                topTrack ?: Track("local:wrapped", "Regalia Wrapped", "Regalia", "file:///wrapped")
                                            )
                                        }
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Rounded.IosShare, null, Modifier.size(19.dp), tint = Color(0xFF0B0D12))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.share_action), color = Color(0xFF0B0D12), fontFamily = uiFont, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun StatTile(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Column(
        modifier.frost(16.dp, base = Panel).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = Lilac)
        Text(
            value,
            fontFamily = FontFamily.Monospace,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = White,
            maxLines = 1
        )
        Label(label, 12, Quiet, FontWeight.Medium)
    }
}
