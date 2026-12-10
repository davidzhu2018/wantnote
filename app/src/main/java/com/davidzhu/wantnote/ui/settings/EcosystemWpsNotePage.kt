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
import com.davidzhu.wantnote.sync.WpsNoteConfig
import com.davidzhu.wantnote.sync.WpsNoteConfigStore
import com.davidzhu.wantnote.sync.WpsNoteSyncService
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
 * 0.40.5：生态互联 → WPS笔记（云端 MCP）双向同步配置页面。
 */
@Composable
internal fun WpsNoteSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by WpsNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var endpointInput by remember(cfg.endpoint) { mutableStateOf(cfg.resolvedEndpoint()) }
    var apiKeyInput by remember(cfg.apiKey) { mutableStateOf(cfg.apiKey) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember { mutableStateOf(WpsNoteSyncService.ALL_NOTES_SENTINEL) }
    var manualBoxName by remember { mutableStateOf("WPS笔记") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg.cachedTags) { WpsNoteSyncService.availableSpaceOptions(cfg) }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
    }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }

    fun verifyAndRefresh() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接 WPS笔记云端 MCP…"
        scope.launch {
            val res = WpsNoteSyncService.verifyAndFetchTags(context, endpointInput, apiKeyInput)
            busy = false
            res.fold(
                onSuccess = { tags ->
                    val parsed = WpsNoteSyncService.parseEndpointAndKey(endpointInput, apiKeyInput)
                    endpointInput = parsed.first
                    apiKeyInput = parsed.second
                    snackbar.showSnackbar("WPS笔记连接成功，已同步 ${tags.size} 个标签")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败: ${err.message ?: "未知错误"}")
                },
            )
        }
    }

    fun runManualPull() {
        val label = if (manualSpaceId == WpsNoteSyncService.ALL_NOTES_SENTINEL) "全部笔记" else "#$manualSpaceId"
        val targetBox = manualBoxName.trim().ifBlank { "WPS笔记" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "wps",
            platformLabel = "WPS笔记",
            taskType = "手动单向拉取",
            title = "拉取「$label」",
            direction = "单向拉取（WPS笔记 → 想记）",
            contentSummary = "WPS笔记「$label」 → 想记「$targetBox」",
            summaryPrefix = "拉取",
            initialStage = "正在后台从 WPS笔记拉取「$label」…",
        ) { onProgress ->
            WpsNoteSyncService.manualPullFromTag(
                context = context,
                repository = repository,
                tagName = manualSpaceId,
                targetBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取 WPS笔记「$label」，离开页面仍会继续执行") }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                text = "WPS笔记云端 MCP 连接配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "无需桌面客户端常驻运行。请在 WPS笔记「AI 实验室 → 云端 MCP → 配置」中创建「读写」权限 API Key（或直接粘贴「复制 JSON 配置」内容）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WantTextField(
                value = endpointInput,
                onValueChange = { endpointInput = it },
                label = "云端 MCP 地址",
                placeholder = WpsNoteConfig.DEFAULT_ENDPOINT,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = "API Key（或粘贴 JSON 配置）",
                placeholder = "输入 API Key 或粘贴 JSON",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy && apiKeyInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "重新验证并拉取标签" else "验证并拉取标签")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            WpsNoteConfigStore.clear(context)
                            apiKeyInput = ""
                            endpointInput = WpsNoteConfig.DEFAULT_ENDPOINT
                            scope.launch { snackbar.showSnackbar("已清除 WPS笔记配置") }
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
                    text = "已连接云端 MCP · 标签 ${cfg.cachedTags.size} 个 · 规则 ${cfg.rules.size} 条$syncTime",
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
                    text = progressText.ifBlank { "正在同步 WPS笔记…" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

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
                    label = "WPS笔记范围（标签）",
                    options = spaceOptions,
                    selectedKey = manualSpaceId,
                    onSelect = { id, _ -> manualSpaceId = id },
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
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "WPS笔记" }}」")
                }
            }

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
                    text = "支持将 WPS笔记全部笔记或指定标签与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则。",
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
                            remotePlatformLabel = "WPS笔记",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                WpsNoteConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "wps",
                                    platformLabel = "WPS笔记",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "WPS笔记「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行 WPS笔记规则「${rule.name}」…",
                                ) { onProgress ->
                                    WpsNoteSyncService.runRule(context, repository, rule, onProgress = onProgress)
                                }
                                scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                WpsNoteConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "WPS笔记",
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
                WpsNoteConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
