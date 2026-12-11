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
        val inputSchema: JSONObject? = null,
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
        val out = mutableListOf<Pair<String, String>>()
        val seen = LinkedHashSet<String>()
        cfg.cachedSpaces.forEach { sp ->
            if (sp.id.isNotBlank() && seen.add(sp.id)) {
                out += (sp.id to sp.name.ifBlank { sp.id })
            }
        }
        out += (ALL_PAGES_SENTINEL to if (out.isEmpty()) "全部授权页面（默认）" else "全部授权页面（自动选择首个）")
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
            .put("clientInfo", JSONObject().put("name", "wantnote-android").put("version", "0.43.2"))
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
                    inputSchema = schema,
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
                throw IllegalStateException("FlowUs 鉴权失败（HTTP $code）：请检查应用插件密钥是否完整有效，并在 FlowUs 目标页面右上角「添加应用插件」完成授权")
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
            val rawErr = extractToolText(result).ifBlank { "工具 $toolName 调用失败" }
            val readable = if (rawErr.trim().startsWith("{")) {
                runCatching {
                    val obj = JSONObject(rawErr)
                    val msg = obj.optString("message").trim()
                    val errType = obj.optString("errorType").trim()
                    val details = obj.opt("details")?.toString()?.take(180).orEmpty()
                    buildString {
                        if (errType.isNotBlank()) append("[$errType] ")
                        append(msg.ifBlank { rawErr })
                        if (details.isNotBlank() && details != "null" && !msg.contains(details)) {
                            append(" · ").append(details)
                        }
                    }
                }.getOrDefault(rawErr)
            } else {
                rawErr
            }
            throw IllegalStateException(readable)
        }
        val payload = unwrapToolPayload(result)
        extractErrorMessageFromPayload(payload)?.let { errMsg ->
            throw IllegalStateException(errMsg)
        }
        return payload
    }

    internal fun extractErrorMessageFromPayload(payload: JSONObject): String? {
        val statusStr = payload.optString("status").trim()
        val statusNum = payload.optInt("status", 0)
        val statusCodeNum = payload.optInt("statusCode", 0)
        val codeNum = payload.optInt("code", 0)
        val objectStr = payload.optString("object").trim()
        val hasFalseSuccess = payload.has("success") && !payload.optBoolean("success", true)
        val errObj = payload.optJSONObject("error")
        val errStr = if (errObj != null) {
            errObj.optString("message").ifBlank { errObj.toString() }
        } else {
            payload.optString("error").trim().takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) && !it.equals("false", ignoreCase = true) }.orEmpty()
        }
        val isError = statusStr.equals("error", ignoreCase = true) ||
            objectStr.equals("error", ignoreCase = true) ||
            statusNum >= 400 ||
            statusCodeNum >= 400 ||
            codeNum >= 400 ||
            hasFalseSuccess ||
            errStr.isNotBlank()
        if (!isError) return null
        val errType = payload.optString("errorType").ifBlank { payload.optString("code").takeIf { it.isNotBlank() && it.toIntOrNull() == null }.orEmpty() }.trim()
        val msg = payload.optString("message").ifBlank { errStr }.ifBlank { payload.toString().take(240) }.trim()
        return if (errType.isNotBlank() && !msg.contains(errType, ignoreCase = true)) "[$errType] $msg" else msg
    }

    internal fun isAppendResponseNonEmpty(payload: JSONObject): Boolean {
        if (extractErrorMessageFromPayload(payload) != null) return false
        val arr = payload.optJSONArray("results")
            ?: payload.optJSONArray("blocks")
            ?: payload.optJSONArray("children")
            ?: payload.optJSONArray("items")
            ?: payload.optJSONObject("data")?.let { d ->
                d.optJSONArray("results") ?: d.optJSONArray("blocks") ?: d.optJSONArray("children")
            }
        if (arr != null) return arr.length() > 0
        if (payload.optString("id").isNotBlank() || payload.optString("block_id").isNotBlank()) return true
        val raw = payload.optString("rawText").trim()
        if (raw.isNotBlank()) {
            if (raw.contains("validation_error", ignoreCase = true) ||
                raw.contains("未通过", ignoreCase = true) ||
                raw.contains("\"object\":\"error\"", ignoreCase = true)
            ) return false
            return true
        }
        return payload.length() > 0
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
            val data = b.optJSONObject("data") ?: b.optJSONObject(type) ?: b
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
        fallbackParentId: String? = null,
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
            ?: throw IllegalStateException("FlowUs MCP 未暴露创建页面工具，请在 FlowUs 应用插件设置中确认已勾选「插入/更新内容」权限")

        // 3. 确定目标父页面：优先使用用户选择的页面；若为默认哨兵则自动解析首个已授权页面，确保创建为可见子页面
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        var effectiveParent = normParent
        if (effectiveParent == ALL_PAGES_SENTINEL) {
            val resolvedFallback = fallbackParentId?.trim().orEmpty()
                .ifBlank { runCatching { discoverPages(session, ALL_PAGES_SENTINEL).firstOrNull()?.id.orEmpty() }.getOrDefault("") }
            if (resolvedFallback.isNotBlank()) {
                effectiveParent = resolvedFallback
            } else if (toolNeedsParentId(createTool)) {
                throw IllegalStateException("未找到可用的 FlowUs 父页面，请先在 FlowUs 目标页面右上角「添加应用插件」授权，再在「设置 → 生态互联 → FlowUs」验证扫描")
            }
        }

        // 0.43.3：优先采用「先在目标页面下建子页面 -> 再显式追加正文块」两步法，
        // 避免 FlowUs create_page 静默忽略内联 children 导致空页面；仅当 createTool 强制要求正文参数时才内联携带。
        val mustInlineBody = bodyArgIsRequired(createTool)
        val initialArgs = buildWriteArguments(
            tool = createTool,
            targetPageId = null,
            parentSpaceId = effectiveParent,
            title = cleanTitle,
            markdown = markdown,
            isUpdate = false,
            includeContent = mustInlineBody,
        )
        var sentBodyInline = mustInlineBody && hasBodyArgument(initialArgs, createTool)
        val resp = try {
            callTool(session, createTool.name, initialArgs)
        } catch (firstErr: Throwable) {
            val msg = firstErr.message.orEmpty()
            val isValidation = msg.contains("validation", ignoreCase = true) ||
                msg.contains("校验") ||
                msg.contains("参数") ||
                msg.contains("schema", ignoreCase = true) ||
                msg.contains("invalid", ignoreCase = true)
            // 若带 parent.page_id 被拒且 schema 同时含 type，补一次带 type:"page_id" 的 parent 重试（兼容顶层 parent 与 body.parent）
            val retryBodyKey = findRequestBodyContainerKey(createTool, createTool.inputSchema?.optJSONObject("properties"))
            val parentHolder = if (retryBodyKey != null) initialArgs.optJSONObject(retryBodyKey) else initialArgs
            val parentObj = parentHolder?.optJSONObject("parent")
            if (isValidation && parentObj != null && !parentObj.has("type") && effectiveParent != ALL_PAGES_SENTINEL) {
                val retryArgs = JSONObject(initialArgs.toString())
                val retryHolder = if (retryBodyKey != null) retryArgs.optJSONObject(retryBodyKey) else retryArgs
                retryHolder?.optJSONObject("parent")?.put("type", "page_id")
                try {
                    callTool(session, createTool.name, retryArgs)
                } catch (secondErr: Throwable) {
                    throw IllegalStateException(
                        "${secondErr.message ?: msg}（工具=${createTool.name}, required=${createTool.requiredKeys}, props=${createTool.propertyKeys}）",
                        secondErr,
                    )
                }
            } else if (isValidation) {
                throw IllegalStateException(
                    "$msg（工具=${createTool.name}, required=${createTool.requiredKeys}, props=${createTool.propertyKeys}）",
                    firstErr,
                )
            } else {
                throw firstErr
            }
        }

        val excludeParent = effectiveParent.takeIf { it != ALL_PAGES_SENTINEL }.orEmpty()
        val createdId = extractPageIdFromResponse(resp, excludeId = excludeParent)
        if (createdId.isBlank()) {
            throw IllegalStateException("FlowUs 创建子页面未返回新页面 ID，请检查目标页面是否已添加该应用插件并开启「插入/更新内容」权限（返回：${resp.toString().take(180)}）")
        }

        // 4. 显式写入子页面正文：优先走 MCP 追加工具，若 MCP Schema 校验失败或回读为空，
        // 自动直连 FlowUs 官方 Blocks REST API（PATCH https://api.flowus.cn/v1/blocks/{id}/children）补写并校验，
        // 彻底避免因 MCP 代理层静默丢块导致创建出空页面。
        if (markdown.isNotBlank()) {
            val appendTool = session.tools.values.filter { t ->
                val n = t.name.lowercase()
                (n.contains("append") || n.contains("add_block") || n.contains("insert_block") || n.contains("write_markdown") || n.contains("set_content")) &&
                    (n.contains("block") || n.contains("child") || n.contains("content") || n.contains("markdown"))
            }.sortedByDescending { t ->
                val n = t.name.lowercase()
                when {
                    n.contains("append_block_children") -> 100
                    n.contains("append") && n.contains("markdown") -> 95
                    n.contains("append") -> 85
                    else -> 60
                }
            }.firstOrNull()

            var mcpErr: Throwable? = null
            var wroteViaMcp = false
            if (sentBodyInline) {
                val inlineReadBack = readChildPageContentAny(session, createdId, cleanTitle)
                wroteViaMcp = inlineReadBack.isNotBlank()
            }
            if (!wroteViaMcp && appendTool != null) {
                val mcpAttempt = runCatching {
                    appendMarkdownToChildPage(session, appendTool, createdId, effectiveParent, cleanTitle, markdown)
                }
                if (mcpAttempt.isSuccess) {
                    val readBack = readChildPageContentAny(session, createdId, cleanTitle)
                    // 若回读工具可用且明确返回空内容，判定为 MCP 代理静默丢块，继续走官方 REST API 补写
                    val canVerifyRead = session.tools.values.any { t ->
                        val n = t.name.lowercase()
                        (n.contains("block") && n.contains("child")) || n.contains("read_page") || n.contains("page_content")
                    } || isOfficialFlowUsEndpoint(session.baseEndpoint)
                    wroteViaMcp = readBack.isNotBlank() || !canVerifyRead
                } else {
                    mcpErr = mcpAttempt.exceptionOrNull()
                }
            }

            if (!wroteViaMcp) {
                if (isOfficialFlowUsEndpoint(session.baseEndpoint)) {
                    val restAttempt = runCatching {
                        appendMarkdownViaOfficialRestApi(session.apiToken, createdId, cleanTitle, markdown)
                    }
                    if (restAttempt.isFailure) {
                        val restMsg = restAttempt.exceptionOrNull()?.message.orEmpty()
                        val mcpMsg = mcpErr?.message.orEmpty()
                        val combined = listOf(restMsg, mcpMsg).filter { it.isNotBlank() }.distinct().joinToString("；")
                        throw IllegalStateException("子页面「$cleanTitle」已创建，但写入正文失败：$combined", restAttempt.exceptionOrNull())
                    }
                } else if (mcpErr != null) {
                    throw mcpErr
                } else if (appendTool == null) {
                    throw IllegalStateException("子页面「$cleanTitle」已创建，但 FlowUs MCP 未提供写入正文工具，请确认应用插件已勾选「插入/更新内容」权限")
                }
            }
        }
        return createdId
    }

    /** 递归提取 FlowUs MCP 创建页面响应中的真实页面 ID（兼容根级 / data / result / page 等嵌套结构）。 */
    internal fun extractPageIdFromResponse(resp: JSONObject, excludeId: String = ""): String {
        val idKeys = listOf("id", "page_id", "pageId", "uuid", "block_id", "blockId")
        fun search(obj: JSONObject?, depth: Int): String {
            if (obj == null || depth > 4) return ""
            for (k in idKeys) {
                val v = obj.optString(k).trim()
                if (v.isNotBlank() &&
                    !v.equals("null", ignoreCase = true) &&
                    !v.equals("page", ignoreCase = true) &&
                    (excludeId.isBlank() || !v.equals(excludeId, ignoreCase = true))
                ) {
                    return v
                }
            }
            for (containerKey in listOf("page", "data", "result", "response", "output", "item")) {
                val nested = obj.optJSONObject(containerKey)
                val found = search(nested, depth + 1)
                if (found.isNotBlank()) return found
            }
            val raw = obj.optString("rawText").trim()
            if (raw.startsWith("{")) {
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                val found = search(parsed, depth + 1)
                if (found.isNotBlank()) return found
            }
            return ""
        }
        return search(resp, 0)
    }

    /**
     * 0.43.7：将完整 Markdown 一次性解析为 FlowUs 富文本与块列表后分批写入子页面；
     * 若整批校验失败，采用二分隔离单个问题块并针对该块尝试替代结构（如 image 的 external/url/embed/bookmark），
     * 绝不再因单个块失败而把整段标题/列表/加粗/代码块/图片全部降级成纯文本段落。
     */
    private fun appendMarkdownToChildPage(
        session: McpSession,
        appendTool: FlowUsMcpTool,
        childPageId: String,
        parentSpaceId: String,
        title: String,
        markdown: String,
        forceUseDataKey: Boolean? = null,
    ): Boolean? {
        if (markdown.isBlank()) return null

        val propSchemas = appendTool.inputSchema?.optJSONObject("properties")
        val bodyContainerKey = findRequestBodyContainerKey(appendTool, propSchemas)
        val nestedBlockKey = if (bodyContainerKey != null) {
            val subProps = findSubObjectSchema(propSchemas?.optJSONObject(bodyContainerKey), "children")?.optJSONObject("properties")
            listOf("children", "blocks").firstOrNull { subProps?.has(it) == true } ?: "children"
        } else {
            null
        }
        val topBlockKey = listOf("children", "blocks").firstOrNull { it in appendTool.propertyKeys }
        val hasBlockTarget = topBlockKey != null || bodyContainerKey != null

        val acceptsStringBody = forceUseDataKey == null && !hasBlockTarget && listOf("markdown", "content", "body", "text").any { k ->
            k in appendTool.propertyKeys && run {
                val t = schemaTypes(propSchemas?.optJSONObject(k))
                "object" !in t && (t.isEmpty() || "string" in t)
            }
        }
        if (acceptsStringBody) {
            val args = buildWriteArguments(
                tool = appendTool,
                targetPageId = childPageId,
                parentSpaceId = parentSpaceId,
                title = title,
                markdown = markdown,
                isUpdate = true,
                includeContent = true,
            )
            try {
                callTool(session, appendTool.name, args)
            } catch (err: Throwable) {
                throw IllegalStateException(
                    "子页面「$title」已创建，但写入正文失败：${err.message}（工具=${appendTool.name}, required=${appendTool.requiredKeys}, props=${appendTool.propertyKeys}）",
                    err,
                )
            }
            return null
        }

        val itemSchema = if (bodyContainerKey != null && nestedBlockKey != null) {
            val subProps = findSubObjectSchema(propSchemas?.optJSONObject(bodyContainerKey), nestedBlockKey)?.optJSONObject("properties")
            findSubObjectSchema(subProps?.optJSONObject(nestedBlockKey)?.optJSONObject("items"))
        } else {
            topBlockKey?.let { findSubObjectSchema(propSchemas?.optJSONObject(it)?.optJSONObject("items")) }
        }
        val itemProps = itemSchema?.optJSONObject("properties")
        var includeObject = itemProps == null || itemProps.has("object")
        var useDataKey = forceUseDataKey ?: (itemProps == null || itemProps.has("data") || !itemProps.has("paragraph"))

        val baseArgs = buildWriteArguments(
            tool = appendTool,
            targetPageId = childPageId,
            parentSpaceId = parentSpaceId,
            title = title,
            markdown = "",
            isUpdate = true,
            includeContent = false,
        )

        fun buildBatchArgs(blocks: List<JSONObject>): JSONObject {
            val arr = JSONArray()
            blocks.forEach { arr.put(it) }
            val copy = JSONObject(baseArgs.toString())
            if (bodyContainerKey != null && nestedBlockKey != null) {
                val container = copy.optJSONObject(bodyContainerKey) ?: JSONObject()
                container.put(nestedBlockKey, arr)
                copy.put(bodyContainerKey, container)
            } else if (topBlockKey != null) {
                copy.put(topBlockKey, arr)
            }
            return copy
        }

        fun extractBlockPlainText(block: JSONObject): String {
            val type = block.optString("type")
            val dataObj = block.optJSONObject("data") ?: block.optJSONObject(type) ?: return ""
            val rt = dataObj.optJSONArray("rich_text") ?: return ""
            return extractRichText(rt)
        }

        fun extractImageUrlFromBlock(block: JSONObject): String {
            val dataObj = block.optJSONObject("data") ?: block.optJSONObject("image") ?: return ""
            return dataObj.optJSONObject("external")?.optString("url").orEmpty()
                .ifBlank { dataObj.optString("url") }
                .trim()
        }

        fun stripAnnotationsColor(block: JSONObject): JSONObject {
            val copy = JSONObject(block.toString())
            val type = copy.optString("type")
            val dataObj = copy.optJSONObject("data") ?: copy.optJSONObject(type) ?: return copy
            val rt = dataObj.optJSONArray("rich_text") ?: return copy
            for (i in 0 until rt.length()) {
                rt.optJSONObject(i)?.optJSONObject("annotations")?.remove("color")
            }
            return copy
        }

        fun buildSingleBlockFallbacks(block: JSONObject): List<JSONObject> {
            val type = block.optString("type")
            val out = mutableListOf<JSONObject>()
            if (type == "image") {
                val url = extractImageUrlFromBlock(block)
                if (url.isNotBlank()) {
                    // 1. data.url 直链格式
                    out += buildFlowUsImageBlock(url, includeObject, useDataKey, useDirectImageUrl = true)
                    // 2. data.external.url（不带内层 type 字段）
                    val extOnly = JSONObject().put("external", JSONObject().put("url", url))
                    out += JSONObject().put("type", "image").apply {
                        if (includeObject) put("object", "block")
                        if (useDataKey) put("data", extOnly) else put("image", extOnly)
                    }
                    // 3. 切换 data <-> image 键
                    out += buildFlowUsImageBlock(url, includeObject, !useDataKey, useDirectImageUrl = false)
                    // 4. FlowUs embed / bookmark 卡片
                    out += JSONObject().put("type", "embed").apply {
                        if (includeObject) put("object", "block")
                        if (useDataKey) put("data", JSONObject().put("url", url)) else put("embed", JSONObject().put("url", url))
                    }
                    out += JSONObject().put("type", "bookmark").apply {
                        if (includeObject) put("object", "block")
                        if (useDataKey) put("data", JSONObject().put("url", url)) else put("bookmark", JSONObject().put("url", url))
                    }
                    // 5. 最终兜底：可点击的图片超链接段落
                    val linkRt = JSONArray().put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", JSONObject().put("content", "查看图片：$url").put("link", JSONObject().put("url", url))),
                    )
                    out += JSONObject().put("type", "paragraph").apply {
                        if (includeObject) put("object", "block")
                        if (useDataKey) put("data", JSONObject().put("rich_text", linkRt)) else put("paragraph", JSONObject().put("rich_text", linkRt))
                    }
                }
                return out
            }
            if (type == "code") {
                val copyPlain = JSONObject(block.toString())
                (copyPlain.optJSONObject("data") ?: copyPlain.optJSONObject("code"))?.put("language", "plain text")
                out += copyPlain
            }
            if (type == "divider") {
                val divRt = buildPlainRichTextArray("────────")
                out += JSONObject().put("type", "paragraph").apply {
                    if (includeObject) put("object", "block")
                    if (useDataKey) put("data", JSONObject().put("rich_text", divRt)) else put("paragraph", JSONObject().put("rich_text", divRt))
                }
                return out
            }
            // 先尝试去掉 color 注解但保留块类型与 bold/italic/code/link
            out += stripAnnotationsColor(block)
            // 再尝试保留 rich_text 转 paragraph
            val existingRt = (block.optJSONObject("data") ?: block.optJSONObject(type))?.optJSONArray("rich_text")
            if (existingRt != null && type != "paragraph") {
                val rtCopy = JSONArray(existingRt.toString())
                out += JSONObject().put("type", "paragraph").apply {
                    if (includeObject) put("object", "block")
                    if (useDataKey) put("data", JSONObject().put("rich_text", rtCopy)) else put("paragraph", JSONObject().put("rich_text", rtCopy))
                }
            }
            // 尝试保留原块类型但翻转 object 字段（兼容 strict schema 要求或禁止 object:"block"）
            val flippedObj = JSONObject(block.toString()).apply {
                if (has("object")) remove("object") else put("object", "block")
            }
            out += flippedObj
            // 最终兜底：纯文本段落（不含 annotations / link，同时覆盖带/不带 object 字段）
            val plain = extractBlockPlainText(block).trim()
            if (plain.isNotBlank()) {
                val plainRt = buildPlainRichTextArray(plain)
                out += JSONObject().put("type", "paragraph").apply {
                    if (includeObject) put("object", "block")
                    if (useDataKey) put("data", JSONObject().put("rich_text", plainRt)) else put("paragraph", JSONObject().put("rich_text", plainRt))
                }
                out += JSONObject().put("type", "paragraph").apply {
                    if (!includeObject) put("object", "block")
                    if (useDataKey) put("data", JSONObject().put("rich_text", plainRt)) else put("paragraph", JSONObject().put("rich_text", plainRt))
                }
            }
            return out
        }

        fun callAppendChecked(blocks: List<JSONObject>) {
            val resp = callTool(session, appendTool.name, buildBatchArgs(blocks))
            if (!isAppendResponseNonEmpty(resp)) {
                throw IllegalStateException("FlowUs 追加块返回空结果（服务器未写入内容）")
            }
        }

        fun sendBatchResiliently(batch: List<JSONObject>) {
            if (batch.isEmpty()) return
            try {
                callAppendChecked(batch)
                return
            } catch (batchErr: Throwable) {
                if (batch.size > 1) {
                    val mid = batch.size / 2
                    sendBatchResiliently(batch.subList(0, mid))
                    sendBatchResiliently(batch.subList(mid, batch.size))
                    return
                }
                // 单个问题块：按块类型逐一尝试替代格式，保留最大保真度
                val single = batch.first()
                var lastErr: Throwable = batchErr
                for (alt in buildSingleBlockFallbacks(single)) {
                    try {
                        callAppendChecked(listOf(alt))
                        return
                    } catch (e: Throwable) {
                        lastErr = e
                    }
                }
                throw IllegalStateException(
                    "子页面「$title」已创建，但写入正文失败：${lastErr.message}（工具=${appendTool.name}, required=${appendTool.requiredKeys}, props=${appendTool.propertyKeys}）",
                    lastErr,
                )
            }
        }

        // 0.43.8：先尝试整批写入；若首个批次整体被拒，自动探测 (includeObject, useDataKey) 组合，
        // 避免 schema 未声明 object/data 时因块壳不匹配而误判，仍保留全部富文本与图片块再走二分隔离。
        fun buildAllBlocks(incObj: Boolean, dataKey: Boolean): List<JSONObject> {
            val arr = markdownToFlowUsBlocks(
                markdown = markdown,
                itemSchema = itemSchema,
                forceUseDataKey = dataKey,
                forceIncludeObject = incObj,
            )
            return List(arr.length()) { arr.getJSONObject(it) }
        }

        var allBlocks = buildAllBlocks(includeObject, useDataKey)
        if (allBlocks.isEmpty()) return useDataKey

        val batches = allBlocks.chunked(25)
        val firstBatch = batches.first()
        var firstWritten = false
        try {
            callAppendChecked(firstBatch)
            firstWritten = true
        } catch (_: Throwable) {
            val probeModes = listOf(
                (!includeObject) to useDataKey,
                includeObject to (!useDataKey),
                (!includeObject) to (!useDataKey),
            )
            for ((probeInc, probeData) in probeModes) {
                val probeAll = buildAllBlocks(probeInc, probeData)
                val probeFirst = probeAll.take(25)
                if (runCatching { callAppendChecked(probeFirst) }.isSuccess) {
                    includeObject = probeInc
                    useDataKey = probeData
                    allBlocks = probeAll
                    firstWritten = true
                    break
                }
            }
        }

        val finalBatches = allBlocks.chunked(25)
        finalBatches.forEachIndexed { idx, batch ->
            if (idx == 0 && firstWritten) return@forEachIndexed
            sendBatchResiliently(batch)
        }
        return useDataKey
    }

    private fun isOfficialFlowUsEndpoint(endpoint: String): Boolean {
        val low = endpoint.trim().lowercase()
        return low.isBlank() || low.contains("flowus.cn")
    }

    private fun readChildPageContentAny(session: McpSession, pageId: String, title: String): String {
        val mcpRead = runCatching {
            fetchPageContent(session, FlowUsPageItem(id = pageId, title = title)).second
        }.getOrDefault("")
        if (mcpRead.isNotBlank()) return mcpRead
        if (!isOfficialFlowUsEndpoint(session.baseEndpoint)) return ""
        return runCatching { fetchBlocksViaOfficialRestApi(session.apiToken, pageId) }.getOrDefault("")
    }

    private fun fetchBlocksViaOfficialRestApi(apiToken: String, blockId: String): String {
        val url = "https://api.flowus.cn/v1/blocks/${blockId.trim()}/children?page_size=50"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiToken.trim()}")
            .header("Accept", JSON_MIME)
            .header("User-Agent", "WantNote-Android/0.43.9")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return ""
            val body = resp.body?.string().orEmpty().trim()
            if (!body.startsWith("{")) return ""
            return blocksPayloadToMarkdown(JSONObject(body))
        }
    }

    /**
     * 0.43.9：直连 FlowUs 官方 Blocks API（PATCH https://api.flowus.cn/v1/blocks/{block_id}/children），
     * 严格使用官方 {"children":[{"type":...,"data":{...}}]} 结构（无顶层 object 键，带 text_color/background_color），
     * 并保留完整的二分隔离与单块降级能力，彻底绕开 MCP 代理层 Schema 校验异常或静默丢块。
     */
    internal fun appendMarkdownViaOfficialRestApi(
        apiToken: String,
        childPageId: String,
        title: String,
        markdown: String,
    ) {
        val blocksArr = markdownToFlowUsBlocks(
            markdown = markdown,
            itemSchema = null,
            forceUseDataKey = true,
            forceIncludeObject = false,
        )
        val allBlocks = List(blocksArr.length()) { blocksArr.getJSONObject(it) }
        if (allBlocks.isEmpty()) return

        val endpoint = "https://api.flowus.cn/v1/blocks/${childPageId.trim()}/children"

        fun patchBlocks(blocks: List<JSONObject>) {
            val childrenArr = JSONArray()
            blocks.forEach { childrenArr.put(it) }
            val bodyJson = JSONObject().put("children", childrenArr).toString()
            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${apiToken.trim()}")
                .header("Content-Type", JSON_MIME)
                .header("Accept", JSON_MIME)
                .header("User-Agent", "WantNote-Android/0.43.9")
                .patch(bodyJson.toRequestBody(JSON_MIME.toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty().trim()
                if (!resp.isSuccessful) {
                    val errMsg = if (raw.startsWith("{")) {
                        runCatching { extractErrorMessageFromPayload(JSONObject(raw)) }.getOrNull()
                    } else null
                    throw IllegalStateException("FlowUs Blocks API HTTP ${resp.code}：${errMsg ?: raw.take(200)}")
                }
                if (raw.startsWith("{")) {
                    val parsed = JSONObject(raw)
                    extractErrorMessageFromPayload(parsed)?.let { throw IllegalStateException(it) }
                    if (!isAppendResponseNonEmpty(parsed)) {
                        throw IllegalStateException("FlowUs Blocks API 返回空结果，未写入任何块")
                    }
                }
            }
        }

        fun restSingleFallbacks(block: JSONObject): List<JSONObject> {
            val type = block.optString("type")
            val out = mutableListOf<JSONObject>()
            if (type == "image") {
                val dataObj = block.optJSONObject("data")
                val url = dataObj?.optJSONObject("external")?.optString("url").orEmpty()
                    .ifBlank { dataObj?.optString("url").orEmpty() }
                    .trim()
                if (url.isNotBlank()) {
                    out += buildFlowUsImageBlock(url, includeObjectField = false, useDataKey = true, useDirectImageUrl = true)
                    out += JSONObject().put("type", "image")
                        .put("data", JSONObject().put("external", JSONObject().put("url", url)))
                    out += JSONObject().put("type", "embed").put("data", JSONObject().put("url", url))
                    out += JSONObject().put("type", "bookmark").put("data", JSONObject().put("url", url))
                    val linkRt = JSONArray().put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", JSONObject().put("content", "查看图片：$url").put("link", JSONObject().put("url", url))),
                    )
                    out += JSONObject().put("type", "paragraph").put("data", JSONObject().put("rich_text", linkRt))
                }
                return out
            }
            if (type == "code") {
                val copy = JSONObject(block.toString())
                copy.optJSONObject("data")?.put("language", "plain text")
                out += copy
            }
            if (type == "divider") {
                out += JSONObject().put("type", "paragraph")
                    .put("data", JSONObject().put("rich_text", buildPlainRichTextArray("────────")))
                return out
            }
            val dataObj = block.optJSONObject("data")
            val plain = extractRichText(dataObj?.optJSONArray("rich_text")).trim()
            if (type != "paragraph" && dataObj?.optJSONArray("rich_text") != null) {
                out += JSONObject().put("type", "paragraph")
                    .put("data", JSONObject().put("rich_text", JSONArray(dataObj.optJSONArray("rich_text").toString())))
            }
            if (plain.isNotBlank()) {
                out += JSONObject().put("type", "paragraph")
                    .put("data", JSONObject().put("rich_text", buildPlainRichTextArray(plain)))
            }
            return out
        }

        fun sendRestBatch(batch: List<JSONObject>) {
            if (batch.isEmpty()) return
            try {
                patchBlocks(batch)
                return
            } catch (err: Throwable) {
                if (batch.size > 1) {
                    val mid = batch.size / 2
                    sendRestBatch(batch.subList(0, mid))
                    sendRestBatch(batch.subList(mid, batch.size))
                    return
                }
                var lastErr: Throwable = err
                for (alt in restSingleFallbacks(batch.first())) {
                    try {
                        patchBlocks(listOf(alt))
                        return
                    } catch (e: Throwable) {
                        lastErr = e
                    }
                }
                throw IllegalStateException("子页面「$title」正文写入失败：${lastErr.message}", lastErr)
            }
        }

        allBlocks.chunked(50).forEach { sendRestBatch(it) }
    }

    /**
     * 0.43.5：识别 OpenAPI 风格 MCP 工具的顶层请求体包裹键（如 flowus_create_page(body={parent,properties})
     * 或 flowus_append_block_children(block_id, body={children:[...]})）。
     */
    private fun findRequestBodyContainerKey(tool: FlowUsMcpTool, propSchemas: JSONObject?): String? {
        val lowerName = tool.name.lowercase()
        val isStructuredWriteTool = lowerName.contains("block") ||
            lowerName.contains("append") ||
            lowerName.contains("create_page") ||
            lowerName.contains("update_page") ||
            lowerName.contains("edit_page") ||
            lowerName.contains("create_doc")
        return listOf("body", "payload", "data").firstOrNull { k ->
            if (k !in tool.propertyKeys) return@firstOrNull false
            val schema = propSchemas?.optJSONObject(k)
            val types = schemaTypes(schema)
            val subProps = findSubObjectSchema(schema)?.optJSONObject("properties")
            val hasNestedStructuredKeys = subProps?.has("children") == true ||
                subProps?.has("blocks") == true ||
                subProps?.has("parent") == true ||
                subProps?.has("properties") == true
            hasNestedStructuredKeys ||
                ("object" in types && "string" !in types) ||
                (isStructuredWriteTool && k == "body" && "string" !in types)
        }
    }

    private fun extractRequiredSet(schema: JSONObject?): Set<String> = buildSet {
        val reqArr = schema?.optJSONArray("required") ?: return@buildSet
        for (i in 0 until reqArr.length()) {
            val k = reqArr.optString(i).trim()
            if (k.isNotBlank()) add(k)
        }
    }

    private fun hasBodyArgument(args: JSONObject, tool: FlowUsMcpTool): Boolean {
        if (args.has("markdown") || args.has("content") || args.has("text") ||
            args.has("children") || args.has("blocks")
        ) {
            return true
        }
        val bodyContainerKey = findRequestBodyContainerKey(tool, tool.inputSchema?.optJSONObject("properties"))
        if (bodyContainerKey != null) {
            val nested = args.optJSONObject(bodyContainerKey) ?: return false
            return nested.has("markdown") || nested.has("content") || nested.has("text") ||
                nested.has("children") || nested.has("blocks")
        }
        return args.opt("body") is String
    }

    private fun bodyArgIsRequired(tool: FlowUsMcpTool): Boolean {
        val propSchemas = tool.inputSchema?.optJSONObject("properties")
        val bodyContainerKey = findRequestBodyContainerKey(tool, propSchemas)
        if (bodyContainerKey != null) {
            val subSchema = findSubObjectSchema(propSchemas?.optJSONObject(bodyContainerKey))
            val innerRequired = extractRequiredSet(subSchema)
            return innerRequired.any { it.lowercase() in setOf("markdown", "content", "text", "children", "blocks") }
        }
        return tool.requiredKeys.any { it.lowercase() in setOf("markdown", "content", "body", "text", "children", "blocks") }
    }

    private fun toolNeedsParentId(tool: FlowUsMcpTool): Boolean {
        val propSchemas = tool.inputSchema?.optJSONObject("properties")
        val bodyContainerKey = findRequestBodyContainerKey(tool, propSchemas)
        val effectivePropSchemas = if (bodyContainerKey != null) {
            findSubObjectSchema(propSchemas?.optJSONObject(bodyContainerKey))?.optJSONObject("properties") ?: propSchemas
        } else {
            propSchemas
        }
        val effectiveKeys = if (effectivePropSchemas != null) {
            buildSet {
                val it = effectivePropSchemas.keys()
                while (it.hasNext()) add(it.next())
            }
        } else {
            tool.propertyKeys
        }
        val effectiveRequired = if (bodyContainerKey != null) {
            val subSchema = findSubObjectSchema(propSchemas?.optJSONObject(bodyContainerKey))
            val innerReq = extractRequiredSet(subSchema)
            // 若 body 是无详细子属性的匿名 object，flowus_create_page 默认需要 parent.page_id
            if (subSchema?.optJSONObject("properties") == null && tool.name.contains("create", ignoreCase = true)) {
                return true
            }
            innerReq
        } else {
            tool.requiredKeys
        }
        val parentKey = effectiveKeys.firstOrNull {
            it.lowercase() in setOf("parent", "parent_id", "parentid", "parent_page_id", "parentpageid")
        } ?: return false
        if (parentKey in effectiveRequired) {
            val pSchema = effectivePropSchemas?.optJSONObject(parentKey)
            val wsSchema = findSubObjectSchema(pSchema, "workspace")
            if (wsSchema?.optJSONObject("properties")?.has("workspace") == true) return false
            return true
        }
        return false
    }

    private fun schemaTypes(propSchema: JSONObject?): Set<String> {
        if (propSchema == null) return emptySet()
        val out = LinkedHashSet<String>()
        when (val t = propSchema.opt("type")) {
            is String -> if (t.isNotBlank()) out += t.lowercase()
            is JSONArray -> for (i in 0 until t.length()) {
                val s = t.optString(i).trim().lowercase()
                if (s.isNotBlank()) out += s
            }
        }
        listOf("anyOf", "oneOf").forEach { key ->
            val arr = propSchema.optJSONArray(key) ?: return@forEach
            for (i in 0 until arr.length()) {
                out += schemaTypes(arr.optJSONObject(i))
            }
        }
        return out
    }

    private fun findSubObjectSchema(propSchema: JSONObject?, preferKey: String? = null): JSONObject? {
        if (propSchema == null) return null
        if (propSchema.optJSONObject("properties") != null) return propSchema
        val candidates = mutableListOf<JSONObject>()
        listOf("anyOf", "oneOf").forEach { key ->
            val arr = propSchema.optJSONArray(key) ?: return@forEach
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optJSONObject("properties") != null || obj.optString("type").equals("object", ignoreCase = true)) {
                    candidates += obj
                }
            }
        }
        if (candidates.isEmpty()) return null
        if (!preferKey.isNullOrBlank()) {
            candidates.firstOrNull { it.optJSONObject("properties")?.has(preferKey) == true }?.let { return it }
        }
        return candidates.first()
    }

    private fun extractEnum(propSchema: JSONObject?): List<String> {
        if (propSchema == null) return emptyList()
        val out = mutableListOf<String>()
        propSchema.optString("const").trim().takeIf { it.isNotBlank() }?.let { out += it }
        propSchema.optJSONArray("enum")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotBlank()) out += v
            }
        }
        listOf("anyOf", "oneOf").forEach { key ->
            val arr = propSchema.optJSONArray(key) ?: return@forEach
            for (i in 0 until arr.length()) {
                out += extractEnum(arr.optJSONObject(i))
            }
        }
        return out.distinct()
    }

    private fun buildPlainRichTextArray(text: String): JSONArray {
        val arr = JSONArray()
        text.chunked(1900).forEach { chunk ->
            arr.put(
                JSONObject()
                    .put("type", "text")
                    .put("text", JSONObject().put("content", chunk)),
            )
        }
        return arr
    }

    private val inlineMarkdownRegex = Regex(
        """\[([^\]\n]+)\]\((https?://[^)\s]+)\)|\*\*\*([^\n*]+?)\*\*\*|\*\*([^\n]+?)\*\*|__([^\n]+?)__|~~([^\n]+?)~~|`([^`\n]+)`|==([^=\n]+?)==|\*([^\n*]+?)\*"""
    )

    internal fun buildRichTextArray(text: String): JSONArray {
        if (text.isEmpty()) return buildPlainRichTextArray("")
        val matches = inlineMarkdownRegex.findAll(text).toList()
        if (matches.isEmpty()) return buildPlainRichTextArray(text)

        val arr = JSONArray()
        fun appendSegment(
            content: String,
            bold: Boolean = false,
            italic: Boolean = false,
            strikethrough: Boolean = false,
            code: Boolean = false,
            color: String? = null,
            linkUrl: String? = null,
        ) {
            if (content.isEmpty()) return
            content.chunked(1900).forEach { chunk ->
                val textObj = JSONObject().put("content", chunk)
                if (!linkUrl.isNullOrBlank()) {
                    textObj.put("link", JSONObject().put("url", linkUrl))
                }
                val item = JSONObject()
                    .put("type", "text")
                    .put("text", textObj)
                if (bold || italic || strikethrough || code || !color.isNullOrBlank()) {
                    val ann = JSONObject()
                        .put("bold", bold)
                        .put("italic", italic)
                        .put("strikethrough", strikethrough)
                        .put("underline", false)
                        .put("code", code)
                        .put("color", color ?: "default")
                    item.put("annotations", ann)
                }
                arr.put(item)
            }
        }

        var cursor = 0
        for (m in matches) {
            if (m.range.first > cursor) {
                appendSegment(text.substring(cursor, m.range.first))
            }
            when {
                m.groupValues[1].isNotEmpty() && m.groupValues[2].isNotEmpty() ->
                    appendSegment(m.groupValues[1], linkUrl = m.groupValues[2].trim())
                m.groupValues[3].isNotEmpty() ->
                    appendSegment(m.groupValues[3], bold = true, italic = true)
                m.groupValues[4].isNotEmpty() ->
                    appendSegment(m.groupValues[4], bold = true)
                m.groupValues[5].isNotEmpty() ->
                    appendSegment(m.groupValues[5], bold = true)
                m.groupValues[6].isNotEmpty() ->
                    appendSegment(m.groupValues[6], strikethrough = true)
                m.groupValues[7].isNotEmpty() ->
                    appendSegment(m.groupValues[7], code = true)
                m.groupValues[8].isNotEmpty() ->
                    appendSegment(m.groupValues[8], bold = true, color = "orange")
                m.groupValues[9].isNotEmpty() ->
                    appendSegment(m.groupValues[9], italic = true)
            }
            cursor = m.range.last + 1
        }
        if (cursor < text.length) {
            appendSegment(text.substring(cursor))
        }
        return if (arr.length() > 0) arr else buildPlainRichTextArray(text)
    }

    private fun buildTitleProperties(title: String): JSONObject =
        JSONObject().put(
            "title",
            JSONObject()
                .put("type", "title")
                .put("title", buildRichTextArray(title)),
        )

    internal fun buildWriteArguments(
        tool: FlowUsMcpTool,
        targetPageId: String?,
        parentSpaceId: String,
        title: String,
        markdown: String,
        isUpdate: Boolean,
        includeContent: Boolean = true,
    ): JSONObject {
        val args = JSONObject()
        val topProps = tool.propertyKeys
        val topPropSchemas = tool.inputSchema?.optJSONObject("properties")
        val resolvedParent = parentSpaceId.takeIf { it.isNotBlank() && it != ALL_PAGES_SENTINEL }.orEmpty()

        // 1. 路径/目标 ID 参数始终位于顶层（如 block_id / page_id）
        if (isUpdate && !targetPageId.isNullOrBlank()) {
            val preferBlockId = tool.name.contains("block", ignoreCase = true) || "block_id" in tool.requiredKeys
            when {
                preferBlockId && "block_id" in topProps -> args.put("block_id", targetPageId)
                preferBlockId && "blockId" in topProps -> args.put("blockId", targetPageId)
                "page_id" in topProps -> args.put("page_id", targetPageId)
                "pageId" in topProps -> args.put("pageId", targetPageId)
                "block_id" in topProps -> args.put("block_id", targetPageId)
                "blockId" in topProps -> args.put("blockId", targetPageId)
                "id" in topProps -> args.put("id", targetPageId)
            }
        }

        // 2. 判断是否存在顶层请求体包裹键（如 flowus_create_page(body={parent,properties}) / flowus_append_block_children(block_id, body={children})）
        val bodyContainerKey = findRequestBodyContainerKey(tool, topPropSchemas)
        val bodyObj = if (bodyContainerKey != null) JSONObject() else args
        val bodySubSchema = if (bodyContainerKey != null) {
            findSubObjectSchema(topPropSchemas?.optJSONObject(bodyContainerKey))
        } else {
            null
        }
        val payloadPropSchemas = if (bodyContainerKey != null) {
            bodySubSchema?.optJSONObject("properties")
        } else {
            topPropSchemas
        }
        val payloadProps: Set<String> = if (bodyContainerKey != null) {
            if (payloadPropSchemas != null) {
                buildSet {
                    val it = payloadPropSchemas.keys()
                    while (it.hasNext()) add(it.next())
                }
            } else {
                emptySet()
            }
        } else {
            topProps
        }
        val payloadRequired: Set<String> = if (bodyContainerKey != null) {
            extractRequiredSet(bodySubSchema)
        } else {
            tool.requiredKeys
        }

        // 3. 填充父页面（新建模式）
        if (!isUpdate) {
            val parentTypeKey = listOf("parent_type", "parentType").firstOrNull { it in payloadProps }
            if (parentTypeKey != null) {
                val enums = extractEnum(payloadPropSchemas?.optJSONObject(parentTypeKey))
                val chosen = if (resolvedParent.isNotBlank()) {
                    enums.firstOrNull { it.equals("page_id", ignoreCase = true) || it.equals("page", ignoreCase = true) }
                        ?: enums.firstOrNull()
                        ?: "page_id"
                } else {
                    enums.firstOrNull { it.equals("workspace", ignoreCase = true) || it.equals("space", ignoreCase = true) }
                        ?: enums.firstOrNull()
                }
                if (!chosen.isNullOrBlank()) bodyObj.put(parentTypeKey, chosen)
            }

            // parent 对象或字符串
            if ("parent" in payloadProps) {
                val pSchema = payloadPropSchemas?.optJSONObject("parent")
                val pTypes = schemaTypes(pSchema)
                if ("string" in pTypes && "object" !in pTypes) {
                    if (resolvedParent.isNotBlank()) bodyObj.put("parent", resolvedParent)
                } else if (resolvedParent.isNotBlank()) {
                    val objSchema = findSubObjectSchema(pSchema, "page_id")
                    val subProps = objSchema?.optJSONObject("properties")
                    val subRequired = extractRequiredSet(objSchema)
                    val parentObj = JSONObject()
                    if (subProps != null) {
                        if (subProps.has("type") && "type" in subRequired) {
                            val typeEnums = extractEnum(subProps.optJSONObject("type"))
                            val typeVal = typeEnums.firstOrNull { it.equals("page_id", ignoreCase = true) || it.equals("page", ignoreCase = true) }
                                ?: typeEnums.firstOrNull()
                                ?: "page_id"
                            parentObj.put("type", typeVal)
                        }
                        when {
                            subProps.has("page_id") -> parentObj.put("page_id", resolvedParent)
                            subProps.has("pageId") -> parentObj.put("pageId", resolvedParent)
                            subProps.has("block_id") -> parentObj.put("block_id", resolvedParent)
                            subProps.has("document_id") -> parentObj.put("document_id", resolvedParent)
                            subProps.has("id") -> parentObj.put("id", resolvedParent)
                            else -> parentObj.put("page_id", resolvedParent)
                        }
                    } else {
                        parentObj.put("page_id", resolvedParent)
                    }
                    bodyObj.put("parent", parentObj)
                } else if ("parent" in payloadRequired) {
                    val wsSchema = findSubObjectSchema(pSchema, "workspace")
                    val subProps = wsSchema?.optJSONObject("properties")
                    if (subProps?.has("workspace") == true) {
                        val wsObj = JSONObject().put("workspace", true)
                        if (subProps.has("type")) wsObj.put("type", "workspace")
                        bodyObj.put("parent", wsObj)
                    }
                }
            } else if (bodyContainerKey != null && payloadPropSchemas == null && resolvedParent.isNotBlank()) {
                // 0.43.5：当 body 为无详细 properties 声明的匿名 object 时，按 FlowUs 官方 create_page 规范写入 parent
                bodyObj.put("parent", JSONObject().put("page_id", resolvedParent))
            }

            // parent_id / parentId / parent_page_id / parentPageId / page_id
            if (resolvedParent.isNotBlank()) {
                val pidKey = listOf("parent_id", "parentId", "parent_page_id", "parentPageId").firstOrNull { it in payloadProps }
                if (pidKey != null) {
                    bodyObj.put(pidKey, resolvedParent)
                } else if (!bodyObj.has("parent")) {
                    val fallbackPageKey = listOf("page_id", "pageId").firstOrNull { it in payloadProps }
                    if (fallbackPageKey != null) bodyObj.put(fallbackPageKey, resolvedParent)
                }
            }
        }

        // 4. page_type / pageType（若必填）
        val pageTypeKey = listOf("page_type", "pageType").firstOrNull { it in payloadRequired }
        if (pageTypeKey != null && !bodyObj.has(pageTypeKey)) {
            val enums = extractEnum(payloadPropSchemas?.optJSONObject(pageTypeKey))
            val chosen = enums.firstOrNull { it.equals("page", ignoreCase = true) || it.equals("document", ignoreCase = true) }
                ?: enums.firstOrNull()
                ?: "page"
            bodyObj.put(pageTypeKey, chosen)
        }

        // 5. 标题与 properties（严格按 schema 类型填充）
        val titleKey = listOf("title", "name").firstOrNull { it in payloadProps }
        if (titleKey != null && (!isUpdate || titleKey in payloadRequired)) {
            val tTypes = schemaTypes(payloadPropSchemas?.optJSONObject(titleKey))
            if ("array" in tTypes && "string" !in tTypes) {
                bodyObj.put(titleKey, buildRichTextArray(title))
            } else {
                bodyObj.put(titleKey, title)
            }
        }
        if ("properties" in payloadProps && ("properties" in payloadRequired || !isUpdate)) {
            bodyObj.put("properties", buildTitleProperties(title))
        } else if (!isUpdate && bodyContainerKey != null && payloadPropSchemas == null) {
            // 0.43.5：当 body 为匿名 object 时，按 FlowUs 官方规范填充 properties.title
            bodyObj.put("properties", buildTitleProperties(title))
        }

        // 6. 正文内容（兼容嵌套 body.children、顶层 children/blocks 以及纯字符串 markdown/content）
        if (includeContent && markdown.isNotBlank()) {
            val blockKey = listOf("children", "blocks").firstOrNull { it in payloadProps }
            val stringContentKey = listOf("markdown", "content", "body", "text").firstOrNull { k ->
                k in payloadProps && run {
                    val types = schemaTypes(payloadPropSchemas?.optJSONObject(k))
                    "object" !in types && (types.isEmpty() || "string" in types)
                }
            }
            if (stringContentKey != null) {
                bodyObj.put(stringContentKey, markdown)
            } else if (blockKey != null) {
                val bSchema = payloadPropSchemas?.optJSONObject(blockKey)
                val bTypes = schemaTypes(bSchema)
                if ("string" in bTypes && "array" !in bTypes) {
                    bodyObj.put(blockKey, markdown)
                } else {
                    val itemSchema = findSubObjectSchema(bSchema?.optJSONObject("items"))
                    bodyObj.put(blockKey, markdownToFlowUsBlocks(markdown, itemSchema))
                }
            } else if (bodyContainerKey != null && payloadPropSchemas == null) {
                // 匿名 body 容器（如 flowus_append_block_children）默认使用 children
                bodyObj.put("children", markdownToFlowUsBlocks(markdown, null))
            }
        }

        // 7. 兜底填充 body 内未覆盖的 required 字段
        if (bodyContainerKey != null) {
            for (rk in payloadRequired) {
                if (bodyObj.has(rk)) continue
                val s = payloadPropSchemas?.optJSONObject(rk) ?: continue
                when {
                    s.has("default") -> bodyObj.put(rk, s.get("default"))
                    extractEnum(s).isNotEmpty() -> bodyObj.put(rk, extractEnum(s).first())
                    "boolean" in schemaTypes(s) -> bodyObj.put(rk, false)
                    "array" in schemaTypes(s) -> bodyObj.put(rk, JSONArray())
                    "object" in schemaTypes(s) -> bodyObj.put(rk, JSONObject())
                }
            }
            args.put(bodyContainerKey, bodyObj)
        }

        // 8. 兜底填充顶层未覆盖的 required 字段
        for (rk in tool.requiredKeys) {
            if (args.has(rk)) continue
            val s = topPropSchemas?.optJSONObject(rk) ?: continue
            when {
                s.has("default") -> args.put(rk, s.get("default"))
                extractEnum(s).isNotEmpty() -> args.put(rk, extractEnum(s).first())
                "boolean" in schemaTypes(s) -> args.put(rk, false)
                "array" in schemaTypes(s) -> args.put(rk, JSONArray())
                "object" in schemaTypes(s) -> args.put(rk, JSONObject())
            }
        }
        return args
    }

    private val flowUsLinkedImageRegex = Regex(
        """\[!\[([^\]]*)\]\(\s*<?(https?://[^\s)<>"]+)>?(?:\s+"[^"]*")?\s*\)\]\([^)]*\)""",
        RegexOption.IGNORE_CASE,
    )
    private val flowUsImageTagRegex = Regex(
        """!\[([^\]]*)\]\(\s*<?(https?://[^\s)<>"]+)>?(?:\s+"[^"]*")?\s*\)|<img\b[^>]*?\bsrc\s*=\s*["'](https?://[^"']+)["'][^>]*?>""",
        RegexOption.IGNORE_CASE,
    )
    private val flowUsBareImageUrlRegex = Regex(
        """^https?://\S+\.(?:png|jpe?g|gif|webp|bmp|svg|avif)(?:\?\S*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val flowUsNumberedListRegex = Regex("""^\d+[.)]\s+(.*)$""")

    private fun normalizeFlowUsCodeLanguage(raw: String): String = when (raw.trim().lowercase()) {
        "kt", "kotlin" -> "kotlin"
        "java" -> "java"
        "py", "python" -> "python"
        "js", "javascript" -> "javascript"
        "ts", "typescript" -> "typescript"
        "json" -> "json"
        "xml" -> "xml"
        "html", "htm" -> "html"
        "css" -> "css"
        "sh", "bash", "shell", "zsh" -> "bash"
        "sql" -> "sql"
        "md", "markdown" -> "markdown"
        "yaml", "yml" -> "yaml"
        "go", "golang" -> "go"
        "rs", "rust" -> "rust"
        "c" -> "c"
        "cpp", "c++", "cc" -> "c++"
        "cs", "csharp" -> "c#"
        "swift" -> "swift"
        "dart" -> "dart"
        "php" -> "php"
        "rb", "ruby" -> "ruby"
        else -> "plain text"
    }

    private fun buildFlowUsImageBlock(
        url: String,
        includeObjectField: Boolean,
        useDataKey: Boolean,
        useDirectImageUrl: Boolean,
    ): JSONObject {
        val cleanUrl = url.trim().replace(" ", "%20")
        val imgData = if (useDirectImageUrl) {
            JSONObject().put("url", cleanUrl)
        } else {
            JSONObject()
                .put("type", "external")
                .put("external", JSONObject().put("url", cleanUrl))
        }
        val block = JSONObject().put("type", "image")
        if (includeObjectField) block.put("object", "block")
        if (useDataKey) block.put("data", imgData) else block.put("image", imgData)
        return block
    }

    private fun buildFlowUsTextBlock(
        line: String,
        includeObjectField: Boolean,
        useDataKey: Boolean,
    ): JSONObject? {
        val trimmed = line.trim()
        if (trimmed.isBlank()) return null
        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            val block = JSONObject().put("type", "divider")
            if (includeObjectField) block.put("object", "block")
            if (useDataKey) block.put("data", JSONObject()) else block.put("divider", JSONObject())
            return block
        }
        val numMatch = flowUsNumberedListRegex.matchEntire(trimmed)
        val (type, text) = when {
            trimmed.startsWith("###### ") -> "heading_3" to trimmed.removePrefix("###### ").trim()
            trimmed.startsWith("##### ") -> "heading_3" to trimmed.removePrefix("##### ").trim()
            trimmed.startsWith("#### ") -> "heading_3" to trimmed.removePrefix("#### ").trim()
            trimmed.startsWith("### ") -> "heading_3" to trimmed.removePrefix("### ").trim()
            trimmed.startsWith("## ") -> "heading_2" to trimmed.removePrefix("## ").trim()
            trimmed.startsWith("# ") -> "heading_1" to trimmed.removePrefix("# ").trim()
            trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> "to_do" to trimmed.substring(6).trim()
            trimmed.startsWith("- [ ] ") -> "to_do" to trimmed.substring(6).trim()
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") ->
                "bulleted_list_item" to trimmed.substring(2).trim()
            numMatch != null -> "numbered_list_item" to numMatch.groupValues[1].trim()
            trimmed.startsWith("> ") -> "quote" to trimmed.removePrefix("> ").trim()
            trimmed == ">" -> return null
            else -> "paragraph" to trimmed
        }
        if (text.isBlank()) return null
        val blockData = JSONObject().put("rich_text", buildRichTextArray(text))
        if (useDataKey) {
            blockData.put("text_color", "default")
            blockData.put("background_color", "default")
        }
        if (type == "to_do") {
            blockData.put("checked", trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] "))
        }
        val block = JSONObject().put("type", type)
        if (includeObjectField) block.put("object", "block")
        if (useDataKey) block.put("data", blockData) else block.put(type, blockData)
        return block
    }

    internal fun markdownToFlowUsBlocks(
        markdown: String,
        itemSchema: JSONObject? = null,
        forceUseDataKey: Boolean? = null,
        forceIncludeObject: Boolean? = null,
        useDirectImageUrl: Boolean = false,
    ): JSONArray {
        val itemProps = itemSchema?.optJSONObject("properties")
        val includeObjectField = forceIncludeObject ?: (itemProps == null || itemProps.has("object"))
        val useDataKey = forceUseDataKey ?: (itemProps == null || itemProps.has("data") || !itemProps.has("paragraph"))
        val arr = JSONArray()
        val lines = markdown.replace("\r\n", "\n").split("\n")
        var i = 0
        while (i < lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()
            if (trimmed.isBlank()) {
                i += 1
                continue
            }

            // 0. 围栏代码块 ```lang ... ``` 或 ~~~lang ... ~~~
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                val fence = if (trimmed.startsWith("```")) "```" else "~~~"
                val lang = normalizeFlowUsCodeLanguage(trimmed.removePrefix(fence).trim())
                val codeLines = mutableListOf<String>()
                i += 1
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    codeLines += lines[i]
                    i += 1
                }
                if (i < lines.size) i += 1
                val codeText = codeLines.joinToString("\n").ifBlank { " " }
                codeText.chunked(1850).forEach { chunk ->
                    val codeData = JSONObject()
                        .put("rich_text", buildPlainRichTextArray(chunk))
                        .put("language", lang)
                    val block = JSONObject().put("type", "code")
                    if (includeObjectField) block.put("object", "block")
                    if (useDataKey) block.put("data", codeData) else block.put("code", codeData)
                    arr.put(block)
                }
                continue
            }

            // 1. 独立一行的公网图片直链（图床链接）直接转为 FlowUs image 块
            if (flowUsBareImageUrlRegex.matches(trimmed)) {
                arr.put(buildFlowUsImageBlock(trimmed, includeObjectField, useDataKey, useDirectImageUrl))
                i += 1
                continue
            }

            // 2. 包含带链接图片 [![](url)](href)、Markdown 图片 ![alt](url) 或 HTML <img src="url"> 的行拆分为文本块 + image 块
            data class ImgHit(val start: Int, val end: Int, val url: String)
            val hits = mutableListOf<ImgHit>()
            flowUsLinkedImageRegex.findAll(trimmed).forEach { m ->
                hits += ImgHit(m.range.first, m.range.last + 1, m.groupValues[2].trim())
            }
            flowUsImageTagRegex.findAll(trimmed).forEach { m ->
                val overlap = hits.any { m.range.first < it.end && (m.range.last + 1) > it.start }
                if (!overlap) {
                    val u = m.groupValues[2].ifBlank { m.groupValues[3] }.trim()
                    if (u.isNotBlank()) hits += ImgHit(m.range.first, m.range.last + 1, u)
                }
            }
            if (hits.isNotEmpty()) {
                hits.sortBy { it.start }
                var cursor = 0
                hits.forEach { h ->
                    val before = trimmed.substring(cursor, h.start).trim()
                    if (before.isNotBlank()) {
                        buildFlowUsTextBlock(before, includeObjectField, useDataKey)?.let { arr.put(it) }
                    }
                    arr.put(buildFlowUsImageBlock(h.url, includeObjectField, useDataKey, useDirectImageUrl))
                    cursor = h.end
                }
                val after = trimmed.substring(cursor).trim()
                if (after.isNotBlank()) {
                    buildFlowUsTextBlock(after, includeObjectField, useDataKey)?.let { arr.put(it) }
                }
                i += 1
                continue
            }

            // 3. 普通文本 / 标题 / 列表 / 待办 / 引用 / 分隔线块
            buildFlowUsTextBlock(trimmed, includeObjectField, useDataKey)?.let { arr.put(it) }
            i += 1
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
        spaceName: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = FlowUsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → FlowUs」配置 MCP 密钥" }
            val session = openSession(cfg.resolvedEndpoint(), cfg.apiToken)
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val rawMd = SyncImageResolver.prepareMarkdownForRemotePush(context, repository.loadContent(note).ifBlank { note.body }).first
            pushPageToFlowUs(session, spaceId, title, rawMd, fallbackParentId = cfg.cachedSpaces.firstOrNull()?.id)
            val targetLabel = spaceName.trim().takeIf { it.isNotBlank() && !it.contains("全部授权页面") }
            if (targetLabel != null) {
                "已在 FlowUs「$targetLabel」下创建子页面「$title」"
            } else {
                "已在 FlowUs 创建子页面「$title」"
            }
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
                    val md = SyncImageResolver.prepareMarkdownForRemotePush(context, repository.loadContent(localNote).ifBlank { localNote.body }).first.trim()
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
                        val remoteId = pushPageToFlowUs(session, normSpace, title, md, existingRemotePageId = existingMap.remoteId, fallbackParentId = cfg.cachedSpaces.firstOrNull()?.id)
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
                        val remoteId = pushPageToFlowUs(session, normSpace, title, md, fallbackParentId = cfg.cachedSpaces.firstOrNull()?.id)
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
