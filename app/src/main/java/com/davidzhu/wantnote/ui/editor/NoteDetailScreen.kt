package com.davidzhu.wantnote.ui.editor

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.audio.SpeechToTextConfigVault
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.audio.TranscriptionResult
import com.davidzhu.wantnote.data.BoxCreateResult
import com.davidzhu.wantnote.transfer.LocalFileImportService
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.EditorMode
import com.davidzhu.wantnote.data.NoteBoxActions
import com.davidzhu.wantnote.data.NoteTagActions
import com.davidzhu.wantnote.data.NoteTagRemover
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.data.LiquidGlassSurfaceRole
import com.davidzhu.wantnote.ui.components.BoxPickerDialog
import com.davidzhu.wantnote.ui.components.liquidGlassSurface
import com.davidzhu.wantnote.ui.components.MarkdownPreview
import com.davidzhu.wantnote.ui.components.NoteTagRemoveDialog
import com.davidzhu.wantnote.ui.components.TagAddButton
import com.davidzhu.wantnote.ui.components.TagAddDialog
import com.davidzhu.wantnote.ui.components.TagChipRow
import com.davidzhu.wantnote.ui.components.WantDropdownMenu
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.BoxPatternBackground
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
import com.davidzhu.wantnote.ui.components.WantScaffold
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantBackTopBar
import com.davidzhu.wantnote.ui.theme.LocalEditorFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.11.0 N14-N17：笔记阅读态（只读详情页）。
 *
 * - 主页/搜索/日历/洞察点开笔记先进入本页只读展示渲染后的 Markdown；
 * - 右上角「编辑」进入编辑态（默认所见即所得）；
 * - 右上角「高级」收入「源码模式」，仅在用户主动打开高级菜单时切换。
 *
 * 0.13.0：
 * - 点标题下的卡片盒名（没有盒子时显示「选择卡片盒」）打开可搜索的改盒弹窗，
 *   关键字无匹配时提供「新建卡片盒」并把新盒赋给本篇笔记；该弹窗与编辑态共用；
 * - 标签行右侧**始终**有「+」（即使没有标签），点已有标签可从本篇笔记移除一个或
 *   多个标签（`removeTagFromNote`，不动标签本身），多选移除有二次确认。
 */
