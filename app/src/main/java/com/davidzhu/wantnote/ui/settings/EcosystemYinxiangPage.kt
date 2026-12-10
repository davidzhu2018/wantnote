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
import androidx.compose.runtime.LaunchedEffect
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
import com.davidzhu.wantnote.sync.YinxiangConfigStore
import com.davidzhu.wantnote.sync.YinxiangSyncService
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
 * 0.39.2：生态互联 → 印象笔记双向同步配置与规则管理页。
 */
@Composable
internal fun YinxiangSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()

    val cfg by YinxiangConfigStore.observe(context).collectAsStateWithLifecycle()
    val allBoxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxes = remember(allBoxes) { allBoxes.map { it.name }.distinct() }

    var tokenInput by remember { mutableStateOf(cfg.authToken) }
    LaunchedEffect(cfg.authToken) {
        if (tokenInput.isBlank() && cfg.authToken.isNotBlank()) tokenInput = cfg.authToken
    }

    val notebookOptions = remember(cfg.cachedNotebooks) {
        buildList {
            add(YinxiangSyncService.ALL_NOTEBOOKS_SENTINEL to "全部笔记本（默认）")
            cfg.cachedNotebooks.forEach { nb ->
                val suffix = if (nb.isDefault) " [默认]" else ""
                add(nb.guid to "${nb.name}$suffix")
            }
        }
    }

    var manualNotebookGuid by remember(cfg.cachedNotebooks) {
        mutableStateOf(YinxiangSyncService.ALL_NOTEBOOKS_SENTINEL)
    }
    var manualBoxName by remember { mutableStateOf("印象笔记") }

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
            text = "通过印象笔记官方 Skill 授权接口连接账号，支持拉取笔记本与笔记、创建多条自定义双向同步规则（自动去重）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 1. 授权配置卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("印象笔记授权配置", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                text = "点击下方「打开授权页」登录印象笔记并授权，将页面生成的 S=s... Token 粘贴到下方即可（本机 Keystore 加密保存）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "印象笔记授权 Token（S=s...）",
                placeholder = "粘贴 S=s 开头的授权 Token",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        busy = true
                        stage = "正在验证授权并拉取印象笔记笔记本…"
                        progress = 0.3f
                        scope.launch {
                            val res = YinxiangSyncService.verifyAndFetchNotebooks(context, tokenInput)
                            busy = false
                            stage = ""
                            progress = 0f
                            res.onSuccess { list ->
                                snackbar.showSnackbar("连接成功，已获取 ${list.size} 个印象笔记笔记本")
                            }.onFailure { err ->
                                snackbar.showSnackbar("连接失败：${err.message ?: "请检查授权 Token"}")
                            }
                        }
                    },
                    enabled = !busy && tokenInput.trim().isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) { Text("保存并拉取笔记本") }

                WantTextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(YinxiangSyncService.OAUTH_URL)))
                        }
                    },
                    enabled = !busy,
                ) { Text("打开授权页") }
            }
            if (cfg.isConfigured()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "已连接 · 笔记本 ${cfg.cachedNotebooks.size} 个 · 规则 ${cfg.rules.size} 条",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    WantTextButton(
                        onClick = {
                            YinxiangConfigStore.clear(context)
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已断开印象笔记连接") }
                        },
                        enabled = !busy,
                    ) { Text("断开连接") }
                }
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
                Text("手动单向拉取（印象笔记 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                EcosystemOptionDropdown(
                    label = "选择印象笔记笔记本",
                    options = notebookOptions,
                    selectedKey = manualNotebookGuid,
                    onSelect = { id, _ -> manualNotebookGuid = id },
                    placeholder = "全部笔记本（默认）",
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
                        val label = cfg.cachedNotebooks.firstOrNull { it.guid == manualNotebookGuid }?.name ?: "全部笔记本"
                        val targetBox = manualBoxName.ifBlank { "印象笔记" }
                        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                            context = context,
                            platformKey = "yinxiang",
                            platformLabel = "印象笔记",
                            taskType = "手动单向拉取",
                            title = "拉取「$label」",
                            direction = "单向拉取（印象笔记 → 想记）",
                            contentSummary = "印象笔记「$label」 → 想记「$targetBox」",
                            summaryPrefix = "拉取",
                            initialStage = "正在后台拉取印象笔记「$label」…",
                        ) { onProgress ->
                            YinxiangSyncService.manualPullFromNotebook(
                                context = context,
                                repository = repository,
                                notebookGuid = manualNotebookGuid,
                                notebookName = label,
                                localBoxName = targetBox,
                                onProgress = onProgress,
                            )
                        }
                        scope.launch { snackbar.showSnackbar("已提交后台任务：拉取印象笔记「$label」，离开页面仍会继续执行") }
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
                        text = "还没有同步规则。点击「+ 新建规则」将印象笔记的笔记本与想记卡片盒建立双向/单向同步。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        ExternalSyncRuleCard(
                            rule = rule,
                            remotePlatformLabel = "印象笔记",
                            busy = busy,
                            onToggle = { enabled ->
                                val next = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                YinxiangConfigStore.save(context, cfg.copy(rules = next))
                            },
                            onRunNow = {
                                com.davidzhu.wantnote.sync.EcosystemTaskManager.submitReportTask(
                                    context = context,
                                    platformKey = "yinxiang",
                                    platformLabel = "印象笔记",
                                    taskType = "同步规则",
                                    title = rule.name,
                                    direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.directionLabel(rule.direction),
                                    contentSummary = "印象笔记「${rule.remoteSpaceName.ifBlank { "全部笔记本" }}」 ↔ 想记「${rule.localBoxName}」",
                                    summaryPrefix = "同步",
                                    initialStage = "正在后台执行规则「${rule.name}」…",
                                ) { onProgress ->
                                    YinxiangSyncService.runRule(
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
                                YinxiangConfigStore.save(context, cfg.copy(rules = next))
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
            platformLabel = "印象笔记笔记本",
            initial = editingRule,
            remoteSpaces = notebookOptions,
            localBoxes = localBoxes,
            onDismiss = {
                showCreateDialog = false
                editingRule = null
            },
            onSave = { savedRule ->
                val cur = YinxiangConfigStore.load(context)
                val next = if (cur.rules.any { it.id == savedRule.id }) {
                    cur.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    cur.rules + savedRule
                }
                YinxiangConfigStore.save(context, cur.copy(rules = next))
                showCreateDialog = false
                editingRule = null
                scope.launch { snackbar.showSnackbar("已保存规则「${savedRule.name}」") }
            },
        )
    }
}
