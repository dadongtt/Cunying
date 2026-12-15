package com.myAllVideoBrowser.util

import android.os.SystemClock

/** Monotonic download time includes screen-off suspend; nanoTime alone does not. */
object DownloadClock {
    fun nanos(): Long = runCatching { SystemClock.elapsedRealtimeNanos() }.getOrDefault(0L)
        .takeIf { it > 0 } ?: System.nanoTime() // Host-side JVM tests have no Android clock.
    fun millis(): Long = nanos() / 1_000_000L
}
