@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.regalia.MainActivity
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.*
import app.regalia.widget.RegaliaWidgetUpdater
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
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
data class LoopRange(val startMs: Long? = null, val endMs: Long? = null) {
    val active: Boolean get() = startMs != null && endMs != null && endMs - startMs >= 500L
}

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
    val loop = MutableStateFlow(LoopRange())
    val audioLevels = MutableStateFlow(AudioLevels.ZERO)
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
    fun setLoopA(ms: Long? = null) {
        val a = (ms ?: position.value.elapsed).coerceAtLeast(0L)
        val cur = loop.value
        val nextEnd = cur.endMs?.takeIf { it >= a + 500L }
        loop.value = LoopRange(startMs = a, endMs = nextEnd)
        service?.cancelCrossfade()
    }
    fun setLoopB(ms: Long? = null) {
        val b = (ms ?: position.value.elapsed).coerceAtLeast(0L)
        val cur = loop.value
        val a = cur.startMs ?: 0L
        when {
            b >= a + 500L -> {
                loop.value = LoopRange(startMs = a, endMs = b)
                service?.cancelCrossfade()
            }
            a - b >= 500L -> {
                loop.value = LoopRange(startMs = b, endMs = a)
                service?.cancelCrossfade()
            }
        }
    }
    fun clearLoop() { loop.value = LoopRange() }
    fun play(tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        queueGeneration++
        service?.cancelCrossfade()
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
        service?.cancelCrossfade()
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
        service?.cancelCrossfade()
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
        service?.cancelCrossfade()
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
                service?.cancelCrossfade()
                val song = p.currentMediaItem?.song
                if (song != null && service != null) service?.reload(song, p.currentPosition, manual = true)
                else { p.prepare(); p.play() }
            }
            p.playbackState == Player.STATE_ENDED -> {
                service?.cancelCrossfade()
                p.seekToDefaultPosition()
                p.play()
            }
            service != null -> service?.softToggle()
            p.playWhenReady -> p.pause()
            else -> p.play()
        }
    }
    fun previous() { service?.cancelCrossfade(); player?.seekToPrevious() }
    fun next() { service?.cancelCrossfade(); player?.seekToNextMediaItem() }
    fun seek(ms: Long) {
        service?.cancelCrossfade()
        player?.run {
            val rate=currentMediaItem?.queueTag?.recording?.speed ?: 1f
            seekTo((ms.coerceAtLeast(0)*rate.toDouble()).toLong())
        }
    }
    fun jump(i: Int) {
        service?.cancelCrossfade()
        player?.run { if (i in 0 until mediaItemCount) { seekToDefaultPosition(i); prepare(); play() } }
    }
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
class PlayerService : MediaLibraryService(), Player.Listener {
    @Inject lateinit var playback: Playback
    @Inject lateinit var audio: AudioStore
    @Inject lateinit var library: LibraryStore
    @Inject lateinit var catalog: Catalog
    @Inject lateinit var settings: Settings
    @Inject lateinit var localAudio: LocalAudioStore
    @Inject lateinit var analyzer: TrackAnalyzer
    internal lateinit var player: ExoPlayer
    internal lateinit var session: MediaLibrarySession
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val telemetryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val acousticAccumulator = AcousticAccumulator()
    private var trackedSong: Track? = null
    private var activePlayMs = 0L
    private var lastTickRealtimeMs = 0L
    private var lastElapsedMs = 0L
    private var maxElapsedMs = 0L
    private var trackedDurMs = 0L
    private var rewindCount = 0
    private var trackedFromAura = false
    private var finalizedCurrent = false
    private var lastPositiveTrack: Pair<Track, Long>? = null
    private var prefs = Prefs()
    private var latestLib = Library()
    private val autoSearchCache = linkedMapOf<String, List<MediaItem>>()
    private val autoSearchTracks = linkedMapOf<String, Track>()
    private var deadline: Long? = null
    private var atEnd = false
    private var played = false
    private var error: Int? = null
    private var radioJob: Job? = null
    private var radioSeed: String? = null
    private var consecutiveWaveSkips = 0
    private var lastTrackId: String? = null
    private var rampJob: Job? = null
    private lateinit var primaryDsp: RegaliaAudioProcessor
    private val fadeDsp = RegaliaAudioProcessor()
    private var fadeDeck: ExoPlayer? = null
    private var fadeTargetIndex: Int = C.INDEX_UNSET
    private var fadeTargetId: String? = null
    private var fadeActive: Boolean = false
    private val effects = Effects()
    private val current get() = player.currentMediaItem?.song
    internal fun resetWaveSkipCount() { consecutiveWaveSkips = 0 }

