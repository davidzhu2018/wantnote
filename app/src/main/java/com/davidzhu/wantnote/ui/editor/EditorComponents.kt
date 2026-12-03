package com.davidzhu.wantnote.ui.editor
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.outlined.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.StrikethroughS
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Videocam
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantCheckbox
import com.davidzhu.wantnote.ui.components.WantDropdownMenu
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.WantFilterChip
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantTextField
import com.davidzhu.wantnote.ui.components.WantScaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import com.davidzhu.wantnote.ui.components.WantSurface
import top.yukonga.miuix.kmp.basic.Text
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.BlockFontSize
import com.davidzhu.wantnote.data.BlockType
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.EditorMode
import com.davidzhu.wantnote.data.Markup
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteBlock
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteLinkCodec
import com.davidzhu.wantnote.data.NoteMention
import com.davidzhu.wantnote.data.NoteMentionParser
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.transfer.MarkdownBlock
import com.davidzhu.wantnote.transfer.MarkdownCodec
import com.davidzhu.wantnote.ui.LocalAi
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.components.MarkdownPreview
import com.davidzhu.wantnote.ui.components.MarkdownVisual
import com.davidzhu.wantnote.ui.components.NoteImage
import com.davidzhu.wantnote.ui.components.TagChip
import com.davidzhu.wantnote.ui.components.TagColorPicker
import com.davidzhu.wantnote.ui.theme.LocalEditorFontFamily
import com.davidzhu.wantnote.ui.theme.LocalFontScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import com.davidzhu.wantnote.ui.components.BoxPickerDialog
import com.davidzhu.wantnote.ui.components.LocationPickerDialog
import com.davidzhu.wantnote.ui.components.TagAddDialog
import com.davidzhu.wantnote.data.NoteBoxActions

internal fun guessedMime(path: String): String {
    val ext = path.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        "mkv" -> "video/x-matroska"
        "pdf" -> "application/pdf"
        "txt" -> "text/plain"
        else -> "*/*"
    }
}

