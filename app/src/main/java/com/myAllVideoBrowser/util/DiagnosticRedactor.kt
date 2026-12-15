package com.myAllVideoBrowser.util

import java.net.URI

object DiagnosticRedactor {
    private val webUrl = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val urlPassword = Regex("""^(https?://[^/@?#:]+:)[^/@?#]+@""", RegexOption.IGNORE_CASE)
    private val credentialParameter = Regex(
        """([?&#](?:password|passwd|cookie|authorization|proxy-authorization)=)[^&#]*""", RegexOption.IGNORE_CASE)

    fun resourceLabel(value: String): String {
        val path = runCatching { URI(value).path }.getOrNull().orEmpty()
        val kind = when {
            path.endsWith(".js", true) -> "script"
            path.endsWith(".css", true) -> "stylesheet"
            else -> "other"
        }
        val name = if (kind == "other") "hidden" else path.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
        return "resourceType=$kind resourceName=$name"
    }
    fun redact(value: String): String {
        val urls = mutableListOf<String>()
        var text = webUrl.replace(value) { match ->
            val withoutPassword = urlPassword.replace(match.value) { "${it.groupValues[1]}[已隐藏]@" }
            urls.add(credentialParameter.replace(withoutPassword) { "${it.groupValues[1]}[已隐藏]" })
            "__DIAGNOSTIC_URL_${urls.lastIndex}__"
        }
        text = Regex("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+").replace(text, "$1 [已隐藏]")
        text = Regex("(?im)\\b(cookie|set-cookie|authorization|proxy-authorization|password|passwd|secret|token|auth_key|signature|access_token|api_key)[\\\"']?\\s*[:=][^\\r\\n]*")
            .replace(text) { "${it.groupValues[1]}=[已隐藏]" }
        text = Regex("(?:file://|content://|/storage/|/sdcard/|/data/user/|/data/data/)[^\\s\\\"<>]+").replace(text, "[本地路径已隐藏]")
        urls.forEachIndexed { index, url -> text = text.replace("__DIAGNOSTIC_URL_${index}__", url) }
        return text.take(16000)
    }
}
