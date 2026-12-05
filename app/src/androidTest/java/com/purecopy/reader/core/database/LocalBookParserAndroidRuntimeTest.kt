package com.purecopy.reader.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.purecopy.reader.data.repository.local.parser.LocalBookContentStore
import com.purecopy.reader.data.repository.local.parser.LocalBookParser
import com.purecopy.reader.data.repository.local.parser.ParsedNovelPayload
import com.purecopy.reader.domain.model.NovelBlock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class LocalBookParserAndroidRuntimeTest {
    private lateinit var root: File
    private lateinit var parser: LocalBookParser

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        root = File(context.cacheDir, "local-parser-android-${System.nanoTime()}")
        check(root.mkdirs())
        parser = LocalBookParser(LocalBookContentStore(File(root, "library")))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun parsesDocxWithEscapedTextTablesCommentsAndCoreProperties() {
        val source = createArchive(
            "android-runtime-test.docx",
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0"?>
                    <!-- A literal <!DOCTYPE marker in a comment must not be treated as a DTD. -->
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body>
                        <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Chapter One</w:t></w:r></w:p>
                        <w:p><w:r><w:t>Android &amp; DOCX runtime.</w:t><w:br/><w:t>Second line.</w:t></w:r></w:p>
                        <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Table cell paragraph.</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                      </w:body>
                    </w:document>
                """.trimIndent(),
                "docProps/core.xml" to """
                    <?xml version="1.0"?>
                    <cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
                      xmlns:dc="http://purl.org/dc/elements/1.1/">
                      <dc:title>Android XML Test</dc:title><dc:creator>Test Author</dc:creator>
                    </cp:coreProperties>
                """.trimIndent(),
            ),
        )

        val result = parser.parse(book(source, "DOCX"), source)
        val content = (result.chapters.single().payload as ParsedNovelPayload).content
        val paragraphs = content.blocks.filterIsInstance<NovelBlock.Paragraph>().map { it.text }

        assertEquals("Android XML Test", result.title)
        assertEquals("Test Author", result.author)
        assertTrue(content.blocks.any { it is NovelBlock.Heading && it.title == "Chapter One" })
        assertTrue(paragraphs.any { it.contains("Android & DOCX runtime.") })
        assertTrue(paragraphs.any { it.contains("Second line.") })
        assertTrue(paragraphs.any { it.contains("Table cell paragraph.") })
    }

    @Test
    fun rejectsExternalDoctypeAndEntityOnAndroidProvider() {
        val source = createArchive(
            "external-doctype.docx",
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0"?>
                    <!DOCTYPE w:document [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val error = runCatching { parser.parse(book(source, "DOCX"), source) }.exceptionOrNull()
        assertNotNull("DOCTYPE must be rejected before DOM parsing", error)
        assertTrue(error!!.message.orEmpty().contains("DOCTYPE/DTD"))
    }

    @Test
    fun rejectsInternalDoctypeOnAndroidProvider() {
        val source = createArchive(
            "internal-doctype.docx",
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0"?>
                    <!DOCTYPE w:document [ <!ENTITY local "expanded"> ]>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>&local;</w:t></w:r></w:p></w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val error = runCatching { parser.parse(book(source, "DOCX"), source) }.exceptionOrNull()
        assertNotNull("Internal DTD must also be rejected", error)
        assertTrue(error!!.message.orEmpty().contains("DOCTYPE/DTD"))
    }

    @Test
    fun parsesEpubXmlAndEscapedTextOnAndroidProvider() {
        val source = createArchive(
            "android-runtime-test.epub",
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0"?>
                    <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                """.trimIndent(),
                "OEBPS/content.opf" to """
                    <?xml version="1.0"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Android EPUB</dc:title></metadata>
                      <manifest><item id="chapter-1" href="Text/chapter.xhtml" media-type="application/xhtml+xml"/></manifest>
                      <spine><itemref idref="chapter-1"/></spine>
                    </package>
                """.trimIndent(),
                "OEBPS/Text/chapter.xhtml" to """
                    <?xml version="1.0"?>
                    <html xmlns="http://www.w3.org/1999/xhtml"><body>
                      <h1>EPUB Chapter</h1><p>Android &amp; EPUB parsing works.</p>
                    </body></html>
                """.trimIndent(),
            ),
        )

        val result = parser.parse(book(source, "EPUB"), source)
        val content = (result.chapters.single().payload as ParsedNovelPayload).content

        assertEquals("Android EPUB", result.title)
        assertTrue(content.blocks.any { it is NovelBlock.Heading && it.title == "EPUB Chapter" })
        assertTrue(content.blocks.any { it is NovelBlock.Paragraph && it.text.contains("Android & EPUB parsing works.") })
    }

    private fun createArchive(name: String, entries: Map<String, String>): File {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (entryName, value) ->
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return File(root, name).apply { writeBytes(bytes.toByteArray()) }
    }

    private fun book(source: File, format: String) = LocalBookEntity(
        bookId = "android-runtime-test-${format.lowercase()}",
        title = "Android XML Test",
        author = "",
        format = format,
        originalFileName = source.name,
        storageRelativePath = "library/android-runtime-test/original/source.${format.lowercase()}",
        coverRelativePath = "",
        fileSizeBytes = source.length(),
        sha256 = "android-runtime-test-hash",
        parseStatus = "PENDING",
        parserVersion = 1,
        importedAt = 1L,
        updatedAt = 1L,
        lastOpenedAt = 0L,
    )
}
