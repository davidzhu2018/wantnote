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

@Composable
internal fun SyncRuleCard(
    rule: DinoxSyncRule,
    localBoxes: List<NoteBox>,
    busy: Boolean,
    isRunningThis: Boolean,
    onRunFull: () -> Unit,
    onRunIncremental: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val sources = rule.sourceBoxes
    val targetLabel = when {
        rule.typeOption == DinoxRuleType.ONE_TO_ONE && rule.followDinoxName -> {
            val name = sources.firstOrNull().orEmpty()
            "沿用 Dinox 卡片盒名称（$name）"
        }
        else -> {
            localBoxes.firstOrNull { it.id == rule.targetBoxId }?.name
                ?: "（目标卡片盒已删除，请编辑）"
        }
    }
    val modeLabel = when (rule.modeOption) {
        DinoxRuleSyncMode.MANUAL -> "手动同步"
        DinoxRuleSyncMode.AUTO -> "自动同步 · 每 ${DinoxSyncRuleCodec.formatInterval(rule.autoIntervalMinutes)}"
    }

    WantSurface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${rule.typeOption.label} · $modeLabel",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onEdit, enabled = !busy, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Edit, contentDescription = "编辑规则", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, enabled = !busy, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Outlined.Delete, contentDescription = "删除规则", modifier = Modifier.size(18.dp))
                }
            }
            Text(
                text = "Dinox：${sources.joinToString("、")}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "本机：$targetLabel",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (rule.lastRunAt > 0L || rule.lastStatus.isNotBlank()) {
                val timePart = if (rule.lastRunAt > 0L) Dates.formatTime(rule.lastRunAt) else ""
                val statusPart = rule.lastStatus
                Text(
                    text = listOf(timePart, statusPart).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (rule.modeOption == DinoxRuleSyncMode.MANUAL) {
                    WantButton(
                        onClick = onRunFull,
                        modifier = Modifier.weight(1f).height(42.dp),
                        enabled = !busy,
                    ) {
                        Text(if (isRunningThis) "同步中…" else "全量同步", maxLines = 1)
                    }
                    WantTextButton(
                        onClick = onRunIncremental,
                        modifier = Modifier.weight(1f).height(42.dp),
                        enabled = !busy,
                    ) {
                        Text("增量同步", maxLines = 1)
                    }
                } else {
                    WantButton(
                        onClick = onRunIncremental,
                        modifier = Modifier.weight(1f).height(42.dp),
                        enabled = !busy,
                    ) {
                        Text(if (isRunningThis) "同步中…" else "立即增量", maxLines = 1)
                    }
                    WantTextButton(
                        onClick = onRunFull,
                        modifier = Modifier.weight(1f).height(42.dp),
                        enabled = !busy,
                    ) {
                        Text("立即全量", maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SyncRuleEditorDialog(
    initial: DinoxSyncRule?,
    remoteBoxes: List<String>,
    localBoxes: List<NoteBox>,
    boxRefresh: DinoxBoxRefreshState,
    onRequestBoxes: (Boolean) -> Unit,
    onSave: suspend (DinoxSyncRule) -> String?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var ruleType by remember(initial) { mutableStateOf(initial?.typeOption ?: DinoxRuleType.ONE_TO_ONE) }
    var selectedSources by remember(initial) { mutableStateOf(initial?.sourceBoxes ?: emptyList()) }
    var followDinoxName by remember(initial) {
        mutableStateOf(
            if (initial != null) {
                initial.typeOption == DinoxRuleType.ONE_TO_ONE && initial.followDinoxName
            } else {
                true
            },
        )
    }
    var targetBoxId by remember(initial) { mutableStateOf(initial?.targetBoxId?.takeIf { it.isNotBlank() }) }
    var syncMode by remember(initial) { mutableStateOf(initial?.modeOption ?: DinoxRuleSyncMode.MANUAL) }
    var intervalText by remember(initial) {
        val existing = initial?.autoIntervalMinutes ?: 0
        mutableStateOf(if (existing >= DinoxSyncRuleTargetResolver.MIN_AUTO_INTERVAL_MINUTES) existing.toString() else "60")
    }
    var sourceMenuOpen by remember { mutableStateOf(false) }
    var targetMenuOpen by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val availableRemoteBoxes = remember(remoteBoxes, selectedSources) {
        (remoteBoxes + selectedSources).distinct().sorted()
    }

    WantAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (initial == null) "新建同步规则" else "编辑同步规则") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("规则类型", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DinoxRuleType.entries.forEach { option ->
                        WantFilterChip(
                            selected = ruleType == option,
                            onClick = {
                                ruleType = option
                                errorText = null
                                if (option == DinoxRuleType.ONE_TO_ONE) {
                                    selectedSources = selectedSources.take(1)
                                } else {
                                    // 多对一仅支持同步到本机已有卡片盒，不支持沿用名称。
                                    followDinoxName = false
                                }
                            },
                            label = { Text(option.label) },
                        )
                    }
                }

                Text(
                    if (ruleType == DinoxRuleType.ONE_TO_ONE) "来源：Dinox 卡片盒（单选）" else "来源：Dinox 卡片盒（可多选）",
                    style = MaterialTheme.typography.labelLarge,
                )
                Box {
                    WantTextButton(
                        onClick = {
                            sourceMenuOpen = true
                            onRequestBoxes(false)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val label = when {
                            selectedSources.isEmpty() -> if (ruleType == DinoxRuleType.ONE_TO_ONE) {
                                "选择 Dinox 卡片盒"
                            } else {
                                "选择多个 Dinox 卡片盒"
                            }
                            ruleType == DinoxRuleType.ONE_TO_ONE -> selectedSources.first()
                            else -> "已选 ${selectedSources.size} 个：${selectedSources.joinToString("、")}"
                        }
                        Text(label, modifier = Modifier.weight(1f), maxLines = 1)
                        Text("▾", style = MaterialTheme.typography.labelLarge)
                    }
                    WantDropdownMenu(expanded = sourceMenuOpen, onDismissRequest = { sourceMenuOpen = false }) {
                        when {
                            availableRemoteBoxes.isEmpty() && boxRefresh.refreshing -> WantDropdownMenuItem(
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
                            availableRemoteBoxes.isEmpty() && boxRefresh.lastError != null -> WantDropdownMenuItem(
                                text = { Text("${boxRefresh.lastError.orEmpty()}（点此重试）", color = MaterialTheme.colorScheme.error) },
                                onClick = { onRequestBoxes(true) },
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
                                if (boxRefresh.lastError != null && availableRemoteBoxes.isNotEmpty()) {
                                    WantDropdownMenuItem(
                                        text = {
                                            Text(
                                                "刷新失败：${boxRefresh.lastError.orEmpty()}（已保留缓存，点此重试）",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error,
                                            )
                                        },
                                        onClick = { onRequestBoxes(true) },
                                    )
                                }
                                if (availableRemoteBoxes.isEmpty()) {
                                    WantDropdownMenuItem(
                                        text = { Text("Dinox 里还没有卡片盒（点此刷新）") },
                                        onClick = { onRequestBoxes(true) },
                                    )
                                }
                                availableRemoteBoxes.forEach { name ->
                                    WantDropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (ruleType == DinoxRuleType.MANY_TO_ONE) {
                                                    WantCheckbox(
                                                        checked = name in selectedSources,
                                                        onCheckedChange = null,
                                                        modifier = Modifier.padding(end = 4.dp),
                                                    )
                                                }
                                                Text(name)
                                            }
                                        },
                                        onClick = {
                                            errorText = null
                                            if (ruleType == DinoxRuleType.ONE_TO_ONE) {
                                                selectedSources = listOf(name)
                                                sourceMenuOpen = false
                                            } else {
                                                selectedSources = if (name in selectedSources) {
                                                    selectedSources - name
                                                } else {
                                                    selectedSources + name
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (availableRemoteBoxes.isEmpty() && !boxRefresh.refreshing && boxRefresh.lastError != null) {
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
                        WantTextButton(onClick = { onRequestBoxes(true) }) {
                            Text("重试")
                        }
                    }
                }

                Text("目标：本机卡片盒", style = MaterialTheme.typography.labelLarge)
                if (ruleType == DinoxRuleType.ONE_TO_ONE) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WantFilterChip(
                            selected = followDinoxName,
                            onClick = {
                                followDinoxName = true
                                errorText = null
                            },
                            label = { Text("沿用 Dinox 卡片盒名称") },
                        )
                        WantFilterChip(
                            selected = !followDinoxName,
                            onClick = {
                                followDinoxName = false
                                errorText = null
                            },
                            label = { Text("指定本机卡片盒") },
                        )
                    }
                }
                if (ruleType == DinoxRuleType.ONE_TO_ONE && followDinoxName) {
                    Text(
                        "同步时检查本机有没有同名卡片盒：没有则自动新建同名盒，已有则直接写入该盒。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Box {
                        WantTextButton(
                            onClick = { targetMenuOpen = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val name = targetBoxId?.let { id -> localBoxes.firstOrNull { it.id == id }?.name }
                            Text(
                                name?.let { "本机目标：$it" } ?: "选择本机已有卡片盒",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            Text("▾", style = MaterialTheme.typography.labelLarge)
                        }
                        WantDropdownMenu(expanded = targetMenuOpen, onDismissRequest = { targetMenuOpen = false }) {
                            if (localBoxes.isEmpty()) {
                                WantDropdownMenuItem(
                                    text = { Text("还没有本机卡片盒，请先到 设置 → 卡片盒管理 创建") },
                                    onClick = {},
                                )
                            }
                            localBoxes.forEach { box ->
                                WantDropdownMenuItem(
                                    text = {
                                        Text(if (box.id == NoteBox.DEFAULT_ID) "${box.name}（默认）" else box.name)
                                    },
                                    onClick = {
                                        targetBoxId = box.id
                                        targetMenuOpen = false
                                        errorText = null
                                    },
                                )
                            }
                        }
                    }
                }

                Text("同步方式", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DinoxRuleSyncMode.entries.forEach { option ->
                        WantFilterChip(
                            selected = syncMode == option,
                            onClick = {
                                syncMode = option
                                errorText = null
                            },
                            label = { Text(option.label) },
                        )
                    }
                }
                if (syncMode == DinoxRuleSyncMode.MANUAL) {
                    Text(
                        "保存后可在规则卡片上手动执行「全量同步」或「增量同步」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("自动同步间隔", style = MaterialTheme.typography.labelMedium)
                    val parsedMinutes = intervalText.trim().toIntOrNull()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AutoSyncIntervalPresets.forEach { (minutes, label) ->
                            WantFilterChip(
                                selected = parsedMinutes == minutes,
                                onClick = {
                                    intervalText = minutes.toString()
                                    errorText = null
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                    WantTextField(
                        value = intervalText,
                        onValueChange = { raw ->
                            intervalText = raw.filter { it.isDigit() }.take(5)
                            errorText = null
                        },
                        label = "自定义间隔（分钟，至少 ${DinoxSyncRuleTargetResolver.MIN_AUTO_INTERVAL_MINUTES}）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                errorText?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            WantTextButton(
                enabled = !saving,
                onClick = {
                    val minutes = if (syncMode == DinoxRuleSyncMode.AUTO) {
                        intervalText.trim().toIntOrNull() ?: 0
                    } else {
                        0
                    }
                    if (syncMode == DinoxRuleSyncMode.AUTO && minutes < DinoxSyncRuleTargetResolver.MIN_AUTO_INTERVAL_MINUTES) {
                        errorText = "自动同步间隔至少为 ${DinoxSyncRuleTargetResolver.MIN_AUTO_INTERVAL_MINUTES} 分钟"
                        return@WantTextButton
                    }
                    val draft = DinoxSyncRule(
                        id = initial?.id.orEmpty(),
                        ruleType = ruleType.name,
                        sourceBoxesJson = DinoxSyncRuleCodec.encodeSourceBoxes(selectedSources),
                        targetBoxId = if (ruleType == DinoxRuleType.ONE_TO_ONE && followDinoxName) "" else targetBoxId.orEmpty(),
                        followDinoxName = ruleType == DinoxRuleType.ONE_TO_ONE && followDinoxName,
                        syncMode = syncMode.name,
                        autoIntervalMinutes = minutes,
                    )
                    val validationError = DinoxSyncRuleTargetResolver.validate(draft)
                    if (validationError != null) {
                        errorText = validationError
                        return@WantTextButton
                    }
                    saving = true
                    scope.launch {
                        val saveErr = onSave(draft)
                        if (saveErr != null) {
                            errorText = saveErr
                        }
                        saving = false
                    }
                },
            ) { Text("保存") }
        },
        dismissButton = {
            WantTextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        },
    )
}
