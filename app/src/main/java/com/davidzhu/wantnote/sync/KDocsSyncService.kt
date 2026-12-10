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
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.41.7：金山文档（仅在线文档 / 文字文档）开放平台双向同步服务。
 *
 * 官方 API 文档：https://developer.kdocs.cn/server/guide/api-overview.html
 * - API 根地址：`https://developer.kdocs.cn`
 * - 认证参数：`access_token` Query 参数（同时附带 `Authorization: Bearer <access_token>`）
 * - 用户信息：`GET /api/v1/openapi/user/basic`
 * - 个人文档列表：`GET /api/v1/openapi/personal/files` / `GET /api/v1/openapi/personal/files/flat`
 * - 严格品类过滤：仅同步在线文档/文字文档（`otl`/`doc`/`docx`/`wps`/`md`/`txt`/`rtf`），自动跳过表格/演示/PDF/表单/脑图
 * - 格式转换：拉取时自动将 `.docx`（OOXML `word/document.xml`）/ HTML / `.md` / `.txt` 转换为 Markdown；推送时将 Markdown 转为标准 `.docx`（保留标题、加粗、列表、段落）并上传为金山在线文档
 */
data class KDocsFolderItem(
    val id: String,
    val name: String,
)

data class KDocsFileItem(
    val fileToken: String,
    val name: String,
    val fileType: String,
    val parentId: String = "",
    val updatedAtMs: Long = 0L,
)

data class KDocsConfig(
    val apiOrigin: String = DEFAULT_API_ORIGIN,
    val accessToken: String = "",
    val accountLabel: String = "",
    val cachedFolders: List<KDocsFolderItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String = apiOrigin.trim().trimEnd('/').ifBlank { DEFAULT_API_ORIGIN }

    fun isConfigured(): Boolean = accessToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_API_ORIGIN = "https://developer.kdocs.cn"
        const val DOCS_URL = "https://developer.kdocs.cn/server/guide/api-overview.html"
        const val TOKEN_PORTAL_URL = "https://open.wps.cn/"
        const val AUTH_GUIDE_URL = "https://developer.kdocs.cn/common/authorization/web.html"
    }
}

object KDocsConfigStore {
    private const val PREF_NAME = "wantnote_kdocs_prefs"
    private const val KEY_TOKEN_ENC = "kdocs_token_enc"
    private const val KEY_META_JSON = "kdocs_meta_json"
    private const val KEY_ALIAS = "wantnote_kdocs_aes_v1"

