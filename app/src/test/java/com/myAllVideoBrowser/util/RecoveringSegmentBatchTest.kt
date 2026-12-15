package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.RecoveringSegmentBatch
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentDownloader
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class RecoveringSegmentBatchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test(timeout=10000) fun exhaustedSegmentIsRecoveredWithoutRedownloadingHealthySegments() = runBlocking {
        val dir=temporary.newFolder()
        val calls=ConcurrentHashMap<String,AtomicInteger>()
        val bytes=ByteArray(256){it.toByte()}
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val path=chain.request().url.encodedPath
            val attempt=calls.computeIfAbsent(path){AtomicInteger()}.incrementAndGet()
            val fails=path=="/bad" && attempt<=2
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if(fails)503 else 200).message(if(fails)"Busy" else "OK")
                .body((if(fails)ByteArray(0)else bytes).toResponseBody()).build()
        }.build()
        val controller=FileBasedDownloadController(dir).apply{start()}
        val downloader=SegmentDownloader(client,emptyMap(),controller,maxAttempts=2,retryDelayMillis={0})
        val recovered=mutableListOf<String>()
        val completed=AtomicInteger()
        RecoveringSegmentBatch { }.download(listOf("bad","good1","good2"),2) { item, recovering ->
            if(recovering)recovered.add(item)
            downloader.download("https://test.local/$item",File(dir,item),"test",item)
            completed.incrementAndGet()
        }
        assertEquals(listOf("bad"),recovered)
        assertEquals(3,completed.get())
        assertEquals(3,calls["/bad"]?.get())
        assertEquals(1,calls["/good1"]?.get())
        assertEquals(1,calls["/good2"]?.get())
        assertArrayEquals(bytes,File(dir,"bad").readBytes())
        assertFalse(File(dir,"bad.part").exists())
    }

    @Test(timeout = 10000) fun explicitRecoveryLimitDoesNotRepeatTheHealthySegment() = runBlocking {
        val output = File(temporary.newFolder(), "healthy.ts")
        val failedAttempts = AtomicInteger()
        val retried = mutableListOf<String>()
        val error = runCatching {
            RecoveringSegmentBatch(
                recoveryRounds = 1,
                coolDown = {},
            ).download(listOf("stuck", "healthy"), 2, onRecovery = { item, _ -> retried.add(item) }) { item, _ ->
                if (item == "stuck") {
                    failedAttempts.incrementAndGet()
                    throw IOException("Connection reset")
                }
                output.writeText("complete")
            }
        }.exceptionOrNull()

        assertEquals("Connection reset", error?.message)
        assertEquals(listOf("stuck"), retried)
        assertEquals(2, failedAttempts.get())
        assertEquals("complete", output.readText())
    }

    @Test(timeout = 10000) fun aFailedSegmentCanFinishWhileAnUnrelatedSegmentIsStillRunning() = runBlocking {
        val slowStarted = CompletableDeferred<Unit>()
        val retryFinished = CompletableDeferred<Unit>()
        withTimeout(2000) {
            RecoveringSegmentBatch(coolDown = {}).download(listOf("slow", "failed"), 2) { item, recovering ->
                if (item == "slow") {
                    slowStarted.complete(Unit)
                    retryFinished.await()
                } else if (recovering) {
                    retryFinished.complete(Unit)
                } else {
                    slowStarted.await()
                    throw IOException("Connection reset")
                }
            }
        }
        assertTrue(retryFinished.isCompleted)
    }

    @Test(timeout=10000) fun permanentFailureIsReportedAfterHealthySegmentsFinish() = runBlocking {
        val good=mutableSetOf<String>()
        val calls=ConcurrentHashMap<String,AtomicInteger>()
        var failed=false
        try {
            RecoveringSegmentBatch { }.download(listOf("bad","good"),1) { item, _ ->
                calls.computeIfAbsent(item){AtomicInteger()}.incrementAndGet()
                if(item=="bad")throw com.myAllVideoBrowser.util.downloaders.super_x_downloader.PermanentSegmentException("HTTP 404 segment 94")
                synchronized(good){good.add(item)}
            }
        } catch(error:IOException){failed=true;assertTrue(error.message.orEmpty().contains("HTTP 404"))}
        assertTrue(failed)
        assertEquals(setOf("good"),good)
        assertEquals(1,calls["bad"]?.get())
        assertEquals(1,calls["good"]?.get())
    }

    @Test(timeout=10000) fun pauseDuringRecoveryDoesNotContinueDownloading() = runBlocking {
        val controller=FileBasedDownloadController(temporary.newFolder()).apply{start()}
        val client=OkHttpClient.Builder().addInterceptor { throw IOException("connection reset") }.build()
        val output=File(temporary.root,"paused.ts")
        val downloader=SegmentDownloader(client,emptyMap(),controller,maxAttempts=1)
        var canceled=false
        try {
            RecoveringSegmentBatch { controller.requestPause() }.download(listOf(1),1) { _, _ ->
                downloader.download("https://test.local/segment",output,"test",94)
            }
        }catch(_:CancellationException){canceled=true}
        assertTrue(canceled)
        assertFalse(output.exists())
    }

    @Test(timeout=10000) fun parallelismRemainsBoundedEvenWhileTransfersSuspend() = runBlocking {
        val active=AtomicInteger()
        val maximum=AtomicInteger()
        RecoveringSegmentBatch { }.download((1..12).toList(),2) { _, _ ->
            val now=active.incrementAndGet()
            maximum.accumulateAndGet(now){old,value -> maxOf(old,value)}
            delay(10)
            active.decrementAndGet()
        }
        assertEquals(2,maximum.get())
    }
}
