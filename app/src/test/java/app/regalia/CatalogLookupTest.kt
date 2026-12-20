package app.regalia

import app.regalia.data.*
import app.regalia.domain.*
import app.regalia.playback.ANDROID_VR_UA
import app.regalia.playback.IOS_UA
import app.regalia.playback.MOBILE_UA
import app.regalia.playback.SAFARI_UA
import app.regalia.playback.youtubeStreamRequest
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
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

        val vr = Request.Builder().url("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140").build()
        val vrOut = youtubeStreamRequest(vr)
        assertEquals(ANDROID_VR_UA, vrOut.header("User-Agent"))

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

        val segNoC = Request.Builder().url("https://rr4---sn-u15hn5-5n.googlevideo.com/videoplayback/id/5b44e477a21274f8/itag/96/source/youtube/expire/1797791807/ei/abc").build()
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
}
