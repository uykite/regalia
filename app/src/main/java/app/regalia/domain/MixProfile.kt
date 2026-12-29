package app.regalia.domain

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.min

enum class HarmonicRelation {
    PERFECT,
    RELATIVE,
    NEIGHBOR,
    ENERGY_BOOST,
    CLASH,
    UNKNOWN
}

data class CamelotKey(val number: Int, val mode: Char) {
    init {
        require(number in 1..12) { "Camelot number must be in 1..12, got $number" }
        require(mode == 'A' || mode == 'B') { "Camelot mode must be 'A' or 'B', got $mode" }
    }

    override fun toString(): String = "$number$mode"

    fun relationTo(other: CamelotKey): HarmonicRelation {
        if (number == other.number && mode == other.mode) return HarmonicRelation.PERFECT
        if (number == other.number && mode != other.mode) return HarmonicRelation.RELATIVE
        val rawDiff = abs(number - other.number)
        val dist = min(rawDiff, 12 - rawDiff)
        if (mode == other.mode) {
            return when (dist) {
                1 -> HarmonicRelation.NEIGHBOR
                2 -> HarmonicRelation.ENERGY_BOOST
                else -> HarmonicRelation.CLASH
            }
        }
        return HarmonicRelation.CLASH
    }

    companion object {
        private val regex = Regex("""^\s*(1[0-2]|[1-9])\s*([AaBb])\s*$""")

        fun parse(raw: String): CamelotKey? {
            val match = regex.matchEntire(raw) ?: return null
            val num = match.groupValues[1].toIntOrNull() ?: return null
            val mode = match.groupValues[2].uppercase()[0]
            return if (num in 1..12 && (mode == 'A' || mode == 'B')) CamelotKey(num, mode) else null
        }

        fun fromPitchClass(pitchClass: Int, isMajor: Boolean): CamelotKey {
            val pc = ((pitchClass % 12) + 12) % 12
            // Pitch classes: C=0, C#=1, D=2, Eb=3, E=4, F=5, F#=6, G=7, Ab=8, A=9, Bb=10, B=11
            val majorMap = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
            val minorMap = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)
            return if (isMajor) CamelotKey(majorMap[pc], 'B') else CamelotKey(minorMap[pc], 'A')
        }
    }
}

@Serializable
data class TrackMixProfile(
    val trackId: String,
    val bpm: Float = 0f,
    val bpmConfidence: Float = 0f,
    val beatPhaseMs: Long = 0L,
    val camelot: String = "",
    val keyConfidence: Float = 0f,
    val cueInMs: Long = 0L,
    val cueOutMs: Long = 0L,
    val loudnessRmsDb: Float = -99f,
    val introVocalRatio: Float = 0f,
    val outroVocalRatio: Float = 0f,
    val introEnergy: Float = -1f,
    val outroEnergy: Float = -1f,
    val outroEnvelope: List<Float> = emptyList(),
    val introEnvelope: List<Float> = emptyList(),
    val analyzedAt: Long = 0L
) {
    val hasRealAudio: Boolean
        get() = analyzedAt > 0L && (bpm > 0f || loudnessRmsDb > -90f || cueOutMs > 0L)
}

object HarmonicOrdering {

    fun effectiveBpmRatio(fromBpm: Float, toBpm: Float): Float? {
        if (!fromBpm.isFinite() || !toBpm.isFinite() || fromBpm < 45f || toBpm < 45f) return null
        val candidates = floatArrayOf(toBpm, toBpm * 2f, toBpm * 0.5f)
        var bestRatio = 1f
        var bestDist = Float.MAX_VALUE
        for (c in candidates) {
            if (c < 40f || c > 260f) continue
            val ratio = fromBpm / c
            val dist = abs(ratio - 1f)
            if (dist < bestDist) {
                bestDist = dist
                bestRatio = ratio
            }
        }
        return if (bestDist < Float.MAX_VALUE) bestRatio else null
    }

    internal fun resolveBpm(track: Track, features: Map<String, TrackFeatures>, profiles: Map<String, TrackMixProfile>): Float {
        val prof = profiles[track.id]
        if (prof != null && prof.bpm in 45f..240f && prof.bpmConfidence >= 0.25f) return prof.bpm
        val featBpm = features[track.id]?.bpm ?: 0
        if (featBpm in 45..240) return featBpm.toFloat()
        return prof?.bpm?.takeIf { it in 45f..240f } ?: 0f
    }

