@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.*
import app.regalia.domain.Track
import app.regalia.playback.AudioStore
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class OfflineAudioTest {
    @Test fun pinnedHlsSurvivesStreamCacheClear() {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,MusicDb::class.java).build()
        val library=LibraryStore(db)
        val manifest="#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nclip.aac\n#EXT-X-ENDLIST\n"
        val bytes=ByteArray(32768) { (it%128).toByte() }
        val calls=AtomicInteger()
        var connected=true
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            calls.incrementAndGet()
            if (!connected) throw IOException("offline")
            val payload=if(request.url.encodedPath=="/song.m3u8") manifest.toByteArray() else bytes
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Length",payload.size.toString()).body(payload.toResponseBody()).build()
        }.build()
        val store=AudioStore(ctx,http,library,Catalog(http,AppModule.keys(ctx)),Settings(ctx))
        val root="https://audio.example/"
        val track=Track("sc:29","Track","Artist","https://soundcloud.com/test/track")
        fun read(link: String)=DataSourceInputStream(store.data.createDataSource(),DataSpec(Uri.parse(link))).use { it.readBytes() }
        try {
            assertArrayEquals(bytes,read(root+"stream.aac"))
            assertTrue(runBlocking { store.used() }>0)
            connected=false
            assertArrayEquals(bytes,read(root+"stream.aac"))
            assertEquals(1,calls.get())
            connected=true
            runBlocking { library.remember(track) }
            val request=DownloadRequest.Builder(track.id,Uri.parse(root+"song.m3u8"))
                .setMimeType(MimeTypes.APPLICATION_M3U8).build()
            store.manager.setRequirements(Requirements(0))
            store.manager.addDownload(request)
            store.manager.resumeDownloads()
            var state:Int?=null
            val deadline=System.nanoTime()+12_000_000_000L
            while(System.nanoTime()<deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                state=store.manager.downloadIndex.getDownload(track.id)?.state
                if(state==Download.STATE_COMPLETED || state==Download.STATE_FAILED) break
                Thread.sleep(25)
            }
            assertEquals(Download.STATE_COMPLETED,state)
            connected=false
            val count=calls.get()
            runBlocking { store.clear() }
            assertEquals(0L,runBlocking { store.used() })
            val offline=runBlocking { store.address(track) }
            assertTrue(offline.hls)
            assertEquals(manifest,read(offline.url).decodeToString())
            assertArrayEquals(bytes,read(root+"clip.aac"))
            assertEquals("Playback must not access the network",count,calls.get())
        } finally {
            store.manager.release()
            db.close()
        }
    }
}
