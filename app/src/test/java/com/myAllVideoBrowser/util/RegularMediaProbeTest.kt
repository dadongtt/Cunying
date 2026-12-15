package com.myAllVideoBrowser.util

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RegularMediaProbeTest {
    private fun response(request: Request, code: Int = 200, location: String? = null) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body("media".toResponseBody("audio/mpeg".toMediaType())).apply {
                location?.let { header("Location", it) }
            }

    @Test fun crossOriginRedirectsKeepCompatibilityRefererAndUseOnlyTheTargetCookies() {
        val seen = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen.add(request)
            if (request.url.host == "source.test") response(request, 302, "https://target.test/file.mp3?sig=1")
                .header("Access-Control-Allow-Origin", "https://site.test/article").build()
            else response(request).build()
        }.build()
        val probe = RegularMediaProbe(client) { if (it.startsWith("https://target.test/")) "target=value" else null }
        try {
            val result = probe.inspect("https://source.test/start", Headers.headersOf(
                "Cookie", "source=value", "Authorization", "Bearer test", "User-Agent", "test-agent"))
            assertEquals(3, seen.size)
            assertNull(seen[1].header("Cookie"))
            assertNull(seen[1].header("Authorization"))
            assertEquals("target=value", result.request.header("Cookie"))
            assertEquals("https://site.test/article", result.request.header("Referer"))
            assertEquals("test-agent", result.request.header("User-Agent"))
            assertEquals("https://target.test/file.mp3?sig=1", result.request.url.toString())
            assertEquals(5L, result.contentLength)
        } finally { probe.dispose() }
    }

    @Test fun aCookieDependentRedirectDuringVerificationIsAlsoFollowed() {
        val seen = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen.add(request)
            if (request.url.encodedPath == "/stream" && request.header("Cookie") != null)
                response(request, 307, "audio/track.mp3").build()
            else response(request).build()
        }.build()
        val probe = RegularMediaProbe(client) { "session=test" }
        try {
            val result = probe.inspect("https://site.test:8443/stream", Headers.headersOf())
            assertEquals(3, seen.size)
            assertEquals("https://site.test:8443/audio/track.mp3", result.request.url.toString())
            assertTrue(result.contentType.startsWith("audio/mpeg"))
        } finally { probe.dispose() }
    }

    @Test fun unauthorizedCompatibilityRetryReallyOmitsCookiesAndOriginalHeaders() {
        val seen = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen.add(chain.request())
            response(chain.request(), if (chain.request().header("Cookie") == null) 200 else 403).build()
        }.build()
        val probe = RegularMediaProbe(client) { "session=test" }
        try {
            assertEquals(403, probe.inspect("https://site.test/audio", Headers.headersOf("Referer", "https://origin.test/")).code)
            assertEquals(200, probe.inspect("https://site.test/audio", Headers.headersOf(), includeCookies = false).code)
            assertNull(seen[2].header("Cookie"))
            assertNull(seen[3].header("Cookie"))
            assertNull(seen[3].header("Referer"))
        } finally { probe.dispose() }
    }

    @Test fun redirectLoopsAreBoundedAndEveryResponseIsClosed() {
        val bodies = mutableListOf<ResponseBody>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val body = spy("".toResponseBody())
            bodies.add(body)
            response(chain.request(), 302, "/loop").body(body).build()
        }.build()
        val probe = RegularMediaProbe(client) { null }
        try {
            try { probe.inspect("https://site.test/loop", Headers.headersOf()); fail("loop accepted") }
            catch (_: ProtocolException) { /* expected */ }
            assertEquals(21, bodies.size)
            bodies.forEach { verify(it).close() }
        } finally { probe.dispose() }
    }

    @Test fun aDisposedProbeCannotStartEitherRequestPass() {
        var requests = 0
        val probe = RegularMediaProbe(OkHttpClient.Builder().addInterceptor {
            requests++; response(it.request()).build()
        }.build()) { null }
        probe.dispose()
        try { probe.inspect("https://site.test/audio", Headers.headersOf()); fail("disposed check ran") }
        catch (_: IOException) { /* expected */ }
        assertEquals(0, requests)
    }

    @Test fun cancellationClosesRealRequestsInRedirectVerificationAndUnauthorizedRetry() {
        for (stage in listOf("redirect", "verify", "unauthorized")) {
            val stallAt = if (stage == "unauthorized") 3 else 2
            val stalled = CountDownLatch(1)
            val release = CountDownLatch(1)
            val failed = CountDownLatch(1)
            val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS)
                .eventListener(object : EventListener() {
                    override fun callFailed(call: Call, ioe: IOException) { failed.countDown() }
                }).build()
            val executor = Executors.newSingleThreadExecutor()
            val probe = RegularMediaProbe(client) { null }
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker = thread(isDaemon = true) {
                    repeat(stallAt) { index ->
                        server.accept().use { socket ->
                            val reader = socket.getInputStream().bufferedReader()
                            while (!reader.readLine().isNullOrEmpty()) { /* headers */ }
                            if (index == stallAt - 1) {
                                stalled.countDown()
                                release.await(15, TimeUnit.SECONDS)
                            } else {
                                val status = if (stage == "redirect") "302 Found" else if (stage == "unauthorized" && index == 1) "403 Forbidden" else "200 OK"
                                socket.getOutputStream().write(("HTTP/1.1 $status\r\nLocation: /next\r\n" +
                                    "Content-Type: audio/mpeg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                                socket.getOutputStream().flush()
                            }
                        }
                    }
                }
                try {
                    val future = executor.submit<Boolean> {
                        try {
                            val result = probe.inspect("http://127.0.0.1:${server.localPort}/media", Headers.headersOf())
                            if (result.code == 403) probe.inspect("http://127.0.0.1:${server.localPort}/media", Headers.headersOf(), false)
                            false
                        } catch (_: IOException) { true }
                    }
                    assertTrue("$stage did not reach its request", stalled.await(5, TimeUnit.SECONDS))
                    probe.dispose()
                    assertTrue("$stage socket did not cancel", failed.await(3, TimeUnit.SECONDS))
                    assertTrue("$stage completed after cancellation", future.get(3, TimeUnit.SECONDS))
                } finally {
                    probe.dispose()
                    release.countDown()
                    executor.shutdownNow()
                    worker.join(5000)
                    client.dispatcher.executorService.shutdown()
                    client.connectionPool.evictAll()
                }
            }
        }
    }
}
