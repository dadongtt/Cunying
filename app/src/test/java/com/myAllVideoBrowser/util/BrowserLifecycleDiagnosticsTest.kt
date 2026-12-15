package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import android.webkit.ValueCallback
import android.webkit.WebBackForwardList
import android.webkit.WebView
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.*

class BrowserLifecycleDiagnosticsTest {
    private val context = mock(Context::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val view = mock(WebView::class.java)
    private val queued = mutableListOf<Runnable>()
    private val diagnostic = PageRenderDiagnostics("lifecycle-test")

    @Before fun setup() {
        `when`(context.getSharedPreferences("diagnostic_settings", 0)).thenReturn(preferences)
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putString(anyString(), anyString())).thenReturn(editor)
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.DETAILED)
        `when`(view.url).thenReturn("https://site.test/list")
        `when`(view.isAttachedToWindow).thenReturn(true)
        `when`(view.isShown).thenReturn(true)
        `when`(view.progress).thenReturn(25)
        `when`(view.copyBackForwardList()).thenReturn(mock(WebBackForwardList::class.java))
        `when`(view.postDelayed(any(Runnable::class.java), anyLong())).thenAnswer {
            queued.add(it.getArgument(0)); true
        }
        `when`(view.removeCallbacks(any(Runnable::class.java))).thenAnswer {
            queued.remove(it.getArgument<Runnable>(0)); true
        }
    }
    @After fun cleanup() {
        diagnostic.capture(view, "detach")
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.DETAILED)
    }
    @Test fun leavingThePageCancelsChecksAndAlreadyQueuedCallbacksCannotInspectIt() {
        diagnostic.begin(view, "https://site.test/list")
        diagnostic.capture(view, "resume")
        val stale = queued.toList()
        assertTrue(stale.isNotEmpty())
        clearInvocations(view)
        diagnostic.capture(view, "detach")
        assertTrue(queued.isEmpty())
        stale.forEach { it.run() }
        verify(view, never()).evaluateJavascript(anyString(), any())
    }
    @Test fun manyForegroundSwitchesKeepOnlyABoundedNumberOfPendingChecks() {
        diagnostic.begin(view, "https://site.test/list")
        repeat(60) {
            diagnostic.capture(view, "resume")
            assertTrue("pending checks grew at resume $it", queued.size <= 3)
            diagnostic.capture(view, "pause")
            assertTrue(queued.isEmpty())
        }
        // A frozen renderer has not returned the first JS callback: do not queue sixty more.
        verify(view, times(1)).evaluateJavascript(anyString(), any())
    }
    @Test fun aNewNavigationDiscardsOldDelayedSnapshots() {
        diagnostic.begin(view, "https://site.test/list")
        val stale = queued.toList()
        `when`(view.url).thenReturn("https://site.test/article")
        diagnostic.begin(view, "https://site.test/article")
        clearInvocations(view)
        stale.forEach { it.run() }
        verify(view, never()).evaluateJavascript(anyString(), any())
    }
    @Test fun clickingALinkSchedulesOneCheckThatDisappearsWhenThePageStarts() {
        diagnostic.action("link_navigation", view = view, targetHost = "article.test")
        val beforeStart = queued.single()
        diagnostic.begin(view, "https://article.test/page")
        assertFalse(queued.contains(beforeStart))
        clearInvocations(view)
        beforeStart.run()
        verifyNoInteractions(view)
    }
    @Test fun disablingDiagnosticsStopsExistingChecksWithoutTouchingThePage() {
        diagnostic.begin(view, "https://site.test/list")
        val stale = queued.toList()
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        clearInvocations(view)
        diagnostic.capture(view, "resume")
        assertTrue(queued.isEmpty())
        stale.forEach { it.run() }
        verify(view, never()).evaluateJavascript(anyString(), any())
        verify(view, never()).reload()
        verify(view, never()).stopLoading()
    }
    @Test fun aHiddenPageNeverReceivesDelayedJavascriptInspection() {
        diagnostic.begin(view, "https://site.test/list")
        val checks = queued.toList()
        `when`(view.isShown).thenReturn(false)
        clearInvocations(view)
        checks.forEach { it.run() }
        verify(view, never()).evaluateJavascript(anyString(), any())
    }

    @Test fun routineHistoryCommitAndFinishDoNotCaptureTheDom() {
        `when`(view.progress).thenReturn(100)
        val url = "https://site.test/list"
        diagnostic.begin(view, url)
        diagnostic.capture(view, "visited_history", expected = url)
        diagnostic.capture(view, "page_commit", expected = url)
        diagnostic.capture(view, "page_finish", expected = url)
        verify(view, never()).evaluateJavascript(anyString(), any())
        assertTrue(queued.isEmpty())
    }

    @Test fun basicModeChecksSlowProgressWithoutInjectingJavascript() {
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.BASIC)
        diagnostic.begin(view, "https://site.test/list")
        verify(view).postDelayed(any(Runnable::class.java), eq(8000L))
        verify(view).postDelayed(any(Runnable::class.java), eq(30000L))
        clearInvocations(view)
        queued.removeAt(0).run()
        verify(view, atLeastOnce()).progress
        verify(view, never()).evaluateJavascript(anyString(), any())
        verify(view, never()).copyBackForwardList()
        diagnostic.capture(view, "page_finish")
        assertTrue(queued.isEmpty())
    }

    @Test fun manualExportSamplesAnOpenPageInBasicModeAndRespectsOffMode() = runBlocking {
        doAnswer {
            it.getArgument<ValueCallback<String>>(1).onReceiveValue("{}")
            null
        }.`when`(view).evaluateJavascript(anyString(), any())
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.BASIC)
        diagnostic.captureForExport(view)
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        diagnostic.captureForExport(view)
        verify(view, times(1)).evaluateJavascript(anyString(), any())
    }

    @Test(timeout = 2000) fun aStalledWebViewCannotHoldTheExportOpen() = runBlocking {
        diagnostic.captureForExport(view)
        verify(view, times(1)).evaluateJavascript(anyString(), any())
    }
}
