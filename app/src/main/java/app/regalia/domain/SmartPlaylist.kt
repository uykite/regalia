package app.regalia.domain

import app.regalia.R
import app.regalia.data.Library
import kotlinx.serialization.Serializable

@Serializable
data class SmartRule(
    val mood: String = "",
    val minBpm: Int = 0,
    val maxBpm: Int = 0,
    val minEnergy: Float = 0f,
    val query: String = "",
    val onlyLikes: Boolean = false,
    val unplayedOnly: Boolean = false,
    val recentDays: Int = 0,
    val sortBy: String = "recent",
    val limit: Int = 40
)

data class SmartPlaylist(
    val id: String,
    val name: String,
    val rule: SmartRule,
    val builtIn: Boolean = false,
    val nameRes: Int = 0
)

fun builtInSmartPlaylists(): List<SmartPlaylist> = listOf(
    SmartPlaylist(
        id = "smart:fast",
        name = "130+ BPM",
        rule = SmartRule(minBpm = 130, sortBy = "bpm_desc", limit = 40),
        builtIn = true,
        nameRes = R.string.smart_fast
    ),
    SmartPlaylist(
        id = "smart:night",
        name = "Night vibe",
        rule = SmartRule(mood = "night", sortBy = "recent", limit = 40),
        builtIn = true,
        nameRes = R.string.smart_night
    ),
    SmartPlaylist(
        id = "smart:unplayed",
        name = "Unplayed likes",
        rule = SmartRule(onlyLikes = true, unplayedOnly = true, sortBy = "liked_desc", limit = 40),
        builtIn = true,
        nameRes = R.string.smart_unplayed
    ),
    SmartPlaylist(
        id = "smart:month",
        name = "Top 30 days",
        rule = SmartRule(recentDays = 30, sortBy = "plays_desc", limit = 40),
        builtIn = true,
        nameRes = R.string.smart_month
    )
)

fun evaluateSmartPlaylist(
    rule: SmartRule,
    lib: Library,
    localTracks: List<Track>,
    events: List<PlayEvent>,
    features: Map<String, TrackFeatures>,
    nowMs: Long = System.currentTimeMillis()
): List<Track> {
    val rowsById = lib.rows.associateBy { it.track.id }
    val cutoff = if (rule.recentDays > 0) nowMs - rule.recentDays * 86_400_000L else 0L
    val recentEventCounts = if (cutoff > 0L) {
        events.filter { it.playedAt >= cutoff }.groupingBy { it.trackId }.eachCount()
    } else emptyMap()
    val pool = (if (rule.onlyLikes) lib.likes else (lib.rows.map { it.track } + localTracks))
        .distinctBy(Track::id)
    val q = normalized(rule.query)
    val targetMood = rule.mood.takeIf { it.isNotBlank() }?.let(TrackMood::fromId)

    val filtered = pool.filter { track ->
        val row = rowsById[track.id]
        val feat = features[track.id]
        val plays = row?.plays ?: 0
        val lastPlay = row?.lastPlay ?: 0L

        if (rule.unplayedOnly && plays > 0) return@filter false
        if (cutoff > 0L) {
            val playedRecently = (recentEventCounts[track.id] ?: 0) > 0 || lastPlay >= cutoff
            if (!playedRecently) return@filter false
        }
        if (targetMood != null) {
            if (feat == null || targetMood !in feat.moodSet()) return@filter false
        }
        if (rule.minBpm > 0) {
            val bpm = feat?.bpm ?: 0
            if (bpm < rule.minBpm) return@filter false
        }
        if (rule.maxBpm > 0) {
            val bpm = feat?.bpm ?: 0
            if (bpm <= 0 || bpm > rule.maxBpm) return@filter false
        }
        if (rule.minEnergy > 0f) {
            val energy = feat?.energy ?: 0f
            if (energy < rule.minEnergy) return@filter false
        }
        if (q.isNotEmpty()) {
            val matches = normalized(track.title).contains(q) ||
                normalized(track.artist).contains(q) ||
                normalized(track.album).contains(q) ||
                normalized(track.genre).contains(q) ||
                (feat != null && normalized(feat.genre).contains(q))
            if (!matches) return@filter false
        }
        true
    }

    val sorted = when (rule.sortBy) {
        "plays_desc" -> filtered.sortedByDescending {
            if (cutoff > 0L) recentEventCounts[it.id] ?: rowsById[it.id]?.plays ?: 0
            else rowsById[it.id]?.plays ?: 0
        }
        "bpm_desc" -> filtered.sortedByDescending { features[it.id]?.bpm ?: 0 }
        "liked_desc" -> filtered.sortedByDescending { rowsById[it.id]?.liked ?: 0L }
        "title" -> filtered.sortedBy { it.title.lowercase() }
        else -> filtered.sortedByDescending { maxOf(rowsById[it.id]?.lastPlay ?: 0L, rowsById[it.id]?.liked ?: 0L) }
    }
    return sorted.take(rule.limit.coerceIn(5, 100))
}
