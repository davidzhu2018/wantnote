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
import com.davidzhu.wantnote.sync.MemosConfig
import com.davidzhu.wantnote.sync.MemosConfigStore
import com.davidzhu.wantnote.sync.MemosSyncService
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
 * 0.43.5：生态互联 → Memos（usememos/memos）双向同步配置页面。
 */
@Composable
internal fun MemosSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by MemosConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var serverUrlInput by remember(cfg.serverUrl) { mutableStateOf(cfg.serverUrl) }
    var tokenInput by remember(cfg.accessToken) { mutableStateOf(cfg.accessToken) }
    var visibility by remember(cfg.defaultVisibility) { mutableStateOf(cfg.defaultVisibility.ifBlank { "PRIVATE" }) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember { mutableStateOf(MemosSyncService.ALL_MEMOS_SENTINEL) }
    var manualBoxName by remember { mutableStateOf("Memos") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg.cachedTags) { MemosSyncService.availableSpaceOptions(cfg) }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
    }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }
    val visibilityOptions = remember {
        listOf(
            "PRIVATE" to "私密（PRIVATE）",
            "PROTECTED" to "站内可见（PROTECTED）",
            "PUBLIC" to "公开（PUBLIC）",
        )
    }

    fun verifyAndRefresh() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接 Memos 服务并扫描标签…"
        scope.launch {
            val res = MemosSyncService.verifyAndFetchSpaces(context, serverUrlInput, tokenInput, visibility)
            busy = false
            res.fold(
                onSuccess = { tags ->
                    serverUrlInput = MemosSyncService.normalizeServerUrl(serverUrlInput)
                    tokenInput = MemosSyncService.normalizeToken(tokenInput)
                    snackbar.showSnackbar("Memos 连接成功，已发现 ${tags.size} 个标签")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败: ${err.message ?: "未知错误"}")
                },
            )
        }
    }

    fun runManualPull() {
        val label = spaceOptions.firstOrNull { it.first == manualSpaceId }?.second ?: "全部备忘录（默认）"
        val targetBox = manualBoxName.trim().ifBlank { "Memos" }
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
            context = context,
            platformKey = "memos",
            platformLabel = "Memos",
            taskType = "手动单向拉取",
            title = "拉取「$label」",
            direction = "单向拉取（Memos → 想记）",
            contentSummary = "Memos「$label」 → 想记「$targetBox」",
            summaryPrefix = "拉取",
            initialStage = "正在后台从 Memos 拉取「$label」…",
        ) { onProgress ->
            MemosSyncService.manualPull(
                context = context,
                repository = repository,
                spaceId = manualSpaceId,
                spaceName = label,
                targetBoxName = targetBox,
                onProgress = onProgress,
            )
        }
        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取 Memos「$label」，离开页面仍会继续执行") }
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
                text = "Memos 服务地址与 Access Token 配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "配置步骤：\n1. 登录你的 Memos 实例（兼容官方 usememos/memos v0.22+ API v1 及早期版本）；\n2. 在 Memos「Settings → My Account → Access Tokens」创建一个新的 Access Token 并复制；\n3. 填写服务器地址（如 https://memos.example.com）与 Token，点击「验证并扫描标签」即可。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "查看 Memos 官方文档：${MemosConfig.DOCS_URL}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.clickable {
                    runCatching { uriHandler.openUri(MemosConfig.DOCS_URL) }
                },
            )
            WantTextField(
                value = serverUrlInput,
                onValueChange = { serverUrlInput = it },
                label = "Memos 服务器地址",
                placeholder = "https://memos.example.com",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "Access Token",
                placeholder = "粘贴 Memos Access Token",
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            EcosystemOptionDropdown(
                label = "推送默认可见性",
                options = visibilityOptions,
                selectedKey = visibility,
                onSelect = { v, _ ->
                    visibility = v
                    if (cfg.isConfigured()) {
                        MemosConfigStore.save(context, cfg.copy(defaultVisibility = v))
                    }
                },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy) "验证中…" else "验证并扫描标签")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            MemosConfigStore.save(context, MemosConfig())
                            serverUrlInput = ""
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除 Memos 配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("清除", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (cfg.isConfigured()) {
                val userHint = cfg.username.takeIf { it.isNotBlank() }?.let { "用户：$it · " }.orEmpty()
                val lastHint = if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已配置（${userHint}已扫描 ${cfg.cachedTags.size} 个标签 · ${cfg.mappings.size} 条同步映射$lastHint）",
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
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(progressText, style = MaterialTheme.typography.bodySmall)
                WantLinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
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
                    text = "手动单向拉取（Memos → 想记）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                EcosystemOptionDropdown(
                    label = "Memos 范围 / 标签",
                    options = spaceOptions,
                    selectedKey = manualSpaceId,
                    onSelect = { id, _ -> manualSpaceId = id },
                )
                EcosystemOptionDropdown(
                    label = "导入到想记卡片盒",
                    options = if (boxOptions.any { it.first == manualBoxName }) boxOptions else (listOf(manualBoxName to manualBoxName) + boxOptions),
                    selectedKey = manualBoxName,
                    onSelect = { id, _ -> manualBoxName = id },
                )
                WantButton(
                    onClick = { runManualPull() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("立即拉取到想记")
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "同步规则（单向 / 双向）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    WantTextButton(
                        onClick = {
                            editingRule = null
                            showRuleEditor = true
                        },
                    ) { Text("+ 新建规则") }
                }
                if (cfg.rules.isEmpty()) {
                    Text(
                        text = "尚未创建同步规则。点击「+ 新建规则」可建立 Memos 标签/全部备忘录与想记卡片盒的双向同步映射。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.65f))
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = rule.name.ifBlank { "${rule.remoteSpaceName} ↔ ${rule.localBoxName}" },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${rule.direction.label} · Memos「${rule.remoteSpaceName.ifBlank { "全部备忘录" }}」 ↔ 想记「${rule.localBoxName}」" +
                                    (if (rule.tagFilter.isNotBlank()) " · 标签 #${rule.tagFilter}" else ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (rule.lastStatus.isNotBlank()) {
                                Text(
                                    text = "${rule.lastStatus}${if (rule.lastRunAt > 0L) "（${Dates.formatTime(rule.lastRunAt)}）" else ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WantButton(
                                    onClick = {
                                        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                            context = context,
                                            platformKey = "memos",
                                            platformLabel = "Memos",
                                            taskType = "同步规则",
                                            title = rule.name.ifBlank { rule.localBoxName },
                                            direction = rule.direction.label,
                                            contentSummary = "Memos「${rule.remoteSpaceName.ifBlank { "全部备忘录" }}」 ↔ 想记「${rule.localBoxName}」",
                                            summaryPrefix = "同步",
                                            initialStage = "正在后台执行 Memos 同步规则…",
                                        ) { onProgress ->
                                            MemosSyncService.runRule(context, repository, rule, onProgress = onProgress)
                                        }
                                        scope.launch { snackbar.showSnackbar("已提交后台同步任务「${rule.name.ifBlank { rule.localBoxName }}」") }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text("立即同步") }
                                WantTextButton(
                                    onClick = {
                                        editingRule = rule
                                        showRuleEditor = true
                                    },
                                ) { Text("编辑") }
                                WantTextButton(
                                    onClick = {
                                        MemosConfigStore.save(context, cfg.copy(rules = cfg.rules.filterNot { it.id == rule.id }))
                                        scope.launch { snackbar.showSnackbar("已删除规则") }
                                    },
                                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleEditor) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "Memos",
            remoteSpaces = spaceOptions,
            localBoxes = boxNames,
            initial = editingRule,
            onDismiss = { showRuleEditor = false },
            onSave = { savedRule ->
                val latest = MemosConfigStore.load(context)
                val next = if (latest.rules.any { it.id == savedRule.id }) {
                    latest.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    latest.rules + savedRule
                }
                MemosConfigStore.save(context, latest.copy(rules = next))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar("已保存 Memos 同步规则") }
            },
        )
    }
}
