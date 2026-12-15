package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.local.room.entity.VideoFormatEntity
import com.myAllVideoBrowser.data.local.room.entity.VideFormatEntityList
import com.myAllVideoBrowser.data.repository.VideoRepository
import com.myAllVideoBrowser.data.repository.VideoRepositoryImpl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException
import java.util.concurrent.CancellationException

class VideoProbeFallbackTest {
    private fun video(url: String) = VideoInfo(formats=VideFormatEntityList(listOf(VideoFormatEntity(url=url))))

    @Test fun emptyFormatResultUsesTheOtherParser() {
        val native=video("https://cdn.test/one.m3u8")
        assertSame(native,VideoProbeFallback.resolve({VideoInfo()},{native}))
    }

    @Test fun failedParserUsesFallbackButSuccessfulParserDoesNotRepeatWork() {
        val valid=video("https://cdn.test/one.m3u8")
        assertSame(valid,VideoProbeFallback.resolve({throw IOException("timeout")},{valid}))
        assertSame(valid,VideoProbeFallback.resolve({valid},{error("Unnecessary second probe")}))
        assertNull(VideoProbeFallback.resolve({null},{VideoInfo()}))
    }

    @Test fun cancellationDoesNotStartAnotherNetworkProbe() {
        var cancelled=false
        assertNull(VideoProbeFallback.resolve({cancelled=true;null},{error("Canceled fallback")},{cancelled}))
    }

    @Test(expected=CancellationException::class) fun interruptionIsNotMistakenForAProbeFailure() {
        VideoProbeFallback.resolve({throw CancellationException()},{error("Canceled fallback")})
    }

    @Test fun invalidMetadataIsNotPermanentlyCached() {
        val request=Request.Builder().url("https://cdn.test/one.m3u8").build()
        val remote=mock(VideoRepository::class.java)
        val valid=video(request.url.toString())
        `when`(remote.getVideoInfo(request,true,false)).thenReturn(VideoInfo(),valid)
        val repository=VideoRepositoryImpl(remote)
        assertNull(repository.getVideoInfo(request,true,false))
        assertSame(valid,repository.getVideoInfo(request,true,false))
        assertSame(valid,repository.getVideoInfo(request,true,false))
        verify(remote,times(2)).getVideoInfo(request,true,false)
    }

    @Test fun previouslyCachedEmptyMetadataIsBypassedForBothParsers() {
        val request=Request.Builder().url("https://cdn.test/one.m3u8").build()
        val remote=mock(VideoRepository::class.java)
        val valid=video(request.url.toString())
        `when`(remote.getVideoInfo(request,true,false)).thenReturn(valid)
        `when`(remote.getVideoInfoBySuperXDetector(request,true,false,false)).thenReturn(valid)
        val repository=VideoRepositoryImpl(remote)
        repository.cachedVideos[request.url.toString()]=VideoInfo()
        repository.cachedVideosFfmpeg[request.url.toString()]=VideoInfo()
        assertSame(valid,repository.getVideoInfo(request,true,false))
        assertSame(valid,repository.getVideoInfoBySuperXDetector(request,true,false,false))
    }

    @Test fun oneIncompleteProbeAmongTenDoesNotTurnThePageIntoNineItems() {
        val groups=(1..10).map { i -> PageMediaCatalog.Group(listOf("https://cdn.test/$i.m3u8"),"https://cdn.test/$i.m3u8") }
        var fallbacks=0
        val detected=groups.mapIndexed { i,g ->
            VideoProbeFallback.resolve({if(i==9) VideoInfo() else video(g.preferredUrl)},
                {fallbacks++;video(g.preferredUrl)})!!
        }
        assertEquals(10,PageMediaCatalog(groups).select(detected).size)
        assertEquals(1,fallbacks)
    }
}
