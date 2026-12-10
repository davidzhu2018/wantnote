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
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.39.2：印象笔记（Yinxiang）双向同步服务。
 *
 * 基于印象笔记官方 Skill 接口（yinxiang-skill v1.0.2）：
 * - 授权入口：https://app.yinxiang.com/third/skills-oauth/ （获取 S=s... 开头 Token）
 * - 认证请求头：`auth: <YX_AUTH_TOKEN>`
 * - 列出笔记本：`POST /third/ai-chat-note/grpc-api/search/listNoteBooks`
 * - 列出/搜索笔记：`POST /third/ai-chat-note/grpc-api/search/searchNotesByFilter`
 * - 笔记详情：`POST /third/ai-chat-note/grpc-api/search/getNoteDetail`
 * - 创建笔记：`POST /third/third-party-note-service/restful/v1/createNoteFromMCP`
 *
 * 结合 [SyncDeduplicator] 实现拉取与推送双向去重，Token 经 Android Keystore AES-256-GCM 加密落盘。
 */
data class YinxiangNotebook(
    val guid: String,
    val name: String,
    val isDefault: Boolean = false,
)

data class YinxiangNoteItem(
    val noteGuid: String,
    val title: String,
    val content: String,
    val notebookGuid: String = "",
    val notebookName: String = "",
    val tags: List<String> = emptyList(),
    val updatedMs: Long = 0L,
    val createdMs: Long = 0L,
)

internal data class YinxiangSearchPage(
    val items: List<YinxiangNoteItem>,
    val total: Int,
)

data class YinxiangConfig(
    val authToken: String = "",
    val cachedNotebooks: List<YinxiangNotebook> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = authToken.trim().isNotBlank()
}

object YinxiangConfigStore {
    private const val PREF_NAME = "wantnote_yinxiang_prefs"
    private const val KEY_META = "meta_json"
    private const val KEY_ENC_TOKEN = "enc_auth_token"
    private const val KEYSTORE_ALIAS = "wantnote_yinxiang_token_v1"

    private val stateFlow = MutableStateFlow(YinxiangConfig())
    @Volatile private var loaded = false

    fun observe(context: Context): StateFlow<YinxiangConfig> {
        if (!loaded) {
            stateFlow.value = load(context)
            loaded = true
        }
        return stateFlow.asStateFlow()
    }

