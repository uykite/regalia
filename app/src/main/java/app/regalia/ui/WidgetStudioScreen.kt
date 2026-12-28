package app.regalia.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.regalia.R
import app.regalia.widget.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class StudioEntry(
    val kind: WidgetKind,
    val category: String,
    val sizeBadge: String,
    val nameRes: Int,
    val descRes: Int,
    val previewW: Int,
    val previewH: Int
)

private val studioCatalog = listOf(
    StudioEntry(WidgetKind.PLAYER, "players", "4×2", R.string.widget_player_name, R.string.widget_player_desc, 310, 148),
    StudioEntry(WidgetKind.VINYL, "players", "2×2", R.string.widget_vinyl_name, R.string.widget_vinyl_desc, 164, 164),
    StudioEntry(WidgetKind.POSTER, "players", "2×2", R.string.widget_poster_name, R.string.widget_poster_desc, 186, 186),
    StudioEntry(WidgetKind.DECK, "players", "4×3", R.string.widget_deck_name, R.string.widget_deck_desc, 310, 236),
    StudioEntry(WidgetKind.AURA, "aura", "2×2", R.string.widget_aura_name, R.string.widget_aura_desc, 164, 164),
    StudioEntry(WidgetKind.MOODS, "aura", "4×2", R.string.widget_moods_name, R.string.widget_moods_desc, 310, 142),
    StudioEntry(WidgetKind.SHELF, "library", "4×2", R.string.widget_shelf_name, R.string.widget_shelf_desc, 310, 152),
    StudioEntry(WidgetKind.STATS, "library", "4×2", R.string.widget_stats_name, R.string.widget_stats_desc, 310, 142)
)

