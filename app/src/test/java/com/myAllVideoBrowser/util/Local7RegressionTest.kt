package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.ui.main.home.browser.ContentType
import org.junit.Assert.*
import org.junit.Test

class Local7RegressionTest {
    @Test fun durationUsesMinutesUntilAnHourAndDoesNotInventAnUnknownTime() {
        assertEquals("", MediaDuration.format(0))
        assertEquals("", MediaDuration.format(-1))
        assertEquals("00:00", MediaDuration.format(100))
        assertEquals("05:11", MediaDuration.format(311000))
        assertEquals("59:59", MediaDuration.format(3599999))
        assertEquals("01:00:00", MediaDuration.format(3600000))
        assertEquals("01:05:11", MediaDuration.format(3911000))
        assertEquals("100:00:00", MediaDuration.format(360000000))
    }

    @Test fun mediaProbesNeverRefetchHtmlOrStaticAssets() {
        assertFalse(ResourceProbePolicy.shouldProbe("https://site.test/archives/1/", "GET", true, "*/*"))
        assertFalse(ResourceProbePolicy.shouldProbe("https://site.test/player", "GET", false, "text/html"))
        for (extension in listOf("js", "css", "jpg", "webp", "avif", "woff2", "ts", "m4s", "key"))
            assertFalse(extension, ResourceProbePolicy.shouldProbe("https://site.test/a.$extension?v=1", "GET", false, "*/*"))
        assertFalse(ResourceProbePolicy.shouldProbe("https://site.test/stream", "POST", false, "*/*"))
        assertTrue(ResourceProbePolicy.shouldProbe("https://site.test/stream", "GET", false, "*/*"))
    }

    @Test fun mediaExtensionsIgnoreQueryStringsAndDoNotNeedAProbe() {
        assertEquals(ContentType.M3U8, ResourceProbePolicy.knownType("https://site.test/video.M3U8?auth_key=1"))
        assertEquals(ContentType.VIDEO, ResourceProbePolicy.knownType("https://site.test/video.mp4?v=1"))
        assertEquals(ContentType.OTHER, ResourceProbePolicy.knownType("https://site.test/a.jpg?name=.m3u8"))
        assertTrue(ResourceProbePolicy.shouldProbe("https://site.test/video.m3u8", "GET", true, "text/html"))
    }

    @Test fun historyPositionsDistinguishRepeatedVisitsAndDoNotRestoreAnotherEntry() {
        val positions = VisitedPagePositions()
        positions.remember(0, "https://site.test/a", 0, 1200)
        positions.remember(2, "https://site.test/a", 0, 300)
        positions.request(0, "https://site.test/a")
        assertEquals(1200, positions.take(0, "https://site.test/a")?.y)
        assertNull(positions.take(0, "https://site.test/a"))
        positions.request(2, "https://site.test/a")
        assertNull(positions.take(1, "https://site.test/b"))
        positions.request(2, "https://site.test/a")
        positions.cancel()
        assertNull(positions.take(2, "https://site.test/a"))
    }

    @Test fun onlyOneResetRetryAndNeverForPostOrSubresources() {
        val retry = MainFrameRetry()
        val url = "https://site.test/page"
        retry.start(url)
        assertFalse(retry.allow(url, "POST", true, "net::ERR_CONNECTION_RESET"))
        assertFalse(retry.allow(url, "GET", false, "net::ERR_CONNECTION_RESET"))
        assertFalse(retry.allow(url, "GET", true, "net::ERR_CERT_AUTHORITY_INVALID"))
        assertFalse(retry.allow("https://site.test/old", "GET", true, "net::ERR_CONNECTION_RESET"))
        assertTrue(retry.allow(url, "GET", true, "net::ERR_CONNECTION_RESET"))
        retry.start(url)
        assertFalse(retry.allow(url, "GET", true, "net::ERR_CONNECTION_RESET"))
        retry.success(url)
        assertTrue(retry.allow(url, "GET", true, "net::ERR_CONNECTION_RESET"))
    }
}
