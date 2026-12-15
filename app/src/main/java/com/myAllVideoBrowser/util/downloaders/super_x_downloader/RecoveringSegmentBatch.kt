package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue

/** Retry each failed segment independently while sharing the task's transfer slots. */
class RecoveringSegmentBatch(
    private val recoveryRounds: Int = 3,
    private val recoveryParallelism: Int = 1,
    private val shouldRetry: (IOException) -> Boolean = {
        it !is PermanentSegmentException && it !is SegmentRecoveryExhaustedException
    },
    private val coolDown: suspend () -> Unit = { delay(5000) },
) {
    suspend fun <T> download(items: List<T>, parallelism: Int,
        onRecovery: suspend (T, IOException) -> Unit = { _, _ -> },
        transfer: suspend (item: T, recovering: Boolean) -> Unit) = withContext(Dispatchers.IO) {
        val failures = ConcurrentLinkedQueue<IOException>()
        val slots = Semaphore(parallelism.coerceAtLeast(1))
        val recoverySlots = Semaphore(recoveryParallelism.coerceAtLeast(1))
        coroutineScope {
            items.forEach { item ->
                launch {
                    var round = 0
                    try {
                        while (true) {
                            val error = try {
                                if (round == 0) {
                                    slots.withPermit { transfer(item, false) }
                                } else {
                                    recoverySlots.withPermit {
                                        slots.withPermit {
                                            if (failures.isNotEmpty()) return@launch
                                            transfer(item, true)
                                        }
                                    }
                                }
                                return@launch
                            } catch (error: IOException) {
                                error
                            }
                            if (round == recoveryRounds || !shouldRetry(error)) {
                                failures.add(error)
                                return@launch
                            }
                            if (failures.isNotEmpty()) return@launch
                            round++
                            onRecovery(item, error)
                            coolDown()
                        }
                    } catch (error: CancellationException) {
                        this@coroutineScope.cancel(error)
                        throw error
                    }
                }
            }
        }
        failures.poll()?.let { failure ->
            failures.forEach { if (it !== failure) failure.addSuppressed(it) }
            throw failure
        }
    }
}
