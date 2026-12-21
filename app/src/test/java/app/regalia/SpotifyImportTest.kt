package app.regalia

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.LibraryStore
import app.regalia.data.MusicDb
import app.regalia.data.SpotifyAuth
import app.regalia.data.SpotifyClient
import app.regalia.data.SpotifyImportManager
import app.regalia.data.SpotifyMatchCache
import app.regalia.data.SpotifyMatcher
import app.regalia.data.SpotifyTokenRefresher
import app.regalia.data.SpotifyWebSession
import app.regalia.data.hasSpotifyAuthCookies
import app.regalia.domain.Backup
import app.regalia.domain.ImportPhase
import app.regalia.domain.ImportPriority
import app.regalia.domain.ImportTarget
import app.regalia.domain.Source
import app.regalia.domain.SpotifyTrackItem
import app.regalia.domain.Track
import app.regalia.domain.cleanSpotifyTitle
import app.regalia.domain.isSpotifyShortLink
import app.regalia.domain.matchSpotifyTrack
import app.regalia.domain.parseSpotifyPlaylistId
import app.regalia.domain.spotifyMixId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpotifyImportTest {

    private class FakeSpotifyAuth(
        override var accessToken: String = "tok_initial_12345678901234567890",
        override var expiresAtMs: Long = System.currentTimeMillis() + 3_600_000L,
        override var cookies: String = "sp_dc=secret_cookie"
    ) : SpotifyAuth {
        override var clientToken: String = "client_tok"
        override var appPlatform: String = "WebPlayer"
        override var displayName: String = "Test User"
        override var userId: String = "user1"
        override val signedIn: Boolean get() = hasSpotifyAuthCookies(cookies) || accessToken.isNotBlank()
        override fun saveSession(session: SpotifyWebSession) {
            if (session.accessToken.isNotBlank()) {
                accessToken = session.accessToken
                expiresAtMs = session.expiresAtMs
            }
            if (session.clientToken.isNotBlank()) clientToken = session.clientToken
            if (session.appPlatform.isNotBlank()) appPlatform = session.appPlatform
            if (session.cookies.isNotBlank()) cookies = session.cookies
        }
        override fun saveProfile(displayName: String, userId: String) {
            this.displayName = displayName
            this.userId = userId
        }
        override fun clear() {
            accessToken = ""
            cookies = ""
            displayName = ""
            userId = ""
        }
    }

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun htmlResponse(request: okhttp3.Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("text/html".toMediaType()))
            .build()

    @Test fun parsesUrlsAndValidatesMixIdForBackup() {
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", parseSpotifyPlaylistId("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=abc"))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", parseSpotifyPlaylistId("https://open.spotify.com/intl-ru/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", parseSpotifyPlaylistId("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertNull(parseSpotifyPlaylistId("https://open.spotify.com/track/37i9dQZF1DXcBWIGoYBM5M"))
        assertNull(parseSpotifyPlaylistId("https://soundcloud.com/user/sets/mix"))
        assertTrue(isSpotifyShortLink("https://spotify.link/abc123"))
        assertFalse(isSpotifyShortLink("https://soundcloud.com/user/sets/mix"))

        val mixId = spotifyMixId("37i9dQZF1DXcBWIGoYBM5M")
        assertTrue(mixId.matches(Regex("[a-zA-Z0-9-]{1,80}")))
        val backup = Backup(tracks = emptyList(), playlists = listOf(app.regalia.domain.Mix(mixId, "Hits", emptyList())))
        backup.checked()
    }

    @Test fun checksCookiesAndCleansReleaseSuffixes() {
        assertTrue(hasSpotifyAuthCookies("foo=1; sp_dc=abc123; bar=2"))
        assertFalse(hasSpotifyAuthCookies("foo=1; bar=2"))
        assertFalse(hasSpotifyAuthCookies("sp_dc="))

        assertEquals("Heroes", cleanSpotifyTitle("Heroes - 2017 Remaster"))
        assertEquals("Creep", cleanSpotifyTitle("Creep (Remastered 2009)"))
        assertEquals("Numb", cleanSpotifyTitle("Numb (Deluxe Edition)"))
        assertEquals("Halo (Live)", cleanSpotifyTitle("Halo (Live)"))
        assertEquals("Halo (Remix)", cleanSpotifyTitle("Halo (Remix)"))
        assertEquals("Halo (Acoustic)", cleanSpotifyTitle("Halo (Acoustic)"))
    }

    @Test fun balancedMatcherAcceptsCleanFallbackAndRejectsWrongVersions() {
        val item = SpotifyTrackItem(
            spotifyId = "spTrack123456",
            title = "Midnight City - Remastered 2021",
            artist = "M83",
            allArtists = listOf("M83"),
            durationMs = 243_000L,
            isrc = "FR9W11100452"
        )
        val topic = Track(
            id = "yt:topic12345",
            title = "Midnight City",
            artist = "M83 - Topic",
            url = "https://www.youtube.com/watch?v=topic12345",
            duration = 243_500L,
            musicCatalog = true
        )
        val unverifiedClean = Track(
            id = "yt:clean12345",
            title = "M83 - Midnight City",
            artist = "SomeUploader",
            url = "https://www.youtube.com/watch?v=clean12345",
            duration = 250_000L
        )
        val wrongVersions = listOf(
            unverifiedClean.copy(id = "yt:remix12345", title = "M83 - Midnight City (Remix)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:cover12345", title = "M83 - Midnight City (Cover)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:karaoke123", title = "M83 - Midnight City (Karaoke)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:instrum123", title = "M83 - Midnight City (Instrumental)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:slowed1234", title = "M83 - Midnight City (Slowed + Reverb)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:spedup1234", title = "M83 - Midnight City (Sped Up)", duration = 243_000L),
            unverifiedClean.copy(id = "yt:preview123", title = "M83 - Midnight City", preview = true, duration = 243_000L),
            unverifiedClean.copy(id = "yt:badisrc123", title = "M83 - Midnight City", isrc = "OTHERISRC99", duration = 243_000L)
        )

        assertEquals(topic, matchSpotifyTrack(item, wrongVersions + unverifiedClean + topic))
        assertEquals(unverifiedClean, matchSpotifyTrack(item, wrongVersions + unverifiedClean))
        assertNull(matchSpotifyTrack(item, wrongVersions))
    }

    private val noRefresh = object : SpotifyTokenRefresher {
        override suspend fun refresh(anonymous: Boolean): SpotifyWebSession? = null
    }

    @Test fun cyclicSpotifyPagesFailBeforeRequestingTheSamePageAgain() = runBlocking {
        val auth=FakeSpotifyAuth().apply { clientToken="" }
        val calls=AtomicInteger()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() > 2) throw java.io.IOException("Test guard")
            val req=chain.request()
            jsonResponse(req,200,"""{"items":[],"next":"${req.url}"}""")
        }.build()
        val failure=runCatching { SpotifyClient(http,auth,noRefresh).likedTracks() }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertEquals(1,calls.get())
    }

    @Test fun cancellingSpotifyImportReleasesTheHttpCall() = runBlocking {
        val auth=FakeSpotifyAuth().apply { clientToken="" }
        val started=java.util.concurrent.CountDownLatch(1)
        val cancelled=java.util.concurrent.atomic.AtomicBoolean()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            val end=System.nanoTime()+2_000_000_000L
            while(!chain.call().isCanceled() && System.nanoTime()<end) Thread.sleep(5)
            cancelled.set(chain.call().isCanceled())
            throw java.io.IOException("stopped")
        }.build()
        val job=launch(Dispatchers.IO) { SpotifyClient(http,auth,noRefresh).likedTracks() }
        assertTrue(started.await(5,java.util.concurrent.TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue("The network call outlived its import",cancelled.get())
    }

    @Test fun cancelledJobCannotOverwriteOrDetachTheNextImport() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),MusicDb::class.java).build()
        val auth=FakeSpotifyAuth().apply { clientToken="" }
        val entered=Array(2) { java.util.concurrent.CountDownLatch(1) }
        val release=Array(2) { java.util.concurrent.CountDownLatch(1) }
        val calls=AtomicInteger()
        val http=OkHttpClient.Builder().addInterceptor { chain ->
            val index=calls.getAndIncrement()
            entered[index].countDown()
            release[index].await(5,java.util.concurrent.TimeUnit.SECONDS)
            jsonResponse(chain.request(),200,"""{"items":[],"next":null}""")
        }.build()
        val dir=Files.createTempDirectory("regalia-cancel").toFile()
        val manager=SpotifyImportManager.forTest(SpotifyClient(http,auth,noRefresh),
            SpotifyMatcher.forTest { _,_-> emptyList() },LibraryStore(db),SpotifyMatchCache(File(dir,"matches.json")),auth)
        try {
            fun start(name:String) = manager.startAccountImport(listOf(ImportTarget("likes",name,true)),ImportPriority.SC_ONLY)
            start("first")
            assertTrue(entered[0].await(5,java.util.concurrent.TimeUnit.SECONDS))
            manager.stop()
            assertEquals(ImportPhase.CANCELLED,manager.state.value.phase)
            start("second")
            assertTrue(entered[1].await(5,java.util.concurrent.TimeUnit.SECONDS))
            release[0].countDown()
            withTimeout(5_000) { while(http.dispatcher.runningCallsCount()>1) kotlinx.coroutines.delay(10) }
            assertEquals(ImportPhase.FETCHING,manager.state.value.phase)
            assertEquals("second",manager.state.value.currentLabel)
            manager.stop()
            assertEquals(ImportPhase.CANCELLED,manager.state.value.phase)
        } finally {
            manager.stop()
            release.forEach { it.countDown() }
            db.close()
            dir.deleteRecursively()
        }
    }

    @Test fun clientPaginatesSkipsNonTracksRetries401AndParsesEmbed() = runBlocking {
        val refreshCount = AtomicInteger(0)
        val auth = FakeSpotifyAuth(accessToken = "expired_token_1234567890123456789")
        val refresher = object : SpotifyTokenRefresher {
            override suspend fun refresh(anonymous: Boolean): SpotifyWebSession {
                refreshCount.incrementAndGet()
                return SpotifyWebSession(
                    accessToken = "fresh_token_12345678901234567890",
                    expiresAtMs = System.currentTimeMillis() + 3_600_000L
                )
            }
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            if (req.header("Authorization") == "Bearer expired_token_1234567890123456789") {
                return@addInterceptor jsonResponse(req, 401, """{"error":"expired"}""")
            }
            when {
                url.startsWith("https://api.spotify.com/v1/me/playlists") && "offset=50" !in url ->
                    jsonResponse(req, 200, """
                        {"items":[{"id":"pl1234567890","name":"One","owner":{"display_name":"Alice"},"tracks":{"total":2}}],
                         "next":"https://api.spotify.com/v1/me/playlists?limit=50&offset=50"}
                    """.trimIndent())
                url.startsWith("https://api.spotify.com/v1/me/playlists") ->
                    jsonResponse(req, 200, """
                        {"items":[{"id":"pl2234567890","name":"Two","owner":{"display_name":"Bob"},"tracks":{"total":5}}],
                         "next":null}
                    """.trimIndent())
                url == "https://api.spotify.com/v1/me" ->
                    jsonResponse(req, 200, """{"id":"u1","display_name":"Alice"}""")
                url == "https://api.spotify.com/v1/me/tracks?limit=1" ->
                    jsonResponse(req, 200, """{"total":3,"items":[]}""")
                url.startsWith("https://api.spotify.com/v1/me/tracks") ->
                    jsonResponse(req, 200, """
                        {"items":[
                            {"added_at":"2026-01-02T00:00:00Z","is_local":false,"track":{"id":"t1","type":"track","name":"First","duration_ms":200000,"artists":[{"name":"Art1"}],"album":{"name":"Alb1"}}},
                            {"added_at":"2026-01-01T00:00:00Z","is_local":true,"track":{"id":"loc","type":"track","name":"Local","duration_ms":180000,"artists":[{"name":"Art"}]}},
                            {"added_at":"2026-01-01T00:00:00Z","is_local":false,"track":{"id":"ep1","type":"episode","name":"Podcast","duration_ms":1800000,"artists":[{"name":"Host"}]}}
                        ],"next":null}
                    """.trimIndent())
                url == "https://api.spotify.com/v1/playlists/pub1234567890" ->
                    jsonResponse(req, 403, """{"error":"forbidden"}""")
                url == "https://open.spotify.com/embed/playlist/pub1234567890" ->
                    htmlResponse(req, """
                        <html><script id="__NEXT_DATA__" type="application/json">
                        {"props":{"pageProps":{"state":{"data":{"entity":{"name":"Public Mix","trackList":[
                            {"uri":"spotify:track:embedTrack01","title":"Song A","subtitle":"Artist A, Artist B","duration":190000},
                            {"uri":"spotify:episode:ep01","title":"Pod","subtitle":"Host","duration":500000}
                        ]}}}}}}
                        </script></html>
                    """.trimIndent())
                else -> jsonResponse(req, 404, "{}")
            }
        }.build()

        val client = SpotifyClient(http, auth, refresher)
        val (profile, items) = client.libraryOverview()
        assertEquals(1, refreshCount.get())
        assertEquals("Alice", profile.displayName)
        assertEquals(3, items.size)
        assertTrue(items.first().isLiked)
        assertEquals(3, items.first().trackCount)

        val liked = client.likedTracks()
        assertEquals(1, liked.tracks.size)
        assertEquals(2, liked.skippedCount)
        assertEquals("t1", liked.tracks.first().spotifyId)

        val pub = client.playlistTracks("pub1234567890", publicFallback = true)
        assertEquals("Public Mix", pub.title)
        assertEquals(1, pub.tracks.size)
        assertEquals(1, pub.skippedCount)
        assertEquals("embedTrack01", pub.tracks.first().spotifyId)
    }

    @Test fun pathfinderGraphQlLoadsOverviewLikesAndPlaylistsWhenRestIsRateLimited() = runBlocking {
        val auth = FakeSpotifyAuth()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            if (url.startsWith("https://api.spotify.com/")) {
                return@addInterceptor jsonResponse(req, 429, """{"error":{"status":429,"message":"API rate limit exceeded"}}""")
            }
            if (url == "https://api-partner.spotify.com/pathfinder/v2/query") {
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                val body = buf.readUtf8()
                return@addInterceptor when {
                    """"operationName":"profileAttributes"""" in body ->
                        jsonResponse(req, 200, """
                            {"data":{"me":{"profile":{"username":"u_pf","name":"Graph User"}}}}
                        """.trimIndent())
                    """"operationName":"libraryV3"""" in body ->
                        jsonResponse(req, 200, """
                            {"data":{"me":{"libraryV3":{"totalCount":2,"items":[
                                {"item":{"__typename":"LibraryPseudoPlaylistResponseWrapper","data":{"__typename":"PseudoPlaylist","uri":"spotify:collection:tracks","name":"Liked","count":12}}},
                                {"item":{"__typename":"PlaylistResponseWrapper","data":{"__typename":"Playlist","uri":"spotify:playlist:pfMix12345678","name":"Night Vibes","ownerV2":{"data":{"name":"Graph User","username":"u_pf"}},"images":{"items":[{"sources":[{"url":"https://i.scdn.co/image/cover1"}]}]}}}}
                            ]}}}}
                        """.trimIndent())
                    """"operationName":"fetchLibraryTracks"""" in body ->
                        jsonResponse(req, 200, """
                            {"data":{"me":{"library":{"tracks":{"totalCount":2,"items":[
                                {"addedAt":{"isoString":"2026-07-01T10:00:00Z"},"track":{"_uri":"spotify:track:pfLiked01","data":{"__typename":"Track","name":"Starlight","artists":{"items":[{"profile":{"name":"Muse"}}]},"albumOfTrack":{"name":"BHAR","coverArt":{"sources":[{"url":"https://i.scdn.co/image/star"}]}},"duration":{"totalMilliseconds":240000}}}},
                                {"addedAt":{"isoString":"2026-06-01T10:00:00Z"},"track":{"_uri":"spotify:episode:pfEp01","data":{"__typename":"Episode","name":"Talk"}}}
                            ]}}}}}
                        """.trimIndent())
                    """"operationName":"fetchPlaylist"""" in body ->
                        jsonResponse(req, 200, """
                            {"data":{"playlistV2":{"__typename":"Playlist","name":"Night Vibes","content":{"totalCount":3,"items":[
                                {"addedAt":{"isoString":"2026-07-02T10:00:00Z"},"itemV2":{"__typename":"TrackResponseWrapper","data":{"__typename":"Track","uri":"spotify:track:pfPl01","name":"Sunset","artists":{"items":[{"profile":{"name":"The Midnight"}}]},"albumOfTrack":{"name":"Endless Summer","coverArt":{"sources":[{"url":"https://i.scdn.co/image/sun"}]}},"trackDuration":{"totalMilliseconds":276000}}}},
                                {"itemV2":{"__typename":"LocalTrackResponseWrapper","data":{"__typename":"LocalTrack","name":"Local Demo"}}},
                                {"itemV2":{"__typename":"EpisodeOrChapterResponseWrapper","data":{"__typename":"Episode","name":"Podcast"}}}
                            ]}}}}
                        """.trimIndent())
                    else -> jsonResponse(req, 404, "{}")
                }
            }
            jsonResponse(req, 404, "{}")
        }.build()

        val client = SpotifyClient(http, auth, object : SpotifyTokenRefresher {
            override suspend fun refresh(anonymous: Boolean): SpotifyWebSession? = null
        })

        val (profile, items) = client.libraryOverview()
        assertEquals("Graph User", profile.displayName)
        assertEquals(2, items.size)
        assertTrue(items[0].isLiked)
        assertEquals(12, items[0].trackCount)
        assertEquals("pfMix12345678", items[1].id)
        assertEquals("Night Vibes", items[1].name)
        assertEquals(-1, items[1].trackCount)

        val liked = client.likedTracks()
        assertEquals(1, liked.tracks.size)
        assertEquals(1, liked.skippedCount)
        assertEquals("pfLiked01", liked.tracks.first().spotifyId)
        assertEquals("Muse", liked.tracks.first().artist)
        assertEquals(240_000L, liked.tracks.first().durationMs)

        val pl = client.playlistTracks("pfMix12345678")
        assertEquals("Night Vibes", pl.title)
        assertEquals(1, pl.tracks.size)
        assertEquals(2, pl.skippedCount)
        assertEquals("pfPl01", pl.tracks.first().spotifyId)
        assertEquals("The Midnight", pl.tracks.first().artist)
        assertEquals(276_000L, pl.tracks.first().durationMs)
    }

    @Test fun importManagerMergesPreservesLikesUsesCacheAndSupportsManualResolve() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MusicDb::class.java).build()
        val tempDir = Files.createTempDirectory("sp-cache-test").toFile()
        val cache = SpotifyMatchCache(File(tempDir, "matches.json"))
        try {
            val store = LibraryStore(db)
            val existingLike = Track("sc:999", "Existing", "Old", "https://soundcloud.com/old/existing", duration = 180_000)
            store.likeImported(existingLike, 1000L)

            val ytA = Track("yt:trackA12345", "Song A", "Artist A - Topic", "https://www.youtube.com/watch?v=trackA12345", duration = 200_000, musicCatalog = true)
            val scB = Track("sc:222", "Song B", "Artist B", "https://soundcloud.com/artistb/song-b", duration = 210_000, verified = true)
            val manualTrack = Track("yt:manual12345", "Rare Song", "Rare Artist", "https://www.youtube.com/watch?v=manual12345", duration = 190_000)

            val searchCalls = AtomicInteger(0)
            val seenSources = java.util.concurrent.CopyOnWriteArrayList<Source>()
            val retryAllowsC = java.util.concurrent.atomic.AtomicBoolean(false)

            val matcher = SpotifyMatcher.forTest { query, source ->
                searchCalls.incrementAndGet()
                seenSources += source
                when {
                    "Song A" in query && source == Source.YT -> listOf(ytA)
                    "Song B" in query && source == Source.SC -> listOf(scB)
                    "Song C" in query && retryAllowsC.get() && source == Source.YT -> listOf(manualTrack.copy(id = "yt:songC123456", title = "Song C", artist = "Artist C - Topic", musicCatalog = true, duration = 195_000))
                    else -> emptyList()
                }
            }

            val auth = FakeSpotifyAuth()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.startsWith("https://api.spotify.com/v1/me/tracks") ->
                        jsonResponse(req, 200, """
                            {"items":[
                                {"added_at":"2026-06-02T00:00:00Z","track":{"id":"spA","type":"track","name":"Song A","duration_ms":200000,"artists":[{"name":"Artist A"}]}},
                                {"added_at":"2026-06-01T00:00:00Z","track":{"id":"spB","type":"track","name":"Song B","duration_ms":210000,"artists":[{"name":"Artist B"}]}}
                            ],"next":null}
                        """.trimIndent())
                    url == "https://api.spotify.com/v1/playlists/pl1234567890" ->
                        jsonResponse(req, 200, """{"name":"Roadtrip"}""")
                    url.startsWith("https://api.spotify.com/v1/playlists/pl1234567890/tracks") ->
                        jsonResponse(req, 200, """
                            {"items":[
                                {"track":{"id":"spA","type":"track","name":"Song A","duration_ms":200000,"artists":[{"name":"Artist A"}]}},
                                {"track":{"id":"spC","type":"track","name":"Song C","duration_ms":195000,"artists":[{"name":"Artist C"}]}},
                                {"track":{"id":"spD","type":"track","name":"Rare Song","duration_ms":190000,"artists":[{"name":"Rare Artist"}]}}
                            ],"next":null}
                        """.trimIndent())
                    else -> jsonResponse(req, 404, "{}")
                }
            }.build()

            val client = SpotifyClient(http, auth, object : SpotifyTokenRefresher {
                override suspend fun refresh(anonymous: Boolean): SpotifyWebSession? = null
            })
            val manager = SpotifyImportManager.forTest(client, matcher, store, cache, auth)

            // 1. Import likes + playlist
            manager.startAccountImport(
                listOf(
                    ImportTarget("liked", "Likes", isLiked = true),
                    ImportTarget("pl1234567890", "Roadtrip", isLiked = false)
                ),
                ImportPriority.YT_FIRST
            )
            val firstDone = withTimeout(10_000) {
                manager.state.first { it.phase == ImportPhase.DONE || it.phase == ImportPhase.ERROR }
            }
            assertEquals(ImportPhase.DONE, firstDone.phase)
            assertEquals(3, firstDone.matched) // spA (likes), spB (likes), spA (playlist from cache)
            assertEquals(1, firstDone.cached)
            assertEquals(2, firstDone.unmatched.size)
            assertEquals(Source.YT, seenSources.first())

            val lib1 = store.library.first()
            assertEquals(listOf(ytA.id, scB.id, existingLike.id), lib1.likes.map { it.id })
            val mixId = spotifyMixId("pl1234567890")
            assertEquals(listOf(ytA.id), lib1.entries(mixId).map { it.id })

            // 2. Manual resolve for Rare Song
            val rareEntry = firstDone.unmatched.first { it.item.spotifyId == "spD" }
            manager.resolveManually(rareEntry, manualTrack)
            assertEquals(1, manager.state.value.unmatched.size)
            assertEquals(manualTrack.id, cache.get("spD"))

            // 3. Retry unmatched for Song C
            retryAllowsC.set(true)
            manager.retryUnmatched()
            val afterRetry = withTimeout(10_000) {
                manager.state.first { it.phase == ImportPhase.DONE || it.phase == ImportPhase.ERROR }
            }
            assertEquals(0, afterRetry.unmatched.size)

            // 4. Re-import playlist with a local track added — smart merge keeps local track and uses cache
            val localAdded = Track("sc:777", "Local", "Local Artist", "https://soundcloud.com/local/track", duration = 180_000)
            store.add(mixId, localAdded)
            val callsBeforeReimport = searchCalls.get()
            manager.dismissReport()
            manager.startAccountImport(listOf(ImportTarget("pl1234567890", "Roadtrip", isLiked = false)), ImportPriority.YT_FIRST)
            val secondDone = withTimeout(10_000) {
                manager.state.first { it.phase == ImportPhase.DONE || it.phase == ImportPhase.ERROR }
            }
            assertEquals(ImportPhase.DONE, secondDone.phase)
            assertEquals(callsBeforeReimport, searchCalls.get())
            assertEquals(3, secondDone.cached)
            val finalEntries = store.library.first().entries(mixId).map { it.id }.toSet()
            assertEquals(setOf(ytA.id, manualTrack.id, "yt:songC123456", localAdded.id), finalEntries)

            // A cached YouTube match must not override a SoundCloud-only import.
            manager.startAccountImport(listOf(ImportTarget("pl1234567890", "Roadtrip")), ImportPriority.SC_ONLY)
            val strict=withTimeout(10_000) { manager.state.first { !it.active } }
            assertEquals(ImportPhase.DONE,strict.phase)
            assertEquals(0,strict.cached)
            assertEquals(0,strict.matched)
            assertEquals(3,strict.unmatched.size)
        } finally {
            db.close()
            tempDir.deleteRecursively()
        }
    }
}
