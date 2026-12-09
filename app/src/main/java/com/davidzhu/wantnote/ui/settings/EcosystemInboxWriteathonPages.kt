package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.sync.InboxConfig
import com.davidzhu.wantnote.sync.InboxConfigStore
import com.davidzhu.wantnote.sync.WriteathonConfig
import com.davidzhu.wantnote.sync.WriteathonConfigStore
import com.davidzhu.wantnote.sync.WriteathonSpace
import com.davidzhu.wantnote.sync.WriteathonSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.37.6：生态互联 → inBox 笔记 API 配置子页面。
 */
@Composable
internal fun InboxApiSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by InboxConfigStore.observe(context).collectAsStateWithLifecycle()
    var input by remember(saved.apiUrlOrToken) { mutableStateOf(saved.apiUrlOrToken) }
    var showRaw by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在 inBox 笔记 App 的「首页 → 侧边菜单 → 设置 → 账户 → Api」中获取专属 API 地址（或 Token）填入下方。保存后即可在主页长按卡片选择「发送到 inBox 笔记」。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("inBox 专属 API 地址 / Token（本机加密存储）", style = MaterialTheme.typography.labelLarge)
                WantButton(onClick = { showRaw = !showRaw }) {
                    Text(if (showRaw) "隐藏" else "显示")
                }
            }
            WantTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = "https://api.gudong.site/inbox/你的Token（或直接填 Token）",
                singleLine = true,
                visualTransformation = if (showRaw) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            val resolved = InboxConfig.normalizeInboxEndpoint(input)
            if (resolved.isNotBlank()) {
                Text(
                    text = "请求接口：${if (showRaw) resolved else "${InboxConfig.BASE_PREFIX}***"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "说明：单条笔记正文上限 3000 字，每天最多上传 50 条；笔记中的远程图床图片会以 Markdown 图片链接自动发送并在 inBox 中展示。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantButton(
                    onClick = {
                        val trimmed = input.trim()
                        if (trimmed.isNotBlank() && InboxConfig.normalizeInboxEndpoint(trimmed).isBlank()) {
                            scope.launch { snackbar.showSnackbar("请输入有效的 inBox API 地址或 Token") }
                            return@WantButton
                        }
                        InboxConfigStore.save(context, InboxConfig(apiUrlOrToken = trimmed))
                        scope.launch {
                            snackbar.showSnackbar(
                                if (trimmed.isBlank()) "已清空 inBox 笔记配置" else "inBox 笔记 API 配置已加密保存",
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("保存配置")
                }
                WantButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(InboxConfig.DOCS_URL)))
                        }
                    },
                ) {
                    Text("API 文档")
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

/**
 * 0.37.6：生态互联 → 写拉松 Writeathon 双向同步配置子页面。
 */
@Composable
internal fun WriteathonSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val allBoxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val localBoxNames = remember(allBoxes) { allBoxes.map { it.name }.distinct() }
    val scope = rememberCoroutineScope()
    val saved by WriteathonConfigStore.observe(context).collectAsStateWithLifecycle()

    var token by remember(saved.token) { mutableStateOf(saved.token) }
    var targetBoxName by remember(saved.targetBoxName) { mutableStateOf(saved.targetBoxName) }
    var selectedSpaceId by remember(saved.spaceId) { mutableStateOf(saved.spaceId) }
    var selectedSpaceTitle by remember(saved.spaceTitle) { mutableStateOf(saved.spaceTitle) }
    var spaces by remember {
        mutableStateOf(
            listOf(WriteathonSpace(saved.spaceId.ifBlank { "default" }, saved.spaceTitle.ifBlank { "默认空间" })),
        )
    }
    var showToken by remember { mutableStateOf(false) }

    var verifying by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var syncProgress by remember { mutableFloatStateOf(0f) }
    var syncStage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在写拉松（Writeathon）「设置 → 集成」中生成集成 Token 并粘贴到下方。验证通过后将自动获取用户 ID 与空间列表，支持卡片长按单条发送以及写拉松 ↔ 想记双向同步。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("集成 Token（x-writeathon-token）", style = MaterialTheme.typography.labelLarge)
                WantButton(onClick = { showToken = !showToken }) {
                    Text(if (showToken) "隐藏" else "显示")
                }
            }
            WantTextField(
                value = token,
                onValueChange = { token = it },
                placeholder = "粘贴写拉松集成 Token",
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            if (saved.isConfigured()) {
                Text(
                    text = "已绑定账号：${saved.username.ifBlank { saved.userId }}（ID: ${saved.userId}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantButton(
                    onClick = {
                        if (verifying || syncing) return@WantButton
                        val cleanToken = token.trim()
                        if (cleanToken.isBlank()) {
                            WriteathonConfigStore.save(context, WriteathonConfig())
                            statusBanner = false to "已清空写拉松配置"
                            scope.launch { snackbar.showSnackbar("已清空写拉松配置") }
                            return@WantButton
                        }
                        verifying = true
                        statusBanner = null
                        scope.launch {
                            val meRes = WriteathonSyncService.verifyTokenAndFetchMe(cleanToken)
                            meRes.fold(
                                onSuccess = { me ->
                                    val spRes = WriteathonSyncService.fetchSpaces(cleanToken, me.id)
                                    val fetchedSpaces = spRes.getOrDefault(listOf(WriteathonSpace("default", "默认空间")))
                                    spaces = fetchedSpaces
                                    val chosen = fetchedSpaces.firstOrNull { it.id == selectedSpaceId } ?: fetchedSpaces.first()
                                    selectedSpaceId = chosen.id
                                    selectedSpaceTitle = chosen.title
                                    val updated = saved.copy(
                                        token = cleanToken,
                                        userId = me.id,
                                        username = me.username,
                                        spaceId = chosen.id,
                                        spaceTitle = chosen.title,
                                        targetBoxName = targetBoxName.trim().ifBlank { "写拉松" },
                                    )
                                    WriteathonConfigStore.save(context, updated)
                                    verifying = false
                                    val msg = "验证成功：${me.username.ifBlank { me.id }}（共加载 ${fetchedSpaces.size} 个空间）"
                                    statusBanner = true to msg
                                    snackbar.showSnackbar(msg)
                                },
                                onFailure = { err ->
                                    verifying = false
                                    val m = err.message ?: "写拉松 Token 验证失败"
                                    statusBanner = false to m
                                    snackbar.showSnackbar(m)
                                },
                            )
                        }
                    },
                    enabled = !verifying && !syncing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (verifying) "验证中…" else "保存并验证连接")
                }
                WantButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WriteathonConfig.DOCS_URL)))
                        }
                    },
                ) {
                    Text("API 文档")
                }
            }
        }

        // 同步空间与本地卡片盒配置
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            EcosystemOptionDropdown(
                label = "写拉松同步空间",
                options = spaces.map { sp ->
                    val label = if (sp.emojiIcon.isNotBlank()) "${sp.emojiIcon} ${sp.title}" else sp.title
                    sp.id to label
                },
                selectedKey = selectedSpaceId,
                onSelect = { id, _ ->
                    val sp = spaces.firstOrNull { it.id == id } ?: return@EcosystemOptionDropdown
                    selectedSpaceId = sp.id
                    selectedSpaceTitle = sp.title
                    if (saved.isConfigured()) {
                        WriteathonConfigStore.save(
                            context,
                            saved.copy(spaceId = sp.id, spaceTitle = sp.title),
                        )
                    }
                },
                placeholder = "请选择写拉松空间",
            )

            if (localBoxNames.isNotEmpty()) {
                EcosystemOptionDropdown(
                    label = "本地目标卡片盒（双向同步）",
                    options = localBoxNames.map { it to it },
                    selectedKey = targetBoxName,
                    onSelect = { name, _ -> targetBoxName = name },
                    placeholder = "选择已有卡片盒或下方自定义输入",
                )
            } else {
                Text("本地目标卡片盒名称（双向同步此卡片盒）", style = MaterialTheme.typography.labelLarge)
            }
            WantTextField(
                value = targetBoxName,
                onValueChange = { targetBoxName = it },
                placeholder = "默认：写拉松",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (saved.lastSyncAt > 0L) {
                val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }
                Text(
                    text = "上次双向同步：${fmt.format(Date(saved.lastSyncAt))}（已关联 ${saved.mappings.size} 张卡片）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (syncing) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(syncStage.ifBlank { "正在双向同步…" }, style = MaterialTheme.typography.bodySmall)
                        Text("${(syncProgress.coerceIn(0f, 1f) * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    }
                    LinearProgressIndicator(
                        progress = { syncProgress.coerceIn(0.05f, 1f) },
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
                    if (syncing || verifying) return@WantButton
                    if (!saved.isConfigured()) {
                        scope.launch { snackbar.showSnackbar("请先填写 Token 并点击「保存并验证连接」") }
                        return@WantButton
                    }
                    // 先保存最新的目标卡片盒名称
                    val cleanBox = targetBoxName.trim().ifBlank { "写拉松" }
                    WriteathonConfigStore.save(
                        context,
                        saved.copy(
                            spaceId = selectedSpaceId,
                            spaceTitle = selectedSpaceTitle,
                            targetBoxName = cleanBox,
                        ),
                    )
                    syncing = true
                    syncProgress = 0.05f
                    syncStage = "正在启动写拉松双向同步…"
                    statusBanner = null
                    scope.launch {
                        val res = WriteathonSyncService.syncBidirectional(
                            context = context,
                            repository = repository,
                            onProgress = { p, s ->
                                syncProgress = p
                                syncStage = s
                            },
                        )
                        syncing = false
                        res.fold(
                            onSuccess = { report ->
                                val msg = report.summary()
                                statusBanner = true to msg
                                snackbar.showSnackbar(msg)
                            },
                            onFailure = { err ->
                                val m = err.message ?: "写拉松双向同步失败"
                                statusBanner = false to m
                                snackbar.showSnackbar(m)
                            },
                        )
                    }
                },
                enabled = !syncing && !verifying,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (syncing) "双向同步中…" else "立即双向同步（写拉松 ↔ 想记）")
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
