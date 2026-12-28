package app.regalia.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.regalia.R
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.roundToInt

@AndroidEntryPoint
class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setResult(RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        val manager = AppWidgetManager.getInstance(this)
        val info = manager.getAppWidgetInfo(appWidgetId)
        val kind = widgetKindForClassName(info?.provider?.className)
        val initialConfig = WidgetConfigStore.get(this, appWidgetId, kind)
        val initialOptions = manager.getAppWidgetOptions(appWidgetId)
        val rawSnap = RegaliaWidgetUpdater.readSnapshot(this)
        val snap = ensurePreviewSnapshot(rawSnap)
        val cover = WidgetDiskCache.loadBitmap(this, rawSnap.art, fallbackCurrent = true) ?: createDemoCoverBitmap()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF0066FF), background = Color(0xFF0B0D12), surface = Color(0xFF14171F))) {
                WidgetConfigScreen(
                    kind = kind,
                    initialConfig = initialConfig,
                    options = initialOptions,
                    snap = snap,
                    coverBitmap = cover,
                    onCancel = { finish() },
                    onSave = { updated ->
                        WidgetConfigStore.save(this, appWidgetId, updated)
                        RegaliaWidgetUpdater.updateSingleWidget(this, appWidgetId)
                        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                        setResult(RESULT_OK, result)
                        finish()
                    }
                )
            }
        }
    }
}

