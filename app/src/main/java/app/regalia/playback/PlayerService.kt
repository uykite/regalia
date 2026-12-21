@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.regalia.MainActivity
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

data class Now(val queue: List<Track> = emptyList(), val index: Int = 0, val playing: Boolean = false,
               val buffering: Boolean = false, val shuffle: Boolean = false, val repeat: Int = 0,
               val alternate: Boolean = false, val error: Int? = null,
               val nextIndices: List<Int> = ((index+1) until queue.size).toList(),
               val recording: Track? = null, val matchedSpeed: Float = 1f, val acoustic: Boolean = false) {
    val upcoming get() = nextIndices.mapNotNull(queue::getOrNull)
    val track get() = queue.getOrNull(index)
}
data class Position(val elapsed: Long = 0, val duration: Long = 0, val remaining: Long? = null,
                    val endOfTrack: Boolean = false)

// A late continuation can arrive after Media3 has already stopped at the end of the last item.
internal fun Player.appendContinuation(items: List<MediaItem>) {
    if (items.isEmpty()) return
    val resumeAt = if (playbackState == Player.STATE_ENDED && playWhenReady) mediaItemCount else C.INDEX_UNSET
    addMediaItems(items)
    if (resumeAt != C.INDEX_UNSET) {
        seekToDefaultPosition(resumeAt)
        prepare()
    }
}

@Singleton
class Playback @Inject constructor() {
    val now = MutableStateFlow(Now())
    val position = MutableStateFlow(Position())
    val fxLimited = MutableStateFlow(false)
    val waveActive = MutableStateFlow(false)
    val alerts = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val skippedWaveTracks = MutableSharedFlow<Track>(extraBufferCapacity = 8)
    internal var service: PlayerService? = null
    private val player get() = service?.player
    private var waiting: (() -> Unit)? = null
    internal var queueGeneration = 0L
        private set
    internal fun connected() { waiting?.invoke(); waiting = null }
    fun play(tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        queueGeneration++
        service?.resetWaveSkipCount()
        waveActive.value = false
        val p = player ?: run { waiting = { play(tracks,index) }; return }
        p.setMediaItems(tracks.map { it.item() },index,0)
        p.prepare()
        p.play()
    }
    fun playWave(tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        queueGeneration++
        service?.resetWaveSkipCount()
        waveActive.value = true
        val p = player ?: run { waiting = { playWave(tracks,index) }; return }
        p.setMediaItems(tracks.map { it.item() },index,0)
        p.prepare()
        p.play()
    }
    internal fun stopWave() {
        if (!waveActive.value) return
        queueGeneration++
        waiting = null
        waveActive.value = false
        player?.run {
            pause()
            clearMediaItems()
        }
    }
    fun replaceUpcoming(tracks: List<Track>) {
        val p = player ?: return
        val start = (p.currentMediaItemIndex + 1).coerceAtLeast(0)
        if (start < p.mediaItemCount) {
            p.removeMediaItems(start, p.mediaItemCount)
        }
        p.appendContinuation(tracks.map { it.item() })
    }
    fun append(tracks: List<Track>) {
        val p = player ?: return
        p.appendContinuation(tracks.map { it.item() })
    }
    fun chooseVersion(original: Track, recording: Track) {
        val p=player
        if (p==null || p.mediaItemCount==0) { play(listOf(recording)); return }
        queueGeneration++
        val replace=p.currentMediaItem?.mediaId==original.id
        val slot=p.currentMediaItemIndex + if(replace) 0 else 1
        if (replace) p.replaceMediaItem(slot,recording.item()) else p.addMediaItem(slot,recording.item())
        p.seekToDefaultPosition(slot)
        p.prepare()
        p.play()
    }
    fun toggle() {
        val p = player ?: return
        when {
            p.playerError != null -> {
                val song = p.currentMediaItem?.song
                if (song != null && service != null) service?.reload(song, p.currentPosition, manual = true)
                else { p.prepare(); p.play() }
            }
            p.playbackState == Player.STATE_ENDED -> { p.seekToDefaultPosition(); p.play() }
            p.playWhenReady -> p.pause()
            else -> p.play()
        }
    }
    fun previous() { player?.seekToPrevious() }
    fun next() { player?.seekToNextMediaItem() }
    fun seek(ms: Long) { player?.run {
        val rate=currentMediaItem?.queueTag?.recording?.speed ?: 1f
        seekTo((ms.coerceAtLeast(0)*rate.toDouble()).toLong())
    } }
    fun jump(i: Int) { player?.run { if (i in 0 until mediaItemCount) { seekToDefaultPosition(i); prepare(); play() } } }
    fun shuffle() { player?.run { shuffleModeEnabled = !shuffleModeEnabled } }
    fun repeat() { player?.run { repeatMode = when (repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    } } }
    fun add(track: Track, next: Boolean) {
        val p = player
        if (p == null || p.mediaItemCount == 0) play(listOf(track))
        else p.addMediaItem(if (next) p.currentMediaItemIndex + 1 else p.mediaItemCount,track.item())
    }
    fun move(a: Int,b: Int) { player?.run {
        if (a in 0 until mediaItemCount && b in 0 until mediaItemCount) moveMediaItem(a,b)
    } }
    fun remove(i: Int) { player?.run { if (i in 0 until mediaItemCount) removeMediaItem(i) } }
    fun sleep(minutes: Int) { service?.timer(minutes) }
}

