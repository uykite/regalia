package app.regalia.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import app.regalia.data.LibraryStore
import app.regalia.domain.TrackMood
import app.regalia.playback.Playback
import app.regalia.playback.PlayerService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class WidgetActionReceiver : BroadcastReceiver() {
    @Inject lateinit var playback: Playback
    @Inject lateinit var library: LibraryStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onReceive(context: Context, intent: Intent) {
        val service = playback.service
        when (intent.action) {
            WIDGET_ACTION_TOGGLE -> {
                if (service != null && playback.now.value.track != null) {
                    playback.toggle()
                } else {
                    startServiceCommand(context, SERVICE_ACTION_WIDGET_RESUME_OR_AURA)
                }
            }
            WIDGET_ACTION_NEXT -> {
                if (service != null) playback.next()
                else startServiceCommand(context, SERVICE_ACTION_WIDGET_RESUME_OR_AURA)
            }
            WIDGET_ACTION_PREV -> {
                if (service != null) playback.previous()
                else startServiceCommand(context, SERVICE_ACTION_WIDGET_RESUME_OR_AURA)
            }
            WIDGET_ACTION_SHUFFLE -> playback.shuffle()
            WIDGET_ACTION_REPEAT -> playback.repeat()
            WIDGET_ACTION_JUMP_QUEUE -> {
                val idx = intent.getIntExtra(EXTRA_QUEUE_INDEX, -1)
                if (service != null && idx >= 0) {
                    playback.jump(idx)
                }
            }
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
                val moodId = intent.getStringExtra(EXTRA_MOOD)
                val mood = moodId?.let { TrackMood.fromId(it) }
                if (service != null) {
                    service.startAuraFromWidget(mood)
                } else {
                    startServiceCommand(context, SERVICE_ACTION_WIDGET_START_AURA) {
                        if (moodId != null) putExtra(EXTRA_MOOD, moodId)
                    }
                }
            }
            WIDGET_ACTION_PLAY_SHELF_ITEM -> {
                val src = intent.getStringExtra(EXTRA_SHELF_SOURCE).orEmpty()
                val kind = intent.getStringExtra(EXTRA_SHELF_KIND).orEmpty()
                val payload = intent.getStringExtra(EXTRA_SHELF_PAYLOAD).orEmpty()
                if (service != null) {
                    service.playShelfFromWidget(ShelfSource.fromId(src), kind, payload)
                } else {
                    startServiceCommand(context, SERVICE_ACTION_WIDGET_PLAY_SHELF) {
                        putExtra(EXTRA_SHELF_SOURCE, src)
                        putExtra(EXTRA_SHELF_KIND, kind)
                        putExtra(EXTRA_SHELF_PAYLOAD, payload)
                    }
                }
            }
            WIDGET_ACTION_PLAY_SHELF_ALL -> {
                val src = intent.getStringExtra(EXTRA_SHELF_SOURCE).orEmpty()
                if (service != null) {
                    service.playShelfFromWidget(ShelfSource.fromId(src), "all", "")
                } else {
                    startServiceCommand(context, SERVICE_ACTION_WIDGET_PLAY_SHELF) {
                        putExtra(EXTRA_SHELF_SOURCE, src)
                        putExtra(EXTRA_SHELF_KIND, "all")
                        putExtra(EXTRA_SHELF_PAYLOAD, "")
                    }
                }
            }
        }
    }

    private fun startServiceCommand(
        context: Context,
        action: String,
        configure: (Intent.() -> Unit)? = null
    ) {
        val intent = Intent(context, PlayerService::class.java).apply {
            this.action = action
            configure?.invoke(this)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }
}
