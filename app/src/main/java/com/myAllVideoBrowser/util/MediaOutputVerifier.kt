package com.myAllVideoBrowser.util

import com.antonkarpenko.ffmpegkit.FFprobeKit
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max

object MediaOutputVerifier {
    fun durationMatches(expectedMillis: Long, actualSeconds: Double): Boolean {
        if (expectedMillis <= 0) return actualSeconds > 0 && actualSeconds.isFinite()
        val expectedSeconds = expectedMillis / 1000.0
        return actualSeconds > 0 && actualSeconds.isFinite() &&
            abs(expectedSeconds - actualSeconds) <= max(3.0, expectedSeconds * .05)
    }

    fun verify(file: File, expectedMillis: Long) {
        if (!file.isFile || file.length() <= 0) throw IOException("下载文件为空")
        if (expectedMillis <= 0) return
        val duration = FFprobeKit.getMediaInformation(file.absolutePath).mediaInformation?.duration?.toDoubleOrNull() ?: 0.0
        if (!durationMatches(expectedMillis, duration)) {
            throw IOException("视频时长校验未通过：应为 ${expectedMillis / 1000} 秒，文件为 ${duration.toLong()} 秒；临时数据已保留，请重新下载。")
        }
    }
}
