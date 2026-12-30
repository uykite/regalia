package app.regalia.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.*
import app.regalia.playback.*
import app.regalia.widget.EXTRA_EXPAND_PLAYER
import app.regalia.widget.EXTRA_OPEN_STATS
import app.regalia.widget.EXTRA_OPEN_WIDGET_STUDIO
import app.regalia.widget.EXTRA_START_WAVE
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import javax.inject.Inject

data class Feed(val genre: String = "all-music", val items: List<Track> = emptyList(),
                val loading: Boolean = true, val issue: Int? = null)
data class SearchState(val query: String = "", val source: Source = Source.SC, val kind: Kind = Kind.TRACK,
                       val hits: List<Hit> = emptyList(), val loading: Boolean = false, val issue: Int? = null)
data class RemoteState(val hit: Hit, val items: List<Track> = emptyList(),
                       val loading: Boolean = true, val issue: Int? = null, val title: String = hit.displayTitle(),
                       val albums: List<Hit> = emptyList(), val focusTrackId: String? = null,
                       val sourceTrack: Track? = null, val focusTrack: Track? = null)
data class Words(val lyrics: Lyrics? = null, val error: Boolean = false)
data class SpotifyOverviewState(
    val loading: Boolean = false,
    val profile: SpotifyProfile? = null,
    val items: List<SpotifyPlaylistSummary> = emptyList(),
    val error: Int? = null,
    val authExpired: Boolean = false
)

@kotlinx.serialization.Serializable
private data class CachedDaily(val daySeed: Long, val fingerprint: String, val tracks: List<Track>)

@kotlinx.serialization.Serializable
private data class CachedTrackList(val daySeed: Long, val fingerprint: String, val tracks: List<Track>)

@kotlinx.serialization.Serializable
private data class CachedRadar(
    val daySeed: Long,
    val fingerprint: String,
    val artistMix: List<Track>,
    val discoveryMix: List<Track>,
    val radar: List<Track>
)

private data class Tuple5<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

