package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.*
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner
import com.myAllVideoBrowser.util.downloaders.generic_downloader.workers.GenericDownloadWorker
import com.myAllVideoBrowser.util.downloaders.generic_downloader.GenericDownloader.DownloaderActions
import kotlinx.coroutines.*
import okhttp3.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class HlsAutomaticRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun response(request: Request, data: ByteArray, delivered: Int, offset: Int = 0): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("OK")
            .code(if (offset > 0) 206 else 200).header("ETag", "\"stable\"")
            .apply { if (offset > 0) header("Content-Range", "bytes $offset-${data.lastIndex}/${data.size}") }
            .body(object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = (data.size - offset).toLong()
                override fun source() = Buffer().write(data, offset, delivered)
            }).build()

    @Test(timeout = 10000) fun twoTasksRecoverWithoutRepeatingHealthySegmentsOrLosingFullRequestDecision() = runBlocking<Unit> {
        val data = ByteArray(20_000) { (it % 251).toByte() }
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val ranges = ConcurrentHashMap<String, MutableList<String?>>()
        val gate = SegmentNetworkGate()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val number = calls.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            val seen = ranges.computeIfAbsent(path) { java.util.Collections.synchronizedList(mutableListOf()) }
            seen.add(request.header("Range"))
            val broken = path.endsWith("/bad") && number <= 2
            val offset = request.header("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
            response(request, data, if (broken) { if (number == 1) 4096 else 0 } else data.size - offset, offset)
        }.build()
        suspend fun downloadTask(name: String) {
            val dir = temporary.newFolder(name)
            val controller = FileBasedDownloadController(dir).apply { start() }
            val state = SegmentRetryState()
            fun downloader(recovering: Boolean) = SegmentDownloader(client, emptyMap(), controller, maxAttempts = 2,
                recoveryOnly = recovering,
                preferOpenEndedResume = true, retryState = state, retryDelayMillis = { 0 }, network = gate)
            val download = downloader(false)
            val recovery = downloader(true)
            RecoveringSegmentBatch(recoveryParallelism = 16, coolDown = {}).download(
                listOf("bad", "good"), 16) { part, recovering ->
                val selected = if (recovering) recovery else download
                selected.download("https://test.local/$name/$part", File(dir, part), "HLS", part)
            }
            assertArrayEquals(data, File(dir, "bad").readBytes())
            assertArrayEquals(data, File(dir, "good").readBytes())
            assertEquals(1, calls["/$name/good"]!!.get())
            assertEquals(listOf(null, "bytes=4096-", null), ranges["/$name/bad"])
            assertFalse(File(dir, "bad.part").exists())
        }
        listOf(async(Dispatchers.IO) { downloadTask("one") }, async(Dispatchers.IO) { downloadTask("two") }).awaitAll()
    }

    @Test(timeout = 10000) fun repeating4096BytesCannotRenewTheRetryBudget() = runBlocking {
        val dir = temporary.newFolder()
        val file = File(dir, "bad.ts")
        val data = ByteArray(20_000) { 42 }
        File(file.path + ".part").writeBytes(data.copyOf(4096))
        File(file.path + ".part.validator").writeText("\"stable\"")
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val offset = chain.request().header("Range")?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
            response(chain.request(), data, if (offset == 0) 4096 else 0, offset)
        }.build()
        val controller = FileBasedDownloadController(dir).apply { start() }
        val state = SegmentRetryState(maxFailuresWithoutProgress = 4)
        val result = runCatching {
            RecoveringSegmentBatch(recoveryRounds = 10, coolDown = {}).download(listOf(file), 16) { target, _ ->
                SegmentDownloader(client, emptyMap(), controller, maxAttempts = 2, retryDelayMillis = { 0 },
                    preferOpenEndedResume = true, retryState = state)
                    .download("https://test.local/bad", target, "HLS", 0)
            }
        }
        assertTrue(result.exceptionOrNull() is SegmentRecoveryExhaustedException)
        assertEquals(4, calls.get())
        assertFalse(file.exists())
        assertArrayEquals(data.copyOf(4096), File(file.path + ".part").readBytes())
    }

    @Test(timeout = 10000) fun aFullRetryKeepsANewerValidatedPrefixIfItsTailDisconnects() = runBlocking {
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val data = ByteArray(20_000) { (it % 251).toByte() }
        File(file.path + ".part").writeBytes(data.copyOf(4096))
        File(file.path + ".part.validator").writeText("\"stable\"")
        val state = SegmentRetryState()
        state.requestFullNext(file.absolutePath)
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val number = calls.incrementAndGet()
            if (number == 1) {
                assertNull(chain.request().header("Range"))
                response(chain.request(), data, 8192)
            } else {
                assertEquals("bytes=8192-", chain.request().header("Range"))
                response(chain.request(), data, data.size - 8192, 8192)
            }
        }.build()
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
            maxAttempts = 2, preferOpenEndedResume = true, retryState = state, retryDelayMillis = { 0 })
            .download("https://test.local/segment", file, "HLS", 0)
        assertArrayEquals(data, file.readBytes())
        assertFalse(File(file.path + ".part.replacement").exists())
    }

    @Test(timeout = 10000) fun recoveryUsesConfiguredParallelism() = runBlocking {
        val entered = AtomicInteger()
        val maximum = AtomicInteger()
        RecoveringSegmentBatch(recoveryParallelism = 4, coolDown = {}).download((0..7).toList(), 4) { _, recovery ->
            if (!recovery) throw IOException("Connection reset")
            val active = entered.incrementAndGet()
            maximum.accumulateAndGet(active, ::maxOf)
            delay(30)
            entered.decrementAndGet()
        }
        assertEquals(4, maximum.get())
    }

    @Test(timeout = 10000) fun pauseCancelsThePlaylistBodyAndReleasesTheTaskLock() = runBlocking<Unit> {
        val server = ServerSocket(0)
        val accepted = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        val serving = executor.submit {
            server.accept().use { socket ->
                socket.soTimeout = 4000
                val reader = socket.getInputStream().bufferedReader()
                while (!reader.readLine().isNullOrEmpty()) { }
                socket.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\n#EXTM3U\n".toByteArray())
                    flush()
                }
                accepted.countDown()
                assertEquals(-1, socket.getInputStream().read())
            }
        }
        val dir = temporary.newFolder()
        val controller = FileBasedDownloadController(dir).apply { start() }
        val client = OkHttpClient()
        val call = client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/index.m3u8").build())
        try {
            val reading = async(Dispatchers.IO) {
                runCatching { SegmentTaskLocks.withTask(dir.path) {
                    call.readDownloadResponse(controller) { it.body.string() }
                } }
            }
            assertTrue(accepted.await(3, TimeUnit.SECONDS))
            controller.requestPause()
            val result = withTimeout(2000) { reading.await() }
            assertTrue(result.isFailure)
            assertTrue(call.isCanceled())
            withTimeout(1000) { SegmentTaskLocks.withTask(dir.path) { } }
            serving.get(2, TimeUnit.SECONDS)
        } finally { call.cancel(); client.connectionPool.evictAll(); server.close(); executor.shutdownNow() }
    }

    @Test fun replacementWorkerOwnsFinalizationAndPauseIsNotADownload() {
        DownloadRunOwner.reserve("task", "old")
        assertTrue(DownloadRunOwner.enter("task", "old"))
        DownloadRunOwner.reserve("task", "new")
        DownloadRunOwner.finish("task", "old") { fail("Obsolete run finalized the new queue slot") }
        DownloadRunOwner.update("task", "old") { fail("Obsolete progress overwrote the new run") }
        assertTrue(DownloadRunOwner.owns("task", "new"))
        assertFalse(GenericDownloadWorker.isDownloadAction(DownloaderActions.PAUSE))
        assertFalse(GenericDownloadWorker.isDownloadAction(DownloaderActions.CANCEL))
        assertTrue(GenericDownloadWorker.isDownloadAction(DownloaderActions.RESUME))
        DownloadRunOwner.finish("task", "new") { }
    }

    @Test fun diagnosticsRetainResourceUrlsAndStillRemoveCredentialHeaders() {
        val url = "https://cdn.test/seg.ts?token=abc&signature=xyz"
        val raw = "[下载诊断] url=$url\nCookie: session=private\nAuthorization: Bearer secret"
        val diagnostic = DiagnosticRedactor.redact(raw)
        assertTrue(diagnostic.contains(url))
        assertFalse(diagnostic.contains("session=private"))
        assertFalse(diagnostic.contains("Bearer secret"))
    }

    @Test(timeout = 10000) fun temporaryFailureContinuesAutomaticallyAfterTheFastRetryBudget() = runBlocking {
        val state = SegmentRetryState(maxFailuresWithoutProgress = 2)
        val calls = AtomicInteger()
        val pauses = AtomicInteger()
        var complete = false
        RecoveringSegmentBatch(recoveryRounds = Int.MAX_VALUE, recoveryParallelism = 16,
            shouldRetry = DownloadRecovery::retryableHlsError,
            coolDown = {},
        ).download(listOf("segment"), 16, onRecovery = { key, error ->
            if (error is SegmentRecoveryExhaustedException) {
                state.restartExhausted(key)
                pauses.incrementAndGet()
            }
        }) { key, _ ->
            if (calls.incrementAndGet() < 5) {
                val error = java.net.SocketException("Connection reset")
                if (state.failed(key)) throw SegmentRecoveryExhaustedException(error)
                throw error
            }
            complete = true
        }
        assertTrue(complete)
        assertEquals(5, calls.get())
        assertEquals(2, pauses.get())
        assertFalse(DownloadRecovery.retryableHlsError(PermanentSegmentException("HTTP 403")))
        assertFalse(DownloadRecovery.retryableHlsError(PermanentSegmentException("ENOSPC")))
    }

    @Test(timeout = 10000) fun waitingForARecoverySlotDoesNotSpendTheRequestBudget() = runBlocking {
        val dir = temporary.newFolder()
        val file = File(dir, "segment.ts")
        val gate = SegmentNetworkGate()
        val releaseSlots = CompletableDeferred<Unit>()
        val occupied = List(SegmentNetworkGate.MAX_RECOVERY_PER_HOST) { CompletableDeferred<Unit>() }
        val holders = occupied.map { ready ->
            launch { gate.transfer("test.local", recovering = true) { ready.complete(Unit); releaseSlots.await() } }
        }
        val beforeAttempt = CompletableDeferred<Unit>()
        val state = SegmentRetryState(stallMillis = 1000)
        state.failed(file.absolutePath)
        val client = OkHttpClient.Builder().addInterceptor { throw IOException("Connection reset") }.build()
        try {
            occupied.forEach { it.await() }
            val attempt = async(Dispatchers.IO) {
                runCatching {
                    SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                        maxAttempts = 1, recoveryOnly = true, network = gate, retryState = state,
                        retryIdleTimeoutMillis = 8000, beforeAttempt = { beforeAttempt.complete(Unit) })
                        .download("https://test.local/segment", file, "HLS", 0)
                }
            }
            beforeAttempt.await()
            delay(1200)
            assertFalse(attempt.isCompleted)
            releaseSlots.complete(Unit)
            val error = attempt.await().exceptionOrNull()
            assertTrue(error is IOException && error !is SegmentRecoveryExhaustedException)
        } finally {
            releaseSlots.complete(Unit)
            holders.joinAll()
        }
    }

    @Test(timeout = 10000) fun pausedAutomaticRecoveryNeverStartsAnotherRequest() = runBlocking {
        val dir = temporary.newFolder()
        val controller = FileBasedDownloadController(dir).apply { start() }
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw java.net.SocketException("Connection reset")
        }.build()
        val downloader = SegmentDownloader(client, emptyMap(), controller, maxAttempts = 1)
        val result = runCatching {
            RecoveringSegmentBatch(recoveryRounds = Int.MAX_VALUE,
                shouldRetry = DownloadRecovery::retryableHlsError,
                coolDown = { controller.requestPause() },
            ).download(listOf(0), 16) { _, _ ->
                downloader.download("https://test.local/video", File(dir, "video.ts"), "HLS", 0)
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, calls.get())
    }
}
