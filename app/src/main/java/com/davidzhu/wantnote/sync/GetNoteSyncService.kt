package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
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

/**
 * 0.37.7：得到大脑（原 Get 笔记）OpenAPI 双向同步与自定义规则引擎。
 * 官方文档：https://doc.biji.com/docs/WOxgwObNNiyMHWk1dl0cJqSxnEd
 * Base URL：https://openapi.biji.com
 * 鉴权头：Authorization: gk_live_xxxxx, X-Client-ID: cli_xxxxx
 */
data class GetNoteTopic(
    val topicId: String,
    val name: String,
    val description: String = "",
    val noteCount: Int = 0,
    val readOnly: Boolean = false,
)

data class GetNoteItem(
    val noteId: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val updatedMs: Long = 0L,
)

data class GetNoteConfig(
    val apiKey: String = "",
    val clientId: String = "",
    val cachedTopics: List<GetNoteTopic> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = apiKey.trim().isNotBlank() && clientId.trim().isNotBlank()

    fun toJson(): String = JSONObject().apply {
        put("apiKey", apiKey)
        put("clientId", clientId)
        put("lastSyncAt", lastSyncAt)
        put("cachedTopics", JSONArray().apply {
            cachedTopics.forEach { t ->
                put(JSONObject().apply {
                    put("topicId", t.topicId)
                    put("name", t.name)
                    put("description", t.description)
                    put("noteCount", t.noteCount)
                    put("readOnly", t.readOnly)
                })
            }
        })
        put("rules", JSONArray().apply { rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    companion object {
        const val API_BASE = "https://openapi.biji.com"
        const val DOCS_URL = "https://doc.biji.com/docs/WOxgwObNNiyMHWk1dl0cJqSxnEd"
        const val ALL_NOTES_TOPIC_ID = "__all_notes__"

        fun fromJson(raw: String?): GetNoteConfig {
            if (raw.isNullOrBlank()) return GetNoteConfig()
            return runCatching {
                val o = JSONObject(raw)
                val topics = mutableListOf<GetNoteTopic>()
                o.optJSONArray("cachedTopics")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val t = arr.optJSONObject(i) ?: continue
                        val id = t.optString("topicId").trim()
                        if (id.isNotBlank()) {
                            topics += GetNoteTopic(
                                topicId = id,
                                name = t.optString("name").ifBlank { id },
                                description = t.optString("description"),
                                noteCount = t.optInt("noteCount", 0),
                                readOnly = t.optBoolean("readOnly", false),
                            )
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
                GetNoteConfig(
                    apiKey = o.optString("apiKey"),
                    clientId = o.optString("clientId"),
                    cachedTopics = topics,
                    rules = rules,
                    mappings = mappings,
                    lastSyncAt = o.optLong("lastSyncAt", 0L),
                )
            }.getOrDefault(GetNoteConfig())
        }
    }
}

object GetNoteConfigStore {
    private const val PREFS_NAME = "wantnote_getnote_config"
    private const val KEY_ENC = "getnote_cfg_enc"
    private const val KEY_FALLBACK = "getnote_cfg_json"
    private const val KEYSTORE_ALIAS = "wantnote_getnote_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(GetNoteConfig())

    fun observe(context: Context): StateFlow<GetNoteConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): GetNoteConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun save(context: Context, config: GetNoteConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = config.toJson()
        val enc = runCatching { encrypt(json) }.getOrNull()
        if (enc != null) {
            prefs.edit().putString(KEY_ENC, enc).remove(KEY_FALLBACK).apply()
        } else {
            prefs.edit().putString(KEY_FALLBACK, json).apply()
        }
        loaded = true
        _state.value = config
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enc = prefs.getString(KEY_ENC, null)
            val raw = if (!enc.isNullOrBlank()) {
                runCatching { decrypt(enc) }.getOrNull()
            } else {
                prefs.getString(KEY_FALLBACK, null)
            }
            _state.value = GetNoteConfig.fromJson(raw)
            loaded = true
        }
    }

    private fun getOrCreateKey(): SecretKey {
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

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + bytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(bytes, 0, combined, 1 + iv.size, bytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val bytes = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }
}

object GetNoteSyncService {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private fun friendlyError(code: Int, message: String): String = when (code) {
        10000 -> "参数错误${if (message.isNotBlank()) "：$message" else ""}"
        10001 -> "得到大脑 API Key 或 Client ID 鉴权失败，请检查配置"
        10100 -> "目标知识库或笔记不存在"
        10201 -> "当前账号非得到大脑会员，需开通会员后使用 OpenAPI"
        10202, 42900 -> "触发得到大脑 API 限流或配额上限，请稍后重试"
        else -> message.ifBlank { "得到大脑接口请求失败（错误码：$code）" }
    }

    private suspend fun executeApi(
        apiKey: String,
        clientId: String,
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
    ): JSONObject {
        val key = apiKey.trim()
        val cid = clientId.trim()
        require(key.isNotBlank() && cid.isNotBlank()) { "请先填写得到大脑 API Key 与 X-Client-ID" }
        val url = "${GetNoteConfig.API_BASE}$path"
        val mediaType = "application/json; charset=utf-8".toMediaType()
        var attempt = 0
        while (true) {
            attempt += 1
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", key)
                .header("X-Client-ID", cid)
                .header("Accept", "application/json")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((bodyJson?.toString() ?: "{}").toRequestBody(mediaType))
                else -> error("Unsupported HTTP method: $method")
            }
            val (httpCode, retryAfter, rawBody) = http.newCall(builder.build()).execute().use { resp ->
                Triple(resp.code, resp.header("Retry-After")?.toLongOrNull() ?: 2L, resp.body?.string().orEmpty())
            }
            if (httpCode == 429 && attempt <= 3) {
                delay(retryAfter.coerceIn(1L, 6L) * 1000L)
                continue
            }
            val json = runCatching { JSONObject(rawBody) }.getOrNull()
                ?: error("得到大脑接口返回异常（HTTP $httpCode）")
            val ok = httpCode in 200..299 &&
                (json.optBoolean("success", false) || json.optInt("code", -1) == 0 || (json.has("data") && !json.has("error")))
            if (ok) return json
            val errCode = json.optInt("code", json.optJSONObject("error")?.optInt("code", httpCode) ?: httpCode)
            val errMsg = json.optString("message")
                .ifBlank { json.optJSONObject("error")?.optString("message").orEmpty() }
            error(friendlyError(errCode, errMsg))
        }
    }

    /** 1. 验证凭据并拉取知识库列表（我的知识库 + 订阅知识库 + 虚拟「全部笔记」）。 */
    suspend fun verifyAndFetchTopics(
        apiKey: String,
        clientId: String,
    ): Result<List<GetNoteTopic>> = withContext(Dispatchers.IO) {
        runCatching {
            val ownResp = executeApi(apiKey, clientId, "GET", "/open/api/v1/resource/knowledge/list?page=1")
            val ownTopics = parseTopicsResponse(ownResp, readOnly = false)
            val subTopics = runCatching {
                val subResp = executeApi(apiKey, clientId, "GET", "/open/api/v1/resource/knowledge/subscribe/list?page=1")
                parseTopicsResponse(subResp, readOnly = true)
            }.getOrDefault(emptyList())

            val allEntry = GetNoteTopic(
                topicId = GetNoteConfig.ALL_NOTES_TOPIC_ID,
                name = "全部笔记（不限知识库）",
                description = "同步得到大脑中的全部笔记",
            )
            (listOf(allEntry) + ownTopics + subTopics).distinctBy { it.topicId }
        }
    }

    internal fun parseTopicsResponse(resp: JSONObject, readOnly: Boolean = false): List<GetNoteTopic> {
        val data = resp.optJSONObject("data") ?: return emptyList()
        val arr = data.optJSONArray("topics") ?: data.optJSONArray("list") ?: return emptyList()
        val out = mutableListOf<GetNoteTopic>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("topic_id").trim().ifBlank { o.optString("id").trim() }
            if (id.isNotBlank()) {
                out += GetNoteTopic(
                    topicId = id,
                    name = o.optString("name").trim().ifBlank { id },
                    description = o.optString("description").trim(),
                    noteCount = o.optJSONObject("stats")?.optInt("note_count", 0) ?: 0,
                    readOnly = readOnly,
                )
            }
        }
        return out
    }

    internal fun parseNoteListResponse(resp: JSONObject): Triple<List<GetNoteItem>, Boolean, String> {
        val data = resp.optJSONObject("data") ?: return Triple(emptyList(), false, "")
        val arr = data.optJSONArray("notes") ?: data.optJSONArray("list") ?: JSONArray()
        val out = mutableListOf<GetNoteItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("note_id").trim().ifBlank { o.optString("id").trim() }
            if (id.isBlank()) continue
            val tags = mutableListOf<String>()
            o.optJSONArray("tags")?.let { tArr ->
                for (j in 0 until tArr.length()) {
                    val item = tArr.opt(j)
                    when (item) {
                        is String -> if (item.isNotBlank()) tags += item.trim()
                        is JSONObject -> item.optString("name").trim().takeIf { it.isNotBlank() }?.let { tags += it }
                    }
                }
            }
            val body = buildString {
                val base = o.optString("content").trim()
                if (base.isNotBlank()) append(base)
                val audioText = o.optJSONObject("audio")?.optString("original").orEmpty().trim()
                if (audioText.isNotBlank() && audioText !in base) {
                    if (isNotEmpty()) append("\n\n")
                    append("## 语音转写\n\n").append(audioText)
                }
                val webContent = o.optJSONObject("web_page")?.optString("content").orEmpty().trim()
                if (webContent.isNotBlank() && webContent !in base) {
                    if (isNotEmpty()) append("\n\n")
                    append(webContent)
                }
            }
            out += GetNoteItem(
                noteId = id,
                title = o.optString("title").trim(),
                content = body,
                tags = tags.distinct(),
                updatedMs = parseDateTime(o.optString("updated_at").ifBlank { o.optString("created_at") }),
            )
        }
        val hasMore = data.optBoolean("has_more", false)
        val cursor = data.optString("cursor").trim()
        return Triple(out, hasMore, cursor)
    }

    internal fun buildSaveNotePayload(
        title: String,
        contentMarkdown: String,
        tags: List<String> = emptyList(),
        topicId: String = "",
    ): JSONObject = JSONObject().apply {
        put("note_type", "plain_text")
        if (title.isNotBlank()) put("title", title.trim().take(120))
        put("content", contentMarkdown.trim().ifBlank { title.trim() })
        if (tags.isNotEmpty()) {
            put("tags", JSONArray().apply { tags.distinct().forEach { put(it) } })
        }
        if (topicId.isNotBlank() && topicId != GetNoteConfig.ALL_NOTES_TOPIC_ID) {
            put("topic_id", topicId)
        }
    }

    internal fun buildUpdateNotePayload(
        noteId: String,
        title: String,
        contentMarkdown: String,
        tags: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        val numericId = noteId.trim().toLongOrNull()
        if (numericId != null) put("note_id", numericId) else put("note_id", noteId.trim())
        if (title.isNotBlank()) put("title", title.trim().take(120))
        put("content", contentMarkdown.trim().ifBlank { title.trim() })
        if (tags.isNotEmpty()) {
            put("tags", JSONArray().apply { tags.distinct().forEach { put(it) } })
        }
    }

    internal fun parseDateTime(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isBlank()) return 0L
        s.toLongOrNull()?.let { return if (it < 10_000_000_000L) it * 1000L else it }
        val patterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = if (p.contains("'Z'")) TimeZone.getTimeZone("UTC") else TimeZone.getTimeZone("Asia/Shanghai")
                }
                return sdf.parse(s)?.time ?: 0L
            }
        }
        return 0L
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    private suspend fun listNotesForTopic(apiKey: String, clientId: String, topicId: String): List<GetNoteItem> {
        val all = mutableListOf<GetNoteItem>()
        if (topicId.isBlank() || topicId == GetNoteConfig.ALL_NOTES_TOPIC_ID || topicId.equals("ALL", ignoreCase = true) || topicId.equals("__ALL__", ignoreCase = true) || topicId.equals("DEFAULT", ignoreCase = true)) {
            var cursor = "0"
            for (page in 1..25) {
                val q = if (cursor == "0" || cursor.isBlank()) "" else "?cursor=${URLEncoder.encode(cursor, "UTF-8")}"
                val resp = executeApi(apiKey, clientId, "GET", "/open/api/v1/resource/note/list$q")
                val (items, hasMore, nextCursor) = parseNoteListResponse(resp)
                all += items
                if (!hasMore || nextCursor.isBlank() || nextCursor == cursor) break
                cursor = nextCursor
                delay(80L)
            }
        } else {
            val encodedTopic = URLEncoder.encode(topicId, "UTF-8")
            for (page in 1..25) {
                val resp = executeApi(apiKey, clientId, "GET", "/open/api/v1/resource/knowledge/notes?topic_id=$encodedTopic&page=$page")
                val (items, hasMore, _) = parseNoteListResponse(resp)
                all += items
                if (!hasMore || items.isEmpty()) break
                delay(80L)
            }
        }
        return all.distinctBy { it.noteId }
    }

    /**
     * 2. 手动从得到大脑某个知识库（或全部笔记）单向拉取到想记某个卡片盒。
     */
    suspend fun manualPullFromTopic(
        context: Context,
        repository: NoteRepository,
        topicId: String,
        topicName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_getnote_pull",
            name = "手动拉取：$topicName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = topicId,
            remoteSpaceName = topicName,
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 3. 执行单条得到大脑同步规则（支持 PULL / PUSH / BIDIRECTIONAL）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = GetNoteConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置得到大脑 API Key 与 X-Client-ID" }

            val rawSpace = rule.remoteSpaceId.trim()
            val spaceKey = if (rawSpace.isBlank() || rawSpace.equals("ALL", ignoreCase = true) || rawSpace.equals("__ALL__", ignoreCase = true) || rawSpace.equals("DEFAULT", ignoreCase = true)) GetNoteConfig.ALL_NOTES_TOPIC_ID else rawSpace
            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes()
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

            // 阶段 A：拉取（PULL 或 BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.12f, "正在拉取得到大脑「${rule.remoteSpaceName}」笔记列表…")
                val remoteItems = listNotesForTopic(cfg.apiKey, cfg.clientId, spaceKey)
                remoteItems.forEach { it2 -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(it2.noteId, it2.title, it2.content) }
                remoteCandidatesLoaded = true
                remoteItems.forEachIndexed { idx, item ->
                    val ratio = 0.15f + 0.45f * ((idx + 1).toFloat() / remoteItems.size.coerceAtLeast(1))
                    onProgress(ratio, "正在合并得到大脑笔记 (${idx + 1}/${remoteItems.size})")

                    val rHash = contentHash(item.title, item.content)
                    val existing = byRemote[item.noteId]
                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(localNote.title, localMd)
                            val remoteChanged = rHash != existing.contentHash && item.updatedMs >= existing.lastSyncedRemoteUpdatedMs
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || item.updatedMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, item.title, item.content)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = item.updatedMs,
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.noteId] = newMap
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
                        body = item.content,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = item.noteId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedMs,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.noteId] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, item.title, item.content) ?: created
                    item.tags.forEach { t -> repository.addTagToNote(saved.id, t) }
                    if (rule.tagFilter.isNotBlank()) {
                        repository.addTagToNote(saved.id, rule.tagFilter)
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = item.noteId,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = item.updatedMs,
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.noteId] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, item.content)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（PUSH 或 BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                val isReadOnlyTopic = cfg.cachedTopics.firstOrNull { it.topicId == spaceKey }?.readOnly == true
                if (isReadOnlyTopic) {
                    error("订阅的知识库为只读，无法向「${rule.remoteSpaceName}」推送笔记")
                }
                val refreshedBoxNotes = repository.getAllNotes().filter { it.boxId == box.id }
                val filteredLocals = if (rule.tagFilter.isBlank()) {
                    refreshedBoxNotes
                } else {
                    refreshedBoxNotes.filter { n ->
                        repository.getTagsForNote(n.id).any { it.path.equals(rule.tagFilter, ignoreCase = true) }
                    }
                }
                onProgress(0.68f, "正在检查本地卡片盒「${box.name}」变更（共 ${filteredLocals.size} 条）…")
                if (!remoteCandidatesLoaded) {
                    runCatching { listNotesForTopic(cfg.apiKey, cfg.clientId, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { it2 -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(it2.noteId, it2.title, it2.content) }
                    remoteCandidatesLoaded = true
                }
                val seenLocalPushFps = HashSet<String>()
                filteredLocals.forEachIndexed { idx, localNote ->
                    val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(localNote))
                    if (localNote.title.isBlank() && md.isBlank()) return@forEachIndexed
                    val pushTitle = localNote.title.ifBlank { "想记笔记" }
                    if (!seenLocalPushFps.add(SyncDeduplicator.fingerprint(pushTitle, md))) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val lHash = contentHash(localNote.title, md)
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }.filter { it.isNotBlank() }
                    val existing = byLocal[localNote.id]
                    if (existing == null) {
                        val remoteDup = SyncDeduplicator.findRemoteDuplicate(
                            title = pushTitle,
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

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            val payload = buildUpdateNotePayload(existing.remoteId, localNote.title, md, tags)
                            executeApi(cfg.apiKey, cfg.clientId, "POST", "/open/api/v1/resource/note/update", payload)
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[existing.remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(80L)
                        }
                    } else {
                        val payload = buildSaveNotePayload(localNote.title, md, tags, spaceKey)
                        val resp = executeApi(cfg.apiKey, cfg.clientId, "POST", "/open/api/v1/resource/note/save", payload)
                        val data = resp.optJSONObject("data")
                        val remoteId = data?.optString("note_id").orEmpty().trim()
                        val rTs = parseDateTime(data?.optString("updated_at")).takeIf { it > 0L } ?: System.currentTimeMillis()
                        if (remoteId.isNotBlank()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = remoteId,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = rTs,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(remoteId, pushTitle, md)
                        }
                        pushedNew += 1
                        delay(80L)
                    }
                    val ratio = 0.70f + 0.28f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至得到大脑 (${idx + 1}/${filteredLocals.size})")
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

            GetNoteConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("得到大脑同步"))
            report
        }
    }

    /**
     * 0.37.8：卡片长按「发送到得到大脑」（支持选择目标知识库或保存到全部笔记）。
     */
    suspend fun sendNoteToTopic(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<com.davidzhu.wantnote.data.Tag>,
        topicId: String,
        topicName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = GetNoteConfigStore.load(context)
        if (!cfg.isConfigured()) {
            return@withContext Result.failure(
                IllegalStateException("请先在「设置 → 生态互联 → 得到大脑（Get 笔记）」中配置 API Key 与 Client ID"),
            )
        }
        val targetTopicId = topicId.trim()
        val isReadOnly = cfg.cachedTopics.firstOrNull { it.topicId == targetTopicId }?.readOnly == true
        if (isReadOnly) {
            return@withContext Result.failure(IllegalStateException("订阅的知识库为只读，无法向其发送笔记"))
        }
        if (note.title.isBlank() && contentMarkdown.isBlank()) {
            return@withContext Result.failure(IllegalStateException("笔记内容为空，无法发送到得到大脑"))
        }
        runCatching {
            val tagPaths = tags.mapNotNull { it.path.trim().takeIf { p -> p.isNotBlank() } }.distinct()
            val payload = buildSaveNotePayload(
                title = note.title,
                contentMarkdown = contentMarkdown,
                tags = tagPaths,
                topicId = targetTopicId,
            )
            executeApi(
                apiKey = cfg.apiKey,
                clientId = cfg.clientId,
                method = "POST",
                path = "/open/api/v1/resource/note/save",
                bodyJson = payload,
            )
            val label = if (targetTopicId.isBlank() || targetTopicId == GetNoteConfig.ALL_NOTES_TOPIC_ID) {
                "全部笔记"
            } else {
                topicName.ifBlank { targetTopicId }
            }
            "已发送到得到大脑「$label」"
        }
    }
}
