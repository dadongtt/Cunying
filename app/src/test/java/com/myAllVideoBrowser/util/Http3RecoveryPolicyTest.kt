package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class Http3RecoveryPolicyTest {
    private val reset = "net::ERR_CONNECTION_RESET"

    @Test fun `only public HTTPS origins with default port are eligible`() {
        assertEquals("https://www.example.com", Http3RecoveryPolicy.origin("https://WWW.Example.com:443/path?q=1"))
        listOf("http://example.com/", "https://user:secret@example.com/", "https://example.com:8443/",
            "https://127.0.0.1/", "https://[::1]/", "https://printer/", "https://a.local/",
            "https://a.internal/", "https://example.com./", "https://a..example.com/", "not a URL")
            .forEach { assertNull(it, Http3RecoveryPolicy.origin(it)) }
    }

    @Test fun `subresources POST and certificate errors never enter compatibility`() {
        val policy = Http3RecoveryPolicy({ 0L })
        assertNull(policy.claim("https://example.com", "POST", true, reset))
        assertNull(policy.claim("https://example.com", "GET", false, reset))
        assertNull(policy.claim("https://example.com", "GET", true, "net::ERR_CERT_AUTHORITY_INVALID"))
        assertNull(policy.claim("https://example.com", "GET", true, "net::ERR_NAME_NOT_RESOLVED"))
        assertEquals("https://example.com", policy.claim("https://example.com", "GET", true, reset))
    }

    @Test fun `failed attempts cool down across paths and tabs`() {
        var now = 0L
        val policy = Http3RecoveryPolicy({ now }, cooldownMs = 1000)
        val first = policy.claim("https://example.com/a", "GET", true, reset)!!
        policy.release(first)
        now = 999
        assertNull(policy.claim("https://example.com/b", "GET", true, reset))
        now = 1000
        assertEquals(first, policy.claim("https://example.com/c", "GET", true, reset))
    }

    @Test fun `one probe runs at a time and busy requests do not consume a future attempt`() {
        val policy = Http3RecoveryPolicy({ 0L })
        val first = policy.claim("https://one.example", "GET", true, reset)!!
        assertNull(policy.claim("https://two.example", "GET", true, reset))
        policy.release("https://wrong.example")
        assertNull(policy.claim("https://two.example", "GET", true, reset))
        policy.release(first)
        assertEquals("https://two.example", policy.claim("https://two.example", "GET", true, reset))
    }

    @Test fun `host budget stays bounded without background expiry tasks`() {
        val policy = Http3RecoveryPolicy({ 0L }, capacity = 2)
        listOf("one", "two", "three").forEach {
            val origin = policy.claim("https://$it.example", "GET", true, reset)!!
            policy.release(origin)
        }
        assertNotNull(policy.claim("https://one.example", "GET", true, reset))
    }

    @Test fun `duplicate initial error is not a completed regular retry`() {
        val retry = MainFrameRetry()
        val url = "https://example.com/"
        retry.start(url)
        assertTrue(retry.allow(url, "GET", true, reset))
        assertFalse(retry.didRetry(url))
        assertFalse(retry.allow(url, "GET", true, reset))
        assertFalse(retry.didRetry(url))
        retry.start(url)
        assertTrue(retry.didRetry(url))
        retry.success(url)
        assertFalse(retry.didRetry(url))
    }

    @Test fun `navigating elsewhere revokes failed navigation recovery`() {
        val retry = MainFrameRetry()
        val url = "https://one.example/"
        retry.start(url)
        assertTrue(retry.allow(url, "GET", true, reset))
        retry.start(url)
        assertTrue(retry.didRetry(url))
        retry.start("https://two.example/")
        assertFalse(retry.didRetry(url))
        retry.reset()
        assertFalse(retry.didRetry("https://two.example/"))
    }
}
