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
import java.nio.charset.StandardCharsets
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

data class NotionRootPageInfo(
    val id: String,
    val title: String,
    val url: String = "",
)

data class NotionConfig(
    val token: String = "",
    val rootPageId: String = "",
    val rootPageTitle: String = "",
    val rootPageUrl: String = "",
    val boxPageIds: Map<String, String> = emptyMap(),
    val boxDatabaseIds: Map<String, String> = emptyMap(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = token.trim().isNotBlank() && rootPageId.trim().isNotBlank()
}

data class NotionSyncReport(
    val boxesSynced: Int = 0,
    val createdNotes: Int = 0,
    val updatedNotes: Int = 0,
    val skippedNotes: Int = 0,
    val failedNotes: Int = 0,
    val lastError: String = "",
) {
    fun summary(): String = buildString {
        append("Notion 同步完成：卡片盒 $boxesSynced 个，新增 $createdNotes 篇，更新 $updatedNotes 篇")
        if (skippedNotes > 0) append("，跳过 $skippedNotes 篇")
        if (failedNotes > 0) append("，失败 $failedNotes 篇")
    }
}

/**
 * 0.38.8：Notion 同步配置与 Integration Token 加密存储（Android Keystore AES-256-GCM）。
 */
object NotionConfigStore {
    private const val PREF_NAME = "wantnote_notion_prefs"
    private const val KEY_TOKEN_ENC = "notion_token_enc"
    private const val KEY_META_JSON = "notion_meta_json"
    private const val KEY_ALIAS = "wantnote_notion_token_aes"

    private val _state = MutableStateFlow<NotionConfig?>(null)

    fun observe(context: Context): StateFlow<NotionConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<NotionConfig>
    }

    fun load(context: Context): NotionConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptToken(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: NotionConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val encToken = if (config.token.isBlank()) "" else encryptToken(config.token.trim())
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encToken)
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config.copy(token = config.token.trim())
    }

    fun clear(context: Context) {
        save(context, NotionConfig())
    }

    internal fun toMetaJson(config: NotionConfig): String = JSONObject().apply {
        put("rootPageId", config.rootPageId)
        put("rootPageTitle", config.rootPageTitle)
        put("rootPageUrl", config.rootPageUrl)
        put("lastSyncAt", config.lastSyncAt)
        put("boxPageIds", JSONObject().apply { config.boxPageIds.forEach { (k, v) -> put(k, v) } })
        put("boxDatabaseIds", JSONObject().apply { config.boxDatabaseIds.forEach { (k, v) -> put(k, v) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, token: String): NotionConfig {
        if (raw.isBlank()) return NotionConfig(token = token)
        return runCatching {
            val o = JSONObject(raw)
            val boxPages = LinkedHashMap<String, String>()
            o.optJSONObject("boxPageIds")?.let { bp ->
                val it = bp.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = bp.optString(k).trim()
                    if (v.isNotEmpty()) boxPages[k] = v
                }
            }
            val boxDbs = LinkedHashMap<String, String>()
            o.optJSONObject("boxDatabaseIds")?.let { bd ->
                val it = bd.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = bd.optString(k).trim()
                    if (v.isNotEmpty()) boxDbs[k] = v
                }
            }
            val mappings = mutableListOf<ExternalNoteMapping>()
            o.optJSONArray("mappings")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(ExternalNoteMapping::fromJsonObj)?.let { mappings += it }
                }
            }
            NotionConfig(
                token = token,
                rootPageId = o.optString("rootPageId").trim(),
                rootPageTitle = o.optString("rootPageTitle").trim(),
                rootPageUrl = o.optString("rootPageUrl").trim(),
                boxPageIds = boxPages,
                boxDatabaseIds = boxDbs,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { NotionConfig(token = token) }
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            gen.init(spec)
            gen.generateKey()
        }
    }.getOrNull()

    private fun encryptToken(plain: String): String {
        val key = getOrCreateKey()
        if (key != null) {
            runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
                val combined = ByteArray(iv.size + encrypted.size)
                System.arraycopy(iv, 0, combined, 0, iv.size)
                System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
                return "v1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
            }
        }
        return "b64:" + Base64.encodeToString(plain.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
    }

    private fun decryptToken(stored: String): String {
        if (stored.isBlank()) return ""
        if (stored.startsWith("v1:")) {
            val key = getOrCreateKey() ?: return ""
            return runCatching {
                val combined = Base64.decode(stored.removePrefix("v1:"), Base64.NO_WRAP)
                val iv = combined.copyOfRange(0, 12)
                val body = combined.copyOfRange(12, combined.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(body), StandardCharsets.UTF_8)
            }.getOrDefault("")
        }
        if (stored.startsWith("b64:")) {
            return runCatching {
                String(Base64.decode(stored.removePrefix("b64:"), Base64.NO_WRAP), StandardCharsets.UTF_8)
            }.getOrDefault("")
        }
        return stored
    }
}

