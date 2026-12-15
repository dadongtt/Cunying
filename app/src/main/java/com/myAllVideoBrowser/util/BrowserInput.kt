package com.myAllVideoBrowser.util

import java.net.URI
import java.net.URLEncoder

enum class BrowserSearchEngine(val label: String, private val endpoint: String) {
    BAIDU("百度", "https://www.baidu.com/s?wd="),
    YANDEX("Yandex", "https://yandex.com/search/?text="),
    GOOGLE("谷歌", "https://www.google.com/search?q="),
    BING("必应", "https://www.bing.com/search?q="),
    SOGOU("搜狗", "https://www.sogou.com/web?query=");
    fun search(text: String) = endpoint + URLEncoder.encode(text, "UTF-8")
    companion object { fun from(value: String?) = entries.firstOrNull { it.name == value } ?: BAIDU }
}

object BrowserInput {
    fun resolve(input: String, engine: BrowserSearchEngine): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("https://", true) || text.startsWith("http://", true))
            return (text.substringBefore(':').lowercase(java.util.Locale.ROOT) + text.substring(text.indexOf(':'))).replace(" ", "%20")
        if (text.none(Char::isWhitespace)) {
            val url = runCatching { URI("https://$text") }.getOrNull()
            val authority = url?.rawAuthority.orEmpty()
            val host = url?.host ?: runCatching { java.net.IDN.toASCII(authority.substringBefore(':')) }.getOrNull()
            val port = authority.substringAfter(':', "")
            val validPort = url?.host != null || port.isEmpty() || port.toIntOrNull()?.let { it in 1..65535 } == true
            if (host != null && validPort && (host == "localhost" || host.contains('.') || host.startsWith('[')) && !authority.contains('@')) {
                val encodedAuthority = if (url?.host != null) authority else host + port.takeIf { it.isNotEmpty() }?.let { ":$it" }.orEmpty()
                return "https://" + encodedAuthority + text.removePrefix(authority)
            }
        }
        return engine.search(text)
    }
}
