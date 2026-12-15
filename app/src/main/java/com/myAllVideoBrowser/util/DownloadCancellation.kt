package com.myAllVideoBrowser.util

import android.content.Context

/** A cancellation remains durable until files AND the task row have been removed. */
object DownloadCancellation {
    private fun prefs(context: Context) = context.getSharedPreferences("cancelled_download_cleanup", 0)
    fun pending(context: Context): Map<String, Boolean> = prefs(context).all.mapValues { it.value == true }
    fun contains(context: Context, id: String) = prefs(context).contains(id)
    fun begin(context: Context, id: String, removeFile: Boolean) {
        check(prefs(context).edit().putBoolean(id, removeFile).commit()) { "无法保存取消状态，请重试取消" }
        RemovedDownloads.markPending(id)
    }
    fun complete(context: Context, id: String) {
        check(prefs(context).edit().remove(id).commit()) { "取消清理状态未保存，将自动重试" }
        RemovedDownloads.finishCleanup(id)
    }
    fun restore(context: Context) { pending(context).keys.forEach(RemovedDownloads::markPending) }
    fun message(error: Throwable) = "已取消，待清理：${error.message ?: error.javaClass.simpleName}"
}
