package com.myAllVideoBrowser.ui.main.home.browser.detectedVideos

import android.content.Context
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.ui.component.adapter.DownloadTabListener
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel.DownloadState

/** A compact resource drawer that leaves the browser and its scroll position intact. */
class PageDownloadsSheet(
    context: Context,
    private val model: VideoDetectionTabViewModel,
    private val stateOf: (VideoInfo) -> DownloadState,
    private val listener: DownloadTabListener,
    private val resumeVideo: (VideoInfo) -> Unit,
    private val downloadAll: (List<VideoInfo>) -> Unit,
) : BottomSheetDialog(context) {
    private fun dp(value: Int) = (context.resources.displayMetrics.density * value).toInt()
    private val handler = Handler(Looper.getMainLooper())
    private val heading = TextView(context).apply { textSize = 19f }
    private val allButton = MaterialButton(context)
        .apply { setText(R.string.page_download_all) }
    private val allButtonTint = allButton.backgroundTintList
    private val allButtonTextColors = allButton.textColors
    private val allButtonSoftTint = ColorStateList.valueOf(
        MaterialColors.getColor(allButton, com.google.android.material.R.attr.colorSecondaryContainer)
    )
    private val allButtonSoftTextColors = ColorStateList.valueOf(
        MaterialColors.getColor(allButton, com.google.android.material.R.attr.colorOnSecondaryContainer)
    )
    private var videos = emptyList<VideoInfo>()
    private data class RowState(val id: String, val title: String, val format: String, val state: DownloadState)
    private var lastRows: List<RowState>? = null
    private val rows = Rows()
    private val refresh = object : Runnable {
        override fun run() {
            if (!isShowing) return
            videos = model.detectedVideosList.get()?.toList() ?: emptyList()
            val currentRows = videos.map { RowState(it.id, title(it), format(it), stateOf(it)) }
            if (currentRows != lastRows) {
                lastRows = currentRows
                heading.text = context.getString(R.string.page_download_heading, videos.size)
                allButton.isEnabled = currentRows.isNotEmpty()
                val allAlreadyAdded = currentRows.isNotEmpty() && currentRows.all {
                    it.state == DownloadState.ACTIVE || it.state == DownloadState.COMPLETED
                }
                allButton.setText(if (allAlreadyAdded) R.string.page_redownload_all else R.string.page_download_all)
                allButton.backgroundTintList = if (allAlreadyAdded) allButtonSoftTint else allButtonTint
                allButton.setTextColor(if (allAlreadyAdded) allButtonSoftTextColors else allButtonTextColors)
                rows.notifyDataSetChanged()
            }
            handler.postDelayed(this, 800)
        }
    }

    init {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                context.resources.displayMetrics.heightPixels / 2)
        }
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(allButton)
        content.addView(header)
        content.addView(RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = rows
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(content)
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        allButton.setOnClickListener {
            allButton.isEnabled = false
            downloadAll(videos.toList())
            dismiss()
        }
        setOnShowListener {
            lastRows = null
            val height = context.resources.displayMetrics.heightPixels / 2
            findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)?.let {
                it.layoutParams = it.layoutParams.apply { this.height = height }
            }
            behavior.peekHeight = height
            behavior.maxHeight = height
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            handler.post(refresh)
        }
    }

    override fun dismiss() {
        handler.removeCallbacks(refresh)
        super.dismiss()
    }

    private fun format(info: VideoInfo) = model.selectedFormats.get()?.get(info.id)
        ?: info.formats.allFormats().lastOrNull()?.format ?: ""

    private fun title(info: VideoInfo) = model.formatsTitles.get()?.get(info.id) ?: info.title

    private inner class Row(val container: LinearLayout) : RecyclerView.ViewHolder(container) {
        val title = TextView(context).apply {
            textSize = 16f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        val status = TextView(context).apply { textSize = 13f }
        val preview = MaterialButton(context)
            .apply { text = "▶"; contentDescription = context.getString(R.string.dialog_preview_video) }
        val download = MaterialButton(context).apply { setText(R.string.page_download_one) }
        init {
            container.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            container.gravity = Gravity.CENTER_VERTICAL
            container.setPadding(0, dp(12), 0, dp(12))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; addView(title); addView(status)
            }
            container.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(preview, LinearLayout.LayoutParams(dp(48), dp(48)))
            container.addView(download, LinearLayout.LayoutParams(dp(86), dp(48)))
        }
    }

    private inner class Rows : RecyclerView.Adapter<Row>() {
        override fun getItemCount() = videos.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Row(LinearLayout(context))
        override fun onBindViewHolder(holder: Row, position: Int) {
            val info = videos[position]
            holder.title.text = title(info)
            holder.title.setOnClickListener {
                val edit = EditText(context).apply { setText(title(info)); selectAll() }
                MaterialAlertDialogBuilder(context).setTitle(R.string.video_title_edit).setView(edit)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val names = model.formatsTitles.get().orEmpty().toMutableMap()
                        edit.text.toString().trim().takeIf { it.isNotEmpty() }?.let { names[info.id] = it }
                        model.formatsTitles.set(names)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            val state = lastRows?.getOrNull(position)?.state ?: stateOf(info)
            val label = when (state) {
                DownloadState.ACTIVE -> R.string.page_download_active
                DownloadState.COMPLETED -> R.string.page_download_completed
                DownloadState.PAUSED -> R.string.page_download_paused
                DownloadState.FAILED -> R.string.page_download_retry
                DownloadState.READY -> R.string.page_download_ready
            }
            holder.status.setText(label)
            holder.download.setText(when (state) {
                DownloadState.ACTIVE, DownloadState.COMPLETED -> R.string.page_download_copy
                DownloadState.FAILED -> R.string.page_download_retry
                DownloadState.PAUSED -> R.string.page_download_resume
                else -> R.string.page_download_one
            })
            holder.preview.setOnClickListener { listener.onPreviewVideo(info, format(info), false) }
            holder.download.setOnClickListener {
                if (state == DownloadState.PAUSED) resumeVideo(info)
                else listener.onDownloadVideo(info, format(info), title(info))
            }
        }
    }
}
