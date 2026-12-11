package com.davidzhu.wantnote.sync

import android.content.Context
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * 0.43.6：EdgeEver（自托管开源知识库）双向同步服务。
 *
 * 参考文档：https://github.com/tianma-if/edgeever
 * - 采用官方 Remote MCP（Streamable HTTP JSON-RPC 2.0）接入：
 *   `POST https://<your-instance>/mcp`，Header `Authorization: Bearer <token>`。
 * - 支持直接粘贴官方 MCP 配置 JSON（`mcpServers.<key>.url` + `headers.Authorization`）或分别填写地址与 Token。
 * - 支持笔记本扫描（`list_notebooks`）、分页拉取（`list_memos` / `get_memo`）、推送新建与更新（`create_memo` / `update_memo`）、
 *   单向拉取、双向同步规则、单笔记发送以及跨平台桥接互联。
 */
data class EdgeEverNotebookItem(
    val id: String,
    val name: String,
    val parentId: String = "",
)

data class EdgeEverConfig(
    val mcpEndpoint: String = "",
    val apiToken: String = "",
    val username: String = "",
    val cachedNotebooks: List<EdgeEverNotebookItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = mcpEndpoint.isNotBlank() && apiToken.isNotBlank()

    fun resolvedEndpoint(): String = EdgeEverSyncService.normalizeEndpoint(mcpEndpoint)

    companion object {
        const val DOCS_URL = "https://github.com/tianma-if/edgeever"
    }
}

object EdgeEverConfigStore {
    private const val PREF_NAME = "wantnote_edgeever_sync"
    private const val KEY_JSON = "config_json"

    @Volatile
    private var stateFlow: MutableStateFlow<EdgeEverConfig>? = null

    private fun flowFor(context: Context): MutableStateFlow<EdgeEverConfig> {
        stateFlow?.let { return it }
        return synchronized(this) {
            stateFlow ?: MutableStateFlow(readFromPrefs(context.applicationContext)).also { stateFlow = it }
        }
    }

    fun observe(context: Context): StateFlow<EdgeEverConfig> = flowFor(context).asStateFlow()

    fun load(context: Context): EdgeEverConfig = flowFor(context).value

    fun save(context: Context, config: EdgeEverConfig) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JSON, toJson(config).toString())
            .apply()
        flowFor(appCtx).value = config
    }

    fun clear(context: Context) {
        save(context, EdgeEverConfig())
    }

    private fun readFromPrefs(context: Context): EdgeEverConfig {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_JSON, null)
            ?: return EdgeEverConfig()
        return runCatching { fromJson(JSONObject(raw)) }.getOrDefault(EdgeEverConfig())
    }

    private fun toJson(c: EdgeEverConfig): JSONObject = JSONObject().apply {
        put("mcpEndpoint", c.mcpEndpoint)
        put("apiToken", c.apiToken)
        put("username", c.username)
        put("lastSyncAt", c.lastSyncAt)
        put(
            "cachedNotebooks",
            JSONArray().apply {
                c.cachedNotebooks.forEach { nb ->
                    put(
                        JSONObject()
                            .put("id", nb.id)
                            .put("name", nb.name)
                            .put("parentId", nb.parentId),
                    )
                }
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
                            .put("direction", r.direction.name)
                            .put("tagFilter", r.tagFilter)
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

    private fun fromJson(o: JSONObject): EdgeEverConfig {
        val notebooks = mutableListOf<EdgeEverNotebookItem>()
        o.optJSONArray("cachedNotebooks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val id = it.optString("id").trim()
                if (id.isNotBlank()) {
                    notebooks += EdgeEverNotebookItem(
                        id = id,
                        name = it.optString("name").trim().ifBlank { id },
                        parentId = it.optString("parentId").trim(),
                    )
                }
            }
        }
        val rules = mutableListOf<ExternalSyncRule>()
        o.optJSONArray("rules")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val dir = runCatching { ExternalSyncDirection.valueOf(it.optString("direction")) }
                    .getOrDefault(ExternalSyncDirection.BIDIRECTIONAL)
                rules += ExternalSyncRule(
                    id = it.optString("id").ifBlank { "ee_rule_$i" },
                    name = it.optString("name"),
                    remoteSpaceId = it.optString("remoteSpaceId").ifBlank { EdgeEverSyncService.ALL_NOTEBOOKS_SENTINEL },
                    remoteSpaceName = it.optString("remoteSpaceName").ifBlank { "全部笔记本（默认）" },
                    localBoxName = it.optString("localBoxName").ifBlank { "EdgeEver" },
                    direction = dir,
                    tagFilter = it.optString("tagFilter"),
                    enabled = it.optBoolean("enabled", true),
                    lastRunAt = it.optLong("lastRunAt", 0L),
                    lastStatus = it.optString("lastStatus"),
                )
            }
        }
        val mappings = mutableListOf<ExternalNoteMapping>()
        o.optJSONArray("mappings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val localId = it.optString("localNoteId").trim()
                val remoteId = it.optString("remoteId").trim()
                if (localId.isNotBlank() && remoteId.isNotBlank()) {
                    mappings += ExternalNoteMapping(
                        localNoteId = localId,
                        remoteId = remoteId,
                        remoteSpaceId = it.optString("remoteSpaceId"),
                        lastSyncedLocalUpdatedMs = it.optLong("lastSyncedLocalUpdatedMs", 0L),
                        contentHash = it.optString("contentHash"),
                    )
                }
            }
        }
        return EdgeEverConfig(
            mcpEndpoint = o.optString("mcpEndpoint"),
            apiToken = o.optString("apiToken"),
            username = o.optString("username"),
            cachedNotebooks = notebooks,
            rules = rules,
            mappings = mappings,
            lastSyncAt = o.optLong("lastSyncAt", 0L),
        )
    }
}

