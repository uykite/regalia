package app.regalia.data

import app.regalia.domain.*
import app.regalia.playback.ANDROID_VR_UA
import app.regalia.playback.IOS_UA
import app.regalia.playback.MOBILE_UA
import app.regalia.playback.youtubeStreamRequest
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.encodeToString
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.SocketException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.selects.select
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

private const val BROWSER = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
private const val API = "https://api-v2.soundcloud.com/"
internal fun isSoundCloudMedia(link: String): Boolean =
    webHost(link,"sndcdn.com") || webHost(link,"soundcloud.com") ||
        webHost(link,"media-streaming.soundcloud.cloud")
private val directChannelId = Regex("""^UC[A-Za-z0-9_-]{10,}$""")
private val urlChannelId = Regex("""/channel/(UC[A-Za-z0-9_-]{10,})""")
internal fun youtubeChannelId(urlOrId: String): String {
    val value = urlOrId.trim()
    if (value.isEmpty()) return ""
    if (directChannelId.matches(value)) return value
    val extracted = runCatching {
        ServiceList.YouTube.channelLHFactory.getId(value).removePrefix("channel/")
    }.getOrDefault("")
    if (extracted.startsWith("UC")) return extracted
    return urlChannelId.find(value)?.groupValues?.get(1).orEmpty()
}

private fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.num(key: String) = str(key).toLongOrNull() ?: 0L
private fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.array(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
private fun String.large() = highResArtworkUrl(this)
private fun JsonObject.art() = str("artwork_url").ifBlank { obj("user").str("avatar_url") }.large()

private val scTagRegex = Regex(""""([^"]+)"|(\S+)""")
private fun parseScTags(raw: String): List<String> =
    scTagRegex.findAll(raw).mapNotNull { m ->
        (m.groupValues[1].ifBlank { m.groupValues[2] }).trim().takeIf { it.isNotBlank() }
    }.distinct().take(12).toList()

internal fun scTrack(o: JsonObject): Track {
    val full = maxOf(o.num("full_duration"), o.num("duration"))
    val audio = o.obj("media").array("transcodings")
    val length = audio.map { it.num("duration") }.maxOrNull()?.takeIf { it > 0 } ?: o.num("duration")
    val preview = isPreview(o.str("policy"), audio.isNotEmpty() && audio.all { it.str("snipped") == "true" }, length, full)
    val publisher = o.obj("publisher_metadata")
    return Track("sc:" + o.str("id"), o.str("title"),
        publisher.str("artist").ifBlank { o.obj("user").str("username") },
        o.str("permalink_url"), o.str("artwork_url").large(), full, o.str("waveform_url"), preview, publisher.str("album_title"),
        isrc=publisher.str("isrc"), verified=o.obj("user").str("verified")=="true",
        uploader=o.obj("user").str("username"),plays=o.num("playback_count"),
        genre=o.str("genre").trim(), tags=parseScTags(o.str("tag_list")))
}

interface KeyStore {
    var client: String
    var fetched: Long
}

// NewPipe makes synchronous calls. Scope cancellation to the current lookup only, never the player.
private class Lookup(val active: () -> Boolean) {
    val call = AtomicReference<Call?>()
}
private val lookup = ThreadLocal<Lookup>()
private fun checkLookupActive() {
    if (lookup.get()?.active?.invoke() == false) throw CancellationException("Lookup cancelled")
}
internal fun Call.executeScoped(timeoutSeconds: Long = 8): okhttp3.Response {
    lookup.get()?.let { owner ->
        owner.call.set(this)
        checkLookupActive()
        timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
    }
    return execute()
}
internal suspend fun <T> lookupIo(block: () -> T) = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine<T> { continuation ->
        val owner = Lookup { continuation.isActive }
        continuation.invokeOnCancellation { owner.call.get()?.cancel() }
        lookup.set(owner)
        try { continuation.resumeWith(runCatching(block)) } finally { lookup.remove() }
    }
}

internal class PlaylistPages {
    // SoundCloud consumes a shrinking list of track IDs. YouTube can reuse one URL with new POST data.
    private data class Cursor(val url: String?, val id: String?, val remaining: Int, val body: ByteString?)
    private val seen = mutableSetOf<Cursor>()
    fun advance(page: Page?): Boolean {
        if (page == null || !Page.isValid(page)) return false
        val cursor = Cursor(page.url, page.id, page.ids?.size ?: 0, page.body?.toByteString())
        if (!seen.add(cursor)) throw IOException("Repeated playlist page")
        return true
    }
}

class PipeDownloader(private val http: OkHttpClient) : Downloader() {
    // Preserve full_duration and waveform_url omitted by NewPipe's playlist items.
    val playlistData = ThreadLocal<MutableMap<String, Track>>()
    override fun execute(request: org.schabi.newpipe.extractor.downloader.Request): Response {
        val body = request.dataToSend()?.toRequestBody()
            ?: if (request.httpMethod() == "POST") byteArrayOf().toRequestBody() else null
        val b = Request.Builder().url(request.url()).method(request.httpMethod(), body)
            .header("User-Agent", BROWSER)
        request.headers().forEach { (key, values) ->
            b.removeHeader(key)
            values.forEach { b.addHeader(key, it) }
        }
        val callRequest = b.build()
        return try {
            read(callRequest)
        } catch (e: IOException) {
            checkLookupActive()
            // Retry this idempotent read only. Replaying all prior pages can duplicate a large import.
            if (playlistData.get() == null || callRequest.method != "GET" ||
                (e !is InterruptedIOException && e !is SocketException)) throw e
            read(callRequest)
        }
    }

    private fun read(request: Request): Response {
        http.newCall(request).executeScoped().use { r ->
            val text = r.body?.string().orEmpty()
            val captured = playlistData.get()
            if (captured != null && r.request.url.host == "api-v2.soundcloud.com" && r.isSuccessful) {
                runCatching {
                    val value = json.parseToJsonElement(text)
                    val items = if (value is JsonArray) value.filterIsInstance<JsonObject>()
                        else value.jsonObject.array("tracks")
                    items.filter { it.str("permalink_url").isNotBlank() }.forEach {
                        captured[it.str("permalink_url")] = scTrack(it)
                    }
                }
            }
            return Response(r.code,r.message,r.headers.toMultimap(),text,r.request.url.toString())
        }
    }
}

class NoRecordingException : IOException("No matching recording")
class YoutubeAccessException(val botCheck: Boolean, val ageRestricted: Boolean, detail: String = "") :
    IOException(detail.ifBlank { if (botCheck) "YouTube bot check" else "YouTube age restricted" })
private class HttpFailure(val code: Int) : IOException("HTTP $code")
private fun url(base: String, vararg params: Pair<String, String>) = base.toHttpUrl().newBuilder()
    .apply { params.forEach { addQueryParameter(it.first,it.second) } }.build().toString()

private val manifestNRegex = Regex("""/n/([^/]+)/""")
internal fun deobfuscateManifestN(url: String, transform: (String) -> String?): String {
    val match = manifestNRegex.find(url) ?: return url
    val challenge = match.groupValues[1]
    val newN = transform(challenge)?.takeIf { it.isNotBlank() && it != challenge } ?: return url
    return url.replaceRange(match.range, "/n/$newN/")
}

private fun logYt(msg: String) {
    runCatching { android.util.Log.w("RegaliaYT", msg) }
}

