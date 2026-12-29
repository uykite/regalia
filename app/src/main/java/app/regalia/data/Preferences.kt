package app.regalia.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import app.regalia.domain.WaveConfig
import app.regalia.domain.json
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settings by preferencesDataStore("regalia")
@Serializable data class Tone(
    val enabled: Boolean = false,
    val preset: Int = 0,
    val levels: List<Int> = listOf(0, 0, 0, 0, 0),
    val bass: Int = 0,
    val normalize: Boolean = false,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val reverb: Float = 0f,
    val vibePreset: Int = 0,
    val clarity: Float = 0f
) {
    val hasVibe: Boolean
        get() = kotlin.math.abs(speed - 1f) > 0.005f ||
            kotlin.math.abs(pitch - 1f) > 0.005f ||
            reverb > 0.01f
    val hasActiveAudioFx: Boolean
        get() = enabled || normalize || hasVibe || clarity > 0.01f
}

internal fun upsampleEqTo8(levels: List<Int>): List<Int> {
    if (levels.size == 8) return levels.map { it.coerceIn(-12, 12) }
    if (levels.size != 5) return List(8) { 0 }
    // Smoothly map [60, 230, 910, 3600, 14000] -> [40, 100, 250, 630, 1600, 4000, 8000, 14000]
    fun lerp(a: Int, b: Int, t: Float) = (a + (b - a) * t).toInt().coerceIn(-12, 12)
    return listOf(
        levels[0].coerceIn(-12, 12),
        lerp(levels[0], levels[1], 0.35f),
        levels[1].coerceIn(-12, 12),
        lerp(levels[1], levels[2], 0.6f),
        lerp(levels[2], levels[3], 0.3f),
        levels[3].coerceIn(-12, 12),
        lerp(levels[3], levels[4], 0.55f),
        levels[4].coerceIn(-12, 12)
    )
}

@Serializable
enum class CrossfadeMode(val id: String) {
    OFF("off"),
    SMART("smart"),
    CLUB_DJ("club_dj"),
    SMOOTH("smooth"),
    MANUAL("manual");

    companion object {
        fun fromId(id: String?): CrossfadeMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OFF
    }
}

@Serializable
enum class SmartMixLength(val id: String) {
    SHORT("short"),
    BALANCED("balanced"),
    LONG_DJ("long_dj");

    companion object {
        fun fromId(id: String?): SmartMixLength =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BALANCED
    }
}

@Serializable
enum class SmartMixCharacter(val id: String) {
    CLEAN("clean"),
    CREATIVE("creative");

    companion object {
        fun fromId(id: String?): SmartMixCharacter =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CREATIVE
    }
}

@Serializable
enum class AudioQuality(val id: String) {
    SAVER("saver"),
    STANDARD("standard"),
    MAX_HQ("max_hq");

    companion object {
        fun fromId(id: String?): AudioQuality =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: MAX_HQ
    }
}

internal val CROSSFADE_OPTIONS = listOf(0, 2, 4, 6, 8, 12)
internal val MANUAL_CROSSFADE_OPTIONS = listOf(2, 4, 6, 8, 12)

data class Prefs(
    val gb: Int = 2,
    val radio: Boolean = true,
    val tone: Tone = Tone(),
    val autoUpdate: Boolean = true,
    val crossfadeSec: Int = 0,
    val crossfadeMode: CrossfadeMode = CrossfadeMode.OFF,
    val gaplessAlbums: Boolean = true,
    val smoothManualSkip: Boolean = true,
    val smartMixLength: SmartMixLength = SmartMixLength.BALANCED,
    val smartMixCharacter: SmartMixCharacter = SmartMixCharacter.CREATIVE,
    val audioQuality: AudioQuality = AudioQuality.MAX_HQ,
    val preferYoutubeHq: Boolean = false
)

internal fun storedTone(raw: String?): Tone {
    val value = raw?.let { runCatching { json.decodeFromString<Tone>(it) }.getOrNull() } ?: return Tone()
    if ((value.levels.size != 5 && value.levels.size != 8) || !value.levels.all { it in -12..12 } ||
        value.preset !in -1..5 || value.bass !in 0..1000
    ) {
        return Tone()
    }
    val speed = value.speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1f
    val pitch = value.pitch.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1f
    val reverb = value.reverb.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val vibePreset = if (value.vibePreset in -1..3) value.vibePreset else 0
    val clarity = value.clarity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    return Tone(
        enabled = value.enabled,
        preset = value.preset,
        levels = value.levels,
        bass = value.bass,
        normalize = value.normalize,
        speed = speed,
        pitch = pitch,
        reverb = reverb,
        vibePreset = vibePreset,
        clarity = clarity
    )
}

internal fun storedThemes(raw: String?): List<Look> {
    if (raw == null) return emptyList()
    val entries = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull() ?: return emptyList()
    return entries.mapNotNull { item -> runCatching { json.decodeFromJsonElement<Look>(item).checked() }.getOrNull() }
}

