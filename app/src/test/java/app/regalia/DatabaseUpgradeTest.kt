package app.regalia

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.room.Room
import app.regalia.data.*
import app.regalia.domain.json
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class DatabaseUpgradeTest {
    @Test fun oldLibraryAndOfflineFlagsSurvive() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "upgrade-from-1.db"
        val schema = json.parseToJsonElement(File("schemas/app.regalia.data.MusicDb/1.json").readText())
            .jsonObject.getValue("database").jsonObject
        context.openOrCreateDatabase(name,Context.MODE_PRIVATE,null).use { db ->
            schema.getValue("entities").jsonArray.forEach { raw ->
                val entity = raw.jsonObject
                db.execSQL(entity.getValue("createSql").jsonPrimitive.content
                    .replace("\${TABLE_NAME}",entity.getValue("tableName").jsonPrimitive.content))
            }
            schema.getValue("setupQueries").jsonArray.forEach { db.execSQL(it.jsonPrimitive.content) }
            db.execSQL("""INSERT INTO tracks VALUES('sc:1','{"id":"sc:1","title":"Test","artist":"Singer","url":"https://soundcloud.com/test/music"}',42,45,7,1)""")
            db.execSQL("""INSERT INTO playlists VALUES('mix','Collection','["sc:1"]')""")
            db.execSQL("""INSERT INTO streams VALUES('sc:1','https://audio.example/file',0,101,1)""")
            db.execSQL("""INSERT INTO queries VALUES('Singer',42)""")
            db.version=1
        }
        val fresh=Room.databaseBuilder(context,MusicDb::class.java,name)
            .addMigrations(STREAM_IDENTITY_MIGRATION, WAVE_V3_MIGRATION, PLAY_EVENTS_V4_MIGRATION).build()
        try {
            val dao=fresh.dao()
            val row=dao.row("sc:1")!!
            assertTrue(row.downloaded)
            assertEquals(42L,row.liked)
            assertEquals(7,row.plays)
            assertEquals("Singer",row.read().artist)
            assertEquals(listOf("sc:1"),dao.mix("mix")!!.read().tracks)
            assertFalse(dao.stream("sc:1")!!.validFor(row.read(),false))
            assertEquals(listOf("Singer"),dao.queries().first())
            dao.saveFeature(TrackFeaturesRow("sc:1","[\"calm\"]","Ambient","[]",82,0.3f,100L))
            assertEquals("Ambient",dao.feature("sc:1")!!.toModel().genre)
            dao.saveFeedback(WaveFeedbackRow("sc:1","singer",2,false,200L,row.content))
            assertEquals(1,dao.feedbackSnapshot().size)
            dao.insertPlayEvent(PlayEventRow(trackId="sc:1",artist="Singer",genre="Ambient",durationMs=180_000L,playedAt=300L))
            assertEquals(1,dao.playEventsSnapshot().size)
            dao.saveSmartPlaylist(SmartPlaylistRow("custom:1","Night","{\"mood\":\"night\"}",400L))
            assertEquals(1,dao.observeSmartPlaylists().first().size)
        } finally { fresh.close() }
    }
}
