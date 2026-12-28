package app.regalia.domain

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class DayPart(val id: String) {
    MORNING("morning"),
    DAY("day"),
    EVENING("evening"),
    NIGHT("night");

    companion object {
        fun fromId(id: String): DayPart = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DAY
    }
}

fun dayPartOf(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): DayPart {
    val hour = Instant.ofEpochMilli(epochMs).atZone(zone).hour
    return when (hour) {
        in 5..11 -> DayPart.MORNING
        in 12..17 -> DayPart.DAY
        in 18..22 -> DayPart.EVENING
        else -> DayPart.NIGHT
    }
}

enum class SignalType(val id: String) {
    COMPLETE("complete"),
    PARTIAL_LISTEN("partial"),
    MID_SKIP("mid_skip"),
    QUICK_SKIP("quick_skip"),
    REPLAY("replay"),
    MANUAL_PICK("manual_pick"),
    ADD_PLAYLIST("add_playlist"),
    DOWNLOAD("download"),
    LIKE("like"),
    DISLIKE("dislike");

    companion object {
        fun fromId(id: String): SignalType? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

@Serializable
data class ListeningSignal(
    val id: Long = 0L,
    val trackId: String,
    val canonicalKey: String,
    val artistKey: String,
    val type: String,
    val listenRatio: Float = 0f,
    val listenedMs: Long = 0L,
    val dayPart: String = DayPart.DAY.id,
    val fromAura: Boolean = false,
    val editions: String = "",
    val script: String = "",
    val createdAt: Long = 0L
) {
    fun signalType(): SignalType? = SignalType.fromId(type)
    fun editionSet(): Set<String> = if (editions.isBlank()) emptySet() else editions.split(',').filter(String::isNotBlank).toSet()
}

@Serializable
data class CoListenEdge(
    val fromKey: String,
    val toKey: String,
    val fromArtist: String,
    val toArtist: String,
    val weight: Float = 1f,
    val updatedAt: Long = 0L
)

@Serializable
data class AcousticSignature(
    val energy: Float = -1f,
    val bass: Float = -1f,
    val brightness: Float = -1f,
    val punch: Float = -1f,
    val tempoHint: Int = 0,
    val sampleCount: Int = 0
) {
    val valid: Boolean get() = energy >= 0f || bass >= 0f || brightness >= 0f || punch >= 0f || tempoHint > 0
}

fun mergeAcoustic(old: AcousticSignature?, incoming: AcousticSignature): AcousticSignature {
    if (!incoming.valid) return old ?: AcousticSignature()
    if (old == null || !old.valid || old.sampleCount <= 0) {
        return incoming.copy(sampleCount = incoming.sampleCount.coerceIn(1, 12))
    }
    val oldN = old.sampleCount.coerceIn(1, 11).toFloat()
    val inN = incoming.sampleCount.coerceAtLeast(1).toFloat()
    val total = (oldN + inN).coerceAtMost(12f)
    fun avg(a: Float, b: Float): Float = when {
        a < 0f -> b
        b < 0f -> a
        else -> ((a * oldN + b * inN) / (oldN + inN)).coerceIn(0f, 1f)
    }
    val mergedTempo = when {
        old.tempoHint <= 0 -> incoming.tempoHint
        incoming.tempoHint <= 0 -> old.tempoHint
        else -> ((old.tempoHint * oldN + incoming.tempoHint * inN) / (oldN + inN)).toInt().coerceIn(50, 220)
    }
    return AcousticSignature(
        energy = avg(old.energy, incoming.energy),
        bass = avg(old.bass, incoming.bass),
        brightness = avg(old.brightness, incoming.brightness),
        punch = avg(old.punch, incoming.punch),
        tempoHint = mergedTempo,
        sampleCount = total.toInt().coerceIn(1, 12)
    )
}

/**
 * Thread-safe, low-allocation accumulator fed by the live FFT levels in RegaliaAudioProcessor.
 * Computes coarse perceptual features (energy, bass, brightness, rhythmic punch, tempo hint)
 * while audio plays locally — zero extra network requests, works on SC/YT underground tracks.
 */
class AcousticAccumulator {
    private val lock = Any()
    private val prevBands = FloatArray(16)
    private var hasPrevBands = false
    private var frameCount = 0
    private var activeMs = 0L
    private var lastFrameMs = -1L

    private var sumRms = 0.0
    private var sumRmsSq = 0.0
    private var sumBass = 0.0
    private var sumBright = 0.0
    private var sumPunch = 0.0

    // Energy histogram (20 bins 0..1) for fast 75th-percentile proxy without allocating lists
    private val rmsHist = IntArray(20)

    // Simple onset detector for coarse BPM hint (60..190)
    private var avgFlux = 0f
    private var lastOnsetMs = -1L
    private val intervalHist = IntArray(14) // 10-BPM buckets covering 60..199

    fun reset() {
        synchronized(lock) {
            prevBands.fill(0f)
            hasPrevBands = false
            frameCount = 0
            activeMs = 0L
            lastFrameMs = -1L
            sumRms = 0.0
            sumRmsSq = 0.0
            sumBass = 0.0
            sumBright = 0.0
            sumPunch = 0.0
            rmsHist.fill(0)
            avgFlux = 0f
            lastOnsetMs = -1L
            intervalHist.fill(0)
        }
    }

    fun push(
        rms: Float,
        bass: Float,
        mid: Float,
        treble: Float,
        bands: List<Float>,
        frameMs: Long
    ) {
        val cleanRms = rms.coerceIn(0f, 1f)
        if (cleanRms < 0.03f) {
            synchronized(lock) { lastFrameMs = frameMs }
            return
        }
        synchronized(lock) {
            if (lastFrameMs >= 0L) {
                val delta = frameMs - lastFrameMs
                if (delta in 1L..500L) activeMs += delta
            }
            lastFrameMs = frameMs

            frameCount++
            sumRms += cleanRms
            sumRmsSq += cleanRms * cleanRms
            val cleanBass = bass.coerceIn(0f, 1f)
            sumBass += cleanBass

            val bin = (cleanRms * 19.99f).toInt().coerceIn(0, 19)
            rmsHist[bin]++

            val n = bands.size
            if (n >= 4) {
                val half = n / 2
                var lowSum = 0f
                var highSum = 0f
                var flux = 0f
                val limit = minOf(n, prevBands.size)
                for (i in 0 until limit) {
                    val v = bands[i].coerceIn(0f, 1f)
                    if (i < half) lowSum += v else highSum += v
                    if (hasPrevBands) {
                        val diff = v - prevBands[i]
                        if (diff > 0f) flux += diff
                    }
                    prevBands[i] = v
                }
                hasPrevBands = true
                val totalBand = lowSum + highSum
                val bright = if (totalBand > 0.02f) (highSum / totalBand) else 0.5f
                sumBright += bright
                val normFlux = (flux / (limit * 0.16f)).coerceIn(0f, 1f)
                sumPunch += normFlux

                // Onset tracking for tempo hint
                avgFlux = avgFlux * 0.88f + normFlux * 0.12f
                if (normFlux > avgFlux * 1.45f && normFlux > 0.24f) {
                    if (lastOnsetMs >= 0L) {
                        val dt = frameMs - lastOnsetMs
                        if (dt in 310L..1000L) {
                            val bpm = 60_000f / dt
                            if (bpm in 60f..199f) {
                                val bIdx = ((bpm - 60f) / 10f).toInt().coerceIn(0, intervalHist.lastIndex)
                                intervalHist[bIdx]++
                            }
                            lastOnsetMs = frameMs
                        } else if (dt > 1000L) {
                            lastOnsetMs = frameMs
                        }
                    } else {
                        lastOnsetMs = frameMs
                    }
                }
            } else {
                val total = cleanBass + mid.coerceIn(0f, 1f) + treble.coerceIn(0f, 1f)
                val bright = if (total > 0.02f) (treble.coerceIn(0f, 1f) / total) else 0.33f
                sumBright += bright
            }
        }
    }

    fun snapshot(minActiveMs: Long = 10_000L): AcousticSignature? {
        synchronized(lock) {
            if (frameCount < 25 || activeMs < minActiveMs) return null
            val meanRms = (sumRms / frameCount).toFloat()
            val rmsStd = sqrt((sumRmsSq / frameCount - meanRms * meanRms).coerceAtLeast(0.0)).toFloat()

            // 75th percentile from histogram
            val targetRank = (frameCount * 0.75f).toInt().coerceAtLeast(1)
            var cumulative = 0
            var p75Bin = 10
            for (i in rmsHist.indices) {
                cumulative += rmsHist[i]
                if (cumulative >= targetRank) {
                    p75Bin = i
                    break
                }
            }
            val p75Rms = (p75Bin + 0.5f) / 20f
            val energy = (meanRms * 0.52f + p75Rms * 0.48f).coerceIn(0.05f, 1f)
            val bass = (sumBass / frameCount).toFloat().coerceIn(0f, 1f)
            val brightness = (sumBright / frameCount).toFloat().coerceIn(0f, 1f)
            val punch = ((sumPunch / frameCount).toFloat() * 0.70f + rmsStd * 1.15f).coerceIn(0f, 1f)

            var bestIdx = -1
            var bestHits = 0
            var totalHits = 0
            for (i in intervalHist.indices) {
                totalHits += intervalHist[i]
                if (intervalHist[i] > bestHits) {
                    bestHits = intervalHist[i]
                    bestIdx = i
                }
            }
            val tempoHint = if (bestIdx >= 0 && totalHits >= 8 && bestHits >= totalHits * 0.16f) {
                65 + bestIdx * 10
            } else 0

            return AcousticSignature(
                energy = energy,
                bass = bass,
                brightness = brightness,
                punch = punch,
                tempoHint = tempoHint,
                sampleCount = 1
            )
        }
    }
}

fun detectTrackScript(title: String, artist: String): String {
    val text = "$title $artist"
    var cyr = 0
    var lat = 0
    for (ch in text) {
        when {
            ch in '\u0400'..'\u04FF' -> cyr++
            ch in 'a'..'z' || ch in 'A'..'Z' -> lat++
        }
    }
    val total = cyr + lat
    if (total < 3) return "other"
    val cyrRatio = cyr.toFloat() / total
    return when {
        cyrRatio >= 0.58f -> "cyr"
        cyrRatio <= 0.25f -> "lat"
        else -> "mix"
    }
}

data class CurrentVibeVector(
    val dayPart: DayPart = DayPart.DAY,
    val confidence: Float = 0f,
    val dominantMood: TrackMood? = null,
    val secondaryMood: TrackMood? = null,
    val artistAffinity: Map<String, Double> = emptyMap(),
    val moodAffinity: Map<TrackMood, Double> = emptyMap(),
    val genreAffinity: Map<String, Double> = emptyMap(),
    val targetEnergy: Float = -1f,
    val targetBass: Float = -1f,
    val targetBrightness: Float = -1f,
    val targetPunch: Float = -1f,
    val targetBpm: Int = 0,
    val artistAcousticProfiles: Map<String, AcousticSignature> = emptyMap(),
    val editionAffinity: Map<String, Double> = emptyMap(),
    val scriptAffinity: Map<String, Double> = emptyMap(),
    val coListenTrackBoosts: Map<String, Double> = emptyMap(),
    val coListenArtistBoosts: Map<String, Double> = emptyMap(),
    val systemicSkippedIds: Map<String, Int> = emptyMap(),
    val systemicSkippedArtists: Map<String, Int> = emptyMap(),
    val sessionPositiveKeys: Set<String> = emptySet(),
    val sessionPositiveIds: Set<String> = emptySet(),
    val topArtistsNow: List<String> = emptyList(),
    val topDisplayArtistsNow: List<String> = emptyList(),
    val recentAnchorKeys: List<String> = emptyList()
)

object VibeProfiler {
    private val trackedEditions = setOf("slow", "speed", "remix", "stage", "cover", "acoustic", "instrumental", "beat", "vocal")

    fun buildCurrentVibe(
        likes: List<Track>,
        recent: List<Track>,
        frequent: List<Track>,
        feedback: List<WaveFeedback>,
        signals: List<ListeningSignal>,
        coListen: List<CoListenEdge>,
        features: Map<String, TrackFeatures>,
        trackLookup: Map<String, Track> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        sessionSkippedArtists: Map<String, Int> = emptyMap(),
        sessionSkippedMoods: Map<TrackMood, Double> = emptyMap()
    ): CurrentVibeVector {
        val currentDayPart = dayPartOf(nowMs, zone)
        val artistAffinity = mutableMapOf<String, Double>()
        val artistDisplay = mutableMapOf<String, String>()
        val moodAffinity = mutableMapOf<TrackMood, Double>()
        val genreAffinity = mutableMapOf<String, Double>()
        val scriptWeights = mutableMapOf<String, Double>()
        val editionPos = mutableMapOf<String, Double>()
        val editionNeg = mutableMapOf<String, Double>()

        // Track artist acoustic averages from ALL tracks that have features
        val artistEnergySum = mutableMapOf<String, DoubleArray>() // [sum, cnt]
        val artistBassSum = mutableMapOf<String, DoubleArray>()
        val artistBrightSum = mutableMapOf<String, DoubleArray>()
        val artistPunchSum = mutableMapOf<String, DoubleArray>()
        val artistBpmSum = mutableMapOf<String, DoubleArray>()

        fun bumpPair(map: MutableMap<String, DoubleArray>, key: String, value: Double) {
            val arr = map.getOrPut(key) { DoubleArray(2) }
            arr[0] += value
            arr[1] += 1.0
        }

        val allKnownTracks = LinkedHashMap<String, Track>()
        trackLookup.forEach { (id, t) -> allKnownTracks[id] = t }
        likes.forEach { allKnownTracks.putIfAbsent(it.id, it) }
        recent.forEach { allKnownTracks.putIfAbsent(it.id, it) }
        frequent.forEach { allKnownTracks.putIfAbsent(it.id, it) }
        feedback.forEach { fb -> fb.track?.let { allKnownTracks.putIfAbsent(it.id, it) } }

        for ((id, feat) in features) {
            val t = allKnownTracks[id] ?: continue
            val ak = mainArtist(t.artist)
            if (ak.isBlank()) continue
            if (feat.energy >= 0f) bumpPair(artistEnergySum, ak, feat.energy.toDouble())
            if (feat.bass >= 0f) bumpPair(artistBassSum, ak, feat.bass.toDouble())
            if (feat.brightness >= 0f) bumpPair(artistBrightSum, ak, feat.brightness.toDouble())
            if (feat.punch >= 0f) bumpPair(artistPunchSum, ak, feat.punch.toDouble())
            if (feat.bpm in 45..230) bumpPair(artistBpmSum, ak, feat.bpm.toDouble())
        }

        val artistAcousticKeys = (artistEnergySum.keys + artistBassSum.keys +
            artistBrightSum.keys + artistPunchSum.keys + artistBpmSum.keys)
        val artistAcousticProfiles = artistAcousticKeys.associateWith { ak ->
            fun mean(map: Map<String, DoubleArray>): Float {
                val a = map[ak] ?: return -1f
                return if (a[1] > 0.0) (a[0] / a[1]).toFloat().coerceIn(0f, 1f) else -1f
            }
            val bpmArr = artistBpmSum[ak]
            AcousticSignature(
                energy = mean(artistEnergySum),
                bass = mean(artistBassSum),
                brightness = mean(artistBrightSum),
                punch = mean(artistPunchSum),
                tempoHint = if (bpmArr != null && bpmArr[1] > 0.0) (bpmArr[0] / bpmArr[1]).toInt() else 0,
                sampleCount = ((artistEnergySum[ak]?.get(1) ?: 0.0) + (artistBpmSum[ak]?.get(1) ?: 0.0)).toInt().coerceAtLeast(1)
            )
        }

        // Accumulators for target acoustic centroid (heavily weighted toward current session + recent positives)
        var energyNum = 0.0; var energyDen = 0.0
        var bassNum = 0.0; var bassDen = 0.0
        var brightNum = 0.0; var brightDen = 0.0
        var punchNum = 0.0; var punchDen = 0.0
        var bpmNum = 0.0; var bpmDen = 0.0

        fun accumulateAcoustic(feat: TrackFeatures?, artistKey: String, weight: Double) {
            if (weight <= 0.0) return
            val artSig = artistAcousticProfiles[artistKey]
            val e = feat?.energy?.takeIf { it >= 0f } ?: artSig?.energy ?: -1f
            val b = feat?.bass?.takeIf { it >= 0f } ?: artSig?.bass ?: -1f
            val br = feat?.brightness?.takeIf { it >= 0f } ?: artSig?.brightness ?: -1f
            val p = feat?.punch?.takeIf { it >= 0f } ?: artSig?.punch ?: -1f
            val bpm = feat?.bpm?.takeIf { it in 45..230 } ?: artSig?.tempoHint ?: 0
            if (e >= 0f) { energyNum += e * weight; energyDen += weight }
            if (b >= 0f) { bassNum += b * weight; bassDen += weight }
            if (br >= 0f) { brightNum += br * weight; brightDen += weight }
            if (p >= 0f) { punchNum += p * weight; punchDen += weight }
            if (bpm in 45..230) { bpmNum += bpm * weight; bpmDen += weight }
        }

        fun addTasteDelta(
            artistKey: String,
            displayArtist: String,
            feat: TrackFeatures?,
            script: String,
            delta: Double,
            acousticWeight: Double = 0.0
        ) {
            if (artistKey.isNotBlank()) {
                artistAffinity[artistKey] = (artistAffinity[artistKey] ?: 0.0) + delta
                if (delta > 0 && displayArtist.isNotBlank() && artistKey !in artistDisplay) {
                    artistDisplay[artistKey] = displayArtist.trim()
                }
            }
            if (feat != null) {
                for (m in feat.moodSet()) {
                    moodAffinity[m] = (moodAffinity[m] ?: 0.0) + delta * 0.62
                }
                val g = normalized(feat.genre)
                if (g.isNotBlank()) {
                    genreAffinity[g] = (genreAffinity[g] ?: 0.0) + delta * 0.55
                }
            }
            if (delta > 0 && (script == "cyr" || script == "lat")) {
                scriptWeights[script] = (scriptWeights[script] ?: 0.0) + delta
            }
            if (delta > 0 && acousticWeight > 0.0) {
                accumulateAcoustic(feat, artistKey, acousticWeight)
            }
        }

        // Systemic skip detection across distinct days (contextual single skip vs systemic multi-day skip)
        val trackSkipDays = mutableMapOf<String, MutableSet<LocalDate>>()
        val artistSkipDays = mutableMapOf<String, MutableSet<LocalDate>>()
        val sessionPositiveKeys = mutableSetOf<String>()
        val sessionPositiveIds = mutableSetOf<String>()
        val recentAnchorCandidates = mutableListOf<Pair<String, Double>>()
        var positiveSignalMass = 0.0

        val twoHoursMs = 2 * 3_600_000L
        val fourteenDaysMs = 14 * 86_400_000L

        for (sig in signals) {
            val type = sig.signalType() ?: continue
            val ageMs = (nowMs - sig.createdAt).coerceAtLeast(0L)
            val ageMin = ageMs / 60_000.0
            val ageDays = ageMs / 86_400_000.0
            val day = Instant.ofEpochMilli(sig.createdAt).atZone(zone).toLocalDate()
            val dpMatch = DayPart.fromId(sig.dayPart) == currentDayPart

            val baseTrack = allKnownTracks[sig.trackId]
            val feat = features[sig.trackId] ?: baseTrack?.let { SmartWaveEngine.quickFeatureOf(it) }
            val script = sig.script.ifBlank { baseTrack?.let { detectTrackScript(it.title, it.artist) }.orEmpty() }
            val eds = sig.editionSet().ifEmpty {
                baseTrack?.let { versions(normalized(it.title)).intersect(trackedEditions) }.orEmpty()
            }

            if (type == SignalType.QUICK_SKIP || type == SignalType.MID_SKIP) {
                trackSkipDays.getOrPut(sig.trackId) { mutableSetOf() }.add(day)
                if (sig.artistKey.isNotBlank()) {
                    artistSkipDays.getOrPut(sig.artistKey) { mutableSetOf() }.add(day)
                }
            }

            val layerMult = when {
                ageMs <= twoHoursMs -> 3.2 * exp(-ageMin / 55.0)
                ageMs <= fourteenDaysMs -> 1.6 * exp(-ageDays / 7.0)
                else -> (0.35 + 0.45 * exp(-ageDays / 30.0))
            } + (if (dpMatch && ageDays <= 45.0) 0.95 * exp(-ageDays / 21.0) else 0.0)

            val rawScore = when (type) {
                SignalType.REPLAY -> 2.4
                SignalType.ADD_PLAYLIST -> 2.2
                SignalType.LIKE -> 1.9
                SignalType.DOWNLOAD -> 1.8
                SignalType.COMPLETE -> 1.35
                SignalType.MANUAL_PICK -> 1.1
                SignalType.PARTIAL_LISTEN -> 0.45
                SignalType.MID_SKIP -> -0.22 // Contextual skip — gentle long-term nudge
                SignalType.QUICK_SKIP -> -0.35
                SignalType.DISLIKE -> -3.2
            }

            val weighted = rawScore * layerMult
            val isPositive = rawScore > 0.0
            val acousticW = if (isPositive && ageMs <= fourteenDaysMs) weighted else 0.0

            addTasteDelta(
                artistKey = sig.artistKey,
                displayArtist = baseTrack?.artist.orEmpty(),
                feat = feat,
                script = script,
                delta = weighted,
                acousticWeight = acousticW
            )

            if (isPositive) {
                positiveSignalMass += weighted
                if (ageMs <= twoHoursMs) {
                    sessionPositiveKeys.add(sig.canonicalKey)
                    sessionPositiveIds.add(sig.trackId)
                    if (sig.canonicalKey.isNotBlank()) {
                        recentAnchorCandidates.add(sig.canonicalKey to weighted)
                    }
                } else if (recentAnchorCandidates.size < 8 && ageDays <= 3.0 && sig.canonicalKey.isNotBlank()) {
                    recentAnchorCandidates.add(sig.canonicalKey to weighted * 0.5)
                }
                eds.forEach { ed -> editionPos[ed] = (editionPos[ed] ?: 0.0) + layerMult }
            } else if (type != SignalType.DISLIKE) {
                eds.forEach { ed -> editionNeg[ed] = (editionNeg[ed] ?: 0.0) + 0.6 * layerMult }
            }
        }

        val systemicSkippedIds = trackSkipDays.mapValues { it.value.size }.filterValues { it >= 2 }
        val systemicSkippedArtists = artistSkipDays.mapValues { it.value.size }.filterValues { it >= 2 }
        for ((ak, skipDays) in systemicSkippedArtists) {
            artistAffinity[ak] = (artistAffinity[ak] ?: 0.0) - (skipDays * 0.85).coerceAtMost(3.2)
        }

        // Long-term soft base: likes decay gently so old likes never overpower today's vibe
        likes.forEachIndexed { index, track ->
            val decay = (0.30 + 0.70 * exp(-index / 16.0)).coerceIn(0.30, 1.0)
            val feat = features[track.id] ?: SmartWaveEngine.quickFeatureOf(track)
            val script = detectTrackScript(track.title, track.artist)
            addTasteDelta(
                artistKey = mainArtist(track.artist),
                displayArtist = track.artist,
                feat = feat,
                script = script,
                delta = 1.05 * decay,
                acousticWeight = 0.40 * decay
            )
            val eds = versions(normalized(track.title)).intersect(trackedEditions)
            eds.forEach { ed -> editionPos[ed] = (editionPos[ed] ?: 0.0) + 0.85 * decay }
        }

        frequent.take(25).forEach { track ->
            val feat = features[track.id] ?: SmartWaveEngine.quickFeatureOf(track)
            addTasteDelta(
                artistKey = mainArtist(track.artist),
                displayArtist = track.artist,
                feat = feat,
                script = detectTrackScript(track.title, track.artist),
                delta = 0.55,
                acousticWeight = 0.30
            )
        }

        // When no telemetry signals exist yet, use recent tracks as instant context proxy
        if (signals.isEmpty()) {
            recent.take(10).forEachIndexed { i, track ->
                val w = 1.4 * exp(-i / 4.0)
                val feat = features[track.id] ?: SmartWaveEngine.quickFeatureOf(track)
                val key = canonicalTrackKey(track)
                if (i < 5) {
                    sessionPositiveKeys.add(key)
                    sessionPositiveIds.add(track.id)
                    recentAnchorCandidates.add(key to w)
                }
                addTasteDelta(
                    artistKey = mainArtist(track.artist),
                    displayArtist = track.artist,
                    feat = feat,
                    script = detectTrackScript(track.title, track.artist),
                    delta = w,
                    acousticWeight = w
                )
            }
        }

        // Apply active session skips strongly to mood vector
        for ((m, pen) in sessionSkippedMoods) {
            moodAffinity[m] = (moodAffinity[m] ?: 0.0) - pen
        }
        for ((ak, cnt) in sessionSkippedArtists) {
            artistAffinity[ak] = (artistAffinity[ak] ?: 0.0) - cnt * 1.1
        }

        // Compute edition affinity (-1..+1, positive means user enjoys this edition type)
        val editionAffinity = trackedEditions.associateWith { ed ->
            val p = editionPos[ed] ?: 0.0
            val n = editionNeg[ed] ?: 0.0
            if (p + n <= 0.1) 0.0 else ((p - n * 1.15) / (p + n + 1.5)).coerceIn(-1.0, 1.0)
        }

        // Script affinity normalized to share (0..1)
        val scriptTotal = scriptWeights.values.sum()
        val scriptAffinity = if (scriptTotal > 0.5) {
            scriptWeights.mapValues { (it.value / scriptTotal).coerceIn(0.0, 1.0) }
        } else emptyMap()

        // Co-listen boosts seeded from top 5 recent anchor tracks
        val recentAnchors = recentAnchorCandidates
            .groupBy { it.first }
            .mapValues { it.value.sumOf { p -> p.second } }
            .entries.sortedByDescending { it.value }
            .take(5)
            .map { it.key }
        val anchorSet = recentAnchors.toSet()
        val anchorArtists = anchorSet.mapNotNull { it.substringBefore('|').takeIf(String::isNotBlank) }.toSet()

        val coTrackBoosts = mutableMapOf<String, Double>()
        val coArtistBoosts = mutableMapOf<String, Double>()
        for (edge in coListen) {
            if (edge.fromKey in anchorSet) {
                val recency = exp(-((nowMs - edge.updatedAt).coerceAtLeast(0L) / 86_400_000.0) / 21.0)
                val b = (ln(1.0 + edge.weight.toDouble()) * 1.35 * (0.45 + 0.55 * recency)).coerceAtMost(3.2)
                coTrackBoosts[edge.toKey] = maxOf(coTrackBoosts[edge.toKey] ?: 0.0, b)
                if (edge.toArtist.isNotBlank()) {
                    coArtistBoosts[edge.toArtist] = (coArtistBoosts[edge.toArtist] ?: 0.0) + b * 0.55
                }
            } else if (edge.fromArtist in anchorArtists && edge.toArtist.isNotBlank()) {
                val b = (ln(1.0 + edge.weight.toDouble()) * 0.45).coerceAtMost(1.4)
                coArtistBoosts[edge.toArtist] = (coArtistBoosts[edge.toArtist] ?: 0.0) + b
            }
        }

        val rankedMoods = moodAffinity.entries.filter { it.value > 0.2 }.sortedByDescending { it.value }
        val rankedArtists = artistAffinity.entries.filter { it.value > 0.5 }.sortedByDescending { it.value }
        val confidence = ((positiveSignalMass * 0.14) + (likes.size * 0.06) + (recent.size * 0.04))
            .coerceIn(0.0, 1.0).toFloat()

        return CurrentVibeVector(
            dayPart = currentDayPart,
            confidence = confidence,
            dominantMood = rankedMoods.firstOrNull()?.key,
            secondaryMood = rankedMoods.getOrNull(1)?.takeIf {
                rankedMoods.firstOrNull()?.let { top -> it.value >= top.value * 0.52 } == true
            }?.key,
            artistAffinity = artistAffinity,
            moodAffinity = moodAffinity,
            genreAffinity = genreAffinity,
            targetEnergy = if (energyDen > 0.1) (energyNum / energyDen).toFloat().coerceIn(0f, 1f) else -1f,
            targetBass = if (bassDen > 0.1) (bassNum / bassDen).toFloat().coerceIn(0f, 1f) else -1f,
            targetBrightness = if (brightDen > 0.1) (brightNum / brightDen).toFloat().coerceIn(0f, 1f) else -1f,
            targetPunch = if (punchDen > 0.1) (punchNum / punchDen).toFloat().coerceIn(0f, 1f) else -1f,
            targetBpm = if (bpmDen > 0.1) (bpmNum / bpmDen).toInt().coerceIn(45, 220) else 0,
            artistAcousticProfiles = artistAcousticProfiles,
            editionAffinity = editionAffinity,
            scriptAffinity = scriptAffinity,
            coListenTrackBoosts = coTrackBoosts,
            coListenArtistBoosts = coArtistBoosts.mapValues { it.value.coerceAtMost(2.5) },
            systemicSkippedIds = systemicSkippedIds,
            systemicSkippedArtists = systemicSkippedArtists,
            sessionPositiveKeys = sessionPositiveKeys,
            sessionPositiveIds = sessionPositiveIds,
            topArtistsNow = rankedArtists.take(8).map { it.key },
            topDisplayArtistsNow = rankedArtists.take(6).map { artistDisplay[it.key] ?: it.key },
            recentAnchorKeys = recentAnchors
        )
    }

    /**
     * Computes acoustic affinity score between candidate features (or artist profile)
     * and the user's current vibe centroid. Returns roughly [-3.8, +3.2].
     */
    fun acousticMatchScore(
        vibe: CurrentVibeVector,
        feat: TrackFeatures?,
        artistKey: String
    ): Double {
        val artSig = vibe.artistAcousticProfiles[artistKey]
        val e = feat?.energy?.takeIf { it >= 0f } ?: artSig?.energy ?: -1f
        val b = feat?.bass?.takeIf { it >= 0f } ?: artSig?.bass ?: -1f
        val br = feat?.brightness?.takeIf { it >= 0f } ?: artSig?.brightness ?: -1f
        val p = feat?.punch?.takeIf { it >= 0f } ?: artSig?.punch ?: -1f
        val bpm = feat?.bpm?.takeIf { it in 45..230 } ?: artSig?.tempoHint ?: 0

        var weightedErr = 0.0
        var totalW = 0.0
        fun addDim(actual: Float, target: Float, weight: Double) {
            if (actual >= 0f && target >= 0f) {
                weightedErr += abs(actual - target) * weight
                totalW += weight
            }
        }
        addDim(e, vibe.targetEnergy, 1.35)
        addDim(b, vibe.targetBass, 0.9)
        addDim(br, vibe.targetBrightness, 0.7)
        addDim(p, vibe.targetPunch, 0.85)
        if (bpm in 45..230 && vibe.targetBpm in 45..230) {
            // Support half/double-time equivalence (e.g., 75 vs 150 BPM)
            val d1 = abs(bpm - vibe.targetBpm)
            val d2 = abs(bpm * 2 - vibe.targetBpm)
            val d3 = abs(bpm - vibe.targetBpm * 2)
            val minDiff = minOf(d1, d2, d3).toDouble()
            weightedErr += (minDiff / 75.0).coerceIn(0.0, 1.0) * 1.1
            totalW += 1.1
        }
        if (totalW <= 0.0) return 0.0
        val avgErr = (weightedErr / totalW).coerceIn(0.0, 1.0)
        val sim = 1.0 - avgErr
        return when {
            sim >= 0.78 -> (sim - 0.50) * 6.4 // up to +3.2
            sim >= 0.55 -> (sim - 0.55) * 4.5
            else -> -((0.55 - sim) * 7.6).coerceAtMost(3.8)
        }
    }
}
