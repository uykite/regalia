package app.regalia.domain

import app.regalia.data.Library
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Serializable
data class PlayEvent(
    val trackId: String,
    val artist: String,
    val genre: String,
    val durationMs: Long,
    val playedAt: Long
)

enum class StatsPeriod(val days: Int?) {
    DAYS_7(7),
    DAYS_30(30),
    ALL_TIME(null)
}

data class ArtistStat(
    val name: String,
    val plays: Int,
    val minutes: Long,
    val sampleTrack: Track?
)

data class ListeningSummary(
    val totalPlays: Int = 0,
    val totalMinutes: Long = 0L,
    val uniqueTracks: Int = 0,
    val uniqueArtists: Int = 0,
    val topTracks: List<Pair<Track, Int>> = emptyList(),
    val topArtists: List<ArtistStat> = emptyList(),
    val topGenres: List<Pair<String, Int>> = emptyList(),
    val moodBreakdown: List<Pair<TrackMood, Float>> = emptyList(),
    val avgBpm: Int = 0,
    val dailyCounts: List<Pair<Long, Int>> = emptyList(),
    val streakDays: Int = 0
)

fun computeListeningStats(
    period: StatsPeriod,
    lib: Library,
    events: List<PlayEvent>,
    features: Map<String, TrackFeatures>,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault()
): ListeningSummary {
    val cutoff = period.days?.let { nowMs - it * 86_400_000L } ?: Long.MIN_VALUE
    val filteredEvents = events.filter { it.playedAt >= cutoff }

    // Fall back to legacy LibraryTrack.plays when play_events has no entries for this window yet.
    val effectiveEvents: List<PlayEvent> = if (filteredEvents.isNotEmpty()) {
        filteredEvents
    } else {
        buildList {
            for (row in lib.rows) {
                if (row.plays <= 0) continue
                if (period.days != null && row.lastPlay < cutoff) continue
                val genre = features[row.track.id]?.genre?.ifBlank { row.track.genre } ?: row.track.genre
                val dur = row.track.duration.takeIf { it > 0L } ?: 180_000L
                val stamp = row.lastPlay.takeIf { it > 0L } ?: nowMs
                repeat(row.plays.coerceAtMost(250)) {
                    add(
                        PlayEvent(
                            trackId = row.track.id,
                            artist = row.track.artist,
                            genre = genre,
                            durationMs = dur,
                            playedAt = stamp
                        )
                    )
                }
            }
        }
    }

    if (effectiveEvents.isEmpty()) {
        val emptyDays = (13 downTo 0).map { offset ->
            LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zone).minusDays(offset.toLong())
                .atStartOfDay(zone).toInstant().toEpochMilli() to 0
        }
        return ListeningSummary(dailyCounts = emptyDays)
    }

    val totalPlays = effectiveEvents.size
    val totalMs = effectiveEvents.sumOf { it.durationMs.takeIf { d -> d > 0L } ?: 180_000L }
    val totalMinutes = (totalMs / 60_000L).coerceAtLeast(if (totalPlays > 0) 1L else 0L)

    val trackPlayCounts = effectiveEvents.groupingBy { it.trackId }.eachCount()
    val uniqueTracks = trackPlayCounts.size
    val topTracks = trackPlayCounts.entries
        .mapNotNull { (id, count) -> lib.byId[id]?.let { it to count } }
        .sortedByDescending { it.second }
        .take(10)

    val artistGroups = mutableMapOf<String, MutableList<PlayEvent>>()
    val artistDisplay = mutableMapOf<String, String>()
    for (ev in effectiveEvents) {
        val key = mainArtist(ev.artist).ifBlank { ev.artist.trim().lowercase() }
        if (key.isBlank()) continue
        artistGroups.getOrPut(key) { mutableListOf() }.add(ev)
        if (key !in artistDisplay && ev.artist.isNotBlank()) {
            artistDisplay[key] = ev.artist.trim()
        }
    }
    val uniqueArtists = artistGroups.size
    val topArtists = artistGroups.entries
        .map { (key, list) ->
            val minutes = list.sumOf { it.durationMs.takeIf { d -> d > 0L } ?: 180_000L } / 60_000L
            val sample = list.firstNotNullOfOrNull { lib.byId[it.trackId] }
            ArtistStat(
                name = artistDisplay[key] ?: key,
                plays = list.size,
                minutes = minutes.coerceAtLeast(1L),
                sampleTrack = sample
            )
        }
        .sortedByDescending { it.plays }
        .take(8)

    val genreCounts = mutableMapOf<String, Int>()
    for (ev in effectiveEvents) {
        val g = (features[ev.trackId]?.genre?.ifBlank { ev.genre } ?: ev.genre).trim()
        if (g.isNotBlank()) {
            genreCounts[g] = (genreCounts[g] ?: 0) + 1
        }
    }
    val topGenres = genreCounts.entries
        .sortedByDescending { it.value }
        .take(6)
        .map { it.key to it.value }

    val moodWeights = mutableMapOf<TrackMood, Double>()
    var bpmSum = 0L
    var bpmCount = 0
    for (ev in effectiveEvents) {
        val feat = features[ev.trackId] ?: continue
        feat.moodSet().forEach { mood ->
            moodWeights[mood] = (moodWeights[mood] ?: 0.0) + 1.0
        }
        if (feat.bpm in 40..240) {
            bpmSum += feat.bpm
            bpmCount++
        }
    }
    val moodTotal = moodWeights.values.sum().coerceAtLeast(1.0)
    val moodBreakdown = moodWeights.entries
        .sortedByDescending { it.value }
        .map { it.key to (it.value / moodTotal).toFloat() }
    val avgBpm = if (bpmCount > 0) (bpmSum / bpmCount).toInt() else 0

    // 14-day daily activity buckets
    val today = LocalDate.ofInstant(Instant.ofEpochMilli(nowMs), zone)
    val playsByDate = effectiveEvents.groupingBy {
        LocalDate.ofInstant(Instant.ofEpochMilli(it.playedAt), zone)
    }.eachCount()

    val dailyCounts = (13 downTo 0).map { daysAgo ->
        val date = today.minusDays(daysAgo.toLong())
        val startMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        startMs to (playsByDate[date] ?: 0)
    }

    // Active consecutive days streak ending today or yesterday
    val activeDates = playsByDate.keys
    var streak = 0
    var cursor = if (today in activeDates) today else today.minusDays(1)
    while (cursor in activeDates) {
        streak++
        cursor = cursor.minusDays(1)
    }

    return ListeningSummary(
        totalPlays = totalPlays,
        totalMinutes = totalMinutes,
        uniqueTracks = uniqueTracks,
        uniqueArtists = uniqueArtists,
        topTracks = topTracks,
        topArtists = topArtists,
        topGenres = topGenres,
        moodBreakdown = moodBreakdown,
        avgBpm = avgBpm,
        dailyCounts = dailyCounts,
        streakDays = streak
    )
}
