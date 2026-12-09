package com.davidzhu.wantnote.sync

import android.content.Context
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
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
 * 0.39.3：生态互联「桥接互联」——支持任意 A 平台与 B 平台通过想记中转卡片盒实现单向或双向互通。
 *
 * 工作原理：
 * - 单向 A → B：先从 A 平台拉取到中转卡片盒（自动去重），再将中转卡片盒推送至 B 平台（自动去重）。
 * - 单向 B → A：先从 B 平台拉取到中转卡片盒，再推送至 A 平台。
 * - 双向 A ↔ B：先拉取 A → 中转盒、再拉取 B → 中转盒，最后分别推送 中转盒 → B 与 中转盒 → A，
 *   全链路复用各平台 [SyncDeduplicator] 与映射表，避免重复导入或回环写入。
 */
enum class BridgePlatform(
    val id: String,
    val displayName: String,
    val canPull: Boolean,
    val canPush: Boolean,
    val spaceLabel: String,
) {
    YUQUE("yuque", "语雀", true, true, "知识库"),
    GET_NOTE("get_note", "得到大脑（Get 笔记）", true, true, "知识库"),
    XINZHI("xinzhi", "新枝", true, true, "专辑"),
    OBSIDIAN("obsidian", "Obsidian", true, true, "仓库目录"),
    ATOMD("atomd", "Atomd", true, true, "仓库目录"),
    SIYUAN("siyuan", "思源笔记", true, true, "笔记本"),
    IMA("ima", "腾讯 IMA", true, true, "笔记本"),
    YINXIANG("yinxiang", "印象笔记", true, true, "笔记本"),
    IDEASHELL("ideashell", "闪念贝壳", true, true, "文件夹"),
    NOTION("notion", "Notion", false, true, "总页面数据库"),
    FLOMO("flomo", "Flomo", false, true, "API 通道"),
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
) {
    fun summary(platformA: String, platformB: String): String = buildString {
        append("桥接完成：")
        val parts = mutableListOf<String>()
        if (pulledFromA > 0) parts += "从 $platformA 拉取 $pulledFromA"
        if (pulledFromB > 0) parts += "从 $platformB 拉取 $pulledFromB"
        if (pushedToB > 0) parts += "推送至 $platformB $pushedToB"
        if (pushedToA > 0) parts += "推送至 $platformA $pushedToA"
        if (parts.isEmpty()) append("无新增变更") else append(parts.joinToString("，"))
        if (skipped > 0) append("（跳过 $skipped）")
    }
}

object BridgeSyncService {

