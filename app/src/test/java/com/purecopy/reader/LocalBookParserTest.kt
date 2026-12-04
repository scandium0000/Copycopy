package com.purecopy.reader

import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.data.repository.local.parser.LocalBookContentStore
import com.purecopy.reader.data.repository.local.parser.LocalBookParser
import com.purecopy.reader.data.repository.local.parser.LocalPdfPageSource
import com.purecopy.reader.data.repository.local.parser.LocalPdfPageSourceFactory
import com.purecopy.reader.data.repository.local.parser.ParsedMangaPayload
import com.purecopy.reader.data.repository.local.parser.ParsedNovelPayload
import com.purecopy.reader.domain.model.NovelBlock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalBookParserTest {
    private val root = Files.createTempDirectory("copycopy-parser-test").toFile()
    private val store = LocalBookContentStore(File(root, "library"))
    private val parser = LocalBookParser(store)

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun parsesUtf8BomAndSplitsChineseChapterHeadings() {
        val content = "\uFEFF第一章 初遇\n这是第一段。\n\n这是第二段。\n\n第二章 重逢\n这是第三段。"
        val result = parse("TXT", "novel.txt", content.toByteArray(Charsets.UTF_8))

        assertEquals(2, result.chapters.size)
        assertEquals("第一章 初遇", result.chapters[0].title)
        assertEquals("第二章 重逢", result.chapters[1].title)
        val first = (result.chapters[0].payload as ParsedNovelPayload).content
        assertEquals(2, first.blocks.filterIsInstance<NovelBlock.Paragraph>().size)
    }

    @Test
    fun decodesUtf16LittleEndianWithBom() {
        val content = "第一章 标题\nUTF-16 正文。"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + content.toByteArray(Charsets.UTF_16LE)
        val result = parse("TXT", "utf16.txt", bytes)
        val paragraph = (result.chapters.single().payload as ParsedNovelPayload).content.blocks
            .filterIsInstance<NovelBlock.Paragraph>().single()
        assertEquals("UTF-16 正文。", paragraph.text)
    }

    @Test
    fun decodesGb18030WhenUtf8IsInvalid() {
        val content = "第一章 开始\n这是中文正文。\n\n第二章 继续\n仍然是中文。"
        val bytes = content.toByteArray(Charset.forName("GB18030"))
        val result = parse("TXT", "legacy.txt", bytes)

        assertEquals(2, result.chapters.size)
        val blocks = (result.chapters.first().payload as ParsedNovelPayload).content.blocks
        assertTrue(blocks.filterIsInstance<NovelBlock.Paragraph>().first().text.contains("中文正文"))
    }

    @Test
    fun parsesMarkdownHeadingsAndParagraphs() {
        val content = "# The Novel\n\n## Chapter One\nA **bold** [link](https://example.invalid).\n\n### Scene\nAnother paragraph."
        val result = parse("MARKDOWN", "book.md", content.toByteArray(Charsets.UTF_8))
        val parsed = (result.chapters.single().payload as ParsedNovelPayload).content

        assertEquals(3, parsed.blocks.filterIsInstance<NovelBlock.Heading>().size)
        assertEquals(2, parsed.blocks.filterIsInstance<NovelBlock.Paragraph>().size)
        assertEquals("A bold link.", parsed.blocks.filterIsInstance<NovelBlock.Paragraph>().first().text)
        assertEquals("The Novel", result.title)
    }

    @Test
    fun parsesEpubSpineAndExtractsRelativeImageAsset() {
        val epub = zipOf(
            "META-INF/container.xml" to """
                <?xml version="1.0"?>
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>EPUB Test</dc:title><dc:creator>Author A</dc:creator>
                  </metadata>
                  <manifest>
                    <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img1" href="Images/cover.jpg" media-type="image/jpeg"/>
                  </manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/Text/ch1.xhtml" to """
                <?xml version="1.0"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><body>
                  <h1>Chapter One</h1><p>Hello from EPUB.</p>
                  <p><img src="../Images/cover.jpg" alt="A cover"/></p>
                  <p><img src="https://example.invalid/remote.jpg" alt="Remote"/></p>
                </body></html>
            """.trimIndent().toByteArray(),
            "OEBPS/Images/cover.jpg" to byteArrayOf(1, 2, 3, 4, 5, 6),
        )
        val result = parse("EPUB", "sample.epub", epub)
        val payload = (result.chapters.single().payload as ParsedNovelPayload).content

        assertEquals("EPUB Test", result.title)
        assertEquals("Author A", result.author)
        assertTrue(payload.blocks.any { it is NovelBlock.Paragraph && it.text.contains("Hello from EPUB") })
        assertEquals(1, result.assets.size)
        val illustration = payload.blocks.filterIsInstance<NovelBlock.Illustration>().single()
        assertNotNull(illustration.localPath)
        assertTrue(illustration.localPath!!.contains("/assets/asset-0001.jpg"))
    }

    @Test
    fun parsesDocxTextAndEmbeddedImageRelationship() {
        val docx = zipOf(
            "word/document.xml" to """
                <?xml version="1.0"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Opening</w:t></w:r></w:p>
                    <w:p><w:r><w:t>DOCX paragraph.</w:t></w:r></w:p>
                    <w:p><w:r><w:drawing><a:blip r:embed="rId1"/></w:drawing></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent().toByteArray(),
            "word/_rels/document.xml.rels" to """
                <?xml version="1.0"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="image" Target="media/picture.png"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "word/media/picture.png" to byteArrayOf(9, 8, 7, 6),
        )
        val result = parse("DOCX", "document.docx", docx)
        val payload = (result.chapters.single().payload as ParsedNovelPayload).content

        assertTrue(payload.blocks.any { it is NovelBlock.Heading && it.title == "Opening" })
        assertTrue(payload.blocks.any { it is NovelBlock.Paragraph && it.text == "DOCX paragraph." })
        assertEquals(1, payload.blocks.filterIsInstance<NovelBlock.Illustration>().size)
        assertEquals(1, result.assets.size)
    }

    @Test
    fun parsesCbzPagesInNaturalNumericOrder() {
        val cbz = zipOf(
            "page10.jpg" to byteArrayOf(10, 10),
            "page2.jpg" to byteArrayOf(2, 2),
            "page1.jpg" to byteArrayOf(1, 1),
        )
        val result = parse("CBZ", "comic.cbz", cbz)
        val payload = (result.chapters.single().payload as ParsedMangaPayload).content

        assertEquals(listOf(0, 1, 2), payload.pages.map { it.index })
        assertEquals(3, result.assets.size)
        val pageHashes = result.assets.map { it.sha256 }
        assertEquals(
            listOf(hash(byteArrayOf(1, 1)), hash(byteArrayOf(2, 2)), hash(byteArrayOf(10, 10))),
            pageHashes,
        )
        assertTrue(payload.pages.all { !it.localPath.isNullOrBlank() })
    }

    @Test
    fun rejectsArchivePathTraversal() {
        val malicious = zipOf("../outside.txt" to "nope".toByteArray())
        val file = File(root, "malicious.cbz").apply { writeBytes(malicious) }
        val error = runCatching { parser.parse(book("CBZ", "malicious.cbz"), file) }.exceptionOrNull()

        assertNotNull(error)
        assertFalse(File(root, "outside.txt").exists())
    }

    @Test
    fun writesVersionedChapterPayloadAndPreventsRelativePathEscape() {
        val relative = store.writeChapterJson("book-test", 1, "chapter-0001", "{\"ok\":true}")
        val file = store.resolve(relative)

        assertTrue(file.isFile)
        assertEquals("{\"ok\":true}", file.readText())
        assertTrue(runCatching { store.resolve("../outside.txt") }.isFailure)
    }

    @Test
    fun rejectsDocxDoctypeAndExternalEntity() {
        val docx = zipOf(
            "word/document.xml" to """
                <?xml version="1.0"?>
                <!DOCTYPE w:document [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body>
                </w:document>
            """.trimIndent().toByteArray(),
        )
        val file = File(root, "unsafe.docx").apply { writeBytes(docx) }
        val error = runCatching { parser.parse(book("DOCX", "unsafe.docx"), file) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun rejectsWhitespaceOnlyTextFile() {
        val error = runCatching { parse("TXT", "blank.txt", "  \n\n  ".toByteArray()) }.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun rejectsAssetsThatExceedThePerAssetLimitAndCleansTemporaryFile() {
        val error = runCatching {
            store.storeAsset(
                bookId = "book-test",
                parserVersion = 1,
                assetId = "asset-0001",
                extension = "jpg",
                mimeType = "image/jpeg",
                source = byteArrayOf(1, 2, 3).inputStream(),
                maxBytes = 2L,
            )
        }.exceptionOrNull()
        assertNotNull(error)
        assertFalse(File(root, "library/book-test/content/v1/assets/asset-0001.jpg.part").exists())
    }

    @Test
    fun parsesPdfPagesToVersionedFixedPageAssetsAndClosesSource() {
        val pngPages = listOf(
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2),
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 3, 4),
        )
        lateinit var fakeSource: FakePdfPageSource
        val pdfParser = LocalBookParser(
            contentStore = store,
            pdfPageSourceFactory = LocalPdfPageSourceFactory {
                FakePdfPageSource(pngPages).also { fakeSource = it }
            },
        )
        val file = File(root, "sample.pdf").apply { writeBytes("%PDF-1.7 test".toByteArray()) }
        val result = pdfParser.parse(book("PDF", "sample.pdf"), file)
        val content = (result.chapters.single().payload as ParsedMangaPayload).content

        assertEquals(2, content.pages.size)
        assertEquals(listOf(0, 1), content.pages.map { it.index })
        assertEquals(2, result.assets.size)
        assertTrue(fakeSource.closed)
        content.pages.forEachIndexed { index, page ->
            assertNotNull(page.localPath)
            assertTrue(store.resolve(page.localPath!!).readBytes().contentEquals(pngPages[index]))
        }
    }

    private fun parse(format: String, name: String, bytes: ByteArray) : com.purecopy.reader.data.repository.local.parser.ParsedLocalBook {
        val source = File(root, name).apply { writeBytes(bytes) }
        return parser.parse(book(format, name), source)
    }

    private fun book(format: String, name: String) = LocalBookEntity(
        bookId = "book-test",
        title = "",
        author = "",
        format = format,
        originalFileName = name,
        storageRelativePath = "library/book-test/original/source.${format.lowercase()}",
        coverRelativePath = "",
        fileSizeBytes = 1L,
        sha256 = "test-hash",
        parseStatus = "PENDING",
        parserVersion = 1,
        importedAt = 1L,
        updatedAt = 1L,
        lastOpenedAt = 0L,
    )

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private class FakePdfPageSource(private val pages: List<ByteArray>) : LocalPdfPageSource {
        var closed: Boolean = false
            private set
        override val pageCount: Int get() = pages.size
        override fun renderPageAsPng(pageIndex: Int): ByteArray = pages[pageIndex]
        override fun close() { closed = true }
    }

}
