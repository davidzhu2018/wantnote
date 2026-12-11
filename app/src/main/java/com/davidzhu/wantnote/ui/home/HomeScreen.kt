package com.davidzhu.wantnote.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.zIndex
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.davidzhu.wantnote.BuildConfig
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.BoxCreateResult
import com.davidzhu.wantnote.data.HomeViewMode
import com.davidzhu.wantnote.data.LiquidGlassSurfaceRole
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteWithDetails
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.sync.ExternalReadingSyncService
import com.davidzhu.wantnote.ui.LocalAi
import com.davidzhu.wantnote.ui.LocalDinox
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.components.BoxPickerDialog
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
import com.davidzhu.wantnote.ui.components.BoxPatternPickerDialog
import com.davidzhu.wantnote.ui.components.TagAddDialog
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantCircularProgressIndicator
import com.davidzhu.wantnote.ui.components.WantDropdownMenu
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantScaffold
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTopBar
import com.davidzhu.wantnote.ui.components.liquidGlassSurface
import com.davidzhu.wantnote.update.UpdateInfo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import com.davidzhu.wantnote.sync.CloudSyncCoordinator
import com.davidzhu.wantnote.ui.LocalSync
import com.davidzhu.wantnote.ui.components.AnimatedCloudSyncIcon
import com.davidzhu.wantnote.update.UpdateCheck
import com.davidzhu.wantnote.update.UpdateCheckResult
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme



/** 0.19.0：批量发送队列进度状态（发送到 Flomo / Dinox）。 */
private data class AiCardResult(
    val modeTitle: String,
    val sourceNoteId: String,
    val sourceTitle: String,
    val content: String,
)

