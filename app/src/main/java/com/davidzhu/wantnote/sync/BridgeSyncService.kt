package com.davidzhu.wantnote.sync

import android.content.Context
import com.davidzhu.wantnote.WantNoteApplication
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteLinkCodec
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.sync.dinox.DinoxClient
import com.davidzhu.wantnote.sync.dinox.DinoxModels
import com.davidzhu.wantnote.sync.dinox.DinoxSyncService
import com.davidzhu.wantnote.sync.dinox.DinoxTokenVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 0.39.3 / 0.40.0：生态互联「桥接互联」——支持任意 A 平台与 B 平台通过想记中转卡片盒实现单向或双向互通。
 *
 * 工作原理：
 * - 单向 A → B：从 A 平台拉取到中转卡片盒（若 A 平台笔记已同步在想记其他卡片盒中，也会自动补全至中转盒），
 *   再将中转卡片盒推送至 B 平台（全链路自动去重）。
 * - 单向 B → A：从 B 平台拉取并补全到中转卡片盒，再推送至 A 平台。
 * - 双向 A ↔ B：先拉取 A 与 B 到中转盒，再分别推送至 B 与 A。
 * - 支持「同步完自动删除中转卡片盒及盒内笔记」（默认开启），清理时同步修剪临时映射避免影响下次去重。
 */
enum class BridgePlatform(
    val id: String,
    val displayName: String,
    val canPull: Boolean,
    val canPush: Boolean,
    val spaceLabel: String,
) {
    DINOX("dinox", "Dinox", true, true, "卡片盒"),
    WRITEATHON("writeathon", "写拉松 Writeathon", true, true, "空间"),
    YUQUE("yuque", "语雀", true, true, "知识库"),
    GET_NOTE("get_note", "得到大脑（Get 笔记）", true, true, "知识库"),
    XINZHI("xinzhi", "新枝", true, true, "专辑"),
    OBSIDIAN("obsidian", "Obsidian", true, true, "仓库目录"),
    ATOMD("atomd", "Atomd", true, true, "仓库目录"),
    SIYUAN("siyuan", "思源笔记", true, true, "笔记本"),
    IMA("ima", "腾讯 IMA", true, true, "笔记本"),
    YINXIANG("yinxiang", "印象笔记", true, true, "笔记本"),
    IDEASHELL("ideashell", "闪念贝壳", true, true, "文件夹"),
    SNAPNOTE("snapnote", "闪念笔记（SnapNote）", true, true, "标签"),
    ORCA("orca", "虎鲸笔记", true, true, "标签"),
    WPS_NOTE("wps_note", "WPS笔记", true, true, "标签"),
    YIMU_NOTE("yimu_note", "一木笔记", true, true, "标签/目录"),
    HUADAI("huadai", "话袋", true, true, "文件夹"),
    ONENOTE("onenote", "OneNote", true, true, "分区"),
    GOOGLE_KEEP("google_keep", "Google Keep", true, true, "记事范围"),
    TENCENT_DOCS("tencent_docs", "腾讯文档", true, true, "在线文档目录"),
    KDOCS("kdocs", "金山文档", true, true, "在线文档目录"),
    FLOWUS("flowus", "FlowUs", true, true, "页面/空间"),
    MEMOS("memos", "Memos", true, true, "标签范围"),
    EDGEEVER("edgeever", "EdgeEver", true, true, "笔记本"),
    LINKO("linko", "Linko", true, true, "主题/标签"),
    YOUDAO("youdao", "有道云笔记", true, true, "目录"),
    MUSES("muses", "缪斯记（Muses）", false, true, "空间"),
    WORKFLOWY("workflowy", "Workflowy", false, true, "目标节点"),
    NOTION("notion", "Notion", false, true, "总页面数据库"),
    FLOMO("flomo", "Flomo", false, true, "API 通道"),
    SEEDS("seeds", "Seeds", false, true, "API 通道"),
    CATNOTE("catnote", "CatNote", false, true, "API 通道"),
    INBOX("inbox", "inBox 笔记", false, true, "API 通道"),
    READWISE("readwise", "Readwise", true, false, "高亮与摘录"),
    WEREAD("weread", "微信读书", true, false, "划线与高亮");

    companion object {
        fun fromId(raw: String?): BridgePlatform? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

enum class BridgeDirection(val id: String, val label: String, val arrow: String) {
    A_TO_B("A_TO_B", "单向 A → B", "→"),
    B_TO_A("B_TO_A", "单向 B → A", "←"),
    BIDIRECTIONAL("BIDIRECTIONAL", "双向 A ↔ B", "↔");

    companion object {
        fun fromId(raw: String?): BridgeDirection =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: BIDIRECTIONAL
    }
}

data class BridgeRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val platformA: BridgePlatform = BridgePlatform.OBSIDIAN,
    val spaceAId: String = "",
    val spaceAName: String = "",
    val platformB: BridgePlatform = BridgePlatform.SIYUAN,
    val spaceBId: String = "",
    val spaceBName: String = "",
    val direction: BridgeDirection = BridgeDirection.BIDIRECTIONAL,
    val bridgeBoxId: String = "",
    val bridgeBoxName: String = "",
    val tagFilter: String = "",
    val autoCleanupHubBox: Boolean = true,
    val enabled: Boolean = true,
    val lastRunAt: Long = 0L,
    val lastStatus: String = "",
) {
    fun displayTitle(): String = name.trim().ifBlank {
        "${platformA.displayName} ${direction.arrow} ${platformB.displayName}"
    }

    fun toJsonObj(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("platformA", platformA.id)
        put("spaceAId", spaceAId)
        put("spaceAName", spaceAName)
        put("platformB", platformB.id)
        put("spaceBId", spaceBId)
        put("spaceBName", spaceBName)
        put("direction", direction.id)
        put("bridgeBoxId", bridgeBoxId)
        put("bridgeBoxName", bridgeBoxName)
        put("tagFilter", tagFilter)
        put("autoCleanupHubBox", autoCleanupHubBox)
        put("enabled", enabled)
        put("lastRunAt", lastRunAt)
        put("lastStatus", lastStatus)
    }

    companion object {
        fun fromJsonObj(o: JSONObject?): BridgeRule? {
            if (o == null) return null
            val pA = BridgePlatform.fromId(o.optString("platformA")) ?: return null
            val pB = BridgePlatform.fromId(o.optString("platformB")) ?: return null
            return BridgeRule(
                id = o.optString("id").trim().ifBlank { UUID.randomUUID().toString() },
                name = o.optString("name").trim(),
                platformA = pA,
                spaceAId = o.optString("spaceAId").trim(),
                spaceAName = o.optString("spaceAName").trim(),
                platformB = pB,
                spaceBId = o.optString("spaceBId").trim(),
                spaceBName = o.optString("spaceBName").trim(),
                direction = BridgeDirection.fromId(o.optString("direction")),
                bridgeBoxId = o.optString("bridgeBoxId").trim(),
                bridgeBoxName = o.optString("bridgeBoxName").trim(),
                tagFilter = o.optString("tagFilter").trim(),
                autoCleanupHubBox = o.optBoolean("autoCleanupHubBox", true),
                enabled = o.optBoolean("enabled", true),
                lastRunAt = o.optLong("lastRunAt", 0L),
                lastStatus = o.optString("lastStatus").trim(),
            )
        }
    }
}

data class BridgeConfig(
    val rules: List<BridgeRule> = emptyList(),
    val pushedExternalKeys: Set<String> = emptySet(),
    val lastSyncAt: Long = 0L,
) {
    fun toJson(): String = JSONObject().apply {
        put("lastSyncAt", lastSyncAt)
        put("rules", JSONArray().apply { rules.forEach { put(it.toJsonObj()) } })
        put("pushedExternalKeys", JSONArray().apply { pushedExternalKeys.forEach { put(it) } })
    }.toString()

    companion object {
        fun fromJson(raw: String?): BridgeConfig {
            if (raw.isNullOrBlank()) return BridgeConfig()
            return runCatching {
                val o = JSONObject(raw)
                val rules = mutableListOf<BridgeRule>()
                o.optJSONArray("rules")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        BridgeRule.fromJsonObj(arr.optJSONObject(i))?.let { rules += it }
                    }
                }
                val keys = LinkedHashSet<String>()
                o.optJSONArray("pushedExternalKeys")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i).trim()
                        if (k.isNotEmpty()) keys += k
                    }
                }
                BridgeConfig(
                    rules = rules,
                    pushedExternalKeys = keys,
                    lastSyncAt = o.optLong("lastSyncAt", 0L),
                )
            }.getOrDefault(BridgeConfig())
        }
    }
}

