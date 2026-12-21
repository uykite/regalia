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
import app.regalia.data.Address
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class OfflineAudioTest {
    @Test fun cancellingAndReaddingADownloadKeepsTheNewRequest() {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(ctx,MusicDb::class.java).build()
        val library=LibraryStore(db)
        val requests=CopyOnWriteArrayList<Call>()
        val gates=List(2) { CountDownLatch(1) }
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val index=requests.size
            requests.add(chain.call())
            gates.getOrNull(index)?.await(8,TimeUnit.SECONDS)
            throw IOException("test response")
        }.build()
        val keys=object:KeyStore { override var client="local"; override var fetched=System.currentTimeMillis() }
        val store=AudioStore(ctx,http,library,Catalog(http,keys),Settings(ctx))
        val track=Track("sc:30","Track","Artist","https://soundcloud.com/test/track")
        fun pumpUntil(done: () -> Boolean) {
            val deadline=System.nanoTime()+4_000_000_000L
            while (!done() && System.nanoTime()<deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(done())
        }
        try {
            store.enqueue(track)
            pumpUntil { requests.size==1 }
            store.remove(track.id)
            store.enqueue(track)
            pumpUntil { requests.size==2 }
            gates[0].countDown()
            pumpUntil { http.dispatcher.runningCallsCount()==1 }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("The cancelled job cleared the replacement", track.id in store.progress.value)
            assertTrue("The cancelled job retained its socket",requests[0].isCanceled())
            assertFalse(requests[1].isCanceled())
            store.remove(track.id)
            assertTrue(requests[1].isCanceled())
            assertFalse(track.id in store.progress.value)
        } finally {
            gates.forEach { it.countDown() }
            store.manager.release()
            db.close()
        }
    }

    @Test fun missingOfflineRecordingFailsBeforeAnyHttpCall() {
        val ctx=ApplicationProvider.getApplicationContext<Context>()
        shadowOf(ctx.getSystemService(android.net.ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        val db=Room.inMemoryDatabaseBuilder(ctx,MusicDb::class.java).build()
        val library=LibraryStore(db)
        val calls=AtomicInteger()
        val http=OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw IOException("offline")
        }.build()
        val store=AudioStore(ctx,http,library,Catalog(http,AppModule.keys(ctx)),Settings(ctx))
        val track=Track("sc:31","Track","Artist","https://soundcloud.com/test/track")
        try {
            val error=runBlocking { runCatching { store.address(track) }.exceptionOrNull() }
            assertTrue(error is IOException)
            assertEquals(0,calls.get())
            val saved=Address(track.id,"https://audio.example/cached.mp3",false,1L)
            runBlocking { library.dao.save(saved) }
            assertEquals(saved,runBlocking { store.address(track) })
            assertEquals(0,calls.get())
        } finally {
            store.manager.release()
            db.close()
        }
    }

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
