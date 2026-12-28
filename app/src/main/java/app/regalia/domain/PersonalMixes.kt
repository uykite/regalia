package app.regalia.domain

import app.regalia.data.Library

data class PersonalMix(
    val id: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val badgeRes: Int,
    val tracks: List<Track> = emptyList()
)

fun buildReplayMix(
    lib: Library,
    dislikedIds: Set<String>,
    nowMs: Long = System.currentTimeMillis(),
    signals: List<ListeningSignal> = emptyList(),
    profile: TasteProfile? = null
): List<Track> {
    val weekAgo = nowMs - 7L * 86_400_000L
    val sysSkipped = profile?.systemicSkippedIds.orEmpty()
    val replayIds = signals.asSequence()
        .filter { it.signalType() == SignalType.REPLAY || it.signalType() == SignalType.COMPLETE }
        .groupingBy { it.trackId }
        .eachCount()
    val frequent = lib.frequent
        .filterNot { it.id in dislikedIds || (sysSkipped[it.id] ?: 0) >= 3 }
        .sortedByDescending { (replayIds[it.id] ?: 0) * 3 + (lib.rows.firstOrNull { r -> r.track.id == it.id }?.plays ?: 0) }
    val forgottenLikes = lib.rows
        .filter {
            it.liked > 0L && it.track.id !in dislikedIds &&
                (sysSkipped[it.track.id] ?: 0) < 3 &&
                (it.lastPlay == 0L || it.lastPlay < weekAgo)
        }
        .sortedByDescending { it.liked }
        .map { it.track }

    val merged = mutableListOf<Track>()
    val maxLen = maxOf(frequent.size, forgottenLikes.size)
    for (i in 0 until maxLen) {
        frequent.getOrNull(i)?.let { merged += it }
        forgottenLikes.getOrNull(i)?.let { merged += it }
    }
    return merged.distinctBy(::canonicalTrackKey).take(30)
}

fun buildFavoriteArtistsPool(
    lib: Library,
    dislikedIds: Set<String>,
    maxArtists: Int = 5,
    profile: TasteProfile? = null
): List<String> {
    val scores = mutableMapOf<String, Double>()
    val displayNames = mutableMapOf<String, String>()
    for (row in lib.rows) {
        if (row.track.id in dislikedIds || row.track.local) continue
        val key = mainArtist(row.track.artist)
        if (key.isBlank()) continue
        val base = (if (row.liked > 0L) 3.0 else 0.0) + row.plays.coerceAtMost(20).toDouble()
        val affBoost = (profile?.artistAffinity?.get(key) ?: 0.0).coerceAtLeast(-6.0) * 2.5
        val weight = base + affBoost
        if (weight <= 0.0) continue
        scores[key] = (scores[key] ?: 0.0) + weight
        if (key !in displayNames && row.track.artist.isNotBlank()) {
            displayNames[key] = row.track.artist.trim()
        }
    }
    return scores.entries
        .sortedByDescending { it.value }
        .take(maxArtists)
        .map { displayNames[it.key] ?: it.key }
}

fun buildPersonalArtistRail(
    lib: Library,
    fallbackChart: List<Track>,
    limit: Int = 12,
    profile: TasteProfile? = null
): List<Track> {
    val scores = mutableMapOf<String, Double>()
    val representative = mutableMapOf<String, Track>()
    for (row in lib.rows) {
        val artist = row.track.artist.trim()
        if (artist.isBlank() || row.track.local) continue
        val key = mainArtist(artist)
        if (key.isBlank()) continue
        val aff = (profile?.artistAffinity?.get(key) ?: 0.0) * 2.5
        val weight = (if (row.liked > 0L) 4.0 else 0.0) + row.plays.coerceAtMost(25) + (if (row.lastPlay > 0L) 1.0 else 0.0) + aff
        if (weight <= 0.0) continue
        scores[key] = (scores[key] ?: 0.0) + weight
        val existing = representative[key]
        if (existing == null || (existing.art.isBlank() && row.track.art.isNotBlank())) {
            representative[key] = row.track
        }
    }
    val personal = scores.entries
        .sortedByDescending { it.value }
        .mapNotNull { representative[it.key] }
        .take(limit)
    if (personal.isNotEmpty()) return personal
    return fallbackChart.filter { it.artist.isNotBlank() }.distinctBy { mainArtist(it.artist) }.take(limit)
}
