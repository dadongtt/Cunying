package com.myAllVideoBrowser.util.downloaders

import android.content.Context
import android.content.Intent
import com.myAllVideoBrowser.data.local.VideoMetadataManager
import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.NotificationsHelper
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader
import dagger.android.DaggerBroadcastReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

class NotificationReceiver : DaggerBroadcastReceiver() {
    @Inject
    lateinit var progressRepository: ProgressRepository

    @Inject
    lateinit var fileUtil: FileUtil

    @Inject
    lateinit var notificationsHelper: NotificationsHelper

    @Inject
    lateinit var systemDownloadManager: SystemDownloadManager

    private val receiverScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        val taskId = intent.extras?.getString(TASK_ID)
        if (taskId.isNullOrEmpty()) {
            AppLogger.e("NotificationReceiver: taskId is null or empty")
            return
        }
        receiverScope.launch {
            val progressInfo = progressRepository.getProgressInfos().blockingFirst()
                .firstOrNull { it.id == taskId }

            AppLogger.d("-----------------------------------   $taskId  $progressInfo")

            if (progressInfo == null) {
                AppLogger.e("NotificationReceiver: progressInfo is null")
                if (intent.action == ACTION_CANCEL && com.myAllVideoBrowser.util.DownloadCancellation.contains(context, taskId)) {
                    handleCancel(context, null, VideoMetadataManager.getVideoInfo(taskId) ?: VideoInfo(id = taskId))
                    return@launch
                }
                notificationsHelper.hideNotification(taskId.hashCode())
                return@launch
            }

            val videoInfo = VideoMetadataManager.getVideoInfo(progressInfo.id)
                ?: if (intent.action == ACTION_CANCEL) VideoInfo(id = taskId) else null
            if (videoInfo == null) {
                AppLogger.e("NotificationReceiver: videoInfo is null")
                notificationsHelper.hideNotification(taskId.hashCode())
                return@launch
            }

            when (intent.action) {
                ACTION_PAUSE -> {
                    handlePause(context, videoInfo)
                }

                ACTION_RESUME -> {
                    handleResume(context, videoInfo)
                }

                ACTION_CANCEL -> {
                    handleCancel(context, progressInfo, videoInfo)
                }

                ACTION_STOP_AND_SAVE -> {
                    handleStopAndSave(context, progressInfo, videoInfo)
                }

                else -> {
                    AppLogger.d("ACTION NOT SUPPORTED ${intent.action}")
                }
            }
        }
    }

    private fun handleStopAndSave(context: Context, task: ProgressInfo, videoInfo: VideoInfo) {
        AppLogger.d("HANDLE STOP AND SAVE $task")
        systemDownloadManager.stopAndSaveDownload(context, videoInfo)
    }

    private fun handleCancel(context: Context, task: ProgressInfo?, videoInfo: VideoInfo) {
        AppLogger.d("HANDLE CANCEL $task")
        try {
            systemDownloadManager.cancelDownload(context, videoInfo, true)
            task?.let(progressRepository::deleteProgressInfo)
            com.myAllVideoBrowser.util.DownloadCancellation.complete(context, videoInfo.id)
        } catch (error: Exception) {
            val pendingCleanup = com.myAllVideoBrowser.util.RemovedDownloads.isCleanupPending(videoInfo.id)
            progressRepository.saveProgressInfo((task ?: ProgressInfo(id = videoInfo.id, title = "已取消任务")).copy(
                downloadStatus = if (pendingCleanup) com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.CANCEL_CLEANUP
                    else task?.downloadStatus ?: com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.ERROR,
                infoLine = if (pendingCleanup) com.myAllVideoBrowser.util.DownloadCancellation.message(error) else "取消未能完成：${error.message}"))
        }
    }

    private fun handleResume(context: Context, task: VideoInfo) {
        if (com.myAllVideoBrowser.util.DownloadCancellation.contains(context, task.id)) return
        AppLogger.d("HANDLE RESUME $task")
        systemDownloadManager.resumeDownload(context, task)
    }

    private fun handlePause(context: Context, task: VideoInfo) {
        AppLogger.d("HANDLE PAUSE $task")
        systemDownloadManager.pauseDownload(context, task)
    }

    companion object {
        const val TASK_ID = "TASK_ID"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_CANCEL = "ACTION_CANCEL"
        const val ACTION_STOP_AND_SAVE = "ACTION_STOP_AND_SAVE"
    }
}
