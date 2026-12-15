package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.*
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.*
import okhttp3.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DownloadRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = ByteArray(256) { it.toByte() }

    private fun response(request: Request, payload: ByteArray, length: Int,
        code: Int = 200, range: String? = null): Response = Response.Builder().request(request)
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture").header("ETag", "\"same-file\"")
        .apply { if (range != null) header("Content-Range", range) }
        .body(object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = length.toLong()
            override fun source() = Buffer().write(payload)
        }).build()

    private suspend fun transfer(client: OkHttpClient, file: File, attempts: Int = 3) =
        SegmentDownloader(client, emptyMap(), FileBasedDownloadController(file.parentFile!!).apply { start() },
            maxAttempts = attempts, retryDelayMillis = { 0 }, network = SegmentNetworkGate())
            .download("https://cdn.test/segment", file, "test", 1)

    @Test(timeout = 10000) fun interruptedSegmentContinuesAtValidatedByteOffset() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) response(chain.request(), bytes.copyOf(100), 256)
            else {
                assertEquals("bytes=100-524387", chain.request().header("Range"))
                assertEquals("\"same-file\"", chain.request().header("If-Range"))
                response(chain.request(), bytes.copyOfRange(100, 256), 156, 206, "bytes 100-255/256")
            }
        }.build()
        val file = File(temporary.newFolder(), "segment.ts")
        assertEquals(256L, transfer(client, file))
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(2, calls.get())
    }

    @Test(timeout = 10000) fun serverIgnoringRangeRestartsWithoutAppendingDuplicateBytes() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.incrementAndGet() == 1) response(chain.request(), bytes.copyOf(100), 256)
            else response(chain.request(), bytes, 256)
        }.build()
        val file = File(temporary.newFolder(), "segment.ts")
        transfer(client, file)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test(timeout = 10000) fun invalidRangeIsDiscardedAndNeverPublishedAsACompleteSegment() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            when (calls.incrementAndGet()) {
                1 -> response(chain.request(), bytes.copyOf(100), 256)
                2 -> response(chain.request(), bytes, 256, 206, "bytes 0-255/256")
                else -> {
                    assertNull(chain.request().header("Range"))
                    response(chain.request(), bytes, 256)
                }
            }
        }.build()
        val file = File(temporary.newFolder(), "segment.ts")
        transfer(client, file)
        assertArrayEquals(bytes, file.readBytes())
        assertFalse(File(file.path + ".part").exists())
    }

    @Test(timeout = 10000) fun laterRecoveryRoundRetriesOnlyTheRemainingFailure() = runBlocking {
        val attempts = mutableMapOf<Int, Int>()
        RecoveringSegmentBatch(coolDown = {}).download(listOf(1, 2), 1) { item, _ ->
            attempts[item] = attempts.getOrDefault(item, 0) + 1
            if (item == 1 && attempts[item]!! < 3) throw IOException("Connection reset")
        }
        assertEquals(3, attempts[1]); assertEquals(1, attempts[2])
    }

    private suspend fun maximum(gate: SegmentNetworkGate, hosts: List<String>, recovering: Boolean = false): Int = coroutineScope {
        val active = AtomicInteger(); val peak = AtomicInteger()
        hosts.map { host -> launch {
            gate.transfer(host, recovering) {
                peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                delay(10)
                active.decrementAndGet()
            }
        } }.joinAll()
        peak.get()
    }

    @Test(timeout = 10000) fun healthyTransfersKeepTheirConcurrencyAndRetriesHaveTheirOwnLimit() = runBlocking {
        val gate = SegmentNetworkGate()
        assertEquals(16, maximum(gate, List(20) { "cdn.test" }))
        assertEquals(4, maximum(gate, List(15) { "cdn.test" }, recovering = true))
        assertEquals(16, maximum(gate, List(20) { "cdn.test" }))
        assertEquals(16, maximum(SegmentNetworkGate(), List(20) { "cdn$it.test" }))
    }

    @Test(timeout = 10000) fun failedRequestsDoNotBlockHealthyRequestsFromTheSameServer() = runBlocking {
        val gate = SegmentNetworkGate()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val recovering = launch { gate.transfer("cdn.test", recovering = true) { entered.complete(Unit); release.await() } }
        entered.await()
        withTimeout(1000) { gate.transfer("cdn.test") { } }
        release.complete(Unit)
        recovering.join()
    }

    @Test(timeout = 10000) fun replacementWaitsForPreviousTaskFileOwner() = runBlocking {
        val events = mutableListOf<String>()
        val first = launch { SegmentTaskLocks.withTask("one") { events.add("old-open"); delay(30); events.add("old-closed") } }
        delay(5)
        val second = launch { SegmentTaskLocks.withTask("one") { events.add("replacement") } }
        joinAll(first, second)
        assertEquals(listOf("old-open", "old-closed", "replacement"), events)
    }
}
