package com.myAllVideoBrowser.util

import com.google.gson.Gson
import androidx.core.content.edit

object DownloadOrigins {
    private fun prefs() = ContextUtils.getApplicationContext().getSharedPreferences("download_origins", 0)
    fun get(id: String): DownloadOrigin? = runCatching {
        Gson().fromJson(prefs().getString(id, null), DownloadOrigin::class.java)
    }.getOrNull()
    fun save(id: String, origin: DownloadOrigin) { prefs().edit { putString(id, Gson().toJson(origin)) } }
    fun remove(id: String) { prefs().edit { remove(id) } }
}
