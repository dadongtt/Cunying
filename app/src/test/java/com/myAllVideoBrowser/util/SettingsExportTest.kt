package com.myAllVideoBrowser.util

import android.content.ContentResolver
import android.net.Uri
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelStore
import com.myAllVideoBrowser.R
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.myAllVideoBrowser.data.local.model.BookmarkBackup
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.data.repository.TopPagesRepository
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel
import com.myAllVideoBrowser.ui.main.settings.SettingsViewModel.ExportKind
import com.myAllVideoBrowser.ui.component.adapter.BookmarkRow
import com.myAllVideoBrowser.ui.component.adapter.bookmarkRows
import io.reactivex.rxjava3.core.Flowable
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SettingsExportTest {
    private val history = mock(HistoryRepository::class.java)
    private val bookmarks = mock(TopPagesRepository::class.java)
    private val resolver = mock(ContentResolver::class.java)
    private val target = mock(Uri::class.java)
    private val store = ViewModelStore()
    private lateinit var model: SettingsViewModel
    private val results = mutableListOf<SettingsViewModel.ExportResult>()
    private val resultObserver = Observer<SettingsViewModel.ExportResult> { results.add(it) }

    @Before fun setup() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        model = SettingsViewModel(mock(SharedPrefHelper::class.java), history, bookmarks)
        store.put("settings", model)
        model.exportResultEvent.observeForever(resultObserver)
    }

    @After fun cleanup() {
        model.exportResultEvent.removeObserver(resultObserver)
        store.clear()
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test fun clickingOnlyRequestsTheSavePickerAndCancellingDoesNotReadOrWriteData() {
        var histories = 0
        var savedBookmarks = 0
        val historyObserver = Observer<Unit> { histories++ }
        val bookmarksObserver = Observer<Unit> { savedBookmarks++ }
        model.exportHistoryEvent.observeForever(historyObserver)
        model.exportBookmarksEvent.observeForever(bookmarksObserver)
        try {
            model.exportHistory()
            model.exportHistory()
            model.exportBookmarks()
            assertEquals(1, histories)
            assertEquals(0, savedBookmarks)
            assertTrue(model.isExporting.get())
            assertNull(model.writeExport(ExportKind.HISTORY, null, resolver))
            assertFalse(model.isExporting.get())
            verifyNoInteractions(history, bookmarks, resolver)
            assertTrue(results.isEmpty())
            model.exportBookmarks()
            assertEquals(1, savedBookmarks)
            model.writeExport(ExportKind.BOOKMARKS, null, resolver)
        } finally {
            model.exportHistoryEvent.removeObserver(historyObserver)
            model.exportBookmarksEvent.removeObserver(bookmarksObserver)
        }
    }

    @Test fun chromeBookmarksUseTheAppendPathAndReportTheActualCount() = runBlocking {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
            <DL><p>
              <DT><H3 PERSONAL_TOOLBAR_FOLDER="true">书签栏</H3>
              <DL><p>
                <DT><H3>资料 / 参考</H3>
                <DL><p>
                    <DT><A HREF="https://example.org/?a=1&amp;b=2">中文 &amp; Title</A>
                </DL><p>
                <DT><A HREF="https://example.org/?a=1&amp;b=2">重复网址</A>
                <DT><H3>另一层</H3>
                <DL><p>
                    <DT><A HREF="https://example.com">Sibling</A>
                </DL><p>
              </DL><p>
              <DT><A HREF="javascript:void(0)">脚本</A>
              <DT><A HREF="http://example.net">Second site</A>
            </DL><p>
        """.trimIndent()
        `when`(resolver.openInputStream(target)).thenReturn(("\uFEFF" + html).byteInputStream())
        `when`(bookmarks.appendImportedBookmarks(anyList())).thenReturn(1)
        val imports = mutableListOf<SettingsViewModel.BookmarkImportResult>()
        val observer = Observer<SettingsViewModel.BookmarkImportResult> { imports.add(it) }
        model.importBookmarksEvent.observeForever(observer)
        try {
            model.importBookmarks(target, resolver).join()
            val write = mockingDetails(bookmarks).invocations.single()
            assertEquals("appendImportedBookmarks", write.method.name)
            val pages = write.getArgument<List<PageInfo>>(0)
            assertEquals(listOf("https://example.org/?a=1&b=2", "https://example.com", "http://example.net"), pages.map(PageInfo::link))
            assertEquals(listOf("中文 & Title", "Sibling", "Second site"), pages.map(PageInfo::name))
            assertEquals(listOf(listOf("书签栏", "资料 / 参考"), listOf("书签栏", "另一层"), null), pages.map(PageInfo::folderPath))
            assertTrue(pages.none { it.homeOrder != null })
            assertEquals(listOf(BookmarkRow.Folder("书签栏"), BookmarkRow.Link(pages[2])), bookmarkRows(pages, emptyList()))
            assertEquals(listOf(BookmarkRow.Folder("资料 / 参考"), BookmarkRow.Folder("另一层")), bookmarkRows(pages, listOf("书签栏")))
            assertEquals(listOf(BookmarkRow.Link(pages[0])), bookmarkRows(pages, listOf("书签栏", "资料 / 参考")))
            assertEquals(1, imports.single().count)
        } finally {
            model.importBookmarksEvent.removeObserver(observer)
        }
    }

    @Test fun appBackupKeepsTheOriginalJsonData() = runBlocking {
        val page = PageInfo(name = "收藏", link = "https://example.net/path", icon = "icon", order = 3)
        val folderPage = page.copy(link = "https://example.net/folder", folderPath = listOf("收藏栏", "资料"), homeOrder = 0)
        val rows = listOf(page, folderPage)
        `when`(resolver.openInputStream(target)).thenReturn(Gson().toJson(rows).byteInputStream())
        model.importBookmarks(target, resolver).join()
        val write = mockingDetails(bookmarks).invocations.single()
        assertEquals("restoreBookmarks", write.method.name)
        assertEquals(Gson().toJsonTree(rows), Gson().toJsonTree(write.getArgument<List<PageInfo>>(0)))
        val shortcut = write.getArgument<List<HomeShortcut>>(1).single()
        assertEquals(folderPage.link, shortcut.link)
        assertEquals(folderPage.name, shortcut.name)
        assertEquals(0, shortcut.position)
    }

    @Test fun normalHtmlReportsUnsupportedFormatWithoutChangingBookmarks() = runBlocking {
        `when`(resolver.openInputStream(target)).thenReturn("<html><a href='https://example.org'>Link</a></html>".byteInputStream())
        val imports = mutableListOf<SettingsViewModel.BookmarkImportResult>()
        val observer = Observer<SettingsViewModel.BookmarkImportResult> { imports.add(it) }
        model.importBookmarksEvent.observeForever(observer)
        try {
            model.importBookmarks(target, resolver).join()
            assertEquals(R.string.bookmarks_import_invalid_format, imports.single().error)
            verifyNoInteractions(bookmarks)
        } finally {
            model.importBookmarksEvent.removeObserver(observer)
        }
    }

    @Test fun historyUsesTheChosenDocumentAndRetainsTheImportableJsonFormat() = runBlocking {
        val rows = listOf(HistoryItem("history-id", "中文标题", "https://site.test/a", 12345, "https://site.test/icon"))
        `when`(history.getAllHistory()).thenReturn(Flowable.just(rows))
        var closed = false
        val output = object : ByteArrayOutputStream() { override fun close() { closed = true; super.close() } }
        `when`(resolver.openOutputStream(target, "wt")).thenReturn(output)
        model.exportHistory()
        model.writeExport(ExportKind.HISTORY, target, resolver)!!.join()
        val restored: List<HistoryItem> = Gson().fromJson(output.toString(Charsets.UTF_8), object : TypeToken<List<HistoryItem>>() {}.type)
        assertEquals(Gson().toJsonTree(rows), Gson().toJsonTree(restored))
        assertTrue(closed)
        assertFalse(model.isExporting.get())
        assertNull(results.single().error)
        verify(resolver).openOutputStream(target, "wt")
        verifyNoInteractions(bookmarks)
    }

    @Test fun appExportAndImportKeepHomeShortcutsIndependentOfBookmarks() = runBlocking {
        val rows = listOf(PageInfo(name = "收藏", link = "https://site.test/b", icon = "icon", order = 3))
        val shortcuts = listOf(
            HomeShortcut(name = "主页别名", link = "https://site.test/c", favicon = "https://site.test/icon", position = 0),
            HomeShortcut(name = "原网址", link = rows.single().link, position = 1),
        )
        val backup = BookmarkBackup(rows, shortcuts)
        `when`(bookmarks.getBookmarkBackup()).thenReturn(backup)
        val output = ByteArrayOutputStream()
        `when`(resolver.openOutputStream(target, "wt")).thenReturn(output)
        model.exportBookmarks()
        model.writeExport(ExportKind.BOOKMARKS, target, resolver)!!.join()
        val exported = Gson().fromJson(output.toString(Charsets.UTF_8), BookmarkBackup::class.java)
        assertEquals(Gson().toJsonTree(backup), Gson().toJsonTree(exported))
        `when`(resolver.openInputStream(target)).thenReturn(output.toByteArray().inputStream())
        model.importBookmarks(target, resolver).join()
        val write = mockingDetails(bookmarks).invocations.single { it.method.name == "restoreBookmarks" }
        assertEquals(Gson().toJsonTree(rows), Gson().toJsonTree(write.getArgument<List<PageInfo>>(0)))
        assertEquals(shortcuts, write.getArgument<List<HomeShortcut>>(1))
        assertEquals(ExportKind.BOOKMARKS, results.single().kind)
        assertNull(results.single().error)
        verifyNoInteractions(history)
    }

    @Test fun writeFailureReportsFailureAndAllowsAnotherSaveAttempt() = runBlocking {
        `when`(history.getAllHistory()).thenReturn(Flowable.just(emptyList()))
        `when`(resolver.openOutputStream(target, "wt")).thenReturn(object : OutputStream() {
            override fun write(value: Int) { throw IOException("storage full") }
        })
        model.exportHistory()
        model.writeExport(ExportKind.HISTORY, target, resolver)!!.join()
        assertNotNull(results.single().error)
        assertFalse(model.isExporting.get())
        `when`(resolver.openOutputStream(target, "wt")).thenReturn(ByteArrayOutputStream())
        model.exportHistory()
        model.writeExport(ExportKind.HISTORY, target, resolver)!!.join()
        assertEquals(2, results.size)
        assertNull(results.last().error)
    }

    @Test fun anActiveExportCannotBeStartedAgainByRepeatedCallbacks() = runBlocking {
        `when`(history.getAllHistory()).thenReturn(Flowable.just(emptyList()))
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        `when`(resolver.openOutputStream(target, "wt")).thenAnswer {
            started.countDown()
            check(finish.await(5, TimeUnit.SECONDS))
            ByteArrayOutputStream()
        }
        model.exportHistory()
        val job = model.writeExport(ExportKind.HISTORY, target, resolver)!!
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertNull(model.writeExport(ExportKind.HISTORY, target, resolver))
            model.exportBookmarks()
            verifyNoInteractions(bookmarks)
        } finally { finish.countDown(); job.join() }
        verify(resolver, times(1)).openOutputStream(target, "wt")
        assertEquals(1, results.size)
    }

    @Test fun unavailableSavePickerResetsTheBusyStateWithoutExporting() {
        model.exportHistory()
        model.exportPickerFailed(ExportKind.HISTORY, IllegalStateException("no document provider"))
        assertFalse(model.isExporting.get())
        assertNotNull(results.single().error)
        verifyNoInteractions(history, bookmarks, resolver)
    }
}
