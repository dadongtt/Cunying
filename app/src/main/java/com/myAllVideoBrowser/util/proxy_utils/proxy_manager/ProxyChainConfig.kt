package com.myAllVideoBrowser.util.proxy_utils.proxy_manager

import com.google.gson.Gson
import java.net.URI

/** Pure configuration builder, shared by runtime and native-schema verification. Never logs credentials. */
internal object ProxyChainConfig {
    fun build(port: Int, user: String, password: String, hops: List<ProxyHop>, dnsUrl: String?): String {
        val dns = dnsUrl?.let {
            val uri = runCatching { URI(it.trim()) }.getOrElse { throw IllegalArgumentException("Invalid secure DNS endpoint") }
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.fragment == null) { "Secure DNS requires a valid HTTPS endpoint" }
            // Avoid recursive resolution of the DoH endpoint through the same DNS-enabled direct outbound.
            // Local bootstrap uses the system route only for the DNS endpoint; target lookup uses Xray DNS.
            if (hops.isEmpty()) "https+local:" + it.trim().substringAfter(':')
            else it.trim()
        }
        val outbounds = hops.mapIndexed { index, hop ->
            val server = linkedMapOf<String, Any>("address" to hop.address, "port" to hop.port)
            if (hop.username != null && hop.password != null)
                server["users"] = listOf(mapOf("user" to hop.username, "pass" to hop.password))
            mapOf<String, Any>("tag" to "hop_$index", "protocol" to
                (if (hop.type.equals("socks5", true) || hop.type.equals("socks4", true)) "socks" else hop.type),
                "settings" to mapOf("servers" to listOf(server)))
        }.toMutableList()
        val direct = linkedMapOf<String, Any>("tag" to "direct", "protocol" to "freedom", "settings" to emptyMap<String, Any>())
        if (dns != null) direct["streamSettings"] = mapOf("sockopt" to mapOf("domainStrategy" to "UseIP"))
        outbounds.add(direct)
        val config = linkedMapOf<String, Any>(
            "log" to mapOf("loglevel" to "none"),
            "inbounds" to listOf(mapOf("tag" to "local_in", "port" to port, "listen" to "127.0.0.1",
                "protocol" to "http", "settings" to mapOf("accounts" to listOf(mapOf("user" to user, "pass" to password)), "allowTransparent" to false))),
            "outbounds" to outbounds,
            "routing" to mapOf("rules" to listOf(mapOf("type" to "field", "inboundTag" to listOf("local_in"),
                "outboundTag" to if (hops.isEmpty()) "direct" else "hop_${hops.lastIndex}")))
        )
        if (dns != null) config["dns"] = mapOf("servers" to listOf(mapOf("address" to dns)))
        return Gson().toJson(config)
    }
}