private fun Library.playableDownloads(feedback: List<WaveFeedback>, hideLiked: Boolean = false): List<Track> {
    val blocked = feedback.filter { it.disliked }
    val ids = blocked.mapTo(mutableSetOf()) { it.trackId }
    val keys = blocked.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
    if (hideLiked) likes.mapTo(keys, ::canonicalTrackKey)
    return downloads.mapNotNull(byId::get)
        .filterNot { it.id in ids || canonicalTrackKey(it) in keys }
        .distinctBy(::canonicalTrackKey)
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class MusicViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalog: Catalog, private val store: LibraryStore,
    val settings: Settings, val audio: AudioStore, val player: Playback,
    val spotify: SpotifyImportManager,
    val analyzer: TrackAnalyzer,
    val updater: AppUpdater,
    val localAudio: LocalAudioStore,
    private val mixAnalyzer: MixAudioAnalyzer
) : ViewModel() {
    sealed interface NavCommand {
        data object ExpandPlayer : NavCommand
        data object OpenRemote : NavCommand
        data object OpenSpotifyImport : NavCommand
        data object OpenWave : NavCommand
        data object OpenDj : NavCommand
        data object OpenStats : NavCommand
        data object OpenWidgets : NavCommand
    }

    val navCommands = MutableSharedFlow<NavCommand>(extraBufferCapacity = 8)
    val localTracks = localAudio.tracks
    val localScanning = localAudio.scanning
    fun hasLocalAudioPermission(): Boolean = localAudio.hasPermission
    fun refreshLocalAudio() {
        scope.launch { localAudio.scan() }
    }
    private val scope get() = viewModelScope
    private fun <T> Flow<T>.state(initial: T) = stateIn(scope,SharingStarted.Eagerly,initial)
    private val wavePlayedKeys = mutableSetOf<String>()
    private val waveUsedSeedIds = mutableSetOf<String>()
    private val waveRecentSessionKeys = ArrayDeque<String>()
    private val waveSessionPositiveSeeds = ArrayDeque<Track>()
    private val waveSessionSkippedArtists = mutableMapOf<String, Int>()
    private val waveSessionSkippedMoods = mutableMapOf<TrackMood, Double>()
    private val waveSessionSkippedSeeds = mutableSetOf<String>()
    private val waveTrackSeedMap = mutableMapOf<String, String>()
    private val waveFailedIds = mutableSetOf<String>()
    private val waveExplicitlyRated = mutableSetOf<String>()
    private var waveConsecutiveSkips = 0
    val library = store.library.state(Library())
    val trackFeatures = store.features.state(emptyMap())
    val mixProfiles = store.mixProfiles.state(emptyMap())
    val analyzingLikes = analyzer.analyzing
    val waveFeedback = store.waveFeedback.state(emptyList())
    val listeningSignals = store.listeningSignals.state(emptyList())
    val coListenEdges = store.coListenEdges.state(emptyList())
    val playEvents = store.playEvents.state(emptyList())
    val customSmartPlaylists = store.customSmartPlaylists.state(emptyList())
    val allSmartPlaylists = customSmartPlaylists.map { custom ->
        builtInSmartPlaylists() + custom
    }.state(builtInSmartPlaylists())
    private val artistMixTracks = MutableStateFlow<List<Track>>(emptyList())
    private val discoveryMixTracks = MutableStateFlow<List<Track>>(emptyList())
    val discoveryRadar = MutableStateFlow<List<Track>>(emptyList())
    val radarLoading = MutableStateFlow(false)
    private var radarJob: Job? = null
    val dislikedTracks = waveFeedback.map { list ->
        list.filter { it.disliked }.mapNotNull { it.track }
    }.state(emptyList())
    val waveActive = player.waveActive
    val waveState = MutableStateFlow(WaveUiState())
    val djActive = player.djActive
    val djState = MutableStateFlow(DjUiState())
    private var djJob: Job? = null
    private var djPrebuildJob: Job? = null
    private var djAnalyzeJob: Job? = null
    private val djPlayedKeys = mutableSetOf<String>()
    private val djKindHistory = mutableListOf<DjSetKind>()
    private val djBlockByTrackId = mutableMapOf<String, DjSetBlock>()
    private val djRecentAnchorArtists = ArrayDeque<String>()
    private var djActiveAnchor: Track? = null
    private var djActiveReservePool: List<DjCandidate> = emptyList()
    private var djActiveRequest: DjRequest? = null
    private var djSetCounter = 0
    val prefs = settings.prefs.state(Prefs())
    val updateState = updater.state
    private var updateJob: Job? = null
    private var autoUpdateChecked = false
    val look = settings.look.state(initialLook)
    val themes = settings.themes.state(emptyList())
    val queries = store.dao.queries().state(emptyList())
    val messages = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    val feed = MutableStateFlow(Feed())
    private val allChart = MutableStateFlow<List<Track>>(emptyList())
    val daily = MutableStateFlow<List<Track>>(emptyList())
    val dailyPending = MutableStateFlow(false)
    // A tile and the page it opens share one ordered list. No separate artwork query.
    private val mixFeeds = mutableMapOf<String,MutableStateFlow<Feed>>()
    private val mixLoads = mutableMapOf<String,Job>()
    private val mixRequests = Semaphore(3)
    private var playDailyJob: Job? = null
    val search = MutableStateFlow(SearchState())
    val focusSearch = MutableStateFlow(false)
    val remote = MutableStateFlow<RemoteState?>(null)
    val importing = MutableStateFlow(false)
    val cache = MutableStateFlow(0L)
    val words = MutableStateFlow(Words())
    val youtubeSignedIn = MutableStateFlow(false)
    val spotifyState = spotify.state
    val spotifySignedIn = spotify.signedIn
    val spotifyProfile = spotify.profileName
    val spotifyOverview = MutableStateFlow(SpotifyOverviewState())
    private var spotifyOverviewJob: Job? = null
    suspend fun waveformFor(song: Track): List<Float> = try { catalog.wave(song) }
        catch (e: Exception) { currentCoroutineContext().ensureActive(); waveform(emptyList(),song.id) }
    val wave = player.now.map { it.track }.distinctUntilChanged().transformLatest { song ->
        emit(emptyList<Float>())
        if (song!=null) emit(waveformFor(song))
    }.state(emptyList())
    private val dailySalt = MutableStateFlow(0)
    private val dailySeedSemaphore = Semaphore(4)
    fun refreshDaily() { dailySalt.value += 1 }

    val currentVibe: StateFlow<CurrentVibeVector> = combine(
        library,
        waveFeedback,
        listeningSignals,
        coListenEdges,
        trackFeatures
    ) { lib, fb, sigs, edges, feats ->
        if (lib.likes.isEmpty() && lib.recent.isEmpty() && lib.frequent.isEmpty() && fb.isEmpty() && sigs.isEmpty() && edges.isEmpty()) {
            CurrentVibeVector()
        } else {
            VibeProfiler.buildCurrentVibe(
                likes = lib.likes,
                recent = lib.recent,
                frequent = lib.frequent,
                feedback = fb,
                signals = sigs,
                coListen = edges,
                features = feats,
                trackLookup = lib.byId
            )
        }
    }.debounce(150L).conflate().flowOn(Dispatchers.Default).state(CurrentVibeVector())

    val similar = combine(
        library.map { it.likes.take(8).map(Track::id) to it.recent.take(4).map(Track::id) }.distinctUntilChanged(),
        waveFeedback.map { list -> list.filter { it.disliked } }.distinctUntilChanged(),
        audio.connected
    ) { _, disliked, online -> disliked to online }.debounce(180L).flowOn(Dispatchers.Default).mapLatest { (disliked, online) ->
        if (!online) return@mapLatest emptyList()
        val initialLib = library.value
        val daySeed = LocalDate.now().toEpochDay() * 31L
        val fp = "${initialLib.likes.size}|${initialLib.likes.take(5).joinToString(",") { it.id }}"
        val exIdsInitial = disliked.mapTo(mutableSetOf()) { it.trackId }
        val exKeysInitial = disliked.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
        val cacheFile = File(context.cacheDir, "similar-v1.json")
        val cached = withContext(Dispatchers.IO) {
            runCatching { json.decodeFromString<CachedTrackList>(cacheFile.readText()) }.getOrNull()
        }
        if (cached != null && cached.daySeed == daySeed && cached.fingerprint == fp && cached.tracks.isNotEmpty()) {
            val filtered = cached.tracks.filterNot { it.id in exIdsInitial || canonicalTrackKey(it) in exKeysInitial }
            if (filtered.isNotEmpty()) return@mapLatest filtered
        }
        withContext(Dispatchers.Default) { delay(1_800L) }
        val lib = library.value
        val fb = waveFeedback.value
        val sigs = listeningSignals.value
        val feats = trackFeatures.value
        val finalFp = "${lib.likes.size}|${lib.likes.take(5).joinToString(",") { it.id }}"
        val (profile, seeds, excludedIds, excludedKeys, seedNumVal) = withContext(Dispatchers.Default) {
            val prof = currentWaveProfile(lib, fb, feats)
            val seedLikes = lib.likes.ifEmpty { lib.recent.take(6) }
            val chosen = SmartWaveEngine.selectSeeds(
                likes = seedLikes,
                recent = lib.recent,
                frequent = lib.frequent,
                feedback = fb,
                config = WaveConfig(character = WaveCharacter.UNFAMILIAR, hideLiked = true),
                features = feats,
                count = 5,
                signals = sigs,
                vibe = prof.vibe,
                rng = kotlin.random.Random(daySeed)
            )
            val exIds = disliked.mapTo(mutableSetOf()) { it.trackId }
            val exKeys = disliked.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
            chosen.mapTo(exIds) { it.first.id }
            chosen.mapTo(exKeys) { canonicalTrackKey(it.first) }
            Tuple5(prof, chosen, exIds, exKeys, daySeed)
        }
        if (seeds.isEmpty()) return@mapLatest emptyList()
        val raw = coroutineScope {
            seeds.mapIndexed { idx, (seed, w) ->
                async {
                    dailySeedSemaphore.withPermit {
                        runCatching { catalog.relatedHybrid(seed, dualSource = idx == 0) }.getOrDefault(emptyList())
                            .take(10)
                            .map { WaveCandidate(track = it, seedTrack = seed, seedWeight = w) }
                    }
                }
            }.awaitAll().flatten()
        }
        val built = withContext(Dispatchers.Default) {
            SmartWaveEngine.rankAndSample(
                candidates = raw,
                profile = profile,
                config = WaveConfig(character = WaveCharacter.UNFAMILIAR, hideLiked = true),
                features = feats,
                alreadyPlayedKeys = excludedKeys,
                count = 24,
                rng = kotlin.random.Random(seedNumVal xor 0x41B2L)
            ).map { it.track }.filterNot { it.id in excludedIds }
        }
        if (built.isNotEmpty() && (lib.likes.isNotEmpty() || built.size >= 8)) {
            withContext(Dispatchers.IO) {
                runCatching { cacheFile.writeText(json.encodeToString(CachedTrackList(seedNumVal, finalFp, built))) }
            }
        }
        built
    }.state(emptyList())
    val personalMixes: StateFlow<List<PersonalMix>> = combine(
        daily,
        discoveryMixTracks,
        artistMixTracks,
        similar,
        library,
        waveFeedback
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val dailyList = values[0] as List<Track>
        @Suppress("UNCHECKED_CAST")
        val discExtra = values[1] as List<Track>
        @Suppress("UNCHECKED_CAST")
        val artistExtra = values[2] as List<Track>
        @Suppress("UNCHECKED_CAST")
        val simList = values[3] as List<Track>
        val lib = values[4] as Library
        @Suppress("UNCHECKED_CAST")
        val fb = values[5] as List<WaveFeedback>
        if (dailyList.isEmpty() && discExtra.isEmpty() && artistExtra.isEmpty() && simList.isEmpty() &&
            lib.likes.isEmpty() && lib.recent.isEmpty()
        ) {
            return@combine listOf(
                PersonalMix("mix_daily", R.string.daily, R.string.mix_daily_sub, R.string.badge_personal),
                PersonalMix("mix_discovery", R.string.mix_discovery, R.string.mix_discovery_sub, R.string.badge_fresh),
                PersonalMix("mix_artists", R.string.mix_artists, R.string.mix_artists_sub, R.string.badge_artists),
                PersonalMix("mix_replay", R.string.mix_replay, R.string.mix_replay_sub, R.string.badge_replay)
            )
        }
        val dislikedIds = fb.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId }
        val knownIds = lib.likes.mapTo(mutableSetOf()) { it.id } + lib.recent.map { it.id } + dislikedIds
        val profile = currentWaveProfile(lib, fb, trackFeatures.value)

        val discoveryTracks = (discExtra + simList)
            .filter { it.id !in knownIds }
            .distinctBy(::canonicalTrackKey)
            .ifEmpty { simList.filterNot { it.id in dislikedIds } }
            .take(30)

        val topArtistKeys = buildFavoriteArtistsPool(lib, dislikedIds, profile = profile).mapTo(mutableSetOf(), ::mainArtist)
        val likedByTop = lib.likes.filter { mainArtist(it.artist) in topArtistKeys && it.id !in dislikedIds }
        val artistsTracks = mutableListOf<Track>()
        val maxA = maxOf(likedByTop.size, artistExtra.size)
        for (i in 0 until maxA) {
            likedByTop.getOrNull(i)?.let { artistsTracks += it }
            artistExtra.getOrNull(i)?.takeIf { it.id !in dislikedIds }?.let { artistsTracks += it }
        }
        val finalArtists = artistsTracks.distinctBy(::canonicalTrackKey).take(30)

        val replayTracks = (buildReplayMix(lib, dislikedIds, signals = listeningSignals.value, profile = profile) + simList.filterNot { it.id in dislikedIds })
            .distinctBy(::canonicalTrackKey)
            .take(30)

        listOf(
            PersonalMix("mix_daily", R.string.daily, R.string.mix_daily_sub, R.string.badge_personal, dailyList),
            PersonalMix("mix_discovery", R.string.mix_discovery, R.string.mix_discovery_sub, R.string.badge_fresh, discoveryTracks),
            PersonalMix("mix_artists", R.string.mix_artists, R.string.mix_artists_sub, R.string.badge_artists, finalArtists),
            PersonalMix("mix_replay", R.string.mix_replay, R.string.mix_replay_sub, R.string.badge_replay, replayTracks)
        )
    }.conflate().flowOn(Dispatchers.Default).state(
        listOf(
            PersonalMix("mix_daily", R.string.daily, R.string.mix_daily_sub, R.string.badge_personal),
            PersonalMix("mix_discovery", R.string.mix_discovery, R.string.mix_discovery_sub, R.string.badge_fresh),
            PersonalMix("mix_artists", R.string.mix_artists, R.string.mix_artists_sub, R.string.badge_artists),
            PersonalMix("mix_replay", R.string.mix_replay, R.string.mix_replay_sub, R.string.badge_replay)
        )
    )

    fun evaluateSmart(rule: SmartRule): List<Track> = evaluateSmartPlaylist(
        rule = rule,
        lib = library.value,
        localTracks = localTracks.value,
        events = playEvents.value,
        features = trackFeatures.value
    )

    fun saveSmartPlaylist(name: String, rule: SmartRule, id: String? = null) {
        scope.launch {
            store.saveSmartPlaylist(name, rule, id)
            notify(R.string.saved)
        }
    }

    fun deleteSmartPlaylist(id: String) {
        scope.launch { store.deleteSmartPlaylist(id) }
    }

    fun refreshRadar(force: Boolean = false) {
        if (radarJob?.isActive == true && !force) return
        radarJob?.cancel()
        radarJob = scope.launch {
            val initialLib = library.value
            val initialFb = waveFeedback.value
            val initialDislikedIds = initialFb.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId }
            val initialDislikedKeys = initialFb.filter { it.disliked }.mapNotNull { it.track?.let(::canonicalTrackKey) }.toSet()
            if (!audio.online()) {
                val offlinePool = (initialLib.playableDownloads(initialFb) + localTracks.value).distinctBy(Track::id)
                discoveryRadar.value = offlinePool.take(20)
                radarLoading.value = false
                return@launch
            }
            val daySeed = LocalDate.now().toEpochDay() * 31L
            val fp = "${initialLib.likes.size}|${initialLib.likes.take(5).joinToString(",") { it.id }}"
            val radarFile = File(context.cacheDir, "radar-v1.json")
            if (!force) {
                val cached = withContext(Dispatchers.IO) {
                    runCatching { json.decodeFromString<CachedRadar>(radarFile.readText()) }.getOrNull()
                }
                if (cached != null && cached.daySeed == daySeed && cached.fingerprint == fp && cached.radar.isNotEmpty()) {
                    val cArtist = cached.artistMix.filterNot { it.id in initialDislikedIds || canonicalTrackKey(it) in initialDislikedKeys }
                    val cDisc = cached.discoveryMix.filterNot { it.id in initialDislikedIds || canonicalTrackKey(it) in initialDislikedKeys }
                    val cRadar = cached.radar.filterNot { it.id in initialDislikedIds || canonicalTrackKey(it) in initialDislikedKeys }
                    if (cRadar.isNotEmpty()) {
                        artistMixTracks.value = cArtist
                        discoveryMixTracks.value = cDisc
                        discoveryRadar.value = cRadar
                        radarLoading.value = false
                        return@launch
                    }
                }
                withContext(Dispatchers.Default) { delay(2_600L) }
            }
            val lib = library.value
            val fb = waveFeedback.value
            val dislikedIds = fb.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId }
            val knownIds = lib.likes.mapTo(mutableSetOf()) { it.id } + lib.recent.map { it.id } + dislikedIds
            if (!audio.online()) {
                val offlinePool = (lib.playableDownloads(fb) + localTracks.value).distinctBy(Track::id)
                discoveryRadar.value = offlinePool.take(20)
                radarLoading.value = false
                return@launch
            }
            val finalFp = "${lib.likes.size}|${lib.likes.take(5).joinToString(",") { it.id }}"
            val feats = trackFeatures.value
            val (profile, topArtists) = withContext(Dispatchers.Default) {
                val p = currentWaveProfile(lib, fb, feats)
                p to buildFavoriteArtistsPool(lib, dislikedIds, maxArtists = 4, profile = p)
            }
            if (topArtists.isEmpty() && lib.likes.isEmpty()) {
                discoveryRadar.value = similar.value.filterNot { it.id in dislikedIds }.take(20)
                radarLoading.value = false
                return@launch
            }
            radarLoading.value = true
            try {
                val (artistTracks, hopExplore) = supervisorScope {
                    val artistDeferred = topArtists.mapIndexed { idx, name ->
                        async {
                            dailySeedSemaphore.withPermit {
                                runCatching { catalog.artistTopTracks(name, idx % 2 == 1) }.getOrDefault(emptyList()).take(6)
                            }
                        }
                    }
                    val hopSeed = (lib.recent.take(3) + lib.likes.take(3)).firstOrNull { !it.local && it.id !in dislikedIds }
                    val hopDeferred = async {
                        if (hopSeed != null) {
                            val firstHop = runCatching { catalog.relatedHybrid(hopSeed) }.getOrDefault(emptyList())
                            val neighbor = firstHop.firstOrNull {
                                mainArtist(it.artist) !in profile.topArtists && isEligibleWaveTrack(it)
                            }
                            if (neighbor != null) {
                                runCatching { catalog.relatedHybrid(neighbor) }.getOrDefault(emptyList()).take(14)
                            } else firstHop.take(14)
                        } else emptyList()
                    }
                    artistDeferred.awaitAll().flatten() to hopDeferred.await()
                }
                ensureActive()
                val (cleanArtist, cleanExplore, combinedRadar) = withContext(Dispatchers.Default) {
                    val rawArtistCands = artistTracks.map { WaveCandidate(track = it, seedWeight = 1.6) }
                    val cArtist = SmartWaveEngine.rankAndSample(
                        candidates = rawArtistCands,
                        profile = profile,
                        config = WaveConfig(character = WaveCharacter.DEFAULT, hideLiked = false),
                        features = feats,
                        alreadyPlayedKeys = emptySet(),
                        count = 24
                    ).map { it.track }
                    val rawExplore = (hopExplore + similar.value.filter { it.id !in knownIds })
                        .distinctBy(::canonicalTrackKey)
                        .map { WaveCandidate(track = it, seedWeight = 1.2) }
                    val cExplore = SmartWaveEngine.rankAndSample(
                        candidates = rawExplore,
                        profile = profile,
                        config = WaveConfig(character = WaveCharacter.UNFAMILIAR, hideLiked = true),
                        features = feats,
                        alreadyPlayedKeys = knownIds.mapNotNullTo(mutableSetOf()) { id -> lib.byId[id]?.let(::canonicalTrackKey) },
                        count = 24
                    ).map { it.track }
                    val combined = (cExplore + cArtist.filter { it.id !in knownIds })
                        .distinctBy(::canonicalTrackKey)
                        .take(24)
                    Triple(cArtist, cExplore, combined)
                }
                val finalRadar = combinedRadar.ifEmpty {
                    (cleanArtist + similar.value.filterNot { it.id in dislikedIds }).distinctBy(::canonicalTrackKey).take(20)
                }
                artistMixTracks.value = cleanArtist
                discoveryMixTracks.value = cleanExplore
                discoveryRadar.value = finalRadar
                if (finalRadar.isNotEmpty() && (lib.likes.isNotEmpty() || finalRadar.size >= 8)) {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            radarFile.writeText(
                                json.encodeToString(CachedRadar(daySeed, finalFp, cleanArtist, cleanExplore, finalRadar))
                            )
                        }
                    }
                }
            } finally {
                radarLoading.value = false
            }
        }
    }
    private var searchJob: Job? = null
    private var youtubeWarmupJob: Job? = null
    private var searchSubmit = CompletableDeferred<Unit>()
    private var feedJob: Job? = null
    private var remoteJob: Job? = null
    private val remoteStack = mutableListOf<RemoteState>()
    private var lyricJob: Job? = null
    private var lyricId: String? = null
    private var waveJob: Job? = null
    private var waveReplenishJob: Job? = null
    private var waveNoticeJob: Job? = null
    private var trackedWaveTrack: Track? = null
    private var trackedMaxElapsed = 0L
    private var trackedDuration = 0L
    private var controller: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    private fun connectController() {
        if (controller != null) return
        val future = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, PlayerService::class.java))
        ).buildAsync()
        controller = future
        future.addListener(
            { runCatching { future.get() }.onFailure { notify(R.string.service_error) } },
            ContextCompat.getMainExecutor(context)
        )
    }

    init {
        scope.launch(Dispatchers.Default) {
            delay(120L)
            withContext(Dispatchers.Main.immediate) { connectController() }
        }
        if (localAudio.hasPermission) {
            scope.launch(Dispatchers.Default) {
                delay(1_200L)
                localAudio.scan()
            }
        }
        scope.launch(Dispatchers.IO) {
            val signedIn = catalog.youtubeSignedIn
            youtubeSignedIn.value = signedIn
            if (signedIn) {
                delay(7_000L)
                warmYoutube(includeSolver = false)
            }
        }
        scope.launch {
            settings.waveConfig.first().let { savedCfg ->
                waveState.update { it.copy(config = savedCfg) }
            }
        }
        scope.launch {
            combine(
                library.map { it.likes.take(5).map(Track::id) }.distinctUntilChanged(),
                audio.connected
            ) { _, online -> online }.debounce(250L).flowOn(Dispatchers.Default).collect {
                refreshRadar(force = false)
            }
        }
        scope.launch { player.alerts.collect { notify(it) } }
        scope.launch {
            player.skippedWaveTracks.collect { skipped ->
                waveFailedIds.add(skipped.id)
                recordWaveRecentKey(canonicalTrackKey(skipped))
                wavePlayedKeys.add(canonicalTrackKey(skipped))
                val now = player.now.value
                val remaining = now.queue.size - 1 - now.index
                if (player.waveActive.value && remaining <= 4 && !waveState.value.loading && waveReplenishJob?.isActive != true) {
                    replenishWave()
                }
            }
        }
        scope.launch { audio.failures.collect { notify(R.string.download_failed) } }
        scope.launch {
            data class DailyTrigger(val fingerprint: String, val downloads: Set<String>, val disliked: Set<String>,
                                    val salt: Int, val chartReady: Boolean, val online: Boolean)
            combine(
                library.combine(audio.connected) { lib, online ->
                    val top = lib.likes.take(5).joinToString(",") { it.id }
                    Triple("${lib.likes.size}|$top", if (online) emptySet() else lib.downloads, online)
                }.distinctUntilChanged(),
                waveFeedback.map { list -> list.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId } }.distinctUntilChanged(),
                dailySalt,
                allChart.map { it.isNotEmpty() }.distinctUntilChanged()
            ) { (fp, downloads, online), disliked, salt, chartReady ->
                DailyTrigger(fp, downloads, disliked, salt, chartReady, online)
            }.collectLatest { trigger ->
                val daySeed = LocalDate.now().toEpochDay() * 31L + trigger.salt
                val lib = library.value
                val fb = waveFeedback.value
                if (!trigger.online) {
                    // A cached catalogue contains metadata only. Only completed downloads are playable offline.
                    daily.value = lib.playableDownloads(fb).shuffled(kotlin.random.Random(daySeed))
                    return@collectLatest
                }
                val file = File(context.cacheDir, "daily-v2.json")
                val cached = withContext(Dispatchers.IO) {
                    runCatching { json.decodeFromString<CachedDaily>(file.readText()) }.getOrNull()
                }
                val dislikedIds = fb.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId }
                val dislikedKeys = fb.filter { it.disliked }.mapNotNull { it.track?.let(::canonicalTrackKey) }.toSet()

                if (cached != null && cached.daySeed == daySeed && cached.fingerprint == trigger.fingerprint && cached.tracks.isNotEmpty()) {
                    val filtered = cached.tracks.filterNot { it.id in dislikedIds || canonicalTrackKey(it) in dislikedKeys }
                    if (filtered.isNotEmpty()) {
                        daily.value = filtered
                        return@collectLatest
                    }
                }
                if (trigger.fingerprint == "0|" && lib.recent.isEmpty()) {
                    withContext(Dispatchers.Default) { delay(300L) }
                } else {
                    withContext(Dispatchers.Default) { delay(1_200L) }
                }

                val feats = trackFeatures.value
                val sigs = listeningSignals.value
                val (profile, seeds) = withContext(Dispatchers.Default) {
                    val prof = currentWaveProfile(lib, fb, feats)
                    val baseDailySeeds = SmartWaveEngine.selectSeeds(
                        likes = lib.likes.ifEmpty { lib.recent.take(6) },
                        recent = lib.recent,
                        frequent = lib.frequent,
                        feedback = fb,
                        config = WaveConfig(character = WaveCharacter.DEFAULT, hideLiked = true),
                        features = feats,
                        count = 6,
                        signals = sigs,
                        vibe = prof.vibe,
                        rng = kotlin.random.Random(daySeed)
                    )
                    val chosen = baseDailySeeds.ifEmpty {
                        SmartWaveEngine.selectDailySeeds(
                            likes = lib.likes,
                            feedback = fb,
                            features = feats,
                            daySeed = daySeed,
                            count = 6
                        )
                    }
                    prof to chosen
                }

                val (simCandidates, expCandidates) = if (seeds.isEmpty()) {
                    emptyList<WaveCandidate>() to emptyList<WaveCandidate>()
                } else supervisorScope {
                    val simJobs = seeds.mapIndexed { idx, (seed, weight) ->
                        async {
                            dailySeedSemaphore.withPermit {
                                runCatching { catalog.relatedHybrid(seed, dualSource = idx < 2) }.getOrDefault(emptyList())
                                    .map { WaveCandidate(track = it, seedTrack = seed, seedWeight = weight) }
                            }
                        }
                    }
                    val sims = simJobs.awaitAll().flatten()
                    // 2-hop scene-faithful variety instead of generic English keyword spam
                    val seedArtists = seeds.mapTo(mutableSetOf()) { mainArtist(it.first.artist) }
                    val hopNeighbors = sims.asSequence()
                        .map { it.track }
                        .filter {
                            val a = mainArtist(it.artist)
                            a !in profile.topArtists && a !in seedArtists && isEligibleWaveTrack(it)
                        }
                        .distinctBy { mainArtist(it.artist) }
                        .take(2)
                        .toList()
                    val exps = hopNeighbors.map { neighbor ->
                        async {
                            dailySeedSemaphore.withPermit {
                                runCatching { catalog.relatedHybrid(neighbor) }.getOrDefault(emptyList())
                                    .take(8)
                                    .map { WaveCandidate(track = it, seedWeight = 0.95, fromExploration = true) }
                            }
                        }
                    }.awaitAll().flatten()
                    sims to exps
                }

                val built = withContext(Dispatchers.Default) {
                    SmartWaveEngine.buildDailyMix(
                        similarCandidates = simCandidates,
                        explorationCandidates = expCandidates,
                        likes = lib.likes,
                        profile = profile,
                        features = feats,
                        fallbackChart = allChart.value,
                        daySeed = daySeed,
                        count = 25
                    )
                }

                if (built.isNotEmpty()) {
                    daily.value = built
                    if (lib.likes.isNotEmpty() || built.size >= 10) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                file.writeText(json.encodeToString(CachedDaily(daySeed, trigger.fingerprint, built)))
                            }
                        }
                    }
                } else {
                    daily.value = lib.playableDownloads(fb).shuffled(kotlin.random.Random(daySeed))
                }
            }
        }
        charts()
        scope.launch {
            audio.connected.drop(1).collect { online ->
                if (online) {
                    if (feed.value.items.isEmpty() || feed.value.issue != null) charts()
                    mixFeeds.filterValues { it.value.issue == R.string.offline }.keys.forEach { openMood(it, retry = true) }
                } else {
                    youtubeWarmupJob?.cancel()
                }
            }
        }
        scope.launch {
            combine(
                audio.connected,
                settings.prefs.map { it.autoUpdate }.distinctUntilChanged()
            ) { online, autoUpdate -> online to autoUpdate }.collect { (online, autoUpdate) ->
                if (online && autoUpdate && !autoUpdateChecked) {
                    autoUpdateChecked = true
                    delay(5_500L)
                    checkForUpdates(manual = false)
                }
            }
        }
        // Background mood/genre analysis for liked, recent & frequent songs
        scope.launch {
            delay(6_500L)
            audio.connected.collectLatest { online ->
                if (online) library.map { (it.likes + it.recent.take(25) + it.frequent.take(15)).distinctBy(Track::id) }
                    .distinctUntilChanged().conflate().collect { pool ->
                        if (pool.isNotEmpty()) analyzer.analyzeMissing(pool)
                    }
            }
        }
        // Track implicit Wave signals (quick skip / completion) & seamless infinite queue replenishment
        scope.launch {
            player.position.collect { pos ->
                if (!player.waveActive.value) return@collect
                val current = player.now.value.track ?: return@collect
                if (current.id == trackedWaveTrack?.id) {
                    if (pos.elapsed > trackedMaxElapsed) trackedMaxElapsed = pos.elapsed
                    if (pos.duration > 0) trackedDuration = pos.duration
                }
            }
        }
        scope.launch {
            player.now.collect { now ->
                if (!player.djActive.value) return@collect
                val cur = now.track ?: return@collect
                djPlayedKeys.add(canonicalTrackKey(cur))
                val matchingSet = djBlockByTrackId[cur.id]
                if (matchingSet != null && matchingSet.id != djState.value.currentSet?.id) {
                    val prev = djState.value.currentSet
                    djState.update { st ->
                        st.copy(
                            currentSet = matchingSet,
                            upcomingSet = if (st.upcomingSet?.id == matchingSet.id) null else st.upcomingSet,
                            setHistory = if (prev != null && st.setHistory.none { it.id == prev.id }) {
                                (listOf(prev) + st.setHistory).take(8)
                            } else st.setHistory
                        )
                    }
                }
                val remaining = now.queue.size - 1 - now.index
                if (remaining <= 2 && !djState.value.loading && !djState.value.replenishing) {
                    appendNextDjSet()
                } else if (djState.value.upcomingSet == null && djPrebuildJob?.isActive != true && !djState.value.loading) {
                    prebuildUpcomingDjSet()
                }
            }
        }
        scope.launch {
            player.now.collect { now ->
                if (!player.waveActive.value) {
                    trackedWaveTrack = null
                    trackedMaxElapsed = 0L
                    trackedDuration = 0L
                    return@collect
                }
                val current = now.track
                val prev = trackedWaveTrack
                if (prev != null && prev.id != current?.id) {
                    if (prev.id !in waveExplicitlyRated) {
                        val dur = trackedDuration.takeIf { it > 0 } ?: prev.duration
                        val elapsed = trackedMaxElapsed
                        when {
                            elapsed in 1_000L..14_999L && dur > 45_000L -> {
                                waveConsecutiveSkips++
                                val skippedArtist = mainArtist(prev.artist)
                                if (skippedArtist.isNotBlank()) {
                                    waveSessionSkippedArtists[skippedArtist] = (waveSessionSkippedArtists[skippedArtist] ?: 0) + 1
                                }
                                val skippedMoods = analyzer.quickFeatures(prev, trackFeatures.value).moodSet()
                                skippedMoods.forEach { m ->
                                    waveSessionSkippedMoods[m] = (waveSessionSkippedMoods[m] ?: 0.0) + 1.45
                                }
                                waveTrackSeedMap[prev.id]?.let { waveSessionSkippedSeeds.add(it) }
                                scope.launch { store.recordWaveFeedback(prev, rating = -1, disliked = false) }
                                // Immediately steer upcoming queue away from skipped artist/vibe
                                val upcoming = now.queue.drop(now.index + 1)
                                if (waveConsecutiveSkips >= 2) {
                                    waveConsecutiveSkips = 0
                                    resteerUpcomingWave()
                                } else if (skippedArtist.isNotBlank() && upcoming.size >= 4) {
                                    val pruned = upcoming.filterNot { mainArtist(it.artist) == skippedArtist }
                                    if (pruned.size >= 3 && pruned.size < upcoming.size) {
                                        player.replaceUpcoming(pruned)
                                        if (pruned.size <= 5) replenishWave()
                                    }
                                }
                            }
                            (dur > 0 && elapsed >= dur * 0.65) || elapsed >= 85_000L -> {
                                waveConsecutiveSkips = 0
                                pushPositiveWaveSeed(prev)
                                scope.launch { store.recordWaveFeedback(prev, rating = 1, disliked = false) }
                            }
                        }
                    }
                    trackedMaxElapsed = 0L
                    trackedDuration = 0L
                }
                if (current != null) {
                    trackedWaveTrack = current
                    val cKey = canonicalTrackKey(current)
                    wavePlayedKeys.add(cKey)
                    recordWaveRecentKey(cKey)
                    val remaining = now.queue.size - 1 - now.index
                    if (remaining <= 4 && !waveState.value.loading && waveReplenishJob?.isActive != true) {
                        replenishWave()
                    }
                }
            }
        }
    }
    override fun onCleared() { controller?.let(MediaController::releaseFuture) }
    fun notify(res: Int) { messages.tryEmit(res) }
    private fun problem() = if (audio.online()) R.string.network_error else R.string.offline

    fun charts(genre: String = feed.value.genre) {
        feedJob?.cancel()
        feed.value = Feed(genre)
        feedJob = scope.launch {
            val file = File(context.cacheDir,"chart-$genre.json")
            val (local, fresh) = withContext(Dispatchers.IO) {
                val songs = runCatching { json.decodeFromString<List<Track>>(file.readText()) }.getOrDefault(emptyList())
                songs to (System.currentTimeMillis() - file.lastModified() in 0..(20 * 60_000L))
            }
            if (local.isNotEmpty()) {
                feed.value = Feed(genre,local,false)
                if (genre == "all-music") allChart.value = local
            }
            try {
                if (!audio.online()) {
                    feed.value = Feed(genre,local,false,if(local.isEmpty()) R.string.offline else null)
                    return@launch
                }
                if (local.isNotEmpty() && fresh) delay(2_200L)
                val songs = catalog.charts(genre)
                ensureActive()
                if (songs.isEmpty()) throw java.io.IOException()
                if (genre == "all-music") allChart.value = songs
                feed.value = Feed(genre,songs,false)
                withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(songs)) } }
            } catch (e: Exception) {
                ensureActive()
                feed.value = Feed(genre,local,false,problem())
            }
        }
    }

    fun playDaily() {
        if (dailyPending.value) { playDailyJob?.cancel(); dailyPending.value=false; return }
        if (!audio.online()) {
            val saved = library.value.playableDownloads(waveFeedback.value)
            val order = daily.value.mapIndexed { i, t -> t.id to i }.toMap()
            val available = saved.sortedBy { order[it.id] ?: Int.MAX_VALUE }
            daily.value = available
            if (available.isEmpty()) notify(R.string.offline) else player.play(available)
            return
        }
        val picks = daily.value
        if (picks.isNotEmpty()) { player.play(picks); return }
        dailyPending.value = true
        val generation = player.queueGeneration
        playDailyJob = scope.launch {
            try {
                if (feed.value.issue != null) charts("all-music")
                val ready = withTimeoutOrNull(15000) {
                    combine(daily,feed) { songs,state -> songs to state.issue }
                        .first { (songs,issue) -> songs.isNotEmpty() || issue != null }.first
                }
                if (generation == player.queueGeneration) {
                    if (ready.isNullOrEmpty()) notify(problem()) else player.play(ready)
                }
            } finally { dailyPending.value=false }
        }
    }
    private fun mixKey(id: String) = when(id) {
        "pulse" -> "electronic"
        "rap" -> "hiphoprap"
        else -> id
    }

    fun mixState(id: String): StateFlow<Feed> {
        val key=mixKey(id)
        require(key in listOf("drive","calm","hiphoprap","electronic","pop","rock","danceedm","indie"))
        return mixFeeds.getOrPut(key) { MutableStateFlow(Feed(key)) }
    }

    fun openMood(id: String, retry: Boolean = false) {
        val key=mixKey(id)
        val state=mixState(key)
        if(mixLoads[key]?.isActive==true || (!retry && state.value.items.isNotEmpty())) return
        val target=mixFeeds.getValue(key)
        target.value=state.value.copy(loading=true,issue=null)
        mixLoads[key]=scope.launch {
            val file=File(context.cacheDir,"mix-$key.json")
            val (cached,fresh)=withContext(Dispatchers.IO) {
                val songs=runCatching { json.decodeFromString<List<Track>>(file.readText()) }.getOrDefault(emptyList())
                songs to (System.currentTimeMillis()-file.lastModified() in 0..3_600_000L)
            }
            if(cached.isNotEmpty()) {
                target.value=Feed(key,cached,false)
                if(!retry && fresh) return@launch
            }
            if(!audio.online()) {
                target.value=Feed(key,cached,false,if(cached.isEmpty()) R.string.offline else null)
                return@launch
            }
            try {
                val result=mixRequests.withPermit {
                    when(key) {
                        "drive" -> catalog.search("synthwave night drive",Source.SC,Kind.TRACK).mapNotNull(Hit::track)
                        "calm" -> catalog.search("ambient instrumental",Source.SC,Kind.TRACK).mapNotNull(Hit::track)
                        else -> catalog.charts(key)
                    }
                }
                ensureActive()
                val sorted=result.distinctBy(Track::id).sortedBy(Track::preview)
                if(sorted.isEmpty()) throw java.io.IOException()
                target.value=Feed(key,sorted,false)
                withContext(Dispatchers.IO) { runCatching { file.writeText(json.encodeToString(sorted)) } }
            } catch(e: Exception) {
                ensureActive()
                android.util.Log.w("Regalia","Could not refresh $key (${e.javaClass.simpleName})")
                target.value=Feed(key,cached,false,if(cached.isEmpty()) problem() else null)
            }
        }
    }

    private fun warmYoutube(includeSolver: Boolean = true) {
        if (!audio.online() || youtubeWarmupJob?.isActive == true) return
        youtubeWarmupJob = scope.launch(Dispatchers.IO) { catalog.warmYoutube(includeSolver) }
    }

    fun find(text: String = search.value.query, source: Source = search.value.source,
             kind: Kind = search.value.kind, submit: Boolean = false) {
        val previous=search.value
        if (submit && searchJob?.isActive == true && previous.query == text &&
            previous.source == source && previous.kind == kind) {
            // Enter can arrive during debounce or while the second catalogue is still loading.
            searchSubmit.complete(Unit)
            return
        }
        searchJob?.cancel()
        val term = text.trim()
        if (term.isEmpty() || source != Source.YT) youtubeWarmupJob?.cancel()
        val keep=term.isNotBlank() && previous.kind==kind && previous.source==source &&
            previous.query.isNotBlank() && (text.startsWith(previous.query) || previous.query.startsWith(text))
        val initial = SearchState(text,source,kind,hits=if(keep) previous.hits else emptyList(),loading = term.isNotBlank())
        search.value = initial
        if (term.isEmpty()) return
        val submitted = CompletableDeferred<Unit>()
        searchSubmit = submitted
        val immediate = submit || (previous.query.trim() == term && (previous.source != source || previous.kind != kind))
        searchJob = scope.launch {
            if (!immediate) withTimeoutOrNull(285) { submitted.await() }
            if (source == Source.YT) warmYoutube()
            try {
                val hits = catalog.search(term,source,kind) { partial ->
                    withContext(Dispatchers.Main.immediate) {
                        ensureActive()
                        search.value = initial.copy(hits=partial,loading=false)
                    }
                }
                ensureActive()
                search.value = initial.copy(hits=hits,loading=false)
                if (submit || submitted.isCompleted) store.search(term)
            } catch (e: Exception) {
                ensureActive()
                search.value = initial.copy(hits=emptyList(),loading=false,issue=problem())
            }
        }
    }
    suspend fun versions(song: Track,source: Source): List<Track> {
        val hits=catalog.search(recordingQuery(song),source,Kind.TRACK)
        return versionOptions(song,hits.mapNotNull(Hit::track))
    }
    fun rememberSearch() {
        val q = search.value.query.trim()
        if (q.isNotEmpty()) scope.launch { store.search(q) }
    }
    fun clearSearch() { scope.launch { store.dao.clearQueries() } }
    fun open(hit: Hit, push: Boolean = false) {
        if (push) {
            val prev = remote.value
            if (prev != null && (prev.hit.id != hit.id || prev.hit.kind != hit.kind || prev.hit.source != hit.source)) {
                remoteStack.add(prev)
            }
        } else {
            remoteStack.clear()
        }
        remoteJob?.cancel()
        remote.value = RemoteState(hit)
        remoteJob = scope.launch {
            try {
                val page = catalog.open(hit)
                ensureActive()
                remote.value = RemoteState(hit, page.tracks, false, title = hit.displayTitle(page.title.ifBlank { hit.name }), albums = page.albums)
            }
            catch (e: Exception) { ensureActive(); remote.value = RemoteState(hit, loading = false, issue = problem()) }
        }
    }
    fun openTrackArtist(song: Track, focusTrack: Track? = null, push: Boolean = false) {
        if (push) {
            val prev = remote.value
            if (prev != null && prev.sourceTrack?.id != song.id) {
                remoteStack.add(prev)
            }
        } else {
            remoteStack.clear()
        }
        remoteJob?.cancel()
        val displayArtist = youtubeArtistName(song.artist).ifBlank { song.artist }
        val placeholder = Hit(
            id = "artist-lookup:${song.id}",
            name = displayArtist,
            by = "",
            art = song.art,
            url = "",
            source = if (song.sc) Source.SC else Source.YT,
            kind = Kind.ARTIST
        )
        remote.value = RemoteState(placeholder, loading = true, sourceTrack = song, focusTrack = focusTrack)
        remoteJob = scope.launch {
            try {
                val artistHit = catalog.resolveArtist(song)
                ensureActive()
                if (artistHit == null) {
                    remote.value = RemoteState(
                        placeholder,
                        loading = false,
                        issue = if (audio.online()) R.string.artist_not_found else R.string.offline,
                        sourceTrack = song,
                        focusTrack = focusTrack
                    )
                    return@launch
                }
                remote.value = RemoteState(
                    artistHit, loading = true, title = artistHit.displayTitle(),
                    sourceTrack = song, focusTrack = focusTrack
                )
                val page = catalog.open(artistHit)
                ensureActive()
                val (tracks, targetId) = if (focusTrack != null) {
                    val idx = findTrackIndexOnArtistPage(page.tracks, focusTrack)
                    if (idx >= 0) page.tracks to page.tracks[idx].id
                    else (page.tracks + focusTrack) to focusTrack.id
                } else page.tracks to null
                remote.value = RemoteState(
                    artistHit, tracks, loading = false,
                    title = artistHit.displayTitle(page.title.ifBlank { artistHit.name }),
                    albums = page.albums,
                    focusTrackId = targetId,
                    sourceTrack = song,
                    focusTrack = focusTrack
                )
            } catch (e: Exception) {
                ensureActive()
                remote.value = RemoteState(
                    remote.value?.hit ?: placeholder,
                    loading = false,
                    issue = problem(),
                    sourceTrack = song,
                    focusTrack = focusTrack
                )
            }
        }
    }
    fun clearRemoteFocus() {
        val current = remote.value ?: return
        if (current.focusTrackId != null) remote.value = current.copy(focusTrackId = null)
    }
    fun retryRemote() {
        val page = remote.value ?: return
        if (page.hit.id.startsWith("artist-lookup:") && page.sourceTrack != null) {
            openTrackArtist(page.sourceTrack, page.focusTrack, push = canPopRemote())
        } else {
            open(page.hit, push = canPopRemote())
        }
    }
    fun canPopRemote(): Boolean = remoteStack.isNotEmpty()
    fun popRemote(): Boolean {
        if (remoteStack.isEmpty()) return false
        remoteJob?.cancel()
        remoteJob = null
        remote.value = remoteStack.removeAt(remoteStack.lastIndex)
        resumeRemoteLoad()
        return true
    }
    fun resumeRemoteLoad() {
        val page = remote.value ?: return
        if (page.loading && remoteJob?.isActive != true) {
            if (page.hit.id.startsWith("artist-lookup:") && page.sourceTrack != null) {
                openTrackArtist(page.sourceTrack, page.focusTrack, push = canPopRemote())
            } else {
                open(page.hit, push = true)
            }
        }
    }
    fun cancelRemoteLoad() {
        remoteJob?.cancel()
        remoteJob = null
    }
    fun lyrics(song: Track, retry: Boolean = false) {
        if (lyricId == song.id && !retry) return
        lyricId = song.id
        lyricJob?.cancel()
        words.value = Words()
        lyricJob = scope.launch {
            try {
                val loaded = catalog.lyrics(song)
                words.value = Words(loaded)
                player.activeLyrics.value = song.id to loaded
            }
            catch (e: Exception) { ensureActive(); words.value = Words(error=true) }
        }
    }
    fun like(track: Track) { scope.launch { store.like(track) } }

    fun quickTrackFeatures(track: Track): TrackFeatures =
        analyzer.quickFeatures(track, trackFeatures.value)

    private fun showWaveNotice(res: Int) {
        waveNoticeJob?.cancel()
        waveState.update { it.copy(feedbackNotice = res) }
        waveNoticeJob = scope.launch {
            delay(2200)
            waveState.update { if (it.feedbackNotice == res) it.copy(feedbackNotice = null) else it }
        }
    }

    private fun recordWaveRecentKey(key: String) {
        if (key.isBlank()) return
        waveRecentSessionKeys.remove(key)
        waveRecentSessionKeys.addLast(key)
        while (waveRecentSessionKeys.size > 80) waveRecentSessionKeys.removeFirst()
    }

    private fun pushPositiveWaveSeed(track: Track) {
        waveSessionPositiveSeeds.removeAll { it.id == track.id }
        waveSessionPositiveSeeds.addFirst(track)
        while (waveSessionPositiveSeeds.size > 6) waveSessionPositiveSeeds.removeLast()
    }

    private fun currentWaveProfile(
        lib: Library = library.value,
        fb: List<WaveFeedback> = waveFeedback.value,
        feats: Map<String, TrackFeatures> = trackFeatures.value
    ): TasteProfile {
        val recentPlayedAt = lib.rows.asSequence()
            .filter { it.lastPlay > 0L }
            .associate { canonicalTrackKey(it.track) to it.lastPlay }
        return SmartWaveEngine.buildTasteProfile(
            likes = lib.likes,
            recent = lib.recent,
            frequent = lib.frequent,
            feedback = fb,
            features = feats,
            recentPlayedAt = recentPlayedAt,
            sessionSkippedArtists = waveSessionSkippedArtists.toMap(),
            sessionSkippedSeeds = waveSessionSkippedSeeds.toSet(),
            signals = listeningSignals.value,
            coListen = coListenEdges.value,
            trackLookup = lib.byId,
            sessionSkippedMoods = waveSessionSkippedMoods.toMap()
        )
    }

    private suspend fun gatherWaveCandidates(
        config: WaveConfig,
        extraSeeds: List<Pair<Track, Double>> = emptyList(),
        fromSessionLike: Boolean = false
    ): List<WaveCandidate> = supervisorScope {
        val lib = library.value
        val fb = waveFeedback.value
        val sigs = listeningSignals.value
        val feats = trackFeatures.value
        val anchor = waveState.value.anchorTrack
        val profile = currentWaveProfile(lib, fb, feats)
        val rotationThreshold = (lib.likes.size + 6).coerceAtLeast(12)
        if (waveUsedSeedIds.size >= rotationThreshold) {
            val dropCount = waveUsedSeedIds.size / 2
            val iter = waveUsedSeedIds.iterator()
            repeat(dropCount) { if (iter.hasNext()) { iter.next(); iter.remove() } }
        }
        val selectedSeeds = SmartWaveEngine.selectSeeds(
            likes = lib.likes,
            recent = lib.recent,
            frequent = lib.frequent,
            feedback = fb,
            config = config,
            features = feats,
            count = 5,
            usedSeedIds = waveUsedSeedIds,
            sessionSeeds = waveSessionPositiveSeeds.toList(),
            signals = sigs,
            anchorTrack = anchor,
            vibe = profile.vibe
        )
        selectedSeeds.forEach { waveUsedSeedIds.add(it.first.id) }
        val seeds = (extraSeeds + selectedSeeds).distinctBy { it.first.id }.take(6)

        val candidates = mutableListOf<WaveCandidate>()
        val seedJobs = seeds.mapIndexed { idx, (seed, weight) ->
            val isExtra = extraSeeds.any { it.first.id == seed.id }
            val dual = idx < 2 || (anchor != null && seed.id == anchor.id)
            async {
                val related = runCatching { catalog.relatedHybrid(seed, dualSource = dual) }.getOrDefault(emptyList())
                related.map { track ->
                    WaveCandidate(
                        track = track,
                        seedTrack = seed,
                        seedWeight = weight,
                        fromSessionLike = fromSessionLike && isExtra
                    )
                }
            }
        }

        val moodJob = config.mood?.let { mood ->
            val topGenre = profile.genreAffinity.entries.maxByOrNull { it.value }?.key.orEmpty()
            val hints = profile.vibe?.topDisplayArtistsNow.orEmpty()
            async {
                runCatching { catalog.moodTracks(mood, topGenre, hints) }.getOrDefault(emptyList())
                    .map { WaveCandidate(track = it, seedWeight = 1.6, fromMoodQuery = true) }
            }
        }

        val artistExpandJob = if (seeds.isNotEmpty() && (config.character == WaveCharacter.FAMILIAR || anchor != null)) {
            val top = anchor ?: seeds.first().first
            async {
                runCatching { catalog.artistTopTracks(top.artist, !top.sc) }.getOrDefault(emptyList())
                    .map { WaveCandidate(track = it, seedTrack = top, seedWeight = 1.8, fromArtistExpand = true) }
            }
        } else null

        seedJobs.forEach { candidates.addAll(it.await()) }
        moodJob?.let { candidates.addAll(it.await()) }
        artistExpandJob?.let { candidates.addAll(it.await()) }

        // Inject in-vibe familiar favorites so DEFAULT Aura hits the ~25-30% golden ratio
        if (!config.hideLiked && config.character != WaveCharacter.UNFAMILIAR) {
            val nowMs = System.currentTimeMillis()
            val recentPlayed = lib.rows.associate { canonicalTrackKey(it.track) to it.lastPlay }
            val famPool = (lib.likes + lib.frequent).distinctBy(::canonicalTrackKey)
                .filter { t ->
                    if (!isEligibleWaveTrack(t) || t.local) return@filter false
                    val key = canonicalTrackKey(t)
                    val lp = recentPlayed[key] ?: 0L
                    lp <= 0L || (nowMs - lp) >= 4 * 3_600_000L
                }
                .take(36)
            candidates.addAll(famPool.map { WaveCandidate(track = it, seedWeight = 1.35) })
        }

        // 2-hop contextual graph expansion strictly inside the user's actual taste/language scene
        if (config.character != WaveCharacter.FAMILIAR) {
            val seedArtistKeys = seeds.mapTo(mutableSetOf()) { mainArtist(it.first.artist) }
            val hopCandidates = candidates
                .asSequence()
                .map { it.track }
                .filter { t ->
                    val a = mainArtist(t.artist)
                    t.id !in waveFailedIds &&
                        t.id !in profile.dislikedIds &&
                        a !in profile.topArtists &&
                        a !in seedArtistKeys &&
                        isEligibleWaveTrack(t)
                }
                .distinctBy { mainArtist(it.artist) }
                .shuffled()
                .take(2)
                .toList()
            val hopJobs = hopCandidates.map { hop ->
                async {
                    runCatching { catalog.relatedHybrid(hop) }.getOrDefault(emptyList())
                        .take(12)
                        .map { WaveCandidate(track = it, seedWeight = 1.15, fromExploration = true) }
                }
            }
            hopJobs.forEach { candidates.addAll(it.await()) }
        }

        // Cold-start ONLY fallback: never pollute an established user's Aura with global charts
        val hasPersonalHistory = lib.likes.isNotEmpty() || sigs.isNotEmpty() || lib.recent.isNotEmpty()
        if (!hasPersonalHistory && candidates.size < 8) {
            val fallbackPool = (allChart.value + feed.value.items).distinctBy(Track::id)
            candidates.addAll(fallbackPool.map { WaveCandidate(track = it, seedWeight = 0.8) })
        }
        if (candidates.size < 8 && config.character == WaveCharacter.FAMILIAR) {
            candidates.addAll(lib.likes.map { WaveCandidate(track = it, seedWeight = 1.2) })
        }
        val filtered = candidates.filterNot { it.track.id in waveFailedIds }
        filtered.forEach { cand ->
            cand.seedTrack?.id?.let { sid -> waveTrackSeedMap[cand.track.id] = sid }
        }
        filtered
    }

    private suspend fun offlineWave(lib: Library, config: WaveConfig): List<Track> = withContext(Dispatchers.Default) {
        val saved = lib.playableDownloads(store.waveFeedback.first(),
            config.hideLiked || config.character == WaveCharacter.UNFAMILIAR).shuffled()
        val ordered = when (config.character) {
            WaveCharacter.POPULAR -> saved.sortedByDescending(Track::plays)
            WaveCharacter.FAMILIAR -> {
                val familiar = (lib.likes + lib.recent).mapTo(mutableSetOf(), Track::id)
                saved.sortedByDescending { it.id in familiar }
            }
            else -> saved
        }
        val mood = config.mood ?: return@withContext ordered
        val features = trackFeatures.value
        val (matching, other) = ordered.partition { mood in analyzer.quickFeatures(it, features).moodSet() }
        matching + other
    }

    fun startMyWave(forceRefresh: Boolean = false) {
        if (!forceRefresh && (waveJob?.isActive == true ||
                (player.waveActive.value && player.now.value.queue.isNotEmpty()))) return
        waveJob?.cancel()
        waveReplenishJob?.cancel()
        if (forceRefresh) wavePlayedKeys.clear()
        val generation = player.queueGeneration
        waveState.update { it.copy(loading = true, replenishing = false, error = null) }
        waveJob = scope.launch {
            try {
                val config = waveState.value.config
                val raw = if (audio.online()) gatherWaveCandidates(config) else emptyList()
                ensureActive()
                if (!audio.online()) {
                    val lib = store.library.first()
                    val saved = offlineWave(lib, config)
                    if (generation != player.queueGeneration) {
                        waveState.update { it.copy(loading = false) }
                        return@launch
                    }
                    if (saved.isNotEmpty()) {
                        waveState.update { it.copy(loading = false, error = null, reasons = emptyMap()) }
                        player.playWave(saved)
                        return@launch
                    }
                    waveState.update { it.copy(loading = false, error = if (lib.downloads.isEmpty()) R.string.offline else R.string.wave_empty) }
                    return@launch
                }
                if (generation != player.queueGeneration) {
                    waveState.update { it.copy(loading = false) }
                    return@launch
                }
                val lib = library.value
                val fb = waveFeedback.value
                val feats = trackFeatures.value
                val profile = currentWaveProfile(lib, fb, feats)
                val cooldownKeys = waveRecentSessionKeys.toSet()
                val exclude = if (forceRefresh) cooldownKeys else wavePlayedKeys + cooldownKeys
                val picks = SmartWaveEngine.rankAndSample(
                    candidates = raw,
                    profile = profile,
                    config = config,
                    features = feats,
                    alreadyPlayedKeys = exclude,
                    count = 16,
                    anchorTrack = waveState.value.anchorTrack
                )
                val finalPicks = if (picks.isEmpty() && exclude.isNotEmpty()) {
                    SmartWaveEngine.rankAndSample(
                        candidates = raw,
                        profile = profile,
                        config = config,
                        features = feats,
                        alreadyPlayedKeys = emptySet(),
                        count = 16,
                        anchorTrack = waveState.value.anchorTrack
                    )
                } else picks
                if (finalPicks.isEmpty()) {
                    waveState.update { it.copy(loading = false, error = R.string.wave_empty) }
                    return@launch
                }
                val reasonMap = finalPicks.associate { it.track.id to it.reason }
                waveState.update { it.copy(loading = false, error = null, reasons = reasonMap) }
                player.playWave(finalPicks.map { it.track })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                waveState.update { it.copy(loading = false, error = problem()) }
            }
        }
    }

    private fun replenishWave() {
        if (waveReplenishJob?.isActive == true || !player.waveActive.value || !audio.online()) return
        val generation = player.queueGeneration
        waveReplenishJob = scope.launch {
            waveState.update { it.copy(replenishing = true) }
            try {
                val config = waveState.value.config
                val raw = gatherWaveCandidates(config)
                ensureActive()
                if (!audio.online() || generation != player.queueGeneration || !player.waveActive.value) return@launch
                val lib = library.value
                val fb = waveFeedback.value
                val feats = trackFeatures.value
                val profile = currentWaveProfile(lib, fb, feats)
                val nowQueue = player.now.value.queue
                val excludeKeys = wavePlayedKeys + waveRecentSessionKeys + nowQueue.map(::canonicalTrackKey)
                val recentArtists = nowQueue.takeLast(6).map { mainArtist(it.artist) }
                var picks = SmartWaveEngine.rankAndSample(
                    candidates = raw,
                    profile = profile,
                    config = config,
                    features = feats,
                    alreadyPlayedKeys = excludeKeys,
                    recentQueueArtists = recentArtists,
                    count = 12,
                    anchorTrack = waveState.value.anchorTrack
                )
                if (picks.isEmpty()) {
                    picks = SmartWaveEngine.rankAndSample(
                        candidates = raw,
                        profile = profile,
                        config = config,
                        features = feats,
                        alreadyPlayedKeys = nowQueue.mapTo(mutableSetOf(), ::canonicalTrackKey),
                        recentQueueArtists = recentArtists,
                        count = 12,
                        anchorTrack = waveState.value.anchorTrack
                    )
                }
                if (picks.isNotEmpty() && player.waveActive.value) {
                    val newReasons = waveState.value.reasons + picks.associate { it.track.id to it.reason }
                    waveState.update { it.copy(reasons = newReasons) }
                    player.append(picks.map { it.track })
                }
            } catch (_: CancellationException) {
            } catch (_: Exception) {
            } finally {
                if (isActive) waveState.update { it.copy(replenishing = false) }
            }
        }
    }

    private fun resteerUpcomingWave() {
        if (!player.waveActive.value) return
        waveReplenishJob?.cancel()
        val generation = player.queueGeneration
        waveReplenishJob = scope.launch {
            waveState.update { it.copy(replenishing = true) }
            try {
                val config = waveState.value.config
                if (!audio.online()) {
                    val saved = offlineWave(store.library.first(), config)
                    if (generation != player.queueGeneration || !player.waveActive.value) return@launch
                    val now = player.now.value
                    val played = now.queue.take(now.index + 1).mapTo(mutableSetOf(), ::canonicalTrackKey)
                    player.replaceUpcoming(saved.filterNot { canonicalTrackKey(it) in played })
                    waveState.update { it.copy(reasons = emptyMap()) }
                    return@launch
                }
                val raw = gatherWaveCandidates(config)
                ensureActive()
                if (generation != player.queueGeneration || !player.waveActive.value || !audio.online()) return@launch
                val lib = library.value
                val fb = waveFeedback.value
                val feats = trackFeatures.value
                val profile = currentWaveProfile(lib, fb, feats)
                val now = player.now.value
                val current = now.track
                val exclude = waveRecentSessionKeys.toSet() + setOfNotNull(current?.let(::canonicalTrackKey))
                val picks = SmartWaveEngine.rankAndSample(
                    candidates = raw,
                    profile = profile,
                    config = config,
                    features = feats,
                    alreadyPlayedKeys = exclude,
                    recentQueueArtists = listOfNotNull(current?.let { mainArtist(it.artist) }),
                    count = 14,
                    anchorTrack = waveState.value.anchorTrack
                )
                if (picks.isNotEmpty() && player.waveActive.value) {
                    val updatedReasons = waveState.value.reasons + picks.associate { it.track.id to it.reason }
                    waveState.update { it.copy(reasons = updatedReasons) }
                    player.replaceUpcoming(picks.map { it.track })
                    showWaveNotice(R.string.wave_resteering)
                }
            } catch (_: CancellationException) {
            } catch (_: Exception) {
            } finally {
                if (isActive) waveState.update { it.copy(replenishing = false) }
            }
        }
    }

    fun startAuraFromTrack(track: Track) {
        if (track.local) {
            startMyWave(forceRefresh = true)
            return
        }
        wavePlayedKeys.clear()
        waveSessionSkippedArtists.clear()
        waveSessionSkippedMoods.clear()
        waveSessionSkippedSeeds.clear()
        waveConsecutiveSkips = 0
        pushPositiveWaveSeed(track)
        waveState.update { it.copy(anchorTrack = track, error = null) }
        scope.launch { store.recordSignal(track, SignalType.MANUAL_PICK, fromAura = true) }
        startMyWave(forceRefresh = true)
    }

    fun clearAuraAnchor() {
        if (waveState.value.anchorTrack == null) return
        waveState.update { it.copy(anchorTrack = null) }
        if (player.waveActive.value) resteerUpcomingWave()
    }

    fun shiftWaveVibe() {
        wavePlayedKeys.clear()
        waveSessionSkippedArtists.clear()
        waveSessionSkippedMoods.clear()
        waveSessionSkippedSeeds.clear()
        waveConsecutiveSkips = 0
        waveState.update { it.copy(anchorTrack = null, error = null) }
        showWaveNotice(R.string.wave_vibe_shifted)
        startMyWave(forceRefresh = true)
    }

    fun updateWaveConfig(config: WaveConfig) {
        val prev = waveState.value.config
        if (prev == config) return
        waveState.update { it.copy(config = config, error = null) }
        scope.launch { settings.waveConfig(config) }
        if (waveState.value.loading) {
            startMyWave(forceRefresh = true)
            return
        }
        if (!player.waveActive.value) return
        resteerUpcomingWave()
    }

    fun waveLike(track: Track) {
        waveExplicitlyRated.add(track.id)
        waveConsecutiveSkips = 0
        pushPositiveWaveSeed(track)
        waveState.update { it.copy(pulseTime = System.currentTimeMillis(), pulsePositive = true) }
        showWaveNotice(R.string.wave_liked_notice)
        val generation = player.queueGeneration
        scope.launch {
            store.recordWaveFeedback(track, rating = 2, disliked = false)
            if (generation != player.queueGeneration || !player.waveActive.value || !audio.online()) return@launch
            try {
                val related = catalog.relatedHybrid(track, dualSource = true)
                ensureActive()
                if (generation != player.queueGeneration || !player.waveActive.value || !audio.online()) return@launch
                val config = waveState.value.config
                val lib = library.value
                val fb = waveFeedback.value
                val feats = trackFeatures.value
                val profile = currentWaveProfile(lib, fb, feats)
                val now = player.now.value
                val current = now.track
                val existingUpcoming = now.queue.drop(now.index + 1)
                val excluded = wavePlayedKeys +
                    setOfNotNull(current?.let(::canonicalTrackKey)) +
                    existingUpcoming.map(::canonicalTrackKey)
                val cands = related.map {
                    WaveCandidate(track = it, seedTrack = track, seedWeight = 2.0, fromSessionLike = true)
                }
                val injected = SmartWaveEngine.rankAndSample(
                    candidates = cands,
                    profile = profile,
                    config = config,
                    features = feats,
                    alreadyPlayedKeys = excluded,
                    recentQueueArtists = listOfNotNull(current?.let { mainArtist(it.artist) }) +
                        existingUpcoming.take(2).map { mainArtist(it.artist) },
                    count = 3
                )
                if (injected.isNotEmpty() && player.waveActive.value) {
                    val merged = existingUpcoming.toMutableList()
                    val slots = listOf(0, 2, 4)
                    injected.forEachIndexed { idx, pick ->
                        val insertAt = slots.getOrElse(idx) { merged.size }.coerceAtMost(merged.size)
                        merged.add(insertAt, pick.track)
                    }
                    val updatedReasons = waveState.value.reasons + injected.associate { it.track.id to it.reason }
                    waveState.update { it.copy(reasons = updatedReasons) }
                    player.replaceUpcoming(merged.take(22))
                }
            } catch (_: Exception) {
            }
        }
    }

    fun waveDislike(track: Track) {
        waveExplicitlyRated.add(track.id)
        val dislikedKey = canonicalTrackKey(track)
        val dislikedArtist = mainArtist(track.artist)
        analyzer.quickFeatures(track, trackFeatures.value).moodSet().forEach { m ->
            waveSessionSkippedMoods[m] = (waveSessionSkippedMoods[m] ?: 0.0) + 1.1
        }
        waveState.update { it.copy(pulseTime = System.currentTimeMillis(), pulsePositive = false) }
        showWaveNotice(R.string.wave_disliked_notice)
        val now = player.now.value
        val upcoming = now.queue.drop(now.index + 1)
        val pruned = upcoming.filterNot { item ->
            item.id == track.id ||
                canonicalTrackKey(item) == dislikedKey ||
                (dislikedArtist.isNotBlank() && mainArtist(item.artist) == dislikedArtist)
        }
        val current = now.track?.id == track.id
        val inWave = player.waveActive.value && current
        if (inWave && pruned.isEmpty()) {
            waveReplenishJob?.cancel()
            waveState.update { it.copy(replenishing = false) }
            player.stopWave()
        } else if (current) {
            if (inWave) player.replaceUpcoming(pruned)
            player.next()
        }
        val generation = player.queueGeneration
        scope.launch {
            store.recordWaveFeedback(track, rating = -2, disliked = true)
            if (!inWave || generation != player.queueGeneration) return@launch
            if (pruned.isEmpty()) startMyWave() else if (pruned.size < 6) replenishWave()
        }
    }

    fun unDislike(trackId: String) { scope.launch { store.unDislike(trackId) } }
    fun clearDislikes() { scope.launch { store.clearDislikes() } }
    fun resetWaveTaste() {
        wavePlayedKeys.clear()
        waveUsedSeedIds.clear()
        waveRecentSessionKeys.clear()
        waveSessionPositiveSeeds.clear()
        waveSessionSkippedArtists.clear()
        waveSessionSkippedMoods.clear()
        waveSessionSkippedSeeds.clear()
        waveTrackSeedMap.clear()
        waveFailedIds.clear()
        waveExplicitlyRated.clear()
        waveConsecutiveSkips = 0
        waveState.update { it.copy(anchorTrack = null) }
        scope.launch {
            store.resetWaveTaste()
            notify(R.string.wave_reset_done)
        }
    }
    fun playlist(name: String, songs: List<Track> = emptyList()) { scope.launch {
        store.create(name,songs)
        songs.take(5).forEach { store.recordSignal(it, SignalType.ADD_PLAYLIST) }
        notify(R.string.saved)
    } }
    fun add(id: String, song: Track) { scope.launch {
        store.add(id,song)
        store.recordSignal(song, SignalType.ADD_PLAYLIST)
        notify(R.string.saved)
    } }
    fun recordManualPick(track: Track) {
        scope.launch { store.recordSignal(track, SignalType.MANUAL_PICK) }
    }
    fun updateMix(id: String, edit: (Mix) -> Mix) { scope.launch { store.change(id,edit) } }
    fun delete(id: String) { scope.launch {
        store.dao.remove(id)
        val current=settings.look.first()
        if (id in current.pins) settings.appearance(current.copy(pins=current.pins-id))
    } }
    fun importLink(link: String) {
        if (importing.value) return
        importing.value = true
        scope.launch {
            try {
                val result = catalog.playlist(link)
                store.create(result.title,result.tracks)
                notify(R.string.import_ok)
            } catch (e: Exception) { ensureActive(); notify(R.string.import_failed) }
            finally { importing.value = false }
        }
    }
    fun download(list: List<Track>) {
        scope.launch {
            for (song in list.distinctBy(Track::id)) {
                if (song.id in library.value.downloads) continue
                store.recordSignal(song, SignalType.DOWNLOAD)
                audio.progress.first { it.size < 4 }
                audio.enqueue(song)
            }
        }
    }
    fun backup(uri: Uri, restore: Boolean) {
        scope.launch(Dispatchers.IO) {
            try {
                if (restore) {
                    val raw = checkNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(16384)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= 32 * 1024 * 1024)
                            out.write(buffer,0,n)
                        }
                        out.toString("UTF-8")
                    }
                    store.restore(raw)
                } else {
                    val raw = store.export()
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { it.write(raw) }
                }
                notify(if (restore) R.string.import_ok else R.string.backup_ok)
            } catch (e: Exception) { ensureActive(); notify(R.string.backup_failed) }
        }
    }
    fun refreshCache(clear: Boolean = false) { scope.launch {
        if (clear) { audio.clear(); notify(R.string.cache_done) }
        cache.value = audio.used()
    } }
    fun saveYoutubeCookies(cookie: String) {
        catalog.saveYoutubeCookies(cookie)
        youtubeSignedIn.value = catalog.youtubeSignedIn
        audio.clearForced()
        youtubeWarmupJob?.cancel()
        warmYoutube()
        val current = player.now.value
        val track = current.track
        scope.launch {
            if (track != null && !track.sc) store.dao.forget(track.id)
            notify(R.string.yt_sign_in_done)
            if (current.error != null && track != null && !track.sc) player.toggle()
        }
    }
    fun signOutYoutube() {
        youtubeWarmupJob?.cancel()
        catalog.clearYoutubeAuth()
        youtubeSignedIn.value = false
        audio.clearForced()
        notify(R.string.yt_signed_out)
    }
    fun loadSpotifyOverview(force: Boolean = false) {
        if (!spotify.signedIn.value) return
        if (spotifyOverviewJob?.isActive == true) return
        if (!force && spotifyOverview.value.items.isNotEmpty() && spotifyOverview.value.error == null) return
        spotifyOverview.value = spotifyOverview.value.copy(loading = true, error = null, authExpired = false)
        spotifyOverviewJob = scope.launch {
            try {
                val (profile, items) = spotify.client.libraryOverview()
                spotify.updateProfile(profile.displayName, profile.id)
                spotifyOverview.value = SpotifyOverviewState(profile = profile, items = items)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SpotifyAuthExpiredException) {
                logSpotify("overview failed: SpotifyAuthExpiredException")
                spotifyOverview.value = SpotifyOverviewState(error = R.string.spotify_auth_expired, authExpired = true)
            } catch (e: Exception) {
                logSpotify("overview failed: ${e.javaClass.simpleName}")
                spotifyOverview.value = SpotifyOverviewState(error = problem())
            }
        }
    }
    fun saveSpotifySession(session: SpotifyWebSession) {
        spotify.saveSession(session)
        notify(R.string.spotify_sign_in_done)
        loadSpotifyOverview(force = true)
    }
    fun signOutSpotify() {
        spotifyOverviewJob?.cancel()
        spotifyOverview.value = SpotifyOverviewState()
        spotify.signOut()
        notify(R.string.spotify_signed_out)
    }
    fun startSpotifyImport(targets: List<ImportTarget>, priority: ImportPriority) {
        spotify.startAccountImport(targets, priority)
    }
    fun importSpotifyLink(url: String, priority: ImportPriority = ImportPriority.YT_FIRST) {
        spotify.startPublicPlaylistImport(url, priority)
    }
    fun retrySpotifyUnmatched() {
        spotify.retryUnmatched()
    }
    fun resolveSpotifyManual(entry: UnmatchedTrack, track: Track) {
        scope.launch {
            spotify.resolveManually(entry, track)
            notify(R.string.saved)
        }
    }
    fun stopSpotifyImport() {
        spotify.stop()
    }
    fun dismissSpotifyReport() {
        spotify.dismissReport()
    }
    suspend fun searchTracks(query: String, source: Source): List<Track> =
        catalog.search(query, source, Kind.TRACK).mapNotNull(Hit::track)
    fun checkForUpdates(manual: Boolean = true) {
        if (!audio.online()) {
            if (manual) notify(R.string.offline)
            return
        }
        if (updateJob?.isActive == true && !manual) return
        if (manual) updateJob?.cancel()
        updateJob = scope.launch {
            updater.checkForUpdate(manual = manual, autoDownload = manual || prefs.value.autoUpdate)
        }
    }
    fun downloadUpdate() {
        val release = updateState.value.release ?: return
        if (updateJob?.isActive == true) return
        if (!audio.online()) {
            notify(R.string.offline)
            return
        }
        updateJob = scope.launch { updater.downloadRelease(release) }
    }
    fun installUpdate(activityContext: Context) {
        when (updater.installApk(activityContext)) {
            InstallOutcome.NeedsPermission -> notify(R.string.update_permission_hint)
            InstallOutcome.MissingFile, InstallOutcome.Failed -> notify(R.string.update_install_failed)
            InstallOutcome.Launched -> Unit
        }
    }
    fun resumePendingInstallIfPermitted(activityContext: Context) {
        if (updateState.value.pendingInstallAfterPermission &&
            activityContext.packageManager.canRequestPackageInstalls()
        ) {
            installUpdate(activityContext)
        }
    }
    fun dismissUpdatePrompt() {
        updateState.value.release?.tag?.let { updater.dismissPrompt(it) }
    }
    fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_EXPAND_PLAYER, false)) {
            intent.removeExtra(EXTRA_EXPAND_PLAYER)
            navCommands.tryEmit(NavCommand.ExpandPlayer)
            return
        }
        if (intent.getBooleanExtra(EXTRA_START_WAVE, false)) {
            intent.removeExtra(EXTRA_START_WAVE)
            startMyWave()
            navCommands.tryEmit(NavCommand.OpenWave)
            return
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_STATS, false)) {
            intent.removeExtra(EXTRA_OPEN_STATS)
            navCommands.tryEmit(NavCommand.OpenStats)
            return
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_WIDGET_STUDIO, false)) {
            intent.removeExtra(EXTRA_OPEN_WIDGET_STUDIO)
            navCommands.tryEmit(NavCommand.OpenWidgets)
            return
        }
        val action = intent.action ?: return
        if (action == Intent.ACTION_VIEW) {
            val uri = intent.data
            val mime = intent.type.orEmpty()
            val scheme = uri?.scheme?.lowercase().orEmpty()
            if (uri != null && (mime.startsWith("audio/") || scheme == "content" || scheme == "file")) {
                scope.launch {
                    val track = localAudio.trackFromUri(uri)
                    if (track != null) {
                        player.play(listOf(track))
                        navCommands.tryEmit(NavCommand.ExpandPlayer)
                    } else {
                        notify(R.string.link_unsupported)
                    }
                }
                return
            }
        }
        val raw = when (action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Intent.ACTION_VIEW -> intent.dataString.orEmpty()
            else -> return
        }.trim()
        if (raw.isEmpty()) return
        val parsed = parseIncomingLink(raw) ?: return
        intent.action = null
        scope.launch {
            notify(R.string.link_opening)
            try {
                resolveAndOpenLink(parsed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify(R.string.link_unsupported)
            }
        }
    }

    private suspend fun resolveAndOpenLink(link: IncomingLink) {
        when (link) {
            is IncomingLink.SoundCloud -> {
                when (val res = catalog.resolveExternalSoundCloud(link.url)) {
                    is Catalog.ExternalResolution.SingleTrack -> {
                        player.play(listOf(res.track))
                        navCommands.tryEmit(NavCommand.ExpandPlayer)
                    }
                    is Catalog.ExternalResolution.Collection -> {
                        open(res.hit)
                        navCommands.tryEmit(NavCommand.OpenRemote)
                    }
                }
            }
            is IncomingLink.YoutubeTrack -> {
                val track = catalog.resolveYoutubeTrack(link.url, link.videoId)
                player.play(listOf(track))
                navCommands.tryEmit(NavCommand.ExpandPlayer)
            }
            is IncomingLink.YoutubePlaylist -> {
                open(Hit(link.listId, "YouTube Playlist", "", "", link.url, Source.YT, Kind.PLAYLIST))
                navCommands.tryEmit(NavCommand.OpenRemote)
            }
            is IncomingLink.YoutubeArtist -> {
                open(Hit(link.url, "YouTube Artist", "", "", link.url, Source.YT, Kind.ARTIST))
                navCommands.tryEmit(NavCommand.OpenRemote)
            }
            is IncomingLink.SpotifyShort -> {
                val resolvedUrl = spotify.client.resolveShortLink(link.url)
                val target = parseIncomingLink(resolvedUrl)
                    ?: throw IllegalArgumentException("Unresolved Spotify short link")
                if (target is IncomingLink.SpotifyShort) {
                    throw IllegalArgumentException("Circular Spotify redirect")
                }
                resolveAndOpenLink(target)
            }
            is IncomingLink.SpotifyPlaylist -> {
                importSpotifyLink(link.url)
                navCommands.tryEmit(NavCommand.OpenSpotifyImport)
            }
            is IncomingLink.SpotifyTrack -> {
                val meta = spotify.client.fetchPublicEntityMeta("track", link.trackId)
                    ?: throw IllegalStateException("No Spotify track metadata")
                val query = "${meta.second} ${meta.first}".trim()
                val match = searchTracks(query, Source.YT).firstOrNull()
                    ?: searchTracks(query, Source.SC).firstOrNull()
                    ?: throw IllegalStateException("No matching track found")
                player.play(listOf(match))
                navCommands.tryEmit(NavCommand.ExpandPlayer)
            }
            is IncomingLink.SpotifyAlbum -> {
                val meta = spotify.client.fetchPublicEntityMeta("album", link.albumId)
                    ?: throw IllegalStateException("No Spotify album metadata")
                val query = "${meta.second} ${meta.first}".trim()
                val albumHit = catalog.search(query, Source.YT, Kind.ALBUM).firstOrNull()
                    ?: catalog.search(query, Source.SC, Kind.ALBUM).firstOrNull()
                if (albumHit != null) {
                    open(albumHit)
                    navCommands.tryEmit(NavCommand.OpenRemote)
                } else {
                    val tracks = searchTracks(query, Source.YT).ifEmpty { searchTracks(query, Source.SC) }
                    if (tracks.isNotEmpty()) {
                        player.play(tracks)
                        navCommands.tryEmit(NavCommand.ExpandPlayer)
                    } else throw IllegalStateException("Album not found")
                }
            }
            is IncomingLink.SpotifyArtist -> {
                val meta = spotify.client.fetchPublicEntityMeta("artist", link.artistId)
                    ?: throw IllegalStateException("No Spotify artist metadata")
                val artistHit = catalog.search(meta.first, Source.YT, Kind.ARTIST).firstOrNull()
                    ?: catalog.search(meta.first, Source.SC, Kind.ARTIST).firstOrNull()
                    ?: throw IllegalStateException("Artist not found")
                open(artistHit)
                navCommands.tryEmit(NavCommand.OpenRemote)
            }
        }
    }

    private fun isRussianLocale(): Boolean {
        val lang = java.util.Locale.getDefault().language.lowercase()
        return lang.startsWith("ru") || lang.startsWith("uk") || lang.startsWith("be")
    }

    fun toggleDjAutoMix(enabled: Boolean) {
        player.djAutoMixOverride.value = enabled
        djState.update { it.copy(autoMixEnabled = enabled) }
    }

    fun mixNow() {
        val triggered = player.mixNow()
        if (triggered && player.djActive.value) {
            val now = player.now.value
            val remaining = now.queue.size - 1 - now.index
            if (remaining <= 1 && !djState.value.replenishing) {
                appendNextDjSet()
            }
        }
    }

    fun playWithDjOrder(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        scope.launch {
            val ordered = withContext(Dispatchers.Default) {
                HarmonicOrdering.orderForDjMix(
                    tracks = tracks,
                    features = trackFeatures.value,
                    profiles = mixProfiles.value
                )
            }
            if (prefs.value.crossfadeMode == CrossfadeMode.OFF) {
                settings.crossfadeMode(CrossfadeMode.SMART)
            }
            player.play(ordered, 0)
            notify(R.string.dj_order_applied)
        }
    }

    private fun recordAnchorArtist(track: Track?) {
        val artist = track?.let { mainArtist(it.artist) }.orEmpty()
        if (artist.isBlank()) return
        djRecentAnchorArtists.remove(artist)
        djRecentAnchorArtists.addLast(artist)
        while (djRecentAnchorArtists.size > 6) djRecentAnchorArtists.removeFirst()
    }

    fun startDj(forceRestart: Boolean = false) {
        if (!forceRestart && player.djActive.value && djState.value.currentSet != null) return
        if (djJob?.isActive == true && !forceRestart) return
        djJob?.cancel()
        djPrebuildJob?.cancel()
        djAnalyzeJob?.cancel()
        if (forceRestart) {
            djPlayedKeys.clear()
            djKindHistory.clear()
            djBlockByTrackId.clear()
            djRecentAnchorArtists.clear()
            djActiveAnchor = null
            djActiveReservePool = emptyList()
            djActiveRequest = null
            djSetCounter = 0
        } else {
            djActiveAnchor = null
            djActiveRequest = null
            djActiveReservePool = emptyList()
        }
        djState.update { it.copy(loading = true, switching = false, error = null) }
        djJob = scope.launch {
            try {
                // Always start fresh set from a new anchor track selected from user library/vibe
                val built = buildDjSetBlock(
                    request = null,
                    explicitAnchor = null,
                    lastTrack = null,
                    includeAnchorFirst = true,
                    isPivot = false,
                    isContinuation = false
                )
                val block = built.block
                if (block.tracks.isEmpty()) {
                    djState.update { it.copy(loading = false, error = R.string.dj_empty_error) }
                    return@launch
                }
                djActiveAnchor = block.anchorTrack ?: block.tracks.firstOrNull()
                djActiveReservePool = built.reserve
                djActiveRequest = null
                recordAnchorArtist(djActiveAnchor)
                registerDjBlock(block)
                djState.update {
                    it.copy(
                        loading = false,
                        switching = false,
                        error = null,
                        currentSet = block,
                        upcomingSet = null,
                        activeRequest = null
                    )
                }
                player.djAutoMixOverride.value = djState.value.autoMixEnabled
                player.playDj(block.tracks, 0)
                launchDjBackgroundAnalysis(block)
                prebuildUpcomingDjSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                djState.update { it.copy(loading = false, switching = false, error = problem()) }
            }
        }
    }

    fun startDjFromTrack(anchor: Track) {
        djJob?.cancel()
        djPrebuildJob?.cancel()
        djAnalyzeJob?.cancel()
        val wasDjActive = player.djActive.value
        val prevSet = djState.value.currentSet
        djActiveAnchor = anchor
        djActiveRequest = null
        djActiveReservePool = emptyList()
        recordAnchorArtist(anchor)
        djState.update {
            it.copy(
                loading = !wasDjActive,
                switching = wasDjActive,
                error = null,
                activeRequest = null
            )
        }
        djJob = scope.launch {
            try {
                val built = buildDjSetBlock(
                    request = null,
                    explicitAnchor = anchor,
                    lastTrack = null,
                    includeAnchorFirst = true,
                    isPivot = false,
                    isContinuation = false
                )
                val block = built.block
                if (block.tracks.isEmpty()) {
                    djState.update { it.copy(loading = false, switching = false, error = R.string.dj_empty_error) }
                    return@launch
                }
                djActiveAnchor = block.anchorTrack ?: anchor
                djActiveReservePool = built.reserve
                registerDjBlock(block)
                djState.update { st ->
                    st.copy(
                        loading = false,
                        switching = false,
                        error = null,
                        currentSet = block,
                        upcomingSet = null,
                        activeRequest = null,
                        setHistory = if (prevSet != null && st.setHistory.none { it.id == prevSet.id }) {
                            (listOf(prevSet) + st.setHistory).take(8)
                        } else st.setHistory
                    )
                }
                player.djAutoMixOverride.value = djState.value.autoMixEnabled
                if (wasDjActive && player.now.value.playing) {
                    player.switchDjQueue(block.tracks, 0, smoothMs = 2_000L)
                } else {
                    player.playDj(block.tracks, 0)
                }
                launchDjBackgroundAnalysis(block)
                prebuildUpcomingDjSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                djState.update { it.copy(loading = false, switching = false, error = problem()) }
            }
        }
    }

    fun switchDjSet() {
        if (djState.value.switching) return
        val prevSet = djState.value.currentSet
        djJob?.cancel()
        djPrebuildJob?.cancel()
        djAnalyzeJob?.cancel()
        djState.update { it.copy(switching = true, error = null) }
        djJob = scope.launch {
            try {
                // Deliberately pivot to a DIFFERENT sonic cluster/anchor
                val built = buildDjSetBlock(
                    request = null,
                    explicitAnchor = null,
                    lastTrack = null,
                    includeAnchorFirst = true,
                    isPivot = true,
                    isContinuation = false,
                    previousSet = prevSet
                )
                val block = built.block
                if (block.tracks.isEmpty()) {
                    djState.update { it.copy(switching = false, error = R.string.dj_empty_error) }
                    return@launch
                }
                djActiveAnchor = block.anchorTrack ?: block.tracks.firstOrNull()
                djActiveReservePool = built.reserve
                djActiveRequest = null
                recordAnchorArtist(djActiveAnchor)
                registerDjBlock(block)
                djState.update { st ->
                    st.copy(
                        loading = false,
                        switching = false,
                        error = null,
                        currentSet = block,
                        upcomingSet = null,
                        activeRequest = null,
                        setHistory = if (prevSet != null && st.setHistory.none { it.id == prevSet.id }) {
                            (listOf(prevSet) + st.setHistory).take(8)
                        } else st.setHistory
                    )
                }
                player.djAutoMixOverride.value = djState.value.autoMixEnabled
                player.switchDjQueue(block.tracks, 0, smoothMs = 2_000L)
                launchDjBackgroundAnalysis(block)
                prebuildUpcomingDjSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                djState.update { it.copy(switching = false, error = problem()) }
            }
        }
    }

    fun requestDjVibe(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return
        val parsed = DjRequestParser.parse(trimmed)
        djJob?.cancel()
        djPrebuildJob?.cancel()
        djAnalyzeJob?.cancel()
        val prevSet = djState.value.currentSet
        djState.update { it.copy(switching = true, error = null, activeRequest = trimmed) }
        djJob = scope.launch {
            try {
                val built = buildDjSetBlock(
                    request = parsed,
                    explicitAnchor = null,
                    lastTrack = null,
                    includeAnchorFirst = false,
                    isPivot = false,
                    isContinuation = false,
                    previousSet = prevSet
                )
                val block = built.block
                if (block.tracks.isEmpty()) {
                    djState.update { it.copy(switching = false, error = R.string.dj_empty_error) }
                    return@launch
                }
                djActiveAnchor = block.anchorTrack ?: block.tracks.firstOrNull()
                djActiveReservePool = built.reserve
                djActiveRequest = parsed
                recordAnchorArtist(djActiveAnchor)
                registerDjBlock(block)
                djState.update { st ->
                    st.copy(
                        loading = false,
                        switching = false,
                        error = null,
                        currentSet = block,
                        upcomingSet = null,
                        activeRequest = trimmed,
                        setHistory = if (prevSet != null && st.setHistory.none { it.id == prevSet.id }) {
                            (listOf(prevSet) + st.setHistory).take(8)
                        } else st.setHistory
                    )
                }
                player.djAutoMixOverride.value = djState.value.autoMixEnabled
                player.switchDjQueue(block.tracks, 0, smoothMs = 2_000L)
                launchDjBackgroundAnalysis(block)
                prebuildUpcomingDjSet()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                djState.update { it.copy(switching = false, error = problem()) }
            }
        }
    }

    private fun registerDjBlock(block: DjSetBlock) {
        djKindHistory += block.kind
        block.tracks.forEach { t ->
            djBlockByTrackId[t.id] = block
            djPlayedKeys.add(canonicalTrackKey(t))
        }
    }

    private fun launchDjBackgroundAnalysis(block: DjSetBlock) {
        djAnalyzeJob?.cancel()
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm?.isPowerSaveMode == true) return
        val setId = block.id
        val initialTracks = block.tracks.take(3)
        val reserveTracks = djActiveReservePool.take(2).map { it.track }
        djAnalyzeJob = scope.launch(Dispatchers.IO) {
            // Give ExoPlayer full network & decoder priority for instant first-track start
            delay(1_500L)
            val allTargets = (initialTracks + reserveTracks).distinctBy(Track::id)
            var analyzedCount = 0
            var refinedOnce = false
            for (t in allTargets) {
                ensureActive()
                val existing = mixProfiles.value[t.id] ?: mixAnalyzer.peek(t.id)
                if (existing?.hasRealAudio == true) {
                    analyzedCount++
                } else {
                    val bpmHint = trackFeatures.value[t.id]?.bpm ?: 0
                    runCatching { mixAnalyzer.getOrAnalyze(t, t.duration, bpmHint) }
                    analyzedCount++
                }
                // Refine once the current set tracks (or first 4) are analyzed, and once more after reserve finishes
                val readyForFirstRefine = !refinedOnce && analyzedCount >= minOf(4, initialTracks.size)
                val readyForFinalRefine = analyzedCount == allTargets.size && allTargets.size > initialTracks.size
                if (readyForFirstRefine || readyForFinalRefine) {
                    if (readyForFirstRefine) refinedOnce = true
                    refineActiveDjQueueWithProfiles(setId)
                }
            }
        }
    }

    private suspend fun refineActiveDjQueueWithProfiles(setId: String) {
        withContext(Dispatchers.Main.immediate) {
            if (!player.djActive.value) return@withContext
            val curSet = djState.value.currentSet ?: return@withContext
            if (curSet.id != setId) return@withContext
            val mixSt = player.smartMixState.value
            if (mixSt.active || mixSt.armed) return@withContext

            val now = player.now.value
            val curTrack = now.track ?: return@withContext
            val curIdxInSet = curSet.tracks.indexOfFirst { it.id == curTrack.id }
            if (curIdxInSet < 0) return@withContext

            val playedPrefix = curSet.tracks.take(curIdxInSet + 1)
            val unplayedTail = curSet.tracks.drop(curIdxInSet + 1)
            if (unplayedTail.isEmpty()) return@withContext

            val profs = mixProfiles.value.toMutableMap()
            for (t in (curSet.tracks + djActiveReservePool.map { it.track })) {
                if (profs[t.id]?.hasRealAudio != true) {
                    mixAnalyzer.peek(t.id)?.let { profs[t.id] = it }
                }
            }
            val feats = trackFeatures.value

            // Only allow reserve promotion if those reserve tracks actually have real audio profiles
            val unplayedIds = unplayedTail.mapTo(mutableSetOf()) { it.id }
            val playedKeys = (djPlayedKeys - unplayedTail.map(::canonicalTrackKey).toSet())
            val reserveWithAudio = djActiveReservePool.filter { cand ->
                cand.track.id !in unplayedIds &&
                    canonicalTrackKey(cand.track) !in playedKeys &&
                    profs[cand.track.id]?.hasRealAudio == true
            }

            val selection = withContext(Dispatchers.Default) {
                if (reserveWithAudio.isEmpty()) {
                    DjSetSelection(
                        tracks = HarmonicOrdering.orderForDjMix(
                            tracks = unplayedTail,
                            features = feats,
                            profiles = profs,
                            startTrack = curTrack
                        ),
                        reserve = djActiveReservePool
                    )
                } else {
                    val combined = unplayedTail.map { DjCandidate(it, isFamiliar = true, baseRelevance = 1.5) } + reserveWithAudio
                    val (famCands, discCands) = combined.partition { it.isFamiliar }
                    DjSessionPlanner.selectAndOrderSet(
                        anchor = djActiveAnchor ?: curTrack,
                        familiarCandidates = famCands,
                        discoveryCandidates = discCands,
                        targetCount = unplayedTail.size,
                        familiarTargetRatio = if (djActiveRequest != null) 0.5f else 0.6f,
                        features = feats,
                        profiles = profs,
                        request = djActiveRequest,
                        excludeKeys = playedKeys,
                        lastPlayedTrack = curTrack,
                        includeAnchorFirst = false
                    )
                }
            }

            val reorderedTail = selection.tracks
            if (reorderedTail.isEmpty()) return@withContext

            val nextChanged = reorderedTail.map { it.id } != unplayedTail.map { it.id }
            val updatedSetTracks = playedPrefix + reorderedTail
            val updatedBpmSum = DjSessionPlanner.formatBpmSummary(updatedSetTracks, feats, profs)
            val updatedCopy = DjSessionPlanner.buildHostCopy(
                kind = curSet.kind,
                isRussian = isRussianLocale(),
                artistName = null,
                dayPart = dayPartOf(System.currentTimeMillis()),
                mood = djActiveRequest?.moods?.firstOrNull(),
                bpmSummary = updatedBpmSum,
                prompt = curSet.prompt,
                setNumber = curSet.setNumber,
                anchorTrack = curSet.anchorTrack
            )
            val updatedBlock = curSet.copy(
                tracks = updatedSetTracks,
                bpmSummary = updatedBpmSum,
                commentary = if (curSet.kind == DjSetKind.CURRENT_VIBE || curSet.kind == DjSetKind.USER_REQUEST) updatedCopy.second else curSet.commentary
            )

            // Re-check transition safety right before mutating ExoPlayer queue
            val applied = if (nextChanged) {
                player.updateDjUpcoming(reorderedTail)
            } else true

            if (applied) {
                updatedSetTracks.forEach { djBlockByTrackId[it.id] = updatedBlock }
                djState.update { st ->
                    if (st.currentSet?.id == setId) st.copy(currentSet = updatedBlock) else st
                }
            }
        }
    }

    private fun prebuildUpcomingDjSet() {
        if (djPrebuildJob?.isActive == true) return
        djPrebuildJob = scope.launch {
            runCatching {
                val last = djState.value.currentSet?.tracks?.lastOrNull() ?: player.now.value.track
                val built = buildDjSetBlock(
                    request = djActiveRequest,
                    explicitAnchor = djActiveAnchor,
                    lastTrack = last,
                    includeAnchorFirst = false,
                    isPivot = false,
                    isContinuation = true,
                    markKind = false
                )
                if (built.block.tracks.isNotEmpty()) {
                    djState.update { it.copy(upcomingSet = built.block) }
                }
            }
        }
    }

    private fun appendNextDjSet() {
        if (djState.value.replenishing) return
        djState.update { it.copy(replenishing = true) }
        scope.launch {
            try {
                val ready = djState.value.upcomingSet
                val block = if (ready != null && ready.tracks.isNotEmpty()) ready
                else buildDjSetBlock(
                    request = djActiveRequest,
                    explicitAnchor = djActiveAnchor,
                    lastTrack = player.now.value.queue.lastOrNull(),
                    includeAnchorFirst = false,
                    isPivot = false,
                    isContinuation = true
                ).block
                if (block.tracks.isNotEmpty() && player.djActive.value) {
                    registerDjBlock(block)
                    player.append(block.tracks)
                    djState.update { it.copy(upcomingSet = null) }
                    launchDjBackgroundAnalysis(block)
                    prebuildUpcomingDjSet()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep playback undisturbed on replenish failure
            } finally {
                djState.update { it.copy(replenishing = false) }
            }
        }
    }

    private data class BuiltDjSet(val block: DjSetBlock, val reserve: List<DjCandidate>)

    private suspend fun buildDjSetBlock(
        request: DjRequest?,
        explicitAnchor: Track? = null,
        lastTrack: Track? = null,
        includeAnchorFirst: Boolean = false,
        isPivot: Boolean = false,
        isContinuation: Boolean = false,
        previousSet: DjSetBlock? = null,
        markKind: Boolean = true
    ): BuiltDjSet {
        val lib = library.value
        val fb = waveFeedback.value
        val feats = trackFeatures.value
        val profs = mixProfiles.value
        val online = audio.online()
        val dislikedIds = fb.filter { it.disliked }.mapTo(mutableSetOf()) { it.trackId }
        val dislikedKeys = fb.filter { it.disliked }.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
        val excludeKeys = djPlayedKeys.toMutableSet().apply { addAll(dislikedKeys) }
        val profile = withContext(Dispatchers.Default) { currentWaveProfile(lib, fb, feats) }
        val dayPart = dayPartOf(System.currentTimeMillis())

        // Compute avoidance hints when pivoting to a genuinely DIFFERENT cluster
        val avoidArtists = if (isPivot) {
            (djRecentAnchorArtists + previousSet?.tracks.orEmpty().map { mainArtist(it.artist) }).filter(String::isNotBlank).toSet()
        } else djRecentAnchorArtists.toSet()
        val avoidGenres = if (isPivot && previousSet != null) {
            previousSet.tracks.mapNotNull { t -> feats[t.id]?.genre?.takeIf(String::isNotBlank) ?: t.genre.takeIf(String::isNotBlank) }.toSet()
        } else emptySet()
        val avoidBpmCenter = if (isPivot && previousSet != null) {
            val bpms = previousSet.tracks.map { HarmonicOrdering.resolveBpm(it, feats, profs) }.filter { it in 45f..220f }
            if (bpms.isNotEmpty()) bpms.average().toFloat() else 0f
        } else 0f
        val avoidMood = if (isPivot && previousSet != null) {
            previousSet.tracks.flatMap { t -> (feats[t.id] ?: SmartWaveEngine.quickFeatureOf(t)).moodSet() }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        } else null

        val kind = when {
            request != null -> DjSetKind.USER_REQUEST
            isPivot -> DjSetKind.ENERGY_SHIFT
            else -> DjSetKind.CURRENT_VIBE
        }

        // Offline mode: cluster eligible local/downloaded tracks cleanly
        if (!online) {
            val offlinePool = (lib.playableDownloads(fb) + localTracks.value).distinctBy(Track::id)
            val anchor = explicitAnchor
                ?: if (isContinuation && djActiveAnchor != null) djActiveAnchor
                else offlinePool.filter { isEligibleDjTrack(it) && canonicalTrackKey(it) !in excludeKeys }
                    .ifEmpty { offlinePool }
                    .randomOrNull()
            val selection = withContext(Dispatchers.Default) {
                DjSessionPlanner.selectAndOrderSet(
                    anchor = anchor,
                    familiarCandidates = offlinePool.map { DjCandidate(it, isFamiliar = true) },
                    discoveryCandidates = emptyList(),
                    targetCount = 6,
                    familiarTargetRatio = 1f,
                    features = feats,
                    profiles = profs,
                    tasteProfile = profile,
                    request = request,
                    excludeKeys = excludeKeys,
                    lastPlayedTrack = lastTrack,
                    includeAnchorFirst = includeAnchorFirst && anchor != null
                )
            }
            val chosen = selection.tracks.ifEmpty { offlinePool.shuffled().take(5) }
            val num = if (markKind) ++djSetCounter else djSetCounter + 1
            val bpmSum = DjSessionPlanner.formatBpmSummary(chosen, feats, profs)
            val (title, commentary) = DjSessionPlanner.buildHostCopy(
                kind = kind,
                isRussian = isRussianLocale(),
                artistName = request?.artistHint,
                dayPart = dayPart,
                mood = request?.moods?.firstOrNull(),
                bpmSummary = bpmSum,
                prompt = request?.rawPrompt,
                setNumber = num,
                anchorTrack = if (kind == DjSetKind.CURRENT_VIBE) anchor else null
            )
            return BuiltDjSet(
                block = DjSetBlock(
                    id = "dj-$num-${System.currentTimeMillis()}",
                    setNumber = num,
                    kind = kind,
                    title = title,
                    commentary = commentary,
                    tracks = chosen,
                    bpmSummary = bpmSum,
                    prompt = request?.rawPrompt,
                    anchorTrack = anchor
                ),
                reserve = selection.reserve
            )
        }

        val familiarCandidates = mutableListOf<DjCandidate>()
        val discoveryCandidates = mutableListOf<DjCandidate>()
        var chosenAnchor: Track? = null
        var familiarRatio = 0.6f

        if (request != null) {
            familiarRatio = when {
                request.familiarBias > 0.3f -> 0.85f
                request.familiarBias < -0.3f -> 0.15f
                else -> 0.45f
            }
            val libPool = (lib.likes + lib.recent + lib.frequent + lib.playableDownloads(fb) + localTracks.value)
                .distinctBy(Track::id)
                .filterNot { it.id in dislikedIds }
            val libMatches = libPool.filter { t ->
                if (!isEligibleDjTrack(t, allowRemix = request.allowRemix, allowInstrumental = request.instrumentalOnly, allowSlowSpeed = request.allowSlowSpeed)) {
                    return@filter false
                }
                val f = quickTrackFeatures(t)
                val moodOk = request.moods.isEmpty() || f.moodSet().any { it in request.moods }
                val artistOk = request.artistHint == null || normalized(t.artist).contains(normalized(request.artistHint))
                val genreOk = request.genres.isEmpty() || request.genres.any { g ->
                    normalized(f.genre + " " + t.genre + " " + t.tags.joinToString(" ") + " " + t.title)
                        .contains(g.replace("-", " "))
                }
                val bpmOk = if (request.targetBpmMin != null && request.targetBpmMax != null && f.bpm in 45..220) {
                    f.bpm in request.targetBpmMin..request.targetBpmMax
                } else true
                val instOk = !request.instrumentalOnly ||
                    normalized(t.title).let { it.contains("instrumental") || it.contains("beat") || it.contains("minus") }
                moodOk && bpmOk && instOk && artistOk && genreOk
            }
            familiarCandidates += libMatches.map { DjCandidate(it, isFamiliar = true, baseRelevance = 1.6) }

            val topArtists = withContext(Dispatchers.Default) {
                buildFavoriteArtistsPool(lib, dislikedIds, maxArtists = 4, profile = profile)
            }
            val fetchedSearch = java.util.concurrent.CopyOnWriteArrayList<Track>()
            val discBuffer = java.util.concurrent.CopyOnWriteArrayList<DjCandidate>()
            val famBuffer = java.util.concurrent.CopyOnWriteArrayList<DjCandidate>()
            withTimeoutOrNull(4_000L) {
                supervisorScope {
                    if (request.searchQuery.isNotBlank()) {
                        launch {
                            val sc = runCatching { catalog.search(request.searchQuery, Source.SC, Kind.TRACK).mapNotNull(Hit::track) }
                                .getOrDefault(emptyList())
                            val yt = runCatching { catalog.search(request.searchQuery, Source.YT, Kind.TRACK).mapNotNull(Hit::track) }
                                .getOrDefault(emptyList())
                            val hits = (sc.take(10) + yt.take(10)).filter {
                                it.id !in dislikedIds && isEligibleDjTrack(
                                    it,
                                    allowRemix = request.allowRemix,
                                    allowInstrumental = request.instrumentalOnly,
                                    allowSlowSpeed = request.allowSlowSpeed
                                )
                            }
                            fetchedSearch += hits
                            discBuffer += hits.map { DjCandidate(it, isFamiliar = false, baseRelevance = 1.4) }
                        }
                    }
                    request.artistHint?.let { name ->
                        launch {
                            val tracks = runCatching { catalog.artistTopTracks(name, preferYt = false) }
                                .getOrDefault(emptyList())
                                .filter {
                                    it.id !in dislikedIds && isEligibleDjTrack(
                                        it,
                                        allowRemix = request.allowRemix,
                                        allowInstrumental = request.instrumentalOnly,
                                        allowSlowSpeed = request.allowSlowSpeed
                                    )
                                }
                            fetchedSearch += tracks
                            famBuffer += tracks.map { DjCandidate(it, isFamiliar = true, baseRelevance = 2.4) }
                        }
                    }
                    if (request.artistHint == null && request.genres.isEmpty() && libMatches.size < 4) {
                        request.moods.firstOrNull()?.let { m ->
                            launch {
                                val tracks = runCatching { catalog.moodTracks(m, "", topArtists.take(2)) }
                                    .getOrDefault(emptyList())
                                    .filter { it.id !in dislikedIds && isEligibleDjTrack(it, allowRemix = request.allowRemix, allowInstrumental = request.instrumentalOnly, allowSlowSpeed = request.allowSlowSpeed) }
                                discBuffer += tracks.map { DjCandidate(it, isFamiliar = false, baseRelevance = 0.8) }
                            }
                        }
                    }
                }
            }
            discoveryCandidates += discBuffer
            familiarCandidates += famBuffer

            // Expand related tracks from top clean hit(s) for tight sonic clustering (strictly bounded)
            val seedHits = fetchedSearch.filter { !it.local }.distinctBy(::canonicalTrackKey).take(2)
            if (seedHits.isNotEmpty()) {
                chosenAnchor = libMatches.firstOrNull() ?: seedHits.first()
                val relBuffer = java.util.concurrent.CopyOnWriteArrayList<DjCandidate>()
                withTimeoutOrNull(2_200L) {
                    supervisorScope {
                        seedHits.forEach { seed ->
                            launch {
                                val rel = runCatching { catalog.relatedHybrid(seed, dualSource = false) }
                                    .getOrDefault(emptyList())
                                relBuffer += rel
                                    .filterNot { it.id in dislikedIds }
                                    .map { DjCandidate(it, isFamiliar = false, fromAnchorRelated = true, baseRelevance = 1.8) }
                            }
                        }
                    }
                }
                discoveryCandidates += relBuffer
            } else {
                chosenAnchor = libMatches.firstOrNull()
            }
        } else {
            // Standard cohesive anchor-based DJ set (~60% familiar / ~40% anchor-related discovery)
            familiarRatio = 0.6f
            val anchor = explicitAnchor
                ?: if (isContinuation && djActiveAnchor != null) djActiveAnchor
                else withContext(Dispatchers.Default) {
                    DjSessionPlanner.pickFreshAnchor(
                        likes = lib.likes,
                        recent = lib.recent,
                        frequent = lib.frequent,
                        profile = profile,
                        features = feats,
                        mixProfiles = profs,
                        excludeKeys = excludeKeys,
                        recentAnchorArtists = avoidArtists,
                        avoidGenres = avoidGenres,
                        avoidBpmCenter = avoidBpmCenter,
                        avoidMood = avoidMood
                    )
                }
            chosenAnchor = anchor

            val libPool = (lib.likes + lib.recent + lib.frequent + lib.playableDownloads(fb) + localTracks.value)
                .distinctBy(Track::id)
                .filterNot { it.id in dislikedIds }
                .take(120)
            familiarCandidates += libPool.map { DjCandidate(it, isFamiliar = true, baseRelevance = 1.0) }

            // Multi-hop anchor-related discovery (native source + strict 2.5s budget so DJ starts instantly)
            val anchorSeeds = mutableListOf<Track>()
            if (anchor != null && !anchor.local) anchorSeeds += anchor
            if (anchor != null) {
                val closeFamSeeds = withContext(Dispatchers.Default) {
                    libPool
                        .filter { !it.local && it.id != anchor.id && isEligibleDjTrack(it) && mainArtist(it.artist) != mainArtist(anchor.artist) }
                        .sortedByDescending { cand ->
                            HarmonicOrdering.acousticSimilarityScore(anchor, cand, feats, profs) +
                                HarmonicOrdering.transitionScore(anchor, cand, feats, profs) * 0.5
                        }
                        .take(if (anchorSeeds.isEmpty()) 2 else 1)
                }
                anchorSeeds += closeFamSeeds
            }

            if (anchorSeeds.isNotEmpty()) {
                val relBuffer = java.util.concurrent.CopyOnWriteArrayList<DjCandidate>()
                withTimeoutOrNull(2_500L) {
                    supervisorScope {
                        anchorSeeds.forEach { seed ->
                            launch {
                                val rel = runCatching { catalog.relatedHybrid(seed, dualSource = false) }
                                    .getOrDefault(emptyList())
                                relBuffer += rel
                                    .filterNot { it.id in dislikedIds }
                                    .map { DjCandidate(it, isFamiliar = false, fromAnchorRelated = true, baseRelevance = 1.5) }
                            }
                        }
                    }
                }
                discoveryCandidates += relBuffer
            }

            // Secondary personalized discoveries (lower weight than direct anchor-graph hits)
            discoveryCandidates += similar.value
                .filterNot { it.id in dislikedIds }
                .map { DjCandidate(it, isFamiliar = false, baseRelevance = 0.6) }
            discoveryCandidates += discoveryRadar.value
                .filterNot { it.id in dislikedIds }
                .map { DjCandidate(it, isFamiliar = false, baseRelevance = 0.5) }

            // Cold-start ONLY fallback for brand-new users with < 5 tracks
            if (libPool.size < 5 && discoveryCandidates.size < 5) {
                discoveryCandidates += (daily.value + allChart.value + feed.value.items)
                    .filterNot { it.id in dislikedIds }
                    .map { DjCandidate(it, isFamiliar = false, baseRelevance = 0.3) }
            }
        }

        val selection = withContext(Dispatchers.Default) {
            val firstTry = DjSessionPlanner.selectAndOrderSet(
                anchor = chosenAnchor,
                familiarCandidates = familiarCandidates,
                discoveryCandidates = discoveryCandidates,
                targetCount = 6,
                familiarTargetRatio = familiarRatio,
                features = feats,
                profiles = profs,
                tasteProfile = profile,
                request = request,
                excludeKeys = excludeKeys,
                lastPlayedTrack = lastTrack,
                includeAnchorFirst = includeAnchorFirst && chosenAnchor != null
            )
            if (firstTry.tracks.size >= 3) firstTry
            else DjSessionPlanner.selectAndOrderSet(
                anchor = chosenAnchor,
                familiarCandidates = familiarCandidates,
                discoveryCandidates = discoveryCandidates,
                targetCount = 6,
                familiarTargetRatio = familiarRatio,
                features = feats,
                profiles = profs,
                tasteProfile = profile,
                request = request,
                excludeKeys = dislikedKeys,
                lastPlayedTrack = lastTrack,
                includeAnchorFirst = includeAnchorFirst && chosenAnchor != null
            )
        }

        val chosen = selection.tracks
        val num = if (markKind) ++djSetCounter else djSetCounter + 1
        val bpmSum = DjSessionPlanner.formatBpmSummary(chosen, feats, profs)
        val (title, commentary) = DjSessionPlanner.buildHostCopy(
            kind = kind,
            isRussian = isRussianLocale(),
            artistName = request?.artistHint,
            dayPart = dayPart,
            mood = request?.moods?.firstOrNull(),
            bpmSummary = bpmSum,
            prompt = request?.rawPrompt,
            setNumber = num,
            anchorTrack = if (kind == DjSetKind.CURRENT_VIBE) chosenAnchor else null
        )

        return BuiltDjSet(
            block = DjSetBlock(
                id = "dj-$num-${System.currentTimeMillis()}",
                setNumber = num,
                kind = kind,
                title = title,
                commentary = commentary,
                tracks = chosen,
                bpmSummary = bpmSum,
                prompt = request?.rawPrompt,
                anchorTrack = chosenAnchor
            ),
            reserve = selection.reserve
        )
    }

    fun edit(block: suspend Settings.() -> Unit) { scope.launch { settings.block() } }
}
