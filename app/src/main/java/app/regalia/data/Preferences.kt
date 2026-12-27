package app.regalia.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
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
@Serializable data class Tone(val enabled: Boolean = false, val preset: Int = 0,
                            val levels: List<Int> = listOf(0,0,0,0,0), val bass: Int = 0)
data class Prefs(val gb: Int = 2, val radio: Boolean = true, val tone: Tone = Tone(), val autoUpdate: Boolean = true)

internal fun storedTone(raw: String?): Tone {
    val value = raw?.let { runCatching { json.decodeFromString<Tone>(it) }.getOrNull() }
    return value?.takeIf {
        it.levels.size == 5 && it.levels.all { band -> band in -12..12 } &&
            it.preset in -1..3 && it.bass in 0..1000
    } ?: Tone()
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
    val prefs = store.data.map { p ->
        Prefs(p[gb]?.takeIf { it in listOf(1,2,5) } ?: 2, p[radio] ?: true, storedTone(p[tone]), p[autoUpdateKey] ?: true)
    }
    suspend fun size(value: Int) { require(value in listOf(1,2,5)); store.edit { it[gb] = value } }
    suspend fun radio(on: Boolean) { store.edit { it[radio] = on } }
    suspend fun tone(value: Tone) { store.edit { it[tone] = json.encodeToString(value) } }
    suspend fun autoUpdate(on: Boolean) { store.edit { it[autoUpdateKey] = on } }
}
