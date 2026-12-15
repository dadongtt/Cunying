package com.myAllVideoBrowser.ui.component

import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Drawn only when the tab count changes; tint follows the existing navigation button. */
class TabCountDrawable(private val count: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private var tintColors: ColorStateList? = null

    override fun setTint(tintColor: Int) = setTintList(ColorStateList.valueOf(tintColor))
    override fun setTintList(tint: ColorStateList?) {
        tintColors = tint
        updateTint(state)
    }
    override fun isStateful(): Boolean = tintColors?.isStateful == true || super.isStateful()
    override fun onStateChange(state: IntArray): Boolean = updateTint(state)
    private fun updateTint(state: IntArray): Boolean {
        val color = tintColors?.let { it.getColorForState(state, it.defaultColor) } ?: Color.BLACK
        if (paint.color == color) return false
        paint.color = color
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val checkpoint = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.8f
        canvas.drawRoundRect(3f, 3f, 21f, 21f, 4f, 4f, paint)
        paint.style = Paint.Style.FILL; paint.textAlign = Paint.Align.CENTER
        val text = if (count > 99) "99+" else count.toString()
        paint.textSize = if (text.length > 2) 8f else 11f
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        canvas.drawText(text, 12f, 12f - (paint.ascent() + paint.descent()) / 2f, paint)
        canvas.restoreToCount(checkpoint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = 24
    override fun getIntrinsicHeight(): Int = 24
}
