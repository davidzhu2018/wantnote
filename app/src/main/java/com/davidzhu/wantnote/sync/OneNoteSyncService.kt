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
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.41.7：OneNote（Microsoft Graph API v1.0）双向同步服务。
 *
 * 官方 API 文档：https://learn.microsoft.com/zh-cn/graph/integrate-with-onenote
 * - 根地址：`https://graph.microsoft.com/v1.0/me/onenote`
 * - 认证请求头：`Authorization: Bearer <access_token>`（需 Notes.ReadWrite / Notes.Create 委托权限）
 * - 分区列表：`GET /v1.0/me/onenote/sections?$expand=parentNotebook($select=displayName)&$top=100`
 * - 页面列表：`GET /v1.0/me/onenote/pages?$top=50` 或 `GET /v1.0/me/onenote/sections/{id}/pages?$top=50`
 * - 读取正文：`GET /v1.0/me/onenote/pages/{id}/content`（HTML/XHTML → Markdown）
 * - 新建页面：`POST /v1.0/me/onenote/sections/{id}/pages`（Markdown → XHTML）
 * - 更新页面：`PATCH /v1.0/me/onenote/pages/{id}/content`
 */
data class OneNoteSectionItem(
    val id: String,
    val displayName: String,
    val notebookName: String = "",
) {
    fun fullLabel(): String = if (notebookName.isNotBlank()) "$notebookName / $displayName" else displayName
}

data class OneNotePageItem(
    val id: String,
    val title: String,
    val contentUrl: String = "",
    val sectionId: String = "",
    val updatedAtMs: Long = 0L,
)

data class OneNoteConfig(
    val graphOrigin: String = DEFAULT_GRAPH_ORIGIN,
    val accessToken: String = "",
    val accountLabel: String = "",
    val cachedSections: List<OneNoteSectionItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String = graphOrigin.trim().trimEnd('/').ifBlank { DEFAULT_GRAPH_ORIGIN }

    fun isConfigured(): Boolean = accessToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_GRAPH_ORIGIN = "https://graph.microsoft.com"
        const val DOCS_URL = "https://learn.microsoft.com/zh-cn/graph/integrate-with-onenote"
        const val GRAPH_EXPLORER_URL = "https://developer.microsoft.com/zh-cn/graph/graph-explorer"
        const val AZURE_APP_URL = "https://portal.azure.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade"
    }
}

object OneNoteConfigStore {
    private const val PREF_NAME = "wantnote_onenote_prefs"
    private const val KEY_TOKEN_ENC = "onenote_token_enc"
    private const val KEY_META_JSON = "onenote_meta_json"
    private const val KEY_ALIAS = "wantnote_onenote_aes_v1"

