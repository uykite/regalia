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
                (!track.sc && looseYoutubeMatches(song,listOf(track)).isNotEmpty())
        )
        if(speed !in .85f..1.16f || !mayCompareAudio(song,track)) return false
        return kotlin.math.abs(track.duration/speed.toDouble()-song.duration)<song.duration*.005
    }
}

@Entity(tableName = "streams")
data class Address(@PrimaryKey val id: String, val url: String, val hls: Boolean, val resolved: Long,
                   val alternate: Boolean = false, val recording: String? = null) {
    @Ignore var client: String? = null
    fun withClient(name: String?): Address = apply { client = name }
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

@Entity(tableName = "track_features")
data class TrackFeaturesRow(
    @PrimaryKey val id: String,
    val moods: String,
    val genre: String,
    val tags: String,
    val bpm: Int,
    val energy: Float,
    val analyzedAt: Long
) {
    fun toModel(): TrackFeatures = TrackFeatures(
        trackId = id,
        moods = runCatching { json.decodeFromString<List<String>>(moods) }.getOrDefault(emptyList()),
        genre = genre,
        tags = runCatching { json.decodeFromString<List<String>>(tags) }.getOrDefault(emptyList()),
        bpm = bpm,
        energy = energy,
        analyzedAt = analyzedAt
    )
}

@Entity(tableName = "wave_feedback")
data class WaveFeedbackRow(
    @PrimaryKey val trackId: String,
    val artistKey: String,
    val rating: Int,
    val disliked: Boolean,
    val updatedAt: Long,
    val trackJson: String
) {
    fun toModel(): WaveFeedback = WaveFeedback(
        trackId = trackId,
        artistKey = artistKey,
        rating = rating,
        disliked = disliked,
        updatedAt = updatedAt,
        track = trackJson.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString<Track>(it) }.getOrNull()
        }
    )
}

