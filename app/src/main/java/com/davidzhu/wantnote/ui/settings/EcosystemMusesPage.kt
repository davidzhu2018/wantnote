package com.davidzhu.wantnote.ui.settings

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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncDirection
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.MusesConfig
import com.davidzhu.wantnote.sync.MusesConfigStore
import com.davidzhu.wantnote.sync.MusesSyncService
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
 * 0.40.2：生态互联 → 缪斯记（Muses）单向推送同步配置页面。
 */
@Composable
internal fun MusesSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by MusesConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var apiInput by remember(cfg.apiUrlOrKey) { mutableStateOf(cfg.apiUrlOrKey) }
    var defaultSpaceInput by remember(cfg.defaultSpace) { mutableStateOf(cfg.defaultSpace) }
    var spacesInput by remember(cfg.cachedSpaces) { mutableStateOf(cfg.cachedSpaces.joinToString(", ")) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg) { MusesSyncService.availableSpaceOptions(cfg) }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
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
                text = "缪斯记（Muses）API 配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "支持将想记笔记单向推送到缪斯记（Muses），并支持接入「桥接互联」与卡片长按「发送到」。请在 Muses 设置中开启 API，粘贴完整 API 地址（如 https://muses.fuyuan.tech/muses/...）或 apiKey。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WantTextField(
                value = apiInput,
                onValueChange = { apiInput = it },
                label = "Muses API 地址或 apiKey",
                placeholder = "https://muses.fuyuan.tech/muses/...",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = defaultSpaceInput,
                onValueChange = { defaultSpaceInput = it },
                label = "默认空间（space，可选）",
                placeholder = "例如：收集箱（留空则不指定空间）",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = spacesInput,
                onValueChange = { spacesInput = it },
                label = "常用空间列表（可选，逗号分隔）",
                placeholder = "例如：收集箱, 读书笔记, 灵感",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = {
                        val endpoint = MusesConfig.normalizeEndpoint(apiInput)
                        if (endpoint.isBlank()) {
                            scope.launch { snackbar.showSnackbar("请先填写有效的 Muses API 地址或 apiKey") }
                            return@WantButton
                        }
                        val parsedSpaces = spacesInput.split(",", "，", ";", "；", "\n")
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                        val cleanDefault = defaultSpaceInput.trim()
                        val mergedSpaces = if (cleanDefault.isNotBlank()) {
                            (listOf(cleanDefault) + parsedSpaces).distinct()
                        } else parsedSpaces

                        MusesConfigStore.save(
                            context,
                            cfg.copy(
                                apiUrlOrKey = apiInput.trim(),
                                defaultSpace = cleanDefault,
                                cachedSpaces = mergedSpaces,
                            ),
                        )
                        scope.launch { snackbar.showSnackbar("已保存缪斯记（Muses）配置") }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存配置")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            MusesConfigStore.clear(context)
                            apiInput = ""
                            defaultSpaceInput = ""
                            spacesInput = ""
                            scope.launch { snackbar.showSnackbar("已清除缪斯记配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("清除")
                    }
                }
            }
            if (cfg.isConfigured()) {
                val syncTime = if (cfg.lastSyncAt > 0L) " · 上次推送 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已配置 API · 默认空间「${cfg.defaultSpace.ifBlank { "不指定" }}」· 规则 ${cfg.rules.size} 条$syncTime",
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
                    text = progressText.ifBlank { "正在推送至缪斯记…" },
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
                    text = "单向同步规则（想记 → 缪斯记）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "将指定卡片盒（支持按标签过滤）单向推送至缪斯记指定空间，已推送过的未改动笔记会自动去重跳过。",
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
                    Text("+ 新建推送规则")
                }

                if (cfg.rules.isEmpty()) {
                    Text(
                        text = "尚未创建推送规则，点击上方按钮添加。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        ExternalSyncRuleCard(
                            rule = rule,
                            remotePlatformLabel = "缪斯记",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                MusesConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = {
                                if (busy) return@ExternalSyncRuleCard
                                busy = true
                                progress = 0.05f
                                progressText = "正在推送至缪斯记「${rule.name}」…"
                                scope.launch {
                                    val res = MusesSyncService.runRule(context, repository, rule) { p, msg ->
                                        progress = p
                                        progressText = msg
                                    }
                                    busy = false
                                    res.fold(
                                        onSuccess = { rep ->
                                            snackbar.showSnackbar("推送完成：新增 ${rep.pushedNew}，更新 ${rep.pushedUpdated}，跳过 ${rep.skipped}")
                                        },
                                        onFailure = { err ->
                                            snackbar.showSnackbar("推送失败: ${err.message ?: "未知错误"}")
                                        },
                                    )
                                }
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                MusesConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "缪斯记（Muses）",
            remoteSpaces = spaceOptions,
            localBoxes = boxNames,
            initial = editingRule,
            onDismiss = { showRuleEditor = false },
            onSave = { savedRule ->
                val forcedPush = savedRule.copy(direction = ExternalSyncDirection.PUSH)
                val exists = cfg.rules.any { it.id == forcedPush.id }
                val updated = if (exists) {
                    cfg.rules.map { if (it.id == forcedPush.id) forcedPush else it }
                } else {
                    cfg.rules + forcedPush
                }
                MusesConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新推送规则" else "已创建推送规则") }
            },
        )
    }
}
