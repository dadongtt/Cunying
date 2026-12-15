package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.ContentType
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okio.Timeout
import kotlin.concurrent.thread

class PageResourceProbesTest {
    private class PendingCalls : Call.Factory {
        data class Pending(val call: PendingCall, val callback: Callback, val request: Request)
        val pending = Channel<Pending>(Channel.UNLIMITED)
        private val delegateClient = OkHttpClient()
        override fun newCall(request: Request): Call = PendingCall(request)
        inner class PendingCall(private val source: Request) : Call by delegateClient.newCall(source) {
            private val cancelled = AtomicBoolean()
            override fun request() = source
            override fun enqueue(responseCallback: Callback) { pending.trySend(Pending(this, responseCallback, source)) }
            override fun cancel() { cancelled.set(true) }
            override fun isCanceled() = cancelled.get()
            override fun isExecuted() = true
            override fun execute(): Response = error("synchronous call is not expected")
            override fun timeout() = Timeout.NONE
            override fun clone(): Call = PendingCall(source)
        }
    }

    @Test fun navigationCancelsRunningAndQueuedProbesAndLetsTheNextPageRun() = runBlocking {
        withTimeout(5000) {
            val calls = PendingCalls()
            val probes = PageResourceProbes(this, Semaphore(3))
            val staleResult = AtomicBoolean()
            try {
                val old = probes.generation
                val jobs = (1..3).map { n -> probes.submit("old$n", old) {
                    VideoUtils.probeContentType("https://site.test/old$n", null, calls)
                    staleResult.set(true)
                }!! }
                val running = (1..3).map { calls.pending.receive() }
                val queued = probes.submit("queued", old) { staleResult.set(true) }!!
                probes.newPage()
                (jobs + queued).joinAll()
                running.forEach { assertTrue(it.call.isCanceled()) }
                assertNull(probes.submit("late", old) { fail("stale interception submitted") })
                val nextType = CompletableDeferred<ContentType>()
                val next = probes.submit("new", probes.generation) {
                    nextType.complete(VideoUtils.probeContentType("https://site.test/new", null, calls))
                }!!
                val current = calls.pending.receive()
                current.callback.onFailure(current.call, IOException("test failure"))
                next.join()
                assertEquals(ContentType.OTHER, nextType.await())
                // Old callbacks arriving after navigation cannot publish results or consume new slots.
                running.forEach { it.callback.onFailure(it.call, IOException("cancelled")) }
                assertFalse("old page ran or published after cancellation", staleResult.get())
            } finally { probes.close() }
        }
    }

    @Test fun duplicateUrlsAreSkippedPerPageAndCloseRejectsLateInterceptions() = runBlocking {
        val probes = PageResourceProbes(this)
        try {
            probes.submit("same", probes.generation) {}!!.join()
            assertNull(probes.submit("same", probes.generation) {})
            probes.newPage()
            assertNotNull(probes.submit("same", probes.generation) {})
            probes.close()
            probes.newPage()
            assertNull(probes.submit("late", probes.generation) {})
        } finally { probes.close() }
    }

    @Test fun parentCancellationReachesTheNetworkCall() = runBlocking {
        withTimeout(5000) {
            val parent = Job()
            val probes = PageResourceProbes(CoroutineScope(parent + Dispatchers.IO))
            val calls = PendingCalls()
            try {
                val job = probes.submit("pending", probes.generation) {
                    VideoUtils.probeContentType("https://site.test/pending", null, calls)
                }!!
                val pending = calls.pending.receive()
                parent.cancel()
                job.join()
                assertTrue(pending.call.isCanceled())
            } finally { probes.close(); parent.cancel() }
        }
    }

    @Test fun sharedClientReturnsWhileTheProbeIsPendingAndReleasesItsSlot() = runBlocking {
        withTimeout(5000) {
            val probes = PageResourceProbes(this, Semaphore(1), maxPending = 1)
            val calls = PendingCalls()
            val url = "https://site.test/stream"
            try {
                val first = probes.submit(url, probes.generation) {
                    VideoUtils.probeContentType(url, null, calls)
                }!!
                val call = calls.pending.receive()
                assertTrue(first.isActive)
                assertNull(probes.submit(url, probes.generation) { fail("duplicate probe") })
                assertNull(probes.submit("other", probes.generation) { fail("queue limit exceeded") })
                val slotReleased = CompletableDeferred<Unit>()
                first.invokeOnCompletion { slotReleased.complete(Unit) }
                call.callback.onFailure(call.call, IOException("test failure"))
                slotReleased.await()
                val second = probes.submit(url, probes.generation) {}!!
                second.join()
            } finally { probes.close() }
        }
    }

