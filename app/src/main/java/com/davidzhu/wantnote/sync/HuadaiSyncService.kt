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
 * 0.41.6：话袋（Huadai AI 笔记）Open API 双向同步服务。
 *
 * 官方 API 文档：https://ihuadai.cn/desktop/openai
 * - API 根地址：`https://openapi.ihuadai.cn/open/api/v1`
 * - 认证请求头：`Authorization: Bearer <api_key>`
 * - 账号校验：`GET /open/api/v1/me`
 * - 文件夹列表：`GET /open/api/v1/folders`
 * - 文件夹笔记：`GET /open/api/v1/folders/{id}/notes?limit=50&cursor=...`（`0` 为未分类）
 * - 搜索笔记：`GET /open/api/v1/search?query=...&page=1&size=50`
 * - 新建笔记：`POST /open/api/v1/block/upload-block`（`type=1`, `content`, `create_time`, `folder_id`, `title`, `is_collect=0`, `is_todo=0`, `status=1`）
 * - 更新笔记：`POST /open/api/v1/block/update-block`（`unique_id`, `type=1`, `content`）
 */
data class HuadaiFolderItem(
    val id: String,
    val name: String,
    val parentId: String = "0",
)

data class HuadaiNoteItem(
    val uniqueId: String,
    val title: String,
    val content: String,
    val folderId: String = "0",
    val tags: List<String> = emptyList(),
    val updatedAtMs: Long = 0L,
)

data class HuadaiConfig(
    val apiOrigin: String = DEFAULT_API_ORIGIN,
    val apiKey: String = "",
    val accountLabel: String = "",
    val cachedFolders: List<HuadaiFolderItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String = apiOrigin.trim().trimEnd('/').ifBlank { DEFAULT_API_ORIGIN }

    fun isConfigured(): Boolean = apiKey.trim().isNotBlank()

    companion object {
        const val DEFAULT_API_ORIGIN = "https://openapi.ihuadai.cn"
        const val API_KEY_PORTAL_URL = "https://ihuadai.cn/desktop/openai"
    }
}

object HuadaiConfigStore {
    private const val PREF_NAME = "wantnote_huadai_prefs"
    private const val KEY_API_KEY_ENC = "huadai_apikey_enc"
    private const val KEY_META_JSON = "huadai_meta_json"
    private const val KEY_ALIAS = "wantnote_huadai_aes_v1"

    private val _state = MutableStateFlow(HuadaiConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<HuadaiConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): HuadaiConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val key = decryptSecret(prefs.getString(KEY_API_KEY_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, key)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: HuadaiConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY_ENC, encryptSecret(config.apiKey.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, HuadaiConfig())
    }

