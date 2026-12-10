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
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader

/**
 * 0.40.5：WPS笔记云端 MCP 双向同步服务。
 *
 * 参考文档：https://ainote.kdocs.cn/home/tutorial/mcp/
 * - 云端地址：https://ainote.kdocs.cn/mcp-svc/mcp
 * - 认证头：X-API-Key: <API Key>
 * - 核心工具：list_notes / search_notes / get_note_info / read_note / get_note_outline /
 *             create_note / edit_block / batch_edit / update_note_info / find_tags / sync_note
 */
data class WpsTagItem(
    val id: String,
    val name: String,
)

data class WpsNoteSummary(
    val id: String,
    val title: String,
    val updatedAtMs: Long = 0L,
    val tags: List<String> = emptyList(),
    val intro: String = "",
)

data class WpsNoteConfig(
    val endpoint: String = DEFAULT_ENDPOINT,
    val apiKey: String = "",
    val cachedTags: List<WpsTagItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedEndpoint(): String = endpoint.trim().ifBlank { DEFAULT_ENDPOINT }

    fun isConfigured(): Boolean = resolvedEndpoint().isNotBlank() && apiKey.trim().isNotBlank()

    companion object {
        const val DEFAULT_ENDPOINT = "https://ainote.kdocs.cn/mcp-svc/mcp"
    }
}

object WpsNoteConfigStore {
    private const val PREF_NAME = "wantnote_wpsnote_prefs"
    private const val KEY_API_KEY_ENC = "wpsnote_apikey_enc"
    private const val KEY_META_JSON = "wpsnote_meta_json"
    private const val KEY_ALIAS = "wantnote_wpsnote_aes_v1"

