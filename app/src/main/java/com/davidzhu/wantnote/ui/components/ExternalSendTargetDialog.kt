package com.davidzhu.wantnote.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.sync.GetNoteConfig
import com.davidzhu.wantnote.sync.GetNoteConfigStore
import com.davidzhu.wantnote.sync.GetNoteSyncService
import com.davidzhu.wantnote.sync.YuqueConfigStore
import com.davidzhu.wantnote.sync.YuqueSyncService
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.37.8：卡片长按「发送到语雀」目标知识库选择弹窗（支持实时刷新知识库列表）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun YuqueSendTargetDialog(
    noteTitle: String,
    sending: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: (repoId: String, repoName: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by YuqueConfigStore.observe(context).collectAsStateWithLifecycle()

    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedRepoId by remember(cfg.cachedRepos) {
        mutableStateOf(cfg.cachedRepos.firstOrNull()?.id.orEmpty())
    }

    fun refreshRepos() {
        if (refreshing || !cfg.isConfigured()) return
        refreshing = true
        errorMsg = null
        scope.launch {
            val res = YuqueSyncService.fetchRepos(cfg.token, cfg.login, cfg.resolvedApiBase())
            refreshing = false
            res.fold(
                onSuccess = { repos ->
                    YuqueConfigStore.save(context, cfg.copy(cachedRepos = repos))
                    if (repos.none { it.id == selectedRepoId }) {
                        selectedRepoId = repos.firstOrNull()?.id.orEmpty()
                    }
                },
                onFailure = { e -> errorMsg = e.message ?: "拉取语雀知识库失败" },
            )
        }
    }

    // 若本地尚无缓存知识库，自动拉取一次
    LaunchedEffect(cfg.isConfigured(), cfg.cachedRepos.size) {
        if (cfg.isConfigured() && cfg.cachedRepos.isEmpty()) {
            refreshRepos()
        }
    }

    Dialog(
        onDismissRequest = { if (!sending && !refreshing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .heightIn(max = 560.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("发送到语雀", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "笔记：「$noteTitle」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantButton(
                    onClick = { refreshRepos() },
                    enabled = !refreshing && !sending && cfg.isConfigured(),
                ) {
                    Text(if (refreshing) "刷新中…" else "刷新知识库")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!cfg.isConfigured()) {
                    Text(
                        text = "尚未配置语雀账号，请先前往「设置 → 生态互联 → 语雀」填写 Token 并验证连接。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (cfg.cachedRepos.isEmpty()) {
                    Text(
                        text = if (refreshing) "正在获取语雀知识库列表…" else "未找到可用的语雀文档知识库，请点击右上角「刷新知识库」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("选择目标语雀知识库", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        cfg.cachedRepos.forEach { repo ->
                            WantFilterChip(
                                selected = selectedRepoId == repo.id,
                                onClick = { if (!sending) selectedRepoId = repo.id },
                                label = { Text("${repo.name} (${repo.itemsCount})") },
                            )
                        }
                    }
                }
                errorMsg?.let { e ->
                    Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val chosenRepo = cfg.cachedRepos.firstOrNull { it.id == selectedRepoId }
                WantButton(
                    onClick = {
                        if (chosenRepo != null) {
                            onConfirmSend(chosenRepo.id, chosenRepo.name)
                        }
                    },
                    enabled = !sending && !refreshing && chosenRepo != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (sending) "发送中…" else "确认发送")
                }
                WantButton(
                    onClick = onDismiss,
                    enabled = !sending && !refreshing,
                ) {
                    Text("取消")
                }
            }
        }
    }
}

/**
 * 0.37.8：卡片长按「发送到得到大脑」目标知识库选择弹窗（自动过滤只读订阅知识库，支持实时刷新）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GetNoteSendTargetDialog(
    noteTitle: String,
    sending: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: (topicId: String, topicName: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by GetNoteConfigStore.observe(context).collectAsStateWithLifecycle()

    val writableTopics = remember(cfg.cachedTopics) {
        val list = cfg.cachedTopics.filterNot { it.readOnly }
        if (list.any { it.topicId == GetNoteConfig.ALL_NOTES_TOPIC_ID }) {
            list
        } else {
            listOf(
                com.davidzhu.wantnote.sync.GetNoteTopic(
                    topicId = GetNoteConfig.ALL_NOTES_TOPIC_ID,
                    name = "全部笔记（不指定知识库）",
                ),
            ) + list
        }
    }

    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedTopicId by remember(writableTopics) {
        mutableStateOf(writableTopics.firstOrNull()?.topicId ?: GetNoteConfig.ALL_NOTES_TOPIC_ID)
    }

    fun refreshTopics() {
        if (refreshing || !cfg.isConfigured()) return
        refreshing = true
        errorMsg = null
        scope.launch {
            val res = GetNoteSyncService.verifyAndFetchTopics(cfg.apiKey, cfg.clientId)
            refreshing = false
            res.fold(
                onSuccess = { topics ->
                    GetNoteConfigStore.save(context, cfg.copy(cachedTopics = topics))
                },
                onFailure = { e -> errorMsg = e.message ?: "拉取得到大脑知识库失败" },
            )
        }
    }

    LaunchedEffect(cfg.isConfigured(), cfg.cachedTopics.size) {
        if (cfg.isConfigured() && cfg.cachedTopics.isEmpty()) {
            refreshTopics()
        }
    }

    Dialog(
        onDismissRequest = { if (!sending && !refreshing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .heightIn(max = 560.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("发送到得到大脑", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "笔记：「$noteTitle」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantButton(
                    onClick = { refreshTopics() },
                    enabled = !refreshing && !sending && cfg.isConfigured(),
                ) {
                    Text(if (refreshing) "刷新中…" else "刷新知识库")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!cfg.isConfigured()) {
                    Text(
                        text = "尚未配置得到大脑（Get 笔记）OpenAPI，请先前往「设置 → 生态互联 → 得到大脑（Get 笔记）」填写 API Key 与 Client ID。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text("选择目标得到大脑知识库（已自动隐藏只读订阅知识库）", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        writableTopics.forEach { t ->
                            val suffix = if (t.noteCount > 0) " (${t.noteCount})" else ""
                            WantFilterChip(
                                selected = selectedTopicId == t.topicId,
                                onClick = { if (!sending) selectedTopicId = t.topicId },
                                label = { Text("${t.name}$suffix") },
                            )
                        }
                    }
                }
                errorMsg?.let { e ->
                    Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val chosenTopic = writableTopics.firstOrNull { it.topicId == selectedTopicId }
                WantButton(
                    onClick = {
                        if (chosenTopic != null) {
                            onConfirmSend(chosenTopic.topicId, chosenTopic.name)
                        }
                    },
                    enabled = !sending && !refreshing && cfg.isConfigured() && chosenTopic != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (sending) "发送中…" else "确认发送")
                }
                WantButton(
                    onClick = onDismiss,
                    enabled = !sending && !refreshing,
                ) {
                    Text("取消")
                }
            }
        }
    }
}


/**
 * 0.38.7：卡片长按「发送到新枝」目标专辑选择弹窗（支持默认暂存箱或任意新枝专辑，支持实时刷新）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun XinzhiSendTargetDialog(
    noteTitle: String,
    sending: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: (containerId: String, containerTitle: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by com.davidzhu.wantnote.sync.XinzhiConfigStore.observe(context).collectAsStateWithLifecycle()
    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedContainerId by remember(cfg.defaultContainerId, cfg.cachedContainers) {
        mutableStateOf(cfg.defaultContainerId)
    }

    fun refreshContainers() {
        if (refreshing || !cfg.isConfigured()) return
        refreshing = true
        errorMsg = null
        scope.launch {
            val res = com.davidzhu.wantnote.sync.XinzhiSyncService.fetchContainers(cfg.cliToken)
            refreshing = false
            res.fold(
                onSuccess = { list ->
                    com.davidzhu.wantnote.sync.XinzhiConfigStore.save(context, cfg.copy(cachedContainers = list))
                },
                onFailure = { e -> errorMsg = e.message ?: "拉取新枝专辑失败" },
            )
        }
    }

    LaunchedEffect(cfg.isConfigured(), cfg.cachedContainers.size) {
        if (cfg.isConfigured() && cfg.cachedContainers.isEmpty()) {
            refreshContainers()
        }
    }

    Dialog(
        onDismissRequest = { if (!sending && !refreshing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .heightIn(max = 560.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("发送到新枝", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "笔记：「$noteTitle」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantButton(
                    onClick = { refreshContainers() },
                    enabled = !refreshing && !sending && cfg.isConfigured(),
                ) {
                    Text(if (refreshing) "刷新中…" else "刷新专辑")
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!cfg.isConfigured()) {
                    Text(
                        text = "尚未连接新枝，请先前往「设置 → 生态互联 → 新枝」粘贴 CLI AccessToken。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text("选择目标新枝专辑", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WantFilterChip(
                            selected = selectedContainerId.isBlank(),
                            onClick = { if (!sending) selectedContainerId = "" },
                            label = { Text("默认（暂存箱）") },
                        )
                        cfg.cachedContainers.forEach { c ->
                            WantFilterChip(
                                selected = selectedContainerId == c.id,
                                onClick = { if (!sending) selectedContainerId = c.id },
                                label = { Text(c.title) },
                            )
                        }
                    }
                }
                errorMsg?.let { e ->
                    Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WantTextButton(onClick = { if (!sending) onDismiss() }, enabled = !sending) {
                    Text("取消")
                }
                WantButton(
                    onClick = {
                        val pickedTitle = cfg.cachedContainers.firstOrNull { it.id == selectedContainerId }?.title
                            ?: "默认（暂存箱）"
                        onConfirmSend(selectedContainerId, pickedTitle)
                    },
                    enabled = !sending && cfg.isConfigured(),
                ) {
                    Text(if (sending) "发送中…" else "发送")
                }
            }
        }
    }
}