private data class SendQueueProgress(
    val targetLabel: String,
    val current: Int,
    val total: Int,
    val currentTitle: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenNote: (String) -> Unit,
    onEditNote: (String) -> Unit = onOpenNote,
    onSearch: () -> Unit,
    onCreate: () -> Unit,
    availableUpdate: UpdateInfo? = null,
    onUpdateAvailable: (UpdateInfo) -> Unit = {},
    vm: HomeViewModel = viewModel(),
) {
    val repository = LocalNotes.current
    val settingsRepo = LocalSettings.current
    val ai = LocalAi.current
    val dinox = LocalDinox.current
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val multiSelectMode = uiState.multiSelectMode
    val selectedIds = uiState.selectedIds
    val filter = uiState.filter
    var pageLimit by remember(filter) { mutableIntStateOf(50) }
    var isLoadingMore by remember(filter) { mutableStateOf(false) }
    var items by remember(filter) { mutableStateOf<List<NoteWithDetails>>(emptyList()) }
    // 0.44.0：乐观隐藏已提交后台删除的笔记 ID，避免连续删除多条笔记时旧卡片仍可被点击或与列表更新竞态
    var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val totalAllNotesCount by repository.observeTotalCount().collectAsStateWithLifecycle(initialValue = 0)
    LaunchedEffect(filter, pageLimit) {
        val flow = when (val f = filter) {
            HomeFilter.All -> repository.observePagedWithDetails(pageLimit)
            HomeFilter.Pinned -> repository.observePinnedWithDetails(pageLimit)
            HomeFilter.Starred -> repository.observeStarredWithDetails(pageLimit)
            HomeFilter.Unassigned -> repository.observeByBoxWithDetails("", pageLimit)
            HomeFilter.WithImages -> repository.observeWithImagesDetails(pageLimit)
            HomeFilter.WithAudio -> repository.observeWithAudioDetails(pageLimit)
            HomeFilter.WithVideos -> repository.observeWithVideosDetails(pageLimit)
            is HomeFilter.ByBox -> repository.observeByBoxWithDetails(f.boxId, pageLimit)
            is HomeFilter.ByTag -> repository.observeByTagWithDetails(f.tagId, pageLimit)
        }
        flow
            .conflate()
            .catch { /* 忽略删除或筛选切换瞬间的 Room 瞬态异常 */ }
            .collect { latest ->
                val deduped = latest.distinctBy { it.note.id }
                items = deduped
                if (pendingDeleteIds.isNotEmpty()) {
                    val existingIds = deduped.mapTo(HashSet()) { it.note.id }
                    val stillPresent = pendingDeleteIds.filterTo(HashSet()) { it in existingIds }
                    if (stillPresent.size != pendingDeleteIds.size) {
                        pendingDeleteIds = stillPresent
                    }
                }
                isLoadingMore = false
            }
    }
    val allLinks by repository.observeAllLinks().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val allTags by repository.observeAllTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val viewMode = settings.homeViewMode
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var menuNote by remember { mutableStateOf<NoteWithDetails?>(null) }
    var aiIllustrationTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var yuqueSendTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var getNoteSendTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var xinzhiSendTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var genericSendTarget by remember { mutableStateOf<Pair<com.davidzhu.wantnote.ui.components.EcosystemSendPlatform, NoteWithDetails>?>(null) }
    var galleryPreview by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    var patternTargetNote by remember { mutableStateOf<NoteWithDetails?>(null) }
    var attachmentSourceNote by remember { mutableStateOf<NoteWithDetails?>(null) }
    val imageHost = com.davidzhu.wantnote.ui.LocalImageHost.current
    val mediaStorage = com.davidzhu.wantnote.ui.LocalMedia.current
    var sendTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var dinoxLocalWarningTarget by remember { mutableStateOf<NoteWithDetails?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var freshUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    val effectiveUpdate = freshUpdate ?: availableUpdate
    val sync = LocalSync.current
    val isCloudSyncing by CloudSyncCoordinator.isSyncing.collectAsStateWithLifecycle()
    val syncProgressState by CloudSyncCoordinator.syncProgress.collectAsStateWithLifecycle()
    var isPullRefreshing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var aiCardResult by remember { mutableStateOf<AiCardResult?>(null) }


    var showBatchBoxDialog by remember { mutableStateOf(false) }
    var showBatchTagDialog by remember { mutableStateOf(false) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }
    var showBatchDinoxDialog by remember { mutableStateOf(false) }
    var sendQueue by remember { mutableStateOf<SendQueueProgress?>(null) }


    val filtered = remember(items, pendingDeleteIds) {
        if (pendingDeleteIds.isEmpty()) items else items.filterNot { it.note.id in pendingDeleteIds }
    }

    val selectedNotes = remember(items, selectedIds) {
        items.filter { it.note.id in selectedIds }
    }

    fun exitMultiSelect() {
        vm.exitMultiSelect()
    }

    BackHandler(enabled = multiSelectMode) {
        if (sendQueue == null) {
            exitMultiSelect()
        }
    }

    /** 0.19.0：批量发送到 Flomo（顺序队列 + 实时进度展示）。 */
    fun runBatchSendFlomo(targets: List<NoteWithDetails>) {
        if (targets.isEmpty() || sendQueue != null) return
        val webhook = settings.flomoWebhookUrl.trim()
        if (webhook.isEmpty()) {
            scope.launch {
                snackbar.showSnackbar("请先在「设置 → 数据管理 → 生态互联 → Flomo」填写 Flomo API URL")
            }
            return
        }
        scope.launch {
            var ok = 0
            var fail = 0
            var lastErr = ""
            targets.forEachIndexed { index, item ->
                sendQueue = SendQueueProgress(
                    targetLabel = "Flomo",
                    current = index + 1,
                    total = targets.size,
                    currentTitle = SearchText.displayTitle(item.note),
                )
                val res = ExternalReadingSyncService.sendNoteToFlomo(webhook, item.note, item.tags)
                if (res.isSuccess) {
                    ok++
                } else {
                    fail++
                    lastErr = res.exceptionOrNull()?.message.orEmpty()
                }
            }
            sendQueue = null
            exitMultiSelect()
            val summary = if (fail == 0) {
                "已发送 $ok 篇笔记到 Flomo"
            } else {
                "发送到 Flomo 完成：成功 $ok 篇，失败 $fail 篇${if (lastErr.isNotBlank()) "（$lastErr）" else ""}"
            }
            snackbar.showSnackbar(summary)
        }
    }

    /** 0.19.0：批量发送到 Dinox（顺序队列 + 实时进度展示）。 */
    fun runBatchSendDinox(targets: List<NoteWithDetails>, boxName: String?) {
        if (targets.isEmpty() || sendQueue != null) return
        scope.launch {
            var ok = 0
            var fail = 0
            var lastErr = ""
            targets.forEachIndexed { index, item ->
                sendQueue = SendQueueProgress(
                    targetLabel = "Dinox",
                    current = index + 1,
                    total = targets.size,
                    currentTitle = SearchText.displayTitle(item.note),
                )
                val res = dinox.sendNote(item.note.id, boxName)
                if (res.isSuccess) {
                    ok++
                } else {
                    fail++
                    lastErr = res.exceptionOrNull()?.message.orEmpty()
                }
            }
            sendQueue = null
            exitMultiSelect()
            val summary = if (fail == 0) {
                "已发送 $ok 篇笔记到 Dinox"
            } else {
                "发送到 Dinox 完成：成功 $ok 篇，失败 $fail 篇${if (lastErr.isNotBlank()) "（$lastErr）" else ""}"
            }
            snackbar.showSnackbar(summary)
        }
    }

    fun triggerPullRefresh(checkUpdate: Boolean) {
        if (isPullRefreshing) return
        scope.launch {
            isPullRefreshing = true
            try {
                val syncJob = async {
                    val latestLocal = runCatching {
                        repository.latestLocalChangeAt()
                    }.getOrDefault(0L)
                    CloudSyncCoordinator.syncIfRemoteOrLocalChanged(
                        context = context,
                        sync = sync,
                        latestLocalUpdatedAt = latestLocal,
                        forceCheckRemote = true,
                    )
                }
                val updateJob = if (checkUpdate) {
                    async { runCatching { UpdateCheck.check() }.getOrNull() }
                } else {
                    null
                }
                val syncMsg = syncJob.await()
                val updateRes = updateJob?.await()
                if (updateRes is UpdateCheckResult.Available) {
                    freshUpdate = updateRes.info
                    onUpdateAvailable(updateRes.info)
                    showUpdateDialog = true
                }
                if (!syncMsg.isNullOrBlank()) {
                    snackbar.showSnackbar(syncMsg)
                } else if (!checkUpdate) {
                    snackbar.showSnackbar("请先在「设置 → 云同步」配置 WebDAV 或 S3")
                }
            } finally {
                isPullRefreshing = false
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    WantScaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            WantTopBar(
                title = if (multiSelectMode) "已选 ${selectedIds.size} 篇" else "想记",
                navigationIcon = if (!multiSelectMode && effectiveUpdate != null) {
                    {
                        IconButton(onClick = { showUpdateDialog = true }) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1A73E8)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowUpward,
                                    contentDescription = "发现新版本 ${effectiveUpdate.versionName}",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                } else {
                    null
                },
                actions = {
                    if (multiSelectMode) {
                        WantTextButton(
                            onClick = { if (sendQueue == null) exitMultiSelect() },
                            enabled = sendQueue == null,
                        ) {
                            Text("完成")
                        }
                    } else {
                        AnimatedCloudSyncIcon(
                            syncing = isCloudSyncing,
                            onClick = { triggerPullRefresh(checkUpdate = false) },
                        )
                        IconButton(onClick = onSearch) {
                            Icon(Icons.Outlined.Search, contentDescription = "搜索")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (multiSelectMode) {
                    // 0.19.0：多选顶部控制栏（全选 / 取消全选 / 反选）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WantTextButton(
                            onClick = { vm.selectAll(filtered.map { it.note.id }) },
                            enabled = sendQueue == null,
                        ) { Text("全选") }
                        WantTextButton(
                            onClick = { vm.clearSelection() },
                            enabled = sendQueue == null,
                        ) { Text("取消全选") }
                        WantTextButton(
                            onClick = {
                                vm.invertSelection(filtered.map { it.note.id })
                            },
                            enabled = sendQueue == null,
                        ) { Text("反选") }
                    }
                } else {
                    // 0.10.0：顶部展示控件改为两个下拉框（视图模式 + 卡片盒/标签筛选），
                    // 不再是平铺的选项行。
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ViewModeDropdown(
                            selected = viewMode,
                            onSelect = { mode ->
                                scope.launch {
                                    settingsRepo.update { it.copy(homeView = mode.name) }
                                }
                            },
                        )
                        FilterDropdown(
                            filter = filter,
                            boxes = boxes,
                            tags = allTags,
                            onSelect = { vm.setFilter(it) },
                        )
                    }
                }

                syncProgressState?.let { (progress, stage) ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stage.ifBlank { "正在云同步…" },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        WantLinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (busy && busyLabel.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = busyLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                // 0.19.0：发送队列实时进度横幅
                sendQueue?.let { progress ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "正在发送到 ${progress.targetLabel}（${progress.current}/${progress.total}）",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${(progress.current * 100 / progress.total.coerceAtLeast(1))}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = progress.currentTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        WantLinearProgressIndicator(
                            progress = { progress.current.toFloat() / progress.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }


                PullToRefreshBox(
                    isRefreshing = isPullRefreshing,
                    onRefresh = { triggerPullRefresh(checkUpdate = true) },
                    indicator = {},
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    if (filtered.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = if (totalAllNotesCount == 0) {
                                    "还没有笔记。点中间的加号就可以开始写，不必先起标题。"
                                } else {
                                    "当前筛选条件下没有笔记。"
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 24.dp, vertical = 24.dp)
                                    .clickable(onClick = onCreate),
                            )
                        }
                    } else {
                        val hasMoreFromDb = if (filter == HomeFilter.All) {
                            filtered.size < totalAllNotesCount
                        } else {
                            filtered.size >= pageLimit
                        }
                        NoteCollection(
                            items = filtered,
                            links = allLinks,
                            viewMode = viewMode,
                            externalHasMore = hasMoreFromDb,
                            externalTotalCount = if (filter == HomeFilter.All) totalAllNotesCount else null,
                            onExternalLoadMore = {
                                if (!isLoadingMore) {
                                    isLoadingMore = true
                                    pageLimit += 50
                                }
                            },
                            onOpenNote = onOpenNote,
                            onLongPressNote = { id -> if (id !in pendingDeleteIds) menuNote = filtered.firstOrNull { it.note.id == id } },
                            onClickImage = { imgs, idx -> if (imgs.isNotEmpty()) galleryPreview = imgs to idx },
                            profileNickname = settings.profileNickname,
                            profileAvatarPath = settings.profileAvatarPath,
                            multiSelectMode = multiSelectMode,
                            selectedIds = selectedIds,
                            onToggleSelect = { id ->
                                if (sendQueue == null) {
                                    vm.toggleSelect(id)
                                }
                            },
                        )
                    }
                }
            }

            // 0.41.8：多选底部操作胶囊（置顶 / 星标 / 设置卡片盒 / 设置标签 / 删除 / 取消）
            if (multiSelectMode) {
                val hasSelection = selectedIds.isNotEmpty() && sendQueue == null
                val allPinned = selectedNotes.isNotEmpty() && selectedNotes.all { it.note.pinned }
                val allStarred = selectedNotes.isNotEmpty() && selectedNotes.all { it.note.starred }
                MultiSelectBottomCapsule(
                    enabled = hasSelection,
                    allPinned = allPinned,
                    allStarred = allStarred,
                    onPin = {
                        val targets = selectedNotes
                        val targetPinned = !allPinned
                        scope.launch {
                            targets.forEach { repository.setPinned(it.note.id, targetPinned) }
                            snackbar.showSnackbar(
                                if (targetPinned) "已置顶 ${targets.size} 篇笔记" else "已取消置顶 ${targets.size} 篇笔记",
                            )
                            exitMultiSelect()
                        }
                    },
                    onStar = {
                        val targets = selectedNotes
                        val targetStarred = !allStarred
                        scope.launch {
                            targets.forEach { repository.setStarred(it.note.id, targetStarred) }
                            snackbar.showSnackbar(
                                if (targetStarred) "已星标 ${targets.size} 篇笔记" else "已取消星标 ${targets.size} 篇笔记",
                            )
                            exitMultiSelect()
                        }
                    },
                    onDelete = { showBatchDeleteDialog = true },
                    onSetBox = { showBatchBoxDialog = true },
                    onSetTags = { showBatchTagDialog = true },
                    onCancel = { exitMultiSelect() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }

    /**
     * Fill-only generation for ONE field: 生成标题 fills only a blank title,
     * 生成标签 fills only a missing tag set; the other field is never touched
     * (its suggestion side is passed as empty).
     */
    fun generateField(target: NoteWithDetails, wantTitle: Boolean) {
        val id = target.note.id
        menuNote = null
        if (wantTitle && !settings.aiEnableTitle) {
            scope.launch { snackbar.showSnackbar("AI生成标题能力已关闭") }
            return
        }
        if (!wantTitle && !settings.aiEnableTag) {
            scope.launch { snackbar.showSnackbar("AI生成标签能力已关闭") }
            return
        }
        busy = true
        scope.launch {
            val message = ai.suggestTitleAndTagsForced(id).fold(
                onSuccess = { suggestion ->
                    val updated = if (wantTitle) {
                        repository.overwriteTitleAndTags(id, newTitle = suggestion.title)
                    } else {
                        repository.overwriteTitleAndTags(id, newTags = suggestion.tags)
                    }
                    when {
                        wantTitle && updated.titleFilled -> "已重新生成标题"
                        !wantTitle && updated.tagsFilled -> "已重新生成标签"
                        else -> if (wantTitle) "AI 未生成有效标题" else "AI 未生成有效标签"
                    }
                },
                onFailure = { error ->
                    error.message?.take(160)?.ifBlank { null }
                        ?: "AI 未配置或暂时不可用，请到「设置 → AI」检查"
                },
            )
            busy = false
            snackbar.showSnackbar(message)
        }
    }

    /**
     * 0.10.0 长按「自动分配卡片盒」：AI 从已存在的卡片盒里挑一个最合适的，
     * 绝不新建盒子。没有盒子或 AI 未配置时给出可操作的提示。
     */
    fun autoAssignBox(target: NoteWithDetails) {
        val id = target.note.id
        menuNote = null
        if (!settings.aiEnableBox) {
            scope.launch { snackbar.showSnackbar("AI分配卡片盒能力已关闭") }
            return
        }
        busy = true
        scope.launch {
            val message = ai.suggestExistingBox(id).fold(
                onSuccess = { boxName ->
                    repository.assignNoteToBoxByName(id, boxName)?.let { box ->
                        "已分配到卡片盒「${box.name}」"
                    } ?: "自动分配失败，请重试或手动选择"
                },
                onFailure = { error ->
                    error.message?.take(160)?.ifBlank { null }
                        ?: "AI 未配置或暂时不可用，请到「设置 → AI」检查"
                },
            )
            busy = false
            snackbar.showSnackbar(message)
        }
    }

    if (showUpdateDialog && effectiveUpdate != null) {
        WantAlertDialog(
            onDismissRequest = { showUpdateDialog = false },
            title = { Text("发现新版本 ${effectiveUpdate.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("GitHub 上的 ${effectiveUpdate.releaseName} 新于当前的 ${BuildConfig.VERSION_NAME}。要立即下载更新吗？")
                    val notesText = effectiveUpdate.releaseNotes.ifBlank { "本次更新包含功能优化与问题修复，点击下载升级即可体验。" }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                            .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "v${effectiveUpdate.versionName} 更新日志",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = notesText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(effectiveUpdate.apkUrl ?: effectiveUpdate.htmlUrl)),
                            )
                        }
                        showUpdateDialog = false
                    },
                ) { Text("下载") }
            },
            dismissButton = {
                WantTextButton(onClick = { showUpdateDialog = false }) { Text("稍后") }
            },
        )
    }

    val patternTarget = patternTargetNote
    if (patternTarget != null) {
        BoxPatternPickerDialog(
            title = "设置笔记底纹样式",
            currentPattern = patternTarget.note.backgroundPattern,
            allowFollowBox = true,
            onSelectPattern = { chosen ->
                patternTargetNote = null
                scope.launch {
                    repository.updateNoteBackgroundPattern(patternTarget.note.id, chosen)
                    val tip = when {
                        chosen.isEmpty() -> "已设为跟随卡片盒底纹"
                        chosen == BoxPatternCatalog.NOTE_FORCE_NONE -> "已设为无底纹"
                        else -> "已更新笔记底纹样式"
                    }
                    snackbar.showSnackbar(tip)
                }
            },
            onDismiss = { patternTargetNote = null },
        )
    }

    attachmentSourceNote?.let { target ->
        val summary = remember(target) {
            com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(target.note, target.blocks)
        }
        val activeHostLabel = remember { imageHost.currentConfig().activeHostSummary() }
        WantAlertDialog(
            onDismissRequest = { if (!busy) attachmentSourceNote = null },
            title = { Text("笔记附件来源") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "当前状态：${summary.state.label}（本地 ${summary.localPaths.size} 个 · 图床 ${summary.remoteUrls.size} 个）",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "当前图床：$activeHostLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (summary.state == com.davidzhu.wantnote.imagehost.NoteAttachmentSourceState.NONE) {
                        Text(
                            text = "该笔记暂未包含图片、音频、视频等附件。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        HomeMenuAction(
                            label = if (summary.localPaths.isNotEmpty()) {
                                "切换为图床（上传 ${summary.localPaths.size} 个本地附件）"
                            } else {
                                "已是图床来源"
                            },
                            enabled = !busy && summary.localPaths.isNotEmpty(),
                        ) {
                            val noteId = target.note.id
                            attachmentSourceNote = null
                            busy = true
                            busyLabel = "正在上传附件到图床…"
                            scope.launch {
                                val res = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.migrate(
                                    noteId = noteId,
                                    target = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
                                    repository = repository,
                                    media = mediaStorage,
                                    imageHost = imageHost,
                                    onProgress = { stage -> busyLabel = stage },
                                )
                                busy = false
                                busyLabel = ""
                                res.fold(
                                    onSuccess = { r ->
                                        val msg = if (r.failedCount == 0) {
                                            "已将 ${r.convertedCount} 个附件上传到图床并替换引用"
                                        } else {
                                            "图床迁移完成：成功 ${r.convertedCount} 个，失败 ${r.failedCount} 个（请检查图床设置）"
                                        }
                                        snackbar.showSnackbar(msg)
                                    },
                                    onFailure = { err ->
                                        snackbar.showSnackbar("迁移失败：${err.message ?: "请检查图床配置"}")
                                    },
                                )
                            }
                        }
                        HomeMenuAction(
                            label = if (summary.remoteUrls.isNotEmpty()) {
                                "切换为本地（下载 ${summary.remoteUrls.size} 个图床附件）"
                            } else {
                                "已是本地来源"
                            },
                            enabled = !busy && summary.remoteUrls.isNotEmpty(),
                        ) {
                            val noteId = target.note.id
                            attachmentSourceNote = null
                            busy = true
                            busyLabel = "正在下载图床附件到本地…"
                            scope.launch {
                                val res = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.migrate(
                                    noteId = noteId,
                                    target = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL,
                                    repository = repository,
                                    media = mediaStorage,
                                    imageHost = imageHost,
                                    onProgress = { stage -> busyLabel = stage },
                                )
                                busy = false
                                busyLabel = ""
                                res.fold(
                                    onSuccess = { r ->
                                        val msg = if (r.failedCount == 0) {
                                            "已将 ${r.convertedCount} 个图床附件下载到本地并替换引用"
                                        } else {
                                            "下载到本地完成：成功 ${r.convertedCount} 个，失败 ${r.failedCount} 个"
                                        }
                                        snackbar.showSnackbar(msg)
                                    },
                                    onFailure = { err ->
                                        snackbar.showSnackbar("下载失败：${err.message ?: "请检查网络"}")
                                    },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { attachmentSourceNote = null }) { Text("关闭") }
            },
        )
    }

    aiIllustrationTarget?.let { target ->
        val srcTitle = SearchText.displayTitle(target.note)
        val noteTextForPrompt = remember(target.note.id, target.note.updatedAt) {
            buildString {
                if (target.note.title.isNotBlank()) appendLine(target.note.title.trim())
                target.blocks.forEach { b ->
                    if (b.text.isNotBlank()) appendLine(b.text.trim())
                }
            }.trim().ifBlank { srcTitle }
        }
        suspend fun persistCardImage(gen: com.davidzhu.wantnote.ai.GeneratedImageResult): String {
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val localRel = mediaStorage.saveBytes(gen.bytes, gen.extension)
                val hostCfg = com.davidzhu.wantnote.imagehost.ImageHostConfigStore.load(context)
                if (hostCfg.noteAttachmentTarget == com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST &&
                    imageHost.isReady(hostCfg)
                ) {
                    val file = mediaStorage.fileFor(localRel)
                    val up = imageHost.uploadFile(file, configOverride = hostCfg)
                    up.getOrNull()?.takeIf { it.isNotBlank() }?.also {
                        mediaStorage.deleteRelative(localRel)
                    } ?: localRel
                } else {
                    localRel
                }
            }
        }
        com.davidzhu.wantnote.ui.components.AiImageGenerateDialog(
            mode = com.davidzhu.wantnote.ui.components.AiImageDialogMode.CARD_ILLUSTRATION,
            initialPrompt = noteTextForPrompt,
            noteTitleHint = srcTitle,
            onDismiss = { aiIllustrationTarget = null },
            onInsertAtTop = { gen ->
                scope.launch {
                    val finalPath = persistCardImage(gen)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val cur = repository.loadContent(target.note)
                        val updated = if (cur.isBlank()) "![AI插图]($finalPath)\n" else "![AI插图]($finalPath)\n\n$cur"
                        repository.saveMarkdown(target.note.id, target.note.title, updated)
                    }
                    aiIllustrationTarget = null
                    snackbar.showSnackbar("已将插图插入到「$srcTitle」文首")
                }
            },
            onInsertAtBottom = { gen ->
                scope.launch {
                    val finalPath = persistCardImage(gen)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val cur = repository.loadContent(target.note)
                        val updated = if (cur.isBlank()) "![AI插图]($finalPath)\n" else "${cur.trimEnd()}\n\n![AI插图]($finalPath)\n"
                        repository.saveMarkdown(target.note.id, target.note.title, updated)
                    }
                    aiIllustrationTarget = null
                    snackbar.showSnackbar("已将插图插入到「$srcTitle」文尾")
                }
            },
            onSaveAsNewNote = { gen ->
                scope.launch {
                    val finalPath = persistCardImage(gen)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val created = repository.createBlank()
                        repository.saveMarkdown(
                            noteId = created.id,
                            title = "${srcTitle} · AI插图",
                            contentMarkdown = "![AI插图]($finalPath)\n",
                        )
                    }
                    aiIllustrationTarget = null
                    snackbar.showSnackbar("已将插图保存为新笔记")
                }
            },
            onSavedToGallery = { path ->
                scope.launch { snackbar.showSnackbar("已保存到本地：$path") }
            },
        )
    }

    galleryPreview?.let { (imgs, idx) ->
        com.davidzhu.wantnote.ui.components.HomeImageGalleryDialog(
            images = imgs,
            initialIndex = idx,
            onDismiss = { galleryPreview = null },
        )
    }

    yuqueSendTarget?.let { target ->
        val srcTitle = SearchText.displayTitle(target.note)
        com.davidzhu.wantnote.ui.components.YuqueSendTargetDialog(
            noteTitle = srcTitle,
            sending = busy,
            onDismiss = { if (!busy) yuqueSendTarget = null },
            onConfirmSend = { repoId, repoName ->
                busy = true
                busyLabel = "正在发送到语雀「$repoName」…"
                scope.launch {
                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                    }
                    val res = com.davidzhu.wantnote.sync.YuqueSyncService.sendNoteToRepo(
                        context = context,
                        note = target.note,
                        contentMarkdown = md,
                        repoId = repoId,
                        repoName = repoName,
                    )
                    busy = false
                    busyLabel = ""
                    yuqueSendTarget = null
                    res.fold(
                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                        onFailure = { err -> snackbar.showSnackbar(err.message ?: "发送到语雀失败") },
                    )
                }
            },
        )
    }

    getNoteSendTarget?.let { target ->
        val srcTitle = SearchText.displayTitle(target.note)
        com.davidzhu.wantnote.ui.components.GetNoteSendTargetDialog(
            noteTitle = srcTitle,
            sending = busy,
            onDismiss = { if (!busy) getNoteSendTarget = null },
            onConfirmSend = { topicId, topicName ->
                busy = true
                busyLabel = "正在发送到得到大脑「$topicName」…"
                scope.launch {
                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                    }
                    val res = com.davidzhu.wantnote.sync.GetNoteSyncService.sendNoteToTopic(
                        context = context,
                        note = target.note,
                        contentMarkdown = md,
                        tags = target.tags,
                        topicId = topicId,
                        topicName = topicName,
                    )
                    busy = false
                    busyLabel = ""
                    getNoteSendTarget = null
                    res.fold(
                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                        onFailure = { err -> snackbar.showSnackbar(err.message ?: "发送到得到大脑失败") },
                    )
                }
            },
        )
    }

    xinzhiSendTarget?.let { target ->
        val srcTitle = SearchText.displayTitle(target.note)
        com.davidzhu.wantnote.ui.components.XinzhiSendTargetDialog(
            noteTitle = srcTitle,
            sending = busy,
            onDismiss = { if (!busy) xinzhiSendTarget = null },
            onConfirmSend = { containerId, containerTitle ->
                busy = true
                busyLabel = "正在发送到新枝「$containerTitle」…"
                scope.launch {
                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                    }
                    val res = com.davidzhu.wantnote.sync.XinzhiSyncService.sendNoteToContainer(
                        context = context,
                        note = target.note,
                        contentMarkdown = md,
                        tags = target.tags,
                        containerId = containerId,
                        containerTitle = containerTitle,
                    )
                    busy = false
                    busyLabel = ""
                    xinzhiSendTarget = null
                    res.fold(
                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                        onFailure = { err -> snackbar.showSnackbar(err.message ?: "发送到新枝失败") },
                    )
                }
            },
        )
    }

    genericSendTarget?.let { (platform, target) ->
        val srcTitle = SearchText.displayTitle(target.note)
        val boxName = boxes.firstOrNull { it.id == target.note.boxId }?.name.orEmpty()
        val tagPaths = target.tags.map { it.path }
        com.davidzhu.wantnote.ui.components.GenericEcosystemSendTargetDialog(
            platform = platform,
            noteTitle = srcTitle,
            sending = busy,
            onDismiss = { if (!busy) genericSendTarget = null },
            onConfirmSend = { spaceId, spaceName ->
                busy = true
                busyLabel = "正在发送到 ${platform.displayName}「$spaceName」…"
                scope.launch {
                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                    }
                    val res: Result<String> = when (platform) {
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.OBSIDIAN ->
                            com.davidzhu.wantnote.sync.ObsidianSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                boxName = boxName,
                                tags = tagPaths,
                                folderRelPath = spaceId,
                                folderDisplayName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.ATOMD ->
                            com.davidzhu.wantnote.sync.AtomdSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                boxName = boxName,
                                tags = tagPaths,
                                folderRelPath = spaceId,
                                folderDisplayName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.SIYUAN ->
                            com.davidzhu.wantnote.sync.SiyuanSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                notebookId = spaceId,
                                notebookName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.IMA ->
                            com.davidzhu.wantnote.sync.ImaSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                folderId = spaceId,
                                folderName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YINXIANG ->
                            com.davidzhu.wantnote.sync.YinxiangSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                notebookGuid = spaceId,
                                notebookName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.IDEASHELL ->
                            com.davidzhu.wantnote.sync.IdeashellSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                folderId = spaceId,
                                folderName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.SNAPNOTE ->
                            com.davidzhu.wantnote.sync.SnapNoteSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                tagPath = spaceId,
                                tagDisplayName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.ORCA ->
                            com.davidzhu.wantnote.sync.OrcaSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                tagPath = spaceId,
                                tagDisplayName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WPS_NOTE ->
                            com.davidzhu.wantnote.sync.WpsNoteSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                targetTagOrAll = spaceId,
                            ).map { "已发送到 WPS笔记" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YIMU_NOTE ->
                            com.davidzhu.wantnote.sync.YimuNoteSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetSpaceOrAll = spaceId,
                            ).map { "已发送到一木笔记" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.HUADAI ->
                            com.davidzhu.wantnote.sync.HuadaiSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetFolderId = spaceId,
                            ).map { "已发送到话袋" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.ONENOTE ->
                            com.davidzhu.wantnote.sync.OneNoteSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetSectionId = spaceId,
                            ).map { "已发送到 OneNote" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.GOOGLE_KEEP ->
                            com.davidzhu.wantnote.sync.GoogleKeepSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                            ).map { "已发送到 Google Keep" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.TENCENT_DOCS ->
                            com.davidzhu.wantnote.sync.TencentDocsSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetFolderId = spaceId,
                            ).map { "已发送到腾讯文档（在线文档）" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.KDOCS ->
                            com.davidzhu.wantnote.sync.KDocsSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetFolderId = spaceId,
                            ).map { "已发送到金山文档（在线文档）" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YOUDAO ->
                            com.davidzhu.wantnote.sync.YoudaoSyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                targetDirId = spaceId,
                            ).map { "已发送到有道云笔记" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.MUSES ->
                            com.davidzhu.wantnote.sync.MusesSyncService.sendSingleNote(
                                context = context,
                                note = target.note,
                                contentMarkdown = md,
                                tags = tagPaths,
                                spaceName = spaceId,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WORKFLOWY ->
                            com.davidzhu.wantnote.sync.WorkflowySyncService.pushSingleNote(
                                context = context,
                                note = target.note,
                                bodyMarkdown = md,
                                tags = tagPaths,
                                targetId = spaceId,
                            ).map { "已发送到 Workflowy「$spaceName」" }
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.FLOWUS ->
                            com.davidzhu.wantnote.sync.FlowUsSyncService.sendSingleNote(
                                context = context,
                                repository = repository,
                                note = target.note,
                                spaceId = spaceId,
                                spaceName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.MEMOS ->
                            com.davidzhu.wantnote.sync.MemosSyncService.sendSingleNote(
                                context = context,
                                repository = repository,
                                note = target.note,
                                spaceId = spaceId,
                                spaceName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.EDGEEVER ->
                            com.davidzhu.wantnote.sync.EdgeEverSyncService.sendSingleNote(
                                context = context,
                                repository = repository,
                                note = target.note,
                                spaceId = spaceId,
                                spaceName = spaceName,
                            )
                        com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.LINKO ->
                            com.davidzhu.wantnote.sync.LinkoSyncService.sendSingleNote(
                                context = context,
                                repository = repository,
                                note = target.note,
                                spaceId = spaceId,
                                spaceName = spaceName,
                            )
                    }
                    busy = false
                    busyLabel = ""
                    genericSendTarget = null
                    res.fold(
                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                        onFailure = { err -> snackbar.showSnackbar(err.message ?: "发送到 ${platform.displayName} 失败") },
                    )
                }
            },
        )
    }

    menuNote?.let { target ->
        // 0.37.9：两级分类菜单（一级仅 7 项，减少决策心智负担；点击分组进入二级子菜单）
        var activeSubMenu by remember(target.note.id) { mutableStateOf("") }
        val attInfo = remember(target) {
            com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(target.note, target.blocks)
        }
        val subMenuTitle = when (activeSubMenu) {
            "MARK" -> "快捷标记"
            "STYLE" -> "外观与附件"
            "REGEN" -> "重新生成"
            "AI" -> "AI 工具"
            "SEND" -> "发送到"
            "DELETE_CONFIRM" -> "确认删除笔记？"
            else -> SearchText.displayTitle(target.note)
        }
        HomeInWindowModalCard(
            onDismissRequest = {
                if (!busy) {
                    if (activeSubMenu.isNotEmpty()) activeSubMenu = "" else menuNote = null
                }
            },
            title = { Text(subMenuTitle, maxLines = 2) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                        .border(
                            width = 1.dp,
                            color = MiuixTheme.colorScheme.outline.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(18.dp),
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (activeSubMenu.isNotEmpty() && activeSubMenu != "DELETE_CONFIRM") {
                        HomeMenuAction("← 返回上一级", enabled = !busy) {
                            activeSubMenu = ""
                        }
                    }
                    when (activeSubMenu) {
                        "" -> {
                            HomeMenuAction("编辑笔记") {
                                menuNote = null
                                onEditNote(target.note.id)
                            }
                            HomeMenuAction("快捷标记（置顶 / 星标 / 多选） ›", enabled = !busy) {
                                activeSubMenu = "MARK"
                            }
                            HomeMenuAction("外观与附件（底纹 / 附件来源） ›", enabled = !busy) {
                                activeSubMenu = "STYLE"
                            }
                            HomeMenuAction("重新生成…（标题 / 标签 / 卡片盒） ›", enabled = !busy) {
                                activeSubMenu = "REGEN"
                            }
                            HomeMenuAction("AI 工具…（插图 / 总结 / 洞察） ›", enabled = !busy) {
                                activeSubMenu = "AI"
                            }
                            HomeMenuAction("发送到…（29 个平台） ›", enabled = !busy) {
                                activeSubMenu = "SEND"
                            }
                            HomeMenuAction("删除笔记", enabled = !busy) {
                                activeSubMenu = "DELETE_CONFIRM"
                            }
                        }

                        "MARK" -> {
                            HomeMenuAction(if (target.note.pinned) "取消置顶" else "置顶", enabled = !busy) {
                                val nextPinned = !target.note.pinned
                                val id = target.note.id
                                menuNote = null
                                scope.launch {
                                    repository.setPinned(id, nextPinned)
                                    snackbar.showSnackbar(if (nextPinned) "已置顶笔记" else "已取消置顶")
                                }
                            }
                            HomeMenuAction(if (target.note.starred) "取消星标" else "星标", enabled = !busy) {
                                val nextStarred = !target.note.starred
                                val id = target.note.id
                                menuNote = null
                                scope.launch {
                                    repository.setStarred(id, nextStarred)
                                    snackbar.showSnackbar(if (nextStarred) "已添加星标" else "已取消星标")
                                }
                            }
                            HomeMenuAction("多选", enabled = !busy) {
                                menuNote = null
                                vm.enterMultiSelect(target.note.id)
                            }
                        }

                        "STYLE" -> {
                            HomeMenuAction("设置底纹样式", enabled = !busy) {
                                menuNote = null
                                patternTargetNote = target
                            }
                            HomeMenuAction("附件来源：${attInfo.state.label}", enabled = !busy) {
                                menuNote = null
                                attachmentSourceNote = target
                            }
                        }

                        "REGEN" -> {
                            HomeMenuAction("重新生成标题", enabled = !busy) {
                                generateField(target, wantTitle = true)
                            }
                            HomeMenuAction("重新生成标签", enabled = !busy) {
                                generateField(target, wantTitle = false)
                            }
                            HomeMenuAction("重新分配卡片盒", enabled = !busy) {
                                autoAssignBox(target)
                            }
                        }

                        "AI" -> {
                            HomeMenuAction("AI 生成插图", enabled = !busy) {
                                menuNote = null
                                if (!settings.aiEnableImageGen) {
                                    scope.launch { snackbar.showSnackbar("当前AI生图能力已关闭，请到 设置-AI设置-AI能力选择 中开启") }
                                } else {
                                    aiIllustrationTarget = target
                                }
                            }
                            HomeMenuAction("AI 总结", enabled = !busy) {
                                val id = target.note.id
                                val srcTitle = SearchText.displayTitle(target.note)
                                menuNote = null
                                if (!settings.aiEnableSummary) {
                                    scope.launch { snackbar.showSnackbar("AI提炼能力已关闭") }
                                } else {
                                    busy = true
                                    busyLabel = "正在生成 AI 总结…"
                                    scope.launch {
                                        val res = ai.generateCardSummary(id)
                                        busy = false
                                        busyLabel = ""
                                        res.fold(
                                            onSuccess = { text ->
                                                aiCardResult = AiCardResult("AI 总结", id, srcTitle, text)
                                            },
                                            onFailure = { err ->
                                                snackbar.showSnackbar(err.message ?: "AI 总结生成失败，请检查 AI 设置")
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        "SEND" -> {
                            HomeMenuAction("发送到 Flomo", enabled = !busy) {
                                menuNote = null
                                busy = true
                                scope.launch {
                                    val result = ExternalReadingSyncService.sendNoteToFlomo(
                                        webhookUrl = settings.flomoWebhookUrl,
                                        note = target.note,
                                        tags = target.tags,
                                    )
                                    busy = false
                                    result.fold(
                                        onSuccess = { snackbar.showSnackbar("已发送到 Flomo") },
                                        onFailure = { error ->
                                            snackbar.showSnackbar(error.message ?: "发送到 Flomo 失败")
                                        },
                                    )
                                }
                            }
                            HomeMenuAction("发送到 Seeds", enabled = !busy) {
                                menuNote = null
                                busy = true
                                busyLabel = "正在发送到 Seeds…"
                                scope.launch {
                                    val fullMd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        repository.loadContent(target.note).ifBlank { target.note.body }
                                    }
                                    val result = ExternalReadingSyncService.sendNoteToSeeds(
                                        webhookUrl = com.davidzhu.wantnote.sync.SeedsConfigStore.load(context),
                                        note = target.note.copy(body = fullMd),
                                        tags = target.tags,
                                    )
                                    busy = false
                                    busyLabel = ""
                                    result.fold(
                                        onSuccess = { snackbar.showSnackbar("已发送到 Seeds") },
                                        onFailure = { error ->
                                            snackbar.showSnackbar(error.message ?: "发送到 Seeds 失败")
                                        },
                                    )
                                }
                            }
                            HomeMenuAction("发送到 CatNote", enabled = !busy) {
                                menuNote = null
                                busy = true
                                busyLabel = "正在发送到 CatNote…"
                                scope.launch {
                                    val fullMd = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        repository.loadContent(target.note).ifBlank { target.note.body }
                                    }
                                    val result = ExternalReadingSyncService.sendNoteToCatNote(
                                        webhookUrl = com.davidzhu.wantnote.sync.CatNoteConfigStore.load(context),
                                        note = target.note.copy(body = fullMd),
                                        tags = target.tags,
                                    )
                                    busy = false
                                    busyLabel = ""
                                    result.fold(
                                        onSuccess = { snackbar.showSnackbar("已发送到 CatNote") },
                                        onFailure = { error ->
                                            snackbar.showSnackbar(error.message ?: "发送到 CatNote 失败")
                                        },
                                    )
                                }
                            }
                            HomeMenuAction("发送到 inBox 笔记", enabled = !busy) {
                                menuNote = null
                                busy = true
                                busyLabel = "正在发送到 inBox 笔记…"
                                scope.launch {
                                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                                    }
                                    val result = com.davidzhu.wantnote.sync.InboxNoteService.sendNote(
                                        context = context,
                                        note = target.note,
                                        contentMarkdown = md,
                                        tags = target.tags,
                                    )
                                    busy = false
                                    busyLabel = ""
                                    result.fold(
                                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                                        onFailure = { error ->
                                            snackbar.showSnackbar(error.message ?: "发送到 inBox 笔记失败")
                                        },
                                    )
                                }
                            }
                            HomeMenuAction("发送到写拉松 Writeathon", enabled = !busy) {
                                menuNote = null
                                busy = true
                                busyLabel = "正在发送到写拉松 Writeathon…"
                                scope.launch {
                                    val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                                    }
                                    val result = com.davidzhu.wantnote.sync.WriteathonSyncService.sendNoteToWriteathon(
                                        context = context,
                                        note = target.note,
                                        contentMarkdown = md,
                                        tags = target.tags,
                                    )
                                    busy = false
                                    busyLabel = ""
                                    result.fold(
                                        onSuccess = { msg -> snackbar.showSnackbar(msg) },
                                        onFailure = { error ->
                                            snackbar.showSnackbar(error.message ?: "发送到写拉松失败")
                                        },
                                    )
                                }
                            }
                            HomeMenuAction("发送到语雀", enabled = !busy) {
                                menuNote = null
                                val yqCfg = com.davidzhu.wantnote.sync.YuqueConfigStore.load(context)
                                if (!yqCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 语雀」中配置 Token 并拉取知识库") }
                                } else {
                                    yuqueSendTarget = target
                                }
                            }
                            HomeMenuAction("发送到得到大脑", enabled = !busy) {
                                menuNote = null
                                val gnCfg = com.davidzhu.wantnote.sync.GetNoteConfigStore.load(context)
                                if (!gnCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 得到大脑（Get 笔记）」中配置 API Key 与 Client ID") }
                                } else {
                                    getNoteSendTarget = target
                                }
                            }
                            HomeMenuAction("发送到新枝", enabled = !busy) {
                                menuNote = null
                                val xzCfg = com.davidzhu.wantnote.sync.XinzhiConfigStore.load(context)
                                if (!xzCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 新枝」中连接 CLI AccessToken") }
                                } else {
                                    xinzhiSendTarget = target
                                }
                            }
                            HomeMenuAction("发送到 Dinox", enabled = !busy) {
                                menuNote = null
                                val attCheck = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(target.note, target.blocks)
                                if (attCheck.localPaths.isNotEmpty()) {
                                    dinoxLocalWarningTarget = target
                                } else {
                                    sendTarget = target
                                }
                            }
                            HomeMenuAction("发送到 Notion", enabled = !busy) {
                                menuNote = null
                                val ntCfg = com.davidzhu.wantnote.sync.NotionConfigStore.load(context)
                                if (!ntCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Notion」中配置 Integration Token 与总页面") }
                                } else {
                                    busy = true
                                    busyLabel = "正在发送到 Notion…"
                                    val boxName = boxes.firstOrNull { it.id == target.note.boxId }?.name.orEmpty()
                                    val tagPaths = target.tags.map { it.path }
                                    scope.launch {
                                        val md = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(target.note))
                                        }
                                        val result = com.davidzhu.wantnote.sync.NotionSyncService.sendSingleNote(
                                            context = context,
                                            note = target.note,
                                            contentMarkdown = md,
                                            boxName = boxName,
                                            tags = tagPaths,
                                        )
                                        busy = false
                                        busyLabel = ""
                                        result.fold(
                                            onSuccess = { msg -> snackbar.showSnackbar(msg) },
                                            onFailure = { error -> snackbar.showSnackbar(error.message ?: "发送到 Notion 失败") },
                                        )
                                    }
                                }
                            }
                            HomeMenuAction("发送到 Obsidian", enabled = !busy) {
                                menuNote = null
                                val obCfg = com.davidzhu.wantnote.sync.ObsidianConfigStore.load(context)
                                if (!obCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Obsidian」中选择本地仓库目录") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.OBSIDIAN to target
                                }
                            }
                            HomeMenuAction("发送到 Atomd", enabled = !busy) {
                                menuNote = null
                                val atCfg = com.davidzhu.wantnote.sync.AtomdConfigStore.load(context)
                                if (!atCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Atomd」中选择本地仓库目录") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.ATOMD to target
                                }
                            }
                            HomeMenuAction("发送到思源笔记", enabled = !busy) {
                                menuNote = null
                                val syCfg = com.davidzhu.wantnote.sync.SiyuanConfigStore.load(context)
                                if (!syCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 思源笔记」中配置地址与 API token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.SIYUAN to target
                                }
                            }
                            HomeMenuAction("发送到腾讯 IMA", enabled = !busy) {
                                menuNote = null
                                val imaCfg = com.davidzhu.wantnote.sync.ImaConfigStore.load(context)
                                if (!imaCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 腾讯 IMA」中配置 Client ID 与 API Key") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.IMA to target
                                }
                            }
                            HomeMenuAction("发送到印象笔记", enabled = !busy) {
                                menuNote = null
                                val yxCfg = com.davidzhu.wantnote.sync.YinxiangConfigStore.load(context)
                                if (!yxCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 印象笔记」中配置 Skill 授权 Token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YINXIANG to target
                                }
                            }
                            HomeMenuAction("发送到闪念贝壳", enabled = !busy) {
                                menuNote = null
                                val isCfg = com.davidzhu.wantnote.sync.IdeashellConfigStore.load(context)
                                if (!isCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 闪念贝壳」中完成授权连接") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.IDEASHELL to target
                                }
                            }
                            HomeMenuAction("发送到闪念笔记（SnapNote）", enabled = !busy) {
                                menuNote = null
                                val snCfg = com.davidzhu.wantnote.sync.SnapNoteConfigStore.load(context)
                                if (!snCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 闪念笔记（SnapNote）」中配置地址与 Token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.SNAPNOTE to target
                                }
                            }
                            HomeMenuAction("发送到 WPS笔记", enabled = !busy) {
                                menuNote = null
                                val wpsCfg = com.davidzhu.wantnote.sync.WpsNoteConfigStore.load(context)
                                if (!wpsCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → WPS笔记」中填写云端 MCP API Key") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WPS_NOTE to target
                                }
                            }
                            HomeMenuAction("发送到一木笔记", enabled = !busy) {
                                menuNote = null
                                val yimuCfg = com.davidzhu.wantnote.sync.YimuNoteConfigStore.load(context)
                                if (!yimuCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 一木笔记」中填写云端 MCP 令牌") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YIMU_NOTE to target
                                }
                            }
                            HomeMenuAction("发送到话袋", enabled = !busy) {
                                menuNote = null
                                val hdCfg = com.davidzhu.wantnote.sync.HuadaiConfigStore.load(context)
                                if (!hdCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 话袋」中填写 Open API Key") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.HUADAI to target
                                }
                            }
                            HomeMenuAction("发送到腾讯文档", enabled = !busy) {
                                menuNote = null
                                val tdCfg = com.davidzhu.wantnote.sync.TencentDocsConfigStore.load(context)
                                if (!tdCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 腾讯文档」中填写 MCP Token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.TENCENT_DOCS to target
                                }
                            }
                            HomeMenuAction("发送到金山文档", enabled = !busy) {
                                menuNote = null
                                val kdCfg = com.davidzhu.wantnote.sync.KDocsConfigStore.load(context)
                                if (!kdCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 金山文档」中填写 MCP Token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.KDOCS to target
                                }
                            }
                            HomeMenuAction("发送到有道云笔记", enabled = !busy) {
                                menuNote = null
                                val ydCfg = com.davidzhu.wantnote.sync.YoudaoConfigStore.load(context)
                                if (!ydCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 有道云笔记」中填写 API Key") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YOUDAO to target
                                }
                            }
                            HomeMenuAction("发送到缪斯记（Muses）", enabled = !busy) {
                                menuNote = null
                                val musesCfg = com.davidzhu.wantnote.sync.MusesConfigStore.load(context)
                                if (!musesCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → 缪斯记（Muses）」中填写 API 地址") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.MUSES to target
                                }
                            }
                            HomeMenuAction("发送到 Workflowy", enabled = !busy) {
                                menuNote = null
                                val wfCfg = com.davidzhu.wantnote.sync.WorkflowyConfigStore.load(context)
                                if (!wfCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Workflowy」中填写 API Key") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WORKFLOWY to target
                                }
                            }
                            HomeMenuAction("发送到 FlowUs", enabled = !busy) {
                                menuNote = null
                                val fuCfg = com.davidzhu.wantnote.sync.FlowUsConfigStore.load(context)
                                if (!fuCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → FlowUs（息流）」中填写 MCP 密钥") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.FLOWUS to target
                                }
                            }
                            HomeMenuAction("发送到 Memos", enabled = !busy) {
                                menuNote = null
                                val memosCfg = com.davidzhu.wantnote.sync.MemosConfigStore.load(context)
                                if (!memosCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Memos（自托管轻笔记）」中填写服务器地址与 Access Token") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.MEMOS to target
                                }
                            }
                            HomeMenuAction("发送到 EdgeEver", enabled = !busy) {
                                menuNote = null
                                val eeCfg = com.davidzhu.wantnote.sync.EdgeEverConfigStore.load(context)
                                if (!eeCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → EdgeEver（开源知识库）」中配置 Remote MCP") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.EDGEEVER to target
                                }
                            }
                            HomeMenuAction("发送到 Linko", enabled = !busy) {
                                menuNote = null
                                val linkoCfg = com.davidzhu.wantnote.sync.LinkoConfigStore.load(context)
                                if (!linkoCfg.isConfigured()) {
                                    scope.launch { snackbar.showSnackbar("请先在「设置 → 生态互联 → Linko（知识卡片库）」中完成浏览器一键授权登录") }
                                } else {
                                    genericSendTarget = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.LINKO to target
                                }
                            }
                        }

                        "DELETE_CONFIRM" -> {
                            Text(
                                text = "「${SearchText.displayTitle(target.note)}」及其所有内容、标签关联和笔记链接都会被永久删除，无法撤销。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            },
            dismissButton = if (activeSubMenu == "DELETE_CONFIRM") {
                {
                    WantTextButton(
                        onClick = { activeSubMenu = "" },
                        enabled = !busy,
                    ) { Text("取消") }
                }
            } else {
                null
            },
            confirmButton = {
                if (activeSubMenu == "DELETE_CONFIRM") {
                    WantTextButton(
                        onClick = {
                            val id = target.note.id
                            val title = SearchText.displayTitle(target.note)
                            pendingDeleteIds = pendingDeleteIds + id
                            menuNote = null
                            com.davidzhu.wantnote.data.NoteDeleteTaskManager.enqueueSingle(
                                repository = repository,
                                noteId = id,
                                noteTitle = title,
                            )
                        },
                        enabled = !busy,
                    ) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
                } else {
                    WantTextButton(
                        onClick = {
                            if (activeSubMenu.isNotEmpty()) activeSubMenu = "" else menuNote = null
                        },
                        enabled = !busy,
                    ) {
                        Text(if (activeSubMenu.isNotEmpty()) "返回" else "取消")
                    }
                }
            },
        )
    }

    dinoxLocalWarningTarget?.let { target ->
        val attSummary = remember(target) {
            com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(target.note, target.blocks)
        }
        WantAlertDialog(
            onDismissRequest = { if (!busy) dinoxLocalWarningTarget = null },
            title = { Text("笔记包含本地附件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "当前笔记包含 ${attSummary.localPaths.size} 个本地附件，直接发送到 Dinox 后图片/附件将无法显示。建议先转换为在线图床链接再发送。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    HomeMenuAction("转换为在线图床后再发送", enabled = !busy) {
                        val noteId = target.note.id
                        dinoxLocalWarningTarget = null
                        busy = true
                        busyLabel = "正在检查图床并上传附件…"
                        scope.launch {
                            if (!imageHost.isReady()) {
                                busy = false
                                busyLabel = ""
                                snackbar.showSnackbar("尚未配置图床，请先在「设置 → 内容管理 → 图床设置」配置图床")
                                return@launch
                            }
                            val res = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.migrate(
                                noteId = noteId,
                                target = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
                                repository = repository,
                                media = mediaStorage,
                                imageHost = imageHost,
                                onProgress = { stage -> busyLabel = stage },
                            )
                            busy = false
                            busyLabel = ""
                            res.fold(
                                onSuccess = { r ->
                                    if (r.failedCount == 0) {
                                        snackbar.showSnackbar("已转换 ${r.convertedCount} 个附件为图床链接，请选择 Dinox 卡片盒发送")
                                        sendTarget = target
                                    } else {
                                        snackbar.showSnackbar("部分附件上传失败（成功 ${r.convertedCount}，失败 ${r.failedCount}），请检查图床配置后重试")
                                    }
                                },
                                onFailure = { err ->
                                    snackbar.showSnackbar("转换图床失败：${err.message ?: "请检查图床配置"}")
                                },
                            )
                        }
                    }
                    HomeMenuAction("仍然直接发送（图片将无法显示）", enabled = !busy) {
                        dinoxLocalWarningTarget = null
                        sendTarget = target
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { dinoxLocalWarningTarget = null }) { Text("取消") }
            },
        )
    }

    sendTarget?.let { target ->
        SendToDinoxDialog(
            noteTitle = SearchText.displayTitle(target.note),
            onSend = { boxName ->
                val id = target.note.id
                sendTarget = null
                busy = true
                scope.launch {
                    val result = dinox.sendNote(id, boxName)
                    busy = false
                    result.fold(
                        onSuccess = { snackbar.showSnackbar(it) },
                        onFailure = { error ->
                            snackbar.showSnackbar(error.message ?: "发送失败，请先在数据管理里配置 Dinox")
                        },
                    )
                }
            },
            onDismiss = { if (!busy) sendTarget = null },
        )
    }

    if (showBatchDinoxDialog) {
        val targets = selectedNotes
        SendToDinoxDialog(
            noteTitle = "已选中的 ${targets.size} 篇笔记",
            onSend = { boxName ->
                showBatchDinoxDialog = false
                runBatchSendDinox(targets, boxName)
            },
            onDismiss = { showBatchDinoxDialog = false },
        )
    }

    if (showBatchBoxDialog) {
        val targets = selectedNotes
        BoxPickerDialog(
            boxes = boxes,
            currentBoxId = null,
            onPick = { box ->
                showBatchBoxDialog = false
                scope.launch {
                    targets.forEach { repository.assignNoteToBox(it.note.id, box.id) }
                    snackbar.showSnackbar("已将 ${targets.size} 篇笔记归入「${box.name}」")
                    exitMultiSelect()
                }
            },
            onCreate = { name ->
                val trimmed = name.trim()
                if (trimmed.isEmpty()) {
                    BoxCreateResult.EmptyName
                } else {
                    val created = repository.createBox(trimmed)
                    if (created == null) {
                        BoxCreateResult.DuplicateName
                    } else {
                        targets.forEach { repository.assignNoteToBox(it.note.id, created.id) }
                        snackbar.showSnackbar("已新建「${created.name}」并归入 ${targets.size} 篇笔记")
                        exitMultiSelect()
                        BoxCreateResult.Created(created)
                    }
                }
            },
            onDismiss = { showBatchBoxDialog = false },
        )
    }

    if (showBatchTagDialog) {
        val targets = selectedNotes
        val commonTagIds = remember(targets) {
            if (targets.isEmpty()) emptySet()
            else targets.map { item -> item.tags.map { it.id }.toSet() }.reduce { acc, set -> acc intersect set }
        }
        TagAddDialog(
            allTags = allTags,
            selectedIds = commonTagIds,
            onToggle = { tag ->
                scope.launch {
                    if (tag.id in commonTagIds) {
                        targets.forEach { repository.removeTagFromNote(it.note.id, tag.id) }
                        snackbar.showSnackbar("已从 ${targets.size} 篇笔记移除 #${tag.path}")
                    } else {
                        targets.forEach { repository.attachTag(it.note.id, tag.id) }
                        snackbar.showSnackbar("已为 ${targets.size} 篇笔记添加 #${tag.path}")
                    }
                }
            },
            onCreate = { path, color ->
                scope.launch {
                    val created = repository.upsertTag(path, color)
                    if (created != null) {
                        targets.forEach { repository.attachTag(it.note.id, created.id) }
                        snackbar.showSnackbar("已为 ${targets.size} 篇笔记添加 #${created.path}")
                    }
                }
            },
            onDismiss = { showBatchTagDialog = false },
        )
    }

    if (showBatchDeleteDialog) {
        val targetIds = selectedIds.toList()
        HomeInWindowModalCard(
            onDismissRequest = { showBatchDeleteDialog = false },
            title = { Text("删除选中的 ${targetIds.size} 篇笔记？") },
            text = {
                Text("选中的 ${targetIds.size} 篇笔记及其内容、标签关联和双链都会被永久删除，无法撤销。")
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        showBatchDeleteDialog = false
                        if (targetIds.isNotEmpty()) {
                            pendingDeleteIds = pendingDeleteIds + targetIds
                            exitMultiSelect()
                            com.davidzhu.wantnote.data.NoteDeleteTaskManager.enqueueBatch(
                                repository = repository,
                                noteIds = targetIds,
                            )
                        }
                    },
                ) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                WantTextButton(onClick = { showBatchDeleteDialog = false }) { Text("取消") }
            },
        )
    }

    aiCardResult?.let { res ->
        WantAlertDialog(
            onDismissRequest = { aiCardResult = null },
            title = { Text("${res.modeTitle} · ${res.sourceTitle}", maxLines = 2) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = res.content,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WantTextButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText(res.modeTitle, res.content))
                                scope.launch { snackbar.showSnackbar("已复制到剪贴板") }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("复制") }
                        WantTextButton(
                            onClick = {
                                val title = "${res.modeTitle} · ${res.sourceTitle}"
                                val body = "来源笔记：[[note:${res.sourceNoteId}]]\n\n${res.content}"
                                aiCardResult = null
                                scope.launch {
                                    val blank = repository.createBlank()
                                    repository.saveMarkdown(blank.id, title, body)
                                    snackbar.showSnackbar("已保存为新笔记「$title」（已与原笔记建立双链）")
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("保存为新笔记") }
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { aiCardResult = null }) { Text("关闭") }
            },
        )
    }

    }
}

/**
 * 0.44.0：纯同窗口 Compose 模态浮层（不创建独立 Android Dialog Window），
 * 彻底消除连续单条/批量删除笔记时高频创建销毁 native Dialog Window 与列表重组竞态导致的闪退。
 */
@Composable
private fun HomeInWindowModalCard(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val dialogShape = RoundedCornerShape(26.dp)
    val bgColor = MiuixTheme.colorScheme.surface
    BackHandler(onBack = onDismissRequest)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(50f)
            .background(Color.Black.copy(alpha = 0.46f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismissRequest,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 420.dp)
                .clip(dialogShape)
                .background(bgColor)
                .border(
                    width = 0.8.dp,
                    color = MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                    shape = dialogShape,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                if (title != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides MiuixTheme.colorScheme.onSurface,
                        ) {
                            title()
                        }
                    }
                }
                if (text != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        CompositionLocalProvider(
                            LocalContentColor provides MiuixTheme.colorScheme.onSurface,
                        ) {
                            text()
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                CompositionLocalProvider(com.davidzhu.wantnote.ui.components.LocalFillDialogButtons provides true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (dismissButton != null) {
                            Box(modifier = Modifier.weight(1f)) { dismissButton() }
                        }
                        Box(modifier = Modifier.weight(1f)) { confirmButton() }
                    }
                }
            }
        }
    }
}

/** 0.19.0：多选底部悬浮操作胶囊。 */
@Composable
private fun MultiSelectBottomCapsule(
    enabled: Boolean,
    allPinned: Boolean,
    allStarred: Boolean,
    onPin: () -> Unit,
    onStar: () -> Unit,
    onDelete: () -> Unit,
    onSetBox: () -> Unit,
    onSetTags: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(999.dp),
                role = LiquidGlassSurfaceRole.BAR,
                baseColor = MaterialTheme.colorScheme.surface,
                elevationOverride = 14.dp,
                borderWidth = 1.2.dp,
            )
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CapsuleActionItem(
            icon = Icons.Outlined.PushPin,
            label = if (allPinned) "取消置顶" else "置顶",
            enabled = enabled,
            onClick = onPin,
        )
        CapsuleActionItem(
            icon = if (allStarred) Icons.Rounded.Star else Icons.Outlined.StarBorder,
            label = if (allStarred) "取消星标" else "星标",
            enabled = enabled,
            onClick = onStar,
        )
        CapsuleActionItem(
            icon = Icons.Outlined.Folder,
            label = "设置卡片盒",
            enabled = enabled,
            onClick = onSetBox,
        )
        CapsuleActionItem(
            icon = Icons.Outlined.Label,
            label = "设置标签",
            enabled = enabled,
            onClick = onSetTags,
        )
        CapsuleActionItem(
            icon = Icons.Outlined.DeleteOutline,
            label = "删除",
            enabled = enabled,
            tint = MaterialTheme.colorScheme.error,
            onClick = onDelete,
        )
        CapsuleActionItem(
            icon = Icons.Outlined.Close,
            label = "取消",
            enabled = true,
            onClick = onCancel,
        )
    }
}

