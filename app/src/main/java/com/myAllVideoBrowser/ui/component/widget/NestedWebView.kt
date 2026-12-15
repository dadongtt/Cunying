package com.myAllVideoBrowser.ui.component.widget

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import androidx.core.view.NestedScrollingChild3
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import com.myAllVideoBrowser.util.HistorySwipeGesture

class NestedWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr), NestedScrollingChild3 {

    private val childHelper = NestedScrollingChildHelper(this)
    private val scrollOffset = IntArray(2)
    private val scrollConsumed = IntArray(2)
    private val toolbarGesture = com.myAllVideoBrowser.util.ToolbarScrollGesture(24 * resources.displayMetrics.density)
    private val finger = com.myAllVideoBrowser.util.FingerScrollCoordinates()
    private var multiplePointers = false
    var canScrollToolbarBy: ((Int) -> Boolean)? = null
    var onHistorySwipe: ((Int) -> Unit)? = null
    var onPullRefresh: (() -> Unit)? = null
    var onPullProgress: ((Float) -> Unit)? = null
    var canPullRefresh: (() -> Boolean)? = null
    var onScrollMetricsChanged: (() -> Unit)? = null
    var onUserInteraction: (() -> Unit)? = null
    private val pullRefresh = com.myAllVideoBrowser.util.PullRefreshGesture(
        ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        72f * resources.displayMetrics.density
    )
    private var pullOwned = false
    fun pageScrollRange() = computeVerticalScrollRange().coerceAtLeast(height)
    fun pageScrollExtent() = computeVerticalScrollExtent().coerceAtLeast(1)
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt); onScrollMetricsChanged?.invoke()
    }
    private fun handlePullRefresh(event: MotionEvent): Boolean {
        if (onPullRefresh == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pullOwned = false
                pullRefresh.start(event.rawX, event.rawY, !canScrollVertically(-1) && canPullRefresh?.invoke() != false)
            }
            MotionEvent.ACTION_MOVE -> {
                val claimed = pullRefresh.move(event.rawX, event.rawY, !canScrollVertically(-1), event.pointerCount, ::checkGestureTarget)
                if (claimed && !pullOwned) {
                    pullOwned = true
                    cancelWebTouch(event)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (pullOwned) onPullProgress?.invoke(pullRefresh.progress)
            }
            MotionEvent.ACTION_UP -> {
                val owned = pullOwned || gestureTargetAllowed && url == gestureStartUrl &&
                    pullRefresh.move(event.rawX, event.rawY, !canScrollVertically(-1), event.pointerCount) { true }
                val refresh = pullRefresh.release(event.rawY) && canPullRefresh?.invoke() != false
                if (owned && !pullOwned) cancelWebTouch(event)
                pullOwned = false
                if (refresh) onPullRefresh?.invoke() else onPullProgress?.invoke(0f)
                return owned
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                pullRefresh.cancel(); onPullProgress?.invoke(0f)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) { val owned = pullOwned; pullOwned = false; return owned }
            }
        }
        return pullOwned
    }
    var canNavigateHistory: ((Int) -> Boolean)? = null
    private fun historyAvailable(offset: Int): Boolean = canNavigateHistory?.invoke(offset)
        ?: if (offset < 0) canGoBack() else canGoForward()
    private val historySwipe = HistorySwipeGesture(ViewConfiguration.get(context).scaledTouchSlop * 1.5f,
        96 * resources.displayMetrics.density)
    private var gestureToken = 0L
    private var gestureTargetChecked = false
    private var gestureTargetAllowed = false
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var historySwipeOwned = false
    private var gestureStartUrl: String? = null

    private fun checkGestureTarget(): Boolean {
        if (!gestureTargetChecked && width > 0 && url == gestureStartUrl) {
            gestureTargetChecked = true
            val token = gestureToken
            evaluateJavascript(HistorySwipeGesture.targetGuardScript(gestureStartX, gestureStartY, width)) {
                if (token == gestureToken && url == gestureStartUrl) gestureTargetAllowed = it == "false"
            }
        }
        return gestureTargetAllowed && url == gestureStartUrl
    }

    private fun cancelWebTouch(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event)
        cancel.action = MotionEvent.ACTION_CANCEL
        try { super.onTouchEvent(cancel) } finally { cancel.recycle() }
        stopNestedScroll(ViewCompat.TYPE_TOUCH)
    }

    private fun handleHistorySwipe(event: MotionEvent): Boolean {
        if (onHistorySwipe == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                historySwipeOwned = false
                historySwipe.start(event.x,event.y,event.eventTime)
                // Nested scrolling still handles vertical app-bar movement; the old outer horizontal
                // drawer/pager must not claim this same touch stream.
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> historySwipe.cancel()
            MotionEvent.ACTION_MOVE -> {
                val claimed=historySwipe.move(event.x,event.y,event.eventTime,event.pointerCount,
                    ::checkGestureTarget, ::historyAvailable)
                if(historySwipe.vertical) parent?.requestDisallowInterceptTouchEvent(true)
                if(claimed && !historySwipeOwned) {
                    historySwipeOwned=true
                    cancelWebTouch(event)
                }
                if(historySwipeOwned)return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!historySwipeOwned && gestureTargetAllowed && url == gestureStartUrl &&
                    historySwipe.move(event.x, event.y, event.eventTime, event.pointerCount, { true }, ::historyAvailable)) {
                    historySwipeOwned = true
                    cancelWebTouch(event)
                }
                val offset=historySwipe.end(event.x,event.y,event.eventTime)
                if(historySwipeOwned) {
                    historySwipeOwned=false
                    if(url==gestureStartUrl && offset != null && historyAvailable(offset)) {
                        onHistorySwipe?.invoke(offset)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                historySwipe.cancel()
                parent?.requestDisallowInterceptTouchEvent(false)
                if(historySwipeOwned){historySwipeOwned=false;return true}
            }
        }
        return historySwipeOwned
    }

    init {
        isNestedScrollingEnabled = true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                gestureToken++
                gestureTargetChecked = false
                gestureTargetAllowed = false
                gestureStartX = event.x
                gestureStartY = event.y
                gestureStartUrl = url
                multiplePointers = false
                onUserInteraction?.invoke()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiplePointers = true
                gestureToken++
                gestureTargetChecked = true
                gestureTargetAllowed = false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gestureToken++
        }
        if (handleHistorySwipe(event)) return true
        if (handlePullRefresh(event)) return true
        val scrollToolbar = canScrollToolbarBy
        if (!isNestedScrollingEnabled || scrollToolbar == null) return super.onTouchEvent(event)

        if (action == MotionEvent.ACTION_DOWN) {
            toolbarGesture.reset()
            finger.begin(event.rawY, event.y)
        }

        try {
            when (action) {
                MotionEvent.ACTION_DOWN -> {
                    startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_TOUCH)
                    return super.onTouchEvent(event)
                }

                MotionEvent.ACTION_MOVE -> {
                    val deltaY = finger.delta(event.rawY)
                    val toolbarCanScroll = !multiplePointers && historySwipe.vertical && deltaY != 0 &&
                        scrollToolbar(deltaY) && checkGestureTarget()
                    val request = if (toolbarCanScroll) toolbarGesture.filter(deltaY) else 0
                    scrollConsumed.fill(0); scrollOffset.fill(0)
                    if (request != 0) dispatchNestedPreScroll(0, request, scrollConsumed, scrollOffset, ViewCompat.TYPE_TOUCH)
                    val parentConsumed = scrollConsumed[1]
                    val pageDelta = deltaY - parentConsumed
                    val atBoundary = pageDelta != 0 && !canScrollVertically(if (pageDelta > 0) 1 else -1)
                    val returnValue = dispatchWebTouch(event, finger.move(event.rawY, parentConsumed))
                    // Chromium can apply scroll asynchronously. An immediate scrollY difference is
                    // not a reliable unconsumed distance and used to expand the toolbar twice.
                    if (toolbarCanScroll && atBoundary) {
                        scrollOffset.fill(0)
                        dispatchNestedScroll(0, 0, 0, pageDelta, scrollOffset, ViewCompat.TYPE_TOUCH)
                    }
                    return returnValue
                }

                MotionEvent.ACTION_UP -> {
                    performClick()
                    stopNestedScroll(ViewCompat.TYPE_TOUCH)
                    return dispatchWebTouch(event, finger.move(event.rawY, 0))
                }

                MotionEvent.ACTION_CANCEL -> {
                    stopNestedScroll(ViewCompat.TYPE_TOUCH)
                    return dispatchWebTouch(event, finger.localY)
                }

                else -> {
                    return dispatchWebTouch(event, finger.move(event.rawY, 0))
                }
            }
        } catch (_: Exception) {
            return super.onTouchEvent(event)
        }
    }

    private fun dispatchWebTouch(event: MotionEvent, localY: Float): Boolean {
        if (localY == event.y) return super.onTouchEvent(event)
        val adjusted = MotionEvent.obtain(event)
        return try {
            adjusted.setLocation(event.x, localY)
            super.onTouchEvent(adjusted)
        } finally { adjusted.recycle() }
    }

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?,
        type: Int,
        consumed: IntArray
    ) {
        childHelper.dispatchNestedScroll(
            dxConsumed,
            dyConsumed,
            dxUnconsumed,
            dyUnconsumed,
            offsetInWindow,
            type,
            consumed
        )
    }

    override fun startNestedScroll(axes: Int, type: Int): Boolean {
        return childHelper.startNestedScroll(axes, type)
    }

    override fun stopNestedScroll(type: Int) {
        childHelper.stopNestedScroll(type)
    }

    override fun hasNestedScrollingParent(type: Int): Boolean {
        return childHelper.hasNestedScrollingParent(type)
    }

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?,
        type: Int
    ): Boolean {
        return childHelper.dispatchNestedScroll(
            dxConsumed,
            dyConsumed,
            dxUnconsumed,
            dyUnconsumed,
            offsetInWindow,
            type
        )
    }

    override fun dispatchNestedPreScroll(
        dx: Int,
        dy: Int,
        consumed: IntArray?,
        offsetInWindow: IntArray?,
        type: Int
    ): Boolean {
        return childHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow, type)
    }

    override fun setNestedScrollingEnabled(enabled: Boolean) {
        childHelper.isNestedScrollingEnabled = enabled
    }

    override fun isNestedScrollingEnabled(): Boolean {
        return childHelper.isNestedScrollingEnabled
    }

    override fun startNestedScroll(axes: Int): Boolean {
        return startNestedScroll(axes, ViewCompat.TYPE_TOUCH)
    }

    override fun stopNestedScroll() {
        stopNestedScroll(ViewCompat.TYPE_TOUCH)
    }

    override fun hasNestedScrollingParent(): Boolean {
        return hasNestedScrollingParent(ViewCompat.TYPE_TOUCH)
    }

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?
    ): Boolean {
        return dispatchNestedScroll(
            dxConsumed,
            dyConsumed,
            dxUnconsumed,
            dyUnconsumed,
            offsetInWindow,
            ViewCompat.TYPE_TOUCH
        )
    }

    override fun dispatchNestedPreScroll(
        dx: Int,
        dy: Int,
        consumed: IntArray?,
        offsetInWindow: IntArray?
    ): Boolean {
        return dispatchNestedPreScroll(
            dx,
            dy,
            consumed,
            offsetInWindow,
            ViewCompat.TYPE_TOUCH
        )
    }
}
