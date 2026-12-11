package com.davidzhu.wantnote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import com.davidzhu.wantnote.data.LiquidGlassSurfaceRole
import com.davidzhu.wantnote.ui.components.liquidGlassSurface
import androidx.compose.material.icons.Icons
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.transfer.LocalFileImportService
import com.davidzhu.wantnote.ui.components.AudioRecorderDialog
import com.davidzhu.wantnote.ui.components.WebClipperDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Settings
import com.davidzhu.wantnote.ui.components.WantFab
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantNavigationBar
import com.davidzhu.wantnote.ui.components.WantNavigationBarItem
import com.davidzhu.wantnote.ui.components.WantScaffold
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.davidzhu.wantnote.update.UpdateCheck
import com.davidzhu.wantnote.update.UpdateCheckResult
import com.davidzhu.wantnote.update.UpdateInfo
import com.davidzhu.wantnote.sync.AutoCloudSyncStore
import com.davidzhu.wantnote.sync.CloudSyncCoordinator
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.davidzhu.wantnote.data.EditorMode
import com.davidzhu.wantnote.ui.calendar.CalendarScreen
import com.davidzhu.wantnote.ui.editor.EditorScreen
import com.davidzhu.wantnote.ui.editor.NoteDetailScreen
import com.davidzhu.wantnote.ui.home.HomeScreen
import com.davidzhu.wantnote.ui.insights.InsightsScreen
import com.davidzhu.wantnote.ui.migration.MigrationGate
import com.davidzhu.wantnote.ui.search.SearchScreen
import com.davidzhu.wantnote.ui.settings.AboutScreen
import com.davidzhu.wantnote.ui.settings.AccountSettingsScreen
import com.davidzhu.wantnote.ui.settings.StatsScreen
import com.davidzhu.wantnote.ui.settings.AiSettingsScreen
import com.davidzhu.wantnote.ui.settings.AttachmentSettingsScreen
import com.davidzhu.wantnote.ui.settings.BackupSyncScreen
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.text.style.TextOverflow
import com.davidzhu.wantnote.MainActivity
import com.davidzhu.wantnote.transfer.ClipperEnqueueResult
import com.davidzhu.wantnote.transfer.ClipperQueueState
import com.davidzhu.wantnote.transfer.ClipperSettingsStore
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalWindowInfo
import com.davidzhu.wantnote.transfer.WebClipperHistoryStore
import com.davidzhu.wantnote.transfer.WebClipperService
import com.davidzhu.wantnote.sync.EcosystemSyncTaskRecord
import com.davidzhu.wantnote.data.NoteDeleteTaskManager
import com.davidzhu.wantnote.data.NoteDeleteTaskState
import com.davidzhu.wantnote.sync.EcosystemTaskManager
import com.davidzhu.wantnote.sync.EcosystemTaskStatus
import com.davidzhu.wantnote.transfer.WebClipperTaskQueue
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.settings.BoxManagementScreen
import com.davidzhu.wantnote.ui.settings.ClipperSettingsScreen
import com.davidzhu.wantnote.ui.settings.ImageHostSettingsScreen
import com.davidzhu.wantnote.ui.settings.EditorSettingsScreen
import com.davidzhu.wantnote.ui.settings.GeneralSettingsScreen
import com.davidzhu.wantnote.ui.settings.EcosystemSettingsScreen
import com.davidzhu.wantnote.ui.settings.ImportExportScreen
import com.davidzhu.wantnote.ui.settings.SettingsScreen
import com.davidzhu.wantnote.ui.settings.TagManagementScreen
import kotlinx.coroutines.launch

private enum class MainTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
) {
    Home("home", "主页", Icons.Outlined.Home),
    Calendar("calendar", "日历", Icons.Outlined.CalendarMonth),
    Insights("insights", "洞察", Icons.Outlined.Insights),
    Settings("settings", "设置", Icons.Outlined.Settings),
}

