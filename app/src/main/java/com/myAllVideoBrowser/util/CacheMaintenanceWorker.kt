package com.myAllVideoBrowser.util

import android.content.Context
import androidx.core.content.edit
import androidx.work.*
import com.myAllVideoBrowser.data.local.VideoMetadataManager
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class CacheMaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    lateinit var progressRepository: com.myAllVideoBrowser.data.repository.ProgressRepository
    lateinit var systemDownloadManager: com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
    override suspend fun doWork(): Result = try {
        val cancellationsClean = cleanupCancellations(applicationContext, progressRepository, systemDownloadManager)
        val retained = AppCacheCleaner.retainedTaskIds(progressRepository.getProgressInfos().blockingFirst())
        val completedClean = AppCacheCleaner.cleanCompleted(applicationContext, retained)
        if (!inputData.getBoolean("quick", false)) {
            AppCacheCleaner.cleanOrphans(applicationContext, retained)
            AppCacheCleaner.cleanOrphanHeaders(applicationContext, retained)
            YtDlpCookieCache.current.cleanExpired()
            progressRepository.trimCompleted(keep = 50)
            MediaLibrary.prunePageDates()
            DiagnosticLog.prune()
        }
        if (cancellationsClean && completedClean) Result.success() else Result.retry()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        AppLogger.w("Cache maintenance postponed: ${error.javaClass.simpleName}")
        Result.retry()
    }
    companion object {
        suspend fun cleanupCancellations(context: Context,
            repository: com.myAllVideoBrowser.data.repository.ProgressRepository,
            manager: com.myAllVideoBrowser.util.downloaders.SystemDownloadManager): Boolean {
            var allClean = true
            for ((id, removeFile) in DownloadCancellation.pending(context)) {
                val row = repository.getProgressInfos().blockingFirst().find { it.id == id }
                try {
                    manager.cancelDownload(context, VideoMetadataManager.getVideoInfo(id) ?:
                        com.myAllVideoBrowser.data.local.room.entity.VideoInfo(id = id), removeFile)
                    repository.getProgressInfos().blockingFirst().find { it.id == id }?.let(repository::deleteProgressInfo)
                    DownloadCancellation.complete(context, id)
                    AppLogger.download("task=$id stage=cancel_cleanup complete automatic=true")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    allClean = false
                    row?.let { repository.saveProgressInfo(it.copy(
                        downloadStatus = com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState.CANCEL_CLEANUP,
                        infoLine = DownloadCancellation.message(error))) }
                }
            }
            return allClean
        }
        fun retryCancellation(context: Context, delaySeconds: Long = 5) {
            WorkManager.getInstance(context).enqueueUniqueWork("CANCELLED_DOWNLOAD_CLEANUP", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CacheMaintenanceWorker>().setInputData(workDataOf("quick" to true)).setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).build())
        }
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("SAFE_CACHE_MAINTENANCE",
                ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<CacheMaintenanceWorker>(1, TimeUnit.DAYS).build())
            WorkManager.getInstance(context).enqueueUniqueWork("STARTUP_CACHE_MAINTENANCE", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CacheMaintenanceWorker>().setInitialDelay(30, TimeUnit.SECONDS).build())
            if (DownloadCancellation.pending(context).isNotEmpty()) retryCancellation(context, 0)
        }
        private fun soon(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("COMPLETED_TEMP_CLEANUP", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<CacheMaintenanceWorker>().setInputData(workDataOf("quick" to true)).setInitialDelay(1, TimeUnit.SECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).build())
        }
        fun completed(context: Context, id: String) {
            context.getSharedPreferences("completed_temp_cleanup", 0).edit { putBoolean(id, true) }
            soon(context)
        }
    }
}
