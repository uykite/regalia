package app.regalia.domain

import kotlinx.serialization.Serializable
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

enum class ImportPriority { YT_FIRST, SC_FIRST, YT_ONLY, SC_ONLY }

@Serializable
data class SpotifyTrackItem(
    val spotifyId: String,
    val title: String,
    val artist: String,
    val allArtists: List<String> = emptyList(),
    val album: String = "",
    val durationMs: Long = 0L,
    val isrc: String = "",
    val art: String = "",
    val addedAtMs: Long = 0L
)

data class SpotifyPlaylistSummary(
    val id: String,
    val name: String,
    val owner: String,
    val trackCount: Int,
    val art: String = "",
    val isLiked: Boolean = false
)

data class SpotifyProfile(
    val id: String,
    val displayName: String
)

data class SpotifyTracksPage(
    val title: String,
    val tracks: List<SpotifyTrackItem>,
    val skippedCount: Int
)

data class ImportTarget(
    val id: String,
    val name: String,
    val isLiked: Boolean = false
)

data class UnmatchedTrack(
    val item: SpotifyTrackItem,
    val targetId: String,
    val targetName: String,
    val isLiked: Boolean
)

enum class ImportPhase { IDLE, FETCHING, MATCHING, DONE, CANCELLED, ERROR }

data class SpotifyImportState(
    val phase: ImportPhase = ImportPhase.IDLE,
    val priority: ImportPriority = ImportPriority.YT_FIRST,
    val currentLabel: String = "",
    val processed: Int = 0,
    val total: Int = 0,
    val matched: Int = 0,
    val cached: Int = 0,
    val skipped: Int = 0,
    val unmatched: List<UnmatchedTrack> = emptyList(),
    val errorDetail: String = "",
    val authExpired: Boolean = false
) {
    val active: Boolean get() = phase == ImportPhase.FETCHING || phase == ImportPhase.MATCHING
}

private val spotifyIdRegex = Regex("""^[A-Za-z0-9]{10,40}$""")
private val spotifyPlaylistPathRegex = Regex("""^(?:/intl-[a-z]{2}(?:-[a-z]{2})?)?/playlist/([A-Za-z0-9]{10,40})(?:/.*)?$""", RegexOption.IGNORE_CASE)
private val spotifyPlaylistUriRegex = Regex("""^spotify:playlist:([A-Za-z0-9]{10,40})$""", RegexOption.IGNORE_CASE)

fun parseSpotifyPlaylistId(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    spotifyPlaylistUriRegex.matchEntire(text)?.let { return it.groupValues[1] }
    return runCatching {
        val uri = URI(text)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return@runCatching null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return@runCatching null
        if (host != "open.spotify.com" && host != "play.spotify.com") return@runCatching null
        val match = spotifyPlaylistPathRegex.matchEntire(uri.path.orEmpty()) ?: return@runCatching null
        match.groupValues[1].takeIf { spotifyIdRegex.matches(it) }
    }.getOrNull()
}

fun isSpotifyShortLink(raw: String): Boolean {
    val text = raw.trim()
    return webHost(text, "spotify.link") || webHost(text, "spoti.fi")
}

fun spotifyMixId(spotifyPlaylistId: String): String {
    val clean = spotifyPlaylistId.filter { it.isLetterOrDigit() }.take(64)
    return "spotify-$clean"
}

private val releaseSuffixDash = Regex(
    """(?i)\s+[-–—]\s+(?:(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?(?:\s+version)?|deluxe(?:\s+edition)?|bonus\s+track|explicit|mono|stereo|album\s+version|single\s+version|original\s+mix|original\s+version|special\s+edition|expanded\s+edition|anniversary\s+edition|from\s+["'“].*["'”]?|featured\s+in\s+.*)\s*$"""
)
private val releaseSuffixParen = Regex(
    """(?i)\s*[(\[]\s*(?:(?:\d{4}\s+)?remaster(?:ed)?(?:\s+\d{4})?(?:\s+version)?|deluxe(?:\s+edition)?|bonus\s+track|explicit|mono|stereo|album\s+version|single\s+version|special\s+edition|expanded\s+edition|anniversary\s+edition|from\s+["'“].*?["'”])\s*[)\]]\s*$"""
)

fun cleanSpotifyTitle(title: String): String {
    var result = title.trim()
    repeat(3) {
        val next = result.replace(releaseSuffixParen, "").replace(releaseSuffixDash, "").trim()
        if (next == result || next.isEmpty()) return result
        result = next
    }
    return result
}

