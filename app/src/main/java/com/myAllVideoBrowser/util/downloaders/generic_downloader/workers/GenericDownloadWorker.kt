package com.myAllVideoBrowser.util.downloaders.generic_downloader.workers

import android.content.Context
import android.util.Base64
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.google.gson.Gson
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.DownloaderActions
import com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyManager
import java.io.File
import java.io.IOException
import java.io.Serializable
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

interface DownloadWorkerListener {
    suspend fun onTaskFinished(taskId: String)
}

abstract class GenericDownloadWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams), DownloadWorkerListener {
    @Volatile
    private lateinit var continuation: Continuation<Result>
    private val fileDir: String = File(
        applicationContext.filesDir.absolutePath, FileUtil.FOLDER_NAME
    ).absolutePath

    @Volatile
    private var isDone: Boolean = false
    protected val downloadStages = com.myAllVideoBrowser.util.DownloadStageTimes()

    abstract fun finishWork(item: VideoTaskItem?)

    abstract fun handleAction(
        action: String, task: VideoTaskItem, headers: Map<String, String>, isFileRemove: Boolean
    )

    /**
     * Hook for subclasses to perform cleanup when the worker is stopped/cancelled.
     * This is needed because onStopped() is final in CoroutineWorker.
     */
    open fun onDownloadStopped() {
        // To be overridden by subclasses
    }

    open fun isQueuePaused(): Boolean = false
    open suspend fun beforeDownload(taskId: String) {}

    open fun fixFileName(fileName: String, isAudioOnlyExtract: Boolean): String {
        var currentFile = File(fileName)
        if (!currentFile.exists()) {
            if (isAudioOnlyExtract && currentFile.extension != "mp3") {
                currentFile = File(currentFile.parent, "${currentFile.nameWithoutExtension}.mp3")
                if (!currentFile.exists()) {
                    return currentFile.absolutePath
                }
            } else {
                return currentFile.absolutePath
            }
        }

        var counter = 1
        var fixedFileName: File
        var ext = File(fileName).extension
        if (isAudioOnlyExtract) {
            ext = "mp3"
        }
        do {
            fixedFileName =
                File(currentFile.parent, "${currentFile.nameWithoutExtension}_cp$counter.$ext")
            counter++
        } while (fixedFileName.exists())

        return fixedFileName.absolutePath
    }

    open fun getTaskFromInput(): VideoTaskItem {
        val url = inputData.getString(GenericDownloader.Constants.URL_KEY)
        val fileName =
            inputData.getString(GenericDownloader.Constants.FILENAME_KEY) ?: url.hashCode()
                .toString()
        val title = inputData.getString(GenericDownloader.Constants.TITLE_KEY)
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)

