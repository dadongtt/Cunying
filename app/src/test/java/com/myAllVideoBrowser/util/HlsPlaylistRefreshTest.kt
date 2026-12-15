package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsPlaylistRefresh
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.strategy.HlsDownloader
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.UrlMediaSegment
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

class HlsPlaylistRefreshTest {
    @get:Rule val folder = TemporaryFolder()

    private fun segment(url: String, duration: Double = 4.0) = UrlMediaSegment(
        url, duration, null, false, null, null, emptyList(),
    )

    @Test fun acceptsCdnAndSignatureChangesWithoutAcceptingAnotherResource() {
        val original = listOf(segment("https://old.test/stream/123.ts?rendition=hd&token=first"))
        val refreshed = listOf(segment("https://new.test/stream/123.ts?token=second&rendition=hd"))
        assertEquals(refreshed.map { it.url }, HlsPlaylistRefresh.match(original, refreshed)?.urls)
        assertNull(HlsPlaylistRefresh.match(original, listOf(refreshed.single().copy(url = "https://new.test/stream/123.ts?rendition=sd"))))
        assertNull(HlsPlaylistRefresh.match(original, listOf(refreshed.single().copy(duration = 5.0))))
        assertNull(HlsPlaylistRefresh.match(original, refreshed + refreshed))
    }

    @Test(timeout = 10000) fun stalledSegmentUsesUpdatedCdnWithoutRequestingSavedOrHealthySegmentsAgain() =
        verifyRecovery(expired = false)

    @Test(timeout = 10000) fun expiredSegmentReadsManifestBeforeFailingTask() =
        verifyRecovery(expired = true)

    @Test(timeout = 15000) fun aNewSignatureCanStillFailUntilTheManifestProvidesAnotherHost() =
        verifyRecovery(expired = false, signatureFirst = true)

    private fun verifyRecovery(expired: Boolean, signatureFirst: Boolean = false) = runBlocking {
        val dir = folder.newFolder()
        val controller = FileBasedDownloadController(dir).apply { start() }
        val checkpoint = dir.resolve("segment_00000.ts").apply { writeText("saved") }
        dir.resolve("segment_00001.ts.part").writeText("old partial")
        dir.resolve("segment_00001.ts.part.validator").writeText("old validator")
        dir.resolve("segment_00001.ts.part.replacement").writeText("old replacement")
        val manifest = "https://media.test/index.m3u8?token=stable"
        val old = (0..2).map { segment("https://old.test/stream/$it.ts") }
        val fresh = (0..2).map { segment("https://new.test/stream/$it.ts") }
        val requests = ConcurrentLinkedQueue<String>()
        val refreshes = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Range"))
            assertNull(request.header("If-Range"))
            val url = request.url
            requests.add(url.host + url.encodedPath)
            val stale = url.host == "old.test" && url.encodedPath.endsWith("/1.ts")
            if (stale && !expired) throw SocketException("Connection reset")
            if (url.host == "new.test") assertNull(request.header("Range"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (stale) 403 else 200).message("test")
                .body("complete".toResponseBody()).build()
        }.build()
        val downloader = HlsDownloader(client, { url, _ ->
            assertEquals(manifest, url)
            old to null
        }, { _, _ -> throw IOException("test reached merge") }, threadCount = if (expired) 1 else 4, videoCodec = null,
            tuning = DownloadTuning.Snapshot(mapOf(Parameter.REFRESH_AFTER to 2, Parameter.REFRESH_INTERVAL to 5)),
            refreshMediaSegments = { url, _ ->
                assertEquals(manifest, url)
                if (expired) withTimeout(2000) {
                    while (!dir.resolve("segment_00002.ts").exists()) delay(10)
                }
                val number = refreshes.incrementAndGet()
                if (signatureFirst && number == 1) old.map { it.copy(url = it.url + "?token=new-signature") } to null
                else fresh to null
            })

        val failure = runCatching {
            downloader.download(VideoTaskItem(manifest).apply { mId = "test-task" }, emptyMap(), dir, controller) {}
        }.exceptionOrNull()
        assertEquals(failure?.toString(), "test reached merge", failure?.message)
        assertEquals(if (signatureFirst) 2 else 1, refreshes.get())
        assertEquals("saved", checkpoint.readText())
        assertEquals("complete", dir.resolve("segment_00001.ts").readText())
        assertEquals("complete", dir.resolve("segment_00002.ts").readText())
        assertEquals(1, requests.count { it == "old.test/stream/2.ts" })
        assertEquals(1, requests.count { it == "new.test/stream/1.ts" })
        assertFalse(requests.any { it.endsWith("/0.ts") || it == "new.test/stream/2.ts" })
    }
}
