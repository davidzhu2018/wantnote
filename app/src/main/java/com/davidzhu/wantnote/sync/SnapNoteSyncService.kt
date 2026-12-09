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
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.40.1：闪念笔记（SnapNote）双向同步服务。
 *
 * 基于《闪念笔记 HTTP 调用手册》：
 * - 服务地址：`http://<host>:<port>/snapnote/data-source`（默认端口 `31090`）
 * - 认证请求头：`Authorization: Bearer <st_xxx...>`
 * - 统一能力调用：`POST /snapnote/data-source/capabilities/call`
 *   - `snapnote.tag_tree`：获取完整多级标签树
 *   - `snapnote.memo_search`：按标签或日期范围分页检索笔记 UUID
 *   - `snapnote.memo_get_many` / `snapnote.memo_get(response_mode=readable)`：读取完整 Markdown 正文
 *   - `snapnote.memo_create` / `snapnote.memo_update`：创建与更新 Markdown 笔记及标签
 * - Token 经 Android Keystore AES-256-GCM 加密存储，接入 [SyncDeduplicator] 实现拉取与推送双向去重。
 */
data class SnapNoteTag(
    val uuid: String,
    val name: String,
    val fullPath: String = name,
)

data class SnapNoteMemoItem(
    val uuid: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val updatedMs: Long = 0L,
)

data class SnapNoteConfig(
    val host: String = "127.0.0.1",
    val port: String = "31090",
    val apiToken: String = "",
    val cachedTags: List<SnapNoteTag> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = host.trim().isNotBlank() && apiToken.trim().isNotBlank()
}

object SnapNoteConfigStore {
    private const val PREF_NAME = "wantnote_snapnote_prefs"
    private const val KEY_TOKEN_ENC = "snapnote_token_enc"
    private const val KEY_META_JSON = "snapnote_meta_json"
    private const val KEY_ALIAS = "wantnote_snapnote_token_aes"

    private val _state = MutableStateFlow<SnapNoteConfig?>(null)

    fun observe(context: Context): StateFlow<SnapNoteConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<SnapNoteConfig>
    }

    fun load(context: Context): SnapNoteConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: SnapNoteConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val encToken = if (config.apiToken.isBlank()) "" else encryptSecret(config.apiToken.trim())
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encToken)
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config.copy(apiToken = config.apiToken.trim())
    }

    fun clear(context: Context) {
        save(context, SnapNoteConfig())
    }

    internal fun toMetaJson(config: SnapNoteConfig): String = JSONObject().apply {
        put("host", config.host)
        put("port", config.port)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedTags", JSONArray().apply {
            config.cachedTags.forEach { t ->
                put(
                    JSONObject()
                        .put("uuid", t.uuid)
                        .put("name", t.name)
                        .put("fullPath", t.fullPath),
                )
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, token: String): SnapNoteConfig {
        if (raw.isBlank()) return SnapNoteConfig(apiToken = token)
        return runCatching {
            val o = JSONObject(raw)
            val tags = mutableListOf<SnapNoteTag>()
            o.optJSONArray("cachedTags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val uuid = item.optString("uuid").trim()
                    val name = item.optString("name").trim()
                    val fullPath = item.optString("fullPath").trim().ifBlank { name }
                    if (fullPath.isNotEmpty()) {
                        tags += SnapNoteTag(uuid = uuid.ifBlank { fullPath }, name = name.ifBlank { fullPath }, fullPath = fullPath)
                    }
                }
            }
            val rules = mutableListOf<ExternalSyncRule>()
            o.optJSONArray("rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(ExternalSyncRule::fromJsonObj)?.let { rules += it }
                }
            }
            val mappings = mutableListOf<ExternalNoteMapping>()
            o.optJSONArray("mappings")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(ExternalNoteMapping::fromJsonObj)?.let { mappings += it }
                }
            }
            SnapNoteConfig(
                host = o.optString("host", "127.0.0.1").trim().ifBlank { "127.0.0.1" },
                port = o.optString("port", "31090").trim().ifBlank { "31090" },
                apiToken = token,
                cachedTags = tags,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { SnapNoteConfig(apiToken = token) }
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

    private fun encryptSecret(plain: String): String {
        val key = getOrCreateKey()
        if (key != null) {
            runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                val ct = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
                return "gcm:" + Base64.encodeToString(iv + ct, Base64.NO_WRAP)
            }
        }
        return "b64:" + Base64.encodeToString(plain.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
    }

    private fun decryptSecret(stored: String): String {
        if (stored.isBlank()) return ""
        return when {
            stored.startsWith("gcm:") -> runCatching {
                val key = getOrCreateKey() ?: return ""
                val all = Base64.decode(stored.removePrefix("gcm:"), Base64.NO_WRAP)
                if (all.size <= 12) return ""
                val iv = all.copyOfRange(0, 12)
                val ct = all.copyOfRange(12, all.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), StandardCharsets.UTF_8)
            }.getOrDefault("")
            stored.startsWith("b64:") -> runCatching {
                String(Base64.decode(stored.removePrefix("b64:"), Base64.NO_WRAP), StandardCharsets.UTF_8)
            }.getOrDefault("")
            else -> stored
        }
    }
}

object SnapNoteSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    private val JSON_MT = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * 构造闪念笔记 HTTP 数据源根地址，例如 `http://192.168.3.106:31090/snapnote/data-source`。
     */
    internal fun buildDataSourceUrl(host: String, port: String): String {
        var h = host.trim().trimEnd('/')
        require(h.isNotEmpty()) { "请填写闪念笔记服务地址（例如 192.168.3.106 或 127.0.0.1）" }
        val hasScheme = h.startsWith("http://", ignoreCase = true) || h.startsWith("https://", ignoreCase = true)
        if (!hasScheme) {
            h = "http://$h"
        }
        if (h.endsWith("/snapnote/data-source", ignoreCase = true)) {
            return h
        }
        val cleanPort = port.trim()
        val afterScheme = h.substringAfter("://")
        val hostPart = afterScheme.substringBefore('/')
        val base = if (cleanPort.isNotEmpty() && !hostPart.contains(':')) {
            val scheme = h.substringBefore("://")
            val restPath = afterScheme.substringAfter('/', "")
            val prefix = "$scheme://$hostPart:$cleanPort"
            if (restPath.isBlank()) prefix else "$prefix/$restPath"
        } else {
            h
        }
        return "${base.trimEnd('/')}/snapnote/data-source"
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

    internal fun extractPayloadData(root: JSONObject): JSONObject {
        root.optJSONObject("structured_data")?.let { return it }
        root.optJSONObject("data")?.let { d ->
            d.optJSONObject("structured_data")?.let { return it }
            return d
        }
        root.optJSONObject("result")?.let { r ->
            r.optJSONObject("structured_data")?.let { return it }
            return r
        }
        return root
    }

    internal fun parseTagTree(root: JSONObject): List<SnapNoteTag> {
        val data = extractPayloadData(root)
        val items = data.optJSONArray("items")
            ?: data.optJSONArray("tags")
            ?: data.optJSONArray("tree")
            ?: JSONArray()
        val out = ArrayList<SnapNoteTag>()

        fun walk(arr: JSONArray, parentPath: String) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uuid = obj.optString("tag_uuid")
                    .ifBlank { obj.optString("uuid") }
                    .ifBlank { obj.optString("id") }
                    .trim()
                val name = obj.optString("tag_name")
                    .ifBlank { obj.optString("name") }
                    .trim()
                val explicitPath = obj.optString("full_path")
                    .ifBlank { obj.optString("path") }
                    .trim()
                val path = when {
                    explicitPath.isNotEmpty() -> explicitPath
                    parentPath.isNotEmpty() && name.isNotEmpty() -> "$parentPath/$name"
                    else -> name
                }
                if (path.isNotEmpty()) {
                    out += SnapNoteTag(
                        uuid = uuid.ifBlank { path },
                        name = name.ifBlank { path.substringAfterLast('/') },
                        fullPath = path,
                    )
                }
                val children = obj.optJSONArray("children") ?: obj.optJSONArray("sub_tags")
                if (children != null && children.length() > 0) {
                    walk(children, path)
                }
            }
        }
        walk(items, "")
        return out.distinctBy { it.fullPath }
    }

    internal fun parseMemoItem(obj: JSONObject): SnapNoteMemoItem? {
        val uuid = obj.optString("note_uuid")
            .ifBlank { obj.optString("uuid") }
            .ifBlank { obj.optString("id") }
            .trim()
        if (uuid.isEmpty()) return null

        val bodyObj = obj.optJSONObject("body")
        val rawBody = bodyObj?.optString("markdown").orEmpty().trim()
            .ifBlank { bodyObj?.optString("plain_text").orEmpty().trim() }
            .ifBlank { obj.optString("markdown").trim() }
            .ifBlank { obj.optString("content").trim() }
            .ifBlank { obj.optString("plain_text").trim() }
            .ifBlank { obj.optString("body_preview_text").trim() }
            .ifBlank { obj.optString("preview_text").trim() }

        val explicitTitle = obj.optString("title").trim()
        val firstLine = rawBody.lineSequence().firstOrNull { it.trim().isNotEmpty() }
            ?.trim()?.removePrefix("#")?.trim().orEmpty()
        val title = explicitTitle.ifBlank { firstLine.take(60) }.ifBlank { "闪念笔记" }

        val tags = mutableListOf<String>()
        fun collectTags(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i)
                val t = if (o != null) {
                    o.optString("full_path").ifBlank { o.optString("path") }
                        .ifBlank { o.optString("tag_name") }.ifBlank { o.optString("name") }.trim()
                } else {
                    arr.optString(i).trim()
                }
                if (t.isNotEmpty()) tags += t.removePrefix("#")
            }
        }
        collectTags(obj.optJSONArray("tag_names"))
        collectTags(obj.optJSONArray("tags"))

        val updatedMs = obj.optLong("updated_at_ms", 0L)
            .takeIf { it > 0L }
            ?: obj.optLong("content_update_at_ms", 0L).takeIf { it > 0L }
            ?: obj.optLong("created_at_ms", 0L)

        return SnapNoteMemoItem(
            uuid = uuid,
            title = title,
            content = rawBody,
            tags = tags.distinct(),
            updatedMs = updatedMs,
        )
    }

    internal fun buildMemoMarkdown(title: String, bodyMarkdown: String): String {
        val cleanTitle = title.trim()
        val cleanBody = bodyMarkdown.trim()
        if (cleanBody.isBlank()) return if (cleanTitle.isNotBlank()) "# $cleanTitle" else ""
        if (cleanTitle.isBlank()) return cleanBody
        val firstLine = cleanBody.lineSequence().firstOrNull { it.trim().isNotEmpty() }?.trim().orEmpty()
        if (firstLine.removePrefix("#").trim().equals(cleanTitle, ignoreCase = true)) {
            return cleanBody
        }
        return "# $cleanTitle\n\n$cleanBody"
    }

    internal fun buildMemoCreateArgs(
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceTagPath: String?,
    ): JSONObject {
        val md = buildMemoMarkdown(title, bodyMarkdown)
        val mergedTags = LinkedHashSet<String>()
        val normSpace = normalizeSpaceKey(spaceTagPath)
        if (normSpace != ALL_NOTES_SENTINEL) {
            mergedTags += normSpace.removePrefix("#")
        }
        tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.forEach { mergedTags += it }
        return JSONObject().apply {
            put("body", JSONObject().put("markdown", md.ifBlank { "想记笔记" }))
            if (mergedTags.isNotEmpty()) {
                put("tag_names", JSONArray().apply { mergedTags.forEach { put(it) } })
            }
        }
    }

    internal fun buildMemoUpdateArgs(
        noteUuid: String,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
        spaceTagPath: String?,
    ): JSONObject = buildMemoCreateArgs(title, bodyMarkdown, tags, spaceTagPath).apply {
        put("note_uuid", noteUuid)
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun checkResponseError(root: JSONObject) {
        if (root.optBoolean("ok", true) == false || root.optBoolean("is_error", false)) {
            val err = root.optString("error")
                .ifBlank { root.optString("message") }
                .ifBlank { root.optString("msg") }
                .trim()
            error("闪念笔记调用失败${if (err.isNotBlank()) "：$err" else ""}")
        }
        val errObj = root.optJSONObject("error")
        if (errObj != null) {
            val msg = errObj.optString("message").ifBlank { errObj.toString() }
            error("闪念笔记接口错误：$msg")
        }
    }

    private suspend fun getServiceInfo(baseUrl: String, token: String): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(baseUrl)
            .addHeader("Authorization", "Bearer ${token.trim()}")
            .addHeader("Accept", "application/json")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("闪念笔记 Token 无效或权限不足（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                error("无法连接闪念笔记服务（HTTP ${resp.code}）：${raw.take(160)}")
            }
            runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        }
    }

    private suspend fun callCapability(
        baseUrl: String,
        token: String,
        name: String,
        arguments: JSONObject = JSONObject(),
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("name", name)
            .put("arguments", arguments)
        val req = Request.Builder()
            .url("$baseUrl/capabilities/call")
            .addHeader("Authorization", "Bearer ${token.trim()}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MT))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 || resp.code == 403) {
                error("闪念笔记 Token 无效或该能力未开启（HTTP ${resp.code}）")
            }
            if (!resp.isSuccessful) {
                error("闪念笔记调用 $name 失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                error("闪念笔记返回非 JSON 响应：${raw.take(140)}")
            }
            checkResponseError(obj)
            obj
        }
    }

    /**
     * 1. 验证连接并拉取闪念笔记标签树。
     */
    suspend fun verifyAndFetchTags(
        context: Context,
        host: String,
        port: String,
        apiToken: String,
    ): Result<List<SnapNoteTag>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanToken = apiToken.trim()
            require(cleanToken.isNotEmpty()) { "请填写闪念笔记 Token（st_xxx...）" }
            val baseUrl = buildDataSourceUrl(host, port)
            getServiceInfo(baseUrl, cleanToken)
            val resp = callCapability(baseUrl, cleanToken, "snapnote.tag_tree", JSONObject())
            val tags = parseTagTree(resp)
            val cur = SnapNoteConfigStore.load(context)
            SnapNoteConfigStore.save(
                context,
                cur.copy(
                    host = host.trim(),
                    port = port.trim().ifBlank { "31090" },
                    apiToken = cleanToken,
                    cachedTags = tags,
                ),
            )
            tags
        }
    }

    private suspend fun searchMemoUuids(
        baseUrl: String,
        token: String,
        spaceKey: String,
    ): List<String> {
        val norm = normalizeSpaceKey(spaceKey)
        val uuids = LinkedHashSet<String>()
        for (page in 1..20) {
            val args = JSONObject().apply {
                put("page", page)
                put("num", 50)
                put("sort_field", "updated_at")
                put("sort_order", "desc")
                put("response_mode", "compact")
                if (norm == ALL_NOTES_SENTINEL) {
                    // 手册规定 memo_search 至少需要一个结构化条件，使用宽日期范围获取全部笔记
                    put("date_field", "updated_at")
                    put("date_from", "2000-01-01")
                    put("date_to", "2099-12-31")
                } else {
                    put("tag_names", JSONArray().put(norm))
                    put("include_descendants", true)
                }
            }
            val resp = callCapability(baseUrl, token, "snapnote.memo_search", args)
            val data = extractPayloadData(resp)
            val items = data.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val itObj = items.optJSONObject(i) ?: continue
                val id = itObj.optString("uuid").ifBlank { itObj.optString("note_uuid") }.trim()
                if (id.isNotEmpty()) uuids += id
            }
            val hasMore = data.optBoolean("has_more", false)
            if (!hasMore || items.length() == 0) break
            delay(50L)
        }
        return uuids.toList()
    }

    private suspend fun fetchRemoteMemos(
        baseUrl: String,
        token: String,
        spaceKey: String,
    ): List<SnapNoteMemoItem> {
        val uuids = searchMemoUuids(baseUrl, token, spaceKey)
        if (uuids.isEmpty()) return emptyList()
        val out = ArrayList<SnapNoteMemoItem>()
        for (chunk in uuids.chunked(20)) {
            val batchRes = runCatching {
                val resp = callCapability(
                    baseUrl,
                    token,
                    "snapnote.memo_get_many",
                    JSONObject()
                        .put("note_uuids", JSONArray().apply { chunk.forEach { put(it) } })
                        .put("response_mode", "readable"),
                )
                val data = extractPayloadData(resp)
                val arr = data.optJSONArray("items") ?: data.optJSONArray("notes") ?: JSONArray()
                val parsed = mutableListOf<SnapNoteMemoItem>()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(::parseMemoItem)?.let { parsed += it }
                }
                parsed
            }.getOrNull()

            if (batchRes != null && batchRes.isNotEmpty()) {
                out += batchRes
            } else {
                for (uid in chunk) {
                    runCatching {
                        val singleResp = callCapability(
                            baseUrl,
                            token,
                            "snapnote.memo_get",
                            JSONObject().put("note_uuid", uid).put("response_mode", "readable"),
                        )
                        val data = extractPayloadData(singleResp)
                        val itemObj = data.optJSONObject("item") ?: data
                        parseMemoItem(itemObj)
                    }.getOrNull()?.let { out += it }
                    delay(30L)
                }
            }
            delay(40L)
        }
        return out
    }

    /**
     * 2. 手动单向拉取闪念笔记至指定想记卡片盒。
     */
    suspend fun manualPullFromTag(
        context: Context,
        repository: NoteRepository,
        tagPath: String,
        tagDisplayName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_pull_snapnote",
            name = "手动拉取 ${tagDisplayName.ifBlank { "全部笔记" }}",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = normalizeSpaceKey(tagPath),
            remoteSpaceName = tagDisplayName.ifBlank { "全部笔记" },
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 3. 执行单条闪念笔记同步规则（PULL / PUSH / BIDIRECTIONAL）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = SnapNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 闪念笔记（SnapNote）」中配置地址与 Token" }
            val baseUrl = buildDataSourceUrl(cfg.host, cfg.port)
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
            val remoteCandidates = ArrayList<SyncDeduplicator.RemoteDocCandidate>()
            var remoteCandidatesLoaded = false

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // 阶段 A：拉取（闪念笔记 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.12f, "正在拉取闪念笔记「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」…")
                val remoteItems = fetchRemoteMemos(baseUrl, cfg.apiToken, spaceKey)
                remoteItems.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.uuid, n.title, n.content)
                }
                remoteCandidatesLoaded = true

                remoteItems.forEachIndexed { idx, item ->
                    val ratio = 0.16f + 0.44f * ((idx + 1).toFloat() / remoteItems.size.coerceAtLeast(1))
                    onProgress(ratio, "正在合并闪念笔记 (${idx + 1}/${remoteItems.size})")

                    val body = item.content.ifBlank { item.title }
                    val rHash = contentHash(item.title, body)
                    val existing = byRemote[item.uuid]
                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(localNote.title, localMd)
                            val remoteChanged = rHash != existing.contentHash &&
                                (item.updatedMs <= 0L || item.updatedMs >= existing.lastSyncedRemoteUpdatedMs)
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || item.updatedMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, item.title, body)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.uuid] = newMap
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
                            remoteId = item.uuid,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.uuid] = newMap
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
                        remoteId = item.uuid,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = item.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.uuid] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → 闪念笔记）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { fetchRemoteMemos(baseUrl, cfg.apiToken, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { n ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.uuid, n.title, n.content)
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
                onProgress(0.66f, "正在将卡片盒「${box.name}」推送至闪念笔记（共 ${filteredLocals.size} 条）…")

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
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }
                    val existing = byLocal[localNote.id]

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            callCapability(
                                baseUrl,
                                cfg.apiToken,
                                "snapnote.memo_update",
                                buildMemoUpdateArgs(existing.remoteId, title, md, tags, spaceKey),
                            )
                            val now = System.currentTimeMillis()
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[existing.remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(60L)
                        } else {
                            skipped += 1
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

                        val resp = callCapability(
                            baseUrl,
                            cfg.apiToken,
                            "snapnote.memo_create",
                            buildMemoCreateArgs(title, md, tags, spaceKey),
                        )
                        val data = extractPayloadData(resp)
                        val createdUuid = data.optString("note_uuid")
                            .ifBlank { data.optString("uuid") }
                            .ifBlank { data.optJSONObject("item")?.optString("uuid").orEmpty() }
                            .ifBlank { data.optJSONObject("note")?.optString("uuid").orEmpty() }
                            .trim()
                        val now = System.currentTimeMillis()
                        if (createdUuid.isNotEmpty()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = createdUuid,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[createdUuid] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(createdUuid, title, md)
                        }
                        pushedNew += 1
                        delay(60L)
                    }

                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至闪念笔记 (${idx + 1}/${filteredLocals.size})")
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

            SnapNoteConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("闪念笔记同步"))
            report
        }
    }

    /**
     * 4. 卡片长按「发送到闪念笔记（SnapNote）」单篇推送。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        tagPath: String,
        tagDisplayName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = SnapNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 闪念笔记（SnapNote）」中配置地址与 Token" }
            val baseUrl = buildDataSourceUrl(cfg.host, cfg.port)
            val spaceKey = normalizeSpaceKey(tagPath)

            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)

            val spaceMappings = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()
            val existing = spaceMappings[note.id]
            val finalUuid: String
            val actionLabel: String

            if (existing != null) {
                callCapability(
                    baseUrl,
                    cfg.apiToken,
                    "snapnote.memo_update",
                    buildMemoUpdateArgs(existing.remoteId, title, md, tags, spaceKey),
                )
                finalUuid = existing.remoteId
                actionLabel = "已更新"
            } else {
                val resp = callCapability(
                    baseUrl,
                    cfg.apiToken,
                    "snapnote.memo_create",
                    buildMemoCreateArgs(title, md, tags, spaceKey),
                )
                val data = extractPayloadData(resp)
                finalUuid = data.optString("note_uuid")
                    .ifBlank { data.optString("uuid") }
                    .ifBlank { data.optJSONObject("item")?.optString("uuid").orEmpty() }
                    .trim()
                actionLabel = "已新建"
            }

            val now = System.currentTimeMillis()
            if (finalUuid.isNotEmpty()) {
                spaceMappings[note.id] = ExternalNoteMapping(
                    localNoteId = note.id,
                    remoteId = finalUuid,
                    remoteSpaceId = spaceKey,
                    lastSyncedRemoteUpdatedMs = now,
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = lHash,
                )
            }
            val otherMappings = cfg.mappings.filterNot { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
            SnapNoteConfigStore.save(
                context,
                cfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = now),
            )
            val label = tagDisplayName.ifBlank { "全部笔记" }
            "已发送到闪念笔记「$label」（$actionLabel）"
        }
    }
}