    internal fun resolveEnergy(track: Track, features: Map<String, TrackFeatures>, profiles: Map<String, TrackMixProfile>, outro: Boolean): Float {
        val prof = profiles[track.id]
        val profE = if (outro) prof?.outroEnergy ?: -1f else prof?.introEnergy ?: -1f
        if (profE in 0f..1f) return profE
        val featE = features[track.id]?.energy ?: -1f
        if (featE in 0f..1f) return featE
        return 0.5f
    }

    private val djOpposingMoods: Map<TrackMood, Set<TrackMood>> = mapOf(
        TrackMood.AGGRESSIVE to setOf(TrackMood.CALM, TrackMood.HAPPY),
        TrackMood.ENERGETIC to setOf(TrackMood.CALM, TrackMood.SAD),
        TrackMood.HAPPY to setOf(TrackMood.AGGRESSIVE, TrackMood.SAD),
        TrackMood.CALM to setOf(TrackMood.AGGRESSIVE, TrackMood.ENERGETIC),
        TrackMood.SAD to setOf(TrackMood.HAPPY, TrackMood.ENERGETIC),
        TrackMood.NIGHT to setOf(TrackMood.HAPPY)
    )

    fun acousticSimilarityScore(
        a: Track,
        b: Track,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>
    ): Double {
        var score = 0.0
        val featA = features[a.id]
        val featB = features[b.id]

        // Acoustic signature comparison when valid
        val eA = resolveEnergy(a, features, profiles, outro = true).takeIf {
            (profiles[a.id]?.outroEnergy ?: -1f) in 0f..1f || (featA?.energy ?: -1f) in 0f..1f
        }
        val eB = resolveEnergy(b, features, profiles, outro = false).takeIf {
            (profiles[b.id]?.introEnergy ?: -1f) in 0f..1f || (featB?.energy ?: -1f) in 0f..1f
        }
        if (eA != null && eB != null) {
            val d = abs(eA - eB)
            score += (1.0 - d * 2.5).coerceIn(-1.5, 1.5)
        }
        if (featA != null && featB != null) {
            var acSum = 0.0
            var acCount = 0
            if (featA.bass in 0f..1f && featB.bass in 0f..1f) {
                acSum += 1.0 - abs(featA.bass - featB.bass) * 2.2
                acCount++
            }
            if (featA.brightness in 0f..1f && featB.brightness in 0f..1f) {
                acSum += 1.0 - abs(featA.brightness - featB.brightness) * 2.2
                acCount++
            }
            if (featA.punch in 0f..1f && featB.punch in 0f..1f) {
                acSum += 1.0 - abs(featA.punch - featB.punch) * 2.2
                acCount++
            }
            if (acCount > 0) {
                score += (acSum / acCount).coerceIn(-1.5, 1.5) * 1.4
            }
        }

        // Mood overlap vs opposing mood penalty
        val moodsA = featA?.moodSet().takeIf { !it.isNullOrEmpty() }
            ?: SmartWaveEngine.quickFeatureOf(a).moodSet()
        val moodsB = featB?.moodSet().takeIf { !it.isNullOrEmpty() }
            ?: SmartWaveEngine.quickFeatureOf(b).moodSet()
        if (moodsA.isNotEmpty() && moodsB.isNotEmpty()) {
            val shared = moodsA.count { it in moodsB }
            val opposed = moodsA.any { m -> djOpposingMoods[m]?.any { it in moodsB } == true }
            if (shared > 0) score += (shared * 1.4).coerceAtMost(2.8)
            if (opposed && shared == 0) score -= 2.4
            else if (opposed) score -= 0.8
        }

        // Genre token overlap
        val gA = normalized(listOf(featA?.genre.orEmpty(), a.genre, featA?.tags?.joinToString(" ").orEmpty(), a.tags.joinToString(" ")).joinToString(" "))
            .split(' ').filter { it.length >= 3 }.toSet()
        val gB = normalized(listOf(featB?.genre.orEmpty(), b.genre, featB?.tags?.joinToString(" ").orEmpty(), b.tags.joinToString(" ")).joinToString(" "))
            .split(' ').filter { it.length >= 3 }.toSet()
        if (gA.isNotEmpty() && gB.isNotEmpty()) {
            val overlap = gA.count { it in gB }
            if (overlap > 0) score += (overlap * 1.2).coerceAtMost(2.4)
        }

        // Script continuity (cyr vs lat)
        val sA = detectTrackScript(a.title, a.artist)
        val sB = detectTrackScript(b.title, b.artist)
        if (sA != "other" && sA != "mix" && sB != "other" && sB != "mix") {
            score += if (sA == sB) 1.0 else -1.1
        }

        return score
    }

