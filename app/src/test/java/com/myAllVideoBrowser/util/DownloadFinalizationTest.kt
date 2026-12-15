package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.ProgressInfo
import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskItem
import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.strategy.HlsDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentTaskLocks
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.UrlMediaSegment
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class DownloadFinalizationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun durableCancellationRestoresItsTombstoneAndOnlyExplicitCompletionClearsThePendingIntent() {
        val values = mutableMapOf<String, Boolean>()
        val context = org.mockito.Mockito.mock(android.content.Context::class.java)
        val prefs = org.mockito.Mockito.mock(android.content.SharedPreferences::class.java)
        val editor = org.mockito.Mockito.mock(android.content.SharedPreferences.Editor::class.java)
        org.mockito.Mockito.`when`(context.getSharedPreferences("cancelled_download_cleanup", 0)).thenReturn(prefs)
        org.mockito.Mockito.`when`(prefs.edit()).thenReturn(editor)
        org.mockito.Mockito.`when`(editor.commit()).thenReturn(true)
        org.mockito.Mockito.`when`(editor.putBoolean(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean())).thenAnswer {
            values[it.getArgument(0)] = it.getArgument(1); editor
        }
        org.mockito.Mockito.`when`(editor.remove(org.mockito.ArgumentMatchers.anyString())).thenAnswer {
            values.remove(it.getArgument<String>(0)); editor
        }
        org.mockito.Mockito.`when`(prefs.all).thenAnswer { values.toMap() }
        org.mockito.Mockito.`when`(prefs.contains(org.mockito.ArgumentMatchers.anyString())).thenAnswer { values.containsKey(it.getArgument<String>(0)) }
        val id = "durable-cancel-test"
        DownloadCancellation.begin(context, id, true)
        RemovedDownloads.unmark(id) // Simulate process-local state being lost.
        assertTrue(DownloadCancellation.contains(context, id))
        DownloadCancellation.restore(context)
        assertTrue(RemovedDownloads.isCleanupPending(id))
        assertTrue(RemovedDownloads.contains(id))
        assertEquals(mapOf(id to true), DownloadCancellation.pending(context))
        DownloadCancellation.complete(context, id)
        assertFalse(DownloadCancellation.contains(context, id))
        assertFalse(RemovedDownloads.isCleanupPending(id))
        assertTrue(RemovedDownloads.contains(id)) // Late old-worker callbacks remain suppressed.
    }

    @Test fun candidateSourcesPersistWithoutKeepingSignaturesAndStayScopedToTheManifestProvider() {
        val file = File(temporary.newFolder(), "sources.json")
        val store = DownloadSourceCandidates(file)
        store.succeeded("https://playlist.test/video/one?token=private", "https://good.test/v/1.ts?sign=secret", store.generation())
        val reopened = DownloadSourceCandidates(file)
        assertEquals(listOf("https://good.test/v/2.ts?sign=current"),
            reopened.alternatives("https://playlist.test/another", "https://bad.test/v/2.ts?sign=current"))
        assertTrue(reopened.alternatives("https://unrelated.test/video", "https://bad.test/v/2.ts").isEmpty())
        assertFalse(file.readText().contains("private"))
        assertFalse(file.readText().contains("secret"))
    }

    @Test fun clearingCandidateSourcesCannotBeUndoneByAnAlreadyRunningTask() {
        val store = DownloadSourceCandidates(File(temporary.newFolder(), "sources.json"))
        val generation = store.generation()
        store.succeeded("https://playlist.test/", "https://cdn.test/a", generation)
        store.clear()
        store.succeeded("https://playlist.test/", "https://cdn.test/b", generation)
        assertEquals(0, store.count())
        assertEquals(0L, store.sizeBytes())
        store.succeeded("https://playlist.test/", "https://cdn.test/b", store.generation())
        assertEquals(1, store.count())
    }

    @Test fun aRememberedHttpOriginCannotDowngradeAnHttpsSegment() {
        val store = DownloadSourceCandidates(File(temporary.newFolder(), "sources.json"))
        store.succeeded("https://playlist.test/", "http://cdn.test/a", store.generation())
        assertTrue(store.alternatives("https://playlist.test/", "https://old.test/a").isEmpty())
    }

    @Test fun aLateNotificationIsInvalidAfterCancellationOrAReplacementWorkerStarts() {
        DownloadNotificationSession.begin("task", "first")
        assertTrue(DownloadNotificationSession.isCurrent("task", "first"))
        DownloadNotificationSession.retire("task")
        assertFalse(DownloadNotificationSession.isCurrent("task", "first"))
        DownloadNotificationSession.begin("task", "second")
        assertFalse(DownloadNotificationSession.isCurrent("task", "first"))
        assertTrue(DownloadNotificationSession.isCurrent("task", "second"))
    }

    @Test fun repeatedMergeProgressDoesNotResetStageDuration() {
        var time = 100L
        val stages = DownloadStageTimes { time }
        stages.enter("download")
        time += 30_000
        stages.enter("merge")
        time += 20_000
        stages.enter("merge")
        time += 16_000
        stages.enter("save")
        time += 2_000
        val summary = stages.summary()
        assertTrue(summary, summary.contains("downloadMs=30000"))
        assertTrue(summary, summary.contains("mergeMs=36000"))
        assertTrue(summary, summary.contains("saveMs=2000"))
        assertTrue(summary, summary.contains("elapsedMs=68000"))
    }

    @Test fun pausedFailedAndPendingCancellationRowsKeepTheirTemporaryDirectoriesProtected() {
        val states = listOf(VideoTaskState.PAUSE, VideoTaskState.ERROR, VideoTaskState.CANCEL_CLEANUP,
            VideoTaskState.DOWNLOADING, VideoTaskState.SUCCESS, VideoTaskState.CANCELED)
        val retained = AppCacheCleaner.retainedTaskIds(states.map { ProgressInfo(id = "$it", downloadStatus = it) })
        assertEquals(states.take(4).map { "$it" }.toSet(), retained)
    }

    @Test fun aFailedFileDeletionIsReportedAndDoesNotPretendToFreeSpace() {
        val root = temporary.newFolder()
        val actual = File(root, "locked.part").apply { writeText("keep") }
        val cannotDelete = object : File(actual.path) { override fun delete() = false }
        assertTrue(runCatching { CacheFileSafety.removeChecked(root, cannotDelete) }.isFailure)
        assertTrue(actual.exists())
        assertEquals(4L, actual.length())
    }

    @Test(timeout = 5000) fun cleanupUsingAnEquivalentPathWaitsForTheSameDownloadLock() = runBlocking<Unit> {
        val root = temporary.newFolder()
        File(root, "alias").mkdirs()
        val directory = File(root, "task").apply { mkdirs() }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val transfer = launch(Dispatchers.IO) {
            SegmentTaskLocks.withTask(directory.path) { entered.complete(Unit); release.await() }
        }
        entered.await()
        val cleanup = async(Dispatchers.IO) {
            SegmentTaskLocks.withTask(File(root, "alias/../task").path) { true }
        }
        try { delay(100); assertFalse(cleanup.isCompleted) }
        finally { release.complete(Unit) }
        assertTrue(cleanup.await())
        transfer.join()
    }

    @Test fun formatBadgeUsesTheSavedExtensionOrMimeWithoutReadingTheFile() {
        assertEquals("MP4", DownloadFileFormat.label("finished.mp4", "application/vnd.apple.mpegurl"))
        assertEquals("JPG", DownloadFileFormat.label("photo.jpg", "image/jpeg"))
        assertEquals("JPG", DownloadFileFormat.label("photo", "image/jpeg"))
        assertEquals("未知", DownloadFileFormat.label("file", "application/octet-stream"))
    }

    @Test fun diagnosticRotationKeepsTotalFilesWithinTenMegabytes() {
        val dir = temporary.newFolder()
        val line = "x".repeat(1024 * 1024) + "\n"
        repeat(13) { DiagnosticLog.appendTo(dir, "$it $line") }
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 10L * 1024 * 1024)
        assertEquals(setOf("current.log", "previous.log"), dir.listFiles()!!.map { it.name }.toSet())
        assertFalse(File(dir, "previous.log").readText().startsWith("0 "))
        assertTrue(File(dir, "current.log").readText().contains("12 "))
    }

    private class BeforeMerge : RuntimeException()

    @Test(timeout = 15000) fun rememberedOriginMustPassAFullSegmentProofBeforeMissingSegmentsUseIt() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val store = DownloadSourceCandidates(File(temporary.newFolder(), "sources.json"))
        val manifest = "https://playlist.test/video.m3u8"
        store.succeeded(manifest, "https://good.test/v/0.ts", store.generation())
        val sample = ByteArray(120_000) { (it % 251).toByte() }
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val path = request.url.encodedPath
            order.add("$host$path")
            if (host == "old.test" && (path.endsWith("/1.ts") || path.endsWith("/3.ts"))) throw java.net.SocketException("Connection reset")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(sample.toResponseBody()).build()
        }.build()
        val segments = (0..3).map { UrlMediaSegment("https://old.test/v/$it.ts", 2.0, null, false, null, null, emptyList()) }
        val controller = FileBasedDownloadController(directory).apply { start() }
        val downloader = HlsDownloader(client, { _, _ -> segments to null }, { _, _ -> throw BeforeMerge() },
            threadCount = 3, videoCodec = null,
            refreshMediaSegments = { _, _ -> segments to null }, candidates = store,
            tuning = DownloadTuning.Snapshot(mapOf(Parameter.REFRESH_AFTER to 2, Parameter.REFRESH_INTERVAL to 5)))
        val result = runCatching { downloader.download(VideoTaskItem(manifest).apply { mId = "proof" }, emptyMap(), directory, controller) {} }
        assertTrue(result.exceptionOrNull().toString(), result.exceptionOrNull() is BeforeMerge)
        assertTrue(order.toString(), order.indexOf("good.test/v/2.ts") >= 0)
        assertTrue(order.toString(), order.indexOf("good.test/v/1.ts") > order.indexOf("good.test/v/2.ts"))
        assertTrue(order.toString(), order.indexOf("good.test/v/3.ts") > order.indexOf("good.test/v/2.ts"))
        for (i in 0..3) assertArrayEquals(sample, File(directory, "segment_${"%05d".format(i)}.ts").readBytes())
    }

    @Test(timeout = 10000) fun differentCandidateBytesNeverBecomeAReplacementDownloadSource() = runBlocking<Unit> {
        val directory = temporary.newFolder()
        val store = DownloadSourceCandidates(File(temporary.newFolder(), "sources.json"))
        val manifest = "https://playlist.test/video.m3u8"
        store.succeeded(manifest, "https://wrong.test/v/0.ts", store.generation())
        val proofAttempts = AtomicInteger()
        val wrongMissingRequests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val sample = !request.url.encodedPath.endsWith("/2.ts")
            if (request.url.host == "old.test" && !sample) throw java.net.SocketException("Connection reset")
            if (request.url.host == "wrong.test") {
                if (sample) proofAttempts.incrementAndGet() else wrongMissingRequests.incrementAndGet()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((if (request.url.host == "wrong.test") "wrong-data" else "right-data").toResponseBody()).build()
        }.build()
        val segments = (0..2).map { UrlMediaSegment("https://old.test/v/$it.ts", 2.0, null, false, null, null, emptyList()) }
        val controller = FileBasedDownloadController(directory).apply { start() }
        val downloader = HlsDownloader(client, { _, _ -> segments to null }, { _, _ -> throw BeforeMerge() },
            threadCount = 2, videoCodec = null, candidates = store,
            refreshMediaSegments = { _, _ -> segments to null },
            tuning = DownloadTuning.Snapshot(mapOf(Parameter.REFRESH_AFTER to 2)))
        withTimeoutOrNull(3500) { downloader.download(VideoTaskItem(manifest).apply { mId = "reject-proof" }, emptyMap(), directory, controller) {} }
        assertEquals(1, proofAttempts.get())
        assertEquals(0, wrongMissingRequests.get())
        assertFalse(File(directory, "segment_00002.ts").exists())
    }
}
