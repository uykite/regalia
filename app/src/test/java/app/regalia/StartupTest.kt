package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.onNodeWithContentDescription
import app.regalia.ui.MusicViewModel

import app.regalia.domain.Track
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.playback.Now
import app.regalia.playback.Position
import app.regalia.playback.item
import org.junit.*
import kotlinx.coroutines.flow.first
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35], qualifiers="ru-rRU-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupTest {
    @get:Rule(order=0) val session = BindPlayer()
    @get:Rule(order=1) val ui = createAndroidComposeRule<MainActivity>()

    // IO callbacks resume via Android's main looper, which is paused in Robolectric.
    private fun awaitState(timeout: Long, check: () -> Boolean) {
        val deadline = System.nanoTime()+timeout*1_000_000L
        while (!check() && System.nanoTime()<deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            ui.mainClock.advanceTimeBy(32)
            Thread.sleep(24)
        }
        ui.waitForIdle()
        Assert.assertTrue("Android state did not update in $timeout ms",check())
    }

    private fun screenBitmap(sheet: Boolean=false): Bitmap = ui.runOnIdle {
        val view = ui.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        view.draw(canvas)
        if(sheet) {
            val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            checkNotNull(dialog.window).decorView.draw(canvas)
        }
        bitmap
    }

    private fun capture(name: String,sheet: Boolean=false) {
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir,"$name.png").outputStream().use {
            val bitmap = screenBitmap(sheet)
            val width=if(bitmap.width>bitmap.height) bitmap.width else 618
            Bitmap.createScaledBitmap(bitmap,width,bitmap.height * width / bitmap.width,true).compress(Bitmap.CompressFormat.PNG,100,it)
        }
    }

    @Test fun settingsHighlightOnlyTheSelectedSegment() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Медиатека").performClick()
        ui.onNodeWithContentDescription("Настройки").performClick()
        fun assertHighlight(selected: String, other: String) {
            ui.onNodeWithText(selected).performScrollTo()
            ui.mainClock.advanceTimeBy(900)
            val bitmap=screenBitmap()
            fun background(label: String): Int {
                val bounds=ui.onNodeWithText(label).fetchSemanticsNode().boundsInWindow
                return android.graphics.Color.red(bitmap.getPixel(bounds.center.x.toInt(),
                    (bounds.top+bounds.height*0.16f).toInt()))
            }
            val selBg = background(selected)
            val otherBg = background(other)
            Assert.assertTrue("Highlight does not distinguish $selected ($selBg) and $other ($otherBg)",
                kotlin.math.abs(selBg - otherBg) >= 12)
            ui.onNodeWithText(selected).assertIsSelected()
            ui.onNodeWithText(other).assertIsNotSelected()
        }
        assertHighlight("Системный","English")
        val oldSize=model.prefs.value.gb
        try {
            ui.onNodeWithText("5 ГБ").performScrollTo().performClick()
            awaitState(7000) { model.prefs.value.gb==5 }
            assertHighlight("5 ГБ","1 ГБ")
            ui.onNodeWithText("1 ГБ").performClick()
            awaitState(7000) { model.prefs.value.gb==1 }
            assertHighlight("1 ГБ","2 ГБ")
            capture("settings-cache")
        } finally {
            kotlinx.coroutines.runBlocking { model.settings.size(oldSize) }
        }
    }

    @Test fun startAndNavigate() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithText("Аура").assertIsDisplayed()
        ui.onNodeWithContentDescription("Главная").assertIsDisplayed()
        ui.onNodeWithContentDescription("Оформление").assertIsDisplayed()
        capture("home")
        kotlinx.coroutines.runBlocking { model.settings.appearance(model.look.value.style("wave")) }
        awaitState(7000) { model.look.value.mode == "wave" }
        ui.onNodeWithText("Волна").assertIsDisplayed()
        ui.onNodeWithContentDescription("Настройки волны").performClick()
        ui.onNodeWithText("Свежее").performClick()
        capture("station-filters")
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        ui.onNodeWithText("SoundCloud").assertIsDisplayed()
        ui.onNodeWithText("YouTube").performClick()
        ui.onNodeWithText("Артисты").performClick()
        capture("search")
        ui.onNodeWithContentDescription("Медиатека").performClick()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        capture("library")
        ui.onNodeWithContentDescription("Настройки").performClick()
        ui.onNodeWithText("Звуковая студия").assertIsDisplayed()
        capture("settings")
        ui.onNodeWithText("Звуковая студия").performClick()
        ui.onNodeWithText("60 Hz").assertIsDisplayed()
    }

    @Test fun offlineDailyFollowsCompletedDownloadsAndDislikes() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val store=session.playerService.library
        val song=Track("sc:271","Song","Artist","https://soundcloud.com/artist/song",duration=180000)
        val duplicate=song.copy(id="yt:abcd1234567",url="https://www.youtube.com/watch?v=abcd1234567")
        val other=song.copy(id="sc:272", title="Other")
        awaitState(7000) { !model.feed.value.loading }
        kotlinx.coroutines.runBlocking {
            store.recordWaveFeedback(song,-2,true)
            store.remember(duplicate)
            store.remember(other)
        }
        awaitState(7000) { model.dislikedTracks.value.contains(song) && other.id in model.library.value.byId }
        kotlinx.coroutines.runBlocking {
            store.downloaded(duplicate.id,true)
            store.downloaded(other.id,true)
        }
        awaitState(7000) { model.library.value.downloads.size==2 && model.daily.value==listOf(other) }
        kotlinx.coroutines.runBlocking { store.downloaded(other.id,false) }
        awaitState(7000) { model.library.value.downloads.size==1 && model.daily.value.isEmpty() }
        ui.runOnIdle { model.startMyWave() }
        awaitState(7000) { !model.waveState.value.loading }
        Assert.assertFalse(model.waveActive.value)
        Assert.assertNotNull(model.waveState.value.error)
    }

    @Suppress("DEPRECATION")
    @Test @LiveNetwork fun liveDailyRespondsToNetworkLossAndRecovery() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online"))
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val service=session.playerService
        val network=service.getSystemService(android.net.ConnectivityManager::class.java)
        val shadow=org.robolectric.Shadows.shadowOf(network)
        val info=checkNotNull(network.activeNetworkInfo)
        val active=checkNotNull(network.activeNetwork)
        val caps=checkNotNull(network.getNetworkCapabilities(active))
        val saved=Track("sc:777","Saved","Local","https://soundcloud.com/test/saved",duration=180000)
        awaitState(45000) { !model.feed.value.loading && model.daily.value.size > 1 }
        kotlinx.coroutines.runBlocking {
            service.library.remember(saved)
            service.library.downloaded(saved.id,true)
        }
        awaitState(7000) { saved.id in model.library.value.downloads }
        try {
            ui.runOnIdle {
                shadow.setActiveNetworkInfo(null)
                shadow.networkCallbacks.toList().forEach { it.onLost(active) }
            }
            awaitState(6000) { model.daily.value==listOf(saved) }
        } finally {
            ui.runOnIdle {
                shadow.setActiveNetworkInfo(info)
                val restored=checkNotNull(network.activeNetwork)
                shadow.setNetworkCapabilities(restored,caps)
                shadow.networkCallbacks.toList().forEach {
                    it.onAvailable(restored)
                    it.onCapabilitiesChanged(restored,caps)
                }
            }
        }
        awaitState(30000) { !model.feed.value.loading && model.daily.value.size > 1 }
    }

    @Test fun dislikingTheLastWaveTrackStopsItAndOffersRetry() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val song=Track("sc:441","Last","Test","https://soundcloud.com/test/last",duration=180000)
        ui.runOnIdle {
            model.player.waveActive.value=true
            session.playerService.player.setMediaItem(song.item())
        }
        awaitState(6000) { model.player.now.value.track==song }
        ui.runOnIdle { model.waveDislike(song) }
        awaitState(6000) { model.dislikedTracks.value.contains(song) }
        Assert.assertNull(model.player.now.value.track)
        Assert.assertFalse(model.waveActive.value)
        awaitState(6000) { !model.waveState.value.loading && model.waveState.value.error!=null }
    }

    @Test fun offlineWaveFilterRebuildsTheQueueFromDownloadsOnly() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val store=session.playerService.library
        val first=Track("sc:361","First","Artist","https://soundcloud.com/artist/first",duration=180000)
        val second=first.copy(id="sc:362",title="Second",artist="Singer")
        val onlineOnly=first.copy(id="sc:363",title="Other",artist="Other")
        awaitState(7000) { !model.feed.value.loading }
        kotlinx.coroutines.runBlocking {
            listOf(first,second).forEach { store.remember(it); store.downloaded(it.id,true) }
        }
        awaitState(7000) { model.library.value.downloads.size==2 }
        ui.runOnIdle {
            model.feed.value = model.feed.value.copy(items=listOf(onlineOnly))
            model.player.waveActive.value=true
            session.playerService.player.setMediaItems(listOf(first.item(),onlineOnly.item()))
        }
        awaitState(6000) { model.player.now.value.track==first }
        ui.runOnIdle { model.updateWaveConfig(WaveConfig(character=WaveCharacter.FAMILIAR)) }
        awaitState(6000) { !model.waveState.value.replenishing }
        Assert.assertEquals(listOf(first,second), model.player.now.value.queue)
        kotlinx.coroutines.runBlocking { store.like(second) }
        awaitState(6000) { model.library.value.likes==listOf(second) }
        ui.runOnIdle { model.updateWaveConfig(WaveConfig(character=WaveCharacter.UNFAMILIAR)) }
        awaitState(6000) { !model.waveState.value.replenishing }
        Assert.assertEquals(listOf(first), model.player.now.value.queue)
        ui.runOnIdle { model.updateWaveConfig(WaveConfig()) }
        awaitState(6000) { !model.waveState.value.replenishing }
        Assert.assertEquals(listOf(first,second), model.player.now.value.queue)
    }

    @Test fun manualQueueCannotBeReplacedByALateWaveStart() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val store=session.playerService.library
        val downloaded=Track("sc:371","Saved","Artist","https://soundcloud.com/artist/saved",duration=180000)
        val selected=downloaded.copy(id="sc:372", title="Chosen")
        awaitState(7000) { !model.feed.value.loading }
        kotlinx.coroutines.runBlocking { store.remember(downloaded); store.downloaded(downloaded.id,true) }
        awaitState(7000) { downloaded.id in model.library.value.downloads }
        ui.runOnIdle {
            model.startMyWave()
            model.startMyWave()
            model.player.play(listOf(selected))
            session.playerService.player.stop()
        }
        awaitState(6000) { !model.waveState.value.loading && model.player.now.value.track==selected }
        Assert.assertFalse(model.waveActive.value)
    }

    @Test fun deletingFromLibraryAndPlaylistLeavesLibraryUsable() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Медиатека").performClick()
        ui.onNodeWithContentDescription("Новый плейлист").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Menu deletion")
        ui.onNodeWithText("Сохранить").performClick()
        awaitState(7000) { model.library.value.mixes.any { it.name=="Menu deletion" } }
        ui.onNodeWithText("Menu deletion").performScrollTo()
        ui.onNodeWithContentDescription("Другие действия").performClick()
        ui.onNodeWithText("Удалить").performClick()
        ui.onNodeWithText("Удалить плейлист?").assertIsDisplayed()
        ui.onNodeWithText("Удалить").performClick()
        awaitState(7000) { model.library.value.mixes.isEmpty() }
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        ui.runOnIdle { model.playlist("Detail deletion") }
        awaitState(7000) { model.library.value.mixes.any { it.name=="Detail deletion" } }
        ui.onNodeWithText("Detail deletion").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Удалить").performClick()
        ui.onNodeWithText("Удалить").performClick()
        awaitState(7000) { model.library.value.mixes.isEmpty() }
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        ui.onNodeWithContentDescription("Главная").performClick()
        ui.onNodeWithText("Аура").assertIsDisplayed()
    }

    @Test fun restoredTabStillHasContent() {
        val searchTab = hasContentDescription("Поиск") and isSelectable()
        ui.onNode(searchTab).performClick()
        ui.onNodeWithText("YouTube").performClick()
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNode(searchTab).assertIsSelected()
        ui.onNodeWithText("YouTube").assertIsSelected().assertIsDisplayed()
        ui.onNodeWithContentDescription("Медиатека").performClick()
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Медиатека").assertIsSelected()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
    }

    @Test fun searchHonoursVisibleSectionsAndOrder() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val song=Track("sc:499","Browse fixture","Test artist","https://soundcloud.com/test/browse",
            art="android.resource://app.regalia/"+R.drawable.ic_regalia)
        val style=model.look.value
        ui.runOnIdle {
            model.daily.value=listOf(song)
            model.feed.value=app.regalia.ui.Feed(items=listOf(song), loading=false)
            model.edit { appearance(style.copy(browse=listOf("artists","featured","popular","genres"),
                hidden=style.hidden+"browse.genres")) }
        }
        awaitState(7000) { !model.look.value.visible("browse","genres") }
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        val artists=ui.onNodeWithText(ui.activity.getString(R.string.top_artists)).assertIsDisplayed()
        val pager=ui.onNodeWithTag("featured-mixes").assertIsDisplayed()
        val popular=ui.onNodeWithText(ui.activity.getString(R.string.popular_now)).assertExists()
        Assert.assertTrue(artists.getUnclippedBoundsInRoot().top < pager.getUnclippedBoundsInRoot().top)
        Assert.assertTrue(pager.getUnclippedBoundsInRoot().top < popular.getUnclippedBoundsInRoot().top)
        ui.onNodeWithTag("genre-hiphoprap").assertDoesNotExist()
        ui.onNode(hasTestTag("mix-cover-"+song.id) and hasAnyAncestor(hasTestTag("featured-mixes")),
            useUnmergedTree=true).assertIsDisplayed()
    }

    @Test @Config(qualifiers="ru-rRU-w360dp-h720dp-xhdpi")
    fun searchLayoutControlsAndPersistence() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        ui.onNodeWithContentDescription("Фильтры поиска").performClick()
        ui.onNodeWithText("SoundCloud").assertDoesNotExist()
        ui.onNodeWithContentDescription("Фильтры поиска").performClick()
        ui.onNodeWithText("SoundCloud").assertIsSelected()
        ui.onNodeWithContentDescription("Список").performClick()
        awaitState(7000) { model.look.value.genreList }
        ui.onNodeWithContentDescription("Сетка").performClick()
        awaitState(7000) { !model.look.value.genreList }
        ui.onNodeWithText("YouTube").performClick()
        ui.onNodeWithText("Артисты").performClick()
        Assert.assertEquals(app.regalia.domain.Source.YT,model.search.value.source)
        Assert.assertEquals(app.regalia.domain.Kind.ARTIST,model.search.value.kind)
        ui.onNodeWithContentDescription("Настройки").performClick()
        ui.onNodeWithText("Оформление").performClick()
        ui.onNodeWithText("Расположение").performClick()
        ui.onNodeWithText("Поиск").performScrollTo().performClick()
        ui.onNodeWithText("Жанры списком").performScrollTo().performClick()
        ui.onAllNodesWithContentDescription("Скрыть").onFirst().performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(7000) { model.look.value.genreList && !model.look.value.visible("browse","featured") }
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithTag("featured-mixes").assertDoesNotExist()
        ui.onNodeWithTag("genre-hiphoprap").assertIsDisplayed()
        capture("search-compact")
    }

    private fun awaitCover(id: String) {
        awaitState(25000) {
            ui.onAllNodesWithTag("loaded-cover-"+id,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun playlistCoverFollowsFirstTrackAfterReorder() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val first=Track("sc:1001","First","Test","https://soundcloud.com/test/first",
            art="android.resource://app.regalia/"+R.drawable.ic_regalia)
        val second=first.copy(id="sc:1002",title="Second",art="android.resource://app.regalia/"+R.drawable.ic_regalia_small)
        val empty=first.copy(id="sc:1003",title="No image",art="")
        val last=second.copy(id="sc:1004",title="Last")
        ui.runOnIdle { model.playlist("Cover test",listOf(first,second,empty,last)) }
        awaitState(6000) { model.library.value.mixes.any { it.name=="Cover test" } }
        val id=model.library.value.mixes.first { it.name=="Cover test" }.id
        ui.onNodeWithContentDescription("Медиатека").performClick()
        ui.onNodeWithText("Cover test").performScrollTo()
        awaitCover(first.id)
        ui.runOnIdle { model.updateMix(id) { it.copy(tracks=listOf(second.id,first.id,empty.id,last.id)) } }
        awaitCover(second.id)
        ui.onNodeWithTag("loaded-cover-"+first.id,useUnmergedTree=true).assertDoesNotExist()
        ui.runOnIdle { model.updateMix(id) { it.copy(tracks=listOf(empty.id,first.id,second.id,last.id)) } }
        awaitState(6000) { model.library.value.entries(id).firstOrNull()==empty }
        ui.onNodeWithTag("mix-cover-"+empty.id,useUnmergedTree=true).assertExists()
        ui.onNodeWithTag("loaded-cover-"+second.id,useUnmergedTree=true).assertDoesNotExist()
        ui.onNodeWithTag("loaded-cover-"+first.id,useUnmergedTree=true).assertDoesNotExist()
    }
    @Test fun appearanceAndPersistence() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithText("Стиль интерфейса").assertIsDisplayed()
        capture("appearance")
        ui.onNodeWithTag("style-spotify").performClick()
        ui.onNodeWithText("Расположение").performClick()
        ui.onNodeWithText("Быстрый доступ").assertIsDisplayed()
        capture("layout")
        ui.onAllNodesWithContentDescription("Скрыть").onFirst().performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(10000) { model.look.value.mode=="spotify" && ui.onAllNodesWithContentDescription("Оформление").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        ui.onNodeWithText("Для тебя").assertIsDisplayed()
        ui.onNodeWithText("Микс дня").assertDoesNotExist()
        val restored=kotlinx.coroutines.runBlocking { app.regalia.data.Settings(ui.activity).look.first() }
        Assert.assertEquals("spotify",restored.mode)
        Assert.assertFalse(restored.visible("home","shortcuts"))
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithText("Расположение").performClick()
        ui.onAllNodesWithContentDescription("Показать").onFirst().performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(10000) { model.look.value.visible("home","shortcuts") && ui.onAllNodesWithContentDescription("Оформление").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        ui.onNodeWithText("Микс дня").assertIsDisplayed()
        ui.mainClock.advanceTimeBy(5000)
        ui.waitForIdle()
        capture("spotify")
        ui.onAllNodesWithText("Ночной заезд").onLast().performClick()
        ui.onNodeWithContentDescription("Назад").performClick()
    }

    @Test fun layoutGestureAndButtonZone() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithText("Расположение").performClick()
        ui.onNodeWithContentDescription("Перетащи для изменения порядка · Быстрый доступ")
            .performTouchInput { swipe(center,center.copy(y=center.y+height*1.35f),450) }
        ui.onNodeWithText("Плеер").performScrollTo().performClick()
        capture("placement")
        ui.onAllNodesWithContentDescription("Перенести в другую область").onFirst().performClick()
        ui.onAllNodesWithText("Нижняя панель").onLast().performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(7000) { model.look.value.zone("like")==3 }
        Assert.assertEquals("recent",model.look.value.home.first())
        Assert.assertEquals("shortcuts",model.look.value.home[1])
    }

    @Test fun previewLightArtworkAndDiscard() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithTag("style-art").performClick()
        ui.onNodeWithText("Светлая").performClick()
        ui.onNodeWithContentDescription("Предпросмотр").performClick()
        capture("regalia-light")
        ui.onNodeWithContentDescription("Включить микс дня").assertIsDisplayed()
        ui.onNodeWithText("Вернуться в редактор").performClick()
        ui.onNodeWithContentDescription("Назад").performClick()
        ui.onNodeWithText("Не сохранять").performClick()
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        Assert.assertEquals(app.regalia.data.initialLook,model.look.value)
    }

    @Test fun savedThemeSurvivesRecreation() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithText("Обои").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Фото 2").performClick()
        ui.onNodeWithContentDescription("Фото 3").performClick()
        ui.onNodeWithText("Слайд-шоу").performScrollTo().performClick()
        ui.onNodeWithText("Типографика").performScrollTo().performClick()
        ui.onNodeWithText("Manrope").performClick()
        ui.onNodeWithText("Мои темы").performScrollTo().performClick()
        ui.onNodeWithText("Сохранить как новую тему").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Road")
        ui.onNodeWithText("Сохранить").performClick()
        awaitState(7000) { model.themes.value.any { it.name=="Road" } }
        ui.onNodeWithText("Применить").performClick()
        awaitState(7000) { model.look.value.name=="Road" && ui.onAllNodesWithContentDescription("Оформление").fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        val restored=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        awaitState(7000) { restored.look.value.name=="Road" }
        Assert.assertEquals("manrope",restored.look.value.font)
        Assert.assertEquals(listOf("drive","pulse"),restored.look.value.walls)
        Assert.assertEquals(5,restored.look.value.rotation)
        ui.onNodeWithText("Любимые треки").assertIsDisplayed()
        capture("custom")
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithText("Мои темы").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Удалить сохранённую тему").performClick()
        ui.onNodeWithText("Удалить").performClick()
        awaitState(7000) { restored.themes.value.none { it.name=="Road" } }
        Assert.assertEquals("Road",restored.look.value.name)
    }

    @Test @Config(qualifiers="ru-rRU-w1100dp-h780dp-land-mdpi")
    fun tabletDeck() {
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val tracks=listOf("Night Drive","Pulse","Soft Sun","Haze","Sound City").mapIndexed { i,name ->
            Track("sc:"+(i+1),name,"Regalia","https://soundcloud.com/test/"+i,
                duration=240000)
        }
        ui.runOnIdle {
            kotlinx.coroutines.runBlocking { model.settings.appearance(model.look.value.style("wave")) }
            model.daily.value=tracks
            model.player.now.value=Now(tracks,playing=true)
            model.player.position.value=Position(74000,240000)
        }
        repeat(5) { Thread.sleep(100); ui.waitForIdle(); ui.mainClock.advanceTimeBy(200) }
        ui.onNodeWithText("Дальше").assertIsDisplayed()
        ui.onNodeWithText("Настройки волны").assertIsDisplayed()
        capture("tablet")
    }

    @Test @LiveNetwork fun liveFirstTrackCovers() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online"))
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        Assert.assertTrue("Android has no connection",model.audio.online())
        awaitState(70000) { !model.feed.value.loading }
        Assert.assertTrue("No tracks in SoundCloud chart",model.feed.value.items.size>2)
        ui.onNodeWithContentDescription("Поиск").performClick()
        val genres=app.regalia.ui.genres.drop(1).map { it.first }
        fun settle() {
            repeat(22) { Thread.sleep(110); ui.waitForIdle(); ui.mainClock.advanceTimeBy(130) }
        }
        awaitState(10000) { model.daily.value.isNotEmpty() }
        val lead=model.daily.value.first()
        if(lead.art.isNotBlank()) {
            awaitState(25000) {
                ui.onAllNodes(hasTestTag("loaded-cover-"+lead.id) and hasAnyAncestor(hasTestTag("featured-mixes")),
                    useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        for(id in genres) ui.onNodeWithTag("genre-$id").assertHasClickAction()
        settle()
        capture("live-search")
        ui.onNodeWithText("YouTube").performClick()
        ui.onNodeWithText("Артисты").performClick()
        capture("live-search-artists")
        ui.onNodeWithText("SoundCloud").performClick()
        ui.onNodeWithText("Треки").performClick()
        ui.onNodeWithContentDescription("Список").performClick()
        awaitState(6000) { model.look.value.genreList }
        settle()
        capture("live-search-list")
        ui.onNodeWithContentDescription("Сетка").performClick()
        awaitState(6000) { !model.look.value.genreList }
        ui.onNodeWithTag("featured-mixes").performTouchInput { swipeLeft() }
        awaitState(50000) { model.mixState("drive").value.items.isNotEmpty() }
        settle()
        capture("live-mixes")
        // Genre tiles have icons. The first track's artwork belongs on the opened genre page.
        for(id in genres) {
            ui.onNodeWithTag("genre-$id").performScrollTo().performClick()
            val chart=ui.runOnIdle { model.mixState(id) }
            awaitState(50000) { !chart.value.loading }
            val first=chart.value.items.firstOrNull() ?: error("Empty genre $id, issue=${chart.value.issue}")
            if(first.art.isNotBlank()) awaitCover(first.id)
            ui.onNodeWithTag("mix-cover-"+first.id,useUnmergedTree=true).assertIsDisplayed()
            ui.onAllNodesWithText(first.title).onFirst().assertIsDisplayed()
            if(id=="electronic") capture("live-genre")
            ui.onNodeWithContentDescription("Назад").performClick()
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("synthwave")
        awaitState(40000) { !model.search.value.loading && model.search.value.hits.size>=4 }
        settle()
        capture("live-results")
    }

    @Test @LiveNetwork @Config(qualifiers="ru-rRU-w384dp-h830dp-xhdpi")
    fun liveTrackAndVersions() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online"))
        val model=ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        statusInset(41)
        ui.onNodeWithText("Что хочешь послушать?").performClick()
        ui.onNode(hasSetTextAction()).assertIsFocused().performTextReplacement("2hollis human after all")
        awaitState(45000) { !model.search.value.loading && model.search.value.hits.isNotEmpty() }
        val original=checkNotNull(model.search.value.hits.first().track)
        Assert.assertEquals("Human After All",original.title)
        Assert.assertEquals("2hollis",original.artist)
        awaitCover(original.id)
        ui.mainClock.advanceTimeBy(700)
        repeat(8) { Thread.sleep(100); ui.waitForIdle(); ui.mainClock.advanceTimeBy(160) }
        capture("live-match")
        ui.onNodeWithText("Выбрать версию").performClick()
        ui.onNodeWithTag("recordings-sheet").assertIsDisplayed()
        val alternate=model.search.value.hits.mapNotNull { it.track }.first {
            !it.preview && it.title.contains("Human After All",true) && it.artist=="2hollis"
        }
        awaitState(35000) { ui.onAllNodesWithTag("version-"+alternate.id).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasTestTag("version-"+alternate.id) and hasText("Другая длительность")).assertIsDisplayed()
        ui.mainClock.advanceTimeBy(800)
        capture("live-versions",sheet=true)
        ui.onNodeWithTag("version-"+alternate.id).performClick()
        awaitState(6000) { model.player.now.value.track?.id==alternate.id }
        awaitState(45000) { kotlinx.coroutines.runBlocking { model.audio.used() }>0 || model.player.now.value.error!=null }
        Assert.assertTrue("Selected recording did not return audio",kotlinx.coroutines.runBlocking { model.audio.used() }>0)
        println("Manual recording ${alternate.id}, ${alternate.duration} ms, cached audio ${kotlinx.coroutines.runBlocking { model.audio.used() }} bytes")
    }

    @Test @LiveNetwork fun liveHomeAndPlayback() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online"))
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        awaitState(60000) { !model.feed.value.loading }
        Assert.assertTrue("No tracks in SoundCloud chart",model.feed.value.items.size > 2)
        awaitState(10000) { model.daily.value.isNotEmpty() }
        val lead=model.daily.value.first()
        if(lead.art.isNotBlank()) awaitCover(lead.id)
        ui.mainClock.advanceTimeBy(1200)
        ui.waitForIdle()
        repeat(20) { Thread.sleep(150); ui.waitForIdle(); ui.mainClock.advanceTimeBy(80) }
        capture("live-home")
        ui.onNodeWithContentDescription("Настройки волны").performClick()
        capture("live-filters")
        ui.onNodeWithContentDescription("Настройки волны").performClick()
        ui.onNodeWithContentDescription(ui.activity.getString(app.regalia.R.string.start_wave)).performClick()
        awaitState(5000) { model.player.now.value.track != null }
        val song = model.player.now.value.track!!
        ui.onAllNodesWithText(song.title).onLast().performClick()
        ui.onAllNodesWithContentDescription("Позиция воспроизведения").onLast().assertIsDisplayed()
        awaitState(25000) { model.wave.value.isNotEmpty() }
        awaitState(45000) { kotlinx.coroutines.runBlocking { model.audio.used() } > 0 || model.player.now.value.error != null }
        ui.waitForIdle()
        repeat(12) { Thread.sleep(100); ui.waitForIdle(); ui.mainClock.advanceTimeBy(120) }
        capture("live-player")
        statusInset(49)
        ui.onNodeWithTag("player-scroll").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,363f) }
        ui.mainClock.advanceTimeBy(900)
        capture("live-scrolled")
        ui.onNodeWithTag("player-scroll").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,-1000f) }
        ui.mainClock.advanceTimeBy(800)
        Assert.assertTrue("No audio data cached",kotlinx.coroutines.runBlocking { model.audio.used() } > 0)
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        capture("live-playing")
        ui.onNodeWithContentDescription("Оформление").performClick()
        ui.onNodeWithTag("style-spotify").performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(8000) { model.look.value.mode=="spotify" && ui.onAllNodesWithText("Микс дня").fetchSemanticsNodes().isNotEmpty() }
        repeat(24) { Thread.sleep(110); ui.waitForIdle(); ui.mainClock.advanceTimeBy(220) }
        capture("live-spotify")
    }

    private fun statusInset(dp: Int = 48) {
        ui.runOnIdle {
            val root=ui.activity.window.decorView
            val top=(dp*root.resources.displayMetrics.density).toInt()
            val insets=android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.statusBars(),android.graphics.Insets.of(0,top,0,0))
                .setVisible(android.view.WindowInsets.Type.statusBars(),true).build()
            root.dispatchApplyWindowInsets(insets)
        }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers="ru-rRU-w384dp-h790dp-xhdpi")
    fun playerScrollUnderStatusBar() {
        val songs = listOf("Human After All","Betrayal","Daisy","My One And Only").mapIndexed { i,title ->
            Track("sc:"+(i+1),title,"2hollis","https://soundcloud.com/test/"+i,duration=217167)
        }
        ui.runOnIdle {
            val model=ViewModelProvider(ui.activity)[MusicViewModel::class.java]
            model.player.now.value=Now(songs,playing=true)
            model.player.position.value=Position(74000,217167)
        }
        statusInset()
        ui.onAllNodesWithText(songs.first().title).onLast().performClick()
        ui.mainClock.advanceTimeBy(600)
        ui.onNodeWithContentDescription("Свернуть плеер").assertIsDisplayed()
        val top=ui.onNodeWithContentDescription("Свернуть плеер").fetchSemanticsNode().boundsInRoot.top
        Assert.assertTrue("Status bar inset missing, top=$top",top>=90f)
        capture("inset-before")
        ui.onNodeWithTag("player-scroll").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,184f) }
        ui.mainClock.advanceTimeBy(800)
        capture("inset-after")
        val renderNode=android.graphics.RenderNode("player-status-glass")
        ui.runOnIdle {
            val view=ui.activity.window.decorView
            renderNode.setPosition(0,0,view.width,view.height)
            val canvas=renderNode.beginRecording(view.width,view.height)
            try {
                Assert.assertTrue(canvas.isHardwareAccelerated)
                view.draw(canvas)
            } finally { renderNode.endRecording() }
            Assert.assertTrue(renderNode.hasDisplayList())
        }
        val moved=ui.onNodeWithContentDescription("Свернуть плеер").fetchSemanticsNode().boundsInRoot.top
        Assert.assertTrue("Player did not scroll ($top / $moved)",moved<top)
        ui.onNodeWithTag("player-scroll").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f,-500f) }
        ui.mainClock.advanceTimeBy(800)
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        ui.onNodeWithContentDescription("Главная").assertIsDisplayed()
    }

    @Test fun opensPlayerWithTrack() {
        val song = Track("sc:42","Night Drive","Regalia","https://soundcloud.com/regalia/night",duration=224000)
        ui.runOnIdle {
            val model = ViewModelProvider(ui.activity)[MusicViewModel::class.java]
            model.player.now.value = Now(listOf(song),playing=true)
            model.player.position.value = Position(92000,224000)
        }
        ui.onAllNodesWithText(song.title).onLast().performClick()
        ui.onAllNodesWithContentDescription("Позиция воспроизведения").onLast().assertIsDisplayed()
        Thread.sleep(450)
        ui.mainClock.advanceTimeBy(1500)
        ui.waitForIdle()
        capture("player")
        ui.onAllNodesWithContentDescription("Таймер сна").onLast().performClick()
        ui.onNodeWithText("До конца трека").assertIsDisplayed()
    }
}
