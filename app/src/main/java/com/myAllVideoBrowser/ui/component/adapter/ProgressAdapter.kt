package com.myAllVideoBrowser.ui.component.adapter

import android.content.Context
import android.util.DisplayMetrics
import androidx.databinding.DataBindingUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.isVisible
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.databinding.ItemProgressBinding
import com.myAllVideoBrowser.util.DownloadProgressDisplay

class ProgressAdapter(
    private var progressInfos: List<ProgressInfo>,
    private var videoListener: ProgressListener
) : RecyclerView.Adapter<ProgressAdapter.ProgressViewHolder>() {
    var onDataChanged: (() -> Unit)? = null
    var isSelectionMode = false
        set(value) { field = value; if (!value) selectedIds.clear(); notifyDataSetChanged() }
    val selectedIds = mutableSetOf<Long>()

    fun selectAll() { selectedIds.addAll(progressInfos.map { it.downloadId }); notifyDataSetChanged(); videoListener.onSelectionChanged(selectedIds.size) }

    fun deselectAll() {
        if (selectedIds.isEmpty()) return
        selectedIds.clear()
        notifyDataSetChanged()
        videoListener.onSelectionChanged(0)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ProgressViewHolder {
        val binding = DataBindingUtil.inflate<ItemProgressBinding>(
            LayoutInflater.from(parent.context), R.layout.item_progress, parent, false
        )

        return ProgressViewHolder(binding)
    }

    override fun getItemCount() = progressInfos.size

    override fun onBindViewHolder(holder: ProgressViewHolder, position: Int) {
        holder.bind(progressInfos[position], videoListener)
        val id = progressInfos[position].downloadId
        holder.binding.progressSelect.apply {
            visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            setOnCheckedChangeListener(null)
            isChecked = id in selectedIds
            setOnCheckedChangeListener { _, checked ->
                if (checked) selectedIds.add(id) else selectedIds.remove(id)
                videoListener.onSelectionChanged(selectedIds.size)
            }
        }
        holder.binding.ivMore.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener { if (isSelectionMode) holder.binding.progressSelect.performClick() }
    }

    class ProgressViewHolder(val binding: ItemProgressBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(progressInfo: ProgressInfo, progressListener: ProgressListener) {
            val thumbnail = progressInfo.thumbnail
            val placeholder = R.drawable.ic_video_24dp
            val size = getScreenResolution(itemView.context)
            val progress = DownloadProgressDisplay(
                progressInfo.downloadStatus, progressInfo.progressDownloaded, progressInfo.progressTotal,
                progressInfo.isLive, progressInfo.infoLine,
            )

            with(binding)
            {
                this.progressInfo = progressInfo
                this.progressListener = progressListener
                this.downloadId = progressInfo.downloadId
                progressBar.isVisible = progress.percent != null
                progressBar.progress = progress.percent ?: 0
                tvProgress.text = progress.text(itemView.context)

                Glide.with(this@ProgressViewHolder.itemView.context).load(thumbnail).fitCenter()
                    .error(placeholder)
                    .placeholder(placeholder)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .apply(RequestOptions().override(size.first / 8, size.second / 8))
                    .into(this.ivThumbnail)

                executePendingBindings()
            }
        }

        private fun getScreenResolution(context: Context): Pair<Int, Int> {
            val displayMetrics = DisplayMetrics()
            val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

            windowManager.defaultDisplay.getMetrics(displayMetrics)

            val widthPixels = displayMetrics.widthPixels
            val heightPixels = displayMetrics.heightPixels

            return Pair(widthPixels, heightPixels)
        }
    }

    fun setData(progressInfos: List<ProgressInfo>) {
        val old = this.progressInfos
        if (old == progressInfos) return
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = progressInfos.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                old[oldItemPosition].id == progressInfos[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                old[oldItemPosition] == progressInfos[newItemPosition]
        })
        this.progressInfos = progressInfos
        selectedIds.retainAll(progressInfos.map { it.downloadId }.toSet())
        diff.dispatchUpdatesTo(this)
        onDataChanged?.invoke()
    }
}

interface ProgressListener {
    fun onMenuClicked(view: View, downloadId: Long)
    fun onSelectionChanged(count: Int) {}
}
