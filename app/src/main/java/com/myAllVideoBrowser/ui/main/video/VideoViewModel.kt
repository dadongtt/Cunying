package com.myAllVideoBrowser.ui.main.video

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.databinding.ObservableBoolean
import androidx.databinding.ObservableField
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.model.LocalVideo
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.util.*
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import io.reactivex.rxjava3.core.Observable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import javax.inject.Inject

class VideoViewModel @Inject constructor(private val fileUtil: FileUtil) : BaseViewModel() {
    companion object {
        const val FILE_EXIST_ERROR_CODE = 1
        const val FILE_INVALID_ERROR_CODE = 2
        private const val DIRECTORY_SCAN_REUSE_MS = 10_000L

        internal fun canReuseDirectoryScan(completedAt: Long?, now: Long): Boolean =
            completedAt != null && now - completedAt in 0L until DIRECTORY_SCAN_REUSE_MS
    }
    var localVideos: ObservableField<MutableList<LocalVideo>> = ObservableField(mutableListOf())
    var isLoading = ObservableBoolean(false)
    val renameErrorEvent = SingleLiveEvent<Int>()
    private var refreshJob: Job? = null
    private val metadataJobs = mutableMapOf<String, Job>()
    private val metadataSlots = Semaphore(2)
    private val fileOperations = Mutex()
    private var selectedTrees = emptyMap<Uri, Set<DownloadKind>>()
    private var directoryFiles = emptyList<LocalVideo>()
    private var directoryScanCompletedAt: Long? = null

    private fun downloadedRows(): List<LocalVideo> = MediaLibrary.entries().map { entry ->
        LocalVideo(entry.uri.hashCode().toLong(), Uri.parse(entry.uri), entry.name,
            size = if (entry.sizeBytes < 0) "未知大小" else FileUtil.getFileSizeReadable(entry.sizeBytes.toDouble()),
            downloadedAt = entry.downloadedAt, publishedAt = entry.publishedAt, originalUrl = entry.originalUrl,
            durationMillis = entry.durationMillis, sizeBytes = entry.sizeBytes, modifiedAt = entry.modifiedAt,
            batchOrder = entry.batchOrder, mimeType = entry.mimeType, downloadUrl = entry.downloadUrl, taskId = entry.taskId)
    }.sortedWith(compareByDescending<LocalVideo> { it.downloadedAt }.thenBy { it.batchOrder }.thenBy { it.uri.toString() })

    private suspend fun publish() {
        val local = directoryFiles
        val next = withContext(Dispatchers.IO) {
            val downloaded = downloadedRows()
            val indexed = downloaded.mapTo(HashSet()) { VideoLibraryScanner.fileKey(it.uri) }
            (downloaded + local.filterNot { VideoLibraryScanner.fileKey(it.uri) in indexed }).toMutableList()
        }
        if (next != localVideos.get()) localVideos.set(next)
    }

    private suspend fun refreshDirectory(context: Context) {
        directoryScanCompletedAt = null
        val trees = selectedTrees
        val scan = withContext(Dispatchers.IO) {
            val entries = MediaLibrary.entries()
            val scan = VideoLibraryScanner.scan(context, entries, trees)
            ensureActive()
            MediaLibrary.reconcile(scan.files, scan.missing, entries)
            scan
        }
        directoryFiles = scan.localFiles
        if (scan.complete) directoryScanCompletedAt = SystemClock.elapsedRealtime()
    }

    override fun start() {
        if (refreshJob?.isActive == true) return
        isLoading.set(true)
        refreshJob = viewModelScope.launch {
            val context = ContextUtils.getApplicationContext()
            fileOperations.withLock {
                val trees = withContext(Dispatchers.IO) { VideoLibraryScanner.selectedTrees(context) }
                if (trees != selectedTrees) {
                    selectedTrees = trees
                    directoryFiles = emptyList()
                    directoryScanCompletedAt = null
                }
                if (!canReuseDirectoryScan(directoryScanCompletedAt, SystemClock.elapsedRealtime())) {
                    publish()
                    refreshDirectory(context)
                }
            }
            MediaLibrary.changes.collectLatest {
                if (!isLoading.get()) delay(180)
                fileOperations.withLock { publish() }
                isLoading.set(false)
            }
        }
    }

