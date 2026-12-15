package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.myAllVideoBrowser.data.local.room.entity.VideoInfo
import com.myAllVideoBrowser.data.repository.ProgressRepository
import com.myAllVideoBrowser.ui.main.progress.ProgressViewModel
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.*
import java.io.File

class DownloadHistoryFileTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun renamedFileStillBlocksADuplicateButDeletingItAllowsANewDownload() {
        val context = mock(Context::class.java)
        val preferences = mock(SharedPreferences::class.java)
        val editor = mock(SharedPreferences.Editor::class.java)
        val stored = mutableMapOf<String, String>()
        `when`(context.getSharedPreferences("saved_media_library", 0)).thenReturn(preferences)
        `when`(preferences.all).thenAnswer { stored.toMap() }
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.putString(anyString(), anyString())).thenAnswer {
            stored[it.getArgument(0)] = it.getArgument(1); editor
        }
        `when`(editor.remove(anyString())).thenAnswer { stored.remove(it.getArgument<String>(0)); editor }
        val file = File(temporary.root, "article.mp4").apply { writeBytes(ByteArray(128)) }
        val renamed = File(temporary.root, "manual-title.mp4")
        val oldUri = mock(Uri::class.java)
        val newUri = mock(Uri::class.java)
        `when`(oldUri.scheme).thenReturn("file")
        `when`(oldUri.path).thenReturn(file.path)
        `when`(oldUri.toString()).thenReturn("file:${file.path}")
        `when`(newUri.scheme).thenReturn("file")
        `when`(newUri.path).thenReturn(renamed.path)
        `when`(newUri.toString()).thenReturn("file:${renamed.path}")
        mockStatic(ContextUtils::class.java).use { contexts ->
            contexts.`when`<Context> { ContextUtils.getApplicationContext() }.thenReturn(context)
            mockStatic(Uri::class.java).use { uris ->
                uris.`when`<Uri> { Uri.parse("file:${file.path}") }.thenReturn(oldUri)
                uris.`when`<Uri> { Uri.parse("file:${renamed.path}") }.thenReturn(newUri)
                val info = VideoInfo(title = "article", ext = "mp4",
                    downloadUrls = listOf(Request.Builder().url("https://test.local/video.mp4").build()))
                MediaLibrary.register("article.mp4", oldUri)
                DownloadHistory.record(info)
                val progress = ProgressViewModel(mock(ProgressRepository::class.java),
                    mock(SystemDownloadManager::class.java), mock(FileUtil::class.java))
                assertEquals(ProgressViewModel.DownloadState.COMPLETED, progress.downloadState(info))
                val newVideo = VideoInfo(title = "another video", ext = "mp4",
                    downloadUrls = listOf(Request.Builder().url("https://test.local/new.mp4").build()))
                assertEquals(ProgressViewModel.DownloadState.READY, progress.downloadState(newVideo))
                assertTrue(DownloadHistory.contains(info.copy(id = "new-task", title = "another-title")))
                assertTrue(file.renameTo(renamed))
                MediaLibrary.renamed(oldUri, newUri, "manual-title.mp4")
                assertTrue(DownloadHistory.contains(info))
                assertEquals(ProgressViewModel.DownloadState.COMPLETED, progress.downloadState(info))
                assertTrue(renamed.delete())
                MediaLibrary.invalidate(newUri)
                assertFalse(DownloadHistory.contains(info))
                assertEquals(ProgressViewModel.DownloadState.READY, progress.downloadState(info))
            }
        }
    }
}
