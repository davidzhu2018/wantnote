package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.ImaConfigStore
import com.davidzhu.wantnote.sync.ImaSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.39.0：生态互联 → 腾讯 IMA 双向同步与自定义规则配置页面。
 */
@Composable
internal fun ImaSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val cfg by ImaConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxes = remember(boxes) { boxes.map { it.name }.filter { it.isNotBlank() } }

    var clientIdInput by remember(cfg.clientId) { mutableStateOf(cfg.clientId) }
    var apiKeyInput by remember(cfg.apiKey) { mutableStateOf(cfg.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }

    var manualFolderId by remember(cfg.cachedNotebooks) {
        mutableStateOf(cfg.cachedNotebooks.firstOrNull()?.folderId ?: ImaSyncService.ALL_NOTES_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("IMA") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var disconnectConfirmOpen by remember { mutableStateOf(false) }

    val notebookOptions = remember(cfg.cachedNotebooks) {
        listOf(ImaSyncService.ALL_NOTES_SENTINEL to "全部 IMA 笔记") +
            cfg.cachedNotebooks.map { nb ->
                val countSuffix = if (nb.noteNumber > 0) " (${nb.noteNumber})" else ""
                nb.folderId to "${nb.name}$countSuffix"
            }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在腾讯 ima 开放接口页（ima.qq.com/agent-interface）获取 Client ID 和 API Key 填入下方（API Key 仅展示一次，本机加密保存），即可在 IMA 笔记本与想记卡片盒之间进行单向拉取、单向推送或双向同步。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 凭证配置卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("IMA OpenAPI 凭证", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                WantTextButton(onClick = { showApiKey = !showApiKey }) {
                    Text(if (showApiKey) "隐藏 Key" else "显示 Key")
                }
            }
            WantTextField(
                value = clientIdInput,
                onValueChange = { clientIdInput = it },
                label = "Client ID",
                placeholder = "粘贴 ima-openapi-clientid",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it },
                label = "API Key",
                placeholder = "粘贴 ima-openapi-apikey",
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (cfg.isConfigured()) {
                Text(
                    text = "已连接 IMA · 笔记本 ${cfg.cachedNotebooks.size} 个 · 同步规则 ${cfg.rules.size} 条" +
                        if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF10B981),
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        val cleanCid = clientIdInput.trim()
                        val cleanKey = apiKeyInput.trim()
                        if (cleanCid.isEmpty() || cleanKey.isEmpty()) {
                            scope.launch { snackbar.showSnackbar("请填写 Client ID 和 API Key") }
                            return@WantButton
                        }
                        busy = true
                        progress = 0.25f
                        stage = "正在验证 IMA 凭证并拉取笔记本列表…"
                        statusBanner = null
                        scope.launch {
                            val res = ImaSyncService.verifyAndFetchNotebooks(cleanCid, cleanKey)
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { nbs ->
                                    ImaConfigStore.save(
                                        context,
                                        cfg.copy(
                                            clientId = cleanCid,
                                            apiKey = cleanKey,
                                            cachedNotebooks = nbs,
                                        ),
                                    )
                                    val msg = "连接成功，已获取到 ${nbs.size} 个 IMA 笔记本"
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "连接 IMA 失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy && stage.contains("验证")) "验证中…" else "保存并拉取笔记本")
                }
                WantButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ImaSyncService.AGENT_INTERFACE_URL)))
                        }.onFailure {
                            scope.launch { snackbar.showSnackbar("请手动访问 ${ImaSyncService.AGENT_INTERFACE_URL}") }
                        }
                    },
                ) {
                    Text("获取凭证")
                }
            }
        }

        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stage.ifBlank { "正在同步 IMA…" }, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                )
            }
        }
        statusBanner?.let { (ok, msg) ->
            Text(
                text = if (ok) "✓ $msg" else "✗ $msg",
                style = MaterialTheme.typography.bodySmall,
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }

        if (cfg.isConfigured()) {
            // 手动单向拉取卡片
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("手动单向拉取（IMA 笔记本 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    notebookOptions.forEach { (id, label) ->
                        WantFilterChip(
                            selected = manualFolderId == id,
                            onClick = { manualFolderId = id },
                            label = { Text(label) },
                        )
                    }
                }
                if (localBoxes.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        localBoxes.forEach { b ->
                            WantFilterChip(
                                selected = manualBoxName == b,
                                onClick = { manualBoxName = b },
                                label = { Text(b) },
                            )
                        }
                    }
                }
                WantTextField(
                    value = manualBoxName,
                    onValueChange = { manualBoxName = it },
                    placeholder = "输入或选择本地卡片盒名称（不存在将自动创建）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        val label = notebookOptions.firstOrNull { it.first == manualFolderId }?.second ?: "全部 IMA 笔记"
                        busy = true
                        progress = 0.05f
                        stage = "正在启动 IMA 单向拉取…"
                        statusBanner = null
                        scope.launch {
                            val res = ImaSyncService.manualPullFromNotebook(
                                context = context,
                                repository = repository,
                                folderId = manualFolderId,
                                folderName = label,
                                localBoxName = manualBoxName.trim().ifBlank { "IMA" },
                                onProgress = { p, s -> progress = p; stage = s },
                            )
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { rep ->
                                    val msg = rep.summary("IMA 拉取")
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "IMA 拉取失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("立即拉取到卡片盒")
                }
            }

            // 自定义同步规则（参考语雀双向同步）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("自定义同步规则（${cfg.rules.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WantButton(
                        onClick = {
                            editingRule = null
                            showRuleDialog = true
                        },
                        enabled = !busy,
                    ) { Text("新建规则") }
                    if (cfg.rules.any { it.enabled }) {
                        WantButton(
                            onClick = {
                                if (busy) return@WantButton
                                busy = true
                                progress = 0.05f
                                stage = "正在顺序执行全部已启用规则…"
                                statusBanner = null
                                scope.launch {
                                    val enabledRules = cfg.rules.filter { it.enabled }
                                    var okCount = 0
                                    var failMsg = ""
                                    for ((idx, r) in enabledRules.withIndex()) {
                                        stage = "执行规则 (${idx + 1}/${enabledRules.size})：${r.name}"
                                        val res = ImaSyncService.runRule(context, repository, r, persistRuleStatus = true) { p, s ->
                                            progress = (idx + p) / enabledRules.size.coerceAtLeast(1)
                                            stage = s
                                        }
                                        res.fold(
                                            onSuccess = { okCount += 1 },
                                            onFailure = { e -> failMsg = e.message.orEmpty() },
                                        )
                                    }
                                    busy = false
                                    stage = ""
                                    val msg = if (failMsg.isBlank()) {
                                        "已完成全部 $okCount 条 IMA 同步规则"
                                    } else {
                                        "已执行 $okCount/${enabledRules.size} 条规则（失败：$failMsg）"
                                    }
                                    statusBanner = failMsg.isBlank() to msg
                                    snackbar.showSnackbar(msg)
                                }
                            },
                            enabled = !busy,
                        ) { Text("执行全部") }
                    }
                }
            }

            if (cfg.rules.isEmpty()) {
                Text(
                    text = "暂无自定义同步规则。点击「新建规则」即可配置指定 IMA 笔记本与想记卡片盒的单向拉取、单向推送或双向同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                cfg.rules.forEach { rule ->
                    ExternalSyncRuleCard(
                        rule = rule,
                        remotePlatformLabel = "IMA",
                        busy = busy,
                        onToggle = { enabled ->
                            val next = cfg.copy(rules = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                            ImaConfigStore.save(context, next)
                        },
                        onRunNow = {
                            if (busy) return@ExternalSyncRuleCard
                            busy = true
                            progress = 0.05f
                            stage = "正在执行规则「${rule.name}」…"
                            statusBanner = null
                            scope.launch {
                                val res = ImaSyncService.runRule(context, repository, rule, persistRuleStatus = true) { p, s ->
                                    progress = p
                                    stage = s
                                }
                                busy = false
                                stage = ""
                                res.fold(
                                    onSuccess = { rep ->
                                        val msg = rep.summary("规则「${rule.name}」")
                                        statusBanner = true to msg
                                        snackbar.showSnackbar(msg)
                                    },
                                    onFailure = { err ->
                                        val m = err.message ?: "规则执行失败"
                                        statusBanner = false to m
                                        snackbar.showSnackbar(m)
                                    },
                                )
                            }
                        },
                        onEdit = {
                            editingRule = rule
                            showRuleDialog = true
                        },
                        onDelete = {
                            ImaConfigStore.save(context, cfg.copy(rules = cfg.rules.filterNot { it.id == rule.id }))
                            scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                        },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f))
                    .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .clickable(enabled = !busy) { disconnectConfirmOpen = true }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "断开 IMA",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleDialog) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "IMA 笔记本",
            remoteSpaces = notebookOptions,
            localBoxes = localBoxes,
            initial = editingRule,
            onDismiss = { showRuleDialog = false },
            onSave = { newRule ->
                val exists = cfg.rules.any { it.id == newRule.id }
                val updatedList = if (exists) {
                    cfg.rules.map { if (it.id == newRule.id) newRule else it }
                } else {
                    cfg.rules + newRule
                }
                ImaConfigStore.save(context, cfg.copy(rules = updatedList))
                showRuleDialog = false
                scope.launch { snackbar.showSnackbar("已保存 IMA 同步规则「${newRule.name}」") }
            },
        )
    }

    if (disconnectConfirmOpen) {
        WantAlertDialog(
            onDismissRequest = { disconnectConfirmOpen = false },
            title = { Text("断开 IMA 连接") },
            text = { Text("断开后将清除本机加密保存的 Client ID、API Key 与同步规则，不会影响 IMA 中已有的笔记。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        disconnectConfirmOpen = false
                        ImaConfigStore.clear(context)
                        clientIdInput = ""
                        apiKeyInput = ""
                        statusBanner = null
                        scope.launch { snackbar.showSnackbar("已断开 IMA 连接") }
                    },
                ) { Text("确认断开") }
            },
            dismissButton = {
                WantTextButton(onClick = { disconnectConfirmOpen = false }) { Text("取消") }
            },
        )
    }
}
