package com.myAllVideoBrowser.ui.component.adapter

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.databinding.DataBindingUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import com.bumptech.glide.Glide
import com.google.android.material.color.MaterialColors
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.databinding.ItemWebTabButtonBinding
import com.myAllVideoBrowser.ui.main.home.browser.webTab.WebTab

interface WebTabsListener {
    fun onCloseTabClicked(webTab: WebTab)
    fun onSelectTabClicked(webTab: WebTab)
}

class WebTabsAdapter(
    private var webTabs: List<WebTab>,
    private var webTabsListener: WebTabsListener,
    private val preview: (WebTab) -> android.graphics.Bitmap? = { null },
    private val order: com.myAllVideoBrowser.util.WindowPreviewOrder = com.myAllVideoBrowser.util.WindowPreviewOrder(),
) : RecyclerView.Adapter<WebTabsAdapter.WebTabsViewHolder>() {

    private var sourceTabs: List<WebTab> = webTabs
    private var selectedId: String? = null

    class WebTabsViewHolder(val binding: ItemWebTabButtonBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(webTab: WebTab, webTabsListener: WebTabsListener, isSelected: Boolean, preview: android.graphics.Bitmap?) {
            with(binding)
            {
                val context = this.root.context

                this.webTab = webTab
                this.tabListener = webTabsListener

                if (isSelected) {
                    itemWebTabButton.setCardBackgroundColor(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorPrimaryContainer,
                            Color.TRANSPARENT
                        )
                    )
                    tabTitle.setTextColor(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnPrimaryContainer,
                            Color.BLACK
                        )
                    )
                    closeTab.iconTint = ColorStateList.valueOf(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnPrimaryContainer,
                            Color.BLACK
                        )
                    )
                } else {
                    itemWebTabButton.setCardBackgroundColor(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorSurfaceContainerLow,
                            Color.TRANSPARENT
                        )
                    )
                    tabTitle.setTextColor(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnSurface,
                            Color.BLACK
                        )
                    )
                    closeTab.iconTint = ColorStateList.valueOf(
                        MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnSurfaceVariant,
                            Color.BLACK
                        )
                    )
                }

                this.closeTab.visibility = View.VISIBLE

                if (webTab.showsHome()) {
                    val bm =
                        AppCompatResources.getDrawable(
                            context,
                            R.drawable.home_48px
                        )

                    this.faviconTab.setImageDrawable(bm)
                } else {
                    val placeholder = AppCompatResources.getDrawable(
                        context,
                        R.drawable.public_24px
                    )

                    Glide.with(context)
                        .load(webTab.getFavicon())
                        .placeholder(placeholder)
                        .error(placeholder)
                        .circleCrop()
                        .into(this.faviconTab)
                }

                if (!webTab.isHome()) {
                    if (webTab.getTitle().isEmpty()) {
                        this.tabTitle.text = webTab.getUrl()
                    } else {
                        this.tabTitle.text = webTab.getTitle()
                    }
                }

                val title = if (webTab.showsHome()) "主页" else webTab.getTitle().ifBlank { webTab.getUrl() }
                tabTitle.text = title
                previewPlaceholder.text = if (webTab.showsHome()) "存影浏览器\n主页" else title
                tabPreview.setImageBitmap(preview)
                tabPreview.visibility = if (preview == null) View.GONE else View.VISIBLE
                itemWebTabButton.strokeWidth = if (isSelected) (3 * context.resources.displayMetrics.density).toInt() else 0
                itemWebTabButton.strokeColor = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.BLUE)
                executePendingBindings()
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): WebTabsViewHolder {
        val binding = DataBindingUtil.inflate<ItemWebTabButtonBinding>(
            LayoutInflater.from(parent.context),
            R.layout.item_web_tab_button, parent, false
        )

        return WebTabsViewHolder(binding)
    }

    override fun onViewRecycled(holder: WebTabsViewHolder) {
        holder.binding.tabPreview.setImageDrawable(null)
        Glide.with(holder.itemView.context.applicationContext).clear(holder.binding.faviconTab)
        super.onViewRecycled(holder)
    }

    override fun getItemCount() = webTabs.size

    override fun onBindViewHolder(holder: WebTabsViewHolder, position: Int) =
        holder.bind(webTabs[position], webTabsListener, webTabs[position].id == selectedId, preview(webTabs[position]))

    fun refreshPreview(id: String) {
        val position = webTabs.indexOfFirst { it.id == id }
        if (position >= 0) notifyItemChanged(position)
    }

    fun setData(webTabs: List<WebTab>) {
        sourceTabs = webTabs
        order.reconcile(webTabs.map { it.id })
        val old = this.webTabs
        val byId = webTabs.associateBy { it.id }
        val kept = old.mapNotNull { byId[it.id] }
        val keptIds = kept.map { it.id }.toSet()
        val next = kept + webTabs.filter { it.id !in keptIds }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(a: Int, b: Int) = old[a].id == next[b].id
            // WebTab fields are mutable: rebind retained rows just as before.
            override fun areContentsTheSame(a: Int, b: Int) = false
        })
        this.webTabs = next
        diff.dispatchUpdatesTo(this)
    }

    fun setSelectedTab(index: Int) {
        val previous = selectedId
        selectedId = sourceTabs.getOrNull(index)?.id
        if (previous != selectedId) {
            order.used(selectedId, sourceTabs.map { it.id })
            listOf(previous, selectedId).forEach { id ->
                webTabs.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let(::notifyItemChanged)
            }
        }
    }

    fun prepareOverview(pages: List<WebTab>, selected: Int): Int {
        sourceTabs = pages
        selectedId = pages.getOrNull(selected)?.id
        val byId = pages.associateBy { it.id }
        order.used(selectedId, pages.map { it.id })
        webTabs = order.snapshot(pages.map { it.id }).mapNotNull(byId::get)
        notifyDataSetChanged()
        return webTabs.indexOfFirst { it.id == selectedId }
    }

    fun pageAt(position: Int): WebTab? = webTabs.getOrNull(position)
}
