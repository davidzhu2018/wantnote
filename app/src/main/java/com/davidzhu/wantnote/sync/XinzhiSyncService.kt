package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.data.Tag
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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class XinzhiUser(
    val id: String,
    val name: String,
)

data class XinzhiContainer(
    val id: String,
    val title: String,
    val description: String = "",
    val custom: Boolean = true,
)

data class XinzhiNoteSummary(
    val id: String,
    val title: String,
    val contentPreview: String = "",
    val updatedMs: Long = 0L,
    val tagNames: List<String> = emptyList(),
)

data class XinzhiNoteDetail(
    val id: String,
    val title: String,
    val contentMarkdown: String,
    val updatedMs: Long = 0L,
    val tagNames: List<String> = emptyList(),
)

data class XinzhiConfig(
    val cliToken: String = "",
    val userId: String = "",
    val username: String = "",
    val defaultContainerId: String = "",
    val defaultContainerTitle: String = "",
    val lastSyncAt: Long = 0L,
    val syncedNoteIds: Set<String> = emptySet(),
    val cachedContainers: List<XinzhiContainer> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
) {
    fun isConfigured(): Boolean = cliToken.isNotBlank()
}

data class XinzhiBatchSyncResult(
    val pushedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val lastError: String = "",
)

/**
 * 0.38.7 / 0.38.8：新枝（Xinzhi）配置、CLI AccessToken 加密存储（Android Keystore AES-256-GCM）、
 * 自定义同步规则与双向映射状态持久化。
 */
object XinzhiConfigStore {
    private const val PREF_NAME = "wantnote_xinzhi_prefs"
    private const val KEY_TOKEN_ENC = "cli_token_enc"
    private const val KEY_META_JSON = "meta_json"
    private const val KEY_ALIAS = "wantnote_xinzhi_token_aes"

    private val _state = MutableStateFlow<XinzhiConfig?>(null)

