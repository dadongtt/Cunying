package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.myAllVideoBrowser.util.downloaders.DownloadTuning
import com.myAllVideoBrowser.util.downloaders.DownloadTuning.Parameter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Bound combined traffic; recovery has its own allowance without slowing healthy requests. */
class SegmentNetworkGate(private val tuning: () -> DownloadTuning.Snapshot = { DownloadTuning.Snapshot() }) {
    private val lock = Any()
    private val changes = MutableStateFlow(0L)
    private var active = 0
    private val recoveringByHost = mutableMapOf<String, Int>()

    suspend fun <T> transfer(host: String, recovering: Boolean = false, action: suspend () -> T): T {
        while (true) {
            val seen = synchronized(lock) {
                val limits = tuning()
                val hostActive = recoveringByHost[host] ?: 0
                if (active < limits[Parameter.GLOBAL] && (!recovering || hostActive < limits[Parameter.HOST])) {
                    active++
                    if (recovering) recoveringByHost[host] = hostActive + 1
                    null
                } else changes.value
            }
            if (seen == null) break
            changes.first { it != seen }
        }
        try {
            return action()
        } finally {
            synchronized(lock) {
                active--
                if (recovering) {
                    val left = recoveringByHost.getValue(host) - 1
                    if (left == 0) recoveringByHost.remove(host) else recoveringByHost[host] = left
                }
                limitsChanged()
            }
        }
    }

    fun limitsChanged() { changes.update { it + 1 } }

    companion object {
        const val MAX_RECOVERY_PER_HOST = 4
        val shared = SegmentNetworkGate(DownloadTuning::current)
    }
}