@AndroidEntryPoint
class PlayerService : MediaSessionService(), Player.Listener {
    @Inject lateinit var playback: Playback
    @Inject lateinit var audio: AudioStore
    @Inject lateinit var library: LibraryStore
    @Inject lateinit var catalog: Catalog
    @Inject lateinit var settings: Settings
    internal lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var prefs = Prefs()
    private var deadline: Long? = null
    private var atEnd = false
    private var played = false
    private var error: Int? = null
    private var radioJob: Job? = null
    private var radioSeed: String? = null
    private var consecutiveWaveSkips = 0
    private val effects = Effects()
    private val current get() = player.currentMediaItem?.song
    internal fun resetWaveSkipCount() { consecutiveWaveSkips = 0 }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_regalia_small)
        })
        player = ExoPlayer.Builder(this,ResolvingFactory(audio))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                750, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build())
            .setAudioAttributes(AudioAttributes.DEFAULT,true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK).build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.addListener(this)
        val intent = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this,player).setSessionActivity(intent).build()
        playback.service = this
        playback.connected()
        scope.launch {
            settings.prefs.collect {
                prefs = it
                if (!it.radio) { radioJob?.cancel(); radioSeed = null }
                applyFx()
            }
        }
        scope.launch {
            while (isActive) {
                tick()
                delay(if (player.playWhenReady || deadline != null) 250 else 650)
            }
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onAudioSessionIdChanged(audioSessionId: Int) { applyFx() }
    private fun applyFx() { playback.fxLimited.value = !effects.apply(player.audioSessionId,prefs.tone) }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        played = false
        applyRecordingRate(mediaItem)
        error = null
        radioJob?.cancel()
        radioSeed = null
        if (atEnd && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) timer(0)
    }
    // A verified, varispeed upload needs both pitch and tempo restored. The next queue item
    // always resets to its own rate, even during automatic transitions and repeat.
    private fun applyRecordingRate(item: MediaItem?) {
        val speed=item?.queueTag?.recording?.speed?.takeIf { it in .85f..1.16f } ?: 1f
        val params=if(speed==1f) PlaybackParameters.DEFAULT else PlaybackParameters(speed,speed)
        if(player.playbackParameters!=params) player.playbackParameters=params
    }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (atEnd && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) timer(0)
    }
    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_BUFFERING) error = null
        if (state == Player.STATE_ENDED && atEnd) { player.pause(); timer(0) }
        val song = current ?: return
        if (state != Player.STATE_READY) return
        consecutiveWaveSkips = 0
        applyRecordingRate(player.currentMediaItem)
        if (song.sc && isPreview("",false,player.duration,song.duration) && player.currentMediaItem?.queueTag?.recovery != true) {
            audio.useAlternate(song.id)
            reload(song,0L)
            return
        }
        publish()
    }
    internal fun reload(song: Track, position: Long, manual: Boolean = false) {
        val index = player.currentMediaItemIndex
        val tag = player.currentMediaItem?.queueTag
        val failedUrl = tag?.streamUrl
        val failedClient = tag?.streamClient
        val allFailed = if (manual) listOfNotNull(failedUrl)
        else (tag?.failedUrls.orEmpty() + listOfNotNull(failedUrl)).distinct()
        val allFailedClients = if (manual) listOfNotNull(failedClient)
        else (tag?.failedClients.orEmpty() + listOfNotNull(failedClient)).distinct()
        val nextAttempts = if (manual) 1 else (tag?.attempts ?: 0) + 1
        player.replaceMediaItem(
            index,
            song.item(
                recovery = true, failedUrl = failedUrl, attempts = nextAttempts,
                failedUrls = allFailed, failedClients = allFailedClients
            )
        )
        player.seekTo(index, position)
        player.prepare()
        if (manual) player.play()
    }
    override fun onPlayerError(failure: PlaybackException) {
        val tag = player.currentMediaItem?.queueTag ?: return
        val song = tag.song
        if (tag.canRecover(failure.errorCode) && audio.online()) {
            reload(song,player.currentPosition)
        } else {
            if (!song.sc && tag.streamUrl != null) {
                scope.launch(Dispatchers.IO) { runCatching { library.dao.forget(song.id) } }
            }
            if (playback.waveActive.value && audio.online() && player.hasNextMediaItem() && consecutiveWaveSkips < 4) {
                consecutiveWaveSkips++
                scope.launch(Dispatchers.IO) { runCatching { library.dao.forget(song.id) } }
                runCatching { android.util.Log.w("Regalia", "Wave auto-skip id=${song.id} code=${failure.errorCode} skips=$consecutiveWaveSkips") }
                error = null
                playback.skippedWaveTracks.tryEmit(song)
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
                publish()
                return
            }
            runCatching { android.util.Log.w("Regalia", "Player error code=${failure.errorCode}") }
            val causes = generateSequence<Throwable>(failure) { it.cause }.take(12).toList()
            val ytAccess = causes.filterIsInstance<YoutubeAccessException>().firstOrNull()
            val missing = causes.any { it is NoRecordingException }
            error = when {
                !audio.online() -> R.string.offline
                ytAccess?.botCheck == true -> R.string.yt_bot_error
                ytAccess?.ageRestricted == true -> R.string.yt_age_error
                song.preview || missing -> R.string.alternate_error
                else -> R.string.play_error
            }
            playback.alerts.tryEmit(error!!)
        }
    }
    override fun onEvents(player: Player, events: Player.Events) {
        publish()
        tick()
    }
    private fun publish() {
        val list = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).song }
        if (list.isEmpty()) playback.waveActive.value = false
        val timeline=player.currentTimeline
        val next=buildList {
            var i=player.currentMediaItemIndex
            if (i in 0 until timeline.windowCount) {
                repeat(minOf(timeline.windowCount-1,3)) {
                    i=timeline.getNextWindowIndex(i,Player.REPEAT_MODE_OFF,player.shuffleModeEnabled)
                    if (i==C.INDEX_UNSET) return@buildList
                    add(i)
                }
            }
        }
        val recording=player.currentMediaItem?.queueTag?.recording
        playback.now.value = Now(list,player.currentMediaItemIndex,player.playWhenReady &&
            player.playbackState !in listOf(Player.STATE_IDLE,Player.STATE_ENDED),
            player.playbackState == Player.STATE_BUFFERING, player.shuffleModeEnabled,player.repeatMode,recording!=null,error,next,
            recording?.track,recording?.speed ?: 1f,recording?.acoustic==true)
    }
    internal fun timer(minutes: Int) {
        deadline = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else null
        atEnd = minutes == -1
        player.pauseAtEndOfMediaItems = atEnd
        player.volume = 1f
        tick()
    }
    private fun tick() {
        val song = current
        val speed=player.currentMediaItem?.queueTag?.recording?.speed?.toDouble() ?: 1.0
        val elapsed = (player.currentPosition.coerceAtLeast(0)/speed).toLong()
        val duration = player.duration.takeIf { it > 0 }?.let { (it/speed).toLong() } ?: song?.duration ?: 0
        val left = if (atEnd && duration > 0) duration - elapsed else deadline?.minus(SystemClock.elapsedRealtime())
        if (left != null) {
            if (left <= 0) {
                deadline = null
                atEnd = false
                player.pause()
                player.pauseAtEndOfMediaItems = false
                player.volume = 1f
            } else player.volume = (left / 9000f).coerceIn(.01f,1f)
        }
        playback.position.value = Position(elapsed,duration,left?.takeIf { it > 0 },atEnd)
        if (song == null) return
        if (player.isPlaying && !played && elapsed >= minOf(2500L,duration / 2)) {
            played = true
            scope.launch { library.played(song) }
        }
        if (prefs.radio && !playback.waveActive.value && !atEnd && player.playWhenReady && player.repeatMode == Player.REPEAT_MODE_OFF &&
            !player.hasNextMediaItem() && radioSeed != song.id && (player.playbackState == Player.STATE_ENDED ||
                (player.isPlaying && duration > 0 && duration - elapsed < 20_000)) && audio.online()) {
            radioSeed = song.id
            val generation = playback.queueGeneration
            radioJob = scope.launch {
                val result = try { catalog.related(song) } catch (_: Exception) { return@launch }
                ensureActive()
                if (!prefs.radio || generation != playback.queueGeneration || playback.waveActive.value ||
                    current?.id != song.id || player.hasNextMediaItem() || atEnd || !audio.online()) return@launch
                val seen = playback.now.value.queue.map { it.id }.toSet()
                val items = result.filter { it.id !in seen }.take(12).map { it.item() }
                player.appendContinuation(items)
            }
        }
    }
    override fun onDestroy() {
        playback.service = null
        scope.cancel()
        effects.close()
        player.removeListener(this)
        session.release()
        player.release()
        playback.waveActive.value = false
        playback.now.value = Now()
        playback.position.value = Position()
        super.onDestroy()
    }
}

