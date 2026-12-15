package com.myAllVideoBrowser.util

import java.net.URI

object ImageUrls {
    fun resolve(raw: String, page: String): String {
        val value = raw.trim().replace("&amp;", "&")
        if (value.startsWith("data:", true) || value.startsWith("blob:", true)) return value
        return runCatching { URI(page).resolve(value.replace(" ", "%20")).toString() }.getOrDefault(value)
    }
}
