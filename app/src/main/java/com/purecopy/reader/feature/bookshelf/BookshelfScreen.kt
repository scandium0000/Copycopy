package com.purecopy.reader.feature.bookshelf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.purecopy.reader.core.database.BookshelfEntity
import com.purecopy.reader.core.datastore.AppPreferencesRepository
import com.purecopy.reader.core.ui.components.ContentTypeSegmentedBar
import com.purecopy.reader.core.ui.components.EmptyStateView
import com.purecopy.reader.core.ui.components.WorkGridCard
import com.purecopy.reader.data.repository.LibraryRepository
import com.purecopy.reader.domain.model.ContentType
import com.purecopy.reader.domain.model.WorkSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BookshelfUiState(
    val contentType: ContentType = ContentType.MANGA,
    val isCheckingUpdates: Boolean = false,
    val isSyncingRemote: Boolean = false,
    val message: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val prefs: AppPreferencesRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(BookshelfUiState())
    val uiState: StateFlow<BookshelfUiState> = _uiState.asStateFlow()

    private val selectedType = MutableStateFlow(ContentType.MANGA)

    val items: StateFlow<List<BookshelfEntity>> = selectedType
        .flatMapLatest { type -> libraryRepository.observeBookshelf(type) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isLoggedIn: StateFlow<Boolean> = prefs.settings
        .flatMapLatest { MutableStateFlow(it.isLoggedIn) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun selectType(type: ContentType) {
        selectedType.value = type
        _uiState.update { it.copy(contentType = type) }
    }

    fun checkUpdates() {
        if (_uiState.value.isCheckingUpdates) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingUpdates = true, message = null) }
            val summary = libraryRepository.checkBookshelfUpdates(_uiState.value.contentType)
            _uiState.update {
                it.copy(
                    isCheckingUpdates = false,
                    message = "已检查 ${summary.checkedCount} 部作品，发现 ${summary.updatedCount} 部有更新" +
                        if (summary.failedCount > 0) "（${summary.failedCount} 部检查失败）" else "",
                )
            }
        }
    }

    fun syncRemoteCollections() {
        if (_uiState.value.isSyncingRemote) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingRemote = true, message = null) }
            runCatching { libraryRepository.syncRemoteCollections() }
                .onSuccess { count ->
                    _uiState.update {
                        it.copy(
                            isSyncingRemote = false,
                            message = if (count > 0) "已从拷贝账号导入 $count 部收藏" else "云端收藏已全部在本地书架中",
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isSyncingRemote = false,
                            message = err.localizedMessage ?: "同步官方收藏失败",
                        )
                    }
                }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookshelfScreen(
    onOpenDetail: (ContentType, String) -> Unit,
    onOpenLocalLibrary: () -> Unit,
    viewModel: BookshelfViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val items by viewModel.items.collectAsState()
    val isLoggedIn by viewModel.isLoggedIn.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    ContentTypeSegmentedBar(
                        selected = state.contentType,
                        onSelect = viewModel::selectType,
                    )
                },
                actions = {
                    IconButton(onClick = onOpenLocalLibrary) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = "打开本地书库")
                    }
                    if (isLoggedIn) {
                        IconButton(
                            onClick = viewModel::syncRemoteCollections,
                            enabled = !state.isSyncingRemote,
                        ) {
                            Icon(Icons.Rounded.CloudDownload, contentDescription = "导入拷贝收藏")
                        }
                    }
                    IconButton(
                        onClick = viewModel::checkUpdates,
                        enabled = !state.isCheckingUpdates,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "检查更新")
                    }
                },
            )
        },
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = state.isCheckingUpdates || state.isSyncingRemote,
            onRefresh = viewModel::checkUpdates,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (items.isEmpty()) {
                EmptyStateView(
                    title = if (state.contentType == ContentType.MANGA) "漫画书架还是空的" else "轻小说书架还是空的",
                    subtitle = if (isLoggedIn) "点击右上角云图标导入拷贝收藏，或在作品详情页加入书架" else "在作品详情页点击「加入书架」，无需登录即可本地追更",
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 94.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items, key = { "${it.sourceId}_${it.contentType}_${it.pathWord}" }) { item ->
                        val type = runCatching { ContentType.valueOf(item.contentType) }.getOrDefault(ContentType.MANGA)
                        val progressCaption = when {
                            item.lastReadChapterName.isNotBlank() -> "读至 ${item.lastReadChapterName}"
                            item.remoteLatestChapterName.isNotBlank() -> "最新 ${item.remoteLatestChapterName}"
                            else -> ""
                        }
                        WorkGridCard(
                            work = WorkSummary(
                                sourceId = item.sourceId,
                                contentType = type,
                                pathWord = item.pathWord,
                                uuid = item.uuid,
                                title = item.title,
                                cover = item.cover,
                                authors = item.authors.split(" / ").filter { it.isNotBlank() },
                                lastChapterName = progressCaption.ifBlank { null },
                            ),
                            showUpdateDot = item.hasUpdate,
                            onClick = { onOpenDetail(type, item.pathWord) },
                        )
                    }
                }
            }
        }
    }
}
