@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.app.Notification
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.*
import app.regalia.R
import app.regalia.data.*
import app.regalia.domain.Track
import app.regalia.domain.webHost
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.File
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

// SimpleCache invokes the callbacks under its own monitor. Resize under that same lock.
private class SizedLru : CacheEvictor {
    private val spans = TreeSet<CacheSpan>(compareBy<CacheSpan> { it.lastTouchTimestamp }.thenBy { it })
    private var bytes = 0L
    private var limit = 2L shl 30
    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() = Unit
    fun resize(cache: Cache, gb: Int) = synchronized(cache) {
        limit = gb.toLong() shl 30
        evict(cache,0)
    }
    private fun evict(cache: Cache, incoming: Long) {
        while (bytes + incoming > limit && spans.isNotEmpty()) cache.removeSpan(spans.first())
    }
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache,length)
    }
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        if (spans.add(span)) bytes += span.length
        evict(cache,0)
    }
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (spans.remove(span)) bytes -= span.length
    }
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache,oldSpan)
        onSpanAdded(cache,newSpan)
    }
}

internal const val IOS_PRODUCER_UA =
    "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
internal const val ANDROID_VR_UA =
    "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
internal const val IOS_UA =
    "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
internal const val SAMSUNG_TV_UA =
    "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"
internal const val IPAD_SAFARI_UA =
    "Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"
internal const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
internal const val SAFARI_UA =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15"
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"

internal fun youtubeStreamRequest(request: okhttp3.Request): okhttp3.Request {
    val url = request.url.toString()
    val client = request.url.queryParameter("c")?.uppercase(java.util.Locale.ROOT).orEmpty()
    val isGoogleVideo = webHost(url, "googlevideo.com")
    val path = request.url.encodedPath
    val isWebPath = isGoogleVideo && (
        "/c/WEB/" in url || "/c/WEB_REMIX/" in url || "/c/WEB_EMBEDDED" in url ||
            "/api/manifest/hls_" in path || "/videoplayback/id/" in path
    )
    return when {
        YoutubeParsingHelper.isVisionOsStreamingUrl(url) || client == "VISIONOS" ||
            (isGoogleVideo && "/c/VISIONOS/" in url) ->
            request.newBuilder().header("User-Agent", YoutubeParsingHelper.getVisionOsUserAgent(null)).build()
        client == "IOS_PRODUCER" || "/c/IOS_PRODUCER/" in url ->
            request.newBuilder().header("User-Agent", IOS_PRODUCER_UA).build()
        client == "IOS" || "/c/IOS/" in url ->
            request.newBuilder().header("User-Agent", IOS_UA).build()
        client == "MWEB" || "/c/MWEB/" in url ->
            request.newBuilder()
                .header("User-Agent", MOBILE_UA)
                .header("Origin", "https://m.youtube.com")
                .header("Referer", "https://m.youtube.com/")
                .build()
        isWebPath ->
            request.newBuilder()
                .header("User-Agent", SAFARI_UA)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
                .build()
        isGoogleVideo && client == "WEB_REMIX" ->
            request.newBuilder()
                .header("User-Agent", DESKTOP_UA)
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
                .build()
        YoutubeParsingHelper.isWebStreamingUrl(url) || (isGoogleVideo && client.startsWith("WEB")) ->
            request.newBuilder()
                .header("User-Agent", DESKTOP_UA)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "cross-site")
                .build()
        client == "ANDROID_VR" || "&c=ANDROID_VR" in url || "/c/ANDROID_VR/" in url ->
            request.newBuilder().header("User-Agent", ANDROID_VR_UA).build()
        client.startsWith("TVHTML5") || "&c=TVHTML5" in url || "/c/TVHTML5/" in url ->
            request.newBuilder()
                .header("User-Agent", SAMSUNG_TV_UA)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .build()
        client == "WEB_EMBEDDED_PLAYER" || "&c=WEB_EMBEDDED" in url ->
            request.newBuilder()
                .header("User-Agent", DESKTOP_UA)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com")
                .build()
        else -> request
    }
}

private const val GOOGLEVIDEO_CHUNK_BYTES = 1_048_576L
private val contentRangeRegex = Regex("""(?i)bytes\s+(\d+)-(\d+)/(\d+|\*)""")

internal fun shouldChunkGoogleVideo(dataSpec: DataSpec): Boolean {
    if (dataSpec.length != C.LENGTH_UNSET.toLong()) return false
    val uri = dataSpec.uri
    val url = uri.toString()
    if (!webHost(url, "googlevideo.com")) return false
    val path = uri.encodedPath.orEmpty()
    return "/videoplayback" in path && ".m3u8" !in url && "/api/manifest/" !in path
}

