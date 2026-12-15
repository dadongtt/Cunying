package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.antonkarpenko.ffmpegkit.FFmpegKit
import com.antonkarpenko.ffmpegkit.FFmpegSession
import com.antonkarpenko.ffmpegkit.ReturnCode
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.FileUtil
import com.myAllVideoBrowser.util.downloaders.generic_downloader.workers.Progress
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

object DownloaderUtils {
    fun encryptionKeyFile(dir: File, prefix: String, uri: String): File {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
        return dir.resolve("${prefix}_key_$hash.key")
    }

    /**
     * This is the MERGE logic, now living in a central utility location.
     * With progress reporting.
     *
     * This version uses executeAsync and blocks until completion to fit the synchronous
     * nature of the calling HlsLiveDownloader.
     */
    fun mergeHlsSegments(
        hlsTmpDir: File,
        videoSegments: List<HlsPlaylistParser.MediaSegment>?,
        audioSegments: List<HlsPlaylistParser.MediaSegment>?,
        finalOutputPath: String,
        videoCodec: String?,
        isAudioOnlyExtract: Boolean = false,
        logLifecycle: Boolean = true,
        onMergeProgress: ((percentage: Int) -> Unit)? = null
    ): FFmpegSession {
        val arguments = mutableListOf<String>()

        val isVideoFmp4 = !videoSegments.isNullOrEmpty() &&
                (videoSegments.first() as? HlsPlaylistParser.UrlMediaSegment)?.initializationSegment != null
        val isAudioFmp4 = !audioSegments.isNullOrEmpty() &&
                (audioSegments.first() as? HlsPlaylistParser.UrlMediaSegment)?.initializationSegment != null

        // --- Video Input ---
        if (!videoSegments.isNullOrEmpty()) {
            if (isVideoFmp4) {
                val concatenatedVideoFile = createConcatenatedFmp4File(
                    hlsTmpDir,
                    videoSegments,
                    "video"
                )
                arguments.add("-i")
                arguments.add(concatenatedVideoFile.absolutePath)
            } else {
                val videoPlaylistFile = createTsPlaylistFile(
                    hlsTmpDir,
                    videoSegments,
                    "segment_",
                    "video.m3u8",
                    "video_encryption.key"
                )
                addPlaylistArguments(arguments, videoPlaylistFile)
            }
        }

        // --- Audio Input ---
        if (!audioSegments.isNullOrEmpty()) {
            if (isAudioFmp4) {
                val concatenatedAudioFile = createConcatenatedFmp4File(
                    hlsTmpDir,
                    audioSegments,
                    "audio"
                )
                arguments.add("-i")
                arguments.add(concatenatedAudioFile.absolutePath)
            } else {
                val audioPlaylistFile = createTsPlaylistFile(
                    hlsTmpDir,
                    audioSegments,
                    "audio_segment_",
                    "audio.m3u8",
                    "audio_encryption.key"
                )
                addPlaylistArguments(arguments, audioPlaylistFile)
            }
        }

        if (videoSegments.isNullOrEmpty() && audioSegments.isNullOrEmpty()) {
            throw IOException("Cannot merge segments: No video or audio segments were provided.")
        }

        // --- Calculate Total Duration for Progress ---
        val totalDurationSeconds = (videoSegments?.sumOf { it.duration } ?: 0.0) +
                (audioSegments?.takeIf { videoSegments.isNullOrEmpty() }?.sumOf { it.duration }
                    ?: 0.0)

        // --- Final FFmpeg Arguments ---
        arguments.apply {
            val hasVideo = !videoSegments.isNullOrEmpty()
            val hasAudio = !audioSegments.isNullOrEmpty()

            add("-y") // Overwrite output file

            if (isAudioOnlyExtract) {
                add("-vn")
                if (hasAudio && hasVideo) {
                    add("-map"); add("1:a?")
                } else {
                    add("-map"); add("0:a?")
                }
                add("-c:a"); add("libmp3lame")
                add("-q:a"); add("2")
                // NO aac_adtstoasc or faststart for MP3
            } else {
                when {
                    hasVideo && hasAudio -> {
                        add("-map"); add("0:v?"); add("-map"); add("1:a?")
                    }

                    hasVideo -> {
                        add("-map"); add("0")
                    }

                    hasAudio -> {
                        add("-map"); add("0:a?")
                    }
                }

                if (videoCodec?.startsWith("hvc1") == true || videoCodec?.startsWith("dvh1") == true) {
                    add("-c:v"); add("libx264")
                    add("-preset"); add("ultrafast")
                    add("-crf"); add("26")
                    add("-pix_fmt"); add("yuv420p")
                    if (hasAudio) add("-c:a"); add("copy")
                } else {
                    add("-c"); add("copy")
                }

                // Bitstream filter is only needed (and only supports) AAC in TS containers when copying to MP4
                if (!isVideoFmp4 && !isAudioFmp4) {
                    add("-bsf:a"); add("aac_adtstoasc")
                }

                if (finalOutputPath.endsWith(".mp4", true) || finalOutputPath.endsWith(
                        ".mov",
                        true
                    )
                ) {
                    add("-movflags"); add("+faststart")
                }
            }

            add(finalOutputPath)
        }

        AppLogger.d("DownloaderUtils: Executing HLS merge with arguments: $arguments")

        val latch = CountDownLatch(1)
        lateinit var finalSession: FFmpegSession
        val isFinished = AtomicBoolean(false)
        val lastActivity = AtomicLong(com.myAllVideoBrowser.util.DownloadClock.nanos())
        val mergeStarted = com.myAllVideoBrowser.util.DownloadClock.millis()
        val lastPercentage = java.util.concurrent.atomic.AtomicInteger(0)
        onMergeProgress?.invoke(0)
        if (logLifecycle) AppLogger.download("merge stage=start output=${File(finalOutputPath).name} args=$arguments")

        // 1. Execute FFmpeg asynchronously
        val session = FFmpegKit.executeWithArgumentsAsync(
            arguments.toTypedArray(),
            { completedSession -> // This callback runs when the command finishes
                finalSession = completedSession
                isFinished.set(true)
                // If the command failed, log the reason.
                if (!ReturnCode.isSuccess(completedSession.returnCode)) {
                    AppLogger.e("FFmpeg merge failed with return code ${completedSession.returnCode}. Log: ${completedSession.allLogsAsString}")
                }
                latch.countDown() // Release the latch
            },
            { log ->
                lastActivity.set(com.myAllVideoBrowser.util.DownloadClock.nanos())
                // Log callback (optional, but good for debugging)
                if (log.message.contains("error", true) || log.message.contains("warning", true) ||
                    log.message.contains("second pass", true)) AppLogger.download("merge ffmpeg=${log.message}")
            },
            { statistics ->
                lastActivity.set(com.myAllVideoBrowser.util.DownloadClock.nanos())
                // 2. This is the statistics callback for progress
                if (!isFinished.get() && onMergeProgress != null && totalDurationSeconds > 0) {
                    val totalDurationMillis = (totalDurationSeconds * 1000).toLong()
                    val currentTimeMillis = statistics.time
                    if (currentTimeMillis > 0) {
                        val percentage = ((currentTimeMillis * 100) / totalDurationMillis).toInt()
                        lastPercentage.set(percentage.coerceIn(0, 100))
                    }
                }
            })

        // 3. Block the current thread until the FFmpeg command completes
        try {
            var lastOutputSize = 0L
            var lastReported = 0L
            while (!latch.await(1, TimeUnit.SECONDS)) {
                val now = com.myAllVideoBrowser.util.DownloadClock.millis()
                if (now - lastReported >= 2000) {
                    onMergeProgress?.invoke(lastPercentage.get())
                    lastReported = now
                }
                val outputSize = File(finalOutputPath).length()
                if (outputSize != lastOutputSize) {
                    lastOutputSize = outputSize
                    lastActivity.set(com.myAllVideoBrowser.util.DownloadClock.nanos())
                }
                if (com.myAllVideoBrowser.util.DownloadClock.nanos() - lastActivity.get() > TimeUnit.MINUTES.toNanos(3)) {
                    FFmpegKit.cancel(session.sessionId)
                    throw IOException("视频封装连续 3 分钟没有进展，已停止并保留临时文件，可重试。")
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            // If the wait is interrupted, try to cancel the FFmpeg job
            FFmpegKit.cancel(session.sessionId)
            throw IOException("FFmpeg merge was interrupted.", e)
        }

        // 4. Return the completed session
        if (ReturnCode.isSuccess(finalSession.returnCode)) {
            com.myAllVideoBrowser.util.MediaOutputVerifier.verify(File(finalOutputPath), (totalDurationSeconds * 1000).toLong())
        }
        if (logLifecycle) AppLogger.download("merge stage=finished elapsedMs=${com.myAllVideoBrowser.util.DownloadClock.millis()-mergeStarted} outputBytes=${File(finalOutputPath).length()} returnCode=${finalSession.returnCode}")
        if (ReturnCode.isSuccess(finalSession.returnCode)) onMergeProgress?.invoke(100)
        return finalSession
    }

    /**
     * Downloads an HLS encryption key. This method is thread-safe and can be called from any downloader.
     *
     * @param httpClient The OkHttpClient to use for the request.
     * @param uri The URL of the key file.
     * @param keyFile The destination file to save the key.
     * @param headers The headers to include in the request.
     * @throws IOException if the download fails.
     */
    @Throws(IOException::class)
    fun downloadKey(
        httpClient: OkHttpClient,
        uri: String,
        keyFile: File,
        headers: okhttp3.Headers
    ) {
        try {
            val request = Request.Builder().url(uri).headers(headers).build()
            httpClient.newCall(request).execute()
                .use { response ->
                    if (!response.isSuccessful) throw IOException("Failed to download key file. HTTP ${response.code}")
                    response.body.use { keyFile.writeBytes(it.bytes()) }
                    AppLogger.d("HLS: Encryption key downloaded to ${keyFile.absolutePath}")
                }
        } catch (e: Throwable) {
            throw IOException(
                "Failed to download HLS encryption key: ${e.message}",
                e
            )
        }
    }

    fun calculateEta(startTime: Long, currentBytes: Long, totalBytes: Long): String {
        val elapsedMs = System.currentTimeMillis() - startTime
        if (elapsedMs <= 0 || currentBytes <= 0 || totalBytes <= 0) return ""

        val bytesPerMs = currentBytes.toDouble() / elapsedMs
        val remainingBytes = totalBytes - currentBytes
        if (remainingBytes <= 0) return ""

        val remainingMs = (remainingBytes / bytesPerMs).toLong()
        val seconds = (remainingMs / 1000) % 60
        val minutes = (remainingMs / (1000 * 60)) % 60
        val hours = (remainingMs / (1000 * 60 * 60))

        return when {
            hours > 0 -> "ETA:(${hours}h ${minutes}m)"
            minutes > 0 -> "ETA:(${minutes}m ${seconds}s)"
            else -> "ETA:(${seconds}s)"
        }
    }

    fun createSegmentsDownloadProgress(
        currentTotalDownloaded: Long,
        totalToDownload: Long,
        completedSegments: Int,
        totalSegments: Int,
        startTime: Long,
        isMpd: Boolean
    ): Progress {
        val currentReadable = FileUtil.getFileSizeReadable(currentTotalDownloaded.toDouble())
        val totalReadable = FileUtil.getFileSizeReadable(totalToDownload.toDouble())

        val percents = completedSegments / totalSegments.toDouble() * 100
        val etaMessage = if (isMpd) calculateEta(startTime, currentTotalDownloaded, totalToDownload)
            else SegmentWaitStatus.message(totalSegments - completedSegments, 0, 0)
        val typeString = if (isMpd) "MPD" else "HLS"

        return Progress(
            currentTotalDownloaded,
            totalToDownload,
            "$typeString: ${
                String.format(
                    "%.2f",
                    percents
                )
            }% ${currentReadable}/${totalReadable} segments: $completedSegments / $totalSegments\n$etaMessage"
        )
    }

    /**
     * Creates a single MP4 file by concatenating an fMP4 init segment and all media segments.
     */
    private fun createConcatenatedFmp4File(
        hlsTmpDir: File,
        segments: List<HlsPlaylistParser.MediaSegment>,
        prefix: String // "video" or "audio"
    ): File {
        val initFile = hlsTmpDir.resolve("init_$prefix.mp4")
        val concatenatedFile = hlsTmpDir.resolve("concatenated_$prefix.mp4")

        try {
            concatenatedFile.outputStream().use { output ->
                // 1. Write the pre-downloaded initialization segment
                if (!initFile.exists()) {
                    throw IOException("fMP4 init segment file not found for $prefix: ${initFile.absolutePath}")
                }
                AppLogger.d("HLS (fMP4): Reading $prefix init segment from ${initFile.absolutePath}")
                output.write(initFile.readBytes())

                // 2. Append all corresponding media segments
                segments.forEachIndexed { index, _ ->
                    val filePrefix = if (prefix == "video") "segment_" else "audio_segment_"
                    val segmentFile = hlsTmpDir.resolve("${filePrefix}${"%05d".format(index)}.m4s")

                    if (segmentFile.exists()) {
                        output.write(segmentFile.readBytes())
                    } else {
                        // Keep a fallback for .ts just in case, but .m4s is expected for fMP4
                        val tsFile = File(segmentFile.path.replace(".m4s", ".ts"))
                        if (tsFile.exists()) {
                            output.write(tsFile.readBytes())
                        } else {
                            AppLogger.w("HLS (fMP4): Could not find $prefix segment file: ${segmentFile.name}")
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            throw IOException(
                "Failed to create concatenated fMP4 file for $prefix: ${e.message}",
                e
            )
        }
        AppLogger.d("HLS (fMP4): All $prefix segments concatenated into ${concatenatedFile.absolutePath}")
        return concatenatedFile
    }

    /**
     * Creates a .m3u8 (encrypted) or .txt (unencrypted) playlist file for TS segments.
     */
    internal fun createTsPlaylistFile(
        hlsTmpDir: File,
        segments: List<HlsPlaylistParser.MediaSegment>,
        filePrefix: String,
        playlistName: String,
        keyFileName: String
    ): File {
        val firstSegment = segments.firstOrNull() as? HlsPlaylistParser.UrlMediaSegment
        val key = firstSegment?.encryptionKey
        val isEncrypted = segments.any { (it as? HlsPlaylistParser.UrlMediaSegment)?.encryptionKey != null }

        val finalPlaylistName = if (isEncrypted) playlistName.replace(".txt", ".m3u8")
        else playlistName.replace(".m3u8", ".txt")

        val playlistFile = hlsTmpDir.resolve(finalPlaylistName)

        val playlistContent = buildString {
            if (isEncrypted) {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-VERSION:3")
                appendLine("#EXT-X-TARGETDURATION:${kotlin.math.ceil(segments.maxOf { it.duration }).toInt().coerceAtLeast(1)}")
                appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            }

            var previousKey: HlsPlaylistParser.HlsEncryptionKey? = null
            segments.forEachIndexed { index, segment ->
                // Assuming TS segments are saved with a predictable name
                val segmentFile = hlsTmpDir.resolve("${filePrefix}${"%05d".format(index)}.ts")
                if (isEncrypted) {
                    val currentKey = (segment as? HlsPlaylistParser.UrlMediaSegment)?.encryptionKey
                    if (currentKey != previousKey) {
                        if (currentKey == null) appendLine("#EXT-X-KEY:METHOD=NONE")
                        else {
                            if (currentKey.method != "AES-128") throw IOException("Unsupported HLS encryption: ${currentKey.method}")
                            val keyPath = encryptionKeyFile(hlsTmpDir, filePrefix.trimEnd('_'), currentKey.uri)
                                .takeIf { it.isFile && it.length() == 16L }
                                ?: hlsTmpDir.resolve(keyFileName).takeIf {
                                    currentKey.uri == key?.uri && it.isFile && it.length() == 16L
                                } ?: throw IOException("HLS encryption key missing or incomplete")
                            val iv = currentKey.iv?.removePrefix("0x")?.removePrefix("0X")?.let {
                                if (it.length > 32 || !it.matches(Regex("[0-9a-fA-F]+"))) throw IOException("Invalid HLS IV")
                                ",IV=0x${it.padStart(32,'0')}"
                            }.orEmpty()
                            appendLine("#EXT-X-KEY:METHOD=${currentKey.method},URI=\"${keyPath.name}\"$iv")
                        }
                        previousKey = currentKey
                    }
                    if (index > 0 && segment.discontinuity) appendLine("#EXT-X-DISCONTINUITY")
                    appendLine("#EXTINF:${segment.duration},")
                    appendLine(segmentFile.name)
                } else {
                    appendLine("file '${segmentFile.absolutePath}'")
                    // Explicit playlist durations prevent TS probing from estimating a short timeline.
                    appendLine("duration ${segment.duration}")
                }
            }

            if (isEncrypted) {
                appendLine("#EXT-X-ENDLIST")
            }
        }
        playlistFile.writeText(playlistContent)
        AppLogger.d("Created playlist file: ${playlistFile.name}")
        return playlistFile
    }

    private fun addPlaylistArguments(arguments: MutableList<String>, playlistFile: File) {
        val isEncrypted = playlistFile.extension == "m3u8"
        arguments.apply {
            if (isEncrypted) {
                add("-protocol_whitelist"); add("file,pipe,crypto")
                add("-allowed_extensions"); add("ALL")
            } else {
                add("-f"); add("concat")
                add("-safe"); add("0")
            }
            add("-i"); add(playlistFile.absolutePath)
        }
    }
}
