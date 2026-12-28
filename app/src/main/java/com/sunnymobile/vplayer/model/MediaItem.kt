package com.sunnymobile.vplayer.model

import android.net.Uri
import android.os.Parcel
import android.os.Parcelable

/**
 * Represents a video, audio, or network stream item across all Android versions.
 */
data class MediaItem(
    val id: Long,
    val title: String,
    val uriString: String,
    val path: String = "",
    val folderName: String = "Internal Storage",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val artist: String = "",
    val album: String = "",
    val mimeType: String = "",
    val isAudio: Boolean = false
) : Parcelable {

    val uri: Uri get() = Uri.parse(uriString)

    val extension: String
        get() {
            val source = path.ifBlank { title.ifBlank { uriString } }
            val clean = source.substringBefore('?').substringBefore('#')
            val dot = clean.lastIndexOf('.')
            return if (dot != -1 && dot < clean.length - 1) {
                clean.substring(dot + 1).uppercase().take(6)
            } else if (uriString.startsWith("http", ignoreCase = true) ||
                uriString.startsWith("rtsp", ignoreCase = true) ||
                uriString.startsWith("rtmp", ignoreCase = true)
            ) {
                "STREAM"
            } else {
                if (isAudio) "AUDIO" else "VIDEO"
            }
        }

    val resolutionLabel: String
        get() = when {
            width >= 3800 || height >= 2100 -> "4K"
            width >= 1900 || height >= 1000 -> "1080p"
            width >= 1200 || height >= 700 -> "720p"
            width >= 800 || height >= 480 -> "480p"
            width > 0 && height > 0 -> "${width}×${height}"
            else -> ""
        }

    val likelyMultiAudio: Boolean
        get() {
            val ext = extension.lowercase()
            return !isAudio && (ext in setOf("mkv", "m2ts", "mts", "ts", "vob", "divx", "avi", "ogv") ||
                title.contains("dual", ignoreCase = true) ||
                title.contains("multi", ignoreCase = true) ||
                title.contains("hindi", ignoreCase = true) && title.contains("eng", ignoreCase = true))
        }

    constructor(parcel: Parcel) : this(
        parcel.readLong(),
        parcel.readString().orEmpty(),
        parcel.readString().orEmpty(),
        parcel.readString().orEmpty(),
        parcel.readString().orEmpty(),
        parcel.readLong(),
        parcel.readLong(),
        parcel.readLong(),
        parcel.readInt(),
        parcel.readInt(),
        parcel.readString().orEmpty(),
        parcel.readString().orEmpty(),
        parcel.readString().orEmpty(),
        parcel.readByte().toInt() != 0
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeLong(id)
        parcel.writeString(title)
        parcel.writeString(uriString)
        parcel.writeString(path)
        parcel.writeString(folderName)
        parcel.writeLong(durationMs)
        parcel.writeLong(sizeBytes)
        parcel.writeLong(dateModifiedSec)
        parcel.writeInt(width)
        parcel.writeInt(height)
        parcel.writeString(artist)
        parcel.writeString(album)
        parcel.writeString(mimeType)
        parcel.writeByte(if (isAudio) 1 else 0)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<MediaItem> {
        override fun createFromParcel(parcel: Parcel): MediaItem = MediaItem(parcel)
        override fun newArray(size: Int): Array<MediaItem?> = arrayOfNulls(size)
    }
}

/**
 * Folder grouping model for browsing videos by directory.
 */
data class FolderItem(
    val name: String,
    val count: Int,
    val videos: List<MediaItem>
)
