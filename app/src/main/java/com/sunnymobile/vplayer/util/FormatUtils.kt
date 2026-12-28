package com.sunnymobile.vplayer.util

import java.util.Locale

/**
 * Format extensions and display helpers for all video, audio, and subtitle formats.
 */
object FormatUtils {

    val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "f4v", "webm", "3gp", "3g2",
        "ts", "m2ts", "mts", "vob", "mpg", "mpeg", "mpe", "ogv", "rmvb", "rm",
        "asf", "m4v", "divx", "xvid", "dat", "dv", "nsv", "mxf", "trp", "tp"
    )

    val AUDIO_EXTENSIONS = setOf(
        "mp3", "flac", "wav", "aac", "m4a", "ogg", "oga", "opus", "wma", "ape",
        "alac", "amr", "aiff", "aif", "ac3", "eac3", "dts", "thd", "wv", "mka",
        "mid", "midi", "mpc", "spx", "caf", "au", "ra", "mp2", "mp1", "tta"
    )

    val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi")

    fun extractExtension(nameOrPath: String): String {
        val clean = nameOrPath.substringBefore('?').substringBefore('#')
        val dot = clean.lastIndexOf('.')
        return if (dot != -1 && dot < clean.length - 1) {
            clean.substring(dot + 1).lowercase(Locale.ROOT)
        } else ""
    }

    fun isVideoFileName(name: String): Boolean = extractExtension(name) in VIDEO_EXTENSIONS

    fun isAudioFileName(name: String): Boolean = extractExtension(name) in AUDIO_EXTENSIONS

    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "00:00"
        val totalSec = durationMs / 1000L
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            else -> String.format(Locale.US, "%.0f KB", kb)
        }
    }
}
