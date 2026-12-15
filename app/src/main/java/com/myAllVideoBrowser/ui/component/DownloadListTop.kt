package com.myAllVideoBrowser.ui.component

import android.view.MotionEvent
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Keep an explicit entry at the combined list's start while its sections are being populated. */
class DownloadListTop(
    private val list: RecyclerView,
    private val active: () -> Boolean,
    private val expandHeader: () -> Unit,
) : AutoCloseable {
    private val adapter = requireNotNull(list.adapter)
    private var pending = false
    private var posted = false
    private var closed = false
    private val applyTop = object : Runnable {
        override fun run() {
            posted = false
            if (closed || !pending || !active()) return
            if (list.isComputingLayout) { dataChanged(); return }
            expandHeader()
            val manager = list.layoutManager as? LinearLayoutManager ?: return
            val first = manager.findViewByPosition(0)
            if (adapter.itemCount > 0 && (list.hasPendingAdapterUpdates() ||
                    manager.findFirstVisibleItemPosition() != 0 || first == null ||
                    manager.getDecoratedTop(first) != list.paddingTop)) {
                list.stopScroll()
                manager.scrollToPositionWithOffset(0, 0)
            }
        }
    }
    private val changes = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = dataChanged()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = dataChanged()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = dataChanged()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = dataChanged()
    }
    private val touch = object : RecyclerView.SimpleOnItemTouchListener() {
        override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) cancel()
            return false
        }
    }
    private val scroll = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState != RecyclerView.SCROLL_STATE_IDLE) cancel()
        }
    }

    init {
        adapter.registerAdapterDataObserver(changes)
        list.addOnItemTouchListener(touch)
        list.addOnScrollListener(scroll)
    }

    fun request() {
        if (closed) return
        pending = true
        dataChanged()
    }

    fun dataChanged() {
        if (closed || !pending || posted) return
        posted = true
        list.post(applyTop)
    }

    fun cancel() {
        pending = false
        posted = false
        list.removeCallbacks(applyTop)
    }

    override fun close() {
        if (closed) return
        closed = true
        cancel()
        adapter.unregisterAdapterDataObserver(changes)
        list.removeOnItemTouchListener(touch)
        list.removeOnScrollListener(scroll)
    }
}