object BridgeConfigStore {
    private const val PREF_NAME = "wantnote_bridge_prefs"
    private const val KEY_JSON = "bridge_cfg_json"

    private val stateFlow = MutableStateFlow<BridgeConfig?>(null)

    fun observe(context: Context): StateFlow<BridgeConfig> {
        if (stateFlow.value == null) {
            stateFlow.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return stateFlow.asStateFlow() as StateFlow<BridgeConfig>
    }

    fun load(context: Context): BridgeConfig {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val cfg = BridgeConfig.fromJson(sp.getString(KEY_JSON, null))
        stateFlow.value = cfg
        return cfg
    }

    fun save(context: Context, config: BridgeConfig) {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_JSON, config.toJson()).apply()
        stateFlow.value = config
    }
}

data class BridgeRunReport(
    val pulledFromA: Int = 0,
    val pulledFromB: Int = 0,
    val pushedToA: Int = 0,
    val pushedToB: Int = 0,
    val skipped: Int = 0,
    val cleanedUpHubBox: Boolean = false,
) {
    fun summary(platformA: String, platformB: String): String = buildString {
        append("桥接完成：")
        val parts = mutableListOf<String>()
        if (pulledFromA > 0) parts += "从 $platformA 同步 $pulledFromA"
        if (pulledFromB > 0) parts += "从 $platformB 同步 $pulledFromB"
        if (pushedToB > 0) parts += "推送至 $platformB $pushedToB"
        if (pushedToA > 0) parts += "推送至 $platformA $pushedToA"
        if (parts.isEmpty()) append("无新增变更") else append(parts.joinToString("，"))
        if (skipped > 0) append("（跳过 $skipped）")
        if (cleanedUpHubBox) append(" · 已自动清理中转盒")
    }
}

object BridgeSyncService {

    /**
     * 将各平台的空间 ID 规范化为该平台 sync service 期望的标准哨兵值，兼容旧版保存的 "ALL"/"DEFAULT"/"UNFILED"。
     */
    internal fun normalizeSpaceId(platform: BridgePlatform, rawSpaceId: String): String {
        val raw = rawSpaceId.trim()
        return when (platform) {
            BridgePlatform.DINOX -> DinoxSyncService.normalizeSpaceKey(raw)
            BridgePlatform.WRITEATHON -> WriteathonSyncService.normalizeSpaceKey(raw)
            BridgePlatform.GET_NOTE ->
                if (raw.isBlank() || raw.equals("ALL", ignoreCase = true) || raw.equals("__ALL__", ignoreCase = true) || raw.equals("DEFAULT", ignoreCase = true)) {
                    GetNoteConfig.ALL_NOTES_TOPIC_ID
                } else raw
            BridgePlatform.XINZHI ->
                if (raw.isBlank() || raw.equals("ALL", ignoreCase = true) || raw.equals("__ALL__", ignoreCase = true) || raw.equals("DEFAULT", ignoreCase = true)) {
                    XinzhiSyncService.DEFAULT_CONTAINER_SENTINEL
                } else raw
            BridgePlatform.OBSIDIAN -> raw.ifBlank { ObsidianSyncService.ROOT_FOLDER_SENTINEL }
            BridgePlatform.ATOMD -> raw.ifBlank { AtomdSyncService.ROOT_FOLDER_SENTINEL }
            BridgePlatform.IMA ->
                if (raw.isBlank() || raw.equals("DEFAULT", ignoreCase = true) || raw.equals("__DEFAULT__", ignoreCase = true) || raw.equals("ALL", ignoreCase = true)) {
                    ImaSyncService.ALL_NOTES_SENTINEL
                } else raw
            BridgePlatform.YINXIANG ->
                if (raw.isBlank() || raw.equals("DEFAULT", ignoreCase = true) || raw.equals("__DEFAULT__", ignoreCase = true) || raw.equals("ALL", ignoreCase = true)) {
                    YinxiangSyncService.ALL_NOTEBOOKS_SENTINEL
                } else raw
            BridgePlatform.IDEASHELL -> when {
                raw.isBlank() || raw.equals("ALL", ignoreCase = true) || raw.equals("DEFAULT", ignoreCase = true) ->
                    IdeashellSyncService.ALL_NOTES_SENTINEL
                raw.equals("UNFILED", ignoreCase = true) ->
                    IdeashellSyncService.UNFILED_SENTINEL
                else -> raw
            }
            BridgePlatform.SNAPNOTE -> SnapNoteSyncService.normalizeSpaceKey(raw)
            BridgePlatform.ORCA -> OrcaSyncService.normalizeSpaceKey(raw)
            BridgePlatform.WPS_NOTE -> WpsNoteSyncService.normalizeSpaceKey(raw)
            BridgePlatform.YIMU_NOTE -> YimuNoteSyncService.normalizeSpaceKey(raw)
            BridgePlatform.HUADAI -> HuadaiSyncService.normalizeSpaceKey(raw)
            BridgePlatform.ONENOTE -> OneNoteSyncService.normalizeSpaceKey(raw)
            BridgePlatform.GOOGLE_KEEP -> GoogleKeepSyncService.normalizeSpaceKey(raw)
            BridgePlatform.TENCENT_DOCS -> TencentDocsSyncService.normalizeSpaceKey(raw)
            BridgePlatform.KDOCS -> KDocsSyncService.normalizeSpaceKey(raw)
            BridgePlatform.FLOWUS -> FlowUsSyncService.normalizeSpaceKey(raw)
            BridgePlatform.MEMOS -> MemosSyncService.normalizeSpaceKey(raw)
            BridgePlatform.EDGEEVER -> EdgeEverSyncService.normalizeSpaceKey(raw)
            BridgePlatform.LINKO -> LinkoSyncService.normalizeSpaceKey(raw)
            BridgePlatform.YOUDAO -> YoudaoSyncService.normalizeSpaceKey(raw)
            BridgePlatform.MUSES -> MusesSyncService.normalizeSpaceKey(raw).ifBlank { MusesSyncService.DEFAULT_SPACE_SENTINEL }
            BridgePlatform.WORKFLOWY -> WorkflowySyncService.normalizeSpaceKey(raw)
            else -> raw
        }
    }

