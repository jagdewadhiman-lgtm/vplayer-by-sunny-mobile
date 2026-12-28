package com.sunnymobile.vplayer.ui.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.sunnymobile.vplayer.databinding.ItemFolderBinding
import com.sunnymobile.vplayer.model.FolderItem

/**
 * Adapter displaying video folders and item counts.
 */
class FolderAdapter(
    private val onFolderClick: (FolderItem) -> Unit
) : RecyclerView.Adapter<FolderAdapter.FolderViewHolder>() {

    private val folders = ArrayList<FolderItem>()

    fun submitList(newFolders: List<FolderItem>) {
        folders.clear()
        folders.addAll(newFolders)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = folders.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FolderViewHolder {
        val b = ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return FolderViewHolder(b)
    }

    override fun onBindViewHolder(holder: FolderViewHolder, position: Int) {
        holder.bind(folders[position])
    }

    inner class FolderViewHolder(private val b: ItemFolderBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(folder: FolderItem) {
            b.tvFolderItemName.text = folder.name
            b.tvFolderCount.text = if (folder.count == 1) "1 video" else "${folder.count} videos"
            b.root.setOnClickListener { onFolderClick(folder) }
        }
    }
}
