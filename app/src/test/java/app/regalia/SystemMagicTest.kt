@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package app.regalia

import android.content.Context
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.Library
import app.regalia.domain.IncomingLink
import app.regalia.domain.LibraryTrack
import app.regalia.domain.Mix
import app.regalia.domain.Track
import app.regalia.domain.parseIncomingLink
import app.regalia.playback.AutoIds
import app.regalia.playback.AutoLibrary
import app.regalia.playback.PlayerService
import app.regalia.widget.RegaliaWidgetUpdater
import app.regalia.widget.WidgetSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemMagicTest {

    @Test fun parseIncomingLinkHandlesSoundCloudYouTubeAndSpotify() {
        // SoundCloud
        assertTrue(parseIncomingLink("https://soundcloud.com/artist/track") is IncomingLink.SoundCloud)
        assertTrue(parseIncomingLink("https://on.soundcloud.com/abcde") is IncomingLink.SoundCloud)
        assertTrue(parseIncomingLink("Listen: https://m.soundcloud.com/u/sets/mix?si=1") is IncomingLink.SoundCloud)

        // YouTube
        val ytWatch = parseIncomingLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RD1")
        assertTrue(ytWatch is IncomingLink.YoutubeTrack)
        assertEquals("dQw4w9WgXcQ", (ytWatch as IncomingLink.YoutubeTrack).videoId)

        val ytShort = parseIncomingLink("Check https://youtu.be/dQw4w9WgXcQ!")
        assertTrue(ytShort is IncomingLink.YoutubeTrack)
        assertEquals("dQw4w9WgXcQ", (ytShort as IncomingLink.YoutubeTrack).videoId)

        val ytMusic = parseIncomingLink("https://music.youtube.com/watch?v=abcdefghijk")
        assertTrue(ytMusic is IncomingLink.YoutubeTrack)

        val ytShorts = parseIncomingLink("https://youtube.com/shorts/abcdefghijk")
        assertTrue(ytShorts is IncomingLink.YoutubeTrack)

        val ytPl = parseIncomingLink("https://www.youtube.com/playlist?list=PL123456")
        assertTrue(ytPl is IncomingLink.YoutubePlaylist)
        assertEquals("PL123456", (ytPl as IncomingLink.YoutubePlaylist).listId)

        assertTrue(parseIncomingLink("https://www.youtube.com/@SomeArtist") is IncomingLink.YoutubeArtist)
        assertTrue(parseIncomingLink("https://www.youtube.com/channel/UC1234567890") is IncomingLink.YoutubeArtist)

        // Spotify
        val spTrack = parseIncomingLink("https://open.spotify.com/intl-ru/track/4uLU6hMCjMI75M1A2tKUQC?si=xyz")
        assertTrue(spTrack is IncomingLink.SpotifyTrack)
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", (spTrack as IncomingLink.SpotifyTrack).trackId)

        val spPl = parseIncomingLink("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        assertTrue(spPl is IncomingLink.SpotifyPlaylist)

        val spAlbum = parseIncomingLink("https://open.spotify.com/album/1DFixLWuPkv3KT3TnV35m3")
        assertTrue(spAlbum is IncomingLink.SpotifyAlbum)

        val spArtist = parseIncomingLink("https://open.spotify.com/artist/06HL4z0CvFAxyc27GXpf02")
        assertTrue(spArtist is IncomingLink.SpotifyArtist)

        val spUri = parseIncomingLink("spotify:track:4uLU6hMCjMI75M1A2tKUQC")
        assertTrue(spUri is IncomingLink.SpotifyTrack)

        assertTrue(parseIncomingLink("https://spotify.link/ABCDEFGH") is IncomingLink.SpotifyShort)
        assertNull(parseIncomingLink("just plain text without links"))
        assertNull(parseIncomingLink("https://example.com/music"))
    }

    @Test fun trackValidateAcceptsLocalAudioAndRejectsBadSchemes() {
        val localContent = Track(
            id = "local:42",
            title = "Local Song",
            artist = "Artist",
            url = "content://media/external/audio/media/42",
            art = "content://media/external/audio/albumart/7",
            duration = 180_000L,
            folder = "Music"
        )
        localContent.validate()
        assertTrue(localContent.local)

        val localFile = Track(
            id = "local:ext_ab12",
            title = "Clip",
            artist = "Unknown Artist",
            url = "file:///storage/emulated/0/Music/clip.flac",
            duration = 95_000L
        )
        localFile.validate()

        val badScheme = localContent.copy(url = "http://evil.com/file.mp3")
        assertThrows(IllegalArgumentException::class.java) { badScheme.validate() }
    }

    @Test fun autoLibraryBuildsExpectedTreeAndResolvesPlayableContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val t1 = Track("sc:1", "Track One", "Artist A", "https://soundcloud.com/a/1", duration = 180_000L)
        val t2 = Track("sc:2", "Track Two", "Artist B", "https://soundcloud.com/b/2", duration = 200_000L)
        val local = Track("local:99", "Local Jam", "Local Band", "content://media/external/audio/media/99", duration = 150_000L)
        val lib = Library(
            rows = listOf(
                LibraryTrack(t1, liked = 200L, lastPlay = 500L, plays = 3),
                LibraryTrack(t2, liked = 100L, lastPlay = 400L, plays = 1)
            ),
            mixes = listOf(Mix("mix1", "Roadtrip", listOf("sc:1", "sc:2"))),
            downloads = setOf("sc:1")
        )

        val root = AutoLibrary.childrenFor(context, AutoIds.ROOT, lib, listOf(local))
        assertEquals(4, root.size)
        assertEquals(
            listOf(AutoIds.TAB_AURA, AutoIds.TAB_LIKES, AutoIds.TAB_PLAYLISTS, AutoIds.TAB_OFFLINE),
            root.map { it.mediaId }
        )

        val aura = AutoLibrary.childrenFor(context, AutoIds.TAB_AURA, lib, listOf(local))
        assertEquals(AutoIds.AURA_START, aura.first().mediaId)
        assertEquals(7, aura.size) // Start + 6 moods

        val likes = AutoLibrary.childrenFor(context, AutoIds.TAB_LIKES, lib, listOf(local))
        assertEquals(2, likes.size)
        val resolvedLike = AutoLibrary.resolvePlayable(likes[1].mediaId, lib, listOf(local), emptyMap())
        assertNotNull(resolvedLike)
        assertEquals(2, resolvedLike!!.tracks.size)
        assertEquals(1, resolvedLike.startIndex)
        assertEquals("sc:2", resolvedLike.tracks[resolvedLike.startIndex].id)

        val mixTracks = AutoLibrary.childrenFor(context, "${AutoIds.MIX_PREFIX}mix1", lib, listOf(local))
        assertEquals(2, mixTracks.size)
        val resolvedMix = AutoLibrary.resolvePlayable(mixTracks[0].mediaId, lib, listOf(local), emptyMap())
        assertEquals("sc:1", resolvedMix?.tracks?.get(resolvedMix.startIndex)?.id)

        val offlineSub = AutoLibrary.childrenFor(context, AutoIds.TAB_OFFLINE, lib, listOf(local))
        assertEquals(listOf(AutoIds.SUB_DOWNLOADS, AutoIds.SUB_RECENT, AutoIds.SUB_LOCAL), offlineSub.map { it.mediaId })

        val localKids = AutoLibrary.childrenFor(context, AutoIds.SUB_LOCAL, lib, listOf(local))
        assertEquals(1, localKids.size)
        assertEquals("local:99", AutoLibrary.resolvePlayable(localKids[0].mediaId, lib, listOf(local), emptyMap())?.tracks?.first()?.id)
    }

    @Test fun playerServiceInitializesAsMediaLibraryService() {
        val controller = Robolectric.buildService(PlayerService::class.java).create()
        try {
            val service = controller.get()
            assertNotNull(service.session)
            assertEquals(AutoIds.ROOT, AutoLibrary.rootItem(service).mediaId)
            val tabs = AutoLibrary.rootTabs(service)
            assertEquals(4, tabs.size)
        } finally {
            controller.destroy()
        }
    }

    @Test fun bentoWidgetsBuildRemoteViewsForAllSizes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val snap = WidgetSnapshot(
            title = "Night Drive",
            artist = "Regalia",
            playing = true,
            liked = true,
            waveActive = true
        )
        val compact = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply { putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 64) },
            snap
        )
        assertEquals(R.layout.widget_player_compact, compact.layoutId)

        val large = RegaliaWidgetUpdater.buildPlayerViews(
            context,
            Bundle().apply { putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 140) },
            snap
        )
        assertEquals(R.layout.widget_player_large, large.layoutId)

        val aura = RegaliaWidgetUpdater.buildAuraViews(context, snap)
        assertEquals(R.layout.widget_aura_tile, aura.layoutId)
    }
}
