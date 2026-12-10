package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.IdeashellConfigStore
import com.davidzhu.wantnote.sync.IdeashellRegion
import com.davidzhu.wantnote.sync.IdeashellSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.39.2：生态互联 → 闪念贝壳（IdeaShell）MCP 双向同步配置与规则管理页。
 */
@Composable
internal fun IdeashellSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()

    val cfg by IdeashellConfigStore.observe(context).collectAsStateWithLifecycle()
    val allBoxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxes = remember(allBoxes) { allBoxes.map { it.name }.distinct() }

    var selectedRegion by remember(cfg.region) { mutableStateOf(cfg.region) }
    var showManualToken by remember { mutableStateOf(false) }
    var manualTokenInput by remember { mutableStateOf("") }

    val folderOptions = remember(cfg.cachedFolders) {
        buildList {
            add(IdeashellSyncService.ALL_NOTES_SENTINEL to "全部最近笔记（默认）")
            add(IdeashellSyncService.UNFILED_SENTINEL to "未归类笔记")
            cfg.cachedFolders.forEach { f ->
                val countLabel = if (f.noteCount > 0) " (${f.noteCount})" else ""
                add(f.folderId to "${f.name}$countLabel")
            }
        }
    }

    var manualFolderId by remember(cfg.cachedFolders) {
        mutableStateOf(IdeashellSyncService.ALL_NOTES_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("闪念贝壳") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "通过闪念贝壳官方 MCP 服务（Streamable HTTP + OAuth 2.1）连接账号，支持拉取文件夹与笔记、创建多条自定义双向同步规则（自动去重）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 1. 区域与 OAuth 授权配置卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("闪念贝壳账号授权", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            EcosystemOptionDropdown(
                label = "账号注册区域（请与闪念贝壳账号所在区一致）",
                options = IdeashellRegion.entries.map { it.id to it.label },
                selectedKey = selectedRegion.id,
                onSelect = { id, _ -> selectedRegion = IdeashellRegion.fromId(id) },
                placeholder = "中国大陆",
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        busy = true
                        stage = "正在打开浏览器完成闪念贝壳 OAuth 授权，授权后请切回想记…"
                        progress = 0.25f
                        scope.launch {
                            val res = IdeashellSyncService.authorizeViaBrowser(
                                context = context,
                                region = selectedRegion,
                                onLaunchBrowser = { authUrl ->
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
                                    }
                                },
                            )
                            busy = false
                            stage = ""
                            progress = 0f
                            res.onSuccess { list ->
                                snackbar.showSnackbar("授权成功，已获取 ${list.size} 个闪念贝壳文件夹")
                            }.onFailure { err ->
                                snackbar.showSnackbar("授权失败：${err.message ?: "请检查网络或切换区域"}")
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Text(if (cfg.isConfigured()) "重新浏览器授权" else "浏览器授权登录") }

                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            if (busy) return@WantTextButton
                            busy = true
                            stage = "正在刷新闪念贝壳文件夹…"
                            progress = 0.4f
                            scope.launch {
                                val res = IdeashellSyncService.verifyAndFetchFolders(context)
                                busy = false
                                stage = ""
                                progress = 0f
                                res.onSuccess { list ->
                                    snackbar.showSnackbar("已刷新 ${list.size} 个文件夹")
                                }.onFailure { err ->
                                    snackbar.showSnackbar("刷新失败：${err.message ?: "请重新授权"}")
                                }
                            }
                        },
                        enabled = !busy,
                    ) { Text("刷新文件夹") }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                WantTextButton(
                    onClick = { showManualToken = !showManualToken },
                    enabled = !busy,
                ) { Text(if (showManualToken) "收起手动 Token" else "已有 Token？手动粘贴") }

                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            IdeashellConfigStore.clear(context)
                            manualTokenInput = ""
                            scope.launch { snackbar.showSnackbar("已断开闪念贝壳连接") }
                        },
                        enabled = !busy,
                    ) { Text("断开连接") }
                }
            }

            if (showManualToken) {
                WantTextField(
                    value = manualTokenInput,
                    onValueChange = { manualTokenInput = it },
                    label = "Access Token（Bearer）",
                    placeholder = "粘贴闪念贝壳 MCP OAuth Access Token",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        busy = true
                        stage = "正在验证 Token 并拉取文件夹…"
                        progress = 0.35f
                        scope.launch {
                            val res = IdeashellSyncService.saveManualTokenAndFetchFolders(
                                context = context,
                                region = selectedRegion,
                                manualToken = manualTokenInput,
                            )
                            busy = false
                            stage = ""
                            progress = 0f
                            res.onSuccess { list ->
                                showManualToken = false
                                snackbar.showSnackbar("连接成功，已获取 ${list.size} 个文件夹")
                            }.onFailure { err ->
                                snackbar.showSnackbar("验证失败：${err.message ?: "请检查 Token 与区域"}")
                            }
                        }
                    },
                    enabled = !busy && manualTokenInput.trim().isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("验证并保存 Token") }
            }

            if (cfg.isConfigured()) {
                Text(
                    text = "已授权（${cfg.region.label}）· 文件夹 ${cfg.cachedFolders.size} 个 · 规则 ${cfg.rules.size} 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // 进度条
        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stage.ifBlank { "同步中…" }, style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                )
            }
        }

        // 2. 手动单向拉取卡片（下拉列表）
        if (cfg.isConfigured()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("手动单向拉取（闪念贝壳 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                EcosystemOptionDropdown(
                    label = "选择闪念贝壳文件夹",
                    options = folderOptions,
                    selectedKey = manualFolderId,
                    onSelect = { id, _ -> manualFolderId = id },
                    placeholder = "全部最近笔记（默认）",
                )
                if (localBoxes.isNotEmpty()) {
                    EcosystemOptionDropdown(
                        label = "目标想记卡片盒",
                        options = localBoxes.map { it to it },
                        selectedKey = manualBoxName,
                        onSelect = { b, _ -> manualBoxName = b },
                        placeholder = "选择已有卡片盒或下方自定义输入",
                    )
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
                        val label = folderOptions.firstOrNull { it.first == manualFolderId }?.second ?: "全部最近笔记"
                        val targetBox = manualBoxName.ifBlank { "闪念贝壳" }
                        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                            context = context,
                            platformKey = "ideashell",
                            platformLabel = "闪念贝壳",
                            taskType = "手动单向拉取",
                            title = "拉取「$label」",
                            direction = "单向拉取（闪念贝壳 → 想记）",
                            contentSummary = "闪念贝壳「$label」 → 想记「$targetBox」",
                            summaryPrefix = "拉取",
                            initialStage = "正在后台拉取闪念贝壳「$label」…",
                        ) { onProgress ->
                            IdeashellSyncService.manualPullFromFolder(
                                context = context,
                                repository = repository,
                                folderId = manualFolderId,
                                folderName = label,
                                localBoxName = targetBox,
                                onProgress = onProgress,
                            )
                        }
                        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取闪念贝壳「$label」，离开页面仍会继续执行") }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "正在拉取…" else "立即拉取到想记") }
            }

            // 3. 自定义双向同步规则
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
                ) {
                    Text("自定义同步规则", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    WantTextButton(
                        onClick = { showCreateDialog = true },
                        enabled = !busy,
                    ) { Text("+ 新建规则") }
                }

                if (cfg.rules.isEmpty()) {
                    Text(
                        text = "还没有同步规则。点击「+ 新建规则」将闪念贝壳文件夹与想记卡片盒建立双向/单向同步。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        ExternalSyncRuleCard(
                            rule = rule,
                            remotePlatformLabel = "闪念贝壳",
                            busy = busy,
                            onToggle = { enabled ->
                                val next = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                IdeashellConfigStore.save(context, cfg.copy(rules = next))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "ideashell",
                                    platformLabel = "闪念贝壳",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "闪念贝壳「${rule.remoteSpaceName.ifBlank { "全部最近笔记" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行规则「${rule.name}」…",
                                ) { onProgress ->
                                    IdeashellSyncService.runRule(
                                        context = context,
                                        repository = repository,
                                        rule = rule,
                                        onProgress = onProgress,
                                    )
                                }
                                scope.launch { snackbar.showSnackbar("已提交后台同步规则「${rule.name}」，可在「同步历史」查看进度与结果") }
                            },
                            onEdit = { editingRule = rule },
                            onDelete = {
                                val next = cfg.rules.filterNot { it.id == rule.id }
                                IdeashellConfigStore.save(context, cfg.copy(rules = next))
                                scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                            },
                        )
                    }
                }

                if (cfg.lastSyncAt > 0L) {
                    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
                    Text(
                        text = "上次同步：${fmt.format(Date(cfg.lastSyncAt))}（已关联 ${cfg.mappings.size} 条笔记）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showCreateDialog || editingRule != null) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "闪念贝壳文件夹",
            initial = editingRule,
            remoteSpaces = folderOptions,
            localBoxes = localBoxes,
            onDismiss = {
                showCreateDialog = false
                editingRule = null
            },
            onSave = { savedRule ->
                val cur = IdeashellConfigStore.load(context)
                val next = if (cur.rules.any { it.id == savedRule.id }) {
                    cur.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    cur.rules + savedRule
                }
                IdeashellConfigStore.save(context, cur.copy(rules = next))
                showCreateDialog = false
                editingRule = null
                scope.launch { snackbar.showSnackbar("已保存规则「${savedRule.name}」") }
            },
        )
    }
}
