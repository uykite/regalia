package app.regalia

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.regalia.data.Catalog
import app.regalia.data.KeyStore
import app.regalia.domain.Hit
import app.regalia.domain.Kind
import app.regalia.domain.Source
import app.regalia.ui.MusicViewModel
import app.regalia.ui.Regalia
import app.regalia.ui.SearchState
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35], qualifiers="ru-rRU-w360dp-h720dp-xhdpi")
class ArtistPageTest {
    @get:Rule(order=0) val session = BindPlayer()
    @get:Rule(order=1) val ui = createAndroidComposeRule<MainActivity>()
    private val artist = Hit("42","2hollis","","","https://soundcloud.com/2hollis",
        Source.SC,Kind.ARTIST,verified=true,followers=121,trackCount=47)

    @Test fun topicNamesAndVerifiedProfilesAreDistinct() {
        val topic = Hit("yt-1","Kai Angel - Topic","","","https://www.youtube.com/channel/UC123",
            Source.YT,Kind.ARTIST,musicArtist=true)
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        ui.runOnIdle {
            model.search.value=SearchState("kai",Source.YT,Kind.ARTIST,listOf(topic,
                topic.copy(id="yt-2",name="Kai Angel fan",musicArtist=false,followers=22)))
        }
        ui.onNodeWithText("Kai Angel").assertIsDisplayed()
        ui.onNodeWithText("Kai Angel - Topic").assertDoesNotExist()
        ui.onNodeWithText("YouTube Music").assertIsDisplayed()
        ui.onNodeWithText("22 подписчика").assertIsDisplayed()
        ui.onNodeWithContentDescription("Подтверждённый артист").assertDoesNotExist()
        ui.runOnIdle {
            model.search.value=SearchState("2holis",Source.SC,Kind.ARTIST,listOf(artist,
                artist.copy(id="43",name="2holis",verified=false,followers=-1,trackCount=5)))
        }
        ui.onNodeWithContentDescription("Подтверждённый артист").assertIsDisplayed()
        ui.onNodeWithText("121 подписчик").assertIsDisplayed()
        ui.onNodeWithText("5 треков").assertIsDisplayed()
    }

