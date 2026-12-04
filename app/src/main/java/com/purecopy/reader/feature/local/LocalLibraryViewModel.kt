package com.purecopy.reader.feature.local

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.core.database.LocalImportJobEntity
import com.purecopy.reader.core.database.PureCopyDatabase
import com.purecopy.reader.data.repository.local.LocalBookImportManager
import com.purecopy.reader.data.repository.local.LocalBookLibraryManager
import com.purecopy.reader.data.repository.local.LocalBookImportRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@HiltViewModel
class LocalLibraryViewModel @Inject constructor(
    database: PureCopyDatabase,
    private val importManager: LocalBookImportManager,
    private val libraryManager: LocalBookLibraryManager,
) : ViewModel() {
    val books: StateFlow<List<LocalBookEntity>> = database.localBookDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val jobs: StateFlow<List<LocalImportJobEntity>> = database.localImportJobDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    fun import(uri: Uri) {
        viewModelScope.launch {
            runCatching { importManager.enqueue(uri) }
                .onSuccess { request: LocalBookImportRequest ->
                    _message.value = "已加入导入队列：${request.displayName}"
                }
                .onFailure { error -> _message.value = error.localizedMessage ?: "无法导入所选文件" }
        }
    }

    fun updateMetadata(bookId: String, title: String, author: String) {
        viewModelScope.launch {
            runCatching { libraryManager.updateMetadata(bookId, title, author) }
                .onSuccess { _message.value = "书籍信息已保存" }
                .onFailure { _message.value = it.localizedMessage ?: "保存书籍信息失败" }
        }
    }

    fun retryParsing(bookId: String) {
        viewModelScope.launch {
            runCatching { libraryManager.retryParsing(bookId) }
                .onSuccess { _message.value = "已重新加入解析队列" }
                .onFailure { _message.value = it.localizedMessage ?: "无法重新解析，请重新导入文件" }
        }
    }

    fun delete(bookId: String) {
        viewModelScope.launch {
            runCatching { libraryManager.deleteBook(bookId) }
                .onSuccess { _message.value = "已删除本地书籍" }
                .onFailure { _message.value = it.localizedMessage ?: "删除失败" }
        }
    }

    fun consumeMessage() { _message.value = null }
}
