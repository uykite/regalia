package app.regalia

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.regalia.data.*
import app.regalia.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class LibraryTest {
    @Test fun passiveSignalsNeverReplaceAnExplicitLikeOrDislike() = runBlocking {
        val db=Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),MusicDb::class.java).build()
        try {
            val store=LibraryStore(db)
            val song=Track("sc:19","Song","Artist","https://soundcloud.com/test/song")
            store.like(song)
            store.recordWaveFeedback(song,-1,false)
            assertEquals(2,store.waveFeedback.first().single().rating)
            store.recordWaveFeedback(song,-2,true)
            store.recordWaveFeedback(song,1,false)
            assertTrue(store.waveFeedback.first().single().disliked)
            assertTrue(store.library.first().likes.isEmpty())
        } finally { db.close() }
    }

    @Test fun restoreIsAtomicAndIdempotent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context,MusicDb::class.java).build()
        try {
            val store = LibraryStore(db)
            val a = Track("sc:123","Dawn","Test","https://soundcloud.com/user/dawn")
            val b = a.copy(id="sc:124",title="Noon")
            store.like(a)
            store.played(b)
            store.played(b)
            val id = store.create("Morning",listOf(a,b))
            store.change(id) { it.copy(tracks=it.tracks.moved(0,1)) }
            val raw = store.export()
            store.dao.remove(id)
            store.like(a)
            store.downloaded(a.id,true)
            store.restore(raw)
            store.restore(raw)
            assertTrue(runCatching { store.restore(raw.replace("sc:123","bad:id")) }.isFailure)
            val state = store.library.first()
            assertEquals(listOf(a),state.likes)
            assertEquals(listOf(b,a),state.entries(id))
            assertEquals(listOf(b),state.frequent)
            assertEquals(2,store.dao.row(b.id)?.plays)
            assertTrue(a.id in state.downloads)
            assertFalse(raw.contains("downloaded"))
        } finally { db.close() }
    }
}
