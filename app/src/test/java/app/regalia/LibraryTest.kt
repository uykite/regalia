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
