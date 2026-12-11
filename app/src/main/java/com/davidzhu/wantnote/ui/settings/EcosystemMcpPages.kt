package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.R
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.sync.EcosystemPlatformOrderStore
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.ExternalReadingAutoSyncWorker
import com.davidzhu.wantnote.sync.ExternalReadingSyncService
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import androidx.compose.runtime.mutableIntStateOf
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantListItem
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class EcosystemPage(val title: String) {
    MENU("生态互联"),
    DINOX("Dinox"),
    FLOMO("Flomo"),
    SEEDS("Seeds"),
    CATNOTE("CatNote"),
    READWISE("Readwise"),
    WEREAD("微信读书"),
    INBOX("inBox 笔记"),
    WRITEATHON("写拉松 Writeathon"),
    YUQUE("语雀"),
    GET_NOTE("得到大脑（Get 笔记）"),
    XINZHI("新枝"),
    NOTION("Notion"),
    OBSIDIAN("Obsidian"),
    ATOMD("Atomd"),
    SIYUAN("思源笔记"),
    IMA("腾讯 IMA"),
    YINXIANG("印象笔记"),
    IDEASHELL("闪念贝壳"),
    SNAPNOTE("闪念笔记（SnapNote）"),
    ORCA("虎鲸笔记"),
    WPS_NOTE("WPS笔记"),
    YIMU_NOTE("一木笔记"),
    HUADAI("话袋"),
    ONENOTE("OneNote"),
    GOOGLE_KEEP("Google Keep"),
    TENCENT_DOCS("腾讯文档"),
    KDOCS("金山文档"),
    FLOWUS("FlowUs"),
    MEMOS("Memos"),
    EDGEEVER("EdgeEver"),
    LINKO("Linko"),
    YOUDAO("有道云笔记"),
    MUSES("缪斯记（Muses）"),
    WORKFLOWY("Workflowy"),
    BRIDGE("桥接互联"),
    HISTORY("同步任务与历史记录"),
}

private val AUTO_SYNC_INTERVALS = listOf(
    0 to "仅手动",
    15 to "每15分钟",
    30 to "每30分钟",
    60 to "每1小时",
    360 to "每6小时",
    1440 to "每天",
)

/**
 * 0.19.0：生态互联两级子菜单：
 * - Dinox（原样保留）
 * - Flomo（去掉 MCP，仅保留 API URL 配置，配合主页卡片「发送到 Flomo」）
 * - Readwise（单向同步，按类别映射到不同卡片盒，支持全量/增量与自动/手动同步）
 * - 微信读书（单向同步，API Key + 目标卡片盒，支持全量/增量与自动/手动同步）
 */
/**
 * 0.40.2：「生态互联」提升为独立一级设置页，与「导入导出」同级。
 */
@Composable
fun EcosystemSettingsScreen(onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    SettingsSubScaffold(title = "生态互联", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            EcosystemHubTab(snackbar = snackbar)
        }
    }
}