@Composable
private fun CapsuleActionItem(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val effectiveTint = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = effectiveTint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = effectiveTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun HomeMenuAction(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    WantTextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, modifier = Modifier.fillMaxWidth())
    }
}

/** 下拉触发按钮：标签 + 右侧小箭头，统一样式。 */
@Composable
private fun DropdownTrigger(label: String, onClick: () -> Unit) {
    WantTextButton(onClick = onClick) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Icon(
            Icons.Outlined.ArrowDropDown,
            contentDescription = null,
            modifier = Modifier.padding(start = 2.dp),
        )
    }
}

/** 0.10.0：视图模式下拉框（卡片/瀑布流/极简/时间戳/朋友圈）。 */
@Composable
private fun ViewModeDropdown(
    selected: HomeViewMode,
    onSelect: (HomeViewMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        DropdownTrigger(label = selected.label) { expanded = true }
        WantDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            HomeViewMode.entries.forEach { mode ->
                WantDropdownMenuItem(
                    text = { Text(mode.label) },
                    onClick = {
                        expanded = false
                        onSelect(mode)
                    },
                )
            }
        }
    }
}

/** 0.10.0：筛选下拉框——按卡片盒或标签过滤主页卡片。 */
@Composable
private fun FilterDropdown(
    filter: HomeFilter,
    boxes: List<NoteBox>,
    tags: List<Tag>,
    onSelect: (HomeFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = when (filter) {
        HomeFilter.All -> "全部笔记"
        HomeFilter.Pinned -> "置顶"
        HomeFilter.Starred -> "星标"
        HomeFilter.Unassigned -> "未分配"
        HomeFilter.WithImages -> "含图片的笔记"
        HomeFilter.WithAudio -> "含音频的笔记"
        HomeFilter.WithVideos -> "含视频的笔记"
        is HomeFilter.ByBox -> "卡片盒：${boxes.firstOrNull { it.id == filter.boxId }?.name ?: "…"}"
        is HomeFilter.ByTag -> "#${tags.firstOrNull { it.id == filter.tagId }?.path ?: "…"}"
    }
    Box {
        DropdownTrigger(label = label) { expanded = true }
        WantDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            WantDropdownMenuItem(
                text = { Text("全部笔记") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.All)
                },
            )
            WantDropdownMenuItem(
                text = { Text("置顶") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.Pinned)
                },
            )
            WantDropdownMenuItem(
                text = { Text("星标") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.Starred)
                },
            )
            WantDropdownMenuItem(
                text = { Text("未分配（无卡片盒）") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.Unassigned)
                },
            )
            WantDropdownMenuItem(
                text = { Text("含图片的笔记") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.WithImages)
                },
            )
            WantDropdownMenuItem(
                text = { Text("含音频的笔记") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.WithAudio)
                },
            )
            WantDropdownMenuItem(
                text = { Text("含视频的笔记") },
                onClick = {
                    expanded = false
                    onSelect(HomeFilter.WithVideos)
                },
            )
            if (boxes.isNotEmpty()) {
                boxes.forEach { box ->
                    WantDropdownMenuItem(
                        text = { Text("卡片盒：${box.name}") },
                        onClick = {
                            expanded = false
                            onSelect(HomeFilter.ByBox(box.id))
                        },
                    )
                }
            }
            if (tags.isNotEmpty()) {
                tags.forEach { tag ->
                    WantDropdownMenuItem(
                        text = { Text("#${tag.path}") },
                        onClick = {
                            expanded = false
                            onSelect(HomeFilter.ByTag(tag.id))
                        },
                    )
                }
            }
        }
    }
}