    /**
     * 校验桥接规则的方向与平台读写能力是否兼容，返回 null 表示合法，否则返回中文错误提示。
     */
    fun validateRule(rule: BridgeRule): String? {
        val normA = normalizeSpaceId(rule.platformA, rule.spaceAId)
        val normB = normalizeSpaceId(rule.platformB, rule.spaceBId)
        if (rule.platformA == rule.platformB && normA == normB) {
            return "A 平台与 B 平台不能指向完全相同的空间"
        }
        return when (rule.direction) {
            BridgeDirection.A_TO_B -> when {
                !rule.platformA.canPull -> "${rule.platformA.displayName} 仅支持推送，不支持作为 A → B 的拉取源"
                !rule.platformB.canPush -> "${rule.platformB.displayName} 仅支持拉取，不支持作为 A → B 的推送目标"
                else -> null
            }
            BridgeDirection.B_TO_A -> when {
                !rule.platformB.canPull -> "${rule.platformB.displayName} 仅支持推送，不支持作为 B → A 的拉取源"
                !rule.platformA.canPush -> "${rule.platformA.displayName} 仅支持拉取，不支持作为 B → A 的推送目标"
                else -> null
            }
            BridgeDirection.BIDIRECTIONAL -> when {
                !rule.platformA.canPull || !rule.platformA.canPush ->
                    "${rule.platformA.displayName} 不支持双向同步，请改选单向桥接"
                !rule.platformB.canPull || !rule.platformB.canPush ->
                    "${rule.platformB.displayName} 不支持双向同步，请改选单向桥接"
                else -> null
            }
        }
    }

    /**
     * 检查平台是否已在生态互联中完成基础配置。
     */
    fun isPlatformConfigured(context: Context, settings: AppSettings, platform: BridgePlatform): Boolean = when (platform) {
        BridgePlatform.DINOX ->
            (context.applicationContext as? WantNoteApplication)?.dinoxSync?.hasToken()
                ?: DinoxTokenVault(context).hasToken()
        BridgePlatform.WRITEATHON -> WriteathonConfigStore.load(context).isConfigured()
        BridgePlatform.YUQUE -> YuqueConfigStore.load(context).isConfigured()
        BridgePlatform.GET_NOTE -> GetNoteConfigStore.load(context).isConfigured()
        BridgePlatform.XINZHI -> XinzhiConfigStore.load(context).isConfigured()
        BridgePlatform.OBSIDIAN -> ObsidianConfigStore.load(context).isConfigured()
        BridgePlatform.ATOMD -> AtomdConfigStore.load(context).isConfigured()
        BridgePlatform.SIYUAN -> SiyuanConfigStore.load(context).isConfigured()
        BridgePlatform.IMA -> ImaConfigStore.load(context).isConfigured()
        BridgePlatform.YINXIANG -> YinxiangConfigStore.load(context).isConfigured()
        BridgePlatform.IDEASHELL -> IdeashellConfigStore.load(context).isConfigured()
        BridgePlatform.SNAPNOTE -> SnapNoteConfigStore.load(context).isConfigured()
        BridgePlatform.ORCA -> OrcaConfigStore.load(context).isConfigured()
        BridgePlatform.WPS_NOTE -> WpsNoteConfigStore.load(context).isConfigured()
        BridgePlatform.YIMU_NOTE -> YimuNoteConfigStore.load(context).isConfigured()
        BridgePlatform.HUADAI -> HuadaiConfigStore.load(context).isConfigured()
        BridgePlatform.ONENOTE -> OneNoteConfigStore.load(context).isConfigured()
        BridgePlatform.GOOGLE_KEEP -> GoogleKeepConfigStore.load(context).isConfigured()
        BridgePlatform.TENCENT_DOCS -> TencentDocsConfigStore.load(context).isConfigured()
        BridgePlatform.KDOCS -> KDocsConfigStore.load(context).isConfigured()
        BridgePlatform.FLOWUS -> FlowUsConfigStore.load(context).isConfigured()
        BridgePlatform.MEMOS -> MemosConfigStore.load(context).isConfigured()
        BridgePlatform.EDGEEVER -> EdgeEverConfigStore.load(context).isConfigured()
        BridgePlatform.LINKO -> LinkoConfigStore.load(context).isConfigured()
        BridgePlatform.YOUDAO -> YoudaoConfigStore.load(context).isConfigured()
        BridgePlatform.MUSES -> MusesConfigStore.load(context).isConfigured()
        BridgePlatform.WORKFLOWY -> WorkflowyConfigStore.load(context).isConfigured()
        BridgePlatform.NOTION -> NotionConfigStore.load(context).isConfigured()
        BridgePlatform.FLOMO -> settings.flomoWebhookUrl.isNotBlank()
        BridgePlatform.SEEDS -> SeedsConfigStore.isConfigured(context)
        BridgePlatform.CATNOTE -> CatNoteConfigStore.isConfigured(context)
        BridgePlatform.INBOX -> InboxConfigStore.load(context).isConfigured()
        BridgePlatform.READWISE -> settings.readwiseToken.isNotBlank()
        BridgePlatform.WEREAD -> settings.wereadApiKey.isNotBlank()
    }

