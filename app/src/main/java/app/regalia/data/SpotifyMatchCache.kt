package app.regalia.data

import app.regalia.domain.json
import kotlinx.serialization.encodeToString
import java.io.File

class SpotifyMatchCache(private val file: File) {
    private val lock = Any()
    private var loaded = false
    private val entries = LinkedHashMap<String, String>()

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            if (file.isFile) {
                val map = json.decodeFromString<Map<String, String>>(file.readText())
                entries.putAll(map)
            }
        }
    }

    private fun persist() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(entries.toMap()))
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun get(spotifyId: String): String? = synchronized(lock) {
        ensureLoaded()
        entries[spotifyId]
    }

    fun put(spotifyId: String, trackId: String) {
        synchronized(lock) {
            if (spotifyId.isBlank() || trackId.isBlank()) return
            ensureLoaded()
            if (entries[spotifyId] == trackId) return
            entries[spotifyId] = trackId
            persist()
        }
    }

    fun clear() = synchronized(lock) {
        ensureLoaded()
        entries.clear()
        runCatching { if (file.exists()) file.delete() }
    }
}
