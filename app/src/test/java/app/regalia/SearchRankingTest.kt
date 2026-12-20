package app.regalia

import app.regalia.data.Address
import app.regalia.data.Recording
import app.regalia.domain.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class SearchRankingTest {
    private val original = Track("sc:2435973492","Human After All","2hollis","https://soundcloud.com/2hollis/human-after-all",
        duration=217167,preview=true,album="Pirouette",isrc="USUG12607332",verified=true)
    private val official = Track("yt:iLykeqG6-1k","2hollis - Human After All (Audio)","2hollis",
        "https://www.youtube.com/watch?v=iLykeqG6-1k",duration=217000,verified=true)
    private val music = official.copy(id="yt:music_id",title="Human After All",artist="2hollis - Topic",musicCatalog=true)
    private val variants = listOf("instrumental","INSTRUMENTAL (prod. by A)","type beat","no vocals","no lyrics",
        "karaoke","cover","live","remix","sped up","slowed + reverb","remake","piano version",
        "acapella","без слов","без вокала","минусовка","минус","инструментал","бит","кавер","реакция","караоке")

    @Test fun neverSubstituteAnotherVersionEvenAtExactDuration() {
        val wrong = variants.mapIndexed { i,name -> official.copy(id="yt:wrong$i",
            title="2hollis — Human After All [$name]",duration=original.duration,plays=500000000) }
        assertTrue(matches(original,wrong).isEmpty())
        assertEquals(listOf(music,official),matches(original,wrong+official+music+official))
        assertEquals(original,rankTracks("2hollis human after all",wrong+original).first())
    }
    @Test fun rejectUnverifiedIdentityAndWrongLength() {
        val others = listOf(
            official.copy(verified=false),official.copy(artist="Daft Punk"),official.copy(artist="Type beats",title="2hollis - Human After All"),
            official.copy(artist="",title="2hollis - Human After All"),official.copy(title="You Were The Only After All"),
            official.copy(duration=241156),official.copy(duration=0),official.copy(duration=30000),
            official.copy(preview=true),official.copy(isrc="OTHER"),official.copy(uploader="instrumental channel"),
            official.copy(title="2hollis - Human After All (feat. Karaoke All Stars)"))
        assertTrue(matches(original,others).isEmpty())
        assertTrue(matches(original.copy(duration=0),listOf(official)).isEmpty())
        assertTrue(matches(original.copy(artist=""),listOf(official)).isEmpty())
    }
    @Test fun explicitRequestsForDifferentVersionsAreRespected() {
        val instrumental = official.copy(id="yt:instrumental",title="Human After All (Instrumental)")
        val remix = music.copy(id="yt:remix_id",title="Human After All - Remix")
        val songs = listOf(original,official,remix,instrumental)
        assertEquals(instrumental,rankTracks("2hollis human after all instrumental",songs).first())
        assertEquals(remix,rankTracks("Human After All remix",songs).first())
        assertEquals(listOf(instrumental),matches(original.copy(title=instrumental.title),songs))
    }
    @Test fun handlesTypingAndBothNameOrders() {
        val other=official.copy(id="yt:another",artist="After",title="Human Nature")
        for (term in listOf("2HOLLIS – Human After All", "Human After All, 2hollis", "2hollis huamn after all",
            "Human After All","2hollis Human After Al")) {
            assertEquals(term,original,rankTracks(term,listOf(other,original,original)).first())
            assertEquals(2,rankTracks(term,listOf(other,original,original)).size)
        }
        assertEquals("2hollis human after all",recordingQuery(official))
        assertTrue("2hollis" in alternativeQueries("2рщддшы"))
        assertTrue("кино" in alternativeQueries("rbyj"))
        assertTrue("kino" in alternativeQueries("кино"))
        assertEquals("егор крид пей",normalized("ЕГОР КРИД — ПЕЙ"))
        assertEquals("beyonce halo",normalized("Beyoncé – Halo"))
    }
    @Test fun oneLetterNamesAndWordsThatArePartOfATitle() {
        for (title in listOf("X","Beat It","Live Forever","The Beat Goes On","Я","Кино и я")) {
            val a=original.copy(title=title,artist="A")
            val b=official.copy(title="A — $title (Official Audio)",artist="A - Topic")
            assertEquals(listOf(b),matches(a,listOf(b,b.copy(title="A - X (Karaoke)"))))
        }
    }
    @Test fun cachedAudioBelongsToOneRecordingAndOneVersion() {
        val old = Address(original.id,"https://audio.example/stream",false,10,true)
        assertFalse(old.validFor(original,false))
        val first = old.copy(recording=json.encodeToString(Recording(official)))
        val second = old.copy(recording=json.encodeToString(Recording(music)))
        assertNotEquals(first.cacheKey(),second.cacheKey())
        assertNotEquals(original.id,first.cacheKey())
        assertTrue(first.validFor(original,true))
        assertEquals(official,first.actual())
        assertNull(first.copy(hls=true).cacheKey())
        assertFalse(first.copy(recording="{").validFor(original,false))
        assertFalse(first.validFor(original.copy(artist="Another artist"),false))
        assertFalse(first.copy(alternate=false,recording=null).validFor(original,true))
    }
}
