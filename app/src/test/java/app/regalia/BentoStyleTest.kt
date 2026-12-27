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

    private fun capture(name: String, sheet: Boolean = false) {
        val dir = File("build/screenshots").apply { mkdirs() }
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            if (sheet) {
                val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
                dialog?.window?.decorView?.draw(canvas)
            }
            bmp
        }
        val width = 618
        File(dir, "$name.png").outputStream().use {
            Bitmap.createScaledBitmap(bitmap, width, bitmap.height * width / bitmap.width, true)
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun defaultBentoCoversAllScreens() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        Assert.assertEquals("bento", model.look.value.mode)
        Assert.assertEquals("system", model.look.value.scheme)
        Assert.assertTrue(model.look.value.floating)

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
        settle()

        // Light Home
        runBlocking { model.settings.appearance(model.look.value.switchScheme("light")) }
        awaitState(7000) { model.look.value.scheme == "light" }
        settle()

        val allTab = hasText("Все") and isSelectable()
        ui.onNode(allTab).assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Музыка").assertIsDisplayed()
        ui.onNodeWithText("Плейлисты").assertIsDisplayed()
        ui.onNodeWithText("Аура").assertIsDisplayed()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        capture("bento-home-light")

        // Appearance screen (Bento first in 2x2 grid)
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithTag("style-bento").assertIsDisplayed()
        settle()
        capture("bento-appearance")
        ui.onNodeWithContentDescription("Назад").performClick()
        settle()

        // Dark Home
        runBlocking { model.settings.appearance(model.look.value.switchScheme("dark")) }
        awaitState(7000) { model.look.value.scheme == "dark" }
        settle()
        capture("bento-home-dark")

        // Player with clean BentoWaveform & Up Next card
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

        // Search & Discover
        runBlocking { model.settings.appearance(model.look.value.switchScheme("light")) }
        awaitState(7000) { model.look.value.scheme == "light" }
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        settle()
        ui.onNodeWithText("SoundCloud").assertIsDisplayed()
        capture("bento-search")

        // Library
        ui.onNodeWithContentDescription("Медиатека").performClick()
        settle()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        capture("bento-library")

        // Aura Light & Dark (live playback)
        ui.runOnIdle {
            model.player.waveActive.value = true
            model.player.now.value = Now(sample, index = 0, playing = true)
            model.player.position.value = Position(74000, 214000)
        }
        ui.onNode(hasContentDescription("Аура") and isSelectable()).performClick()
        settle()
        capture("bento-aura-light")
        runBlocking { model.settings.appearance(model.look.value.switchScheme("dark")) }
        awaitState(7000) { model.look.value.scheme == "dark" }
        settle()
        capture("bento-aura-dark")

        // Track Menu Bottom Sheet in Bento Light
        runBlocking { model.settings.appearance(model.look.value.switchScheme("light")) }
        awaitState(7000) { model.look.value.scheme == "light" }
        settle()
        ui.onNodeWithContentDescription("Другие действия").performClick()
        settle()
        capture("bento-sheet", sheet = true)
    }

    @Test fun tactileBentoToggleAndRhythm() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        Assert.assertEquals("bento", model.look.value.mode)
        Assert.assertFalse(model.look.value.tactile)

        val sample = listOf(
            Track("sc:101", "Midnight Skyline", "Nova Echo", "https://soundcloud.com/test/1", duration = 214000),
            Track("sc:102", "Glass Harbour", "Kite & Pine", "https://soundcloud.com/test/2", duration = 189000),
            Track("sc:103", "Static Horizon", "Velvet Run", "https://soundcloud.com/test/3", duration = 232000),
            Track("sc:104", "Paper Signals", "Arlo West", "https://soundcloud.com/test/4", duration = 198000)
        )
        ui.runOnIdle {
            model.daily.value = sample
            model.feed.value = Feed(items = sample, loading = false)
            model.player.now.value = Now(sample, playing = true)
            model.player.position.value = Position(74000, 214000)
        }
        settle()

        // Toggle Tactile Bento ON from Appearance editor and apply
        ui.onNodeWithContentDescription("Оформление").performClick()
        settle()
        ui.onNodeWithTag("bento-tactile-toggle").assertIsDisplayed().performClick()
        settle()
        ui.onNodeWithText("Применить").performClick()
        awaitState(7000) { model.look.value.tactile }

        // Put "recent" above "shortcuts" to reproduce the old seam collision layout
        val store = session.playerService.library
        val reordered = model.look.value.home.toMutableList().apply {
            remove("recent")
            add(0, "recent")
        }
        runBlocking {
            sample.forEach {
                store.remember(it)
                store.played(it)
            }
            model.settings.appearance(model.look.value.switchScheme("light").copy(home = reordered))
        }
        awaitState(7000) {
            model.look.value.scheme == "light" &&
                model.look.value.home.first() == "recent" &&
                model.library.value.recent.isNotEmpty()
        }
        settle()
        capture("bento-tactile-home-light")

        // Dark Tactile Home
        runBlocking { model.settings.appearance(model.look.value.switchScheme("dark")) }
        awaitState(7000) { model.look.value.scheme == "dark" }
        settle()
        capture("bento-tactile-home-dark")

        // Tactile Full Player
        runBlocking { model.settings.appearance(model.look.value.switchScheme("light")) }
        awaitState(7000) { model.look.value.scheme == "light" }
        settle()
        ui.onAllNodesWithText("Midnight Skyline").onLast().assertIsDisplayed().performClick()
        settle()
        ui.onNodeWithTag("player-scroll").assertIsDisplayed()
        capture("bento-tactile-player")
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        settle()

        // Tactile Aura Light
        ui.runOnIdle {
            model.player.waveActive.value = true
            model.player.now.value = Now(sample, index = 0, playing = true)
            model.player.position.value = Position(74000, 214000)
        }
        ui.onNode(hasContentDescription("Аура") and isSelectable()).performClick()
        settle()
        capture("bento-tactile-aura-light")

        // Toggle Tactile Bento OFF from Settings screen
        ui.onNodeWithContentDescription("Назад").performClick()
        settle()
        ui.onNodeWithContentDescription("Медиатека").performClick()
        settle()
        ui.onNodeWithContentDescription("Настройки").performClick()
        settle()
        ui.onNodeWithText("Тактильный стиль").assertIsDisplayed().performClick()
        awaitState(7000) { !model.look.value.tactile }
    }
}
