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
        ui.onNodeWithContentDescription("Поиск").performClick()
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
        val keys=object:KeyStore { override var client="local"; override var fetched=System.currentTimeMillis() }
        val model=ui.runOnIdle {
            val service=checkNotNull(ViewModelProvider(ui.activity)[MusicViewModel::class.java].player.service)
            val provider=ViewModelProvider(ui.activity,object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T: ViewModel> create(modelClass: Class<T>): T =
                    MusicViewModel(ui.activity.applicationContext,Catalog(client,keys),service.library,
                        service.settings,service.audio,service.playback) as T
            })
            provider["artist-test",MusicViewModel::class.java].also { testModel ->
                testModel.search.value=SearchState("2holis",Source.SC,Kind.ARTIST,listOf(artist))
                ui.activity.setContent { Regalia(testModel) }
            }
        }
        ui.onNodeWithContentDescription("Поиск").performClick()
        ui.onNodeWithText("2hollis").performClick()
        awaitResponse(model)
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
}
