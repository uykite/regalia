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
    nowMs: Long = System.currentTimeMillis()
): List<Track> {
    val weekAgo = nowMs - 7L * 86_400_000L
    val frequent = lib.frequent.filterNot { it.id in dislikedIds }
    val forgottenLikes = lib.rows
        .filter { it.liked > 0L && it.track.id !in dislikedIds && (it.lastPlay == 0L || it.lastPlay < weekAgo) }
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
    maxArtists: Int = 5
): List<String> {
    val scores = mutableMapOf<String, Int>()
    val displayNames = mutableMapOf<String, String>()
    for (row in lib.rows) {
        if (row.track.id in dislikedIds || row.track.local) continue
        val key = mainArtist(row.track.artist)
        if (key.isBlank()) continue
        val weight = (if (row.liked > 0L) 3 else 0) + row.plays.coerceAtMost(20)
        if (weight <= 0) continue
        scores[key] = (scores[key] ?: 0) + weight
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
    limit: Int = 12
): List<Track> {
    val scores = mutableMapOf<String, Int>()
    val representative = mutableMapOf<String, Track>()
    for (row in lib.rows) {
        val artist = row.track.artist.trim()
        if (artist.isBlank() || row.track.local) continue
        val key = mainArtist(artist)
        if (key.isBlank()) continue
        val weight = (if (row.liked > 0L) 4 else 0) + row.plays.coerceAtMost(25) + (if (row.lastPlay > 0L) 1 else 0)
        if (weight <= 0) continue
        scores[key] = (scores[key] ?: 0) + weight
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
