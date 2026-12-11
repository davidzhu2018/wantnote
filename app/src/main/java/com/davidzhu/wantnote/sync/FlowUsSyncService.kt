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
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.43.0：FlowUs（息流）官方云端 MCP + 密钥 双向同步服务。
 *
 * 官方接入指南：https://flowus.cn/share/52c5848e-83cb-4d39-a4d2-7ad7c1cd1b4e
 * - 默认 MCP 端点：`https://mcp.flowus.cn/message`（密钥拼接为 `https://mcp.flowus.cn/message?token=<密钥>`）
 * - 支持直接粘贴纯密钥、完整带 `?token=` 的 MCP URL 或 `mcpServers` JSON 配置片段
 * - 动态通过 MCP `tools/list` 发现搜索、读取页面/块、创建与更新页面工具
 * - 支持单向拉取到想记、创建单向/双向同步规则、跨平台桥接互联与单笔记发送
 */
data class FlowUsSpaceItem(
    val id: String,
    val name: String,
)

data class FlowUsPageItem(
    val id: String,
    val title: String,
    val parentId: String = "",
    val url: String = "",
    val updatedAtMs: Long = 0L,
    val inlineContent: String = "",
)

data class FlowUsConfig(
    val endpoint: String = DEFAULT_MCP_ENDPOINT,
    val apiToken: String = "",
    val workspaceLabel: String = "",
    val cachedSpaces: List<FlowUsSpaceItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedEndpoint(): String = endpoint.trim().ifBlank { DEFAULT_MCP_ENDPOINT }

    fun isConfigured(): Boolean = apiToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_MCP_ENDPOINT = "https://mcp.flowus.cn/message"
        const val MCP_GUIDE_URL = "https://flowus.cn/share/52c5848e-83cb-4d39-a4d2-7ad7c1cd1b4e"
        const val DEVELOPER_CENTER_URL = "https://flowus.cn"
    }
}

object FlowUsConfigStore {
    private const val PREF_NAME = "wantnote_flowus_prefs"
    private const val KEY_TOKEN_ENC = "flowus_token_enc"
    private const val KEY_META_JSON = "flowus_meta_json"
    private const val KEY_ALIAS = "wantnote_flowus_aes_v1"