    /**
     * 读取某平台当前缓存的可选空间列表 (spaceId to displayName)，统一使用各服务标准哨兵值。
     */
    fun getCachedSpaces(context: Context, platform: BridgePlatform): List<Pair<String, String>> = when (platform) {
        BridgePlatform.DINOX -> {
            val cached = (context.applicationContext as? WantNoteApplication)?.dinoxSync?.getCachedBoxNamesSnapshot().orEmpty()
            DinoxSyncService.availableSpaceOptions(cached)
        }
        BridgePlatform.WRITEATHON ->
            WriteathonSyncService.availableSpaceOptions(WriteathonConfigStore.load(context))
        BridgePlatform.YUQUE -> YuqueConfigStore.load(context).cachedRepos.map { it.id to it.name }
        BridgePlatform.GET_NOTE -> {
            val topics = GetNoteConfigStore.load(context).cachedTopics
                .filterNot { it.topicId == GetNoteConfig.ALL_NOTES_TOPIC_ID }
                .map { it.topicId to it.name }
            listOf(GetNoteConfig.ALL_NOTES_TOPIC_ID to "全部笔记") + topics
        }
        BridgePlatform.XINZHI ->
            listOf(XinzhiSyncService.DEFAULT_CONTAINER_SENTINEL to "全部笔记 / 暂存箱") +
                XinzhiConfigStore.load(context).cachedContainers.map { it.id to it.title }
        BridgePlatform.OBSIDIAN -> {
            val list = ObsidianConfigStore.load(context).cachedFolders.map { it.relativePath to it.displayName }
            if (list.any { it.first == ObsidianSyncService.ROOT_FOLDER_SENTINEL }) list
            else listOf(ObsidianSyncService.ROOT_FOLDER_SENTINEL to "仓库根目录") + list
        }
        BridgePlatform.ATOMD -> {
            val list = AtomdConfigStore.load(context).cachedFolders.map { it.relativePath to it.displayName }
            if (list.any { it.first == AtomdSyncService.ROOT_FOLDER_SENTINEL }) list
            else listOf(AtomdSyncService.ROOT_FOLDER_SENTINEL to "仓库根目录") + list
        }
        BridgePlatform.SIYUAN -> SiyuanConfigStore.load(context).cachedNotebooks.filterNot { it.closed }.map { it.id to it.name }
        BridgePlatform.IMA ->
            listOf(ImaSyncService.ALL_NOTES_SENTINEL to "默认笔记本（全部）") +
                ImaConfigStore.load(context).cachedNotebooks.map { it.folderId to it.name }
        BridgePlatform.YINXIANG ->
            listOf(YinxiangSyncService.ALL_NOTEBOOKS_SENTINEL to "默认笔记本（全部）") +
                YinxiangConfigStore.load(context).cachedNotebooks.map { it.guid to it.name }
        BridgePlatform.IDEASHELL ->
            listOf(
                IdeashellSyncService.ALL_NOTES_SENTINEL to "全部笔记",
                IdeashellSyncService.UNFILED_SENTINEL to "未归档（默认）",
            ) + IdeashellConfigStore.load(context).cachedFolders.map { it.folderId to it.name }
        BridgePlatform.SNAPNOTE ->
            listOf(SnapNoteSyncService.ALL_NOTES_SENTINEL to "全部笔记") +
                SnapNoteConfigStore.load(context).cachedTags.map { it.fullPath to it.fullPath }
        BridgePlatform.ORCA ->
            listOf(OrcaSyncService.ALL_NOTES_SENTINEL to "全部页面") +
                OrcaConfigStore.load(context).cachedTags.map { it.name to "#${it.name}" }
        BridgePlatform.WPS_NOTE ->
            WpsNoteSyncService.availableSpaceOptions(WpsNoteConfigStore.load(context))
        BridgePlatform.YIMU_NOTE ->
            YimuNoteSyncService.availableSpaceOptions(YimuNoteConfigStore.load(context))
        BridgePlatform.HUADAI ->
            HuadaiSyncService.availableSpaceOptions(HuadaiConfigStore.load(context))
        BridgePlatform.ONENOTE ->
            OneNoteSyncService.availableSpaceOptions(OneNoteConfigStore.load(context))
        BridgePlatform.GOOGLE_KEEP ->
            GoogleKeepSyncService.availableSpaceOptions()
        BridgePlatform.TENCENT_DOCS ->
            TencentDocsSyncService.availableSpaceOptions(TencentDocsConfigStore.load(context))
        BridgePlatform.KDOCS ->
            KDocsSyncService.availableSpaceOptions(KDocsConfigStore.load(context))
        BridgePlatform.FLOWUS ->
            FlowUsSyncService.availableSpaceOptions(FlowUsConfigStore.load(context))
        BridgePlatform.MEMOS ->
            MemosSyncService.availableSpaceOptions(MemosConfigStore.load(context))
        BridgePlatform.EDGEEVER ->
            EdgeEverSyncService.availableSpaceOptions(EdgeEverConfigStore.load(context))
        BridgePlatform.LINKO ->
            LinkoSyncService.availableSpaceOptions(LinkoConfigStore.load(context))
        BridgePlatform.YOUDAO ->
            YoudaoSyncService.availableSpaceOptions(YoudaoConfigStore.load(context))
        BridgePlatform.MUSES ->
            MusesSyncService.availableSpaceOptions(MusesConfigStore.load(context))
        BridgePlatform.WORKFLOWY ->
            WorkflowySyncService.availableSpaceOptions(WorkflowyConfigStore.load(context))
        BridgePlatform.NOTION -> listOf("NOTION_ROOT" to "Notion 总页面（按卡片盒分库）")
        BridgePlatform.FLOMO -> listOf("FLOMO_WEBHOOK" to "Flomo API 通道")
        BridgePlatform.SEEDS -> listOf("SEEDS_WEBHOOK" to "Seeds API 通道")
        BridgePlatform.CATNOTE -> listOf("CATNOTE_WEBHOOK" to "CatNote API 通道")
        BridgePlatform.INBOX -> listOf("INBOX_API" to "inBox 笔记 API 通道")
        BridgePlatform.READWISE -> listOf("READWISE_ALL" to "Readwise 全部高亮")
        BridgePlatform.WEREAD -> listOf("WEREAD_ALL" to "微信读书划线与高亮")
    }

