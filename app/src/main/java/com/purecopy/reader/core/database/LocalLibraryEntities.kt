package com.purecopy.reader.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Metadata for one imported local book. File contents stay outside Room. */
@Entity(
    tableName = "local_books",
    indices = [Index(value = ["sha256"], unique = true)],
)
data class LocalBookEntity(
    @PrimaryKey val bookId: String,
    val title: String,
    val author: String,
    /** Stable format identifiers: DOCX, TXT, EPUB, MARKDOWN, CBZ, PDF, MOBI. */
    val format: String,
    val originalFileName: String,
    /** Relative path under filesDir/library; never an absolute device path. */
    val storageRelativePath: String,
    val coverRelativePath: String,
    val fileSizeBytes: Long,
    val sha256: String,
    /** PENDING, COPYING, PARSING, READY, FAILED. */
    val parseStatus: String,
    val parserVersion: Int,
    val importedAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long,
)

@Entity(
    tableName = "local_chapters",
    primaryKeys = ["bookId", "chapterId"],
    foreignKeys = [
        ForeignKey(
            entity = LocalBookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["bookId", "orderIndex"], unique = true)],
)
data class LocalChapterEntity(
    val bookId: String,
    val chapterId: String,
    val title: String,
    val orderIndex: Int,
    /** Relative path to the normalized chapter payload under library/{bookId}/content. */
    val contentRelativePath: String,
    /** Character count in the parser's canonical source coordinate system. */
    val sourceCharLength: Int,
)

@Entity(
    tableName = "local_assets",
    primaryKeys = ["bookId", "assetId"],
    foreignKeys = [
        ForeignKey(
            entity = LocalBookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LocalAssetEntity(
    val bookId: String,
    val assetId: String,
    val storageRelativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
)

@Entity(
    tableName = "local_import_jobs",
    foreignKeys = [
        ForeignKey(
            entity = LocalBookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["bookId"]),
        Index(value = ["status", "updatedAt"]),
    ],
)
data class LocalImportJobEntity(
    @PrimaryKey val jobId: String,
    val bookId: String,
    val sourceDisplayName: String,
    /** Persistable SAF URI used to resume an interrupted import; clear it when the job ends. */
    val sourceUri: String,
    /** QUEUED, COPYING, PARSING, COMPLETED, FAILED, CANCELLED. */
    val status: String,
    /** A more specific progress stage, suitable for UI display. */
    val stage: String,
    val bytesCopied: Long,
    val totalBytes: Long,
    val errorCode: String,
    val errorMessage: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "local_reading_progress",
    foreignKeys = [
        ForeignKey(
            entity = LocalBookEntity::class,
            parentColumns = ["bookId"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LocalReadingProgressEntity(
    @PrimaryKey val bookId: String,
    val chapterId: String,
    /** ANCHOR_BLOCK for the current reflowable reader, PAGE_INDEX for fixed pages. */
    val positionKind: String,
    /** Canonical source-text offset, not a screen/display-text offset. */
    val charOffset: Int,
    /** Source-order page index for fixed-page content; ignored for block-anchored text. */
    val pageIndex: Int,
    val anchorBlockIndex: Int,
    val scrollOffsetPx: Int,
    val updatedAt: Long,
)
