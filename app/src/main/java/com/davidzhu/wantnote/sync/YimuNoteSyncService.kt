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
 * 0.41.5：一木笔记（Yimu Note）云端 MCP 双向同步服务。
 *
 * 接入规范（参考一木笔记官方 MCP 接入指南）：
 * - 传输方式：Streamable HTTP（`streamable-http`）
 * - 默认云端地址：`https://yimunote.com/mcp`
 * - 认证请求头：`Authorization: Bearer <令牌>`
 * - 令牌获取：一木笔记 App →「设置 → MCP 连接 → 创建令牌」（支持直接粘贴令牌或完整 JSON/TOML 配置片段）
 * - 通过标准 MCP `initialize` + `tools/list` 动态发现远端工具及参数 Schema，支持拉取、推送、双向同步与跨平台桥接。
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

    /**
     * 支持用户直接粘贴：
     * 1. 一木笔记 App「复制配置片段」完整 JSON（`mcpServers.yimu-note`）
     * 2. Codex TOML 配置片段（`url = "..."` + `Authorization = "Bearer ..."`）
     * 3. Claude Code 命令片段（`--header "Authorization: Bearer ..."`）
     * 4. `Authorization: Bearer <令牌>`、`Bearer <令牌>` 或裸令牌
     */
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

        // 2. TOML / CLI 命令片段解析（含 Authorization: Bearer ... 或 Authorization = "Bearer ..."）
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
                    put("version", "0.41.5")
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

    private fun pickTool(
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

    private fun extractArrayFromPayload(payload: JSONObject, vararg keys: String): JSONArray? {
        for (k in keys) {
            payload.optJSONArray(k)?.let { return it }
        }
        payload.optJSONObject("data")?.let { dataObj ->
            for (k in keys) {
                dataObj.optJSONArray(k)?.let { return it }
            }
        }
        payload.optJSONArray("data")?.let { return it }
        return null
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
        val id = obj.optString("id")
            .ifBlank { obj.optString("note_id") }
            .ifBlank { obj.optString("noteId") }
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
        val tagArr = obj.optJSONArray("tags") ?: obj.optJSONArray("tagList") ?: obj.optJSONArray("labels")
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
        val folderId = obj.optString("folder_id")
            .ifBlank { obj.optString("folderId") }
            .ifBlank { obj.optString("notebook_id") }
            .ifBlank { obj.optString("notebookId") }
            .ifBlank { obj.optString("category_id") }
            .ifBlank { obj.optString("categoryId") }
            .trim()
        val folderName = obj.optString("folder_name")
            .ifBlank { obj.optString("folderName") }
            .ifBlank { obj.optString("folder") }
            .ifBlank { obj.optString("notebook_name") }
            .ifBlank { obj.optString("notebook") }
            .ifBlank { obj.optString("category") }
            .trim()
        val updatedAtMs = parseTimestampMs(
            obj.opt("updated_at")
                ?: obj.opt("updatedAt")
                ?: obj.opt("update_time")
                ?: obj.opt("updateTime")
                ?: obj.opt("modified_at")
                ?: obj.opt("created_at")
                ?: obj.opt("createdAt"),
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

    private fun parseSpacesFromPayload(payload: JSONObject, kind: String): List<YimuSpaceItem> {
        val out = ArrayList<YimuSpaceItem>()
        val arr = extractArrayFromPayload(
            payload,
            "tags", "folders", "notebooks", "categories", "spaces", "items", "list", "records", "results",
        )
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj != null) {
                    val name = obj.optString("name")
                        .ifBlank { obj.optString("title") }
                        .ifBlank { obj.optString("tag") }
                        .ifBlank { obj.optString("label") }
                        .ifBlank { obj.optString("folder_name") }
                        .trim()
                        .trimStart('#')
                        .trim()
                    val id = obj.optString("id")
                        .ifBlank { obj.optString("folder_id") }
                        .ifBlank { obj.optString("notebook_id") }
                        .ifBlank { obj.optString("category_id") }
                        .ifBlank { obj.optString("tag_id") }
                        .ifBlank { name }
                        .trim()
                    if (name.isNotBlank()) {
                        out += YimuSpaceItem(id = id, name = name, kind = kind)
                    }
                } else {
                    val str = arr.optString(i).trim().trimStart('#').trim()
                    if (str.isNotBlank()) {
                        out += YimuSpaceItem(id = str, name = str, kind = kind)
                    }
                }
            }
        } else {
            val rawText = payload.optString("rawText").trim()
            if (rawText.isNotBlank()) {
                rawText.lines().forEach { line ->
                    val cleaned = line.trim().removePrefix("- ").removePrefix("* ").trim()
                        .substringBefore(" (").substringBefore("（").trim().trimStart('#').trim()
                    if (cleaned.isNotBlank() && cleaned.length <= 40 && !cleaned.contains("http")) {
                        out += YimuSpaceItem(id = cleaned, name = cleaned, kind = kind)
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

                // 1. 拉取标签列表
                val tagTool = pickTool(
                    session.tools,
                    listOf("list_tags", "get_tags", "find_tags", "search_tags", "tags"),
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

                // 2. 拉取文件夹/笔记本/分类列表
                val folderTool = pickTool(
                    session.tools,
                    listOf("list_folders", "get_folders", "list_notebooks", "get_notebooks", "list_categories", "get_categories"),
                ) { t ->
                    val n = t.name.lowercase()
                    (n.contains("folder") || n.contains("notebook") || n.contains("categor")) &&
                        (n.contains("list") || n.contains("get") || n.contains("find"))
                }
                if (folderTool != null) {
                    runCatching {
                        val payload = session.call(folderTool.name, JSONObject())
                        parseSpacesFromPayload(payload, YimuSpaceItem.KIND_FOLDER).forEach { sp ->
                            collected[sp.storageKey()] = sp
                        }
                    }
                }

                // 3. 若未发现独立标签/目录工具，从最近笔记中提取标签与目录
                if (collected.isEmpty()) {
                    runCatching {
                        val sampleNotes = fetchRemoteNoteList(session, ALL_NOTES_SENTINEL, maxPages = 1)
                        sampleNotes.forEach { n ->
                            n.tags.forEach { t ->
                                val item = YimuSpaceItem(id = t, name = t, kind = YimuSpaceItem.KIND_TAG)
                                collected[item.storageKey()] = item
                            }
                            if (n.folderName.isNotBlank()) {
                                val fid = n.folderId.ifBlank { n.folderName }
                                val item = YimuSpaceItem(id = fid, name = n.folderName, kind = YimuSpaceItem.KIND_FOLDER)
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

    private fun fetchRemoteNoteList(
        session: McpSessionContext,
        spaceKey: String,
        maxPages: Int = 30,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<YimuNoteSummary> {
        val listTool = pickTool(
            session.tools,
            listOf("list_notes", "get_notes", "search_notes", "query_notes", "find_notes", "list_memos", "get_memos"),
        ) { t ->
            val n = t.name.lowercase()
            (n.contains("note") || n.contains("memo")) &&
                (n.contains("list") || n.contains("search") || n.contains("get") || n.contains("find") || n.contains("query")) &&
                !n.contains("detail") && !n.contains("create") && !n.contains("update") && !n.contains("delete")
        } ?: error("一木笔记 MCP 未提供笔记列表/搜索工具（已发现工具：${session.tools.keys.joinToString(", ")}）")

        val (filterKind, filterVal) = parseSpaceFilter(spaceKey)
        val collected = LinkedHashMap<String, YimuNoteSummary>()
        val pageSize = 50
        var page = 1
        var cursor: String? = null

        while (page <= maxPages) {
            val args = JSONObject()
            val pKeys = listTool.paramKeys
            // 分页参数适配
            when {
                "cursor" in pKeys && !cursor.isNullOrBlank() -> args.put("cursor", cursor)
                "page" in pKeys -> args.put("page", page)
                "page_num" in pKeys -> args.put("page_num", page)
                "pageNum" in pKeys -> args.put("pageNum", page)
                "offset" in pKeys -> args.put("offset", (page - 1) * pageSize)
            }
            when {
                "page_size" in pKeys -> args.put("page_size", pageSize)
                "pageSize" in pKeys -> args.put("pageSize", pageSize)
                "limit" in pKeys -> args.put("limit", pageSize)
                "size" in pKeys -> args.put("size", pageSize)
            }
            // 标签或文件夹过滤参数适配
            if (filterKind == YimuSpaceItem.KIND_TAG && !filterVal.isNullOrBlank()) {
                when {
                    "tag" in pKeys -> args.put("tag", filterVal)
                    "tag_name" in pKeys -> args.put("tag_name", filterVal)
                    "tagName" in pKeys -> args.put("tagName", filterVal)
                    "tags" in pKeys -> {
                        if ("tags" in listTool.arrayParamKeys) args.put("tags", JSONArray().put(filterVal))
                        else args.put("tags", filterVal)
                    }
                    "keyword" in pKeys -> args.put("keyword", "#$filterVal")
                    "query" in pKeys -> args.put("query", "#$filterVal")
                }
            } else if (filterKind == YimuSpaceItem.KIND_FOLDER && !filterVal.isNullOrBlank()) {
                when {
                    "folder_id" in pKeys -> args.put("folder_id", filterVal)
                    "folderId" in pKeys -> args.put("folderId", filterVal)
                    "folder" in pKeys -> args.put("folder", filterVal)
                    "notebook_id" in pKeys -> args.put("notebook_id", filterVal)
                    "notebookId" in pKeys -> args.put("notebookId", filterVal)
                    "notebook" in pKeys -> args.put("notebook", filterVal)
                    "category_id" in pKeys -> args.put("category_id", filterVal)
                    "category" in pKeys -> args.put("category", filterVal)
                }
            }

            val payload = session.call(listTool.name, args)
            val arr = extractArrayFromPayload(payload, "notes", "memos", "items", "list", "records", "results")
            val beforeSize = collected.size
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val summary = parseNoteSummary(item) ?: continue
                    // 客户端兜底空间过滤
                    val matchesSpace = when {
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
            }
            val addedThisPage = collected.size - beforeSize
            onProgress(
                (0.08f + 0.08f * (page.toFloat() / maxPages.coerceAtLeast(1))).coerceAtMost(0.16f),
                "正在扫描一木笔记列表（已发现 ${collected.size} 篇）…",
            )

            val nextCursor = payload.optString("next_cursor")
                .ifBlank { payload.optString("nextCursor") }
                .ifBlank { payload.optJSONObject("data")?.optString("next_cursor").orEmpty() }
                .trim()
            val hasMore = payload.optBoolean("has_more", false) ||
                payload.optBoolean("hasMore", false) ||
                payload.optJSONObject("data")?.optBoolean("has_more", false) == true ||
                nextCursor.isNotBlank()

            val supportsPagination = "page" in pKeys || "page_num" in pKeys || "pageNum" in pKeys ||
                "offset" in pKeys || "cursor" in pKeys
            if (!supportsPagination || addedThisPage == 0 || (arr != null && arr.length() < pageSize && !hasMore)) {
                break
            }
            cursor = nextCursor.ifBlank { null }
            page += 1
        }
        return collected.values.toList()
    }

    private fun readRemoteNoteContent(session: McpSessionContext, summary: YimuNoteSummary): String {
        val readTool = pickTool(
            session.tools,
            listOf("get_note", "read_note", "get_note_detail", "note_detail", "get_memo", "read_memo"),
        ) { t ->
            val n = t.name.lowercase()
            (n.contains("note") || n.contains("memo")) &&
                (n.contains("get") || n.contains("read") || n.contains("detail")) &&
                !n.contains("list") && !n.contains("search") && !n.contains("notes")
        }
        if (readTool == null) return summary.content

        val args = JSONObject()
        val pKeys = readTool.paramKeys
        when {
            "note_id" in pKeys -> args.put("note_id", summary.id)
            "noteId" in pKeys -> args.put("noteId", summary.id)
            "memo_id" in pKeys -> args.put("memo_id", summary.id)
            "uuid" in pKeys -> args.put("uuid", summary.id)
            "guid" in pKeys -> args.put("guid", summary.id)
            else -> args.put("id", summary.id)
        }
        return runCatching {
            val payload = session.call(readTool.name, args)
            val dataObj = payload.optJSONObject("data") ?: payload.optJSONObject("note") ?: payload
            val detailContent = dataObj.optString("content")
                .ifBlank { dataObj.optString("markdown") }
                .ifBlank { dataObj.optString("body") }
                .ifBlank { dataObj.optString("text") }
                .ifBlank { payload.optString("content") }
                .ifBlank { payload.optString("rawText") }
                .trim()
            detailContent.ifBlank { summary.content }
        }.getOrDefault(summary.content)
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
                listOf("update_note", "edit_note", "modify_note", "update_memo", "edit_memo"),
            ) { t ->
                val n = t.name.lowercase()
                (n.contains("note") || n.contains("memo")) && (n.contains("update") || n.contains("edit") || n.contains("modify"))
            }
        } else null

        val createTool = pickTool(
            session.tools,
            listOf("create_note", "add_note", "new_note", "save_note", "write_note", "create_memo", "add_memo"),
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
                "note_id" in pKeys -> args.put("note_id", existingRemoteId)
                "noteId" in pKeys -> args.put("noteId", existingRemoteId)
                "memo_id" in pKeys -> args.put("memo_id", existingRemoteId)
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
            if (mergedTags.isNotEmpty() && "tags" !in pKeys && "tag" !in pKeys && "tag_names" !in pKeys) {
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

        if (mergedTags.isNotEmpty()) {
            when {
                "tags" in pKeys -> {
                    if ("tags" in targetTool.arrayParamKeys) args.put("tags", JSONArray(mergedTags))
                    else args.put("tags", mergedTags.joinToString(","))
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
                "folder_id" in pKeys -> args.put("folder_id", filterVal)
                "folderId" in pKeys -> args.put("folderId", filterVal)
                "folder" in pKeys -> args.put("folder", filterVal)
                "notebook_id" in pKeys -> args.put("notebook_id", filterVal)
                "notebookId" in pKeys -> args.put("notebookId", filterVal)
                "notebook" in pKeys -> args.put("notebook", filterVal)
                "category_id" in pKeys -> args.put("category_id", filterVal)
                "category" in pKeys -> args.put("category", filterVal)
            }
        }

        val resp = session.call(targetTool.name, args)
        val dataObj = resp.optJSONObject("data") ?: resp.optJSONObject("note") ?: resp
        val returnedId = dataObj.optString("id")
            .ifBlank { dataObj.optString("note_id") }
            .ifBlank { dataObj.optString("noteId") }
            .ifBlank { dataObj.optString("uuid") }
            .ifBlank { resp.optString("id") }
            .ifBlank { resp.optString("note_id") }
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

                    remoteNotes.forEachIndexed { idx, item ->
                        val ratio = 0.16f + 0.42f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                        onProgress(ratio, "正在拉取一木笔记 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                        val existing = byRemote[item.id]
                        val existingLocalNote = existing?.let { localById[it.localNoteId] }
                        if (existing != null && existingLocalNote != null &&
                            item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                        ) {
                            skipped += 1
                            return@forEachIndexed
                        }

                        val body = readRemoteNoteContent(session, item).trim()
                        if (item.title.isBlank() && body.isBlank()) {
                            skipped += 1
                            return@forEachIndexed
                        }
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

                        val tags = repository.getTagsForNote(localNote.id).map { it.path }
                        val remoteId = createOrUpdateRemoteNote(
                            session = session,
                            existingRemoteId = existing?.remoteId,
                            title = title,
                            bodyMarkdown = md,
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
                        delay(60L)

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
            val spaceKey = normalizeSpaceKey(targetSpaceOrAll)
            withMcpSession(cfg.resolvedEndpoint(), cfg.apiToken) { session ->
                createOrUpdateRemoteNote(
                    session = session,
                    existingRemoteId = null,
                    title = title,
                    bodyMarkdown = md,
                    tags = tags,
                    spaceKey = spaceKey,
                )
            }
        }
    }
}
