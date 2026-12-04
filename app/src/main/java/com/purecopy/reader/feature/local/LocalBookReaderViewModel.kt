package com.purecopy.reader.feature.local

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.core.database.LocalChapterEntity
import com.purecopy.reader.core.database.LocalReadingProgressEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import com.purecopy.reader.data.repository.local.parser.LocalBookContentStore
import com.purecopy.reader.domain.model.MangaChapterContent
import com.purecopy.reader.domain.model.NovelChapterContent
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString

sealed interface LocalReaderContent {
    data class Novel(val value: NovelChapterContent, val illustrationFiles: Map<Int, File>) : LocalReaderContent
    data class Manga(val value: MangaChapterContent, val pageFiles: List<File?>) : LocalReaderContent
}

data class LocalReaderState(
    val loading: Boolean = true,
    val book: LocalBookEntity? = null,
    val chapters: List<LocalChapterEntity> = emptyList(),
    val selectedIndex: Int = 0,
    val content: LocalReaderContent? = null,
    val error: String? = null,
    val resumeIndex: Int = 0,
    val resumeOffset: Int = 0,
)

@HiltViewModel
class LocalBookReaderViewModel @Inject constructor(
    private val database: PureCopyDatabase,
    private val contentStore: LocalBookContentStore,
) : ViewModel() {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val _state = MutableStateFlow(LocalReaderState())
    val state: StateFlow<LocalReaderState> = _state.asStateFlow()

    fun open(bookId: String) {
        viewModelScope.launch {
            _state.value = LocalReaderState(loading = true)
            runCatching {
                val book = database.localBookDao().getById(bookId) ?: error("本地书籍不存在")
                check(book.parseStatus == "READY") { "这本书尚未解析完成" }
                val chapters = database.localChapterDao().getForBook(bookId)
                check(chapters.isNotEmpty()) { "没有可阅读的章节" }
                database.localBookDao().markOpened(bookId, System.currentTimeMillis())
                val progress = database.localReadingProgressDao().getForBook(bookId)
                val index = chapters.indexOfFirst { it.chapterId == progress?.chapterId }.takeIf { it >= 0 } ?: 0
                Triple(book, chapters, index to progress)
            }.onSuccess { (book, chapters, resume) ->
                val (index, progress) = resume
                _state.value = LocalReaderState(
                    loading = false,
                    book = book,
                    chapters = chapters,
                    selectedIndex = index,
                    resumeIndex = if (progress?.positionKind == "PAGE_INDEX") progress.pageIndex else progress?.anchorBlockIndex ?: 0,
                    resumeOffset = progress?.scrollOffsetPx ?: 0,
                )
                if (progress == null) {
                    database.localReadingProgressDao().upsert(
                        LocalReadingProgressEntity(
                            bookId = book.bookId,
                            chapterId = chapters[index].chapterId,
                            positionKind = localReaderProgressPositionKind(book.format),
                            charOffset = 0,
                            pageIndex = 0,
                            anchorBlockIndex = 0,
                            scrollOffsetPx = 0,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                loadChapter(index)
            }.onFailure { _state.value = LocalReaderState(loading = false, error = it.localizedMessage ?: "无法打开本地书籍") }
        }
    }

    fun savePosition(index: Int, scrollOffsetPx: Int) {
        val current = _state.value
        val book = current.book ?: return
        val chapter = current.chapters.getOrNull(current.selectedIndex) ?: return
        val positionKind = localReaderProgressPositionKind(book.format)
        val isManga = positionKind == "PAGE_INDEX"
        viewModelScope.launch {
            database.localReadingProgressDao().upsert(
                LocalReadingProgressEntity(
                    bookId = book.bookId,
                    chapterId = chapter.chapterId,
                    positionKind = positionKind,
                    charOffset = 0,
                    pageIndex = if (isManga) index else 0,
                    anchorBlockIndex = if (isManga) 0 else index,
                    scrollOffsetPx = scrollOffsetPx,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    fun selectChapter(index: Int) {
        if (index !in _state.value.chapters.indices) return
        viewModelScope.launch {
            _state.value = _state.value.copy(resumeIndex = 0, resumeOffset = 0)
            loadChapter(index)
        }
    }

    private suspend fun loadChapter(index: Int) {
        val current = _state.value
        val chapter = current.chapters.getOrNull(index) ?: return
        _state.value = current.copy(loading = true, selectedIndex = index, content = null, error = null)
        runCatching {
            withContext(Dispatchers.IO) {
                val file = contentStore.resolve(chapter.contentRelativePath)
                check(file.isFile) { "章节文件缺失，请重新导入" }
                val payload = file.readText(Charsets.UTF_8)
                val format = current.book?.format
                if (format == "CBZ" || format == "PDF") {
                    val manga = json.decodeFromString<MangaChapterContent>(payload)
                    // Preserve one slot per source page. Filtering missing assets would shift every
                    // following image onto the wrong page number in the reader UI.
                    val pages = resolveLocalAssetFiles(manga.pages.map { it.localPath }) {
                        contentStore.resolve(it)
                    }
                    LocalReaderContent.Manga(manga, pages)
                } else {
                    val novel = json.decodeFromString<NovelChapterContent>(payload)
                    val illustrations = novel.blocks.mapIndexedNotNull { blockIndex, block ->
                        val path = (block as? com.purecopy.reader.domain.model.NovelBlock.Illustration)?.localPath
                        path?.let { runCatching { blockIndex to contentStore.resolve(it) }.getOrNull() }
                    }.toMap()
                    LocalReaderContent.Novel(novel, illustrations)
                }
            }
        }.onSuccess { content ->
            _state.value = _state.value.copy(loading = false, content = content)
        }.onFailure { _state.value = _state.value.copy(loading = false, error = it.localizedMessage ?: "章节读取失败") }
    }
}


/** Keeps source-page indices stable even when an individual image is unavailable. */
internal fun resolveLocalAssetFiles(
    localPaths: List<String?>,
    resolve: (String) -> File?,
): List<File?> = localPaths.map { path ->
    path?.let { value ->
        runCatching { resolve(value) }
            .getOrNull()
            ?.takeIf(File::isFile)
    }
}

internal fun isFixedPageLocalBookFormat(format: String): Boolean =
    format == "CBZ" || format == "PDF"

/** The current novel UI persists block anchors; CHAR_OFFSET is reserved for character-accurate UI. */
internal fun localReaderProgressPositionKind(format: String): String =
    if (isFixedPageLocalBookFormat(format)) "PAGE_INDEX" else "ANCHOR_BLOCK"
