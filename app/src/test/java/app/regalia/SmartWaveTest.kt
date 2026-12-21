package app.regalia

import app.regalia.domain.SmartWaveEngine
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveCandidate
import app.regalia.domain.WaveCharacter
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveFeedback
import app.regalia.domain.WaveReason
import app.regalia.domain.canonicalTrackKey
import app.regalia.domain.classifyTrackMoods
import app.regalia.domain.isEligibleWaveTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SmartWaveTest {
    private fun scTrack(
        id: String,
        title: String,
        artist: String,
        duration: Long = 180_000L,
        genre: String = "",
        tags: List<String> = emptyList(),
        plays: Long = 1_000L,
        preview: Boolean = false
    ) = Track(
        id = "sc:$id",
        title = title,
        artist = artist,
        url = "https://soundcloud.com/test/$id",
        duration = duration,
        genre = genre,
        tags = tags,
        plays = plays,
        preview = preview
    )

    private fun ytTrack(
        id: String,
        title: String,
        artist: String,
        duration: Long = 180_000L,
        plays: Long = 1_000L,
        musicCatalog: Boolean = true
    ) = Track(
        id = "yt:$id",
        title = title,
        artist = artist,
        url = "https://www.youtube.com/watch?v=$id",
        duration = duration,
        plays = plays,
        musicCatalog = musicCatalog
    )

    @Test
    fun classifiesAllSixMoodsAcrossBilingualSignalsAndBpm() {
        assertTrue(TrackMood.AGGRESSIVE in classifyTrackMoods("Murder Plot", "Kordhell", genre = "Drift Phonk", bpm = 148, energy = 0.9f))
        assertTrue(TrackMood.ENERGETIC in classifyTrackMoods("Club Rush", "DJ Nova", genre = "Dance", tags = listOf("workout"), bpm = 128, energy = 0.72f))
        assertTrue(TrackMood.HAPPY in classifyTrackMoods("Летнее солнце", "Sunny Band", genre = "Pop", tags = listOf("позитив", "summer"), bpm = 112))
        assertTrue(TrackMood.CALM in classifyTrackMoods("Quiet Rain", "Soft Piano", genre = "Ambient", tags = listOf("lofi", "chill"), bpm = 74, energy = 0.25f))
        assertTrue(TrackMood.SAD in classifyTrackMoods("Пустота (Slowed + Reverb)", "Sadboy", tags = listOf("грустный", "post-punk")))
        assertTrue(TrackMood.NIGHT in classifyTrackMoods("Neon Drive", "Midnight Rider", genre = "Synthwave", tags = listOf("ночной")))
    }

    @Test fun dailyChartTopUpCannotBringBackADislikedRecording() {
        val like=scTrack("1","Favourite","Artist One")
        val blocked=scTrack("2","Blocked Song","Other Artist")
        val duplicate=ytTrack("dup1234","Blocked Song (Official Audio)","Other Artist - Topic")
        val good=scTrack("3","New Song","Third Artist")
        val feedback=listOf(WaveFeedback(blocked.id,"other artist",-2,true,100L,blocked))
        val profile=SmartWaveEngine.buildTasteProfile(listOf(like),emptyList(),emptyList(),feedback,emptyMap())
        val mix=SmartWaveEngine.buildDailyMix(emptyList(),emptyList(),listOf(like),profile,
            emptyMap(),listOf(blocked,duplicate,good),123L)
        assertEquals(setOf(like.id,good.id),mix.map { it.id }.toSet())
    }

    @Test fun aHiddenRecordingCannotSeedEitherMixFromAnotherService() {
        val blocked=scTrack("2","Song","Artist")
        val copy=ytTrack("dup1234","Song (Official Audio)","Artist - Topic")
        val good=scTrack("3","New Song","Third Artist")
        val feedback=listOf(WaveFeedback(blocked.id,"artist",-2,true,100L,blocked))
        val likes=listOf(copy,good)
        val wave=SmartWaveEngine.selectSeeds(likes,likes,likes,feedback,WaveConfig(),emptyMap())
        val daily=SmartWaveEngine.selectDailySeeds(likes,feedback,emptyMap(),123L)
        assertEquals(listOf(good),wave.map { it.first })
        assertEquals(listOf(good),daily.map { it.first })
    }

    @Test
    fun canonicalKeyMatchesAcrossPlatforms() {
        val yt = ytTrack("abc1234", "Blinding Lights (Official Audio)", "The Weeknd - Topic")
        val sc = scTrack("101", "The Weeknd - Blinding Lights", "The Weeknd")
        assertEquals(canonicalTrackKey(yt), canonicalTrackKey(sc))
    }

    @Test
    fun filtersOutIneligibleWaveTracks() {
        assertFalse(isEligibleWaveTrack(scTrack("1", "Preview", "Artist", preview = true)))
        assertFalse(isEligibleWaveTrack(scTrack("2", "Too Short", "Artist", duration = 20_000L)))
        assertFalse(isEligibleWaveTrack(scTrack("3", "Karaoke Version", "Artist")))
        assertFalse(isEligibleWaveTrack(ytTrack("vid1234", "Full Podcast Episode", "Host", musicCatalog = false)))
        assertTrue(isEligibleWaveTrack(scTrack("4", "Real Song", "Artist", duration = 200_000L)))
    }

    @Test
    fun dislikesExcludeCrossPlatformDuplicatesAndPenalizeArtist() {
        val dislikedSc = scTrack("10", "Bad Song", "Toxic Artist")
        val dislikedYtDuplicate = ytTrack("dup1234", "Bad Song (Official Audio)", "Toxic Artist - Topic")
        val otherByDislikedArtist = scTrack("11", "Another Song", "Toxic Artist")
        val goodSong = scTrack("12", "Great Song", "Great Artist")

        val feedback = listOf(
            WaveFeedback(
                trackId = dislikedSc.id,
                artistKey = "toxic artist",
                rating = -2,
                disliked = true,
                updatedAt = System.currentTimeMillis(),
                track = dislikedSc
            )
        )
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = emptyList(),
            frequent = emptyList(),
            feedback = feedback,
            features = emptyMap()
        )
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(dislikedSc, seedWeight = 5.0),
                WaveCandidate(dislikedYtDuplicate, seedWeight = 5.0),
                WaveCandidate(otherByDislikedArtist, seedWeight = 1.0),
                WaveCandidate(goodSong, seedWeight = 1.0)
            ),
            profile = profile,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 10,
            rng = Random(42)
        )

        val ids = picks.map { it.track.id }
        assertFalse(dislikedSc.id in ids)
        assertFalse(dislikedYtDuplicate.id in ids)
        assertEquals(goodSong.id, picks.first().track.id)
        assertTrue((profile.artistAffinity["toxic artist"] ?: 0.0) < 0.0)
    }

    @Test
    fun seedsBalanceYoutubeAndSoundCloudLikes() {
        val likes = listOf(
            ytTrack("yt11111", "Song 1", "Artist A"),
            ytTrack("yt22222", "Song 2", "Artist B"),
            ytTrack("yt33333", "Song 3", "Artist C"),
            scTrack("4", "Song 4", "Artist D")
        )
        val seeds = SmartWaveEngine.selectSeeds(
            likes = likes,
            recent = emptyList(),
            frequent = emptyList(),
            feedback = emptyList(),
            config = WaveConfig(),
            features = emptyMap(),
            count = 4
        )
        assertTrue(seeds.any { !it.first.sc })
        assertTrue(seeds.any { it.first.sc })
    }

    @Test
    fun moodConfigBoostsMatchingMoodAndPenalizesOpposingMood() {
        val calmTrack = scTrack("1", "Soft Ambient", "Calm Artist", genre = "Ambient", tags = listOf("chill"))
        val aggTrack = scTrack("2", "Heavy Phonk", "Rage Artist", genre = "Drift Phonk", tags = listOf("aggressive"))
        val features = mapOf(
            calmTrack.id to TrackFeatures(calmTrack.id, moods = listOf(TrackMood.CALM.id), genre = "Ambient"),
            aggTrack.id to TrackFeatures(aggTrack.id, moods = listOf(TrackMood.AGGRESSIVE.id), genre = "Drift Phonk")
        )
        val profile = SmartWaveEngine.buildTasteProfile(emptyList(), emptyList(), emptyList(), emptyList(), features)
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(calmTrack, seedWeight = 1.0),
                WaveCandidate(aggTrack, seedWeight = 1.0)
            ),
            profile = profile,
            config = WaveConfig(mood = TrackMood.AGGRESSIVE),
            features = features,
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(7)
        )
        assertEquals(aggTrack.id, picks.first().track.id)
    }

    @Test
    fun unfamiliarModeHidesLikedTracksAndPopularPrefersHighPlays() {
        val liked = scTrack("1", "Liked Track", "Fav Artist", plays = 500)
        val freshLow = scTrack("2", "Indie Gem", "New Artist", plays = 1_000)
        val freshHit = scTrack("3", "Mega Hit", "Pop Star", plays = 50_000_000)

        val profile = SmartWaveEngine.buildTasteProfile(listOf(liked), emptyList(), emptyList(), emptyList(), emptyMap())
        val unfamiliar = SmartWaveEngine.rankAndSample(
            candidates = listOf(WaveCandidate(liked), WaveCandidate(freshLow)),
            profile = profile,
            config = WaveConfig(character = WaveCharacter.UNFAMILIAR),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 5,
            rng = Random(1)
        )
        assertEquals(listOf(freshLow.id), unfamiliar.map { it.track.id })

        val popular = SmartWaveEngine.rankAndSample(
            candidates = listOf(WaveCandidate(freshLow), WaveCandidate(freshHit)),
            profile = profile,
            config = WaveConfig(character = WaveCharacter.POPULAR),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(1)
        )
        assertEquals(freshHit.id, popular.first().track.id)
    }

    @Test
    fun artistDiversityPreventsBackToBackSameArtist() {
        val a1 = scTrack("1", "A One", "Same Artist")
        val a2 = scTrack("2", "A Two", "Same Artist")
        val b1 = scTrack("3", "B One", "Other Artist")
        val c1 = scTrack("4", "C One", "Third Artist")

        val profile = SmartWaveEngine.buildTasteProfile(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(a1, seedWeight = 2.0),
                WaveCandidate(a2, seedWeight = 2.0),
                WaveCandidate(b1, seedWeight = 1.9),
                WaveCandidate(c1, seedWeight = 1.8)
            ),
            profile = profile,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 4,
            rng = Random(3)
        )
        assertTrue(picks[0].track.artist != picks[1].track.artist)
    }

    @Test
    fun injectsOccasionalSurpriseTracksForVarietyWhileRespectingDislikes() {
        val seed = scTrack("seed", "Seed Song", "Seed Artist")
        val similar = (1..10).map { i ->
            WaveCandidate(
                track = scTrack("sim$i", "Similar $i", "Sim Artist $i"),
                seedTrack = seed,
                seedWeight = 2.5
            )
        }
        val dislikedSurprise = scTrack("expBad", "Disliked Surprise", "Bad Exp Artist")
        val surprises = listOf(
            WaveCandidate(dislikedSurprise, seedWeight = 0.9, fromExploration = true),
            WaveCandidate(scTrack("exp1", "Wildcard 1", "Jazz Trio"), seedWeight = 0.9, fromExploration = true),
            WaveCandidate(scTrack("exp2", "Wildcard 2", "Funk Band"), seedWeight = 0.9, fromExploration = true),
            WaveCandidate(scTrack("exp3", "Wildcard 3", "Indie Duo"), seedWeight = 0.9, fromExploration = true)
        )
        val feedback = listOf(
            WaveFeedback(dislikedSurprise.id, "bad exp artist", -2, true, System.currentTimeMillis(), dislikedSurprise)
        )
        val profile = SmartWaveEngine.buildTasteProfile(listOf(seed), emptyList(), emptyList(), feedback, emptyMap())

        val defaultWave = SmartWaveEngine.rankAndSample(
            candidates = similar + surprises,
            profile = profile,
            config = WaveConfig(character = WaveCharacter.DEFAULT),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 10,
            rng = Random(11)
        )
        assertTrue(defaultWave.first().reason is WaveReason.SimilarTo)
        assertFalse(defaultWave.any { it.track.id == dislikedSurprise.id })
        val surpriseCount = defaultWave.count { it.reason == WaveReason.Surprise }
        assertTrue("Expected 1-2 surprise tracks in 10-track wave, got $surpriseCount", surpriseCount in 1..2)

        val familiarWave = SmartWaveEngine.rankAndSample(
            candidates = similar + surprises,
            profile = profile,
            config = WaveConfig(character = WaveCharacter.FAMILIAR),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 10,
            rng = Random(11)
        )
        assertFalse(familiarWave.any { it.reason == WaveReason.Surprise })
    }

    @Test
    fun dailyMixBalancesSimilarLikedAndVarietyWithoutChartSpam() {
        val likes = (1..8).map { i ->
            if (i % 2 == 0) ytTrack("ytlike$i", "Liked YT $i", "Fav Artist $i")
            else scTrack("sclike$i", "Liked SC $i", "Fav Artist $i")
        }
        val disliked = scTrack("bad1", "Bad Track", "Bad Artist")
        val similar = (1..25).map { i ->
            WaveCandidate(scTrack("sim$i", "Sim $i", "Sim Artist $i"), seedTrack = likes.first(), seedWeight = 2.0)
        } + WaveCandidate(disliked, seedTrack = likes.first(), seedWeight = 5.0)
        val variety = (1..6).map { i ->
            WaveCandidate(scTrack("var$i", "Var $i", "Var Artist $i"), seedWeight = 1.0, fromExploration = true)
        }
        val charts = (1..20).map { i -> scTrack("chart$i", "Chart Hit $i", "Random Chart $i") }
        val feedback = listOf(
            WaveFeedback(disliked.id, "bad artist", -2, true, System.currentTimeMillis(), disliked)
        )
        val profile = SmartWaveEngine.buildTasteProfile(likes, emptyList(), emptyList(), feedback, emptyMap())

        val mix = SmartWaveEngine.buildDailyMix(
            similarCandidates = similar,
            explorationCandidates = variety,
            likes = likes,
            profile = profile,
            features = emptyMap(),
            fallbackChart = charts,
            daySeed = 20261221L,
            count = 25
        )

        assertEquals(25, mix.size)
        val likedCount = mix.count { it.id.startsWith("yt:ytlike") || it.id.startsWith("sc:sclike") }
        val varCount = mix.count { it.id.startsWith("sc:var") }
        val simCount = mix.count { it.id.startsWith("sc:sim") }
        val chartCount = mix.count { it.id.startsWith("sc:chart") }

        assertEquals(0, chartCount)
        assertFalse(mix.any { it.id == disliked.id })
        assertEquals(4, likedCount)
        assertTrue("Expected 2-3 variety tracks, got $varCount", varCount in 2..3)
        assertTrue("Expected 18-19 similar tracks, got $simCount", simCount in 18..19)
    }

    @Test
    fun dailyMixIsDeterministicPerDayAndRotatesAcrossDays() {
        val likes = (1..10).map { i -> scTrack("l$i", "Like $i", "Artist $i") }
        val similar = (1..30).map { i -> WaveCandidate(scTrack("s$i", "Sim $i", "SimArtist $i"), seedTrack = likes.first()) }
        val profile = SmartWaveEngine.buildTasteProfile(likes, emptyList(), emptyList(), emptyList(), emptyMap())

        val day1a = SmartWaveEngine.buildDailyMix(similar, emptyList(), likes, profile, emptyMap(), emptyList(), 100L, 20)
        val day1b = SmartWaveEngine.buildDailyMix(similar, emptyList(), likes, profile, emptyMap(), emptyList(), 100L, 20)
        val day2 = SmartWaveEngine.buildDailyMix(similar, emptyList(), likes, profile, emptyMap(), emptyList(), 101L, 20)

        assertEquals(day1a.map(Track::id), day1b.map(Track::id))
        assertTrue(day1a.map(Track::id) != day2.map(Track::id))
    }

    @Test
    fun dailyMixFallsBackToChartsOnColdStart() {
        val charts = (1..15).map { i -> scTrack("c$i", "Chart $i", "Chart Artist $i") }
        val profile = SmartWaveEngine.buildTasteProfile(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        val mix = SmartWaveEngine.buildDailyMix(emptyList(), emptyList(), emptyList(), profile, emptyMap(), charts, 42L, 10)
        assertEquals(10, mix.size)
        assertTrue(mix.all { it.id.startsWith("sc:c") })
    }

    @Test
    fun seedsRotateAwayFromUsedAndBoostSessionPositiveTracks() {
        val likes = (1..10).map { i -> scTrack("l$i", "Like $i", "Artist $i") }
        val sessionTrack = scTrack("sess1", "Loved Now", "Session Artist")
        val used = likes.take(5).map { it.id }.toSet()
        val seeds = SmartWaveEngine.selectSeeds(
            likes = likes,
            recent = emptyList(),
            frequent = emptyList(),
            feedback = emptyList(),
            config = WaveConfig(),
            features = emptyMap(),
            count = 5,
            usedSeedIds = used,
            sessionSeeds = listOf(sessionTrack),
            rng = Random(42)
        )
        val ids = seeds.map { it.first.id }
        assertTrue("Session positive seed should be included", sessionTrack.id in ids)
        val freshCount = ids.count { it !in used }
        assertTrue("Expected at least 4 fresh seeds, got $freshCount ($ids)", freshCount >= 4)
    }

    @Test
    fun recencyCooldownAndSessionSkipSteeringSuppressRepeatedAndSkippedArtists() {
        val now = 1_700_000_000_000L
        val recentTrack = scTrack("r1", "Played Just Now", "Artist A")
        val skippedArtistTrack = scTrack("s1", "Other Track", "Skipped Artist")
        val freshTrack = scTrack("f1", "Fresh Gem", "Fresh Artist")
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = emptyList(),
            frequent = emptyList(),
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = now,
            recentPlayedAt = mapOf(canonicalTrackKey(recentTrack) to (now - 30 * 60_000L)),
            sessionSkippedArtists = mapOf("skipped artist" to 2)
        )
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(recentTrack, seedWeight = 2.0),
                WaveCandidate(skippedArtistTrack, seedWeight = 2.0),
                WaveCandidate(freshTrack, seedWeight = 1.0)
            ),
            profile = profile,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 3,
            rng = Random(7),
            nowMs = now
        )
        assertEquals(freshTrack.id, picks.first().track.id)
    }

    @Test
    fun defaultWaveCapsArtistRepetitionPerBatch() {
        val spam = (1..6).map { i -> WaveCandidate(scTrack("spam$i", "Spam $i", "Spam Artist"), seedWeight = 4.0) }
        val others = (1..10).map { i -> WaveCandidate(scTrack("ok$i", "Ok $i", "Artist $i"), seedWeight = 1.5) }
        val profile = SmartWaveEngine.buildTasteProfile(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        val picks = SmartWaveEngine.rankAndSample(
            candidates = spam + others,
            profile = profile,
            config = WaveConfig(character = WaveCharacter.DEFAULT),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 10,
            rng = Random(13)
        )
        val spamCount = picks.count { it.track.artist == "Spam Artist" }
        assertTrue("Expected at most 2 tracks from same artist in 10-track default wave, got $spamCount", spamCount <= 2)
    }

    @Test
    fun buildAuraPaletteStaysFaithfulToCoverColorsIncludingYellowAndMonochrome() {
        val darkInk = androidx.compose.ui.graphics.Color(0xFF121212)
        val lightInk = androidx.compose.ui.graphics.Color(0xFFF6F6F8)

        fun hueOf(c: androidx.compose.ui.graphics.Color): Float {
            val hsl = FloatArray(3)
            androidx.core.graphics.ColorUtils.RGBToHSL((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(), hsl)
            return hsl[0]
        }

        val red = app.regalia.ui.buildAuraPalette(
            swatches = listOf(floatArrayOf(8f, 0.82f, 0.50f) to 100),
            seed = "red-track",
            ink = darkInk,
            mood = null
        )
        val blue = app.regalia.ui.buildAuraPalette(
            swatches = listOf(floatArrayOf(220f, 0.82f, 0.50f) to 100),
            seed = "blue-track",
            ink = darkInk,
            mood = null
        )
        assertTrue("Red cover should dominate red channel", red.primary.red > red.primary.blue)
        assertTrue("Blue cover should dominate blue channel", blue.primary.blue > blue.primary.red)
        assertTrue("Background should follow cover warmth", red.bgMid.red > blue.bgMid.red)
        assertTrue("Background should follow cover coolness", blue.bgMid.blue > red.bgMid.blue)

        // Yellow cover must stay warm yellow/amber (never teleported to green!)
        val yellow = app.regalia.ui.buildAuraPalette(
            swatches = listOf(floatArrayOf(54f, 0.80f, 0.52f) to 100),
            seed = "yellow-track",
            ink = darkInk,
            mood = null
        )
        val yellowHue = hueOf(yellow.primary)
        val yellowBgHue = hueOf(yellow.bgTop)
        assertTrue("Yellow primary should stay warm yellow/amber (got $yellowHue)", yellowHue in 35f..70f)
        assertTrue("Yellow bgTop should stay warm amber (got $yellowBgHue)", yellowBgHue in 30f..72f)

        // Pure monochrome cover must stay neutral gray/silver, NOT random rainbow hues
        val mono = app.regalia.ui.buildAuraPalette(
            swatches = listOf(floatArrayOf(0f, 0.0f, 0.45f) to 100),
            seed = "mono-track",
            ink = darkInk,
            mood = null
        )
        val monoSpread = maxOf(mono.primary.red, mono.primary.green, mono.primary.blue) -
            minOf(mono.primary.red, mono.primary.green, mono.primary.blue)
        assertTrue("Monochrome cover should stay neutral, spread=$monoSpread", monoSpread < 0.08f)

        // 95% gray + 5% stray bright sticker must stay neutral (area-first weighting)
        val mostlyGray = app.regalia.ui.buildAuraPalette(
            swatches = listOf(
                floatArrayOf(0f, 0.0f, 0.30f) to 950,
                floatArrayOf(320f, 0.95f, 0.55f) to 50
            ),
            seed = "mostly-gray",
            ink = darkInk,
            mood = null
        )
        val graySpread = maxOf(mostlyGray.primary.red, mostlyGray.primary.green, mostlyGray.primary.blue) -
            minOf(mostlyGray.primary.red, mostlyGray.primary.green, mostlyGray.primary.blue)
        assertTrue("95% gray cover should stay neutral, spread=$graySpread", graySpread < 0.08f)

        // Light theme should stay light and readable
        val light = app.regalia.ui.buildAuraPalette(
            swatches = listOf(floatArrayOf(220f, 0.80f, 0.50f) to 100),
            seed = "light-track",
            ink = lightInk,
            mood = null
        )
        val lightLum = (light.bgTop.red + light.bgTop.green + light.bgTop.blue) / 3f
        assertTrue("Light theme aura bg should remain bright (got $lightLum)", lightLum > 0.70f)
    }
}
