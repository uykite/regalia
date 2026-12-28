package app.regalia.domain

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.Locale
import kotlin.math.*
import kotlin.random.Random

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

enum class Source { SC, YT }
enum class Kind { TRACK, ALBUM, ARTIST, PLAYLIST }

@Serializable
data class Track(
    val id: String, val title: String, val artist: String, val url: String,
    val art: String = "", val duration: Long = 0, val wave: String = "",
    val preview: Boolean = false, val album: String = "",
    val isrc: String = "", val verified: Boolean = false, val musicCatalog: Boolean = false,
    val uploader: String = "", val plays: Long = 0,
    val genre: String = "", val tags: List<String> = emptyList(),
    val folder: String = ""
) {
    val sc get() = id.startsWith("sc:")
    val local get() = id.startsWith("local:")
    fun validate() {
        require(id.matches(Regex("""sc:\d+|yt:[\w-]{6,32}|scurl:[a-f0-9]+|local:[A-Za-z0-9_-]{1,64}""")))
        require(title.isNotBlank() && duration >= 0)
        if (local) {
            require(url.startsWith("content://") || url.startsWith("file://"))
            require(art.isEmpty() || art.startsWith("content://") || art.startsWith("file://"))
            return
        }
        require(webHost(url, if (sc || id.startsWith("scurl:")) "soundcloud.com" else "youtube.com"))
        require(wave.isEmpty() || webHost(wave, "sndcdn.com"))
        require(art.isEmpty() || listOf("sndcdn.com","ytimg.com","ggpht.com","googleusercontent.com").any { webHost(art, it) })
    }
}

fun webHost(url: String, base: String): Boolean = runCatching {
    val uri = URI(url)
    val host = uri.host.lowercase(Locale.ROOT)
    uri.scheme == "https" && uri.userInfo == null && uri.port in listOf(-1,443) &&
        (host == base || host.endsWith(".$base"))
}.getOrDefault(false)

data class Hit(val id: String, val name: String, val by: String, val art: String,
               val url: String, val source: Source, val kind: Kind, val track: Track? = null,
               val verified: Boolean = false, val followers: Long = -1, val trackCount: Long = -1,
               val musicArtist: Boolean = false, val artistId: String = "", val year: String = "")
private val topicSuffix=Regex("""(?i)\s+[-–—]\s+(?:topic|тема)\s*$""")
internal fun youtubeArtistName(name: String): String = name.trim().replace(topicSuffix,"").trim()
data class CollectionPage(val title: String, val tracks: List<Track>, val albums: List<Hit> = emptyList())
data class Line(val time: Long, val words: String)
data class Lyrics(val lines: List<Line> = emptyList(), val plain: String = "")

@Serializable data class LibraryTrack(
    val track: Track, val liked: Long = 0, val lastPlay: Long = 0, val plays: Int = 0
)
@Serializable data class Mix(val id: String, val name: String, val tracks: List<String>)
@Serializable data class WaveFeedbackBackup(
    val trackId: String,
    val artistKey: String,
    val rating: Int,
    val disliked: Boolean,
    val updatedAt: Long,
    val track: Track? = null
)
@Serializable data class Backup(
    val version: Int = 1,
    val tracks: List<LibraryTrack>,
    val playlists: List<Mix>,
    val feedback: List<WaveFeedbackBackup> = emptyList(),
    val signals: List<ListeningSignal> = emptyList(),
    val coListen: List<CoListenEdge> = emptyList()
) {
    fun checked(): Backup {
        require(version in 1..2 && tracks.size <= 100_000 && playlists.size <= 10_000)
        require(feedback.size <= 50_000 && signals.size <= 10_000 && coListen.size <= 5_000)
        val keys = tracks.map { it.track.id }.toSet()
        require(keys.size == tracks.size && playlists.distinctBy { it.id }.size == playlists.size)
        tracks.forEach { it.track.validate(); require(it.plays >= 0 && it.liked >= 0 && it.lastPlay >= 0) }
        playlists.forEach {
            require(it.id.matches(Regex("[a-zA-Z0-9-]{1,80}")) && it.name.isNotBlank())
            require(it.tracks.all(keys::contains))
        }
        feedback.forEach { fb ->
            require(fb.trackId.isNotBlank())
            fb.track?.validate()
        }
        return this
    }
}

fun isPreview(policy: String, snipped: Boolean, lengthMs: Long, fullMs: Long) =
    policy.equals("SNIP", true) || policy.equals("GO+", true) || snipped ||
        (lengthMs in 25_000..35_000 && fullMs > lengthMs + 5_000)

private val stamp = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")
fun parseLrc(text: String): List<Line> {
    val offset = Regex("""(?i)\[offset:([+-]?\d+)]""").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    return text.lineSequence().flatMap { row ->
        val words = row.replace(stamp, "").trim()
        stamp.findAll(row).mapNotNull { m ->
            val (minutes, seconds, fraction) = m.destructured
            val min = minutes.toLongOrNull() ?: return@mapNotNull null
            val sec = seconds.toInt()
            if (sec >= 60 || min > 10000 || words.isBlank()) return@mapNotNull null
            Line((min * 60000 + sec * 1000 + fraction.padEnd(3,'0').toLong() + offset).coerceAtLeast(0), words)
        }
    }.sortedBy { it.time }.toList()
}

fun lyricIndex(lines: List<Line>, time: Long): Int =
    lines.binarySearchBy(time) { it.time }.let { if (it < 0) -it - 2 else it }

fun waveform(samples: List<Int>, id: String, count: Int = 80): List<Float> {
    require(count > 0)
    if (samples.isEmpty()) {
        val rng = Random(id.hashCode())
        val raw = List(count + 4) { rng.nextFloat() }
        return List(count) { i ->
            val smooth = (raw[i] + raw[i + 1] * 2 + raw[i + 2] * 3 + raw[i + 3] * 2 + raw[i + 4]) / 9
            (.09f + smooth * (.77f + .18f * sin(i * .32f))).coerceIn(.08f,1f)
        }
    }
    val max = samples.maxOrNull()!!.coerceAtLeast(1)
    return List(count) { bin ->
        val start = bin * samples.size / count
        val end = maxOf(start + 1, (bin + 1) * samples.size / count)
        val chunk = samples.subList(start, end)
        ((chunk.average() * .6 + (chunk.maxOrNull() ?: 0) * .4) / max).toFloat().coerceIn(.06f, 1f)
    }
}

fun clock(ms: Long): String {
    val n = ms.coerceAtLeast(0) / 1000
    return if (n >= 3600) "%d:%02d:%02d".format(Locale.ROOT,n / 3600,n / 60 % 60,n % 60)
    else "%d:%02d".format(Locale.ROOT,n / 60,n % 60)
}

fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to,removeAt(from)) }
}
