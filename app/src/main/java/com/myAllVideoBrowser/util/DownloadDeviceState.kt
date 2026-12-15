package com.myAllVideoBrowser.util

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Event-only diagnostics. Does not wake the screen or poll the phone. */
object DownloadDeviceState {
    private var installed = false
    @Volatile private var foreground = false
    fun isForeground() = foreground
    /** Sample the route at lifecycle events only; never gate downloads or register another listener. */
    fun networkSnapshot(context: Context): String = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: return@runCatching "network=unknown"
        val network = manager.activeNetwork ?: return@runCatching "network=none"
        val caps = manager.getNetworkCapabilities(network)
        val transports = listOf(
            "wifi" to NetworkCapabilities.TRANSPORT_WIFI,
            "cellular" to NetworkCapabilities.TRANSPORT_CELLULAR,
            "vpn" to NetworkCapabilities.TRANSPORT_VPN,
            "ethernet" to NetworkCapabilities.TRANSPORT_ETHERNET
        ).filter { caps?.hasTransport(it.second) == true }.joinToString("+") { it.first }
        "network=${network.networkHandle} transport=${transports.ifEmpty { "other" }} " +
            "validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)} " +
            "systemProxy=${manager.defaultProxy != null}"
    }.getOrDefault("network=unknown")
    fun snapshot(context: Context): String = runCatching {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        "foreground=$foreground interactive=${power.isInteractive} locked=${keyguard.isKeyguardLocked} " +
            "powerSave=${power.isPowerSaveMode} idle=${power.isDeviceIdleMode} " +
            "batteryExempt=${power.isIgnoringBatteryOptimizations(context.packageName)} " +
            "screenOffMs=${Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, -1)} " +
            "elapsedMs=${SystemClock.elapsedRealtime()} uptimeMs=${SystemClock.uptimeMillis()}"
    }.getOrElse { "deviceStateUnavailable=${it.javaClass.simpleName}" }

    @Synchronized fun install(app: Application) {
        if (installed) return
        installed = true
        fun event(name: String) = AppLogger.download { "device event=$name ${snapshot(app)}" }
        val handler = Handler(Looper.getMainLooper())
        var started = 0
        val background = Runnable { if (started == 0) { foreground = false; event("app_background") } }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                handler.removeCallbacks(background)
                started++
                if (!foreground) { foreground = true; event("app_foreground") }
            }
            override fun onActivityStopped(activity: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) handler.postDelayed(background, 500)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                event("${intent.action} screenOffReason=unknown")
            }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        event("process_start")
    }
}
