package com.myAllVideoBrowser.ui.component

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.util.QuickAction
import com.myAllVideoBrowser.util.SharedPrefHelper
import com.myAllVideoBrowser.util.ToolLayout
import com.myAllVideoBrowser.util.ToolLayout.Place
import kotlin.math.abs
import kotlin.math.min

/** Navigation and tools share one immutable draft; only Done writes the complete layout. */
class ShortcutMenuSheet(
    context: Context,
    private val preferences: SharedPrefHelper,
    private val stateOf: (QuickAction) -> State,
    private val onSettings: () -> Unit,
    private val onAction: (QuickAction) -> Unit,
    private val onLayoutSaved: () -> Unit,
    startEditing: Boolean = false
) : BottomSheetDialog(context) {
    data class State(
        val enabled: Boolean = true,
        val checked: Boolean? = null,
        val title: String? = null,
        val icon: Int? = null,
    )
    private fun dp(value: Int) = (context.resources.displayMetrics.density * value).toInt()
    private fun color(attribute: Int) = MaterialColors.getColor(context, attribute, 0)
    private val primary get() = color(androidx.appcompat.R.attr.colorPrimary)
    private val normal get() = color(com.google.android.material.R.attr.colorOnSurface)
    private val soft get() = color(com.google.android.material.R.attr.colorSecondaryContainer)
    private var draft = preferences.getToolLayout()
    private var expanded = startEditing
    private var editing = startEditing
    private var picked: Place? = null
    private var dragging = false
    private var scrollStep = 0
    private var navigationInset = 0
    private val tileIconSize = dp(36)
    private val tileTop = dp(4)
    private val tileGap = dp(3)
    private val tileBottom = dp(3)
    private val rowHeight = tileTop + tileIconSize + tileGap + tileBottom + tileLabel().run {
        text = "Aa字\nAa字"
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        measure(unspecified, unspecified)
        measuredHeight
    }
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(12), dp(8)) }
    private val grid = RecyclerView(context).apply { layoutManager = GridLayoutManager(context, 6); itemAnimator = null }
    private val adapter = Tiles()
    private val expandButton = MaterialButton(context).apply { isAllCaps = false; text = "展开" }
    private val settingsButton = MaterialButton(context).apply {
        text = "设置"; isAllCaps = false; setIconResource(R.drawable.settings_24px)
        contentDescription = "全部设置"
        setOnClickListener { if (!editing) { dismiss(); onSettings() } }
    }
    private val hint = TextView(context).apply { textSize = 12f; setPadding(dp(8), 0, dp(8), dp(6)) }
    private val edgeScroll = object : Runnable {
        override fun run() {
            if (dragging && scrollStep != 0 && isShowing) {
                grid.scrollBy(0, scrollStep); grid.postOnAnimation(this)
            }
        }
    }
    init {
        val grip = LinearLayout(context).apply {
            gravity = Gravity.CENTER; contentDescription = "上滑展开，下滑收起快捷菜单"
            isFocusable = true; isClickable = true
            addView(View(context).apply { background = rounded(color(com.google.android.material.R.attr.colorOutlineVariant), 4) }, LinearLayout.LayoutParams(dp(52), dp(4)))
        }
        root.addView(grip, LinearLayout.LayoutParams(-1, dp(28)))
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(context).apply { text = "快捷工具"; textSize = 18f; setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(expandButton); header.addView(settingsButton)
        root.addView(header, LinearLayout.LayoutParams(-1, -2)); root.addView(hint)
        grid.adapter = adapter
        root.addView(grid, LinearLayout.LayoutParams(-1, rowHeight * 2))
        setContentView(root)
        expandButton.setOnClickListener { setExpanded(!expanded) }
        grip.setOnClickListener { setExpanded(!expanded) }
        installSwipe(grip)
        grid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            private var x = 0f; private var y = 0f
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (editing) return false
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { x = e.x; y = e.y }
                if (e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.y-y) > dp(28) && abs(e.y-y) > abs(e.x-x)) {
                    if (!expanded && e.y < y || expanded && e.y > y && !rv.canScrollVertically(-1)) {
                        val next = !expanded; rv.post { setExpanded(next) }; return true
                    }
                }
                return false
            }
        })
        grid.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> editing && event.localState is Place
                DragEvent.ACTION_DRAG_LOCATION -> { scrollAt(event.y); true }
                DragEvent.ACTION_DRAG_EXITED -> { stopScroll(); true }
                DragEvent.ACTION_DROP -> {
                    if (grid.findChildViewUnder(event.x, event.y) == null)
                        drop(event.localState, Place(false, draft.tools.size))
                    stopScroll(); true
                }
                DragEvent.ACTION_DRAG_ENDED -> { stopScroll(); dragging = false; picked = null; refresh(); true }
                else -> true
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            navigationInset = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            root.setPadding(dp(12), 0, dp(12), dp(8) + navigationInset)
            resizeGrid(); insets
        }
        setOnShowListener {
            behavior.isDraggable = false; behavior.isFitToContents = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            window?.setDimAmount(.28f)
            refresh(); ViewCompat.requestApplyInsets(root)
        }
    }
    private fun stopScroll() { scrollStep = 0; grid.removeCallbacks(edgeScroll) }
    private fun scrollAt(y: Float) {
        val step = when { y < dp(48) -> -dp(8); y > grid.height-dp(48) -> dp(8); else -> 0 }
        if (step != scrollStep) { stopScroll(); scrollStep = step; if (step != 0) grid.postOnAnimation(edgeScroll) }
    }
    private fun placeAt(position: Int): Place? = when {
        position < 0 -> null
        !editing -> Place(false, position)
        position < ToolLayout.SLOTS -> Place(true, position)
        position == ToolLayout.SLOTS -> null // Fixed Menu is not editable.
        else -> Place(false, position - 6)
    }
    private fun drop(source: Any?, target: Place, swapTools: Boolean = false) {
        if (!editing || source !is Place) return
        draft = draft.move(source, target, swapTools); picked = null; refresh()
    }
    private fun rounded(fill: Int, radius: Int) = GradientDrawable().apply { setColor(fill); cornerRadius = dp(radius).toFloat() }
    private fun setExpanded(value: Boolean) { if (!editing) { expanded = value; refresh() } }
    private fun toggleArrangement() {
        if (dragging) return
        if (editing) { preferences.setToolLayout(draft); onLayoutSaved() }
        editing = !editing; picked = null; expanded = true; refresh()
    }
    private fun resizeGrid() {
        val available = context.resources.displayMetrics.heightPixels - dp(100) - navigationInset
        val chrome = root.measuredHeight - grid.measuredHeight
        val count = draft.tools.size + if (editing) 6 else 0
        val rows = if (expanded) (count + 5) / 6 else 2
        grid.layoutParams = grid.layoutParams.apply { height = min(rowHeight * rows, (available - chrome.coerceAtLeast(dp(96))).coerceAtLeast(rowHeight)) }
    }
    private fun refresh() {
        hint.visibility = if (editing) View.VISIBLE else View.GONE
        hint.text = "首行是导航，菜单固定。长按跨区拖动；也可点选两项移动或交换。点完成保存，返回放弃。"
        expandButton.text = if (expanded) "收起" else "展开"
        expandButton.isEnabled = !editing; settingsButton.isEnabled = !editing
        adapter.notifyDataSetChanged(); root.post { resizeGrid() }
    }
    @SuppressLint("ClickableViewAccessibility")
    private fun installSwipe(view: View) {
        var y = 0f
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> y = e.y
                MotionEvent.ACTION_UP -> if (!editing) {
                    if (abs(e.y-y) > slop) setExpanded(e.y < y) else view.performClick()
                }
            }; true
        }
    }
    override fun dismiss() { stopScroll(); super.dismiss() }

    private fun tileLabel() = TextView(context).apply {
        textSize = 12f
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private inner class Tile(val box: LinearLayout) : RecyclerView.ViewHolder(box) {
        val icon = ImageView(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val label = tileLabel()
        init {
            box.orientation = LinearLayout.VERTICAL; box.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            box.setPadding(dp(2), tileTop, dp(2), tileBottom); box.isFocusable = true; box.isClickable = true
            box.addView(icon, LinearLayout.LayoutParams(tileIconSize, tileIconSize))
            box.addView(label, LinearLayout.LayoutParams(-1, -2).apply { topMargin = tileGap })
            ViewCompat.setAccessibilityDelegate(box, object : androidx.core.view.AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info); info.className = "android.widget.Button"
                }
            })
            box.setOnLongClickListener {
                val place = placeAt(bindingAdapterPosition)
                val action = place?.let(draft::actionAt)
                if (!editing || place == null || action == null) false else {
                    picked = null
                    dragging = box.startDragAndDrop(ClipData.newPlainText("tool", action.name), View.DragShadowBuilder(box), place, 0)
                    dragging
                }
            }
            box.setOnDragListener { _, event ->
                val target = placeAt(bindingAdapterPosition)
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> editing && target != null && event.localState is Place
                    DragEvent.ACTION_DRAG_LOCATION -> { scrollAt(box.top + event.y); true }
                    DragEvent.ACTION_DROP -> { if (target != null) drop(event.localState, target); stopScroll(); true }
                    else -> true
                }
            }
            box.setOnClickListener {
                if (dragging) return@setOnClickListener
                val place = placeAt(bindingAdapterPosition) ?: return@setOnClickListener
                val action = draft.actionAt(place)
                if (action == QuickAction.ARRANGE && (!editing || picked == null)) { toggleArrangement(); return@setOnClickListener }
                if (editing) {
                    val source = picked
                    if (source != null && source != place) drop(source, place, swapTools = true)
                    else { picked = if (source == place) null else place.takeIf { action != null }; refresh() }
                } else if (action != null && stateOf(action).enabled) { dismiss(); onAction(action) }
            }
        }
    }
    private inner class Tiles : RecyclerView.Adapter<Tile>() {
        override fun getItemCount() = if (editing) draft.tools.size + 6 else if (expanded) draft.tools.size else min(12, draft.tools.size)
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Tile(LinearLayout(context).apply { layoutParams = RecyclerView.LayoutParams(-1, rowHeight) })
        override fun onBindViewHolder(holder: Tile, position: Int) {
            val place = placeAt(position)
            val action = place?.let(draft::actionAt)
            val fixedMenu = editing && place == null
            val state = action?.let(stateOf) ?: State()
            val chosen = place != null && picked == place
            holder.box.isEnabled = editing || state.enabled
            holder.box.alpha = if (editing || state.enabled) 1f else .4f
            holder.box.background = rounded(if (chosen) soft else Color.TRANSPARENT, 12).apply {
                if (editing) setStroke(dp(1), if (chosen) primary else color(com.google.android.material.R.attr.colorOutlineVariant))
            }
            holder.icon.visibility = if (action == null && !fixedMenu) View.INVISIBLE else View.VISIBLE
            holder.icon.setImageResource(when {
                fixedMenu -> R.drawable.menu_24px
                editing && action == QuickAction.ARRANGE -> R.drawable.done_24px
                else -> state.icon ?: action?.icon ?: R.drawable.menu_24px
            })
            holder.icon.setColorFilter(if (state.checked == true || chosen) primary else normal)
            holder.icon.background = rounded(if (state.checked == true || place?.navigation == true) soft else color(com.google.android.material.R.attr.colorSurfaceContainerLow), 12)
            val title = when { fixedMenu -> "菜单·固定"; action == null -> "空位"; editing && action == QuickAction.ARRANGE -> "完成"; editing -> action.title; else -> state.title ?: action.title }
            holder.label.text = title
            holder.box.contentDescription = title + when {
                editing && action == QuickAction.ARRANGE -> "，保存导航与工具排列"
                editing -> if (fixedMenu) "，不可移动" else "，可长按拖动或点选移动"
                !state.enabled -> "，当前不可用"
                state.checked == true -> "，已开启"
                state.checked == false -> "，已关闭"
                else -> ""
            }
        }
    }
}
