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
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.41.9：腾讯文档（仅在线文档）官方云端 MCP 双向同步服务。
 *
 * 官方接入文档：https://docs.qq.com/aio/p/scscyt11f44r7mn?p=zUl82NjI94qGab1NeQghFDF&nlc=1
 * - 默认 MCP 端点：`https://docs.qq.com/openapi/mcp`（Streamable HTTP / JSON-RPC 2.0）
 * - 个人 Token 获取页：`https://docs.qq.com/open/auth/mcp.html`
 * - 鉴权请求头：`Authorization: <Token>`（支持粘贴纯 Token 或完整 mcpServers JSON 配置片段）
 * - 严格品类过滤：仅同步在线文档（`smartcanvas` / `doc` / `smartdoc` / `word` / `wiki_tdoc`），自动跳过表格/幻灯片/收集表/思维导图/流程图/白板/PDF/文件夹
 * - 拉取：`query_space_node` / `search_space_file` + `get_content`（含结构化 JSON 与图片本地化）
 * - 推送：`create_smartcanvas_by_markdown`（首选）/ `create_word_by_markdown` + 本地图片自动图床上传
 */
data class TencentDocsFolderItem(
    val id: String,
    val name: String,
)

data class TencentDocsFileItem(
    val id: String,
    val title: String,
    val type: String,
    val folderId: String = "",
    val url: String = "",
    val updatedAtMs: Long = 0L,
)

data class TencentDocsConfig(
    val endpoint: String = DEFAULT_MCP_ENDPOINT,
    val apiToken: String = "",
    val cachedFolders: List<TencentDocsFolderItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedEndpoint(): String = endpoint.trim().ifBlank { DEFAULT_MCP_ENDPOINT }

    fun isConfigured(): Boolean = apiToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_MCP_ENDPOINT = "https://docs.qq.com/openapi/mcp"
        const val TOKEN_PORTAL_URL = "https://docs.qq.com/open/auth/mcp.html"
        const val MCP_GUIDE_URL = "https://docs.qq.com/aio/p/scscyt11f44r7mn?p=zUl82NjI94qGab1NeQghFDF&nlc=1"
        const val DOCS_URL = "https://cloud.tencent.com/developer/mcp/server/11803"
    }
}

object TencentDocsConfigStore {
    private const val PREF_NAME = "wantnote_tencent_docs_prefs"
    private const val KEY_TOKEN_ENC = "tdocs_token_enc"
    private const val KEY_META_JSON = "tdocs_meta_json"
    private const val KEY_ALIAS = "wantnote_tdocs_aes_v1"

