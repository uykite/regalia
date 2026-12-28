package app.regalia.ui

import app.regalia.domain.Track
import app.regalia.domain.TrackFeatures
import app.regalia.domain.TrackMood
import app.regalia.domain.WaveConfig
import app.regalia.domain.WaveReason

data class WaveUiState(
    val loading: Boolean = false,
    val replenishing: Boolean = false,
    val error: Int? = null,
    val config: WaveConfig = WaveConfig(),
    val reasons: Map<String, WaveReason> = emptyMap(),
    val feedbackNotice: Int? = null,
    val pulseTime: Long = 0L,
    val pulsePositive: Boolean = true,
    val anchorTrack: Track? = null
)

internal fun TrackFeatures.displayMoods(): List<TrackMood> = moodSet().toList()
internal fun Track.matchesMood(mood: TrackMood, features: Map<String, TrackFeatures>, fallback: (Track) -> TrackFeatures): Boolean {
    val feat = features[id] ?: fallback(this)
    return mood in feat.moodSet()
}
