package com.purecopy.reader

import com.purecopy.reader.data.repository.local.EmptyLocalBookException
import com.purecopy.reader.data.repository.local.LocalBookFileAlreadyExistsException
import com.purecopy.reader.data.repository.local.LocalBookFileStore
import com.purecopy.reader.data.repository.local.LocalBookFormat
import com.purecopy.reader.data.repository.local.LocalBookSizeMismatchException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

class LocalBookFileStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun copiesOriginalFileAndReturnsStableRelativePathAndHash() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val payload = "A2 local import: 测试内容\n第二行".toByteArray(Charsets.UTF_8)
        val store = LocalBookFileStore(root)

        val result = store.storeOriginal(
            bookId = "book_001",
            originalFileName = "Novel.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream(payload),
            expectedSizeBytes = payload.size.toLong(),
        )

        val storedFile = File(temporaryFolder.root, result.relativePath)
        assertTrue(storedFile.isFile)
        assertEquals(payload.toList(), storedFile.readBytes().toList())
        assertEquals(payload.size.toLong(), result.sizeBytes)
        assertEquals(sha256(payload), result.sha256)
        assertEquals("library/book_001/original/source.txt", result.relativePath)
        assertEquals("Novel.txt", result.originalFileName)
        assertTrue(File(root, "book_001/original/source.txt.part").exists().not())
    }

    @Test
    fun rejectsEmptyInputAndDoesNotPublishFinalFile() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val store = LocalBookFileStore(root)

        val error = runCatching {
            store.storeOriginal(
                bookId = "empty_book",
                originalFileName = "empty.txt",
                format = LocalBookFormat.TXT,
                source = ByteArrayInputStream(ByteArray(0)),
            )
        }.exceptionOrNull()

        assertTrue(error is EmptyLocalBookException)
        assertFalse(File(root, "empty_book/original/source.txt").exists())
        assertFalse(File(root, "empty_book/original/source.txt.part").exists())
    }

    @Test
    fun removesPartialFileWhenSourceReadFails() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val store = LocalBookFileStore(root)
        val brokenStream = object : InputStream() {
            private var delivered = false
            override fun read(): Int {
                if (!delivered) {
                    delivered = true
                    return 'A'.code
                }
                throw IOException("simulated source failure")
            }
        }

        val error = runCatching {
            store.storeOriginal(
                bookId = "broken_book",
                originalFileName = "broken.txt",
                format = LocalBookFormat.TXT,
                source = brokenStream,
            )
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertFalse(File(root, "broken_book/original/source.txt").exists())
        assertFalse(File(root, "broken_book/original/source.txt.part").exists())
    }

    @Test
    fun rejectsMismatchBetweenProviderSizeAndCopiedBytes() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val store = LocalBookFileStore(root)

        val error = runCatching {
            store.storeOriginal(
                bookId = "changed_book",
                originalFileName = "changed.txt",
                format = LocalBookFormat.TXT,
                source = ByteArrayInputStream("actual".toByteArray()),
                expectedSizeBytes = 99L,
            )
        }.exceptionOrNull()

        assertTrue(error is LocalBookSizeMismatchException)
        assertFalse(File(root, "changed_book/original/source.txt").exists())
        assertFalse(File(root, "changed_book/original/source.txt.part").exists())
    }

    @Test
    fun refusesToOverwriteAnExistingOriginalFile() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val store = LocalBookFileStore(root)
        store.storeOriginal(
            bookId = "same_book",
            originalFileName = "one.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream("first".toByteArray()),
        )

        val error = runCatching {
            store.storeOriginal(
                bookId = "same_book",
                originalFileName = "two.txt",
                format = LocalBookFormat.TXT,
                source = ByteArrayInputStream("second".toByteArray()),
            )
        }.exceptionOrNull()

        assertTrue(error is LocalBookFileAlreadyExistsException)
        assertEquals("first", File(root, "same_book/original/source.txt").readText())
    }

    @Test
    fun reportsCopyProgressAndUnknownTotalAsZero() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val progress = mutableListOf<Pair<Long, Long>>()
        val payload = ByteArray(600 * 1024) { (it % 251).toByte() }

        LocalBookFileStore(root).storeOriginal(
            bookId = "progress_book",
            originalFileName = "large.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream(payload),
            expectedSizeBytes = null,
            onProgress = { copied, total -> progress += copied to total },
        )

        assertTrue(progress.isNotEmpty())
        assertEquals(payload.size.toLong(), progress.last().first)
        assertTrue(progress.all { it.second == 0L })
    }

    @Test
    fun rejectsUnsafeBookIdsAndStillClosesTheInputStream() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        var closed = false
        val input = object : ByteArrayInputStream("payload".toByteArray()) {
            override fun close() {
                closed = true
                super.close()
            }
        }

        val error = runCatching {
            LocalBookFileStore(root).storeOriginal(
                bookId = "../outside",
                originalFileName = "unsafe.txt",
                format = LocalBookFormat.TXT,
                source = input,
            )
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(closed)
        assertFalse(File(temporaryFolder.root, "outside/original/source.txt").exists())
    }

    @Test
    fun verifiesAnAlreadyPublishedFileForCrashRecovery() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val payload = "recover me".toByteArray()
        val store = LocalBookFileStore(root)
        store.storeOriginal(
            bookId = "recovery_book",
            originalFileName = "recovery.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream(payload),
        )

        val recovered = store.inspectExistingOriginal(
            bookId = "recovery_book",
            originalFileName = "recovery.txt",
            format = LocalBookFormat.TXT,
        )

        assertTrue(recovered != null)
        assertEquals(payload.size.toLong(), recovered?.sizeBytes)
        assertEquals(sha256(payload), recovered?.sha256)
        assertEquals("library/recovery_book/original/source.txt", recovered?.relativePath)
    }

    @Test
    fun deletesOnlyTheRequestedSafeBookDirectory() = runBlocking {
        val root = File(temporaryFolder.root, "library")
        val store = LocalBookFileStore(root)
        store.storeOriginal(
            bookId = "delete_book",
            originalFileName = "delete.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream("payload".toByteArray()),
        )
        store.storeOriginal(
            bookId = "keep_book",
            originalFileName = "keep.txt",
            format = LocalBookFormat.TXT,
            source = ByteArrayInputStream("keep".toByteArray()),
        )

        assertTrue(store.deleteBookDirectory("delete_book"))
        assertFalse(File(root, "delete_book").exists())
        assertTrue(File(root, "keep_book/original/source.txt").isFile)
        assertFalse(runCatching { store.deleteBookDirectory("../outside") }.isSuccess)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { "%02x".format(it.toInt() and 0xff) }
}
