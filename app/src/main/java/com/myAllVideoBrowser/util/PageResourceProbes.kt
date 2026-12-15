package com.myAllVideoBrowser.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Owns optional probes for a document or a bounded set of pending probes for a shared client. */
class PageResourceProbes(
    private val owner: CoroutineScope,
    private val slots: Semaphore = sharedSlots,
    private val maxPending: Int? = null,
) {
    companion object { private val sharedSlots = Semaphore(3) }

    @Volatile var generation = 0
        private set
    private var closed = false
    private var pageJob = SupervisorJob(owner.coroutineContext[Job])
    private val urls = mutableSetOf<String>()

    @Synchronized fun newPage() {
        generation++
        pageJob.cancel()
        urls.clear()
        if (!closed) pageJob = SupervisorJob(owner.coroutineContext[Job])
    }

    @Synchronized fun submit(url: String, expectedGeneration: Int, probe: suspend () -> Unit): Job? {
        if (closed || expectedGeneration != generation || !pageJob.isActive ||
            (maxPending != null && urls.size >= maxPending) || !urls.add(url)) return null
        val job = owner.launch(pageJob + Dispatchers.IO) { slots.withPermit { probe() } }
        if (maxPending != null) job.invokeOnCompletion {
            synchronized(this) { if (expectedGeneration == generation) urls.remove(url) }
        }
        return job
    }

    @Synchronized fun close() {
        closed = true
        generation++
        pageJob.cancel()
        urls.clear()
    }
}