    private val _state = MutableStateFlow(OneNoteConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<OneNoteConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): OneNoteConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: OneNoteConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.accessToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, OneNoteConfig())
    }

    internal fun toMetaJson(config: OneNoteConfig): String = JSONObject().apply {
        put("graphOrigin", config.resolvedOrigin())
        put("accountLabel", config.accountLabel)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedSections", JSONArray().apply {
            config.cachedSections.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id)
                    put("displayName", s.displayName)
                    put("notebookName", s.notebookName)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, accessToken: String): OneNoteConfig {
        if (raw.isBlank()) return OneNoteConfig(accessToken = accessToken)
        return runCatching {
            val o = JSONObject(raw)
            val sections = ArrayList<OneNoteSectionItem>()
            o.optJSONArray("cachedSections")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("displayName").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        sections += OneNoteSectionItem(
                            id = id,
                            displayName = name,
                            notebookName = item.optString("notebookName").trim(),
                        )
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
            OneNoteConfig(
                graphOrigin = o.optString("graphOrigin", OneNoteConfig.DEFAULT_GRAPH_ORIGIN)
                    .trim()
                    .ifBlank { OneNoteConfig.DEFAULT_GRAPH_ORIGIN },
                accessToken = accessToken,
                accountLabel = o.optString("accountLabel").trim(),
                cachedSections = sections.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { OneNoteConfig(accessToken = accessToken) }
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

object OneNoteSyncService {
    const val ALL_SECTIONS_SENTINEL = "__ALL__"
    private val JSON_MT = "application/json; charset=utf-8".toMediaType()
    private val XHTML_MT = "text/html; charset=utf-8".toMediaType()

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

    internal fun normalizeSpaceKey(rawSpaceId: String?): String {
        val raw = rawSpaceId?.trim().orEmpty()
        return when {
            raw.isEmpty() ||
                raw.equals(ALL_SECTIONS_SENTINEL, ignoreCase = true) ||
                raw.equals("ALL", ignoreCase = true) ||
                raw.equals("DEFAULT", ignoreCase = true) ||
                raw.equals("__DEFAULT__", ignoreCase = true) -> ALL_SECTIONS_SENTINEL
            else -> raw
        }
    }

    fun availableSpaceOptions(cfg: OneNoteConfig): List<Pair<String, String>> {
        val list = mutableListOf(ALL_SECTIONS_SENTINEL to "全部分区")
        cfg.cachedSections.forEach { s -> list += s.id to s.fullLabel() }
        return list.distinctBy { it.first }
    }

    private fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun parseIsoTimeMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val d = sdf.parse(raw.trim().replace(Regex("\\.\\d{4,}Z$"), "Z"))
                if (d != null) return d.time
            }
        }
        return 0L
    }

    private fun decodeHtmlEntities(input: String): String {
        var s = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
        s = Regex("&#(\\d+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        s = Regex("&#x([0-9a-fA-F]+);").replace(s) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        return s
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /**
     * 将 OneNote 页面 HTML/XHTML 转换为想记 Markdown。
     */
    internal fun oneNoteHtmlToMarkdown(html: String): String {
        if (html.isBlank()) return ""
        val bodyMatch = Regex("<body[^>]*>([\\s\\S]*?)</body>", RegexOption.IGNORE_CASE).find(html)
        var s = bodyMatch?.groupValues?.get(1) ?: html

        // 移除 script / style
        s = s.replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")

        // 代码块
        s = Regex("<pre[^>]*>([\\s\\S]*?)</pre>", RegexOption.IGNORE_CASE).replace(s) { m ->
            val inner = decodeHtmlEntities(m.groupValues[1].replace(Regex("<[^>]+>"), "")).trim()
            "\n```\n$inner\n```\n"
        }

        // 标题 h1..h6
        for (level in 1..6) {
            val prefix = "#".repeat(level)
            s = Regex("<h$level[^>]*>([\\s\\S]*?)</h$level>", RegexOption.IGNORE_CASE).replace(s) { m ->
                val txt = decodeHtmlEntities(m.groupValues[1].replace(Regex("<[^>]+>"), "")).trim()
                if (txt.isBlank()) "" else "\n$prefix $txt\n"
            }
        }

        // OneNote 待办标记 data-tag="to-do" / "to-do:completed"
        s = Regex("<p[^>]*data-tag=\"[^\"]*to-do:completed[^\"]*\"[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)
            .replace(s) { m -> "\n- [x] ${m.groupValues[1].trim()}\n" }
        s = Regex("<p[^>]*data-tag=\"[^\"]*to-do[^\"]*\"[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)
            .replace(s) { m -> "\n- [ ] ${m.groupValues[1].trim()}\n" }

        // 图片与链接
        s = Regex("<img[^>]*src=\"([^\"]+)\"[^>]*>", RegexOption.IGNORE_CASE).replace(s) { m ->
            val src = decodeHtmlEntities(m.groupValues[1]).trim()
            val alt = Regex("alt=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(m.value)?.groupValues?.get(1).orEmpty()
            if (src.startsWith("http://") || src.startsWith("https://")) "![$alt]($src)" else ""
        }
        s = Regex("<a[^>]*href=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE).replace(s) { m ->
            val href = decodeHtmlEntities(m.groupValues[1]).trim()
            val label = decodeHtmlEntities(m.groupValues[2].replace(Regex("<[^>]+>"), "")).trim().ifBlank { href }
            "[$label]($href)"
        }

        // 表格
        s = Regex("<table[^>]*>([\\s\\S]*?)</table>", RegexOption.IGNORE_CASE).replace(s) { tableMatch ->
            val rows = Regex("<tr[^>]*>([\\s\\S]*?)</tr>", RegexOption.IGNORE_CASE)
                .findAll(tableMatch.groupValues[1])
                .map { rowMatch ->
                    Regex("<t[hd][^>]*>([\\s\\S]*?)</t[hd]>", RegexOption.IGNORE_CASE)
                        .findAll(rowMatch.groupValues[1])
                        .map { cell ->
                            decodeHtmlEntities(cell.groupValues[1].replace(Regex("<[^>]+>"), " "))
                                .replace(Regex("\\s+"), " ")
                                .trim()
                        }
                        .toList()
                }
                .filter { it.isNotEmpty() }
                .toList()
            if (rows.isEmpty()) return@replace ""
            val colCount = rows.maxOf { it.size }.coerceAtLeast(1)
            buildString {
                append("\n")
                rows.forEachIndexed { idx, row ->
                    val padded = (0 until colCount).map { row.getOrElse(it) { "" } }
                    append("| ").append(padded.joinToString(" | ")).append(" |\n")
                    if (idx == 0) {
                        append("| ").append((0 until colCount).joinToString(" | ") { "---" }).append(" |\n")
                    }
                }
                append("\n")
            }
        }

        // 列表与引用
        s = Regex("<blockquote[^>]*>([\\s\\S]*?)</blockquote>", RegexOption.IGNORE_CASE).replace(s) { m ->
            val inner = decodeHtmlEntities(m.groupValues[1].replace(Regex("<[^>]+>"), "")).trim()
            "\n" + inner.lines().joinToString("\n") { "> $it" } + "\n"
        }
        s = Regex("<li[^>]*>([\\s\\S]*?)</li>", RegexOption.IGNORE_CASE).replace(s) { m ->
            "\n- ${m.groupValues[1].trim()}"
        }

        // 行内样式
        s = Regex("<(strong|b)[^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE).replace(s) { m ->
            "**${m.groupValues[2].trim()}**"
        }
        s = Regex("<(em|i)[^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE).replace(s) { m ->
            "*${m.groupValues[2].trim()}*"
        }
        s = Regex("<(del|s|strike)[^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE).replace(s) { m ->
            "~~${m.groupValues[2].trim()}~~"
        }
        s = Regex("<code[^>]*>([\\s\\S]*?)</code>", RegexOption.IGNORE_CASE).replace(s) { m ->
            "`${decodeHtmlEntities(m.groupValues[1]).trim()}`"
        }

        // 换行与段落
        s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(Regex("</(p|div|ul|ol|section|article)>", RegexOption.IGNORE_CASE), "\n\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = decodeHtmlEntities(s)

        return s.lines()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun renderInlineMarkdownToHtml(text: String): String {
        var out = escapeXml(text)
        out = Regex("!\\[([^\\]]*)]\\((https?://[^)\\s]+)\\)").replace(out) { m ->
            "<img src=\"${m.groupValues[2]}\" alt=\"${m.groupValues[1]}\" />"
        }
        out = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)").replace(out) { m ->
            "<a href=\"${m.groupValues[2]}\">${m.groupValues[1]}</a>"
        }
        out = Regex("`([^`]+)`").replace(out) { m -> "<code>${m.groupValues[1]}</code>" }
        out = Regex("\\*\\*([^*]+)\\*\\*").replace(out) { m -> "<strong>${m.groupValues[1]}</strong>" }
        out = Regex("~~([^~]+)~~").replace(out) { m -> "<del>${m.groupValues[1]}</del>" }
        out = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)").replace(out) { m -> "<em>${m.groupValues[1]}</em>" }
        return out
    }

    /**
     * 将想记 Markdown 转换为 OneNote Graph API 可接受的规范 XHTML 页面。
     */
    internal fun markdownToOneNoteXhtml(title: String, markdown: String, createdIso: String? = null): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val bodyHtml = markdownToOneNoteBodyFragment(markdown)
        val created = createdIso ?: SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        return buildString {
            append("<!DOCTYPE html>\n<html>\n<head>\n")
            append("<title>").append(escapeXml(cleanTitle)).append("</title>\n")
            append("<meta name=\"created\" content=\"").append(escapeXml(created)).append("\" />\n")
            append("</head>\n<body>\n")
            append(bodyHtml)
            append("\n</body>\n</html>")
        }
    }

    internal fun markdownToOneNoteBodyFragment(markdown: String): String {
        val lines = markdown.replace("\r\n", "\n").lines()
        val sb = StringBuilder()
        var inCode = false
        val codeBuf = StringBuilder()
        var inUl = false

        fun closeUl() {
            if (inUl) {
                sb.append("</ul>\n")
                inUl = false
            }
        }

        for (raw in lines) {
            val trimmed = raw.trim()
            if (trimmed.startsWith("```")) {
                closeUl()
                if (!inCode) {
                    inCode = true
                    codeBuf.setLength(0)
                } else {
                    inCode = false
                    sb.append("<pre>").append(escapeXml(codeBuf.toString().trimEnd())).append("</pre>\n")
                }
                continue
            }
            if (inCode) {
                codeBuf.append(raw).append('\n')
                continue
            }
            if (trimmed.isEmpty()) {
                closeUl()
                continue
            }
            val heading = Regex("^(#{1,6})\\s+(.+)$").matchEntire(trimmed)
            if (heading != null) {
                closeUl()
                val lvl = heading.groupValues[1].length.coerceIn(1, 6)
                sb.append("<h$lvl>").append(renderInlineMarkdownToHtml(heading.groupValues[2])).append("</h$lvl>\n")
                continue
            }
            val todoDone = Regex("^[-*+]\\s+\\[[xX]]\\s+(.*)$").matchEntire(trimmed)
            if (todoDone != null) {
                closeUl()
                sb.append("<p data-tag=\"to-do:completed\">")
                    .append(renderInlineMarkdownToHtml(todoDone.groupValues[1]))
                    .append("</p>\n")
                continue
            }
            val todoOpen = Regex("^[-*+]\\s+\\[\\s]\\s+(.*)$").matchEntire(trimmed)
            if (todoOpen != null) {
                closeUl()
                sb.append("<p data-tag=\"to-do\">")
                    .append(renderInlineMarkdownToHtml(todoOpen.groupValues[1]))
                    .append("</p>\n")
                continue
            }
            val bullet = Regex("^[-*+]\\s+(.+)$").matchEntire(trimmed)
            if (bullet != null) {
                if (!inUl) {
                    sb.append("<ul>\n")
                    inUl = true
                }
                sb.append("<li>").append(renderInlineMarkdownToHtml(bullet.groupValues[1])).append("</li>\n")
                continue
            }
            val quote = Regex("^>\\s?(.*)$").matchEntire(trimmed)
            if (quote != null) {
                closeUl()
                sb.append("<blockquote><p>").append(renderInlineMarkdownToHtml(quote.groupValues[1])).append("</p></blockquote>\n")
                continue
            }
            closeUl()
            sb.append("<p>").append(renderInlineMarkdownToHtml(trimmed)).append("</p>\n")
        }
        closeUl()
        if (inCode && codeBuf.isNotEmpty()) {
            sb.append("<pre>").append(escapeXml(codeBuf.toString().trimEnd())).append("</pre>\n")
        }
        return sb.toString().ifBlank { "<p></p>" }
    }

    private fun extractGraphError(body: String, code: Int): String {
        val msg = runCatching {
            val err = JSONObject(body).optJSONObject("error")
            err?.optString("message")?.trim().orEmpty()
        }.getOrDefault("")
        return when {
            code == 401 -> "Access Token 无效或已过期（HTTP 401），请重新获取 Microsoft Graph 令牌"
            code == 403 -> "权限不足（HTTP 403），请确认令牌包含 Notes.ReadWrite 权限"
            msg.isNotBlank() -> "OneNote 接口错误（HTTP $code）：$msg"
            else -> "OneNote 请求失败（HTTP $code）"
        }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error(extractGraphError(raw, resp.code))
            return JSONObject(raw.ifBlank { "{}" })
        }
    }

    private fun getText(url: String, token: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error(extractGraphError(raw, resp.code))
            return raw
        }
    }

    private fun fetchSectionsInternal(origin: String, token: String): List<OneNoteSectionItem> {
        val url = "$origin/v1.0/me/onenote/sections?\$expand=parentNotebook(\$select=displayName)&\$top=100"
        val json = runCatching { getJson(url, token) }
            .getOrElse { getJson("$origin/v1.0/me/onenote/sections?\$top=100", token) }
        val arr = json.optJSONArray("value") ?: JSONArray()
        val list = ArrayList<OneNoteSectionItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val name = o.optString("displayName").trim()
            val nb = o.optJSONObject("parentNotebook")?.optString("displayName")?.trim().orEmpty()
            if (id.isNotBlank() && name.isNotBlank()) {
                list += OneNoteSectionItem(id = id, displayName = name, notebookName = nb)
            }
        }
        return list.distinctBy { it.id }
    }

    suspend fun verifyAndFetchSections(
        context: Context,
        rawToken: String,
        origin: String = OneNoteConfig.DEFAULT_GRAPH_ORIGIN,
    ): Result<List<OneNoteSectionItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val token = cleanToken(rawToken)
            require(token.isNotBlank()) { "请先填写 Microsoft Graph Access Token" }
            val resolvedOrigin = origin.trim().trimEnd('/').ifBlank { OneNoteConfig.DEFAULT_GRAPH_ORIGIN }
            val sections = fetchSectionsInternal(resolvedOrigin, token)
            val accountLabel = runCatching {
                val me = getJson("$resolvedOrigin/v1.0/me?\$select=displayName,userPrincipalName,mail", token)
                me.optString("displayName").trim()
                    .ifBlank { me.optString("mail").trim() }
                    .ifBlank { me.optString("userPrincipalName").trim() }
            }.getOrDefault("")
            val prev = OneNoteConfigStore.load(context)
            OneNoteConfigStore.save(
                context,
                prev.copy(
                    graphOrigin = resolvedOrigin,
                    accessToken = token,
                    accountLabel = accountLabel,
                    cachedSections = sections,
                ),
            )
            sections
        }
    }

    private fun listRemotePages(
        origin: String,
        token: String,
        spaceKey: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<OneNotePageItem> {
        val norm = normalizeSpaceKey(spaceKey)
        var nextUrl: String? = if (norm == ALL_SECTIONS_SENTINEL) {
            "$origin/v1.0/me/onenote/pages?\$top=50&\$orderby=lastModifiedDateTime%20desc"
        } else {
            "$origin/v1.0/me/onenote/sections/$norm/pages?\$top=50&\$orderby=lastModifiedDateTime%20desc"
        }
        val out = LinkedHashMap<String, OneNotePageItem>()
        var pageNum = 0
        while (!nextUrl.isNullOrBlank() && pageNum < 15) {
            pageNum += 1
            onProgress(
                (0.06f + 0.14f * (pageNum / 15f)).coerceAtMost(0.20f),
                "正在拉取 OneNote 页面列表（第 $pageNum 页，已发现 ${out.size} 篇）…",
            )
            val root = getJson(nextUrl, token)
            val arr = root.optJSONArray("value") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isBlank()) continue
                val title = o.optString("title").trim().ifBlank { "OneNote 页面" }
                val contentUrl = o.optString("contentUrl").trim()
                    .ifBlank { "$origin/v1.0/me/onenote/pages/$id/content" }
                val secId = o.optJSONObject("parentSection")?.optString("id")?.trim().orEmpty()
                val updatedMs = parseIsoTimeMs(o.optString("lastModifiedDateTime"))
                    .takeIf { it > 0L }
                    ?: parseIsoTimeMs(o.optString("createdDateTime"))
                out[id] = OneNotePageItem(
                    id = id,
                    title = title,
                    contentUrl = contentUrl,
                    sectionId = secId,
                    updatedAtMs = updatedMs,
                )
            }
            nextUrl = root.optString("@odata.nextLink").trim().ifBlank { null }
        }
        return out.values.toList()
    }

    private fun pushOrUpdatePage(
        origin: String,
        token: String,
        existingPageId: String?,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceKey: String,
        cachedSections: List<OneNoteSectionItem>,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val finalMd = buildString {
            append(bodyMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
            val missingTags = cleanTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
            if (missingTags.isNotEmpty()) {
                append("\n\n").append(missingTags.joinToString(" ") { "#$it" })
            }
        }

        if (!existingPageId.isNullOrBlank()) {
            val fragment = markdownToOneNoteBodyFragment(finalMd)
            val patchArr = JSONArray().put(
                JSONObject().apply {
                    put("target", "body")
                    put("action", "replace")
                    put("content", fragment)
                },
            )
            val patchReq = Request.Builder()
                .url("$origin/v1.0/me/onenote/pages/$existingPageId/content")
                .header("Authorization", "Bearer $token")
                .patch(patchArr.toString().toRequestBody(JSON_MT))
                .build()
            val updatedOk = runCatching {
                httpClient.newCall(patchReq).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (updatedOk) return existingPageId
        }

        val normSpace = normalizeSpaceKey(spaceKey)
        val targetSectionId = if (normSpace != ALL_SECTIONS_SENTINEL) {
            normSpace
        } else {
            cachedSections.firstOrNull()?.id
        }
        val createUrl = if (!targetSectionId.isNullOrBlank()) {
            "$origin/v1.0/me/onenote/sections/$targetSectionId/pages"
        } else {
            "$origin/v1.0/me/onenote/pages"
        }
        val xhtml = markdownToOneNoteXhtml(cleanTitle, finalMd)
        val postReq = Request.Builder()
            .url(createUrl)
            .header("Authorization", "Bearer $token")
            .post(xhtml.toRequestBody(XHTML_MT))
            .build()
        httpClient.newCall(postReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error(extractGraphError(raw, resp.code))
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            return obj?.optString("id")?.trim()?.ifBlank { null } ?: "onenote_${System.currentTimeMillis()}"
        }
    }

    suspend fun manualPullFromSection(
        context: Context,
        repository: NoteRepository,
        sectionId: String,
        sectionName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$sectionName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = normalizeSpaceKey(sectionId),
            remoteSpaceName = sectionName.ifBlank { "全部分区" },
            localBoxName = targetBoxName.ifBlank { "OneNote" },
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
            val cfg = OneNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在 OneNote 页面配置并验证 Microsoft Graph Access Token" }

            val origin = cfg.resolvedOrigin()
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "OneNote" }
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

            // 阶段 A：拉取（OneNote → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.05f, "正在拉取 OneNote「${rule.remoteSpaceName.ifBlank { "全部分区" }}」页面…")
                val remotePages = listRemotePages(origin, cfg.accessToken, spaceKey, onProgress)
                remotePages.forEachIndexed { idx, page ->
                    val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remotePages.size.coerceAtLeast(1))
                    onProgress(ratio, "正在导入 OneNote 页面 (${idx + 1}/${remotePages.size})：${page.title.take(18)}")

                    val existing = byRemote[page.id]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null &&
                        page.updatedAtMs > 0L && page.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                    ) {
                        remoteCandidates += SyncDeduplicator.RemoteDocCandidate(page.id, page.title, "")
                        skipped += 1
                        return@forEachIndexed
                    }

                    val html = runCatching { getText(page.contentUrl, cfg.accessToken) }.getOrDefault("")
                    val body = oneNoteHtmlToMarkdown(html)
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(page.id, page.title, body)
                    if (page.title.isBlank() && body.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(page.title, body)

                    if (existing != null && existingLocalNote != null) {
                        val localMd = repository.loadContent(existingLocalNote)
                        val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                        val remoteChanged = rHash != existing.contentHash
                        val localChanged = lHash != existing.contentHash &&
                            existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                        if (remoteChanged && (!localChanged || page.updatedAtMs >= existingLocalNote.updatedAt)) {
                            val updated = repository.saveMarkdown(existingLocalNote.id, page.title, body)
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = page.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                contentHash = rHash,
                            )
                            byRemote[page.id] = newMap
                            byLocal[existingLocalNote.id] = newMap
                            if (updated != null) localById[existingLocalNote.id] = updated
                            pulledUpdated += 1
                        } else {
                            skipped += 1
                        }
                        return@forEachIndexed
                    }

                    val dup = localIndex.findDuplicate(
                        title = page.title,
                        body = body,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = page.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = page.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[page.id] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, page.title, body) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = page.id,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = page.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[page.id] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
                remoteCandidatesLoaded = true
            }

            // 阶段 B：推送（想记 → OneNote）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemotePages(origin, cfg.accessToken, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { p ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(p.id, p.title, "")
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
                onProgress(0.64f, "正在将卡片盒「${box.name}」推送至 OneNote（共 ${filteredLocals.size} 条）…")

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
                    val remoteId = pushOrUpdatePage(
                        origin = origin,
                        token = cfg.accessToken,
                        existingPageId = existing?.remoteId,
                        title = title,
                        bodyMarkdown = md,
                        tags = tags,
                        spaceKey = spaceKey,
                        cachedSections = cfg.cachedSections,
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
                    delay(100L)

                    val ratio = 0.66f + 0.32f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至 OneNote (${idx + 1}/${filteredLocals.size})")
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

            OneNoteConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("OneNote 同步"))
            report
        }
    }

    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
        targetSectionId: String = ALL_SECTIONS_SENTINEL,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = OneNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → OneNote」中配置 Access Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            pushOrUpdatePage(
                origin = cfg.resolvedOrigin(),
                token = cfg.accessToken,
                existingPageId = null,
                title = title,
                bodyMarkdown = md,
                tags = tags,
                spaceKey = targetSectionId,
                cachedSections = cfg.cachedSections,
            )
        }
    }
}