internal fun parseContentRangeTotal(headers: Map<String, List<String>>): Long {
    val value = headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
        ?.value?.firstOrNull() ?: return C.LENGTH_UNSET.toLong()
    val match = contentRangeRegex.find(value) ?: return C.LENGTH_UNSET.toLong()
    val totalStr = match.groupValues[3]
    if (totalStr == "*") return C.LENGTH_UNSET.toLong()
    return totalStr.toLongOrNull() ?: C.LENGTH_UNSET.toLong()
}

internal class ChunkedGoogleVideoDataSource(
    private val upstream: DataSource,
    private val chunkSize: Long = GOOGLEVIDEO_CHUNK_BYTES
) : DataSource {
    private var activeSpec: DataSpec? = null
    private var chunked = false
    private var currentPosition = 0L
    private var totalLength = C.LENGTH_UNSET.toLong()
    private var chunkRemaining = 0L
    private var isOpen = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    private fun openNextChunk(): Long {
        val base = checkNotNull(activeSpec)
        val remaining = if (totalLength != C.LENGTH_UNSET.toLong()) {
            (totalLength - currentPosition).coerceAtLeast(0L)
        } else {
            chunkSize
        }
        if (totalLength != C.LENGTH_UNSET.toLong() && remaining == 0L) {
            chunkRemaining = 0L
            return 0L
        }
        val length = minOf(chunkSize, remaining)
        val spec = base.buildUpon()
            .setPosition(currentPosition)
            .setLength(length)
            .build()
        val opened = upstream.open(spec)
        if (totalLength == C.LENGTH_UNSET.toLong()) {
            val headerTotal = parseContentRangeTotal(upstream.responseHeaders)
            if (headerTotal != C.LENGTH_UNSET.toLong()) {
                totalLength = headerTotal
            }
        }
        chunkRemaining = when {
            opened != C.LENGTH_UNSET.toLong() -> opened
            totalLength != C.LENGTH_UNSET.toLong() -> minOf(length, (totalLength - currentPosition).coerceAtLeast(0L))
            else -> length
        }
        return chunkRemaining
    }

    override fun open(dataSpec: DataSpec): Long {
        activeSpec = dataSpec
        chunked = shouldChunkGoogleVideo(dataSpec)
        if (!chunked) {
            isOpen = true
            return upstream.open(dataSpec)
        }
        currentPosition = dataSpec.position
        totalLength = C.LENGTH_UNSET.toLong()
        chunkRemaining = 0L
        val firstChunk = openNextChunk()
        isOpen = true
        return if (totalLength != C.LENGTH_UNSET.toLong()) {
            (totalLength - dataSpec.position).coerceAtLeast(0L)
        } else if (firstChunk == 0L) {
            0L
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunked) return upstream.read(buffer, offset, length)
        while (true) {
            if (chunkRemaining == 0L) {
                if (totalLength != C.LENGTH_UNSET.toLong() && currentPosition >= totalLength) {
                    return C.RESULT_END_OF_INPUT
                }
                runCatching { upstream.close() }
                val next = try {
                    openNextChunk()
                } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    if (e.responseCode == 416) {
                        isOpen = false
                        return C.RESULT_END_OF_INPUT
                    }
                    throw e
                }
                if (next == 0L) return C.RESULT_END_OF_INPUT
            }
            val n = upstream.read(buffer, offset, length)
            if (n == C.RESULT_END_OF_INPUT) {
                if (totalLength != C.LENGTH_UNSET.toLong() && currentPosition >= totalLength) {
                    return C.RESULT_END_OF_INPUT
                }
                // Advance to next chunk only if we know there is more data or we finished a full chunk.
                if (chunkRemaining > 0L && totalLength == C.LENGTH_UNSET.toLong()) {
                    return C.RESULT_END_OF_INPUT
                }
                chunkRemaining = 0L
                continue
            }
            currentPosition += n
            if (chunkRemaining != C.LENGTH_UNSET.toLong()) {
                chunkRemaining = (chunkRemaining - n).coerceAtLeast(0L)
            }
            return n
        }
    }

    override fun getUri(): Uri? = upstream.uri ?: activeSpec?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        activeSpec = null
        chunked = false
        chunkRemaining = 0L
        totalLength = C.LENGTH_UNSET.toLong()
        if (isOpen) {
            isOpen = false
            upstream.close()
        }
    }

    class Factory(private val upstreamFactory: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ChunkedGoogleVideoDataSource(upstreamFactory.createDataSource())
    }
}

