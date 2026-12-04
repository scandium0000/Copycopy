package com.purecopy.reader.feature.local

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import coil3.compose.SubcomposeAsyncImage
import com.purecopy.reader.domain.model.NovelBlock
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collect

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalBookReaderScreen(
    bookId: String,
    onBack: () -> Unit,
    viewModel: LocalBookReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    var showContents by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(bookId) { viewModel.open(bookId) }
    LaunchedEffect(state.selectedIndex) {
        listState.scrollToItem(0)
    }
    LaunchedEffect(state.content, state.resumeIndex, state.resumeOffset) {
        if (state.content != null) {
            val lastIndex = when (val content = state.content) {
                is LocalReaderContent.Novel -> (content.value.blocks.size - 1).coerceAtLeast(0)
                is LocalReaderContent.Manga -> (content.value.pages.size - 1).coerceAtLeast(0)
                null -> 0
            }
            listState.scrollToItem(state.resumeIndex.coerceIn(0, lastIndex), state.resumeOffset.coerceAtLeast(0))
        }
    }
    LaunchedEffect(state.selectedIndex, state.content) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .drop(1)
            .distinctUntilChanged()
            .collect { (index, offset) -> viewModel.savePosition(index, offset) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(state.book?.title ?: "本地阅读")
                        state.chapters.getOrNull(state.selectedIndex)?.let {
                            Text(it.title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = { TextButton(onClick = { showContents = true }, enabled = state.chapters.isNotEmpty()) { Text("目录") } },
            )
        },
        bottomBar = {
            if (state.chapters.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(onClick = { viewModel.selectChapter(state.selectedIndex - 1) }, enabled = state.selectedIndex > 0) { Text("上一章") }
                    Text("${state.selectedIndex + 1} / ${state.chapters.size}", style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { viewModel.selectChapter(state.selectedIndex + 1) }, enabled = state.selectedIndex < state.chapters.lastIndex) { Text("下一章") }
                }
            }
        },
    ) { padding ->
        when {
            state.loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.error != null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(state.error ?: "读取失败", color = MaterialTheme.colorScheme.error)
            }
            state.content is LocalReaderContent.Novel -> {
                val content = state.content as LocalReaderContent.Novel
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(content.value.blocks) { index, block ->
                        when (block) {
                            is NovelBlock.Heading -> Text(
                                block.title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
                            )
                            is NovelBlock.Paragraph -> Text(
                                block.text,
                                style = MaterialTheme.typography.bodyLarge,
                                lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.45f,
                            )
                            is NovelBlock.Illustration -> {
                                val file = content.illustrationFiles[index]
                                if (file != null && file.isFile) {
                                    SubcomposeAsyncImage(
                                        model = file,
                                        contentDescription = block.caption,
                                        modifier = Modifier.fillMaxWidth().height(280.dp),
                                    )
                                } else if (block.caption.isNotBlank()) {
                                    Text(block.caption, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
            state.content is LocalReaderContent.Manga -> {
                val content = state.content as LocalReaderContent.Manga
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(content.value.pages) { index, page ->
                        val file = content.pageFiles.getOrNull(index)
                        if (file != null && file.isFile) {
                            SubcomposeAsyncImage(
                                model = file,
                                contentDescription = "第 ${index + 1} 页",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text("第 ${index + 1} 页图片缺失", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            else -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("没有可显示的章节内容")
            }
        }
    }

    if (showContents) {
        ModalBottomSheet(onDismissRequest = { showContents = false }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text("章节目录", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                state.chapters.forEachIndexed { index, chapter ->
                    TextButton(
                        onClick = { showContents = false; viewModel.selectChapter(index) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "${index + 1}. ${chapter.title}",
                            modifier = Modifier.fillMaxWidth(),
                            color = if (index == state.selectedIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}
