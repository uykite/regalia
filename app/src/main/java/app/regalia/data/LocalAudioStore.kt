package app.regalia.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import app.regalia.domain.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalAudioStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val tracks = MutableStateFlow<List<Track>>(emptyList())
    val scanning = MutableStateFlow(false)

    val permissionName: String
        get() = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    val hasPermission: Boolean
        get() = ContextCompat.checkSelfPermission(context, permissionName) == PackageManager.PERMISSION_GRANTED

    suspend fun scan(minDurationMs: Long = 15_000L): List<Track> {
        if (!hasPermission) {
            tracks.value = emptyList()
            return emptyList()
        }
        scanning.value = true
        return try {
            val result = withContext(Dispatchers.IO) {
                val list = mutableListOf<Track>()
                val projection = buildList {
                    add(MediaStore.Audio.Media._ID)
                    add(MediaStore.Audio.Media.TITLE)
                    add(MediaStore.Audio.Media.ARTIST)
                    add(MediaStore.Audio.Media.ALBUM)
                    add(MediaStore.Audio.Media.ALBUM_ID)
                    add(MediaStore.Audio.Media.DURATION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        add(MediaStore.Audio.Media.RELATIVE_PATH)
                    } else {
                        @Suppress("DEPRECATION")
                        add(MediaStore.Audio.Media.DATA)
                    }
                }.toTypedArray()

                val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
                val selectionArgs = arrayOf(minDurationMs.toString())
                val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                val albumArtBase = Uri.parse("content://media/external/audio/albumart")

                runCatching {
                    context.contentResolver.query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        projection,
                        selection,
                        selectionArgs,
                        sortOrder
                    )?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                        val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                        val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                        val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                        val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                        val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                        val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                        } else {
                            @Suppress("DEPRECATION")
                            cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                        }

                        while (cursor.moveToNext()) {
                            val mediaId = cursor.getLong(idCol)
                            val title = cursor.getString(titleCol).orEmpty().trim()
                            if (title.isEmpty()) continue
                            val rawArtist = cursor.getString(artistCol).orEmpty().trim()
                            val artist = if (rawArtist.equals("<unknown>", true) || rawArtist.isBlank()) {
                                "Unknown Artist"
                            } else rawArtist
                            val rawAlbum = cursor.getString(albumCol).orEmpty().trim()
                            val album = if (rawAlbum.equals("<unknown>", true)) "" else rawAlbum
                            val albumId = cursor.getLong(albumIdCol)
                            val duration = cursor.getLong(durationCol).coerceAtLeast(0L)
                            val rawPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
                            val folder = extractFolderName(rawPath)
                            val contentUri = ContentUris.withAppendedId(
                                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                mediaId
                            )
                            val artUri = if (albumId > 0L) {
                                ContentUris.withAppendedId(albumArtBase, albumId).toString()
                            } else ""
                            list += Track(
                                id = "local:$mediaId",
                                title = title,
                                artist = artist,
                                url = contentUri.toString(),
                                art = artUri,
                                duration = duration,
                                album = album,
                                folder = folder
                            )
                        }
                    }
                }
                list
            }
            tracks.value = result
            result
        } finally {
            scanning.value = false
        }
    }

    suspend fun trackFromUri(uri: Uri): Track? = withContext(Dispatchers.IO) {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "content" && scheme != "file") return@withContext null

        var displayName = ""
        if (scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) displayName = c.getString(0).orEmpty()
                }
            }
        } else {
            displayName = uri.lastPathSegment.orEmpty()
        }

        var metaTitle = ""
        var metaArtist = ""
        var metaAlbum = ""
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            metaTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            metaArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
            metaAlbum = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim()
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }
        runCatching { retriever.release() }

        val cleanName = displayName.substringBeforeLast('.').trim()
        val title = metaTitle.ifBlank { cleanName }.ifBlank { "Audio Track" }
        val artist = metaArtist.ifBlank { "Unknown Artist" }
        val idHash = uri.toString().hashCode().toUInt().toString(16)
        Track(
            id = "local:ext_$idHash",
            title = title,
            artist = artist,
            url = uri.toString(),
            duration = durationMs.coerceAtLeast(0L),
            album = metaAlbum,
            folder = ""
        )
    }

    private fun extractFolderName(rawPath: String): String {
        val normalized = rawPath.trim().replace('\\', '/').trimEnd('/')
        if (normalized.isEmpty()) return ""
        val parent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            normalized
        } else {
            File(normalized).parent?.replace('\\', '/').orEmpty()
        }
        return parent.substringAfterLast('/').trim()
    }
}
