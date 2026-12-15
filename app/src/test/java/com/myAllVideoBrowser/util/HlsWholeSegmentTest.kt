package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.*
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HlsWholeSegmentTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun truncated(request: Request, bytes: ByteArray, delivered: Int): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("ETag", "\"same-resource\"")
            .body(object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = bytes.size.toLong()
                override fun source() = Buffer().write(bytes, 0, delivered)
            }).build()

    @Test(timeout = 10000) fun everyRetryDiscardsOnlyItsIncompleteFileAndStartsAtZero() = runBlocking {
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val body = ByteArray(20_000) { (it % 251).toByte() }
        File(output.path + ".part").writeBytes(body.copyOf(4096))
        File(output.path + ".part.validator").writeText("\"same-resource\"")
        File(output.path + ".part.replacement").writeText("obsolete")
        val healthy = File(dir, "healthy.ts").apply { writeBytes(body) }
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Range"))
            assertNull(request.header("If-Range"))
            assertFalse(File(output.path + ".part").exists())
            assertFalse(File(output.path + ".part.validator").exists())
            assertFalse(File(output.path + ".part.replacement").exists())
            if (calls.incrementAndGet() < 3) truncated(request, body, 4096)
            else Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 3, retryDelayMillis = { 0 }, restartFromZero = true)
            .download("https://cdn.test/segment.ts", output, "HLS", 1)
        assertEquals(3, calls.get())
        assertArrayEquals(body, output.readBytes())
        assertArrayEquals(body, healthy.readBytes())
        assertFalse(File(output.path + ".part").exists())
    }

    @Test(timeout = 10000) fun incompleteAttemptsNeverRenewTheFailureCounter() = runBlocking {
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val body = ByteArray(20_000) { 42 }
        val calls = AtomicInteger()
        val cooldowns = AtomicInteger()
        val state = SegmentRetryState(maxFailuresWithoutProgress = 2)
        val controller = FileBasedDownloadController(dir).apply { start() }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Range"))
            if (calls.incrementAndGet() <= 4) truncated(request, body, 4096)
            else Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        RecoveringSegmentBatch(recoveryRounds = Int.MAX_VALUE,
            shouldRetry = DownloadRecovery::retryableHlsError, coolDown = {},
        ).download(listOf(output), 4, onRecovery = { file, failure ->
            assertFalse(File(file.path + ".part").exists())
            if (failure is SegmentRecoveryExhaustedException) {
                cooldowns.incrementAndGet()
                state.restartExhausted(file.absolutePath)
            }
        }) { file, recovering ->
            SegmentDownloader(client, emptyMap(), controller, maxAttempts = 1, restartFromZero = true,
                recoveryOnly = recovering, retryState = state).download("https://cdn.test/segment", file, "HLS", 1)
        }
        assertEquals(5, calls.get())
        assertEquals(2, cooldowns.get())
        assertArrayEquals(body, output.readBytes())
    }

    @Test(timeout = 10000) fun aPartial206ResponseIsNeverPublishedAsACompleteSegment() = runBlocking {
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                .header("Content-Range", "bytes 0-4095/20000").body(ByteArray(4096).toResponseBody()).build()
        }.build()
        val result = runCatching {
            SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                maxAttempts = 1, restartFromZero = true).download("https://cdn.test/segment", output, "HLS", 1)
        }
        assertTrue(result.exceptionOrNull() is IOException)
        assertFalse(output.exists())
        assertFalse(File(output.path + ".part").exists())
    }

    @Test(timeout = 10000) fun cleanupFailureStopsTheNextNetworkRequest() = runBlocking {
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val blocked = File(output.path + ".part").apply { mkdirs() }
        File(blocked, "leftover").writeText("cannot delete a nonempty directory")
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw IOException("Unexpected request")
        }.build()
        val result = runCatching {
            SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                maxAttempts = 1, restartFromZero = true).download("https://cdn.test/segment", output, "HLS", 1)
        }
        assertTrue(result.exceptionOrNull() is PermanentSegmentException)
        assertEquals(0, calls.get())
        assertFalse(output.exists())
    }

    @Test(timeout = 10000) fun newAddressDoesNotDiscardAnActiveSegmentBody() = runBlocking {
        checkAddressChangeDuringBody(sendRest = true)
    }

    @Test(timeout = 10000) fun stalledSegmentSwitchesToTheNewAddressAtIdleTimeout() = runBlocking {
        checkAddressChangeDuringBody(sendRest = false)
    }

    private suspend fun checkAddressChangeDuringBody(sendRest: Boolean) = coroutineScope {
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val body = ByteArray(20_000) { (it % 251).toByte() }
        val receivedData = CompletableDeferred<Long>()
        val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}/segment"
        val serving = launch(Dispatchers.IO) {
            server.accept().use { socket ->
                socket.soTimeout = 4000
                val input = socket.getInputStream()
                val reader = input.bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { }
                val stream = socket.getOutputStream()
                stream.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
                stream.write(body, 0, 4096)
                stream.flush()
                withTimeout(3000) { receivedData.await() }
                if (sendRest) {
                    delay(650) // Allow several address checks while the body is still active.
                    stream.write(body, 4096, body.size - 4096)
                    stream.flush()
                } else {
                    runCatching { input.read() }
                }
            }
        }
        val client = OkHttpClient()
        val idleTimeout = if (sendRest) 3000L else 1000L
        try {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                        maxAttempts = 1, restartFromZero = true, retryIdleTimeoutMillis = idleTimeout,
                        onActivity = { receivedData.complete(System.nanoTime()) })
                        .download(url, output, "HLS", 1) {
                            if (receivedData.isCompleted) "$url?new-signature" else null
                        }
                }
            }
            if (sendRest) {
                assertEquals(body.size.toLong(), result.getOrThrow())
                assertArrayEquals(body, output.readBytes())
            } else {
                assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is SegmentUrlUpdatedException)
                val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - receivedData.await())
                assertTrue("Replaced after only ${waited}ms", waited >= idleTimeout - 100)
                assertFalse(output.exists())
            }
            assertFalse(File(output.path + ".part").exists())
        } finally {
            client.connectionPool.evictAll()
            server.close()
            serving.cancelAndJoin()
        }
    }

    @Test(timeout = 10000) fun pauseClosesTheBodyBeforeDeletingItsIncompleteFile() = runBlocking<Unit> {
        val server = ServerSocket(0)
        val ready = CountDownLatch(1)
        val readerClosed = CountDownLatch(1)
        val serving = launch(Dispatchers.IO) {
            server.accept().use { socket ->
                socket.soTimeout = 5000
                val input = socket.getInputStream()
                val reader = input.bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { }
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Length: 20000\r\n\r\nbody".toByteArray())
                    flush()
                }
                ready.countDown()
                if (input.read() == -1) readerClosed.countDown()
            }
        }
        val dir = temporary.newFolder()
        val output = File(dir, "segment.ts")
        val controller = FileBasedDownloadController(dir).apply { start() }
        val client = OkHttpClient()
        try {
            val reading = async(Dispatchers.IO) {
                runCatching {
                    SegmentDownloader(client, emptyMap(), controller, maxAttempts = 1, restartFromZero = true)
                        .download("http://127.0.0.1:${server.localPort}/segment", output, "HLS", 1)
                }
            }
            assertTrue(ready.await(3, TimeUnit.SECONDS))
            controller.requestPause()
            val result = withTimeout(3000) { reading.await() }
            assertTrue(result.exceptionOrNull() is CancellationException)
            assertTrue(readerClosed.await(1, TimeUnit.SECONDS))
            assertFalse(output.exists())
            assertFalse(File(output.path + ".part").exists())
        } finally {
            client.connectionPool.evictAll()
            server.close()
            serving.cancelAndJoin()
        }
    }
}
