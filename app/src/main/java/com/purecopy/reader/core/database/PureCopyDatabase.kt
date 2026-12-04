package com.purecopy.reader.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE reading_history ADD COLUMN anchorBlockIndex INTEGER NOT NULL DEFAULT 0"
        )
        db.execSQL(
            "ALTER TABLE reading_history ADD COLUMN scrollOffsetPx INTEGER NOT NULL DEFAULT 0"
        )
    }
}

/** Adds the independent local-library schema without altering online tables or their data. */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `local_books` (
                `bookId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `author` TEXT NOT NULL,
                `format` TEXT NOT NULL,
                `originalFileName` TEXT NOT NULL,
                `storageRelativePath` TEXT NOT NULL,
                `coverRelativePath` TEXT NOT NULL,
                `fileSizeBytes` INTEGER NOT NULL,
                `sha256` TEXT NOT NULL,
                `parseStatus` TEXT NOT NULL,
                `parserVersion` INTEGER NOT NULL,
                `importedAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                `lastOpenedAt` INTEGER NOT NULL,
                PRIMARY KEY(`bookId`)
            )""".trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_local_books_sha256` ON `local_books` (`sha256`)"
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `local_chapters` (
                `bookId` TEXT NOT NULL,
                `chapterId` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `orderIndex` INTEGER NOT NULL,
                `contentRelativePath` TEXT NOT NULL,
                `sourceCharLength` INTEGER NOT NULL,
                PRIMARY KEY(`bookId`, `chapterId`),
                FOREIGN KEY(`bookId`) REFERENCES `local_books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent()
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_local_chapters_bookId_orderIndex` ON `local_chapters` (`bookId`, `orderIndex`)"
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `local_assets` (
                `bookId` TEXT NOT NULL,
                `assetId` TEXT NOT NULL,
                `storageRelativePath` TEXT NOT NULL,
                `mimeType` TEXT NOT NULL,
                `sizeBytes` INTEGER NOT NULL,
                `sha256` TEXT NOT NULL,
                PRIMARY KEY(`bookId`, `assetId`),
                FOREIGN KEY(`bookId`) REFERENCES `local_books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent()
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `local_import_jobs` (
                `jobId` TEXT NOT NULL,
                `bookId` TEXT NOT NULL,
                `sourceDisplayName` TEXT NOT NULL,
                `sourceUri` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `stage` TEXT NOT NULL,
                `bytesCopied` INTEGER NOT NULL,
                `totalBytes` INTEGER NOT NULL,
                `errorCode` TEXT NOT NULL,
                `errorMessage` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`jobId`),
                FOREIGN KEY(`bookId`) REFERENCES `local_books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_local_import_jobs_bookId` ON `local_import_jobs` (`bookId`)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_local_import_jobs_status_updatedAt` ON `local_import_jobs` (`status`, `updatedAt`)"
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS `local_reading_progress` (
                `bookId` TEXT NOT NULL,
                `chapterId` TEXT NOT NULL,
                `positionKind` TEXT NOT NULL,
                `charOffset` INTEGER NOT NULL,
                `pageIndex` INTEGER NOT NULL,
                `anchorBlockIndex` INTEGER NOT NULL,
                `scrollOffsetPx` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`bookId`),
                FOREIGN KEY(`bookId`) REFERENCES `local_books`(`bookId`) ON UPDATE NO ACTION ON DELETE CASCADE
            )""".trimIndent()
        )
    }
}

/** Makes content hashes unique while preserving any legacy duplicate rows. */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Pending/empty and pre-existing duplicate values are not verified content hashes.
        db.execSQL(
            """UPDATE local_books
                SET sha256 = 'legacy:' || bookId
                WHERE trim(sha256) = ''
                   OR bookId IN (
                       SELECT bookId FROM local_books
                       WHERE sha256 IN (
                           SELECT sha256 FROM local_books GROUP BY sha256 HAVING COUNT(*) > 1
                       )
                   )""".trimIndent(),
        )
        // v3 already has a non-unique index with this name; it must be recreated as UNIQUE.
        db.execSQL("DROP INDEX IF EXISTS `index_local_books_sha256`")
        db.execSQL(
            "CREATE UNIQUE INDEX `index_local_books_sha256` ON `local_books` (`sha256`)"
        )
    }
}

@Database(
    entities = [
        BookshelfEntity::class,
        ReadingHistoryEntity::class,
        DownloadTaskEntity::class,
        LocalBookEntity::class,
        LocalChapterEntity::class,
        LocalAssetEntity::class,
        LocalImportJobEntity::class,
        LocalReadingProgressEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class PureCopyDatabase : RoomDatabase() {
    abstract fun bookshelfDao(): BookshelfDao
    abstract fun readingHistoryDao(): ReadingHistoryDao
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun localBookDao(): LocalBookDao
    abstract fun localChapterDao(): LocalChapterDao
    abstract fun localAssetDao(): LocalAssetDao
    abstract fun localImportJobDao(): LocalImportJobDao
    abstract fun localReadingProgressDao(): LocalReadingProgressDao
}