    fun load(context: Context): YinxiangConfig {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val rawMeta = sp.getString(KEY_META, null).orEmpty()
        val token = decryptSecret(sp.getString(KEY_ENC_TOKEN, null).orEmpty())
        val cfg = parseMetaJson(rawMeta, token)
        stateFlow.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: YinxiangConfig) {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_META, toMetaJson(config))
            .putString(KEY_ENC_TOKEN, encryptSecret(config.authToken.trim()))
            .apply()
        stateFlow.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, YinxiangConfig())
    }

    internal fun toMetaJson(config: YinxiangConfig): String = JSONObject().apply {
        put("lastSyncAt", config.lastSyncAt)
        put("cachedNotebooks", JSONArray().apply {
            config.cachedNotebooks.forEach { nb ->
                put(JSONObject().apply {
                    put("guid", nb.guid)
                    put("name", nb.name)
                    put("isDefault", nb.isDefault)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, authToken: String): YinxiangConfig {
        if (raw.isBlank()) return YinxiangConfig(authToken = authToken)
        return runCatching {
            val o = JSONObject(raw)
            val notebooks = mutableListOf<YinxiangNotebook>()
            o.optJSONArray("cachedNotebooks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val guid = item.optString("guid").trim()
                    val name = item.optString("name").trim()
                    if (guid.isNotEmpty() && name.isNotEmpty()) {
                        notebooks += YinxiangNotebook(
                            guid = guid,
                            name = name,
                            isDefault = item.optBoolean("isDefault", false),
                        )
                    }
                }
            }
            val rules = mutableListOf<ExternalSyncRule>()
            o.optJSONArray("rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    ExternalSyncRule.fromJsonObj(arr.optJSONObject(i))?.let { rules += it }
                }
            }
            val mappings = mutableListOf<ExternalNoteMapping>()
            o.optJSONArray("mappings")?.let { arr ->
                for (i in 0 until arr.length()) {
                    ExternalNoteMapping.fromJsonObj(arr.optJSONObject(i))?.let { mappings += it }
                }
            }
            YinxiangConfig(
                authToken = authToken,
                cachedNotebooks = notebooks,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { YinxiangConfig(authToken = authToken) }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encryptSecret(plain: String): String {
        if (plain.isBlank()) return ""
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + enc.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(enc, 0, combined, iv.size, enc.size)
            "v1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrElse { "" }
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isBlank()) return ""
        if (!stored.startsWith("v1:")) return stored
        return runCatching {
            val combined = Base64.decode(stored.removePrefix("v1:"), Base64.NO_WRAP)
            if (combined.size <= 12) return ""
            val iv = combined.copyOfRange(0, 12)
            val enc = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        }.getOrElse { "" }
    }
}

object YinxiangSyncService {
    const val BASE_URL = "https://app.yinxiang.com"
    const val OAUTH_URL = "https://app.yinxiang.com/third/skills-oauth/"
    const val ALL_NOTEBOOKS_SENTINEL = "__ALL__"

    private val JSON_MT = "application/json".toMediaType()
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    internal fun parseNotebooksResponse(rawBody: String): Result<List<YinxiangNotebook>> = runCatching {
        val root = JSONObject(rawBody)
        checkApiStatus(root, allowEmptyResult = false)
        val data = root.optJSONObject("data") ?: root
        val arr = data.optJSONArray("noteBookList") ?: JSONArray()
        val out = ArrayList<YinxiangNotebook>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val guid = item.optString("guid").trim()
            val name = item.optString("name").trim()
            if (guid.isNotEmpty() && name.isNotEmpty()) {
                out += YinxiangNotebook(
                    guid = guid,
                    name = name,
                    isDefault = item.optBoolean("defaultNotebook", false),
                )
            }
        }
        out
    }

    internal fun parseSearchNotesPage(rawBody: String): Result<YinxiangSearchPage> = runCatching {
        val root = JSONObject(rawBody)
        val statusCode = root.optJSONObject("status")?.optInt("code", 0) ?: 0
        if (statusCode == 1107) return@runCatching YinxiangSearchPage(emptyList(), 0)
        checkApiStatus(root, allowEmptyResult = true)
        val dataObj = root.optJSONObject("data") ?: root
        val arr = dataObj.optJSONArray("noteDetailList")
            ?: dataObj.optJSONArray("notes")
            ?: dataObj.optJSONArray("noteList")
            ?: dataObj.optJSONArray("items")
            ?: dataObj.optJSONArray("list")
            ?: dataObj.optJSONArray("dataList")
            ?: dataObj.optJSONArray("records")
            ?: root.optJSONArray("data")
            ?: JSONArray()
        val out = ArrayList<YinxiangNoteItem>()
        for (i in 0 until arr.length()) {
            val rawItem = arr.optJSONObject(i) ?: continue
            val item = rawItem.optJSONObject("note") ?: rawItem.optJSONObject("dataDetail") ?: rawItem
            val guid = item.optString("noteGuid")
                .ifBlank { item.optString("guid") }
                .ifBlank { item.optString("noteId") }
                .ifBlank { item.optString("id") }
                .ifBlank { rawItem.optString("noteGuid") }
                .ifBlank { rawItem.optString("guid") }
                .ifBlank { rawItem.optString("noteId") }
                .trim()
            if (guid.isEmpty()) continue
            val title = item.optString("noteTitle")
                .ifBlank { item.optString("title") }
                .ifBlank { item.optString("name") }
                .trim()
            val content = cleanYinxiangContent(
                item.optString("content")
                    .ifBlank { item.optString("body") }
                    .ifBlank { item.optString("contentText") }
                    .ifBlank { item.optString("summary") },
            )
            val nbGuid = item.optString("notebookGuid")
                .ifBlank { item.optString("notebookId") }
                .ifBlank { item.optString("bookGuid") }
                .trim()
            val nbName = item.optString("notebookName")
                .ifBlank { item.optString("bookName") }
                .trim()
            val tags = mutableListOf<String>()
            item.optJSONArray("tagList")?.let { tArr ->
                for (j in 0 until tArr.length()) {
                    val tObj = tArr.optJSONObject(j)
                    val tName = tObj?.optString("tagName")?.trim()
                        ?: tArr.optString(j).trim()
                    if (tName.isNotEmpty()) tags += tName
                }
            }
            val created = item.optLong("created", 0L)
                .takeIf { it > 0L }
                ?: item.optLong("createTime", 0L)
            val updated = item.optLong("updated", 0L)
                .takeIf { it > 0L }
                ?: item.optLong("updateTime", 0L)
                .takeIf { it > 0L }
                ?: created
            out += YinxiangNoteItem(
                noteGuid = guid,
                title = title.ifBlank { "印象笔记" },
                content = content,
                notebookGuid = nbGuid,
                notebookName = nbName,
                tags = tags.distinct(),
                updatedMs = updated,
                createdMs = created,
            )
        }
        val total = dataObj.optInt("total", -1)
            .takeIf { it >= 0 }
            ?: dataObj.optInt("totalNotes", -1).takeIf { it >= 0 }
            ?: dataObj.optInt("totalCount", -1).takeIf { it >= 0 }
            ?: out.size
        YinxiangSearchPage(items = out, total = total.coerceAtLeast(out.size))
    }

    internal fun parseSearchNotesResponse(rawBody: String): Result<List<YinxiangNoteItem>> =
        parseSearchNotesPage(rawBody).map { it.items }

    internal fun extractShardIdFromToken(token: String): String {
        val m = Regex("(?:^|:)S=([^:]+)", RegexOption.IGNORE_CASE).find(token.trim())
        return m?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    internal fun buildCreateNotePayload(
        title: String,
        contentMarkdown: String,
        notebookGuid: String?,
        tags: List<String>,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val cleanBody = buildString {
            if (tags.isNotEmpty()) {
                val tagLine = tags.map { it.trim().removePrefix("#") }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .joinToString(" ") { "#$it" }
                if (tagLine.isNotEmpty()) {
                    appendLine(tagLine)
                    appendLine()
                }
            }
            append(contentMarkdown.trim().ifBlank { cleanTitle })
        }
        val cleanTags = tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
        return JSONObject().apply {
            put("title", cleanTitle)
            put("content", cleanBody)
            put("source", "skill")
            val guid = notebookGuid?.trim().orEmpty()
            if (guid.isNotEmpty() && !isAllNotebooksKey(guid)) {
                put("notebookGuid", guid)
            }
            if (cleanTags.isNotEmpty()) {
                put("tagNames", JSONArray(cleanTags))
            }
        }
    }

    internal fun decodeBase64Safe(raw: String): ByteArray? {
        val cleaned = raw.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        return runCatching {
            Base64.decode(cleaned, Base64.DEFAULT)
        }.recoverCatching {
            java.util.Base64.getDecoder().decode(cleaned)
        }.getOrNull()
    }

    internal fun normalizeResourceHash(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (Regex("^[0-9a-fA-F]{32}$").matches(s)) return s.lowercase()
        val decoded = decodeBase64Safe(s)
        if (decoded != null && decoded.size == 16) {
            return decoded.joinToString("") { "%02x".format(it) }
        }
        return s.lowercase()
    }

    internal fun extractHashFromJson(obj: JSONObject?, vararg keys: String): String {
        if (obj == null) return ""
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val arr = obj.optJSONArray(k)
            if (arr != null && arr.length() == 16) {
                val sb = StringBuilder(32)
                var ok = true
                for (i in 0 until 16) {
                    val v = arr.optInt(i, Int.MIN_VALUE)
                    if (v == Int.MIN_VALUE) {
                        ok = false
                        break
                    }
                    sb.append("%02x".format(v and 0xFF))
                }
                if (ok) return sb.toString()
            }
            val str = obj.optString(k).trim()
            if (str.isNotEmpty() && !str.startsWith("[")) {
                val norm = normalizeResourceHash(str)
                if (norm.isNotEmpty()) return norm
            }
        }
        return ""
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun guessImageExtension(mime: String?, fileName: String?, bytes: ByteArray? = null): String? {
        val m = mime?.trim()?.lowercase().orEmpty()
        when {
            m.contains("png") -> return "png"
            m.contains("jpeg") || m.contains("jpg") -> return "jpg"
            m.contains("webp") -> return "webp"
            m.contains("gif") -> return "gif"
            m.contains("bmp") -> return "bmp"
            m.contains("svg") -> return "svg"
            m.startsWith("image/") -> return m.removePrefix("image/").substringBefore(';').filter { it.isLetterOrDigit() }.ifBlank { "jpg" }
        }
        val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg")) {
            return if (ext == "jpeg") "jpg" else ext
        }
        if (bytes != null && bytes.size >= 12) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "png"
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "jpg"
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return "gif"
            if (bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            ) return "webp"
        }
        return null
    }

    private fun decodeHtmlEntities(input: String): String {
        var s = input
            .replace("&nbsp;", " ")
            .replace("&#160;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        s = s.replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }
        s = s.replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        return s.replace("&amp;", "&")
    }

    private fun extractHtmlAttr(tag: String, attrName: String): String {
        val r = Regex("""\b$attrName\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""", RegexOption.IGNORE_CASE)
        val m = r.find(tag) ?: return ""
        return (m.groupValues[1].ifEmpty { m.groupValues[2] }.ifEmpty { m.groupValues[3] }).trim()
    }

    private fun htmlTableToMarkdown(tableInnerHtml: String): String {
        val rows = Regex("(?is)<tr[^>]*>(.*?)</tr>").findAll(tableInnerHtml).map { rowMatch ->
            Regex("(?is)<t[hd][^>]*>(.*?)</t[hd]>").findAll(rowMatch.groupValues[1]).map { cellMatch ->
                decodeHtmlEntities(
                    cellMatch.groupValues[1]
                        .replace(Regex("(?i)<br\\s*/?>"), " ")
                        .replace(Regex("<[^>]+>"), ""),
                ).replace("|", "\\|").replace(Regex("\\s+"), " ").trim()
            }.toList()
        }.filter { it.isNotEmpty() }.toList()
        if (rows.isEmpty()) return ""
        val colCount = rows.maxOf { it.size }.coerceAtLeast(1)
        val sb = StringBuilder("\n\n")
        rows.forEachIndexed { idx, r ->
            val padded = (0 until colCount).map { r.getOrNull(it).orEmpty() }
            sb.append("| ").append(padded.joinToString(" | ")).append(" |\n")
            if (idx == 0) {
                sb.append("| ").append((0 until colCount).joinToString(" | ") { "---" }).append(" |\n")
            }
        }
        sb.append('\n')
        return sb.toString()
    }

    /**
     * 0.41.1：将印象笔记 ENML / HTML 完整转换为保留标题、粗体、斜体、删除线、代码块、引用、
     * 列表、待办复选框、表格、超链接与图片（`<en-media>` / `<img>`）的标准 Markdown。
     */
    private fun wrapInlineMarkdown(text: String, marker: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("![")) return trimmed
        if (!trimmed.contains('\n')) return "$marker$trimmed$marker"
        return trimmed.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> ""
                t.startsWith("![") -> t
                else -> "$marker$t$marker"
            }
        }
    }

    internal fun enmlToMarkdown(
        raw: String,
        resourceMap: Map<String, String> = emptyMap(),
        orderedResourceImages: List<Pair<String, String>> = emptyList(),
        saveImageBytes: ((ByteArray, String) -> String?)? = null,
        downloadRemoteImage: ((String) -> String?)? = null,
    ): String {
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return orderedResourceImages.joinToString("\n\n") { (alt, ref) ->
                "![${alt.ifBlank { "图片" }}]($ref)"
            }
        }
        // 兼容接口返回 HTML 实体转义后的 ENML（如 &lt;en-note&gt;...）
        if (!trimmed.contains("<en-note", ignoreCase = true) &&
            (trimmed.contains("&lt;en-note", ignoreCase = true) ||
                trimmed.contains("&lt;div", ignoreCase = true) ||
                trimmed.contains("&lt;p", ignoreCase = true) ||
                trimmed.contains("&lt;img", ignoreCase = true) ||
                trimmed.contains("&lt;en-media", ignoreCase = true))
        ) {
            trimmed = decodeHtmlEntities(trimmed).trim()
        }

        val hasHtmlOrEnml = Regex(
            "(?i)<(?:en-note|en-media|en-todo|div|p|br|h[1-6]|ul|ol|li|strong|b|em|i|blockquote|pre|code|table|img|a|hr|span)\\b",
        ).containsMatchIn(trimmed)
        if (!hasHtmlOrEnml) {
            val extraImgs = orderedResourceImages.filter { (_, ref) -> !trimmed.contains(ref) }
            if (extraImgs.isEmpty()) return trimmed
            val tail = extraImgs.joinToString("\n\n") { (alt, ref) -> "![${alt.ifBlank { "图片" }}]($ref)" }
            return "$trimmed\n\n$tail".trim()
        }

        val usedRefs = HashSet<String>()
        var nextFallbackImgIdx = 0
        fun claimNextUnusedImage(): Pair<String, String>? {
            while (nextFallbackImgIdx < orderedResourceImages.size) {
                val cand = orderedResourceImages[nextFallbackImgIdx++]
                if (cand.second !in usedRefs) {
                    usedRefs += cand.second
                    return cand
                }
            }
            return null
        }

        val codePlaceholders = ArrayList<Pair<String, String>>()
        fun stashCodeBlock(codeText: String): String {
            val token = "\uE000YXCODE${codePlaceholders.size}\uE001"
            val cleanCode = decodeHtmlEntities(
                codeText.replace(Regex("(?i)<br\\s*/?>"), "\n")
                    .replace(Regex("(?i)</div>"), "\n")
                    .replace(Regex("<[^>]+>"), ""),
            ).trim('\n', '\r')
            codePlaceholders += token to "\n\n```\n$cleanCode\n```\n\n"
            return token
        }

        var s = trimmed
            .replace(Regex("(?is)<\\?xml[^>]*\\?>"), "")
            .replace(Regex("(?is)<!DOCTYPE[^>]*>"), "")
            .replace(Regex("(?is)<!--.*?-->"), "")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
            .replace(Regex("(?i)</?en-note[^>]*>"), "")

        // 1. 代码块保护（<pre><code>、<pre>、印象笔记 -en-codeblock）
        s = s.replace(Regex("(?is)<pre[^>]*>\\s*<code[^>]*>(.*?)</code>\\s*</pre>")) { m -> stashCodeBlock(m.groupValues[1]) }
        s = s.replace(Regex("(?is)<pre[^>]*>(.*?)</pre>")) { m -> stashCodeBlock(m.groupValues[1]) }
        s = s.replace(Regex("(?is)<div[^>]*-en-codeblock\\s*:\\s*true[^>]*>(.*?)</div>")) { m -> stashCodeBlock(m.groupValues[1]) }

        // 2. 表格转 Markdown 表格
        s = s.replace(Regex("(?is)<table[^>]*>(.*?)</table>")) { m -> htmlTableToMarkdown(m.groupValues[1]) }

        // 3. <en-media> 原位替换为 Markdown 图片/附件（支持 hash / data-hash / guid / 顺序兜底，确保图文混排不掉到底部）
        val enMediaRegex = Regex("(?is)<en-media\\b([^>]*?)(?:/>|>(?:\\s*</en-media>)?)")
        s = s.replace(enMediaRegex) { m ->
            val tag = m.value
            val hash = normalizeResourceHash(
                extractHtmlAttr(tag, "hash").ifBlank { extractHtmlAttr(tag, "data-hash") },
            )
            val guid = extractHtmlAttr(tag, "guid").trim().lowercase()
            val type = extractHtmlAttr(tag, "type").lowercase()
            val isImageType = type.isBlank() || type.startsWith("image/")
            val alt = decodeHtmlEntities(
                extractHtmlAttr(tag, "alt").ifBlank { extractHtmlAttr(tag, "title") },
            ).ifBlank { "图片" }

            var ref = resourceMap[hash] ?: if (guid.isNotBlank()) resourceMap[guid] else null
            var finalAlt = alt
            if (ref.isNullOrBlank() && isImageType) {
                val fallback = claimNextUnusedImage()
                if (fallback != null) {
                    ref = fallback.second
                    if (finalAlt == "图片" && fallback.first.isNotBlank()) finalAlt = fallback.first
                }
            }
            if (!ref.isNullOrBlank()) {
                usedRefs += ref
                if (isImageType) "\n\n![$finalAlt]($ref)\n\n" else "\n\n[$finalAlt]($ref)\n\n"
            } else {
                ""
            }
        }

        // 4. HTML <img> 原位替换为 Markdown 图片（支持 Base64 / 外链本地化 / hash 映射 / 顺序兜底）
        val imgTagRegex = Regex("(?is)<img\\b[^>]*?/?>")
        s = s.replace(imgTagRegex) { m ->
            val tag = m.value
            val rawSrc = extractHtmlAttr(tag, "src")
                .ifBlank { extractHtmlAttr(tag, "data-src") }
                .ifBlank { extractHtmlAttr(tag, "data-original") }
            val imgHash = normalizeResourceHash(
                extractHtmlAttr(tag, "hash")
                    .ifBlank { extractHtmlAttr(tag, "data-hash") }
                    .ifBlank { extractHtmlAttr(tag, "data-en-media") },
            )
            val alt = decodeHtmlEntities(extractHtmlAttr(tag, "alt")).ifBlank { "图片" }
            if (imgHash.isNotBlank() && resourceMap[imgHash] != null) {
                val mapped = resourceMap[imgHash]!!
                usedRefs += mapped
                return@replace "\n\n![$alt]($mapped)\n\n"
            }
            if (rawSrc.startsWith("data:image/", ignoreCase = true) && saveImageBytes != null) {
                val comma = rawSrc.indexOf(',')
                if (comma > 0) {
                    val header = rawSrc.substring(0, comma).lowercase()
                    val b64 = rawSrc.substring(comma + 1)
                    val bytes = decodeBase64Safe(b64)
                    val ext = guessImageExtension(header.substringAfter("data:").substringBefore(";"), null, bytes) ?: "png"
                    val saved = if (bytes != null && bytes.isNotEmpty()) saveImageBytes(bytes, ext) else null
                    if (!saved.isNullOrBlank()) {
                        usedRefs += saved
                        return@replace "\n\n![$alt]($saved)\n\n"
                    }
                }
            }
            val cleanSrc = decodeHtmlEntities(rawSrc)
            if (cleanSrc.startsWith("http://", ignoreCase = true) ||
                cleanSrc.startsWith("https://", ignoreCase = true)
            ) {
                val localized = downloadRemoteImage?.invoke(cleanSrc)?.takeIf { it.isNotBlank() } ?: cleanSrc
                usedRefs += localized
                usedRefs += cleanSrc
                "\n\n![$alt]($localized)\n\n"
            } else if (cleanSrc.startsWith("media/", ignoreCase = true)) {
                usedRefs += cleanSrc
                "\n\n![$alt]($cleanSrc)\n\n"
            } else {
                val fallback = claimNextUnusedImage()
                if (fallback != null) {
                    "\n\n![${alt.ifBlank { fallback.first }}](${fallback.second})\n\n"
                } else {
                    ""
                }
            }
        }

        // 5. 待办复选框 <en-todo>
        s = s.replace(Regex("(?i)<en-todo\\b[^>]*\\bchecked\\s*=\\s*[\"']true[\"'][^>]*/?>"), "- [x] ")
        s = s.replace(Regex("(?i)<en-todo\\b[^>]*/?>"), "- [ ] ")

        // 6. 标题 h1 ~ h6（兼容标题内嵌套 span/b）
        for (level in 1..6) {
            val prefix = "#".repeat(level)
            s = s.replace(Regex("(?is)<h$level\\b[^>]*>(.*?)</h$level>")) { m ->
                val inner = m.groupValues[1].replace(Regex("<[^>]+>"), "").trim()
                if (inner.isBlank()) "" else "\n\n$prefix $inner\n\n"
            }
        }

        // 7. 分割线与引用块
        s = s.replace(Regex("(?i)<hr\\b[^>]*/?>"), "\n\n---\n\n")
        s = s.replace(Regex("(?is)<blockquote\\b[^>]*>(.*?)</blockquote>")) { m ->
            val inner = m.groupValues[1]
                .replace(Regex("(?i)<br\\s*/?>"), "\n")
                .replace(Regex("(?i)</(?:p|div)>"), "\n")
                .replace(Regex("<[^>]+>"), "")
                .trim()
            if (inner.isBlank()) "" else "\n\n" + inner.lines().filter { it.isNotBlank() }.joinToString("\n") { "> ${it.trim()}" } + "\n\n"
        }

        // 8. 有序列表与无序列表（先剥离 <li> 内部的 <div>/<p> 包裹，避免 - - [x] 或多余断行）
        fun cleanLiInner(rawLi: String): String = rawLi
            .replace(Regex("(?i)</?(?:div|p)[^>]*>"), "")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .trim()

        s = s.replace(Regex("(?is)<ol\\b[^>]*>(.*?)</ol>")) { m ->
            var idx = 0
            val body = Regex("(?is)<li\\b[^>]*>(.*?)</li>").replace(m.groupValues[1]) { li ->
                idx += 1
                val itemText = cleanLiInner(li.groupValues[1])
                "\n$idx. $itemText"
            }
            "\n\n$body\n\n"
        }
        s = s.replace(Regex("(?is)<ul\\b[^>]*>(.*?)</ul>")) { m ->
            val body = Regex("(?is)<li\\b[^>]*>(.*?)</li>").replace(m.groupValues[1]) { li ->
                val itemText = cleanLiInner(li.groupValues[1])
                if (itemText.startsWith("- [x]") || itemText.startsWith("- [ ]")) "\n$itemText" else "\n- $itemText"
            }
            "\n\n$body\n\n"
        }
        s = s.replace(Regex("(?is)<li\\b[^>]*>(.*?)</li>")) { li ->
            val itemText = cleanLiInner(li.groupValues[1])
            if (itemText.startsWith("- [x]") || itemText.startsWith("- [ ]")) "\n$itemText" else "\n- $itemText"
        }

        // 9. 超链接
        s = s.replace(Regex("(?is)<a\\b([^>]*)>(.*?)</a>")) { m ->
            val href = decodeHtmlEntities(extractHtmlAttr("<a ${m.groupValues[1]}>", "href"))
            val innerRaw = m.groupValues[2].trim()
            if (innerRaw.contains("![")) return@replace innerRaw
            val text = innerRaw.replace(Regex("<[^>]+>"), "").trim()
            when {
                href.isBlank() -> text
                text.isBlank() -> href
                text == href -> href
                else -> "[$text]($href)"
            }
        }

        // 10.5. 印象笔记常见大字号视觉标题（含 <div><span style="font-size: 18px+">...</span></div>）转 Markdown 标题
        s = s.replace(
            Regex("(?is)<(?:div|p)\\b[^>]*>\\s*<span\\b[^>]*style\\s*=\\s*[\"'][^\"']*font-size\\s*:\\s*(1[8-9]|2[0-9]|3[0-9]|4[0-9])(?:px|pt)[^\"']*[\"'][^>]*>(.*?)</span>\\s*</(?:div|p)>"),
        ) { m ->
            val size = m.groupValues[1].toIntOrNull() ?: 18
            val inner = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
            if (inner.isBlank() || inner.length > 100 || inner.contains("\n") || inner.contains("![")) {
                m.value
            } else {
                val prefix = when {
                    size >= 26 -> "# "
                    size >= 21 -> "## "
                    else -> "### "
                }
                "\n\n$prefix$inner\n\n"
            }
        }
        s = s.replace(
            Regex("(?is)<(?:div|p)\\b[^>]*style\\s*=\\s*[\"'][^\"']*font-size\\s*:\\s*(1[8-9]|2[0-9]|3[0-9]|4[0-9])(?:px|pt)[^\"']*[\"'][^>]*>(.*?)</(?:div|p)>"),
        ) { m ->
            val size = m.groupValues[1].toIntOrNull() ?: 20
            val inner = m.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
            if (inner.isBlank() || inner.length > 100 || inner.contains("\n") || inner.contains("![")) {
                m.value
            } else {
                val prefix = when {
                    size >= 26 -> "# "
                    size >= 21 -> "## "
                    else -> "### "
                }
                "\n\n$prefix$inner\n\n"
            }
        }

        // 10. 行内样式：粗体、斜体、删除线、行内代码与印象笔记常见 span style
        s = s.replace(Regex("(?is)<(?:strong|b)(?:\\s[^>]*)?>(.*?)</(?:strong|b)>")) { m ->
            wrapInlineMarkdown(m.groupValues[1], "**")
        }
        s = s.replace(Regex("(?is)<(?:em|i)(?:\\s[^>]*)?>(.*?)</(?:em|i)>")) { m ->
            wrapInlineMarkdown(m.groupValues[1], "*")
        }
        s = s.replace(Regex("(?is)<(?:s|del|strike)(?:\\s[^>]*)?>(.*?)</(?:s|del|strike)>")) { m ->
            wrapInlineMarkdown(m.groupValues[1], "~~")
        }
        s = s.replace(Regex("(?is)<code\\b[^>]*>(.*?)</code>")) { m ->
            val t = m.groupValues[1].replace(Regex("<[^>]+>"), "").trim()
            if (t.isBlank()) "" else "`$t`"
        }
        s = s.replace(
            Regex("(?is)<span\\b[^>]*style\\s*=\\s*[\"'][^\"']*(?:font-weight\\s*:\\s*(?:bold|[6-9]00)|--en-bold\\s*:\\s*true)[^\"']*[\"'][^>]*>(.*?)</span>"),
        ) { m -> wrapInlineMarkdown(m.groupValues[1], "**") }
        s = s.replace(
            Regex("(?is)<span\\b[^>]*style\\s*=\\s*[\"'][^\"']*(?:font-style\\s*:\\s*italic|--en-italic\\s*:\\s*true)[^\"']*[\"'][^>]*>(.*?)</span>"),
        ) { m -> wrapInlineMarkdown(m.groupValues[1], "*") }
        s = s.replace(
            Regex("(?is)<span\\b[^>]*style\\s*=\\s*[\"'][^\"']*(?:line-through|--en-strikethrough\\s*:\\s*true)[^\"']*[\"'][^>]*>(.*?)</span>"),
        ) { m -> wrapInlineMarkdown(m.groupValues[1], "~~") }

        // 11. 段落与换行转换（每个 <div>/<p> 保留清晰分段，列表/引用行保持紧凑）
        s = s.replace(Regex("(?i)<(?:div|p)[^>]*>\\s*<br\\s*/?>\\s*</(?:div|p)>"), "\n\n")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(?:p|div)>"), "\n\n")
            .replace(Regex("<[^>]+>"), "")
        s = decodeHtmlEntities(s)

        for ((token, block) in codePlaceholders) {
            s = s.replace(token, block)
        }

        // 收拢连续列表项/待办/引用之间的多余空行，保留普通段落之间的空行
        val rawLines = s.replace("\r\n", "\n").lines()
        val compact = StringBuilder()
        var prevWasListOrQuote = false
        var blankRun = 0
        for (line in rawLines) {
            val t = line.trimEnd()
            val trimmedLine = t.trim()
            if (trimmedLine.isEmpty()) {
                blankRun += 1
                continue
            }
            val isListOrQuote = trimmedLine.startsWith("- ") ||
                trimmedLine.startsWith("* ") ||
                trimmedLine.startsWith("> ") ||
                Regex("^\\d+\\.\\s+").containsMatchIn(trimmedLine)
            if (compact.isNotEmpty()) {
                if (isListOrQuote && prevWasListOrQuote && blankRun <= 1) {
                    compact.append('\n')
                } else if (blankRun > 0) {
                    compact.append("\n\n")
                } else {
                    compact.append('\n')
                }
            }
            compact.append(t)
            prevWasListOrQuote = isListOrQuote
            blankRun = 0
        }
        s = compact.toString().replace(Regex("\n{3,}"), "\n\n").trim()

        // 12. 仅当资源列表里仍有完全未被正文引用的图片时，追加到文末避免漏图
        val missingImgs = orderedResourceImages.filter { (_, ref) -> ref !in usedRefs && !s.contains(ref) }
        if (missingImgs.isNotEmpty()) {
            val tail = missingImgs.joinToString("\n\n") { (alt, ref) -> "![${alt.ifBlank { "图片" }}]($ref)" }
            s = if (s.isBlank()) tail else "$s\n\n$tail"
        }
        return s
    }

    internal fun cleanYinxiangContent(raw: String): String = enmlToMarkdown(raw)

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    internal fun isSuccessCode(code: Int): Boolean = code == 0 || code == 200 || code == 8200

    private fun checkApiStatus(root: JSONObject, allowEmptyResult: Boolean) {
        val statusObj = root.optJSONObject("status")
        if (statusObj != null) {
            val sCode = statusObj.optInt("code", 0)
            if (!isSuccessCode(sCode) && !(allowEmptyResult && sCode == 1107)) {
                val sMsg = statusObj.optString("message").ifBlank { statusObj.optString("msg") }.trim()
                if (sCode == 401 || sCode == 403 || sMsg.contains("auth", ignoreCase = true)) {
                    error("印象笔记授权已失效，请重新前往授权页获取 Token${if (sMsg.isNotBlank()) "（$sMsg）" else ""}")
                }
                error("印象笔记接口错误（code=$sCode）${if (sMsg.isNotBlank()) "：$sMsg" else ""}")
            }
            return
        }
        if (root.has("code")) {
            val code = root.optInt("code", 0)
            if (!isSuccessCode(code)) {
                val msg = root.optString("message").ifBlank { root.optString("msg") }.trim()
                error("印象笔记接口错误（code=$code）${if (msg.isNotBlank()) "：$msg" else ""}")
            }
        }
    }

    private suspend fun postRaw(
        token: String,
        path: String,
        body: JSONObject,
    ): String = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        require(cleanToken.isNotEmpty()) { "请先填写印象笔记授权 Token（S=s...）" }
        val req = Request.Builder()
            .url("$BASE_URL$path")
            .addHeader("auth", cleanToken)
            .addHeader("Accept", "application/json")
            .post(body.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MT))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("印象笔记 Token 无效或已过期（HTTP ${resp.code}），请重新获取 S=s... 授权 Token")
            }
            if (!resp.isSuccessful) {
                error("印象笔记请求失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            raw
        }
    }

    internal fun isAllNotebooksKey(key: String?): Boolean {
        val k = key?.trim().orEmpty()
        return k.isEmpty() ||
            k.equals(ALL_NOTEBOOKS_SENTINEL, ignoreCase = true) ||
            k.equals("DEFAULT", ignoreCase = true) ||
            k.equals("__DEFAULT__", ignoreCase = true) ||
            k.equals("ALL", ignoreCase = true)
    }

    /**
     * 0.41.0：严格遵循印象笔记官方 Skill v1.0.4 接口规范构造 searchNotesByFilter 请求体：
     * - 必传 `"source": "skill"`
     * - 仅传接口声明字段（不传未声明的 offset/maxNotes/words），且列表查询 `includeContent = false`
     * - 已知 `notebookGuid` 时仅传 `notebookGuid`，不额外混传 `notebookName`
     */
    internal fun buildListNotesPayload(
        notebookGuid: String? = null,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
    ): JSONObject = JSONObject().apply {
        put("source", "skill")
        val cleanGuid = notebookGuid?.trim().orEmpty()
        if (cleanGuid.isNotEmpty() && !isAllNotebooksKey(cleanGuid)) {
            put("notebookGuid", cleanGuid)
        }
        if (startTimeMs != null && startTimeMs > 0L) {
            put("startTime", startTimeMs)
        }
        if (endTimeMs != null && endTimeMs > 0L) {
            put("endTime", endTimeMs)
        }
        put(
            "resultSpec",
            JSONObject()
                .put("includeContent", false)
                .put("includeResources", false)
                .put("includeTags", true)
                .put("includeResourceContent", false),
        )
    }

    suspend fun verifyAndFetchNotebooks(
        context: Context,
        authToken: String,
    ): Result<List<YinxiangNotebook>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = authToken.trim()
            require(clean.isNotEmpty()) { "请填写印象笔记授权 Token（以 S=s 开头）" }
            val raw = postRaw(
                clean,
                "/third/ai-chat-note/grpc-api/search/listNoteBooks",
                JSONObject().put("source", "skill"),
            )
            val notebooks = parseNotebooksResponse(raw).getOrThrow()
            val cur = YinxiangConfigStore.load(context)
            YinxiangConfigStore.save(
                context,
                cur.copy(authToken = clean, cachedNotebooks = notebooks),
            )
            notebooks
        }
    }

    private suspend fun listAllRemoteNotesForScope(
        token: String,
        notebookGuid: String?,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<YinxiangNoteItem> {
        val firstRaw = postRaw(
            token,
            "/third/ai-chat-note/grpc-api/search/searchNotesByFilter",
            buildListNotesPayload(notebookGuid),
        )
        val firstPage = parseSearchNotesPage(firstRaw).getOrThrow()
        val collected = LinkedHashMap<String, YinxiangNoteItem>()
        firstPage.items.forEach { collected[it.noteGuid] = it }

        val expectedTotal = firstPage.total
        // 单次接口上限为 100 篇；若总数未超 100 且返回不足 100，直接返回即可
        if (expectedTotal <= collected.size && firstPage.items.size < 100) {
            return collected.values.toList()
        }

        // 0.41.2：突破单次 100 篇上限——按官方支持的创建时间范围 [startTime, endTime] 二分切分窗口，合并去重
        val minEpochMs = 1199145600000L // 2008-01-01T00:00:00Z
        val maxEpochMs = System.currentTimeMillis() + 86_400_000L
        val midInit = minEpochMs + (maxEpochMs - minEpochMs) / 2L
        val stack = ArrayDeque<Pair<Long, Long>>()
        stack.addLast(minEpochMs to midInit)
        stack.addLast((midInit + 1L) to maxEpochMs)

        var apiCalls = 0
        val maxSplitCalls = 120
        while (stack.isNotEmpty() && apiCalls < maxSplitCalls) {
            if (expectedTotal > 0 && collected.size >= expectedTotal) break
            val (winStart, winEnd) = stack.removeLast()
            if (winStart >= winEnd) continue
            apiCalls += 1
            delay(60L)
            val page = runCatching {
                val raw = postRaw(
                    token,
                    "/third/ai-chat-note/grpc-api/search/searchNotesByFilter",
                    buildListNotesPayload(notebookGuid, startTimeMs = winStart, endTimeMs = winEnd),
                )
                parseSearchNotesPage(raw).getOrThrow()
            }.getOrNull() ?: continue

            page.items.forEach { collected[it.noteGuid] = it }
            val totalHint = if (expectedTotal > collected.size) "/$expectedTotal" else ""
            onProgress(
                (0.06f + 0.08f * (collected.size.toFloat() / expectedTotal.coerceAtLeast(100))).coerceAtMost(0.14f),
                "正在分页扫描印象笔记列表（已发现 ${collected.size}$totalHint 篇）…",
            )

            // 该时间窗口内仍有超过 100 篇，继续二分（最小粒度 1 秒）
            if ((page.total > page.items.size || page.items.size >= 100) && (winEnd - winStart > 1000L)) {
                val mid = winStart + (winEnd - winStart) / 2L
                if (mid > winStart && mid < winEnd) {
                    stack.addLast(winStart to mid)
                    stack.addLast((mid + 1L) to winEnd)
                }
            }
        }
        return collected.values.toList()
    }

    private suspend fun listRemoteNotes(
        token: String,
        notebookGuid: String,
        notebookName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<YinxiangNoteItem> {
        val isAll = isAllNotebooksKey(notebookGuid)
        if (isAll) {
            return listAllRemoteNotesForScope(token, null, onProgress)
        }

        // 指定笔记本：优先按官方规范仅传 notebookGuid + source="skill" + resultSpec
        val scopedResult = runCatching {
            listAllRemoteNotesForScope(token, notebookGuid, onProgress)
        }
        if (scopedResult.isSuccess) {
            return scopedResult.getOrThrow()
        }
        val scopedErr = scopedResult.exceptionOrNull()
        val errMsg = scopedErr?.message.orEmpty()
        if (errMsg.contains("授权") || errMsg.contains("Token", ignoreCase = true) || errMsg.contains("HTTP 401") || errMsg.contains("HTTP 403")) {
            throw scopedErr!!
        }

        // 若按 notebookGuid 查询出现非鉴权异常，回退拉取全量列表再在客户端按笔记本过滤
        val all = listAllRemoteNotesForScope(token, null, onProgress)
        val cleanNbName = notebookName.removeSuffix(" [默认]").trim()
        return all.filter { item ->
            item.notebookGuid == notebookGuid ||
                (cleanNbName.isNotBlank() && item.notebookName.equals(cleanNbName, ignoreCase = true))
        }
    }

    private fun downloadImageBytes(url: String, token: String): Pair<ByteArray, String?>? {
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(url)
                .addHeader("User-Agent", "Mozilla/5.0 (Android; WantNote)")
                .get()
            if (url.contains("yinxiang.com", ignoreCase = true) && token.isNotBlank()) {
                val clean = token.trim()
                reqBuilder.addHeader("auth", clean)
                reqBuilder.addHeader("Cookie", "auth=$clean")
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val contentType = resp.header("Content-Type")
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.isEmpty() || bytes.size > 25 * 1024 * 1024) null else (bytes to contentType)
            }
        }.getOrNull()
    }

    private fun extractResourcesFromDetail(
        root: JSONObject,
        data: JSONObject,
        detail: JSONObject,
        token: String,
        saveImageBytes: (ByteArray, String) -> String?,
    ): Pair<Map<String, String>, List<Pair<String, String>>> {
        val arr = detail.optJSONArray("resources")
            ?: detail.optJSONArray("resourceList")
            ?: detail.optJSONArray("attachments")
            ?: detail.optJSONArray("mediaList")
            ?: detail.optJSONArray("images")
            ?: data.optJSONArray("resources")
            ?: data.optJSONArray("resourceList")
            ?: data.optJSONArray("attachments")
            ?: root.optJSONArray("resources")
            ?: return emptyMap<String, String>() to emptyList()

        val hashToRef = LinkedHashMap<String, String>()
        val orderedImages = ArrayList<Pair<String, String>>()
        val shardId = extractShardIdFromToken(token)

        for (i in 0 until arr.length()) {
            val res = arr.optJSONObject(i) ?: continue
            val dataObj = res.optJSONObject("data")
            val attrObj = res.optJSONObject("attributes")
            val mime = res.optString("mime")
                .ifBlank { res.optString("mimeType") }
                .ifBlank { res.optString("contentType") }
                .trim()
            val fileName = attrObj?.optString("fileName")?.trim().orEmpty()
                .ifBlank { res.optString("fileName").trim() }
                .ifBlank { res.optString("name").trim() }
            val guid = res.optString("guid")
                .ifBlank { res.optString("resourceGuid") }
                .trim()

            val normHash = extractHashFromJson(dataObj, "bodyHash", "hash", "md5")
                .ifBlank { extractHashFromJson(res, "bodyHash", "hash", "md5", "dataHash") }

            val rawB64 = dataObj?.optString("body").orEmpty()
                .ifBlank { if (dataObj == null) res.optString("data") else "" }
                .ifBlank { res.optString("body") }
                .ifBlank { res.optString("content") }
                .ifBlank { res.optString("base64") }
                .ifBlank { res.optString("dataBase64") }
            val remoteUrl = res.optString("url")
                .ifBlank { res.optString("resourceUrl") }
                .ifBlank { res.optString("src") }
                .ifBlank { res.optString("downloadUrl") }
                .ifBlank { res.optString("imageUrl") }
                .ifBlank { res.optString("imgUrl") }
                .ifBlank { res.optString("cdnUrl") }
                .ifBlank { res.optString("fileUrl") }
                .ifBlank { res.optString("webUrl") }
                .ifBlank { attrObj?.optString("sourceURL").orEmpty() }
                .trim()

            var savedRef: String? = null
            var actualMd5 = ""
            val decodedBytes = if (rawB64.isNotBlank()) decodeBase64Safe(rawB64) else null
            val extFromBytes = guessImageExtension(mime, fileName, decodedBytes)

            if (decodedBytes != null && decodedBytes.isNotEmpty() && extFromBytes != null) {
                actualMd5 = md5Hex(decodedBytes)
                savedRef = saveImageBytes(decodedBytes, extFromBytes)
            } else {
                val candidateUrls = buildList {
                    if (remoteUrl.startsWith("http://", ignoreCase = true) || remoteUrl.startsWith("https://", ignoreCase = true)) {
                        add(remoteUrl)
                    }
                    // 0.41.2：若 getNoteDetail 未内联返回 data.body，兜底通过印象笔记 shard 资源地址拉取真实图片
                    if (guid.isNotBlank() && shardId.isNotBlank()) {
                        add("$BASE_URL/shard/$shardId/res/$guid")
                    }
                }
                for (u in candidateUrls) {
                    val dl = downloadImageBytes(u, token)
                    if (dl != null) {
                        val (bytes, respMime) = dl
                        val extFromDl = guessImageExtension(
                            mime.ifBlank { respMime.orEmpty() },
                            fileName.ifBlank { u.substringBefore('?') },
                            bytes,
                        )
                        if (extFromDl != null) {
                            actualMd5 = md5Hex(bytes)
                            savedRef = saveImageBytes(bytes, extFromDl) ?: u
                            break
                        }
                    }
                }
                if (savedRef.isNullOrBlank() && remoteUrl.startsWith("http", ignoreCase = true)) {
                    val extHint = guessImageExtension(mime, fileName.ifBlank { remoteUrl.substringBefore('?') }, null)
                    if (extHint != null || mime.startsWith("image/", ignoreCase = true)) {
                        savedRef = remoteUrl
                    }
                }
            }

            if (!savedRef.isNullOrBlank()) {
                // 0.41.4：同时注册元数据 bodyHash、实测字节 MD5 与资源 guid，确保 <en-media hash="..."/> 原位精确命中
                if (normHash.isNotBlank()) hashToRef[normHash] = savedRef
                if (actualMd5.isNotBlank()) hashToRef[actualMd5] = savedRef
                if (guid.isNotBlank()) hashToRef[guid.lowercase()] = savedRef
                orderedImages += (fileName.ifBlank { "图片" } to savedRef)
            }
        }
        return hashToRef to orderedImages
    }

    internal fun selectRichestNoteContent(detail: JSONObject): String {
        val preferredKeys = listOf(
            "enml", "enmlContent", "contentEnml", "contentXml", "xmlContent",
            "contentHtml", "htmlContent", "noteHtml", "html", "richContent",
            "rawContent", "originContent", "originalContent", "noteContent",
            "markdown", "mdContent", "content", "body", "contentText",
        )
        val candidates = ArrayList<String>()
        val seen = HashSet<String>()
        for (k in preferredKeys) {
            val v = detail.optString(k).trim()
            if (v.isNotEmpty() && seen.add(v)) candidates += v
        }
        val keys = detail.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = detail.optString(k).trim()
            if (v.length >= 8 && seen.add(v) && (v.contains("<") || v.contains("&lt;"))) {
                candidates += v
            }
        }
        if (candidates.isEmpty()) return ""
        val enmlRegex = Regex("(?i)(?:<|&lt;)(?:en-note|en-media|en-todo)\\b")
        val htmlRegex = Regex("(?i)(?:<|&lt;)(?:img|div|p|h[1-6]|ul|ol|table|pre|blockquote|strong|b|a)\\b")
        return candidates.firstOrNull { enmlRegex.containsMatchIn(it) }
            ?: candidates.firstOrNull { htmlRegex.containsMatchIn(it) }
            ?: candidates.first()
    }

    // ==================== 0.41.5：印象笔记 EDAM Thrift Binary Protocol（直取原始 ENML 富文本与原位图片） ====================
    private val THRIFT_MT = "application/x-thrift".toMediaType()
    private const val THRIFT_VERSION_1 = -2147418112 // 0x80010000
    private const val THRIFT_TYPE_CALL = 1
    private const val THRIFT_TYPE_REPLY = 2
    private const val THRIFT_T_STOP = 0
    private const val THRIFT_T_BOOL = 2
    private const val THRIFT_T_BYTE = 3
    private const val THRIFT_T_DOUBLE = 4
    private const val THRIFT_T_I16 = 6
    private const val THRIFT_T_I32 = 8
    private const val THRIFT_T_I64 = 10
    private const val THRIFT_T_STRING = 11
    private const val THRIFT_T_STRUCT = 12
    private const val THRIFT_T_MAP = 13
    private const val THRIFT_T_SET = 14
    private const val THRIFT_T_LIST = 15

    internal data class EdamResourceBinary(
        val bytes: ByteArray,
        val mime: String,
        val fileName: String,
    )

    internal fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length != 32 || clean.any { it.digitToIntOrNull(16) == null }) return null
        return ByteArray(16) { i ->
            ((clean[i * 2].digitToInt(16) shl 4) or clean[i * 2 + 1].digitToInt(16)).toByte()
        }
    }

    internal fun encodeThriftGetNoteContent(authToken: String, noteGuid: String, seqId: Int = 1): ByteArray {
        val baos = java.io.ByteArrayOutputStream(256)
        val out = java.io.DataOutputStream(baos)
        out.writeInt(THRIFT_VERSION_1 or THRIFT_TYPE_CALL)
        val methodBytes = "getNoteContent".toByteArray(Charsets.UTF_8)
        out.writeInt(methodBytes.size)
        out.write(methodBytes)
        out.writeInt(seqId)
        // field 1: string authenticationToken
        val tokenBytes = authToken.trim().toByteArray(Charsets.UTF_8)
        out.writeByte(THRIFT_T_STRING)
        out.writeShort(1)
        out.writeInt(tokenBytes.size)
        out.write(tokenBytes)
        // field 2: string guid
        val guidBytes = noteGuid.trim().toByteArray(Charsets.UTF_8)
        out.writeByte(THRIFT_T_STRING)
        out.writeShort(2)
        out.writeInt(guidBytes.size)
        out.write(guidBytes)
        out.writeByte(THRIFT_T_STOP)
        out.flush()
        return baos.toByteArray()
    }

    internal fun encodeThriftGetResourceByHash(
        authToken: String,
        noteGuid: String,
        contentHash16: ByteArray,
        seqId: Int = 2,
    ): ByteArray {
        val baos = java.io.ByteArrayOutputStream(256)
        val out = java.io.DataOutputStream(baos)
        out.writeInt(THRIFT_VERSION_1 or THRIFT_TYPE_CALL)
        val methodBytes = "getResourceByHash".toByteArray(Charsets.UTF_8)
        out.writeInt(methodBytes.size)
        out.write(methodBytes)
        out.writeInt(seqId)
        // field 1: authenticationToken
        val tokenBytes = authToken.trim().toByteArray(Charsets.UTF_8)
        out.writeByte(THRIFT_T_STRING)
        out.writeShort(1)
        out.writeInt(tokenBytes.size)
        out.write(tokenBytes)
        // field 2: noteGuid
        val guidBytes = noteGuid.trim().toByteArray(Charsets.UTF_8)
        out.writeByte(THRIFT_T_STRING)
        out.writeShort(2)
        out.writeInt(guidBytes.size)
        out.write(guidBytes)
        // field 3: contentHash (binary)
        out.writeByte(THRIFT_T_STRING)
        out.writeShort(3)
        out.writeInt(contentHash16.size)
        out.write(contentHash16)
        // field 4: withData = true
        out.writeByte(THRIFT_T_BOOL)
        out.writeShort(4)
        out.writeByte(1)
        // field 5: withRecognition = false
        out.writeByte(THRIFT_T_BOOL)
        out.writeShort(5)
        out.writeByte(0)
        // field 6: withAlternateData = false
        out.writeByte(THRIFT_T_BOOL)
        out.writeShort(6)
        out.writeByte(0)
        out.writeByte(THRIFT_T_STOP)
        out.flush()
        return baos.toByteArray()
    }

    private fun readThriftBytes(inp: java.io.DataInputStream): ByteArray {
        val len = inp.readInt()
        if (len <= 0 || len > 32 * 1024 * 1024) return ByteArray(0)
        val buf = ByteArray(len)
        inp.readFully(buf)
        return buf
    }

    private fun skipThriftValue(inp: java.io.DataInputStream, type: Int, maxDepth: Int = 16) {
        if (maxDepth <= 0) error("Thrift depth exceeded")
        when (type) {
            THRIFT_T_BOOL, THRIFT_T_BYTE -> inp.readByte()
            THRIFT_T_I16 -> inp.readShort()
            THRIFT_T_I32 -> inp.readInt()
            THRIFT_T_I64, THRIFT_T_DOUBLE -> inp.readLong()
            THRIFT_T_STRING -> {
                val len = inp.readInt()
                if (len > 0) {
                    var left = len.toLong()
                    while (left > 0L) {
                        val skipped = inp.skip(left)
                        if (skipped <= 0L) {
                            inp.readByte()
                            left -= 1L
                        } else {
                            left -= skipped
                        }
                    }
                }
            }
            THRIFT_T_STRUCT -> {
                while (true) {
                    val ft = inp.readByte().toInt() and 0xFF
                    if (ft == THRIFT_T_STOP) break
                    inp.readShort()
                    skipThriftValue(inp, ft, maxDepth - 1)
                }
            }
            THRIFT_T_MAP -> {
                val kt = inp.readByte().toInt() and 0xFF
                val vt = inp.readByte().toInt() and 0xFF
                val sz = inp.readInt()
                repeat(sz.coerceAtLeast(0)) {
                    skipThriftValue(inp, kt, maxDepth - 1)
                    skipThriftValue(inp, vt, maxDepth - 1)
                }
            }
            THRIFT_T_SET, THRIFT_T_LIST -> {
                val et = inp.readByte().toInt() and 0xFF
                val sz = inp.readInt()
                repeat(sz.coerceAtLeast(0)) {
                    skipThriftValue(inp, et, maxDepth - 1)
                }
            }
            else -> error("Unknown Thrift field type: $type")
        }
    }

    private fun readThriftMessageHeader(inp: java.io.DataInputStream): Int {
        val sz = inp.readInt()
        return if (sz < 0) {
            val msgType = sz and 0xFF
            val nameLen = inp.readInt()
            if (nameLen > 0) inp.skipBytes(nameLen)
            inp.readInt() // seqId
            msgType
        } else {
            if (sz > 0) inp.skipBytes(sz)
            val msgType = inp.readByte().toInt() and 0xFF
            inp.readInt() // seqId
            msgType
        }
    }

    internal fun decodeThriftStringReply(rawBytes: ByteArray): String? = runCatching {
        if (rawBytes.size < 12) return@runCatching null
        val inp = java.io.DataInputStream(java.io.ByteArrayInputStream(rawBytes))
        val msgType = readThriftMessageHeader(inp)
        if (msgType != THRIFT_TYPE_REPLY) return@runCatching null
        while (true) {
            val ft = inp.readByte().toInt() and 0xFF
            if (ft == THRIFT_T_STOP) break
            val fid = inp.readShort().toInt()
            if (fid == 0 && ft == THRIFT_T_STRING) {
                return@runCatching String(readThriftBytes(inp), Charsets.UTF_8)
            } else {
                skipThriftValue(inp, ft)
            }
        }
        null
    }.getOrNull()

    internal fun decodeThriftResourceReply(rawBytes: ByteArray): EdamResourceBinary? = runCatching {
        if (rawBytes.size < 12) return@runCatching null
        val inp = java.io.DataInputStream(java.io.ByteArrayInputStream(rawBytes))
        val msgType = readThriftMessageHeader(inp)
        if (msgType != THRIFT_TYPE_REPLY) return@runCatching null
        while (true) {
            val ft = inp.readByte().toInt() and 0xFF
            if (ft == THRIFT_T_STOP) break
            val fid = inp.readShort().toInt()
            if (fid == 0 && ft == THRIFT_T_STRUCT) {
                var bodyBytes: ByteArray? = null
                var mime = ""
                var fileName = ""
                while (true) {
                    val rft = inp.readByte().toInt() and 0xFF
                    if (rft == THRIFT_T_STOP) break
                    val rfid = inp.readShort().toInt()
                    when {
                        rfid == 3 && rft == THRIFT_T_STRUCT -> {
                            // Resource.data (Data struct: field 3 = body)
                            while (true) {
                                val dft = inp.readByte().toInt() and 0xFF
                                if (dft == THRIFT_T_STOP) break
                                val dfid = inp.readShort().toInt()
                                if (dfid == 3 && dft == THRIFT_T_STRING) {
                                    bodyBytes = readThriftBytes(inp)
                                } else {
                                    skipThriftValue(inp, dft)
                                }
                            }
                        }
                        rfid == 4 && rft == THRIFT_T_STRING -> {
                            mime = String(readThriftBytes(inp), Charsets.UTF_8).trim()
                        }
                        rfid == 11 && rft == THRIFT_T_STRUCT -> {
                            // Resource.attributes (ResourceAttributes: field 11 = fileName)
                            while (true) {
                                val aft = inp.readByte().toInt() and 0xFF
                                if (aft == THRIFT_T_STOP) break
                                val afid = inp.readShort().toInt()
                                if (afid == 11 && aft == THRIFT_T_STRING) {
                                    fileName = String(readThriftBytes(inp), Charsets.UTF_8).trim()
                                } else {
                                    skipThriftValue(inp, aft)
                                }
                            }
                        }
                        else -> skipThriftValue(inp, rft)
                    }
                }
                val bytes = bodyBytes
                return@runCatching if (bytes != null && bytes.isNotEmpty()) {
                    EdamResourceBinary(bytes = bytes, mime = mime, fileName = fileName)
                } else {
                    null
                }
            } else {
                skipThriftValue(inp, ft)
            }
        }
        null
    }.getOrNull()

    private fun postEdamThrift(shardId: String, thriftBody: ByteArray): ByteArray? = runCatching {
        if (shardId.isBlank()) return@runCatching null
        val req = Request.Builder()
            .url("$BASE_URL/edam/note/$shardId")
            .addHeader("Accept", "application/x-thrift")
            .addHeader("User-Agent", "WantNote/0.41.5")
            .post(thriftBody.toRequestBody(THRIFT_MT))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.bytes()
        }
    }.getOrNull()

    private fun fetchRawEnmlViaEdam(token: String, noteGuid: String): String? {
        val shardId = extractShardIdFromToken(token)
        if (shardId.isBlank()) return null
        val respBytes = postEdamThrift(shardId, encodeThriftGetNoteContent(token, noteGuid)) ?: return null
        return decodeThriftStringReply(respBytes)?.trim()?.takeIf { it.isNotBlank() }
    }

    private suspend fun fetchNoteDetailContent(
        context: Context,
        token: String,
        noteGuid: String,
    ): String {
        // 0.41.5：优先通过印象笔记 EDAM NoteStore.getNoteContent 直取原始 ENML XML（完整保留标题/粗体/列表/引用/表格与 <en-media> 原位标记），
        // 彻底避免 ai-chat-note/getNoteDetail 返回去格式纯文本导致图片全部堆在文末的问题。
        val edamRawEnml = fetchRawEnmlViaEdam(token, noteGuid)

        val specCandidates = listOf(
            JSONObject()
                .put("includeContent", true)
                .put("includeResources", true)
                .put("includeTags", true)
                .put("includeResourceContent", true),
            JSONObject()
                .put("includeContent", true)
                .put("includeResources", true)
                .put("includeTags", true)
                .put("includeResourceContent", false),
            JSONObject()
                .put("includeContent", true)
                .put("includeResources", false)
                .put("includeTags", true)
                .put("includeResourceContent", false),
        )
        var raw = ""
        for (spec in specCandidates) {
            val payload = JSONObject()
                .put("guid", noteGuid)
                .put("source", "skill")
                .put("resultSpec", spec)
            val attempt = runCatching {
                postRaw(token, "/third/ai-chat-note/grpc-api/search/getNoteDetail", payload)
            }.getOrNull()
            if (!attempt.isNullOrBlank()) {
                val checkOk = runCatching {
                    checkApiStatus(JSONObject(attempt), allowEmptyResult = true)
                    true
                }.getOrDefault(false)
                if (checkOk) {
                    raw = attempt
                    break
                }
            }
        }
        val mediaStorage = com.davidzhu.wantnote.data.MediaStorage(context)
        val saveImageBytes: (ByteArray, String) -> String? = { bytes, ext ->
            runCatching { mediaStorage.saveBytes(bytes, ext) }.getOrNull()
        }
        val downloadAndLocalize: (String) -> String? = { imgUrl ->
            val dl = downloadImageBytes(imgUrl, token)
            if (dl != null) {
                val (bytes, respMime) = dl
                val ext = guessImageExtension(respMime, imgUrl.substringBefore('?'), bytes)
                if (ext != null) saveImageBytes(bytes, ext) else null
            } else {
                null
            }
        }

        val resourceMap = LinkedHashMap<String, String>()
        val orderedImages = ArrayList<Pair<String, String>>()
        var fallbackContent = ""
        if (raw.isNotBlank()) {
            val root = JSONObject(raw)
            val data = root.optJSONObject("data")
            if (data != null) {
                val detail = data.optJSONObject("dataDetail")
                    ?: data.optJSONObject("noteDetail")
                    ?: data.optJSONObject("note")
                    ?: data
                val (rMap, oImgs) = extractResourcesFromDetail(root, data, detail, token, saveImageBytes)
                resourceMap.putAll(rMap)
                orderedImages.addAll(oImgs)
                fallbackContent = selectRichestNoteContent(detail)
            }
        }

        val rawContent = if (!edamRawEnml.isNullOrBlank() &&
            (edamRawEnml.contains("<en-note", ignoreCase = true) ||
                edamRawEnml.contains("<en-media", ignoreCase = true) ||
                edamRawEnml.contains("<"))
        ) {
            edamRawEnml
        } else {
            fallbackContent
        }
        if (rawContent.isBlank() && orderedImages.isEmpty()) return ""

        // 若原始 ENML 中的 <en-media hash="..."/> 未命中 getNoteDetail 资源表，按 hash 通过 EDAM getResourceByHash 补齐图片
        val shardId = extractShardIdFromToken(token)
        if (shardId.isNotBlank() && rawContent.contains("<en-media", ignoreCase = true)) {
            val enMediaTagRegex = Regex("(?is)<en-media\b[^>]*>")
            for (m in enMediaTagRegex.findAll(rawContent)) {
                val tag = m.value
                val type = extractHtmlAttr(tag, "type").lowercase()
                if (type.isNotBlank() && !type.startsWith("image/")) continue
                val hash = normalizeResourceHash(
                    extractHtmlAttr(tag, "hash").ifBlank { extractHtmlAttr(tag, "data-hash") },
                )
                if (hash.length == 32 && !resourceMap.containsKey(hash)) {
                    val hashBytes = hexToBytes(hash) ?: continue
                    val resBytes = postEdamThrift(shardId, encodeThriftGetResourceByHash(token, noteGuid, hashBytes))
                    val edamRes = resBytes?.let { decodeThriftResourceReply(it) }
                    if (edamRes != null) {
                        val ext = guessImageExtension(edamRes.mime.ifBlank { type }, edamRes.fileName, edamRes.bytes)
                        if (ext != null) {
                            val saved = saveImageBytes(edamRes.bytes, ext)
                            if (!saved.isNullOrBlank()) {
                                resourceMap[hash] = saved
                                resourceMap[md5Hex(edamRes.bytes)] = saved
                            }
                        }
                    }
                }
            }
        }

        return enmlToMarkdown(
            raw = rawContent,
            resourceMap = resourceMap,
            orderedResourceImages = orderedImages,
            saveImageBytes = saveImageBytes,
            downloadRemoteImage = downloadAndLocalize,
        )
    }

    suspend fun manualPullFromNotebook(
        context: Context,
        repository: NoteRepository,
        notebookGuid: String,
        notebookName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$notebookName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = notebookGuid.ifBlank { ALL_NOTEBOOKS_SENTINEL },
            remoteSpaceName = notebookName.ifBlank { "全部笔记本" },
            localBoxName = localBoxName.ifBlank { "印象笔记" },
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
            val cfg = YinxiangConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置并验证印象笔记授权 Token" }

            val spaceKey = rule.remoteSpaceId.trim().ifBlank { ALL_NOTEBOOKS_SENTINEL }
            val targetBoxName = rule.localBoxName.trim().ifBlank { "印象笔记" }
            val box = repository.getBoxByName(targetBoxName) ?: repository.createBox(targetBoxName) ?: error("无法创建本地卡片盒「$targetBoxName」")

            val allLocalNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { it.remoteSpaceId == spaceKey }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { it.remoteSpaceId == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()

            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }
            val remoteCandidates = ArrayList<SyncDeduplicator.RemoteDocCandidate>()
            var remoteCandidatesLoaded = false

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // 阶段 A：拉取（印象笔记 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.06f, "正在拉取印象笔记「${rule.remoteSpaceName.ifBlank { "全部笔记本" }}」列表…")
                val remoteNotes = listRemoteNotes(cfg.authToken, spaceKey, rule.remoteSpaceName, onProgress)
                remoteNotes.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteGuid, n.title, n.content)
                }
                remoteCandidatesLoaded = true

                remoteNotes.forEachIndexed { idx, item ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取印象笔记 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                    val existing = byRemote[item.noteGuid]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null && item.updatedMs > 0L && item.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    // 0.41.2：始终优先调用 getNoteDetail 拉取完整富文本与附件图片，仅在详情为空时回退列表摘要
                    val detailBody = runCatching {
                        fetchNoteDetailContent(context, cfg.authToken, item.noteGuid)
                    }.getOrDefault("")
                    val body = detailBody.ifBlank { item.content }
                    if (item.title.isBlank() && body.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(item.title, body)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || item.updatedMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, item.title, body)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.noteGuid] = newMap
                                byLocal[localNote.id] = newMap
                                if (updated != null) localById[localNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            return@forEachIndexed
                        }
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
                            remoteId = item.noteGuid,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.noteGuid] = newMap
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
                        remoteId = item.noteGuid,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.noteGuid] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → 印象笔记）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteNotes(cfg.authToken, spaceKey, rule.remoteSpaceName) }
                        .getOrDefault(emptyList())
                        .forEach { n ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteGuid, n.title, n.content)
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
                onProgress(0.66f, "正在将卡片盒「${box.name}」推送至印象笔记（共 ${filteredLocals.size} 条）…")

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
                    val payload = buildCreateNotePayload(title, md, spaceKey, tags)
                    val rawResp = postRaw(
                        cfg.authToken,
                        "/third/third-party-note-service/restful/v1/createNoteFromMCP",
                        payload,
                    )
                    val respObj = runCatching { JSONObject(rawResp) }.getOrDefault(JSONObject())
                    checkApiStatus(respObj, allowEmptyResult = false)
                    val newGuid = respObj.optJSONObject("data")?.optString("noteGuid").orEmpty().trim()
                        .ifBlank { respObj.optJSONObject("data")?.optString("guid").orEmpty().trim() }
                        .ifBlank { "yx_local_${localNote.id.take(12)}" }
                    val now = System.currentTimeMillis()
                    val newMap = ExternalNoteMapping(
                        localNoteId = localNote.id,
                        remoteId = newGuid,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = now,
                        lastSyncedLocalUpdatedMs = localNote.updatedAt,
                        contentHash = lHash,
                    )
                    byRemote[newGuid] = newMap
                    byLocal[localNote.id] = newMap
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(newGuid, title, md)
                    if (existing != null) pushedUpdated += 1 else pushedNew += 1
                    delay(80L)

                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至印象笔记 (${idx + 1}/${filteredLocals.size})")
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else cfg.rules

            YinxiangConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("印象笔记同步"))
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到印象笔记」——推送单篇笔记到指定印象笔记本或默认笔记本。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        notebookGuid: String,
        notebookName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YinxiangConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 印象笔记」中配置 Skill 授权 Token" }

            val rawGuid = notebookGuid.trim()
            val spaceKey = if (rawGuid.isBlank() || rawGuid.equals("DEFAULT", ignoreCase = true) || rawGuid.equals("ALL", ignoreCase = true)) ALL_NOTEBOOKS_SENTINEL else rawGuid
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)

            val payload = buildCreateNotePayload(title, md, spaceKey, tags)
            val rawResp = postRaw(
                cfg.authToken,
                "/third/third-party-note-service/restful/v1/createNoteFromMCP",
                payload,
            )
            val respObj = runCatching { JSONObject(rawResp) }.getOrDefault(JSONObject())
            checkApiStatus(respObj, allowEmptyResult = false)
            val newGuid = respObj.optJSONObject("data")?.optString("noteGuid").orEmpty().trim()
                .ifBlank { respObj.optJSONObject("data")?.optString("guid").orEmpty().trim() }
                .ifBlank { "yx_local_${note.id.take(12)}" }

            val now = System.currentTimeMillis()
            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == spaceKey }.associateBy { it.localNoteId }.toMutableMap()
            spaceMappings[note.id] = ExternalNoteMapping(
                localNoteId = note.id,
                remoteId = newGuid,
                remoteSpaceId = spaceKey,
                lastSyncedRemoteUpdatedMs = now,
                lastSyncedLocalUpdatedMs = note.updatedAt,
                contentHash = lHash,
            )
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            YinxiangConfigStore.save(
                context,
                cfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = now),
            )
            val label = notebookName.ifBlank { "默认笔记本" }
            "已发送到印象笔记「$label」"
        }
    }

}
