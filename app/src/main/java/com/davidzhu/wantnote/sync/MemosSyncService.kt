package com.davidzhu.wantnote.sync

import android.content.Context
import android.content.SharedPreferences
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 0.43.5：生态互联 → Memos（usememos/memos）双向同步与桥接集成。
 *
 * 兼容 Memos API v1（v0.22+：`/api/v1/memos` + `Authorization: Bearer <token>`）
 * 及早期版本（`/api/v1/memo`）回退，支持单向拉取、双向同步规则、单笔记发送与跨平台桥接。
 */
data class MemosTagItem(
    val name: String,
)

data class MemosConfig(
    val serverUrl: String = "",
    val accessToken: String = "",
    val defaultVisibility: String = "PRIVATE",
    val username: String = "",
    val cachedTags: List<MemosTagItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = serverUrl.isNotBlank() && accessToken.isNotBlank()

    fun resolvedBaseUrl(): String = MemosSyncService.normalizeServerUrl(serverUrl)

    companion object {
        const val DOCS_URL = "https://github.com/usememos/memos"
    }
}

object MemosConfigStore {
    private const val PREFS = "wantnote_memos_sync"
    private const val KEY_JSON = "config_json"

    @Volatile
    private var stateFlow: MutableStateFlow<MemosConfig>? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun observe(context: Context): StateFlow<MemosConfig> {
        val existing = stateFlow
        if (existing != null) return existing.asStateFlow()
        return synchronized(this) {
            stateFlow ?: MutableStateFlow(load(context)).also { stateFlow = it }
        }.asStateFlow()
    }

    fun load(context: Context): MemosConfig {
        val raw = prefs(context).getString(KEY_JSON, null).orEmpty()
        if (raw.isBlank()) return MemosConfig()
        return runCatching { decode(JSONObject(raw)) }.getOrDefault(MemosConfig())
    }

    fun save(context: Context, config: MemosConfig) {
        prefs(context).edit().putString(KEY_JSON, encode(config).toString()).apply()
        stateFlow?.value = config
    }

    private fun encode(c: MemosConfig): JSONObject = JSONObject().apply {
        put("serverUrl", c.serverUrl)
        put("accessToken", c.accessToken)
        put("defaultVisibility", c.defaultVisibility)
        put("username", c.username)
        put("lastSyncAt", c.lastSyncAt)
        put(
            "cachedTags",
            JSONArray().apply {
                c.cachedTags.forEach { t -> put(JSONObject().put("name", t.name)) }
            },
        )
        put(
            "rules",
            JSONArray().apply {
                c.rules.forEach { r ->
                    put(
                        JSONObject()
                            .put("id", r.id)
                            .put("name", r.name)
                            .put("remoteSpaceId", r.remoteSpaceId)
                            .put("remoteSpaceName", r.remoteSpaceName)
                            .put("localBoxName", r.localBoxName)
                            .put("tagFilter", r.tagFilter)
                            .put("direction", r.direction.name)
                            .put("enabled", r.enabled)
                            .put("lastRunAt", r.lastRunAt)
                            .put("lastStatus", r.lastStatus),
                    )
                }
            },
        )
        put(
            "mappings",
            JSONArray().apply {
                c.mappings.forEach { m ->
                    put(
                        JSONObject()
                            .put("localNoteId", m.localNoteId)
                            .put("remoteId", m.remoteId)
                            .put("remoteSpaceId", m.remoteSpaceId)
                            .put("lastSyncedLocalUpdatedMs", m.lastSyncedLocalUpdatedMs)
                            .put("contentHash", m.contentHash),
                    )
                }
            },
        )
    }