    private fun buildDspRenderersFactory(processor: RegaliaAudioProcessor) =
        object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
        }

    private fun ensureFadeDeck(): ExoPlayer {
        fadeDeck?.let { return it }
        val deck = ExoPlayer.Builder(this, buildDspRenderersFactory(fadeDsp), ResolvingFactory(this, audio))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                750, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build())
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        deck.trackSelectionParameters = deck.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        deck.volume = 0f
        fadeDeck = deck
        return deck
    }

    internal fun cancelCrossfade() {
        val hadFade = fadeActive || fadeTargetIndex != C.INDEX_UNSET || fadeTargetId != null
        fadeActive = false
        fadeTargetIndex = C.INDEX_UNSET
        fadeTargetId = null
        fadeDeck?.let { deck ->
            deck.pause()
            deck.clearMediaItems()
            deck.volume = 0f
        }
        if (hadFade && deadline == null && !atEnd && rampJob?.isActive != true && ::player.isInitialized) {
            player.volume = 1f
        }
    }

    internal fun softToggle() {
        rampJob?.cancel()
        if (player.playWhenReady) {
            if (fadeActive) cancelCrossfade()
            val startVol = player.volume.coerceIn(0f, 1f)
            rampJob = scope.launch {
                val steps = 7
                for (i in 1..steps) {
                    val frac = 1f - i.toFloat() / steps
                    player.volume = (startVol * frac).coerceIn(0f, 1f)
                    delay(20)
                }
                player.pause()
                if (deadline == null && !atEnd) player.volume = 1f
            }
        } else {
            val targetVol = if (deadline == null && !atEnd) 1f else player.volume.coerceIn(0.05f, 1f)
            player.volume = 0.05f
            player.play()
            rampJob = scope.launch {
                val steps = 7
                for (i in 1..steps) {
                    val frac = i.toFloat() / steps
                    if (!player.playWhenReady) break
                    player.volume = (0.05f + (targetVol - 0.05f) * frac).coerceIn(0f, 1f)
                    delay(20)
                }
                if (deadline == null && !atEnd && !fadeActive) player.volume = 1f
            }
        }
    }

    private fun buildLikeButton(liked: Boolean): CommandButton =
        CommandButton.Builder(
            if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED
        )
            .setDisplayName(getString(if (liked) R.string.unlike else R.string.like))
            .setSessionCommand(SessionCommand(AutoIds.CMD_TOGGLE_LIKE, Bundle.EMPTY))
            .build()

    private fun refreshSessionCustomLayout() {
        if (!::session.isInitialized) return
        val curId = current?.id
        val liked = curId != null && latestLib.likes.any { it.id == curId }
        session.setCustomLayout(ImmutableList.of(buildLikeButton(liked)))
    }

    private fun pushWidgets() {
        val cur = playback.now.value
        val curId = cur.track?.id
        val liked = curId != null && latestLib.likes.any { it.id == curId }
        RegaliaWidgetUpdater.updateAll(this, cur, liked, playback.waveActive.value)
    }

    private suspend fun buildAutoAuraQueue(mood: TrackMood?): List<Track> = supervisorScope {
        val lib = library.library.first()
        val fb = library.waveFeedback.first()
        val sigs = library.listeningSignals.first()
        val edges = library.coListenEdges.first()
        val feats = library.features.first()
        val local = localAudio.tracks.value
        if (!audio.online()) {
            val saved = lib.downloads.mapNotNull(lib.byId::get) + local
            return@supervisorScope saved.distinctBy(Track::id).shuffled().take(25)
        }
        val config = WaveConfig(mood = mood)
        val recentPlayedAt = lib.rows.asSequence()
            .filter { it.lastPlay > 0L }
            .associate { canonicalTrackKey(it.track) to it.lastPlay }
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = lib.likes,
            recent = lib.recent,
            frequent = lib.frequent,
            feedback = fb,
            features = feats,
            recentPlayedAt = recentPlayedAt,
            signals = sigs,
            coListen = edges,
            trackLookup = lib.byId
        )
        val seeds = SmartWaveEngine.selectSeeds(
            likes = lib.likes,
            recent = lib.recent,
            frequent = lib.frequent,
            feedback = fb,
            config = config,
            features = feats,
            count = 4,
            signals = sigs,
            vibe = profile.vibe
        )
        val candidates = mutableListOf<WaveCandidate>()
        val seedJobs = seeds.mapIndexed { idx, (seed, weight) ->
            async {
                runCatching { catalog.relatedHybrid(seed, dualSource = idx == 0) }.getOrDefault(emptyList())
                    .map { WaveCandidate(track = it, seedTrack = seed, seedWeight = weight) }
            }
        }
        val moodJob = mood?.let { m ->
            val topGenre = profile.genreAffinity.entries.maxByOrNull { it.value }?.key.orEmpty()
            async {
                runCatching { catalog.moodTracks(m, topGenre, profile.vibe?.topDisplayArtistsNow.orEmpty()) }
                    .getOrDefault(emptyList())
                    .map { WaveCandidate(track = it, seedWeight = 1.6, fromMoodQuery = true) }
            }
        }
        seedJobs.forEach { candidates += it.await() }
        moodJob?.let { candidates += it.await() }
        if (lib.likes.isNotEmpty()) {
            candidates += lib.likes.take(20).map { WaveCandidate(track = it, seedWeight = 1.1) }
        }
        if (candidates.size < 8) {
            runCatching { catalog.charts("all-music") }.getOrNull()?.let { charts ->
                candidates += charts.map { WaveCandidate(track = it, seedWeight = 0.8) }
            }
        }
        val picks = SmartWaveEngine.rankAndSample(
            candidates = candidates,
            profile = profile,
            config = config,
            features = feats,
            alreadyPlayedKeys = emptySet(),
            count = 25
        ).map { it.track }
        picks.ifEmpty { (lib.likes + local).distinctBy(Track::id).take(25) }
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(AutoIds.CMD_TOGGLE_LIKE, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .setCustomLayout(ImmutableList.of(buildLikeButton(false)))
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == AutoIds.CMD_TOGGLE_LIKE) {
                val song = current ?: return Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_INVALID_STATE))
                scope.launch {
                    library.like(song)
                    refreshSessionCustomLayout()
                    pushWidgets()
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(AutoLibrary.rootItem(this@PlayerService), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = AutoLibrary.childrenFor(this@PlayerService, parentId, latestLib, localAudio.tracks.value)
            val from = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(all.size)
            val to = (from + pageSize.coerceAtLeast(1)).coerceAtMost(all.size)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, to)), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val resolved = AutoLibrary.resolvePlayable(mediaId, latestLib, localAudio.tracks.value, autoSearchTracks)
            val track = resolved?.tracks?.getOrNull(resolved.startIndex)
            return if (track != null) {
                Futures.immediateFuture(LibraryResult.ofItem(AutoLibrary.playableItem(mediaId, track), null))
            } else {
                Futures.immediateFuture(LibraryResult.ofError(SessionResult.RESULT_ERROR_BAD_VALUE))
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val first = mediaItems.firstOrNull()
                ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            val id = first.mediaId
            if (id == AutoIds.AURA_START || id.startsWith(AutoIds.AURA_MOOD_PREFIX)) {
                val mood = if (id.startsWith(AutoIds.AURA_MOOD_PREFIX)) {
                    runCatching { TrackMood.valueOf(id.removePrefix(AutoIds.AURA_MOOD_PREFIX)) }.getOrNull()
                } else null
                val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                scope.launch {
                    val queue = buildAutoAuraQueue(mood)
                    if (queue.isNotEmpty()) {
                        playback.waveActive.value = true
                        future.set(MediaSession.MediaItemsWithStartPosition(queue.map { it.item() }, 0, 0L))
                    } else {
                        future.set(MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L))
                    }
                }
                return future
            }
            val resolved = AutoLibrary.resolvePlayable(id, latestLib, localAudio.tracks.value, autoSearchTracks)
            if (resolved != null) {
                playback.waveActive.value = false
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        resolved.tracks.map { it.item() },
                        resolved.startIndex,
                        0L
                    )
                )
            }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val q = query.trim()
            if (q.isEmpty()) {
                return Futures.immediateFuture(LibraryResult.ofVoid(params))
            }
            scope.launch {
                val ql = q.lowercase()
                val localMatches = (latestLib.likes + localAudio.tracks.value + latestLib.recent)
                    .distinctBy(Track::id)
                    .filter { it.title.lowercase().contains(ql) || it.artist.lowercase().contains(ql) }
                    .take(10)
                val onlineMatches = if (audio.online()) {
                    runCatching { catalog.search(q, Source.SC, Kind.TRACK).mapNotNull(Hit::track) }
                        .getOrDefault(emptyList())
                        .take(12)
                } else emptyList()
                val combined = (localMatches + onlineMatches).distinctBy(Track::id).take(20)
                combined.forEach { autoSearchTracks[it.id] = it }
                val items = combined.map { AutoLibrary.playableItem("${AutoIds.PLAY_PREFIX}search:${it.id}", it) }
                autoSearchCache[q] = items
                session.notifySearchResultChanged(browser, q, items.size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val list = autoSearchCache[query.trim()].orEmpty()
            val from = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(list.size)
            val to = (from + pageSize.coerceAtLeast(1)).coerceAtMost(list.size)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(list.subList(from, to)), params)
            )
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val resumePool = (latestLib.recent.ifEmpty { latestLib.likes }.ifEmpty { localAudio.tracks.value }).take(20)
            return if (resumePool.isNotEmpty()) {
                Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(resumePool.map { it.item() }, 0, 0L)
                )
            } else {
                super.onPlaybackResumption(mediaSession, controller)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_regalia_small)
        })
        primaryDsp = RegaliaAudioProcessor { levels ->
            playback.audioLevels.value = levels
            if (trackedSong != null && levels.rms > 0.01f) {
                acousticAccumulator.push(
                    rms = levels.rms,
                    bass = levels.bass,
                    mid = levels.mid,
                    treble = levels.treble,
                    bands = levels.bands,
                    frameMs = SystemClock.elapsedRealtime()
                )
            }
        }
        player = ExoPlayer.Builder(this, buildDspRenderersFactory(primaryDsp), ResolvingFactory(this, audio))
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
        session = MediaLibrarySession.Builder(this, player, libraryCallback)
            .setSessionActivity(intent)
            .build()
        playback.service = this
        playback.connected()
        scope.launch {
            library.library.collect {
                latestLib = it
                refreshSessionCustomLayout()
                pushWidgets()
            }
        }
        scope.launch {
            settings.prefs.collect {
                prefs = it
                primaryDsp.reverbWet = it.tone.reverb
                primaryDsp.normalizeEnabled = it.tone.normalize
                fadeDsp.reverbWet = it.tone.reverb
                fadeDsp.normalizeEnabled = it.tone.normalize
                if (!it.radio) { radioJob?.cancel(); radioSeed = null }
                if (it.crossfadeSec <= 0) cancelCrossfade()
                applyRecordingRate(player.currentMediaItem)
                fadeDeck?.let { deck -> applyPlaybackRate(deck, deck.currentMediaItem) }
                applyFx()
            }
        }
        scope.launch {
            while (isActive) {
                tick()
                val fast = playback.loop.value.active || fadeActive
                delay(when {
                    fast -> 60
                    player.playWhenReady || deadline != null -> 250
                    else -> 650
                })
            }
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session
    override fun onAudioSessionIdChanged(audioSessionId: Int) { applyFx() }
    private fun applyFx() { playback.fxLimited.value = !effects.apply(player.audioSessionId,prefs.tone) }
    private fun finalizeTrackedSong(naturalEnd: Boolean) {
        val song = trackedSong ?: return
        if (finalizedCurrent) return
        finalizedCurrent = true
        val listened = activePlayMs
        val dur = trackedDurMs.takeIf { it > 0L } ?: song.duration
        val maxPos = maxElapsedMs
        val rewinds = rewindCount
        val fromAura = trackedFromAura
        val acoustic = acousticAccumulator.snapshot()
        acousticAccumulator.reset()
        val nowMs = System.currentTimeMillis()
        val ratio = when {
            dur > 0L -> (maxOf(listened, maxPos).toFloat() / dur.toFloat()).coerceIn(0f, 3f)
            else -> 0f
        }
        val signalType = when {
            rewinds > 0 && listened >= 18_000L -> SignalType.REPLAY
            naturalEnd || (dur > 0L && listened >= dur * 0.72) || ratio >= 0.72f || listened >= 95_000L -> SignalType.COMPLETE
            listened >= 42_000L || (dur > 0L && ratio >= 0.38f) -> SignalType.PARTIAL_LISTEN
            listened in 1_200L..14_999L && dur > 40_000L && !naturalEnd -> SignalType.QUICK_SKIP
            listened >= 15_000L && ratio < 0.38f && !naturalEnd -> SignalType.MID_SKIP
            else -> null
        }
        val prevPositive = lastPositiveTrack
        if (signalType == SignalType.COMPLETE || signalType == SignalType.REPLAY) {
            lastPositiveTrack = song to nowMs
        }
        if (acoustic != null || signalType != null) {
            telemetryScope.launch {
                if (acoustic != null) {
                    runCatching { library.mergeAcousticFeatures(song, acoustic) }
                }
                if (signalType != null) {
                    runCatching {
                        library.recordSignal(
                            track = song,
                            type = signalType,
                            listenRatio = ratio,
                            listenedMs = listened,
                            fromAura = fromAura,
                            nowMs = nowMs
                        )
                    }
                    if ((signalType == SignalType.COMPLETE || signalType == SignalType.REPLAY) &&
                        prevPositive != null && (nowMs - prevPositive.second) <= 30 * 60_000L
                    ) {
                        val delta = if (signalType == SignalType.REPLAY) 1.5f else 1.0f
                        runCatching { library.recordCoListen(prevPositive.first, song, delta, nowMs) }
                    }
                }
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val naturalEnd = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
        finalizeTrackedSong(naturalEnd = naturalEnd)
        played = false
        val newId = mediaItem?.mediaId
        if (newId != lastTrackId) {
            playback.loop.value = LoopRange()
            lastTrackId = newId
        }
        trackedSong = mediaItem?.song
        activePlayMs = 0L
        lastTickRealtimeMs = 0L
        lastElapsedMs = 0L
        maxElapsedMs = 0L
        trackedDurMs = mediaItem?.song?.duration ?: 0L
        rewindCount = 0
        trackedFromAura = playback.waveActive.value
        finalizedCurrent = false
        acousticAccumulator.reset()
        applyRecordingRate(mediaItem)
        error = null
        radioJob?.cancel()
        radioSeed = null
        if (atEnd && reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) timer(0)
    }
    // Compose verified varispeed upload correction with user Speed/Pitch vibe settings.
    // Timestamps/seek remain scaled strictly by recordingSpeed so track duration stays accurate.
    private fun applyPlaybackRate(target: ExoPlayer, item: MediaItem?) {
        val recordingSpeed = item?.queueTag?.recording?.speed?.takeIf { it in .85f..1.16f } ?: 1f
        val userSpeed = prefs.tone.speed.coerceIn(0.5f, 2.0f)
        val userPitch = prefs.tone.pitch.coerceIn(0.5f, 2.0f)
        val effectiveSpeed = (recordingSpeed * userSpeed).coerceIn(0.4f, 2.5f)
        val effectivePitch = (recordingSpeed * userPitch).coerceIn(0.4f, 2.5f)
        val params = if (kotlin.math.abs(effectiveSpeed - 1f) < 0.001f &&
            kotlin.math.abs(effectivePitch - 1f) < 0.001f
        ) PlaybackParameters.DEFAULT else PlaybackParameters(effectiveSpeed, effectivePitch)
        if (target.playbackParameters != params) target.playbackParameters = params
    }
    private fun applyRecordingRate(item: MediaItem?) {
        applyPlaybackRate(player, item)
    }
    internal fun applyTone(tone: Tone) {
        prefs = prefs.copy(tone = tone)
        if (::primaryDsp.isInitialized) {
            primaryDsp.reverbWet = tone.reverb
            primaryDsp.normalizeEnabled = tone.normalize
        }
        fadeDsp.reverbWet = tone.reverb
        fadeDsp.normalizeEnabled = tone.normalize
        applyRecordingRate(player.currentMediaItem)
        fadeDeck?.let { deck -> applyPlaybackRate(deck, deck.currentMediaItem) }
        applyFx()
    }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (atEnd && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) timer(0)
    }
    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_BUFFERING) error = null
        if (state == Player.STATE_ENDED) {
            finalizeTrackedSong(naturalEnd = true)
            if (atEnd) { player.pause(); timer(0) }
        }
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
        refreshSessionCustomLayout()
        pushWidgets()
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
        if (!player.isPlaying) {
            playback.audioLevels.value = AudioLevels.ZERO
        }
        if (song == null) return
        val activeLoop = playback.loop.value
        if (activeLoop.active && player.isPlaying && elapsed >= activeLoop.endMs!!) {
            playback.seek(activeLoop.startMs!!)
            return
        }
        if (trackedSong?.id != song.id) {
            trackedSong = song
            activePlayMs = 0L
            lastTickRealtimeMs = 0L
            lastElapsedMs = elapsed
            maxElapsedMs = elapsed
            trackedDurMs = duration
            rewindCount = 0
            trackedFromAura = playback.waveActive.value
            finalizedCurrent = false
            acousticAccumulator.reset()
        }
        val nowRt = SystemClock.elapsedRealtime()
        if (player.isPlaying) {
            if (lastTickRealtimeMs > 0L) {
                val delta = nowRt - lastTickRealtimeMs
                if (delta in 1L..2500L) activePlayMs += delta
            }
            if (!activeLoop.active && lastElapsedMs - elapsed >= 12_000L && lastElapsedMs > 18_000L) {
                rewindCount++
            }
            if (elapsed > maxElapsedMs) maxElapsedMs = elapsed
            if (duration > 0L) trackedDurMs = duration
            lastElapsedMs = elapsed
            lastTickRealtimeMs = nowRt
        } else {
            lastTickRealtimeMs = 0L
        }
        // Only count as a real play after meaningful listening (not a 2.5s skip!)
        val minPlayMs = if (duration > 0L) minOf(25_000L, (duration * 0.45).toLong().coerceAtLeast(8_000L)) else 20_000L
        if (player.isPlaying && !played && activePlayMs >= minPlayMs) {
            played = true
            scope.launch { library.played(song) }
        }
        // Dual-deck equal-power crossfade
        val fadeSec = prefs.crossfadeSec
        val remainingMs = duration - elapsed
        val fadeMs = fadeSec * 1000L
        val timeline = player.currentTimeline
        val curIdx = player.currentMediaItemIndex
        val nextIdx = if (curIdx in 0 until timeline.windowCount && player.repeatMode != Player.REPEAT_MODE_ONE) {
            timeline.getNextWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
        } else C.INDEX_UNSET
        val eligible = fadeSec > 0 && !activeLoop.active && deadline == null && !atEnd &&
            player.isPlaying && player.playbackState == Player.STATE_READY &&
            duration > fadeMs + 4000L && nextIdx != C.INDEX_UNSET && nextIdx != curIdx
        if (eligible) {
            val nextSong = player.getMediaItemAt(nextIdx).song
            if (nextSong != null && remainingMs <= fadeMs + 5000L) {
                if (fadeTargetIndex != nextIdx || fadeTargetId != nextSong.id) {
                    val deck = ensureFadeDeck()
                    fadeActive = false
                    fadeTargetIndex = nextIdx
                    fadeTargetId = nextSong.id
                    deck.setMediaItem(nextSong.item())
                    deck.playWhenReady = false
                    deck.volume = 0f
                    applyPlaybackRate(deck, deck.currentMediaItem)
                    deck.prepare()
                }
                val deck = fadeDeck
                if (deck != null && remainingMs <= fadeMs && deck.playbackState == Player.STATE_READY) {
                    if (!fadeActive) {
                        fadeActive = true
                        applyPlaybackRate(deck, deck.currentMediaItem)
                        deck.play()
                    }
                    val progress = (1f - remainingMs.toFloat() / fadeMs).coerceIn(0f, 1f)
                    val (outGain, inGain) = crossfadeGains(progress)
                    if (rampJob?.isActive != true) player.volume = outGain
                    deck.volume = inGain
                    if (progress >= 0.98f || remainingMs <= 150L) {
                        val handoffPos = deck.currentPosition.coerceAtLeast(0L)
                        deck.pause()
                        deck.clearMediaItems()
                        deck.volume = 0f
                        fadeActive = false
                        fadeTargetIndex = C.INDEX_UNSET
                        fadeTargetId = null
                        player.seekTo(nextIdx, handoffPos)
                        player.volume = 1f
                        player.play()
                    }
                }
            } else if (fadeTargetIndex != C.INDEX_UNSET && remainingMs > fadeMs + 6000L) {
                cancelCrossfade()
            }
        } else if (fadeActive || (fadeTargetIndex != C.INDEX_UNSET && !player.playWhenReady)) {
            cancelCrossfade()
        }
        if (prefs.radio && !song.local && !playback.waveActive.value && !atEnd && player.playWhenReady && player.repeatMode == Player.REPEAT_MODE_OFF &&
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
        finalizeTrackedSong(naturalEnd = false)
        playback.service = null
        rampJob?.cancel()
        cancelCrossfade()
        fadeDeck?.release()
        fadeDeck = null
        scope.cancel()
        effects.close()
        player.removeListener(this)
        session.release()
        player.release()
        playback.waveActive.value = false
        playback.audioLevels.value = AudioLevels.ZERO
        playback.loop.value = LoopRange()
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
