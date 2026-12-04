package com.purecopy.reader.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalBookDao {
    @Query("SELECT * FROM local_books ORDER BY lastOpenedAt DESC, importedAt DESC")
    fun observeAll(): Flow<List<LocalBookEntity>>

    @Query("UPDATE local_books SET title = :title, author = :author, updatedAt = :updatedAt WHERE bookId = :bookId")
    suspend fun updateMetadata(bookId: String, title: String, author: String, updatedAt: Long)

    @Query("SELECT * FROM local_books WHERE bookId = :bookId LIMIT 1")
    suspend fun getById(bookId: String): LocalBookEntity?

    @Query("SELECT * FROM local_books WHERE sha256 = :sha256 LIMIT 1")
    suspend fun getBySha256(sha256: String): LocalBookEntity?

    /** Upsert avoids REPLACE semantics, which could cascade-delete child rows. */
    @Upsert
    suspend fun upsert(book: LocalBookEntity)

    @Upsert
    suspend fun upsertAll(books: List<LocalBookEntity>)

    @Query("UPDATE local_books SET parseStatus = :status, updatedAt = :updatedAt WHERE bookId = :bookId")
    suspend fun updateParseStatus(bookId: String, status: String, updatedAt: Long)

    @Query("UPDATE local_books SET lastOpenedAt = :openedAt, updatedAt = :openedAt WHERE bookId = :bookId")
    suspend fun markOpened(bookId: String, openedAt: Long)

    /** The repository must remove the corresponding private files after this succeeds. */
    @Query("DELETE FROM local_books WHERE bookId = :bookId")
    suspend fun deleteById(bookId: String)
}

@Dao
interface LocalChapterDao {
    @Query("SELECT * FROM local_chapters WHERE bookId = :bookId ORDER BY orderIndex ASC")
    fun observeForBook(bookId: String): Flow<List<LocalChapterEntity>>

    @Query("SELECT * FROM local_chapters WHERE bookId = :bookId ORDER BY orderIndex ASC")
    suspend fun getForBook(bookId: String): List<LocalChapterEntity>

    @Query("SELECT * FROM local_chapters WHERE bookId = :bookId AND chapterId = :chapterId LIMIT 1")
    suspend fun getById(bookId: String, chapterId: String): LocalChapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chapters: List<LocalChapterEntity>)

    @Query("DELETE FROM local_chapters WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)
}

@Dao
interface LocalAssetDao {
    @Query("SELECT * FROM local_assets WHERE bookId = :bookId")
    fun observeForBook(bookId: String): Flow<List<LocalAssetEntity>>

    @Query("SELECT * FROM local_assets WHERE bookId = :bookId AND assetId = :assetId LIMIT 1")
    suspend fun getById(bookId: String, assetId: String): LocalAssetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(assets: List<LocalAssetEntity>)

    @Query("DELETE FROM local_assets WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)
}

@Dao
interface LocalImportJobDao {
    @Query("SELECT * FROM local_import_jobs ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<LocalImportJobEntity>>

    @Query("SELECT * FROM local_import_jobs WHERE jobId = :jobId LIMIT 1")
    suspend fun getById(jobId: String): LocalImportJobEntity?

    @Query("SELECT * FROM local_import_jobs WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeForBook(bookId: String): Flow<List<LocalImportJobEntity>>

    @Query("SELECT * FROM local_import_jobs WHERE bookId = :bookId ORDER BY createdAt DESC")
    suspend fun getForBook(bookId: String): List<LocalImportJobEntity>

    @Query("SELECT * FROM local_import_jobs WHERE status IN ('QUEUED', 'COPYING', 'PARSING') ORDER BY createdAt ASC")
    suspend fun getRecoverableJobs(): List<LocalImportJobEntity>

    @Query("SELECT * FROM local_import_jobs WHERE sourceUri != ''")
    suspend fun getJobsWithRetainedSource(): List<LocalImportJobEntity>

    @Upsert
    suspend fun upsert(job: LocalImportJobEntity)

    @Query("UPDATE local_import_jobs SET sourceUri = :sourceUri, status = :status, stage = :stage, bytesCopied = :bytesCopied, totalBytes = :totalBytes, errorCode = :errorCode, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE jobId = :jobId")
    suspend fun updateProgress(
        jobId: String,
        sourceUri: String,
        status: String,
        stage: String,
        bytesCopied: Long,
        totalBytes: Long,
        errorCode: String,
        errorMessage: String,
        updatedAt: Long,
    )

    @Query("UPDATE local_import_jobs SET bookId = :bookId WHERE jobId = :jobId")
    suspend fun updateBookReference(jobId: String, bookId: String)

    @Query("UPDATE local_import_jobs SET sourceUri = '', updatedAt = :updatedAt WHERE jobId = :jobId")
    suspend fun clearSourceUri(jobId: String, updatedAt: Long)

    @Query("DELETE FROM local_import_jobs WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)
}

@Dao
interface LocalReadingProgressDao {
    @Query("SELECT * FROM local_reading_progress WHERE bookId = :bookId LIMIT 1")
    suspend fun getForBook(bookId: String): LocalReadingProgressEntity?

    @Query("SELECT * FROM local_reading_progress WHERE bookId = :bookId LIMIT 1")
    fun observeForBook(bookId: String): Flow<LocalReadingProgressEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: LocalReadingProgressEntity)

    @Query("DELETE FROM local_reading_progress WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)
}
