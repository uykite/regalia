package app.regalia.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.toBitmap
import app.regalia.MainActivity
import app.regalia.R
import app.regalia.data.Library
import app.regalia.domain.PlayEvent
import app.regalia.domain.StatsPeriod
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMood
import app.regalia.domain.buildReplayMix
import app.regalia.domain.clock
import app.regalia.domain.computeListeningStats
import app.regalia.domain.json
import app.regalia.domain.waveform
import app.regalia.playback.Now
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

internal const val EXTRA_EXPAND_PLAYER = "app.regalia.extra.EXPAND_PLAYER"
internal const val EXTRA_START_WAVE = "app.regalia.extra.START_WAVE"
internal const val EXTRA_OPEN_STATS = "app.regalia.extra.OPEN_STATS"
internal const val EXTRA_OPEN_WIDGET_STUDIO = "app.regalia.extra.OPEN_WIDGET_STUDIO"
internal const val EXTRA_MOOD = "app.regalia.extra.MOOD"
internal const val EXTRA_QUEUE_INDEX = "app.regalia.extra.QUEUE_INDEX"
internal const val EXTRA_SHELF_SOURCE = "app.regalia.extra.SHELF_SOURCE"
internal const val EXTRA_SHELF_KIND = "app.regalia.extra.SHELF_KIND"
internal const val EXTRA_SHELF_PAYLOAD = "app.regalia.extra.SHELF_PAYLOAD"
internal const val EXTRA_WIDGET_KIND = "app.regalia.extra.WIDGET_KIND"

internal const val WIDGET_ACTION_TOGGLE = "app.regalia.widget.TOGGLE"
internal const val WIDGET_ACTION_NEXT = "app.regalia.widget.NEXT"
internal const val WIDGET_ACTION_PREV = "app.regalia.widget.PREV"
internal const val WIDGET_ACTION_LIKE = "app.regalia.widget.LIKE"
internal const val WIDGET_ACTION_SHUFFLE = "app.regalia.widget.SHUFFLE"
internal const val WIDGET_ACTION_REPEAT = "app.regalia.widget.REPEAT"
internal const val WIDGET_ACTION_START_AURA = "app.regalia.widget.START_AURA"
internal const val WIDGET_ACTION_JUMP_QUEUE = "app.regalia.widget.JUMP_QUEUE"
internal const val WIDGET_ACTION_PLAY_SHELF_ITEM = "app.regalia.widget.PLAY_SHELF_ITEM"
internal const val WIDGET_ACTION_PLAY_SHELF_ALL = "app.regalia.widget.PLAY_SHELF_ALL"

internal const val SERVICE_ACTION_WIDGET_RESUME_OR_AURA = "app.regalia.service.WIDGET_RESUME_OR_AURA"
internal const val SERVICE_ACTION_WIDGET_START_AURA = "app.regalia.service.WIDGET_START_AURA"
internal const val SERVICE_ACTION_WIDGET_PLAY_SHELF = "app.regalia.service.WIDGET_PLAY_SHELF"

private const val PREFS_NAME = "regalia_widget_state"
private const val KEY_SNAPSHOT_JSON = "snapshot_v2"
private const val KEY_TITLE = "title"
private const val KEY_ARTIST = "artist"
private const val KEY_ART = "art"
private const val KEY_PLAYING = "playing"
private const val KEY_LIKED = "liked"
private const val KEY_WAVE = "wave"

internal fun widgetClassFor(kind: WidgetKind): Class<out AppWidgetProvider> = when (kind) {
    WidgetKind.PLAYER -> RegaliaPlayerWidget::class.java
    WidgetKind.VINYL -> RegaliaVinylWidget::class.java
    WidgetKind.POSTER -> RegaliaPosterWidget::class.java
    WidgetKind.DECK -> RegaliaDeckWidget::class.java
    WidgetKind.AURA -> RegaliaAuraWidget::class.java
    WidgetKind.MOODS -> RegaliaMoodsWidget::class.java
    WidgetKind.SHELF -> RegaliaShelfWidget::class.java
    WidgetKind.STATS -> RegaliaStatsWidget::class.java
}

internal fun widgetKindForClassName(className: String?): WidgetKind = when (className) {
    RegaliaVinylWidget::class.java.name -> WidgetKind.VINYL
    RegaliaPosterWidget::class.java.name -> WidgetKind.POSTER
    RegaliaDeckWidget::class.java.name -> WidgetKind.DECK
    RegaliaAuraWidget::class.java.name -> WidgetKind.AURA
    RegaliaMoodsWidget::class.java.name -> WidgetKind.MOODS
    RegaliaShelfWidget::class.java.name -> WidgetKind.SHELF
    RegaliaStatsWidget::class.java.name -> WidgetKind.STATS
    else -> WidgetKind.PLAYER
}

