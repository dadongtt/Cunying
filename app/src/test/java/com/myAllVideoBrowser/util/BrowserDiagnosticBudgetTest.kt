package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BrowserDiagnosticBudgetTest {
    @Test fun frequentAdBlocksKeepOneSamplePerTypeAndExactCounts() {
        val budget = BrowserDiagnosticBudget()
        budget.document("https://site.test/list")
        var samples = 0
        repeat(300) { if (budget.sampleBlock("image", mainFrame = false)) samples++ }
        assertEquals(1, samples)
        assertTrue(budget.sampleBlock("script", mainFrame = false))
        repeat(10) { assertFalse(budget.sampleBlock("other", mainFrame = false)) }
        assertEquals(300, budget.blockedCounts()["image"])
        assertEquals(1, budget.blockedCounts()["script"])
        assertEquals(10, budget.blockedCounts()["other"])
    }

    @Test fun lateCallbacksCanBeRejectedWhenTheDocumentGenerationChanges() {
        val budget = BrowserDiagnosticBudget()
        val first = budget.document("https://site.test/list")
        assertEquals(first, budget.document("https://site.test/list"))
        assertTrue(budget.take("console", 1))
        assertFalse(budget.take("console", 1))
        assertNotEquals(first, budget.document("https://site.test/article"))
        assertTrue(budget.take("console", 1))
    }

    @Test fun reloadOfTheSameUrlStartsANewBudgetAndDropsTheOldAdSummary() {
        val budget = BrowserDiagnosticBudget()
        val first = budget.document("https://site.test/list")
        assertTrue(budget.sampleBlock("script", mainFrame = false))
        assertNotEquals(first, budget.document("https://site.test/list", force = true))
        assertTrue(budget.blockedCounts().isEmpty())
        assertTrue(budget.sampleBlock("script", mainFrame = false))
        assertTrue(budget.take("ad_samples", 1))
    }

    @Test fun simultaneousRequestThreadsCannotExceedTheSampleLimit() {
        val budget = BrowserDiagnosticBudget()
        val executor = Executors.newFixedThreadPool(8)
        val samples = AtomicInteger()
        repeat(200) { executor.submit {
                if (budget.sampleBlock("script", mainFrame = true)) samples.incrementAndGet()
        } }
        executor.shutdown()
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(3, samples.get())
        assertEquals(200, budget.blockedCounts()["script"])
    }

    @Test fun routineLoadMilestonesDoNotTakeDomSnapshots() {
        val budget = BrowserDiagnosticBudget()
        val url = "https://site.test/list"
        budget.document(url)
        assertFalse(budget.takeDomSnapshot("visited_history"))
        assertFalse(budget.takeDomSnapshot("attach"))
        assertFalse(budget.takeDomSnapshot("page_commit"))
        assertFalse(budget.takeDomSnapshot("page_finish"))
    }

    @Test fun returningToTheForegroundAndSlowChecksKeepTheirOwnSamples() {
        val budget = BrowserDiagnosticBudget()
        budget.document("https://site.test/list")
        assertTrue(budget.takeDomSnapshot("resume"))
        assertFalse(budget.takeDomSnapshot("resume"))
        assertTrue(budget.takeDomSnapshot("loading_check_8000"))
        assertTrue(budget.takeDomSnapshot("history_check_2200"))
        budget.document("https://site.test/list", force = true)
        assertTrue(budget.takeDomSnapshot("resume"))
    }

    @Test fun manyFailedAdImagesCannotHideTheMainDocumentAndScriptErrors() {
        val budget = BrowserDiagnosticBudget()
        repeat(100) { budget.takeResourceError("https://ads.test/banner.jpg", false) }
        assertFalse(budget.takeResourceError("https://ads.test/banner.jpg", false))
        assertTrue(budget.takeResourceError("https://site.test/app.js?v=1", false))
        assertTrue(budget.takeResourceError("https://site.test/style.css", false))
        assertTrue(budget.takeResourceError("https://site.test/list", true))
    }
}
