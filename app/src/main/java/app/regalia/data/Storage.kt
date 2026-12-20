package app.regalia.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.regalia.domain.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Entity(tableName = "tracks")
data class Row(@PrimaryKey val id: String, val content: String, val liked: Long = 0,
               val lastPlay: Long = 0, val plays: Int = 0, val downloaded: Boolean = false) {
    fun read() = json.decodeFromString<Track>(content)
    fun item() = LibraryTrack(read(), liked, lastPlay, plays)
}
@Entity(tableName = "playlists")
data class MixRow(@PrimaryKey val id: String, val name: String, val entries: String) {
    fun read() = Mix(id, name, json.decodeFromString(entries))
}
@kotlinx.serialization.Serializable
data class Recording(val track: Track,val speed: Float=1f,val acoustic: Boolean=false) {
    fun matchesSource(song: Track): Boolean {
        if(!acoustic) return speed==1f && (
            matches(song,listOf(track)).isNotEmpty() ||
                (!song.sc && !track.sc && looseYoutubeMatches(song,listOf(track)).isNotEmpty())
        )
        if(speed !in .85f..1.16f || !mayCompareAudio(song,track)) return false
        return kotlin.math.abs(track.duration/speed.toDouble()-song.duration)<song.duration*.005
    }
}

@Entity(tableName = "streams")
data class Address(@PrimaryKey val id: String, val url: String, val hls: Boolean, val resolved: Long,
                   val alternate: Boolean = false, val recording: String? = null) {
    fun details(): Recording? = recording?.let { runCatching { json.decodeFromString<Recording>(it) }.getOrNull() }
    fun actual(): Track? = details()?.track
    fun cacheKey(): String? = when {
        hls -> null // Media3 keys each HLS segment by URI.
        alternate -> "recording-v2:$id:${actual()?.id ?: "unknown"}"
        else -> id
    }
    fun validFor(song: Track, forced: Boolean): Boolean {
        if (id!=song.id) return false
        if (!alternate) return !forced && !song.preview
        return details()?.matchesSource(song)==true // Unidentified v1 replacements have no proof.
    }
}

// Existing downloads, likes, playlists, history and the signed addresses of original streams survive the upgrade.
val STREAM_IDENTITY_MIGRATION = object : Migration(1,2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE streams ADD COLUMN recording TEXT")
    }
}
@Entity(tableName = "queries")
data class QueryRow(@PrimaryKey val term: String, val stamp: Long)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM tracks") fun observe(): Flow<List<Row>>
    @Query("SELECT * FROM tracks") suspend fun snapshot(): List<Row>
    @Query("SELECT * FROM tracks WHERE id=:id") suspend fun row(id: String): Row?
    @Upsert suspend fun save(row: Row)
    @Query("SELECT * FROM playlists ORDER BY rowid DESC") fun observeMixes(): Flow<List<MixRow>>
    @Query("SELECT * FROM playlists ORDER BY rowid") suspend fun mixes(): List<MixRow>
    @Query("SELECT * FROM playlists WHERE id=:id") suspend fun mix(id: String): MixRow?
    @Upsert suspend fun save(mix: MixRow)
    @Query("DELETE FROM playlists WHERE id=:id") suspend fun remove(id: String)
    @Query("SELECT * FROM streams WHERE id=:id") suspend fun stream(id: String): Address?
    @Upsert suspend fun save(address: Address)
    @Query("DELETE FROM streams WHERE id=:id") suspend fun forget(id: String)
    @Query("SELECT term FROM queries ORDER BY stamp DESC LIMIT 16") fun queries(): Flow<List<String>>
    @Upsert suspend fun save(query: QueryRow)
    @Query("DELETE FROM queries") suspend fun clearQueries()
    @Query("DELETE FROM queries WHERE term NOT IN (SELECT term FROM queries ORDER BY stamp DESC LIMIT 16)") suspend fun trim()
}

