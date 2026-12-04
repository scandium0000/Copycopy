package com.purecopy.reader.feature.reader.novel

import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.purecopy.reader.core.datastore.AppPreferencesRepository
import com.purecopy.reader.core.datastore.AppSettings
import com.purecopy.reader.core.datastore.NovelPageMode
import com.purecopy.reader.core.datastore.NovelThemePreset
import com.purecopy.reader.core.text.ChineseConverter
import com.purecopy.reader.core.ui.components.EmptyStateView
import com.purecopy.reader.core.ui.components.ErrorRetryView
import com.purecopy.reader.core.ui.components.LoadingBox
import com.purecopy.reader.data.repository.LibraryRepository
import com.purecopy.reader.domain.model.ContentType
import com.purecopy.reader.domain.model.NovelBlock
import com.purecopy.reader.domain.model.NovelChapterContent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject
import kotlin.math.abs

data class NovelReaderUiState(
    val isLoading: Boolean = true,
    val content: NovelChapterContent? = null,
    val charOffset: Int = 0,
    val anchorBlockIndex: Int = 0,
    val scrollOffsetPx: Int = 0,
    val error: String? = null,
)

@HiltViewModel
class NovelReaderViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val prefs: AppPreferencesRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(NovelReaderUiState())
    val uiState: StateFlow<NovelReaderUiState> = _uiState.asStateFlow()

    val settings: StateFlow<AppSettings> = prefs.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    private var pathWord: String = ""
    private var workTitle: String = ""
    private var workCover: String = ""

    fun openVolume(pathWord: String, volumeId: String, title: String, cover: String) {
        this.pathWord = pathWord
        this.workTitle = title
        this.workCover = cover
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val history = libraryRepository.getHistoryItem(ContentType.NOVEL, pathWord)
            val resumeHistory = history?.takeIf { it.chapterId == volumeId }
            val resumeOffset = resumeHistory?.position ?: 0
            val resumeBlockIndex = resumeHistory?.anchorBlockIndex ?: 0
            val resumeScrollOffsetPx = resumeHistory?.scrollOffsetPx ?: 0

            runCatching { libraryRepository.loadNovelVolumeOfflineFirst(pathWord, volumeId) }
                .onSuccess { vol ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            content = vol,
                            charOffset = resumeOffset,
                            anchorBlockIndex = resumeBlockIndex,
                            scrollOffsetPx = resumeScrollOffsetPx,
                            error = null,
                        )
                    }
                    persistProgress(
                        vol, resumeOffset, resumeBlockIndex, resumeScrollOffsetPx
                    )
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = err.localizedMessage ?: "加载轻小说章节失败",
                        )
                    }
                }
        }
    }

    fun onCharOffsetChanged(offset: Int, anchorBlockIndex: Int? = null) {
        val vol = _uiState.value.content ?: return
        val safe = offset.coerceAtLeast(0)
        val safeBlockIndex = (anchorBlockIndex ?: _uiState.value.anchorBlockIndex).coerceAtLeast(0)
        if (_uiState.value.charOffset == safe &&
            _uiState.value.anchorBlockIndex == safeBlockIndex &&
            _uiState.value.scrollOffsetPx == 0
        ) return
        _uiState.update {
            it.copy(
                charOffset = safe,
                anchorBlockIndex = safeBlockIndex,
                scrollOffsetPx = 0,
            )
        }
        persistProgress(vol, safe, safeBlockIndex, 0)
    }

    fun onScrollAnchorChanged(blockIndex: Int, charOffset: Int, scrollOffsetPx: Int) {
        val vol = _uiState.value.content ?: return
        val safeBlockIndex = blockIndex.coerceAtLeast(0)
        val safeCharOffset = charOffset.coerceAtLeast(0)
        val safeScrollOffset = scrollOffsetPx.coerceAtLeast(0)
        val current = _uiState.value
        if (current.anchorBlockIndex == safeBlockIndex &&
            current.charOffset == safeCharOffset &&
            current.scrollOffsetPx == safeScrollOffset
        ) return

        _uiState.update {
            it.copy(
                anchorBlockIndex = safeBlockIndex,
                charOffset = safeCharOffset,
                scrollOffsetPx = safeScrollOffset,
            )
        }
        persistProgress(vol, safeCharOffset, safeBlockIndex, safeScrollOffset)
    }

    fun goPrevVolume() {
        val prev = _uiState.value.content?.prevVolumeId ?: return
        openVolume(pathWord, prev, workTitle, workCover)
    }

    fun goNextVolume() {
        val next = _uiState.value.content?.nextVolumeId ?: return
        openVolume(pathWord, next, workTitle, workCover)
    }

    fun updateNovelSettings(
        pageMode: NovelPageMode = settings.value.novelPageMode,
        theme: NovelThemePreset = settings.value.novelTheme,
        fontSizeSp: Float = settings.value.novelFontSizeSp,
        lineHeight: Float = settings.value.novelLineHeightMultiplier,
        paragraphSpacingDp: Float = settings.value.novelParagraphSpacingDp,
        horizontalPaddingDp: Float = settings.value.novelHorizontalPaddingDp,
        useSerifFont: Boolean = settings.value.novelUseSerifFont,
        convertT2S: Boolean = settings.value.novelConvertT2S,
        customFontPath: String = settings.value.novelCustomFontPath,
        volumeKeyTurn: Boolean = settings.value.novelVolumeKeyTurn,
    ) {
        viewModelScope.launch {
            prefs.updateNovelReader(
                pageMode = pageMode,
                theme = theme,
                fontSizeSp = fontSizeSp,
                lineHeight = lineHeight,
                paragraphSpacingDp = paragraphSpacingDp,
                horizontalPaddingDp = horizontalPaddingDp,
                useSerifFont = useSerifFont,
                convertT2S = convertT2S,
                customFontPath = customFontPath,
                volumeKeyTurn = volumeKeyTurn,
            )
        }
    }

    private fun persistProgress(
        vol: NovelChapterContent,
        offset: Int,
        anchorBlockIndex: Int,
        scrollOffsetPx: Int,
    ) {
        viewModelScope.launch {
            libraryRepository.recordReadProgress(
                type = ContentType.NOVEL,
                pathWord = pathWord,
                title = workTitle,
                cover = workCover,
                chapterId = vol.volumeId,
                chapterName = vol.volumeName,
                position = offset,
                anchorBlockIndex = anchorBlockIndex,
                scrollOffsetPx = scrollOffsetPx,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelReaderScreen(
    pathWord: String,
    volumeId: String,
    workTitle: String,
    workCover: String,
    onBack: () -> Unit,
    viewModel: NovelReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showControls by remember { mutableStateOf(false) }
    var showTypographySheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var zoomedIllustration by remember { mutableStateOf<Any?>(null) }

    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                val outFile = File(context.filesDir, "custom_novel_font.ttf")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
                viewModel.updateNovelSettings(customFontPath = outFile.absolutePath)
            }
        }
    }

    LaunchedEffect(pathWord, volumeId) {
        viewModel.openVolume(pathWord, volumeId, workTitle, workCover)
    }

    val bgColor = Color(settings.novelTheme.backgroundHex)
    val textColor = Color(settings.novelTheme.textHex)
    val fontFamily = remember(settings.novelUseSerifFont, settings.novelCustomFontPath) {
        val customFile = settings.novelCustomFontPath.takeIf { it.isNotBlank() }?.let { File(it) }
        if (customFile != null && customFile.exists()) {
            runCatching { FontFamily(Typeface.createFromFile(customFile)) }
                .getOrDefault(if (settings.novelUseSerifFont) FontFamily.Serif else FontFamily.SansSerif)
        } else {
            if (settings.novelUseSerifFont) FontFamily.Serif else FontFamily.SansSerif
        }
    }

    val rawContent = state.content
    val displayedBlocks = remember(rawContent, settings.novelConvertT2S) {
        val blocks = rawContent?.blocks ?: emptyList()
        if (!settings.novelConvertT2S) blocks
        else blocks.map { b ->
            when (b) {
                is NovelBlock.Heading -> b.copy(title = ChineseConverter.toSimplified(b.title, true))
                is NovelBlock.Paragraph -> b.copy(text = ChineseConverter.toSimplified(b.text, true))
                is NovelBlock.Illustration -> b.copy(caption = ChineseConverter.toSimplified(b.caption, true))
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor),
    ) {
        val vpWidthDp = maxWidth.value
        val vpHeightDp = maxHeight.value
        val fontScale = LocalDensity.current.fontScale
        val systemBarsInsetDp =
            WindowInsets.statusBars.asPaddingValues().calculateTopPadding().value +
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().value
        val reservedVerticalSpaceDp = novelPageVerticalReserveDp(
            systemBarsInsetDp = systemBarsInsetDp,
            fontScale = fontScale,
        )

        val pages = remember(
            displayedBlocks,
            vpWidthDp,
            vpHeightDp,
            fontScale,
            reservedVerticalSpaceDp,
            settings.novelFontSizeSp,
            settings.novelLineHeightMultiplier,
            settings.novelParagraphSpacingDp,
            settings.novelHorizontalPaddingDp,
        ) {
            NovelPaginator.paginate(
                blocks = displayedBlocks,
                viewportWidthDp = vpWidthDp,
                viewportHeightDp = vpHeightDp,
                fontSizeSp = settings.novelFontSizeSp,
                lineHeightMultiplier = settings.novelLineHeightMultiplier,
                paragraphSpacingDp = settings.novelParagraphSpacingDp,
                horizontalPaddingDp = settings.novelHorizontalPaddingDp,
                fontScale = fontScale,
                reservedVerticalSpaceDp = reservedVerticalSpaceDp,
            )
        }

        val pagerState = rememberPagerState(pageCount = { pages.size.coerceAtLeast(1) })
        val scrollState = rememberLazyListState()
        var scrollRestoreCompleted by remember(rawContent?.volumeId) { mutableStateOf(false) }
        var currentPageIdx by remember { mutableIntStateOf(0) }

        LaunchedEffect(pages, rawContent?.volumeId, settings.novelPageMode) {
            if (pages.isNotEmpty() && settings.novelPageMode != NovelPageMode.SCROLL) {
                val target = NovelPaginator.findPageIndexForOffset(pages, state.charOffset)
                pagerState.scrollToPage(target)
                currentPageIdx = target
            }
        }

        LaunchedEffect(pagerState, pages, settings.novelPageMode) {
            if (settings.novelPageMode == NovelPageMode.SCROLL) return@LaunchedEffect
            snapshotFlow { pagerState.currentPage }
                .distinctUntilChanged()
                .collect { pageIdx ->
                    currentPageIdx = pageIdx
                    pages.getOrNull(pageIdx)?.let { page ->
                        val blockIndex = findNovelBlockIndexForOffset(displayedBlocks, page.startCharOffset)
                        viewModel.onCharOffsetChanged(page.startCharOffset, blockIndex)
                    }
                }
        }

        LaunchedEffect(rawContent?.volumeId, settings.novelPageMode, displayedBlocks) {
            if (settings.novelPageMode != NovelPageMode.SCROLL ||
                rawContent == null || displayedBlocks.isEmpty()
            ) return@LaunchedEffect

            scrollRestoreCompleted = false
            val savedBlockIndex = state.anchorBlockIndex.takeIf { index ->
                index in 0..displayedBlocks.size &&
                    novelCharOffsetAtBlockIndex(displayedBlocks, index) == state.charOffset
            }
            val targetIndex = savedBlockIndex
                ?: findNovelBlockIndexForOffset(displayedBlocks, state.charOffset)
            scrollState.scrollToItem(targetIndex, state.scrollOffsetPx.coerceAtLeast(0))
            scrollRestoreCompleted = true
        }

        LaunchedEffect(
            scrollState,
            rawContent?.volumeId,
            settings.novelPageMode,
            scrollRestoreCompleted,
            displayedBlocks,
        ) {
            if (settings.novelPageMode != NovelPageMode.SCROLL ||
                !scrollRestoreCompleted || rawContent == null || displayedBlocks.isEmpty()
            ) return@LaunchedEffect

            snapshotFlow {
                scrollState.firstVisibleItemIndex to scrollState.firstVisibleItemScrollOffset
            }
                .distinctUntilChanged()
                .collectLatest { (visibleIndex, visibleOffsetPx) ->
                    delay(300)
                    val safeIndex = visibleIndex.coerceIn(0, displayedBlocks.size)
                    val safeOffsetPx = if (safeIndex == displayedBlocks.size) 0 else visibleOffsetPx
                    val charOffset = novelCharOffsetAtBlockIndex(displayedBlocks, safeIndex)
                    viewModel.onScrollAnchorChanged(safeIndex, charOffset, safeOffsetPx)
                }
        }

        DisposableEffect(
            scrollState,
            rawContent?.volumeId,
            settings.novelPageMode,
            scrollRestoreCompleted,
            displayedBlocks,
        ) {
            onDispose {
                if (settings.novelPageMode == NovelPageMode.SCROLL &&
                    scrollRestoreCompleted && rawContent != null && displayedBlocks.isNotEmpty()
                ) {
                    val safeIndex = scrollState.firstVisibleItemIndex.coerceIn(0, displayedBlocks.size)
                    val safeOffsetPx = if (safeIndex == displayedBlocks.size) 0
                    else scrollState.firstVisibleItemScrollOffset
                    viewModel.onScrollAnchorChanged(
                        safeIndex,
                        novelCharOffsetAtBlockIndex(displayedBlocks, safeIndex),
                        safeOffsetPx,
                    )
                }
            }
        }

        fun stepPage(delta: Int) {
            if (settings.novelPageMode == NovelPageMode.SCROLL) {
                val target = (scrollState.firstVisibleItemIndex + delta * 3)
                    .coerceIn(0, (displayedBlocks.size - 1).coerceAtLeast(0))
                scope.launch { scrollState.animateScrollToItem(target) }
                return
            }
            val next = pagerState.currentPage + delta
            when {
                next < 0 -> viewModel.goPrevVolume()
                next >= pages.size -> viewModel.goNextVolume()
                else -> scope.launch { pagerState.animateScrollToPage(next) }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onKeyEvent { event ->
                    if (settings.novelVolumeKeyTurn && event.type == KeyEventType.KeyDown) {
                        when (event.key) {
                            Key.VolumeUp -> {
                                stepPage(-1)
                                true
                            }
                            Key.VolumeDown -> {
                                stepPage(1)
                                true
                            }
                            else -> false
                        }
                    } else {
                        false
                    }
                },
        ) {
            when {
                state.isLoading -> LoadingBox()
                state.error != null && rawContent == null -> {
                    ErrorRetryView(
                        message = state.error!!,
                        onRetry = { viewModel.openVolume(pathWord, volumeId, workTitle, workCover) },
                    )
                }
                rawContent != null && rawContent.isLocked -> {
                    EmptyStateView(
                        title = "该卷暂被拷贝服务端锁定",
                        subtitle = "请尝试登录拷贝漫画账号、切换大陆/海外线路或开启网络工具箱中的 WebView 兜底解析",
                    )
                }
                rawContent != null && displayedBlocks.isEmpty() -> {
                    EmptyStateView("该卷暂无可显示的正文内容")
                }
                rawContent != null -> {
                    if (settings.novelPageMode == NovelPageMode.SCROLL) {
                        LazyColumn(
                            state = scrollState,
                            contentPadding = PaddingValues(
                                start = settings.novelHorizontalPaddingDp.dp,
                                end = settings.novelHorizontalPaddingDp.dp,
                                top = 48.dp,
                                bottom = 64.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(settings.novelParagraphSpacingDp.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTapGestures(onTap = { showControls = !showControls })
                                },
                        ) {
                            items(displayedBlocks) { block ->
                                NovelBlockView(
                                    block = block,
                                    textColor = textColor,
                                    fontFamily = fontFamily,
                                    fontSizeSp = settings.novelFontSizeSp,
                                    lineHeightMultiplier = settings.novelLineHeightMultiplier,
                                    onZoomImage = { zoomedIllustration = it },
                                )
                            }
                            item(key = "vol_footer") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = viewModel::goPrevVolume,
                                        enabled = rawContent.prevVolumeId != null,
                                        modifier = Modifier.weight(1f),
                                    ) { Text("上一卷") }
                                    Button(
                                        onClick = viewModel::goNextVolume,
                                        enabled = rawContent.nextVolumeId != null,
                                        modifier = Modifier.weight(1f),
                                    ) { Text("下一卷") }
                                }
                            }
                        }
                    } else {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { pageIndex ->
                            val slice = pages.getOrNull(pageIndex)
                            val pageOffset = (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction
                            val coverMod = if (settings.novelPageMode == NovelPageMode.COVER) {
                                Modifier.graphicsLayer {
                                    alpha = 1f - (abs(pageOffset) * 0.25f).coerceIn(0f, 0.35f)
                                    shadowElevation = if (pageOffset < 0f) 16f else 0f
                                }
                            } else {
                                Modifier
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(coverMod)
                                    .background(bgColor)
                                    .statusBarsPadding()
                                    .navigationBarsPadding()
                                    .pointerInput(pageIndex) {
                                        detectTapGestures(
                                            onTap = { tap ->
                                                val w = size.width.toFloat().coerceAtLeast(1f)
                                                val r = tap.x / w
                                                when {
                                                    r < 0.30f -> stepPage(-1)
                                                    r > 0.70f -> stepPage(1)
                                                    else -> showControls = !showControls
                                                }
                                            },
                                        )
                                    }
                                    .padding(
                                        horizontal = settings.novelHorizontalPaddingDp.dp,
                                        vertical = 12.dp,
                                    ),
                            ) {
                                Text(
                                    text = rawContent.volumeName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textColor.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(10.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(settings.novelParagraphSpacingDp.dp),
                                ) {
                                    slice?.blocks?.forEach { block ->
                                        NovelBlockView(
                                            block = block,
                                            textColor = textColor,
                                            fontFamily = fontFamily,
                                            fontSizeSp = settings.novelFontSizeSp,
                                            lineHeightMultiplier = settings.novelLineHeightMultiplier,
                                            onZoomImage = { zoomedIllustration = it },
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = workTitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = textColor.copy(alpha = 0.5f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${pageIndex + 1} / ${pages.size}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = textColor.copy(alpha = 0.6f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Top HUD
            AnimatedVisibility(
                visible = showControls,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(workTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            rawContent?.volumeName.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!rawContent?.sectionTitles.isNullOrEmpty()) {
                        IconButton(onClick = { showTocSheet = true }) {
                            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, contentDescription = "卷内目录")
                        }
                    }
                    IconButton(onClick = { showTypographySheet = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "排版设置")
                    }
                }
            }

            // Bottom HUD
            AnimatedVisibility(
                visible = showControls && rawContent != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    if (settings.novelPageMode != NovelPageMode.SCROLL && pages.size > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${currentPageIdx + 1}", style = MaterialTheme.typography.labelMedium)
                            Slider(
                                value = currentPageIdx.toFloat(),
                                onValueChange = { v ->
                                    val target = v.toInt().coerceIn(0, pages.lastIndex)
                                    currentPageIdx = target
                                    scope.launch { pagerState.scrollToPage(target) }
                                },
                                valueRange = 0f..pages.lastIndex.toFloat(),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp),
                            )
                            Text("${pages.size}", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = viewModel::goPrevVolume, enabled = rawContent?.prevVolumeId != null) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                            Text("上一卷")
                        }
                        TextButton(onClick = { showTypographySheet = true }) {
                            Text("排版 / 主题")
                        }
                        TextButton(onClick = viewModel::goNextVolume, enabled = rawContent?.nextVolumeId != null) {
                            Text("下一卷")
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                        }
                    }
                }
            }
        }
    }

    if (showTocSheet && rawContent != null) {
        ModalBottomSheet(onDismissRequest = { showTocSheet = false }) {
            Text(
                text = "卷内小节目录",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxWidth().height(360.dp)) {
                items(rawContent.sectionTitles) { (secTitle, blockIdx) ->
                    ListItem(
                        headlineContent = { Text(ChineseConverter.toSimplified(secTitle, settings.novelConvertT2S)) },
                        modifier = Modifier.clickable {
                            showTocSheet = false
                            val targetBlock = displayedBlocks.getOrNull(blockIdx)
                            val offset = when (targetBlock) {
                                is NovelBlock.Paragraph -> targetBlock.charOffset
                                is NovelBlock.Illustration -> targetBlock.charOffset
                                else -> displayedBlocks.drop(blockIdx)
                                    .firstNotNullOfOrNull { (it as? NovelBlock.Paragraph)?.charOffset } ?: 0
                            }
                            viewModel.onCharOffsetChanged(offset, blockIdx)
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    if (showTypographySheet) {
        ModalBottomSheet(onDismissRequest = { showTypographySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("轻小说排版设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                // Theme presets
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(NovelThemePreset.entries) { preset ->
                        val selected = settings.novelTheme == preset
                        Surface(
                            onClick = { viewModel.updateNovelSettings(theme = preset) },
                            shape = CircleShape,
                            color = Color(preset.backgroundHex),
                            border = BorderStroke(
                                width = if (selected) 2.5.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.4f),
                            ),
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("Aa", color = Color(preset.textHex), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }

                // Page mode
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NovelPageMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.novelPageMode == mode,
                            onClick = { viewModel.updateNovelSettings(pageMode = mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }

                // Font size
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("字号 ${settings.novelFontSizeSp.toInt()}sp", modifier = Modifier.width(84.dp))
                    Slider(
                        value = settings.novelFontSizeSp,
                        onValueChange = { viewModel.updateNovelSettings(fontSizeSp = it) },
                        valueRange = 13f..30f,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Line height
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("行距 ${String.format("%.2f", settings.novelLineHeightMultiplier)}", modifier = Modifier.width(84.dp))
                    Slider(
                        value = settings.novelLineHeightMultiplier,
                        onValueChange = { viewModel.updateNovelSettings(lineHeight = it) },
                        valueRange = 1.25f..2.3f,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Horizontal margin
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("边距 ${settings.novelHorizontalPaddingDp.toInt()}dp", modifier = Modifier.width(84.dp))
                    Slider(
                        value = settings.novelHorizontalPaddingDp,
                        onValueChange = { viewModel.updateNovelSettings(horizontalPaddingDp = it) },
                        valueRange = 8f..36f,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Font & T2S
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !settings.novelUseSerifFont && settings.novelCustomFontPath.isBlank(),
                        onClick = { viewModel.updateNovelSettings(useSerifFont = false, customFontPath = "") },
                        label = { Text("默认黑体") },
                    )
                    FilterChip(
                        selected = settings.novelUseSerifFont && settings.novelCustomFontPath.isBlank(),
                        onClick = { viewModel.updateNovelSettings(useSerifFont = true, customFontPath = "") },
                        label = { Text("典雅宋体") },
                    )
                    OutlinedButton(onClick = { fontPicker.launch(arrayOf("font/*", "application/octet-stream", "*/*")) }) {
                        Icon(Icons.Rounded.FontDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("导入 TTF")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("正文实时繁转简")
                    Switch(
                        checked = settings.novelConvertT2S,
                        onCheckedChange = { viewModel.updateNovelSettings(convertT2S = it) },
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (zoomedIllustration != null) {
        ZoomableIllustrationDialog(
            model = zoomedIllustration!!,
            onDismiss = { zoomedIllustration = null },
        )
    }
}

@Composable
private fun NovelBlockView(
    block: NovelBlock,
    textColor: Color,
    fontFamily: FontFamily,
    fontSizeSp: Float,
    lineHeightMultiplier: Float,
    onZoomImage: (Any) -> Unit,
) {
    when (block) {
        is NovelBlock.Heading -> {
            Text(
                text = block.title,
                color = textColor,
                fontFamily = fontFamily,
                fontSize = (fontSizeSp + 3f).sp,
                lineHeight = ((fontSizeSp + 3f) * 1.4f).sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
            )
        }
        is NovelBlock.Paragraph -> {
            Text(
                text = block.text,
                color = textColor,
                fontFamily = fontFamily,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * lineHeightMultiplier).sp,
            )
        }
        is NovelBlock.Illustration -> {
            val model: Any = remember(block.localPath, block.imageUrl) {
                block.localPath?.let { File(it) } ?: block.imageUrl
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AsyncImage(
                    model = model,
                    contentDescription = block.caption.ifBlank { "轻小说插图" },
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onZoomImage(model) },
                )
                if (block.caption.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${block.caption}（点击放大插图）",
                        color = textColor.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomableIllustrationDialog(
    model: Any,
    onDismiss: () -> Unit,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val next = (scale * zoom).coerceIn(1f, 5f)
                        scale = next
                        offset = if (next > 1f) Offset(offset.x + pan.x, offset.y + pan.y) else Offset.Zero
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.2f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                },
        ) {
            AsyncImage(
                model = model,
                contentDescription = "插图全屏预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
            }
        }
    }
}