    private val _state = MutableStateFlow(TencentDocsConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<TencentDocsConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): TencentDocsConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: TencentDocsConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.apiToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, TencentDocsConfig())
    }

    internal fun toMetaJson(config: TencentDocsConfig): String = JSONObject().apply {
        put("endpoint", config.resolvedEndpoint())
        put("lastSyncAt", config.lastSyncAt)
        put("cachedFolders", JSONArray().apply {
            config.cachedFolders.forEach { f ->
                put(JSONObject().apply {
                    put("id", f.id)
                    put("name", f.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiToken: String): TencentDocsConfig {
        if (raw.isBlank()) return TencentDocsConfig(apiToken = apiToken)
        return runCatching {
            val o = JSONObject(raw)
            val folders = ArrayList<TencentDocsFolderItem>()
            o.optJSONArray("cachedFolders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        folders += TencentDocsFolderItem(id = id, name = name)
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
                TencentDocsConfig.DEFAULT_MCP_ENDPOINT
            }
            TencentDocsConfig(
                endpoint = resolvedEp,
                apiToken = apiToken,
                cachedFolders = folders.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { TencentDocsConfig(apiToken = apiToken) }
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
            "gcm:${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(enc, Base64.NO_WRAP)}"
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

object TencentDocsSyncService {
    const val ALL_DOCS_SENTINEL = "__ALL__"
    const val ROOT_FOLDER_SENTINEL = "ROOT"
    private val JSON_MT = "application/json; charset=utf-8".toMediaType()
    private val rpcIdGen = AtomicInteger(1)

    private val ONLINE_DOC_TYPES = setOf(
        "smartcanvas", "doc", "smartdoc", "document", "word", "tdoc", "wiki_tdoc", "online_doc",
        "wiki_file", "file", "0", "10", "docx", "md", "markdown", "text", "txt",
        "文档", "智能文档", "在线文档", "文字", "文字文档",
    )
    private val EXCLUDED_TYPES = setOf(
        "sheet", "smartsheet", "excel", "slide", "ppt", "presentation", "form",
        "mind", "mindmap", "flowchart", "pdf", "folder", "wiki_folder", "dir",
        "whiteboard", "board", "video", "audio", "image", "zip", "link",
        "表格", "智能表格", "幻灯片", "演示", "收集表", "思维导图", "脑图", "流程图", "白板", "文件夹",
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal data class TencentMcpTool(
        val name: String,
        val description: String = "",
        val paramKeys: Set<String> = emptySet(),
        val intParamKeys: Set<String> = emptySet(),
    )

    private data class McpSession(
        val tools: Map<String, TencentMcpTool>,
        val call: (String, JSONObject) -> JSONObject,
    )

    private fun buildJsonBody(payload: JSONObject): RequestBody =
        payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MT)

    internal fun cleanSecret(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        if (s.startsWith("Authorization:", ignoreCase = true)) {
            s = s.substring(14).trim()
        }
        return s.trim('"', '\'', '`').trim()
    }

    /**
     * 解析用户输入的 MCP 端点与个人 Token（支持直接粘贴 Token 或完整 `mcpServers` JSON 配置片段）。
     */
    internal fun parseEndpointAndToken(rawEndpoint: String, rawInput: String): Pair<String, String> {
        val defaultEp = rawEndpoint.trim().ifBlank { TencentDocsConfig.DEFAULT_MCP_ENDPOINT }
        val trimmed = rawInput.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        val braceStart = trimmed.indexOf('{')
        val braceEnd = trimmed.lastIndexOf('}')
        if (braceStart >= 0 && braceEnd > braceStart) {
            val parsed = runCatching { JSONObject(trimmed.substring(braceStart, braceEnd + 1)) }.getOrNull()
            if (parsed != null) {
                val servers = parsed.optJSONObject("mcpServers")
                val root = servers?.optJSONObject("tencent-docs")
                    ?: servers?.let { s ->
                        val keys = s.keys()
                        if (keys.hasNext()) s.optJSONObject(keys.next()) else null
                    }
                    ?: parsed
                val url = root.optString("url").trim().ifBlank { defaultEp }
                val headers = root.optJSONObject("headers")
                var token = ""
                if (headers != null) {
                    val hk = headers.keys()
                    while (hk.hasNext()) {
                        val k = hk.next()
                        if (k.equals("Authorization", ignoreCase = true)) {
                            val v = headers.optString(k).trim()
                            if (v.isNotBlank()) {
                                token = v
                                break
                            }
                        }
                    }
                }
                if (token.isBlank()) {
                    token = root.optString("token").trim()
                        .ifBlank { root.optString("accessToken").trim() }
                        .ifBlank { root.optString("apiToken").trim() }
                }
                val cleaned = cleanSecret(token)
                if (cleaned.isNotBlank()) {
                    return url to cleaned
                }
            }
        }
        return defaultEp to cleanSecret(trimmed)
    }

    /**
     * 严格过滤：仅允许腾讯文档中的「在线文档」（smartcanvas / doc / smartdoc / word / wiki_tdoc），
     * 排除表格、幻灯片、收集表、思维导图、流程图、白板、PDF 与文件夹。
     */
    internal fun isOnlineDocumentType(rawType: String?, fileName: String? = null): Boolean {
        val name = fileName?.trim()?.lowercase().orEmpty()
        if (name.endsWith(".xlsx") || name.endsWith(".xls") || name.endsWith(".csv") ||
            name.endsWith(".pptx") || name.endsWith(".ppt") || name.endsWith(".pdf") ||
            name.endsWith(".xmind") || name.endsWith(".zip") || name.endsWith(".png") ||
            name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".mp4")
        ) {
            return false
        }
        val t = rawType?.trim()?.lowercase().orEmpty()
        if (t.isNotEmpty()) {
            if (t in EXCLUDED_TYPES) return false
            if (t.contains("sheet") || t.contains("excel") || t.contains("slide") ||
                t.contains("ppt") || t.contains("form") || t.contains("mind") ||
                t.contains("flowchart") || t.contains("board") || t.contains("pdf") ||
                t.contains("folder") || t.contains("表格") || t.contains("幻灯片") ||
                t.contains("演示") || t.contains("收集表") || t.contains("脑图") ||
                t.contains("导图") || t.contains("流程图") || t.contains("白板") ||
                t.contains("文件夹")
            ) {
                return false
            }
            if (t in ONLINE_DOC_TYPES) return true
            if (t.contains("smartcanvas") || t.contains("doc") || t.contains("word") ||
                t.contains("text") || t.contains("markdown") || t.contains("file") ||
                t.contains("文档") || t.contains("文字")
            ) {
                return true
            }
            return false
        }
        return name.isNotBlank()
    }

    internal fun normalizeSpaceKey(rawSpaceId: String?): String {
        val raw = rawSpaceId?.trim().orEmpty()
        return when {
            raw.isEmpty() ||
                raw.equals(ALL_DOCS_SENTINEL, ignoreCase = true) ||
                raw.equals("ALL", ignoreCase = true) ||
                raw.equals("DEFAULT", ignoreCase = true) ||
                raw.equals("__DEFAULT__", ignoreCase = true) -> ALL_DOCS_SENTINEL
            else -> raw
        }
    }

    fun availableSpaceOptions(cfg: TencentDocsConfig): List<Pair<String, String>> {
        val base = mutableListOf(
            ALL_DOCS_SENTINEL to "全部在线文档",
            ROOT_FOLDER_SENTINEL to "根目录在线文档",
        )
        cfg.cachedFolders.forEach { f ->
            if (f.id.isNotBlank() && f.name.isNotBlank()) {
                base += f.id to "📁 ${f.name}"
            }
        }
        return base
    }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * 将腾讯文档结构化 JSON（或纯文本/HTML）转换为标准 Markdown。
     */
    internal fun tencentDocJsonToMarkdown(root: JSONObject): String {
        val data = root.optJSONObject("data") ?: root
        val bodyObj = data.optJSONObject("body")
            ?: data.optJSONObject("document")?.optJSONObject("body")
            ?: data.optJSONObject("content")
        val paragraphs = bodyObj?.optJSONArray("paragraphs")
            ?: data.optJSONArray("paragraphs")
            ?: bodyObj?.optJSONArray("blocks")
        if (paragraphs != null && paragraphs.length() > 0) {
            val lines = ArrayList<String>()
            for (i in 0 until paragraphs.length()) {
                val p = paragraphs.optJSONObject(i) ?: continue
                val style = p.optJSONObject("paragraphStyle") ?: p.optJSONObject("style")
                val namedStyle = style?.optString("namedStyleType")
                    ?.ifBlank { style.optString("heading") }
                    ?.uppercase().orEmpty()
                val bullet = p.optJSONObject("bullet") ?: p.optJSONObject("list")
                val elements = p.optJSONArray("elements") ?: p.optJSONArray("runs")
                val sb = StringBuilder()
                if (elements != null) {
                    for (j in 0 until elements.length()) {
                        val el = elements.optJSONObject(j) ?: continue
                        val tr = el.optJSONObject("textRun") ?: el
                        var text = tr.optString("content").ifBlank { tr.optString("text") }
                        if (text.isEmpty()) {
                            val imgUrl = el.optJSONObject("inlineObjectElement")?.optString("url")
                                ?.ifBlank { el.optJSONObject("image")?.optString("url").orEmpty() }
                                ?.trim().orEmpty()
                            if (imgUrl.isNotBlank()) sb.append("![图片]($imgUrl)")
                            continue
                        }
                        val ts = tr.optJSONObject("textStyle") ?: tr.optJSONObject("style")
                        if (ts != null) {
                            val link = ts.optJSONObject("link")?.optString("url").orEmpty().trim()
                            if (ts.optBoolean("code", false)) text = "`$text`"
                            if (ts.optBoolean("bold", false)) text = "**$text**"
                            if (ts.optBoolean("italic", false)) text = "*$text*"
                            if (ts.optBoolean("strikethrough", false)) text = "~~$text~~"
                            if (link.isNotBlank()) text = "[$text]($link)"
                        }
                        sb.append(text)
                    }
                } else {
                    sb.append(p.optString("text").ifBlank { p.optString("content") })
                }
                val lineText = sb.toString().trimEnd('\r', '\n')
                val prefix = when {
                    namedStyle == "HEADING_1" || namedStyle == "H1" -> "# "
                    namedStyle == "HEADING_2" || namedStyle == "H2" -> "## "
                    namedStyle == "HEADING_3" || namedStyle == "H3" -> "### "
                    namedStyle == "HEADING_4" || namedStyle == "H4" -> "#### "
                    bullet != null -> {
                        val bType = bullet.optString("type").lowercase()
                        when {
                            bType.contains("check") || bType.contains("todo") ->
                                if (bullet.optBoolean("checked", false)) "- [x] " else "- [ ] "
                            !bType.contains("unorder") && (bType.contains("order") || bType.contains("num")) -> "1. "
                            else -> "- "
                        }
                    }
                    else -> ""
                }
                lines += "$prefix$lineText"
            }
            return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        }

        val mdDirect = data.optString("markdown")
            .ifBlank { data.optString("mdx") }
            .ifBlank { data.optString("content") }
            .ifBlank { data.optString("text") }
            .ifBlank { root.optString("rawText") }
            .trim()
        if (mdDirect.isNotBlank()) {
            return if (mdDirect.contains("<p", ignoreCase = true) || mdDirect.contains("<div", ignoreCase = true)) {
                OneNoteSyncService.oneNoteHtmlToMarkdown(mdDirect)
            } else {
                mdDirect
            }
        }
        val html = data.optString("html").trim()
        if (html.isNotBlank()) {
            return OneNoteSyncService.oneNoteHtmlToMarkdown(html)
        }
        return ""
    }

    // ==================== MCP Streamable HTTP 通信层 ====================

    private fun parseRpcResponseBody(rawBody: String): JSONObject {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return JSONObject()
        if (trimmed.startsWith("{")) {
            return JSONObject(trimmed)
        }
        val dataLines = ArrayList<String>()
        trimmed.lines().forEach { line ->
            val t = line.trim()
            if (t.startsWith("data:", ignoreCase = true)) {
                val payload = t.substring(5).trim()
                if (payload.isNotEmpty() && payload != "[DONE]") {
                    dataLines += payload
                }
            }
        }
        for (candidate in dataLines.asReversed()) {
            if (candidate.startsWith("{")) {
                runCatching { return JSONObject(candidate) }
            }
        }
        error("腾讯文档 MCP 返回无法解析的数据格式：${trimmed.take(200)}")
    }

    private fun postRpc(
        endpoint: String,
        authHeaderValue: String,
        sessionId: String?,
        payload: JSONObject,
    ): Pair<String?, JSONObject> {
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .addHeader("Authorization", authHeaderValue)
            .addHeader("Accept", "application/json, text/event-stream")
            .addHeader("Content-Type", "application/json")
            .post(buildJsonBody(payload))
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.addHeader("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val nextSid = resp.header("Mcp-Session-Id")
                ?: resp.header("mcp-session-id")
                ?: sessionId
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("腾讯文档 MCP Token 鉴权失败（HTTP ${resp.code}），请前往 ${TencentDocsConfig.TOKEN_PORTAL_URL} 重新获取个人 Token")
            }
            if (!resp.isSuccessful) {
                error("腾讯文档 MCP 请求失败（HTTP ${resp.code}）：${raw.take(220)}")
            }
            if (raw.isBlank()) return nextSid to JSONObject()
            val json = parseRpcResponseBody(raw)
            json.optJSONObject("error")?.let { errObj ->
                val code = errObj.optInt("code", -1)
                val msg = errObj.optString("message").trim()
                if (code == 400006 || msg.contains("400006")) {
                    error("腾讯文档 MCP Token 鉴权失败（400006），请前往 ${TencentDocsConfig.TOKEN_PORTAL_URL} 重新获取 Token")
                }
                if (code == 400007 || msg.contains("400007")) {
                    error("腾讯文档 VIP 权限不足（400007）：${msg.ifBlank { "该操作需要腾讯文档 VIP 权限" }}")
                }
                error("腾讯文档 MCP 错误（$code）：${msg.ifBlank { errObj.toString() }}")
            }
            return nextSid to json
        }
    }

    private fun extractToolPayload(rpcResp: JSONObject): JSONObject {
        val result = rpcResp.optJSONObject("result") ?: rpcResp
        if (result.optBoolean("isError", false)) {
            val contentArr = result.optJSONArray("content")
            val errText = buildString {
                if (contentArr != null) {
                    for (i in 0 until contentArr.length()) {
                        val c = contentArr.optJSONObject(i) ?: continue
                        val t = c.optString("text").trim()
                        if (t.isNotBlank()) {
                            if (isNotEmpty()) append('\n')
                            append(t)
                        }
                    }
                }
            }.ifBlank { result.toString().take(240) }
            if (errText.contains("400006")) {
                error("腾讯文档 MCP Token 鉴权失败（400006），请前往 ${TencentDocsConfig.TOKEN_PORTAL_URL} 重新获取 Token")
            }
            if (errText.contains("400007")) {
                error("腾讯文档 VIP 权限不足（400007）：$errText")
            }
            error(errText)
        }
        result.optJSONObject("structuredContent")?.let { return it }
        val contentArr = result.optJSONArray("content")
        if (contentArr != null) {
            val textParts = ArrayList<String>()
            for (i in 0 until contentArr.length()) {
                val part = contentArr.optJSONObject(i) ?: continue
                val text = part.optString("text").trim()
                if (text.isNotEmpty()) textParts += text
            }
            val joined = textParts.joinToString("\n").trim()
            if (joined.startsWith("{")) {
                runCatching {
                    val obj = JSONObject(joined)
                    val code = obj.optInt("code", 0)
                    if (code == 400006) {
                        error("腾讯文档 MCP Token 鉴权失败（400006），请前往 ${TencentDocsConfig.TOKEN_PORTAL_URL} 重新获取 Token")
                    }
                    if (code == 400007) {
                        error("腾讯文档 VIP 权限不足（400007）")
                    }
                    return obj
                }
            }
            if (joined.startsWith("[")) {
                runCatching { return JSONObject().put("items", JSONArray(joined)) }
            }
            if (joined.isNotEmpty()) {
                return JSONObject().put("rawText", joined)
            }
        }
        return result
    }

    private suspend fun <T> withMcpSession(
        endpoint: String,
        rawToken: String,
        block: suspend (McpSession) -> T,
    ): T {
        val cleanUrl = endpoint.trim().ifBlank { TencentDocsConfig.DEFAULT_MCP_ENDPOINT }
        val cleanTok = cleanSecret(rawToken)
        require(cleanTok.isNotBlank()) { "请先填写腾讯文档 MCP Token（可点击页面链接一键获取）" }

        // 官方文档要求 Header 为 Authorization: <Token>；若首次鉴权失败自动尝试切换 Bearer 前缀兜底
        val initPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcIdGen.getAndIncrement())
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "WantNote")
                    put("version", "0.42.0")
                })
            })
        }

        var activeAuth = cleanTok
        var sid: String?
        val firstInit = runCatching { postRpc(cleanUrl, activeAuth, null, initPayload) }
        if (firstInit.isSuccess) {
            sid = firstInit.getOrThrow().first
        } else {
            val altAuth = if (cleanTok.startsWith("Bearer ", ignoreCase = true)) {
                cleanTok.substring(7).trim()
            } else {
                "Bearer $cleanTok"
            }
            val secondInit = runCatching { postRpc(cleanUrl, altAuth, null, initPayload) }
            if (secondInit.isSuccess) {
                activeAuth = altAuth
                sid = secondInit.getOrThrow().first
            } else {
                throw firstInit.exceptionOrNull()!!
            }
        }

        runCatching {
            val notif = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
                put("params", JSONObject())
            }
            postRpc(cleanUrl, activeAuth, sid, notif)
        }

        val listPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcIdGen.getAndIncrement())
            put("method", "tools/list")
            put("params", JSONObject())
        }
        val (sid2, listResp) = postRpc(cleanUrl, activeAuth, sid, listPayload)
        sid = sid2

        val toolsMap = LinkedHashMap<String, TencentMcpTool>()
        val toolsArr = listResp.optJSONObject("result")?.optJSONArray("tools")
            ?: listResp.optJSONArray("tools")
        if (toolsArr != null) {
            for (i in 0 until toolsArr.length()) {
                val t = toolsArr.optJSONObject(i) ?: continue
                val name = t.optString("name").trim()
                if (name.isBlank()) continue
                val props = t.optJSONObject("inputSchema")?.optJSONObject("properties")
                val pKeys = LinkedHashSet<String>()
                val intKeys = LinkedHashSet<String>()
                if (props != null) {
                    val it = props.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        pKeys += k
                        val pType = props.optJSONObject(k)?.optString("type").orEmpty().lowercase()
                        if (pType == "integer" || pType == "number") intKeys += k
                    }
                }
                toolsMap[name] = TencentMcpTool(
                    name = name,
                    description = t.optString("description").trim(),
                    paramKeys = pKeys,
                    intParamKeys = intKeys,
                )
            }
        }

        val caller: (String, JSONObject) -> JSONObject = { toolName, args ->
            val callPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", rpcIdGen.getAndIncrement())
                put("method", "tools/call")
                put("params", JSONObject().apply {
                    put("name", toolName)
                    put("arguments", args)
                })
            }
            val (_, resp) = postRpc(cleanUrl, activeAuth, sid, callPayload)
            extractToolPayload(resp)
        }
        return block(McpSession(toolsMap, caller))
    }

    internal fun pickTool(
        tools: Map<String, TencentMcpTool>,
        exactPriority: List<String>,
        fuzzyPredicate: (TencentMcpTool) -> Boolean = { false },
    ): TencentMcpTool? {
        for (name in exactPriority) {
            tools[name]?.let { return it }
            tools.values.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
        }
        for (name in exactPriority) {
            tools.values.firstOrNull {
                it.name.endsWith(".$name", ignoreCase = true) || it.name.endsWith("_$name", ignoreCase = true)
            }?.let { return it }
        }
        return tools.values.firstOrNull(fuzzyPredicate)
    }

    /**
     * 0.42.4：规范化推送到腾讯文档的 Markdown 图片格式，确保图集与行内图片均为独立段落的标准
     * `![alt](https://...)`，同时清理尖括号与未编码空格。
     */
    internal fun normalizeMarkdownImagesForTencentDocs(markdown: String): String {
        val expanded = SyncImageResolver.expandGalleryBlocksToMarkdown(markdown)
        val htmlImgRegex = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
        val withMdImgs = htmlImgRegex.replace(expanded) { m ->
            val src = m.groupValues[1].trim().replace(" ", "%20")
            "\n\n![图片]($src)\n\n"
        }
        val mdImgRegex = Regex("""!\[([^\]\n]*)]\(\s*(?:<([^>\n]+)>|([^)\s>]+))(?:\s+"[^"]*")?\s*\)""")
        return mdImgRegex.replace(withMdImgs) { m ->
            val alt = m.groupValues[1].trim().ifBlank { "图片" }
            val rawUrl = m.groupValues[2].ifBlank { m.groupValues[3] }.trim()
            val cleanUrl = rawUrl.replace(" ", "%20")
            "\n\n![$alt]($cleanUrl)\n\n"
        }.replace(Regex("\n{3,}"), "\n\n").trim()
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

    private fun parseTimestampMs(raw: Any?): Long {
        if (raw == null || raw == JSONObject.NULL) return 0L
        if (raw is Number) {
            val v = raw.toLong()
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        val s = raw.toString().trim()
        s.toLongOrNull()?.let { v ->
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        return runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrDefault(0L)
    }

    private fun parseNodesFromRawText(
        rawText: String,
        fallbackFolderId: String = "",
        treatUnknownAsFolder: Boolean = false,
    ): Pair<List<TencentDocsFolderItem>, List<TencentDocsFileItem>> {
        if (rawText.isBlank()) return emptyList<TencentDocsFolderItem>() to emptyList()
        val folders = LinkedHashMap<String, TencentDocsFolderItem>()
        val files = LinkedHashMap<String, TencentDocsFileItem>()
        // 1. 若 rawText 内包裹了 JSON 对象或数组，优先按 JSON 解析（同时提取目录与在线文档）
        val trimmed = rawText.trim()
        val braceIdx = trimmed.indexOf('{')
        val bracketIdx = trimmed.indexOf('[')
        val jsonCandidate = when {
            braceIdx >= 0 && (bracketIdx < 0 || braceIdx < bracketIdx) -> {
                val end = trimmed.lastIndexOf('}')
                if (end > braceIdx) trimmed.substring(braceIdx, end + 1) else null
            }
            bracketIdx >= 0 -> {
                val end = trimmed.lastIndexOf(']')
                if (end > bracketIdx) trimmed.substring(bracketIdx, end + 1) else null
            }
            else -> null
        }
        if (!jsonCandidate.isNullOrBlank()) {
            val wrapped = when {
                jsonCandidate.startsWith("{") -> runCatching { JSONObject(jsonCandidate) }.getOrNull()
                jsonCandidate.startsWith("[") -> runCatching { JSONObject().put("items", JSONArray(jsonCandidate)) }.getOrNull()
                else -> null
            }
            if (wrapped != null && wrapped.optString("rawText").isBlank()) {
                val (f, d) = parseNodesFromPayload(wrapped, fallbackFolderId, treatUnknownAsFolder)
                f.forEach { folders[it.id] = it }
                d.forEach { files[it.id] = it }
                if (folders.isNotEmpty() || files.isNotEmpty()) {
                    return folders.values.toList() to files.values.toList()
                }
            }
        }
        // 2. 兜底解析 Markdown / 纯文本列表行（兼容目录与腾讯文档链接 / file_id）
        val idRegex = Regex("""(?:file_id|fileId|doc_id|folder_id|node_id|space_id|dir_id|id)\s*[:=：]\s*["'`]?([A-Za-z0-9_\-./]+)["'`]?""", RegexOption.IGNORE_CASE)
        val nameRegex = Regex("""(?:file_name|folder_name|space_name|title|name|标题|名称)\s*[:=：]\s*["'`]?([^,;\n"'`]+)["'`]?""", RegexOption.IGNORE_CASE)
        val docUrlRegex = Regex("""https?://docs\.qq\.com/(doc|aio|smartcanvas|word)/([A-Za-z0-9_\-]+)""", RegexOption.IGNORE_CASE)
        val excludedUrlRegex = Regex("""https?://docs\.qq\.com/(sheet|slide|form|mind|flowchart|pdf|board)/""", RegexOption.IGNORE_CASE)
        val mdLinkRegex = Regex("""\[([^\]\n]+)]\(\s*(https?://docs\.qq\.com/[^)\s]+)\s*\)""")

        for (line in trimmed.lines()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            if (excludedUrlRegex.containsMatchIn(l)) continue

            val mdLink = mdLinkRegex.find(l)
            val docUrl = docUrlRegex.find(l)
            if (docUrl != null) {
                val docId = docUrl.groupValues[2].trim()
                val title = mdLink?.groupValues?.get(1)?.trim()
                    ?.ifBlank { nameRegex.find(l)?.groupValues?.get(1)?.trim().orEmpty() }
                    ?: nameRegex.find(l)?.groupValues?.get(1)?.trim()
                    ?: l.removePrefix("-").removePrefix("*").substringBefore("http").trim(' ', ':', '：', '-', '(', '（')
                if (docId.isNotBlank()) {
                    files[docId] = TencentDocsFileItem(
                        id = docId,
                        title = title.ifBlank { "腾讯在线文档" },
                        type = docUrl.groupValues[1].lowercase(),
                        folderId = fallbackFolderId,
                        url = docUrl.value,
                    )
                }
                continue
            }

            val id = idRegex.find(l)?.groupValues?.get(1)?.trim().orEmpty()
            if (id.isBlank()) continue
            val isFolderLine = l.contains("folder", ignoreCase = true) ||
                l.contains("dir", ignoreCase = true) ||
                l.contains("文件夹") || l.contains("目录") || l.contains("空间")
            val isExcludedLine = l.contains("sheet", ignoreCase = true) ||
                l.contains("slide", ignoreCase = true) ||
                l.contains("ppt", ignoreCase = true) ||
                l.contains("form", ignoreCase = true) ||
                l.contains("mind", ignoreCase = true) ||
                l.contains("pdf", ignoreCase = true) ||
                l.contains("表格") || l.contains("幻灯片") || l.contains("收集表") || l.contains("思维导图")
            val name = nameRegex.find(l)?.groupValues?.get(1)?.trim()
                ?: l.removePrefix("-").removePrefix("*").trim()
                    .replace(Regex("""\[(?:文件夹|目录|文档|在线文档|智能文档|folder|dir|doc|smartcanvas)]""", RegexOption.IGNORE_CASE), "")
                    .substringBefore('(').substringBefore('（').trim()
            if (isFolderLine) {
                if (name.isNotBlank()) folders[id] = TencentDocsFolderItem(id = id, name = name)
            } else if (!isExcludedLine && (l.contains("file_id", ignoreCase = true) || l.contains("doc_id", ignoreCase = true) ||
                    l.contains("smartcanvas", ignoreCase = true) || l.contains("文档") || !treatUnknownAsFolder)
            ) {
                files[id] = TencentDocsFileItem(
                    id = id,
                    title = name.ifBlank { "腾讯在线文档" },
                    type = "smartcanvas",
                    folderId = fallbackFolderId,
                )
            }
        }
        return folders.values.toList() to files.values.toList()
    }

    internal fun parseNodesFromPayload(
        payload: JSONObject,
        fallbackFolderId: String = "",
        treatUnknownAsFolder: Boolean = false,
    ): Pair<List<TencentDocsFolderItem>, List<TencentDocsFileItem>> {
        val folders = ArrayList<TencentDocsFolderItem>()
        val files = ArrayList<TencentDocsFileItem>()
        val arr = extractArrayFromPayload(
            payload,
            "nodes", "folders", "spaces", "dirs", "directories", "folder_list", "space_list",
            "node_list", "list", "files", "items", "records", "results", "docs", "children",
        )
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("node_id")
                    .ifBlank { o.optString("folder_id") }
                    .ifBlank { o.optString("folderId") }
                    .ifBlank { o.optString("space_id") }
                    .ifBlank { o.optString("spaceId") }
                    .ifBlank { o.optString("dir_id") }
                    .ifBlank { o.optString("file_id") }
                    .ifBlank { o.optString("fileID") }
                    .ifBlank { o.optString("doc_id") }
                    .ifBlank { o.optString("id") }
                    .trim()
                if (id.isBlank()) continue
                val title = o.optString("folder_name")
                    .ifBlank { o.optString("folderName") }
                    .ifBlank { o.optString("space_name") }
                    .ifBlank { o.optString("spaceName") }
                    .ifBlank { o.optString("title") }
                    .ifBlank { o.optString("name") }
                    .ifBlank { o.optString("node_name") }
                    .ifBlank { o.optString("file_name") }
                    .ifBlank { o.optString("dir_name") }
                    .trim()
                val rawType = o.optString("doc_type")
                    .ifBlank { o.optString("pad_type") }
                    .ifBlank { o.optString("node_type") }
                    .ifBlank { o.optString("file_type") }
                    .ifBlank { o.optString("type") }
                    .trim()
                    .lowercase()
                val itemUrl = o.optString("url")
                    .ifBlank { o.optString("web_url") }
                    .ifBlank { o.optString("doc_url") }
                    .ifBlank { o.optString("link_url") }
                    .trim()
                val urlLooksOnlineDoc = Regex("""docs\.qq\.com/(doc|aio|smartcanvas|word)/""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(itemUrl)
                val urlLooksExcluded = Regex("""docs\.qq\.com/(sheet|slide|form|mind|flowchart|pdf|board)/""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(itemUrl)
                val hasFolderKeysOnly = (o.has("folder_id") || o.has("folder_name") || o.has("space_id") || o.has("space_name")) &&
                    !o.has("file_id") && !o.has("doc_id") && !urlLooksOnlineDoc
                val isFolder = rawType in setOf("folder", "wiki_folder", "dir", "directory", "space", "team_space", "knowledge_space") ||
                    rawType.contains("folder") ||
                    rawType.contains("dir") ||
                    o.optBoolean("is_folder", false) ||
                    o.optBoolean("is_dir", false) ||
                    o.optBoolean("isFolder", false) ||
                    o.optBoolean("isDir", false) ||
                    (rawType.isBlank() && (hasFolderKeysOnly || treatUnknownAsFolder))
                val numericOnlineDoc = rawType in setOf("0", "6", "10")
                if (isFolder) {
                    if (title.isNotBlank()) folders += TencentDocsFolderItem(id = id, name = title)
                } else if (!urlLooksExcluded && (urlLooksOnlineDoc || numericOnlineDoc || isOnlineDocumentType(rawType, title))) {
                    files += TencentDocsFileItem(
                        id = id,
                        title = title.ifBlank { "腾讯在线文档" },
                        type = rawType.ifBlank { "smartcanvas" },
                        folderId = o.optString("parent_id").ifBlank { o.optString("folder_id") }.trim().ifBlank { fallbackFolderId },
                        url = itemUrl,
                        updatedAtMs = parseTimestampMs(
                            o.opt("update_time") ?: o.opt("updated_at") ?: o.opt("modify_time") ?: o.opt("create_time"),
                        ),
                    )
                }
            }
        }
        if (folders.isEmpty() && files.isEmpty()) {
            val rawText = payload.optString("rawText").trim()
            if (rawText.isNotBlank()) {
                val (rf, rd) = parseNodesFromRawText(rawText, fallbackFolderId, treatUnknownAsFolder)
                folders += rf
                files += rd
            }
        }
        return folders.distinctBy { it.id } to files.distinctBy { it.id }
    }

    private fun buildNodePageArgs(
        tool: TencentMcpTool,
        pageIndexZeroBased: Int,
        folderId: String = "",
    ): JSONObject {
        val args = JSONObject()
        if (folderId.isNotBlank()) {
            when {
                "parent_id" in tool.paramKeys -> args.put("parent_id", folderId)
                "folder_id" in tool.paramKeys -> args.put("folder_id", folderId)
                "folder" in tool.paramKeys -> args.put("folder", folderId)
                "space_id" in tool.paramKeys -> args.put("space_id", folderId)
                "node_id" in tool.paramKeys -> args.put("node_id", folderId)
            }
        }
        // 官方腾讯文档 MCP query_space_node 使用 0 起始的 num 参数；manage.folder_list/recent 可能使用 start/page/page_num
        if ("num" in tool.paramKeys) {
            args.put("num", pageIndexZeroBased)
        } else if ("start" in tool.paramKeys) {
            args.put("start", pageIndexZeroBased * 20)
        } else if ("page" in tool.paramKeys) {
            args.put("page", pageIndexZeroBased + 1)
        } else if ("page_num" in tool.paramKeys) {
            args.put("page_num", pageIndexZeroBased + 1)
        }
        if ("page_size" in tool.paramKeys) args.put("page_size", 20)
        if ("limit" in tool.paramKeys) args.put("limit", 20)
        if ("size" in tool.paramKeys) args.put("size", 20)
        return args
    }

    // ==================== 业务接口 ====================

    suspend fun verifyAndFetchFolders(
        context: Context,
        rawEndpoint: String,
        rawTokenInput: String,
    ): Result<List<TencentDocsFolderItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val (endpoint, token) = parseEndpointAndToken(rawEndpoint, rawTokenInput)
            require(token.isNotBlank()) { "请填写腾讯文档 MCP Token（可点击页面链接获取）" }

            val folders = withMcpSession(endpoint, token) { session ->
                val collected = LinkedHashMap<String, TencentDocsFolderItem>()

                // 0.42.0：尝试全部可用的目录/空间查询工具（兼容官方 query_space_node 的 num=0 与新版 manage.folder_list）
                val preferredNames = listOf(
                    "manage.folder_list",
                    "query_space_node",
                    "query_space_list",
                    "list_folders",
                    "list_spaces",
                    "list_nodes",
                    "get_folder_list",
                    "get_space_list",
                )
                val candidateTools = LinkedHashMap<String, TencentMcpTool>()
                for (name in preferredNames) {
                    session.tools[name]?.let { candidateTools[it.name] = it }
                    session.tools.values.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { candidateTools[it.name] = it }
                }
                session.tools.values.forEach { t ->
                    val n = t.name.lowercase()
                    val isMutating = n.contains("create") || n.contains("delete") || n.contains("remove") ||
                        n.contains("rename") || n.contains("move") || n.contains("update")
                    if (!isMutating && (n.contains("folder") || n.contains("space_node") || n.contains("space_list"))) {
                        candidateTools[t.name] = t
                    }
                }

                for (tool in candidateTools.values) {
                    val isFolderDedicatedTool = tool.name.lowercase().let { it.contains("folder_list") || it.contains("list_folders") || it.contains("space_list") || it.contains("list_spaces") }
                    var pageIdx = 0
                    while (pageIdx < 10) {
                        val args = buildNodePageArgs(tool, pageIdx)
                        var payload = runCatching { session.call(tool.name, args) }
                            .recoverCatching { if (pageIdx == 0 && args.length() > 0) session.call(tool.name, JSONObject()) else throw it }
                            .getOrNull()
                        if (payload != null && pageIdx == 0) {
                            val (checkF, checkD) = parseNodesFromPayload(payload, treatUnknownAsFolder = isFolderDedicatedTool)
                            if (checkF.isEmpty() && checkD.isEmpty() && ("parent_id" in tool.paramKeys || "folder_id" in tool.paramKeys)) {
                                val fallbackKey = if ("parent_id" in tool.paramKeys) "parent_id" else "folder_id"
                                for (rootHint in listOf("", "0")) {
                                    val altArgs = buildNodePageArgs(tool, 0).put(fallbackKey, rootHint)
                                    val altPayload = runCatching { session.call(tool.name, altArgs) }.getOrNull() ?: continue
                                    val (af, ad) = parseNodesFromPayload(altPayload, treatUnknownAsFolder = isFolderDedicatedTool)
                                    if (af.isNotEmpty() || ad.isNotEmpty()) {
                                        payload = altPayload
                                        break
                                    }
                                }
                            }
                        }
                        if (payload == null) break
                        val (pageFolders, _) = parseNodesFromPayload(payload, treatUnknownAsFolder = isFolderDedicatedTool)
                        val before = collected.size
                        pageFolders.forEach { collected[it.id] = it }
                        val hasNext = payload.optBoolean("has_next", false) ||
                            payload.optBoolean("hasMore", false) ||
                            payload.optJSONObject("data")?.optBoolean("has_next", false) == true ||
                            payload.optJSONObject("data")?.optBoolean("has_more", false) == true
                        if (!hasNext || collected.size == before) break
                        pageIdx += 1
                    }
                }
                collected.values.toList()
            }

            val prev = TencentDocsConfigStore.load(context)
            TencentDocsConfigStore.save(
                context,
                prev.copy(
                    endpoint = endpoint,
                    apiToken = token,
                    cachedFolders = folders,
                ),
            )
            folders
        }
    }

    private fun listRemoteOnlineDocs(
        session: McpSession,
        spaceKey: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<TencentDocsFileItem> {
        val norm = normalizeSpaceKey(spaceKey)
        val collected = LinkedHashMap<String, TencentDocsFileItem>()

        // 0.42.4：个人“我的文档”走 manage.folder_list / manage.file_list，知识空间走 query_space_node；依次扫描不漏扫
        val treeTools = LinkedHashMap<String, TencentMcpTool>()
        for (name in listOf("manage.folder_list", "manage.file_list", "query_space_node", "list_files", "list_nodes")) {
            pickTool(session.tools, listOf(name))?.let { treeTools[it.name] = it }
        }
        if (treeTools.isEmpty()) {
            session.tools.values.filter { t ->
                val n = t.name.lowercase()
                (n.contains("folder_list") || n.contains("file_list") || n.contains("space_node")) &&
                    !n.contains("create") && !n.contains("delete")
            }.forEach { treeTools[it.name] = it }
        }

        // 1. 通过目录树工具扫描（个人云盘 + 知识空间）
        for (nodeTool in treeTools.values) {
            val queue = ArrayDeque<String>()
            val visitedFolders = HashSet<String>()
            if (norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL) {
                queue.add("")
            } else {
                queue.add(norm)
            }
            var rounds = 0
            while (queue.isNotEmpty() && rounds < 25) {
                val curFolder = queue.removeFirst()
                if (!visitedFolders.add(curFolder)) continue
                rounds += 1
                var pageIdx = 0
                while (pageIdx < 15) {
                    val args = buildNodePageArgs(nodeTool, pageIdx, folderId = curFolder)
                    var payload = runCatching { session.call(nodeTool.name, args) }
                        .recoverCatching { if (pageIdx == 0 && args.length() > 0 && curFolder.isBlank()) session.call(nodeTool.name, JSONObject()) else throw it }
                        .getOrNull()
                    if (payload != null && pageIdx == 0 && curFolder.isBlank()) {
                        val (checkF, checkD) = parseNodesFromPayload(payload, fallbackFolderId = curFolder)
                        val fallbackKey = listOf("parent_id", "folder_id", "folder").firstOrNull { it in nodeTool.paramKeys }
                        if (checkF.isEmpty() && checkD.isEmpty() && fallbackKey != null) {
                            for (rootHint in listOf("", "0", "/")) {
                                val altArgs = buildNodePageArgs(nodeTool, 0).put(fallbackKey, rootHint)
                                val altPayload = runCatching { session.call(nodeTool.name, altArgs) }.getOrNull() ?: continue
                                val (af, ad) = parseNodesFromPayload(altPayload, fallbackFolderId = curFolder)
                                if (af.isNotEmpty() || ad.isNotEmpty()) {
                                    payload = altPayload
                                    break
                                }
                            }
                        }
                    }
                    if (payload == null) break
                    val (subFolders, pageFiles) = parseNodesFromPayload(payload, fallbackFolderId = curFolder)
                    val before = collected.size
                    pageFiles.forEach { collected[it.id] = it }
                    if (norm == ALL_DOCS_SENTINEL) {
                        subFolders.forEach { sf ->
                            if (sf.id !in visitedFolders) queue.add(sf.id)
                        }
                    }
                    onProgress(
                        (0.08f + 0.12f * (rounds.toFloat() / 10f).coerceAtMost(1f)).coerceAtMost(0.20f),
                        "正在扫描腾讯文档在线文档（已发现 ${collected.size} 篇）…",
                    )
                    val hasNext = payload.optBoolean("has_next", false) ||
                        payload.optBoolean("hasMore", false) ||
                        payload.optJSONObject("data")?.optBoolean("has_next", false) == true ||
                        payload.optJSONObject("data")?.optBoolean("has_more", false) == true
                    if (!hasNext || (collected.size == before && subFolders.isEmpty())) break
                    pageIdx += 1
                }
            }
            if (collected.isNotEmpty() && norm != ALL_DOCS_SENTINEL) break
        }

        // 2. 若全部文档扫描或前面仍为空，补充/回退 manage.recent_online_file（个人最近在线文档，分页扫描）
        if (collected.isEmpty() || norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL) {
            val recentTool = pickTool(
                session.tools,
                listOf("manage.recent_online_file", "recent_online_file", "list_recent_files"),
            ) { t ->
                val n = t.name.lowercase()
                n.contains("recent") && (n.contains("file") || n.contains("doc"))
            }
            if (recentTool != null) {
                for (pageIdx in 0 until 5) {
                    val args = buildNodePageArgs(recentTool, pageIdx)
                    val payload = runCatching { session.call(recentTool.name, args) }
                        .recoverCatching { if (pageIdx == 0) session.call(recentTool.name, JSONObject()) else throw it }
                        .getOrNull() ?: break
                    val (_, recentFiles) = parseNodesFromPayload(payload)
                    val before = collected.size
                    recentFiles.forEach { f ->
                        if (norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL || f.folderId.isBlank() || f.folderId == norm) {
                            collected[f.id] = f
                        }
                    }
                    val hasNext = payload.optBoolean("has_next", false) ||
                        payload.optBoolean("hasMore", false) ||
                        payload.optJSONObject("data")?.optBoolean("has_next", false) == true ||
                        payload.optJSONObject("data")?.optBoolean("has_more", false) == true
                    if (!hasNext || collected.size == before) break
                }
            }
        }

        // 3. 若仍为空，回退 manage.search_file & search_space_file 搜索在线文档
        if (collected.isEmpty()) {
            val searchTools = LinkedHashMap<String, TencentMcpTool>()
            for (name in listOf("manage.search_file", "search_space_file", "search_files", "search_doc")) {
                pickTool(session.tools, listOf(name))?.let { searchTools[it.name] = it }
            }
            for (searchTool in searchTools.values) {
                val searchKey = when {
                    "keyword" in searchTool.paramKeys -> "keyword"
                    "pattern" in searchTool.paramKeys -> "pattern"
                    "query" in searchTool.paramKeys -> "query"
                    "q" in searchTool.paramKeys -> "q"
                    else -> "keyword"
                }
                val probePatterns = listOf("", " ", "的", "a", "1")
                for (pat in probePatterns) {
                    var page = 1
                    while (page <= 5) {
                        val args = JSONObject().put(searchKey, pat)
                        if ("search_type" in searchTool.paramKeys) args.put("search_type", "title")
                        if ("num" in searchTool.paramKeys) args.put("num", page - 1)
                        else if ("page" in searchTool.paramKeys) args.put("page", page)
                        if ("page_size" in searchTool.paramKeys) args.put("page_size", 40)
                        if ("limit" in searchTool.paramKeys) args.put("limit", 40)
                        val payload = runCatching { session.call(searchTool.name, args) }
                            .recoverCatching { if (page == 1 && pat.isEmpty()) session.call(searchTool.name, JSONObject()) else throw it }
                            .getOrNull() ?: break
                        val (_, pageFiles) = parseNodesFromPayload(payload)
                        val before = collected.size
                        pageFiles.forEach { f ->
                            if (norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL || f.folderId.isBlank() || f.folderId == norm) {
                                collected[f.id] = f
                            }
                        }
                        val hasNext = payload.optBoolean("has_next", false) ||
                            payload.optBoolean("hasMore", false) ||
                            payload.optJSONObject("data")?.optBoolean("has_next", false) == true
                        if (!hasNext || collected.size == before) break
                        page += 1
                    }
                    if (collected.isNotEmpty()) break
                }
                if (collected.isNotEmpty()) break
            }
        }
        return collected.values.toList()
    }

    private fun extractFirstStringRecursive(obj: Any?, vararg keys: String): String {
        if (obj == null) return ""
        when (obj) {
            is JSONObject -> {
                for (k in keys) {
                    val v = if (obj.isNull(k)) "" else obj.optString(k).trim()
                    if (v.isNotBlank()) return v
                }
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val child = obj.opt(k)
                    if (child is JSONObject || child is JSONArray) {
                        val found = extractFirstStringRecursive(child, *keys)
                        if (found.isNotBlank()) return found
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    val found = extractFirstStringRecursive(obj.opt(i), *keys)
                    if (found.isNotBlank()) return found
                }
            }
        }
        return ""
    }

    private fun extractFirstUrlFromPayload(payload: JSONObject): String {
        val direct = extractFirstStringRecursive(
            payload,
            "download_url", "downloadUrl", "export_url", "exportUrl",
            "upload_url", "uploadUrl", "put_url", "putUrl", "presigned_url", "presignedUrl",
            "file_url", "fileUrl", "cos_url", "cosUrl", "image_url", "imageUrl", "img_url", "url",
        )
        if (direct.startsWith("http://", ignoreCase = true) || direct.startsWith("https://", ignoreCase = true)) {
            return direct
        }
        val rawText = payload.optString("rawText")
        if (rawText.isNotBlank()) {
            val m = Regex("""https?://[^\s"'<>]+""").find(rawText)
            if (m != null) return m.value.trimEnd(',', '.', ';', ')', ']')
        }
        return ""
    }

    private fun resolveImageBytesForPush(context: Context, src: String): Pair<ByteArray, String>? {
        val clean = src.trim()
        if (clean.isBlank()) return null
        if (SyncImageResolver.isRemoteUrl(clean)) {
            return runCatching {
                val req = Request.Builder()
                    .url(clean)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val bytes = resp.body?.bytes() ?: return@runCatching null
                    if (bytes.isEmpty() || bytes.size > 15 * 1024 * 1024) return@runCatching null
                    val ext = SyncImageResolver.guessImageExtension(resp.header("Content-Type"), clean, bytes) ?: "jpg"
                    bytes to ext
                }
            }.getOrNull()
        }
        val media = com.davidzhu.wantnote.data.MediaStorage(context)
        val localPath = clean.removePrefix("file://").substringBefore('?').substringBefore('#')
        val file = java.io.File(localPath).takeIf { it.exists() && it.isFile }
            ?: media.safeFileFor(localPath)?.takeIf { it.exists() && it.isFile }
            ?: runCatching { media.fileFor(localPath) }.getOrNull()?.takeIf { it.exists() && it.isFile }
            ?: return null
        val bytes = runCatching { file.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() && it.size <= 15 * 1024 * 1024 }
            ?: return null
        val ext = SyncImageResolver.guessImageExtension(null, file.name, bytes) ?: "jpg"
        return bytes to ext
    }

    /**
     * 0.42.6：通过腾讯文档官方 `manage.export_file` → `manage.export_progress` 导出 `.docx` 并解析内嵌图片，
     * 彻底解决 `get_content` 仅返回纯文字、丢失全部文档内嵌图片的问题。
     */
    private fun tryExportDocxToMarkdown(
        context: Context,
        session: McpSession,
        file: TencentDocsFileItem,
    ): String {
        val exportTool = pickTool(
            session.tools,
            listOf("manage.export_file", "export_file", "doc.export", "smartcanvas.export"),
        ) ?: return ""
        val progressTool = pickTool(
            session.tools,
            listOf("manage.export_progress", "export_progress", "manage.get_export_progress"),
        )
        val args = JSONObject()
        val pKeys = exportTool.paramKeys
        when {
            "file_id" in pKeys -> args.put("file_id", file.id)
            "fileId" in pKeys -> args.put("fileId", file.id)
            "node_id" in pKeys -> args.put("node_id", file.id)
            "doc_id" in pKeys -> args.put("doc_id", file.id)
            "url" in pKeys && file.url.isNotBlank() -> args.put("url", file.url)
            else -> args.put("file_id", file.id)
        }
        when {
            "export_type" in pKeys -> args.put("export_type", "docx")
            "file_type" in pKeys -> args.put("file_type", "docx")
            "format" in pKeys -> args.put("format", "docx")
            "type" in pKeys -> args.put("type", "docx")
            "ext" in pKeys -> args.put("ext", "docx")
        }

        val exportResp = runCatching { session.call(exportTool.name, args) }.getOrNull() ?: return ""
        var downloadUrl = extractFirstUrlFromPayload(exportResp)
        if (downloadUrl.isBlank() && progressTool != null) {
            val opId = extractFirstStringRecursive(
                exportResp,
                "operation_id", "operationId", "task_id", "taskId", "job_id", "jobId", "export_id", "id",
            )
            if (opId.isNotBlank()) {
                val pArgKeys = progressTool.paramKeys
                repeat(10) { attempt ->
                    if (attempt > 0) Thread.sleep(1500L)
                    val pArgs = JSONObject()
                    when {
                        "operation_id" in pArgKeys -> pArgs.put("operation_id", opId)
                        "operationId" in pArgKeys -> pArgs.put("operationId", opId)
                        "task_id" in pArgKeys -> pArgs.put("task_id", opId)
                        "taskId" in pArgKeys -> pArgs.put("taskId", opId)
                        "job_id" in pArgKeys -> pArgs.put("job_id", opId)
                        "id" in pArgKeys -> pArgs.put("id", opId)
                        else -> pArgs.put("operation_id", opId)
                    }
                    if ("file_id" in pArgKeys) pArgs.put("file_id", file.id)
                    val progResp = runCatching { session.call(progressTool.name, pArgs) }.getOrNull() ?: return@repeat
                    val foundUrl = extractFirstUrlFromPayload(progResp)
                    if (foundUrl.isNotBlank()) {
                        downloadUrl = foundUrl
                        return@repeat
                    }
                    val status = extractFirstStringRecursive(progResp, "status", "state").lowercase()
                    if (status == "failed" || status == "error") return ""
                }
            }
        }
        if (downloadUrl.isBlank()) return ""

        val docxBytes = runCatching {
            val req = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.bytes()?.takeIf { it.isNotEmpty() && it.size <= 30 * 1024 * 1024 }
            }
        }.getOrNull() ?: return ""

        if (!DocxImageMarkdownCodec.isZipBytes(docxBytes)) return ""
        val media = com.davidzhu.wantnote.data.MediaStorage(context)
        return DocxImageMarkdownCodec.parseDocxToMarkdown(docxBytes) { bytes, ext ->
            runCatching { media.saveBytes(bytes, ext) }.getOrNull()
        }
    }

    private fun readRemoteDocMarkdown(context: Context, session: McpSession, file: TencentDocsFileItem): String {
        // 0.42.6：优先尝试 manage.export_file → DOCX 导出，完整保留腾讯文档内嵌图片与表格结构
        val exportedMd = runCatching { tryExportDocxToMarkdown(context, session, file) }.getOrDefault("").trim()
        if (exportedMd.isNotBlank()) return exportedMd

        val candidateNames = listOf(
            "smartcanvas.read", "get_content", "doc.read", "read_document", "get_doc_content", "file.get_content",
        )
        val readTools = LinkedHashMap<String, TencentMcpTool>()
        for (name in candidateNames) {
            pickTool(session.tools, listOf(name))?.let { readTools[it.name] = it }
        }
        if (readTools.isEmpty()) {
            session.tools.values.filter { t ->
                val n = t.name.lowercase()
                n.contains("get_content") || ((n.contains("smartcanvas") || n.contains("doc")) && n.contains("read"))
            }.forEach { readTools[it.name] = it }
        }
        for (readTool in readTools.values) {
            val attempts = ArrayList<JSONObject>()
            val primary = JSONObject()
            when {
                "file_id" in readTool.paramKeys -> primary.put("file_id", file.id)
                "fileId" in readTool.paramKeys -> primary.put("fileId", file.id)
                "node_id" in readTool.paramKeys -> primary.put("node_id", file.id)
                "doc_id" in readTool.paramKeys -> primary.put("doc_id", file.id)
                "url" in readTool.paramKeys && file.url.isNotBlank() -> primary.put("url", file.url)
                else -> primary.put("file_id", file.id)
            }
            attempts += primary
            if ("url" in readTool.paramKeys && file.url.isNotBlank() && !primary.has("url")) {
                attempts += JSONObject().put("url", file.url)
            }
            for (args in attempts) {
                val payload = runCatching { session.call(readTool.name, args) }.getOrNull() ?: continue
                val md = tencentDocJsonToMarkdown(payload).trim()
                if (md.isNotBlank()) return md
            }
        }
        return ""
    }

    /**
     * 0.42.6：含图笔记推送到腾讯文档的官方文件导入通道：
     * 打包内嵌真实图片二进制的 `.docx` → `manage.pre_import` 获取 COS 上传链接 → HTTP PUT 上传 →
     * `manage.async_import` → 轮询 `manage.import_progress`，确保图片原生嵌入腾讯文档而不依赖外链拉取。
     */
    private fun tryImportDocxWithImages(
        context: Context,
        session: McpSession,
        title: String,
        rawMarkdown: String,
        spaceKey: String,
    ): String? {
        val preImportTool = pickTool(session.tools, listOf("manage.pre_import", "pre_import")) ?: return null
        val asyncImportTool = pickTool(session.tools, listOf("manage.async_import", "async_import")) ?: return null
        val progressTool = pickTool(session.tools, listOf("manage.import_progress", "import_progress"))

        val docxBytes = DocxImageMarkdownCodec.buildDocxWithImages(title, rawMarkdown) { src ->
            resolveImageBytesForPush(context, src)
        }
        if (docxBytes.isEmpty()) return null

        val safeName = title.replace(Regex("""[\\/:*?"<>|\r\n]+"""), "_").trim().take(60).ifBlank { "想记笔记" }
        val fileName = "$safeName.docx"

        val preArgs = JSONObject()
        val preKeys = preImportTool.paramKeys
        when {
            "file_name" in preKeys -> preArgs.put("file_name", fileName)
            "filename" in preKeys -> preArgs.put("filename", fileName)
            "name" in preKeys -> preArgs.put("name", fileName)
            else -> preArgs.put("file_name", fileName)
        }
        when {
            "file_size" in preKeys -> preArgs.put("file_size", docxBytes.size)
            "size" in preKeys -> preArgs.put("size", docxBytes.size)
        }
        when {
            "file_type" in preKeys -> preArgs.put("file_type", "docx")
            "type" in preKeys -> preArgs.put("type", "docx")
            "ext" in preKeys -> preArgs.put("ext", "docx")
        }
        val normSpace = normalizeSpaceKey(spaceKey)
        if (normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL) {
            when {
                "parent_id" in preKeys -> preArgs.put("parent_id", normSpace)
                "folder_id" in preKeys -> preArgs.put("folder_id", normSpace)
            }
        }

        val preResp = runCatching { session.call(preImportTool.name, preArgs) }.getOrNull() ?: return null
        val uploadUrl = extractFirstUrlFromPayload(preResp)
        if (uploadUrl.isBlank()) return null

        val putOk = runCatching {
            val putBody = docxBytes.toRequestBody("application/vnd.openxmlformats-officedocument.wordprocessingml.document".toMediaType())
            val putReq = Request.Builder().url(uploadUrl).put(putBody).build()
            httpClient.newCall(putReq).execute().use { it.isSuccessful }
        }.getOrDefault(false)
        if (!putOk) return null

        val importKey = extractFirstStringRecursive(
            preResp,
            "import_key", "cos_key", "file_key", "object_key", "key", "token", "upload_token", "file_id", "task_id",
        )
        val asyncArgs = JSONObject()
        val aKeys = asyncImportTool.paramKeys
        if (importKey.isNotBlank()) {
            when {
                "import_key" in aKeys -> asyncArgs.put("import_key", importKey)
                "cos_key" in aKeys -> asyncArgs.put("cos_key", importKey)
                "file_key" in aKeys -> asyncArgs.put("file_key", importKey)
                "object_key" in aKeys -> asyncArgs.put("object_key", importKey)
                "key" in aKeys -> asyncArgs.put("key", importKey)
                "token" in aKeys -> asyncArgs.put("token", importKey)
                "file_id" in aKeys -> asyncArgs.put("file_id", importKey)
                else -> asyncArgs.put("import_key", importKey)
            }
        }
        when {
            "file_name" in aKeys -> asyncArgs.put("file_name", fileName)
            "filename" in aKeys -> asyncArgs.put("filename", fileName)
            "title" in aKeys -> asyncArgs.put("title", title)
            "name" in aKeys -> asyncArgs.put("name", fileName)
        }
        when {
            "doc_type" in aKeys -> asyncArgs.put("doc_type", "smartcanvas")
            "target_type" in aKeys -> asyncArgs.put("target_type", "smartcanvas")
            "file_type" in aKeys -> asyncArgs.put("file_type", "docx")
        }
        if (normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL) {
            when {
                "parent_id" in aKeys -> asyncArgs.put("parent_id", normSpace)
                "folder_id" in aKeys -> asyncArgs.put("folder_id", normSpace)
                "parentId" in aKeys -> asyncArgs.put("parentId", normSpace)
            }
        }

        val asyncResp = runCatching { session.call(asyncImportTool.name, asyncArgs) }.getOrNull() ?: return null
        val directId = extractFirstStringRecursive(asyncResp, "file_id", "node_id", "doc_id")
        if (directId.isNotBlank() && progressTool == null) return directId

        val opId = extractFirstStringRecursive(asyncResp, "operation_id", "operationId", "task_id", "taskId", "job_id", "id")
        if (progressTool != null && opId.isNotBlank()) {
            val pKeys = progressTool.paramKeys
            repeat(12) { attempt ->
                if (attempt > 0) Thread.sleep(1500L)
                val pArgs = JSONObject()
                when {
                    "operation_id" in pKeys -> pArgs.put("operation_id", opId)
                    "operationId" in pKeys -> pArgs.put("operationId", opId)
                    "task_id" in pKeys -> pArgs.put("task_id", opId)
                    "taskId" in pKeys -> pArgs.put("taskId", opId)
                    "job_id" in pKeys -> pArgs.put("job_id", opId)
                    else -> pArgs.put("operation_id", opId)
                }
                val progResp = runCatching { session.call(progressTool.name, pArgs) }.getOrNull() ?: return@repeat
                val fid = extractFirstStringRecursive(progResp, "file_id", "node_id", "doc_id")
                if (fid.isNotBlank()) return fid
                val status = extractFirstStringRecursive(progResp, "status", "state").lowercase()
                if (status == "failed" || status == "error") return null
            }
        }
        return directId.takeIf { it.isNotBlank() }
    }

    private fun createOrUpdateRemoteOnlineDoc(
        context: Context,
        session: McpSession,
        existingFileId: String?,
        title: String,
        bodyMarkdown: String,
        rawOriginalMarkdown: String = bodyMarkdown,
        spaceKey: String,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        var cleanMd = normalizeMarkdownImagesForTencentDocs(bodyMarkdown).ifBlank { cleanTitle }
        val expandedRaw = SyncImageResolver.expandGalleryBlocksToMarkdown(rawOriginalMarkdown)
        val hasAnyImage = Regex("""!\[[^\]\n]*]\([^)]+\)|<img\b""", RegexOption.IGNORE_CASE).containsMatchIn(expandedRaw)

        // 0.42.6：新建含图笔记优先走官方 .docx 内嵌图片导入通道（pre_import → PUT COS → async_import），
        // 彻底绕开 create_smartcanvas_by_markdown 屏蔽外链图床导致图片不显示的问题。
        if (existingFileId.isNullOrBlank() && hasAnyImage) {
            val importedId = runCatching {
                tryImportDocxWithImages(context, session, cleanTitle, expandedRaw, spaceKey)
            }.getOrNull()
            if (!importedId.isNullOrBlank()) return importedId
        }

        // 0.42.6：若腾讯文档 MCP 提供图片上传工具（upload_image），同时支持 Base64 二进制上传与公网 URL 转存
        val uploadImgTool = pickTool(
            session.tools,
            listOf("upload_image", "smartcanvas.upload_image", "doc.upload_image", "image.upload"),
        )
        if (uploadImgTool != null) {
            val pKeys = uploadImgTool.paramKeys
            val base64Param = listOf("image_base64", "base64", "image_data", "data", "image", "content", "file_data")
                .firstOrNull { it in pKeys }
            val urlParam = listOf("url", "image_url", "img_url", "src").firstOrNull { it in pKeys }
            val imgSources = Regex("""!\[[^\]\n]*]\(\s*<?([^)\s>]+)>?""")
                .findAll(cleanMd).map { it.groupValues[1].trim() }.distinct().toList()
            for (src in imgSources) {
                val upArgs = JSONObject()
                var canCall = false
                if (base64Param != null) {
                    val resolved = resolveImageBytesForPush(context, src)
                    if (resolved != null) {
                        val (bytes, ext) = resolved
                        upArgs.put(base64Param, Base64.encodeToString(bytes, Base64.NO_WRAP))
                        if ("mime_type" in pKeys) upArgs.put("mime_type", if (ext == "png") "image/png" else "image/jpeg")
                        if ("format" in pKeys) upArgs.put("format", ext)
                        if ("file_name" in pKeys) upArgs.put("file_name", "wantnote_${System.currentTimeMillis()}.$ext")
                        if ("filename" in pKeys) upArgs.put("filename", "wantnote_${System.currentTimeMillis()}.$ext")
                        canCall = true
                    }
                }
                if (!canCall && urlParam != null && SyncImageResolver.isRemoteUrl(src)) {
                    upArgs.put(urlParam, src)
                    canCall = true
                }
                if (!canCall) continue
                val upResp = runCatching { session.call(uploadImgTool.name, upArgs) }.getOrNull() ?: continue
                val hosted = extractFirstUrlFromPayload(upResp)
                if (hosted.isNotBlank()) {
                    cleanMd = cleanMd.replace(src, hosted)
                }
            }
        }

        // 若已有远端文档，优先尝试追加/编辑智能文档
        if (!existingFileId.isNullOrBlank()) {
            val editTool = pickTool(
                session.tools,
                listOf(
                    "smartcanvas.append_insert_smartcanvas_by_markdown",
                    "smartcanvas.edit",
                    "update_document",
                ),
            )
            if (editTool != null) {
                val args = JSONObject()
                when {
                    "file_id" in editTool.paramKeys -> args.put("file_id", existingFileId)
                    "fileId" in editTool.paramKeys -> args.put("fileId", existingFileId)
                    "doc_id" in editTool.paramKeys -> args.put("doc_id", existingFileId)
                    else -> args.put("file_id", existingFileId)
                }
                when {
                    "markdown" in editTool.paramKeys -> args.put("markdown", cleanMd)
                    "mdx" in editTool.paramKeys -> args.put("mdx", cleanMd)
                    "content" in editTool.paramKeys -> args.put("content", cleanMd)
                    else -> args.put("markdown", cleanMd)
                }
                val res = runCatching { session.call(editTool.name, args) }
                if (res.isSuccess) return existingFileId
            }
        }

        val normSpace = normalizeSpaceKey(spaceKey)
        val hasTargetFolder = normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL
        // 根目录优先 create_smartcanvas_by_mdx（官方首选，兼容全量 Markdown 且组件支持更好）；指定目录优先支持 parent_id 的 create_smartcanvas_by_markdown
        val preferredCreateNames = if (hasTargetFolder) {
            listOf("create_smartcanvas_by_markdown", "create_word_by_markdown", "create_smartcanvas_by_mdx", "manage.create_file")
        } else {
            listOf("create_smartcanvas_by_mdx", "create_smartcanvas_by_markdown", "create_word_by_markdown", "manage.create_file")
        }
        val createTool = pickTool(session.tools, preferredCreateNames) { t ->
            val n = t.name.lowercase()
            n.contains("create") && (n.contains("smartcanvas") || n.contains("word") || n.contains("doc"))
        } ?: error("腾讯文档 MCP 未发现创建在线文档工具（已发现工具：${session.tools.keys.take(12).joinToString(", ")}）")

        val args = JSONObject()
        val pKeys = createTool.paramKeys
        when {
            "title" in pKeys -> args.put("title", cleanTitle)
            "name" in pKeys -> args.put("name", cleanTitle)
            "file_name" in pKeys -> args.put("file_name", cleanTitle)
            else -> args.put("title", cleanTitle)
        }
        when {
            "mdx" in pKeys -> args.put("mdx", cleanMd)
            "markdown" in pKeys -> args.put("markdown", cleanMd)
            "content" in pKeys -> args.put("content", cleanMd)
            "text" in pKeys -> args.put("text", cleanMd)
            else -> args.put("markdown", cleanMd)
        }
        for (imgFlag in listOf("import_image", "download_image", "enable_image", "upload_image", "with_image")) {
            if (imgFlag in pKeys) args.put(imgFlag, true)
        }
        if (hasTargetFolder) {
            when {
                "parent_id" in pKeys -> args.put("parent_id", normSpace)
                "folder_id" in pKeys -> args.put("folder_id", normSpace)
                "parentId" in pKeys -> args.put("parentId", normSpace)
            }
        }

        val resp = session.call(createTool.name, args)
        val dataObj = resp.optJSONObject("data") ?: resp
        val returnedId = dataObj.optString("file_id")
            .ifBlank { dataObj.optString("node_id") }
            .ifBlank { dataObj.optString("doc_id") }
            .ifBlank { dataObj.optString("id") }
            .ifBlank { resp.optString("file_id") }
            .trim()
        if (returnedId.isNotBlank()) return returnedId
        return existingFileId?.takeIf { it.isNotBlank() } ?: "tdoc_${System.currentTimeMillis()}"
    }

    suspend fun manualPull(
        context: Context,
        repository: NoteRepository,
        folderId: String,
        folderName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$folderName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = normalizeSpaceKey(folderId),
            remoteSpaceName = folderName.ifBlank { "全部在线文档" },
            localBoxName = targetBoxName.ifBlank { "腾讯文档" },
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
            val cfg = TencentDocsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在腾讯文档页面配置并验证 MCP Token" }

            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "腾讯文档" }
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
                // 阶段 A：拉取（腾讯在线文档 → 想记）
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.06f, "正在通过 MCP 扫描腾讯在线文档「${rule.remoteSpaceName.ifBlank { "全部在线文档" }}」…")
                    val remoteDocs = listRemoteOnlineDocs(session, spaceKey, onProgress)
                    remoteDocs.forEach { d ->
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.id, d.title, "")
                    }
                    remoteCandidatesLoaded = true

                    remoteDocs.forEachIndexed { idx, file ->
                        val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteDocs.size.coerceAtLeast(1))
                        onProgress(ratio, "正在导入腾讯在线文档 (${idx + 1}/${remoteDocs.size})：${file.title.take(18)}")

                        val existing = byRemote[file.id]
                        val existingLocalNote = existing?.let { localById[it.localNoteId] }
                        if (existing != null && existingLocalNote != null &&
                            file.updatedAtMs > 0L && file.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                        ) {
                            skipped += 1
                            return@forEachIndexed
                        }

                        val rawBody = readRemoteDocMarkdown(context, session, file).trim()
                        if (file.title.isBlank() && rawBody.isBlank()) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val body = SyncImageResolver.localizeRemoteImages(
                            context = context,
                            markdown = rawBody,
                            httpClient = httpClient,
                            extraHeaders = mapOf("Referer" to "https://docs.qq.com/"),
                            authHostHint = "docs.qq.com",
                            bearerToken = null,
                        )
                        val rHash = contentHash(file.title, body)

                        if (existing != null && existingLocalNote != null) {
                            val localMd = repository.loadContent(existingLocalNote)
                            val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash &&
                                existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || file.updatedAtMs >= existingLocalNote.updatedAt)) {
                                val updated = repository.saveMarkdown(existingLocalNote.id, file.title, body)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = file.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[file.id] = newMap
                                byLocal[existingLocalNote.id] = newMap
                                if (updated != null) localById[existingLocalNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            return@forEachIndexed
                        }

                        val dup = localIndex.findDuplicate(
                            title = file.title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = byLocal.keys,
                        )
                        if (dup != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dup.id,
                                remoteId = file.id,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = file.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = dup.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[file.id] = newMap
                            byLocal[dup.id] = newMap
                            skipped += 1
                            return@forEachIndexed
                        }

                        val created = repository.createBlank()
                        repository.assignNoteToBox(created.id, box.id)
                        val saved = repository.saveMarkdown(created.id, file.title, body) ?: created
                        if (rule.tagFilter.isNotBlank()) {
                            runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                        }
                        val newMap = ExternalNoteMapping(
                            localNoteId = saved.id,
                            remoteId = file.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = file.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[file.id] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        localIndex.register(saved, body)
                        pulledNew += 1
                        delay(60L)
                    }
                }

                // 阶段 B：推送（想记 → 腾讯在线文档）
                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    if (!remoteCandidatesLoaded) {
                        runCatching { listRemoteOnlineDocs(session, spaceKey) }
                            .getOrDefault(emptyList())
                            .forEach { d ->
                                remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.id, d.title, "")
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
                    onProgress(0.64f, "正在将卡片盒「${box.name}」推送至腾讯在线文档（共 ${filteredLocals.size} 条）…")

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
                        val remoteId = createOrUpdateRemoteOnlineDoc(
                            context = context,
                            session = session,
                            existingFileId = existing?.remoteId,
                            title = title,
                            bodyMarkdown = pushMd,
                            rawOriginalMarkdown = md,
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
                        onProgress(ratio, "正在推送至腾讯文档 (${idx + 1}/${filteredLocals.size})")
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

            TencentDocsConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("腾讯文档同步"))
            report
        }
    }

    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
        targetFolderId: String = ROOT_FOLDER_SENTINEL,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = TencentDocsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 腾讯文档」中配置 MCP Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = buildString {
                append(bodyMarkdown.ifBlank { note.body }.trim())
                val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
                if (cleanTags.isNotEmpty()) {
                    append("\n\n").append(cleanTags.joinToString(" ") { "#$it" })
                }
            }
            val (pushMd, _, unresolvedLocal) = SyncImageResolver.prepareMarkdownForRemotePush(context, md)
            withMcpSession(cfg.resolvedEndpoint(), cfg.apiToken) { session ->
                val canNativeImport = pickTool(session.tools, listOf("manage.pre_import", "pre_import")) != null &&
                    pickTool(session.tools, listOf("manage.async_import", "async_import")) != null
                val canUploadImg = pickTool(session.tools, listOf("upload_image", "smartcanvas.upload_image", "doc.upload_image", "image.upload")) != null
                if (unresolvedLocal > 0 && !canNativeImport && !canUploadImg) {
                    error("该笔记包含 $unresolvedLocal 张本地图片，请先在「设置 → 内容管理 → 图床设置」配置并启用图床后再发送。")
                }
                createOrUpdateRemoteOnlineDoc(
                    context = context,
                    session = session,
                    existingFileId = null,
                    title = title,
                    bodyMarkdown = pushMd,
                    rawOriginalMarkdown = md,
                    spaceKey = targetFolderId,
                )
            }
        }
    }
}