    /**
     * 执行单条桥接规则。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        settings: AppSettings,
        rule: BridgeRule,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<BridgeRunReport> = withContext(Dispatchers.IO) {
        runCatching {
            validateRule(rule)?.let { error(it) }
            require(isPlatformConfigured(context, settings, rule.platformA)) {
                "请先在生态互联中完成「${rule.platformA.displayName}」的配置"
            }
            require(isPlatformConfigured(context, settings, rule.platformB)) {
                "请先在生态互联中完成「${rule.platformB.displayName}」的配置"
            }

            val spaceAId = normalizeSpaceId(rule.platformA, rule.spaceAId)
            val spaceBId = normalizeSpaceId(rule.platformB, rule.spaceBId)

            onProgress(0.05f, "正在准备桥接中转卡片盒…")
            val hubBox = ensureBridgeHubBox(repository, rule)
            val cfg = BridgeConfigStore.load(context)
            val pushedKeys = cfg.pushedExternalKeys.toMutableSet()

            var pulledA = 0
            var pulledB = 0
            var pushedA = 0
            var pushedB = 0
            var skipped = 0

            when (rule.direction) {
                BridgeDirection.A_TO_B -> {
                    onProgress(0.12f, "步骤 1/2：从 ${rule.platformA.displayName} 拉取到中转盒「${hubBox.name}」…")
                    val r1 = pullFromPlatform(context, repository, settings, rule.platformA, spaceAId, rule.spaceAName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.12f + p * 0.36f, m)
                    }
                    val stagedA = stageMappedNotesToHubBox(context, repository, rule.platformA, spaceAId, hubBox, rule.tagFilter)
                    pulledA += r1.pulledNew + r1.pulledUpdated + stagedA
                    skipped += (r1.skipped - stagedA).coerceAtLeast(0)

                    onProgress(0.54f, "步骤 2/2：从中转盒「${hubBox.name}」推送至 ${rule.platformB.displayName}…")
                    val r2 = pushToPlatform(context, repository, settings, rule.platformB, spaceBId, rule.spaceBName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.54f + p * 0.38f, m)
                    }
                    pushedB += r2.pushedNew + r2.pushedUpdated
                    skipped += r2.skipped
                }

                BridgeDirection.B_TO_A -> {
                    onProgress(0.12f, "步骤 1/2：从 ${rule.platformB.displayName} 拉取到中转盒「${hubBox.name}」…")
                    val r1 = pullFromPlatform(context, repository, settings, rule.platformB, spaceBId, rule.spaceBName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.12f + p * 0.36f, m)
                    }
                    val stagedB = stageMappedNotesToHubBox(context, repository, rule.platformB, spaceBId, hubBox, rule.tagFilter)
                    pulledB += r1.pulledNew + r1.pulledUpdated + stagedB
                    skipped += (r1.skipped - stagedB).coerceAtLeast(0)

                    onProgress(0.54f, "步骤 2/2：从中转盒「${hubBox.name}」推送至 ${rule.platformA.displayName}…")
                    val r2 = pushToPlatform(context, repository, settings, rule.platformA, spaceAId, rule.spaceAName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.54f + p * 0.38f, m)
                    }
                    pushedA += r2.pushedNew + r2.pushedUpdated
                    skipped += r2.skipped
                }

                BridgeDirection.BIDIRECTIONAL -> {
                    onProgress(0.08f, "步骤 1/4：从 ${rule.platformA.displayName} 拉取…")
                    val rA = pullFromPlatform(context, repository, settings, rule.platformA, spaceAId, rule.spaceAName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.08f + p * 0.20f, m)
                    }
                    val stagedA = stageMappedNotesToHubBox(context, repository, rule.platformA, spaceAId, hubBox, rule.tagFilter)
                    pulledA += rA.pulledNew + rA.pulledUpdated + stagedA
                    skipped += (rA.skipped - stagedA).coerceAtLeast(0)

                    onProgress(0.30f, "步骤 2/4：从 ${rule.platformB.displayName} 拉取…")
                    val rB = pullFromPlatform(context, repository, settings, rule.platformB, spaceBId, rule.spaceBName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.30f + p * 0.20f, m)
                    }
                    val stagedB = stageMappedNotesToHubBox(context, repository, rule.platformB, spaceBId, hubBox, rule.tagFilter)
                    pulledB += rB.pulledNew + rB.pulledUpdated + stagedB
                    skipped += (rB.skipped - stagedB).coerceAtLeast(0)

                    onProgress(0.54f, "步骤 3/4：推送至 ${rule.platformB.displayName}…")
                    val pB = pushToPlatform(context, repository, settings, rule.platformB, spaceBId, rule.spaceBName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.54f + p * 0.18f, m)
                    }
                    pushedB += pB.pushedNew + pB.pushedUpdated
                    skipped += pB.skipped

                    onProgress(0.74f, "步骤 4/4：推送至 ${rule.platformA.displayName}…")
                    val pA = pushToPlatform(context, repository, settings, rule.platformA, spaceAId, rule.spaceAName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.74f + p * 0.18f, m)
                    }
                    pushedA += pA.pushedNew + pA.pushedUpdated
                    skipped += pA.skipped
                }
            }

            var cleanedUp = false
            if (rule.autoCleanupHubBox) {
                onProgress(0.95f, "正在自动清理中转卡片盒「${hubBox.name}」及盒内临时笔记…")
                cleanedUp = cleanupHubBox(context, repository, hubBox, rule.platformA, rule.platformB)
            }

            val report = BridgeRunReport(
                pulledFromA = pulledA,
                pulledFromB = pulledB,
                pushedToA = pushedA,
                pushedToB = pushedB,
                skipped = skipped,
                cleanedUpHubBox = cleanedUp,
            )
            val statusText = report.summary(rule.platformA.displayName, rule.platformB.displayName)
            val latest = BridgeConfigStore.load(context)
            val now = System.currentTimeMillis()
            val updatedRules = latest.rules.map { r ->
                if (r.id == rule.id) {
                    r.copy(
                        spaceAId = spaceAId,
                        spaceBId = spaceBId,
                        bridgeBoxId = if (cleanedUp) "" else hubBox.id,
                        bridgeBoxName = if (cleanedUp && r.bridgeBoxId.isBlank()) "" else hubBox.name,
                        lastRunAt = now,
                        lastStatus = statusText,
                    )
                } else r
            }
            BridgeConfigStore.save(
                context,
                latest.copy(
                    rules = updatedRules,
                    pushedExternalKeys = pushedKeys,
                    lastSyncAt = now,
                ),
            )
            onProgress(1.0f, statusText)
            report
        }
    }

    /**
     * 若源平台的笔记此前已通过普通同步落盘在想记其他卡片盒中，普通 pull 会因映射命中/全局去重而跳过；
     * 此处将这些已映射笔记的副本补全至中转盒，确保目标平台能完整收到源平台内容。
     */
    private suspend fun stageMappedNotesToHubBox(
        context: Context,
        repository: NoteRepository,
        sourcePlatform: BridgePlatform,
        normalizedSpaceId: String,
        hubBox: NoteBox,
        tagFilter: String,
    ): Int {
        val mappings = getPlatformMappings(context, sourcePlatform)
            .filter { normalizeSpaceId(sourcePlatform, it.remoteSpaceId) == normalizedSpaceId }
        if (mappings.isEmpty()) return 0

        val allNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
        val noteById = allNotes.associateBy { it.id }
        val hubFingerprints = HashSet<String>()
        allNotes.filter { it.boxId == hubBox.id }.forEach { n ->
            val md = repository.loadContent(n).ifBlank { n.body }.trim()
            val title = SearchText.displayTitle(n)
            hubFingerprints += SyncDeduplicator.fingerprint(title, md)
        }

        var staged = 0
        for (m in mappings) {
            val src = noteById[m.localNoteId] ?: continue
            if (src.boxId == hubBox.id) continue
            val tags = repository.getTagsForNote(src.id).map { it.path }
            if (tagFilter.isNotBlank() && tags.none { it.equals(tagFilter, ignoreCase = true) }) {
                continue
            }
            val md = repository.loadContent(src).ifBlank { src.body }.trim()
            val title = SearchText.displayTitle(src).ifBlank { "想记笔记" }
            if (md.isBlank() && src.title.isBlank()) continue
            val fp = SyncDeduplicator.fingerprint(title, md)
            if (!hubFingerprints.add(fp)) continue

            val created = repository.createBlank()
            repository.assignNoteToBox(created.id, hubBox.id)
            val saved = repository.saveMarkdown(created.id, title, md) ?: created
            tags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
            staged += 1
        }
        return staged
    }

