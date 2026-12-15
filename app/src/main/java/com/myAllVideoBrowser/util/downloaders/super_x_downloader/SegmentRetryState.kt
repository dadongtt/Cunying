package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Keep each segment's retry budget and request decision across attempts. */
class SegmentRetryState(
    private val maxFailuresWithoutProgress: Int = 6,
    private val stallMillis: Long = 45_000,
) {
    private class Entry {
        var failures = 0
        var stalledRequestMillis = 0L
        var validBytes = 0L
        var fullNext = false
    }
    private val entries = ConcurrentHashMap<String, Entry>()
    private fun entry(key: String) = entries.computeIfAbsent(key) { Entry() }

    fun takeFullRequest(key: String): Boolean = entry(key).let { synchronized(it) {
        val full = it.fullNext
        it.fullNext = false
        full
    } }
    fun requestFullNext(key: String) { entry(key).let { synchronized(it) { it.fullNext = true } } }
    fun progressed(key: String, validatedBytes: Long): Boolean = entry(key).let { synchronized(it) {
        if (validatedBytes <= it.validBytes) return false
        it.validBytes = validatedBytes
        it.failures = 0
        it.stalledRequestMillis = 0
        true
    } }
    fun failed(key: String, requestMillis: Long = 0): Boolean = entry(key).let { synchronized(it) {
        it.stalledRequestMillis += requestMillis
        ++it.failures >= maxFailuresWithoutProgress || it.stalledRequestMillis >= stallMillis
    } }

    fun completed(key: String) { entries.remove(key) }

    fun restartExhausted(key: String) { entry(key).let { synchronized(it) {
        it.failures = 0
        it.stalledRequestMillis = 0
    } } }
}

class SegmentRecoveryExhaustedException(cause: IOException) :
    IOException("分段连续重试失败，已保留完成分段：${cause.message}", cause)
