package com.myAllVideoBrowser.ui.component.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.TranslateAnimation
import android.widget.FrameLayout
import android.widget.TextSwitcher
import android.widget.TextView

/** A narrow status label that leaves touch dispatch to the content below it. */
internal class DownloadFeedbackView(context: Context) : TextSwitcher(context) {
    private companion object {
        const val ROLL_DURATION_MS = 120L
    }

    init {
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        clipToOutline = true
        setMeasureAllChildren(true)
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.argb(166, 0, 0, 0))
        }
        setFactory {
            TextView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(Color.WHITE)
                maxWidth = dp(280)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(14), dp(8), dp(14), dp(8))
            }
        }
        inAnimation = slide(1f, 0f)
        outAnimation = slide(0f, -1f)
    }

    fun showMessage(message: String, animate: Boolean) {
        if (message == contentDescription) return
        val rolling = currentView.animation?.hasEnded() == false
        if (animate && contentDescription != null && !rolling && ValueAnimator.areAnimatorsEnabled()) {
            setText(message)
        } else {
            setCurrentText(message)
        }
        contentDescription = message
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val host = parent as? ViewGroup ?: return
        val visibleHeight = host.height - host.paddingTop - host.paddingBottom
        val centerY = host.paddingTop + visibleHeight * .75f
        translationY = centerY - top - height / 2f
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    private fun slide(from: Float, to: Float) = TranslateAnimation(
        Animation.ABSOLUTE, 0f, Animation.ABSOLUTE, 0f,
        Animation.RELATIVE_TO_SELF, from, Animation.RELATIVE_TO_SELF, to,
    ).apply { duration = ROLL_DURATION_MS }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
