package app.regalia

import app.regalia.domain.CamelotKey
import app.regalia.domain.DayPart
import app.regalia.domain.DjCandidate
import app.regalia.domain.DjRequestParser
import app.regalia.domain.DjSessionPlanner
import app.regalia.domain.DjSetKind
import app.regalia.domain.HarmonicOrdering
import app.regalia.domain.HarmonicRelation
import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMixProfile
import app.regalia.domain.TrackMood
import app.regalia.domain.isEligibleDjTrack
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class DjEngineTest {

    private fun track(id: String, artist: String): Track = Track(
        id = id,
        title = "Song $id",
        artist = artist,
        url = "https://soundcloud.com/$artist/$id",
        duration = 190_000L
    )

    @Test fun camelotRelationsWorkCorrectly() {
        val k8a = CamelotKey.parse("8A")!!
        assertEquals(HarmonicRelation.PERFECT, k8a.relationTo(CamelotKey.parse("8A")!!))
        assertEquals(HarmonicRelation.RELATIVE, k8a.relationTo(CamelotKey.parse("8B")!!))
        assertEquals(HarmonicRelation.NEIGHBOR, k8a.relationTo(CamelotKey.parse("7A")!!))
        assertEquals(HarmonicRelation.NEIGHBOR, k8a.relationTo(CamelotKey.parse("9A")!!))
        assertEquals(HarmonicRelation.ENERGY_BOOST, k8a.relationTo(CamelotKey.parse("10A")!!))
        assertEquals(HarmonicRelation.CLASH, k8a.relationTo(CamelotKey.parse("2A")!!))
        // Circular wrap 12A <-> 1A
        assertEquals(HarmonicRelation.NEIGHBOR, CamelotKey.parse("12A")!!.relationTo(CamelotKey.parse("1A")!!))
        assertNull(CamelotKey.parse("13A"))
    }

    @Test fun requestParserHandlesRussianAndEnglishPrompts() {
        val ru = DjRequestParser.parse("потяжелее в зал, фонк 135 бпм без слов")
        assertTrue(TrackMood.AGGRESSIVE in ru.moods)
        assertTrue(ru.genres.contains("phonk"))
        assertEquals(125, ru.targetBpmMin)
        assertEquals(145, ru.targetBpmMax)
        assertTrue(ru.instrumentalOnly)
        assertEquals(1, ru.energyDelta)

        val en = DjRequestParser.parse("late night synthwave like Kavinsky 110 bpm fresh")
        assertTrue(TrackMood.NIGHT in en.moods)
        assertTrue(en.genres.contains("synthwave"))
        assertEquals(100, en.targetBpmMin)
        assertEquals(120, en.targetBpmMax)
        assertTrue(en.artistHint?.contains("Kavinsky") == true)
        assertTrue(en.familiarBias < -0.5f)
    }

    @Test fun harmonicOrderingGroupsCompatibleBpmAndKey() {
        val t1 = track("1", "A")
        val t2 = track("2", "B")
        val t3 = track("3", "C")
        val profiles = mapOf(
            "1" to TrackMixProfile("1", bpm = 124f, bpmConfidence = 0.9f, camelot = "8A", introEnergy = 0.4f, outroEnergy = 0.5f, analyzedAt = 1L),
            "2" to TrackMixProfile("2", bpm = 92f, bpmConfidence = 0.9f, camelot = "2A", introEnergy = 0.8f, outroEnergy = 0.8f, analyzedAt = 1L),
            "3" to TrackMixProfile("3", bpm = 126f, bpmConfidence = 0.9f, camelot = "9A", introEnergy = 0.55f, outroEnergy = 0.6f, analyzedAt = 1L)
        )
        val ordered = HarmonicOrdering.orderForDjMix(listOf(t1, t2, t3), emptyMap(), profiles, startTrack = t1)
        assertEquals(listOf("1", "3", "2"), ordered.map(Track::id))
    }

    @Test fun sessionPlannerRotatesWithoutImmediateRepeatsAndLocalizes() {
        val history = mutableListOf<DjSetKind>()
        val rng = Random(42)
        repeat(8) {
            val next = DjSessionPlanner.nextSetKind(
                history = history,
                hasLikes = true,
                hasForgotten = true,
                hasTopArtists = true,
                rng = rng
            )
            if (history.isNotEmpty()) assertNotEquals(history.last(), next)
            history += next
        }
        val (ruTitle, ruBody) = DjSessionPlanner.buildHostCopy(
            DjSetKind.FORGOTTEN_LIKES, isRussian = true, artistName = null,
            dayPart = DayPart.NIGHT, mood = TrackMood.NIGHT, bpmSummary = "122 BPM",
            prompt = null, setNumber = 2, rng = Random(1)
        )
        assertTrue(ruTitle.isNotBlank() && ruBody.contains("122 BPM"))

        val (enTitle, enBody) = DjSessionPlanner.buildHostCopy(
            DjSetKind.USER_REQUEST, isRussian = false, artistName = null,
            dayPart = DayPart.DAY, mood = TrackMood.ENERGETIC, bpmSummary = "130 BPM",
            prompt = "gym hype", setNumber = 3, rng = Random(1)
        )
        assertTrue(enTitle.isNotBlank() && enBody.contains("gym hype"))
    }

    @Test fun djEligibilityRejectsJunkVersionsAndBadDurations() {
        val clean = track("clean", "Artist").copy(title = "Midnight Drive", duration = 195_000L)
        assertTrue(isEligibleDjTrack(clean))

        assertFalse(isEligibleDjTrack(clean.copy(title = "Midnight Drive (Slowed + Reverb)")))
        assertFalse(isEligibleDjTrack(clean.copy(title = "Midnight Drive (Sped Up)")))
        assertFalse(isEligibleDjTrack(clean.copy(title = "Midnight Drive (Live)")))
        assertFalse(isEligibleDjTrack(clean.copy(title = "Midnight Drive (Cover)")))
        assertFalse(isEligibleDjTrack(clean.copy(title = "Midnight Drive Karaoke")))
        assertFalse(isEligibleDjTrack(clean.copy(title = "Dark Phonk Type Beat")))
        assertFalse(isEligibleDjTrack(clean.copy(duration = 30_000L)))
        assertFalse(isEligibleDjTrack(clean.copy(duration = 600_000L)))

        val remix = clean.copy(title = "Midnight Drive (Club Remix)")
        assertFalse(isEligibleDjTrack(remix))
        assertTrue(isEligibleDjTrack(remix, allowRemix = true))
        assertTrue(isEligibleDjTrack(clean.copy(title = "Midnight Drive (Slowed)"), allowSlowSpeed = true))
    }

    @Test fun selectAndOrderSetClustersSimilarBpmKeyAndMoodAroundAnchor() {
        val anchor = track("anchor", "Kaito").copy(title = "Neon Pulse", genre = "electronic")
        val goodFam1 = track("fam1", "Rina").copy(title = "Night Runner", genre = "electronic")
        val goodFam2 = track("fam2", "Sora").copy(title = "Laser Haze", genre = "electronic")
        val badFam = track("fam_bad", "FolkGuy").copy(title = "Sleepy Acoustic Piano", genre = "acoustic")
        val goodDisc1 = track("disc1", "Vex").copy(title = "Chrome Beat", genre = "electronic")
        val goodDisc2 = track("disc2", "Miro").copy(title = "Turbo Groove", genre = "electronic")
        val badDisc = track("disc_bad", "Speedster").copy(title = "Extreme Metal", genre = "metal")

        val features = mapOf(
            "anchor" to TrackFeatures("anchor", moods = listOf("energetic"), genre = "electronic", bpm = 126, energy = 0.78f),
            "fam1" to TrackFeatures("fam1", moods = listOf("energetic"), genre = "electronic", bpm = 128, energy = 0.80f),
            "fam2" to TrackFeatures("fam2", moods = listOf("energetic"), genre = "electronic", bpm = 124, energy = 0.75f),
            "fam_bad" to TrackFeatures("fam_bad", moods = listOf("calm"), genre = "acoustic", bpm = 75, energy = 0.20f),
            "disc1" to TrackFeatures("disc1", moods = listOf("energetic"), genre = "electronic", bpm = 127, energy = 0.82f),
            "disc2" to TrackFeatures("disc2", moods = listOf("energetic"), genre = "electronic", bpm = 129, energy = 0.79f),
            "disc_bad" to TrackFeatures("disc_bad", moods = listOf("aggressive"), genre = "metal", bpm = 185, energy = 0.95f)
        )
        val profiles = mapOf(
            "anchor" to TrackMixProfile("anchor", bpm = 126f, bpmConfidence = 0.9f, camelot = "8A", introEnergy = 0.7f, outroEnergy = 0.78f, analyzedAt = 1L),
            "fam1" to TrackMixProfile("fam1", bpm = 128f, bpmConfidence = 0.9f, camelot = "9A", introEnergy = 0.75f, outroEnergy = 0.8f, analyzedAt = 1L),
            "fam2" to TrackMixProfile("fam2", bpm = 124f, bpmConfidence = 0.9f, camelot = "7A", introEnergy = 0.7f, outroEnergy = 0.76f, analyzedAt = 1L),
            "fam_bad" to TrackMixProfile("fam_bad", bpm = 75f, bpmConfidence = 0.9f, camelot = "2B", introEnergy = 0.2f, outroEnergy = 0.2f, analyzedAt = 1L),
            "disc1" to TrackMixProfile("disc1", bpm = 127f, bpmConfidence = 0.9f, camelot = "8A", introEnergy = 0.78f, outroEnergy = 0.82f, analyzedAt = 1L),
            "disc2" to TrackMixProfile("disc2", bpm = 129f, bpmConfidence = 0.9f, camelot = "9A", introEnergy = 0.76f, outroEnergy = 0.8f, analyzedAt = 1L),
            "disc_bad" to TrackMixProfile("disc_bad", bpm = 185f, bpmConfidence = 0.9f, camelot = "3B", introEnergy = 0.95f, outroEnergy = 0.95f, analyzedAt = 1L)
        )

        val selection = DjSessionPlanner.selectAndOrderSet(
            anchor = anchor,
            familiarCandidates = listOf(goodFam1, goodFam2, badFam).map { DjCandidate(it, isFamiliar = true) },
            discoveryCandidates = listOf(
                DjCandidate(goodDisc1, isFamiliar = false, fromAnchorRelated = true),
                DjCandidate(goodDisc2, isFamiliar = false, fromAnchorRelated = true),
                DjCandidate(badDisc, isFamiliar = false)
            ),
            targetCount = 5,
            familiarTargetRatio = 0.6f,
            features = features,
            profiles = profiles,
            includeAnchorFirst = true
        )

        val ids = selection.tracks.map(Track::id)
        assertEquals("anchor", ids.first())
        assertEquals(5, ids.size)
        assertFalse("Should not pick clashing calm acoustic track", "fam_bad" in ids)
        assertFalse("Should not pick clashing 185 BPM track", "disc_bad" in ids)
        assertTrue(ids.containsAll(listOf("fam1", "fam2", "disc1", "disc2")))
    }

    @Test fun pickFreshAnchorPivotsAwayFromPreviousClusterOnSwitch() {
        val prev = track("t1", "HouseGuy").copy(genre = "house")
        val sameCluster = track("t2", "HouseBuddy").copy(genre = "house")
        val diffCluster = track("t3", "AmbientArtist").copy(genre = "ambient")
        val features = mapOf(
            "t1" to TrackFeatures("t1", moods = listOf("energetic"), genre = "house", bpm = 126, energy = 0.8f),
            "t2" to TrackFeatures("t2", moods = listOf("energetic"), genre = "house", bpm = 128, energy = 0.82f),
            "t3" to TrackFeatures("t3", moods = listOf("calm"), genre = "ambient", bpm = 85, energy = 0.25f)
        )
        val profiles = emptyMap<String, TrackMixProfile>()

        // Run multiple times to ensure the pivoted cluster wins consistently in the top pick
        val picks = (1..6).map { seed ->
            DjSessionPlanner.pickFreshAnchor(
                likes = listOf(prev, sameCluster, diffCluster),
                recent = emptyList(),
                frequent = emptyList(),
                profile = null,
                features = features,
                mixProfiles = profiles,
                excludeKeys = setOf("houseguy|song t1"),
                recentAnchorArtists = setOf("houseguy"),
                avoidGenres = setOf("house"),
                avoidBpmCenter = 126f,
                avoidMood = TrackMood.ENERGETIC,
                rng = Random(seed)
            )?.id
        }
        assertTrue("Expected pivot anchor to pick t3 at least once, got $picks", "t3" in picks)
    }

    @Test fun requestParserHandlesExtendedGenresAndCleanArtistHint() {
        val req = DjRequestParser.parse("deep house like Kavinsky 122 bpm remix fresh")
        assertTrue("deep house" in req.genres)
        assertEquals("Kavinsky", req.artistHint)
        assertEquals(112, req.targetBpmMin)
        assertEquals(132, req.targetBpmMax)
        assertTrue(req.allowRemix)
        assertTrue(req.familiarBias < -0.5f)

        val ru = DjRequestParser.parse("гиперпоп или витч хаус замедленный")
        assertTrue("hyperpop" in ru.genres)
        assertTrue("witch house" in ru.genres)
        assertTrue(ru.allowSlowSpeed)
    }
}
