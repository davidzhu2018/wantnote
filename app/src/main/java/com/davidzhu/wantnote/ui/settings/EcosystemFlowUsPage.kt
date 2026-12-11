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
import com.davidzhu.wantnote.sync.FlowUsConfig
import com.davidzhu.wantnote.sync.FlowUsConfigStore
import com.davidzhu.wantnote.sync.FlowUsSyncService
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
 * 0.43.0：生态互联 → FlowUs（息流）MCP + 密钥双向同步配置页面。
 */
@Composable
internal fun FlowUsSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by FlowUsConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var endpointInput by remember(cfg.endpoint) { mutableStateOf(cfg.resolvedEndpoint()) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember { mutableStateOf(FlowUsSyncService.ALL_PAGES_SENTINEL) }
    var manualBoxName by remember { mutableStateOf("FlowUs") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg.cachedSpaces) { FlowUsSyncService.availableSpaceOptions(cfg) }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
    }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }

    fun verifyAndRefresh() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接 FlowUs 云端 MCP 并扫描授权页面…"
        scope.launch {
            val res = FlowUsSyncService.verifyAndFetchSpaces(context, tokenInput, endpointInput)
            busy = false
            res.fold(
                onSuccess = { spaces ->
                    val (ep, tk) = FlowUsSyncService.parseEndpointAndToken(endpointInput, tokenInput)
                    endpointInput = ep
                    tokenInput = tk
                    snackbar.showSnackbar("FlowUs MCP 连接成功，已发现 ${spaces.size} 个授权页面")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败: ${err.message ?: "未知错误"}")
                },
            )
        }
    }

    fun runManualPull() {
        val label = spaceOptions.firstOrNull { it.first == manualSpaceId }?.second ?: "全部授权页面（默认）"
        val targetBox = manualBoxName.trim().ifBlank { "FlowUs" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "flowus",
            platformLabel = "FlowUs",
            taskType = "手动单向拉取",
            title = "拉取「$label」",
            direction = "单向拉取（FlowUs → 想记）",
            contentSummary = "FlowUs「$label」 → 想记「$targetBox」",
            summaryPrefix = "拉取",
            initialStage = "正在后台从 FlowUs 拉取「$label」…",
        ) { onProgress ->
            FlowUsSyncService.manualPull(
                context = context,
                repository = repository,
                spaceId = manualSpaceId,
                spaceName = label,
                targetBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取 FlowUs「$label」，离开页面仍会继续执行") }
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
                text = "FlowUs（息流）MCP + 密钥配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "配置步骤：\n1. 在 FlowUs「设置 → 已授权应用 → 开发者中心」点击「创建应用插件」，选择关联工作空间并勾选读取/插入/更新权限，创建后复制应用插件密钥；\n2. 打开需要同步的 FlowUs 页面，点击右上角「··· → 添加应用插件」将该插件授权给目标页面（授权页面及其子页面均支持同步）；\n3. 将密钥粘贴到下方输入框（也可直接粘贴含 ?token= 的完整 MCP 地址），点击「验证并扫描页面」即可。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "查看 FlowUs 官方 MCP 接入指南：${FlowUsConfig.MCP_GUIDE_URL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable {
                    runCatching { uriHandler.openUri(FlowUsConfig.MCP_GUIDE_URL) }
                },
            )
            WantTextField(
                value = endpointInput,
                onValueChange = { endpointInput = it },
                label = "FlowUs MCP 地址",
                placeholder = FlowUsConfig.DEFAULT_MCP_ENDPOINT,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "FlowUs 密钥（支持直接粘贴 ?token= 完整地址）",
                placeholder = "粘贴应用插件密钥或完整 MCP 地址",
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
                    Text(if (cfg.isConfigured()) "重新验证并扫描页面" else "验证并扫描页面")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            FlowUsConfigStore.clear(context)
                            endpointInput = FlowUsConfig.DEFAULT_MCP_ENDPOINT
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除 FlowUs 配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("断开")
                    }
                }
            }
            if (cfg.isConfigured()) {
                val wsHint = if (cfg.workspaceLabel.isNotBlank()) "（${cfg.workspaceLabel}）" else ""
                val syncTime = if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已连接 FlowUs MCP$wsHint · 授权页面 ${cfg.cachedSpaces.size} 个 · 规则 ${cfg.rules.size} 条$syncTime",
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
                    text = progressText.ifBlank { "正在连接 FlowUs MCP…" },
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
                    text = "手动单向拉取到想记",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                EcosystemOptionDropdown(
                    label = "FlowUs 页面/空间范围",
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
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "FlowUs" }}」")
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
                    text = "支持将 FlowUs 授权页面/空间与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则，也可在「桥接互联」中与其他平台互通。",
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
                            remotePlatformLabel = "FlowUs",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                FlowUsConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "flowus",
                                    platformLabel = "FlowUs",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "FlowUs「${rule.remoteSpaceName.ifBlank { "全部授权页面" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行 FlowUs 规则「${rule.name}」…",
                                ) { onProgress ->
                                    FlowUsSyncService.runRule(context, repository, rule, onProgress = onProgress)
                                }
                                scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                FlowUsConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "FlowUs",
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
                FlowUsConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
