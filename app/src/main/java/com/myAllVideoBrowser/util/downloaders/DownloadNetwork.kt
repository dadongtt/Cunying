package com.myAllVideoBrowser.util.downloaders

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.myAllVideoBrowser.util.AppLogger
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Wait only when disconnected; every Internet-capable transport is accepted. */
class DownloadNetwork(private val context: Context, private val task: String) {
    private val waiting = Mutex()
    fun directNetworkHandle(): Long? {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return manager.activeNetwork?.networkHandle?.takeIf { manager.defaultProxy == null }
    }

    companion object {
        fun available(context: Context): Boolean {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
            return manager.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }
    suspend fun awaitAvailable(controller: FileBasedDownloadController) {
        if (controller.isInterrupted()) throw CancellationException("Download interrupted")
        if (available(context)) return
        waiting.withLock {
            if (!available(context)) {
                val started = System.nanoTime()
                AppLogger.download("task=$task waiting_for_network")
                while (!available(context)) {
                    if (controller.isInterrupted()) throw CancellationException("Download interrupted")
                    delay(500)
                }
                AppLogger.download("task=$task network_available resuming waitMs=${java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)}")
            }
        }
    }
}
