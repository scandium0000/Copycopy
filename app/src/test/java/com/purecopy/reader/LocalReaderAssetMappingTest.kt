package com.purecopy.reader

import com.purecopy.reader.feature.local.isFixedPageLocalBookFormat
import com.purecopy.reader.feature.local.localReaderProgressPositionKind
import com.purecopy.reader.feature.local.resolveLocalAssetFiles
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalReaderAssetMappingTest {
    @Test
    fun missingOrInvalidPageAssetsDoNotShiftFollowingPages() {
        val root = Files.createTempDirectory("local-reader-assets-").toFile()
        try {
            val existing = File(root, "page-2.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val resolved = resolveLocalAssetFiles(
                listOf("missing", "available", null, "invalid"),
            ) { path ->
                when (path) {
                    "available" -> existing
                    "invalid" -> throw IllegalArgumentException("Invalid local path")
                    else -> File(root, "does-not-exist.png")
                }
            }

            assertEquals(4, resolved.size)
            assertEquals(null, resolved[0])
            assertEquals(existing, resolved[1])
            assertEquals(null, resolved[2])
            assertEquals(null, resolved[3])
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun onlyCbzAndPdfUseFixedPageProgress() {
        assertTrue(isFixedPageLocalBookFormat("CBZ"))
        assertTrue(isFixedPageLocalBookFormat("PDF"))
        assertFalse(isFixedPageLocalBookFormat("EPUB"))
        assertFalse(isFixedPageLocalBookFormat("TXT"))
        assertEquals("PAGE_INDEX", localReaderProgressPositionKind("CBZ"))
        assertEquals("PAGE_INDEX", localReaderProgressPositionKind("PDF"))
        assertEquals("ANCHOR_BLOCK", localReaderProgressPositionKind("EPUB"))
        assertEquals("ANCHOR_BLOCK", localReaderProgressPositionKind("TXT"))
    }
}
