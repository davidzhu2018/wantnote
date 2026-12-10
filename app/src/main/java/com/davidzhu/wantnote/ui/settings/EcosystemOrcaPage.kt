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
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.OrcaConfigStore
import com.davidzhu.wantnote.sync.OrcaSyncService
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
 * 0.40.2：生态互联 → 虎鲸笔记（Orca Note）MCP 双向同步配置页面。
 */
@Composable
internal fun OrcaSyncSubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val cfg by OrcaConfigStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var hostInput by remember(cfg.host) { mutableStateOf(cfg.host.ifBlank { "127.0.0.1" }) }
    var portInput by remember(cfg.port) { mutableStateOf(cfg.port.ifBlank { "18672" }) }
    var repoIdInput by remember(cfg.repoId) { mutableStateOf(cfg.repoId) }
    var tokenInput by remember(cfg.apiToken) { mutableStateOf(cfg.apiToken) }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }

    var manualSpaceId by remember(cfg.cachedTags) { mutableStateOf(OrcaSyncService.ALL_NOTES_SENTINEL) }
    var manualSpaceName by remember(cfg.cachedTags) { mutableStateOf("全部页面（不限标签）") }
    var manualBoxName by remember { mutableStateOf("虎鲸笔记") }

    var showRuleEditor by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<ExternalSyncRule?>(null) }

    val spaceOptions = remember(cfg.cachedTags) {
        listOf(OrcaSyncService.ALL_NOTES_SENTINEL to "全部页面（不限标签）") +
            cfg.cachedTags.map { it.name to "#${it.name}" }
    }
    val boxNames = remember(boxes) {
        val names = boxes.map { it.name }.filter { it.isNotBlank() }
        if (names.isEmpty()) listOf("默认卡片盒") else names
    }
    val boxOptions = remember(boxNames) { boxNames.map { it to it } }

    fun testAndFetchTags() {
        if (busy) return
        busy = true
        progress = 0.25f
        progressText = "正在连接虎鲸笔记 MCP 服务并拉取标签…"
        scope.launch {
            val res = OrcaSyncService.verifyAndFetchTags(
                context = context,
                host = hostInput,
                port = portInput,
                repoId = repoIdInput,
                apiToken = tokenInput,
            )
            busy = false
            res.fold(
                onSuccess = { tags ->
                    snackbar.showSnackbar("连接成功，已拉取 ${tags.size} 个标签")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("连接失败: ${err.message ?: "请检查地址、repoId 与 Token"}")
                },
            )
        }
    }

    fun runManualPull() {
        if (busy) return
        busy = true
        progress = 0.05f
        progressText = "正在从虎鲸笔记拉取…"
        scope.launch {
            val res = OrcaSyncService.manualPullFromTag(
                context = context,
                repository = repository,
                tagPath = manualSpaceId,
                targetBoxName = manualBoxName.trim().ifBlank { "虎鲸笔记" },
            ) { p, msg ->
                progress = p
                progressText = msg
            }
            busy = false
            res.fold(
                onSuccess = { rep ->
                    snackbar.showSnackbar("拉取完成：新增 ${rep.pulledNew}，更新 ${rep.pulledUpdated}，跳过 ${rep.skipped}")
                },
                onFailure = { err ->
                    snackbar.showSnackbar("拉取失败: ${err.message ?: "未知错误"}")
                },
            )
        }
    }

    fun executeRule(rule: ExternalSyncRule) {
        if (busy) return
        busy = true
        progress = 0.05f
        progressText = "正在执行规则「${rule.name}」…"
        scope.launch {
            val res = OrcaSyncService.runRule(context, repository, rule) { p, msg ->
                progress = p
                progressText = msg
            }
            busy = false
            res.fold(
                onSuccess = { rep ->
                    snackbar.showSnackbar(
                        "同步完成：拉取 +${rep.pulledNew}/↻${rep.pulledUpdated} · 推送 +${rep.pushedNew}/↻${rep.pushedUpdated} · 跳过 ${rep.skipped}",
                    )
                },
                onFailure = { err ->
                    snackbar.showSnackbar("规则执行失败: ${err.message ?: "未知错误"}")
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
                text = "虎鲸笔记（Orca Note）MCP 连接配置",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "请在虎鲸笔记桌面端开启 MCP Streamable HTTP 服务并获取 Bearer Token 与仓库 ID（repoId）。手机端连接电脑时请填写电脑局域网 IP。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WantTextField(
                value = hostInput,
                onValueChange = { hostInput = it },
                label = "电脑端 IP 或 MCP 地址（可将 localhost 替换为局域网 IP）",
                placeholder = "例如 192.168.1.20 或 192.168.1.20:18672 或 http://192.168.1.20:18672/mcp",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = portInput,
                onValueChange = { portInput = it },
                label = "端口号（可选，默认 18672；若上方地址已带端口可留空）",
                placeholder = "18672",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = repoIdInput,
                onValueChange = { repoIdInput = it },
                label = "仓库 ID（repoId）",
                placeholder = "例如 my-repo",
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            WantTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = "MCP Bearer Token（可带或不带 Bearer 前缀）",
                placeholder = "粘贴 Authorization 中的 Token",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "实际请求地址：${OrcaSyncService.buildMcpUrl(hostInput, portInput)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WantButton(
                    onClick = { testAndFetchTags() },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (busy) "处理中…" else "保存并拉取标签")
                }
                if (cfg.isConfigured()) {
                    WantTextButton(
                        onClick = {
                            OrcaConfigStore.clear(context)
                            hostInput = "127.0.0.1"
                            portInput = "18672"
                            repoIdInput = ""
                            tokenInput = ""
                            scope.launch { snackbar.showSnackbar("已清除虎鲸笔记配置") }
                        },
                        enabled = !busy,
                    ) {
                        Text("断开")
                    }
                }
            }
            if (cfg.isConfigured()) {
                val syncTime = if (cfg.lastSyncAt > 0L) " · 上次同步 ${Dates.formatTime(cfg.lastSyncAt)}" else ""
                Text(
                    text = "已连接 ${cfg.host}:${cfg.port}（${cfg.repoId}）· 标签 ${cfg.cachedTags.size} 个 · 规则 ${cfg.rules.size} 条$syncTime",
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
                    text = progressText.ifBlank { "正在同步虎鲸笔记…" },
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
                    text = "手动单向拉取",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                EcosystemOptionDropdown(
                    label = "虎鲸笔记范围（标签）",
                    options = spaceOptions,
                    selectedKey = manualSpaceId,
                    onSelect = { id, label ->
                        manualSpaceId = id
                        manualSpaceName = label
                    },
                )
                EcosystemOptionDropdown(
                    label = "写入想记卡片盒",
                    options = boxOptions,
                    selectedKey = manualBoxName,
                    onSelect = { id, _ -> manualBoxName = id },
                )
                WantTextField(
                    value = manualBoxName,
                    onValueChange = { manualBoxName = it },
                    placeholder = "输入或自定义新卡片盒名称（不存在将自动创建）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantButton(
                    onClick = { runManualPull() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("立即拉取到「${manualBoxName.trim().ifBlank { "虎鲸笔记" }}」")
                }
            }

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
                    text = "双向同步规则",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "支持将虎鲸笔记的全部页面或指定标签与想记卡片盒绑定，按需配置双向、仅拉取或仅推送规则。",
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
                    Text("+ 新建同步规则")
                }

                if (cfg.rules.isEmpty()) {
                    Text(
                        text = "尚未创建同步规则，点击上方按钮添加。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    cfg.rules.forEach { rule ->
                        ExternalSyncRuleCard(
                            rule = rule,
                            remotePlatformLabel = "虎鲸笔记",
                            busy = busy,
                            onToggle = { enabled ->
                                val updated = cfg.rules.map { if (it.id == rule.id) it.copy(enabled = enabled) else it }
                                OrcaConfigStore.save(context, cfg.copy(rules = updated))
                            },
                            onRunNow = { executeRule(rule) },
                            onEdit = {
                                editingRule = rule
                                showRuleEditor = true
                            },
                            onDelete = {
                                val updated = cfg.rules.filterNot { it.id == rule.id }
                                OrcaConfigStore.save(context, cfg.copy(rules = updated))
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
            platformLabel = "虎鲸笔记（Orca Note）",
            remoteSpaces = spaceOptions,
            localBoxes = boxNames,
            initial = editingRule,
            onDismiss = { showRuleEditor = false },
            onSave = { savedRule ->
                val exists = cfg.rules.any { it.id == savedRule.id }
                val updated = if (exists) {
                    cfg.rules.map { if (it.id == savedRule.id) savedRule else it }
                } else {
                    cfg.rules + savedRule
                }
                OrcaConfigStore.save(context, cfg.copy(rules = updated))
                showRuleEditor = false
                scope.launch { snackbar.showSnackbar(if (exists) "已更新同步规则" else "已创建同步规则") }
            },
        )
    }
}
