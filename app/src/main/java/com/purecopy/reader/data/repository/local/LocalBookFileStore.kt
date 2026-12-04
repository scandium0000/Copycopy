package com.purecopy.reader.data.repository.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Result of copying one original document into the app-private local-library directory. */
data class StoredLocalFile(
    val bookId: String,
    val originalFileName: String,
    val format: LocalBookFormat,
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String,
)

open class LocalBookStorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

class InsufficientLocalStorageException : LocalBookStorageException("Not enough free storage to import this file")

class EmptyLocalBookException : LocalBookStorageException("The selected file is empty")

class LocalBookSizeMismatchException : LocalBookStorageException("The selected file changed while it was being copied")

class LocalBookFileAlreadyExistsException : LocalBookStorageException("The destination file already exists")

/**
 * Copies user-selected source streams into filesDir/library without retaining external URIs.
 * This method takes ownership of [source] and always closes it.
 * Callers should pass a UUID as bookId and persist the returned relative path in Room.
 */
class LocalBookFileStore(
    private val libraryRoot: File,
    private val bufferSizeBytes: Int = DEFAULT_BUFFER_SIZE_BYTES,
) {
    init {
        require(bufferSizeBytes in MIN_BUFFER_SIZE_BYTES..MAX_BUFFER_SIZE_BYTES) {
            "bufferSizeBytes must be between $MIN_BUFFER_SIZE_BYTES and $MAX_BUFFER_SIZE_BYTES"
        }
    }

    suspend fun storeOriginal(
        bookId: String,
        originalFileName: String,
        format: LocalBookFormat,
        source: InputStream,
        expectedSizeBytes: Long? = null,
        onProgress: suspend (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): StoredLocalFile = withContext(Dispatchers.IO) {
        source.use { input ->
            require(BOOK_ID_REGEX.matches(bookId)) { "bookId must be an app-generated safe identifier" }

            val safeDisplayName = LocalBookFileName.safeDisplayName(originalFileName)
            val totalBytes = expectedSizeBytes?.takeIf { it > 0L } ?: 0L
            val root = libraryRoot.canonicalFile
            ensureDirectory(root)

            val bookDirectory = File(root, bookId).canonicalFile
            ensureInside(root, bookDirectory)
            ensureDirectory(bookDirectory)

            val originalDirectory = File(bookDirectory, ORIGINAL_DIRECTORY).canonicalFile
            ensureInside(bookDirectory, originalDirectory)
            ensureDirectory(originalDirectory)

            val finalFile = File(originalDirectory, "source.${format.canonicalExtension}")
            val temporaryFile = File(originalDirectory, "source.${format.canonicalExtension}.part")
            if (finalFile.exists()) throw LocalBookFileAlreadyExistsException()

            if (totalBytes > 0L && root.usableSpace < totalBytes) {
                throw InsufficientLocalStorageException()
            }

            temporaryFile.delete()
            val digest = MessageDigest.getInstance(SHA_256_ALGORITHM)
            var bytesCopied = 0L
            var lastReportedBytes = 0L

            try {
                FileOutputStream(temporaryFile, false).use { output ->
                    val buffer = ByteArray(bufferSizeBytes)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue

                        if (root.usableSpace < count.toLong()) {
                            throw InsufficientLocalStorageException()
                        }

                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        bytesCopied += count.toLong()

                        if (bytesCopied - lastReportedBytes >= PROGRESS_INTERVAL_BYTES) {
                            onProgress(bytesCopied, totalBytes)
                            lastReportedBytes = bytesCopied
                        }
                    }
                    output.fd.sync()
                }

                if (bytesCopied == 0L) throw EmptyLocalBookException()
                if (totalBytes > 0L && bytesCopied != totalBytes) {
                    throw LocalBookSizeMismatchException()
                }

                if (bytesCopied != lastReportedBytes) onProgress(bytesCopied, totalBytes)
                publishAtomically(temporaryFile, finalFile)

                val relativePath = "$LIBRARY_DIRECTORY/$bookId/$ORIGINAL_DIRECTORY/${finalFile.name}"
                StoredLocalFile(
                    bookId = bookId,
                    originalFileName = safeDisplayName,
                    format = format,
                    relativePath = relativePath,
                    sizeBytes = bytesCopied,
                    sha256 = digest.digest().toHexString(),
                )
            } catch (error: Throwable) {
                temporaryFile.delete()
                if (!finalFile.exists()) {
                    originalDirectory.delete()
                    bookDirectory.delete()
                }
                throw error
            }
        }
    }

    /**
     * Recovers a file that was atomically published immediately before the process stopped.
     * The file is re-hashed instead of trusting an old Room row or its stored size.
     */
    suspend fun inspectExistingOriginal(
        bookId: String,
        originalFileName: String,
        format: LocalBookFormat,
    ): StoredLocalFile? = withContext(Dispatchers.IO) {
        require(BOOK_ID_REGEX.matches(bookId)) { "bookId must be an app-generated safe identifier" }
        val root = libraryRoot.canonicalFile
        val bookDirectory = File(root, bookId).canonicalFile
        ensureInside(root, bookDirectory)
        val originalDirectory = File(bookDirectory, ORIGINAL_DIRECTORY).canonicalFile
        ensureInside(bookDirectory, originalDirectory)
        val finalFile = File(originalDirectory, "source.${format.canonicalExtension}").canonicalFile
        ensureInside(originalDirectory, finalFile)
        if (!finalFile.isFile || finalFile.length() <= 0L) return@withContext null

        val digest = MessageDigest.getInstance(SHA_256_ALGORITHM)
        var size = 0L
        finalFile.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
                size += count.toLong()
            }
        }
        if (size <= 0L) return@withContext null
        StoredLocalFile(
            bookId = bookId,
            originalFileName = LocalBookFileName.safeDisplayName(originalFileName),
            format = format,
            relativePath = "$LIBRARY_DIRECTORY/$bookId/$ORIGINAL_DIRECTORY/${finalFile.name}",
            sizeBytes = size,
            sha256 = digest.digest().toHexString(),
        )
    }

    /** Removes only a validated app-generated book directory beneath [libraryRoot]. */
    suspend fun deleteBookDirectory(bookId: String): Boolean = withContext(Dispatchers.IO) {
        require(BOOK_ID_REGEX.matches(bookId)) { "bookId must be an app-generated safe identifier" }
        val root = libraryRoot.canonicalFile
        val bookDirectory = File(root, bookId).canonicalFile
        ensureInside(root, bookDirectory)
        if (!bookDirectory.exists()) return@withContext true
        bookDirectory.deleteRecursively()
    }

    private fun publishAtomically(temporaryFile: File, finalFile: File) {
        if (finalFile.exists()) throw LocalBookFileAlreadyExistsException()
        try {
            Files.move(
                temporaryFile.toPath(),
                finalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            if (finalFile.exists() || !temporaryFile.renameTo(finalFile)) {
                throw LocalBookStorageException("Unable to publish the imported file")
            }
        }
    }

    private fun ensureDirectory(directory: File) {
        if (directory.exists()) {
            if (!directory.isDirectory) throw LocalBookStorageException("A storage path is not a directory")
        } else if (!directory.mkdirs()) {
            throw LocalBookStorageException("Unable to create the local-library storage directory")
        }
    }

    private fun ensureInside(parent: File, child: File) {
        val parentPath = parent.canonicalFile.toPath()
        val childPath = child.canonicalFile.toPath()
        if (!childPath.startsWith(parentPath) || childPath == parentPath) {
            throw LocalBookStorageException("Refusing to write outside the local-library directory")
        }
    }

    private fun ByteArray.toHexString(): String = joinToString(separator = "") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

    companion object {
        private const val LIBRARY_DIRECTORY = "library"
        private const val ORIGINAL_DIRECTORY = "original"
        private const val SHA_256_ALGORITHM = "SHA-256"
        private const val PROGRESS_INTERVAL_BYTES = 256L * 1024L
        private const val DEFAULT_BUFFER_SIZE_BYTES = 64 * 1024
        private const val MIN_BUFFER_SIZE_BYTES = 4 * 1024
        private const val MAX_BUFFER_SIZE_BYTES = 1024 * 1024
        private val BOOK_ID_REGEX = Regex("[A-Za-z0-9_-]{1,80}")
    }
}
