package com.myAllVideoBrowser.util

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*

class StorageLocationsRetryTest {
    private val context = mock(Context::class.java)
    private val resolver = mock(ContentResolver::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val library = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val tree = mock(Uri::class.java)
    private val children = mock(Uri::class.java)
    private val pending = mock(Uri::class.java)
    private val cursor = mock(Cursor::class.java)
    private val taskId = "interrupted-export"
    private val pendingKey = "saving:$taskId"
    private val uriText = "content://test/document/partial"

    @Before fun setup() {
        `when`(context.contentResolver).thenReturn(resolver)
        `when`(context.getSharedPreferences("media_destinations", 0)).thenReturn(preferences)
        `when`(context.getSharedPreferences("saved_media_library", 0)).thenReturn(library)
        `when`(library.all).thenReturn(emptyMap<String, Any>())
        `when`(preferences.edit()).thenReturn(editor)
        `when`(editor.remove(pendingKey)).thenReturn(editor)
        `when`(resolver.query(pending, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null))
            .thenReturn(cursor)
        `when`(cursor.moveToFirst()).thenReturn(true)
    }

    @Test fun interruptedDocumentIsDeletedBeforeClearingItsRecord() {
        withInterruptedSave(true) {
            StorageLocations.discardInterruptedSave(context, taskId)
            verify(editor).remove(pendingKey)
            verify(editor).apply()
        }
    }

    @Test fun failedDeletionRetainsTheRecordForTheNextRetry() {
        withInterruptedSave(false) {
            assertEquals("上次未保存完的文件删除失败", assertThrows(IllegalStateException::class.java) {
                StorageLocations.discardInterruptedSave(context, taskId)
            }.message)
            verifyNoInteractions(editor)
        }
    }

    @Test fun untrackedSameNameIsNotDeletedOrOverwritten() {
        val listing = mock(Cursor::class.java)
        val name = "same.mp4"
        `when`(resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)).thenReturn(listing)
        `when`(listing.moveToNext()).thenReturn(true)
        `when`(listing.getString(0)).thenReturn("existing")
        `when`(listing.getString(1)).thenReturn(name)
        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(tree) }.thenReturn("folder")
            documents.`when`<Uri> { DocumentsContract.buildChildDocumentsUriUsingTree(tree, "folder") }.thenReturn(children)
            documents.`when`<Uri> { DocumentsContract.buildDocumentUriUsingTree(tree, "existing") }.thenReturn(pending)
            assertEquals("保存目录中已存在同名文件", assertThrows(IllegalStateException::class.java) {
                StorageLocations.saveDownload(context, tree, name, "video/mp4", byteArrayOf(1).inputStream(), taskId)
            }.message)
            documents.verify { DocumentsContract.getTreeDocumentId(tree) }
            documents.verify { DocumentsContract.buildChildDocumentsUriUsingTree(tree, "folder") }
            documents.verify { DocumentsContract.buildDocumentUriUsingTree(tree, "existing") }
            documents.verifyNoMoreInteractions()
            verifyNoInteractions(editor)
        }
    }

    private fun withInterruptedSave(deleted: Boolean, action: () -> Unit) {
        `when`(preferences.getString(pendingKey, null)).thenReturn(uriText)
        mockStatic(ContextUtils::class.java).use { contexts ->
            contexts.`when`<Context> { ContextUtils.getApplicationContext() }.thenReturn(context)
            mockStatic(Uri::class.java).use { uris ->
                uris.`when`<Uri> { Uri.parse(uriText) }.thenReturn(pending)
                mockStatic(DocumentsContract::class.java).use { documents ->
                    documents.`when`<Boolean> { DocumentsContract.deleteDocument(resolver, pending) }.thenReturn(deleted)
                    action()
                    documents.verify { DocumentsContract.deleteDocument(resolver, pending) }
                    documents.verifyNoMoreInteractions()
                }
            }
        }
    }
}
