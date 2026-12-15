package com.myAllVideoBrowser.util

import android.content.Context
import android.content.SharedPreferences
import com.myAllVideoBrowser.util.downloaders.SystemDownloadManager
import com.myAllVideoBrowser.util.downloaders.generic_downloader.DownloadRunOwner
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.*
import java.io.File
import java.util.UUID

class DeferredDownloadStartTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = mock(Context::class.java)
    private val settings = mock(SharedPrefHelper::class.java)
    private val files = mock(FileUtil::class.java)
    private val ledger = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val cancelled = mock(SharedPreferences::class.java)
    private val waiting = mutableMapOf<String, Boolean>()
    private lateinit var manager: SystemDownloadManager
    private lateinit var directory: File
    private val id = UUID.randomUUID().toString()

    @Before fun setup() {
        directory = temporary.newFolder()
        `when`(files.tmpDir).thenReturn(directory)
        `when`(context.getSharedPreferences("deferred_download_starts", 0)).thenReturn(ledger)
        `when`(context.getSharedPreferences("cancelled_download_cleanup", 0)).thenReturn(cancelled)
        `when`(ledger.getBoolean(anyString(), anyBoolean())).thenAnswer { waiting[it.getArgument<String>(0)] ?: false }
        `when`(ledger.edit()).thenReturn(editor)
        `when`(editor.putBoolean(anyString(), anyBoolean())).thenAnswer {
            waiting[it.getArgument<String>(0)] = it.getArgument<Boolean>(1); editor
        }
        `when`(editor.remove(anyString())).thenAnswer { waiting.remove(it.getArgument<String>(0)); editor }
        File(directory, id + SystemDownloadManager.DOWNLOADING_EXT).createNewFile()
        DownloadRunOwner.reserve(id, "current")
        manager = SystemDownloadManager(settings, files)
    }

    @Test fun anActiveTaskCanWaitForServicePromotionAndClearItsDeferredIntent() {
        assertTrue(manager.deferServiceStart(context, id, "current"))
        assertTrue(DownloadStartDeferrals.contains(context, id))
        DownloadStartDeferrals.clear(context, id)
        assertFalse(DownloadStartDeferrals.contains(context, id))
    }

    @Test fun manualPauseAndQueuePausePreventAutomaticResurrection() {
        File(directory, id + SystemDownloadManager.DOWNLOADING_EXT).delete()
        assertFalse(manager.deferServiceStart(context, id, "current"))
        File(directory, id + SystemDownloadManager.DOWNLOADING_EXT).createNewFile()
        `when`(settings.isDownloadQueuePaused()).thenReturn(true)
        assertFalse(manager.deferServiceStart(context, id, "current"))
        assertFalse(DownloadStartDeferrals.contains(context, id))
    }

    @Test fun cancellationAndAnObsoleteWorkerCannotCreateADeferredDownload() {
        assertFalse(manager.deferServiceStart(context, id, "obsolete"))
        `when`(cancelled.contains(id)).thenReturn(true)
        assertFalse(manager.deferServiceStart(context, id, "current"))
        assertFalse(DownloadStartDeferrals.contains(context, id))
    }
}
