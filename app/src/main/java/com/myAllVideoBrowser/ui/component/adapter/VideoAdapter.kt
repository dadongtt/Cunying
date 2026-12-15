package com.myAllVideoBrowser.ui.component.adapter

import android.content.Context
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.databinding.DataBindingUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.DiffUtil
import com.bumptech.glide.signature.ObjectKey
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.module.AppGlideModule
import com.bumptech.glide.request.RequestOptions
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.databinding.ItemVideoBinding
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.downloaders.DownloadKind

class VideoAdapter(
    localVideos: List<LocalVideo>,
    private val videoListener: VideoListener,
    private val fileUtil: FileUtil
) : ListAdapter<LocalVideo, VideoAdapter.VideoViewHolder>(object : DiffUtil.ItemCallback<LocalVideo>() {
    override fun areItemsTheSame(old: LocalVideo, new: LocalVideo) = old.uri == new.uri
    override fun areContentsTheSame(old: LocalVideo, new: LocalVideo) = old == new
}) {
    private val selectedItems = mutableSetOf<Uri>()
    val selectedCount: Int get() = selectedItems.size
    var onListCommitted: (() -> Unit)? = null

    init { submitList(localVideos.toList()) }

    override fun onCurrentListChanged(previousList: MutableList<LocalVideo>, currentList: MutableList<LocalVideo>) {
        super.onCurrentListChanged(previousList, currentList)
        if (selectedItems.isNotEmpty()) {
            selectedItems.retainAll(currentList.mapTo(HashSet()) { it.uri })
        }
        onListCommitted?.invoke()
    }

    var isSelectionMode = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) selectedItems.clear()
            notifyDataSetChanged()
        }

    fun selectedVideos(): List<LocalVideo> = currentList.filter { it.uri in selectedItems }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VideoViewHolder {
        val binding = DataBindingUtil.inflate<ItemVideoBinding>(
            LayoutInflater.from(parent.context), R.layout.item_video, parent, false
        )

        return VideoViewHolder(binding, fileUtil)
    }

    override fun onBindViewHolder(holder: VideoViewHolder, position: Int) =
        holder.bind(
            getItem(position),
            videoListener,
            isSelectionMode,
            getItem(position).uri in selectedItems
        )

    inner class VideoViewHolder(var binding: ItemVideoBinding, var fileUtil: FileUtil) :
        RecyclerView.ViewHolder(binding.root) {
        var boundVideo: LocalVideo? = null

        fun bind(
            localVideo: LocalVideo,
            videoListener: VideoListener,
            selectionMode: Boolean,
            isSelected: Boolean
        ) {
            boundVideo?.takeIf { it.uri != localVideo.uri }?.let(videoListener::onMetadataNotNeeded)
            boundVideo = localVideo
            val thumbnailWidth = (104 * itemView.resources.displayMetrics.density).toInt()
            val thumbnailHeight = (64 * itemView.resources.displayMetrics.density).toInt()
            if (itemView.isAttachedToWindow && itemView.isShown) videoListener.onMetadataNeeded(localVideo)

            with(binding) {
                this.localVideo = localVideo
                this.videoListener = videoListener
                this.isSelectionMode = selectionMode
                this.isSelected = isSelected

                if (localVideo.kind == DownloadKind.AUDIO) {
                    Glide.with(this@VideoViewHolder.itemView.context).load(R.drawable.audio_file_24px)
                        .fitCenter()
                        .error(R.drawable.audio_file_24px)
                        .placeholder(R.drawable.audio_file_24px)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .apply(RequestOptions().override(thumbnailWidth, thumbnailHeight))
                        .into(this.ivThumbnail)
                } else if (localVideo.kind == DownloadKind.VIDEO || localVideo.kind == DownloadKind.IMAGE) {
                    Glide.with(this@VideoViewHolder.itemView.context).load(localVideo.uri)
                        .centerCrop()
                        .error(R.drawable.ic_video_24dp)
                        .placeholder(R.drawable.ic_video_24dp)
                        .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                        .signature(ObjectKey("${localVideo.uri}|${localVideo.sizeBytes}|${localVideo.modifiedAt}"))
                        .apply(RequestOptions().override(thumbnailWidth, thumbnailHeight))
                        .into(this.ivThumbnail)
                } else {
                    Glide.with(this@VideoViewHolder.itemView.context).clear(this.ivThumbnail)
                    this.ivThumbnail.setImageResource(R.drawable.folder_open_24px)
                }

                root.setOnLongClickListener {
                    videoListener.onItemLongClicked(localVideo)
                    true
                }

                cbSelect.setOnClickListener {
                    videoListener.onItemSelected(localVideo, cbSelect.isChecked)
                }

                executePendingBindings()
            }
        }

    }
    override fun onViewAttachedToWindow(holder: VideoViewHolder) {
        super.onViewAttachedToWindow(holder)
        holder.boundVideo?.let(videoListener::onMetadataNeeded)
    }

    override fun onViewDetachedFromWindow(holder: VideoViewHolder) {
        holder.boundVideo?.let(videoListener::onMetadataNotNeeded)
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: VideoViewHolder) {
        holder.boundVideo?.let(videoListener::onMetadataNotNeeded)
        holder.boundVideo = null
        Glide.with(holder.itemView.context.applicationContext).clear(holder.binding.ivThumbnail)
        super.onViewRecycled(holder)
    }

    fun setData(localVideos: List<LocalVideo>) {
        submitList(localVideos.toList())
    }

    fun selectAll() {
        selectedItems.clear()
        currentList.mapTo(selectedItems) { it.uri }
        notifyDataSetChanged()
    }

    fun deselectAll() {
        if (selectedItems.isEmpty()) return
        selectedItems.clear()
        notifyDataSetChanged()
    }

    fun toggleSelection(uri: Uri) {
        val position = currentList.indexOfFirst { it.uri == uri }
        if (position < 0) return
        if (!selectedItems.remove(uri)) selectedItems.add(uri)
        notifyItemChanged(position)
    }
}

interface VideoListener {
    fun onMetadataNeeded(localVideo: LocalVideo) {}
    fun onMetadataNotNeeded(localVideo: LocalVideo) {}
    fun onItemClicked(localVideo: LocalVideo)
    fun onMenuClicked(view: View, localVideo: LocalVideo)
    fun onItemLongClicked(localVideo: LocalVideo)
    fun onItemSelected(localVideo: LocalVideo, isSelected: Boolean)
}

@GlideModule
class MyGlideModule : AppGlideModule() {
    override fun applyOptions(context: Context, builder: GlideBuilder) {
        builder.setLogLevel(Log.ERROR)
    }
}
