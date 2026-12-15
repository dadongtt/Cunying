package com.myAllVideoBrowser.util

import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.myAllVideoBrowser.v2ray.V2Ray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reuses WebView's own HTTP/3 stack; never substitutes page responses or certificates. */
@androidx.annotation.OptIn(Profile.ExperimentalAddQuicHints::class)
object Http3DirectCompatibility {
    private val policy = Http3RecoveryPolicy(SystemClock::elapsedRealtime)

    @SuppressLint("RequiresFeature") // Both required WebView features are checked before use.
    fun recover(
        view: WebView,
        url: String,
        method: String,
        description: String,
        scope: CoroutineScope,
        appProxyConfigured: Boolean,
        enabled: () -> Boolean,
        stillCurrent: () -> Boolean,
    ) {
        if (!enabled() || appProxyConfigured || !view.isShown ||
            !stillCurrent() || hasSystemRoute(view) || !supportsHints()) return
        val origin = policy.claim(url, method, true, description) ?: return
        val appContext = view.context.applicationContext
        val job = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    V2Ray.init(appContext)
                    if (!V2Ray.initialized) null else JSONObject(V2Ray.ProbeHttp3(origin))
                }
                AppLogger.browser("event=direct_http3_probe origin=$origin ok=${result?.optBoolean("ok") ?: false} " +
                    "reason=${result?.optString("reason") ?: "native_unavailable"} elapsedMs=${result?.optLong("elapsedMs") ?: 0}")
                if (result?.optBoolean("ok") != true || !enabled() || !stillCurrent() || !view.isShown ||
                    hasSystemRoute(view) || !supportsHints()) return@launch
                WebViewCompat.getProfile(view).preferQuicFor(setOf(origin))
                if (enabled() && stillCurrent()) {
                    AppLogger.browser("event=direct_http3_retry origin=$origin")
                    view.reload()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AppLogger.browser("event=direct_http3_unavailable origin=$origin reason=${failure.javaClass.simpleName}")
            }
        }
        // Also releases the lease if the ViewModel scope was cancelled before launch.
        job.invokeOnCompletion { policy.release(origin) }
    }

    private fun supportsHints() = runCatching {
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.ADD_QUIC_HINTS_V1)
    }.getOrDefault(false)

    // An explicitly selected app/system proxy or VPN keeps control of routing.
    private fun hasSystemRoute(view: WebView): Boolean = runCatching {
        val manager = view.context.getSystemService(ConnectivityManager::class.java) ?: return true
        manager.defaultProxy != null || manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(true)
}
