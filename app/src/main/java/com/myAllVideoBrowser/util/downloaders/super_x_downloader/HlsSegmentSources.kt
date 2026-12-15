package com.myAllVideoBrowser.util.downloaders.super_x_downloader

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Manifest signatures and proven fallback origins have separate lifetimes. */
internal class HlsSegmentSources(initial: Map<String, String>) {
    private val primary = initial.toMutableMap()
    private val verified = mutableMapOf<String, MutableList<HttpUrl>>()
    private val selected = mutableMapOf<String, HttpUrl>()
    private val failed = mutableSetOf<String>()

    private fun scope(key: String, url: HttpUrl) = key.substringBefore(':') + ":" + url.encodedPath.substringBeforeLast('/')
    private fun origin(url: HttpUrl) = "${url.scheme}://${url.host}:${url.port}"
    private fun options(key: String, base: HttpUrl): List<HttpUrl> =
        (listOf(base) + verified[scope(key, base)].orEmpty()).filter { !base.isHttps || it.isHttps }
            .distinctBy(::origin)
    private fun addressLocked(key: String): String? {
        val text = primary[key] ?: return null
        val base = text.toHttpUrlOrNull() ?: return text
        val choice = selected[key]?.takeIf { candidate -> options(key, base).any { origin(it) == origin(candidate) } }
            ?: return text
        return base.newBuilder().scheme(choice.scheme).host(choice.host).port(choice.port).build().toString()
    }

    @Synchronized fun primary(key: String, fallback: String): String = primary[key] ?: fallback
    @Synchronized fun address(key: String, fallback: String): String = addressLocked(key) ?: fallback
    @Synchronized fun refresh(urls: Map<String, String>) { primary.putAll(urls) }

    /** Called only after a completed non-intro segment matches byte for byte. */
    @Synchronized fun verified(prefix: String, sampleUrl: String, candidateUrl: String): Int {
        val sample = sampleUrl.toHttpUrlOrNull() ?: return 0
        val candidate = candidateUrl.toHttpUrlOrNull() ?: return 0
        if (sample.isHttps && !candidate.isHttps || sample.encodedPath != candidate.encodedPath) return 0
        val pool = verified.getOrPut(scope(prefix, sample)) { mutableListOf() }
        if (pool.none { origin(it) == origin(candidate) }) pool.add(candidate)
        var changed = 0
        for (key in failed) {
            val base = primary[key]?.toHttpUrlOrNull() ?: continue
            if (scope(key, base) != scope(prefix, sample) || selected.containsKey(key)) continue
            val next = options(key, base).firstOrNull { origin(it) != origin(base) } ?: continue
            selected[key] = next
            changed++
        }
        return changed
    }

    /** A later failed segment also sees all origins already proven for its track/directory. */
    @Synchronized fun failed(key: String, attempted: String): Boolean {
        val base = primary[key]?.toHttpUrlOrNull() ?: return false
        failed.add(key)
        if (addressLocked(key) != attempted) return false // A newer signature/source already won.
        val choices = options(key, base)
        if (choices.size <= 1) return false
        val from = attempted.toHttpUrlOrNull() ?: return false
        val current = choices.indexOfFirst { origin(it) == origin(from) }.coerceAtLeast(0)
        val next = choices[(current + 1) % choices.size]
        if (origin(next) == origin(base)) selected.remove(key) else selected[key] = next
        return addressLocked(key) != attempted
    }

    @Synchronized fun completed(key: String) { failed.remove(key); selected.remove(key) }
}
