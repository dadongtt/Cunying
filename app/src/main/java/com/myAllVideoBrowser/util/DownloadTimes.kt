package com.myAllVideoBrowser.util

import androidx.core.content.edit
import com.google.gson.Gson

/** Written once when a user creates a task, not when a worker or retry starts. */
object DownloadTimes {
    data class Stamp(val time: Long = 0, val order: Int = 0)
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Stamp>()
    private fun prefs() = ContextUtils.getApplicationContext().getSharedPreferences("download_start_times", 0)
    fun get(id: String): Stamp = cache.getOrPut(id) { runCatching {
        Gson().fromJson(prefs().getString(id, null), Stamp::class.java)
    }.getOrNull() ?: Stamp() }
    @Synchronized fun record(id: String, time: Long, order: Int) {
        if (get(id).time > 0) return
        val stamp = Stamp(time, order)
        cache[id] = stamp
        prefs().edit { putString(id, Gson().toJson(stamp)) }
    }
    fun remove(id: String) { cache.remove(id); prefs().edit { remove(id) } }
}
