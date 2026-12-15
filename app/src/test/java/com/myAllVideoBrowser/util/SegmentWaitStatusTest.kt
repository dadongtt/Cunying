package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.SegmentWaitStatus
import org.junit.Assert.*
import org.junit.Test

class SegmentWaitStatusTest {
    @Test fun incompleteTailNeverPromisesZeroSecondsOrCompletion() {
        assertTrue(SegmentWaitStatus.message(2, 0, 9000).contains("等待服务器响应"))
        assertTrue(SegmentWaitStatus.message(3, 2, 9000).contains("自动重试"))
        assertFalse(SegmentWaitStatus.message(2, 0, 0).contains("完成"))
        assertTrue(SegmentWaitStatus.message(0, 0, 0).contains("准备合并"))
    }
}
