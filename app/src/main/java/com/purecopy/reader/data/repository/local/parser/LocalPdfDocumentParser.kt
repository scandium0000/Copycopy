package com.purecopy.reader.data.repository.local.parser

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.domain.model.MangaChapterContent
import com.purecopy.reader.domain.model.MangaPage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.util.Locale

/** Injectable seam keeps the page pipeline JVM-testable without mocking Android's native renderer. */
interface LocalPdfPageSource : Closeable {
    val pageCount: Int
    fun renderPageAsPng(pageIndex: Int): ByteArray
}

fun interface LocalPdfPageSourceFactory {
    fun open(file: File): LocalPdfPageSource
}

/**
 * Renders PDF pages to bounded PNG assets. PdfRenderer is available from API 21,
 * so this works with Copycopy's minSdk 26 without another native PDF dependency.
 * PDF text extraction is intentionally not claimed: pages are represented as fixed pages.
 */
class LocalPdfDocumentParser(
    private val contentStore: LocalBookContentStore,
    private val pageSourceFactory: LocalPdfPageSourceFactory = AndroidPdfPageSourceFactory,
) {

    fun parse(book: LocalBookEntity, file: File): ParsedLocalBook {
        require(file.isFile && file.length() in 1..MAX_PDF_SOURCE_BYTES) {
            "PDF file is empty or exceeds the supported size limit"
        }

        pageSourceFactory.open(file).use { pageSource ->
            val pageCount = pageSource.pageCount
            require(pageCount in 1..MAX_PDF_PAGES) { "PDF page count is outside the supported range" }
            val assets = ArrayList<com.purecopy.reader.core.database.LocalAssetEntity>(pageCount)
            val pages = ArrayList<MangaPage>(pageCount)
            var totalBytes = 0L

            for (pageIndex in 0 until pageCount) {
                val pngBytes = pageSource.renderPageAsPng(pageIndex)
                require(pngBytes.isNotEmpty() && pngBytes.size <= MAX_PDF_PAGE_BYTES) {
                    "Rendered PDF page is empty or exceeds the page-size limit"
                }
                totalBytes += pngBytes.size.toLong()
                require(totalBytes <= MAX_PDF_TOTAL_RENDERED_BYTES) {
                    "Rendered PDF pages exceed the local storage budget"
                }

                val assetId = "asset-%04d".format(Locale.ROOT, pageIndex + 1)
                val asset = contentStore.storeAsset(
                    bookId = book.bookId,
                    parserVersion = book.parserVersion,
                    assetId = assetId,
                    extension = "png",
                    mimeType = "image/png",
                    source = ByteArrayInputStream(pngBytes),
                    maxBytes = MAX_PDF_PAGE_BYTES.toLong(),
                )
                assets += asset
                pages += MangaPage(
                    index = pageIndex,
                    imageUrl = "",
                    localPath = asset.storageRelativePath,
                )
            }

            val chapterId = "chapter-0001"
            val title = book.title.ifBlank { file.nameWithoutExtension.ifBlank { "PDF 文档" } }
            val chapter = ParsedLocalChapter(
                chapterId = chapterId,
                title = title,
                orderIndex = 0,
                sourceCharLength = 0,
                payload = ParsedMangaPayload(
                    MangaChapterContent(
                        chapterId = chapterId,
                        chapterName = title,
                        pages = pages,
                    ),
                ),
            )
            return ParsedLocalBook(
                title = title,
                author = book.author,
                chapters = listOf(chapter),
                assets = assets,
            )
        }
    }

    companion object {
        private const val MAX_PDF_SOURCE_BYTES = 128L * 1024L * 1024L
        private const val MAX_PDF_PAGES = 4_000
        private const val MAX_PDF_PAGE_BYTES = 24 * 1024 * 1024
        private const val MAX_PDF_TOTAL_RENDERED_BYTES = 512L * 1024L * 1024L
    }
}

internal object AndroidPdfPageSourceFactory : LocalPdfPageSourceFactory {
    override fun open(file: File): LocalPdfPageSource = AndroidPdfPageSource(file)
}

private class AndroidPdfPageSource(file: File) : LocalPdfPageSource {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = try {
        PdfRenderer(descriptor)
    } catch (error: Throwable) {
        runCatching { descriptor.close() }
        throw error
    }

    override val pageCount: Int
        get() = renderer.pageCount

    override fun renderPageAsPng(pageIndex: Int): ByteArray {
        val page = renderer.openPage(pageIndex)
        var bitmap: Bitmap? = null
        try {
            require(page.width > 0 && page.height > 0) { "PDF page has invalid dimensions" }
            val scale = minOf(
                1.0,
                MAX_PAGE_DIMENSION.toDouble() / maxOf(page.width, page.height).toDouble(),
            )
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            require(width.toLong() * height.toLong() <= MAX_PAGE_PIXELS) {
                "PDF page pixel count exceeds the supported limit"
            }

            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            val output = LimitedByteArrayOutputStream(MAX_PDF_PAGE_BYTES)
            val compressed = bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            require(compressed && output.size() > 0) { "Unable to render PDF page" }
            return output.toByteArray()
        } finally {
            bitmap?.recycle()
            page.close()
        }
    }

    override fun close() {
        renderer.close()
    }

    private class LimitedByteArrayOutputStream(private val maximumBytes: Int) : ByteArrayOutputStream() {
        override fun write(value: Int) {
            check(size() < maximumBytes) { "Rendered PDF page exceeds the page-size limit" }
            super.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            check(length >= 0 && size().toLong() + length <= maximumBytes) {
                "Rendered PDF page exceeds the page-size limit"
            }
            super.write(buffer, offset, length)
        }
    }

    companion object {
        private const val MAX_PAGE_DIMENSION = 2_048
        private const val MAX_PAGE_PIXELS = 4_194_304L
        private const val MAX_PDF_PAGE_BYTES = 24 * 1024 * 1024
    }
}