/**
 * 0.38.8：Notion 单向同步服务（想记 → Notion）。
 *
 * 层级架构：
 * - 顶层：用户指定的「想记总页面」（Root Page）
 * - 第二层：每个卡片盒在总页面下创建一个独立的子页面（Box Subpage）
 * - 第三层：每个卡片盒子页面内创建一个内联数据库（Inline Database），包含标题、标签、卡片盒、创建/更新时间与想记ID
 * - 第四层：该卡片盒下的每篇笔记同步为数据库中的一条页面记录（含 Markdown 转换的 Notion 内容块）
 */
object NotionSyncService {
    const val BASE_URL = "https://api.notion.com/v1"
    const val NOTION_VERSION = "2022-06-28"
    const val INTEGRATIONS_URL = "https://www.notion.so/profile/integrations"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val HEX32_REGEX = Regex("""([0-9a-fA-F]{8})-?([0-9a-fA-F]{4})-?([0-9a-fA-F]{4})-?([0-9a-fA-F]{4})-?([0-9a-fA-F]{12})""")

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 从 Notion 页面链接或原始 ID 中提取标准 UUID（8-4-4-4-12）。
     */
    internal fun extractNotionPageId(input: String): String? {
        val clean = input.trim()
        if (clean.isEmpty()) return null
        val withoutQuery = clean.substringBefore('?').substringBefore('#')
        val matches = HEX32_REGEX.findAll(withoutQuery).toList()
        val m = matches.lastOrNull() ?: return null
        return "${m.groupValues[1]}-${m.groupValues[2]}-${m.groupValues[3]}-${m.groupValues[4]}-${m.groupValues[5]}".lowercase(Locale.US)
    }

    internal fun contentHash(title: String, body: String, tags: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        val raw = "v2\n${title.trim()}\n---\n${tags.sorted().joinToString(",")}\n---\n${body.trim()}"
        return md.digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun formatIsoUtc(epochMs: Long): String {
        val ts = if (epochMs > 0L) epochMs else System.currentTimeMillis()
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(ts))
    }

    private fun richTextArray(text: String): JSONArray {
        val arr = JSONArray()
        val clean = text.take(1900)
        if (clean.isNotEmpty()) {
            arr.put(
                JSONObject().apply {
                    put("type", "text")
                    put("text", JSONObject().put("content", clean))
                },
            )
        }
        return arr
    }

