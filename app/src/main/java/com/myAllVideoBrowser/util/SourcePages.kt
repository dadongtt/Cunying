package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo

object SourcePages {
    fun page(info: VideoInfo): String {
        val original = info.originalUrl
        val formats = info.formats.allFormats()
        val isMediaAddress = formats.any { it.url == original } ||
            Regex("\\.(m3u8|mpd|mp4|webm|mkv|flv|mp3|m4a)$", RegexOption.IGNORE_CASE)
                .containsMatchIn(original.substringBefore('?').substringBefore('#'))
        if (isMediaAddress || original.isBlank()) {
            val referer = info.downloadUrls.firstNotNullOfOrNull { it.header("Referer") }
                ?: formats.firstNotNullOfOrNull { format ->
                    format.httpHeaders?.entries?.firstOrNull { it.key.equals("Referer", true) }?.value
                }
            if (referer?.startsWith("http") == true) return referer
        }
        return original
    }
}