@Composable
fun WantNoteApp(
    pendingShortcutAction: String? = null,
    onConsumeShortcutAction: () -> Unit = {},
) {
    val nav = rememberNavController()
    val notes = LocalNotes.current
    val settingsRepo = LocalSettings.current
    val scope = rememberCoroutineScope()
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var coldStartChecked by remember { mutableStateOf(false) }
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showBar = currentRoute in setOf("home", "calendar", "insights", "settings")

    // 0.9.0 强制迁移闸门：待迁移笔记 > 0 时先迁移，再进主界面。
    var migrationGate by remember { mutableStateOf(true) }
    if (migrationGate) {
        MigrationGate(onDone = { migrationGate = false })
        return
    }

    // 0.17.0：每次冷启动自动检查一次更新（仅当「自动检查更新」勾选开启时），
    // 有新版本时不弹窗，仅在主页左上角显示蓝色向上箭头圆圈图标。
    LaunchedEffect(Unit) {
        com.davidzhu.wantnote.data.LegacyTranscriptMigrationCoordinator.runIfNeeded(notes)
        if (!coldStartChecked) {
            coldStartChecked = true
            val currentSettings = runCatching { settingsRepo.get() }.getOrNull()
            if (currentSettings == null || currentSettings.autoCheckUpdate) {
                val res = runCatching { UpdateCheck.check() }.getOrNull()
                if (res is UpdateCheckResult.Available) {
                    availableUpdate = res.info
                }
            }
        }
    }

    fun openDetail(id: String) {
        nav.navigate("note/$id")
    }

    fun openEditor(id: String, mode: EditorMode = EditorMode.WYSIWYG) {
        nav.navigate("editor/$id?mode=${mode.name}")
    }

    val context = LocalContext.current
    // 0.38.4：冷启动后按需后台迁移历史音视频笔记内嵌转录内容到「转录&笔记」Tab
    val legacyTranscriptState by com.davidzhu.wantnote.data.LegacyTranscriptMigrationCoordinator.state.collectAsStateWithLifecycle()
    LaunchedEffect(legacyTranscriptState.lastResultId) {
        val msg = legacyTranscriptState.lastResultMessage
        if (legacyTranscriptState.lastResultId > 0L && !msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val sync = LocalSync.current
    val allNotesForAutoSync by notes.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val latestDeletedAtForAutoSync by notes.observeLatestDeletedAt().collectAsStateWithLifecycle(initialValue = 0L)
    val latestLocalUpdatedAt = remember(allNotesForAutoSync, latestDeletedAtForAutoSync) {
        maxOf(
            allNotesForAutoSync.maxOfOrNull { it.updatedAt } ?: 0L,
            latestDeletedAtForAutoSync ?: 0L,
        )
    }
    var baselineLocalUpdatedAt by remember { mutableStateOf<Long?>(null) }

    // 0.25.5：启动时应用定时云同步调度，并在开启「变更检测自动同步」时主动检测云端变更自动下载。
    LaunchedEffect(Unit) {
        val autoStore = AutoCloudSyncStore(context)
        val cfg = autoStore.load()
        CloudSyncCoordinator.applySchedule(context, cfg)
        if (cfg.changeSyncEnabled) {
            val localLatest = runCatching { notes.latestLocalChangeAt() }.getOrDefault(0L)
            CloudSyncCoordinator.syncIfRemoteOrLocalChanged(
                context = context,
                sync = sync,
                latestLocalUpdatedAt = localLatest,
                forceCheckRemote = true,
            )
        }
    }

    // 0.25.5：监听本地笔记变更（防抖 5 秒），若开启「变更检测自动同步」则自动上传。
    LaunchedEffect(latestLocalUpdatedAt) {
        if (latestLocalUpdatedAt <= 0L) return@LaunchedEffect
        val prev = baselineLocalUpdatedAt
        if (prev == null) {
            baselineLocalUpdatedAt = latestLocalUpdatedAt
            return@LaunchedEffect
        }
        if (latestLocalUpdatedAt > prev) {
            baselineLocalUpdatedAt = latestLocalUpdatedAt
            delay(5_000L)
            CloudSyncCoordinator.autoUploadOnLocalChange(
                context = context,
                sync = sync,
                latestLocalUpdatedAt = latestLocalUpdatedAt,
            )
        }
    }
    val media = LocalMedia.current
    val boxes by notes.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    var creatingNote by remember { mutableStateOf(false) }
    val clipperSettings by ClipperSettingsStore.observe(context).collectAsStateWithLifecycle()
    val clipperQueueState by WebClipperTaskQueue.state.collectAsStateWithLifecycle()
    val ecosystemTasks by EcosystemTaskManager.observe(context).collectAsStateWithLifecycle()
    val runningEcosystemTasks = remember(ecosystemTasks) {
        ecosystemTasks.filter { it.status == EcosystemTaskStatus.RUNNING }
    }
    val lastEcosystemNotice by EcosystemTaskManager.lastFinishedNotice.collectAsStateWithLifecycle()
    var plusMenuOpen by remember { mutableStateOf(false) }
    var recorderDialogOpen by remember { mutableStateOf(false) }
    var clipperDialogOpen by remember { mutableStateOf(false) }
    var autoClipPromptUrl by remember { mutableStateOf<String?>(null) }
    var handledClipperResultId by remember { mutableStateOf(0L) }
    var handledEcosystemNoticeId by remember { mutableStateOf(0L) }
    val historyStore = remember(context) { WebClipperHistoryStore(context) }
    val windowInfo = LocalWindowInfo.current
    var clipboardChangeTick by remember { mutableStateOf(0) }

    // 0.29.1：前台监听剪贴板变化 + 窗口重新获得焦点时自动检测支持剪藏的链接
    DisposableEffect(context, clipperSettings.enabled, clipperSettings.autoWatchClipboard) {
        if (!clipperSettings.enabled || !clipperSettings.autoWatchClipboard) {
            onDispose { }
        } else {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                clipboardChangeTick += 1
            }
            runCatching { cm?.addPrimaryClipChangedListener(listener) }
            onDispose {
                runCatching { cm?.removePrimaryClipChangedListener(listener) }
            }
        }
    }

    LaunchedEffect(
        windowInfo.isWindowFocused,
        clipboardChangeTick,
        clipperSettings.enabled,
        clipperSettings.autoWatchClipboard,
    ) {
        if (!windowInfo.isWindowFocused || !clipperSettings.enabled || !clipperSettings.autoWatchClipboard || clipperDialogOpen) {
            return@LaunchedEffect
        }
        // 稍作延迟以确保系统剪贴板在窗口获焦后可读
        delay(200L)
        if (clipperDialogOpen) return@LaunchedEffect
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = runCatching {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()
        val candidate = WebClipperService.extractUrls(clipText)
            .firstOrNull { historyStore.shouldPromptClipboard(it) }
        if (candidate != null) {
            // 0.29.2：一经触发即刻标记该链接已提示，确保无论用户点击取消、后台剪藏、开始后台剪藏或其他按钮都只弹一次
            historyStore.markDismissed(candidate)
            autoClipPromptUrl = candidate
            clipperDialogOpen = true
        }
    }

    LaunchedEffect(clipperQueueState.lastResultId) {
        val id = clipperQueueState.lastResultId
        val msg = clipperQueueState.lastResultMessage
        if (id > 0L && id != handledClipperResultId && !msg.isNullOrBlank()) {
            handledClipperResultId = id
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(lastEcosystemNotice?.eventId) {
        val notice = lastEcosystemNotice ?: return@LaunchedEffect
        if (notice.eventId > 0L && notice.eventId != handledEcosystemNoticeId && notice.message.isNotBlank()) {
            handledEcosystemNoticeId = notice.eventId
            Toast.makeText(context, notice.message, Toast.LENGTH_LONG).show()
        }
    }

    fun createAndOpen() {
        if (creatingNote) return
        creatingNote = true
        scope.launch {
            try {
                val note = notes.createBlank()
                openEditor(note.id, EditorMode.WYSIWYG)
            } finally {
                creatingNote = false
            }
        }
    }

    // 0.29.0：响应桌面长按 App Shortcuts（速记 / 剪藏 / 录音）
    LaunchedEffect(pendingShortcutAction) {
        val action = pendingShortcutAction ?: return@LaunchedEffect
        onConsumeShortcutAction()
        plusMenuOpen = false
        when (action) {
            MainActivity.SHORTCUT_QUICK_NOTE -> createAndOpen()
            MainActivity.SHORTCUT_WEB_CLIP -> {
                if (clipperSettings.enabled) {
                    clipperDialogOpen = true
                } else {
                    Toast.makeText(context, "剪藏功能已在设置中关闭", Toast.LENGTH_SHORT).show()
                }
            }
            MainActivity.SHORTCUT_RECORD_AUDIO -> recorderDialogOpen = true
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val imported = withContext(Dispatchers.IO) {
                    LocalFileImportService.importFromUri(context, media, uri)
                }
                val note = notes.createBlank()
                notes.saveMarkdown(note.id, imported.noteTitle, imported.noteMarkdown)
                openDetail(note.id)
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    "上传本地文件失败：${err.message ?: err.javaClass.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    WantScaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBar) {
                WantNoteBottomBar(
                    currentRoute = currentRoute,
                    onTab = { route ->
                        plusMenuOpen = false
                        nav.navigate(route) {
                            popUpTo(nav.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onPlus = {
                        if (plusMenuOpen) {
                            plusMenuOpen = false
                        } else {
                            createAndOpen()
                        }
                    },
                    onPlusLongPress = { plusMenuOpen = !plusMenuOpen },
                )
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = padding.calculateBottomPadding()),
        ) {
        NavHost(
            navController = nav,
            startDestination = "home",
            modifier = Modifier.fillMaxSize(),
        ) {
            composable("home") {
                HomeScreen(
                    onOpenNote = { openDetail(it) },
                    onEditNote = { openEditor(it, EditorMode.WYSIWYG) },
                    onSearch = { nav.navigate("search") },
                    onCreate = { createAndOpen() },
                    availableUpdate = availableUpdate,
                    onUpdateAvailable = { availableUpdate = it },
                )
            }
            composable("calendar") {
                CalendarScreen(onOpenNote = { openDetail(it) })
            }
            composable("insights") {
                InsightsScreen(
                    onOpenNote = { openDetail(it) },
                    onOpenAiSettings = { nav.navigate("settings/ai") },
                )
            }
            composable("settings") {
                SettingsScreen(onOpen = { nav.navigate(it) })
            }
            composable("settings/account") {
                AccountSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/stats") {
                StatsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/general") {
                GeneralSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/editor") {
                EditorSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/boxes") {
                BoxManagementScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/tags") {
                TagManagementScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/attachments") {
                AttachmentSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/clipper") {
                ClipperSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/imagehost") {
                ImageHostSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/sync") {
                BackupSyncScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/importexport") {
                ImportExportScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/ecosystem") {
                EcosystemSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/ai") {
                AiSettingsScreen(onBack = { nav.popBackStack() })
            }
            composable("settings/about") {
                AboutScreen(
                    onBack = { nav.popBackStack() },
                    onUpdateStatus = { info -> availableUpdate = info },
                )
            }
            composable(
                route = "note/{noteId}",
                arguments = listOf(navArgument("noteId") { type = NavType.StringType }),
            ) { entry ->
                val noteId = entry.arguments?.getString("noteId") ?: return@composable
                NoteDetailScreen(
                    noteId = noteId,
                    onBack = { nav.popBackStack() },
                    onEdit = { mode -> openEditor(noteId, mode) },
                    onOpenNote = { targetId -> openDetail(targetId) },
                )
            }
            composable(
                route = "editor/{noteId}?mode={mode}",
                arguments = listOf(
                    navArgument("noteId") { type = NavType.StringType },
                    navArgument("mode") {
                        type = NavType.StringType
                        defaultValue = EditorMode.WYSIWYG.name
                    },
                ),
            ) { entry ->
                val noteId = entry.arguments?.getString("noteId") ?: return@composable
                val initialMode = EditorMode.fromStorage(entry.arguments?.getString("mode"))
                EditorScreen(
                    noteId = noteId,
                    initialMode = initialMode,
                    onBack = { deletedBlank ->
                        if (deletedBlank) {
                            // 空笔记返回时直接安全回到主页，避免回退到已删除详情页或退出应用。
                            if (!nav.popBackStack(MainTab.Home.route, inclusive = false)) {
                                nav.navigate(MainTab.Home.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        } else {
                            val hasPrev = nav.previousBackStackEntry != null
                            if (!hasPrev || !nav.popBackStack()) {
                                nav.navigate(MainTab.Home.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        }
                    },
                )
            }
            composable("search") {
                SearchScreen(
                    onOpenNote = { openDetail(it) },
                    onBack = { nav.popBackStack() },
                )
            }
        }

        // 0.24.1：长按底部「+」弹出的 4 按钮悬浮快捷栏（位于底部胶囊上方，不隐藏底部胶囊）。
        AnimatedVisibility(
            visible = plusMenuOpen && showBar,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.18f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { plusMenuOpen = false },
                    ),
            )
        }
        AnimatedVisibility(
            visible = plusMenuOpen && showBar,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            QuickCreateActionBar(
                showWebClip = clipperSettings.enabled,
                onQuickNote = {
                    plusMenuOpen = false
                    createAndOpen()
                },
                onRecordAudio = {
                    plusMenuOpen = false
                    recorderDialogOpen = true
                },
                onWebClip = {
                    plusMenuOpen = false
                    clipperDialogOpen = true
                },
                onUploadFile = {
                    plusMenuOpen = false
                    filePickerLauncher.launch(LocalFileImportService.PICKER_MIME_TYPES)
                },
            )
        }

        // 0.29.0 & 0.38.4：前台全局后台任务进度悬浮条（后台剪藏 / 历史转录迁移）
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AnimatedVisibility(
                visible = legacyTranscriptState.isRunning,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
            ) {
                LegacyTranscriptMigrationBanner(state = legacyTranscriptState)
            }
            AnimatedVisibility(
                visible = clipperQueueState.isRunning,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
            ) {
                ClipperQueueProgressBanner(state = clipperQueueState)
            }
            AnimatedVisibility(
                visible = runningEcosystemTasks.isNotEmpty(),
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
            ) {
                EcosystemGlobalProgressBanner(
                    runningTasks = runningEcosystemTasks,
                    onClick = {
                        if (currentRoute != "settings/ecosystem") {
                            nav.navigate("settings/ecosystem") {
                                launchSingleTop = true
                            }
                        }
                    },
                )
            }
            // 0.43.3：将删除状态订阅完全隔离到子组件，避免单删/批删触发 WantNoteApp 根节点重组
            DeleteTaskOverlayHost()
        }
        }
    }

    val showOnboarding by com.davidzhu.wantnote.ui.onboarding.OnboardingStore.observeShouldShow(context).collectAsStateWithLifecycle()
    if (showOnboarding) {
        com.davidzhu.wantnote.ui.onboarding.OnboardingDialog(
            onFinish = { com.davidzhu.wantnote.ui.onboarding.OnboardingStore.markCompleted(context) },
        )
    }

    if (recorderDialogOpen) {
        AudioRecorderDialog(
            onDismiss = { recorderDialogOpen = false },
            onRecorded = { relPath ->
                recorderDialogOpen = false
                scope.launch {
                    val (title, markdown) = LocalFileImportService.buildAudioRecordingNote(relPath)
                    val note = notes.createBlank()
                    notes.saveMarkdown(note.id, title, markdown)
                    openDetail(note.id)
                }
            },
        )
    }

    if (clipperDialogOpen) {
        WebClipperDialog(
            boxes = boxes,
            initialPromptUrl = autoClipPromptUrl,
            onDismiss = {
                clipperDialogOpen = false
                autoClipPromptUrl = null
            },
            onSubmitAsync = { rawInput, targetBoxName, targetBoxId ->
                when (
                    val res = WebClipperTaskQueue.enqueue(
                        context = context,
                        rawInput = rawInput,
                        targetBoxName = targetBoxName,
                        targetBoxId = targetBoxId,
                        notes = notes,
                        media = media,
                    )
                ) {
                    is ClipperEnqueueResult.Accepted -> {
                        clipperDialogOpen = false
                        autoClipPromptUrl = null
                        val tip = if (res.hasCollectionUrl) {
                            "已提交小宇宙合集，正在后台解析并排队剪藏，无需等待"
                        } else if (res.initialCount > 1) {
                            "已将 ${res.initialCount} 条链接加入后台剪藏队列，无需等待"
                        } else {
                            "已开始后台剪藏，可切出去做其他事情"
                        }
                        Toast.makeText(context, tip, Toast.LENGTH_SHORT).show()
                        null
                    }
                    ClipperEnqueueResult.Disabled -> "剪藏总开关已关闭，请先在「设置 - 剪藏管理」中开启"
                    ClipperEnqueueResult.InvalidUrl -> "请输入有效的网页链接（以 http:// 或 https:// 开头）"
                }
            },
        )
    }
}

@Composable
private fun ClipperQueueProgressBanner(state: ClipperQueueState) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(16.dp),
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = MaterialTheme.colorScheme.surface,
                elevationOverride = 10.dp,
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ContentCut,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = state.stageLabel.ifBlank { "正在后台剪藏…" },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.totalCount > 0) {
                Text(
                    text = "${state.completedCount}/${state.totalCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (state.totalCount > 1) {
            WantLinearProgressIndicator(
                progress = { (state.completedCount.toFloat() / state.totalCount.toFloat()).coerceIn(0.05f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * 0.41.2：生态互联后台任务全局悬浮进度 Toast（参考剪藏进度条样式，跨页面实时悬浮显示）。
 */
@Composable
private fun EcosystemGlobalProgressBanner(
    runningTasks: List<EcosystemSyncTaskRecord>,
    onClick: () -> Unit,
) {
    val active = runningTasks.firstOrNull() ?: return
    val pct = (active.progress * 100f).toInt().coerceIn(1, 99)
    val extraSuffix = if (runningTasks.size > 1) " 等 ${runningTasks.size} 项任务" else ""
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .liquidGlassSurface(
                shape = RoundedCornerShape(16.dp),
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = MaterialTheme.colorScheme.surface,
                elevationOverride = 10.dp,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Sync,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "${active.platformLabel} · ${active.title}$extraSuffix",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
        if (active.stageMessage.isNotBlank()) {
            Text(
                text = active.stageMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WantLinearProgressIndicator(
            progress = { active.progress.coerceIn(0.04f, 0.99f) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 0.43.3：隔离的删除任务状态宿主——独立订阅 [NoteDeleteTaskManager.state]，
 * 彻底避免删除状态变更引起 [WantNoteApp] 根节点及首页列表重组。
 */
@Composable
private fun DeleteTaskOverlayHost() {
    val context = LocalContext.current
    val deleteTaskState by NoteDeleteTaskManager.state.collectAsStateWithLifecycle()
    var handledDeleteResultId by remember { mutableStateOf(0L) }
    var activeToast by remember { mutableStateOf<Toast?>(null) }
    LaunchedEffect(deleteTaskState.lastResultId) {
        val id = deleteTaskState.lastResultId
        val msg = deleteTaskState.lastResultMessage
        if (id > 0L && id != handledDeleteResultId && !msg.isNullOrBlank()) {
            handledDeleteResultId = id
            runCatching {
                activeToast?.cancel()
                val toast = Toast.makeText(context.applicationContext, msg, Toast.LENGTH_SHORT)
                activeToast = toast
                toast.show()
            }
        }
    }
    if (deleteTaskState.isRunning && deleteTaskState.showBanner) {
        NoteDeleteGlobalProgressBanner(state = deleteTaskState)
    }
}

/**
 * 0.41.4：笔记删除（单条/批量）全局悬浮进度 Toast（参考剪藏进度条样式，跨页面实时悬浮显示）。
 */
@Composable
private fun NoteDeleteGlobalProgressBanner(state: NoteDeleteTaskState) {
    val safeTotal = state.total.coerceAtLeast(1)
    val pct = (state.current * 100 / safeTotal).coerceIn(0, 100)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = state.stageLabel.ifBlank { "正在后台删除笔记…" },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.total > 1) {
                Text(
                    text = "${state.current}/${state.total} · $pct%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        val fraction = if (state.total > 1) {
            (state.current.toFloat() / safeTotal.toFloat()).coerceIn(0.06f, 1f)
        } else {
            0.55f
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.error),
            )
        }
    }
}

@Composable
private fun QuickCreateActionBar(
    showWebClip: Boolean,
    onQuickNote: () -> Unit,
    onRecordAudio: () -> Unit,
    onWebClip: () -> Unit,
    onUploadFile: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(24.dp),
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = MaterialTheme.colorScheme.surface,
                elevationOverride = 14.dp,
            )
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuickCreateActionItem(
            icon = Icons.Outlined.Edit,
            label = "速记",
            onClick = onQuickNote,
            modifier = Modifier.weight(1f),
        )
        QuickCreateActionItem(
            icon = Icons.Outlined.Mic,
            label = "录音",
            onClick = onRecordAudio,
            modifier = Modifier.weight(1f),
        )
        if (showWebClip) {
            QuickCreateActionItem(
                icon = Icons.Outlined.ContentCut,
                label = "剪藏",
                onClick = onWebClip,
                modifier = Modifier.weight(1f),
            )
        }
        QuickCreateActionItem(
            icon = Icons.Outlined.FileUpload,
            label = "上传文件",
            onClick = onUploadFile,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuickCreateActionItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun WantNoteBottomBar(
    currentRoute: String?,
    onTab: (String) -> Unit,
    onPlus: () -> Unit,
    onPlusLongPress: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
    WantNavigationBar(
        containerColor = Color.Transparent,
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(26.dp),
                role = LiquidGlassSurfaceRole.BAR,
                baseColor = MaterialTheme.colorScheme.surface,
            ),
    ) {
        WantNavigationBarItem(
            selected = currentRoute == MainTab.Home.route,
            onClick = { onTab(MainTab.Home.route) },
            icon = MainTab.Home.icon,
            label = MainTab.Home.label,
        )
        WantNavigationBarItem(
            selected = currentRoute == MainTab.Calendar.route,
            onClick = { onTab(MainTab.Calendar.route) },
            icon = MainTab.Calendar.icon,
            label = MainTab.Calendar.label,
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            WantFab(
                onClick = onPlus,
                onLongClick = onPlusLongPress,
                modifier = Modifier.size(50.dp),
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = "新建笔记（长按展开快捷菜单）",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(28.dp),
                )
            }

        }
        WantNavigationBarItem(
            selected = currentRoute == MainTab.Insights.route,
            onClick = { onTab(MainTab.Insights.route) },
            icon = MainTab.Insights.icon,
            label = MainTab.Insights.label,
        )
        WantNavigationBarItem(
            selected = currentRoute == MainTab.Settings.route,
            onClick = { onTab(MainTab.Settings.route) },
            icon = MainTab.Settings.icon,
            label = MainTab.Settings.label,
        )
    }
    }
}


@Composable
private fun LegacyTranscriptMigrationBanner(
    state: com.davidzhu.wantnote.data.LegacyTranscriptMigrationState,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(16.dp),
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = MaterialTheme.colorScheme.surface,
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "正在迁移历史语音转录到「转录&笔记」",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${state.processed}/${state.total}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (state.currentTitle.isNotBlank()) {
            Text(
                text = state.currentTitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        WantLinearProgressIndicator(
            progress = { state.progress },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
