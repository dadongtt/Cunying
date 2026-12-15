package com.myAllVideoBrowser.util

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Player-declared alternatives are one video; titles and similar durations are not identities. */
data class PageMediaCatalog(
    val groups: List<Group> = emptyList(),
    val advertisements: List<String> = emptyList(),
    val pageTitle: String? = null,
) {
    data class Group(val urls: List<String> = emptyList(), val preferredUrl: String = "")

    private fun urls(info: VideoInfo): Set<String> = (
        info.downloadUrls.map { it.url.toString() } + info.formats.allFormats().flatMap {
            listOfNotNull(it.url, it.manifestUrl, it.videoOnlyUrl, it.audioOnlyUrl)
        }
    ).mapNotNull(::canonical).toSet()

    private val aliases by lazy { groups.map { group -> group.urls.mapNotNull(::canonical).toSet() } }
    private val adUrls by lazy { advertisements.mapNotNull(::canonical).toSet() }

    fun groupIndex(info: VideoInfo): Int {
        val resources = urls(info)
        return aliases.indexOfFirst { group -> group.any { it in resources } }
    }

    fun isAdvertisement(info: VideoInfo): Boolean = groupIndex(info) < 0 && urls(info).any { it in adUrls }

    fun sameVideo(first: VideoInfo, second: VideoInfo): Boolean {
        val firstGroup = groupIndex(first)
        val secondGroup = groupIndex(second)
        if (firstGroup >= 0 && secondGroup >= 0) return firstGroup == secondGroup
        return urls(first).intersect(urls(second)).isNotEmpty()
    }

    private fun rank(info: VideoInfo): Int {
        val group = groupIndex(info)
        val isPreferred = group >= 0 && canonical(groups[group].preferredUrl) in urls(info)
        return (if (isPreferred) 1000 else 0) + (if (info.isDetectedBySuperX) 100 else 0) +
            (if (info.isMaster) 20 else 0)
    }

    fun select(videos: List<VideoInfo>): List<VideoInfo> {
        val result = mutableListOf<VideoInfo>()
        for (video in videos) {
            if (isAdvertisement(video)) continue
            val matching = result.indices.filter { sameVideo(result[it], video) }
            if (matching.isEmpty()) result.add(video)
            else {
                val winner = (matching.map { result[it] } + video).maxBy { rank(it) }
                matching.asReversed().forEach { result.removeAt(it) }
                result.add(matching.first(), winner)
            }
        }
        return result.sortedBy { groupIndex(it).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
    }

    companion object {
        fun canonical(raw: String?): String? {
            val parsed = raw?.toHttpUrlOrNull() ?: return null
            return parsed.newBuilder().fragment(null).apply {
                // These parameters renew access to the same media path. Keep selectors such as id/quality/time.
                parsed.queryParameterNames.filter {
                    it.equals("auth_key", true) || it.equals("expires", true) || it.equals("signature", true)
                }.forEach { removeAllQueryParameters(it) }
            }.build().toString()
        }

        fun fromJavascript(result: String): PageMediaCatalog = runCatching {
            val value = JsonParser.parseString(result)
            val json = if (value.isJsonPrimitive && value.asJsonPrimitive.isString) value.asString else result
            Gson().fromJson(json, PageMediaCatalog::class.java) ?: PageMediaCatalog()
        }.getOrDefault(PageMediaCatalog())

        val JAVASCRIPT = """
            (function() {
                var groups = [], advertisements = [], configured = new Set();
                function resolve(value) {
                    if (typeof value!=='string' || !value.trim()) return null;
                    try { var u = new URL(value, location.href); return (u.protocol==='https:'||u.protocol==='http:') ? u.href : null; }
                    catch (_) { return null; }
                }
                function addGroup(values, preferred) {
                    var urls = values.slice(0,32).map(resolve).filter(Boolean).filter(function(v,i,a){return a.indexOf(v)===i;});
                    if (urls.length && groups.length < 200) groups.push({urls:urls, preferredUrl:resolve(preferred)||urls[0]});
                }
                document.querySelectorAll('[data-config]').forEach(function(el) {
                    try {
                        var c=JSON.parse(el.getAttribute('data-config')), values=[];
                        ['video','video_h264','video_h265'].forEach(function(k) {
                            var v=c[k]; if (!v) return;
                            if (v.url) values.push(v.url);
                            (v.quality||[]).forEach(function(q){if(q.url) values.push(q.url);});
                        });
                        if (values.length) { addGroup(values,c.video&&c.video.url); configured.add(el); }
                        if (typeof c.video_ads_url==='string' && c.video_ads_url) {
                            var ad=resolve(c.video_ads_url); if(ad) advertisements.push(ad);
                        }
                    } catch (_) {}
                });
                document.querySelectorAll('video').forEach(function(v) {
                    if (configured.has(v.closest('[data-config]'))) return;
                    var values=[v.currentSrc,v.src];
                    v.querySelectorAll('source[src]').forEach(function(s){values.push(s.src);});
                    addGroup(values.filter(Boolean),v.currentSrc||v.src);
                });
                var pageTitle = document.title.trim();
                if (!pageTitle) {
                    var metaTitle = document.querySelector('meta[property="og:title"]');
                    if (metaTitle) pageTitle = metaTitle.content.trim();
                }
                return JSON.stringify({groups:groups, advertisements:advertisements, pageTitle:pageTitle});
            })()
        """.trimIndent()
    }
}
