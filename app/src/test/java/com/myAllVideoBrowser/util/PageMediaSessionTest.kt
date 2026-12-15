package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import org.junit.Assert.*
import org.junit.Test

class PageMediaSessionTest {
    private fun video(url: String) = VideoInfo(formats = VideFormatEntityList(
        listOf(VideoFormatEntity(url = url, format = "video"))))

    @Test fun twentyEarlyResultsArePublishedOnlyAsTenPlayerGroups() {
        val session = PageMediaSession()
        session.start(true)
        val groups = (1..10).map { i -> PageMediaCatalog.Group(
            listOf("https://cdn.test/$i/avc.m3u8", "https://cdn.test/$i/hevc.m3u8"),
            "https://cdn.test/$i/avc.m3u8") }
        groups.flatMap { it.urls }.reversed().forEach { assertNull(session.offer(video(it))) }
        val selected = session.update(PageMediaCatalog(groups), session.generation)!!
        assertEquals(groups.map { it.preferredUrl }, selected.map { it.formats.allFormats().first().url })
        assertEquals(10, session.offer(video(groups.first().urls.last()))!!.size)
    }

    @Test fun previousPageResultsAndCatalogCannotLeakAfterNavigation() {
        val session = PageMediaSession()
        session.start(true)
        val old = session.generation
        session.offer(video("https://cdn.test/old.mp4"))
        session.start(true)
        assertNull(session.offer(video("https://cdn.test/late.mp4"), old))
        assertNull(session.update(PageMediaCatalog(), old))
        assertTrue(session.update(PageMediaCatalog(), session.generation)!!.isEmpty())
    }

    @Test fun unconfiguredVideoAndDirectMediaStillWork() {
        val session = PageMediaSession()
        session.start(true)
        val item = video("https://cdn.test/one.mp4")
        assertNull(session.offer(item))
        assertEquals(listOf(item), session.update(PageMediaCatalog(), session.generation))
        session.start(false)
        assertEquals(listOf(item), session.offer(item))
    }

    @Test fun restoredPageIsReadyAndRetainsEncodingGroups() {
        val session = PageMediaSession()
        val primary = video("https://cdn.test/avc.m3u8")
        val alternative = video("https://cdn.test/hevc.m3u8")
        session.start(false, PageMediaCatalog(listOf(PageMediaCatalog.Group(
            listOf(primary.formats.allFormats().first().url!!, alternative.formats.allFormats().first().url!!),
            primary.formats.allFormats().first().url!!))), listOf(primary))
        assertEquals(listOf(primary), session.offer(alternative))
    }
}
