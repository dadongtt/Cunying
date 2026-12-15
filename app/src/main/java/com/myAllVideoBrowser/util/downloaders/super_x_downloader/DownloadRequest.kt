package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Response

/** Keep cancellation active until the entire response body has been consumed. */
internal suspend fun <T> Call.readDownloadResponse(
    controller: FileBasedDownloadController, read: (Response) -> T,
): T = coroutineScope {
    val request = this@readDownloadResponse
    val watcher = launch(Dispatchers.IO) {
        try {
            while (isActive && !controller.isInterrupted()) delay(100)
        } finally { request.cancel() }
    }
    try {
        currentCoroutineContext().ensureActive()
        if (controller.isInterrupted()) throw CancellationException("Download interrupted")
        request.execute().use(read)
    } finally {
        withContext(NonCancellable) { watcher.cancelAndJoin() }
    }
}
