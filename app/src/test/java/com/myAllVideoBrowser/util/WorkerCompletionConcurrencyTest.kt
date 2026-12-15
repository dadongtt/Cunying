package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.generic_downloader.workers.GenericDownloadWorker
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WorkerCompletionConcurrencyTest {
    @Test(timeout=5000) fun roomCallbackCanReadCompletionWhileFinalizerWaitsHoldingWorkerMonitor() {
        val worker=Mockito.mock(GenericDownloadWorker::class.java, Mockito.CALLS_REAL_METHODS)
        val callbackThread=Executors.newSingleThreadExecutor()
        try {
            synchronized(worker) {
                worker.setDone()
                val persisted=callbackThread.submit<Boolean> { worker.getDone() }
                assertTrue(persisted.get(1,TimeUnit.SECONDS))
            }
        } finally { callbackThread.shutdownNow() }
    }
}
