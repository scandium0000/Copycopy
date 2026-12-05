package com.purecopy.reader.data.repository.local.parser

import android.util.Xml
import com.purecopy.reader.core.database.LocalAssetEntity
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.data.repository.local.LocalBookFormat
import com.purecopy.reader.domain.model.MangaChapterContent
import com.purecopy.reader.domain.model.MangaPage
import com.purecopy.reader.domain.model.NovelBlock
import com.purecopy.reader.domain.model.NovelChapterContent
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

sealed interface ParsedChapterPayload

data class ParsedNovelPayload(val content: NovelChapterContent) : ParsedChapterPayload

data class ParsedMangaPayload(val content: MangaChapterContent) : ParsedChapterPayload

data class ParsedLocalChapter(
    val chapterId: String,
    val title: String,
    val orderIndex: Int,
    val sourceCharLength: Int,
    val payload: ParsedChapterPayload,
)

data class ParsedLocalBook(
    val title: String,
    val author: String,
    val chapters: List<ParsedLocalChapter>,
    val assets: List<LocalAssetEntity>,
)

/** Version-1 parser for text, Markdown, EPUB, DOCX, CBZ, PDF and DRM-free MOBI7. */
class LocalBookParser(
    private val contentStore: LocalBookContentStore,
    pdfPageSourceFactory: LocalPdfPageSourceFactory? = null,
) {

    private val pdfParser = LocalPdfDocumentParser(
        contentStore = contentStore,
        pageSourceFactory = pdfPageSourceFactory ?: AndroidPdfPageSourceFactory,
    )
    private val mobiReader = MobipocketDocumentReader()

    fun parse(book: LocalBookEntity, originalFile: File): ParsedLocalBook {
        require(originalFile.isFile) { "Original local-book file does not exist" }
        require(originalFile.length() > 0L) { "Original local-book file is empty" }
        require(book.parserVersion > 0) { "Invalid parser version" }
        require(BOOK_ID.matches(book.bookId)) { "Invalid book id" }

        val assets = LinkedHashMap<String, LocalAssetEntity>()
        val parsed = when (runCatching { LocalBookFormat.valueOf(book.format) }.getOrElse { throw IllegalArgumentException("Unsupported book format") }) {
            LocalBookFormat.TXT -> parsePlainText(book, decodeText(originalFile))
            LocalBookFormat.MARKDOWN -> parseMarkdown(book, decodeText(originalFile))
            LocalBookFormat.EPUB -> parseEpub(book, originalFile, assets)
            LocalBookFormat.DOCX -> parseDocx(book, originalFile, assets)
            LocalBookFormat.CBZ -> parseCbz(book, originalFile, assets)
            LocalBookFormat.PDF -> pdfParser.parse(book, originalFile)
            LocalBookFormat.MOBI -> parseMobi(book, originalFile)
        }
        require(parsed.chapters.isNotEmpty()) { "No readable chapters were found" }
        return parsed.copy(assets = (parsed.assets + assets.values).distinctBy { it.assetId })
    }

    private fun parsePlainText(book: LocalBookEntity, source: String): ParsedLocalBook {
        val normalized = normalizeText(source)
        val segments = splitTextIntoChapters(normalized)
        val chapters = segments.mapIndexed { index, segment ->
            val lines = segment.text.lines().toMutableList()
            val first = lines.firstOrNull()?.trim().orEmpty()
            val title = first.takeIf(::isChapterHeading) ?: "第${index + 1}章"
            if (first == title) lines.removeAt(0)
            val body = lines.joinToString("\n").trim()
            val blocks = textParagraphBlocks(body)
            if (blocks.isEmpty()) throw IllegalArgumentException("Text document contains no readable paragraphs")
            novelChapter(index, title, blocks)
        }
        return ParsedLocalBook(book.title.ifBlank { fileTitle(book.originalFileName) }, book.author, chapters, emptyList())
    }

    private fun parseMarkdown(book: LocalBookEntity, source: String): ParsedLocalBook {
        val lines = normalizeText(source).lines()
        val blocks = mutableListOf<NovelBlock>()
        val sections = mutableListOf<Pair<String, Int>>()
        val paragraph = StringBuilder()
        var sourceOffset = 0
        var sectionIndex = 0
        var codeFence: String? = null

        fun flushParagraph() {
            val value = paragraph.toString().trim()
            if (value.isNotEmpty()) {
                blocks += NovelBlock.Paragraph(value, sourceOffset)
                sourceOffset += value.length + 1
            }
            paragraph.clear()
        }

        lines.forEach { rawLine ->
            val line = rawLine.trimEnd()
            val fence = line.trim().takeIf { it.startsWith("```") || it.startsWith("~~~") }
            if (fence != null) {
                if (codeFence == null) {
                    flushParagraph()
                    codeFence = fence.take(3)
                } else if (fence.startsWith(codeFence!!)) {
                    flushParagraph()
                    codeFence = null
                } else {
                    paragraph.append(line).append('\n')
                }
            } else if (codeFence == null && line.matches(MARKDOWN_HEADING)) {
                flushParagraph()
                val heading = line.trim().replace(Regex("^#{1,6}\\s*"), "").replace(Regex("\\s+#+$"), "").trim()
                if (heading.isNotEmpty()) {
                    sectionIndex += 1
                    sections += heading to blocks.size
                    blocks += NovelBlock.Heading(heading, sectionIndex)
                    sourceOffset += heading.length + 1
                }
            } else if (line.isBlank()) {
                flushParagraph()
            } else {
                val clean = if (codeFence == null) {
                    markdownInlineToText(
                        line.trimStart().replace(Regex("^>\\s?"), "").replace(Regex("^[-*+]\\s+"), "• "),
                    )
                } else line
                paragraph.append(clean).append('\n')
            }
        }
        flushParagraph()
        if (blocks.isEmpty()) throw IllegalArgumentException("Markdown file contains no readable text")
        val documentTitle = lines.firstNotNullOfOrNull { line ->
            MARKDOWN_TITLE.matchEntire(line.trim())?.groupValues?.getOrNull(1)?.trim()?.takeIf(String::isNotBlank)
        }
        val chapterTitle = documentTitle ?: fileTitle(book.originalFileName)
        val chapter = ParsedLocalChapter(
            chapterId = chapterId(0),
            title = chapterTitle,
            orderIndex = 0,
            sourceCharLength = sourceOffset,
            payload = ParsedNovelPayload(
                NovelChapterContent(
                    volumeId = chapterId(0),
                    volumeName = chapterTitle,
                    blocks = blocks,
                    sectionTitles = sections,
                ),
            ),
        )
        return ParsedLocalBook(documentTitle ?: book.title.ifBlank { chapterTitle }, book.author, listOf(chapter), emptyList())
    }

    private fun parseMobi(book: LocalBookEntity, file: File): ParsedLocalBook {
        val document = mobiReader.read(file)
        val htmlText = mobipocketHtmlToText(document.text)
        val enrichedBook = book.copy(
            title = document.title.ifBlank { book.title },
            author = document.author.ifBlank { book.author },
        )
        return parsePlainText(enrichedBook, htmlText).copy(
            title = document.title.ifBlank { book.title.ifBlank { fileTitle(book.originalFileName) } },
            author = document.author.ifBlank { book.author },
        )
    }

    /** Converts the supported MOBI7 HTML subset into reader paragraphs without loading resources. */
    private fun mobipocketHtmlToText(source: String): String {
        val withoutUnsafeOrLargeSections = source
            .replace(Regex("(?is)<script\\b[^>]*>.*?</script\\s*>"), "\n")
            .replace(Regex("(?is)<style\\b[^>]*>.*?</style\\s*>"), "\n")
            .replace(Regex("(?s)<!--.*?-->"), "")
        val withParagraphBreaks = withoutUnsafeOrLargeSections
            .replace(Regex("(?i)<\\s*br\\b[^>]*>|<\\s*hr\\b[^>]*>"), "\n")
            .replace(Regex("(?i)</\\s*(p|div|h[1-6]|li|tr|blockquote|section|article)\\s*>"), "\n\n")
            .replace(Regex("(?i)<\\s*(p|div|h[1-6]|li|blockquote|section|article)\\b[^>]*>"), "\n")
            .replace(Regex("(?s)<[^>]{0,4096}>"), "")
        return decodeHtmlEntities(withParagraphBreaks)
            .replace('\u00A0', ' ')
            .replace(Regex("[\\t ]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun decodeHtmlEntities(source: String): String = source.replace(
        Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp|rsquo|lsquo|rdquo|ldquo|mdash|ndash|hellip|copy|reg);", RegexOption.IGNORE_CASE),
    ) { match ->
        val name = match.groupValues[1]
        when {
            name.startsWith("#x", true) -> runCatching {
                String(Character.toChars(name.substring(2).toInt(16)))
            }.getOrDefault("�")
            name.startsWith("#") -> runCatching {
                String(Character.toChars(name.substring(1).toInt()))
            }.getOrDefault("�")
            else -> when (name.lowercase(Locale.ROOT)) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "rsquo" -> "’"
                "lsquo" -> "‘"
                "rdquo" -> "”"
                "ldquo" -> "“"
                "mdash" -> "—"
                "ndash" -> "–"
                "hellip" -> "…"
                "copy" -> "©"
                "reg" -> "®"
                else -> match.value
            }
        }
    }

    private fun parseDocx(
        book: LocalBookEntity,
        file: File,
        assets: MutableMap<String, LocalAssetEntity>,
    ): ParsedLocalBook {
        ZipArchive(file).use { archive ->
            val documentBytes = archive.readRequired("word/document.xml", MAX_XML_BYTES)
            val document = parseXml(documentBytes)
            val relationships = readRelationships(archive, "word/_rels/document.xml.rels", "word/document.xml")
            val body = document.getElementsByTagNameNS("*", "body").item(0)
                ?: document.documentElement
            val paragraphs = body.descendants().filter { it.isElement("p") }
            val blocks = mutableListOf<NovelBlock>()
            val sections = mutableListOf<Pair<String, Int>>()
            var offset = 0
            var sectionIndex = 0
            paragraphs.forEach { paragraph ->
                val text = wordParagraphText(paragraph).trim()
                val style = paragraph.descendants().firstOrNull { it.isElement("pStyle") }
                    ?.attributeByLocalName("val").orEmpty()
                if (text.isNotEmpty()) {
                    if (style.startsWith("Heading", ignoreCase = true) || style.equals("Title", true)) {
                        sectionIndex += 1
                        sections += text to blocks.size
                        blocks += NovelBlock.Heading(text, sectionIndex)
                    } else {
                        blocks += NovelBlock.Paragraph(text, offset)
                    }
                    offset += text.length + 1
                }
                val embeddedImages = paragraph.descendants().filter { it.isElement("blip") }
                for (imageNode in embeddedImages) {
                    val relId = imageNode.attributeByLocalName("embed") ?: continue
                    val path = relationships[relId] ?: continue
                    val local = copyAssetFromZip(book, archive, path, assets) ?: continue
                    blocks += NovelBlock.Illustration(
                        imageUrl = "",
                        localPath = local,
                        caption = "",
                        charOffset = offset,
                    )
                }
            }
            if (blocks.isEmpty()) throw IllegalArgumentException("DOCX document contains no readable paragraphs")
            val title = readDocxCoreProperty(archive, "title")?.takeIf { it.isNotBlank() }
                ?: fileTitle(book.originalFileName)
            val author = readDocxCoreProperty(archive, "creator")?.takeIf { it.isNotBlank() }
                ?: book.author
            val chapter = ParsedLocalChapter(
                chapterId = chapterId(0),
                title = title,
                orderIndex = 0,
                sourceCharLength = offset,
                payload = ParsedNovelPayload(
                    NovelChapterContent(
                        volumeId = chapterId(0),
                        volumeName = title,
                        blocks = blocks,
                        sectionTitles = sections,
                    ),
                ),
            )
            return ParsedLocalBook(title.ifBlank { book.title }, author, listOf(chapter), emptyList())
        }
    }

    private fun parseEpub(
        book: LocalBookEntity,
        file: File,
        assets: MutableMap<String, LocalAssetEntity>,
    ): ParsedLocalBook {
        ZipArchive(file).use { archive ->
            val container = parseXml(archive.readRequired("META-INF/container.xml", MAX_XML_BYTES))
            val rootFile = container.getElementsByTagNameNS("*", "rootfile").item(0)
                ?.let { (it as Element).getAttribute("full-path") }
                ?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("EPUB package document is missing")
            val packagePath = normalizeArchiveTarget("", rootFile)
            val packageDoc = parseXml(archive.readRequired(packagePath, MAX_XML_BYTES))
            val packageDirectory = packagePath.substringBeforeLast('/', "")
            val manifest = LinkedHashMap<String, ManifestItem>()
            packageDoc.getElementsByTagNameNS("*", "item").forEachNode { node ->
                val element = node as Element
                val id = element.getAttribute("id")
                val href = element.getAttribute("href")
                val mediaType = element.getAttribute("media-type")
                if (id.isNotBlank() && href.isNotBlank() && !isExternalResource(href)) {
                    manifest[id] = ManifestItem(
                        id = id,
                        path = normalizeArchiveTarget(packageDirectory, href),
                        mediaType = mediaType,
                    )
                }
            }
            val spine = packageDoc.getElementsByTagNameNS("*", "itemref")
            val spineItems = (0 until spine.length).mapNotNull { index ->
                val idRef = (spine.item(index) as Element).getAttribute("idref")
                manifest[idRef]
            }.filterNot { item ->
                item.mediaType.contains("nav", ignoreCase = true) || item.mediaType == "application/x-dtbncx+xml"
            }
            if (spineItems.isEmpty()) throw IllegalArgumentException("EPUB spine contains no readable chapters")

            val metadata = packageDoc.getElementsByTagNameNS("*", "title").item(0)?.textContent?.trim().orEmpty()
            val author = packageDoc.getElementsByTagNameNS("*", "creator").item(0)?.textContent?.trim().orEmpty()
            val chapters = spineItems.mapIndexedNotNull { index, item ->
                val chapterDoc = parseXml(archive.readRequired(item.path, MAX_XML_BYTES))
                val body = chapterDoc.getElementsByTagNameNS("*", "body").item(0)
                    ?: chapterDoc.documentElement
                val blocks = mutableListOf<NovelBlock>()
                val sections = mutableListOf<Pair<String, Int>>()
                val offset = intArrayOf(0)
                var sectionIndex = 0
                collectXhtmlBlocks(
                    node = body,
                    archive = archive,
                    basePath = item.path.substringBeforeLast('/', ""),
                    book = book,
                    assets = assets,
                    blocks = blocks,
                    sections = sections,
                    offset = offset,
                    sectionIndex = { sectionIndex++ },
                )
                if (blocks.isEmpty()) return@mapIndexedNotNull null
                val heading = blocks.filterIsInstance<NovelBlock.Heading>().firstOrNull()?.title
                val title = heading?.takeIf { it.isNotBlank() }
                    ?: item.path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "第${index + 1}章" }
                val id = chapterId(index)
                ParsedLocalChapter(
                    chapterId = id,
                    title = title,
                    orderIndex = index,
                    sourceCharLength = offset[0],
                    payload = ParsedNovelPayload(
                        NovelChapterContent(
                            volumeId = id,
                            volumeName = title,
                            prevVolumeId = null,
                            nextVolumeId = null,
                            blocks = blocks,
                            sectionTitles = sections,
                        ),
                    ),
                )
            }
            if (chapters.isEmpty()) throw IllegalArgumentException("EPUB contains no readable XHTML content")
            val linked = chapters.mapIndexed { index, chapter ->
                val payload = (chapter.payload as ParsedNovelPayload).content
                chapter.copy(
                    payload = ParsedNovelPayload(
                        payload.copy(
                            prevVolumeId = chapters.getOrNull(index - 1)?.chapterId,
                            nextVolumeId = chapters.getOrNull(index + 1)?.chapterId,
                        ),
                    ),
                )
            }
            val title = metadata.ifBlank { fileTitle(book.originalFileName) }
            return ParsedLocalBook(title.ifBlank { book.title }, author.ifBlank { book.author }, linked, emptyList())
        }
    }

    private fun parseCbz(
        book: LocalBookEntity,
        file: File,
        assets: MutableMap<String, LocalAssetEntity>,
    ): ParsedLocalBook {
        ZipArchive(file).use { archive ->
            val images = archive.entries
                .filter { !it.isDirectory && isImagePath(it.name) }
                .sortedWith(NATURAL_ENTRY_ORDER)
            if (images.isEmpty()) throw IllegalArgumentException("CBZ archive contains no supported image pages")
            if (images.size > MAX_CBZ_PAGES) throw IllegalArgumentException("CBZ contains too many image pages")
            val pages = images.mapIndexed { index, entry ->
                val localPath = copyAssetFromZip(book, archive, entry.name, assets)
                    ?: throw IllegalArgumentException("Unable to extract CBZ page")
                MangaPage(index = index, imageUrl = "", localPath = localPath)
            }
            val id = chapterId(0)
            val title = book.title.ifBlank { fileTitle(book.originalFileName) }
            val chapter = ParsedLocalChapter(
                chapterId = id,
                title = title,
                orderIndex = 0,
                sourceCharLength = 0,
                payload = ParsedMangaPayload(
                    MangaChapterContent(
                        chapterId = id,
                        chapterName = title,
                        pages = pages,
                    ),
                ),
            )
            return ParsedLocalBook(title, book.author, listOf(chapter), emptyList())
        }
    }

    private fun collectXhtmlBlocks(
        node: Node,
        archive: ZipArchive,
        basePath: String,
        book: LocalBookEntity,
        assets: MutableMap<String, LocalAssetEntity>,
        blocks: MutableList<NovelBlock>,
        sections: MutableList<Pair<String, Int>>,
        offset: IntArray,
        sectionIndex: () -> Int,
    ) {
        val children = node.childNodes
        for (index in 0 until children.length) {
            val child = children.item(index)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val element = child as Element
            val name = element.localName?.lowercase(Locale.ROOT) ?: element.tagName.substringAfter(':').lowercase(Locale.ROOT)
            when {
                name in setOf("script", "style", "nav", "svg", "head") -> Unit
                name == "img" -> {
                    val source = element.getAttribute("src").ifBlank {
                        element.getAttributeNS("http://www.w3.org/1999/xlink", "href")
                    }
                    if (source.isNotBlank() && !isExternalResource(source)) {
                        val archivePath = normalizeArchiveTarget(basePath, source)
                        val local = copyAssetFromZip(book, archive, archivePath, assets)
                        if (local != null) {
                            blocks += NovelBlock.Illustration(
                                imageUrl = "",
                                localPath = local,
                                caption = element.getAttribute("alt"),
                                charOffset = offset[0],
                            )
                        }
                    }
                }
                name.matches(Regex("h[1-6]")) -> {
                    val text = element.textContent.normalizeInlineText()
                    if (text.isNotBlank()) {
                        val section = sectionIndex()
                        sections += text to blocks.size
                        blocks += NovelBlock.Heading(text, section)
                        offset[0] += text.length + 1
                    }
                }
                name in setOf("p", "li", "blockquote", "pre") -> {
                    val inline = StringBuilder()
                    fun flushInline() {
                        val text = inline.toString().normalizeInlineText()
                        if (text.isNotBlank()) {
                            blocks += NovelBlock.Paragraph(text, offset[0])
                            offset[0] += text.length + 1
                        }
                        inline.clear()
                    }
                    fun appendInline(current: Node) {
                        when (current.nodeType) {
                            Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> inline.append(current.nodeValue.orEmpty())
                            Node.ELEMENT_NODE -> {
                                val childElement = current as Element
                                val childName = childElement.localName?.lowercase(Locale.ROOT)
                                    ?: childElement.tagName.substringAfter(':').lowercase(Locale.ROOT)
                                if (childName == "img") {
                                    flushInline()
                                    val source = childElement.getAttribute("src").ifBlank {
                                        childElement.getAttributeNS("http://www.w3.org/1999/xlink", "href")
                                    }
                                    if (source.isNotBlank() && !isExternalResource(source)) {
                                        val path = normalizeArchiveTarget(basePath, source)
                                        copyAssetFromZip(book, archive, path, assets)?.let { local ->
                                            blocks += NovelBlock.Illustration("", local, childElement.getAttribute("alt"), offset[0])
                                        }
                                    }
                                } else if (childName == "br") {
                                    inline.append('\n')
                                } else if (childName !in setOf("script", "style")) {
                                    val nested = current.childNodes
                                    for (nestedIndex in 0 until nested.length) appendInline(nested.item(nestedIndex))
                                }
                            }
                        }
                    }
                    for (childIndex in 0 until childrenSafeLength(element)) appendInline(element.childNodes.item(childIndex))
                    flushInline()
                }
                else -> collectXhtmlBlocks(
                    child, archive, basePath, book, assets, blocks, sections, offset, sectionIndex,
                )
            }
        }
    }

    private fun copyAssetFromZip(
        book: LocalBookEntity,
        archive: ZipArchive,
        path: String,
        assets: MutableMap<String, LocalAssetEntity>,
    ): String? {
        assets[path]?.let { return it.storageRelativePath }
        val entry = archive.find(path) ?: return null
        if (entry.isDirectory) return null
        if (!isImagePath(path)) return null
        val nextId = "asset-%04d".format(Locale.ROOT, assets.size + 1)
        val extension = path.substringAfterLast('.', "bin").lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z0-9]{1,8}")) } ?: "bin"
        val mime = mimeTypeForExtension(extension)
        val stored = archive.open(entry).use { input ->
            contentStore.storeAsset(book.bookId, book.parserVersion, nextId, extension, mime, input)
        }
        assets[path] = stored
        return stored.storageRelativePath
    }

    private fun readRelationships(
        archive: ZipArchive,
        relationshipPath: String,
        sourcePath: String,
    ): Map<String, String> {
        val entry = archive.find(relationshipPath) ?: return emptyMap()
        val document = parseXml(archive.read(entry, MAX_XML_BYTES))
        val sourceDirectory = sourcePath.substringBeforeLast('/', "")
        val relationships = mutableMapOf<String, String>()
        document.getElementsByTagNameNS("*", "Relationship").forEachNode { node ->
            val element = node as Element
            if (element.getAttribute("TargetMode").equals("External", true)) return@forEachNode
            val id = element.getAttribute("Id")
            val target = element.getAttribute("Target")
            if (id.isNotBlank() && target.isNotBlank()) {
                relationships[id] = normalizeArchiveTarget(sourceDirectory, target)
            }
        }
        return relationships
    }

    private fun readDocxCoreProperty(archive: ZipArchive, property: String): String? {
        val entry = archive.find("docProps/core.xml") ?: return null
        val doc = parseXml(archive.read(entry, MAX_XML_BYTES))
        return doc.getElementsByTagNameNS("*", property).item(0)?.textContent?.trim()
    }

    private fun wordParagraphText(paragraph: Node): String {
        val result = StringBuilder()
        fun visit(node: Node) {
            when (node.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> if (node.parentNode?.isElement("t") == true) result.append(node.nodeValue.orEmpty())
                Node.ELEMENT_NODE -> when {
                    node.isElement("tab") -> result.append('\t')
                    node.isElement("br") -> result.append('\n')
                    else -> {
                        val children = node.childNodes
                        for (index in 0 until children.length) visit(children.item(index))
                    }
                }
            }
        }
        visit(paragraph)
        return result.toString().normalizeInlineText()
    }

    private fun textParagraphBlocks(text: String): List<NovelBlock> {
        val blocks = mutableListOf<NovelBlock>()
        var offset = 0
        text.replace("\r\n", "\n").replace('\r', '\n')
            .split(Regex("\\n[\\t ]*\\n+"))
            .map(String::trim)
            .filter(String::isNotEmpty)
            .forEach { paragraph ->
                blocks += NovelBlock.Paragraph(paragraph, offset)
                offset += paragraph.length + 1
            }
        return blocks
    }

    private fun novelChapter(
        index: Int,
        title: String,
        blocks: List<NovelBlock>,
    ): ParsedLocalChapter {
        val id = chapterId(index)
        val length = blocks.sumOf { block ->
            when (block) {
                is NovelBlock.Heading -> block.title.length
                is NovelBlock.Paragraph -> block.text.length
                is NovelBlock.Illustration -> 0
            }
        }
        val sections = blocks.mapIndexedNotNull { blockIndex, block ->
            (block as? NovelBlock.Heading)?.let { it.title to blockIndex }
        }
        return ParsedLocalChapter(
            chapterId = id,
            title = title.ifBlank { "第${index + 1}章" },
            orderIndex = index,
            sourceCharLength = length,
            payload = ParsedNovelPayload(
                NovelChapterContent(
                    volumeId = id,
                    volumeName = title,
                    blocks = blocks,
                    sectionTitles = sections,
                ),
            ),
        )
    }

    private fun splitTextIntoChapters(text: String): List<TextSegment> {
        val lines = text.lines()
        val headings = lines.mapIndexedNotNull { index, raw ->
            val line = raw.trim()
            if (line.length in 2..80 && isChapterHeading(line)) index to line else null
        }
        if (headings.size < 2 || headings.first().first > 20) return listOf(TextSegment(text))
        val starts = headings.map { it.first }
        return starts.mapIndexed { index, start ->
            val end = starts.getOrNull(index + 1) ?: lines.size
            TextSegment(lines.subList(start, end).joinToString("\n"))
        }.filter { it.text.isNotBlank() }
    }

    private fun isChapterHeading(value: String): Boolean = CHAPTER_HEADING.matches(value.trim())

    private fun decodeText(file: File): String {
        require(file.length() <= MAX_TEXT_BYTES) { "Text document exceeds the supported size limit" }
        val bytes = file.readBytes()
        if (bytes.isEmpty()) throw IllegalArgumentException("Text document is empty")
        return decodeBytes(bytes).removePrefix("\uFEFF")
    }

    private fun decodeBytes(bytes: ByteArray): String {
        if (bytes.size >= 4 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0xFE.toByte() && bytes[3] == 0xFF.toByte()
        ) {
            return decodeStrict(bytes.copyOfRange(4, bytes.size), Charset.forName("UTF-32BE"))
        }
        if (bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() &&
            bytes[2] == 0x00.toByte() && bytes[3] == 0x00.toByte()
        ) {
            return decodeStrict(bytes.copyOfRange(4, bytes.size), Charset.forName("UTF-32LE"))
        }
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return decodeStrict(bytes.copyOfRange(3, bytes.size), StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return decodeStrict(bytes.copyOfRange(2, bytes.size), StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return decodeStrict(bytes.copyOfRange(2, bytes.size), StandardCharsets.UTF_16BE)
        }
        val candidates = listOf("UTF-8", "GB18030", "Big5", "windows-1252")
        for (candidate in candidates) {
            try {
                val charset = Charset.forName(candidate)
                return decodeStrict(bytes, charset)
            } catch (_: CharacterCodingException) {
                // Try the next deterministic fallback.
            } catch (_: IllegalArgumentException) {
                // Charset is not available on this runtime.
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String =
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()

    private fun normalizeText(value: String): String = Normalizer.normalize(
        value.replace("\u0000", "").replace("\r\n", "\n").replace('\r', '\n'),
        Normalizer.Form.NFC,
    ).trim()

    private fun String.normalizeInlineText(): String =
        replace(Regex("[\\t\\u00A0 ]+"), " ").replace(Regex("\\s*\\n\\s*"), " ").trim()

    private fun fileTitle(fileName: String): String =
        fileName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "未命名书籍" }

    private fun chapterId(index: Int): String = "chapter-%04d".format(Locale.ROOT, index + 1)

    private fun isExternalResource(value: String): Boolean =
        value.startsWith("//") || Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(value.trim())

    private fun isImagePath(path: String): Boolean {
        val name = path.substringAfterLast('/')
        if (name.startsWith("._") || path.split('/').any { it.equals("__MACOSX", true) }) return false
        return path.substringAfterLast('.', "").lowercase(Locale.ROOT) in SUPPORTED_IMAGE_EXTENSIONS
    }

    private fun markdownInlineToText(value: String): String = value
        .replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        .replace(Regex("(`{1,3})(.*?)\\1"), "$2")
        .replace(Regex("(\\*\\*|__)(.+?)\\1"), "$2")
        .replace(Regex("(~~)(.+?)\\1"), "$2")
        .replace(Regex("(?<!\\w)([*!_])([^\\n]+?)\\1(?!\\w)"), "$2")

    private fun mimeTypeForExtension(extension: String): String = when (extension.lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "avif" -> "image/avif"
        "bmp" -> "image/bmp"
        else -> "application/octet-stream"
    }

    private fun parseXml(bytes: ByteArray): org.w3c.dom.Document {
        require(bytes.isNotEmpty()) { "XML 文档为空" }
        require(bytes.size <= MAX_XML_BYTES) { "XML 文档超过允许的大小限制" }

        val factory = DocumentBuilderFactory.newInstance()
        val isAndroidXmlProvider = factory.javaClass.name ==
            "org.apache.harmony.xml.parsers.DocumentBuilderFactoryImpl"

        factory.isNamespaceAware = true
        // XInclude is not used by EPUB/DOCX parsing and is disabled by default on Android.
        runCatching { factory.isXIncludeAware = false }
        runCatching { factory.isExpandEntityReferences = false }

        if (isAndroidXmlProvider) {
            // Android's JAXP provider does not implement Xerces/JAXP security features.
            // Preflight with Android's platform pull parser instead: with DOCDECL processing
            // disabled, nextToken() still reports DOCDECL, allowing us to reject it safely.
            rejectDoctypeWithAndroidPullParser(bytes)
        } else {
            // Keep strict JAXP hardening on providers that implement these standard features.
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            runCatching {
                factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
            }
            runCatching {
                factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
            }
        }

        val builder = factory.newDocumentBuilder()
        // Defense in depth: never resolve an external resource, even if a provider behaves
        // unexpectedly. Android's DTD preflight above rejects declarations before this point.
        builder.setEntityResolver { _, _ ->
            throw SAXException("External XML entities are not permitted")
        }
        builder.setErrorHandler(object : DefaultHandler() {
            override fun warning(exception: SAXParseException) = throw exception
            override fun error(exception: SAXParseException) = throw exception
            override fun fatalError(exception: SAXParseException) = throw exception
        })
        return try {
            builder.parse(InputSource(ByteArrayInputStream(bytes)))
        } catch (error: SAXException) {
            throw IllegalArgumentException("XML 文档格式无效或包含不支持的 XML 声明", error)
        }
    }

    private fun rejectDoctypeWithAndroidPullParser(bytes: ByteArray) {
        val parser = Xml.newPullParser()
        try {
            // Android documents that FEATURE_PROCESS_DOCDECL=false leaves DTDs unprocessed
            // while nextToken() reports a DOCDECL event. Reject that event before DOM parsing.
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(ByteArrayInputStream(bytes), null)
            while (true) {
                when (parser.nextToken()) {
                    XmlPullParser.DOCDECL ->
                        throw IllegalArgumentException("XML 文档包含不允许的 DOCTYPE/DTD 声明")
                    XmlPullParser.END_DOCUMENT -> return
                }
            }
        } catch (error: IllegalArgumentException) {
            throw error
        } catch (error: Exception) {
            throw IllegalArgumentException("XML 文档格式无效或包含不支持的实体引用", error)
        }
    }

    private fun normalizeArchiveTarget(baseDirectory: String, rawTarget: String): String {
        val target = URLDecoder.decode(rawTarget.substringBefore('#').substringBefore('?').replace("+", "%2B"), "UTF-8")
        require(target.isNotBlank() && !target.startsWith('/') && !target.contains('\\')) {
            "Archive resource path is invalid"
        }
        require(!target.substringBefore('/').contains(':')) { "Archive resource path is absolute or external" }
        val stack = baseDirectory.split('/').filter(String::isNotBlank).toMutableList()
        target.split('/').forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    require(stack.isNotEmpty()) { "Archive path escapes the document root" }
                    stack.removeAt(stack.lastIndex)
                }
                else -> stack += segment
            }
        }
        require(stack.isNotEmpty()) { "Archive resource path resolves to the archive root" }
        return stack.joinToString("/")
    }

    private fun Node.isElement(localName: String): Boolean =
        nodeType == Node.ELEMENT_NODE && (this.localName == localName || nodeName.substringAfter(':') == localName)

    private fun Node.attributeByLocalName(name: String): String? {
        if (nodeType != Node.ELEMENT_NODE) return null
        val attributes = (this as Element).attributes
        for (index in 0 until attributes.length) {
            val attribute = attributes.item(index)
            if (attribute.localName == name || attribute.nodeName.substringAfter(':') == name) {
                return attribute.nodeValue
            }
        }
        return null
    }

    private fun Node.descendants(): List<Node> {
        val result = mutableListOf<Node>()
        fun visit(node: Node) {
            val children = node.childNodes
            for (index in 0 until children.length) {
                val child = children.item(index)
                result += child
                visit(child)
            }
        }
        visit(this)
        return result
    }

    private inline fun NodeList.forEachNode(block: (Node) -> Unit) {
        for (index in 0 until length) block(item(index))
    }

    private fun childrenSafeLength(element: Element): Int = element.childNodes.length

    private data class TextSegment(val text: String)
    private data class ManifestItem(val id: String, val path: String, val mediaType: String)

    private class ZipArchive(file: File) : AutoCloseable {
        private val zip = ZipFile(file)
        val entries: List<ZipEntry>
        private val byName: Map<String, ZipEntry>

        init {
            val all = mutableListOf<ZipEntry>()
            val names = mutableSetOf<String>()
            val enumeration = zip.entries()
            var totalBytes = 0L
            while (enumeration.hasMoreElements()) {
                val entry = enumeration.nextElement()
                val normalized = validateEntryName(entry.name)
                if (!names.add(normalized)) throw IllegalArgumentException("Archive contains duplicate normalized paths")
                if (all.size >= MAX_ARCHIVE_ENTRIES) throw IllegalArgumentException("Archive contains too many entries")
                val size = entry.size
                if (!entry.isDirectory && size >= 0L) {
                    if (size > MAX_ARCHIVE_ENTRY_BYTES) throw IllegalArgumentException("Archive entry exceeds the size limit")
                    totalBytes += size
                    if (totalBytes > MAX_ARCHIVE_TOTAL_BYTES) throw IllegalArgumentException("Archive expands beyond the size limit")
                    val compressed = entry.compressedSize
                    if (size > 1024L * 1024L && compressed > 0L && size / compressed.coerceAtLeast(1L) > MAX_COMPRESSION_RATIO) {
                        throw IllegalArgumentException("Archive compression ratio is suspicious")
                    }
                }
                all += entry
            }
            entries = all
            byName = all.associateBy { validateEntryName(it.name) }
        }

        fun find(path: String): ZipEntry? = byName[path]

        fun readRequired(path: String, maxBytes: Int): ByteArray =
            read(find(path) ?: throw IllegalArgumentException("Archive is missing required entry: $path"), maxBytes)

        fun read(entry: ZipEntry, maxBytes: Int): ByteArray = open(entry).use { input ->
            val output = ByteArrayOutputStream(minOf(entry.size.coerceAtLeast(0L), maxBytes.toLong()).toInt())
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) throw IllegalArgumentException("Archive XML entry exceeds the size limit")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }

        fun open(entry: ZipEntry): InputStream = zip.getInputStream(entry)

        override fun close() = zip.close()

        private fun validateEntryName(rawName: String): String {
            require(rawName.isNotBlank() && !rawName.startsWith('/') && !rawName.contains('\\')) {
                "Archive contains an absolute or invalid entry path"
            }
            val segments = rawName.split('/').filter(String::isNotEmpty)
            require(segments.none { it == "." || it == ".." || it.contains(':') }) {
                "Archive contains a path traversal entry"
            }
            require(segments.isNotEmpty()) { "Archive contains an invalid entry path" }
            return segments.joinToString("/")
        }
    }

    companion object {
        private const val MAX_TEXT_BYTES = 64L * 1024L * 1024L
        private const val MAX_XML_BYTES = 16 * 1024 * 1024
        private const val MAX_ARCHIVE_ENTRIES = 25_000
        private const val MAX_ARCHIVE_ENTRY_BYTES = 128L * 1024L * 1024L
        private const val MAX_ARCHIVE_TOTAL_BYTES = 512L * 1024L * 1024L
        private const val MAX_COMPRESSION_RATIO = 500L
        private const val MAX_CBZ_PAGES = 10_000
        private val BOOK_ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val MARKDOWN_HEADING = Regex("^#{1,6}\\s+.+$")
        private val MARKDOWN_TITLE = Regex("^#\\s+(.+?)\\s*#*$")
        private val CHAPTER_HEADING = Regex(
            "^(第[0-9零〇一二两三四五六七八九十百千万廿卅]+[章节回卷部篇].{0,70}|" +
                "(?:chapter|part|book)\\s+[0-9ivxlcdm]+(?:\\s*[:：.、-].*)?|" +
                "序章|前言|楔子|序幕|终章|尾声|后记|番外(?:篇)?(?:\\s*\\d+)?|" +
                "prologue|epilogue|foreword|afterword|interlude)$",
            RegexOption.IGNORE_CASE,
        )
        private val SUPPORTED_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "svg", "tif", "tiff")
    }
}

private val NATURAL_ENTRY_ORDER: Comparator<ZipEntry> = Comparator { left, right ->
    naturalCompare(left.name, right.name)
}

private fun naturalCompare(left: String, right: String): Int {
    var a = 0
    var b = 0
    while (a < left.length && b < right.length) {
        val ca = left[a]
        val cb = right[b]
        if (ca.isDigit() && cb.isDigit()) {
            var aEnd = a
            var bEnd = b
            while (aEnd < left.length && left[aEnd].isDigit()) aEnd++
            while (bEnd < right.length && right[bEnd].isDigit()) bEnd++
            val leftNumber = left.substring(a, aEnd).trimStart('0').ifEmpty { "0" }
            val rightNumber = right.substring(b, bEnd).trimStart('0').ifEmpty { "0" }
            if (leftNumber.length != rightNumber.length) return leftNumber.length.compareTo(rightNumber.length)
            val numeric = leftNumber.compareTo(rightNumber)
            if (numeric != 0) return numeric
            a = aEnd
            b = bEnd
        } else {
            val compare = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (compare != 0) return compare
            a++
            b++
        }
    }
    return (left.length - a).compareTo(right.length - b)
}
