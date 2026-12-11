package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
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
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.LinkoConfig
import com.davidzhu.wantnote.sync.LinkoConfigStore
import com.davidzhu.wantnote.sync.LinkoSyncService
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.43.9：生态互联 · Linko（https://www.linko.study/mcp）Remote MCP 双向同步子页。
 */
@Composable
fun LinkoSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val app = context.applicationContext as WantNoteApplication
    val repository = app.repository
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    val cfg by LinkoConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val boxNames = remember(boxes) { boxes.map { it.name }.ifEmpty { listOf("Linko") } }

    var endpointInput by remember(cfg.mcpEndpoint) { mutableStateOf(cfg.mcpEndpoint.ifBlank { LinkoConfig.DEFAULT_MCP_ENDPOINT }) }
    var tokenInput by remember(cfg.accessToken) { mutableStateOf(cfg.accessToken) }
    var showAdvancedToken by remember { mutableStateOf(false) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember(cfg.cachedSpaces) {
        mutableStateOf(cfg.cachedSpaces.firstOrNull()?.id ?: LinkoSyncService.ALL_TOPICS_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("Linko") }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleEditor by remember { mutableStateOf(false) }

    val spaceOptions = remember(cfg.cachedSpaces) { LinkoSyncService.availableSpaceOptions(cfg) }
    val boxOptions = remember(boxNames) {
        val list = boxNames.map { it to it }.toMutableList()
        if (list.none { it.first == "Linko" }) list.add(0, "Linko" to "Linko（自动创建）")
        list
    }

    fun startOAuthLogin() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在向 Linko 发起 OAuth 2.1 安全授权，请在浏览器中完成登录…"
        scope.launch {
            val res = LinkoSyncService.authorizeWithBrowser(
                context = context,
                rawEndpoint = endpointInput,
                onLaunchAuthUrl = { url ->
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }.onFailure {
                        uriHandler.openUri(url)
                    }
                },
            )
            busy = false
            res.fold(
                onSuccess = { spaces ->
                    val latest = LinkoConfigStore.load(context)
                    endpointInput = latest.mcpEndpoint
                    tokenInput = latest.accessToken
                    snackbar.showSnackbar("Linko 授权登录成功，发现 ${spaces.size} 个主题/标签")
                },
                onFailure = { e ->
                    snackbar.showSnackbar(e.message ?: "Linko 授权登录失败")
                },
            )
        }
    }

    fun verifyAndRefresh() {
        if (busy) return
        if (tokenInput.trim().startsWith("{")) {
            LinkoSyncService.parseMcpConfigJson(tokenInput)?.let { (ep, tok) ->
                if (ep.isNotBlank()) endpointInput = ep
                if (tok.isNotBlank()) tokenInput = tok
            }
        }
        busy = true
        progress = 0.25f
        progressText = "正在验证 Linko MCP 连接并扫描主题与标签…"
        scope.launch {
            val res = LinkoSyncService.verifyAndFetchSpaces(context, endpointInput, tokenInput)
            busy = false
            res.fold(
                onSuccess = { spaces ->
                    val latest = LinkoConfigStore.load(context)
                    endpointInput = latest.mcpEndpoint
                    tokenInput = latest.accessToken
                    snackbar.showSnackbar("Linko MCP 验证成功，发现 ${spaces.size} 个主题/标签")
                },
                onFailure = { e ->
                    snackbar.showSnackbar(e.message ?: "Linko MCP 验证失败")
                },
            )
        }
    }

    fun runManualPull() {
        if (!cfg.isConfigured()) {
            scope.launch { snackbar.showSnackbar("请先完成 Linko 授权登录或配置 Access Token") }
            return
        }
        val spaceName = spaceOptions.firstOrNull { it.first == manualSpaceId }?.second ?: "全部笔记（默认）"
        val targetBox = manualBoxName.trim().ifBlank { "Linko" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "linko",
            platformLabel = "Linko",
            taskType = "手动拉取",
            title = "拉取到「$targetBox」",
            direction = "Linko → 想记",
            contentSummary = "范围：$spaceName → 卡片盒：$targetBox",
            summaryPrefix = "拉取",
            initialStage = "正在后台拉取 Linko 笔记…",
        ) { onProgress ->
            LinkoSyncService.manualPull(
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
        // 1. OAuth 2.1 + Remote MCP 连接配置卡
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
                text = "Linko Remote MCP 连接",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "连接步骤：\n1. Linko 官方 MCP（https://mcp.linko.study/mcp）免费向所有 Free / Pro 用户开放，采用 OAuth 2.1（PKCE）安全登录；\n2. 点击下方「浏览器一键授权登录」，在打开的 Linko 页面使用邮箱、Google 或 Apple 账号登录并同意授权，即可自动返回想记；\n3. 授权完成后可创建单向/双向同步规则、发送单条笔记，或将 Linko 加入跨平台桥接平台池。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "查看 Linko 官方 MCP 文档 ↗",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable { runCatching { uriHandler.openUri(LinkoConfig.DOCS_URL) } },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = { startOAuthLogin() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "重新浏览器授权登录" else "浏览器一键授权登录")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = { verifyAndRefresh() },
                        enabled = !busy,
                    ) { Text("刷新主题/标签") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = if (showAdvancedToken) "收起高级配置 ▲" else "高级配置（自定义端点 / 手动 Token） ▼",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { showAdvancedToken = !showAdvancedToken },
                )
                if (cfg.isConfigured()) {
                    Text(
                        text = "断开连接",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.clickable {
                            LinkoConfigStore.clear(context)
                            endpointInput = LinkoConfig.DEFAULT_MCP_ENDPOINT
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除 Linko 授权配置") }
                        },
                    )
                }
            }

            if (showAdvancedToken) {
                WantTextField(
                    value = endpointInput,
                    onValueChange = { endpointInput = it },
                    label = "MCP 端点地址",
                    placeholder = LinkoConfig.DEFAULT_MCP_ENDPOINT,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = "Access Token（或直接粘贴 MCP JSON，可选）",
                    placeholder = "Bearer Token 或 mcpServers JSON",
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy && (tokenInput.isNotBlank() || cfg.isConfigured()),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("验证并扫描主题/标签")
                }
            }

            if (busy) {
                WantLinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                if (progressText.isNotBlank()) {
                    Text(
                        text = progressText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (cfg.isConfigured()) {
                val authLabel = if (cfg.refreshToken.isNotBlank()) "OAuth 2.1（支持自动续期）" else "Access Token"
                val syncSuffix = if (cfg.lastSyncAt > 0L) " · 上次同步：${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已连接（$authLabel） · ${cfg.cachedSpaces.size} 个主题/标签$syncSuffix",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // 2. 手动单向拉取卡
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
                text = "手动单向拉取（Linko → 想记）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "按选定的 Linko 主题/标签拉取笔记到指定卡片盒，自动去重，不覆盖远端内容。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            EcosystemOptionDropdown(
                label = "来源范围（Linko 主题/标签）",
                selectedKey = manualSpaceId,
                options = spaceOptions,
                onSelect = { id, _ -> manualSpaceId = id },
            )
            EcosystemOptionDropdown(
                label = "目标卡片盒",
                selectedKey = manualBoxName,
                options = boxOptions,
                onSelect = { id, _ -> manualBoxName = id },
            )
            WantButton(
                onClick = { runManualPull() },
                enabled = !busy && cfg.isConfigured(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("立即拉取 Linko 笔记") }
        }

        // 3. 同步规则卡
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = "同步规则（${cfg.rules.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                WantTextButton(
                    onClick = {
                        editingRule = null
                        showRuleEditor = true
                    },
                    enabled = cfg.isConfigured(),
                ) { Text("+ 新建规则") }
            }

            if (cfg.rules.isEmpty()) {
                Text(
                    text = "暂未创建同步规则。可指定 Linko 主题/标签与本地卡片盒，支持单向拉取、单向推送或双向同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                cfg.rules.forEach { rule ->
                    ExternalSyncRuleCard(
                        rule = rule,
                        remotePlatformLabel = "Linko",
                        busy = busy,
                        onToggle = { enabled ->
                            val latest = LinkoConfigStore.load(context)
                            LinkoConfigStore.save(context, latest.copy(rules = latest.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }))
                        },
                        onRunNow = {
                            com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                context = context,
                                platformKey = "linko",
                                platformLabel = "Linko",
                                taskType = "同步规则",
                                title = rule.name.ifBlank { "Linko 同步规则" },
                                direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                contentSummary = "Linko「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」 ↔ 想记「${rule.localBoxName}」",
                                summaryPrefix = "同步",
                                initialStage = "正在后台执行 Linko 规则同步…",
                            ) { onProgress ->
                                LinkoSyncService.runRule(context, repository, rule, persistRuleStatus = true, onProgress = onProgress)
                            }
                            scope.launch { snackbar.showSnackbar("已提交后台任务，可在右上角「同步历史」查看进度") }
                        },
                        onEdit = {
                            editingRule = rule
                            showRuleEditor = true
                        },
                        onDelete = {
                            val latest = LinkoConfigStore.load(context)
                            LinkoConfigStore.save(context, latest.copy(rules = latest.rules.filterNot { it.id == rule.id }))
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showRuleEditor) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "Linko",
            remoteSpaces = spaceOptions,
            localBoxes = boxNames,
            initial = editingRule,
            onDismiss = { showRuleEditor = false },
            onSave = { saved ->
                val latest = LinkoConfigStore.load(context)
                val updated = if (latest.rules.any { it.id == saved.id }) {
                    latest.rules.map { if (it.id == saved.id) saved else it }
                } else {
                    latest.rules + saved
                }
                LinkoConfigStore.save(context, latest.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar("已保存 Linko 同步规则「${saved.name}」") }
            },
        )
    }
}
