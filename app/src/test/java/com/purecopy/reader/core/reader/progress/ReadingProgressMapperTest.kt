package com.purecopy.reader.core.reader.progress

import org.junit.Assert.*
import org.junit.Test

class ReadingProgressMapperTest {
    @Test fun mangaIndicesStayInSourceOrderAndAreClamped() {
        assertEquals(0, MangaProgressMapper.clampPageIndex(-4, 20))
        assertEquals(19, MangaProgressMapper.clampPageIndex(30, 20))
        assertEquals(7, MangaProgressMapper.clampPageIndex(7, 20))
        assertNull(MangaProgressMapper.clampPageIndex(0, 0))
    }

    @Test fun novelOffsetFindsContainingOrNextBlock() {
        val blocks = listOf(NovelBlockRange(2, 0, 100), NovelBlockRange(4, 120, 200), NovelBlockRange(7, 240, 300))
        assertEquals(2, NovelProgressMapper.blockIndexForOffset(40, blocks))
        assertEquals(4, NovelProgressMapper.blockIndexForOffset(110, blocks))
        assertEquals(7, NovelProgressMapper.blockIndexForOffset(500, blocks))
        assertNull(NovelProgressMapper.blockIndexForOffset(0, emptyList()))
    }

    @Test fun novelOffsetMapsToFreshPagination() {
        val starts = listOf(0, 420, 850, 1290)
        assertEquals(0, NovelProgressMapper.pageIndexForOffset(100, starts))
        assertEquals(1, NovelProgressMapper.pageIndexForOffset(420, starts))
        assertEquals(2, NovelProgressMapper.pageIndexForOffset(900, starts))
        assertEquals(3, NovelProgressMapper.pageIndexForOffset(5000, starts))
        assertNull(NovelProgressMapper.pageIndexForOffset(10, emptyList()))
    }

    @Test fun sessionRejectsRestoreAndStaleGenerationEvents() {
        val session = ReadingSessionController(ReadingWorkKey("source", "NOVEL", "work"))
        val first = session.beginRestore(null)
        val anchor = ReadingAnchor.Novel("chapter", 120)
        assertFalse(session.acceptProgress(anchor, first))
        assertTrue(session.activate(first))
        assertTrue(session.acceptProgress(anchor, first))
        val switching = session.beginModeSwitch()
        assertFalse(session.acceptProgress(ReadingAnchor.Novel("chapter", 140), first))
        assertFalse(session.activate(first))
        val restoring = session.beginRestore(anchor)
        assertTrue(restoring > switching)
        assertTrue(session.activate(restoring))
        assertTrue(session.acceptProgress(ReadingAnchor.Novel("chapter", 160), restoring))
    }
}
