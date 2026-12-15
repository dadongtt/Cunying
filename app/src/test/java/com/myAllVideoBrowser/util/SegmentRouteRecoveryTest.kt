package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentRoutePlanner
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsPeerHealth
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class SegmentRouteRecoveryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout = 15000) fun normalDownloadMovesOffAnEdgeThatTruncatesAt4096WithoutManualRetry() = runBlocking {
        val badIp = InetAddress.getByName("127.0.0.1")
        val goodIp = InetAddress.getByName("127.0.0.2")
        val bad = ServerSocket(0, 8, badIp)
        val good = ServerSocket(bad.localPort, 8, goodIp)
        val executor = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        val data = ByteArray(80_000) { (it % 251).toByte() }
        val badCalls = AtomicInteger(); val goodCalls = AtomicInteger()
        fun serve(server: ServerSocket, broken: Boolean) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3000
                        val reader = socket.getInputStream().bufferedReader()
                        val first = reader.readLine()
                        val headers = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList()
                        assertEquals("GET /segment.ts?auth_key=unchanged HTTP/1.1", first)
                        assertTrue(headers.any { it.equals("Host: cdn.test:${bad.localPort}", true) })
                        val start = headers.firstOrNull { it.startsWith("Range:", true) }
                            ?.substringAfter("bytes=")?.substringBefore('-')?.toInt() ?: 0
                        if (broken) badCalls.incrementAndGet() else goodCalls.incrementAndGet()
                        val response = buildString {
                            append(if (start > 0) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                            append("Content-Length: ${data.size - start}\r\nETag: \"stable\"\r\nConnection: close\r\n")
                            if (start > 0) append("Content-Range: bytes $start-${data.lastIndex}/${data.size}\r\n")
                            append("\r\n")
                        }
                        socket.getOutputStream().apply {
                            write(response.toByteArray())
                            write(data, start, if (broken) minOf(4096, data.size - start) else data.size - start)
                            flush()
                        }
                    }
                } catch (error: java.io.IOException) { if (!server.isClosed) throw error }
            }
        }
        val badJob = executor.submit { serve(bad, true) }
        val goodJob = executor.submit { serve(good, false) }
        try {
            val client = OkHttpClient.Builder().dns(Dns { listOf(badIp, goodIp) }).build()
            val dir = temporary.newFolder(); val file = File(dir, "segment.ts")
            SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                maxAttempts = 2, retryDelayMillis = { 0 })
                .download("http://cdn.test:${bad.localPort}/segment.ts?auth_key=unchanged", file, "route-test", 8)
            assertArrayEquals(data, file.readBytes())
            assertEquals(1, badCalls.get()); assertEquals(1, goodCalls.get())
            assertFalse(File(file.path + ".part").exists())
        } finally {
            bad.close(); good.close(); executor.shutdownNow()
            badJob.get(); goodJob.get()
        }
    }

    @Test fun routeFailuresAreIsolatedPerResourceAndNeverDropAllDnsAnswers() {
        val a = InetAddress.getByName("127.0.0.1"); val b = InetAddress.getByName("127.0.0.2")
        val delegate = Dns { listOf(a, b) }; val routes = SegmentRoutePlanner()
        routes.failed("one", a.hostAddress!!)
        assertEquals(listOf(b, a), routes.dns(delegate, "one").lookup("cdn.test"))
        assertEquals(listOf(a, b), routes.dns(delegate, "two").lookup("cdn.test"))
        routes.failed("one", b.hostAddress!!)
        assertEquals(listOf(a, b), routes.dns(delegate, "one").lookup("cdn.test"))
    }

    @Test(timeout = 15000) fun newHlsSegmentsBypassTheOldPooledPeerAndReuseTheNewConnection() = runBlocking {
        val oldIp = InetAddress.getByName("127.0.0.1")
        val newIp = InetAddress.getByName("127.0.0.2")
        val oldServer = ServerSocket(0, 8, oldIp)
        val newServer = ServerSocket(oldServer.localPort, 8, newIp)
        val executor = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        val oldRequests = AtomicInteger()
        val newRequests = AtomicInteger()
        val newConnections = AtomicInteger()
        val data = ByteArray(512 * 1024) { (it % 251).toByte() }
        fun serve(server: ServerSocket, calls: AtomicInteger, connections: AtomicInteger? = null) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        connections?.incrementAndGet()
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        val output = socket.getOutputStream()
                        while (reader.readLine() != null) {
                            val headers = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList()
                            assertTrue(headers.any { it.equals("Host: cdn.test:${oldServer.localPort}", true) })
                            calls.incrementAndGet()
                            output.write("HTTP/1.1 200 OK\r\nContent-Length: ${data.size}\r\n\r\n".toByteArray())
                            output.write(data)
                            output.flush()
                        }
                    }
                } catch (error: java.io.IOException) {
                    if (!server.isClosed) throw error
                }
            }
        }
        val oldJob = executor.submit { serve(oldServer, oldRequests) }
        val newJob = executor.submit { serve(newServer, newRequests, newConnections) }
        val client = OkHttpClient.Builder().dns(Dns { listOf(oldIp, newIp) }).build()
        val routes = SegmentRoutePlanner()
        val health = HlsPeerHealth(now = { 0L }, event = {})
        val origin = HlsPeerHealth.Origin("http", "cdn.test", oldServer.localPort)
        val url = "http://cdn.test:${oldServer.localPort}"
        try {
            client.newCall(Request.Builder().url("$url/warmup").build()).execute().use {
                assertArrayEquals(data, it.body.bytes())
            }
            assertEquals(1, client.connectionPool.idleConnectionCount())
            for (segment in listOf("failed-one", "failed-two")) {
                health.finish(health.begin(1, origin, false), 1, segment, oldIp.hostAddress!!, true, 0, 0)
            }
            val dir = temporary.newFolder()
            val downloader = SegmentDownloader(client, emptyMap(), FileBasedDownloadController(dir).apply { start() },
                maxAttempts = 1, routePlanner = routes, restartFromZero = true, directNetworkHandle = { 1 })
                .usePeerHealth(health)
            for (i in 0..1) {
                val file = File(dir, "$i.ts")
                downloader.download("$url/$i.ts", file, "pooled-route-test", i)
                assertArrayEquals(data, file.readBytes())
            }
            assertEquals(1, oldRequests.get())
            assertEquals(2, newRequests.get())
            assertEquals(1, newConnections.get())
        } finally {
            routes.closeRankedClients()
            client.connectionPool.evictAll()
            oldServer.close()
            newServer.close()
            executor.shutdownNow()
            oldJob.get()
            newJob.get()
        }
    }
}