    private fun decode(o: JSONObject): MemosConfig {
        val tags = buildList {
            val arr = o.optJSONArray("cachedTags") ?: return@buildList
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.optString("name").trim().removePrefix("#")
                if (name.isNotBlank()) add(MemosTagItem(name = name))
            }
        }
        val rules = buildList {
            val arr = o.optJSONArray("rules") ?: return@buildList
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val id = r.optString("id")
                if (id.isBlank()) continue
                add(
                    ExternalSyncRule(
                        id = id,
                        name = r.optString("name"),
                        remoteSpaceId = r.optString("remoteSpaceId"),
                        remoteSpaceName = r.optString("remoteSpaceName"),
                        localBoxName = r.optString("localBoxName"),
                        tagFilter = r.optString("tagFilter"),
                        direction = ExternalSyncDirection.fromStorage(r.optString("direction")),
                        enabled = r.optBoolean("enabled", true),
                        lastRunAt = r.optLong("lastRunAt", 0L),
                        lastStatus = r.optString("lastStatus"),
                    ),
                )
            }
        }
        val mappings = buildList {
            val arr = o.optJSONArray("mappings") ?: return@buildList
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val localId = m.optString("localNoteId")
                val remoteId = m.optString("remoteId")
                if (localId.isBlank() || remoteId.isBlank()) continue
                add(
                    ExternalNoteMapping(
                        localNoteId = localId,
                        remoteId = remoteId,
                        remoteSpaceId = m.optString("remoteSpaceId"),
                        lastSyncedLocalUpdatedMs = m.optLong("lastSyncedLocalUpdatedMs", 0L),
                        contentHash = m.optString("contentHash"),
                    ),
                )
            }
        }
        return MemosConfig(
            serverUrl = o.optString("serverUrl"),
            accessToken = o.optString("accessToken"),
            defaultVisibility = o.optString("defaultVisibility").ifBlank { "PRIVATE" },
            username = o.optString("username"),
            cachedTags = tags,
            rules = rules,
            mappings = mappings,
            lastSyncAt = o.optLong("lastSyncAt", 0L),
        )
    }
}

object MemosSyncService {
    const val ALL_MEMOS_SENTINEL = "__all__"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val TAG_REGEX = Regex("""(?<!\S)#([^\s#\[\](){},.;:!?，。；：！？、]+)""")

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    internal data class MemosRemoteItem(
        val id: String,
        val content: String,
        val tags: List<String>,
        val visibility: String = "PRIVATE",
        val pinned: Boolean = false,
        val updateTime: String = "",
    )

    fun normalizeSpaceKey(raw: String): String {
        val t = raw.trim().removePrefix("#")
        return if (t.isEmpty() || t == ALL_MEMOS_SENTINEL) ALL_MEMOS_SENTINEL else t
    }

    fun availableSpaceOptions(cfg: MemosConfig): List<Pair<String, String>> {
        val out = mutableListOf(ALL_MEMOS_SENTINEL to "全部备忘录（默认）")
        cfg.cachedTags.forEach { t ->
            val key = normalizeSpaceKey(t.name)
            if (key != ALL_MEMOS_SENTINEL) {
                out += key to "#$key"
            }
        }
        return out.distinctBy { it.first }
    }

