package com.purecopy.reader

import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.data.repository.local.parser.LocalBookContentStore
import com.purecopy.reader.data.repository.local.parser.LocalBookParser
import com.purecopy.reader.data.repository.local.parser.MobipocketDocumentReader
import com.purecopy.reader.data.repository.local.parser.ParsedNovelPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MobipocketDocumentReaderTest {
    private val reader = MobipocketDocumentReader()

    @Test
    fun readsUncompressedMobi7TextAndExthMetadata() {
        val file = tempMobi(
            compression = 1,
            text = "<h1>Chapter One</h1><p>Hello MOBI &amp; EPUB.</p>",
            author = "Test Author",
            metadataTitle = "MOBI Fixture",
        )
        val result = reader.read(file)
        assertEquals("MOBI Fixture", result.title)
        assertEquals("Test Author", result.author)
        assertEquals("<h1>Chapter One</h1><p>Hello MOBI &amp; EPUB.</p>", result.text)
        file.delete()
    }

    @Test
    fun decompressesPalmDocLiteralAndBackReferenceTokens() {
        // 'a' followed by a distance-1, length-3 back-reference expands to "aaaa".
        val file = tempMobi(
            compression = 2,
            text = "aaaa",
            compressedTextRecords = listOf(byteArrayOf('a'.code.toByte(), 0x80.toByte(), 0x08)),
        )
        val result = reader.read(file)
        assertEquals("aaaa", result.text)
        file.delete()
    }

    @Test
    fun convertsMobiHtmlIntoExistingNovelReaderBlocks() {
        val file = tempMobi(
            compression = 1,
            text = "<h1>Chapter 1: Start</h1><p>Hello &amp; welcome.</p><p>Second paragraph.</p>",
        )
        val root = Files.createTempDirectory("copycopy-mobi-parser").toFile()
        try {
            val parser = LocalBookParser(LocalBookContentStore(File(root, "library")))
            val book = LocalBookEntity(
                bookId = "mobi-book",
                title = "",
                author = "",
                format = "MOBI",
                originalFileName = file.name,
                storageRelativePath = "library/mobi-book/original/source.mobi",
                coverRelativePath = "",
                fileSizeBytes = file.length(),
                sha256 = "0".repeat(64),
                parseStatus = "PARSING",
                parserVersion = 1,
                importedAt = 1L,
                updatedAt = 1L,
                lastOpenedAt = 0L,
            )
            val result = parser.parse(book, file)
            val content = (result.chapters.single().payload as ParsedNovelPayload).content
            assertEquals("MOBI Test", result.title)
            assertTrue(content.blocks.any { it is com.purecopy.reader.domain.model.NovelBlock.Paragraph && it.text == "Hello & welcome." })
            assertTrue(content.blocks.any { it is com.purecopy.reader.domain.model.NovelBlock.Paragraph && it.text == "Second paragraph." })
        } finally {
            root.deleteRecursively()
            file.delete()
        }
    }

    @Test
    fun rejectsEncryptedMobiInsteadOfAttemptingToOpenIt() {
        val file = tempMobi(compression = 1, text = "plain text", encryption = 1)
        val error = runCatching { reader.read(file) }.exceptionOrNull()
        assertTrue(error is UnsupportedOperationException)
        file.delete()
    }

    @Test
    fun rejectsHuffCdicCompressionExplicitly() {
        val file = tempMobi(compression = 0x4448, text = "text")
        val error = runCatching { reader.read(file) }.exceptionOrNull()
        assertTrue(error is UnsupportedOperationException)
        file.delete()
    }

    @Test
    fun rejectsKf8VersionAndOutOfBoundsRecordOffsets() {
        val kf8 = tempMobi(compression = 1, text = "text", mobiVersion = 8)
        assertTrue(runCatching { reader.read(kf8) }.exceptionOrNull() is UnsupportedOperationException)
        kf8.delete()

        val malformed = tempMobi(compression = 1, text = "text", corruptSecondOffset = true)
        assertTrue(runCatching { reader.read(malformed) }.isFailure)
        malformed.delete()
    }

    private fun tempMobi(
        compression: Int,
        text: String,
        author: String = "",
        metadataTitle: String = "",
        encryption: Int = 0,
        mobiVersion: Int = 6,
        compressedTextRecords: List<ByteArray>? = null,
        corruptSecondOffset: Boolean = false,
    ): File {
        val body = text.toByteArray(Charsets.UTF_8)
        val textRecords = compressedTextRecords ?: listOf(body)
        val exthRecords = buildList {
            if (author.isNotBlank()) add(exthRecord(100, author))
            if (metadataTitle.isNotBlank()) add(exthRecord(503, metadataTitle))
        }
        val exthLength = if (exthRecords.isEmpty()) 0 else 12 + exthRecords.sumOf { it.size }
        val record0 = ByteArray(16 + 232 + exthLength)
        putU16(record0, 0, compression)
        putU32(record0, 4, body.size.toLong())
        putU16(record0, 8, textRecords.size)
        putU16(record0, 10, 4096)
        putU16(record0, 12, encryption)
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(record0, 16)
        putU32(record0, 20, 232)
        putU32(record0, 28, 65001)
        putU32(record0, 52, mobiVersion.toLong())
        if (exthRecords.isNotEmpty()) {
            val offset = 16 + 232
            "EXTH".toByteArray(Charsets.US_ASCII).copyInto(record0, offset)
            putU32(record0, offset + 4, exthLength.toLong())
            putU32(record0, offset + 8, exthRecords.size.toLong())
            var cursor = offset + 12
            exthRecords.forEach { record ->
                record.copyInto(record0, cursor)
                cursor += record.size
            }
        }

        val allRecords = listOf(record0) + textRecords
        val recordTableEnd = 78 + allRecords.size * 8
        val dataStart = ((recordTableEnd + 1) / 2) * 2
        val offsets = ArrayList<Int>(allRecords.size)
        var cursor = dataStart
        allRecords.forEach { bytes ->
            offsets += cursor
            cursor += bytes.size
        }
        val output = ByteArray(cursor)
        "MOBI Test".toByteArray(Charsets.ISO_8859_1).copyInto(output, 0)
        "BOOK".toByteArray(Charsets.US_ASCII).copyInto(output, 60)
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(output, 64)
        putU16(output, 76, allRecords.size)
        offsets.forEachIndexed { index, offset ->
            putU32(output, 78 + index * 8, (if (corruptSecondOffset && index == 1) output.size + 10 else offset).toLong())
            allRecords[index].copyInto(output, offset)
        }
        val file = Files.createTempFile("copycopy-mobi-test", ".mobi").toFile()
        file.writeBytes(output)
        return file
    }

    private fun exthRecord(type: Int, value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.ISO_8859_1)
        return ByteArray(8 + bytes.size).also { record ->
            putU32(record, 0, type.toLong())
            putU32(record, 4, record.size.toLong())
            bytes.copyInto(record, 8)
        }
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 8).toByte()
        target[offset + 1] = value.toByte()
    }

    private fun putU32(target: ByteArray, offset: Int, value: Long) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }
}
