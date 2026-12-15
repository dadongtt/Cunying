package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.ContentType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object ResourceProbePolicy {
    private val nonMediaExtensions = setOf("js", "css", "png", "jpg", "jpeg", "gif", "svg", "webp",
        "avif", "ico", "woff", "woff2", "ttf", "otf", "map", "ts", "m4s", "key", "vtt", "srt")
    private val nonMediaAcceptTypes = listOf("text/html", "javascript", "text/css", "image/", "font/", "application/json")

    fun knownType(url: String): ContentType =
        typeForExtension(url.toHttpUrlOrNull()?.encodedPath?.substringAfterLast('.')?.lowercase())

    private fun typeForExtension(extension: String?): ContentType = when (extension) {
        "m3u8" -> ContentType.M3U8
        "mpd" -> ContentType.MPD
        "mp4", "webm", "mkv", "mov", "flv", "m4v" -> ContentType.VIDEO
        "mp3", "m4a", "aac", "ogg", "wav", "flac" -> ContentType.AUDIO
        else -> ContentType.OTHER
    }

    fun shouldProbe(url: String, method: String, mainFrame: Boolean, accept: String): Boolean {
        if (!method.equals("GET", true)) return false
        val parsedUrl = url.toHttpUrlOrNull() ?: return false
        val extension = parsedUrl.encodedPath.substringAfterLast('.').lowercase()
        if (typeForExtension(extension) != ContentType.OTHER) return true
        if (mainFrame || extension in nonMediaExtensions) return false
        val type = accept.lowercase()
        return nonMediaAcceptTypes.none { it in type }
    }
}