    internal fun toMetaJson(config: HuadaiConfig): String = JSONObject().apply {
        put("apiOrigin", config.resolvedOrigin())
        put("accountLabel", config.accountLabel)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedFolders", JSONArray().apply {
            config.cachedFolders.forEach { f ->
                put(JSONObject().apply {
                    put("id", f.id)
                    put("name", f.name)
                    put("parentId", f.parentId)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiKey: String): HuadaiConfig {
        if (raw.isBlank()) return HuadaiConfig(apiKey = apiKey)
        return runCatching {
            val o = JSONObject(raw)
            val folders = ArrayList<HuadaiFolderItem>()
            o.optJSONArray("cachedFolders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        folders += HuadaiFolderItem(
                            id = id,
                            name = name,
                            parentId = item.optString("parentId", "0").trim().ifBlank { "0" },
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
            HuadaiConfig(
                apiOrigin = o.optString("apiOrigin", HuadaiConfig.DEFAULT_API_ORIGIN)
                    .trim()
                    .ifBlank { HuadaiConfig.DEFAULT_API_ORIGIN },
                apiKey = apiKey,
                accountLabel = o.optString("accountLabel").trim(),
                cachedFolders = folders.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { HuadaiConfig(apiKey = apiKey) }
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

object HuadaiSyncService {
    const val ALL_FOLDERS_SENTINEL = "__ALL__"
    const val UNFILED_FOLDER_ID = "0"
    private val JSON_MT = "application/json".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanApiKey(raw: String): String {
        var s = raw.trim().trim('"', '\'', '`').trim()
        if (s.startsWith("Authorization:", ignoreCase = true)) {
            s = s.substring(14).trim()
        }
        if (s.startsWith("Bearer ", ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.trim('"', '\'', '`').trim()
    }

    internal fun normalizeSpaceKey(rawSpaceId: String?): String {
        val raw = rawSpaceId?.trim().orEmpty()
        return when {
            raw.isEmpty() ||
                raw.equals(ALL_FOLDERS_SENTINEL, ignoreCase = true) ||
                raw.equals("ALL", ignoreCase = true) ||
                raw.equals("DEFAULT", ignoreCase = true) ||
                raw.equals("__DEFAULT__", ignoreCase = true) -> ALL_FOLDERS_SENTINEL
            raw.equals("UNFILED", ignoreCase = true) -> UNFILED_FOLDER_ID
            else -> raw
        }
    }

    internal fun availableSpaceOptions(cfg: HuadaiConfig): List<Pair<String, String>> =
        listOf(
            ALL_FOLDERS_SENTINEL to "全部文件夹（含未分类）",
            UNFILED_FOLDER_ID to "未分类",
        ) + cfg.cachedFolders
            .filterNot { it.id == UNFILED_FOLDER_ID }
            .map { it.id to "📁 ${it.name}" }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * 兼容话袋返回的 Markdown 字符串或 Quill Delta JSON 数组（`[{"insert":"...","attributes":{...}}]`），统一转为标准 Markdown。
     */
    internal fun quillDeltaOrTextToMarkdown(raw: Any?): String {
        if (raw == null || raw == JSONObject.NULL) return ""
        val opsArray: JSONArray? = when (raw) {
            is JSONArray -> raw
            is JSONObject -> raw.optJSONArray("ops")
            is String -> {
                val trimmed = raw.trim()
                when {
                    trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull()
                    trimmed.startsWith("{") && trimmed.contains("\"ops\"") ->
                        runCatching { JSONObject(trimmed).optJSONArray("ops") }.getOrNull()
                    else -> return trimmed
                }
            }
            else -> return raw.toString().trim()
        }
        if (opsArray == null) return raw.toString().trim()

        val lines = ArrayList<String>()
        val curLine = StringBuilder()

        fun flushLine(lineAttrs: JSONObject?) {
            val content = curLine.toString()
            curLine.clear()
            if (lineAttrs != null) {
                val header = lineAttrs.optInt("header", 0)
                val list = lineAttrs.optString("list").lowercase()
                val blockquote = lineAttrs.optBoolean("blockquote", false)
                val codeBlock = lineAttrs.optBoolean("code-block", false)
                val formatted = when {
                    header in 1..6 -> "${"#".repeat(header)} ${content.trim()}"
                    list == "bullet" -> "- ${content.trim()}"
                    list == "ordered" -> "1. ${content.trim()}"
                    list == "checked" -> "- [x] ${content.trim()}"
                    list == "unchecked" -> "- [ ] ${content.trim()}"
                    blockquote -> "> ${content.trim()}"
                    codeBlock -> "    $content"
                    else -> content
                }
                lines += formatted
            } else {
                lines += content
            }
        }

        for (i in 0 until opsArray.length()) {
            val op = opsArray.optJSONObject(i) ?: continue
            val insertVal = op.opt("insert") ?: continue
            val attrs = op.optJSONObject("attributes")
            when (insertVal) {
                is String -> {
                    val parts = insertVal.split('\n')
                    for (pIdx in parts.indices) {
                        var chunk = parts[pIdx]
                        if (chunk.isNotEmpty() && attrs != null) {
                            val link = attrs.optString("link").trim()
                            if (attrs.optBoolean("code", false)) chunk = "`$chunk`"
                            if (attrs.optBoolean("bold", false)) chunk = "**$chunk**"
                            if (attrs.optBoolean("italic", false)) chunk = "*$chunk*"
                            if (attrs.optBoolean("strike", false)) chunk = "~~$chunk~~"
                            if (link.isNotBlank()) chunk = "[$chunk]($link)"
                        }
                        curLine.append(chunk)
                        if (pIdx < parts.lastIndex) {
                            flushLine(if (pIdx == 0 && parts.size == 2 && parts[0].isEmpty()) attrs else null)
                        }
                    }
                }
                is JSONObject -> {
                    val imgUrl = extractUrlFromAny(insertVal.opt("image"))
                        ?: extractUrlFromAny(insertVal.opt("img"))
                        ?: extractUrlFromAny(insertVal.opt("picture"))
                        ?: extractUrlFromAny(insertVal.opt("photo"))
                        ?: extractUrlFromAny(insertVal.opt("file"))
                        ?: extractUrlFromAny(insertVal.opt("attachment"))
                        ?: extractUrlFromAny(insertVal.opt("media"))
                    if (!imgUrl.isNullOrBlank()) {
                        curLine.append("\n\n![图片]($imgUrl)\n\n")
                    }
                }
            }
        }
        if (curLine.isNotEmpty()) {
            lines += curLine.toString()
        }
        return lines.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun checkResponse(root: JSONObject) {
        val code = root.optInt("code", 200)
        if (code == 200 || code == 0) return
        val msg = root.optString("message").ifBlank { root.optString("msg") }.trim()
        when (code) {
            400001 -> error("话袋 API Key 无效、过期或已撤销（$code）${if (msg.isNotBlank()) "：$msg" else ""}")
            400003 -> error("话袋无权限访问该资源（$code）${if (msg.isNotBlank()) "：$msg" else ""}")
            400024 -> error("话袋当前账号会员权益不足（$code）${if (msg.isNotBlank()) "：$msg" else ""}")
            else -> error("话袋接口错误（code=$code）${if (msg.isNotBlank()) "：$msg" else ""}")
        }
    }

    private fun getJson(origin: String, apiKey: String, pathAndQuery: String): JSONObject {
        val cleanKey = cleanApiKey(apiKey)
        require(cleanKey.isNotEmpty()) { "请先填写话袋 API Key" }
        val url = "${origin.trimEnd('/')}/open/api/v1$pathAndQuery"
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("话袋 API Key 无效或已过期（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                error("话袋请求失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            val root = JSONObject(raw)
            checkResponse(root)
            return root
        }
    }

    private fun postJson(origin: String, apiKey: String, path: String, payload: JSONObject): JSONObject {
        val cleanKey = cleanApiKey(apiKey)
        require(cleanKey.isNotEmpty()) { "请先填写话袋 API Key" }
        val url = "${origin.trimEnd('/')}/open/api/v1$path"
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Accept", "application/json")
            .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody(JSON_MT))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("话袋 API Key 无效或已过期（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                error("话袋请求失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            val root = JSONObject(raw)
            checkResponse(root)
            return root
        }
    }

    internal fun parseFoldersResponse(root: JSONObject): List<HuadaiFolderItem> {
        val out = ArrayList<HuadaiFolderItem>()
        fun walk(arr: JSONArray?, parentPrefix: String = "") {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                    .ifBlank { obj.optString("folder_id") }
                    .ifBlank { obj.optString("folderId") }
                    .trim()
                val rawName = obj.optString("name")
                    .ifBlank { obj.optString("folder_name") }
                    .ifBlank { obj.optString("title") }
                    .trim()
                val parentId = obj.optString("parent_id")
                    .ifBlank { obj.optString("parentId") }
                    .trim()
                    .ifBlank { "0" }
                val fullName = if (parentPrefix.isNotBlank() && rawName.isNotBlank()) "$parentPrefix/$rawName" else rawName
                if (id.isNotBlank() && fullName.isNotBlank()) {
                    out += HuadaiFolderItem(id = id, name = fullName, parentId = parentId)
                }
                walk(obj.optJSONArray("children") ?: obj.optJSONArray("sub_folders"), fullName)
            }
        }
        val dataObj = root.optJSONObject("data")
        val arr = dataObj?.optJSONArray("folders")
            ?: dataObj?.optJSONArray("list")
            ?: dataObj?.optJSONArray("items")
            ?: root.optJSONArray("data")
            ?: root.optJSONArray("folders")
        walk(arr)
        return out.distinctBy { it.id }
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

    private fun extractUrlFromAny(raw: Any?): String? {
        if (raw == null || raw == JSONObject.NULL) return null
        when (raw) {
            is String -> {
                val s = raw.trim()
                if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
                    return s
                }
                if (s.startsWith("//")) return "https:$s"
            }
            is JSONObject -> {
                val mime = raw.optString("mime").ifBlank { raw.optString("content_type") }.lowercase()
                val typeStr = raw.optString("type").lowercase()
                val isNonImage = mime.startsWith("audio/") || mime.startsWith("video/") ||
                    typeStr in setOf("audio", "voice", "video", "pdf", "doc", "docx")
                if (isNonImage) return null
                val urlKeys = listOf(
                    "url", "src", "image_url", "img_url", "imageUrl", "imgUrl",
                    "oss_url", "ossUrl", "cdn_url", "cdnUrl", "origin_url", "original_url",
                    "file_url", "fileUrl", "download_url", "downloadUrl", "pic_url", "picUrl",
                    "thumb_url", "thumbnail", "path", "link",
                )
                for (k in urlKeys) {
                    val v = raw.optString(k).trim()
                    if (v.startsWith("http://", ignoreCase = true) || v.startsWith("https://", ignoreCase = true)) {
                        return v
                    }
                    if (v.startsWith("//")) return "https:$v"
                }
            }
        }
        return null
    }

    internal fun extractStructuredImageUrls(o: JSONObject, obj: JSONObject): List<String> {
        val urls = LinkedHashSet<String>()
        fun collectFrom(source: JSONObject) {
            val singleKeys = listOf(
                "image", "image_url", "img_url", "imageUrl", "imgUrl",
                "cover", "cover_url", "coverUrl", "pic_url", "picUrl",
                "oss_url", "ossUrl", "file_url", "fileUrl",
            )
            for (k in singleKeys) {
                extractUrlFromAny(source.opt(k))?.let { urls += it }
            }
            val arrayKeys = listOf(
                "images", "imgs", "image_list", "img_list", "imageList", "imgList",
                "image_urls", "img_urls", "imageUrls", "imgUrls",
                "files", "file_list", "fileList", "attachments", "attachment_list", "attachmentList",
                "media", "media_list", "resources", "pictures", "photos",
            )
            for (k in arrayKeys) {
                val rawVal = source.opt(k)
                val arr: JSONArray? = when (rawVal) {
                    is JSONArray -> rawVal
                    is String -> if (rawVal.trim().startsWith("[")) runCatching { JSONArray(rawVal.trim()) }.getOrNull() else null
                    else -> null
                }
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        extractUrlFromAny(arr.opt(i))?.let { urls += it }
                    }
                }
            }
            val childKeys = listOf("children", "blocks", "sub_blocks", "subBlocks")
            for (ck in childKeys) {
                val cArr = source.optJSONArray(ck) ?: continue
                for (i in 0 until cArr.length()) {
                    val child = cArr.optJSONObject(i) ?: continue
                    collectFrom(child)
                }
            }
        }
        collectFrom(obj)
        if (o !== obj) collectFrom(o)
        return urls.toList()
    }

    internal fun parseNoteItem(o: JSONObject, fallbackFolderId: String = "0"): HuadaiNoteItem? {
        val obj = o.optJSONObject("block") ?: o.optJSONObject("note") ?: o
        val uid = obj.optString("unique_id")
            .ifBlank { obj.optString("block_unique_id") }
            .ifBlank { obj.optString("uniqueId") }
            .ifBlank { obj.optString("id") }
            .trim()
        if (uid.isBlank()) return null
        val baseContent = quillDeltaOrTextToMarkdown(
            obj.opt("content")
                ?: obj.opt("markdown")
                ?: obj.opt("text")
                ?: obj.opt("body"),
        )
        val extraImages = extractStructuredImageUrls(o, obj)
            .filter { url -> !baseContent.contains(url) }
        val content = if (extraImages.isEmpty()) {
            baseContent
        } else {
            buildString {
                if (baseContent.isNotBlank()) {
                    append(baseContent.trimEnd())
                    append("\n\n")
                }
                append(extraImages.joinToString("\n\n") { "![图片]($it)" })
            }.trim()
        }
        val rawTitle = obj.optString("title").ifBlank { obj.optString("name") }.trim()
        val title = rawTitle.ifBlank {
            content.lineSequence()
                .map { it.trim().trimStart('#', ' ', '-', '*') }
                .firstOrNull { it.isNotBlank() }
                ?.take(48)
                .orEmpty()
                .ifBlank { "话袋笔记" }
        }
        val folderId = obj.optString("folder_id")
            .ifBlank { obj.optString("folderId") }
            .trim()
            .ifBlank { fallbackFolderId }
        val tags = ArrayList<String>()
        val tagArr = obj.optJSONArray("block_tags") ?: obj.optJSONArray("tags")
        if (tagArr != null) {
            for (i in 0 until tagArr.length()) {
                val tObj = tagArr.optJSONObject(i)
                val tName = (tObj?.optString("name") ?: tObj?.optString("tag_name") ?: tagArr.optString(i))
                    .trim().trimStart('#').trim()
                if (tName.isNotBlank()) tags += tName
            }
        }
        val updatedAtMs = parseTimestampMs(
            obj.opt("update_time")
                ?: obj.opt("updated_at")
                ?: obj.opt("updateTime")
                ?: obj.opt("create_time")
                ?: obj.opt("created_at"),
        )
        return HuadaiNoteItem(
            uniqueId = uid,
            title = title,
            content = content,
            folderId = folderId,
            tags = tags.distinct(),
            updatedAtMs = updatedAtMs,
        )
    }

    suspend fun verifyAndFetchFolders(
        context: Context,
        rawApiKey: String,
        rawOrigin: String = HuadaiConfig.DEFAULT_API_ORIGIN,
    ): Result<List<HuadaiFolderItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val origin = rawOrigin.trim().trimEnd('/').ifBlank { HuadaiConfig.DEFAULT_API_ORIGIN }
            val key = cleanApiKey(rawApiKey)
            require(key.isNotBlank()) { "请填写话袋 API Key（可在 https://ihuadai.cn/desktop/openai 获取）" }

            val meRoot = getJson(origin, key, "/me")
            val meData = meRoot.optJSONObject("data") ?: meRoot
            val accountLabel = meData.optString("nickname")
                .ifBlank { meData.optString("username") }
                .ifBlank { meData.optString("name") }
                .ifBlank { meData.optString("phone") }
                .trim()

            val foldersRoot = getJson(origin, key, "/folders")
            val folders = parseFoldersResponse(foldersRoot)

            val cur = HuadaiConfigStore.load(context)
            HuadaiConfigStore.save(
                context,
                cur.copy(
                    apiOrigin = origin,
                    apiKey = key,
                    accountLabel = accountLabel,
                    cachedFolders = folders,
                ),
            )
            folders
        }
    }

    private fun fetchFolderNotes(
        origin: String,
        apiKey: String,
        folderId: String,
        maxPages: Int = 40,
    ): List<HuadaiNoteItem> {
        val collected = LinkedHashMap<String, HuadaiNoteItem>()
        var cursor = ""
        var page = 0
        val limit = 50
        while (page < maxPages) {
            val query = buildString {
                append("/folders/").append(folderId).append("/notes?limit=").append(limit)
                if (cursor.isNotBlank()) {
                    append("&cursor=").append(java.net.URLEncoder.encode(cursor, "UTF-8"))
                }
            }
            val root = getJson(origin, apiKey, query)
            val dataObj = root.optJSONObject("data")
            val arr = dataObj?.optJSONArray("notes")
                ?: dataObj?.optJSONArray("blocks")
                ?: dataObj?.optJSONArray("items")
                ?: dataObj?.optJSONArray("list")
                ?: root.optJSONArray("data")
            val before = collected.size
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val note = parseNoteItem(obj, fallbackFolderId = folderId) ?: continue
                    collected[note.uniqueId] = note
                }
            }
            val nextCursor = dataObj?.optString("next_cursor")
                ?.ifBlank { dataObj.optString("cursor") }
                ?.ifBlank { dataObj.optString("nextCursor") }
                ?.trim()
                .orEmpty()
            val hasMore = dataObj?.optBoolean("has_more", false) == true ||
                dataObj?.optBoolean("hasMore", false) == true ||
                (nextCursor.isNotBlank() && nextCursor != cursor)
            if (!hasMore || nextCursor.isBlank() || collected.size == before) {
                break
            }
            cursor = nextCursor
            page += 1
        }
        return collected.values.toList()
    }

    private fun listRemoteNotesForScope(
        origin: String,
        apiKey: String,
        spaceKey: String,
        cachedFolders: List<HuadaiFolderItem>,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<HuadaiNoteItem> {
        val norm = normalizeSpaceKey(spaceKey)
        if (norm != ALL_FOLDERS_SENTINEL) {
            return fetchFolderNotes(origin, apiKey, norm)
        }
        val folders = runCatching {
            parseFoldersResponse(getJson(origin, apiKey, "/folders"))
        }.getOrDefault(cachedFolders)
        val folderIds = (listOf(UNFILED_FOLDER_ID) + folders.map { it.id }).distinct()
        val all = LinkedHashMap<String, HuadaiNoteItem>()
        folderIds.forEachIndexed { idx, fid ->
            onProgress(
                (0.06f + 0.14f * ((idx + 1).toFloat() / folderIds.size.coerceAtLeast(1))).coerceAtMost(0.20f),
                "正在扫描话袋文件夹 (${idx + 1}/${folderIds.size})，已发现 ${all.size} 篇…",
            )
            runCatching { fetchFolderNotes(origin, apiKey, fid) }
                .getOrDefault(emptyList())
                .forEach { all[it.uniqueId] = it }
        }
        return all.values.toList()
    }

    internal fun buildUploadBlockPayload(
        title: String,
        bodyMarkdown: String,
        folderId: String?,
        createTimeSec: Long = System.currentTimeMillis() / 1000L,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val cleanBody = bodyMarkdown.trim().ifBlank { cleanTitle }
        val imageUrls = SyncImageResolver.extractRemoteImageUrls(cleanBody)
        return JSONObject().apply {
            put("type", 1)
            put("title", cleanTitle)
            put("content", cleanBody)
            put("create_time", createTimeSec)
            put("is_collect", 0)
            put("is_todo", 0)
            put("status", 1)
            if (imageUrls.isNotEmpty()) {
                put("images", JSONArray(imageUrls))
                put("img_urls", JSONArray(imageUrls))
            }
            val fidNum = folderId?.trim()?.toLongOrNull()
            if (fidNum != null && fidNum >= 0L) {
                put("folder_id", fidNum)
            }
        }
    }

    private fun uploadOrUpdateRemoteNote(
        origin: String,
        apiKey: String,
        existingUniqueId: String?,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceKey: String,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val finalBody = buildString {
            if (!bodyMarkdown.trimStart().startsWith("# $cleanTitle") && !bodyMarkdown.trimStart().startsWith(cleanTitle)) {
                append(cleanTitle).append("\n\n")
            }
            append(bodyMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
            val missingTags = cleanTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
            if (missingTags.isNotEmpty()) {
                append("\n\n").append(missingTags.joinToString(" ") { "#$it" })
            }
        }

        if (!existingUniqueId.isNullOrBlank()) {
            val imageUrls = SyncImageResolver.extractRemoteImageUrls(finalBody)
            val updatePayload = JSONObject().apply {
                put("unique_id", existingUniqueId)
                put("type", 1)
                put("content", finalBody)
                if (imageUrls.isNotEmpty()) {
                    put("images", JSONArray(imageUrls))
                    put("img_urls", JSONArray(imageUrls))
                }
            }
            postJson(origin, apiKey, "/block/update-block", updatePayload)
            return existingUniqueId
        }

        val normSpace = normalizeSpaceKey(spaceKey)
        val targetFolderId = if (normSpace == ALL_FOLDERS_SENTINEL) UNFILED_FOLDER_ID else normSpace
        val uploadPayload = buildUploadBlockPayload(
            title = cleanTitle,
            bodyMarkdown = finalBody,
            folderId = targetFolderId,
        )
        val resp = postJson(origin, apiKey, "/block/upload-block", uploadPayload)
        val dataObj = resp.optJSONObject("data") ?: resp
        return dataObj.optString("block_unique_id")
            .ifBlank { dataObj.optString("unique_id") }
            .ifBlank { dataObj.optString("uniqueId") }
            .ifBlank { dataObj.optString("id") }
            .trim()
            .ifBlank { "huadai_${System.currentTimeMillis()}" }
    }

    suspend fun manualPullFromFolder(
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
            remoteSpaceName = folderName.ifBlank { "全部文件夹" },
            localBoxName = targetBoxName.ifBlank { "话袋" },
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
            val cfg = HuadaiConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在话袋页面配置并验证 API Key" }

            val origin = cfg.resolvedOrigin()
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "话袋" }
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

            // 阶段 A：拉取（话袋 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.06f, "正在拉取话袋「${rule.remoteSpaceName.ifBlank { "全部文件夹" }}」笔记…")
                val remoteNotes = listRemoteNotesForScope(origin, cfg.apiKey, spaceKey, cfg.cachedFolders, onProgress)
                remoteNotes.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.uniqueId, n.title, n.content)
                }
                remoteCandidatesLoaded = true

                remoteNotes.forEachIndexed { idx, item ->
                    val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在导入话袋笔记 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                    val existing = byRemote[item.uniqueId]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null &&
                        item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                    ) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val rawBody = item.content.trim()
                    if (item.title.isBlank() && rawBody.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val body = SyncImageResolver.localizeRemoteImages(
                        context = context,
                        markdown = rawBody,
                        httpClient = httpClient,
                        extraHeaders = mapOf(
                            "Referer" to "https://ihuadai.cn/",
                            "Origin" to "https://ihuadai.cn",
                        ),
                        authHostHint = "ihuadai.cn",
                        bearerToken = cleanApiKey(cfg.apiKey),
                    )
                    val rHash = contentHash(item.title, body)

                    if (existing != null && existingLocalNote != null) {
                        val localMd = repository.loadContent(existingLocalNote)
                        val lHash = contentHash(SearchText.displayTitle(existingLocalNote), localMd)
                        val remoteChanged = rHash != existing.contentHash
                        val localChanged = lHash != existing.contentHash &&
                            existingLocalNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                        if (remoteChanged && (!localChanged || item.updatedAtMs >= existingLocalNote.updatedAt)) {
                            val updated = repository.saveMarkdown(existingLocalNote.id, item.title, body)
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                contentHash = rHash,
                            )
                            byRemote[item.uniqueId] = newMap
                            byLocal[existingLocalNote.id] = newMap
                            if (updated != null) localById[existingLocalNote.id] = updated
                            pulledUpdated += 1
                        } else {
                            skipped += 1
                        }
                        return@forEachIndexed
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
                            remoteId = item.uniqueId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.uniqueId] = newMap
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
                        remoteId = item.uniqueId,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.uniqueId] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → 话袋）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteNotesForScope(origin, cfg.apiKey, spaceKey, cfg.cachedFolders) }
                        .getOrDefault(emptyList())
                        .forEach { n ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.uniqueId, n.title, n.content)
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
                onProgress(0.64f, "正在将卡片盒「${box.name}」推送至话袋（共 ${filteredLocals.size} 条）…")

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
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }
                    val remoteId = uploadOrUpdateRemoteNote(
                        origin = origin,
                        apiKey = cfg.apiKey,
                        existingUniqueId = existing?.remoteId,
                        title = title,
                        bodyMarkdown = pushMd,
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
                    delay(80L)

                    val ratio = 0.66f + 0.32f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至话袋 (${idx + 1}/${filteredLocals.size})")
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

            HuadaiConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("话袋同步"))
            report
        }
    }

    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
        targetFolderId: String = UNFILED_FOLDER_ID,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = HuadaiConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 话袋」中配置 API Key" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            val (pushMd, _, unresolvedLocal) = SyncImageResolver.prepareMarkdownForRemotePush(context, md)
            if (unresolvedLocal > 0) {
                error("该笔记包含 $unresolvedLocal 张本地图片，话袋无法直接加载本地图片路径。请先在「设置 → 内容管理 → 图床设置」配置并启用图床后再发送。")
            }
            uploadOrUpdateRemoteNote(
                origin = cfg.resolvedOrigin(),
                apiKey = cfg.apiKey,
                existingUniqueId = null,
                title = title,
                bodyMarkdown = pushMd,
                tags = tags,
                spaceKey = targetFolderId,
            )
        }
    }
}