    private fun getPlatformMappings(context: Context, platform: BridgePlatform): List<ExternalNoteMapping> = when (platform) {
        BridgePlatform.YUQUE -> YuqueConfigStore.load(context).mappings
        BridgePlatform.GET_NOTE -> GetNoteConfigStore.load(context).mappings
        BridgePlatform.XINZHI -> XinzhiConfigStore.load(context).mappings
        BridgePlatform.OBSIDIAN -> ObsidianConfigStore.load(context).mappings
        BridgePlatform.ATOMD -> AtomdConfigStore.load(context).mappings
        BridgePlatform.SIYUAN -> SiyuanConfigStore.load(context).mappings
        BridgePlatform.IMA -> ImaConfigStore.load(context).mappings
        BridgePlatform.YINXIANG -> YinxiangConfigStore.load(context).mappings
        BridgePlatform.IDEASHELL -> IdeashellConfigStore.load(context).mappings
        BridgePlatform.SNAPNOTE -> SnapNoteConfigStore.load(context).mappings
        BridgePlatform.ORCA -> OrcaConfigStore.load(context).mappings
        BridgePlatform.WPS_NOTE -> WpsNoteConfigStore.load(context).mappings
        BridgePlatform.YIMU_NOTE -> YimuNoteConfigStore.load(context).mappings
        BridgePlatform.HUADAI -> HuadaiConfigStore.load(context).mappings
        BridgePlatform.ONENOTE -> OneNoteConfigStore.load(context).mappings
        BridgePlatform.GOOGLE_KEEP -> GoogleKeepConfigStore.load(context).mappings
        BridgePlatform.TENCENT_DOCS -> TencentDocsConfigStore.load(context).mappings
        BridgePlatform.KDOCS -> KDocsConfigStore.load(context).mappings
        BridgePlatform.FLOWUS -> FlowUsConfigStore.load(context).mappings
        BridgePlatform.MEMOS -> MemosConfigStore.load(context).mappings
        BridgePlatform.EDGEEVER -> EdgeEverConfigStore.load(context).mappings
        BridgePlatform.LINKO -> LinkoConfigStore.load(context).mappings
        BridgePlatform.YOUDAO -> YoudaoConfigStore.load(context).mappings
        BridgePlatform.MUSES -> MusesConfigStore.load(context).mappings
        BridgePlatform.WORKFLOWY -> WorkflowyConfigStore.load(context).mappings
        BridgePlatform.NOTION -> NotionConfigStore.load(context).mappings
        else -> emptyList()
    }

    private suspend fun cleanupHubBox(
        context: Context,
        repository: NoteRepository,
        hubBox: NoteBox,
        platformA: BridgePlatform,
        platformB: BridgePlatform,
    ): Boolean {
        val hubNotes = repository.getAllNotes().filter { it.boxId == hubBox.id }
        val deletedIds = hubNotes.map { it.id }.toSet()
        hubNotes.forEach { n ->
            runCatching { repository.deleteNote(n.id, recordTombstone = false) }
        }
        if (deletedIds.isNotEmpty()) {
            pruneMappingsForDeletedNotes(context, platformA, deletedIds)
            if (platformB != platformA) {
                pruneMappingsForDeletedNotes(context, platformB, deletedIds)
            }
        }
        return if (hubBox.id != NoteBox.DEFAULT_ID) {
            runCatching { repository.deleteBox(hubBox.id) }.getOrDefault(false)
        } else {
            deletedIds.isNotEmpty()
        }
    }

