package com.purecopy.reader.data.repository.local

/** Stable values persisted in Room and WorkManager. */
object LocalBookImportState {
    const val JOB_QUEUED = "QUEUED"
    const val JOB_COPYING = "COPYING"
    const val JOB_PARSING = "PARSING"
    const val JOB_COMPLETED = "COMPLETED"
    const val JOB_FAILED = "FAILED"
    const val JOB_CANCELLED = "CANCELLED"

    const val STAGE_QUEUED = "QUEUED"
    const val STAGE_COPYING = "COPYING"
    const val STAGE_IMPORTED = "IMPORTED"
    const val STAGE_PARSING = "PARSING"
    const val STAGE_READY = "READY"
    const val STAGE_FAILED = "FAILED"

    const val PARSE_PENDING = "PENDING"
    const val PARSE_PARSING = "PARSING"
    const val PARSE_READY = "READY"
    const val PARSE_FAILED = "FAILED"

    fun pendingHash(bookId: String): String = "pending:$bookId"

    fun uniqueWorkName(jobId: String): String = "local-book-import:$jobId"
}

class LocalBookImportException(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/** Returned after a URI has been accepted, persisted, and queued. */
data class LocalBookImportRequest(
    val jobId: String,
    val bookId: String,
    val displayName: String,
    val format: LocalBookFormat,
)
