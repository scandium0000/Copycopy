package com.purecopy.reader

import com.purecopy.reader.core.backup.BackupManager
import com.purecopy.reader.core.database.BookshelfEntity
import com.purecopy.reader.domain.model.NovelBlock
import com.purecopy.reader.feature.reader.novel.NovelPaginator
import com.purecopy.reader.feature.reader.novel.novelPageVerticalReserveDp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelPaginatorAndBackupTest {

    @Test
    fun paginatorSplitsLongTextAndIsolatesIllustrations() {
        val longPara = "这是一段很长的轻小说测试正文内容，用于验证分页引擎在不同屏幕与字号设置下正确切分段落。".repeat(25)
        val blocks = listOf(
            NovelBlock.Heading("第一章", 0),
            NovelBlock.Paragraph(longPara, 0),
            NovelBlock.Illustration("https://cdn.example.com/ill.webp", caption = "插图1", charOffset = longPara.length + 1),
            NovelBlock.Paragraph("插图之后的新段落。", longPara.length + 2),
        )

        val pages = NovelPaginator.paginate(
            blocks = blocks,
            viewportWidthDp = 360f,
            viewportHeightDp = 700f,
            fontSizeSp = 18f,
            lineHeightMultiplier = 1.65f,
            paragraphSpacingDp = 12f,
            horizontalPaddingDp = 20f,
        )

        assertTrue(pages.size >= 3)
        val illPage = pages.first { p -> p.blocks.any { it is NovelBlock.Illustration } }
        assertEquals(1, illPage.blocks.size)

        val targetIdx = NovelPaginator.findPageIndexForOffset(pages, longPara.length / 2)
        assertTrue(targetIdx in pages.indices)
    }


    @Test
    fun pageVerticalReserveAccountsForSystemBarsAndFontScale() {
        assertEquals(130f, novelPageVerticalReserveDp(systemBarsInsetDp = 48f, fontScale = 1f), 0.001f)
        assertEquals(146f, novelPageVerticalReserveDp(systemBarsInsetDp = 48f, fontScale = 1.5f), 0.001f)
    }

    @Test
    fun largerFontScaleProducesMoreConservativePagesWithoutDroppingText() {
        val text = "天地玄黄宇宙洪荒日月盈昃辰宿列张".repeat(120)
        val blocks = listOf(NovelBlock.Paragraph(text, 0))
        val normalPages = NovelPaginator.paginate(
            blocks = blocks,
            viewportWidthDp = 360f,
            viewportHeightDp = 780f,
            fontSizeSp = 18f,
            lineHeightMultiplier = 1.65f,
            paragraphSpacingDp = 12f,
            horizontalPaddingDp = 20f,
            fontScale = 1f,
            reservedVerticalSpaceDp = 130f,
        )
        val largeFontPages = NovelPaginator.paginate(
            blocks = blocks,
            viewportWidthDp = 360f,
            viewportHeightDp = 780f,
            fontSizeSp = 18f,
            lineHeightMultiplier = 1.65f,
            paragraphSpacingDp = 12f,
            horizontalPaddingDp = 20f,
            fontScale = 1.5f,
            reservedVerticalSpaceDp = 146f,
        )
        val restoredText = largeFontPages
            .flatMap { it.blocks }
            .filterIsInstance<NovelBlock.Paragraph>()
            .joinToString("") { it.text.removePrefix("　　") }

        assertTrue(largeFontPages.size > normalPages.size)
        assertEquals(text, restoredText)
    }

    @Test
    fun backupMergeKeepsNewerTimestampPerWork() {
        val local = listOf(
            BookshelfEntity(
                contentType = "MANGA",
                pathWord = "work-a",
                title = "A",
                cover = "",
                lastReadChapterName = "第10话",
                updatedAt = 2000L,
            ),
            BookshelfEntity(
                contentType = "NOVEL",
                pathWord = "work-b",
                title = "B",
                cover = "",
                lastReadChapterName = "第1卷",
                updatedAt = 1000L,
            ),
        )
        val incoming = listOf(
            BookshelfEntity(
                contentType = "MANGA",
                pathWord = "work-a",
                title = "A",
                cover = "",
                lastReadChapterName = "第5话",
                updatedAt = 1500L,
            ),
            BookshelfEntity(
                contentType = "NOVEL",
                pathWord = "work-b",
                title = "B",
                cover = "",
                lastReadChapterName = "第3卷",
                updatedAt = 3000L,
            ),
            BookshelfEntity(
                contentType = "MANGA",
                pathWord = "work-c",
                title = "C",
                cover = "",
                lastReadChapterName = "第1话",
                updatedAt = 2500L,
            ),
        )

        val merged = BackupManager.mergeBookshelf(local, incoming).associateBy { it.pathWord }
        assertEquals(3, merged.size)
        assertEquals("第10话", merged["work-a"]?.lastReadChapterName)
        assertEquals("第3卷", merged["work-b"]?.lastReadChapterName)
        assertEquals("第1话", merged["work-c"]?.lastReadChapterName)
    }
}
