package com.purecopy.reader.data.repository.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.withTransaction
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.purecopy.reader.core.database.LocalImportJobEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import com.purecopy.reader.data.repository.local.parser.LocalBookContentStore
import com.purecopy.reader.data.repository.local.parser.LocalBookParseWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/** Owns user-visible local-library operations that span Room, WorkManager, and private files. */
@Singleton
class LocalBookLibraryManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PureCopyDatabase,
    private val fileStore: LocalBookFileStore,
    private val contentStore: LocalBookContentStore,
) {
    suspend fun updateMetadata(bookId: String, title: String, author: String) {
        val safeTitle = title.trim().take(180)
        val safeAuthor = author.trim().take(120)
        require(safeTitle.isNotBlank()) { "书名不能为空" }
        require(database.localBookDao().getById(bookId) != null) { "本地书籍不存在" }
        database.localBookDao().updateMetadata(bookId, safeTitle, safeAuthor, System.currentTimeMillis())
    }

    /** Re-runs parsing from the already copied original without asking the user to select it again. */
    suspend fun retryParsing(bookId: String) {
        val book = database.localBookDao().getById(bookId) ?: error("本地书籍不存在")
        val original = contentStore.resolve(book.storageRelativePath)
        require(original.isFile && original.length() > 0L) { "原始文件缺失，请重新导入" }
        require(book.sha256.matches(Regex("[0-9a-f]{64}"))) { "原始文件尚未完成复制" }
        val now = System.currentTimeMillis()
        val jobId = UUID.randomUUID().toString()
        val job = LocalImportJobEntity(
            jobId = jobId,
            bookId = bookId,
            sourceDisplayName = book.originalFileName,
            sourceUri = "",
            status = LocalBookImportState.JOB_PARSING,
            stage = LocalBookImportState.STAGE_PARSING,
            bytesCopied = book.fileSizeBytes,
            totalBytes = book.fileSizeBytes,
            errorCode = "",
            errorMessage = "",
            createdAt = now,
            updatedAt = now,
        )
        database.withTransaction {
            database.localImportJobDao().upsert(job)
            database.localBookDao().updateParseStatus(bookId, LocalBookImportState.PARSE_PARSING, now)
        }
        val request = OneTimeWorkRequestBuilder<LocalBookParseWorker>()
            .setInputData(workDataOf(LocalBookParseWorker.KEY_JOB_ID to jobId))
            .addTag("local-book-parse:$jobId")
            .build()
        WorkManager.getInstance(context).beginUniqueWork(
            LocalBookImportState.uniqueWorkName(jobId),
            ExistingWorkPolicy.KEEP,
            request,
        ).enqueue()
    }

    /** Cancels active work, removes private files, then cascades the Room rows. */
    suspend fun deleteBook(bookId: String) {
        require(database.localBookDao().getById(bookId) != null) { "本地书籍不存在" }
        val jobs = database.localImportJobDao().getForBook(bookId)
        val workManager = WorkManager.getInstance(context)
        jobs.forEach { job ->
            val workName = LocalBookImportState.uniqueWorkName(job.jobId)
            val cancellation = workManager.cancelUniqueWork(workName)
            awaitWorkStopped(workManager, workName, cancellation)
            if (job.sourceUri.isNotBlank()) {
                runCatching {
                    val uri = Uri.parse(job.sourceUri)
                    if (uri.scheme == "content") {
                        context.contentResolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                }
            }
        }
        if (!fileStore.deleteBookDirectory(bookId)) {
            throw IllegalStateException("无法清理书籍文件，请稍后重试")
        }
        database.withTransaction {
            database.localBookDao().deleteById(bookId)
        }
    }

    private suspend fun awaitWorkStopped(
        workManager: WorkManager,
        workName: String,
        cancellation: Operation,
    ) {
        withContext(Dispatchers.IO) {
            // Wait until WorkManager has committed the cancellation request before observing states.
            cancellation.result.get(5, TimeUnit.SECONDS)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) break
                val timeout = minOf(remaining, TimeUnit.SECONDS.toNanos(1))
                val infos = workManager.getWorkInfosForUniqueWork(workName)
                    .get(timeout, TimeUnit.NANOSECONDS)
                if (infos.isEmpty() || infos.all { it.state.isFinished }) return@withContext
                Thread.sleep(100L)
            }
            throw IllegalStateException("后台导入任务仍在停止，请稍后重试删除")
        }
    }
}
