package com.myAllVideoBrowser.util

/** Keep representative successful segments; failures are always logged by the caller. */
internal object SegmentDiagnosticPolicy {
    const val QUEUE_SAMPLE_THRESHOLD_MS = 1000L

    fun detailed(identifier: Any, recovering: Boolean, attempt: Int, cycle: Int): Boolean {
        if (recovering || attempt > 1 || cycle > 1) return true
        val index = identifier.toString().toLongOrNull() ?: return true
        return index < 3 || index % 50L == 0L
    }

    fun completion(sampled: Boolean, requestMs: Long, networkWaitMs: Long) =
        sampled || requestMs >= 5000 || networkWaitMs >= 1000
}
