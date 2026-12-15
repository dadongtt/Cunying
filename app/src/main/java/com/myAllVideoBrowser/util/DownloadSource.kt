package com.myAllVideoBrowser.util

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object DownloadSource {
    fun useNativeHls(info: com.myAllVideoBrowser.data.local.room.entity.VideoInfo): Boolean {
        val format = info.formats.allFormats().singleOrNull() ?: return false
        return !info.isLive && !info.isRegularDownload && format.isM3u8 &&
            !format.formatId.orEmpty().startsWith("hls-")
    }

    fun isManifest(url: String?): Boolean {
        val path = url?.toHttpUrlOrNull()?.encodedPath?.lowercase() ?: return false
        return path.endsWith(".m3u8") || path.endsWith(".mpd")
    }

    fun resolve(mediaUrl: String?, originalUrl: String?, formatUrl: String? = null, manifestUrl: String? = null): String? {
        val candidates = listOf(manifestUrl, formatUrl, mediaUrl).filter { it?.toHttpUrlOrNull() != null }
        // Direct manifests must not be replaced by an article URL. Platform extractors
        // (e.g. separate YouTube tracks) still require their original webpage.
        return candidates.firstOrNull { isManifest(it) }
            ?: originalUrl?.takeIf { it.toHttpUrlOrNull() != null }
            ?: candidates.firstOrNull()
    }
}
