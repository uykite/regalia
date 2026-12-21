package app.regalia

import app.regalia.data.Catalog
import app.regalia.data.KeyStore
import app.regalia.domain.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.*
import java.util.concurrent.TimeUnit

/** Optional integration tests. Run with -Dregalia.online=true on a connected machine. */
class LiveCatalogTest {
    private val client = OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).callTimeout(30,TimeUnit.SECONDS)
        .addInterceptor { c ->
            val start=System.nanoTime()
            try { c.proceed(c.request()) } finally {
                println("HTTP "+c.request().url.host+" "+(System.nanoTime()-start)/1000000+" ms")
            }
        }.build()
    private val keys = object : KeyStore { override var client = ""; override var fetched = 0L }
    // JVM integration tests use a local decoder. Android builds use MediaExtractor and MediaCodec.
    private val catalog by lazy { Catalog(client,keys,::decodeSample) }
    private fun decodeSample(bytes: ByteArray): Excerpt {
        val process=ProcessBuilder("ffmpeg","-v","error","-nostdin","-i","pipe:0","-t","14",
            "-ac","1","-ar","44100","-f","s16le","pipe:1").redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val writer=kotlin.concurrent.thread { runCatching { process.outputStream.use { it.write(bytes) } } }
        return try {
            val decoded=process.inputStream.use { it.readBytes() }
            writer.join(2000)
            check(process.waitFor(5,TimeUnit.SECONDS) && process.exitValue()==0)
            println("Decoded ${bytes.size} public bytes to ${decoded.size/2} samples")
            Excerpt(ShortArray(decoded.size/2) {
                ((decoded[it*2].toInt() and 255) or (decoded[it*2+1].toInt() shl 8)).toShort()
            },44100)
        } finally { if(process.isAlive) process.destroyForcibly() }
    }
    @Before fun enabled() { Assume.assumeTrue(java.lang.Boolean.getBoolean("regalia.online")) }
    @Test fun soundCloudStreams() = runBlocking {
        val charts = catalog.charts("all-music")
        val song = charts.first { !it.preview && it.wave.isNotEmpty() }
        Assert.assertTrue(keys.client.isNotEmpty())
        Assert.assertTrue(catalog.related(song).isNotEmpty())
        Assert.assertEquals(80,catalog.wave(song).size)
        val address = catalog.resolve(song)
        client.newCall(Request.Builder().url(address.url).build()).execute().use {
            Assert.assertTrue(it.isSuccessful)
            if (address.hls) Assert.assertTrue(it.body!!.string().startsWith("#EXTM3U"))
        }
        for (kind in Kind.entries) Assert.assertTrue(catalog.search("ambient",Source.SC,kind).isNotEmpty())
    }
    @Test fun publicPlaylist() = runBlocking {
        val hit = catalog.search("piano",Source.SC,Kind.PLAYLIST).first { it.url.contains("/sets/") }
        val tracks = catalog.open(hit).tracks
        Assert.assertTrue(tracks.isNotEmpty())
        tracks.forEach { it.validate() }
    }
    @Test fun publicSpotifyEmbedWithoutAccount() = runBlocking {
        val spotify = app.regalia.data.SpotifyClient(client,app.regalia.data.NoopSpotifyAuth,
            app.regalia.data.NoopSpotifyTokenRefresher)
        val id = spotify.resolvePlaylistUrl("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")
        val page = spotify.playlistTracks(id, publicFallback = true)
        Assert.assertTrue(page.title.isNotBlank())
        Assert.assertTrue(page.tracks.isNotEmpty())
        Assert.assertTrue(page.tracks.all { it.title.isNotBlank() && it.spotifyId.isNotBlank() })
    }
    @Test fun lyrics() = runBlocking {
        val track = Track("sc:9","Yellow","Coldplay","https://soundcloud.com/coldplay/yellow",
            duration=266000,album="Parachutes")
        val lyrics = catalog.lyrics(track)
        Assert.assertTrue(lyrics.lines.isNotEmpty() || lyrics.plain.isNotBlank())
    }
    private suspend fun officialRelease(): Track {
        val hits=catalog.search("2hollis human after all",Source.SC,Kind.TRACK)
        val songs=hits.mapNotNull(Hit::track)
        val exact=songs.first()
        println("Top hit: ${exact.id} ${exact.artist} — ${exact.title} ${clock(exact.duration)}, preview=${exact.preview}")
        Assert.assertEquals("2hollis",exact.artist.lowercase())
        Assert.assertEquals("human after all",exact.title.lowercase())
        Assert.assertTrue(exact.duration in 214000..220000)
        Assert.assertTrue(exact.isrc.isNotBlank())
        Assert.assertEquals(songs.size,songs.distinctBy(Track::id).size)
        Assert.assertTrue(matches(exact,songs.filterNot { it.preview }).none { it.duration>225000 })
        return exact
    }

    @Test fun artistAndTitleLookup() = runBlocking {
        val official=officialRelease()
        val reversed=catalog.search("Human After All — 2hollis",Source.SC,Kind.TRACK)
        Assert.assertEquals(official.id,reversed.first().track!!.id)
    }

    @Test fun fullRecordingForPreview() = runBlocking {
        val exact=officialRelease()
        val options=catalog.search(recordingQuery(exact),Source.SC,Kind.TRACK).mapNotNull(Hit::track)
        for(item in options.take(3)) println("Can compare ${item.id} ${mayCompareAudio(exact,item)} "+item.wave.substringBefore(".com/"))
        val address=try { catalog.resolve(exact) } catch (e: Exception) {
            generateSequence<Throwable>(e) { it.cause }.flatMap { it.suppressed.asSequence() }.forEach { println("Lookup: "+it.javaClass.simpleName+" "+it.message?.substringBefore("https://")+" at "+it.stackTrace.firstOrNull { f -> f.className.startsWith("app.regalia") }) }
            throw e
        }
        if(exact.preview) {
            Assert.assertTrue(address.alternate)
            val actual=checkNotNull(address.actual())
            Assert.assertTrue(address.validFor(exact,true))
            val details=checkNotNull(address.details())
            println("Acoustic match=${details.acoustic} rate=${details.speed}, adjusted ms=${actual.duration/details.speed}")
            if(!details.acoustic) Assert.assertEquals(listOf(actual),matches(exact,listOf(actual)))
            else Assert.assertEquals(exact.duration.toDouble(),actual.duration/details.speed.toDouble(),1100.0)
            println("Audio: ${actual.id} ${actual.artist} — ${actual.title} ${clock(actual.duration)}")
        }
        client.newCall(Request.Builder().url(address.url).addHeader("Range","bytes=0-2047").build()).execute().use {
            Assert.assertTrue("HTTP "+it.code,it.isSuccessful)
            Assert.assertTrue(it.body!!.byteStream().read()>=0)
        }
    }

    @Test fun youtube() = runBlocking {
        val result = catalog.search("Coldplay Yellow",Source.YT,Kind.TRACK)
        val song = result.first().track!!
        Assert.assertTrue(catalog.resolve(song).url.startsWith("https://"))
    }
}
