package com.purecopy.reader.data.repository.local.parser

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.purecopy.reader.core.database.LocalChapterEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import com.purecopy.reader.data.repository.local.LocalBookImportState
import com.purecopy.reader.domain.model.NovelChapterContent
import com.purecopy.reader.domain.model.MangaChapterContent
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class LocalBookParseException(val code: String, message: String) : IllegalStateException(message)

/** Parses a copied original into reader-native chapter payloads and versioned private assets. */
@HiltWorker
class LocalBookParseWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParameters: WorkerParameters,
    private val database: PureCopyDatabase,
    private val parser: LocalBookParser,
    private val contentStore: LocalBookContentStore,
) : CoroutineWorker(appContext, workerParameters) {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val jobDao = database.localImportJobDao()
        val bookDao = database.localBookDao()
        val job = jobDao.getById(jobId) ?: return Result.success()
        if (job.status == LocalBookImportState.JOB_COMPLETED) return Result.success()
        if (job.status == LocalBookImportState.JOB_FAILED ||
            job.status == LocalBookImportState.JOB_CANCELLED
        ) return Result.failure()
        if (job.status != LocalBookImportState.JOB_PARSING) return Result.retry()

        val book = bookDao.getById(job.bookId) ?: run {
            markFailed(jobId, job.bookId, "BOOK_ROW_MISSING", "本地书籍记录不存在")
            return Result.failure()
        }
        val original = runCatching { contentStore.resolve(book.storageRelativePath) }.getOrNull()
            ?.takeIf(File::isFile)
            ?: run {
                markFailed(jobId, book.bookId, "ORIGINAL_FILE_MISSING", "原始文件缺失，请重新导入")
                return Result.failure()
            }

        val now = System.currentTimeMillis()
        bookDao.updateParseStatus(book.bookId, LocalBookImportState.PARSE_PARSING, now)
        jobDao.updateProgress(
            jobId = jobId,
            sourceUri = "",
            status = LocalBookImportState.JOB_PARSING,
            stage = LocalBookImportState.STAGE_PARSING,
            bytesCopied = book.fileSizeBytes,
            totalBytes = book.fileSizeBytes,
            errorCode = "",
            errorMessage = "",
            updatedAt = now,
        )
        return try {
            // Foreground promotion can fail on some platform states. Keep it inside the guarded
            // block so the durable Room job is marked failed instead of remaining PARSING forever.
            setForeground(foregroundInfo(job.sourceDisplayName, jobId, 0, 0))
            // Remove any abandoned parser output from a previous attempt before rebuilding it.
            val cleaned = withContext(Dispatchers.IO) {
                contentStore.deleteVersion(book.bookId, book.parserVersion)
            }
            if (!cleaned) throw IOException("Unable to clean previous parser output")
            verifyOriginalIntegrity(original, book.fileSizeBytes, book.sha256)
            val result = withContext(Dispatchers.IO) { parser.parse(book, original) }
            if (result.chapters.isEmpty()) throw IllegalArgumentException("No readable content was produced")

            val entities = result.chapters.map { chapter ->
                val payload = when (val value = chapter.payload) {
                    is ParsedNovelPayload -> json.encodeToString<NovelChapterContent>(value.content)
                    is ParsedMangaPayload -> json.encodeToString<MangaChapterContent>(value.content)
                }
                val relativePath = withContext(Dispatchers.IO) {
                    contentStore.writeChapterJson(
                        bookId = book.bookId,
                        parserVersion = book.parserVersion,
                        chapterId = chapter.chapterId,
                        json = payload,
                    )
                }
                LocalChapterEntity(
                    bookId = book.bookId,
                    chapterId = chapter.chapterId,
                    title = chapter.title,
                    orderIndex = chapter.orderIndex,
                    contentRelativePath = relativePath,
                    sourceCharLength = chapter.sourceCharLength,
                )
            }

            val completedAt = System.currentTimeMillis()
            database.withTransaction {
                database.localChapterDao().deleteForBook(book.bookId)
                database.localAssetDao().deleteForBook(book.bookId)
                database.localChapterDao().upsertAll(entities)
                if (result.assets.isNotEmpty()) database.localAssetDao().upsertAll(result.assets)
                val latestBook = bookDao.getById(book.bookId)
                    ?: throw IllegalStateException("本地书籍记录不存在")
                val (finalTitle, finalAuthor) = mergeLocalBookParsedMetadata(
                    currentTitle = latestBook.title,
                    currentAuthor = latestBook.author,
                    originalFileName = latestBook.originalFileName,
                    parsedTitle = result.title,
                    parsedAuthor = result.author,
                )
                bookDao.upsert(
                    latestBook.copy(
                        title = finalTitle,
                        author = finalAuthor,
                        parseStatus = LocalBookImportState.PARSE_READY,
                        updatedAt = completedAt,
                    ),
                )
                jobDao.updateProgress(
                    jobId = jobId,
                    sourceUri = "",
                    status = LocalBookImportState.JOB_COMPLETED,
                    stage = LocalBookImportState.STAGE_READY,
                    bytesCopied = book.fileSizeBytes,
                    totalBytes = book.fileSizeBytes,
                    errorCode = "",
                    errorMessage = "",
                    updatedAt = completedAt,
                )
            }
            // WorkManager progress is advisory; it must not undo an already committed parse if
            // its progress database update fails after the Room transaction succeeds.
            runCatching {
                setProgress(
                    workDataOf(
                        KEY_CHAPTER_COUNT to entities.size,
                        KEY_ASSET_COUNT to result.assets.size,
                        KEY_BOOK_ID to book.bookId,
                    ),
                )
            }
            Result.success(workDataOf(KEY_BOOK_ID to book.bookId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: LocalBookParseException) {
            cleanupAndFail(jobId, book.bookId, error.code, error.message ?: "原始文件校验失败")
            Result.failure(workDataOf(KEY_ERROR_CODE to error.code))
        } catch (error: IOException) {
            if (runAttemptCount < MAX_RETRY_COUNT) {
                Result.retry()
            } else {
                cleanupAndFail(jobId, book.bookId, "PARSE_IO_FAILED", "读取本地文件失败，请重新导入")
                Result.failure(workDataOf(KEY_ERROR_CODE to "PARSE_IO_FAILED"))
            }
        } catch (error: Exception) {
            val code = when (error) {
                is UnsupportedOperationException -> "FORMAT_NOT_IMPLEMENTED"
                is IllegalArgumentException -> "INVALID_OR_UNSAFE_DOCUMENT"
                else -> "PARSE_FAILED"
            }
            cleanupAndFail(
                jobId = jobId,
                bookId = book.bookId,
                code = code,
                message = error.message?.take(180) ?: "无法解析该文件，请检查文件是否损坏",
            )
            Result.failure(workDataOf(KEY_ERROR_CODE to code))
        }
    }

    private suspend fun verifyOriginalIntegrity(file: File, expectedSize: Long, expectedSha256: String) =
        withContext(Dispatchers.IO) {
            if (expectedSize <= 0L || !expectedSha256.matches(Regex("[0-9a-f]{64}"))) {
                throw LocalBookParseException("ORIGINAL_INTEGRITY_FAILED", "原始文件校验信息无效")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    size += count.toLong()
                    digest.update(buffer, 0, count)
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (size != expectedSize || actualHash != expectedSha256) {
                throw LocalBookParseException("ORIGINAL_INTEGRITY_FAILED", "原始文件完整性校验失败")
            }
        }

    private suspend fun cleanupAndFail(jobId: String, bookId: String, code: String, message: String) {
        withContext(Dispatchers.IO) {
            runCatching { contentStore.deleteVersion(bookId, database.localBookDao().getById(bookId)?.parserVersion ?: 1) }
        }
        markFailed(jobId, bookId, code, message)
    }

    private suspend fun markFailed(jobId: String, bookId: String, code: String, message: String) {
        val updatedAt = System.currentTimeMillis()
        database.withTransaction {
            database.localImportJobDao().updateProgress(
                jobId = jobId,
                sourceUri = "",
                status = LocalBookImportState.JOB_FAILED,
                stage = LocalBookImportState.STAGE_FAILED,
                bytesCopied = 0L,
                totalBytes = 0L,
                errorCode = code,
                errorMessage = message.take(240),
                updatedAt = updatedAt,
            )
            database.localBookDao().updateParseStatus(
                bookId,
                LocalBookImportState.PARSE_FAILED,
                updatedAt,
            )
        }
    }

    private fun foregroundInfo(title: String, jobId: String, progress: Int, max: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "本地文件导入", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("正在解析：$title")
            .setContentText("正在生成章节和阅读内容")
            .setProgress(max, progress, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        val id = jobId.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    companion object {
        const val KEY_JOB_ID = "local_book_job_id"
        const val KEY_BOOK_ID = "local_book_id"
        const val KEY_CHAPTER_COUNT = "chapter_count"
        const val KEY_ASSET_COUNT = "asset_count"
        const val KEY_ERROR_CODE = "error_code"
        private const val MAX_RETRY_COUNT = 2
        private const val NOTIFICATION_CHANNEL_ID = "local_book_import"
    }
}
