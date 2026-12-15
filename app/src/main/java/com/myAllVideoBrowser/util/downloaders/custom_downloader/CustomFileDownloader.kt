package com.myAllVideoBrowser.util.downloaders.custom_downloader

import com.myAllVideoBrowser.util.AppLogger
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Date
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import java.io.IOException
import java.util.concurrent.TimeUnit

interface DownloadListener {
    fun onSuccess()

    fun onFailure(e: Throwable)

    fun onProgressUpdate(downloadedBytes: Long, totalBytes: Long)

    fun onChunkProgressUpdate(downloadedBytes: Long, allBytesChunk: Long, chunkIndex: Int)

    fun onChunkFailure(e: Throwable, index: CustomFileDownloader.Chunk)
}

class CustomFileDownloader(
    private val url: URL,
    // File is always must be placed in folder with file name without extension
    private val file: File,
    private val threadCount: Int,
    private val headers: Map<String, String>,
    client: OkHttpClient,
    private val listener: DownloadListener?,
    private val isForceStreamDownloadMode: Boolean,
) {
    private val client = client.newBuilder().dispatcher(okhttp3.Dispatcher()).readTimeout(
        com.myAllVideoBrowser.util.downloaders.DownloadTuning.current()[
            com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter.REGULAR_READ].toLong(), TimeUnit.SECONDS,
    ).build()
    private val executorService: ExecutorService = Executors.newFixedThreadPool(threadCount)
    private val isPaused = AtomicBoolean(false)

    private val isSaved = AtomicBoolean(false)
    private val isCanceled = AtomicBoolean(false)
    private var lastProgressUpdate = AtomicLong(0L)
    private val totalBytesAll = AtomicLong(0L)
    private val totalBytesChunks = AtomicLongArray(threadCount)
    private val copiedBytesChunks = AtomicLongArray(threadCount)
    private val callBackIntervalMin = 1000

    companion object {
        const val PAUSE_ACTION = "PAUSE_ACTION"

        const val STOPPED_AND_SAVE_ACTION = "STOPPED_AND_SAVE_ACTION"

        const val CANCELED_ACTION = "CANCELED_ACTION"

        fun pause(fileToPause: File) {
            if (fileToPause.isDirectory) {
                throw IllegalArgumentException("fileToPause is directory")
            }
            File(fileToPause.parentFile, Helper.PAUSE_FILE_NAME).createNewFile()
        }

        fun pauseByDownloadsFolder(directoryToPause: File) {
            if (!directoryToPause.isDirectory) {
                throw IllegalArgumentException("fileToPause is not dir")
            }
            File(directoryToPause.parentFile, Helper.PAUSE_FILE_NAME).createNewFile()
        }

        fun stopAndSave(fileToSave: File) {
            if (fileToSave.isDirectory) {
                throw IllegalArgumentException("fileToSave is directory")
            }
            val isPaused = Helper.isPaused(fileToSave)
            File(fileToSave.parentFile, Helper.SAVE_FILE_NAME).createNewFile()
            if (isPaused) {
                Helper.unPause(fileToSave)
            }
        }

        fun isPaused(fileToPause: File): Boolean {
            if (fileToPause.isDirectory) {
                throw IllegalArgumentException("fileToPause is directory")
            }
            return Helper.isPaused(fileToPause)
        }

        fun isStoppedAndSave(fileToSave: File): Boolean {
            if (fileToSave.isDirectory) {
                throw IllegalArgumentException("File is directory")
            }

            return Helper.isSave(fileToSave)
        }

        fun cancel(fileToCancel: File) {
            if (fileToCancel.isDirectory) {
                throw IllegalArgumentException("File is directory")
            }

            fileToCancel.parentFile?.deleteRecursively()
        }

        fun cancelByDownloadDirectory(dirToCancel: File) {
            if (!dirToCancel.isDirectory) {
                throw IllegalArgumentException("File is not dir")
            }

            dirToCancel.deleteRecursively()
        }
    }

    private val totalCopiedBytes: Long
        get() {
            var sum = 0L
            for (i in 0..<copiedBytesChunks.length()) {
                val value = copiedBytesChunks.get(i)
                sum += value
            }

            return sum
        }

    internal fun interrupt() {
        isCanceled.set(true)
        client.dispatcher.cancelAll()
    }

    fun download() {
        if (isCanceled.get()) return
        val contentSize = try {
            getContentLength()
        } catch (e: Throwable) {
            this.onFailure(e)

            return
        }

        val randomAccessFile = try {
            RandomAccessFile(file, "rw")
        } catch (e: Throwable) {
            this.onFailure(e)

            return
        }
        val fileChannel = randomAccessFile.channel

        totalBytesAll.set(contentSize)

        Helper.unPause(file)
        Helper.unStopAndSave(file)

        val isUrlSupportBytesRangeHeader = contentSize > 0 && !isForceStreamDownloadMode && isUrlSupportingBytesRangeHeader()

        if (!isUrlSupportBytesRangeHeader || contentSize < threadCount) {
            val result = executorService.submit {
                AppLogger.d("Range header not supported, falling back to single-threaded download.")
                downloadRegularStream(fileChannel)
            }
            try {
                result.get()
            } catch (e: Throwable) {
                this.onFailure(e)
            } finally {
                fileChannel.close()
                randomAccessFile.close()
            }
            return
        }

        val chunkSize = contentSize / threadCount
        val ranges = (0 until threadCount).map {
            val start = it * chunkSize
            val end = if (it == threadCount - 1) contentSize - 1 else (it + 1) * chunkSize - 1
            start..end
        }

        val chunkFutureMap = mutableMapOf<Chunk, Future<*>>()
        AppLogger.d(
            "Start Downloading: file: $file threadCount: $threadCount ranges: $ranges"
        )
        ranges.forEachIndexed { index, range ->
            chunkFutureMap[Chunk(index, range, chunkSize)] = executorService.submit {
                downloadChunk(range, fileChannel, index * chunkSize, index)
            }
        }

        var allPartsSucceed = true
        chunkFutureMap.forEach { entry ->
            try {
                entry.value.get()
            } catch (e: Throwable) {
                allPartsSucceed = false
                this.onChunkFailure(e, entry.key)
            }
        }

        val isPausedLocal = isPaused.get() || Helper.isPaused(file)
        val isCanceledLocal = isCanceled.get() || Helper.isCanceled(file)
        val isSavedLocal = isSaved.get() || Helper.isSave(file)

        // Release the output handle before the completion callback moves the file.
        fileChannel.force(true)
        fileChannel.close()
        if (allPartsSucceed && !isPausedLocal && !isCanceledLocal && !isSavedLocal) {
            this.onSuccess()
        } else if (isSavedLocal) {
            AppLogger.d("CHUNKS STOPPED AND SAVE")
            this.onFailure(Exception(STOPPED_AND_SAVE_ACTION))
        } else if (isPausedLocal) {
            AppLogger.d("CHUNKS PAUSED")
            this.onFailure(Exception(PAUSE_ACTION))
        } else if (isCanceledLocal) {
            AppLogger.d("CHUNKS CANCELED")
            this.onFailure(Exception(CANCELED_ACTION))
        } else {
            AppLogger.d("CHUNKS ERROR")
            this.onFailure(Exception("Not All Chunks downloaded, retry"))
        }
    }

    private fun downloadRegularStream(fileChannel: FileChannel) {
        val req = getOkRequest()
        val res = client.newCall(req).execute()

        if (!res.isSuccessful) {
            this.onFailure(IOException("Failed to download file: ${res.code}"))
            return
        }

        val contentLength = res.body.contentLength()
        if (contentLength == -1L) {
            AppLogger.w("Content length is unknown for single-threaded download.")
        } else {
            totalBytesAll.set(contentLength)
        }

        val inputStream = res.body.byteStream()
        val buffer = ByteArray(Helper.DOWNLOAD_BUFFER_SIZE)
        var bytesCopied = 0L
        var bytesRead = 0

        copiedBytesChunks[0] = 0L
        totalBytesChunks[0] = contentLength

        try {
            inputStream.use { urlStream ->
                while ((contentLength < 0 || bytesCopied < contentLength) &&
                    !isSaved.get() && !isPaused.get() && !isCanceled.get() && (urlStream.read(
                        buffer, 0, if (contentLength < 0) buffer.size else minOf(buffer.size.toLong(), contentLength - bytesCopied).toInt()
                    )
                        .also { bytesRead = it }) >= 0
                ) {
                    val data = ByteBuffer.wrap(buffer, 0, bytesRead)
                    var position = bytesCopied
                    while (data.hasRemaining()) position += fileChannel.write(data, position)
                    bytesCopied += bytesRead
                    copiedBytesChunks[0] = bytesCopied
                    onProgressUpdate(bytesCopied, totalBytesAll.get())
                }
            }

            fileChannel.force(true)
            fileChannel.close()
            if (Helper.isPaused(file)) {
                this.onFailure(Exception(PAUSE_ACTION))
            } else if (Helper.isSave(file)) {
                this.onFailure(Exception(STOPPED_AND_SAVE_ACTION))
            } else if (Helper.isCanceled(file)) {
                this.onFailure(Exception(CANCELED_ACTION))
            } else {
                if (contentLength >= 0 && bytesCopied != contentLength) throw IOException("Incomplete response body")
                this.onSuccess()
            }
        } catch (e: Throwable) {
            this.onFailure(e)
        } finally {
            res.close()
            fileChannel.close()
        }
    }

    private fun onSuccess() {
        executorService.shutdown()

        AppLogger.d("DOWNLOAD SUCCESS: $file")

        listener?.onSuccess()
    }

    private fun onFailure(e: Throwable) {
        executorService.shutdown()

        AppLogger.e("Task Download Failed $e")

        if (e.message == CANCELED_ACTION) {
            val downloadDir = file.parentFile
            if (downloadDir?.exists() == true && downloadDir.isDirectory) {
                downloadDir.deleteRecursively()
            }
        }


        listener?.onFailure(e)
    }

    private fun onProgressUpdate(downloadedBytes: Long, totalBytes: Long) {
        val time = Date().time
        if (time - lastProgressUpdate.get() >= callBackIntervalMin) {
            isPaused.set(Helper.isPaused(file))
            if (Helper.isCanceled(file)) isCanceled.set(true)
            isSaved.set(Helper.isSave(file))

            lastProgressUpdate.set(time)
            listener?.onProgressUpdate(downloadedBytes, totalBytes)
        }
    }

    private fun onChunkProgressUpdate(downloadedBytes: Long, allBytes: Long, chunkIndex: Int) {
        copiedBytesChunks[chunkIndex] = downloadedBytes

        onProgressUpdate(totalCopiedBytes, totalBytesAll.get())

        listener?.onChunkProgressUpdate(downloadedBytes, allBytes, chunkIndex)
    }

    private fun onChunkFailure(e: Throwable, index: Chunk) {
        AppLogger.e("Chunk $index Download Failed")
        com.myAllVideoBrowser.util.AppLogger.stackTrace(e)
        listener?.onChunkFailure(e, index)
    }

    private fun downloadChunk(
        range: LongRange, fileChannel: FileChannel, offset: Long, chunkIndex: Int
    ) {
        val chunkFile = File(file.parentFile, "${file.nameWithoutExtension}_chunk_$chunkIndex")
        val isResume = !chunkFile.createNewFile()
        var bytesCopied = 0L
        if (isResume) {
            bytesCopied = try {
                chunkFile.inputStream().use { chunkStream ->
                    chunkStream.bufferedReader().use {
                        val text = it.readText().trim()
                        text.toLongOrNull() ?: 0L
                    }
                }
            } catch (e: Throwable) {
                0L
            }
        }
        AppLogger.d(
            "CHUNK $chunkIndex DOWNLOAD START, bytes copied: $bytesCopied  isResume: $isResume"
        )

        copiedBytesChunks[chunkIndex] = bytesCopied

        val expectedBytes = range.last - range.first + 1
        if (bytesCopied > expectedBytes) throw IOException("Invalid chunk checkpoint")
        if (bytesCopied == expectedBytes) {
            val total = range.last - range.first + 1
            totalBytesChunks[chunkIndex] = total
            copiedBytesChunks[chunkIndex] = total

            return
        }

        val requestedStart = range.first + bytesCopied
        val req = getOkRequestRange(requestedStart, range.last)
        client.newCall(req).execute().use { res ->
            if (res.code != 206) throw IOException("Server ignored byte range: HTTP ${res.code}")
            val contentRange = res.header("Content-Range")
            val expectedRange = "bytes $requestedStart-${range.last}/"
            if (contentRange == null || !contentRange.startsWith(expectedRange)) {
                throw IOException("Unexpected Content-Range: $contentRange")
            }

            val inputStream = res.body.byteStream()
            val buffer = ByteArray(Helper.DOWNLOAD_BUFFER_SIZE)

            copiedBytesChunks[chunkIndex] = bytesCopied
            totalBytesChunks[chunkIndex] = res.body.contentLength()

            var bytesRead = 0

            RandomAccessFile(chunkFile, "rw").channel.use { chunkChannel ->
                inputStream.use { urlStream ->
                    while (bytesCopied < expectedBytes && !isSaved.get() && !isPaused.get() && !isCanceled.get() && (urlStream.read(
                            buffer, 0, minOf(buffer.size.toLong(), expectedBytes - bytesCopied).toInt()
                        ).also { bytesRead = it }) >= 0
                    ) {
                        val data = ByteBuffer.wrap(buffer, 0, bytesRead)
                        var position = offset + bytesCopied
                        while (data.hasRemaining()) position += fileChannel.write(data, position)
                        bytesCopied += bytesRead
                        chunkChannel.truncate(0)
                        chunkChannel.write(ByteBuffer.wrap("$bytesCopied".toByteArray()), 0)
                        this.onChunkProgressUpdate(
                            bytesCopied, totalBytesChunks[chunkIndex], chunkIndex
                        )
                    }
                    if (Helper.isPaused(file)) {
                        throw Exception(PAUSE_ACTION)
                    }
                    if (Helper.isSave(file)) {
                        throw Exception(STOPPED_AND_SAVE_ACTION)
                    }
                    if (Helper.isCanceled(file)) {
                        throw Exception(CANCELED_ACTION)
                    }
                    if (bytesCopied != expectedBytes) throw IOException("Incomplete chunk: $bytesCopied/$expectedBytes")
                }
            }
        }
    }

    private fun isUrlSupportingBytesRangeHeader(): Boolean {
        val req = getOkRequestRange(0, 0)

        var res: Response? = null
        try {
            res = client.newCall(req).execute()
            return res.code == 206
        } catch (e: Throwable) {
            return false
        } finally {
            res?.close()
        }
    }

    private fun getOkRequest(): Request {
        return Request.Builder().url(url).headers(headers.toHeaders()).build()
    }

    private fun getOkRequestRange(startByte: Long?, endByte: Long?): Request {
        val end = endByte ?: ""
        val range = "bytes=$startByte-$end"

        return Request.Builder().url(url).headers(headers.toHeaders()).header("Range", range)
            .build()
    }

    private fun getContentLength(): Long {
        val req = getOkRequest()
        return client.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            response.body.contentLength()
        }
    }

    data class Chunk(val chunkIndex: Int, val range: LongRange, val chunkSize: Long) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as Chunk

            if (chunkIndex != other.chunkIndex) return false
            if (range != other.range) return false
            if (chunkSize != other.chunkSize) return false

            return true
        }

        override fun hashCode(): Int {
            var result = chunkIndex
            result = 31 * result + range.hashCode()
            result = 31 * result + chunkSize.hashCode()
            return result
        }
    }

    private object Helper {
        const val PAUSE_FILE_NAME = "pause"

        const val CANCEL_FILE_NAME = "cancel"

        const val SAVE_FILE_NAME = "save"

        const val DOWNLOAD_BUFFER_SIZE = 1024

        fun unPause(fileToUnStop: File) {
            File(fileToUnStop.parentFile, PAUSE_FILE_NAME).delete()
        }

        fun unStopAndSave(fileToUnStop: File) {
            File(fileToUnStop.parentFile, SAVE_FILE_NAME).delete()
        }

        fun isPaused(fileToCheck: File): Boolean {
            return File(
                fileToCheck.parentFile, PAUSE_FILE_NAME
            ).exists()
        }

        fun isSave(fileToCheck: File): Boolean {
            return File(
                fileToCheck.parentFile, SAVE_FILE_NAME
            ).exists()
        }

        fun isCanceled(fileToCheck: File): Boolean {
            return !(fileToCheck.parentFile?.exists() ?: false) || File(
                fileToCheck.parentFile, CANCEL_FILE_NAME
            ).exists()
        }
    }
}
