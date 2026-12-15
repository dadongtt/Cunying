package com.myAllVideoBrowser.util.downloaders.super_x_downloader.strategy

import com.antonkarpenko.ffmpegkit.ReturnCode
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.DownloadRecovery
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.generic_downloader.workers.Progress
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.DownloaderUtils
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.RecoveringSegmentBatch
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentWaitStatus
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentRetryState
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentRecoveryExhaustedException
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentHttpException
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentNetworkGate
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsPeerHealth
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsPlaylistRefresh
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsSegmentSources
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.PermanentSegmentException
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.ExpiredSegmentUrlException
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentUrlUpdatedException
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.readDownloadResponse
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Headers.Companion.toHeaders
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import com.myAllVideoBrowser.util.DownloadSourceCandidates
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Download strategy for VOD (Video on Demand) HLS playlists.
 * This class is responsible for parsing the playlist, downloading all segments in parallel,
 * and merging them into a final file using FFmpeg.
 */
class HlsDownloader(
    private val httpClient: OkHttpClient,
    private val getMediaSegments: suspend (url: String, headers: Map<String, String>) -> Pair<List<HlsPlaylistParser.MediaSegment>?, List<HlsPlaylistParser.MediaSegment>?>,
    private val onMergeProgress: (progress: Progress, task: VideoTaskItem) -> Unit,
    private val threadCount: Int,
    private val videoCodec: String?,
    private val isAudioOnlyExtract: Boolean = false,
    private val beforeAttempt: suspend () -> Unit = {},
    private val diagnosticRun: String = "",
    private val tuning: DownloadTuning.Snapshot = DownloadTuning.current(),
    private val refreshMediaSegments: (suspend (String, Map<String, String>) ->
        Pair<List<HlsPlaylistParser.MediaSegment>?, List<HlsPlaylistParser.MediaSegment>?>)? = null,
    private val candidates: DownloadSourceCandidates? = null,
    private val directNetworkHandle: () -> Long? = { null },
) : ManifestDownloader {
    private data class Transfer(val url: String, val file: File, val prefix: String, val index: Any)
    private class AwaitingPlaylist(val version: Long, cause: IOException) : IOException(cause.message, cause)
    private class KeyCertificateFailure(cause: IOException) : IOException(cause.message, cause)
    private fun trackKey(prefix: String, index: Any) = "$prefix:$index"

    private suspend fun matchesSavedFile(
        client: OkHttpClient, url: String, file: File, headers: Map<String, String>,
        controller: FileBasedDownloadController,
    ): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        val request = Request.Builder().url(url).headers(headers.toHeaders())
            .removeHeader("Range").removeHeader("If-Range")
            .header("Accept-Encoding", "identity").header("Cache-Control", "no-cache").build()
        return SegmentNetworkGate.shared.transfer(request.url.host, recovering = true) {
            client.newCall(request).readDownloadResponse(controller) { response ->
                if (response.code != 200 || response.body.contentLength() > 0 && response.body.contentLength() != file.length())
                    return@readDownloadResponse false
                file.inputStream().buffered().use { old ->
                    response.body.byteStream().buffered().use { fresh ->
                        val before = ByteArray(64 * 1024)
                        val after = ByteArray(before.size)
                        while (true) {
                            val count = old.read(before)
                            if (count == -1) return@readDownloadResponse fresh.read() == -1
                            var offset = 0
                            while (offset < count) {
                                val n = fresh.read(after, offset, count - offset)
                                if (n < 0) return@readDownloadResponse false
                                offset += n
                            }
                            for (index in 0 until count) if (before[index] != after[index]) return@readDownloadResponse false
                        }
                        @Suppress("UNREACHABLE_CODE") false
                    }
                }
            }
        }
    }

    override suspend fun download(
        task: VideoTaskItem,
        headers: Map<String, String>,
        downloadDir: File,
        controller: FileBasedDownloadController,
        onProgress: (progress: Progress) -> Unit
    ): File {
        return withContext(Dispatchers.IO) {
            com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks.withTask(downloadDir.absolutePath) {
                try {
                    downloadFromPlaylist(task, headers, downloadDir, controller, onProgress, getMediaSegments)
                } catch (error: KeyCertificateFailure) {
                    val refresh = refreshMediaSegments?.takeIf { tuning.automaticRefresh } ?: throw error
                    if (controller.isInterrupted()) throw CancellationException("Download interrupted by user")
                    val files = downloadDir.listFiles() ?: throw error
                    // A fresh playlist may describe different bytes at the same segment indices.
                    val mediaExtensions = setOf("ts", "m4s", "mp4", "mp3")
                    if (files.any { it.extension in mediaExtensions && it.isFile && it.length() > 0 }) throw error
                    AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun playlist refresh=start reason=key_certificate" }
                    downloadFromPlaylist(task, headers, downloadDir, controller, onProgress, refresh)
                }
            }
        }
    }

    private suspend fun downloadFromPlaylist(
        task: VideoTaskItem,
        headers: Map<String, String>,
        downloadDir: File,
        controller: FileBasedDownloadController,
        onProgress: (Progress) -> Unit,
        loadPlaylist: suspend (String, Map<String, String>) ->
            Pair<List<HlsPlaylistParser.MediaSegment>?, List<HlsPlaylistParser.MediaSegment>?>,
    ): File {
        return coroutineScope {
            val hlsTotalBytesDownloaded = AtomicLong(0L)
            val candidateGeneration = candidates?.generation() ?: 0L
            val rememberedOrigins = ConcurrentHashMap.newKeySet<String>()
            val hlsSegmentsCompleted = AtomicInteger(0)
            val startTime = System.currentTimeMillis()
            var removedPartialFiles = 0
            var removedPartialBytes = 0L
            for (file in downloadDir.listFiles().orEmpty()) {
                if (!file.isFile || !(file.name.endsWith(".part") || file.name.endsWith(".part.validator") ||
                        file.name.endsWith(".part.replacement"))) continue
                val bytes = file.length()
                if (!file.delete()) throw PermanentSegmentException("无法清理旧分段临时文件 ${file.name}")
                removedPartialFiles++
                removedPartialBytes += bytes
            }
            AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun mode=whole_segment startupCleanupFiles=$removedPartialFiles startupCleanupBytes=$removedPartialBytes ${tuning.diagnostic()}" }

            // 1. Get the list of media segments by calling the provided function
            val (videoSegmentsRaw, audioSegments) = loadPlaylist(task.url, headers)

            // Optimization: If audio-only is requested and separate audio tracks exist,
            // we don't need to download the video track at all.
            val videoSegments = if (isAudioOnlyExtract && !audioSegments.isNullOrEmpty()) {
                AppLogger.d("HLS: Audio-only extract requested and separate audio track found. Skipping video segments.")
                null
            } else {
                videoSegmentsRaw
            }

            if (videoSegments.isNullOrEmpty() && audioSegments.isNullOrEmpty()) {
                throw IOException("No media segments found in HLS playlist for the selected format.")
            }
            AppLogger.d("HLS: Found ${videoSegments?.size ?: 0} video and ${audioSegments?.size ?: 0} audio segments.")

            val isVideoFmp4 =
                !videoSegments.isNullOrEmpty() && (videoSegments.first() as? HlsPlaylistParser.UrlMediaSegment)?.initializationSegment != null
            val isAudioFmp4 =
                !audioSegments.isNullOrEmpty() && (audioSegments.first() as? HlsPlaylistParser.UrlMediaSegment)?.initializationSegment != null
            val videoExt = if (isVideoFmp4) "m4s" else "ts"
            val audioExt = if (isAudioFmp4) "m4s" else "ts"
            val totalSegmentsToDownload = (videoSegments?.size ?: 0) + (audioSegments?.size ?: 0)

            val retrying = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val stalled = ConcurrentHashMap<String, Long>()
            val expiredSegments = ConcurrentHashMap.newKeySet<String>()
            val sources = HlsSegmentSources(buildMap {
                videoSegments.orEmpty().forEachIndexed { index, item -> put(trackKey("HLS", index), item.url) }
                audioSegments.orEmpty().forEachIndexed { index, item -> put(trackKey("HLS-Audio", index), item.url) }
            })
            val sourceRevision = MutableStateFlow(0L)
            val refreshAttempts = AtomicLong(0)
            val refreshEnabled = tuning.automaticRefresh && refreshMediaSegments != null
            val attemptedUrls = ConcurrentHashMap<String, String>()
            val segmentAttempts = ConcurrentHashMap<String, AtomicInteger>()
            fun now() = TimeUnit.NANOSECONDS.toMillis(com.myAllVideoBrowser.util.DownloadClock.nanos())
            val taskStartedAt = now()
            val lastSegmentAt = AtomicLong(taskStartedAt)
            val lastDataAt = AtomicLong(taskStartedAt)
            val requestCount = AtomicInteger()
            val failureCount = AtomicInteger()
            val queuedCompletions = AtomicInteger()
            val progressLock = Any()
            fun reportProgress() = synchronized(progressLock) {
                val total = hlsTotalBytesDownloaded.get()
                val completed = hlsSegmentsCompleted.get()
                val estimated = (total / completed.coerceAtLeast(1) * totalSegmentsToDownload)
                    .coerceAtLeast(if (completed < totalSegmentsToDownload) total + 1 else total)
                val progress = DownloaderUtils.createSegmentsDownloadProgress(total, estimated, completed,
                    totalSegmentsToDownload, startTime, false)
                progress.info = progress.info.substringBefore('\n') + "\n" +
                    SegmentWaitStatus.message(totalSegmentsToDownload - completed, retrying.size,
                        now() - lastSegmentAt.get())
                onProgress(progress)
            }
            val activityNotice = { lastDataAt.set(now()) }
            val routes = com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentRoutePlanner()
            val retryState = SegmentRetryState(tuning[Parameter.FAILURE_LIMIT])
            fun downloader(recovering: Boolean) = SegmentDownloader(httpClient, headers, controller,
                maxAttempts = 1, onActivity = activityNotice,
                recoveryOnly = recovering, diagnosticTaskId = "${task.getMId().orEmpty()} run=$diagnosticRun",
                routePlanner = routes,
                retryIdleTimeoutMillis = tuning[Parameter.IDLE] * 1000L,
                retryDelayMillis = { tuning[Parameter.RETRY_DELAY].toLong() },
                restartFromZero = true, retryState = retryState, beforeAttempt = beforeAttempt,
                directNetworkHandle = directNetworkHandle,
                tuning = tuning,
                onRequest = { requestCount.incrementAndGet() },
                onQueuedCompletion = { queuedCompletions.incrementAndGet() },
                onFailure = { key ->
                    failureCount.incrementAndGet()
                    stalled.putIfAbsent(key, now())
                    retrying.add(key)
                }).also { if (tuning.avoidSlowHlsPeers) it.usePeerHealth(HlsPeerHealth.shared) }
            val segmentDownloader = downloader(false)
            val recoveryDownloader = downloader(true)
            val batch = RecoveringSegmentBatch(
                recoveryRounds = Int.MAX_VALUE,
                recoveryParallelism = tuning.recoverySlots(threadCount),
                shouldRetry = { it is AwaitingPlaylist || it is SegmentUrlUpdatedException || DownloadRecovery.retryableHlsError(it) },
                coolDown = {},
            )
            suspend fun beforeRecovery(item: Transfer, error: IOException) {
                val key = trackKey(item.prefix, item.index)
                retrying.add(key)
                if (error is SegmentUrlUpdatedException) return
                if (error is AwaitingPlaylist) {
                    val waitStarted = now()
                    AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} wait=playlist reason=address_unusable" }
                    while (refreshAttempts.get() <= error.version &&
                        sources.address(key, item.url) == attemptedUrls[key]) {
                        if (controller.isInterrupted()) throw CancellationException("Download interrupted")
                        delay(100)
                    }
                    AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} wait=playlist finishedMs=${now()-waitStarted} addressChanged=${sources.address(key, item.url) != attemptedUrls[key]}" }
                    return
                }
                val retryAfter = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<SegmentHttpException>().firstOrNull()?.retryAfter ?: 0
                val delayMillis = if (error is SegmentRecoveryExhaustedException) {
                    retryState.restartExhausted(item.file.absolutePath)
                    maxOf(tuning[Parameter.COOLDOWN] * 1000L, retryAfter).also {
                        AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} recovery cooldownMs=$it reason=no_saved_progress" }
                    }
                } else maxOf(tuning[Parameter.RETRY_DELAY].toLong(), retryAfter)
                if (delayMillis <= 0) return
                val waitStarted = now()
                if (!refreshEnabled || retryAfter > 0) delay(delayMillis)
                else withTimeoutOrNull(delayMillis) {
                    sourceRevision.first { sources.address(key, item.url) != attemptedUrls[key] }
                }
                if (error is SegmentRecoveryExhaustedException || retryAfter > 0)
                    AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} wait=retry requestedMs=$delayMillis actualMs=${now()-waitStarted} addressChanged=${sources.address(key, item.url) != attemptedUrls[key]}" }
            }
            suspend fun transfer(item: Transfer, recovering: Boolean): Long {
                val selected = if (recovering) recoveryDownloader else segmentDownloader
                val key = trackKey(item.prefix, item.index)
                val url = sources.address(key, item.url)
                val previous = attemptedUrls.put(key, url)
                if (previous != null && previous != url) {
                    val oldAddress = previous.toHttpUrlOrNull()
                    val newAddress = url.toHttpUrlOrNull()
                    val change = if (oldAddress?.host != newAddress?.host) "host" else "signature_or_query"
                    AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} addressChange=$change fromHost=${oldAddress?.host} toHost=${newAddress?.host} mode=whole fromByte=0" }
                }
                val priorRefresh = refreshAttempts.get()
                val attempt = segmentAttempts.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()
                try {
                    return selected.download(url, item.file, item.prefix, item.index, diagnosticAttempt = attempt) {
                        sources.address(key, item.url).takeIf { stalled.containsKey(key) }
                    }.also {
                        if (item.prefix in setOf("HLS", "HLS-Audio")) {
                            val origin = DownloadSourceCandidates.origin(url)
                            if (origin != null && rememberedOrigins.add(origin)) runCatching {
                                candidates?.succeeded(task.url, url, candidateGeneration)
                            }.onFailure { AppLogger.download("HLS task=${task.getMId()} candidate save=failed reason=${it.message}") }
                        }
                        stalled.remove(key)
                        expiredSegments.remove(key)
                        attemptedUrls.remove(key)
                        segmentAttempts.remove(key)
                        sources.completed(key)
                    }
                } catch (expired: ExpiredSegmentUrlException) {
                    if (!refreshEnabled || item.prefix !in setOf("HLS", "HLS-Audio")) throw expired
                    stalled.putIfAbsent(key, now())
                    expiredSegments.add(key)
                    retrying.add(key)
                    if (sources.failed(key, url)) {
                        sourceRevision.update { it + 1 }
                        throw SegmentUrlUpdatedException()
                    }
                    throw AwaitingPlaylist(priorRefresh, expired)
                } catch (error: IOException) {
                    if (error !is SegmentUrlUpdatedException && sources.failed(key, url)) {
                        sourceRevision.update { it + 1 }
                        AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun segment=${item.index} source=rotated fromHost=${url.toHttpUrlOrNull()?.host} toHost=${sources.address(key, item.url).toHttpUrlOrNull()?.host} reason=${error.javaClass.simpleName}" }
                    }
                    throw error
                }
            }
            suspend fun prerequisite(url: String, file: File, prefix: String, index: Any): Long {
                var bytes = 0L
                batch.download(listOf(Transfer(url, file, prefix, index)), 1, onRecovery = ::beforeRecovery) { item, recovering ->
                    bytes = transfer(item, recovering)
                }
                return bytes
            }

            // --- Download Initialization Segments (for fMP4) ---
            if (isVideoFmp4 && !videoSegments.isNullOrEmpty()) {
                val initSegment =
                    (videoSegments.first() as HlsPlaylistParser.UrlMediaSegment).initializationSegment!!
                val initFile = downloadDir.resolve("init_video.mp4")
                if (!initFile.exists() || initFile.length() == 0L) {
                    AppLogger.d("HLS (fMP4): Downloading video init segment from ${initSegment.url}")
                    val downloadedBytes =
                        prerequisite(initSegment.url, initFile, "HLS-Init", 0)
                    hlsTotalBytesDownloaded.addAndGet(downloadedBytes)
                }
            }
            if (isAudioFmp4 && !audioSegments.isNullOrEmpty()) {
                val initSegment =
                    (audioSegments.first() as HlsPlaylistParser.UrlMediaSegment).initializationSegment!!
                val initFile = downloadDir.resolve("init_audio.mp4")
                if (!initFile.exists() || initFile.length() == 0L) {
                    AppLogger.d("HLS (fMP4): Downloading audio init segment from ${initSegment.url}")
                    val downloadedBytes =
                        prerequisite(initSegment.url, initFile, "HLS-Init", 1)
                    hlsTotalBytesDownloaded.addAndGet(downloadedBytes)
                }
            }

            retrying.clear() // Successfully downloaded init files must not remain in the retry count.
            // --- Download Encryption Keys (for TS) ---
            for ((prefix, segments) in listOf("segment" to videoSegments, "audio_segment" to audioSegments)) {
                segments.orEmpty().mapNotNull { (it as? HlsPlaylistParser.UrlMediaSegment)?.encryptionKey }
                    .distinctBy { it.uri }.forEach { key ->
                    val keyFile = DownloaderUtils.encryptionKeyFile(downloadDir, prefix, key.uri)
                    if (!keyFile.isFile || keyFile.length() != 16L) {
                        keyFile.delete()
                        try {
                            prerequisite(key.uri, keyFile, "HLS-Key", keyFile.name)
                        } catch (error: IOException) {
                            routes.closeRankedClients()
                            if (generateSequence<Throwable>(error) { it.cause }.any { it is SSLPeerUnverifiedException }) {
                                throw KeyCertificateFailure(error)
                            }
                            throw error
                        }
                        if (keyFile.length() != 16L) {
                            keyFile.delete()
                            throw IOException("Invalid HLS encryption key length")
                        }
                    }
                }
            }

            // 2. Handle Resuming: Calculate initial progress from already downloaded files
            retrying.clear()
            val alreadyDownloadedVideoIndices = mutableSetOf<Int>()
            videoSegments?.forEachIndexed { index, _ ->
                val segmentFile = downloadDir.resolve("segment_${"%05d".format(index)}.$videoExt")
                if (segmentFile.exists() && segmentFile.length() > 0) {
                    alreadyDownloadedVideoIndices.add(index)
                }
            }

            val alreadyDownloadedAudioIndices = mutableSetOf<Int>()
            audioSegments?.forEachIndexed { index, _ ->
                val segmentFile =
                    downloadDir.resolve("audio_segment_${"%05d".format(index)}.$audioExt")
                if (segmentFile.exists() && segmentFile.length() > 0) {
                    alreadyDownloadedAudioIndices.add(index)
                }
            }

            val initialVideoSize = alreadyDownloadedVideoIndices.sumOf { index ->
                downloadDir.resolve("segment_${"%05d".format(index)}.$videoExt").length()
            }
            val initialAudioSize = alreadyDownloadedAudioIndices.sumOf { index ->
                downloadDir.resolve("audio_segment_${"%05d".format(index)}.$audioExt").length()
            }

            val initialTotalDownloaded = initialVideoSize + initialAudioSize
            val initialSegmentsCompleted =
                alreadyDownloadedVideoIndices.size + alreadyDownloadedAudioIndices.size

            hlsTotalBytesDownloaded.addAndGet(initialTotalDownloaded)
            hlsSegmentsCompleted.set(initialSegmentsCompleted)

            if (initialSegmentsCompleted > 0) {
                val info =
                    "HLS Resumed: ${alreadyDownloadedVideoIndices.size}/${videoSegments?.size ?: 0} video and ${alreadyDownloadedAudioIndices.size}/${audioSegments?.size ?: 0} audio segments already present."
                AppLogger.d(info)
                if (initialSegmentsCompleted < totalSegmentsToDownload) {
                    val avgSegmentSize = initialTotalDownloaded / initialSegmentsCompleted
                    val estimatedOverallTotal = avgSegmentSize * totalSegmentsToDownload
                    onProgress(Progress(initialTotalDownloaded, estimatedOverallTotal, info))
                }
            }

            // 3. Keep healthy work running even if one segment exhausts its first retry budget.
            val pending = mutableListOf<Transfer>()
            val maxSegmentsCount = maxOf(videoSegments?.size ?: 0, audioSegments?.size ?: 0)
            for (i in 0 until maxSegmentsCount) {
                videoSegments?.getOrNull(i)?.let { segment ->
                    if (!alreadyDownloadedVideoIndices.contains(i)) {
                        pending.add(Transfer(segment.url, downloadDir.resolve("segment_${"%05d".format(i)}.$videoExt"), "HLS", i))
                    }
                }
                audioSegments?.getOrNull(i)?.let { segment ->
                    if (!alreadyDownloadedAudioIndices.contains(i)) {
                        pending.add(Transfer(segment.url, downloadDir.resolve("audio_segment_${"%05d".format(i)}.$audioExt"), "HLS-Audio", i))
                    }
                }
            }
            val statusJob = launch {
                var lastSummaryAt = now()
                while (isActive) {
                    delay(2500)
                    reportProgress()
                    val time = now()
                    if (time - lastSummaryAt >= 30000) {
                        AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun summary completed=${hlsSegmentsCompleted.get()}/$totalSegmentsToDownload retrying=${retrying.size} requests=${requestCount.get()} failedAttempts=${failureCount.get()} elapsedMs=${time-taskStartedAt} lastCompleteAgeMs=${time-lastSegmentAt.get()} lastDataAgeMs=${time-lastDataAt.get()}" }
                        lastSummaryAt = time
                    }
                }
            }
            val refreshJob = if (refreshEnabled) launch {
                val refreshClient = httpClient.newBuilder().callTimeout(tuning[Parameter.PLAYLIST].toLong(), TimeUnit.SECONDS).build()
                var lastRefresh: Long? = null
                while (isActive && !controller.isInterrupted()) {
                    delay(250)
                    val time = now()
                    if ((expiredSegments.isEmpty() && stalled.values.none { time - it >= tuning[Parameter.REFRESH_AFTER] * 1000L }) ||
                        lastRefresh?.let { time - it < tuning[Parameter.REFRESH_INTERVAL] * 1000L } == true) continue
                    lastRefresh = time
                    val refreshStarted = now()
                    try {
                        AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun playlist refresh=start reason=${if (expiredSegments.isEmpty()) "failed_segment_no_progress" else "segment_address_unusable"} failedSegments=${stalled.size} completed=${hlsSegmentsCompleted.get()}/$totalSegmentsToDownload" }
                        val (freshVideo, freshAudio) = refreshMediaSegments.invoke(task.url, headers)
                        val tracks = listOf(
                            Triple("HLS", videoSegments, freshVideo),
                            Triple("HLS-Audio", audioSegments, freshAudio),
                        )
                        val replacements = mutableMapOf<String, String>()
                        var compatible = true
                        for ((prefix, original, refreshed) in tracks) {
                            if (original.isNullOrEmpty()) {
                                if (!(prefix == "HLS" && isAudioOnlyExtract && !audioSegments.isNullOrEmpty()) &&
                                    !refreshed.isNullOrEmpty()) compatible = false
                                continue
                            }
                            val matched = HlsPlaylistRefresh.match(original, refreshed.orEmpty())
                            if (matched == null) { compatible = false; break }
                            val filePrefix = if (prefix == "HLS") "segment" else "audio_segment"
                            val initName = if (prefix == "HLS") "init_video.mp4" else "init_audio.mp4"
                            for (aux in matched.auxiliary) {
                                val file = if (aux.key) DownloaderUtils.encryptionKeyFile(downloadDir, filePrefix, aux.oldUrl)
                                    else downloadDir.resolve(initName)
                                if (!matchesSavedFile(refreshClient, aux.newUrl, file, headers, controller)) {
                                    compatible = false
                                    break
                                }
                            }
                            if (!compatible) break
                            matched.urls.forEachIndexed { index, url -> replacements[trackKey(prefix, index)] = url }
                        }
                        if (compatible) {
                            val before = pending.associate { item -> trackKey(item.prefix, item.index) to sources.address(trackKey(item.prefix, item.index), item.url) }
                            sources.refresh(replacements)
                            sourceRevision.update { it + 1 }
                            val changed = pending.count { item ->
                                val key = trackKey(item.prefix, item.index)
                                key in stalled.keys && sources.address(key, item.url) != before[key]
                            }
                            val hostChanged = pending.count { item ->
                                val key = trackKey(item.prefix, item.index)
                                stalled.containsKey(key) && sources.address(key, item.url).toHttpUrlOrNull()?.host !=
                                    (before[key] ?: item.url).toHttpUrlOrNull()?.host
                            }
                            val queryChanged = pending.count { item ->
                                val key = trackKey(item.prefix, item.index)
                                stalled.containsKey(key) && sources.address(key, item.url).toHttpUrlOrNull()?.encodedQuery !=
                                    (before[key] ?: item.url).toHttpUrlOrNull()?.encodedQuery
                            }
                            AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun playlist refresh=verified changedFailedSegments=$changed hostChangedSegments=$hostChanged queryChangedSegments=$queryChanged elapsedMs=${now()-refreshStarted}" }
                        } else AppLogger.download("HLS task=${task.getMId()} run=$diagnosticRun playlist refresh=incompatible checkpoint=retained elapsedMs=${now()-refreshStarted}")
                    } catch (error: PermanentSegmentException) {
                        if (!controller.isInterrupted() && stalled.isNotEmpty()) throw error
                    } catch (error: IOException) {
                        AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun playlist refresh=failed elapsedMs=${now()-refreshStarted} reason=${error.message}" }
                    } finally {
                        refreshAttempts.incrementAndGet()
                    }
                }
            } else null
            // A remembered host is only a probe. Byte-for-byte proof against one completed
            // segment is required before routing any missing segment to that origin.
            val candidateJob = if (refreshEnabled && candidates != null) launch {
                val probed = mutableSetOf<String>()
                val probeClient = httpClient.newBuilder().cache(null)
                    .callTimeout(tuning[Parameter.CANDIDATE_PROBE].toLong(), TimeUnit.SECONDS).build()
                while (isActive && !controller.isInterrupted()) {
                    delay(250)
                    if (stalled.values.none { now() - it >= tuning[Parameter.REFRESH_AFTER] * 1000L }) continue
                    for ((prefix, segments, ext) in listOf(
                        Triple("HLS", videoSegments, videoExt), Triple("HLS-Audio", audioSegments, audioExt))) {
                        val filePrefix = if (prefix == "HLS") "segment" else "audio_segment"
                        val sample = segments.orEmpty().withIndex().lastOrNull { (index, _) ->
                            val file = downloadDir.resolve("${filePrefix}_${"%05d".format(index)}.$ext")
                            file.isFile && file.length() > 0
                        } ?: continue
                        // A shared intro alone is weak evidence for a multi-segment video.
                        if (sample.index == 0 && segments.orEmpty().size > 1) continue
                        val sampleFile = downloadDir.resolve("${filePrefix}_${"%05d".format(sample.index)}.$ext")
                        val sampleUrl = sources.primary(trackKey(prefix, sample.index), sample.value.url)
                        for (probeUrl in candidates.alternatives(task.url, sampleUrl)) {
                            val endpoint = probeUrl.toHttpUrlOrNull() ?: continue
                            if (!probed.add("$prefix:${endpoint.encodedPath.substringBeforeLast('/')}:${DownloadSourceCandidates.origin(probeUrl)}")) continue
                            try {
                                val verified = matchesSavedFile(probeClient, probeUrl, sampleFile, headers, controller)
                                AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun candidate host=${endpoint.host} proof=completed_segment verified=$verified sample=${sample.index}" }
                                if (!verified) continue
                                val changed = sources.verified(prefix, sampleUrl, probeUrl)
                                sourceRevision.update { it + 1 }
                                AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun candidate host=${endpoint.host} activatedSegments=$changed availableForLaterFailures=true" }
                            } catch (error: IOException) {
                                AppLogger.downloadDetail { "HLS task=${task.getMId()} run=$diagnosticRun candidate host=${endpoint.host} proof=failed reason=${error.message}" }
                            }
                        }
                    }
                }
            } else null
            try {
                batch.download(pending, threadCount, onRecovery = ::beforeRecovery) { item, recovering ->
                    val bytes = transfer(item, recovering)
                    synchronized(progressLock) {
                        retrying.remove("${item.prefix}:${item.index}")
                        hlsSegmentsCompleted.incrementAndGet()
                        hlsTotalBytesDownloaded.addAndGet(bytes)
                        lastSegmentAt.set(now())
                        reportProgress()
                    }
                }
            } finally {
                routes.closeRankedClients()
                statusJob.cancelAndJoin()
                refreshJob?.cancelAndJoin()
                candidateJob?.cancelAndJoin()
            }

            // After all jobs are done, a final check for interruption is crucial.
            if (controller.isInterrupted()) {
                throw CancellationException("Download was interrupted after segment downloads.")
            }

            check(hlsSegmentsCompleted.get() == totalSegmentsToDownload) { "分段未全部完成，不能合并" }
            val finalDownloadedBytes = hlsTotalBytesDownloaded.get()
            AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun segments=complete " +
                "count=${hlsSegmentsCompleted.get()}/$totalSegmentsToDownload bytes=$finalDownloadedBytes " +
                "requests=${requestCount.get()} failedAttempts=${failureCount.get()} " +
                "queuedAtLeast1s=${queuedCompletions.get()} elapsedMs=${now()-taskStartedAt}" }
            val mergeStarted = now()
            AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun stage=merge start" }
            onMergeProgress(Progress(0, finalDownloadedBytes), task.apply {
                this.taskState = VideoTaskState.PREPARE
                this.lineInfo = "合并中…"
            });

            AppLogger.d("HLS: All segments downloaded successfully. Starting merge.")
            val extension = if (isAudioOnlyExtract) "mp3" else "mp4"
            val finalOutputFile = downloadDir.resolve("merged_output.$extension")
            val mergeFlagFile = downloadDir.resolve("merge_in_progress.flag")

            if (finalOutputFile.isFile && finalOutputFile.length() > 0 && !mergeFlagFile.exists()) {
                AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun stage=merge reusedOutput=true outputBytes=${finalOutputFile.length()}" }
                return@coroutineScope finalOutputFile
            }

            mergeFlagFile.createNewFile()

            // 4. Merge all segments using FFmpeg
            val mergeSession = DownloaderUtils.mergeHlsSegments(
                downloadDir,
                videoSegments,
                audioSegments,
                finalOutputFile.absolutePath,
                videoCodec,
                isAudioOnlyExtract,
                logLifecycle = false,
                onMergeProgress = { percentage ->
                    onMergeProgress(
                        Progress(finalDownloadedBytes * percentage / 100, finalDownloadedBytes),
                        task.apply {
                            this.lineInfo = if (percentage >= 100) "合并中… 正在整理文件（已用 ${(now()-mergeStarted)/1000} 秒）"
                                else "合并中… $percentage%（已用 ${(now()-mergeStarted)/1000} 秒）"
                            this.taskState = VideoTaskState.PREPARE
                        });
                }
            )
            if (ReturnCode.isSuccess(mergeSession.returnCode) && finalOutputFile.isFile && finalOutputFile.length() > 0) {
                mergeFlagFile.delete()
            } else {
                AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun stage=merge failed elapsedMs=${now()-mergeStarted} code=${mergeSession.returnCode}" }
                throw IOException("FFmpeg failed to merge segments. Return code: ${mergeSession.returnCode}. Logs: ${mergeSession.allLogsAsString}")
            }

            AppLogger.download { "HLS task=${task.getMId()} run=$diagnosticRun stage=merge complete elapsedMs=${now()-mergeStarted} outputBytes=${finalOutputFile.length()} totalElapsedMs=${now()-taskStartedAt}" }
            finalOutputFile
        }
    }
}
