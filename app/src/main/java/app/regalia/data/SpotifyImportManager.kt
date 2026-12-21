package app.regalia.data

import android.content.Context
import app.regalia.domain.ImportPhase
import app.regalia.domain.ImportPriority
import app.regalia.domain.ImportTarget
import app.regalia.domain.SpotifyImportState
import app.regalia.domain.SpotifyTrackItem
import app.regalia.domain.Track
import app.regalia.domain.UnmatchedTrack
import app.regalia.domain.spotifyMixId
import app.regalia.playback.SpotifyImportService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SpotifyImportManager private constructor(
    internal val client: SpotifyClient,
    private val matcher: SpotifyMatcher,
    private val store: LibraryStore,
    private val cache: SpotifyMatchCache,
    private val auth: SpotifyAuth,
    private val startService: () -> Unit
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        client: SpotifyClient,
        matcher: SpotifyMatcher,
        store: LibraryStore,
        cache: SpotifyMatchCache,
        auth: SpotifyAuth
    ) : this(client, matcher, store, cache, auth, { SpotifyImportService.start(context) })

    internal companion object {
        fun forTest(
            client: SpotifyClient,
            matcher: SpotifyMatcher,
            store: LibraryStore,
            cache: SpotifyMatchCache,
            auth: SpotifyAuth,
            startService: () -> Unit = {}
        ): SpotifyImportManager = SpotifyImportManager(client, matcher, store, cache, auth, startService)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(SpotifyImportState())
    val state: StateFlow<SpotifyImportState> = _state.asStateFlow()

    private val _signedIn = MutableStateFlow(auth.signedIn)
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _profileName = MutableStateFlow(auth.displayName)
    val profileName: StateFlow<String> = _profileName.asStateFlow()

    fun refreshAuthState() {
        _signedIn.value = auth.signedIn
        _profileName.value = auth.displayName
    }

    fun saveSession(session: SpotifyWebSession) {
        auth.saveSession(session)
        refreshAuthState()
    }

    fun updateProfile(displayName: String, userId: String) {
        auth.saveProfile(displayName, userId)
        _profileName.value = auth.displayName
    }

    fun signOut() {
        stop()
        auth.clear()
        _signedIn.value = false
        _profileName.value = ""
    }

    private data class PreparedTarget(
        val target: ImportTarget,
        val mixId: String,
        val tracks: List<SpotifyTrackItem>
    )

    private data class MatchOutcome(
        val item: SpotifyTrackItem,
        val track: Track?,
        val fromCache: Boolean,
        val likedAtMs: Long
    )

    private suspend fun cachedMatch(item: SpotifyTrackItem, priority: ImportPriority): Track? {
        val id = cache.get(item.spotifyId) ?: return null
        if (priority == ImportPriority.SC_ONLY && !id.startsWith("sc:")) return null
        if (priority == ImportPriority.YT_ONLY && !id.startsWith("yt:")) return null
        return store.dao.row(id)?.read()
    }

    // A cancelled import may still be unwinding when the next one starts.
    private suspend fun publish(change: (SpotifyImportState) -> SpotifyImportState) {
        val owner = coroutineContext[Job]
        synchronized(this) {
            if (owner === activeJob) _state.update(change)
        }
    }

    @Synchronized private fun launchJob(initial: SpotifyImportState, block: suspend () -> Unit) {
        if (_state.value.active) return
        _state.value = initial
        runCatching { startService() }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                publish {
                    if (it.active) it.copy(phase = ImportPhase.CANCELLED, currentLabel = "") else it
                }
            } catch (e: SpotifyAuthExpiredException) {
                publish {
                    it.copy(
                        phase = ImportPhase.ERROR,
                        currentLabel = "",
                        authExpired = true,
                        errorDetail = e.message.orEmpty()
                    )
                }
            } catch (e: Exception) {
                publish {
                    it.copy(
                        phase = ImportPhase.ERROR,
                        currentLabel = "",
                        authExpired = false,
                        errorDetail = e.message.orEmpty()
                    )
                }
            } finally {
                val owner = coroutineContext[Job]
                synchronized(this@SpotifyImportManager) {
                    if (activeJob === owner) activeJob = null
                }
            }
        }
        activeJob = job
        job.start()
    }

    fun startAccountImport(targets: List<ImportTarget>, priority: ImportPriority) {
        if (targets.isEmpty() || _state.value.active) return
        launchJob(SpotifyImportState(phase = ImportPhase.FETCHING, priority = priority)) {
            val prepared = mutableListOf<PreparedTarget>()
            var skippedTotal = 0
            for (target in targets) {
                coroutineContext.ensureActive()
                publish { it.copy(currentLabel = target.name) }
                val page = if (target.isLiked) client.likedTracks() else client.playlistTracks(target.id)
                skippedTotal += page.skippedCount
                val resolvedName = if (target.isLiked) target.name else target.name.ifBlank { page.title }
                val mixId = if (target.isLiked) "" else spotifyMixId(target.id)
                if (!target.isLiked) store.ensurePlaylist(mixId, resolvedName)
                prepared += PreparedTarget(
                    target = target.copy(name = resolvedName),
                    mixId = mixId,
                    tracks = page.tracks
                )
            }
            val total = prepared.sumOf { it.tracks.size }
            publish {
                it.copy(
                    phase = ImportPhase.MATCHING,
                    total = total,
                    skipped = skippedTotal,
                    currentLabel = ""
                )
            }
            runMatching(prepared, priority)
        }
    }

    fun startPublicPlaylistImport(rawUrl: String, priority: ImportPriority) {
        if (_state.value.active) return
        launchJob(SpotifyImportState(phase = ImportPhase.FETCHING, priority = priority, currentLabel = rawUrl.trim())) {
            val playlistId = client.resolvePlaylistUrl(rawUrl)
            val page = client.playlistTracks(playlistId, publicFallback = true)
            val mixId = spotifyMixId(playlistId)
            val target = ImportTarget(id = playlistId, name = page.title, isLiked = false)
            store.ensurePlaylist(mixId, target.name)
            val prepared = listOf(PreparedTarget(target, mixId, page.tracks))
            publish {
                it.copy(
                    phase = ImportPhase.MATCHING,
                    total = page.tracks.size,
                    skipped = page.skippedCount,
                    currentLabel = page.title
                )
            }
            runMatching(prepared, priority)
        }
    }

    fun retryUnmatched(priority: ImportPriority = _state.value.priority) {
        val current = _state.value
        if (current.active || current.unmatched.isEmpty()) return
        val toRetry = current.unmatched
        val baseMatched = current.matched
        val baseCached = current.cached
        val baseSkipped = current.skipped
        launchJob(
            SpotifyImportState(
                phase = ImportPhase.MATCHING,
                priority = priority,
                total = toRetry.size,
                matched = baseMatched,
                cached = baseCached,
                skipped = baseSkipped,
                unmatched = toRetry
            )
        ) {
            val semaphore = Semaphore(2)
            val remaining = toRetry.toMutableList()
            val baseTime = System.currentTimeMillis()
            var processed = 0
            for ((chunkIndex, chunk) in toRetry.chunked(4).withIndex()) {
                coroutineContext.ensureActive()
                val outcomes = coroutineScope {
                    chunk.mapIndexed { idx, entry ->
                        async {
                            semaphore.withPermit {
                                val cachedTrack = cachedMatch(entry.item, priority)
                                val likedAt = entry.item.addedAtMs.takeIf { it > 0L } ?: (baseTime - chunkIndex * 4 - idx)
                                if (cachedTrack != null) {
                                    return@withPermit entry to MatchOutcome(
                                        entry.item, cachedTrack, true,
                                        likedAt
                                    )
                                }
                                val found = matcher.match(entry.item, priority)
                                delay(120L)
                                entry to MatchOutcome(
                                    entry.item, found, false,
                                    likedAt
                                )
                            }
                        }
                    }.awaitAll()
                }
                for ((entry, outcome) in outcomes) {
                    coroutineContext.ensureActive()
                    processed++
                    val track = outcome.track
                    if (track != null) {
                        if (entry.isLiked) store.likeImported(track, outcome.likedAtMs)
                        else store.appendToPlaylist(entry.targetId, entry.targetName, track)
                        cache.put(entry.item.spotifyId, track.id)
                        remaining.remove(entry)
                        publish {
                            it.copy(
                                unmatched = remaining.toList(),
                                processed = processed,
                                matched = it.matched + 1,
                                cached = it.cached + if (outcome.fromCache) 1 else 0,
                                currentLabel = "${entry.item.artist} — ${entry.item.title}".trim(' ', '—')
                            )
                        }
                    } else {
                        publish {
                            it.copy(
                                processed = processed,
                                currentLabel = "${entry.item.artist} — ${entry.item.title}".trim(' ', '—')
                            )
                        }
                    }
                }
            }
            publish { it.copy(phase = ImportPhase.DONE, currentLabel = "", unmatched = remaining.toList()) }
        }
    }

    private suspend fun runMatching(prepared: List<PreparedTarget>, priority: ImportPriority) {
        val semaphore = Semaphore(2)
        val fallbackBase = System.currentTimeMillis()
        var processed = 0
        val unmatched = mutableListOf<UnmatchedTrack>()

        for (group in prepared) {
            coroutineContext.ensureActive()
            val tracks = group.tracks
            val n = tracks.size
            for ((chunkIndex, chunk) in tracks.chunked(4).withIndex()) {
                coroutineContext.ensureActive()
                val startIndex = chunkIndex * 4
                val outcomes = coroutineScope {
                    chunk.mapIndexed { offset, item ->
                        val orderIdx = startIndex + offset
                        // Preserve Spotify playlist/likes order (index 0 = most recent).
                        val fallbackLikedAt = fallbackBase - orderIdx.toLong()
                        async {
                            semaphore.withPermit {
                                val cachedTrack = cachedMatch(item, priority)
                                if (cachedTrack != null) {
                                    return@withPermit MatchOutcome(
                                        item, cachedTrack, true,
                                        item.addedAtMs.takeIf { it > 0L } ?: fallbackLikedAt
                                    )
                                }
                                val found = matcher.match(item, priority)
                                delay(120L)
                                MatchOutcome(
                                    item, found, false,
                                    item.addedAtMs.takeIf { it > 0L } ?: fallbackLikedAt
                                )
                            }
                        }
                    }.awaitAll()
                }
                for (outcome in outcomes) {
                    coroutineContext.ensureActive()
                    processed++
                    val label = "${outcome.item.artist} — ${outcome.item.title}".trim(' ', '—')
                    val track = outcome.track
                    if (track != null) {
                        if (group.target.isLiked) {
                            store.likeImported(track, outcome.likedAtMs)
                        } else {
                            store.appendToPlaylist(group.mixId, group.target.name, track)
                        }
                        cache.put(outcome.item.spotifyId, track.id)
                        publish {
                            it.copy(
                                processed = processed,
                                matched = it.matched + 1,
                                cached = it.cached + if (outcome.fromCache) 1 else 0,
                                currentLabel = label
                            )
                        }
                    } else {
                        unmatched += UnmatchedTrack(
                            item = outcome.item,
                            targetId = if (group.target.isLiked) "likes" else group.mixId,
                            targetName = group.target.name,
                            isLiked = group.target.isLiked
                        )
                        publish {
                            it.copy(
                                processed = processed,
                                unmatched = unmatched.toList(),
                                currentLabel = label
                            )
                        }
                    }
                }
            }
            if (n == 0) {
                publish { it.copy(currentLabel = group.target.name) }
            }
        }
        publish { it.copy(phase = ImportPhase.DONE, currentLabel = "", unmatched = unmatched.toList()) }
    }

    suspend fun resolveManually(entry: UnmatchedTrack, chosen: Track) {
        if (entry.isLiked) {
            store.likeImported(chosen, entry.item.addedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
        } else {
            store.appendToPlaylist(entry.targetId, entry.targetName, chosen)
        }
        withContext(Dispatchers.IO) { cache.put(entry.item.spotifyId, chosen.id) }
        _state.update { current ->
            val filtered = current.unmatched.filterNot {
                it.item.spotifyId == entry.item.spotifyId && it.targetId == entry.targetId
            }
            val removed = current.unmatched.size - filtered.size
            current.copy(
                matched = current.matched + removed,
                unmatched = filtered
            )
        }
    }

    @Synchronized fun stop() {
        val job = activeJob
        if (job != null && job.isActive) {
            activeJob = null
            job.cancel()
            _state.update {
                if (it.active) it.copy(phase = ImportPhase.CANCELLED, currentLabel = "") else it
            }
        }
    }

    @Synchronized fun dismissReport() {
        if (!_state.value.active) {
            _state.value = SpotifyImportState(priority = _state.value.priority)
        }
    }
}