object EdgeEverSyncService {
    const val ALL_NOTEBOOKS_SENTINEL = "__all__"
    private const val CONNECT_TIMEOUT_MS = 18_000
    private const val READ_TIMEOUT_MS = 40_000
    private const val MCP_PROTOCOL_VERSION = "2025-03-26"
    private val rpcIdCounter = AtomicInteger(1)

    internal data class EdgeEverRemoteMemo(
        val id: String,
        val title: String,
        val contentMarkdown: String,
        val notebookId: String,
        val tags: List<String>,
        val deleted: Boolean = false,
    )

    internal data class McpSession(
        val endpoint: String,
        val token: String,
        var sessionId: String? = null,
    )

    fun normalizeSpaceKey(raw: String): String {
        val t = raw.trim()
        return if (t.isBlank() || t == ALL_NOTEBOOKS_SENTINEL) ALL_NOTEBOOKS_SENTINEL else t
    }

    fun availableSpaceOptions(cfg: EdgeEverConfig): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        // 优先展示已扫描的笔记本（推送与创建子笔记时必须选定具体笔记本）
        cfg.cachedNotebooks.forEach { nb ->
            if (nb.id.isNotBlank()) {
                out += nb.id to nb.name.ifBlank { nb.id }
            }
        }
        out += ALL_NOTEBOOKS_SENTINEL to "全部笔记本（推送时默认首个笔记本）"
        return out.distinctBy { it.first }
    }

    internal fun normalizeEndpoint(raw: String): String {
        var s = raw.trim()
        if (s.isBlank()) return ""
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "https://$s"
        }
        s = s.trimEnd('/')
        val pathPart = runCatching { URL(s).path.orEmpty().trim('/') }.getOrDefault("")
        if (pathPart.isBlank()) {
            s = "$s/mcp"
        }
        return s
    }

    internal fun normalizeToken(raw: String): String =
        raw.trim().removePrefix("Bearer ").removePrefix("bearer ").trim()

    /**
     * 解析 EdgeEver 官方 MCP 配置 JSON，支持如下格式：
     * ```json
     * {
     *   "mcpServers": {
     *     "edgeever": {
     *       "url": "https://xxx.workers.dev/mcp",
     *       "headers": { "Authorization": "Bearer xxx" }
     *     }
     *   }
     * }
     * ```
     * 也兼容直接粘贴内层 `{"url": "...", "headers": {"Authorization": "Bearer ..."}}`。
     */
    internal fun parseMcpConfigJson(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null

        fun extractFromServerObj(obj: JSONObject?): Pair<String, String>? {
            if (obj == null) return null
            val url = obj.optString("url")
                .ifBlank { obj.optString("endpoint") }
                .ifBlank { obj.optString("serverUrl") }
                .trim()
            val headers = obj.optJSONObject("headers")
            var auth = ""
            if (headers != null) {
                val keys = headers.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.equals("Authorization", ignoreCase = true)) {
                        auth = headers.optString(k).trim()
                        break
                    }
                }
            }
            if (auth.isBlank()) {
                auth = obj.optString("token").ifBlank { obj.optString("apiToken") }.trim()
            }
            val normUrl = normalizeEndpoint(url)
            val normTok = normalizeToken(auth)
            return if (normUrl.isNotBlank() || normTok.isNotBlank()) normUrl to normTok else null
        }

        // 1. 标准 mcpServers / servers 嵌套
        val serversObj = root.optJSONObject("mcpServers") ?: root.optJSONObject("servers")
        if (serversObj != null) {
            serversObj.optJSONObject("edgeever")?.let { extractFromServerObj(it) }?.let { return it }
            val keys = serversObj.keys()
            while (keys.hasNext()) {
                extractFromServerObj(serversObj.optJSONObject(keys.next()))?.let { return it }
            }
        }
        // 2. 直接粘贴单服务对象
        return extractFromServerObj(root)
    }

    // ==================== 1. Streamable HTTP MCP 传输 ====================

    private fun postRpc(
        session: McpSession,
        method: String,
        params: JSONObject? = null,
        isNotification: Boolean = false,
    ): JSONObject {
        val reqBody = JSONObject().apply {
            put("jsonrpc", "2.0")
            if (!isNotification) put("id", rpcIdCounter.getAndIncrement())
            put("method", method)
            if (params != null) put("params", params)
        }
        val conn = (URL(session.endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("Authorization", "Bearer ${session.token}")
            setRequestProperty("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
            session.sessionId?.takeIf { it.isNotBlank() }?.let {
                setRequestProperty("Mcp-Session-Id", it)
            }
        }
        try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { w ->
                w.write(reqBody.toString())
                w.flush()
            }
            val code = conn.responseCode
            val sid = conn.getHeaderField("Mcp-Session-Id") ?: conn.getHeaderField("mcp-session-id")
            if (!sid.isNullOrBlank()) session.sessionId = sid.trim()

            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val raw = stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() } }.orEmpty()

            if (code == 202 || (isNotification && code in 200..299)) {
                return JSONObject()
            }
            if (code == 401 || code == 403) {
                throw IllegalStateException("EdgeEver MCP 鉴权失败（HTTP $code），请检查 Access Token 是否正确以及是否授予读写权限")
            }
            if (code !in 200..299) {
                val hint = raw.trim().take(240)
                throw IllegalStateException("EdgeEver MCP 请求失败（HTTP $code）：$hint")
            }

            val jsonObj = parseRpcResponseBody(raw)
            jsonObj.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                throw IllegalStateException("EdgeEver MCP 返回错误：$msg")
            }
            return jsonObj
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseRpcResponseBody(raw: String): JSONObject {
        val t = raw.trim()
        if (t.isBlank()) return JSONObject()
        if (t.startsWith("{")) {
            return runCatching { JSONObject(t) }.getOrDefault(JSONObject())
        }
        // SSE（text/event-stream）逐行提取 data: {...}
        var lastJson: JSONObject? = null
        t.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("data:")) {
                val payload = trimmed.removePrefix("data:").trim()
                if (payload.startsWith("{")) {
                    runCatching { JSONObject(payload) }.getOrNull()?.let { obj ->
                        if (obj.has("result") || obj.has("error")) lastJson = obj
                        else if (lastJson == null) lastJson = obj
                    }
                }
            }
        }
        return lastJson ?: JSONObject()
    }

    private fun openSession(endpoint: String, token: String): McpSession {
        val normEp = normalizeEndpoint(endpoint)
        val normTok = normalizeToken(token)
        require(normEp.isNotBlank()) { "请先填写 EdgeEver MCP 地址（如 https://your-instance.workers.dev/mcp）" }
        require(normTok.isNotBlank()) { "请先填写 EdgeEver Access Token" }

        val session = McpSession(normEp, normTok)
        postRpc(
            session = session,
            method = "initialize",
            params = JSONObject()
                .put("protocolVersion", MCP_PROTOCOL_VERSION)
                .put("capabilities", JSONObject())
                .put(
                    "clientInfo",
                    JSONObject()
                        .put("name", "WantNote")
                        .put("version", "0.44.1"),
                ),
        )
        runCatching { postRpc(session, "notifications/initialized", JSONObject(), isNotification = true) }
        return session
    }

    private fun callTool(session: McpSession, name: String, arguments: JSONObject = JSONObject()): JSONObject {
        val resp = postRpc(
            session = session,
            method = "tools/call",
            params = JSONObject()
                .put("name", name)
                .put("arguments", arguments),
        )
        val result = resp.optJSONObject("result") ?: JSONObject()
        val isError = result.optBoolean("isError", false)
        val textParts = mutableListOf<String>()
        result.optJSONArray("content")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val txt = item.optString("text").trim()
                if (txt.isNotBlank()) textParts += txt
            }
        }
        val combinedText = textParts.joinToString("\n").trim()
        if (isError) {
            val readable = runCatching {
                val o = JSONObject(combinedText)
                o.optString("message").ifBlank { o.optString("error") }.ifBlank { combinedText }
            }.getOrDefault(combinedText.ifBlank { "工具 $name 执行失败" })
            throw IllegalStateException(readable)
        }
        result.optJSONObject("structuredContent")?.let { return it }
        if (combinedText.startsWith("{")) {
            runCatching { JSONObject(combinedText) }.getOrNull()?.let { return it }
        }
        if (combinedText.startsWith("[")) {
            runCatching { JSONArray(combinedText) }.getOrNull()?.let { arr ->
                return JSONObject().put("items", arr)
            }
        }
        return JSONObject().put("rawText", combinedText)
    }

    // ==================== 2. 数据解析与转换 ====================

    internal fun parseNotebooksResponse(payload: JSONObject): List<EdgeEverNotebookItem> {
        val arr = payload.optJSONArray("notebooks")
            ?: payload.optJSONArray("items")
            ?: payload.optJSONArray("data")
            ?: return emptyList()
        val out = mutableListOf<EdgeEverNotebookItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { o.optString("notebookId") }.trim()
            if (id.isBlank()) continue
            val name = o.optString("name").ifBlank { o.optString("title") }.trim().ifBlank { id }
            val parentId = o.optString("parentId").ifBlank { o.optString("parent_id") }.trim()
            out += EdgeEverNotebookItem(id = id, name = name, parentId = parentId)
        }
        return out
    }

    private fun JSONObject.optSafeString(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val v = opt(key) ?: return ""
        if (v === JSONObject.NULL) return ""
        val s = v.toString().trim()
        return if (s.equals("null", ignoreCase = true)) "" else s
    }

    internal fun parseMemosResponse(payload: JSONObject): Pair<List<EdgeEverRemoteMemo>, Boolean> {
        val dataObj = payload.optJSONObject("data")
        val arr = payload.optJSONArray("memos")
            ?: payload.optJSONArray("items")
            ?: payload.optJSONArray("notes")
            ?: payload.optJSONArray("data")
            ?: dataObj?.optJSONArray("memos")
            ?: dataObj?.optJSONArray("items")
            ?: dataObj?.optJSONArray("notes")
            ?: return emptyList<EdgeEverRemoteMemo>() to false
        val out = mutableListOf<EdgeEverRemoteMemo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseSingleMemoObj(o)?.let { out += it }
        }
        val total = payload.optInt("total", dataObj?.optInt("total", 0) ?: 0)
        val offset = payload.optInt("offset", dataObj?.optInt("offset", 0) ?: 0)
        val hasMore = payload.optBoolean("hasMore", dataObj?.optBoolean("hasMore", false) ?: false) ||
            (total > offset + out.size)
        return out to hasMore
    }

    internal fun parseSingleMemoObj(raw: JSONObject): EdgeEverRemoteMemo? {
        val o = raw.optJSONObject("memo") ?: raw
        val id = o.optSafeString("id").ifBlank { o.optSafeString("memoId") }
        if (id.isBlank()) return null
        val title = o.optSafeString("title")
        val md = o.optSafeString("contentMarkdown")
            .ifBlank { o.optSafeString("markdown") }
            .ifBlank { o.optSafeString("content") }
            .ifBlank { o.optSafeString("contentText") }
            .ifBlank { o.optSafeString("excerpt") }
        val nbId = o.optSafeString("notebookId").ifBlank { o.optSafeString("notebook_id") }
        val tags = mutableListOf<String>()
        o.optJSONArray("tags")?.let { tArr ->
            for (i in 0 until tArr.length()) {
                val item = tArr.opt(i)
                val tName = when (item) {
                    is String -> item.trim().removePrefix("#")
                    is JSONObject -> item.optSafeString("name").ifBlank { item.optSafeString("tag") }.removePrefix("#")
                    else -> ""
                }
                if (tName.isNotBlank() && !tName.equals("null", ignoreCase = true)) tags += tName
            }
        }
        // 0.44.1：修复 Android org.json.JSONObject.optString("deletedAt") 在 JSON 为 null 时返回字符串 "null"
        // 导致所有正常笔记被误判为已删除（拉取新增 0）的严重问题
        val deletedAt = o.optSafeString("deletedAt").ifBlank { o.optSafeString("deleted_at") }
        val deleted = o.optBoolean("isDeleted", false) ||
            o.optBoolean("deleted", false) ||
            deletedAt.isNotBlank()
        return EdgeEverRemoteMemo(
            id = id,
            title = title,
            contentMarkdown = md,
            notebookId = nbId,
            tags = tags.distinct(),
            deleted = deleted,
        )
    }

    private suspend fun extractNoteTags(repository: NoteRepository, noteId: String): List<String> =
        runCatching {
            repository.getTagsForNote(noteId)
                .map { it.path.trim().removePrefix("#") }
                .filter { it.isNotBlank() }
                .distinct()
        }.getOrDefault(emptyList())

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5")
            .digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    // ==================== 3. 连接验证与笔记本扫描 ====================

    suspend fun verifyAndFetchSpaces(
        context: Context,
        rawEndpoint: String,
        rawToken: String,
    ): Result<List<EdgeEverNotebookItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val ep = normalizeEndpoint(rawEndpoint)
            val tok = normalizeToken(rawToken)
            val session = openSession(ep, tok)

            val userPayload = runCatching { callTool(session, "get_current_user") }.getOrNull()
            val userObj = userPayload?.optJSONObject("user") ?: userPayload
            val username = userObj?.optString("username").orEmpty()
                .ifBlank { userObj?.optString("name").orEmpty() }
                .ifBlank { userObj?.optString("email").orEmpty() }
                .trim()

            val nbPayload = callTool(session, "list_notebooks")
            val notebooks = parseNotebooksResponse(nbPayload)

            val existing = EdgeEverConfigStore.load(context)
            EdgeEverConfigStore.save(
                context,
                existing.copy(
                    mcpEndpoint = ep,
                    apiToken = tok,
                    username = username.ifBlank { existing.username },
                    cachedNotebooks = notebooks,
                ),
            )
            notebooks
        }
    }

    // ==================== 4. 手动单向拉取 / 规则同步 / 单笔记发送 ====================

    suspend fun manualPull(
        context: Context,
        repository: NoteRepository,
        spaceId: String,
        spaceName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "edgeever_manual_pull_${System.currentTimeMillis()}",
            name = "手动拉取 EdgeEver",
            remoteSpaceId = normalizeSpaceKey(spaceId),
            remoteSpaceName = spaceName.ifBlank { "全部笔记本（默认）" },
            localBoxName = targetBoxName.trim().ifBlank { "EdgeEver" },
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
            val cfg = EdgeEverConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → EdgeEver」配置 MCP 地址与 Access Token" }
            val session = openSession(cfg.resolvedEndpoint(), cfg.apiToken)

            val targetNotebookId = resolveTargetNotebookId(session, cfg, spaceId)
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val rawMd = repository.loadContent(note).ifBlank { note.body }
            val preparedMd = SyncImageResolver.prepareMarkdownForRemotePush(context, rawMd).first
            val tags = extractNoteTags(repository, note.id)

            val args = JSONObject()
                .put("notebookId", targetNotebookId)
                .put("title", title)
                .put("contentMarkdown", preparedMd)
            if (tags.isNotEmpty()) {
                args.put("tags", JSONArray(tags))
            }
            callTool(session, "create_memo", args)

            val nbLabel = spaceName.trim().takeIf { it.isNotBlank() && !it.contains("全部笔记本") }
                ?: cfg.cachedNotebooks.firstOrNull { it.id == targetNotebookId }?.name
            if (!nbLabel.isNullOrBlank()) {
                "已发送到 EdgeEver「$nbLabel」"
            } else {
                "已发送到 EdgeEver"
            }
        }
    }

    private fun resolveTargetNotebookId(
        session: McpSession,
        cfg: EdgeEverConfig,
        rawSpaceId: String,
    ): String {
        val norm = normalizeSpaceKey(rawSpaceId)
        if (norm != ALL_NOTEBOOKS_SENTINEL) return norm
        cfg.cachedNotebooks.firstOrNull()?.id?.takeIf { it.isNotBlank() }?.let { return it }
        val fetched = runCatching { parseNotebooksResponse(callTool(session, "list_notebooks")) }.getOrDefault(emptyList())
        return fetched.firstOrNull()?.id?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("EdgeEver 中未找到可用笔记本，请先在 EdgeEver 中创建至少一个笔记本后再同步")
    }

    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = EdgeEverConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → EdgeEver」配置 MCP 地址与 Access Token" }
            val session = openSession(cfg.resolvedEndpoint(), cfg.apiToken)
            val normSpace = normalizeSpaceKey(rule.remoteSpaceId)

            val targetBoxName = rule.localBoxName.trim().ifBlank { "EdgeEver" }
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
                onProgress(0.12f, "正在拉取 EdgeEver 笔记列表…")
                val remoteMemos = mutableListOf<EdgeEverRemoteMemo>()
                var offset = 0
                val pageSize = 100
                for (page in 0 until 20) {
                    val args = JSONObject()
                        .put("limit", pageSize)
                        .put("offset", offset)
                        .put("includeContent", true)
                    if (normSpace != ALL_NOTEBOOKS_SENTINEL) {
                        args.put("notebookId", normSpace)
                    }
                    val resp = callTool(session, "list_memos", args)
                    val (batch, hasMore) = parseMemosResponse(resp)
                    remoteMemos += batch.filterNot { it.deleted }
                    if (!hasMore || batch.size < pageSize) break
                    offset += batch.size
                }

                remoteMemos.forEachIndexed { idx, memo ->
                    onProgress(
                        0.15f + 0.4f * (idx + 1f) / remoteMemos.size.coerceAtLeast(1),
                        "正在拉取 EdgeEver（${idx + 1}/${remoteMemos.size}）…",
                    )
                    if (cleanTagFilter.isNotBlank() && memo.tags.none { it.equals(cleanTagFilter, ignoreCase = true) }) {
                        skipped++
                        return@forEachIndexed
                    }
                    val resolvedMemo = if (memo.contentMarkdown.isBlank()) {
                        runCatching {
                            parseSingleMemoObj(callTool(session, "get_memo", JSONObject().put("memoId", memo.id)))
                        }.getOrNull() ?: memo
                    } else {
                        memo
                    }
                    val title = resolvedMemo.title.ifBlank { "EdgeEver 笔记" }
                    val body = resolvedMemo.contentMarkdown
                    if (title.isBlank() && body.isBlank()) {
                        skipped++
                        return@forEachIndexed
                    }
                    val hash = md5Hex("$title\n$body")
                    val existingMap = mappingByRemote[resolvedMemo.id]
                    val existingLocal = existingMap?.let { localById[it.localNoteId] }

                    if (existingLocal != null) {
                        if (existingMap.contentHash == hash) {
                            skipped++
                        } else {
                            val updated = repository.saveMarkdown(existingLocal.id, title, body) ?: existingLocal
                            localById[existingLocal.id] = updated
                            val updatedMap = existingMap.copy(
                                lastSyncedLocalUpdatedMs = updated.updatedAt,
                                contentHash = hash,
                            )
                            mappingByRemote[resolvedMemo.id] = updatedMap
                            mappingByLocal[existingLocal.id] = updatedMap
                            pulledUpdated++
                        }
                    } else {
                        val dup = localIndex.findDuplicate(
                            title = title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = mappingByLocal.keys,
                        )
                        if (dup != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dup.id,
                                remoteId = resolvedMemo.id,
                                remoteSpaceId = resolvedMemo.notebookId.ifBlank { normSpace },
                                lastSyncedLocalUpdatedMs = dup.updatedAt,
                                contentHash = hash,
                            )
                            mappingByRemote[resolvedMemo.id] = newMap
                            mappingByLocal[dup.id] = newMap
                            skipped++
                        } else {
                            val created = repository.createBlank()
                            repository.assignNoteToBox(created.id, box.id)
                            val saved = repository.saveMarkdown(created.id, title, body) ?: created
                            localById[saved.id] = saved
                            localIndex.register(saved, body)
                            val newMap = ExternalNoteMapping(
                                localNoteId = saved.id,
                                remoteId = resolvedMemo.id,
                                remoteSpaceId = resolvedMemo.notebookId.ifBlank { normSpace },
                                lastSyncedLocalUpdatedMs = saved.updatedAt,
                                contentHash = hash,
                            )
                            mappingByRemote[resolvedMemo.id] = newMap
                            mappingByLocal[saved.id] = newMap
                            pulledNew++
                        }
                    }
                }
            }

            if (doPush) {
                onProgress(0.6f, "正在推送本地笔记到 EdgeEver…")
                val targetNotebookId = resolveTargetNotebookId(session, cfg, normSpace)
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                    .filter { note ->
                        if (cleanTagFilter.isBlank()) true
                        else extractNoteTags(repository, note.id).any { it.equals(cleanTagFilter, ignoreCase = true) }
                    }

                boxNotes.forEachIndexed { idx, note ->
                    onProgress(
                        0.6f + 0.35f * (idx + 1f) / boxNotes.size.coerceAtLeast(1),
                        "正在推送到 EdgeEver（${idx + 1}/${boxNotes.size}）…",
                    )
                    val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                    val rawMd = repository.loadContent(note).ifBlank { note.body }
                    val preparedMd = SyncImageResolver.prepareMarkdownForRemotePush(context, rawMd).first
                    val hash = md5Hex("$title\n$preparedMd")
                    val existingMap = mappingByLocal[note.id]
                    if (existingMap != null && existingMap.contentHash == hash) {
                        skipped++
                        return@forEachIndexed
                    }
                    val tags = extractNoteTags(repository, note.id)
                    if (existingMap != null) {
                        val updArgs = JSONObject()
                            .put("memoId", existingMap.remoteId)
                            .put("title", title)
                            .put("contentMarkdown", preparedMd)
                        if (tags.isNotEmpty()) updArgs.put("tags", JSONArray(tags))
                        val updOk = runCatching { callTool(session, "update_memo", updArgs) }.isSuccess
                        if (updOk) {
                            val updatedMap = existingMap.copy(
                                lastSyncedLocalUpdatedMs = note.updatedAt,
                                contentHash = hash,
                            )
                            mappingByRemote[existingMap.remoteId] = updatedMap
                            mappingByLocal[note.id] = updatedMap
                            pushedUpdated++
                            return@forEachIndexed
                        }
                    }
                    val createArgs = JSONObject()
                        .put("notebookId", targetNotebookId)
                        .put("title", title)
                        .put("contentMarkdown", preparedMd)
                    if (tags.isNotEmpty()) createArgs.put("tags", JSONArray(tags))
                    val createResp = callTool(session, "create_memo", createArgs)
                    val createdRemoteId = parseSingleMemoObj(createResp)?.id
                        ?: createResp.optString("id").ifBlank { createResp.optString("memoId") }.trim()
                    if (createdRemoteId.isNotBlank()) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = note.id,
                            remoteId = createdRemoteId,
                            remoteSpaceId = targetNotebookId,
                            lastSyncedLocalUpdatedMs = note.updatedAt,
                            contentHash = hash,
                        )
                        mappingByRemote[createdRemoteId] = newMap
                        mappingByLocal[note.id] = newMap
                    }
                    pushedNew++
                }
            }

            onProgress(1f, "EdgeEver 同步完成")
            val report = ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
            val now = System.currentTimeMillis()
            val latest = EdgeEverConfigStore.load(context)
            val updatedRules = if (persistRuleStatus) {
                latest.rules.map { r ->
                    if (r.id == rule.id) r.copy(lastRunAt = now, lastStatus = "拉取 +$pulledNew/更新 $pulledUpdated，推送 +$pushedNew/更新 $pushedUpdated") else r
                }
            } else {
                latest.rules
            }
            EdgeEverConfigStore.save(
                context,
                latest.copy(
                    mappings = mappingByLocal.values.toList(),
                    rules = updatedRules,
                    lastSyncAt = now,
                ),
            )
            report
        }
    }
}
