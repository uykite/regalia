@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.os.Bundle
import android.os.PowerManager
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
import app.regalia.widget.EXTRA_MOOD
import app.regalia.widget.EXTRA_SHELF_KIND
import app.regalia.widget.EXTRA_SHELF_PAYLOAD
import app.regalia.widget.EXTRA_SHELF_SOURCE
import app.regalia.widget.RegaliaWidgetUpdater
import app.regalia.widget.SERVICE_ACTION_WIDGET_PLAY_SHELF
import app.regalia.widget.SERVICE_ACTION_WIDGET_RESUME_OR_AURA
import app.regalia.widget.SERVICE_ACTION_WIDGET_START_AURA
import app.regalia.widget.ShelfSource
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

data class StreamQualityInfo(
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val lossless: Boolean = false,
    val upgradedFromSc: Boolean = false
) {
    val isHq: Boolean
        get() = lossless ||
            (codec.equals("OPUS", true) && bitrateKbps >= 120) ||
            (codec.equals("AAC", true) && bitrateKbps >= 190) ||
            bitrateKbps >= 220

    fun formatBadge(): String {
        if (codec.isBlank()) return ""
        val parts = mutableListOf(codec)
        if (lossless && sampleRateHz >= 44_100) {
            parts += "${sampleRateHz / 1000}kHz"
        } else if (bitrateKbps > 0) {
            parts += "${bitrateKbps}k"
        }
        return parts.joinToString(" ")
    }
}

