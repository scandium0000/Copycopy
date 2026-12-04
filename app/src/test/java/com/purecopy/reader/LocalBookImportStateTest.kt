package com.purecopy.reader

import com.purecopy.reader.data.repository.local.LocalBookImportState
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalBookImportStateTest {
    @Test
    fun pendingHashesAreUniquePerBookAndCannotBeMistakenForContentHashes() {
        assertEquals("pending:book-a", LocalBookImportState.pendingHash("book-a"))
        assertEquals("pending:book-b", LocalBookImportState.pendingHash("book-b"))
    }

    @Test
    fun workNamesAreStableAndScopedToOneImportJob() {
        assertEquals("local-book-import:job-1", LocalBookImportState.uniqueWorkName("job-1"))
        assertEquals("local-book-import:job-2", LocalBookImportState.uniqueWorkName("job-2"))
    }
}
