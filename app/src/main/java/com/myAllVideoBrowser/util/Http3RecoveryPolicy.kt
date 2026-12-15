package com.myAllVideoBrowser.util

import java.net.URI
import java.util.Locale

/** Process-local budget: no persisted hosts, background queue or periodic checks. */
class Http3RecoveryPolicy(
    private val now: () -> Long,
    private val cooldownMs: Long = 5 * 60_000L,
    private val capacity: Int = 32,
) {
    private val attempts = LinkedHashMap<String, Long>(capacity, 0.75f, true)
    private var active: String? = null

    @Synchronized
    fun claim(url: String, method: String, mainFrame: Boolean, description: String): String? {
        if (!mainFrame || !method.equals("GET", true) ||
            !description.contains("ERR_CONNECTION_RESET", true) || active != null) return null
        val origin = origin(url) ?: return null
        val time = now()
        if (attempts[origin]?.let { time - it < cooldownMs } == true) return null
        attempts[origin] = time
        while (attempts.size > capacity) attempts.remove(attempts.keys.first())
        active = origin
        return origin
    }

    @Synchronized
    fun release(origin: String) { if (active == origin) active = null }

    companion object {
        fun origin(value: String): String? = runCatching {
            val uri = URI(value)
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null ||
                uri.port !in setOf(-1, 443) || !host.contains('.') || host.endsWith('.') ||
                !host.any { it in 'a'..'z' } || ':' in host || host.length > 253 ||
                host.split('.').any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') } ||
                host.any { it !in 'a'..'z' && it !in '0'..'9' && it != '.' && it != '-' } ||
                listOf(".local", ".localhost", ".lan", ".internal", ".invalid", ".test").any(host::endsWith)) return null
            "https://$host"
        }.getOrNull()
    }
}
