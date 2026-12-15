package com.myAllVideoBrowser.util

import org.junit.Assert.*
import org.junit.Test

class WindowPreviewOrderTest {
    @Test fun selectedOldWindowMovesToBottomWithoutChangingTheWindowList() {
        val pages = listOf("a", "b", "c")
        val order = WindowPreviewOrder()
        order.used("a", pages)
        assertEquals(listOf("b", "c", "a"), order.snapshot(pages))
        assertEquals(listOf("a", "b", "c"), pages)
        order.used("b", pages)
        assertEquals(listOf("c", "a", "b"), order.snapshot(pages))
    }

    @Test fun newWindowsAppendAndClosedWindowsNeverReturn() {
        val order = WindowPreviewOrder()
        order.used("a", listOf("a", "b"))
        assertEquals(listOf("b", "a", "new"), order.snapshot(listOf("a", "b", "new")))
        assertEquals(listOf("a", "new"), order.snapshot(listOf("a", "new")))
        order.used("b", listOf("a", "new"))
        assertEquals(listOf("a", "new"), order.snapshot(listOf("a", "new")))
    }

    @Test fun restoreKeepsUseOrderAndAppendsUnknownLiveWindows() {
        val order = WindowPreviewOrder()
        order.restore(listOf("gone", "c", "a", "c"), listOf("a", "b", "c"))
        assertEquals(listOf("c", "a", "b"), order.snapshot(listOf("a", "b", "c")))
        assertEquals(emptyList<String>(), order.snapshot(emptyList()))
    }
}
