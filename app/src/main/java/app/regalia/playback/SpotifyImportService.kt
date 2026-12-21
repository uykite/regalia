package app.regalia.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.regalia.MainActivity
import app.regalia.R
import app.regalia.data.SpotifyImportManager
import app.regalia.domain.ImportPhase
import app.regalia.domain.SpotifyImportState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SpotifyImportService : Service() {
    @Inject lateinit var manager: SpotifyImportManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null
    private var lastUpdateAt = 0L
    private var lastPhase: ImportPhase? = null

    private val notificationManager by lazy {
        getSystemService(NotificationManager::class.java)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.spotify_import_title),
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            manager.stop()
            stopServiceNow()
            return START_NOT_STICKY
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(manager.state.value), type)

        if (!manager.state.value.active) {
            stopServiceNow()
            return START_NOT_STICKY
        }

        if (collectorJob?.isActive != true) {
            collectorJob = scope.launch {
                manager.state.collect { state ->
                    if (!state.active) {
                        stopServiceNow()
                        return@collect
                    }
                    val now = System.currentTimeMillis()
                    if (lastPhase != state.phase || now - lastUpdateAt >= 500L) {
                        lastPhase = state.phase
                        lastUpdateAt = now
                        notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(state: SpotifyImportState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SpotifyImportService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = when (state.phase) {
            ImportPhase.FETCHING -> if (state.currentLabel.isNotBlank()) {
                getString(R.string.spotify_fetching) + " · " + state.currentLabel
            } else getString(R.string.spotify_fetching)
            ImportPhase.MATCHING -> if (state.currentLabel.isNotBlank()) {
                "${state.processed} / ${state.total} · ${state.currentLabel}"
            } else getString(R.string.spotify_matching, state.processed, state.total)
            else -> getString(R.string.spotify_import_title)
        }
        val indeterminate = state.phase == ImportPhase.FETCHING || state.total <= 0

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_regalia_small)
            .setContentTitle(getString(R.string.spotify_import_title))
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(state.total.coerceAtLeast(1), state.processed.coerceAtMost(state.total.coerceAtLeast(1)), indeterminate)
            .addAction(0, getString(R.string.stop), stopIntent)
            .build()
    }

    private fun stopServiceNow() {
        collectorJob?.cancel()
        collectorJob = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "spotify_import"
        private const val NOTIFICATION_ID = 705
        const val ACTION_STOP = "app.regalia.action.STOP_SPOTIFY_IMPORT"

        fun start(context: Context) {
            val intent = Intent(context, SpotifyImportService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
