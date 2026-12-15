package com.myAllVideoBrowser.util

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.*

class StorageLocationsPresetTest {
    private val context = mock(Context::class.java)
    private val resolver = mock(ContentResolver::class.java)
    private val preferences = mock(SharedPreferences::class.java)
    private val editor = mock(SharedPreferences.Editor::class.java)
    private val tree = mock(Uri::class.java)
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    @Before fun setup() {
        `when`(context.contentResolver).thenReturn(resolver)
        `when`(context.getSharedPreferences("media_destinations", Context.MODE_PRIVATE)).thenReturn(preferences)
        `when`(preferences.edit()).thenReturn(editor)
        `when`(tree.authority).thenReturn("com.android.externalstorage.documents")
        `when`(tree.toString()).thenReturn("granted folder URI")
    }

    @Test fun authorizedBaseFolderSetsThreeCategoriesInOneEdit() {
        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(tree) }.thenReturn("primary:002")
            assertTrue(StorageLocations.selectPreset(context, StorageLocations.VIDEO, tree))
        }
        val order = inOrder(resolver, editor)
        order.verify(resolver).takePersistableUriPermission(tree, flags)
        order.verify(editor).putString(StorageLocations.VIDEO, "granted folder URI")
        order.verify(editor).putString(StorageLocations.AUDIO, "granted folder URI")
        order.verify(editor).putString(StorageLocations.OTHER, "granted folder URI")
        order.verify(editor).apply()
        verifyNoMoreInteractions(editor)
    }

    @Test fun imagePresetRequiresItsOwnFolderAndOnlyUpdatesImages() {
        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(tree) }.thenReturn("primary:002")
            assertFalse(StorageLocations.selectPreset(context, StorageLocations.IMAGE, tree))
            verifyNoInteractions(resolver, editor)
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(tree) }.thenReturn("primary:002/图片")
            assertTrue(StorageLocations.selectPreset(context, StorageLocations.IMAGE, tree))
        }
        verify(resolver).takePersistableUriPermission(tree, flags)
        verify(editor).putString(StorageLocations.IMAGE, "granted folder URI")
        verify(editor).apply()
        verifyNoMoreInteractions(editor)
    }

    @Test fun failedPermissionDoesNotReplaceExistingDestinations() {
        doThrow(SecurityException("permission missing")).`when`(resolver).takePersistableUriPermission(tree, flags)
        mockStatic(DocumentsContract::class.java).use { documents ->
            documents.`when`<String> { DocumentsContract.getTreeDocumentId(tree) }.thenReturn("primary:002")
            assertThrows(SecurityException::class.java) {
                StorageLocations.selectPreset(context, StorageLocations.VIDEO, tree)
            }
        }
        verifyNoInteractions(editor)
    }
}
