package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.RecoveringSegmentBatch
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SegmentDownloaderTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout = 10000) fun stalledResumeRetriesAFullUncachedResponse() = runBlocking {
        val data = ByteArray(80_000) { (it % 251).toByte() }
        val dir = temporary.newFolder(); val file = File(dir, "segment.ts")
        File(file.path + ".part").writeBytes(data.copyOf(4096))
        File(file.path + ".part.validator").writeText("\"stable\"")
        val complete = File(dir, "other_complete.ts").apply { writeBytes(data) }
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests.add(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("OK").header("ETag", "\"stable\"")
            if (request.header("Range") != null) response.code(206)
                .header("Content-Range", "bytes 4096-${data.lastIndex}/${data.size}")
                .body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = data.size.toLong() - 4096
                    override fun source() = object : Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = throw java.net.SocketException("Connection reset")
                        override fun timeout() = Timeout.NONE
                        override fun close() {}
                    }.buffer()
                }).build()
            else response.code(200).body(data.toResponseBody()).build()
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 2, retryDelayMillis = { 0 }).download("https://test.local/segment", file, "test", 8)
        assertEquals(2, requests.size)
        assertEquals("bytes=4096-", requests[0].header("Range"))
        assertNull(requests[1].header("Range")); assertNull(requests[1].header("If-Range"))
        assertEquals("no-cache", requests[1].header("Cache-Control"))
        assertArrayEquals(data, file.readBytes()); assertArrayEquals(data, complete.readBytes())
        assertFalse(File(file.path + ".part.validator").exists())
    }

    @Test(timeout = 10000) fun aSilentResumeIsCanceledAndRetried() = runBlocking {
        val data = ByteArray(8192) { it.toByte() }
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val partial = File(file.path + ".part").apply { writeBytes(data.copyOf(4096)) }
        File(partial.path + ".validator").writeText("\"stable\"")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().also(requests::add)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("OK").header("ETag", "\"stable\"")
            if (requests.size == 1) {
                response.code(206).header("Content-Range", "bytes 4096-8191/8192")
                    .body(object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength() = 4096L
                        override fun source() = object : Source {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                                while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(10)
                                check(chain.call().isCanceled()) { "Idle response was not canceled" }
                                throw IOException("Canceled")
                            }
                            override fun timeout() = Timeout.NONE
                            override fun close() {}
                        }.buffer()
                    }).build()
            } else {
                assertEquals(4096L, partial.length())
                response.code(200).body(data.toResponseBody()).build()
            }
        }.build()
        val controller = FileBasedDownloadController(dir).apply { start() }
        SegmentDownloader(client, emptyMap(), controller, maxAttempts = 2, retryDelayMillis = { 0 },
            retryIdleTimeoutMillis = 500).download("https://test.local/segment", file, "test", 14)

        assertEquals(2, requests.size)
        assertEquals("bytes=4096-", requests[0].header("Range"))
        assertNull(requests[1].header("Range"))
        assertArrayEquals(data, file.readBytes())
    }

    @Test(timeout = 10000) fun aTruncatedFullRetryKeepsTheLongerValidatedPrefix() = runBlocking {
        val data = ByteArray(1_210_000) { (it % 251).toByte() }
        val checkpoint = 1_048_576
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val partial = File(file.path + ".part").apply { writeBytes(data.copyOf(checkpoint)) }
        File(partial.path + ".validator").writeText("\"stable\"")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().also(requests::add)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("OK").header("ETag", "\"stable\"")
            val remaining = data.size - checkpoint
            when (requests.size) {
                1 -> response.code(206).header("Content-Range", "bytes $checkpoint-${data.lastIndex}/${data.size}")
                    .body(object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength() = remaining.toLong()
                        override fun source() = Buffer()
                    }).build()
                2 -> response.code(200).body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = data.size.toLong()
                    override fun source() = Buffer().write(data, 0, 4096)
                }).build()
                else -> {
                    assertEquals(checkpoint.toLong(), partial.length())
                    response.code(206).header("Content-Range", "bytes $checkpoint-${data.lastIndex}/${data.size}")
                        .body(data.copyOfRange(checkpoint, data.size).toResponseBody()).build()
                }
            }
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 3, retryDelayMillis = { 0 }).download("https://test.local/segment", file, "test", 14)
        assertEquals("bytes=$checkpoint-", requests[0].header("Range"))
        assertNull(requests[1].header("Range"))
        assertNull(requests[1].header("If-Range"))
        assertTrue(requests[2].header("Range")!!.startsWith("bytes=$checkpoint-"))
        assertArrayEquals(data, file.readBytes())
        assertFalse(File(partial.path + ".replacement").exists())
    }

    @Test(timeout = 10000) fun truncatedSegmentIsRetriedBeforeItCanBePublished() = runBlocking {
        val attempts = AtomicInteger()
        val data = ByteArray(256) { it.toByte() }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val payload = if (attempts.incrementAndGet() == 1) data.copyOf(100) else data
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = data.size.toLong()
                override fun source() = Buffer().write(payload)
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build()
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val controller = FileBasedDownloadController(dir).apply { start() }
        val retries = mutableListOf<Int>()
        val activity = AtomicInteger()
        val size = SegmentDownloader(client, emptyMap(), controller, retryDelayMillis = { 0 },
            onRetry = { _, nextAttempt, _ -> retries.add(nextAttempt) },
            onActivity = { activity.incrementAndGet() })
            .download("https://test.local/segment", file, "test", 1)
        assertEquals(2, attempts.get())
        assertEquals(listOf(2), retries)
        assertTrue(activity.get() > 0)
        assertEquals(256L, size)
        assertArrayEquals(data, file.readBytes())
        assertFalse(File(file.path + ".part").exists())
    }

    @Test(timeout = 10000) fun hlsRetryCanReadTheRemainingBytesWithOneOpenEndedRange() = runBlocking {
        val data = ByteArray(1_200_000) { (it % 251).toByte() }
        val prefixSize = 4096
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val ranges = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")
            ranges.add(range)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .message("OK").header("ETag", "\"stable\"")
            if (range == null) {
                response.code(200).body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = data.size.toLong()
                    override fun source() = Buffer().write(data, 0, prefixSize)
                }).build()
            } else {
                assertEquals("bytes=$prefixSize-", range)
                assertEquals("\"stable\"", request.header("If-Range"))
                response.code(206)
                    .header("Content-Range", "bytes $prefixSize-${data.lastIndex}/${data.size}")
                    .body(data.copyOfRange(prefixSize, data.size).toResponseBody()).build()
            }
        }.build()
        val controller = FileBasedDownloadController(dir).apply { start() }
        SegmentDownloader(client, emptyMap(), controller, maxAttempts = 2, retryDelayMillis = { 0 },
            preferOpenEndedResume = true).download("https://test.local/segment", file, "HLS", 19)

        assertEquals(listOf(null, "bytes=$prefixSize-"), ranges)
        assertArrayEquals(data, file.readBytes())
    }

    @Test(timeout = 10000) fun resetSegmentResumesInBoundedRangesUntilComplete() = runBlocking {
        val data = ByteArray(1_200_123) { (it % 251).toByte() }
        val requests = mutableListOf<Request>()
        val dir = temporary.newFolder(); val file = File(dir, "segment.ts")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertFalse(file.exists())
            val request = chain.request(); requests.add(request)
            val range = request.header("Range")
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK").header("ETag", "\"stable\"")
            if (range == null) {
                response.code(200).body(object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = data.size.toLong()
                    override fun source() = Buffer().write(data, 0, 100_001)
                }).build()
            } else {
                val (start, requestedEnd) = range.removePrefix("bytes=").split('-').map(String::toInt)
                assertTrue(requestedEnd - start + 1 <= 512 * 1024)
                assertEquals("\"stable\"", request.header("If-Range"))
                val end = requestedEnd.coerceAtMost(data.lastIndex)
                response.code(206).header("Content-Range", "bytes $start-$end/${data.size}")
                    .body(data.copyOfRange(start, end + 1).toResponseBody()).build()
            }
        }.build()
        val controller = FileBasedDownloadController(dir).apply { start() }
        SegmentDownloader(client, emptyMap(), controller, maxAttempts = 2, retryDelayMillis = { 0 })
            .download("https://test.local/segment", file, "test", 39)
        assertEquals(4, requests.size)
        assertEquals("bytes=100001-624288", requests[1].header("Range"))
        assertArrayEquals(data, file.readBytes())
    }

    @Test(timeout = 10000) fun aChangedValidatorNeverCombinesTwoRepresentations() = runBlocking {
        val data = ByteArray(50_000) { 7 }
        val dir = temporary.newFolder(); val file = File(dir, "segment.ts")
        File(file.path + ".part").writeBytes(ByteArray(20_000) { 1 })
        File(file.path + ".part.validator").writeText("\"old\"")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests.add(request)
            val start = request.header("Range")!!.substringAfter('=').substringBefore('-').toInt()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(206).message("OK")
                .header("ETag", "\"new\"").header("Content-Range", "bytes $start-${data.lastIndex}/${data.size}")
                .body(data.copyOfRange(start, data.size).toResponseBody()).build()
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 2, retryDelayMillis = { 0 }, recoveryOnly = true)
            .download("https://test.local/segment", file, "test", 46)
        assertEquals(2, requests.size)
        assertTrue(requests[1].header("Range")!!.startsWith("bytes=0-"))
        assertArrayEquals(data, file.readBytes())
    }

    @Test(timeout = 10000) fun noValidatorFallsBackToOneCompleteResponse() = runBlocking {
        val data = ByteArray(700_000) { 3 }
        val dir = temporary.newFolder(); val file = File(dir, "segment.ts")
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request(); requests.add(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK")
            if (request.header("Range") != null) response.code(206)
                .header("Content-Range", "bytes 0-524287/${data.size}").body(data.copyOf(524288).toResponseBody()).build()
            else response.code(200).body(data.toResponseBody()).build()
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 1, recoveryOnly = true).download("https://test.local/segment", file, "test", 1)
        assertEquals(2, requests.size)
        assertNull(requests[1].header("Range"))
        assertArrayEquals(data, file.readBytes())
    }
}
