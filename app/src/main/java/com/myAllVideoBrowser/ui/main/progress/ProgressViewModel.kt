package com.myAllVideoBrowser.ui.main.progress

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.databinding.ObservableField
import androidx.lifecycle.viewModelScope
import com.myAllVideoBrowser.data.local.VideoMetadataManager
import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.ui.main.base.BaseViewModel
import com.myAllVideoBrowser.util.ContextUtils
import com.myAllVideoBrowser.util.DownloadHistory
import com.myAllVideoBrowser.util.DownloadIdentity
import com.myAllVideoBrowser.util.FileNameCleaner
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.MediaLibrary
import com.myAllVideoBrowser.util.StorageLocations
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import com.myAllVideoBrowser.data.local.model.LocalVideo
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.disposables.CompositeDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.rx3.asFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import com.myAllVideoBrowser.util.DownloadRecovery
import com.myAllVideoBrowser.util.DownloadOrigin
import com.myAllVideoBrowser.util.DownloadOrigins
import com.myAllVideoBrowser.util.SingleLiveEvent
import kotlinx.coroutines.delay

class ProgressViewModel @Inject constructor(
    private val progressRepository: ProgressRepository,
    private val systemDownloadManager: SystemDownloadManager,
    private val fileUtil: FileUtil,
    private val videoRepository: com.myAllVideoBrowser.data.repository.VideoRepository? = null,
) : BaseViewModel() {
    @VisibleForTesting
    internal val compositeDisposable: CompositeDisposable = CompositeDisposable()

    var progressInfos: ObservableField<List<ProgressInfo>> = ObservableField(emptyList())
    private val progressExecutor = Executors.newFixedThreadPool(3).asCoroutineDispatcher()
        .also { addCloseable(it) }
    private val singleThreadExecutor = Executors.newFixedThreadPool(1).asCoroutineDispatcher()
        .also { addCloseable(it) }
    private val sourceStates = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val downloadSourceStates = sourceStates.asStateFlow()
    private val enqueueMutex = Mutex()
    @Volatile private var taskKinds = emptyMap<String, DownloadKind>()
    fun kindOfTask(id: String): DownloadKind = taskKinds[id] ?: DownloadKind.VIDEO
    private var orderedTaskIds = emptyList<String>()
    private fun orderedTasks(tasks: List<ProgressInfo>): List<ProgressInfo> {
        val byId = tasks.associateBy { it.id }
        if (orderedTaskIds.size != byId.size || orderedTaskIds.any { it !in byId }) {
            orderedTaskIds = tasks.sortedWith(compareByDescending<ProgressInfo> {
                com.myAllVideoBrowser.util.DownloadTimes.get(it.id).time
            }.thenBy { com.myAllVideoBrowser.util.DownloadTimes.get(it.id).order }.thenBy { it.id }).map { it.id }
        }
        return orderedTaskIds.mapNotNull(byId::get)
    }
    data class RefreshPage(val token: String, val url: String)
    val refreshPageEvent = SingleLiveEvent<RefreshPage>()
    val refreshClosedEvent = SingleLiveEvent<String>()
    val inspectRefreshEvent = SingleLiveEvent<RefreshPage>()
    val recoveryMessageEvent = SingleLiveEvent<String>()
    data class RecoveryChoice(val request: String, val titles: List<String>)
    val recoveryChoiceEvent = SingleLiveEvent<RecoveryChoice>()
    private data class Refresh(val token: String, val old: VideoInfo, val clear: Boolean,
        val downloadId: Long,
        var candidates: List<VideoInfo> = emptyList(), var origins: Map<String, DownloadOrigin> = emptyMap(),
        var choosing: Boolean = false, var finishing: Boolean = false)
    @Volatile private var refresh: Refresh? = null
    private val queuedRefreshes = linkedMapOf<Long, Boolean>()
    private val pendingRefreshes = ConcurrentHashMap.newKeySet<Long>()
    fun isRefreshingDownload(id: Long) = id in pendingRefreshes
    fun activeRefreshDownloadId() = refresh?.downloadId
    fun isRefreshToken(token: String?) = token != null && refresh?.token == token
    fun canInspectRefresh(id: Long) = refresh?.downloadId == id
    fun inspectRefresh(id: Long) {
        viewModelScope.launch(singleThreadExecutor) {
            val request = refresh?.takeIf { it.downloadId == id } ?: return@launch
            if (request.choosing && request.candidates.isNotEmpty())
                recoveryChoiceEvent.postValue(RecoveryChoice(request.token,
                    request.candidates.mapIndexed { index, video -> "${index + 1}. ${video.title}" }))
            else inspectRefreshEvent.postValue(RefreshPage(request.token, com.myAllVideoBrowser.util.SourcePages.page(request.old)))
        }
    }
    private fun nextRefresh() {
        if (refresh != null) return
        val next = queuedRefreshes.entries.firstOrNull() ?: return
        queuedRefreshes.remove(next.key)
        launchFreshDownload(next.key, next.value)
    }
    private suspend fun stopRefresh(request: Refresh, message: String, failed: Boolean = false) {
        if (refresh !== request || request.finishing) return
        request.finishing = true
        try {
        progressRepository.getProgressInfos().blockingFirst().find { it.id == request.old.id }?.let { row ->
            if (row.downloadStatus !in setOf(VideoTaskState.SUCCESS, VideoTaskState.CANCELED))
                saveProgressInfo(row.copy(downloadStatus = if (failed) VideoTaskState.ERROR else VideoTaskState.PAUSE,
                    infoLine = message))
        }
        } finally {
        refresh = null
        pendingRefreshes.remove(request.downloadId)
        refreshClosedEvent.postValue(request.token)
        nextRefresh()
        }
    }

    suspend fun maintenanceTasks(): List<ProgressInfo> = withContext(Dispatchers.IO) {
        progressRepository.getProgressInfos().blockingFirst()
    }
    fun discardPartialTasks(ids: Set<String>, onResult: (Long) -> Unit) {
        viewModelScope.launch(singleThreadExecutor) {
            var bytes = 0L
            enqueueMutex.withLock {
                val rows = progressRepository.getProgressInfos().blockingFirst()
                rows.filter { it.id in ids && !com.myAllVideoBrowser.util.DownloadCancellation.contains(ContextUtils.getApplicationContext(), it.id) && it.downloadStatus in setOf(VideoTaskState.PAUSE,
                    VideoTaskState.ERROR, VideoTaskState.ENOSPC) }.forEach { row ->
                    bytes += systemDownloadManager.discardPartial(ContextUtils.getApplicationContext(), row.id)
                    saveProgressInfo(row.copy(downloadStatus = VideoTaskState.PAUSE,
                        progressDownloaded = 0, progressTotal = 0, fragmentsDownloaded = 0,
                        infoLine = "断点数据已清理，下次从头下载"))
                }
            }
            withContext(Dispatchers.Main) { onResult(bytes) }
        }
    }

    fun requestFreshDownload(id: Long, clearPartial: Boolean) {
        // Reserve synchronously: dispatching a coroutine alone doesn't exclude a second UI tap.
        if (!pendingRefreshes.add(id)) {
            recoveryMessageEvent.postValue("这个任务正在重新检测，请稍候")
            return
        }
        if (clearPartial) recoveryMessageEvent.postValue("已开始后台重新检测，当前浏览页面保持不变")
        launchFreshDownload(id, clearPartial)
    }
    private fun launchFreshDownload(id: Long, clearPartial: Boolean) {
        viewModelScope.launch(singleThreadExecutor) {
            try {
            val row = progressRepository.getProgressInfos().blockingFirst().find { it.downloadId == id }
                ?: run { if (refresh == null) nextRefresh(); return@launch }
            val old = VideoMetadataManager.getVideoInfo(row.id)
                ?: run { if (refresh == null) nextRefresh(); return@launch }
            if (!clearPartial && !systemDownloadManager.canRunAutomaticRecovery(ContextUtils.getApplicationContext())) {
                if (refresh == null) nextRefresh()
                return@launch
            }
            if (refresh?.downloadId == id) return@launch
            val page = com.myAllVideoBrowser.util.SourcePages.page(old)
            if (!canRefreshSource(old)) {
                recoveryMessageEvent.postValue("此任务未记录可用原网页，请从原网页重新选择视频。")
                if (refresh == null) nextRefresh()
                return@launch
            }
            if (refresh != null) {
                queuedRefreshes[id] = clearPartial
                if (clearPartial) {
                    systemDownloadManager.pauseDownload(ContextUtils.getApplicationContext(), old)
                    saveProgressInfo(row.copy(downloadStatus = VideoTaskState.PAUSE, infoLine = "等待后台刷新地址"))
                }
                return@launch
            }
            if (!clearPartial && !systemDownloadManager.claimSourceRefresh(row.id)) return@launch
            val request = Refresh(java.util.UUID.randomUUID().toString(), old, clearPartial, id)
            // Keep ownership through every suspension, including replacing and starting the worker.
            refresh = request
            systemDownloadManager.pauseDownload(ContextUtils.getApplicationContext(), old)
            videoRepository?.invalidateResources(DownloadRecovery.resources(old) + page)
            saveProgressInfo(row.copy(downloadStatus = VideoTaskState.PAUSE, infoLine = "正在后台刷新视频地址…"))
            refreshPageEvent.postValue(RefreshPage(request.token, page))
            viewModelScope.launch {
                delay(30000)
                viewModelScope.launch(singleThreadExecutor) {
                    if (refresh === request && !request.choosing && !request.finishing) {
                        if (!request.clear || request.candidates.isEmpty()) {
                            stopRefresh(request, "未能从原网页确认可续传的地址，已保留下载断点。", failed = !request.clear)
                        } else showRecoveryChoice(request)
                    }
                }
                delay(270000)
                viewModelScope.launch(singleThreadExecutor) {
                    if (refresh === request) stopRefresh(request, "刷新已超时，原任务已保留，可重新尝试。")
                }
            }
            } catch (error: Exception) {
                refresh?.takeIf { it.downloadId == id }?.let {
                    refresh = null
                    refreshClosedEvent.postValue(it.token)
                }
                queuedRefreshes.remove(id)
                recoveryMessageEvent.postValue("未能开始重新检测：${error.message.orEmpty()}")
                nextRefresh()
            } finally {
                if (refresh?.downloadId != id && id !in queuedRefreshes) pendingRefreshes.remove(id)
            }
        }
    }

    fun offerRefreshedPage(token: String, actualPage: String, videos: List<VideoInfo>,
        origins: Map<String, DownloadOrigin>, complete: Boolean) {
        val request = refresh?.takeIf { it.token == token } ?: return
        val wanted = com.myAllVideoBrowser.util.SourcePages.page(request.old)
        viewModelScope.launch(singleThreadExecutor) {
            if (refresh !== request || request.choosing || request.finishing) return@launch
            if (!request.clear && !DownloadRecovery.sameRefreshPage(wanted, actualPage)) {
                if (complete && (actualPage.startsWith("https://") || actualPage.startsWith("http://"))) {
                    val expectedHost = android.net.Uri.parse(wanted).host
                    val loadedHost = android.net.Uri.parse(actualPage).host
                    com.myAllVideoBrowser.util.AppLogger.i(
                        "HLS recovery: background page mismatch for task ${request.old.id}; " +
                            "originalHost=$expectedHost; loadedHost=$loadedHost")
                    stopRefresh(request, "后台检测页面与原网页地址不同，已保留原任务和下载断点。", failed = true)
                }
                return@launch
            }
            request.candidates = videos
            request.origins = origins
            val matches = videos.filter { DownloadRecovery.matches(request.old, it.copy(isAudioOnlyExtract = request.old.isAudioOnlyExtract),
                DownloadOrigins.get(request.old.id), origins[it.id]) }
            if (matches.size == 1) finishRefresh(request, matches.single())
            else if (complete && videos.isNotEmpty() && request.clear) showRecoveryChoice(request)
        }
    }

    private suspend fun showRecoveryChoice(request: Refresh) {
        request.choosing = true
        progressRepository.getProgressInfos().blockingFirst().find { it.id == request.old.id }?.let { row ->
            saveProgressInfo(row.copy(downloadStatus = VideoTaskState.PAUSE,
                infoLine = "需要选择对应视频，请在任务菜单中点「处理后台刷新」"))
        }
    }
    fun chooseRecovery(token: String, index: Int) {
        viewModelScope.launch(singleThreadExecutor) {
            val request = refresh?.takeIf { it.token == token } ?: return@launch
            request.candidates.getOrNull(index)?.let { finishRefresh(request, it) }
        }
    }
    fun cancelRecovery(token: String) {
        viewModelScope.launch(singleThreadExecutor) {
            refresh?.takeIf { it.token == token }?.let { stopRefresh(it, "已取消地址刷新，原任务和断点保留") }
        }
    }
    private suspend fun finishRefresh(request: Refresh, selected: VideoInfo) {
        if (refresh !== request || request.finishing) return
        if (!request.clear && !systemDownloadManager.canRunAutomaticRecovery(ContextUtils.getApplicationContext())) {
            stopRefresh(request, "下载已暂停或网络暂不可用，原任务和断点已保留。", failed = true)
            return
        }
        request.finishing = true
        try {
        enqueueMutex.withLock {
            val row = progressRepository.getProgressInfos().blockingFirst().find { it.id == request.old.id }
            if (row == null) return@withLock
            var workingRow = row
            try {
                replaceTask(row, request.old, selected, request.origins[selected.id], request.clear,
                    requireCompatible = !request.clear) { workingRow = it }
                recoveryMessageEvent.postValue("视频地址已刷新，已更新原任务")
            } catch (error: Exception) {
                if (VideoMetadataManager.getVideoInfo(workingRow.id) == null && workingRow.id == request.old.id)
                    VideoMetadataManager.saveVideoInfo(request.old.id, request.old)
                saveProgressInfo(workingRow.copy(downloadStatus = VideoTaskState.ERROR, infoLine = error.message.orEmpty()))
                recoveryMessageEvent.postValue("刷新后未能开始：${error.message}")
            }
        }
        } finally {
            refresh = null
            pendingRefreshes.remove(request.downloadId)
            refreshClosedEvent.postValue(request.token)
            nextRefresh()
        }
    }

    private suspend fun replaceTask(row: ProgressInfo, old: VideoInfo, fresh: VideoInfo,
        origin: DownloadOrigin?, clear: Boolean = false, requireCompatible: Boolean = false,
        onRecreated: (ProgressInfo) -> Unit = {}) {
        val format = fresh.formats.allFormats().takeIf { !clear }?.find { it.formatId == old.formats.allFormats().firstOrNull()?.formatId }
            ?: fresh.formats.allFormats().lastOrNull() ?: error("未获取到可下载格式")
        val stamp = com.myAllVideoBrowser.util.DownloadTimes.get(old.id)
        val previousOrigin = DownloadOrigins.get(old.id)
        val replacement = withContext(Dispatchers.Main) { com.myAllVideoBrowser.util.CurrentDownloadHeaders.refresh(
            fresh.copy(id = if (clear) java.util.UUID.randomUUID().toString() else old.id, title = old.title, isAudioOnlyExtract = old.isAudioOnlyExtract,
                formats = com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList(listOf(format)))) }
        if (clear) {
            val ctx = ContextUtils.getApplicationContext()
            systemDownloadManager.retireForFreshDownload(ctx, old)
            com.myAllVideoBrowser.util.AppLogger.download { "task=${replacement.id} previousTask=${old.id} stage=retry mode=from_start" }
            VideoMetadataManager.saveVideoInfo(replacement.id, replacement)
            if (stamp.time > 0) com.myAllVideoBrowser.util.DownloadTimes.record(replacement.id, stamp.time, stamp.order)
            (origin ?: previousOrigin)?.let { DownloadOrigins.save(replacement.id, it) }
            val recreated = row.copy(id = replacement.id, downloadId = replacement.id.hashCode().toLong(),
                progressDownloaded = 0, progressTotal = 0, fragmentsDownloaded = 0, fragmentsTotal = 1,
                downloadStatus = VideoTaskState.ENQUEUE, infoLine = "已重新检测，开始全新下载",
                isM3u8 = replacement.isM3u8, isDetectedBySuperX = replacement.isDetectedBySuperX,
                isRegularDownload = replacement.isRegularDownload)
            saveProgressInfo(recreated)
            deleteProgressInfo(row)
            onRecreated(recreated)
            systemDownloadManager.startDownload(ctx, replacement)
            replaceActiveSource(old, replacement)
            return
        }
        val discard = !DownloadRecovery.canKeepSegments(old, replacement)
        check(!requireCompatible || !discard) { "新地址无法安全沿用已下载分段，原任务和断点已保留" }
        saveProgressInfo(row.copy(downloadStatus = VideoTaskState.ENQUEUE, infoLine = "地址已更新，等待下载",
            progressDownloaded = if (discard) 0 else row.progressDownloaded,
            progressTotal = if (discard) 0 else row.progressTotal,
            isM3u8 = replacement.isM3u8, isDetectedBySuperX = replacement.isDetectedBySuperX,
            isRegularDownload = replacement.isRegularDownload))
        systemDownloadManager.replaceDownload(ContextUtils.getApplicationContext(), replacement, discard,
            automatic = requireCompatible)
        origin?.let { DownloadOrigins.save(old.id, it) }
        replaceActiveSource(old, replacement)
    }

    private fun replaceActiveSource(old: VideoInfo, replacement: VideoInfo) {
        val oldKeys = DownloadIdentity.keys(old)
        val active = DownloadIdentity.keys(replacement).associateWith { DownloadState.ACTIVE }
        sourceStates.update { it - oldKeys + active }
    }

    enum class DownloadState { READY, ACTIVE, COMPLETED, PAUSED, FAILED }
    data class BatchResult(val added: Int, val duplicates: List<VideoInfo>, val errors: List<String>)

    fun downloadState(info: VideoInfo): DownloadState {
        val current = sourceStates.value
        val states = DownloadIdentity.keys(info).mapNotNull { current[it] }
        states.firstOrNull { it == DownloadState.ACTIVE || it == DownloadState.PAUSED }?.let { return it }
        // Finished task metadata may already be cleaned up; the saved file remains authoritative.
        if (MediaLibrary.existingFor(info, forListing = true) != null) return DownloadState.COMPLETED
        return states.firstOrNull { it != DownloadState.COMPLETED } ?: DownloadState.READY
    }

    private fun updateSourceStates(progress: List<ProgressInfo>) {
        val current = mutableMapOf<String, DownloadState>()
        val kinds = mutableMapOf<String, DownloadKind>()
        progress.forEach { item ->
            val info = VideoMetadataManager.getVideoInfo(item.id) ?: return@forEach
            kinds[item.id] = DownloadKind.of(info)
            val state = when (item.downloadStatus) {
                VideoTaskState.SUCCESS -> DownloadState.COMPLETED
                VideoTaskState.PAUSE -> DownloadState.PAUSED
                VideoTaskState.ERROR, VideoTaskState.ENOSPC, VideoTaskState.CANCELED -> DownloadState.FAILED
                else -> DownloadState.ACTIVE
            }
            val priority = listOf(DownloadState.ACTIVE, DownloadState.PAUSED, DownloadState.COMPLETED, DownloadState.FAILED)
            DownloadIdentity.keys(info).forEach { key ->
                val existing = current[key]
                if (existing == null || priority.indexOf(state) < priority.indexOf(existing)) current[key] = state
            }
        }
        sourceStates.value = current
        taskKinds = kinds
    }

    override fun start() {
        downloadProgressStartListen()
        resumeDeferredDownloads()
    }

    fun resumeDeferredDownloads() {
        viewModelScope.launch(singleThreadExecutor) {
            systemDownloadManager.checkQueue(ContextUtils.getApplicationContext())
        }
    }

    override fun stop() {
        compositeDisposable.clear()
    }

    fun stopAndSaveDownload(id: Long) {
        viewModelScope.launch(singleThreadExecutor) {
            val inf = progressInfos.get()?.find { it.downloadId == id }
            inf?.let { info ->
                val videoInfo = VideoMetadataManager.getVideoInfo(info.id)
                videoInfo?.let { video ->
                    val updated = info.copy(downloadStatus = VideoTaskState.PREPARE)
                    saveProgressInfo(updated)
                    val ctx = ContextUtils.getApplicationContext()
                    systemDownloadManager.stopAndSaveDownload(ctx, video)
                }
            }
        }
    }

    fun cancelDownload(id: Long, removeFile: Boolean) {
        viewModelScope.launch(singleThreadExecutor) {
            if (queuedRefreshes.remove(id) != null) pendingRefreshes.remove(id)
            refresh?.takeIf { it.downloadId == id }?.let { stopRefresh(it, "地址刷新已取消") }
            enqueueMutex.withLock {
            val inf = progressInfos.get()?.find { it.downloadId == id }
            inf?.let { progressInfo ->
                val videoInfo = VideoMetadataManager.getVideoInfo(progressInfo.id)
                try {
                    systemDownloadManager.cancelDownload(ContextUtils.getApplicationContext(),
                        videoInfo ?: VideoInfo(id = progressInfo.id), removeFile)
                } catch (error: Exception) {
                    val pendingCleanup = com.myAllVideoBrowser.util.RemovedDownloads.isCleanupPending(progressInfo.id)
                    val message = if (pendingCleanup) com.myAllVideoBrowser.util.DownloadCancellation.message(error)
                        else "取消未能完成：${error.message}"
                    saveProgressInfo(progressInfo.copy(downloadStatus = if (pendingCleanup) VideoTaskState.CANCEL_CLEANUP
                        else progressInfo.downloadStatus, infoLine = message))
                    recoveryMessageEvent.postValue(message)
                    return@withLock
                }
                videoInfo?.let { video ->
                    val keys = DownloadIdentity.keys(video)
                    sourceStates.update { it - keys }
                }
                deleteProgressInfo(progressInfo)
                com.myAllVideoBrowser.util.DownloadCancellation.complete(ContextUtils.getApplicationContext(), progressInfo.id)

                val newList = progressInfos.get()?.filter { it.id != progressInfo.id }
                progressInfos.set(orderedTasks(newList.orEmpty()))
            }
            }
        }
    }

    fun pauseDownload(id: Long) {
        viewModelScope.launch(singleThreadExecutor) {
            if (queuedRefreshes.remove(id) != null) pendingRefreshes.remove(id)
            refresh?.takeIf { it.downloadId == id }?.let { stopRefresh(it, "已暂停，后台地址刷新已取消") }
            enqueueMutex.withLock {
            val inf = progressInfos.get()?.find { it.downloadId == id }
            inf?.let { info ->
                val videoInfo = VideoMetadataManager.getVideoInfo(info.id)
                videoInfo?.let { video ->
                    val updated = info.copy(downloadStatus = VideoTaskState.PAUSE)
                    saveProgressInfo(updated)
                    val ctx = ContextUtils.getApplicationContext()
                    systemDownloadManager.pauseDownload(ctx, video)
                }
            }
            }
        }
    }

    fun resumeDownload(id: Long) = continueDownload(id, forceReconnect = false)

    private fun continueDownload(id: Long, forceReconnect: Boolean) {
        viewModelScope.launch(singleThreadExecutor) {
            enqueueMutex.withLock {
                if (id in pendingRefreshes) return@withLock
                val row = progressRepository.getProgressInfos().blockingFirst()
                    .firstOrNull { it.downloadId == id } ?: return@withLock
                if (row.downloadStatus !in setOf(VideoTaskState.PAUSE, VideoTaskState.ERROR, VideoTaskState.ENOSPC))
                    return@withLock
                val video = VideoMetadataManager.getVideoInfo(row.id) ?: return@withLock
                val ctx = ContextUtils.getApplicationContext()
                if (com.myAllVideoBrowser.util.DownloadCancellation.contains(ctx, row.id)) return@withLock
                try {
                    saveProgressInfo(row.copy(downloadStatus = VideoTaskState.ENQUEUE, infoLine = "等待继续下载"))
                    if (forceReconnect) {
                        systemDownloadManager.retryDownload(ctx, video)
                    } else {
                        systemDownloadManager.resumeDownload(ctx, video)
                    }
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    saveProgressInfo(row.copy(infoLine = error.message ?: "恢复下载未能启动"))
                }
            }
        }
    }

    private fun canRefreshSource(video: VideoInfo): Boolean {
        val page = com.myAllVideoBrowser.util.SourcePages.page(video)
        return (page.startsWith("https://") || page.startsWith("http://")) &&
            com.myAllVideoBrowser.util.ResourceProbePolicy.knownType(page) ==
            com.myAllVideoBrowser.ui.main.home.browser.ContentType.OTHER
    }

    fun canRedownload(video: LocalVideo): Boolean =
        video.originalUrl.toHttpUrlOrNull() != null || video.downloadUrl.toHttpUrlOrNull() != null

    fun redownloadSaved(video: LocalVideo) {
        viewModelScope.launch(singleThreadExecutor) {
            var refreshId: Long? = null
            enqueueMutex.withLock {
                val app = ContextUtils.getApplicationContext()
                val saved = MediaLibrary.find(video.uri) ?: return@withLock
                val direct = saved.downloadUrl.toHttpUrlOrNull()
                val ext = saved.name.substringAfterLast('.', "mp4")
                val manifest = direct != null && com.myAllVideoBrowser.util.DownloadSource.isManifest(direct.toString())
                val item = VideoInfo(title = saved.name.substringBeforeLast('.'), ext = ext,
                    originalUrl = saved.originalUrl, isRegularDownload = direct != null && !manifest,
                    isDetectedBySuperX = manifest,
                    downloadUrls = direct?.let { listOf(okhttp3.Request.Builder().url(it).build()) }.orEmpty(),
                    formats = com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList(
                        direct?.let { listOf(com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity(
                            url = it.toString(), ext = ext, formatId = "direct", manifestUrl = it.toString().takeIf { manifest })) }.orEmpty()))
                val fromPage = canRefreshSource(item)
                if (!fromPage && direct == null) return@withLock
                if (!fileUtil.deleteMedia(app, video.uri)) {
                    recoveryMessageEvent.postValue("原文件删除失败，重新下载未启动")
                    return@withLock
                }
                val row = ProgressInfo(id = item.id, downloadId = item.id.hashCode().toLong(), title = item.title,
                    isM3u8 = item.isM3u8, isRegularDownload = item.isRegularDownload,
                    isDetectedBySuperX = item.isDetectedBySuperX, downloadStatus = VideoTaskState.ENQUEUE,
                    infoLine = "等待重新下载")
                try {
                    if (saved.taskId.isNotBlank()) {
                        progressRepository.getProgressInfos().blockingFirst().firstOrNull {
                            it.id == saved.taskId && it.downloadStatus == VideoTaskState.SUCCESS
                        }?.let { deleteProgressInfo(it) }
                    }
                    com.myAllVideoBrowser.util.DownloadTimes.record(item.id, System.currentTimeMillis(), 0)
                    VideoMetadataManager.saveVideoInfo(item.id, item)
                    saveProgressInfo(row)
                    if (fromPage) refreshId = row.downloadId
                    else systemDownloadManager.startDownload(app, withContext(Dispatchers.Main) {
                        com.myAllVideoBrowser.util.CurrentDownloadHeaders.refresh(item)
                    })
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val message = error.message ?: "重新下载未能启动"
                    saveProgressInfo(row.copy(downloadStatus = VideoTaskState.ERROR, infoLine = message))
                    recoveryMessageEvent.postValue(message)
                }
            }
            refreshId?.let { requestFreshDownload(it, clearPartial = true) }
        }
    }

    fun downloadVideo(context: Context?, videoInfo: VideoInfo?) {
        videoInfo?.let { downloadVideos(context, listOf(it)) }
    }

    fun downloadVideos(
        context: Context?, videos: List<VideoInfo>, origins: Map<String, DownloadOrigin> = emptyMap(),
        keepCopies: Boolean = false,
        onResult: (BatchResult) -> Unit = {},
    ) {
        val clickedAt = System.currentTimeMillis()
        viewModelScope.launch(singleThreadExecutor) {
            val result = enqueueMutex.withLock {
                val ctx = context ?: ContextUtils.getApplicationContext()
                updateSourceStates(progressRepository.getProgressInfos().blockingFirst())
                val claimedInBatch = mutableSetOf<String>()
                val reusableStates = setOf(VideoTaskState.ERROR, VideoTaskState.PAUSE, VideoTaskState.ENOSPC)
                val inactiveStates = setOf(VideoTaskState.SUCCESS, VideoTaskState.CANCELED)
                var added = 0
                val duplicates = mutableListOf<VideoInfo>()
                val errors = mutableListOf<String>()
                videos.forEachIndexed { position, requested ->
                    var workingId = requested.id
                    try {
                        val entries = progressRepository.getProgressInfos().blockingFirst().mapNotNull { row ->
                            VideoMetadataManager.getVideoInfo(row.id)?.let { row to it }
                        }
                        val tree = StorageLocations.tree(ctx, DownloadKind.of(requested).key)
                        val defaultFolder = fileUtil.folderDir
                        val extension = if (requested.isAudioOnlyExtract) "mp3" else requested.ext
                        val origin = origins[requested.id]
                        val identities = DownloadIdentity.keys(requested)
                        val reservedNames = entries.filter { (row, previous) ->
                            row.downloadStatus !in inactiveStates &&
                                StorageLocations.taskTree(ctx, row.id, DownloadKind.of(previous).key) == tree &&
                                (tree != null || (StorageLocations.taskDefaultFolder(ctx, row.id) ?: defaultFolder) == defaultFolder)
                        }.map { (row, previous) ->
                            row.id to if (previous.isAudioOnlyExtract) "${previous.title}.mp3" else previous.name
                        }
                        val savingNames = tree?.let(StorageLocations::savingNames).orEmpty()
                        fun nameTaken(name: String): Boolean =
                            if (tree != null) name in savingNames || StorageLocations.findInTree(ctx, tree, name) != null
                            else fileUtil.isDefaultDownloadNameTaken(ctx, name)

                        val info = if (keepCopies) {
                            val reserved = reservedNames.mapTo(mutableSetOf()) { it.second }
                            val copyTitle = FileNameCleaner.nextCopyTitle(requested.title) { title ->
                                val name = "$title.$extension"
                                name in reserved || nameTaken(name) || (tree != null && defaultFolder.resolve(name).exists())
                            }
                            requested.copy(id = java.util.UUID.randomUUID().toString(), title = copyTitle)
                        } else {
                            val matching = entries.filter { (_, previous) ->
                                DownloadRecovery.matches(previous, requested, DownloadOrigins.get(previous.id), origin)
                            }
                            val reusable = matching.filter { it.first.downloadStatus in reusableStates }
                            val old = reusable.singleOrNull()
                            val name = "${FileNameCleaner.cleanFileName(requested.title)}.$extension"
                            val legacyFile = defaultFolder.resolve(name)
                            val legacySaved = legacyFile.isFile && legacyFile.length() > 0
                            val alreadySaved = legacySaved || nameTaken(name) || MediaLibrary.existingFor(requested) != null
                            val reserved = reservedNames.any { (id, reservedName) ->
                                id != old?.first?.id && reservedName == name
                            }
                            val currentStates = sourceStates.value
                            val alreadyActive = identities.any { key ->
                                currentStates[key] == DownloadState.ACTIVE ||
                                    (currentStates[key] == DownloadState.PAUSED && old == null)
                            }
                            if (alreadySaved || reserved || alreadyActive || identities.any { it in claimedInBatch } ||
                                matching.any { (row, _) -> row.downloadStatus !in reusableStates && row.downloadStatus != VideoTaskState.CANCELED }
                            ) {
                                if (legacySaved) DownloadHistory.record(requested)
                                claimedInBatch.addAll(identities)
                                duplicates.add(requested)
                                return@forEachIndexed
                            }
                            if (old != null) {
                                workingId = old.first.id
                                replaceTask(old.first, old.second, requested, origin)
                                claimedInBatch.addAll(identities)
                                added++
                                return@forEachIndexed
                            }
                            if (reusable.isNotEmpty()) {
                                errors.add("${requested.title}：有多个相似旧任务，请从要更新的旧任务菜单刷新地址")
                                return@forEachIndexed
                            }
                            requested
                        }

                        workingId = info.id
                        val progressInfo = ProgressInfo(
                            id = info.id,
                            downloadId = info.id.hashCode().toLong(),
                            title = info.title,
                            thumbnail = info.thumbnail,
                            isM3u8 = info.isM3u8,
                            isLive = info.isLive,
                            isRegularDownload = info.isRegularDownload,
                            isDetectedBySuperX = info.isDetectedBySuperX,
                            downloadStatus = VideoTaskState.ENQUEUE,
                            infoLine = "ENQUEUED"
                        )
                        com.myAllVideoBrowser.util.DownloadTimes.record(info.id, clickedAt, position)
                        saveProgressInfo(progressInfo)
                        systemDownloadManager.startDownload(ctx, info)
                        origin?.let { DownloadOrigins.save(info.id, it) }
                        claimedInBatch.addAll(identities)
                        sourceStates.update { it + identities.associateWith { DownloadState.ACTIVE } }
                        added++
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        errors.add("${requested.title}：${error.message ?: "请检查保存目录权限或存储空间"}")
                        val saved = progressRepository.getProgressInfos().blockingFirst().find { it.id == workingId }
                        if (saved != null) saveProgressInfo(saved.copy(downloadStatus = VideoTaskState.ERROR,
                            infoLine = error.message ?: "请重新选择保存目录"))
                    }
                }
                BatchResult(added, duplicates, errors)
            }
            withContext(Dispatchers.Main) { onResult(result) }
        }
    }

    fun resumeVideo(source: VideoInfo) {
        viewModelScope.launch(singleThreadExecutor) {
            enqueueMutex.withLock {
                val keys = DownloadIdentity.keys(source)
                val pending = progressRepository.getProgressInfos().blockingFirst()
                    .firstOrNull { item ->
                        item.downloadStatus == VideoTaskState.PAUSE &&
                            VideoMetadataManager.getVideoInfo(item.id)?.let {
                                DownloadIdentity.keys(it).any { key -> key in keys }
                            } == true
                    } ?: return@withLock
                val metadata = VideoMetadataManager.getVideoInfo(pending.id) ?: return@withLock
                saveProgressInfo(pending.copy(downloadStatus = VideoTaskState.ENQUEUE))
                sourceStates.update { it + keys.associateWith { DownloadState.ACTIVE } }
                systemDownloadManager.resumeDownload(ContextUtils.getApplicationContext(), metadata)
            }
        }
    }

    fun sourcePage(id: Long): String? = progressInfos.get()?.find { it.downloadId == id }
        ?.let { VideoMetadataManager.getVideoInfo(it.id)?.let(com.myAllVideoBrowser.util.SourcePages::page) }
        ?.takeIf { it.startsWith("http") }

    fun retryDownload(id: Long) = continueDownload(id, forceReconnect = true)

    fun resumeAll() {
        viewModelScope.launch(singleThreadExecutor) {
            systemDownloadManager.resumeQueue(ContextUtils.getApplicationContext())
            progressRepository.getProgressInfos().blockingFirst().filter { it.downloadStatus in setOf(VideoTaskState.PAUSE,
                VideoTaskState.ERROR, VideoTaskState.ENOSPC) }.forEach { resumeDownload(it.downloadId) }
        }
    }

    fun pauseAll() {
        systemDownloadManager.pauseQueue()
        viewModelScope.launch(singleThreadExecutor) {
            queuedRefreshes.keys.forEach(pendingRefreshes::remove)
            queuedRefreshes.clear()
            refresh?.let { stopRefresh(it, "已全部暂停，后台地址刷新已取消") }
            enqueueMutex.withLock {
                val active = progressRepository.getProgressInfos().blockingFirst().filter { it.downloadStatus !in setOf(
                    VideoTaskState.SUCCESS, VideoTaskState.PAUSE, VideoTaskState.ERROR,
                    VideoTaskState.ENOSPC, VideoTaskState.CANCELED) }
                val videos = active.mapNotNull { VideoMetadataManager.getVideoInfo(it.id) }
                systemDownloadManager.pauseAll(ContextUtils.getApplicationContext(), videos)
                val latest = progressRepository.getProgressInfos().blockingFirst().associateBy { it.id }
                active.forEach { before ->
                    val current = latest[before.id] ?: return@forEach
                    if (current.downloadStatus !in setOf(VideoTaskState.SUCCESS, VideoTaskState.CANCELED))
                        saveProgressInfo(current.copy(downloadStatus = VideoTaskState.PAUSE,
                            infoLine = "已全部暂停，保留下载进度"))
                }
            }
        }
    }

    private suspend fun saveProgressInfo(progressInfo: ProgressInfo) {
        withContext(Dispatchers.IO) {
            progressRepository.saveProgressInfo(progressInfo)
        }
    }

    private suspend fun deleteProgressInfo(progressInfo: ProgressInfo) {
        withContext(Dispatchers.IO) {
            progressRepository.deleteProgressInfo(progressInfo)
        }
    }

    @VisibleForTesting
    internal fun downloadProgressStartListen() {
        viewModelScope.launch(progressExecutor) {
            try {
                progressObservable().asFlow().collect { progressInfoList ->
                    updateSourceStates(progressInfoList)
                    progressInfos.set(orderedTasks(progressInfoList.filter {
                        it.downloadStatus != VideoTaskState.SUCCESS
                    }))
                }
            } catch (e: Throwable) {
                com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
            }
        }
    }

    private fun progressObservable(): Observable<List<ProgressInfo>> {
        return progressRepository.getProgressInfos()
            .throttleLast(1000, TimeUnit.MILLISECONDS)
            .toObservable()
    }
}