    fun transitionScore(
        a: Track,
        b: Track,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>
    ): Double {
        var score = 0.0
        val bpmA = resolveBpm(a, features, profiles)
        val bpmB = resolveBpm(b, features, profiles)
        val ratio = effectiveBpmRatio(bpmA, bpmB)
        if (ratio != null) {
            val diff = abs(ratio - 1f)
            score += when {
                diff <= 0.03f -> 5.0
                diff <= 0.06f -> 3.8
                diff <= 0.10f -> 2.4
                diff <= 0.16f -> 0.5
                else -> -2.2
            }
        }

        val profA = profiles[a.id]
        val profB = profiles[b.id]
        val keyA = profA?.camelot?.let(CamelotKey::parse)
        val keyB = profB?.camelot?.let(CamelotKey::parse)
        if (keyA != null && keyB != null) {
            score += when (keyA.relationTo(keyB)) {
                HarmonicRelation.PERFECT -> 4.0
                HarmonicRelation.RELATIVE -> 3.5
                HarmonicRelation.NEIGHBOR -> 3.2
                HarmonicRelation.ENERGY_BOOST -> 2.0
                HarmonicRelation.CLASH -> -2.0
                HarmonicRelation.UNKNOWN -> 0.0
            }
        }

        val eOut = resolveEnergy(a, features, profiles, outro = true)
        val eIn = resolveEnergy(b, features, profiles, outro = false)
        val eDiff = eIn - eOut
        // Slightly favor gentle upward energy continuity
        score += when {
            eDiff in -0.08f..0.15f -> 1.8
            abs(eDiff) <= 0.25f -> 0.8
            else -> -1.0
        }

        // Penalize heavy vocal-over-vocal overlap during transition
        if ((profA?.outroVocalRatio ?: 0f) >= 0.50f && (profB?.introVocalRatio ?: 0f) >= 0.50f) {
            score -= 1.4
        }

        // Acoustic, mood, genre, and script cohesion
        score += acousticSimilarityScore(a, b, features, profiles) * 0.45

        val artistA = mainArtist(a.artist)
        val artistB = mainArtist(b.artist)
        if (artistA.isNotBlank() && artistA == artistB) {
            score -= 1.8
        }

        return score
    }

    fun orderForDjMix(
        tracks: List<Track>,
        features: Map<String, TrackFeatures>,
        profiles: Map<String, TrackMixProfile>,
        startTrack: Track? = null
    ): List<Track> {
        if (tracks.size <= 2) return tracks
        val remaining = tracks.distinctBy(Track::id).toMutableList()
        if (remaining.size <= 2) return remaining

        val result = ArrayList<Track>(remaining.size)
        if (startTrack != null) {
            val idx = remaining.indexOfFirst { it.id == startTrack.id }
            if (idx >= 0) {
                result.add(remaining.removeAt(idx))
            } else {
                // Anchor sequence to the provided external track without duplicating it into result
                var prev: Track = startTrack
                while (remaining.isNotEmpty()) {
                    var bestIdx = 0
                    var bestScore = Double.NEGATIVE_INFINITY
                    for (i in remaining.indices) {
                        val s = transitionScore(prev, remaining[i], features, profiles)
                        if (s > bestScore) {
                            bestScore = s
                            bestIdx = i
                        }
                    }
                    val chosen = remaining.removeAt(bestIdx)
                    result.add(chosen)
                    prev = chosen
                }
                return result
            }
        } else {
            // Start with lower-mid energy track so the set builds an organic upward arc
            val sortedByEnergy = remaining.sortedBy { resolveEnergy(it, features, profiles, outro = false) }
            val seed = sortedByEnergy.getOrNull((sortedByEnergy.size / 4).coerceIn(0, sortedByEnergy.lastIndex))
                ?: remaining.first()
            remaining.removeAll { it.id == seed.id }
            result.add(seed)
        }

        while (remaining.isNotEmpty()) {
            val prev = result.last()
            var bestIdx = 0
            var bestScore = Double.NEGATIVE_INFINITY
            for (i in remaining.indices) {
                val s = transitionScore(prev, remaining[i], features, profiles)
                if (s > bestScore) {
                    bestScore = s
                    bestIdx = i
                }
            }
            result.add(remaining.removeAt(bestIdx))
        }
        return result
    }
}
