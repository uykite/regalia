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
            .addMigrations(STREAM_IDENTITY_MIGRATION, WAVE_V3_MIGRATION, PLAY_EVENTS_V4_MIGRATION, TASTE_ENGINE_V5_MIGRATION, MIX_PROFILES_V6_MIGRATION).build()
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
            dao.saveFeature(TrackFeaturesRow("sc:1","[\"calm\"]","Ambient","[]",82,0.3f,100L,bass=0.4f,brightness=0.35f,punch=0.25f,acousticSamples=2))
            val feat = dao.feature("sc:1")!!.toModel()
            assertEquals("Ambient",feat.genre)
            assertEquals(0.4f,feat.bass,0.001f)
            assertEquals(2,feat.acousticSamples)
            dao.saveFeedback(WaveFeedbackRow("sc:1","singer",2,false,200L,row.content))
            assertEquals(1,dao.feedbackSnapshot().size)
            dao.insertPlayEvent(PlayEventRow(trackId="sc:1",artist="Singer",genre="Ambient",durationMs=180_000L,playedAt=300L))
            assertEquals(1,dao.playEventsSnapshot().size)
            dao.saveSmartPlaylist(SmartPlaylistRow("custom:1","Night","{\"mood\":\"night\"}",400L))
            assertEquals(1,dao.observeSmartPlaylists().first().size)
            dao.insertSignal(ListeningSignalRow(trackId="sc:1",canonicalKey="singer|test",artistKey="singer",type="complete",listenRatio=0.95f,listenedMs=170_000L,dayPart="night",fromAura=true,editions="",script="lat",createdAt=500L))
            assertEquals(1,dao.signalsSnapshot().size)
            dao.saveCoListen(CoListenEdgeRow(fromKey="a|1",toKey="b|2",fromArtist="a",toArtist="b",weight=2.0f,updatedAt=600L))
            assertEquals(1,dao.coListenSnapshot().size)
            val mixProf = app.regalia.domain.TrackMixProfile(
                trackId = "sc:1", bpm = 124.5f, bpmConfidence = 0.85f, beatPhaseMs = 120L,
                camelot = "8A", keyConfidence = 0.62f, cueInMs = 800L, cueOutMs = 192_000L,
                loudnessRmsDb = -11.2f, introVocalRatio = 0.25f, outroVocalRatio = 0.40f,
                introEnergy = 0.55f, outroEnergy = 0.48f,
                outroEnvelope = listOf(0.5f, 0.4f), introEnvelope = listOf(0.2f, 0.6f), analyzedAt = 700L
            )
            dao.saveMixProfile(mixProf.toRow())
            val loadedProf = dao.mixProfile("sc:1")!!.toModel()
            assertEquals(124.5f, loadedProf.bpm, 0.01f)
            assertEquals("8A", loadedProf.camelot)
            assertEquals(192_000L, loadedProf.cueOutMs)
            assertEquals(listOf(0.5f, 0.4f), loadedProf.outroEnvelope)
            assertTrue(loadedProf.hasRealAudio)
        } finally { fresh.close() }
    }
}
