package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class DownloadIdentityTest {
    private fun video(url: String) = VideoInfo(
        originalUrl = "https://example.test/article/10",
        downloadUrls = listOf(Request.Builder().url(url).build()),
        formats = VideFormatEntityList(listOf(VideoFormatEntity(url = url))),
    )

    @Test fun repeatedClickStillMatchesAfterNewTaskIdAndRename() {
        val original = video("https://cdn.test/video/a.mp4")
        val renamed = original.copy(id = "new-task", title = "new name")
        assertEquals(DownloadIdentity.keys(original), DownloadIdentity.keys(renamed))
    }
    @Test fun tenVideosOnOneArticleRemainDifferentDownloads() {
        val keys = (1..10).map { DownloadIdentity.keys(video("https://cdn.test/$it.mp4")) }
        assertEquals(10, keys.flatten().toSet().size)
    }
    @Test fun queryIdentifiersRemainDistinct() {
        assertTrue(DownloadIdentity.keys(video("https://cdn.test/video?id=1"))
            .intersect(DownloadIdentity.keys(video("https://cdn.test/video?id=2"))).isEmpty())
    }
    @Test fun fragmentsDoNotCreateAnotherVideo() {
        assertEquals(DownloadIdentity.keys(video("https://cdn.test/a.mp4#one")),
            DownloadIdentity.keys(video("https://cdn.test/a.mp4#two")))
    }
    @Test fun audioExtractionIsSeparateFromVideo() {
        val original = video("https://cdn.test/a.mp4")
        assertTrue(DownloadIdentity.keys(original).intersect(
            DownloadIdentity.keys(original.copy(isAudioOnlyExtract = true))).isEmpty())
    }

    @Test fun renewedManifestSignatureMatchesExistingDownloadWithoutMergingSelections() {
        val saved = "https://cdn.test/a.m3u8?auth_key=old&v=2&time=10"
        val fresh = video("https://cdn.test/a.m3u8?auth_key=new&v=2&time=10")
        val legacyKeys = setOf(java.security.MessageDigest.getInstance("SHA-256")
            .digest("false:$saved".toByteArray()).joinToString("") { "%02x".format(it) })
        val freshKeys = DownloadIdentity.keys(fresh)
        assertTrue(DownloadIdentity.keys(video(saved)).intersect(freshKeys).isNotEmpty())
        assertTrue(DownloadIdentity.matchesSavedManifest(saved, legacyKeys, freshKeys, audioOnly = false))
        assertFalse(DownloadIdentity.matchesSavedManifest(saved, legacyKeys,
            DownloadIdentity.keys(fresh.copy(isAudioOnlyExtract = true)), audioOnly = true))
        assertFalse(DownloadIdentity.matchesSavedManifest(saved, legacyKeys,
            DownloadIdentity.keys(video("https://cdn.test/a.m3u8?auth_key=new&v=2&time=20")), audioOnly = false))
    }
}
