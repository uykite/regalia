package app.regalia.domain

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

enum class TrackMood(val id: String) {
    AGGRESSIVE("aggressive"),
    ENERGETIC("energetic"),
    HAPPY("happy"),
    CALM("calm"),
    SAD("sad"),
    NIGHT("night");

    companion object {
        fun fromId(id: String): TrackMood? = entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

enum class WaveCharacter(val id: String) {
    DEFAULT("default"),
    UNFAMILIAR("unfamiliar"),
    FAMILIAR("familiar"),
    POPULAR("popular");

    companion object {
        fun fromId(id: String): WaveCharacter = entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
    }
}

@Serializable
data class WaveConfig(
    val character: WaveCharacter = WaveCharacter.DEFAULT,
    val mood: TrackMood? = null,
    val hideLiked: Boolean = false
)

@Serializable
data class TrackFeatures(
    val trackId: String,
    val moods: List<String> = emptyList(),
    val genre: String = "",
    val tags: List<String> = emptyList(),
    val bpm: Int = 0,
    val energy: Float = -1f,
    val analyzedAt: Long = 0L
) {
    fun moodSet(): Set<TrackMood> = moods.mapNotNull(TrackMood::fromId).toSet()
}

data class WaveFeedback(
    val trackId: String,
    val artistKey: String,
    val rating: Int,
    val disliked: Boolean,
    val updatedAt: Long,
    val track: Track? = null
)

sealed class WaveReason {
    data class SimilarTo(val title: String, val artist: String) : WaveReason()
    data class LikedNow(val title: String) : WaveReason()
    data class FavoriteArtist(val artist: String) : WaveReason()
    data class MoodMatch(val mood: TrackMood) : WaveReason()
    data object Discovery : WaveReason()
    data object Surprise : WaveReason()
    data object ColdStart : WaveReason()
}

data class WaveCandidate(
    val track: Track,
    val seedTrack: Track? = null,
    val seedWeight: Double = 1.0,
    val fromSessionLike: Boolean = false,
    val fromArtistExpand: Boolean = false,
    val fromMoodQuery: Boolean = false,
    val fromExploration: Boolean = false
)

data class WavePick(
    val track: Track,
    val score: Double,
    val reason: WaveReason
)

data class TasteProfile(
    val artistAffinity: Map<String, Double>,
    val moodAffinity: Map<TrackMood, Double>,
    val genreAffinity: Map<String, Double>,
    val dislikedIds: Set<String>,
    val dislikedKeys: Set<String>,
    val likedIds: Set<String>,
    val likedKeys: Set<String>,
    val recentIds: Set<String>,
    val topArtists: Set<String>,
    val recentPlayedAt: Map<String, Long> = emptyMap(),
    val sessionSkippedArtists: Map<String, Int> = emptyMap(),
    val sessionSkippedSeeds: Set<String> = emptySet()
)

fun canonicalTrackKey(track: Track): String {
    val artist = mainArtist(track.artist)
    val title = plainTitle(track.title, artist)
    val cleanArtist = artist.ifBlank { normalized(track.artist) }
    val cleanTitle = title.ifBlank { normalized(track.title) }
    return "$cleanArtist|$cleanTitle"
}

private val waveJunkEditions = setOf("karaoke", "commentary", "demo", "extended")

fun isEligibleWaveTrack(track: Track): Boolean {
    if (track.preview || track.title.isBlank() || track.url.isBlank()) return false
    if (track.duration in 1L..39_999L || track.duration > 660_000L) return false
    val rawTitle = normalized(track.title)
    if (rawTitle.isBlank()) return false
    if (!track.musicCatalog && nonSongVideo.containsMatchIn(rawTitle)) return false
    val editions = versions(rawTitle)
    if (editions.any { it in waveJunkEditions }) return false
    return true
}

private val moodLexicons: Map<TrackMood, List<String>> = mapOf(
    TrackMood.AGGRESSIVE to listOf(
        "phonk", "drift phonk", "metal", "heavy metal", "death metal", "metalcore", "nu metal",
        "hardstyle", "hardcore", "drill", "uk drill", "rage", "trap metal", "punk", "industrial",
        "dark trap", "screamo", "dubstep", "riddim", "breakcore", "gabber", "aggressive", "angry",
        "violent", "brutal", "riot", "mosh", "distortion", "bass boosted", "shadowraze",
        "фонк", "метал", "агрессив", "хардкор", "дрилл", "брейккор", "хардстайл", "панк",
        "жестк", "жёстк", "рейв", "мясо", "зло", "гнев"
    ),
    TrackMood.ENERGETIC to listOf(
        "edm", "dance", "house", "tech house", "electro house", "techno", "dnb", "drum and bass",
        "club", "workout", "gym", "hype", "party", "upbeat", "trap", "hip hop", "hiphop", "rap",
        "rock", "alt rock", "electro", "electronic", "big room", "bass house", "future bass",
        "energy", "energetic", "pump", "banger", "fast", "running", "cardio", "uk garage",
        "энергич", "бодр", "кач", "драйв", "клуб", "танцев", "хип хоп", "рэп", "рок", "трениров",
        "электроник", "быстр", "заряд", "тусов"
    ),
    TrackMood.HAPPY to listOf(
        "pop", "disco", "nu disco", "funk", "summer", "sunny", "tropical", "dance pop", "indie pop",
        "cheerful", "happy", "feel good", "bright", "joy", "smile", "sunshine", "good vibes",
        "groovy", "sweet", "fresh", "uplifting", "bossa", "reggae", "afrobeat", "synth pop",
        "летн", "позитив", "весел", "радост", "поп", "счаст", "солнц", "улыбк", "добр", "легк",
        "лето", "праздник"
    ),
    TrackMood.CALM to listOf(
        "ambient", "lofi", "lo fi", "chill", "chillout", "chillwave", "acoustic", "piano",
        "classical", "jazz", "study", "sleep", "soft", "instrumental", "downtempo", "folk",
        "meditation", "relax", "calm", "peaceful", "gentle", "quiet", "minimal", "soul",
        "calm down", "breezy", "serene", "cozy", "reading", "focus", "nature",
        "спокойн", "чилл", "эмбиент", "акустик", "лоуфай", "релакс", "сон", "тиш", "мягк",
        "инструментал", "пианин", "джаз", "уют", "медитац", "фолк"
    ),
    TrackMood.SAD to listOf(
        "sad", "melancholy", "melancholic", "emo", "heartbreak", "lonely", "loneliness",
        "depressive", "depression", "ballad", "post punk", "shoegaze", "darkwave", "slowed",
        "reverb", "grunge", "cry", "tears", "broken", "pain", "miss you", "hurt", "sorrow",
        "doomer", "blues", "gloomy", "goth", "tragic", "goodbye", "alone", "numb",
        "груст", "тоск", "печал", "лирик", "постпанк", "пост панк", "эмо", "одиноч", "слез",
        "слёз", "депресс", "боль", "расставан", "скучаю", "холод", "устал", "пустот"
    ),
    TrackMood.NIGHT to listOf(
        "synthwave", "retrowave", "darksynth", "vaporwave", "midnight", "night", "night drive",
        "drive", "atmospheric", "wave", "witch house", "cloud rap", "dark r&b", "dark rnb",
        "r&b", "rnb", "deep house", "trance", "progressive", "space", "cosmic", "neon",
        "late night", "after hours", "nocturnal", "cyberpunk", "dreamy", "dream pop", "trip hop",
        "ноч", "неон", "синтвейв", "ночной", "космос", "вечер", "луна", "дорог", "город",
        "атмосфер", "мистич", "туман", "киберпанк", "полноч"
    )
)

private val opposingMoods: Map<TrackMood, Set<TrackMood>> = mapOf(
    TrackMood.AGGRESSIVE to setOf(TrackMood.CALM, TrackMood.HAPPY),
    TrackMood.ENERGETIC to setOf(TrackMood.CALM, TrackMood.SAD),
    TrackMood.HAPPY to setOf(TrackMood.AGGRESSIVE, TrackMood.SAD),
    TrackMood.CALM to setOf(TrackMood.AGGRESSIVE, TrackMood.ENERGETIC),
    TrackMood.SAD to setOf(TrackMood.HAPPY, TrackMood.ENERGETIC),
    TrackMood.NIGHT to setOf(TrackMood.HAPPY)
)

private fun countLexiconMatches(haystack: String, phrases: List<String>): Double {
    if (haystack.isBlank()) return 0.0
    val padded = " $haystack "
    var score = 0.0
    for (raw in phrases) {
        val phrase = normalized(raw)
        if (phrase.isEmpty()) continue
        if (phrase.length <= 3) {
            if (padded.contains(" $phrase ")) score += 1.0
        } else {
            if (padded.contains(" $phrase ") || haystack.contains(phrase)) score += 1.0
        }
    }
    return score
}

fun classifyTrackMoods(
    title: String,
    artist: String,
    genre: String = "",
    tags: List<String> = emptyList(),
    bpm: Int = 0,
    energy: Float = -1f,
    durationMs: Long = 0L
): List<TrackMood> {
    val cleanGenre = normalized(genre)
    val cleanTags = normalized(tags.joinToString(" "))
    val cleanTitle = normalized("$title $artist")
    val scores = mutableMapOf<TrackMood, Double>()

    for (mood in TrackMood.entries) {
        val lexicon = moodLexicons[mood].orEmpty()
        var s = 0.0
        s += countLexiconMatches(cleanGenre, lexicon) * 2.6
        s += countLexiconMatches(cleanTags, lexicon) * 1.9
        s += countLexiconMatches(cleanTitle, lexicon) * 1.35
        scores[mood] = s
    }

    if (bpm > 0) {
        when {
            bpm >= 145 -> {
                scores[TrackMood.AGGRESSIVE] = scores.getValue(TrackMood.AGGRESSIVE) + 1.2
                scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.4
            }
            bpm in 134..144 -> {
                scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.5
                scores[TrackMood.AGGRESSIVE] = scores.getValue(TrackMood.AGGRESSIVE) + 0.65
            }
            bpm in 118..133 -> {
                scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.35
                scores[TrackMood.HAPPY] = scores.getValue(TrackMood.HAPPY) + 0.7
                scores[TrackMood.NIGHT] = scores.getValue(TrackMood.NIGHT) + 0.35
            }
            bpm in 104..117 -> {
                scores[TrackMood.HAPPY] = scores.getValue(TrackMood.HAPPY) + 0.9
                scores[TrackMood.NIGHT] = scores.getValue(TrackMood.NIGHT) + 0.6
            }
            bpm in 40..94 -> {
                scores[TrackMood.CALM] = scores.getValue(TrackMood.CALM) + 1.35
                scores[TrackMood.SAD] = scores.getValue(TrackMood.SAD) + 0.85
            }
        }
    }

    if (energy >= 0f) {
        when {
            energy >= 0.78f -> {
                scores[TrackMood.AGGRESSIVE] = scores.getValue(TrackMood.AGGRESSIVE) + (if (bpm >= 134) 1.65 else 1.0)
                scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.25
            }
            energy >= 0.64f -> {
                scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.15
            }
            energy in 0.0f..0.46f -> {
                scores[TrackMood.CALM] = scores.getValue(TrackMood.CALM) + 1.3
                scores[TrackMood.SAD] = scores.getValue(TrackMood.SAD) + 0.55
            }
            energy in 0.46f..0.60f -> {
                scores[TrackMood.NIGHT] = scores.getValue(TrackMood.NIGHT) + 0.45
                scores[TrackMood.CALM] = scores.getValue(TrackMood.CALM) + 0.35
            }
        }
    }

    val rawTitleNorm = normalized(title)
    val trackVersions = versions(rawTitleNorm)
    if ("slow" in trackVersions) {
        scores[TrackMood.SAD] = scores.getValue(TrackMood.SAD) + 1.8
        scores[TrackMood.NIGHT] = scores.getValue(TrackMood.NIGHT) + 1.1
    }
    if ("acoustic" in trackVersions || "instrumental" in trackVersions) {
        scores[TrackMood.CALM] = scores.getValue(TrackMood.CALM) + 1.7
    }
    if ("speed" in trackVersions) {
        scores[TrackMood.ENERGETIC] = scores.getValue(TrackMood.ENERGETIC) + 1.5
    }
    if (durationMs in 40_000L..125_000L && energy >= 0.68f) {
        scores[TrackMood.AGGRESSIVE] = scores.getValue(TrackMood.AGGRESSIVE) + 0.5
    }

    val ranked = scores.entries
        .filter { it.value >= 1.15 }
        .sortedByDescending { it.value }

    if (ranked.isNotEmpty()) {
        val top = ranked.first()
        val second = ranked.getOrNull(1)?.takeIf {
            it.value >= top.value * 0.58 && it.value >= 1.35 && it.key !in opposingMoods[top.key].orEmpty()
        }
        return listOfNotNull(top.key, second?.key)
    }

    // Smart fallback when genre/BPM/energy are weak but present
    if (bpm >= 120 || energy >= 0.62f) return listOf(TrackMood.ENERGETIC)
    if (bpm in 40..94 || energy in 0f..0.46f) return listOf(TrackMood.CALM)
    if (cleanGenre.isNotBlank()) return listOf(TrackMood.NIGHT)
    return emptyList()
}

private fun recencyDecay(updatedAt: Long, nowMs: Long): Double {
    if (updatedAt <= 0L || nowMs <= updatedAt) return 1.0
    val ageDays = (nowMs - updatedAt) / 86_400_000.0
    return (0.45 + 0.55 * exp(-ageDays / 21.0)).coerceIn(0.45, 1.0)
}

object SmartWaveEngine {
    fun buildTasteProfile(
        likes: List<Track>,
        recent: List<Track>,
        frequent: List<Track>,
        feedback: List<WaveFeedback>,
        features: Map<String, TrackFeatures>,
        nowMs: Long = System.currentTimeMillis(),
        recentPlayedAt: Map<String, Long> = emptyMap(),
        sessionSkippedArtists: Map<String, Int> = emptyMap(),
        sessionSkippedSeeds: Set<String> = emptySet()
    ): TasteProfile {
        val artistAffinity = mutableMapOf<String, Double>()
        val moodAffinity = mutableMapOf<TrackMood, Double>()
        val genreAffinity = mutableMapOf<String, Double>()
        val dislikedIds = mutableSetOf<String>()
        val dislikedKeys = mutableSetOf<String>()
        val likedIds = likes.mapTo(mutableSetOf()) { it.id }
        val likedKeys = likes.mapTo(mutableSetOf()) { canonicalTrackKey(it) }
        val recentIds = recent.mapTo(mutableSetOf()) { it.id }

        fun addWeight(artistKey: String, feat: TrackFeatures?, delta: Double) {
            if (artistKey.isNotBlank()) {
                artistAffinity[artistKey] = (artistAffinity[artistKey] ?: 0.0) + delta
            }
            if (feat != null) {
                for (m in feat.moodSet()) {
                    moodAffinity[m] = (moodAffinity[m] ?: 0.0) + delta * 0.55
                }
                val g = normalized(feat.genre)
                if (g.isNotBlank()) {
                    genreAffinity[g] = (genreAffinity[g] ?: 0.0) + delta * 0.5
                }
            }
        }

        likes.forEachIndexed { index, track ->
            val decay = (0.55 + 0.45 * exp(-index / 18.0)).coerceIn(0.55, 1.0)
            val feat = features[track.id] ?: quickFeatureOf(track)
            addWeight(mainArtist(track.artist), feat, 1.65 * decay)
        }

        frequent.take(30).forEach { track ->
            val feat = features[track.id] ?: quickFeatureOf(track)
            addWeight(mainArtist(track.artist), feat, 0.7)
        }

        for (fb in feedback) {
            val decay = recencyDecay(fb.updatedAt, nowMs)
            val feat = features[fb.trackId] ?: fb.track?.let(::quickFeatureOf)
            val artistKey = fb.artistKey.ifBlank { fb.track?.let { mainArtist(it.artist) }.orEmpty() }
            if (fb.disliked) {
                dislikedIds.add(fb.trackId)
                fb.track?.let { dislikedKeys.add(canonicalTrackKey(it)) }
                addWeight(artistKey, feat, -3.5 * decay)
            } else {
                when {
                    fb.rating >= 2 -> {
                        likedIds.add(fb.trackId)
                        fb.track?.let { likedKeys.add(canonicalTrackKey(it)) }
                        addWeight(artistKey, feat, 2.2 * decay)
                    }
                    fb.rating == 1 -> addWeight(artistKey, feat, 0.7 * decay)
                    fb.rating == -1 -> addWeight(artistKey, feat, -0.8 * decay)
                }
            }
        }

        val topArtists = artistAffinity.entries
            .filter { it.value >= 1.8 }
            .sortedByDescending { it.value }
            .take(25)
            .mapTo(mutableSetOf()) { it.key }

        return TasteProfile(
            artistAffinity = artistAffinity,
            moodAffinity = moodAffinity,
            genreAffinity = genreAffinity,
            dislikedIds = dislikedIds,
            dislikedKeys = dislikedKeys,
            likedIds = likedIds,
            likedKeys = likedKeys,
            recentIds = recentIds,
            topArtists = topArtists,
            recentPlayedAt = recentPlayedAt,
            sessionSkippedArtists = sessionSkippedArtists,
            sessionSkippedSeeds = sessionSkippedSeeds
        )
    }

    fun selectSeeds(
        likes: List<Track>,
        recent: List<Track>,
        frequent: List<Track>,
        feedback: List<WaveFeedback>,
        config: WaveConfig,
        features: Map<String, TrackFeatures>,
        count: Int = 5,
        usedSeedIds: Set<String> = emptySet(),
        sessionSeeds: List<Track> = emptyList(),
        rng: Random = Random.Default
    ): List<Pair<Track, Double>> {
        val blocked = feedback.filter { it.disliked }
        val dislikedIds = blocked.mapTo(mutableSetOf()) { it.trackId }
        val dislikedKeys = blocked.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
        val explicitLikeBoost = feedback
            .filter { !it.disliked && it.rating >= 2 }
            .associate { it.trackId to it.updatedAt }

        val weighted = linkedMapOf<String, Pair<Track, Double>>()
        fun consider(track: Track, baseWeight: Double, fromSession: Boolean = false) {
            if (track.id in dislikedIds || track.preview || track.title.isBlank()) return
            if (dislikedKeys.isNotEmpty() && canonicalTrackKey(track) in dislikedKeys) return
            var w = baseWeight
            if (track.id in explicitLikeBoost) w += 0.55
            if (!fromSession && track.id in usedSeedIds) w *= 0.15
            if (config.mood != null) {
                val feat = features[track.id] ?: quickFeatureOf(track)
                val moods = feat.moodSet()
                when {
                    config.mood in moods -> w += 2.6
                    moods.any { it in opposingMoods[config.mood].orEmpty() } -> w *= 0.35
                }
            }
            val prev = weighted[track.id]
            if (prev == null || w > prev.second) weighted[track.id] = track to w
        }

        sessionSeeds.forEachIndexed { i, track ->
            val recency = 2.3 * (0.75 + 0.25 * exp(-i / 3.0))
            consider(track, recency, fromSession = true)
        }
        likes.forEachIndexed { i, track ->
            val recency = 1.0 + 1.1 * exp(-i / 14.0)
            consider(track, recency)
        }
        frequent.take(20).forEachIndexed { i, track ->
            consider(track, 0.85 + 0.4 * exp(-i / 10.0))
        }
        recent.take(20).forEachIndexed { i, track ->
            consider(track, 0.65 + 0.3 * exp(-i / 8.0))
        }

        if (weighted.isEmpty()) return emptyList()

        // Weighted sampling without replacement (Gumbel-top-k style) for organic seed rotation
        val jittered = weighted.values.map { pair ->
            val u = rng.nextDouble(0.001, 0.999)
            val jitter = -ln(-ln(u)) * 0.35
            pair to (pair.second + jitter)
        }.sortedByDescending { it.second }.map { it.first }

        val chosen = mutableListOf<Pair<Track, Double>>()
        val usedArtists = mutableSetOf<String>()

        // Ensure balanced representation across YouTube and SoundCloud if both exist
        val ytFirst = jittered.firstOrNull { !it.first.sc }
        val scFirst = jittered.firstOrNull { it.first.sc }
        if (ytFirst != null && scFirst != null && count >= 2) {
            chosen.add(ytFirst)
            usedArtists.add(mainArtist(ytFirst.first.artist))
            val scArtist = mainArtist(scFirst.first.artist)
            if (scArtist !in usedArtists) {
                chosen.add(scFirst)
                usedArtists.add(scArtist)
            }
        }

        for (pair in jittered) {
            if (chosen.size >= count) break
            if (chosen.any { it.first.id == pair.first.id }) continue
            val artist = mainArtist(pair.first.artist)
            if (artist.isNotBlank() && artist in usedArtists) continue
            chosen.add(pair)
            if (artist.isNotBlank()) usedArtists.add(artist)
        }

        // Fill remaining slots if there were fewer unique artists than count
        if (chosen.size < count) {
            for (pair in jittered) {
                if (chosen.size >= count) break
                if (chosen.none { it.first.id == pair.first.id }) chosen.add(pair)
            }
        }
        return chosen
    }

    fun rankAndSample(
        candidates: List<WaveCandidate>,
        profile: TasteProfile,
        config: WaveConfig,
        features: Map<String, TrackFeatures>,
        alreadyPlayedKeys: Set<String>,
        recentQueueArtists: List<String> = emptyList(),
        count: Int = 15,
        rng: Random = Random.Default,
        nowMs: Long = System.currentTimeMillis()
    ): List<WavePick> {
        if (candidates.isEmpty() || count <= 0) return emptyList()

        data class Grouped(
            val track: Track,
            val key: String,
            val bestSeed: WaveCandidate,
            val seedKeys: MutableSet<String>,
            val coOccurCount: Int,
            val fromSessionLike: Boolean,
            val fromMoodQuery: Boolean,
            val fromExploration: Boolean
        )

        val grouped = linkedMapOf<String, Grouped>()
        for (cand in candidates) {
            val t = cand.track
            if (!isEligibleWaveTrack(t)) continue
            val key = canonicalTrackKey(t)
            if (t.id in profile.dislikedIds || key in profile.dislikedKeys) continue
            if (key in alreadyPlayedKeys) continue
            val isLiked = t.id in profile.likedIds || key in profile.likedKeys
            if (isLiked && (config.hideLiked || config.character == WaveCharacter.UNFAMILIAR)) continue

            val existing = grouped[key]
            val seedId = cand.seedTrack?.id ?: "query:${when { cand.fromMoodQuery -> "mood"; cand.fromExploration -> "exp"; else -> "gen" }}"
            if (existing == null) {
                grouped[key] = Grouped(
                    track = t,
                    key = key,
                    bestSeed = cand,
                    seedKeys = mutableSetOf(seedId),
                    coOccurCount = 1,
                    fromSessionLike = cand.fromSessionLike,
                    fromMoodQuery = cand.fromMoodQuery,
                    fromExploration = cand.fromExploration && cand.seedTrack == null && !cand.fromSessionLike
                )
            } else {
                val addedSeed = existing.seedKeys.add(seedId)
                val preferNew = (cand.fromSessionLike && !existing.fromSessionLike) ||
                    (cand.seedWeight > existing.bestSeed.seedWeight) ||
                    (cand.track.musicCatalog && !existing.track.musicCatalog)
                val strongLikedSeed = (existing.bestSeed.seedTrack != null || cand.seedTrack != null ||
                    existing.fromSessionLike || cand.fromSessionLike)
                grouped[key] = existing.copy(
                    track = if (cand.track.musicCatalog && !existing.track.musicCatalog) cand.track else existing.track,
                    bestSeed = if (preferNew) cand else existing.bestSeed,
                    coOccurCount = if (addedSeed) existing.coOccurCount + 1 else existing.coOccurCount,
                    fromSessionLike = existing.fromSessionLike || cand.fromSessionLike,
                    fromMoodQuery = existing.fromMoodQuery || cand.fromMoodQuery,
                    fromExploration = (existing.fromExploration || cand.fromExploration) && !strongLikedSeed
                )
            }
        }

        if (grouped.isEmpty()) return emptyList()

        val maxMoodAff = profile.moodAffinity.values.maxOfOrNull { abs(it) }?.coerceAtLeast(1.0) ?: 1.0
        val maxGenreAff = profile.genreAffinity.values.maxOfOrNull { abs(it) }?.coerceAtLeast(1.0) ?: 1.0
        val topUserGenre = profile.genreAffinity.entries.maxByOrNull { it.value }?.key.orEmpty()

        data class ScoredEntry(
            val pick: WavePick,
            val seedId: String,
            val explorationEligible: Boolean,
            val explorationScore: Double
        )

        val scored = grouped.values.map { g ->
            val t = g.track
            val artistKey = mainArtist(t.artist)
            val isLiked = t.id in profile.likedIds || g.key in profile.likedKeys
            val isRecent = t.id in profile.recentIds
            val feat = features[t.id] ?: quickFeatureOf(t)
            val moods = feat.moodSet()
            val genreNorm = normalized(feat.genre.ifBlank { t.genre })

            var score = g.bestSeed.seedWeight * 3.0
            score += (g.coOccurCount - 1) * 2.2
            if (g.fromSessionLike) score += 1.4
            if (g.fromMoodQuery && config.mood != null) score += 2.2

            val rawArtistAff = profile.artistAffinity[artistKey] ?: 0.0
            score += when {
                rawArtistAff > 0 -> rawArtistAff.coerceAtMost(4.0) * 0.55
                else -> rawArtistAff * 1.4 // stronger penalty for disliked/skipped artists
            }

            // Cross-session recency cooldown
            val lastPlayed = profile.recentPlayedAt[g.key] ?: 0L
            if (lastPlayed > 0L && nowMs > lastPlayed) {
                val ageHours = (nowMs - lastPlayed) / 3_600_000.0
                val familiar = config.character == WaveCharacter.FAMILIAR
                score -= when {
                    ageHours < 6.0 -> if (familiar) 1.5 else 7.5
                    ageHours < 24.0 -> if (familiar) 0.6 else 4.5
                    ageHours < 72.0 -> if (familiar) 0.0 else 2.2
                    else -> 0.0
                }
            }

            // Real-time session skip steering
            val sessionSkips = profile.sessionSkippedArtists[artistKey] ?: 0
            if (sessionSkips > 0) score -= sessionSkips * 3.8
            val primarySeedId = g.bestSeed.seedTrack?.id.orEmpty()
            if (primarySeedId.isNotEmpty() && primarySeedId in profile.sessionSkippedSeeds) {
                score -= 2.4
            }
            // Keep exploration tracks mainly for surprise slots in DEFAULT and suppressed in FAMILIAR mode
            if (g.fromExploration && g.bestSeed.seedTrack == null) {
                when (config.character) {
                    WaveCharacter.DEFAULT -> score -= 1.5
                    WaveCharacter.FAMILIAR -> score -= 4.5
                    else -> Unit
                }
            }

            val opposesActiveMood = config.mood != null && moods.any { it in opposingMoods[config.mood].orEmpty() }
            if (config.mood != null) {
                when {
                    config.mood in moods -> score += 4.2
                    opposesActiveMood -> score -= 4.5
                    moods.isEmpty() -> score -= 0.4
                }
            } else if (moods.isNotEmpty()) {
                val moodVec = moods.sumOf { (profile.moodAffinity[it] ?: 0.0) / maxMoodAff } / moods.size
                score += moodVec * 1.8
            }

            if (genreNorm.isNotBlank()) {
                val genreVec = (profile.genreAffinity[genreNorm] ?: 0.0) / maxGenreAff
                score += genreVec * 1.2
            }

            when (config.character) {
                WaveCharacter.DEFAULT -> {
                    if (isRecent) score -= 1.2
                    if (isLiked) score -= 0.5
                }
                WaveCharacter.UNFAMILIAR -> {
                    if (isRecent) score -= 2.8
                    if (artistKey in profile.topArtists) score -= 1.1
                    else score += 1.4
                }
                WaveCharacter.FAMILIAR -> {
                    if (isLiked) score += 3.8
                    if (artistKey in profile.topArtists) score += 2.5
                }
                WaveCharacter.POPULAR -> {
                    score += ln(1.0 + t.plays.coerceAtLeast(0L)).coerceAtMost(22.0) * 0.48
                }
            }

            if (t.musicCatalog) score += 0.9
            if (t.verified) score += 0.55
            if (config.character != WaveCharacter.POPULAR && t.plays > 0) {
                score += ln(1.0 + t.plays.toDouble()).coerceAtMost(20.0) * 0.12
            }

            val reason = when {
                g.fromSessionLike && g.bestSeed.seedTrack != null ->
                    WaveReason.LikedNow(g.bestSeed.seedTrack.title)
                config.mood != null && config.mood in moods ->
                    WaveReason.MoodMatch(config.mood)
                g.bestSeed.seedTrack != null ->
                    WaveReason.SimilarTo(g.bestSeed.seedTrack.title, g.bestSeed.seedTrack.artist)
                g.fromExploration ->
                    WaveReason.Surprise
                artistKey in profile.topArtists ->
                    WaveReason.FavoriteArtist(t.artist)
                profile.likedIds.isEmpty() ->
                    WaveReason.ColdStart
                else ->
                    WaveReason.Discovery
            }

            val diffGenre = genreNorm.isBlank() || topUserGenre.isBlank() || genreNorm != topUserGenre
            val explorationEligible = !isLiked && !isRecent &&
                rawArtistAff >= 0.0 &&
                !opposesActiveMood &&
                artistKey !in profile.topArtists &&
                (g.fromExploration || (g.bestSeed.seedTrack == null && diffGenre))

            val expScore = (if (g.fromExploration) 3.0 else 1.0) +
                (if (config.mood != null && config.mood in moods) 2.5 else 0.0) +
                (if (t.musicCatalog) 0.9 else 0.0) +
                (if (t.verified) 0.6 else 0.0) +
                ln(1.0 + t.plays.coerceAtLeast(0L)).coerceAtMost(20.0) * 0.18

            val seedId = g.bestSeed.seedTrack?.id ?: "query:${when { g.fromMoodQuery -> "mood"; g.fromExploration -> "exp"; else -> "gen" }}"
            ScoredEntry(WavePick(t, score, reason), seedId, explorationEligible, expScore)
        }.toMutableList()

        val selected = mutableListOf<WavePick>()
        val recentArtistsWindow = recentQueueArtists.takeLast(6).toMutableList()
        val chosenArtistCounts = mutableMapOf<String, Int>()
        val chosenSeedCounts = mutableMapOf<String, Int>()
        val maxArtistPerBatch = when (config.character) {
            WaveCharacter.UNFAMILIAR -> 1
            WaveCharacter.FAMILIAR -> 3
            WaveCharacter.DEFAULT, WaveCharacter.POPULAR -> 2
        }
        val poolLimit = if (config.character == WaveCharacter.FAMILIAR) 6 else 12
        val sampleTemp = if (config.character == WaveCharacter.FAMILIAR) 1.25 else 1.85

        fun artistPenalty(artistKey: String): Double {
            if (artistKey.isBlank()) return 0.0
            var penalty = 0.0
            val lastIdx = recentArtistsWindow.lastIndexOf(artistKey)
            if (lastIdx >= 0) {
                val distance = recentArtistsWindow.size - lastIdx
                penalty += when (distance) {
                    1 -> 14.0
                    2 -> 9.0
                    3 -> 5.5
                    4 -> 3.0
                    else -> 1.8
                }
            }
            val totalArtistCount = chosenArtistCounts[artistKey] ?: 0
            if (totalArtistCount > 0) penalty += 3.5 * totalArtistCount
            return penalty
        }

        fun seedPenalty(seedId: String): Double {
            if (seedId.isBlank() || seedId.startsWith("query:")) return 0.0
            val c = chosenSeedCounts[seedId] ?: 0
            return minOf(c * 1.1, 2.6)
        }

        fun isSurpriseSlot(slotIndex: Int): Boolean = when (config.character) {
            WaveCharacter.DEFAULT -> slotIndex >= 3 && (slotIndex + 1) % 5 == 0 // 4, 9, 14...
            WaveCharacter.UNFAMILIAR -> slotIndex >= 2 && (slotIndex + 2) % 4 == 0 // 2, 6, 10...
            WaveCharacter.POPULAR -> slotIndex >= 4 && (slotIndex + 1) % 6 == 0 // 5, 11...
            WaveCharacter.FAMILIAR -> false
        }

        for (slotIndex in 0 until minOf(count, scored.size)) {
            val useSurprise = isSurpriseSlot(slotIndex)
            val underCap = scored.filter { entry ->
                val a = mainArtist(entry.pick.track.artist)
                a.isBlank() || (chosenArtistCounts[a] ?: 0) < maxArtistPerBatch
            }
            val basePool = underCap.ifEmpty { scored }
            val spacedPool = basePool.filter { entry ->
                val a = mainArtist(entry.pick.track.artist)
                a.isBlank() || a !in recentArtistsWindow.takeLast(3)
            }.ifEmpty { basePool }

            val surprisePool = if (useSurprise) {
                spacedPool.filter { it.explorationEligible }
                    .map { it to (it.explorationScore - artistPenalty(mainArtist(it.pick.track.artist))) }
                    .sortedByDescending { it.second }
                    .take(5)
            } else emptyList()

            val chosenEntry: ScoredEntry
            val finalPick: WavePick
            if (surprisePool.isNotEmpty()) {
                val bestS = surprisePool.first().second
                val weights = surprisePool.map { exp(((it.second - bestS) / 1.6).coerceIn(-6.0, 0.0)) }
                val sumW = weights.sum()
                var target = rng.nextDouble() * sumW
                var chosenIdx = 0
                for (i in weights.indices) {
                    target -= weights[i]
                    if (target <= 0.0) { chosenIdx = i; break }
                }
                chosenEntry = surprisePool[chosenIdx].first
                finalPick = chosenEntry.pick.copy(reason = WaveReason.Surprise)
            } else {
                val ranked = spacedPool.map { entry ->
                    val artistKey = mainArtist(entry.pick.track.artist)
                    entry to (entry.pick.score - artistPenalty(artistKey) - seedPenalty(entry.seedId))
                }.sortedByDescending { it.second }

                // Wider soft temperature sampling among close-scoring candidates to keep sessions fresh without picking penalized/skipped tracks
                val bestScore = ranked.first().second
                val closePool = ranked.filter { it.second >= bestScore - 3.5 }
                val topPool = closePool.take(minOf(poolLimit, closePool.size))
                val weights = topPool.map { exp(((it.second - bestScore) / sampleTemp).coerceIn(-6.0, 0.0)) }
                val sumW = weights.sum()
                var target = rng.nextDouble() * sumW
                var chosenIdx = 0
                for (i in weights.indices) {
                    target -= weights[i]
                    if (target <= 0.0) { chosenIdx = i; break }
                }
                chosenEntry = topPool[chosenIdx].first
                finalPick = chosenEntry.pick
            }

            selected.add(finalPick)
            scored.remove(chosenEntry)

            val artistKey = mainArtist(finalPick.track.artist)
            if (artistKey.isNotBlank()) {
                recentArtistsWindow.add(artistKey)
                if (recentArtistsWindow.size > 6) recentArtistsWindow.removeAt(0)
                chosenArtistCounts[artistKey] = (chosenArtistCounts[artistKey] ?: 0) + 1
            }
            if (chosenEntry.seedId.isNotBlank()) {
                chosenSeedCounts[chosenEntry.seedId] = (chosenSeedCounts[chosenEntry.seedId] ?: 0) + 1
            }
        }

        return selected
    }

    fun selectDailySeeds(
        likes: List<Track>,
        feedback: List<WaveFeedback>,
        features: Map<String, TrackFeatures>,
        daySeed: Long,
        count: Int = 6
    ): List<Pair<Track, Double>> {
        val blocked = feedback.filter { it.disliked }
        val dislikedIds = blocked.mapTo(mutableSetOf()) { it.trackId }
        val dislikedKeys = blocked.mapNotNullTo(mutableSetOf()) { it.track?.let(::canonicalTrackKey) }
        val pool = likes.filter { it.id !in dislikedIds && !it.preview && it.title.isNotBlank() &&
            (dislikedKeys.isEmpty() || canonicalTrackKey(it) !in dislikedKeys) }
        if (pool.isEmpty()) return emptyList()

        val rng = Random(daySeed)
        val recentSlice = pool.take(12)
        val broaderPool = pool.drop(12).shuffled(rng)
        val ordered = (recentSlice.shuffled(Random(daySeed xor 0x33AAL)) + broaderPool)
            .distinctBy(Track::id)

        val chosen = mutableListOf<Pair<Track, Double>>()
        val usedArtists = mutableSetOf<String>()

        // Ensure balanced representation of both YouTube and SoundCloud likes
        val ytFirst = ordered.firstOrNull { !it.sc }
        val scFirst = ordered.firstOrNull { it.sc }
        if (ytFirst != null && scFirst != null && count >= 2) {
            chosen.add(ytFirst to 1.8)
            usedArtists.add(mainArtist(ytFirst.artist))
            val scArtist = mainArtist(scFirst.artist)
            if (scArtist !in usedArtists) {
                chosen.add(scFirst to 1.8)
                usedArtists.add(scArtist)
            }
        }

        for (t in ordered) {
            if (chosen.size >= count) break
            if (chosen.any { it.first.id == t.id }) continue
            val artist = mainArtist(t.artist)
            if (artist.isNotBlank() && artist in usedArtists) continue
            val weight = if (t in recentSlice) 1.55 else 1.25
            chosen.add(t to weight)
            if (artist.isNotBlank()) usedArtists.add(artist)
        }
        if (chosen.size < count) {
            for (t in ordered) {
                if (chosen.size >= count) break
                if (chosen.none { it.first.id == t.id }) chosen.add(t to 1.1)
            }
        }
        return chosen
    }

    fun buildDailyMix(
        similarCandidates: List<WaveCandidate>,
        explorationCandidates: List<WaveCandidate>,
        likes: List<Track>,
        profile: TasteProfile,
        features: Map<String, TrackFeatures>,
        fallbackChart: List<Track>,
        daySeed: Long,
        count: Int = 25
    ): List<Track> {
        val rng = Random(daySeed)
        val eligibleLikes = likes.filter { t ->
            isEligibleWaveTrack(t) &&
                t.id !in profile.dislikedIds &&
                canonicalTrackKey(t) !in profile.dislikedKeys
        }.distinctBy(::canonicalTrackKey)

        // Cold start: no liked tracks at all -> use filtered charts
        if (eligibleLikes.isEmpty() && similarCandidates.isEmpty()) {
            return fallbackChart
                .filter { isEligibleWaveTrack(it) && it.id !in profile.dislikedIds && canonicalTrackKey(it) !in profile.dislikedKeys }
                .distinctBy(::canonicalTrackKey)
                .shuffled(rng)
                .take(count)
        }

        // 1. ~15% liked tracks (4 out of 25), distinct artists, rotated daily
        val likedTarget = if (eligibleLikes.isEmpty()) 0 else (count * 0.16).toInt().coerceIn(1, minOf(4, eligibleLikes.size))
        val likedShuffled = eligibleLikes.shuffled(Random(daySeed xor 0x51A7L))
        val likedPicks = mutableListOf<Track>()
        val likedArtists = mutableSetOf<String>()
        for (t in likedShuffled) {
            if (likedPicks.size >= likedTarget) break
            val a = mainArtist(t.artist)
            if (a.isNotBlank() && a in likedArtists) continue
            likedPicks.add(t)
            if (a.isNotBlank()) likedArtists.add(a)
        }
        if (likedPicks.size < likedTarget) {
            for (t in likedShuffled) {
                if (likedPicks.size >= likedTarget) break
                if (likedPicks.none { it.id == t.id }) likedPicks.add(t)
            }
        }
        val usedKeys = likedPicks.mapTo(mutableSetOf(), ::canonicalTrackKey)

        // 2. ~10% variety / exploration tracks (2-3 out of 25)
        val varietyTarget = if (explorationCandidates.isNotEmpty() && count >= 10) {
            (count * 0.10).toInt().coerceAtLeast(2)
        } else 0
        val varietyPicks = if (varietyTarget > 0) {
            rankAndSample(
                candidates = explorationCandidates.map { it.copy(fromExploration = true) },
                profile = profile,
                config = WaveConfig(character = WaveCharacter.UNFAMILIAR, hideLiked = true),
                features = features,
                alreadyPlayedKeys = usedKeys,
                count = varietyTarget,
                rng = Random(daySeed xor 0x2F91L)
            ).map { it.track }
        } else emptyList()
        varietyPicks.forEach { usedKeys.add(canonicalTrackKey(it)) }

        // 3. ~75% similar tracks (18-19 out of 25), NO random global charts mixed in
        val similarTarget = (count - likedPicks.size - varietyPicks.size).coerceAtLeast(0)
        val similarPicks = if (similarTarget > 0 && similarCandidates.isNotEmpty()) {
            rankAndSample(
                candidates = similarCandidates,
                profile = profile,
                config = WaveConfig(character = WaveCharacter.DEFAULT, hideLiked = true),
                features = features,
                alreadyPlayedKeys = usedKeys,
                count = similarTarget,
                rng = Random(daySeed xor 0x1337L)
            ).map { it.track }
        } else emptyList()
        similarPicks.forEach { usedKeys.add(canonicalTrackKey(it)) }

        // 4. Interleave evenly: start with similar, weave liked & variety smoothly
        val result = mutableListOf<Track>()
        val simQueue = similarPicks.toMutableList()
        val likeQueue = likedPicks.toMutableList()
        val varQueue = varietyPicks.toMutableList()

        // Desired slot positions for variety & liked tracks within 25
        val varietySlots = if (varQueue.isEmpty()) emptySet()
        else setOf(7, 16, 23).take(varQueue.size).toSet()
        val likedSlots = if (likeQueue.isEmpty()) emptySet()
        else listOf(3, 10, 14, 20).take(likeQueue.size).toSet()

        fun takeBestFrom(list: MutableList<Track>, lastArtist: String): Track? {
            if (list.isEmpty()) return null
            val idx = list.indexOfFirst { mainArtist(it.artist) != lastArtist }.takeIf { it >= 0 } ?: 0
            return list.removeAt(idx)
        }

        val totalPlanned = simQueue.size + likeQueue.size + varQueue.size
        for (slot in 0 until totalPlanned) {
            val lastArtist = result.lastOrNull()?.let { mainArtist(it.artist) }.orEmpty()
            val pick = when {
                slot in varietySlots && varQueue.isNotEmpty() -> takeBestFrom(varQueue, lastArtist)
                slot in likedSlots && likeQueue.isNotEmpty() -> takeBestFrom(likeQueue, lastArtist)
                simQueue.isNotEmpty() -> takeBestFrom(simQueue, lastArtist)
                likeQueue.isNotEmpty() -> takeBestFrom(likeQueue, lastArtist)
                varQueue.isNotEmpty() -> takeBestFrom(varQueue, lastArtist)
                else -> null
            } ?: break
            result.add(pick)
        }

        // Top up only if personalised pool was smaller than count:
        // first remaining similar -> remaining likes -> last-resort chart
        if (result.size < count) {
            val extraLikes = eligibleLikes.filterNot { canonicalTrackKey(it) in usedKeys }
            for (t in extraLikes) {
                if (result.size >= count) break
                result.add(t)
                usedKeys.add(canonicalTrackKey(t))
            }
        }
        if (result.size < count && similarCandidates.isEmpty() && eligibleLikes.size < 3) {
            val extraChart = fallbackChart
                .filter { isEligibleWaveTrack(it) && it.id !in profile.dislikedIds &&
                    canonicalTrackKey(it) !in profile.dislikedKeys && canonicalTrackKey(it) !in usedKeys }
                .distinctBy(::canonicalTrackKey)
                .shuffled(rng)
            for (t in extraChart) {
                if (result.size >= count) break
                result.add(t)
                usedKeys.add(canonicalTrackKey(t))
            }
        }
        return result.take(count)
    }

    fun quickFeatureOf(track: Track): TrackFeatures {
        val moods = classifyTrackMoods(
            title = track.title,
            artist = track.artist,
            genre = track.genre,
            tags = track.tags,
            durationMs = track.duration
        )
        return TrackFeatures(
            trackId = track.id,
            moods = moods.map(TrackMood::id),
            genre = track.genre,
            tags = track.tags
        )
    }
}
