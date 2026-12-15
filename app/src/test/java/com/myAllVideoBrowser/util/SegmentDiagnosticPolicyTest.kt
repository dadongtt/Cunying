package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class SegmentDiagnosticPolicyTest {
    @Test fun largeHealthyDownloadsKeepSparseRepresentativeDetails() {
        val selected = (0 until 10000).filter { SegmentDiagnosticPolicy.detailed(it, false, 1, 1) }
        assertEquals(202, selected.size)
        assertTrue(selected.containsAll(listOf(0, 1, 2, 50, 9950)))
    }

    @Test fun retriesAndNonNumericResourcesKeepFullContext() {
        assertTrue(SegmentDiagnosticPolicy.detailed(27, true, 1, 1))
        assertTrue(SegmentDiagnosticPolicy.detailed(27, false, 2, 1))
        assertTrue(SegmentDiagnosticPolicy.detailed(27, false, 1, 2))
        assertTrue(SegmentDiagnosticPolicy.detailed("init", false, 1, 1))
    }

    @Test fun successfulTransfersAreRecordedWhenSampledOrTheNetworkIsSlow() {
        assertFalse(SegmentDiagnosticPolicy.completion(false, 4999, 999))
        assertTrue(SegmentDiagnosticPolicy.completion(true, 1, 0))
        assertTrue(SegmentDiagnosticPolicy.completion(false, 5000, 0))
        assertTrue(SegmentDiagnosticPolicy.completion(false, 0, 1000))
    }
}
