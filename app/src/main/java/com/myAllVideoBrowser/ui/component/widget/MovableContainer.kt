package com.myAllVideoBrowser.ui.component.widget

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.constraintlayout.widget.ConstraintLayout
import kotlin.math.abs

/** One shared, relative position for the resource button across pages and app launches. */
class MovableContainer @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ConstraintLayout(context, attrs) {
    private val preferences = context.getSharedPreferences("browser_ui", Context.MODE_PRIVATE)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var initialX = 0f
    private var initialY = 0f
    private var dragging = false
    private var boundParent: View? = null
    private val parentLayout = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!dragging) restorePosition() }

    private fun limits(): FloatArray? {
        val owner = parent as? View ?: return null
        if (owner.width <= width || owner.height <= height) return null
        val margins = layoutParams as? MarginLayoutParams
        val left = (margins?.leftMargin ?: 0).toFloat()
        val top = (margins?.topMargin ?: 0).toFloat()
        return floatArrayOf(left, top, (owner.width - width - (margins?.rightMargin ?: 0)).coerceAtLeast(left.toInt()).toFloat(),
            (owner.height - height - (margins?.bottomMargin ?: 0)).coerceAtLeast(top.toInt()).toFloat())
    }
    private fun restorePosition() {
        if (!preferences.contains("resource_button_y")) return
        val bounds = limits() ?: return
        x = bounds[0] + preferences.getFloat("resource_button_x", 1f).coerceIn(0f, 1f) * (bounds[2] - bounds[0])
        y = bounds[1] + preferences.getFloat("resource_button_y", 1f).coerceIn(0f, 1f) * (bounds[3] - bounds[1])
    }
    private fun savePosition() {
        val bounds = limits() ?: return
        preferences.edit().putFloat("resource_button_x", ((x - bounds[0]) / (bounds[2] - bounds[0]).coerceAtLeast(1f)).coerceIn(0f, 1f))
            .putFloat("resource_button_y", ((y - bounds[1]) / (bounds[3] - bounds[1]).coerceAtLeast(1f)).coerceIn(0f, 1f)).apply()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        boundParent = parent as? View
        boundParent?.addOnLayoutChangeListener(parentLayout)
        post { restorePosition() }
    }
    override fun onDetachedFromWindow() {
        boundParent?.removeOnLayoutChangeListener(parentLayout); boundParent = null
        super.onDetachedFromWindow()
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!dragging) restorePosition()
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX; downY = event.rawY; initialX = x; initialY = y; dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return dragging
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val bounds = limits() ?: return true
                x = (initialX + event.rawX - downX).coerceIn(bounds[0], bounds[2])
                y = (initialY + event.rawY - downY).coerceIn(bounds[1], bounds[3])
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) savePosition() else performClick()
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}