@Singleton
class Playback @Inject constructor() {
    val now = MutableStateFlow(Now())
    val position = MutableStateFlow(Position())
    val loop = MutableStateFlow(LoopRange())
    val audioLevels = MutableStateFlow(AudioLevels.ZERO)
    val streamQuality = MutableStateFlow(StreamQualityInfo())
    val fxLimited = MutableStateFlow(false)
    val waveActive = MutableStateFlow(false)
    val djActive = MutableStateFlow(false)
    val djAutoMixOverride = MutableStateFlow(true)
    val sleepRemaining = MutableStateFlow<Long?>(null)
    val smartMixState = MutableStateFlow(SmartMixState())
    val activeLyrics = MutableStateFlow<Pair<String, Lyrics>?>(null)
    val uiActive = MutableStateFlow(false)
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
        djActive.value = false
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
        djActive.value = false
        val p = player ?: run { waiting = { playWave(tracks,index) }; return }
        p.setMediaItems(tracks.map { it.item() },index,0)
        p.prepare()
        p.play()
    }
    fun playDj(tracks: List<Track>, index: Int = 0) {
        if (index !in tracks.indices) return
        queueGeneration++
        service?.cancelCrossfade()
        service?.resetWaveSkipCount()
        waveActive.value = false
        djActive.value = true
        val p = player ?: run { waiting = { playDj(tracks,index) }; return }
        p.setMediaItems(tracks.map { it.item() },index,0)
        p.prepare()
        p.play()
    }
    fun switchDjQueue(tracks: List<Track>, index: Int = 0, smoothMs: Long = 320L) {
        if (index !in tracks.indices) return
        queueGeneration++
        service?.resetWaveSkipCount()
        waveActive.value = false
        djActive.value = true
        val svc = service
        if (svc != null) {
            svc.pivotDjQueue(tracks, index, smoothMs)
        } else {
            waiting = { playDj(tracks, index) }
        }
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
    fun updateDjUpcoming(tracks: List<Track>): Boolean = service?.updateDjUpcomingTracks(tracks) ?: false
    fun mixNow(): Boolean = service?.triggerMixNow() ?: false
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
    fun previous() {
        val svc = service
        if (svc != null) svc.smartSkip(forward = false) else player?.seekToPrevious()
    }
    fun next() {
        val svc = service
        if (svc != null) svc.smartSkip(forward = true) else player?.seekToNextMediaItem()
    }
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
    @Inject lateinit var mixAnalyzer: MixAudioAnalyzer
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
    private var latestFeatures: Map<String, TrackFeatures> = emptyMap()
    private var latestMixProfiles: Map<String, TrackMixProfile> = emptyMap()
    private var latestEvents: List<PlayEvent> = emptyList()
    private var latestDislikedIds: Set<String> = emptySet()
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
    private var mixJob: Job? = null
    private var skipJob: Job? = null
    private var tempoGlideJob: Job? = null
    private var mixAnalyzeJob: Job? = null
    private var standbyReleaseJob: Job? = null
    private val tickWakeup = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    @Volatile private var inMixApproachWindow = false
    private var widgetPushJob: Job? = null
    private var widgetStatsJob: Job? = null
    private var lastWidgetKey: String? = null
    private var lastCustomLayoutKey: Pair<String?, Boolean>? = null
    private var currentActiveMoodId: String = ""
    private var lastWidgetProgressPushRt = 0L
    private var silenceStartRt = 0L
    private lateinit var primaryDsp: RegaliaAudioProcessor
    private lateinit var standbyDsp: RegaliaAudioProcessor
    private var standbyDeck: ExoPlayer? = null
    private var fadeTargetIndex: Int = C.INDEX_UNSET
    private var fadeTargetId: String? = null
    private var fadePlan: SmartMixPlan? = null
    private var fadeActive: Boolean = false
    private var deckTempoRatio: Float = 1f
    private var standbyTempoRatio: Float = 1f
    private var lastAnalyzedPairKey: String? = null
    private var lastTransitionStyle: TransitionStyle? = null
    private var powerManager: PowerManager? = null
    private val effects = Effects()
    private val current get() = player.currentMediaItem?.song
    internal fun resetWaveSkipCount() { consecutiveWaveSkips = 0 }

    private fun createDspProcessor(): RegaliaAudioProcessor {
        lateinit var ref: RegaliaAudioProcessor
        ref = RegaliaAudioProcessor { levels ->
            if (::primaryDsp.isInitialized && ref === primaryDsp) {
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
        }
        return ref
    }

    private fun buildDspRenderersFactory(processor: RegaliaAudioProcessor) =
        object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(true)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
        }

    private fun wakeTick() {
        tickWakeup.trySend(Unit)
    }

    private fun scheduleStandbyRelease() {
        standbyReleaseJob?.cancel()
        standbyReleaseJob = scope.launch {
            delay(30_000L)
            if (!fadeActive && fadeTargetIndex == C.INDEX_UNSET) {
                standbyDeck?.release()
                standbyDeck = null
            }
        }
    }

    private fun updateMeteringState(
        elapsedMs: Long = if (::player.isInitialized) player.currentPosition.coerceAtLeast(0L) else 0L,
        durationMs: Long = if (::player.isInitialized) player.duration.coerceAtLeast(0L) else 0L
    ) {
        if (!::primaryDsp.isInitialized) return
        val screenOn = powerManager?.isInteractive != false
        val powerSave = powerManager?.isPowerSaveMode == true
        val isPlaying = ::player.isInitialized && player.isPlaying
        val song = if (::player.isInitialized) current else null
        val djSession = playback.djActive.value && playback.djAutoMixOverride.value
        val mode = when {
            djSession && (prefs.crossfadeMode == CrossfadeMode.OFF || prefs.crossfadeMode == CrossfadeMode.MANUAL) -> CrossfadeMode.SMART
            else -> prefs.crossfadeMode
        }
        val remainingMs = if (durationMs > 0L) durationMs - elapsedMs else Long.MAX_VALUE
        val visualizerVisible = screenOn && playback.uiActive.value && playback.audioLevels.subscriptionCount.value > 0
        val needSilenceTail = isPlaying && song != null && mode != CrossfadeMode.OFF && mode != CrossfadeMode.MANUAL &&
            remainingMs in 1_000L..17_000L
        val needAcousticSample = isPlaying && !powerSave && song != null && activePlayMs in 20_000L..34_000L &&
            (latestFeatures[song.id]?.acousticSamples ?: 0) < 1
        val enable = isPlaying && (visualizerVisible || needSilenceTail || needAcousticSample)
        primaryDsp.meteringEnabled = enable
        if (::standbyDsp.isInitialized) standbyDsp.meteringEnabled = false
        if (!enable && playback.audioLevels.value !== AudioLevels.ZERO) {
            playback.audioLevels.value = AudioLevels.ZERO
        }
    }

    private fun ensureStandbyDeck(): ExoPlayer {
        standbyReleaseJob?.cancel()
        standbyDeck?.let { return it }
        standbyDsp.meteringEnabled = false
        val deck = ExoPlayer.Builder(this, buildDspRenderersFactory(standbyDsp), ResolvingFactory(this, audio))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                750, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build())
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        deck.trackSelectionParameters = deck.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        deck.volume = 0f
        standbyDeck = deck
        return deck
    }

    private fun resetMixDsp(dsp: RegaliaAudioProcessor) {
        dsp.mixHighPassHz = 0f
        dsp.mixLowPassHz = 0f
        dsp.mixFilterQ = 0.70710677f
        dsp.mixMidScoopDb = 0f
        dsp.mixEchoWet = 0f
        dsp.mixReverbBoost = 0f
        dsp.mixGain = 1f
    }

    private fun applyToneToDsp(dsp: RegaliaAudioProcessor, tone: Tone) {
        dsp.eqEnabled = tone.enabled
        dsp.eqLevelsDb = tone.levels.toIntArray()
        dsp.bassBoostStrength = if (tone.enabled) (tone.bass / 1000f).coerceIn(0f, 1f) else 0f
        dsp.clarityStrength = tone.clarity.coerceIn(0f, 1f)
        dsp.reverbWet = tone.reverb
        dsp.normalizeEnabled = tone.normalize
    }

    internal fun cancelCrossfade() {
        mixJob?.cancel()
        mixJob = null
        skipJob?.cancel()
        skipJob = null
        val hadFade = fadeActive || fadeTargetIndex != C.INDEX_UNSET || fadeTargetId != null ||
            playback.smartMixState.value.active || playback.smartMixState.value.armed
        fadeActive = false
        fadeTargetIndex = C.INDEX_UNSET
        fadeTargetId = null
        fadePlan = null
        standbyTempoRatio = 1f
        silenceStartRt = 0L
        if (::primaryDsp.isInitialized) {
            primaryDsp.mixHighPassHz = 0f
            primaryDsp.mixLowPassHz = 0f
            primaryDsp.mixFilterQ = 0.70710677f
            primaryDsp.mixMidScoopDb = 0f
            primaryDsp.mixEchoWet = 0f
            primaryDsp.mixReverbBoost = 0f
        }
        if (::standbyDsp.isInitialized) resetMixDsp(standbyDsp)
        standbyDeck?.let { deck ->
            deck.pause()
            deck.clearMediaItems()
            deck.volume = 0f
        }
        playback.smartMixState.value = SmartMixState()
        if (hadFade && deadline == null && !atEnd && rampJob?.isActive != true && ::player.isInitialized) {
            player.volume = 1f
            applyRecordingRate(player.currentMediaItem)
        }
        inMixApproachWindow = false
        scheduleStandbyRelease()
        wakeTick()
    }

    internal fun updateDjUpcomingTracks(tracks: List<Track>): Boolean {
        if (!::player.isInitialized || !playback.djActive.value) return false
        if (fadeActive || playback.smartMixState.value.active || playback.smartMixState.value.armed) return false
        val start = (player.currentMediaItemIndex + 1).coerceAtLeast(0)
        val oldNextId = if (start < player.mediaItemCount) player.getMediaItemAt(start).mediaId else null
        val newNextId = tracks.firstOrNull()?.id
        if (oldNextId != newNextId && fadeTargetIndex != C.INDEX_UNSET) {
            cancelCrossfade()
        }
        if (start < player.mediaItemCount) {
            player.removeMediaItems(start, player.mediaItemCount)
        }
        if (tracks.isNotEmpty()) {
            player.appendContinuation(tracks.map { it.item() })
        }
        publish()
        return true
    }

    internal fun triggerMixNow(): Boolean {
        if (!::player.isInitialized || !player.isPlaying || fadeActive) return false
        val fromSong = current ?: return false
        val timeline = player.currentTimeline
        val curIdx = player.currentMediaItemIndex
        val nextIdx = if (curIdx in 0 until timeline.windowCount && player.repeatMode != Player.REPEAT_MODE_ONE) {
            timeline.getNextWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
        } else C.INDEX_UNSET
        if (nextIdx == C.INDEX_UNSET || nextIdx == curIdx) return false
        val nextSong = player.getMediaItemAt(nextIdx).song ?: return false

        val duration = player.duration.coerceAtLeast(0L)
        val elapsed = player.currentPosition.coerceAtLeast(0L)
        val remainingMs = if (duration > 0L) (duration - elapsed).coerceAtLeast(1_500L) else 15_000L

        val curProf = latestMixProfiles[fromSong.id] ?: mixAnalyzer.peek(fromSong.id)
        val nextProf = latestMixProfiles[nextSong.id] ?: mixAnalyzer.peek(nextSong.id)
        val curBars = curProf?.outroEnvelope.orEmpty()
        val nextBars = nextProf?.introEnvelope.orEmpty()

        val rawPlan = SmartMixEngine.planTransition(
            mode = CrossfadeMode.SMART,
            manualSec = prefs.crossfadeSec,
            gaplessAlbums = false,
            current = fromSong,
            next = nextSong,
            currentFeatures = latestFeatures[fromSong.id],
            nextFeatures = latestFeatures[nextSong.id],
            currentDurationMs = maxOf(duration, 20_000L),
            nextDurationMs = nextSong.duration,
            currentBars = curBars,
            nextBars = nextBars,
            shuffleEnabled = player.shuffleModeEnabled,
            currentIndex = curIdx,
            nextIndex = nextIdx,
            currentProfile = curProf,
            nextProfile = nextProf,
            djSession = true
        )
        val safeFade = (if (rawPlan.shouldMix) rawPlan.fadeMs else 3_500L)
            .coerceIn(1_200L, (remainingMs - 400L).coerceIn(1_200L, 6_500L))
        val plan = if (rawPlan.shouldMix) {
            rawPlan.copy(fadeMs = safeFade, outroTriggerRemainingMs = safeFade)
        } else {
            SmartMixPlan(
                shouldMix = true,
                fadeMs = safeFade,
                outroTriggerRemainingMs = safeFade,
                introSkipMs = nextProf?.cueInMs?.coerceIn(0L, 10_000L) ?: 0L,
                curve = MixCurve.DJ_CURVE,
                bassSwap = true,
                reason = "mix_now_fallback",
                style = TransitionStyle.BEATMATCH_BASS_SWAP,
                fromBpm = curProf?.bpm?.toInt() ?: (latestFeatures[fromSong.id]?.bpm ?: 0),
                toBpm = nextProf?.bpm?.toInt() ?: (latestFeatures[nextSong.id]?.bpm ?: 0),
                fromCamelot = curProf?.camelot.orEmpty(),
                toCamelot = nextProf?.camelot.orEmpty()
            )
        }

        skipJob?.cancel()
        val alreadyReady = standbyDeck != null &&
            fadeTargetIndex == nextIdx &&
            fadeTargetId == nextSong.id &&
            standbyDeck?.playbackState == Player.STATE_READY

        if (!alreadyReady) {
            val deck = ensureStandbyDeck()
            fadeActive = false
            fadeTargetIndex = nextIdx
            fadeTargetId = nextSong.id
            fadePlan = plan
            standbyTempoRatio = plan.tempoRatioIn
            val allItems = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
            deck.setMediaItems(allItems, nextIdx, plan.introSkipMs)
            deck.shuffleModeEnabled = player.shuffleModeEnabled
            deck.repeatMode = player.repeatMode
            deck.playWhenReady = false
            deck.volume = 0f
            resetMixDsp(standbyDsp)
            standbyDsp.mixGain = plan.inGainTrim.coerceIn(0.55f, 1.80f)
            applyPlaybackRate(deck, deck.currentMediaItem, plan.tempoRatioIn)
            deck.prepare()
        } else {
            fadePlan = plan
            standbyTempoRatio = plan.tempoRatioIn
        }

        playback.smartMixState.value = SmartMixState(
            active = false,
            armed = true,
            mode = CrossfadeMode.SMART,
            progress = 0f,
            fromTitle = fromSong.title,
            toTitle = nextSong.title,
            bassSwap = plan.bassSwap,
            style = plan.style,
            fromBpm = plan.fromBpm,
            toBpm = plan.toBpm,
            fromCamelot = plan.fromCamelot,
            toCamelot = plan.toCamelot,
            beatMatched = plan.beatMatched
        )

        skipJob = scope.launch {
            val deck = standbyDeck
            if (deck == null) {
                smartSkip(forward = true)
                return@launch
            }
            var waited = 0L
            while (isActive && deck.playbackState != Player.STATE_READY && waited < 2_200L) {
                delay(25L)
                waited += 25L
            }
            if (!isActive || fadeActive || !player.isPlaying) return@launch
            if (deck.playbackState == Player.STATE_READY) {
                // Snap lightly to next outgoing beat (wait at most 600ms) for a tight manual drop
                if (plan.outBeatPeriodMs in 250.0..1200.0 && curProf?.hasRealAudio == true && curProf.bpmConfidence >= 0.28f) {
                    val curPos = player.currentPosition.coerceAtLeast(0L)
                    val offset = ((curPos - plan.beatPhaseOutMs) % plan.outBeatPeriodMs).let {
                        if (it < 0.0) it + plan.outBeatPeriodMs else it
                    }
                    val toNextBeat = (plan.outBeatPeriodMs - offset).toLong()
                    if (toNextBeat in 20L..600L) {
                        delay(toNextBeat)
                    }
                }
                if (isActive && !fadeActive && player.isPlaying && deck.playbackState == Player.STATE_READY) {
                    startMixEnvelope(fromSong, nextSong, plan)
                }
            } else {
                smartSkip(forward = true)
            }
            skipJob = null
        }
        return true
    }

    internal fun pivotDjQueue(tracks: List<Track>, index: Int, smoothMs: Long) {
        cancelCrossfade()
        tempoGlideJob?.cancel()
        deckTempoRatio = 1f
        if (::primaryDsp.isInitialized) resetMixDsp(primaryDsp)
        val fromSong = current
        val nextSong = tracks.getOrNull(index)
        if (!player.isPlaying || smoothMs <= 0L || fromSong == null || nextSong == null) {
            player.setMediaItems(tracks.map { it.item() }, index, 0L)
            player.prepare()
            player.play()
            publish()
            return
        }

        // Smooth live dual-deck Echo Washout pivot when AutoMix is active
        if (playback.djAutoMixOverride.value && smoothMs >= 300L) {
            val curProf = latestMixProfiles[fromSong.id] ?: mixAnalyzer.peek(fromSong.id)
            val nextProf = latestMixProfiles[nextSong.id] ?: mixAnalyzer.peek(nextSong.id)
            val pivotPlan = SmartMixEngine.planQuickPivotTransition(
                currentProfile = curProf,
                nextProfile = nextProf,
                currentFeatures = latestFeatures[fromSong.id],
                nextFeatures = latestFeatures[nextSong.id],
                nextDurationMs = nextSong.duration
            )
            val deck = ensureStandbyDeck()
            fadeActive = false
            fadeTargetIndex = index
            fadeTargetId = nextSong.id
            fadePlan = pivotPlan
            standbyTempoRatio = 1f
            deck.setMediaItems(tracks.map { it.item() }, index, pivotPlan.introSkipMs)
            deck.shuffleModeEnabled = false
            deck.repeatMode = player.repeatMode
            deck.playWhenReady = false
            deck.volume = 0f
            resetMixDsp(standbyDsp)
            standbyDsp.mixGain = pivotPlan.inGainTrim.coerceIn(0.55f, 1.80f)
            applyPlaybackRate(deck, deck.currentMediaItem, 1f)
            deck.prepare()

            playback.smartMixState.value = SmartMixState(
                active = false,
                armed = true,
                mode = CrossfadeMode.SMART,
                progress = 0f,
                fromTitle = fromSong.title,
                toTitle = nextSong.title,
                bassSwap = false,
                style = pivotPlan.style,
                fromBpm = pivotPlan.fromBpm,
                toBpm = pivotPlan.toBpm,
                fromCamelot = pivotPlan.fromCamelot,
                toCamelot = pivotPlan.toCamelot,
                beatMatched = false
            )

            skipJob = scope.launch {
                var waited = 0L
                while (isActive && deck.playbackState != Player.STATE_READY && waited < 1_200L) {
                    delay(25L)
                    waited += 25L
                }
                if (!isActive) return@launch
                if (deck.playbackState == Player.STATE_READY && player.isPlaying) {
                    startMixEnvelope(fromSong, nextSong, pivotPlan)
                    skipJob = null
                    return@launch
                }
                // Fallback if standby deck wasn't ready fast enough
                cancelCrossfade()
                val startVol = player.volume.coerceIn(0.1f, 1f)
                val outSteps = 3
                for (i in 1..outSteps) {
                    if (!isActive) return@launch
                    player.volume = (startVol * (1f - i.toFloat() / outSteps)).coerceIn(0f, 1f)
                    delay(16L)
                }
                player.setMediaItems(tracks.map { it.item() }, index, 0L)
                player.prepare()
                player.play()
                publish()
                val inSteps = (300L / 24L).toInt().coerceIn(4, 10)
                for (i in 1..inSteps) {
                    if (!isActive) return@launch
                    val target = if (deadline == null && !atEnd) 1f else startVol
                    player.volume = (target * (i.toFloat() / inSteps)).coerceIn(0f, 1f)
                    delay(20L)
                }
                if (deadline == null && !atEnd && !fadeActive) player.volume = 1f
                skipJob = null
            }
            return
        }

        val startVol = player.volume.coerceIn(0.1f, 1f)
        skipJob = scope.launch {
            // Fast non-sluggish fade-out (<= 64ms) when AutoMix is off
            val outSteps = 3
            for (i in 1..outSteps) {
                if (!isActive) return@launch
                player.volume = (startVol * (1f - i.toFloat() / outSteps)).coerceIn(0f, 1f)
                delay(16L)
            }
            player.setMediaItems(tracks.map { it.item() }, index, 0L)
            player.prepare()
            player.play()
            publish()
            val inSteps = (smoothMs / 24L).toInt().coerceIn(4, 10)
            for (i in 1..inSteps) {
                if (!isActive) return@launch
                val target = if (deadline == null && !atEnd) 1f else startVol
                player.volume = (target * (i.toFloat() / inSteps)).coerceIn(0f, 1f)
                delay(20L)
            }
            if (deadline == null && !atEnd && !fadeActive) player.volume = 1f
            skipJob = null
        }
    }

    private fun startMixEnvelope(
        fromSong: Track,
        toSong: Track,
        plan: SmartMixPlan
    ) {
        val deck = standbyDeck ?: return
        standbyReleaseJob?.cancel()
        mixJob?.cancel()
        fadeActive = true
        wakeTick()
        val safeFadeMs = plan.fadeMs.coerceAtLeast(180L)
        val startRt = SystemClock.elapsedRealtime()
        standbyTempoRatio = plan.tempoRatioIn.coerceIn(0.85f, 1.15f)
        standbyDsp.mixGain = plan.inGainTrim.coerceIn(0.55f, 1.80f)
        primaryDsp.mixEchoDelayMs = plan.echoDelayMs.coerceIn(120f, 950f)
        applyPlaybackRate(deck, deck.currentMediaItem, standbyTempoRatio)
        // Fine beat-phase alignment of the incoming deck start point right before launch
        if (plan.beatMatched && plan.outBeatPeriodMs in 250.0..1200.0 && plan.toBpm in 45..220) {
            val inBeatPeriodMs = 60_000.0 / plan.toBpm.toDouble()
            val alignedInMs = SmartMixEngine.computePhaseAlignedIntroStartMs(
                triggerElapsedMs = player.currentPosition.coerceAtLeast(0L),
                beatPhaseOutMs = plan.beatPhaseOutMs,
                outBeatPeriodMs = plan.outBeatPeriodMs,
                rawCueInMs = plan.introSkipMs,
                beatPhaseInMs = plan.beatPhaseInMs,
                inBeatPeriodMs = inBeatPeriodMs,
                tempoRatioIn = standbyTempoRatio,
                nextDurationMs = toSong.duration
            )
            val delta = kotlin.math.abs(alignedInMs - deck.currentPosition.coerceAtLeast(0L))
            if (delta in 16L..inBeatPeriodMs.toLong().coerceAtLeast(250L)) {
                runCatching { deck.seekTo(alignedInMs) }
            }
        }
        deck.volume = 0f
        deck.play()
        val activeMode = if (playback.djActive.value && playback.djAutoMixOverride.value &&
            (prefs.crossfadeMode == CrossfadeMode.OFF || prefs.crossfadeMode == CrossfadeMode.MANUAL)
        ) {
            CrossfadeMode.SMART
        } else prefs.crossfadeMode
        lastTransitionStyle = plan.style
        val baseRecSpeed = player.currentMediaItem?.queueTag?.recording?.speed?.takeIf { it in .85f..1.16f } ?: 1f
        val baseOutSpeed = (baseRecSpeed * prefs.tone.speed.coerceIn(0.5f, 2.0f) * deckTempoRatio).coerceIn(0.4f, 2.5f)
        val baseOutPitch = (baseRecSpeed * prefs.tone.pitch.coerceIn(0.5f, 2.0f)).coerceIn(0.4f, 2.5f)
        mixJob = scope.launch {
            try {
                while (isActive && fadeActive) {
                    val elapsedMix = SystemClock.elapsedRealtime() - startRt
                    val progress = (elapsedMix.toFloat() / safeFadeMs.toFloat()).coerceIn(0f, 1f)
                    val env = SmartMixEngine.sampleProEnvelope(progress, plan)
                    if (rampJob?.isActive != true) player.volume = env.outGain
                    deck.volume = env.inGain
                    primaryDsp.mixHighPassHz = env.outHighPassHz
                    primaryDsp.mixLowPassHz = env.outLowPassHz
                    primaryDsp.mixFilterQ = env.filterQ
                    primaryDsp.mixMidScoopDb = env.outMidScoopDb
                    primaryDsp.mixEchoWet = env.outEchoWet
                    primaryDsp.mixReverbBoost = env.outReverbBoost
                    standbyDsp.mixHighPassHz = env.inHighPassHz
                    standbyDsp.mixLowPassHz = 0f
                    standbyDsp.mixFilterQ = env.filterQ
                    standbyDsp.mixMidScoopDb = 0f
                    standbyDsp.mixEchoWet = 0f
                    standbyDsp.mixReverbBoost = 0f
                    if (plan.style == TransitionStyle.VINYL_BRAKE_DROP) {
                        val sp = (baseOutSpeed * env.outSpeedMultiplier).coerceIn(0.28f, 2.5f)
                        val pt = (baseOutPitch * env.outSpeedMultiplier).coerceIn(0.28f, 2.5f)
                        runCatching { player.playbackParameters = PlaybackParameters(sp, pt) }
                    }
                    playback.smartMixState.value = SmartMixState(
                        active = true,
                        armed = false,
                        mode = activeMode,
                        progress = progress,
                        fromTitle = fromSong.title,
                        toTitle = toSong.title,
                        bassSwap = plan.bassSwap,
                        style = plan.style,
                        fromBpm = plan.fromBpm,
                        toBpm = plan.toBpm,
                        fromCamelot = plan.fromCamelot,
                        toCamelot = plan.toCamelot,
                        beatMatched = plan.beatMatched
                    )
                    if (progress >= 1f) {
                        completeDeckSwap()
                        return@launch
                    }
                    delay(16L)
                }
            } finally {
                if (fadeActive) {
                    primaryDsp.mixHighPassHz = 0f
                    primaryDsp.mixLowPassHz = 0f
                    primaryDsp.mixFilterQ = 0.70710677f
                    primaryDsp.mixMidScoopDb = 0f
                    primaryDsp.mixEchoWet = 0f
                    primaryDsp.mixReverbBoost = 0f
                    standbyDsp.mixHighPassHz = 0f
                    standbyDsp.mixLowPassHz = 0f
                    standbyDsp.mixFilterQ = 0.70710677f
                }
            }
        }
    }

    private fun startTempoAndGainGlide(startRatio: Float, rampMs: Long, startGain: Float) {
        tempoGlideJob?.cancel()
        val needTempo = kotlin.math.abs(startRatio - 1f) > 0.004f
        val needGain = kotlin.math.abs(startGain - 1f) > 0.01f
        if (!needTempo && !needGain) {
            deckTempoRatio = 1f
            primaryDsp.mixGain = 1f
            return
        }
        val safeTempoMs = rampMs.coerceIn(1_200L, 5_000L)
        val safeGainMs = 3_800L
        val maxMs = maxOf(if (needTempo) safeTempoMs else 0L, if (needGain) safeGainMs else 0L)
        val startRt = SystemClock.elapsedRealtime()
        deckTempoRatio = startRatio
        tempoGlideJob = scope.launch {
            while (isActive) {
                val elapsed = SystemClock.elapsedRealtime() - startRt
                if (needTempo) {
                    val t = (elapsed.toFloat() / safeTempoMs).coerceIn(0f, 1f)
                    val s = t * t * (3f - 2f * t)
                    deckTempoRatio = startRatio + (1f - startRatio) * s
                    applyPlaybackRate(player, player.currentMediaItem, deckTempoRatio)
                }
                if (needGain) {
                    val g = (elapsed.toFloat() / safeGainMs).coerceIn(0f, 1f)
                    primaryDsp.mixGain = startGain + (1f - startGain) * g
                }
                if (elapsed >= maxMs) break
                delay(40L)
            }
            deckTempoRatio = 1f
            primaryDsp.mixGain = 1f
            applyRecordingRate(player.currentMediaItem)
            tempoGlideJob = null
        }
    }

    private fun completeDeckSwap() {
        val incoming = standbyDeck ?: return
        val outgoing = player
        val outgoingDsp = primaryDsp
        val incomingDsp = standbyDsp
        val finishedPlan = fadePlan

        finalizeTrackedSong(naturalEnd = true)

        outgoing.removeListener(this)
        outgoing.pause()
        outgoing.clearMediaItems()
        outgoing.volume = 0f
        resetMixDsp(outgoingDsp)

        incomingDsp.mixHighPassHz = 0f
        incomingDsp.mixLowPassHz = 0f
        incomingDsp.mixFilterQ = 0.70710677f
        incomingDsp.mixMidScoopDb = 0f
        incomingDsp.mixEchoWet = 0f
        incomingDsp.mixReverbBoost = 0f
        incoming.volume = 1f
        incoming.shuffleModeEnabled = outgoing.shuffleModeEnabled
        incoming.repeatMode = outgoing.repeatMode
        incoming.pauseAtEndOfMediaItems = atEnd
        incoming.addListener(this)

        player = incoming
        standbyDeck = outgoing
        primaryDsp = incomingDsp
        standbyDsp = outgoingDsp
        standbyDsp.meteringEnabled = false
        applyToneToDsp(primaryDsp, prefs.tone)
        applyToneToDsp(standbyDsp, prefs.tone)

        val carriedTempo = finishedPlan?.tempoRatioIn ?: standbyTempoRatio
        val carriedRampMs = finishedPlan?.tempoRampBackMs ?: 2_800L
        val carriedGain = finishedPlan?.inGainTrim ?: 1f

        fadeActive = false
        fadeTargetIndex = C.INDEX_UNSET
        fadeTargetId = null
        fadePlan = null
        standbyTempoRatio = 1f
        silenceStartRt = 0L
        mixJob = null

        val newItem = player.currentMediaItem
        lastTrackId = newItem?.mediaId
        trackedSong = newItem?.song
        activePlayMs = 0L
        lastTickRealtimeMs = 0L
        lastElapsedMs = 0L
        maxElapsedMs = 0L
        trackedDurMs = newItem?.song?.duration ?: 0L
        rewindCount = 0
        trackedFromAura = playback.waveActive.value
        finalizedCurrent = false
        played = false
        error = null
        radioJob?.cancel()
        radioSeed = null
        acousticAccumulator.reset()

        runCatching { session.setPlayer(player) }
        startTempoAndGainGlide(carriedTempo, carriedRampMs, carriedGain)
        applyFx()
        playback.smartMixState.value = SmartMixState()
        inMixApproachWindow = false
        scheduleStandbyRelease()
        updateMeteringState()
        wakeTick()
        publish()
    }

    internal fun smartSkip(forward: Boolean) {
        if (!::player.isInitialized) return
        val fromSong = current
        if (!prefs.smoothManualSkip || !player.isPlaying || fromSong == null) {
            cancelCrossfade()
            if (forward) player.seekToNextMediaItem() else player.seekToPrevious()
            publish()
            return
        }
        val timeline = player.currentTimeline
        val curIdx = player.currentMediaItemIndex
        val nextIdx = if (forward && curIdx in 0 until timeline.windowCount) {
            timeline.getNextWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
        } else C.INDEX_UNSET
        val deck = standbyDeck
        if (forward && deck != null && fadeTargetIndex == nextIdx && nextIdx != C.INDEX_UNSET &&
            deck.playbackState == Player.STATE_READY && !fadeActive
        ) {
            val toSong = deck.currentMediaItem?.song ?: fromSong
            val quickPlan = SmartMixPlan(
                shouldMix = true,
                fadeMs = 220L,
                curve = MixCurve.EQUAL_POWER,
                style = TransitionStyle.MANUAL_FADE,
                tempoRatioIn = 1f,
                inGainTrim = fadePlan?.inGainTrim ?: 1f
            )
            startMixEnvelope(fromSong, toSong, quickPlan)
            return
        }
        cancelCrossfade()
        val startVol = player.volume.coerceIn(0.05f, 1f)
        // Minimal 32ms anti-click dip before seeking so buttons feel instantaneous
        skipJob = scope.launch {
            player.volume = (startVol * 0.4f).coerceIn(0f, 1f)
            delay(16L)
            player.volume = 0.04f
            delay(16L)
            if (forward) player.seekToNextMediaItem() else player.seekToPrevious()
            publish()
            val inSteps = 5
            for (i in 1..inSteps) {
                if (!isActive) return@launch
                val target = if (deadline == null && !atEnd) 1f else startVol
                player.volume = (target * (i.toFloat() / inSteps)).coerceIn(0f, 1f)
                delay(16L)
            }
            if (deadline == null && !atEnd && !fadeActive) player.volume = 1f
            skipJob = null
        }
    }

    internal fun softToggle() {
        rampJob?.cancel()
        val wasPlaying = player.playWhenReady
        // Optimistic UI update on the exact tap frame for instant button responsiveness
        playback.now.value = playback.now.value.copy(playing = !wasPlaying)
        if (wasPlaying) {
            if (fadeActive) cancelCrossfade()
            val startVol = player.volume.coerceIn(0f, 1f)
            rampJob = scope.launch {
                player.volume = (startVol * 0.45f).coerceIn(0f, 1f)
                delay(16L)
                player.volume = 0.04f
                delay(16L)
                player.pause()
                if (deadline == null && !atEnd) player.volume = 1f
            }
        } else {
            val targetVol = if (deadline == null && !atEnd) 1f else player.volume.coerceIn(0.05f, 1f)
            player.volume = 0.08f
            player.play()
            rampJob = scope.launch {
                val steps = 3
                for (i in 1..steps) {
                    val frac = i.toFloat() / steps
                    if (!player.playWhenReady) break
                    player.volume = (0.08f + (targetVol - 0.08f) * frac).coerceIn(0f, 1f)
                    delay(15L)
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
        val liked = curId != null && curId in latestLib.likedIds
        val key = curId to liked
        if (key == lastCustomLayoutKey) return
        lastCustomLayoutKey = key
        session.setCustomLayout(ImmutableList.of(buildLikeButton(liked)))
    }

    private fun pushWidgets() {
        val cur = playback.now.value
        val curId = cur.track?.id
        val liked = curId != null && curId in latestLib.likedIds
        val bpm = curId?.let { latestFeatures[it]?.bpm ?: 0 } ?: 0
        val waveOn = playback.waveActive.value
        val moodId = if (waveOn) currentActiveMoodId else ""
        val key = "$curId|${cur.playing}|${cur.buffering}|$liked|$waveOn|$bpm|$moodId"
        if (key == lastWidgetKey) return
        lastWidgetKey = key
        widgetPushJob?.cancel()
        widgetPushJob = telemetryScope.launch {
            delay(120L)
            if (!RegaliaWidgetUpdater.hasAnyWidgets(applicationContext)) return@launch
            runCatching {
                RegaliaWidgetUpdater.updateAll(
                    context = applicationContext,
                    now = cur,
                    liked = liked,
                    waveActive = waveOn,
                    bpm = bpm,
                    activeMoodId = moodId
                )
            }
        }
    }

    private fun pushLibraryAndStatsWidgets() {
        widgetStatsJob?.cancel()
        widgetStatsJob = telemetryScope.launch {
            delay(450L)
            if (!RegaliaWidgetUpdater.hasShelfOrStatsWidgets(applicationContext)) return@launch
            runCatching {
                RegaliaWidgetUpdater.updateLibraryAndStats(
                    context = applicationContext,
                    lib = latestLib,
                    localTracks = localAudio.tracks.value,
                    events = latestEvents,
                    features = latestFeatures,
                    dislikedIds = latestDislikedIds
                )
            }
        }
    }

    internal fun startAuraFromWidget(mood: TrackMood?) {
        currentActiveMoodId = mood?.id.orEmpty()
        scope.launch {
            val queue = buildAutoAuraQueue(mood)
            if (queue.isNotEmpty()) {
                playback.playWave(queue, 0)
            }
        }
    }

    internal fun playShelfFromWidget(source: ShelfSource, kind: String, payload: String) {
        scope.launch {
            val lib = library.library.first()
            val local = localAudio.tracks.value
            val tracks: List<Track> = when {
                kind == "mix" && payload.isNotBlank() -> {
                    val mix = lib.mixes.firstOrNull { it.id == payload }
                    mix?.tracks?.mapNotNull(lib.byId::get).orEmpty()
                }
                else -> when (source) {
                    ShelfSource.RECENT -> lib.recent
                    ShelfSource.LIKES -> lib.likes
                    ShelfSource.PLAYLISTS -> lib.mixes.flatMap { it.tracks.mapNotNull(lib.byId::get) }.distinctBy(Track::id)
                    ShelfSource.REPLAY_MIX -> buildReplayMix(lib, latestDislikedIds)
                    ShelfSource.OFFLINE -> (lib.downloads.mapNotNull(lib.byId::get) + local).distinctBy(Track::id)
                }
            }
            if (tracks.isEmpty()) {
                startAuraFromWidget(null)
                return@launch
            }
            val startIdx = if (kind == "track" && payload.isNotBlank()) {
                tracks.indexOfFirst { it.id == payload }.coerceAtLeast(0)
            } else 0
            playback.play(tracks, startIdx)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            SERVICE_ACTION_WIDGET_RESUME_OR_AURA -> {
                if (playback.now.value.track != null) {
                    playback.toggle()
                } else {
                    scope.launch {
                        val lib = library.library.first()
                        val pool = lib.recent.ifEmpty { lib.likes }.ifEmpty { localAudio.tracks.value }
                        if (pool.isNotEmpty()) {
                            playback.play(pool.take(25), 0)
                        } else {
                            startAuraFromWidget(null)
                        }
                    }
                }
            }
            SERVICE_ACTION_WIDGET_START_AURA -> {
                val mood = intent.getStringExtra(EXTRA_MOOD)?.let { TrackMood.fromId(it) }
                startAuraFromWidget(mood)
            }
            SERVICE_ACTION_WIDGET_PLAY_SHELF -> {
                val src = ShelfSource.fromId(intent.getStringExtra(EXTRA_SHELF_SOURCE))
                val kind = intent.getStringExtra(EXTRA_SHELF_KIND).orEmpty()
                val payload = intent.getStringExtra(EXTRA_SHELF_PAYLOAD).orEmpty()
                playShelfFromWidget(src, kind, payload)
            }
        }
        return super.onStartCommand(intent, flags, startId)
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
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply {
            setSmallIcon(R.drawable.ic_regalia_small)
        })
        primaryDsp = createDspProcessor()
        standbyDsp = createDspProcessor()
        standbyDsp.meteringEnabled = false
        primaryDsp.meteringEnabled = false
        player = ExoPlayer.Builder(this, buildDspRenderersFactory(primaryDsp), ResolvingFactory(this, audio))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS, DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                750, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            ).build())
            .setAudioAttributes(AudioAttributes.DEFAULT,true).setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL).build()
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
                pushLibraryAndStatsWidgets()
            }
        }
        scope.launch {
            library.features.collect {
                latestFeatures = it
            }
        }
        scope.launch {
            library.mixProfiles.collect {
                latestMixProfiles = it
            }
        }
        scope.launch {
            delay(600L)
            library.playEvents.collect {
                latestEvents = it
                pushLibraryAndStatsWidgets()
            }
        }
        scope.launch {
            library.waveFeedback.collect { list ->
                latestDislikedIds = list.filter { it.disliked }.map { it.trackId }.toSet()
            }
        }
        scope.launch {
            settings.look.map { look ->
                val isLight = look.scheme == "light" || (look.scheme == "system" &&
                    (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) !=
                    android.content.res.Configuration.UI_MODE_NIGHT_YES)
                Triple(look.background, look.accent, isLight)
            }.distinctUntilChanged().collect { (bg, accent, isLight) ->
                RegaliaWidgetUpdater.updateAppTheme(this@PlayerService, bg, accent, isLight)
            }
        }
        scope.launch {
            settings.prefs.collect {
                prefs = it
                applyToneToDsp(primaryDsp, it.tone)
                applyToneToDsp(standbyDsp, it.tone)
                if (!it.radio) { radioJob?.cancel(); radioSeed = null }
                if (it.crossfadeMode == CrossfadeMode.OFF && !(playback.djActive.value && playback.djAutoMixOverride.value)) {
                    cancelCrossfade()
                }
                applyRecordingRate(player.currentMediaItem)
                standbyDeck?.let { deck -> applyPlaybackRate(deck, deck.currentMediaItem, standbyTempoRatio) }
                applyFx()
            }
        }
        scope.launch {
            playback.uiActive.collect {
                updateMeteringState()
                wakeTick()
            }
        }
        scope.launch {
            playback.audioLevels.subscriptionCount.map { it > 0 }.distinctUntilChanged().collect {
                updateMeteringState()
                wakeTick()
            }
        }
        scope.launch {
            playback.loop.collect {
                wakeTick()
            }
        }
        scope.launch {
            while (isActive) {
                tick()
                val idle = !player.playWhenReady && deadline == null && !fadeActive &&
                    player.playbackState != Player.STATE_BUFFERING
                if (idle) {
                    tickWakeup.receive()
                } else {
                    val fast = playback.loop.value.active || fadeActive
                    val screenOn = powerManager?.isInteractive != false
                    val delayMs = when {
                        fast -> 60L
                        screenOn && playback.uiActive.value -> 250L
                        inMixApproachWindow || deadline != null -> 500L
                        else -> 2_000L
                    }
                    withTimeoutOrNull(delayMs) { tickWakeup.receive() }
                }
            }
        }
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session
    override fun onAudioSessionIdChanged(audioSessionId: Int) { applyFx() }
    override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
        updateStreamQuality(tracks)
    }
    private fun updateStreamQuality(tracks: androidx.media3.common.Tracks) {
        val selected = tracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?.let { grp ->
                (0 until grp.length).firstOrNull { grp.isTrackSelected(it) }?.let { grp.getTrackFormat(it) }
            }
        if (selected == null) {
            playback.streamQuality.value = StreamQualityInfo()
            return
        }
        val mime = selected.sampleMimeType.orEmpty().lowercase(java.util.Locale.ROOT)
        val codecStr = selected.codecs.orEmpty().lowercase(java.util.Locale.ROOT)
        val (label, lossless) = when {
            "flac" in mime || "flac" in codecStr -> "FLAC" to true
            "raw" in mime || "pcm" in mime || "wav" in mime -> "WAV" to true
            "alac" in mime || "alac" in codecStr -> "ALAC" to true
            "opus" in mime || "opus" in codecStr -> "OPUS" to false
            "mp4a" in mime || "aac" in mime || "mp4a" in codecStr -> "AAC" to false
            "mpeg" in mime || "mp3" in mime -> "MP3" to false
            "vorbis" in mime || "ogg" in mime -> "OGG" to false
            else -> "" to false
        }
        val rawBr = selected.averageBitrate.takeIf { it > 0 } ?: selected.bitrate.takeIf { it > 0 } ?: 0
        val kbps = rawBr / 1000
        val upgraded = current?.sc == true && player.currentMediaItem?.queueTag?.recording != null
        playback.streamQuality.value = StreamQualityInfo(
            codec = label,
            bitrateKbps = kbps,
            sampleRateHz = selected.sampleRate.coerceAtLeast(0),
            lossless = lossless,
            upgradedFromSc = upgraded
        )
    }
    private fun applyFx() {
        // Built-in DSP handles EQ, two-stage BassBoost, and Clarity natively on every device & headset
        effects.close()
        playback.fxLimited.value = false
    }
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
            playback.streamQuality.value = StreamQualityInfo()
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
    // Compose verified varispeed upload correction with user Speed/Pitch vibe settings
    // and optional pitch-preserving beatmatch tempo ratio.
    // Timestamps/seek remain scaled strictly by recordingSpeed so track duration stays accurate.
    private fun applyPlaybackRate(target: ExoPlayer, item: MediaItem?, beatmatchRatio: Float = 1f) {
        val recordingSpeed = item?.queueTag?.recording?.speed?.takeIf { it in .85f..1.16f } ?: 1f
        val userSpeed = prefs.tone.speed.coerceIn(0.5f, 2.0f)
        val userPitch = prefs.tone.pitch.coerceIn(0.5f, 2.0f)
        val bm = beatmatchRatio.takeIf { it.isFinite() }?.coerceIn(0.85f, 1.15f) ?: 1f
        val effectiveSpeed = (recordingSpeed * userSpeed * bm).coerceIn(0.4f, 2.5f)
        val effectivePitch = (recordingSpeed * userPitch).coerceIn(0.4f, 2.5f)
        val params = if (kotlin.math.abs(effectiveSpeed - 1f) < 0.001f &&
            kotlin.math.abs(effectivePitch - 1f) < 0.001f
        ) PlaybackParameters.DEFAULT else PlaybackParameters(effectiveSpeed, effectivePitch)
        if (target.playbackParameters != params) target.playbackParameters = params
    }
    private fun applyRecordingRate(item: MediaItem?) {
        applyPlaybackRate(player, item, deckTempoRatio)
    }
    internal fun applyTone(tone: Tone) {
        prefs = prefs.copy(tone = tone)
        if (::primaryDsp.isInitialized) {
            applyToneToDsp(primaryDsp, tone)
        }
        if (::standbyDsp.isInitialized) {
            applyToneToDsp(standbyDsp, tone)
        }
        applyRecordingRate(player.currentMediaItem)
        standbyDeck?.let { deck -> applyPlaybackRate(deck, deck.currentMediaItem) }
        applyFx()
    }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (atEnd && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) timer(0)
        updateMeteringState()
        wakeTick()
    }
    override fun onPlaybackStateChanged(state: Int) {
        if (state == Player.STATE_BUFFERING) error = null
        if (state == Player.STATE_ENDED) {
            finalizeTrackedSong(naturalEnd = true)
            if (atEnd) { player.pause(); timer(0) }
        }
        updateMeteringState()
        wakeTick()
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
        updateMeteringState()
        wakeTick()
    }
    private fun publish() {
        val list = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).song }
        if (list.isEmpty()) {
            playback.waveActive.value = false
            playback.djActive.value = false
        }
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
        wakeTick()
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
        val remainingSleep = left?.takeIf { it > 0 }
        if (playback.sleepRemaining.value != remainingSleep) {
            playback.sleepRemaining.value = remainingSleep
        }
        playback.position.value = Position(elapsed,duration,remainingSleep,atEnd)
        updateMeteringState(elapsed, duration)
        if (song == null) {
            inMixApproachWindow = false
            return
        }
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
        // Pro AutoMix dual-deck planner + beatmatched zero-glitch A/B swap
        val djSession = playback.djActive.value && playback.djAutoMixOverride.value
        val mode = when {
            djSession && (prefs.crossfadeMode == CrossfadeMode.OFF || prefs.crossfadeMode == CrossfadeMode.MANUAL) -> CrossfadeMode.SMART
            else -> prefs.crossfadeMode
        }
        val remainingMs = duration - elapsed
        val timeline = player.currentTimeline
        val curIdx = player.currentMediaItemIndex
        val nextIdx = if (curIdx in 0 until timeline.windowCount && player.repeatMode != Player.REPEAT_MODE_ONE) {
            timeline.getNextWindowIndex(curIdx, player.repeatMode, player.shuffleModeEnabled)
        } else C.INDEX_UNSET
        val eligible = mode != CrossfadeMode.OFF && !activeLoop.active && deadline == null && !atEnd &&
            player.isPlaying && player.playbackState == Player.STATE_READY &&
            duration > 14_000L && nextIdx != C.INDEX_UNSET && nextIdx != curIdx
        if (eligible) {
            val nextSong = player.getMediaItemAt(nextIdx).song
            if (nextSong != null) {
                val powerSave = powerManager?.isPowerSaveMode == true
                // Background real audio analysis for current + next track (skip in Energy Saver)
                val pairKey = "${song.id}|${nextSong.id}"
                if (!powerSave && pairKey != lastAnalyzedPairKey && mode != CrossfadeMode.MANUAL) {
                    lastAnalyzedPairKey = pairKey
                    mixAnalyzeJob?.cancel()
                    val bpmHintCur = latestFeatures[song.id]?.bpm ?: 0
                    val bpmHintNext = latestFeatures[nextSong.id]?.bpm ?: 0
                    mixAnalyzeJob = telemetryScope.launch {
                        runCatching { mixAnalyzer.getOrAnalyze(song, duration, bpmHintCur) }
                        runCatching { mixAnalyzer.getOrAnalyze(nextSong, nextSong.duration, bpmHintNext) }
                    }
                }
                val curProf = latestMixProfiles[song.id] ?: mixAnalyzer.peek(song.id)
                val nextProf = latestMixProfiles[nextSong.id] ?: mixAnalyzer.peek(nextSong.id)
                val curBars = curProf?.outroEnvelope.orEmpty()
                val nextBars = nextProf?.introEnvelope.orEmpty()
                val plan = if (fadeTargetIndex == nextIdx && fadeTargetId == nextSong.id && fadePlan != null &&
                    (fadeActive || (fadePlan!!.fromBpm > 0 && fadePlan!!.toBpm > 0) || curProf == null || nextProf == null)
                ) {
                    fadePlan!!
                } else {
                    SmartMixEngine.planTransition(
                        mode = mode,
                        manualSec = prefs.crossfadeSec,
                        gaplessAlbums = prefs.gaplessAlbums,
                        current = song,
                        next = nextSong,
                        currentFeatures = latestFeatures[song.id],
                        nextFeatures = latestFeatures[nextSong.id],
                        currentDurationMs = duration,
                        nextDurationMs = nextSong.duration,
                        currentBars = curBars,
                        nextBars = nextBars,
                        shuffleEnabled = player.shuffleModeEnabled,
                        currentIndex = curIdx,
                        nextIndex = nextIdx,
                        currentProfile = curProf,
                        nextProfile = nextProf,
                        djSession = djSession,
                        smartLength = prefs.smartMixLength,
                        smartCreative = prefs.smartMixCharacter == SmartMixCharacter.CREATIVE,
                        previousStyle = lastTransitionStyle
                    )
                }
                if (!plan.shouldMix) {
                    inMixApproachWindow = false
                    if (fadeTargetIndex != C.INDEX_UNSET || fadeActive) cancelCrossfade()
                } else {
                    // Pre-buffer standby deck ~24s ahead so Smart Mix ALWAYS fires on phrase, never on the last 2s
                    val preTriggerWindow = (plan.outroTriggerRemainingMs + 24_000L)
                        .coerceAtMost((duration * 0.65).toLong().coerceAtLeast(plan.outroTriggerRemainingMs + 12_000L))
                    inMixApproachWindow = remainingMs <= preTriggerWindow + 5_000L
                    if (remainingMs <= preTriggerWindow || (remainingMs <= 16_000L && playback.audioLevels.value.rms < 0.018f)) {
                        val needsDeckLoad = fadeTargetIndex != nextIdx || fadeTargetId != nextSong.id
                        if (needsDeckLoad) {
                            val deck = ensureStandbyDeck()
                            fadeActive = false
                            fadeTargetIndex = nextIdx
                            fadeTargetId = nextSong.id
                            fadePlan = plan
                            standbyTempoRatio = plan.tempoRatioIn
                            val allItems = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
                            deck.setMediaItems(allItems, nextIdx, plan.introSkipMs)
                            deck.shuffleModeEnabled = player.shuffleModeEnabled
                            deck.repeatMode = player.repeatMode
                            deck.playWhenReady = false
                            deck.volume = 0f
                            resetMixDsp(standbyDsp)
                            standbyDsp.mixGain = plan.inGainTrim.coerceIn(0.55f, 1.80f)
                            applyPlaybackRate(deck, deck.currentMediaItem, plan.tempoRatioIn)
                            deck.prepare()
                        } else if (!fadeActive) {
                            fadePlan = plan
                            standbyTempoRatio = plan.tempoRatioIn
                        }
                        // Keep standbyDeck buffering early (~24s), but only surface armed HUD near the actual mix (~8s)
                        val showArmed = remainingMs <= (plan.outroTriggerRemainingMs + 8_000L)
                        if (!fadeActive) {
                            playback.smartMixState.value = SmartMixState(
                                active = false,
                                armed = showArmed,
                                mode = mode,
                                progress = 0f,
                                fromTitle = song.title,
                                toTitle = nextSong.title,
                                bassSwap = plan.bassSwap,
                                style = plan.style,
                                fromBpm = plan.fromBpm,
                                toBpm = plan.toBpm,
                                fromCamelot = plan.fromCamelot,
                                toCamelot = plan.toCamelot,
                                beatMatched = plan.beatMatched
                            )
                        }
                        // Live RMS silence tail early trigger
                        val earlySilenceTrigger = if (mode != CrossfadeMode.MANUAL && remainingMs in 2_500L..16_000L) {
                            val rms = playback.audioLevels.value.rms
                            if (rms < 0.018f && rms > 0f) {
                                if (silenceStartRt == 0L) silenceStartRt = nowRt
                                (nowRt - silenceStartRt) >= 900L
                            } else {
                                silenceStartRt = 0L
                                false
                            }
                        } else {
                            silenceStartRt = 0L
                            false
                        }
                        val alignedTrigger = if (curProf?.hasRealAudio == true && curProf.bpmConfidence >= 0.28f && mode != CrossfadeMode.MANUAL) {
                            SmartMixEngine.nextBeatAlignedTriggerMs(
                                elapsedMs = elapsed,
                                targetRemainingMs = plan.outroTriggerRemainingMs,
                                durationMs = duration,
                                beatPhaseOutMs = plan.beatPhaseOutMs,
                                outBeatPeriodMs = plan.outBeatPeriodMs
                            )
                        } else plan.outroTriggerRemainingMs
                        val deck = standbyDeck
                        if (!fadeActive && deck != null && deck.playbackState == Player.STATE_READY &&
                            (remainingMs <= alignedTrigger || earlySilenceTrigger)
                        ) {
                            startMixEnvelope(song, nextSong, plan)
                        }
                    } else if (!fadeActive && fadeTargetIndex != C.INDEX_UNSET && remainingMs > preTriggerWindow + 3_000L) {
                        cancelCrossfade()
                    }
                }
            }
        } else {
            inMixApproachWindow = false
            if (fadeActive || (fadeTargetIndex != C.INDEX_UNSET && !player.playWhenReady)) {
                cancelCrossfade()
            }
        }

        // Battery-safe widget live progress update: only on home screen (not while Regalia UI is active)
        if (player.isPlaying && !playback.uiActive.value && (nowRt - lastWidgetProgressPushRt) >= 15_000L &&
            (powerManager?.isInteractive != false) && RegaliaWidgetUpdater.hasAnyWidgets(this)
        ) {
            lastWidgetProgressPushRt = nowRt
            val lyricPair = playback.activeLyrics.value
            val lyricLine = if (lyricPair != null && lyricPair.first == song.id && lyricPair.second.lines.isNotEmpty()) {
                lyricPair.second.lines.lastOrNull { it.time <= elapsed }?.words.orEmpty()
            } else ""
            RegaliaWidgetUpdater.updateProgress(this, elapsed, duration, lyricLine)
        }
        if (prefs.radio && !song.local && !playback.waveActive.value && !playback.djActive.value && !atEnd && player.playWhenReady && player.repeatMode == Player.REPEAT_MODE_OFF &&
            !player.hasNextMediaItem() && radioSeed != song.id && (player.playbackState == Player.STATE_ENDED ||
                (player.isPlaying && duration > 0 && duration - elapsed < 20_000)) && audio.online()) {
            radioSeed = song.id
            val generation = playback.queueGeneration
            radioJob = scope.launch {
                val result = try { catalog.related(song) } catch (_: Exception) { return@launch }
                ensureActive()
                if (!prefs.radio || generation != playback.queueGeneration || playback.waveActive.value || playback.djActive.value ||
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
        tempoGlideJob?.cancel()
        mixAnalyzeJob?.cancel()
        standbyReleaseJob?.cancel()
        widgetPushJob?.cancel()
        cancelCrossfade()
        standbyDeck?.release()
        standbyDeck = null
        scope.cancel()
        telemetryScope.cancel()
        effects.close()
        player.removeListener(this)
        session.release()
        player.release()
        playback.waveActive.value = false
        playback.djActive.value = false
        playback.sleepRemaining.value = null
        playback.smartMixState.value = SmartMixState()
        playback.audioLevels.value = AudioLevels.ZERO
        playback.streamQuality.value = StreamQualityInfo()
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
