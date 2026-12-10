package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.41.5 / 0.41.6：一木笔记（Yimu Note）云端 MCP 双向同步服务。
 *
 * 接入规范（参考官方文档 https://yimunote.com/note/manual/mcp.html）：
 * - 传输方式：Streamable HTTP（`streamable-http`）
 * - 默认云端地址：`https://yimunote.com/mcp`
 * - 认证请求头：`Authorization: Bearer <令牌>`（`ymn_mcp_...`）
 * - 核心工具：
 *   - 检索/列表：`note_search`（按关键词/标签/文件夹/时间检索，每次最多 50 条）、`note_recent`（最近 1~90 天）
 *   - 批量读取全文：`note_get`（传 `noteIds` 数组，每次最多 10 篇）
 *   - 空间列表：`tag_list` / `folder_list`
 *   - 写入：`note_create` / `note_update`
 */
data class YimuSpaceItem(
    val id: String,
    val name: String,
    val kind: String = KIND_TAG, // "tag" | "folder"
) {
    fun storageKey(): String = if (kind == KIND_FOLDER) "folder:$id" else "tag:$name"

    fun displayLabel(): String = if (kind == KIND_FOLDER) "📁 $name" else "#$name"

    companion object {
        const val KIND_TAG = "tag"
        const val KIND_FOLDER = "folder"
    }
}

data class YimuNoteSummary(
    val id: String,
    val title: String,
    val content: String = "",
    val updatedAtMs: Long = 0L,
    val tags: List<String> = emptyList(),
    val folderId: String = "",
    val folderName: String = "",
)

data class YimuNoteConfig(
    val endpoint: String = DEFAULT_ENDPOINT,
    val apiToken: String = "",
    val cachedSpaces: List<YimuSpaceItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedEndpoint(): String = endpoint.trim().ifBlank { DEFAULT_ENDPOINT }

    fun isConfigured(): Boolean = resolvedEndpoint().isNotBlank() && apiToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_ENDPOINT = "https://yimunote.com/mcp"
    }
}

object YimuNoteConfigStore {
    private const val PREF_NAME = "wantnote_yimunote_prefs"
    private const val KEY_TOKEN_ENC = "yimunote_token_enc"
    private const val KEY_META_JSON = "yimunote_meta_json"
    private const val KEY_ALIAS = "wantnote_yimunote_aes_v1"

    private val _state = MutableStateFlow(YimuNoteConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<YimuNoteConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): YimuNoteConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: YimuNoteConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.apiToken))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, YimuNoteConfig())
    }

    internal fun toMetaJson(config: YimuNoteConfig): String = JSONObject().apply {
        put("endpoint", config.resolvedEndpoint())
        put("lastSyncAt", config.lastSyncAt)
        put("cachedSpaces", JSONArray().apply {
            config.cachedSpaces.forEach { sp ->
                put(JSONObject().apply {
                    put("id", sp.id)
                    put("name", sp.name)
                    put("kind", sp.kind)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiToken: String): YimuNoteConfig {
        if (raw.isBlank()) return YimuNoteConfig(apiToken = apiToken)
        return runCatching {
            val o = JSONObject(raw)
            val spaces = ArrayList<YimuSpaceItem>()
            o.optJSONArray("cachedSpaces")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isNotBlank()) {
                        val id = item.optString("id", name).trim().ifBlank { name }
                        val kind = item.optString("kind", YimuSpaceItem.KIND_TAG).trim()
                            .ifBlank { YimuSpaceItem.KIND_TAG }
                        spaces += YimuSpaceItem(id = id, name = name, kind = kind)
                    }
                }
            }
            val rules = ArrayList<ExternalSyncRule>()
            o.optJSONArray("rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { ExternalSyncRule.fromJsonObj(it) }?.let { rules += it }
                }
            }
            val mappings = ArrayList<ExternalNoteMapping>()
            o.optJSONArray("mappings")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { ExternalNoteMapping.fromJsonObj(it) }?.let { mappings += it }
                }
            }
            YimuNoteConfig(
                endpoint = o.optString("endpoint", YimuNoteConfig.DEFAULT_ENDPOINT)
                    .trim()
                    .ifBlank { YimuNoteConfig.DEFAULT_ENDPOINT },
                apiToken = apiToken,
                cachedSpaces = spaces.distinctBy { it.storageKey() },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { YimuNoteConfig(apiToken = apiToken) }
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return@runCatching existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        gen.generateKey()
    }.getOrNull()

    private fun encryptSecret(plain: String): String {
        if (plain.isEmpty()) return ""
        val key = getOrCreateKey() ?: return "plain:$plain"
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val encB64 = Base64.encodeToString(enc, Base64.NO_WRAP)
            "gcm:$ivB64:$encB64"
        }.getOrElse { "plain:$plain" }
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isBlank()) return ""
        if (stored.startsWith("plain:")) return stored.removePrefix("plain:")
        if (!stored.startsWith("gcm:")) return stored
        val parts = stored.split(":")
        if (parts.size != 3) return ""
        val key = getOrCreateKey() ?: return ""
        return runCatching {
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val enc = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        }.getOrDefault("")
    }
}

object YimuNoteSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    internal val JSON_MEDIA = "application/json".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal data class YimuMcpTool(
        val name: String,
        val description: String = "",
        val paramKeys: Set<String> = emptySet(),
        val arrayParamKeys: Set<String> = emptySet(),
        val intParamKeys: Set<String> = emptySet(),
    )

    private data class McpSessionContext(
        val tools: Map<String, YimuMcpTool>,
        val call: (String, JSONObject) -> JSONObject,
    )

    internal fun buildJsonRequestBody(payload: JSONObject): RequestBody =
        payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA)

    internal fun parseEndpointAndToken(rawEndpoint: String, rawInput: String): Pair<String, String> {
        val epDefault = rawEndpoint.trim().ifBlank { YimuNoteConfig.DEFAULT_ENDPOINT }
        val trimmed = rawInput.trim()
            .removePrefix("```json").removePrefix("```toml").removePrefix("```").removeSuffix("```").trim()

        // 1. JSON 配置片段解析
        val braceStart = trimmed.indexOf('{')
        val braceEnd = trimmed.lastIndexOf('}')
        if (braceStart >= 0 && braceEnd > braceStart) {
            val jsonSlice = trimmed.substring(braceStart, braceEnd + 1)
            val parsed = runCatching { JSONObject(jsonSlice) }.getOrNull()
            if (parsed != null) {
                val servers = parsed.optJSONObject("mcpServers")
                val root = servers?.optJSONObject("yimu-note")
                    ?: servers?.let { s ->
                        val keys = s.keys()
                        if (keys.hasNext()) s.optJSONObject(keys.next()) else null
                    }
                    ?: parsed
                val url = root.optString("url").trim().ifBlank { epDefault }
                val headers = root.optJSONObject("headers")
                var token = ""
                if (headers != null) {
                    val hKeys = headers.keys()
                    while (hKeys.hasNext()) {
                        val hk = hKeys.next()
                        if (hk.equals("Authorization", ignoreCase = true) || hk.equals("X-API-Key", ignoreCase = true)) {
                            val hv = headers.optString(hk).trim()
                            if (hv.isNotBlank()) {
                                token = hv
                                break
                            }
                        }
                    }
                }
                if (token.isBlank()) {
                    token = root.optString("token").trim()
                        .ifBlank { root.optString("apiKey").trim() }
                        .ifBlank { root.optString("api_key").trim() }
                }
                val cleaned = cleanRawToken(token)
                if (cleaned.isNotBlank()) {
                    return url to cleaned
                }
            }
        }

        // 2. TOML / CLI 命令片段解析
        val urlMatch = Regex("""https?://[^\s"'`]+/mcp[^\s"'`]*""", RegexOption.IGNORE_CASE).find(trimmed)
        val bearerMatch = Regex("""Bearer\s+([A-Za-z0-9._\-+/=]+)""", RegexOption.IGNORE_CASE).find(trimmed)
        if (bearerMatch != null) {
            val extractedUrl = urlMatch?.value?.trim()?.ifBlank { epDefault } ?: epDefault
            return extractedUrl to cleanRawToken(bearerMatch.groupValues[1])
        }

        return epDefault to cleanRawToken(trimmed)
    }

    internal fun cleanRawToken(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`', ',', ';').trim()
        val lower = s.lowercase()
        when {
            lower.startsWith("authorization:") -> s = s.substring(14).trim()
            lower.startsWith("authorization=") -> s = s.substring(14).trim()
            lower.startsWith("x-api-key:") -> s = s.substring(10).trim()
            lower.startsWith("x-api-key=") -> s = s.substring(10).trim()
        }
        if (s.startsWith("Bearer ", ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.trim('"', '\'', '`', ',', ';').trim()
    }

    internal fun normalizeSpaceKey(spaceKey: String?): String {
        val raw = spaceKey?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true)
        ) ALL_NOTES_SENTINEL else raw
    }

    internal fun availableSpaceOptions(cfg: YimuNoteConfig): List<Pair<String, String>> =
        listOf(ALL_NOTES_SENTINEL to "全部笔记（不限标签/目录）") +
            cfg.cachedSpaces.map { it.storageKey() to it.displayLabel() }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun parseMcpSseOrJson(rawBody: String): JSONObject {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) return JSONObject()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrDefault(JSONObject())
        }
        var lastJson = JSONObject()
        trimmed.lines().forEach { line ->
            val l = line.trim()
            if (l.startsWith("data:")) {
                val payload = l.removePrefix("data:").trim()
                if (payload.startsWith("{")) {
                    runCatching { JSONObject(payload) }.getOrNull()?.let { lastJson = it }
                }
            }
        }
        return lastJson
    }

    private fun extractTextFromContent(result: JSONObject): String {
        val arr = result.optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val t = item.optString("text")
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(t)
            }
        }
        return sb.toString().trim()
    }

    internal fun extractToolPayload(rpcResponse: JSONObject): JSONObject {
        rpcResponse.optJSONObject("error")?.let { err ->
            val msg = err.optString("message", "一木笔记 MCP 调用失败").ifBlank { "一木笔记 MCP 调用失败" }
            throw IllegalStateException(msg)
        }
        val result = rpcResponse.optJSONObject("result") ?: return rpcResponse
        if (result.optBoolean("isError", false)) {
            val msg = extractTextFromContent(result).ifBlank { "一木笔记工具执行出错" }
            throw IllegalStateException(msg)
        }
        result.optJSONObject("structuredContent")?.let { return it }
        var text = extractTextFromContent(result).trimStart('\uFEFF').trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json").removePrefix("```JSON").removePrefix("```")
                .removeSuffix("```").trim()
        }
        if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()?.let { return it }
        }
        if (text.startsWith("[")) {
            runCatching { JSONArray(text) }.getOrNull()?.let { arr ->
                return JSONObject().apply { put("items", arr) }
            }
        }
        return JSONObject().apply {
            if (text.isNotBlank()) put("rawText", text)
            put("_rawResult", result)
        }
    }

    private fun extractHttpErrorHint(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
        if (parsed != null) {
            val candidates = listOf(
                parsed.optJSONObject("error")?.optString("message").orEmpty(),
                parsed.optString("msg"),
                parsed.optString("message"),
                parsed.optString("detail"),
            )
            candidates.firstOrNull { it.isNotBlank() }?.let { return it.trim() }
        }
        return trimmed.take(180)
    }

    private fun postRpc(
        mcpUrl: String,
        token: String,
        sessionId: String?,
        payload: JSONObject,
    ): Pair<String?, JSONObject> {
        val cleanToken = cleanRawToken(token)
        val reqBuilder = Request.Builder()
            .url(mcpUrl)
            .addHeader("Accept", "application/json, text/event-stream")
            .addHeader("Authorization", "Bearer $cleanToken")
            .post(buildJsonRequestBody(payload))
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.addHeader("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val sid = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() } ?: sessionId
            if (!resp.isSuccessful) {
                val hint = extractHttpErrorHint(raw)
                val suffix = if (hint.isNotBlank()) ": $hint" else ""
                if (resp.code == 401 || resp.code == 403) {
                    error("一木笔记令牌无效或已过期（HTTP ${resp.code}）$suffix，请在一木笔记 App「设置 → MCP 连接」重新创建令牌")
                }
                error("一木笔记 MCP 错误(HTTP ${resp.code})$suffix")
            }
            return sid to parseMcpSseOrJson(raw)
        }
    }

    private suspend fun <T> withMcpSession(
        mcpUrl: String,
        apiToken: String,
        block: suspend (McpSessionContext) -> T,
    ): T = withContext(Dispatchers.IO) {
        val cleanUrl = mcpUrl.trim().ifBlank { YimuNoteConfig.DEFAULT_ENDPOINT }
        val cleanTok = cleanRawToken(apiToken)
        require(cleanTok.isNotEmpty()) { "请先填写一木笔记 MCP 令牌" }

        val initPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "wantnote")
                    put("version", "0.41.6")
                })
            })
        }
        val (sid, initResp) = postRpc(cleanUrl, cleanTok, null, initPayload)
        initResp.optJSONObject("error")?.let { err ->
            error(err.optString("message", "一木笔记 MCP 初始化失败"))
        }
        runCatching {
            postRpc(
                cleanUrl,
                cleanTok,
                sid,
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                },
            )
        }
        var seq = 2
        val toolsMap = LinkedHashMap<String, YimuMcpTool>()
        runCatching {
            val (_, listResp) = postRpc(
                cleanUrl,
                cleanTok,
                sid,
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", seq++)
                    put("method", "tools/list")
                    put("params", JSONObject())
                },
            )
            val toolsArr = listResp.optJSONObject("result")?.optJSONArray("tools")
            if (toolsArr != null) {
                for (i in 0 until toolsArr.length()) {
                    val tObj = toolsArr.optJSONObject(i) ?: continue
                    val name = tObj.optString("name").trim()
                    if (name.isBlank()) continue
                    val desc = tObj.optString("description").trim()
                    val props = tObj.optJSONObject("inputSchema")?.optJSONObject("properties")
                    val pKeys = LinkedHashSet<String>()
                    val arrKeys = LinkedHashSet<String>()
                    val intKeys = LinkedHashSet<String>()
                    if (props != null) {
                        val pkIt = props.keys()
                        while (pkIt.hasNext()) {
                            val pk = pkIt.next()
                            pKeys += pk
                            val pType = props.optJSONObject(pk)?.optString("type").orEmpty().lowercase()
                            if (pType == "array") arrKeys += pk
                            if (pType == "integer" || pType == "number") intKeys += pk
                        }
                    }
                    toolsMap[name] = YimuMcpTool(
                        name = name,
                        description = desc,
                        paramKeys = pKeys,
                        arrayParamKeys = arrKeys,
                        intParamKeys = intKeys,
                    )
                }
            }
        }
        val caller: (String, JSONObject) -> JSONObject = { toolName, args ->
            val callPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", seq++)
                put("method", "tools/call")
                put("params", JSONObject().apply {
                    put("name", toolName)
                    put("arguments", args)
                })
            }
            val (_, resp) = postRpc(cleanUrl, cleanTok, sid, callPayload)
            extractToolPayload(resp)
        }
        block(McpSessionContext(toolsMap, caller))
    }

    internal fun pickTool(
        tools: Map<String, YimuMcpTool>,
        exactPriority: List<String>,
        fuzzyPredicate: (YimuMcpTool) -> Boolean,
    ): YimuMcpTool? {
        for (name in exactPriority) {
            tools[name]?.let { return it }
            tools.values.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
        }
        return tools.values.firstOrNull(fuzzyPredicate)
    }

    internal fun pickNoteListTool(tools: Map<String, YimuMcpTool>, hasFilter: Boolean): YimuMcpTool? {
        val priority = if (hasFilter) {
            listOf("note_search", "search_notes", "note_recent", "note_list", "list_notes", "query_notes", "find_notes")
        } else {
            listOf("note_recent", "note_search", "note_list", "list_notes", "search_notes", "query_notes", "find_notes")
        }
        return pickTool(tools, priority) { t ->
            val n = t.name.lowercase()
            val requiresNoteIds = t.paramKeys.any {
                it.equals("noteIds", ignoreCase = true) ||
                    it.equals("note_ids", ignoreCase = true) ||
                    it.equals("noteId", ignoreCase = true) ||
                    it.equals("note_id", ignoreCase = true)
            }
            !requiresNoteIds &&
                (n.contains("note") || n.contains("memo")) &&
                (n.contains("search") || n.contains("recent") || n.contains("list") || n.contains("find") || n.contains("query")) &&
                !n.contains("get") && !n.contains("detail") && !n.contains("create") && !n.contains("update") && !n.contains("delete")
        }
    }

    internal fun pickNoteReadTool(tools: Map<String, YimuMcpTool>): YimuMcpTool? = pickTool(
        tools,
        listOf("note_get", "get_notes", "get_note", "read_note", "note_read", "get_note_detail", "note_detail"),
    ) { t ->
        val n = t.name.lowercase()
        (n.contains("note") || n.contains("memo")) &&
            (n.contains("get") || n.contains("read") || n.contains("detail")) &&
            !n.contains("list") && !n.contains("search") && !n.contains("recent")
    }

    private fun extractArrayFromPayload(payload: JSONObject, vararg keys: String): JSONArray? {
        fun search(obj: JSONObject, depth: Int): JSONArray? {
            for (k in keys) {
                obj.optJSONArray(k)?.let { return it }
            }
            if (depth <= 0) return null
            val containerKeys = listOf("data", "result", "payload", "response", "content")
            for (ck in containerKeys) {
                obj.optJSONArray(ck)?.let { return it }
                obj.optJSONObject(ck)?.let { nested ->
                    search(nested, depth - 1)?.let { return it }
                }
            }
            val itKeys = obj.keys()
            while (itKeys.hasNext()) {
                val key = itKeys.next()
                if (key in containerKeys || key == "rawText") continue
                val childArr = obj.optJSONArray(key)
                if (childArr != null && childArr.length() > 0 && childArr.optJSONObject(0) != null) {
                    return childArr
                }
                val childObj = obj.optJSONObject(key)
                if (childObj != null) {
                    search(childObj, depth - 1)?.let { return it }
                }
            }
            return null
        }
        return search(payload, 3)
    }

    /**
     * 0.41.8：兼容一木笔记 MCP 工具返回 Markdown/纯文本列表（存入 `rawText`）的情况，解析笔记 ID、标题与摘要。
     */
    internal fun parseNoteSummariesFromRawText(rawText: String): List<YimuNoteSummary> {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return emptyList()

        // 1. 尝试提取内嵌 JSON 数组或对象（例如被 ```json ... ``` 或说明文字包裹）
        val arrStart = trimmed.indexOf('[')
        val arrEnd = trimmed.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            val parsedArr = runCatching { JSONArray(trimmed.substring(arrStart, arrEnd + 1)) }.getOrNull()
            if (parsedArr != null && parsedArr.length() > 0) {
                val out = ArrayList<YimuNoteSummary>()
                for (i in 0 until parsedArr.length()) {
                    parsedArr.optJSONObject(i)?.let { parseNoteSummary(it) }?.let { out += it }
                }
                if (out.isNotEmpty()) return out.distinctBy { it.id }
            }
        }
        val objStart = trimmed.indexOf('{')
        val objEnd = trimmed.lastIndexOf('}')
        if (objStart >= 0 && objEnd > objStart) {
            val parsedObj = runCatching { JSONObject(trimmed.substring(objStart, objEnd + 1)) }.getOrNull()
            if (parsedObj != null) {
                val arr = extractArrayFromPayload(parsedObj, "notes", "memos", "items", "list", "records", "results")
                if (arr != null) {
                    val out = ArrayList<YimuNoteSummary>()
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { parseNoteSummary(it) }?.let { out += it }
                    }
                    if (out.isNotEmpty()) return out.distinctBy { it.id }
                }
                parseNoteSummary(parsedObj)?.let { return listOf(it) }
            }
        }

        // 2. 解析 Markdown / 文本格式列表（如 `- [ID: xxx] 标题`、`noteId: xxx`、`**标题** (id: xxx)` 或表格行）
        val idRegex = Regex(
            """(?i)(?:note_?id|(?<![a-z0-9_])id)\s*[:=：]\s*`?([A-Za-z0-9_\-]{4,64})`?""",
        )
        val tagRegex = Regex("""#([^\s#，,。；;]+)""")
        val collected = LinkedHashMap<String, YimuNoteSummary>()

        // 优先按分段块解析（支持多行条目的标题+ID+正文）
        val blocks = trimmed.split(Regex("""(?:\r?\n\s*---+\s*\r?\n|\r?\n(?=#{1,4}\s)|\r?\n(?=\d+\.\s)|\r?\n(?=-\s+\*\*|\*\s+\*\*))"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        fun parseSingleSegment(seg: String) {
            val m = idRegex.find(seg) ?: return
            val id = m.groupValues[1].trim()
            if (id.isBlank()) return
            val lines = seg.lines().map { it.trim() }.filter { it.isNotBlank() }
            val trimChars = charArrayOf(' ', '|', '-', ':', '：', '`')
            val withoutIdFirstLine = lines.firstOrNull().orEmpty()
                .replace(idRegex, "")
                .replace(Regex("""^\d+\.\s*"""), "")
                .replace(Regex("""^[-*+]\s*"""), "")
                .replace(Regex("""^#+\s*"""), "")
                .replace(Regex("""[\(\[（【]\s*[\)\]）】]"""), "")
                .replace("**", "")
                .trim(*trimChars)
            val titleFromField = Regex("""(?i)(?:title|标题)\s*[:=：]\s*(.+)""")
                .find(seg)?.groupValues?.get(1)?.trim().orEmpty()
            val title = titleFromField.ifBlank { withoutIdFirstLine }.ifBlank { "一木笔记" }.take(60)
            val tags = tagRegex.findAll(seg).map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.distinct().toList()
            val idOnlyTrimChars = charArrayOf(' ', '|', '-', ':', '：', '(', ')', '（', '）', '`')
            val bodyLines = lines.drop(1).filterNot { line ->
                idRegex.containsMatchIn(line) && line.replace(idRegex, "").trim(*idOnlyTrimChars).isEmpty()
            }
            val content = bodyLines.joinToString("\n").trim()
            collected[id] = YimuNoteSummary(
                id = id,
                title = title,
                content = content,
                tags = tags,
            )
        }

        if (blocks.size > 1) {
            blocks.forEach { parseSingleSegment(it) }
        }
        if (collected.isEmpty()) {
            // 逐行扫描（适配每行一条笔记或 Markdown 表格）
            for (line in trimmed.lines()) {
                val cleanLine = line.trim()
                if (cleanLine.isBlank() || cleanLine.startsWith("|---") || cleanLine.startsWith("| ---")) continue
                if (idRegex.containsMatchIn(cleanLine)) {
                    parseSingleSegment(cleanLine)
                } else if (cleanLine.startsWith("|") && cleanLine.endsWith("|")) {
                    val cols = cleanLine.trim('|').split('|').map { it.trim().trim('`') }
                    if (cols.size >= 2) {
                        val candidateId = cols[0]
                        if (candidateId.matches(Regex("""[A-Za-z0-9_\-]{6,64}""")) &&
                            !candidateId.equals("id", ignoreCase = true) &&
                            !candidateId.equals("noteId", ignoreCase = true)
                        ) {
                            val title = cols[1].ifBlank { "一木笔记" }.take(60)
                            val content = cols.drop(2).joinToString(" ").trim()
                            collected[candidateId] = YimuNoteSummary(id = candidateId, title = title, content = content)
                        }
                    }
                }
            }
        }
        return collected.values.toList()
    }

    private fun parseTimestampMs(raw: Any?): Long {
        if (raw == null) return 0L
        if (raw is Number) {
            val v = raw.toLong()
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        val s = raw.toString().trim()
        if (s.isEmpty()) return 0L
        s.toLongOrNull()?.let { v ->
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        return runCatching {
            java.time.Instant.parse(s).toEpochMilli()
        }.recoverCatching {
            java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }

    internal fun parseNoteSummary(o: JSONObject): YimuNoteSummary? {
        val obj = o.optJSONObject("note") ?: o
        val id = obj.optString("noteId")
            .ifBlank { obj.optString("note_id") }
            .ifBlank { obj.optString("id") }
            .ifBlank { obj.optString("uuid") }
            .ifBlank { obj.optString("guid") }
            .ifBlank { obj.optString("_id") }
            .trim()
        if (id.isBlank()) return null
        val content = obj.optString("content")
            .ifBlank { obj.optString("markdown") }
            .ifBlank { obj.optString("body") }
            .ifBlank { obj.optString("text") }
            .ifBlank { obj.optString("md") }
            .ifBlank { obj.optString("preview") }
            .ifBlank { obj.optString("summary") }
            .ifBlank { obj.optString("snippet") }
            .trim()
        val rawTitle = obj.optString("title")
            .ifBlank { obj.optString("name") }
            .ifBlank { obj.optString("subject") }
            .trim()
        val title = rawTitle.ifBlank {
            content.lineSequence()
                .map { it.trim().trimStart('#', ' ', '-', '*') }
                .firstOrNull { it.isNotBlank() }
                ?.take(48)
                .orEmpty()
                .ifBlank { "一木笔记" }
        }
        val tags = ArrayList<String>()
        val tagArr = obj.optJSONArray("tags") ?: obj.optJSONArray("tagNames") ?: obj.optJSONArray("tagList") ?: obj.optJSONArray("labels")
        if (tagArr != null) {
            for (i in 0 until tagArr.length()) {
                val tObj = tagArr.optJSONObject(i)
                val tName = (tObj?.optString("name")
                    ?.ifBlank { tObj.optString("tag") }
                    ?.ifBlank { tObj.optString("title") }
                    ?: tagArr.optString(i)).trim().trimStart('#').trim()
                if (tName.isNotBlank()) tags += tName
            }
        } else {
            val tagStr = obj.optString("tags").ifBlank { obj.optString("tag") }.trim()
            if (tagStr.isNotBlank() && !tagStr.startsWith("[")) {
                tagStr.split(',', '，', ' ').forEach { part ->
                    val clean = part.trim().trimStart('#').trim()
                    if (clean.isNotBlank()) tags += clean
                }
            }
        }
        val folderObj = obj.optJSONObject("folder")
            ?: obj.optJSONObject("notebook")
            ?: obj.optJSONObject("category")
        val folderId = obj.optString("folderId")
            .ifBlank { obj.optString("folder_id") }
            .ifBlank { obj.optString("notebookId") }
            .ifBlank { obj.optString("notebook_id") }
            .ifBlank { obj.optString("categoryId") }
            .ifBlank { obj.optString("category_id") }
            .ifBlank { folderObj?.optString("id").orEmpty() }
            .ifBlank { folderObj?.optString("folderId").orEmpty() }
            .trim()
        val folderName = obj.optString("folderName")
            .ifBlank { obj.optString("folder_name") }
            .ifBlank { folderObj?.optString("name").orEmpty() }
            .ifBlank { folderObj?.optString("title").orEmpty() }
            .ifBlank { if (obj.opt("folder") is String) obj.optString("folder") else "" }
            .ifBlank { obj.optString("notebookName") }
            .ifBlank { if (obj.opt("notebook") is String) obj.optString("notebook") else "" }
            .ifBlank { if (obj.opt("category") is String) obj.optString("category") else "" }
            .trim()
        val updatedAtMs = parseTimestampMs(
            obj.opt("updatedAt")
                ?: obj.opt("updated_at")
                ?: obj.opt("updateTime")
                ?: obj.opt("update_time")
                ?: obj.opt("modifiedAt")
                ?: obj.opt("modified_at")
                ?: obj.opt("createdAt")
                ?: obj.opt("created_at"),
        )
        return YimuNoteSummary(
            id = id,
            title = title,
            content = content,
            updatedAtMs = updatedAtMs,
            tags = tags.distinct(),
            folderId = folderId,
            folderName = folderName,
        )
    }

    internal fun parseSpacesFromPayload(payload: JSONObject, kind: String): List<YimuSpaceItem> {
        val out = ArrayList<YimuSpaceItem>()
        fun collectArr(arr: JSONArray?, parentPrefix: String = "") {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj != null) {
                    val rawName = obj.optString("name")
                        .ifBlank { obj.optString("title") }
                        .ifBlank { obj.optString("tag") }
                        .ifBlank { obj.optString("tagName") }
                        .ifBlank { obj.optString("label") }
                        .ifBlank { obj.optString("folderName") }
                        .ifBlank { obj.optString("folder_name") }
                        .ifBlank { obj.optString("notebookName") }
                        .ifBlank { obj.optString("categoryName") }
                        .trim()
                        .trimStart('#')
                        .trim()
                    val fullName = if (parentPrefix.isNotBlank() && rawName.isNotBlank()) "$parentPrefix/$rawName" else rawName
                    val id = obj.optString("folderId")
                        .ifBlank { obj.optString("folder_id") }
                        .ifBlank { obj.optString("id") }
                        .ifBlank { obj.optString("notebookId") }
                        .ifBlank { obj.optString("notebook_id") }
                        .ifBlank { obj.optString("categoryId") }
                        .ifBlank { obj.optString("tagId") }
                        .ifBlank { rawName }
                        .trim()
                    if (fullName.isNotBlank()) {
                        out += YimuSpaceItem(id = id, name = fullName, kind = kind)
                    }
                    collectArr(
                        obj.optJSONArray("children")
                            ?: obj.optJSONArray("subFolders")
                            ?: obj.optJSONArray("sub_folders")
                            ?: obj.optJSONArray("folders")
                            ?: obj.optJSONArray("nodes"),
                        fullName,
                    )
                } else {
                    val str = arr.optString(i).trim().trimStart('#').trim()
                    if (str.isNotBlank()) {
                        out += YimuSpaceItem(id = str, name = str, kind = kind)
                    }
                }
            }
        }
        val arr = extractArrayFromPayload(
            payload,
            "tags", "folders", "tree", "folderTree", "folder_tree", "notebooks", "categories",
            "dirs", "directories", "nodes", "spaces", "items", "list", "records", "results",
        )
        if (arr != null) {
            collectArr(arr)
        } else {
            val rawText = payload.optString("rawText").trim()
            if (rawText.isNotBlank()) {
                // 1. 若 rawText 内包裹了 JSON，先尝试按 JSON 解析
                val arrStart = rawText.indexOf('[')
                val objStart = rawText.indexOf('{')
                val embedded = when {
                    arrStart >= 0 && (objStart < 0 || arrStart < objStart) -> {
                        val end = rawText.lastIndexOf(']')
                        if (end > arrStart) runCatching { JSONObject().put("items", JSONArray(rawText.substring(arrStart, end + 1))) }.getOrNull() else null
                    }
                    objStart >= 0 -> {
                        val end = rawText.lastIndexOf('}')
                        if (end > objStart) runCatching { JSONObject(rawText.substring(objStart, end + 1)) }.getOrNull() else null
                    }
                    else -> null
                }
                if (embedded != null && embedded.optString("rawText").isBlank()) {
                    val parsed = parseSpacesFromPayload(embedded, kind)
                    if (parsed.isNotEmpty()) return parsed
                }
                // 2. 文本/Markdown 列表解析（支持 `- 收集箱 (id: 123)`、`folderId: 123 | 收集箱` 等）
                val idRegex = Regex("""(?i)(?:folder_?id|notebook_?id|category_?id|tag_?id|(?<![a-z0-9_])id)\s*[:=：]\s*`?([A-Za-z0-9_\-]{1,64})`?""")
                rawText.lines().forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isBlank() || trimmed.startsWith("|---") || trimmed.startsWith("| ---")) return@forEach
                    val extractedId = idRegex.find(trimmed)?.groupValues?.get(1)?.trim().orEmpty()
                    val cleaned = trimmed
                        .replace(idRegex, "")
                        .removePrefix("- ").removePrefix("* ").trim()
                        .replace(Regex("""^\d+\.\s*"""), "")
                        .replace(Regex("""^#+\s*"""), "")
                        .replace("**", "")
                        .substringBefore(" (").substringBefore("（")
                        .trim(' ', '|', '-', ':', '：', '#', '`')
                    if (cleaned.isNotBlank() && cleaned.length <= 48 && !cleaned.contains("http")) {
                        out += YimuSpaceItem(id = extractedId.ifBlank { cleaned }, name = cleaned, kind = kind)
                    }
                }
            }
        }
        return out.distinctBy { it.storageKey() }
    }

    suspend fun verifyAndFetchSpaces(
        context: Context,
        rawEndpoint: String,
        rawTokenInput: String,
    ): Result<List<YimuSpaceItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val (endpoint, token) = parseEndpointAndToken(rawEndpoint, rawTokenInput)
            require(token.isNotBlank()) { "请填写一木笔记 MCP 令牌（或粘贴「复制配置片段」JSON）" }

            val spaces = withMcpSession(endpoint, token) { session ->
                val collected = LinkedHashMap<String, YimuSpaceItem>()

                // 1. 拉取标签列表（优先匹配一木笔记 noun-first 命名 tag_list / tags_list）
                val tagTool = pickTool(
                    session.tools,
                    listOf("tag_list", "tags_list", "list_tags", "get_tags", "find_tags", "search_tags", "tags"),
                ) { t ->
                    val n = t.name.lowercase()
                    n.contains("tag") && (n.contains("list") || n.contains("get") || n.contains("find") || n == "tags")
                }
                if (tagTool != null) {
                    runCatching {
                        val payload = session.call(tagTool.name, JSONObject())
                        parseSpacesFromPayload(payload, YimuSpaceItem.KIND_TAG).forEach { sp ->
                            collected[sp.storageKey()] = sp
                        }
                    }
                }

                // 2. 0.42.2：并发兼容全部文件夹/笔记本/分类查询工具（folder_list / folder_tree / notebook_list / category_list 等）
                val folderPriority = listOf(
                    "folder_list", "folders_list", "folder_tree", "folders", "get_folder_tree",
                    "list_folders", "get_folders", "folder_query", "folder_all",
                    "notebook_list", "list_notebooks", "category_list", "list_categories",
                    "dir_list", "directory_list",
                )
                val folderTools = LinkedHashMap<String, YimuMcpTool>()
                for (name in folderPriority) {
                    session.tools[name]?.let { folderTools[it.name] = it }
                    session.tools.values.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { folderTools[it.name] = it }
                }
                session.tools.values.forEach { t ->
                    val n = t.name.lowercase()
                    val isMutating = n.contains("create") || n.contains("delete") || n.contains("remove") ||
                        n.contains("rename") || n.contains("move") || n.contains("update") || n.contains("edit")
                    if (!isMutating && (n.contains("folder") || n.contains("notebook") || n.contains("categor") || n.contains("dir"))) {
                        folderTools[t.name] = t
                    }
                }
                for (ft in folderTools.values) {
                    runCatching {
                        val payload = session.call(ft.name, JSONObject())
                        val parsed = parseSpacesFromPayload(payload, YimuSpaceItem.KIND_FOLDER)
                        parsed.forEach { sp -> collected[sp.storageKey()] = sp }
                        if (parsed.isEmpty() && ft.paramKeys.isNotEmpty()) {
                            val retryArgs = JSONObject()
                            if ("limit" in ft.paramKeys) retryArgs.put("limit", 100)
                            if ("page" in ft.paramKeys) retryArgs.put("page", 1)
                            if ("pageSize" in ft.paramKeys) retryArgs.put("pageSize", 100)
                            if (retryArgs.length() > 0) {
                                val p2 = session.call(ft.name, retryArgs)
                                parseSpacesFromPayload(p2, YimuSpaceItem.KIND_FOLDER).forEach { sp ->
                                    collected[sp.storageKey()] = sp
                                }
                            }
                        }
                    }
                }

                // 3. 0.42.2：只要文件夹为空（即使标签已拉取到），也从最近笔记中补全提取文件夹与标签！
                val hasFolders = collected.values.any { it.kind == YimuSpaceItem.KIND_FOLDER }
                val hasTags = collected.values.any { it.kind == YimuSpaceItem.KIND_TAG }
                if (!hasFolders || !hasTags) {
                    runCatching {
                        val sampleNotes = fetchRemoteNoteList(session, ALL_NOTES_SENTINEL, maxPages = 2)
                        sampleNotes.forEach { n ->
                            if (!hasTags) {
                                n.tags.forEach { t ->
                                    val item = YimuSpaceItem(id = t, name = t, kind = YimuSpaceItem.KIND_TAG)
                                    collected[item.storageKey()] = item
                                }
                            }
                            if (n.folderName.isNotBlank() || n.folderId.isNotBlank()) {
                                val fname = n.folderName.ifBlank { n.folderId }
                                val fid = n.folderId.ifBlank { fname }
                                val item = YimuSpaceItem(id = fid, name = fname, kind = YimuSpaceItem.KIND_FOLDER)
                                collected[item.storageKey()] = item
                            }
                        }
                    }
                }

                collected.values.toList()
            }

            val current = YimuNoteConfigStore.load(context)
            YimuNoteConfigStore.save(
                context,
                current.copy(
                    endpoint = endpoint,
                    apiToken = token,
                    cachedSpaces = spaces,
                ),
            )
            spaces
        }
    }

    private fun parseSpaceFilter(spaceKey: String): Pair<String?, String?> {
        val norm = normalizeSpaceKey(spaceKey)
        if (norm == ALL_NOTES_SENTINEL) return null to null
        return when {
            norm.startsWith("tag:") -> YimuSpaceItem.KIND_TAG to norm.removePrefix("tag:").trim()
            norm.startsWith("folder:") -> YimuSpaceItem.KIND_FOLDER to norm.removePrefix("folder:").trim()
            else -> YimuSpaceItem.KIND_TAG to norm.trimStart('#').trim()
        }
    }

    private fun putIntOrString(args: JSONObject, tool: YimuMcpTool, key: String, value: String) {
        if (key in tool.intParamKeys) {
            value.toLongOrNull()?.let { args.put(key, it); return }
        }
        args.put(key, value)
    }

    private fun invokeNoteListTool(
        session: McpSessionContext,
        listTool: YimuMcpTool,
        filterKind: String?,
        filterVal: String?,
        maxPages: Int,
        onProgress: (Float, String) -> Unit,
    ): List<YimuNoteSummary> {
        val collected = LinkedHashMap<String, YimuNoteSummary>()
        val pageSize = 50
        var page = 1
        var cursor: String? = null

        while (page <= maxPages) {
            val args = JSONObject()
            val pKeys = listTool.paramKeys
            // note_recent 支持 days（官方 1~90 天，拉全量时尽量取最大 90 天）
            if ("days" in pKeys) {
                args.put("days", 90)
            }
            when {
                "cursor" in pKeys && !cursor.isNullOrBlank() -> args.put("cursor", cursor)
                "offset" in pKeys -> args.put("offset", (page - 1) * pageSize)
                "page" in pKeys -> args.put("page", page)
                "pageNum" in pKeys -> args.put("pageNum", page)
                "page_num" in pKeys -> args.put("page_num", page)
            }
            when {
                "limit" in pKeys -> args.put("limit", pageSize)
                "pageSize" in pKeys -> args.put("pageSize", pageSize)
                "page_size" in pKeys -> args.put("page_size", pageSize)
                "size" in pKeys -> args.put("size", pageSize)
            }
            if (filterKind == YimuSpaceItem.KIND_TAG && !filterVal.isNullOrBlank()) {
                when {
                    "tag" in pKeys -> args.put("tag", filterVal)
                    "tagName" in pKeys -> args.put("tagName", filterVal)
                    "tag_name" in pKeys -> args.put("tag_name", filterVal)
                    "tags" in pKeys -> {
                        if ("tags" in listTool.arrayParamKeys) args.put("tags", JSONArray().put(filterVal))
                        else args.put("tags", filterVal)
                    }
                    "keyword" in pKeys -> args.put("keyword", filterVal)
                    "query" in pKeys -> args.put("query", filterVal)
                }
            } else if (filterKind == YimuSpaceItem.KIND_FOLDER && !filterVal.isNullOrBlank()) {
                when {
                    "folderId" in pKeys -> putIntOrString(args, listTool, "folderId", filterVal)
                    "folder_id" in pKeys -> putIntOrString(args, listTool, "folder_id", filterVal)
                    "folder" in pKeys -> args.put("folder", filterVal)
                    "folderName" in pKeys -> args.put("folderName", filterVal)
                    "notebookId" in pKeys -> putIntOrString(args, listTool, "notebookId", filterVal)
                    "notebook_id" in pKeys -> putIntOrString(args, listTool, "notebook_id", filterVal)
                }
            }

            val argKeySet = args.keys().asSequence().toSet()
            val serverFiltered = (filterKind == YimuSpaceItem.KIND_TAG &&
                ("tag" in argKeySet || "tagName" in argKeySet || "tag_name" in argKeySet || "tags" in argKeySet)) ||
                (filterKind == YimuSpaceItem.KIND_FOLDER &&
                    ("folderId" in argKeySet || "folder_id" in argKeySet || "folder" in argKeySet ||
                        "folderName" in argKeySet || "notebookId" in argKeySet || "notebook_id" in argKeySet))

            val payload = runCatching { session.call(listTool.name, args) }
                .recoverCatching { err ->
                    if (page == 1 && args.length() > 0) {
                        session.call(listTool.name, JSONObject())
                    } else {
                        throw err
                    }
                }
                .getOrThrow()

            val arr = extractArrayFromPayload(payload, "notes", "memos", "items", "list", "records", "results")
            val pageSummaries = ArrayList<YimuNoteSummary>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    parseNoteSummary(item)?.let { pageSummaries += it }
                }
            }
            if (pageSummaries.isEmpty()) {
                val rawText = payload.optString("rawText").trim()
                if (rawText.isNotBlank()) {
                    pageSummaries += parseNoteSummariesFromRawText(rawText)
                }
            }

            val beforeSize = collected.size
            for (summary in pageSummaries) {
                val matchesSpace = when {
                    serverFiltered -> true
                    filterVal.isNullOrBlank() -> true
                    filterKind == YimuSpaceItem.KIND_TAG ->
                        summary.tags.isEmpty() || summary.tags.any { it.equals(filterVal, ignoreCase = true) } ||
                            summary.content.contains("#$filterVal", ignoreCase = true)
                    filterKind == YimuSpaceItem.KIND_FOLDER ->
                        (summary.folderId.isBlank() && summary.folderName.isBlank()) ||
                            summary.folderId.equals(filterVal, ignoreCase = true) ||
                            summary.folderName.equals(filterVal, ignoreCase = true)
                    else -> true
                }
                if (matchesSpace) {
                    collected[summary.id] = summary
                }
            }
            val addedThisPage = collected.size - beforeSize
            onProgress(
                (0.08f + 0.08f * (page.toFloat() / maxPages.coerceAtLeast(1))).coerceAtMost(0.16f),
                "正在扫描一木笔记列表（已发现 ${collected.size} 篇）…",
            )

            val nextCursor = payload.optString("nextCursor")
                .ifBlank { payload.optString("next_cursor") }
                .ifBlank { payload.optJSONObject("data")?.optString("nextCursor").orEmpty() }
                .ifBlank { payload.optJSONObject("data")?.optString("next_cursor").orEmpty() }
                .trim()
            val hasMore = payload.optBoolean("hasMore", false) ||
                payload.optBoolean("has_more", false) ||
                payload.optJSONObject("data")?.optBoolean("hasMore", false) == true ||
                payload.optJSONObject("data")?.optBoolean("has_more", false) == true ||
                nextCursor.isNotBlank()

            val supportsPagination = "page" in pKeys || "pageNum" in pKeys || "page_num" in pKeys ||
                "offset" in pKeys || "cursor" in pKeys
            if (!supportsPagination || addedThisPage == 0 || (arr != null && arr.length() < pageSize && !hasMore)) {
                break
            }
            cursor = nextCursor.ifBlank { null }
            page += 1
        }
        return collected.values.toList()
    }

    private fun fetchRemoteNoteList(
        session: McpSessionContext,
        spaceKey: String,
        maxPages: Int = 20,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<YimuNoteSummary> {
        val (filterKind, filterVal) = parseSpaceFilter(spaceKey)
        val hasFilter = !filterVal.isNullOrBlank()
        val primaryTool = pickNoteListTool(session.tools, hasFilter)
            ?: error("一木笔记 MCP 未提供笔记检索/列表工具（已发现工具：${session.tools.keys.joinToString(", ")}）")

        val merged = LinkedHashMap<String, YimuNoteSummary>()
        val primaryRes = runCatching {
            invokeNoteListTool(session, primaryTool, filterKind, filterVal, maxPages, onProgress)
        }
        primaryRes.getOrNull()?.forEach { merged[it.id] = it }

        // 若主工具（例如 note_search 无关键词时）返回为空或报错，自动回退另一检索工具（note_recent / note_search）
        if (merged.isEmpty()) {
            val fallbackName = if (primaryTool.name.equals("note_recent", ignoreCase = true)) "note_search" else "note_recent"
            val fallbackTool = session.tools[fallbackName]
                ?: session.tools.values.firstOrNull { it.name.equals(fallbackName, ignoreCase = true) }
            if (fallbackTool != null) {
                runCatching {
                    invokeNoteListTool(session, fallbackTool, filterKind, filterVal, maxPages, onProgress)
                }.getOrNull()?.forEach { merged[it.id] = it }
            }
        }
        if (merged.isEmpty() && primaryRes.isFailure) {
            throw primaryRes.exceptionOrNull()!!
        }
        return merged.values.toList()
    }

    /**
     * 0.41.6：严格遵循一木笔记 MCP `note_get` 规范——传 `noteIds` 数组批量读取全文（每批最多 10 篇）。
     */
    private fun batchReadRemoteNoteContents(
        session: McpSessionContext,
        summaries: List<YimuNoteSummary>,
    ): Map<String, YimuNoteSummary> {
        val readTool = pickNoteReadTool(session.tools) ?: return emptyMap()
        val pKeys = readTool.paramKeys
        val batchKey = when {
            "noteIds" in pKeys -> "noteIds"
            "note_ids" in pKeys -> "note_ids"
            "ids" in pKeys -> "ids"
            else -> null
        }

        val resolved = LinkedHashMap<String, YimuNoteSummary>()
        if (batchKey != null) {
            summaries.chunked(10).forEach { chunk ->
                val idsArr = JSONArray().apply { chunk.forEach { put(it.id) } }
                val args = JSONObject().put(batchKey, idsArr)
                runCatching {
                    val payload = session.call(readTool.name, args)
                    val arr = extractArrayFromPayload(payload, "notes", "items", "list", "results")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val parsed = parseNoteSummary(obj) ?: continue
                            resolved[parsed.id] = parsed
                        }
                    } else {
                        val single = parseNoteSummary(payload)
                        if (single != null) {
                            resolved[single.id] = single
                        } else {
                            val rawText = payload.optString("rawText").trim()
                            if (rawText.isNotBlank()) {
                                if (chunk.size == 1) {
                                    resolved[chunk[0].id] = chunk[0].copy(content = rawText)
                                } else {
                                    val parsedFromRaw = parseNoteSummariesFromRawText(rawText)
                                    parsedFromRaw.forEach { p ->
                                        if (p.content.isNotBlank()) resolved[p.id] = p
                                    }
                                }
                            }
                        }
                    }
                }
            }
            return resolved
        }

        // 单篇读取兼容模式
        for (item in summaries) {
            val args = JSONObject()
            when {
                "noteId" in pKeys -> args.put("noteId", item.id)
                "note_id" in pKeys -> args.put("note_id", item.id)
                "uuid" in pKeys -> args.put("uuid", item.id)
                else -> args.put("id", item.id)
            }
            runCatching {
                val payload = session.call(readTool.name, args)
                val dataObj = payload.optJSONObject("data") ?: payload.optJSONObject("note") ?: payload
                val fullContent = dataObj.optString("content")
                    .ifBlank { dataObj.optString("markdown") }
                    .ifBlank { dataObj.optString("body") }
                    .ifBlank { payload.optString("rawText") }
                    .trim()
                if (fullContent.isNotBlank()) {
                    resolved[item.id] = item.copy(content = fullContent)
                }
            }
        }
        return resolved
    }

    private fun createOrUpdateRemoteNote(
        session: McpSessionContext,
        existingRemoteId: String?,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceKey: String,
    ): String {
        val (filterKind, filterVal) = parseSpaceFilter(spaceKey)
        val mergedTags = buildList {
            addAll(tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() })
            if (filterKind == YimuSpaceItem.KIND_TAG && !filterVal.isNullOrBlank()) {
                add(filterVal)
            }
        }.distinct()

        val updateTool = if (!existingRemoteId.isNullOrBlank()) {
            pickTool(
                session.tools,
                listOf("note_update", "note_edit", "note_replace", "update_note", "edit_note", "modify_note"),
            ) { t ->
                val n = t.name.lowercase()
                (n.contains("note") || n.contains("memo")) &&
                    (n.contains("update") || n.contains("edit") || n.contains("modify") || n.contains("replace"))
            }
        } else null

        val createTool = pickTool(
            session.tools,
            listOf("note_create", "create_note", "add_note", "new_note", "save_note", "write_note"),
        ) { t ->
            val n = t.name.lowercase()
            (n.contains("note") || n.contains("memo")) &&
                (n.contains("create") || n.contains("add") || n.contains("new") || n.contains("save") || n.contains("write"))
        }

        val targetTool = updateTool ?: createTool
            ?: error("一木笔记 MCP 未提供创建/更新笔记工具（已发现工具：${session.tools.keys.joinToString(", ")}）")

        val pKeys = targetTool.paramKeys
        val args = JSONObject()
        if (updateTool != null && !existingRemoteId.isNullOrBlank()) {
            when {
                "noteId" in pKeys -> args.put("noteId", existingRemoteId)
                "note_id" in pKeys -> args.put("note_id", existingRemoteId)
                "uuid" in pKeys -> args.put("uuid", existingRemoteId)
                else -> args.put("id", existingRemoteId)
            }
        }

        val hasTitleParam = "title" in pKeys || "name" in pKeys || "subject" in pKeys
        when {
            "title" in pKeys -> args.put("title", title)
            "name" in pKeys -> args.put("name", title)
            "subject" in pKeys -> args.put("subject", title)
        }

        val finalBody = buildString {
            if (!hasTitleParam && title.isNotBlank() && !bodyMarkdown.trimStart().startsWith("# $title")) {
                append("# ").append(title).append("\n\n")
            }
            append(bodyMarkdown.trim().ifBlank { title })
            if (mergedTags.isNotEmpty() && "tags" !in pKeys && "tag" !in pKeys && "tagNames" !in pKeys && "tag_names" !in pKeys) {
                val missing = mergedTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
                if (missing.isNotEmpty()) {
                    append("\n\n").append(missing.joinToString(" ") { "#$it" })
                }
            }
        }

        when {
            "content" in pKeys -> args.put("content", finalBody)
            "markdown" in pKeys -> args.put("markdown", finalBody)
            "body" in pKeys -> args.put("body", finalBody)
            "text" in pKeys -> args.put("text", finalBody)
            "md" in pKeys -> args.put("md", finalBody)
            else -> args.put("content", finalBody)
        }
        val remoteImgs = SyncImageResolver.extractRemoteImageUrls(finalBody)
        if (remoteImgs.isNotEmpty()) {
            when {
                "images" in pKeys -> args.put("images", if ("images" in targetTool.arrayParamKeys) JSONArray(remoteImgs) else remoteImgs.joinToString(","))
                "imageUrls" in pKeys -> args.put("imageUrls", if ("imageUrls" in targetTool.arrayParamKeys) JSONArray(remoteImgs) else remoteImgs.joinToString(","))
                "image_urls" in pKeys -> args.put("image_urls", if ("image_urls" in targetTool.arrayParamKeys) JSONArray(remoteImgs) else remoteImgs.joinToString(","))
            }
        }

        if (mergedTags.isNotEmpty()) {
            when {
                "tags" in pKeys -> {
                    if ("tags" in targetTool.arrayParamKeys) args.put("tags", JSONArray(mergedTags))
                    else args.put("tags", mergedTags.joinToString(","))
                }
                "tagNames" in pKeys -> {
                    if ("tagNames" in targetTool.arrayParamKeys) args.put("tagNames", JSONArray(mergedTags))
                    else args.put("tagNames", mergedTags.joinToString(","))
                }
                "tag_names" in pKeys -> {
                    if ("tag_names" in targetTool.arrayParamKeys) args.put("tag_names", JSONArray(mergedTags))
                    else args.put("tag_names", mergedTags.joinToString(","))
                }
                "tag" in pKeys -> args.put("tag", mergedTags.first())
            }
        }

        if (filterKind == YimuSpaceItem.KIND_FOLDER && !filterVal.isNullOrBlank()) {
            when {
                "folderId" in pKeys -> putIntOrString(args, targetTool, "folderId", filterVal)
                "folder_id" in pKeys -> putIntOrString(args, targetTool, "folder_id", filterVal)
                "folder" in pKeys -> args.put("folder", filterVal)
                "folderName" in pKeys -> args.put("folderName", filterVal)
                "notebookId" in pKeys -> putIntOrString(args, targetTool, "notebookId", filterVal)
                "notebook_id" in pKeys -> putIntOrString(args, targetTool, "notebook_id", filterVal)
            }
        }

        val resp = session.call(targetTool.name, args)
        val dataObj = resp.optJSONObject("data") ?: resp.optJSONObject("note") ?: resp
        val returnedId = dataObj.optString("noteId")
            .ifBlank { dataObj.optString("note_id") }
            .ifBlank { dataObj.optString("id") }
            .ifBlank { dataObj.optString("uuid") }
            .ifBlank { resp.optString("noteId") }
            .ifBlank { resp.optString("id") }
            .trim()
        if (returnedId.isNotBlank()) return returnedId
        return existingRemoteId?.takeIf { it.isNotBlank() } ?: "yimu_${System.currentTimeMillis()}"
    }

    suspend fun manualPullFromSpace(
        context: Context,
        repository: NoteRepository,
        spaceKey: String,
        spaceLabel: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$spaceLabel",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = normalizeSpaceKey(spaceKey),
            remoteSpaceName = spaceLabel.ifBlank { "全部笔记" },
            localBoxName = targetBoxName.ifBlank { "一木笔记" },
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YimuNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在一木笔记页面配置并验证 MCP 令牌" }

            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "一木笔记" }
            val box = repository.getBoxByName(targetBoxName)
                ?: repository.createBox(targetBoxName)
                ?: error("无法创建本地卡片盒「$targetBoxName」")

            val allLocalNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()

            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }
            val remoteCandidates = ArrayList<SyncDeduplicator.RemoteDocCandidate>()
            var remoteCandidatesLoaded = false

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            withMcpSession(cfg.resolvedEndpoint(), cfg.apiToken) { session ->
                // 阶段 A：拉取（一木笔记 → 想记）
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.06f, "正在拉取一木笔记「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」列表…")
                    val remoteNotes = fetchRemoteNoteList(session, spaceKey, onProgress = onProgress)
                    remoteNotes.forEach { n ->
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.id, n.title, n.content)
                    }
                    remoteCandidatesLoaded = true

                    // 筛选需要读取全文的笔记并按 10 篇/批调用 note_get(noteIds)
                    val needFetchFull = remoteNotes.filter { item ->
                        val existing = byRemote[item.id]
                        val existingLocal = existing?.let { localById[it.localNoteId] }
                        !(existing != null && existingLocal != null &&
                            item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs)
                    }
                    onProgress(0.20f, "正在批量读取一木笔记全文（共 ${needFetchFull.size} 篇）…")
                    val fullNoteMap = if (needFetchFull.isNotEmpty()) {
                        batchReadRemoteNoteContents(session, needFetchFull)
                    } else emptyMap()

                    remoteNotes.forEachIndexed { idx, summaryItem ->
                        val ratio = 0.24f + 0.36f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                        val item = fullNoteMap[summaryItem.id]?.let { full ->
                            summaryItem.copy(
                                title = full.title.ifBlank { summaryItem.title },
                                content = full.content.ifBlank { summaryItem.content },
                                tags = (summaryItem.tags + full.tags).distinct(),
                                updatedAtMs = full.updatedAtMs.takeIf { it > 0L } ?: summaryItem.updatedAtMs,
                            )
                        } ?: summaryItem
                        onProgress(ratio, "正在导入一木笔记 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                        val existing = byRemote[item.id]
                        val existingLocalNote = existing?.let { localById[it.localNoteId] }
                        if (existing != null && existingLocalNote != null &&
                            item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                        ) {
                            skipped += 1
                            return@forEachIndexed
                        }

                        val rawBody = item.content.trim()
                        if (item.title.isBlank() && rawBody.isBlank()) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val body = SyncImageResolver.localizeRemoteImages(
                            context = context,
                            markdown = rawBody,
                            httpClient = httpClient,
                            extraHeaders = mapOf("Referer" to "https://yimunote.com/"),
                            authHostHint = "yimunote.com",
                            bearerToken = cfg.apiToken,
                        )
                        val rHash = contentHash(item.title, body)

                        if (existing != null && existingLocalNote != null) {
                            val localMd = repository.loadContent(existingLocalNote)
                            val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash &&
                                existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || item.updatedAtMs >= existingLocalNote.updatedAt)) {
                                val updated = repository.saveMarkdown(existingLocalNote.id, item.title, body)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.id] = newMap
                                byLocal[existingLocalNote.id] = newMap
                                if (updated != null) localById[existingLocalNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            return@forEachIndexed
                        }

                        val dup = localIndex.findDuplicate(
                            title = item.title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = byLocal.keys,
                        )
                        if (dup != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dup.id,
                                remoteId = item.id,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = dup.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[item.id] = newMap
                            byLocal[dup.id] = newMap
                            skipped += 1
                            return@forEachIndexed
                        }

                        val created = repository.createBlank()
                        repository.assignNoteToBox(created.id, box.id)
                        val saved = repository.saveMarkdown(created.id, item.title, body) ?: created
                        item.tags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
                        if (rule.tagFilter.isNotBlank()) {
                            runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                        }
                        val newMap = ExternalNoteMapping(
                            localNoteId = saved.id,
                            remoteId = item.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.id] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        localIndex.register(saved, body)
                        pulledNew += 1
                    }
                }

                // 阶段 B：推送（想记 → 一木笔记）
                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    if (!remoteCandidatesLoaded) {
                        runCatching { fetchRemoteNoteList(session, spaceKey, maxPages = 10) }
                            .getOrDefault(emptyList())
                            .forEach { n ->
                                remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.id, n.title, n.content)
                            }
                        remoteCandidatesLoaded = true
                    }

                    val refreshedBoxNotes = repository.getAllNotes()
                        .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                        .filter { it.boxId == box.id }
                    val filteredLocals = if (rule.tagFilter.isBlank()) {
                        refreshedBoxNotes
                    } else {
                        refreshedBoxNotes.filter { n ->
                            repository.getTagsForNote(n.id).any { it.path.equals(rule.tagFilter, ignoreCase = true) }
                        }
                    }
                    onProgress(0.64f, "正在将卡片盒「${box.name}」推送至一木笔记（共 ${filteredLocals.size} 条）…")

                    val seenLocalPushFps = HashSet<String>()
                    filteredLocals.forEachIndexed { idx, localNote ->
                        val md = repository.loadContent(localNote).ifBlank { localNote.body }.trim()
                        val title = SearchText.displayTitle(localNote).ifBlank { "想记笔记" }
                        if (md.isBlank() && localNote.title.isBlank()) return@forEachIndexed
                        if (!seenLocalPushFps.add(SyncDeduplicator.fingerprint(title, md))) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val lHash = contentHash(title, md)
                        val existing = byLocal[localNote.id]
                        if (existing != null) {
                            if (lHash == existing.contentHash || localNote.updatedAt <= existing.lastSyncedLocalUpdatedMs) {
                                skipped += 1
                                return@forEachIndexed
                            }
                        } else {
                            val remoteDup = SyncDeduplicator.findRemoteDuplicate(
                                title = title,
                                body = md,
                                candidates = remoteCandidates,
                                excludeRemoteIds = byRemote.keys,
                            )
                            if (remoteDup != null) {
                                val now = System.currentTimeMillis()
                                val bound = ExternalNoteMapping(
                                    localNoteId = localNote.id,
                                    remoteId = remoteDup.remoteId,
                                    remoteSpaceId = spaceKey,
                                    lastSyncedRemoteUpdatedMs = now,
                                    lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                    contentHash = lHash,
                                )
                                byRemote[remoteDup.remoteId] = bound
                                byLocal[localNote.id] = bound
                                skipped += 1
                                return@forEachIndexed
                            }
                        }

                        val (pushMd, _, _) = SyncImageResolver.prepareMarkdownForRemotePush(context, md)
                        val tags = repository.getTagsForNote(localNote.id).map { it.path }
                        val remoteId = createOrUpdateRemoteNote(
                            session = session,
                            existingRemoteId = existing?.remoteId,
                            title = title,
                            bodyMarkdown = pushMd,
                            tags = tags,
                            spaceKey = spaceKey,
                        )
                        val now = System.currentTimeMillis()
                        val newMap = ExternalNoteMapping(
                            localNoteId = localNote.id,
                            remoteId = remoteId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = now,
                            lastSyncedLocalUpdatedMs = localNote.updatedAt,
                            contentHash = lHash,
                        )
                        byRemote[remoteId] = newMap
                        byLocal[localNote.id] = newMap
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(remoteId, title, md)
                        if (existing != null) pushedUpdated += 1 else pushedNew += 1
                        delay(80L)

                        val ratio = 0.66f + 0.32f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                        onProgress(ratio, "正在推送至一木笔记 (${idx + 1}/${filteredLocals.size})")
                    }
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val otherMappings = cfg.mappings.filterNot { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else cfg.rules

            YimuNoteConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("一木笔记同步"))
            report
        }
    }

    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
        targetSpaceOrAll: String = ALL_NOTES_SENTINEL,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YimuNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 一木笔记」中配置 MCP 令牌" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            val (pushMd, _, unresolvedLocal) = SyncImageResolver.prepareMarkdownForRemotePush(context, md)
            if (unresolvedLocal > 0) {
                error("该笔记包含 $unresolvedLocal 张本地图片，一木笔记无法直接加载本地图片路径。请先在「设置 → 内容管理 → 图床设置」配置并启用图床后再发送。")
            }
            val spaceKey = normalizeSpaceKey(targetSpaceOrAll)
            withMcpSession(cfg.resolvedEndpoint(), cfg.apiToken) { session ->
                createOrUpdateRemoteNote(
                    session = session,
                    existingRemoteId = null,
                    title = title,
                    bodyMarkdown = pushMd,
                    tags = tags,
                    spaceKey = spaceKey,
                )
            }
        }
    }
}
