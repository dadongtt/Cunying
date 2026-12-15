package com.myAllVideoBrowser.util

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class PublicationDatesTest {
    @Test fun samePublicationDayMayUseMorePreciseMetadata() {
        val values = Gson().toJson(listOf("2026年11月4日", "2026-11-04T08:12:31+08:00"))
        assertEquals("2026-11-04 08:12:31", PublicationDates.fromJavascript(values))
    }
    @Test fun sourcePrecisionIsPreservedWithoutInventingSeconds() {
        assertEquals("2026-11-04", PublicationDates.normalize("2026-11-04"))
        assertEquals("2026-11-04 08:12", PublicationDates.normalize("2026-11-04 08:12"))
        assertEquals("2026-11-04 08:12:00", PublicationDates.normalize("2026-11-04T08:12:00Z"))
        assertEquals("", PublicationDates.normalize("2026-11-04 08:12:99"))
    }
    @Test fun visibleDateKeepsItsPrecisionAheadOfHiddenTimestamp() {
        val values = Gson().toJson(listOf("发布时间：2026年11月4日", "2026-11-03T21:40:00+08:00"))
        assertEquals("2026-11-04", PublicationDates.fromJavascript(Gson().toJson(values)))
    }
    @Test fun hiddenMetadataCanSupplyDateWhenVisibleDateIsAbsent() {
        assertEquals("2026-11-03", PublicationDates.fromJavascript("[\"2026-11-03T21:40:00+08:00\"]").take(10))
    }
    @Test fun missingAndInvalidDatesAreNotInvented() {
        assertEquals("", PublicationDates.fromJavascript("[]"))
        assertEquals("", PublicationDates.normalize("2026-02-30"))
        assertEquals("", PublicationDates.fromJavascript("null"))
    }

    @Test fun laterSamplesCanSupplyOrRefineTheDateWithoutRepeatingWrites() {
        val day = "[\"2026-11-04\"]"
        val precise = "[\"2026-11-04T08:12:31\"]"
        assertEquals("2026-11-04", PublicationDates.updatedDate("", day))
        assertNull(PublicationDates.updatedDate("2026-11-04", day))
        assertEquals("2026-11-04 08:12:31", PublicationDates.updatedDate("2026-11-04", precise))
        assertNull(PublicationDates.updatedDate("2026-11-04 08:12:31", day))
        assertEquals("2026-11-05", PublicationDates.updatedDate("2026-11-04 08:12:31", "[\"2026-11-05\"]"))
    }
}