    /**
     * 校验桥接规则的方向与平台读写能力是否兼容，返回 null 表示合法，否则返回中文错误提示。
     */
    fun validateRule(rule: BridgeRule): String? {
        if (rule.platformA == rule.platformB && rule.spaceAId == rule.spaceBId) {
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
        BridgePlatform.YUQUE -> YuqueConfigStore.load(context).isConfigured()
        BridgePlatform.GET_NOTE -> GetNoteConfigStore.load(context).isConfigured()
        BridgePlatform.XINZHI -> XinzhiConfigStore.load(context).isConfigured()
        BridgePlatform.OBSIDIAN -> ObsidianConfigStore.load(context).isConfigured()
        BridgePlatform.ATOMD -> AtomdConfigStore.load(context).isConfigured()
        BridgePlatform.SIYUAN -> SiyuanConfigStore.load(context).isConfigured()
        BridgePlatform.IMA -> ImaConfigStore.load(context).isConfigured()
        BridgePlatform.YINXIANG -> YinxiangConfigStore.load(context).isConfigured()
        BridgePlatform.IDEASHELL -> IdeashellConfigStore.load(context).isConfigured()
        BridgePlatform.NOTION -> NotionConfigStore.load(context).isConfigured()
        BridgePlatform.FLOMO -> settings.flomoWebhookUrl.isNotBlank()
        BridgePlatform.INBOX -> InboxConfigStore.load(context).isConfigured()
        BridgePlatform.READWISE -> settings.readwiseToken.isNotBlank()
        BridgePlatform.WEREAD -> settings.wereadApiKey.isNotBlank()
    }

    /**
     * 读取某平台当前缓存的可选空间列表 (spaceId to displayName)。
     */
    fun getCachedSpaces(context: Context, platform: BridgePlatform): List<Pair<String, String>> = when (platform) {
        BridgePlatform.YUQUE -> YuqueConfigStore.load(context).cachedRepos.map { it.id to it.name }
        BridgePlatform.GET_NOTE -> listOf("ALL" to "全部笔记") + GetNoteConfigStore.load(context).cachedTopics.map { it.topicId to it.name }
        BridgePlatform.XINZHI -> listOf("ALL" to "全部笔记 / 暂存箱") + XinzhiConfigStore.load(context).cachedContainers.map { it.id to it.title }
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
        BridgePlatform.IMA -> listOf("DEFAULT" to "默认笔记本") + ImaConfigStore.load(context).cachedNotebooks.map { it.folderId to it.name }
        BridgePlatform.YINXIANG -> listOf("DEFAULT" to "默认笔记本") + YinxiangConfigStore.load(context).cachedNotebooks.map { it.guid to it.name }
        BridgePlatform.IDEASHELL -> listOf("UNFILED" to "未归档（默认）") + IdeashellConfigStore.load(context).cachedFolders.map { it.folderId to it.name }
        BridgePlatform.NOTION -> listOf("NOTION_ROOT" to "Notion 总页面（按卡片盒分库）")
        BridgePlatform.FLOMO -> listOf("FLOMO_WEBHOOK" to "Flomo API 通道")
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
                    onProgress(0.15f, "步骤 1/2：从 ${rule.platformA.displayName} 拉取到中转盒「${hubBox.name}」…")
                    val r1 = pullFromPlatform(context, repository, settings, rule.platformA, rule.spaceAId, rule.spaceAName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.15f + p * 0.40f, m)
                    }
                    pulledA += r1.pulledNew + r1.pulledUpdated
                    skipped += r1.skipped

                    onProgress(0.58f, "步骤 2/2：从中转盒「${hubBox.name}」推送至 ${rule.platformB.displayName}…")
                    val r2 = pushToPlatform(context, repository, settings, rule.platformB, rule.spaceBId, rule.spaceBName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.58f + p * 0.38f, m)
                    }
                    pushedB += r2.pushedNew + r2.pushedUpdated
                    skipped += r2.skipped
                }

                BridgeDirection.B_TO_A -> {
                    onProgress(0.15f, "步骤 1/2：从 ${rule.platformB.displayName} 拉取到中转盒「${hubBox.name}」…")
                    val r1 = pullFromPlatform(context, repository, settings, rule.platformB, rule.spaceBId, rule.spaceBName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.15f + p * 0.40f, m)
                    }
                    pulledB += r1.pulledNew + r1.pulledUpdated
                    skipped += r1.skipped

                    onProgress(0.58f, "步骤 2/2：从中转盒「${hubBox.name}」推送至 ${rule.platformA.displayName}…")
                    val r2 = pushToPlatform(context, repository, settings, rule.platformA, rule.spaceAId, rule.spaceAName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.58f + p * 0.38f, m)
                    }
                    pushedA += r2.pushedNew + r2.pushedUpdated
                    skipped += r2.skipped
                }

                BridgeDirection.BIDIRECTIONAL -> {
                    onProgress(0.10f, "步骤 1/4：从 ${rule.platformA.displayName} 拉取…")
                    val rA = pullFromPlatform(context, repository, settings, rule.platformA, rule.spaceAId, rule.spaceAName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.10f + p * 0.22f, m)
                    }
                    pulledA += rA.pulledNew + rA.pulledUpdated
                    skipped += rA.skipped

                    onProgress(0.34f, "步骤 2/4：从 ${rule.platformB.displayName} 拉取…")
                    val rB = pullFromPlatform(context, repository, settings, rule.platformB, rule.spaceBId, rule.spaceBName, hubBox, rule.tagFilter) { p, m ->
                        onProgress(0.34f + p * 0.22f, m)
                    }
                    pulledB += rB.pulledNew + rB.pulledUpdated
                    skipped += rB.skipped

                    onProgress(0.58f, "步骤 3/4：推送至 ${rule.platformB.displayName}…")
                    val pB = pushToPlatform(context, repository, settings, rule.platformB, rule.spaceBId, rule.spaceBName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.58f + p * 0.19f, m)
                    }
                    pushedB += pB.pushedNew + pB.pushedUpdated
                    skipped += pB.skipped

                    onProgress(0.79f, "步骤 4/4：推送至 ${rule.platformA.displayName}…")
                    val pA = pushToPlatform(context, repository, settings, rule.platformA, rule.spaceAId, rule.spaceAName, hubBox, rule.tagFilter, pushedKeys) { p, m ->
                        onProgress(0.79f + p * 0.19f, m)
                    }
                    pushedA += pA.pushedNew + pA.pushedUpdated
                    skipped += pA.skipped
                }
            }

            val report = BridgeRunReport(
                pulledFromA = pulledA,
                pulledFromB = pulledB,
                pushedToA = pushedA,
                pushedToB = pushedB,
                skipped = skipped,
            )
            val statusText = report.summary(rule.platformA.displayName, rule.platformB.displayName)
            val latest = BridgeConfigStore.load(context)
            val now = System.currentTimeMillis()
            val updatedRules = latest.rules.map { r ->
                if (r.id == rule.id) {
                    r.copy(
                        bridgeBoxId = hubBox.id,
                        bridgeBoxName = hubBox.name,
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

    private suspend fun ensureBridgeHubBox(repository: NoteRepository, rule: BridgeRule): NoteBox {
        val allBoxes = repository.getAllBoxes()
        if (rule.bridgeBoxId.isNotBlank()) {
            allBoxes.firstOrNull { it.id == rule.bridgeBoxId }?.let { return it }
        }
        val desiredName = rule.bridgeBoxName.trim().ifBlank {
            "桥接·${rule.platformA.displayName}↔${rule.platformB.displayName}".take(24)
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
            BridgePlatform.YUQUE -> YuqueSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GET_NOTE -> GetNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.XINZHI -> XinzhiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.OBSIDIAN -> ObsidianSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ATOMD -> AtomdSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SIYUAN -> SiyuanSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IMA -> ImaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YINXIANG -> YinxiangSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IDEASHELL -> IdeashellSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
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
            BridgePlatform.NOTION, BridgePlatform.FLOMO, BridgePlatform.INBOX ->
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
            BridgePlatform.YUQUE -> YuqueSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.GET_NOTE -> GetNoteSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.XINZHI -> XinzhiSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.OBSIDIAN -> ObsidianSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.ATOMD -> AtomdSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.SIYUAN -> SiyuanSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IMA -> ImaSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.YINXIANG -> YinxiangSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
            BridgePlatform.IDEASHELL -> IdeashellSyncService.runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress).getOrThrow()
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
            BridgePlatform.FLOMO, BridgePlatform.INBOX -> {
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
                    if (platform == BridgePlatform.FLOMO) {
                        ExternalReadingSyncService.sendNoteToFlomo(settings.flomoWebhookUrl, note, tags).getOrThrow()
                    } else {
                        val md = repository.loadContent(note)
                        InboxNoteService.sendNote(context, note, md, tags).getOrThrow()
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
