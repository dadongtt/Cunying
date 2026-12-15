package com.myAllVideoBrowser.data.local.room.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(indices = [Index(value = ["link"], unique = true)])
data class HomeShortcut(
    val name: String,
    val link: String,
    val favicon: String? = null,
    val position: Int = 0,
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
) {
    companion object {
        fun fromBookmark(page: PageInfo, position: Int = 0) =
            HomeShortcut(page.name.orEmpty(), page.link, page.favicon, position)
    }
}