internal fun QueueTag.canRecover(code: Int): Boolean {
    val ytStream = streamUrl?.let { webHost(it, "googlevideo.com") } == true
    val maxAttempts = if (song.sc && !ytStream) 2 else MAX_YT_RECOVERIES
    val allowed = attempts < maxAttempts
    if (!allowed) return false
    return when (code) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> true
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> attempts == 0 || streamUrl != null
        else -> false
    }
}

private class Effects {
    private var session = -1
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    fun apply(id: Int, tone: Tone): Boolean {
        if (id <= 0 || !tone.enabled) { close(); return true }
        if (id != session) {
            close()
            session = id
            eq = runCatching { Equalizer(0,id) }.getOrNull()
            bass = runCatching { BassBoost(0,id) }.getOrNull()
        }
        val eqOk = runCatching {
            val e = checkNotNull(eq)
            val bounds = e.bandLevelRange
            val centers = listOf(60,230,910,3600,14000)
            repeat(e.numberOfBands.toInt()) { n ->
                val hz = e.getCenterFreq(n.toShort()) / 1000.0
                val i = centers.indices.minBy { kotlin.math.abs(kotlin.math.ln(hz / centers[it])) }
                e.setBandLevel(n.toShort(),(tone.levels[i] * 100).coerceIn(bounds[0].toInt(),bounds[1].toInt()).toShort())
            }
            e.enabled = true
        }.isSuccess
        val bassOk = runCatching {
            val b = checkNotNull(bass)
            if (b.strengthSupported) b.setStrength(tone.bass.toShort())
            b.enabled = tone.bass > 0
        }.isSuccess
        return eqOk && (bassOk || tone.bass == 0)
    }
    fun close() {
        runCatching { eq?.release() }; runCatching { bass?.release() }
        eq = null; bass = null; session = -1
    }
}
