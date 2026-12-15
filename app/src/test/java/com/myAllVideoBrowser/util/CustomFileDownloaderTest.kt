package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.custom_downloader.CustomFileDownloader
import com.myAllVideoBrowser.util.downloaders.custom_downloader.DownloadListener
import okhttp3.*
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.Collections

class CustomFileDownloaderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = ByteArray(257) { (it % 251).toByte() }

    private fun client(
        ranges: MutableList<String>, wrongRange: Boolean = false, truncated: Boolean = false,
    ): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val range = request.header("Range")
        val isProbe = range == "bytes=0-0"
        if (range != null) ranges.add(range)
        val bounds = range?.removePrefix("bytes=")?.split('-')
        val start = bounds?.get(0)?.toInt() ?: 0
        val end = bounds?.get(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: bytes.lastIndex
        var payload = bytes.copyOfRange(start, end + 1)
        if (truncated && range != null && !isProbe) payload = payload.copyOf(payload.size - 1)
        val buffer = Buffer().write(payload)
        val source = object : Source {
            override fun timeout() = Timeout.NONE
            override fun close() {}
            override fun read(sink: Buffer, byteCount: Long): Long {
                // Simulate a server that never ends a chunked response after the range.
                if (buffer.size == 0L) throw IOException("Read beyond available media bytes")
                return buffer.read(sink, byteCount)
            }
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = if (range == null) bytes.size.toLong() else -1L
            override fun source(): BufferedSource = source
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (range == null || (wrongRange && !isProbe)) 200 else 206)
            .message("test").body(body)
            .apply { if (range != null) header("Content-Range", "bytes $start-$end/${bytes.size}") }
            .build()
    }.build()

    private class Listener(private val onComplete: () -> Unit = {}) : DownloadListener {
        var successes = 0
        var failure: Throwable? = null
        override fun onSuccess() { successes++; onComplete() }
        override fun onFailure(e: Throwable) { failure = e }
        override fun onProgressUpdate(downloadedBytes: Long, totalBytes: Long) {}
        override fun onChunkProgressUpdate(downloadedBytes: Long, allBytesChunk: Long, chunkIndex: Int) {}
        override fun onChunkFailure(e: Throwable, index: CustomFileDownloader.Chunk) {}
    }

    @Test(timeout = 10000) fun rangesCompleteWithoutWaitingForAnotherEofRead() {
        val file = File(temporary.newFolder(), "video.mp4")
        val moved = File(file.parentFile, "finished.mp4")
        val listener = Listener { assertTrue("Output handle must be closed before moving", file.renameTo(moved)) }
        CustomFileDownloader(URL("https://test.local/video"), file, 4, emptyMap(),
            client(Collections.synchronizedList(mutableListOf())), listener, false).download()
        assertNull(listener.failure)
        assertEquals(1, listener.successes)
        assertArrayEquals(bytes, moved.readBytes())
    }

    @Test(timeout = 10000) fun resumedChunkStillFetchesItsLastMissingByte() {
        val file = File(temporary.newFolder(), "video.mp4")
        file.writeBytes(bytes.copyOf(bytes.size - 1))
        File(file.parentFile, "video_chunk_0").writeText((bytes.size - 1).toString())
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val listener = Listener()
        CustomFileDownloader(URL("https://test.local/video"), file, 1, emptyMap(), client(ranges), listener, false).download()
        assertNull(listener.failure)
        assertEquals(1, listener.successes)
        assertTrue(ranges.contains("bytes=${bytes.lastIndex}-${bytes.lastIndex}"))
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test(timeout = 10000) fun ignoredRangeNeverReportsSuccess() {
        val listener = Listener()
        CustomFileDownloader(URL("https://test.local/video"), File(temporary.newFolder(), "video.mp4"),
            2, emptyMap(), client(Collections.synchronizedList(mutableListOf()), wrongRange = true), listener, false).download()
        assertEquals(0, listener.successes)
        assertNotNull(listener.failure)
    }

    @Test(timeout = 10000) fun truncatedChunkNeverReportsSuccess() {
        val listener = Listener()
        CustomFileDownloader(URL("https://test.local/video"), File(temporary.newFolder(), "video.mp4"),
            2, emptyMap(), client(Collections.synchronizedList(mutableListOf()), truncated = true), listener, false).download()
        assertEquals(0, listener.successes)
        assertNotNull(listener.failure)
    }

    @Test(timeout = 10000) fun forcedStreamModeWorksWithMultipleConfiguredThreads() {
        val ranges = Collections.synchronizedList(mutableListOf<String>())
        val file = File(temporary.newFolder(), "video.mp4")
        val listener = Listener()
        CustomFileDownloader(URL("https://test.local/video"), file, 4, emptyMap(), client(ranges), listener, true).download()
        assertTrue(ranges.isEmpty())
        assertNull(listener.failure)
        assertEquals(1, listener.successes)
        assertArrayEquals(bytes, file.readBytes())
    }
}
