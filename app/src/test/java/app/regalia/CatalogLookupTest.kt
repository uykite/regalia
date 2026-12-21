package app.regalia

import app.regalia.data.*
import app.regalia.domain.*
import app.regalia.playback.ANDROID_VR_UA
import app.regalia.playback.IOS_PRODUCER_UA
import app.regalia.playback.IOS_UA
import app.regalia.playback.MOBILE_UA
import app.regalia.playback.SAFARI_UA
import app.regalia.playback.SAMSUNG_TV_UA
import app.regalia.playback.youtubeStreamRequest
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper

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

    @Test fun lyricsKeepExactPlainTextWhenTheTimedSearchFails() = runBlocking {
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            if (request.url.encodedPath=="/api/get") response(request,"""{"plainLyrics":"Exact plain text","syncedLyrics":null}""")
            else throw IOException("search unavailable")
        }.build()
        val track=Track("sc:123","Test Song","Artist","https://soundcloud.com/test/song")
        val result=Catalog(http,keys).lyrics(track)
        assertEquals("Exact plain text",result.plain)
        assertTrue(result.lines.isEmpty())
    }

    @Test fun lyricsKeepTheNetworkErrorIfNeitherEndpointResponds() = runBlocking {
        val http=OkHttpClient.Builder().addInterceptor { throw IOException("offline") }.build()
        val track=Track("sc:123","Test Song","Artist","https://soundcloud.com/test/song")
        val error=runCatching { Catalog(http,keys).lyrics(track) }.exceptionOrNull()
        assertTrue(error is IOException)
    }

    @Test fun chartsRetryTransientFailureAndSkipIncompleteRows() = runBlocking {
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (requests.incrementAndGet() == 1) throw java.net.SocketTimeoutException("temporary")
            response(chain.request(),"""{"collection":[
                {"track":{"title":"No id","permalink_url":"https://soundcloud.com/test/missing"}},
                {"track":{"id":12,"title":"Real song","permalink_url":"https://soundcloud.com/test/song","duration":180000}},
                {"track":{"id":12,"title":"Duplicate","permalink_url":"https://soundcloud.com/test/song"}}
            ]}""")
        }.build()
        val tracks = Catalog(http,keys).charts("all-music")
        assertEquals(2,requests.get())
        assertEquals(listOf("sc:12"),tracks.map { it.id })
    }

    @Test fun failedAlbumSearchDoesNotReportAnEmptyCatalogue() = runBlocking {
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("offline")
        }.build()
        val error = runCatching { Catalog(http,keys).search("test", Source.YT, Kind.ALBUM) }.exceptionOrNull()
        assertTrue("Should surface the lookup failure",error != null && error !is CancellationException)
        assertTrue(requests.get() >= 2)
    }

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

    @Test fun youtubeShowsRankedSongsBeforeSlowVideoSearchAndRetriesOnlyFailedPage() = runBlocking {
        val page = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song("11111111111","Human After All (Instrumental)","2hollis","3:37")},
            ${song("22222222222","Human After All","2hollis","3:37")}
          ]}}
        ]}}}}]}}}"""
        val partialShown = CountDownLatch(1)
        val musicRequests = AtomicInteger()
        val videoRequests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "api-v2.soundcloud.com" -> response(req, """{"collection":[
                    {"id":42,"title":"Human After All","user":{"username":"2hollis"},
                     "permalink_url":"https://soundcloud.com/test/track","duration":217000}
                ]}""")
                req.url.host != "music.youtube.com" -> {
                    videoRequests.incrementAndGet()
                    partialShown.await(3, TimeUnit.SECONDS)
                    throw IOException("Video catalogue offline")
                }
                "get_search_suggestions" in req.url.encodedPath -> response(req, "{}".repeat(300))
                req.url.encodedPath.endsWith("/search") -> {
                    musicRequests.incrementAndGet()
                    response(req, page)
                }
                else -> throw IOException("Unexpected endpoint")
            }
        }.build()
        val catalog = Catalog(client, keys)
        val query = "2hollis Human After All"
        val partial = mutableListOf<List<Hit>>()
        val final = catalog.search(query, Source.YT, Kind.TRACK) { hits ->
            partial.add(hits)
            partialShown.countDown()
        }
        assertEquals(listOf(final), partial)
        assertEquals("yt:22222222222", final.first().track?.id)
        val beforeRetry = videoRequests.get()
        assertTrue(beforeRetry > 0)
        assertEquals(final, catalog.search(query.uppercase(), Source.YT, Kind.TRACK))
        assertTrue(videoRequests.get() > beforeRetry)
        assertEquals(1, musicRequests.get())
        assertEquals("sc:42", catalog.search(query, Source.SC, Kind.TRACK).single().track?.id)
    }

    @Test fun verifiedMusicMatchCancelsSlowVideoSearchDuringPlayback() = runBlocking {
        val id = "22222222222"
        val page = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[${song(id,"Human After All","2hollis","3:37")}]}}
        ]}}}}]}}}"""
        val player = """{"playabilityStatus":{"status":"OK"},
          "videoDetails":{"videoId":"$id","title":"Human After All","author":"2hollis","lengthSeconds":"217"},
          "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
            "url":"https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}]}}"""
        val videoStarted = CountDownLatch(1)
        val videoCancelled = AtomicBoolean()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") -> {
                    if (!videoStarted.await(3, TimeUnit.SECONDS)) throw IOException("Video search not started")
                    response(req, page)
                }
                req.url.host == "www.youtube.com" && videoStarted.count > 0 -> {
                    videoStarted.countDown()
                    val until = System.nanoTime() + 5_000_000_000L
                    while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(5)
                    videoCancelled.set(chain.call().isCanceled())
                    throw IOException("Slow video catalogue")
                }
                req.url.encodedPath.endsWith("/player") -> response(req, player)
                req.url.host == "api-v2.soundcloud.com" -> response(req, """{"collection":[]}""")
                else -> response(req, "{}")
            }
        }.build()
        val original = Track("sc:42", "Human After All", "2hollis", "https://soundcloud.com/test/track",
            duration = 217_000, preview = true)
        val result = Catalog(client, keys).resolve(original)
        assertEquals("yt:$id", result.actual()?.id)
        assertTrue("Playback waited for the other catalogue", videoCancelled.get())
    }

    @Test fun cancellingYoutubeSearchStopsBothCatalogues() = runBlocking {
        val started = CountDownLatch(2)
        val cancelled = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (!chain.call().isCanceled()) {
                started.countDown()
                val until = System.nanoTime() + 5_000_000_000L
                while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(5)
                if (chain.call().isCanceled()) cancelled.incrementAndGet()
            }
            throw IOException("cancelled")
        }.build()
        val catalog = Catalog(client, keys)
        val job = launch(Dispatchers.IO) { catalog.search("old search", Source.YT, Kind.TRACK) }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
        } finally {
            withTimeout(2_000) { job.cancelAndJoin() }
        }
        assertEquals(2, cancelled.get())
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

    @Test fun replacingQueryCancelsTheCallInFlight() = checkLookupCancellation {
        it.search("old search",Source.SC,Kind.TRACK)
    }

    @Test fun leavingPlaylistClosesAnUnfinishedRedirect() = checkLookupCancellation {
        it.playlist("https://on.soundcloud.com/test")
    }

    @Test fun playlistPaginationAcceptsProgressAndRejectsACycle() {
        val pages=PlaylistPages()
        val url="https://www.youtube.com/playlist"
        assertTrue(pages.advance(Page(url, byteArrayOf(1))))
        assertTrue(pages.advance(Page(url, byteArrayOf(2))))
        assertTrue(runCatching { pages.advance(Page(url, byteArrayOf(1))) }.exceptionOrNull() is IOException)
        assertTrue(pages.advance(Page(listOf("1","2","3"))))
        assertTrue(pages.advance(Page(listOf("3"))))
        assertFalse(pages.advance(null))
    }

    @Test fun playlistRetriesOnlyTheFailedReadAndOnlyOnce() = runBlocking {
        val requests=AtomicInteger()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            if (requests.incrementAndGet()!=2) throw java.net.SocketTimeoutException("temporary")
            response(chain.request(),"""{"tracks":[]}""")
        }.build()
        val downloader=PipeDownloader(http)
        val page=org.schabi.newpipe.extractor.downloader.Request("GET",
            "https://api-v2.soundcloud.com/playlists/123", emptyMap(),null,null,false)
        lookupIo {
            downloader.playlistData.set(mutableMapOf())
            try {
                assertEquals(200,downloader.execute(page).responseCode())
                assertEquals(2,requests.get())
                assertThrows(java.net.SocketTimeoutException::class.java) { downloader.execute(page) }
                assertEquals(4,requests.get())
            } finally { downloader.playlistData.remove() }
        }
    }

    @Test fun stoppingRecommendationsCancelsTheCurrentFetch() = checkLookupCancellation {
        it.relatedHybrid(Track("sc:123","Test","Artist","https://soundcloud.com/test/song"))
    }

    private fun checkLookupCancellation(lookup: suspend (Catalog) -> Unit) = runBlocking {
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
        val job=launch(Dispatchers.IO) { lookup(catalog) }
        assertTrue(entered.await(3,TimeUnit.SECONDS))
        withTimeout(2000) { job.cancelAndJoin() }
        assertTrue(cancelled.get())
    }

    @Test fun soundCloudArtistSearchUsesMetadataAndSuggestions() = runBlocking {
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            paths += "${req.url.encodedPath}?q=${req.url.queryParameter("q")}"
            val body = when {
                req.url.encodedPath == "/search/users" && req.url.queryParameter("q") == "2holis" -> """
                    {"collection":[
                      {"id":1539113384,"username":"2holis","full_name":"","verified":false,"followers_count":46,"track_count":0,"permalink_url":"https://soundcloud.com/2holis-1"},
                      {"id":472407597,"username":"Nor Cholis","full_name":"Nor Cholis","verified":false,"followers_count":508,"track_count":4,"permalink_url":"https://soundcloud.com/nor-cholis"}
                    ]}
                """.trimIndent()
                req.url.encodedPath == "/search/queries" -> """
                    {"collection":[{"query":"2hollis","output":"2hollis"}]}
                """.trimIndent()
                req.url.encodedPath == "/search/users" && req.url.queryParameter("q") == "2hollis" -> """
                    {"collection":[
                      {"id":256335704,"username":"2hollis","full_name":"","verified":true,"followers_count":183735,"track_count":102,"permalink_url":"https://soundcloud.com/2hollis"}
                    ]}
                """.trimIndent()
                else -> """{"collection":[]}"""
            }
            response(req, body)
        }.build()
        val hits = Catalog(client, keys).search("2holis", Source.SC, Kind.ARTIST)
        assertTrue(paths.any { it == "/search/queries?q=2holis" })
        assertEquals("2hollis", hits.first().name)
        assertTrue(hits.first().verified)
        assertEquals(183735L, hits.first().followers)
        assertEquals(102L, hits.first().trackCount)
        assertTrue(hits.none { it.trackCount == 0L })
    }

    @Test fun youtubeArtistSearchCombinesMusicArtistsAndChannels() = runBlocking {
        val channelId = "UC0123456789abcdefghijk"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            {"musicResponsiveListItemRenderer":{
              "navigationEndpoint":{"browseEndpoint":{"browseId":"$channelId"}},
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"2hollis"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
              ],
              "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/a.jpg","width":120,"height":120}]}}}
            }}
          ]}}
        ]}}}}]}}}"""
        val webPage = """{"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
          {"itemSectionRenderer":{"contents":[
            {"channelRenderer":{
              "channelId":"$channelId",
              "title":{"simpleText":"2hollis - Topic"},
              "navigationEndpoint":{"browseEndpoint":{"browseId":"$channelId"}},
              "subscriberCountText":{"simpleText":"550K subscribers"},
              "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/b.jpg","width":176,"height":176}]}
            }}
          ]}}
        ]}}}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.host == "www.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, webPage)
                req.url.host == "www.youtube.com" && "/results" in req.url.encodedPath ->
                    response(req, "var ytInitialData = $webPage;")
                else -> response(req, "{}")
            }
        }.build()
        val hits = Catalog(client, keys).search("2hollis", Source.YT, Kind.ARTIST)
        assertEquals(1, hits.size)
        assertEquals(channelId, hits.single().artistId)
        assertTrue(hits.single().musicArtist)
        assertEquals("2hollis", hits.single().name)
    }

    @Test fun openTopicArtistFallsBackToMusicSongsWhenChannelBrowseFails() = runBlocking {
        val channelId = "UC0123456789abcdefghijk"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song("aaaaaaaaaaa","1 more","9mice & Kai Angel","2:15")},
            ${song("bbbbbbbbbbb","Unrelated","Someone Else","3:00")}
          ]}}
        ]}}}}]}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host == "www.youtube.com") throw IOException("channel browse failed")
            when {
                "get_search_suggestions" in req.url.encodedPath -> response(req, "{}".repeat(300))
                req.url.encodedPath.endsWith("/search") -> response(req, musicPage)
                else -> throw IOException("Unexpected")
            }
        }.build()
        val hit = Hit(channelId, "Kai Angel - Topic", "", "", "https://www.youtube.com/channel/$channelId",
            Source.YT, Kind.ARTIST, musicArtist = true, artistId = channelId)
        val page = Catalog(client, keys).open(hit)
        assertEquals("Kai Angel", page.title)
        assertEquals(listOf("yt:aaaaaaaaaaa"), page.tracks.map { it.id })
        assertTrue(page.tracks.single().musicCatalog)
    }

    @Test fun youtubeStreamRequestSetsClientSpecificHeaders() {
        val vision = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=140").build()
        val visionOut = youtubeStreamRequest(vision)
        assertEquals(YoutubeParsingHelper.getVisionOsUserAgent(null), visionOut.header("User-Agent"))

        val web = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=WEB&itag=140").build()
        val webOut = youtubeStreamRequest(web)
        assertEquals("https://www.youtube.com", webOut.header("Origin"))
        assertEquals("https://www.youtube.com", webOut.header("Referer"))

        val remix = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&itag=251").build()
        val remixOut = youtubeStreamRequest(remix)
        assertEquals("https://music.youtube.com", remixOut.header("Origin"))
        assertEquals("https://music.youtube.com/", remixOut.header("Referer"))

        val vr = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140").build()
        val vrOut = youtubeStreamRequest(vr)
        assertEquals(ANDROID_VR_UA, vrOut.header("User-Agent"))

        val tv = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=TVHTML5&itag=251").build()
        val tvOut = youtubeStreamRequest(tv)
        assertEquals(SAMSUNG_TV_UA, tvOut.header("User-Agent"))
        assertEquals("https://www.youtube.com", tvOut.header("Origin"))
        assertEquals("https://www.youtube.com/", tvOut.header("Referer"))

        val sc = Request.Builder().url("https://cf-media.sndcdn.com/audio.mp3").header("User-Agent", "Regalia").build()
        val scOut = youtubeStreamRequest(sc)
        assertEquals("Regalia", scOut.header("User-Agent"))
        assertNull(scOut.header("Origin"))
    }

    @Test fun resolveYoutubeUsesHlsWhenNoProgressiveAudio() = runBlocking {
        val videoId = "dQw4w9WgXcQ"
        val playerJson = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$videoId","title":"Another High","author":"Snow Strippers","lengthSeconds":"139"},
             "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8"}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.encodedPath.endsWith("/player")) response(req, playerJson)
            else response(req, "{}")
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.hls)
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_variant/test.m3u8", address.url)
    }

    @Test fun resolveYoutubeFallsBackToAndroidVrWhenVisionOsFails() = runBlocking {
        val videoId = "dQw4w9WgXcQ"
        val vrJson = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$videoId","title":"Another High","author":"Snow Strippers","lengthSeconds":"139"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,"url":"https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val bodyText = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            if (req.url.encodedPath.endsWith("/player")) {
                if ("VISIONOS" in bodyText) return@addInterceptor response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                if ("ANDROID_VR" in bodyText) return@addInterceptor response(req, vrJson)
            }
            response(req, "{}")
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val address = Catalog(client, keys).resolve(track)
        assertFalse(address.hls)
        assertEquals("https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140", address.url)
    }

    @Test fun resolveYoutubeFallsBackToVerifiedSoundCloudTrackWhenYoutubeFails() = runBlocking {
        val videoId = "dQw4w9WgXcQ"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host.contains("youtube.com") -> throw IOException("YouTube unavailable")
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" -> response(req, """
                    {"collection":[
                      {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                       "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                       "user":{"username":"Snow Strippers","verified":true},
                       "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                    ]}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/777" -> response(req, """
                    {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                     "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                     "track_authorization":"auth-tok",
                     "user":{"username":"Snow Strippers","verified":true},
                     "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/media/777/stream/progressive" -> response(req, """
                    {"url":"https://cf-media.sndcdn.com/snow-strippers-another-high.mp3"}
                """.trimIndent())
                else -> throw IOException("Unexpected ${req.url}")
            }
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.alternate)
        assertEquals(track.id, address.id)
        assertEquals("https://cf-media.sndcdn.com/snow-strippers-another-high.mp3", address.url)
        assertEquals("sc:777", address.actual()?.id)
    }

    @Test fun youtubeAuthCookieHelpersFormatSapisidHash() {
        assertFalse(hasYoutubeAuthCookies("PREF=tz=Europe.Moscow"))
        val cookies = "SID=abc; SAPISID=xyz123; __Secure-3PAPISID=sec456"
        assertTrue(hasYoutubeAuthCookies(cookies))
        val hash = checkNotNull(sapisidHash(cookies, "https://www.youtube.com", 1700000000L))
        assertTrue(Regex("""^SAPISIDHASH 1700000000_[0-9a-f]{40}$""").matches(hash))
    }

    @Test fun youtubeStreamRequestHandlesIosAndMweb() {
        val ios = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=IOS&itag=140").build()
        assertEquals(IOS_UA, youtubeStreamRequest(ios).header("User-Agent"))

        val iosProducer = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=IOS_PRODUCER&itag=140").build()
        assertEquals(IOS_PRODUCER_UA, youtubeStreamRequest(iosProducer).header("User-Agent"))

        val mweb = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=MWEB&itag=140").build()
        val mwebOut = youtubeStreamRequest(mweb)
        assertEquals(MOBILE_UA, mwebOut.header("User-Agent"))
        assertEquals("https://m.youtube.com", mwebOut.header("Origin"))
        assertEquals("https://m.youtube.com/", mwebOut.header("Referer"))
    }

    @Test fun resolveYoutubeUsesWebViewFallbackWhenHttpClientsFail() = runBlocking {
        val videoId = "dQw4w9WgXcQ"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.encodedPath.endsWith("/player")) {
                response(req, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
            } else throw IOException("offline")
        }.build()
        val web = object : YoutubeWebResolver {
            override suspend fun resolve(videoId: String) = WebPlaybackResult(
                url = "https://rr3.googlevideo.com/videoplayback?mime=audio&pot=abc123",
                hls = false, visitorData = "vis1", poToken = "abc123"
            )
        }
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val address = Catalog(client, keys, webResolver = web).resolve(track)
        assertEquals("https://rr3.googlevideo.com/videoplayback?mime=audio&pot=abc123", address.url)
        assertFalse(address.hls)
    }

    @Test fun resolveYoutubeThrowsBotCheckExceptionWhenAllPathsBlocked() = runBlocking {
        val videoId = "dQw4w9WgXcQ"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.url.encodedPath.endsWith("/player")) {
                response(req, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
            } else if (req.url.host == "api-v2.soundcloud.com") {
                response(req, """{"collection":[]}""")
            } else throw IOException("blocked")
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val error = runCatching { Catalog(client, keys).resolve(track) }.exceptionOrNull()
        assertTrue("Expected YoutubeAccessException, got $error", error is YoutubeAccessException)
        assertTrue((error as YoutubeAccessException).botCheck)
    }

    @Test fun resolveYoutubeFallsBackToCleanUnverifiedReupload() = runBlocking {
        val origId = "orig1111111"
        val fanId = "fan22222222"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song(fanId,"Snow Strippers - Another High (Audio)","random uploader","2:20")}
          ]}}
        ]}}}}]}}}"""
        val fanPlayer = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$fanId","title":"Snow Strippers - Another High (Audio)","author":"random uploader","lengthSeconds":"140"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,"url":"https://rr5.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val bodyText = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                req.url.encodedPath.endsWith("/player") && origId in bodyText ->
                    response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                req.url.encodedPath.endsWith("/player") && fanId in bodyText && "ANDROID_VR" in bodyText ->
                    response(req, fanPlayer)
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.host == "api-v2.soundcloud.com" -> response(req, """{"collection":[]}""")
                else -> throw IOException("skip")
            }
        }.build()
        val track = Track("yt:$origId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$origId", duration = 139_000)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.alternate)
        assertEquals("https://rr5.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140", address.url)
        assertEquals("yt:$fanId", address.actual()?.id)
    }

    @Test fun deobfuscateManifestNReplacesPathSegment() {
        val raw = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/n/abc123/file/index.m3u8"
        val updated = deobfuscateManifestN(raw) { challenge ->
            assertEquals("abc123", challenge)
            "xyz789"
        }
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/n/xyz789/file/index.m3u8", updated)
        val noN = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8"
        assertEquals(noN, deobfuscateManifestN(noN) { "unused" })
    }

    @Test fun youtubeStreamRequestMatchesHlsWebPathSegments() {
        val seg = Request.Builder().url("https://rr2.googlevideo.com/videoplayback/id/1/c/WEB/sq/0/file/seg.ts").build()
        val out = youtubeStreamRequest(seg)
        assertEquals(SAFARI_UA, out.header("User-Agent"))
        assertEquals("https://www.youtube.com", out.header("Origin"))
        assertEquals("https://www.youtube.com/", out.header("Referer"))

        val segNoC = Request.Builder().url("https://rr4---sn-example.googlevideo.com/videoplayback/id/5b44e477a21274f8/itag/96/source/youtube/expire/1797791807/ei/abc").build()
        val outNoC = youtubeStreamRequest(segNoC)
        assertEquals(SAFARI_UA, outNoC.header("User-Agent"))
        assertEquals("https://www.youtube.com", outNoC.header("Origin"))
        assertEquals("https://www.youtube.com/", outNoC.header("Referer"))
    }

    @Test fun parseEjsSolverOutputExtractsNAndSigAndIgnoresErrors() {
        val ok = """{"type":"result","responses":[
            {"type":"result","data":{"n1":"nSolved1"}},
            {"type":"result","data":{"sig1":"sigSolved1"}}
        ]}"""
        val parsed = parseEjsSolverOutput(ok, listOf("n", "sig"))
        assertEquals(mapOf("n1" to "nSolved1"), parsed.n)
        assertEquals(mapOf("sig1" to "sigSolved1"), parsed.sig)

        val partialErr = """{"type":"result","responses":[
            {"type":"error","error":"boom"},
            {"type":"result","data":{"sig2":"sigSolved2"}}
        ]}"""
        val partial = parseEjsSolverOutput(partialErr, listOf("n", "sig"))
        assertTrue(partial.n.isEmpty())
        assertEquals(mapOf("sig2" to "sigSolved2"), partial.sig)

        assertTrue(parseEjsSolverOutput("""{"type":"error","error":"fatal"}""", listOf("n")).n.isEmpty())
    }

    @Test fun resolveYoutubeSolvesHlsNChallengeViaJsSolver() = runBlocking {
        val videoId = "W0Tkd6ISdPg"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val solver = object : YoutubeJsSolver {
            override fun solve(
                playerHash: String,
                playerJs: String,
                nChallenges: List<String>,
                sigChallenges: List<String>
            ): JsSolveResult {
                assertEquals("deadbeef", playerHash)
                assertTrue(playerJs.contains("signatureTimestamp:20456"))
                return JsSolveResult(n = nChallenges.associateWith { "SOLVED_$it" })
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.encodedPath == "/iframe_api" ->
                    response(req, """var p='/s/player/deadbeef/www-widgetapi.vflset/www-widgetapi.js';""")
                req.url.encodedPath.endsWith("/base.js") ->
                    response(req, "var x={signatureTimestamp:20456};")
                req.url.encodedPath.endsWith("/player") ->
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"Under Your Spell","author":"Snow Strippers","lengthSeconds":"200"},
                         "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/n/RAW_N/file/index.m3u8"}}
                    """.trimIndent())
                req.url.host == "manifest.googlevideo.com" ->
                    response(req, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"https://rr1.googlevideo.com/videoplayback/seg.ts\"\n")
                req.url.host == "rr1.googlevideo.com" ->
                    response(req, "audio")
                else -> response(req, "{}")
            }
        }.build()
        val track = Track("yt:$videoId", "Under Your Spell", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 200_000)
        val address = Catalog(client, keys, ytAuth = auth, jsSolver = solver).resolve(track)
        assertTrue(address.hls)
        assertEquals(
            "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/n/SOLVED_RAW_N/file/index.m3u8",
            address.url
        )
    }

    @Test fun resolveYoutubeSolvesSignatureCipherAndNViaJsSolver() = runBlocking {
        val videoId = "vL9_5m8PeQU"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val solver = object : YoutubeJsSolver {
            override fun solve(
                playerHash: String,
                playerJs: String,
                nChallenges: List<String>,
                sigChallenges: List<String>
            ): JsSolveResult = JsSolveResult(
                n = nChallenges.associateWith { "NSOLVED" },
                sig = sigChallenges.associateWith { "SIGSOLVED" }
            )
        }
        val encodedUrl = java.net.URLEncoder.encode(
            "https://rr1.googlevideo.com/videoplayback?itag=140&n=NRAW",
            "UTF-8"
        )
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.encodedPath == "/iframe_api" ->
                    response(req, """/s/player/cafebabe/""")
                req.url.encodedPath.endsWith("/base.js") ->
                    response(req, "var x={signatureTimestamp:20456};")
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/player") ->
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"Just A Hint","author":"Snow Strippers","lengthSeconds":"135"},
                         "streamingData":{"adaptiveFormats":[
                           {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,
                            "signatureCipher":"s=RAW_SIG&sp=sig&url=$encodedUrl"}
                         ]}}
                    """.trimIndent())
                req.url.encodedPath.endsWith("/player") ->
                    response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                else -> response(req, "{}")
            }
        }.build()
        val track = Track("yt:$videoId", "Just A Hint", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 135_000)
        val address = Catalog(client, keys, ytAuth = auth, jsSolver = solver).resolve(track)
        assertFalse(address.hls)
        assertTrue(address.url.contains("sig=SIGSOLVED"))
        assertTrue(address.url.contains("n=NSOLVED"))
    }

    @Test fun lazyFormatResolutionSkipsUnusedSolverWork() = runBlocking {
        val videoId = "lazyFmt1234"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val nCalls = mutableListOf<String>()
        val solver = object : YoutubeJsSolver {
            override fun solve(
                playerHash: String,
                playerJs: String,
                nChallenges: List<String>,
                sigChallenges: List<String>
            ): JsSolveResult {
                nCalls += nChallenges
                return JsSolveResult(
                    n = nChallenges.associateWith { "SOLVED_$it" },
                    sig = sigChallenges.associateWith { "SIG_$it" }
                )
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.encodedPath == "/iframe_api" -> response(req, "/s/player/deadbeef/")
                req.url.encodedPath.endsWith("/base.js") -> response(req, "var x={signatureTimestamp:20456};")
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/player") -> response(req, """
                    {"playabilityStatus":{"status":"OK"},
                     "videoDetails":{"videoId":"$videoId","title":"Track","author":"Artist","lengthSeconds":"180"},
                     "streamingData":{
                       "hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/n/HLS_N/file/index.m3u8",
                       "adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4","averageBitrate":128000,
                         "url":"https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&itag=140&n=AUDIO_N"}]
                     }}
                """.trimIndent())
                else -> response(req, "{}")
            }
        }.build()
        val track = Track("yt:$videoId", "Track", "Artist", "https://www.youtube.com/watch?v=$videoId", duration = 180_000)
        val address = Catalog(client, keys, ytAuth = auth, jsSolver = solver).resolve(track)
        assertFalse(address.hls)
        assertEquals(listOf("AUDIO_N"), nCalls)
        assertTrue(address.url.contains("n=SOLVED_AUDIO_N"))
    }

    @Test fun stickyClientReusedAndClearedOnFailedUrlWithoutDoubleInnertube() = runBlocking {
        val videoId = "sticky12345"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            if (req.url.encodedPath.endsWith("/player")) {
                when {
                    req.url.host == "music.youtube.com" -> {
                        calls += "WEB_REMIX"
                        response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                    }
                    "\"TVHTML5\"" in body -> {
                        calls += "TVHTML5"
                        response(req, """
                            {"playabilityStatus":{"status":"OK"},
                             "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                             "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
                               "url":"https://rr2.googlevideo.com/videoplayback?c=TVHTML5&itag=140"}]}}
                        """.trimIndent())
                    }
                    "\"WEB\"" in body -> {
                        calls += "WEB"
                        response(req, """
                            {"playabilityStatus":{"status":"OK"},
                             "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                             "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/file/index.m3u8"}}
                        """.trimIndent())
                    }
                    else -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
            } else if (req.url.host == "manifest.googlevideo.com") {
                response(req, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"https://rr1.googlevideo.com/videoplayback/seg.ts\"\n")
            } else if (req.url.host == "rr1.googlevideo.com") {
                response(req, "audio")
            } else response(req, "{}")
        }.build()
        val catalog = Catalog(client, keys, ytAuth = auth)
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)

        // First resolve picks TVHTML5 directly (ahead of WEB_REMIX).
        val first = catalog.resolve(track)
        assertTrue(first.url.contains("c=TVHTML5"))
        assertEquals(listOf("TVHTML5"), calls)

        // Second resolve goes straight to sticky TVHTML5 in 1 request.
        calls.clear()
        val second = catalog.resolve(track)
        assertTrue(second.url.contains("c=TVHTML5"))
        assertEquals(listOf("TVHTML5"), calls)

        // Recovery with failedUrl skips TVHTML5 and picks WEB HLS in one pass (no duplicate player loop).
        calls.clear()
        val recovered = catalog.resolve(track, forceAlternate = true, failedUrl = first.url)
        assertTrue(recovered.hls)
        assertFalse("TVHTML5" in calls)
        assertEquals(1, calls.count { it == "WEB" })
    }

    @Test fun webRemix403ProbeIsRejectedWithoutSettingStickyClient() = runBlocking {
        val videoId = "remix403tst"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val playerCalls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                req.url.host == "rr2.googlevideo.com" && req.url.queryParameter("c") == "WEB_REMIX" -> {
                    assertEquals("https://music.youtube.com", req.header("Origin"))
                    assertEquals("bytes=0-0", req.header("Range"))
                    Response.Builder().request(req).code(403).message("Forbidden")
                        .protocol(Protocol.HTTP_1_1).body("".toResponseBody()).build()
                }
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/player") -> {
                    playerCalls += "WEB_REMIX"
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                         "streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm",
                           "url":"https://rr2.googlevideo.com/videoplayback?c=WEB_REMIX&itag=251"}]}}
                    """.trimIndent())
                }
                req.url.encodedPath.endsWith("/player") && "\"TVHTML5\"" in body -> {
                    playerCalls += "TVHTML5"
                    response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                req.url.encodedPath.endsWith("/player") -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                req.url.host == "api-v2.soundcloud.com" -> response(req, """{"collection":[]}""")
                else -> response(req, "{}")
            }
        }.build()
        val web = object : YoutubeWebResolver {
            override suspend fun resolve(videoId: String) = WebPlaybackResult(
                url = "https://rr3.googlevideo.com/videoplayback?mime=audio&pot=tok",
                hls = false, visitorData = "vis", poToken = "tok"
            )
        }
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)
        val catalog = Catalog(client, keys, ytAuth = auth, webResolver = web)
        val address = catalog.resolve(track)
        assertEquals("https://rr3.googlevideo.com/videoplayback?mime=audio&pot=tok", address.url)
        assertTrue("WEB_REMIX" in playerCalls)
        assertTrue(playerCalls.indexOf("TVHTML5") < playerCalls.indexOf("WEB_REMIX"))
    }

    @Test fun failedUrlsSkipsAllPreviouslyFailedClients() = runBlocking {
        val videoId = "multiSkip12"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            if (req.url.encodedPath.endsWith("/player")) {
                when {
                    "\"TVHTML5\"" in body -> { calls += "TVHTML5"; response(req, """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm","url":"https://rr1.googlevideo.com/videoplayback?c=TVHTML5&itag=251"}]}}""") }
                    "\"WEB\"" in body -> { calls += "WEB"; response(req, """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},"streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/file/index.m3u8"}}""") }
                    "\"MWEB\"" in body -> { calls += "MWEB"; response(req, """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},"streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4","url":"https://rr2.googlevideo.com/videoplayback?c=MWEB&itag=140"}]}}""") }
                    "\"IOS_PRODUCER\"" in body -> { calls += "IOS_PRODUCER"; response(req, """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},"streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4","url":"https://rr3.googlevideo.com/videoplayback?c=IOS_PRODUCER&itag=140"}]}}""") }
                    else -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
            } else response(req, "{}")
        }.build()
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)
        val address = Catalog(client, keys, ytAuth = auth).resolve(
            track,
            forceAlternate = true,
            failedUrl = "https://rr2.googlevideo.com/videoplayback?c=MWEB&itag=140",
            failedUrls = listOf(
                "https://rr1.googlevideo.com/videoplayback?c=TVHTML5&itag=251",
                "https://rr2.googlevideo.com/videoplayback?c=WEB&itag=140",
                "https://rr2.googlevideo.com/videoplayback?c=MWEB&itag=140"
            )
        )
        assertTrue(address.url.contains("c=IOS_PRODUCER"))
        assertFalse("TVHTML5" in calls)
        assertFalse("WEB" in calls)
        assertFalse("MWEB" in calls)
    }

    @Test fun cancellingYoutubeResolveStopsBeforeNextClient() = runBlocking {
        val entered = CountDownLatch(1)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.encodedPath.endsWith("/player")) {
                requests.incrementAndGet()
                entered.countDown()
                val until = System.nanoTime() + 5_000_000_000L
                while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(5)
                throw IOException("cancelled")
            }
            response(chain.request(), "{}")
        }.build()
        val track = Track("yt:cancel12345", "T", "A", "https://www.youtube.com/watch?v=cancel12345")
        val job = launch(Dispatchers.IO) { Catalog(client, keys).resolve(track) }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        assertEquals(1, requests.get())
    }

    @Test fun failedYoutubeTrackRacesSoundCloudImmediately() = runBlocking {
        val videoId = "scRace12345"
        val scStarted = java.util.concurrent.atomic.AtomicLong()
        val ytFailed = java.util.concurrent.atomic.AtomicLong()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host.contains("youtube.com") -> {
                    if (req.url.encodedPath.endsWith("/search")) {
                        val until = System.nanoTime() + 2_500_000_000L
                        while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(10)
                        throw IOException("yt slow")
                    }
                    if (req.url.encodedPath.endsWith("/player")) {
                        ytFailed.compareAndSet(0L, System.nanoTime())
                    }
                    throw IOException("yt blocked")
                }
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" -> {
                    scStarted.compareAndSet(0L, System.nanoTime())
                    response(req, """{"collection":[
                        {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                         "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                         "user":{"username":"Snow Strippers","verified":true},
                         "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                    ]}""")
                }
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/777" -> response(req, """
                    {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                     "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                     "track_authorization":"auth",
                     "user":{"username":"Snow Strippers","verified":true},
                     "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                """)
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/media/777/stream/progressive" ->
                    response(req, """{"url":"https://cf-media.sndcdn.com/song.mp3"}""")
                else -> response(req, "{}")
            }
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val t0 = System.nanoTime()
        val address = Catalog(client, keys).resolve(track)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue(address.alternate)
        assertEquals("sc:777", address.actual()?.id)
        assertTrue("Expected parallel SC fallback (<1000ms), took ${elapsedMs}ms", elapsedMs < 1_000L)
    }

    @Test fun youtubeSearchBoundsWaitAfterEarlyPageArrives() = runBlocking {
        val page = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[${song("22222222222","Human After All","2hollis","3:37")}]}}
        ]}}}}]}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, page)
                else -> {
                    val until = System.nanoTime() + 9_000_000_000L
                    while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(10)
                    throw IOException("hung video search")
                }
            }
        }.build()
        val t0 = System.nanoTime()
        val hits = Catalog(client, keys).search("2hollis Human After All", Source.YT, Kind.TRACK)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals("yt:22222222222", hits.single().track?.id)
        assertTrue("Expected bounded merge wait (<5000ms), took ${elapsedMs}ms", elapsedMs < 5_000L)
    }

    @Test fun webSafariHlsSegment403FallsBackToNextClient() = runBlocking {
        val videoId = "hls403seg01"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                req.url.encodedPath.endsWith("/player") && "\"TVHTML5\"" in body -> {
                    calls += "TVHTML5"
                    response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                req.url.encodedPath.endsWith("/player") && "\"WEB\"" in body -> {
                    calls += "WEB"
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                         "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8"}}
                    """.trimIndent())
                }
                req.url.encodedPath.endsWith("/player") && "\"MWEB\"" in body -> {
                    calls += "MWEB"
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                         "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
                           "url":"https://rr2.googlevideo.com/videoplayback?c=MWEB&itag=140"}]}}
                    """.trimIndent())
                }
                req.url.host == "manifest.googlevideo.com" && "hls_variant" in req.url.encodedPath -> {
                    response(req, "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,URI=\"https://manifest.googlevideo.com/api/manifest/hls_playlist/expire/1/file/audio.m3u8\"\n")
                }
                req.url.host == "manifest.googlevideo.com" && "hls_playlist" in req.url.encodedPath -> {
                    response(req, "#EXTM3U\n#EXTINF:5.0,\nhttps://rr1.googlevideo.com/videoplayback/id/1/sq/0/file/seg.ts\n")
                }
                req.url.host == "rr1.googlevideo.com" -> {
                    Response.Builder().request(req).code(403).message("Forbidden")
                        .protocol(Protocol.HTTP_1_1).body("".toResponseBody()).build()
                }
                req.url.host == "rr2.googlevideo.com" -> {
                    response(req, "audio")
                }
                else -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
            }
        }.build()
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)
        val address = Catalog(client, keys, ytAuth = auth).resolve(track)
        assertEquals("MWEB_AUTH", address.client)
        assertTrue(address.url.contains("c=MWEB"))
        assertEquals(listOf("TVHTML5", "WEB", "MWEB"), calls)
    }

    @Test fun failedWebSafariHlsUrlAndClientSkipsWebSafariOnRecovery() = runBlocking {
        val videoId = "hlsSkip0001"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                req.url.encodedPath.endsWith("/player") && "\"TVHTML5\"" in body -> {
                    calls += "TVHTML5"
                    response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                req.url.encodedPath.endsWith("/player") && "\"WEB\"" in body -> {
                    calls += "WEB"
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                         "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8"}}
                    """.trimIndent())
                }
                req.url.encodedPath.endsWith("/player") && "\"IOS_PRODUCER\"" in body -> {
                    calls += "IOS_PRODUCER"
                    response(req, """
                        {"playabilityStatus":{"status":"OK"},
                         "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                         "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
                           "url":"https://rr3.googlevideo.com/videoplayback?c=IOS_PRODUCER&itag=140"}]}}
                    """.trimIndent())
                }
                req.url.host == "rr3.googlevideo.com" -> response(req, "audio")
                else -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
            }
        }.build()
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)
        val catalog = Catalog(client, keys, ytAuth = auth)

        val viaUrl = catalog.resolve(
            track,
            forceAlternate = true,
            failedUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/1/file/index.m3u8"
        )
        assertFalse("WEB" in calls)
        assertEquals("IOS_PRODUCER", viaUrl.client)

        calls.clear()
        val viaClient = catalog.resolve(
            track,
            forceAlternate = true,
            failedClients = listOf("WEB_SAFARI_AUTH")
        )
        assertFalse("WEB" in calls)
        assertEquals("IOS_PRODUCER", viaClient.client)
    }

    @Test fun failedWebviewClientSkipsWebviewAndFallsBackToAlternate() = runBlocking {
        val videoId = "skipWebVw01"
        val webCalls = AtomicInteger()
        val web = object : YoutubeWebResolver {
            override suspend fun resolve(videoId: String): WebPlaybackResult {
                webCalls.incrementAndGet()
                return WebPlaybackResult(url = "https://rr3.googlevideo.com/videoplayback?mime=audio", hls = false)
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host.contains("youtube.com") -> throw IOException("yt unavailable")
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" -> response(req, """
                    {"collection":[
                      {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                       "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                       "user":{"username":"Snow Strippers","verified":true},
                       "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                    ]}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/777" -> response(req, """
                    {"id":777,"title":"Another High","duration":139000,"full_duration":139000,
                     "permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                     "track_authorization":"auth-tok",
                     "user":{"username":"Snow Strippers","verified":true},
                     "media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/777/stream/progressive","duration":139000,"snipped":false,"format":{"protocol":"progressive"}}]}}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/media/777/stream/progressive" ->
                    response(req, """{"url":"https://cf-media.sndcdn.com/snow-strippers-another-high.mp3"}""")
                else -> throw IOException("Unexpected ${req.url}")
            }
        }.build()
        val track = Track("yt:$videoId", "Another High", "Snow Strippers", "https://www.youtube.com/watch?v=$videoId", duration = 139_000)
        val address = Catalog(client, keys, webResolver = web).resolve(
            track, forceAlternate = true, failedClients = listOf("WEBVIEW")
        )
        assertEquals(0, webCalls.get())
        assertTrue(address.alternate)
        assertEquals("sc:777", address.actual()?.id)
    }

    @Test fun blockedSoundCloudTrackFallsBackToVerifiedYoutubeAlternate() = runBlocking {
        val ytId = "altYt123456"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song(ytId, "Another High", "Snow Strippers", "2:19")}
          ]}}
        ]}}}}]}}}"""
        val ytPlayer = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$ytId","title":"Another High","author":"Snow Strippers","lengthSeconds":"139"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,
                "url":"https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/901" -> response(req, """
                    {"id":901,"title":"Another High","duration":139000,"full_duration":139000,
                     "policy":"BLOCK","permalink_url":"https://soundcloud.com/snow-strippers/another-high",
                     "user":{"username":"Snow Strippers","verified":true},
                     "media":{"transcodings":[]}}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" ->
                    response(req, """{"collection":[]}""")
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.encodedPath.endsWith("/player") -> {
                    val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    if ("ANDROID_VR" in body) response(req, ytPlayer)
                    else response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                else -> throw IOException("skip ${req.url}")
            }
        }.build()
        val track = Track("sc:901", "Another High", "Snow Strippers", "https://soundcloud.com/snow-strippers/another-high", duration = 139_000)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.alternate)
        assertEquals("sc:901", address.id)
        assertEquals("yt:$ytId", address.actual()?.id)
        assertEquals("https://rr2.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140", address.url)
    }

    @Test fun soundCloudTrackWithoutPublicTranscodingsFallsBackToAlternate() = runBlocking {
        val ytId = "altYt987654"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song(ytId, "Under Your Spell", "Snow Strippers", "3:20")}
          ]}}
        ]}}}}]}}}"""
        val ytPlayer = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$ytId","title":"Under Your Spell","author":"Snow Strippers","lengthSeconds":"200"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,
                "url":"https://rr3.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/902" -> response(req, """
                    {"id":902,"title":"Under Your Spell","duration":200000,"full_duration":200000,
                     "policy":"ALLOW","permalink_url":"https://soundcloud.com/snow-strippers/under-your-spell",
                     "user":{"username":"Snow Strippers","verified":true},
                     "media":{"transcodings":[]}}
                """.trimIndent())
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" ->
                    response(req, """{"collection":[]}""")
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.encodedPath.endsWith("/player") -> {
                    val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    if ("ANDROID_VR" in body) response(req, ytPlayer)
                    else response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                else -> throw IOException("skip ${req.url}")
            }
        }.build()
        val track = Track("sc:902", "Under Your Spell", "Snow Strippers", "https://soundcloud.com/snow-strippers/under-your-spell", duration = 200_000)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.alternate)
        assertEquals("sc:902", address.id)
        assertEquals("yt:$ytId", address.actual()?.id)
        assertEquals("https://rr3.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140", address.url)
    }

    @Test fun soundCloudTracksTimeoutFallsBackToAlternate() = runBlocking {
        val ytId = "timeoutYt12"
        val scCalls = AtomicInteger()
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song(ytId, "Under Your Spell", "Snow Strippers", "3:20")}
          ]}}
        ]}}}}]}}}"""
        val ytPlayer = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$ytId","title":"Under Your Spell","author":"Snow Strippers","lengthSeconds":"200"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,
                "url":"https://rr3.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/tracks/903" -> {
                    scCalls.incrementAndGet()
                    throw java.net.SocketTimeoutException("timeout")
                }
                req.url.host == "api-v2.soundcloud.com" && req.url.encodedPath == "/search/tracks" ->
                    response(req, """{"collection":[]}""")
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.encodedPath.endsWith("/player") -> {
                    val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    if ("ANDROID_VR" in body) response(req, ytPlayer)
                    else response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                else -> throw IOException("skip ${req.url}")
            }
        }.build()
        val track = Track("sc:903", "Under Your Spell", "Snow Strippers", "https://soundcloud.com/snow-strippers/under-your-spell", duration = 200_000)
        val address = Catalog(client, keys).resolve(track)
        assertEquals(2, scCalls.get())
        assertTrue(address.alternate)
        assertEquals("yt:$ytId", address.actual()?.id)
    }

    @Test fun soundCloudPreviewResolvesCleanUnverifiedYoutubeUpload() = runBlocking {
        val ytId = "fanYt123456"
        val musicPage = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            ${song(ytId, "Snow Strippers - Another High (prod. x)", "Random Uploader", "2:19")}
          ]}}
        ]}}}}]}}}"""
        val ytPlayer = """
            {"playabilityStatus":{"status":"OK"},
             "videoDetails":{"videoId":"$ytId","title":"Snow Strippers - Another High (prod. x)","author":"Random Uploader","lengthSeconds":"139"},
             "streamingData":{"adaptiveFormats":[
               {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","averageBitrate":128000,
                "url":"https://rr3.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140"}
             ]}}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "api-v2.soundcloud.com" -> response(req, """{"collection":[]}""")
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    response(req, "{}".repeat(300))
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    response(req, musicPage)
                req.url.encodedPath.endsWith("/player") -> {
                    val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
                    if ("ANDROID_VR" in body) response(req, ytPlayer)
                    else response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
                }
                else -> throw IOException("skip")
            }
        }.build()
        val track = Track("sc:904", "Another High", "Snow Strippers", "https://soundcloud.com/snow-strippers/another-high", duration = 139_000, preview = true)
        val address = Catalog(client, keys).resolve(track)
        assertTrue(address.alternate)
        assertEquals("yt:$ytId", address.actual()?.id)
    }

    @Test fun unsolvedNStreamIsDeferredWhenAnotherClientSolves() = runBlocking {
        val videoId = "unsolvedN01"
        val auth = object : YoutubeAuth {
            override val cookies = "SAPISID=test123"
            override val signedIn = true
            override fun save(cookieHeader: String) = Unit
            override fun clear() = Unit
        }
        val solver = object : YoutubeJsSolver {
            override fun solve(
                playerHash: String,
                playerJs: String,
                nChallenges: List<String>,
                sigChallenges: List<String>
            ): JsSolveResult = JsSolveResult()
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = req.body?.let { b -> okio.Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            when {
                req.url.encodedPath == "/iframe_api" -> response(req, "/s/player/deadbeef/")
                req.url.encodedPath.endsWith("/base.js") -> response(req, "var x={signatureTimestamp:20456};")
                req.url.encodedPath.endsWith("/player") && "\"TVHTML5\"" in body -> response(req, """
                    {"playabilityStatus":{"status":"OK"},
                     "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                     "streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm",
                       "url":"https://rr1.googlevideo.com/videoplayback?c=TVHTML5&itag=251&n=STILL_BAD"}]}}
                """.trimIndent())
                req.url.encodedPath.endsWith("/player") && "\"IOS_PRODUCER\"" in body -> response(req, """
                    {"playabilityStatus":{"status":"OK"},
                     "videoDetails":{"videoId":"$videoId","title":"T","author":"A","lengthSeconds":"100"},
                     "streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4",
                       "url":"https://rr2.googlevideo.com/videoplayback?c=IOS_PRODUCER&itag=140"}]}}
                """.trimIndent())
                req.url.host == "rr1.googlevideo.com" -> response(req, "a")
                req.url.host == "rr2.googlevideo.com" -> response(req, "a")
                else -> response(req, """{"playabilityStatus":{"status":"UNPLAYABLE"}}""")
            }
        }.build()
        val track = Track("yt:$videoId", "T", "A", "https://www.youtube.com/watch?v=$videoId", duration = 100_000)
        val address = Catalog(client, keys, ytAuth = auth, jsSolver = solver).resolve(track)
        assertEquals("IOS_PRODUCER", address.client)
        assertTrue(address.url.contains("c=IOS_PRODUCER"))
    }
}
