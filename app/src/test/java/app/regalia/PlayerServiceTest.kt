@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.regalia.data.Address
import app.regalia.domain.Track
import app.regalia.playback.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class PlayerServiceTest {
    @Test fun delayedQueueContinuationAdvancesOnlyWhenStillPlaying() {
        val controller=Robolectric.buildService(PlayerService::class.java).create()
        try {
            val player=controller.get().player
            val first=Track("sc:101","First","Artist","https://soundcloud.com/test/first")
            val next=first.copy(id="sc:102",title="Second")
            var readyToPlay=false
            var state=Player.STATE_ENDED
            var prepares=0
            val delayed=object : ForwardingPlayer(player) {
                override fun getPlaybackState()=state
                override fun getPlayWhenReady()=readyToPlay
                override fun prepare() { prepares++ }
            }
            player.setMediaItem(first.item())
            delayed.appendContinuation(listOf(next.item()))
            assertEquals(first, player.currentMediaItem?.song)
            assertEquals(0,prepares)
            readyToPlay=true
            state=Player.STATE_READY
            player.setMediaItem(first.item())
            delayed.appendContinuation(listOf(next.item()))
            assertEquals(first, player.currentMediaItem?.song)
            assertEquals(0,prepares)
            state=Player.STATE_ENDED
            player.setMediaItem(first.item())
            delayed.appendContinuation(listOf(next.item()))
            assertEquals(next, player.currentMediaItem?.song)
            assertEquals(1,prepares)
        } finally { controller.destroy() }
    }

    @Test fun failedYoutubeUrlAllowsMultipleRecoveriesUpToLimit() {
        val song = Track("yt:abcdefghijk","Track","Artist","https://www.youtube.com/watch?v=abcdefghijk")
        val initial = song.item().queueTag!!
        initial.streamUrl = "https://r1.googlevideo.com/videoplayback?itag=140"
        initial.streamClient = "TVHTML5_SAMSUNG_AUTH"
        val retry1 = song.item(
            recovery = true, failedUrl = initial.streamUrl, attempts = 1,
            failedUrls = listOfNotNull(initial.streamUrl),
            failedClients = listOfNotNull(initial.streamClient)
        ).queueTag!!
        val retry2 = song.item(
            recovery = true, failedUrl = "https://r2.googlevideo.com/videoplayback?itag=251",
            attempts = MAX_YT_RECOVERIES,
            failedUrls = listOfNotNull(initial.streamUrl),
            failedClients = listOf("TVHTML5_SAMSUNG_AUTH", "WEB_SAFARI_AUTH")
        ).queueTag!!
        assertEquals(initial.streamUrl, retry1.streamUrl)
        assertEquals(listOf("TVHTML5_SAMSUNG_AUTH"), retry1.failedClients)
        assertEquals(listOf("TVHTML5_SAMSUNG_AUTH", "WEB_SAFARI_AUTH"), retry2.failedClients)
        assertNull(song.item().queueTag!!.streamUrl)
        assertTrue(song.item().queueTag!!.failedClients.isEmpty())
        assertEquals(3, MAX_YT_RECOVERIES)
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        )) {
            assertTrue(initial.canRecover(code))
            assertTrue(retry1.canRecover(code))
            assertFalse(retry2.canRecover(code))
            assertTrue(song.item().queueTag!!.canRecover(code))
        }
        assertFalse(initial.canRecover(PlaybackException.ERROR_CODE_DECODING_FAILED))
        val sc = song.copy(id="sc:1").item().queueTag!!
        assertTrue(sc.canRecover(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(sc.canRecover(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(song.copy(id="sc:1").item(recovery = true).queueTag!!.canRecover(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse(song.copy(id="sc:1").item(recovery = true, attempts = 2).queueTag!!.canRecover(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        val scOnYt = song.copy(id="sc:1").item(recovery = true, attempts = 2, failedUrl = initial.streamUrl).queueTag!!
        assertTrue(scOnYt.canRecover(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
    }

    @Test fun streamLoadPolicyAllowsOneReadRetryAndFastFailsTlsOpenTimeout() {
        val spec = DataSpec(Uri.parse("https://r1.googlevideo.com/videoplayback"))
        val policy = StreamLoadPolicy()
        val readErr = HttpDataSource.HttpDataSourceException(
            spec, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            HttpDataSource.HttpDataSourceException.TYPE_READ
        )
        assertTrue(policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), readErr, 1)) >= 0L)
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), readErr, 2)))
        val tlsCause = javax.net.ssl.SSLHandshakeException("Read timed out").apply {
            initCause(java.net.SocketTimeoutException("Read timed out"))
        }
        val openTls = HttpDataSource.HttpDataSourceException(
            java.io.IOException(tlsCause), spec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(
            LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), openTls, 1)))
    }

    @Test fun chunkedGoogleVideoDataSourceSplitsUnboundedRequestsIntoRanges() {
        val payload = ByteArray(25) { it.toByte() }
        val openedRanges = mutableListOf<Pair<Long, Long>>()
        val fakeUpstream = object : DataSource {
            private var pos = 0L
            private var end = 0L
            private var headers: Map<String, List<String>> = emptyMap()
            private var activeUri: Uri? = null
            override fun addTransferListener(transferListener: TransferListener) = Unit
            override fun open(dataSpec: DataSpec): Long {
                activeUri = dataSpec.uri
                pos = dataSpec.position
                val reqLen = if (dataSpec.length == C.LENGTH_UNSET.toLong()) payload.size - pos else dataSpec.length
                end = minOf(payload.size.toLong(), pos + reqLen)
                openedRanges += pos to (end - pos)
                val lastByte = (end - 1).coerceAtLeast(pos)
                headers = mapOf("Content-Range" to listOf("bytes $pos-$lastByte/${payload.size}"))
                return (end - pos).coerceAtLeast(0L)
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (pos >= end) return C.RESULT_END_OF_INPUT
                val n = minOf(length.toLong(), end - pos).toInt()
                payload.copyInto(buffer, offset, pos.toInt(), pos.toInt() + n)
                pos += n
                return n
            }
            override fun getUri(): Uri? = activeUri
            override fun getResponseHeaders(): Map<String, List<String>> = headers
            override fun close() = Unit
        }
        val chunked = ChunkedGoogleVideoDataSource(fakeUpstream, chunkSize = 10L)
        val spec = DataSpec(Uri.parse("https://rr1.googlevideo.com/videoplayback?itag=140"))
        assertEquals(25L, chunked.open(spec))
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(7)
        while (true) {
            val n = chunked.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        chunked.close()
        assertArrayEquals(payload, out.toByteArray())
        assertEquals(listOf(0L to 10L, 10L to 10L, 20L to 5L), openedRanges)
    }

    @Test fun youtubePlaybackSeparatesPartialFormatsAndKeepsDownloadKeys() {
        val url = "https://r1.googlevideo.com/videoplayback?itag=140"
        val m4a = Address("yt:abcdefghijk", url, false, 1L)
        val webm = m4a.copy(url = url.replace("140", "251"))
        assertNotEquals(m4a.playbackCacheKey(), webm.playbackCacheKey())
        assertEquals(m4a.playbackCacheKey(), m4a.copy(url = "$url&expire=123").playbackCacheKey())
        assertEquals(m4a.cacheKey(), m4a.copy(resolved = 0L).playbackCacheKey())
        assertNull(m4a.copy(hls = true).playbackCacheKey())
        assertNull(m4a.copy(url = url.substringBefore('?')).playbackCacheKey())
        val sc = m4a.copy(id = "sc:1", url = "https://cdn.soundcloud.com/file")
        assertEquals(sc.cacheKey(), sc.playbackCacheKey())
    }

    @Test fun youtubeOpenTimeoutRefreshesUrlButReadsStillRetry() {
        val spec = DataSpec(Uri.parse("https://r1.googlevideo.com/videoplayback"))
        fun delayFor(type: Int, reason: Int = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT): Long {
            val error = HttpDataSource.HttpDataSourceException(spec, reason, type)
            return StreamLoadPolicy().getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(
                LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), error, 1))
        }
        assertEquals(C.TIME_UNSET, delayFor(HttpDataSource.HttpDataSourceException.TYPE_OPEN))
        assertEquals(C.TIME_UNSET, delayFor(HttpDataSource.HttpDataSourceException.TYPE_OPEN, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(delayFor(HttpDataSource.HttpDataSourceException.TYPE_READ) >= 0L)
        assertTrue(delayFor(HttpDataSource.HttpDataSourceException.TYPE_READ, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) >= 0L)
    }

    @Test fun onlyExpiredYoutubeUrlsSkipNormalHttpRetries() {
        val policy = StreamLoadPolicy()
        fun retryDelay(host: String, status: Int): Long {
            val spec = DataSpec(Uri.parse("https://$host/videoplayback"))
            val error = HttpDataSource.InvalidResponseCodeException(status, "error", null, emptyMap(), spec, byteArrayOf())
            return policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(
                LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), error, 2))
        }
        for (status in listOf(403, 404, 410)) assertEquals(C.TIME_UNSET, retryDelay("r1.googlevideo.com", status))
        assertTrue(retryDelay("r1.googlevideo.com", 503) >= 0L)
        assertTrue(retryDelay("cdn.soundcloud.com", 403) >= 0L)
        assertTrue(retryDelay("notgooglevideo.com", 404) >= 0L)
    }

    @Test fun googlevideoFatalErrorsDisableHlsTrackFallback() {
        val policy = StreamLoadPolicy()
        val fallbackOptions = LoadErrorHandlingPolicy.FallbackOptions(1, 0, 4, 0)
        fun selectionFor(host: String, error: java.io.IOException): LoadErrorHandlingPolicy.FallbackSelection? {
            val spec = DataSpec(Uri.parse("https://$host/videoplayback"))
            return policy.getFallbackSelectionFor(
                fallbackOptions,
                LoadErrorHandlingPolicy.LoadErrorInfo(
                    LoadEventInfo(1L, spec, 0L), MediaLoadData(C.DATA_TYPE_MEDIA), error, 1
                )
            )
        }
        fun httpError(host: String, status: Int) = HttpDataSource.InvalidResponseCodeException(
            status, "error", null, emptyMap(), DataSpec(Uri.parse("https://$host/videoplayback")), byteArrayOf()
        )
        for (status in listOf(403, 404, 410)) {
            assertNull(selectionFor("r1.googlevideo.com", httpError("r1.googlevideo.com", status)))
        }
        val openTimeout = HttpDataSource.HttpDataSourceException(
            DataSpec(Uri.parse("https://r1.googlevideo.com/videoplayback")),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        val openFailed = HttpDataSource.HttpDataSourceException(
            DataSpec(Uri.parse("https://r1.googlevideo.com/videoplayback")),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        assertNull(selectionFor("r1.googlevideo.com", openTimeout))
        assertNull(selectionFor("r1.googlevideo.com", openFailed))
        assertNotNull(selectionFor("r1.googlevideo.com", httpError("r1.googlevideo.com", 503)))
        assertNotNull(selectionFor("cdn.soundcloud.com", httpError("cdn.soundcloud.com", 403)))
    }

    @Test fun sessionQueueAndSleep() {
        val controller = Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service = controller.get()
            val playback = service.playback
            val p = service.player
            assertTrue(C.TRACK_TYPE_VIDEO in p.trackSelectionParameters.disabledTrackTypes)
            val a = Track("sc:1","First","Test","https://soundcloud.com/test/first")
            val b = a.copy(id="sc:2",title="Second")
            val c = a.copy(id="sc:3",title="Third")
            p.setMediaItems(listOf(a.item(),b.item()))
            playback.add(c,true)
            assertEquals(c,p.getMediaItemAt(1).song)
            playback.move(1,2)
            assertEquals(b,p.getMediaItemAt(1).song)
            playback.remove(2)
            assertEquals(2,p.mediaItemCount)
            playback.repeat()
            assertEquals(Player.REPEAT_MODE_ALL,p.repeatMode)
            playback.repeat()
            assertEquals(Player.REPEAT_MODE_ONE,p.repeatMode)
            playback.repeat()
            assertEquals(Player.REPEAT_MODE_OFF,p.repeatMode)
            playback.shuffle()
            assertTrue(p.shuffleModeEnabled)
            playback.sleep(15)
            assertTrue(playback.position.value.remaining!! in 895000..900000)
            playback.sleep(-1)
            assertTrue(p.pauseAtEndOfMediaItems)
            playback.sleep(0)
            assertNull(playback.position.value.remaining)
            assertFalse(p.pauseAtEndOfMediaItems)
            playback.chooseVersion(a,c)
            assertEquals(2,p.mediaItemCount)
            assertEquals(c,p.currentMediaItem?.song)
            assertEquals(b,p.getMediaItemAt(1).song)
        } finally { controller.destroy() }
    }

    @Test fun rateAppliesToOneQueueItemOnly() {
        val controller=Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service=controller.get()
            val a=Track("sc:1","Track","Artist","https://soundcloud.com/test/1",duration=200000)
            val b=a.copy(id="sc:2",duration=222000)
            val item=a.item()
            item.queueTag!!.recording=app.regalia.data.Recording(b,1.11f,true)
            val player=service.player
            player.setMediaItems(listOf(item,b.item()))
            assertEquals(1.11f,player.playbackParameters.speed,.0001f)
            assertEquals(1.11f,player.playbackParameters.pitch,.0001f)
            service.playback.seek(10000L)
            assertEquals(11100L,player.currentPosition)
            player.seekToDefaultPosition(1)
            assertEquals(1f,player.playbackParameters.speed,.0001f)
            assertEquals(1f,player.playbackParameters.pitch,.0001f)
        } finally { controller.destroy() }
    }

    @Test fun userVibeComposesWithRecordingRateWithoutAlteringSeek() {
        val controller = Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service = controller.get()
            val a = Track("sc:1", "Track", "Artist", "https://soundcloud.com/test/1", duration = 200000)
            val b = a.copy(id = "sc:2", duration = 222000)
            val item = a.item()
            item.queueTag!!.recording = app.regalia.data.Recording(b, 1.10f, true)
            val player = service.player
            player.setMediaItems(listOf(item, b.item()))
            service.applyTone(app.regalia.data.Tone(speed = 0.85f, pitch = 0.80f, reverb = 0.5f, vibePreset = -1))
            assertEquals(1.10f * 0.85f, player.playbackParameters.speed, 0.001f)
            assertEquals(1.10f * 0.80f, player.playbackParameters.pitch, 0.001f)
            service.playback.seek(10000L)
            assertEquals(11000L, player.currentPosition)
        } finally { controller.destroy() }
    }

    @Test fun abLoopStateTransitionsAndClearsOnTrackChange() {
        val controller = Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service = controller.get()
            val playback = service.playback
            val a = Track("sc:1", "First", "Artist", "https://soundcloud.com/test/1", duration = 120000)
            val b = a.copy(id = "sc:2", title = "Second")
            service.player.setMediaItems(listOf(a.item(), b.item()))

            playback.setLoopA(10_000L)
            assertEquals(10_000L, playback.loop.value.startMs)
            assertNull(playback.loop.value.endMs)
            assertFalse(playback.loop.value.active)

            // Too close to A (<500ms) is ignored
            playback.setLoopB(10_200L)
            assertNull(playback.loop.value.endMs)
            assertFalse(playback.loop.value.active)

            // Valid B activates loop
            playback.setLoopB(25_000L)
            assertEquals(10_000L, playback.loop.value.startMs)
            assertEquals(25_000L, playback.loop.value.endMs)
            assertTrue(playback.loop.value.active)

            // B earlier than A by >=500ms swaps cleanly
            playback.setLoopB(5_000L)
            assertEquals(5_000L, playback.loop.value.startMs)
            assertEquals(10_000L, playback.loop.value.endMs)
            assertTrue(playback.loop.value.active)

            // Moving A past B - 500ms clears B
            playback.setLoopA(12_000L)
            assertEquals(12_000L, playback.loop.value.startMs)
            assertNull(playback.loop.value.endMs)
            assertFalse(playback.loop.value.active)

            playback.setLoopB(20_000L)
            assertTrue(playback.loop.value.active)

            // Switching to another track clears loop
            service.player.seekToDefaultPosition(1)
            assertNull(playback.loop.value.startMs)
            assertNull(playback.loop.value.endMs)
            assertFalse(playback.loop.value.active)

            playback.setLoopA(1000L)
            playback.setLoopB(5000L)
            playback.clearLoop()
            assertFalse(playback.loop.value.active)
        } finally { controller.destroy() }
    }

    @Test fun downloadServiceCanInitialize() {
        val controller = Robolectric.buildService(OfflineService::class.java).create()
        try { assertNotNull(controller.get().store.manager) }
        finally { controller.destroy() }
    }
}
