package app.regalia.data

import app.regalia.domain.*
import app.regalia.playback.ANDROID_VR_UA
import app.regalia.playback.IOS_UA
import app.regalia.playback.MOBILE_UA
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.encodeToString
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
private fun String.large() = replace("-large.", "-t500x500.").replace("http://", "https://")
private fun JsonObject.art() = str("artwork_url").ifBlank { obj("user").str("avatar_url") }.large()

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
        uploader=o.obj("user").str("username"),plays=o.num("playback_count"))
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
private fun Call.executeScoped(): okhttp3.Response {
    lookup.get()?.let { owner ->
        owner.call.set(this)
        if (!owner.active()) cancel()
        timeout().timeout(10,TimeUnit.SECONDS)
    }
    return execute()
}
private suspend fun <T> lookupIo(block: () -> T) = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine<T> { continuation ->
        val owner = Lookup { continuation.isActive }
        continuation.invokeOnCancellation { owner.call.get()?.cancel() }
        lookup.set(owner)
        try { continuation.resumeWith(runCatching(block)) } finally { lookup.remove() }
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
        http.newCall(b.build()).executeScoped().use { r ->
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
    fun saveYoutubeCookies(cookie: String) { ytAuth.save(cookie) }
    fun clearYoutubeAuth() {
        ytAuth.clear()
        ytPoToken = ""
    }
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
    private val searches=object: LinkedHashMap<String,Pair<Long,List<Hit>>>(24,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,Pair<Long,List<Hit>>>?) = size>16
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
        }.filter { it.title.isNotBlank() && it.url.isNotBlank() }.distinctBy { it.id }

    suspend fun charts(genre: String) = withContext(Dispatchers.IO) {
        val tag="soundcloud:genres:$genre"
        if(genre=="all-music") return@withContext tracks("charts","genre" to tag,"kind" to "trending")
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
    suspend fun related(track: Track): List<Track> = withContext(Dispatchers.IO) {
        val id = if (track.sc) track.id.substringAfter(':') else {
            tracks("search/tracks","q" to "${track.artist} ${track.title}").firstOrNull()
                ?.id?.substringAfter(':') ?: return@withContext emptyList()
        }
        tracks("tracks/$id/related").filterNot { it.id == track.id }
    }
    private fun soundCloudSearch(term: String, kind: Kind): List<Hit> {
        val source = Source.SC
        val type = when (kind) { Kind.TRACK -> "tracks"; Kind.ARTIST -> "users"; Kind.PLAYLIST -> "playlists" }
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
        }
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
            item.thumbnails.maxByOrNull { it.width }?.url.orEmpty(),item.duration.coerceAtLeast(0) * 1000,
            verified=item.isUploaderVerified, uploader=item.uploaderName.orEmpty(),plays=item.viewCount.coerceAtLeast(0))
    }
    private fun youtubeSearch(query: String, kind: Kind, music: Boolean = false): List<Hit> {
        val filter = when (kind) {
            Kind.TRACK -> if (music) "music_songs" else "videos"
            Kind.ARTIST -> if (music) "music_artists" else "channels"
            Kind.PLAYLIST -> "playlists"
        }
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        return extractor.initialPage.items.mapNotNull { item ->
            val song = (item as? StreamInfoItem)?.takeIf { kind == Kind.TRACK && it.duration > 0 }?.let { youtubeTrack(it).copy(musicCatalog=music) }
            if (item is ChannelInfoItem && kind == Kind.ARTIST) {
                val channelId = youtubeChannelId(item.url)
                return@mapNotNull Hit(
                    id = channelId.ifBlank { item.url },
                    name = item.name,
                    by = "",
                    art = item.thumbnails.maxByOrNull { it.width }?.url.orEmpty(),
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
                item.thumbnails.maxByOrNull { it.width }?.url.orEmpty(),item.url,Source.YT,kind,song)
        }
    }

    private suspend fun lookupArtists(query: String, source: Source): List<Hit> {
        if (source == Source.SC) return readPublic { soundCloudSearch(query, Kind.ARTIST) }
        return supervisorScope {
            val jobs = listOf(true, false).map { music ->
                async { runCatching { lookupIo { youtubeSearch(query, Kind.ARTIST, music) } } }
            }
            val pages = jobs.awaitAll()
            ensureActive()
            if (pages.all { it.isFailure }) throw pages.first().exceptionOrNull()!!
            pages.flatMap { it.getOrDefault(emptyList()) }
        }
    }

    private suspend fun lookupTracks(query: String, source: Source): List<Hit> {
        if (source==Source.SC) {
            val key=query.trim().lowercase(java.util.Locale.ROOT)
            val cached=synchronized(searches) { searches[key] }
            if(cached!=null && System.nanoTime()-cached.first in 0..45_000_000_000L) return cached.second
            val hits=readPublic { soundCloudSearch(query,Kind.TRACK) }
            if(hits.isNotEmpty()) synchronized(searches) { searches[key]=System.nanoTime() to hits }
            return hits
        }
        return supervisorScope {
            // Search independently so a temporary failure in one YouTube catalogue cannot hide the other.
            val jobs = listOf(true,false).map { music ->
                async { runCatching { lookupIo { youtubeSearch(query,Kind.TRACK,music) } } }
            }
            val pages = jobs.awaitAll()
            ensureActive()
            if (pages.all { it.isFailure }) throw pages.first().exceptionOrNull()!!
            pages.flatMap { it.getOrDefault(emptyList()) }
        }
    }

    suspend fun search(term: String, source: Source, kind: Kind): List<Hit> = withContext(Dispatchers.IO) {
        val query = term.trim().replace(Regex("""\s+""")," ").take(300)
        if (query.isBlank()) return@withContext emptyList()
        if (kind == Kind.ARTIST) {
            val raw = lookupArtists(query, source)
            var ranked = rankArtists(query, raw)
            if (!hasStrongArtistResult(query, ranked) && query.length in 3..80) {
                val alternatives = buildList {
                    addAll(alternativeQueries(query))
                    if (source == Source.SC) addAll(lookupIo { soundCloudSuggestions(query) })
                }.distinctBy { normalized(it) }.filter { normalized(it) != normalized(query) }.take(2)
                for (alt in alternatives) {
                    ensureActive()
                    val other = try { lookupArtists(alt, source) } catch (_: Exception) { ensureActive(); continue }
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
        if (kind == Kind.PLAYLIST) return@withContext lookupIo {
            if (source==Source.SC) soundCloudSearch(query,kind) else youtubeSearch(query,kind)
        }.distinctBy { it.id }
        val raw = lookupTracks(query,source)
        fun ranked(text: String, hits: List<Hit>): List<Hit> {
            val byTrack = hits.associateBy { it.track }
            return rankTracks(text,hits.mapNotNull(Hit::track)).mapNotNull { byTrack[it] }
        }
        val initial = ranked(query,raw)
        if (!hasGoodResult(query,initial.mapNotNull(Hit::track)) && query.length in 3..80) {
            for (alternative in alternativeQueries(query)) {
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

    private suspend fun openYoutubeArtist(hit: Hit): CollectionPage {
        val cleanName = youtubeArtistName(hit.name).ifBlank { hit.name.trim() }
        val channelId = youtubeChannelId(hit.artistId.ifBlank { hit.url })
        val isTopic = hit.musicArtist || hit.name != cleanName
        var lastError: Throwable? = null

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
            lastError = e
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
                    lastError = e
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
            lastError = e
            emptyList()
        }

        val tracks = if (isTopic) {
            val combined = supervisorScope {
                val music = async { musicSongs() }
                val uploads = async { uploadsPlaylist() }
                (music.await() + uploads.await()).distinctBy(Track::id)
            }
            combined.ifEmpty { channelVideos() }
        } else {
            channelVideos().ifEmpty { uploadsPlaylist() }.ifEmpty { musicSongs() }
        }
        if (tracks.isEmpty() && lastError != null) throw lastError
        return CollectionPage(cleanName, tracks)
    }

    suspend fun open(hit: Hit): CollectionPage = withContext(Dispatchers.IO) {
        if (hit.kind == Kind.PLAYLIST) return@withContext playlist(hit.url,hit.source)
        if (hit.source == Source.SC) return@withContext CollectionPage(hit.name,lookupIo { tracks("users/${hit.id}/tracks") })
        openYoutubeArtist(hit)
    }

    suspend fun playlist(raw: String, source: Source = Source.SC): CollectionPage = withContext(Dispatchers.IO) {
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
            var page = extractor.initialPage
            while (true) {
                ensureActive()
                page.items.forEach {
                    result += if (source == Source.SC) captured[it.url]
                        ?: scTrack(api("resolve","url" to it.url).jsonObject) else youtubeTrack(it)
                }
                if (!Page.isValid(page.nextPage)) break
                page = extractor.getPage(page.nextPage)
            }
            require(result.isNotEmpty())
            CollectionPage(extractor.name, result)
        } finally { downloader.playlistData.remove() }
    }

    private fun fetchYoutubePlayer(): Triple<String, String, Int?>? {
        val h = ytPlayerHash
        val js = ytPlayerJs
        if (h.isNotBlank() && js.isNotBlank() && System.currentTimeMillis() - ytPlayerFetched in 0..(6 * 3_600_000L)) {
            return Triple(h, js, ytPlayerSts)
        }
        return runCatching {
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
                logYt("iframe_api hash not found len=${iframeBody.length} sample=${iframeBody.take(180)}")
                return@runCatching null
            }
            val baseReq = Request.Builder()
                .url("https://www.youtube.com/s/player/$hash/player_ias.vflset/en_US/base.js")
                .header("User-Agent", BROWSER)
                .build()
            val baseJs = http.newCall(baseReq).executeScoped().use { r ->
                if (!r.isSuccessful) {
                    logYt("base.js HTTP ${r.code} hash=$hash")
                    return@use ""
                }
                r.body?.string().orEmpty()
            }
            if (baseJs.isBlank()) return@runCatching null
            val sts = stsRegex.find(baseJs)?.groupValues?.get(1)?.toIntOrNull()
            ytPlayerHash = hash
            ytPlayerJs = baseJs
            ytPlayerSts = sts
            ytPlayerFetched = System.currentTimeMillis()
            logYt("loaded base.js hash=$hash len=${baseJs.length} sts=$sts")
            Triple(hash, baseJs, sts)
        }.onFailure {
            logYt("fetchYoutubePlayer failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun resolveFormatUrl(videoId: String, fmt: JsonObject): String? {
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
                logYt("format video=$videoId itag=$itag bad cipher url: ${it.message}")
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
            val ejsResult = fetchYoutubePlayer()?.let { (hash, js, _) ->
                jsSolver.solve(
                    playerHash = hash,
                    playerJs = js,
                    nChallenges = listOfNotNull(nParam),
                    sigChallenges = listOfNotNull(s)
                )
            }
            if (s != null) {
                sig = ejsResult?.sig?.get(s)?.takeIf { it.isNotBlank() }
                if (sig == null) {
                    sig = try {
                        YoutubeJavaScriptPlayerManager.deobfuscateSignature(videoId, s).takeIf { it.isNotBlank() }
                    } catch (e: Exception) {
                        logYt("deobfSig video=$videoId itag=$itag failed: ${e.javaClass.simpleName}: ${e.message}")
                        null
                    }
                }
            }
            if (nParam != null) {
                newN = ejsResult?.n?.get(nParam)?.takeIf { it.isNotBlank() && it != nParam }
            }
            logYt("ejsFmt video=$videoId itag=$itag sigSolved=${sig != null} nSolved=${newN != null}")
        }
        if (s != null && sig == null) return null
        val withSig = if (s != null && sig != null) {
            baseUrl.toHttpUrl().newBuilder().setQueryParameter(sp, sig).build().toString()
        } else baseUrl
        if (nParam != null && newN != null) {
            return withSig.toHttpUrl().newBuilder().setQueryParameter("n", newN).build().toString()
        }
        return if (nParam != null) {
            try {
                YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(videoId, withSig)
            } catch (e: Exception) {
                logYt("deobfN video=$videoId itag=$itag failed: ${e.javaClass.simpleName}: ${e.message}")
                withSig
            }
        } else withSig
    }

    private fun resolveHlsUrl(videoId: String, rawHls: String): String =
        deobfuscateManifestN(rawHls) { challenge ->
            val ejsSolved = fetchYoutubePlayer()?.let { (hash, js, _) ->
                val solved = jsSolver.solve(hash, js, nChallenges = listOf(challenge)).n[challenge]
                if (!solved.isNullOrBlank() && solved != challenge) {
                    logYt("ejsHlsN video=$videoId hash=$hash solved=true")
                    solved
                } else null
            }
            if (ejsSolved != null) return@deobfuscateManifestN ejsSolved
            try {
                val resolved = YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(
                    videoId, "https://x/?n=$challenge"
                )
                val newN = resolved.toHttpUrl().queryParameter("n")
                logYt("deobfHlsN video=$videoId changed=${!newN.isNullOrBlank() && newN != challenge}")
                newN
            } catch (e: Exception) {
                logYt("deobfHlsN video=$videoId failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }

    private fun extractFromPlayerJson(
        root: JsonObject, videoId: String, item: Track, original: Track?, preferHls: Boolean,
        relaxed: Boolean = false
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
        val hlsUrl = sd.str("hlsManifestUrl").takeIf { it.startsWith("https://") }?.let { resolveHlsUrl(videoId, it) }
        val audioFormats = sd.array("adaptiveFormats").filter { it.str("mimeType").startsWith("audio/", true) }
        val sortedAudio = audioFormats.sortedWith(
            compareByDescending<JsonObject> { fmt ->
                val track = fmt.obj("audioTrack")
                val id = track.str("id").lowercase(java.util.Locale.ROOT)
                track.str("audioIsDefault") == "true" || (track.isEmpty() && !id.contains("dub"))
            }.thenByDescending { it.num("averageBitrate").takeIf { b -> b > 0 } ?: it.num("bitrate") }
        )
        if (sortedAudio.isNotEmpty()) {
            val sample = sortedAudio.first()
            logYt("audioSample video=$videoId count=${sortedAudio.size} itag=${sample.str("itag")} keys=${sample.keys} sabr=${sd.str("serverAbrStreamingUrl").isNotEmpty()}")
        } else {
            logYt("audioSample video=$videoId count=0 adaptive=${sd.array("adaptiveFormats").size} formats=${sd.array("formats").size} sabr=${sd.str("serverAbrStreamingUrl").isNotEmpty()}")
        }
        val audioUrl = sortedAudio.firstNotNullOfOrNull { resolveFormatUrl(videoId, it) }
        val muxedUrl = if (audioUrl != null || hlsUrl != null) null else sd.array("formats")
            .sortedBy { it.num("bitrate").takeIf { b -> b > 0 } ?: Long.MAX_VALUE }
            .firstNotNullOfOrNull { resolveFormatUrl(videoId, it) }
        val recording = if (original != null) json.encodeToString(Recording(actual)) else null
        return when {
            preferHls && hlsUrl != null -> {
                logYt("selected hls=${hlsUrl.take(100)}")
                Address(original?.id ?: item.id, hlsUrl, true, System.currentTimeMillis(), original != null, recording)
            }
            audioUrl != null -> Address(original?.id ?: item.id, audioUrl, false, System.currentTimeMillis(), original != null, recording)
            hlsUrl != null -> {
                logYt("selected hls=${hlsUrl.take(100)}")
                Address(original?.id ?: item.id, hlsUrl, true, System.currentTimeMillis(), original != null, recording)
            }
            muxedUrl != null -> Address(original?.id ?: item.id, muxedUrl, false, System.currentTimeMillis(), original != null, recording)
            else -> null
        }
    }

    private fun fetchVisitorData(): String {
        val cached = ytVisitorData
        if (cached.isNotBlank() && System.currentTimeMillis() - ytVisitorFetched in 0..(6 * 3_600_000L)) {
            return cached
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
        return runCatching {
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
        }.getOrDefault("")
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

    private fun youtubeInnertubePlayer(
        videoId: String, item: Track, original: Track?, preferHls: Boolean,
        skipVisionOs: Boolean = false, relaxed: Boolean = false, skipWebSafari: Boolean = false
    ): Address {
        var sawBotCheck = false
        var sawAgeRestricted = false
        var lastReason = ""
        val visitorData = fetchVisitorData()
        val player = fetchYoutubePlayer()
        val sts = player?.third ?: runCatching { YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId) }.getOrNull()
        val cpn = runCatching { YoutubeParsingHelper.generateContentPlaybackNonce() }.getOrDefault("")

        fun inspect(clientName: String, root: JsonObject) {
            val ps = root.obj("playabilityStatus")
            val status = ps.str("status")
            val reason = ps.str("reason")
            val sd = root.obj("streamingData")
            logYt("$clientName video=$videoId status=$status reason=$reason adaptive=${sd.array("adaptiveFormats").size} formats=${sd.array("formats").size} hls=${sd.str("hlsManifestUrl").isNotEmpty()}")
            if (status.equals("LOGIN_REQUIRED", true)) {
                val lower = reason.lowercase(java.util.Locale.ROOT)
                if ("bot" in lower) { sawBotCheck = true; lastReason = reason }
                if ("age" in lower || "inappropriate" in lower) { sawAgeRestricted = true; lastReason = reason }
            }
        }

        fun JsonObjectBuilder.playbackCtx(withSts: Boolean) {
            if (withSts && sts != null) {
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("signatureTimestamp", sts)
                    }
                }
            }
        }

        fun attempt(
            clientName: String,
            body: JsonObject,
            headers: Map<String, String>,
            endpoint: String = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        ): Address? = try {
            val parsed = postInnertubePlayer(body, headers, endpoint)
            inspect(clientName, parsed)
            extractFromPlayerJson(parsed, videoId, item, original, preferHls, relaxed)
        } catch (e: Exception) {
            logYt("$clientName video=$videoId error=${e.javaClass.simpleName}: ${e.message}")
            null
        }

        fun baseHeaders(name: String, version: String): MutableMap<String, String> = mutableMapOf(
            "X-YouTube-Client-Name" to name,
            "X-YouTube-Client-Version" to version
        ).apply {
            if (visitorData.isNotBlank()) put("X-Goog-Visitor-Id", visitorData)
        }

        // 1. Authenticated clients when user signed in to YouTube.
        if (ytAuth.signedIn) {
            val cookies = ytAuth.cookies
            val safariUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"
            val safariUaHeader = safariUa.removeSuffix(",gzip(gfe)")
            val ipadUa = "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1,gzip(gfe)"
            val ipadUaHeader = ipadUa.removeSuffix(",gzip(gfe)")
            val samsungUa = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
            val ytOriginAuth = sapisidHash(cookies, "https://www.youtube.com")
            val mwebOriginAuth = sapisidHash(cookies, "https://m.youtube.com") ?: ytOriginAuth

            if (ytOriginAuth != null) {
                if (!skipWebSafari) {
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
                    attempt("WEB_SAFARI_AUTH", webSafariBody, webSafariHeaders)?.let { return it }
                }

                val mwebAuthBody = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "MWEB")
                            put("clientVersion", "2.20260708.05.00")
                            put("userAgent", ipadUa)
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
                    put("User-Agent", ipadUaHeader)
                    put("Cookie", cookies)
                    put("Authorization", mwebOriginAuth ?: ytOriginAuth)
                    put("Origin", "https://m.youtube.com")
                    put("Referer", "https://m.youtube.com/watch?v=$videoId")
                    put("X-Origin", "https://m.youtube.com")
                    put("X-Goog-AuthUser", "0")
                }
                attempt("MWEB_AUTH", mwebAuthBody, mwebAuthHeaders)?.let { return it }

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
                attempt("TVHTML5_SAMSUNG_AUTH", tvSamsungBody, tvSamsungHeaders)?.let { return it }

                val webEmbeddedBody = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "WEB_EMBEDDED_PLAYER")
                            put("clientVersion", "2.20260708.00.00")
                            put("userAgent", safariUa)
                            put("hl", "en")
                            put("gl", "US")
                            if (visitorData.isNotBlank()) put("visitorData", visitorData)
                        }
                        putJsonObject("thirdParty") {
                            put("embedUrl", "https://www.reddit.com/")
                        }
                    }
                    playbackCtx(withSts = true)
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }
                val webEmbeddedHeaders = baseHeaders("56", "2.20260708.00.00").apply {
                    put("User-Agent", safariUaHeader)
                    put("Cookie", cookies)
                    put("Authorization", ytOriginAuth)
                    put("Origin", "https://www.youtube.com")
                    put("Referer", "https://www.reddit.com/")
                    put("X-Origin", "https://www.youtube.com")
                    put("X-Goog-AuthUser", "0")
                }
                attempt("WEB_EMBEDDED_AUTH", webEmbeddedBody, webEmbeddedHeaders)?.let { return it }

                val tvSimplyBody = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "TVHTML5_SIMPLY")
                            put("clientVersion", "1.0")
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
                val tvSimplyHeaders = baseHeaders("75", "1.0").apply {
                    put("User-Agent", BROWSER)
                    put("Cookie", cookies)
                    put("Authorization", ytOriginAuth)
                    put("Origin", "https://www.youtube.com")
                    put("X-Origin", "https://www.youtube.com")
                    put("X-Goog-AuthUser", "0")
                }
                attempt("TVHTML5_SIMPLY_AUTH", tvSimplyBody, tvSimplyHeaders)?.let { return it }

                val tvBody = buildJsonObject {
                    putJsonObject("context") {
                        putJsonObject("client") {
                            put("clientName", "TVHTML5")
                            put("clientVersion", "7.20260707.07.00")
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
                val tvHeaders = baseHeaders("7", "7.20260707.07.00").apply {
                    put("User-Agent", BROWSER)
                    put("Cookie", cookies)
                    put("Authorization", ytOriginAuth)
                    put("Origin", "https://www.youtube.com")
                    put("X-Origin", "https://www.youtube.com")
                    put("X-Goog-AuthUser", "0")
                }
                attempt("TVHTML5_AUTH", tvBody, tvHeaders)?.let { return it }
            }
            sapisidHash(cookies, "https://music.youtube.com")?.let { auth ->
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
                attempt("WEB_REMIX_AUTH", remixBody, remixHeaders, "https://music.youtube.com/youtubei/v1/player?prettyPrint=false")?.let { return it }
            }
        }

        // 2. Anonymous clients.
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
        )?.let { return it }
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
        attempt("ANDROID_VR", vrBody, baseHeaders("28", "1.65.10").apply { put("User-Agent", ANDROID_VR_UA) })?.let { return it }

        if (!skipVisionOs) {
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
            )?.let { return it }
        }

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
        attempt("IOS", iosBody, baseHeaders("5", "20.10.4").apply { put("User-Agent", IOS_UA) })?.let { return it }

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
        )?.let { return it }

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
        )?.let { return it }

        if (sawBotCheck || sawAgeRestricted) throw YoutubeAccessException(sawBotCheck, sawAgeRestricted, lastReason)
        throw IOException("Audio unavailable")
    }

    private fun youtubeVideoId(item: Track): String =
        runCatching { ServiceList.YouTube.streamLHFactory.getId(item.url) }
            .getOrElse { item.id.substringAfter("yt:", "") }

    private fun youtubeAddress(
        item: Track, original: Track? = null, preferHls: Boolean = false, relaxed: Boolean = false
    ): Address {
        val videoId = youtubeVideoId(item)
        if (ytAuth.signedIn && videoId.isNotBlank()) {
            return youtubeInnertubePlayer(videoId, item, original, preferHls, relaxed = relaxed)
        }
        val watchUrl = if (videoId.isNotBlank()) "https://www.youtube.com/watch?v=$videoId" else item.url
        val primary = try {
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
            val bestAudio = extractor.audioStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.startsWith("https://") }
                .sortedWith(
                    compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                        it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
                    }.thenByDescending { it.averageBitrate }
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
            logYt("NewPipe video=$videoId failed: ${e.javaClass.simpleName}: ${e.message}")
            if (videoId.isBlank()) throw e
            return youtubeInnertubePlayer(videoId, item, original, preferHls, relaxed = relaxed)
        }
        return primary
    }

    private class DifferentRecordingException : IOException("Different recording")

    private suspend fun youtubeAlternative(song: Track,query: String): Address? {
        val candidates=lookupTracks(query,Source.YT).mapNotNull(Hit::track).filter { it.id != song.id }
        val strict = matches(song, candidates)
        for (match in strict.take(3)) {
            try { return lookupIo { youtubeAddress(match, song) } }
            catch (_: Exception) { currentCoroutineContext().ensureActive() }
        }
        if (!song.sc) {
            val strictIds = strict.mapTo(mutableSetOf()) { it.id }
            val relaxed = looseYoutubeMatches(song, candidates).filter { it.id !in strictIds }
            for (match in relaxed.take(2)) {
                try { return lookupIo { youtubeAddress(match, song, relaxed = true) } }
                catch (_: Exception) { currentCoroutineContext().ensureActive() }
            }
        }
        return null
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

    private suspend fun alternate(song: Track): Address = supervisorScope {
        val query=recordingQuery(song)
        val missing=NoRecordingException()
        suspend fun attempt(task: suspend () -> Address?): Address? = try {
            withTimeoutOrNull(18_000) { task() }
        } catch (e: Exception) { currentCoroutineContext().ensureActive(); missing.addSuppressed(e); null }
        val music=async { attempt { youtubeAlternative(song,query) } }
        val duplicate=async {
            // Avoid extra requests when a catalogue recording loads promptly.
            val early=withTimeoutOrNull(1200) { music.await() }
            early ?: attempt { soundCloudAlternative(song,query) }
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

    suspend fun resolve(song: Track, forceAlternate: Boolean = false): Address = withContext(Dispatchers.IO) {
        if (!song.sc) {
            val videoId = youtubeVideoId(song)
            var primaryError: Exception
            if (forceAlternate) {
                if (videoId.isNotBlank()) {
                    val direct = try {
                        lookupIo {
                            youtubeInnertubePlayer(videoId, song, null, preferHls = true, skipVisionOs = true, skipWebSafari = true)
                        }
                    } catch (_: Exception) { currentCoroutineContext().ensureActive(); null }
                    if (direct != null) return@withContext direct
                }
                val hlsRetry = try { lookupIo { youtubeAddress(song, preferHls = true) } }
                    catch (e: Exception) { currentCoroutineContext().ensureActive(); primaryError = e; null }
                if (hlsRetry != null) return@withContext hlsRetry
                primaryError = IOException("Audio unavailable")
            } else {
                primaryError = try {
                    return@withContext lookupIo { youtubeAddress(song) }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    e
                }
            }
            if (videoId.isNotBlank()) {
                val web = try { webResolver.resolve(videoId) }
                    catch (e: Exception) { currentCoroutineContext().ensureActive(); logYt("WebView error video=$videoId: ${e.message}"); null }
                if (web != null) {
                    if (web.visitorData.isNotBlank()) {
                        ytVisitorData = web.visitorData
                        ytVisitorFetched = System.currentTimeMillis()
                    }
                    if (web.poToken.isNotBlank()) ytPoToken = web.poToken
                    if (web.url.startsWith("https://")) {
                        logYt("WebView resolved video=$videoId hls=${web.hls}")
                        return@withContext Address(song.id, web.url, web.hls, System.currentTimeMillis())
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
        if (song.preview || forceAlternate) return@withContext alternate(song)
        soundCloudAddress(song,allowAlternate=true)
    }
    private suspend fun soundCloudAddress(song: Track,allowAlternate: Boolean): Address {
        suspend fun replacement(fresh: Track): Address {
            if (!allowAlternate) throw NoRecordingException()
            return alternate(fresh)
        }
        val o = api("tracks/" + song.id.substringAfter(':')).jsonObject
        val fresh = scTrack(o)
        if (fresh.preview) return replacement(fresh)
        if (o.str("policy") == "BLOCK") throw IOException("Unavailable")
        val variants = o.obj("media").array("transcodings").filter {
            it.str("url").startsWith(API) && it.obj("format").str("protocol") in listOf("progressive","hls") &&
                it.str("snipped") != "true" && !it.str("preset").startsWith("abr")
        }.sortedByDescending {
            when {
                "160k" in it.str("preset") -> 3
                it.obj("format").str("protocol") == "progressive" -> 2
                else -> 1
            }
        }
        for (v in variants) {
            if (isPreview("",false,v.num("duration"),song.duration)) continue
            val address = try {
                api(v.str("url"),"track_authorization" to o.str("track_authorization")).jsonObject.str("url")
            } catch (_: IOException) { continue }
            if (address.startsWith("https://")) return Address(song.id,address,
                v.obj("format").str("protocol") == "hls",System.currentTimeMillis())
        }
        throw IOException("No public audio")
    }

    suspend fun wave(song: Track): List<Float> = withContext(Dispatchers.IO) {
        if (!webHost(song.wave,"sndcdn.com")) return@withContext waveform(emptyList(),song.id)
        waveform(envelope(song),song.id)
    }

    suspend fun lyrics(song: Track): Lyrics = withContext(Dispatchers.IO) {
        val title = song.title.substringAfter(" - ").replace(Regex("""(?i)\s*[(\[](official|lyrics|audio|video).*$"""),"").trim()
        val artist = song.title.substringBefore(" - ",song.artist).removeSuffix(" - Topic").trim()
        val params = arrayOf("artist_name" to artist,"track_name" to title)
        val exact = runCatching {
            json.parseToJsonElement(get(url("https://lrclib.net/api/get",*params,
                "album_name" to song.album,"duration" to (song.duration / 1000).toString()))).jsonObject
        }.getOrNull()
        val found = exact?.takeIf { it.str("syncedLyrics").isNotBlank() } ?: run {
            val options = json.parseToJsonElement(get(url("https://lrclib.net/api/search",*params))).jsonArray
            options.map { it.jsonObject }.filter { it.str("plainLyrics").isNotBlank() || it.str("syncedLyrics").isNotBlank() }
                .minByOrNull { abs((it.str("duration").toDoubleOrNull() ?: 0.0) - song.duration / 1000.0) +
                    (if (it.str("syncedLyrics").isBlank()) 5 else 0) }
        } ?: exact ?: return@withContext Lyrics()
        Lyrics(parseLrc(found.str("syncedLyrics")),found.str("plainLyrics"))
    }
}