    override fun stop() {
        refreshJob?.cancel(); refreshJob = null
        isLoading.set(false)
        metadataJobs.values.toList().forEach { it.cancel() }
        metadataJobs.clear()
    }

    /** Only bound/visible rows request a file decoder; at most two decoders run concurrently. */
    fun ensureMetadata(video: LocalVideo) {
        if (video.isLocalFile || video.kind == DownloadKind.OTHER || video.kind == DownloadKind.IMAGE) return
        if (refreshJob?.isActive != true || metadataJobs.containsKey(video.uri.toString())) return
        val known = MediaLibrary.find(video.uri) ?: return
        if (known.metadataChecked) return
        val key = video.uri.toString()
        metadataJobs[key] = viewModelScope.launch {
            try {
                metadataSlots.withPermit {
                    withContext(Dispatchers.IO) {
                        ensureActive()
                        val latest = MediaLibrary.find(video.uri) ?: return@withContext
                        if (latest.metadataChecked) return@withContext
                        val app = ContextUtils.getApplicationContext()
                        val size = if (latest.sizeBytes > 0) latest.sizeBytes else
                            runCatching { fileUtil.getContentLength(app, video.uri) }.getOrDefault(-1)
                        val duration = LocalMediaDuration.read(app, video.uri, size, latest.modifiedAt)
                        ensureActive()
                        MediaLibrary.updateFacts(video.uri, size, latest.modifiedAt, duration)
                    }
                }
            } finally { if (metadataJobs[key] === coroutineContext[Job]) metadataJobs.remove(key) }
        }
    }
    fun releaseMetadata(video: LocalVideo) { metadataJobs[video.uri.toString()]?.cancel() }

    fun deleteVideos(context: Context, videos: List<LocalVideo>) {
        if (videos.isEmpty()) return
        viewModelScope.launch {
            fileOperations.withLock {
                val deleted = withContext(Dispatchers.IO) {
                    videos.mapNotNullTo(HashSet()) { video ->
                        video.uri.takeIf { fileUtil.deleteMedia(context, it, notifyFailure = false) }
                    }
                }
                directoryFiles = directoryFiles.filterNot { it.uri in deleted }
                publish()
                val failed = videos.size - deleted.size
                if (failed > 0) {
                    Toast.makeText(context, "有 $failed 个文件未能删除", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun renameVideo(context: Context, video: LocalVideo, newName: String) {
        viewModelScope.launch {
            fileOperations.withLock {
                val uri = video.uri
                val error = withContext(Dispatchers.IO) {
                    runCatching {
                        when {
                            newName.isBlank() || !fileUtil.isUriExists(context, uri) -> FILE_INVALID_ERROR_CODE
                            !fileUtil.isFileWithNameNotExists(context, uri, newName) -> FILE_EXIST_ERROR_CODE
                            fileUtil.renameMedia(context, uri, newName) == null -> FILE_INVALID_ERROR_CODE
                            else -> null
                        }
                    }.getOrDefault(FILE_INVALID_ERROR_CODE)
                }
                if (error != null) {
                    renameErrorEvent.value = error
                } else if (video.isLocalFile) {
                    directoryFiles = directoryFiles.filterNot { it.uri == uri }
                    refreshDirectory(context)
                    publish()
                }
            }
        }
    }

    fun findDownloadedFile(taskId: String?, downloadFilename: String?): Observable<LocalVideo> = Observable.create { emitter ->
        val name = File(downloadFilename.orEmpty()).name
        val app = ContextUtils.getApplicationContext()
        val list = downloadedRows()
        val found = taskId?.let { id -> list.firstOrNull { it.taskId == id && MediaLibrary.exists(app, it.uri) } }
            ?: list.firstOrNull { it.name == name && MediaLibrary.exists(app, it.uri) }
        found?.let(emitter::onNext)
        emitter.onComplete()
    }
}
