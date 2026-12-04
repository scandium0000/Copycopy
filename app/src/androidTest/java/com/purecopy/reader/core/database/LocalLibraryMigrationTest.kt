package com.purecopy.reader.core.database

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class LocalLibraryMigrationTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private var database: PureCopyDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "local-library-migration-${System.currentTimeMillis()}.db"
        createVersion2DatabaseWithExistingOnlineData()
    }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migration2To4PreservesOnlineRowsAndCreatesLocalLibraryTables() = runBlocking {
        val migrated = openLatestDatabase()

        val onlineHistory = migrated.readingHistoryDao().getOne(
            sourceId = "copymanga",
            contentType = "NOVEL",
            pathWord = "existing-work",
        )
        assertNotNull(onlineHistory)
        assertEquals("existing-chapter", onlineHistory?.chapterId)
        assertEquals(321, onlineHistory?.position)
        assertEquals(4, onlineHistory?.anchorBlockIndex)
        assertEquals(12, onlineHistory?.scrollOffsetPx)

        val localBook = LocalBookEntity(
            bookId = "local-book-1",
            title = "Local Novel",
            author = "Test Author",
            format = "DOCX",
            originalFileName = "novel.docx",
            storageRelativePath = "library/local-book-1/original/source.docx",
            coverRelativePath = "",
            fileSizeBytes = 1024L,
            sha256 = "test-hash",
            parseStatus = "READY",
            parserVersion = 1,
            importedAt = 100L,
            updatedAt = 100L,
            lastOpenedAt = 0L,
        )
        migrated.localBookDao().upsert(localBook)
        migrated.localChapterDao().upsertAll(
            listOf(
                LocalChapterEntity(
                    bookId = localBook.bookId,
                    chapterId = "chapter-1",
                    title = "Chapter One",
                    orderIndex = 0,
                    contentRelativePath = "library/local-book-1/content/v1/chapter-0001.json",
                    sourceCharLength = 500,
                ),
            ),
        )

        assertNotNull(migrated.localBookDao().getById(localBook.bookId))
        assertEquals(localBook.bookId, migrated.localBookDao().getBySha256("test-hash")?.bookId)
        assertEquals(1, migrated.localChapterDao().getForBook(localBook.bookId).size)

        // Updating parent metadata must not trigger REPLACE-style FK cascades.
        migrated.localBookDao().upsert(localBook.copy(title = "Updated Title"))
        assertEquals("Updated Title", migrated.localBookDao().getById(localBook.bookId)?.title)
        assertEquals(1, migrated.localChapterDao().getForBook(localBook.bookId).size)
    }

    @Test
    fun deletingLocalBookCascadesToItsLocalRowsOnly() = runBlocking {
        val migrated = openLatestDatabase()
        val book = LocalBookEntity(
            bookId = "local-book-cascade",
            title = "Cascade Test",
            author = "",
            format = "TXT",
            originalFileName = "cascade.txt",
            storageRelativePath = "library/local-book-cascade/original/source.txt",
            coverRelativePath = "",
            fileSizeBytes = 10L,
            sha256 = "hash",
            parseStatus = "READY",
            parserVersion = 1,
            importedAt = 100L,
            updatedAt = 100L,
            lastOpenedAt = 0L,
        )
        migrated.localBookDao().upsert(book)
        migrated.localChapterDao().upsertAll(
            listOf(
                LocalChapterEntity(book.bookId, "c1", "One", 0, "content/1.json", 10),
            ),
        )
        migrated.localReadingProgressDao().upsert(
            LocalReadingProgressEntity(book.bookId, "c1", "CHAR_OFFSET", 5, 0, 0, 0, 110L),
        )

        migrated.localBookDao().deleteById(book.bookId)

        assertNull(migrated.localBookDao().getById(book.bookId))
        assertEquals(0, migrated.localChapterDao().getForBook(book.bookId).size)
        assertNull(migrated.localReadingProgressDao().getForBook(book.bookId))
        assertNotNull(
            migrated.readingHistoryDao().getOne("copymanga", "NOVEL", "existing-work"),
        )
    }

    @Test
    fun migration3To4RewritesDuplicateAndBlankLegacyHashes() = runBlocking {
        val version4 = openLatestDatabase()
        val raw = version4.openHelper.writableDatabase
        raw.execSQL("DROP INDEX IF EXISTS `index_local_books_sha256`")

        fun insert(bookId: String, hash: String) {
            raw.execSQL(
                """INSERT INTO local_books (
                    bookId, title, author, format, originalFileName, storageRelativePath,
                    coverRelativePath, fileSizeBytes, sha256, parseStatus, parserVersion,
                    importedAt, updatedAt, lastOpenedAt
                ) VALUES (?, ?, '', 'TXT', ?, ?, '', 5, ?, 'READY', 1, 100, 100, 0)""".trimIndent(),
                arrayOf<Any?>(bookId, bookId, "$bookId.txt", "library/$bookId/original/source.txt", hash),
            )
        }

        insert("duplicate-one", "repeated-legacy-hash")
        insert("duplicate-two", "repeated-legacy-hash")
        insert("empty-hash", "")
        insert("valid-hash", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
        raw.execSQL("PRAGMA user_version = 3")
        version4.close()
        database = null

        val migrated = Room.databaseBuilder(
            context,
            PureCopyDatabase::class.java,
            databaseName,
        )
            .addMigrations(MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()
        database = migrated

        assertEquals("legacy:duplicate-one", migrated.localBookDao().getById("duplicate-one")?.sha256)
        assertEquals("legacy:duplicate-two", migrated.localBookDao().getById("duplicate-two")?.sha256)
        assertEquals("legacy:empty-hash", migrated.localBookDao().getById("empty-hash")?.sha256)
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            migrated.localBookDao().getById("valid-hash")?.sha256,
        )
    }

    @Test
    fun uniqueHashIndexPreventsConcurrentDuplicateRegistration() = runBlocking {
        val migrated = openLatestDatabase()
        fun book(id: String) = LocalBookEntity(
            bookId = id,
            title = id,
            author = "",
            format = "TXT",
            originalFileName = "$id.txt",
            storageRelativePath = "library/$id/original/source.txt",
            coverRelativePath = "",
            fileSizeBytes = 5L,
            sha256 = "same-real-content-hash",
            parseStatus = "PENDING",
            parserVersion = 1,
            importedAt = 100L,
            updatedAt = 100L,
            lastOpenedAt = 0L,
        )

        val raw = migrated.openHelper.writableDatabase
        fun insert(book: LocalBookEntity) {
            raw.execSQL(
                """INSERT INTO local_books (
                    bookId, title, author, format, originalFileName, storageRelativePath,
                    coverRelativePath, fileSizeBytes, sha256, parseStatus, parserVersion,
                    importedAt, updatedAt, lastOpenedAt
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent(),
                arrayOf<Any?>(
                    book.bookId, book.title, book.author, book.format, book.originalFileName,
                    book.storageRelativePath, book.coverRelativePath, book.fileSizeBytes,
                    book.sha256, book.parseStatus, book.parserVersion, book.importedAt,
                    book.updatedAt, book.lastOpenedAt,
                ),
            )
        }

        insert(book("hash-first"))
        val error = runCatching { insert(book("hash-second")) }.exceptionOrNull()
        assertTrue("duplicate content hash must be rejected by SQLite", error is SQLiteConstraintException)
    }

    private fun openLatestDatabase(): PureCopyDatabase {
        if (database == null) {
            database = Room.databaseBuilder(
                context,
                PureCopyDatabase::class.java,
                databaseName,
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .allowMainThreadQueries()
                .build()
        }
        return database!!
    }

    private fun createVersion2DatabaseWithExistingOnlineData() {
        val helper = object : SQLiteOpenHelper(context, databaseName, null, 2) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE `bookshelf_items` (
                        `sourceId` TEXT NOT NULL,
                        `contentType` TEXT NOT NULL,
                        `pathWord` TEXT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `cover` TEXT NOT NULL,
                        `authors` TEXT NOT NULL,
                        `lastReadChapterId` TEXT NOT NULL,
                        `lastReadChapterName` TEXT NOT NULL,
                        `lastReadPosition` INTEGER NOT NULL,
                        `remoteLatestChapterId` TEXT NOT NULL,
                        `remoteLatestChapterName` TEXT NOT NULL,
                        `hasUpdate` INTEGER NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`sourceId`, `contentType`, `pathWord`)
                    )""".trimIndent(),
                )
                db.execSQL(
                    """CREATE TABLE `reading_history` (
                        `sourceId` TEXT NOT NULL,
                        `contentType` TEXT NOT NULL,
                        `pathWord` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `cover` TEXT NOT NULL,
                        `chapterId` TEXT NOT NULL,
                        `chapterName` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `anchorBlockIndex` INTEGER NOT NULL DEFAULT 0,
                        `scrollOffsetPx` INTEGER NOT NULL DEFAULT 0,
                        `readAt` INTEGER NOT NULL,
                        PRIMARY KEY(`sourceId`, `contentType`, `pathWord`)
                    )""".trimIndent(),
                )
                db.execSQL(
                    """CREATE TABLE `download_tasks` (
                        `taskId` TEXT NOT NULL,
                        `sourceId` TEXT NOT NULL,
                        `contentType` TEXT NOT NULL,
                        `pathWord` TEXT NOT NULL,
                        `workTitle` TEXT NOT NULL,
                        `cover` TEXT NOT NULL,
                        `chapterId` TEXT NOT NULL,
                        `chapterName` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `downloadedCount` INTEGER NOT NULL,
                        `totalCount` INTEGER NOT NULL,
                        `localDir` TEXT NOT NULL,
                        `errorMessage` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`taskId`)
                    )""".trimIndent(),
                )
                val values = ContentValues().apply {
                    put("sourceId", "copymanga")
                    put("contentType", "NOVEL")
                    put("pathWord", "existing-work")
                    put("title", "Existing Online Work")
                    put("cover", "https://example.invalid/cover.jpg")
                    put("chapterId", "existing-chapter")
                    put("chapterName", "Existing Chapter")
                    put("position", 321)
                    put("anchorBlockIndex", 4)
                    put("scrollOffsetPx", 12)
                    put("readAt", 999L)
                }
                db.insertOrThrow("reading_history", null, values)
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }
}
