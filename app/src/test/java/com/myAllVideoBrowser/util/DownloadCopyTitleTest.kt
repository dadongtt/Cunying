package com.myAllVideoBrowser.util

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadCopyTitleTest {
    @Test
    fun numberedCopiesSkipFilesAndReservedNames() {
        val occupied = mutableSetOf("视频(1).mp4", "视频(3).mp4")

        val single = FileNameCleaner.nextCopyTitle("视频") { "$it.mp4" in occupied }
        assertEquals("视频(2)", single)
        occupied.add("$single.mp4")

        val nextInBatch = FileNameCleaner.nextCopyTitle("视频") { "$it.mp4" in occupied }
        assertEquals("视频(4)", nextInBatch)
    }

    @Test
    fun longTitlesLeaveSpaceForTheSuffixAndKeepTheExtensionSeparate() {
        val original = "文".repeat(96) + "😀😀😀"

        val copy = FileNameCleaner.nextCopyTitle(original) { it.endsWith("(1)") }

        assertEquals("文".repeat(96) + "(2)", copy)
        assertEquals(copy, FileNameCleaner.cleanFileName(copy))
        assertEquals("视频(1)", FileNameCleaner.nextCopyTitle("视频.mp4") { false })
    }
}
