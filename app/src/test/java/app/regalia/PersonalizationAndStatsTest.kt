package app.regalia

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import app.regalia.data.Library
import app.regalia.domain.*
import app.regalia.ui.AuraPalette
import app.regalia.ui.renderWrappedCardBitmap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonalizationAndStatsTest {

    private val nowMs = 1_760_000_000_000L
    private val dayMs = 86_400_000L

    private val t1 = Track("sc:1", "Midnight Rush", "bleood", "https://soundcloud.com/a/1", duration = 180_000L, genre = "Hyperpop")
    private val t2 = Track("sc:2", "City Lights", "2hollis", "https://soundcloud.com/b/2", duration = 240_000L, genre = "Electronic")
    private val t3 = Track("sc:3", "Old Favorite", "Стрыкало", "https://soundcloud.com/c/3", duration = 200_000L, genre = "Rock")

    private val features = mapOf(
        t1.id to TrackFeatures(t1.id, listOf("night", "energetic"), "Hyperpop", emptyList(), bpm = 148, energy = 0.85f, analyzedAt = nowMs),
        t2.id to TrackFeatures(t2.id, listOf("night"), "Electronic", emptyList(), bpm = 124, energy = 0.7f, analyzedAt = nowMs),
        t3.id to TrackFeatures(t3.id, listOf("calm"), "Rock", emptyList(), bpm = 92, energy = 0.4f, analyzedAt = nowMs)
    )

    private val lib = Library(
        rows = listOf(
            LibraryTrack(t1, liked = nowMs - dayMs, lastPlay = nowMs - 3600_000L, plays = 5),
            LibraryTrack(t2, liked = nowMs - 2 * dayMs, lastPlay = nowMs - dayMs, plays = 3),
            LibraryTrack(t3, liked = nowMs - 20 * dayMs, lastPlay = 0L, plays = 0)
        )
    )

    @Test fun computeListeningStatsUsesEventsCalculatesStreakAndFallsBackToLegacyPlays() {
        val events = listOf(
            PlayEvent(t1.id, t1.artist, t1.genre, t1.duration, nowMs - 3600_000L),
            PlayEvent(t1.id, t1.artist, t1.genre, t1.duration, nowMs - 2 * 3600_000L),
            PlayEvent(t2.id, t2.artist, t2.genre, t2.duration, nowMs - dayMs),
            PlayEvent(t2.id, t2.artist, t2.genre, t2.duration, nowMs - 2 * dayMs),
            PlayEvent(t3.id, t3.artist, t3.genre, t3.duration, nowMs - 40 * dayMs)
        )

        val stats30 = computeListeningStats(StatsPeriod.DAYS_30, lib, events, features, nowMs)
        assertEquals(4, stats30.totalPlays)
        assertEquals(14L, stats30.totalMinutes) // (180+180+240+240)/60
        assertEquals(2, stats30.uniqueArtists)
        assertEquals(3, stats30.streakDays)
        assertEquals(136, stats30.avgBpm) // (148+148+124+124)/4
        assertEquals(TrackMood.NIGHT, stats30.moodBreakdown.first().first)
        assertEquals(14, stats30.dailyCounts.size)

        // Fallback when play_events is empty
        val fallback = computeListeningStats(StatsPeriod.ALL_TIME, lib, emptyList(), features, nowMs)
        assertEquals(8, fallback.totalPlays)
        assertEquals(t1.id, fallback.topTracks.first().first.id)
    }

    @Test fun evaluateSmartPlaylistFiltersByBpmMoodUnplayedAndSort() {
        val fast = evaluateSmartPlaylist(SmartRule(minBpm = 130, sortBy = "bpm_desc"), lib, emptyList(), emptyList(), features, nowMs)
        assertEquals(listOf(t1), fast)

        val night = evaluateSmartPlaylist(SmartRule(mood = "night"), lib, emptyList(), emptyList(), features, nowMs)
        assertEquals(setOf(t1.id, t2.id), night.map { it.id }.toSet())

        val unplayedLikes = evaluateSmartPlaylist(SmartRule(onlyLikes = true, unplayedOnly = true), lib, emptyList(), emptyList(), features, nowMs)
        assertEquals(listOf(t3), unplayedLikes)

        val search = evaluateSmartPlaylist(SmartRule(query = "2hollis"), lib, emptyList(), emptyList(), features, nowMs)
        assertEquals(listOf(t2), search)
    }

    @Test fun replayMixAndPersonalArtistRailRespectAffinityAndDislikes() {
        val replay = buildReplayMix(lib, dislikedIds = setOf(t2.id), nowMs = nowMs)
        assertTrue(replay.any { it.id == t1.id })
        assertTrue(replay.any { it.id == t3.id })
        assertFalse(replay.any { it.id == t2.id })

        val personalRail = buildPersonalArtistRail(lib, fallbackChart = emptyList())
        assertEquals("bleood", personalRail.first().artist)
        assertEquals(3, personalRail.size)

        val fallbackTrack = Track("sc:99", "Chart", "DJ", "https://soundcloud.com/x/y")
        val fallbackRail = buildPersonalArtistRail(Library(), fallbackChart = listOf(fallbackTrack))
        assertEquals(listOf(fallbackTrack), fallbackRail)
    }

    @Test fun renderWrappedCardBitmapGeneratesValidPoster() {
        val palette = AuraPalette(
            primary = Color(0xFF0066FF),
            secondary = Color(0xFF7B4DFF),
            accent = Color(0xFF66A3FF),
            bgTop = Color(0xFF0B132B),
            bgMid = Color(0xFF14171F),
            bgBottom = Color(0xFF0B0D12)
        )
        val summary = computeListeningStats(StatsPeriod.ALL_TIME, lib, emptyList(), features, nowMs)
        val cover = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(android.graphics.Color.rgb(20, 90, 220))
        }
        val bmp = renderWrappedCardBitmap(summary, "All time", "Night vibe", cover, palette)
        assertEquals(1080, bmp.width)
        assertEquals(1350, bmp.height)
        assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
        val unique = hashSetOf<Int>()
        for (y in 0 until bmp.height step 60) {
            for (x in 0 until bmp.width step 60) {
                unique.add(bmp.getPixel(x, y))
            }
        }
        assertTrue("Expected varied wrapped poster pixels, got ${unique.size}", unique.size > 4)
        bmp.recycle()
        cover.recycle()
    }
}