    private val _state = MutableStateFlow(WpsNoteConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<WpsNoteConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): WpsNoteConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val key = decryptSecret(prefs.getString(KEY_API_KEY_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, key)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: WpsNoteConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY_ENC, encryptSecret(config.apiKey))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, WpsNoteConfig())
    }

    internal fun toMetaJson(config: WpsNoteConfig): String = JSONObject().apply {
        put("endpoint", config.resolvedEndpoint())
        put("lastSyncAt", config.lastSyncAt)
        put("cachedTags", JSONArray().apply {
            config.cachedTags.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiKey: String): WpsNoteConfig {
        if (raw.isBlank()) return WpsNoteConfig(apiKey = apiKey)
        return runCatching {
            val o = JSONObject(raw)
            val tags = ArrayList<WpsTagItem>()
            o.optJSONArray("cachedTags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isNotBlank()) {
                        tags += WpsTagItem(id = item.optString("id", name).trim().ifBlank { name }, name = name)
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
            WpsNoteConfig(
                endpoint = o.optString("endpoint", WpsNoteConfig.DEFAULT_ENDPOINT)
                    .trim()
                    .ifBlank { WpsNoteConfig.DEFAULT_ENDPOINT },
                apiKey = apiKey,
                cachedTags = tags.distinctBy { it.name },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { WpsNoteConfig(apiKey = apiKey) }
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

object WpsNoteSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    internal val JSON_MEDIA = "application/json".toMediaType()

    internal fun buildJsonRequestBody(payload: JSONObject): RequestBody =
        payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA)

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal enum class WpsAuthMode {
        X_API_KEY,
        BEARER,
    }

    /**
     * 支持用户直接粘贴 WPS「复制 JSON 配置」文本、Header 行（X-API-Key: ...）或裸 API Key。
     */
    internal fun parseEndpointAndKey(rawEndpoint: String, rawInput: String): Pair<String, String> {
        val epDefault = rawEndpoint.trim().ifBlank { WpsNoteConfig.DEFAULT_ENDPOINT }
        val trimmed = rawInput.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val braceStart = trimmed.indexOf('{')
        val braceEnd = trimmed.lastIndexOf('}')
        if (braceStart >= 0 && braceEnd > braceStart) {
            val jsonSlice = trimmed.substring(braceStart, braceEnd + 1)
            val parsed = runCatching { JSONObject(jsonSlice) }.getOrNull()
            if (parsed != null) {
                val root = parsed.optJSONObject("mcpServers")?.let { servers ->
                    val keys = servers.keys()
                    if (keys.hasNext()) servers.optJSONObject(keys.next()) else null
                } ?: parsed
                val url = root.optString("url").trim().ifBlank { epDefault }
                val headers = root.optJSONObject("headers")
                var key = ""
                if (headers != null) {
                    val hKeys = headers.keys()
                    while (hKeys.hasNext()) {
                        val hk = hKeys.next()
                        if (hk.equals("X-API-Key", ignoreCase = true) || hk.equals("Authorization", ignoreCase = true)) {
                            val hv = headers.optString(hk).trim()
                            if (hv.isNotBlank()) {
                                key = hv
                                break
                            }
                        }
                    }
                }
                if (key.isBlank()) {
                    key = root.optString("apiKey").trim()
                        .ifBlank { root.optString("api_key").trim() }
                        .ifBlank { root.optString("token").trim() }
                }
                val cleaned = cleanRawKey(key)
                if (cleaned.isNotBlank()) {
                    return url to cleaned
                }
            }
        }
        return epDefault to cleanRawKey(trimmed)
    }

    internal fun cleanRawKey(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        val lower = s.lowercase()
        when {
            lower.startsWith("x-api-key:") -> s = s.substring(10).trim()
            lower.startsWith("x-api-key=") -> s = s.substring(10).trim()
            lower.startsWith("authorization:") -> s = s.substring(14).trim()
            lower.startsWith("authorization=") -> s = s.substring(14).trim()
        }
        if (s.startsWith("Bearer ", ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.trim('"', '\'', '`').trim()
    }

    internal fun normalizeSpaceKey(spaceKey: String?): String {
        val raw = spaceKey?.trim()?.trimStart('#')?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true)
        ) ALL_NOTES_SENTINEL else raw
    }

    internal fun availableSpaceOptions(cfg: WpsNoteConfig): List<Pair<String, String>> =
        listOf(ALL_NOTES_SENTINEL to "全部笔记（不限标签）") +
            cfg.cachedTags.map { it.name to "#${it.name}" }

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

    internal fun extractToolPayload(rpcResponse: JSONObject): JSONObject {
        rpcResponse.optJSONObject("error")?.let { err ->
            val msg = err.optString("message", "WPS笔记 MCP 调用失败").ifBlank { "WPS笔记 MCP 调用失败" }
            throw IllegalStateException(msg)
        }
        val result = rpcResponse.optJSONObject("result") ?: return rpcResponse
        if (result.optBoolean("isError", false)) {
            val msg = extractTextFromContent(result).ifBlank { "WPS笔记工具执行出错" }
            throw IllegalStateException(msg)
        }
        result.optJSONObject("structuredContent")?.let { return it }
        var text = extractTextFromContent(result).trimStart('﻿').trim()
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

    private class HttpStatusException(val code: Int, message: String) : IllegalStateException(message)

    internal fun extractHttpErrorHint(raw: String): String {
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
        apiKey: String,
        authMode: WpsAuthMode,
        sessionId: String?,
        payload: JSONObject,
    ): Pair<String?, JSONObject> {
        val cleanKey = cleanRawKey(apiKey)
        val reqBuilder = Request.Builder()
            .url(mcpUrl)
            .addHeader("Accept", "application/json, text/event-stream")
            .post(buildJsonRequestBody(payload))
        // 云端 MCP 仅使用 X-API-Key；若同时携带 Authorization: Bearer 会触发 OAuth 校验返回 HTTP 401
        when (authMode) {
            WpsAuthMode.X_API_KEY -> reqBuilder.addHeader("X-API-Key", cleanKey)
            WpsAuthMode.BEARER -> reqBuilder.addHeader("Authorization", "Bearer $cleanKey")
        }
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.addHeader("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val sid = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() } ?: sessionId
            if (!resp.isSuccessful) {
                val hint = extractHttpErrorHint(raw)
                val suffix = if (hint.isNotBlank()) ": $hint" else ""
                throw HttpStatusException(resp.code, "WPS笔记 MCP 错误(HTTP ${resp.code})$suffix")
            }
            return sid to parseMcpSseOrJson(raw)
        }
    }

    private data class McpSessionContext(
        val availableTools: Set<String>,
        val call: (String, JSONObject) -> JSONObject,
    )

    private suspend fun <T> withMcpSession(
        mcpUrl: String,
        apiKey: String,
        block: suspend (McpSessionContext) -> T,
    ): T = withContext(Dispatchers.IO) {
        val initPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "wantnote")
                    put("version", "0.41.0")
                })
            })
        }
        var activeAuthMode = WpsAuthMode.X_API_KEY
        val (sid, initResp) = try {
            postRpc(mcpUrl, apiKey, activeAuthMode, null, initPayload)
        } catch (e: HttpStatusException) {
            if (e.code == 401) {
                // 兼容 OAuth Access Token 或本地 MCP Bearer Token：仅在 X-API-Key 401 时回退试一次 Bearer
                activeAuthMode = WpsAuthMode.BEARER
                try {
                    postRpc(mcpUrl, apiKey, activeAuthMode, null, initPayload)
                } catch (_: HttpStatusException) {
                    throw e
                }
            } else {
                throw e
            }
        }
        initResp.optJSONObject("error")?.let { err ->
            throw IllegalStateException(err.optString("message", "WPS笔记 MCP 初始化失败"))
        }
        runCatching {
            postRpc(
                mcpUrl,
                apiKey,
                activeAuthMode,
                sid,
                JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                },
            )
        }
        var seq = 2
        val toolNames = LinkedHashSet<String>()
        runCatching {
            val (_, listResp) = postRpc(
                mcpUrl,
                apiKey,
                activeAuthMode,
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
                    val name = toolsArr.optJSONObject(i)?.optString("name")?.trim().orEmpty()
                    if (name.isNotBlank()) toolNames += name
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
            val (_, resp) = postRpc(mcpUrl, apiKey, activeAuthMode, sid, callPayload)
            extractToolPayload(resp)
        }
        block(McpSessionContext(toolNames, caller))
    }

    private val ILLEGAL_XML_CHARS_REGEX = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\uFFFE\uFFFF]""")

    internal fun stripIllegalXmlChars(text: String): String =
        text.replace(ILLEGAL_XML_CHARS_REGEX, "")

    internal fun escapeXml(text: String): String = stripIllegalXmlChars(text)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    internal fun unescapeXml(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    private val SILENT_XML_ERROR_HANDLER = object : ErrorHandler {
        override fun warning(exception: SAXParseException) {}
        override fun error(exception: SAXParseException) {
            throw exception
        }
        override fun fatalError(exception: SAXParseException) {
            throw exception
        }
    }

    /**
     * 0.41.0：本地校验 XML 片段是否为合法闭合 XML，避免向 WPS 云端 MCP 提交非法嵌套触发 4008002105。
     */
    internal fun isWellFormedXmlFragment(xmlFragment: String): Boolean {
        if (xmlFragment.isBlank()) return false
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            val builder = factory.newDocumentBuilder()
            builder.setErrorHandler(SILENT_XML_ERROR_HANDLER)
            builder.parse(InputSource(StringReader("<root>$xmlFragment</root>")))
            true
        }.getOrDefault(false)
    }

    internal sealed class WpsContentSegment {
        data class TextXml(val xml: String, val plainXml: String = xml) : WpsContentSegment()
        data class Image(val src: String, val alt: String = "") : WpsContentSegment()
    }

    private val MD_LINK_REGEX = Regex("""\[([^\]\n]+)\]\((https?://[^)\s]+)\)""")
    private val MD_BOLD_REGEX = Regex("""\*\*([^*\n]+?)\*\*""")
    private val MD_STRIKE_REGEX = Regex("""~~([^~\n]+?)~~""")
    private val MD_ITALIC_REGEX = Regex("""(?<!\*)\*([^*\n]+?)\*(?!\*)""")
    private val MD_INLINE_CODE_REGEX = Regex("""`([^`\n]+?)`""")
    private val HTML_ALT_REGEX = Regex("""\balt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val COMBINED_IMAGE_REGEX = Regex(
        """(!\[([^\]\n]*)\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\))|(<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>)""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 将单行 Markdown 行内格式（粗体、斜体、删除线、链接、行内代码）转为 WPS 语义 XML。
     * 0.41.0：先对链接占位保护避免 URL 内的 `*`/`~` 破坏 `href` 属性，并对生成结果做 XML 合法性校验，
     * 若出现交叉嵌套（如 `**a *b** c*`）则自动回退为纯转义文本。
     */
    internal fun formatInlineMarkdownToWpsXml(raw: String): String {
        val escaped = escapeXml(raw)
        if (escaped.isBlank()) return escaped
        val linkPlaceholders = ArrayList<Pair<String, String>>()
        var res = escaped.replace(MD_LINK_REGEX) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            val token = "\uE000WLINK${linkPlaceholders.size}\uE001"
            linkPlaceholders += token to """<a href="$url">$label</a>"""
            token
        }
        // 粗体 **text**
        res = res.replace(MD_BOLD_REGEX) { m -> "<strong>${m.groupValues[1]}</strong>" }
        // 删除线 ~~text~~
        res = res.replace(MD_STRIKE_REGEX) { m -> "<s>${m.groupValues[1]}</s>" }
        // 斜体 *text*
        res = res.replace(MD_ITALIC_REGEX) { m -> "<em>${m.groupValues[1]}</em>" }
        // 行内代码 `code`
        res = res.replace(MD_INLINE_CODE_REGEX) { m -> m.groupValues[1] }
        for ((token, anchor) in linkPlaceholders) {
            res = res.replace(token, anchor)
        }
        return if (isWellFormedXmlFragment("<p>$res</p>")) res else escaped
    }

    /**
     * 0.41.0：将 Markdown 转为仅含 `<p>` 的纯安全 XML，用于复杂语法或 WPS 4008002105 校验失败时的兜底重试。
     */
    internal fun markdownToSafePlainWpsXml(markdown: String, extraTag: String? = null): String {
        val sb = StringBuilder()
        val lines = stripIllegalXmlChars(markdown).replace("\r\n", "\n").lines()
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            sb.append("<p>").append(escapeXml(rawLine.trimEnd())).append("</p>")
        }
        val cleanTag = stripIllegalXmlChars(extraTag.orEmpty()).trim().trimStart('#').trim()
        if (cleanTag.isNotBlank()) {
            sb.append("<p>#").append(escapeXml(cleanTag)).append("</p>")
        }
        return sb.toString().ifBlank { "<p></p>" }
    }

    /**
     * 将 Markdown 转为 WPS笔记语义 XML 块序列（纯文本块）。
     */
    internal fun markdownToWpsXml(markdown: String, extraTag: String? = null): String {
        val sb = StringBuilder()
        val lines = stripIllegalXmlChars(markdown).replace("\r\n", "\n").lines()
        var inCode = false
        var codeLang = ""
        val codeBuf = ArrayList<String>()

        fun flushCode() {
            if (codeBuf.isNotEmpty()) {
                val langAttr = if (codeLang.isNotBlank()) """ lang="${escapeXml(codeLang)}"""" else ""
                sb.append("<codeblock").append(langAttr).append(">")
                    .append(escapeXml(codeBuf.joinToString("\n")))
                    .append("</codeblock>")
                codeBuf.clear()
                codeLang = ""
            }
        }

        val orderedListRegex = Regex("""^\d+\.\s+(.+)$""")
        val todoCheckedRegex = Regex("""^[-*]\s+\[[xX]\]\s+(.+)$""")
        val todoUncheckedRegex = Regex("""^[-*]\s+\[\s\]\s+(.+)$""")

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                if (!inCode) {
                    inCode = true
                    codeLang = trimmed.removePrefix("```").trim()
                } else {
                    inCode = false
                    flushCode()
                }
                continue
            }
            if (inCode) {
                codeBuf += rawLine
                continue
            }
            val todoChecked = todoCheckedRegex.matchEntire(trimmed)
            val todoUnchecked = todoUncheckedRegex.matchEntire(trimmed)
            val ordered = orderedListRegex.matchEntire(trimmed)
            when {
                trimmed.isEmpty() -> continue
                trimmed.startsWith("###### ") -> sb.append("<h6>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("###### ").trim())).append("</h6>")
                trimmed.startsWith("##### ") -> sb.append("<h5>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("##### ").trim())).append("</h5>")
                trimmed.startsWith("#### ") -> sb.append("<h4>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("#### ").trim())).append("</h4>")
                trimmed.startsWith("### ") -> sb.append("<h3>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("### ").trim())).append("</h3>")
                trimmed.startsWith("## ") -> sb.append("<h2>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("## ").trim())).append("</h2>")
                trimmed.startsWith("# ") -> sb.append("<h1>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("# ").trim())).append("</h1>")
                trimmed.startsWith("> ") -> sb.append("<blockquote><p>").append(formatInlineMarkdownToWpsXml(trimmed.removePrefix("> ").trim())).append("</p></blockquote>")
                trimmed == "---" || trimmed == "***" -> sb.append("<hr/>")
                todoChecked != null -> sb.append("""<p listType="todo" listLevel="0" checked="1">""").append(formatInlineMarkdownToWpsXml(todoChecked.groupValues[1].trim())).append("</p>")
                todoUnchecked != null -> sb.append("""<p listType="todo" listLevel="0" checked="0">""").append(formatInlineMarkdownToWpsXml(todoUnchecked.groupValues[1].trim())).append("</p>")
                trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                    sb.append("""<p listType="bullet" listLevel="0">""").append(formatInlineMarkdownToWpsXml(trimmed.substring(2).trim())).append("</p>")
                ordered != null ->
                    sb.append("""<p listType="ordered" listLevel="0">""").append(formatInlineMarkdownToWpsXml(ordered.groupValues[1].trim())).append("</p>")
                else -> sb.append("<p>").append(formatInlineMarkdownToWpsXml(rawLine.trimEnd())).append("</p>")
            }
        }
        if (inCode) flushCode()
        val cleanTag = stripIllegalXmlChars(extraTag.orEmpty()).trim().trimStart('#').trim()
        if (cleanTag.isNotBlank()) {
            sb.append("<p><tag>#").append(escapeXml(cleanTag)).append("</tag></p>")
        }
        val candidate = sb.toString().ifBlank { "<p></p>" }
        return if (isWellFormedXmlFragment(candidate)) candidate else markdownToSafePlainWpsXml(markdown, extraTag)
    }

    /**
     * 0.40.9：将含图床图片（`![alt](https://...)` 或 `<img src="...">`）的 Markdown 拆分为有序的文本 XML 段与图片段，
     * 便于通过 WPS 云端 MCP 专用 `insert_image` 接口真正渲染出图片块而非显示 Markdown 源码。
     */
    internal fun splitMarkdownIntoWpsSegments(markdown: String, extraTag: String? = null): List<WpsContentSegment> {
        val segments = ArrayList<WpsContentSegment>()
        val textLines = ArrayList<String>()
        var inCode = false

        fun flushText() {
            if (textLines.isEmpty()) return
            val joined = textLines.joinToString("\n").trim()
            textLines.clear()
            if (joined.isNotEmpty()) {
                val xml = markdownToWpsXml(joined, extraTag = null)
                val plainXml = markdownToSafePlainWpsXml(joined, extraTag = null)
                if (xml.isNotBlank() && xml != "<p></p>") {
                    segments += WpsContentSegment.TextXml(xml = xml, plainXml = plainXml)
                }
            }
        }

        fun isSupportedImageSrc(url: String): Boolean {
            val u = url.trim().lowercase()
            return u.startsWith("https://") || u.startsWith("http://") || u.startsWith("data:image/")
        }

        for (rawLine in stripIllegalXmlChars(markdown).replace("\r\n", "\n").lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                inCode = !inCode
                textLines += rawLine
                continue
            }
            if (inCode) {
                textLines += rawLine
                continue
            }
            val matches = COMBINED_IMAGE_REGEX.findAll(rawLine).toList()
            if (matches.isEmpty()) {
                textLines += rawLine
                continue
            }
            var cursor = 0
            for (m in matches) {
                val before = rawLine.substring(cursor, m.range.first).trim()
                if (before.isNotEmpty()) {
                    textLines += before
                }
                val mdSrc = m.groupValues.getOrNull(3).orEmpty().trim()
                val mdAlt = m.groupValues.getOrNull(2).orEmpty().trim()
                val htmlTag = m.groupValues.getOrNull(4).orEmpty()
                val htmlSrc = m.groupValues.getOrNull(5).orEmpty().trim()
                val src = if (mdSrc.isNotEmpty()) mdSrc else htmlSrc
                val alt = if (mdSrc.isNotEmpty()) mdAlt else HTML_ALT_REGEX.find(htmlTag)?.groupValues?.getOrNull(1).orEmpty().trim()
                if (isSupportedImageSrc(src)) {
                    flushText()
                    segments += WpsContentSegment.Image(src = src, alt = alt)
                } else {
                    textLines += m.value
                }
                cursor = m.range.last + 1
            }
            val after = rawLine.substring(cursor).trim()
            if (after.isNotEmpty()) {
                textLines += after
            }
        }
        flushText()

        val cleanTag = stripIllegalXmlChars(extraTag.orEmpty()).trim().trimStart('#').trim()
        if (cleanTag.isNotBlank()) {
            segments += WpsContentSegment.TextXml(
                xml = "<p><tag>#${escapeXml(cleanTag)}</tag></p>",
                plainXml = "<p>#${escapeXml(cleanTag)}</p>",
            )
        }
        if (segments.isEmpty()) {
            segments += WpsContentSegment.TextXml("<p></p>", "<p></p>")
        }
        return segments
    }

    /**
     * 将 WPS笔记 read_note 返回的 XML/文本转为 Markdown。
     */
    internal fun wpsXmlToMarkdown(rawXml: String): String {
        val s = rawXml.trim()
        if (s.isBlank()) return ""
        if (!s.contains("<")) return s
        var text = s
            .replace(Regex("<h1[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL)) { "# ${it.groupValues[1].trim()}\n\n" }
            .replace(Regex("<h2[^>]*>(.*?)</h2>", RegexOption.DOT_MATCHES_ALL)) { "## ${it.groupValues[1].trim()}\n\n" }
            .replace(Regex("<h3[^>]*>(.*?)</h3>", RegexOption.DOT_MATCHES_ALL)) { "### ${it.groupValues[1].trim()}\n\n" }
            .replace(Regex("<h[4-6][^>]*>(.*?)</h[4-6]>", RegexOption.DOT_MATCHES_ALL)) { "#### ${it.groupValues[1].trim()}\n\n" }
            .replace(Regex("<li[^>]*>(.*?)</li>", RegexOption.DOT_MATCHES_ALL)) { "- ${it.groupValues[1].trim()}\n" }
            .replace(Regex("<blockquote[^>]*>(.*?)</blockquote>", RegexOption.DOT_MATCHES_ALL)) { "> ${it.groupValues[1].trim()}\n\n" }
            .replace(Regex("<codeblock[^>]*>(.*?)</codeblock>", RegexOption.DOT_MATCHES_ALL)) { "```\n${it.groupValues[1].trim()}\n```\n\n" }
            .replace(Regex("<pre[^>]*><code[^>]*>(.*?)</code></pre>", RegexOption.DOT_MATCHES_ALL)) { "```\n${it.groupValues[1].trim()}\n```\n\n" }
            .replace(Regex("<hr\\s*/?>"), "\n---\n\n")
            .replace(Regex("<br\\s*/?>"), "\n")
            .replace(Regex("</p>"), "\n\n")
            .replace(Regex("<p[^>]*>"), "")
            .replace(Regex("<[^>]+>"), "")
        text = unescapeXml(text)
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        return text
    }

    internal fun extractNoteArray(data: JSONObject): JSONArray {
        return data.optJSONArray("notes")
            ?: data.optJSONArray("items")
            ?: data.optJSONArray("list")
            ?: data.optJSONArray("records")
            ?: data.optJSONObject("data")?.let { d ->
                d.optJSONArray("notes") ?: d.optJSONArray("items") ?: d.optJSONArray("list")
            }
            ?: JSONArray()
    }

    internal fun parseNoteSummary(o: JSONObject): WpsNoteSummary? {
        val trashRaw = o.opt("trash_status")
        val isTrashed = when (trashRaw) {
            is Boolean -> trashRaw
            is Number -> trashRaw.toInt() > 0
            is String -> trashRaw.trim().lowercase() in setOf("1", "true", "trashed", "deleted")
            else -> false
        }
        if (isTrashed) return null
        val id = o.optString("note_id").trim()
            .ifBlank { o.optString("id").trim() }
            .ifBlank { o.optString("file_id").trim() }
        if (id.isBlank()) return null
        val intro = o.optString("intro").trim()
            .ifBlank { o.optString("snippet").trim() }
            .ifBlank { o.optString("summary").trim() }
        val title = o.optString("title").trim()
            .ifBlank { o.optString("file_name").trim() }
            .ifBlank { o.optString("name").trim() }
            .ifBlank { intro.lineSequence().firstOrNull { it.isNotBlank() }?.take(40).orEmpty() }
            .ifBlank { "WPS笔记" }
        val updatedAtMs = parseTimestampMs(
            o.opt("update_time") ?: o.opt("updated_at") ?: o.opt("modified_at") ?: o.opt("create_time"),
        )
        val tags = ArrayList<String>()
        o.optJSONArray("tags")?.let { arr ->
            for (i in 0 until arr.length()) {
                val tObj = arr.optJSONObject(i)
                val tName = tObj?.optString("path")?.trim()?.ifBlank { tObj.optString("name").trim() }
                    ?: arr.optString(i).trim()
                if (tName.isNotBlank()) tags += tName.trimStart('#')
            }
        }
        return WpsNoteSummary(id = id, title = title, updatedAtMs = updatedAtMs, tags = tags, intro = intro)
    }

    private fun parseTimestampMs(raw: Any?): Long {
        if (raw == null) return 0L
        return when (raw) {
            is Number -> {
                val v = raw.toLong()
                if (v in 1L..9_999_999_999L) v * 1000L else v
            }
            is String -> {
                val s = raw.trim()
                s.toLongOrNull()?.let { v ->
                    return if (v in 1L..9_999_999_999L) v * 1000L else v
                }
                0L
            }
            else -> 0L
        }
    }

    /**
     * 1. 验证云端 MCP 连接并拉取 WPS笔记标签列表。
     */
    suspend fun verifyAndFetchTags(
        context: Context,
        endpoint: String,
        apiKey: String,
    ): Result<List<WpsTagItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val (resolvedEp, resolvedKey) = parseEndpointAndKey(endpoint, apiKey)
            require(resolvedKey.isNotBlank()) { "请填写 WPS笔记云端 MCP API Key（或粘贴 JSON 配置）" }
            val tags = LinkedHashMap<String, WpsTagItem>()
            withMcpSession(resolvedEp, resolvedKey) { session ->
                val tagTool = when {
                    "find_tags" in session.availableTools -> "find_tags"
                    "list_tags" in session.availableTools -> "list_tags"
                    session.availableTools.isEmpty() -> "find_tags"
                    else -> null
                }
                if (tagTool == "find_tags") {
                    val data = session.call("find_tags", JSONObject())
                    val arr = data.optJSONArray("tags")
                        ?: data.optJSONArray("items")
                        ?: data.optJSONObject("data")?.optJSONArray("tags")
                        ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i)
                        val id = item?.optString("tag_id")?.trim()?.ifBlank { item.optString("id").trim() }
                            ?: item?.optString("name")?.trim()
                            ?: arr.optString(i).trim()
                        val name = item?.optString("path")?.trim()?.ifBlank { item.optString("name").trim() }
                            ?: arr.optString(i).trim()
                        val cleanName = name.trimStart('#')
                        if (cleanName.isNotBlank()) {
                            tags[cleanName] = WpsTagItem(id = id.ifBlank { cleanName }, name = cleanName)
                        }
                    }
                } else if (tagTool == "list_tags") {
                    var cursor: String? = null
                    for (round in 0 until 10) {
                        val args = JSONObject().apply {
                            put("limit", 100)
                            if (!cursor.isNullOrBlank()) put("cursor", cursor)
                        }
                        val data = session.call("list_tags", args)
                        val arr = data.optJSONArray("tags")
                            ?: data.optJSONArray("items")
                            ?: data.optJSONObject("data")?.optJSONArray("tags")
                            ?: JSONArray()
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i)
                            val id = item?.optString("tag_id")?.trim()?.ifBlank { item.optString("id").trim() }
                                ?: item?.optString("name")?.trim()
                                ?: arr.optString(i).trim()
                            val name = item?.optString("path")?.trim()?.ifBlank { item.optString("name").trim() }
                                ?: arr.optString(i).trim()
                            val cleanName = name.trimStart('#')
                            if (cleanName.isNotBlank()) {
                                tags[cleanName] = WpsTagItem(id = id.ifBlank { cleanName }, name = cleanName)
                            }
                        }
                        val nextToken = data.optString("next_token").trim()
                            .ifBlank { data.optString("next_cursor").trim() }
                        val hasMore = data.optBoolean("has_more", false)
                        if (!hasMore || nextToken.isBlank() || nextToken == cursor) break
                        cursor = nextToken
                    }
                } else if ("list_notes" in session.availableTools) {
                    session.call("list_notes", JSONObject().apply { put("limit", 20) })
                }
            }
            val list = tags.values.sortedBy { it.name }
            val current = WpsNoteConfigStore.load(context)
            WpsNoteConfigStore.save(
                context,
                current.copy(
                    endpoint = resolvedEp,
                    apiKey = resolvedKey,
                    cachedTags = list,
                ),
            )
            list
        }
    }

    internal fun resolveTagIdForQuery(spaceKey: String, cachedTags: List<WpsTagItem>): String {
        val clean = spaceKey.trim().trimStart('#').trim()
        return cachedTags.firstOrNull {
            it.name.equals(clean, ignoreCase = true) || it.id == clean
        }?.id?.takeIf { it.isNotBlank() } ?: clean
    }

    private fun fetchNotesForSpace(
        session: McpSessionContext,
        spaceKey: String,
        cachedTags: List<WpsTagItem> = emptyList(),
    ): List<WpsNoteSummary> {
        val result = LinkedHashMap<String, WpsNoteSummary>()
        if (spaceKey != ALL_NOTES_SENTINEL) {
            if ("get_notes_by_tag" in session.availableTools || session.availableTools.isEmpty()) {
                val primaryTagId = resolveTagIdForQuery(spaceKey, cachedTags)
                val candidates = listOf(primaryTagId, spaceKey).distinct()
                for (tagParam in candidates) {
                    var cursor: String? = null
                    var rounds = 0
                    var callSucceeded = false
                    while (rounds < 10) {
                        val tData = runCatching {
                            session.call("get_notes_by_tag", JSONObject().apply {
                                put("tag_id", tagParam)
                                put("limit", 100)
                                if (!cursor.isNullOrBlank()) put("cursor", cursor)
                            })
                        }.getOrNull() ?: break
                        callSucceeded = true
                        val arr = extractNoteArray(tData)
                        val beforeSize = result.size
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let(::parseNoteSummary)?.let { result[it.id] = it }
                        }
                        val nextCursor = tData.optString("next_cursor").trim()
                            .ifBlank { tData.optString("cursor").trim() }
                        val hasMore = tData.optBoolean("has_more", false)
                        if (!hasMore || nextCursor.isBlank() || nextCursor == cursor || result.size == beforeSize) break
                        cursor = nextCursor
                        rounds += 1
                    }
                    if (result.isNotEmpty() || callSucceeded) break
                }
                if (result.isNotEmpty()) return result.values.toList()
            }
            // 若 get_notes_by_tag 不可用，尝试按标签关键词搜索（list_notes 不返回 tags 字段）
            if ("search_notes" in session.availableTools) {
                val sData = runCatching {
                    session.call("search_notes", JSONObject().apply {
                        put("keywords", JSONArray().put(spaceKey))
                        put("search_type", "tag")
                        put("limit", 50)
                    })
                }.getOrNull()
                if (sData != null) {
                    val arr = extractNoteArray(sData)
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let(::parseNoteSummary)?.let { result[it.id] = it }
                    }
                    if (result.isNotEmpty()) return result.values.toList()
                }
            }
            return result.values.toList()
        }

        // 全部笔记：list_notes 使用云端 MCP 2.0 cursor 分页拉取
        var cursor: String? = null
        var rounds = 0
        while (rounds < 10) {
            val args = JSONObject().apply {
                put("limit", 50)
                put("order_by", "update_time")
                put("order_direction", "DESC")
                if (!cursor.isNullOrBlank()) put("cursor", cursor)
            }
            var data = session.call("list_notes", args)
            var arr = extractNoteArray(data)
            if (rounds == 0 && arr.length() == 0) {
                // 兼容服务端默认参数：不传排序字段重试一次
                val fallbackData = runCatching {
                    session.call("list_notes", JSONObject().put("limit", 50))
                }.getOrNull()
                if (fallbackData != null) {
                    data = fallbackData
                    arr = extractNoteArray(fallbackData)
                }
            }
            if (arr.length() == 0) break
            val beforeSize = result.size
            for (i in 0 until arr.length()) {
                val summary = arr.optJSONObject(i)?.let(::parseNoteSummary) ?: continue
                result[summary.id] = summary
            }
            val nextCursor = data.optString("next_cursor").trim()
                .ifBlank { data.optString("cursor").trim() }
            val hasMore = data.optBoolean("has_more", nextCursor.isNotBlank())
            if (!hasMore || nextCursor.isBlank() || nextCursor == cursor || result.size == beforeSize) break
            cursor = nextCursor
            rounds += 1
        }
        return result.values.toList()
    }

    private fun readFullNoteMarkdown(session: McpSessionContext, noteId: String): String {
        val parts = ArrayList<String>()
        var offset: Any? = null
        var rounds = 0
        while (rounds < 10) {
            val args = JSONObject().apply {
                put("note_id", noteId)
                if (offset != null) put("offset", offset)
            }
            val data = session.call("read_note", args)
            val contentXml = data.optString("content").trim()
                .ifBlank { data.optString("markdown").trim() }
                .ifBlank { data.optString("xml").trim() }
                .ifBlank { data.optString("rawText").trim() }
            if (contentXml.isNotBlank()) {
                parts += wpsXmlToMarkdown(contentXml)
            } else {
                val blocks = data.optJSONArray("blocks")
                if (blocks != null) {
                    val bSb = StringBuilder()
                    for (i in 0 until blocks.length()) {
                        val b = blocks.optJSONObject(i) ?: continue
                        val bXml = b.optString("xml").ifBlank { b.optString("content") }
                        val md = wpsXmlToMarkdown(bXml)
                        if (md.isNotBlank()) {
                            if (bSb.isNotEmpty()) bSb.append("\n\n")
                            bSb.append(md)
                        }
                    }
                    if (bSb.isNotEmpty()) parts += bSb.toString()
                }
            }
            val pagObj = data.optJSONObject("pagination")
            val hasMore = pagObj?.optBoolean("has_more", false)
                ?: data.optBoolean("has_more", false)
                || data.optBoolean("truncated", false)
            val nextOffset = pagObj?.opt("next_offset") ?: data.opt("next_offset")
            if (!hasMore || nextOffset == null || nextOffset == JSONObject.NULL) break
            offset = nextOffset
            rounds += 1
        }
        return parts.filter { it.isNotBlank() }.joinToString("\n\n").trim()
    }

    private fun fetchOutlineBlockIds(session: McpSessionContext, noteId: String): List<String> {
        val outline = runCatching {
            session.call(
                "get_note_outline",
                JSONObject().apply {
                    put("note_id", noteId)
                    put("include_preview", false)
                },
            )
        }.getOrNull() ?: return emptyList()
        val blocks = outline.optJSONArray("blocks") ?: return emptyList()
        val ids = ArrayList<String>()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            val bid = b.optString("id").trim().ifBlank { b.optString("block_id").trim() }
            if (bid.isNotBlank()) ids += bid
        }
        return ids
    }

    private fun extractLastBlockId(res: JSONObject?): String? {
        if (res == null) return null
        val direct = res.optString("last_block_id").trim()
            .ifBlank { res.optString("block_id").trim() }
            .ifBlank { res.optString("id").trim() }
        if (direct.isNotBlank()) return direct
        val inserted = res.optJSONArray("inserted_block_ids") ?: res.optJSONArray("block_ids")
        if (inserted != null && inserted.length() > 0) {
            return inserted.optString(inserted.length() - 1).trim().takeIf { it.isNotBlank() }
        }
        return null
    }

    private fun writeMarkdownToNote(
        session: McpSessionContext,
        noteId: String,
        markdown: String,
        extraTag: String? = null,
    ) {
        val cleanTag = extraTag?.trim()?.trimStart('#')?.trim().orEmpty()
        val canUseDedicatedTagTool = cleanTag.isNotBlank() &&
            ("add_note_tags" in session.availableTools || "manage_note_tags" in session.availableTools)
        val segments = splitMarkdownIntoWpsSegments(
            markdown = markdown,
            extraTag = if (canUseDedicatedTagTool) null else cleanTag.ifBlank { null },
        )

        val initialBlockIds = fetchOutlineBlockIds(session, noteId)
        if (initialBlockIds.size > 1) {
            runCatching {
                session.call("edit_block", JSONObject().apply {
                    put("note_id", noteId)
                    put("op", "delete")
                    put("block_ids", JSONArray(initialBlockIds.drop(1)))
                })
            }
        }

        val firstPlaceholderId = initialBlockIds.firstOrNull()
        var anchorBlockId: String? = firstPlaceholderId
        var firstSlotUsed = false

        fun callEditBlockWithXmlFallback(
            primaryXml: String,
            fallbackPlainXml: String,
            buildArgs: (String) -> JSONObject,
        ): JSONObject {
            val safePrimary = if (isWellFormedXmlFragment(primaryXml)) primaryXml else fallbackPlainXml
            return try {
                session.call("edit_block", buildArgs(safePrimary))
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                val isXmlErr = msg.contains("4008002105") ||
                    msg.contains("valid XML", ignoreCase = true) ||
                    msg.contains("XML", ignoreCase = true)
                if (isXmlErr && fallbackPlainXml != safePrimary) {
                    session.call("edit_block", buildArgs(fallbackPlainXml))
                } else {
                    throw e
                }
            }
        }

        for (seg in segments) {
            when (seg) {
                is WpsContentSegment.TextXml -> {
                    val res = if (!firstSlotUsed && anchorBlockId != null) {
                        firstSlotUsed = true
                        val targetId = anchorBlockId
                        callEditBlockWithXmlFallback(seg.xml, seg.plainXml) { xmlContent ->
                            JSONObject().apply {
                                put("note_id", noteId)
                                put("op", "replace")
                                put("block_id", targetId)
                                put("content", xmlContent)
                            }
                        }
                    } else if (anchorBlockId != null) {
                        val targetId = anchorBlockId
                        callEditBlockWithXmlFallback(seg.xml, seg.plainXml) { xmlContent ->
                            JSONObject().apply {
                                put("note_id", noteId)
                                put("op", "insert")
                                put("anchor_id", targetId)
                                put("position", "after")
                                put("content", xmlContent)
                            }
                        }
                    } else {
                        firstSlotUsed = true
                        callEditBlockWithXmlFallback(seg.xml, seg.plainXml) { xmlContent ->
                            JSONObject().apply {
                                put("note_id", noteId)
                                put("op", "insert")
                                put("position", "end")
                                put("content", xmlContent)
                            }
                        }
                    }
                    anchorBlockId = extractLastBlockId(res)
                        ?: fetchOutlineBlockIds(session, noteId).lastOrNull()
                        ?: anchorBlockId
                }
                is WpsContentSegment.Image -> {
                    val currentAnchor = anchorBlockId ?: fetchOutlineBlockIds(session, noteId).lastOrNull()
                    val canInsertImg = "insert_image" in session.availableTools || session.availableTools.isEmpty()
                    val imgRes = if (canInsertImg && currentAnchor != null) {
                        runCatching {
                            session.call("insert_image", JSONObject().apply {
                                put("note_id", noteId)
                                put("anchor_id", currentAnchor)
                                put("position", "after")
                                put("src", seg.src)
                                if (seg.alt.isNotBlank()) put("alt", seg.alt)
                            })
                        }.getOrNull()
                    } else null

                    if (imgRes != null) {
                        anchorBlockId = extractLastBlockId(imgRes)
                            ?: fetchOutlineBlockIds(session, noteId).lastOrNull()
                            ?: currentAnchor
                        if (!firstSlotUsed && firstPlaceholderId != null && firstPlaceholderId != anchorBlockId) {
                            firstSlotUsed = true
                            runCatching {
                                session.call("edit_block", JSONObject().apply {
                                    put("note_id", noteId)
                                    put("op", "delete")
                                    put("block_ids", JSONArray().put(firstPlaceholderId))
                                })
                            }
                        }
                    } else {
                        // 若该图床地址无法被云端拉取，降级为可点击链接而非裸 Markdown 源码
                        val label = seg.alt.ifBlank { "图片链接" }
                        val fallbackXml = """<p><a href="${escapeXml(seg.src)}">[图片] ${escapeXml(label)}</a></p>"""
                        val fallbackPlainXml = "<p>[图片] ${escapeXml(label)}: ${escapeXml(seg.src)}</p>"
                        val fallbackRes = if (!firstSlotUsed && currentAnchor != null) {
                            firstSlotUsed = true
                            callEditBlockWithXmlFallback(fallbackXml, fallbackPlainXml) { xmlContent ->
                                JSONObject().apply {
                                    put("note_id", noteId)
                                    put("op", "replace")
                                    put("block_id", currentAnchor)
                                    put("content", xmlContent)
                                }
                            }
                        } else if (currentAnchor != null) {
                            callEditBlockWithXmlFallback(fallbackXml, fallbackPlainXml) { xmlContent ->
                                JSONObject().apply {
                                    put("note_id", noteId)
                                    put("op", "insert")
                                    put("anchor_id", currentAnchor)
                                    put("position", "after")
                                    put("content", xmlContent)
                                }
                            }
                        } else null
                        anchorBlockId = extractLastBlockId(fallbackRes)
                            ?: fetchOutlineBlockIds(session, noteId).lastOrNull()
                            ?: currentAnchor
                    }
                }
            }
        }

        if (canUseDedicatedTagTool) {
            runCatching {
                if ("add_note_tags" in session.availableTools) {
                    session.call("add_note_tags", JSONObject().apply {
                        put("note_id", noteId)
                        put("tag_names", JSONArray().put(cleanTag))
                    })
                } else {
                    session.call("manage_note_tags", JSONObject().apply {
                        put("note_id", noteId)
                        put("add", JSONArray().put(cleanTag))
                    })
                }
            }
        }
        runCatching {
            if ("sync_note" in session.availableTools) {
                session.call("sync_note", JSONObject().apply { put("note_id", noteId) })
            }
        }
    }

    /**
     * 2. 手动按标签（或全部笔记）拉取 WPS笔记到指定卡片盒。
     */
    suspend fun manualPullFromTag(
        context: Context,
        repository: NoteRepository,
        tagName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val spaceKey = normalizeSpaceKey(tagName)
        val rule = ExternalSyncRule(
            id = "manual_wps_pull",
            name = "手动拉取",
            localBoxName = targetBoxName,
            remoteSpaceId = spaceKey,
            remoteSpaceName = if (spaceKey == ALL_NOTES_SENTINEL) "全部笔记" else "#$spaceKey",
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, rule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 3. 执行单条 WPS笔记同步规则（双向 / 单向拉取 / 单向推送，含统一去重）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WpsNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → WPS笔记」完成云端 MCP 配置" }
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()
            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            withMcpSession(cfg.resolvedEndpoint(), cfg.apiKey) { session ->
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.1f, "正在拉取 WPS笔记列表…")
                    val remoteNotes = fetchNotesForSpace(session, spaceKey, cfg.cachedTags)
                    remoteNotes.forEachIndexed { idx, summary ->
                        onProgress(0.15f + 0.35f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1)), "正在读取：${summary.title}")
                        val body = runCatching { readFullNoteMarkdown(session, summary.id) }.getOrDefault("")
                            .ifBlank { summary.intro }
                            .ifBlank { summary.title }
                        val rHash = contentHash(summary.title, body)
                        val existingMap = byRemote[summary.id]

                        if (existingMap != null) {
                            val localNote = localById[existingMap.localNoteId]
                            if (localNote != null) {
                                val localMd = repository.loadContent(localNote)
                                val lHash = contentHash(localNote.title, localMd)
                                val remoteChanged = rHash != existingMap.contentHash
                                val localChanged = lHash != existingMap.contentHash &&
                                    localNote.updatedAt > existingMap.lastSyncedLocalUpdatedMs
                                if (remoteChanged && !localChanged) {
                                    val updated = repository.saveMarkdown(localNote.id, summary.title, body)
                                    val updatedMap = existingMap.copy(
                                        lastSyncedRemoteUpdatedMs = summary.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                        lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                        contentHash = rHash,
                                    )
                                    byRemote[summary.id] = updatedMap
                                    byLocal[localNote.id] = updatedMap
                                    if (updated != null) localById[localNote.id] = updated
                                    pulledUpdated += 1
                                } else {
                                    skipped += 1
                                }
                                return@forEachIndexed
                            }
                        }

                        val dupLocal = localIndex.findDuplicate(
                            title = summary.title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = byLocal.keys,
                        )
                        if (dupLocal != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dupLocal.id,
                                remoteId = summary.id,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = summary.updatedAtMs,
                                lastSyncedLocalUpdatedMs = dupLocal.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[summary.id] = newMap
                            byLocal[dupLocal.id] = newMap
                            skipped += 1
                            return@forEachIndexed
                        }

                        val created = repository.createBlank()
                        repository.assignNoteToBox(created.id, box.id)
                        val saved = repository.saveMarkdown(created.id, summary.title, body) ?: created
                        if (spaceKey != ALL_NOTES_SENTINEL) {
                            runCatching { repository.addTagToNote(saved.id, spaceKey) }
                        }
                        val newMap = ExternalNoteMapping(
                            localNoteId = saved.id,
                            remoteId = summary.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = summary.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[summary.id] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        pulledNew += 1
                    }
                }

                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    val tagFilter = rule.tagFilter.trim().trimStart('#')
                    val candidates = localById.values.filter { note ->
                        note.boxId == box.id &&
                            (tagFilter.isEmpty() || repository.getTagsForNote(note.id).any { it.path.equals(tagFilter, ignoreCase = true) })
                    }
                    candidates.forEachIndexed { idx, note ->
                        onProgress(0.55f + 0.4f * ((idx + 1).toFloat() / candidates.size.coerceAtLeast(1)), "正在推送：${note.title}")
                        val localMd = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note))
                        val title = note.title.trim().ifBlank { "想记笔记" }
                        val lHash = contentHash(title, localMd)
                        val existingMap = byLocal[note.id]
                        val extraTag = if (spaceKey != ALL_NOTES_SENTINEL) spaceKey else null

                        if (existingMap != null) {
                            if (lHash == existingMap.contentHash) {
                                skipped += 1
                                return@forEachIndexed
                            }
                            val updatedOk = runCatching {
                                if ("update_note_info" in session.availableTools || session.availableTools.isEmpty()) {
                                    session.call("update_note_info", JSONObject().apply {
                                        put("note_id", existingMap.remoteId)
                                        put("title", title)
                                    })
                                }
                                writeMarkdownToNote(session, existingMap.remoteId, localMd, extraTag)
                            }.isSuccess
                            if (updatedOk) {
                                val newMap = existingMap.copy(
                                    lastSyncedLocalUpdatedMs = note.updatedAt,
                                    lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                    contentHash = lHash,
                                )
                                byLocal[note.id] = newMap
                                byRemote[existingMap.remoteId] = newMap
                                pushedUpdated += 1
                                delay(120)
                                return@forEachIndexed
                            }
                        }

                        val createdRes = session.call("create_note", JSONObject().apply {
                            put("title", title)
                        })
                        val newRemoteId = createdRes.optString("note_id").trim()
                            .ifBlank { createdRes.optString("id").trim() }
                        if (newRemoteId.isNotBlank()) {
                            writeMarkdownToNote(session, newRemoteId, localMd, extraTag)
                            val newMap = ExternalNoteMapping(
                                localNoteId = note.id,
                                remoteId = newRemoteId,
                                remoteSpaceId = spaceKey,
                                lastSyncedLocalUpdatedMs = note.updatedAt,
                                lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                contentHash = lHash,
                            )
                            byLocal[note.id] = newMap
                            byRemote[newRemoteId] = newMap
                            pushedNew += 1
                            delay(150)
                        }
                    }
                }
            }

            val mergedMappings = (cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) != spaceKey } + byRemote.values)
                .distinctBy { "${it.remoteSpaceId}::${it.localNoteId}::${it.remoteId}" }
            val report = ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map {
                    if (it.id == rule.id) it.copy(lastRunAt = System.currentTimeMillis(), lastStatus = "拉取 +$pulledNew/↻$pulledUpdated · 推送 +$pushedNew/↻$pushedUpdated · 跳过 $skipped")
                    else it
                }
            } else cfg.rules
            WpsNoteConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1f, "同步完成")
            report
        }
    }

    /**
     * 4. 单条笔记发送到 WPS笔记。
     */
    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        targetTagOrAll: String = ALL_NOTES_SENTINEL,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WpsNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → WPS笔记」完成云端 MCP 配置" }
            val spaceKey = normalizeSpaceKey(targetTagOrAll)
            val title = note.title.trim().ifBlank { "想记笔记" }
            val extraTag = if (spaceKey != ALL_NOTES_SENTINEL) spaceKey else null
            var createdId = ""
            withMcpSession(cfg.resolvedEndpoint(), cfg.apiKey) { session ->
                val createdRes = session.call("create_note", JSONObject().apply {
                    put("title", title)
                })
                createdId = createdRes.optString("note_id").trim()
                    .ifBlank { createdRes.optString("id").trim() }
                require(createdId.isNotBlank()) { "WPS笔记未返回有效的 note_id" }
                writeMarkdownToNote(session, createdId, bodyMarkdown, extraTag)
            }
            createdId
        }
    }
}
