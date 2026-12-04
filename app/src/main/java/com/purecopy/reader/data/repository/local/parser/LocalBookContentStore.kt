package com.purecopy.reader.data.repository.local.parser

import com.purecopy.reader.core.database.LocalAssetEntity
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Owns versioned parsed content beneath the app-private filesDir/library directory. */
class LocalBookContentStore(private val libraryRoot: File) {

    fun writeChapterJson(
        bookId: String,
        parserVersion: Int,
        chapterId: String,
        json: String,
    ): String {
        requireSafeBookId(bookId)
        require(parserVersion > 0) { "parserVersion must be positive" }
        require(CHAPTER_ID.matches(chapterId)) { "Invalid chapter id" }
        val bookDirectory = bookDirectory(bookId)
        val directory = ensureDirectory(File(bookDirectory, "content/v$parserVersion/chapters"))
        ensureInside(bookDirectory, directory)
        val target = File(directory, "$chapterId.json")
        val temporary = File(directory, "$chapterId.json.part")
        ensureInside(directory, target)
        temporary.delete()
        try {
            FileOutputStream(temporary, false).use { output ->
                output.write(json.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            publishAtomically(temporary, target)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
        return relativePath(target)
    }

    fun storeAsset(
        bookId: String,
        parserVersion: Int,
        assetId: String,
        extension: String,
        mimeType: String,
        source: InputStream,
        maxBytes: Long = DEFAULT_MAX_ASSET_BYTES,
    ): LocalAssetEntity {
        requireSafeBookId(bookId)
        require(parserVersion > 0) { "parserVersion must be positive" }
        require(ASSET_ID.matches(assetId)) { "Invalid asset id" }
        val safeExtension = extension.lowercase().removePrefix(".")
        require(EXTENSION.matches(safeExtension)) { "Invalid asset extension" }
        require(maxBytes > 0L) { "maxBytes must be positive" }

        val bookDirectory = bookDirectory(bookId)
        val directory = ensureDirectory(File(bookDirectory, "content/v$parserVersion/assets"))
        ensureInside(bookDirectory, directory)
        val target = File(directory, "$assetId.$safeExtension")
        val temporary = File(directory, "$assetId.$safeExtension.part")
        ensureInside(directory, target)
        if (target.exists()) throw IllegalStateException("Asset destination already exists")
        temporary.delete()

        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            source.use { input ->
                FileOutputStream(temporary, false).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        size += count.toLong()
                        if (size > maxBytes) throw IllegalArgumentException("Archive asset exceeds the allowed size")
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            if (size <= 0L) throw IllegalArgumentException("Archive asset is empty")
            publishAtomically(temporary, target)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }

        return LocalAssetEntity(
            bookId = bookId,
            assetId = assetId,
            storageRelativePath = relativePath(target),
            mimeType = mimeType,
            sizeBytes = size,
            sha256 = digest.digest().toHexString(),
        )
    }

    fun resolve(relativePath: String): File {
        require(relativePath.startsWith(STORAGE_PREFIX)) { "Path is not a local-library relative path" }
        require(!relativePath.startsWith('/') && !relativePath.contains('\\')) { "Invalid relative path" }
        val libraryRelativePath = relativePath.removePrefix(STORAGE_PREFIX)
        val segments = libraryRelativePath.split('/')
        require(segments.none { it.isBlank() || it == "." || it == ".." }) { "Invalid relative path" }
        val target = File(libraryRoot.canonicalFile, libraryRelativePath).canonicalFile
        ensureInside(libraryRoot.canonicalFile, target)
        return target
    }

    fun deleteVersion(bookId: String, parserVersion: Int): Boolean {
        requireSafeBookId(bookId)
        require(parserVersion > 0)
        val book = bookDirectory(bookId)
        val version = File(book, "content/v$parserVersion").canonicalFile
        ensureInside(book, version)
        if (!version.exists()) return true
        return version.deleteRecursively()
    }

    fun deleteBook(bookId: String): Boolean {
        val directory = bookDirectory(bookId)
        if (!directory.exists()) return true
        return directory.deleteRecursively()
    }

    private fun bookDirectory(bookId: String): File {
        requireSafeBookId(bookId)
        val root = ensureDirectory(libraryRoot.canonicalFile)
        val book = File(root, bookId).canonicalFile
        ensureInside(root, book)
        return ensureDirectory(book)
    }

    private fun ensureDirectory(directory: File): File {
        if (directory.exists()) {
            require(directory.isDirectory) { "Storage path is not a directory" }
        } else {
            require(directory.mkdirs()) { "Unable to create storage directory" }
        }
        return directory.canonicalFile
    }

    private fun relativePath(file: File): String {
        val root = libraryRoot.canonicalFile
        val target = file.canonicalFile
        ensureInside(root, target)
        return STORAGE_PREFIX + root.toPath().relativize(target.toPath()).toString().replace(File.separatorChar, '/')
    }

    private fun ensureInside(parent: File, child: File) {
        val parentPath = parent.canonicalFile.toPath()
        val childPath = child.canonicalFile.toPath()
        require(childPath.startsWith(parentPath) && childPath != parentPath) {
            "Refusing to access content outside the local library"
        }
    }

    private fun publishAtomically(temporary: File, target: File) {
        if (target.exists()) throw IllegalStateException("Content destination already exists")
        try {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            if (target.exists() || !temporary.renameTo(target)) {
                throw IllegalStateException("Unable to publish local content")
            }
        }
    }

    private fun requireSafeBookId(bookId: String) {
        require(BOOK_ID.matches(bookId)) { "Invalid book id" }
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val STORAGE_PREFIX = "library/"
        const val DEFAULT_MAX_ASSET_BYTES = 64L * 1024L * 1024L
        private val BOOK_ID = Regex("[A-Za-z0-9_-]{1,80}")
        private val CHAPTER_ID = Regex("chapter-[0-9]{4,6}")
        private val ASSET_ID = Regex("asset-[0-9]{4,6}")
        private val EXTENSION = Regex("[a-z0-9]{1,8}")
    }
}
