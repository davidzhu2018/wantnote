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


/**
 * 0.39.3：通用单篇发送目标选择平台（补齐 Obsidian / Atomd / 思源笔记 / 腾讯 IMA / 印象笔记 / 闪念贝壳）。
 */
enum class EcosystemSendPlatform(
    val displayName: String,
    val spaceLabel: String,
    val refreshLabel: String,
    val unconfiguredHint: String,
) {
    OBSIDIAN(
        displayName = "Obsidian",
        spaceLabel = "目标目录",
        refreshLabel = "扫描目录",
        unconfiguredHint = "尚未关联本地 Obsidian 仓库，请先前往「设置 → 生态互联 → Obsidian」选择仓库目录。",
    ),
    ATOMD(
        displayName = "Atomd",
        spaceLabel = "目标目录",
        refreshLabel = "扫描目录",
        unconfiguredHint = "尚未关联本地 Atomd 仓库，请先前往「设置 → 生态互联 → Atomd」选择仓库目录。",
    ),
    SIYUAN(
        displayName = "思源笔记",
        spaceLabel = "目标笔记本",
        refreshLabel = "刷新笔记本",
        unconfiguredHint = "尚未配置思源笔记连接，请先前往「设置 → 生态互联 → 思源笔记」配置地址与 API token。",
    ),
    IMA(
        displayName = "腾讯 IMA",
        spaceLabel = "目标笔记本",
        refreshLabel = "刷新笔记本",
        unconfiguredHint = "尚未配置腾讯 IMA，请先前往「设置 → 生态互联 → 腾讯 IMA」填写 Client ID 与 API Key。",
    ),
    YINXIANG(
        displayName = "印象笔记",
        spaceLabel = "目标笔记本",
        refreshLabel = "刷新笔记本",
        unconfiguredHint = "尚未授权印象笔记，请先前往「设置 → 生态互联 → 印象笔记」粘贴 Skill 授权 Token。",
    ),
    IDEASHELL(
        displayName = "闪念贝壳",
        spaceLabel = "目标文件夹",
        refreshLabel = "刷新文件夹",
        unconfiguredHint = "尚未授权闪念贝壳，请先前往「设置 → 生态互联 → 闪念贝壳」完成授权连接。",
    ),
    SNAPNOTE(
        displayName = "闪念笔记（SnapNote）",
        spaceLabel = "目标标签",
        refreshLabel = "刷新标签",
        unconfiguredHint = "尚未配置闪念笔记，请先前往「设置 → 生态互联 → 闪念笔记（SnapNote）」填写地址与 Token。",
    ),
    ORCA(
        displayName = "虎鲸笔记",
        spaceLabel = "目标标签",
        refreshLabel = "刷新标签",
        unconfiguredHint = "尚未配置虎鲸笔记，请先前往「设置 → 生态互联 → 虎鲸笔记」完成连接配置。",
    ),
    WPS_NOTE(
        displayName = "WPS笔记",
        spaceLabel = "目标标签",
        refreshLabel = "刷新标签",
        unconfiguredHint = "尚未配置 WPS笔记，请先前往「设置 → 生态互联 → WPS笔记」填写云端 MCP API Key。",
    ),
    YIMU_NOTE(
        displayName = "一木笔记",
        spaceLabel = "目标标签/目录",
        refreshLabel = "刷新空间",
        unconfiguredHint = "尚未配置一木笔记，请先前往「设置 → 生态互联 → 一木笔记」填写云端 MCP 令牌。",
    ),
    HUADAI(
        displayName = "话袋",
        spaceLabel = "目标文件夹",
        refreshLabel = "刷新文件夹",
        unconfiguredHint = "尚未配置话袋，请先前往「设置 → 生态互联 → 话袋」填写 Open API Key。",
    ),
    ONENOTE(
        displayName = "OneNote",
        spaceLabel = "目标分区",
        refreshLabel = "刷新分区",
        unconfiguredHint = "尚未配置 OneNote，请先前往「设置 → 生态互联 → OneNote」填写 Microsoft Graph Access Token。",
    ),
    GOOGLE_KEEP(
        displayName = "Google Keep",
        spaceLabel = "目标范围",
        refreshLabel = "验证连接",
        unconfiguredHint = "尚未配置 Google Keep，请先前往「设置 → 生态互联 → Google Keep」填写 OAuth Access Token。",
    ),
    TENCENT_DOCS(
        displayName = "腾讯文档",
        spaceLabel = "目标目录（在线文档）",
        refreshLabel = "刷新目录",
        unconfiguredHint = "尚未配置腾讯文档，请先前往「设置 → 生态互联 → 腾讯文档」填写 OpenAPI 凭据。",
    ),
    KDOCS(
        displayName = "金山文档",
        spaceLabel = "目标目录（在线文档）",
        refreshLabel = "刷新目录",
        unconfiguredHint = "尚未配置金山文档，请先前往「设置 → 生态互联 → 金山文档」填写 Access Token。",
    ),
    YOUDAO(
        displayName = "有道云笔记",
        spaceLabel = "目标目录",
        refreshLabel = "刷新目录",
        unconfiguredHint = "尚未配置有道云笔记，请先前往「设置 → 生态互联 → 有道云笔记」填写 API Key。",
    ),
    MUSES(
        displayName = "缪斯记（Muses）",
        spaceLabel = "目标空间",
        refreshLabel = "刷新空间",
        unconfiguredHint = "尚未配置缪斯记，请先前往「设置 → 生态互联 → 缪斯记（Muses）」填写 API 地址。",
    ),
    WORKFLOWY(
        displayName = "Workflowy",
        spaceLabel = "目标节点",
        refreshLabel = "刷新节点",
        unconfiguredHint = "尚未配置 Workflowy，请先前往「设置 → 生态互联 → Workflowy」填写 API Key。",
    ),
    FLOWUS(
        displayName = "FlowUs",
        spaceLabel = "目标页面/空间",
        refreshLabel = "刷新页面",
        unconfiguredHint = "尚未配置 FlowUs，请先前往「设置 → 生态互联 → FlowUs（息流）」填写 MCP 密钥。",
    ),
    MEMOS(
        displayName = "Memos",
        spaceLabel = "目标标签范围",
        refreshLabel = "刷新标签",
        unconfiguredHint = "尚未配置 Memos，请先前往「设置 → 生态互联 → Memos（自托管轻笔记）」填写服务器地址与 Access Token。",
    ),
    EDGEEVER(
        displayName = "EdgeEver",
        spaceLabel = "目标笔记本",
        refreshLabel = "刷新笔记本",
        unconfiguredHint = "尚未配置 EdgeEver，请先前往「设置 → 生态互联 → EdgeEver（开源知识库）」配置 Remote MCP。",
    ),
    LINKO(
        displayName = "Linko",
        spaceLabel = "目标主题/标签",
        refreshLabel = "刷新主题/标签",
        unconfiguredHint = "尚未连接 Linko，请先前往「设置 → 生态互联 → Linko（知识卡片库）」完成浏览器一键授权登录。",
    ),
}

