package app.regalia.domain

import java.net.URI
import java.util.Locale

sealed interface IncomingLink {
    data class SoundCloud(val url: String) : IncomingLink
    data class YoutubeTrack(val videoId: String, val url: String) : IncomingLink
    data class YoutubePlaylist(val listId: String, val url: String) : IncomingLink
    data class YoutubeArtist(val url: String) : IncomingLink
    data class SpotifyTrack(val trackId: String, val url: String) : IncomingLink
    data class SpotifyPlaylist(val playlistId: String, val url: String) : IncomingLink
    data class SpotifyAlbum(val albumId: String, val url: String) : IncomingLink
    data class SpotifyArtist(val artistId: String, val url: String) : IncomingLink
    data class SpotifyShort(val url: String) : IncomingLink
}

private val urlExtractRegex = Regex("""(?:https?://|spotify:)[^\s"'<>]+""", RegexOption.IGNORE_CASE)
private val ytIdPattern = Regex("""^[A-Za-z0-9_-]{11}$""")
private val spEntityRegex = Regex("""^(?:/intl-[a-z]{2}(?:-[a-z]{2})?)?/(track|playlist|album|artist)/([A-Za-z0-9]{10,40})(?:/.*)?$""", RegexOption.IGNORE_CASE)
private val spUriRegex = Regex("""^spotify:(track|playlist|album|artist):([A-Za-z0-9]{10,40})$""", RegexOption.IGNORE_CASE)

private fun queryParam(uri: URI, key: String): String? {
    val query = uri.rawQuery ?: return null
    return query.split('&')
        .mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq) to part.substring(eq + 1)
        }
        .firstOrNull { it.first.equals(key, ignoreCase = true) }
        ?.second
        ?.takeIf { it.isNotBlank() }
}

private fun cleanExtractedUrl(raw: String): String =
    raw.trim().trimEnd('.', ',', ';', ')', ']', '!', '?')

fun parseIncomingLink(raw: String): IncomingLink? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val match = urlExtractRegex.find(text)?.value ?: return null
    val candidate = cleanExtractedUrl(match)

    spUriRegex.matchEntire(candidate)?.let { m ->
        val type = m.groupValues[1].lowercase(Locale.ROOT)
        val id = m.groupValues[2]
        val webUrl = "https://open.spotify.com/$type/$id"
        return when (type) {
            "track" -> IncomingLink.SpotifyTrack(id, webUrl)
            "playlist" -> IncomingLink.SpotifyPlaylist(id, webUrl)
            "album" -> IncomingLink.SpotifyAlbum(id, webUrl)
            "artist" -> IncomingLink.SpotifyArtist(id, webUrl)
            else -> null
        }
    }

    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    if (scheme != "https" && scheme != "http") return null
    val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
    val path = uri.path.orEmpty()

    return when {
        host == "soundcloud.com" || host == "m.soundcloud.com" || host == "on.soundcloud.com" -> {
            val normalized = candidate.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            IncomingLink.SoundCloud(normalized)
        }
        host == "youtu.be" -> {
            val vid = path.trimStart('/').substringBefore('/').trim()
            if (ytIdPattern.matches(vid)) {
                IncomingLink.YoutubeTrack(vid, "https://www.youtube.com/watch?v=$vid")
            } else null
        }
        host == "youtube.com" || host == "m.youtube.com" || host == "music.youtube.com" -> {
            val normalizedPath = path.trimEnd('/')
            val listId = queryParam(uri, "list")
            val vid = queryParam(uri, "v")
            when {
                normalizedPath.equals("/watch", ignoreCase = true) && vid != null && ytIdPattern.matches(vid) ->
                    IncomingLink.YoutubeTrack(vid, "https://www.youtube.com/watch?v=$vid")
                normalizedPath.startsWith("/shorts/", ignoreCase = true) -> {
                    val sid = normalizedPath.removePrefix("/shorts/").substringBefore('/')
                    if (ytIdPattern.matches(sid)) IncomingLink.YoutubeTrack(sid, "https://www.youtube.com/watch?v=$sid")
                    else null
                }
                normalizedPath.startsWith("/embed/", ignoreCase = true) -> {
                    val eid = normalizedPath.removePrefix("/embed/").substringBefore('/')
                    if (ytIdPattern.matches(eid)) IncomingLink.YoutubeTrack(eid, "https://www.youtube.com/watch?v=$eid")
                    else null
                }
                (normalizedPath.equals("/playlist", ignoreCase = true) || normalizedPath.startsWith("/playlist/", ignoreCase = true)) && !listId.isNullOrBlank() ->
                    IncomingLink.YoutubePlaylist(listId, "https://www.youtube.com/playlist?list=$listId")
                normalizedPath.startsWith("/channel/", ignoreCase = true) ||
                    normalizedPath.startsWith("/@", ignoreCase = true) ||
                    normalizedPath.startsWith("/c/", ignoreCase = true) ||
                    normalizedPath.startsWith("/user/", ignoreCase = true) ->
                    IncomingLink.YoutubeArtist("https://www.youtube.com$normalizedPath")
                !listId.isNullOrBlank() ->
                    IncomingLink.YoutubePlaylist(listId, "https://www.youtube.com/playlist?list=$listId")
                else -> null
            }
        }
        host == "spotify.link" || host == "spoti.fi" -> {
            val normalized = candidate.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
            IncomingLink.SpotifyShort(normalized)
        }
        host == "open.spotify.com" || host == "play.spotify.com" -> {
            val m = spEntityRegex.matchEntire(path) ?: return null
            val type = m.groupValues[1].lowercase(Locale.ROOT)
            val id = m.groupValues[2]
            val webUrl = "https://open.spotify.com/$type/$id"
            when (type) {
                "track" -> IncomingLink.SpotifyTrack(id, webUrl)
                "playlist" -> IncomingLink.SpotifyPlaylist(id, webUrl)
                "album" -> IncomingLink.SpotifyAlbum(id, webUrl)
                "artist" -> IncomingLink.SpotifyArtist(id, webUrl)
                else -> null
            }
        }
        else -> null
    }
}
