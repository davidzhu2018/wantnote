package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import com.davidzhu.wantnote.ui.components.WantTextButton
import androidx.compose.ui.text.style.TextOverflow
import top.yukonga.miuix.kmp.basic.Icon
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.WantDropdownMenu
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalSyncDirection
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.GetNoteConfig
import com.davidzhu.wantnote.sync.GetNoteConfigStore
import com.davidzhu.wantnote.sync.GetNoteSyncService
import com.davidzhu.wantnote.sync.YuqueConfig
import com.davidzhu.wantnote.sync.YuqueConfigStore
import com.davidzhu.wantnote.sync.YuqueSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantSwitch
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.UUID

// ==================== 1. 语雀双向同步与规则管理页面 ====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun YuqueSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val saved by YuqueConfigStore.observe(context).collectAsStateWithLifecycle()

    var token by remember(saved.token) { mutableStateOf(saved.token) }
    var apiBase by remember(saved.apiBase) { mutableStateOf(saved.apiBase) }
    var showToken by remember { mutableStateOf(false) }

    var localBoxes by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        localBoxes = runCatching { repository.getAllBoxes().map { it.name }.filter { it.isNotBlank() } }
            .getOrDefault(emptyList())
    }

    var manualRepoId by remember(saved.cachedRepos) {
        mutableStateOf(saved.cachedRepos.firstOrNull()?.id.orEmpty())
    }
    var manualBoxName by remember { mutableStateOf("语雀") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }

    fun verifyAndRefresh() {
        if (busy) return
        val cleanToken = token.trim()
        val cleanBase = apiBase.trim().ifBlank { YuqueConfig.DEFAULT_API_BASE }
        if (cleanToken.isBlank()) {
            YuqueConfigStore.save(context, YuqueConfig())
            statusBanner = false to "已清空语雀配置"
            scope.launch { snackbar.showSnackbar("已清空语雀配置") }
            return
        }
        busy = true
        progress = 0.2f
        stage = "正在验证语雀 Token 并拉取知识库列表…"
        statusBanner = null
        scope.launch {
            val uRes = YuqueSyncService.verifyTokenAndFetchUser(cleanToken, cleanBase)
            uRes.fold(
                onSuccess = { user ->
                    val rRes = YuqueSyncService.fetchRepos(cleanToken, user.login, cleanBase)
                    val repos = rRes.getOrDefault(emptyList())
                    val updated = saved.copy(
                        token = cleanToken,
                        apiBase = cleanBase,
                        userId = user.id,
                        login = user.login,
                        username = user.name,
                        cachedRepos = repos,
                    )
                    YuqueConfigStore.save(context, updated)
                    if (manualRepoId.isBlank()) manualRepoId = repos.firstOrNull()?.id.orEmpty()
                    busy = false
                    val msg = "验证成功：${user.name}（已获取 ${repos.size} 个知识库）"
                    statusBanner = true to msg
                    snackbar.showSnackbar(msg)
                },
                onFailure = { err ->
                    busy = false
                    val m = err.message ?: "语雀验证失败"
                    statusBanner = false to m
                    snackbar.showSnackbar(m)
                },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在语雀「个人设置 → Token」创建 Personal Access Token 填入下方。支持手动将指定知识库单向拉取到想记卡片盒，也支持参考 Dinox 模式创建多条自定义拉取/推送/双向同步规则。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 账号配置卡片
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
                Text("语雀 Token（X-Auth-Token）", style = MaterialTheme.typography.labelLarge)
                WantButton(onClick = { showToken = !showToken }) { Text(if (showToken) "隐藏" else "显示") }
            }
            WantTextField(
                value = token,
                onValueChange = { token = it },
                placeholder = "粘贴语雀 Personal Access Token",
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = apiBase,
                onValueChange = { apiBase = it },
                placeholder = YuqueConfig.DEFAULT_API_BASE,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (saved.isConfigured()) {
                Text(
                    text = "已绑定语雀账号：${saved.username}（@${saved.login}）· 知识库 ${saved.cachedRepos.size} 个",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy) "处理中…" else "保存并拉取知识库")
                }
                WantButton(
                    onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(YuqueConfig.DOCS_URL))) }
                    },
                ) {
                    Text("开发者文档")
                }
            }
        }

        // 手动单向拉取卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("手动单向同步（语雀知识库 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (saved.cachedRepos.isEmpty()) {
                Text(
                    text = "请先点击上方「保存并拉取知识库」获取语雀知识库列表。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                EcosystemOptionDropdown(
                    label = "选择语雀知识库",
                    options = saved.cachedRepos.map { it.id to "${it.name} (${it.itemsCount})" },
                    selectedKey = manualRepoId,
                    onSelect = { id, _ -> manualRepoId = id },
                    placeholder = "请选择语雀知识库",
                )
            }
            if (localBoxes.isNotEmpty()) {
                EcosystemOptionDropdown(
                    label = "目标想记卡片盒",
                    options = localBoxes.map { it to it },
                    selectedKey = manualBoxName,
                    onSelect = { name, _ -> manualBoxName = name },
                    placeholder = "选择已有卡片盒或下方自定义输入",
                )
            } else {
                Text("目标想记卡片盒", style = MaterialTheme.typography.labelLarge)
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
                    val repo = saved.cachedRepos.firstOrNull { it.id == manualRepoId }
                    if (repo == null) {
                        scope.launch { snackbar.showSnackbar("请先选择一个语雀知识库") }
                        return@WantButton
                    }
                    busy = true
                    progress = 0.05f
                    stage = "正在启动语雀单向拉取…"
                    statusBanner = null
                    scope.launch {
                        val res = YuqueSyncService.manualPullFromRepo(
                            context = context,
                            repository = repository,
                            repoId = repo.id,
                            repoName = repo.name,
                            localBoxName = manualBoxName.trim().ifBlank { "语雀" },
                            onProgress = { p, s -> progress = p; stage = s },
                        )
                        busy = false
                        res.fold(
                            onSuccess = { rep ->
                                val msg = rep.summary("语雀单向拉取")
                                statusBanner = true to msg
                                snackbar.showSnackbar(msg)
                            },
                            onFailure = { err ->
                                val m = err.message ?: "语雀拉取失败"
                                statusBanner = false to m
                                snackbar.showSnackbar(m)
                            },
                        )
                    }
                },
                enabled = !busy && saved.isConfigured() && saved.cachedRepos.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("立即单向拉取到卡片盒")
            }
        }

        // 实时进度与状态提示
        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stage.ifBlank { "正在同步…" }, style = MaterialTheme.typography.bodySmall)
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

        // 自定义同步规则（参考 Dinox 同步规则）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("自定义同步规则（${saved.rules.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = {
                        editingRule = null
                        showRuleDialog = true
                    },
                    enabled = !busy,
                ) { Text("新建规则") }
                if (saved.rules.any { it.enabled }) {
                    WantButton(
                        onClick = {
                            if (busy) return@WantButton
                            busy = true
                            progress = 0.05f
                            stage = "正在顺序执行全部已启用规则…"
                            statusBanner = null
                            scope.launch {
                                val enabledRules = saved.rules.filter { it.enabled }
                                var okCount = 0
                                var failMsg = ""
                                for ((idx, r) in enabledRules.withIndex()) {
                                    stage = "执行规则 (${idx + 1}/${enabledRules.size})：${r.name}"
                                    val res = YuqueSyncService.runRule(context, repository, r, persistRuleStatus = true) { p, s ->
                                        progress = (idx + p) / enabledRules.size.coerceAtLeast(1)
                                        stage = s
                                    }
                                    res.fold(
                                        onSuccess = { okCount += 1 },
                                        onFailure = { e -> failMsg = e.message.orEmpty() },
                                    )
                                }
                                busy = false
                                val msg = if (failMsg.isBlank()) {
                                    "已完成全部 $okCount 条语雀同步规则"
                                } else {
                                    "已执行 $okCount/${enabledRules.size} 条规则（失败：$failMsg）"
                                }
                                statusBanner = (failMsg.isBlank()) to msg
                                snackbar.showSnackbar(msg)
                            }
                        },
                        enabled = !busy,
                    ) { Text("执行全部") }
                }
            }
        }

        if (saved.rules.isEmpty()) {
            Text(
                text = "暂无自定义同步规则。点击「新建规则」即可像 Dinox 一样配置指定语雀知识库与本地卡片盒的拉取、推送或双向同步。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            saved.rules.forEach { rule ->
                ExternalSyncRuleCard(
                    rule = rule,
                    remotePlatformLabel = "语雀",
                    busy = busy,
                    onToggle = { enabled ->
                        val next = saved.copy(rules = saved.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                        YuqueConfigStore.save(context, next)
                    },
                    onRunNow = {
                        if (busy) return@ExternalSyncRuleCard
                        busy = true
                        progress = 0.05f
                        stage = "正在执行规则「${rule.name}」…"
                        statusBanner = null
                        scope.launch {
                            val res = YuqueSyncService.runRule(context, repository, rule, persistRuleStatus = true) { p, s ->
                                progress = p
                                stage = s
                            }
                            busy = false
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
                        YuqueConfigStore.save(context, saved.copy(rules = saved.rules.filterNot { it.id == rule.id }))
                        scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                    },
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleDialog) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "语雀知识库",
            remoteSpaces = saved.cachedRepos.map { it.id to "${it.name} (${it.itemsCount})" },
            localBoxes = localBoxes,
            initial = editingRule,
            onDismiss = { showRuleDialog = false },
            onSave = { newRule ->
                val exists = saved.rules.any { it.id == newRule.id }
                val updatedList = if (exists) {
                    saved.rules.map { if (it.id == newRule.id) newRule else it }
                } else {
                    saved.rules + newRule
                }
                YuqueConfigStore.save(context, saved.copy(rules = updatedList))
                showRuleDialog = false
                scope.launch { snackbar.showSnackbar("已保存语雀同步规则「${newRule.name}」") }
            },
        )
    }
}

// ==================== 2. 得到大脑（Get 笔记）双向同步与规则管理页面 ====================

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GetNoteSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val scope = rememberCoroutineScope()
    val saved by GetNoteConfigStore.observe(context).collectAsStateWithLifecycle()

    var apiKey by remember(saved.apiKey) { mutableStateOf(saved.apiKey) }
    var clientId by remember(saved.clientId) { mutableStateOf(saved.clientId) }
    var showKey by remember { mutableStateOf(false) }

    var localBoxes by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        localBoxes = runCatching { repository.getAllBoxes().map { it.name }.filter { it.isNotBlank() } }
            .getOrDefault(emptyList())
    }

    var manualTopicId by remember(saved.cachedTopics) {
        mutableStateOf(saved.cachedTopics.firstOrNull()?.topicId ?: GetNoteConfig.ALL_NOTES_TOPIC_ID)
    }
    var manualBoxName by remember { mutableStateOf("得到大脑") }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }

    fun verifyAndRefresh() {
        if (busy) return
        val k = apiKey.trim()
        val cid = clientId.trim()
        if (k.isBlank() && cid.isBlank()) {
            GetNoteConfigStore.save(context, GetNoteConfig())
            statusBanner = false to "已清空得到大脑配置"
            scope.launch { snackbar.showSnackbar("已清空得到大脑配置") }
            return
        }
        busy = true
        progress = 0.2f
        stage = "正在验证得到大脑 OpenAPI 凭据并拉取知识库…"
        statusBanner = null
        scope.launch {
            val res = GetNoteSyncService.verifyAndFetchTopics(k, cid)
            busy = false
            res.fold(
                onSuccess = { topics ->
                    val updated = saved.copy(
                        apiKey = k,
                        clientId = cid,
                        cachedTopics = topics,
                    )
                    GetNoteConfigStore.save(context, updated)
                    if (topics.none { it.topicId == manualTopicId }) {
                        manualTopicId = topics.firstOrNull()?.topicId ?: GetNoteConfig.ALL_NOTES_TOPIC_ID
                    }
                    val msg = "验证成功：共加载 ${topics.size} 个知识库/来源"
                    statusBanner = true to msg
                    snackbar.showSnackbar(msg)
                },
                onFailure = { err ->
                    val m = err.message ?: "得到大脑验证失败"
                    statusBanner = false to m
                    snackbar.showSnackbar(m)
                },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "在得到大脑开放平台（www.biji.com/openapi）创建应用获取 API Key（gk_live_...）与 Client ID（cli_...）。支持手动从指定知识库单向拉取到想记卡片盒，也支持参考 Dinox 模式创建多条自定义拉取/推送/双向同步规则。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 凭据配置卡片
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
                Text("API Key（Authorization）", style = MaterialTheme.typography.labelLarge)
                WantButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示") }
            }
            WantTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = "gk_live_xxxxx",
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Client ID（X-Client-ID）", style = MaterialTheme.typography.labelLarge)
            WantTextField(
                value = clientId,
                onValueChange = { clientId = it },
                placeholder = "cli_xxxxx",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (saved.isConfigured()) {
                Text(
                    text = "已配置得到大脑 OpenAPI · 知识库 ${saved.cachedTopics.size} 个",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = { verifyAndRefresh() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy) "处理中…" else "保存并拉取知识库")
                }
                WantButton(
                    onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GetNoteConfig.DOCS_URL))) }
                    },
                ) {
                    Text("API 文档")
                }
            }
        }

        // 手动单向拉取卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("手动单向同步（得到大脑知识库 → 想记卡片盒）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (saved.cachedTopics.isEmpty()) {
                Text(
                    text = "请先点击上方「保存并拉取知识库」获取得到大脑知识库列表。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                EcosystemOptionDropdown(
                    label = "选择得到大脑知识库",
                    options = saved.cachedTopics.map { t ->
                        val suffix = if (t.readOnly) " [订阅]" else if (t.noteCount > 0) " (${t.noteCount})" else ""
                        t.topicId to "${t.name}$suffix"
                    },
                    selectedKey = manualTopicId,
                    onSelect = { id, _ -> manualTopicId = id },
                    placeholder = "请选择得到大脑知识库",
                )
            }
            if (localBoxes.isNotEmpty()) {
                EcosystemOptionDropdown(
                    label = "目标想记卡片盒",
                    options = localBoxes.map { it to it },
                    selectedKey = manualBoxName,
                    onSelect = { name, _ -> manualBoxName = name },
                    placeholder = "选择已有卡片盒或下方自定义输入",
                )
            } else {
                Text("目标想记卡片盒", style = MaterialTheme.typography.labelLarge)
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
                    val topic = saved.cachedTopics.firstOrNull { it.topicId == manualTopicId }
                    val tId = topic?.topicId ?: GetNoteConfig.ALL_NOTES_TOPIC_ID
                    val tName = topic?.name ?: "全部笔记"
                    busy = true
                    progress = 0.05f
                    stage = "正在启动得到大脑单向拉取…"
                    statusBanner = null
                    scope.launch {
                        val res = GetNoteSyncService.manualPullFromTopic(
                            context = context,
                            repository = repository,
                            topicId = tId,
                            topicName = tName,
                            localBoxName = manualBoxName.trim().ifBlank { "得到大脑" },
                            onProgress = { p, s -> progress = p; stage = s },
                        )
                        busy = false
                        res.fold(
                            onSuccess = { rep ->
                                val msg = rep.summary("得到大脑单向拉取")
                                statusBanner = true to msg
                                snackbar.showSnackbar(msg)
                            },
                            onFailure = { err ->
                                val m = err.message ?: "得到大脑拉取失败"
                                statusBanner = false to m
                                snackbar.showSnackbar(m)
                            },
                        )
                    }
                },
                enabled = !busy && saved.isConfigured(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("立即单向拉取到卡片盒")
            }
        }

        if (busy) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stage.ifBlank { "正在同步…" }, style = MaterialTheme.typography.bodySmall)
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

        // 自定义同步规则（参考 Dinox 同步规则）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("自定义同步规则（${saved.rules.size}）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = {
                        editingRule = null
                        showRuleDialog = true
                    },
                    enabled = !busy,
                ) { Text("新建规则") }
                if (saved.rules.any { it.enabled }) {
                    WantButton(
                        onClick = {
                            if (busy) return@WantButton
                            busy = true
                            progress = 0.05f
                            stage = "正在顺序执行全部已启用规则…"
                            statusBanner = null
                            scope.launch {
                                val enabledRules = saved.rules.filter { it.enabled }
                                var okCount = 0
                                var failMsg = ""
                                for ((idx, r) in enabledRules.withIndex()) {
                                    stage = "执行规则 (${idx + 1}/${enabledRules.size})：${r.name}"
                                    val res = GetNoteSyncService.runRule(context, repository, r, persistRuleStatus = true) { p, s ->
                                        progress = (idx + p) / enabledRules.size.coerceAtLeast(1)
                                        stage = s
                                    }
                                    res.fold(
                                        onSuccess = { okCount += 1 },
                                        onFailure = { e -> failMsg = e.message.orEmpty() },
                                    )
                                }
                                busy = false
                                val msg = if (failMsg.isBlank()) {
                                    "已完成全部 $okCount 条得到大脑同步规则"
                                } else {
                                    "已执行 $okCount/${enabledRules.size} 条规则（失败：$failMsg）"
                                }
                                statusBanner = (failMsg.isBlank()) to msg
                                snackbar.showSnackbar(msg)
                            }
                        },
                        enabled = !busy,
                    ) { Text("执行全部") }
                }
            }
        }

        if (saved.rules.isEmpty()) {
            Text(
                text = "暂无自定义同步规则。点击「新建规则」即可配置指定得到大脑知识库与本地卡片盒的拉取、推送或双向同步。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            saved.rules.forEach { rule ->
                ExternalSyncRuleCard(
                    rule = rule,
                    remotePlatformLabel = "得到大脑",
                    busy = busy,
                    onToggle = { enabled ->
                        val next = saved.copy(rules = saved.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it })
                        GetNoteConfigStore.save(context, next)
                    },
                    onRunNow = {
                        if (busy) return@ExternalSyncRuleCard
                        busy = true
                        progress = 0.05f
                        stage = "正在执行规则「${rule.name}」…"
                        statusBanner = null
                        scope.launch {
                            val res = GetNoteSyncService.runRule(context, repository, rule, persistRuleStatus = true) { p, s ->
                                progress = p
                                stage = s
                            }
                            busy = false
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
                        GetNoteConfigStore.save(context, saved.copy(rules = saved.rules.filterNot { it.id == rule.id }))
                        scope.launch { snackbar.showSnackbar("已删除规则「${rule.name}」") }
                    },
                )
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }

    if (showRuleDialog) {
        ExternalSyncRuleEditorDialog(
            platformLabel = "得到大脑知识库",
            remoteSpaces = saved.cachedTopics.map { it.topicId to (it.name + if (it.readOnly) " [只读订阅]" else "") },
            localBoxes = localBoxes,
            initial = editingRule,
            onDismiss = { showRuleDialog = false },
            onSave = { newRule ->
                val exists = saved.rules.any { it.id == newRule.id }
                val updatedList = if (exists) {
                    saved.rules.map { if (it.id == newRule.id) newRule else it }
                } else {
                    saved.rules + newRule
                }
                GetNoteConfigStore.save(context, saved.copy(rules = updatedList))
                showRuleDialog = false
                scope.launch { snackbar.showSnackbar("已保存得到大脑同步规则「${newRule.name}」") }
            },
        )
    }
}

