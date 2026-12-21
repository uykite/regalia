package app.regalia

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.*
import app.regalia.domain.Track
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class TrackAnalyzerTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), MusicDb::class.java
    ).build()
    private val store = LibraryStore(db)
    private val song = Track("sc:1", "Dawn", "Artist", "https://soundcloud.com/artist/dawn")
    private val requests = CopyOnWriteArrayList<String>()
    @After fun close() { db.close() }

    private fun analyzer(onCall: (Call) -> Unit = {}, body: (Request) -> String): TrackAnalyzer {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.encodedPath
            onCall(chain.call())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body(request).toResponseBody()).build()
        }.build()
        val keys = object : KeyStore {
            override var client = "local"
            override var fetched = System.currentTimeMillis()
        }
        return TrackAnalyzer(client, Catalog(client, keys), store)
    }

    @Test fun skippedMetadataCannotReplaceAnExactMatch() = runBlocking {
        val analyzer = analyzer { request ->
            when (request.url.encodedPath) {
                "/search" -> """{"data":[{"id":"11"},{"id":"12","artist":{"name":"Artist"}},
                    {"id":"13","title":"Dawn"},{"id":"14","title":"Dawn","artist":{"name":"Artist"}}]}"""
                "/track/14" -> """{"bpm":125,"album":{"genre_id":152}}"""
                else -> """{"bpm":40,"album":{"genre_id":129}}"""
            }
        }
        analyzer.analyzeMissing(listOf(song))
        assertEquals(listOf("/search", "/track/14"), requests.toList())
        val features = store.features.first().getValue(song.id)
        assertEquals(125, features.bpm)
        assertEquals("Rock", features.genre)
    }

    @Test fun aSecondBatchDuringAnalysisAddsNewLikesOnlyOnce() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val analyzer = analyzer {
            started.countDown()
            check(release.await(4, TimeUnit.SECONDS))
            """{"data":[]}"""
        }
        val first = song.copy(genre="Rock")
        val second = song.copy(id="sc:2", title="Sunset", genre="Jazz")
        coroutineScope {
            launch(Dispatchers.IO) { analyzer.analyzeMissing(listOf(first)) }
            try {
                assertTrue(started.await(4, TimeUnit.SECONDS))
                launch(start=CoroutineStart.UNDISPATCHED) { analyzer.analyzeMissing(listOf(first, second, second)) }
            } finally { release.countDown() }
        }
        assertEquals(setOf(first.id, second.id), store.features.first().keys)
        assertEquals(2, requests.size)
        assertNull(analyzer.analyzing.value)
    }

    @Test fun missingWaveformDoesNotBecomeARealEnergyMeasurement() = runBlocking {
        val analyzer = analyzer { request ->
            if (request.url.host == "api.deezer.com") """{"data":[]}""" else """{"samples":[]}"""
        }
        val track = song.copy(genre="Rock", wave="https://wave.sndcdn.com/dawn.json")
        analyzer.analyzeMissing(listOf(track))
        assertEquals(-1f, store.features.first().getValue(track.id).energy, 0f)
    }

    @Test fun cancellingAnalysisClosesHttpAndSkipsTheFallback() = runBlocking {
        val started = CompletableDeferred<Call>()
        val analyzer = analyzer(onCall = { call ->
            started.complete(call)
            val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (!call.isCanceled() && System.nanoTime() < limit) Thread.sleep(5)
        }) { """{"data":[]}""" }
        val job = launch { analyzer.analyzeMissing(listOf(song)) }
        val call = withTimeout(4000) { started.await() }
        job.cancelAndJoin()
        assertTrue(call.isCanceled())
        assertEquals(1, requests.size)
        assertNull(analyzer.analyzing.value)
        assertTrue(store.features.first().isEmpty())
    }

    @Test fun liveDeezerTrackDetails() = checkLiveMetadata("api.deezer.com")

    @Test fun liveItunesGenreAfterDeezerMiss() = checkLiveMetadata("itunes.apple.com")

    private fun checkLiveMetadata(host: String) = runBlocking {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online"))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host != host) throw java.io.IOException("Isolating $host")
            requests += request.url.encodedPath
            chain.proceed(request)
        }.build()
        val keys = object : KeyStore {
            override var client = ""
            override var fetched = 0L
        }
        val track = song.copy(title="Yellow", artist="Coldplay", duration=266000)
        TrackAnalyzer(client, Catalog(client, keys), store).analyzeMissing(listOf(track))
        val result = store.features.first()[track.id]
        assertTrue("No metadata returned by $host", result != null)
        assertTrue("No genre recorded for $host", result!!.genre.isNotBlank())
        assertTrue("/search" in requests)
        if (host == "api.deezer.com") assertTrue(requests.any { it.startsWith("/track/") })
    }
}
