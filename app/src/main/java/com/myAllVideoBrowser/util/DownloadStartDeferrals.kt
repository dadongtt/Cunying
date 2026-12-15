package com.myAllVideoBrowser.util

import android.content.Context
import androidx.core.content.edit

/** Only service-start restrictions are deferred; ordinary download errors retain their meaning. */
object DownloadStartDeferrals {
    private fun prefs(context: Context) = context.getSharedPreferences("deferred_download_starts", Context.MODE_PRIVATE)
    fun contains(context: Context, id: String) = prefs(context).getBoolean(id, false)
    fun remember(context: Context, id: String) { prefs(context).edit { putBoolean(id, true) } }
    fun clear(context: Context, id: String) { prefs(context).edit { remove(id) } }
    fun restricted(error: Throwable): Boolean = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }
        .take(12).any { it.javaClass.simpleName == "ForegroundServiceStartNotAllowedException" }
}

class DeferredDownloadStart(cause: Throwable) : Exception("等待系统允许后台下载，保留进度后自动接续", cause)
