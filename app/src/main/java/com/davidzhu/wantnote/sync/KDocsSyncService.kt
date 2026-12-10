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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.42.3：金山文档（仅在线文档 / 文字文档）官方 MCP 双向同步服务。
 *
 * 官方接入文档：https://bbs.wps.cn/topic/85760
 * - 默认 MCP 端点：`https://mcp-center.wps.cn/skill_hub/mcp`（Streamable HTTP / JSON-RPC 2.0）
 * - 鉴权请求头：`Authorization: Bearer <Token>`（支持粘贴纯 Token 或完整 `mcpServers` JSON 配置片段）
 * - 获取 Token 入口：登录网页金山文档（https://www.kdocs.cn），右上角更多 → 龙虾专属入口 → 复制 Token
 * - 严格品类过滤：仅同步在线文档/文字文档（`otl`/`doc`/`docx`/`wps`/`md`/`txt`/`rtf`/在线文档），自动跳过表格/演示/PDF/表单/脑图/文件夹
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
    val url: String = "",
    val updatedAtMs: Long = 0L,
    val driveId: String = "",
)

data class KDocsConfig(
    val apiOrigin: String = DEFAULT_MCP_ENDPOINT,
    val accessToken: String = "",
    val accountLabel: String = "",
    val cachedFolders: List<KDocsFolderItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String {
        val raw = apiOrigin.trim()
        if (raw.isBlank() || raw.equals("https://developer.kdocs.cn", ignoreCase = true)) {
            return DEFAULT_MCP_ENDPOINT
        }
        return raw
    }

    fun isConfigured(): Boolean = accessToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_MCP_ENDPOINT = "https://mcp-center.wps.cn/skill_hub/mcp"
        const val DEFAULT_API_ORIGIN = DEFAULT_MCP_ENDPOINT
        const val TOKEN_PORTAL_URL = "https://www.kdocs.cn"
        const val MCP_GUIDE_URL = "https://bbs.wps.cn/topic/85760"
        const val AUTH_GUIDE_URL = MCP_GUIDE_URL
        const val DOCS_URL = MCP_GUIDE_URL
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
            val savedEp = o.optString("apiOrigin", KDocsConfig.DEFAULT_MCP_ENDPOINT).trim()
            val resolvedEp = if (
                savedEp.isBlank() ||
                savedEp.equals("https://developer.kdocs.cn", ignoreCase = true) ||
                (!savedEp.startsWith("http://", ignoreCase = true) && !savedEp.startsWith("https://", ignoreCase = true))
            ) {
                KDocsConfig.DEFAULT_MCP_ENDPOINT
            } else {
                savedEp
            }
            KDocsConfig(
                apiOrigin = resolvedEp,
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
    private val rpcIdGen = AtomicInteger(1)

    private val ALLOWED_DOC_EXTS = setOf("otl", "doc", "docx", "wps", "md", "markdown", "txt", "rtf")
    private val ALLOWED_DOC_TYPES = setOf(
        "otl", "doc", "docx", "wps", "writer", "word", "document", "text", "md", "markdown", "txt",
        "smartdoc", "online_doc", "file", "文档", "智能文档", "在线文档", "文字",
    )
    private val EXCLUDED_EXTS_AND_TYPES = setOf(
        "et", "xls", "xlsx", "ksheet", "dbt", "csv", "sheet", "spreadsheet", "表格", "多维表",
        "dps", "ppt", "pptx", "slide", "presentation", "演示", "幻灯片",
        "pdf", "form", "pos", "pof", "xmind", "mind", "mindmap", "flowchart", "board", "whiteboard",
        "folder", "dir", "directory", "文件夹", "目录",
        "png", "jpg", "jpeg", "gif", "webp", "mp4", "mp3", "zip", "rar",
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal data class KDocsMcpTool(
        val name: String,
        val description: String = "",
        val paramKeys: Set<String> = emptySet(),
        val intParamKeys: Set<String> = emptySet(),
    )

    private data class McpSession(
        val tools: Map<String, KDocsMcpTool>,
        val call: (String, JSONObject) -> JSONObject,
    )

    private fun buildJsonBody(payload: JSONObject): RequestBody =
        payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MT)

    internal fun cleanToken(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        if (s.startsWith("Authorization:", ignoreCase = true)) {
            s = s.substring(14).trim()
        }
        if (s.startsWith("Bearer ", ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.trim('"', '\'', '`').trim()
    }

    /**
     * 解析用户输入的金山文档 MCP 端点与 Token（支持直接粘贴 Token 或完整 `mcpServers` JSON 配置片段）。
     */
    internal fun parseEndpointAndToken(rawEndpoint: String, rawInput: String): Pair<String, String> {
        val defaultEp = rawEndpoint.trim()
            .takeIf { it.isNotBlank() && !it.equals("https://developer.kdocs.cn", ignoreCase = true) }
            ?: KDocsConfig.DEFAULT_MCP_ENDPOINT
        val trimmed = rawInput.trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()

        val braceStart = trimmed.indexOf('{')
        val braceEnd = trimmed.lastIndexOf('}')
        if (braceStart >= 0 && braceEnd > braceStart) {
            val parsed = runCatching { JSONObject(trimmed.substring(braceStart, braceEnd + 1)) }.getOrNull()
            if (parsed != null) {
                val servers = parsed.optJSONObject("mcpServers")
                val root = servers?.optJSONObject("kdocs")
                    ?: servers?.optJSONObject("wps")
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
                val cleaned = cleanToken(token)
                if (cleaned.isNotBlank()) {
                    return url to cleaned
                }
            }
        }
        return defaultEp to cleanToken(trimmed)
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

    fun availableSpaceOptions(cfg: KDocsConfig): List<Pair<String, String>> {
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
     * 严格过滤：仅允许金山文档中的在线文档/文字文档（otl/doc/docx/wps/md/txt/rtf），
     * 排除表格(et/xlsx/ksheet/dbt)、演示(dps/pptx)、PDF、表单、思维导图、文件夹等。
     */
    internal fun isOnlineDocumentFile(fileType: String?, fileName: String?): Boolean {
        val t = fileType?.trim()?.lowercase().orEmpty()
        val trimmedName = fileName?.trim().orEmpty()
        val ext = if (trimmedName.contains('.')) {
            trimmedName.substringAfterLast('.', "").lowercase()
        } else {
            ""
        }
        if (t in EXCLUDED_EXTS_AND_TYPES || ext in EXCLUDED_EXTS_AND_TYPES) return false
        if (t.contains("sheet") || t.contains("excel") || t.contains("slide") || t.contains("ppt") ||
            t.contains("pdf") || t.contains("form") || t.contains("mind") || t.contains("folder") ||
            t.contains("表格") || t.contains("演示") || t.contains("幻灯片") || t.contains("多维表")
        ) {
            return false
        }
        if (ext in ALLOWED_DOC_EXTS) return true
        if (t in ALLOWED_DOC_TYPES) return true
        if (t.contains("doc") || t.contains("otl") || t.contains("wps") || t.contains("writer") || t.contains("文档")) return true
        if (t.isEmpty() && ext.isEmpty() && !fileName.isNullOrBlank()) return true
        return false
    }

    // ==================== 保留 .docx 格式转换工具（供单测与导出兼容） ====================

    internal fun markdownToDocxBytes(title: String, markdown: String): ByteArray {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val lines = markdown.replace("\r\n", "\n").split('\n')

        fun escXml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        val bodyXml = StringBuilder()
        bodyXml.append("""<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val="36"/></w:rPr><w:t xml:space="preserve">${escXml(cleanTitle)}</w:t></w:r></w:p>""")
        for (rawLine in lines) {
            val trimmed = rawLine.trimEnd()
            if (trimmed.isBlank()) {
                bodyXml.append("<w:p/>")
                continue
            }
            val (styleVal, textContent) = when {
                trimmed.startsWith("### ") -> "Heading3" to trimmed.removePrefix("### ").trim()
                trimmed.startsWith("## ") -> "Heading2" to trimmed.removePrefix("## ").trim()
                trimmed.startsWith("# ") -> "Heading1" to trimmed.removePrefix("# ").trim()
                trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> null to "☑ ${trimmed.drop(6).trim()}"
                trimmed.startsWith("- [ ] ") -> null to "☐ ${trimmed.drop(6).trim()}"
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> null to "• ${trimmed.drop(2).trim()}"
                else -> null to trimmed
            }
            bodyXml.append("<w:p>")
            if (styleVal != null) {
                bodyXml.append("""<w:pPr><w:pStyle w:val="$styleVal"/></w:pPr>""")
            }
            val boldRegex = Regex("""\*\*([^*\n]+)\*\*""")
            var cursor = 0
            for (m in boldRegex.findAll(textContent)) {
                if (m.range.first > cursor) {
                    val plain = textContent.substring(cursor, m.range.first)
                    bodyXml.append("""<w:r><w:t xml:space="preserve">${escXml(plain)}</w:t></w:r>""")
                }
                bodyXml.append("""<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve">${escXml(m.groupValues[1])}</w:t></w:r>""")
                cursor = m.range.last + 1
            }
            if (cursor < textContent.length) {
                bodyXml.append("""<w:r><w:t xml:space="preserve">${escXml(textContent.substring(cursor))}</w:t></w:r>""")
            }
            bodyXml.append("</w:p>")
        }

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
        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>$bodyXml<w:sectPr/></w:body>
</w:document>"""

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            fun addEntry(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            addEntry("[Content_Types].xml", contentTypesXml)
            addEntry("_rels/.rels", relsXml)
            addEntry("word/document.xml", documentXml)
        }
        return baos.toByteArray()
    }

    internal fun docxBytesToMarkdown(docxBytes: ByteArray): String {
        if (docxBytes.isEmpty()) return ""
        var docXml = ""
        runCatching {
            ZipInputStream(ByteArrayInputStream(docxBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                        docXml = zis.readBytes().toString(Charsets.UTF_8)
                        break
                    }
                    entry = zis.nextEntry
                }
            }
        }
        if (docXml.isBlank()) {
            val asText = docxBytes.toString(Charsets.UTF_8).trim()
            return if (asText.startsWith("<")) htmlToMarkdown(asText) else asText
        }
        val paraRegex = Regex("""<w:p\b[^>]*>([\s\S]*?)</w:p>""")
        val styleRegex = Regex("""<w:pStyle\b[^>]*w:val="([^"]+)"""")
        val runRegex = Regex("""<w:r\b[^>]*>([\s\S]*?)</w:r>""")
        val textRegex = Regex("""<w:t\b[^>]*>([\s\S]*?)</w:t>""")
        val boldTagRegex = Regex("""<w:b(?:/|\s|>) """.trim())
        val lines = ArrayList<String>()
        for (pm in paraRegex.findAll(docXml)) {
            val inner = pm.groupValues[1]
            val style = styleRegex.find(inner)?.groupValues?.get(1)?.lowercase().orEmpty()
            val isHeading = style.contains("heading") || style in setOf("1", "2", "3", "4")
            val runs = runRegex.findAll(inner).toList()
            val text = if (runs.isNotEmpty()) {
                runs.joinToString("") { rm ->
                    val rInner = rm.groupValues[1]
                    val t = textRegex.findAll(rInner).joinToString("") { unescapeXml(it.groupValues[1]) }
                    val isBold = !isHeading && boldTagRegex.containsMatchIn(rInner) && !rInner.contains("""w:val="0"""")
                    if (isBold && t.isNotBlank()) "**$t**" else t
                }
            } else {
                textRegex.findAll(inner).joinToString("") { unescapeXml(it.groupValues[1]) }
            }
            val prefix = when {
                style.contains("heading1") || style == "1" -> "# "
                style.contains("heading2") || style == "2" -> "## "
                style.contains("heading3") || style == "3" -> "### "
                style.contains("heading4") || style == "4" -> "#### "
                else -> ""
            }
            val normalizedText = when {
                prefix.isEmpty() && text.startsWith("☑ ") -> "- [x] " + text.removePrefix("☑ ")
                prefix.isEmpty() && text.startsWith("☐ ") -> "- [ ] " + text.removePrefix("☐ ")
                prefix.isEmpty() && text.startsWith("• ") -> "- " + text.removePrefix("• ")
                else -> text
            }
            lines += if (normalizedText.isBlank()) "" else "$prefix$normalizedText"
        }
        return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")

    internal fun htmlToMarkdown(html: String): String {
        var md = html.replace("\r\n", "\n")
        md = Regex("""(?is)<(script|style|head)[^>]*>.*?</\1>""").replace(md, "")
        md = Regex("""(?is)<h1[^>]*>(.*?)</h1>""").replace(md) { "\n# ${stripTags(it.groupValues[1]).trim()}\n" }
        md = Regex("""(?is)<h2[^>]*>(.*?)</h2>""").replace(md) { "\n## ${stripTags(it.groupValues[1]).trim()}\n" }
        md = Regex("""(?is)<h3[^>]*>(.*?)</h3>""").replace(md) { "\n### ${stripTags(it.groupValues[1]).trim()}\n" }
        md = Regex("""(?is)<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""").replace(md) {
            val src = it.groupValues[1].trim()
            if (src.isNotBlank()) "\n\n![图片]($src)\n\n" else ""
        }
        md = Regex("""(?is)<li[^>]*>(.*?)</li>""").replace(md) { "\n- ${stripTags(it.groupValues[1]).trim()}" }
        md = Regex("""(?i)<br\s*/?>""").replace(md, "\n")
        md = Regex("""(?i)</(p|div|section|tr|blockquote)>""").replace(md, "\n\n")
        md = stripTags(md)
        return unescapeXml(md).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun stripTags(raw: String): String = Regex("""<[^>]+>""").replace(raw, "")

    // ==================== Streamable HTTP MCP 客户端 ====================

    private fun parseRpcResponse(rawBody: String): JSONObject {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return JSONObject()
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        // 兼容 text/event-stream (SSE)
        val dataLines = trimmed.lineSequence()
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trim() }
            .filter { it.isNotEmpty() && it != "[DONE]" }
            .toList()
        for (line in dataLines.asReversed()) {
            if (line.startsWith("{")) {
                runCatching { return JSONObject(line) }
            }
        }
        return JSONObject().put("rawText", trimmed)
    }

    private fun postRpc(
        endpoint: String,
        authHeader: String,
        sessionId: String?,
        payload: JSONObject,
    ): Pair<String?, JSONObject> {
        val rb = Request.Builder()
            .url(endpoint)
            .addHeader("Authorization", authHeader)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json, text/event-stream")
            .post(buildJsonBody(payload))
        if (!sessionId.isNullOrBlank()) {
            rb.addHeader("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(rb.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val newSid = resp.header("Mcp-Session-Id")
                ?: resp.header("mcp-session-id")
                ?: sessionId
            if (resp.code == 401 || resp.code == 403) {
                error("金山文档 MCP 鉴权失败（HTTP ${resp.code}），请检查龙虾专属入口复制的 Token 是否正确或已过期")
            }
            if (!resp.isSuccessful) {
                error("金山文档 MCP 请求失败（HTTP ${resp.code}）：${raw.take(200)}")
            }
            val parsed = parseRpcResponse(raw)
            parsed.optJSONObject("error")?.let { err ->
                val code = err.optInt("code", -1)
                val msg = err.optString("message").ifBlank { err.toString() }
                error("金山文档 MCP 错误（$code）：$msg")
            }
            return newSid to parsed
        }
    }

    private fun extractToolPayload(rpcResp: JSONObject): JSONObject {
        val result = rpcResp.optJSONObject("result") ?: rpcResp
        val isError = result.optBoolean("isError", false)
        val contentArr = result.optJSONArray("content")
        if (contentArr != null && contentArr.length() > 0) {
            val sb = StringBuilder()
            for (i in 0 until contentArr.length()) {
                val item = contentArr.optJSONObject(i) ?: continue
                val text = item.optString("text")
                if (text.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
            val joined = sb.toString().trim()
            if (isError) {
                error("金山文档 MCP 工具调用失败：${joined.take(220)}")
            }
            if (joined.startsWith("{")) {
                val parsed = runCatching { JSONObject(joined) }.getOrNull()
                if (parsed != null) return parsed
            }
            if (joined.startsWith("[")) {
                val parsedArr = runCatching { JSONArray(joined) }.getOrNull()
                if (parsedArr != null) return JSONObject().put("items", parsedArr)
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
        val cleanUrl = endpoint.trim()
            .takeIf { it.isNotBlank() && !it.equals("https://developer.kdocs.cn", ignoreCase = true) }
            ?: KDocsConfig.DEFAULT_MCP_ENDPOINT
        val cleanTok = cleanToken(rawToken)
        require(cleanTok.isNotBlank()) { "请先填写金山文档 MCP Token（登录 kdocs.cn → 右上角更多 → 龙虾专属入口 → 复制 Token）" }

        val initPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", rpcIdGen.getAndIncrement())
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "WantNote")
                    put("version", "0.42.3")
                })
            })
        }

        // 官方配置为 Authorization: Bearer <Token>，若失败自动尝试裸 Token 兜底
        var activeAuth = "Bearer $cleanTok"
        var sid: String?
        val firstInit = runCatching { postRpc(cleanUrl, activeAuth, null, initPayload) }
        if (firstInit.isSuccess) {
            sid = firstInit.getOrThrow().first
        } else {
            val secondInit = runCatching { postRpc(cleanUrl, cleanTok, null, initPayload) }
            if (secondInit.isSuccess) {
                activeAuth = cleanTok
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

        val toolsMap = LinkedHashMap<String, KDocsMcpTool>()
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
                toolsMap[name] = KDocsMcpTool(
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
        tools: Map<String, KDocsMcpTool>,
        exactPriority: List<String>,
        fuzzyPredicate: (KDocsMcpTool) -> Boolean = { false },
    ): KDocsMcpTool? {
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

    internal fun parseNodesFromPayload(
        payload: JSONObject,
        fallbackFolderId: String = "",
        treatUnknownAsFolder: Boolean = false,
    ): Pair<List<KDocsFolderItem>, List<KDocsFileItem>> {
        val folders = ArrayList<KDocsFolderItem>()
        val files = ArrayList<KDocsFileItem>()
        val arr = extractArrayFromPayload(
            payload,
            "files", "items", "list", "nodes", "folders", "drives", "docs", "records", "results", "children",
        )
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("file_id")
                    .ifBlank { o.optString("fileId") }
                    .ifBlank { o.optString("file_token") }
                    .ifBlank { o.optString("fileToken") }
                    .ifBlank { o.optString("link_id") }
                    .ifBlank { o.optString("node_id") }
                    .ifBlank { o.optString("folder_id") }
                    .ifBlank { o.optString("doc_id") }
                    .ifBlank { o.optString("id") }
                    .trim()
                if (id.isBlank()) continue
                val name = o.optString("name")
                    .ifBlank { o.optString("file_name") }
                    .ifBlank { o.optString("fileName") }
                    .ifBlank { o.optString("folder_name") }
                    .ifBlank { o.optString("title") }
                    .trim()
                val rawType = o.optString("file_type")
                    .ifBlank { o.optString("fileType") }
                    .ifBlank { o.optString("doc_type") }
                    .ifBlank { o.optString("type") }
                    .trim()
                    .lowercase()
                val hasFolderKeysOnly = (o.has("folder_id") || o.has("folder_name") || o.has("dir_id") || o.has("drive_id")) &&
                    !o.has("file_extension") && !o.has("link_url")
                val isFolder = rawType in setOf("folder", "f", "dir", "directory", "drive", "space", "文件夹", "目录") ||
                    rawType.contains("folder") ||
                    rawType.contains("dir") ||
                    o.optBoolean("is_folder", false) ||
                    o.optBoolean("is_dir", false) ||
                    o.optBoolean("isFolder", false) ||
                    o.optBoolean("isDir", false) ||
                    (rawType.isBlank() && (hasFolderKeysOnly || treatUnknownAsFolder))
                if (isFolder) {
                    if (name.isNotBlank()) folders += KDocsFolderItem(id = id, name = name)
                } else if (isOnlineDocumentFile(rawType, name)) {
                    files += KDocsFileItem(
                        fileToken = id,
                        name = name.ifBlank { "金山在线文档" },
                        fileType = rawType.ifBlank { "otl" },
                        parentId = o.optString("parent_id").ifBlank { o.optString("folder_id") }.trim().ifBlank { fallbackFolderId },
                        url = o.optString("url").ifBlank { o.optString("web_url") }.ifBlank { o.optString("link_url") }.trim(),
                        updatedAtMs = parseTimestampMs(
                            o.opt("mtime") ?: o.opt("update_time") ?: o.opt("updated_at") ?: o.opt("modify_time") ?: o.opt("ctime"),
                        ),
                        driveId = o.optString("drive_id").ifBlank { o.optString("driveId") }.ifBlank { o.optString("group_id") }.trim(),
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
        return folders.distinctBy { it.id } to files.distinctBy { it.fileToken }
    }

    internal fun parseNodesFromRawText(
        rawText: String,
        fallbackFolderId: String = "",
        treatUnknownAsFolder: Boolean = false,
    ): Pair<List<KDocsFolderItem>, List<KDocsFileItem>> {
        if (rawText.isBlank()) return emptyList<KDocsFolderItem>() to emptyList()
        val folders = LinkedHashMap<String, KDocsFolderItem>()
        val files = LinkedHashMap<String, KDocsFileItem>()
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
                val (f, d) = parseNodesFromPayload(wrapped, fallbackFolderId = fallbackFolderId, treatUnknownAsFolder = treatUnknownAsFolder)
                if (f.isNotEmpty() || d.isNotEmpty()) return f to d
            }
        }

        // 解析 Markdown / 纯文本中的金山文档链接或 ID 行
        val kdocsUrlRegex = Regex("""https?://(?:www\.)?kdocs\.cn/l/([A-Za-z0-9_-]+)""")
        val idRegex = Regex("""(?:file_id|file_token|link_id|doc_id|folder_id|id)\s*[:=：]\s*["'`]?([A-Za-z0-9_\-./]+)["'`]?""", RegexOption.IGNORE_CASE)
        for (line in trimmed.lines()) {
            val l = line.trim()
            if (l.isEmpty()) continue
            val isFolderLine = l.contains("folder", ignoreCase = true) || l.contains("文件夹") || l.contains("目录")
            val urlMatch = kdocsUrlRegex.find(l)
            val id = urlMatch?.groupValues?.get(1) ?: idRegex.find(l)?.groupValues?.get(1)?.trim().orEmpty()
            if (id.isBlank()) continue
            val cleanTitle = l.removePrefix("-").removePrefix("*").trim()
                .replace(Regex("""\[([^\]\n]+)]\(https?://[^)]+\)"""), "$1")
                .replace(kdocsUrlRegex, "")
                .substringBefore('(').substringBefore('（').trim()
                .ifBlank { if (isFolderLine) id else "金山在线文档" }
            if (isFolderLine || (treatUnknownAsFolder && urlMatch == null)) {
                folders[id] = KDocsFolderItem(id = id, name = cleanTitle)
            } else if (isOnlineDocumentFile("", cleanTitle)) {
                files[id] = KDocsFileItem(
                    fileToken = id,
                    name = cleanTitle,
                    fileType = "otl",
                    parentId = fallbackFolderId,
                    url = urlMatch?.value.orEmpty(),
                )
            }
        }
        return folders.values.toList() to files.values.toList()
    }

    private fun buildPageArgs(tool: KDocsMcpTool, pageIdx: Int, folderId: String = ""): JSONObject {
        val args = JSONObject()
        if (folderId.isNotBlank()) {
            when {
                "parent_id" in tool.paramKeys -> args.put("parent_id", folderId)
                "folder_id" in tool.paramKeys -> args.put("folder_id", folderId)
                "dir_id" in tool.paramKeys -> args.put("dir_id", folderId)
                "file_id" in tool.paramKeys -> args.put("file_id", folderId)
            }
        }
        when {
            "page_num" in tool.paramKeys -> args.put("page_num", pageIdx + 1)
            "page" in tool.paramKeys -> args.put("page", pageIdx + 1)
            "offset" in tool.paramKeys -> args.put("offset", pageIdx * 50)
        }
        if ("page_size" in tool.paramKeys) args.put("page_size", 50)
        if ("limit" in tool.paramKeys) args.put("limit", 50)
        if ("size" in tool.paramKeys) args.put("size", 50)
        return args
    }

    /** 0.42.4：从 WPS SkillHub MCP 258+ 工具中优先精准匹配官方云盘目录工具，避免被无关表格/消息工具占满配额。 */
    internal fun selectFolderDiscoveryTools(tools: Map<String, KDocsMcpTool>): List<KDocsMcpTool> {
        val preferredNames = listOf(
            "search_folders",
            "list_my_files",
            "list_files",
            "search_files",
            "list_drives",
            "list_folders",
            "get_folders",
            "list_latest_items",
        )
        val ordered = LinkedHashMap<String, KDocsMcpTool>()
        for (name in preferredNames) {
            pickTool(tools, listOf(name))?.let { ordered[it.name] = it }
        }
        val excludedDomains = listOf(
            "sheet", "dbsheet", "table", "slide", "ppt", "form", "mind", "chart",
            "comment", "permission", "member", "task", "calendar", "mail", "chat", "ai", "record", "field",
        )
        tools.values.forEach { t ->
            val n = t.name.lowercase()
            val mutating = n.contains("create") || n.contains("delete") || n.contains("remove") ||
                n.contains("rename") || n.contains("move") || n.contains("update") || n.contains("write") || n.contains("copy")
            val isExcluded = excludedDomains.any { n.contains(it) }
            if (!mutating && !isExcluded && (n.contains("folder") || n.contains("dir") || n.contains("my_files") || n.contains("list_file") || n.contains("drive"))) {
                ordered[t.name] = t
            }
        }
        return ordered.values.toList()
    }

    // ==================== 业务接口 ====================

    suspend fun verifyAndFetchFolders(
        context: Context,
        rawTokenInput: String,
        origin: String = KDocsConfig.DEFAULT_MCP_ENDPOINT,
    ): Result<List<KDocsFolderItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val (endpoint, token) = parseEndpointAndToken(origin, rawTokenInput)
            require(token.isNotBlank()) { "请填写金山文档 MCP Token（登录 kdocs.cn → 右上角更多 → 龙虾专属入口 → 复制 Token）" }

            val (toolCount, folders) = withMcpSession(endpoint, token) { session ->
                val collected = LinkedHashMap<String, KDocsFolderItem>()
                val candidateTools = selectFolderDiscoveryTools(session.tools)
                for (tool in candidateTools.take(8)) {
                    val lowerName = tool.name.lowercase()
                    val isFolderDedicated = lowerName.contains("folder") || lowerName.contains("dir") || lowerName.contains("drive")
                    val argAttempts = ArrayList<JSONObject>()
                    if (lowerName.contains("search")) {
                        val a1 = buildPageArgs(tool, 0).apply {
                            if ("file_type" in tool.paramKeys) put("file_type", "folder")
                            if ("keyword" in tool.paramKeys) put("keyword", "")
                            else if ("query" in tool.paramKeys) put("query", "")
                            else if ("name" in tool.paramKeys) put("name", "")
                        }
                        argAttempts += a1
                        argAttempts += buildPageArgs(tool, 0).apply {
                            if ("file_type" in tool.paramKeys) put("file_type", "folder")
                            if ("keyword" in tool.paramKeys) put("keyword", " ")
                            else if ("query" in tool.paramKeys) put("query", " ")
                        }
                    } else {
                        if ("parent_id" in tool.paramKeys) {
                            argAttempts += buildPageArgs(tool, 0, folderId = "0")
                        }
                        argAttempts += buildPageArgs(tool, 0)
                        argAttempts += JSONObject()
                    }
                    for (args in argAttempts) {
                        val payload = runCatching { session.call(tool.name, args) }.getOrNull() ?: continue
                        val (pageFolders, _) = parseNodesFromPayload(payload, treatUnknownAsFolder = isFolderDedicated)
                        if (pageFolders.isNotEmpty()) {
                            pageFolders.forEach { collected[it.id] = it }
                            break
                        }
                    }
                }
                session.tools.size to collected.values.toList()
            }

            val prev = KDocsConfigStore.load(context)
            KDocsConfigStore.save(
                context,
                prev.copy(
                    apiOrigin = endpoint,
                    accessToken = token,
                    accountLabel = "MCP 已连接（${toolCount} 个工具）",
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
    ): List<KDocsFileItem> {
        val norm = normalizeSpaceKey(spaceKey)
        val collected = LinkedHashMap<String, KDocsFileItem>()

        // 0.42.4：优先使用 WPS SkillHub 官方云盘工具（list_my_files / list_files / list_latest_items）
        val treeTools = LinkedHashMap<String, KDocsMcpTool>()
        for (name in listOf("list_my_files", "list_files", "list_latest_items", "list_recent_files")) {
            pickTool(session.tools, listOf(name))?.let { treeTools[it.name] = it }
        }
        if (treeTools.isEmpty()) {
            session.tools.values.filter { t ->
                val n = t.name.lowercase()
                val mutating = n.contains("create") || n.contains("delete") || n.contains("remove") ||
                    n.contains("rename") || n.contains("move") || n.contains("update") || n.contains("write")
                !mutating && !n.contains("search") && (n.contains("list_file") || n.contains("my_files") || n.contains("latest"))
            }.forEach { treeTools[it.name] = it }
        }

        // 1. 通过官方云盘列表工具扫描目录树
        for (listTool in treeTools.values) {
            val queue = ArrayDeque<String>()
            val visited = HashSet<String>()
            if (norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL) {
                queue.add(if ("parent_id" in listTool.paramKeys) "0" else "")
            } else {
                queue.add(norm)
            }
            var rounds = 0
            while (queue.isNotEmpty() && rounds < 20) {
                val curFolder = queue.removeFirst()
                if (!visited.add(curFolder)) continue
                rounds += 1
                val args = buildPageArgs(listTool, 0, folderId = curFolder)
                val payload = runCatching { session.call(listTool.name, args) }
                    .recoverCatching {
                        if (curFolder.isBlank() || curFolder == "0") session.call(listTool.name, JSONObject()) else throw it
                    }
                    .getOrNull() ?: continue
                val (subFolders, pageFiles) = parseNodesFromPayload(payload, fallbackFolderId = if (curFolder == "0") "" else curFolder)
                pageFiles.forEach { collected[it.fileToken] = it }
                if (norm == ALL_DOCS_SENTINEL) {
                    subFolders.forEach { sf -> if (sf.id !in visited) queue.add(sf.id) }
                }
                onProgress(
                    (0.08f + 0.12f * (rounds.toFloat() / 8f).coerceAtMost(1f)).coerceAtMost(0.20f),
                    "正在扫描金山在线文档（已发现 ${collected.size} 篇）…",
                )
            }
            if (collected.isNotEmpty()) break
        }

        // 2. 若列表工具未发现文档，回退官方 search_files / list_latest_items
        if (collected.isEmpty()) {
            val fallbackSearchTools = LinkedHashMap<String, KDocsMcpTool>()
            for (name in listOf("search_files", "list_latest_items")) {
                pickTool(session.tools, listOf(name))?.let { fallbackSearchTools[it.name] = it }
            }
            for (st in fallbackSearchTools.values) {
                val queries = if (st.name.lowercase().contains("search")) listOf("", " ", "的") else listOf("")
                for (q in queries) {
                    val args = JSONObject()
                    when {
                        "keyword" in st.paramKeys -> args.put("keyword", q)
                        "query" in st.paramKeys -> args.put("query", q)
                        "pattern" in st.paramKeys -> args.put("pattern", q)
                        "q" in st.paramKeys -> args.put("q", q)
                        "name" in st.paramKeys -> args.put("name", q)
                    }
                    if ("file_type" in st.paramKeys) args.put("file_type", "file")
                    if ("limit" in st.paramKeys) args.put("limit", 50)
                    if ("page_size" in st.paramKeys) args.put("page_size", 50)
                    val payload = runCatching { session.call(st.name, args) }
                        .recoverCatching { session.call(st.name, JSONObject()) }
                        .getOrNull() ?: continue
                    val (_, found) = parseNodesFromPayload(payload)
                    found.forEach { f ->
                        if (norm == ALL_DOCS_SENTINEL || norm == ROOT_FOLDER_SENTINEL || f.parentId.isBlank() || f.parentId == norm) {
                            collected[f.fileToken] = f
                        }
                    }
                    if (collected.isNotEmpty()) break
                }
                if (collected.isNotEmpty()) break
            }
        }
        return collected.values.toList()
    }

    private fun extractFirstUrlFromKDocsPayload(payload: JSONObject): String {
        fun walk(node: Any?): String {
            when (node) {
                is JSONObject -> {
                    for (k in listOf("download_url", "downloadUrl", "export_url", "exportUrl", "file_url", "fileUrl", "url")) {
                        val v = if (node.isNull(k)) "" else node.optString(k).trim()
                        if (v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)) {
                            return v
                        }
                    }
                    val it = node.keys()
                    while (it.hasNext()) {
                        val found = walk(node.opt(it.next()))
                        if (found.isNotBlank()) return found
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        val found = walk(node.opt(i))
                        if (found.isNotBlank()) return found
                    }
                }
            }
            return ""
        }
        val direct = walk(payload)
        if (direct.isNotBlank()) return direct
        val rawText = payload.optString("rawText")
        if (rawText.isNotBlank()) {
            val m = Regex("""https?://[^\s"'<>]+""").find(rawText)
            if (m != null) return m.value.trimEnd(',', '.', ';', ')', ']')
        }
        return ""
    }

    private fun downloadKDocsBinary(url: String, bearerToken: String): ByteArray? {
        fun tryGet(withAuth: Boolean): ByteArray? = runCatching {
            val rb = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .header("Referer", "https://www.kdocs.cn/")
                .get()
            if (withAuth && bearerToken.isNotBlank()) rb.header("Authorization", "Bearer $bearerToken")
            httpClient.newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.bytes()?.takeIf { it.isNotEmpty() && it.size <= 30 * 1024 * 1024 }
            }
        }.getOrNull()
        return tryGet(false) ?: tryGet(true)
    }

    /**
     * 0.42.6：尝试通过 `download_file` / `wps.export` / `get_file_info` 下载 `.docx` 并解析内嵌图片到本地，
     * 解决金山文档 MCP `read_file(format="markdown")` 仅返回文字、丢失文档内嵌图片的问题。
     */
    private fun tryFetchRichDocWithImages(
        context: Context,
        session: McpSession,
        file: KDocsFileItem,
        bearerToken: String,
    ): String {
        var driveId = file.driveId
        var downloadUrl = ""

        // 1) 若缺少 drive_id，先尝试 get_file_info 获取 drive_id 或直链
        if (driveId.isBlank()) {
            val infoTool = pickTool(session.tools, listOf("get_file_info", "file_info", "get_file_meta"))
            if (infoTool != null) {
                val infoArgs = JSONObject()
                when {
                    "file_id" in infoTool.paramKeys -> infoArgs.put("file_id", file.fileToken)
                    "fileId" in infoTool.paramKeys -> infoArgs.put("fileId", file.fileToken)
                    "link_id" in infoTool.paramKeys -> infoArgs.put("link_id", file.fileToken)
                    else -> infoArgs.put("file_id", file.fileToken)
                }
                val infoResp = runCatching { session.call(infoTool.name, infoArgs) }.getOrNull()
                if (infoResp != null) {
                    val data = infoResp.optJSONObject("data") ?: infoResp
                    driveId = data.optString("drive_id").ifBlank { data.optString("driveId") }
                        .ifBlank { data.optString("group_id") }.trim()
                    val infoUrl = extractFirstUrlFromKDocsPayload(infoResp)
                    if (infoUrl.isNotBlank() && !infoUrl.contains("/l/") && !infoUrl.contains("kdocs.cn/l/")) {
                        downloadUrl = infoUrl
                    }
                }
            }
        }

        // 2) 调用 download_file / wps.export / export_file 获取 .docx 下载链接
        if (downloadUrl.isBlank()) {
            val exportTools = listOfNotNull(
                pickTool(session.tools, listOf("download_file", "get_download_url")),
                pickTool(session.tools, listOf("wps.export", "export_file", "export_doc", "wps.export_docx")),
            ).distinctBy { it.name }
            for (tool in exportTools) {
                val args = JSONObject()
                val pKeys = tool.paramKeys
                when {
                    "file_id" in pKeys -> args.put("file_id", file.fileToken)
                    "fileId" in pKeys -> args.put("fileId", file.fileToken)
                    "doc_id" in pKeys -> args.put("doc_id", file.fileToken)
                    "link_id" in pKeys -> args.put("link_id", file.fileToken)
                    "url" in pKeys && file.url.isNotBlank() -> args.put("url", file.url)
                    else -> args.put("file_id", file.fileToken)
                }
                if (driveId.isNotBlank()) {
                    when {
                        "drive_id" in pKeys -> args.put("drive_id", driveId)
                        "driveId" in pKeys -> args.put("driveId", driveId)
                        "group_id" in pKeys -> args.put("group_id", driveId)
                    }
                }
                when {
                    "format" in pKeys -> args.put("format", "docx")
                    "export_type" in pKeys -> args.put("export_type", "docx")
                    "file_type" in pKeys -> args.put("file_type", "docx")
                    "type" in pKeys -> args.put("type", "docx")
                }
                val resp = runCatching { session.call(tool.name, args) }.getOrNull() ?: continue
                val candidateUrl = extractFirstUrlFromKDocsPayload(resp)
                if (candidateUrl.isNotBlank()) {
                    downloadUrl = candidateUrl
                    break
                }
            }
        }

        if (downloadUrl.isNotBlank()) {
            val bytes = downloadKDocsBinary(downloadUrl, bearerToken)
            if (bytes != null && DocxImageMarkdownCodec.isZipBytes(bytes)) {
                val media = com.davidzhu.wantnote.data.MediaStorage(context)
                val parsed = DocxImageMarkdownCodec.parseDocxToMarkdown(bytes) { imgBytes, ext ->
                    runCatching { media.saveBytes(imgBytes, ext) }.getOrNull()
                }
                if (parsed.isNotBlank()) return parsed
            }
        }
        return ""
    }

    private fun readRemoteDocMarkdown(
        context: Context,
        session: McpSession,
        file: KDocsFileItem,
        bearerToken: String,
    ): String {
        val readTool = pickTool(
            session.tools,
            listOf(
                "read_file", "get_doc_content", "read_doc", "read_document",
                "get_file_content", "get_content", "kdocs_read", "wps_read_doc",
            ),
        ) { t ->
            val n = t.name.lowercase()
            (n.contains("read_file") || n.contains("read_doc") || n.contains("get_content") || n.contains("get_file_content")) &&
                !n.contains("write") && !n.contains("create") && !n.contains("update")
        }

        fun invokeRead(formatValue: String?): String {
            if (readTool == null) return ""
            val args = JSONObject()
            when {
                "file_id" in readTool.paramKeys -> args.put("file_id", file.fileToken)
                "fileId" in readTool.paramKeys -> args.put("fileId", file.fileToken)
                "url" in readTool.paramKeys && file.url.isNotBlank() -> args.put("url", file.url)
                "link_url" in readTool.paramKeys && file.url.isNotBlank() -> args.put("link_url", file.url)
                "file_token" in readTool.paramKeys -> args.put("file_token", file.fileToken)
                "link_id" in readTool.paramKeys -> args.put("link_id", file.fileToken)
                "doc_id" in readTool.paramKeys -> args.put("doc_id", file.fileToken)
                "id" in readTool.paramKeys -> args.put("id", file.fileToken)
                else -> args.put("file_id", file.fileToken)
            }
            if (formatValue != null && "format" in readTool.paramKeys) {
                args.put("format", formatValue)
            }
            val payload = runCatching { session.call(readTool.name, args) }.getOrNull() ?: return ""
            val data = payload.optJSONObject("data") ?: payload
            val raw = data.optString("markdown")
                .ifBlank { data.optString("html") }
                .ifBlank { data.optString("content") }
                .ifBlank { data.optString("text") }
                .ifBlank { data.optString("body") }
                .ifBlank { payload.optString("rawText") }
                .trim()
            val converted = if (raw.startsWith("<") && raw.contains("</")) htmlToMarkdown(raw) else raw
            return unescapeKDocsMarkdown(converted)
        }

        val mdResult = invokeRead("markdown")
        val imgRegex = Regex("""!\[[^\]\n]*]\([^)]+\)|<img\b""", RegexOption.IGNORE_CASE)
        if (mdResult.isNotBlank() && imgRegex.containsMatchIn(mdResult)) {
            return mdResult
        }

        // 0.42.6：read_file(markdown) 未包含图片时，优先尝试 download_file / wps.export 导出 .docx 提取内嵌图片
        val richDocxMd = runCatching { tryFetchRichDocWithImages(context, session, file, bearerToken) }.getOrDefault("").trim()
        if (richDocxMd.isNotBlank() && (imgRegex.containsMatchIn(richDocxMd) || mdResult.isBlank())) {
            return richDocxMd
        }

        // 次选尝试 read_file(format="html")，部分金山文档仅在 html 模式下返回 <img src="...">
        if (readTool != null && "format" in readTool.paramKeys) {
            val htmlMd = invokeRead("html")
            if (htmlMd.isNotBlank() && (imgRegex.containsMatchIn(htmlMd) || mdResult.isBlank())) {
                return htmlMd
            }
        }

        return mdResult
    }

    /**
     * 0.42.5：金山文档 MCP read_file(format="markdown") 会将文档中的 `#`、`*`、`-`、`>` 等符号过度转义为
     * `\#`、`\#\#`、`\-`、`\>`，导致拉取到想记后无法渲染为标题/列表。保留代码块原样，还原正文 Markdown 语法。
     */
    internal fun unescapeKDocsMarkdown(raw: String): String {
        if (raw.isBlank() || !raw.contains('\\')) return raw
        val headingPrefixRegex = Regex("""^(\s*)((?:\\#)+)(\s*)""")
        val listPrefixRegex = Regex("""^(\s*)\\([-*+>])(\s+)""")
        val orderedPrefixRegex = Regex("""^(\s*\d+)\\\.(\s+)""")
        val hrRegex = Regex("""^(\s*)(?:\\[-*_]){3,}\s*$""")
        var inFence = false
        val out = ArrayList<String>()
        for (line in raw.replace("\r\n", "\n").split('\n')) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence
                out += line
                continue
            }
            if (inFence) {
                out += line
                continue
            }
            var cur = line
            if (hrRegex.matches(cur)) {
                cur = cur.replace("\\-", "-").replace("\\*", "*").replace("\\_", "_")
            } else {
                cur = headingPrefixRegex.replace(cur) { m ->
                    val indent = m.groupValues[1]
                    val hashes = m.groupValues[2].replace("\\#", "#")
                    val sp = m.groupValues[3].ifEmpty { " " }
                    "$indent$hashes$sp"
                }
                cur = listPrefixRegex.replace(cur, "$1$2$3")
                cur = orderedPrefixRegex.replace(cur, "$1.$2")
                cur = cur
                    .replace("\\*\\*", "**")
                    .replace("\\[", "[")
                    .replace("\\]", "]")
                    .replace("\\|", "|")
            }
            out += cur
        }
        return out.joinToString("\n").trim()
    }

    private fun createOrUpdateRemoteDoc(
        session: McpSession,
        existingFileId: String?,
        title: String,
        bodyMarkdown: String,
        spaceKey: String,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val cleanMd = bodyMarkdown.trim().ifBlank { cleanTitle }

        if (!existingFileId.isNullOrBlank()) {
            val editTool = pickTool(
                session.tools,
                listOf("update_file_content", "write_file", "update_doc", "edit_doc", "write_doc", "append_doc"),
            ) { t ->
                val n = t.name.lowercase()
                (n.contains("update") || n.contains("edit") || n.contains("write") || n.contains("append")) &&
                    (n.contains("doc") || n.contains("file") || n.contains("content"))
            }
            if (editTool != null) {
                val args = JSONObject()
                when {
                    "file_id" in editTool.paramKeys -> args.put("file_id", existingFileId)
                    "fileId" in editTool.paramKeys -> args.put("fileId", existingFileId)
                    "file_token" in editTool.paramKeys -> args.put("file_token", existingFileId)
                    "doc_id" in editTool.paramKeys -> args.put("doc_id", existingFileId)
                    else -> args.put("file_id", existingFileId)
                }
                when {
                    "markdown" in editTool.paramKeys -> args.put("markdown", cleanMd)
                    "content" in editTool.paramKeys -> args.put("content", cleanMd)
                    "text" in editTool.paramKeys -> args.put("text", cleanMd)
                    else -> args.put("content", cleanMd)
                }
                if (runCatching { session.call(editTool.name, args) }.isSuccess) {
                    return existingFileId
                }
            }
        }

        val createTool = pickTool(
            session.tools,
            listOf(
                "create_file_with_content",
                "create_doc_by_markdown",
                "create_otl",
                "create_doc",
                "create_document",
                "create_file",
                "kdocs_create_doc",
                "new_doc",
            ),
        ) { t ->
            val n = t.name.lowercase()
            (n.contains("create") || n.contains("new")) &&
                (n.contains("doc") || n.contains("file") || n.contains("otl") || n.contains("markdown") || n.contains("note"))
        } ?: error("金山文档 MCP 未发现创建在线文档工具（已发现工具：${session.tools.keys.take(12).joinToString(", ")}）")

        val args = JSONObject()
        val pKeys = createTool.paramKeys
        when {
            "name" in pKeys -> args.put("name", cleanTitle)
            "title" in pKeys -> args.put("title", cleanTitle)
            "file_name" in pKeys -> args.put("file_name", cleanTitle)
            else -> args.put("name", cleanTitle)
        }
        when {
            "content" in pKeys -> args.put("content", cleanMd)
            "markdown" in pKeys -> args.put("markdown", cleanMd)
            "text" in pKeys -> args.put("text", cleanMd)
            "body" in pKeys -> args.put("body", cleanMd)
            else -> args.put("content", cleanMd)
        }
        if ("file_extension" in pKeys) args.put("file_extension", "otl")
        val normSpace = normalizeSpaceKey(spaceKey)
        val targetParent = if (normSpace != ALL_DOCS_SENTINEL && normSpace != ROOT_FOLDER_SENTINEL) normSpace else "0"
        when {
            "parent_id" in pKeys -> args.put("parent_id", targetParent)
            "folder_id" in pKeys && targetParent != "0" -> args.put("folder_id", targetParent)
            "dir_id" in pKeys && targetParent != "0" -> args.put("dir_id", targetParent)
        }

        val resp = session.call(createTool.name, args)
        val dataObj = resp.optJSONObject("data") ?: resp
        val returnedId = dataObj.optString("file_id")
            .ifBlank { dataObj.optString("file_token") }
            .ifBlank { dataObj.optString("link_id") }
            .ifBlank { dataObj.optString("doc_id") }
            .ifBlank { dataObj.optString("id") }
            .trim()
        return returnedId.ifBlank { existingFileId?.takeIf { it.isNotBlank() } ?: "kdocs_${System.currentTimeMillis()}" }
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
            require(cfg.isConfigured()) { "请先在金山文档页面配置并验证 MCP Token" }

            val endpoint = cfg.resolvedOrigin()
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

            withMcpSession(endpoint, cfg.accessToken) { session ->
                // 阶段 A：拉取（金山文档在线文档 → 想记）
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.06f, "正在拉取金山文档「${rule.remoteSpaceName.ifBlank { "全部在线文档" }}」…")
                    val remoteDocs = listRemoteOnlineDocs(session, spaceKey, onProgress)
                    remoteDocs.forEach { d ->
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.fileToken, d.name, "")
                    }
                    remoteCandidatesLoaded = true

                    remoteDocs.forEachIndexed { idx, item ->
                        val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteDocs.size.coerceAtLeast(1))
                        onProgress(ratio, "正在导入金山在线文档 (${idx + 1}/${remoteDocs.size})：${item.name.take(18)}")

                        val existing = byRemote[item.fileToken]
                        val existingLocalNote = existing?.let { localById[it.localNoteId] }
                        if (existing != null && existingLocalNote != null &&
                            item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                        ) {
                            skipped += 1
                            return@forEachIndexed
                        }

                        val rawMd = readRemoteDocMarkdown(context, session, item, cleanToken(cfg.accessToken)).trim()
                        val title = item.name.substringBeforeLast('.', item.name).trim().ifBlank { "金山在线文档" }
                        if (title.isBlank() && rawMd.isBlank()) {
                            skipped += 1
                            return@forEachIndexed
                        }
                        val body = SyncImageResolver.localizeRemoteImages(
                            context = context,
                            markdown = rawMd.ifBlank { title },
                            httpClient = httpClient,
                            extraHeaders = mapOf("Referer" to "https://www.kdocs.cn/"),
                            authHostHint = "wps.cn",
                            bearerToken = cleanToken(cfg.accessToken),
                        )
                        val rHash = contentHash(title, body)

                        if (existing != null && existingLocalNote != null) {
                            val localMd = repository.loadContent(existingLocalNote)
                            val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash &&
                                existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || item.updatedAtMs >= existingLocalNote.updatedAt)) {
                                val updated = repository.saveMarkdown(existingLocalNote.id, title, body)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.fileToken] = newMap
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
                                remoteId = item.fileToken,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = dup.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[item.fileToken] = newMap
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
                            remoteId = item.fileToken,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.fileToken] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        localIndex.register(saved, body)
                        pulledNew += 1
                        delay(60L)
                    }
                }

                // 阶段 B：推送（想记 → 金山文档在线文档）
                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    if (!remoteCandidatesLoaded) {
                        runCatching { listRemoteOnlineDocs(session, spaceKey) }
                            .getOrDefault(emptyList())
                            .forEach { d ->
                                remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.fileToken, d.name, "")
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
                    onProgress(0.64f, "正在将卡片盒「${box.name}」推送至金山文档（共 ${filteredLocals.size} 条）…")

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
                        val remoteId = createOrUpdateRemoteDoc(
                            session = session,
                            existingFileId = existing?.remoteId,
                            title = title,
                            bodyMarkdown = pushMd,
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
                        onProgress(ratio, "正在推送至金山文档 (${idx + 1}/${filteredLocals.size})")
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
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 金山文档」中配置 MCP Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val baseMd = bodyMarkdown.ifBlank { note.body }.trim()
            val missingTags = tags.map { it.trim().trimStart('#') }.filter { it.isNotBlank() && !baseMd.contains("#$it") }
            val md = if (missingTags.isNotEmpty()) {
                val tagLine = missingTags.joinToString(" ") { "#$it" }
                if (baseMd.isBlank()) tagLine else "$baseMd\n\n$tagLine"
            } else {
                baseMd
            }
            val (pushMd, _, _) = SyncImageResolver.prepareMarkdownForRemotePush(context, md)
            withMcpSession(cfg.resolvedOrigin(), cfg.accessToken) { session ->
                createOrUpdateRemoteDoc(
                    session = session,
                    existingFileId = null,
                    title = title,
                    bodyMarkdown = pushMd,
                    spaceKey = targetFolderId,
                )
            }
        }
    }
}
