package com.purecopy.reader.feature.reader.novel

import com.purecopy.reader.domain.model.NovelBlock

/** Returns the character offset represented by a block, or null for headings. */
internal fun novelBlockStartOffset(block: NovelBlock): Int? = when (block) {
    is NovelBlock.Paragraph -> block.charOffset
    is NovelBlock.Illustration -> block.charOffset
    is NovelBlock.Heading -> null
}

/**
 * Returns the logical chapter offset represented by a LazyColumn item.
 * The item immediately after the final content block is the reader's volume footer.
 */
internal fun novelCharOffsetAtBlockIndex(blocks: List<NovelBlock>, blockIndex: Int): Int {
    if (blocks.isEmpty()) return 0
    if (blockIndex >= blocks.size) return novelChapterEndOffset(blocks)

    val safeIndex = blockIndex.coerceAtLeast(0)
    novelBlockStartOffset(blocks[safeIndex])?.let { return it }

    for (index in safeIndex - 1 downTo 0) {
        novelBlockStartOffset(blocks[index])?.let { return it }
    }
    for (index in safeIndex + 1 until blocks.size) {
        novelBlockStartOffset(blocks[index])?.let { return it }
    }
    return 0
}

/**
 * Maps a saved character offset to the containing block. Returning blocks.size means
 * the saved position is at the end-of-chapter footer, which is also a LazyColumn item.
 */
internal fun findNovelBlockIndexForOffset(blocks: List<NovelBlock>, charOffset: Int): Int {
    if (blocks.isEmpty()) return 0
    val endOffset = novelChapterEndOffset(blocks)
    if (charOffset >= endOffset) return blocks.size

    var candidateIndex = 0
    var candidateOffset = Int.MIN_VALUE
    blocks.forEachIndexed { index, block ->
        val offset = novelBlockStartOffset(block) ?: return@forEachIndexed
        if (offset <= charOffset && offset >= candidateOffset) {
            candidateIndex = index
            candidateOffset = offset
        }
    }
    return candidateIndex
}

internal fun novelChapterEndOffset(blocks: List<NovelBlock>): Int =
    blocks.maxOfOrNull { block ->
        when (block) {
            is NovelBlock.Paragraph -> block.charOffset + block.text.length
            is NovelBlock.Illustration -> block.charOffset
            is NovelBlock.Heading -> 0
        }
    } ?: 0
