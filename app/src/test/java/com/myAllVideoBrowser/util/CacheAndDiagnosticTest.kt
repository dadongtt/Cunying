package com.myAllVideoBrowser.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.lifecycle.ViewModelStore
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.data.repository.HistoryRepository
import com.myAllVideoBrowser.ui.main.history.HistoryViewModel
import kotlinx.coroutines.runBlocking

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

class CacheAndDiagnosticTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun historyCleanupReportsDeletionFailureAndKeepsTheDisplayedHistory() = runBlocking {
        val repository = mock(HistoryRepository::class.java)
        doThrow(IllegalStateException("test deletion failure")).`when`(repository).deleteAllHistory()
        val model = HistoryViewModel(repository)
        val store = ViewModelStore()
        store.put("history", model)
        try {
            val item = HistoryItem(url = "https://example.test/")
            model.historyItems.set(listOf(item))
            model.searchHistoryItems.set(listOf(item))

            val error = runCatching { model.clearHistory() }.exceptionOrNull()

            assertEquals("test deletion failure", error?.message)
            assertEquals(listOf(item), model.historyItems.get())
            assertEquals(listOf(item), model.searchHistoryItems.get())
            assertEquals(false, model.isLoadingHistory.get())
        } finally {
            store.clear()
        }
    }

    @Test fun oldLogEntriesExpireEvenWhenTheSameFileWasRecentlyUpdated() {
        val text = "2026-10-01 10:00:00.000 [错误] old\nold continuation\n" +
            "2026-11-05 10:00:00.000 [错误] current\ncurrent continuation\n"
        val kept = DiagnosticLog.recentEntries(text, "2026-10-29 10:00:00.000")
        assertFalse(kept.contains("old"))
        assertTrue(kept.contains("current continuation"))
    }
    @Test fun cleaningCannotEscapeTheTemporaryRoot() {
        val root = folder.newFolder("cache")
        val task = File(root, "task").apply { mkdirs() }
        File(task, "a.part").writeText("1234")
        val outside = folder.newFile("saved.mp4").apply { writeText("keep") }
        assertEquals(0L, CacheFileSafety.remove(root, File(root, "../saved.mp4")))
        assertTrue(outside.exists())
        assertEquals(4L, CacheFileSafety.remove(root, task))
        assertFalse(task.exists())
        assertEquals(0L, CacheFileSafety.remove(root, root))
        assertTrue(root.exists())
    }
    @Test fun pausedOrFailedMetadataProtectsEvenOldFragments() {
        val now = 10L * 86400000
        assertFalse(CacheFileSafety.orphan(true, false, 0, now))
        assertFalse(CacheFileSafety.orphan(false, true, 0, now))
        assertFalse(CacheFileSafety.orphan(false, false, now - 1000, now))
        assertTrue(CacheFileSafety.orphan(false, false, 0, now))
    }

    @Test fun parserCleanupKeepsActiveCopiesAndOtherFiles() {
        val root = folder.newFolder("parser")
        val old = YtDlpCookieCache(root).create("cookies.db").apply { writeText("old copy") }
        val cache = YtDlpCookieCache(root)
        val active = cache.create("cookies.txt").apply { writeText("active copy") }
        val oldDirectory = checkNotNull(old.parentFile)
        val activeDirectory = checkNotNull(active.parentFile)
        val saved = folder.newFile("saved.mp4").apply { writeText("keep") }
        val unknown = File(root, "unknown").apply { mkdir() }
        val now = System.currentTimeMillis()
        for (directory in listOf(oldDirectory, activeDirectory, unknown)) {
            assertTrue(directory.setLastModified(now - 2 * 86400000L))
        }

        assertEquals(old.length() + active.length(), cache.sizeBytes())
        cache.cleanExpired(now)
        assertFalse(oldDirectory.exists())
        assertTrue(active.exists())
        assertTrue(saved.exists())
        assertTrue(unknown.exists())

        cache.release(active)
        assertFalse(activeDirectory.exists())
    }
    @Test fun diagnosticRedactionKeepsArticlePathsAndHidesCredentials() {
        val raw = "https://user:private@cdn.test/private/path/index.m3u8?token=signaturevalue&password=urlpassword&page=2\n" +
            "Cookie: SESSION=privatecookie\nAuthorization: Bearer privatetoken\n" +
            "password=privatepassword\n/storage/emulated/0/Downloads/private.mp4"
        val safe = DiagnosticRedactor.redact(raw)
        listOf("user:private", "urlpassword", "privatecookie", "privatetoken", "privatepassword", "private.mp4")
            .forEach { assertFalse(it, safe.contains(it)) }
        assertTrue(safe.contains("cdn.test/private/path/index.m3u8?token=signaturevalue&password=[已隐藏]&page=2"))
        assertEquals(safe, DiagnosticRedactor.redact(safe))
    }
    @Test fun zipHasFixedEntriesAndSanitizesLogs() {
        val bytes = ByteArrayOutputStream()
        val url = "https://site.test/articles/7?view=grid&sort=new"
        DiagnosticBundle.write(bytes, mapOf("version" to "local.14"), emptyList(), "page=$url\nCookie: privatecookie")
        val entries = mutableMapOf<String, String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8) }
        }
        assertEquals(setOf("说明.txt", "environment.json", "tasks.json", "logs/recent.log"), entries.keys)
        assertFalse(entries.getValue("logs/recent.log").contains("privatecookie"))
        assertTrue(entries.getValue("logs/recent.log").contains(url))
        assertTrue(entries.getValue("environment.json").contains("local.14"))
    }

    @Test fun processExitHistoryUsesOwnPackageAndExportsOnlySelectedFields() {
        val context = mock(Context::class.java)
        val manager = mock(ActivityManager::class.java)
        val exit = mock(ApplicationExitInfo::class.java)
        `when`(context.getSystemService(ActivityManager::class.java)).thenReturn(manager)
        `when`(context.packageName).thenReturn("com.test.browser")
        `when`(manager.getHistoricalProcessExitReasons("com.test.browser", 0, 12)).thenReturn(listOf(exit))
        `when`(exit.processName).thenReturn("com.test.browser")
        `when`(exit.pid).thenReturn(3456)
        `when`(exit.timestamp).thenReturn(1795791025000L)
        `when`(exit.reason).thenReturn(ApplicationExitInfo.REASON_ANR)
        `when`(exit.rss).thenReturn(12450L)

        val history = DiagnosticBundle.processExitHistory(context)
        val record = (history["records"] as List<*>).single() as Map<*, *>
        assertEquals("ok", history["status"])
        assertEquals("com.test.browser", record["process"])
        assertEquals(3456, record["pid"])
        assertEquals(1795791025000L, record["timestampMs"])
        assertEquals("ANR", record["reason"])
        assertEquals(ApplicationExitInfo.REASON_ANR, record["reasonCode"])
        assertEquals(12450L, record["lastRssKb"])
        assertEquals(null, record["lastPssKb"])
        verify(exit, never()).description
        verify(exit, never()).traceInputStream
    }

    @Test fun unavailableExitHistoryCanStillBeExported() {
        val context = mock(Context::class.java)
        val manager = mock(ActivityManager::class.java)
        `when`(context.getSystemService(ActivityManager::class.java)).thenReturn(manager)
        `when`(context.packageName).thenReturn("com.test.browser")
        `when`(manager.getHistoricalProcessExitReasons("com.test.browser", 0, 12))
            .thenThrow(SecurityException("Unavailable"))

        assertEquals(
            mapOf("status" to "unavailable", "records" to emptyList<Any>()),
            DiagnosticBundle.processExitHistory(context),
        )
    }

    @Test fun exportKeepsTheBeginningAndMiddleOfBothRetainedLogFiles() {
        val directory = folder.newFolder("logs")
        val marker = "2026-11-07 11:00:00.000 [信息] "
        val padding = (1..6000).joinToString("\n") { marker + "retained record $it " + "x".repeat(20) }
        File(directory, "previous.log").writeText(marker + "previous-start\n" + padding + "\n" + marker + "previous-end")
        File(directory, "current.log").writeText(marker + "current-start\n" + padding + "\n" + marker + "current-end")
        val text = DiagnosticLog.retainedText(directory)
        val output = ByteArrayOutputStream()
        DiagnosticBundle.write(output, emptyMap(), emptyList(), text)
        var exported = ""
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "logs/recent.log") exported = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        for (key in listOf("previous-start", "previous-end", "current-start", "current-end", "retained record 3000"))
            assertTrue(key, exported.contains(key))
        assertTrue(exported.contains("[诊断范围]"))
        assertTrue(exported.length > 512 * 1024)
    }
}
