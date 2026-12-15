package com.myAllVideoBrowser.ui.component

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.widget.EditText
import android.widget.PopupMenu
import androidx.core.view.ViewCompat
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.util.BrowserSearchEngine
import com.myAllVideoBrowser.util.SharedPrefHelper

object BrowserSearchMenu {
    fun refresh(field: EditText, preferences: SharedPrefHelper) {
        field.hint = "${preferences.getSearchEngine().label} · 搜索或输入网址"
    }
    @SuppressLint("ClickableViewAccessibility")
    fun install(field: EditText, preferences: SharedPrefHelper) {
        field.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.search_24px, 0, 0, 0)
        field.compoundDrawablePadding = (8 * field.resources.displayMetrics.density).toInt()
        refresh(field, preferences)
        fun show() {
            (field as? android.widget.AutoCompleteTextView)?.dismissDropDown()
            val popup = PopupMenu(field.context, field)
            BrowserSearchEngine.entries.forEach { engine ->
                popup.menu.add(0, engine.ordinal, engine.ordinal, engine.label).apply {
                    isCheckable = true; isChecked = engine == preferences.getSearchEngine()
                }
            }
            popup.menu.setGroupCheckable(0, true, true)
            popup.setOnMenuItemClickListener { item ->
                preferences.setSearchEngine(BrowserSearchEngine.entries[item.itemId])
                refresh(field, preferences)
                true
            }
            popup.show()
        }
        var pressed = false
        field.setOnTouchListener { _, event ->
            val width = field.compoundDrawablesRelative[0]?.bounds?.width() ?: 0
            val inIcon = if (field.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
                event.x >= field.width - field.paddingStart - width - field.compoundDrawablePadding
            else event.x <= field.paddingStart + width + field.compoundDrawablePadding
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pressed = inIcon; pressed }
                MotionEvent.ACTION_UP -> if (pressed) { pressed = false; if (inIcon) show(); true } else false
                MotionEvent.ACTION_CANCEL -> { val was = pressed; pressed = false; was }
                else -> pressed
            }
        }
        ViewCompat.addAccessibilityAction(field, "切换搜索引擎") { _, _ -> show(); true }
    }
}
