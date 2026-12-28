package app.regalia.widget

import kotlinx.serialization.Serializable

@Serializable
enum class WidgetThemeStyle(val id: String) {
    AUTO_COVER("auto_cover"),
    BENTO_DARK("bento_dark"),
    BENTO_LIGHT("bento_light"),
    GLASS("glass"),
    MATERIAL_YOU("material_you"),
    APP_THEME("app_theme");

    companion object {
        fun fromId(id: String?): WidgetThemeStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO_COVER
    }
}

@Serializable
enum class DeckSkin(val id: String) {
    VINYL("vinyl"),
    CD("cd"),
    CASSETTE("cassette");

    companion object {
        fun fromId(id: String?): DeckSkin =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: VINYL
    }
}

@Serializable
enum class ShelfSource(val id: String) {
    RECENT("recent"),
    LIKES("likes"),
    PLAYLISTS("playlists"),
    REPLAY_MIX("replay_mix"),
    OFFLINE("offline");

    companion object {
        fun fromId(id: String?): ShelfSource =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: RECENT
    }
}

@Serializable
enum class WidgetStatsPeriod(val id: String) {
    DAYS_7("days_7"),
    DAYS_30("days_30"),
    ALL_TIME("all_time");

    companion object {
        fun fromId(id: String?): WidgetStatsPeriod =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DAYS_7
    }
}

@Serializable
enum class WidgetKind(val id: String) {
    PLAYER("player"),
    VINYL("vinyl"),
    POSTER("poster"),
    DECK("deck"),
    AURA("aura"),
    MOODS("moods"),
    SHELF("shelf"),
    STATS("stats");

    companion object {
        fun fromId(id: String?): WidgetKind =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: PLAYER
    }
}

@Serializable
data class WidgetConfig(
    val style: WidgetThemeStyle = WidgetThemeStyle.AUTO_COVER,
    val opacity: Int = 94,
    val cornerRadiusDp: Int = 24,
    val showWaveform: Boolean = true,
    val showLyrics: Boolean = false,
    val deckSkin: DeckSkin = DeckSkin.VINYL,
    val shelfSource: ShelfSource = ShelfSource.RECENT,
    val statsPeriod: WidgetStatsPeriod = WidgetStatsPeriod.DAYS_7
) {
    fun clamped(): WidgetConfig = copy(
        opacity = opacity.coerceIn(30, 100),
        cornerRadiusDp = cornerRadiusDp.coerceIn(14, 30)
    )
}

@Serializable
data class WidgetQueueItem(
    val queueIndex: Int,
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long = 0L,
    val art: String = ""
)

@Serializable
data class WidgetShelfItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val art: String = "",
    val kind: String = "track",
    val payload: String = ""
)

@Serializable
data class WidgetStatsBlock(
    val streakDays: Int = 0,
    val totalMinutes: Long = 0L,
    val totalPlays: Int = 0,
    val uniqueArtists: Int = 0,
    val topArtist: String = "",
    val topMoodId: String = "",
    val avgBpm: Int = 0,
    val dailyCounts: List<Int> = List(14) { 0 }
)

@Serializable
data class WidgetSnapshot(
    val title: String = "",
    val artist: String = "",
    val art: String = "",
    val playing: Boolean = false,
    val liked: Boolean = false,
    val waveActive: Boolean = false,
    val trackId: String = "",
    val sourceLabel: String = "",
    val bpm: Int = 0,
    val durationMs: Long = 0L,
    val elapsedMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeatMode: Int = 0,
    val activeMoodId: String = "",
    val waveReason: String = "",
    val lyricLine: String = "",
    val waveformBars: List<Float> = emptyList(),
    val upcoming: List<WidgetQueueItem> = emptyList(),
    val shelfBySource: Map<String, List<WidgetShelfItem>> = emptyMap(),
    val statsByPeriod: Map<String, WidgetStatsBlock> = emptyMap(),
    val appBgHex: String = "#0B0D12",
    val appAccentHex: String = "#0066FF",
    val appLight: Boolean = false,
    val vinylAngleDeg: Float = 0f
)
