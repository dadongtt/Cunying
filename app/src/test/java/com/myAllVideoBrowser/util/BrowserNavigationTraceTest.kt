package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationTraceTest {
    @Test fun repeatedPausesDoNotDoubleCountAndResumeKeepsTheLoadingPhase() {
        var now = 0L
        val trace = BrowserNavigationTrace { now }
        trace.begin()
        now = 100; trace.pause()
        now = 200; trace.pause()
        now = 1100
        assertEquals(1000L, trace.resume())
        assertEquals("loading", trace.phase)
        assertTrue(trace.summary().contains("pageInactiveMs=1000 pageActiveMs=100"))
        assertEquals(1L, trace.resumeNumber())
    }
    @Test fun hoursOfSleepAreKeptSeparateFromForegroundTime() {
        var now = 10L
        val trace = BrowserNavigationTrace { now }
        trace.begin()
        now = 60; trace.pause()
        now += 4 * 3600000
        trace.resume()
        now += 20
        assertTrue(trace.summary().contains("pageInactiveMs=14400000 pageActiveMs=70"))
    }
    @Test fun navigationStartingInBackgroundOnlyCountsItsOwnBackgroundTime() {
        var now = 0L
        val trace = BrowserNavigationTrace { now }
        trace.pause()
        now = 500; trace.begin()
        now = 700; trace.resume()
        assertTrue(trace.summary().contains("callbackAgeMs=200 pageInactiveMs=200 pageActiveMs=0"))
    }
    @Test fun clickTimingKeepsTimeAwayBeforeThePageStartCallback() {
        var now = 0L
        val trace = BrowserNavigationTrace { now }
        trace.noteAction("link_navigation")
        now = 24000
        trace.pause()
        now = 89000
        trace.resume()
        now = 91000
        trace.begin()
        now = 97000
        val summary = trace.summary()
        assertTrue(summary.contains("callbackAgeMs=6000 pageInactiveMs=0 pageActiveMs=6000"))
        assertTrue(summary.contains("actionAgeMs=97000 actionInactiveMs=65000 actionActiveMs=32000"))
    }
    @Test fun actionAndItsAgeRemainAvailableForCancellationAfterReloadStarts() {
        var now = 0L
        val trace = BrowserNavigationTrace { now }
        trace.noteAction("user_reload")
        now = 25; trace.begin()
        now = 100
        assertTrue(trace.summary().contains("lastAction=user_reload actionAgeMs=100"))
        trace.failed()
        assertEquals("error_callback", trace.phase)
        trace.finish()
        assertEquals("finish_callback", trace.phase)
    }
    @Test fun repeatedResumesWithoutPauseDoNotInventBackgroundTime() {
        var now = 0L
        val trace = BrowserNavigationTrace { now }
        repeat(50) { now++; assertNull(trace.resume()) }
        assertTrue(trace.summary().contains("pageInactiveMs=0 pageActiveMs=50"))
    }

    @Test fun historySourceSurvivesTheStartOfTheNextDocumentWithoutLeakingIntoOtherActions() {
        val trace = BrowserNavigationTrace { 0L }
        trace.noteAction("history_forward", "web_swipe")
        trace.begin()
        assertTrue(trace.summary().contains("lastActionSource=web_swipe"))
        trace.noteAction("history_back", "system")
        assertTrue(trace.summary().contains("lastActionSource=system"))
        trace.noteAction("link_navigation")
        assertFalse(trace.summary().contains("lastActionSource="))
    }
    @Test fun coreResourceNamesRemainSearchableAlongsideTheRequestUrl() {
        val url = "https://site.test/private/jquery.min.js?v=2"
        val label = DiagnosticRedactor.resourceLabel(url)
        assertEquals("resourceType=script resourceName=jquery.min.js", label)
        assertEquals("$label request=$url", DiagnosticRedactor.redact("$label request=$url"))
        assertEquals("resourceType=other resourceName=hidden", DiagnosticRedactor.resourceLabel("https://site.test/private/user"))
        assertEquals("resourceType=stylesheet resourceName=mirages.min.css", DiagnosticRedactor.resourceLabel("https://site.test/mirages.min.css?v=1"))
    }
}
