package com.sunnymobile.vplayer.data

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore
import com.sunnymobile.vplayer.model.FolderItem
import com.sunnymobile.vplayer.model.MediaItem
import com.sunnymobile.vplayer.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Scans MediaStore Video, Audio, and Files tables across Android 5.0 - 16
 * so both standard formats (MP4/MP3) and rare containers (MKV/AVI/FLV/RMVB/FLAC/APE/WMA/AC3/DTS)
 * are discovered automatically.
 */
object MediaScanner {

    suspend fun scanVideos(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<String, MediaItem>()

        // 1. Standard MediaStore.Video query
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.TITLE,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME
        )

        safeQuery(context, collection, projection, "${MediaStore.Video.Media.DATE_MODIFIED} DESC") { cursor ->
            val idIdx = cursor.getColumnIndex(MediaStore.Video.Media._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
            val titleIdx = cursor.getColumnIndex(MediaStore.Video.Media.TITLE)
            val dataIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATA)
            val durIdx = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Video.Media.SIZE)
            val dateIdx = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
            val wIdx = cursor.getColumnIndex(MediaStore.Video.Media.WIDTH)
            val hIdx = cursor.getColumnIndex(MediaStore.Video.Media.HEIGHT)
            val mimeIdx = cursor.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
            val bucketIdx = cursor.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)

            while (cursor.moveToNext()) {
                val id = cursor.getLongSafe(idIdx)
                val path = cursor.getStringSafe(dataIdx)
                val name = cursor.getStringSafe(nameIdx).ifBlank { cursor.getStringSafe(titleIdx) }
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val folder = cursor.getStringSafe(bucketIdx)
                    .ifBlank { extractFolder(path) }
                val dedupeKey = path.ifBlank { uri }

                result[dedupeKey] = MediaItem(
                    id = id,
                    title = name.ifBlank { "Video #$id" },
                    uriString = uri,
                    path = path,
                    folderName = folder,
                    durationMs = cursor.getLongSafe(durIdx),
                    sizeBytes = cursor.getLongSafe(sizeIdx),
                    dateModifiedSec = cursor.getLongSafe(dateIdx),
                    width = cursor.getIntSafe(wIdx),
                    height = cursor.getIntSafe(hIdx),
                    mimeType = cursor.getStringSafe(mimeIdx).ifBlank { "video/*" },
                    isAudio = false
                )
            }
        }

        // 2. Supplement with MediaStore.Files for containers MediaStore.Video may skip (.rmvb, .flv, .vob, etc.)
        scanExtraFiles(context, wantAudio = false, existing = result)

        result.values.toList()
    }

    suspend fun scanAudio(context: Context): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = LinkedHashMap<String, MediaItem>()

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.MIME_TYPE
        )

        safeQuery(context, collection, projection, "${MediaStore.Audio.Media.DATE_MODIFIED} DESC") { cursor ->
            val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
            val durIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val dateIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val mimeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)

            while (cursor.moveToNext()) {
                val id = cursor.getLongSafe(idIdx)
                val path = cursor.getStringSafe(dataIdx)
                val name = cursor.getStringSafe(nameIdx).ifBlank { cursor.getStringSafe(titleIdx) }
                val size = cursor.getLongSafe(sizeIdx)
                if (size < 10_000L && cursor.getLongSafe(durIdx) < 2_000L) continue

                val uri = ContentUris.withAppendedId(collection, id).toString()
                val artistRaw = cursor.getStringSafe(artistIdx)
                val artist = if (artistRaw == "<unknown>") "" else artistRaw
                val albumRaw = cursor.getStringSafe(albumIdx)
                val album = if (albumRaw == "<unknown>") "" else albumRaw
                val dedupeKey = path.ifBlank { uri }

                result[dedupeKey] = MediaItem(
                    id = id,
                    title = name.ifBlank { "Audio #$id" },
                    uriString = uri,
                    path = path,
                    folderName = extractFolder(path),
                    durationMs = cursor.getLongSafe(durIdx),
                    sizeBytes = size,
                    dateModifiedSec = cursor.getLongSafe(dateIdx),
                    artist = artist,
                    album = album,
                    mimeType = cursor.getStringSafe(mimeIdx).ifBlank { "audio/*" },
                    isAudio = true
                )
            }
        }

        // Supplement with MediaStore.Files for .ape, .wma, .ac3, .dts, .wv, .mka, .opus, etc.
        scanExtraFiles(context, wantAudio = true, existing = result)

        result.values.toList()
    }

    private fun scanExtraFiles(
        context: Context,
        wantAudio: Boolean,
        existing: MutableMap<String, MediaItem>
    ) {
        val filesUri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE
        )
        safeQuery(context, filesUri, projection, "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC") { cursor ->
            val idIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
            val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val dataIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
            val sizeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
            val dateIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val mimeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)

            while (cursor.moveToNext()) {
                val path = cursor.getStringSafe(dataIdx)
                val name = cursor.getStringSafe(nameIdx).ifBlank {
                    if (path.isNotBlank()) File(path).name else ""
                }
                if (name.isBlank()) continue
                val matched = if (wantAudio) FormatUtils.isAudioFileName(name) else FormatUtils.isVideoFileName(name)
                if (!matched) continue

                val id = cursor.getLongSafe(idIdx)
                val uri = ContentUris.withAppendedId(filesUri, id).toString()
                val dedupeKey = path.ifBlank { uri }
                if (existing.containsKey(dedupeKey)) continue

                existing[dedupeKey] = MediaItem(
                    id = id,
                    title = name,
                    uriString = uri,
                    path = path,
                    folderName = extractFolder(path),
                    sizeBytes = cursor.getLongSafe(sizeIdx),
                    dateModifiedSec = cursor.getLongSafe(dateIdx),
                    mimeType = cursor.getStringSafe(mimeIdx).ifBlank { if (wantAudio) "audio/*" else "video/*" },
                    isAudio = wantAudio
                )
            }
        }
    }

    fun groupByFolder(videos: List<MediaItem>): List<FolderItem> {
        return videos.groupBy { it.folderName.ifBlank { "Internal Storage" } }
            .entries
            .map { (name, items) -> FolderItem(name, items.size, items) }
            .sortedBy { it.name.lowercase() }
    }

    fun sortItems(items: List<MediaItem>, sortOrder: Int): List<MediaItem> = when (sortOrder) {
        PlaybackPreferences.SORT_NAME_ASC -> items.sortedBy { it.title.lowercase() }
        PlaybackPreferences.SORT_SIZE_DESC -> items.sortedByDescending { it.sizeBytes }
        PlaybackPreferences.SORT_DURATION_DESC -> items.sortedByDescending { it.durationMs }
        else -> items.sortedByDescending { it.dateModifiedSec }
    }

    private fun extractFolder(path: String): String {
        if (path.isBlank()) return "Internal Storage"
        val parent = File(path).parentFile
        return parent?.name?.takeIf { it.isNotBlank() } ?: "Internal Storage"
    }

    private fun safeQuery(
        context: Context,
        uri: android.net.Uri,
        projection: Array<String>,
        sortOrder: String,
        block: (Cursor) -> Unit
    ) {
        try {
            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use(block)
        } catch (_: SecurityException) {
            // Permission not granted yet
        } catch (_: Exception) {
            // Guard against vendor MediaStore quirks on older Android versions
        }
    }

    private fun Cursor.getLongSafe(idx: Int): Long =
        if (idx >= 0 && !isNull(idx)) getLong(idx) else 0L

    private fun Cursor.getIntSafe(idx: Int): Int =
        if (idx >= 0 && !isNull(idx)) getInt(idx) else 0

    private fun Cursor.getStringSafe(idx: Int): String =
        if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
}
