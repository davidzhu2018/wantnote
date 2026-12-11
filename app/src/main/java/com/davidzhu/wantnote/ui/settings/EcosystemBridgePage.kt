package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.sync.BridgeConfigStore
import com.davidzhu.wantnote.sync.BridgeDirection
import com.davidzhu.wantnote.sync.BridgePlatform
import com.davidzhu.wantnote.sync.BridgeRule
import com.davidzhu.wantnote.sync.BridgeSyncService
import com.davidzhu.wantnote.sync.dinox.DinoxSyncService
import com.davidzhu.wantnote.ui.LocalDinox
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.LocalSettings
import androidx.compose.foundation.clickable
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantCheckbox
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.39.3：生态互联「桥接」分组 → 「桥接互联」子页面。
 * 支持创建、编辑、启停、删除并手动执行 A 平台 ↔ / → / ← B 平台桥接规则。
 */
internal val VISIBLE_BRIDGE_PLATFORMS: List<BridgePlatform> = BridgePlatform.entries.filterNot {
    it == BridgePlatform.ORCA ||
        it == BridgePlatform.ONENOTE ||
        it == BridgePlatform.GOOGLE_KEEP
}

@Composable
internal fun BridgeSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val settingsRepo = LocalSettings.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by BridgeConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var editingRule by remember { mutableStateOf<BridgeRule?>(null) }
    var showRuleEditor by remember { mutableStateOf(false) }

    val seedsUrl by com.davidzhu.wantnote.sync.SeedsConfigStore.observe(context).collectAsStateWithLifecycle()
    val catNoteUrl by com.davidzhu.wantnote.sync.CatNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val configuredCount = remember(settings, cfg.lastSyncAt, seedsUrl, catNoteUrl) {
        VISIBLE_BRIDGE_PLATFORMS.count { BridgeSyncService.isPlatformConfigured(context, settings, it) }
    }

    fun executeRule(rule: BridgeRule) {
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitTask(
            context = context,
            platformKey = "bridge",
            platformLabel = "桥接互联",
            taskType = "桥接规则",
            title = rule.displayTitle(),
            direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.bridgeDirectionLabel(
                rule.direction,
                rule.platformA.displayName,
                rule.platformB.displayName,
            ),
            contentSummary = "${rule.platformA.displayName}「${rule.spaceAName.ifBlank { "默认" }}」 ${rule.direction.arrow} ${rule.platformB.displayName}「${rule.spaceBName.ifBlank { "默认" }}」",
            initialStage = "正在后台执行桥接「${rule.displayTitle()}」…",
        ) { onProgress ->
            BridgeSyncService.runRule(
                context = context,
                repository = repository,
                settings = settings,
                rule = rule,
                onProgress = onProgress,
            ).map { rep -> rep.summary(rule.platformA.displayName, rule.platformB.displayName) }
        }
        scope.launch { snackbar.showSnackbar("已提交桥接后台任务「${rule.displayTitle()}」，离开页面仍会继续执行") }
    }

    fun executeAllEnabled() {
        val enabled = cfg.rules.filter { it.enabled }
        if (enabled.isEmpty()) return
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitTask(
            context = context,
            platformKey = "bridge",
            platformLabel = "桥接互联",
            taskType = "桥接批量同步",
            title = "执行全部启用桥接规则（${enabled.size} 条）",
            direction = "桥接批量同步",
            contentSummary = enabled.joinToString("；") { it.displayTitle() },
            initialStage = "正在后台顺序执行 ${enabled.size} 条已启用桥接规则…",
        ) { onProgress ->
            var ok = 0
            var fail = 0
            val errors = ArrayList<String>()
            enabled.forEachIndexed { idx, rule ->
                val baseP = idx.toFloat() / enabled.size
                val span = 1f / enabled.size
                val res = BridgeSyncService.runRule(
                    context = context,
                    repository = repository,
                    settings = settings,
                    rule = rule,
                ) { p, msg ->
                    onProgress(baseP + p * span, "[${idx + 1}/${enabled.size}] $msg")
                }
                if (res.isSuccess) ok += 1 else {
                    fail += 1
                    errors += "${rule.displayTitle()}：${res.exceptionOrNull()?.message ?: "失败"}"
                }
            }
            if (fail == 0) {
                Result.success("全部 $ok 条桥接规则执行完成")
            } else {
                Result.failure(IllegalStateException("成功 $ok 条，失败 $fail 条；${errors.joinToString(" | ")}"))
            }
        }
        scope.launch { snackbar.showSnackbar("已提交 ${enabled.size} 条桥接规则后台任务，可在「同步历史」查看进度与结果") }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 概览说明卡
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "跨平台桥接互联",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "通过想记中转卡片盒，将任意 A 平台与 B 平台打通，实现单向（A → B / B → A）或双向（A ↔ B）同步，全链路自动去重防回环。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "已就绪平台：$configuredCount / ${VISIBLE_BRIDGE_PLATFORMS.size} 个 · 桥接规则：${cfg.rules.size} 条" +
                    if (cfg.lastSyncAt > 0L) " · 上次执行 ${Dates.formatTime(cfg.lastSyncAt)}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (busy) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WantLinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = progressText.ifBlank { "正在执行桥接…" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 操作栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = {
                    editingRule = null
                    showRuleEditor = true
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                Text("+ 新建桥接规则")
            }
            WantButton(
                onClick = { executeAllEnabled() },
                enabled = !busy && cfg.rules.any { it.enabled },
                modifier = Modifier.weight(1f),
            ) {
                Text("全部立即执行")
            }
        }

        // 规则列表
        if (cfg.rules.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "暂无桥接规则",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "例如：将「微信读书 → Obsidian」单向归档，或让「Obsidian ↔ 思源笔记」「语雀 ↔ 印象笔记」自动双向互通。请先在生态互联对应页面完成两个平台的账号/目录配置，再点击上方「+ 新建桥接规则」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            cfg.rules.forEach { rule ->
                BridgeRuleCard(
                    rule = rule,
                    busy = busy,
                    onToggle = { enabled ->
                        val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                        BridgeConfigStore.save(context, cfg.copy(rules = updated))
                    },
                    onRunNow = { executeRule(rule) },
                    onEdit = {
                        editingRule = rule
                        showRuleEditor = true
                    },
                    onDelete = {
                        val updated = cfg.rules.filterNot { it.id == rule.id }
                        BridgeConfigStore.save(context, cfg.copy(rules = updated))
                        scope.launch { snackbar.showSnackbar("已删除桥接规则「${rule.displayTitle()}」") }
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleEditor) {
        BridgeRuleEditorDialog(
            initial = editingRule,
            settings = settings,
            boxes = boxes,
            onDismiss = { showRuleEditor = false },
            onSave = { savedRule ->
                val exists = cfg.rules.any { it.id == savedRule.id }
                val updated = if (exists) {
                    cfg.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    cfg.rules + savedRule
                }
                BridgeConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch {
                    snackbar.showSnackbar(if (exists) "已更新桥接规则" else "已创建桥接规则「${savedRule.displayTitle()}」")
                }
            },
        )
    }
}

@Composable
private fun BridgeRuleCard(
    rule: BridgeRule,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = rule.displayTitle(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${rule.platformA.displayName}（${rule.spaceAName.ifBlank { "默认" }}） ${rule.direction.arrow} ${rule.platformB.displayName}（${rule.spaceBName.ifBlank { "默认" }}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = rule.enabled,
                onCheckedChange = { if (!busy) onToggle(it) },
            )
        }

        val hubDesc = rule.bridgeBoxName.ifBlank { "自动创建中转卡片盒" }
        val filterDesc = if (rule.tagFilter.isNotBlank()) " · 仅标签 #${rule.tagFilter}" else ""
        val cleanupDesc = if (rule.autoCleanupHubBox) " · 同步后自动清理中转盒" else " · 保留中转盒"
        Text(
            text = "方向：${rule.direction.label} · 中转盒：$hubDesc$filterDesc$cleanupDesc",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (rule.lastStatus.isNotBlank()) {
            val ts = if (rule.lastRunAt > 0L) "（${Dates.formatTime(rule.lastRunAt)}）" else ""
            Text(
                text = "最近执行：${rule.lastStatus}$ts",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WantButton(onClick = onRunNow, enabled = !busy) {
                Text("立即执行")
            }
            WantTextButton(onClick = onEdit, enabled = !busy) {
                Text("编辑")
            }
            WantTextButton(onClick = onDelete, enabled = !busy) {
                Text("删除")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgeRuleEditorDialog(
    initial: BridgeRule?,
    settings: AppSettings,
    boxes: List<NoteBox>,
    onDismiss: () -> Unit,
    onSave: (BridgeRule) -> Unit,
) {
    val context = LocalContext.current
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var platformA by remember(initial) { mutableStateOf(initial?.platformA ?: BridgePlatform.OBSIDIAN) }
    var platformB by remember(initial) { mutableStateOf(initial?.platformB ?: BridgePlatform.SIYUAN) }
    var direction by remember(initial) { mutableStateOf(initial?.direction ?: BridgeDirection.BIDIRECTIONAL) }

    val dinoxBoxes by LocalDinox.current.observeCachedBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val spacesA = remember(platformA, dinoxBoxes) {
        if (platformA == BridgePlatform.DINOX) {
            DinoxSyncService.availableSpaceOptions(dinoxBoxes)
        } else {
            BridgeSyncService.getCachedSpaces(context, platformA)
        }
    }
    val spacesB = remember(platformB, dinoxBoxes) {
        if (platformB == BridgePlatform.DINOX) {
            DinoxSyncService.availableSpaceOptions(dinoxBoxes)
        } else {
            BridgeSyncService.getCachedSpaces(context, platformB)
        }
    }

    var spaceAId by remember(initial, platformA, spacesA) {
        mutableStateOf(
            initial?.takeIf { it.platformA == platformA }?.spaceAId?.takeIf { it.isNotBlank() }
                ?: spacesA.firstOrNull()?.first.orEmpty(),
        )
    }
    var spaceAName by remember(initial, platformA, spacesA) {
        mutableStateOf(
            initial?.takeIf { it.platformA == platformA }?.spaceAName?.takeIf { it.isNotBlank() }
                ?: spacesA.firstOrNull()?.second.orEmpty(),
        )
    }
    var spaceBId by remember(initial, platformB, spacesB) {
        mutableStateOf(
            initial?.takeIf { it.platformB == platformB }?.spaceBId?.takeIf { it.isNotBlank() }
                ?: spacesB.firstOrNull()?.first.orEmpty(),
        )
    }
    var spaceBName by remember(initial, platformB, spacesB) {
        mutableStateOf(
            initial?.takeIf { it.platformB == platformB }?.spaceBName?.takeIf { it.isNotBlank() }
                ?: spacesB.firstOrNull()?.second.orEmpty(),
        )
    }

    var bridgeBoxId by remember(initial) { mutableStateOf(initial?.bridgeBoxId.orEmpty()) }
    var bridgeBoxName by remember(initial) { mutableStateOf(initial?.bridgeBoxName.orEmpty()) }
    var tagFilter by remember(initial) { mutableStateOf(initial?.tagFilter.orEmpty()) }
    var autoCleanupHubBox by remember(initial) { mutableStateOf(initial?.autoCleanupHubBox ?: true) }

    val platformOptions = remember(settings) {
        VISIBLE_BRIDGE_PLATFORMS.map { p ->
            val configured = BridgeSyncService.isPlatformConfigured(context, settings, p)
            val status = if (configured) "已配置" else "未配置"
            val cap = when {
                p.canPull && p.canPush -> "双向"
                p.canPull -> "仅拉取"
                else -> "仅推送"
            }
            p.id to "${p.displayName}（$cap · $status）"
        }
    }

    val boxOptions = remember(boxes) {
        listOf("" to "自动创建专属桥接卡片盒") + boxes.map { it.id to it.name }
    }

    val candidateRule = BridgeRule(
        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim(),
        platformA = platformA,
        spaceAId = spaceAId,
        spaceAName = spaceAName,
        platformB = platformB,
        spaceBId = spaceBId,
        spaceBName = spaceBName,
        direction = direction,
        bridgeBoxId = bridgeBoxId,
        bridgeBoxName = bridgeBoxName,
        tagFilter = tagFilter.trim().removePrefix("#"),
        autoCleanupHubBox = autoCleanupHubBox,
        enabled = initial?.enabled ?: true,
        lastRunAt = initial?.lastRunAt ?: 0L,
        lastStatus = initial?.lastStatus.orEmpty(),
    )
    val validationError = BridgeSyncService.validateRule(candidateRule)
    val aConfigured = BridgeSyncService.isPlatformConfigured(context, settings, platformA)
    val bConfigured = BridgeSyncService.isPlatformConfigured(context, settings, platformB)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (initial == null) "新建桥接规则" else "编辑桥接规则",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "规则名称（可选）",
                    placeholder = "默认：${platformA.displayName} ${direction.arrow} ${platformB.displayName}",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("A 平台", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                EcosystemOptionDropdown(
                    label = "选择 A 平台",
                    options = platformOptions,
                    selectedKey = platformA.id,
                    onSelect = { id, _ ->
                        BridgePlatform.fromId(id)?.let { picked ->
                            platformA = picked
                            val nextSpaces = if (picked == BridgePlatform.DINOX) {
                                DinoxSyncService.availableSpaceOptions(dinoxBoxes)
                            } else {
                                BridgeSyncService.getCachedSpaces(context, picked)
                            }
                            spaceAId = nextSpaces.firstOrNull()?.first.orEmpty()
                            spaceAName = nextSpaces.firstOrNull()?.second.orEmpty()
                        }
                    },
                )
                if (spacesA.isNotEmpty()) {
                    EcosystemOptionDropdown(
                        label = "A 平台${platformA.spaceLabel}",
                        options = spacesA,
                        selectedKey = spaceAId,
                        onSelect = { id, label ->
                            spaceAId = id
                            spaceAName = label
                        },
                    )
                } else {
                    Text(
                        text = "提示：请先前往「设置 → 生态互联 → ${platformA.displayName}」拉取${platformA.spaceLabel}列表。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Text("桥接方向", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    BridgeDirection.entries.forEach { dir ->
                        WantFilterChip(
                            selected = direction == dir,
                            onClick = { direction = dir },
                            label = { Text(dir.label) },
                        )
                    }
                }

                Text("B 平台", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                EcosystemOptionDropdown(
                    label = "选择 B 平台",
                    options = platformOptions,
                    selectedKey = platformB.id,
                    onSelect = { id, _ ->
                        BridgePlatform.fromId(id)?.let { picked ->
                            platformB = picked
                            val nextSpaces = if (picked == BridgePlatform.DINOX) {
                                DinoxSyncService.availableSpaceOptions(dinoxBoxes)
                            } else {
                                BridgeSyncService.getCachedSpaces(context, picked)
                            }
                            spaceBId = nextSpaces.firstOrNull()?.first.orEmpty()
                            spaceBName = nextSpaces.firstOrNull()?.second.orEmpty()
                        }
                    },
                )
                if (spacesB.isNotEmpty()) {
                    EcosystemOptionDropdown(
                        label = "B 平台${platformB.spaceLabel}",
                        options = spacesB,
                        selectedKey = spaceBId,
                        onSelect = { id, label ->
                            spaceBId = id
                            spaceBName = label
                        },
                    )
                } else {
                    Text(
                        text = "提示：请先前往「设置 → 生态互联 → ${platformB.displayName}」拉取${platformB.spaceLabel}列表。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Text("想记中转卡片盒", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                EcosystemOptionDropdown(
                    label = "选择中转卡片盒",
                    options = boxOptions,
                    selectedKey = bridgeBoxId,
                    onSelect = { id, label ->
                        bridgeBoxId = id
                        bridgeBoxName = if (id.isBlank()) "" else label
                    },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                        .clickable { autoCleanupHubBox = !autoCleanupHubBox }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WantCheckbox(
                        checked = autoCleanupHubBox,
                        onCheckedChange = { autoCleanupHubBox = it },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "同步完自动删除中继卡片盒及盒内笔记",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (bridgeBoxId.isBlank()) {
                                "默认勾选：同步结束后自动清理临时中转盒及盒内笔记，不占用想记空间"
                            } else {
                                "注意：勾选后将在同步完成后删除所选卡片盒及其中全部笔记"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                WantTextField(
                    value = tagFilter,
                    onValueChange = { tagFilter = it },
                    label = "仅桥接含指定标签的笔记（可选）",
                    placeholder = "留空则桥接全部笔记，例如：读书",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!aConfigured || !bConfigured) {
                    val missing = buildList {
                        if (!aConfigured) add(platformA.displayName)
                        if (!bConfigured) add(platformB.displayName)
                    }.joinToString("、")
                    Text(
                        text = "提示：$missing 尚未在生态互联中完成配置，保存后请先完成配置再执行桥接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (validationError != null) {
                    Text(
                        text = validationError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WantTextButton(onClick = onDismiss) { Text("取消") }
                WantButton(
                    onClick = { onSave(candidateRule) },
                    enabled = validationError == null && spacesA.isNotEmpty() && spacesB.isNotEmpty(),
                ) {
                    Text("保存规则")
                }
            }
        }
    }
}
