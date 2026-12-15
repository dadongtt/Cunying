package com.myAllVideoBrowser.data.local.room.dao

import androidx.room.*
import com.myAllVideoBrowser.data.local.room.entity.HistoryItem
import io.reactivex.rxjava3.core.Flowable

@Dao
interface HistoryDao {

    @Query("SELECT * FROM HistoryItem")
    fun getHistory(): Flowable<List<HistoryItem>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertHistoryItem(item: HistoryItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun bulkInsertHistoryItem(historyList: List<HistoryItem>)

    @Query("""
        UPDATE HistoryItem SET title = :title
        WHERE url = :url AND (
            id = :id OR title IS NULL OR trim(title) = '' OR trim(title) = :url OR
            trim(title) = replace(replace(:url, 'https://', ''), 'http://', '')
        )
    """)
    fun updateVisitTitle(id: String, url: String, title: String)

    @Delete
    fun deleteHistoryItem(historyItem: HistoryItem)

    @Query("DELETE FROM HistoryItem")
    fun clear()
}