    private val _state = MutableStateFlow(FlowUsConfig())

    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<FlowUsConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): FlowUsConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: FlowUsConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.apiToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, FlowUsConfig())
    }

    internal fun toMetaJson(config: FlowUsConfig): String = JSONObject().apply {
        put("endpoint", config.resolvedEndpoint())
        put("workspaceLabel", config.workspaceLabel)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedSpaces", JSONArray().apply {
            config.cachedSpaces.forEach { sp ->
                put(JSONObject().apply {
                    put("id", sp.id)
                    put("name", sp.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiToken: String): FlowUsConfig {
        if (raw.isBlank()) return FlowUsConfig(apiToken = apiToken)
        return runCatching {
            val o = JSONObject(raw)
            val spaces = ArrayList<FlowUsSpaceItem>()
            o.optJSONArray("cachedSpaces")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        spaces += FlowUsSpaceItem(id = id, name = name)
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
            val savedEp = o.optString("endpoint").trim()
            val resolvedEp = if (savedEp.startsWith("http://", ignoreCase = true) || savedEp.startsWith("https://", ignoreCase = true)) {
                savedEp
            } else {
                FlowUsConfig.DEFAULT_MCP_ENDPOINT
            }
            FlowUsConfig(
                endpoint = resolvedEp,
                apiToken = apiToken,
                workspaceLabel = o.optString("workspaceLabel").trim(),
                cachedSpaces = spaces,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrDefault(FlowUsConfig(apiToken = apiToken))
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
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
        val key = getOrCreateKey() ?: return "PLAIN:$plain"
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val out = ByteArray(1 + iv.size + enc.size)
            out[0] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 1, iv.size)
            System.arraycopy(enc, 0, out, 1 + iv.size, enc.size)
            "ENC:" + Base64.encodeToString(out, Base64.NO_WRAP)
        }.getOrElse { "PLAIN:$plain" }
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isEmpty()) return ""
        if (stored.startsWith("PLAIN:")) return stored.removePrefix("PLAIN:")
        if (!stored.startsWith("ENC:")) return stored
        val key = getOrCreateKey() ?: return ""
        return runCatching {
            val raw = Base64.decode(stored.removePrefix("ENC:"), Base64.NO_WRAP)
            val ivLen = raw[0].toInt() and 0xFF
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val data = raw.copyOfRange(1 + ivLen, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrDefault("")
    }
}

object FlowUsSyncService {
    const val ALL_PAGES_SENTINEL = "__ALL__"
    private const val JSON_MIME = "application/json; charset=utf-8"
    private val rpcCounter = AtomicInteger(1)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal data class FlowUsMcpTool(
        val name: String,
        val description: String,
        val propertyKeys: Set<String>,
        val requiredKeys: Set<String>,
    )

    private class McpSession(
        val baseEndpoint: String,
        val apiToken: String,
        var sessionId: String? = null,
        var tools: Map<String, FlowUsMcpTool> = emptyMap(),
    )

    fun normalizeSpaceKey(raw: String?): String {
        val t = raw?.trim().orEmpty()
        return if (
            t.isBlank() ||
            t.equals("ALL", ignoreCase = true) ||
            t.equals(ALL_PAGES_SENTINEL, ignoreCase = true) ||
            t.equals("DEFAULT", ignoreCase = true) ||
            t.equals("ROOT", ignoreCase = true)
        ) {
            ALL_PAGES_SENTINEL
        } else {
            t
        }
    }

    fun availableSpaceOptions(cfg: FlowUsConfig): List<Pair<String, String>> {
        val out = mutableListOf(ALL_PAGES_SENTINEL to "全部授权页面（默认）")
        val seen = LinkedHashSet<String>().apply { add(ALL_PAGES_SENTINEL) }
        cfg.cachedSpaces.forEach { sp ->
            if (sp.id.isNotBlank() && seen.add(sp.id)) {
                out += (sp.id to sp.name.ifBlank { sp.id })
            }
        }
        return out
    }

    /**
     * 解析用户输入的 MCP 端点与密钥：
     * - 支持直接输入纯密钥；
     * - 支持粘贴 `https://mcp.flowus.cn/message?token=<密钥>`（自动拆分 base URL 与 token）；
     * - 支持粘贴包含 `mcpServers` 的完整 JSON 配置片段。
     */
    internal fun parseEndpointAndToken(rawEndpoint: String, rawTokenInput: String): Pair<String, String> {
        var ep = rawEndpoint.trim()
        var tok = rawTokenInput.trim()

        fun extractFromUrl(urlStr: String) {
            val qIdx = urlStr.indexOf('?')
            if (qIdx < 0) return
            val base = urlStr.substring(0, qIdx).trim()
            val query = urlStr.substring(qIdx + 1)
            val pairs = query.split('&')
            val remaining = mutableListOf<String>()
            for (pair in pairs) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq).trim()
                    val v = runCatching { URLDecoder.decode(pair.substring(eq + 1).trim(), "UTF-8") }.getOrElse { pair.substring(eq + 1).trim() }
                    if (k.equals("token", ignoreCase = true) || k.equals("api_key", ignoreCase = true) || k.equals("key", ignoreCase = true)) {
                        if (v.isNotBlank() && tok.isBlank()) tok = v
                        else if (v.isNotBlank() && tok.startsWith("http", ignoreCase = true)) tok = v
                        continue
                    }
                }
                if (pair.isNotBlank()) remaining += pair
            }
            if (base.startsWith("http://", ignoreCase = true) || base.startsWith("https://", ignoreCase = true)) {
                ep = if (remaining.isEmpty()) base else "$base?${remaining.joinToString("&")}"
            }
        }

        // 1. JSON 片段解析
        if (tok.startsWith("{")) {
            runCatching {
                val root = JSONObject(tok)
                val servers = root.optJSONObject("mcpServers") ?: root
                val keys = servers.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val obj = servers.optJSONObject(k) ?: continue
                    val u = obj.optString("url").ifBlank { obj.optString("serverUrl") }.trim()
                    if (u.startsWith("http", ignoreCase = true)) {
                        ep = u
                        tok = ""
                        extractFromUrl(u)
                    }
                    val headers = obj.optJSONObject("headers")
                    val auth = headers?.optString("Authorization").orEmpty().trim()
                    if (auth.isNotBlank()) {
                        tok = auth.removePrefix("Bearer ").removePrefix("bearer ").trim()
                    }
                    val directTok = obj.optString("token").ifBlank { obj.optString("apiKey") }.trim()
                    if (directTok.isNotBlank()) tok = directTok
                    break
                }
            }
        }

        // 2. 如果把带 ?token= 的完整地址直接贴到了密钥输入框
        if (tok.startsWith("http://", ignoreCase = true) || tok.startsWith("https://", ignoreCase = true)) {
            val rawUrl = tok
            tok = ""
            extractFromUrl(rawUrl)
        }

        // 3. 如果端点框本身带有 ?token=
        if (ep.startsWith("http://", ignoreCase = true) || ep.startsWith("https://", ignoreCase = true)) {
            extractFromUrl(ep)
        }

        tok = tok.removePrefix("Bearer ").removePrefix("bearer ").trim()
        if (ep.isBlank() || !(ep.startsWith("http://", ignoreCase = true) || ep.startsWith("https://", ignoreCase = true))) {
            ep = FlowUsConfig.DEFAULT_MCP_ENDPOINT
        }
        return ep to tok
    }

    /** 构造 FlowUs 官方 MCP + 密钥请求地址：`https://mcp.flowus.cn/message?token=<密钥>`。 */
    internal fun buildRequestUrl(baseEndpoint: String, token: String): String {
        val cleanEp = baseEndpoint.trim().ifBlank { FlowUsConfig.DEFAULT_MCP_ENDPOINT }
        val cleanTok = token.trim()
        if (cleanTok.isBlank()) return cleanEp
        if (cleanEp.contains("token=", ignoreCase = true)) return cleanEp
        val sep = if (cleanEp.contains("?")) "&" else "?"
        val encoded = URLEncoder.encode(cleanTok, "UTF-8")
        return "$cleanEp${sep}token=$encoded"
    }

    private fun openSession(endpoint: String, token: String): McpSession {
        val session = McpSession(baseEndpoint = endpoint, apiToken = token)
        val initParams = JSONObject()
            .put("protocolVersion", "2024-11-05")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "wantnote-android").put("version", "0.43.0"))
        rpcRequest(session, "initialize", initParams, expectResponse = true)
        runCatching { rpcRequest(session, "notifications/initialized", JSONObject(), expectResponse = false) }
        val toolsResp = rpcRequest(session, "tools/list", JSONObject(), expectResponse = true)
        val toolMap = LinkedHashMap<String, FlowUsMcpTool>()
        val toolsArr = toolsResp?.optJSONArray("tools")
        if (toolsArr != null) {
            for (i in 0 until toolsArr.length()) {
                val t = toolsArr.optJSONObject(i) ?: continue
                val name = t.optString("name").trim()
                if (name.isBlank()) continue
                val schema = t.optJSONObject("inputSchema")
                val props = LinkedHashSet<String>()
                schema?.optJSONObject("properties")?.keys()?.forEachRemaining { props += it }
                val reqs = LinkedHashSet<String>()
                schema?.optJSONArray("required")?.let { rArr ->
                    for (j in 0 until rArr.length()) {
                        val rk = rArr.optString(j).trim()
                        if (rk.isNotBlank()) reqs += rk
                    }
                }
                toolMap[name] = FlowUsMcpTool(
                    name = name,
                    description = t.optString("description").trim(),
                    propertyKeys = props,
                    requiredKeys = reqs,
                )
            }
        }
        session.tools = toolMap
        return session
    }

    private fun rpcRequest(
        session: McpSession,
        method: String,
        params: JSONObject,
        expectResponse: Boolean = true,
    ): JSONObject? {
        val reqObj = JSONObject().apply {
            put("jsonrpc", "2.0")
            if (expectResponse) put("id", rpcCounter.getAndIncrement())
            put("method", method)
            put("params", params)
        }
        val url = buildRequestUrl(session.baseEndpoint, session.apiToken)
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Content-Type", JSON_MIME)
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", "Bearer ${session.apiToken}")
            .header("User-Agent", "WantNote-Android/0.43.0")
        session.sessionId?.takeIf { it.isNotBlank() }?.let {
            reqBuilder.header("Mcp-Session-Id", it)
        }
        val request = reqBuilder
            .post(reqObj.toString().toRequestBody(JSON_MIME.toMediaType()))
            .build()

        httpClient.newCall(request).execute().use { resp ->
            resp.header("Mcp-Session-Id")?.trim()?.takeIf { it.isNotBlank() }?.let {
                session.sessionId = it
            }
            val code = resp.code
            val rawBody = resp.body?.string().orEmpty()
            if (code == 401 || code == 403) {
                throw IllegalStateException("FlowUs 鉴权失败（HTTP $code）：请检查密钥是否完整有效，并在 FlowUs 目标页面右上角授权该外部应用")
            }
            if (code !in 200..299) {
                val detail = rawBody.take(180).ifBlank { resp.message }
                throw IllegalStateException("FlowUs MCP 请求失败（HTTP $code）：$detail")
            }
            if (!expectResponse || rawBody.isBlank()) return null

            val jsonObj = parseMcpResponseBody(rawBody)
                ?: throw IllegalStateException("FlowUs MCP 返回了无法解析的响应格式")
            jsonObj.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                throw IllegalStateException("FlowUs MCP 返回错误：$msg")
            }
            return jsonObj.optJSONObject("result") ?: jsonObj
        }
    }

    internal fun parseMcpResponseBody(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrNull()
        }
        // SSE text/event-stream: 提取最后一个带 result / error 的 data: JSON 帧
        var lastValid: JSONObject? = null
        trimmed.lines().forEach { line ->
            val l = line.trim()
            if (l.startsWith("data:")) {
                val data = l.removePrefix("data:").trim()
                if (data.startsWith("{")) {
                    runCatching { JSONObject(data) }.getOrNull()?.let { obj ->
                        lastValid = obj
                        if (obj.has("result") || obj.has("error")) {
                            return@forEach
                        }
                    }
                }
            }
        }
        return lastValid
    }

    private fun callTool(session: McpSession, toolName: String, arguments: JSONObject): JSONObject {
        val params = JSONObject()
            .put("name", toolName)
            .put("arguments", arguments)
        val result = rpcRequest(session, "tools/call", params, expectResponse = true)
            ?: return JSONObject()
        if (result.optBoolean("isError", false)) {
            val errText = extractToolText(result).ifBlank { "工具 $toolName 调用失败" }
            throw IllegalStateException(errText)
        }
        return unwrapToolPayload(result)
    }

    internal fun extractToolText(result: JSONObject): String {
        val contentArr = result.optJSONArray("content") ?: return result.optString("text")
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val item = contentArr.optJSONObject(i) ?: continue
            val t = item.optString("text")
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(t)
            }
        }
        return sb.toString().trim()
    }

    internal fun unwrapToolPayload(result: JSONObject): JSONObject {
        result.optJSONObject("structuredContent")?.let { return it }
        val text = extractToolText(result)
        if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()?.let { return it }
        }
        if (text.startsWith("[")) {
            runCatching { JSONArray(text) }.getOrNull()?.let { arr ->
                return JSONObject().put("items", arr)
            }
        }
        return JSONObject().put("rawText", text)
    }

    // ==================== 1. 连接验证与页面/空间发现 ====================

    suspend fun verifyAndFetchSpaces(
        context: Context,
        rawTokenInput: String,
        rawEndpoint: String = FlowUsConfig.DEFAULT_MCP_ENDPOINT,
    ): Result<List<FlowUsSpaceItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val (ep, token) = parseEndpointAndToken(rawEndpoint, rawTokenInput)
            require(token.isNotBlank()) { "请先填写 FlowUs 开发者密钥" }
            val session = openSession(ep, token)
            require(session.tools.isNotEmpty()) { "已连接到 FlowUs MCP，但未返回可用工具列表，请检查密钥权限" }

            var workspaceLabel = ""
            // 尝试查询当前工作区/身份信息
            val whoamiTool = session.tools.values.firstOrNull { t ->
                val n = t.name.lowercase()
                n.contains("whoami") || n.contains("workspace") || n.contains("user_me") || n.contains("get_me") || n.contains("get_self")
            }
            if (whoamiTool != null) {
                runCatching {
                    val info = callTool(session, whoamiTool.name, JSONObject())
                    workspaceLabel = info.optString("name")
                        .ifBlank { info.optString("workspace_name") }
                        .ifBlank { info.optString("title") }
                        .ifBlank { info.optJSONObject("user")?.optString("name").orEmpty() }
                        .ifBlank { info.optJSONObject("data")?.optString("name").orEmpty() }
                        .trim()
                }
            }

            val pages = discoverPages(session, parentSpaceId = ALL_PAGES_SENTINEL)
            val spaces = LinkedHashMap<String, FlowUsSpaceItem>()
            pages.forEach { p ->
                if (p.id.isNotBlank()) {
                    spaces.putIfAbsent(p.id, FlowUsSpaceItem(id = p.id, name = p.title.ifBlank { p.id }))
                }
            }

            val existing = FlowUsConfigStore.load(context)
            val savedSpaces = spaces.values.toList()
            FlowUsConfigStore.save(
                context,
                existing.copy(
                    endpoint = ep,
                    apiToken = token,
                    workspaceLabel = workspaceLabel.ifBlank { existing.workspaceLabel },
                    cachedSpaces = savedSpaces,
                ),
            )
            savedSpaces
        }
    }

    private fun discoverPages(session: McpSession, parentSpaceId: String): List<FlowUsPageItem> {
        val normSpace = normalizeSpaceKey(parentSpaceId)
        val out = LinkedHashMap<String, FlowUsPageItem>()

        // 1. 若指定了父页面/空间，优先尝试读取其子页面/子块
        if (normSpace != ALL_PAGES_SENTINEL) {
            val childTools = session.tools.values.filter { t ->
                val n = t.name.lowercase()
                (n.contains("child") || n.contains("list_page") || n.contains("sub") || n.contains("block")) &&
                    !n.contains("append") && !n.contains("create") && !n.contains("delete") && !n.contains("update")
            }
            for (tool in childTools.take(3)) {
                val args = JSONObject()
                when {
                    "page_id" in tool.propertyKeys -> args.put("page_id", normSpace)
                    "block_id" in tool.propertyKeys -> args.put("block_id", normSpace)
                    "parent_id" in tool.propertyKeys -> args.put("parent_id", normSpace)
                    "id" in tool.propertyKeys -> args.put("id", normSpace)
                }
                if ("page_size" in tool.propertyKeys) args.put("page_size", 50)
                runCatching {
                    val payload = callTool(session, tool.name, args)
                    parsePagesFromPayload(payload, defaultParentId = normSpace).forEach { p ->
                        out.putIfAbsent(p.id, p)
                    }
                }
                if (out.isNotEmpty()) break
            }
            // 也把选中的页面本身加入候选（用户可能就是想拉取该单页）
            out.putIfAbsent(normSpace, FlowUsPageItem(id = normSpace, title = "", parentId = normSpace))
            if (out.size > 1) return out.values.toList()
        }

        // 2. 通用搜索/列举工具（search / list_pages / query）
        val searchTools = session.tools.values.filter { t ->
            val n = t.name.lowercase()
            (n.contains("search") || n.contains("list_page") || n.contains("list_doc") || n.contains("get_pages") || n.contains("recent")) &&
                !n.contains("delete") && !n.contains("create") && !n.contains("update") && !n.contains("database")
        }.sortedByDescending { t ->
            val n = t.name.lowercase()
            when {
                n == "search" || n == "flowus_search" || n.contains("search_page") -> 100
                n.contains("list_page") -> 90
                n.contains("search") -> 80
                else -> 50
            }
        }

        for (tool in searchTools.take(4)) {
            val args = JSONObject()
            if ("query" in tool.propertyKeys) args.put("query", "")
            if ("keyword" in tool.propertyKeys) args.put("keyword", "")
            if ("page_size" in tool.propertyKeys) args.put("page_size", 50)
            if ("limit" in tool.propertyKeys) args.put("limit", 50)
            if (normSpace != ALL_PAGES_SENTINEL) {
                if ("parent_id" in tool.propertyKeys) args.put("parent_id", normSpace)
                if ("page_id" in tool.propertyKeys) args.put("page_id", normSpace)
            }
            runCatching {
                val payload = callTool(session, tool.name, args)
                parsePagesFromPayload(payload).forEach { p ->
                    if (normSpace == ALL_PAGES_SENTINEL || p.id == normSpace || p.parentId == normSpace) {
                        out.putIfAbsent(p.id, p)
                    }
                }
            }
            if (out.isNotEmpty()) break
        }
        return out.values.toList()
    }

    internal fun parsePagesFromPayload(payload: JSONObject, defaultParentId: String = ""): List<FlowUsPageItem> {
        val out = LinkedHashMap<String, FlowUsPageItem>()

        fun extractTitle(obj: JSONObject): String {
            obj.optString("title").trim().takeIf { it.isNotBlank() && !it.startsWith("{") && !it.startsWith("[") }?.let { return it }
            obj.optString("name").trim().takeIf { it.isNotBlank() }?.let { return it }
            // Notion/FlowUs properties.title.title[].plain_text
            obj.optJSONObject("properties")?.let { props ->
                val keys = props.keys()
                while (keys.hasNext()) {
                    val prop = props.optJSONObject(keys.next()) ?: continue
                    val tArr = prop.optJSONArray("title") ?: continue
                    val joined = extractRichText(tArr)
                    if (joined.isNotBlank()) return joined
                }
            }
            obj.optJSONObject("child_page")?.optString("title")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
            obj.optJSONArray("title")?.let { arr ->
                val joined = extractRichText(arr)
                if (joined.isNotBlank()) return joined
            }
            return ""
        }

        fun walk(node: Any?) {
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) walk(node.opt(i))
                }
                is JSONObject -> {
                    val objType = node.optString("object").ifBlank { node.optString("type") }.lowercase()
                    val id = node.optString("id")
                        .ifBlank { node.optString("page_id") }
                        .ifBlank { node.optString("uuid") }
                        .trim()
                    val isPageLike = objType == "page" || objType == "child_page" || objType == "document" || objType == "doc" ||
                        (id.isNotBlank() && (node.has("properties") || node.has("title") || node.has("url")) &&
                            objType != "database" && objType != "user" && objType != "workspace" && objType != "paragraph" && objType != "block")
                    if (isPageLike && id.isNotBlank()) {
                        val title = extractTitle(node).ifBlank { "FlowUs 页面" }
                        val parentObj = node.optJSONObject("parent")
                        val parentId = node.optString("parent_id")
                            .ifBlank { parentObj?.optString("page_id").orEmpty() }
                            .ifBlank { parentObj?.optString("block_id").orEmpty() }
                            .ifBlank { defaultParentId }
                            .trim()
                        val url = node.optString("url").trim()
                        val inline = node.optString("markdown")
                            .ifBlank { node.optString("content") }
                            .trim()
                        out.putIfAbsent(
                            id,
                            FlowUsPageItem(
                                id = id,
                                title = title,
                                parentId = parentId,
                                url = url,
                                inlineContent = inline,
                            ),
                        )
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k == "results" || k == "items" || k == "pages" || k == "data" || k == "children" || k == "blocks" || k == "list" || k == "nodes") {
                            walk(node.opt(k))
                        }
                    }
                }
            }
        }

        walk(payload)

        // 兜底：若返回的是纯文本/Markdown 链接列表（如 `- [页面名](https://flowus.cn/...)` 或 `(id: xxx)`）
        val rawText = payload.optString("rawText").trim()
        if (out.isEmpty() && rawText.isNotBlank()) {
            val mdLinkRegex = Regex("""\[([^\]]+)\]\((https?://[^)]*flowus\.cn/[^)]+)\)""")
            mdLinkRegex.findAll(rawText).forEach { m ->
                val title = m.groupValues[1].trim()
                val url = m.groupValues[2].trim()
                val idMatch = Regex("""([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})""").find(url)
                val id = idMatch?.groupValues?.get(1) ?: url.substringAfterLast('/').substringBefore('?').trim()
                if (id.isNotBlank()) {
                    out.putIfAbsent(id, FlowUsPageItem(id = id, title = title.ifBlank { id }, parentId = defaultParentId, url = url))
                }
            }
        }
        return out.values.toList()
    }

    internal fun extractRichText(arr: JSONArray?): String {
        if (arr == null) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val plain = item.optString("plain_text")
                .ifBlank { item.optJSONObject("text")?.optString("content").orEmpty() }
            val href = item.optString("href")
                .ifBlank { item.optJSONObject("text")?.optJSONObject("link")?.optString("url").orEmpty() }
            val ann = item.optJSONObject("annotations")
            var piece = plain
            if (piece.isNotEmpty() && ann != null) {
                if (ann.optBoolean("code", false)) piece = "`$piece`"
                if (ann.optBoolean("bold", false)) piece = "**$piece**"
                if (ann.optBoolean("italic", false)) piece = "*$piece*"
                if (ann.optBoolean("strikethrough", false)) piece = "~~$piece~~"
            }
            if (href.isNotBlank() && piece.isNotBlank()) {
                piece = "[$piece]($href)"
            }
            sb.append(piece)
        }
        return sb.toString()
    }

    /** 将 FlowUs / Notion 风格的 blocks 数组或 Markdown 响应转换为干净的 Markdown 正文。 */
    internal fun blocksPayloadToMarkdown(payload: JSONObject): String {
        payload.optString("markdown").trim().takeIf { it.isNotBlank() }?.let { return it }
        payload.optString("content").trim().takeIf { it.isNotBlank() && !it.startsWith("{") && !it.startsWith("[") }?.let { return it }
        payload.optString("rawText").trim().takeIf { it.isNotBlank() }?.let { return it }

        val blocks = payload.optJSONArray("results")
            ?: payload.optJSONArray("blocks")
            ?: payload.optJSONArray("children")
            ?: payload.optJSONArray("items")
            ?: payload.optJSONObject("data")?.let { d ->
                d.optJSONArray("results") ?: d.optJSONArray("blocks") ?: d.optJSONArray("children")
            }
            ?: return ""

        val lines = mutableListOf<String>()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            val type = b.optString("type").lowercase()
            val data = b.optJSONObject(type) ?: b
            val rich = extractRichText(data.optJSONArray("rich_text") ?: data.optJSONArray("text"))
            when (type) {
                "heading_1", "h1" -> if (rich.isNotBlank()) lines += "# $rich"
                "heading_2", "h2" -> if (rich.isNotBlank()) lines += "## $rich"
                "heading_3", "h3" -> if (rich.isNotBlank()) lines += "### $rich"
                "bulleted_list_item", "bullet_list" -> if (rich.isNotBlank()) lines += "- $rich"
                "numbered_list_item", "ordered_list" -> if (rich.isNotBlank()) lines += "1. $rich"
                "to_do", "todo" -> {
                    val checked = data.optBoolean("checked", false)
                    if (rich.isNotBlank()) lines += "- [${if (checked) "x" else " "}] $rich"
                }
                "quote", "callout" -> if (rich.isNotBlank()) lines += "> $rich"
                "code" -> {
                    val lang = data.optString("language").trim()
                    lines += "```$lang\n$rich\n```"
                }
                "divider" -> lines += "---"
                "image" -> {
                    val url = data.optJSONObject("external")?.optString("url")
                        ?: data.optJSONObject("file")?.optString("url")
                        ?: data.optString("url")
                    if (!url.isNullOrBlank()) lines += "![](${url.trim()})"
                }
                "bookmark" -> {
                    val url = data.optString("url").trim()
                    if (url.isNotBlank()) lines += "[$url]($url)"
                }
                else -> if (rich.isNotBlank()) lines += rich
            }
        }
        return lines.joinToString("\n\n").trim()
    }

    private fun fetchPageContent(session: McpSession, page: FlowUsPageItem): Pair<String, String> {
        var title = page.title
        if (page.inlineContent.isNotBlank()) {
            return title.ifBlank { "FlowUs 页面" } to page.inlineContent
        }
        val readTools = session.tools.values.filter { t ->
            val n = t.name.lowercase()
            (n.contains("block") && (n.contains("child") || n.contains("get") || n.contains("list") || n.contains("read"))) ||
                (n.contains("page") && (n.contains("content") || n.contains("read") || n.contains("get") || n.contains("markdown")))
        }.sortedByDescending { t ->
            val n = t.name.lowercase()
            when {
                n.contains("content") || n.contains("markdown") -> 100
                n.contains("child") -> 90
                n.contains("read_page") -> 85
                else -> 60
            }
        }

        for (tool in readTools.take(3)) {
            val args = JSONObject()
            when {
                "page_id" in tool.propertyKeys -> args.put("page_id", page.id)
                "block_id" in tool.propertyKeys -> args.put("block_id", page.id)
                "id" in tool.propertyKeys -> args.put("id", page.id)
                "uuid" in tool.propertyKeys -> args.put("uuid", page.id)
            }
            if ("page_size" in tool.propertyKeys) args.put("page_size", 100)
            val md = runCatching {
                val payload = callTool(session, tool.name, args)
                if (title.isBlank()) {
                    parsePagesFromPayload(payload).firstOrNull()?.title?.takeIf { it.isNotBlank() }?.let { title = it }
                }
                blocksPayloadToMarkdown(payload)
            }.getOrDefault("")
            if (md.isNotBlank()) {
                return title.ifBlank { "FlowUs 页面" } to md
            }
        }
        return title.ifBlank { "FlowUs 页面" } to ""
    }

    private fun pushPageToFlowUs(
        session: McpSession,
        parentSpaceId: String,
        title: String,
        markdown: String,
        existingRemotePageId: String? = null,
    ): String {
        val normParent = normalizeSpaceKey(parentSpaceId)

        // 1. 若已有映射且存在更新工具，优先尝试更新/追加
        if (!existingRemotePageId.isNullOrBlank()) {
            val updateTool = session.tools.values.firstOrNull { t ->
                val n = t.name.lowercase()
                (n.contains("update_page") || n.contains("update_content") || n.contains("edit_page") || n.contains("replace")) &&
                    !n.contains("database")
            }
            if (updateTool != null) {
                val args = buildWriteArguments(updateTool, existingRemotePageId, normParent, title, markdown, isUpdate = true)
                val ok = runCatching { callTool(session, updateTool.name, args) }.isSuccess
                if (ok) return existingRemotePageId
            }
        }

        // 2. 新建页面工具
        val createTool = session.tools.values.filter { t ->
            val n = t.name.lowercase()
            (n.contains("create_page") || n.contains("create_doc") || n.contains("new_page") || n.contains("add_page") || n.contains("write_page")) &&
                !n.contains("database")
        }.sortedByDescending { t ->
            val n = t.name.lowercase()
            when {
                n == "create_page" || n == "flowus_create_page" -> 100
                n.contains("create_page") -> 90
                else -> 60
            }
        }.firstOrNull()
            ?: throw IllegalStateException("FlowUs MCP 未暴露创建页面工具，请在开发者中心确认已勾选「插入/更新内容」权限")

        val args = buildWriteArguments(createTool, null, normParent, title, markdown, isUpdate = false)
        val resp = callTool(session, createTool.name, args)
        val createdId = resp.optString("id")
            .ifBlank { resp.optString("page_id") }
            .ifBlank { resp.optJSONObject("data")?.optString("id").orEmpty() }
            .ifBlank { resp.optJSONObject("data")?.optString("page_id").orEmpty() }
            .trim()
            .ifBlank { "flowus_${System.currentTimeMillis()}" }

        // 若 create_page 本身不支持直接传 content/markdown，则尝试通过 append_block_children 写入正文
        val hasContentArg = createTool.propertyKeys.any {
            it.equals("content", ignoreCase = true) ||
                it.equals("markdown", ignoreCase = true) ||
                it.equals("body", ignoreCase = true) ||
                it.equals("children", ignoreCase = true)
        }
        if (!hasContentArg && markdown.isNotBlank() && !createdId.startsWith("flowus_")) {
            val appendTool = session.tools.values.firstOrNull { t ->
                val n = t.name.lowercase()
                n.contains("append") && (n.contains("block") || n.contains("child") || n.contains("content"))
            }
            if (appendTool != null) {
                runCatching {
                    val appendArgs = buildWriteArguments(appendTool, createdId, normParent, title, markdown, isUpdate = true)
                    callTool(session, appendTool.name, appendArgs)
                }
            }
        }
        return createdId
    }

    private fun buildWriteArguments(
        tool: FlowUsMcpTool,
        targetPageId: String?,
        parentSpaceId: String,
        title: String,
        markdown: String,
        isUpdate: Boolean,
    ): JSONObject {
        val args = JSONObject()
        val props = tool.propertyKeys
        if (isUpdate && !targetPageId.isNullOrBlank()) {
            when {
                "page_id" in props -> args.put("page_id", targetPageId)
                "block_id" in props -> args.put("block_id", targetPageId)
                "id" in props -> args.put("id", targetPageId)
            }
        } else if (parentSpaceId != ALL_PAGES_SENTINEL) {
            when {
                "parent_id" in props -> args.put("parent_id", parentSpaceId)
                "parent_page_id" in props -> args.put("parent_page_id", parentSpaceId)
                "page_id" in props -> args.put("page_id", parentSpaceId)
                "parent" in props -> args.put("parent", JSONObject().put("type", "page_id").put("page_id", parentSpaceId))
            }
        }
        when {
            "title" in props -> args.put("title", title)
            "name" in props -> args.put("name", title)
            "properties" in props -> args.put(
                "properties",
                JSONObject().put(
                    "title",
                    JSONObject().put(
                        "title",
                        JSONArray().put(JSONObject().put("text", JSONObject().put("content", title))),
                    ),
                ),
            )
        }
        when {
            "markdown" in props -> args.put("markdown", markdown)
            "content" in props -> args.put("content", markdown)
            "body" in props -> args.put("body", markdown)
            "text" in props -> args.put("text", markdown)
            "children" in props -> args.put("children", markdownToFlowUsBlocks(markdown))
        }
        return args
    }

    internal fun markdownToFlowUsBlocks(markdown: String): JSONArray {
        val arr = JSONArray()
        markdown.replace("\r\n", "\n").split("\n").forEach { rawLine ->
            val line = rawLine.trimEnd()
            if (line.isBlank()) return@forEach
            val (type, text) = when {
                line.startsWith("### ") -> "heading_3" to line.removePrefix("### ").trim()
                line.startsWith("## ") -> "heading_2" to line.removePrefix("## ").trim()
                line.startsWith("# ") -> "heading_1" to line.removePrefix("# ").trim()
                line.startsWith("- [x] ") || line.startsWith("- [X] ") -> "to_do" to line.substring(6).trim()
                line.startsWith("- [ ] ") -> "to_do" to line.substring(6).trim()
                line.startsWith("- ") || line.startsWith("* ") -> "bulleted_list_item" to line.substring(2).trim()
                line.startsWith("> ") -> "quote" to line.removePrefix("> ").trim()
                else -> "paragraph" to line.trim()
            }
            val blockData = JSONObject().put(
                "rich_text",
                JSONArray().put(
                    JSONObject()
                        .put("type", "text")
                        .put("text", JSONObject().put("content", text.take(1900))),
                ),
            )
            if (type == "to_do") {
                blockData.put("checked", line.startsWith("- [x] ") || line.startsWith("- [X] "))
            }
            arr.put(
                JSONObject()
                    .put("object", "block")
                    .put("type", type)
                    .put(type, blockData),
            )
        }
        return arr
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
            id = "flowus_manual_pull_${System.currentTimeMillis()}",
            name = "手动拉取 FlowUs",
            remoteSpaceId = normalizeSpaceKey(spaceId),
            remoteSpaceName = spaceName.ifBlank { "全部授权页面" },
            localBoxName = targetBoxName.trim().ifBlank { "FlowUs" },
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    suspend fun sendSingleNote(
        context: Context,
        repository: NoteRepository,
        note: Note,
        spaceId: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = FlowUsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → FlowUs」配置 MCP 密钥" }
            val session = openSession(cfg.resolvedEndpoint(), cfg.apiToken)
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val rawMd = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note).ifBlank { note.body })
            pushPageToFlowUs(session, spaceId, title, rawMd)
            "已发送到 FlowUs"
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
            val cfg = FlowUsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → FlowUs」配置 MCP 密钥并验证" }
            val normSpace = normalizeSpaceKey(rule.remoteSpaceId)
            val session = openSession(cfg.resolvedEndpoint(), cfg.apiToken)

            val targetBoxName = rule.localBoxName.trim().ifBlank { "FlowUs" }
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
                onProgress(0.12f, "正在扫描 FlowUs 授权页面…")
                val remotePages = discoverPages(session, normSpace)
                remotePages.forEachIndexed { idx, page ->
                    val (resolvedTitle, md) = fetchPageContent(session, page)
                    if (resolvedTitle.isBlank() && md.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    if (cleanTagFilter.isNotBlank() && !md.contains("#$cleanTagFilter", ignoreCase = true)) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(resolvedTitle, md)
                    val existingMap = mappingByRemote[page.id]
                    if (existingMap != null) {
                        val localNote = localById[existingMap.localNoteId]
                        if (localNote != null) {
                            if (rHash != existingMap.contentHash) {
                                val updated = repository.saveMarkdown(localNote.id, resolvedTitle, md)
                                val newMap = existingMap.copy(
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                mappingByRemote[page.id] = newMap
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
                            remoteId = page.id,
                            remoteSpaceId = normSpace,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        mappingByRemote[page.id] = newMap
                        mappingByLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, resolvedTitle, md) ?: created
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = page.id,
                        remoteSpaceId = normSpace,
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    mappingByRemote[page.id] = newMap
                    mappingByLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, md)
                    pulledNew += 1
                    onProgress(
                        0.15f + 0.35f * (idx + 1).toFloat() / remotePages.size.coerceAtLeast(1),
                        "正在拉取 FlowUs (${idx + 1}/${remotePages.size})：$resolvedTitle",
                    )
                }
            }

            if (doPush) {
                onProgress(0.55f, "正在推送本地笔记到 FlowUs…")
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
                    if (title.isBlank() && md.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val lHash = contentHash(title, md)
                    val existingMap = mappingByLocal[localNote.id]
                    if (existingMap != null) {
                        if (lHash == existingMap.contentHash) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val remoteId = pushPageToFlowUs(session, normSpace, title, md, existingRemotePageId = existingMap.remoteId)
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
                        val remoteId = pushPageToFlowUs(session, normSpace, title, md)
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
                    delay(80L)
                    onProgress(
                        0.58f + 0.38f * (idx + 1).toFloat() / candidates.size.coerceAtLeast(1),
                        "正在推送至 FlowUs (${idx + 1}/${candidates.size})：$title",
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
            val latest = FlowUsConfigStore.load(context)
            val updatedRules = if (persistRuleStatus) {
                latest.rules.map { r ->
                    if (r.id == rule.id) r.copy(lastRunAt = now, lastStatus = report.summary("同步")) else r
                }
            } else {
                latest.rules
            }
            FlowUsConfigStore.save(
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