    private fun useCatalog(client: OkHttpClient): MusicViewModel {
        val keys=object:KeyStore { override var client="local"; override var fetched=System.currentTimeMillis() }
        return ui.runOnIdle {
            val baseModel=ViewModelProvider(ui.activity)[MusicViewModel::class.java]
            val service=checkNotNull(baseModel.player.service)
            val provider=ViewModelProvider(ui.activity,object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T: ViewModel> create(modelClass: Class<T>): T {
                    val testCatalog = Catalog(client, keys)
                    return MusicViewModel(ui.activity.applicationContext, testCatalog, service.library,
                        service.settings, service.audio, service.playback, baseModel.spotify,
                        app.regalia.data.TrackAnalyzer(client, testCatalog, service.library), baseModel.updater,
                        baseModel.localAudio, service.mixAnalyzer) as T
                }
            })
            provider["artist-test",MusicViewModel::class.java].also { testModel ->
                testModel.search.value=SearchState("2holis",Source.SC,Kind.ARTIST,listOf(artist))
                ui.activity.setContent { Regalia(testModel) }
            }
        }
    }

    private fun openArtist(client: OkHttpClient): MusicViewModel {
        val model=useCatalog(client)
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        ui.onNodeWithText("2hollis").performClick()
        awaitResponse(model)
        return model
    }

    @Test fun clearingYoutubeSearchDuringDebounceSendsNoRequests() {
        val request=CountDownLatch(1)
        val model=useCatalog(OkHttpClient.Builder().addInterceptor {
            request.countDown()
            throw IOException("offline")
        }.build())
        ui.runOnIdle {
            listOf("t","te","tes","test","").forEach { model.find(it,Source.YT,Kind.TRACK) }
        }
        assertFalse(request.await(550,TimeUnit.MILLISECONDS))
        assertTrue(model.search.value.query.isEmpty())
        assertFalse(model.search.value.loading)
    }

    @Test fun artistWithOnlyAlbumsStillOpensAndBackRestoresIt() {
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            val rows = when (request.url.encodedPath) {
                "/users/42/tracks" -> ""
                "/users/42/albums" -> """{"id":42,"title":"White Tiger","permalink_url":"https://soundcloud.com/2hollis/sets/white-tiger"}"""
                else -> throw IOException("offline")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"collection":[$rows]}""".toResponseBody()).build()
        }.build()
        val model=openArtist(client)
        ui.onNodeWithText("Популярные треки").assertDoesNotExist()
        ui.onNodeWithText("White Tiger").performScrollTo().performClick()
        awaitResponse(model)
        assertEquals(Kind.ALBUM, model.remote.value?.hit?.kind)
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("White Tiger").performScrollTo().assertIsDisplayed()
        assertEquals(artist, model.remote.value?.hit)
        assertFalse(model.canPopRemote())
    }

    @Test fun returningToAnInterruptedPageRestartsItsRequest() {
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            val rows = if (request.url.encodedPath == "/users/42/tracks")
                """{"id":123,"title":"Track","permalink_url":"https://soundcloud.com/2hollis/track"}""" else ""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"collection":[$rows]}""".toResponseBody()).build()
        }.build()
        val model=openArtist(client)
        ui.runOnIdle {
            model.open(artist)
            model.open(artist.copy(id="other"), push=true)
            assertTrue(model.popRemote())
        }
        awaitResponse(model)
        assertEquals(artist, model.remote.value?.hit)
        ui.onNodeWithText("Track").assertIsDisplayed()
        assertFalse(model.canPopRemote())
    }

    @Test fun retryOpensTheSameArtistAndBackPreservesResults() {
        val available=AtomicBoolean(false)
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            if (request.url.encodedPath!="/users/42/tracks" || !available.get()) throw IOException("offline")
            val row="""{"id":123,"title":"Human After All","user":{"username":"2hollis"},
                "permalink_url":"https://soundcloud.com/2hollis/human-after-all","duration":217167}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"collection":[$row]}""".toResponseBody()).build()
        }.build()
        val model=openArtist(client)
        assertNotNull(model.remote.value?.issue)
        available.set(true)
        ui.onNodeWithText("Повторить").performClick()
        awaitResponse(model)
        assertEquals(artist,model.remote.value?.hit)
        ui.onNodeWithText("Human After All").assertIsDisplayed()
        ui.onNodeWithText("121 подписчик").assertIsDisplayed()
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("Артисты").assertIsSelected()
        ui.onNodeWithText("2hollis").assertIsDisplayed()
        assertEquals("2holis",model.search.value.query)
    }

    private fun awaitResponse(model: MusicViewModel) {
        ui.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            model.remote.value?.loading==false
        }
        ui.waitForIdle()
    }

    @Test fun resolveArtistUsesSoundCloudTrackOwnerWhenMatching() = kotlinx.coroutines.runBlocking {
        val keys = object : KeyStore { override var client = "local"; override var fetched = System.currentTimeMillis() }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath == "/tracks/555") {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(
                        """{"id":555,"title":"Track","permalink_url":"https://soundcloud.com/2hollis/track",
                            "user":{"id":42,"username":"2hollis","full_name":"2hollis","permalink_url":"https://soundcloud.com/2hollis",
                            "avatar_url":"https://i1.sndcdn.com/avatars-large.jpg","verified":true,"followers_count":121,"track_count":47}}"""
                            .toResponseBody()
                    ).build()
            } else throw IOException("unexpected ${request.url}")
        }.build()
        val song = app.regalia.domain.Track("sc:555", "Track", "2hollis", "https://soundcloud.com/2hollis/track")
        val resolved = Catalog(client, keys).resolveArtist(song)
        assertNotNull(resolved)
        assertEquals("42", resolved!!.id)
        assertEquals("2hollis", resolved.name)
        assertEquals(Source.SC, resolved.source)
        assertEquals(Kind.ARTIST, resolved.kind)
        assertTrue(resolved.verified)
    }

    @Test fun resolveArtistSearchesYoutubeArtistForYoutubeTrack() = kotlinx.coroutines.runBlocking {
        val keys = object : KeyStore { override var client = "local"; override var fetched = System.currentTimeMillis() }
        val musicArtists = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
          {"musicShelfRenderer":{"contents":[
            {"musicResponsiveListItemRenderer":{
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Snow Strippers"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
              ],
              "navigationEndpoint":{"browseEndpoint":{"browseId":"UC123456789012","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}
            }}
          ]}}
        ]}}}}]}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "music.youtube.com" && "get_search_suggestions" in req.url.encodedPath ->
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("{}".repeat(300).toResponseBody()).build()
                req.url.host == "music.youtube.com" && req.url.encodedPath.endsWith("/search") ->
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(musicArtists.toResponseBody()).build()
                else -> throw IOException("skip")
            }
        }.build()
        val song = app.regalia.domain.Track("yt:abcdefghijk", "Another High", "Snow Strippers - Topic", "https://www.youtube.com/watch?v=abcdefghijk")
        val resolved = Catalog(client, keys).resolveArtist(song)
        assertNotNull(resolved)
        assertEquals(Source.YT, resolved!!.source)
        assertEquals(Kind.ARTIST, resolved.kind)
        assertEquals("Snow Strippers", resolved.name)
    }

    @Test fun findTrackIndexOnArtistPageMatchesIdCanonicalAndTitle() {
        val t1 = app.regalia.domain.Track("yt:11111111111", "Under Your Spell", "Snow Strippers", "https://www.youtube.com/watch?v=11111111111")
        val t2 = app.regalia.domain.Track("sc:222", "Just A Hint", "Snow Strippers", "https://soundcloud.com/snow-strippers/just-a-hint")
        val t3 = app.regalia.domain.Track("yt:33333333333", "Another High (Official Audio)", "Snow Strippers - Topic", "https://www.youtube.com/watch?v=33333333333")
        val tracks = listOf(t1, t2, t3)

        assertEquals(0, app.regalia.ui.findTrackIndexOnArtistPage(tracks, t1))
        val altSource = app.regalia.domain.Track("yt:44444444444", "Just A Hint", "Snow Strippers", "https://www.youtube.com/watch?v=44444444444")
        assertEquals(1, app.regalia.ui.findTrackIndexOnArtistPage(tracks, altSource))
        val plainMatch = app.regalia.domain.Track("sc:999", "Another High", "Snow Strippers", "https://soundcloud.com/snow-strippers/another-high")
        assertEquals(2, app.regalia.ui.findTrackIndexOnArtistPage(tracks, plainMatch))
        val missing = app.regalia.domain.Track("sc:888", "Nonexistent", "Snow Strippers", "https://soundcloud.com/snow-strippers/nonexistent")
        assertEquals(-1, app.regalia.ui.findTrackIndexOnArtistPage(tracks, missing))
    }

    @Test fun remoteTrackListIndexAccountsForHeroAndAlbums() {
        assertEquals(-1, app.regalia.ui.remoteTrackListIndex(-1, 8, false))
        assertEquals(-1, app.regalia.ui.remoteTrackListIndex(8, 8, true))
        assertEquals(1, app.regalia.ui.remoteTrackListIndex(0, 8, false))
        assertEquals(8, app.regalia.ui.remoteTrackListIndex(7, 8, false))
        assertEquals(2, app.regalia.ui.remoteTrackListIndex(0, 8, true))
        assertEquals(6, app.regalia.ui.remoteTrackListIndex(4, 8, true))
        assertEquals(9, app.regalia.ui.remoteTrackListIndex(5, 8, true))
        assertEquals(11, app.regalia.ui.remoteTrackListIndex(7, 8, true))
    }
}
