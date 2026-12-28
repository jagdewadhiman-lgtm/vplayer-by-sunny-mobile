package com.sunnymobile.vplayer.ui

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sunnymobile.vplayer.R
import com.sunnymobile.vplayer.data.PlaybackPreferences
import com.sunnymobile.vplayer.databinding.ActivityPlayerBinding
import com.sunnymobile.vplayer.databinding.DialogDelayBinding
import com.sunnymobile.vplayer.model.MediaItem
import com.sunnymobile.vplayer.service.AudioPlaybackService
import com.sunnymobile.vplayer.util.FormatUtils
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import kotlin.math.abs

/**
 * Universal Video & Audio Player for Vplayer by sunny mobile.
 *
 * Powered by LibVLC for virtually ALL video and audio formats (MP4, MKV, AVI, MOV, WMV,
 * FLV, WebM, 3GP, TS, M2TS, VOB, RMVB, MP3, FLAC, WAV, AAC, M4A, OGG, OPUS, WMA, APE,
 * ALAC, AC3, EAC3, DTS, TrueHD, streams, etc.).
 *
 * Features:
 * - Multi-Audio Track switching & Audio Delay sync
 * - Embedded & External Subtitle loading (.srt, .ass, .ssa, .vtt, .sub)
 * - Picture-in-Picture (PiP) mode with live Rewind / Play-Pause / Forward RemoteActions (API 26+)
 * - Auto-PiP on Home press (API 26+ & setAutoEnterEnabled API 31+)
 * - Background Audio handoff for Android 5.0 - 7.1 & audio-only listening
 * - Swipe Gestures (Brightness, Volume, Seek) + Double-Tap Seek
 * - Speed Control (0.25x - 3.0x), Aspect Ratio cycler, Screen Lock, Rotation, Equalizer, Sleep Timer
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var prefs: PlaybackPreferences
    private lateinit var audioManager: AudioManager

    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var activePfd: ParcelFileDescriptor? = null

    private var playlist: List<MediaItem> = emptyList()
    private var currentIndex: Int = 0
    private val currentItem: MediaItem? get() = playlist.getOrNull(currentIndex)

    private var controlsVisible = true
    private var isLocked = false
    private var isSeekingFromBar = false
    private var isAudioOnlyMode = false
    private var handedOffToService = false
    private var hasPendingResume = false
    private var pendingResumePosMs = 0L
    private var currentDecoderMode = PlaybackPreferences.DECODER_HW_AUTO
    private var repeatMode = REPEAT_OFF
    private var scaleIndex = 0
    private var videoWidth = 16
    private var videoHeight = 9
    private var equalizerPresetIndex = -1
    private var volumeBoostPct = 100 // 100% normal -> up to 200% LibVLC software boost
    private var sleepTimer: CountDownTimer? = null
    private var lastTimeMs = 0L
    private var lastLengthMs = 0L

    private var audioFocusRequest: AudioFocusRequest? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideControlsRunnable = Runnable { if (!isLocked) setControlsVisible(false) }
    private val hideOsdRunnable = Runnable { binding.gestureOsd.visibility = View.GONE }

    // External subtitle picker (.srt, .ass, .ssa, .vtt, .sub)
    private val subtitlePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val added = mediaPlayer?.addSlave(IMedia.Slave.Type.Subtitle, uri, true) == true
            if (added) {
                Toast.makeText(this, R.string.subtitle_loaded, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Could not load subtitle file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Receives PiP RemoteAction button taps (Play/Pause, Rewind, Forward)
    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val mp = mediaPlayer ?: return
            when (intent?.action) {
                ACTION_PIP_PLAY_PAUSE -> {
                    if (mp.isPlaying) mp.pause() else mp.play()
                    updatePlayPauseIcon()
                    updatePipParams()
                }
                ACTION_PIP_REWIND -> seekBy(-prefs.seekIntervalSec * 1000L)
                ACTION_PIP_FORWARD -> seekBy(prefs.seekIntervalSec * 1000L)
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focus ->
        val mp = mediaPlayer ?: return@OnAudioFocusChangeListener
        when (focus) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (mp.isPlaying) mp.pause()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Keep paused unless user resumes; avoids surprise blast after calls
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PlaybackPreferences(this)
        currentDecoderMode = prefs.decoderMode
        volumeBoostPct = prefs.volumeBoostPct
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        parseIntentData(intent)
        if (playlist.isEmpty()) {
            Toast.makeText(this, R.string.playback_error, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        registerPipReceiver()
        initVlcEngine()
        setupControls()
        updateBoostChip()
        setupGestures()
        playCurrentItem()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        saveCurrentPosition()
        parseIntentData(intent)
        if (playlist.isNotEmpty()) {
            playCurrentItem()
        }
    }

    private fun parseIntentData(intent: Intent?) {
        if (intent == null) return

        // From MainActivity playlist launch
        val list: ArrayList<MediaItem>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(EXTRA_PLAYLIST, MediaItem::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra(EXTRA_PLAYLIST)
        }

        if (!list.isNullOrEmpty()) {
            playlist = list
            currentIndex = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, list.lastIndex)
            return
        }

        // From external app / file manager ("Open with Vplayer by sunny mobile")
        val dataUri = intent.data
        if (dataUri != null) {
            val title = resolveDisplayName(dataUri)
            val mime = intent.type.orEmpty().ifBlank { contentResolver.getType(dataUri).orEmpty() }
            val isAudio = mime.startsWith("audio/") || FormatUtils.isAudioFileName(title)
            playlist = listOf(
                MediaItem(
                    id = dataUri.hashCode().toLong(),
                    title = title,
                    uriString = dataUri.toString(),
                    mimeType = mime,
                    isAudio = isAudio
                )
            )
            currentIndex = 0
        }
    }

    private fun initVlcEngine() {
        val options = arrayListOf(
            "--no-drop-late-frames",
            "--no-skip-frames",
            "--avcodec-fast",
            "--file-caching=1000",
            "--network-caching=2000",
            "--live-caching=2000",
            "--aout=opensles",
            "--android-display-chroma=RV32",
            "-vvv"
        )
        val vlc = LibVLC(this, options)
        val mp = MediaPlayer(vlc)
        mp.attachViews(binding.vlcVideoLayout, null, true, false)

        mp.setEventListener { event ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (event.type) {
                    MediaPlayer.Event.Opening,
                    MediaPlayer.Event.Buffering -> {
                        val showLoader = event.type == MediaPlayer.Event.Opening || event.buffering < 99f
                        binding.progressBuffering.visibility = if (showLoader) View.VISIBLE else View.GONE
                    }
                    MediaPlayer.Event.Playing -> {
                        binding.progressBuffering.visibility = View.GONE
                        updatePlayPauseIcon()
                        if (hasPendingResume && pendingResumePosMs > 3000L) {
                            hasPendingResume = false
                            mp.setTime(pendingResumePosMs)
                        }
                        mp.setVolume(volumeBoostPct)
                        refreshTrackBadges()
                        updatePipParams()
                        scheduleHideControls()
                    }
                    MediaPlayer.Event.Paused -> {
                        updatePlayPauseIcon()
                        updatePipParams()
                    }
                    MediaPlayer.Event.TimeChanged -> {
                        lastTimeMs = event.timeChanged
                        if (!isSeekingFromBar && lastLengthMs > 0L) {
                            val pct = ((lastTimeMs * 1000L) / lastLengthMs).toInt().coerceIn(0, 1000)
                            binding.seekBar.progress = pct
                            binding.tvCurrentTime.text = FormatUtils.formatDuration(lastTimeMs)
                        }
                    }
                    MediaPlayer.Event.LengthChanged -> {
                        lastLengthMs = event.lengthChanged
                        binding.tvTotalTime.text = FormatUtils.formatDuration(lastLengthMs)
                    }
                    MediaPlayer.Event.Vout -> {
                        val vt = mp.currentVideoTrack
                        if (vt != null && vt.width > 0 && vt.height > 0) {
                            videoWidth = vt.width
                            videoHeight = vt.height
                            updatePipParams()
                        }
                        refreshTrackBadges()
                    }
                    MediaPlayer.Event.ESAdded,
                    MediaPlayer.Event.ESSelected,
                    MediaPlayer.Event.ESDeleted -> {
                        refreshTrackBadges()
                    }
                    MediaPlayer.Event.EncounteredError -> {
                        binding.progressBuffering.visibility = View.GONE
                        // Automatically fallback to Software decoder once if HW fails
                        if (currentDecoderMode != PlaybackPreferences.DECODER_SOFTWARE) {
                            currentDecoderMode = PlaybackPreferences.DECODER_SOFTWARE
                            updateDecoderBadge()
                            Toast.makeText(
                                this,
                                "Switching to Software Decoder for this format…",
                                Toast.LENGTH_SHORT
                            ).show()
                            playCurrentItem(preservePosition = true)
                        } else {
                            Toast.makeText(this, R.string.playback_error, Toast.LENGTH_LONG).show()
                        }
                    }
                    MediaPlayer.Event.EndReached -> {
                        handleEndReached()
                    }
                }
            }
        }

        libVlc = vlc
        mediaPlayer = mp
        updateDecoderBadge()
    }

    private fun playCurrentItem(preservePosition: Boolean = false) {
        val item = currentItem ?: return
        val mp = mediaPlayer ?: return
        val vlc = libVlc ?: return

        closeActivePfd()
        requestAudioFocus()

        isAudioOnlyMode = item.isAudio
        binding.tvPlayerTitle.text = item.title
        binding.tvPlayerTitle.isSelected = true
        binding.progressBuffering.visibility = View.VISIBLE

        // Audio-only UI mode
        binding.audioBackdrop.visibility = if (isAudioOnlyMode) View.VISIBLE else View.GONE
        binding.vlcVideoLayout.visibility = if (isAudioOnlyMode) View.INVISIBLE else View.VISIBLE
        if (isAudioOnlyMode) {
            binding.tvAudioTitle.text = item.title
            binding.tvAudioArtist.text = listOf(item.artist, item.album)
                .filter { it.isNotBlank() }
                .joinToString(" • ")
                .ifBlank { getString(R.string.app_name) }
            binding.tvAudioFormatInfo.text = item.extension
        }

        binding.btnPrev.alpha = if (currentIndex > 0 || repeatMode == REPEAT_ALL) 1f else 0.4f
        binding.btnNext.alpha = if (currentIndex < playlist.lastIndex || repeatMode == REPEAT_ALL) 1f else 0.4f

        val media = createVlcMedia(vlc, item.uri) ?: run {
            Toast.makeText(this, R.string.playback_error, Toast.LENGTH_SHORT).show()
            return
        }

        when (currentDecoderMode) {
            PlaybackPreferences.DECODER_HW_FULL -> media.setHWDecoderEnabled(true, true)
            PlaybackPreferences.DECODER_SOFTWARE -> media.setHWDecoderEnabled(false, false)
            else -> media.setHWDecoderEnabled(true, false)
        }

        pendingResumePosMs = when {
            preservePosition && lastTimeMs > 2000L -> lastTimeMs
            else -> prefs.getPosition(item.uriString)
        }
        hasPendingResume = pendingResumePosMs > 3000L
        lastTimeMs = 0L
        lastLengthMs = item.durationMs
        binding.tvTotalTime.text = FormatUtils.formatDuration(lastLengthMs)
        binding.tvCurrentTime.text = "00:00"
        binding.seekBar.max = 1000
        binding.seekBar.progress = 0

        mp.media = media
        media.release()

        if (equalizerPresetIndex >= 0) {
            mp.setEqualizer(MediaPlayer.Equalizer.createFromPreset(equalizerPresetIndex))
        }

        mp.play()
        updatePlayPauseIcon()
        updateDecoderBadge()
        updatePipParams()
        scheduleHideControls()
    }

    private fun createVlcMedia(vlc: LibVLC, uri: Uri): Media? {
        return try {
            when (uri.scheme?.lowercase()) {
                "content" -> {
                    val pfd = contentResolver.openFileDescriptor(uri, "r")
                    if (pfd != null) {
                        activePfd = pfd
                        Media(vlc, pfd.fileDescriptor)
                    } else {
                        Media(vlc, uri)
                    }
                }
                "file" -> {
                    val path = uri.path
                    if (!path.isNullOrBlank()) Media(vlc, path) else Media(vlc, uri)
                }
                else -> Media(vlc, uri)
            }
        } catch (_: Exception) {
            try {
                Media(vlc, uri)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (mp.isPlaying) mp.pause() else mp.play()
            updatePlayPauseIcon()
            scheduleHideControls()
        }

        binding.btnPrev.setOnClickListener { playPrevious() }
        binding.btnNext.setOnClickListener { playNext() }
        binding.btnRewind.setOnClickListener { seekBy(-prefs.seekIntervalSec * 1000L) }
        binding.btnForward.setOnClickListener { seekBy(prefs.seekIntervalSec * 1000L) }

        // Multi-Audio Track Picker
        binding.btnAudioTrack.setOnClickListener { showAudioTracksDialog() }
        binding.btnTracksChip.setOnClickListener { showAudioTracksDialog() }

        // Audio / Volume Boost (up to 200%)
        binding.btnBoost.setOnClickListener { showVolumeBoostDialog() }

        // Subtitles Picker
        binding.btnSubtitle.setOnClickListener { showSubtitleTracksDialog() }

        // Picture-in-Picture
        binding.btnPip.setOnClickListener { enterPipOrFallback() }

        // More Options (Decoder, Audio Delay, Subtitle Delay, Equalizer, Sleep Timer)
        binding.btnMore.setOnClickListener { showMoreOptionsDialog() }

        // Screen Lock
        binding.btnLock.setOnClickListener {
            isLocked = true
            binding.controlsOverlay.visibility = View.GONE
            binding.btnUnlock.visibility = View.VISIBLE
            Toast.makeText(this, R.string.locked_hint, Toast.LENGTH_SHORT).show()
        }
        binding.btnUnlock.setOnClickListener {
            isLocked = false
            binding.btnUnlock.visibility = View.GONE
            setControlsVisible(true)
        }

        // Playback Speed
        binding.btnSpeed.setOnClickListener { showSpeedDialog() }

        // Aspect Ratio Cycler
        binding.btnAspect.setOnClickListener { cycleAspectRatio() }

        // Repeat Mode
        binding.btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 3
            val label = when (repeatMode) {
                REPEAT_ONE -> "Repeat: Current"
                REPEAT_ALL -> "Repeat: All"
                else -> "Repeat: Off"
            }
            binding.btnRepeat.alpha = if (repeatMode == REPEAT_OFF) 0.55f else 1f
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            scheduleHideControls()
        }
        binding.btnRepeat.alpha = 0.55f

        // Orientation Rotate
        binding.btnRotate.setOnClickListener {
            val currentOrientation = resources.configuration.orientation
            requestedOrientation = if (currentOrientation == Configuration.ORIENTATION_LANDSCAPE) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            scheduleHideControls()
        }

        // Equalizer
        binding.btnEqualizer.setOnClickListener { showEqualizerDialog() }

        // Play in Background Audio Service
        binding.btnBgAudio.setOnClickListener { switchToBackgroundAudio() }

        // SeekBar
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && lastLengthMs > 0L) {
                    val target = (lastLengthMs * progress) / 1000L
                    binding.tvCurrentTime.text = FormatUtils.formatDuration(target)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeekingFromBar = true
                uiHandler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeekingFromBar = false
                val progress = seekBar?.progress ?: return
                if (lastLengthMs > 0L) {
                    val target = (lastLengthMs * progress) / 1000L
                    mediaPlayer?.setTime(target)
                    lastTimeMs = target
                }
                scheduleHideControls()
            }
        })
    }

    private fun setupGestures() {
        var gestureMode = GESTURE_NONE
        var startY = 0f
        var startX = 0f
        var startVolume = 0
        var startBrightness = 0.5f
        var startSeekMs = 0L
        var pendingSeekMs = 0L

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isLocked) {
                    binding.btnUnlock.visibility =
                        if (binding.btnUnlock.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                } else {
                    setControlsVisible(!controlsVisible)
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isLocked) return true
                val width = binding.gestureLayer.width.coerceAtLeast(1)
                val stepMs = prefs.seekIntervalSec * 1000L
                if (e.x < width * 0.42f) {
                    seekBy(-stepMs)
                    showOsd(R.drawable.ic_rewind_10, "-${prefs.seekIntervalSec}s", null)
                } else if (e.x > width * 0.58f) {
                    seekBy(stepMs)
                    showOsd(R.drawable.ic_forward_10, "+${prefs.seekIntervalSec}s", null)
                } else {
                    binding.btnPlayPause.performClick()
                }
                return true
            }
        })

        binding.gestureLayer.setOnTouchListener { view, event ->
            detector.onTouchEvent(event)
            if (isLocked) return@setOnTouchListener true

            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureMode = GESTURE_NONE
                    startX = event.x
                    startY = event.y
                    val maxDown = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val curDown = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    startVolume = if (curDown >= maxDown && volumeBoostPct > 100) {
                        volumeBoostPct
                    } else {
                        ((curDown * 100f) / maxDown).toInt()
                    }
                    startBrightness = window.attributes.screenBrightness.let {
                        if (it < 0f) 0.5f else it
                    }
                    startSeekMs = lastTimeMs
                    pendingSeekMs = lastTimeMs
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - startX
                    val dy = startY - event.y // upward positive
                    if (gestureMode == GESTURE_NONE && (abs(dx) > 28 || abs(dy) > 28)) {
                        gestureMode = when {
                            abs(dx) > abs(dy) && !isAudioOnlyMode -> GESTURE_SEEK
                            startX < w / 2f -> GESTURE_BRIGHTNESS
                            else -> GESTURE_VOLUME
                        }
                    }

                    when (gestureMode) {
                        GESTURE_BRIGHTNESS -> {
                            val delta = dy / (h * 0.8f)
                            val target = (startBrightness + delta).coerceIn(0.02f, 1.0f)
                            val attrs = window.attributes
                            attrs.screenBrightness = target
                            window.attributes = attrs
                            val pct = (target * 100).toInt()
                            showOsd(R.drawable.ic_brightness, "Brightness $pct%", pct)
                        }

                        GESTURE_VOLUME -> {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val totalPct = (startVolume + ((dy / (h * 0.75f)) * 200f).toInt()).coerceIn(0, 200)
                            if (totalPct <= 100) {
                                val target = Math.round((totalPct / 100f) * maxVol)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                                volumeBoostPct = 100
                                mediaPlayer?.setVolume(100)
                                showOsd(R.drawable.ic_audio_track, "Volume $totalPct%", totalPct)
                            } else {
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
                                volumeBoostPct = totalPct
                                prefs.volumeBoostPct = totalPct
                                mediaPlayer?.setVolume(totalPct)
                                showOsd(R.drawable.ic_audio_track, "Volume $totalPct% (Boost)", totalPct / 2)
                            }
                            updateBoostChip()
                        }

                        GESTURE_SEEK -> {
                            if (lastLengthMs > 0L) {
                                val deltaMs = ((dx / w) * 90_000f).toLong()
                                pendingSeekMs = (startSeekMs + deltaMs).coerceIn(0L, lastLengthMs)
                                val sign = if (deltaMs >= 0) "+" else "-"
                                val deltaStr = "$sign${FormatUtils.formatDuration(abs(deltaMs))}"
                                showOsd(
                                    if (deltaMs >= 0) R.drawable.ic_forward_10 else R.drawable.ic_rewind_10,
                                    "${FormatUtils.formatDuration(pendingSeekMs)} ($deltaStr)",
                                    null
                                )
                            }
                        }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (gestureMode == GESTURE_SEEK && lastLengthMs > 0L) {
                        mediaPlayer?.setTime(pendingSeekMs)
                        lastTimeMs = pendingSeekMs
                    }
                    gestureMode = GESTURE_NONE
                }
            }
            true
        }
    }

    private fun refreshTrackBadges() {
        val mp = mediaPlayer ?: return
        val audioTracks = mp.audioTracks?.filter { it.id != -1 }.orEmpty()
        val count = audioTracks.size
        if (count > 1) {
            binding.tvMultiAudioBadge.visibility = View.VISIBLE
            binding.tvMultiAudioBadge.text = "$count Audio Tracks"
            binding.btnTracksChip.text = "Audio ($count)"
        } else {
            binding.tvMultiAudioBadge.visibility = View.GONE
            binding.btnTracksChip.text = "Audio"
        }
    }

    private fun showAudioTracksDialog() {
        val mp = mediaPlayer ?: return
        val rawTracks = mp.audioTracks
        if (rawTracks.isNullOrEmpty()) {
            Toast.makeText(this, R.string.no_audio_tracks, Toast.LENGTH_SHORT).show()
            return
        }

        val labels = rawTracks.map { t ->
            if (t.id == -1) getString(R.string.disable_track)
            else t.name?.takeIf { it.isNotBlank() } ?: "Audio Track #${t.id}"
        }.toTypedArray()

        val currentTrackId = mp.audioTrack
        val selectedIndex = rawTracks.indexOfFirst { it.id == currentTrackId }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.select_audio_track)
            .setSingleChoiceItems(labels, selectedIndex) { dialog, which ->
                val chosen = rawTracks[which]
                mp.setAudioTrack(chosen.id)
                Toast.makeText(
                    this,
                    getString(R.string.track_switched, labels[which]),
                    Toast.LENGTH_SHORT
                ).show()
                refreshTrackBadges()
                dialog.dismiss()
            }
            .setNeutralButton(R.string.audio_delay_title) { _, _ ->
                showDelayDialog(isAudio = true)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSubtitleTracksDialog() {
        val mp = mediaPlayer ?: return
        val rawTracks = mp.spuTracks.orEmpty()
        val labels = rawTracks.map { t ->
            if (t.id == -1) getString(R.string.disable_track)
            else t.name?.takeIf { it.isNotBlank() } ?: "Subtitle #${t.id}"
        }.toTypedArray()

        val currentSpu = mp.spuTrack
        val selected = rawTracks.indexOfFirst { it.id == currentSpu }.coerceAtLeast(0)

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.select_subtitle_track)
            .setNeutralButton(R.string.load_external_subtitle) { _, _ ->
                try {
                    subtitlePicker.launch(arrayOf("*/*"))
                } catch (_: Exception) {
                    Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
                }
            }
            .setPositiveButton(R.string.subtitle_delay_title) { _, _ ->
                showDelayDialog(isAudio = false)
            }
            .setNegativeButton("Close", null)

        if (rawTracks.isNotEmpty()) {
            builder.setSingleChoiceItems(labels, selected) { dialog, which ->
                val chosen = rawTracks[which]
                mp.setSpuTrack(chosen.id)
                Toast.makeText(
                    this,
                    getString(R.string.subtitle_switched, labels[which]),
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
        } else {
            builder.setMessage(R.string.no_subtitle_tracks)
        }
        builder.show()
    }

    private fun showDelayDialog(isAudio: Boolean) {
        val mp = mediaPlayer ?: return
        val b = DialogDelayBinding.inflate(layoutInflater)
        val currentMs = ((if (isAudio) mp.audioDelay else mp.spuDelay) / 1000L).toInt()
            .coerceIn(-5000, 5000)
        b.seekDelay.progress = currentMs + 5000
        b.tvDelayValue.text = "$currentMs ms"

        b.seekDelay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = progress - 5000
                b.tvDelayValue.text = "$ms ms"
                val us = ms * 1000L
                if (isAudio) mp.setAudioDelay(us) else mp.setSpuDelay(us)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        MaterialAlertDialogBuilder(this)
            .setTitle(if (isAudio) R.string.audio_delay_title else R.string.subtitle_delay_title)
            .setView(b.root)
            .setNeutralButton("Reset 0 ms") { _, _ ->
                if (isAudio) mp.setAudioDelay(0L) else mp.setSpuDelay(0L)
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showSpeedDialog() {
        val mp = mediaPlayer ?: return
        val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        val labels = speeds.map { "${it}x" }.toTypedArray()
        val current = mp.rate
        val selected = speeds.indexOfFirst { abs(it - current) < 0.05f }.coerceAtLeast(3)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_speed_title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                mp.rate = speeds[which]
                binding.btnSpeed.text = labels[which]
                dialog.dismiss()
            }
            .show()
    }

    private fun cycleAspectRatio() {
        val mp = mediaPlayer ?: return
        val types = arrayOf(
            MediaPlayer.ScaleType.SURFACE_BEST_FIT to "FIT",
            MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to "CROP",
            MediaPlayer.ScaleType.SURFACE_FILL to "FILL",
            MediaPlayer.ScaleType.SURFACE_16_9 to "16:9",
            MediaPlayer.ScaleType.SURFACE_4_3 to "4:3",
            MediaPlayer.ScaleType.SURFACE_ORIGINAL to "100%"
        )
        scaleIndex = (scaleIndex + 1) % types.size
        val (type, label) = types[scaleIndex]
        mp.videoScale = type
        binding.btnAspect.text = label
        showOsd(R.drawable.ic_aspect, "Aspect: $label", null)
        scheduleHideControls()
    }

    private fun showEqualizerDialog() {
        val mp = mediaPlayer ?: return
        val count = MediaPlayer.Equalizer.getPresetCount()
        val names = mutableListOf("Off (Flat)")
        for (i in 0 until count) {
            names += MediaPlayer.Equalizer.getPresetName(i) ?: "Preset $i"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.equalizer_title)
            .setSingleChoiceItems(names.toTypedArray(), equalizerPresetIndex + 1) { dialog, which ->
                equalizerPresetIndex = which - 1
                if (equalizerPresetIndex < 0) {
                    mp.setEqualizer(null)
                } else {
                    mp.setEqualizer(MediaPlayer.Equalizer.createFromPreset(equalizerPresetIndex))
                }
                Toast.makeText(this, "EQ: ${names[which]}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .show()
    }

    private fun updateBoostChip() {
        if (volumeBoostPct > 100) {
            binding.btnBoost.text = "Boost ${volumeBoostPct}%"
            binding.btnBoost.setTextColor(ContextCompat.getColor(this, R.color.accent_sunny))
        } else {
            binding.btnBoost.text = "Boost 100%"
            binding.btnBoost.setTextColor(ContextCompat.getColor(this, R.color.white))
        }
    }

    private fun showVolumeBoostDialog() {
        val pad = (18 * resources.displayMetrics.density).toInt()
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
        }

        val tvValue = TextView(this).apply {
            textSize = 22f
            setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.accent_sunny_light))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        wrap.addView(tvValue)

        val tvHint = TextView(this).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@PlayerActivity, R.color.text_secondary))
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, pad / 3, 0, pad / 2)
        }
        wrap.addView(tvHint)

        val maxSysVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curSysVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val initialCombined = if (curSysVol >= maxSysVol && volumeBoostPct > 100) {
            volumeBoostPct
        } else {
            ((curSysVol * 100f) / maxSysVol).toInt()
        }.coerceIn(0, 200)

        fun updateLabels(pct: Int) {
            tvValue.text = if (pct > 100) "$pct% (Boost)" else "$pct%"
            tvHint.text = when {
                pct > 150 -> "High boost active — watch speaker/hearing comfort"
                pct > 100 -> "LibVLC software audio boost active ($pct%)"
                else -> "100% = Normal • Slide past 100% for up to 200% Boost"
            }
        }
        updateLabels(initialCombined)

        val seek = SeekBar(this).apply {
            max = 200
            progress = initialCombined
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    if (progress <= 100) {
                        val nv = Math.round((progress / 100f) * maxSysVol)
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nv, 0)
                        volumeBoostPct = 100
                        mediaPlayer?.setVolume(100)
                    } else {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxSysVol, 0)
                        volumeBoostPct = progress
                        mediaPlayer?.setVolume(progress)
                    }
                    prefs.volumeBoostPct = volumeBoostPct
                    updateLabels(progress)
                    updateBoostChip()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
        }
        wrap.addView(
            seek,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val presets = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, 0)
        }
        intArrayOf(100, 125, 150, 175, 200).forEach { pv ->
            val btn = Button(this).apply {
                text = "$pv%"
                textSize = 11f
                isAllCaps = false
                setPadding(0, 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    (36 * resources.displayMetrics.density).toInt(),
                    1f
                ).apply { setMargins(3, 0, 3, 0) }
                setOnClickListener {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxSysVol, 0)
                    volumeBoostPct = pv
                    prefs.volumeBoostPct = pv
                    mediaPlayer?.setVolume(pv)
                    seek.progress = pv
                    updateLabels(pv)
                    updateBoostChip()
                }
            }
            presets.addView(btn)
        }
        wrap.addView(presets)

        MaterialAlertDialogBuilder(this)
            .setTitle("Audio & Volume Boost (200%)")
            .setView(wrap)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showMoreOptionsDialog() {
        val options = arrayOf(
            "Audio / Volume Boost ($volumeBoostPct%)",
            "Audio Tracks (Multi-Audio)",
            "Subtitles & External .srt/.ass",
            "Decoder Mode (${decoderLabelShort()})",
            "Audio Delay",
            "Subtitle Delay",
            "Audio Equalizer",
            "Sleep Timer",
            "Play in Background Audio"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.more_options_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showVolumeBoostDialog()
                    1 -> showAudioTracksDialog()
                    2 -> showSubtitleTracksDialog()
                    3 -> showDecoderDialog()
                    4 -> showDelayDialog(isAudio = true)
                    5 -> showDelayDialog(isAudio = false)
                    6 -> showEqualizerDialog()
                    7 -> showSleepTimerDialog()
                    8 -> switchToBackgroundAudio()
                }
            }
            .show()
    }

    private fun showDecoderDialog() {
        val modes = arrayOf(
            "Hardware Auto (Recommended)",
            "Full Hardware (HW+)",
            "Software (SW - All Codecs)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.decoder_mode_title)
            .setSingleChoiceItems(modes, currentDecoderMode) { dialog, which ->
                currentDecoderMode = which
                prefs.decoderMode = which
                updateDecoderBadge()
                playCurrentItem(preservePosition = true)
                dialog.dismiss()
            }
            .show()
    }

    private fun showSleepTimerDialog() {
        val minutes = intArrayOf(0, 15, 30, 45, 60, 90)
        val labels = minutes.map { if (it == 0) "Off" else "$it minutes" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer_title)
            .setItems(labels) { _, which ->
                sleepTimer?.cancel()
                val min = minutes[which]
                if (min > 0) {
                    sleepTimer = object : CountDownTimer(min * 60_000L, 60_000L) {
                        override fun onTick(millisUntilFinished: Long) = Unit
                        override fun onFinish() {
                            mediaPlayer?.pause()
                            Toast.makeText(
                                this@PlayerActivity,
                                "Sleep timer ended — playback paused",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }.start()
                    Toast.makeText(this, "Sleep timer set for $min min", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Sleep timer turned off", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    // --- Picture-in-Picture (Android 8.0+ API 26+) with graceful fallback ---

    private fun supportsPip(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun enterPipOrFallback() {
        if (isAudioOnlyMode) {
            switchToBackgroundAudio()
            return
        }
        if (supportsPip()) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val params = buildPipParams()
                    if (params != null) {
                        enterPictureInPictureMode(params)
                    } else {
                        enterPictureInPictureMode(PictureInPictureParams.Builder().build())
                    }
                }
            } catch (_: Exception) {
                Toast.makeText(this, R.string.pip_not_supported, Toast.LENGTH_SHORT).show()
                switchToBackgroundAudio()
            }
        } else {
            Toast.makeText(this, R.string.pip_not_supported, Toast.LENGTH_LONG).show()
            switchToBackgroundAudio()
        }
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val builder = PictureInPictureParams.Builder()

        // Clamp aspect ratio to Android's supported PiP bounds [0.4184, 2.39]
        val ratio = if (videoWidth > 0 && videoHeight > 0) {
            val f = (videoWidth.toFloat() / videoHeight.toFloat()).coerceIn(0.42f, 2.38f)
            Rational((f * 1000).toInt(), 1000)
        } else {
            Rational(16, 9)
        }
        builder.setAspectRatio(ratio)

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val rewIntent = PendingIntent.getBroadcast(
            this, 101, Intent(ACTION_PIP_REWIND).setPackage(packageName), flags
        )
        val playPauseIntent = PendingIntent.getBroadcast(
            this, 102, Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName), flags
        )
        val fwdIntent = PendingIntent.getBroadcast(
            this, 103, Intent(ACTION_PIP_FORWARD).setPackage(packageName), flags
        )

        val isPlayingNow = mediaPlayer?.isPlaying == true
        val actions = arrayListOf(
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_rewind_10),
                getString(R.string.pip_rewind),
                getString(R.string.pip_rewind),
                rewIntent
            ),
            RemoteAction(
                Icon.createWithResource(
                    this,
                    if (isPlayingNow) R.drawable.ic_pause else R.drawable.ic_play
                ),
                getString(if (isPlayingNow) R.string.pip_pause else R.string.pip_play),
                getString(if (isPlayingNow) R.string.pip_pause else R.string.pip_play),
                playPauseIntent
            ),
            RemoteAction(
                Icon.createWithResource(this, R.drawable.ic_forward_10),
                getString(R.string.pip_forward),
                getString(R.string.pip_forward),
                fwdIntent
            )
        )
        builder.setActions(actions)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(prefs.autoPipEnabled && !isAudioOnlyMode && isPlayingNow)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && supportsPip()) {
            try {
                buildPipParams()?.let { setPictureInPictureParams(it) }
            } catch (_: Exception) {
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (mediaPlayer?.isPlaying == true) {
            if (!isAudioOnlyMode && prefs.autoPipEnabled && supportsPip()) {
                // Android 12+ auto-enters via setAutoEnterEnabled; call explicitly on API 26-30
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    enterPipOrFallback()
                }
            } else if ((isAudioOnlyMode || prefs.backgroundAudioFallback) && !supportsPip()) {
                switchToBackgroundAudio()
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.controlsOverlay.visibility = View.GONE
            binding.btnUnlock.visibility = View.GONE
            binding.gestureOsd.visibility = View.GONE
            uiHandler.removeCallbacks(hideControlsRunnable)
        } else {
            setControlsVisible(true)
            hideSystemBars()
        }
    }

    // --- Background Audio Service Handoff ---

    private fun switchToBackgroundAudio() {
        val item = currentItem ?: return
        val pos = lastTimeMs.coerceAtLeast(0L)
        handedOffToService = true
        mediaPlayer?.pause()
        AudioPlaybackService.startPlayback(this, item, pos)
        finish()
    }

    // --- Playlist Navigation & Helpers ---

    private fun playPrevious() {
        if (playlist.isEmpty()) return
        if (lastTimeMs > 5000L) {
            mediaPlayer?.setTime(0L)
            return
        }
        currentIndex = when {
            currentIndex > 0 -> currentIndex - 1
            repeatMode == REPEAT_ALL -> playlist.lastIndex
            else -> 0
        }
        playCurrentItem()
    }

    private fun playNext() {
        if (playlist.isEmpty()) return
        currentIndex = when {
            currentIndex < playlist.lastIndex -> currentIndex + 1
            repeatMode == REPEAT_ALL -> 0
            else -> return
        }
        playCurrentItem()
    }

    private fun handleEndReached() {
        currentItem?.let { prefs.savePosition(it.uriString, lastLengthMs, lastLengthMs) }
        when {
            repeatMode == REPEAT_ONE -> playCurrentItem()
            currentIndex < playlist.lastIndex || repeatMode == REPEAT_ALL -> playNext()
            else -> {
                updatePlayPauseIcon()
                setControlsVisible(true)
            }
        }
    }

    private fun seekBy(deltaMs: Long) {
        val mp = mediaPlayer ?: return
        val target = if (lastLengthMs > 0L) {
            (mp.time + deltaMs).coerceIn(0L, lastLengthMs)
        } else {
            (mp.time + deltaMs).coerceAtLeast(0L)
        }
        mp.setTime(target)
        lastTimeMs = target
        scheduleHideControls()
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        binding.controlsOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) scheduleHideControls() else uiHandler.removeCallbacks(hideControlsRunnable)
    }

    private fun scheduleHideControls() {
        uiHandler.removeCallbacks(hideControlsRunnable)
        if (mediaPlayer?.isPlaying == true && !isAudioOnlyMode && !isSeekingFromBar) {
            uiHandler.postDelayed(hideControlsRunnable, 4000L)
        }
    }

    private fun showOsd(iconRes: Int, text: String, levelPct: Int?) {
        binding.gestureOsd.visibility = View.VISIBLE
        binding.ivOsdIcon.setImageResource(iconRes)
        binding.tvOsdText.text = text
        if (levelPct != null) {
            binding.pbOsdLevel.visibility = View.VISIBLE
            binding.pbOsdLevel.progress = levelPct.coerceIn(0, 100)
        } else {
            binding.pbOsdLevel.visibility = View.GONE
        }
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.postDelayed(hideOsdRunnable, 1100L)
    }

    private fun updatePlayPauseIcon() {
        val playing = mediaPlayer?.isPlaying == true
        binding.btnPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateDecoderBadge() {
        binding.tvDecoderBadge.text = decoderLabelShort()
    }

    private fun decoderLabelShort(): String = when (currentDecoderMode) {
        PlaybackPreferences.DECODER_HW_FULL -> "HW+"
        PlaybackPreferences.DECODER_SOFTWARE -> "SW"
        else -> "HW"
    }

    private fun saveCurrentPosition() {
        val item = currentItem ?: return
        if (lastLengthMs > 0L && lastTimeMs > 0L) {
            prefs.savePosition(item.uriString, lastTimeMs, lastLengthMs)
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun registerPipReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_REWIND)
            addAction(ACTION_PIP_FORWARD)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipReceiver, filter)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Media"
    }

    private fun closeActivePfd() {
        try {
            activePfd?.close()
        } catch (_: Exception) {
        }
        activePfd = null
    }

    override fun onStop() {
        super.onStop()
        saveCurrentPosition()
        if (!handedOffToService && !isInPipCompat()) {
            mediaPlayer?.pause()
        }
    }

    private fun isInPipCompat(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        sleepTimer?.cancel()
        saveCurrentPosition()
        abandonAudioFocus()
        try {
            unregisterReceiver(pipReceiver)
        } catch (_: Exception) {
        }
        mediaPlayer?.stop()
        mediaPlayer?.detachViews()
        mediaPlayer?.release()
        mediaPlayer = null
        libVlc?.release()
        libVlc = null
        closeActivePfd()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PLAYLIST = "extra_playlist"
        const val EXTRA_INDEX = "extra_index"

        private const val ACTION_PIP_PLAY_PAUSE = "com.sunnymobile.vplayer.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_REWIND = "com.sunnymobile.vplayer.PIP_REWIND"
        private const val ACTION_PIP_FORWARD = "com.sunnymobile.vplayer.PIP_FORWARD"

        private const val GESTURE_NONE = 0
        private const val GESTURE_BRIGHTNESS = 1
        private const val GESTURE_VOLUME = 2
        private const val GESTURE_SEEK = 3

        private const val REPEAT_OFF = 0
        private const val REPEAT_ONE = 1
        private const val REPEAT_ALL = 2
    }
}
