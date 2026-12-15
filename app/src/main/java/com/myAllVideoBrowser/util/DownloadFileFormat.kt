package com.myAllVideoBrowser.util

import java.util.Locale

/** Uses saved metadata only; binding a list row never opens or scans the media file. */
object DownloadFileFormat {
    private val extensionPattern = Regex("[a-zA-Z0-9]{1,10}")
    fun label(name: String, mime: String): String {
        val ext = name.substringAfterLast('.', "")
        if (ext.matches(extensionPattern)) return ext.uppercase(Locale.ROOT)
        return when (mime.substringBefore(';').lowercase(Locale.ROOT)) {
            "video/mp4", "application/mp4" -> "MP4"
            "video/x-matroska", "audio/x-matroska" -> "MKV"
            "video/mp2t" -> "TS"
            "video/quicktime" -> "MOV"
            "image/jpeg" -> "JPG"
            "image/png" -> "PNG"
            "image/webp" -> "WEBP"
            "image/gif" -> "GIF"
            "audio/mpeg" -> "MP3"
            "audio/mp4" -> "M4A"
            "audio/aac" -> "AAC"
            "application/pdf" -> "PDF"
            "application/zip" -> "ZIP"
            "application/vnd.android.package-archive" -> "APK"
            else -> "未知"
        }
    }
}
