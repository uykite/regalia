@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.regalia.R
import app.regalia.data.Library
import app.regalia.domain.Track
import app.regalia.domain.TrackMood
import app.regalia.domain.highResArtworkUrl

internal object AutoIds {
    const val ROOT = "root"
    const val TAB_AURA = "tab:aura"
    const val TAB_LIKES = "tab:likes"
    const val TAB_PLAYLISTS = "tab:playlists"
    const val TAB_OFFLINE = "tab:offline"
    const val SUB_DOWNLOADS = "sub:downloads"
    const val SUB_RECENT = "sub:recent"
    const val SUB_LOCAL = "sub:local"
    const val AURA_START = "aura:start"
    const val AURA_MOOD_PREFIX = "aura:mood:"
    const val MIX_PREFIX = "mix:"
    const val PLAY_PREFIX = "play:"
    const val CMD_TOGGLE_LIKE = "app.regalia.TOGGLE_LIKE"
}

internal object AutoLibrary {

    private fun folderItem(id: String, title: String, subtitle: String = ""): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle.takeIf { it.isNotBlank() })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build()
            )
            .build()

    private fun actionItem(id: String, title: String, subtitle: String = ""): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle.takeIf { it.isNotBlank() })
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    fun playableItem(mediaId: String, track: Track): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album.takeIf { it.isNotBlank() })
                    .setArtworkUri(track.art.takeIf { it.isNotBlank() }?.let {
                        Uri.parse(if (track.local) it else highResArtworkUrl(it))
                    })
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .build()
            )
            .build()

    fun rootItem(context: Context): MediaItem =
        folderItem(AutoIds.ROOT, context.getString(R.string.home))

    fun rootTabs(context: Context): List<MediaItem> = listOf(
        folderItem(AutoIds.TAB_AURA, context.getString(R.string.my_wave), context.getString(R.string.wave_subtitle)),
        folderItem(AutoIds.TAB_LIKES, context.getString(R.string.likes)),
        folderItem(AutoIds.TAB_PLAYLISTS, context.getString(R.string.playlists)),
        folderItem(AutoIds.TAB_OFFLINE, context.getString(R.string.auto_offline_history))
    )

    private fun moodTitle(context: Context, mood: TrackMood): String = context.getString(
        when (mood) {
            TrackMood.ENERGETIC -> R.string.mood_energetic
            TrackMood.CALM -> R.string.mood_calm
            TrackMood.NIGHT -> R.string.mood_night
            TrackMood.AGGRESSIVE -> R.string.mood_aggressive
            TrackMood.HAPPY -> R.string.mood_happy
            TrackMood.SAD -> R.string.mood_sad
        }
    )

    fun childrenFor(
        context: Context,
        parentId: String,
        lib: Library,
        localTracks: List<Track>
    ): List<MediaItem> = when {
        parentId == AutoIds.ROOT -> rootTabs(context)
        parentId == AutoIds.TAB_AURA -> buildList {
            add(actionItem(AutoIds.AURA_START, context.getString(R.string.auto_aura_start), context.getString(R.string.wave_subtitle)))
            for (mood in listOf(
                TrackMood.ENERGETIC, TrackMood.CALM, TrackMood.NIGHT,
                TrackMood.AGGRESSIVE, TrackMood.HAPPY, TrackMood.SAD
            )) {
                add(actionItem("${AutoIds.AURA_MOOD_PREFIX}${mood.name}", moodTitle(context, mood)))
            }
        }
        parentId == AutoIds.TAB_LIKES ->
            lib.likes.map { playableItem("${AutoIds.PLAY_PREFIX}likes:${it.id}", it) }
        parentId == AutoIds.TAB_PLAYLISTS ->
            lib.mixes.map { mix ->
                folderItem(
                    "${AutoIds.MIX_PREFIX}${mix.id}",
                    mix.name,
                    context.getString(R.string.count, lib.entries(mix.id).size)
                )
            }
        parentId.startsWith(AutoIds.MIX_PREFIX) -> {
            val mixId = parentId.removePrefix(AutoIds.MIX_PREFIX)
            lib.entries(mixId).map { playableItem("${AutoIds.PLAY_PREFIX}mix:$mixId:${it.id}", it) }
        }
        parentId == AutoIds.TAB_OFFLINE -> listOf(
            folderItem(AutoIds.SUB_DOWNLOADS, context.getString(R.string.downloads), context.getString(R.string.count, lib.downloads.size)),
            folderItem(AutoIds.SUB_RECENT, context.getString(R.string.history_short), context.getString(R.string.count, lib.recent.size)),
            folderItem(AutoIds.SUB_LOCAL, context.getString(R.string.local_music), context.getString(R.string.count, localTracks.size))
        )
        parentId == AutoIds.SUB_DOWNLOADS ->
            lib.downloads.mapNotNull(lib.byId::get).map { playableItem("${AutoIds.PLAY_PREFIX}downloads:${it.id}", it) }
        parentId == AutoIds.SUB_RECENT ->
            lib.recent.map { playableItem("${AutoIds.PLAY_PREFIX}recent:${it.id}", it) }
        parentId == AutoIds.SUB_LOCAL ->
            localTracks.map { playableItem("${AutoIds.PLAY_PREFIX}local:${it.id}", it) }
        else -> emptyList()
    }

    data class ResolvedQueue(val tracks: List<Track>, val startIndex: Int)

    fun resolvePlayable(
        mediaId: String,
        lib: Library,
        localTracks: List<Track>,
        searchCache: Map<String, Track>
    ): ResolvedQueue? {
        if (!mediaId.startsWith(AutoIds.PLAY_PREFIX)) return null
        val rest = mediaId.removePrefix(AutoIds.PLAY_PREFIX)
        return when {
            rest.startsWith("likes:") -> {
                val trackId = rest.removePrefix("likes:")
                val list = lib.likes
                val idx = list.indexOfFirst { it.id == trackId }
                if (idx >= 0) ResolvedQueue(list, idx) else null
            }
            rest.startsWith("downloads:") -> {
                val trackId = rest.removePrefix("downloads:")
                val list = lib.downloads.mapNotNull(lib.byId::get)
                val idx = list.indexOfFirst { it.id == trackId }
                if (idx >= 0) ResolvedQueue(list, idx) else null
            }
            rest.startsWith("recent:") -> {
                val trackId = rest.removePrefix("recent:")
                val list = lib.recent
                val idx = list.indexOfFirst { it.id == trackId }
                if (idx >= 0) ResolvedQueue(list, idx) else null
            }
            rest.startsWith("local:") -> {
                val trackId = rest.removePrefix("local:")
                val idx = localTracks.indexOfFirst { it.id == trackId }
                if (idx >= 0) ResolvedQueue(localTracks, idx) else null
            }
            rest.startsWith("mix:") -> {
                val mixAndTrack = rest.removePrefix("mix:")
                val sep = mixAndTrack.indexOf(':')
                if (sep <= 0) return null
                val mixId = mixAndTrack.substring(0, sep)
                val trackId = mixAndTrack.substring(sep + 1)
                val list = lib.entries(mixId)
                val idx = list.indexOfFirst { it.id == trackId }
                if (idx >= 0) ResolvedQueue(list, idx) else null
            }
            rest.startsWith("search:") -> {
                val trackId = rest.removePrefix("search:")
                val track = searchCache[trackId] ?: lib.byId[trackId] ?: localTracks.firstOrNull { it.id == trackId }
                track?.let { ResolvedQueue(listOf(it), 0) }
            }
            else -> null
        }
    }
}
