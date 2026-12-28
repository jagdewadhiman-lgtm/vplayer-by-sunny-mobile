package com.sunnymobile.vplayer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sunnymobile.vplayer.R
import com.sunnymobile.vplayer.data.MediaScanner
import com.sunnymobile.vplayer.data.PlaybackPreferences
import com.sunnymobile.vplayer.databinding.ActivityMainBinding
import com.sunnymobile.vplayer.databinding.DialogStreamUrlBinding
import com.sunnymobile.vplayer.model.FolderItem
import com.sunnymobile.vplayer.model.MediaItem
import com.sunnymobile.vplayer.service.AudioPlaybackService
import com.sunnymobile.vplayer.ui.adapter.FolderAdapter
import com.sunnymobile.vplayer.ui.adapter.MediaAdapter
import com.sunnymobile.vplayer.util.FormatUtils
import kotlinx.coroutines.launch

/**
 * Main library screen for Vplayer by sunny mobile.
 * Supports Videos, Folders, Audio, Settings/About, Live Search, Sorting,
 * Open Any File (SAF), Network Streams, and Background Audio Mini-Player.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PlaybackPreferences
    private lateinit var mediaAdapter: MediaAdapter
    private lateinit var folderAdapter: FolderAdapter

    private var allVideos: List<MediaItem> = emptyList()
    private var allAudio: List<MediaItem> = emptyList()
    private var allFolders: List<FolderItem> = emptyList()
    private var activeFolder: FolderItem? = null
    private var currentTab: Int = TAB_VIDEOS
    private var searchQuery: String = ""

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionBanner()
        loadMedia()
    }

    // SAF picker supporting ALL file types (*/*) across Android 5.0 - 16
    private val openFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            val displayName = resolveDisplayName(uri)
            val isAudio = FormatUtils.isAudioFileName(displayName) ||
                (contentResolver.getType(uri)?.startsWith("audio/") == true)
            val item = MediaItem(
                id = uri.hashCode().toLong(),
                title = displayName,
                uriString = uri.toString(),
                mimeType = contentResolver.getType(uri).orEmpty(),
                isAudio = isAudio
            )
            openPlayer(listOf(item), 0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PlaybackPreferences(this)
        mediaAdapter = MediaAdapter(prefs, lifecycleScope) { list, idx ->
            openPlayer(list, idx)
        }
        folderAdapter = FolderAdapter { folder ->
            activeFolder = folder
            renderCurrentTab()
        }

        binding.recyclerMedia.layoutManager = LinearLayoutManager(this)
        binding.recyclerMedia.adapter = mediaAdapter

        setupListeners()
        setupSettingsPanel()
        observeMiniPlayer()
        handleBackPress()

        if (hasMediaPermission()) {
            loadMedia()
        } else {
            updatePermissionBanner()
            requestMediaPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionBanner()
        if (hasMediaPermission()) {
            loadMedia()
        }
        updateMiniPlayer()
    }

    private fun setupListeners() {
        binding.bottomNav.setOnItemSelectedListener { menuItem ->
            activeFolder = null
            currentTab = when (menuItem.itemId) {
                R.id.nav_folders -> TAB_FOLDERS
                R.id.nav_audio -> TAB_AUDIO
                R.id.nav_settings -> TAB_SETTINGS
                else -> TAB_VIDEOS
            }
            renderCurrentTab()
            true
        }

        binding.swipeRefresh.setColorSchemeResources(R.color.accent_sunny)
        binding.swipeRefresh.setOnRefreshListener {
            if (hasMediaPermission()) loadMedia() else binding.swipeRefresh.isRefreshing = false
        }

        binding.btnGrantPermission.setOnClickListener { requestMediaPermissions() }
        binding.btnPickWithoutPermission.setOnClickListener { launchFilePicker() }
        binding.btnOpenFile.setOnClickListener { launchFilePicker() }
        binding.fabOpenFile.setOnClickListener { launchFilePicker() }
        binding.btnStream.setOnClickListener { showStreamUrlDialog() }
        binding.btnSort.setOnClickListener { showSortDialog() }
        binding.btnFolderBack.setOnClickListener {
            activeFolder = null
            renderCurrentTab()
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                renderCurrentTab()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.text?.clear()
        }

        binding.miniPlayer.setOnClickListener {
            val current = AudioPlaybackService.currentItem ?: return@setOnClickListener
            openPlayer(listOf(current), 0, resumeFromService = true)
        }

        binding.btnMiniPlayPause.setOnClickListener {
            AudioPlaybackService.sendAction(this, AudioPlaybackService.ACTION_TOGGLE)
        }

        binding.btnMiniClose.setOnClickListener {
            AudioPlaybackService.sendAction(this, AudioPlaybackService.ACTION_STOP)
            binding.miniPlayer.visibility = View.GONE
        }
    }

    private fun setupSettingsPanel() {
        binding.tvDecoderValue.text = prefs.decoderLabel()
        binding.switchAutoPip.isChecked = prefs.autoPipEnabled
        binding.switchResume.isChecked = prefs.resumePlaybackEnabled
        binding.switchBgAudio.isChecked = prefs.backgroundAudioFallback
        binding.tvSeekIntervalValue.text = "${prefs.seekIntervalSec} seconds"

        binding.rowDecoder.setOnClickListener {
            val options = arrayOf(
                "Hardware Auto (Recommended)",
                "Full Hardware (HW+)",
                "Software (SW - Best for MKV/AVI/RMVB/FLAC/APE/AC3)"
            )
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.decoder_mode_title)
                .setSingleChoiceItems(options, prefs.decoderMode) { dialog, which ->
                    prefs.decoderMode = which
                    binding.tvDecoderValue.text = prefs.decoderLabel()
                    dialog.dismiss()
                }
                .show()
        }

        binding.switchAutoPip.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoPipEnabled = isChecked
        }

        binding.switchResume.setOnCheckedChangeListener { _, isChecked ->
            prefs.resumePlaybackEnabled = isChecked
        }

        binding.switchBgAudio.setOnCheckedChangeListener { _, isChecked ->
            prefs.backgroundAudioFallback = isChecked
        }

        binding.rowSeekInterval.setOnClickListener {
            val values = intArrayOf(5, 10, 15, 30)
            val labels = values.map { "$it seconds" }.toTypedArray()
            val selected = values.indexOf(prefs.seekIntervalSec).coerceAtLeast(1)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_seek_interval)
                .setSingleChoiceItems(labels, selected) { dialog, which ->
                    prefs.seekIntervalSec = values[which]
                    binding.tvSeekIntervalValue.text = "${prefs.seekIntervalSec} seconds"
                    dialog.dismiss()
                }
                .show()
        }

        binding.tvVolumeBoostValue.text = "${prefs.volumeBoostPct}%"
        binding.rowVolumeBoost.setOnClickListener {
            val values = intArrayOf(100, 125, 150, 175, 200)
            val labels = arrayOf("100% (Normal)", "125% Boost", "150% Boost", "175% Boost", "200% Max Boost")
            val selected = values.indexOf(prefs.volumeBoostPct).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("Audio / Volume Boost (up to 200%)")
                .setSingleChoiceItems(labels, selected) { dialog, which ->
                    prefs.volumeBoostPct = values[which]
                    binding.tvVolumeBoostValue.text = "${prefs.volumeBoostPct}%"
                    dialog.dismiss()
                }
                .show()
        }

        binding.rowClearHistory.setOnClickListener {
            prefs.clearHistory()
            Toast.makeText(this, R.string.settings_clear_history_done, Toast.LENGTH_SHORT).show()
            renderCurrentTab()
        }
    }

    private fun handleBackPress() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (activeFolder != null) {
                    activeFolder = null
                    renderCurrentTab()
                } else if (currentTab != TAB_VIDEOS) {
                    binding.bottomNav.selectedItemId = R.id.nav_videos
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun observeMiniPlayer() {
        AudioPlaybackService.stateListener = {
            runOnUiThread { updateMiniPlayer() }
        }
    }

    private fun updateMiniPlayer() {
        val item = AudioPlaybackService.currentItem
        val active = AudioPlaybackService.isServiceActive && item != null
        binding.miniPlayer.visibility = if (active) View.VISIBLE else View.GONE
        if (active && item != null) {
            binding.tvMiniTitle.text = item.title
            binding.btnMiniPlayPause.setImageResource(
                if (AudioPlaybackService.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
            )
        }
    }

    private fun loadMedia() {
        binding.swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val videos = MediaScanner.scanVideos(this@MainActivity)
            val audio = MediaScanner.scanAudio(this@MainActivity)
            allVideos = MediaScanner.sortItems(videos, prefs.sortOrder)
            allAudio = MediaScanner.sortItems(audio, prefs.sortOrder)
            allFolders = MediaScanner.groupByFolder(allVideos)
            binding.swipeRefresh.isRefreshing = false
            renderCurrentTab()
        }
    }

    private fun renderCurrentTab() {
        val isSettings = currentTab == TAB_SETTINGS
        binding.settingsScroll.visibility = if (isSettings) View.VISIBLE else View.GONE
        binding.searchContainer.visibility = if (isSettings) View.GONE else View.VISIBLE
        binding.swipeRefresh.visibility = if (isSettings) View.GONE else View.VISIBLE
        binding.fabOpenFile.visibility = if (isSettings) View.GONE else View.VISIBLE
        binding.btnSort.visibility = if (isSettings) View.GONE else View.VISIBLE

        if (isSettings) {
            binding.permissionBanner.visibility = View.GONE
            binding.folderHeader.visibility = View.GONE
            return
        }

        val hasPerm = hasMediaPermission()
        binding.permissionBanner.visibility = if (!hasPerm) View.VISIBLE else View.GONE
        binding.swipeRefresh.visibility = if (hasPerm) View.VISIBLE else View.GONE
        if (!hasPerm) {
            binding.folderHeader.visibility = View.GONE
            return
        }

        val query = searchQuery.lowercase()
        when (currentTab) {
            TAB_VIDEOS -> {
                binding.folderHeader.visibility = View.GONE
                val filtered = allVideos.filter {
                    query.isEmpty() || it.title.lowercase().contains(query) ||
                        it.folderName.lowercase().contains(query) ||
                        it.extension.lowercase().contains(query)
                }
                binding.recyclerMedia.adapter = mediaAdapter
                mediaAdapter.submitList(filtered)
                showEmptyIfNeeded(
                    filtered.isEmpty(),
                    if (query.isNotEmpty()) R.string.no_search_results else R.string.empty_videos
                )
            }

            TAB_FOLDERS -> {
                val folder = activeFolder
                if (folder != null) {
                    binding.folderHeader.visibility = View.VISIBLE
                    binding.tvFolderName.text = folder.name
                    val filtered = folder.videos.filter {
                        query.isEmpty() || it.title.lowercase().contains(query)
                    }
                    binding.recyclerMedia.adapter = mediaAdapter
                    mediaAdapter.submitList(filtered)
                    showEmptyIfNeeded(
                        filtered.isEmpty(),
                        if (query.isNotEmpty()) R.string.no_search_results else R.string.empty_videos
                    )
                } else {
                    binding.folderHeader.visibility = View.GONE
                    val filtered = allFolders.filter {
                        query.isEmpty() || it.name.lowercase().contains(query)
                    }
                    binding.recyclerMedia.adapter = folderAdapter
                    folderAdapter.submitList(filtered)
                    showEmptyIfNeeded(
                        filtered.isEmpty(),
                        if (query.isNotEmpty()) R.string.no_search_results else R.string.empty_folders
                    )
                }
            }

            TAB_AUDIO -> {
                binding.folderHeader.visibility = View.GONE
                val filtered = allAudio.filter {
                    query.isEmpty() || it.title.lowercase().contains(query) ||
                        it.artist.lowercase().contains(query) ||
                        it.album.lowercase().contains(query) ||
                        it.extension.lowercase().contains(query)
                }
                binding.recyclerMedia.adapter = mediaAdapter
                mediaAdapter.submitList(filtered)
                showEmptyIfNeeded(
                    filtered.isEmpty(),
                    if (query.isNotEmpty()) R.string.no_search_results else R.string.empty_audio
                )
            }
        }
    }

    private fun showEmptyIfNeeded(isEmpty: Boolean, messageRes: Int) {
        if (isEmpty) {
            binding.tvEmptyState.setText(messageRes)
            binding.tvEmptyState.visibility = View.VISIBLE
        } else {
            binding.tvEmptyState.visibility = View.GONE
        }
    }

    private fun launchFilePicker() {
        try {
            openFileLauncher.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showStreamUrlDialog() {
        val dialogBinding = DialogStreamUrlBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.open_stream)
            .setView(dialogBinding.root)
            .setPositiveButton("Play") { _, _ ->
                val url = dialogBinding.etStreamUrl.text?.toString()?.trim().orEmpty()
                if (url.isBlank() || !url.contains("://")) {
                    Toast.makeText(this, R.string.stream_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    val item = MediaItem(
                        id = url.hashCode().toLong(),
                        title = url.substringAfterLast('/').substringBefore('?').ifBlank { url },
                        uriString = url,
                        isAudio = FormatUtils.isAudioFileName(url)
                    )
                    openPlayer(listOf(item), 0)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSortDialog() {
        val options = arrayOf("Newest First", "Name (A → Z)", "Largest First", "Longest First")
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(options, prefs.sortOrder) { dialog, which ->
                prefs.sortOrder = which
                allVideos = MediaScanner.sortItems(allVideos, which)
                allAudio = MediaScanner.sortItems(allAudio, which)
                allFolders = MediaScanner.groupByFolder(allVideos)
                renderCurrentTab()
                dialog.dismiss()
            }
            .show()
    }

    private fun openPlayer(
        playlist: List<MediaItem>,
        index: Int,
        resumeFromService: Boolean = false
    ) {
        if (playlist.isEmpty()) return
        // Stop background service so PlayerActivity takes over smoothly without double audio
        if (!resumeFromService && AudioPlaybackService.isServiceActive) {
            AudioPlaybackService.sendAction(this, AudioPlaybackService.ACTION_STOP)
        }
        val intent = Intent(this, PlayerActivity::class.java).apply {
            // Keep intent payload safe for large libraries (window around selected index)
            val maxItems = 100
            val start = (index - 40).coerceAtLeast(0)
            val end = (start + maxItems).coerceAtMost(playlist.size)
            val slice = ArrayList(playlist.subList(start, end))
            putParcelableArrayListExtra(PlayerActivity.EXTRA_PLAYLIST, slice)
            putExtra(PlayerActivity.EXTRA_INDEX, index - start)
        }
        startActivity(intent)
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

    private fun hasMediaPermission(): Boolean {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }
            else -> true
        }
    }

    private fun requestMediaPermissions() {
        val perms = mutableListOf<String>()
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                perms += Manifest.permission.READ_MEDIA_VIDEO
                perms += Manifest.permission.READ_MEDIA_AUDIO
                perms += Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                perms += Manifest.permission.POST_NOTIFICATIONS
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                perms += Manifest.permission.READ_MEDIA_VIDEO
                perms += Manifest.permission.READ_MEDIA_AUDIO
                perms += Manifest.permission.POST_NOTIFICATIONS
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                perms += Manifest.permission.READ_EXTERNAL_STORAGE
            }
        }
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    private fun updatePermissionBanner() {
        val hasPerm = hasMediaPermission()
        if (currentTab != TAB_SETTINGS) {
            binding.permissionBanner.visibility = if (!hasPerm) View.VISIBLE else View.GONE
            binding.swipeRefresh.visibility = if (hasPerm) View.VISIBLE else View.GONE
        }
    }

    override fun onDestroy() {
        AudioPlaybackService.stateListener = null
        super.onDestroy()
    }

    companion object {
        private const val TAB_VIDEOS = 0
        private const val TAB_FOLDERS = 1
        private const val TAB_AUDIO = 2
        private const val TAB_SETTINGS = 3
    }
}
