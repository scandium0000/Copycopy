package com.purecopy.reader.data.repository.local.parser

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Parsed text and optional metadata from a DRM-free MOBI7/PalmDOC PDB container. */
data class MobipocketDocument(
    val title: String,
    val author: String,
    val text: String,
)

/**
 * Conservative reader for unencrypted PalmDOC/MOBI7 files.
 * HUFF/CDIC, KF8/AZW3, hybrid files and encrypted books are rejected explicitly.
 */
class MobipocketDocumentReader {

    fun read(file: File): MobipocketDocument {
        require(file.isFile && file.length() >= PDB_HEADER_BYTES) { "MOBI/PDB file is truncated" }
        require(file.length() <= MAX_FILE_BYTES) { "MOBI/PDB file exceeds the supported size limit" }

        RandomAccessFile(file, "r").use { input ->
            val fileLength = input.length()
            val header = ByteArray(PDB_HEADER_BYTES)
            input.readFully(header)
            val title = header.copyOfRange(0, 32)
                .takeWhile { it != 0.toByte() }
                .toByteArray()
                .toString(Charsets.ISO_8859_1)
                .trim()
                .ifBlank { file.nameWithoutExtension }

            val type = header.copyOfRange(60, 64).toString(Charsets.US_ASCII)
            val creator = header.copyOfRange(64, 68).toString(Charsets.US_ASCII)
            require((type == "BOOK" && creator == "MOBI") || (type == "TEXt" && creator == "REAd")) {
                "File is not a supported Mobipocket/PalmDOC database"
            }

            val recordCount = u16(header, 76)
            require(recordCount in 2..MAX_RECORDS) { "MOBI/PDB record table is invalid" }
            val tableEnd = PDB_HEADER_BYTES.toLong() + recordCount.toLong() * RECORD_INFO_BYTES
            require(tableEnd <= fileLength) { "MOBI/PDB record table is truncated" }

            input.seek(PDB_HEADER_BYTES.toLong())
            val offsets = ArrayList<Long>(recordCount)
            repeat(recordCount) {
                val entry = ByteArray(RECORD_INFO_BYTES)
                input.readFully(entry)
                offsets += u32(entry, 0)
            }
            require(offsets.first() >= tableEnd) { "MOBI/PDB data overlaps its record table" }
            require(offsets.zipWithNext().all { (left, right) -> left < right }) {
                "MOBI/PDB record offsets are not strictly increasing"
            }
            require(offsets.last() < fileLength) { "MOBI/PDB record offset is outside the file" }

            fun readRecord(index: Int): ByteArray {
                require(index in offsets.indices) { "MOBI/PDB record index is out of range" }
                val start = offsets[index]
                val end = offsets.getOrNull(index + 1) ?: fileLength
                val size = end - start
                require(size in 1..MAX_RECORD_BYTES.toLong()) { "MOBI/PDB record size is invalid" }
                return ByteArray(size.toInt()).also { bytes ->
                    input.seek(start)
                    input.readFully(bytes)
                }
            }

            val record0 = readRecord(0)
            require(record0.size >= PALMDOC_HEADER_BYTES) { "MOBI/PDB text header is truncated" }
            val compression = u16(record0, 0)
            val expectedTextBytes = u32(record0, 4)
            val textRecordCount = u16(record0, 8)
            val recordSize = u16(record0, 10).takeIf { it > 0 } ?: DEFAULT_TEXT_RECORD_BYTES
            val encryption = u16(record0, 12)

            if (encryption != 0) {
                throw UnsupportedOperationException("DRM-encrypted MOBI/AZW files are not supported")
            }
            require(expectedTextBytes in 1L..MAX_TEXT_BYTES) { "MOBI text length is invalid or too large" }
            require(textRecordCount in 1..(recordCount - 1)) { "MOBI text record count is invalid" }
            require(recordSize in 1..MAX_TEXT_RECORD_BYTES) { "MOBI text record size is invalid" }
            require(1 + textRecordCount <= recordCount) { "MOBI text records are missing" }

            val hasMobiHeader = record0.size >= MOBI_HEADER_START + 8 &&
                record0.copyOfRange(MOBI_HEADER_START, MOBI_HEADER_START + 4).toString(Charsets.US_ASCII) == "MOBI"
            var encodingCode = DEFAULT_ENCODING_WINDOWS_1252
            var author = ""
            var metadataTitle = ""
            if (hasMobiHeader) {
                val mobiHeaderLength = u32(record0, MOBI_HEADER_START + 4)
                require(mobiHeaderLength >= 24 && MOBI_HEADER_START.toLong() + mobiHeaderLength <= record0.size.toLong()) {
                    "MOBI header length is invalid"
                }
                encodingCode = u32(record0, MOBI_HEADER_START + 12)
                val mobiVersion = if (mobiHeaderLength >= 40) u32(record0, MOBI_HEADER_START + 36) else 0L
                if (mobiVersion >= KF8_MIN_VERSION) {
                    throw UnsupportedOperationException("KF8/AZW3 and hybrid MOBI files are not supported yet")
                }
                val exthOffset = (MOBI_HEADER_START + mobiHeaderLength).toInt()
                if (exthOffset + EXTH_HEADER_BYTES <= record0.size &&
                    record0.copyOfRange(exthOffset, exthOffset + 4).toString(Charsets.US_ASCII) == "EXTH"
                ) {
                    val metadataCharset = when (encodingCode) {
                        ENCODING_UTF8 -> StandardCharsets.UTF_8
                        DEFAULT_ENCODING_WINDOWS_1252 -> Charset.forName("windows-1252")
                        else -> StandardCharsets.ISO_8859_1
                    }
                    val metadata = readExth(record0, exthOffset, metadataCharset)
                    author = metadata[EXTH_AUTHOR].orEmpty()
                    metadataTitle = metadata[EXTH_UPDATED_TITLE].orEmpty()
                }
            }

            if (compression == HUFF_CDIC_COMPRESSION) {
                throw UnsupportedOperationException("MOBI HUFF/CDIC compression is not supported by this parser version")
            }
            require(compression == COMPRESSION_NONE || compression == COMPRESSION_PALMDOC) {
                "Unknown MOBI compression method"
            }

            val allText = ByteArray(expectedTextBytes.toInt())
            var written = 0
            for (recordIndex in 1..textRecordCount) {
                val compressed = readRecord(recordIndex)
                val remaining = allText.size - written
                require(compressed.size <= recordSize) { "MOBI text record exceeds its declared record size" }
                val decoded = when (compression) {
                    COMPRESSION_NONE -> compressed
                    COMPRESSION_PALMDOC -> decompressPalmDoc(compressed, minOf(recordSize, remaining))
                    else -> error("Validated compression mode became unavailable")
                }
                require(decoded.size <= remaining) { "MOBI text exceeds its declared length" }
                decoded.copyInto(allText, destinationOffset = written)
                written += decoded.size
            }
            require(written == allText.size) { "MOBI text length does not match its header" }

            val charset = when (encodingCode) {
                ENCODING_UTF8 -> StandardCharsets.UTF_8
                DEFAULT_ENCODING_WINDOWS_1252 -> Charset.forName("windows-1252")
                else -> throw UnsupportedOperationException("MOBI text encoding $encodingCode is not supported")
            }
            val text = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(allText))
                .toString()

            return MobipocketDocument(
                title = metadataTitle.ifBlank { title },
                author = author,
                text = text,
            )
        }
    }

    private fun readExth(record0: ByteArray, offset: Int, charset: Charset): Map<Int, String> {
        val totalLength = u32(record0, offset + 4)
        val count = u32(record0, offset + 8)
        require(totalLength >= EXTH_HEADER_BYTES && offset.toLong() + totalLength <= record0.size) {
            "MOBI EXTH metadata block is invalid"
        }
        require(count <= MAX_EXTH_RECORDS) { "MOBI EXTH metadata contains too many fields" }
        val values = mutableMapOf<Int, String>()
        var cursor = offset + EXTH_HEADER_BYTES
        val end = offset + totalLength.toInt()
        repeat(count.toInt()) {
            require(cursor + 8 <= end) { "MOBI EXTH field header is truncated" }
            val type = u32(record0, cursor).toInt()
            val length = u32(record0, cursor + 4)
            require(length >= 8 && cursor.toLong() + length <= end) { "MOBI EXTH field length is invalid" }
            if (type == EXTH_AUTHOR || type == EXTH_UPDATED_TITLE) {
                val valueStart = cursor + 8
                val valueEnd = cursor + length.toInt()
                val valueBytes = record0.copyOfRange(valueStart, valueEnd)
                val value = charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                    .decode(ByteBuffer.wrap(valueBytes))
                    .toString()
                    .trim('\u0000', ' ', '\t', '\r', '\n')
                if (value.isNotBlank()) values.putIfAbsent(type, value)
            }
            cursor += length.toInt()
        }
        return values
    }

    private fun decompressPalmDoc(input: ByteArray, maxOutputBytes: Int): ByteArray {
        val output = ByteArray(maxOutputBytes)
        var outputSize = 0
        var inputIndex = 0

        fun emit(value: Int) {
            require(outputSize < output.size) { "PalmDOC record expands beyond its declared limit" }
            output[outputSize++] = value.toByte()
        }

        while (inputIndex < input.size) {
            val value = input[inputIndex++].toInt() and 0xff
            when {
                value == 0 -> emit(0)
                value in 1..8 -> {
                    require(inputIndex + value <= input.size) { "PalmDOC literal run is truncated" }
                    require(outputSize + value <= output.size) { "PalmDOC record expands beyond its declared limit" }
                    repeat(value) { emit(input[inputIndex++].toInt() and 0xff) }
                }
                value in 9..0x7f -> emit(value)
                value in 0x80..0xbf -> {
                    require(inputIndex < input.size) { "PalmDOC back-reference is truncated" }
                    val pair = (value shl 8) or (input[inputIndex++].toInt() and 0xff)
                    val distance = (pair and 0x3fff) ushr 3
                    val length = (pair and 0x07) + 3
                    require(distance in 1..outputSize) { "PalmDOC back-reference points outside decoded text" }
                    require(outputSize + length <= output.size) { "PalmDOC record expands beyond its declared limit" }
                    repeat(length) { emit(output[outputSize - distance].toInt() and 0xff) }
                }
                else -> {
                    emit(0x20)
                    emit(value xor 0x80)
                }
            }
        }
        return output.copyOf(outputSize)
    }

    private fun u16(bytes: ByteArray, offset: Int): Int {
        require(offset >= 0 && offset + 2 <= bytes.size) { "MOBI field is outside its record" }
        return ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
    }

    private fun u32(bytes: ByteArray, offset: Int): Long {
        require(offset >= 0 && offset + 4 <= bytes.size) { "MOBI field is outside its record" }
        return ((bytes[offset].toLong() and 0xffL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 8) or
            (bytes[offset + 3].toLong() and 0xffL)
    }

    companion object {
        private const val PDB_HEADER_BYTES = 78
        private const val RECORD_INFO_BYTES = 8
        private const val PALMDOC_HEADER_BYTES = 16
        private const val MOBI_HEADER_START = 16
        private const val EXTH_HEADER_BYTES = 12
        private const val MAX_RECORDS = 8192
        private const val MAX_RECORD_BYTES = 64 * 1024 * 1024
        private const val MAX_FILE_BYTES = 96L * 1024L * 1024L
        private const val MAX_TEXT_BYTES = 64L * 1024L * 1024L
        private const val MAX_TEXT_RECORD_BYTES = 16 * 1024
        private const val DEFAULT_TEXT_RECORD_BYTES = 4096
        private const val DEFAULT_ENCODING_WINDOWS_1252 = 1252L
        private const val ENCODING_UTF8 = 65001L
        private const val COMPRESSION_NONE = 1
        private const val COMPRESSION_PALMDOC = 2
        private const val HUFF_CDIC_COMPRESSION = 0x4448
        private const val KF8_MIN_VERSION = 8L
        private const val EXTH_AUTHOR = 100
        private const val EXTH_UPDATED_TITLE = 503
        private const val MAX_EXTH_RECORDS = 4096L
    }
}