    /**
     * 将 Markdown 正文转换为 Notion Block JSON 列表（自动拆分超长段落与代码块）。
     */
    internal fun markdownToNotionBlocks(markdown: String): List<JSONObject> {
        val blocks = mutableListOf<JSONObject>()
        val lines = markdown.replace("\r\n", "\n").split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                i += 1
                continue
            }
            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim().lowercase(Locale.US).ifBlank { "plain text" }
                val codeLines = mutableListOf<String>()
                i += 1
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines += lines[i]
                    i += 1
                }
                if (i < lines.size) i += 1
                val codeText = codeLines.joinToString("\n").ifBlank { " " }
                codeText.chunked(1850).forEach { chunk ->
                    blocks += JSONObject().apply {
                        put("object", "block")
                        put("type", "code")
                        put(
                            "code",
                            JSONObject()
                                .put("rich_text", richTextArray(chunk))
                                .put("language", normalizeNotionCodeLanguage(lang)),
                        )
                    }
                }
                continue
            }
            when {
                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    blocks += JSONObject().apply {
                        put("object", "block")
                        put("type", "divider")
                        put("divider", JSONObject())
                    }
                }
                trimmed.startsWith("### ") -> {
                    blocks += simpleTextBlock("heading_3", trimmed.removePrefix("### ").trim())
                }
                trimmed.startsWith("## ") -> {
                    blocks += simpleTextBlock("heading_2", trimmed.removePrefix("## ").trim())
                }
                trimmed.startsWith("# ") -> {
                    blocks += simpleTextBlock("heading_1", trimmed.removePrefix("# ").trim())
                }
                trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> {
                    blocks += todoBlock(trimmed.substring(6).trim(), checked = true)
                }
                trimmed.startsWith("- [ ] ") -> {
                    blocks += todoBlock(trimmed.substring(6).trim(), checked = false)
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    blocks += simpleTextBlock("bulleted_list_item", trimmed.substring(2).trim())
                }
                Regex("""^\d+\.\s+.*""").matches(trimmed) -> {
                    blocks += simpleTextBlock("numbered_list_item", trimmed.replaceFirst(Regex("""^\d+\.\s+"""), "").trim())
                }
                trimmed.startsWith("> ") -> {
                    blocks += simpleTextBlock("quote", trimmed.removePrefix("> ").trim())
                }
                else -> {
                    blocks += parseLineWithImages(trimmed)
                }
            }
            i += 1
        }
        return blocks
    }

    private val MD_LINKED_IMAGE_REGEX = Regex("""\[!\[([^\]]*)\]\(\s*<?(https?://[^\s)<>"]+)>?(?:\s+"[^"]*")?\s*\)\]\([^)]*\)""")
    private val MD_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(\s*<?(https?://[^\s)<>"]+)>?(?:\s+"[^"]*")?\s*\)""")
    private val HTML_IMG_REGEX = Regex("""<img\b[^>]*?\bsrc\s*=\s*["'](https?://[^"']+)["'][^>]*?>""", RegexOption.IGNORE_CASE)
    private val HTML_ALT_REGEX = Regex("""\balt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val BARE_IMAGE_URL_REGEX = Regex("""^https?://\S+\.(?:png|jpe?g|gif|webp|bmp|svg)(?:\?\S*)?$""", RegexOption.IGNORE_CASE)

    private fun normalizeExternalImageUrl(raw: String): String =
        raw.trim().replace(" ", "%20")

    private fun imageBlock(url: String, caption: String = ""): JSONObject {
        val cleanUrl = normalizeExternalImageUrl(url)
        val imageObj = JSONObject().apply {
            put("type", "external")
            put("external", JSONObject().put("url", cleanUrl))
            val cleanCap = caption.trim()
            if (cleanCap.isNotEmpty() && !cleanCap.equals("image", ignoreCase = true) && !cleanCap.equals("img", ignoreCase = true)) {
                put("caption", richTextArray(cleanCap))
            }
        }
        return JSONObject().apply {
            put("object", "block")
            put("type", "image")
            put("image", imageObj)
        }
    }

    /**
     * 0.38.9：解析行内或独占一行的 Markdown 图床链接 / HTML <img> / 裸图片链接，
     * 转换为 Notion 原生 external image block，其余文本保留为 paragraph block。
     */
    private fun parseLineWithImages(line: String): List<JSONObject> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (BARE_IMAGE_URL_REGEX.matches(trimmed)) {
            return listOf(imageBlock(trimmed))
        }

        data class ImgHit(val start: Int, val end: Int, val url: String, val alt: String)
        val hits = mutableListOf<ImgHit>()
        MD_LINKED_IMAGE_REGEX.findAll(trimmed).forEach { m ->
            hits += ImgHit(m.range.first, m.range.last + 1, m.groupValues[2], m.groupValues[1])
        }
        MD_IMAGE_REGEX.findAll(trimmed).forEach { m ->
            val overlap = hits.any { m.range.first < it.end && (m.range.last + 1) > it.start }
            if (!overlap) {
                hits += ImgHit(m.range.first, m.range.last + 1, m.groupValues[2], m.groupValues[1])
            }
        }
        HTML_IMG_REGEX.findAll(trimmed).forEach { m ->
            val overlap = hits.any { m.range.first < it.end && (m.range.last + 1) > it.start }
            if (!overlap) {
                val alt = HTML_ALT_REGEX.find(m.value)?.groupValues?.getOrNull(1).orEmpty()
                hits += ImgHit(m.range.first, m.range.last + 1, m.groupValues[1], alt)
            }
        }

        if (hits.isEmpty()) {
            return trimmed.chunked(1850).map { simpleTextBlock("paragraph", it) }
        }

        hits.sortBy { it.start }
        val out = mutableListOf<JSONObject>()
        var cursor = 0
        for (hit in hits) {
            if (hit.start > cursor) {
                val before = trimmed.substring(cursor, hit.start).trim()
                if (before.isNotEmpty()) {
                    before.chunked(1850).forEach { out += simpleTextBlock("paragraph", it) }
                }
            }
            out += imageBlock(hit.url, hit.alt)
            cursor = hit.end
        }
        if (cursor < trimmed.length) {
            val after = trimmed.substring(cursor).trim()
            if (after.isNotEmpty()) {
                after.chunked(1850).forEach { out += simpleTextBlock("paragraph", it) }
            }
        }
        return out
    }

    private fun simpleTextBlock(type: String, text: String): JSONObject = JSONObject().apply {
        put("object", "block")
        put("type", type)
        put(type, JSONObject().put("rich_text", richTextArray(text)))
    }

    private fun todoBlock(text: String, checked: Boolean): JSONObject = JSONObject().apply {
        put("object", "block")
        put("type", "to_do")
        put(
            "to_do",
            JSONObject()
                .put("rich_text", richTextArray(text))
                .put("checked", checked),
        )
    }

    private fun normalizeNotionCodeLanguage(raw: String): String {
        return when (raw) {
            "kt", "kotlin" -> "kotlin"
            "java" -> "java"
            "py", "python" -> "python"
            "js", "javascript" -> "javascript"
            "ts", "typescript" -> "typescript"
            "json" -> "json"
            "xml" -> "xml"
            "html" -> "html"
            "css" -> "css"
            "sql" -> "sql"
            "sh", "bash", "shell" -> "bash"
            "md", "markdown" -> "markdown"
            "yaml", "yml" -> "yaml"
            "go" -> "go"
            "rust", "rs" -> "rust"
            "c" -> "c"
            "cpp", "c++" -> "c++"
            "swift" -> "swift"
            else -> "plain text"
        }
    }

    private suspend fun executeApi(
        token: String,
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
    ): JSONObject {
        val cleanToken = token.trim()
        require(cleanToken.isNotBlank()) { "请先填写 Notion Integration Token" }
        val url = "$BASE_URL$path"
        var attempt = 0
        while (true) {
            attempt += 1
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $cleanToken")
                .header("Notion-Version", NOTION_VERSION)
                .header("Content-Type", "application/json")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((bodyJson?.toString() ?: "{}").toRequestBody(JSON_MEDIA))
                "PATCH" -> builder.patch((bodyJson?.toString() ?: "{}").toRequestBody(JSON_MEDIA))
                "DELETE" -> builder.delete()
                else -> error("Unsupported HTTP method: $method")
            }
            val (code, retryAfter, rawBody) = http.newCall(builder.build()).execute().use { resp ->
                Triple(resp.code, resp.header("Retry-After")?.toLongOrNull() ?: 2L, resp.body?.string().orEmpty())
            }
            if (code == 429 && attempt <= 3) {
                delay(retryAfter.coerceIn(1L, 8L) * 1000L)
                continue
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(rawBody).optString("message") }.getOrDefault("")
                when (code) {
                    401 -> error("Notion Token 无效或已失效（HTTP 401）${if (msg.isNotBlank()) "：$msg" else ""}")
                    403 -> error("Notion 权限不足，请确认已在该页面右上角「⋯ → Connections」授权此集成（HTTP 403）")
                    404 -> error("找不到目标 Notion 页面，请检查页面链接/ID 及是否已授权集成（HTTP 404）")
                    else -> error("Notion 接口失败（HTTP $code）${if (msg.isNotBlank()) "：$msg" else ""}")
                }
            }
            return if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
        }
    }

    internal fun extractPageTitle(pageObj: JSONObject): String {
        val props = pageObj.optJSONObject("properties") ?: return ""
        val keys = props.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val p = props.optJSONObject(k) ?: continue
            if (p.optString("type") == "title") {
                val arr = p.optJSONArray("title") ?: continue
                val sb = StringBuilder()
                for (i in 0 until arr.length()) {
                    sb.append(arr.optJSONObject(i)?.optString("plain_text").orEmpty())
                }
                val s = sb.toString().trim()
                if (s.isNotEmpty()) return s
            }
        }
        return ""
    }

    /**
     * 校验 Integration Token 与总页面 ID 是否可访问。
     */
    suspend fun verifyConnection(token: String, rootPageInput: String): Result<NotionRootPageInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val pageId = extractNotionPageId(rootPageInput)
                ?: error("无法识别 Notion 页面 ID，请粘贴完整的 Notion 页面链接或 32 位页面 ID")
            val resp = executeApi(token, "GET", "/pages/$pageId")
            val id = resp.optString("id").trim().ifBlank { pageId }
            val title = extractPageTitle(resp).ifBlank { "想记总页面" }
            val url = resp.optString("url").trim()
            NotionRootPageInfo(id = id, title = title, url = url)
        }
    }

    private suspend fun listChildBlocks(token: String, blockId: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        var cursor: String? = null
        var guard = 0
        while (guard < 10) {
            guard += 1
            val path = if (cursor.isNullOrBlank()) {
                "/blocks/$blockId/children?page_size=100"
            } else {
                "/blocks/$blockId/children?page_size=100&start_cursor=$cursor"
            }
            val resp = executeApi(token, "GET", path)
            val arr = resp.optJSONArray("results") ?: break
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { out += it }
            }
            if (!resp.optBoolean("has_more", false)) break
            cursor = resp.optString("next_cursor").takeIf { it.isNotBlank() } ?: break
            delay(120L)
        }
        return out
    }

    private suspend fun ensureBoxSubpage(
        token: String,
        rootPageId: String,
        boxName: String,
        cachedPageId: String?,
        existingRootChildren: List<JSONObject>,
    ): String {
        if (!cachedPageId.isNullOrBlank()) {
            val alive = runCatching {
                val p = executeApi(token, "GET", "/pages/$cachedPageId")
                !p.optBoolean("archived", false)
            }.getOrDefault(false)
            if (alive) return cachedPageId
        }
        // 在总页面子块中按标题匹配已有子页面，避免重复创建
        val matched = existingRootChildren.firstOrNull { blk ->
            blk.optString("type") == "child_page" &&
                blk.optJSONObject("child_page")?.optString("title")?.trim().equals(boxName.trim(), ignoreCase = true)
        }
        if (matched != null) {
            val id = matched.optString("id").trim()
            if (id.isNotEmpty()) return id
        }
        val payload = JSONObject().apply {
            put("parent", JSONObject().put("type", "page_id").put("page_id", rootPageId))
            put(
                "properties",
                JSONObject().put(
                    "title",
                    JSONObject().put("title", richTextArray(boxName.trim().ifBlank { "默认卡片盒" })),
                ),
            )
        }
        val created = executeApi(token, "POST", "/pages", payload)
        delay(200L)
        return created.optString("id").trim().ifBlank { error("创建卡片盒 Notion 子页面失败") }
    }

    private suspend fun fetchExistingDatabasePages(
        token: String,
        dbId: String,
    ): Pair<MutableMap<String, String>, MutableMap<String, String>> {
        val byWantNoteId = LinkedHashMap<String, String>()
        val byNormTitle = LinkedHashMap<String, String>()
        var cursor: String? = null
        var pages = 0
        do {
            val payload = JSONObject().put("page_size", 100)
            if (!cursor.isNullOrBlank()) payload.put("start_cursor", cursor)
            val resp = runCatching {
                executeApi(token, "POST", "/databases/$dbId/query", payload)
            }.getOrNull() ?: break
            val results = resp.optJSONArray("results") ?: break
            for (i in 0 until results.length()) {
                val pageObj = results.optJSONObject(i) ?: continue
                if (pageObj.optBoolean("archived", false)) continue
                val pageId = pageObj.optString("id").trim()
                if (pageId.isEmpty()) continue
                val props = pageObj.optJSONObject("properties") ?: continue
                val wnId = extractPlainTextFromRichArray(props.optJSONObject("想记ID")?.optJSONArray("rich_text"))
                if (wnId.isNotEmpty() && wnId !in byWantNoteId) {
                    byWantNoteId[wnId] = pageId
                }
                val titleText = extractPlainTextFromRichArray(props.optJSONObject("标题")?.optJSONArray("title"))
                val normTitle = SyncDeduplicator.normalizeTitle(titleText)
                if (!SyncDeduplicator.isGenericTitle(normTitle) && normTitle !in byNormTitle) {
                    byNormTitle[normTitle] = pageId
                }
            }
            val hasMore = resp.optBoolean("has_more", false)
            cursor = if (hasMore) resp.optString("next_cursor").trim().takeIf { it.isNotEmpty() } else null
            pages += 1
        } while (cursor != null && pages < 10)
        return byWantNoteId to byNormTitle
    }

    private fun extractPlainTextFromRichArray(arr: JSONArray?): String {
        if (arr == null) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            sb.append(item.optString("plain_text"))
        }
        return sb.toString().trim()
    }

    private suspend fun ensureBoxDatabase(
        token: String,
        boxPageId: String,
        boxName: String,
        cachedDbId: String?,
    ): String {
        if (!cachedDbId.isNullOrBlank()) {
            val alive = runCatching {
                val d = executeApi(token, "GET", "/databases/$cachedDbId")
                !d.optBoolean("archived", false)
            }.getOrDefault(false)
            if (alive) return cachedDbId
        }
        val children = runCatching { listChildBlocks(token, boxPageId) }.getOrDefault(emptyList())
        val existingDb = children.firstOrNull { it.optString("type") == "child_database" }
        if (existingDb != null) {
            val id = existingDb.optString("id").trim()
            if (id.isNotEmpty()) return id
        }
        val props = JSONObject().apply {
            put("标题", JSONObject().put("title", JSONObject()))
            put("标签", JSONObject().put("multi_select", JSONObject()))
            put("卡片盒", JSONObject().put("select", JSONObject()))
            put("创建时间", JSONObject().put("date", JSONObject()))
            put("更新时间", JSONObject().put("date", JSONObject()))
            put("想记ID", JSONObject().put("rich_text", JSONObject()))
        }
        val payload = JSONObject().apply {
            put("parent", JSONObject().put("type", "page_id").put("page_id", boxPageId))
            put("is_inline", true)
            put("title", richTextArray("${boxName.trim().ifBlank { "默认卡片盒" }} · 笔记库"))
            put("properties", props)
        }
        val created = executeApi(token, "POST", "/databases", payload)
        delay(200L)
        return created.optString("id").trim().ifBlank { error("创建卡片盒 Notion 数据库失败") }
    }

    private fun buildNoteProperties(
        note: Note,
        title: String,
        boxName: String,
        tags: List<String>,
    ): JSONObject {
        val multi = JSONArray()
        tags.map { it.trim().replace(",", " ") }.filter { it.isNotEmpty() }.distinct().take(20).forEach { t ->
            multi.put(JSONObject().put("name", t.take(80)))
        }
        return JSONObject().apply {
            put("标题", JSONObject().put("title", richTextArray(title.ifBlank { "想记笔记" })))
            put("标签", JSONObject().put("multi_select", multi))
            put("卡片盒", JSONObject().put("select", JSONObject().put("name", boxName.trim().ifBlank { "默认卡片盒" }.replace(",", " ").take(80))))
            put("创建时间", JSONObject().put("date", JSONObject().put("start", formatIsoUtc(note.createdAt))))
            put("更新时间", JSONObject().put("date", JSONObject().put("start", formatIsoUtc(note.updatedAt))))
            put("想记ID", JSONObject().put("rich_text", richTextArray(note.id)))
        }
    }

    private suspend fun appendBlocksInBatches(token: String, pageId: String, blocks: List<JSONObject>) {
        blocks.chunked(90).forEach { chunk ->
            val arr = JSONArray()
            chunk.forEach { arr.put(it) }
            executeApi(token, "PATCH", "/blocks/$pageId/children", JSONObject().put("children", arr))
            delay(180L)
        }
    }

    private suspend fun replacePageBodyBlocks(token: String, pageId: String, newBlocks: List<JSONObject>) {
        val oldChildren = runCatching { listChildBlocks(token, pageId) }.getOrDefault(emptyList())
        oldChildren.forEach { blk ->
            val bid = blk.optString("id").trim()
            if (bid.isNotEmpty()) {
                runCatching { executeApi(token, "DELETE", "/blocks/$bid") }
                delay(90L)
            }
        }
        if (newBlocks.isNotEmpty()) {
            appendBlocksInBatches(token, pageId, newBlocks)
        }
    }

    /**
     * 执行单向同步：想记 → Notion（总页面 → 各卡片盒子页面 → 卡片盒数据库 → 笔记记录）。
     */
    suspend fun syncToNotion(
        context: Context,
        repository: NoteRepository,
        sourceBoxId: String? = null,
        skipUnchanged: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<NotionSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = NotionConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置 Notion Integration Token 和目标总页面" }

            onProgress(0.05f, "正在读取想记卡片盒与 Notion 总页面结构…")
            val allBoxes = repository.getAllBoxes()
            val targetBoxes = if (sourceBoxId.isNullOrBlank()) {
                allBoxes
            } else {
                allBoxes.filter { it.id == sourceBoxId }
            }
            require(targetBoxes.isNotEmpty()) { "未找到可同步的卡片盒" }

            val allNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val notesByBox = allNotes.groupBy { it.boxId }
            val allTagsById = repository.getAllTags().associateBy { it.id }
            val tagsByNoteId = repository.getAllCrossRefs()
                .groupBy({ it.noteId }, { allTagsById[it.tagId]?.path })
                .mapValues { (_, list) -> list.filterNotNull() }

            val rootChildren = runCatching { listChildBlocks(cfg.token, cfg.rootPageId) }.getOrDefault(emptyList())
            val boxPageMap = cfg.boxPageIds.toMutableMap()
            val boxDbMap = cfg.boxDatabaseIds.toMutableMap()
            val mappingByLocal = cfg.mappings.associateBy { it.localNoteId }.toMutableMap()

            val totalNotes = targetBoxes.sumOf { notesByBox[it.id].orEmpty().size }.coerceAtLeast(1)
            var processedNotes = 0
            var boxesSynced = 0
            var createdNotes = 0
            var updatedNotes = 0
            var skippedNotes = 0
            var failedNotes = 0
            var lastError = ""

            for (box in targetBoxes) {
                val boxNotes = notesByBox[box.id].orEmpty()
                onProgress(
                    0.08f + 0.88f * (processedNotes.toFloat() / totalNotes),
                    "正在准备卡片盒「${box.name}」子页面与数据库…",
                )
                val boxPageId = ensureBoxSubpage(
                    token = cfg.token,
                    rootPageId = cfg.rootPageId,
                    boxName = box.name,
                    cachedPageId = boxPageMap[box.id],
                    existingRootChildren = rootChildren,
                )
                boxPageMap[box.id] = boxPageId

                val dbId = ensureBoxDatabase(
                    token = cfg.token,
                    boxPageId = boxPageId,
                    boxName = box.name,
                    cachedDbId = boxDbMap[box.id],
                )
                boxDbMap[box.id] = dbId
                boxesSynced += 1
                val (remoteByWantNoteId, remoteByNormTitle) = fetchExistingDatabasePages(cfg.token, dbId)
                val seenLocalFingerprintsInBox = HashSet<String>()

                for (note in boxNotes) {
                    processedNotes += 1
                    val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                    val ratio = 0.10f + 0.88f * (processedNotes.toFloat() / totalNotes)
                    onProgress(ratio, "正在同步「${box.name}」($processedNotes/$totalNotes)：${title.take(18)}")

                    val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note).ifBlank { note.body }.trim())
                    if (md.isBlank() && note.title.isBlank()) {
                        skippedNotes += 1
                        continue
                    }
                    val dedupFp = SyncDeduplicator.fingerprint(title, md)
                    if (!seenLocalFingerprintsInBox.add(dedupFp)) {
                        skippedNotes += 1
                        continue
                    }
                    val tags = tagsByNoteId[note.id].orEmpty()
                    val hash = contentHash(title, md, tags)
                    var existing = mappingByLocal[note.id]
                    if (existing == null || existing.remoteSpaceId != dbId) {
                        val normTitle = SyncDeduplicator.normalizeTitle(title)
                        val matchedPageId = remoteByWantNoteId[note.id]
                            ?: if (!SyncDeduplicator.isGenericTitle(normTitle)) remoteByNormTitle[normTitle] else null
                        if (!matchedPageId.isNullOrBlank()) {
                            existing = ExternalNoteMapping(
                                localNoteId = note.id,
                                remoteId = matchedPageId,
                                remoteSpaceId = dbId,
                                lastSyncedRemoteUpdatedMs = 0L,
                                lastSyncedLocalUpdatedMs = 0L,
                                contentHash = "",
                            )
                            mappingByLocal[note.id] = existing
                        }
                    }
                    if (skipUnchanged && existing != null && existing.remoteSpaceId == dbId && existing.contentHash == hash) {
                        skippedNotes += 1
                        continue
                    }

                    val blocks = markdownToNotionBlocks(md)
                    val props = buildNoteProperties(note, title, box.name, tags)

                    runCatching {
                        if (existing != null && existing.remoteSpaceId == dbId) {
                            executeApi(cfg.token, "PATCH", "/pages/${existing.remoteId}", JSONObject().put("properties", props))
                            replacePageBodyBlocks(cfg.token, existing.remoteId, blocks)
                            val now = System.currentTimeMillis()
                            mappingByLocal[note.id] = existing.copy(
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = note.updatedAt,
                                contentHash = hash,
                            )
                            updatedNotes += 1
                        } else {
                            val firstBatch = blocks.take(90)
                            val restBlocks = blocks.drop(90)
                            val createPayload = JSONObject().apply {
                                put("parent", JSONObject().put("database_id", dbId))
                                put("properties", props)
                                if (firstBatch.isNotEmpty()) {
                                    val arr = JSONArray()
                                    firstBatch.forEach { arr.put(it) }
                                    put("children", arr)
                                }
                            }
                            val created = executeApi(cfg.token, "POST", "/pages", createPayload)
                            val newPageId = created.optString("id").trim()
                            if (newPageId.isNotEmpty() && restBlocks.isNotEmpty()) {
                                appendBlocksInBatches(cfg.token, newPageId, restBlocks)
                            }
                            val now = System.currentTimeMillis()
                            if (newPageId.isNotEmpty()) {
                                remoteByWantNoteId[note.id] = newPageId
                                val normT = SyncDeduplicator.normalizeTitle(title)
                                if (!SyncDeduplicator.isGenericTitle(normT)) remoteByNormTitle[normT] = newPageId
                                mappingByLocal[note.id] = ExternalNoteMapping(
                                    localNoteId = note.id,
                                    remoteId = newPageId,
                                    remoteSpaceId = dbId,
                                    lastSyncedRemoteUpdatedMs = now,
                                    lastSyncedLocalUpdatedMs = note.updatedAt,
                                    contentHash = hash,
                                )
                            }
                            createdNotes += 1
                        }
                        delay(200L)
                    }.onFailure { err ->
                        failedNotes += 1
                        lastError = err.message ?: "Notion 同步失败"
                    }
                }
            }

            NotionConfigStore.save(
                context,
                cfg.copy(
                    boxPageIds = boxPageMap,
                    boxDatabaseIds = boxDbMap,
                    mappings = mappingByLocal.values.toList(),
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            val report = NotionSyncReport(
                boxesSynced = boxesSynced,
                createdNotes = createdNotes,
                updatedNotes = updatedNotes,
                skippedNotes = skippedNotes,
                failedNotes = failedNotes,
                lastError = lastError,
            )
            onProgress(1.0f, report.summary())
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到 Notion」——推送单篇笔记到所属卡片盒对应的 Notion 子页面与数据库。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        boxName: String,
        tags: List<String>,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = NotionConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Notion」中配置 Integration Token 和目标总页面" }

            val safeBoxName = boxName.trim().ifBlank { "默认卡片盒" }
            val boxKey = note.boxId?.trim().orEmpty().ifBlank { "default" }
            val rootChildren = runCatching { listChildBlocks(cfg.token, cfg.rootPageId) }.getOrDefault(emptyList())
            val boxPageMap = cfg.boxPageIds.toMutableMap()
            val boxDbMap = cfg.boxDatabaseIds.toMutableMap()
            val mappingByLocal = cfg.mappings.associateBy { it.localNoteId }.toMutableMap()

            val boxPageId = ensureBoxSubpage(
                token = cfg.token,
                rootPageId = cfg.rootPageId,
                boxName = safeBoxName,
                cachedPageId = boxPageMap[boxKey],
                existingRootChildren = rootChildren,
            )
            boxPageMap[boxKey] = boxPageId

            val dbId = ensureBoxDatabase(
                token = cfg.token,
                boxPageId = boxPageId,
                boxName = safeBoxName,
                cachedDbId = boxDbMap[boxKey],
            )
            boxDbMap[boxKey] = dbId

            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val hash = contentHash(title, md, tags)
            var existing = mappingByLocal[note.id]
            if (existing == null || existing.remoteSpaceId != dbId) {
                val (remoteByWantNoteId, remoteByNormTitle) = fetchExistingDatabasePages(cfg.token, dbId)
                val normTitle = SyncDeduplicator.normalizeTitle(title)
                val matchedPageId = remoteByWantNoteId[note.id]
                    ?: if (!SyncDeduplicator.isGenericTitle(normTitle)) remoteByNormTitle[normTitle] else null
                if (!matchedPageId.isNullOrBlank()) {
                    existing = ExternalNoteMapping(
                        localNoteId = note.id,
                        remoteId = matchedPageId,
                        remoteSpaceId = dbId,
                        lastSyncedRemoteUpdatedMs = 0L,
                        lastSyncedLocalUpdatedMs = 0L,
                        contentHash = "",
                    )
                }
            }

            val blocks = markdownToNotionBlocks(md)
            val props = buildNoteProperties(note, title, safeBoxName, tags)
            val actionLabel: String
            if (existing != null && existing.remoteSpaceId == dbId) {
                executeApi(cfg.token, "PATCH", "/pages/${existing.remoteId}", JSONObject().put("properties", props))
                replacePageBodyBlocks(cfg.token, existing.remoteId, blocks)
                mappingByLocal[note.id] = existing.copy(
                    lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = hash,
                )
                actionLabel = "已更新"
            } else {
                val firstBatch = blocks.take(90)
                val restBlocks = blocks.drop(90)
                val createPayload = JSONObject().apply {
                    put("parent", JSONObject().put("database_id", dbId))
                    put("properties", props)
                    if (firstBatch.isNotEmpty()) {
                        val arr = JSONArray()
                        firstBatch.forEach { arr.put(it) }
                        put("children", arr)
                    }
                }
                val created = executeApi(cfg.token, "POST", "/pages", createPayload)
                val newPageId = created.optString("id").trim()
                if (newPageId.isNotEmpty() && restBlocks.isNotEmpty()) {
                    appendBlocksInBatches(cfg.token, newPageId, restBlocks)
                }
                if (newPageId.isNotEmpty()) {
                    mappingByLocal[note.id] = ExternalNoteMapping(
                        localNoteId = note.id,
                        remoteId = newPageId,
                        remoteSpaceId = dbId,
                        lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = note.updatedAt,
                        contentHash = hash,
                    )
                }
                actionLabel = "已新建"
            }

            NotionConfigStore.save(
                context,
                cfg.copy(
                    boxPageIds = boxPageMap,
                    boxDatabaseIds = boxDbMap,
                    mappings = mappingByLocal.values.toList(),
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            "已发送到 Notion「$safeBoxName」（$actionLabel）"
        }
    }

}
