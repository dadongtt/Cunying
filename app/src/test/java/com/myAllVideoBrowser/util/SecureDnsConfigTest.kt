package com.myAllVideoBrowser.util

import com.google.gson.JsonParser
import com.myAllVideoBrowser.ui.main.proxies.ProxiesViewModel.SecureDnsProvider
import com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyChainConfig
import com.myAllVideoBrowser.util.proxy_utils.proxy_manager.ProxyHop
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class SecureDnsConfigTest {
    @Test fun workerAndSettingsResolveMissingUnknownAndSavedProvidersTheSameWay() {
        assertEquals(SecureDnsProvider.ADGUARD, SecureDnsProvider.fromSaved(null))
        assertEquals(SecureDnsProvider.DEFAULT, SecureDnsProvider.fromSaved("unknown"))
        for (provider in SecureDnsProvider.entries) assertEquals(provider, SecureDnsProvider.fromSaved(provider.name))
    }
    @Test fun dnsOffKeepsOrdinarySystemResolutionAndNoExtraDnsConfiguration() {
        val json = JsonParser.parseString(ProxyChainConfig.build(8888, "user", "pass", emptyList(), null)).asJsonObject
        assertFalse(json.has("dns"))
        assertFalse(json["outbounds"].asJsonArray[0].asJsonObject.has("streamSettings"))
    }
    @Test fun secureDnsDrivesTargetResolutionAndBootstrapsTheEndpointOutsideThatResolver() {
        val config = ProxyChainConfig.build(8888, "local-test", "test-only", emptyList(), SecureDnsProvider.fromSaved(null).getCleanUrl())
        val json = JsonParser.parseString(config).asJsonObject
        assertEquals("UseIP", json["outbounds"].asJsonArray[0].asJsonObject["streamSettings"].asJsonObject["sockopt"].asJsonObject["domainStrategy"].asString)
        assertEquals("https+local://dns.adguard-dns.com/dns-query", json["dns"].asJsonObject["servers"].asJsonArray[0].asJsonObject["address"].asString)
        // Native validation consumes this runtime-built, non-secret fixture (no network or APK).
        File("build/reports/secure-dns-config.json").apply { parentFile?.mkdirs(); writeText(config) }
    }
    @Test fun savedCustomHttpsEndpointAndExistingProxyRoutingArePreserved() {
        val url = "https://resolver.test/dns-query?profile=abc"
        val hops = listOf(ProxyHop("socks5", "proxy.test", 1080, "a\"b", "c\\d"))
        val json = JsonParser.parseString(ProxyChainConfig.build(8888, "a\"b", "c\\d", hops, url)).asJsonObject
        assertEquals(url, json["dns"].asJsonObject["servers"].asJsonArray[0].asJsonObject["address"].asString)
        assertEquals("hop_0", json["routing"].asJsonObject["rules"].asJsonArray[0].asJsonObject["outboundTag"].asString)
        assertEquals("c\\d", json["inbounds"].asJsonArray[0].asJsonObject["settings"].asJsonObject["accounts"].asJsonArray[0].asJsonObject["pass"].asString)
    }
    @Test fun invalidOrUnsupportedSecureDnsDoesNotSilentlyBecomePlainDns() {
        for (url in listOf("", "dot://resolver.test", "http://resolver.test/dns-query", "https://user:secret@resolver.test/dns-query", "https://bad host/", "https://resolver.test/dns#secret")) {
            assertThrows(IllegalArgumentException::class.java) { ProxyChainConfig.build(8888, "user", "pass", emptyList(), url) }
        }
    }
}
