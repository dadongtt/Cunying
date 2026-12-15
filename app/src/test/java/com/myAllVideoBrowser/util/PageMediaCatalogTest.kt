package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import org.junit.Assert.*
import org.junit.Test

class PageMediaCatalogTest {
    private fun video(url: String, native: Boolean = false) = VideoInfo(
        originalUrl = "https://site.test/article", title = "Same article title", duration = 5000,
        formats = VideFormatEntityList(listOf(VideoFormatEntity(url = url, format = "video"))),
        isDetectedBySuperX = native)

    @Test fun tenPlayersWithTwoEncodingsBecomeTenVideosInPageOrder() {
        val groups = (1..10).map { i -> PageMediaCatalog.Group(listOf("https://cdn.test/$i/avc.m3u8", "https://cdn.test/$i/hevc.m3u8"), "https://cdn.test/$i/avc.m3u8") }
        val catalog = PageMediaCatalog(groups)
        val detected = groups.reversed().flatMap { g -> g.urls.reversed().map(::video) }
        val result = catalog.select(detected)
        assertEquals(10, result.size)
        assertEquals(groups.map { it.preferredUrl }, result.map { it.formats.allFormats().first().url })
    }

    @Test fun shortDifferentVideosWithTheSameTitleRemainSeparate() {
        assertEquals(2, PageMediaCatalog().select(listOf(video("https://cdn.test/one.mp4"), video("https://cdn.test/two.mp4"))).size)
    }

    @Test fun onlyExplicitAdvertisementsAreRemoved() {
        val ad = "https://cdn.test/ad.mp4"
        assertEquals(1, PageMediaCatalog(advertisements=listOf(ad)).select(listOf(video(ad), video("https://cdn.test/short.mp4"))).size)
        assertEquals(1, PageMediaCatalog(listOf(PageMediaCatalog.Group(listOf(ad), ad)), listOf(ad)).select(listOf(video(ad))).size)
    }

    @Test fun renewedAccessSignaturesDoNotDuplicateButQualitySelectorsStillMatter() {
        val catalog = PageMediaCatalog()
        assertTrue(catalog.sameVideo(video("https://cdn.test/main.m3u8?auth_key=old&quality=720"), video("https://cdn.test/main.m3u8?auth_key=new&quality=720")))
        assertFalse(catalog.sameVideo(video("https://cdn.test/main.m3u8?id=1"), video("https://cdn.test/main.m3u8?id=2")))
    }

    @Test fun masterReplacesItsOwnRenditionWithoutDroppingAnotherMp4() {
        val child = video("https://cdn.test/child.m3u8")
        val mp4 = video("https://cdn.test/unrelated.mp4")
        val master = VideoInfo(formats=VideFormatEntityList(listOf(
            VideoFormatEntity(url="https://cdn.test/master.m3u8", videoOnlyUrl="https://cdn.test/child.m3u8"),
            VideoFormatEntity(url="https://cdn.test/other-child.m3u8"))))
        val selected = PageMediaCatalog().select(listOf(child, mp4, master))
        assertEquals(2, selected.size)
        assertTrue(selected.contains(master)); assertTrue(selected.contains(mp4)); assertFalse(selected.contains(child))
    }

    @Test fun javascriptWrappedMetadataIsDecodedAndMalformedInputIsIgnored() {
        val json="""{"groups":[{"urls":["https://cdn.test/one.m3u8"],"preferredUrl":"https://cdn.test/one.m3u8"}],"advertisements":[]}"""
        assertEquals(1, PageMediaCatalog.fromJavascript(com.google.gson.Gson().toJson(json)).groups.size)
        assertTrue(PageMediaCatalog.fromJavascript("not json").groups.isEmpty())
    }

    @Test fun lateMasterCollapsesBothPreviouslyDetectedRenditions() {
        val one=video("https://cdn.test/one.m3u8")
        val two=video("https://cdn.test/two.m3u8")
        val master=VideoInfo(formats=VideFormatEntityList(listOf(
            VideoFormatEntity(url="https://cdn.test/one.m3u8"),
            VideoFormatEntity(url="https://cdn.test/two.m3u8"))))
        assertEquals(listOf(master),PageMediaCatalog().select(listOf(one,two,master)))
    }

    @Test fun legacyProbeFormatZeroStillRecognizesAnHlsUrl() {
        assertTrue(VideoFormatEntity(formatId="0",url="https://cdn.test/clip.m3u8?auth_key=x").isM3u8)
    }
}