    fun observe(context: Context): StateFlow<XinzhiConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<XinzhiConfig>
    }

    fun load(context: Context): XinzhiConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptToken(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: XinzhiConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val encToken = if (config.cliToken.isBlank()) "" else encryptToken(config.cliToken.trim())
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encToken)
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config.copy(cliToken = config.cliToken.trim())
    }

    fun clear(context: Context) {
        save(context, XinzhiConfig())
    }

    internal fun toMetaJson(config: XinzhiConfig): String {
        val obj = JSONObject()
        obj.put("userId", config.userId)
        obj.put("username", config.username)
        obj.put("defaultContainerId", config.defaultContainerId)
        obj.put("defaultContainerTitle", config.defaultContainerTitle)
        obj.put("lastSyncAt", config.lastSyncAt)
        obj.put("syncedNoteIds", JSONArray(config.syncedNoteIds.toList()))
        val arr = JSONArray()
        config.cachedContainers.forEach { c ->
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("title", c.title)
                    .put("description", c.description)
                    .put("custom", c.custom),
            )
        }
        obj.put("cachedContainers", arr)
        obj.put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        obj.put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
        return obj.toString()
    }

    internal fun parseMetaJson(raw: String, token: String): XinzhiConfig {
        if (raw.isBlank()) return XinzhiConfig(cliToken = token)
        return runCatching {
            val obj = JSONObject(raw)
            val synced = LinkedHashSet<String>()
            val syncedArr = obj.optJSONArray("syncedNoteIds")
            if (syncedArr != null) {
                for (i in 0 until syncedArr.length()) {
                    syncedArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { synced += it }
                }
            }
            val containers = mutableListOf<XinzhiContainer>()
            val cArr = obj.optJSONArray("cachedContainers")
            if (cArr != null) {
                for (i in 0 until cArr.length()) {
                    val item = cArr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val title = item.optString("title").trim()
                    if (id.isNotEmpty() && title.isNotEmpty()) {
                        containers += XinzhiContainer(
                            id = id,
                            title = title,
                            description = item.optString("description").trim(),
                            custom = item.optBoolean("custom", true),
                        )
                    }
                }
            }
            val rules = mutableListOf<ExternalSyncRule>()
            obj.optJSONArray("rules")?.let { rArr ->
                for (i in 0 until rArr.length()) {
                    rArr.optJSONObject(i)?.let(ExternalSyncRule::fromJsonObj)?.let { rules += it }
                }
            }
            val mappings = mutableListOf<ExternalNoteMapping>()
            obj.optJSONArray("mappings")?.let { mArr ->
                for (i in 0 until mArr.length()) {
                    mArr.optJSONObject(i)?.let(ExternalNoteMapping::fromJsonObj)?.let { mappings += it }
                }
            }
            XinzhiConfig(
                cliToken = token,
                userId = obj.optString("userId").trim(),
                username = obj.optString("username").trim(),
                defaultContainerId = obj.optString("defaultContainerId").trim(),
                defaultContainerTitle = obj.optString("defaultContainerTitle").trim(),
                lastSyncAt = obj.optLong("lastSyncAt", 0L),
                syncedNoteIds = synced,
                cachedContainers = containers,
                rules = rules,
                mappings = mappings,
            )
        }.getOrElse { XinzhiConfig(cliToken = token) }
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
 * 0.38.7 / 0.38.8：新枝（Xinzhi）双向同步与发送服务（基于官方 CLI OpenAPI：`https://api.xinzhi.zone/api`）。
 *
 * - 鉴权头：`X-CLI-Token`、`x-client: CLI`、`x-request-source: xinzhi-cli`
 * - 校验身份：`GET /cli/user/me`
 * - 拉取专辑列表：`GET /cli/container/list?pageIndex=1&pageSize=100`
 * - 拉取笔记列表：`GET /cli/note/list?pageIndex=1&pageSize=50&containerId=...`
 * - 获取笔记详情：`GET /cli/note?id=...`
 * - 创建文档笔记：`POST /cli/note/create-document`
 * - 原地更新笔记：`PUT /cli/note/update`
 */
object XinzhiSyncService {
    const val BASE_URL = "https://api.xinzhi.zone/api"
    const val WEB_URL = "https://www.xinzhi.zone"
    const val DEFAULT_CONTAINER_SENTINEL = "__DEFAULT__"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun buildRequest(token: String, url: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("X-CLI-Token", token.trim())
            .header("x-client", "CLI")
            .header("x-request-source", "xinzhi-cli")
    }

    internal fun parseEnvelopeData(rawBody: String): Result<Any?> {
        return runCatching {
            val obj = JSONObject(rawBody)
            if (!obj.optBoolean("success", false)) {
                val msg = obj.optString("msg").trim().ifBlank { "新枝接口返回失败" }
                error(msg)
            }
            obj.opt("data")
        }
    }

    internal fun parseContainerList(dataObj: JSONObject?): List<XinzhiContainer> {
        val list = dataObj?.optJSONArray("list") ?: return emptyList()
        val out = mutableListOf<XinzhiContainer>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            val title = item.optString("title").trim()
            if (id.isNotEmpty() && title.isNotEmpty()) {
                out += XinzhiContainer(
                    id = id,
                    title = title,
                    description = item.optString("description").trim(),
                    custom = item.optBoolean("custom", true),
                )
            }
        }
        return out
    }

    internal fun parseNoteList(data: Any?): List<XinzhiNoteSummary> {
        val arr = when (data) {
            is JSONArray -> data
            is JSONObject -> data.optJSONArray("list") ?: data.optJSONArray("items") ?: data.optJSONArray("records")
            else -> null
        } ?: return emptyList()
        val out = mutableListOf<XinzhiNoteSummary>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id").trim().ifBlank { item.optString("noteId").trim() }
            if (id.isEmpty()) continue
            val title = item.optString("title").trim()
            val preview = item.optString("content").trim()
                .ifBlank { item.optString("description").trim() }
                .ifBlank { item.optString("summary").trim() }
            val updatedMs = parseFlexibleTime(
                item.opt("editTime") ?: item.opt("updateTime") ?: item.opt("updatedAt") ?: item.opt("createTime"),
            )
            out += XinzhiNoteSummary(
                id = id,
                title = title,
                contentPreview = preview,
                updatedMs = updatedMs,
                tagNames = parseTagNames(item),
            )
        }
        return out
    }

    internal fun parseNoteDetail(data: Any?): XinzhiNoteDetail? {
        val item = data as? JSONObject ?: return null
        val id = item.optString("id").trim().ifBlank { item.optString("noteId").trim() }
        if (id.isEmpty()) return null
        val title = item.optString("title").trim()
        val md = item.optString("content").trim()
            .ifBlank { item.optString("markdown").trim() }
            .ifBlank { item.optString("body").trim() }
            .ifBlank { item.optString("text").trim() }
            .ifBlank { item.optString("description").trim() }
        val updatedMs = parseFlexibleTime(
            item.opt("editTime") ?: item.opt("updateTime") ?: item.opt("updatedAt") ?: item.opt("createTime"),
        )
        return XinzhiNoteDetail(
            id = id,
            title = title,
            contentMarkdown = md,
            updatedMs = updatedMs,
            tagNames = parseTagNames(item),
        )
    }

    private fun parseTagNames(item: JSONObject): List<String> {
        val out = mutableListOf<String>()
        item.optJSONArray("tagNames")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { out += it }
            }
        }
        item.optJSONArray("tags")?.let { arr ->
            for (i in 0 until arr.length()) {
                val elem = arr.opt(i)
                when (elem) {
                    is String -> elem.trim().takeIf { it.isNotEmpty() }?.let { out += it }
                    is JSONObject -> elem.optString("name").trim()
                        .ifBlank { elem.optString("title").trim() }
                        .takeIf { it.isNotEmpty() }?.let { out += it }
                }
            }
        }
        return out.distinct()
    }

    internal fun parseFlexibleTime(raw: Any?): Long {
        if (raw == null || raw == JSONObject.NULL) return 0L
        when (raw) {
            is Number -> {
                val v = raw.toLong()
                return if (v in 1L..9_999_999_999L) v * 1000L else v
            }
            is String -> {
                val s = raw.trim()
                if (s.isEmpty()) return 0L
                s.toLongOrNull()?.let { v ->
                    return if (v in 1L..9_999_999_999L) v * 1000L else v
                }
                val patterns = listOf(
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                    "yyyy-MM-dd'T'HH:mm:ssXXX",
                    "yyyy-MM-dd HH:mm:ss",
                    "yyyy-MM-dd",
                )
                for (p in patterns) {
                    runCatching {
                        val sdf = SimpleDateFormat(p, Locale.US).apply {
                            if (p.endsWith("'Z'")) timeZone = TimeZone.getTimeZone("UTC")
                        }
                        sdf.parse(s)?.time?.let { return it }
                    }
                }
            }
        }
        return 0L
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    internal fun buildCreateDocumentPayload(
        title: String,
        contentMarkdown: String,
        containerId: String?,
        tagNames: List<String>,
    ): JSONObject {
        val payload = JSONObject()
        payload.put("title", title.trim().ifBlank { "未命名笔记" })
        payload.put("content", contentMarkdown.trim())
        val cid = normalizeContainerId(containerId)
        if (cid.isNotEmpty()) {
            payload.put("containerId", cid)
        }
        val cleanTags = tagNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanTags.isNotEmpty()) {
            payload.put("tagNames", JSONArray(cleanTags))
        }
        return payload
    }

    internal fun buildUpdateNotePayload(
        remoteId: String,
        title: String,
        contentMarkdown: String,
        containerId: String?,
        tagNames: List<String>,
    ): JSONObject {
        val payload = JSONObject()
        payload.put("id", remoteId.trim())
        payload.put("title", title.trim().ifBlank { "未命名笔记" })
        payload.put("content", contentMarkdown.trim())
        val cid = normalizeContainerId(containerId)
        if (cid.isNotEmpty()) {
            payload.put("containerId", cid)
        }
        val cleanTags = tagNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanTags.isNotEmpty()) {
            payload.put("tagNames", JSONArray(cleanTags))
        }
        return payload
    }

    private fun normalizeContainerId(containerId: String?): String {
        val raw = containerId?.trim().orEmpty()
        return if (raw.isEmpty() || raw.equals(DEFAULT_CONTAINER_SENTINEL, ignoreCase = true) || raw.equals("ALL", ignoreCase = true) || raw.equals("__ALL__", ignoreCase = true) || raw.equals("DEFAULT", ignoreCase = true)) "" else raw
    }

    private fun extractCreatedNoteId(data: Any?): String {
        val obj = data as? JSONObject ?: return ""
        return obj.optString("id").trim()
            .ifBlank { obj.optString("noteId").trim() }
            .ifBlank { obj.optJSONObject("note")?.optString("id").orEmpty().trim() }
    }

    suspend fun verifyTokenAndFetchUser(token: String): Result<XinzhiUser> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isEmpty()) return@withContext Result.failure(IllegalArgumentException("请先粘贴新枝 CLI AccessToken"))
        runCatching {
            val req = buildRequest(clean, "$BASE_URL/cli/user/me").get().build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("连接新枝失败（HTTP ${resp.code}），请检查 CLI AccessToken 是否正确")
                }
                val data = parseEnvelopeData(raw).getOrThrow() as? JSONObject
                    ?: error("新枝返回的用户信息为空")
                val id = data.optString("id").trim().ifBlank { data.optString("userId").trim() }
                val name = data.optString("name").trim()
                    .ifBlank { data.optString("nickname").trim() }
                    .ifBlank { "新枝用户" }
                XinzhiUser(id = id, name = name)
            }
        }
    }

    suspend fun fetchContainers(token: String): Result<List<XinzhiContainer>> = withContext(Dispatchers.IO) {
        val clean = token.trim()
        if (clean.isEmpty()) return@withContext Result.failure(IllegalArgumentException("请先连接新枝"))
        runCatching {
            val all = mutableListOf<XinzhiContainer>()
            var page = 1
            while (page <= 5) {
                val url = "$BASE_URL/cli/container/list?pageIndex=$page&pageSize=100"
                val req = buildRequest(clean, url).get().build()
                val batch = http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("拉取新枝专辑失败（HTTP ${resp.code}）")
                    }
                    val data = parseEnvelopeData(raw).getOrThrow() as? JSONObject
                    parseContainerList(data)
                }
                if (batch.isEmpty()) break
                all += batch
                if (batch.size < 100) break
                page += 1
            }
            all.distinctBy { it.id }
        }
    }

    private suspend fun listRemoteNotes(
        token: String,
        containerId: String?,
    ): List<XinzhiNoteSummary> {
        val all = mutableListOf<XinzhiNoteSummary>()
        val cid = normalizeContainerId(containerId)
        var page = 1
        while (page <= 20) {
            val sb = StringBuilder("$BASE_URL/cli/note/list?pageIndex=$page&pageSize=50")
            if (cid.isNotEmpty()) {
                sb.append("&containerId=").append(URLEncoder.encode(cid, "UTF-8"))
            }
            val req = buildRequest(token, sb.toString()).get().build()
            val batch = http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("拉取新枝笔记列表失败（HTTP ${resp.code}）")
                }
                val data = parseEnvelopeData(raw).getOrThrow()
                parseNoteList(data)
            }
            if (batch.isEmpty()) break
            all += batch
            if (batch.size < 50) break
            page += 1
            delay(80L)
        }
        return all.distinctBy { it.id }
    }

    private fun fetchRemoteNoteDetail(token: String, noteId: String): XinzhiNoteDetail? {
        val url = "$BASE_URL/cli/note?id=${URLEncoder.encode(noteId.trim(), "UTF-8")}"
        val req = buildRequest(token, url).get().build()
        return http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("获取新枝笔记详情失败（HTTP ${resp.code}）")
            }
            val data = parseEnvelopeData(raw).getOrThrow()
            parseNoteDetail(data)
        }
    }

    suspend fun sendNoteToContainer(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<Tag>,
        containerId: String,
        containerTitle: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = XinzhiConfigStore.load(context)
        if (!cfg.isConfigured()) {
            return@withContext Result.failure(IllegalStateException("请先在「设置 → 生态互联 → 新枝」中连接 CLI AccessToken"))
        }
        val cleanContent = contentMarkdown.trim().ifBlank { note.body.trim() }
        val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
        if (cleanContent.isBlank() && title.isBlank()) {
            return@withContext Result.failure(IllegalStateException("笔记内容为空，无法发送到新枝"))
        }
        runCatching {
            val payload = buildCreateDocumentPayload(
                title = title,
                contentMarkdown = cleanContent.ifBlank { title },
                containerId = containerId,
                tagNames = tags.map { it.path },
            )
            val req = buildRequest(cfg.cliToken, "$BASE_URL/cli/note/create-document")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .build()
            val createdId = http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("发送到新枝失败（HTTP ${resp.code}）")
                }
                extractCreatedNoteId(parseEnvelopeData(raw).getOrThrow())
            }
            val now = System.currentTimeMillis()
            val spaceKey = containerId.trim().ifBlank { DEFAULT_CONTAINER_SENTINEL }
            val nextMappings = if (createdId.isNotEmpty()) {
                val without = cfg.mappings.filterNot { it.localNoteId == note.id && it.remoteSpaceId == spaceKey }
                without + ExternalNoteMapping(
                    localNoteId = note.id,
                    remoteId = createdId,
                    remoteSpaceId = spaceKey,
                    lastSyncedRemoteUpdatedMs = now,
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = contentHash(title, cleanContent),
                )
            } else {
                cfg.mappings
            }
            val updated = cfg.copy(
                lastSyncAt = now,
                syncedNoteIds = cfg.syncedNoteIds + note.id,
                mappings = nextMappings,
            )
            XinzhiConfigStore.save(context, updated)
            val label = containerTitle.trim().ifBlank { "默认暂存箱" }
            "已发送到新枝「$label」"
        }
    }

    /**
     * 0.38.8：手动从新枝指定专辑单向拉取到想记卡片盒。
     */
    suspend fun manualPullFromContainer(
        context: Context,
        repository: NoteRepository,
        containerId: String,
        containerTitle: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_xinzhi_pull",
            name = "手动拉取：${containerTitle.ifBlank { "默认暂存箱" }}",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = containerId.trim().ifBlank { DEFAULT_CONTAINER_SENTINEL },
            remoteSpaceName = containerTitle.trim().ifBlank { "默认暂存箱" },
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 0.38.8：执行单条新枝自定义同步规则（支持 PULL / PUSH / BIDIRECTIONAL，参考语雀双向同步方案）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = XinzhiConfigStore.load(context)
            require(cfg.isConfigured()) { "请先连接新枝 CLI AccessToken" }
            val spaceKey = rule.remoteSpaceId.trim().ifBlank { DEFAULT_CONTAINER_SENTINEL }

            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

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
            val syncedSet = cfg.syncedNoteIds.toMutableSet()

            // 阶段 A：拉取（PULL 或 BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.10f, "正在获取新枝「${rule.remoteSpaceName.ifBlank { "默认暂存箱" }}」笔记列表…")
                val summaries = listRemoteNotes(cfg.cliToken, spaceKey)
                summaries.forEach { s -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(s.id, s.title, s.contentPreview) }
                remoteCandidatesLoaded = true
                summaries.forEachIndexed { idx, sum ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / summaries.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取新枝笔记 (${idx + 1}/${summaries.size})：${sum.title.ifBlank { "笔记" }.take(18)}")

                    val existing = byRemote[sum.id]
                    if (existing != null && sum.updatedMs > 0L && sum.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val detail = runCatching { fetchRemoteNoteDetail(cfg.cliToken, sum.id) }.getOrNull()
                    val remoteTitle = detail?.title?.ifBlank { sum.title }.orEmpty().ifBlank { "新枝笔记" }
                    val remoteMd = detail?.contentMarkdown?.ifBlank { sum.contentPreview }.orEmpty()
                    val remoteTs = (detail?.updatedMs ?: 0L).takeIf { it > 0L } ?: sum.updatedMs
                    val remoteTags = (detail?.tagNames.orEmpty() + sum.tagNames).distinct()
                    if (remoteMd.isBlank() && remoteTitle == "新枝笔记") {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(remoteTitle, remoteMd)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || remoteTs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, remoteTitle, remoteMd)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = remoteTs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[sum.id] = newMap
                                byLocal[localNote.id] = newMap
                                if (updated != null) localById[localNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            delay(60L)
                            return@forEachIndexed
                        }
                    }

                    val dup = localIndex.findDuplicate(
                        title = remoteTitle,
                        body = remoteMd,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = sum.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = remoteTs,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[sum.id] = newMap
                        byLocal[dup.id] = newMap
                        syncedSet += dup.id
                        skipped += 1
                        delay(60L)
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, remoteTitle, remoteMd) ?: created
                    remoteTags.forEach { t ->
                        runCatching { repository.addTagToNote(saved.id, t) }
                    }
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = sum.id,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = remoteTs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[sum.id] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, remoteMd)
                    syncedSet += saved.id
                    pulledNew += 1
                    delay(60L)
                }
            }

            // 阶段 B：推送（PUSH 或 BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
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
                onProgress(0.65f, "正在检查本地卡片盒「${box.name}」变更（共 ${filteredLocals.size} 条）…")
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteNotes(cfg.cliToken, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { s -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(s.id, s.title, s.contentPreview) }
                    remoteCandidatesLoaded = true
                }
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
                    if (existing == null) {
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
                            syncedSet += localNote.id
                            skipped += 1
                            return@forEachIndexed
                        }
                    }
                    val tagNames = repository.getTagsForNote(localNote.id).map { it.path }

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            val payload = buildUpdateNotePayload(
                                remoteId = existing.remoteId,
                                title = title,
                                contentMarkdown = md.ifBlank { title },
                                containerId = spaceKey,
                                tagNames = tagNames,
                            )
                            val req = buildRequest(cfg.cliToken, "$BASE_URL/cli/note/update")
                                .put(payload.toString().toRequestBody(JSON_MEDIA))
                                .build()
                            http.newCall(req).execute().use { resp ->
                                val raw = resp.body?.string().orEmpty()
                                if (!resp.isSuccessful) error("更新新枝笔记失败（HTTP ${resp.code}）")
                                parseEnvelopeData(raw).getOrThrow()
                            }
                            val now = System.currentTimeMillis()
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[existing.remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            syncedSet += localNote.id
                            pushedUpdated += 1
                            delay(80L)
                        } else {
                            skipped += 1
                        }
                    } else {
                        val payload = buildCreateDocumentPayload(
                            title = title,
                            contentMarkdown = md.ifBlank { title },
                            containerId = spaceKey,
                            tagNames = tagNames,
                        )
                        val req = buildRequest(cfg.cliToken, "$BASE_URL/cli/note/create-document")
                            .post(payload.toString().toRequestBody(JSON_MEDIA))
                            .build()
                        val createdId = http.newCall(req).execute().use { resp ->
                            val raw = resp.body?.string().orEmpty()
                            if (!resp.isSuccessful) error("推送到新枝失败（HTTP ${resp.code}）")
                            extractCreatedNoteId(parseEnvelopeData(raw).getOrThrow())
                        }
                        val now = System.currentTimeMillis()
                        if (createdId.isNotEmpty()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = createdId,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[createdId] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(createdId, title, md)
                        }
                        syncedSet += localNote.id
                        pushedNew += 1
                        delay(80L)
                    }
                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至新枝 (${idx + 1}/${filteredLocals.size})")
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

            XinzhiConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    syncedNoteIds = syncedSet,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("新枝同步"))
            report
        }
    }

    /**
     * 0.38.7：从想记单向批量同步笔记到新枝指定专辑（自动跳过伴生 Tab 笔记，支持增量去重）。
     */
    suspend fun syncNotesToContainer(
        context: Context,
        repository: NoteRepository,
        sourceBoxId: String?,
        containerId: String,
        containerTitle: String,
        skipAlreadySynced: Boolean = true,
        onProgress: (processed: Int, total: Int, currentTitle: String) -> Unit = { _, _, _ -> },
    ): Result<XinzhiBatchSyncResult> = withContext(Dispatchers.IO) {
        val cfg = XinzhiConfigStore.load(context)
        if (!cfg.isConfigured()) {
            return@withContext Result.failure(IllegalStateException("请先连接新枝 CLI AccessToken"))
        }
        runCatching {
            val allNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                .filter { sourceBoxId.isNullOrBlank() || it.boxId == sourceBoxId }

            val allTagsById = repository.getAllTags().associateBy { it.id }
            val crossRefs = repository.getAllCrossRefs()
            val tagsByNoteId = crossRefs.groupBy({ it.noteId }, { allTagsById[it.tagId] })
                .mapValues { (_, list) -> list.filterNotNull() }

            var pushed = 0
            var skipped = 0
            var failed = 0
            var lastErr = ""
            val syncedSet = cfg.syncedNoteIds.toMutableSet()

            val total = allNotes.size
            allNotes.forEachIndexed { idx, note ->
                val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                onProgress(idx + 1, total, title)
                if (skipAlreadySynced && note.id in syncedSet) {
                    skipped += 1
                    return@forEachIndexed
                }
                val md = repository.loadContent(note).ifBlank { note.body }.trim()
                if (md.isBlank()) {
                    skipped += 1
                    return@forEachIndexed
                }
                val payload = buildCreateDocumentPayload(
                    title = title,
                    contentMarkdown = md,
                    containerId = containerId,
                    tagNames = tagsByNoteId[note.id].orEmpty().map { it.path },
                )
                val req = buildRequest(cfg.cliToken, "$BASE_URL/cli/note/create-document")
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .build()
                runCatching {
                    http.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        parseEnvelopeData(raw).getOrThrow()
                    }
                }.onSuccess {
                    pushed += 1
                    syncedSet += note.id
                }.onFailure { err ->
                    failed += 1
                    lastErr = err.message ?: "同步失败"
                }
            }

            XinzhiConfigStore.save(
                context,
                cfg.copy(
                    defaultContainerId = containerId,
                    defaultContainerTitle = containerTitle,
                    lastSyncAt = if (pushed > 0) System.currentTimeMillis() else cfg.lastSyncAt,
                    syncedNoteIds = syncedSet,
                ),
            )
            XinzhiBatchSyncResult(
                pushedCount = pushed,
                skippedCount = skipped,
                failedCount = failed,
                lastError = lastErr,
            )
        }
    }
}