@Composable
fun EcosystemHubTab(snackbar: SnackbarHostState) {
    val settingsRepo = LocalSettings.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    var page by remember { mutableStateOf(EcosystemPage.MENU) }

    BackHandler(enabled = page != EcosystemPage.MENU) {
        page = EcosystemPage.MENU
    }

    when (page) {
        EcosystemPage.MENU -> {
            val titleStyle = MiuixTheme.textStyles.body1
            val descSizeSp = (titleStyle.fontSize.value - 2f).coerceAtLeast(11f).sp
            val ecoCtx = LocalContext.current
            val waCfg by com.davidzhu.wantnote.sync.WriteathonConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val yqCfg by com.davidzhu.wantnote.sync.YuqueConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val gnCfg by com.davidzhu.wantnote.sync.GetNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val xzCfg by com.davidzhu.wantnote.sync.XinzhiConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val obCfg by com.davidzhu.wantnote.sync.ObsidianConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val atCfg by com.davidzhu.wantnote.sync.AtomdConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val syCfg by com.davidzhu.wantnote.sync.SiyuanConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val imaCfg by com.davidzhu.wantnote.sync.ImaConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val yxCfg by com.davidzhu.wantnote.sync.YinxiangConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val isCfg by com.davidzhu.wantnote.sync.IdeashellConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val snCfg by com.davidzhu.wantnote.sync.SnapNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val wpsCfg by com.davidzhu.wantnote.sync.WpsNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val yimuCfg by com.davidzhu.wantnote.sync.YimuNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val hdCfg by com.davidzhu.wantnote.sync.HuadaiConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val onCfg by com.davidzhu.wantnote.sync.OneNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val gkCfg by com.davidzhu.wantnote.sync.GoogleKeepConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val tdCfg by com.davidzhu.wantnote.sync.TencentDocsConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val kdCfg by com.davidzhu.wantnote.sync.KDocsConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val fuCfg by com.davidzhu.wantnote.sync.FlowUsConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val memosCfg by com.davidzhu.wantnote.sync.MemosConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val eeCfg by com.davidzhu.wantnote.sync.EdgeEverConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val linkoCfg by com.davidzhu.wantnote.sync.LinkoConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val ydCfg by com.davidzhu.wantnote.sync.YoudaoConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val wfCfg by com.davidzhu.wantnote.sync.WorkflowyConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val musesCfg by com.davidzhu.wantnote.sync.MusesConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val ntCfg by com.davidzhu.wantnote.sync.NotionConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val inboxCfg by com.davidzhu.wantnote.sync.InboxConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val seedsUrl by com.davidzhu.wantnote.sync.SeedsConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val catNoteUrl by com.davidzhu.wantnote.sync.CatNoteConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val bridgeCfg by com.davidzhu.wantnote.sync.BridgeConfigStore.observe(ecoCtx).collectAsStateWithLifecycle()
            val taskRecords by com.davidzhu.wantnote.sync.EcosystemTaskManager.observe(ecoCtx).collectAsStateWithLifecycle()
            val runningTaskCount = taskRecords.count { it.status == com.davidzhu.wantnote.sync.EcosystemTaskStatus.RUNNING }
            val failedTaskCount = taskRecords.count { it.status == com.davidzhu.wantnote.sync.EcosystemTaskStatus.FAILED }

            val dinoxConfigured = settings.dinoxTokenSealed.isNotBlank() ||
                settings.dinoxBoxesFetchedAt > 0L ||
                settings.dinoxLastSyncAt > 0L

            val defaultBidirectionalItems = listOf(
                EcosystemPlatformRowItem(
                    page = EcosystemPage.DINOX,
                    title = "Dinox",
                    subtitle = "卡片盒同步规则、全量/增量同步、定时同步与跨平台桥接",
                    logoRes = R.drawable.eco_logo_dinox,
                    configured = dinoxConfigured,
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.WRITEATHON,
                    title = "写拉松 Writeathon",
                    subtitle = if (waCfg.isConfigured()) {
                        "已绑定 ${waCfg.username.ifBlank { waCfg.userId }}（${waCfg.spaceTitle}）· 支持双向同步、卡片发送与跨平台桥接"
                    } else {
                        "配置写拉松集成 Token，支持卡片发送、写拉松 ↔ 想记双向同步与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_writeathon,
                    configured = waCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.YUQUE,
                    title = "语雀",
                    subtitle = if (yqCfg.isConfigured()) {
                        "已绑定 ${yqCfg.username} · 知识库 ${yqCfg.cachedRepos.size} 个 · 同步规则 ${yqCfg.rules.size} 条"
                    } else {
                        "配置语雀 Token，支持知识库单向拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_yuque,
                    configured = yqCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.GET_NOTE,
                    title = "得到大脑（Get 笔记）",
                    subtitle = if (gnCfg.isConfigured()) {
                        "已配置 OpenAPI · 知识库 ${gnCfg.cachedTopics.size} 个 · 同步规则 ${gnCfg.rules.size} 条"
                    } else {
                        "配置得到大脑 API Key 与 Client ID，支持知识库单向拉取与双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_get_note,
                    configured = gnCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.XINZHI,
                    title = "新枝",
                    subtitle = if (xzCfg.isConfigured()) {
                        "已连上 ${xzCfg.username.ifBlank { "新枝账号" }} · 专辑 ${xzCfg.cachedContainers.size} 个 · 同步规则 ${xzCfg.rules.size} 条"
                    } else {
                        "粘贴 CLI AccessToken，支持新枝双向同步与自定义同步规则"
                    },
                    logoRes = R.drawable.eco_logo_xinzhi,
                    configured = xzCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.OBSIDIAN,
                    title = "Obsidian",
                    subtitle = if (obCfg.isConfigured()) {
                        "已关联「${obCfg.vaultDisplayName.ifBlank { "本地仓库" }}」· 同步规则 ${obCfg.rules.size} 条"
                    } else {
                        "选择手机本地 Obsidian 仓库目录，支持自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_obsidian,
                    configured = obCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.ATOMD,
                    title = "Atomd",
                    subtitle = if (atCfg.isConfigured()) {
                        "已关联「${atCfg.vaultDisplayName.ifBlank { "本地仓库" }}」· 同步规则 ${atCfg.rules.size} 条"
                    } else {
                        "选择手机本地 Atomd 仓库目录，支持自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_atomd,
                    configured = atCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.SIYUAN,
                    title = "思源笔记",
                    subtitle = if (syCfg.isConfigured()) {
                        "已连接 ${syCfg.host}:${syCfg.port} · 笔记本 ${syCfg.cachedNotebooks.size} 个 · 同步规则 ${syCfg.rules.size} 条"
                    } else {
                        "配置网络地址、端口（6806）与 API token，支持双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_siyuan,
                    configured = syCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.IMA,
                    title = "腾讯 IMA",
                    subtitle = if (imaCfg.isConfigured()) {
                        "已连接 OpenAPI · 笔记本 ${imaCfg.cachedNotebooks.size} 个 · 同步规则 ${imaCfg.rules.size} 条"
                    } else {
                        "配置 IMA Client ID 与 API Key，支持笔记本拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_ima,
                    configured = imaCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.YINXIANG,
                    title = "印象笔记",
                    subtitle = if (yxCfg.isConfigured()) {
                        "已授权连接 · 笔记本 ${yxCfg.cachedNotebooks.size} 个 · 同步规则 ${yxCfg.rules.size} 条"
                    } else {
                        "配置印象笔记 Skill 授权 Token，支持笔记本拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_yinxiang,
                    configured = yxCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.IDEASHELL,
                    title = "闪念贝壳",
                    subtitle = if (isCfg.isConfigured()) {
                        "已授权（${isCfg.region.label}）· 文件夹 ${isCfg.cachedFolders.size} 个 · 同步规则 ${isCfg.rules.size} 条"
                    } else {
                        "通过官方 MCP + OAuth 连接闪念贝壳，支持文件夹拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_ideashell,
                    configured = isCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.SNAPNOTE,
                    title = "闪念笔记（SnapNote）",
                    subtitle = if (snCfg.isConfigured()) {
                        "已连接 ${com.davidzhu.wantnote.sync.SnapNoteSyncService.displayEndpoint(snCfg)} · 标签 ${snCfg.cachedTags.size} 个 · 同步规则 ${snCfg.rules.size} 条"
                    } else {
                        "通过本地/局域网 HTTP Data Source 接口连接闪念笔记，支持标签拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_snapnote,
                    configured = snCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.WPS_NOTE,
                    title = "WPS笔记",
                    subtitle = if (wpsCfg.isConfigured()) {
                        "已连接云端 MCP · 标签 ${wpsCfg.cachedTags.size} 个 · 同步规则 ${wpsCfg.rules.size} 条"
                    } else {
                        "通过云端 MCP 连接 WPS笔记，支持标签拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_wps_note,
                    configured = wpsCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.YOUDAO,
                    title = "有道云笔记",
                    subtitle = if (ydCfg.isConfigured()) {
                        "已连接云端 MCP · 目录 ${ydCfg.cachedDirs.size} 个 · 同步规则 ${ydCfg.rules.size} 条"
                    } else {
                        "配置有道云笔记 API Key，支持目录拉取与自定义双向同步规则"
                    },
                    logoRes = R.drawable.eco_logo_youdao,
                    configured = ydCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.YIMU_NOTE,
                    title = "一木笔记",
                    subtitle = if (yimuCfg.isConfigured()) {
                        "已连接云端 MCP · 标签/目录 ${yimuCfg.cachedSpaces.size} 个 · 同步规则 ${yimuCfg.rules.size} 条"
                    } else {
                        "通过云端 MCP 连接一木笔记，支持拉取、推送、双向同步规则与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_yimu_note,
                    configured = yimuCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.HUADAI,
                    title = "话袋",
                    subtitle = if (hdCfg.isConfigured()) {
                        "已连接 Open API · 文件夹 ${hdCfg.cachedFolders.size} 个 · 同步规则 ${hdCfg.rules.size} 条"
                    } else {
                        "配置话袋 API Key，支持按文件夹拉取、推送、双向同步规则与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_huadai,
                    configured = hdCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.TENCENT_DOCS,
                    title = "腾讯文档（在线文档）",
                    subtitle = if (tdCfg.isConfigured()) {
                        "已连接云端 MCP（仅在线文档）· 目录 ${tdCfg.cachedFolders.size} 个 · 同步规则 ${tdCfg.rules.size} 条"
                    } else {
                        "仅对接腾讯文档在线文档（MCP），支持格式转换、双向同步规则与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_tencent_docs,
                    configured = tdCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.KDOCS,
                    title = "金山文档（在线文档）",
                    subtitle = if (kdCfg.isConfigured()) {
                        "已连接云端 MCP（仅在线文档）· 目录 ${kdCfg.cachedFolders.size} 个 · 同步规则 ${kdCfg.rules.size} 条"
                    } else {
                        "通过官方云端 MCP 连接金山文档在线文档，支持格式转换、双向同步规则与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_kdocs,
                    configured = kdCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.FLOWUS,
                    title = "FlowUs（息流）",
                    subtitle = if (fuCfg.isConfigured()) {
                        "已连接官方 MCP · 授权页面 ${fuCfg.cachedSpaces.size} 个 · 同步规则 ${fuCfg.rules.size} 条"
                    } else {
                        "通过官方 MCP + 密钥连接 FlowUs，支持单向拉取、双向同步规则与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_flowus,
                    configured = fuCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.MEMOS,
                    title = "Memos（自托管轻笔记）",
                    subtitle = if (memosCfg.isConfigured()) {
                        "已连接 ${memosCfg.resolvedBaseUrl().removePrefix("https://").removePrefix("http://")} · 标签 ${memosCfg.cachedTags.size} 个 · 同步规则 ${memosCfg.rules.size} 条"
                    } else {
                        "通过服务器地址 + Access Token 连接开源 Memos，支持双向同步规则、单笔记发送与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_memos,
                    configured = memosCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.EDGEEVER,
                    title = "EdgeEver（开源知识库）",
                    subtitle = if (eeCfg.isConfigured()) {
                        "已连接 Remote MCP · 笔记本 ${eeCfg.cachedNotebooks.size} 个 · 同步规则 ${eeCfg.rules.size} 条"
                    } else {
                        "通过 Remote MCP（支持直接粘贴 mcpServers JSON）连接 EdgeEver，支持双向同步规则、单笔记发送与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_edgeever,
                    configured = eeCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.LINKO,
                    title = "Linko（知识卡片库）",
                    subtitle = if (linkoCfg.isConfigured()) {
                        "已连接 Remote MCP · 主题/标签 ${linkoCfg.cachedSpaces.size} 个 · 同步规则 ${linkoCfg.rules.size} 条"
                    } else {
                        "通过官方 Remote MCP（OAuth 2.1 一键登录）连接 Linko，支持双向同步规则、单笔记发送与跨平台桥接"
                    },
                    logoRes = R.drawable.eco_logo_linko,
                    configured = linkoCfg.isConfigured(),
                ),
            )

            val defaultOneWayItems = listOf(
                EcosystemPlatformRowItem(
                    page = EcosystemPage.NOTION,
                    title = "Notion",
                    subtitle = if (ntCfg.isConfigured()) {
                        "已绑定「${ntCfg.rootPageTitle.ifBlank { "想记总页面" }}」· 卡片盒数据库 ${ntCfg.boxDatabaseIds.size} 个"
                    } else {
                        "单向同步至 Notion 总页面，按卡片盒自动创建子页面与笔记数据库"
                    },
                    logoRes = R.drawable.eco_logo_notion,
                    configured = ntCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.FLOMO,
                    title = "Flomo",
                    subtitle = if (settings.flomoWebhookUrl.isNotBlank()) {
                        "已配置 Flomo API URL，可在主页长按或批量发送到 Flomo"
                    } else {
                        "配置 Flomo API URL，支持将笔记单向发送到 Flomo"
                    },
                    logoRes = R.drawable.eco_logo_flomo,
                    configured = settings.flomoWebhookUrl.isNotBlank(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.SEEDS,
                    title = "Seeds",
                    subtitle = if (seedsUrl.isNotBlank()) {
                        "已配置 Seeds API URL，支持单向推送、卡片长按发送与跨平台桥接"
                    } else {
                        "配置 Seeds API URL（与 Flomo 相同接口协议），支持单向推送与桥接"
                    },
                    logoRes = R.drawable.eco_logo_seeds,
                    configured = seedsUrl.isNotBlank(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.CATNOTE,
                    title = "CatNote",
                    subtitle = if (catNoteUrl.isNotBlank()) {
                        "已配置 CatNote API URL，支持单向推送、卡片长按发送与跨平台桥接"
                    } else {
                        "配置 CatNote API URL（与 Flomo 相同接口协议），支持单向推送与桥接"
                    },
                    logoRes = R.drawable.eco_logo_catnote,
                    configured = catNoteUrl.isNotBlank(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.READWISE,
                    title = "Readwise",
                    subtitle = if (settings.readwiseToken.isNotBlank()) {
                        "已配置 Token · 支持按类别单向拉取到不同卡片盒"
                    } else {
                        "单向同步 Readwise 高亮与摘录，支持按类别归入不同卡片盒"
                    },
                    logoRes = R.drawable.eco_logo_readwise,
                    configured = settings.readwiseToken.isNotBlank(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.WEREAD,
                    title = "微信读书",
                    subtitle = if (settings.wereadApiKey.isNotBlank()) {
                        "已配置 API Key · 支持单向同步划线与高亮到指定卡片盒"
                    } else {
                        "输入微信读书 API Key，单向同步划线与高亮到指定卡片盒"
                    },
                    logoRes = R.drawable.eco_logo_weread,
                    configured = settings.wereadApiKey.isNotBlank(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.INBOX,
                    title = "inBox 笔记",
                    subtitle = if (inboxCfg.isConfigured()) {
                        "已配置 API · 支持在主页卡片长按一键发送到 inBox 笔记"
                    } else {
                        "配置 inBox 笔记专属 API 地址，支持卡片一键发送到 inBox"
                    },
                    logoRes = R.drawable.eco_logo_inbox,
                    configured = inboxCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.MUSES,
                    title = "缪斯记（Muses）",
                    subtitle = if (musesCfg.isConfigured()) {
                        "已配置 API · 默认空间「${musesCfg.defaultSpace.ifBlank { "不指定" }}」· 规则 ${musesCfg.rules.size} 条"
                    } else {
                        "配置 Muses API 地址，支持将想记笔记单向推送到指定空间"
                    },
                    logoRes = R.drawable.eco_logo_muses,
                    configured = musesCfg.isConfigured(),
                ),
                EcosystemPlatformRowItem(
                    page = EcosystemPage.WORKFLOWY,
                    title = "Workflowy",
                    subtitle = if (wfCfg.isConfigured()) {
                        "已连接 API · 目标节点 ${wfCfg.cachedTargets.size} 个 · 规则 ${wfCfg.rules.size} 条"
                    } else {
                        "配置 Workflowy API Key，支持将想记笔记单向推送到指定节点"
                    },
                    logoRes = R.drawable.eco_logo_workflowy,
                    configured = wfCfg.isConfigured(),
                ),
            )

            val biDefaultKeys = remember { defaultBidirectionalItems.map { it.page.name } }
            val oneWayDefaultKeys = remember { defaultOneWayItems.map { it.page.name } }
            var biOrder by remember {
                mutableStateOf(EcosystemPlatformOrderStore.loadBidirectionalOrder(ecoCtx, biDefaultKeys))
            }
            var oneWayOrder by remember {
                mutableStateOf(EcosystemPlatformOrderStore.loadOneWayOrder(ecoCtx, oneWayDefaultKeys))
            }
            var hasCustomOrder by remember {
                mutableStateOf(EcosystemPlatformOrderStore.hasCustomOrder(ecoCtx))
            }
            var isDraggingAny by remember { mutableStateOf(false) }

            val biByKey = defaultBidirectionalItems.associateBy { it.page.name }
            val oneWayByKey = defaultOneWayItems.associateBy { it.page.name }
            val orderedBidirectional = biOrder.mapNotNull { biByKey[it] }
            val orderedOneWay = oneWayOrder.mapNotNull { oneWayByKey[it] }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState(), enabled = !isDraggingAny)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    text = "连接第三方笔记与阅读生态，按双向同步、单向同步与桥接分组管理。按住平台右侧拖拽图标或长按即可调整顺序。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )

                EcosystemRunningTasksBanner(
                    platformKey = null,
                    onOpenHistory = { page = EcosystemPage.HISTORY },
                    modifier = Modifier.padding(bottom = 12.dp),
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 14.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
                ) {
                    EcosystemMenuRow(
                        title = "同步任务与历史记录",
                        subtitle = if (taskRecords.isEmpty()) {
                            "查看所有手动拉取、同步规则与桥接任务的后台进度、同步方向、结果与报错详情"
                        } else {
                            "进行中 $runningTaskCount 条 · 历史共 ${taskRecords.size} 条${if (failedTaskCount > 0) " · 失败 $failedTaskCount 条" else ""}"
                        },
                        titleStyle = titleStyle,
                        descSizeSp = descSizeSp,
                        leadingIcon = Icons.Outlined.History,
                        onClick = { page = EcosystemPage.HISTORY },
                    )
                }

                // ================= 分组一：双向同步 =================
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "双向同步（${orderedBidirectional.count { it.configured }}/${orderedBidirectional.size} 已配置）",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (hasCustomOrder) {
                        Text(
                            text = "恢复默认排序",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    EcosystemPlatformOrderStore.resetAll(ecoCtx)
                                    biOrder = biDefaultKeys
                                    oneWayOrder = oneWayDefaultKeys
                                    hasCustomOrder = false
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                DraggableEcosystemPlatformGroup(
                    items = orderedBidirectional,
                    titleStyle = titleStyle,
                    descSizeSp = descSizeSp,
                    onClickItem = { page = it.page },
                    onOrderChanged = { newKeys ->
                        biOrder = newKeys
                        hasCustomOrder = true
                    },
                    onPersistOrder = { finalKeys ->
                        EcosystemPlatformOrderStore.saveBidirectionalOrder(ecoCtx, finalKeys)
                        hasCustomOrder = true
                    },
                    onDraggingChanged = { isDraggingAny = it },
                )

                Spacer(modifier = Modifier.height(16.dp))

                // ================= 分组二：单向同步 =================
                Text(
                    text = "单向同步（${orderedOneWay.count { it.configured }}/${orderedOneWay.size} 已配置）",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                DraggableEcosystemPlatformGroup(
                    items = orderedOneWay,
                    titleStyle = titleStyle,
                    descSizeSp = descSizeSp,
                    onClickItem = { page = it.page },
                    onOrderChanged = { newKeys ->
                        oneWayOrder = newKeys
                        hasCustomOrder = true
                    },
                    onPersistOrder = { finalKeys ->
                        EcosystemPlatformOrderStore.saveOneWayOrder(ecoCtx, finalKeys)
                        hasCustomOrder = true
                    },
                    onDraggingChanged = { isDraggingAny = it },
                )

                Spacer(modifier = Modifier.height(16.dp))

                // ================= 分组三：桥接 =================
                Text(
                    text = "桥接",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
                ) {
                    EcosystemMenuRow(
                        title = "桥接互联",
                        subtitle = if (bridgeCfg.rules.isNotEmpty()) {
                            "已创建 ${bridgeCfg.rules.size} 条跨平台桥接规则（启用 ${bridgeCfg.rules.count { it.enabled }} 条）· 支持 A ↔ B 双向或单向互通"
                        } else {
                            "将任意 A 平台与 B 平台通过想记桥接实现双向或单向互通，支持自定义桥接规则"
                        },
                        titleStyle = titleStyle,
                        descSizeSp = descSizeSp,
                        leadingIcon = Icons.Outlined.SwapHoriz,
                        configured = bridgeCfg.rules.isNotEmpty(),
                        onClick = { page = EcosystemPage.BRIDGE },
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        EcosystemPage.DINOX -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "Dinox", onBack = { page = EcosystemPage.MENU }, platformKey = "dinox", onOpenHistory = { page = EcosystemPage.HISTORY })
                EcosystemTab(snackbar = snackbar)
            }
        }

        EcosystemPage.FLOMO -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "Flomo", onBack = { page = EcosystemPage.MENU })
                FlomoApiSubPage(snackbar = snackbar)
            }
        }
        EcosystemPage.SEEDS -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "Seeds", onBack = { page = EcosystemPage.MENU }, platformKey = "seeds", onOpenHistory = { page = EcosystemPage.HISTORY })
                FlomoCompatibleWebhookSubPage(
                    platformName = "Seeds",
                    platformKey = "seeds",
                    placeholderUrl = "https://...",
                    loadSavedUrl = { com.davidzhu.wantnote.sync.SeedsConfigStore.load(it) },
                    saveUrl = { ctx, url -> com.davidzhu.wantnote.sync.SeedsConfigStore.save(ctx, url) },
                    snackbar = snackbar,
                )
            }
        }
        EcosystemPage.CATNOTE -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "CatNote", onBack = { page = EcosystemPage.MENU }, platformKey = "catnote", onOpenHistory = { page = EcosystemPage.HISTORY })
                FlomoCompatibleWebhookSubPage(
                    platformName = "CatNote",
                    platformKey = "catnote",
                    placeholderUrl = "https://...",
                    loadSavedUrl = { com.davidzhu.wantnote.sync.CatNoteConfigStore.load(it) },
                    saveUrl = { ctx, url -> com.davidzhu.wantnote.sync.CatNoteConfigStore.save(ctx, url) },
                    snackbar = snackbar,
                )
            }
        }

        EcosystemPage.READWISE -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "Readwise", onBack = { page = EcosystemPage.MENU }, platformKey = "readwise", onOpenHistory = { page = EcosystemPage.HISTORY })
                ReadwiseSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.WEREAD -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "微信读书", onBack = { page = EcosystemPage.MENU }, platformKey = "weread", onOpenHistory = { page = EcosystemPage.HISTORY })
                WeReadSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.INBOX -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "inBox 笔记", onBack = { page = EcosystemPage.MENU })
                InboxApiSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.WRITEATHON -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "写拉松 Writeathon", onBack = { page = EcosystemPage.MENU }, platformKey = "writeathon", onOpenHistory = { page = EcosystemPage.HISTORY })
                WriteathonSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.YUQUE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "语雀", onBack = { page = EcosystemPage.MENU }, platformKey = "yuque", onOpenHistory = { page = EcosystemPage.HISTORY })
                YuqueSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.GET_NOTE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "得到大脑（Get 笔记）", onBack = { page = EcosystemPage.MENU }, platformKey = "getnote", onOpenHistory = { page = EcosystemPage.HISTORY })
                GetNoteSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.XINZHI -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "新枝", onBack = { page = EcosystemPage.MENU }, platformKey = "xinzhi", onOpenHistory = { page = EcosystemPage.HISTORY })
                XinzhiSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.NOTION -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Notion", onBack = { page = EcosystemPage.MENU }, platformKey = "notion", onOpenHistory = { page = EcosystemPage.HISTORY })
                NotionSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.OBSIDIAN -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Obsidian", onBack = { page = EcosystemPage.MENU }, platformKey = "obsidian", onOpenHistory = { page = EcosystemPage.HISTORY })
                ObsidianSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.ATOMD -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Atomd", onBack = { page = EcosystemPage.MENU }, platformKey = "atomd", onOpenHistory = { page = EcosystemPage.HISTORY })
                AtomdSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.SIYUAN -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "思源笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "siyuan", onOpenHistory = { page = EcosystemPage.HISTORY })
                SiyuanSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.IMA -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "腾讯 IMA", onBack = { page = EcosystemPage.MENU }, platformKey = "ima", onOpenHistory = { page = EcosystemPage.HISTORY })
                ImaSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.YINXIANG -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "印象笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "yinxiang", onOpenHistory = { page = EcosystemPage.HISTORY })
                YinxiangSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.IDEASHELL -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "闪念贝壳", onBack = { page = EcosystemPage.MENU }, platformKey = "ideashell", onOpenHistory = { page = EcosystemPage.HISTORY })
                IdeashellSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.SNAPNOTE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "闪念笔记（SnapNote）", onBack = { page = EcosystemPage.MENU }, platformKey = "snapnote", onOpenHistory = { page = EcosystemPage.HISTORY })
                SnapNoteSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.ORCA -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "虎鲸笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "orca", onOpenHistory = { page = EcosystemPage.HISTORY })
                OrcaSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.WPS_NOTE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "WPS笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "wps", onOpenHistory = { page = EcosystemPage.HISTORY })
                WpsNoteSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.YIMU_NOTE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "一木笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "yimu", onOpenHistory = { page = EcosystemPage.HISTORY })
                YimuNoteSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.HUADAI -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "话袋", onBack = { page = EcosystemPage.MENU }, platformKey = "huadai", onOpenHistory = { page = EcosystemPage.HISTORY })
                HuadaiSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.ONENOTE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "OneNote", onBack = { page = EcosystemPage.MENU }, platformKey = "onenote", onOpenHistory = { page = EcosystemPage.HISTORY })
                OneNoteSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.GOOGLE_KEEP -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Google Keep", onBack = { page = EcosystemPage.MENU }, platformKey = "google_keep", onOpenHistory = { page = EcosystemPage.HISTORY })
                GoogleKeepSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.TENCENT_DOCS -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "腾讯文档（在线文档）", onBack = { page = EcosystemPage.MENU }, platformKey = "tencent_docs", onOpenHistory = { page = EcosystemPage.HISTORY })
                TencentDocsSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.KDOCS -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "金山文档（在线文档）", onBack = { page = EcosystemPage.MENU }, platformKey = "kdocs", onOpenHistory = { page = EcosystemPage.HISTORY })
                KDocsSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.FLOWUS -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "FlowUs（息流）", onBack = { page = EcosystemPage.MENU }, platformKey = "flowus", onOpenHistory = { page = EcosystemPage.HISTORY })
                FlowUsSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.MEMOS -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Memos（自托管轻笔记）", onBack = { page = EcosystemPage.MENU }, platformKey = "memos", onOpenHistory = { page = EcosystemPage.HISTORY })
                MemosSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.EDGEEVER -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "EdgeEver（开源知识库）", onBack = { page = EcosystemPage.MENU }, platformKey = "edgeever", onOpenHistory = { page = EcosystemPage.HISTORY })
                EdgeEverSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.LINKO -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Linko（知识卡片库）", onBack = { page = EcosystemPage.MENU }, platformKey = "linko", onOpenHistory = { page = EcosystemPage.HISTORY })
                LinkoSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.YOUDAO -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "有道云笔记", onBack = { page = EcosystemPage.MENU }, platformKey = "youdao", onOpenHistory = { page = EcosystemPage.HISTORY })
                YoudaoSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.MUSES -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "缪斯记（Muses）", onBack = { page = EcosystemPage.MENU }, platformKey = "muses", onOpenHistory = { page = EcosystemPage.HISTORY })
                MusesSyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.WORKFLOWY -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "Workflowy", onBack = { page = EcosystemPage.MENU }, platformKey = "workflowy", onOpenHistory = { page = EcosystemPage.HISTORY })
                WorkflowySyncSubPage(snackbar = snackbar)
            }
        }

        EcosystemPage.BRIDGE -> {
            Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                SubPageBackBar(title = "桥接互联", onBack = { page = EcosystemPage.MENU }, platformKey = "bridge", onOpenHistory = { page = EcosystemPage.HISTORY })
                BridgeSyncSubPage(snackbar = snackbar)
            }
        }
        EcosystemPage.HISTORY -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SubPageBackBar(title = "同步任务与历史记录", onBack = { page = EcosystemPage.MENU })
                EcosystemHistorySubPage(snackbar = snackbar)
            }
        }
    }
}

