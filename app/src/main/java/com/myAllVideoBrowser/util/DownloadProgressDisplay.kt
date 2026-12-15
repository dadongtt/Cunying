package com.myAllVideoBrowser.util

import android.content.Context
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState

/** Shared presentation for a download row and its notification. */
internal class DownloadProgressDisplay(
    private val state: Int,
    downloaded: Long,
    total: Long,
    isLive: Boolean,
    detail: String?,
) {
    private val downloadedBytes = downloaded.coerceAtLeast(0)
    private val totalBytes = if (isLive) 0L else total
    private val detail = detail.orEmpty().trim()

    val percent: Int?
        get() = if (totalBytes > 0 && (state == VideoTaskState.DOWNLOADING || state == VideoTaskState.PAUSE)) {
            (downloadedBytes.coerceAtMost(totalBytes).toDouble() / totalBytes * 100).toInt()
        } else null

    fun text(context: Context): String {
        if (state == VideoTaskState.DOWNLOADING) {
            val bytes = if (downloadedBytes > 0 || totalBytes > 0) bytesText(context)
                else context.getString(R.string.download_downloading)
            val extra = detail.substringAfter('\n', "").trim().ifBlank {
                if (detail.startsWith("ETA:")) detail else speed.find(detail)?.value.orEmpty()
            }
            return listOf(bytes, extra).filter(String::isNotBlank).joinToString(" · ")
        }

        if (state == VideoTaskState.PAUSE) {
            val paused = context.getString(R.string.download_paused)
            val status = detail.takeUnless { it.isBlank() || it.equals("Paused", ignoreCase = true) } ?: paused
            return if (downloadedBytes > 0 || totalBytes > 0) "$status · ${bytesText(context)}" else status
        }

        val label = when (state) {
            VideoTaskState.PREPARE -> R.string.download_preparing
            VideoTaskState.PENDING, VideoTaskState.ENQUEUE -> R.string.download_pending
            VideoTaskState.SUCCESS -> return context.getString(R.string.download_success)
            VideoTaskState.ERROR, VideoTaskState.ENOSPC -> R.string.download_error
            VideoTaskState.CANCELED -> return context.getString(R.string.download_canceled)
            VideoTaskState.CANCEL_CLEANUP -> R.string.download_cleanup_pending
            else -> R.string.download_pending
        }
        return detail.takeUnless { it.isBlank() || it == "ENQUEUED" || it == "Starting..." }
            ?: context.getString(label)
    }

    private fun bytesText(context: Context): String {
        val downloaded = FileUtil.getFileSizeReadable(downloadedBytes.toDouble())
        val amount = if (totalBytes > 0) "$downloaded / ${FileUtil.getFileSizeReadable(totalBytes.toDouble())}" else downloaded
        return context.getString(R.string.download_bytes_display, amount)
    }

    private companion object {
        val speed = Regex("""\d+(?:[.,]\d+)?\s*(?:[KMGT]i?)?B/s\b""", RegexOption.IGNORE_CASE)
    }
}
