package com.purecopy.reader.data.repository

import android.content.Context
import com.purecopy.reader.core.database.BookshelfDao
import com.purecopy.reader.core.database.BookshelfEntity
import com.purecopy.reader.core.database.DownloadTaskDao
import com.purecopy.reader.core.database.ReadingHistoryDao
import com.purecopy.reader.core.database.ReadingHistoryEntity
import com.purecopy.reader.core.datastore.AppPreferencesRepository
import com.purecopy.reader.domain.model.ContentType
import com.purecopy.reader.domain.model.MangaChapterContent
import com.purecopy.reader.domain.model.MangaPage
import com.purecopy.reader.domain.model.NovelChapterContent
import com.purecopy.reader.domain.model.WorkDetail
import com.purecopy.reader.domain.source.ContentSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class UpdateCheckSummary(
    val checkedCount: Int,
    val updatedCount: Int,
    val failedCount: Int,
)

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bookshelfDao: BookshelfDao,
    private val historyDao: ReadingHistoryDao,
    private val downloadTaskDao: DownloadTaskDao,
    private val source: ContentSource,
    private val prefs: AppPreferencesRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun observeBookshelf(type: ContentType?): Flow<List<BookshelfEntity>> =
        if (type == null) bookshelfDao.observeAll() else bookshelfDao.observeByType(type.name)

    fun observeHistory(type: ContentType?): Flow<List<ReadingHistoryEntity>> =
        if (type == null) historyDao.observeAll() else historyDao.observeByType(type.name)

    fun observeIsCollected(type: ContentType, pathWord: String): Flow<Boolean> =
        bookshelfDao.observeIsCollected(source.sourceId, type.name, pathWord)

    suspend fun getBookshelfItem(type: ContentType, pathWord: String): BookshelfEntity? =
        bookshelfDao.getItem(source.sourceId, type.name, pathWord)

    suspend fun getHistoryItem(type: ContentType, pathWord: String): ReadingHistoryEntity? =
        historyDao.getOne(source.sourceId, type.name, pathWord)

    suspend fun toggleBookshelf(detail: WorkDetail): Boolean {
        val existing = bookshelfDao.getItem(detail.sourceId, detail.contentType.name, detail.pathWord)
        return if (existing != null) {
            bookshelfDao.delete(detail.sourceId, detail.contentType.name, detail.pathWord)
            false
        } else {
            val history = historyDao.getOne(detail.sourceId, detail.contentType.name, detail.pathWord)
            bookshelfDao.upsert(
                BookshelfEntity(
                    sourceId = detail.sourceId,
                    contentType = detail.contentType.name,
                    pathWord = detail.pathWord,
                    uuid = detail.uuid,
                    title = detail.title,
                    cover = detail.cover,
                    authors = detail.authors.joinToString(" / ") { it.name },
                    lastReadChapterId = history?.chapterId.orEmpty(),
                    lastReadChapterName = history?.chapterName.orEmpty(),
                    lastReadPosition = history?.position ?: 0,
                    remoteLatestChapterId = detail.lastChapterId.orEmpty(),
                    remoteLatestChapterName = detail.lastChapterName.orEmpty(),
                    hasUpdate = false,
                )
            )
            true
        }
    }

    suspend fun removeFromBookshelf(item: BookshelfEntity) {
        bookshelfDao.delete(item.sourceId, item.contentType, item.pathWord)
    }

    suspend fun recordReadProgress(
        type: ContentType,
        pathWord: String,
        title: String,
        cover: String,
        chapterId: String,
        chapterName: String,
        position: Int,
        anchorBlockIndex: Int = 0,
        scrollOffsetPx: Int = 0,
    ) {
        val now = System.currentTimeMillis()
        historyDao.upsert(
            ReadingHistoryEntity(
                sourceId = source.sourceId,
                contentType = type.name,
                pathWord = pathWord,
                title = title,
                cover = cover,
                chapterId = chapterId,
                chapterName = chapterName,
                position = position,
                anchorBlockIndex = anchorBlockIndex,
                scrollOffsetPx = scrollOffsetPx,
                readAt = now,
            )
        )
        bookshelfDao.updateReadProgress(
            sourceId = source.sourceId,
            contentType = type.name,
            pathWord = pathWord,
            chapterId = chapterId,
            chapterName = chapterName,
            position = position,
            updatedAt = now,
        )
    }

    suspend fun clearHistory() = historyDao.clearAll()

    /**
     * Imports collections from logged-in CopyManga account into local bookshelf without deleting local items.
     */
    suspend fun syncRemoteCollections(): Int {
        val token = prefs.current().copyToken
        if (token.isBlank()) throw IllegalStateException("请先登录拷贝漫画账号")
        var imported = 0
        for (type in listOf(ContentType.MANGA, ContentType.NOVEL)) {
            val remoteList = runCatching { source.fetchRemoteCollections(type, token) }.getOrDefault(emptyList())
            for (work in remoteList) {
                val existing = bookshelfDao.getItem(work.sourceId, type.name, work.pathWord)
                if (existing == null) {
                    bookshelfDao.upsert(
                        BookshelfEntity(
                            sourceId = work.sourceId,
                            contentType = type.name,
                            pathWord = work.pathWord,
                            uuid = work.uuid,
                            title = work.title,
                            cover = work.cover,
                            authors = work.authors.joinToString(" / "),
                            remoteLatestChapterId = work.lastChapterId.orEmpty(),
                            remoteLatestChapterName = work.lastChapterName.orEmpty(),
                        )
                    )
                    imported++
                }
            }
        }
        return imported
    }

    /**
     * Rate-limit-friendly bookshelf update checker.
     */
    suspend fun checkBookshelfUpdates(type: ContentType? = null): UpdateCheckSummary {
        val items = bookshelfDao.getAll().filter { type == null || it.contentType == type.name }
        var updated = 0
        var failed = 0
        for ((index, item) in items.withIndex()) {
            if (index > 0) delay(300L) // gentle throttle to avoid CopyManga rate limits
            val itemType = runCatching { ContentType.valueOf(item.contentType) }.getOrDefault(ContentType.MANGA)
            runCatching {
                val detail = source.getWorkDetail(itemType, item.pathWord)
                val remoteId = detail.lastChapterId.orEmpty()
                val remoteName = detail.lastChapterName.orEmpty()
                val hasNew = remoteId.isNotBlank() &&
                    remoteId != item.remoteLatestChapterId &&
                    remoteId != item.lastReadChapterId
                if (hasNew) updated++
                bookshelfDao.updateRemoteStatus(
                    sourceId = item.sourceId,
                    contentType = item.contentType,
                    pathWord = item.pathWord,
                    latestId = remoteId.ifBlank { item.remoteLatestChapterId },
                    latestName = remoteName.ifBlank { item.remoteLatestChapterName },
                    hasUpdate = hasNew || item.hasUpdate,
                )
            }.onFailure {
                failed++
            }
        }
        return UpdateCheckSummary(items.size, updated, failed)
    }

    /**
     * Offline-first manga chapter loader: checks local downloaded chapter before hitting network.
     */
    suspend fun loadMangaChapterOfflineFirst(pathWord: String, chapterId: String): MangaChapterContent {
        val taskId = "${source.sourceId}:${ContentType.MANGA.name}:$pathWord:$chapterId"
        val task = downloadTaskDao.getById(taskId)
        if (task != null && task.status == "COMPLETED" && task.localDir.isNotBlank()) {
            val dir = File(task.localDir)
            val metaFile = File(dir, "meta.json")
            if (metaFile.exists()) {
                runCatching {
                    val saved = json.decodeFromString<MangaChapterContent>(metaFile.readText())
                    val localPages = saved.pages.map { page ->
                        val localImg = File(dir, "page_${page.index}.img")
                        if (localImg.exists()) page.copy(localPath = localImg.absolutePath) else page
                    }
                    if (localPages.isNotEmpty() && localPages.all { it.localPath != null }) {
                        return saved.copy(pages = localPages)
                    }
                }
            }
        }
        return source.getMangaChapterContent(pathWord, chapterId)
    }

    /**
     * Offline-first novel volume loader: checks local downloaded JSON + images before network.
     */
    suspend fun loadNovelVolumeOfflineFirst(pathWord: String, volumeId: String): NovelChapterContent {
        val taskId = "${source.sourceId}:${ContentType.NOVEL.name}:$pathWord:$volumeId"
        val task = downloadTaskDao.getById(taskId)
        if (task != null && task.status == "COMPLETED" && task.localDir.isNotBlank()) {
            val contentFile = File(task.localDir, "content.json")
            if (contentFile.exists()) {
                runCatching {
                    return json.decodeFromString<NovelChapterContent>(contentFile.readText())
                }
            }
        }
        return source.getNovelChapterContent(pathWord, volumeId)
    }

    fun getDownloadRootDir(): File = File(context.filesDir, "downloads").apply { mkdirs() }
}
