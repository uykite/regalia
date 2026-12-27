package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import app.regalia.data.switchScheme
import app.regalia.domain.Track
import app.regalia.playback.Now
import app.regalia.playback.Position
import app.regalia.ui.Feed
import app.regalia.ui.MusicViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BentoStyleTest {
    @get:Rule(order = 0) val session = BindPlayer()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    private fun awaitState(timeout: Long, check: () -> Boolean) {
        val deadline = System.nanoTime() + timeout * 1_000_000L
        while (!check() && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(32)
            Thread.sleep(24)
        }
        ui.waitForIdle()
        Assert.assertTrue("Android state did not update in $timeout ms", check())
    }

    private fun settle(frames: Int = 12, stepMs: Long = 80L) {
        repeat(frames) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(stepMs)
        }
        ui.waitForIdle()
    }

    private fun capture(name: String) {
        val dir = File("build/screenshots").apply { mkdirs() }
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            bmp
        }
        val width = 618
        File(dir, "$name.png").outputStream().use {
            Bitmap.createScaledBitmap(bitmap, width, bitmap.height * width / bitmap.width, true)
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun selectBentoStyleAndVerifyScreens() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val sample = listOf(
            Track("sc:101", "Midnight Skyline", "Nova Echo", "https://soundcloud.com/test/1", duration = 214000),
            Track("sc:102", "Glass Harbour", "Kite & Pine", "https://soundcloud.com/test/2", duration = 189000),
            Track("sc:103", "Static Horizon", "Velvet Run", "https://soundcloud.com/test/3", duration = 232000),
            Track("sc:104", "Paper Signals", "Arlo West", "https://soundcloud.com/test/4", duration = 198000)
        )
        ui.runOnIdle {
            model.daily.value = sample
            model.feed.value = Feed(items = sample, loading = false)
        }
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithTag("style-bento").assertIsDisplayed().performClick()
        settle()
        capture("bento-appearance")
        ui.onNodeWithText("Применить").performClick()
        awaitState(10000) {
            model.look.value.mode == "bento" &&
                ui.onAllNodesWithContentDescription("Оформление").fetchSemanticsNodes().isNotEmpty()
        }
        Assert.assertEquals("light", model.look.value.scheme)
        Assert.assertTrue(model.look.value.floating)
        settle()

        val allTab = hasText("Все") and isSelectable()
        ui.onNode(allTab).assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Музыка").assertIsDisplayed()
        ui.onNodeWithText("Плейлисты").assertIsDisplayed()
        ui.onNodeWithText("Аура").assertIsDisplayed()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        capture("bento-home-light")

        // Switch tabs via BentoSegmentedControl
        ui.onNodeWithText("Музыка").performClick()
        settle()
        ui.onNodeWithText("Музыка").assertIsSelected()
        ui.onNode(allTab).performClick()
        settle()

        // Switch Bento to Dark scheme
        runBlocking { model.settings.appearance(model.look.value.switchScheme("dark")) }
        awaitState(7000) { model.look.value.scheme == "dark" }
        settle()
        capture("bento-home-dark")

        // Show Mini player and open BentoFullPlayer
        ui.runOnIdle {
            model.player.now.value = Now(sample, playing = true)
            model.player.position.value = Position(74000, 214000)
        }
        settle()
        ui.onAllNodesWithText("Midnight Skyline").onLast().assertIsDisplayed().performClick()
        settle()
        ui.onNodeWithTag("player-scroll").assertIsDisplayed()
        capture("bento-player")
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        settle()

        // Navigate Search & Library in Bento mode
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        settle()
        ui.onNodeWithText("SoundCloud").assertIsDisplayed()
        ui.onNodeWithContentDescription("Медиатека").performClick()
        settle()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
    }
}
