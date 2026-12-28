package com.sunnymobile.vplayer.ui.adapter

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sunnymobile.vplayer.data.PlaybackPreferences
import com.sunnymobile.vplayer.databinding.ItemMediaAudioBinding
import com.sunnymobile.vplayer.databinding.ItemMediaVideoBinding
import com.sunnymobile.vplayer.model.MediaItem
import com.sunnymobile.vplayer.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adapter rendering either video cards (with async thumbnail caching & resume bars)
 * or audio cards across all Android versions (API 21 - 36).
 */
class MediaAdapter(
    private val prefs: PlaybackPreferences,
    private val scope: CoroutineScope,
    private val onClick: (List<MediaItem>, Int) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = ArrayList<MediaItem>()
    private val thumbCache = object : LruCache<Long, Bitmap>(24 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    fun submitList(newItems: List<MediaItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position].isAudio) TYPE_AUDIO else TYPE_VIDEO

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_AUDIO) {
            AudioViewHolder(ItemMediaAudioBinding.inflate(inflater, parent, false))
        } else {
            VideoViewHolder(ItemMediaVideoBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        if (holder is VideoViewHolder) {
            holder.bind(item, position)
        } else if (holder is AudioViewHolder) {
            holder.bind(item, position)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is VideoViewHolder) holder.cancelThumbJob()
        super.onViewRecycled(holder)
    }

    inner class VideoViewHolder(private val b: ItemMediaVideoBinding) :
        RecyclerView.ViewHolder(b.root) {

        private var thumbJob: Job? = null

        fun cancelThumbJob() {
            thumbJob?.cancel()
            thumbJob = null
        }

        fun bind(item: MediaItem, position: Int) {
            cancelThumbJob()
            b.tvTitle.text = item.title
            val sizeText = FormatUtils.formatSize(item.sizeBytes)
            b.tvSubtitle.text = listOf(item.folderName, sizeText)
                .filter { it.isNotBlank() }
                .joinToString(" • ")

            b.tvDuration.text = if (item.durationMs > 0L) {
                FormatUtils.formatDuration(item.durationMs)
            } else {
                item.extension
            }
            b.tvFormatBadge.text = item.extension
            b.tvResolution.text = item.resolutionLabel
            b.tvResolution.visibility = if (item.resolutionLabel.isNotBlank()) View.VISIBLE else View.GONE
            b.tvMultiHint.visibility = if (item.likelyMultiAudio) View.VISIBLE else View.GONE

            // Resume progress bar
            val savedPos = prefs.getPosition(item.uriString)
            if (savedPos > 0L && item.durationMs > 0L) {
                val pct = ((savedPos * 100) / item.durationMs).toInt().coerceIn(1, 100)
                b.pbResume.progress = pct
                b.pbResume.visibility = View.VISIBLE
            } else {
                b.pbResume.visibility = View.GONE
            }

            // Thumbnail loading with cache
            val cached = thumbCache.get(item.id)
            if (cached != null) {
                b.ivThumb.setImageBitmap(cached)
                b.ivThumbPlaceholder.visibility = View.GONE
            } else {
                b.ivThumb.setImageDrawable(null)
                b.ivThumbPlaceholder.visibility = View.VISIBLE
                val boundId = item.id
                thumbJob = scope.launch {
                    val bmp = loadVideoThumbnail(b.root.context, item)
                    if (bmp != null) {
                        thumbCache.put(boundId, bmp)
                        if (bindingAdapterPosition != RecyclerView.NO_POSITION &&
                            items.getOrNull(bindingAdapterPosition)?.id == boundId
                        ) {
                            b.ivThumb.setImageBitmap(bmp)
                            b.ivThumbPlaceholder.visibility = View.GONE
                        }
                    }
                }
            }

            b.root.setOnClickListener {
                val idx = bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) onClick(items.toList(), idx)
            }
        }
    }

    inner class AudioViewHolder(private val b: ItemMediaAudioBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(item: MediaItem, position: Int) {
            b.tvAudioTitle.text = item.title
            val meta = listOf(item.artist, item.album, FormatUtils.formatSize(item.sizeBytes))
                .filter { it.isNotBlank() }
                .joinToString(" • ")
            b.tvAudioArtist.text = meta.ifBlank { item.folderName }
            b.tvAudioFormat.text = item.extension
            b.tvAudioDuration.text = if (item.durationMs > 0L) {
                FormatUtils.formatDuration(item.durationMs)
            } else {
                "--:--"
            }

            b.root.setOnClickListener {
                val idx = bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) onClick(items.toList(), idx)
            }
        }
    }

    private suspend fun loadVideoThumbnail(
        context: android.content.Context,
        item: MediaItem
    ): Bitmap? = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(
                    item.uri,
                    android.util.Size(320, 180),
                    null
                )
            } else {
                @Suppress("DEPRECATION")
                val mini = MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver,
                    item.id,
                    MediaStore.Video.Thumbnails.MINI_KIND,
                    null
                )
                mini ?: retrieveFrame(context, item)
            }
        } catch (_: Exception) {
            retrieveFrame(context, item)
        }
    }

    private fun retrieveFrame(context: android.content.Context, item: MediaItem): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, item.uri)
            retriever.getFrameAtTime(2_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TYPE_VIDEO = 0
        private const val TYPE_AUDIO = 1
    }
}
