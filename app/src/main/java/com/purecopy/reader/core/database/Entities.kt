package com.purecopy.reader.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "bookshelf_items",
    primaryKeys = ["sourceId", "contentType", "pathWord"],
)
data class BookshelfEntity(
    val sourceId: String = "copymanga",
    val contentType: String, // "MANGA" or "NOVEL"
    val pathWord: String,
    val uuid: String = "",
    val title: String,
    val cover: String,
    val authors: String = "",
    val lastReadChapterId: String = "",
    val lastReadChapterName: String = "",
    val lastReadPosition: Int = 0, // manga page index OR novel char offset
    val remoteLatestChapterId: String = "",
    val remoteLatestChapterName: String = "",
    val hasUpdate: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "reading_history",
    primaryKeys = ["sourceId", "contentType", "pathWord"],
)
data class ReadingHistoryEntity(
    val sourceId: String = "copymanga",
    val contentType: String,
    val pathWord: String,
    val title: String,
    val cover: String,
    val chapterId: String,
    val chapterName: String,
    val position: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val anchorBlockIndex: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val scrollOffsetPx: Int = 0,
    val readAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "download_tasks")
data class DownloadTaskEntity(
    @PrimaryKey
    val taskId: String, // "$sourceId:$contentType:$pathWord:$chapterId"
    val sourceId: String = "copymanga",
    val contentType: String,
    val pathWord: String,
    val workTitle: String,
    val cover: String,
    val chapterId: String,
    val chapterName: String,
    val status: String, // QUEUED, DOWNLOADING, PAUSED, COMPLETED, FAILED
    val downloadedCount: Int = 0,
    val totalCount: Int = 0,
    val localDir: String = "",
    val errorMessage: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)
