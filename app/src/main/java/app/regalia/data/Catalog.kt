package app.regalia.data

import app.regalia.domain.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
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
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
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
private class HttpFailure(val code: Int) : IOException("HTTP $code")
private fun url(base: String, vararg params: Pair<String, String>) = base.toHttpUrl().newBuilder()
    .apply { params.forEach { addQueryParameter(it.first,it.second) } }.build().toString()

@Singleton
class Catalog @Inject constructor(private val http: OkHttpClient, private val keys: KeyStore,
                                  private val decoder: ExcerptDecoder = AndroidExcerptDecoder) {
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
                source,kind,song)
        }
    }

    private fun youtubeTrack(item: StreamInfoItem): Track {
        val id = ServiceList.YouTube.streamLHFactory.getId(item.url)
        return Track("yt:$id",item.name,item.uploaderName.orEmpty(),item.url,
            item.thumbnails.maxByOrNull { it.width }?.url.orEmpty(),item.duration.coerceAtLeast(0) * 1000,
            verified=item.isUploaderVerified, uploader=item.uploaderName.orEmpty(),plays=item.viewCount.coerceAtLeast(0))
    }
    private fun youtubeSearch(query: String, kind: Kind, music: Boolean = false): List<Hit> {
        val filter = when (kind) { Kind.TRACK -> if (music) "music_songs" else "videos"; Kind.ARTIST -> "channels"; Kind.PLAYLIST -> "playlists" }
        val extractor = ServiceList.YouTube.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        return extractor.initialPage.items.mapNotNull { item ->
            val song = (item as? StreamInfoItem)?.takeIf { kind == Kind.TRACK && it.duration > 0 }?.let { youtubeTrack(it).copy(musicCatalog=music) }
            if (song == null && !(item is ChannelInfoItem && kind == Kind.ARTIST) &&
                !(item is PlaylistInfoItem && kind == Kind.PLAYLIST)) return@mapNotNull null
            Hit(item.url,item.name,song?.artist ?: (item as? PlaylistInfoItem)?.uploaderName.orEmpty(),
                item.thumbnails.maxByOrNull { it.width }?.url.orEmpty(),item.url,Source.YT,kind,song)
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
        if (kind!=Kind.TRACK) return@withContext lookupIo {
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
        }
        initial
    }

    suspend fun open(hit: Hit): CollectionPage = withContext(Dispatchers.IO) {
        if (hit.kind == Kind.PLAYLIST) return@withContext playlist(hit.url,hit.source)
        if (hit.source == Source.SC) return@withContext CollectionPage(hit.name,tracks("users/${hit.id}/tracks"))
        val channel = ServiceList.YouTube.getChannelExtractor(hit.url)
        channel.fetchPage()
        val tab = channel.tabs.firstOrNull { it.contentFilters.contains("videos") } ?: channel.tabs.first()
        val videos = ServiceList.YouTube.getChannelTabExtractor(tab)
        videos.fetchPage()
        CollectionPage(hit.name,videos.initialPage.items.filterIsInstance<StreamInfoItem>().map(::youtubeTrack))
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

    private fun youtubeAddress(item: Track, original: Track? = null): Address {
        val extractor = ServiceList.YouTube.getStreamExtractor(item.url)
        extractor.fetchPage()
        // Recheck actual stream metadata. Search cards can be stale or omit a version suffix.
        val actual = if (original==null) item else {
            val artist = extractor.uploaderName
            val stream = item.copy(title=extractor.name,artist=artist,uploader=artist,
                duration=extractor.length.coerceAtLeast(0)*1000)
            if (matches(original,listOf(stream)).isEmpty()) throw IOException("Different recording")
            stream
        }
        val best = extractor.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.averageBitrate } ?: throw IOException("Audio unavailable")
        return Address(original?.id ?: item.id,best.content,false,System.currentTimeMillis(),
            alternate=original!=null,recording=if (original!=null) json.encodeToString(Recording(actual)) else null)
    }

    private suspend fun youtubeAlternative(song: Track,query: String): Address? {
        val candidates=lookupTracks(query,Source.YT).mapNotNull(Hit::track)
        for (match in matches(song,candidates).take(3)) {
            try { return lookupIo { youtubeAddress(match,song) } }
            catch (_: Exception) { currentCoroutineContext().ensureActive() }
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
        if (!song.sc) return@withContext youtubeAddress(song)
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
