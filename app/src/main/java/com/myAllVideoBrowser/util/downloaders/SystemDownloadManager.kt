package com.myAllVideoBrowser.util.downloaders

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.myAllVideoBrowser.data.local.VideoMetadataManager
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.downloaders.custom_downloader.CustomRegularDownloader
import com.myAllVideoBrowser.util.downloaders.generic_downloader.IDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SuperXDownloader
import com.myAllVideoBrowser.util.downloaders.youtubedl_downloader.YoutubeDlDownloader
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import com.myAllVideoBrowser.util.ContextUtils
import com.myAllVideoBrowser.util.Memory
import com.myAllVideoBrowser.util.DownloadHistory
import com.myAllVideoBrowser.util.AppCacheCleaner
import com.myAllVideoBrowser.util.MediaLibrary
import com.myAllVideoBrowser.util.RemovedDownloads
import com.myAllVideoBrowser.util.StorageLocations
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit

@Singleton
class SystemDownloadManager @Inject constructor(
    private val sharedPrefHelper: SharedPrefHelper,
    private val fileUtil: FileUtil
) : IDownloader {

    companion object {
        const val PENDING_EXT = ".PENDING"
        const val DOWNLOADING_EXT = ".DOWNLOADING"
        private const val HLS_REFRESH_USED = ".hls-source-refresh-used"
    }

    private fun getDownloader(videoInfo: VideoInfo): IDownloader {
        return when {
            videoInfo.isRegularDownload -> CustomRegularDownloader
            videoInfo.isDetectedBySuperX || com.myAllVideoBrowser.util.DownloadSource.useNativeHls(videoInfo) -> SuperXDownloader
            else -> YoutubeDlDownloader
        }
    }

    override fun startDownload(context: Context, videoInfo: VideoInfo) {
        if (RemovedDownloads.contains(videoInfo.id) || com.myAllVideoBrowser.util.DownloadCancellation.contains(context, videoInfo.id)) return
        AppLogger.d("SystemDownloadManager: startDownload ${videoInfo.id}")
        val directory = fileUtil.tmpDir.resolve(videoInfo.id)
        // Retire old policy markers when resuming tasks created by previous versions.
        directory.resolve(".hls-single-thread").delete()
        directory.resolve(".hls-wifi-recovery").delete()
        StorageLocations.remember(context, videoInfo.id, DownloadKind.of(videoInfo).key)
        VideoMetadataManager.saveVideoInfo(videoInfo.id, videoInfo)
        createFlagFile(videoInfo.id, PENDING_EXT)
        checkQueue(context)
    }

    @Synchronized override fun pauseDownload(context: Context, videoInfo: VideoInfo) {
        val deferred = com.myAllVideoBrowser.util.DownloadStartDeferrals.contains(context, videoInfo.id)
        com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(context, videoInfo.id)
        AppLogger.d("SystemDownloadManager: pauseDownload ${videoInfo.id}")
        com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController(
            fileUtil.tmpDir.resolve(videoInfo.id)).requestPause()
        if (deferred) WorkManager.getInstance(context).cancelUniqueWork(videoInfo.id).result.get()
        getDownloader(videoInfo).pauseDownload(context, videoInfo)
        removeFlagFiles(videoInfo.id)
        checkQueue(context)
    }

    override fun resumeDownload(context: Context, videoInfo: VideoInfo) {
        if (com.myAllVideoBrowser.util.DownloadCancellation.contains(context, videoInfo.id)) return
        AppLogger.d("SystemDownloadManager: resumeDownload ${videoInfo.id}")
        sharedPrefHelper.setDownloadQueuePaused(false)
        startDownload(context, videoInfo)
    }

    fun pauseQueue() { sharedPrefHelper.setDownloadQueuePaused(true) }

    @Synchronized fun isDownloadRequested(context: Context, taskId: String, run: String): Boolean =
        !sharedPrefHelper.isDownloadQueuePaused() && !RemovedDownloads.contains(taskId) &&
            !com.myAllVideoBrowser.util.DownloadCancellation.contains(context, taskId) &&
            com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.owns(taskId, run) &&
            getFlagFile(taskId, DOWNLOADING_EXT)?.isFile == true

    @Synchronized fun deferServiceStart(context: Context, taskId: String, run: String): Boolean {
        if (!isDownloadRequested(context, taskId, run)) return false
        com.myAllVideoBrowser.util.DownloadStartDeferrals.remember(context, taskId)
        return true
    }
    fun resumeQueue(context: Context) {
        sharedPrefHelper.setDownloadQueuePaused(false)
        checkQueue(context)
    }
    fun pauseAll(context: Context, videos: List<VideoInfo>) {
        pauseQueue()
        // Signal every running task before queuing control workers; do not start the next pending task.
        videos.forEach { video ->
            runCatching {
                com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController(
                    fileUtil.tmpDir.resolve(video.id)).requestPause()
            }
        }
        videos.forEach { pauseDownload(context, it) }
    }

    fun canRunAutomaticRecovery(context: Context): Boolean =
        !sharedPrefHelper.isDownloadQueuePaused() && DownloadNetwork.available(context)

    fun claimSourceRefresh(taskId: String): Boolean {
        val directory = fileUtil.tmpDir.resolve(taskId)
        directory.mkdirs()
        if (!directory.resolve(HLS_REFRESH_USED).createNewFile()) return false
        return true
    }

    suspend fun retryDownload(context: Context, videoInfo: VideoInfo,
        automatic: Boolean = false) {
        if (com.myAllVideoBrowser.util.DownloadCancellation.contains(context, videoInfo.id)) return
        AppLogger.download { "task=${videoInfo.id} stage=retry mode=reconnect automatic=$automatic" }
        if (!automatic) sharedPrefHelper.setDownloadQueuePaused(false)
        WorkManager.getInstance(context).cancelUniqueWork(videoInfo.id).result.get()
        com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.cancelFfmpegTaskById(videoInfo.id)
        val directory = fileUtil.tmpDir.resolve(videoInfo.id)
        com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks.withTask(directory.absolutePath) {
            removeFlagFiles(videoInfo.id)
            startDownload(context, videoInfo)
        }
    }

    /** Retire the old worker and its request state before creating an independent fresh task. */
    suspend fun retireForFreshDownload(context: Context, old: VideoInfo) {
        sharedPrefHelper.setDownloadQueuePaused(false)
        val directory = fileUtil.tmpDir.resolve(old.id)
        runCatching { com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController(directory).requestCancel() }
        WorkManager.getInstance(context).cancelUniqueWork(old.id).result.get()
        com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.cancelFfmpegTaskById(old.id)
        com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks.withTask(directory.absolutePath) {
            require(directory.canonicalFile.parentFile == fileUtil.tmpDir.canonicalFile)
            synchronized(fileUtil) { StorageLocations.discardInterruptedSave(context, old.id) }
            if (directory.exists() && !directory.deleteRecursively()) error("无法清理旧任务的临时分段，请稍后重试")
            com.myAllVideoBrowser.util.RemovedDownloads.mark(old.id)
            com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.getInstance()
                .deleteHeadersStringFromSharedPreferences(context, old.id)
            removeFlagFiles(old.id)
            VideoMetadataManager.deleteVideoInfo(old.id)
        }
    }

    suspend fun replaceDownload(context: Context, fresh: VideoInfo, clearPartial: Boolean,
        automatic: Boolean = false) {
        if (!automatic) sharedPrefHelper.setDownloadQueuePaused(false)
        WorkManager.getInstance(context).cancelUniqueWork(fresh.id).result.get()
        com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.cancelFfmpegTaskById(fresh.id)
        val directory = fileUtil.tmpDir.resolve(fresh.id)
        com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks.withTask(directory.absolutePath) {
            require(directory.canonicalFile.parentFile == fileUtil.tmpDir.canonicalFile)
            if (clearPartial) {
                synchronized(fileUtil) { StorageLocations.discardInterruptedSave(context, fresh.id) }
                check(!directory.exists() || directory.deleteRecursively()) { "未能清理旧断点，未启动重新下载" }
            }
            removeFlagFiles(fresh.id)
            startDownload(context, fresh)
        }
    }

    suspend fun discardPartial(context: Context, id: String): Long {
        check(!com.myAllVideoBrowser.util.DownloadCancellation.contains(context, id)) { "此任务已取消，正在清理" }
        WorkManager.getInstance(context).cancelUniqueWork(id).result.get()
        com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.cancelFfmpegTaskById(id)
        var removed = 0L
        com.myAllVideoBrowser.util.AppCacheCleaner.temporaryRoots(context).forEach { root ->
            val directory = File(root, id)
            com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks.withTask(directory.absolutePath) {
                if (directory.exists()) removed += com.myAllVideoBrowser.util.CacheFileSafety.removeChecked(root, directory)
                for (marker in listOf(File(root, "$id.PENDING"), File(root, "$id.DOWNLOADING")))
                    check(!marker.exists() || marker.delete()) { "任务标记未清理" }
            }
        }
        return removed
    }

    override fun cancelDownload(context: Context, videoInfo: VideoInfo, removeFile: Boolean) {
        AppLogger.d("SystemDownloadManager: cancelDownload ${videoInfo.id}")
        val taskId = videoInfo.id
        com.myAllVideoBrowser.util.DownloadCancellation.begin(context, taskId, removeFile)
        com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(context, taskId)
        com.myAllVideoBrowser.util.DownloadNotificationSession.retire(taskId)
        val cleanupStarted = com.myAllVideoBrowser.util.DownloadClock.millis()
        AppLogger.download("task=$taskId stage=cancel_cleanup start removeFile=$removeFile")
        synchronized(this) {
            RemovedDownloads.mark(taskId)
            removeFlagFiles(taskId)
        }
        try {
            runCatching { FileBasedDownloadController(fileUtil.tmpDir.resolve(taskId)).requestCancel() }
            WorkManager.getInstance(context).cancelUniqueWork(taskId).result.get()
            GenericDownloader.cancelFfmpegTaskById(taskId)
            if (removeFile) {
                runBlocking { removeTemporaryTaskFiles(context, taskId) }
                synchronized(fileUtil) {
                    StorageLocations.discardInterruptedSave(context, taskId)
                    MediaLibrary.findTask(taskId)?.let { saved ->
                        check(fileUtil.deleteMedia(context, android.net.Uri.parse(saved.uri))) {
                            "原文件未删除，将自动重试清理"
                        }
                    }
                }
            }
            VideoMetadataManager.deleteVideoInfo(taskId)
            GenericDownloader.getInstance().deleteHeadersStringFromSharedPreferences(context, taskId)
        } catch (error: Exception) {
            AppLogger.download("task=$taskId stage=cancel_cleanup pending elapsedMs=${com.myAllVideoBrowser.util.DownloadClock.millis()-cleanupStarted} error=${error.javaClass.simpleName}: ${error.message}")
            com.myAllVideoBrowser.util.NotificationsHelper(context).showCleanupPending(taskId, com.myAllVideoBrowser.util.DownloadCancellation.message(error))
            com.myAllVideoBrowser.util.CacheMaintenanceWorker.retryCancellation(context)
            throw error
        }
        com.myAllVideoBrowser.util.NotificationsHelper(context).hideNotification(taskId.hashCode())
        AppLogger.download("task=$taskId stage=cancel_cleanup files_removed elapsedMs=${com.myAllVideoBrowser.util.DownloadClock.millis()-cleanupStarted}")
        checkQueue(context)
    }

    private suspend fun removeTemporaryTaskFiles(context: Context, taskId: String) {
        val roots = (listOf(fileUtil.tmpDir) + AppCacheCleaner.temporaryRoots(context)).map { it.canonicalFile }.distinct()
        for (root in roots) {
            val directory = root.resolve(taskId)
            require(directory.canonicalFile.parentFile == root.canonicalFile)
            SegmentTaskLocks.withTask(directory.absolutePath) {
                if (directory.exists()) com.myAllVideoBrowser.util.CacheFileSafety.removeChecked(root, directory)
            }
            for (suffix in listOf(PENDING_EXT, DOWNLOADING_EXT)) {
                val marker = root.resolve(taskId + suffix)
                check(!marker.exists() || marker.delete()) { "任务标记未清理，请重试删除" }
            }
        }
    }

    override fun stopAndSaveDownload(context: Context, videoInfo: VideoInfo) {
        AppLogger.d("SystemDownloadManager: stopAndSave ${videoInfo.id}")
        getDownloader(videoInfo).stopAndSaveDownload(context, videoInfo)
        removeFlagFiles(videoInfo.id)
        checkQueue(context)
    }

    override fun isWorkScheduled(context: Context, workId: String): Boolean {
        return getFlagFile(workId, DOWNLOADING_EXT)?.exists() == true ||
                getFlagFile(workId, PENDING_EXT)?.exists() == true
    }

    @Synchronized
    fun checkQueue(context: Context) {
        if (sharedPrefHelper.isDownloadQueuePaused()) return
        val tmpDir = fileUtil.tmpDir
        if (!tmpDir.exists()) tmpDir.mkdirs()

        // Recover slots left behind when Android terminated a worker or the process.
        tmpDir.listFiles { _, name -> name.endsWith(DOWNLOADING_EXT) }.orEmpty().forEach { flag ->
            val id = flag.name.removeSuffix(DOWNLOADING_EXT)
            if (com.myAllVideoBrowser.util.DownloadStartDeferrals.contains(context, id) &&
                com.myAllVideoBrowser.util.DownloadDeviceState.isForeground()) {
                // A visible Activity provides a fresh opportunity to promote the retained task.
                WorkManager.getInstance(context).cancelUniqueWork(id).result.get()
                if (flag.renameTo(File(tmpDir, id + PENDING_EXT)))
                    AppLogger.download("task=$id foreground=resume_deferred")
            }
            if (!com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.isWorkScheduled(context, id)) {
                if (VideoMetadataManager.getVideoInfo(id) != null) flag.renameTo(File(tmpDir, id + PENDING_EXT))
                else {
                    flag.delete()
                    com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(context, id)
                }
            }
        }

        val downloadingFiles =
            tmpDir.listFiles { _, name -> name.endsWith(DOWNLOADING_EXT) } ?: emptyArray()
        val maxSimultaneous = sharedPrefHelper.getMaxSimultaneousDownloads()

        AppLogger.d("SystemDownloadManager: checkQueue. Active: ${downloadingFiles.size}, Max: $maxSimultaneous")

        if (downloadingFiles.size < maxSimultaneous) {
            if (Memory.isMemoryCritical(context)) {
                AppLogger.w("SystemDownloadManager: Memory is critical. Postponing queue.")
                return
            }

            val pendingFiles =
                tmpDir.listFiles { _, name -> name.endsWith(PENDING_EXT) } ?: emptyArray()
            pendingFiles.sortBy { it.lastModified() }

            var slotsAvailable = maxSimultaneous - downloadingFiles.size
            for (pendingFile in pendingFiles) {
                if (slotsAvailable == 0 || sharedPrefHelper.isDownloadQueuePaused()) return
                val taskId = pendingFile.name.removeSuffix(PENDING_EXT)
                if (com.myAllVideoBrowser.util.RemovedDownloads.contains(taskId) ||
                    com.myAllVideoBrowser.util.DownloadCancellation.contains(context, taskId)) continue
                val videoInfo = VideoMetadataManager.getVideoInfo(taskId)

                if (videoInfo != null) {
                    val downloadingFile = File(tmpDir, taskId + DOWNLOADING_EXT)
                    if (pendingFile.renameTo(downloadingFile)) {
                        slotsAvailable--
                        AppLogger.d("SystemDownloadManager: Starting queued task $taskId $downloadingFile")
                        getDownloader(videoInfo).startDownload(context, videoInfo)
                    }
                } else {
                    AppLogger.w("SystemDownloadManager: VideoInfo not found for taskId $taskId")
                    pendingFile.delete()
                    com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(context, taskId)
                }
            }
        }
    }

    fun onTaskFinished(taskId: String, isSuccess: Boolean) {
        val context = ContextUtils.getApplicationContext()
        com.myAllVideoBrowser.util.DownloadStartDeferrals.clear(context, taskId)

        AppLogger.d("SystemDownloadManager: task finished $taskId")
        if (isSuccess && !com.myAllVideoBrowser.util.DownloadCancellation.contains(context, taskId)) {
            VideoMetadataManager.getVideoInfo(taskId)?.let { DownloadHistory.record(it) }
            VideoMetadataManager.deleteVideoInfo(taskId)
            com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.getInstance()
                .deleteHeadersStringFromSharedPreferences(context, taskId)
            com.myAllVideoBrowser.util.CacheMaintenanceWorker.completed(context, taskId)
        }
        removeFlagFiles(taskId)
        val queueRequest = OneTimeWorkRequestBuilder<QueueWorker>()
            .setInitialDelay(500, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "SYSTEM_DOWNLOAD_QUEUE_CHECK",
            ExistingWorkPolicy.REPLACE,
            queueRequest
        )
    }

    private fun getFlagFile(taskId: String, extension: String): File? {
        return try {
            File(fileUtil.tmpDir, taskId + extension)
        } catch (e: Throwable) {
            AppLogger.e("$e.message")
            null
        }
    }

    private fun removeFlagFiles(taskId: String) {
        try {
            File(fileUtil.tmpDir, taskId + PENDING_EXT).delete()
        } catch (e: Throwable) {
            AppLogger.e("$e.message")
        }
        try {
            File(fileUtil.tmpDir, taskId + DOWNLOADING_EXT).delete()
        } catch (e: Throwable) {
            AppLogger.e("$e.message")
        }
    }


    private fun createFlagFile(taskId: String, extension: String) {
        try {
            removeFlagFiles(taskId)
            val file = File(fileUtil.tmpDir, taskId + extension)
            file.createNewFile()
        } catch (e: Throwable) {
            AppLogger.e("Error creating flag file: ${e.message}")
            throw java.io.IOException("无法创建下载任务，请检查存储空间", e)
        }
    }
}