@Singleton
class AudioStore @Inject constructor(
    @ApplicationContext private val context: Context, http: OkHttpClient,
    private val library: LibraryStore, private val catalog: Catalog, settings: Settings
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val database by lazy { StandaloneDatabaseProvider(context) }
    private val lru = SizedLru()
    private val transient by lazy { SimpleCache(File(context.cacheDir, "listening"), lru, database) }
    private val pinned by lazy { SimpleCache(File(context.filesDir, "offline"), NoOpCacheEvictor(), database) }
    private val upstream = OkHttpDataSource.Factory(
        http.newBuilder()
            .connectTimeout(4,java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(6,java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(0,java.util.concurrent.TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val req = youtubeStreamRequest(chain.request())
                val res = chain.proceed(req)
                if (res.code >= 400 && webHost(req.url.toString(), "googlevideo.com")) {
                    runCatching {
                        android.util.Log.w(
                            "RegaliaYT",
                            "Media HTTP ${res.code} host=${req.url.host}"
                        )
                    }
                }
                res
            }
            .build()
    ).setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/133.0.0.0 Mobile Safari/537.36")
    private val chunkedUpstream = ChunkedGoogleVideoDataSource.Factory(upstream)
    private val streaming by lazy {
        CacheDataSource.Factory().setCache(transient).setUpstreamDataSourceFactory(chunkedUpstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
    private val backingData: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory().setCache(pinned).setCacheWriteDataSinkFactory(null)
            .setUpstreamDataSourceFactory(streaming).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
    val data: DataSource.Factory = DataSource.Factory { backingData.createDataSource() }
    val manager: DownloadManager by lazy {
        DownloadManager(context, database, pinned, chunkedUpstream, Executors.newFixedThreadPool(3))
    }
    @Volatile private var managerInitialized = false
    private val managerInitStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val forced = ConcurrentHashMap.newKeySet<String>()
    private val retry = mutableSetOf<String>()
    private val pending = mutableMapOf<String,Job>()
    private var progressPollJob: Job? = null
    private val _progress = MutableStateFlow<Map<String,Int>>(emptyMap())
    val progress = _progress.asStateFlow()
    val failures = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    fun online() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    val connected = callbackFlow {
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            }
            override fun onLost(network: Network) { trySend(false) }
        }
        val registered = runCatching { connectivity.registerDefaultNetworkCallback(observer) }.isSuccess
        trySend(online())
        awaitClose { if (registered) connectivity.unregisterNetworkCallback(observer) }
    }.stateIn(scope, SharingStarted.Eagerly, online())

    private fun attachDownloadManager() {
        if (!managerInitStarted.compareAndSet(false, true)) return
        val dm = manager
        dm.addListener(object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) {
                scope.launch(Dispatchers.IO) {
                    val complete = mutableSetOf<String>()
                    downloadManager.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { cursor ->
                        while (cursor.moveToNext()) complete += cursor.download.request.id
                    }
                    library.dao.snapshot().filter { it.downloaded != (it.id in complete) }.forEach {
                        library.downloaded(it.id, it.id in complete)
                    }
                }
            }
            override fun onDownloadChanged(manager: DownloadManager, d: Download, finalException: Exception?) {
                val id = d.request.id
                if (d.isTerminalState && id !in pending) _progress.update { it - id }
                when (d.state) {
                    Download.STATE_COMPLETED -> {
                        retry.remove(id)
                        scope.launch { library.downloaded(id, true) }
                    }
                    Download.STATE_FAILED -> scope.launch {
                        library.downloaded(id, false)
                        val song = library.dao.row(id)?.read()
                        if (song != null && online() && retry.add(id)) {
                            library.dao.forget(id)
                            enqueue(song, true)
                        } else failures.emit(id)
                    }
                    else -> {
                        update(d)
                        ensureProgressPolling()
                    }
                }
            }
            override fun onDownloadRemoved(manager: DownloadManager, d: Download) {
                if (d.request.id !in pending) _progress.update { it - d.request.id }
                scope.launch { library.downloaded(d.request.id, false) }
            }
        })
        dm.resumeDownloads()
        managerInitialized = true
        if (dm.currentDownloads.isNotEmpty()) ensureProgressPolling()
    }

    private fun ensureProgressPolling() {
        if (progressPollJob?.isActive == true) return
        progressPollJob = scope.launch {
            while (isActive && managerInitialized) {
                val current = manager.currentDownloads
                if (current.isEmpty()) break
                current.forEach(::update)
                delay(1000L)
            }
        }
    }

    init {
        scope.launch(Dispatchers.IO) {
            runCatching { transient; pinned }
            withContext(Dispatchers.Main.immediate) { attachDownloadManager() }
            settings.prefs.map { it.gb }.distinctUntilChanged().collect { lru.resize(transient, it) }
        }
        scope.launch(Dispatchers.IO) {
            var lastQuality: Pair<AudioQuality, Boolean>? = null
            settings.prefs.map { it.audioQuality to it.preferYoutubeHq }.distinctUntilChanged().collect { (q, prefYt) ->
                catalog.audioQuality = q
                catalog.preferYoutubeHq = prefYt
                if (lastQuality != null && lastQuality != (q to prefYt)) {
                    // Forget cached stream URLs so the next play resolves at the newly chosen quality
                    runCatching { library.dao.snapshot().forEach { library.dao.forget(it.id) } }
                }
                lastQuality = q to prefYt
            }
        }
    }

    private fun update(d: Download) {
        if (d.state == Download.STATE_REMOVING || d.request.id in pending) return
        _progress.update { it + (d.request.id to d.percentDownloaded.toInt().coerceIn(-1,100)) }
    }
    suspend fun used() = withContext(Dispatchers.IO) { transient.cacheSpace }
    suspend fun clear() = withContext(Dispatchers.IO) { transient.keys.toList().forEach(transient::removeResource) }

    fun useAlternate(id: String) { forced.add(id) }
    fun clearForced(id: String? = null) {
        if (id == null) forced.clear() else forced.remove(id)
    }
    suspend fun address(
        song: Track, forDownload: Boolean = false, retry: Boolean = false, failedUrl: String? = null,
        failedUrls: List<String> = listOfNotNull(failedUrl),
        failedClients: List<String> = emptyList()
    ): Address = withContext(Dispatchers.IO) {
        // Only the failed queue item needs a fresh YouTube URL. Keep future plays and
        // downloads eligible for the normal cache, including any pinned offline copy.
        val refresh = retry && online()
        val alternate = forced.contains(song.id) || (refresh && !song.sc)
        if (refresh) library.dao.forget(song.id)
        val stored = if (refresh) null else library.dao.stream(song.id)
        val saved = stored?.takeIf { it.validFor(song,alternate) }
        if (!forDownload && !refresh) {
            val request = manager.downloadIndex.getDownload(song.id)?.takeIf { it.state == Download.STATE_COMPLETED }?.request
            if (request != null && !alternate) {
                val recording = request.data.takeIf { it.isNotEmpty() }?.decodeToString()
                val legacy = recording == null && (song.preview || stored?.alternate == true) &&
                    request.customCacheKey==song.id
                // Keep the user's offline copy intact, but re-check unidentified old replacements online.
                if (!legacy || !online()) return@withContext Address(song.id,request.uri.toString(),
                    request.mimeType == MimeTypes.APPLICATION_M3U8,0L,recording!=null,recording)
            }
        }
        if (saved != null &&
            (!online() || System.currentTimeMillis() - saved.resolved in 0..(12 * 60_000L))) return@withContext saved
        if (!forDownload && !online()) throw java.io.IOException("No offline recording")
        val failedList = failedUrls.takeIf { refresh }.orEmpty()
        val failedClientList = failedClients.takeIf { refresh }.orEmpty()
        val fresh = try {
            catalog.resolve(
                song, alternate, failedUrl.takeIf { refresh },
                failedUrls = failedList, failedClients = failedClientList
            )
        }
        catch (e: Exception) {
            if (e is CancellationException || saved == null || forDownload || alternate) throw e
            return@withContext saved
        }
        library.dao.save(fresh)
        fresh
    }
    fun enqueue(track: Track, again: Boolean = false) {
        attachDownloadManager()
        if (track.id in _progress.value) return
        if (!again) retry.remove(track.id)
        _progress.update { it + (track.id to -1) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                library.remember(track)
                val audio = address(track, forDownload = true)
                ensureActive()
                val request = DownloadRequest.Builder(track.id, Uri.parse(audio.url))
                    .setMimeType(if (audio.hls) MimeTypes.APPLICATION_M3U8 else null)
                    .setCustomCacheKey(audio.cacheKey())
                    .setData(audio.recording?.encodeToByteArray() ?: byteArrayOf())
                    .build()
                DownloadService.sendAddDownload(context,OfflineService::class.java,request,true)
            } catch (e: Exception) {
                if (pending[track.id] === coroutineContext.job) {
                    _progress.update { it - track.id }
                    if (e !is CancellationException) failures.emit(track.id)
                }
            } finally { pending.remove(track.id, coroutineContext.job) }
        }
        pending[track.id] = job
        job.start()
        ensureProgressPolling()
    }
    fun remove(id: String) {
        attachDownloadManager()
        pending.remove(id)?.cancel()
        _progress.update { it - id }
        DownloadService.sendRemoveDownload(context,OfflineService::class.java,id,true)
    }
}

@AndroidEntryPoint
class OfflineService : DownloadService(704,1000,"offline",R.string.downloads,0) {
    @Inject lateinit var store: AudioStore
    private val helper by lazy { DownloadNotificationHelper(this,"offline") }
    override fun getDownloadManager() = store.manager
    override fun getScheduler() = null
    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        helper.buildProgressNotification(this,R.drawable.ic_download,null,null,downloads,notMetRequirements)
}