    private val _state = MutableStateFlow(KDocsConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<KDocsConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): KDocsConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: KDocsConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.accessToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, KDocsConfig())
    }

    internal fun toMetaJson(config: KDocsConfig): String = JSONObject().apply {
        put("apiOrigin", config.resolvedOrigin())
        put("accountLabel", config.accountLabel)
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

    internal fun parseMetaJson(raw: String, accessToken: String): KDocsConfig {
        if (raw.isBlank()) return KDocsConfig(accessToken = accessToken)
        return runCatching {
            val o = JSONObject(raw)
            val folders = ArrayList<KDocsFolderItem>()
            o.optJSONArray("cachedFolders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        folders += KDocsFolderItem(id = id, name = name)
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
            KDocsConfig(
                apiOrigin = o.optString("apiOrigin", KDocsConfig.DEFAULT_API_ORIGIN)
                    .trim()
                    .ifBlank { KDocsConfig.DEFAULT_API_ORIGIN },
                accessToken = accessToken,
                accountLabel = o.optString("accountLabel").trim(),
                cachedFolders = folders.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { KDocsConfig(accessToken = accessToken) }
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

object KDocsSyncService {
    const val ALL_DOCS_SENTINEL = "__ALL__"
    const val ROOT_FOLDER_SENTINEL = "ROOT"
    private val JSON_MT = "application/json; charset=utf-8".toMediaType()
    private val DOCX_MT = "application/vnd.openxmlformats-officedocument.wordprocessingml.document".toMediaType()

    private val ALLOWED_DOC_EXTS = setOf("otl", "doc", "docx", "wps", "md", "markdown", "txt", "rtf")
    private val ALLOWED_DOC_TYPES = setOf("otl", "doc", "docx", "wps", "writer", "word", "document", "text", "md", "txt")
    private val EXCLUDED_EXTS_AND_TYPES = setOf(
        "et", "xls", "xlsx", "ksheet", "dbt", "csv", "sheet", "spreadsheet",
        "dps", "ppt", "pptx", "slide", "presentation",
        "pdf", "form", "pos", "pof", "xmind", "mind", "folder", "dir",
        "png", "jpg", "jpeg", "gif", "webp", "mp4", "mp3", "zip", "rar",
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanToken(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        if (s.startsWith("Authorization:", ignoreCase = true)) s = s.substring(14).trim()
        if (s.startsWith("Bearer ", ignoreCase = true)) s = s.substring(7).trim()
        return s.trim('"', '\'', '`').trim()
    }

    /**
     * 严格过滤：仅允许金山文档中的「在线文档 / 文字文档」（otl / doc / docx / wps / md / txt），
     * 排除表格（et/xlsx/ksheet/dbt）、演示（dps/pptx）、PDF、表单、脑图、文件夹及媒体文件。
     */
    internal fun isOnlineDocumentFile(fileType: String?, fileName: String?): Boolean {
        val ft = fileType?.trim()?.lowercase().orEmpty()
        val ext = fileName?.trim()?.lowercase()?.substringAfterLast('.', "")?.takeIf { fileName.contains('.') }.orEmpty()
        if (ft in EXCLUDED_EXTS_AND_TYPES || ext in EXCLUDED_EXTS_AND_TYPES) return false
        if (ext in ALLOWED_DOC_EXTS) return true
        if (ft in ALLOWED_DOC_TYPES) return true
        return false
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

    fun availableSpaceOptions(cfg: KDocsConfig): List<Pair<String, String>> {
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

    private fun stripDocExtension(name: String): String =
        name.replace(Regex("\\.(otl|docx?|wps|md|markdown|txt|rtf)$", RegexOption.IGNORE_CASE), "").trim()

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(input: String): String = input
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    /**
     * 将想记 Markdown 转换为标准 OOXML `.docx` 字节流（零额外依赖），供金山文档上传后原生渲染为在线文档。
     */
    internal fun markdownToDocxBytes(title: String, markdown: String): ByteArray {
        val bodyXml = buildString {
            val lines = markdown.replace("\r\n", "\n").lines()
            var inCode = false
            for (raw in lines) {
                val trimmed = raw.trim()
                if (trimmed.startsWith("```")) {
                    inCode = !inCode
                    continue
                }
                if (trimmed.isEmpty()) continue
                val heading = Regex("^(#{1,6})\\s+(.+)$").matchEntire(trimmed)
                if (!inCode && heading != null) {
                    val lvl = heading.groupValues[1].length.coerceIn(1, 6)
                    val txt = heading.groupValues[2].trim()
                    append("<w:p><w:pPr><w:pStyle w:val=\"Heading$lvl\"/></w:pPr>")
                    append("<w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">")
                    append(escapeXml(txt))
                    append("</w:t></w:r></w:p>")
                } else {
                    val lineText = when {
                        inCode -> raw
                        trimmed.matches(Regex("^[-*+]\\s+\\[[xX]]\\s+.*")) ->
                            "☑ " + trimmed.replaceFirst(Regex("^[-*+]\\s+\\[[xX]]\\s+"), "")
                        trimmed.matches(Regex("^[-*+]\\s+\\[\\s]\\s+.*")) ->
                            "☐ " + trimmed.replaceFirst(Regex("^[-*+]\\s+\\[\\s]\\s+"), "")
                        trimmed.matches(Regex("^[-*+]\\s+.*")) ->
                            "• " + trimmed.replaceFirst(Regex("^[-*+]\\s+"), "")
                        else -> trimmed
                    }
                    append("<w:p>")
                    appendInlineMarkdownRunsXml(this, lineText)
                    append("</w:p>")
                }
            }
            if (isEmpty()) {
                append("<w:p><w:r><w:t xml:space=\"preserve\">${escapeXml(title.ifBlank { "想记笔记" })}</w:t></w:r></w:p>")
            }
        }

        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>$bodyXml<w:sectPr/></w:body>
</w:document>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun put(entryName: String, content: String) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("[Content_Types].xml", contentTypesXml)
            put("_rels/.rels", relsXml)
            put("word/document.xml", documentXml)
        }
        return baos.toByteArray()
    }

    private fun appendInlineMarkdownRunsXml(sb: StringBuilder, text: String) {
        val tokenRegex = Regex("(\\*\\*[^*]+\\*\\*|`[^`]+`)")
        var last = 0
        for (m in tokenRegex.findAll(text)) {
            if (m.range.first > last) {
                sb.append("<w:r><w:t xml:space=\"preserve\">")
                    .append(escapeXml(text.substring(last, m.range.first)))
                    .append("</w:t></w:r>")
            }
            val tok = m.value
            if (tok.startsWith("**") && tok.endsWith("**") && tok.length > 4) {
                sb.append("<w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">")
                    .append(escapeXml(tok.substring(2, tok.length - 2)))
                    .append("</w:t></w:r>")
            } else if (tok.startsWith("`") && tok.endsWith("`") && tok.length > 2) {
                sb.append("<w:r><w:t xml:space=\"preserve\">")
                    .append(escapeXml(tok.substring(1, tok.length - 1)))
                    .append("</w:t></w:r>")
            }
            last = m.range.last + 1
        }
        if (last < text.length) {
            sb.append("<w:r><w:t xml:space=\"preserve\">")
                .append(escapeXml(text.substring(last)))
                .append("</w:t></w:r>")
        }
    }

    /**
     * 将 `.docx`（OOXML ZIP）字节流解析为 Markdown（保留标题级别、加粗、列表与段落）。
     */
    internal fun docxBytesToMarkdown(bytes: ByteArray): String {
        var docXml: String? = null
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                        docXml = zis.readBytes().toString(Charsets.UTF_8)
                        break
                    }
                }
            }
        }
        val xml = docXml ?: return ""
        val sb = StringBuilder()
        val pRegex = Regex("<w:p(?:\\s[^>]*)?>([\\s\\S]*?)</w:p>")
        val rRegex = Regex("<w:r(?:\\s[^>]*)?>([\\s\\S]*?)</w:r>")
        val tRegex = Regex("<w:t(?:\\s[^>]*)?>([\\s\\S]*?)</w:t>")
        val styleRegex = Regex("<w:pStyle[^>]*w:val=\"([^\"]+)\"")

        for (pMatch in pRegex.findAll(xml)) {
            val pContent = pMatch.groupValues[1]
            val styleVal = styleRegex.find(pContent)?.groupValues?.get(1).orEmpty()
            val headingPrefix = when {
                styleVal.equals("Heading1", true) || styleVal == "1" -> "# "
                styleVal.equals("Heading2", true) || styleVal == "2" -> "## "
                styleVal.equals("Heading3", true) || styleVal == "3" -> "### "
                styleVal.equals("Heading4", true) || styleVal == "4" -> "#### "
                styleVal.equals("Heading5", true) || styleVal == "5" -> "##### "
                styleVal.equals("Heading6", true) || styleVal == "6" -> "###### "
                else -> ""
            }
            val isList = pContent.contains("<w:numPr")
            val lineBuf = StringBuilder()
            for (rMatch in rRegex.findAll(pContent)) {
                val rContent = rMatch.groupValues[1]
                val isBold = rContent.contains("<w:b/>") || rContent.contains("<w:b ")
                val isItalic = rContent.contains("<w:i/>") || rContent.contains("<w:i ")
                val runText = tRegex.findAll(rContent)
                    .joinToString("") { unescapeXml(it.groupValues[1]) }
                if (runText.isNotEmpty()) {
                    var formatted = runText
                    if (headingPrefix.isEmpty()) {
                        if (isBold && formatted.isNotBlank()) formatted = "**$formatted**"
                        if (isItalic && formatted.isNotBlank()) formatted = "*$formatted*"
                    }
                    lineBuf.append(formatted)
                }
            }
            val line = lineBuf.toString().trim()
            if (line.isNotEmpty()) {
                val normalized = when {
                    line.startsWith("☑ ") -> "- [x] " + line.removePrefix("☑ ")
                    line.startsWith("☐ ") -> "- [ ] " + line.removePrefix("☐ ")
                    line.startsWith("• ") -> "- " + line.removePrefix("• ")
                    isList && headingPrefix.isEmpty() -> "- $line"
                    else -> "$headingPrefix$line"
                }
                sb.append(normalized).append("\n\n")
            }
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun appendAccessToken(url: String, token: String): String {
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}access_token=${URLEncoder.encode(token, "UTF-8")}"
    }

    private fun checkKDocsResponse(root: JSONObject, httpCode: Int) {
        if (httpCode == 401) error("金山文档 Access Token 无效或已过期（HTTP 401）")
        if (httpCode !in 200..299) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }.trim()
            error(if (msg.isNotBlank()) "金山文档接口错误（HTTP $httpCode）：$msg" else "金山文档请求失败（HTTP $httpCode）")
        }
        val code = root.optInt("code", 0)
        if (code != 0 && code != 200) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }.trim()
            error("金山文档返回错误（code=$code）：${msg.ifBlank { "请求被拒绝" }}")
        }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val fullUrl = appendAccessToken(url, token)
        val req = Request.Builder()
            .url(fullUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse {
                error("金山文档返回非 JSON 响应（HTTP ${resp.code}）")
            }
            checkKDocsResponse(root, resp.code)
            return root
        }
    }

    private fun parseFilesResponse(root: JSONObject): Pair<List<KDocsFolderItem>, List<KDocsFileItem>> {
        val dataObj = root.optJSONObject("data")
        val arr = dataObj?.optJSONArray("files")
            ?: dataObj?.optJSONArray("items")
            ?: dataObj?.optJSONArray("list")
            ?: root.optJSONArray("files")
            ?: root.optJSONArray("data")
            ?: JSONArray()
        val folders = ArrayList<KDocsFolderItem>()
        val files = ArrayList<KDocsFileItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val token = o.optString("file_token")
                .ifBlank { o.optString("id") }
                .ifBlank { o.optString("file_id") }
                .trim()
            val name = o.optString("name")
                .ifBlank { o.optString("fname") }
                .ifBlank { o.optString("title") }
                .trim()
            val type = o.optString("type")
                .ifBlank { o.optString("ftype") }
                .ifBlank { o.optString("file_type") }
                .trim()
            if (token.isBlank()) continue
            if (type.equals("folder", ignoreCase = true) || type.equals("dir", ignoreCase = true)) {
                if (name.isNotBlank()) folders += KDocsFolderItem(id = token, name = name)
            } else if (isOnlineDocumentFile(type, name)) {
                val mtime = o.optLong("mtime", 0L).takeIf { it > 0L }
                    ?: o.optLong("modify_time", 0L).takeIf { it > 0L }
                    ?: o.optLong("ctime", 0L)
                val tsMs = if (mtime in 1..9_999_999_999L) mtime * 1000L else mtime
                files += KDocsFileItem(
                    fileToken = token,
                    name = name.ifBlank { "金山在线文档" },
                    fileType = type.ifBlank { "otl" },
                    parentId = o.optString("parent_id").trim(),
                    updatedAtMs = tsMs,
                )
            }
        }
        return folders.distinctBy { it.id } to files.distinctBy { it.fileToken }
    }

    suspend fun verifyAndFetchFolders(
        context: Context,
        rawToken: String,
        origin: String = KDocsConfig.DEFAULT_API_ORIGIN,
    ): Result<List<KDocsFolderItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = cleanToken(rawToken)
            require(token.isNotBlank()) { "请先填写金山文档开放平台 Access Token" }
            val resolvedOrigin = origin.trim().trimEnd('/').ifBlank { KDocsConfig.DEFAULT_API_ORIGIN }

            val userLabel = runCatching {
                val u = getJson("$resolvedOrigin/api/v1/openapi/user/basic", token)
                val d = u.optJSONObject("data") ?: u
                d.optString("nickname").trim()
                    .ifBlank { d.optString("name").trim() }
                    .ifBlank { d.optString("account").trim() }
            }.getOrDefault("")

            val filesRoot = getJson(
                "$resolvedOrigin/api/v1/openapi/personal/files?count=50&offset=0&order=desc&order_by=mtime",
                token,
            )
            val (folders, _) = parseFilesResponse(filesRoot)

            val prev = KDocsConfigStore.load(context)
            KDocsConfigStore.save(
                context,
                prev.copy(
                    apiOrigin = resolvedOrigin,
                    accessToken = token,
                    accountLabel = userLabel,
                    cachedFolders = folders,
                ),
            )
            folders
        }
    }

    private fun listRemoteOnlineDocs(
        origin: String,
        token: String,
        spaceKey: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<KDocsFileItem> {
        val norm = normalizeSpaceKey(spaceKey)
        val collected = LinkedHashMap<String, KDocsFileItem>()
        var offset = 0
        var page = 0
        while (page < 15) {
            page += 1
            onProgress(
                (0.06f + 0.14f * (page / 15f)).coerceAtMost(0.20f),
                "正在扫描金山在线文档（第 $page 页，已过滤出 ${collected.size} 篇）…",
            )
            val url = when (norm) {
                ALL_DOCS_SENTINEL -> "$origin/api/v1/openapi/personal/files/flat?count=50&offset=$offset&order=desc&order_by=mtime"
                ROOT_FOLDER_SENTINEL -> "$origin/api/v1/openapi/personal/files?count=50&offset=$offset&order=desc&order_by=mtime"
                else -> "$origin/api/v1/openapi/personal/files?parent_id=${URLEncoder.encode(norm, "UTF-8")}&count=50&offset=$offset&order=desc&order_by=mtime"
            }
            val root = runCatching { getJson(url, token) }.getOrElse {
                if (norm == ALL_DOCS_SENTINEL) {
                    getJson("$origin/api/v1/openapi/personal/files?count=50&offset=$offset&order=desc&order_by=mtime", token)
                } else {
                    throw it
                }
            }
            val (_, docs) = parseFilesResponse(root)
            val before = collected.size
            docs.forEach { collected[it.fileToken] = it }
            val dataObj = root.optJSONObject("data")
            val rawCount = dataObj?.optJSONArray("files")?.length()
                ?: dataObj?.optJSONArray("items")?.length()
                ?: 0
            if (rawCount < 50 || collected.size == before) break
            offset += 50
        }
        return collected.values.toList()
    }

    private fun fetchOnlineDocMarkdown(origin: String, token: String, file: KDocsFileItem): String {
        val encToken = URLEncoder.encode(file.fileToken, "UTF-8")
        // 1. 获取文件下载地址并下载正文
        val dlUrl = runCatching {
            val resp = getJson("$origin/api/v1/openapi/personal/files/$encToken/download", token)
            val d = resp.optJSONObject("data") ?: resp
            d.optString("url")
                .ifBlank { d.optString("download_url") }
                .trim()
        }.getOrDefault("")

        if (dlUrl.startsWith("http://") || dlUrl.startsWith("https://")) {
            val bytes = runCatching {
                val req = Request.Builder().url(dlUrl).get().build()
                httpClient.newCall(req).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                // 检查是否为 ZIP/OOXML (.docx)
                if (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                    val md = docxBytesToMarkdown(bytes)
                    if (md.isNotBlank()) return md
                }
                val text = bytes.toString(Charsets.UTF_8).trim()
                if (text.isNotBlank()) {
                    return if (text.contains("<html", ignoreCase = true) || text.contains("<p>", ignoreCase = true)) {
                        OneNoteSyncService.oneNoteHtmlToMarkdown(text)
                    } else {
                        text
                    }
                }
            }
        }
        return ""
    }

    private fun uploadOnlineDoc(
        origin: String,
        token: String,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceKey: String,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val safeFileName = cleanTitle.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60) + ".docx"
        val finalMd = buildString {
            append(bodyMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
            val missingTags = cleanTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
            if (missingTags.isNotEmpty()) {
                append("\n\n").append(missingTags.joinToString(" ") { "#$it" })
            }
        }
        val docxBytes = markdownToDocxBytes(cleanTitle, finalMd)
        val normSpace = normalizeSpaceKey(spaceKey)

        val mpBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", safeFileName, docxBytes.toRequestBody(DOCX_MT))
            .addFormDataPart("name", safeFileName)
        if (normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL) {
            mpBuilder.addFormDataPart("parent_id", normSpace)
        }
        val uploadUrl = appendAccessToken("$origin/api/v1/openapi/personal/files/upload", token)
        val req = Request.Builder()
            .url(uploadUrl)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .post(mpBuilder.build())
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse {
                error("金山文档上传返回非 JSON 响应（HTTP ${resp.code}）")
            }
            checkKDocsResponse(root, resp.code)
            val d = root.optJSONObject("data") ?: root
            return d.optString("file_token")
                .ifBlank { d.optString("id") }
                .ifBlank { d.optString("file_id") }
                .trim()
                .ifBlank { "kdocs_${System.currentTimeMillis()}" }
        }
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
            localBoxName = targetBoxName.ifBlank { "金山文档" },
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
            val cfg = KDocsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在金山文档页面配置并验证 Access Token" }

            val origin = cfg.resolvedOrigin()
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "金山文档" }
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

            // 阶段 A：拉取（金山在线文档 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.05f, "正在拉取金山在线文档「${rule.remoteSpaceName.ifBlank { "全部在线文档" }}」…")
                val remoteDocs = listRemoteOnlineDocs(origin, cfg.accessToken, spaceKey, onProgress)
                remoteDocs.forEachIndexed { idx, doc ->
                    val title = stripDocExtension(doc.name).ifBlank { doc.name }
                    val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteDocs.size.coerceAtLeast(1))
                    onProgress(ratio, "正在转换金山在线文档 (${idx + 1}/${remoteDocs.size})：${title.take(18)}")

                    val existing = byRemote[doc.fileToken]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null &&
                        doc.updatedAtMs > 0L && doc.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                    ) {
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(doc.fileToken, title, "")
                        skipped += 1
                        return@forEachIndexed
                    }

                    val body = fetchOnlineDocMarkdown(origin, cfg.accessToken, doc).trim()
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(doc.fileToken, title, body)
                    if (title.isBlank() && body.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(title, body)

                    if (existing != null && existingLocalNote != null) {
                        val localMd = repository.loadContent(existingLocalNote)
                        val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                        val remoteChanged = rHash != existing.contentHash
                        val localChanged = lHash != existing.contentHash &&
                            existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                        if (remoteChanged && (!localChanged || doc.updatedAtMs >= existingLocalNote.updatedAt)) {
                            val updated = repository.saveMarkdown(existingLocalNote.id, title, body)
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                contentHash = rHash,
                            )
                            byRemote[doc.fileToken] = newMap
                            byLocal[existingLocalNote.id] = newMap
                            if (updated != null) localById[existingLocalNote.id] = updated
                            pulledUpdated += 1
                        } else {
                            skipped += 1
                        }
                        return@forEachIndexed
                    }

                    val dup = localIndex.findDuplicate(
                        title = title,
                        body = body,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = doc.fileToken,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[doc.fileToken] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, title, body) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = doc.fileToken,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = doc.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[doc.fileToken] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
                remoteCandidatesLoaded = true
            }

            // 阶段 B：推送（想记 → 金山在线文档）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteOnlineDocs(origin, cfg.accessToken, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { d ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.fileToken, stripDocExtension(d.name), "")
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
                onProgress(0.64f, "正在将卡片盒「${box.name}」推送至金山在线文档（共 ${filteredLocals.size} 条）…")

                val seenLocalPushFps = HashSet<String>()
                filteredLocals.forEachIndexed { idx, localNote ->
                    val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(localNote).ifBlank { localNote.body }.trim())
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
                    val remoteId = uploadOnlineDoc(
                        origin = origin,
                        token = cfg.accessToken,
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
                    onProgress(ratio, "正在推送至金山在线文档 (${idx + 1}/${filteredLocals.size})")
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

            KDocsConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("金山文档同步"))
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
            val cfg = KDocsConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 金山文档」中配置 Access Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            uploadOnlineDoc(
                origin = cfg.resolvedOrigin(),
                token = cfg.accessToken,
                title = title,
                bodyMarkdown = md,
                tags = tags,
                spaceKey = targetFolderId,
            )
        }
    }
}
