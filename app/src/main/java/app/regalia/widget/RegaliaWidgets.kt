package app.regalia.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import app.regalia.MainActivity
import app.regalia.R
import app.regalia.data.LibraryStore
import app.regalia.playback.Now
import app.regalia.playback.Playback
import coil.imageLoader
import coil.request.ImageRequest
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

internal const val EXTRA_EXPAND_PLAYER = "app.regalia.extra.EXPAND_PLAYER"
internal const val EXTRA_START_WAVE = "app.regalia.extra.START_WAVE"

internal const val WIDGET_ACTION_TOGGLE = "app.regalia.widget.TOGGLE"
internal const val WIDGET_ACTION_NEXT = "app.regalia.widget.NEXT"
internal const val WIDGET_ACTION_PREV = "app.regalia.widget.PREV"
internal const val WIDGET_ACTION_LIKE = "app.regalia.widget.LIKE"
internal const val WIDGET_ACTION_START_AURA = "app.regalia.widget.START_AURA"

private const val PREFS_NAME = "regalia_widget_state"
private const val KEY_TITLE = "title"
private const val KEY_ARTIST = "artist"
private const val KEY_ART = "art"
private const val KEY_PLAYING = "playing"
private const val KEY_LIKED = "liked"
private const val KEY_WAVE = "wave"

internal data class WidgetSnapshot(
    val title: String = "",
    val artist: String = "",
    val art: String = "",
    val playing: Boolean = false,
    val liked: Boolean = false,
    val waveActive: Boolean = false
)

internal object RegaliaWidgetUpdater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var cachedArtUrl: String = ""
    @Volatile private var cachedArtBitmap: Bitmap? = null

    fun saveSnapshot(context: Context, now: Now, liked: Boolean, waveActive: Boolean): WidgetSnapshot {
        val track = now.track
        val snap = WidgetSnapshot(
            title = track?.title.orEmpty(),
            artist = track?.artist.orEmpty(),
            art = track?.art.orEmpty(),
            playing = now.playing,
            liked = liked,
            waveActive = waveActive
        )
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_TITLE, snap.title)
            .putString(KEY_ARTIST, snap.artist)
            .putString(KEY_ART, snap.art)
            .putBoolean(KEY_PLAYING, snap.playing)
            .putBoolean(KEY_LIKED, snap.liked)
            .putBoolean(KEY_WAVE, snap.waveActive)
            .apply()
        return snap
    }

    fun readSnapshot(context: Context): WidgetSnapshot {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WidgetSnapshot(
            title = p.getString(KEY_TITLE, "").orEmpty(),
            artist = p.getString(KEY_ARTIST, "").orEmpty(),
            art = p.getString(KEY_ART, "").orEmpty(),
            playing = p.getBoolean(KEY_PLAYING, false),
            liked = p.getBoolean(KEY_LIKED, false),
            waveActive = p.getBoolean(KEY_WAVE, false)
        )
    }

    fun updateAll(context: Context, now: Now, liked: Boolean, waveActive: Boolean) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val playerIds = manager.getAppWidgetIds(ComponentName(context, RegaliaPlayerWidget::class.java))
        val auraIds = manager.getAppWidgetIds(ComponentName(context, RegaliaAuraWidget::class.java))
        if (playerIds.isEmpty() && auraIds.isEmpty()) return

        val snap = saveSnapshot(context, now, liked, waveActive)
        val cached = if (snap.art.isNotBlank() && snap.art == cachedArtUrl) cachedArtBitmap else null
        pushViews(context, manager, playerIds, auraIds, snap, cached)

        if (snap.art.isNotBlank() && snap.art != cachedArtUrl) {
            val targetUrl = snap.art
            scope.launch {
                val bmp = runCatching {
                    val result = context.imageLoader.execute(
                        ImageRequest.Builder(context)
                            .data(targetUrl)
                            .size(160)
                            .allowHardware(false)
                            .build()
                    )
                    result.drawable?.toBitmap(160, 160)?.let { roundCorners(it, 28f) }
                }.getOrNull()
                if (bmp != null) {
                    cachedArtUrl = targetUrl
                    cachedArtBitmap = bmp
                    val curPlayerIds = manager.getAppWidgetIds(ComponentName(context, RegaliaPlayerWidget::class.java))
                    val curAuraIds = manager.getAppWidgetIds(ComponentName(context, RegaliaAuraWidget::class.java))
                    if (curPlayerIds.isNotEmpty() || curAuraIds.isNotEmpty()) {
                        pushViews(context, manager, curPlayerIds, curAuraIds, readSnapshot(context), bmp)
                    }
                }
            }
        }
    }

    fun pushFromPrefs(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val playerIds = manager.getAppWidgetIds(ComponentName(context, RegaliaPlayerWidget::class.java))
        val auraIds = manager.getAppWidgetIds(ComponentName(context, RegaliaAuraWidget::class.java))
        if (playerIds.isEmpty() && auraIds.isEmpty()) return
        val snap = readSnapshot(context)
        val cached = if (snap.art.isNotBlank() && snap.art == cachedArtUrl) cachedArtBitmap else null
        pushViews(context, manager, playerIds, auraIds, snap, cached)
    }

    private fun pushViews(
        context: Context,
        manager: AppWidgetManager,
        playerIds: IntArray,
        auraIds: IntArray,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap?
    ) {
        for (id in playerIds) {
            val options = manager.getAppWidgetOptions(id)
            val views = buildPlayerViews(context, options, snap, coverBitmap)
            manager.updateAppWidget(id, views)
        }
        for (id in auraIds) {
            val views = buildAuraViews(context, snap)
            manager.updateAppWidget(id, views)
        }
    }

    internal fun buildPlayerViews(
        context: Context,
        options: Bundle?,
        snap: WidgetSnapshot,
        coverBitmap: Bitmap? = null
    ): RemoteViews {
        val minHeight = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64) ?: 64
        val layoutRes = if (minHeight >= 115) R.layout.widget_player_large else R.layout.widget_player_compact
        val views = RemoteViews(context.packageName, layoutRes)

        val titleText = snap.title.ifBlank { context.getString(R.string.widget_empty_title) }
        val artistText = snap.artist.ifBlank { context.getString(R.string.widget_empty_sub) }
        views.setTextViewText(R.id.widget_title, titleText)
        views.setTextViewText(R.id.widget_artist, artistText)

        if (coverBitmap != null && !coverBitmap.isRecycled) {
            views.setImageViewBitmap(R.id.widget_cover, coverBitmap)
        } else {
            views.setImageViewResource(R.id.widget_cover, R.drawable.ic_regalia_small)
        }

        views.setImageViewResource(
            R.id.widget_play,
            if (snap.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
        views.setImageViewResource(
            R.id.widget_like,
            if (snap.liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart
        )

        val openPlayer = activityIntent(context, requestCode = 100, expandPlayer = true, startWave = false)
        views.setOnClickPendingIntent(R.id.widget_cover, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_meta, openPlayer)
        views.setOnClickPendingIntent(R.id.widget_play, broadcastIntent(context, 101, WIDGET_ACTION_TOGGLE))
        views.setOnClickPendingIntent(R.id.widget_next, broadcastIntent(context, 102, WIDGET_ACTION_NEXT))
        views.setOnClickPendingIntent(R.id.widget_prev, broadcastIntent(context, 103, WIDGET_ACTION_PREV))
        views.setOnClickPendingIntent(R.id.widget_like, broadcastIntent(context, 104, WIDGET_ACTION_LIKE))
        if (layoutRes == R.layout.widget_player_large) {
            views.setOnClickPendingIntent(R.id.widget_aura_shortcut, broadcastIntent(context, 105, WIDGET_ACTION_START_AURA))
        }
        return views
    }

    internal fun buildAuraViews(
        context: Context,
        snap: WidgetSnapshot
    ): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_aura_tile)
        val sub = if (snap.waveActive && snap.title.isNotBlank()) {
            snap.title
        } else {
            context.getString(R.string.widget_aura_start)
        }
        views.setTextViewText(R.id.widget_aura_sub, sub)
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

    private fun broadcastIntent(context: Context, requestCode: Int, action: String): PendingIntent {
        val intent = Intent(context, WidgetActionReceiver::class.java).apply { this.action = action }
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
        expandPlayer: Boolean,
        startWave: Boolean
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (expandPlayer) putExtra(EXTRA_EXPAND_PLAYER, true)
            if (startWave) putExtra(EXTRA_START_WAVE, true)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun roundCorners(source: Bitmap, radius: Float): Bitmap {
        val size = minOf(source.width, source.height).coerceAtLeast(1)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), radius, radius, paint)
        return out
    }
}

class RegaliaPlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val snap = RegaliaWidgetUpdater.readSnapshot(context)
        for (id in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, RegaliaWidgetUpdater.buildPlayerViews(context, options, snap))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val snap = RegaliaWidgetUpdater.readSnapshot(context)
        appWidgetManager.updateAppWidget(appWidgetId, RegaliaWidgetUpdater.buildPlayerViews(context, newOptions, snap))
    }
}

class RegaliaAuraWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val snap = RegaliaWidgetUpdater.readSnapshot(context)
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, RegaliaWidgetUpdater.buildAuraViews(context, snap))
        }
    }
}

@AndroidEntryPoint
class WidgetActionReceiver : BroadcastReceiver() {
    @Inject lateinit var playback: Playback
    @Inject lateinit var library: LibraryStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            WIDGET_ACTION_TOGGLE -> {
                if (playback.now.value.track != null) {
                    playback.toggle()
                } else {
                    launchApp(context, startWave = true)
                }
            }
            WIDGET_ACTION_NEXT -> playback.next()
            WIDGET_ACTION_PREV -> playback.previous()
            WIDGET_ACTION_LIKE -> {
                val track = playback.now.value.track ?: return
                val pending = goAsync()
                scope.launch {
                    try {
                        library.like(track)
                        RegaliaWidgetUpdater.pushFromPrefs(context)
                    } finally {
                        pending.finish()
                    }
                }
            }
            WIDGET_ACTION_START_AURA -> {
                launchApp(context, startWave = true)
            }
        }
    }

    private fun launchApp(context: Context, startWave: Boolean) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (startWave) putExtra(EXTRA_START_WAVE, true)
        }
        runCatching { context.startActivity(intent) }
    }
}
