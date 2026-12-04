package com.purecopy.reader.core.reader.progress

data class ReadingWorkKey(val sourceId: String, val contentType: String, val pathWord: String) {
    init {
        require(sourceId.isNotBlank())
        require(contentType == "MANGA" || contentType == "NOVEL")
        require(pathWord.isNotBlank())
    }
}

/** A stable location in the original work, independent of the active UI mode. */
sealed interface ReadingAnchor {
    val chapterId: String

    data class Manga(override val chapterId: String, val pageIndex: Int) : ReadingAnchor {
        init { require(chapterId.isNotBlank()); require(pageIndex >= 0) }
    }

    data class Novel(
        override val chapterId: String,
        val charOffset: Int,
        val blockIndexHint: Int = 0,
        val scrollOffsetPxHint: Int = 0,
    ) : ReadingAnchor {
        init {
            require(chapterId.isNotBlank())
            require(charOffset >= 0)
            require(blockIndexHint >= 0)
            require(scrollOffsetPxHint >= 0)
        }
    }
}

enum class ReadingSessionPhase { LOADING, RESTORING, ACTIVE, SWITCHING, CLOSING }

data class ReadingSessionSnapshot(
    val workKey: ReadingWorkKey,
    val phase: ReadingSessionPhase = ReadingSessionPhase.LOADING,
    val generation: Long = 0L,
    val anchor: ReadingAnchor? = null,
)
