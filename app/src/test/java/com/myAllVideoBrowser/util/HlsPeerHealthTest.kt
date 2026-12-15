package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsPeerHealth
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class HlsPeerHealthTest {
    private val origin = HlsPeerHealth.Origin("https", "video.test", 443)
    private val a = "127.0.0.1"
    private val b = "127.0.0.2"
    private val addresses = listOf(a, b).map(InetAddress::getByName)
    private val dns = Dns { addresses }
    private var time = 0L
    private val health = HlsPeerHealth(now = { time }, event = {})

    private fun fail(segment: String, ip: String = a, scope: HlsPeerHealth.Origin = origin) {
        health.finish(health.begin(1, scope, false), 1, segment, ip, true, 0, 0)
    }

    private fun saved(attempt: HlsPeerHealth.Attempt, segment: String, ip: String, bodyMs: Long) {
        health.finish(attempt, 1, segment, ip, false, 1024 * 1024, TimeUnit.MILLISECONDS.toNanos(bodyMs))
    }

    @Test fun differentSegmentsAreRequiredAndOnlyThisOriginIsRanked() {
        fail("one")
        fail("one")
        assertTrue(health.begin(1, origin, false).avoided.isEmpty())
        fail("two")
        val ranked = health.begin(1, origin, false)
        assertEquals(addresses.reversed(), ranked.dns(dns).lookup(origin.host))
        assertEquals(listOf(addresses.first()), ranked.dns(Dns { addresses.take(1) }).lookup(origin.host))
        assertEquals(addresses, ranked.dns(dns).lookup("redirect.test"))
        assertTrue(health.begin(1, origin.copy(port = 444), false).avoided.isEmpty())
    }

    @Test fun severalSlowBodiesCauseOneTrialAndThenRecovery() {
        saved(health.begin(1, origin, false), "fast", b, 200)
        saved(health.begin(1, origin, false), "one", a, 8_000)
        saved(health.begin(1, origin, false), "two", a, 8_000)
        assertEquals(setOf(a), health.begin(1, origin, true).avoided)
        time += 60_000
        val failedTrial = health.begin(1, origin, true)
        assertEquals(a, failedTrial.trial)
        assertNull(health.begin(1, origin, true).trial)
        assertEquals(addresses, failedTrial.dns(dns).lookup(origin.host))
        saved(failedTrial, "try-one", a, 8_000)
        assertNull(health.begin(1, origin, true).trial)
        time += 60_000
        val goodTrial = health.begin(1, origin, true)
        assertEquals(a, goodTrial.trial)
        saved(goodTrial, "try-two", a, 210)
        assertTrue(health.begin(1, origin, false).avoided.isEmpty())
    }

    @Test fun expiryAndNetworkChangesDiscardStaleOutcomes() {
        fail("one")
        fail("two")
        val old = health.begin(1, origin, false)
        assertEquals(setOf(a), old.avoided)
        assertTrue(health.begin(2, origin, false).avoided.isEmpty())
        health.finish(old, 2, "late", a, true, 0, 0)
        assertTrue(health.begin(2, origin, false).avoided.isEmpty())
        fail("three")
        fail("four")
        time += 600_000
        assertTrue(health.begin(1, origin, false).avoided.isEmpty())
    }

    @Test fun oldestPeerAndOldestOriginAreEvictedAtCapacity() {
        fail("one")
        fail("two")
        for (i in 2..9) fail("a", "127.0.0.$i")
        assertTrue(health.begin(1, origin, false).avoided.isEmpty())
        fail("one")
        fail("two")
        for (i in 1..32) fail("a", scope = origin.copy(host = "cdn$i.test"))
        assertTrue(health.begin(1, origin, false).avoided.isEmpty())
    }
}
