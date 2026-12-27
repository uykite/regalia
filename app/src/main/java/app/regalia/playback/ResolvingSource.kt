@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.*
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.regalia.domain.Track
import app.regalia.domain.highResArtworkUrl
import app.regalia.domain.webHost
import app.regalia.data.Address
import app.regalia.data.Recording
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

internal const val MAX_YT_RECOVERIES = 3

// Keep the identity of the resolved audio on its queue item. Preloading the next song cannot
// overwrite the active player's source, and we never expose an expiring stream URL to the UI.
internal class QueueTag(
    val song: Track,
    val recovery: Boolean = false,
    failedUrl: String? = null,
    val attempts: Int = if (recovery) 1 else 0,
    val failedUrls: List<String> = listOfNotNull(failedUrl),
    val failedClients: List<String> = emptyList()
) {
    @Volatile var recording: Recording? = null
    @Volatile var streamUrl: String? = failedUrl
    @Volatile var streamClient: String? = null
}
internal fun Track.item(
    recovery: Boolean = false,
    failedUrl: String? = null,
    attempts: Int = if (recovery) 1 else 0,
    failedUrls: List<String> = listOfNotNull(failedUrl),
    failedClients: List<String> = emptyList()
) = MediaItem.Builder()
    .setMediaId(id).setUri(url).setTag(QueueTag(this, recovery, failedUrl, attempts, failedUrls, failedClients))
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
        .setArtworkUri(art.takeIf { it.isNotBlank() }?.let { Uri.parse(highResArtworkUrl(it)) })
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()
internal val MediaItem.queueTag: QueueTag? get() = localConfiguration?.tag as? QueueTag
internal val MediaItem.song: Track? get() = queueTag?.song

// A progressive retry may switch containers. Never append M4A bytes to a cached WebM prefix.
// Pinned downloads (resolved == 0) retain the key used by DownloadRequest, including old ones.
internal fun Address.playbackCacheKey(): String? {
    val key = cacheKey() ?: return null
    if (resolved == 0L || !webHost(url, "googlevideo.com")) return key
    val itag = url.toHttpUrlOrNull()?.queryParameter("itag")?.toIntOrNull() ?: return null
    return "yt-format:$key:$itag"
}

// Refresh an expired media URL instead of spending several retries on the same address.
internal class StreamLoadPolicy : DefaultLoadErrorHandlingPolicy() {
    private fun hasNetworkOrTlsTimeout(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.take(10).any {
            it is SocketTimeoutException || it is InterruptedIOException || it is SSLException
        }

    private fun isFatalGoogleVideoError(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Boolean {
        val error = loadErrorInfo.exception as? HttpDataSource.HttpDataSourceException ?: return false
        if (!webHost(error.dataSpec.uri.toString(), "googlevideo.com")) return false
        if (error is HttpDataSource.InvalidResponseCodeException &&
            error.responseCode in setOf(403, 404, 410)) return true
        if (error.type == HttpDataSource.HttpDataSourceException.TYPE_OPEN &&
            loadErrorInfo.loadEventInfo.bytesLoaded == 0L &&
            (error.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                error.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                hasNetworkOrTlsTimeout(error))) return true
        return error.type == HttpDataSource.HttpDataSourceException.TYPE_READ && loadErrorInfo.errorCount > 1
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (isFatalGoogleVideoError(loadErrorInfo)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    override fun getFallbackSelectionFor(
        fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
    ): LoadErrorHandlingPolicy.FallbackSelection? {
        if (isFatalGoogleVideoError(loadErrorInfo)) return null
        return super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
    }
}

/** Resolve on lazy preparation, when the item approaches the head of the queue.
 * ExoPlayer's outer MaskingMediaSource waits for the real child timeline. */
internal class ResolvingFactory(
    context: Context,
    private val store: AudioStore
) : MediaSource.Factory {
    private val sources = DefaultMediaSourceFactory(store.data).setLoadErrorHandlingPolicy(StreamLoadPolicy())
    private val localSources = DefaultMediaSourceFactory(context)
    override fun getSupportedTypes() = sources.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) =
        apply { sources.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) =
        apply { sources.setLoadErrorHandlingPolicy(policy) }
    override fun createMediaSource(item: MediaItem): MediaSource = object : CompositeMediaSource<Unit>() {
        private var job: Job? = null
        private var child: MediaSource? = null
        private var failure: IOException? = null
        private var retry = item.queueTag?.recovery == true
        override fun getMediaItem() = item
        override fun prepareSourceInternal(transferListener: TransferListener?) {
            super.prepareSourceInternal(transferListener)
            failure = null
            val directSong = item.song
            if (directSong != null && (directSong.local || directSong.url.startsWith("content://") || directSong.url.startsWith("file://"))) {
                val playable = item.buildUpon().setUri(directSong.url).build()
                val source = localSources.createMediaSource(playable)
                child = source
                prepareChildSource(Unit, source)
                return
            }
            val dispatcher = Handler(checkNotNull(Looper.myLooper())).asCoroutineDispatcher()
            job = CoroutineScope(dispatcher).launch {
                try {
                    val song = item.song ?: throw IOException("Missing media metadata")
                    val refresh = retry
                    retry = false
                    val audio = store.address(
                        song, retry = refresh, failedUrl = item.queueTag?.streamUrl,
                        failedUrls = item.queueTag?.failedUrls.orEmpty(),
                        failedClients = item.queueTag?.failedClients.orEmpty()
                    )
                    item.queueTag?.streamUrl = audio.url
                    item.queueTag?.streamClient = audio.client
                    item.queueTag?.recording=audio.details()
                    val playable = item.buildUpon().setUri(audio.url)
                        .setMimeType(if (audio.hls) MimeTypes.APPLICATION_M3U8 else null)
                        .setCustomCacheKey(audio.playbackCacheKey()).build()
                    val source = sources.createMediaSource(playable)
                    child = source
                    prepareChildSource(Unit,source)
                } catch (e: Exception) {
                    // A resolver's own timeout must reach Media3. Release cancels the entire job.
                    currentCoroutineContext().ensureActive()
                    failure = IOException("Unable to load recording",e)
                }
            }
        }
        override fun maybeThrowSourceInfoRefreshError() {
            failure?.let { throw it }
            super.maybeThrowSourceInfoRefreshError()
        }
        override fun onChildSourceInfoRefreshed(id: Unit, source: MediaSource, timeline: Timeline) {
            refreshSourceInfo(timeline)
        }
        override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long) =
            checkNotNull(child).createPeriod(id,allocator,startPositionUs)
        override fun releasePeriod(period: MediaPeriod) = checkNotNull(child).releasePeriod(period)
        override fun releaseSourceInternal() {
            job?.cancel()
            super.releaseSourceInternal()
            child = null
        }
    }
}
