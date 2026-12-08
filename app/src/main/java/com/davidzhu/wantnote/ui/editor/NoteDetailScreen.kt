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
import androidx.compose.foundation.layout.width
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
import com.davidzhu.wantnote.data.Note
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
    val ai = com.davidzhu.wantnote.ui.LocalAi.current
    val sttVault = remember(context) { SpeechToTextConfigVault(context) }
    var activeTab by remember(noteId) { mutableStateOf(0) } // 0=原文, 1=转录&笔记, 2=总结, 3=脑图, 4=洞察
    var companionVersion by remember(noteId) { mutableStateOf(0) }
    var summaryNote by remember(noteId) { mutableStateOf<Note?>(null) }
    var summaryContent by remember(noteId) { mutableStateOf("") }
    var mindmapNote by remember(noteId) { mutableStateOf<Note?>(null) }
    var mindmapContent by remember(noteId) { mutableStateOf("") }
    var insightNote by remember(noteId) { mutableStateOf<Note?>(null) }
    var insightContent by remember(noteId) { mutableStateOf("") }
    var transcriptNotes by remember(noteId) { mutableStateOf<List<Note>>(emptyList()) }
    var summaryGenerating by remember(noteId) { mutableStateOf(false) }
    var mindmapGenerating by remember(noteId) { mutableStateOf(false) }
    var insightGenerating by remember(noteId) { mutableStateOf(false) }

    LaunchedEffect(noteId, companionVersion, allNotes.size) {
        val companions = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            repository.findCompanionNotes(noteId)
        }
        var foundSum: Note? = null
        var foundSumMd = ""
        var foundMm: Note? = null
        var foundMmMd = ""
        var foundIn: Note? = null
        var foundInMd = ""
        val foundTr = mutableListOf<Note>()
        for (c in companions) {
            val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                repository.loadContent(c)
            }
            val kind = com.davidzhu.wantnote.data.NoteTabCompanions.detectCompanionParent(md)?.first
                ?: com.davidzhu.wantnote.data.NoteTabCompanions.detectCompanionParent(c.body)?.first
            when (kind) {
                com.davidzhu.wantnote.data.CompanionTabKind.SUMMARY -> {
                    foundSum = c
                    foundSumMd = md
                }
                com.davidzhu.wantnote.data.CompanionTabKind.MINDMAP -> {
                    foundMm = c
                    foundMmMd = md
                }
                com.davidzhu.wantnote.data.CompanionTabKind.INSIGHT -> {
                    foundIn = c
                    foundInMd = md
                }
                com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT -> {
                    foundTr += c
                }
                null -> Unit
            }
        }
        summaryNote = foundSum
        summaryContent = foundSumMd
        mindmapNote = foundMm
        mindmapContent = foundMmMd
        insightNote = foundIn
        insightContent = foundInMd
        transcriptNotes = foundTr.sortedByDescending { it.updatedAt }
    }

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
                // 0.38.4：五 Tab 导航栏（原文 / 转录&笔记 / 总结 / 脑图 / 洞察）
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tabTitles = listOf("原文", "转录&笔记", "总结", "脑图", "洞察")
                    tabTitles.forEachIndexed { idx, label ->
                        val selected = activeTab == idx
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable { activeTab = idx }
                                .padding(vertical = 4.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .height(2.5.dp)
                                    .width(22.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (selected) MaterialTheme.colorScheme.onBackground else androidx.compose.ui.graphics.Color.Transparent),
                            )
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                )

                when (activeTab) {
                    0 -> {
                        // Tab 1：原文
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
                                    var tempDownloaded: java.io.File? = null
                                    try {
                                        val config = sttVault.load()
                                        if (SpeechToTextService.isRemoteUrl(audioPath)) {
                                            scope.launch { snackbar.showSnackbar("正在获取图床音视频文件用于语音转录…") }
                                        }
                                        val resolved = SpeechToTextService.resolveMediaFileForTranscribe(
                                            cacheDir = context.cacheDir,
                                            resolveLocal = { media.fileFor(it) },
                                            pathOrUrl = audioPath,
                                        )
                                        if (resolved == null) {
                                            snackbar.showSnackbar("无法获取音视频文件（可能网络异常或文件不存在）")
                                            return@launch
                                        }
                                        val (targetFile, isTemp) = resolved
                                        if (isTemp) tempDownloaded = targetFile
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
                                                val parentTitle = SearchText.displayTitle(currentNote)
                                                val created = repository.createBlank()
                                                if (currentNote.boxId.isNotBlank()) {
                                                    repository.assignNoteToBox(created.id, currentNote.boxId)
                                                }
                                                val trMd = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
                                                    kind = com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT,
                                                    parentNoteId = noteId,
                                                    parentTitle = parentTitle,
                                                    bodyMarkdown = "## 语音转录（${res.providerLabel}）\n\n${res.text.trim()}",
                                                )
                                                repository.saveMarkdown(created.id, "${parentTitle} · 语音转录", trMd)
                                                companionVersion += 1
                                                activeTab = 1
                                                snackbar.showSnackbar("语音转录完成（${res.providerLabel}），已保存到「转录&笔记」")
                                            }
                                            is TranscriptionResult.Error -> {
                                                snackbar.showSnackbar(res.message)
                                            }
                                        }
                                    } finally {
                                        runCatching { tempDownloaded?.delete() }
                                        transcribingPath = null
                                    }
                                }
                            },
                            transcribingAudioPath = transcribingPath,
                            scrollable = false,
                        )
                    }

                    1 -> {
                        // Tab 2：转录&笔记（音频/视频转录 MD + 全部双链关联笔记，列表展示，点击进入详情/编辑）
                        val excludedIds = setOfNotNull(summaryNote?.id, mindmapNote?.id, insightNote?.id)
                        val linkedEntries = remember(transcriptNotes, outgoing, incoming, notesById, excludedIds) {
                            val seen = LinkedHashSet<String>()
                            val rows = mutableListOf<Triple<String, Note, String>>()
                            transcriptNotes.forEach { n ->
                                if (seen.add(n.id)) rows += Triple("语音转录", n, relatedNoteSnippet(n))
                            }
                            outgoing.forEach { link ->
                                val target = notesById[link.targetNoteId] ?: return@forEach
                                if (target.id !in excludedIds && seen.add(target.id)) {
                                    rows += Triple("→ 引用笔记", target, relatedNoteSnippet(target))
                                }
                            }
                            incoming.forEach { link ->
                                val source = notesById[link.sourceNoteId] ?: return@forEach
                                if (source.id !in excludedIds && seen.add(source.id)) {
                                    rows += Triple("← 双链笔记", source, relatedNoteSnippet(source))
                                }
                            }
                            rows
                        }

                        fun createLinkedThoughtNote() {
                            scope.launch {
                                val parentTitle = SearchText.displayTitle(note)
                                val created = repository.createBlank()
                                if (note.boxId.isNotBlank()) {
                                    repository.assignNoteToBox(created.id, note.boxId)
                                }
                                val linkToken = com.davidzhu.wantnote.data.NoteLinkCodec.marker(noteId)
                                repository.saveMarkdown(
                                    noteId = created.id,
                                    title = "${parentTitle} · 笔记",
                                    contentMarkdown = "> 关联原文：$linkToken\n\n",
                                )
                                companionVersion += 1
                                onOpenNote(created.id)
                            }
                        }

                        if (linkedEntries.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 72.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                com.davidzhu.wantnote.ui.components.WantButton(onClick = { createLinkedThoughtNote() }) {
                                    Text("记录你的想法")
                                }
                                Text(
                                    text = "你的双链笔记与音频转录将汇总在此，支持多次编辑",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                linkedEntries.forEach { (badge, target, snippet) ->
                                    RelatedNoteCard(
                                        directionLabel = badge,
                                        title = SearchText.displayTitle(target),
                                        snippet = snippet,
                                        onClick = { onOpenNote(target.id) },
                                    )
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                com.davidzhu.wantnote.ui.components.WantButton(
                                    onClick = { createLinkedThoughtNote() },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("新建关联笔记")
                                }
                            }
                        }
                    }

                    2 -> {
                        // Tab 3：总结（AI 对原文生成总结，保存为双链 MD 文件，支持编辑与重新生成替换）
                        fun triggerGenerateSummary() {
                            if (summaryGenerating) return
                            if (!settings.aiEnableSummary) {
                                scope.launch { snackbar.showSnackbar("当前AI提炼能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                                return
                            }
                            summaryGenerating = true
                            scope.launch {
                                val res = ai.generateCardSummary(noteId)
                                res.fold(
                                    onSuccess = { generatedText ->
                                        val parentTitle = SearchText.displayTitle(note)
                                        val targetNote = summaryNote ?: repository.createBlank().also { created ->
                                            if (note.boxId.isNotBlank()) repository.assignNoteToBox(created.id, note.boxId)
                                        }
                                        val md = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
                                            kind = com.davidzhu.wantnote.data.CompanionTabKind.SUMMARY,
                                            parentNoteId = noteId,
                                            parentTitle = parentTitle,
                                            bodyMarkdown = generatedText,
                                        )
                                        val saved = repository.saveMarkdown(targetNote.id, "${parentTitle} · AI总结", md) ?: targetNote
                                        summaryNote = saved
                                        summaryContent = md
                                        companionVersion += 1
                                        summaryGenerating = false
                                        snackbar.showSnackbar("已生成并保存摘要总结")
                                    },
                                    onFailure = { err ->
                                        summaryGenerating = false
                                        snackbar.showSnackbar(err.message ?: "生成总结失败，请检查 AI 设置")
                                    },
                                )
                            }
                        }

                        when {
                            summaryGenerating -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(30.dp))
                                    Text(
                                        text = "正在使用 AI 提炼原文要点…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            summaryContent.isBlank() -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    com.davidzhu.wantnote.ui.components.WantButton(onClick = { triggerGenerateSummary() }) {
                                        Text("生成摘要总结")
                                    }
                                    Text(
                                        text = "汇总原文重点，提炼核心要点",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            else -> {
                                val displayMd = remember(summaryContent) {
                                    com.davidzhu.wantnote.data.NoteTabCompanions.stripCompanionHeader(summaryContent)
                                }
                                MarkdownPreview(
                                    content = displayMd,
                                    linkTitles = linkTitles,
                                    onOpenAttachment = { openAttachment(it) },
                                    onImageClick = { imgPath -> fullscreenImagePath = imgPath },
                                    onOpenNote = onOpenNote,
                                    scrollable = false,
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    summaryNote?.let { sNote ->
                                        com.davidzhu.wantnote.ui.components.WantButton(
                                            onClick = { onOpenNote(sNote.id) },
                                            modifier = Modifier.weight(1f),
                                        ) { Text("编辑总结") }
                                    }
                                    com.davidzhu.wantnote.ui.components.WantButton(
                                        onClick = { triggerGenerateSummary() },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("重新生成总结") }
                                }
                            }
                        }
                    }

                    3 -> {
                        // Tab 4：脑图（AI 生成 Mermaid 脑图，保存为双链 MD 文件并渲染，支持重新生成替换）
                        fun triggerGenerateMindMap() {
                            if (mindmapGenerating) return
                            mindmapGenerating = true
                            scope.launch {
                                val res = ai.generateMindMapMermaid(noteId)
                                res.fold(
                                    onSuccess = { mermaidRaw ->
                                        val parentTitle = SearchText.displayTitle(note)
                                        val targetNote = mindmapNote ?: repository.createBlank().also { created ->
                                            if (note.boxId.isNotBlank()) repository.assignNoteToBox(created.id, note.boxId)
                                        }
                                        val fenced = com.davidzhu.wantnote.data.NoteTabCompanions.wrapMermaidBlock(mermaidRaw)
                                        val md = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
                                            kind = com.davidzhu.wantnote.data.CompanionTabKind.MINDMAP,
                                            parentNoteId = noteId,
                                            parentTitle = parentTitle,
                                            bodyMarkdown = fenced,
                                        )
                                        val saved = repository.saveMarkdown(targetNote.id, "${parentTitle} · 思维脑图", md) ?: targetNote
                                        mindmapNote = saved
                                        mindmapContent = md
                                        companionVersion += 1
                                        mindmapGenerating = false
                                        snackbar.showSnackbar("已生成并保存思维脑图")
                                    },
                                    onFailure = { err ->
                                        mindmapGenerating = false
                                        snackbar.showSnackbar(err.message ?: "生成脑图失败，请检查 AI 设置")
                                    },
                                )
                            }
                        }

                        when {
                            mindmapGenerating -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(30.dp))
                                    Text(
                                        text = "正在梳理原文逻辑并生成思维脑图…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            mindmapContent.isBlank() -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    com.davidzhu.wantnote.ui.components.WantButton(onClick = { triggerGenerateMindMap() }) {
                                        Text("生成思维脑图")
                                    }
                                    Text(
                                        text = "梳理原文逻辑，生成 Mermaid 脑图结构",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            else -> {
                                val mermaidCode = remember(mindmapContent) {
                                    com.davidzhu.wantnote.data.NoteTabCompanions.extractMermaidCode(mindmapContent)
                                }
                                com.davidzhu.wantnote.ui.components.MermaidMindMapView(mermaidCode = mermaidCode)
                                Spacer(modifier = Modifier.height(14.dp))
                                com.davidzhu.wantnote.ui.components.WantButton(
                                    onClick = { triggerGenerateMindMap() },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("重新生成脑图")
                                }
                            }
                        }
                    }

                    4 -> {
                        // Tab 5：洞察（沿用 AI 商业洞察提示词，保存为双链 MD 文件，支持编辑与重新生成替换）
                        fun triggerGenerateInsight() {
                            if (insightGenerating) return
                            if (!settings.aiEnableInsight) {
                                scope.launch { snackbar.showSnackbar("当前AI洞察能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                                return
                            }
                            insightGenerating = true
                            scope.launch {
                                val res = ai.generateBusinessInsight(noteId)
                                res.fold(
                                    onSuccess = { generatedText ->
                                        val parentTitle = SearchText.displayTitle(note)
                                        val targetNote = insightNote ?: repository.createBlank().also { created ->
                                            if (note.boxId.isNotBlank()) repository.assignNoteToBox(created.id, note.boxId)
                                        }
                                        val md = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
                                            kind = com.davidzhu.wantnote.data.CompanionTabKind.INSIGHT,
                                            parentNoteId = noteId,
                                            parentTitle = parentTitle,
                                            bodyMarkdown = generatedText,
                                        )
                                        val saved = repository.saveMarkdown(targetNote.id, "${parentTitle} · AI洞察", md) ?: targetNote
                                        insightNote = saved
                                        insightContent = md
                                        companionVersion += 1
                                        insightGenerating = false
                                        snackbar.showSnackbar("已生成并保存 AI 洞察")
                                    },
                                    onFailure = { err ->
                                        insightGenerating = false
                                        snackbar.showSnackbar(err.message ?: "生成洞察失败，请检查 AI 设置")
                                    },
                                )
                            }
                        }

                        when {
                            insightGenerating -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(30.dp))
                                    Text(
                                        text = "正在生成 AI 商业洞察…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            insightContent.isBlank() -> {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 72.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    com.davidzhu.wantnote.ui.components.WantButton(onClick = { triggerGenerateInsight() }) {
                                        Text("生成洞察")
                                    }
                                    Text(
                                        text = "基于原文提炼深度商业视角与行动洞察",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            else -> {
                                val displayMd = remember(insightContent) {
                                    com.davidzhu.wantnote.data.NoteTabCompanions.stripCompanionHeader(insightContent)
                                }
                                MarkdownPreview(
                                    content = displayMd,
                                    linkTitles = linkTitles,
                                    onOpenAttachment = { openAttachment(it) },
                                    onImageClick = { imgPath -> fullscreenImagePath = imgPath },
                                    onOpenNote = onOpenNote,
                                    scrollable = false,
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    insightNote?.let { iNote ->
                                        com.davidzhu.wantnote.ui.components.WantButton(
                                            onClick = { onOpenNote(iNote.id) },
                                            modifier = Modifier.weight(1f),
                                        ) { Text("编辑洞察") }
                                    }
                                    com.davidzhu.wantnote.ui.components.WantButton(
                                        onClick = { triggerGenerateInsight() },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("重新生成洞察") }
                                }
                            }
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
