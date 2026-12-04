package com.purecopy.reader.data.repository.local

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.room.withTransaction
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import com.purecopy.reader.data.repository.local.parser.LocalBookParseWorker
import androidx.work.WorkManager
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.core.database.LocalImportJobEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Singleton

/** Coordinates SAF grants, Room registration, and durable unique WorkManager scheduling. */
@Singleton
class LocalBookImportManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PureCopyDatabase,
    private val fileStore: LocalBookFileStore,
) {
    private val resolver get() = context.contentResolver
    private val workManager by lazy { WorkManager.getInstance(context) }

    /**
     * Enqueue a URI returned by ACTION_OPEN_DOCUMENT / ActivityResultContracts.OpenDocument.
     * The caller must pass the selected content URI, not a filesystem path.
     */
    suspend fun enqueue(uri: Uri): LocalBookImportRequest {
        if (uri.scheme != "content") {
            throw LocalBookImportException("INVALID_URI", "请选择设备或云端文件提供器中的文档")
        }

        val metadata = withContext(Dispatchers.IO) { queryMetadata(uri) }
        val mimeType = withContext(Dispatchers.IO) { resolver.getType(uri) }
        val format = LocalBookFormat.detect(metadata.displayName, mimeType)
            ?: throw LocalBookImportException(
                "UNSUPPORTED_FORMAT",
                "暂不支持该文件格式：${metadata.displayName}",
            )

        // ACTION_OPEN_DOCUMENT grants temporary read access plus persistable access.
        withContext(Dispatchers.IO) {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (error: SecurityException) {
                throw LocalBookImportException(
                    "PERSISTABLE_PERMISSION_DENIED",
                    "文件提供器未授予可恢复的读取权限，请重新选择文件",
                    error,
                )
            }
        }

        var jobPersisted = false
        try {
            withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { /* Verify that the provider can open it now. */ }
                    ?: throw LocalBookImportException("SOURCE_UNAVAILABLE", "无法打开所选文件")
            }

            val now = System.currentTimeMillis()
            val bookId = UUID.randomUUID().toString()
            val jobId = UUID.randomUUID().toString()
            val safeName = LocalBookFileName.safeDisplayName(metadata.displayName)
            val expectedBytes = metadata.sizeBytes.coerceAtLeast(0L)
            val relativePath = "library/$bookId/original/source.${format.canonicalExtension}"

            val book = LocalBookEntity(
                bookId = bookId,
                title = LocalBookFileName.suggestedTitle(safeName),
                author = "",
                format = format.name,
                originalFileName = safeName,
                storageRelativePath = relativePath,
                coverRelativePath = "",
                fileSizeBytes = 0L,
                sha256 = LocalBookImportState.pendingHash(bookId),
                parseStatus = LocalBookImportState.PARSE_PENDING,
                parserVersion = 1,
                importedAt = now,
                updatedAt = now,
                lastOpenedAt = 0L,
            )
            val job = LocalImportJobEntity(
                jobId = jobId,
                bookId = bookId,
                sourceDisplayName = safeName,
                sourceUri = uri.toString(),
                status = LocalBookImportState.JOB_QUEUED,
                stage = LocalBookImportState.STAGE_QUEUED,
                bytesCopied = 0L,
                totalBytes = expectedBytes,
                errorCode = "",
                errorMessage = "",
                createdAt = now,
                updatedAt = now,
            )

            database.withTransaction {
                // The parent row must exist before the job because Room enforces its FK.
                database.localBookDao().upsert(book)
                database.localImportJobDao().upsert(job)
            }
            jobPersisted = true
            enqueueUnique(jobId)
            return LocalBookImportRequest(jobId, bookId, safeName, format)
        } catch (error: Throwable) {
            // Once Room contains the URI, retain the grant for startup recovery.
            if (!jobPersisted) releaseReadPermission(uri)
            throw error
        }
    }

    /** Reschedules durable unfinished jobs and releases grants left by a process-death window. */
    suspend fun recoverPendingJobs() {
        val jobDao = database.localImportJobDao()
        for (job in jobDao.getRecoverableJobs()) {
            if (job.status == LocalBookImportState.JOB_PARSING) {
                recoverParseWork(job)
                continue
            }
            val uri = runCatching { Uri.parse(job.sourceUri) }.getOrNull()
            val book = database.localBookDao().getById(job.bookId)
            val format = book?.format?.let { runCatching { LocalBookFormat.valueOf(it) }.getOrNull() }
            val alreadyCopied = if (format != null && book != null) {
                runCatching {
                    fileStore.inspectExistingOriginal(book.bookId, job.sourceDisplayName, format)
                }.getOrNull() != null
            } else false
            if (!alreadyCopied && (uri == null || !hasPersistedReadPermission(uri))) {
                val now = System.currentTimeMillis()
                jobDao.updateProgress(
                    jobId = job.jobId,
                    sourceUri = "",
                    status = LocalBookImportState.JOB_FAILED,
                    stage = LocalBookImportState.STAGE_FAILED,
                    bytesCopied = job.bytesCopied,
                    totalBytes = job.totalBytes,
                    errorCode = "SOURCE_PERMISSION_REVOKED",
                    errorMessage = "原文件读取权限已失效，请重新导入",
                    updatedAt = now,
                )
                database.localBookDao().updateParseStatus(
                    job.bookId,
                    LocalBookImportState.PARSE_FAILED,
                    now,
                )
                if (uri != null) releaseReadPermission(uri)
            } else {
                enqueueUnique(job.jobId)
            }
        }

        // Clean up any terminal record left by an interrupted/older worker implementation.
        for (job in jobDao.getJobsWithRetainedSource()) {
            if (job.status !in setOf(
                    LocalBookImportState.JOB_QUEUED,
                    LocalBookImportState.JOB_COPYING,
                )
            ) {
                runCatching { Uri.parse(job.sourceUri) }.getOrNull()?.let(::releaseReadPermission)
                jobDao.clearSourceUri(job.jobId, System.currentTimeMillis())
            }
        }
    }


    /**
     * A process can die after the copy stage commits PARSING but before the parser reaches a
     * terminal Room update. Reconcile WorkManager's unique chain instead of leaving a permanent
     * spinner when that chain has already failed or disappeared.
     */
    private suspend fun recoverParseWork(job: LocalImportJobEntity) {
        val jobDao = database.localImportJobDao()
        val workName = LocalBookImportState.uniqueWorkName(job.jobId)
        val workInfos = runCatching {
            workManager.getWorkInfosForUniqueWork(workName).get(2, TimeUnit.SECONDS)
        }.getOrNull()
        if (workInfos?.any { !it.state.isFinished } == true) return

        val book = database.localBookDao().getById(job.bookId)
        val format = book?.format?.let { runCatching { LocalBookFormat.valueOf(it) }.getOrNull() }
        val copiedOriginal = if (format != null) {
            runCatching {
                fileStore.inspectExistingOriginal(book.bookId, book.originalFileName, format)
            }.getOrNull()
        } else null

        if (book == null || copiedOriginal == null) {
            val now = System.currentTimeMillis()
            database.withTransaction {
                jobDao.updateProgress(
                    jobId = job.jobId,
                    sourceUri = "",
                    status = LocalBookImportState.JOB_FAILED,
                    stage = LocalBookImportState.STAGE_FAILED,
                    bytesCopied = job.bytesCopied,
                    totalBytes = job.totalBytes,
                    errorCode = "PARSE_RECOVERY_SOURCE_MISSING",
                    errorMessage = "解析任务中断且原始文件不可用，请重新导入",
                    updatedAt = now,
                )
                database.localBookDao().updateParseStatus(
                    job.bookId,
                    LocalBookImportState.PARSE_FAILED,
                    now,
                )
            }
            if (job.sourceUri.isNotBlank()) {
                runCatching { Uri.parse(job.sourceUri) }.getOrNull()?.let(::releaseReadPermission)
            }
            return
        }

        val request = OneTimeWorkRequestBuilder<LocalBookParseWorker>()
            .setInputData(
                Data.Builder().putString(LocalBookParseWorker.KEY_JOB_ID, job.jobId).build(),
            )
            .addTag("local-book-parse:${job.jobId}")
            .build()
        // KEEP is important if the earlier work-info query failed while a chain is still active.
        workManager.beginUniqueWork(workName, ExistingWorkPolicy.KEEP, request).enqueue()
    }

    fun enqueueUnique(jobId: String) {
        val request = OneTimeWorkRequestBuilder<LocalBookImportWorker>()
            .setInputData(Data.Builder().putString(LocalBookImportWorker.KEY_JOB_ID, jobId).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .addTag(LocalBookImportState.uniqueWorkName(jobId))
            .build()
        val parseRequest = OneTimeWorkRequestBuilder<LocalBookParseWorker>()
            .setInputData(Data.Builder().putString(LocalBookParseWorker.KEY_JOB_ID, jobId).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.SECONDS)
            .addTag("local-book-parse:$jobId")
            .build()
        workManager.beginUniqueWork(
            LocalBookImportState.uniqueWorkName(jobId),
            ExistingWorkPolicy.KEEP,
            request,
        ).then(parseRequest).enqueue()
    }

    private fun queryMetadata(uri: Uri): SourceMetadata {
        var name: String? = null
        var size = 0L
        val cursor: Cursor? = resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0 && !it.isNull(nameIndex)) name = it.getString(nameIndex)
                if (sizeIndex >= 0 && !it.isNull(sizeIndex)) size = it.getLong(sizeIndex)
            }
        }
        val fallback = uri.lastPathSegment?.substringAfterLast('/')
        return SourceMetadata(
            displayName = LocalBookFileName.safeDisplayName(name ?: fallback),
            sizeBytes = size.coerceAtLeast(0L),
        )
    }

    internal fun hasPersistedReadPermission(uri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    internal fun releaseReadPermission(uri: Uri) {
        runCatching {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private data class SourceMetadata(val displayName: String, val sizeBytes: Long)
}

@Singleton
class LocalBookImportRecovery @Inject constructor(
    private val manager: LocalBookImportManager,
) {
    suspend fun recover() = manager.recoverPendingJobs()
}
