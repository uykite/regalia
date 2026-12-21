package app.regalia

import app.regalia.data.Catalog
import app.regalia.data.KeyStore
import app.regalia.domain.Hit
import app.regalia.domain.Kind
import app.regalia.domain.Source
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumSearchTest {
    private val keys = object : KeyStore {
        override var client = "local"
        override var fetched = System.currentTimeMillis()
    }

    @Test fun availableAlbumsSurviveTrackFailureAndInvalidRows() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.encodedPath != "/users/42/albums") throw IOException("tracks unavailable")
            val valid = """{"id":88,"title":"Night","permalink_url":"https://soundcloud.com/artist/sets/night"}"""
            val missingId = """{"title":"No id","permalink_url":"https://soundcloud.com/artist/sets/bad"}"""
            val invalidUrl = """{"id":99,"title":"Broken","permalink_url":"https://example.org/sets/bad"}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"collection":[$valid,$valid,$missingId,$invalidUrl]}""".toResponseBody()).build()
        }.build()
        val page = Catalog(client, keys).open(Hit("42", "Artist", "", "",
            "https://soundcloud.com/artist", Source.SC, Kind.ARTIST))
        assertTrue(page.tracks.isEmpty())
        assertEquals(listOf("88"), page.albums.map(Hit::id))
    }

    @Test
    fun parsesSoundCloudAlbumSearchAndArtistAlbums() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = when (req.url.encodedPath) {
                "/search/albums" -> """{"collection":[{"id":77,"title":"April Mixtape 3","permalink_url":"https://soundcloud.com/snowstrippers/sets/april-mixtape-3","artwork_url":"https://i1.sndcdn.com/artworks-test-large.jpg","track_count":14,"release_date":"2023-05-05T00:00:00Z","user":{"username":"Snow Strippers","verified":true}}]}"""
                "/users/42/tracks" -> """{"collection":[{"id":123,"title":"Under Your Spell","user":{"username":"Snow Strippers"},"permalink_url":"https://soundcloud.com/snowstrippers/under-your-spell","duration":190000}]}"""
                "/users/42/albums" -> """{"collection":[{"id":88,"title":"Night Killaz Vol. 1","permalink_url":"https://soundcloud.com/snowstrippers/sets/night-killaz-vol-1","track_count":7,"release_date":"2024-01-12T00:00:00Z","user":{"username":"Snow Strippers","verified":true}}]}"""
                else -> """{"collection":[]}"""
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody())
                .build()
        }.build()

        val catalog = Catalog(client, keys)
        val albums = catalog.search("April Mixtape", Source.SC, Kind.ALBUM)
        assertEquals(1, albums.size)
        val alb = albums.first()
        assertEquals(Kind.ALBUM, alb.kind)
        assertEquals("April Mixtape 3", alb.name)
        assertEquals("Snow Strippers", alb.by)
        assertEquals(14L, alb.trackCount)
        assertEquals("2023", alb.year)
        assertTrue(alb.art.contains("-t500x500."))

        val artistHit = app.regalia.domain.Hit("42", "Snow Strippers", "", "", "https://soundcloud.com/snowstrippers", Source.SC, Kind.ARTIST)
        val page = catalog.open(artistHit)
        assertEquals(1, page.tracks.size)
        assertEquals(1, page.albums.size)
        assertEquals("Night Killaz Vol. 1", page.albums.first().name)
        assertEquals("2024", page.albums.first().year)
    }
}
