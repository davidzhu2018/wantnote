package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.ObsidianConfigStore
import com.davidzhu.wantnote.sync.ObsidianFolder
import com.davidzhu.wantnote.sync.ObsidianSyncService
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
 * 0.38.8：生态互联 → Obsidian 本地仓库双向同步与自定义规则页面（参考语雀双向同步方案）。
 */
@Composable
internal fun ObsidianSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val cfg by ObsidianConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxes = remember(boxes) { boxes.map { it.name }.filter { it.isNotBlank() } }

    var manualFolderPath by remember(cfg.cachedFolders) {
        mutableStateOf(cfg.cachedFolders.firstOrNull()?.relativePath ?: ObsidianSyncService.ROOT_FOLDER_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("Obsidian") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var disconnectConfirmOpen by remember { mutableStateOf(false) }

    val folderOptions = remember(cfg.cachedFolders) {
        val base = cfg.cachedFolders.ifEmpty {
            listOf(ObsidianFolder(ObsidianSyncService.ROOT_FOLDER_SENTINEL, "仓库根目录"))
        }
        base.map { it.relativePath to it.displayName }
    }

    val vaultPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        val displayName = ObsidianSyncService.resolveVaultDisplayName(context, treeUri)
        busy = true
        progress = 0.25f
        stage = "正在扫描 Obsidian 仓库目录…"
        statusBanner = null
        scope.launch {
            val scanRes = ObsidianSyncService.scanFolders(context, treeUri.toString())
            val folders = scanRes.getOrElse {
                listOf(ObsidianFolder(ObsidianSyncService.ROOT_FOLDER_SENTINEL, "仓库根目录"))
            }
            val updated = cfg.copy(
                vaultTreeUri = treeUri.toString(),
                vaultDisplayName = displayName,
                cachedFolders = folders,
            )
            ObsidianConfigStore.save(context, updated)
            manualFolderPath = folders.firstOrNull()?.relativePath ?: ObsidianSyncService.ROOT_FOLDER_SENTINEL
            busy = false
            stage = ""
            val msg = "已关联 Obsidian 仓库「$displayName」（共识别 ${folders.size} 个目录）"
            statusBanner = true to msg
            snackbar.showSnackbar(msg)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "选择手机本地的 Obsidian 仓库目录，即可在本地 Markdown 文件与想记卡片盒之间进行单向拉取、单向推送或双向同步，自动通过 YAML Frontmatter 保留标签与防重映射。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 仓库选择卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("本地 Obsidian 仓库", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (cfg.isConfigured()) {
                Text(
                    text = "已关联仓库：${cfg.vaultDisplayName.ifBlank { "Obsidian 仓库" }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF10B981),
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "已识别目录 ${folderOptions.size} 个 · 同步规则 ${cfg.rules.size} 条" +
                        if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "尚未选择本地 Obsidian 仓库目录。请点击下方按钮授权手机上的 Obsidian Vault 根目录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = { vaultPicker.launch(null) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (cfg.isConfigured()) "更换仓库目录" else "选择 Obsidian 仓库目录")
                }
                if (cfg.isConfigured()) {
                    WantButton(
                        onClick = {
                            if (busy) return@WantButton
                            busy = true
                            progress = 0.3f
                            stage = "正在刷新仓库子目录…"
                            scope.launch {
                                val res = ObsidianSyncService.scanFolders(context, cfg.vaultTreeUri)
                                busy = false
                                stage = ""
                                res.fold(
                                    onSuccess = { list ->
                                        ObsidianConfigStore.save(context, cfg.copy(cachedFolders = list))
                                        snackbar.showSnackbar("已刷新 ${list.size} 个 Obsidian 目录")
                                    },
                                    onFailure = { err ->
                                        snackbar.showSnackbar(err.message ?: "刷新目录失败，请重新选择仓库")
                                    },
                                )
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text("刷新目录")
                    }
                }
            }
        }

        // 实时进度与状态
        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stage.ifBlank { "正在同步 Obsidian…" }, style = MaterialTheme.typography.bodySmall)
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
                Text("手动单向拉取（Obsidian 文件夹 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    folderOptions.forEach { (path, label) ->
                        WantFilterChip(
                            selected = manualFolderPath == path,
                            onClick = { manualFolderPath = path },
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
                        val label = folderOptions.firstOrNull { it.first == manualFolderPath }?.second ?: "仓库根目录"
                        busy = true
                        progress = 0.05f
                        stage = "正在启动 Obsidian 单向拉取…"
                        statusBanner = null
                        scope.launch {
                            val res = ObsidianSyncService.manualPullFromFolder(
                                context = context,
                                repository = repository,
                                folderPath = manualFolderPath,
                                folderName = label,
                                localBoxName = manualBoxName.trim().ifBlank { "Obsidian" },
                                onProgress = { p, s -> progress = p; stage = s },
                            )
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { rep ->
                                    val msg = rep.summary("Obsidian 拉取")
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "Obsidian 拉取失败"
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
                                        val res = ObsidianSyncService.runRule(context, repository, r, persistRuleStatus = true) { p, s ->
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
                                        "已完成全部 $okCount 条 Obsidian 同步规则"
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
                    text = "暂无自定义同步规则。点击「新建规则」即可配置指定 Obsidian 文件夹与想记卡片盒的单向拉取、单向推送或双向同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                cfg.rules.forEach { rule ->
                    ExternalSyncRuleCard(
                        rule = rule,
                        remotePlatformLabel = "Obsidian",
                        busy = busy,
                        onToggle = { enabled ->
                            val next = cfg.copy(rules = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                            ObsidianConfigStore.save(context, next)
                        },
                        onRunNow = {
                            if (busy) return@ExternalSyncRuleCard
                            busy = true
                            progress = 0.05f
                            stage = "正在执行规则「${rule.name}」…"
                            statusBanner = null
                            scope.launch {
                                val res = ObsidianSyncService.runRule(context, repository, rule, persistRuleStatus = true) { p, s ->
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
                            ObsidianConfigStore.save(context, cfg.copy(rules = cfg.rules.filterNot { it.id == rule.id }))
                            scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                        },
                    )
                }
            }

            // 断开仓库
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
                    text = "断开 Obsidian 仓库",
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
            platformLabel = "Obsidian 文件夹",
            remoteSpaces = folderOptions,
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
                ObsidianConfigStore.save(context, cfg.copy(rules = updatedList))
                showRuleDialog = false
                scope.launch { snackbar.showSnackbar("已保存 Obsidian 同步规则「${newRule.name}」") }
            },
        )
    }

    if (disconnectConfirmOpen) {
        WantAlertDialog(
            onDismissRequest = { disconnectConfirmOpen = false },
            title = { Text("断开 Obsidian 仓库") },
            text = { Text("断开后将清除仓库目录关联与同步规则，不会删除手机本地 Obsidian 仓库中的任何文件。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        disconnectConfirmOpen = false
                        ObsidianConfigStore.clear(context)
                        statusBanner = null
                        scope.launch { snackbar.showSnackbar("已断开 Obsidian 仓库关联") }
                    },
                ) { Text("确认断开") }
            },
            dismissButton = {
                WantTextButton(onClick = { disconnectConfirmOpen = false }) { Text("取消") }
            },
        )
    }
}
