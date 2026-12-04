package com.purecopy.reader.feature.local

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.purecopy.reader.core.database.LocalBookEntity
import com.purecopy.reader.core.database.LocalImportJobEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalLibraryScreen(
    onBack: () -> Unit,
    onOpenBook: (String) -> Unit,
    viewModel: LocalLibraryViewModel = hiltViewModel(),
) {
    val books by viewModel.books.collectAsState()
    val jobs by viewModel.jobs.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<LocalBookEntity?>(null) }
    var deleting by remember { mutableStateOf<LocalBookEntity?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }

    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("本地书库") },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                actions = {
                    TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("导入文件") }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "支持 TXT、Markdown、EPUB、DOCX、CBZ、PDF，以及无 DRM 的 MOBI7/PalmDOC 子集。暂不支持 KF8、HUFF/CDIC 和受 DRM 保护的 MOBI。文件会复制到应用私有存储，不会修改原文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val visibleJobs = jobs.distinctBy { it.bookId }.filter { it.status != "COMPLETED" }
            if (visibleJobs.isNotEmpty()) {
                item { Text("导入任务", style = MaterialTheme.typography.titleMedium) }
                items(visibleJobs, key = { "job_${it.jobId}" }) { job -> ImportJobCard(job) }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("我的书籍", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    Text("${books.size} 本", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (books.isEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("书库还是空的", style = MaterialTheme.typography.titleMedium)
                            Text("导入一本 TXT、EPUB 或漫画压缩包开始阅读。", modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.padding(top = 16.dp)) {
                                Text("选择文件")
                            }
                        }
                    }
                }
            } else {
                items(books, key = { it.bookId }) { book ->
                    LocalBookCard(
                        book = book,
                        onOpen = { onOpenBook(book.bookId) },
                        onEdit = { editing = book },
                        onDelete = { deleting = book },
                        onRetry = { viewModel.retryParsing(book.bookId) },
                    )
                }
            }
        }
    }

    editing?.let { book ->
        EditBookDialog(
            book = book,
            onDismiss = { editing = null },
            onSave = { title, author ->
                viewModel.updateMetadata(book.bookId, title, author)
                editing = null
            },
        )
    }
    deleting?.let { book ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除本地书籍？") },
            text = { Text("将删除“${book.title}”及其应用内副本、章节和阅读进度。原始文件不会受到影响。") },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(book.bookId); deleting = null }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun ImportJobCard(job: LocalImportJobEntity) {
    val statusText = when (job.status) {
        "QUEUED" -> "等待导入"
        "COPYING" -> "正在复制文件"
        "PARSING" -> "正在解析章节"
        "FAILED" -> "导入失败"
        "CANCELLED" -> "已取消"
        else -> job.stage
    }
    val fraction = if (job.totalBytes > 0L) (job.bytesCopied.toFloat() / job.totalBytes).coerceIn(0f, 1f) else 0f
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(job.sourceDisplayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (job.status == "COPYING" && job.totalBytes > 0L) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                Text("${formatBytes(job.bytesCopied)} / ${formatBytes(job.totalBytes)}", style = MaterialTheme.typography.labelSmall)
            } else if (job.status == "QUEUED" || job.status == "PARSING") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (job.status == "FAILED" && job.errorMessage.isNotBlank()) {
                Text(job.errorMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun LocalBookCard(
    book: LocalBookEntity,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRetry: () -> Unit,
) {
    val ready = book.parseStatus == "READY"
    Card(onClick = { if (ready) onOpen() }, modifier = Modifier.fillMaxWidth(), enabled = ready) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(book.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(book.format, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                listOf(book.author.takeIf { it.isNotBlank() }, statusLabel(book.parseStatus), formatBytes(book.fileSizeBytes).takeIf { book.fileSizeBytes > 0L })
                    .filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (book.parseStatus == "PARSING" || book.parseStatus == "COPYING") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (book.parseStatus == "FAILED") {
                Text("解析失败。请检查文件是否损坏，或删除后重新导入。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onEdit) { Text("编辑信息") }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = onDelete) { Text("删除") }
                if (book.parseStatus == "FAILED" && book.fileSizeBytes > 0L) {
                    TextButton(onClick = onRetry) { Text("重新解析") }
                }
                if (ready) {
                    Spacer(Modifier.width(4.dp))
                    Button(onClick = onOpen) { Text("阅读") }
                }
            }
        }
    }
}

@Composable
private fun EditBookDialog(
    book: LocalBookEntity,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var title by remember(book.bookId) { mutableStateOf(book.title) }
    var author by remember(book.bookId) { mutableStateOf(book.author) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑书籍信息") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("书名") }, singleLine = true)
                OutlinedTextField(value = author, onValueChange = { author = it }, label = { Text("作者") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(title, author) }, enabled = title.isNotBlank()) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun statusLabel(status: String): String = when (status) {
    "READY" -> "可阅读"
    "PENDING" -> "等待解析"
    "COPYING" -> "正在复制"
    "PARSING" -> "正在解析"
    "FAILED" -> "解析失败"
    else -> status
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}
