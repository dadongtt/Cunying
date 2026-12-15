package com.myAllVideoBrowser.util.downloaders.youtubedl_downloader

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.core.net.toUri
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.myAllVideoBrowser.data.local.model.Proxy
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.util.CookieUtils
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.generic_downloader.workers.GenericDownloadWorkerWrapper
import com.google.gson.Gson
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.Memory
import com.myAllVideoBrowser.util.DownloadSource
import com.myAllVideoBrowser.util.StorageLocations
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class YoutubeDlDownloaderWorker(appContext: Context, workerParams: WorkerParameters) :
    GenericDownloadWorkerWrapper(appContext, workerParams) {
    companion object {
        var isCanceled = false

        @Volatile
        var stopAndSavedIds = mutableSetOf<String>()

        const val DOWNLOAD_FILENAME_KEY = "download_filename"
        const val IS_FINISHED_DOWNLOAD_ACTION_KEY = "action"
        private const val UPDATE_INTERVAL = 2000
    }

    private lateinit var tmpFile: File
    private var isLiveCounter: Int = 0
    private var isDownloadOk: Boolean = false
    private var monitorProcessDisposable: Disposable? = null
    private var stallWatchdog: Disposable? = null
    private val lastDownloadActivity = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
    private var progressCached = 0
    private var downloadJobDisposable: Disposable? = null

    override fun onDownloadStopped() {
        downloadJobDisposable?.dispose()
        inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)?.let { taskId ->
            runCatching { YoutubeDL.getInstance().destroyProcessById(taskId) }
        }
    }
    private var cookieFile: File? = null
    private var lastTmpDirSize = 0L

    @Volatile
    var time = 0L

    override suspend fun afterDone() {
        super.afterDone()
        monitorProcessDisposable?.dispose()
        stallWatchdog?.dispose()
    }

    override fun handleAction(
        action: String, task: VideoTaskItem, headers: Map<String, String>, isFileRemove: Boolean
    ) {
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        if (taskId == null) {
            AppLogger.e("TaskID IS NULL")
            getContinuation().resume(Result.failure())
        }

        when (action) {
            GenericDownloader.DownloaderActions.DOWNLOAD -> {
                isCanceled = false
                stopAndSavedIds.remove(taskId)
                startDownload(task)
            }

            GenericDownloader.DownloaderActions.CANCEL -> {
                isCanceled = true
                stopAndSavedIds.remove(taskId)
                cancelDownload(task)
            }

            GenericDownloader.DownloaderActions.PAUSE -> {
                isCanceled = false
                stopAndSavedIds.remove(taskId)
                pauseDownload(task)
            }

            GenericDownloader.DownloaderActions.RESUME -> {
                stopAndSavedIds.remove(taskId)
                isCanceled = false
                resumeDownload(task)
            }

            GenericDownloader.DownloaderActions.STOP_SAVE_ACTION -> {
                stopAndSavedIds.add(taskId!!)
                stopAndSave(task)
            }
        }
    }

    private fun stopAndSave(task: VideoTaskItem) {
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)

        if (taskId != null) {
            YoutubeDL.getInstance().destroyProcessById(taskId)

            destroyChildProcesses()

            val partsFolder = fileUtil.tmpDir.resolve(taskId)
            val firstPart = partsFolder.listFiles()?.firstOrNull()

            val dist = File(fileUtil.folderDir.absolutePath, "${task.title}.mp4")

            if (firstPart != null && firstPart.exists()) {
                try {
                    val data = notificationsHelper.createNotificationBuilder(task.also {
                        it.taskState =
                            VideoTaskState.PREPARE
                        it.lineInfo = applicationContext.getString(R.string.download_saving)
                    })
                    showLongRunningNotificationAsync(data.first, data.second)
                    val saveError = fileUtil.saveDownloadedMedia(applicationContext, firstPart.toUri(), dist.toUri(), taskId, id.toString())
                    if (saveError == null) {
                        task.also {
                            it.taskState =
                                VideoTaskState.SUCCESS
                            it.lineInfo = applicationContext.getString(R.string.download_success)
                        }
                        finishWork(task)
                    } else {
                        task.also {
                            it.taskState =
                                VideoTaskState.ERROR
                            it.errorMessage = "保存失败：$saveError"
                            it.lineInfo = it.errorMessage
                        }
                        finishWork(task)
                    }
                } catch (e: Throwable) {
                    finishWork(task.also { it.taskState = VideoTaskState.ERROR })
                }
            } else {
                finishWork(task.also { it.taskState = VideoTaskState.ERROR })
            }
        }
    }

    @SuppressLint("CheckResult")
    private fun startDownload(
        task: VideoTaskItem, isContinue: Boolean = false
    ) {
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY) ?: run {
            failWork("YoutubeDlDownloaderWorker: TASK_ID_KEY is missing")
            return
        }

        val vFormat = deserializeVideoFormat(taskId)

        /** URL FROM INPUT NOT FROM FORMAT BECAUSE FORMAT URL MAY NOT BE APPROPRIATE IN SOME CASES,
        FOR EXAMPLE SOUND SEPARATE FROM FORMAT IN MASTER LIST
         **/
        val url = DownloadSource.resolve(
            inputData.getString(GenericDownloader.Constants.URL_KEY),
            inputData.getString(GenericDownloader.Constants.ORIGIN_KEY),
            vFormat.url, vFormat.manifestUrl
        ) ?: run {
            failWork("YoutubeDlDownloaderWorker: media URL is missing")
            return
        }

        AppLogger.d("Start download dl:  ${vFormat.formatId} $url $task")

        val taskTitle = task.title

        hideNotifications(taskId)

        val workDirectory = runCatching { File(fileUtil.tmpDir, taskId) }.getOrNull()
        if (workDirectory == null ||
            !runCatching { workDirectory.isDirectory || workDirectory.mkdir() || workDirectory.isDirectory }
                .getOrDefault(false)
        ) {
            finishStorageError(task, applicationContext.getString(R.string.download_storage_unavailable))
            return
        }
        tmpFile = workDirectory
        val kind = if (inputData.getBoolean(GenericDownloader.Constants.IS_AUDIO_ONLY_EXTRACT, false)) {
            StorageLocations.AUDIO
        } else {
            StorageLocations.VIDEO
        }
        val storageError = temporaryStorageError() ?: run {
            val saveTree = StorageLocations.taskTree(applicationContext, taskId, kind)
            if (saveTree == null) {
                val destination = StorageLocations.taskDefaultFolder(applicationContext, taskId) ?: fileUtil.folderDir
                fileUtil.downloadStorageError(applicationContext, destination)
            } else {
                val canWrite = runCatching {
                    applicationContext.contentResolver.persistedUriPermissions.any {
                        it.uri == saveTree && it.isWritePermission
                    }
                }.getOrDefault(false)
                if (canWrite) null else applicationContext.getString(R.string.download_storage_grant_lost)
            }
        }
        if (storageError != null) {
            finishStorageError(task, storageError)
            return
        }

        val request = YoutubeDLRequest(url)

        cookieFile = CookieUtils.addCookiesToRequest(
            url, request, inputData.getString(GenericDownloader.Constants.ORIGIN_KEY)
        )

        // Monitoring for LIVE stream downloading (youtubedlp doesn't show progress on live streams)
        monitorDownloadProcess(taskId, task)
        if (!inputData.getBoolean(GenericDownloader.Constants.IS_LIVE, false)) {
            lastDownloadActivity.set(System.nanoTime())
            var previousSize = -1L
            stallWatchdog = Observable.interval(5, 5, TimeUnit.SECONDS).subscribeOn(Schedulers.io())
                .subscribe({
                    if (getDone()) return@subscribe
                    val size = FileUtil.calculateFolderSize(tmpFile)
                    if (size != previousSize) {
                        previousSize = size
                        lastDownloadActivity.set(System.nanoTime())
                    }
                    if (System.nanoTime() - lastDownloadActivity.get() > TimeUnit.MINUTES.toNanos(3)) {
                        runCatching { YoutubeDL.getInstance().destroyProcessById(taskId) }
                        finishWork(task.also {
                            it.taskState = VideoTaskState.ERROR
                            it.errorMessage = "下载连续 3 分钟没有进展，已停止并保留临时数据，可重试。"
                        })
                    }
                }, { error -> AppLogger.w("Download monitor: ${error.message}") })
        }

        configureYoutubedlRequest(request, vFormat, taskTitle, isContinue, DownloadSource.isManifest(url))

        task.setIsLive(inputData.getBoolean(GenericDownloader.Constants.IS_LIVE, false))
        showProgress(taskId, taskTitle, task.apply { taskState = VideoTaskState.PREPARE }, "", tmpFile)
        saveProgress(
            taskId,
            line = LineInfo(
                taskId,
                0.0,
                0.0,
                sourceLine = applicationContext.getString(R.string.download_started)
            ),
            task.also { it.taskState = VideoTaskState.DOWNLOADING }).blockingFirst(Unit)

        downloadJobDisposable?.dispose()

        startDownloadProcess(url, request, task, taskId)
    }

    private fun resumeDownload(task: VideoTaskItem) {
        startDownload(task, true)
    }

    private fun pauseDownload(task: VideoTaskItem) {
        if (getDone()) return

        val id = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        if (id != null) {
            YoutubeDL.getInstance().destroyProcessById(id)

            WorkManager.getInstance(applicationContext).cancelAllWorkByTag(id)

            if (task.taskState != VideoTaskState.DOWNLOADING) {
                finishWork(task.also {
                    it.mId = id.toString()
                    it.taskState = VideoTaskState.PAUSE
                })
            }
        }
    }

    private fun cancelDownload(task: VideoTaskItem) {
        val taskId = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        val isFileRemove =
            inputData.getBoolean(GenericDownloader.Constants.IS_FILE_REMOVE_KEY, false)

        if (taskId != null) {
            val isLive = inputData.getBoolean(GenericDownloader.Constants.IS_LIVE, false)

            YoutubeDL.getInstance().destroyProcessById(taskId)
            if (isLive) {
                destroyChildProcesses()
            }

            val fileToRemove = File("${fileUtil.tmpDir}/$taskId")

            if (isFileRemove) {
                fileToRemove.deleteRecursively()
            }

            if (task.taskState != VideoTaskState.DOWNLOADING) {
                finishWork(task.also {
                    it.mId = taskId.toString()
                    it.taskState = VideoTaskState.CANCELED
                })
            }
        }
    }

    @SuppressLint("CheckResult")
    private fun startDownloadProcess(
        url: String,
        request: YoutubeDLRequest,
        task: VideoTaskItem,
        taskId: String,
    ) {
        downloadJobDisposable = Observable.fromCallable<YoutubeDLResponse> {
            com.myAllVideoBrowser.util.YtDlpEngine.use(applicationContext) {
            YoutubeDL.getInstance().execute(request, taskId) { pr, _, line ->
                lastDownloadActivity.set(System.nanoTime())
                if (Memory.isMemoryCritical(applicationContext)) {
                    handleOomError(taskId)
                    finishWork(task.also {
                        it.mId = taskId
                        it.taskState = VideoTaskState.ERROR
                        it.errorMessage =
                            "${applicationContext.getString(R.string.download_error)} OOM error"
                    })
                    return@execute
                }

                if (line.contains(Regex("""\[download] {3}\d+"""))) {
                    isDownloadOk = true
                }

                val lineInfo: LineInfo? = try {
                    parseInfoFromLine(line)
                } catch (e: Throwable) {
                    null
                }

                progressCached = pr.toInt()

                val merging = line.startsWith("[Merger]")
                if (!merging && task.taskState == VideoTaskState.PREPARE && !line.startsWith("[download]")) return@execute
                if ((merging || Date().time - time > UPDATE_INTERVAL) && !getDone()) {
                    time = Date().time

                    val currentLine = if (merging) LineInfo("merge", 0.0, 0.0,
                        sourceLine = applicationContext.getString(R.string.download_merging)) else lineInfo
                    val totalBytes = currentLine?.total?.toLong()?.coerceAtLeast(0) ?: 0L
                    val downloadBytes = (totalBytes * (pr / 100.0)).toLong().coerceAtLeast(0)
                    task.also {
                        it.totalSize = totalBytes
                        it.downloadSize = downloadBytes
                        it.taskState = if (merging) VideoTaskState.PREPARE else VideoTaskState.DOWNLOADING
                    }

                    saveProgress(
                        taskId, currentLine, task
                    ).blockingFirst(Unit)
                    showProgress(
                        taskId, task.title, task, currentLine?.sourceLine ?: line, tmpFile
                    )

                    val storageError = temporaryStorageError()
                    if (storageError != null) {
                        finishStorageError(task, storageError, stopProcess = true)
                        return@execute
                    }
                }
            }
            }
        }.doOnError {
            handleError(taskId, url, progressCached, it, task.title)
        }.onErrorComplete().subscribe { dlResponse ->
            if (getDone()) return@subscribe
            try {
            // Seems like youtube-dlp has a bug and sometimes skip removing already merged fragments
            val list = tmpFile.listFiles()
            val finalFile = if (!list.isNullOrEmpty()) {
                tmpFile.walkTopDown()
                    .filter {
                        it.isFile && it.extension.equals(
                            "mp4",
                            ignoreCase = true
                        ) || it.isFile && it.extension.equals("mp3", ignoreCase = true)
                    }
                    .firstOrNull()
            } else {
                null
            }
            if (dlResponse.exitCode == 0 && finalFile != null) {
                if (!inputData.getBoolean(GenericDownloader.Constants.IS_LIVE, false)) {
                    com.myAllVideoBrowser.util.MediaOutputVerifier.verify(finalFile,
                        inputData.getLong(GenericDownloader.Constants.DURATION,
                            deserializeVideoFormat(taskId).duration ?: 0L))
                }
                val isAudioOnlyExtract =
                    inputData.getBoolean(GenericDownloader.Constants.IS_AUDIO_ONLY_EXTRACT, false)

                val destinationFile = fileUtil.folderDir.resolve(finalFile.name).let {
                    fixFileName(it.absolutePath, isAudioOnlyExtract)
                }.let {
                    File(it)
                }
                reportSaving(task)
                val saveError = fileUtil.saveDownloadedMedia(
                    this@YoutubeDlDownloaderWorker.applicationContext,
                    Uri.fromFile(finalFile),
                    Uri.fromFile(destinationFile), taskId, id.toString()
                )

                val moved = saveError == null
                if (moved) {
                    tmpFile.deleteRecursively()
                }
                finishWork(VideoTaskItem(url).also { f ->
                    f.fileName = finalFile.name
                    f.errorCode = if (moved) 0 else 1
                    f.taskState = if (moved) VideoTaskState.SUCCESS else VideoTaskState.ERROR
                    if (saveError != null) f.errorMessage = "保存失败：$saveError"
                })
            } else {
                val fixedList = tmpFile.listFiles()?.filter { !it.name.contains("part") }
                fixedList?.firstOrNull().let {
                    finishWork(VideoTaskItem(url).also { f ->
                        if (it != null) {
                            f.fileName = it.name
                        }
                        f.errorCode = 1
                        f.taskState = VideoTaskState.ERROR
                    })
                }
            }
            } catch (error: Throwable) {
                finishWork(task.also {
                    it.taskState = VideoTaskState.ERROR
                    it.errorMessage = "保存或封装失败：${error.message}"
                })
            }
        }
    }

    private fun configureYoutubedlRequest(
        request: YoutubeDLRequest, vFormat: VideoFormatEntity, fileName: String, isContinue: Boolean,
        directManifest: Boolean
    ) {
        val isLive = inputData.getBoolean(GenericDownloader.Constants.IS_LIVE, false)
        // disable logs for live stream to prevent OOM error
        if (isLive) {
            request.addOption("--quiet")
        }

        request.addOption("--no-warnings")
        request.addOption("--no-playlist")
        request.addOption("--newline")
        request.addOption("--progress-delta", "2")

        request.addOption("--progress")
        request.addOption("--socket-timeout", "30")
        request.addOption("--retries", "10")
        request.addOption("--fragment-retries", "10")
        request.addOption("--retry-sleep", "fragment:exp=1:20")
        request.addOption("--abort-on-unavailable-fragments")

        if (sharedPrefHelper.getIsDownloadSubtitles()) {
            request.addOption("--write-sub")
            request.addOption("--write-auto-sub")
            request.addOption("--embed-subs")
            request.addOption("--convert-subs", "srt")
            request.addOption("--ignore-errors")

            val deviceLanguage = Locale.getDefault().language
            request.addOption("--sub-langs", "$deviceLanguage.*")
        }

        val threadsCount = sharedPrefHelper.getM3u8DownloaderThreadCount()
        request.addOption("-N", threadsCount)

        val isAudioOnlyExtract =
            inputData.getBoolean(GenericDownloader.Constants.IS_AUDIO_ONLY_EXTRACT, false)
        val isAudioOnly =
            (vFormat.vcodec == "none" && vFormat.acodec != "none") || isAudioOnlyExtract

        if (isAudioOnly) {
            request.addOption("--audio-quality", "0")
            request.addOption("--extract-audio")
            request.addOption("--audio-format", "mp3")
        } else {
            val videoOnly = vFormat.vcodec != "none" && vFormat.acodec == "none"
            if (videoOnly && !directManifest) {
                request.addOption("-f", "${vFormat.formatId}+bestaudio")
            } else if (!directManifest) {
                request.addOption("-f", "${vFormat.formatId}")
            }

            // Remux even when native HLS wrote MPEG-TS under an .mp4 name.
            request.addOption("--remux-video", "mp4")
            request.addOption("--fixup", "force")
            request.addOption("--merge-output-format", "mp4")
        }


        // any another downloader has issues
        request.addOption("--hls-prefer-native")
        // without this download will start again from beginning after error
        request.addOption("--no-hls-use-mpegts")

        if (isContinue) {
            request.addOption("--continue")
        }

//        $youtube-dl --proxy http://user:password@your_proxy.com:port url
        val currentProxy = proxyController.getCurrentRunningProxy()
        if (currentProxy != Proxy.noProxy()) {
            val (user, password) = proxyController.getProxyCredentials()
            if (user.isNotEmpty() && password.isNotEmpty()) {
                request.addOption(
                    "--proxy",
                    "http://${user}:${password}@${currentProxy.host}:${currentProxy.port}"
                )
            } else {
                request.addOption("--proxy", "${currentProxy.host}:${currentProxy.port}")
            }
        }

        request.addOption("-o", "${tmpFile.absolutePath}/${fileName}.%(ext)s")

        vFormat.httpHeaders?.forEach {
            if (it.key != "Cookie") {
                request.addOption("--add-header", "${it.key}:${it.value}")
            }
        }
    }

    @SuppressLint("CheckResult")
    private fun monitorDownloadProcess(taskId: String, task: VideoTaskItem) {
        monitorProcessDisposable =
            Observable.interval(0, 1, TimeUnit.SECONDS).subscribeOn(Schedulers.io())
                .map { FileUtil.calculateFolderSize(tmpFile) }.onErrorReturn { -1 }
                .subscribe { folderSize ->
                    if (folderSize > 0 && folderSize != lastTmpDirSize) {
                        val downloadedTmpFolderSize =
                            FileUtil.getFileSizeReadable(folderSize.toDouble())
                        lastTmpDirSize = folderSize

                        if (progressCached > 0) {
                            isDownloadOk = true
                            monitorProcessDisposable?.dispose()
                            return@subscribe
                        }

                        if (!isDownloadOk) {
                            ++isLiveCounter
                            if (isLiveCounter > 2) {
                                isLiveCounter = 3

                                val downloaded = lastTmpDirSize
                                saveProgress(
                                    taskId, LineInfo(
                                        "LIVE",
                                        downloaded.toDouble(),
                                        0.0,
                                        sourceLine = "[RECORDING] live stream: $downloadedTmpFolderSize, ${
                                            applicationContext.getString(
                                                com.myAllVideoBrowser.R.string.stop_and_save_message
                                            )
                                        }"
                                    ), task.also { item ->
                                        item.setIsLive(true)
                                        item.taskState = VideoTaskState.DOWNLOADING
                                        item.lineInfo = downloadedTmpFolderSize
                                        item.downloadSize = downloaded
                                        item.totalSize = 0
                                    }).blockingFirst(Unit)
                                showProgress(
                                    taskId,
                                    task.title,
                                    task,
                                    "",
                                    tmpFile
                                )
                                val storageError = temporaryStorageError()
                                if (storageError != null) {
                                    finishStorageError(task, storageError, stopProcess = true)
                                    return@subscribe
                                }

                                if (Memory.isMemoryCritical(applicationContext)) {
                                    handleOomError(taskId)
                                    finishWork(task.also {
                                        it.setIsLive(true)
                                        it.mId = taskId
                                        it.taskState = VideoTaskState.ERROR
                                        it.errorMessage =
                                            "${applicationContext.getString(R.string.download_error)} OOM error"
                                    })
                                }
                            }
                        }
                    }
                }
    }

    private fun handleError(
        taskId: String, url: String, progressCached: Int, throwable: Throwable, name: String
    ) {
        AppLogger.d("Download Error: $throwable \ntaskId: $taskId")

        finishWork(VideoTaskItem(url).also { f ->
            val isStopAndSaved = stopAndSavedIds.contains(taskId)

            if (isCanceled && throwable is YoutubeDL.CanceledException) {
                f.taskState = VideoTaskState.CANCELED
                f.errorCode = 0
            } else if (throwable is YoutubeDL.CanceledException && isStopAndSaved) {
                f.taskState = VideoTaskState.PREPARE
                f.errorCode = 0
            } else if (throwable is YoutubeDL.CanceledException) {
                f.taskState = VideoTaskState.PAUSE
                f.errorCode = 0
            } else {
                f.taskState = VideoTaskState.ERROR
                f.errorCode = 1
                f.errorMessage = throwable.message?.replace(Regex("WARNING:.+\n"), "") ?: ""
            }
            f.fileName = name

        })

    }

    //[download]   0.3% of ~  49.94MiB at  438.62KiB/s ETA 04:41 (frag 2/201)
    private fun parseInfoFromLine(line: String?): LineInfo? {
        if (line == null || !line.startsWith("[download]")) {
            return if (line != null) LineInfo("download", 0.0, 0.0, sourceLine = line) else null
        }

        val parts = line.split(Regex(" +"))
        val percent = parts[1].replace("%", "").trim().toDoubleOrNull() ?: return null

        val totalStrIndex = if (line.contains("~")) 4 else 3
        val totalStr = parts[totalStrIndex]

        val unitMatcher = Regex("\\p{L}").find(totalStr) ?: return null
        val totalValue =
            totalStr.substring(0, unitMatcher.range.first).toDoubleOrNull() ?: return null
        val totalUnit = totalStr.substring(unitMatcher.range.first)
        val totalParsed = LineInfo.parse("$totalValue $totalUnit")

        val fragInfo = parts.last().let {
            if (it.contains(")")) {
                val (downloadedFragStr, totalFragStr) = it.split("/")
                val downloadedFrag = downloadedFragStr.replace("(frag ", "").toIntOrNull()
                val totalFrag = totalFragStr.replace(") ", "").toIntOrNull()
                downloadedFrag to totalFrag
            } else {
                null to null
            }
        }

        return LineInfo(
            "download",
            totalParsed * percent / 100,
            totalParsed,
            fragInfo.first,
            fragInfo.second,
            sourceLine = line
        )
    }

    private class LineInfo(
        val id: String,
        val progress: Double,
        val total: Double,
        val fragDownloaded: Int? = null,
        val fragTotal: Int? = null,
        val sourceLine: String
    ) {
        companion object {
            private const val KB_FACTOR: Long = 1000
            private const val KIB_FACTOR: Long = 1024
            private const val MB_FACTOR = 1000 * KB_FACTOR
            private const val MIB_FACTOR = 1024 * KIB_FACTOR
            private const val GB_FACTOR = 1000 * MB_FACTOR
            private const val GIB_FACTOR = 1024 * MIB_FACTOR

            fun parse(arg0: String): Double {
                val spaceNdx = arg0.indexOf(" ")
                val ret = arg0.substring(0, spaceNdx).toDouble()
                when (arg0.substring(spaceNdx + 1)) {
                    "GB" -> return ret * GB_FACTOR
                    "GiB" -> return ret * GIB_FACTOR
                    "MB" -> return ret * MB_FACTOR
                    "MiB" -> return ret * MIB_FACTOR
                    "KB" -> return ret * KB_FACTOR
                    "KiB" -> return ret * KIB_FACTOR
                    "B" -> return ret
                }
                return (-1).toDouble()
            }
        }

        override fun toString(): String {
            return "${FileUtil.getFileSizeReadable(progress)} / ${
                FileUtil.getFileSizeReadable(
                    total
                )
            }  frag: $fragDownloaded / $fragTotal"
        }
    }

    private fun showProgress(
        taskId: String, name: String, task: VideoTaskItem, line: String, tmpFile: File,
    ) {
        val taskItem = task.clone().apply {
            mId = taskId
            fileName = name
            lineInfo = line.replace(tmpFile.toString(), "")
        }
        val data = notificationsHelper.createNotificationBuilder(taskItem)

        showLongRunningNotificationAsync(data.first, data.second)
    }


    private fun temporaryStorageError(): String? {
        if (!runCatching { tmpFile.canWrite() }.getOrDefault(false)) {
            return applicationContext.getString(R.string.download_storage_unavailable)
        }
        return fileUtil.downloadStorageError(applicationContext, tmpFile)
    }

    private fun finishStorageError(task: VideoTaskItem, message: String, stopProcess: Boolean = false) {
        finishWork(task.also {
            it.taskState = VideoTaskState.ERROR
            it.errorMessage = message
        }, stopProcess)
    }

    override fun finishWork(item: VideoTaskItem?) = finishWork(item, stopProcess = false)

    @SuppressLint("CheckResult")
    @Synchronized
    private fun finishWork(item: VideoTaskItem?, stopProcess: Boolean) {
        if (getDone()) return
        setDone()
        val id = inputData.getString(GenericDownloader.Constants.TASK_ID_KEY)
        var result = Result.failure()
        try {
            if (id != null && item != null) {
                if (stopProcess) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
                        .onFailure { AppLogger.w("Could not stop yt-dlp after a storage error: ${it.message}") }
                }
                item.mId = id
                saveProgress(id, LineInfo(id, 0.0, 0.0, sourceLine = item.errorMessage ?: ""), item)
                    .blockingFirst(Unit)
                result = if (item.taskState == VideoTaskState.ERROR) Result.failure() else Result.success()
                notificationsHelper.hideNotification(id.hashCode())
                showNotificationFinal(id.hashCode(), notificationsHelper.createNotificationBuilder(item).second, item.taskState)
                YoutubeDlDownloader.deleteHeadersStringFromSharedPreferences(applicationContext, id)
            }
        } catch (error: Throwable) {
            AppLogger.e("Download finalization failed: ${error.message}")
        } finally {
            monitorProcessDisposable?.dispose()
            stallWatchdog?.dispose()
            downloadJobDisposable?.dispose()
            downloadJobDisposable = null
            cookieFile?.let { com.myAllVideoBrowser.util.YtDlpCookieCache.current.release(it) }
            try { getContinuation().resume(result) } catch (_: IllegalStateException) { }
        }
    }

    private fun saveProgress(
        taskId: String, line: LineInfo? = null, task: VideoTaskItem
    ): Observable<Unit> {
        if (getDone() && task.taskState == VideoTaskState.DOWNLOADING) {
            AppLogger.d(
                "saveProgress task returned cause DONE!!!"
            )
            return Observable.empty()
        }
        val isBytesNoTouch = line?.total == null || line.total == 0.0
        val hasDownloaded = task.downloadSize > 0

        return progressRepository.getProgressInfos().take(1).toObservable()
            .flatMap { progressList ->
                val dbTask = progressList.find { it.id == taskId }

                if (task.taskState == VideoTaskState.DOWNLOADING && task.isLive) {
                    dbTask?.progressTotal = 0
                } else if (!isBytesNoTouch) {
                    dbTask?.progressTotal = (line?.total ?: task.totalSize).toLong()
                }

                if (task.taskState != VideoTaskState.SUCCESS) {
                    if (hasDownloaded) {
                        dbTask?.progressDownloaded = task.downloadSize
                    }
                } else {
                    dbTask?.progressDownloaded = dbTask?.progressTotal ?: -1
                }

                val segmentCounts = Regex("segments:\\s*(\\d+)\\s*/\\s*(\\d+)").find(line?.sourceLine.orEmpty())
                dbTask?.fragmentsTotal = segmentCounts?.groupValues?.get(2)?.toIntOrNull()
                    ?: line?.fragTotal ?: dbTask?.fragmentsTotal ?: 1
                dbTask?.fragmentsDownloaded = segmentCounts?.groupValues?.get(1)?.toIntOrNull()
                    ?: line?.fragDownloaded ?: dbTask?.fragmentsDownloaded ?: 0
                dbTask?.downloadStatus = task.taskState

                dbTask?.infoLine = line?.sourceLine ?: ""

                if (task.isLive && dbTask?.isLive != true) {
                    dbTask?.isLive = true
                }
                if (dbTask != null && task.taskState == VideoTaskState.PAUSE) {
                    task.downloadSize = dbTask.progressDownloaded
                    task.totalSize = dbTask.progressTotal
                    task.setIsLive(dbTask.isLive)
                }

                if (dbTask != null) {
                    if (getDone() && task.taskState == VideoTaskState.DOWNLOADING) {
                        AppLogger.d(
                            "saveProgress task returned cause DONE!!!"
                        )
                    } else {
                        progressRepository.saveProgressInfo(dbTask)
                    }
                }
                Observable.empty()
            }
    }

    private fun deserializeVideoFormat(taskId: String): VideoFormatEntity {
        val rawHeaders = GenericDownloader.getInstance()
            .loadHeadersStringFromSharedPreferences(applicationContext, taskId)
        val decompressedRaw = rawHeaders?.let { YoutubeDlDownloader.decompressString(it) }
        val decodedHeadersString = String(Base64.decode(decompressedRaw, Base64.DEFAULT))

        return Gson().fromJson(decodedHeadersString, VideoFormatEntity::class.java)
    }

    private fun handleOomError(taskId: String) {
        YoutubeDL.getInstance().destroyProcessById(taskId)

        destroyChildProcesses()
    }

    // this method has issue: it stopping all youtube-dlp tasks, it should be used only on live streams
    private fun destroyChildProcesses(): Boolean {
        return try {
            val myPid = android.os.Process.myPid().toString()
            val pids = File("/proc").listFiles()?.filter { it.name.all { c -> c.isDigit() } }
                ?: emptyList()

            // Step 1: Find all direct children of our app (Python/yt-dlp)
            val childrenOfApp = mutableListOf<String>()
            pids.forEach { pidFile ->
                val statusFile = File(pidFile, "status")
                if (statusFile.exists()) {
                    val lines = statusFile.readLines()
                    val ppid =
                        lines.find { it.startsWith("PPid:") }?.split("\\s+".toRegex())?.getOrNull(1)
                    if (ppid == myPid) childrenOfApp.add(pidFile.name)
                }
            }

            // Step 2: Find all processes whose PPid is in childrenOfApp OR whose name matches ffmpeg
            var killedAny = false
            pids.forEach { pidFile ->
                try {
                    val statusFile = File(pidFile, "status")
                    if (statusFile.exists()) {
                        val lines = statusFile.readLines()
                        val ppid = lines.find { it.startsWith("PPid:") }?.split("\\s+".toRegex())
                            ?.getOrNull(1)
                        val name = lines.find { it.startsWith("Name:") }?.split("\\s+".toRegex())
                            ?.getOrNull(1)

                        // Kill if:
                        // 1. Parent is our app
                        // 2. Parent is one of our children (grandchild)
                        // 3. Name contains ffmpeg/python and PPid is 1 (orphaned downloader)
                        if (ppid == myPid ||
                            childrenOfApp.contains(ppid) ||
                            ((name?.contains("ffmpeg") == true || name?.contains("python") == true) && ppid == "1")
                        ) {
                            android.os.Process.sendSignal(pidFile.name.toInt(), 9) // SIGKILL
                            killedAny = true
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            killedAny
        } catch (_: Throwable) {
            false
        }
    }
}
