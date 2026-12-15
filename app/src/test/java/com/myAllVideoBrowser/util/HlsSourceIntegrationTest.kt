package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.strategy.HlsDownloader
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.HlsEncryptionKey
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.UrlMediaSegment
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLPeerUnverifiedException

class HlsSourceIntegrationTest {
    @get:Rule val temporary = TemporaryFolder()
    private class BeforeMerge : RuntimeException()

    private data class KeyRefreshResult(val error: Throwable?, val refreshes: Int, val requests: List<String>) {
        fun failedCertificateCheck() =
            generateSequence(error) { it.cause }.any { it is SSLPeerUnverifiedException }
    }

    private suspend fun downloadWithRejectedKey(
        directory: File,
        freshKeyHost: String,
        automaticRefresh: Boolean = true,
    ): KeyRefreshResult {
        val manifest = "https://playlist.test/video.m3u8"
        val headers = mapOf("Referer" to "https://page.test/")
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        var refreshes = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request.url.host)
            if (request.url.host == "rejected.test") throw SSLPeerUnverifiedException("Hostname not verified")
            val data = if (request.url.encodedPath.endsWith(".key")) ByteArray(16) else ByteArray(64)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(data.toResponseBody()).build()
        }.build()
        fun segments(keyHost: String) = listOf(
            UrlMediaSegment("https://media.test/video/0.ts", 2.0, null, false, null, null, emptyList(),
                HlsEncryptionKey("AES-128", "https://$keyHost/stream.key"))
        ) to null

        val downloader = HlsDownloader(client, { _, _ -> segments("rejected.test") },
            { _, _ -> throw BeforeMerge() }, threadCount = 1, videoCodec = null,
            refreshMediaSegments = { url, requestHeaders ->
                assertEquals(manifest, url)
                assertEquals(headers, requestHeaders)
                refreshes++
                segments(freshKeyHost)
            }, tuning = DownloadTuning.Snapshot(automaticRefresh = automaticRefresh))
        val controller = FileBasedDownloadController(directory).apply { start() }
        val result = runCatching { downloader.download(VideoTaskItem(manifest), headers, directory, controller) {} }
        return KeyRefreshResult(result.exceptionOrNull(), refreshes, requests.toList())
    }

    @Test(timeout = 10000) fun rejectedKeyFetchesAFreshPlaylistBeforeStartingMedia() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val result = downloadWithRejectedKey(directory, "valid.test")
        assertTrue(result.error.toString(), result.error is BeforeMerge)
        assertEquals(1, result.refreshes)
        assertEquals(listOf("rejected.test", "valid.test", "media.test"), result.requests)
        assertEquals(64L, File(directory, "segment_00000.ts").length())
    }

    @Test(timeout = 10000) fun aSecondCertificateErrorEndsTheAttemptAfterOneRefresh() = runBlocking<Unit> {
        val result = downloadWithRejectedKey(temporary.newFolder(), "rejected.test")
        assertTrue(result.failedCertificateCheck())
        assertEquals(1, result.refreshes)
        assertEquals(listOf("rejected.test", "rejected.test"), result.requests)
    }

    @Test(timeout = 10000) fun aSavedSegmentPreventsSwitchingTheStartupPlaylist() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val checkpoint = File(directory, "segment_00000.ts").apply { writeText("saved segment") }
        val result = downloadWithRejectedKey(directory, "valid.test")
        assertTrue(result.failedCertificateCheck())
        assertEquals(0, result.refreshes)
        assertEquals(listOf("rejected.test"), result.requests)
        assertEquals("saved segment", checkpoint.readText())
    }

    @Test(timeout = 10000) fun startupRefreshRespectsTheAutomaticRefreshSetting() = runBlocking<Unit> {
        val result = downloadWithRejectedKey(temporary.newFolder(), "valid.test", automaticRefresh = false)
        assertTrue(result.failedCertificateCheck())
        assertEquals(0, result.refreshes)
        assertEquals(listOf("rejected.test"), result.requests)
    }

    @Test(timeout = 18000) fun refreshAndALaterFailureDoNotDiscardWorkingFallbacks() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val store = DownloadSourceCandidates(File(temporary.newFolder(), "sources.json"))
        val manifest = "https://playlist.test/video.m3u8"
        store.succeeded(manifest, "https://second.test/video/0.ts", store.generation())
        Thread.sleep(25)
        store.succeeded(manifest, "https://first.test/video/0.ts", store.generation())
        val bytes = ByteArray(120_000) { (it % 251).toByte() }
        File(directory, "segment_00001.ts").writeBytes(bytes) // A real completed non-intro proof.
        val firstTried = AtomicInteger()
        val secondTried = AtomicInteger()
        val laterUsedFallback = AtomicInteger()
        val missingRequested = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val refreshed = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val path = request.url.encodedPath
            if (host == "old.test" && path.endsWith("/2.ts")) throw SocketException("reset")
            if (host == "old.test" && path.endsWith("/3.ts")) {
                check(secondFinished.await(8, TimeUnit.SECONDS))
                throw SocketException("late failure")
            }
            if (host == "first.test" && path.endsWith("/2.ts")) {
                firstTried.incrementAndGet(); throw SocketException("try next proven source")
            }
            if (host == "second.test" && path.endsWith("/2.ts")) {
                secondTried.incrementAndGet(); missingRequested.countDown()
                Thread.sleep(600) // The refresh returns while this whole segment is in flight.
                if (chain.call().isCanceled()) throw SocketException("fallback was overwritten")
                secondFinished.countDown()
            }
            if (host != "old.test" && path.endsWith("/3.ts")) laterUsedFallback.incrementAndGet()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(bytes.toResponseBody()).build()
        }.build()
        val segments = (0..3).map { UrlMediaSegment("https://old.test/video/$it.ts", 2.0, null, false, null, null, emptyList()) }
        val controller = FileBasedDownloadController(directory).apply { start() }
        val downloader = HlsDownloader(client, { _, _ -> segments to null }, { _, _ -> throw BeforeMerge() },
            threadCount = 3, videoCodec = null, candidates = store,
            refreshMediaSegments = { _, _ ->
                check(missingRequested.await(8, TimeUnit.SECONDS))
                refreshed.incrementAndGet(); segments to null
            }, tuning = DownloadTuning.Snapshot(mapOf(Parameter.REFRESH_AFTER to 2, Parameter.IDLE to 20)))
        val result = runCatching { downloader.download(VideoTaskItem(manifest).apply { mId = "rotation" }, emptyMap(), directory, controller) {} }
        assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is BeforeMerge)
        assertTrue(firstTried.get() > 0)
        assertTrue(secondTried.get() > 0)
        assertTrue(laterUsedFallback.get() > 0)
        assertTrue(refreshed.get() > 0)
        for (i in 0..3) assertArrayEquals(bytes, File(directory, "segment_${"%05d".format(i)}.ts").readBytes())
    }
}