@Composable
private fun WidgetConfigScreen(
    kind: WidgetKind,
    initialConfig: WidgetConfig,
    options: Bundle?,
    snap: WidgetSnapshot,
    coverBitmap: Bitmap?,
    onCancel: () -> Unit,
    onSave: (WidgetConfig) -> Unit
) {
    val context = LocalContext.current
    var cfg by remember { mutableStateOf(initialConfig) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D12))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Header
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCancel) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = Color.White)
            }
            Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    text = stringResource(widgetNameRes(kind)),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.widget_config_subtitle),
                    color = Color(0xFF8E95A5),
                    fontSize = 12.sp
                )
            }
            Button(
                onClick = { onSave(cfg.clamped()) },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0066FF))
            ) {
                Text(stringResource(R.string.apply), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Live Preview Stage over stylized wallpaper
            val (previewW, previewH) = previewDpForKind(kind, options)
            val previewOptions = remember(kind, options, previewW, previewH) {
                Bundle(options ?: Bundle()).apply {
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, previewW)
                    putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, previewH)
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF172554), Color(0xFF0F172A), Color(0xFF311B4F))
                        )
                    )
                    .border(1.dp, Color.White.copy(0.10f), RoundedCornerShape(26.dp))
                    .padding(horizontal = 16.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                val density = LocalDensity.current
                AndroidView(
                    factory = { ctx -> FrameLayout(ctx) },
                    update = { container ->
                        container.removeAllViews()
                        val rv = RegaliaWidgetUpdater.buildViewsForKind(
                            context = context,
                            kind = kind,
                            options = previewOptions,
                            snap = snap,
                            config = cfg,
                            coverBitmap = coverBitmap
                        )
                        val inflated = rv.apply(context, container)
                        val wPx = with(density) { previewW.dp.roundToPx() }
                        val hPx = with(density) { previewH.dp.roundToPx() }
                        container.addView(inflated, FrameLayout.LayoutParams(wPx, hPx))
                    },
                    modifier = Modifier.width(previewW.dp).height(previewH.dp)
                )
            }

            // Style Picker
            ConfigSection(title = stringResource(R.string.widget_config_style)) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    WidgetThemeStyle.entries.forEach { st ->
                        ConfigChip(
                            label = stringResource(widgetStyleLabelRes(st)),
                            selected = cfg.style == st
                        ) { cfg = cfg.copy(style = st) }
                    }
                }
            }

            // Opacity & Corner Radius
            ConfigSection(title = stringResource(R.string.widget_config_surface)) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.widget_config_opacity), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text("${cfg.opacity}%", color = Color(0xFF60A5FA), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = cfg.opacity.toFloat(),
                        onValueChange = { cfg = cfg.copy(opacity = it.roundToInt()) },
                        valueRange = 30f..100f
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.widget_config_corners), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text("${cfg.cornerRadiusDp}dp", color = Color(0xFF60A5FA), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = cfg.cornerRadiusDp.toFloat(),
                        onValueChange = { cfg = cfg.copy(cornerRadiusDp = it.roundToInt()) },
                        valueRange = 14f..30f
                    )
                }
            }

            // Widget-specific options
            when (kind) {
                WidgetKind.VINYL -> {
                    ConfigSection(title = stringResource(R.string.widget_config_deck_skin)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DeckSkin.entries.forEach { skin ->
                                ConfigChip(
                                    label = stringResource(deckSkinLabelRes(skin)),
                                    selected = cfg.deckSkin == skin
                                ) { cfg = cfg.copy(deckSkin = skin) }
                            }
                        }
                    }
                }
                WidgetKind.PLAYER -> {
                    ConfigSection(title = stringResource(R.string.widget_config_content)) {
                        Row(
                            Modifier.fillMaxWidth().clickable { cfg = cfg.copy(showWaveform = !cfg.showWaveform) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.widget_config_show_waveform), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Switch(checked = cfg.showWaveform, onCheckedChange = { cfg = cfg.copy(showWaveform = it) })
                        }
                    }
                }
                WidgetKind.POSTER, WidgetKind.DECK -> {
                    ConfigSection(title = stringResource(R.string.widget_config_content)) {
                        Row(
                            Modifier.fillMaxWidth().clickable { cfg = cfg.copy(showLyrics = !cfg.showLyrics) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.widget_config_show_lyrics), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Switch(checked = cfg.showLyrics, onCheckedChange = { cfg = cfg.copy(showLyrics = it) })
                        }
                    }
                }
                WidgetKind.SHELF -> {
                    ConfigSection(title = stringResource(R.string.widget_config_shelf_source)) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ShelfSource.entries.forEach { src ->
                                ConfigChip(
                                    label = stringResource(shelfSourceLabelRes(src)),
                                    selected = cfg.shelfSource == src
                                ) { cfg = cfg.copy(shelfSource = src) }
                            }
                        }
                    }
                }
                WidgetKind.STATS -> {
                    ConfigSection(title = stringResource(R.string.widget_config_stats_period)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WidgetStatsPeriod.entries.forEach { p ->
                                ConfigChip(
                                    label = stringResource(statsPeriodLabelRes(p)),
                                    selected = cfg.statsPeriod == p
                                ) { cfg = cfg.copy(statsPeriod = p) }
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun ConfigSection(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF14171F))
            .border(1.dp, Color.White.copy(0.08f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(title.uppercase(), color = Color(0xFF8E95A5), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        content()
    }
}

@Composable
private fun ConfigChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(if (selected) Color(0xFF0066FF) else Color(0xFF1E2433))
            .border(1.dp, if (selected) Color(0xFF60A5FA) else Color.White.copy(0.09f), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

private fun previewDpForKind(kind: WidgetKind, options: Bundle?): Pair<Int, Int> {
    val w = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
    val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
    return when (kind) {
        WidgetKind.PLAYER -> (if (w >= 180) w.coerceIn(220, 340) else 320) to (if (h >= 110) h.coerceIn(130, 220) else 150)
        WidgetKind.VINYL -> 170 to 170
        WidgetKind.POSTER -> 210 to 210
        WidgetKind.DECK -> 320 to 250
        WidgetKind.AURA -> 170 to 170
        WidgetKind.MOODS -> 320 to 146
        WidgetKind.SHELF -> 320 to 156
        WidgetKind.STATS -> 320 to 146
    }
}

internal fun widgetNameRes(kind: WidgetKind): Int = when (kind) {
    WidgetKind.PLAYER -> R.string.widget_player_name
    WidgetKind.VINYL -> R.string.widget_vinyl_name
    WidgetKind.POSTER -> R.string.widget_poster_name
    WidgetKind.DECK -> R.string.widget_deck_name
    WidgetKind.AURA -> R.string.widget_aura_name
    WidgetKind.MOODS -> R.string.widget_moods_name
    WidgetKind.SHELF -> R.string.widget_shelf_name
    WidgetKind.STATS -> R.string.widget_stats_name
}

internal fun widgetStyleLabelRes(style: WidgetThemeStyle): Int = when (style) {
    WidgetThemeStyle.AUTO_COVER -> R.string.widget_style_auto
    WidgetThemeStyle.BENTO_DARK -> R.string.widget_style_dark
    WidgetThemeStyle.BENTO_LIGHT -> R.string.widget_style_light
    WidgetThemeStyle.GLASS -> R.string.widget_style_glass
    WidgetThemeStyle.MATERIAL_YOU -> R.string.widget_style_material
    WidgetThemeStyle.APP_THEME -> R.string.widget_style_app
}

internal fun deckSkinLabelRes(skin: DeckSkin): Int = when (skin) {
    DeckSkin.VINYL -> R.string.widget_skin_vinyl
    DeckSkin.CD -> R.string.widget_skin_cd
    DeckSkin.CASSETTE -> R.string.widget_skin_cassette
}

internal fun shelfSourceLabelRes(source: ShelfSource): Int = when (source) {
    ShelfSource.RECENT -> R.string.widget_shelf_recent
    ShelfSource.LIKES -> R.string.widget_shelf_likes
    ShelfSource.PLAYLISTS -> R.string.widget_shelf_playlists
    ShelfSource.REPLAY_MIX -> R.string.widget_shelf_replay
    ShelfSource.OFFLINE -> R.string.widget_shelf_offline
}

internal fun statsPeriodLabelRes(period: WidgetStatsPeriod): Int = when (period) {
    WidgetStatsPeriod.DAYS_7 -> R.string.stats_7d
    WidgetStatsPeriod.DAYS_30 -> R.string.stats_30d
    WidgetStatsPeriod.ALL_TIME -> R.string.stats_all
}

internal fun ensurePreviewSnapshot(snap: WidgetSnapshot): WidgetSnapshot {
    if (snap.title.isNotBlank() && snap.upcoming.isNotEmpty() && snap.statsByPeriod.isNotEmpty()) return snap
    val demoItems = listOf(
        WidgetShelfItem("d1", "Midnight Pulse", "Kaito", "", "track", "d1"),
        WidgetShelfItem("d2", "Electric Veil", "Mora", "", "track", "d2"),
        WidgetShelfItem("d3", "Blue Hour", "Soren", "", "track", "d3"),
        WidgetShelfItem("d4", "Afterglow", "Veyra", "", "track", "d4")
    )
    val demoStats = WidgetStatsBlock(
        streakDays = 9,
        totalMinutes = 428L,
        totalPlays = 136,
        uniqueArtists = 24,
        topArtist = "Kaito",
        topMoodId = "night",
        avgBpm = 124,
        dailyCounts = listOf(6, 11, 8, 14, 19, 12, 9, 15, 22, 17, 13, 20, 18, 25)
    )
    return snap.copy(
        title = snap.title.ifBlank { "Midnight Pulse" },
        artist = snap.artist.ifBlank { "Kaito" },
        sourceLabel = snap.sourceLabel.ifBlank { "SC" },
        bpm = if (snap.bpm > 0) snap.bpm else 124,
        durationMs = if (snap.durationMs > 0L) snap.durationMs else 214_000L,
        elapsedMs = if (snap.elapsedMs > 0L) snap.elapsedMs else 86_000L,
        playing = true,
        liked = true,
        activeMoodId = snap.activeMoodId.ifBlank { "night" },
        lyricLine = snap.lyricLine.ifBlank { "City lights dissolve into the bassline" },
        upcoming = snap.upcoming.ifEmpty {
            listOf(
                WidgetQueueItem(1, "q1", "Electric Veil", "Mora", 198_000L),
                WidgetQueueItem(2, "q2", "Blue Hour", "Soren", 232_000L),
                WidgetQueueItem(3, "q3", "Afterglow", "Veyra", 184_000L)
            )
        },
        shelfBySource = if (snap.shelfBySource.isNotEmpty()) snap.shelfBySource else ShelfSource.entries.associate { it.id to demoItems },
        statsByPeriod = if (snap.statsByPeriod.isNotEmpty()) snap.statsByPeriod else WidgetStatsPeriod.entries.associate { it.id to demoStats }
    )
}

internal fun createDemoCoverBitmap(size: Int = 280): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = size.toFloat()
    val h = size.toFloat()
    val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                android.graphics.Color.parseColor("#0B1026"),
                android.graphics.Color.parseColor("#1D4ED8"),
                android.graphics.Color.parseColor("#7C3AED")
            ),
            null, Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, w, h, bg)
    val orb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            w * 0.68f, h * 0.34f, w * 0.56f,
            intArrayOf(android.graphics.Color.parseColor("#38BDF8"), android.graphics.Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, w, h, orb)
    val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = w * 0.05f
        color = android.graphics.Color.argb(120, 255, 255, 255)
    }
    canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.28f, ring)
    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(180, 255, 255, 255) }
    canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.07f, dot)
    return bmp
}
