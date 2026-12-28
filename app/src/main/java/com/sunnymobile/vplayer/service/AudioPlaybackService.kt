package com.sunnymobile.vplayer.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.sunnymobile.vplayer.R
import com.sunnymobile.vplayer.VplayerApp
import com.sunnymobile.vplayer.data.PlaybackPreferences
import com.sunnymobile.vplayer.model.MediaItem
import com.sunnymobile.vplayer.ui.PlayerActivity
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer

/**
 * Foreground background audio service using LibVLC + MediaSessionCompat.
 * Works across Android 5.0 (API 21) through Android 16 (API 36), providing lock-screen
 * controls and a fallback when PiP is unavailable on Android 5.0 - 7.1.
 */
class AudioPlaybackService : Service() {

    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSessionCompat? = null
    private var activePfd: ParcelFileDescriptor? = null
    private var pendingSeekMs: Long = 0L
    private lateinit var prefs: PlaybackPreferences

    override fun onCreate() {
        super.onCreate()
        prefs = PlaybackPreferences(this)
        isServiceActive = true

        mediaSession = MediaSessionCompat(this, "VplayerSunnySession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    mediaPlayer?.play()
                }
                override fun onPause() {
                    mediaPlayer?.pause()
                }
                override fun onStop() {
                    stopPlaybackAndSelf()
                }
            })
            isActive = true
        }

        val options = arrayListOf(
            "--aout=opensles",
            "--no-video",
            "--file-caching=1000",
            "--network-caching=2000"
        )
        val vlc = LibVLC(this, options)
        val mp = MediaPlayer(vlc)
        mp.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    isPlaying = true
                    if (pendingSeekMs > 3000L) {
                        val target = pendingSeekMs
                        pendingSeekMs = 0L
                        mp.setTime(target)
                    }
                    mp.setVolume(prefs.volumeBoostPct)
                    updatePlaybackState(PlaybackStateCompat.STATE_PLAYING)
                    updateNotification()
                    stateListener?.invoke()
                }
                MediaPlayer.Event.Paused -> {
                    isPlaying = false
                    saveCurrentPos()
                    updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
                    updateNotification()
                    stateListener?.invoke()
                }
                MediaPlayer.Event.EndReached,
                MediaPlayer.Event.Stopped -> {
                    isPlaying = false
                    stopPlaybackAndSelf()
                }
            }
        }
        libVlc = vlc
        mediaPlayer = mp
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val item: MediaItem? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_ITEM, MediaItem::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_ITEM)
                }
                val startPos = intent.getLongExtra(EXTRA_START_POS, 0L)
                if (item != null) {
                    currentItem = item
                    startMedia(item, startPos)
                }
            }
            ACTION_TOGGLE -> {
                val mp = mediaPlayer
                if (mp != null) {
                    if (mp.isPlaying) mp.pause() else mp.play()
                }
            }
            ACTION_PLAY -> mediaPlayer?.play()
            ACTION_PAUSE -> mediaPlayer?.pause()
            ACTION_STOP -> stopPlaybackAndSelf()
        }
        return START_NOT_STICKY
    }

    private fun startMedia(item: MediaItem, startPosMs: Long) {
        val vlc = libVlc ?: return
        val mp = mediaPlayer ?: return
        closeActivePfd()

        val media = try {
            val uri = item.uri
            if (uri.scheme.equals("content", ignoreCase = true)) {
                val pfd = contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    activePfd = pfd
                    Media(vlc, pfd.fileDescriptor)
                } else {
                    Media(vlc, uri)
                }
            } else {
                Media(vlc, uri)
            }
        } catch (_: Exception) {
            Media(vlc, Uri.parse(item.uriString))
        }

        media.addOption(":no-video")
        mp.media = media
        media.release()

        mediaSession?.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, item.title)
                .putString(
                    MediaMetadataCompat.METADATA_KEY_ARTIST,
                    item.artist.ifBlank { getString(R.string.app_name) }
                )
                .build()
        )

        pendingSeekMs = startPosMs
        startForeground(NOTIFICATION_ID, buildNotification())
        mp.play()
        stateListener?.invoke()
    }

    private fun buildNotification(): Notification {
        val item = currentItem
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val openIntent = Intent(this, PlayerActivity::class.java).apply {
            if (item != null) {
                putParcelableArrayListExtra(PlayerActivity.EXTRA_PLAYLIST, arrayListOf(item))
                putExtra(PlayerActivity.EXTRA_INDEX, 0)
            }
        }
        val contentPi = PendingIntent.getActivity(this, 0, openIntent, flags)

        val togglePi = PendingIntent.getService(
            this, 1, Intent(this, AudioPlaybackService::class.java).setAction(ACTION_TOGGLE), flags
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, AudioPlaybackService::class.java).setAction(ACTION_STOP), flags
        )

        return NotificationCompat.Builder(this, VplayerApp.CHANNEL_PLAYBACK)
            .setSmallIcon(R.drawable.ic_audio)
            .setContentTitle(item?.title ?: getString(R.string.app_short_name))
            .setContentText(item?.artist?.ifBlank { getString(R.string.app_name) } ?: getString(R.string.app_name))
            .setContentIntent(contentPi)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (isPlaying) R.string.action_pause else R.string.action_play),
                togglePi
            )
            .addAction(R.drawable.ic_close, getString(R.string.action_stop), stopPi)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
            .build()
    }

    private fun updateNotification() {
        if (!isServiceActive) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun updatePlaybackState(state: Int) {
        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(state, mediaPlayer?.time ?: 0L, 1.0f)
                .build()
        )
    }

    private fun saveCurrentPos() {
        val item = currentItem ?: return
        val mp = mediaPlayer ?: return
        prefs.savePosition(item.uriString, mp.time, mp.length)
    }

    private fun stopPlaybackAndSelf() {
        saveCurrentPos()
        isPlaying = false
        isServiceActive = false
        currentItem = null
        stateListener?.invoke()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun closeActivePfd() {
        try {
            activePfd?.close()
        } catch (_: Exception) {
        }
        activePfd = null
    }

    override fun onDestroy() {
        isServiceActive = false
        isPlaying = false
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
        libVlc?.release()
        libVlc = null
        mediaSession?.release()
        mediaSession = null
        closeActivePfd()
        stateListener?.invoke()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIFICATION_ID = 7701

        const val ACTION_START = "com.sunnymobile.vplayer.ACTION_START_AUDIO"
        const val ACTION_TOGGLE = "com.sunnymobile.vplayer.ACTION_TOGGLE_AUDIO"
        const val ACTION_PLAY = "com.sunnymobile.vplayer.ACTION_PLAY_AUDIO"
        const val ACTION_PAUSE = "com.sunnymobile.vplayer.ACTION_PAUSE_AUDIO"
        const val ACTION_STOP = "com.sunnymobile.vplayer.ACTION_STOP_AUDIO"

        private const val EXTRA_ITEM = "extra_audio_item"
        private const val EXTRA_START_POS = "extra_start_pos"

        @Volatile
        var isServiceActive: Boolean = false

        @Volatile
        var isPlaying: Boolean = false

        @Volatile
        var currentItem: MediaItem? = null

        var stateListener: (() -> Unit)? = null

        fun startPlayback(context: Context, item: MediaItem, startPosMs: Long = 0L) {
            val intent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ITEM, item)
                putExtra(EXTRA_START_POS, startPosMs)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, AudioPlaybackService::class.java).setAction(action)
            context.startService(intent)
        }
    }
}