/**
 * 0.39.3：通用外部平台目标空间选择弹窗（用于卡片长按「发送到…」）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GenericEcosystemSendTargetDialog(
    platform: EcosystemSendPlatform,
    noteTitle: String,
    sending: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: (spaceId: String, spaceName: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val obCfg by com.davidzhu.wantnote.sync.ObsidianConfigStore.observe(context).collectAsStateWithLifecycle()
    val atCfg by com.davidzhu.wantnote.sync.AtomdConfigStore.observe(context).collectAsStateWithLifecycle()
    val syCfg by com.davidzhu.wantnote.sync.SiyuanConfigStore.observe(context).collectAsStateWithLifecycle()
    val imaCfg by com.davidzhu.wantnote.sync.ImaConfigStore.observe(context).collectAsStateWithLifecycle()
    val yxCfg by com.davidzhu.wantnote.sync.YinxiangConfigStore.observe(context).collectAsStateWithLifecycle()
    val isCfg by com.davidzhu.wantnote.sync.IdeashellConfigStore.observe(context).collectAsStateWithLifecycle()
    val snCfg by com.davidzhu.wantnote.sync.SnapNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val orcaCfg by com.davidzhu.wantnote.sync.OrcaConfigStore.observe(context).collectAsStateWithLifecycle()
    val wpsCfg by com.davidzhu.wantnote.sync.WpsNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val yimuCfg by com.davidzhu.wantnote.sync.YimuNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val hdCfg by com.davidzhu.wantnote.sync.HuadaiConfigStore.observe(context).collectAsStateWithLifecycle()
    val onCfg by com.davidzhu.wantnote.sync.OneNoteConfigStore.observe(context).collectAsStateWithLifecycle()
    val gkCfg by com.davidzhu.wantnote.sync.GoogleKeepConfigStore.observe(context).collectAsStateWithLifecycle()
    val tdCfg by com.davidzhu.wantnote.sync.TencentDocsConfigStore.observe(context).collectAsStateWithLifecycle()
    val kdCfg by com.davidzhu.wantnote.sync.KDocsConfigStore.observe(context).collectAsStateWithLifecycle()
    val ydCfg by com.davidzhu.wantnote.sync.YoudaoConfigStore.observe(context).collectAsStateWithLifecycle()
    val musesCfg by com.davidzhu.wantnote.sync.MusesConfigStore.observe(context).collectAsStateWithLifecycle()
    val wfCfg by com.davidzhu.wantnote.sync.WorkflowyConfigStore.observe(context).collectAsStateWithLifecycle()
    val fuCfg by com.davidzhu.wantnote.sync.FlowUsConfigStore.observe(context).collectAsStateWithLifecycle()
    val memosCfg by com.davidzhu.wantnote.sync.MemosConfigStore.observe(context).collectAsStateWithLifecycle()
    val eeCfg by com.davidzhu.wantnote.sync.EdgeEverConfigStore.observe(context).collectAsStateWithLifecycle()
    val linkoCfg by com.davidzhu.wantnote.sync.LinkoConfigStore.observe(context).collectAsStateWithLifecycle()

    val isConfigured = when (platform) {
        EcosystemSendPlatform.OBSIDIAN -> obCfg.isConfigured()
        EcosystemSendPlatform.ATOMD -> atCfg.isConfigured()
        EcosystemSendPlatform.SIYUAN -> syCfg.isConfigured()
        EcosystemSendPlatform.IMA -> imaCfg.isConfigured()
        EcosystemSendPlatform.YINXIANG -> yxCfg.isConfigured()
        EcosystemSendPlatform.IDEASHELL -> isCfg.isConfigured()
        EcosystemSendPlatform.SNAPNOTE -> snCfg.isConfigured()
        EcosystemSendPlatform.ORCA -> orcaCfg.isConfigured()
        EcosystemSendPlatform.WPS_NOTE -> wpsCfg.isConfigured()
        EcosystemSendPlatform.YIMU_NOTE -> yimuCfg.isConfigured()
        EcosystemSendPlatform.HUADAI -> hdCfg.isConfigured()
        EcosystemSendPlatform.ONENOTE -> onCfg.isConfigured()
        EcosystemSendPlatform.GOOGLE_KEEP -> gkCfg.isConfigured()
        EcosystemSendPlatform.TENCENT_DOCS -> tdCfg.isConfigured()
        EcosystemSendPlatform.KDOCS -> kdCfg.isConfigured()
        EcosystemSendPlatform.YOUDAO -> ydCfg.isConfigured()
        EcosystemSendPlatform.MUSES -> musesCfg.isConfigured()
        EcosystemSendPlatform.WORKFLOWY -> wfCfg.isConfigured()
        EcosystemSendPlatform.FLOWUS -> fuCfg.isConfigured()
        EcosystemSendPlatform.MEMOS -> memosCfg.isConfigured()
        EcosystemSendPlatform.EDGEEVER -> eeCfg.isConfigured()
        EcosystemSendPlatform.LINKO -> linkoCfg.isConfigured()
    }

    val options: List<Pair<String, String>> = when (platform) {
        EcosystemSendPlatform.OBSIDIAN -> {
            val base = obCfg.cachedFolders.map { it.relativePath to it.displayName }
            if (base.any { it.first == com.davidzhu.wantnote.sync.ObsidianSyncService.ROOT_FOLDER_SENTINEL }) base
            else listOf(com.davidzhu.wantnote.sync.ObsidianSyncService.ROOT_FOLDER_SENTINEL to "仓库根目录") + base
        }
        EcosystemSendPlatform.ATOMD -> {
            val base = atCfg.cachedFolders.map { it.relativePath to it.displayName }
            if (base.any { it.first == com.davidzhu.wantnote.sync.AtomdSyncService.ROOT_FOLDER_SENTINEL }) base
            else listOf(com.davidzhu.wantnote.sync.AtomdSyncService.ROOT_FOLDER_SENTINEL to "仓库根目录") + base
        }
        EcosystemSendPlatform.SIYUAN -> syCfg.cachedNotebooks.filterNot { it.closed }.map { it.id to it.name }
        EcosystemSendPlatform.IMA -> listOf(com.davidzhu.wantnote.sync.ImaSyncService.ALL_NOTES_SENTINEL to "默认笔记本") + imaCfg.cachedNotebooks.map { it.folderId to it.name }
        EcosystemSendPlatform.YINXIANG -> listOf(com.davidzhu.wantnote.sync.YinxiangSyncService.ALL_NOTEBOOKS_SENTINEL to "默认笔记本") + yxCfg.cachedNotebooks.map { it.guid to it.name }
        EcosystemSendPlatform.IDEASHELL -> listOf(com.davidzhu.wantnote.sync.IdeashellSyncService.UNFILED_SENTINEL to "未归档（默认）") + isCfg.cachedFolders.map { it.folderId to it.name }
        EcosystemSendPlatform.SNAPNOTE -> listOf(com.davidzhu.wantnote.sync.SnapNoteSyncService.ALL_NOTES_SENTINEL to "无指定标签（直接创建）") + snCfg.cachedTags.map { it.fullPath to it.fullPath }
        EcosystemSendPlatform.ORCA -> listOf(com.davidzhu.wantnote.sync.OrcaSyncService.ALL_NOTES_SENTINEL to "默认仓库（不限标签）") + orcaCfg.cachedTags.map { it.name to "#${it.name}" }
        EcosystemSendPlatform.WPS_NOTE -> com.davidzhu.wantnote.sync.WpsNoteSyncService.availableSpaceOptions(wpsCfg)
        EcosystemSendPlatform.YIMU_NOTE -> com.davidzhu.wantnote.sync.YimuNoteSyncService.availableSpaceOptions(yimuCfg)
        EcosystemSendPlatform.HUADAI -> com.davidzhu.wantnote.sync.HuadaiSyncService.availableSpaceOptions(hdCfg)
        EcosystemSendPlatform.ONENOTE -> com.davidzhu.wantnote.sync.OneNoteSyncService.availableSpaceOptions(onCfg)
        EcosystemSendPlatform.GOOGLE_KEEP -> com.davidzhu.wantnote.sync.GoogleKeepSyncService.availableSpaceOptions()
        EcosystemSendPlatform.TENCENT_DOCS -> com.davidzhu.wantnote.sync.TencentDocsSyncService.availableSpaceOptions(tdCfg)
        EcosystemSendPlatform.KDOCS -> com.davidzhu.wantnote.sync.KDocsSyncService.availableSpaceOptions(kdCfg)
        EcosystemSendPlatform.YOUDAO -> com.davidzhu.wantnote.sync.YoudaoSyncService.availableSpaceOptions(ydCfg)
        EcosystemSendPlatform.MUSES -> com.davidzhu.wantnote.sync.MusesSyncService.availableSpaceOptions(musesCfg)
        EcosystemSendPlatform.WORKFLOWY -> com.davidzhu.wantnote.sync.WorkflowySyncService.availableSpaceOptions(wfCfg)
        EcosystemSendPlatform.FLOWUS -> com.davidzhu.wantnote.sync.FlowUsSyncService.availableSpaceOptions(fuCfg)
        EcosystemSendPlatform.MEMOS -> com.davidzhu.wantnote.sync.MemosSyncService.availableSpaceOptions(memosCfg)
        EcosystemSendPlatform.EDGEEVER -> com.davidzhu.wantnote.sync.EdgeEverSyncService.availableSpaceOptions(eeCfg)
        EcosystemSendPlatform.LINKO -> com.davidzhu.wantnote.sync.LinkoSyncService.availableSpaceOptions(linkoCfg)
    }

    var refreshing by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedId by remember(platform, options) {
        mutableStateOf(options.firstOrNull()?.first.orEmpty())
    }

    fun refreshSpaces() {
        if (refreshing || !isConfigured) return
        refreshing = true
        errorMsg = null
        scope.launch {
            val err: String? = when (platform) {
                EcosystemSendPlatform.OBSIDIAN -> {
                    com.davidzhu.wantnote.sync.ObsidianSyncService.scanFolders(context, obCfg.vaultTreeUri).fold(
                        onSuccess = { list ->
                            com.davidzhu.wantnote.sync.ObsidianConfigStore.save(context, obCfg.copy(cachedFolders = list))
                            null
                        },
                        onFailure = { it.message ?: "扫描 Obsidian 目录失败" },
                    )
                }
                EcosystemSendPlatform.ATOMD -> {
                    com.davidzhu.wantnote.sync.AtomdSyncService.scanFolders(context, atCfg.vaultTreeUri).fold(
                        onSuccess = { list ->
                            com.davidzhu.wantnote.sync.AtomdConfigStore.save(context, atCfg.copy(cachedFolders = list))
                            null
                        },
                        onFailure = { it.message ?: "扫描 Atomd 目录失败" },
                    )
                }
                EcosystemSendPlatform.SIYUAN -> {
                    com.davidzhu.wantnote.sync.SiyuanSyncService.verifyAndFetchNotebooks(syCfg.host, syCfg.port, syCfg.apiToken).fold(
                        onSuccess = { list ->
                            com.davidzhu.wantnote.sync.SiyuanConfigStore.save(context, syCfg.copy(cachedNotebooks = list))
                            null
                        },
                        onFailure = { it.message ?: "拉取思源笔记本失败" },
                    )
                }
                EcosystemSendPlatform.IMA -> {
                    com.davidzhu.wantnote.sync.ImaSyncService.verifyAndFetchNotebooks(imaCfg.clientId, imaCfg.apiKey).fold(
                        onSuccess = { list ->
                            com.davidzhu.wantnote.sync.ImaConfigStore.save(context, imaCfg.copy(cachedNotebooks = list))
                            null
                        },
                        onFailure = { it.message ?: "拉取 IMA 笔记本失败" },
                    )
                }
                EcosystemSendPlatform.YINXIANG -> {
                    com.davidzhu.wantnote.sync.YinxiangSyncService.verifyAndFetchNotebooks(context, yxCfg.authToken).fold(
                        onSuccess = { list ->
                            com.davidzhu.wantnote.sync.YinxiangConfigStore.save(context, yxCfg.copy(cachedNotebooks = list))
                            null
                        },
                        onFailure = { it.message ?: "拉取印象笔记笔记本失败" },
                    )
                }
                EcosystemSendPlatform.IDEASHELL -> {
                    com.davidzhu.wantnote.sync.IdeashellSyncService.verifyAndFetchFolders(context).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取闪念贝壳文件夹失败" },
                    )
                }
                EcosystemSendPlatform.SNAPNOTE -> {
                    com.davidzhu.wantnote.sync.SnapNoteSyncService.verifyAndFetchTags(context, snCfg.host, snCfg.port, snCfg.apiToken).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取闪念笔记标签失败" },
                    )
                }
                EcosystemSendPlatform.ORCA -> {
                    com.davidzhu.wantnote.sync.OrcaSyncService.verifyAndFetchTags(context, orcaCfg.host, orcaCfg.port, orcaCfg.repoId, orcaCfg.apiToken).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取虎鲸笔记标签失败" },
                    )
                }
                EcosystemSendPlatform.WPS_NOTE -> {
                    com.davidzhu.wantnote.sync.WpsNoteSyncService.verifyAndFetchTags(context, wpsCfg.resolvedEndpoint(), wpsCfg.apiKey).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 WPS笔记标签失败" },
                    )
                }
                EcosystemSendPlatform.YIMU_NOTE -> {
                    com.davidzhu.wantnote.sync.YimuNoteSyncService.verifyAndFetchSpaces(context, yimuCfg.resolvedEndpoint(), yimuCfg.apiToken).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取一木笔记标签/目录失败" },
                    )
                }
                EcosystemSendPlatform.HUADAI -> {
                    com.davidzhu.wantnote.sync.HuadaiSyncService.verifyAndFetchFolders(context, hdCfg.apiKey, hdCfg.resolvedOrigin()).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取话袋文件夹失败" },
                    )
                }
                EcosystemSendPlatform.ONENOTE -> {
                    com.davidzhu.wantnote.sync.OneNoteSyncService.verifyAndFetchSections(context, onCfg.accessToken, onCfg.resolvedOrigin()).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 OneNote 分区失败" },
                    )
                }
                EcosystemSendPlatform.GOOGLE_KEEP -> {
                    com.davidzhu.wantnote.sync.GoogleKeepSyncService.verifyConnection(context, gkCfg.accessToken, gkCfg.resolvedOrigin()).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "验证 Google Keep 连接失败" },
                    )
                }
                EcosystemSendPlatform.TENCENT_DOCS -> {
                    com.davidzhu.wantnote.sync.TencentDocsSyncService.verifyAndFetchFolders(context, tdCfg.resolvedEndpoint(), tdCfg.apiToken).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取腾讯文档目录失败" },
                    )
                }
                EcosystemSendPlatform.KDOCS -> {
                    com.davidzhu.wantnote.sync.KDocsSyncService.verifyAndFetchFolders(context, kdCfg.accessToken, kdCfg.resolvedOrigin()).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取金山文档目录失败" },
                    )
                }
                EcosystemSendPlatform.YOUDAO -> {
                    com.davidzhu.wantnote.sync.YoudaoSyncService.verifyAndFetchDirs(context, ydCfg.resolvedUrl(), ydCfg.apiKey).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取有道云笔记目录失败" },
                    )
                }
                EcosystemSendPlatform.MUSES -> {
                    com.davidzhu.wantnote.sync.MusesConfigStore.load(context)
                    null
                }
                EcosystemSendPlatform.WORKFLOWY -> {
                    com.davidzhu.wantnote.sync.WorkflowySyncService.verifyAndFetchTargets(context, wfCfg.apiKey).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 Workflowy 节点失败" },
                    )
                }
                EcosystemSendPlatform.FLOWUS -> {
                    com.davidzhu.wantnote.sync.FlowUsSyncService.verifyAndFetchSpaces(context, fuCfg.apiToken, fuCfg.resolvedEndpoint()).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 FlowUs 授权页面失败" },
                    )
                }
                EcosystemSendPlatform.MEMOS -> {
                    com.davidzhu.wantnote.sync.MemosSyncService.verifyAndFetchSpaces(
                        context = context,
                        rawServerUrl = memosCfg.serverUrl,
                        rawToken = memosCfg.accessToken,
                        defaultVisibility = memosCfg.defaultVisibility,
                    ).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 Memos 标签失败" },
                    )
                }
                EcosystemSendPlatform.EDGEEVER -> {
                    com.davidzhu.wantnote.sync.EdgeEverSyncService.verifyAndFetchSpaces(
                        context = context,
                        rawEndpoint = eeCfg.mcpEndpoint,
                        rawToken = eeCfg.apiToken,
                    ).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 EdgeEver 笔记本失败" },
                    )
                }
                EcosystemSendPlatform.LINKO -> {
                    com.davidzhu.wantnote.sync.LinkoSyncService.verifyAndFetchSpaces(
                        context = context,
                        rawEndpoint = linkoCfg.mcpEndpoint,
                        rawToken = linkoCfg.accessToken,
                    ).fold(
                        onSuccess = { null },
                        onFailure = { it.message ?: "拉取 Linko 主题/标签失败" },
                    )
                }
            }
            refreshing = false
            if (err != null) errorMsg = err
        }
    }

    LaunchedEffect(platform, isConfigured, options.size) {
        if (isConfigured && platform == EcosystemSendPlatform.SIYUAN && options.isEmpty()) {
            refreshSpaces()
        } else if (isConfigured && platform == EcosystemSendPlatform.WORKFLOWY && wfCfg.cachedTargets.isEmpty()) {
            refreshSpaces()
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
                    Text(
                        "发送到 ${platform.displayName}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "笔记：「$noteTitle」",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantButton(
                    onClick = { refreshSpaces() },
                    enabled = !refreshing && !sending && isConfigured,
                ) {
                    Text(if (refreshing) "刷新中…" else platform.refreshLabel)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!isConfigured) {
                    Text(
                        text = platform.unconfiguredHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (options.isEmpty()) {
                    Text(
                        text = "尚未拉取到可用的${platform.spaceLabel}，请点击右上角「${platform.refreshLabel}」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("选择${platform.spaceLabel}", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        options.forEach { (id, label) ->
                            WantFilterChip(
                                selected = selectedId == id,
                                onClick = { if (!sending) selectedId = id },
                                label = { Text(label) },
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
                        val picked = options.firstOrNull { it.first == selectedId } ?: options.firstOrNull()
                        if (picked != null) {
                            onConfirmSend(picked.first, picked.second)
                        }
                    },
                    enabled = !sending && isConfigured && options.isNotEmpty() && selectedId.isNotBlank(),
                ) {
                    Text(if (sending) "发送中…" else "确认发送")
                }
            }
        }
    }
}