        return VideoTaskItem(url).apply {
            mId = taskId
            this.title = title
            this.fileName = fileName
            saveDir = fileDir
            filePath = File(saveDir).resolve(fileName).toString()
        }
    }

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        val action = inputData.getString(GenericDownloader.Constants.ACTION_KEY)
        if (taskId != null && (com.myAllVideoBrowser.util.RemovedDownloads.contains(taskId) ||
            com.myAllVideoBrowser.util.DownloadCancellation.contains(applicationContext, taskId))) return Result.success()
        if (taskId != null && isDownloadAction(action) &&
            !com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.enter(taskId, id.toString())) {
            AppLogger.download { "task=$taskId run=$id ignored obsolete worker" }
            return Result.success()
        }
        AppLogger.download { "task=$taskId run=$id started action=$action workAttempt=$runAttemptCount" }
        val runStarted = com.myAllVideoBrowser.util.DownloadClock.millis()
        var cpuLease: com.myAllVideoBrowser.util.DownloadWakeLock? = null
        downloadStages.enter("preparing")
        try {
        if (taskId != null && isDownloadAction(action)) beforeDownload(taskId)
        if (taskId != null && isDownloadAction(action)) cpuLease = com.myAllVideoBrowser.util.DownloadWakeLock.acquire(applicationContext, taskId)
        val result = suspendCancellableCoroutine<Result> { continuation ->
            setWorkContinuation(continuation)
            
            continuation.invokeOnCancellation {
                onDownloadStopped()
            }

            try {
                if (!ProxyManager.isProxyRunning()) {
                    AppLogger.d("Proxy process is not running.")
                } else {
                    AppLogger.d("Proxy process is running.")
                }

                val task = getTaskFromInput()
                val action = inputData.getString(GenericDownloader.Constants.ACTION_KEY)
                val isFileRemove =
                    inputData.getString(GenericDownloader.Constants.IS_FILE_REMOVE_KEY)
                        .toString() == "true"
                val headers = loadHeaders(task.mId)

                if (action.isNullOrBlank() || task.url == null) {
                    continuation.resumeWithException(IllegalArgumentException("ACTION or TASK is null"))
                    return@suspendCancellableCoroutine
                }

                val effectiveAction = if (isQueuePaused() && action in setOf(
                    DownloaderActions.DOWNLOAD, DownloaderActions.RESUME)) DownloaderActions.PAUSE else action
                handleAction(effectiveAction, task, headers, isFileRemove)
            } catch (e: IllegalArgumentException) {
                AppLogger.e("Invalid input: $e")
                continuation.resume(Result.failure())
            } catch (e: IOException) {
                AppLogger.e("Download error:- $e")
                continuation.resume(Result.failure())
            } catch (e: Throwable) {
                AppLogger.e("Unexpected error: $e")
                continuation.resume(Result.failure())
            }
        }

        afterDone()

        return result
        } catch (deferred: com.myAllVideoBrowser.util.DeferredDownloadStart) {
            AppLogger.download { "task=$taskId run=$id foreground=deferred workAttempt=$runAttemptCount" }
            return Result.retry()
        } finally {
            cpuLease?.close()
            AppLogger.download { "task=$taskId run=$id worker=settled ${downloadStages.summary()} stopped=$isStopped reason=$stopReason ${com.myAllVideoBrowser.util.DownloadDeviceState.snapshot(applicationContext)}" }
        }
    }

    private fun loadHeaders(taskId: String): Map<String, String> {
        val inpHeaders =
            GenericDownloader.getInstance()
                .loadHeadersStringFromSharedPreferences(applicationContext, taskId)
        return inpHeaders?.let {
            try {
                val decodedHeaders =
                    String(
                        Base64.decode(
                            GenericDownloader.getInstance().decompressString(it),
                            Base64.DEFAULT
                        )
                    )

                Gson().fromJson(decodedHeaders, Map::class.java) as Map<String, String>
            } catch (e: Throwable) {
                emptyMap()
            }
        } ?: emptyMap()
    }

    open suspend fun afterDone() {
        AppLogger.d("AFTER DONE ${inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)}")
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        if (taskId != null && isDownloadAction(inputData.getString(GenericDownloader.Constants.ACTION_KEY)) && ownsDownloadRun()) {
            onTaskFinished(taskId)
        }
    }

    protected fun ownsDownloadRun(): Boolean {
        val task = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY) ?: return false
        return !isStopped && !com.myAllVideoBrowser.util.DownloadCancellation.contains(applicationContext, task) &&
            com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner.owns(task, id.toString())
    }

    companion object {
        internal fun isDownloadAction(action: String?) = action == DownloaderActions.DOWNLOAD || action == DownloaderActions.RESUME
    }

    fun setDone() {
        isDone = true
    }

    // Finalization waits for a Room/Rx callback while holding the worker monitor.
    // Readers on that callback thread must use the volatile field, not that monitor.
    fun getDone(): Boolean {
        return isDone
    }

    @Synchronized
    fun getContinuation(): Continuation<Result> {
        return this.continuation
    }

    @Synchronized
    private fun setWorkContinuation(continuation: Continuation<Result>) {
        this.continuation = continuation
    }

    protected fun failWork(message: String) {
        AppLogger.e(message)
        try {
            if (!getDone()) {
                setDone()
                getContinuation().resume(Result.failure())
            }
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
        }
    }
}

// info field overrides infoLine for VideoTaskItem
class Progress(var currentBytes: Long, var totalBytes: Long, var info: String = "") :
    Serializable {
    override fun toString(): String {
        return "Progress{currentBytes=$currentBytes, totalBytes=$totalBytes, info=$info}"
    }
}
