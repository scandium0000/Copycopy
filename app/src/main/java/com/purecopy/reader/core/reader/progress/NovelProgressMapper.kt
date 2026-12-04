package com.purecopy.reader.core.reader.progress

data class NovelBlockRange(val blockIndex: Int, val startCharOffset: Int, val endCharOffsetExclusive: Int) {
    init {
        require(blockIndex >= 0)
        require(startCharOffset >= 0)
        require(endCharOffsetExclusive >= startCharOffset)
    }
}

object NovelProgressMapper {
    /** Resolve an original-source character offset to its containing or next text block. */
    fun blockIndexForOffset(offset: Int, blocks: List<NovelBlockRange>): Int? {
        if (blocks.isEmpty()) return null
        val safeOffset = offset.coerceAtLeast(0)
        blocks.firstOrNull { safeOffset >= it.startCharOffset && safeOffset < it.endCharOffsetExclusive }
            ?.let { return it.blockIndex }
        return blocks.firstOrNull { it.startCharOffset >= safeOffset }?.blockIndex ?: blocks.last().blockIndex
    }

    /** pageStartOffsets must be sorted source offsets from the current pagination pass. */
    fun pageIndexForOffset(offset: Int, pageStartOffsets: List<Int>): Int? {
        if (pageStartOffsets.isEmpty()) return null
        require(pageStartOffsets.all { it >= 0 })
        require(pageStartOffsets.zipWithNext().all { (a, b) -> a <= b })
        return pageStartOffsets.indexOfLast { it <= offset.coerceAtLeast(0) }.coerceAtLeast(0)
    }

    fun anchor(chapterId: String, charOffset: Int, blockIndexHint: Int = 0, scrollOffsetPxHint: Int = 0): ReadingAnchor.Novel? {
        if (chapterId.isBlank()) return null
        return ReadingAnchor.Novel(chapterId, charOffset.coerceAtLeast(0), blockIndexHint.coerceAtLeast(0), scrollOffsetPxHint.coerceAtLeast(0))
    }
}
