package com.myAllVideoBrowser.ui.component.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.databinding.DataBindingUtil
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.github.marlonlom.utilities.timeago.TimeAgo
import com.github.marlonlom.utilities.timeago.TimeAgoMessages
import com.myAllVideoBrowser.R
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import com.myAllVideoBrowser.databinding.ItemHistoryBinding
import com.myAllVideoBrowser.util.ContextUtils
import java.util.*

interface HistoryListener {
    fun onHistoryOpenClicked(view: View, id: String)

    fun onHistoryDeleteClicked(view: View, id: String)

    fun onMenuClicked(view: View, id: String)

    fun onAllHistoryDeleteClicked()
}

internal object HistoryItemDiff : DiffUtil.ItemCallback<HistoryItem>() {
    override fun areItemsTheSame(oldItem: HistoryItem, newItem: HistoryItem): Boolean =
        oldItem.id == newItem.id

    override fun areContentsTheSame(oldItem: HistoryItem, newItem: HistoryItem): Boolean =
        oldItem == newItem && oldItem.title == newItem.title && oldItem.faviconUrl == newItem.faviconUrl
}

class HistoryAdapter(
    private val historyListener: HistoryListener
) : ListAdapter<HistoryItem, HistoryAdapter.HistoryViewHolder>(HistoryItemDiff) {

    class HistoryViewHolder(val binding: ItemHistoryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(historyItem: HistoryItem, historyListener: HistoryListener) {
            with(binding)
            {
                this.historyItem = historyItem
                this.historyListener = historyListener
                this.historyId = historyItem.id
                this.tvTime.text = convertTimeToTimeAgo(historyItem.datetime)

                val placeholder = AppCompatResources.getDrawable(
                    ContextUtils.getApplicationContext(),
                    R.drawable.ic_browser
                )

                Glide.with(favicon.context)
                    .load(historyItem.faviconUrl)
                    .placeholder(placeholder)
                    .error(placeholder)
                    .circleCrop()
                    .into(favicon)

                executePendingBindings()
            }
        }

        private fun convertTimeToTimeAgo(time: Long): String {
            val locale: Locale = Locale.getAvailableLocales().first()
            val messages: TimeAgoMessages =
                TimeAgoMessages.Builder().withLocale(locale).build()

            return TimeAgo.using(time, messages)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = DataBindingUtil.inflate<ItemHistoryBinding>(
            LayoutInflater.from(parent.context),
            R.layout.item_history, parent, false
        )

        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) =
        holder.bind(getItem(position), historyListener)

    fun setData(historyItems: List<HistoryItem>) {
        submitList(historyItems.toList())
    }
}