private val EcoConfiguredGreenDot = Color(0xFF22C55E)
private val EcoConfiguredGreenText = Color(0xFF16A34A)
private val EcoConfiguredGreenBg = Color(0xFF22C55E).copy(alpha = 0.14f)

private data class EcosystemPlatformRowItem(
    val page: EcosystemPage,
    val title: String,
    val subtitle: String,
    @DrawableRes val logoRes: Int,
    val configured: Boolean,
)

@Composable
private fun DraggableEcosystemPlatformGroup(
    items: List<EcosystemPlatformRowItem>,
    titleStyle: androidx.compose.ui.text.TextStyle,
    descSizeSp: androidx.compose.ui.unit.TextUnit,
    onClickItem: (EcosystemPlatformRowItem) -> Unit,
    onOrderChanged: (List<String>) -> Unit,
    onPersistOrder: (List<String>) -> Unit,
    onDraggingChanged: (Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val rowHeights = remember { mutableStateMapOf<String, Int>() }

    val latestItems by rememberUpdatedState(items)
    val latestOnOrderChanged by rememberUpdatedState(onOrderChanged)
    val latestOnPersistOrder by rememberUpdatedState(onPersistOrder)
    val latestOnDraggingChanged by rememberUpdatedState(onDraggingChanged)

    fun handleDragStep(itemKey: String, deltaY: Float) {
        dragOffsetY += deltaY
        val currentList = latestItems.map { it.page.name }.toMutableList()
        var currentIdx = currentList.indexOf(itemKey)
        if (currentIdx == -1) return
        var moved = false
        while (dragOffsetY > 0f && currentIdx < currentList.lastIndex) {
            val nextKey = currentList[currentIdx + 1]
            val nextHeight = (rowHeights[nextKey] ?: 160).coerceAtLeast(64)
            if (dragOffsetY > nextHeight / 2f) {
                currentList[currentIdx] = nextKey
                currentList[currentIdx + 1] = itemKey
                dragOffsetY -= nextHeight
                currentIdx++
                moved = true
            } else {
                break
            }
        }
        while (dragOffsetY < 0f && currentIdx > 0) {
            val prevKey = currentList[currentIdx - 1]
            val prevHeight = (rowHeights[prevKey] ?: 160).coerceAtLeast(64)
            if (dragOffsetY < -prevHeight / 2f) {
                currentList[currentIdx] = prevKey
                currentList[currentIdx - 1] = itemKey
                dragOffsetY += prevHeight
                currentIdx--
                moved = true
            } else {
                break
            }
        }
        if (moved) {
            latestOnOrderChanged(currentList)
        }
    }

    fun finishDrag() {
        val finalOrder = latestItems.map { it.page.name }
        draggingKey = null
        dragOffsetY = 0f
        latestOnDraggingChanged(false)
        latestOnPersistOrder(finalOrder)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.7f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(18.dp)),
    ) {
        items.forEachIndexed { index, item ->
            val itemKey = item.page.name
            key(itemKey) {
                val isDragging = draggingKey == itemKey
                val rowDragModifier = Modifier
                    .zIndex(if (isDragging) 10f else 0f)
                    .graphicsLayer {
                        if (isDragging) {
                            translationY = dragOffsetY
                            shadowElevation = 14f
                            scaleX = 1.015f
                            scaleY = 1.015f
                        }
                    }
                    .onGloballyPositioned { coords ->
                        if (coords.size.height > 0) {
                            rowHeights[itemKey] = coords.size.height
                        }
                    }
                    .background(
                        if (isDragging) MiuixTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                    )
                    .pointerInput(itemKey) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                draggingKey = itemKey
                                dragOffsetY = 0f
                                latestOnDraggingChanged(true)
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                handleDragStep(itemKey, dragAmount.y)
                            },
                            onDragEnd = { finishDrag() },
                            onDragCancel = { finishDrag() },
                        )
                    }

                val handleDragModifier = Modifier.pointerInput(itemKey) {
                    detectDragGestures(
                        onDragStart = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            draggingKey = itemKey
                            dragOffsetY = 0f
                            latestOnDraggingChanged(true)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            handleDragStep(itemKey, dragAmount.y)
                        },
                        onDragEnd = { finishDrag() },
                        onDragCancel = { finishDrag() },
                    )
                }

                Column(modifier = rowDragModifier) {
                    EcosystemMenuRow(
                        title = item.title,
                        subtitle = item.subtitle,
                        titleStyle = titleStyle,
                        descSizeSp = descSizeSp,
                        logoRes = item.logoRes,
                        configured = item.configured,
                        dragHandleModifier = handleDragModifier,
                        onClick = { if (draggingKey == null) onClickItem(item) },
                    )
                    if (index < items.lastIndex && !isDragging) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EcosystemMenuRow(
    title: String,
    subtitle: String,
    titleStyle: androidx.compose.ui.text.TextStyle,
    descSizeSp: androidx.compose.ui.unit.TextUnit,
    @DrawableRes logoRes: Int? = null,
    leadingIcon: ImageVector? = null,
    configured: Boolean = false,
    dragHandleModifier: Modifier? = null,
    onClick: () -> Unit,
) {
    WantListItem(
        leadingContent = if (logoRes != null || leadingIcon != null) {
            {
                if (logoRes != null) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White)
                            .border(
                                0.5.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                                RoundedCornerShape(8.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(id = logoRes),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(8.dp)),
                        )
                    }
                } else if (leadingIcon != null) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        } else {
            null
        },
        headlineContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = titleStyle,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (configured) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(EcoConfiguredGreenBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(EcoConfiguredGreenDot),
                        )
                        Text(
                            text = "已配置",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = EcoConfiguredGreenText,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = descSizeSp),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (dragHandleModifier != null) {
                    Box(
                        modifier = dragHandleModifier
                            .size(width = 32.dp, height = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DragHandle,
                            contentDescription = "拖拽排序",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.7f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    )
}

@Composable
private fun SubPageBackBar(
    title: String,
    onBack: () -> Unit,
    platformKey: String? = null,
    onOpenHistory: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onBack)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回生态互联")
            Text(
                text = "生态互联 / $title",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
        }
        if (onOpenHistory != null) {
            WantTextButton(onClick = onOpenHistory) {
                Text("同步历史")
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
    if (platformKey != null) {
        EcosystemRunningTasksBanner(
            platformKey = platformKey,
            onOpenHistory = onOpenHistory,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/** Flomo 仅支持官方 URL API 输入，供卡片长按与多选队列「发送到 Flomo」使用。 */
@Composable
private fun FlomoApiSubPage(snackbar: SnackbarHostState) {
    val settingsRepo = LocalSettings.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var webhookUrl by remember { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val stored = runCatching { settingsRepo.get().flomoWebhookUrl }.getOrNull().orEmpty()
        if (!dirty) webhookUrl = stored
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "输入你的 Flomo 专属 API URL 后，即可在主页长按卡片或多选菜单中将笔记发送到 Flomo（自动附带笔记标签）。URL 仅保存在本机。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WantTextField(
            value = webhookUrl,
            onValueChange = {
                webhookUrl = it
                dirty = true
            },
            label = "Flomo API URL",
            placeholder = "https://flomoapp.com/iwh/...",
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = {
                    val clean = webhookUrl.trim()
                    scope.launch {
                        settingsRepo.update { it.copy(flomoWebhookUrl = clean) }
                        webhookUrl = clean
                        dirty = false
                        snackbar.showSnackbar("Flomo API URL 已保存")
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("保存配置") }
            WantTextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://flomoapp.com/mine?source=incoming_webhook")),
                        )
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("获取 API URL") }
        }
    }
}

/** 0.42.9：Flomo 兼容 Webhook 平台（Seeds / CatNote）配置与单向推送子页面。 */
@Composable
private fun FlomoCompatibleWebhookSubPage(
    platformName: String,
    platformKey: String,
    placeholderUrl: String,
    loadSavedUrl: (android.content.Context) -> String,
    saveUrl: (android.content.Context, String) -> Unit,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val repository = LocalNotes.current
    val boxes by repository.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    var webhookUrl by remember(platformKey) { mutableStateOf(loadSavedUrl(context)) }
    var selectedBoxId by remember(platformKey) { mutableStateOf("") }
    var selectedBoxName by remember(platformKey) { mutableStateOf("全部笔记") }

    val boxOptions = remember(boxes) {
        listOf("" to "全部笔记") + boxes.map { it.id to it.name }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "输入你的 $platformName 专属 API URL（与 Flomo 相同的 Incoming Webhook 协议）后，支持单向推送卡片盒、主页卡片长按「发送到 $platformName」及加入跨平台「桥接互联」。URL 仅保存在本机。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WantTextField(
            value = webhookUrl,
            onValueChange = { webhookUrl = it },
            label = "$platformName API URL",
            placeholder = placeholderUrl,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        WantButton(
            onClick = {
                val clean = webhookUrl.trim()
                saveUrl(context, clean)
                webhookUrl = clean
                scope.launch {
                    snackbar.showSnackbar(if (clean.isNotBlank()) "$platformName API URL 已保存" else "已清空 $platformName API URL")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("保存配置") }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "单向推送（想记 → $platformName）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            EcosystemOptionDropdown(
                label = "选择要推送的本地卡片盒",
                options = boxOptions,
                selectedKey = selectedBoxId,
                onSelect = { id, label ->
                    selectedBoxId = id
                    selectedBoxName = label
                },
                placeholder = "全部笔记",
            )
            WantButton(
                onClick = {
                    val clean = webhookUrl.trim()
                    if (clean.isBlank()) {
                        scope.launch { snackbar.showSnackbar("请先填写并保存 $platformName API URL") }
                        return@WantButton
                    }
                    saveUrl(context, clean)
                    com.davidzhu.wantnote.sync.EcosystemTaskManager.submitTask(
                        context = context,
                        platformKey = platformKey,
                        platformLabel = platformName,
                        taskType = "单向推送",
                        title = "推送「$selectedBoxName」到 $platformName",
                        direction = "单向推送（想记 → $platformName）",
                        contentSummary = "想记「$selectedBoxName」 → $platformName",
                        initialStage = "正在后台推送笔记到 $platformName…",
                    ) { onProgress ->
                        com.davidzhu.wantnote.sync.ExternalReadingSyncService.pushBoxToFlomoCompatibleWebhook(
                            platformName = platformName,
                            webhookUrl = clean,
                            repository = repository,
                            sourceBoxId = selectedBoxId,
                            onProgress = onProgress,
                        )
                    }
                    scope.launch { snackbar.showSnackbar("已提交后台任务：推送到 $platformName，离开页面仍会继续执行") }
                },
                enabled = webhookUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("立即单向推送（想记 → $platformName）") }
        }
    }
}

/** Readwise 单向同步子菜单（按类别映射到不同卡片盒，支持全量/增量与自动/手动同步）。 */
@Composable
private fun ReadwiseSyncSubPage(snackbar: SnackbarHostState) {
    val settingsRepo = LocalSettings.current
    val notesRepo = LocalNotes.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val boxes by notesRepo.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val allTags by notesRepo.observeAllTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var token by remember { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var syncCurrent by remember { mutableIntStateOf(0) }
    var syncTotal by remember { mutableIntStateOf(0) }
    var syncMessage by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    var editingTagCategory by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(Unit) {
        val stored = runCatching { settingsRepo.get().readwiseToken }.getOrNull().orEmpty()
        if (!dirty) token = stored
    }

    val categoryBoxMap = remember(settings.readwiseCategoryBoxesJson) {
        ExternalReadingSyncService.parseCategoryBoxMap(settings.readwiseCategoryBoxesJson)
    }
    val categoryTagMap = remember(settings.readwiseCategoryTagsJson) {
        ExternalReadingSyncService.parseCategoryTagMap(settings.readwiseCategoryTagsJson)
    }
    val useCategoryExtra = remember {
        listOf(ExternalReadingSyncService.USE_CATEGORY_BOX to "沿用 Readwise 分类名（自动创建/匹配）")
    }

    fun runReadwiseSync(fullSync: Boolean) {
        val cleanToken = token.trim()
        val label = if (fullSync) "全量拉取" else "增量拉取"
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitTask(
            context = context,
            platformKey = "readwise",
            platformLabel = "Readwise",
            taskType = "手动单向拉取",
            title = "Readwise $label",
            direction = "单向拉取（Readwise → 想记）",
            contentSummary = "Readwise 高亮与摘录（$label）→ 按分类映射卡片盒",
            initialStage = "正在启动 Readwise $label…",
        ) { onProgress ->
            settingsRepo.update { it.copy(readwiseToken = cleanToken) }
            val cur = settingsRepo.get()
            ExternalReadingSyncService.syncReadwise(
                token = cleanToken,
                categoryBoxesJson = cur.readwiseCategoryBoxesJson,
                categoryTagsJson = cur.readwiseCategoryTagsJson,
                lastSyncAt = cur.readwiseLastSyncAt,
                fullSync = fullSync,
                repository = notesRepo,
                onProgress = { c, t, msg ->
                    val ratio = if (t > 0) (c.toFloat() / t.toFloat()).coerceIn(0.05f, 0.98f) else 0.3f
                    onProgress(ratio, msg)
                },
            ).map { summary ->
                settingsRepo.update { it.copy(readwiseLastSyncAt = System.currentTimeMillis()) }
                summary.message
            }
        }
        scope.launch { snackbar.showSnackbar("已提交 Readwise $label 后台任务，可在「同步历史」查看进度与结果") }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "单向同步 Readwise 高亮与笔记到想记，可按类别归入指定卡片盒或沿用 Readwise 分类名，并为每个分类设置标签（默认 #Readwise）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WantTextField(
            value = token,
            onValueChange = {
                token = it
                dirty = true
            },
            label = "Readwise Access Token",
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = {
                    val clean = token.trim()
                    scope.launch {
                        settingsRepo.update { it.copy(readwiseToken = clean) }
                        dirty = false
                        snackbar.showSnackbar("Readwise Token 已保存")
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("保存 Token") }
            WantTextButton(
                onClick = {
                    if (busy) return@WantTextButton
                    busy = true
                    syncMessage = "正在验证 Readwise Token…"
                    scope.launch {
                        val res = ExternalReadingSyncService.testReadwiseToken(token)
                        val msg = res.getOrElse { it.message ?: "验证失败" }
                        statusText = msg
                        snackbar.showSnackbar(msg)
                        busy = false
                        syncMessage = ""
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("验证连接") }
        }

        SectionTitle("按 Readwise 类别分配卡片盒与标签")
        ExternalReadingSyncService.READWISE_CATEGORIES.forEach { (catKey, catLabel) ->
            val currentTag = ExternalReadingSyncService.resolveReadwiseTagForCategory(categoryTagMap, catKey)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BoxTargetDropdown(
                    label = "$catLabel · 卡片盒",
                    boxes = boxes,
                    selectedBoxId = categoryBoxMap[catKey].orEmpty(),
                    extraOptions = useCategoryExtra,
                    onSelect = { boxId ->
                        val next = categoryBoxMap.toMutableMap()
                        if (boxId.isBlank()) next.remove(catKey) else next[catKey] = boxId
                        val serialized = ExternalReadingSyncService.serializeCategoryBoxMap(next)
                        scope.launch { settingsRepo.update { it.copy(readwiseCategoryBoxesJson = serialized) } }
                    },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "同步标签：#$currentTag",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    WantTextButton(
                        onClick = { editingTagCategory = catKey to catLabel },
                        enabled = !busy,
                    ) { Text("设置标签") }
                }
            }
        }

        SectionTitle("自动同步频率")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AUTO_SYNC_INTERVALS.forEach { (mins, label) ->
                WantFilterChip(
                    selected = settings.readwiseAutoSyncMinutes == mins,
                    onClick = {
                        scope.launch {
                            settingsRepo.update { it.copy(readwiseAutoSyncMinutes = mins) }
                            ExternalReadingAutoSyncWorker.schedule(
                                context,
                                ExternalReadingAutoSyncWorker.TARGET_READWISE,
                                mins,
                            )
                            snackbar.showSnackbar(if (mins == 0) "Readwise 已设为仅手动同步" else "Readwise 已开启自动同步（$label）")
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        SectionTitle("手动同步")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = { runReadwiseSync(fullSync = false) },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text(if (busy) "同步中…" else "增量同步") }
            WantButton(
                onClick = { runReadwiseSync(fullSync = true) },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text(if (busy) "同步中…" else "全量同步") }
        }

        if (busy) {
            if (syncTotal > 0 && syncCurrent > 0) {
                val frac = (syncCurrent.toFloat() / syncTotal.toFloat()).coerceIn(0f, 1f)
                WantLinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = "${syncMessage.ifBlank { "同步中…" }}（${(frac * 100).toInt()}%）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (syncMessage.isNotBlank()) {
                    Text(
                        text = syncMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (settings.readwiseLastSyncAt > 0L) {
            Text(
                text = "上次同步：${Dates.formatTimestamp(settings.readwiseLastSyncAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (statusText.isNotBlank()) {
            Text(text = statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        WantTextButton(
            onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://readwise.io/access_token"))) }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("获取 Readwise Access Token") }
        Spacer(modifier = Modifier.height(24.dp))
    }

    editingTagCategory?.let { (catKey, catLabel) ->
        ReadwiseCategoryTagDialog(
            categoryLabel = catLabel,
            currentTagPath = ExternalReadingSyncService.resolveReadwiseTagForCategory(categoryTagMap, catKey),
            allTags = allTags,
            onConfirm = { newPath ->
                val normalized = Tag.normalizePath(newPath).ifBlank { ExternalReadingSyncService.DEFAULT_READWISE_TAG }
                editingTagCategory = null
                scope.launch {
                    notesRepo.upsertTag(normalized)
                    val next = categoryTagMap.toMutableMap()
                    next[catKey] = normalized
                    val serialized = ExternalReadingSyncService.serializeCategoryTagMap(next)
                    settingsRepo.update { it.copy(readwiseCategoryTagsJson = serialized) }
                    snackbar.showSnackbar("$catLabel 同步标签已设为 #$normalized")
                }
            },
            onDismiss = { editingTagCategory = null },
        )
    }
}

@Composable
private fun ReadwiseCategoryTagDialog(
    categoryLabel: String,
    currentTagPath: String,
    allTags: List<Tag>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf(currentTagPath) }
    WantAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置 $categoryLabel 标签") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WantTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = "输入或新建标签（默认 Readwise）",
                    placeholder = "例如 Readwise 或 阅读/书籍",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (allTags.isNotEmpty()) {
                    Text(
                        text = "或点击已有标签：",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        allTags.forEach { tag ->
                            WantFilterChip(
                                selected = input.trim().equals(tag.path, ignoreCase = true),
                                onClick = { input = tag.path },
                                label = { Text("#${tag.path}") },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            WantTextButton(onClick = { onConfirm(input) }) { Text("确定") }
        },
        dismissButton = {
            WantTextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 微信读书单向同步子菜单（官方 Agent Gateway + API Key 验证 + 目标卡片盒 + 进度条）。 */
@Composable
private fun WeReadSyncSubPage(snackbar: SnackbarHostState) {
    val settingsRepo = LocalSettings.current
    val notesRepo = LocalNotes.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val boxes by notesRepo.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var apiKey by remember { mutableStateOf("") }
    var dirty by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var syncCurrent by remember { mutableIntStateOf(0) }
    var syncTotal by remember { mutableIntStateOf(0) }
    var syncMessage by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val stored = runCatching { settingsRepo.get().wereadApiKey }.getOrNull().orEmpty()
        if (!dirty) apiKey = stored
    }

    fun runWeReadSync(fullSync: Boolean) {
        val cleanKey = apiKey.trim()
        val label = if (fullSync) "全量拉取" else "增量拉取"
        com.davidzhu.wantnote.sync.EcosystemTaskManager.submitTask(
            context = context,
            platformKey = "weread",
            platformLabel = "微信读书",
            taskType = "手动单向拉取",
            title = "微信读书 $label",
            direction = "单向拉取（微信读书 → 想记）",
            contentSummary = "微信读书划线与高亮（$label）→ 指定卡片盒",
            initialStage = "正在启动微信读书 $label…",
        ) { onProgress ->
            settingsRepo.update { it.copy(wereadApiKey = cleanKey) }
            val cur = settingsRepo.get()
            ExternalReadingSyncService.syncWeRead(
                apiKey = cleanKey,
                targetBoxId = cur.wereadBoxId,
                lastSyncAt = cur.wereadLastSyncAt,
                fullSync = fullSync,
                repository = notesRepo,
                onProgress = { c, t, msg ->
                    val ratio = if (t > 0) (c.toFloat() / t.toFloat()).coerceIn(0.05f, 0.98f) else 0.3f
                    onProgress(ratio, msg)
                },
            ).map { summary ->
                settingsRepo.update { it.copy(wereadLastSyncAt = System.currentTimeMillis()) }
                summary.message
            }
        }
        scope.launch { snackbar.showSnackbar("已提交微信读书 $label 后台任务，可在「同步历史」查看进度与结果") }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "输入微信读书 Skill API Key（wrk- 开头），通过微信读书官方网关单向同步划线、高亮与个人想法到指定卡片盒。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WantTextField(
            value = apiKey,
            onValueChange = {
                apiKey = it
                dirty = true
            },
            label = "微信读书 API Key（wrk-...）",
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = {
                    val clean = apiKey.trim()
                    scope.launch {
                        settingsRepo.update { it.copy(wereadApiKey = clean) }
                        dirty = false
                        snackbar.showSnackbar("微信读书 API Key 已保存")
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("保存 API Key") }
            WantTextButton(
                onClick = {
                    if (busy) return@WantTextButton
                    busy = true
                    syncMessage = "正在验证微信读书 API Key…"
                    scope.launch {
                        val res = ExternalReadingSyncService.testWeReadApiKey(apiKey)
                        val msg = res.getOrElse { it.message ?: "验证失败" }
                        statusText = msg
                        snackbar.showSnackbar(msg)
                        busy = false
                        syncMessage = ""
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text("验证连接") }
        }

        BoxTargetDropdown(
            label = "同步目标卡片盒",
            boxes = boxes,
            selectedBoxId = settings.wereadBoxId,
            onSelect = { boxId ->
                scope.launch { settingsRepo.update { it.copy(wereadBoxId = boxId) } }
            },
        )

        SectionTitle("自动同步频率")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AUTO_SYNC_INTERVALS.forEach { (mins, label) ->
                WantFilterChip(
                    selected = settings.wereadAutoSyncMinutes == mins,
                    onClick = {
                        scope.launch {
                            settingsRepo.update { it.copy(wereadAutoSyncMinutes = mins) }
                            ExternalReadingAutoSyncWorker.schedule(
                                context,
                                ExternalReadingAutoSyncWorker.TARGET_WEREAD,
                                mins,
                            )
                            snackbar.showSnackbar(if (mins == 0) "微信读书已设为仅手动同步" else "微信读书已开启自动同步（$label）")
                        }
                    },
                    label = { Text(label) },
                )
            }
        }

        SectionTitle("手动同步")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WantButton(
                onClick = { runWeReadSync(fullSync = false) },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text(if (busy) "同步中…" else "增量同步") }
            WantButton(
                onClick = { runWeReadSync(fullSync = true) },
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) { Text(if (busy) "同步中…" else "全量同步") }
        }

        if (busy) {
            if (syncTotal > 0 && syncCurrent > 0) {
                val frac = (syncCurrent.toFloat() / syncTotal.toFloat()).coerceIn(0f, 1f)
                WantLinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Text(
                    text = "${syncMessage.ifBlank { "同步中…" }}（${(frac * 100).toInt()}%）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (syncMessage.isNotBlank()) {
                    Text(
                        text = syncMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (settings.wereadLastSyncAt > 0L) {
            Text(
                text = "上次同步：${Dates.formatTimestamp(settings.wereadLastSyncAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (statusText.isNotBlank()) {
            Text(text = statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}
