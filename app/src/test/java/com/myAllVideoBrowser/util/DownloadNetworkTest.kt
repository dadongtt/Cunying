package com.myAllVideoBrowser.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.myAllVideoBrowser.util.downloaders.DownloadNetwork
import com.myAllVideoBrowser.util.downloaders.super_x_downloader.control.FileBasedDownloadController
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.*
import java.util.concurrent.atomic.AtomicBoolean

class DownloadNetworkTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = mock(Context::class.java)
    private val manager = mock(ConnectivityManager::class.java)
    private val network = mock(Network::class.java)
    private val capabilities = mock(NetworkCapabilities::class.java)
    private val online = AtomicBoolean(true)

    init {
        `when`(context.getSystemService(ConnectivityManager::class.java)).thenReturn(manager)
        `when`(manager.activeNetwork).thenAnswer { if (online.get()) network else null }
        `when`(manager.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
    }

    @Test fun cellularAndVpnCanDownloadWithoutWifiOrValidationFlags() {
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(false)
        for (transport in listOf(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_VPN,
                NetworkCapabilities.TRANSPORT_ETHERNET)) {
            `when`(capabilities.hasTransport(transport)).thenReturn(true)
            assertTrue(DownloadNetwork.available(context))
        }
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(false)
        assertFalse(DownloadNetwork.available(context))
    }

    @Test(timeout = 10000) fun reconnectResumesTheWaitWithoutUserAction() = runBlocking {
        online.set(false)
        val controller = FileBasedDownloadController(temporary.newFolder()).apply { start() }
        val waiting = async(Dispatchers.IO) { DownloadNetwork(context, "task").awaitAvailable(controller) }
        delay(150)
        assertFalse(waiting.isCompleted)
        online.set(true)
        withTimeout(2000) { waiting.await() }
        assertTrue(waiting.isCompleted)
    }

    @Test(timeout = 10000) fun pausingWhileOfflineStopsTheWait() = runBlocking {
        online.set(false)
        val controller = FileBasedDownloadController(temporary.newFolder()).apply { start() }
        val waiting = async(Dispatchers.IO) { DownloadNetwork(context, "task").awaitAvailable(controller) }
        delay(150)
        controller.requestPause()
        val result = runCatching { withTimeout(2000) { waiting.await() } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertTrue(waiting.isCancelled)
    }
}
