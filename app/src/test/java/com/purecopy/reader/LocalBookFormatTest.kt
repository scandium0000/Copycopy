package com.purecopy.reader

import com.purecopy.reader.data.repository.local.LocalBookFileName
import com.purecopy.reader.data.repository.local.LocalBookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalBookFormatTest {
    @Test
    fun detectsSupportedExtensionsCaseInsensitively() {
        assertEquals(LocalBookFormat.TXT, LocalBookFormat.detect("Novel.TXT"))
        assertEquals(LocalBookFormat.MARKDOWN, LocalBookFormat.detect("notes.Markdown"))
        assertEquals(LocalBookFormat.EPUB, LocalBookFormat.detect("book.epub"))
        assertEquals(LocalBookFormat.DOCX, LocalBookFormat.detect("book.DOCX"))
        assertEquals(LocalBookFormat.CBZ, LocalBookFormat.detect("comic.cbz"))
        assertEquals(LocalBookFormat.PDF, LocalBookFormat.detect("scan.pdf"))
        assertEquals(LocalBookFormat.MOBI, LocalBookFormat.detect("reader.azw3"))
    }

    @Test
    fun usesMimeTypeWhenExtensionCannotIdentifyFormat() {
        assertEquals(
            LocalBookFormat.EPUB,
            LocalBookFormat.detect("download", "application/epub+zip"),
        )
        assertEquals(
            LocalBookFormat.PDF,
            LocalBookFormat.detect("document", "application/pdf; charset=binary"),
        )
    }

    @Test
    fun recognizedExtensionTakesPrecedenceOverGenericOrIncorrectMime() {
        assertEquals(
            LocalBookFormat.TXT,
            LocalBookFormat.detect("novel.txt", "application/octet-stream"),
        )
        assertEquals(
            LocalBookFormat.PDF,
            LocalBookFormat.detect("document.pdf", "text/plain"),
        )
    }

    @Test
    fun unsupportedFormatsAreRejected() {
        assertNull(LocalBookFormat.detect("archive.zip", "application/zip"))
        assertNull(LocalBookFormat.detect("unknown", "application/octet-stream"))
        assertNull(LocalBookFormat.fromCanonicalExtension("exe"))
    }

    @Test
    fun sanitizesProviderDisplayNamesWithoutUsingThemAsStoragePaths() {
        assertEquals("novel.txt", LocalBookFileName.safeDisplayName("../../private/novel.txt"))
        assertEquals("Imported book", LocalBookFileName.safeDisplayName("  "))
        assertEquals("My Novel", LocalBookFileName.suggestedTitle("My Novel.epub"))
        assertEquals("Imported book", LocalBookFileName.suggestedTitle(".epub"))
    }
}
