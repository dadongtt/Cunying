package com.myAllVideoBrowser.util.downloaders.generic_downloader.workers

import android.content.Context
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.DownloadNotificationSession
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.NotificationsHelper
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.proxy_utils.CustomProxyController
import com.myAllVideoBrowser.util.proxy_utils.OkHttpProxyClient
import io.reactivex.rxjava3.disposables.Disposable
import javax.inject.Inject
import kotlinx.coroutines.launch

abstract class GenericDownloadWorkerWrapper(
    appContext: Context, workerParams: WorkerParameters
) : GenericDownloadWorker(appContext, workerParams) {
    @Inject
    lateinit var progressRepository: ProgressRepository

    @Inject
    lateinit var fileUtil: FileUtil

    @Inject
    lateinit var notificationsHelper: NotificationsHelper

    @Inject
    lateinit var proxyController: CustomProxyController

    @Inject
    lateinit var proxyOkHttpClient: OkHttpProxyClient

    @Inject
    lateinit var sharedPrefHelper: SharedPrefHelper
    override fun isQueuePaused(): Boolean = sharedPrefHelper.isDownloadQueuePaused()

    @Inject
    lateinit var systemDownloadManager: SystemDownloadManager

    private var disposable: Disposable? = null

    // Delay of showing final notification after setForegroundAsync(),
    // without it final notification not shown
    private val finalNotificationDelay = 2000L

    @Volatile
    private var isForegroundSet = false

    @Volatile
    private var lastForegroundUpdateTime = 0L

    override suspend fun beforeDownload(taskId: String) {
        if (!systemDownloadManager.isDownloadRequested(applicationContext, taskId, id.toString()))
            throw kotlinx.coroutines.CancellationException("Download request is no longer active")
        com.myAllVideoBrowser.util.DownloadNotificationSession.begin(taskId, id.toString())
        try {
            val task = getTaskFromInput().apply {
                taskState = VideoTaskState.PREPARE
                lineInfo = applicationContext.getString(R.string.download_preparing)
            }
            val notice = notificationsHelper.createNotificationBuilder(task)
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ForegroundInfo(notice.first, notice.second.build(), FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(notice.first, notice.second.build())
            setForeground(info) // Await service promotion BEFORE network/merge work starts.
            if (!systemDownloadManager.isDownloadRequested(applicationContext, taskId, id.toString()))
                throw kotlinx.coroutines.CancellationException("Download request changed during foreground promotion")
            isForegroundSet = true
            com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.update(taskId, id.toString()) {
                com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(applicationContext, taskId)
            }
            downloadStages.enter("download")
            lastForegroundUpdateTime = com.myAllVideoBrowser.util.DownloadClock.millis()
            AppLogger.download("task=$taskId run=$id foreground=ready ${com.myAllVideoBrowser.util.DownloadDeviceState.snapshot(applicationContext)}")
        } catch (error: Exception) {
            AppLogger.download("task=$taskId run=$id foreground=failed reason=${error.javaClass.simpleName}: ${error.message}")
            if (com.myAllVideoBrowser.util.DownloadStartDeferrals.restricted(error)) {
                if (!systemDownloadManager.deferServiceStart(applicationContext, taskId, id.toString()))
                    throw kotlinx.coroutines.CancellationException("Task paused or cancelled before foreground start", error)
                com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.update(taskId, id.toString()) {
                    progressRepository.getProgressInfos().blockingFirst().find { it.id == taskId }?.let {
                        if (com.myAllVideoBrowser.util.DownloadStartDeferrals.contains(applicationContext, taskId))
                            progressRepository.saveProgressInfo(it.copy(downloadStatus = VideoTaskState.PENDING,
                                infoLine = "等待系统允许后台下载，将自动接续；已完成分段保留"))
                    }
                }
                throw com.myAllVideoBrowser.util.DeferredDownloadStart(error)
            }
            if (error !is kotlinx.coroutines.CancellationException) {
                progressRepository.getProgressInfos().blockingFirst().find { it.id == taskId }?.let {
                    progressRepository.saveProgressInfo(it.copy(downloadStatus = VideoTaskState.ERROR, infoLine = "后台下载启动失败：${error.message}"))
                }
                onTaskFinished(taskId)
            }
            throw error
        }
    }

    override suspend fun afterDone() {
        super.afterDone()
        val finishedId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        if (finishedId != null && (com.myAllVideoBrowser.util.DownloadNotificationSession.isCurrent(finishedId, id.toString()) ||
            inputData.getString(GenericDownloader.Constants.ACTION_KEY) == GenericDownloader.DownloaderActions.STOP_SAVE_ACTION)) {
            val status = progressRepository.getProgressInfos().blockingFirst().find { it.id == finishedId }?.downloadStatus
            if (status == VideoTaskState.SUCCESS || status == VideoTaskState.CANCELED) hideNotifications(finishedId)
        }
        if (inputData.getString(GenericDownloader.Constants.ACTION_KEY) != GenericDownloader.DownloaderActions.STOP_SAVE_ACTION) return
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY) ?: return
        val saved = progressRepository.getProgressInfos().blockingFirst().any {
            it.id == taskId && it.downloadStatus == VideoTaskState.SUCCESS
        }
        if (saved) systemDownloadManager.onTaskFinished(taskId, true)
    }

    override suspend fun onTaskFinished(taskId: String) {
        com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.finish(taskId, id.toString()) {
        val progressInfo = progressRepository.getProgressInfos().blockingFirst()
            .firstOrNull { it.id == taskId }
        AppLogger.d("onTaskFinished ${inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)} \n---: $progressInfo")
        if (progressInfo != null && progressInfo.downloadStatus !in setOf(
                VideoTaskState.SUCCESS, VideoTaskState.ERROR, VideoTaskState.PAUSE,
                VideoTaskState.CANCELED, VideoTaskState.CANCEL_CLEANUP, VideoTaskState.ENOSPC
            )) {
            progressRepository.saveProgressInfo(progressInfo.copy(
                downloadStatus = VideoTaskState.ERROR,
                infoLine = "Download stopped before finalization; retry available"
            ))
        }
        systemDownloadManager.onTaskFinished(taskId, progressInfo?.downloadStatus == VideoTaskState.SUCCESS)
        }
    }

    fun showNotificationFinal(noticeId: Int, notification: NotificationCompat.Builder, state: Int) {
        if (state == VideoTaskState.SUCCESS || state == VideoTaskState.CANCELED) return
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY) ?: return
        val run = id.toString()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            kotlinx.coroutines.delay(finalNotificationDelay)
            if (!com.myAllVideoBrowser.util.DownloadNotificationSession.isCurrent(taskId, run) ||
                com.myAllVideoBrowser.util.DownloadCancellation.contains(applicationContext, taskId) ||
                com.myAllVideoBrowser.util.RemovedDownloads.contains(taskId)) return@launch
            val latest = progressRepository.getProgressInfos().blockingFirst().find { it.id == taskId }
            if (latest?.downloadStatus == state) notificationsHelper.showNotification(Pair(noticeId, notification))
        }
    }

    fun showLongRunningNotificationAsync(id: Int, notification: NotificationCompat.Builder) {
        if (getDone() || isStopped) return
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY) ?: return
        if (com.myAllVideoBrowser.util.DownloadCancellation.contains(applicationContext, taskId)) return
        val currentTime = com.myAllVideoBrowser.util.DownloadClock.millis()
        if (!isForegroundSet || (currentTime - lastForegroundUpdateTime > 20000)) {
            val foregroundInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(
                    id, // taskId.hashcode()
                    notification.build(), FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                ForegroundInfo(
                    id, // taskId.hashcode()
                    notification.build()
                )
            }
            setForegroundAsync(foregroundInfo).get(30, java.util.concurrent.TimeUnit.SECONDS)
            isForegroundSet = true
            lastForegroundUpdateTime = currentTime
        } else {
            notificationsHelper.showNotification(Pair(id, notification))
        }
    }

    protected fun reportSaving(task: VideoTaskItem) {
        val taskId = task.mId
        val run = id.toString()
        DownloadRunOwner.update(taskId, run) {
            if (!ownsDownloadRun()) return@update
            runCatching {
                val message = applicationContext.getString(R.string.download_saving)
                val row = progressRepository.getProgressInfos().blockingFirst().firstOrNull { it.id == taskId }
                if (row == null || row.downloadStatus !in setOf(
                        VideoTaskState.ENQUEUE, VideoTaskState.PENDING, VideoTaskState.PREPARE, VideoTaskState.DOWNLOADING,
                    )) return@runCatching
                progressRepository.saveProgressInfo(row.copy(downloadStatus = VideoTaskState.PREPARE, infoLine = message))
                if (DownloadNotificationSession.isCurrent(taskId, run)) {
                    val saving = task.clone().apply { taskState = VideoTaskState.PREPARE; lineInfo = message }
                    notificationsHelper.showNotification(notificationsHelper.createNotificationBuilder(saving))
                }
            }.onFailure { AppLogger.w("Could not show saving status: ${it.javaClass.simpleName}") }
        }
    }

    override fun handleAction(
        action: String, task: VideoTaskItem, headers: Map<String, String>, isFileRemove: Boolean
    ) {
        when (action) {
            GenericDownloader.DownloaderActions.DOWNLOAD -> {
                throw UnsupportedOperationException("Download action is not implemented")
            }

            GenericDownloader.DownloaderActions.CANCEL -> {
                throw UnsupportedOperationException("Download action is not implemented")
            }

            GenericDownloader.DownloaderActions.PAUSE -> {
                throw UnsupportedOperationException("Download action is not implemented")
            }

            GenericDownloader.DownloaderActions.RESUME -> {
                throw UnsupportedOperationException("Resume action is not implemented")
            }
        }
    }

    override fun finishWork(item: VideoTaskItem?) {
        setDone()
        disposable?.dispose()
    }

    fun hideNotifications(taskId: String) {
        notificationsHelper.hideNotification(taskId.hashCode())
        notificationsHelper.hideNotification(taskId.hashCode() + 1)
    }
}
