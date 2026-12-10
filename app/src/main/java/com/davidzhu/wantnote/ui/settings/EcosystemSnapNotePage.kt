package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.SnapNoteConfigStore
import com.davidzhu.wantnote.sync.SnapNoteSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.40.1：生态互联 → 闪念笔记（SnapNote）双向同步配置页面。
 */
@Composable
internal fun SnapNoteSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by SnapNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var hostInput by remember(cfg.host, cfg.port) { mutableStateOf(SnapNoteSyncService.displayEndpoint(cfg)) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    val spaceOptions = remember(cfg.cachedTags) {
        listOf(SnapNoteSyncService.ALL_NOTES_SENTINEL to "全部笔记") +
            cfg.cachedTags.map { it.fullPath to "#${it.fullPath}" }
    }
    val boxNames = remember(boxes) { boxes.map { it.name }.ifEmpty { listOf("暂存箱") } }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }

    var manualSpaceId by remember(spaceOptions) { mutableStateOf(spaceOptions.first().first) }
    var manualSpaceName by remember(spaceOptions) { mutableStateOf(spaceOptions.first().second) }
    var manualBoxName by remember { mutableStateOf("闪念笔记") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    fun verifyAndRefresh() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接闪念笔记并拉取标签树…"
        scope.launch {
            val res = SnapNoteSyncService.verifyAndFetchTags(context, hostInput, "", tokenInput)
            busy = false
            progress = 0f
            progressText = ""
            res.fold(
                onSuccess = { tags ->
                    snackbar.showSnackbar("闪念笔记连接成功，已拉取 ${tags.size} 个标签")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败：${err.message ?: "请检查服务地址和 Token"}")
                },
            )
        }
    }

    fun runManualPull() {
        val targetBox = manualBoxName.trim().ifBlank { "闪念笔记" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "snapnote",
            platformLabel = "闪念笔记",
            taskType = "手动单向拉取",
            title = "拉取「$manualSpaceName」",
            direction = "单向拉取（闪念笔记 → 想记）",
            contentSummary = "闪念笔记「$manualSpaceName」 → 想记「$targetBox」",
            summaryPrefix = "拉取",
            initialStage = "正在后台从闪念笔记拉取「$manualSpaceName」…",
        ) { onProgress ->
            SnapNoteSyncService.manualPullFromTag(
                context = context,
                repository = repository,
                tagPath = manualSpaceId,
                tagDisplayName = manualSpaceName,
                localBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取闪念笔记「$manualSpaceName」，离开页面仍会继续执行") }
    }

    fun executeRule(rule: ExternalSyncRule) {
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "snapnote",
            platformLabel = "闪念笔记",
            taskType = "同步规则",
            title = rule.name,
            direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
            contentSummary = "闪念笔记「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」 ↔ 想记「${rule.localBoxName}」",
            summaryPrefix = "同步",
            initialStage = "正在后台执行规则「${rule.name}」…",
        ) { onProgress ->
            SnapNoteSyncService.runRule(context, repository, rule, persistRuleStatus = true, onProgress = onProgress)
        }
        scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. 服务连接配置卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "闪念笔记（SnapNote）HTTP 连接",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "在闪念笔记桌面端打开「设置 → MCP/接口」，开启「启动服务」并新建 Token（st_xxx...），确认所需笔记与标签能力已开启；手机连接请填写桌面端局域网 IP。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            WantTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = "HTTP 服务地址（含端口）",
                placeholder = "例如 http://192.168.3.106:31090 或 192.168.3.106:31090",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "实际请求地址：${SnapNoteSyncService.buildDataSourceUrlPreview(hostInput)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "API Token",
                placeholder = "st_xxx...",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy && hostInput.isNotBlank() && tokenInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "重新验证并拉取标签" else "验证并拉取标签")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            SnapNoteConfigStore.clear(context)
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除闪念笔记配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("断开")
                    }
                }
            }

            if (cfg.isConfigured()) {
                val syncTime = if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已连接 ${SnapNoteSyncService.displayEndpoint(cfg)} · 标签 ${cfg.cachedTags.size} 个 · 同步规则 ${cfg.rules.size} 条$syncTime",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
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
                    text = progressText.ifBlank { "正在同步闪念笔记…" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 2. 手动单向拉取
        if (cfg.isConfigured()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "手动单向拉取",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                EcosystemOptionDropdown(
                    label = "闪念笔记范围（标签）",
                    options = spaceOptions,
                    selectedKey = manualSpaceId,
                    onSelect = { id, label ->
                        manualSpaceId = id
                        manualSpaceName = label
                    },
                )
                EcosystemOptionDropdown(
                    label = "写入想记卡片盒",
                    options = boxOptions,
                    selectedKey = manualBoxName,
                    onSelect = { id, _ -> manualBoxName = id },
                )
                WantTextField(
                    value = manualBoxName,
                    onValueChange = { manualBoxName = it },
                    placeholder = "输入或自定义新卡片盒名称（不存在将自动创建）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantButton(
                    onClick = { runManualPull() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "闪念笔记" }}」")
                }
            }

            // 3. 双向同步规则管理
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "双向同步规则",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "支持将闪念笔记的全部笔记或指定标签与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                WantButton(
                    onClick = {
                        editingRule = null
                        showRuleEditor = true
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("+ 新建同步规则")
                }

                if (cfg.rules.isEmpty()) {
                    Text(
                        text = "尚未创建同步规则，点击上方按钮添加。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        ExternalSyncRuleCard(
                            rule = rule,
                            remotePlatformLabel = "闪念笔记",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                SnapNoteConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = { executeRule(rule) },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                SnapNoteConfigStore.save(context, cfg.copy(rules = updated))
                                scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                            },
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleEditor) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "闪念笔记（SnapNote）",
            remoteSpaces = spaceOptions,
            localBoxes = boxNames,
            initial = editingRule,
            onDismiss = { showRuleEditor = false },
            onSave = { savedRule ->
                val exists = cfg.rules.any { it.id == savedRule.id }
                val updated = if (exists) {
                    cfg.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    cfg.rules + savedRule
                }
                SnapNoteConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