// ==================== 公共规则卡片与新建/编辑规则弹窗 ====================

@Composable
internal fun ExternalSyncRuleCard(
    rule: ExternalSyncRule,
    remotePlatformLabel: String,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
            .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(rule.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = rule.direction.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            WantSwitch(checked = rule.enabled, onCheckedChange = onToggle)
        }
        val arrow = when (rule.direction) {
            ExternalSyncDirection.PULL -> "→"
            ExternalSyncDirection.PUSH -> "←"
            ExternalSyncDirection.BIDIRECTIONAL -> "↔"
        }
        Text(
            text = "$remotePlatformLabel「${rule.remoteSpaceName.ifBlank { rule.remoteSpaceId }}」 $arrow 想记卡片盒「${rule.localBoxName}」" +
                if (rule.tagFilter.isNotBlank()) " · 标签 #${rule.tagFilter}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (rule.lastRunAt > 0L || rule.lastStatus.isNotBlank()) {
            val timePart = if (rule.lastRunAt > 0L) Dates.formatTime(rule.lastRunAt) else ""
            Text(
                text = listOf(timePart, rule.lastStatus).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WantButton(onClick = onRunNow, enabled = !busy, modifier = Modifier.weight(1f)) { Text("立即同步") }
            WantButton(onClick = onEdit, enabled = !busy) { Text("编辑") }
            WantButton(onClick = onDelete, enabled = !busy) { Text("删除") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExternalSyncRuleEditorDialog(
    platformLabel: String,
    remoteSpaces: List<Pair<String, String>>,
    localBoxes: List<String>,
    initial: ExternalSyncRule?,
    onDismiss: () -> Unit,
    onSave: (ExternalSyncRule) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var direction by remember(initial) { mutableStateOf(initial?.direction ?: ExternalSyncDirection.BIDIRECTIONAL) }
    var remoteId by remember(initial, remoteSpaces) {
        mutableStateOf(initial?.remoteSpaceId?.ifBlank { null } ?: remoteSpaces.firstOrNull()?.first.orEmpty())
    }
    var remoteName by remember(initial, remoteSpaces) {
        mutableStateOf(initial?.remoteSpaceName?.ifBlank { null } ?: remoteSpaces.firstOrNull()?.second.orEmpty())
    }
    var localBox by remember(initial, localBoxes) {
        mutableStateOf(initial?.localBoxName?.ifBlank { null } ?: localBoxes.firstOrNull().orEmpty().ifBlank { "默认卡片盒" })
    }
    var tagFilter by remember(initial) { mutableStateOf(initial?.tagFilter.orEmpty()) }
    var errMsg by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (initial == null) "新建同步规则" else "编辑同步规则",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("规则名称", style = MaterialTheme.typography.labelLarge)
                WantTextField(
                    value = name,
                    onValueChange = { name = it; errMsg = null },
                    placeholder = "例如：读书笔记双向同步",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("同步方向", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ExternalSyncDirection.entries.forEach { d ->
                        WantFilterChip(
                            selected = direction == d,
                            onClick = { direction = d },
                            label = { Text(d.label) },
                        )
                    }
                }

                if (remoteSpaces.isNotEmpty()) {
                    EcosystemOptionDropdown(
                        label = "选择$platformLabel",
                        options = remoteSpaces,
                        selectedKey = remoteId,
                        onSelect = { id, label ->
                            remoteId = id
                            remoteName = label
                            errMsg = null
                        },
                        placeholder = "请选择$platformLabel",
                    )
                } else {
                    Text("选择$platformLabel", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "未获取到远端知识库列表，请先在上一页验证连接并拉取知识库，或手动填入知识库 ID。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    WantTextField(
                        value = remoteId,
                        onValueChange = { remoteId = it; if (remoteName.isBlank()) remoteName = it },
                        placeholder = "远端知识库 ID",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (localBoxes.isNotEmpty()) {
                    EcosystemOptionDropdown(
                        label = "对应想记卡片盒",
                        options = localBoxes.map { it to it },
                        selectedKey = localBox,
                        onSelect = { b, _ -> localBox = b },
                        placeholder = "选择已有卡片盒或下方自定义输入",
                    )
                } else {
                    Text("对应想记卡片盒", style = MaterialTheme.typography.labelLarge)
                }
                WantTextField(
                    value = localBox,
                    onValueChange = { localBox = it },
                    placeholder = "本地卡片盒名称（不存在将自动创建）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("可选标签过滤 / 拉取自动加标签", style = MaterialTheme.typography.labelLarge)
                WantTextField(
                    value = tagFilter,
                    onValueChange = { tagFilter = it },
                    placeholder = "留空则同步整个卡片盒，填写如「读书」则仅同步/附加该标签",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                errMsg?.let { e ->
                    Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WantButton(
                    onClick = {
                        val finalRemoteId = remoteId.trim()
                        val finalBox = localBox.trim()
                        if (finalRemoteId.isBlank()) {
                            errMsg = "请选择或填写一个远端知识库"
                            return@WantButton
                        }
                        if (finalBox.isBlank()) {
                            errMsg = "请填写本地目标卡片盒名称"
                            return@WantButton
                        }
                        val finalName = name.trim().ifBlank { "${remoteName.ifBlank { finalRemoteId }} ↔ $finalBox" }
                        onSave(
                            ExternalSyncRule(
                                id = initial?.id ?: UUID.randomUUID().toString(),
                                name = finalName,
                                direction = direction,
                                remoteSpaceId = finalRemoteId,
                                remoteSpaceName = remoteName.ifBlank { finalRemoteId },
                                localBoxName = finalBox,
                                tagFilter = tagFilter.trim().removePrefix("#"),
                                enabled = initial?.enabled ?: true,
                                lastRunAt = initial?.lastRunAt ?: 0L,
                                lastStatus = initial?.lastStatus.orEmpty(),
                            ),
                        )
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存规则") }
                WantButton(onClick = onDismiss) { Text("取消") }
            }
        }
    }
}


/**
 * 0.39.1：生态互联通用紧凑下拉选择器（用于选择卡片盒、知识库、笔记本、专辑、空间或仓库目录）。
 */
@Composable
internal fun EcosystemOptionDropdown(
    label: String,
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (id: String, displayLabel: String) -> Unit,
    placeholder: String = "请选择",
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selectedKey }?.second
        ?: selectedKey.takeIf { it.isNotBlank() && options.none { opt -> opt.first == it } }
        ?: placeholder

    Box(modifier = modifier.fillMaxWidth()) {
        WantTextButton(
            onClick = { if (options.isNotEmpty()) expanded = !expanded },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = selectedLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
            }
        }
        WantDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.fillMaxWidth(0.86f),
        ) {
            options.forEach { (id, display) ->
                val isSelected = id == selectedKey
                WantDropdownMenuItem(
                    text = {
                        Text(
                            text = if (isSelected) "✓ $display" else display,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(id, display)
                    },
                )
            }
        }
    }
}
