package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebView
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.*

class DiagnosticSettingsTest {
    private val context = mock(Context::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private var saved: String? = null

    @Before fun setup() {
        `when`(context.getSharedPreferences("diagnostic_settings", Context.MODE_PRIVATE)).thenReturn(preferences)
        `when`(preferences.getString(anyString(), isNull())).thenAnswer { saved }
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putString(anyString(), anyString())).thenAnswer {
            saved = it.getArgument(1)
            editor
        }
        DiagnosticSettings.load(context)
    }

    @After fun restoreDefault() { DiagnosticSettings.set(context, DiagnosticSettings.Mode.DETAILED) }

    @Test fun missingOrUnknownPreferenceKeepsTheOngoingInvestigationEnabled() {
        assertEquals(DiagnosticSettings.Mode.DETAILED, DiagnosticSettings.parse(null))
        assertEquals(DiagnosticSettings.Mode.DETAILED, DiagnosticSettings.parse("unknown"))
        assertTrue(DiagnosticSettings.detailed)
    }

    @Test fun eachSavedChoiceSurvivesApplicationReload() {
        for (mode in DiagnosticSettings.Mode.entries) {
            DiagnosticSettings.set(context, mode)
            assertEquals(mode.name, saved)
            DiagnosticSettings.load(context)
            assertEquals(mode, DiagnosticSettings.mode)
        }
        verify(editor, times(3)).apply()
    }

    @Test fun offDoesNotInspectOrScheduleWorkOnTheWebView() {
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        val view = mock(WebView::class.java)
        val diagnostic = PageRenderDiagnostics("test")
        diagnostic.action("link_navigation", view = view, targetHost = "site.test")
        diagnostic.begin(view, "https://site.test/")
        diagnostic.capture(view, "resume", visual = true)
        diagnostic.history(view, "https://site.test/previous")
        verifyNoInteractions(view)
    }

    @Test fun offSkipsAllLazyFormattingAndDirectLogOutput() {
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.OFF)
        var operations = 0
        AppLogger.download { operations++; "task summary" }
        AppLogger.downloadDetail { operations++; "HTTP headers" }
        AppLogger.downloadDetailWarning { operations++; "retry details" }
        AppLogger.browserError { operations++; "renderer gone" }
        AppLogger.e { operations++; "stack trace" }
        AppLogger.raw { operations++ }
        val error = mock(Throwable::class.java)
        AppLogger.stackTrace(error)
        assertEquals(0, operations)
        verifyNoInteractions(error)
    }

    @Test fun basicFormatsSummariesAndErrorsButSkipsSegmentDetails() {
        DiagnosticSettings.set(context, DiagnosticSettings.Mode.BASIC)
        var summaries = 0
        var details = 0
        AppLogger.download { summaries++; "task complete" }
        AppLogger.browserError { summaries++; "renderer gone" }
        AppLogger.downloadDetail { details++; "HTTP headers" }
        AppLogger.downloadDetailWarning { details++; "retry details" }
        assertEquals(2, summaries)
        assertEquals(0, details)
    }

    @Test fun detailedEnablesRequestAndRecoveryFormatting() {
        var details = 0
        AppLogger.downloadDetail { details++; "HTTP headers" }
        AppLogger.downloadDetailWarning { details++; "retry details" }
        assertEquals(2, details)
    }

    @Test fun videoDetectionLogPolicyNeverDisablesFunctionalDetection() {
        for (mode in DiagnosticSettings.Mode.entries) {
            DiagnosticSettings.set(context, mode)
            assertEquals(mode != DiagnosticSettings.Mode.OFF, DiagnosticSettings.recordsDetection("ERROR"))
            assertEquals(mode != DiagnosticSettings.Mode.OFF, DiagnosticSettings.recordsDetection("FAILED"))
            assertEquals(mode == DiagnosticSettings.Mode.DETAILED, DiagnosticSettings.recordsDetection("START"))
            assertEquals(mode == DiagnosticSettings.Mode.DETAILED, DiagnosticSettings.recordsDetection("SUCCESS"))
        }
    }
}
