package app.regalia

import app.regalia.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random

class TasteEngineTest {
    private fun scTrack(
        id: String,
        title: String,
        artist: String,
        duration: Long = 180_000L,
        genre: String = "",
        tags: List<String> = emptyList(),
        plays: Long = 5_000L
    ) = Track(
        id = "sc:$id",
        title = title,
        artist = artist,
        url = "https://soundcloud.com/test/$id",
        duration = duration,
        genre = genre,
        tags = tags,
        plays = plays
    )

    private val baseNow = Instant.parse("2026-12-28T23:30:00Z").toEpochMilli() // NIGHT in UTC
    private val utc = ZoneOffset.UTC

    @Test
    fun recentSessionOverridesStaleLikesInCurrentVibe() {
        val oldLike = scTrack("old", "Sunny Beach", "Pop Star", genre = "Pop", tags = listOf("happy", "summer"))
        val sessionPhonk = scTrack("now1", "Dark Phonk", "Shadow", genre = "Drift Phonk", tags = listOf("aggressive"))
        val candPop = scTrack("cPop", "Summer Fun", "Pop Two", genre = "Pop", tags = listOf("happy"))
        val candAgg = scTrack("cAgg", "Night Riot", "Phonk Two", genre = "Drift Phonk", tags = listOf("aggressive"))
        val feats = mapOf(
            oldLike.id to TrackFeatures(oldLike.id, moods = listOf(TrackMood.HAPPY.id), genre = "Pop", bpm = 112, energy = 0.55f),
            sessionPhonk.id to TrackFeatures(sessionPhonk.id, moods = listOf(TrackMood.AGGRESSIVE.id), genre = "Drift Phonk", bpm = 152, energy = 0.90f),
            candPop.id to TrackFeatures(candPop.id, moods = listOf(TrackMood.HAPPY.id), genre = "Pop", bpm = 112, energy = 0.55f),
            candAgg.id to TrackFeatures(candAgg.id, moods = listOf(TrackMood.AGGRESSIVE.id), genre = "Drift Phonk", bpm = 150, energy = 0.88f)
        )
        val signals = listOf(
            ListeningSignal(
                trackId = sessionPhonk.id,
                canonicalKey = canonicalTrackKey(sessionPhonk),
                artistKey = mainArtist(sessionPhonk.artist),
                type = SignalType.REPLAY.id,
                listenRatio = 1.3f,
                listenedMs = 200_000L,
                dayPart = DayPart.NIGHT.id,
                script = "lat",
                createdAt = baseNow - 10 * 60_000L
            ),
            ListeningSignal(
                trackId = sessionPhonk.id,
                canonicalKey = canonicalTrackKey(sessionPhonk),
                artistKey = mainArtist(sessionPhonk.artist),
                type = SignalType.COMPLETE.id,
                listenRatio = 0.95f,
                listenedMs = 170_000L,
                dayPart = DayPart.NIGHT.id,
                script = "lat",
                createdAt = baseNow - 25 * 60_000L
            )
        )
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = listOf(oldLike),
            recent = listOf(sessionPhonk),
            frequent = listOf(oldLike),
            feedback = emptyList(),
            features = feats,
            nowMs = baseNow,
            signals = signals,
            zone = utc
        )
        assertEquals(TrackMood.AGGRESSIVE, profile.vibe?.dominantMood)
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(candPop, seedWeight = 1.2),
                WaveCandidate(candAgg, seedWeight = 1.2)
            ),
            profile = profile,
            config = WaveConfig(focus = WaveFocus.CURRENT_VIBE),
            features = feats,
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(5),
            nowMs = baseNow
        )
        assertEquals(candAgg.id, picks.first().track.id)
    }

    @Test
    fun adaptiveEditionFilterSuppressesSlowedByDefaultButAllowsWhenPreferred() {
        val original = scTrack("orig", "Midnight Call", "Artist A")
        val slowed = scTrack("slow", "Midnight Call (Slowed + Reverb)", "Artist B")
        val baseSignals = listOf(
            ListeningSignal(
                trackId = original.id,
                canonicalKey = canonicalTrackKey(original),
                artistKey = "artist a",
                type = SignalType.COMPLETE.id,
                editions = "",
                script = "lat",
                createdAt = baseNow - 15 * 60_000L
            )
        )
        val profileDefault = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = listOf(original),
            frequent = emptyList(),
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = baseNow,
            signals = baseSignals,
            zone = utc
        )
        val picksDefault = SmartWaveEngine.rankAndSample(
            candidates = listOf(WaveCandidate(slowed, seedWeight = 1.5), WaveCandidate(original, seedWeight = 1.0)),
            profile = profileDefault,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(9),
            nowMs = baseNow
        )
        assertEquals(original.id, picksDefault.first().track.id)

        // Now user consistently completes slowed versions
        val slowedPrefSignals = (1..4).map { i ->
            ListeningSignal(
                trackId = "sc:sl$i",
                canonicalKey = "a$i|song slowed",
                artistKey = "a$i",
                type = SignalType.REPLAY.id,
                editions = "slow",
                script = "lat",
                createdAt = baseNow - i * 3_600_000L
            )
        }
        val profileSlowFan = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = listOf(slowed),
            frequent = emptyList(),
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = baseNow,
            signals = slowedPrefSignals,
            zone = utc
        )
        assertTrue((profileSlowFan.vibe?.editionAffinity?.get("slow") ?: 0.0) > 0.12)
        val picksSlowFan = SmartWaveEngine.rankAndSample(
            candidates = listOf(WaveCandidate(slowed, seedWeight = 1.2), WaveCandidate(original, seedWeight = 1.2)),
            profile = profileSlowFan,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(9),
            nowMs = baseNow
        )
        assertEquals(slowed.id, picksSlowFan.first().track.id)
    }

    @Test
    fun systemicMultiDaySkipsDownrankTrackAndArtist() {
        val annoying = scTrack("annoy", "Skip Me", "Skip Artist")
        val good = scTrack("good", "Keep Me", "Good Artist")
        val signals = listOf(
            ListeningSignal(
                trackId = annoying.id,
                canonicalKey = canonicalTrackKey(annoying),
                artistKey = "skip artist",
                type = SignalType.QUICK_SKIP.id,
                createdAt = baseNow - 1 * 86_400_000L
            ),
            ListeningSignal(
                trackId = annoying.id,
                canonicalKey = canonicalTrackKey(annoying),
                artistKey = "skip artist",
                type = SignalType.QUICK_SKIP.id,
                createdAt = baseNow - 2 * 86_400_000L
            ),
            ListeningSignal(
                trackId = annoying.id,
                canonicalKey = canonicalTrackKey(annoying),
                artistKey = "skip artist",
                type = SignalType.MID_SKIP.id,
                createdAt = baseNow - 3 * 86_400_000L
            )
        )
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = emptyList(),
            frequent = emptyList(),
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = baseNow,
            signals = signals,
            zone = utc
        )
        assertEquals(3, profile.systemicSkippedIds[annoying.id])
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(WaveCandidate(annoying, seedWeight = 2.0), WaveCandidate(good, seedWeight = 1.0)),
            profile = profile,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(3),
            nowMs = baseNow
        )
        assertEquals(good.id, picks.first().track.id)
    }

    @Test
    fun acousticAccumulatorProducesValidNormalizedSignatureAndMatchesVibe() {
        val acc = AcousticAccumulator()
        val loudBassBands = List(16) { i -> if (i < 5) 0.90f else 0.35f }
        val quietBands = List(16) { i -> if (i < 5) 0.45f else 0.20f }
        var t = 1_000L
        repeat(150) { idx ->
            val pulse = idx % 10 == 0
            val bands = if (pulse) loudBassBands else quietBands
            acc.push(
                rms = if (pulse) 0.85f else 0.55f,
                bass = if (pulse) 0.92f else 0.65f,
                mid = 0.45f,
                treble = 0.35f,
                bands = bands,
                frameMs = t
            )
            t += 100L
        }
        val sig = acc.snapshot()
        assertNotNull(sig)
        assertTrue(sig!!.energy in 0.45f..1f)
        assertTrue(sig.bass in 0.55f..1f)
        assertTrue(sig.brightness in 0f..1f)
        assertTrue(sig.punch in 0f..1f)

        val merged = mergeAcoustic(sig, AcousticSignature(energy = 0.7f, bass = 0.8f, brightness = 0.3f, punch = 0.6f, sampleCount = 1))
        assertEquals(2, merged.sampleCount)
        assertTrue(merged.energy in 0.45f..1f)

        val vibe = CurrentVibeVector(
            targetEnergy = 0.82f,
            targetBass = 0.86f,
            targetBrightness = 0.35f,
            targetPunch = 0.65f,
            targetBpm = 140
        )
        val close = TrackFeatures("sc:1", energy = 0.80f, bass = 0.84f, brightness = 0.36f, punch = 0.62f, bpm = 138)
        val far = TrackFeatures("sc:2", energy = 0.20f, bass = 0.15f, brightness = 0.85f, punch = 0.10f, bpm = 76)
        assertTrue(VibeProfiler.acousticMatchScore(vibe, close, "a") > VibeProfiler.acousticMatchScore(vibe, far, "b"))
    }

    @Test
    fun scriptAffinityAndCoListenBoostShapeRanking() {
        val ruTrack = scTrack("ru1", "Ночной город", "Маяк")
        val enTrack = scTrack("en1", "Midnight City", "Lighthouse")
        val coTarget = scTrack("ru2", "Тишина", "Берег")
        val signals = (1..4).map { i ->
            ListeningSignal(
                trackId = ruTrack.id,
                canonicalKey = canonicalTrackKey(ruTrack),
                artistKey = mainArtist(ruTrack.artist),
                type = SignalType.COMPLETE.id,
                script = "cyr",
                createdAt = baseNow - i * 15 * 60_000L
            )
        }
        val edges = listOf(
            CoListenEdge(
                fromKey = canonicalTrackKey(ruTrack),
                toKey = canonicalTrackKey(coTarget),
                fromArtist = mainArtist(ruTrack.artist),
                toArtist = mainArtist(coTarget.artist),
                weight = 6f,
                updatedAt = baseNow - 60_000L
            )
        )
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = emptyList(),
            recent = listOf(ruTrack),
            frequent = emptyList(),
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = baseNow,
            signals = signals,
            coListen = edges,
            zone = utc
        )
        val picks = SmartWaveEngine.rankAndSample(
            candidates = listOf(
                WaveCandidate(enTrack, seedWeight = 1.4),
                WaveCandidate(coTarget, seedWeight = 1.0)
            ),
            profile = profile,
            config = WaveConfig(),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 2,
            rng = Random(4),
            nowMs = baseNow
        )
        assertEquals(coTarget.id, picks.first().track.id)
    }

    @Test
    fun defaultAuraWeavesGoldenRatioFamiliarFavoritesWithFreshHits() {
        val likes = (1..6).map { i -> scTrack("like$i", "Fav $i", "Fav Artist $i") }
        val fresh = (1..16).map { i -> scTrack("new$i", "Fresh $i", "New Artist $i") }
        val profile = SmartWaveEngine.buildTasteProfile(
            likes = likes,
            recent = emptyList(),
            frequent = likes,
            feedback = emptyList(),
            features = emptyMap(),
            nowMs = baseNow,
            zone = utc
        )
        val picks = SmartWaveEngine.rankAndSample(
            candidates = (likes + fresh).map { WaveCandidate(it, seedWeight = 1.4) },
            profile = profile,
            config = WaveConfig(character = WaveCharacter.DEFAULT, hideLiked = false),
            features = emptyMap(),
            alreadyPlayedKeys = emptySet(),
            count = 16,
            rng = Random(21),
            nowMs = baseNow
        )
        val familiarCount = picks.count { it.track.id.startsWith("sc:like") }
        assertTrue("Expected ~25-30% familiar favorites (3..6 in 16), got $familiarCount", familiarCount in 3..6)
    }

    @Test
    fun v1BackupJsonStillDeserializesCleanlyAndRoundTripsV2Fields() {
        val t = scTrack("123", "Song", "Artist")
        val v1Json = """{"version":1,"tracks":[{"track":{"id":"sc:123","title":"Song","artist":"Artist","url":"https://soundcloud.com/test/123"},"liked":100,"lastPlay":200,"plays":3}],"playlists":[]}"""
        val v1 = json.decodeFromString<Backup>(v1Json).checked()
        assertTrue(v1.feedback.isEmpty())
        assertTrue(v1.signals.isEmpty())
        assertTrue(v1.coListen.isEmpty())

        val v2 = Backup(
            version = 2,
            tracks = listOf(LibraryTrack(t, 100L, 200L, 3)),
            playlists = emptyList(),
            feedback = listOf(WaveFeedbackBackup(t.id, "artist", 2, false, 300L, t)),
            signals = listOf(ListeningSignal(trackId = t.id, canonicalKey = canonicalTrackKey(t), artistKey = "artist", type = "replay", createdAt = 400L)),
            coListen = listOf(CoListenEdge("a|1", "b|2", "a", "b", 2f, 500L))
        )
        val encoded = json.encodeToString(Backup.serializer(), v2)
        val decoded = json.decodeFromString<Backup>(encoded).checked()
        assertEquals(1, decoded.feedback.size)
        assertEquals(1, decoded.signals.size)
        assertEquals(1, decoded.coListen.size)
    }
}
