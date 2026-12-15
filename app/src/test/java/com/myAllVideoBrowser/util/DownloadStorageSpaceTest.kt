package com.myAllVideoBrowser.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadStorageSpaceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun missingDestinationUsesExistingParentOnSameVolume() {
        val root = temporary.root.canonicalFile
        val target = File(root, "Download/SuperX")
        val available = FileUtil.getFreeDiskSpace(target, volumeFor = { "mounted" }) {
            if (it == root) 25_000_000L else null
        }
        assertEquals(25_000_000L, available)
    }

    @Test fun fallbackCannotCrossStorageVolume() {
        val root = temporary.root.canonicalFile
        val target = File(root, "removable/Download")
        val removable = File(root, "removable")
        val queried = mutableListOf<File>()
        val available = FileUtil.getFreeDiskSpace(target, volumeFor = {
            if (it == root) "internal" else "removable"
        }) {
            queried += it
            if (it == root) 25_000_000L else null
        }
        assertNull(available)
        assertEquals(listOf(target, removable), queried)
    }

    @Test fun unmountedOrInaccessibleStorageHasUnknownSpace() {
        val root = temporary.root.canonicalFile
        assertNull(FileUtil.getFreeDiskSpace(root, volumeFor = { null }) { 25_000_000L })

        val target = File(root, "restricted")
        val queried = mutableListOf<File>()
        val available = FileUtil.getFreeDiskSpace(target, volumeFor = { "mounted" }) {
            queried += it
            throw SecurityException("denied")
        }
        assertNull(available)
        assertEquals(listOf(target), queried)
    }

    @Test fun zeroBytesOnExistingDirectoryMeansFullStorage() {
        val root = temporary.root.canonicalFile
        val available = FileUtil.getFreeDiskSpace(root, volumeFor = { "mounted" }) { 0L }
        assertEquals(0L, available)
    }
}