internal fun orderedNumber(blocks: List<NoteBlock>, index: Int): Int {
    val current = blocks.getOrNull(index) ?: return 0
    if (current.blockType != BlockType.ORDERED) return 0
    var count = 1
    var cursor = index - 1
    while (cursor >= 0) {
        val other = blocks[cursor]
        if (other.indent < current.indent) break
        if (other.indent == current.indent) {
            if (other.blockType != BlockType.ORDERED) break
            count++
        }
        cursor--
    }
    return count
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OutlineBlockRow(
    block: NoteBlock,
    number: Int,
    value: TextFieldValue,
    focusRequester: FocusRequester,
    shouldRequestFocus: Boolean,
    focusRequestToken: Int,
    onFocusConsumed: (String) -> Unit,
    showPlaceholder: Boolean,
    linkTitles: Map<String, String>,
    onFocus: () -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    onBackspaceEmpty: () -> Unit,
    onOpenVideo: (String) -> Unit,
    multiSelectMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onLongPressBlock: () -> Unit = {},
) {
    LaunchedEffect(shouldRequestFocus, focusRequestToken) {
        if (shouldRequestFocus) {
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
            onFocusConsumed(block.id)
        }
    }
    val scale = LocalFontScale.current
    val fontFamily = LocalEditorFontFamily.current
    // 标题块按级别放大加粗；其他块用块级字号设置。
    val isHeading = block.blockType == BlockType.HEADING && block.headingLevel in 1..6
    val headingSp = when (block.headingLevel.coerceIn(1, 6)) {
        1 -> 26
        2 -> 22
        3 -> 19
        4 -> 17
        5 -> 15
        else -> 14
    }
    val baseSp = if (isHeading) headingSp else block.blockFontSize.sp
    val fontSize = (baseSp * scale).sp
    // Render inline Markdown (note links, emphasis, code, links) instead of
    // the raw source, while the stored text stays exactly as typed. The
    // transformation also fixes up caret mapping, so editing inside a
    // collapsed `[[note:id]]` marker behaves correctly.
    val linkColor = MaterialTheme.colorScheme.primary
    val highlightBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
    val inlineTransformation = remember(linkTitles, linkColor, highlightBg) {
        MarkdownVisual.transformation(
            highlightColor = highlightBg,
            linkTitles = linkTitles,
            linkColor = linkColor,
        )
    }
    val selectBg = if (multiSelectMode && selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
    } else {
        Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(selectBg)
            .combinedClickable(
                onClick = { if (multiSelectMode) onToggleSelect() },
                onLongClick = { onLongPressBlock() },
            )
            .padding(start = (block.indent * 20).dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (multiSelectMode) {
            WantCheckbox(
                checked = selected,
                onCheckedChange = { onToggleSelect() },
                modifier = Modifier.padding(top = 4.dp, end = 4.dp),
            )
        }
        when (block.blockType) {
            BlockType.TASK -> {
                WantCheckbox(
                    checked = block.checked,
                    onCheckedChange = onCheckedChange,
                    modifier = Modifier.size(32.dp),
                )
            }
            BlockType.UNORDERED -> {
                Text(
                    "•",
                    modifier = Modifier.padding(top = 8.dp, end = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            BlockType.ORDERED -> {
                Text(
                    "$number.",
                    modifier = Modifier
                        .widthIn(min = 24.dp)
                        .padding(top = 8.dp, end = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            BlockType.QUOTE -> {
                Box(
                    modifier = Modifier
                        .padding(top = 8.dp, end = 10.dp)
                        .width(3.dp)
                        .height(22.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                )
            }
            else -> Unit
        }

        when (block.blockType) {
            BlockType.DIVIDER -> {
                HorizontalDivider(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            BlockType.IMAGE -> {
                LocalImageBlock(path = block.mediaPath, modifier = Modifier.fillMaxWidth())
            }
            BlockType.VIDEO -> {
                LocalVideoBlock(path = block.mediaPath, onOpen = { onOpenVideo(block.mediaPath) })
            }
            BlockType.FILE -> {
                LocalFileBlock(path = block.mediaPath, label = block.text, onOpen = { onOpenVideo(block.mediaPath) })
            }
            BlockType.TABLE -> {
                // 表格块的编辑面是原始竖线行（多行），所见即所得模式下
                // 直接改单元格内容；渲染交给源码模式的预览面板。
                WantSurface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onBackground,
                            fontFamily = FontFamily.Monospace,
                            fontSize = (12 * scale).sp,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                            .focusRequester(focusRequester)
                            .onFocusChanged { if (it.isFocused) onFocus() },
                    )
                }
            }
            else -> {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onBackground,
                        fontFamily = fontFamily,
                        fontSize = fontSize,
                        lineHeight = (baseSp * scale * 1.5f).sp,
                        fontWeight = if (isHeading) FontWeight.SemiBold else null,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                    visualTransformation = inlineTransformation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .focusRequester(focusRequester)
                        .onFocusChanged { if (it.isFocused) onFocus() }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                event.key == Key.Backspace &&
                                value.text.isEmpty()
                            ) {
                                onBackspaceEmpty()
                                true
                            } else {
                                false
                            }
                        },
                    decorationBox = { inner ->
                        Box {
                            if (value.text.isEmpty()) {
                                Text(
                                    if (showPlaceholder) "写点什么…不必先起标题" else "",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = fontSize,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun LocalImageBlock(path: String, modifier: Modifier = Modifier) {
    // 0.10.0：本地附件与远程 http(s) 图片统一由 NoteImage 真实渲染。
    NoteImage(
        path = path,
        modifier = modifier.padding(vertical = 6.dp),
        fallbackLabel = "图片无法显示",
    )
}

@Composable
internal fun LocalVideoBlock(path: String, onOpen: () -> Unit) {
    val media = LocalMedia.current
    val file = media.fileFor(path)
    WantSurface(
        onClick = onOpen,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.Videocam, contentDescription = null)
            Column {
                Text(if (file.exists()) file.name else "本地视频", style = MaterialTheme.typography.titleSmall)
                Text("点击用系统播放器打开", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun OutlineToolbar(
    fontLabel: String,
    sourceMode: Boolean,
    currentHeadingLevel: Int,
    onAt: () -> Unit,
    onLocation: () -> Unit,
    onQuote: () -> Unit,
    onAddTask: () -> Unit,
    onOrdered: () -> Unit,
    onUnordered: () -> Unit,
    onSelectHeading: (Int) -> Unit,
    onTable: () -> Unit,
    onDivider: () -> Unit,
    onFontSize: () -> Unit,
    onBold: () -> Unit,
    onItalic: () -> Unit,
    onStrike: () -> Unit,
    onHighlight: () -> Unit,
    onIndent: () -> Unit,
    onOutdent: () -> Unit,
    onImage: () -> Unit,
    onOcr: () -> Unit = {},
    onAiImage: () -> Unit = {},
    onLivePhoto: () -> Unit = onImage,
    onVideo: () -> Unit,
    onFile: () -> Unit,
    multiSelectMode: Boolean = false,
    onToggleMultiSelect: () -> Unit = {},
    gamePadOpen: Boolean = false,
    onToggleGamePad: () -> Unit = {},
) {
    var showHeadingMenu by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val toolOrder by EditorToolbarOrderStore.observe(ctx).collectAsStateWithLifecycle()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        toolOrder.forEach { toolId ->
            if (sourceMode && !toolId.sourceModeSupported) return@forEach
            when (toolId) {
                EditorToolId.GAMEPAD -> ToolButton(if (gamePadOpen) "收起手柄" else "GamePad", Icons.Outlined.SportsEsports, onToggleGamePad)
                EditorToolId.AT -> ToolButton("@", Icons.Outlined.AlternateEmail, onAt)
                EditorToolId.LOCATION -> ToolButton("位置", Icons.Outlined.LocationOn, onLocation)
                EditorToolId.HEADING -> Box {
                    ToolButton(
                        label = if (!sourceMode && currentHeadingLevel in 1..6) "H$currentHeadingLevel" else "标题",
                        icon = Icons.Outlined.Title,
                        onClick = { showHeadingMenu = true },
                    )
                    WantDropdownMenu(
                        expanded = showHeadingMenu,
                        onDismissRequest = { showHeadingMenu = false },
                    ) {
                        val levels = listOf(
                            0 to "正文",
                            1 to "一级标题 (H1)",
                            2 to "二级标题 (H2)",
                            3 to "三级标题 (H3)",
                            4 to "四级标题 (H4)",
                            5 to "五级标题 (H5)",
                            6 to "六级标题 (H6)",
                        )
                        levels.forEach { (lvl, label) ->
                            WantDropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (!sourceMode && currentHeadingLevel == lvl) "✓ $label" else label,
                                        fontWeight = if (lvl in 1..6) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                },
                                onClick = {
                                    showHeadingMenu = false
                                    onSelectHeading(lvl)
                                },
                            )
                        }
                    }
                }
                EditorToolId.QUOTE -> WantTextButton(onClick = onQuote, modifier = Modifier.padding(horizontal = 0.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = ">",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text("引用", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                EditorToolId.TABLE -> ToolButton("表格", Icons.Outlined.TableChart, onTable)
                EditorToolId.TASK -> ToolButton("任务", Icons.Outlined.CheckBox, onAddTask)
                EditorToolId.ORDERED -> ToolButton("有序", Icons.Outlined.FormatListNumbered, onOrdered)
                EditorToolId.UNORDERED -> ToolButton("无序", Icons.AutoMirrored.Outlined.FormatListBulleted, onUnordered)
                EditorToolId.DIVIDER -> ToolButton("分割线", Icons.Outlined.HorizontalRule, onDivider)
                EditorToolId.FONT_SIZE -> ToolButton("字号$fontLabel", Icons.Outlined.FormatSize, onFontSize)
                EditorToolId.INDENT -> ToolButton("缩进", Icons.AutoMirrored.Outlined.FormatIndentIncrease, onIndent)
                EditorToolId.OUTDENT -> ToolButton("反缩进", Icons.AutoMirrored.Outlined.FormatIndentDecrease, onOutdent)
                EditorToolId.BOLD -> ToolButton("粗", Icons.Outlined.FormatBold, onBold)
                EditorToolId.ITALIC -> ToolButton("斜", Icons.Outlined.FormatItalic, onItalic)
                EditorToolId.STRIKE -> ToolButton("删除线", Icons.Outlined.StrikethroughS, onStrike)
                EditorToolId.HIGHLIGHT -> ToolButton("高亮", Icons.Outlined.Highlight, onHighlight)
                EditorToolId.IMAGE -> ToolButton("图片", Icons.Outlined.Image, onImage)
                EditorToolId.OCR -> ToolButton("OCR", Icons.Outlined.DocumentScanner, onOcr)
                EditorToolId.AI_IMAGE -> ToolButton("AI生图", Icons.Outlined.AutoAwesome, onAiImage)
                EditorToolId.LIVE_PHOTO -> ToolButton("实况", Icons.Outlined.MotionPhotosOn, onLivePhoto)
                EditorToolId.VIDEO -> ToolButton("视频", Icons.Outlined.Videocam, onVideo)
                EditorToolId.FILE -> ToolButton("文件", Icons.Outlined.AttachFile, onFile)
                EditorToolId.MULTI_SELECT -> ToolButton(if (multiSelectMode) "完成多选" else "多选", Icons.Outlined.SelectAll, onToggleMultiSelect)
            }
        }
    }
}

@Composable
internal fun ToolButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    WantTextButton(onClick = onClick, modifier = Modifier.padding(horizontal = 0.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorTagBar(
    tags: List<Tag>,
    onPick: () -> Unit,
    onRemove: (Tag) -> Unit,
) {
    Column(modifier = Modifier.padding(bottom = 8.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            tags.forEach { tag ->
                TagChip(tag = tag, onRemove = { onRemove(tag) })
            }
            WantTextButton(onClick = onPick) {
                Text("选择标签")
            }
        }
    }
}

/** 0.10.0：编辑器里的卡片盒行——显示当前归属，点按打开选择对话框。 */
@Composable
internal fun EditorBoxBar(
    boxName: String?,
    onPick: () -> Unit,
) {
    WantTextButton(onClick = onPick, modifier = Modifier.padding(bottom = 4.dp)) {
        Icon(
            Icons.Outlined.Folder,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = if (boxName.isNullOrBlank()) "卡片盒：未分配（保存时自动分配）" else "卡片盒：$boxName",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
internal fun LocalFileBlock(path: String, label: String, onOpen: () -> Unit) {
    val media = LocalMedia.current
    val file = media.fileFor(path)
    WantSurface(
        onClick = onOpen,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.AttachFile, contentDescription = null)
            Column {
                Text(label.ifBlank { if (file.exists()) file.name else "本地文件" }, style = MaterialTheme.typography.titleSmall)
                Text("点击用系统应用打开", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A live `@` mention tied to the block that contains it. */
internal data class EditorMention(
    val blockId: String,
    val mention: NoteMention,
)

/** 源码模式没有块；@ 提及用这个虚拟锚点标记「来自整篇文本」。 */
internal const val SOURCE_MENTION_ANCHOR = "__source__"

/** 400ms 防抖保存的快照：模式 + 标题 + 当前模式的正文 Markdown。 */
internal data class EditorSnapshot(
    val mode: EditorMode,
    val title: String,
    val content: String,
)

/**
 * 源码模式的主编辑面：上半屏整篇 Markdown 文本（等宽字体），下半屏
 * MarkdownPreview 实时预览。任务勾选、双链解析与附件打开在预览里可用。
 */
@Composable
internal fun SourceEditorPane(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    editorFont: FontFamily,
    linkTitles: Map<String, String>,
    onOpenAttachment: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale = LocalFontScale.current
    Column(modifier = modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = MaterialTheme.colorScheme.onBackground,
                fontFamily = FontFamily.Monospace,
                fontSize = (14 * scale).sp,
                lineHeight = (20 * scale).sp,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = MaterialTheme.colorScheme.outline,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "预览",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        MarkdownPreview(
            content = value.text,
            linkTitles = linkTitles,
            onOpenAttachment = onOpenAttachment,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}

/** Title text with the first [query] match highlighted, if any. */
internal fun highlightedTitle(title: String, query: String, highlightColor: Color): AnnotatedString {
    if (query.isEmpty()) return AnnotatedString(title)
    val index = title.indexOf(query, ignoreCase = true)
    if (index < 0) return AnnotatedString(title)
    return buildAnnotatedString {
        append(title)
        addStyle(SpanStyle(background = highlightColor), index, index + query.length)
    }
}

/**
 * Live search panel for a typed `@`: docked just above the editor toolbar,
 * listing matching notes with the query highlighted in each title. Picking
 * one replaces the `@query` text with a stable-ID link marker at the caret.
 */
@Composable
internal fun MentionListPopup(
    query: String,
    candidates: List<Note>,
    highlightColor: Color,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WantSurface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 232.dp),
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp),
        tonalElevation = 3.dp,
        shadowElevation = 10.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (query.isEmpty()) "@" else "@$query",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                WantTextButton(onClick = onDismiss) { Text("关闭") }
            }
            if (candidates.isEmpty()) {
                Text(
                    text = if (query.isEmpty()) "还没有其他笔记可以链接" else "没有匹配「$query」的笔记",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed(candidates) { _, note ->
                        NoteCandidateRow(
                            note = note,
                            query = query,
                            highlightColor = highlightColor,
                            onClick = { onPick(note.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun NoteCandidateRow(
    note: Note,
    query: String,
    highlightColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = highlightedTitle(SearchText.displayTitle(note), query, highlightColor),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = Dates.formatTime(note.updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Toolbar 「@」 picker: recent notes first (updatedAt DESC), searchable by
 * title or body. Choosing a note inserts its stable-ID link marker at the
 * CURRENT caret of the CURRENT block.
 */
@Composable
internal fun NoteLinkPickerDialog(
    notes: List<Note>,
    currentNoteId: String,
    highlightColor: Color,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val trimmed = query.trim()
    val candidates = remember(notes, trimmed, currentNoteId) {
        val pool = notes.filter { it.id != currentNoteId }
        if (trimmed.isEmpty()) {
            pool
        } else {
            pool.filter { it.title.contains(trimmed, ignoreCase = true) || it.body.contains(trimmed, ignoreCase = true) }
        }
    }
    WantAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("@ 链接到笔记") },
        text = {
            Column {
                WantTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索笔记",
                    placeholder = "留空显示最近笔记",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (candidates.isEmpty()) {
                    Text(
                        text = if (trimmed.isEmpty()) "还没有其他笔记可以链接" else "没有匹配「$trimmed」的笔记",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(candidates) { _, note ->
                            NoteCandidateRow(
                                note = note,
                                query = trimmed,
                                highlightColor = highlightColor,
                                onClick = { onPick(note.id) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            WantTextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