/**
 * 0.12.0「发送到Dinox」对话框：
 * - 有本地缓存时立刻展示卡片盒下拉列表，不阻塞操作；
 * - 缓存超过两小时则先展示缓存，同时通过轻量 `GET /api/openapi/zettelboxes` 后台刷新；
 * - 缓存为空且轻量请求进行中仅显示短加载态，完成后立即呈现列表或短错误；
 * - 失败且缓存为空时立刻展示不含敏感信息的短错误与「重试」，重开弹窗不自动陷入阻塞循环；
 * - 失败且有缓存时保留上次缓存并展示短错误与可选「重试」。
 */
@Composable
private fun SendToDinoxDialog(
    noteTitle: String,
    onSend: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val dinox = LocalDinox.current
    val scope = rememberCoroutineScope()
    val observedBoxes by dinox.observeCachedBoxes().collectAsStateWithLifecycle(initialValue = null)
    val refreshState by dinox.boxRefreshState.collectAsStateWithLifecycle()
    var snapshotBoxes by remember { mutableStateOf<List<String>>(emptyList()) }
    var cacheChecked by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }

    val displayBoxes = observedBoxes ?: snapshotBoxes

    fun requestBoxes(forceRetry: Boolean) {
        scope.launch {
            dinox.ensureBoxesForPicker(forceRetry = forceRetry)
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        val state = dinox.getBoxCacheState()
        snapshotBoxes = state.names
        cacheChecked = true
        dinox.ensureBoxesForPicker(forceRetry = false)
    }

    val pickerReady = cacheChecked && (displayBoxes.isNotEmpty() || (!refreshState.refreshing && refreshState.lastError == null))

    WantAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发送到Dinox", maxLines = 1) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "「$noteTitle」将按 Markdown 发送到 Dinox。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    displayBoxes.isEmpty() && (!cacheChecked || refreshState.refreshing) -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WantCircularProgressIndicator(
                                modifier = Modifier.padding(end = 10.dp).size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Text("正在获取卡片盒…")
                        }
                    }
                    displayBoxes.isEmpty() && refreshState.lastError != null -> {
                        Text(refreshState.lastError.orEmpty(), color = MaterialTheme.colorScheme.error)
                        WantTextButton(onClick = { requestBoxes(forceRetry = true) }) {
                            Text("重试")
                        }
                    }
                    else -> {
                        Box {
                            WantTextButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    when {
                                        selected == null -> "选择目标卡片盒"
                                        selected.isNullOrEmpty() -> "不放入卡片盒"
                                        else -> "卡片盒：$selected"
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
                            }
                            WantDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                WantDropdownMenuItem(
                                    text = { Text("不放入卡片盒") },
                                    onClick = {
                                        selected = ""
                                        menuOpen = false
                                    },
                                )
                                displayBoxes.forEach { name ->
                                    WantDropdownMenuItem(
                                        text = { Text(name) },
                                        onClick = {
                                            selected = name
                                            menuOpen = false
                                        },
                                    )
                                }
                            }
                        }
                        if (refreshState.refreshing) {
                            Text(
                                "正在后台更新 Dinox 卡片盒列表…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (refreshState.lastError != null && displayBoxes.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "更新失败：${refreshState.lastError.orEmpty()}（已保留上次缓存）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f),
                                )
                                WantTextButton(onClick = { requestBoxes(forceRetry = true) }) {
                                    Text("重试")
                                }
                            }
                        }
                        if (displayBoxes.isEmpty() && !refreshState.refreshing) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Dinox 里还没有卡片盒；可直接发送（不放入卡片盒）。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                WantTextButton(onClick = { requestBoxes(forceRetry = true) }) {
                                    Text("刷新")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            WantTextButton(
                onClick = {
                    val chosen = selected ?: return@WantTextButton
                    sending = true
                    onSend(chosen.takeIf { it.isNotBlank() })
                },
                enabled = !sending && pickerReady && selected != null,
            ) { Text(if (sending) "发送中…" else "发送") }
        },
        dismissButton = {
            WantTextButton(onClick = onDismiss, enabled = !sending) { Text("取消") }
        },
    )
}
