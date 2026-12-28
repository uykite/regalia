package app.regalia.data

import app.regalia.domain.SmartWaveEngine
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMood
import app.regalia.domain.classifyTrackMoods
import app.regalia.domain.json
import app.regalia.domain.mainArtist
import app.regalia.domain.normalized
import app.regalia.domain.plainTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

private val deezerGenreNames = mapOf(
    132 to "Pop",
    116 to "Rap/Hip Hop",
    152 to "Rock",
    113 to "Dance",
    106 to "Electro",
    85 to "Alternative",
    464 to "Metal",
    165 to "R&B",
    129 to "Jazz",
    98 to "Classical",
    144 to "Reggae",
    466 to "Folk",
    153 to "Blues",
    169 to "Soul & Funk",
    457 to "Soundtrack"
)

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.intVal(key: String) = (get(key) as? JsonPrimitive)?.intOrNull ?: 0
private fun JsonObject.dblVal(key: String) = (get(key) as? JsonPrimitive)?.doubleOrNull

@Singleton
class TrackAnalyzer @Inject constructor(
    private val http: OkHttpClient,
    private val catalog: Catalog,
    private val store: LibraryStore
) {
    val analyzing = MutableStateFlow<Pair<Int, Int>?>(null)
    private val batch = Mutex()

    fun quickFeatures(track: Track, cached: Map<String, TrackFeatures>): TrackFeatures =
        cached[track.id]?.takeIf { it.moods.isNotEmpty() || it.genre.isNotBlank() }
            ?: SmartWaveEngine.quickFeatureOf(track)

    suspend fun analyzeMissing(tracks: List<Track>) = withContext(Dispatchers.IO) {
        batch.withLock {
            // A previous batch may have committed features since this library snapshot arrived.
            val existing = store.features.first()
            val staleCutoff = System.currentTimeMillis() - 7L * 86_400_000L
            val pending = tracks.distinctBy(Track::id).filter { t ->
                val old = existing[t.id]
                old == null || (old.moods.isEmpty() && old.analyzedAt < staleCutoff)
            }
            if (pending.isEmpty()) return@withLock
            val next = AtomicInteger(0)
            val total = pending.size
            analyzing.value = 0 to total
            try {
                coroutineScope {
                    repeat(minOf(total, 2)) {
                        launch {
                            while (true) {
                                ensureActive()
                                val track = pending.getOrNull(next.getAndIncrement()) ?: break
                                val feat = analyzeTrack(track)
                                if (feat.analyzedAt > 0L) {
                                    try { store.saveFeatures(feat) } catch (_: Exception) { ensureActive() }
                                }
                                analyzing.update { ((it?.first ?: 0) + 1) to total }
                            }
                        }
                    }
                }
            } finally {
                analyzing.value = null
            }
        }
    }

    private suspend fun analyzeTrack(track: Track): TrackFeatures {
        var genre = track.genre.trim()
        val tags = track.tags.toMutableList()
        var bpm = 0
        var energy = -1f
        var networkSucceeded = false

        val artist = mainArtist(track.artist).ifBlank { track.artist }
        val title = plainTitle(track.title, artist).ifBlank { track.title }
        val query = "$artist $title".trim()

        if (query.length >= 2) {
            val dz = fetchDeezerFeatures(query, artist, title)
            if (dz != null) {
                networkSucceeded = true
                if (dz.bpm > 0) bpm = dz.bpm
                if (dz.energy >= 0f) energy = dz.energy
                if (genre.isBlank() && dz.genre.isNotBlank()) genre = dz.genre
            }
            if (genre.isBlank()) {
                val itunesGenre = fetchItunesGenre(query, artist, title)
                if (itunesGenre != null) {
                    networkSucceeded = true
                    genre = itunesGenre
                }
            }
        }

        var wavePunch = -1f
        if (energy < 0f && track.wave.isNotBlank()) {
            val waveMetrics = runCatching {
                val samples = catalog.measuredWave(track)
                if (samples.isEmpty()) null
                else {
                    val rms = sqrt(samples.map { it * it }.average()).toFloat()
                    val highRatio = samples.count { it >= 0.72f }.toFloat() / samples.size
                    val e = (rms * 0.72f + highRatio * 0.55f).coerceIn(0f, 1f)
                    var diffSum = 0f
                    for (i in 1 until samples.size) {
                        val d = samples[i] - samples[i - 1]
                        if (d > 0f) diffSum += d
                    }
                    val p = if (samples.size > 1) ((diffSum / (samples.size - 1)) * 2.8f).coerceIn(0f, 1f) else -1f
                    e to p
                }
            }.getOrNull()
            currentCoroutineContext().ensureActive()
            if (waveMetrics != null) {
                energy = waveMetrics.first
                wavePunch = waveMetrics.second
                networkSucceeded = true
            }
        }

        val moods = classifyTrackMoods(
            title = track.title,
            artist = track.artist,
            genre = genre,
            tags = tags,
            bpm = bpm,
            energy = energy,
            durationMs = track.duration,
            punch = wavePunch
        )

        val shouldPersist = networkSucceeded || moods.isNotEmpty() || genre.isNotBlank()
        return TrackFeatures(
            trackId = track.id,
            moods = moods.map(TrackMood::id),
            genre = genre,
            tags = tags.distinct().take(12),
            bpm = bpm,
            energy = energy,
            analyzedAt = if (shouldPersist) System.currentTimeMillis() else 0L,
            punch = wavePunch
        )
    }

    private data class DeezerInfo(val bpm: Int, val energy: Float, val genre: String)

    private suspend fun fetchDeezerFeatures(query: String, artistKey: String, titleKey: String): DeezerInfo? =
        lookupIo {
            runCatching {
                val searchUrl = "https://api.deezer.com/search".toHttpUrl().newBuilder()
                    .addQueryParameter("q", query)
                    .addQueryParameter("limit", "3")
                    .build()
                val body = httpGet(searchUrl.toString()) ?: return@runCatching null
                val data = (json.parseToJsonElement(body) as? JsonObject)
                    ?.get("data") as? JsonArray ?: return@runCatching null

                val target = normalized(titleKey)
                if (target.isBlank()) return@runCatching null
                val match = data.filterIsInstance<JsonObject>().firstOrNull { item ->
                    val itemArtist = mainArtist((item["artist"] as? JsonObject)?.str("name").orEmpty())
                    val itemTitle = plainTitle(item.str("title"), itemArtist)
                    if (itemTitle.isBlank() || (artistKey.isNotBlank() && itemArtist.isBlank())) return@firstOrNull false
                    val titleOk = itemTitle.contains(target) || target.contains(itemTitle)
                    val artistOk = artistKey.isBlank() || itemArtist == artistKey ||
                        itemArtist.contains(artistKey) || artistKey.contains(itemArtist)
                    titleOk && artistOk
                } ?: return@runCatching null

                val id = match.str("id")
                if (id.isBlank()) return@runCatching null

                val detailBody = httpGet("https://api.deezer.com/track/$id") ?: return@runCatching null
                val detail = json.parseToJsonElement(detailBody) as? JsonObject ?: return@runCatching null
                val bpm = (detail.dblVal("bpm") ?: 0.0).toInt().coerceIn(0, 260)
                val gain = detail.dblVal("gain")
                val energy = if (gain != null && gain != 0.0) {
                    // Typical Deezer gain is around -15 (loud/aggressive) to -3 (quiet/calm)
                    (((-gain) - 3.0) / 13.0).toFloat().coerceIn(0.05f, 1f)
                } else -1f

                var genre = ""
                val albumObj = detail["album"] as? JsonObject
                val albumId = albumObj?.str("id").orEmpty()
                val genreId = albumObj?.intVal("genre_id") ?: 0
                if (genreId > 0) {
                    genre = deezerGenreNames[genreId].orEmpty()
                }
                if (genre.isBlank() && albumId.isNotBlank()) {
                    val albBody = httpGet("https://api.deezer.com/album/$albumId")
                    val albObj = albBody?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                    val gList = (albObj?.get("genres") as? JsonObject)?.get("data") as? JsonArray
                    genre = gList?.filterIsInstance<JsonObject>()?.firstOrNull()?.str("name").orEmpty()
                    if (genre.isBlank()) {
                        val gid = albObj?.intVal("genre_id") ?: 0
                        genre = deezerGenreNames[gid].orEmpty()
                    }
                }
                DeezerInfo(bpm = bpm, energy = energy, genre = genre)
            }.getOrNull()
        }

    private suspend fun fetchItunesGenre(query: String, artistKey: String, titleKey: String): String? =
        lookupIo {
            runCatching {
                val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
                    .addQueryParameter("term", query)
                    .addQueryParameter("entity", "song")
                    .addQueryParameter("limit", "3")
                    .build()
                val body = httpGet(url.toString()) ?: return@runCatching null
                val results = (json.parseToJsonElement(body) as? JsonObject)
                    ?.get("results") as? JsonArray ?: return@runCatching null

                val target = normalized(titleKey)
                if (target.isBlank()) return@runCatching null
                val match = results.filterIsInstance<JsonObject>().firstOrNull { item ->
                    val itemArtist = mainArtist(item.str("artistName"))
                    val itemTitle = plainTitle(item.str("trackName"), itemArtist)
                    val titleOk = itemTitle.contains(target)
                    val artistOk = artistKey.isBlank() || itemArtist == artistKey
                    titleOk && artistOk
                } ?: return@runCatching null
                match.str("primaryGenreName").takeIf { it.isNotBlank() }
            }.getOrNull()
        }

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Regalia/1.1 (Android; app.regalia)")
            .build()
        http.newCall(req).executeScoped().use { r ->
            if (!r.isSuccessful) return@use null
            r.body?.string()
        }
    }.getOrNull()
}