    /** 规范化用户输入的 Memos 服务地址，自动补全协议并去除尾部 `/api/v1/memos` 或斜杠。 */
    internal fun normalizeServerUrl(raw: String): String {
        var u = raw.trim()
        if (u.isEmpty()) return ""
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            u = "https://$u"
        }
        u = u.trimEnd('/')
        for (suffix in listOf("/api/v1/memos", "/api/v1/memo", "/api/v1", "/api")) {
            if (u.endsWith(suffix, ignoreCase = true)) {
                u = u.dropLast(suffix.length).trimEnd('/')
            }
        }
        return u
    }

    internal fun normalizeToken(raw: String): String =
        raw.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()

    private fun authHeaders(req: Request.Builder, token: String): Request.Builder =
        req.header("Authorization", "Bearer $token")
            .header("Accept", "application/json")

    private fun fetchJson(url: String, token: String): Pair<Int, String> {
        val req = authHeaders(Request.Builder().url(url).get(), token).build()
        client.newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    private fun postJson(url: String, token: String, body: JSONObject): Pair<Int, String> {
        val req = authHeaders(
            Request.Builder().url(url).post(body.toString().toRequestBody(JSON_MEDIA)),
            token,
        ).build()
        client.newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    private fun patchJson(url: String, token: String, body: JSONObject): Pair<Int, String> {
        val req = authHeaders(
            Request.Builder().url(url).patch(body.toString().toRequestBody(JSON_MEDIA)),
            token,
        ).build()
        client.newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    internal fun extractTagsFromContent(content: String): List<String> =
        TAG_REGEX.findAll(content)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() && it.length <= 40 }
            .distinct()
            .toList()

    /** 解析 Memos API v1 (`{ "memos": [...], "nextPageToken": "..." }`) 或旧版数组响应。 */
    internal fun parseMemosListResponse(rawBody: String, baseUrl: String = ""): Pair<List<MemosRemoteItem>, String> {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return emptyList<MemosRemoteItem>() to ""
        var nextToken = ""
        val arr: JSONArray = when {
            trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList<MemosRemoteItem>() to ""
            trimmed.startsWith("{") -> {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList<MemosRemoteItem>() to ""
                nextToken = obj.optString("nextPageToken").trim()
                obj.optJSONArray("memos")
                    ?: obj.optJSONArray("data")
                    ?: obj.optJSONArray("items")
                    ?: return emptyList<MemosRemoteItem>() to nextToken
            }
            else -> return emptyList<MemosRemoteItem>() to ""
        }
        val items = mutableListOf<MemosRemoteItem>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val state = m.optString("state").ifBlank { m.optString("rowStatus") }.uppercase()
            if (state == "ARCHIVED" || state == "DELETED") continue
            val id = m.optString("name").trim()
                .ifBlank { m.optString("uid").trim() }
                .ifBlank { m.optString("id").trim() }
            if (id.isBlank()) continue
            var content = m.optString("content").trim()
            // 附带资源/附件中的图片链接（若有且正文未包含）
            val resources = m.optJSONArray("resources") ?: m.optJSONArray("attachments")
            if (resources != null && resources.length() > 0 && baseUrl.isNotBlank()) {
                val extraImgs = mutableListOf<String>()
                for (rIdx in 0 until resources.length()) {
                    val res = resources.optJSONObject(rIdx) ?: continue
                    val mime = res.optString("type").ifBlank { res.optString("mimeType") }.lowercase()
                    if (!mime.startsWith("image/")) continue
                    val extLink = res.optString("externalLink").trim()
                    val rName = res.optString("name").trim()
                    val filename = res.optString("filename").trim()
                    val imgUrl = when {
                        extLink.isNotBlank() -> extLink
                        rName.isNotBlank() && filename.isNotBlank() -> "$baseUrl/file/$rName/$filename"
                        rName.isNotBlank() -> "$baseUrl/file/$rName"
                        else -> ""
                    }
                    if (imgUrl.isNotBlank() && !content.contains(imgUrl)) {
                        extraImgs += "![$filename]($imgUrl)"
                    }
                }
                if (extraImgs.isNotEmpty()) {
                    content = if (content.isBlank()) extraImgs.joinToString("\n\n") else "$content\n\n${extraImgs.joinToString("\n\n")}"
                }
            }
            val tags = LinkedHashSet<String>()
            m.optJSONArray("tags")?.let { tArr ->
                for (ti in 0 until tArr.length()) {
                    val tv = tArr.optString(ti).trim().removePrefix("#")
                    if (tv.isNotBlank()) tags += tv
                }
            }
            extractTagsFromContent(content).forEach { tags += it }
            items += MemosRemoteItem(
                id = id,
                content = content,
                tags = tags.toList(),
                visibility = m.optString("visibility").ifBlank { "PRIVATE" },
                pinned = m.optBoolean("pinned", false),
                updateTime = m.optString("updateTime").ifBlank { m.optString("updatedTs") },
            )
        }
        return items to nextToken
    }

    /** 将单条 Memos 正文拆分为标题 + Markdown 正文（兼容 `# 标题` 首行或纯碎片笔记）。 */
    internal fun splitMemoTitleAndBody(content: String): Pair<String, String> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return "Memos 笔记" to ""
        val firstLine = trimmed.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        val title = when {
            firstLine.startsWith("#") -> firstLine.replace(Regex("^#{1,6}\\s*"), "").trim()
            else -> firstLine.replace(TAG_REGEX, "").trim()
        }.take(40).ifBlank { "Memos 笔记" }
        return title to trimmed
    }

    /** 构造推送到 Memos 的 Markdown 内容（若指定标签空间且正文不含该标签，自动追加 `#tag`）。 */
    internal fun formatNoteForMemos(title: String, markdown: String, targetTagSpace: String = ALL_MEMOS_SENTINEL): String {
        val cleanTitle = title.trim()
        val cleanBody = markdown.trim()
        val base = when {
            cleanBody.isBlank() -> cleanTitle
            cleanTitle.isBlank() -> cleanBody
            cleanBody.startsWith("# $cleanTitle") || cleanBody.startsWith(cleanTitle) -> cleanBody
            else -> "# $cleanTitle\n\n$cleanBody"
        }.trim()
        val normTag = normalizeSpaceKey(targetTagSpace)
        return if (normTag != ALL_MEMOS_SENTINEL && !base.contains("#$normTag", ignoreCase = true)) {
            if (base.isBlank()) "#$normTag" else "$base\n\n#$normTag"
        } else {
            base
        }
    }

    private fun listAllRemoteMemos(baseUrl: String, token: String, maxPages: Int = 10): List<MemosRemoteItem> {
        val out = LinkedHashMap<String, MemosRemoteItem>()
        var pageToken = ""
        var usedV1 = false
        for (page in 0 until maxPages) {
            val url = buildString {
                append("$baseUrl/api/v1/memos?pageSize=100")
                if (pageToken.isNotBlank()) {
                    append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val (code, body) = fetchJson(url, token)
            if (code in 200..299) {
                usedV1 = true
                val (items, next) = parseMemosListResponse(body, baseUrl)
                items.forEach { out.putIfAbsent(it.id, it) }
                if (next.isBlank() || next == pageToken || items.isEmpty()) break
                pageToken = next
            } else if (page == 0 && (code == 404 || code == 405)) {
                break
            } else {
                val msg = extractErrorMessage(body).ifBlank { "HTTP $code" }
                throw IllegalStateException("拉取 Memos 列表失败（$msg）")
            }
        }
        if (!usedV1) {
            // 兼容早期 Memos v0.21 及以下：GET /api/v1/memo?rowStatus=NORMAL&limit=200
            val (code, body) = fetchJson("$baseUrl/api/v1/memo?rowStatus=NORMAL&limit=200", token)
            if (code !in 200..299) {
                val msg = extractErrorMessage(body).ifBlank { "HTTP $code" }
                throw IllegalStateException("连接 Memos 失败（$msg），请检查服务地址与 Access Token")
            }
            val (items, _) = parseMemosListResponse(body, baseUrl)
            items.forEach { out.putIfAbsent(it.id, it) }
        }
        return out.values.toList()
    }

    private fun createOrUpdateRemoteMemo(
        baseUrl: String,
        token: String,
        content: String,
        visibility: String,
        existingRemoteId: String? = null,
    ): String {
        val vis = visibility.uppercase().takeIf { it in setOf("PRIVATE", "PROTECTED", "PUBLIC") } ?: "PRIVATE"
        // 1. 若已有映射，尝试 PATCH 更新
        if (!existingRemoteId.isNullOrBlank()) {
            val cleanRef = existingRemoteId.trim()
            val patchUrl = if (cleanRef.startsWith("memos/")) {
                "$baseUrl/api/v1/$cleanRef?updateMask=content"
            } else {
                "$baseUrl/api/v1/memos/$cleanRef?updateMask=content"
            }
            val patchBody = JSONObject()
                .put("content", content)
                .put("visibility", vis)
            val (code, respBody) = runCatching { patchJson(patchUrl, token, patchBody) }.getOrDefault(0 to "")
            if (code in 200..299) {
                val parsedId = parseCreatedMemoId(respBody)
                return parsedId.ifBlank { cleanRef }
            }
        }

        // 2. 创建新 Memo：优先 POST /api/v1/memos，404 时回退 POST /api/v1/memo
        val createBody = JSONObject()
            .put("content", content)
            .put("visibility", vis)
        var (code, respBody) = postJson("$baseUrl/api/v1/memos", token, createBody)
        if (code == 404 || code == 405) {
            val res = postJson("$baseUrl/api/v1/memo", token, createBody)
            code = res.first
            respBody = res.second
        }
        if (code !in 200..299) {
            val msg = extractErrorMessage(respBody).ifBlank { "HTTP $code" }
            throw IllegalStateException("写入 Memos 失败（$msg）")
        }
        return parseCreatedMemoId(respBody).ifBlank { "memo_${System.currentTimeMillis()}" }
    }

    private fun parseCreatedMemoId(rawBody: String): String {
        val obj = runCatching { JSONObject(rawBody.trim()) }.getOrNull() ?: return ""
        val target = obj.optJSONObject("memo") ?: obj.optJSONObject("data") ?: obj
        return target.optString("name").trim()
            .ifBlank { target.optString("uid").trim() }
            .ifBlank { target.optString("id").trim() }
    }

    private fun extractErrorMessage(rawBody: String): String {
        val t = rawBody.trim()
        if (t.startsWith("{")) {
            runCatching { JSONObject(t) }.getOrNull()?.let { obj ->
                val msg = obj.optString("message").ifBlank { obj.optString("error") }.trim()
                if (msg.isNotBlank()) return msg
            }
        }
        return t.take(160)
    }

    // ==================== 1. 连接验证与标签扫描 ====================

    suspend fun verifyAndFetchSpaces(
        context: Context,
        rawServerUrl: String,
        rawToken: String,
        defaultVisibility: String = "PRIVATE",
    ): Result<List<MemosTagItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = normalizeServerUrl(rawServerUrl)
            val token = normalizeToken(rawToken)
            require(baseUrl.isNotBlank()) { "请先填写 Memos 服务器地址（如 https://memos.example.com）" }
            require(token.isNotBlank()) { "请先填写 Memos Access Token" }

            // 尝试读取当前用户信息（可选，不阻断连接）
            var username = ""
            for (mePath in listOf("/api/v1/users/me", "/api/v1/workspace/profile")) {
                val (c, b) = runCatching { fetchJson("$baseUrl$mePath", token) }.getOrDefault(0 to "")
                if (c in 200..299 && b.trim().startsWith("{")) {
                    val obj = runCatching { JSONObject(b) }.getOrNull()
                    val candidate = obj?.optString("nickname").orEmpty()
                        .ifBlank { obj?.optString("username").orEmpty() }
                        .ifBlank { obj?.optString("owner").orEmpty() }
                        .trim()
                    if (candidate.isNotBlank()) {
                        username = candidate
                        break
                    }
                }
            }

            // 验证 token 并拉取首批备忘录提取标签
            val memos = listAllRemoteMemos(baseUrl, token, maxPages = 3)
            val tagSet = LinkedHashSet<String>()
            memos.forEach { m -> m.tags.forEach { if (it.isNotBlank()) tagSet += it } }
            val tags = tagSet.map { MemosTagItem(name = it) }

            val existing = MemosConfigStore.load(context)
            MemosConfigStore.save(
                context,
                existing.copy(
                    serverUrl = baseUrl,
                    accessToken = token,
                    defaultVisibility = defaultVisibility.uppercase().takeIf { it in setOf("PRIVATE", "PROTECTED", "PUBLIC") }
                        ?: existing.defaultVisibility.ifBlank { "PRIVATE" },
                    username = username.ifBlank { existing.username },
                    cachedTags = tags,
                ),
            )
            tags
        }
    }

    // ==================== 2. 手动单向拉取 / 规则同步 / 单笔记发送 ====================

    suspend fun manualPull(
        context: Context,
        repository: NoteRepository,
        spaceId: String,
        spaceName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "memos_manual_pull_${System.currentTimeMillis()}",
            name = "手动拉取 Memos",
            remoteSpaceId = normalizeSpaceKey(spaceId),
            remoteSpaceName = spaceName.ifBlank { "全部备忘录（默认）" },
            localBoxName = targetBoxName.trim().ifBlank { "Memos" },
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    suspend fun sendSingleNote(
        context: Context,
        repository: NoteRepository,
        note: Note,
        spaceId: String,
        spaceName: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = MemosConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Memos」配置服务器地址与 Access Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val rawMd = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note).ifBlank { note.body })
            val payload = formatNoteForMemos(title, rawMd, targetTagSpace = spaceId)
            require(payload.isNotBlank()) { "笔记内容为空，无法发送到 Memos" }
            createOrUpdateRemoteMemo(
                baseUrl = cfg.resolvedBaseUrl(),
                token = cfg.accessToken,
                content = payload,
                visibility = cfg.defaultVisibility,
            )
            val label = spaceName.trim().takeIf { it.isNotBlank() && !it.contains("全部备忘录") }
            if (label != null) "已发送到 Memos「$label」" else "已发送到 Memos"
        }
    }

    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = MemosConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Memos」配置服务器地址与 Access Token" }
            val baseUrl = cfg.resolvedBaseUrl()
            val token = cfg.accessToken
            val normSpace = normalizeSpaceKey(rule.remoteSpaceId)

            val targetBoxName = rule.localBoxName.trim().ifBlank { "Memos" }
            val box = repository.getBoxByName(targetBoxName)
                ?: repository.createBox(targetBoxName)
                ?: repository.ensureDefaultBox()
            val cleanTagFilter = rule.tagFilter.trim().removePrefix("#")

            val allLocalNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val mappingByRemote = cfg.mappings.associateBy { it.remoteId }.toMutableMap()
            val mappingByLocal = cfg.mappings.associateBy { it.localNoteId }.toMutableMap()
            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            val doPull = rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL
            val doPush = rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL

            if (doPull) {
                onProgress(0.12f, "正在拉取 Memos 备忘录列表…")
                val remoteMemos = listAllRemoteMemos(baseUrl, token).filter { m ->
                    val matchSpace = normSpace == ALL_MEMOS_SENTINEL || m.tags.any { it.equals(normSpace, ignoreCase = true) }
                    val matchTag = cleanTagFilter.isBlank() || m.tags.any { it.equals(cleanTagFilter, ignoreCase = true) } ||
                        m.content.contains("#$cleanTagFilter", ignoreCase = true)
                    matchSpace && matchTag
                }
                remoteMemos.forEachIndexed { idx, memo ->
                    val (resolvedTitle, md) = splitMemoTitleAndBody(memo.content)
                    if (md.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(resolvedTitle, md)
                    val existingMap = mappingByRemote[memo.id]
                    if (existingMap != null) {
                        val localNote = localById[existingMap.localNoteId]
                        if (localNote != null) {
                            if (rHash != existingMap.contentHash) {
                                val updated = repository.saveMarkdown(localNote.id, resolvedTitle, md)
                                val newMap = existingMap.copy(
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                mappingByRemote[memo.id] = newMap
                                mappingByLocal[localNote.id] = newMap
                                if (updated != null) localById[localNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            return@forEachIndexed
                        }
                    }

                    val dup = localIndex.findDuplicate(
                        title = resolvedTitle,
                        body = md,
                        preferredBoxId = box.id,
                        excludeNoteIds = mappingByLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = memo.id,
                            remoteSpaceId = normSpace,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        mappingByRemote[memo.id] = newMap
                        mappingByLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, resolvedTitle, md) ?: created
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = memo.id,
                        remoteSpaceId = normSpace,
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    mappingByRemote[memo.id] = newMap
                    mappingByLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, md)
                    pulledNew += 1
                    onProgress(
                        0.15f + 0.35f * (idx + 1).toFloat() / remoteMemos.size.coerceAtLeast(1),
                        "正在拉取 Memos (${idx + 1}/${remoteMemos.size})：$resolvedTitle",
                    )
                }
            }

            if (doPush) {
                onProgress(0.55f, "正在推送本地笔记到 Memos…")
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                val candidates = if (cleanTagFilter.isBlank()) {
                    boxNotes
                } else {
                    boxNotes.filter { n ->
                        repository.getTagsForNote(n.id).any { it.path.equals(cleanTagFilter, ignoreCase = true) }
                    }
                }
                candidates.forEachIndexed { idx, localNote ->
                    val title = SearchText.displayTitle(localNote).ifBlank { "想记笔记" }
                    val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(localNote).ifBlank { localNote.body }).trim()
                    val payload = formatNoteForMemos(title, md, targetTagSpace = normSpace)
                    if (payload.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val lHash = contentHash(title, payload)
                    val existingMap = mappingByLocal[localNote.id]
                    if (existingMap != null) {
                        if (lHash == existingMap.contentHash) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val remoteId = createOrUpdateRemoteMemo(
                            baseUrl = baseUrl,
                            token = token,
                            content = payload,
                            visibility = cfg.defaultVisibility,
                            existingRemoteId = existingMap.remoteId,
                        )
                        val newMap = existingMap.copy(
                            remoteId = remoteId,
                            remoteSpaceId = normSpace,
                            lastSyncedLocalUpdatedMs = localNote.updatedAt,
                            contentHash = lHash,
                        )
                        mappingByRemote[remoteId] = newMap
                        mappingByLocal[localNote.id] = newMap
                        pushedUpdated += 1
                    } else {
                        val remoteId = createOrUpdateRemoteMemo(
                            baseUrl = baseUrl,
                            token = token,
                            content = payload,
                            visibility = cfg.defaultVisibility,
                        )
                        val newMap = ExternalNoteMapping(
                            localNoteId = localNote.id,
                            remoteId = remoteId,
                            remoteSpaceId = normSpace,
                            lastSyncedLocalUpdatedMs = localNote.updatedAt,
                            contentHash = lHash,
                        )
                        mappingByRemote[remoteId] = newMap
                        mappingByLocal[localNote.id] = newMap
                        pushedNew += 1
                    }
                    delay(60L)
                    onProgress(
                        0.58f + 0.38f * (idx + 1).toFloat() / candidates.size.coerceAtLeast(1),
                        "正在推送至 Memos (${idx + 1}/${candidates.size})：$title",
                    )
                }
            }

            val report = ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
            val now = System.currentTimeMillis()
            val latest = MemosConfigStore.load(context)
            val updatedRules = if (persistRuleStatus) {
                latest.rules.map { r ->
                    if (r.id == rule.id) r.copy(lastRunAt = now, lastStatus = report.summary("同步")) else r
                }
            } else {
                latest.rules
            }
            MemosConfigStore.save(
                context,
                latest.copy(
                    rules = updatedRules,
                    mappings = mappingByLocal.values.toList(),
                    lastSyncAt = now,
                ),
            )
            onProgress(1.0f, report.summary("同步"))
            report
        }
    }

    private fun contentHash(title: String, content: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("${title.trim()}\n---\n${content.trim()}".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(24)
    }
}
