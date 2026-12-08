package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.XinzhiConfigStore
import com.davidzhu.wantnote.sync.XinzhiContainer
import com.davidzhu.wantnote.sync.XinzhiSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextField
import com.davidzhu.wantnote.ui.components.WantTextButton
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.38.7：生态互联 → 新枝（Xinzhi）单向同步配置页。
 *
 * 参考用户提供的连接与已连上设计稿：
 * - 未连接态：两步指引（复制 CLI AccessToken → 贴到下面加密保存）+ 令牌输入框 + 样张预览；
 * - 已连接态：已连上状态卡片（发到 / 上次发送 / 在新枝里打开）+ 目标专辑单向同步 + 断开新枝 + 样张预览。
 */
@Composable
internal fun XinzhiSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val cfg by XinzhiConfigStore.observe(context).collectAsStateWithLifecycle()
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())

    var tokenInput by remember(cfg.cliToken) { mutableStateOf(cfg.cliToken) }
    var busy by remember { mutableStateOf(false) }
    var syncProgress by remember { mutableIntStateOf(0) }
    var syncTotal by remember { mutableIntStateOf(0) }
    var syncCurrentTitle by remember { mutableStateOf("") }

    var selectedBoxId by remember { mutableStateOf("") } // "" = 全部笔记
    var selectedContainerId by remember(cfg.defaultContainerId) { mutableStateOf(cfg.defaultContainerId) }
    var selectedContainerTitle by remember(cfg.defaultContainerTitle) { mutableStateOf(cfg.defaultContainerTitle) }
    var skipSynced by remember { mutableStateOf(true) }

    var containerPickerOpen by remember { mutableStateOf(false) }
    var boxPickerOpen by remember { mutableStateOf(false) }
    var disconnectConfirmOpen by remember { mutableStateOf(false) }

    // 已连接但本地尚未缓存专辑时，自动拉取一次
    LaunchedEffect(cfg.cliToken) {
        if (cfg.isConfigured() && cfg.cachedContainers.isEmpty()) {
            val res = XinzhiSyncService.fetchContainers(cfg.cliToken)
            res.onSuccess { list ->
                val defaultItem = list.firstOrNull { it.id == cfg.defaultContainerId } ?: list.firstOrNull()
                XinzhiConfigStore.save(
                    context,
                    cfg.copy(
                        cachedContainers = list,
                        defaultContainerId = defaultItem?.id.orEmpty(),
                        defaultContainerTitle = defaultItem?.title.orEmpty(),
                    ),
                )
            }
        }
    }

    fun openXinzhiWeb() {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(XinzhiSyncService.WEB_URL))
            context.startActivity(intent)
        }.onFailure {
            scope.launch { snackbar.showSnackbar("无法打开浏览器，请手动访问 ${XinzhiSyncService.WEB_URL}") }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!cfg.isConfigured()) {
            // ================= 未连接态 =================
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "连接新枝",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "贴一条令牌",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // 两步指引卡片
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openXinzhiWeb() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StepBadge("1")
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "复制 CLI AccessToken",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "新枝网页 > 设置 > AI Agent > CLI AccessToken",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "打开新枝网页",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StepBadge("2")
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "贴到下面",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "只存在这台设备上，加密保存",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 令牌输入框 + 连接按钮
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "令牌 · CLI AccessToken",
                placeholder = "粘贴从新枝网页复制的 CLI AccessToken",
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            WantButton(
                onClick = {
                    val clean = tokenInput.trim()
                    if (clean.isEmpty()) {
                        scope.launch { snackbar.showSnackbar("请先粘贴 CLI AccessToken") }
                        return@WantButton
                    }
                    busy = true
                    scope.launch {
                        val userRes = XinzhiSyncService.verifyTokenAndFetchUser(clean)
                        userRes.fold(
                            onSuccess = { user ->
                                val containers = XinzhiSyncService.fetchContainers(clean).getOrDefault(emptyList())
                                val firstContainer = containers.firstOrNull()
                                XinzhiConfigStore.save(
                                    context,
                                    cfg.copy(
                                        cliToken = clean,
                                        userId = user.id,
                                        username = user.name,
                                        cachedContainers = containers,
                                        defaultContainerId = firstContainer?.id.orEmpty(),
                                        defaultContainerTitle = firstContainer?.title.orEmpty(),
                                    ),
                                )
                                busy = false
                                snackbar.showSnackbar("已连上新枝（${user.name}），获取到 ${containers.size} 个专辑")
                            },
                            onFailure = { err ->
                                busy = false
                                snackbar.showSnackbar(err.message ?: "连接新枝失败，请检查令牌")
                            },
                        )
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "正在验证并连接…" else "连接新枝")
            }
        } else {
            // ================= 已连接态 =================
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "新枝",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "已连上",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF10B981),
                    )
                }
                WantTextButton(
                    onClick = {
                        if (busy) return@WantTextButton
                        busy = true
                        scope.launch {
                            val res = XinzhiSyncService.fetchContainers(cfg.cliToken)
                            busy = false
                            res.fold(
                                onSuccess = { list ->
                                    XinzhiConfigStore.save(context, cfg.copy(cachedContainers = list))
                                    snackbar.showSnackbar("已刷新 ${list.size} 个新枝专辑")
                                },
                                onFailure = { err -> snackbar.showSnackbar(err.message ?: "刷新专辑失败") },
                            )
                        }
                    },
                    enabled = !busy,
                ) {
                    Text("刷新专辑")
                }
            }

            // 状态信息卡片（发到 / 上次发送 / 在新枝里打开）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                StatusInfoRow(label = "发到", value = cfg.username.ifBlank { "新枝账号" })
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                StatusInfoRow(
                    label = "上次发送",
                    value = if (cfg.lastSyncAt > 0L) Dates.formatTime(cfg.lastSyncAt) else "尚未发送",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { openXinzhiWeb() }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "在新枝里打开",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Text(
                text = "每篇想记笔记单向同步为新枝文档，自动附带标签；开启去重后，再发一次只发新的。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // 单向同步配置卡片（选择想记范围 + 选择目标新枝专辑）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "单向同步到新枝",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                val selectedBoxLabel = remember(selectedBoxId, boxes) {
                    if (selectedBoxId.isBlank()) "全部笔记" else boxes.firstOrNull { it.id == selectedBoxId }?.name ?: "全部笔记"
                }
                PickerRow(
                    label = "同步范围",
                    value = selectedBoxLabel,
                    onClick = { boxPickerOpen = true },
                )

                val selectedAlbumLabel = selectedContainerTitle.ifBlank {
                    cfg.cachedContainers.firstOrNull { it.id == selectedContainerId }?.title ?: "默认（暂存箱）"
                }
                PickerRow(
                    label = "目标专辑",
                    value = selectedAlbumLabel,
                    onClick = { containerPickerOpen = true },
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { skipSynced = !skipSynced },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = skipSynced, onCheckedChange = { skipSynced = it })
                    Text(
                        text = "跳过已发送笔记（再发一次只发新的）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (busy && syncTotal > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "正在同步 ($syncProgress/$syncTotal)：$syncCurrentTitle",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        WantLinearProgressIndicator(
                            progress = { (syncProgress.toFloat() / syncTotal.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                WantButton(
                    onClick = {
                        if (busy) return@WantButton
                        busy = true
                        syncProgress = 0
                        syncTotal = 0
                        syncCurrentTitle = ""
                        scope.launch {
                            val res = XinzhiSyncService.syncNotesToContainer(
                                context = context,
                                repository = repository,
                                sourceBoxId = selectedBoxId.ifBlank { null },
                                containerId = selectedContainerId,
                                containerTitle = selectedAlbumLabel,
                                skipAlreadySynced = skipSynced,
                                onProgress = { processed, total, title ->
                                    syncProgress = processed
                                    syncTotal = total
                                    syncCurrentTitle = title
                                },
                            )
                            busy = false
                            res.fold(
                                onSuccess = { r ->
                                    val msg = buildString {
                                        append("同步完成：新增发送 ${r.pushedCount} 篇")
                                        if (r.skippedCount > 0) append("，跳过 ${r.skippedCount} 篇")
                                        if (r.failedCount > 0) append("，失败 ${r.failedCount} 篇（${r.lastError}）")
                                    }
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    snackbar.showSnackbar(err.message ?: "同步到新枝失败")
                                },
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (busy) "正在同步到新枝…" else "立即同步到新枝")
                }
            }

            // 断开新枝按钮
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
                    text = "断开 新枝",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // ================= 样张预览卡片（未连接与已连接均展示） =================
        XinzhiPreviewSampleCard()
        Spacer(modifier = Modifier.height(16.dp))
    }

    if (containerPickerOpen) {
        WantAlertDialog(
            onDismissRequest = { containerPickerOpen = false },
            title = { Text("选择新枝目标专辑") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContainerOptionRow(
                        title = "默认（暂存箱）",
                        subtitle = "不指定专辑时自动归入新枝默认暂存箱",
                        selected = selectedContainerId.isBlank(),
                        onClick = {
                            selectedContainerId = ""
                            selectedContainerTitle = "默认（暂存箱）"
                            XinzhiConfigStore.save(context, cfg.copy(defaultContainerId = "", defaultContainerTitle = ""))
                            containerPickerOpen = false
                        },
                    )
                    cfg.cachedContainers.forEach { c ->
                        ContainerOptionRow(
                            title = c.title,
                            subtitle = c.description.ifBlank { if (c.custom) "自定义专辑" else "系统专辑" },
                            selected = selectedContainerId == c.id,
                            onClick = {
                                selectedContainerId = c.id
                                selectedContainerTitle = c.title
                                XinzhiConfigStore.save(
                                    context,
                                    cfg.copy(defaultContainerId = c.id, defaultContainerTitle = c.title),
                                )
                                containerPickerOpen = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { containerPickerOpen = false }) { Text("关闭") }
            },
        )
    }

    if (boxPickerOpen) {
        WantAlertDialog(
            onDismissRequest = { boxPickerOpen = false },
            title = { Text("选择要同步的笔记范围") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContainerOptionRow(
                        title = "全部笔记",
                        subtitle = "同步所有原笔记（自动忽略伴生 Tab 笔记）",
                        selected = selectedBoxId.isBlank(),
                        onClick = {
                            selectedBoxId = ""
                            boxPickerOpen = false
                        },
                    )
                    boxes.forEach { box ->
                        ContainerOptionRow(
                            title = box.name,
                            subtitle = "仅同步此卡片盒中的笔记",
                            selected = selectedBoxId == box.id,
                            onClick = {
                                selectedBoxId = box.id
                                boxPickerOpen = false
                            },
                        )
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { boxPickerOpen = false }) { Text("关闭") }
            },
        )
    }

    if (disconnectConfirmOpen) {
        WantAlertDialog(
            onDismissRequest = { disconnectConfirmOpen = false },
            title = { Text("断开新枝连接") },
            text = { Text("断开后将清除本机加密保存的 CLI AccessToken，不会影响新枝中已同步的笔记。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        disconnectConfirmOpen = false
                        XinzhiConfigStore.clear(context)
                        tokenInput = ""
                        scope.launch { snackbar.showSnackbar("已断开新枝连接") }
                    },
                ) { Text("确认断开") }
            },
            dismissButton = {
                WantTextButton(onClick = { disconnectConfirmOpen = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun StepBadge(number: String) {
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = number,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatusInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PickerRow(
    label: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.7f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ContainerOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun XinzhiPreviewSampleCard() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "样张",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "发送到 新枝 的效果预览",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "2026-12-08 10:12",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "希望本是无所谓有，无所谓无的。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "这句是全篇的落点",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "想记 · 读书笔记",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF10B981),
            )
        }
    }
}
