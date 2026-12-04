package com.purecopy.reader.data.repository.local

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.purecopy.reader.core.database.LocalImportJobEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.IOException
import java.util.concurrent.CancellationException

/** Copies one SAF document to private storage. Parsing is deliberately a separate pipeline stage. */
@HiltWorker
class LocalBookImportWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParameters: WorkerParameters,
    private val database: PureCopyDatabase,
    private val fileStore: LocalBookFileStore,
    private val importManager: LocalBookImportManager,
) : CoroutineWorker(appContext, workerParameters) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val jobDao = database.localImportJobDao()
        val bookDao = database.localBookDao()
        val job = jobDao.getById(jobId) ?: return Result.success()

        if (job.status == LocalBookImportState.JOB_COMPLETED) return Result.success()
        if (job.status == LocalBookImportState.JOB_FAILED ||
            job.status == LocalBookImportState.JOB_CANCELLED
        ) return Result.failure()

        val book = bookDao.getById(job.bookId) ?: run {
            releaseJobSource(job)
            markFailed(job, "BOOK_ROW_MISSING", "导入记录不完整，请重新选择文件")
            return Result.failure()
        }
        val format = runCatching { LocalBookFormat.valueOf(book.format) }.getOrNull()
            ?: run {
                releaseJobSource(job)
                markFailed(job, "UNSUPPORTED_FORMAT", "无法识别该文件格式，请重新导入")
                return Result.failure()
            }
        val sourceUri = runCatching { Uri.parse(job.sourceUri) }.getOrNull()
            ?: run {
                releaseJobSource(job)
                markFailed(job, "INVALID_SOURCE_URI", "原文件引用无效，请重新选择文件")
                return Result.failure()
            }

        return try {
            val now = System.currentTimeMillis()
            jobDao.updateProgress(
                jobId = job.jobId,
                sourceUri = job.sourceUri,
                status = LocalBookImportState.JOB_COPYING,
                stage = LocalBookImportState.STAGE_COPYING,
                bytesCopied = job.bytesCopied,
                totalBytes = job.totalBytes,
                errorCode = "",
                errorMessage = "",
                updatedAt = now,
            )
            setForeground(createForegroundInfo(job, 0L, job.totalBytes))

            // Recover an atomically published file if the process died before the Room commit.
            val existingFile = fileStore.inspectExistingOriginal(
                bookId = book.bookId,
                originalFileName = job.sourceDisplayName,
                format = format,
            )
            val stored = existingFile ?: run {
                if (!importManager.hasPersistedReadPermission(sourceUri)) {
                    throw LocalBookImportException(
                        "SOURCE_PERMISSION_REVOKED",
                        "原文件读取权限已失效，请重新导入",
                    )
                }
                val input = applicationContext.contentResolver.openInputStream(sourceUri)
                    ?: throw IOException("Selected document provider returned no input stream")
                fileStore.storeOriginal(
                    bookId = book.bookId,
                    originalFileName = job.sourceDisplayName,
                    format = format,
                    source = input,
                    expectedSizeBytes = job.totalBytes.takeIf { it > 0L },
                    onProgress = { copied, total ->
                        val progressAt = System.currentTimeMillis()
                        jobDao.updateProgress(
                            jobId = job.jobId,
                            sourceUri = job.sourceUri,
                            status = LocalBookImportState.JOB_COPYING,
                            stage = LocalBookImportState.STAGE_COPYING,
                            bytesCopied = copied,
                            totalBytes = total,
                            errorCode = "",
                            errorMessage = "",
                            updatedAt = progressAt,
                        )
                        setProgress(
                            workDataOf(
                                KEY_BYTES_COPIED to copied,
                                KEY_TOTAL_BYTES to total,
                            ),
                        )
                        setForeground(createForegroundInfo(job, copied, total))
                    },
                )
            }

            // The private copy is now durable. Release the external grant before clearing the
            // URI from Room, so a process death cannot leave an untracked persisted permission.
            importManager.releaseReadPermission(sourceUri)
            var duplicateBookId: String? = null
            val completedAt = System.currentTimeMillis()
            database.withTransaction {
                val duplicate = bookDao.getBySha256(stored.sha256)
                if (duplicate != null && duplicate.bookId != book.bookId) {
                    // Re-point the job before deleting the temporary parent row (FK is enforced).
                    jobDao.updateBookReference(job.jobId, duplicate.bookId)
                    jobDao.updateProgress(
                        jobId = job.jobId,
                        sourceUri = "",
                        status = LocalBookImportState.JOB_COMPLETED,
                        stage = LocalBookImportState.STAGE_IMPORTED,
                        bytesCopied = stored.sizeBytes,
                        totalBytes = stored.sizeBytes,
                        errorCode = "",
                        errorMessage = "",
                        updatedAt = completedAt,
                    )
                    bookDao.deleteById(book.bookId)
                    duplicateBookId = duplicate.bookId
                } else {
                    bookDao.upsert(
                        book.copy(
                            originalFileName = stored.originalFileName,
                            storageRelativePath = stored.relativePath,
                            fileSizeBytes = stored.sizeBytes,
                            sha256 = stored.sha256,
                            parseStatus = LocalBookImportState.PARSE_PENDING,
                            updatedAt = completedAt,
                        ),
                    )
                    jobDao.updateProgress(
                        jobId = job.jobId,
                        sourceUri = "",
                        status = LocalBookImportState.JOB_PARSING,
                        stage = LocalBookImportState.STAGE_PARSING,
                        bytesCopied = stored.sizeBytes,
                        totalBytes = stored.sizeBytes,
                        errorCode = "",
                        errorMessage = "",
                        updatedAt = completedAt,
                    )
                }
            }

            if (duplicateBookId != null) {
                fileStore.deleteBookDirectory(book.bookId)
            }
            Result.success(
                workDataOf(
                    KEY_BOOK_ID to (duplicateBookId ?: book.bookId),
                    KEY_DUPLICATE to (duplicateBookId != null),
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: LocalBookImportException) {
            importManager.releaseReadPermission(sourceUri)
            markFailed(job, error.code, error.message ?: "导入失败")
            runCatching { fileStore.deleteBookDirectory(book.bookId) }
            Result.failure(workDataOf(KEY_ERROR_CODE to error.code))
        } catch (error: LocalBookStorageException) {
            val code = when (error) {
                is InsufficientLocalStorageException -> "INSUFFICIENT_STORAGE"
                is EmptyLocalBookException -> "EMPTY_FILE"
                is LocalBookSizeMismatchException -> "SOURCE_SIZE_CHANGED"
                is LocalBookFileAlreadyExistsException -> "DESTINATION_CONFLICT"
                else -> "LOCAL_STORAGE_ERROR"
            }
            importManager.releaseReadPermission(sourceUri)
            markFailed(job, code, error.message ?: "本地存储失败")
            runCatching { fileStore.deleteBookDirectory(book.bookId) }
            Result.failure(workDataOf(KEY_ERROR_CODE to code))
        } catch (error: SecurityException) {
            importManager.releaseReadPermission(sourceUri)
            markFailed(job, "SOURCE_PERMISSION_REVOKED", "无法读取原文件，请重新导入")
            runCatching { fileStore.deleteBookDirectory(book.bookId) }
            Result.failure(workDataOf(KEY_ERROR_CODE to "SOURCE_PERMISSION_REVOKED"))
        } catch (error: IOException) {
            if (runAttemptCount < MAX_RETRY_COUNT) {
                jobDao.updateProgress(
                    jobId = job.jobId,
                    sourceUri = job.sourceUri,
                    status = LocalBookImportState.JOB_QUEUED,
                    stage = "WAITING_RETRY",
                    bytesCopied = 0L,
                    totalBytes = job.totalBytes,
                    errorCode = "TEMPORARY_IO_ERROR",
                    errorMessage = "读取暂时中断，系统将自动重试",
                    updatedAt = System.currentTimeMillis(),
                )
                Result.retry()
            } else {
                importManager.releaseReadPermission(sourceUri)
                markFailed(job, "SOURCE_READ_FAILED", "多次读取失败，请检查文件后重新导入")
                runCatching { fileStore.deleteBookDirectory(book.bookId) }
                Result.failure(workDataOf(KEY_ERROR_CODE to "SOURCE_READ_FAILED"))
            }
        } catch (error: Exception) {
            importManager.releaseReadPermission(sourceUri)
            markFailed(job, "IMPORT_FAILED", "导入失败，请重新选择文件")
            runCatching { fileStore.deleteBookDirectory(book.bookId) }
            Result.failure(workDataOf(KEY_ERROR_CODE to "IMPORT_FAILED"))
        }
    }

    private fun releaseJobSource(job: LocalImportJobEntity) {
        runCatching { Uri.parse(job.sourceUri) }.getOrNull()
            ?.takeIf { it.scheme == "content" }
            ?.let(importManager::releaseReadPermission)
    }

    private suspend fun markFailed(job: LocalImportJobEntity, code: String, message: String) {
        val now = System.currentTimeMillis()
        runCatching {
            database.localImportJobDao().updateProgress(
                jobId = job.jobId,
                sourceUri = "",
                status = LocalBookImportState.JOB_FAILED,
                stage = LocalBookImportState.STAGE_FAILED,
                bytesCopied = job.bytesCopied,
                totalBytes = job.totalBytes,
                errorCode = code,
                errorMessage = message,
                updatedAt = now,
            )
            database.localBookDao().updateParseStatus(
                job.bookId,
                LocalBookImportState.PARSE_FAILED,
                now,
            )
        }
    }

    private fun createForegroundInfo(
        job: LocalImportJobEntity,
        bytesCopied: Long,
        totalBytes: Long,
    ): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "本地文件导入",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val determinate = totalBytes > 0L
        val progress = if (determinate) {
            ((bytesCopied.coerceAtMost(totalBytes) * 100L) / totalBytes).toInt()
        } else 0
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("正在导入：${job.sourceDisplayName}")
            .setContentText(if (determinate) "${progress}%" else "正在复制文件")
            .setProgress(100, progress, !determinate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId(job.jobId),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(notificationId(job.jobId), notification)
        }
    }

    private fun notificationId(jobId: String): Int =
        jobId.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1)

    companion object {
        const val KEY_JOB_ID = "local_book_job_id"
        const val KEY_BOOK_ID = "local_book_id"
        const val KEY_BYTES_COPIED = "bytes_copied"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_DUPLICATE = "duplicate_content"
        const val KEY_ERROR_CODE = "error_code"
        private const val MAX_RETRY_COUNT = 3
        private const val NOTIFICATION_CHANNEL_ID = "local_book_import"
    }
}
