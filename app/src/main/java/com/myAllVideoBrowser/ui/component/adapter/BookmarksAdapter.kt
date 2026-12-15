package com.myAllVideoBrowser.ui.component.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.PageInfo
import com.myAllVideoBrowser.databinding.ItemBookmarkBinding

sealed interface BookmarkRow {
    data class Folder(val name: String) : BookmarkRow
    data class Link(val page: PageInfo) : BookmarkRow
}

internal fun bookmarkRows(pages: List<PageInfo>, path: List<String>): List<BookmarkRow> {
    val folders = linkedSetOf<String>()
    val links = mutableListOf<BookmarkRow.Link>()
    for (page in pages) {
        val folderPath = page.folderPath.orEmpty()
        if (folderPath.size < path.size || folderPath.take(path.size) != path) continue
        val folder = folderPath.getOrNull(path.size)
        if (folder == null) links.add(BookmarkRow.Link(page)) else folders.add(folder)
    }
    return folders.map { BookmarkRow.Folder(it) } + links
}

internal fun searchBookmarks(pages: List<PageInfo>, query: String): List<PageInfo> {
    val keyword = query.trim()
    return pages.filter { page ->
        page.name.orEmpty().contains(keyword, ignoreCase = true) ||
            page.link.contains(keyword, ignoreCase = true) ||
            page.folderPath.orEmpty().any { it.contains(keyword, ignoreCase = true) }
    }
}

internal fun bookmarkFolderPaths(pages: List<PageInfo>): List<List<String>> {
    val paths = linkedSetOf(emptyList<String>())
    for (page in pages) {
        val path = page.folderPath.orEmpty()
        for (depth in 1..path.size) paths.add(path.take(depth))
    }
    return paths.toList()
}

internal fun List<String>.bookmarkPathLabel(): String = joinToString(" › ")

class BookmarksAdapter(
    private val onClick: (BookmarkRow) -> Unit,
    private val onSelect: (PageInfo) -> Unit,
    private val onEdit: (PageInfo) -> Unit,
    private val onDrag: (BookmarkViewHolder) -> Unit,
) : RecyclerView.Adapter<BookmarksAdapter.BookmarkViewHolder>() {
    class BookmarkViewHolder(val binding: ItemBookmarkBinding) : RecyclerView.ViewHolder(binding.root)

    private var rows = mutableListOf<BookmarkRow>()
    private var selected = emptySet<String>()
    private var showFolder = false

    @SuppressLint("NotifyDataSetChanged")
    fun setRows(items: List<BookmarkRow>, selected: Set<String>, showFolder: Boolean) {
        rows = items.toMutableList()
        this.selected = selected.toSet()
        this.showFolder = showFolder
        notifyDataSetChanged()
    }

    fun pageAt(position: Int): PageInfo? = (rows.getOrNull(position) as? BookmarkRow.Link)?.page

    fun visiblePages(): List<PageInfo> = rows.filterIsInstance<BookmarkRow.Link>().map(BookmarkRow.Link::page)

    fun move(from: Int, to: Int): Boolean {
        if (from == to || pageAt(from) == null || pageAt(to) == null) return false
        rows.add(to, rows.removeAt(from))
        notifyItemMoved(from, to)
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookmarkViewHolder =
        BookmarkViewHolder(ItemBookmarkBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount(): Int = rows.size

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: BookmarkViewHolder, position: Int) = with(holder.binding) {
        val row = rows[position]
        val page = (row as? BookmarkRow.Link)?.page
        val checked = page != null && page.link in selected
        val sorting = page != null && selected.isEmpty() && !showFolder
        val card = root as MaterialCardView
        card.isSelected = checked
        card.setCardBackgroundColor(MaterialColors.getColor(
            card, if (checked) com.google.android.material.R.attr.colorSecondaryContainer
            else com.google.android.material.R.attr.colorSurfaceContainerLow,
        ))
        card.setOnClickListener { onClick(row) }
        card.setOnLongClickListener(if (page == null) null else View.OnLongClickListener {
            onSelect(page)
            true
        })
        card.isLongClickable = page != null
        editBookmark.isVisible = page != null && selected.isEmpty()
        editBookmark.setOnClickListener(if (page == null) null else View.OnClickListener { onEdit(page) })
        rowAction.setOnTouchListener(if (sorting) View.OnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) onDrag(holder)
            true
        } else null)
        rowAction.isInvisible = page != null && !sorting && !checked
        rowAction.setImageResource(when {
            page == null -> R.drawable.bookmark_chevron
            sorting -> R.drawable.bookmark_drag_handle
            else -> R.drawable.done_24px
        })
        tvFolder.isVisible = showFolder && page != null

        if (row is BookmarkRow.Folder) {
            tvTitle.maxLines = 1
            tvTitle.text = row.name
            tvLink.isVisible = false
            Glide.with(favicon).clear(favicon)
            favicon.setImageResource(R.drawable.folder_open_24px)
        } else if (page != null) {
            tvTitle.maxLines = 2
            tvTitle.text = page.name.ifBlank { page.link }
            tvLink.text = page.link
            tvLink.isVisible = true
            if (showFolder) {
                tvFolder.text = page.folderPath.orEmpty().bookmarkPathLabel().ifEmpty {
                    root.context.getString(R.string.bookmark_root_folder)
                }
            }
            Glide.with(favicon)
                .load(page.favicon)
                .placeholder(R.drawable.ic_browser)
                .error(R.drawable.ic_browser)
                .circleCrop()
                .into(favicon)
        }
    }
}
