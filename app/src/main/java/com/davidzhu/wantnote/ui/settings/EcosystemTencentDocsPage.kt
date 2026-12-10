package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.TencentDocsConfig
import com.davidzhu.wantnote.sync.TencentDocsConfigStore
import com.davidzhu.wantnote.sync.TencentDocsSyncService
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
 * 0.41.9：生态互联 → 腾讯文档（官方云端 MCP，仅同步在线文档）双向同步配置页面。
 */
@Composable
internal fun TencentDocsSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by TencentDocsConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var endpointInput by remember(cfg.endpoint) { mutableStateOf(cfg.resolvedEndpoint()) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualFolderId by remember { mutableStateOf(TencentDocsSyncService.ALL_DOCS_SENTINEL) }
    var manualBoxName by remember { mutableStateOf("腾讯文档") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg.cachedFolders) { TencentDocsSyncService.availableSpaceOptions(cfg) }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
    }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }

    fun verifyAndRefresh() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接腾讯文档云端 MCP 并扫描目录…"
        scope.launch {
            val res = TencentDocsSyncService.verifyAndFetchFolders(
                context = context,
                rawEndpoint = endpointInput,
                rawTokenInput = tokenInput,
            )
            busy = false
            res.fold(
                onSuccess = { folders ->
                    val (ep, tok) = TencentDocsSyncService.parseEndpointAndToken(endpointInput, tokenInput)
                    endpointInput = ep
                    tokenInput = tok
                    snackbar.showSnackbar("腾讯文档 MCP 连接成功，已同步 ${folders.size} 个目录（仅同步在线文档）")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败: ${err.message ?: "未知错误"}")
                },
            )
        }
    }

    fun runManualPull() {
        val label = spaceOptions.firstOrNull { it.first == manualFolderId }?.second ?: "全部在线文档"
        val targetBox = manualBoxName.trim().ifBlank { "腾讯文档" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "tencent_docs",
            platformLabel = "腾讯文档",
            taskType = "手动单向拉取",
            title = "拉取「$label」",
            direction = "单向拉取（腾讯在线文档 → 想记）",
            contentSummary = "腾讯文档「$label」 → 想记「$targetBox」",
            summaryPrefix = "拉取",
            initialStage = "正在后台通过 MCP 从腾讯文档拉取在线文档「$label」…",
        ) { onProgress ->
            TencentDocsSyncService.manualPull(
                context = context,
                repository = repository,
                folderId = manualFolderId,
                folderName = label,
                targetBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取腾讯在线文档「$label」，离开页面仍会继续执行") }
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
                text = "腾讯文档（云端 MCP）连接配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "通过腾讯文档官方云端 MCP（https://docs.qq.com/openapi/mcp）双向同步「在线文档 / 智能文档」，自动过滤表格、幻灯片、收集表、思维导图与 PDF。支持直接粘贴个人 Token 或完整 mcpServers JSON 配置片段。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "点击获取个人 MCP Token：${TencentDocsConfig.TOKEN_PORTAL_URL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable {
                    runCatching { uriHandler.openUri(TencentDocsConfig.TOKEN_PORTAL_URL) }
                },
            )
            Text(
                text = "腾讯文档 MCP 接入文档：${TencentDocsConfig.MCP_GUIDE_URL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable {
                    runCatching { uriHandler.openUri(TencentDocsConfig.MCP_GUIDE_URL) }
                },
            )
            WantTextField(
                value = endpointInput,
                onValueChange = { endpointInput = it },
                label = "MCP 服务器地址",
                placeholder = TencentDocsConfig.DEFAULT_MCP_ENDPOINT,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "个人 MCP Token（或粘贴 JSON 配置片段）",
                placeholder = "粘贴从 docs.qq.com/open/auth/mcp.html 获取的 Token",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy && tokenInput.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "重新验证并扫描目录" else "验证并扫描目录")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            TencentDocsConfigStore.clear(context)
                            endpointInput = TencentDocsConfig.DEFAULT_MCP_ENDPOINT
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除腾讯文档 MCP 配置") }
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
                    text = "已连接腾讯文档 MCP · 目录 ${cfg.cachedFolders.size} 个 · 规则 ${cfg.rules.size} 条$syncTime",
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
                    text = progressText.ifBlank { "正在连接腾讯文档 MCP…" },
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
                    text = "手动单向拉取（仅在线文档）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                EcosystemOptionDropdown(
                    label = "腾讯文档目录范围",
                    options = spaceOptions,
                    selectedKey = manualFolderId,
                    onSelect = { id, _ -> manualFolderId = id },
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
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "腾讯文档" }}」")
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
                    text = "支持将腾讯文档在线文档目录与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则，也可在「桥接互联」中与其他平台互通。",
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
                            remotePlatformLabel = "腾讯文档",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                TencentDocsConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "tencent_docs",
                                    platformLabel = "腾讯文档",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "腾讯文档「${rule.remoteSpaceName.ifBlank { "全部在线文档" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行腾讯文档规则「${rule.name}」…",
                                ) { onProgress ->
                                    TencentDocsSyncService.runRule(context, repository, rule, onProgress = onProgress)
                                }
                                scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                TencentDocsConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "腾讯文档",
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
                TencentDocsConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
