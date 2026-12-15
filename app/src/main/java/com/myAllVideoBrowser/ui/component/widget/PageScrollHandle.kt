package com.myAllVideoBrowser.ui.component.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/** Draws a scroll thumb with a larger drag target for the webpage and video list. */
class PageScrollHandle @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private companion object {
        const val DEFAULT_TARGET_WIDTH_DP = 32
        const val END_INSET_DP = 5
    }

    private var page: NestedWebView? = null
    private var videoList: RecyclerView? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = RectF()
    private val visible = Rect()
    private var dragging = false
    private var grabOffset = 0f
    var onPageScrollChanged: (() -> Unit)? = null
    var thumbWidthDp = 8
        set(value) {
            if (field == value) return
            field = value
            layoutParams?.let { params ->
                val targetWidth = kotlin.math.ceil(maxOf(DEFAULT_TARGET_WIDTH_DP, value + END_INSET_DP) * density).toInt()
                if (params.width != targetWidth) {
                    params.width = targetWidth
                    layoutParams = params
                }
            }
            invalidate()
        }
    private val density get() = resources.displayMetrics.density
    private val scrollRange get() = page?.pageScrollRange() ?: videoList?.computeVerticalScrollRange() ?: 0
    private val scrollExtent get() = page?.pageScrollExtent() ?: videoList?.computeVerticalScrollExtent() ?: 0
    private val scrollOffset get() = page?.scrollY ?: videoList?.computeVerticalScrollOffset() ?: 0
    private val listScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            postInvalidateOnAnimation()
        }
    }

    fun bind(view: NestedWebView?) {
        page?.onScrollMetricsChanged = null
        page = view
        view?.onScrollMetricsChanged = { postInvalidateOnAnimation(); onPageScrollChanged?.invoke() }
        invalidate()
    }

    fun bindVideoList(view: RecyclerView?) {
        videoList?.removeOnScrollListener(listScrollListener)
        videoList = view
        view?.addOnScrollListener(listScrollListener)
        invalidate()
    }

    private fun updateThumb(): Boolean {
        val range = scrollRange
        val extent = scrollExtent
        if (extent <= 0 || range <= extent || !getLocalVisibleRect(visible)) return false
        val track = visible.height() - 8 * density
        if (track <= 0) return false
        val length = (track * extent / range).coerceIn((40 * density).coerceAtMost(track), track)
        val progress = (scrollOffset.toFloat() / (range - extent)).coerceIn(0f, 1f)
        val top = visible.top + 4 * density + progress * (track - length)
        val right = width - END_INSET_DP * density
        thumb.set(right - thumbWidthDp * density, top, right, top + length)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!updateThumb()) return
        paint.color = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
        paint.alpha = if (dragging) 230 else 155
        canvas.drawRoundRect(thumb, 4 * density, 4 * density, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!updateThumb() || event.y < thumb.top - 10 * density || event.y > thumb.bottom + 10 * density) {
                    return false
                }
                dragging = true
                page?.onUserInteraction?.invoke()
                grabOffset = event.y - thumb.top
                videoList?.stopScroll()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                if (updateThumb()) {
                    val travel = (visible.height() - 8 * density - thumb.height()).coerceAtLeast(1f)
                    val fraction = ((event.y - grabOffset - visible.top - 4 * density) / travel).coerceIn(0f, 1f)
                    val target = ((scrollRange - scrollExtent) * fraction).roundToInt()
                    page?.let { it.scrollTo(it.scrollX, target) }
                    videoList?.let { it.scrollBy(0, target - scrollOffset) }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
