package app.regalia

import app.regalia.data.*
import app.regalia.domain.*
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class CatalogLookupTest {
    @Test fun onlySoundCloudPlaybackHostsAreAcceptedForSampleChecks() {
        assertTrue(isSoundCloudMedia("https://playback.media-streaming.soundcloud.cloud/audio/playlist.m3u8"))
        assertTrue(isSoundCloudMedia("https://cf-preview-media.sndcdn.com/sample.mp3"))
        assertFalse(isSoundCloudMedia("https://playback.media-streaming.soundcloud.cloud.example.com/sample"))
        assertFalse(isSoundCloudMedia("https://example.soundcloud.cloud/sample"))
        assertFalse(isSoundCloudMedia("http://playback.media-streaming.soundcloud.cloud/sample"))
        assertFalse(isSoundCloudMedia("https://example.org@playback.media-streaming.soundcloud.cloud/sample"))
    }

    private val keys=object: KeyStore {
        override var client="local-test"
        override var fetched=System.currentTimeMillis()
    }
    private fun response(request: Request,content: String)=Response.Builder().request(request)
        .code(200).message("OK").protocol(Protocol.HTTP_1_1).header("Content-Type","application/json")
        .body(content.toResponseBody()).build()

    private fun song(id: String,title: String,artist: String,length: String) = """
        {"musicResponsiveListItemRenderer":{
          "playlistItemData":{"videoId":"$id"},
          "flexColumns":[
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$artist"},{"text":" · "},{"text":"$length"}]}}}
          ],
          "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/$id/default.jpg","width":120,"height":120}]}}}
        }}
    """.trimIndent()

    @Test fun musicCatalogueIsParsedWhenVideoSearchFails() = runBlocking {
        val page="""{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song("11111111111","Human After All (Instrumental)","2hollis","3:37")},
            ${song("22222222222","Human After All","2hollis","3:37")},
            ${song("22222222222","Human After All","2hollis","3:37")},
            ${song("33333333333","Human After All","Another singer","3:36")}
          ]}}
        ]}}}}]}}}"""
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            if(request.url.host!="music.youtube.com") throw IOException("Video catalogue offline")
            when {
                "get_search_suggestions" in request.url.encodedPath -> response(request,"{}".repeat(300))
                request.url.encodedPath.endsWith("/search") -> response(request,page)
                else -> throw IOException("Unexpected endpoint")
            }
        }.build()
        val hits=Catalog(client,keys).search("2hollis Human After All",Source.YT,Kind.TRACK)
        val results=hits.mapNotNull(Hit::track)
        assertEquals(3,results.size)
        val best=results.first()
        assertEquals("yt:22222222222",best.id)
        assertEquals(217000,best.duration)
        assertEquals("2hollis",best.artist)
        assertTrue(best.musicCatalog)
        assertEquals(listOf(best),matches(best.copy(id="sc:1",preview=true),results))
    }

    @Test fun keyboardCorrectionAndExplicitSource() = runBlocking {
        val requests=mutableListOf<String>()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val req=chain.request()
            assertEquals("api-v2.soundcloud.com",req.url.host)
            val term=checkNotNull(req.url.queryParameter("q"))
            requests+=term
            val row=if(term=="кино") """{"id":42,"title":"Группа крови","user":{"username":"КИНО","verified":true},
                "permalink_url":"https://soundcloud.com/test/track","duration":284000}""" else ""
            response(req,"""{"collection":[$row]}""")
        }.build()
        val result=Catalog(client,keys).search("rbyj",Source.SC,Kind.TRACK)
        assertEquals(listOf("rbyj","кино"),requests)
        assertEquals("Группа крови",result.single().name)
        assertTrue(result.single().track!!.verified)
    }

    @Test fun replacingQueryCancelsTheCallInFlight() = runBlocking {
        val entered=CountDownLatch(1)
        val cancelled=AtomicBoolean(false)
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            entered.countDown()
            val until=System.nanoTime()+5_000_000_000L
            while(!chain.call().isCanceled() && System.nanoTime()<until) Thread.sleep(5)
            cancelled.set(chain.call().isCanceled())
            throw IOException("cancelled")
        }.build()
        val catalog=Catalog(client,keys)
        val job=launch(Dispatchers.IO) { catalog.search("old search",Source.SC,Kind.TRACK) }
        assertTrue(entered.await(3,TimeUnit.SECONDS))
        withTimeout(2000) { job.cancelAndJoin() }
        assertTrue(cancelled.get())
    }
}