fun spotifySearchQuery(item: SpotifyTrackItem): String {
    val cleaned = cleanSpotifyTitle(item.title)
    val artist = item.artist.trim()
    if (artist.isEmpty()) return cleaned
    val normArtist = artistName(artist)
    val normTitle = normalized(cleaned)
    return if (normArtist.isNotEmpty() && normTitle.startsWith("$normArtist ")) cleaned else "$artist $cleaned".trim()
}

fun matchSpotifyTrack(item: SpotifyTrackItem, candidates: List<Track>): Track? {
    val eligible = candidates.filter { !it.preview && it.duration > 0 }
    if (eligible.isEmpty() || item.title.isBlank()) return null

    val cleanedTitle = cleanSpotifyTitle(item.title)
    val titles = listOf(item.title.trim(), cleanedTitle).filter { it.isNotBlank() }.distinct()
    val artists = (listOf(item.artist) + item.allArtists).map { it.trim() }.filter { it.isNotBlank() }.distinct()
    if (artists.isEmpty()) return null

    // Pass 1: strict Regalia matching across original/cleaned title and listed artists.
    for (title in titles) {
        for (artist in artists) {
            val ref = Track(
                id = "sp:${item.spotifyId}",
                title = title,
                artist = artist,
                url = "https://open.spotify.com/track/${item.spotifyId}",
                duration = item.durationMs,
                album = item.album,
                isrc = item.isrc
            )
            val strict = matches(ref, eligible)
            if (strict.isNotEmpty()) return strict.first()
        }
    }

    // Pass 2: balanced fallback allowing clean unverified uploads within a wider duration window,
    // while still strictly blocking wrong versions (remix/cover/karaoke/instrumental/live/etc.).
    val wantedVersions = versions(normalized(item.title))
    val queryHasNonSong = nonSongVideo.containsMatchIn(normalized(item.title))
    val maxDelta = if (item.durationMs > 0) {
        (item.durationMs * 0.07).toLong().coerceIn(8_000L, 18_000L)
    } else Long.MAX_VALUE

    val expectedTitles = buildSet {
        for (t in titles) {
            for (a in artists) {
                val p = plainTitle(t, mainArtist(a))
                if (p.isNotBlank()) add(p)
            }
            val bare = plainTitle(t, "")
            if (bare.isNotBlank()) add(bare)
        }
    }
    if (expectedTitles.isEmpty()) return null

    val artistNorms = artists.map { mainArtist(it) }.filter { it.isNotBlank() }.distinct()
    val wantedArtistVersions = artists.flatMap { versions(normalized(it)) }.toSet()

    return eligible.mapNotNull { candidate ->
        if (item.isrc.isNotBlank() && candidate.isrc.isNotBlank() && !item.isrc.equals(candidate.isrc, true)) {
            return@mapNotNull null
        }
        val delta = if (item.durationMs > 0) abs(candidate.duration - item.durationMs) else 0L
        if (item.durationMs > 0 && delta > maxDelta) return@mapNotNull null

        val candTitleNorm = normalized(candidate.title)
        if (!queryHasNonSong && nonSongVideo.containsMatchIn(candTitleNorm)) return@mapNotNull null
        if (versions(candTitleNorm) != wantedVersions) return@mapNotNull null
        if (candidate.uploader.isNotBlank() &&
            versions(normalized(candidate.uploader)).minus(wantedArtistVersions).isNotEmpty()
        ) return@mapNotNull null

        val titleMatches = artistNorms.any { plainTitle(candidate.title, it) in expectedTitles } ||
            plainTitle(candidate.title, mainArtist(candidate.artist)) in expectedTitles ||
            plainTitle(cleanSpotifyTitle(candidate.title), mainArtist(candidate.artist)) in expectedTitles
        if (!titleMatches) return@mapNotNull null

        val paddedTitle = " $candTitleNorm "
        val artistOk = artists.any { a ->
            val normA = mainArtist(a)
            artistMatches(a, candidate.artist) ||
                (candidate.uploader.isNotBlank() && artistMatches(a, candidate.uploader)) ||
                (normA.isNotBlank() && paddedTitle.contains(" $normA "))
        }
        if (!artistOk) return@mapNotNull null

        val sameIsrc = item.isrc.isNotBlank() && candidate.isrc.equals(item.isrc, true)
        val score = (if (sameIsrc) 120.0 else 0.0) +
            (if (candidate.musicCatalog) 55.0 else 0.0) +
            (if (candidate.artist.endsWith(" - Topic", true)) 25.0 else 0.0) +
            (if (candidate.verified) 18.0 else 0.0) -
            delta / 1000.0 +
            ln(1.0 + candidate.plays.coerceAtLeast(0)) * 0.12
        candidate to score
    }.maxByOrNull { it.second }?.first
}
