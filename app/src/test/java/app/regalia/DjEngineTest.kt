package app.regalia

import app.regalia.domain.CamelotKey
import app.regalia.domain.DayPart
import app.regalia.domain.DjRequestParser
import app.regalia.domain.DjSessionPlanner
import app.regalia.domain.DjSetKind
import app.regalia.domain.HarmonicOrdering
import app.regalia.domain.HarmonicRelation
import app.regalia.domain.Track
import app.regalia.domain.TrackMixProfile
import app.regalia.domain.TrackMood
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
}