@Composable
fun NoteDetailScreen(
    noteId: String,
    onBack: () -> Unit,
    onEdit: (EditorMode) -> Unit,
    onOpenNote: (String) -> Unit,
) {
    val repository = LocalNotes.current
    val media = LocalMedia.current
    var fullscreenImagePath by remember { mutableStateOf<String?>(null) }
    var cropSourcePath by remember { mutableStateOf<String?>(null) }
    var cropSourceBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var ocrBusy by remember { mutableStateOf(false) }
    var ocrProgress by remember { mutableStateOf(0f) }
    var ocrStage by remember { mutableStateOf("") }
    var ocrSourceImagePath by remember { mutableStateOf<String?>(null) }
    var ocrResultText by remember { mutableStateOf<String?>(null) }
    var ocrErrorText by remember { mutableStateOf<String?>(null) }
    var deleteConfirmImagePath by remember { mutableStateOf<String?>(null) }
    val imageHost = com.davidzhu.wantnote.ui.LocalImageHost.current
    val editorFont = LocalEditorFontFamily.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val noteRow by repository.observeById(noteId).collectAsStateWithLifecycle(initialValue = null)
    val noteTags by repository.observeTagsForNote(noteId).collectAsStateWithLifecycle(initialValue = emptyList())
    val allTags by repository.observeAllTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val allNotes by repository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val allLinks by repository.observeAllLinks().collectAsStateWithLifecycle(initialValue = emptyList())

    var loaded by remember(noteId) { mutableStateOf(false) }
    var content by remember(noteId) { mutableStateOf("") }
    var advancedMenuOpen by remember { mutableStateOf(false) }
    var boxDialogOpen by remember(noteId) { mutableStateOf(false) }
    var tagAddOpen by remember(noteId) { mutableStateOf(false) }
    var tagRemoveOpen by remember(noteId) { mutableStateOf(false) }
    var transcribingPath by remember(noteId) { mutableStateOf<String?>(null) }
    val settingsRepo = com.davidzhu.wantnote.ui.LocalSettings.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = com.davidzhu.wantnote.data.AppSettings.DEFAULT)
    val sttVault = remember(context) { SpeechToTextConfigVault(context) }

    val notesById = remember(allNotes) { allNotes.associateBy { it.id } }
    val linkTitles = remember(allNotes) { allNotes.associate { it.id to SearchText.displayTitle(it) } }
    val outgoing = remember(allLinks, noteId) { allLinks.filter { it.sourceNoteId == noteId } }
    val incoming = remember(allLinks, noteId) { allLinks.filter { it.targetNoteId == noteId } }

    // 返回阅读态时，若编辑态更新了标题/正文/时间，自动重读 .md 源以展示最新内容。
    LaunchedEffect(noteId, noteRow?.updatedAt, noteRow?.mdPath, noteRow?.body) {
        val note = noteRow ?: repository.getById(noteId)
        content = if (note != null) repository.loadContent(note) else ""
        loaded = true
    }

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

    WantScaffold(
        containerColor = MiuixTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            WantBackTopBar(
                title = "笔记详情",
                onBack = onBack,
                actions = {
                    if (noteRow != null) {
                        WantTextButton(onClick = { onEdit(EditorMode.WYSIWYG) }) {
                            Text("编辑")
                        }
                        Box {
                            WantTextButton(onClick = { advancedMenuOpen = true }) {
                                Text("高级")
                            }
                            WantDropdownMenu(
                                expanded = advancedMenuOpen,
                                onDismissRequest = { advancedMenuOpen = false },
                            ) {
                                WantDropdownMenuItem(
                                    text = { Text("源码模式") },
                                    onClick = {
                                        advancedMenuOpen = false
                                        onEdit(EditorMode.SOURCE)
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        val note = noteRow
        if (loaded && note == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
            ) {
                Text(
                    "这篇笔记已不存在。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (note != null) {
            val matchedBox = boxes.firstOrNull { it.id == note.boxId }
            val boxName = matchedBox?.name
            val boxPattern = BoxPatternCatalog.resolveEffectivePattern(note.backgroundPattern, matchedBox?.backgroundPattern.orEmpty())
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (boxPattern.isNotBlank()) {
                    BoxPatternBackground(
                        pattern = boxPattern,
                        isFullPage = true,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                if (note.title.isNotBlank()) {
                    Text(
                        text = note.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = editorFont),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = Dates.formatTime(note.updatedAt),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 阅读态改卡片盒入口：点盒名（无盒时为「选择卡片盒」）。
                    Row(
                        modifier = Modifier
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(50),
                                role = LiquidGlassSurfaceRole.CHIP,
                                baseColor = MiuixTheme.colorScheme.surfaceContainer,
                            )
                            .clickable { boxDialogOpen = true }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (boxName.isNullOrBlank()) Icons.Outlined.Add else Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = boxName?.takeIf { it.isNotBlank() } ?: "选择卡片盒",
                            style = MaterialTheme.typography.labelMedium,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        Icon(
                            Icons.Outlined.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                // 标签行：右侧永远有「+」，没有标签时也能加。
                TagChipRow(
                    tags = noteTags,
                    max = Int.MAX_VALUE,
                    onClick = { tagRemoveOpen = true },
                    trailing = { TagAddButton(onClick = { tagAddOpen = true }) },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 12.dp),
                    color = MaterialTheme.colorScheme.outline,
                )
                MarkdownPreview(
                    content = content,
                    linkTitles = linkTitles,
                    onOpenAttachment = { openAttachment(it) },
                    onImageClick = { imgPath -> fullscreenImagePath = imgPath },
                    onOpenNote = onOpenNote,
                    onTranscribeAudio = { audioPath ->
                        if (!settings.aiEnableSpeechToText) {
                            scope.launch { snackbar.showSnackbar("当前语音转录能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                            return@MarkdownPreview
                        }
                        if (transcribingPath != null) return@MarkdownPreview
                        val currentNote = noteRow ?: return@MarkdownPreview
                        transcribingPath = audioPath
                        scope.launch {
                            try {
                                val config = sttVault.load()
                                val targetFile = media.fileFor(audioPath)
                                val durationMs = runCatching {
                                    val r = android.media.MediaMetadataRetriever()
                                    try {
                                        r.setDataSource(targetFile.absolutePath)
                                        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                                    } finally {
                                        runCatching { r.release() }
                                    }
                                }.getOrDefault(0L)
                                val (allowed, policyHint) = SpeechToTextService.checkDurationPolicy(config.provider, durationMs)
                                if (!allowed) {
                                    snackbar.showSnackbar(policyHint.orEmpty())
                                    return@launch
                                }
                                if (!policyHint.isNullOrBlank()) {
                                    scope.launch { snackbar.showSnackbar(policyHint) }
                                }
                                when (val res = SpeechToTextService.transcribe(targetFile, config)) {
                                    is TranscriptionResult.Success -> {
                                        val latestNote = repository.getById(noteId) ?: currentNote
                                        val latestContent = repository.loadContent(latestNote)
                                        val nextMd = LocalFileImportService.appendTranscription(
                                            existingMarkdown = latestContent,
                                            transcriptionText = res.text,
                                            providerLabel = res.providerLabel,
                                        )
                                        repository.saveMarkdown(noteId, latestNote.title, nextMd)
                                        content = nextMd
                                        snackbar.showSnackbar("语音转录完成（${res.providerLabel}），已自动追加到笔记正文")
                                    }
                                    is TranscriptionResult.Error -> {
                                        snackbar.showSnackbar(res.message)
                                    }
                                }
                            } finally {
                                transcribingPath = null
                            }
                        }
                    },
                    transcribingAudioPath = transcribingPath,
                    scrollable = false,
                )
                if (outgoing.isNotEmpty() || incoming.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 14.dp),
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        "相关链接",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        outgoing.forEach { link ->
                            val target = notesById[link.targetNoteId] ?: return@forEach
                            RelatedNoteCard(
                                directionLabel = "→ 引用",
                                title = SearchText.displayTitle(target),
                                snippet = relatedNoteSnippet(target),
                                onClick = { onOpenNote(target.id) },
                            )
                        }
                        incoming.forEach { link ->
                            val source = notesById[link.sourceNoteId] ?: return@forEach
                            RelatedNoteCard(
                                directionLabel = "← 被引用",
                                title = SearchText.displayTitle(source),
                                snippet = relatedNoteSnippet(source),
                                onClick = { onOpenNote(source.id) },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
            }
        }
    }

    if (boxDialogOpen) {
        BoxPickerDialog(
            boxes = boxes,
            currentBoxId = noteRow?.boxId,
            onPick = { box ->
                boxDialogOpen = false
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
                        scope.launch {
                            snackbar.showSnackbar("已新建「${box.name}」并归入本篇")
                        }
                    }
                }
            },
            onDismiss = { boxDialogOpen = false },
        )
    }

    fullscreenImagePath?.let { imgPath ->
        com.davidzhu.wantnote.ui.components.FullscreenImageViewerDialog(
            imagePath = imgPath,
            ocrBusy = ocrBusy,
            ocrProgress = ocrProgress,
            ocrStage = ocrStage,
            onCrop = { bmp ->
                cropSourcePath = imgPath
                cropSourceBitmap = bmp
            },
            onOcr = {
                if (!settings.aiEnableOcr) {
                    scope.launch { snackbar.showSnackbar("当前OCR识别能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                    return@FullscreenImageViewerDialog
                }
                if (ocrBusy) return@FullscreenImageViewerDialog
                ocrBusy = true
                ocrProgress = 0.08f
                ocrStage = "正在准备 OCR 识别…"
                ocrSourceImagePath = imgPath
                scope.launch {
                    val res = com.davidzhu.wantnote.ai.OcrService.recognize(
                        context = context,
                        media = media,
                        imagePath = imgPath,
                        onProgress = { pVal, st ->
                            ocrProgress = pVal
                            ocrStage = st
                        },
                    )
                    ocrBusy = false
                    ocrProgress = 0f
                    ocrStage = ""
                    res.fold(
                        onSuccess = { text -> ocrResultText = text },
                        onFailure = { err -> ocrErrorText = err.message ?: "【OCR 识别失败】请检查网络或 OCR 方案配置" },
                    )
                }
            },
            onDelete = {
                deleteConfirmImagePath = imgPath
            },
            onDismiss = { fullscreenImagePath = null },
        )
    }

    cropSourceBitmap?.let { bmp ->
        val oldPath = cropSourcePath
        com.davidzhu.wantnote.ui.components.ImageCropDialog(
            sourceBitmap = bmp,
            title = "裁剪图片",
            onConfirm = { cropped ->
                cropSourceBitmap = null
                cropSourcePath = null
                val currentNote = noteRow
                if (oldPath != null && currentNote != null) {
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val localSaved = media.saveBitmap(cropped, quality = 90)
                                val useHost = media.isRemote(oldPath) ||
                                    imageHost.currentConfig().noteAttachmentTarget == com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST
                                val finalPath = if (useHost && imageHost.isReady()) {
                                    val f = media.safeFileFor(localSaved)
                                    val up = if (f != null) imageHost.uploadFile(f).getOrNull() else null
                                    if (up != null) {
                                        runCatching { f?.delete() }
                                        up
                                    } else {
                                        localSaved
                                    }
                                } else {
                                    localSaved
                                }
                                val updatedContent = content.replace(oldPath, finalPath)
                                repository.saveMarkdown(currentNote.id, currentNote.title, updatedContent)
                                finalPath
                            }
                        }.onSuccess { newPath ->
                            fullscreenImagePath = newPath
                            snackbar.showSnackbar("图片已裁剪并更新")
                        }.onFailure { err ->
                            snackbar.showSnackbar("裁剪保存失败：${err.message ?: "未知错误"}")
                        }
                    }
                }
            },
            onDismiss = {
                cropSourceBitmap = null
                cropSourcePath = null
            },
        )
    }

    deleteConfirmImagePath?.let { targetPath ->
        com.davidzhu.wantnote.ui.components.WantAlertDialog(
            onDismissRequest = { deleteConfirmImagePath = null },
            title = { Text("删除图片") },
            text = { Text("确定要从当前笔记中移除这张图片吗？") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        deleteConfirmImagePath = null
                        val currentNote = noteRow
                        if (currentNote != null) {
                            scope.launch {
                                val escaped = Regex.escape(targetPath)
                                val imgLineRegex = Regex("""!\[[^\]]*\]\($escaped\)\s*""")
                                val updated = content
                                    .replace(imgLineRegex, "")
                                    .replace(targetPath, "")
                                    .replace(Regex("""\n{3,}"""), "\n\n")
                                    .trim()
                                repository.saveMarkdown(currentNote.id, currentNote.title, updated)
                                fullscreenImagePath = null
                                snackbar.showSnackbar("已从笔记删除图片")
                            }
                        }
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                WantTextButton(onClick = { deleteConfirmImagePath = null }) { Text("取消") }
            },
        )
    }

    ocrErrorText?.let { errMsg ->
        com.davidzhu.wantnote.ui.components.WantAlertDialog(
            onDismissRequest = { ocrErrorText = null },
            title = { Text("OCR 识别失败") },
            text = {
                Text(
                    text = errMsg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            },
            confirmButton = {
                WantTextButton(onClick = { ocrErrorText = null }) { Text("知道了") }
            },
        )
    }

    ocrResultText?.let { recognized ->
        var editableText by remember(recognized) { mutableStateOf(recognized) }
        com.davidzhu.wantnote.ui.components.WantAlertDialog(
            onDismissRequest = { ocrResultText = null },
            title = { Text("OCR 识别结果（可编辑修正）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    com.davidzhu.wantnote.ui.components.WantTextField(
                        value = editableText,
                        onValueChange = { editableText = it },
                        label = "识别文字（可直接修改错误字词）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false,
                        minLines = 5,
                        maxLines = 12,
                    )
                    com.davidzhu.wantnote.ui.components.WantButton(
                        onClick = {
                            val currentNote = noteRow
                            val targetImg = ocrSourceImagePath
                            val finalText = editableText.trim()
                            ocrResultText = null
                            if (currentNote != null && finalText.isNotBlank()) {
                                scope.launch {
                                    val updated = if (!targetImg.isNullOrBlank()) {
                                        val escaped = Regex.escape(targetImg)
                                        val imgMatch = Regex("""!\[[^\]]*\]\($escaped\)""").find(content)
                                        if (imgMatch != null) {
                                            val insertPos = imgMatch.range.last + 1
                                            content.substring(0, insertPos) + "\n\n" + finalText + content.substring(insertPos)
                                        } else {
                                            if (content.isBlank()) finalText else "$content\n\n$finalText"
                                        }
                                    } else {
                                        if (content.isBlank()) finalText else "$content\n\n$finalText"
                                    }
                                    repository.saveMarkdown(currentNote.id, currentNote.title, updated)
                                    fullscreenImagePath = null
                                    snackbar.showSnackbar("已将识别文字插入到图片下方")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("插入到原文（图片下方）") }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        com.davidzhu.wantnote.ui.components.WantButton(
                            onClick = {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("OCR识别结果", editableText))
                                scope.launch { snackbar.showSnackbar("已复制文字") }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("复制文字") }
                        com.davidzhu.wantnote.ui.components.WantButton(
                            onClick = {
                                val finalText = editableText.trim()
                                ocrResultText = null
                                if (finalText.isNotBlank()) {
                                    scope.launch {
                                        val titleLine = finalText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(36) ?: "OCR 识别笔记"
                                        val created = repository.createBlank()
                                        repository.saveMarkdown(created.id, titleLine, finalText)
                                        fullscreenImagePath = null
                                        snackbar.showSnackbar("已另存为新笔记：$titleLine")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("另存为新笔记") }
                    }
                }
            },
            confirmButton = {
                com.davidzhu.wantnote.ui.components.WantButton(onClick = { ocrResultText = null }) { Text("退出") }
            },
        )
    }

    if (tagAddOpen) {
        TagAddDialog(
            allTags = allTags,
            selectedIds = noteTags.map { it.id }.toSet(),
            onToggle = { tag ->
                scope.launch {
                    if (noteTags.any { it.id == tag.id }) {
                        repository.removeTagFromNote(noteId, tag.id)
                    } else {
                        repository.addTagToNote(noteId, tag.path, tag.color)
                    }
                }
            },
            onCreate = { path, color ->
                scope.launch { repository.addTagToNote(noteId, path, color) }
            },
            onDismiss = { tagAddOpen = false },
        )
    }

    if (tagRemoveOpen) {
        NoteTagRemoveDialog(
            tags = noteTags,
            onConfirmRemove = { picked ->
                tagRemoveOpen = false
                val remover = object : NoteTagRemover {
                    override suspend fun removeTagFromNote(noteId: String, tagId: String) {
                        repository.removeTagFromNote(noteId, tagId)
                    }
                }
                scope.launch {
                    val count = NoteTagActions.removeTagsFromNote(
                        remover = remover,
                        noteId = noteId,
                        tagIds = picked.map(Tag::id),
                    )
                    snackbar.showSnackbar(
                        if (count > 1) "已从本篇移除 $count 个标签" else "已移除标签",
                    )
                }
            },
            onDismiss = { tagRemoveOpen = false },
        )
    }
}

private fun relatedNoteSnippet(note: com.davidzhu.wantnote.data.Note): String {
    val clean = SearchText.previewMarkdown(note)
        .replace(Regex("""\s+"""), " ")
        .trim()
    if (clean.isEmpty()) return "（暂无正文）"
    return if (clean.length > 100) clean.take(100) + "…" else clean

}

@Composable
private fun RelatedNoteCard(
    directionLabel: String,
    title: String,
    snippet: String,
    onClick: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val linkBlue = if (isDark) Color(0xFF6EA8FE) else Color(0xFF1A73E8)
    val cardBg = if (isDark) {
        lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.14f)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.80f)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(16.dp),
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = cardBg,
                elevationOverride = 10.dp,
                borderWidth = 1.2.dp,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = directionLabel,
                style = MaterialTheme.typography.labelSmall,
                color = linkBlue,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = linkBlue,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = snippet,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
