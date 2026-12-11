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
import com.davidzhu.wantnote.WantNoteApplication
import com.davidzhu.wantnote.sync.EdgeEverConfig
import com.davidzhu.wantnote.sync.EdgeEverConfigStore
import com.davidzhu.wantnote.sync.EdgeEverSyncService
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import com.davidzhu.wantnote.data.Dates
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.43.6：生态互联 · EdgeEver（自托管知识库）MCP 双向同步子页。
 */
@Composable
fun EdgeEverSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val app = context.applicationContext as WantNoteApplication
    val repository = app.repository
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    val cfg by EdgeEverConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val boxNames = remember(boxes) { boxes.map { it.name }.ifEmpty { listOf("EdgeEver") } }

    var mcpJsonInput by remember { mutableStateOf("") }
    var endpointInput by remember(cfg.mcpEndpoint) { mutableStateOf(cfg.mcpEndpoint) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember(cfg.cachedNotebooks) {
        mutableStateOf(cfg.cachedNotebooks.firstOrNull()?.id ?: EdgeEverSyncService.ALL_NOTEBOOKS_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("EdgeEver") }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleEditor by remember { mutableStateOf(false) }

    val spaceOptions = remember(cfg.cachedNotebooks) { EdgeEverSyncService.availableSpaceOptions(cfg) }
    val boxOptions = remember(boxNames) {
        val list = boxNames.map { it to it }.toMutableList()
        if (list.none { it.first == "EdgeEver" }) list.add(0, "EdgeEver" to "EdgeEver（自动创建）")
        list
    }

    fun parseJsonSnippet() {
        val parsed = EdgeEverSyncService.parseMcpConfigJson(mcpJsonInput)
        if (parsed == null) {
            scope.launch { snackbar.showSnackbar("未能从 JSON 中解析出 url 或 Authorization Token，请检查格式") }
            return
        }
        val (ep, tok) = parsed
        if (ep.isNotBlank()) endpointInput = ep
        if (tok.isNotBlank()) tokenInput = tok
        scope.launch { snackbar.showSnackbar("已自动填入 MCP 地址与 Token，点击「验证并扫描笔记本」即可连接") }
    }

    fun verifyAndRefresh() {
        if (busy) return
        // 若用户只粘贴了 JSON 尚未点解析，验证时自动顺手解析一次
        if ((endpointInput.isBlank() || tokenInput.isBlank()) && mcpJsonInput.trim().startsWith("{")) {
            EdgeEverSyncService.parseMcpConfigJson(mcpJsonInput)?.let { (ep, tok) ->
                if (endpointInput.isBlank() && ep.isNotBlank()) endpointInput = ep
                if (tokenInput.isBlank() && tok.isNotBlank()) tokenInput = tok
            }
        }
        busy = true
        progress = 0.25f
        progressText = "正在连接 EdgeEver MCP 并扫描笔记本…"
        scope.launch {
            val res = EdgeEverSyncService.verifyAndFetchSpaces(context, endpointInput, tokenInput)
            busy = false
            res.fold(
                onSuccess = { nbs ->
                    val latest = EdgeEverConfigStore.load(context)
                    endpointInput = latest.mcpEndpoint
                    tokenInput = latest.apiToken
                    if (nbs.isNotEmpty() && manualSpaceId == EdgeEverSyncService.ALL_NOTEBOOKS_SENTINEL) {
                        manualSpaceId = nbs.first().id
                    }
                    snackbar.showSnackbar("EdgeEver MCP 验证成功，共发现 ${nbs.size} 个笔记本")
                },
                onFailure = { e ->
                    snackbar.showSnackbar(e.message ?: "EdgeEver MCP 验证失败")
                },
            )
        }
    }

    fun runManualPull() {
        if (!cfg.isConfigured()) {
            scope.launch { snackbar.showSnackbar("请先配置 EdgeEver MCP 地址与 Access Token") }
            return
        }
        val spaceName = spaceOptions.firstOrNull { it.first == manualSpaceId }?.second ?: "全部笔记本（默认）"
        val targetBox = manualBoxName.trim().ifBlank { "EdgeEver" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "edgeever",
            platformLabel = "EdgeEver",
            taskType = "手动拉取",
            title = "拉取到「$targetBox」",
            direction = "EdgeEver → 想记",
            contentSummary = "笔记本：$spaceName → 卡片盒：$targetBox",
            summaryPrefix = "拉取",
            initialStage = "正在后台拉取 EdgeEver 笔记…",
        ) { onProgress ->
            EdgeEverSyncService.manualPull(
                context = context,
                repository = repository,
                spaceId = manualSpaceId,
                spaceName = spaceName,
                targetBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务，可在右上角「同步历史」查看进度") }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. MCP 连接配置卡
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
                text = "EdgeEver Remote MCP 配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "配置步骤：\n1. 在 EdgeEver 网页/客户端打开「个人中心 → API / MCP」，创建一个具备读写权限（read:notebooks, read:memos, write:memos）的 API Token；\n2. 可直接把官方生成的 mcpServers JSON 粘贴到下方一键解析，或手动填写 MCP 地址（如 https://xxx.workers.dev/mcp）与 Token；\n3. 点击「验证并扫描笔记本」后即可创建双向同步规则或加入桥接平台池。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "查看 EdgeEver 官方项目文档：${EdgeEverConfig.DOCS_URL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable {
                    runCatching { uriHandler.openUri(EdgeEverConfig.DOCS_URL) }
                },
            )
            WantTextField(
                value = mcpJsonInput,
                onValueChange = { mcpJsonInput = it },
                label = "快捷粘贴 MCP 配置 JSON（可选）",
                placeholder = "{\"mcpServers\":{\"edgeever\":{\"url\":\"https://.../mcp\",\"headers\":{\"Authorization\":\"Bearer ...\"}}}}",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            if (mcpJsonInput.isNotBlank()) {
                WantTextButton(
                    onClick = { parseJsonSnippet() },
                    enabled = !busy,
                ) {
                    Text("一键解析 JSON 到下方地址与 Token")
                }
            }
            WantTextField(
                value = endpointInput,
                onValueChange = { endpointInput = it },
                label = "EdgeEver MCP 地址",
                placeholder = "https://edgeever.example.workers.dev/mcp",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "Access Token（无需手写 Bearer 前缀）",
                placeholder = "粘贴 EdgeEver API / MCP Token",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy && (tokenInput.isNotBlank() || mcpJsonInput.isNotBlank()),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "重新验证并扫描笔记本" else "验证并扫描笔记本")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            EdgeEverConfigStore.clear(context)
                            mcpJsonInput = ""
                            endpointInput = ""
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除 EdgeEver 配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("断开", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (cfg.isConfigured()) {
                val userHint = cfg.username.takeIf { it.isNotBlank() }?.let { "账号：$it · " }.orEmpty()
                val syncTime = if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已连接 EdgeEver MCP（${userHint}笔记本 ${cfg.cachedNotebooks.size} 个 · 规则 ${cfg.rules.size} 条$syncTime）",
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
                    text = progressText.ifBlank { "正在连接 EdgeEver MCP…" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (cfg.isConfigured()) {
            // 2. 手动单向拉取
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
                    label = "EdgeEver 笔记本范围",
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
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "EdgeEver" }}」")
                }
            }

            // 3. 双向同步规则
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
                    text = "支持将 EdgeEver 笔记本与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则，也可在「桥接互联」中与其他平台互通。",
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
                            remotePlatformLabel = "EdgeEver",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                EdgeEverConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "edgeever",
                                    platformLabel = "EdgeEver",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "EdgeEver「${rule.remoteSpaceName.ifBlank { "全部笔记本" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行 EdgeEver 规则「${rule.name}」…",
                                ) { onProgress ->
                                    EdgeEverSyncService.runRule(context, repository, rule, onProgress = onProgress)
                                }
                                scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                EdgeEverConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "EdgeEver",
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
                EdgeEverConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
