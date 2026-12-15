package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** A replacement worker waits until the canceled worker has closed its segment files. */
object SegmentTaskLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()
    suspend fun <T> withTask(directory: String, action: suspend () -> T): T =
        locks.computeIfAbsent(java.io.File(directory).canonicalPath) { Mutex() }.withLock { action() }
}
