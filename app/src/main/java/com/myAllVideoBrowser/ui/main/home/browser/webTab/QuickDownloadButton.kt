package com.myAllVideoBrowser.ui.main.home.browser.webTab

import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel.DownloadState

data class QuickDownloadButton(
    val status: Status = Status.LOADING,
    val videoCount: Int = 0,
    val action: Status = Status.DETECTING,
) {
    enum class Status(val icon: Int, val description: Int, val downloadState: DownloadState? = null) {
        LOADING(R.drawable.more_horiz_24px, R.string.page_quick_download_loading),
        DETECTING(R.drawable.search_24px, R.string.page_detecting_video),
        EMPTY(R.drawable.refresh_24px, R.string.page_quick_download_empty_retry),
        READY(R.drawable.ic_download_24dp, R.string.page_floating_download_ready, DownloadState.READY),
        ACTIVE(R.drawable.downloading_24px, R.string.page_floating_download_active, DownloadState.ACTIVE),
        COMPLETED(R.drawable.done_24px, R.string.page_download_completed, DownloadState.COMPLETED),
        PAUSED(R.drawable.pause_circle_24px, R.string.page_download_paused, DownloadState.PAUSED),
        FAILED(R.drawable.error_outline_24px, R.string.page_quick_download_failed, DownloadState.FAILED),
    }

    companion object {
        private val downloadOrder = listOf(Status.READY, Status.FAILED, Status.PAUSED, Status.ACTIVE, Status.COMPLETED)

        fun resolve(pageLoading: Boolean, detecting: Boolean, videos: List<DownloadState>): QuickDownloadButton {
            val searching = pageLoading || (detecting && videos.isEmpty())
            val action = if (videos.isEmpty()) {
                if (searching) Status.DETECTING else Status.EMPTY
            } else {
                downloadOrder.first { status -> status.downloadState in videos }
            }
            val status = if (pageLoading) Status.LOADING else action
            return QuickDownloadButton(status, videos.size, action)
        }
    }
}