    private fun pruneMappingsForDeletedNotes(
        context: Context,
        platform: BridgePlatform,
        deletedNoteIds: Set<String>,
    ) {
        when (platform) {
            BridgePlatform.YUQUE -> {
                val c = YuqueConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) YuqueConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.GET_NOTE -> {
                val c = GetNoteConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) GetNoteConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.XINZHI -> {
                val c = XinzhiConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) XinzhiConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.OBSIDIAN -> {
                val c = ObsidianConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) ObsidianConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.ATOMD -> {
                val c = AtomdConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) AtomdConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.SIYUAN -> {
                val c = SiyuanConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) SiyuanConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.IMA -> {
                val c = ImaConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) ImaConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.YINXIANG -> {
                val c = YinxiangConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) YinxiangConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.IDEASHELL -> {
                val c = IdeashellConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) IdeashellConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.SNAPNOTE -> {
                val c = SnapNoteConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) SnapNoteConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.ORCA -> {
                val c = OrcaConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) OrcaConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.WPS_NOTE -> {
                val c = WpsNoteConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) WpsNoteConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.YIMU_NOTE -> {
                val c = YimuNoteConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) YimuNoteConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.HUADAI -> {
                val c = HuadaiConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) HuadaiConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.ONENOTE -> {
                val c = OneNoteConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) OneNoteConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.GOOGLE_KEEP -> {
                val c = GoogleKeepConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) GoogleKeepConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.TENCENT_DOCS -> {
                val c = TencentDocsConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) TencentDocsConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.KDOCS -> {
                val c = KDocsConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) KDocsConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.FLOWUS -> {
                val c = FlowUsConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) FlowUsConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.MEMOS -> {
                val c = MemosConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) MemosConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.EDGEEVER -> {
                val c = EdgeEverConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) EdgeEverConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.LINKO -> {
                val c = LinkoConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) LinkoConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.YOUDAO -> {
                val c = YoudaoConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) YoudaoConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.MUSES -> {
                val c = MusesConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) MusesConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.WORKFLOWY -> {
                val c = WorkflowyConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) WorkflowyConfigStore.save(context, c.copy(mappings = filtered))
            }
            BridgePlatform.NOTION -> {
                val c = NotionConfigStore.load(context)
                val filtered = c.mappings.filterNot { it.localNoteId in deletedNoteIds }
                if (filtered.size != c.mappings.size) NotionConfigStore.save(context, c.copy(mappings = filtered))
            }
            else -> Unit
        }
    }

    private suspend fun ensureBridgeHubBox(repository: NoteRepository, rule: BridgeRule): NoteBox {
        val allBoxes = repository.getAllBoxes()
        if (rule.bridgeBoxId.isNotBlank()) {
            allBoxes.firstOrNull { it.id == rule.bridgeBoxId }?.let { return it }
        }
        val desiredName = rule.bridgeBoxName.trim().ifBlank {
            "桥接·${rule.platformA.displayName}${rule.direction.arrow}${rule.platformB.displayName}".take(24)
        }
        allBoxes.firstOrNull { it.name.equals(desiredName, ignoreCase = true) }?.let { return it }
        return repository.createBox(desiredName)
            ?: allBoxes.firstOrNull()
            ?: error("无法创建桥接中转卡片盒「$desiredName」")
    }

    private suspend fun pullFromPlatform(
        context: Context,
        repository: NoteRepository,
        settings: AppSettings,
        platform: BridgePlatform,
        spaceId: String,
        spaceName: String,
        hubBox: NoteBox,
        tagFilter: String,
        onProgress: (Float, String) -> Unit,
    ): ExternalSyncReport {
        val tempRule = ExternalSyncRule(
            id = "bridge_pull_${platform.id}_${hubBox.id}",
            name = "桥接拉取 ${platform.displayName}",
            remoteSpaceId = spaceId,
            remoteSpaceName = spaceName.ifBlank { platform.displayName },
            localBoxName = hubBox.name,
            direction = ExternalSyncDirection.PULL,
            tagFilter = tagFilter,
        )
        return when (platform) {
            BridgePlatform.DINOX -> {
                val token = DinoxTokenVault(context).load()
                    ?: error("尚未保存 Dinox Token，请先在生态互联中完成 Dinox 配置")
                val normSpace = DinoxSyncService.normalizeSpaceKey(spaceId)
                val boxNames = if (normSpace == DinoxSyncService.ALL_BOXES_SENTINEL) emptyList() else listOf(normSpace)
                onProgress(0.10f, "正在从 Dinox 拉取笔记…")
                val json = DinoxClient().listNotes(token, DinoxModels.listNotesBody(lastSyncIso = null, boxNames = boxNames))
                val parsed = DinoxModels.parseListNotes(json)
                val activeNotes = parsed.notes.filter { !it.isDel && it.noteId.isNotBlank() }
                val cleanTagFilter = tagFilter.trim().removePrefix("#")

                val hubNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == hubBox.id }
                val hubFingerprints = HashSet<String>()
                hubNotes.forEach { n ->
                    val md = repository.loadContent(n).ifBlank { n.body }.trim()
                    hubFingerprints += SyncDeduplicator.fingerprint(SearchText.displayTitle(n), md)
                }

                var pulled = 0
                var skip = 0
                activeNotes.forEachIndexed { idx, remote ->
                    if (cleanTagFilter.isNotBlank() && remote.tags.none { it.equals(cleanTagFilter, ignoreCase = true) }) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val title = remote.title.trim().ifBlank {
                        if (remote.parentNoteId != null) "Dinox 批注" else "Dinox 笔记"
                    }
                    val content = DinoxSyncService.stripLeadingTitle(title, remote.content).trim()
                    if (title.isBlank() && content.isBlank()) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val fp = SyncDeduplicator.fingerprint(title, content)
                    if (!hubFingerprints.add(fp)) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, hubBox.id)
                    val saved = repository.saveMarkdown(created.id, title, content) ?: created
                    remote.tags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
                    pulled += 1
                    onProgress(
                        0.15f + 0.80f * (idx + 1).toFloat() / activeNotes.size.coerceAtLeast(1),
                        "正在从 Dinox 拉取 (${idx + 1}/${activeNotes.size})",
                    )
                }
                ExternalSyncReport(pulledNew = pulled, skipped = skip)
            }
            BridgePlatform.WRITEATHON -> WriteathonSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YUQUE -> YuqueSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GET_NOTE -> GetNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.XINZHI -> XinzhiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.OBSIDIAN -> ObsidianSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ATOMD -> AtomdSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SIYUAN -> SiyuanSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IMA -> ImaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YINXIANG -> YinxiangSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IDEASHELL -> IdeashellSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SNAPNOTE -> SnapNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ORCA -> OrcaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.WPS_NOTE -> WpsNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YIMU_NOTE -> YimuNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.HUADAI -> HuadaiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ONENOTE -> OneNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GOOGLE_KEEP -> GoogleKeepSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.TENCENT_DOCS -> TencentDocsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.KDOCS -> KDocsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.FLOWUS -> FlowUsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.MEMOS -> MemosSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.EDGEEVER -> EdgeEverSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.LINKO -> LinkoSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YOUDAO -> YoudaoSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.READWISE -> {
                val boxMapJson = JSONObject().apply {
                    listOf("books", "articles", "tweets", "podcasts", "supplementals", "other").forEach { cat ->
                        put(cat, hubBox.id)
                    }
                }.toString()
                val res = ExternalReadingSyncService.syncReadwise(
                    token = settings.readwiseToken,
                    categoryBoxesJson = boxMapJson,
                    lastSyncAt = 0L,
                    fullSync = false,
                    repository = repository,
                    onProgress = { cur, tot, msg ->
                        onProgress(if (tot > 0) cur.toFloat() / tot else 0.5f, msg)
                    },
                ).getOrThrow()
                ExternalSyncReport(pulledNew = res.imported, skipped = res.skipped)
            }
            BridgePlatform.WEREAD -> {
                val res = ExternalReadingSyncService.syncWeRead(
                    apiKey = settings.wereadApiKey,
                    targetBoxId = hubBox.id,
                    lastSyncAt = 0L,
                    fullSync = false,
                    repository = repository,
                    onProgress = { cur, tot, msg ->
                        onProgress(if (tot > 0) cur.toFloat() / tot else 0.5f, msg)
                    },
                ).getOrThrow()
                ExternalSyncReport(pulledNew = res.imported, skipped = res.skipped)
            }
            BridgePlatform.NOTION, BridgePlatform.FLOMO, BridgePlatform.SEEDS, BridgePlatform.CATNOTE, BridgePlatform.INBOX, BridgePlatform.MUSES, BridgePlatform.WORKFLOWY ->
                error("${platform.displayName} 不支持拉取")
        }
    }

    private suspend fun pushToPlatform(
        context: Context,
        repository: NoteRepository,
        settings: AppSettings,
        platform: BridgePlatform,
        spaceId: String,
        spaceName: String,
        hubBox: NoteBox,
        tagFilter: String,
        pushedKeys: MutableSet<String>,
        onProgress: (Float, String) -> Unit,
    ): ExternalSyncReport {
        val tempRule = ExternalSyncRule(
            id = "bridge_push_${platform.id}_${hubBox.id}",
            name = "桥接推送 ${platform.displayName}",
            remoteSpaceId = spaceId,
            remoteSpaceName = spaceName.ifBlank { platform.displayName },
            localBoxName = hubBox.name,
            direction = ExternalSyncDirection.PUSH,
            tagFilter = tagFilter,
        )
        return when (platform) {
            BridgePlatform.DINOX -> {
                val token = DinoxTokenVault(context).load()
                    ?: error("尚未保存 Dinox Token，请先在生态互联中完成 Dinox 配置")
                val normSpace = DinoxSyncService.normalizeSpaceKey(spaceId)
                val targetBoxes = if (normSpace == DinoxSyncService.ALL_BOXES_SENTINEL) emptyList() else listOf(normSpace)
                val client = DinoxClient()

                // 先拉取目标卡片盒已有笔记指纹，防止重复推送或双向桥接回环
                val remoteFingerprints = HashSet<String>()
                runCatching {
                    val existingJson = client.listNotes(token, DinoxModels.listNotesBody(lastSyncIso = null, boxNames = targetBoxes))
                    DinoxModels.parseListNotes(existingJson).notes
                        .filter { !it.isDel }
                        .forEach { r ->
                            val t = r.title.trim().ifBlank { if (r.parentNoteId != null) "Dinox 批注" else "Dinox 笔记" }
                            val c = DinoxSyncService.stripLeadingTitle(t, r.content).trim()
                            remoteFingerprints += SyncDeduplicator.fingerprint(t, c)
                        }
                }

                val allNotes = repository.getAllNotes()
                val titleMap = allNotes.associate { it.id to SearchText.displayTitle(it) }
                val cleanTagFilter = tagFilter.trim().removePrefix("#")
                val boxNotes = allNotes
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == hubBox.id }
                val filtered = if (cleanTagFilter.isBlank()) boxNotes else boxNotes.filter { n ->
                    repository.getTagsForNote(n.id).any { it.path.equals(cleanTagFilter, ignoreCase = true) }
                }

                var pushed = 0
                var skip = 0
                filtered.forEachIndexed { idx, note ->
                    val content = NoteLinkCodec.renderPlain(
                        SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note)),
                        resolveTitle = { titleMap[it] },
                        missingLabel = "笔记链接",
                    ).trim()
                    val title = SearchText.displayTitle(note).take(120)
                    if (title.isBlank() && content.isBlank()) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val fp = SyncDeduplicator.fingerprint(title, content)
                    val dedupKey = "dinox:$normSpace:$fp"
                    if (fp in remoteFingerprints || dedupKey in pushedKeys) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val tagPaths = repository.getTagsForNote(note.id).map { it.path }
                    val body = DinoxModels.textInputBody(
                        content = content,
                        title = title,
                        tags = tagPaths,
                        zettelBoxNames = targetBoxes,
                        createdAtIso = DinoxModels.isoFromEpochMs(note.createdAt),
                    )
                    client.createNote(token, body)
                    remoteFingerprints += fp
                    pushedKeys += dedupKey
                    pushed += 1
                    delay(100L)
                    onProgress(
                        (idx + 1).toFloat() / filtered.size.coerceAtLeast(1),
                        "正在推送至 Dinox (${idx + 1}/${filtered.size})",
                    )
                }
                ExternalSyncReport(pushedNew = pushed, skipped = skip)
            }
            BridgePlatform.WRITEATHON -> WriteathonSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YUQUE -> YuqueSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GET_NOTE -> GetNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.XINZHI -> XinzhiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.OBSIDIAN -> ObsidianSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ATOMD -> AtomdSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SIYUAN -> SiyuanSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IMA -> ImaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YINXIANG -> YinxiangSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IDEASHELL -> IdeashellSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SNAPNOTE -> SnapNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ORCA -> OrcaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.WPS_NOTE -> WpsNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YIMU_NOTE -> YimuNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.HUADAI -> HuadaiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ONENOTE -> OneNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GOOGLE_KEEP -> GoogleKeepSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.TENCENT_DOCS -> TencentDocsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.KDOCS -> KDocsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.FLOWUS -> FlowUsSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.MEMOS -> MemosSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.EDGEEVER -> EdgeEverSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.LINKO -> LinkoSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YOUDAO -> YoudaoSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.MUSES -> MusesSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.WORKFLOWY -> WorkflowySyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.NOTION -> {
                val rep = NotionSyncService.syncToNotion(
                    context = context,
                    repository = repository,
                    sourceBoxId = hubBox.id,
                    skipUnchanged = true,
                    onProgress = onProgress,
                ).getOrThrow()
                ExternalSyncReport(pushedNew = rep.createdNotes, pushedUpdated = rep.updatedNotes, skipped = rep.skippedNotes)
            }
            BridgePlatform.FLOMO, BridgePlatform.SEEDS, BridgePlatform.CATNOTE, BridgePlatform.INBOX -> {
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == hubBox.id }
                val filtered = if (tagFilter.isBlank()) boxNotes else boxNotes.filter { n ->
                    repository.getTagsForNote(n.id).any { it.path.equals(tagFilter, ignoreCase = true) }
                }
                var pushed = 0
                var skip = 0
                filtered.forEachIndexed { idx, note ->
                    val dedupKey = "${platform.id}:${note.id}:${note.updatedAt}"
                    if (dedupKey in pushedKeys) {
                        skip += 1
                        return@forEachIndexed
                    }
                    val tags = repository.getTagsForNote(note.id)
                    val fullMd = repository.loadContent(note).ifBlank { note.body }
                    val noteWithBody = note.copy(body = fullMd)
                    when (platform) {
                        BridgePlatform.FLOMO -> ExternalReadingSyncService.sendNoteToFlomo(settings.flomoWebhookUrl, noteWithBody, tags).getOrThrow()
                        BridgePlatform.SEEDS -> ExternalReadingSyncService.sendNoteToSeeds(SeedsConfigStore.load(context), noteWithBody, tags).getOrThrow()
                        BridgePlatform.CATNOTE -> ExternalReadingSyncService.sendNoteToCatNote(CatNoteConfigStore.load(context), noteWithBody, tags).getOrThrow()
                        else -> {
                            val md = SyncImageResolver.expandGalleryBlocksToMarkdown(fullMd)
                            InboxNoteService.sendNote(context, note, md, tags).getOrThrow()
                        }
                    }
                    pushedKeys += dedupKey
                    pushed += 1
                    delay(120L)
                    onProgress((idx + 1).toFloat() / filtered.size.coerceAtLeast(1), "正在推送至 ${platform.displayName} (${idx + 1}/${filtered.size})")
                }
                ExternalSyncReport(pushedNew = pushed, skipped = skip)
            }
            BridgePlatform.READWISE, BridgePlatform.WEREAD ->
                error("${platform.displayName} 不支持推送")
        }
    }
}
