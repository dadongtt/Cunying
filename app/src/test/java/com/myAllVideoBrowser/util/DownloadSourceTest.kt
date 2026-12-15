package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class DownloadSourceTest {
    @Test fun interceptedManifestIsUsedInsteadOfTheArticle() {
        assertEquals("https://cdn.test/a.m3u8?auth_key=valid", DownloadSource.resolve("https://cdn.test/a.m3u8?auth_key=valid", "https://site.test/archives/1/"))
    }
    @Test fun legacyTasksRecoverTheManifestFromTheStoredFormat() {
        assertEquals("https://cdn.test/a.mpd", DownloadSource.resolve(null, "https://site.test/article", "https://cdn.test/a.mpd"))
    }
    @Test fun platformExtractorsKeepTheirPageForSeparateAudioAndVideo() {
        val page = "https://www.youtube.com/watch?v=123"
        assertEquals(page, DownloadSource.resolve("https://cdn.test/videoplayback?id=123", page))
    }
    @Test fun invalidNullStringsDoNotBecomeRequestUrls() {
        assertNull(DownloadSource.resolve("null", "", "blob:1"))
    }
    @Test fun incompleteOutputCannotBeReportedAsACompleteTenMinuteVideo() {
        assertFalse(MediaOutputVerifier.durationMatches(600000, 60.0))
        assertTrue(MediaOutputVerifier.durationMatches(600000, 598.5))
        assertFalse(MediaOutputVerifier.durationMatches(600000, Double.NaN))
    }
    @Test fun directVodDetectedByLegacyProbeUsesTheManifestDownloader() {
        val info=com.myAllVideoBrowser.data.local.room.entity.VideoInfo(formats=
            com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList(listOf(
                com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity(formatId="0",url="https://cdn.test/clip.m3u8"))))
        assertTrue(DownloadSource.useNativeHls(info))
        assertTrue(DownloadSource.useNativeHls(info.copy(formats=
            com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList(listOf(
                com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity(formatId="hls",url="https://cdn.test/clip.m3u8"))))))
        assertFalse(DownloadSource.useNativeHls(info.copy(isLive=true)))
        assertFalse(DownloadSource.useNativeHls(info.copy(isRegularDownload=true)))
    }
}
