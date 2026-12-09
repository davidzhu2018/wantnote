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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.SiyuanConfigStore
import com.davidzhu.wantnote.sync.SiyuanSyncService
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
 * 0.38.9：生态互联 → 思源笔记（SiYuan）双向同步与自定义规则页面。
 *
 * 参考配置字段：网络地址（如 192.168.3.106）、端口号（默认 6806）、API token、可选子笔记本路径，
 * 并附「使用说明」跳转（https://docs.xmnote.com/#/export/siyuan）。
 */
@Composable
internal fun SiyuanSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val cfg by SiyuanConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxes = remember(boxes) { boxes.map { it.name }.filter { it.isNotBlank() } }

    var hostInput by remember(cfg.host) { mutableStateOf(cfg.host) }
    var portInput by remember(cfg.port) { mutableStateOf(cfg.port.ifBlank { "6806" }) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }
    var subPathInput by remember(cfg.subNotebookPath) { mutableStateOf(cfg.subNotebookPath) }
    var showToken by remember { mutableStateOf(false) }

    var manualNotebookId by remember(cfg.cachedNotebooks) {
        mutableStateOf(cfg.cachedNotebooks.firstOrNull()?.id.orEmpty())
    }
    var manualBoxName by remember { mutableStateOf("思源笔记") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var disconnectConfirmOpen by remember { mutableStateOf(false) }

    val notebookOptions = remember(cfg.cachedNotebooks) {
        cfg.cachedNotebooks.map { it.id to it.name }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在思源笔记「设置 → 关于」中开启网络伺服并复制 API token，填入局域网/公网地址与端口（默认 6806），即可实现思源笔记本与想记卡片盒的双向同步。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 连接配置卡片（与截图字段一致：子笔记本 / 网络地址 / 端口号 / API token / 使用说明）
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
                Text("思源笔记连接配置", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                WantTextButton(onClick = { showToken = !showToken }) {
                    Text(if (showToken) "隐藏 token" else "显示 token")
                }
            }
            WantTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = "网络地址",
                placeholder = "例如：192.168.3.106 或 https://siyuan.example.com",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = portInput,
                onValueChange = { portInput = it },
                label = "端口号",
                placeholder = "6806",
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "API token",
                placeholder = "在思源「设置 → 关于 → API token」中复制",
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = subPathInput,
                onValueChange = { subPathInput = it },
                label = "子笔记本 / 子路径（可选）",
                placeholder = "留空则直接同步到笔记本根目录，如：想记同步",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (cfg.isConfigured()) {
                Text(
                    text = "已连接思源笔记（${cfg.host}:${cfg.port}）· 笔记本 ${cfg.cachedNotebooks.size} 个 · 同步规则 ${cfg.rules.size} 条" +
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
                        val cleanHost = hostInput.trim()
                        val cleanPort = portInput.trim().ifBlank { "6806" }
                        val cleanToken = tokenInput.trim()
                        val cleanSub = subPathInput.trim().trim('/')
                        if (cleanHost.isEmpty() || cleanToken.isEmpty()) {
                            scope.launch { snackbar.showSnackbar("请填写网络地址与 API token") }
                            return@WantButton
                        }
                        busy = true
                        progress = 0.25f
                        stage = "正在连接思源笔记并拉取笔记本列表…"
                        statusBanner = null
                        scope.launch {
                            val res = SiyuanSyncService.verifyAndFetchNotebooks(cleanHost, cleanPort, cleanToken)
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { nbs ->
                                    SiyuanConfigStore.save(
                                        context,
                                        cfg.copy(
                                            host = cleanHost,
                                            port = cleanPort,
                                            apiToken = cleanToken,
                                            subNotebookPath = cleanSub,
                                            cachedNotebooks = nbs,
                                        ),
                                    )
                                    if (manualNotebookId.isBlank()) {
                                        manualNotebookId = nbs.firstOrNull()?.id.orEmpty()
                                    }
                                    val msg = "连接成功，已获取到 ${nbs.size} 个思源笔记本"
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "连接思源笔记失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy && stage.contains("连接")) "连接中…" else "保存并拉取笔记本")
                }
                WantButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SiyuanSyncService.DOCS_URL)))
                        }.onFailure {
                            scope.launch { snackbar.showSnackbar("请手动访问 ${SiyuanSyncService.DOCS_URL}") }
                        }
                    },
                ) {
                    Text("使用说明")
                }
            }
        }

        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stage.ifBlank { "正在同步思源笔记…" }, style = MaterialTheme.typography.bodySmall)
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
                Text("手动单向拉取（思源笔记本 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (cfg.cachedNotebooks.isEmpty()) {
                    Text(
                        text = "请先点击上方「保存并拉取笔记本」获取思源笔记本列表。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        cfg.cachedNotebooks.forEach { nb ->
                            WantFilterChip(
                                selected = manualNotebookId == nb.id,
                                onClick = { manualNotebookId = nb.id },
                                label = { Text(nb.name) },
                            )
                        }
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
                        val nb = cfg.cachedNotebooks.firstOrNull { it.id == manualNotebookId }
                        if (nb == null) {
                            scope.launch { snackbar.showSnackbar("请先选择一个思源笔记本") }
                            return@WantButton
                        }
                        busy = true
                        progress = 0.05f
                        stage = "正在启动思源单向拉取…"
                        statusBanner = null
                        scope.launch {
                            val res = SiyuanSyncService.manualPullFromNotebook(
                                context = context,
                                repository = repository,
                                notebookId = nb.id,
                                notebookName = nb.name,
                                localBoxName = manualBoxName.trim().ifBlank { "思源笔记" },
                                onProgress = { p, s -> progress = p; stage = s },
                            )
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { rep ->
                                    val msg = rep.summary("思源拉取")
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "思源拉取失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy && cfg.cachedNotebooks.isNotEmpty(),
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
                                        val res = SiyuanSyncService.runRule(context, repository, r, persistRuleStatus = true) { p, s ->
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
                                        "已完成全部 $okCount 条思源同步规则"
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
                    text = "暂无自定义同步规则。点击「新建规则」即可配置指定思源笔记本与想记卡片盒的单向拉取、单向推送或双向同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                cfg.rules.forEach { rule ->
                    ExternalSyncRuleCard(
                        rule = rule,
                        remotePlatformLabel = "思源",
                        busy = busy,
                        onToggle = { enabled ->
                            val next = cfg.copy(rules = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                            SiyuanConfigStore.save(context, next)
                        },
                        onRunNow = {
                            if (busy) return@ExternalSyncRuleCard
                            busy = true
                            progress = 0.05f
                            stage = "正在执行规则「${rule.name}」…"
                            statusBanner = null
                            scope.launch {
                                val res = SiyuanSyncService.runRule(context, repository, rule, persistRuleStatus = true) { p, s ->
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
                            SiyuanConfigStore.save(context, cfg.copy(rules = cfg.rules.filterNot { it.id == rule.id }))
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
                    text = "断开 思源笔记",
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
            platformLabel = "思源笔记本",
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
                SiyuanConfigStore.save(context, cfg.copy(rules = updatedList))
                showRuleDialog = false
                scope.launch { snackbar.showSnackbar("已保存思源同步规则「${newRule.name}」") }
            },
        )
    }

    if (disconnectConfirmOpen) {
        WantAlertDialog(
            onDismissRequest = { disconnectConfirmOpen = false },
            title = { Text("断开思源笔记连接") },
            text = { Text("断开后将清除本机加密保存的思源连接信息与同步规则，不会影响思源笔记中已有的文档。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        disconnectConfirmOpen = false
                        SiyuanConfigStore.clear(context)
                        hostInput = ""
                        portInput = "6806"
                        tokenInput = ""
                        subPathInput = ""
                        statusBanner = null
                        scope.launch { snackbar.showSnackbar("已断开思源笔记连接") }
                    },
                ) { Text("确认断开") }
            },
            dismissButton = {
                WantTextButton(onClick = { disconnectConfirmOpen = false }) { Text("取消") }
            },
        )
    }
}
