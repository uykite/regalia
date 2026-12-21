@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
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
        val retry1 = song.item(recovery = true, failedUrl = initial.streamUrl, attempts = 1, failedUrls = listOfNotNull(initial.streamUrl)).queueTag!!
        val retry2 = song.item(recovery = true, failedUrl = "https://r2.googlevideo.com/videoplayback?itag=251", attempts = MAX_YT_RECOVERIES, failedUrls = listOfNotNull(initial.streamUrl)).queueTag!!
        assertEquals(initial.streamUrl, retry1.streamUrl)
        assertNull(song.item().queueTag!!.streamUrl)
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
        assertFalse(sc.canRecover(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertFalse(sc.canRecover(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(song.copy(id="sc:1").item(recovery = true).queueTag!!.canRecover(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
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

    @Test fun downloadServiceCanInitialize() {
        val controller = Robolectric.buildService(OfflineService::class.java).create()
        try { assertNotNull(controller.get().store.manager) }
        finally { controller.destroy() }
    }
}