@Singleton class Settings @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.settings
    private val lookKey = stringPreferencesKey("look.v1")
    private val catalogKey = stringPreferencesKey("themes.v1")
    val look = store.data.map { p ->
        runCatching { p[lookKey]?.let { json.decodeFromString<Look>(it).checked() } ?: initialLook }.getOrDefault(initialLook)
    }.distinctUntilChanged()
    val themes = store.data.map { p -> storedThemes(p[catalogKey]) }.distinctUntilChanged()
    suspend fun appearance(value: Look) { store.edit { it[lookKey]=json.encodeToString(value.checked()) } }
    suspend fun saveTheme(value: Look, remove: Boolean = false) {
        store.edit { p ->
            val saved = storedThemes(p[catalogKey]).filterNot { it.name == value.name }
            p[catalogKey] = json.encodeToString(if(remove) saved else (listOf(value.checked()) + saved).take(40))
        }
    }
    private val gb = intPreferencesKey("gigabytes")
    private val radio = booleanPreferencesKey("continue")
    private val tone = stringPreferencesKey("audiofx")
    private val autoUpdateKey = booleanPreferencesKey("auto_update")
    private val crossfadeKey = intPreferencesKey("crossfade_sec")
    private val crossfadeModeKey = stringPreferencesKey("crossfade_mode")
    private val gaplessAlbumsKey = booleanPreferencesKey("gapless_albums")
    private val smoothManualSkipKey = booleanPreferencesKey("smooth_manual_skip")
    private val smartMixLengthKey = stringPreferencesKey("smart_mix_length")
    private val smartMixCharacterKey = stringPreferencesKey("smart_mix_character")
    private val audioQualityKey = stringPreferencesKey("audio_quality")
    private val preferYoutubeHqKey = booleanPreferencesKey("prefer_youtube_hq")
    private val waveConfigKey = stringPreferencesKey("wave_config.v1")
    val waveConfig: Flow<WaveConfig> = store.data.map { p ->
        p[waveConfigKey]?.let { runCatching { json.decodeFromString<WaveConfig>(it) }.getOrNull() } ?: WaveConfig()
    }.distinctUntilChanged()
    suspend fun waveConfig(value: WaveConfig) {
        store.edit { it[waveConfigKey] = json.encodeToString(value) }
    }
    val prefs = store.data.map { p ->
        val legacySec = p[crossfadeKey]?.takeIf { it in CROSSFADE_OPTIONS } ?: 0
        val storedModeRaw = p[crossfadeModeKey]
        val mode = if (storedModeRaw != null) {
            CrossfadeMode.fromId(storedModeRaw)
        } else if (legacySec > 0) {
            CrossfadeMode.MANUAL
        } else {
            CrossfadeMode.OFF
        }
        Prefs(
            gb = p[gb]?.takeIf { it in listOf(1, 2, 5) } ?: 2,
            radio = p[radio] ?: true,
            tone = storedTone(p[tone]),
            autoUpdate = p[autoUpdateKey] ?: true,
            crossfadeSec = legacySec,
            crossfadeMode = mode,
            gaplessAlbums = p[gaplessAlbumsKey] ?: true,
            smoothManualSkip = p[smoothManualSkipKey] ?: true,
            smartMixLength = SmartMixLength.fromId(p[smartMixLengthKey]),
            smartMixCharacter = SmartMixCharacter.fromId(p[smartMixCharacterKey]),
            audioQuality = AudioQuality.fromId(p[audioQualityKey]),
            preferYoutubeHq = p[preferYoutubeHqKey] ?: false
        )
    }
    suspend fun size(value: Int) { require(value in listOf(1,2,5)); store.edit { it[gb] = value } }
    suspend fun radio(on: Boolean) { store.edit { it[radio] = on } }
    suspend fun tone(value: Tone) { store.edit { it[tone] = json.encodeToString(value) } }
    suspend fun autoUpdate(on: Boolean) { store.edit { it[autoUpdateKey] = on } }
    suspend fun crossfade(sec: Int) {
        val valid = CROSSFADE_OPTIONS.minBy { kotlin.math.abs(it - sec) }
        store.edit {
            it[crossfadeKey] = valid
            it[crossfadeModeKey] = if (valid > 0) CrossfadeMode.MANUAL.id else CrossfadeMode.OFF.id
        }
    }
    suspend fun crossfadeMode(mode: CrossfadeMode) {
        store.edit {
            it[crossfadeModeKey] = mode.id
            if (mode == CrossfadeMode.MANUAL) {
                val cur = it[crossfadeKey] ?: 0
                if (cur <= 0) it[crossfadeKey] = 6
            }
        }
    }
    suspend fun gaplessAlbums(on: Boolean) { store.edit { it[gaplessAlbumsKey] = on } }
    suspend fun smoothManualSkip(on: Boolean) { store.edit { it[smoothManualSkipKey] = on } }
    suspend fun smartMixLength(value: SmartMixLength) { store.edit { it[smartMixLengthKey] = value.id } }
    suspend fun smartMixCharacter(value: SmartMixCharacter) { store.edit { it[smartMixCharacterKey] = value.id } }
    suspend fun audioQuality(value: AudioQuality) { store.edit { it[audioQualityKey] = value.id } }
    suspend fun preferYoutubeHq(on: Boolean) { store.edit { it[preferYoutubeHqKey] = on } }
}
