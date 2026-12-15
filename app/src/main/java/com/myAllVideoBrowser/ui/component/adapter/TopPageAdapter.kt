package com.myAllVideoBrowser.ui.component.adapter

import android.graphics.Color
import android.graphics.PorterDuff
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.color.MaterialColors
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.databinding.ItemTopPageBinding
import com.myAllVideoBrowser.util.FaviconUtils

class TopPageAdapter(private val listener: TopPagesListener) :
    RecyclerView.Adapter<TopPageAdapter.TopPageViewHolder>() {
    private val shortcuts = mutableListOf<HomeShortcut>()
    var editing = false
        set(value) {
            if (field == value) return
            field = value
            notifyItemRangeChanged(0, itemCount, EDIT_MODE)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TopPageViewHolder {
        val binding = ItemTopPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val holder = TopPageViewHolder(binding)
        binding.root.setOnClickListener {
            if (!editing) item(holder)?.let(listener::onItemClicked)
        }
        binding.root.setOnLongClickListener {
            if (item(holder) == null) return@setOnLongClickListener false
            listener.onItemLongClicked(holder)
            true
        }
        binding.editShortcut.setOnClickListener {
            if (editing) item(holder)?.let(listener::onEditClicked)
        }
        binding.removeShortcut.setOnClickListener {
            if (editing) item(holder)?.let(listener::onRemoveClicked)
        }
        return holder
    }

    private fun item(holder: TopPageViewHolder) = shortcuts.getOrNull(holder.bindingAdapterPosition)

    override fun getItemCount() = shortcuts.size

    override fun onBindViewHolder(holder: TopPageViewHolder, position: Int) {
        val shortcut = shortcuts[position]
        val binding = holder.binding
        val title = shortcut.name.ifBlank { shortcut.link }
        binding.tvName.text = title
        val context = binding.root.context
        val placeholder = AppCompatResources.getDrawable(context, R.drawable.ic_browser)?.apply {
            setColorFilter(
                MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY),
                PorterDuff.Mode.SRC_IN,
            )
        }
        Glide.with(binding.imgIcon)
            .load(shortcut.favicon ?: FaviconUtils.getFaviconUrl(shortcut.link))
            .placeholder(placeholder)
            .error(placeholder)
            .circleCrop()
            .into(binding.imgIcon)
        bindEditing(binding)
    }

    override fun onBindViewHolder(holder: TopPageViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == EDIT_MODE }) bindEditing(holder.binding)
        else super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindEditing(binding: ItemTopPageBinding) {
        binding.editShortcut.isVisible = editing
        binding.removeShortcut.isVisible = editing
    }

    fun setData(value: List<HomeShortcut>) {
        shortcuts.clear()
        shortcuts.addAll(value)
        notifyDataSetChanged()
    }

    fun snapshot(): List<HomeShortcut> = shortcuts.toList()

    fun move(from: Int, to: Int): Boolean {
        if (from !in shortcuts.indices || to !in shortcuts.indices || from == to) return false
        shortcuts.add(to, shortcuts.removeAt(from))
        notifyItemMoved(from, to)
        return true
    }

    fun remove(id: String) {
        val position = shortcuts.indexOfFirst { it.id == id }
        if (position < 0) return
        shortcuts.removeAt(position)
        notifyItemRemoved(position)
    }

    fun update(shortcut: HomeShortcut) {
        val position = shortcuts.indexOfFirst { it.id == shortcut.id }
        if (position < 0) return
        shortcuts[position] = shortcut
        notifyItemChanged(position)
    }

    class TopPageViewHolder(val binding: ItemTopPageBinding) : RecyclerView.ViewHolder(binding.root)

    interface TopPagesListener {
        fun onItemClicked(shortcut: HomeShortcut)
        fun onItemLongClicked(holder: TopPageViewHolder)
        fun onEditClicked(shortcut: HomeShortcut)
        fun onRemoveClicked(shortcut: HomeShortcut)
    }

    private companion object {
        const val EDIT_MODE = "edit_mode"
    }
}
