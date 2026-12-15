package com.myAllVideoBrowser.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/** A bounded CPU lease for an active foreground transfer/merge; never lights the display. */
internal class DownloadWakeLock private constructor(private val lock: PowerManager.WakeLock, private val task: String) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private val renew = object : Runnable {
        override fun run() { synchronized(this@DownloadWakeLock) {
            if (closed) return
            runCatching { lock.acquire(10 * 60_000L) }
                .onFailure { AppLogger.download("task=$task cpuLease=failed reason=${it.javaClass.simpleName}") }
            handler.postDelayed(this, 5 * 60_000L)
        } }
    }
    init { lock.setReferenceCounted(false); renew.run(); AppLogger.download("task=$task cpuLease=active") }
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacks(renew)
        runCatching { if (lock.isHeld) lock.release() }
        AppLogger.download("task=$task cpuLease=released")
    }
    companion object {
        fun acquire(context: Context, task: String): DownloadWakeLock? = runCatching {
            val power = context.getSystemService(PowerManager::class.java) ?: return null
            DownloadWakeLock(power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Cunying:Download:$task"), task)
        }.onFailure { AppLogger.download("task=$task cpuLease=unavailable reason=${it.javaClass.simpleName}") }.getOrNull()
    }
}
