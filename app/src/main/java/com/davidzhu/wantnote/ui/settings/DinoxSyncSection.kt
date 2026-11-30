package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantCheckbox
import com.davidzhu.wantnote.ui.components.WantCircularProgressIndicator
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantDropdownMenu
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.WantFilterChip
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import com.davidzhu.wantnote.ui.components.WantSurface
import top.yukonga.miuix.kmp.basic.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.DinoxRuleSyncMode
import com.davidzhu.wantnote.data.DinoxRuleType
import com.davidzhu.wantnote.data.DinoxSyncRule
import com.davidzhu.wantnote.data.DinoxSyncRuleCodec
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.sync.dinox.DinoxBoxRefreshState
import com.davidzhu.wantnote.sync.dinox.DinoxBoxSyncWorker
import com.davidzhu.wantnote.sync.dinox.DinoxSyncRuleTargetResolver
import com.davidzhu.wantnote.sync.dinox.DinoxSyncService
import com.davidzhu.wantnote.ui.LocalDinox
import com.davidzhu.wantnote.ui.LocalNotes
import kotlinx.coroutines.launch

/** 自动同步常用间隔预设（分钟；用户也可自行输入自定义分钟数）。 */
internal val AutoSyncIntervalPresets = listOf(
    15 to "15 分钟",
    30 to "30 分钟",
    60 to "1 小时",
    360 to "6 小时",
    720 to "12 小时",
    1440 to "24 小时",
)

/**
 * 数据管理 → 生态互联（0.11.0）。
 *
 * - Dinox Token：测试成功才用 Android Keystore 加密保存，绝不记录或打印明文。
 * - 从 Dinox 卡片盒导入本机：单向、用户发起；来源选择器使用本地数据库缓存 + 最多每两小时刷新。
 * - 卡片盒同步（0.11.0 新增）：支持「一对一」（可选沿用 Dinox 卡片盒名称）与「多对一」规则，
 *   可手动全量/增量同步或按用户设定间隔自动同步（WorkManager + Room 持久化）。
 * - 已移除旧版重复的「从 Dinox 同步到本机」入口。
 */
