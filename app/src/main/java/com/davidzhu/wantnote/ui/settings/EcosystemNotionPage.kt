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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.NotionConfigStore
import com.davidzhu.wantnote.sync.NotionSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.38.8：生态互联 → Notion 单向同步页面。
 *
 * 层级架构：想记总页面 → 各卡片盒子页面 → 每个子页面一个内联数据库（存放该卡片盒下的全部笔记）。
 */
@Composable
internal fun NotionSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val cfg by NotionConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())

    var tokenInput by remember(cfg.token) { mutableStateOf(cfg.token) }
    var rootPageInput by remember(cfg.rootPageId) { mutableStateOf(cfg.rootPageUrl.ifBlank { cfg.rootPageId }) }
    var showToken by remember { mutableStateOf(false) }

    var selectedBoxId by remember { mutableStateOf("") } // "" = 全部卡片盒
    var skipUnchanged by remember { mutableStateOf(true) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var disconnectConfirmOpen by remember { mutableStateOf(false) }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            scope.launch { snackbar.showSnackbar("无法打开浏览器，请手动访问 $url") }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "将想记笔记单向同步至指定 Notion 总页面：自动在总页面下为每个卡片盒创建独立子页面，并在各子页面内生成专属笔记数据库。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 架构示意图卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "同步页面架构",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "1. 顶层：你指定的 Notion「想记总页面」\n" +
                    "2. 二层：每个卡片盒对应一个独立子页面（自动去重复用）\n" +
                    "3. 三层：每个卡片盒子页面内包含一个内联数据库（标题 / 标签 / 卡片盒 / 创建与更新时间 / 正文）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 连接配置卡片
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
                Text("Notion Integration 配置", style = MaterialTheme.typography.labelLarge)
                WantTextButton(onClick = { showToken = !showToken }) {
                    Text(if (showToken) "隐藏令牌" else "显示令牌")
                }
            }
            Text(
                text = "步骤：① 在 Notion Integrations 创建内部集成并复制 Secret Token；② 在目标 Notion 页面右上角「⋯ → Connections」授权该集成；③ 粘贴页面链接或 ID。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "Integration Token",
                placeholder = "ntn_... 或 secret_...",
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = rootPageInput,
                onValueChange = { rootPageInput = it },
                label = "目标总页面链接或 Page ID",
                placeholder = "粘贴 Notion 页面分享链接或 32 位页面 ID",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (cfg.isConfigured()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "已连接总页面：${cfg.rootPageTitle.ifBlank { cfg.rootPageId }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF10B981),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "已建卡片盒数据库 ${cfg.boxDatabaseIds.size} 个 · 已同步笔记 ${cfg.mappings.size} 篇" +
                            if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        val cleanToken = tokenInput.trim()
                        val cleanPage = rootPageInput.trim()
                        if (cleanToken.isBlank() || cleanPage.isBlank()) {
                            scope.launch { snackbar.showSnackbar("请填写 Integration Token 和目标页面链接/ID") }
                            return@WantButton
                        }
                        busy = true
                        progress = 0.25f
                        stage = "正在验证 Notion 令牌与目标总页面访问权限…"
                        statusBanner = null
                        scope.launch {
                            val res = NotionSyncService.verifyConnection(cleanToken, cleanPage)
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { info ->
                                    NotionConfigStore.save(
                                        context,
                                        cfg.copy(
                                            token = cleanToken,
                                            rootPageId = info.id,
                                            rootPageTitle = info.title,
                                            rootPageUrl = info.url,
                                        ),
                                    )
                                    val msg = "连接成功：已绑定 Notion 页面「${info.title}」"
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "Notion 连接验证失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy && stage.contains("验证")) "验证中…" else "验证并保存")
                }
                WantButton(
                    onClick = { openUrl(NotionSyncService.INTEGRATIONS_URL) },
                ) {
                    Text("获取 Token")
                }
            }
            if (cfg.rootPageUrl.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openUrl(cfg.rootPageUrl) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "在 Notion 中打开「${cfg.rootPageTitle.ifBlank { "想记总页面" }}」",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 单向同步执行卡片
        if (cfg.isConfigured()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("单向同步（想记 → Notion）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("选择同步卡片盒范围", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WantFilterChip(
                        selected = selectedBoxId.isBlank(),
                        onClick = { selectedBoxId = "" },
                        label = { Text("全部卡片盒 (${boxes.size})") },
                    )
                    boxes.forEach { box ->
                        WantFilterChip(
                            selected = selectedBoxId == box.id,
                            onClick = { selectedBoxId = box.id },
                            label = { Text(box.name) },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { skipUnchanged = !skipUnchanged },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = skipUnchanged, onCheckedChange = { skipUnchanged = it })
                    Text(
                        text = "增量同步（跳过内容未变更的已同步笔记）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (busy) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stage.ifBlank { "正在同步到 Notion…" }, style = MaterialTheme.typography.bodySmall)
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

                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        busy = true
                        progress = 0.05f
                        stage = "正在启动 Notion 同步…"
                        statusBanner = null
                        scope.launch {
                            val res = NotionSyncService.syncToNotion(
                                context = context,
                                repository = repository,
                                sourceBoxId = selectedBoxId.ifBlank { null },
                                skipUnchanged = skipUnchanged,
                                onProgress = { p, s -> progress = p; stage = s },
                            )
                            busy = false
                            stage = ""
                            res.fold(
                                onSuccess = { rep ->
                                    val msg = rep.summary() + if (rep.lastError.isNotBlank()) "（${rep.lastError}）" else ""
                                    statusBanner = (rep.failedNotes == 0) to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    val m = err.message ?: "Notion 同步失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (busy) "正在同步到 Notion…" else "立即同步到 Notion")
                }
            }

            // 断开 Notion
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
                    text = "断开 Notion",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }

    if (disconnectConfirmOpen) {
        WantAlertDialog(
            onDismissRequest = { disconnectConfirmOpen = false },
            title = { Text("断开 Notion 连接") },
            text = { Text("断开后将清除本机加密保存的 Integration Token 和同步映射，不会删除 Notion 中已创建的页面和数据库。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        disconnectConfirmOpen = false
                        NotionConfigStore.clear(context)
                        tokenInput = ""
                        rootPageInput = ""
                        statusBanner = null
                        scope.launch { snackbar.showSnackbar("已断开 Notion 连接") }
                    },
                ) { Text("确认断开") }
            },
            dismissButton = {
                WantTextButton(onClick = { disconnectConfirmOpen = false }) { Text("取消") }
            },
        )
    }
}
