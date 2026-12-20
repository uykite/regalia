package app.regalia

import app.regalia.data.scTrack
import app.regalia.domain.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class MusicTest {
    private val track = Track("sc:123","White Noise","The Lake","https://soundcloud.com/thelake/noise",duration=180000)
    @Test fun trueSnipsAndShortIntros() {
        assertTrue(isPreview("SNIP",false,0,0))
        assertTrue(isPreview("ALLOW",true,40000,40000))
        assertTrue(isPreview("ALLOW",false,30000,200000))
        assertFalse(isPreview("ALLOW",false,30000,30000))
        assertFalse(isPreview("ALLOW",false,190000,190008))
    }
    @Test fun soundcloudPreservesMetadata() {
        val song = scTrack(json.parseToJsonElement("""{"id":123,"title":"Music","duration":30000,"full_duration":190000,
        "waveform_url":"https://wave.sndcdn.com/demo.json","artwork_url":"https://i1.sndcdn.com/song-large.jpg",
        "policy":"SNIP","user":{"username":"Performers"}}""").jsonObject)
        assertTrue(song.preview)
        assertEquals(190000L,song.duration)
        assertEquals("Performers",song.artist)
        assertEquals("sc:123",song.id)
        assertTrue(song.art.endsWith("-t500x500.jpg"))
        assertTrue(song.wave.endsWith(".json"))
    }
    @Test fun transcriptionClippedEvenWhenMetadataLooksComplete() {
        val song = scTrack(json.parseToJsonElement("""{"id":12,"duration":201000,"policy":"ALLOW",
        "media":{"transcodings":[{"duration":31000}]}}""").jsonObject)
        assertTrue(song.preview)
    }
    @Test fun matchFavorsOriginalRecording() {
        val original = track.copy(title="The Lake – White Noise (Official Audio)",duration=181000)
        val candidates = listOf(track.copy(title="White Noise (Cover)",artist="Else"),
            track.copy(title="White Noise live",duration=160000),track.copy(duration=302000),
            track.copy(title="Completely unrelated"),original)
        val matches = matches(track,candidates)
        assertEquals(original,matches.first())
        assertFalse(matches.contains(candidates[2]))
        assertFalse(matches.contains(candidates[3]))
        assertTrue(matches(track,emptyList()).isEmpty())
    }
    @Test fun lrcSortsAndRepeatsWithOffset() {
        val lrc = "[ar:artist]\n[offset:-125]\n[01:12.60][00:12.6]Hello\n[00:02.073] First\n[00:65]broken\n[00:04.9]"
        val lines = parseLrc(lrc)
        assertEquals(listOf(Line(1948,"First"),Line(12475,"Hello"),Line(72475,"Hello")),lines)
        assertEquals(-1,lyricIndex(lines,10))
        assertEquals(1,lyricIndex(lines,12475))
        assertEquals(1,lyricIndex(lines,52400))
        assertEquals(2,lyricIndex(lines,80000))
    }
    @Test fun waveformBoundsAndDeterminism() {
        val sample = waveform(listOf(0,0,100,100),"a",2)
        assertTrue(sample.first()<.1f)
        assertEquals(1f,sample.last(),.001f)
        assertEquals(80,waveform(listOf(1),"b").size)
        val one = waveform(emptyList(),"yt:123")
        assertEquals(one,waveform(emptyList(),"yt:123"))
        assertNotEquals(one,waveform(emptyList(),"yt:124"))
        assertTrue(one.all { it in 0f..1f })
    }
    @Test fun queueMovement() {
        assertEquals(listOf(2,3,1),listOf(1,2,3).moved(0,2))
        assertEquals(listOf(3,1,2),listOf(1,2,3).moved(2,0))
        assertEquals(listOf(1),listOf(1).moved(1,3))
    }
    @Test fun backupRoundTripAndValidation() {
        val backup = Backup(tracks=listOf(LibraryTrack(track,1,8,2)),playlists=listOf(Mix("mix","Road",listOf(track.id))))
        assertEquals(backup,json.decodeFromString<Backup>(json.encodeToString(backup)).checked())
        assertThrows(IllegalArgumentException::class.java) { backup.copy(tracks=emptyList()).checked() }
        assertThrows(IllegalArgumentException::class.java) { track.copy(art="file:///private").validate() }
        assertFalse(webHost("https://soundcloud.com.evil.example/a","soundcloud.com"))
        assertFalse(webHost("https://soundcloud.com@other.example/a","soundcloud.com"))
    }
    @Test fun durationLabels() {
        assertEquals("0:00",clock(-1))
        assertEquals("3:42",clock(222000))
        assertEquals("1:00:05",clock(3605000))
    }
}
