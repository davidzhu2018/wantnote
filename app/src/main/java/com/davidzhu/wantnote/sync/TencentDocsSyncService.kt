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
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.41.7：腾讯文档（仅在线文档 `type=doc`）OpenAPI 双向同步服务。
 *
 * 官方 API 文档：https://docs.qq.com/open/document/app/
 * - API 根地址：`https://docs.qq.com/openapi`
 * - 认证请求头（三元组）：`Access-Token`、`Client-Id`、`Open-Id`
 * - 严格品类过滤：仅同步在线文档（`doc` / `smartdoc` / `document`），自动跳过表格/幻灯片/收集表/思维导图/PDF/文件夹
 * - 拉取：读取文件列表 + `GET /openapi/doc/v3/{fileID}` 结构化文档转 Markdown（含 HTML 兜底转换）
 * - 推送：`POST /openapi/drive/v2/files`（`type=doc`）创建在线文档 + `POST /openapi/doc/v3/{fileID}/batch-update` 写入格式化内容（含 HTML/TXT 导入兜底）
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
    val apiOrigin: String = DEFAULT_API_ORIGIN,
    val clientId: String = "",
    val openId: String = "",
    val accessToken: String = "",
    val cachedFolders: List<TencentDocsFolderItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String = apiOrigin.trim().trimEnd('/').ifBlank { DEFAULT_API_ORIGIN }

    fun isConfigured(): Boolean =
        accessToken.trim().isNotBlank() && clientId.trim().isNotBlank() && openId.trim().isNotBlank()

    companion object {
        const val DEFAULT_API_ORIGIN = "https://docs.qq.com"
        const val DOCS_URL = "https://docs.qq.com/open/document/app/"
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
            .putString(KEY_TOKEN_ENC, encryptSecret(config.accessToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, TencentDocsConfig())
    }

    internal fun toMetaJson(config: TencentDocsConfig): String = JSONObject().apply {
        put("apiOrigin", config.resolvedOrigin())
        put("clientId", config.clientId.trim())
        put("openId", config.openId.trim())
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

    internal fun parseMetaJson(raw: String, accessToken: String): TencentDocsConfig {
        if (raw.isBlank()) return TencentDocsConfig(accessToken = accessToken)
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
            TencentDocsConfig(
                apiOrigin = o.optString("apiOrigin", TencentDocsConfig.DEFAULT_API_ORIGIN)
                    .trim()
                    .ifBlank { TencentDocsConfig.DEFAULT_API_ORIGIN },
                clientId = o.optString("clientId").trim(),
                openId = o.optString("openId").trim(),
                accessToken = accessToken,
                cachedFolders = folders.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { TencentDocsConfig(accessToken = accessToken) }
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
    private val OCTET_MT = "application/octet-stream".toMediaType()

    private val ONLINE_DOC_TYPES = setOf("doc", "smartdoc", "document", "word", "tdoc")
    private val EXCLUDED_TYPES = setOf(
        "sheet", "smartsheet", "slide", "presentation", "form",
        "mind", "mindmap", "flowchart", "pdf", "folder", "dir",
        "whiteboard", "board", "video", "audio", "image", "zip",
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanSecret(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        if (s.startsWith("Bearer ", ignoreCase = true)) s = s.substring(7).trim()
        return s.trim('"', '\'', '`').trim()
    }

    /**
     * 严格过滤：仅允许腾讯文档中的「在线文档」（doc / smartdoc），排除表格、幻灯片、收集表、思维导图、PDF 与文件夹。
     */
    internal fun isOnlineDocumentType(rawType: String?, fileName: String? = null): Boolean {
        val t = rawType?.trim()?.lowercase().orEmpty()
        if (t.isNotEmpty()) {
            if (t in EXCLUDED_TYPES) return false
            if (t in ONLINE_DOC_TYPES) return true
            if (t.contains("sheet") || t.contains("slide") || t.contains("form") || t.contains("mind") || t.contains("pdf")) {
                return false
            }
            return t == "0" || t == "doc"
        }
        val name = fileName?.trim()?.lowercase().orEmpty()
        if (name.endsWith(".xlsx") || name.endsWith(".xls") || name.endsWith(".csv") ||
            name.endsWith(".pptx") || name.endsWith(".ppt") || name.endsWith(".pdf") ||
            name.endsWith(".xmind")
        ) {
            return false
        }
        return name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".md") || name.endsWith(".txt")
    }

    internal fun normalizeSpaceKey(rawSpaceId: String?): String {
        val raw = rawSpaceId?.trim().orEmpty()
        return when {
            raw.isEmpty() ||
                raw.equals(ALL_DOCS_SENTINEL, ignoreCase = true) ||
                raw.equals("ALL", ignoreCase = true) ||
                raw.equals("DEFAULT", ignoreCase = true) ||
                raw.equals("__DEFAULT__", ignoreCase = true) -> ALL_DOCS_SENTINEL
            raw.equals(ROOT_FOLDER_SENTINEL, ignoreCase = true) -> ROOT_FOLDER_SENTINEL
            else -> raw
        }
    }

    fun availableSpaceOptions(cfg: TencentDocsConfig): List<Pair<String, String>> {
        val list = mutableListOf(
            ALL_DOCS_SENTINEL to "全部在线文档",
            ROOT_FOLDER_SENTINEL to "根目录在线文档",
        )
        cfg.cachedFolders.forEach { f -> list += f.id to f.name }
        return list.distinctBy { it.first }
    }

    private fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun md5Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("MD5")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    /**
     * 将腾讯文档 v3 在线文档 JSON（paragraphs / elements / textRun / heading / bullet / image）转换为 Markdown。
     */
    internal fun tencentDocJsonToMarkdown(root: JSONObject): String {
        val data = root.optJSONObject("data") ?: root
        // 若直接返回 html 或 markdown 字段
        val directMd = data.optString("markdown").trim()
        if (directMd.isNotBlank()) return directMd
        val directHtml = data.optString("html").trim()
        if (directHtml.isNotBlank()) return OneNoteSyncService.oneNoteHtmlToMarkdown(directHtml)

        val bodyObj = data.optJSONObject("body") ?: data.optJSONObject("document")?.optJSONObject("body") ?: data
        val paragraphs = bodyObj.optJSONArray("paragraphs")
            ?: bodyObj.optJSONArray("content")
            ?: bodyObj.optJSONArray("blocks")
            ?: JSONArray()

        if (paragraphs.length() == 0) {
            val plain = data.optString("text").ifBlank { data.optString("content") }.trim()
            return plain
        }

        val sb = StringBuilder()
        for (i in 0 until paragraphs.length()) {
            val block = paragraphs.optJSONObject(i) ?: continue
            val para = block.optJSONObject("paragraph") ?: block
            val style = para.optJSONObject("paragraphStyle") ?: para.optJSONObject("style")
            val headingType = style?.optString("namedStyleType")
                ?.ifBlank { style.optString("headingLevel") }
                ?.trim()
                ?.uppercase()
                .orEmpty()
            val headingPrefix = when {
                headingType.contains("HEADING_1") || headingType == "1" || headingType == "H1" -> "# "
                headingType.contains("HEADING_2") || headingType == "2" || headingType == "H2" -> "## "
                headingType.contains("HEADING_3") || headingType == "3" || headingType == "H3" -> "### "
                headingType.contains("HEADING_4") || headingType == "4" || headingType == "H4" -> "#### "
                headingType.contains("HEADING_5") || headingType == "5" || headingType == "H5" -> "##### "
                headingType.contains("HEADING_6") || headingType == "6" || headingType == "H6" -> "###### "
                else -> ""
            }
            val bullet = para.optJSONObject("bullet") ?: style?.optJSONObject("bullet")
            val listPrefix = if (bullet != null) {
                val listType = bullet.optString("type").ifBlank { bullet.optString("listType") }.lowercase()
                when {
                    listType.contains("check") || listType.contains("todo") -> {
                        if (bullet.optBoolean("checked", false)) "- [x] " else "- [ ] "
                    }
                    !listType.contains("unorder") && (listType.contains("order") || listType.contains("number")) -> "1. "
                    else -> "- "
                }
            } else ""

            val lineBuf = StringBuilder()
            val elements = para.optJSONArray("elements") ?: para.optJSONArray("runs") ?: JSONArray()
            if (elements.length() > 0) {
                for (j in 0 until elements.length()) {
                    val el = elements.optJSONObject(j) ?: continue
                    val tr = el.optJSONObject("textRun") ?: el
                    val rawText = tr.optString("content").ifBlank { tr.optString("text") }
                    if (rawText.isNotEmpty()) {
                        val ts = tr.optJSONObject("textStyle") ?: tr.optJSONObject("style")
                        var formatted = rawText.trimEnd('\n')
                        if (formatted.isNotEmpty() && ts != null) {
                            val linkUrl = ts.optJSONObject("link")?.optString("url")?.trim().orEmpty()
                            if (ts.optBoolean("bold", false)) formatted = "**$formatted**"
                            if (ts.optBoolean("italic", false)) formatted = "*$formatted*"
                            if (ts.optBoolean("strikethrough", false)) formatted = "~~$formatted~~"
                            if (linkUrl.startsWith("http://") || linkUrl.startsWith("https://")) {
                                formatted = "[$formatted]($linkUrl)"
                            }
                        }
                        lineBuf.append(formatted)
                    } else {
                        val imgUrl = el.optJSONObject("inlineObjectElement")?.optString("url")
                            ?.ifBlank { el.optJSONObject("image")?.optString("url") }
                            ?.trim()
                            .orEmpty()
                        if (imgUrl.startsWith("http://") || imgUrl.startsWith("https://")) {
                            lineBuf.append("![]($imgUrl)")
                        }
                    }
                }
            } else {
                val fallbackText = para.optString("text").ifBlank { para.optString("content") }.trim()
                lineBuf.append(fallbackText)
            }

            val line = lineBuf.toString().trim()
            if (line.isNotEmpty()) {
                sb.append(headingPrefix).append(listPrefix).append(line).append("\n\n")
            }
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /**
     * 将想记 Markdown 转换为腾讯文档 v3 batch-update 请求列表（保留标题、列表与段落结构）。
     */
    internal fun markdownToTencentDocBatchRequests(markdown: String): JSONArray {
        val requests = JSONArray()
        val lines = markdown.replace("\r\n", "\n").lines()
        val plainOut = StringBuilder()
        for (raw in lines) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                plainOut.append('\n')
                continue
            }
            val cleaned = trimmed
                .replace(Regex("^#{1,6}\\s+"), "")
                .replace(Regex("^[-*+]\\s+\\[[xX]]\\s+"), "[已完成] ")
                .replace(Regex("^[-*+]\\s+\\[\\s]\\s+"), "[待办] ")
                .replace(Regex("^[-*+]\\s+"), "• ")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("~~([^~]+)~~"), "$1")
                .replace(Regex("`([^`]+)`"), "$1")
            plainOut.append(cleaned).append('\n')
        }
        val text = plainOut.toString().trim().ifBlank { " " }
        requests.put(
            JSONObject().apply {
                put(
                    "insertText",
                    JSONObject().apply {
                        put("location", JSONObject().put("index", 0))
                        put("text", text)
                    },
                )
            },
        )
        return requests
    }

    private fun authBuilder(url: String, cfg: TencentDocsConfig): Request.Builder = Request.Builder()
        .url(url)
        .header("Access-Token", cfg.accessToken.trim())
        .header("Client-Id", cfg.clientId.trim())
        .header("Open-Id", cfg.openId.trim())
        .header("Accept", "application/json")

    private fun checkRet(root: JSONObject, httpCode: Int) {
        if (httpCode !in 200..299) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }.trim()
            error(if (msg.isNotBlank()) "腾讯文档错误（HTTP $httpCode）：$msg" else "腾讯文档请求失败（HTTP $httpCode）")
        }
        val ret = root.optInt("ret", 0)
        if (ret != 0) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }.trim()
            error("腾讯文档接口返回错误（ret=$ret）：${msg.ifBlank { "鉴权或参数异常" }}")
        }
    }

    private fun getJson(url: String, cfg: TencentDocsConfig): JSONObject {
        val req = authBuilder(url, cfg).get().build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse {
                error("腾讯文档返回非 JSON 响应（HTTP ${resp.code}）")
            }
            checkRet(root, resp.code)
            return root
        }
    }

    private fun postForm(url: String, cfg: TencentDocsConfig, fields: Map<String, String>): JSONObject {
        val fb = FormBody.Builder()
        fields.forEach { (k, v) -> fb.add(k, v) }
        val req = authBuilder(url, cfg).post(fb.build()).build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse {
                error("腾讯文档返回非 JSON 响应（HTTP ${resp.code}）")
            }
            checkRet(root, resp.code)
            return root
        }
    }

    private fun postJson(url: String, cfg: TencentDocsConfig, payload: JSONObject): JSONObject {
        val req = authBuilder(url, cfg)
            .post(payload.toString().toRequestBody(JSON_MT))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse {
                error("腾讯文档返回非 JSON 响应（HTTP ${resp.code}）")
            }
            checkRet(root, resp.code)
            return root
        }
    }

    private fun parseFolderAndFileItems(root: JSONObject): Pair<List<TencentDocsFolderItem>, List<TencentDocsFileItem>> {
        val dataObj = root.optJSONObject("data")
        val arr = dataObj?.optJSONArray("list")
            ?: dataObj?.optJSONArray("files")
            ?: dataObj?.optJSONArray("items")
            ?: root.optJSONArray("data")
            ?: JSONArray()
        val folders = ArrayList<TencentDocsFolderItem>()
        val files = ArrayList<TencentDocsFileItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("ID")
                .ifBlank { o.optString("id") }
                .ifBlank { o.optString("fileID") }
                .ifBlank { o.optString("folderID") }
                .trim()
            val title = o.optString("title")
                .ifBlank { o.optString("name") }
                .trim()
            val type = o.optString("type")
                .ifBlank { o.optString("fileType") }
                .trim()
            if (id.isBlank()) continue
            if (type.equals("folder", ignoreCase = true) || type.equals("dir", ignoreCase = true)) {
                if (title.isNotBlank()) folders += TencentDocsFolderItem(id = id, name = title)
            } else if (isOnlineDocumentType(type, title)) {
                val tsRaw = o.optLong("lastModifyTime", 0L).takeIf { it > 0L }
                    ?: o.optLong("createTime", 0L)
                val tsMs = if (tsRaw in 1..9_999_999_999L) tsRaw * 1000L else tsRaw
                files += TencentDocsFileItem(
                    id = id,
                    title = title.ifBlank { "腾讯在线文档" },
                    type = type.ifBlank { "doc" },
                    folderId = o.optString("folderID").ifBlank { o.optString("parentID") }.trim(),
                    url = o.optString("url").trim(),
                    updatedAtMs = tsMs,
                )
            }
        }
        return folders.distinctBy { it.id } to files.distinctBy { it.id }
    }

    suspend fun verifyAndFetchFolders(
        context: Context,
        rawClientId: String,
        rawOpenId: String,
        rawAccessToken: String,
        origin: String = TencentDocsConfig.DEFAULT_API_ORIGIN,
    ): Result<List<TencentDocsFolderItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val clientId = cleanSecret(rawClientId)
            val openId = cleanSecret(rawOpenId)
            val token = cleanSecret(rawAccessToken)
            require(clientId.isNotBlank()) { "请填写腾讯文档 Client-Id" }
            require(openId.isNotBlank()) { "请填写腾讯文档 Open-Id（user_id）" }
            require(token.isNotBlank()) { "请填写腾讯文档 Access-Token" }

            val resolvedOrigin = origin.trim().trimEnd('/').ifBlank { TencentDocsConfig.DEFAULT_API_ORIGIN }
            val probeCfg = TencentDocsConfig(
                apiOrigin = resolvedOrigin,
                clientId = clientId,
                openId = openId,
                accessToken = token,
            )

            // 优先读取文件夹/文件列表验证三元组鉴权；若接口权限受限则回退到 resource-use
            val folders = runCatching {
                val root = getJson("$resolvedOrigin/openapi/drive/v2/files?listType=mine&limit=50", probeCfg)
                parseFolderAndFileItems(root).first
            }.recoverCatching {
                val root = getJson("$resolvedOrigin/openapi/drive/v2/folders", probeCfg)
                parseFolderAndFileItems(root).first
            }.recoverCatching {
                getJson("$resolvedOrigin/openapi/drive/v2/util/resource-use", probeCfg)
                emptyList()
            }.getOrThrow()

            val prev = TencentDocsConfigStore.load(context)
            TencentDocsConfigStore.save(
                context,
                prev.copy(
                    apiOrigin = resolvedOrigin,
                    clientId = clientId,
                    openId = openId,
                    accessToken = token,
                    cachedFolders = folders,
                ),
            )
            folders
        }
    }

    private fun listRemoteOnlineDocs(
        cfg: TencentDocsConfig,
        spaceKey: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<TencentDocsFileItem> {
        val origin = cfg.resolvedOrigin()
        val norm = normalizeSpaceKey(spaceKey)
        val collected = LinkedHashMap<String, TencentDocsFileItem>()
        var start = 0
        var page = 0
        while (page < 15) {
            page += 1
            onProgress(
                (0.06f + 0.14f * (page / 15f)).coerceAtMost(0.20f),
                "正在扫描腾讯在线文档（第 $page 页，已过滤出 ${collected.size} 篇）…",
            )
            val url = when (norm) {
                ALL_DOCS_SENTINEL -> "$origin/openapi/drive/v2/files?listType=mine&limit=50&start=$start"
                ROOT_FOLDER_SENTINEL -> "$origin/openapi/drive/v2/files?folderID=&limit=50&start=$start"
                else -> "$origin/openapi/drive/v2/files?folderID=${URLEncoder.encode(norm, "UTF-8")}&limit=50&start=$start"
            }
            val root = getJson(url, cfg)
            val (_, docs) = parseFolderAndFileItems(root)
            val before = collected.size
            docs.forEach { collected[it.id] = it }
            val dataObj = root.optJSONObject("data")
            val hasMore = dataObj?.optBoolean("hasMore", false) == true ||
                dataObj?.optBoolean("more", false) == true
            val nextStart = dataObj?.optInt("next", -1) ?: -1
            if (!hasMore || (collected.size == before && nextStart <= start)) break
            start = if (nextStart > start) nextStart else start + 50
        }
        return collected.values.toList()
    }

    private fun fetchOnlineDocMarkdown(cfg: TencentDocsConfig, fileId: String): String {
        val origin = cfg.resolvedOrigin()
        val encodedId = URLEncoder.encode(fileId, "UTF-8")
        // 主路径：腾讯文档 v3 在线文档读取接口
        val v3Md = runCatching {
            val root = getJson("$origin/openapi/doc/v3/$encodedId", cfg)
            tencentDocJsonToMarkdown(root)
        }.getOrDefault("")
        if (v3Md.isNotBlank()) return v3Md

        // 兜底路径：v2 在线文档文本/HTML 读取
        return runCatching {
            val root = getJson("$origin/openapi/drive/v2/files/$encodedId", cfg)
            tencentDocJsonToMarkdown(root)
        }.getOrDefault("")
    }

    private fun createOrUpdateOnlineDoc(
        cfg: TencentDocsConfig,
        existingFileId: String?,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceKey: String,
    ): String {
        val origin = cfg.resolvedOrigin()
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val finalMd = buildString {
            append(bodyMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
            val missingTags = cleanTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
            if (missingTags.isNotEmpty()) {
                append("\n\n").append(missingTags.joinToString(" ") { "#$it" })
            }
        }

        // 若已有映射，尝试通过 v3 batch-update 写入
        val targetId = if (!existingFileId.isNullOrBlank()) {
            existingFileId
        } else {
            val normSpace = normalizeSpaceKey(spaceKey)
            val fields = LinkedHashMap<String, String>().apply {
                put("title", cleanTitle)
                put("type", "doc")
                if (normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL) {
                    put("folderID", normSpace)
                }
            }
            val created = postForm("$origin/openapi/drive/v2/files", cfg, fields)
            val dataObj = created.optJSONObject("data") ?: created
            dataObj.optString("ID")
                .ifBlank { dataObj.optString("id") }
                .ifBlank { dataObj.optString("fileID") }
                .trim()
                .ifBlank { "tdoc_${System.currentTimeMillis()}" }
        }

        val encodedId = URLEncoder.encode(targetId, "UTF-8")
        val batchPayload = JSONObject().put("requests", markdownToTencentDocBatchRequests(finalMd))
        val batchOk = runCatching {
            postJson("$origin/openapi/doc/v3/$encodedId/batch-update", cfg, batchPayload)
            true
        }.getOrDefault(false)

        // 若 batch-update 不可用且为新建文档，尝试通过预导入接口导入为在线文档（默认 uploadType 为在线文档）
        if (!batchOk && existingFileId.isNullOrBlank()) {
            runCatching {
                val htmlBytes = OneNoteSyncService.markdownToOneNoteXhtml(cleanTitle, finalMd).toByteArray(Charsets.UTF_8)
                val pre = postForm(
                    "$origin/openapi/drive/v2/files/upload",
                    cfg,
                    mapOf(
                        "fileMD5" to md5Hex(htmlBytes),
                        "fileName" to "${cleanTitle.take(40)}.txt",
                        "fileSize" to htmlBytes.size.toString(),
                    ),
                )
                val cosUrl = pre.optJSONObject("data")?.optString("COSPutURL")?.trim().orEmpty()
                if (cosUrl.startsWith("http")) {
                    val putReq = Request.Builder().url(cosUrl).put(htmlBytes.toRequestBody(OCTET_MT)).build()
                    httpClient.newCall(putReq).execute().use { }
                }
            }
        }
        return targetId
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
            require(cfg.isConfigured()) { "请先在腾讯文档页面配置并验证 Access-Token、Client-Id 与 Open-Id" }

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

            // 阶段 A：拉取（腾讯在线文档 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.05f, "正在拉取腾讯在线文档「${rule.remoteSpaceName.ifBlank { "全部在线文档" }}」…")
                val remoteDocs = listRemoteOnlineDocs(cfg, spaceKey, onProgress)
                remoteDocs.forEachIndexed { idx, doc ->
                    val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteDocs.size.coerceAtLeast(1))
                    onProgress(ratio, "正在转换腾讯在线文档 (${idx + 1}/${remoteDocs.size})：${doc.title.take(18)}")

                    val existing = byRemote[doc.id]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null &&
                        doc.updatedAtMs > 0L && doc.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                    ) {
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(doc.id, doc.title, "")
                        skipped += 1
                        return@forEachIndexed
                    }

                    val body = fetchOnlineDocMarkdown(cfg, doc.id).trim()
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(doc.id, doc.title, body)
                    if (doc.title.isBlank() && body.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(doc.title, body)

                    if (existing != null && existingLocalNote != null) {
                        val localMd = repository.loadContent(existingLocalNote)
                        val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                        val remoteChanged = rHash != existing.contentHash
                        val localChanged = lHash != existing.contentHash &&
                            existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                        if (remoteChanged && (!localChanged || doc.updatedAtMs >= existingLocalNote.updatedAt)) {
                            val updated = repository.saveMarkdown(existingLocalNote.id, doc.title, body)
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                contentHash = rHash,
                            )
                            byRemote[doc.id] = newMap
                            byLocal[existingLocalNote.id] = newMap
                            if (updated != null) localById[existingLocalNote.id] = updated
                            pulledUpdated += 1
                        } else {
                            skipped += 1
                        }
                        return@forEachIndexed
                    }

                    val dup = localIndex.findDuplicate(
                        title = doc.title,
                        body = body,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = doc.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[doc.id] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, doc.title, body) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = doc.id,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[doc.id] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
                remoteCandidatesLoaded = true
            }

            // 阶段 B：推送（想记 → 腾讯在线文档）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteOnlineDocs(cfg, spaceKey) }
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

                    val tags = repository.getTagsForNote(localNote.id).map { it.path }
                    val remoteId = createOrUpdateOnlineDoc(
                        cfg = cfg,
                        existingFileId = existing?.remoteId,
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
                    delay(120L)

                    val ratio = 0.66f + 0.32f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至腾讯在线文档 (${idx + 1}/${filteredLocals.size})")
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
        targetFolderId: String = ALL_DOCS_SENTINEL,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = TencentDocsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 腾讯文档」中配置凭据" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            createOrUpdateOnlineDoc(
                cfg = cfg,
                existingFileId = null,
                title = title,
                bodyMarkdown = md,
                tags = tags,
                spaceKey = targetFolderId,
            )
        }
    }
}
