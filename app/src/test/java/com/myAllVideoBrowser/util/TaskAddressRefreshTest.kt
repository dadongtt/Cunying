package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.*
import org.junit.Assert.*
import org.junit.Test

class TaskAddressRefreshTest {
    private val page = "https://article.test/archives/42/"
    private fun video(url: String, format: String = "h264") = VideoInfo(originalUrl = page, title = "same title",
        formats = VideFormatEntityList(listOf(VideoFormatEntity(url = url, formatId = format))))
    @Test fun expiredAuthenticationCanRefreshTheOriginalMedia() {
        val old = video("https://cdn.test/one/index.m3u8?auth_key=old")
        val fresh = video("https://cdn.test/one/index.m3u8?auth_key=new")
        assertTrue(DownloadRecovery.matches(old, fresh, null, null))
        assertTrue(DownloadRecovery.canKeepSegments(old, fresh))
        assertFalse(DownloadRecovery.canKeepSegments(old, fresh.copy(formats = VideFormatEntityList(listOf(
            VideoFormatEntity(url = "https://cdn.test/one/index.m3u8?auth_key=new", formatId = "h265"))))))
    }
    @Test fun interruptedBodyAndExpiredAddressUseDifferentRecoveryPaths() {
        assertEquals(DownloadRecovery.HlsRetry.RECONNECT,
            DownloadRecovery.hlsRetry("HLS download failed: Failed to download segment 6 after 3 attempts: Connection reset"))
        assertEquals(DownloadRecovery.HlsRetry.REFRESH_SOURCE,
            DownloadRecovery.hlsRetry("HLS download failed: 分段 6: HTTP 403，请更新视频地址后重试"))
        assertEquals(DownloadRecovery.HlsRetry.NORMAL, DownloadRecovery.hlsRetry("FFmpeg failed to merge segments"))
        assertEquals(DownloadRecovery.HlsRetry.NORMAL, DownloadRecovery.hlsRetry("ENOSPC"))
    }

    @Test fun connectionErrorsNeverImplyTheSourceUrlChanged() {
        val reset = "Failed to download segment 11: Connection reset"
        assertEquals(DownloadRecovery.HlsRetry.NORMAL, DownloadRecovery.nextHlsRecovery(reset, false))
        assertEquals(DownloadRecovery.HlsRetry.NORMAL, DownloadRecovery.nextHlsRecovery(reset, true))
        assertEquals(DownloadRecovery.HlsRetry.REFRESH_SOURCE, DownloadRecovery.nextHlsRecovery("HTTP 403", false))
        assertEquals(DownloadRecovery.HlsRetry.NORMAL, DownloadRecovery.nextHlsRecovery("HTTP 403", true))
    }

    @Test fun refreshStaysOnTheSameArticleAndDomain() {
        assertTrue(DownloadRecovery.sameRefreshPage(
            "https://article.test/archives/42/?view=1", "https://ARTICLE.test/archives/42?view=1#player"))
        assertFalse(DownloadRecovery.sameRefreshPage(page, "https://mirror.test/archives/42/"))
        assertFalse(DownloadRecovery.sameRefreshPage(page, "https://article.test/archives/43/"))
        assertFalse(DownloadRecovery.sameRefreshPage(page, "about:blank"))
    }

    @Test fun equalTitlesDoNotMergeDifferentVideos() {
        val old = video("https://cdn.test/one.m3u8")
        val other = video("https://cdn.test/two.m3u8")
        assertFalse(DownloadRecovery.matches(old, other, null, DownloadOrigin(page, 1, 10)))
        assertFalse(DownloadRecovery.matches(old, other, DownloadOrigin(page, 0, 10), DownloadOrigin(page, 1, 10)))
    }
    @Test fun storedPlayerPositionCanFollowAChangedMediaPath() {
        assertTrue(DownloadRecovery.matches(video("https://cdn.test/old.m3u8"), video("https://cdn.test/new.m3u8"),
            DownloadOrigin(page, 4, 10), DownloadOrigin(page, 4, 10)))
        assertFalse(DownloadRecovery.matches(video("https://cdn.test/old.m3u8"), video("https://cdn.test/new.m3u8"),
            DownloadOrigin(page, 4, 10), DownloadOrigin(page, 4, 11)))
    }
    @Test fun legacySinglePlayerTaskCanBeRecoveredButAudioRemainsSeparate() {
        val old = video("https://cdn.test/old.m3u8")
        val fresh = video("https://cdn.test/new.m3u8")
        assertTrue(DownloadRecovery.matches(old, fresh, null, DownloadOrigin(page, 0, 1)))
        assertFalse(DownloadRecovery.matches(old, fresh.copy(isAudioOnlyExtract = true), null, DownloadOrigin(page, 0, 1)))
        assertFalse(DownloadRecovery.matches(old, fresh, null, DownloadOrigin("https://article.test/other", 0, 1)))
    }
}
