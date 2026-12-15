package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class DownloadOrigin(val page: String = "", val index: Int = -1, val count: Int = 0,
    val aliases: List<String> = emptyList())

object DownloadRecovery {
    fun retryableHlsError(error: java.io.IOException): Boolean {
        if (error is com.myAllVideoBrowser.util.downloaders.super_x_downloader.PermanentSegmentException) return false
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        return causes.any { it is java.net.SocketException || it is java.net.SocketTimeoutException ||
            it is java.net.UnknownHostException || it is java.io.EOFException ||
            hlsRetry(it.message.orEmpty()) == HlsRetry.RECONNECT ||
            it.message.orEmpty().contains("Incomplete segment", true) ||
            Regex("""\bHTTP\s+(?:408|425|429|500|502|503|504)\b""").containsMatchIn(it.message.orEmpty()) }
    }

    enum class HlsRetry { NORMAL, RECONNECT, REFRESH_SOURCE }

    fun hlsRetry(error: String): HlsRetry {
        if (Regex("""\bHTTP\s+(?:401|403|404|410)\b""", RegexOption.IGNORE_CASE).containsMatchIn(error))
            return HlsRetry.REFRESH_SOURCE
        val message = error.lowercase(java.util.Locale.ROOT)
        return if (listOf("connection reset", "connection aborted", "timed out", "timeout",
                "unexpected end of stream", "broken pipe", "failed to connect", "connection refused")
                .any(message::contains)) HlsRetry.RECONNECT else HlsRetry.NORMAL
    }
    fun nextHlsRecovery(error: String, refreshUsed: Boolean): HlsRetry {
        if (refreshUsed) return HlsRetry.NORMAL
        // Transport recovery belongs to the worker, independent of the browser UI lifecycle.
        return if (hlsRetry(error) == HlsRetry.REFRESH_SOURCE) HlsRetry.REFRESH_SOURCE else HlsRetry.NORMAL
    }

    fun page(url: String) = url.substringBefore('#').trimEnd('/')

    fun sameRefreshPage(original: String, loaded: String): Boolean {
        val first = original.toHttpUrlOrNull() ?: return false
        val second = loaded.toHttpUrlOrNull() ?: return false
        return first.scheme == second.scheme && first.host == second.host && first.port == second.port &&
            first.encodedPath.trimEnd('/') == second.encodedPath.trimEnd('/') &&
            first.encodedQuery == second.encodedQuery
    }
    fun resources(info: VideoInfo): Set<String> = (info.downloadUrls.map { it.url.toString() } +
        info.formats.allFormats().flatMap { listOfNotNull(it.url, it.manifestUrl, it.videoOnlyUrl, it.audioOnlyUrl) })
        .filter { ResourceProbePolicy.knownType(it) != com.myAllVideoBrowser.ui.main.home.browser.ContentType.OTHER }
        .mapNotNull(PageMediaCatalog::canonical).toSet()

    fun matches(old: VideoInfo, fresh: VideoInfo, before: DownloadOrigin?, after: DownloadOrigin?): Boolean {
        if (old.isAudioOnlyExtract != fresh.isAudioOnlyExtract) return false
        val a = resources(old) + before?.aliases.orEmpty().mapNotNull(PageMediaCatalog::canonical)
        val b = resources(fresh) + after?.aliases.orEmpty().mapNotNull(PageMediaCatalog::canonical)
        if (a.intersect(b).isNotEmpty()) return true
        val oldPage = before?.page?.ifBlank { null } ?: SourcePages.page(old)
        val newPage = after?.page?.ifBlank { null } ?: SourcePages.page(fresh)
        if (!sameRefreshPage(oldPage, newPage)) return false
        if (before != null && after != null && before.index >= 0 && before.count == after.count)
            return before.index == after.index
        // A single DOM player is unambiguous; never infer identity from an article title alone.
        return after?.count == 1 && after.index == 0
    }

    fun canKeepSegments(old: VideoInfo, fresh: VideoInfo): Boolean =
        resources(old).intersect(resources(fresh)).isNotEmpty() &&
            old.formats.allFormats().firstOrNull()?.formatId == fresh.formats.allFormats().firstOrNull()?.formatId
}
