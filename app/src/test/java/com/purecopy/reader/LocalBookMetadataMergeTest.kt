package com.purecopy.reader

import com.purecopy.reader.data.repository.local.parser.mergeLocalBookParsedMetadata
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalBookMetadataMergeTest {
    @Test
    fun parserMetadataReplacesOnlyFilenameDerivedDefaults() {
        assertEquals(
            "EPUB Title" to "EPUB Author",
            mergeLocalBookParsedMetadata(
                currentTitle = "my-book",
                currentAuthor = "",
                originalFileName = "my-book.epub",
                parsedTitle = "EPUB Title",
                parsedAuthor = "EPUB Author",
            ),
        )
    }

    @Test
    fun userMetadataEditsWinOverParserResult() {
        assertEquals(
            "My Custom Title" to "My Custom Author",
            mergeLocalBookParsedMetadata(
                currentTitle = "My Custom Title",
                currentAuthor = "My Custom Author",
                originalFileName = "my-book.epub",
                parsedTitle = "EPUB Title",
                parsedAuthor = "EPUB Author",
            ),
        )
    }

    @Test
    fun blankParserMetadataKeepsCurrentDefaults() {
        assertEquals(
            "my-book" to "",
            mergeLocalBookParsedMetadata(
                currentTitle = "my-book",
                currentAuthor = "",
                originalFileName = "my-book.epub",
                parsedTitle = " ",
                parsedAuthor = " ",
            ),
        )
    }
}
