package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.WindowInsets
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import app.regalia.data.CrossfadeMode
import app.regalia.data.MixRow
import app.regalia.data.SpotifyWebSession
import app.regalia.domain.DjSetBlock
import app.regalia.domain.DjSetKind
import app.regalia.domain.Hit
import app.regalia.domain.Kind
import app.regalia.domain.Source
import app.regalia.domain.SpotifyPlaylistSummary
import app.regalia.domain.SpotifyProfile
import app.regalia.domain.Track
import app.regalia.domain.TrackMixProfile
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveReason
import app.regalia.domain.json
import app.regalia.playback.Now
import app.regalia.playback.Position
import app.regalia.playback.SmartMixState
import app.regalia.playback.TransitionStyle
import app.regalia.ui.DjUiState
import app.regalia.ui.Feed
import app.regalia.ui.MusicViewModel
import app.regalia.ui.SearchState
import app.regalia.ui.SpotifyOverviewState
import app.regalia.ui.WaveUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Generates real-interface Regalia 1.7.1 showcase screenshots with real Russian
 * and English SoundCloud tracks and their official 500x500 artwork.
 *
 * Run with:
 *   .\gradlew.bat testDebugUnitTest --tests app.regalia.ShowcaseScreenshotsTest '-Dregalia.showcase=true' --console=plain
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ru-rRU-w412dp-h892dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShowcaseScreenshotsTest {
    @get:Rule(order = 0) val session = BindPlayer()
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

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

    private fun settle(frames: Int = 18, stepMs: Long = 100L) {
        repeat(frames) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(stepMs)
            Thread.sleep(45)
        }
        ui.waitForIdle()
    }

    private fun statusInset(dp: Int = 34) {
        ui.runOnIdle {
            val root = ui.activity.window.decorView
            val top = (dp * root.resources.displayMetrics.density).toInt()
            val insets = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, top, 0, 0))
                .setVisible(WindowInsets.Type.statusBars(), true)
                .build()
            root.dispatchApplyWindowInsets(insets)
        }
        ui.waitForIdle()
    }

    private fun capture(name: String) {
        val dir = File("build/screenshots/showcase").apply { mkdirs() }
        val bitmap = ui.runOnIdle {
            val view = ui.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            bmp
        }
        val targetWidth = 824
        val targetHeight = (bitmap.height.toLong() * targetWidth / bitmap.width).toInt()
        File(dir, "$name.png").outputStream().use {
            Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun awaitCover(id: String) {
        awaitState(15_000) {
            ui.onAllNodesWithTag("loaded-cover-$id", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun downloadRealCovers(urls: Map<String, String>): Map<String, String> {
        val dir = File(ui.activity.cacheDir, "real_showcase_art").apply { mkdirs() }
        val out = linkedMapOf<String, String>()
        urls.forEach { (key, url) ->
            val ext = if (url.substringBefore('?').endsWith(".png", ignoreCase = true)) "png" else "jpg"
            val file = File(dir, "$key.$ext")
            var ok = file.exists() && file.length() > 1024L
            var lastError: Throwable? = null
            if (!ok) {
                repeat(3) { attempt ->
                    if (ok) return@repeat
                    if (attempt > 0) Thread.sleep(700L)
                    runCatching {
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", "Mozilla/5.0")
                            .build()
                        http.newCall(req).execute().use { resp ->
                            check(resp.isSuccessful) { "HTTP ${resp.code} for $url" }
                            val bytes = checkNotNull(resp.body?.bytes()) { "Empty body for $url" }
                            check(bytes.size > 1024) { "Cover too small (${bytes.size} bytes) for $url" }
                            file.writeBytes(bytes)
                            ok = true
                        }
                    }.onFailure { lastError = it }
                }
            }
            Assert.assertTrue("Failed to download cover '$key' from $url: ${lastError?.message}", ok)
            out[key] = file.toURI().toString()
        }
        return out
    }

    @Test fun generateShowcase() {
        Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.showcase"))

        val coverUrls = linkedMapOf(
            "jeans" to "https://i1.sndcdn.com/artworks-my2hN5wVoAxZnASJ-mKN8BA-t500x500.jpg",
            "babylon" to "https://i1.sndcdn.com/artworks-oyhPyT8tUH8eRpwF-ezDc1A-t500x500.jpg",
            "oneway" to "https://i1.sndcdn.com/artworks-oWMAtjlgsrmMqddw-y3r6Gw-t500x500.jpg",
            "otravlen" to "https://i1.sndcdn.com/artworks-rHDPoz0FWMRkZlnC-vLyPiQ-t500x500.jpg",
            "crush" to "https://i1.sndcdn.com/artworks-aygAPGioTUcO-0-t500x500.jpg",
            "snow" to "https://i1.sndcdn.com/artworks-ssFkdLX3QRJH-0-t500x500.jpg",
            "pharaoh" to "https://i1.sndcdn.com/artworks-000355874625-u00fas-t500x500.jpg",
            "heronwater" to "https://i1.sndcdn.com/artworks-6FiVZ4yBlQ9BdXg2-JUu0Sg-t500x500.jpg",
            "saluki" to "https://i1.sndcdn.com/artworks-97dMX7LqxDis-0-t500x500.jpg",
            "thug" to "https://i1.sndcdn.com/artworks-NOThi9eyDo2d5ACn-TvLCJw-t500x500.jpg",
            "tdd" to "https://i1.sndcdn.com/artworks-omAnbaoVyB9AtCjH-K3UHdA-t500x500.jpg",
            "poster" to "https://i1.sndcdn.com/artworks-KnGklXWu8hzpUDIU-QzVpdQ-t500x500.jpg",
            "park" to "https://i1.sndcdn.com/artworks-cBK3fTjDQ7Rzu06G-2OzCiQ-t500x500.jpg",
            "bladee" to "https://i1.sndcdn.com/artworks-000464626980-twkwg7-t500x500.jpg",
            "madk1d" to "https://i1.sndcdn.com/artworks-kXOQozMfAIWh3Ee4-HujXpw-t500x500.png"
        )
        val arts = downloadRealCovers(coverUrls)
        fun art(key: String) = arts.getValue(key)

        val jeans = Track("sc:1650888186", "jeans", "2hollis", "https://soundcloud.com/2hollis/jeans", art("jeans"), 181_000L, verified = true)
        val oneWay = Track("sc:2402609709", "one way ticket", "ONDA ANDAR", "https://soundcloud.com/ondaandar/one-way-ticket", art("oneway"), 140_000L, verified = true)
        val babylon = Track("sc:2394060708", "BABYLON", "Kai Angel & 9mice", "https://soundcloud.com/kaiangel9mice/babylon", art("babylon"), 144_000L, verified = true)
        val otravlen = Track("sc:1394352163", "ОТРАВЛЕН ТОБОЙ (feat. Kai Angel)", "9mice", "https://soundcloud.com/9mice/otravlen-toboy", art("otravlen"), 130_000L, verified = true)
        val pharaoh = Track("sc:452811204", "На Луне", "PHARAOH", "https://soundcloud.com/pharaoh/na-lune", art("pharaoh"), 166_000L, verified = true)
        val snow = Track("sc:2210907725", "Under Your Spell", "Snow Strippers", "https://soundcloud.com/snowstrippers/under-your-spell", art("snow"), 218_000L, verified = true)
        val heronwater = Track("sc:1627936050", "2 часа ночи", "Heronwater", "https://soundcloud.com/h3ronwat3r/2-chasa-nochi", art("heronwater"), 144_000L, verified = true)
        val crush = Track("sc:1802327166", "crush", "2hollis", "https://soundcloud.com/2hollis/crush", art("crush"), 146_000L, verified = true)
        val saluki = Track("sc:2347424675", "homecoming", "SALUKI", "https://soundcloud.com/saluki/homecoming", art("saluki"), 167_000L, verified = true)
        val thug = Track("sc:1655386899", "Sladki Snov Rapper 2", "FRIENDLY THUG 52 NGG", "https://soundcloud.com/thugnamedfriendly/sladki-snov-rapper-2", art("thug"), 137_000L, verified = true)
        val tdd = Track("sc:1498640227", "Демоны", "Три дня дождя", "https://soundcloud.com/tri-dnya-dozhdyassss/demony", art("tdd"), 205_000L, verified = true)
        val poster = Track("sc:1496403421", "poster boy", "2hollis", "https://soundcloud.com/2hollis/poster-boy", art("poster"), 121_000L, verified = true)
        val park = Track("sc:2422538724", "park music", "ONDA ANDAR", "https://soundcloud.com/ondaandar/park-music", art("park"), 136_000L, verified = true)
        val bladee = Track("sc:551284596", "BE NICE TO ME", "BLADEE", "https://soundcloud.com/bladee/be-nice-to-me", art("bladee"), 127_000L, verified = true)
        val madk1d = Track("sc:2059349468", "супермаркет", "madk1d", "https://soundcloud.com/madk1d9/f15d440a-0a38-47f9-be7f-bb78c746ef88", art("madk1d"), 118_000L, verified = true)

        val tracks = listOf(jeans, oneWay, babylon, otravlen, pharaoh, snow, heronwater, crush, saluki, thug, tdd, poster, park, bladee, madk1d)
        val hiphopTracks = listOf(babylon, otravlen, thug, heronwater, pharaoh, saluki, oneWay, jeans, madk1d)
        val searchResults = listOf(jeans, crush, poster, oneWay, babylon, snow, bladee)

        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[MusicViewModel::class.java] }
        val store = session.playerService.library

        statusInset(34)

        runBlocking {
            tracks.forEach { store.remember(it) }
            listOf(jeans, oneWay, babylon, otravlen, pharaoh, snow, crush, tdd).forEach { store.like(it) }
            listOf(jeans, babylon, oneWay, pharaoh, heronwater).forEach { store.downloaded(it.id, true) }
            listOf(tdd, saluki, heronwater, snow, babylon, jeans).forEach { store.played(it) }
            // Save playlists directly in Room to avoid emitting creation snackbars into screenshots.
            val mixes = listOf(
                "mix-night" to ("Ночной вайб" to listOf(pharaoh, heronwater, saluki, tdd)),
                "mix-2hollis" to ("2hollis & hyperpop" to listOf(crush, jeans, poster, snow)),
                "mix-viperr" to ("VIPERR / андеграунд" to listOf(babylon, otravlen, oneWay, park)),
                "mix-ru" to ("Русское на репите" to listOf(tdd, thug, madk1d, pharaoh))
            )
            mixes.forEach { (id, pair) ->
                store.dao.save(MixRow(id, pair.first, json.encodeToString(pair.second.map(Track::id))))
            }
            val nowTs = System.currentTimeMillis()
            listOf(
                Triple(jeans, 128f, "8A"),
                Triple(babylon, 130f, "9A"),
                Triple(oneWay, 126f, "8A"),
                Triple(snow, 132f, "9A"),
                Triple(crush, 128f, "8B"),
                Triple(pharaoh, 124f, "7A")
            ).forEach { (t, bpm, camelot) ->
                store.saveMixProfile(
                    TrackMixProfile(
                        trackId = t.id,
                        bpm = bpm,
                        bpmConfidence = 0.92f,
                        camelot = camelot,
                        keyConfidence = 0.85f,
                        loudnessRmsDb = -10.5f,
                        analyzedAt = nowTs
                    )
                )
            }
        }

        awaitState(8_000) {
            model.library.value.mixes.size >= 4 &&
                model.library.value.likes.size >= 8 &&
                model.mixProfiles.value.size >= 6
        }

        fun setPositionAndCapture(name: String, elapsedMs: Long, durationMs: Long) {
            ui.runOnIdle { model.player.position.value = Position(elapsedMs, durationMs) }
            ui.waitForIdle()
            capture(name)
        }

        ui.runOnIdle {
            model.feed.value = Feed("all-music", tracks, loading = false)
            model.daily.value = listOf(jeans, babylon, oneWay, pharaoh, snow, heronwater, tdd, crush)
            val mixMap = mapOf(
                "drive" to listOf(babylon, otravlen, oneWay, jeans),
                "pulse" to listOf(snow, crush, poster, jeans),
                "rap" to listOf(thug, heronwater, saluki, pharaoh),
                "calm" to listOf(tdd, saluki, park, bladee),
                "hiphoprap" to hiphopTracks,
                "electronic" to listOf(jeans, snow, crush, poster, oneWay, park),
                "pop" to listOf(crush, tdd, jeans, saluki),
                "rock" to listOf(tdd, pharaoh, babylon, poster),
                "danceedm" to listOf(snow, jeans, madk1d, crush),
                "indie" to listOf(park, bladee, saluki, oneWay)
            )
            mixMap.forEach { (key, list) ->
                val state = model.mixState(key) as MutableStateFlow<Feed>
                state.value = Feed(key, list, loading = false)
            }
            model.player.now.value = Now(tracks, index = 0, playing = true)
            model.player.position.value = Position(74_000L, 181_000L)
        }

        // 1. Home (WaveDeck) — 2hollis - jeans
        awaitCover(jeans.id)
        settle(22, 110)
        setPositionAndCapture("home", 74_000L, 181_000L)

        // 2. Full-screen Player (DesktopPlayer) — 2hollis - jeans
        ui.onAllNodesWithText("jeans").onLast().performClick()
        ui.onAllNodesWithContentDescription("Свернуть плеер").fetchSemanticsNodes().let {
            if (it.isEmpty()) {
                ui.onAllNodesWithContentDescription("Открыть плеер").onLast().performClick()
            }
        }
        awaitState(5_000) { ui.onAllNodesWithContentDescription("Свернуть плеер").fetchSemanticsNodes().isNotEmpty() }
        settle(20, 110)
        setPositionAndCapture("player", 74_000L, 181_000L)

        // Collapse player
        ui.onNodeWithContentDescription("Свернуть плеер").performClick()
        settle(12, 100)

        // 3. Aura / My Wave screen — ONDA ANDAR - one way ticket
        ui.runOnIdle {
            model.player.waveActive.value = true
            model.player.now.value = Now(listOf(oneWay, babylon, jeans, pharaoh, snow), index = 0, playing = true)
            model.player.position.value = Position(58_000L, 140_000L)
            model.waveState.value = WaveUiState(
                config = WaveConfig(mood = TrackMood.NIGHT, character = WaveCharacter.UNFAMILIAR),
                reasons = mapOf(oneWay.id to WaveReason.SimilarTo("jeans", "2hollis"))
            )
        }
        ui.onNode(hasContentDescription("Аура") and isSelectable()).performClick()
        awaitState(5_000) { ui.onAllNodesWithText("one way ticket").fetchSemanticsNodes().isNotEmpty() }
        settle(24, 120)
        setPositionAndCapture("wave", 58_000L, 140_000L)

        // Back from Aura & restore default queue
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)

        // 3b. DJ & Pro AutoMix screen
        val djTracks = listOf(jeans, babylon, oneWay, snow, crush)
        ui.runOnIdle {
            model.player.waveActive.value = false
            model.player.djActive.value = true
            model.player.now.value = Now(djTracks, index = 0, playing = true)
            model.player.position.value = Position(74_000L, 181_000L)
            model.player.smartMixState.value = SmartMixState(
                active = true,
                mode = CrossfadeMode.CLUB_DJ,
                progress = 0.42f,
                fromTitle = jeans.title,
                toTitle = babylon.title,
                bassSwap = true,
                armed = true,
                style = TransitionStyle.BEATMATCH_BASS_SWAP,
                fromBpm = 128,
                toBpm = 130,
                fromCamelot = "8A",
                toCamelot = "9A",
                beatMatched = true
            )
            model.djState.value = DjUiState(
                loading = false,
                currentSet = DjSetBlock(
                    id = "set-1",
                    setNumber = 1,
                    kind = DjSetKind.CURRENT_VIBE,
                    title = "Ночной гиперпоп и андеграунд",
                    commentary = "Собрал плотный сет по твоим последним лайкам: 2hollis, Kai Angel и Snow Strippers с гармоничным сведением.",
                    tracks = djTracks,
                    bpmSummary = "126–132 BPM"
                ),
                upcomingSet = DjSetBlock(
                    id = "set-2",
                    setNumber = 2,
                    kind = DjSetKind.FRESH_DISCOVERY,
                    title = "Свежие открытия в темпе",
                    commentary = "",
                    tracks = listOf(pharaoh, heronwater, saluki, tdd),
                    bpmSummary = "120–126 BPM"
                ),
                autoMixEnabled = true
            )
        }
        ui.onNodeWithText("DJ").performClick()
        awaitState(5_000) { ui.onAllNodesWithText("Ночной гиперпоп и андеграунд").fetchSemanticsNodes().isNotEmpty() }
        settle(22, 110)
        setPositionAndCapture("dj", 74_000L, 181_000L)

        // Back from DJ & restore default queue
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)
        ui.runOnIdle {
            model.player.djActive.value = false
            model.player.smartMixState.value = SmartMixState()
            model.djState.value = DjUiState()
            model.player.now.value = Now(tracks, index = 0, playing = true)
            model.player.position.value = Position(74_000L, 181_000L)
        }

        // 4. Search tab (FeaturedMixes + Bento GenreTiles)
        ui.onNode(hasContentDescription("Поиск") and isSelectable()).performClick()
        awaitState(10_000) {
            ui.onAllNodes(hasTestTag("loaded-cover-" + jeans.id) and hasAnyAncestor(hasTestTag("featured-mixes")), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        settle(20, 110)
        setPositionAndCapture("search", 74_000L, 181_000L)

        // 5. Genre detail (Hip-Hop with Russian & English tracks)
        ui.onNodeWithTag("genre-hiphoprap").performClick()
        awaitCover(babylon.id)
        settle(20, 110)
        setPositionAndCapture("genre", 74_000L, 181_000L)
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)

        // 6. Search Results — "2hollis"
        ui.runOnIdle {
            model.search.value = SearchState(
                query = "2hollis",
                source = Source.SC,
                kind = Kind.TRACK,
                hits = searchResults.map {
                    Hit(id = it.id, name = it.title, by = it.artist, art = it.art, url = it.url, source = Source.SC, kind = Kind.TRACK, track = it, verified = it.verified)
                },
                loading = false
            )
        }
        awaitState(8_000) { ui.onAllNodesWithText("Лучшее совпадение").fetchSemanticsNodes().isNotEmpty() }
        settle(20, 110)
        setPositionAndCapture("results", 74_000L, 181_000L)
        ui.runOnIdle { model.search.value = SearchState() }
        settle(8, 80)

        // 7. Library (populated 2-column playlist grid)
        ui.onNodeWithContentDescription("Медиатека").performClick()
        awaitCover(pharaoh.id)
        settle(22, 110)
        setPositionAndCapture("library", 74_000L, 181_000L)

        // 8. Spotify Import
        ui.runOnIdle {
            model.spotify.saveSession(SpotifyWebSession(accessToken = "demo_token_1234567890", cookies = "sp_dc=demo"))
            model.spotify.updateProfile("Spotify", "demo")
            model.spotifyOverview.value = SpotifyOverviewState(
                loading = false,
                profile = SpotifyProfile(id = "demo", displayName = "Spotify"),
                items = listOf(
                    SpotifyPlaylistSummary("likes", "Любимые треки", "", 184, isLiked = true),
                    SpotifyPlaylistSummary("sp1", "Ночной город", "Spotify", 47, art("pharaoh")),
                    SpotifyPlaylistSummary("sp2", "2hollis & электроника", "Spotify", 38, art("crush")),
                    SpotifyPlaylistSummary("sp3", "Русский плейлист", "Spotify", 62, art("tdd")),
                    SpotifyPlaylistSummary("sp4", "В дорогу", "Spotify", 29, art("oneway"))
                )
            )
        }
        ui.onNodeWithText("Spotify").performClick()
        awaitState(8_000) { ui.onAllNodesWithText("Ночной город").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("Любимые треки").onLast().performClick()
        ui.onAllNodesWithText("Ночной город").onLast().performClick()
        ui.onAllNodesWithText("2hollis & электроника").onLast().performClick()
        settle(20, 110)
        setPositionAndCapture("spotify-import", 74_000L, 181_000L)
        ui.onNodeWithContentDescription("Назад").performClick()
        settle(12, 100)
        ui.runOnIdle { model.spotify.signOut() }

        // 9. Appearance editor
        ui.onNode(hasContentDescription("Главная") and isSelectable()).performClick()
        settle(10, 90)
        ui.onNodeWithContentDescription("Оформление").performClick()
        awaitState(6_000) { ui.onAllNodesWithText("Стиль интерфейса").fetchSemanticsNodes().isNotEmpty() }
        settle(18, 100)
        capture("appearance")

        // 10. SoundCloud / Wave style theme (classic showcase variant)
        ui.onNodeWithTag("style-spotify").performClick()
        ui.onNodeWithText("Применить").performClick()
        awaitState(10_000) { model.look.value.mode == "spotify" && ui.onAllNodesWithText("Для тебя").fetchSemanticsNodes().isNotEmpty() }
        settle(24, 120)
        setPositionAndCapture("spotify", 74_000L, 181_000L)
    }
}