@Database(entities = [Row::class, MixRow::class, Address::class, QueryRow::class], version = 2)
abstract class MusicDb : RoomDatabase() { abstract fun dao(): LibraryDao }

data class Library(val rows: List<LibraryTrack> = emptyList(), val mixes: List<Mix> = emptyList(),
                   val downloads: Set<String> = emptySet()) {
    val byId = rows.associate { it.track.id to it.track }
    val likes = rows.filter { it.liked > 0 }.sortedByDescending { it.liked }.map { it.track }
    val recent = rows.filter { it.lastPlay > 0 }.sortedByDescending { it.lastPlay }.map { it.track }
    val frequent = rows.filter { it.plays >= 2 }.sortedByDescending { it.plays }.map { it.track }
    fun entries(id: String) = mixes.find { it.id == id }?.tracks.orEmpty().mapNotNull(byId::get)
}

@Singleton
class LibraryStore @Inject constructor(val db: MusicDb) {
    val dao = db.dao()
    val library = combine(dao.observe(), dao.observeMixes()) { rows, lists ->
        Library(rows.map { it.item() },lists.map { it.read() }, rows.filter { it.downloaded }.map { it.id }.toSet())
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)

    private suspend fun row(track: Track): Row {
        val content = json.encodeToString(track)
        return dao.row(track.id)?.copy(content = content) ?: Row(track.id, content)
    }
    suspend fun like(track: Track) = db.withTransaction {
        val item = row(track)
        dao.save(item.copy(liked = if (item.liked == 0L) System.currentTimeMillis() else 0))
    }
    suspend fun played(track: Track) = db.withTransaction {
        val item = row(track)
        dao.save(item.copy(plays = item.plays + 1, lastPlay = System.currentTimeMillis()))
    }
    suspend fun remember(track: Track) = db.withTransaction { dao.save(row(track)) }
    suspend fun downloaded(id: String, done: Boolean) = db.withTransaction {
        dao.row(id)?.let { dao.save(it.copy(downloaded = done)) }
    }
    suspend fun search(term: String) = db.withTransaction {
        dao.save(QueryRow(term, System.currentTimeMillis()))
        dao.trim()
    }
    suspend fun create(name: String, tracks: List<Track> = emptyList()): String = db.withTransaction {
        require(name.isNotBlank())
        val id = UUID.randomUUID().toString()
        tracks.forEach { dao.save(row(it)) }
        dao.save(MixRow(id, name.trim(), json.encodeToString(tracks.map { it.id })))
        id
    }
    suspend fun change(id: String, edit: (Mix) -> Mix) = db.withTransaction {
        val old = dao.mix(id)?.read() ?: return@withTransaction
        val new = edit(old)
        require(new.name.isNotBlank())
        dao.save(MixRow(id, new.name.trim(), json.encodeToString(new.tracks)))
    }
    suspend fun add(id: String, track: Track) = db.withTransaction {
        dao.save(row(track))
        change(id) { it.copy(tracks = (it.tracks + track.id).distinct()) }
    }
    suspend fun export(): String = db.withTransaction {
        val lists = dao.mixes().map { it.read() }
        val used = lists.flatMap { it.tracks }.toSet()
        val items = dao.snapshot().filter { it.liked > 0 || it.lastPlay > 0 || it.id in used }
        json.encodeToString(Backup(tracks = items.map { it.item() }, playlists = lists))
    }
    suspend fun restore(raw: String) {
        val backup = json.decodeFromString<Backup>(raw).checked()
        db.withTransaction {
            backup.tracks.forEach {
                val row = row(it.track)
                dao.save(row.copy(liked = maxOf(it.liked,row.liked), lastPlay = maxOf(it.lastPlay,row.lastPlay),
                    plays = maxOf(it.plays,row.plays)))
            }
            backup.playlists.forEach { dao.save(MixRow(it.id,it.name,json.encodeToString(it.tracks))) }
        }
    }
}