@Singleton
class Catalog @Inject constructor(
    private val http: OkHttpClient,
    private val keys: KeyStore,
    private val decoder: ExcerptDecoder = AndroidExcerptDecoder,
    private val ytAuth: YoutubeAuth = NoopYoutubeAuth,
    private val webResolver: YoutubeWebResolver = NoopYoutubeWebResolver,
    private val jsSolver: YoutubeJsSolver = NoopYoutubeJsSolver
) {
    val youtubeSignedIn: Boolean get() = ytAuth.signedIn
    fun saveYoutubeCookies(cookie: String) {
        ytAuth.save(cookie)
        preferredYtClient = null
    }
    fun clearYoutubeAuth() {
        ytAuth.clear()
        ytPoToken = ""
        preferredYtClient = null
    }
    @Volatile private var preferredYtClient: String? = null
    @Volatile var audioQuality: AudioQuality = AudioQuality.MAX_HQ
    @Volatile var preferYoutubeHq: Boolean = false
    private val playerFetchLock = Any()
    private val visitorFetchLock = Any()
    @Volatile private var ytVisitorData: String = ""
    @Volatile private var ytVisitorFetched: Long = 0L
    @Volatile private var ytPoToken: String = ""
    @Volatile private var ytPlayerHash: String = ""
    @Volatile private var ytPlayerJs: String = ""
    @Volatile private var ytPlayerSts: Int? = null
    @Volatile private var ytPlayerFetched: Long = 0L
    private val playerHashRegex = Regex("""player\\?/([0-9a-zA-Z]{6,16})\\?/""")
    private val stsRegex = Regex("""signatureTimestamp[=:](\d+)""")
    private val downloader = PipeDownloader(http)
    private val envelopes=object: LinkedHashMap<String,List<Int>>(32,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,List<Int>>?) = size>24
    }
    private val waveLocks=Array(8) { Mutex() }
    private data class SearchKey(val source: Source, val kind: Kind, val query: String, val music: Boolean)
    private data class SearchPage(val at: Long, val hits: List<Hit>)
    private val searches = object : LinkedHashMap<SearchKey, SearchPage>(48, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchKey, SearchPage>?) = size > 40
    }
    init { NewPipe.init(downloader) }

    private suspend fun <T> readPublic(block: () -> T): T {
        return try { lookupIo(block) } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (e !is InterruptedIOException && e !is SocketException && (e !is HttpFailure || e.code !in 500..504)) throw e
            delay(180)
            lookupIo(block)
        }
    }

    private fun get(link: String): String {
        val agent = if (link.startsWith("https://lrclib.net/")) "Regalia/1.0 (Android; app.regalia)" else BROWSER
        http.newCall(Request.Builder().url(link).header("User-Agent",agent).build()).executeScoped().use { r ->
            if (!r.isSuccessful) throw HttpFailure(r.code)
            return r.body?.string() ?: throw IOException("Empty response")
        }
    }

    @Synchronized private fun clientId(expired: String? = null): String {
        val old = keys.client
        if (old.isNotBlank() && old != expired && System.currentTimeMillis() - keys.fetched in 0..86400000L) return old
        val html = get("https://soundcloud.com/")
        val js = Regex("""src=["'](https://[^/"']+\.sndcdn\.com/assets/[^"']+\.js)["']""")
        val key = Regex("""["']?client_id["']?\s*:\s*["']([a-zA-Z0-9_-]{24,64})["']""")
        for (match in js.findAll(html).toList().asReversed()) {
            val text = try { get(match.groupValues[1]) } catch (_: IOException) { continue }
            val id = key.find(text)?.groupValues?.get(1) ?: continue
            keys.client = id
            keys.fetched = System.currentTimeMillis()
            return id
        }
        throw IOException("SoundCloud client unavailable")
    }

    private fun api(path: String, vararg args: Pair<String,String>): JsonElement {
        val link = if (path.startsWith(API)) path else API + path
        val id = clientId()
        fun request(key: String) = json.parseToJsonElement(get(url(link, *args, "client_id" to key)))
        return try { request(id) } catch (e: HttpFailure) {
            if (e.code !in listOf(401,403)) throw e
            request(clientId(id))
        }
    }
    private fun tracks(path: String, vararg args: Pair<String,String>) =
        api(path, *args, "limit" to "40").jsonObject.array("collection").map {
            scTrack((it["track"] as? JsonObject) ?: it)
        }.filter { it.id.removePrefix("sc:").toLongOrNull()?.let { id -> id > 0 } == true &&
            it.title.isNotBlank() && webHost(it.url, "soundcloud.com") }.distinctBy { it.id }

    suspend fun charts(genre: String) = readPublic {
        val tag="soundcloud:genres:$genre"
        if(genre=="all-music") return@readPublic tracks("charts","genre" to tag,"kind" to "trending")
        val chart=try {
            tracks("charts","genre" to tag,"kind" to "top")
        } catch(e: HttpFailure) {
            if(e.code !in listOf(400,404,422)) throw e
            emptyList()
        }
        chart.ifEmpty {
            val term=when(genre) {
                "hiphoprap" -> "hip hop rap"
                "danceedm" -> "dance EDM"
                "electronic" -> "electronic music"
                "rock" -> "alternative rock"
                "indie" -> "indie music"
                else -> genre
            }
            tracks("search/tracks","q" to term)
        }
    }
    private fun parseDurationText(raw: String): Long {
        val parts = raw.trim().split(':').mapNotNull { it.toLongOrNull() }
        if (parts.isEmpty()) return 0L
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000L
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun extractYtPanelTracks(element: JsonElement, out: MutableList<Track>) {
        when (element) {
            is JsonObject -> {
                val renderer = element["playlistPanelVideoRenderer"] as? JsonObject
                if (renderer != null) {
                    val videoId = renderer.str("videoId")
                    val title = renderer.obj("title").array("runs").joinToString("") { it.str("text") }.trim()
                    val bylineRuns = renderer.obj("shortBylineText").array("runs")
                        .ifEmpty { renderer.obj("longBylineText").array("runs") }
                    val artist = bylineRuns.firstOrNull()?.str("text").orEmpty().trim()
                    val lenText = renderer.obj("lengthText").array("runs").joinToString("") { it.str("text") }
                        .ifBlank { renderer.obj("lengthText").str("simpleText") }
                    val thumbs = renderer.obj("thumbnail").array("thumbnails")
                    val art = highResArtworkUrl(thumbs.maxByOrNull { it.num("width") }?.str("url").orEmpty())
                    if (videoId.matches(Regex("""[\w-]{6,32}""")) && title.isNotBlank()) {
                        out.add(
                            Track(
                                id = "yt:$videoId",
                                title = title,
                                artist = youtubeArtistName(artist).ifBlank { artist },
                                url = "https://www.youtube.com/watch?v=$videoId",
                                art = art,
                                duration = parseDurationText(lenText),
                                musicCatalog = true,
                                uploader = artist
                            )
                        )
                    }
                    return
                }
                element.values.forEach { extractYtPanelTracks(it, out) }
            }
            is JsonArray -> element.forEach { extractYtPanelTracks(it, out) }
            else -> Unit
        }
    }

    suspend fun youtubeRelated(track: Track): List<Track> = withContext(Dispatchers.IO) {
        val videoId = if (!track.sc && track.id.startsWith("yt:")) track.id.removePrefix("yt:") else {
            withTimeoutOrNull(3_000L) {
                runCatching {
                    search("${track.artist} ${track.title}", Source.YT, Kind.TRACK)
                        .firstOrNull()?.track?.id?.removePrefix("yt:")
                }.getOrNull()
            }.orEmpty()
        }
        if (videoId.isBlank()) return@withContext emptyList()

        val innerTubeTracks = withTimeoutOrNull(3_500L) {
            runCatching {
                val body = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "WEB_REMIX")
                            put("clientVersion", "1.20260707.12.00")
                            put("hl", "en")
                            put("gl", "US")
                            if (ytVisitorData.isNotBlank()) put("visitorData", ytVisitorData)
                        }
                    }
                    put("videoId", videoId)
                    put("playlistId", "RDAMVM$videoId")
                    put("isAudioOnly", true)
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())

                val req = Request.Builder()
                    .url("https://music.youtube.com/youtubei/v1/next?prettyPrint=false")
                    .header("User-Agent", BROWSER)
                    .header("Origin", "https://music.youtube.com")
                    .header("Referer", "https://music.youtube.com/")
                    .header("X-YouTube-Client-Name", "67")
                    .header("X-YouTube-Client-Version", "1.20260707.12.00")
                    .post(body)
                    .build()

                val text = lookupIo {
                    http.newCall(req).executeScoped().use { r ->
                        if (!r.isSuccessful) throw HttpFailure(r.code)
                        r.body?.string().orEmpty()
                    }
                }
                val parsed = json.parseToJsonElement(text)
                val collected = mutableListOf<Track>()
                extractYtPanelTracks(parsed, collected)
                collected.distinctBy(Track::id).filterNot { it.id == "yt:$videoId" || it.id == track.id }
            }.getOrDefault(emptyList())
        }.orEmpty()

        ensureActive()
        if (innerTubeTracks.size >= 3) return@withContext innerTubeTracks.take(25)

        val fallback = withTimeoutOrNull(3_000L) {
            runCatching<List<Track>> {
                lookupIo {
                    val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$videoId")
                    extractor.fetchPage()
                    extractor.relatedItems?.getItems().orEmpty()
                        .filterIsInstance<StreamInfoItem>()
                        .filter { it.duration > 0 }
                        .map(::youtubeTrack)
                        .filterNot { it.id == "yt:$videoId" || it.id == track.id }
                }
            }.getOrDefault(emptyList())
        }.orEmpty()

        (innerTubeTracks + fallback).distinctBy(Track::id).take(25)
    }

    suspend fun related(track: Track): List<Track> = withContext(Dispatchers.IO) {
        if (track.local) return@withContext emptyList()
        if (track.sc) {
            val id = track.id.substringAfter(':')
            return@withContext lookupIo { tracks("tracks/$id/related") }.filterNot { it.id == track.id }
        }
        val yt = runCatching { youtubeRelated(track) }.getOrDefault(emptyList())
        if (yt.isNotEmpty()) return@withContext yt
        relatedSoundCloudFallback(track)
    }

    private suspend fun relatedSoundCloudFallback(track: Track): List<Track> = try {
        lookupIo {
            val seed = tracks("search/tracks", "q" to "${track.artist} ${track.title}")
                .firstOrNull()?.id?.substringAfter(':') ?: return@lookupIo emptyList()
            tracks("tracks/$seed/related").filterNot { it.id == track.id }
        }
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        emptyList()
    }

    suspend fun relatedHybrid(track: Track, dualSource: Boolean = false): List<Track> = withContext(Dispatchers.IO) {
        if (dualSource) {
            return@withContext supervisorScope {
                val scDef = async {
                    withTimeoutOrNull(3_500L) {
                        if (track.sc) {
                            try { related(track) } catch (_: Exception) { ensureActive(); emptyList() }
                        } else relatedSoundCloudFallback(track)
                    }.orEmpty()
                }
                val ytDef = async {
                    withTimeoutOrNull(3_500L) {
                        runCatching { youtubeRelated(track) }.getOrDefault(emptyList())
                    }.orEmpty()
                }
                val primary = if (track.sc) scDef.await() else ytDef.await()
                val secondary = if (track.sc) ytDef.await() else scDef.await()
                (primary + secondary).distinctBy(Track::id).filterNot { it.id == track.id }
            }
        }
        if (track.sc) {
            val sc = try { related(track) } catch (_: Exception) { ensureActive(); emptyList() }
            if (sc.size >= 6) return@withContext sc
            val yt = runCatching { youtubeRelated(track) }.getOrDefault(emptyList())
            (sc + yt).distinctBy(Track::id).filterNot { it.id == track.id }
        } else {
            val yt = runCatching { youtubeRelated(track) }.getOrDefault(emptyList())
            if (yt.size >= 6) return@withContext yt
            val sc = relatedSoundCloudFallback(track)
            (yt + sc).distinctBy(Track::id).filterNot { it.id == track.id }
        }
    }

    suspend fun moodTracks(mood: TrackMood, topGenre: String = "", artistHints: List<String> = emptyList()): List<Track> = withContext(Dispatchers.IO) {
        val baseQueries = when (mood) {
            TrackMood.AGGRESSIVE -> listOf("phonk aggressive", "dark trap rage")
            TrackMood.ENERGETIC -> listOf("energetic electronic dance", "upbeat hip hop workout")
            TrackMood.HAPPY -> listOf("feel good indie pop", "upbeat pop summer")
            TrackMood.CALM -> listOf("chill lofi ambient", "soft acoustic indie")
            TrackMood.SAD -> listOf("sad melancholy indie", "post punk emotional")
            TrackMood.NIGHT -> listOf("synthwave night drive", "late night atmospheric")
        }
        val cleanHint = artistHints.map(::youtubeArtistName).firstOrNull(String::isNotBlank).orEmpty()
        val moodWord = when (mood) {
            TrackMood.AGGRESSIVE -> "aggressive"
            TrackMood.ENERGETIC -> "energetic"
            TrackMood.HAPPY -> "upbeat"
            TrackMood.CALM -> "chill"
            TrackMood.SAD -> "sad"
            TrackMood.NIGHT -> "night"
        }
        val q1 = when {
            cleanHint.isNotBlank() -> "$cleanHint $moodWord"
            topGenre.isNotBlank() -> "${baseQueries.first()} $topGenre"
            else -> baseQueries.first()
        }
        val q2 = if (cleanHint.isNotBlank()) "${baseQueries.first()} ${topGenre.ifBlank { "" }}".trim() else baseQueries.last()
        supervisorScope {
            val ytDeferred = async { runCatching { search(q1, Source.YT, Kind.TRACK).mapNotNull(Hit::track) }.getOrDefault(emptyList()) }
            val scDeferred = async { runCatching { search(q2, Source.SC, Kind.TRACK).mapNotNull(Hit::track) }.getOrDefault(emptyList()) }
            (ytDeferred.await().take(16) + scDeferred.await().take(16)).distinctBy(Track::id)
        }
    }

    suspend fun artistTopTracks(artist: String, preferYt: Boolean): List<Track> = withContext(Dispatchers.IO) {
        val clean = youtubeArtistName(artist).ifBlank { artist.trim() }
        if (clean.isBlank()) return@withContext emptyList()
        val source = if (preferYt) Source.YT else Source.SC
        runCatching {
            search(clean, source, Kind.TRACK).mapNotNull(Hit::track)
                .filter { artistMatches(clean, it.artist) }
                .take(12)
        }.getOrDefault(emptyList())
    }

    suspend fun explorationTracks(avoidGenres: Set<String>, mood: TrackMood?): List<Track> = withContext(Dispatchers.IO) {
        val query = if (mood != null) {
            when (mood) {
                TrackMood.CALM -> listOf("modern jazz chill", "acoustic indie folk", "downtempo ambient")
                TrackMood.AGGRESSIVE -> listOf("industrial electronic", "punk rock energy", "drum and bass heavy")
                TrackMood.SAD -> listOf("shoegaze dreamy", "indie folk melancholy", "slow blues soul")
                TrackMood.NIGHT -> listOf("deep house atmospheric", "trip hop dark", "darkwave electronic")
                TrackMood.ENERGETIC -> listOf("funk groove upbeat", "uk garage dance", "indie rock drive")
                TrackMood.HAPPY -> listOf("nu disco summer", "afrobeat groove", "bossa nova chill")
            }.random()
        } else {
            val allStyles = listOf(
                "indie" to "indie alternative",
                "electronic" to "electronic synthwave",
                "rock" to "alt rock indie",
                "hiphoprap" to "hip hop funk soul",
                "pop" to "indie pop nu disco",
                "danceedm" to "uk garage house"
            )
            val normAvoid = avoidGenres.map(::normalized).filter(String::isNotBlank)
            val fresh = allStyles.filter { (key, q) ->
                val normKey = normalized(key)
                val normQ = normalized(q)
                normAvoid.none { avoid -> normKey.contains(avoid) || avoid.contains(normKey) || normQ.contains(avoid) }
            }
            (fresh.ifEmpty { allStyles }).random().second
        }
        val preferYt = kotlin.random.Random.nextBoolean()
        val source = if (preferYt) Source.YT else Source.SC
        val primary = runCatching { search(query, source, Kind.TRACK).mapNotNull(Hit::track) }.getOrDefault(emptyList())
        if (primary.size >= 6) return@withContext primary.take(14)
        val fallback = runCatching {
            search(query, if (preferYt) Source.SC else Source.YT, Kind.TRACK).mapNotNull(Hit::track)
        }.getOrDefault(emptyList())
        (primary + fallback).distinctBy(Track::id).take(14)
    }
    internal fun scAlbumHit(item: JsonObject): Hit = Hit(
        id = item.str("id"),
        name = item.str("title"),
        by = item.obj("user").str("username"),
        art = item.art(),
        url = item.str("permalink_url"),
        source = Source.SC,
        kind = Kind.ALBUM,
        verified = item.obj("user").str("verified") == "true",
        trackCount = item.str("track_count").toLongOrNull() ?: -1L,
        year = item.str("release_date").ifBlank { item.str("display_date") }.take(4)
    )

    private fun JsonObject.scAlbums() = array("collection").map(::scAlbumHit)
        .filter { it.id.isNotBlank() && webHost(it.url, "soundcloud.com") && it.name.isNotBlank() }
        .distinctBy(Hit::id)

    private fun soundCloudSearch(term: String, kind: Kind): List<Hit> {
        if (kind == Kind.ALBUM) {
            return api("search/albums", "q" to term, "limit" to "45").jsonObject.scAlbums()
        }
        val source = Source.SC
        val type = when (kind) { Kind.TRACK -> "tracks"; Kind.ARTIST -> "users"; Kind.PLAYLIST -> "playlists"; Kind.ALBUM -> "albums" }
        return api("search/$type","q" to term,"limit" to "45").jsonObject.array("collection").map { item ->
            val song = if (kind == Kind.TRACK) scTrack(item) else null
            val artist = kind == Kind.ARTIST
            Hit(item.str("id"), if (artist) item.str("username") else item.str("title"),
                if (artist) item.str("full_name") else song?.artist ?: item.obj("user").str("username"),
                if (artist) item.str("avatar_url").large() else item.art(),item.str("permalink_url"),
                source,kind,song,
                verified=if (artist) item.str("verified")=="true" else song?.verified==true,
                followers=if (artist) item.str("followers_count").toLongOrNull() ?: -1L else -1L,
                trackCount=if (artist) item.str("track_count").toLongOrNull() ?: -1L else -1L,
                artistId=if (artist) item.str("id") else "")
        }.filter { it.id.isNotBlank() && it.name.isNotBlank() && webHost(it.url,"soundcloud.com") }
    }

    private fun soundCloudSuggestions(term: String): List<String> = runCatching {
        val termWords = normalized(term).split(' ').count(String::isNotEmpty).coerceAtLeast(1)
        api("search/queries", "q" to term, "limit" to "6").jsonObject.array("collection")
            .map { it.str("query").ifBlank { it.str("output") }.trim() }
            .filter { candidate ->
                candidate.isNotBlank() && !candidate.equals(term, ignoreCase = true) &&
                    normalized(candidate).let { norm ->
                        norm.isNotBlank() && norm != normalized(term) &&
                            norm.split(' ').count(String::isNotEmpty) <= maxOf(2, termWords)
                    }
            }
            .distinctBy { normalized(it) }
            .take(2)
    }.getOrDefault(emptyList())

    private fun youtubeTrack(item: StreamInfoItem): Track {
        val id = ServiceList.YouTube.streamLHFactory.getId(item.url)
        return Track("yt:$id",item.name,item.uploaderName.orEmpty(),item.url,
            highResArtworkUrl(item.thumbnails.maxByOrNull { it.width }?.url.orEmpty()),item.duration.coerceAtLeast(0) * 1000,
            verified=item.isUploaderVerified, uploader=item.uploaderName.orEmpty(),plays=item.viewCount.coerceAtLeast(0))
    }
    private fun youtubeSearch(query: String, kind: Kind, music: Boolean = false): List<Hit> {
        val filter = when (kind) {
            Kind.TRACK -> if (music) "music_songs" else "videos"
            Kind.ALBUM -> "music_albums"
            Kind.ARTIST -> if (music) "music_artists" else "channels"
            Kind.PLAYLIST -> "playlists"
        }
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        return extractor.initialPage.items.mapNotNull { item ->
            val song = (item as? StreamInfoItem)?.takeIf { kind == Kind.TRACK && it.duration > 0 }?.let { youtubeTrack(it).copy(musicCatalog=music) }
            if (item is PlaylistInfoItem && kind == Kind.ALBUM) {
                return@mapNotNull Hit(
                    id = item.url,
                    name = item.name,
                    by = item.uploaderName.orEmpty(),
                    art = highResArtworkUrl(item.thumbnails.maxByOrNull { it.width }?.url.orEmpty()),
                    url = item.url,
                    source = Source.YT,
                    kind = Kind.ALBUM,
                    trackCount = item.streamCount
                )
            }
            if (item is ChannelInfoItem && kind == Kind.ARTIST) {
                val channelId = youtubeChannelId(item.url)
                return@mapNotNull Hit(
                    id = channelId.ifBlank { item.url },
                    name = item.name,
                    by = "",
                    art = highResArtworkUrl(item.thumbnails.maxByOrNull { it.width }?.url.orEmpty()),
                    url = item.url,
                    source = Source.YT,
                    kind = Kind.ARTIST,
                    track = null,
                    verified = item.isVerified,
                    followers = item.subscriberCount,
                    trackCount = item.streamCount,
                    musicArtist = music,
                    artistId = channelId
                )
            }
            if (song == null && !(item is PlaylistInfoItem && kind == Kind.PLAYLIST)) return@mapNotNull null
            Hit(item.url,item.name,song?.artist ?: (item as? PlaylistInfoItem)?.uploaderName.orEmpty(),
                highResArtworkUrl(item.thumbnails.maxByOrNull { it.width }?.url.orEmpty()),item.url,Source.YT,kind,song)
        }
    }

    // Cache each catalogue independently. A failed video request must be retried even
    // when the music page for the same query was complete and can be reused.
    private suspend fun searchPage(query: String, source: Source, kind: Kind, music: Boolean = false): List<Hit> {
        val key = SearchKey(source, kind, query.trim().lowercase(java.util.Locale.ROOT), music)
        val cached = synchronized(searches) { searches[key] }
        if (cached != null && System.nanoTime() - cached.at in 0..45_000_000_000L) return cached.hits
        val hits = if (source == Source.SC) readPublic { soundCloudSearch(query, kind) }
        else withTimeoutOrNull(10_000) {
            // NewPipe can make several calls for a single page. Bound the whole operation.
            lookupIo { youtubeSearch(query, kind, music) }
        } ?: throw IOException("YouTube search timed out")
        if (hits.isNotEmpty()) synchronized(searches) { searches[key] = SearchPage(System.nanoTime(), hits) }
        return hits
    }

    // Search displays an early page and merges late results. Playback can finish on a
    // confirmed match immediately, cancelling the other request when leaving this scope.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> withYoutubePages(
        query: String, kind: Kind,
        consume: suspend (early: List<Hit>, all: suspend () -> List<Hit>) -> T
    ): T = supervisorScope {
        val music = async { runCatching { searchPage(query, Source.YT, kind, music = true) } }
        val videos = async { runCatching { searchPage(query, Source.YT, kind) } }
        try {
            val first = select {
                music.onAwait { it }
                videos.onAwait { it }
            }.getOrNull().orEmpty()
            val early = if (music.isCompleted && videos.isCompleted) emptyList() else first
            consume(early) {
                // Provider order is stable regardless of which request won the race.
                // Once one catalogue returned results, don't stall the UI for 10s on the other.
                val pages = if (early.isNotEmpty()) {
                    withTimeoutOrNull(3_000) { awaitAll(music, videos) } ?: listOfNotNull(
                        if (music.isCompleted) music.getCompleted() else null,
                        if (videos.isCompleted) videos.getCompleted() else null
                    )
                } else awaitAll(music, videos)
                ensureActive()
                if (pages.all { it.isFailure }) throw pages.first().exceptionOrNull()!!
                pages.flatMap { it.getOrDefault(emptyList()) }
            }
        } finally {
            music.cancel()
            videos.cancel()
        }
    }

    private suspend fun lookupSearch(
        query: String, source: Source, kind: Kind,
        onPage: (suspend (List<Hit>) -> Unit)? = null
    ): List<Hit> {
        if (kind == Kind.ALBUM) {
            return if (source == Source.SC) searchPage(query, Source.SC, Kind.ALBUM)
            else {
                val music = runCatching { searchPage(query, Source.YT, Kind.ALBUM, music = true) }
                currentCoroutineContext().ensureActive()
                music.getOrNull()?.takeIf { it.isNotEmpty() } ?: try {
                    searchPage("$query album", Source.YT, Kind.PLAYLIST).map { it.copy(kind = Kind.ALBUM) }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    // A healthy, empty Music page is authoritative. Two failed lookups are not.
                    if (music.isFailure) throw e
                    emptyList()
                }
            }
        }
        if (source == Source.SC || kind == Kind.PLAYLIST) return searchPage(query, source, kind)
        return withYoutubePages(query, kind) { early, all ->
            if (early.isNotEmpty()) onPage?.invoke(early)
            all()
        }
    }

    private suspend fun lookupTracks(query: String, source: Source) = lookupSearch(query, source, Kind.TRACK)

    suspend fun search(
        term: String, source: Source, kind: Kind,
        onPartial: (suspend (List<Hit>) -> Unit)? = null
    ): List<Hit> = withContext(Dispatchers.IO) {
        val query = term.trim().replace(Regex("""\s+""")," ").take(300)
        if (query.isBlank()) return@withContext emptyList()
        if (kind == Kind.ARTIST) {
            val raw = lookupSearch(query, source, kind) { onPartial?.invoke(rankArtists(query, it)) }
            var ranked = rankArtists(query, raw)
            if (!hasStrongArtistResult(query, ranked) && query.length in 3..80) {
                if (source == Source.YT && ranked.isNotEmpty()) onPartial?.invoke(ranked)
                val alternatives = buildList {
                    addAll(alternativeQueries(query))
                    if (source == Source.SC) addAll(lookupIo { soundCloudSuggestions(query) })
                }.distinctBy { normalized(it) }.filter { normalized(it) != normalized(query) }.take(2)
                for (alt in alternatives) {
                    ensureActive()
                    val other = try { lookupSearch(alt, source, kind) } catch (_: Exception) { ensureActive(); continue }
                    if (other.isEmpty()) continue
                    val combined = rankArtists(query, other + raw)
                    val altRanked = rankArtists(alt, other)
                    ranked = if (hasStrongArtistResult(alt, altRanked) && !hasStrongArtistResult(query, combined)) {
                        rankArtists(alt, other + raw)
                    } else combined
                    if (hasStrongArtistResult(query, combined) || hasStrongArtistResult(alt, ranked)) break
                }
            }
            return@withContext ranked
        }
        if (kind == Kind.ALBUM) {
            val qNorm = normalized(query)
            return@withContext lookupSearch(query, source, Kind.ALBUM)
                .distinctBy(Hit::id)
                .sortedByDescending { hit ->
                    val nameNorm = normalized(hit.name)
                    val byNorm = normalized(hit.by)
                    var score = 0
                    if (nameNorm == qNorm) score += 60
                    else if (nameNorm.contains(qNorm)) score += 32
                    if (byNorm == qNorm || (qNorm.isNotEmpty() && byNorm.contains(qNorm))) score += 26
                    if (hit.trackCount > 0) score += 8
                    if (hit.verified) score += 6
                    score
                }
        }
        if (kind == Kind.PLAYLIST) return@withContext searchPage(query, source, kind).distinctBy { it.id }
        fun ranked(text: String, hits: List<Hit>): List<Hit> {
            val byTrack = hits.associateBy { it.track }
            return rankTracks(text,hits.mapNotNull(Hit::track)).mapNotNull { byTrack[it] }
        }
        val raw = lookupSearch(query, source, kind) { onPartial?.invoke(ranked(query, it)) }
        val initial = ranked(query,raw)
        if (!hasGoodResult(query,initial.mapNotNull(Hit::track)) && query.length in 3..80) {
            if (source == Source.YT && initial.isNotEmpty()) onPartial?.invoke(initial)
            val alternatives = if (source == Source.YT && initial.isNotEmpty()) {
                listOfNotNull(transliterationQuery(query))
            } else alternativeQueries(query)
            for (alternative in alternatives) {
                ensureActive()
                val other = try { lookupTracks(alternative,source) } catch (_: Exception) { ensureActive(); continue }
                val candidates = ranked(alternative,other)
                if (hasGoodResult(alternative,candidates.mapNotNull(Hit::track)))
                    return@withContext (candidates + initial).distinctBy { it.track?.id }
            }
            if (source == Source.SC) {
                for (alternative in lookupIo { soundCloudSuggestions(query) }) {
                    ensureActive()
                    val other = try { lookupTracks(alternative,source) } catch (_: Exception) { ensureActive(); continue }
                    val candidates = ranked(alternative,other)
                    if (hasGoodResult(alternative,candidates.mapNotNull(Hit::track)))
                        return@withContext (candidates + initial).distinctBy { it.track?.id }
                }
            }
        }
        initial
    }

    private suspend fun <T> artistSection(block: () -> List<T>): Result<List<T>> = try {
        Result.success(lookupIo(block))
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    }

    private suspend fun openYoutubeArtist(hit: Hit): CollectionPage {
        val cleanName = youtubeArtistName(hit.name).ifBlank { hit.name.trim() }
        val channelId = youtubeChannelId(hit.artistId.ifBlank { hit.url })
        val isTopic = hit.musicArtist || hit.name != cleanName
        val lastError = AtomicReference<Throwable?>()

        suspend fun musicSongs(): List<Track> = try {
            lookupIo {
                val extractor = ServiceList.YouTube.getSearchExtractor(cleanName, listOf("music_songs"), "")
                extractor.fetchPage()
                extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
                    .filter { item ->
                        item.duration > 0 && (
                            (channelId.isNotEmpty() && youtubeChannelId(item.uploaderUrl.orEmpty()) == channelId) ||
                                artistMatches(cleanName, item.uploaderName.orEmpty())
                            )
                    }
                    .map { youtubeTrack(it).copy(musicCatalog = true) }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            lastError.set(e)
            emptyList()
        }

        suspend fun uploadsPlaylist(): List<Track> {
            if (!channelId.startsWith("UC")) return emptyList()
            for (prefix in listOf("UU", "UULF")) {
                val result = try {
                    lookupIo {
                        val extractor = ServiceList.YouTube.getPlaylistExtractor("https://www.youtube.com/playlist?list=$prefix${channelId.drop(2)}")
                        extractor.fetchPage()
                        extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
                            .filter { it.duration > 0 }
                            .map(::youtubeTrack)
                    }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    lastError.set(e)
                    emptyList()
                }
                if (result.isNotEmpty()) return result
            }
            return emptyList()
        }

        suspend fun channelVideos(): List<Track> = try {
            lookupIo {
                val channel = ServiceList.YouTube.getChannelExtractor(hit.url)
                channel.fetchPage()
                val tabs = channel.tabs
                if (tabs.isEmpty()) return@lookupIo emptyList()
                val ordered = buildList {
                    addAll(tabs.filter { it.contentFilters.contains("videos") })
                    addAll(tabs.filter { it.contentFilters.contains("tracks") && it !in this })
                    addAll(tabs.filter { it !in this })
                }
                for (tab in ordered) {
                    val items = runCatching {
                        val page = ServiceList.YouTube.getChannelTabExtractor(tab)
                        page.fetchPage()
                        page.initialPage.items.filterIsInstance<StreamInfoItem>()
                            .filter { it.duration > 0 }
                            .map(::youtubeTrack)
                    }.getOrElse { emptyList() }
                    if (items.isNotEmpty()) return@lookupIo items
                }
                emptyList()
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            lastError.set(e)
            emptyList()
        }

        return supervisorScope {
            val albumsDeferred = async {
                artistSection {
                    youtubeSearch(cleanName, Kind.ALBUM, music = true)
                        .filter { album ->
                            album.by.isBlank() || artistMatches(cleanName, album.by) ||
                                normalized(album.name).contains(normalized(cleanName))
                        }
                        .distinctBy(Hit::id)
                        .take(16)
                }
            }
            val tracks = if (isTopic) {
                val music = async { musicSongs() }
                val uploads = async { uploadsPlaylist() }
                (music.await() + uploads.await()).distinctBy(Track::id).ifEmpty { channelVideos() }
            } else {
                channelVideos().ifEmpty { uploadsPlaylist() }.ifEmpty { musicSongs() }
            }
            val albums = albumsDeferred.await()
            if (tracks.isEmpty() && albums.getOrNull().isNullOrEmpty()) {
                lastError.get()?.let { throw it }
                albums.getOrThrow()
            }
            CollectionPage(cleanName, tracks, albums.getOrNull().orEmpty())
        }
    }

    suspend fun resolveArtist(song: Track): Hit? = withContext(Dispatchers.IO) {
        val raw = youtubeArtistName(song.artist)
            .ifBlank { youtubeArtistName(song.uploader) }
            .ifBlank { song.artist.trim() }
        val primary = raw.split(Regex("""(?i)\s+(?:feat(?:uring)?\.?|ft\.?)\s+|\s*[,;]\s*"""), limit = 2)
            .first().trim().ifBlank { raw }
        if (primary.isBlank()) return@withContext null
        if (song.sc) {
            val scUser = runCatching {
                lookupIo { api("tracks/" + song.id.substringAfter(':')).jsonObject }
            }.getOrNull()?.obj("user")
            if (scUser != null && scUser.str("id").isNotBlank() &&
                webHost(scUser.str("permalink_url"), "soundcloud.com") &&
                (artistMatches(primary, scUser.str("username")) || artistMatches(primary, scUser.str("full_name")))
            ) {
                return@withContext Hit(
                    id = scUser.str("id"),
                    name = scUser.str("username"),
                    by = scUser.str("full_name"),
                    art = scUser.str("avatar_url").large(),
                    url = scUser.str("permalink_url"),
                    source = Source.SC,
                    kind = Kind.ARTIST,
                    verified = scUser.str("verified") == "true",
                    followers = scUser.str("followers_count").toLongOrNull() ?: -1L,
                    trackCount = scUser.str("track_count").toLongOrNull() ?: -1L,
                    artistId = scUser.str("id")
                )
            }
            return@withContext runCatching { search(primary, Source.SC, Kind.ARTIST).firstOrNull() }.getOrNull()
                ?: runCatching { search(primary, Source.YT, Kind.ARTIST).firstOrNull() }.getOrNull()
        }
        runCatching { search(primary, Source.YT, Kind.ARTIST).firstOrNull() }.getOrNull()
            ?: runCatching { search(primary, Source.SC, Kind.ARTIST).firstOrNull() }.getOrNull()
    }

    suspend fun open(hit: Hit): CollectionPage = withContext(Dispatchers.IO) {
        if (hit.kind == Kind.PLAYLIST || hit.kind == Kind.ALBUM) return@withContext playlist(hit.url, hit.source)
        if (hit.source == Source.SC) {
            val songsDeferred = async { artistSection { tracks("users/${hit.id}/tracks") } }
            val albumsDeferred = async {
                artistSection { api("users/${hit.id}/albums", "limit" to "20").jsonObject.scAlbums() }
            }
            val songs = songsDeferred.await()
            val albums = albumsDeferred.await()
            if (songs.getOrNull().isNullOrEmpty() && albums.getOrNull().isNullOrEmpty()) {
                songs.getOrThrow()
                albums.getOrThrow()
            }
            return@withContext CollectionPage(hit.name, songs.getOrNull().orEmpty(), albums.getOrNull().orEmpty())
        }
        openYoutubeArtist(hit)
    }

    suspend fun playlist(raw: String, source: Source = Source.SC): CollectionPage = lookupIo {
        var link = raw.trim()
        if (source == Source.SC) {
            require(webHost(link,"soundcloud.com"))
            if (link.toHttpUrl().host == "on.soundcloud.com") {
                http.newCall(Request.Builder().url(link).build()).executeScoped().use { link = it.request.url.toString() }
            }
            require(webHost(link,"soundcloud.com") && "/sets/" in link.toHttpUrl().encodedPath)
            link = link.substringBefore('?').substringBefore('#')
        }
        val service = if (source == Source.SC) ServiceList.SoundCloud else ServiceList.YouTube
        val captured = mutableMapOf<String,Track>()
        downloader.playlistData.set(captured)
        try {
            val extractor = service.getPlaylistExtractor(link)
            extractor.fetchPage()
            val result = mutableListOf<Track>()
            val pages = PlaylistPages()
            var page = extractor.initialPage
            while (true) {
                checkLookupActive()
                page.items.forEach {
                    checkLookupActive()
                    result += if (source == Source.SC) captured[it.url]
                        ?: scTrack(api("resolve","url" to it.url).jsonObject) else youtubeTrack(it)
                }
                if (!pages.advance(page.nextPage)) break
                page = extractor.getPage(page.nextPage)
            }
            require(result.isNotEmpty())
            CollectionPage(extractor.name, result)
        } finally { downloader.playlistData.remove() }
    }

    suspend fun warmYoutube(includeSolver: Boolean = true) = withContext(Dispatchers.IO) {
        try {
            lookupIo { fetchVisitorData() }
            val player = lookupIo { fetchYoutubePlayer() }
            if (includeSolver && player != null) {
                jsSolver.warmup(player.first, player.second)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun fetchYoutubePlayer(): Triple<String, String, Int?>? {
        val h = ytPlayerHash
        val js = ytPlayerJs
        if (h.isNotBlank() && js.isNotBlank() && System.currentTimeMillis() - ytPlayerFetched in 0..(6 * 3_600_000L)) {
            return Triple(h, js, ytPlayerSts)
        }
        synchronized(playerFetchLock) {
            val h2 = ytPlayerHash
            val js2 = ytPlayerJs
            if (h2.isNotBlank() && js2.isNotBlank() && System.currentTimeMillis() - ytPlayerFetched in 0..(6 * 3_600_000L)) {
                return Triple(h2, js2, ytPlayerSts)
            }
            return try {
                val iframeReq = Request.Builder()
                    .url("https://www.youtube.com/iframe_api")
                    .header("User-Agent", BROWSER)
                    .build()
                val iframeBody = http.newCall(iframeReq).executeScoped().use { r ->
                    if (!r.isSuccessful) {
                        logYt("iframe_api HTTP ${r.code}")
                        return@use ""
                    }
                    r.body?.string().orEmpty()
                }
                val hash = playerHashRegex.find(iframeBody)?.groupValues?.get(1) ?: run {
                    logYt("iframe_api hash not found len=${iframeBody.length}")
                    return null
                }
                val baseReq = Request.Builder()
                    .url("https://www.youtube.com/s/player/$hash/player_ias.vflset/en_US/base.js")
                    .header("User-Agent", BROWSER)
                    .build()
                val baseJs = http.newCall(baseReq).executeScoped(timeoutSeconds = 16).use { r ->
                    if (!r.isSuccessful) {
                        logYt("base.js HTTP ${r.code} hash=$hash")
                        return@use ""
                    }
                    r.body?.string().orEmpty()
                }
                if (baseJs.isBlank()) return null
                val sts = stsRegex.find(baseJs)?.groupValues?.get(1)?.toIntOrNull()
                ytPlayerHash = hash
                ytPlayerJs = baseJs
                ytPlayerSts = sts
                ytPlayerFetched = System.currentTimeMillis()
                logYt("loaded base.js hash=$hash len=${baseJs.length} sts=$sts")
                Triple(hash, baseJs, sts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logYt("fetchYoutubePlayer failed: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    private data class ResolvedFormat(val url: String, val unsolvedN: Boolean = false)

    private fun resolveFormatUrl(videoId: String, fmt: JsonObject): ResolvedFormat? {
        val itag = fmt.str("itag")
        val direct = fmt.str("url")
        val cipher = fmt.str("signatureCipher").ifBlank { fmt.str("cipher") }
        val baseUrl: String
        val s: String?
        val sp: String
        if (direct.isNotBlank()) {
            baseUrl = direct
            s = null
            sp = "signature"
        } else {
            if (cipher.isBlank()) {
                logYt("format video=$videoId itag=$itag missing url/cipher keys=${fmt.keys}")
                return null
            }
            val parsed = runCatching { "https://x/?$cipher".toHttpUrl() }.getOrElse {
                logYt("format video=$videoId itag=$itag bad cipher url")
                return null
            }
            baseUrl = parsed.queryParameter("url")?.takeIf { it.startsWith("https://") } ?: run {
                logYt("format video=$videoId itag=$itag cipher missing base url")
                return null
            }
            s = parsed.queryParameter("s")?.takeIf { it.isNotBlank() }
            sp = parsed.queryParameter("sp").orEmpty().ifBlank { "signature" }
        }
        if (!baseUrl.startsWith("https://")) {
            logYt("format video=$videoId itag=$itag non-https url hasUrl=${direct.isNotBlank()} hasCipher=${cipher.isNotBlank()}")
            return null
        }
        val parsedBase = runCatching { baseUrl.toHttpUrl() }.getOrNull()
        val nParam = parsedBase?.queryParameter("n")?.takeIf { it.isNotBlank() }
        var sig: String? = null
        var newN: String? = null
        if (s != null || nParam != null) {
            val player = fetchYoutubePlayer()
            val ejsResult = player?.let { (hash, js, _) ->
                jsSolver.solve(
                    playerHash = hash,
                    playerJs = js,
                    nChallenges = listOfNotNull(nParam),
                    sigChallenges = listOfNotNull(s)
                )
            }
            val allowRhinoFallback = jsSolver === NoopYoutubeJsSolver || player == null
            if (s != null) {
                sig = ejsResult?.sig?.get(s)?.takeIf { it.isNotBlank() }
                if (sig == null && allowRhinoFallback) {
                    sig = try {
                        YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, s).takeIf { it.isNotBlank() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logYt("deobfSig video=$videoId itag=$itag failed: ${e.javaClass.simpleName}")
                        null
                    }
                }
            }
            if (nParam != null) {
                newN = ejsResult?.n?.get(nParam)?.takeIf { it.isNotBlank() && it != nParam }
                if (newN == null) {
                    logYt("ejsFmt video=$videoId itag=$itag nUnsolved=true")
                }
            }
            logYt("ejsFmt video=$videoId itag=$itag sigSolved=${sig != null} nSolved=${newN != null}")
            if (s != null && sig == null) return null
            val withSig = if (s != null && sig != null) {
                baseUrl.toHttpUrl().newBuilder().setQueryParameter(sp, sig).build().toString()
            } else baseUrl
            if (nParam != null && newN != null) {
                return ResolvedFormat(withSig.toHttpUrl().newBuilder().setQueryParameter("n", newN).build().toString(), false)
            }
            return if (nParam != null) {
                val resolved = try {
                    YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, withSig)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logYt("deobfN video=$videoId itag=$itag failed: ${e.javaClass.simpleName}")
                    withSig
                }
                val stillUnsolved = resolved.toHttpUrlOrNull()?.queryParameter("n") == nParam
                ResolvedFormat(resolved, stillUnsolved)
            } else ResolvedFormat(withSig, false)
        }
        return ResolvedFormat(baseUrl, false)
    }

    private fun resolveHlsUrl(videoId: String, rawHls: String): String =
        deobfuscateManifestN(rawHls) { challenge ->
            val player = fetchYoutubePlayer()
            val ejsSolved = player?.let { (hash, js, _) ->
                val solved = jsSolver.solve(hash, js, nChallenges = listOf(challenge)).n[challenge]
                if (!solved.isNullOrBlank() && solved != challenge) {
                    logYt("ejsHlsN video=$videoId hash=$hash solved=true")
                    solved
                } else null
            }
            if (ejsSolved != null) return@deobfuscateManifestN ejsSolved
            if (jsSolver !== NoopYoutubeJsSolver && player != null) return@deobfuscateManifestN null
            try {
                val resolved = YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(
                    videoId, "https://x/?n=$challenge"
                )
                val newN = resolved.toHttpUrl().queryParameter("n")
                logYt("deobfHlsN video=$videoId changed=${!newN.isNullOrBlank() && newN != challenge}")
                newN
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logYt("deobfHlsN video=$videoId failed: ${e.javaClass.simpleName}")
                null
            }
        }

    private fun matchesFailedUrl(candidate: String, failedUrl: String?): Boolean {
        if (failedUrl.isNullOrBlank()) return false
        if (candidate == failedUrl) return true
        val c = candidate.toHttpUrlOrNull() ?: return false
        val f = failedUrl.toHttpUrlOrNull() ?: return false
        if (c.host != f.host || c.encodedPath != f.encodedPath) return false
        val ci = c.queryParameter("itag")
        val fi = f.queryParameter("itag")
        return ci != null && ci == fi
    }

    private fun extractFromPlayerJson(
        root: JsonObject, videoId: String, item: Track, original: Track?, preferHls: Boolean,
        relaxed: Boolean = false, failedUrls: List<String> = emptyList(),
        onUnsolvedN: () -> Unit = {}
    ): Address? {
        if (!root.obj("playabilityStatus").str("status").equals("OK", true)) return null
        val details = root.obj("videoDetails")
        val actual = if (original == null) item else {
            val artist = details.str("author")
            val stream = item.copy(
                title = details.str("title"),
                artist = artist,
                uploader = artist,
                duration = details.num("lengthSeconds").coerceAtLeast(0) * 1000
            )
            val ok = matches(original, listOf(stream)).isNotEmpty() ||
                (relaxed && looseYoutubeMatches(original, listOf(stream)).isNotEmpty())
            if (!ok) return null
            stream
        }
        val sd = root.obj("streamingData")
        val rawHls = sd.str("hlsManifestUrl").takeIf { it.startsWith("https://") }
        val audioFormats = sd.array("adaptiveFormats").filter { it.str("mimeType").startsWith("audio/", true) }
        val q = audioQuality
        val sortedAudio = audioFormats.sortedWith(
            compareByDescending<JsonObject> { fmt ->
                val track = fmt.obj("audioTrack")
                val id = track.str("id").lowercase(java.util.Locale.ROOT)
                track.str("audioIsDefault") == "true" || (track.isEmpty() && !id.contains("dub"))
            }.thenByDescending { fmt ->
                val br = (fmt.num("averageBitrate").takeIf { b -> b > 0 } ?: fmt.num("bitrate")).coerceAtLeast(0L)
                val mime = fmt.str("mimeType").lowercase(java.util.Locale.ROOT)
                val isOpus = "opus" in mime || "webm" in mime
                val isAac = "mp4a" in mime || "mp4" in mime || "aac" in mime
                when (q) {
                    AudioQuality.MAX_HQ -> {
                        // Opus 160k (~256-320k MP3 quality) beats AAC 128k; AAC 256k beats Opus 160k
                        val codecBonus = when {
                            isOpus -> 45_000L
                            isAac -> 15_000L
                            else -> 0L
                        }
                        br + codecBonus
                    }
                    AudioQuality.STANDARD -> {
                        // Balanced ~128-160k stream, preferring Opus efficiency
                        val dist = kotlin.math.abs(br - 140_000L)
                        -(dist - if (isOpus) 20_000L else 0L)
                    }
                    AudioQuality.SAVER -> {
                        // Lowest usable bitrate >= 45 kbps, preferring Opus
                        if (br in 1..44_999L) -1_000_000L - br
                        else -(br - if (isOpus) 15_000L else 0L)
                    }
                }
            }
        )
        if (sortedAudio.isNotEmpty()) {
            val sample = sortedAudio.first()
            logYt("audioSample video=$videoId count=${sortedAudio.size} itag=${sample.str("itag")} keys=${sample.keys} sabr=${sd.str("serverAbrStreamingUrl").isNotEmpty()}")
        } else {
            logYt("audioSample video=$videoId count=0 adaptive=${sd.array("adaptiveFormats").size} formats=${sd.array("formats").size} sabr=${sd.str("serverAbrStreamingUrl").isNotEmpty()}")
        }
        val recording by lazy { if (original != null) json.encodeToString(Recording(actual)) else null }
        fun address(url: String, hls: Boolean) =
            Address(original?.id ?: item.id, url, hls, System.currentTimeMillis(), original != null, recording)
        fun tryHls(): Address? {
            if (rawHls == null) return null
            val resolved = resolveHlsUrl(videoId, rawHls)
            if (failedUrls.any { matchesFailedUrl(resolved, it) }) return null
            logYt("selected HLS stream")
            return address(resolved, true)
        }
        fun tryAudio(): Address? {
            for (fmt in sortedAudio) {
                val resolved = resolveFormatUrl(videoId, fmt) ?: continue
                if (!failedUrls.any { matchesFailedUrl(resolved.url, it) }) {
                    if (resolved.unsolvedN) onUnsolvedN()
                    return address(resolved.url, false)
                }
            }
            return null
        }
        fun tryMuxed(): Address? {
            val muxed = sd.array("formats")
                .sortedBy { it.num("bitrate").takeIf { b -> b > 0 } ?: Long.MAX_VALUE }
            for (fmt in muxed) {
                val resolved = resolveFormatUrl(videoId, fmt) ?: continue
                if (!failedUrls.any { matchesFailedUrl(resolved.url, it) }) {
                    if (resolved.unsolvedN) onUnsolvedN()
                    return address(resolved.url, false)
                }
            }
            return null
        }
        return if (preferHls && !(q == AudioQuality.MAX_HQ && sortedAudio.isNotEmpty())) {
            tryHls() ?: tryAudio() ?: tryMuxed()
        } else {
            tryAudio() ?: tryHls() ?: tryMuxed()
        }
    }

    private fun fetchVisitorData(): String {
        val cached = ytVisitorData
        if (cached.isNotBlank() && System.currentTimeMillis() - ytVisitorFetched in 0..(6 * 3_600_000L)) {
            return cached
        }
        synchronized(visitorFetchLock) {
            val cached2 = ytVisitorData
            if (cached2.isNotBlank() && System.currentTimeMillis() - ytVisitorFetched in 0..(6 * 3_600_000L)) {
                return cached2
            }
            val body = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "WEB")
                        put("clientVersion", "2.20260805.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    }
                }
            }
            return try {
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                    .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("User-Agent", BROWSER)
                    .build()
                http.newCall(req).executeScoped().use { r ->
                    if (!r.isSuccessful) return@use ""
                    val data = json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject
                        .obj("responseContext").str("visitorData")
                    if (data.isNotBlank()) {
                        ytVisitorData = data
                        ytVisitorFetched = System.currentTimeMillis()
                    }
                    data
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
        }
    }

    private fun postInnertubePlayer(
        body: JsonObject,
        headers: Map<String, String>,
        endpoint: String = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    ): JsonObject {
        val request = Request.Builder()
            .url(endpoint)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        http.newCall(request).executeScoped().use { r ->
            if (!r.isSuccessful) throw HttpFailure(r.code)
            return json.parseToJsonElement(r.body?.string() ?: throw IOException("Empty response")).jsonObject
        }
    }

    private data class FailedStream(val client: String?, val hls: Boolean)
    private fun parseFailedStream(failedUrl: String?): FailedStream? {
        if (failedUrl.isNullOrBlank()) return null
        val parsed = failedUrl.toHttpUrlOrNull() ?: return FailedStream(null, ".m3u8" in failedUrl || "/hls_" in failedUrl)
        val path = parsed.encodedPath
        val hls = ".m3u8" in path || "/hls_" in path || ".m3u8" in failedUrl
        val rawClient = parsed.queryParameter("c")
            ?: Regex("""/c/([^/]+)/""").find(path)?.groupValues?.get(1)
        val normalized = rawClient?.uppercase(java.util.Locale.ROOT)
        val mapped = if (normalized == null && hls && webHost(failedUrl, "googlevideo.com") &&
            "/api/manifest/hls_" in path && ytAuth.signedIn) {
            "WEB_SAFARI_AUTH"
        } else if (ytAuth.signedIn) when (normalized) {
            "WEB_REMIX" -> "WEB_REMIX_AUTH"
            "TVHTML5" -> "TVHTML5_SAMSUNG_AUTH"
            "WEB" -> "WEB_SAFARI_AUTH"
            "MWEB" -> "MWEB_AUTH"
            else -> normalized
        } else normalized
        return FailedStream(mapped, hls)
    }

    private fun readBoundedText(body: okhttp3.ResponseBody?, limit: Int = 256 * 1024): String {
        val source = body?.source() ?: return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = source.read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray().decodeToString()
    }

    private fun extractQuotedUri(line: String): String? =
        Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.takeIf { it.startsWith("https://") }

    private fun firstHlsMasterUri(manifest: String): String? {
        val lines = manifest.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        lines.firstOrNull { it.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in it }
            ?.let(::extractQuotedUri)?.let { return it }
        lines.firstOrNull { it.startsWith("#EXT-X-MAP:") }
            ?.let(::extractQuotedUri)?.let { return it }
        return lines.firstOrNull { it.startsWith("https://") }
    }

    private fun firstHlsSegmentUri(playlist: String): String? {
        val lines = playlist.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        lines.firstOrNull { it.startsWith("#EXT-X-MAP:") }
            ?.let(::extractQuotedUri)?.let { return it }
        return lines.firstOrNull { it.startsWith("https://") }
    }

    private fun probeCall(url: String, rangeHeader: String? = null): okhttp3.Response {
        val builder = Request.Builder().url(url)
        if (rangeHeader != null) builder.header("Range", rangeHeader)
        val req = youtubeStreamRequest(builder.build())
        val call = http.newCall(req)
        lookup.get()?.let { owner ->
            owner.call.set(call)
            checkLookupActive()
        }
        call.timeout().timeout(5, TimeUnit.SECONDS)
        return call.execute()
    }

    private fun verifyYoutubeStream(clientName: String, address: Address): Boolean {
        if (!webHost(address.url, "googlevideo.com")) return true
        return try {
            if (!address.hls) {
                probeCall(address.url, rangeHeader = "bytes=0-0").use { r ->
                    if (!r.isSuccessful) {
                        logYt("probe $clientName HTTP ${r.code} hls=false host=${r.request.url.host}")
                        false
                    } else true
                }
            } else {
                val master = probeCall(address.url).use { r ->
                    if (!r.isSuccessful) {
                        logYt("probe $clientName master HTTP ${r.code} host=${r.request.url.host}")
                        return false
                    }
                    readBoundedText(r.body).trimStart()
                }
                if (!master.startsWith("#EXTM3U")) {
                    logYt("probe $clientName master invalid_m3u8")
                    return false
                }
                val nextUri = firstHlsMasterUri(master) ?: run {
                    logYt("probe $clientName master empty")
                    return false
                }
                val isSubPlaylist = ".m3u8" in nextUri || "/hls_playlist/" in nextUri || "/api/manifest/" in nextUri
                val segmentUri = if (isSubPlaylist) {
                    val sub = probeCall(nextUri).use { r ->
                        if (!r.isSuccessful) {
                            logYt("probe $clientName playlist HTTP ${r.code} host=${r.request.url.host}")
                            return false
                        }
                        readBoundedText(r.body).trimStart()
                    }
                    if (!sub.startsWith("#EXTM3U")) {
                        logYt("probe $clientName playlist invalid_m3u8")
                        return false
                    }
                    firstHlsSegmentUri(sub) ?: run {
                        logYt("probe $clientName playlist empty")
                        return false
                    }
                } else nextUri
                probeCall(segmentUri, rangeHeader = "bytes=0-0").use { r ->
                    if (!r.isSuccessful) {
                        logYt("probe $clientName segment HTTP ${r.code} host=${r.request.url.host}")
                        false
                    } else true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logYt("probe $clientName failed: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun youtubeInnertubePlayer(
        videoId: String, item: Track, original: Track?, preferHls: Boolean,
        skipVisionOs: Boolean = false, relaxed: Boolean = false, skipWebSafari: Boolean = false,
        failedUrl: String? = null, failedUrls: List<String> = listOfNotNull(failedUrl),
        failedClients: List<String> = emptyList(),
        verifyStreams: Boolean = false
    ): Address {
        var sawBotCheck = false
        var sawAgeRestricted = false
        var lastReason = ""
        var unsolvedFallback: Address? = null
        val allFailed = (failedUrls + listOfNotNull(failedUrl)).distinct()
        val failedStreams = allFailed.mapNotNull(::parseFailedStream)
        val skipClients = (failedStreams.mapNotNull { it.client } + failedClients).toSet()
        if (skipClients.isNotEmpty()) logYt("retry video=$videoId skip=$skipClients")
        if (preferredYtClient in skipClients) preferredYtClient = null
        val visitorData = fetchVisitorData()
        var stsLoaded = false
        var cachedSts: Int? = null
        fun ensureSts(): Int? {
            if (!stsLoaded) {
                stsLoaded = true
                cachedSts = fetchYoutubePlayer()?.third
                    ?: if (jsSolver === NoopYoutubeJsSolver) {
                        runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
                    } else null
            }
            return cachedSts
        }
        val cpn = runCatching { YoutubeParsingHelper.generateContentPlaybackNonce() }.getOrDefault("")

        fun inspect(clientName: String, root: JsonObject) {
            val ps = root.obj("playabilityStatus")
            val status = ps.str("status")
            val reason = ps.str("reason")
            val sd = root.obj("streamingData")
            logYt("$clientName video=$videoId status=$status adaptive=${sd.array("adaptiveFormats").size} formats=${sd.array("formats").size} hls=${sd.str("hlsManifestUrl").isNotEmpty()}")
            if (status.equals("LOGIN_REQUIRED", true)) {
                val lower = reason.lowercase(java.util.Locale.ROOT)
                if ("bot" in lower) { sawBotCheck = true; lastReason = reason }
                if ("age" in lower || "inappropriate" in lower) { sawAgeRestricted = true; lastReason = reason }
            }
        }

        fun JsonObjectBuilder.playbackCtx(withSts: Boolean) {
            if (withSts) {
                ensureSts()?.let { sts ->
                    putJsonObject("playbackContext") {
                        putJsonObject("contentPlaybackContext") {
                            put("signatureTimestamp", sts)
                        }
                    }
                }
            }
        }

        fun attempt(
            clientName: String,
            body: JsonObject,
            headers: Map<String, String>,
            endpoint: String = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
            autoPreferHls: Boolean = false,
            ignoreFailedMatch: Boolean = false
        ): Address? {
            checkLookupActive()
            return try {
                val parsed = postInnertubePlayer(body, headers, endpoint)
                inspect(clientName, parsed)
                val hasHls = parsed.obj("streamingData").str("hlsManifestUrl").startsWith("https://")
                val effectivePreferHls = preferHls || (autoPreferHls && ytPoToken.isBlank() && hasHls)
                var unsolvedN = false
                val candidate = extractFromPlayerJson(
                    parsed, videoId, item, original, effectivePreferHls, relaxed,
                    failedUrls = if (ignoreFailedMatch) emptyList() else allFailed,
                    onUnsolvedN = { unsolvedN = true }
                ) ?: return null
                val needsProbe = verifyStreams ||
                    (clientName == "WEB_SAFARI_AUTH" && candidate.hls) ||
                    (clientName in setOf("WEB_REMIX_AUTH", "MWEB_AUTH", "MWEB") && !candidate.hls && "pot=" !in candidate.url)
                if (unsolvedN) {
                    logYt("$clientName video=$videoId unsolvedN=true deferring as fallback")
                    if (unsolvedFallback == null && verifyYoutubeStream(clientName, candidate)) {
                        unsolvedFallback = candidate.withClient(clientName)
                    }
                    return null
                }
                if (needsProbe && !verifyYoutubeStream(clientName, candidate)) return null
                if (!candidate.hls) preferredYtClient = clientName
                candidate.withClient(clientName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logYt("$clientName video=$videoId error=${e.javaClass.simpleName}")
                null
            }
        }

        fun baseHeaders(name: String, version: String): MutableMap<String, String> = mutableMapOf(
            "X-YouTube-Client-Name" to name,
            "X-YouTube-Client-Version" to version
        ).apply {
            if (visitorData.isNotBlank()) put("X-Goog-Visitor-Id", visitorData)
        }

        class ClientSpec(
            val name: String,
            val anonymous: Boolean,
            val run: () -> Address?
        )

        val specs = mutableListOf<ClientSpec>()

        // 1. Authenticated clients ordered by live latency and HTTP 206 reliability.
        if (ytAuth.signedIn) {
            val cookies = ytAuth.cookies
            val safariUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"
            val safariUaHeader = safariUa.removeSuffix(",gzip(gfe)")
            val samsungUa = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
            val ytOriginAuth = sapisidHash(cookies, "https://www.youtube.com")
            val mwebOriginAuth = sapisidHash(cookies, "https://m.youtube.com") ?: ytOriginAuth

            if (ytOriginAuth != null) {
                specs += ClientSpec("TVHTML5_SAMSUNG_AUTH", false) {
                    val tvSamsungBody = buildJsonObject {
                        putJsonObject("context") {
                            putJsonObject("client") {
                                put("clientName", "TVHTML5")
                                put("clientVersion", "5.20260707")
                                put("deviceMake", "Samsung")
                                put("deviceModel", "UKS9800")
                                put("userAgent", samsungUa)
                                put("osName", "Tizen")
                                put("osVersion", "2.4.0")
                                put("hl", "en")
                                put("gl", "US")
                                if (visitorData.isNotBlank()) put("visitorData", visitorData)
                            }
                        }
                        playbackCtx(withSts = true)
                        put("videoId", videoId)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                    }
                    val tvSamsungHeaders = baseHeaders("7", "5.20260707").apply {
                        put("User-Agent", samsungUa)
                        put("Cookie", cookies)
                        put("Authorization", ytOriginAuth)
                        put("Origin", "https://www.youtube.com")
                        put("X-Origin", "https://www.youtube.com")
                        put("X-Goog-AuthUser", "0")
                    }
                    attempt("TVHTML5_SAMSUNG_AUTH", tvSamsungBody, tvSamsungHeaders, ignoreFailedMatch = verifyStreams && allFailed.size == 1 && "TVHTML5_SAMSUNG_AUTH" in skipClients)
                }

                if (!skipWebSafari) {
                    specs += ClientSpec("WEB_SAFARI_AUTH", false) {
                        val webSafariBody = buildJsonObject {
                            putJsonObject("context") {
                                putJsonObject("client") {
                                    put("clientName", "WEB")
                                    put("clientVersion", "2.20260708.00.00")
                                    put("userAgent", safariUa)
                                    put("hl", "en")
                                    put("gl", "US")
                                    if (visitorData.isNotBlank()) put("visitorData", visitorData)
                                }
                            }
                            playbackCtx(withSts = true)
                            put("videoId", videoId)
                            put("contentCheckOk", true)
                            put("racyCheckOk", true)
                        }
                        val webSafariHeaders = baseHeaders("1", "2.20260708.00.00").apply {
                            put("User-Agent", safariUaHeader)
                            put("Cookie", cookies)
                            put("Authorization", ytOriginAuth)
                            put("Origin", "https://www.youtube.com")
                            put("Referer", "https://www.youtube.com/watch?v=$videoId")
                            put("X-Origin", "https://www.youtube.com")
                            put("X-Goog-AuthUser", "0")
                        }
                        attempt("WEB_SAFARI_AUTH", webSafariBody, webSafariHeaders, autoPreferHls = true)
                    }
                }

                specs += ClientSpec("MWEB_AUTH", false) {
                    val mwebAuthBody = buildJsonObject {
                        putJsonObject("context") {
                            putJsonObject("client") {
                                put("clientName", "MWEB")
                                put("clientVersion", "2.20260708.05.00")
                                put("userAgent", "$MOBILE_UA,gzip(gfe)")
                                put("hl", "en")
                                put("gl", "US")
                                if (visitorData.isNotBlank()) put("visitorData", visitorData)
                            }
                        }
                        playbackCtx(withSts = true)
                        put("videoId", videoId)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                    }
                    val mwebAuthHeaders = baseHeaders("2", "2.20260708.05.00").apply {
                        put("User-Agent", MOBILE_UA)
                        put("Cookie", cookies)
                        put("Authorization", mwebOriginAuth ?: ytOriginAuth)
                        put("Origin", "https://m.youtube.com")
                        put("Referer", "https://m.youtube.com/watch?v=$videoId")
                        put("X-Origin", "https://m.youtube.com")
                        put("X-Goog-AuthUser", "0")
                    }
                    attempt("MWEB_AUTH", mwebAuthBody, mwebAuthHeaders, "https://m.youtube.com/youtubei/v1/player?prettyPrint=false")
                }
            }

            sapisidHash(cookies, "https://music.youtube.com")?.let { auth ->
                specs += ClientSpec("WEB_REMIX_AUTH", false) {
                    val remixBody = buildJsonObject {
                        putJsonObject("context") {
                            putJsonObject("client") {
                                put("clientName", "WEB_REMIX")
                                put("clientVersion", "1.20260707.12.00")
                                put("hl", "en")
                                put("gl", "US")
                                if (visitorData.isNotBlank()) put("visitorData", visitorData)
                            }
                        }
                        playbackCtx(withSts = true)
                        if (ytPoToken.isNotBlank()) {
                            putJsonObject("serviceIntegrityDimensions") {
                                put("poToken", ytPoToken)
                            }
                        }
                        put("videoId", videoId)
                        put("contentCheckOk", true)
                        put("racyCheckOk", true)
                    }
                    val remixHeaders = baseHeaders("67", "1.20260707.12.00").apply {
                        put("User-Agent", BROWSER)
                        put("Cookie", cookies)
                        put("Authorization", auth)
                        put("Origin", "https://music.youtube.com")
                        put("Referer", "https://music.youtube.com/")
                        put("X-Origin", "https://music.youtube.com")
                        put("X-Goog-AuthUser", "0")
                    }
                    attempt("WEB_REMIX_AUTH", remixBody, remixHeaders, "https://music.youtube.com/youtubei/v1/player?prettyPrint=false")
                }
            }
        }

        // 2. Anonymous clients.
        specs += ClientSpec("IOS_PRODUCER", true) {
            val iosProducerBody = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "IOS_PRODUCER")
                        put("clientVersion", "0.147.945")
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("userAgent", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                    }
                }
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            attempt(
                "IOS_PRODUCER",
                iosProducerBody,
                baseHeaders("92", "0.147.945").apply {
                    put("User-Agent", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
                }
            )
        }
        specs += ClientSpec("ANDROID_VR", true) {
            val vrBody = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "ANDROID_VR")
                        put("clientVersion", "1.65.10")
                        put("deviceMake", "Oculus")
                        put("deviceModel", "Quest 3")
                        put("osName", "Android")
                        put("osVersion", "12L")
                        put("androidSdkVersion", 32)
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                    }
                }
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            attempt("ANDROID_VR", vrBody, baseHeaders("28", "1.65.10").apply { put("User-Agent", ANDROID_VR_UA) })
        }

        if (!skipVisionOs) {
            specs += ClientSpec("VISIONOS", true) {
                val visionBody = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "VISIONOS")
                            put("clientVersion", "1.04")
                            put("clientScreen", "WATCH")
                            put("deviceMake", "Apple")
                            put("deviceModel", "RealityDevice17,1")
                            put("osName", "visionOS")
                            put("osVersion", "26.6.0.23O770")
                            put("hl", "en")
                            put("gl", "US")
                            if (visitorData.isNotBlank()) put("visitorData", visitorData)
                        }
                    }
                    put("videoId", videoId)
                    if (cpn.isNotBlank()) put("cpn", cpn)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }
                attempt(
                    "VISIONOS",
                    visionBody,
                    baseHeaders("101", "1.04").apply {
                        put("User-Agent", YoutubeParsingHelper.getVisionOsUserAgent(Localization.DEFAULT))
                        put("X-Goog-Api-Format-Version", "2")
                    }
                )
            }
        }

        specs += ClientSpec("IOS", true) {
            val iosBody = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "IOS")
                        put("clientVersion", "20.10.4")
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                    }
                }
                put("videoId", videoId)
                if (cpn.isNotBlank()) put("cpn", cpn)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            attempt("IOS", iosBody, baseHeaders("5", "20.10.4").apply { put("User-Agent", IOS_UA) })
        }

        specs += ClientSpec("TVHTML5_SIMPLY_EMBEDDED_PLAYER", true) {
            val embedBody = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                        put("clientVersion", "2.0")
                        put("clientScreen", "EMBED")
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                    }
                    putJsonObject("thirdParty") {
                        put("embedUrl", "https://www.youtube.com/")
                    }
                }
                playbackCtx(withSts = true)
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            attempt(
                "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                embedBody,
                baseHeaders("85", "2.0").apply {
                    put("User-Agent", BROWSER)
                    put("Origin", "https://www.youtube.com")
                    put("Referer", "https://www.youtube.com/")
                }
            )
        }

        specs += ClientSpec("MWEB", true) {
            val mwebBody = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "MWEB")
                        put("clientVersion", "2.20250925.01.00")
                        put("hl", "en")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                    }
                }
                playbackCtx(withSts = true)
                if (ytPoToken.isNotBlank()) {
                    putJsonObject("serviceIntegrityDimensions") {
                        put("poToken", ytPoToken)
                    }
                }
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
            }
            attempt(
                "MWEB",
                mwebBody,
                baseHeaders("2", "2.20250925.01.00").apply {
                    put("User-Agent", MOBILE_UA)
                    put("Origin", "https://m.youtube.com")
                    put("Referer", "https://m.youtube.com/")
                }
            )
        }

        val hlsClients = setOf("WEB_SAFARI_AUTH", "IOS_PRODUCER", "IOS", "VISIONOS")
        val preferred = preferredYtClient
        val ordered = specs
            .filterNot { it.name in skipClients }
            .sortedWith(
                compareBy<ClientSpec> { if (it.name == preferred) 0 else 1 }
                    .thenBy { if (preferHls && it.name !in hlsClients) 1 else 0 }
            )

        for (spec in ordered) {
            if (ytAuth.signedIn && spec.anonymous && sawBotCheck) break
            spec.run()?.let { return it }
        }

        if (verifyStreams && allFailed.size == 1 && "TVHTML5_SAMSUNG_AUTH" in skipClients) {
            specs.firstOrNull { it.name == "TVHTML5_SAMSUNG_AUTH" }?.run()?.let { return it }
        }

        unsolvedFallback?.let {
            logYt("using unsolvedN fallback client=${it.client} video=$videoId")
            return it
        }

        if (sawBotCheck || sawAgeRestricted) throw YoutubeAccessException(sawBotCheck, sawAgeRestricted, lastReason)
        throw IOException("Audio unavailable")
    }

    private fun youtubeVideoId(item: Track): String =
        runCatching { ServiceList.YouTube.streamLHFactory.getId(item.url) }
            .getOrElse { item.id.substringAfter("yt:", "") }

    private fun youtubeAddress(
        item: Track, original: Track? = null, preferHls: Boolean = false, relaxed: Boolean = false,
        failedUrls: List<String> = emptyList(), failedClients: List<String> = emptyList(),
        verifyStreams: Boolean = false
    ): Address {
        val videoId = youtubeVideoId(item)
        if (ytAuth.signedIn && videoId.isNotBlank()) {
            return youtubeInnertubePlayer(
                videoId, item, original, preferHls, relaxed = relaxed,
                failedUrls = failedUrls, failedClients = failedClients, verifyStreams = verifyStreams
            )
        }
        val watchUrl = if (videoId.isNotBlank()) "https://www.youtube.com/watch?v=$videoId" else item.url
        val primary = try {
            if (failedUrls.isNotEmpty() || failedClients.isNotEmpty()) {
                if (videoId.isNotBlank()) {
                    return youtubeInnertubePlayer(
                        videoId, item, original, preferHls, relaxed = relaxed,
                        failedUrls = failedUrls, failedClients = failedClients, verifyStreams = verifyStreams
                    )
                }
            }
            val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl)
            extractor.fetchPage()
            // Recheck actual stream metadata. Search cards can be stale or omit a version suffix.
            val actual = if (original == null) item else {
                val artist = extractor.uploaderName
                val stream = item.copy(
                    title = extractor.name, artist = artist, uploader = artist,
                    duration = extractor.length.coerceAtLeast(0) * 1000
                )
                val ok = matches(original, listOf(stream)).isNotEmpty() ||
                    (relaxed && looseYoutubeMatches(original, listOf(stream)).isNotEmpty())
                if (!ok) throw DifferentRecordingException()
                stream
            }
            val q = audioQuality
            val bestAudio = extractor.audioStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("https://") }
                .sortedWith(
                    compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                        it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
                    }.thenByDescending { stream ->
                        val br = stream.averageBitrate.coerceAtLeast(0).toLong()
                        val codec = (stream.codec ?: "").lowercase(java.util.Locale.ROOT)
                        val isOpus = "opus" in codec
                        val isAac = "mp4a" in codec || "aac" in codec
                        when (q) {
                            AudioQuality.MAX_HQ -> br + (if (isOpus) 45L else if (isAac) 15L else 0L)
                            AudioQuality.STANDARD -> -(kotlin.math.abs(br - 140L) - if (isOpus) 20L else 0L)
                            AudioQuality.SAVER -> if (br in 1..44L) -1_000_000L else -(br - if (isOpus) 15L else 0L)
                        }
                    }
                )
                .firstOrNull()
            val hlsUrl = runCatching { extractor.hlsUrl }.getOrDefault("").takeIf { it.startsWith("https://") }
            val muxed = extractor.videoStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("https://") }
                .minByOrNull { it.height.takeIf { h -> h > 0 } ?: Int.MAX_VALUE }
            val recording = if (original != null) json.encodeToString(Recording(actual)) else null
            when {
                preferHls && hlsUrl != null -> Address(original?.id ?: item.id, hlsUrl, true, System.currentTimeMillis(), original != null, recording)
                bestAudio != null -> Address(original?.id ?: item.id, bestAudio.content, false, System.currentTimeMillis(), original != null, recording)
                hlsUrl != null -> Address(original?.id ?: item.id, hlsUrl, true, System.currentTimeMillis(), original != null, recording)
                muxed != null -> Address(original?.id ?: item.id, muxed.content, false, System.currentTimeMillis(), original != null, recording)
                else -> throw IOException("Audio unavailable")
            }
        } catch (e: DifferentRecordingException) {
            throw e
        } catch (e: Exception) {
            logYt("NewPipe video=$videoId failed: ${e.javaClass.simpleName}")
            if (videoId.isBlank()) throw e
            return youtubeInnertubePlayer(
                videoId, item, original, preferHls, relaxed = relaxed,
                failedUrls = failedUrls, failedClients = failedClients, verifyStreams = verifyStreams
            )
        }
        return primary
    }

    private class DifferentRecordingException : IOException("Different recording")

    private suspend fun youtubeAlternative(
        song: Track, query: String,
        failedUrls: List<String> = emptyList(),
        failedClients: List<String> = emptyList()
    ): Address? = withYoutubePages(query, Kind.TRACK) { early, all ->
        fun otherTracks(page: List<Hit>) = page.mapNotNull(Hit::track).filter { it.id != song.id }
        var botBlocked = false
        val verify = failedUrls.isNotEmpty() || failedClients.isNotEmpty()
        suspend fun attempt(match: Track, relaxed: Boolean = false): Address? = try {
            lookupIo {
                youtubeAddress(
                    match, song, relaxed = relaxed,
                    failedUrls = failedUrls, failedClients = failedClients, verifyStreams = verify
                )
            }
        } catch (e: YoutubeAccessException) {
            if (e.botCheck) botBlocked = true
            null
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        val first = matches(song, otherTracks(early)).firstOrNull()
        if (first != null) {
            attempt(first)?.let { return@withYoutubePages it }
            if (botBlocked) return@withYoutubePages null
        }
        val candidates = otherTracks(all())
        val strict = matches(song, candidates)
        val remaining = if (first == null) 3 else 2
        for (match in strict.filterNot { it.id == first?.id }.take(remaining)) {
            attempt(match)?.let { return@withYoutubePages it }
            if (botBlocked) return@withYoutubePages null
        }
        val strictIds = strict.mapTo(mutableSetOf()) { it.id }
        val relaxed = looseYoutubeMatches(song, candidates).filter { it.id !in strictIds }
        for (match in relaxed.take(3)) {
            attempt(match, relaxed = true)?.let { return@withYoutubePages it }
            if (botBlocked) return@withYoutubePages null
        }
        null
    }

    private fun publicBytes(link: String,limit: Int,range: Boolean=false): ByteArray {
        require(isSoundCloudMedia(link)) { "Unexpected SoundCloud media host" }
        val request=Request.Builder().url(link).header("User-Agent",BROWSER)
        if(range) request.header("Range","bytes=0-${limit-1}")
        http.newCall(request.build()).executeScoped().use { r ->
            if(!r.isSuccessful) throw HttpFailure(r.code)
            val source=checkNotNull(r.body).source()
            val out=ByteArrayOutputStream()
            val buf=ByteArray(8192)
            while(out.size()<limit) {
                val n=source.read(buf,0,minOf(buf.size,limit-out.size()))
                if(n<0) break
                out.write(buf,0,n)
            }
            return out.toByteArray()
        }
    }

    // Only the publicly offered preview is sampled from the original release.
    private fun previewExcerpt(song: Track): ByteArray {
        val o=api("tracks/"+song.id.substringAfter(':')).jsonObject
        val clip=o.obj("media").array("transcodings").first {
            it.str("snipped")=="true" && it.str("url").startsWith(API) &&
                it.obj("format").str("protocol")=="progressive"
        }
        val link=api(clip.str("url"),"track_authorization" to o.str("track_authorization")).jsonObject.str("url")
        return publicBytes(link,384*1024,range=true)
    }

    // Read only the first segments of an independently playable public upload.
    private fun candidateExcerpt(address: Address): ByteArray {
        val budget=768*1024
        if(!address.hls) return publicBytes(address.url,budget,range=true)
        val manifest=publicBytes(address.url,128*1024).decodeToString()
        require(manifest.startsWith("#EXTM3U") && "#EXT-X-KEY:" !in manifest && "#EXT-X-BYTERANGE" !in manifest)
        val out=ByteArrayOutputStream()
        var seconds=0.0
        var duration=0.0
        var pieces=0
        for(line in manifest.lineSequence().map { it.trim() }) {
            if(line.startsWith("#EXTINF:")) duration=line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: break
            val init=line.startsWith("#EXT-X-MAP:")
            val link=when {
                init -> line.substringAfter("URI=\"").substringBefore('"')
                line.startsWith("https://") -> line
                else -> continue
            }
            if(++pieces>8 || out.size()>=budget) break
            out.write(publicBytes(link,budget-out.size()))
            if(!init) seconds+=duration
            if(seconds>=16.5) break
        }
        return out.toByteArray()
    }

    private suspend fun envelope(t: Track): List<Int> {
        require(webHost(t.wave,"sndcdn.com"))
        return waveLocks[t.wave.hashCode().and(7)].withLock {
            synchronized(envelopes) { envelopes[t.wave] }?.let { return@withLock it }
            val peaks=readPublic {
                val data=json.parseToJsonElement(publicBytes(t.wave,64*1024).decodeToString()).jsonObject
                data.getValue("samples").jsonArray.map { it.jsonPrimitive.int }
            }
            if(peaks.isNotEmpty()) synchronized(envelopes) { envelopes[t.wave]=peaks }
            peaks
        }
    }

    private suspend fun soundCloudAlternative(song: Track,query: String): Address? {
        val candidates=lookupTracks(query,Source.SC).mapNotNull(Hit::track)
            .filter { it.id!=song.id && !it.preview }
        if (!song.sc) {
            for (candidate in matches(song, candidates).take(2)) {
                val audio = try { soundCloudAddress(candidate, allowAlternate = false) }
                    catch (_: Exception) { currentCoroutineContext().ensureActive(); continue }
                return audio.copy(id = song.id, alternate = true, recording = json.encodeToString(Recording(candidate)))
            }
            return null
        }
        val sameId=candidates.filter { song.isrc.isNotBlank() && it.isrc.equals(song.isrc,true) }
        for(candidate in matches(song,sameId).take(2)) {
            val audio=try { soundCloudAddress(candidate,allowAlternate=false) }
                catch (_: Exception) { currentCoroutineContext().ensureActive(); continue }
            return audio.copy(id=song.id,alternate=true,recording=json.encodeToString(Recording(candidate)))
        }
        val possible=candidates.filter { mayCompareAudio(song,it) && it.wave.isNotEmpty() }.take(3)
        if(possible.isEmpty() || song.wave.isEmpty()) return null
        val reference=envelope(song)
        var lastFailure: Exception?=null
        for(candidate in possible) {
            try {
                if(!RecordingProof.sameWaveform(reference,envelope(candidate))) continue
                val address=soundCloudAddress(candidate,allowAlternate=false)
                val (first,second)=coroutineScope {
                    val a=async { readPublic { previewExcerpt(song) } }
                    val b=async { readPublic { candidateExcerpt(address) } }
                    a.await() to b.await()
                }
                val rate=withContext(Dispatchers.Default) {
                    val original=decoder.decode(first)
                    ensureActive()
                    RecordingProof.alignedRate(original,decoder.decode(second),candidate.duration.toDouble()/song.duration)
                } ?: continue
                val recording=Recording(candidate,rate,acoustic=true)
                if(!recording.matchesSource(song)) continue
                return address.copy(id=song.id,alternate=true,recording=json.encodeToString(recording))
            } catch (e: Exception) { currentCoroutineContext().ensureActive(); lastFailure=e }
        }
        lastFailure?.let { throw it }
        return null
    }

    private suspend fun alternate(
        song: Track,
        failedUrls: List<String> = emptyList(),
        failedClients: List<String> = emptyList()
    ): Address = supervisorScope {
        val query=recordingQuery(song)
        val missing=NoRecordingException()
        suspend fun attempt(task: suspend () -> Address?): Address? = try {
            withTimeoutOrNull(22_000) { task() }
        } catch (e: Exception) { currentCoroutineContext().ensureActive(); missing.addSuppressed(e); null }
        val music=async { attempt { youtubeAlternative(song, query, failedUrls, failedClients) } }
        val duplicate=async {
            if (!song.sc) {
                // Original YouTube playback already failed; race SoundCloud immediately.
                attempt { soundCloudAlternative(song,query) }
            } else {
                // Avoid extra requests when a catalogue recording loads promptly.
                val early=withTimeoutOrNull(1200) { music.await() }
                early ?: attempt { soundCloudAlternative(song,query) }
            }
        }
        try {
            val first=select<Deferred<Address?>> {
                music.onAwait { music }
                duplicate.onAwait { duplicate }
            }
            val other=if(first===music) duplicate else music
            first.await() ?: other.await() ?: throw missing
        } finally {
            music.cancel()
            duplicate.cancel()
        }
    }

    suspend fun resolve(
        song: Track, forceAlternate: Boolean = false, failedUrl: String? = null,
        failedUrls: List<String> = listOfNotNull(failedUrl),
        failedClients: List<String> = emptyList()
    ): Address = withContext(Dispatchers.IO) {
        if (!song.sc) {
            val videoId = youtubeVideoId(song)
            var primaryError: Exception
            if (forceAlternate) {
                val allFailed = (failedUrls + listOfNotNull(failedUrl)).distinct()
                val failedInfo = parseFailedStream(failedUrl ?: allFailed.lastOrNull())
                val preferHls = failedInfo?.hls == false
                primaryError = if (videoId.isNotBlank()) {
                    try {
                        return@withContext lookupIo {
                            youtubeInnertubePlayer(
                                videoId, song, null,
                                preferHls = preferHls,
                                skipVisionOs = true,
                                failedUrl = failedUrl,
                                failedUrls = allFailed,
                                failedClients = failedClients,
                                verifyStreams = true
                            )
                        }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        e
                    }
                } else {
                    try {
                        return@withContext lookupIo { youtubeAddress(song, preferHls = true) }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        e
                    }
                }
            } else {
                primaryError = try {
                    return@withContext lookupIo { youtubeAddress(song) }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    e
                }
            }
            if (videoId.isNotBlank() && "WEBVIEW" !in failedClients) {
                val web = try { webResolver.resolve(videoId) }
                    catch (e: Exception) { currentCoroutineContext().ensureActive(); logYt("WebView error ${e.javaClass.simpleName}"); null }
                if (web != null) {
                    if (web.visitorData.isNotBlank()) {
                        ytVisitorData = web.visitorData
                        ytVisitorFetched = System.currentTimeMillis()
                    }
                    if (web.poToken.isNotBlank()) ytPoToken = web.poToken
                    if (web.url.startsWith("https://")) {
                        logYt("WebView resolved video=$videoId hls=${web.hls}")
                        return@withContext Address(song.id, web.url, web.hls, System.currentTimeMillis()).withClient("WEBVIEW")
                    }
                    if (web.botCheck || web.ageRestricted) {
                        primaryError = YoutubeAccessException(web.botCheck, web.ageRestricted, web.reason)
                    }
                }
            }
            return@withContext try {
                alternate(song)
            } catch (altError: Exception) {
                currentCoroutineContext().ensureActive()
                primaryError.addSuppressed(altError)
                throw primaryError
            }
        }
        val allFailed = (failedUrls + listOfNotNull(failedUrl)).distinct()
        if (song.preview || forceAlternate) return@withContext alternate(song, allFailed, failedClients)
        soundCloudAddress(song, allowAlternate = true, failedUrls = allFailed, failedClients = failedClients)
    }
    private suspend fun soundCloudAddress(
        song: Track, allowAlternate: Boolean,
        failedUrls: List<String> = emptyList(),
        failedClients: List<String> = emptyList()
    ): Address {
        suspend fun replacement(fresh: Track): Address {
            if (!allowAlternate) throw NoRecordingException()
            return alternate(fresh, failedUrls, failedClients)
        }
        val o = try {
            readPublic { api("tracks/" + song.id.substringAfter(':')).jsonObject }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (allowAlternate) {
                logYt("SC tracks API failed id=${song.id} err=${e.javaClass.simpleName}, falling back to alternate")
                return alternate(song, failedUrls, failedClients)
            }
            throw e
        }
        val fresh = scTrack(o)
        if (fresh.preview || o.str("policy") == "BLOCK") return replacement(fresh)
        val q = audioQuality
        val variants = o.obj("media").array("transcodings").filter {
            it.str("url").startsWith(API) && it.obj("format").str("protocol") in listOf("progressive","hls") &&
                it.str("snipped") != "true" && !it.str("preset").startsWith("abr")
        }.sortedByDescending { v ->
            val preset = v.str("preset").lowercase(java.util.Locale.ROOT)
            val proto = v.obj("format").str("protocol")
            when (q) {
                AudioQuality.SAVER -> when {
                    "opus" in preset && "64" in preset -> 4
                    "opus" in preset -> 3
                    proto == "hls" -> 2
                    else -> 1
                }
                AudioQuality.STANDARD, AudioQuality.MAX_HQ -> when {
                    "256k" in preset -> 5
                    "160k" in preset -> 4
                    "opus" in preset -> 3
                    proto == "progressive" -> 2
                    else -> 1
                }
            }
        }
        val hasHqSc = variants.any { v ->
            val p = v.str("preset").lowercase(java.util.Locale.ROOT)
            "256k" in p || "160k" in p
        }
        // Optional auto-upgrade: when SC only offers ~128k MP3 / 64k Opus, try a strictly verified YouTube HQ stream
        if (preferYoutubeHq && q == AudioQuality.MAX_HQ && !hasHqSc && allowAlternate && !song.local) {
            val ytHq = withTimeoutOrNull(3_000L) {
                runCatching { youtubeAlternative(fresh, recordingQuery(fresh), failedUrls, failedClients) }.getOrNull()
            }
            if (ytHq != null) return ytHq
        }
        for (v in variants) {
            if (isPreview("",false,v.num("duration"),song.duration)) continue
            val address = try {
                readPublic { api(v.str("url"),"track_authorization" to o.str("track_authorization")).jsonObject.str("url") }
            } catch (_: IOException) { currentCoroutineContext().ensureActive(); continue }
            if (address.startsWith("https://") && failedUrls.none { matchesFailedUrl(address, it) || address == it }) {
                return Address(song.id, address, v.obj("format").str("protocol") == "hls", System.currentTimeMillis())
            }
        }
        if (allowAlternate) return replacement(fresh)
        throw IOException("No public audio")
    }

    internal suspend fun measuredWave(song: Track): List<Float> = withContext(Dispatchers.IO) {
        if (!webHost(song.wave,"sndcdn.com")) return@withContext emptyList()
        val samples = envelope(song)
        if (samples.isEmpty()) emptyList() else waveform(samples, song.id)
    }

    sealed interface ExternalResolution {
        data class SingleTrack(val track: Track) : ExternalResolution
        data class Collection(val hit: Hit) : ExternalResolution
    }

    suspend fun resolveExternalSoundCloud(raw: String): ExternalResolution = lookupIo {
        var link = raw.trim()
        require(webHost(link, "soundcloud.com"))
        if (link.toHttpUrl().host == "on.soundcloud.com") {
            http.newCall(Request.Builder().url(link).header("User-Agent", BROWSER).build()).executeScoped().use {
                link = it.request.url.toString()
            }
        }
        require(webHost(link, "soundcloud.com"))
        link = link.substringBefore('?').substringBefore('#')
        val resolved = api("resolve", "url" to link).jsonObject
        when (resolved.str("kind")) {
            "track" -> ExternalResolution.SingleTrack(scTrack(resolved))
            "playlist" -> {
                val isAlbum = resolved.str("is_album") == "true" || resolved.str("set_type") == "album"
                val title = resolved.str("title").ifBlank { "SoundCloud" }
                val by = resolved.obj("user").str("username")
                val art = resolved.art()
                ExternalResolution.Collection(
                    Hit(
                        id = resolved.str("id"),
                        name = title,
                        by = by,
                        art = art,
                        url = resolved.str("permalink_url").ifBlank { link },
                        source = Source.SC,
                        kind = if (isAlbum) Kind.ALBUM else Kind.PLAYLIST,
                        trackCount = resolved.num("track_count").takeIf { it > 0 } ?: -1L
                    )
                )
            }
            "user" -> ExternalResolution.Collection(
                Hit(
                    id = resolved.str("id"),
                    name = resolved.str("username").ifBlank { "Artist" },
                    by = "",
                    art = resolved.str("avatar_url").large(),
                    url = resolved.str("permalink_url").ifBlank { link },
                    source = Source.SC,
                    kind = Kind.ARTIST,
                    verified = resolved.str("verified") == "true",
                    followers = resolved.num("followers_count").takeIf { it > 0 } ?: -1L
                )
            )
            else -> throw IOException("Unsupported SoundCloud entity")
        }
    }

    suspend fun resolveYoutubeTrack(rawUrl: String, videoId: String): Track = lookupIo {
        val watchUrl = rawUrl.ifBlank { "https://www.youtube.com/watch?v=$videoId" }
        val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl)
        extractor.fetchPage()
        val art = extractor.thumbnails.maxByOrNull { it.width * it.height }?.url.orEmpty()
        Track(
            id = "yt:$videoId",
            title = extractor.name.ifBlank { "YouTube" },
            artist = youtubeArtistName(extractor.uploaderName.ifBlank { "YouTube" }),
            url = watchUrl,
            art = art,
            duration = (extractor.length.coerceAtLeast(0L)) * 1000L,
            uploader = extractor.uploaderName
        )
    }

    suspend fun wave(song: Track): List<Float> =
        if (song.local) waveform(emptyList(), song.id)
        else measuredWave(song).ifEmpty { waveform(emptyList(), song.id) }

    suspend fun lyrics(song: Track): Lyrics = withContext(Dispatchers.IO) {
        val title = song.title.substringAfter(" - ").replace(Regex("""(?i)\s*[(\[](official|lyrics|audio|video).*$"""),"").trim()
        val artist = song.title.substringBefore(" - ",song.artist).removeSuffix(" - Topic").trim()
        val params = arrayOf("artist_name" to artist,"track_name" to title)
        val exact = try { lookupIo {
            json.parseToJsonElement(get(url("https://lrclib.net/api/get",*params,
                "album_name" to song.album,"duration" to (song.duration / 1000).toString()))).jsonObject
        } } catch (_: Exception) { ensureActive(); null }
        val found = exact?.takeIf { it.str("syncedLyrics").isNotBlank() } ?: try {
            val options = lookupIo { json.parseToJsonElement(get(url("https://lrclib.net/api/search",*params))).jsonArray }
            options.filterIsInstance<JsonObject>().filter { it.str("plainLyrics").isNotBlank() || it.str("syncedLyrics").isNotBlank() }
                .minByOrNull { abs((it.str("duration").toDoubleOrNull() ?: 0.0) - song.duration / 1000.0) +
                    (if (it.str("syncedLyrics").isBlank()) 5 else 0) }
        } catch (e: Exception) {
            ensureActive()
            exact?.takeIf { it.str("plainLyrics").isNotBlank() } ?: throw e
        } ?: exact ?: return@withContext Lyrics()
        Lyrics(parseLrc(found.str("syncedLyrics")),found.str("plainLyrics"))
    }
}
