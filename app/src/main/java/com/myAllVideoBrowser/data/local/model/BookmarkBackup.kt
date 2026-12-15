package com.myAllVideoBrowser.data.local.model

import com.myAllVideoBrowser.data.local.room.entity.HomeShortcut
import com.myAllVideoBrowser.data.local.room.entity.PageInfo

data class BookmarkBackup(val bookmarks: List<PageInfo>, val homeShortcuts: List<HomeShortcut>)
