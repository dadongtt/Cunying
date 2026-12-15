package com.myAllVideoBrowser.util

import android.webkit.CookieManager
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList

object CurrentDownloadHeaders {
    fun refresh(info: VideoInfo): VideoInfo = info.copy(formats = VideFormatEntityList(
        info.formats.allFormats().map { format ->
            val headers = format.httpHeaders.orEmpty().filterKeys { !it.equals("Cookie", true) }.toMutableMap()
            val captured = info.downloadUrls.firstOrNull { PageMediaCatalog.canonical(it.url.toString()) ==
                PageMediaCatalog.canonical(format.url.orEmpty()) }?.header("Referer")
            headers.keys.filter { it.equals("Referer", true) }.toList().forEach(headers::remove)
            (captured ?: info.originalUrl).takeIf { it.startsWith("http") }?.let { headers["Referer"] = it }
            val cookies = runCatching { CookieManager.getInstance().getCookie(format.url.orEmpty()) }.getOrNull()
            if (!cookies.isNullOrBlank()) headers["Cookie"] = cookies
            format.copy(httpHeaders = headers)
        }))
}
