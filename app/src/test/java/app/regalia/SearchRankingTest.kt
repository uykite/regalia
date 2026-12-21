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
    @Test fun youtubeArtistIncludesCollaborationsAndFiltersVideoNoise() {
        val release=music.copy(id="yt:kai_track",artist="9mice & Kai Angel",title="1 more",verified=false)
        val unrelated=official.copy(id="yt:other",artist="News",title="Kai Angel",plays=600000000)
        val interview=official.copy(id="yt:interview",artist="Kai Angel",title="Интервью с Kai Angel",plays=9000000)
        val short=official.copy(id="yt:clip",artist="Kai Angel",title="1 more #shorts",duration=18000)
        val copy=official.copy(id="yt:fan",artist="Fan videos",title="Kai Angel 1 more")
        val tracks=listOf(interview,short,unrelated,copy,release)
        for (request in listOf("Kai Angel","KaiAngel","Kai Angel - Topic","Kai Angel 1 more","1 more — Kai Angel")) {
            assertEquals(request,release,rankTracks(request,tracks).first())
            assertTrue(request,hasGoodResult(request,listOf(release)))
        }
        assertEquals(interview,rankTracks("Kai Angel интервью",tracks).first())
    }

    @Test fun youtubeArtistSpellingToleranceDoesNotAuthorizeAutomaticSubstitution() {
        val reel=official.copy(id="yt:teaser",title="2holis",artist="Music news",plays=900000000)
        for (request in listOf("2holis","2 hollis","2holis human after all","Human After All 2holis")) {
            assertEquals(request,music,rankTracks(request,listOf(reel,music)).first())
            assertTrue(request,hasGoodResult(request,listOf(music)))
        }
        assertTrue(matches(original,listOf(music.copy(artist="2holis - Topic"))).isEmpty())
    }

    @Test fun sameYoutubeVideoPrefersMusicMetadataWithoutHidingOtherVersions() {
        val video=official.copy(id=music.id,plays=800000000)
        val edit=music.copy(id="yt:remix_id",title="Human After All (remix)")
        for (cards in listOf(listOf(video,edit,music),listOf(music,edit,video))) {
            assertEquals(listOf(music,edit),rankTracks("2hollis Human After All",cards))
        }
        assertEquals(video,rankTracks("2hollis",listOf(video,music.copy(artist="",duration=0))).single())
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

    @Test fun soundCloudArtistRankingFiltersEmptyClonesAndPrioritizesVerified() {
        val verified = Hit("256335704","2hollis","","","https://soundcloud.com/2hollis",
            Source.SC,Kind.ARTIST,verified=true,followers=183735,trackCount=102,artistId="256335704")
        val clone1 = Hit("1539113384","2holis","","","https://soundcloud.com/2holis-1",
            Source.SC,Kind.ARTIST,followers=46,trackCount=0,artistId="1539113384")
        val clone2 = Hit("1602586020","2holis","","","https://soundcloud.com/2holis-2",
            Source.SC,Kind.ARTIST,followers=0,trackCount=0,artistId="1602586020")
        val unrelated = Hit("472407597","Nor Cholis","Nor Cholis","","https://soundcloud.com/nor-cholis",
            Source.SC,Kind.ARTIST,followers=508,trackCount=4,artistId="472407597")
        val fan = Hit("1642116629","2hollis*","","","https://soundcloud.com/2hollis-star",
            Source.SC,Kind.ARTIST,followers=51,trackCount=5,artistId="1642116629")

        val ranked = rankArtists("2holis", listOf(clone1, clone2, unrelated, fan, verified))
        assertEquals("256335704", ranked.first().id)
        assertTrue(ranked.none { it.trackCount == 0L })
        assertTrue(ranked.none { it.name == "Nor Cholis" })
        assertTrue(hasStrongArtistResult("2holis", ranked))
    }

    @Test fun kaiAngelRankingPrefersActiveProfilesOverEmptyClones() {
        val collab = Hit("1023668788","Kai Angel & 9mice","","","https://soundcloud.com/kaiangel9mice",
            Source.SC,Kind.ARTIST,followers=102379,trackCount=272,artistId="1023668788")
        val solo = Hit("1043731018","kai angel","","","https://soundcloud.com/kai-angel",
            Source.SC,Kind.ARTIST,followers=40469,trackCount=255,artistId="1043731018")
        val empty = Hit("1760706669","kai angel","","","https://soundcloud.com/kai-empty",
            Source.SC,Kind.ARTIST,followers=1,trackCount=0,artistId="1760706669")
        val small = Hit("738352411","Kai Angel","","","https://soundcloud.com/kai-small",
            Source.SC,Kind.ARTIST,followers=53,trackCount=24,artistId="738352411")

        val ranked = rankArtists("Kai Angel", listOf(empty, small, collab, solo))
        assertEquals(listOf("1043731018", "1023668788"), ranked.take(2).map { it.id })
        assertTrue(ranked.none { it.id == "1760706669" })
    }

    @Test fun youtubeArtistEntriesWithSameChannelIdAreMerged() {
        val musicArtist = Hit("UC1234567890","2hollis","","","https://www.youtube.com/channel/UC1234567890",
            Source.YT,Kind.ARTIST,verified=true,musicArtist=true,artistId="UC1234567890")
        val channel = Hit("UC1234567890","2hollis - Topic","","https://img.example/a.jpg",
            "https://www.youtube.com/channel/UC1234567890",
            Source.YT,Kind.ARTIST,followers=550000,trackCount=80,artistId="UC1234567890")

        val ranked = rankArtists("2hollis", listOf(channel, musicArtist))
        assertEquals(1, ranked.size)
        val merged = ranked.single()
        assertTrue(merged.musicArtist)
        assertTrue(merged.verified)
        assertEquals(550000L, merged.followers)
        assertEquals(80L, merged.trackCount)
        assertEquals("https://img.example/a.jpg", merged.art)
    }

    @Test fun artistMatchesHandlesTopicSuffixAndCollaborations() {
        assertTrue(artistMatches("Kai Angel", "9mice & Kai Angel"))
        assertTrue(artistMatches("Kai Angel - Topic", "Kai Angel"))
        assertTrue(artistMatches("2hollis - Topic", "2hollis"))
        assertFalse(artistMatches("2hollis", "Nor Cholis"))
    }

    @Test fun looseYoutubeMatchesAllowsCleanReuploadAndRejectsEdits() {
        val ytOrig = Track("yt:orig1", "Another High", "Snow Strippers",
            "https://www.youtube.com/watch?v=orig1", duration = 139_000)
        val scOrig = ytOrig.copy(id = "sc:999", url = "https://soundcloud.com/snow-strippers/another-high")
        val cleanFan = Track("yt:fan1", "Snow Strippers - Another High (Audio)", "random uploader",
            "https://www.youtube.com/watch?v=fan1", duration = 140_500, verified = false)
        val prodFan = Track("yt:fan2", "Snow Strippers - Another High (prod. x) [Official Visualizer]", "random uploader",
            "https://www.youtube.com/watch?v=fan2", duration = 139_200, verified = false)
        val slowed = cleanFan.copy(id = "yt:slow", title = "Snow Strippers - Another High (slowed + reverb)")
        val remix = cleanFan.copy(id = "yt:rmx", title = "Snow Strippers - Another High (Remix)")
        val wrongLen = cleanFan.copy(id = "yt:len", duration = 160_000)
        assertTrue(matches(ytOrig, listOf(cleanFan)).isEmpty())
        assertEquals(listOf(prodFan, cleanFan), looseYoutubeMatches(ytOrig, listOf(slowed, remix, wrongLen, cleanFan, prodFan)))
        assertEquals(listOf(prodFan, cleanFan), looseYoutubeMatches(scOrig, listOf(slowed, remix, wrongLen, cleanFan, prodFan)))
    }

    @Test fun cyrillicQueryMatchesLatinYoutubeArtistAndTracks() {
        val kai = music.copy(id = "yt:kai1", title = "andy warhol", artist = "Kai Angel", musicCatalog = true)
        val gladiator = official.copy(id = "yt:kai2", title = "Kai Angel - gladiator (Official Music Video)", artist = "kai angel")
        val unrelated = official.copy(id = "yt:other", title = "Random song", artist = "Other Artist", plays = 50_000_000)
        val ranked = rankTracks("кай ангел", listOf(unrelated, gladiator, kai))
        assertEquals("yt:kai1", ranked.first().id)
        assertTrue(hasGoodResult("кай ангел", ranked))
        assertEquals("kay angel", transliterationQuery("кай ангел"))
    }
}