internal object RegaliaWidgetUpdater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cachedArtUrl: String = ""
    @Volatile private var cachedArtBitmap: Bitmap? = null
    @Volatile private var cachedSnapshot: WidgetSnapshot? = null
    @Volatile private var pendingPushJob: Job? = null
    @Volatile private var pendingProgressJob: Job? = null
    @Volatile private var inFlightUrls = mutableSetOf<String>()

    fun hasAnyWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        return WidgetKind.entries.any { kind ->
            manager.getAppWidgetIds(ComponentName(context, widgetClassFor(kind))).isNotEmpty()
        }
    }

    fun hasShelfOrStatsWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context) ?: return false
        val shelf = manager.getAppWidgetIds(ComponentName(context, RegaliaShelfWidget::class.java))
        val stats = manager.getAppWidgetIds(ComponentName(context, RegaliaStatsWidget::class.java))
        return shelf.isNotEmpty() || stats.isNotEmpty()
    }

    fun saveSnapshotObj(context: Context, snap: WidgetSnapshot): WidgetSnapshot {
        cachedSnapshot = snap
        val appContext = context.applicationContext
        val encoded = runCatching { json.encodeToString(snap) }.getOrNull()
        val editor = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TITLE, snap.title)
            .putString(KEY_ARTIST, snap.artist)
            .putString(KEY_ART, snap.art)
            .putBoolean(KEY_PLAYING, snap.playing)
            .putBoolean(KEY_LIKED, snap.liked)
            .putBoolean(KEY_WAVE, snap.waveActive)
        if (encoded != null) editor.putString(KEY_SNAPSHOT_JSON, encoded)
        editor.apply()
        return snap
    }

    fun saveSnapshot(context: Context, now: Now, liked: Boolean, waveActive: Boolean): WidgetSnapshot {
        val prev = readSnapshot(context)
        val track = now.track
        val sameTrack = track != null && track.id == prev.trackId
        val nextUpcoming = now.nextIndices.take(3).mapIndexedNotNull { _, qIdx ->
            val t = now.queue.getOrNull(qIdx) ?: return@mapIndexedNotNull null
            WidgetQueueItem(
                queueIndex = qIdx,
                id = t.id,
                title = t.title,
                artist = t.artist,
                durationMs = t.duration,
                art = t.art
            )
        }
        val effectiveTitle = track?.title?.ifBlank { prev.title } ?: prev.title
        val effectiveArtist = track?.artist?.ifBlank { prev.artist } ?: prev.artist
        val effectiveArt = track?.art?.ifBlank { prev.art } ?: prev.art
        val effectiveDuration = track?.duration?.takeIf { it > 0L } ?: if (sameTrack) prev.durationMs else 0L
        val sourceLabel = when {
            track == null -> prev.sourceLabel
            track.local -> "LOCAL"
            track.sc -> "SC"
            else -> "YT"
        }
        val bars = when {
            track != null && (!sameTrack || prev.waveformBars.isEmpty()) ->
                waveform(emptyList(), track.id, count = 44)
            else -> prev.waveformBars
        }
        val snap = prev.copy(
            title = effectiveTitle,
            artist = effectiveArtist,
            art = effectiveArt,
            playing = now.playing,
            liked = liked,
            waveActive = waveActive,
            trackId = track?.id ?: prev.trackId,
            sourceLabel = sourceLabel,
            durationMs = effectiveDuration,
            elapsedMs = if (track != null && !sameTrack) 0L else prev.elapsedMs,
            shuffle = now.shuffle,
            repeatMode = now.repeat,
            lyricLine = if (sameTrack) prev.lyricLine else "",
            waveformBars = bars,
            upcoming = if (track != null) nextUpcoming else prev.upcoming
        )
        return saveSnapshotObj(context, snap)
    }

    fun readSnapshot(context: Context): WidgetSnapshot {
        cachedSnapshot?.let { return it }
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = p.getString(KEY_SNAPSHOT_JSON, null)
        val loaded = if (raw != null) {
            runCatching { json.decodeFromString<WidgetSnapshot>(raw) }.getOrNull()
        } else null
        val snap = loaded ?: WidgetSnapshot(
            title = p.getString(KEY_TITLE, "").orEmpty(),
            artist = p.getString(KEY_ARTIST, "").orEmpty(),
            art = p.getString(KEY_ART, "").orEmpty(),
            playing = p.getBoolean(KEY_PLAYING, false),
            liked = p.getBoolean(KEY_LIKED, false),
            waveActive = p.getBoolean(KEY_WAVE, false)
        )
        cachedSnapshot = snap
        return snap
    }

    fun updateAll(
        context: Context,
        now: Now,
        liked: Boolean,
        waveActive: Boolean,
        bpm: Int = 0,
        activeMoodId: String = "",
        waveReason: String = ""
    ) {
        val appContext = context.applicationContext
        pendingPushJob?.cancel()
        pendingPushJob = scope.launch {
            val baseSnap = saveSnapshot(appContext, now, liked, waveActive)
            val snap = saveSnapshotObj(
                appContext,
                baseSnap.copy(
                    bpm = if (bpm > 0) bpm else if (now.track?.id == baseSnap.trackId) baseSnap.bpm else 0,
                    activeMoodId = if (waveActive) activeMoodId.ifBlank { baseSnap.activeMoodId } else "",
                    waveReason = if (waveActive) waveReason.ifBlank { baseSnap.waveReason } else ""
                )
            )
            val manager = AppWidgetManager.getInstance(appContext) ?: return@launch
            if (!hasAnyWidgets(appContext)) return@launch

            val cover = resolveCurrentCover(appContext, snap.art)
            pushAll(appContext, manager, snap, cover)

            if (snap.art.isNotBlank() && cover == null) {
                fetchAndCacheBitmap(appContext, snap.art, isCurrent = true) { bmp ->
                    cachedArtUrl = snap.art
                    cachedArtBitmap = bmp
                    val mgr = AppWidgetManager.getInstance(appContext) ?: return@fetchAndCacheBitmap
                    pushAll(appContext, mgr, readSnapshot(appContext), bmp)
                }
            }
        }
    }

    fun updateProgress(context: Context, elapsedMs: Long, durationMs: Long, lyricLine: String) {
        val appContext = context.applicationContext
        pendingProgressJob?.cancel()
        pendingProgressJob = scope.launch {
            val manager = AppWidgetManager.getInstance(appContext) ?: return@launch
            if (!hasAnyWidgets(appContext)) return@launch
            val prev = readSnapshot(appContext)
            val nextAngle = if (prev.playing) (prev.vinylAngleDeg + 28f) % 360f else prev.vinylAngleDeg
            val nextSnap = prev.copy(
                elapsedMs = elapsedMs.coerceAtLeast(0L),
                durationMs = if (durationMs > 0L) durationMs else prev.durationMs,
                lyricLine = lyricLine.ifBlank { if (elapsedMs > 0L && prev.lyricLine.isNotBlank()) prev.lyricLine else "" },
                vinylAngleDeg = nextAngle
            )
            saveSnapshotObj(appContext, nextSnap)
            val cover = resolveCurrentCover(appContext, nextSnap.art)
            val dynamicKinds = listOf(WidgetKind.PLAYER, WidgetKind.VINYL, WidgetKind.POSTER, WidgetKind.DECK)
            for (kind in dynamicKinds) {
                val ids = manager.getAppWidgetIds(ComponentName(appContext, widgetClassFor(kind)))
                for (id in ids) {
                    val options = manager.getAppWidgetOptions(id)
                    val cfg = WidgetConfigStore.get(appContext, id, kind)
                    val views = buildViewsForKind(appContext, kind, options, nextSnap, cfg, cover)
                    manager.updateAppWidget(id, views)
                }
            }
        }
    }

    fun updateAppTheme(context: Context, bgHex: String, accentHex: String, isLight: Boolean) {
        val appContext = context.applicationContext
        scope.launch {
            val prev = readSnapshot(appContext)
            if (prev.appBgHex == bgHex && prev.appAccentHex == accentHex && prev.appLight == isLight) return@launch
            val updated = saveSnapshotObj(appContext, prev.copy(appBgHex = bgHex, appAccentHex = accentHex, appLight = isLight))
            val manager = AppWidgetManager.getInstance(appContext) ?: return@launch
            if (!hasAnyWidgets(appContext)) return@launch
            pushAll(appContext, manager, updated, resolveCurrentCover(appContext, updated.art))
        }
    }

    fun updateLibraryAndStats(
        context: Context,
        lib: Library,
        localTracks: List<Track>,
        events: List<PlayEvent>,
        features: Map<String, TrackFeatures>,
        dislikedIds: Set<String>
    ) {
        val prev = readSnapshot(context)
        val shelfMap = linkedMapOf<String, List<WidgetShelfItem>>()
        shelfMap[ShelfSource.RECENT.id] = lib.recent.take(4).map { t ->
            WidgetShelfItem(id = t.id, title = t.title, subtitle = t.artist, art = t.art, kind = "track", payload = t.id)
        }
        shelfMap[ShelfSource.LIKES.id] = lib.likes.take(4).map { t ->
            WidgetShelfItem(id = t.id, title = t.title, subtitle = t.artist, art = t.art, kind = "track", payload = t.id)
        }
        shelfMap[ShelfSource.PLAYLISTS.id] = lib.mixes.take(4).map { m ->
            val firstTrackArt = m.tracks.firstOrNull()?.let { lib.byId[it]?.art }.orEmpty()
            WidgetShelfItem(id = m.id, title = m.name, subtitle = "${m.tracks.size}", art = firstTrackArt, kind = "mix", payload = m.id)
        }
        val replay = buildReplayMix(lib, dislikedIds).take(4)
        shelfMap[ShelfSource.REPLAY_MIX.id] = replay.map { t ->
            WidgetShelfItem(id = t.id, title = t.title, subtitle = t.artist, art = t.art, kind = "track", payload = t.id)
        }
        val offline = (lib.downloads.mapNotNull(lib.byId::get) + localTracks).distinctBy(Track::id).take(4)
        shelfMap[ShelfSource.OFFLINE.id] = offline.map { t ->
            WidgetShelfItem(id = t.id, title = t.title, subtitle = t.artist, art = t.art, kind = "track", payload = t.id)
        }

        val statsMap = linkedMapOf<String, WidgetStatsBlock>()
        for (p in WidgetStatsPeriod.entries) {
            val sp = when (p) {
                WidgetStatsPeriod.DAYS_7 -> StatsPeriod.DAYS_7
                WidgetStatsPeriod.DAYS_30 -> StatsPeriod.DAYS_30
                WidgetStatsPeriod.ALL_TIME -> StatsPeriod.ALL_TIME
            }
            val s = computeListeningStats(sp, lib, events, features)
            statsMap[p.id] = WidgetStatsBlock(
                streakDays = s.streakDays,
                totalMinutes = s.totalMinutes,
                totalPlays = s.totalPlays,
                uniqueArtists = s.uniqueArtists,
                topArtist = s.topArtists.firstOrNull()?.name.orEmpty(),
                topMoodId = s.moodBreakdown.firstOrNull()?.first?.id.orEmpty(),
                avgBpm = s.avgBpm,
                dailyCounts = s.dailyCounts.map { it.second }.takeLast(14)
            )
        }

        val fallbackTitle = prev.title.ifBlank { lib.recent.firstOrNull()?.title.orEmpty() }
        val fallbackArtist = prev.artist.ifBlank { lib.recent.firstOrNull()?.artist.orEmpty() }
        val fallbackArt = prev.art.ifBlank { lib.recent.firstOrNull()?.art.orEmpty() }

        val updated = saveSnapshotObj(
            context,
            prev.copy(
                title = fallbackTitle,
                artist = fallbackArtist,
                art = fallbackArt,
                shelfBySource = shelfMap,
                statsByPeriod = statsMap
            )
        )

        val manager = AppWidgetManager.getInstance(context) ?: return
        val shelfIds = manager.getAppWidgetIds(ComponentName(context, RegaliaShelfWidget::class.java))
        val statsIds = manager.getAppWidgetIds(ComponentName(context, RegaliaStatsWidget::class.java))
        if (shelfIds.isEmpty() && statsIds.isEmpty()) return

        val cover = resolveCurrentCover(context, updated.art)
        for (id in shelfIds) {
            val options = manager.getAppWidgetOptions(id)
            val cfg = WidgetConfigStore.get(context, id, WidgetKind.SHELF)
            manager.updateAppWidget(id, buildShelfViews(context, options, updated, cfg, cover))
            // Pre-cache visible shelf thumbnails
            updated.shelfBySource[cfg.shelfSource.id].orEmpty().forEach { item ->
                if (item.art.isNotBlank() && WidgetDiskCache.loadBitmap(context, item.art) == null) {
                    fetchAndCacheBitmap(context, item.art, isCurrent = false) {
                        val m = AppWidgetManager.getInstance(context) ?: return@fetchAndCacheBitmap
                        val c = WidgetConfigStore.get(context, id, WidgetKind.SHELF)
                        m.updateAppWidget(id, buildShelfViews(context, m.getAppWidgetOptions(id), readSnapshot(context), c, resolveCurrentCover(context, readSnapshot(context).art)))
                    }
                }
            }
        }
        for (id in statsIds) {
            val options = manager.getAppWidgetOptions(id)
            val cfg = WidgetConfigStore.get(context, id, WidgetKind.STATS)
            manager.updateAppWidget(id, buildStatsViews(context, options, updated, cfg, cover))
        }
    }

    fun pushFromPrefs(context: Context) {
        val appContext = context.applicationContext
        pendingPushJob?.cancel()
        pendingPushJob = scope.launch {
            val manager = AppWidgetManager.getInstance(appContext) ?: return@launch
            if (!hasAnyWidgets(appContext)) return@launch
            val snap = readSnapshot(appContext)
            pushAll(appContext, manager, snap, resolveCurrentCover(appContext, snap.art))
        }
    }

    fun updateSingleWidget(context: Context, appWidgetId: Int) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val info = manager.getAppWidgetInfo(appWidgetId) ?: return
        val kind = widgetKindForClassName(info.provider?.className)
        val snap = readSnapshot(context)
        val cfg = WidgetConfigStore.get(context, appWidgetId, kind)
        val options = manager.getAppWidgetOptions(appWidgetId)
        val cover = resolveCurrentCover(context, snap.art)
        manager.updateAppWidget(appWidgetId, buildViewsForKind(context, kind, options, snap, cfg, cover))
    }

    fun updateKindWidgets(context: Context, kind: WidgetKind, appWidgetIds: IntArray) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        if (appWidgetIds.isEmpty()) return
        val snap = readSnapshot(context)
        val cover = resolveCurrentCover(context, snap.art)
        for (id in appWidgetIds) {
            val options = manager.getAppWidgetOptions(id)
            val cfg = WidgetConfigStore.get(context, id, kind)
            manager.updateAppWidget(id, buildViewsForKind(context, kind, options, snap, cfg, cover))
        }
    }

    private fun pushAll(context: Context, manager: AppWidgetManager, snap: WidgetSnapshot, cover: Bitmap?) {
        for (kind in WidgetKind.entries) {
            val ids = manager.getAppWidgetIds(ComponentName(context, widgetClassFor(kind)))
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val cfg = WidgetConfigStore.get(context, id, kind)
                manager.updateAppWidget(id, buildViewsForKind(context, kind, options, snap, cfg, cover))
            }
        }
    }

    private fun resolveCurrentCover(context: Context, artUrl: String): Bitmap? {
        if (artUrl.isNotBlank() && artUrl == cachedArtUrl && cachedArtBitmap?.isRecycled == false) {
            return cachedArtBitmap
        }
        val fromDisk = WidgetDiskCache.loadBitmap(context, artUrl, fallbackCurrent = artUrl.isBlank())
        if (fromDisk != null) {
            if (artUrl.isNotBlank()) {
                cachedArtUrl = artUrl
                cachedArtBitmap = fromDisk
            }
            return fromDisk
        }
        return null
    }

    private fun fetchAndCacheBitmap(
        context: Context,
        url: String,
        isCurrent: Boolean,
        onReady: (Bitmap) -> Unit
    ) {
        synchronized(inFlightUrls) {
            if (!inFlightUrls.add(url)) return
        }
        val appContext = context.applicationContext
        scope.launch {
            try {
                val bmp = runCatching {
                    val result = appContext.imageLoader.execute(
                        ImageRequest.Builder(appContext)
                            .data(url)
                            .size(360)
                            .allowHardware(false)
                            .build()
                    )
                    result.drawable?.toBitmap(360, 360)
                }.getOrNull()
                if (bmp != null) {
                    WidgetDiskCache.putBitmap(appContext, url, bmp, isCurrent = isCurrent)
                    onReady(bmp)
                }
            } finally {
                synchronized(inFlightUrls) { inFlightUrls.remove(url) }
            }
        }
    }

    fun buildViewsForKind(
        context: Context,
        kind: WidgetKind,
        options: Bundle?,
        snap: WidgetSnapshot,
        config: WidgetConfig = WidgetConfig(),
        coverBitmap: Bitmap? = null
    ): RemoteViews = when (kind) {
        WidgetKind.PLAYER -> buildPlayerViews(context, options, snap, coverBitmap, config)
        WidgetKind.VINYL -> buildVinylViews(context, options, snap, coverBitmap, config)
        WidgetKind.POSTER -> buildPosterViews(context, options, snap, coverBitmap, config)
        WidgetKind.DECK -> buildDeckViews(context, options, snap, coverBitmap, config)
        WidgetKind.AURA -> buildAuraViews(context, snap, config, coverBitmap)
        WidgetKind.MOODS -> buildMoodsViews(context, options, snap, config, coverBitmap)
        WidgetKind.SHELF -> buildShelfViews(context, options, snap, config, coverBitmap)
        WidgetKind.STATS -> buildStatsViews(context, options, snap, config, coverBitmap)
    }

    internal fun buildPlayerViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap? = null,
        config: WidgetConfig = WidgetConfig()
    ): RemoteViews {
        val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
        val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64) ?: 64
        val layoutRes = when {
            minHeight >= 180 -> R.layout.widget_player_tall
            minHeight >= 115 -> R.layout.widget_player_large
            minWidth < 190 -> R.layout.widget_player_mini
            else -> R.layout.widget_player_compact
        }
        val views = RemoteViews(context.packageName, layoutRes)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val (bgW, bgH) = when (layoutRes) {
            R.layout.widget_player_tall -> 420 to 320
            R.layout.widget_player_large -> 420 to 210
            R.layout.widget_player_mini -> 260 to 110
            else -> 420 to 110
        }
        val rawRadius = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.52f
        val radiusPx = if (layoutRes == R.layout.widget_player_compact || layoutRes == R.layout.widget_player_mini) {
            rawRadius.coerceAtMost(28f)
        } else {
            rawRadius
        }
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(bgW, bgH, palette, config, radiusPx)
        )

        val titleText = snap.title.ifBlank { context.getString(R.string.widget_empty_title) }
        val artistText = snap.artist.ifBlank { context.getString(R.string.widget_empty_sub) }
        views.setTextViewText(R.id.widget_title, titleText)
        views.setTextViewText(R.id.widget_artist, artistText)
        views.setTextColor(R.id.widget_title, palette.fg)
        views.setTextColor(R.id.widget_artist, palette.muted)

        if (coverBitmap != null && !coverBitmap.isRecycled) {
            views.setImageViewBitmap(
                R.id.widget_cover,
                WidgetArtRenderer.renderRoundedCover(coverBitmap, 160, 26f)
            )
        } else {
            views.setImageViewResource(R.id.widget_cover, R.drawable.ic_regalia_small)
        }

        views.setImageViewResource(
            R.id.widget_play,
            if (snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
        views.setInt(R.id.widget_next, "setColorFilter", palette.fg)

        val openPlayer = activityIntent(context, requestCode = 100, expandPlayer = true)
        views.setOnClickPendingIntent(R.id.widget_cover, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_meta, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_play, broadcastIntent(context, 101, WIDGET_ACTION_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_next, broadcastIntent(context, 102, WIDGET_ACTION_NEXT))

        if (layoutRes != R.layout.widget_player_mini) {
            views.setInt(R.id.widget_prev, "setColorFilter", palette.fg)
            views.setImageViewResource(
                R.id.widget_like,
                if (snap.liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
            )
            views.setInt(R.id.widget_like, "setColorFilter", if (snap.liked) palette.accent else palette.muted)
            views.setOnClickPendingIntent(R.id.widget_prev, broadcastIntent(context, 103, WIDGET_ACTION_PREV))
            views.setOnClickPendingIntent(R.id.widget_like, broadcastIntent(context, 104, WIDGET_ACTION_LIKE))
        }

        if (layoutRes == R.layout.widget_player_large || layoutRes == R.layout.widget_player_tall) {
            views.setTextColor(R.id.widget_eyebrow, palette.accent)
            val eyebrow = buildString {
                append("REGALIA")
                if (snap.sourceLabel.isNotBlank()) append(" • ").append(snap.sourceLabel)
                if (snap.bpm > 0) append(" • ").append(snap.bpm).append(" BPM")
            }
            views.setTextViewText(R.id.widget_eyebrow, eyebrow)
            views.setInt(R.id.widget_aura_shortcut, "setColorFilter", palette.accent)
            views.setOnClickPendingIntent(R.id.widget_aura_shortcut, broadcastIntent(context, 105, WIDGET_ACTION_START_AURA))
            views.setInt(R.id.widget_shuffle, "setColorFilter", if (snap.shuffle) palette.accent else palette.muted)
            views.setOnClickPendingIntent(R.id.widget_shuffle, broadcastIntent(context, 106, WIDGET_ACTION_SHUFFLE))

            if (config.showWaveform) {
                views.setViewVisibility(R.id.widget_wave_row, View.VISIBLE)
                val progress = if (snap.durationMs > 0L) (snap.elapsedMs.toFloat() / snap.durationMs).coerceIn(0f, 1f) else 0f
                views.setTextViewText(R.id.widget_elapsed, clock(snap.elapsedMs))
                views.setTextViewText(R.id.widget_duration, clock(snap.durationMs))
                views.setTextColor(R.id.widget_elapsed, palette.muted)
                views.setTextColor(R.id.widget_duration, palette.muted)
                val inactive = ColorUtils.setAlphaComponent(palette.muted, 92)
                views.setImageViewBitmap(
                    R.id.widget_waveform,
                    WidgetArtRenderer.renderWaveformBitmap(snap.waveformBars, progress, 300, 32, palette.accent, inactive)
                )
            } else {
                views.setViewVisibility(R.id.widget_wave_row, View.GONE)
            }
        }

        if (layoutRes == R.layout.widget_player_tall) {
            val repeatRes = if (snap.repeatMode == 1) R.drawable.ic_widget_repeat_one else R.drawable.ic_widget_repeat
            views.setImageViewResource(R.id.widget_repeat, repeatRes)
            views.setInt(R.id.widget_repeat, "setColorFilter", if (snap.repeatMode != 0) palette.accent else palette.muted)
            views.setOnClickPendingIntent(R.id.widget_repeat, broadcastIntent(context, 107, WIDGET_ACTION_REPEAT))
            if (config.showLyrics && snap.lyricLine.isNotBlank()) {
                views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                views.setTextViewText(R.id.widget_lyric, "“${snap.lyricLine}”")
                views.setTextColor(R.id.widget_lyric, palette.fg)
            } else {
                views.setViewVisibility(R.id.widget_lyric, View.GONE)
            }
        }

        return views
    }

    internal fun buildVinylViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap? = null,
        config: WidgetConfig = WidgetConfig()
    ): RemoteViews {
        val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 130) ?: 130
        val wide = minWidth >= 220
        val layoutRes = if (wide) R.layout.widget_vinyl_wide else R.layout.widget_vinyl_square
        val views = RemoteViews(context.packageName, layoutRes)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.65f
        val (bgW, bgH) = if (wide) 420 to 210 else 280 to 280
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(bgW, bgH, palette, config, radiusPx)
        )

        val discSize = if (wide) 220 else 256
        val deckBmp = WidgetArtRenderer.renderDeckArtwork(
            skin = config.deckSkin,
            cover = coverBitmap,
            palette = palette,
            sizePx = discSize,
            playing = snap.playing,
            angleDeg = snap.vinylAngleDeg,
            title = snap.title,
            artist = snap.artist
        )
        views.setImageViewBitmap(R.id.widget_vinyl_art, deckBmp)

        val titleText = snap.title.ifBlank { context.getString(R.string.widget_empty_title) }
        val artistText = snap.artist.ifBlank { context.getString(R.string.widget_empty_sub) }
        views.setTextViewText(R.id.widget_title, titleText)
        views.setTextViewText(R.id.widget_artist, artistText)
        views.setTextColor(R.id.widget_title, palette.fg)
        views.setTextColor(R.id.widget_artist, palette.muted)
        views.setImageViewResource(
            R.id.widget_play,
            if (snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )

        val openPlayer = activityIntent(context, requestCode = 300, expandPlayer = true)
        views.setOnClickPendingIntent(R.id.widget_vinyl_art, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_meta, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_play, broadcastIntent(context, 301, WIDGET_ACTION_TOGGLE))

        if (wide) {
            val badge = when (config.deckSkin) {
                DeckSkin.VINYL -> "VINYL DECK"
                DeckSkin.CD -> "HOLO CD"
                DeckSkin.CASSETTE -> "CASSETTE A"
            }
            views.setTextViewText(R.id.widget_deck_badge, badge)
            views.setTextColor(R.id.widget_deck_badge, palette.accent)
            views.setInt(R.id.widget_prev, "setColorFilter", palette.fg)
            views.setInt(R.id.widget_next, "setColorFilter", palette.fg)
            views.setImageViewResource(
                R.id.widget_like,
                if (snap.liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
            )
            views.setInt(R.id.widget_like, "setColorFilter", if (snap.liked) palette.accent else palette.muted)
            val progress = if (snap.durationMs > 0L) (snap.elapsedMs.toFloat() / snap.durationMs).coerceIn(0f, 1f) else 0f
            views.setImageViewBitmap(
                R.id.widget_waveform,
                WidgetArtRenderer.renderWaveformBitmap(
                    snap.waveformBars,
                    progress,
                    240,
                    26,
                    palette.accent,
                    ColorUtils.setAlphaComponent(palette.muted, 88)
                )
            )
            views.setOnClickPendingIntent(R.id.widget_prev, broadcastIntent(context, 302, WIDGET_ACTION_PREV))
            views.setOnClickPendingIntent(R.id.widget_next, broadcastIntent(context, 303, WIDGET_ACTION_NEXT))
            views.setOnClickPendingIntent(R.id.widget_like, broadcastIntent(context, 304, WIDGET_ACTION_LIKE))
        }
        return views
    }

    internal fun buildPosterViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap? = null,
        config: WidgetConfig = WidgetConfig()
    ): RemoteViews {
        val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 130) ?: 130
        val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130) ?: 130
        val large = minWidth >= 210 && minHeight >= 190
        val layoutRes = if (large) R.layout.widget_poster_large else R.layout.widget_poster_small
        val views = RemoteViews(context.packageName, layoutRes)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.72f
        val (bgW, bgH) = if (large) 420 to 420 else 300 to 300
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderPosterBackground(bgW, bgH, coverBitmap, palette, config, radiusPx)
        )

        val badge = buildString {
            append(if (snap.sourceLabel.isNotBlank()) snap.sourceLabel else "REGALIA")
            if (snap.bpm > 0) append(" • ").append(snap.bpm).append(" BPM")
        }
        views.setTextViewText(R.id.widget_poster_badge, badge)
        views.setTextViewText(R.id.widget_title, snap.title.ifBlank { context.getString(R.string.widget_empty_title) })
        views.setTextViewText(R.id.widget_artist, snap.artist.ifBlank { context.getString(R.string.widget_empty_sub) })
        views.setImageViewResource(
            R.id.widget_play,
            if (snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
        views.setImageViewResource(
            R.id.widget_like,
            if (snap.liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
        )
        views.setInt(R.id.widget_like, "setColorFilter", if (snap.liked) palette.accent else Color.WHITE)

        val openPlayer = activityIntent(context, requestCode = 400, expandPlayer = true)
        views.setOnClickPendingIntent(R.id.widget_meta, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_root, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_play, broadcastIntent(context, 401, WIDGET_ACTION_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_like, broadcastIntent(context, 402, WIDGET_ACTION_LIKE))

        if (large) {
            views.setInt(R.id.widget_prev, "setColorFilter", Color.WHITE)
            views.setInt(R.id.widget_next, "setColorFilter", Color.WHITE)
            views.setInt(R.id.widget_aura_shortcut, "setColorFilter", Color.WHITE)
            views.setOnClickPendingIntent(R.id.widget_prev, broadcastIntent(context, 403, WIDGET_ACTION_PREV))
            views.setOnClickPendingIntent(R.id.widget_next, broadcastIntent(context, 404, WIDGET_ACTION_NEXT))
            views.setOnClickPendingIntent(R.id.widget_shuffle, broadcastIntent(context, 405, WIDGET_ACTION_SHUFFLE))
            views.setOnClickPendingIntent(R.id.widget_aura_shortcut, broadcastIntent(context, 406, WIDGET_ACTION_START_AURA))
            views.setInt(R.id.widget_shuffle, "setColorFilter", if (snap.shuffle) palette.accent else Color.WHITE)
            if (config.showLyrics && snap.lyricLine.isNotBlank()) {
                views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
                views.setTextViewText(R.id.widget_lyric, "“${snap.lyricLine}”")
            } else {
                views.setViewVisibility(R.id.widget_lyric, View.GONE)
            }
        }
        return views
    }

    internal fun buildDeckViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap? = null,
        config: WidgetConfig = WidgetConfig()
    ): RemoteViews {
        val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 200) ?: 200
        val views = RemoteViews(context.packageName, R.layout.widget_deck_dashboard)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.65f
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(420, 340, palette, config, radiusPx)
        )

        views.setTextViewText(R.id.widget_title, snap.title.ifBlank { context.getString(R.string.widget_empty_title) })
        views.setTextViewText(R.id.widget_artist, snap.artist.ifBlank { context.getString(R.string.widget_empty_sub) })
        views.setTextColor(R.id.widget_title, palette.fg)
        views.setTextColor(R.id.widget_artist, palette.muted)
        if (coverBitmap != null && !coverBitmap.isRecycled) {
            views.setImageViewBitmap(R.id.widget_cover, WidgetArtRenderer.renderRoundedCover(coverBitmap, 140, 22f))
        } else {
            views.setImageViewResource(R.id.widget_cover, R.drawable.ic_regalia_small)
        }

        if (config.showLyrics && snap.lyricLine.isNotBlank()) {
            views.setViewVisibility(R.id.widget_lyric, View.VISIBLE)
            views.setTextViewText(R.id.widget_lyric, "“${snap.lyricLine}”")
            views.setTextColor(R.id.widget_lyric, palette.fg)
        } else {
            views.setViewVisibility(R.id.widget_lyric, View.GONE)
        }

        val progress = if (snap.durationMs > 0L) (snap.elapsedMs.toFloat() / snap.durationMs).coerceIn(0f, 1f) else 0f
        views.setTextViewText(R.id.widget_elapsed, clock(snap.elapsedMs))
        views.setTextViewText(R.id.widget_duration, clock(snap.durationMs))
        views.setTextColor(R.id.widget_elapsed, palette.muted)
        views.setTextColor(R.id.widget_duration, palette.muted)
        views.setImageViewBitmap(
            R.id.widget_waveform,
            WidgetArtRenderer.renderWaveformBitmap(
                snap.waveformBars,
                progress,
                300,
                32,
                palette.accent,
                ColorUtils.setAlphaComponent(palette.muted, 90)
            )
        )

        views.setImageViewResource(
            R.id.widget_play,
            if (snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
        views.setImageViewResource(
            R.id.widget_like,
            if (snap.liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
        )
        views.setInt(R.id.widget_like, "setColorFilter", if (snap.liked) palette.accent else palette.muted)
        views.setInt(R.id.widget_prev, "setColorFilter", palette.fg)
        views.setInt(R.id.widget_next, "setColorFilter", palette.fg)
        views.setInt(R.id.widget_shuffle, "setColorFilter", if (snap.shuffle) palette.accent else palette.muted)
        val repeatRes = if (snap.repeatMode == 1) R.drawable.ic_widget_repeat_one else R.drawable.ic_widget_repeat
        views.setImageViewResource(R.id.widget_repeat, repeatRes)
        views.setInt(R.id.widget_repeat, "setColorFilter", if (snap.repeatMode != 0) palette.accent else palette.muted)
        views.setInt(R.id.widget_aura_shortcut, "setColorFilter", palette.accent)

        val openPlayer = activityIntent(context, requestCode = 500, expandPlayer = true)
        views.setOnClickPendingIntent(R.id.widget_cover, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_meta, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_play, broadcastIntent(context, 501, WIDGET_ACTION_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_next, broadcastIntent(context, 502, WIDGET_ACTION_NEXT))
        views.setOnClickPendingIntent(R.id.widget_prev, broadcastIntent(context, 503, WIDGET_ACTION_PREV))
        views.setOnClickPendingIntent(R.id.widget_like, broadcastIntent(context, 504, WIDGET_ACTION_LIKE))
        views.setOnClickPendingIntent(R.id.widget_shuffle, broadcastIntent(context, 505, WIDGET_ACTION_SHUFFLE))
        views.setOnClickPendingIntent(R.id.widget_repeat, broadcastIntent(context, 506, WIDGET_ACTION_REPEAT))
        views.setOnClickPendingIntent(R.id.widget_aura_shortcut, broadcastIntent(context, 507, WIDGET_ACTION_START_AURA))

        val showQueue = minHeight >= 165 && snap.upcoming.isNotEmpty()
        views.setViewVisibility(R.id.widget_queue_section, if (showQueue) View.VISIBLE else View.GONE)
        if (showQueue) {
            views.setTextColor(R.id.widget_queue_header, palette.muted)
            val rows = listOf(
                Triple(R.id.widget_q1, R.id.widget_q1_num, Pair(R.id.widget_q1_title, R.id.widget_q1_dur)),
                Triple(R.id.widget_q2, R.id.widget_q2_num, Pair(R.id.widget_q2_title, R.id.widget_q2_dur)),
                Triple(R.id.widget_q3, R.id.widget_q3_num, Pair(R.id.widget_q3_title, R.id.widget_q3_dur))
            )
            rows.forEachIndexed { idx, (rowId, numId, titleDur) ->
                val item = snap.upcoming.getOrNull(idx)
                if (item != null) {
                    views.setViewVisibility(rowId, View.VISIBLE)
                    views.setTextViewText(numId, "%02d".format(idx + 1))
                    views.setTextColor(numId, palette.accent)
                    views.setTextViewText(titleDur.first, "${item.title} • ${item.artist}")
                    views.setTextColor(titleDur.first, palette.fg)
                    views.setTextViewText(titleDur.second, if (item.durationMs > 0L) clock(item.durationMs) else "")
                    views.setTextColor(titleDur.second, palette.muted)
                    val jumpIntent = broadcastIntent(
                        context = context,
                        requestCode = 510 + idx,
                        action = WIDGET_ACTION_JUMP_QUEUE,
                        extras = Bundle().apply { putInt(EXTRA_QUEUE_INDEX, item.queueIndex) }
                    )
                    views.setOnClickPendingIntent(rowId, jumpIntent)
                } else {
                    views.setViewVisibility(rowId, View.GONE)
                }
            }
        }
        return views
    }

    internal fun buildAuraViews(
        context: Context,
        snap: WidgetSnapshot,
        config: WidgetConfig = WidgetConfig(),
        coverBitmap: Bitmap? = null
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_aura_tile)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.72f
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderAuraBackground(280, 280, snap.activeMoodId, coverBitmap, palette, config, radiusPx)
        )
        val moodLabel = moodLabel(context, snap.activeMoodId)
        val badge = if (moodLabel.isNotBlank()) "AURA • ${moodLabel.uppercase()}" else "REGALIA • AURA"
        views.setTextViewText(R.id.widget_aura_badge, badge)

        val sub = if (snap.waveActive && snap.title.isNotBlank()) {
            "${snap.title}\n${snap.artist}"
        } else {
            context.getString(R.string.widget_aura_start)
        }
        views.setTextViewText(R.id.widget_aura_sub, sub)

        if (snap.waveReason.isNotBlank()) {
            views.setViewVisibility(R.id.widget_aura_reason, View.VISIBLE)
            views.setTextViewText(R.id.widget_aura_reason, snap.waveReason)
        } else {
            views.setViewVisibility(R.id.widget_aura_reason, View.GONE)
        }

        views.setImageViewResource(
            R.id.widget_aura_play,
            if (snap.waveActive && snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
        val auraIntent = if (snap.waveActive) {
            broadcastIntent(context, 201, WIDGET_ACTION_TOGGLE)
        } else {
            broadcastIntent(context, 202, WIDGET_ACTION_START_AURA)
        }
        views.setOnClickPendingIntent(R.id.widget_aura_root, auraIntent)
        views.setOnClickPendingIntent(R.id.widget_aura_play, auraIntent)
        return views
    }

    internal fun buildMoodsViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        config: WidgetConfig = WidgetConfig(),
        coverBitmap: Bitmap? = null
    ): RemoteViews {
        val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 120) ?: 120
        val compact = minHeight < 100
        val layoutRes = if (compact) R.layout.widget_moods_compact else R.layout.widget_moods_grid
        val views = RemoteViews(context.packageName, layoutRes)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.65f
        val (bgW, bgH) = if (compact) 420 to 105 else 420 to 210
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(bgW, bgH, palette, config, radiusPx)
        )

        if (!compact) {
            views.setTextColor(R.id.widget_moods_header, palette.fg)
            val activeLabel = moodLabel(context, snap.activeMoodId)
            views.setTextViewText(R.id.widget_moods_active_label, activeLabel.uppercase())
            views.setTextColor(R.id.widget_moods_active_label, palette.accent)
        }

        val moods = listOf(
            R.id.widget_mood_energetic to TrackMood.ENERGETIC,
            R.id.widget_mood_aggressive to TrackMood.AGGRESSIVE,
            R.id.widget_mood_happy to TrackMood.HAPPY,
            R.id.widget_mood_calm to TrackMood.CALM,
            R.id.widget_mood_sad to TrackMood.SAD,
            R.id.widget_mood_night to TrackMood.NIGHT
        )
        moods.forEachIndexed { idx, (viewId, mood) ->
            val label = context.getString(moodRes(mood))
            val isActive = snap.waveActive && snap.activeMoodId.equals(mood.id, ignoreCase = true)
            views.setTextViewText(viewId, if (isActive) "• $label" else label)
            val intent = broadcastIntent(
                context = context,
                requestCode = 600 + idx,
                action = WIDGET_ACTION_START_AURA,
                extras = Bundle().apply { putString(EXTRA_MOOD, mood.id) }
            )
            views.setOnClickPendingIntent(viewId, intent)
        }
        return views
    }

    internal fun buildShelfViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        config: WidgetConfig = WidgetConfig(),
        coverBitmap: Bitmap? = null
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_shelf_grid)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.65f
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(420, 220, palette, config, radiusPx)
        )
        views.setTextColor(R.id.widget_shelf_eyebrow, palette.accent)
        views.setTextColor(R.id.widget_shelf_title, palette.fg)
        val sourceTitle = when (config.shelfSource) {
            ShelfSource.RECENT -> context.getString(R.string.widget_shelf_recent)
            ShelfSource.LIKES -> context.getString(R.string.widget_shelf_likes)
            ShelfSource.PLAYLISTS -> context.getString(R.string.widget_shelf_playlists)
            ShelfSource.REPLAY_MIX -> context.getString(R.string.widget_shelf_replay)
            ShelfSource.OFFLINE -> context.getString(R.string.widget_shelf_offline)
        }
        views.setTextViewText(R.id.widget_shelf_title, sourceTitle)

        val playAllIntent = broadcastIntent(
            context = context,
            requestCode = 700,
            action = WIDGET_ACTION_PLAY_SHELF_ALL,
            extras = Bundle().apply { putString(EXTRA_SHELF_SOURCE, config.shelfSource.id) }
        )
        views.setOnClickPendingIntent(R.id.widget_shelf_play_all, playAllIntent)

        val items = snap.shelfBySource[config.shelfSource.id].orEmpty().take(4)
        if (items.isEmpty()) {
            views.setViewVisibility(R.id.widget_shelf_cards, View.GONE)
            views.setViewVisibility(R.id.widget_shelf_empty, View.VISIBLE)
            views.setTextColor(R.id.widget_shelf_empty, palette.fg)
            views.setOnClickPendingIntent(
                R.id.widget_shelf_empty,
                broadcastIntent(context, 709, WIDGET_ACTION_START_AURA)
            )
            return views
        }

        views.setViewVisibility(R.id.widget_shelf_cards, View.VISIBLE)
        views.setViewVisibility(R.id.widget_shelf_empty, View.GONE)
        val slots = listOf(
            intArrayOf(R.id.widget_shelf_1, R.id.widget_shelf_1_art, R.id.widget_shelf_1_title, R.id.widget_shelf_1_sub),
            intArrayOf(R.id.widget_shelf_2, R.id.widget_shelf_2_art, R.id.widget_shelf_2_title, R.id.widget_shelf_2_sub),
            intArrayOf(R.id.widget_shelf_3, R.id.widget_shelf_3_art, R.id.widget_shelf_3_title, R.id.widget_shelf_3_sub),
            intArrayOf(R.id.widget_shelf_4, R.id.widget_shelf_4_art, R.id.widget_shelf_4_title, R.id.widget_shelf_4_sub)
        )
        slots.forEachIndexed { idx, ids ->
            val item = items.getOrNull(idx)
            if (item != null) {
                views.setViewVisibility(ids[0], View.VISIBLE)
                views.setTextViewText(ids[2], item.title)
                views.setTextViewText(ids[3], item.subtitle)
                views.setTextColor(ids[2], palette.fg)
                views.setTextColor(ids[3], palette.muted)
                val artBmp = WidgetDiskCache.loadBitmap(context, item.art)
                    ?: if (item.art == snap.art) coverBitmap else null
                if (artBmp != null && !artBmp.isRecycled) {
                    views.setImageViewBitmap(ids[1], WidgetArtRenderer.renderRoundedCover(artBmp, 132, 22f))
                } else {
                    views.setImageViewBitmap(ids[1], WidgetArtRenderer.renderFallbackCover("${item.id}:${item.title}", 132, 22f))
                }
                val itemIntent = broadcastIntent(
                    context = context,
                    requestCode = 710 + idx,
                    action = WIDGET_ACTION_PLAY_SHELF_ITEM,
                    extras = Bundle().apply {
                        putString(EXTRA_SHELF_SOURCE, config.shelfSource.id)
                        putString(EXTRA_SHELF_KIND, item.kind)
                        putString(EXTRA_SHELF_PAYLOAD, item.payload)
                    }
                )
                views.setOnClickPendingIntent(ids[0], itemIntent)
            } else {
                views.setViewVisibility(ids[0], View.INVISIBLE)
            }
        }
        return views
    }

    internal fun buildStatsViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        config: WidgetConfig = WidgetConfig(),
        coverBitmap: Bitmap? = null
    ): RemoteViews {
        val minWidth = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) ?: 250
        val compact = minWidth < 190
        val layoutRes = if (compact) R.layout.widget_stats_compact else R.layout.widget_stats_wide
        val views = RemoteViews(context.packageName, layoutRes)
        val palette = WidgetArtRenderer.resolvePalette(context, config, coverBitmap, snap)
        val radiusPx = WidgetArtRenderer.dpToPx(context, config.cornerRadiusDp.toFloat()).toFloat() * 0.65f
        val (bgW, bgH) = if (compact) 260 to 260 else 420 to 210
        views.setImageViewBitmap(
            R.id.widget_bg,
            WidgetArtRenderer.renderCardBackground(bgW, bgH, palette, config, radiusPx)
        )

        val stats = snap.statsByPeriod[config.statsPeriod.id] ?: WidgetStatsBlock()
        val periodBadge = when (config.statsPeriod) {
            WidgetStatsPeriod.DAYS_7 -> "7D"
            WidgetStatsPeriod.DAYS_30 -> "30D"
            WidgetStatsPeriod.ALL_TIME -> "ALL"
        }
        views.setTextViewText(R.id.widget_stats_period, periodBadge)
        views.setTextColor(R.id.widget_stats_period, palette.muted)
        views.setInt(R.id.widget_stats_flame, "setColorFilter", Color.parseColor("#FF9F0A"))

        val streakText = if (compact) "${stats.streakDays}d" else context.getString(R.string.widget_stats_streak_fmt, stats.streakDays)
        views.setTextViewText(R.id.widget_stats_streak, streakText)

        val hrs = stats.totalMinutes / 60L
        val mins = stats.totalMinutes % 60L
        val timeText = if (hrs > 0L) {
            context.getString(R.string.widget_stats_hours_mins, hrs, mins)
        } else {
            context.getString(R.string.widget_stats_mins, mins)
        }
        views.setTextViewText(R.id.widget_stats_time, timeText)
        views.setTextColor(R.id.widget_stats_time, palette.fg)

        val metaText = if (compact) {
            context.getString(R.string.widget_stats_plays_short, stats.totalPlays)
        } else {
            context.getString(R.string.widget_stats_plays_artists, stats.totalPlays, stats.uniqueArtists)
        }
        views.setTextViewText(R.id.widget_stats_meta, metaText)
        views.setTextColor(R.id.widget_stats_meta, palette.muted)

        val chartBmp = WidgetArtRenderer.renderStatsChartBitmap(
            dailyCounts = stats.dailyCounts,
            widthPx = if (compact) 220 else 230,
            heightPx = if (compact) 90 else 130,
            accentColor = palette.accent,
            mutedColor = palette.muted
        )
        views.setImageViewBitmap(R.id.widget_stats_chart, chartBmp)

        if (!compact) {
            views.setTextColor(R.id.widget_stats_chart_label, palette.muted)
            val topArtistLine = if (stats.topArtist.isNotBlank()) "#1 ${stats.topArtist}" else ""
            views.setTextViewText(R.id.widget_stats_top_artist, topArtistLine)
            views.setTextColor(R.id.widget_stats_top_artist, palette.fg)
            val vibeParts = buildList {
                moodLabel(context, stats.topMoodId).takeIf { it.isNotBlank() }?.let { add(it) }
                if (stats.avgBpm > 0) add("${stats.avgBpm} BPM")
            }
            views.setTextViewText(R.id.widget_stats_vibe, vibeParts.joinToString(" • "))
            views.setTextColor(R.id.widget_stats_vibe, palette.accent)
        }

        val openStats = activityIntent(context, requestCode = 800, openStats = true)
        views.setOnClickPendingIntent(R.id.widget_root, openStats)
        return views
    }

    private fun moodRes(mood: TrackMood): Int = when (mood) {
        TrackMood.AGGRESSIVE -> R.string.mood_aggressive
        TrackMood.ENERGETIC -> R.string.mood_energetic
        TrackMood.HAPPY -> R.string.mood_happy
        TrackMood.CALM -> R.string.mood_calm
        TrackMood.SAD -> R.string.mood_sad
        TrackMood.NIGHT -> R.string.mood_night
    }

    private fun moodLabel(context: Context, moodId: String): String {
        val mood = TrackMood.fromId(moodId) ?: return ""
        return context.getString(moodRes(mood))
    }

    private fun broadcastIntent(
        context: Context,
        requestCode: Int,
        action: String,
        extras: Bundle? = null
    ): PendingIntent {
        val intent = Intent(context, WidgetActionReceiver::class.java).apply {
            this.action = action
            if (extras != null) putExtras(extras)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun activityIntent(
        context: Context,
        requestCode: Int,
        expandPlayer: Boolean = false,
        startWave: Boolean = false,
        openStats: Boolean = false
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (expandPlayer) putExtra(EXTRA_EXPAND_PLAYER, true)
            if (startWave) putExtra(EXTRA_START_WAVE, true)
            if (openStats) putExtra(EXTRA_OPEN_STATS, true)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
