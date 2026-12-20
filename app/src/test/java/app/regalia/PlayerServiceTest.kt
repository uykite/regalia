package app.regalia

import androidx.media3.common.Player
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
    @Test fun sessionQueueAndSleep() {
        val controller = Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service = controller.get()
            val playback = service.playback
            val p = service.player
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
