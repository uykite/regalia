@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.*
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.regalia.domain.Track
import app.regalia.data.Recording
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import java.io.IOException

// Keep the identity of the resolved audio on its queue item. Preloading the next song cannot
// overwrite the active player's source, and we never expose an expiring stream URL to the UI.
internal class QueueTag(val song: Track) {
    @Volatile var recording: Recording? = null
}
internal fun Track.item() = MediaItem.Builder().setMediaId(id).setUri(url).setTag(QueueTag(this))
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
        .setArtworkUri(art.takeIf { it.isNotBlank() }?.let(Uri::parse))
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()).build()
internal val MediaItem.queueTag: QueueTag? get() = localConfiguration?.tag as? QueueTag
internal val MediaItem.song: Track? get() = queueTag?.song

/** Resolve on lazy preparation, when the item approaches the head of the queue.
 * ExoPlayer's outer MaskingMediaSource waits for the real child timeline. */
internal class ResolvingFactory(private val store: AudioStore) : MediaSource.Factory {
    private val sources = DefaultMediaSourceFactory(store.data)
    override fun getSupportedTypes() = sources.supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) =
        apply { sources.setDrmSessionManagerProvider(provider) }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) =
        apply { sources.setLoadErrorHandlingPolicy(policy) }
    override fun createMediaSource(item: MediaItem): MediaSource = object : CompositeMediaSource<Unit>() {
        private var job: Job? = null
        private var child: MediaSource? = null
        private var failure: IOException? = null
        override fun getMediaItem() = item
        override fun prepareSourceInternal(transferListener: TransferListener?) {
            super.prepareSourceInternal(transferListener)
            failure = null
            val dispatcher = Handler(checkNotNull(Looper.myLooper())).asCoroutineDispatcher()
            job = CoroutineScope(dispatcher).launch {
                try {
                    val song = item.song ?: throw IOException("Missing media metadata")
                    val audio = store.address(song)
                    item.queueTag?.recording=audio.details()
                    val playable = item.buildUpon().setUri(audio.url)
                        .setMimeType(if (audio.hls) MimeTypes.APPLICATION_M3U8 else null)
                        .setCustomCacheKey(audio.cacheKey()).build()
                    val source = sources.createMediaSource(playable)
                    child = source
                    prepareChildSource(Unit,source)
                } catch (e: Exception) {
                    if (e !is CancellationException) failure = IOException("Unable to load recording",e)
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
