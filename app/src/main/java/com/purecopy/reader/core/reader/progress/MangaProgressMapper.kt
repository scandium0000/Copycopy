package com.purecopy.reader.core.reader.progress

/** Persist source-order page indices. RTL affects presentation, never stored indices. */
object MangaProgressMapper {
    fun clampPageIndex(pageIndex: Int, pageCount: Int): Int? {
        if (pageCount <= 0) return null
        return pageIndex.coerceIn(0, pageCount - 1)
    }

    fun anchorForPage(chapterId: String, pageIndex: Int, pageCount: Int): ReadingAnchor.Manga? {
        if (chapterId.isBlank()) return null
        return clampPageIndex(pageIndex, pageCount)?.let { ReadingAnchor.Manga(chapterId, it) }
    }
}
