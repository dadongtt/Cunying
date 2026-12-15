package com.myAllVideoBrowser.ui.component.widget

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs

/** One bounded bitmap, with standard pinch/double-tap and clamped panning. */
class ZoomImageView(
    context: Context,
    private val onPageSwipe: (offset: Int) -> Boolean,
) : AppCompatImageView(context) {
    private val transform = Matrix()
    private val values = FloatArray(9)
    private var minimumScale = 1f
    private var lastX = 0f
    private var lastY = 0f
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var canSwipePage = false
    private val swipeDistance = 64f * resources.displayMetrics.density
    init { scaleType = ScaleType.MATRIX }
    private fun scale(): Float { transform.getValues(values); return values[Matrix.MSCALE_X] }
    private fun reset() {
        val image = drawable ?: return
        if (width <= 0 || height <= 0 || image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0) return
        minimumScale = minOf(width.toFloat()/image.intrinsicWidth, height.toFloat()/image.intrinsicHeight)
        transform.setScale(minimumScale, minimumScale)
        clamp()
    }
    private fun clamp() {
        val image = drawable ?: return
        val bounds = RectF(0f, 0f, image.intrinsicWidth.toFloat(), image.intrinsicHeight.toFloat())
        transform.mapRect(bounds)
        val x = if (bounds.width() <= width) (width-bounds.width())/2 - bounds.left
            else when { bounds.left > 0 -> -bounds.left; bounds.right < width -> width-bounds.right; else -> 0f }
        val y = if (bounds.height() <= height) (height-bounds.height())/2 - bounds.top
            else when { bounds.top > 0 -> -bounds.top; bounds.bottom < height -> height-bounds.bottom; else -> 0f }
        transform.postTranslate(x, y)
        imageMatrix = transform
    }
    private fun zoom(factor: Float, x: Float, y: Float) {
        val current = scale().coerceAtLeast(0.00001f)
        val next = (current * factor).coerceIn(minimumScale, minimumScale * 5)
        transform.postScale(next/current, next/current, x, y)
        clamp()
    }
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom(detector.scaleFactor, detector.focusX, detector.focusY); return true
        }
    })
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (scale() > minimumScale * 1.1f) reset() else zoom(2.5f, event.x, event.y)
            return true
        }
    })
    override fun setImageDrawable(drawable: Drawable?) { super.setImageDrawable(drawable); post { reset() } }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w,h,oldw,oldh); reset() }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)
        parent?.requestDisallowInterceptTouchEvent(true)
        pinch.onTouchEvent(event); taps.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                swipeStartX = event.x
                swipeStartY = event.y
                canSwipePage = scale() <= minimumScale * 1.01f
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> canSwipePage = false
            MotionEvent.ACTION_MOVE -> {
                if (!pinch.isInProgress && event.pointerCount == 1) {
                    transform.postTranslate(event.x-lastX, event.y-lastY); clamp()
                }
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val keep = if (event.actionIndex == 0) 1 else 0
                if (keep < event.pointerCount) { lastX = event.getX(keep); lastY = event.getY(keep) }
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.x - swipeStartX
                val dy = event.y - swipeStartY
                val swiped = canSwipePage && scale() <= minimumScale * 1.01f &&
                    abs(dx) >= swipeDistance && abs(dx) > abs(dy)
                canSwipePage = false
                if (!swiped || !onPageSwipe(if (dx < 0) 1 else -1)) performClick()
            }
        }
        return true
    }
}
