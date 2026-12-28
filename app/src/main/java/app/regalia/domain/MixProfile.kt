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

    private fun resolveBpm(track: Track, features: Map<String, TrackFeatures>, profiles: Map<String, TrackMixProfile>): Float {
        val prof = profiles[track.id]
        if (prof != null && prof.bpm in 45f..240f && prof.bpmConfidence >= 0.25f) return prof.bpm
        val featBpm = features[track.id]?.bpm ?: 0
        if (featBpm in 45..240) return featBpm.toFloat()
        return prof?.bpm?.takeIf { it in 45f..240f } ?: 0f
    }

    private fun resolveEnergy(track: Track, features: Map<String, TrackFeatures>, profiles: Map<String, TrackMixProfile>, outro: Boolean): Float {
        val prof = profiles[track.id]
        val profE = if (outro) prof?.outroEnergy ?: -1f else prof?.introEnergy ?: -1f
        if (profE in 0f..1f) return profE
        val featE = features[track.id]?.energy ?: -1f
        if (featE in 0f..1f) return featE
        return 0.5f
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

        val keyA = profiles[a.id]?.camelot?.let(CamelotKey::parse)
        val keyB = profiles[b.id]?.camelot?.let(CamelotKey::parse)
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
