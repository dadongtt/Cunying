package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.generic_downloader.models.VideoTaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadProgressDisplayTest {
    @Test fun transferAndPauseUseTheSameByteProgress() {
        for (state in listOf(VideoTaskState.DOWNLOADING, VideoTaskState.PAUSE)) {
            assertEquals(25, DownloadProgressDisplay(state, 900_000_000L, 3_600_000_000L, false, null).percent)
        }
    }

    @Test fun unknownSizeAndLiveTransfersHaveNoPercentage() {
        assertNull(DownloadProgressDisplay(VideoTaskState.DOWNLOADING, 100, 0, false, null).percent)
        assertNull(DownloadProgressDisplay(VideoTaskState.DOWNLOADING, 99, 100, true, null).percent)
    }

    @Test fun preparationAndFinalStatesHaveNoTransferBar() {
        for (state in listOf(VideoTaskState.PENDING, VideoTaskState.PREPARE, VideoTaskState.SUCCESS, VideoTaskState.ERROR)) {
            assertNull(DownloadProgressDisplay(state, 100, 100, false, null).percent)
        }
    }

    @Test fun clampsBytesOutsideAValidRange() {
        assertEquals(0, DownloadProgressDisplay(VideoTaskState.DOWNLOADING, -1, 100, false, null).percent)
        assertEquals(100, DownloadProgressDisplay(VideoTaskState.DOWNLOADING, 120, 100, false, null).percent)
    }
}
