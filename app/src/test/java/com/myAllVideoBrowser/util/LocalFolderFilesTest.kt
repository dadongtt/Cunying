package com.myAllVideoBrowser.util

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import com.myAllVideoBrowser.ui.main.video.VideoViewModel.Companion.canReuseDirectoryScan
import com.myAllVideoBrowser.util.downloaders.DownloadKind
import com.myAllVideoBrowser.util.downloaders.DownloadKind.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

class LocalFolderFilesTest {
    @Test fun onlyRecentCompletedScansCanBeReused() {
        assertFalse(canReuseDirectoryScan(null, 15_000))
        assertFalse(canReuseDirectoryScan(5000, 4999))
        assertTrue(canReuseDirectoryScan(5000, 5000))
        assertTrue(canReuseDirectoryScan(5000, 14_999))
        assertFalse(canReuseDirectoryScan(5000, 15_000))
    }

    @Test fun aProviderFailureDoesNotCountAsACompletedScanOrAsADeletedFile() = runBlocking {
        val name = "content://media/video/5"
        val uri = mock(Uri::class.java)
        val context = mock(Context::class.java)
        val resolver = mock(ContentResolver::class.java)
        val emptyResult = mock(Cursor::class.java)
        `when`(uri.scheme).thenReturn("content")
        `when`(context.contentResolver).thenReturn(resolver)
        `when`(resolver.query(eq(uri), any(), isNull(), isNull(), isNull())).thenReturn(null, emptyResult)
        val entries = listOf(MediaLibrary.Entry(uri = name))
        mockStatic(Uri::class.java).use { uris ->
            uris.`when`<Uri> { Uri.parse(name) }.thenReturn(uri)
            mockStatic(DocumentsContract::class.java).use {
                val unavailable = VideoLibraryScanner.scan(context, entries, emptyMap())
                assertFalse(unavailable.complete)
                assertTrue(unavailable.missing.isEmpty())

                val deleted = VideoLibraryScanner.scan(context, entries, emptyMap())
                assertTrue(deleted.complete)
                assertEquals(setOf(name), deleted.missing)
            }
        }
    }

    @Test fun sharedVideoAndAudioFolderStillUsesFileKind() {
        val allowed = setOf(VIDEO, AUDIO)
        assertEquals(VIDEO, LocalFolderFiles.kind("clip.MKV", "application/octet-stream", allowed))
        assertEquals(AUDIO, LocalFolderFiles.kind("audio", "audio/flac", allowed))
        assertNull(LocalFolderFiles.kind("cover.jpg", "image/jpeg", allowed))
        assertEquals(IMAGE, LocalFolderFiles.kind("cover.jpg", "", setOf(IMAGE)))
    }

    @Test fun unknownAndExtensionlessFilesBelongOnlyInOtherFolder() {
        for (name in listOf("invoice.pdf", "backup.zip", "README", "file.unknown")) {
            assertEquals(OTHER, LocalFolderFiles.kind(name, "", setOf(OTHER)))
            assertNull(LocalFolderFiles.kind(name, "", setOf(VIDEO, AUDIO, IMAGE)))
        }
        assertNull(LocalFolderFiles.kind("video.mp4", "", setOf(OTHER)))
    }

    @Test fun hiddenAndPartialFilesAreExcludedEvenWithARecognizedMimeType() {
        for (name in listOf(".cover.png", ".nomedia", "clip.mp4.PART", "clip.part.validator",
            "clip.part.replacement", "clip.crdownload", "clip.tmp")) {
            assertNull(LocalFolderFiles.kind(name, "video/mp4", DownloadKind.entries.toSet()))
        }
    }

    @Test fun externalStorageDocumentIdsIdentifyTrashWithAnUnchangedDisplayName() {
        val authority = "com.android.externalstorage.documents"
        val trashedVideo = "primary:002/.trashed-1799415716-clip.mp4"
        assertTrue(LocalFolderFiles.isTrashedDocument(authority, trashedVideo))
        assertTrue(LocalFolderFiles.isTrashedDocument(authority, "primary:002/图片/.trashed-1799415716-cover.jpg"))
        assertFalse(LocalFolderFiles.isTrashedDocument(authority, "primary:002/clip.mp4"))
        assertFalse(LocalFolderFiles.isTrashedDocument(authority, "primary:002/clip.trashed-1799415716-copy.mp4"))
        assertFalse(LocalFolderFiles.isTrashedDocument("test.other.documents", trashedVideo))
    }

    @Test fun initialDirectoryUsesModificationDates() {
        val files = mapOf("old" to 3L, "recent" to 12L, "unknown" to 0L)
        assertEquals(files, LocalFolderFiles.listedTimes(null, files, 400L))
    }

    @Test fun olderFileCopiedLaterAppearsNewAndKeepsItsListingTime() {
        val first = LocalFolderFiles.listedTimes(emptyMap(), mapOf("copied" to 3L), 400L)
        assertEquals(mapOf("copied" to 400L), first)
        assertEquals(first, LocalFolderFiles.listedTimes(first, mapOf("copied" to 22L), 900L))
    }

    @Test fun absentFilesDropOutOfTheOrderSnapshot() {
        val previous = mapOf("gone" to 100L, "kept" to 200L)
        val next = LocalFolderFiles.listedTimes(previous, mapOf("kept" to 5L, "new" to 2L), 900L)
        assertEquals(mapOf("kept" to 200L, "new" to 900L), next)
    }

    @Test fun fileIdentityIncludesItsDirectoryAndProvider() {
        val authority = "com.android.externalstorage.documents"
        val first = LocalFolderFiles.documentKey(authority, "primary:002/clip.mp4")
        assertEquals("file:/storage/emulated/0/002/clip.mp4", first)
        assertNotEquals(first, LocalFolderFiles.documentKey(authority, "primary:003/clip.mp4"))
        assertNotEquals(first, LocalFolderFiles.documentKey("test.other.documents", "primary:002/clip.mp4"))
    }
}
