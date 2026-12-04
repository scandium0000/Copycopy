package com.purecopy.reader.feature.reader.novel

import com.purecopy.reader.domain.model.NovelBlock
import kotlin.math.max

data class NovelPageSlice(
    val pageIndex: Int,
    val startCharOffset: Int,
    val blocks: List<NovelBlock>,
)

/**
 * Pure Kotlin deterministic light-novel paginator.
 * Uses conservative text-width estimates and the actual space left after system insets
 * and page chrome, so a page is less likely to overflow its Compose content viewport.
 */
object NovelPaginator {

    fun paginate(
        blocks: List<NovelBlock>,
        viewportWidthDp: Float,
        viewportHeightDp: Float,
        fontSizeSp: Float,
        lineHeightMultiplier: Float,
        paragraphSpacingDp: Float,
        horizontalPaddingDp: Float,
        fontScale: Float = 1f,
        reservedVerticalSpaceDp: Float = 72f,
    ): List<NovelPageSlice> {
        if (blocks.isEmpty()) return emptyList()

        val safeFontScale = fontScale.coerceAtLeast(0.5f)
        val usableWidth = (viewportWidthDp - horizontalPaddingDp * 2f).coerceAtLeast(1f)
        val fontSizeDp = fontSizeSp * safeFontScale
        val lineHeightDp = fontSizeDp * lineHeightMultiplier
        val usableHeight = (viewportHeightDp - reservedVerticalSpaceDp)
            .coerceAtLeast(lineHeightDp + paragraphSpacingDp)

        // 1.08 leaves room for font fallback and small differences from Compose wrapping.
        val charsPerLine = max(1, (usableWidth / (fontSizeDp * 1.08f)).toInt())

        val pages = mutableListOf<NovelPageSlice>()
        var currentBlocks = mutableListOf<NovelBlock>()
        var currentHeight = 0f
        var currentStartOffset = 0

        fun flushPage() {
            if (currentBlocks.isNotEmpty()) {
                pages.add(
                    NovelPageSlice(
                        pageIndex = pages.size,
                        startCharOffset = currentStartOffset,
                        blocks = currentBlocks.toList(),
                    )
                )
                currentBlocks = mutableListOf()
                currentHeight = 0f
            }
        }

        for (block in blocks) {
            when (block) {
                is NovelBlock.Illustration -> {
                    flushPage()
                    pages.add(
                        NovelPageSlice(
                            pageIndex = pages.size,
                            startCharOffset = block.charOffset,
                            blocks = listOf(block),
                        )
                    )
                }

                is NovelBlock.Heading -> {
                    val headingFontSizeDp = (fontSizeSp + 3f) * safeFontScale
                    val headingCharsPerLine = max(1, (usableWidth / (headingFontSizeDp * 1.08f)).toInt())
                    val headingLines = max(
                        1,
                        (block.title.length + headingCharsPerLine - 1) / headingCharsPerLine,
                    )
                    val headingHeight = headingLines * headingFontSizeDp * 1.4f + 12f + paragraphSpacingDp
                    if (currentBlocks.isNotEmpty() && currentHeight + headingHeight > usableHeight) {
                        flushPage()
                    }
                    if (currentBlocks.isEmpty()) currentStartOffset = 0
                    currentBlocks.add(block)
                    currentHeight += headingHeight
                }

                is NovelBlock.Paragraph -> {
                    var remaining = block.text
                    var offsetCursor = block.charOffset
                    var isFirstChunk = true

                    while (remaining.isNotEmpty()) {
                        val effectiveText = if (isFirstChunk) "　　$remaining" else remaining
                        val linesNeeded = ((effectiveText.length + charsPerLine - 1) / charsPerLine).coerceAtLeast(1)
                        val chunkHeight = linesNeeded * lineHeightDp + paragraphSpacingDp

                        if (currentHeight + chunkHeight <= usableHeight) {
                            if (currentBlocks.isEmpty()) currentStartOffset = offsetCursor
                            currentBlocks.add(
                                NovelBlock.Paragraph(
                                    text = if (isFirstChunk) "　　$remaining" else remaining,
                                    charOffset = offsetCursor,
                                )
                            )
                            currentHeight += chunkHeight
                            remaining = ""
                        } else {
                            // Reserve the same paragraph gap included by chunkHeight before splitting.
                            val remainingHeight = usableHeight - currentHeight - paragraphSpacingDp
                            val fitLines = (remainingHeight / lineHeightDp).toInt()
                            if (fitLines <= 0) {
                                flushPage()
                                continue
                            }
                            val indentChars = if (isFirstChunk) 2 else 0
                            val takeRaw = (fitLines * charsPerLine - indentChars).coerceIn(1, remaining.length)
                            val slice = remaining.substring(0, takeRaw)
                            if (currentBlocks.isEmpty()) currentStartOffset = offsetCursor
                            currentBlocks.add(
                                NovelBlock.Paragraph(
                                    text = if (isFirstChunk) "　　$slice" else slice,
                                    charOffset = offsetCursor,
                                )
                            )
                            remaining = remaining.substring(takeRaw)
                            offsetCursor += takeRaw
                            isFirstChunk = false
                            flushPage()
                        }
                    }
                }
            }
        }
        flushPage()
        return pages
    }

    fun findPageIndexForOffset(pages: List<NovelPageSlice>, charOffset: Int): Int {
        if (pages.isEmpty()) return 0
        var best = 0
        for (i in pages.indices) {
            if (pages[i].startCharOffset <= charOffset) {
                best = i
            } else {
                break
            }
        }
        return best
    }
}

/**
 * Vertical space occupied outside the paginated text column:
 * system bars, 12dp top/bottom padding, a 10dp title gap, two 16sp labels,
 * and a small safety margin for font metrics.
 */
internal fun novelPageVerticalReserveDp(systemBarsInsetDp: Float, fontScale: Float): Float {
    val safeFontScale = fontScale.coerceAtLeast(0.5f)
    return systemBarsInsetDp.coerceAtLeast(0f) + 24f + 10f + 32f * safeFontScale + 16f
}
