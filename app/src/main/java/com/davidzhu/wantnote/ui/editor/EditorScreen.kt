package com.davidzhu.wantnote.ui.editor

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Image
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
import com.davidzhu.wantnote.ui.components.BoxPatternBackground
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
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
import androidx.compose.ui.platform.LocalClipboardManager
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
import com.davidzhu.wantnote.data.BoxCreateResult

private val editorCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

@Composable
fun EditorScreen(
    noteId: String,
    initialMode: EditorMode = EditorMode.WYSIWYG,
    onBack: (deletedBlank: Boolean) -> Unit,
) {
    val repository = LocalNotes.current
    val settingsRepo = LocalSettings.current
    val media = LocalMedia.current
    val imageHost = com.davidzhu.wantnote.ui.LocalImageHost.current
    suspend fun maybeUploadToImageHost(localRel: String): String {
        val hostCfg = imageHost.currentConfig()
        if (hostCfg.noteAttachmentTarget != com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST) {
            return localRel
        }
        val file = media.safeFileFor(localRel) ?: return localRel
        val res = imageHost.uploadFile(file)
        return res.fold(
            onSuccess = { url ->
                runCatching { file.delete() }
                url
            },
            onFailure = {
                localRel
            },
        )
    }
    val ai = LocalAi.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val allTags by repository.observeAllTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val editorFont = LocalEditorFontFamily.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    var ready by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var blocks by remember { mutableStateOf(listOf<NoteBlock>()) }
    // 0.11.0 N16-N17：编辑默认所见即所得；源码模式收进右上角「高级」按钮，不再作为默认或主切换。
    var mode by remember(noteId, initialMode) { mutableStateOf(initialMode) }
    var showAdvancedMenu by remember { mutableStateOf(false) }
    var sourceText by remember { mutableStateOf(TextFieldValue("")) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedBlockIds by remember { mutableStateOf(setOf<String>()) }
    var blockMenuOpen by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current


    var pendingFocusId by remember { mutableStateOf<String?>(null) }
    var focusRequestToken by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    fun requestFocusForBlock(id: String) {
        focusedId = id
        pendingFocusId = id
        focusRequestToken += 1
    }
    var noteTags by remember { mutableStateOf(listOf<Tag>()) }
    var showTagPicker by remember { mutableStateOf(false) }
    // 0.10.0 卡片盒：本会话选择的卡片盒 ID（"" = 未分配）。手动选择后立即
    // 落库；未手动选择时点「保存」由 AI 自动分配到一个已存在的卡片盒。
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val noteRow by repository.observeById(noteId).collectAsStateWithLifecycle(initialValue = null)
    var showBoxPicker by remember { mutableStateOf(false) }
    var showLocationPicker by remember { mutableStateOf(false) }
    var showOverwriteDialog by remember { mutableStateOf(false) }
    var generating by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val fields = remember { mutableStateMapOf<String, TextFieldValue>() }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }

    // Note library for the @ picker, live mention search and link-title
    // resolution. Ordered by updatedAt DESC, so "recent notes" is free.
    val allNotes by repository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val linkTitles = remember(allNotes) { allNotes.associate { it.id to SearchText.displayTitle(it) } }
    var showLinkPicker by remember { mutableStateOf(false) }
    // Active `@` mention: which block + where the query starts/ends.
    var mention by remember { mutableStateOf<EditorMention?>(null) }

    val titleState = rememberUpdatedState(title)
    val blocksState = rememberUpdatedState(blocks)
    val sourceState = rememberUpdatedState(sourceText)
    val modeState = rememberUpdatedState(mode)

    fun requesterOf(id: String): FocusRequester = requesters.getOrPut(id) { FocusRequester() }

    fun fieldOf(block: NoteBlock): TextFieldValue {
        return fields.getOrPut(block.id) { TextFieldValue(block.text, TextRange(block.text.length)) }
    }

    fun updateBlocks(next: List<NoteBlock>) {
        blocks = next.mapIndexed { index, block -> block.copy(sortOrder = index, noteId = noteId) }
    }

    /** 块列表 → 内容 Markdown（不含标题 H1；表格/代码围栏原样还原）。 */
    fun blocksToMarkdown(blockList: List<NoteBlock>): String {
        return MarkdownCodec.render(
            title = "",
            blocks = blockList.map { block ->
                MarkdownBlock(
                    type = block.blockType,
                    text = block.text,
                    indent = block.indent,
                    checked = block.checked,
                    mediaPath = block.mediaPath,
                    headingLevel = block.headingLevel,
                )
            },
        ).trimEnd('\n')
    }

    /** 当前编辑面上的正文 Markdown（两种模式共用，保存/防抖都走这里）。 */
    fun currentContentMarkdown(): String {
        return if (modeState.value == EditorMode.SOURCE) {
            sourceState.value.text.replace("\r\n", "\n")
        } else {
            blocksToMarkdown(blocksState.value)
        }
    }

    fun focusedIndex(): Int {
        val id = focusedId
        val index = blocks.indexOfFirst { it.id == id }
        return if (index >= 0) index else blocks.lastIndex.coerceAtLeast(0)
    }

    /** 重建 WYSIWYG 的字段缓存（模式切换 / 初次载入用）。 */
    fun syncFieldsFromBlocks() {
        fields.clear()
        blocks.forEach { block ->
            fields[block.id] = TextFieldValue(block.text, TextRange(block.text.length))
        }
    }

    /**
     * 切换编辑模式：两种表示互转都走「内容 Markdown」，所以切换零损耗，
     * 也不会产生额外保存。仅在当前会话切换（下次进入编辑仍默认所见即所得）。
     */
    fun switchMode(target: EditorMode) {
        if (target == mode) return
        if (target == EditorMode.SOURCE) {
            val content = blocksToMarkdown(blocks)
            sourceText = TextFieldValue(content, TextRange(content.length))
        } else {
            val content = sourceText.text
            scope.launch {
                blocks = repository.deriveBlocks(noteId, content).ifEmpty {
                    listOf(
                        NoteBlock.paragraph(
                            id = UUID.randomUUID().toString(),
                            noteId = noteId,
                            text = "",
                            sortOrder = 0,
                        ),
                    )
                }
                syncFieldsFromBlocks()
                focusedId = blocks.firstOrNull { !it.isAttachment && it.blockType != BlockType.DIVIDER }?.id
                    ?: blocks.firstOrNull()?.id
            }
        }
        mention = null
        mode = target
    }

    fun insertAfter(index: Int, block: NoteBlock, focus: Boolean = true) {
        val next = blocks.toMutableList()
        val at = (index + 1).coerceIn(0, next.size)
        next.add(at, block)
        updateBlocks(next)
        fields[block.id] = TextFieldValue(block.text, TextRange(block.text.length))
        if (focus) requestFocusForBlock(block.id)
    }

    fun newBlock(
        type: BlockType,
        indent: Int = 0,
        text: String = "",
        mediaPath: String = "",
        fontSize: BlockFontSize = BlockFontSize.NORMAL,
        headingLevel: Int = 0,
    ): NoteBlock {
        return NoteBlock(
            id = UUID.randomUUID().toString(),
            noteId = noteId,
            type = type.name,
            text = text,
            indent = indent.coerceIn(0, 8),
            checked = false,
            fontSize = fontSize.name,
            mediaPath = mediaPath,
            sortOrder = 0,
            headingLevel = when {
                headingLevel in 1..6 -> headingLevel
                type == BlockType.HEADING -> 1
                else -> 0
            },
        )
    }

    fun addTypedBlock(type: BlockType) {
        if (type == BlockType.TABLE) {
            val index = focusedIndex()
            val current = blocks.getOrNull(index)
            val table = newBlock(
                BlockType.TABLE,
                indent = current?.indent ?: 0,
                text = MarkdownCodec.tableTemplate(indent = current?.indent ?: 0),
            )
            if (blocks.isEmpty()) {
                updateBlocks(listOf(table))
            } else {
                insertAfter(index, table)
            }
            fields[table.id] = TextFieldValue(table.text, TextRange(table.text.length))
            focusedId = table.id
            return
        }
        if (blocks.isEmpty()) {
            val starter = newBlock(type)
            updateBlocks(listOf(starter))
            fields[starter.id] = TextFieldValue("")
            focusedId = starter.id
            return
        }
        val index = focusedIndex()
        val current = blocks[index]
        val convertible = current.blockType == BlockType.PARAGRAPH && current.text.isBlank() && current.mediaPath.isBlank()
        if (convertible && type != BlockType.DIVIDER && type != BlockType.IMAGE && type != BlockType.VIDEO && type != BlockType.FILE) {
            updateBlocks(
                blocks.mapIndexed { i, block ->
                    if (i == index) block.copy(type = type.name) else block
                },
            )
            focusedId = current.id
        } else {
            insertAfter(index, newBlock(type, indent = current.indent, fontSize = current.blockFontSize))
        }
    }

    /** 0.16.5：多级标题设置（0=正文，1..6=H1..H6），同时支持所见即所得与源码模式。 */
    fun setHeadingLevel(level: Int) {
        val target = level.coerceIn(0, 6)
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val text = value.text
            val caret = value.selection.min.coerceIn(0, text.length)
            val lineStart = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
            val lineEnd = text.indexOf('\n', caret).let { if (it < 0) text.length else it }
            val currentLine = text.substring(lineStart, lineEnd)
            val stripped = currentLine.replace(Regex("""^ {0,3}#{1,6}[ \t]+"""), "")
            val prefix = if (target == 0) "" else "#".repeat(target) + " "
            val replacedLine = prefix + stripped
            val next = text.substring(0, lineStart) + replacedLine + text.substring(lineEnd)
            val newCaret = (lineStart + replacedLine.length).coerceIn(0, next.length)
            sourceText = TextFieldValue(next, TextRange(newCaret))
            return
        }
        if (blocks.isEmpty()) {
            val created = if (target == 0) {
                newBlock(BlockType.PARAGRAPH)
            } else {
                newBlock(BlockType.HEADING, headingLevel = target)
            }
            updateBlocks(listOf(created))
            fields[created.id] = TextFieldValue("")
            focusedId = created.id
            return
        }
        val index = focusedIndex()
        val current = blocks[index]
        updateBlocks(
            blocks.mapIndexed { i, block ->
                if (i == index) {
                    if (target == 0) {
                        block.copy(type = BlockType.PARAGRAPH.name, headingLevel = 0)
                    } else {
                        block.copy(type = BlockType.HEADING.name, headingLevel = target)
                    }
                } else {
                    block
                }
            },
        )
        fields[current.id] = TextFieldValue(fields[current.id]?.text.orEmpty(), fields[current.id]?.selection ?: TextRange.Zero)
        focusedId = current.id
    }

    /** 0.16.5：引用工具（对应 Markdown `> ` 语法），同时支持所见即所得与源码模式。 */
    fun insertQuote() {
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val text = value.text
            val caret = value.selection.min.coerceIn(0, text.length)
            val lineStart = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
            val lineEnd = text.indexOf('\n', caret).let { if (it < 0) text.length else it }
            val currentLine = text.substring(lineStart, lineEnd)
            val replacedLine = if (currentLine.trimStart().startsWith(">")) {
                currentLine.replaceFirst(Regex("""^([ \t]*)>[ \t]?"""), "$1")
            } else {
                "> $currentLine"
            }
            val next = text.substring(0, lineStart) + replacedLine + text.substring(lineEnd)
            val newCaret = (lineStart + replacedLine.length).coerceIn(0, next.length)
            sourceText = TextFieldValue(next, TextRange(newCaret))
            return
        }
        val index = focusedIndex()
        val current = blocks.getOrNull(index)
        if (current != null && current.blockType == BlockType.QUOTE) {
            updateBlocks(
                blocks.mapIndexed { i, block ->
                    if (i == index) block.copy(type = BlockType.PARAGRAPH.name) else block
                },
            )
            focusedId = current.id
        } else {
            addTypedBlock(BlockType.QUOTE)
        }
    }

    /**
     * 行内标记包裹（粗体/斜体/删除线/高亮）。源码模式直接在整篇文本上
     * 操作；所见即所得模式作用于聚焦块的文本。
     */
    fun wrapFocused(marker: String) {
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val (next, lo, hi) = Markup.wrap(value.text, value.selection.min, value.selection.max, marker)
            sourceText = TextFieldValue(next, TextRange(lo, hi))
            return
        }
        val id = focusedId ?: blocks.getOrNull(focusedIndex())?.id ?: return
        val block = blocks.firstOrNull { it.id == id } ?: return
        if (block.blockType == BlockType.DIVIDER || block.isAttachment || block.blockType == BlockType.TABLE) return
        val value = fieldOf(block)
        val (next, lo, hi) = Markup.wrap(value.text, value.selection.min, value.selection.max, marker)
        fields[id] = TextFieldValue(next, TextRange(lo, hi))
        updateBlocks(blocks.map { if (it.id == id) it.copy(text = next) else it })
        requestFocusForBlock(id)
    }

    /**
     * Toolbar 「@」 picker: insert the chosen note's stable-ID marker at the
     * CURRENT caret of the current editing surface (source text or focused
     * block). Media/divider blocks have no caret, so the marker lands in a
     * fresh paragraph right after them; on an empty note it opens block one.
     */
    fun insertNoteLinkAtCaret(targetId: String) {
        val marker = NoteLinkCodec.marker(targetId)
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val lo = value.selection.min.coerceIn(0, value.text.length)
            val hi = value.selection.max.coerceIn(lo, value.text.length)
            val next = value.text.substring(0, lo) + marker + value.text.substring(hi)
            sourceText = TextFieldValue(next, TextRange(lo + marker.length))
            return
        }
        val index = focusedIndex()
        val current = blocks.getOrNull(index)
        if (current == null) {
            val created = newBlock(BlockType.PARAGRAPH, text = marker)
            updateBlocks(listOf(created))
            fields[created.id] = TextFieldValue(marker, TextRange(marker.length))
            focusedId = created.id
            return
        }
        if (current.isMedia || current.blockType == BlockType.DIVIDER || current.blockType == BlockType.TABLE) {
            insertAfter(
                index,
                newBlock(
                    BlockType.PARAGRAPH,
                    indent = current.indent,
                    text = marker,
                    fontSize = current.blockFontSize,
                ),
            )
            return
        }
        val value = fieldOf(current)
        val lo = value.selection.min.coerceIn(0, value.text.length)
        val hi = value.selection.max.coerceIn(lo, value.text.length)
        val next = value.text.substring(0, lo) + marker + value.text.substring(hi)
        fields[current.id] = TextFieldValue(next, TextRange(lo + marker.length))
        updateBlocks(blocks.map { if (it.id == current.id) it.copy(text = next) else it })
        focusedId = current.id
    }

    /**
     * Live mention: replace the typed `@query` (from [mention]) with the
     * chosen note's stable-ID marker, keeping the caret right after it.
     */
    fun applyMention(targetId: String) {
        val active = mention ?: return
        mention = null
        val marker = NoteLinkCodec.marker(targetId)
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val m = active.mention
            if (m.start < 0 || m.end > value.text.length || m.start >= m.end) return
            val next = value.text.substring(0, m.start) + marker + value.text.substring(m.end)
            sourceText = TextFieldValue(next, TextRange(m.start + marker.length))
            return
        }
        val block = blocks.firstOrNull { it.id == active.blockId } ?: return
        val value = fieldOf(block)
        val m = active.mention
        if (m.start < 0 || m.end > value.text.length || m.start >= m.end) return
        val next = value.text.substring(0, m.start) + marker + value.text.substring(m.end)
        fields[block.id] = TextFieldValue(next, TextRange(m.start + marker.length))
        updateBlocks(blocks.map { if (it.id == block.id) it.copy(text = next) else it })
        focusedId = block.id
    }

    /** 在当前编辑面（源码 / 聚焦块）的插入点写入一段文本。 */
    fun insertTextAtCaret(text: String) {
        if (modeState.value == EditorMode.SOURCE) {
            val value = sourceText
            val lo = value.selection.min.coerceIn(0, value.text.length)
            val hi = value.selection.max.coerceIn(lo, value.text.length)
            val next = value.text.substring(0, lo) + text + value.text.substring(hi)
            sourceText = TextFieldValue(next, TextRange(lo + text.length))
            return
        }
        val index = focusedIndex()
        val current = blocks.getOrNull(index)
        if (current == null || current.isMedia || current.blockType == BlockType.DIVIDER ||
            current.blockType == BlockType.TABLE
        ) {
            val created = newBlock(
                BlockType.PARAGRAPH,
                indent = current?.indent ?: 0,
                text = text,
                fontSize = current?.blockFontSize ?: BlockFontSize.NORMAL,
            )
            if (blocks.isEmpty()) {
                updateBlocks(listOf(created))
            } else {
                insertAfter(index, created, focus = false)
            }
            fields[created.id] = TextFieldValue(text, TextRange(text.length))
            focusedId = created.id
            return
        }
        val value = fieldOf(current)
        val lo = value.selection.min.coerceIn(0, value.text.length)
        val hi = value.selection.max.coerceIn(lo, value.text.length)
        val next = value.text.substring(0, lo) + text + value.text.substring(hi)
        fields[current.id] = TextFieldValue(next, TextRange(lo + text.length))
        updateBlocks(blocks.map { if (it.id == current.id) it.copy(text = next) else it })
        focusedId = current.id
    }

    fun cycleFontSize() {
        if (modeState.value == EditorMode.SOURCE) return
        if (blocks.isEmpty()) return
        val index = focusedIndex()
        val current = blocks[index].blockFontSize.next()
        updateBlocks(
            blocks.mapIndexed { i, block ->
                if (i == index) block.copy(fontSize = current.name) else block
            },
        )
    }

    fun changeIndent(delta: Int) {
        if (modeState.value == EditorMode.SOURCE) return
        if (blocks.isEmpty()) return
        val index = focusedIndex()
        updateBlocks(
            blocks.mapIndexed { i, block ->
                if (i == index) block.copy(indent = (block.indent + delta).coerceIn(0, 8)) else block
            },
        )
    }

    fun setChecked(id: String, checked: Boolean) {
        updateBlocks(blocks.map { if (it.id == id) it.copy(checked = checked) else it })
    }

    fun mergeOrDelete(id: String) {
        val index = blocks.indexOfFirst { it.id == id }
        if (index <= 0) {
            val only = blocks.getOrNull(0) ?: return
            if (only.blockType != BlockType.PARAGRAPH) {
                updateBlocks(listOf(only.copy(type = BlockType.PARAGRAPH.name, checked = false, mediaPath = "", text = "", headingLevel = 0)))
                fields[only.id] = TextFieldValue("")
            }
            return
        }
        val current = blocks[index]
        val previous = blocks[index - 1]
        if (previous.blockType != BlockType.DIVIDER && !previous.isMedia && previous.blockType != BlockType.TABLE) {
            val mergedText = previous.text + current.text
            val caret = previous.text.length
            updateBlocks(
                blocks.mapIndexedNotNull { i, block ->
                    when (i) {
                        index -> null
                        index - 1 -> block.copy(text = mergedText)
                        else -> block
                    }
                },
            )
            fields[previous.id] = TextFieldValue(mergedText, TextRange(caret))
            fields.remove(current.id)
            requestFocusForBlock(previous.id)
        } else {
            val textPrev = blocks.take(index).lastOrNull {
                !it.isMedia && it.blockType != BlockType.DIVIDER && it.blockType != BlockType.TABLE
            }
            updateBlocks(blocks.filterIndexed { i, _ -> i != index })
            fields.remove(current.id)
            if (textPrev != null) {
                fields[textPrev.id] = TextFieldValue(textPrev.text, TextRange(textPrev.text.length))
                requestFocusForBlock(textPrev.id)
            } else {
                focusedId = previous.id
            }
        }
    }

    fun toggleBlockSelect(id: String) {
        selectedBlockIds = if (id in selectedBlockIds) selectedBlockIds - id else selectedBlockIds + id
    }

    fun selectRangeTo(targetId: String) {
        val targetIdx = blocks.indexOfFirst { it.id == targetId }
        val anchorIdx = blocks.indexOfFirst { it.id in selectedBlockIds }
        if (targetIdx < 0) return
        if (anchorIdx < 0) {
            selectedBlockIds = setOf(targetId)
        } else {
            val lo = minOf(anchorIdx, targetIdx)
            val hi = maxOf(anchorIdx, targetIdx)
            selectedBlockIds = selectedBlockIds + blocks.subList(lo, hi + 1).map { it.id }
        }
    }

    fun copySelectedLines() {
        val chosen = blocks.filter { it.id in selectedBlockIds }
        if (chosen.isEmpty()) return
        val text = chosen.joinToString("\n") { b ->
            when {
                b.isMedia && b.mediaPath.isNotBlank() -> b.mediaPath
                else -> b.text
            }
        }
        clipboardManager.setText(AnnotatedString(text))
        multiSelectMode = false
        selectedBlockIds = emptySet()
        scope.launch { snackbar.showSnackbar("已复制 ${chosen.size} 行内容") }
    }

    fun deleteSelectedLines() {
        val count = selectedBlockIds.size
        if (count == 0) return
        val remaining = blocks.filterNot { it.id in selectedBlockIds }
        selectedBlockIds.forEach { fields.remove(it) }
        val next = if (remaining.isEmpty()) {
            listOf(newBlock(BlockType.PARAGRAPH))
        } else {
            remaining
        }
        updateBlocks(next)
        multiSelectMode = false
        selectedBlockIds = emptySet()
        next.firstOrNull()?.let { requestFocusForBlock(it.id) }
        scope.launch { snackbar.showSnackbar("已删除 $count 行") }
    }

    fun onTextChanged(block: NoteBlock, incoming: TextFieldValue) {
        // 表格块的原始竖线行里允许换行，不拆块。
        if (block.blockType == BlockType.TABLE) {
            fields[block.id] = incoming
            updateBlocks(blocks.map { if (it.id == block.id) it.copy(text = incoming.text) else it })
            return
        }
        val newline = incoming.text.indexOf('\n')
        if (newline >= 0) {
            mention = null
            val left = incoming.text.substring(0, newline)
            val right = incoming.text.substring(newline + 1).replace("\n", "")
            val index = blocks.indexOfFirst { it.id == block.id }
            if (index < 0) return
            if (left.isEmpty() && right.isEmpty() &&
                (block.blockType == BlockType.TASK || block.blockType == BlockType.ORDERED || block.blockType == BlockType.UNORDERED)
            ) {
                fields[block.id] = TextFieldValue("")
                updateBlocks(
                    blocks.mapIndexed { i, item ->
                        if (i == index) item.copy(type = BlockType.PARAGRAPH.name, text = "", checked = false) else item
                    },
                )
                focusedId = block.id
                return
            }
            fields[block.id] = TextFieldValue(left, TextRange(left.length))
            val created = newBlock(
                type = when (block.blockType) {
                    BlockType.IMAGE, BlockType.VIDEO, BlockType.FILE, BlockType.DIVIDER -> BlockType.PARAGRAPH
                    else -> block.blockType
                },
                indent = block.indent,
                text = right,
                fontSize = block.blockFontSize,
                headingLevel = block.headingLevel,
            )
            updateBlocks(
                blocks.toMutableList().also { list ->
                    list[index] = block.copy(text = left)
                    list.add(index + 1, created)
                },
            )
            fields[created.id] = TextFieldValue(right, TextRange(right.length))
            requestFocusForBlock(created.id)
        } else {
            fields[block.id] = incoming
            // 仅光标拖拽或选区变化时绝不重建 blocks 列表，避免 LazyColumn 重组打断拖拽光标手势。
            if (incoming.text != block.text) {
                updateBlocks(blocks.map { if (it.id == block.id) it.copy(text = incoming.text) else it })
            }
            val active = NoteMentionParser.activeMention(incoming.text, incoming.selection.min)
            mention = active?.let { EditorMention(block.id, it) }
        }
    }

    /** 源码模式的文本变化：更新整篇 Markdown + 活动 @ 提及。 */
    fun onSourceChanged(incoming: TextFieldValue) {
        sourceText = incoming
        val active = NoteMentionParser.activeMention(incoming.text, incoming.selection.min)
        mention = active?.let { EditorMention(SOURCE_MENTION_ANCHOR, it) }
    }

    LaunchedEffect(noteId, initialMode) {
        mode = initialMode
        val note = repository.getById(noteId)
        if (note != null) {
            title = note.title
            val content = repository.loadContent(note)
            if (mode == EditorMode.SOURCE) {
                sourceText = TextFieldValue(content, TextRange(content.length))
            } else {
                blocks = repository.deriveBlocks(noteId, content).ifEmpty {
                    listOf(
                        NoteBlock(
                            id = UUID.randomUUID().toString(),
                            noteId = noteId,
                            type = BlockType.PARAGRAPH.name,
                            text = "",
                            indent = 0,
                            checked = false,
                            fontSize = BlockFontSize.NORMAL.name,
                            mediaPath = "",
                            sortOrder = 0,
                        ),
                    )
                }
                syncFieldsFromBlocks()
                focusedId = blocks.firstOrNull { !it.isAttachment && it.blockType != BlockType.DIVIDER }?.id
                    ?: blocks.firstOrNull()?.id
            }
            noteTags = repository.getTagsForNote(noteId)
        }
        // 0.10.0：打开选择器前确保默认卡片盒存在（首次使用兜底）。
        repository.ensureDefaultBox()
        ready = true
    }

    LaunchedEffect(ready, noteId) {
        if (!ready) return@LaunchedEffect
        snapshotFlow { EditorSnapshot(modeState.value, titleState.value, currentContentMarkdown()) }
            .distinctUntilChanged()
            .debounce(400)
            .collect { snapshot ->
                repository.saveMarkdown(noteId, snapshot.title, snapshot.content)
            }
    }

    LaunchedEffect(pendingFocusId, focusRequestToken) {
        val id = pendingFocusId ?: return@LaunchedEffect
        val idx = blocks.indexOfFirst { it.id == id }
        if (idx >= 0) {
            runCatching { listState.animateScrollToItem(idx) }
        }
        withFrameNanos { }
        val requester = requesters[id]
        if (requester != null) {
            if (runCatching { requester.requestFocus() }.isSuccess) {
                pendingFocusId = null
            }
        }
    }

    val charCount = if (mode == EditorMode.SOURCE) {
        remember(sourceText.text) { sourceText.text.codePointCount(0, sourceText.text.length) }
    } else {
        remember(blocks) { NoteRepository.bodyCharCount(blocks) }
    }

    /**
     * Live search over the note library for the active `@` mention. Blank
     * query = recent notes (updatedAt DESC); otherwise title OR body match,
     * case-insensitive. The note being edited is never a candidate (self
     * links are meaningless and the repository drops them anyway).
     */
    val mentionCandidates = remember(mention, allNotes) {
        val active = mention ?: return@remember emptyList<Note>()
        val query = active.mention.query.trim()
        // 源码模式的提及锚点是虚拟 ID；两种模式都排除“当前这篇笔记”。
        val selfId = if (active.blockId == SOURCE_MENTION_ANCHOR) noteId else active.blockId
        val pool = allNotes.filter { it.id != selfId }
        if (query.isEmpty()) {
            pool
        } else {
            pool.filter { note ->
                note.title.contains(query, ignoreCase = true) ||
                    note.body.contains(query, ignoreCase = true)
            }
        }
    }

    /**
     * 顶栏返回与系统返回共用：先立刻把当前标题和正文同步落盘（不走
     * 400ms debounce，也不依赖这次 composition 的生命周期），再退出。
     * 保存放在 NonCancellable 里执行，即使返回导致 composition 被取消、
     * rememberCoroutineScope 被清掉，这次保存也一定会写完；onBack 在
     * 保存结束后才调用（保存失败也会退出，不让用户卡在编辑器）。
     */
    fun leave() {
        if (leaving) return
        leaving = true
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        if (!ready) {
            onBack(false)
            return
        }
        val titleNow = titleState.value
        val contentNow = currentContentMarkdown()
        val isBlankNow = titleNow.isBlank() && contentNow.isBlank()
        // 先在主线程同步返回目标页面（空笔记直接回主页），再在独立 IO 作用域落盘/清理空笔记，
        // 避免在编辑器仍在栈顶时删库或跨协程恢复触发返回栈异常退出应用。
        onBack(isBlankNow)
        editorCleanupScope.launch {
            if (isBlankNow) {
                runCatching { repository.deleteIfBlank(noteId) }
            } else {
                runCatching { repository.saveMarkdown(noteId, titleNow, contentNow) }
                runCatching { repository.deleteIfBlank(noteId) }
            }
        }
    }

    /**
     * One fill-only AI pass, shared by the 保存 button and the sparkle
     * dialog's 「只补充空位」 choice: applies the suggestion ONLY to fields
     * that are still empty at apply time and reports what was filled.
     */
    suspend fun runFillOnlyPass(extraMessages: List<String> = emptyList()) {
        val currentSettings = settingsRepo.get()
        val notices = ArrayList<String>()
        notices.addAll(extraMessages.filter { it.isNotBlank() })
        if (!currentSettings.aiEnableTitle) notices += "AI生成标题能力已关闭"
        if (!currentSettings.aiEnableTag) notices += "AI生成标签能力已关闭"
        val suffix = if (notices.isEmpty()) "" else "；${notices.joinToString("，")}"

        if (!currentSettings.aiEnableTitle && !currentSettings.aiEnableTag) {
            snackbar.showSnackbar("已保存$suffix")
            return
        }

        val result = ai.suggestFillTitleTags(noteId)
        if (result.isSuccess) {
            val suggestion = result.getOrNull()
            if (suggestion != null) {
                val nextTitle = if (currentSettings.aiEnableTitle) suggestion.title else ""
                val nextTags = if (currentSettings.aiEnableTag) suggestion.tags else emptyList()
                val fill = repository.fillEmptyTitleAndTags(noteId, nextTitle, nextTags)
                val latest = repository.getById(noteId)
                if (currentSettings.aiEnableTitle && title.isBlank() && fill.titleFilled && latest != null) {
                    title = latest.title
                }
                noteTags = repository.getTagsForNote(noteId)
                snackbar.showSnackbar(
                    when {
                        fill.titleFilled && fill.tagsFilled -> "已保存，AI 补充了标题和标签$suffix"
                        fill.titleFilled -> "已保存，AI 补充了标题$suffix"
                        fill.tagsFilled -> "已保存，AI 补充了标签$suffix"
                        else -> "已保存$suffix"
                    },
                )
            } else {
                snackbar.showSnackbar("已保存$suffix")
            }
        } else {
            val error = result.exceptionOrNull()
            val msg = error?.message.orEmpty()
            when {
                msg.contains("请先在设置里") || msg.contains("还没有配置") || msg.contains("空笔记") -> {
                    snackbar.showSnackbar("已保存$suffix")
                }
                msg.contains("已有内容") -> snackbar.showSnackbar("已保存$suffix")
                else -> snackbar.showSnackbar("已保存。自动标题/标签未完成：${msg.ifBlank { "已保留当前内容" }}$suffix")
            }
        }
    }

    /**
     * 0.10.0 保存时的卡片盒自动分配：仅当这篇笔记还没有任何卡片盒时触发；
     * 0.16.5：若「AI分配卡片盒」能力关闭，则跳过并返回「AI分配卡片盒能力已关闭」。
     */
    suspend fun autoAssignBoxIfNeeded(force: Boolean = false): String? {
        val currentSettings = settingsRepo.get()
        if (!currentSettings.aiEnableBox) return "AI分配卡片盒能力已关闭"
        val stored = repository.getById(noteId) ?: return null
        if (!force && stored.boxId.isNotBlank()) return null
        return ai.suggestExistingBox(noteId).fold(
            onSuccess = { boxName ->
                val box = repository.assignNoteToBoxByName(noteId, boxName)
                if (box != null) "已分配卡片盒「${box.name}」" else null
            },
            onFailure = { error ->
                val msg = error.message.orEmpty()
                if (msg.contains("没有找到合适的卡片盒") || msg.contains("能力已关闭")) msg else null
            },
        )
    }

    /** 保存 + fill-only AI pass (never overwrites manual content). */
    fun saveExplicit() {
        if (saving) return
        saving = true
        scope.launch {
            repository.saveMarkdown(noteId, titleState.value, currentContentMarkdown())
            val boxMessage = autoAssignBoxIfNeeded()
            runFillOnlyPass(extraMessages = listOfNotNull(boxMessage))
            saving = false
        }
    }

    fun runAiGeneration(overwrite: Boolean) {
        if (generating) return
        generating = true
        scope.launch {
            val contentNow = currentContentMarkdown()
            if (titleState.value.isBlank() && contentNow.isBlank()) {
                snackbar.showSnackbar("请先输入笔记内容再使用 AI 自动生成")
                generating = false
                return@launch
            }
            repository.saveMarkdown(noteId, titleState.value, contentNow)
            val currentSettings = settingsRepo.get()
            val boxMessage = autoAssignBoxIfNeeded(force = overwrite)
            if (overwrite) {
                val notices = ArrayList<String>()
                boxMessage?.let { notices += it }
                if (!currentSettings.aiEnableTitle) notices += "AI生成标题能力已关闭"
                if (!currentSettings.aiEnableTag) notices += "AI生成标签能力已关闭"
                if (!currentSettings.aiEnableTitle && !currentSettings.aiEnableTag) {
                    snackbar.showSnackbar(notices.joinToString("；"))
                    generating = false
                    return@launch
                }
                ai.generateTitleAndTags(titleState.value, contentNow)
                    .onSuccess { suggestion ->
                        var didTitle = false
                        var didTag = false
                        if (currentSettings.aiEnableTitle && suggestion.title.isNotBlank()) {
                            val nextTitle = suggestion.title.take(40)
                            repository.updateTitle(noteId, nextTitle)
                            title = nextTitle
                            didTitle = true
                        }
                        if (currentSettings.aiEnableTag) {
                            val tags = suggestion.tags
                                .map { Tag.normalizePath(it) }
                                .filter { it.isNotEmpty() }
                                .distinct()
                            if (tags.isNotEmpty()) {
                                repository.setNoteTagPaths(noteId, tags)
                                didTag = true
                            }
                        }
                        noteTags = repository.getTagsForNote(noteId)
                        val head = when {
                            didTitle && didTag -> "AI 已生成标题与标签"
                            didTitle -> "AI 已生成标题"
                            didTag -> "AI 已生成标签"
                            else -> "AI 生成完成"
                        }
                        val suffix = if (notices.isEmpty()) "" else "；${notices.joinToString("，")}"
                        snackbar.showSnackbar("$head$suffix")
                    }
                    .onFailure { error ->
                        val suffix = if (notices.isEmpty()) "" else "；${notices.joinToString("，")}"
                        snackbar.showSnackbar((error.message ?: "生成失败，已保留当前内容") + suffix)
                    }
            } else {
                runFillOnlyPass(extraMessages = listOfNotNull(boxMessage))
            }
            generating = false
        }
    }

    /**
     * 0.16.0 顶栏 AI 命令按钮：一键自动生成标题、分配标签并分配卡片盒。
     * 若笔记已有标题、标签或卡片盒，弹窗询问「只补充空位」或「覆盖重新生成」。
     */
    fun generateTitleTags() {
        if (generating) return
        scope.launch {
            val contentNow = currentContentMarkdown()
            if (titleState.value.isBlank() && contentNow.isBlank()) {
                snackbar.showSnackbar("请先输入笔记内容再使用 AI 自动生成")
                return@launch
            }
            val note = repository.getById(noteId)
            val hasExisting = note != null &&
                (note.title.isNotBlank() || note.boxId.isNotBlank() || repository.getTagsForNote(noteId).isNotEmpty())
            if (hasExisting) {
                showOverwriteDialog = true
            } else {
                runAiGeneration(overwrite = false)
            }
        }
    }

    var pendingCropUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var pendingCropBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var pendingCropForOcr by remember { mutableStateOf(false) }
    var ocrRunning by remember { mutableStateOf(false) }
    var ocrProgress by remember { mutableStateOf(0f) }
    var ocrStage by remember { mutableStateOf("") }
    var ocrErrorDialog by remember { mutableStateOf<String?>(null) }
    var gamePadOpen by remember { mutableStateOf(false) }
    var showAiImageDialog by remember { mutableStateOf(false) }
    var aiImageInitialPrompt by remember { mutableStateOf("") }

    fun handleGeneratedEditorImage(position: Int, gen: com.davidzhu.wantnote.ai.GeneratedImageResult) {
        scope.launch {
            val finalPath = withContext(Dispatchers.IO) {
                val localRel = media.saveBytes(gen.bytes, gen.extension)
                maybeUploadToImageHost(localRel)
            }
            if (modeState.value == EditorMode.SOURCE) {
                val md = "![AI插图]($finalPath)"
                when (position) {
                    0 -> {
                        val cur = sourceText.text
                        val next = if (cur.isBlank()) "$md\n" else "$md\n\n$cur"
                        sourceText = TextFieldValue(next, TextRange(md.length))
                    }
                    1 -> {
                        val cur = sourceText.text
                        val next = if (cur.isBlank()) "$md\n" else "${cur.trimEnd()}\n\n$md\n"
                        sourceText = TextFieldValue(next, TextRange(next.length))
                    }
                    else -> insertTextAtCaret(md)
                }
            } else {
                val imgBlock = newBlock(BlockType.IMAGE, indent = 0, mediaPath = finalPath)
                when (position) {
                    0 -> {
                        val nextList = listOf(imgBlock) + blocks
                        updateBlocks(nextList)
                    }
                    1 -> {
                        val nextList = blocks + imgBlock + newBlock(BlockType.PARAGRAPH, indent = 0)
                        updateBlocks(nextList)
                    }
                    else -> {
                        val idx = focusedIndex()
                        val indent = blocks.getOrNull(idx)?.indent ?: 0
                        insertAfter(idx, newBlock(BlockType.IMAGE, indent = indent, mediaPath = finalPath))
                        insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
                    }
                }
            }
            showAiImageDialog = false
            val label = when (position) {
                0 -> "已插入到文首"
                1 -> "已插入到文尾"
                else -> "已插入到当前光标处"
            }
            snackbar.showSnackbar(label)
        }
    }

    fun saveGeneratedEditorImageAsNewNote(gen: com.davidzhu.wantnote.ai.GeneratedImageResult) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val localRel = media.saveBytes(gen.bytes, gen.extension)
                val finalPath = maybeUploadToImageHost(localRel)
                val created = repository.createBlank()
                val baseTitle = titleState.value.trim().ifBlank { "AI 插图" }
                repository.saveMarkdown(
                    noteId = created.id,
                    title = "${baseTitle} · AI插图",
                    contentMarkdown = "![AI插图]($finalPath)\n",
                )
            }
            showAiImageDialog = false
            snackbar.showSnackbar("已保存为新笔记")
        }
    }

    fun insertImageAndOptionalOcr(path: String, ocrText: String?) {
        if (modeState.value == EditorMode.SOURCE) {
            val md = if (!ocrText.isNullOrBlank()) "![图片]($path)\n\n$ocrText" else "![图片]($path)"
            insertTextAtCaret(md)
        } else {
            val index = focusedIndex()
            val indent = blocks.getOrNull(index)?.indent ?: 0
            insertAfter(index, newBlock(BlockType.IMAGE, indent = indent, mediaPath = path))
            if (!ocrText.isNullOrBlank()) {
                val lines = ocrText.lines().filter { it.isNotBlank() }
                if (lines.isEmpty()) {
                    insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
                } else {
                    lines.forEachIndexed { idx, line ->
                        insertAfter(
                            focusedIndex(),
                            newBlock(BlockType.PARAGRAPH, text = line, indent = indent),
                            focus = idx == lines.lastIndex,
                        )
                    }
                }
            } else {
                insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
            }
        }
    }

    fun finishPickedImage(localRel: String, runOcr: Boolean) {
        scope.launch {
            if (runOcr) {
                ocrRunning = true
                ocrProgress = 0.05f
                ocrStage = "正在保存图片…"
            }
            try {
                val finalPath = withContext(Dispatchers.IO) { maybeUploadToImageHost(localRel) }
                if (!runOcr) {
                    insertImageAndOptionalOcr(finalPath, null)
                } else {
                    val ocrRes = com.davidzhu.wantnote.ai.OcrService.recognize(
                        context = context,
                        media = media,
                        imagePath = finalPath,
                        onProgress = { pVal, st ->
                            ocrProgress = pVal
                            ocrStage = st
                        },
                    )
                    ocrRes.fold(
                        onSuccess = { text ->
                            insertImageAndOptionalOcr(finalPath, text)
                            snackbar.showSnackbar("OCR 识别完成，已插入图片与文字")
                        },
                        onFailure = { err ->
                            insertImageAndOptionalOcr(finalPath, null)
                            ocrErrorDialog = "图片已插入编辑器，但 OCR 识别失败：\n\n${err.message ?: "请检查 OCR 方案设置"}"
                        },
                    )
                }
            } finally {
                ocrRunning = false
                ocrProgress = 0f
                ocrStage = ""
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { media.decodeUriForCrop(uri, maxSide = 2048) }
            if (bmp != null) {
                pendingCropForOcr = false
                pendingCropUri = uri
                pendingCropBitmap = bmp
            } else {
                runCatching {
                    withContext(Dispatchers.IO) { media.importImage(uri, settings.compressImages) }
                }.onSuccess { finishPickedImage(it, runOcr = false) }
                    .onFailure { snackbar.showSnackbar("无法插入图片") }
            }
        }
    }

    val ocrImagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { media.decodeUriForCrop(uri, maxSide = 2048) }
            if (bmp != null) {
                pendingCropForOcr = true
                pendingCropUri = uri
                pendingCropBitmap = bmp
            } else {
                runCatching {
                    withContext(Dispatchers.IO) { media.importImage(uri, settings.compressImages) }
                }.onSuccess { finishPickedImage(it, runOcr = true) }
                    .onFailure { snackbar.showSnackbar("无法读取待识别图片") }
            }
        }
    }

    pendingCropBitmap?.let { bmp ->
        val isOcrMode = pendingCropForOcr
        val rawUri = pendingCropUri
        com.davidzhu.wantnote.ui.components.ImageCropDialog(
            sourceBitmap = bmp,
            title = if (isOcrMode) "裁剪待识别图片" else "裁剪图片",
            squareByDefault = false,
            onUseOriginal = {
                pendingCropBitmap = null
                pendingCropUri = null
                if (rawUri != null) {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) { media.importImage(rawUri, settings.compressImages) }
                        }.onSuccess { finishPickedImage(it, runOcr = isOcrMode) }
                            .onFailure { snackbar.showSnackbar("无法导入原图") }
                    }
                }
            },
            onConfirm = { cropped ->
                pendingCropBitmap = null
                pendingCropUri = null
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) { media.saveBitmap(cropped, quality = 90) }
                    }.onSuccess { finishPickedImage(it, runOcr = isOcrMode) }
                        .onFailure { snackbar.showSnackbar("裁剪保存失败") }
                }
            },
            onDismiss = {
                pendingCropBitmap = null
                pendingCropUri = null
            },
        )
    }

    if (ocrRunning) {
        WantAlertDialog(
            onDismissRequest = {},
            title = { Text("正在进行 OCR 识别") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${ocrStage.ifBlank { "正在识别图片文字…" }} (${(ocrProgress.coerceIn(0f, 1f) * 100).toInt()}%)",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator(
                        progress = { ocrProgress.coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {},
        )
    }

    if (showAiImageDialog) {
        com.davidzhu.wantnote.ui.components.AiImageGenerateDialog(
            mode = com.davidzhu.wantnote.ui.components.AiImageDialogMode.EDITOR_TOOL,
            initialPrompt = aiImageInitialPrompt,
            noteTitleHint = titleState.value.trim(),
            onDismiss = { showAiImageDialog = false },
            onInsertAtTop = { gen -> handleGeneratedEditorImage(0, gen) },
            onInsertAtBottom = { gen -> handleGeneratedEditorImage(1, gen) },
            onInsertAtCursor = { gen -> handleGeneratedEditorImage(2, gen) },
            onSaveAsNewNote = { gen -> saveGeneratedEditorImageAsNewNote(gen) },
        )
    }

    ocrErrorDialog?.let { errMsg ->
        WantAlertDialog(
            onDismissRequest = { ocrErrorDialog = null },
            title = { Text("OCR 识别失败") },
            text = {
                Text(
                    text = errMsg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            },
            confirmButton = {
                WantTextButton(onClick = { ocrErrorDialog = null }) { Text("知道了") }
            },
        )
    }

    // 0.26.2：实况照片选择器（使用 GetContent 直接调起 VIVO/系统相册原图，保留内嵌 MP4 动态流）
    val livePhotoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val path = media.importImage(uri, compress = false)
                    val isLive = com.davidzhu.wantnote.media.LivePhotoHelper.resolveLiveVideoFile(media, path) != null
                    path to isLive
                }
            }.onSuccess { (path, isLive) ->
                if (modeState.value == EditorMode.SOURCE) {
                    insertTextAtCaret("![${if (isLive) "实况照片" else "图片"}]($path)")
                } else {
                    val index = focusedIndex()
                    val indent = blocks.getOrNull(index)?.indent ?: 0
                    insertAfter(index, newBlock(BlockType.IMAGE, indent = indent, mediaPath = path))
                    insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
                }
                snackbar.showSnackbar(
                    if (isLive) "已插入实况照片（长按图片可播放）" else "已插入图片（该文件不含实况动态流）",
                )
            }.onFailure {
                snackbar.showSnackbar("无法插入实况照片")
            }
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { maybeUploadToImageHost(media.importVideo(uri, settings.compressVideos)) }
            }.onSuccess { path ->
                if (modeState.value == EditorMode.SOURCE) {
                    insertTextAtCaret("[视频]($path)")
                } else {
                    val index = focusedIndex()
                    val indent = blocks.getOrNull(index)?.indent ?: 0
                    insertAfter(index, newBlock(BlockType.VIDEO, indent = indent, mediaPath = path))
                    insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
                }
            }.onFailure {
                snackbar.showSnackbar("无法插入视频")
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { maybeUploadToImageHost(media.importFile(uri)) }
            }.onSuccess { path ->
                if (modeState.value == EditorMode.SOURCE) {
                    insertTextAtCaret("[文件: ${path.substringAfterLast('/')}]($path)")
                } else {
                    val index = focusedIndex()
                    val indent = blocks.getOrNull(index)?.indent ?: 0
                    val name = path.substringAfterLast('/')
                    insertAfter(index, newBlock(BlockType.FILE, indent = indent, text = name, mediaPath = path))
                    insertAfter(focusedIndex(), newBlock(BlockType.PARAGRAPH, indent = indent), focus = true)
                }
            }.onFailure {
                snackbar.showSnackbar("无法插入文件")
            }
        }
    }

    BackHandler { leave() }

    /** 用系统应用打开附件（视频/文件/音频），失败给 snackbar。 */
    fun openAttachment(path: String) {
        val file = media.fileFor(path)
        val mime = context.contentResolver.getType(
            android.net.Uri.fromFile(file),
        ) ?: guessedMime(path)
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "打开附件"))
        }.onFailure {
            scope.launch { snackbar.showSnackbar("无法打开附件") }
        }
    }

    val currentFontLabel = blocks.getOrNull(focusedIndex())?.blockFontSize?.label ?: BlockFontSize.NORMAL.label

    WantScaffold(
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            WantTopBar(
                title = "$charCount 字",
                navigationIcon = {
                    IconButton(onClick = { leave() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                    WantTextButton(
                        onClick = { saveExplicit() },
                        enabled = !saving,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("保存")
                    }
                    WantTextButton(
                        onClick = { generateTitleTags() },
                        enabled = !generating && !saving,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.AutoAwesome,
                            contentDescription = "AI 生成标题、标签和卡片盒",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (generating) "…" else "AI",
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                    // 0.11.0 N16-N17：源码模式收进右上角「高级」按钮，不在主工具栏/顶栏直接露出。
                    Box {
                        WantTextButton(
                            onClick = { showAdvancedMenu = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("高级")
                        }
                        WantDropdownMenu(
                            expanded = showAdvancedMenu,
                            onDismissRequest = { showAdvancedMenu = false },
                        ) {
                            WantDropdownMenuItem(
                                text = {
                                    Text(
                                        if (mode == EditorMode.WYSIWYG) "源码模式" else "所见即所得模式",
                                    )
                                },
                                onClick = {
                                    showAdvancedMenu = false
                                    switchMode(
                                        if (mode == EditorMode.WYSIWYG) EditorMode.SOURCE else EditorMode.WYSIWYG,
                                    )
                                },
                            )
                        }
                    }
                    }
                },
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlineToolbar(
                    fontLabel = currentFontLabel,
                    sourceMode = mode == EditorMode.SOURCE,
                    currentHeadingLevel = blocks.getOrNull(focusedIndex())
                        ?.takeIf { it.blockType == BlockType.HEADING }
                        ?.headingLevel ?: 0,
                    onAt = { showLinkPicker = true },
                    onLocation = { showLocationPicker = true },
                    onQuote = { insertQuote() },
                    onAddTask = { addTypedBlock(BlockType.TASK) },
                    onOrdered = { addTypedBlock(BlockType.ORDERED) },
                    onUnordered = { addTypedBlock(BlockType.UNORDERED) },
                    onSelectHeading = { level -> setHeadingLevel(level) },
                    onTable = { addTypedBlock(BlockType.TABLE) },
                    onDivider = { addTypedBlock(BlockType.DIVIDER) },
                    onFontSize = { cycleFontSize() },
                    onBold = { wrapFocused("**") },
                    onItalic = { wrapFocused("*") },
                    onStrike = { wrapFocused("~~") },
                    onHighlight = { wrapFocused("==") },
                    onIndent = { changeIndent(1) },
                    onOutdent = { changeIndent(-1) },
                    onImage = {
                        imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onOcr = {
                        if (!settings.aiEnableOcr) {
                            scope.launch { snackbar.showSnackbar("当前OCR识别能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                        } else if (ocrRunning) {
                            scope.launch { snackbar.showSnackbar("正在进行 OCR 识别，请稍候…") }
                        } else {
                            ocrImagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    },
                    onAiImage = {
                        if (!settings.aiEnableImageGen) {
                            scope.launch { snackbar.showSnackbar("当前AI生图能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                        } else {
                            aiImageInitialPrompt = ""
                            showAiImageDialog = true
                        }
                    },
                    onLivePhoto = {
                        livePhotoPicker.launch("image/*")
                    },
                    onVideo = {
                        videoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    onFile = {
                        filePicker.launch(arrayOf("*/*"))
                    },
                    multiSelectMode = multiSelectMode,
                    onToggleMultiSelect = {
                        multiSelectMode = !multiSelectMode
                        if (!multiSelectMode) selectedBlockIds = emptySet()
                    },
                    gamePadOpen = gamePadOpen,
                    onToggleGamePad = { val next = !gamePadOpen; gamePadOpen = next; if (next) keyboardController?.hide() else keyboardController?.show() },
                )
                if (gamePadOpen) {
                    val curFocusedIdx = focusedIndex()
                    val curBlock = blocks.getOrNull(curFocusedIdx)
                    val inTableMode = if (mode == EditorMode.SOURCE) {
                        val txt = sourceText.text
                        val pos = sourceText.selection.start.coerceIn(0, txt.length)
                        val lineStart = txt.lastIndexOf('\n', (pos - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
                        val lineEnd = txt.indexOf('\n', pos).let { if (it < 0) txt.length else it }
                        txt.substring(lineStart, lineEnd).trimStart().startsWith("|")
                    } else {
                        curBlock?.blockType == BlockType.TABLE
                    }

                    fun moveBlockOrLine(delta: Int) {
                        if (mode == EditorMode.SOURCE) {
                            val lines = sourceText.text.split('\n').toMutableList()
                            if (lines.size <= 1) return
                            val pos = sourceText.selection.start.coerceIn(0, sourceText.text.length)
                            val lineIdx = sourceText.text.substring(0, pos).count { it == '\n' }
                            val target = (lineIdx + delta).coerceIn(0, lines.lastIndex)
                            if (target == lineIdx) return
                            val moved = lines.removeAt(lineIdx)
                            lines.add(target, moved)
                            val joined = lines.joinToString("\n")
                            val newOffset = lines.take(target).sumOf { it.length + 1 }.coerceIn(0, joined.length)
                            sourceText = TextFieldValue(joined, TextRange(newOffset))
                        } else {
                            val idx = focusedIndex()
                            val target = (idx + delta).coerceIn(0, blocks.lastIndex)
                            if (idx in blocks.indices && target != idx) {
                                val mutable = blocks.toMutableList()
                                val moved = mutable.removeAt(idx)
                                mutable.add(target, moved)
                                updateBlocks(mutable)
                                focusedId = moved.id
                            }
                        }
                    }

                    fun insertBlockSnippet(snippet: String, blockType: BlockType = BlockType.PARAGRAPH) {
                        if (mode == EditorMode.SOURCE) {
                            insertTextAtCaret(snippet)
                        } else {
                            val idx = focusedIndex()
                            val indent = blocks.getOrNull(idx)?.indent ?: 0
                            insertAfter(idx, newBlock(blockType, text = snippet, indent = indent), focus = true)
                        }
                    }

                    MarkdownGamePadPanel(
                        inTableMode = inTableMode,
                        onDpad = { dpadMode, dir ->
                            if (dpadMode == GamePadDpadMode.LINE_MOVE) {
                                when (dir) {
                                    GamePadDirection.UP -> moveBlockOrLine(-1)
                                    GamePadDirection.DOWN -> moveBlockOrLine(1)
                                    GamePadDirection.LEFT -> changeIndent(-1)
                                    GamePadDirection.RIGHT -> changeIndent(1)
                                }
                            } else if (mode == EditorMode.SOURCE) {
                                val txt = sourceText.text
                                val start = sourceText.selection.start.coerceIn(0, txt.length)
                                val end = sourceText.selection.end.coerceIn(0, txt.length)
                                val nextEnd = when (dir) {
                                    GamePadDirection.LEFT -> (end - 1).coerceAtLeast(0)
                                    GamePadDirection.RIGHT -> (end + 1).coerceAtMost(txt.length)
                                    GamePadDirection.UP -> txt.lastIndexOf('\n', (end - 2).coerceAtLeast(0)).let { if (it < 0) 0 else it }
                                    GamePadDirection.DOWN -> txt.indexOf('\n', (end + 1).coerceAtMost(txt.length)).let { if (it < 0) txt.length else it }
                                }
                                sourceText = if (dpadMode == GamePadDpadMode.SELECT) {
                                    TextFieldValue(txt, TextRange(start, nextEnd))
                                } else {
                                    TextFieldValue(txt, TextRange(nextEnd))
                                }
                            } else {
                                val idx = focusedIndex()
                                val target = when (dir) {
                                    GamePadDirection.UP, GamePadDirection.LEFT -> (idx - 1).coerceAtLeast(0)
                                    GamePadDirection.DOWN, GamePadDirection.RIGHT -> (idx + 1).coerceAtMost(blocks.lastIndex)
                                }
                                blocks.getOrNull(target)?.let { focusedId = it.id }
                            }
                        },
                        onInsertCallout = { insertBlockSnippet("> [!note] 提示\n> ", BlockType.QUOTE) },
                        onInsertCodeBlock = { insertBlockSnippet("```\n\n```", BlockType.CODE) },
                        onInsertMathBlock = { insertBlockSnippet("$$\n\n$$", BlockType.PARAGRAPH) },
                        onInsertEmbedLink = { showLinkPicker = true },
                        onInsertTable = {
                            if (mode == EditorMode.SOURCE) {
                                insertTextAtCaret("| 列1 | 列2 |\n| --- | --- |\n|  |  |")
                            } else {
                                addTypedBlock(BlockType.TABLE)
                            }
                        },
                        onInsertFootnote = { insertTextAtCaret("[^1]") },
                        onMoveLineUp = { moveBlockOrLine(-1) },
                        onMoveLineDown = { moveBlockOrLine(1) },
                        onIndent = { changeIndent(1) },
                        onOutdent = { changeIndent(-1) },
                        onTableAction = { action ->
                            val rawTable = if (mode == EditorMode.SOURCE) sourceText.text else curBlock?.text.orEmpty()
                            val rows = rawTable.lines().filter { it.trim().startsWith("|") }.toMutableList()
                            if (rows.size >= 2) {
                                fun splitCols(r: String): MutableList<String> =
                                    r.trim().trim('|').split('|').map { it.trim() }.toMutableList()
                                fun joinCols(cols: List<String>): String = "| ${cols.joinToString(" | ")} |"
                                val colCount = splitCols(rows[0]).size.coerceAtLeast(1)
                                when (action) {
                                    GamePadTableAction.ADD_ROW -> rows.add(joinCols(List(colCount) { "" }))
                                    GamePadTableAction.ADD_COL -> {
                                        for (i in rows.indices) {
                                            val cols = splitCols(rows[i])
                                            cols.add(if (i == 1) "---" else if (i == 0) "新列" else "")
                                            rows[i] = joinCols(cols)
                                        }
                                    }
                                    GamePadTableAction.DELETE_ROW -> if (rows.size > 2) rows.removeAt(rows.lastIndex)
                                    GamePadTableAction.DELETE_COL -> if (colCount > 1) {
                                        for (i in rows.indices) {
                                            val cols = splitCols(rows[i])
                                            if (cols.size > 1) cols.removeAt(cols.lastIndex)
                                            rows[i] = joinCols(cols)
                                        }
                                    }
                                    GamePadTableAction.DUPLICATE_ROW -> if (rows.size > 2) rows.add(rows.last())
                                    GamePadTableAction.ALIGN_LEFT -> rows[1] = joinCols(List(colCount) { ":---" })
                                    GamePadTableAction.ALIGN_CENTER -> rows[1] = joinCols(List(colCount) { ":---:" })
                                    GamePadTableAction.ALIGN_RIGHT -> rows[1] = joinCols(List(colCount) { "---:" })
                                    GamePadTableAction.MOVE_ROW_UP -> if (rows.size > 3) {
                                        val last = rows.removeAt(rows.lastIndex)
                                        rows.add(rows.lastIndex, last)
                                    }
                                    GamePadTableAction.MOVE_ROW_DOWN -> if (rows.size > 3) {
                                        val r = rows.removeAt(2)
                                        rows.add(r)
                                    }
                                }
                                val updatedTable = rows.joinToString("\n")
                                if (mode == EditorMode.SOURCE) {
                                    sourceText = TextFieldValue(updatedTable, TextRange(updatedTable.length))
                                } else if (curFocusedIdx in blocks.indices && curBlock != null) {
                                    val mutable = blocks.toMutableList()
                                    mutable[curFocusedIdx] = curBlock.copy(text = updatedTable)
                                    updateBlocks(mutable)
                                }
                            }
                        },
                        onClose = { gamePadOpen = false; keyboardController?.show() },
                    )
                }
            }
        },
    ) { padding ->
        val selectionColors = TextSelectionColors(
            handleColor = MaterialTheme.colorScheme.primary,
            backgroundColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.30f),
        )
        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        val activeBoxPattern = BoxPatternCatalog.resolveEffectivePattern(noteRow?.backgroundPattern.orEmpty(), boxes.firstOrNull { it.id == noteRow?.boxId.orEmpty() }?.backgroundPattern.orEmpty())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (activeBoxPattern.isNotBlank()) {
                BoxPatternBackground(
                    pattern = activeBoxPattern,
                    isFullPage = true,
                    modifier = Modifier.matchParentSize(),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                BasicTextField(
                    value = title,
                    onValueChange = { title = it },
                    textStyle = MaterialTheme.typography.titleLarge.copy(
                        color = MaterialTheme.colorScheme.onBackground,
                        fontFamily = editorFont,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.onBackground),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (title.isEmpty()) {
                            Text(
                                "标题（可选）",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        inner()
                    },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
                EditorTagBar(
                    tags = noteTags,
                    onPick = { showTagPicker = true },
                    onRemove = { tag ->
                        scope.launch {
                            repository.removeTagFromNote(noteId, tag.id)
                            noteTags = repository.getTagsForNote(noteId)
                        }
                    },
                )
                // 0.10.0：卡片盒选择行（手动选择立即保存）。
                EditorBoxBar(
                    boxName = boxes.firstOrNull { it.id == noteRow?.boxId.orEmpty() }?.name,
                    onPick = { showBoxPicker = true },
                )
                val locName = noteRow?.locationName.orEmpty()
                if (locName.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .clickable { showLocationPicker = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = "位置",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = locName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (mode == EditorMode.SOURCE) {
                    // 源码模式：上半屏编辑 Markdown 源，下半屏实时预览
                    // （图片/多媒体/标题/列表/表格/缩进/引用/强调/任务/代码）。
                    SourceEditorPane(
                        value = sourceText,
                        onValueChange = { onSourceChanged(it) },
                        editorFont = editorFont,
                        linkTitles = linkTitles,
                        onOpenAttachment = { path -> openAttachment(path) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                } else {
                    if (multiSelectMode) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.78f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "已选 ${selectedBlockIds.size} 行（长按行可操作）",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = "退出",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable {
                                            multiSelectMode = false
                                            selectedBlockIds = emptySet()
                                        }
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "全选",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f))
                                        .clickable { selectedBlockIds = blocks.map { it.id }.toSet() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                                Text(
                                    text = "取消全选",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                        .clickable { selectedBlockIds = emptySet() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                                val hasSel = selectedBlockIds.isNotEmpty()
                                Text(
                                    text = "复制",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (hasSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                        .clickable(enabled = hasSel) { copySelectedLines() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                                Text(
                                    text = "AI生图",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (hasSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (hasSel) 0.72f else 0.3f))
                                        .clickable(enabled = hasSel) {
                                            if (!settings.aiEnableImageGen) {
                                                scope.launch { snackbar.showSnackbar("当前AI生图能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                                                return@clickable
                                            }
                                            val selectedText = blocks
                                                .filter { it.id in selectedBlockIds }
                                                .mapNotNull { b -> b.text.trim().takeIf { it.isNotBlank() } }
                                                .joinToString("\n")
                                            aiImageInitialPrompt = selectedText
                                            multiSelectMode = false
                                            selectedBlockIds = emptySet()
                                            showAiImageDialog = true
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                                Text(
                                    text = "删除",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (hasSel) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                        .clickable(enabled = hasSel) { deleteSelectedLines() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        itemsIndexed(blocks, key = { _, block -> block.id }) { index, block ->
                            OutlineBlockRow(
                                block = block,
                                number = orderedNumber(blocks, index),
                                value = fieldOf(block),
                                focusRequester = requesterOf(block.id),
                                shouldRequestFocus = pendingFocusId == block.id,
                                focusRequestToken = focusRequestToken,
                                onFocusConsumed = { consumedId ->
                                    if (pendingFocusId == consumedId) pendingFocusId = null
                                },
                                showPlaceholder = index == 0 && blocks.size == 1 && block.text.isEmpty() &&
                                    block.blockType == BlockType.PARAGRAPH,
                                linkTitles = linkTitles,
                                onFocus = {
                                    focusedId = block.id
                                    if (mention?.blockId != block.id) mention = null
                                },
                                onValueChange = { onTextChanged(block, it) },
                                onCheckedChange = { setChecked(block.id, it) },
                                onBackspaceEmpty = { mergeOrDelete(block.id) },
                                onOpenVideo = { path ->
                                    openAttachment(path)
                                },
                                multiSelectMode = multiSelectMode,
                                selected = block.id in selectedBlockIds,
                                onToggleSelect = { toggleBlockSelect(block.id) },
                                onLongPressBlock = {
                                    if (!multiSelectMode) {
                                        multiSelectMode = true
                                        selectedBlockIds = setOf(block.id)
                                    } else {
                                        if (block.id !in selectedBlockIds) {
                                            selectRangeTo(block.id)
                                        }
                                        blockMenuOpen = true
                                    }
                                },
                            )
                        }
                    }
                }
            }
            // Live `@` mention search, docked just above the toolbar.
            mention?.let { active ->
                MentionListPopup(
                    query = active.mention.query.trim(),
                    candidates = mentionCandidates,
                    highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
                    onPick = { targetId -> applyMention(targetId) },
                    onDismiss = { mention = null },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        }
    }

    if (blockMenuOpen && multiSelectMode) {
        WantAlertDialog(
            onDismissRequest = { blockMenuOpen = false },
            title = { Text("多行操作（已选 ${selectedBlockIds.size} 行）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WantTextButton(
                        onClick = {
                            blockMenuOpen = false
                            copySelectedLines()
                        },
                        enabled = selectedBlockIds.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("复制选中内容") }
                    WantTextButton(
                        onClick = {
                            blockMenuOpen = false
                            deleteSelectedLines()
                        },
                        enabled = selectedBlockIds.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("删除选中行") }
                    WantTextButton(
                        onClick = {
                            selectedBlockIds = blocks.map { it.id }.toSet()
                            blockMenuOpen = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("全选") }
                    WantTextButton(
                        onClick = {
                            selectedBlockIds = emptySet()
                            blockMenuOpen = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("取消全选") }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { blockMenuOpen = false }) { Text("关闭") }
            },
        )
    }

    if (showLinkPicker) {
        NoteLinkPickerDialog(
            notes = allNotes,
            currentNoteId = noteId,
            highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f),
            onPick = { targetId ->
                showLinkPicker = false
                insertNoteLinkAtCaret(targetId)
            },
            onDismiss = { showLinkPicker = false },
        )
    }

    if (showTagPicker) {
        // 与阅读态共用同一个加标签弹窗。
        TagAddDialog(
            allTags = allTags,
            selectedIds = noteTags.map { it.id }.toSet(),
            onToggle = { tag ->
                scope.launch {
                    if (tag.id in noteTags.map { it.id }.toSet()) {
                        repository.removeTagFromNote(noteId, tag.id)
                    } else {
                        repository.addTagToNote(noteId, tag.path, tag.color)
                    }
                    noteTags = repository.getTagsForNote(noteId)
                }
            },
            onCreate = { path, color ->
                scope.launch {
                    val created = repository.addTagToNote(noteId, path, color)
                    noteTags = repository.getTagsForNote(noteId)
                    if (created == null) {
                        snackbar.showSnackbar("请填写有效的标签路径")
                    } else {
                        snackbar.showSnackbar("已创建并附加：${created.path}")
                    }
                }
            },
            onDismiss = { showTagPicker = false },
        )
    }

    if (showLocationPicker) {
        LocationPickerDialog(
            currentLocationName = noteRow?.locationName.orEmpty(),
            settings = settings,
            onPick = { poi ->
                showLocationPicker = false
                scope.launch {
                    repository.updateLocation(
                        noteId = noteId,
                        locationName = poi.displayLabel(),
                        locationAddress = poi.address,
                        locationLat = poi.lat,
                        locationLng = poi.lng,
                    )
                    snackbar.showSnackbar("已添加位置：${poi.displayLabel()}")
                }
            },
            onClear = {
                showLocationPicker = false
                scope.launch {
                    repository.updateLocation(noteId, "", "", 0.0, 0.0)
                    snackbar.showSnackbar("已清除位置")
                }
            },
            onDismiss = { showLocationPicker = false },
        )
    }

    if (showBoxPicker) {
        // 与阅读态共用同一个弹窗（可搜索、无匹配可新建并归入本篇）。
        BoxPickerDialog(
            boxes = boxes,
            currentBoxId = noteRow?.boxId,
            onPick = { box ->
                showBoxPicker = false
                scope.launch {
                    repository.assignNoteToBox(noteId, box.id)
                    snackbar.showSnackbar("已归入「${box.name}」")
                }
            },
            onCreate = { name ->
                NoteBoxActions.createAndAssign(
                    createBox = repository::createBox,
                    assignNoteToBox = repository::assignNoteToBox,
                    noteId = noteId,
                    name = name,
                ).also { result ->
                    if (result is BoxCreateResult.Created) {
                        val box = result.box
                        scope.launch { snackbar.showSnackbar("已新建「${box.name}」并归入本篇") }
                    }
                }
            },
            onDismiss = { showBoxPicker = false },
        )
    }

    if (showOverwriteDialog) {
        WantAlertDialog(
            onDismissRequest = { showOverwriteDialog = false },
            title = { Text("AI 生成标题、标签与卡片盒") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "这篇笔记已有标题、标签或卡片盒。选择应用方式：",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    WantTextButton(onClick = {
                        showOverwriteDialog = false
                        runAiGeneration(overwrite = false)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("只补充空位（不动已有内容）")
                    }
                    WantTextButton(onClick = {
                        showOverwriteDialog = false
                        runAiGeneration(overwrite = true)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text("重新生成并覆盖标题、标签与卡片盒", color = MaterialTheme.colorScheme.error)
                    }
                    WantTextButton(onClick = { showOverwriteDialog = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("取消")
                    }
                }
            },
            confirmButton = {},
        )
    }
}

