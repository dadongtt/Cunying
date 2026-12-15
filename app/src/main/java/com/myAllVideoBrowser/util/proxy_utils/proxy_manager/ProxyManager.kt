package com.myAllVideoBrowser.util.proxy_utils.proxy_manager

import android.os.Build
import android.util.Log
import androidx.webkit.WebViewFeature
import com.myAllVideoBrowser.DLApplication.Companion.DEBUG_TAG
import com.myAllVideoBrowser.v2ray.V2Ray
import java.io.Serializable

/**
 * Represents a single proxy server in a chain.
 * Based on the provided template.
 */
data class ProxyHop(
    val type: String,
    val address: String,
    val port: Int,
    val username: String? = null,
    val password: String? = null
) : Serializable

/**
 * Manages the Xray proxy lifecycle using the V2Ray JNI wrapper.
 * Full support for proxy chaining.
 */
object ProxyManager {
    private const val TAG = "$DEBUG_TAG ProxyManager"

    /**
     * Starts a local proxy that can chain through a series of other proxies.
     * This is the main function that implements the logic from your template.
     */
    fun startProxyChain(
        localPort: Int,
        localUser: String,
        localPass: String,
        hops: List<ProxyHop>,
        dnsUrl: String? = null
    ): Boolean {
        if (isProxyRunning()) {
            com.myAllVideoBrowser.util.AppLogger.raw { Log.w(TAG, "Proxy is already running. Stopping first.") }
            stopLocalProxy()
        }

        val xrayJsonConfig = try {
            ProxyChainConfig.build(localPort, localUser, localPass, hops, dnsUrl)
        } catch (error: IllegalArgumentException) {
            com.myAllVideoBrowser.util.AppLogger.browserError { "event=proxy_config_invalid reason=invalid_secure_dns_or_proxy_config" }
            return false
        }
        com.myAllVideoBrowser.util.AppLogger.browserSummary {
            "event=proxy_config_ready secureDnsConfigured=${dnsUrl != null} proxyHops=${hops.size} " +
                "directTargetStrategy=${if (dnsUrl == null) "AsIs" else "UseIP"} systemFallbackPossible=true " +
                "dnsEndpointMode=${if (dnsUrl == null) "system" else if (hops.isEmpty()) "local_bootstrap" else "proxy_route"}"
        }

        try {
            V2Ray.init(com.myAllVideoBrowser.util.ContextUtils.getApplicationContext())
            val result = V2Ray.XrayRun(xrayJsonConfig)
            if (result == 0L) {
                com.myAllVideoBrowser.util.AppLogger.raw { Log.i(TAG, "V2Ray proxy chain started successfully on port $localPort") }
                return waitForProxy(localPort)
            } else {
                com.myAllVideoBrowser.util.AppLogger.browserError { "event=proxy_start_failed reason=native_exit_code code=$result" }
                com.myAllVideoBrowser.util.AppLogger.raw { Log.e(TAG, "V2Ray.XrayRun returned a non-zero error code: $result") }
                return false
            }
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.browserError { "event=proxy_start_failed reason=${e.javaClass.simpleName}" }
            com.myAllVideoBrowser.util.AppLogger.raw { Log.e(TAG, "Failed to start V2Ray proxy chain", e) }
            return false
        }
    }

    fun stopLocalProxy() {
        if (!isProxyRunning()) return
        try {
            V2Ray.XrayStop()
            com.myAllVideoBrowser.util.AppLogger.raw { Log.i(TAG, "V2Ray proxy stop command issued.") }
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.raw { Log.e(TAG, "Error stopping V2Ray proxy", e) }
        }
    }

    fun isProxyRunning(): Boolean {
        if (!isProxySupported()) {
            return false
        }
        return try {
            V2Ray.initialized && V2Ray.XrayIsRunning() != 0L
        } catch (e: Throwable) {
            com.myAllVideoBrowser.util.AppLogger.raw { Log.w(TAG, "Could not check V2Ray status, assuming not running.", e) }
            false
        }
    }

    private fun waitForProxy(port: Int, timeoutMs: Long = 2000): Boolean {
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < timeoutMs) {
            try {
                java.net.Socket("127.0.0.1", port).use {
                    com.myAllVideoBrowser.util.AppLogger.raw { Log.i(TAG, "Proxy port $port is verified active.") }
                    return true
                }
            } catch (e: Throwable) {
                Thread.sleep(50)
            }
        }
        com.myAllVideoBrowser.util.AppLogger.raw { Log.e(TAG, "Proxy started but port $port never became reachable.") }
        com.myAllVideoBrowser.util.AppLogger.browserError { "event=proxy_start_failed reason=local_port_timeout timeoutMs=$timeoutMs" }
        return false
    }

    fun isProxySupported(): Boolean {
        // last version of xray not working on androids below 10 (30)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false
        }
        return try {
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        } catch (_: Throwable) {
            false
        }
    }
}