@Composable
fun EcosystemTab(snackbar: SnackbarHostState) {
    val notesRepo = LocalNotes.current
    val dinox = LocalDinox.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var tokenInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var importingFromDinox by remember { mutableStateOf(false) }
    var importDone by remember { mutableIntStateOf(0) }
    var importTotal by remember { mutableIntStateOf(0) }
    var importStage by remember { mutableStateOf("") }
    var lastError by remember { mutableStateOf<String?>(null) }
    var hasToken by remember { mutableStateOf(false) }

    val localBoxes by notesRepo.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cachedRemoteBoxes by dinox.observeCachedBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val boxRefresh by dinox.boxRefreshState.collectAsStateWithLifecycle()
    val syncRules by dinox.observeSyncRules().collectAsStateWithLifecycle(initialValue = emptyList())

    // ---- 单向导入状态 ----
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var selectedSources by remember { mutableStateOf<List<String>>(emptyList()) }
    var followDinoxNames by remember { mutableStateOf(true) }
    var targetMenuOpen by remember { mutableStateOf(false) }
    var targetBoxId by remember { mutableStateOf<String?>(null) }

    // ---- 0.11.0 卡片盒同步规则弹窗状态 ----
    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<DinoxSyncRule?>(null) }
    var deleteRuleTarget by remember { mutableStateOf<DinoxSyncRule?>(null) }
    var runningRuleId by remember { mutableStateOf<String?>(null) }

    /**
     * 0.12.0：打开 Dinox 卡片盒选择器或点击「重试」时，通过轻量 `GET /api/openapi/zettelboxes`
     * 与两小时缓存 + 失败冷却策略处理：
     * - 有缓存：立刻展示列表；过期时后台轻量刷新；
     * - 无缓存且轻量请求进行中：仅短加载；
     * - 失败且无缓存：立即给出不含敏感信息的短错误和「重试」，重开不自动循环阻塞。
     */
    fun requestRemoteBoxes(forceRetry: Boolean = false) {
        scope.launch {
            dinox.ensureBoxesForPicker(forceRetry = forceRetry)
        }
    }

    LaunchedEffect(Unit) {
        dinox.importSealedToken()
        hasToken = dinox.hasToken()
    }

    fun runOperation(operation: suspend () -> Result<String>) {
        if (busy) return
        busy = true
        lastError = null
        scope.launch {
            operation()
                .onSuccess { message ->
                    hasToken = dinox.hasToken()
                    snackbar.showSnackbar(message)
                }
                .onFailure { error -> lastError = error.message ?: "操作失败" }
            busy = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "第三方互联。当前已接入：Dinox（AI 笔记）。Token 在 Dinox App → " +
                "设置 → 同步设置 → API Token 获取；请求发往 aisdk.chatgo.pro 开放接口。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SectionTitle("Dinox Token")
        if (hasToken) {
            Text(
                "✓ 已保存 Token（Android Keystore 加密，不进日志/备份明文）",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Text(
                "尚未保存 Token",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        WantTextField(
            value = tokenInput,
            onValueChange = { tokenInput = it },
            label = "粘贴 Dinox API Token",
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WantButton(
                onClick = {
                    runOperation {
                        dinox.testAndSaveToken(tokenInput).also { result ->
                            if (result.isSuccess) {
                                tokenInput = ""
                                // 保存新 Token 后后台预加载卡片盒列表，不阻塞提示。
                                scope.launch { dinox.preloadBoxesIfNeeded() }
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f).height(42.dp),
                enabled = !busy && tokenInput.isNotBlank(),
            ) { Text("测试并保存", maxLines = 1) }
            if (hasToken) {
                WantTextButton(
                    onClick = { runOperation { dinox.testSavedToken() } },
                    modifier = Modifier.weight(1f).height(42.dp),
                    enabled = !busy,
                ) {
                    Text("重新测试", maxLines = 1)
                }
                WantTextButton(
                    onClick = {
                        runOperation {
                            dinox.clearToken()
                            selectedSources = emptyList()
                            Result.success("已清除本机 Token")
                        }
                    },
                    modifier = Modifier.weight(1f).height(42.dp),
                    enabled = !busy,
                ) { Text("清除", maxLines = 1) }
            }
        }
        lastError?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        // ---- 1. 从 Dinox 导入到本机（单向、用户发起） ----
        SectionTitle("从 Dinox 导入到本机")
        Text(
            "一次性单向导入：多选 Dinox 卡片盒作为来源，导入到同名本地卡片盒（沿用 Dinox 卡片盒名称，没有则新建）或指定某一个本地卡片盒。" +
                "卡片盒名单已在本地缓存，最多每两小时后台更新一次。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            WantTextButton(
                onClick = {
                    sourceMenuOpen = true
                    requestRemoteBoxes(forceRetry = false)
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (selectedSources.isEmpty()) "选择来源卡片盒（可多选）" else "已选 ${selectedSources.size} 个来源卡片盒",
                    modifier = Modifier.weight(1f),
                )
                Text("▾", style = MaterialTheme.typography.labelLarge)
            }
            WantDropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }) {
                when {
                    cachedRemoteBoxes.isEmpty() && boxRefresh.refreshing -> WantDropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                WantCircularProgressIndicator(
                                    modifier = Modifier.padding(end = 10.dp).size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text("正在获取卡片盒…")
                            }
                        },
                        onClick = {},
                    )
                    cachedRemoteBoxes.isEmpty() && boxRefresh.lastError != null -> WantDropdownMenuItem(
                        text = { Text("${boxRefresh.lastError.orEmpty()}（点此重试）", color = MaterialTheme.colorScheme.error) },
                        onClick = { requestRemoteBoxes(forceRetry = true) },
                    )
                    else -> {
                        if (boxRefresh.refreshing) {
                            WantDropdownMenuItem(
                                text = {
                                    Text(
                                        "正在后台更新卡片盒列表…",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                onClick = {},
                            )
                        }
                        if (boxRefresh.lastError != null && cachedRemoteBoxes.isNotEmpty()) {
                            WantDropdownMenuItem(
                                text = {
                                    Text(
                                        "刷新失败：${boxRefresh.lastError.orEmpty()}（已保留缓存，点此重试）",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                                onClick = { requestRemoteBoxes(forceRetry = true) },
                            )
                        }
                        if (cachedRemoteBoxes.isEmpty()) {
                            WantDropdownMenuItem(
                                text = { Text("Dinox 里还没有卡片盒（点此刷新）") },
                                onClick = { requestRemoteBoxes(forceRetry = true) },
                            )
                        }
                        cachedRemoteBoxes.forEach { name ->
                            WantDropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        WantCheckbox(
                                            checked = name in selectedSources,
                                            onCheckedChange = null,
                                            modifier = Modifier.padding(end = 4.dp),
                                        )
                                        Text(name)
                                    }
                                },
                                onClick = {
                                    selectedSources = if (name in selectedSources) {
                                        selectedSources - name
                                    } else {
                                        selectedSources + name
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (cachedRemoteBoxes.isEmpty() && !boxRefresh.refreshing && boxRefresh.lastError != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    boxRefresh.lastError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                WantTextButton(onClick = { requestRemoteBoxes(forceRetry = true) }) {
                    Text("重试")
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WantFilterChip(
                selected = followDinoxNames,
                onClick = { followDinoxNames = true },
                label = { Text("沿用 Dinox 卡片盒名字") },
            )
            WantFilterChip(
                selected = !followDinoxNames,
                onClick = { followDinoxNames = false },
                label = { Text("导入到指定卡片盒") },
            )
        }
        if (!followDinoxNames) {
            Box {
                WantTextButton(
                    onClick = { targetMenuOpen = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val name = targetBoxId?.let { id -> localBoxes.firstOrNull { it.id == id }?.name }
                    Text(
                        name?.let { "目标：$it" } ?: "选择本地目标卡片盒（单选）",
                        modifier = Modifier.weight(1f),
                    )
                    Text("▾", style = MaterialTheme.typography.labelLarge)
                }
                WantDropdownMenu(expanded = targetMenuOpen, onDismissRequest = { targetMenuOpen = false }) {
                    if (localBoxes.isEmpty()) {
                        WantDropdownMenuItem(
                            text = { Text("还没有本地卡片盒，可到 设置 → 卡片盒管理 创建") },
                            onClick = {},
                        )
                    }
                    localBoxes.forEach { box ->
                        WantDropdownMenuItem(
                            text = { Text(if (box.id == NoteBox.DEFAULT_ID) "${box.name}（默认）" else box.name) },
                            onClick = {
                                targetBoxId = box.id
                                targetMenuOpen = false
                            },
                        )
                    }
                }
            }
        }
        WantButton(
            onClick = {
                val target = if (followDinoxNames) {
                    DinoxSyncService.ImportTarget.FollowDinoxNames
                } else {
                    val id = targetBoxId ?: return@WantButton
                    DinoxSyncService.ImportTarget.LocalBox(id)
                }
                val sources = selectedSources
                if (sources.isEmpty()) return@WantButton
                busy = true
                importingFromDinox = true
                importDone = 0
                importTotal = 0
                importStage = "正在连接 Dinox…"
                lastError = null
                scope.launch {
                    dinox.importFromBoxes(sources, target) { done, total, msg ->
                        importDone = done
                        importTotal = total
                        importStage = msg
                    }
                        .onSuccess { message ->
                            selectedSources = emptyList()
                            snackbar.showSnackbar(message)
                        }
                        .onFailure { error -> lastError = error.message ?: "导入失败" }
                    importingFromDinox = false
                    importStage = ""
                    busy = false
                }
            },
            enabled = !busy && selectedSources.isNotEmpty() && (followDinoxNames || targetBoxId != null),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (importingFromDinox) "正在导入…" else "开始导入") }
        if (importingFromDinox) {
            if (importTotal > 0) {
                val frac = (importDone.toFloat() / importTotal.toFloat()).coerceIn(0f, 1f)
                WantLinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = "${importStage.ifBlank { "导入中…" }}（${(frac * 100).toInt()}%）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (importStage.isNotBlank()) {
                    Text(
                        text = importStage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        // ---- 2. 0.11.0 卡片盒同步（多对一 / 一对一；手动全量增量 / 自动间隔） ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle("卡片盒同步")
            WantTextButton(
                onClick = {
                    editingRule = null
                    showRuleEditor = true
                    requestRemoteBoxes(forceRetry = false)
                },
                enabled = !busy,
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Text("新建规则", modifier = Modifier.padding(start = 4.dp))
            }
        }
        Text(
            "按规则将 Dinox 卡片盒同步到本机卡片盒：支持多对一（多个 Dinox 盒 → 一个本机已有盒）" +
                "和一对一（单个 Dinox 盒 → 本机目标盒，或沿用 Dinox 卡片盒名称）；每条规则可设为手动（全量/增量）或按设定间隔自动执行。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (syncRules.isEmpty()) {
            Text(
                "还没有同步规则。点击右上角「新建规则」开始配置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        } else {
            syncRules.forEach { rule ->
                SyncRuleCard(
                    rule = rule,
                    localBoxes = localBoxes,
                    busy = busy || runningRuleId != null,
                    isRunningThis = runningRuleId == rule.id,
                    onRunFull = {
                        if (busy || runningRuleId != null) return@SyncRuleCard
                        runningRuleId = rule.id
                        lastError = null
                        scope.launch {
                            dinox.runSyncRule(rule.id, full = true)
                                .onSuccess { snackbar.showSnackbar(it) }
                                .onFailure { lastError = it.message ?: "全量同步失败" }
                            runningRuleId = null
                        }
                    },
                    onRunIncremental = {
                        if (busy || runningRuleId != null) return@SyncRuleCard
                        runningRuleId = rule.id
                        lastError = null
                        scope.launch {
                            dinox.runSyncRule(rule.id, full = false)
                                .onSuccess { snackbar.showSnackbar(it) }
                                .onFailure { lastError = it.message ?: "增量同步失败" }
                            runningRuleId = null
                        }
                    },
                    onEdit = {
                        editingRule = rule
                        showRuleEditor = true
                        requestRemoteBoxes(forceRetry = false)
                    },
                    onDelete = { deleteRuleTarget = rule },
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)

        // ---- 3. 发送到 Dinox 说明 ----
        SectionTitle("发送到 Dinox")
        Text(
            "在主页长按笔记卡片选择「发送到Dinox」，从本地缓存的 Dinox 卡片盒中选择目标" +
                "（最多每两小时后台更新），再把这篇笔记的 Markdown、标题、标签与原创建时间发送到 Dinox。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showRuleEditor) {
        SyncRuleEditorDialog(
            initial = editingRule,
            remoteBoxes = cachedRemoteBoxes,
            localBoxes = localBoxes,
            boxRefresh = boxRefresh,
            onRequestBoxes = { force -> requestRemoteBoxes(forceRetry = force) },
            onSave = { draft ->
                val result = dinox.saveSyncRule(draft)
                result.onSuccess { saved ->
                    DinoxBoxSyncWorker.scheduleRule(context, saved)
                    showRuleEditor = false
                    editingRule = null
                    scope.launch { snackbar.showSnackbar("已保存同步规则") }
                }
                result.exceptionOrNull()?.message
            },
            onDismiss = {
                showRuleEditor = false
                editingRule = null
            },
        )
    }

    deleteRuleTarget?.let { target ->
        WantAlertDialog(
            onDismissRequest = { deleteRuleTarget = null },
            title = { Text("删除同步规则？") },
            text = {
                Text(
                    "确定删除规则「${target.sourceBoxes.joinToString("、")}」吗？" +
                        "删除后将停止该规则的自动同步，已同步到本机的笔记不会被删除。",
                )
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        val id = target.id
                        deleteRuleTarget = null
                        DinoxBoxSyncWorker.cancelRule(context, id)
                        scope.launch {
                            dinox.deleteSyncRule(id)
                            snackbar.showSnackbar("已删除同步规则")
                        }
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                WantTextButton(onClick = { deleteRuleTarget = null }) { Text("取消") }
            },
        )
    }
}

