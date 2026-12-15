package com.myAllVideoBrowser.util

import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.myAllVideoBrowser.ui.component.DownloadListTop
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.*

class DownloadListTopTest {
    private val list = mock(RecyclerView::class.java)
    private val adapter = mock(RecyclerView.Adapter::class.java)
    private val layout = mock(LinearLayoutManager::class.java)
    private val first = mock(View::class.java)
    private val queued = mutableListOf<Runnable>()
    private var active = true
    private var position = 8
    private var updates = false
    private var expanded = 0
    private lateinit var top: DownloadListTop
    private lateinit var changes: RecyclerView.AdapterDataObserver
    private lateinit var touch: RecyclerView.OnItemTouchListener
    private lateinit var scroll: RecyclerView.OnScrollListener

    @Before fun setup() {
        `when`(list.adapter).thenReturn(adapter)
        `when`(list.layoutManager).thenReturn(layout)
        `when`(adapter.itemCount).thenReturn(30)
        `when`(layout.findFirstVisibleItemPosition()).thenAnswer { position }
        `when`(layout.findViewByPosition(0)).thenReturn(first)
        `when`(list.hasPendingAdapterUpdates()).thenAnswer { updates }
        `when`(list.post(any(Runnable::class.java))).thenAnswer { queued.add(it.getArgument(0)); true }
        `when`(list.removeCallbacks(any(Runnable::class.java))).thenAnswer { queued.remove(it.getArgument<Runnable>(0)); true }
        doAnswer { position = 0; updates = false; null }.`when`(layout).scrollToPositionWithOffset(anyInt(), anyInt())
        top = DownloadListTop(list, { active }, { expanded++ })
        val observer = ArgumentCaptor.forClass(RecyclerView.AdapterDataObserver::class.java)
        verify(adapter).registerAdapterDataObserver(observer.capture())
        changes = observer.value
        val touchCaptor = ArgumentCaptor.forClass(RecyclerView.OnItemTouchListener::class.java)
        verify(list).addOnItemTouchListener(touchCaptor.capture())
        touch = touchCaptor.value
        val scrollCaptor = ArgumentCaptor.forClass(RecyclerView.OnScrollListener::class.java)
        verify(list).addOnScrollListener(scrollCaptor.capture())
        scroll = scrollCaptor.value
    }

    @After fun cleanup() { top.close() }
    private fun drain() { val work = queued.toList(); queued.clear(); work.forEach { it.run() } }

    @Test fun entryBeforeResumeWaitsForTheVisibleCombinedListAndHandlesLateTaskInsertion() {
        active = false
        top.request()
        drain()
        verify(layout, never()).scrollToPositionWithOffset(anyInt(), anyInt())
        // Resume populates the queue, then asks to apply the still-pending entry request.
        active = true
        top.dataChanged()
        drain()
        assertEquals(0, position)
        assertEquals(1, expanded)
        // A late "downloading" header and task batch must not preserve the old video anchor.
        position = 5
        updates = true
        changes.onItemRangeInserted(0, 5)
        drain()
        assertEquals(0, position)
        verify(layout, times(2)).scrollToPositionWithOffset(0, 0)
    }

    @Test fun pendingAdapterUpdatesRequireAnExplicitTopEvenIfTheOldLayoutStillReportsZero() {
        position = 0
        updates = true
        top.request()
        drain()
        verify(layout).scrollToPositionWithOffset(0, 0)
        clearInvocations(layout)
        changes.onItemRangeChanged(0, 1)
        assertTrue(queued.isEmpty())
        top.dataChanged()
        drain()
        verify(layout, never()).scrollToPositionWithOffset(anyInt(), anyInt())
    }

    @Test fun emptyListRetainsTheEntryRequestUntilItsFirstSectionsArrive() {
        `when`(adapter.itemCount).thenReturn(0)
        top.request()
        drain()
        verify(layout, never()).scrollToPositionWithOffset(anyInt(), anyInt())
        `when`(adapter.itemCount).thenReturn(4)
        changes.onItemRangeInserted(0, 4)
        drain()
        verify(layout).scrollToPositionWithOffset(0, 0)
    }

    @Test fun manySectionNotificationsUseOnePostedAction() {
        top.request()
        repeat(100) { changes.onItemRangeInserted(0, 1) }
        assertEquals(1, queued.size)
        drain()
        verify(layout, times(1)).scrollToPositionWithOffset(0, 0)
    }

    @Test fun userTouchCancelsThePendingAnchorWithoutInterceptingTheGesture() {
        top.request()
        val stale = queued.single()
        val event = mock(MotionEvent::class.java)
        `when`(event.actionMasked).thenReturn(MotionEvent.ACTION_DOWN)
        assertFalse(touch.onInterceptTouchEvent(list, event))
        assertTrue(queued.isEmpty())
        stale.run()
        changes.onItemRangeInserted(0, 2)
        assertTrue(queued.isEmpty())
        verify(layout, never()).scrollToPositionWithOffset(anyInt(), anyInt())
        top.request()
        drain()
        verify(layout).scrollToPositionWithOffset(0, 0)
    }

    @Test fun manualOrAccessibilityScrollingPreventsLaterUpdatesFromJumpingBack() {
        top.request()
        drain()
        scroll.onScrollStateChanged(list, RecyclerView.SCROLL_STATE_SETTLING)
        position = 12
        changes.onChanged()
        top.dataChanged()
        assertTrue(queued.isEmpty())
        assertEquals(12, position)
    }

    @Test fun leavingOrDestroyingThePageDiscardsCallbacksAndDoesNotResetAPlayerReturn() {
        top.request()
        val stale = queued.single()
        top.cancel()
        active = false
        stale.run()
        active = true
        top.dataChanged()
        assertTrue(queued.isEmpty())
        verify(layout, never()).scrollToPositionWithOffset(anyInt(), anyInt())
        top.request()
        top.close()
        stale.run()
        changes.onChanged()
        assertTrue(queued.isEmpty())
        verify(adapter).unregisterAdapterDataObserver(changes)
        verify(list).removeOnItemTouchListener(touch)
        verify(list).removeOnScrollListener(scroll)
    }
}
