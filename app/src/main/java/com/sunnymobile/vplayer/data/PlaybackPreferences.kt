package com.sunnymobile.vplayer.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent preferences & per-media resume positions for Vplayer by sunny mobile.
 */
class PlaybackPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var decoderMode: Int
        get() = prefs.getInt(KEY_DECODER_MODE, DECODER_HW_AUTO)
        set(value) = prefs.edit().putInt(KEY_DECODER_MODE, value).apply()

    var autoPipEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PIP, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PIP, value).apply()

    var resumePlaybackEnabled: Boolean
        get() = prefs.getBoolean(KEY_RESUME, true)
        set(value) = prefs.edit().putBoolean(KEY_RESUME, value).apply()

    var backgroundAudioFallback: Boolean
        get() = prefs.getBoolean(KEY_BG_AUDIO_FALLBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_BG_AUDIO_FALLBACK, value).apply()

    var seekIntervalSec: Int
        get() = prefs.getInt(KEY_SEEK_INTERVAL, 10)
        set(value) = prefs.edit().putInt(KEY_SEEK_INTERVAL, value).apply()

    var sortOrder: Int
        get() = prefs.getInt(KEY_SORT_ORDER, SORT_DATE_DESC)
        set(value) = prefs.edit().putInt(KEY_SORT_ORDER, value).apply()

    var volumeBoostPct: Int
        get() = prefs.getInt(KEY_VOLUME_BOOST, 100).coerceIn(100, 200)
        set(value) = prefs.edit().putInt(KEY_VOLUME_BOOST, value.coerceIn(100, 200)).apply()

    fun savePosition(uriString: String, positionMs: Long, durationMs: Long) {
        if (!resumePlaybackEnabled || uriString.isBlank() || durationMs <= 0L) return
        // Reset if user watched >= 96% of the file
        val key = KEY_POS_PREFIX + uriString.hashCode()
        if (positionMs >= (durationMs * 0.96).toLong()) {
            prefs.edit().remove(key).apply()
        } else if (positionMs > 3000L) {
            prefs.edit().putLong(key, positionMs).apply()
        }
    }

    fun getPosition(uriString: String): Long {
        if (!resumePlaybackEnabled || uriString.isBlank()) return 0L
        return prefs.getLong(KEY_POS_PREFIX + uriString.hashCode(), 0L)
    }

    fun clearHistory() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(KEY_POS_PREFIX) }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun decoderLabel(): String = when (decoderMode) {
        DECODER_HW_FULL -> "Full Hardware (HW+)"
        DECODER_SOFTWARE -> "Software (SW - All Codecs)"
        else -> "Hardware Auto (Recommended)"
    }

    companion object {
        private const val PREFS_NAME = "vplayer_sunny_prefs"
        private const val KEY_DECODER_MODE = "decoder_mode"
        private const val KEY_AUTO_PIP = "auto_pip"
        private const val KEY_RESUME = "resume_playback"
        private const val KEY_BG_AUDIO_FALLBACK = "bg_audio_fallback"
        private const val KEY_SEEK_INTERVAL = "seek_interval_sec"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_VOLUME_BOOST = "volume_boost_pct"
        private const val KEY_POS_PREFIX = "pos_"

        const val DECODER_HW_AUTO = 0
        const val DECODER_HW_FULL = 1
        const val DECODER_SOFTWARE = 2

        const val SORT_DATE_DESC = 0
        const val SORT_NAME_ASC = 1
        const val SORT_SIZE_DESC = 2
        const val SORT_DURATION_DESC = 3
    }
}
