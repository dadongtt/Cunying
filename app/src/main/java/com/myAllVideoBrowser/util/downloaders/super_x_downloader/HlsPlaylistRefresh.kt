package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.MediaSegment
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser.UrlMediaSegment
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A CDN or signature can change. Track layout and resource identity must still agree. */
internal object HlsPlaylistRefresh {
    data class Auxiliary(val oldUrl: String, val newUrl: String, val key: Boolean)
    data class Track(val urls: List<String>, val auxiliary: Set<Auxiliary>)

    private val signatureFields = setOf("auth_key", "token", "signature", "sign", "expires", "expire")

    fun match(original: List<MediaSegment>, refreshed: List<MediaSegment>): Track? {
        if (original.size != refreshed.size) return null
        val auxiliary = linkedSetOf<Auxiliary>()
        for ((before, after) in original.zip(refreshed)) {
            if (before !is UrlMediaSegment || after !is UrlMediaSegment ||
                !sameResource(before.url, after.url) || before.duration != after.duration ||
                before.byteRange != after.byteRange || before.discontinuity != after.discontinuity) return null
            val firstInit = before.initializationSegment
            val nextInit = after.initializationSegment
            if ((firstInit == null) != (nextInit == null)) return null
            if (firstInit != null && nextInit != null) {
                if (firstInit.byteRange != nextInit.byteRange || !sameResource(firstInit.url, nextInit.url)) return null
                if (firstInit.url != nextInit.url) auxiliary += Auxiliary(firstInit.url, nextInit.url, false)
            }
            val firstKey = before.encryptionKey
            val nextKey = after.encryptionKey
            if ((firstKey == null) != (nextKey == null)) return null
            if (firstKey != null && nextKey != null) {
                if (firstKey.method != nextKey.method || firstKey.iv != nextKey.iv ||
                    !sameResource(firstKey.uri, nextKey.uri)) return null
                if (firstKey.uri != nextKey.uri) auxiliary += Auxiliary(firstKey.uri, nextKey.uri, true)
            }
        }
        return Track(refreshed.map { it.url }, auxiliary)
    }

    private fun sameResource(a: String, b: String): Boolean {
        val first = a.toHttpUrlOrNull() ?: return false
        val next = b.toHttpUrlOrNull() ?: return false
        if (first.encodedPath != next.encodedPath) return false
        fun meaningfulQuery(url: okhttp3.HttpUrl) = url.queryParameterNames
            .filterNot { it.lowercase() in signatureFields }
            .associateWith(url::queryParameterValues)
        return meaningfulQuery(first) == meaningfulQuery(next)
    }
}
