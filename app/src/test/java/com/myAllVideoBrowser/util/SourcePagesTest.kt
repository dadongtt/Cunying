package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class SourcePagesTest {
    @Test fun oldMediaAddressCanRecoverTheArticleFromTheCapturedReferer() {
        val info = VideoInfo(originalUrl = "https://cdn.example.org/master.m3u8?token=1", downloadUrls = listOf(
            Request.Builder().url("https://cdn.example.org/master.m3u8").header("Referer", "https://example.org/articles/42").build()))
        assertEquals("https://example.org/articles/42", SourcePages.page(info))
    }
    @Test fun existingArticleAddressTakesPriorityOverAnUnrelatedReferer() {
        val info = VideoInfo(originalUrl = "https://example.org/articles/42", downloadUrls = listOf(
            Request.Builder().url("https://cdn.example.org/video.mp4").header("Referer", "https://example.org/").build()))
        assertEquals(info.originalUrl, SourcePages.page(info))
    }
    @Test fun missingRefererKeepsTheOnlyAvailableAddress() {
        val info = VideoInfo(originalUrl = "https://cdn.example.org/video.mp4")
        assertEquals(info.originalUrl, SourcePages.page(info))
    }
}