val WAVE_V3_MIGRATION = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `track_features` (`id` TEXT NOT NULL, `moods` TEXT NOT NULL, `genre` TEXT NOT NULL, `tags` TEXT NOT NULL, `bpm` INTEGER NOT NULL, `energy` REAL NOT NULL, `analyzedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `wave_feedback` (`trackId` TEXT NOT NULL, `artistKey` TEXT NOT NULL, `rating` INTEGER NOT NULL, `disliked` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `trackJson` TEXT NOT NULL, PRIMARY KEY(`trackId`))"""
        )
    }
}

@Entity(tableName = "play_events", indices = [Index(value = ["playedAt"])])
data class PlayEventRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: String,
    val artist: String,
    val genre: String,
    val durationMs: Long,
    val playedAt: Long
) {
    fun toModel(): PlayEvent = PlayEvent(trackId, artist, genre, durationMs, playedAt)
}

@Entity(tableName = "smart_playlists")
data class SmartPlaylistRow(
    @PrimaryKey val id: String,
    val name: String,
    val ruleJson: String,
    val createdAt: Long
) {
    fun toModel(): SmartPlaylist = SmartPlaylist(
        id = id,
        name = name,
        rule = runCatching { json.decodeFromString<SmartRule>(ruleJson) }.getOrDefault(SmartRule()),
        builtIn = false
    )
}

val PLAY_EVENTS_V4_MIGRATION = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `play_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `trackId` TEXT NOT NULL, `artist` TEXT NOT NULL, `genre` TEXT NOT NULL, `durationMs` INTEGER NOT NULL, `playedAt` INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE INDEX IF NOT EXISTS `index_play_events_playedAt` ON `play_events` (`playedAt`)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `smart_playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `ruleJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"""
        )
    }
}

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
    @Query("SELECT * FROM track_features") fun observeFeatures(): Flow<List<TrackFeaturesRow>>
    @Query("SELECT * FROM track_features WHERE id=:id") suspend fun feature(id: String): TrackFeaturesRow?
    @Upsert suspend fun saveFeature(row: TrackFeaturesRow)
    @Query("SELECT * FROM wave_feedback ORDER BY updatedAt DESC") fun observeFeedback(): Flow<List<WaveFeedbackRow>>
    @Query("SELECT * FROM wave_feedback ORDER BY updatedAt DESC") suspend fun feedbackSnapshot(): List<WaveFeedbackRow>
    @Query("SELECT * FROM wave_feedback WHERE trackId=:id") suspend fun feedback(id: String): WaveFeedbackRow?
    @Upsert suspend fun saveFeedback(row: WaveFeedbackRow)
    @Query("DELETE FROM wave_feedback WHERE trackId=:trackId") suspend fun removeFeedback(trackId: String)
    @Query("DELETE FROM wave_feedback WHERE disliked = 1") suspend fun clearDislikes()
    @Query("DELETE FROM wave_feedback") suspend fun clearAllFeedback()
    @Query("SELECT * FROM play_events ORDER BY playedAt DESC") fun observePlayEvents(): Flow<List<PlayEventRow>>
    @Query("SELECT * FROM play_events ORDER BY playedAt DESC") suspend fun playEventsSnapshot(): List<PlayEventRow>
    @Insert suspend fun insertPlayEvent(row: PlayEventRow)
    @Query("SELECT * FROM smart_playlists ORDER BY createdAt DESC") fun observeSmartPlaylists(): Flow<List<SmartPlaylistRow>>
    @Upsert suspend fun saveSmartPlaylist(row: SmartPlaylistRow)
    @Query("DELETE FROM smart_playlists WHERE id=:id") suspend fun deleteSmartPlaylist(id: String)
}

@Database(
    entities = [
        Row::class, MixRow::class, Address::class, QueryRow::class,
        TrackFeaturesRow::class, WaveFeedbackRow::class,
        PlayEventRow::class, SmartPlaylistRow::class
    ],
    version = 4
)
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
    val features: Flow<Map<String, TrackFeatures>> = dao.observeFeatures()
        .map { rows -> rows.associate { it.id to it.toModel() } }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
    val waveFeedback: Flow<List<WaveFeedback>> = dao.observeFeedback()
        .map { rows -> rows.map { it.toModel() } }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
    val playEvents: Flow<List<PlayEvent>> = dao.observePlayEvents()
        .map { rows -> rows.map { it.toModel() } }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
    val customSmartPlaylists: Flow<List<SmartPlaylist>> = dao.observeSmartPlaylists()
        .map { rows -> rows.map { it.toModel() } }
        .flowOn(kotlinx.coroutines.Dispatchers.Default)

    private suspend fun row(track: Track): Row {
        val content = json.encodeToString(track)
        return dao.row(track.id)?.copy(content = content) ?: Row(track.id, content)
    }
    suspend fun like(track: Track) = db.withTransaction {
        val item = row(track)
        val nowLiked = item.liked == 0L
        dao.save(item.copy(liked = if (nowLiked) System.currentTimeMillis() else 0))
        if (nowLiked) {
            dao.saveFeedback(
                WaveFeedbackRow(
                    trackId = track.id,
                    artistKey = mainArtist(track.artist),
                    rating = 2,
                    disliked = false,
                    updatedAt = System.currentTimeMillis(),
                    trackJson = json.encodeToString(track)
                )
            )
        } else {
            dao.removeFeedback(track.id)
        }
    }
    suspend fun setLiked(track: Track, liked: Boolean) = db.withTransaction {
        val item = row(track)
        dao.save(item.copy(liked = if (liked) item.liked.takeIf { it > 0L } ?: System.currentTimeMillis() else 0L))
    }
    suspend fun saveFeatures(features: TrackFeatures) = db.withTransaction {
        dao.saveFeature(
            TrackFeaturesRow(
                id = features.trackId,
                moods = json.encodeToString(features.moods),
                genre = features.genre,
                tags = json.encodeToString(features.tags),
                bpm = features.bpm,
                energy = features.energy,
                analyzedAt = features.analyzedAt
            )
        )
    }
    suspend fun recordWaveFeedback(track: Track, rating: Int, disliked: Boolean) = db.withTransaction {
        // A skip or a completed play can arrive after a button press, even in a later session.
        if (!disliked && rating in -1..1) {
            val existing = dao.feedback(track.id)
            if (existing != null && (existing.disliked || existing.rating >= 2)) return@withTransaction
        }
        val now = System.currentTimeMillis()
        dao.saveFeedback(
            WaveFeedbackRow(
                trackId = track.id,
                artistKey = mainArtist(track.artist),
                rating = rating,
                disliked = disliked,
                updatedAt = now,
                trackJson = json.encodeToString(track)
            )
        )
        if (disliked) {
            val existing = dao.row(track.id)
            if (existing != null && existing.liked > 0L) {
                dao.save(existing.copy(liked = 0L))
            }
        } else if (rating >= 2) {
            val item = row(track)
            dao.save(item.copy(liked = item.liked.takeIf { it > 0L } ?: now))
        }
    }
    suspend fun unDislike(trackId: String) = db.withTransaction { dao.removeFeedback(trackId) }
    suspend fun clearDislikes() = db.withTransaction { dao.clearDislikes() }
    suspend fun resetWaveTaste() = db.withTransaction { dao.clearAllFeedback() }
    suspend fun played(track: Track) = db.withTransaction {
        val now = System.currentTimeMillis()
        val item = row(track)
        dao.save(item.copy(plays = item.plays + 1, lastPlay = now))
        val genre = dao.feature(track.id)?.genre?.ifBlank { track.genre } ?: track.genre
        val durationMs = track.duration.takeIf { it > 0L } ?: 180_000L
        dao.insertPlayEvent(
            PlayEventRow(
                trackId = track.id,
                artist = track.artist,
                genre = genre,
                durationMs = durationMs,
                playedAt = now
            )
        )
    }
    suspend fun saveSmartPlaylist(name: String, rule: SmartRule, id: String? = null): String = db.withTransaction {
        require(name.isNotBlank())
        val finalId = id?.takeIf { it.isNotBlank() } ?: "custom:${UUID.randomUUID()}"
        dao.saveSmartPlaylist(
            SmartPlaylistRow(
                id = finalId,
                name = name.trim(),
                ruleJson = json.encodeToString(rule),
                createdAt = System.currentTimeMillis()
            )
        )
        finalId
    }
    suspend fun deleteSmartPlaylist(id: String) = db.withTransaction {
        dao.deleteSmartPlaylist(id)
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
    suspend fun likeImported(track: Track, likedAt: Long) = db.withTransaction {
        val item = row(track)
        val ts = likedAt.coerceAtLeast(1L)
        dao.save(item.copy(liked = maxOf(item.liked, ts)))
    }
    suspend fun ensurePlaylist(id: String, name: String) = db.withTransaction {
        if (dao.mix(id) == null) {
            dao.save(MixRow(id, name.trim().ifBlank { "Spotify" }, "[]"))
        }
    }
    suspend fun appendToPlaylist(id: String, name: String, track: Track) = db.withTransaction {
        dao.save(row(track))
        val existing = dao.mix(id)?.read()
        val targetName = existing?.name?.takeIf { it.isNotBlank() } ?: name.trim().ifBlank { "Spotify" }
        val entries = existing?.tracks.orEmpty()
        val updated = if (track.id in entries) entries else entries + track.id
        dao.save(MixRow(id, targetName, json.encodeToString(updated)))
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