@Composable
internal fun WidgetStudioScreen() {
    val context = LocalContext.current
    val model = vm
    var category by remember { mutableStateOf("all") }
    var globalStyle by remember { mutableStateOf(WidgetThemeStyle.AUTO_COVER) }
    var deckSkin by remember { mutableStateOf(DeckSkin.VINYL) }
    var shelfSource by remember { mutableStateOf(ShelfSource.RECENT) }
    var statsPeriod by remember { mutableStateOf(WidgetStatsPeriod.DAYS_7) }
    var showLyrics by remember { mutableStateOf(true) }

    val previewData by produceState<Pair<WidgetSnapshot, android.graphics.Bitmap>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val rawSnap = RegaliaWidgetUpdater.readSnapshot(context)
            val snap = ensurePreviewSnapshot(rawSnap)
            val cover = WidgetDiskCache.loadBitmap(context, rawSnap.art, fallbackCurrent = true) ?: createDemoCoverBitmap()
            snap to cover
        }
    }

    val visibleEntries = remember(category) {
        if (category == "all") studioCatalog else studioCatalog.filter { it.category == category }
    }

    Column(Modifier.fillMaxSize()) {
        TitleBar(stringResource(R.string.widget_studio_title), true)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBottom.current + 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Label(stringResource(R.string.widget_studio_intro), 13, Quiet, lines = 2)

                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Pill(stringResource(R.string.all), category == "all") { category = "all" }
                        Pill(stringResource(R.string.widget_cat_players), category == "players") { category = "players" }
                        Pill(stringResource(R.string.widget_cat_aura), category == "aura") { category = "aura" }
                        Pill(stringResource(R.string.widget_cat_library), category == "library") { category = "library" }
                    }

                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            WidgetThemeStyle.AUTO_COVER,
                            WidgetThemeStyle.BENTO_DARK,
                            WidgetThemeStyle.BENTO_LIGHT,
                            WidgetThemeStyle.GLASS,
                            WidgetThemeStyle.MATERIAL_YOU,
                            WidgetThemeStyle.APP_THEME
                        ).forEach { st ->
                            Pill(stringResource(widgetStyleLabelRes(st)), globalStyle == st) { globalStyle = st }
                        }
                    }
                }
            }

            items(visibleEntries, key = { it.kind.id }) { entry ->
                val cardConfig = remember(globalStyle, deckSkin, shelfSource, statsPeriod, showLyrics, entry.kind) {
                    WidgetConfig(
                        style = globalStyle,
                        deckSkin = deckSkin,
                        shelfSource = shelfSource,
                        statsPeriod = statsPeriod,
                        showLyrics = showLyrics,
                        showWaveform = true
                    )
                }
                val previewOpts = remember(entry.previewW, entry.previewH) {
                    Bundle().apply {
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, entry.previewW)
                        putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, entry.previewH)
                    }
                }
                val remoteViews by produceState<RemoteViews?>(null, entry.kind, cardConfig, previewData) {
                    val data = previewData ?: return@produceState
                    value = withContext(Dispatchers.Default) {
                        RegaliaWidgetUpdater.buildViewsForKind(
                            context = context,
                            kind = entry.kind,
                            options = previewOpts,
                            snap = data.first,
                            config = cardConfig,
                            coverBitmap = data.second
                        )
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .frost(22.dp)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Label(stringResource(entry.nameRes), 16, White, FontWeight.Bold)
                            Label(stringResource(entry.descRes), 12, Quiet, lines = 2, modifier = Modifier.padding(top = 2.dp))
                        }
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Lilac.copy(alpha = 0.16f))
                                .border(1.dp, Lilac.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                entry.sizeBadge,
                                color = Lilac,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Live RemoteViews Preview Stage
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = (entry.previewH + 36).dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF172554), Color(0xFF0F172A), Color(0xFF311B4F))
                                )
                            )
                            .padding(vertical = 18.dp, horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val rv = remoteViews
                        if (rv != null) {
                            val density = LocalDensity.current
                            AndroidView(
                                factory = { ctx -> FrameLayout(ctx) },
                                update = { container ->
                                    container.removeAllViews()
                                    val inflated = rv.apply(context, container)
                                    val wPx = with(density) { entry.previewW.dp.roundToPx() }
                                    val hPx = with(density) { entry.previewH.dp.roundToPx() }
                                    container.addView(inflated, FrameLayout.LayoutParams(wPx, hPx))
                                },
                                modifier = Modifier.width(entry.previewW.dp).height(entry.previewH.dp)
                            )
                        } else {
                            CircularProgressIndicator(Modifier.size(22.dp), color = Lilac, strokeWidth = 2.dp)
                        }
                    }

                    // Quick inline options for customizable widgets
                    when (entry.kind) {
                        WidgetKind.VINYL -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DeckSkin.entries.forEach { skin ->
                                    Pill(stringResource(deckSkinLabelRes(skin)), deckSkin == skin) { deckSkin = skin }
                                }
                            }
                        }
                        WidgetKind.SHELF -> {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ShelfSource.entries.forEach { src ->
                                    Pill(stringResource(shelfSourceLabelRes(src)), shelfSource == src) { shelfSource = src }
                                }
                            }
                        }
                        WidgetKind.STATS -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                WidgetStatsPeriod.entries.forEach { p ->
                                    Pill(stringResource(statsPeriodLabelRes(p)), statsPeriod == p) { statsPeriod = p }
                                }
                            }
                        }
                        WidgetKind.POSTER, WidgetKind.DECK -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Pill(stringResource(R.string.widget_config_show_lyrics), showLyrics) {
                                    showLyrics = !showLyrics
                                }
                            }
                        }
                        else -> Unit
                    }

                    // Pin CTA
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .background(Lilac)
                            .clickable {
                                WidgetConfigStore.setPending(context, entry.kind, cardConfig)
                                val mgr = AppWidgetManager.getInstance(context)
                                if (mgr.isRequestPinAppWidgetSupported) {
                                    val provider = ComponentName(context, widgetClassFor(entry.kind))
                                    val cbIntent = Intent(context, WidgetPinReceiver::class.java).apply {
                                        putExtra(EXTRA_WIDGET_KIND, entry.kind.id)
                                    }
                                    val callback = PendingIntent.getBroadcast(
                                        context,
                                        1000 + entry.kind.ordinal,
                                        cbIntent,
                                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                                    )
                                    val ok = runCatching { mgr.requestPinAppWidget(provider, null, callback) }.getOrDefault(false)
                                    if (!ok) model.notify(R.string.widget_pin_unsupported)
                                } else {
                                    model.notify(R.string.widget_pin_unsupported)
                                }
                            }
                            .padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.PushPin, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.widget_add_to_home),
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
