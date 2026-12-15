package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

object DownloadIdentity {
    private fun urls(info: VideoInfo): List<String> = buildList {
        info.downloadUrls.forEach { add(it.url.toString()) }
        info.formats.allFormats().mapNotNullTo(this) { it.url }
        // A page can contain many videos: its article URL is not a media identity.
        if (isEmpty() || info.originalUrl.substringBefore('?').matches(
                Regex("(?i).*\\.(m3u8|mpd|mp4|webm|mkv|mov|flv|mp3|m4a|aac)$")
            )) {
            if (info.originalUrl.isNotBlank()) add(info.originalUrl)
        }
    }

    fun keys(info: VideoInfo): Set<String> = buildSet {
        for (url in urls(info).filter { it.isNotBlank() }.distinct()) {
            add(key(url, info.isAudioOnlyExtract))
            unsignedManifest(url)?.takeIf { it != url }?.let { add(key(it, info.isAudioOnlyExtract)) }
        }
    }

    internal fun manifestPaths(info: VideoInfo): Set<String> =
        urls(info).filter(DownloadSource::isManifest).mapTo(hashSetOf(), ::manifestPath)

    internal fun manifestPath(url: String): String = url.substringBefore('?').substringBefore('#')

    // Existing library entries can still contain only the hash of the original signed URL.
    internal fun matchesSavedManifest(url: String, savedKeys: Set<String>, currentKeys: Set<String>, audioOnly: Boolean): Boolean {
        val unsigned = unsignedManifest(url) ?: return false
        return key(unsigned, audioOnly) in currentKeys && key(url, audioOnly) in savedKeys
    }

    private fun unsignedManifest(url: String): String? =
        url.takeIf(DownloadSource::isManifest)?.let(PageMediaCatalog::canonical)

    private fun key(url: String, audioOnly: Boolean): String {
        val canonical = url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString()
            ?: url.substringBefore('#')
        return MessageDigest.getInstance("SHA-256").digest("$audioOnly:$canonical".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
