package com.myAllVideoBrowser.util

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** Prevent a cancelled worker's late progress callback from recreating a removed row. */
object RemovedDownloads {
    private val ids = ConcurrentHashMap.newKeySet<String>()
    private val order = ConcurrentLinkedQueue<String>()
    private val pendingCleanup = ConcurrentHashMap.newKeySet<String>()
    fun markPending(id: String) { mark(id); pendingCleanup.add(id) }
    fun finishCleanup(id: String) { pendingCleanup.remove(id) }
    fun isCleanupPending(id: String) = id in pendingCleanup
    fun mark(id: String) {
        if (ids.add(id)) order.add(id)
        while (ids.size > 4096) order.poll()?.let { ids.remove(it) }
    }
    fun unmark(id: String) {
        order.remove(id)
        ids.remove(id)
        pendingCleanup.remove(id)
    }
    fun contains(id: String) = id in ids
}