    @Test fun lateResponseAfterCancellationIsClosedWithoutPublishing() = runBlocking {
        withTimeout(5000) {
            val calls = PendingCalls()
            val probe = launch {
                VideoUtils.probeContentType("https://site.test/late", null, calls)
                fail("cancelled probe completed")
            }
            val pending = calls.pending.receive()
            probe.cancelAndJoin()
            val body = spy("#EXTM3U".toResponseBody())
            pending.callback.onResponse(pending.call, Response.Builder().request(pending.request)
                .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build())
            verify(body).close()
        }
    }

    @Test fun knownMediaAndOrdinaryScriptsNeedNoProbeRequest() = runBlocking {
        val calls = PendingCalls()
        assertEquals(ContentType.M3U8, VideoUtils.probeContentType("https://cdn.test/v.m3u8?q=1", null, calls))
        assertEquals(ContentType.VIDEO, VideoUtils.probeContentType("https://cdn.test/v.mp4", null, calls))
        assertEquals(ContentType.OTHER, VideoUtils.probeContentType("https://cdn.test/swiper.min.js", null, calls))
        assertEquals(ContentType.OTHER, VideoUtils.probeContentType("https://cdn.test/main.css", null, calls))
        assertTrue(calls.pending.tryReceive().isFailure)
    }

    @Test fun extensionlessManifestDetectionKeepsRequestHeadersAndClosesBody() = runBlocking {
        withTimeout(5000) {
            val calls = PendingCalls()
            val result = async { VideoUtils.probeContentType("https://cdn.test/stream", Headers.headersOf(
                "Cookie", "test=value", "Referer", "https://site.test/article"), calls) }
            val pending = calls.pending.receive()
            assertEquals("test=value", pending.request.header("Cookie"))
            assertEquals("https://site.test/article", pending.request.header("Referer"))
            val body = spy("#EXTM3U\n#EXTINF:5,\nseg.ts".toResponseBody())
            pending.callback.onResponse(pending.call, Response.Builder().request(pending.request)
                .protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "application/octet-stream").body(body).build())
            assertEquals(ContentType.M3U8, result.await())
            verify(body, atLeastOnce()).close()
        }
    }

    @Test fun cancellationClosesARealConnectionWaitingForHeaders() = stalledConnection(false)
    @Test fun cancellationClosesARealConnectionWaitingForManifestBody() = stalledConnection(true)

    private fun stalledConnection(sendHeaders: Boolean) = runBlocking {
        val requestSeen = CountDownLatch(1)
        val responseReleased = CountDownLatch(1)
        val bodyStarted = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun callFailed(call: Call, ioe: IOException) { finished.countDown() }
                override fun responseBodyStart(call: Call) { bodyStarted.countDown() }
            }).build()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) { /* consume headers */ }
                    if (sendHeaders) {
                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/octet-stream\r\nContent-Length: 1000\r\n\r\n").toByteArray())
                        // An incomplete UTF-8 BOM starts the body read but cannot finish charStream's prefix check.
                        socket.getOutputStream().write(0xEF)
                        socket.getOutputStream().flush()
                    }
                    requestSeen.countDown()
                    responseReleased.await(15, TimeUnit.SECONDS)
                }
            }
            val probes = PageResourceProbes(this)
            val staleResult = AtomicBoolean()
            try {
                val probe = probes.submit("stall", probes.generation) {
                    VideoUtils.probeContentType("http://127.0.0.1:${server.localPort}/stream", null, client)
                    staleResult.set(true)
                }!!
                assertTrue("request did not arrive", requestSeen.await(5, TimeUnit.SECONDS))
                if (sendHeaders) assertTrue("manifest read did not start", bodyStarted.await(5, TimeUnit.SECONDS))
                probes.newPage()
                withTimeout(5000) { probe.join() }
                assertTrue("socket kept waiting after navigation", finished.await(3, TimeUnit.SECONDS))
                assertFalse("stalled old page published a result", staleResult.get())
            } finally {
                probes.close()
                responseReleased.countDown()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
                worker.join(5000)
            }
        }
    }
}
