package com.myAllVideoBrowser.util.downloaders.super_x_downloader

/** A whole-download average cannot predict the wait for an individual slow segment. */
object SegmentWaitStatus {
    fun message(remaining: Int, retrying: Int, idleMillis: Long): String = when {
        remaining <= 0 -> "分段下载完成，准备合并"
        retrying > 0 -> "剩余 $remaining 个分段，其中 $retrying 个正在自动重试；已完成分段保留"
        idleMillis >= 8000 -> "剩余 $remaining 个分段，正在等待服务器响应，失败后会自动重试"
        else -> "剩余 $remaining 个分段，正在下载"
    }
}
