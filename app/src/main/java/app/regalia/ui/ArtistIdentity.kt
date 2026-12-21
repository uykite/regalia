package app.regalia.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.regalia.R
import app.regalia.domain.Hit
import app.regalia.domain.Kind
import app.regalia.domain.Source
import app.regalia.domain.Track
import app.regalia.domain.canonicalTrackKey
import app.regalia.domain.mainArtist
import app.regalia.domain.plainTitle
import app.regalia.domain.youtubeArtistName

internal fun findTrackIndexOnArtistPage(tracks: List<Track>, target: Track): Int {
    val exact = tracks.indexOfFirst { it.id == target.id }
    if (exact >= 0) return exact
    val key = canonicalTrackKey(target)
    if (key.isNotBlank()) {
        val canonical = tracks.indexOfFirst { canonicalTrackKey(it) == key }
        if (canonical >= 0) return canonical
    }
    val plain = plainTitle(target.title, mainArtist(target.artist))
    if (plain.isNotBlank()) {
        return tracks.indexOfFirst { plainTitle(it.title, mainArtist(it.artist)) == plain }
    }
    return -1
}

internal fun remoteTrackListIndex(trackIndex: Int, totalTracks: Int, hasArtistAlbums: Boolean): Int {
    if (trackIndex !in 0 until totalTracks) return -1
    if (!hasArtistAlbums) return 1 + trackIndex
    return if (trackIndex < 5) 2 + trackIndex else 4 + trackIndex
}

internal fun Hit.displayTitle(title: String = name): String =
    if (kind == Kind.ARTIST && source == Source.YT) youtubeArtistName(title).ifBlank { title } else title

@Composable internal fun ArtistIdentity(hit: Hit, title: String = hit.displayTitle(), large: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(title, if (large) 21 else 16, weight = if (large) FontWeight.Bold else FontWeight.SemiBold,
            lines = if (large) 3 else 1, modifier = Modifier.weight(1f, fill = false))
        if (hit.verified) Icon(Icons.Rounded.Verified, stringResource(R.string.artist_verified),
            Modifier.padding(start = 5.dp).size(if (large) 18.dp else 15.dp), tint = Lilac)
    }
    val detail = when {
        hit.followers >= 0 -> pluralStringResource(
            if (hit.source == Source.YT) R.plurals.artist_subscribers else R.plurals.artist_followers,
            hit.followers.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), hit.followers)
        hit.musicArtist -> "YouTube Music"
        !large && hit.trackCount >= 0 -> pluralStringResource(R.plurals.artist_tracks,
            hit.trackCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), hit.trackCount)
        else -> hit.by.takeUnless { it.equals(title, true) }.orEmpty()
    }
    if (detail.isNotBlank()) Label(detail, 13, Quiet, modifier = Modifier.padding(top = 2.dp))
}
