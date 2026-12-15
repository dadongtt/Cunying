package com.myAllVideoBrowser.data.local.room

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.myAllVideoBrowser.data.local.room.dao.*
import com.myAllVideoBrowser.data.local.room.entity.*

const val DB_VERSION = 16

@Database(
    entities = [PageInfo::class, HomeShortcut::class, SupportedPage::class, VideoInfo::class, ProgressInfo::class, HistoryItem::class, AdBlockList::class],
    version = DB_VERSION,
)
@TypeConverters(FormatsConverter::class, DownloadUrlsConverter::class, BookmarkFolderPathConverter::class)
abstract class AppDatabase : RoomDatabase() {


    abstract fun videoDao(): VideoDao

    abstract fun progressDao(): ProgressDao

    abstract fun pageDao(): PageDao

    abstract fun historyDao(): HistoryDao

    abstract fun adBlockDao(): AdBlockDao
}
