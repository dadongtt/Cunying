package com.myAllVideoBrowser.util

import android.content.Context
import android.net.Uri
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.io.File

class Local4RegressionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun relativeAndProtocolRelativeImageAddressesResolveAgainstThePage() {
        assertEquals("https://example.org/images/a.jpg", ImageUrls.resolve("/images/a.jpg", "https://example.org/article/1"))
        assertEquals("https://cdn.example.org/a.jpg", ImageUrls.resolve("//cdn.example.org/a.jpg", "https://example.org/"))
        assertEquals("https://example.org/article/a.jpg?x=1&y=2", ImageUrls.resolve("a.jpg?x=1&amp;y=2", "https://example.org/article/1"))
    }
    @Test fun blobAndDataImageAddressesArePreservedForWebViewDecoding() {
        assertEquals("blob:https://example.org/id", ImageUrls.resolve("blob:https://example.org/id", "https://example.org/"))
        assertEquals("data:image/png;base64,abc", ImageUrls.resolve("data:image/png;base64,abc", "https://example.org/"))
    }
    @Test fun sourceDateDoesNotInventAMissingTime() {
        assertEquals("2026-11-03", PublicationDates.normalize("作者 · 2026年11月03日 · 分类"))
        assertEquals("2026-11-03", PublicationDates.normalize("2026 年 11 月 03 日"))
        assertEquals("2026-11-03 14:33:21", PublicationDates.normalize("2026-11-03T14:33:21+08:00"))
        assertEquals("2026-11-03 14:33", PublicationDates.normalize("2026-11-03 14:33"))
        assertEquals("", PublicationDates.normalize("暂无日期"))
        assertEquals("", PublicationDates.normalize("2026-02-30"))
    }
    @Test fun transportStreamNamedMp4RequiresRemuxButRealMp4DoesNot() {
        val stream = temporary.newFile("misnamed.mp4")
        val bytes = ByteArray(564)
        for (i in listOf(0, 188, 376)) bytes[i] = 0x47
        stream.writeBytes(bytes)
        assertTrue(MediaContainer.needsMp4Remux(stream))
        stream.writeBytes(byteArrayOf(0,0,0,24) + "ftypisom".toByteArray() + ByteArray(600))
        assertFalse(MediaContainer.needsMp4Remux(stream))
    }
    @Test fun deletedCompletedFileIsImmediatelyEligibleForDownloadAgain() {
        val file = temporary.newFile("finished.mp4").apply { writeBytes(ByteArray(16)) }
        val uri = mock(Uri::class.java)
        val context = mock(Context::class.java)
        `when`(uri.scheme).thenReturn("file")
        `when`(uri.path).thenReturn(file.path)
        assertTrue(MediaLibrary.exists(context, uri))
        assertTrue(file.delete())
        assertFalse(MediaLibrary.exists(context, uri))
    }
    @Test fun emptyOutputIsNotTreatedAsACompletedDownload() {
        val file = temporary.newFile("empty.mp4")
        val uri = mock(Uri::class.java)
        `when`(uri.scheme).thenReturn("file")
        `when`(uri.path).thenReturn(file.path)
        assertFalse(MediaLibrary.exists(mock(Context::class.java), uri))
    }
}
