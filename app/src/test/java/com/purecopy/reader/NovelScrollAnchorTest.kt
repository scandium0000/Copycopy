package com.purecopy.reader

import com.purecopy.reader.domain.model.NovelBlock
import com.purecopy.reader.feature.reader.novel.findNovelBlockIndexForOffset
import com.purecopy.reader.feature.reader.novel.novelCharOffsetAtBlockIndex
import org.junit.Assert.assertEquals
import org.junit.Test

class NovelScrollAnchorTest {

    @Test
    fun offsetInsideParagraphMapsToThatParagraph() {
        val blocks = listOf(
            NovelBlock.Heading("第一节", 0),
            NovelBlock.Paragraph("第一段正文", 0),
            NovelBlock.Paragraph("第二段正文", 6),
            NovelBlock.Paragraph("第三段正文", 12),
        )

        assertEquals(2, findNovelBlockIndexForOffset(blocks, 9))
    }

    @Test
    fun headingAnchorUsesNearestFollowingTextOffsetWhenAtChapterStart() {
        val blocks = listOf(
            NovelBlock.Heading("序章", 0),
            NovelBlock.Paragraph("正文内容", 0),
        )

        assertEquals(0, novelCharOffsetAtBlockIndex(blocks, 0))
    }

    @Test
    fun endOffsetMapsToTheVolumeFooterItem() {
        val blocks = listOf(NovelBlock.Paragraph("12345", 10))

        assertEquals(1, findNovelBlockIndexForOffset(blocks, 15))
        assertEquals(15, novelCharOffsetAtBlockIndex(blocks, 1))
    }
}
