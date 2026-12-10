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
import java.security.KeyStore
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.37.7：通用生态同步方向（参考 Dinox 同步规则：单向拉取 / 单向推送 / 双向同步）。
 */
enum class ExternalSyncDirection(val label: String) {
    PULL("单向拉取（远端 → 想记）"),
    PUSH("单向推送（想记 → 远端）"),
    BIDIRECTIONAL("双向同步（远端 ↔ 想记）");

    companion object {
        fun fromStorage(raw: String?): ExternalSyncDirection =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PULL
    }
}

/**
 * 0.37.7：通用自定义同步规则（语雀知识库 / Get 笔记知识库 ↔ 想记卡片盒）。
 */
data class ExternalSyncRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val direction: ExternalSyncDirection = ExternalSyncDirection.BIDIRECTIONAL,
    val remoteSpaceId: String,
    val remoteSpaceName: String,
    val localBoxName: String,
    val tagFilter: String = "",
    val enabled: Boolean = true,
    val lastRunAt: Long = 0L,
    val lastStatus: String = "",
) {
    fun toJsonObj(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("direction", direction.name)
        put("remoteSpaceId", remoteSpaceId)
        put("remoteSpaceName", remoteSpaceName)
        put("localBoxName", localBoxName)
        put("tagFilter", tagFilter)
        put("enabled", enabled)
        put("lastRunAt", lastRunAt)
        put("lastStatus", lastStatus)
    }

    companion object {
        fun fromJsonObj(o: JSONObject): ExternalSyncRule? {
            val id = o.optString("id").trim().ifBlank { UUID.randomUUID().toString() }
            val name = o.optString("name").trim()
            if (name.isBlank()) return null
            return ExternalSyncRule(
                id = id,
                name = name,
                direction = ExternalSyncDirection.fromStorage(o.optString("direction")),
                remoteSpaceId = o.optString("remoteSpaceId").trim(),
                remoteSpaceName = o.optString("remoteSpaceName").trim(),
                localBoxName = o.optString("localBoxName").trim().ifBlank { "默认卡片盒" },
                tagFilter = o.optString("tagFilter").trim(),
                enabled = o.optBoolean("enabled", true),
                lastRunAt = o.optLong("lastRunAt", 0L),
                lastStatus = o.optString("lastStatus"),
            )
        }
    }
}

data class ExternalNoteMapping(
    val localNoteId: String,
    val remoteId: String,
    val remoteSpaceId: String,
    val lastSyncedRemoteUpdatedMs: Long = 0L,
    val lastSyncedLocalUpdatedMs: Long = 0L,
    val contentHash: String = "",
) {
    fun toJsonObj(): JSONObject = JSONObject().apply {
        put("localNoteId", localNoteId)
        put("remoteId", remoteId)
        put("remoteSpaceId", remoteSpaceId)
        put("lastSyncedRemoteUpdatedMs", lastSyncedRemoteUpdatedMs)
        put("lastSyncedLocalUpdatedMs", lastSyncedLocalUpdatedMs)
        put("contentHash", contentHash)
    }

    companion object {
        fun fromJsonObj(o: JSONObject): ExternalNoteMapping? {
            val localId = o.optString("localNoteId").trim()
            val remoteId = o.optString("remoteId").trim()
            if (localId.isBlank() || remoteId.isBlank()) return null
            return ExternalNoteMapping(
                localNoteId = localId,
                remoteId = remoteId,
                remoteSpaceId = o.optString("remoteSpaceId").trim(),
                lastSyncedRemoteUpdatedMs = o.optLong("lastSyncedRemoteUpdatedMs", 0L),
                lastSyncedLocalUpdatedMs = o.optLong("lastSyncedLocalUpdatedMs", 0L),
                contentHash = o.optString("contentHash"),
            )
        }
    }
}

data class ExternalSyncReport(
    val pulledNew: Int = 0,
    val pulledUpdated: Int = 0,
    val pushedNew: Int = 0,
    val pushedUpdated: Int = 0,
    val skipped: Int = 0,
) {
    fun summary(prefix: String): String =
        "${prefix}完成：拉取新增 $pulledNew、更新 $pulledUpdated；推送新增 $pushedNew、更新 $pushedUpdated"
}

// ==================== 语雀（Yuque OpenAPI v2） ====================

data class YuqueRepo(
    val id: String,
    val namespace: String,
    val name: String,
    val itemsCount: Int = 0,
    val description: String = "",
)

data class YuqueDocSummary(
    val id: String,
    val slug: String,
    val title: String,
    val updatedMs: Long = 0L,
)

data class YuqueDocDetail(
    val id: String,
    val slug: String,
    val title: String,
    val bodyMarkdown: String,
    val updatedMs: Long = 0L,
)

data class YuqueUserInfo(
    val id: String,
    val login: String,
    val name: String,
)

data class YuqueConfig(
    val token: String = "",
    val apiBase: String = DEFAULT_API_BASE,
    val userId: String = "",
    val login: String = "",
    val username: String = "",
    val cachedRepos: List<YuqueRepo> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = token.trim().isNotBlank() && login.trim().isNotBlank()

    fun resolvedApiBase(): String = apiBase.trim().trimEnd('/').ifBlank { DEFAULT_API_BASE }

    fun toJson(): String = JSONObject().apply {
        put("token", token)
        put("apiBase", apiBase)
        put("userId", userId)
        put("login", login)
        put("username", username)
        put("lastSyncAt", lastSyncAt)
        put("cachedRepos", JSONArray().apply {
            cachedRepos.forEach { r ->
                put(JSONObject().apply {
                    put("id", r.id)
                    put("namespace", r.namespace)
                    put("name", r.name)
                    put("itemsCount", r.itemsCount)
                    put("description", r.description)
                })
            }
        })
        put("rules", JSONArray().apply { rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    companion object {
        const val DEFAULT_API_BASE = "https://www.yuque.com/api/v2"
        const val DOCS_URL = "https://www.yuque.com/yuque/developer"

        fun fromJson(raw: String?): YuqueConfig {
            if (raw.isNullOrBlank()) return YuqueConfig()
            return runCatching {
                val o = JSONObject(raw)
                val repos = mutableListOf<YuqueRepo>()
                o.optJSONArray("cachedRepos")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val r = arr.optJSONObject(i) ?: continue
                        val id = r.optString("id").trim()
                        if (id.isNotBlank()) {
                            repos += YuqueRepo(
                                id = id,
                                namespace = r.optString("namespace"),
                                name = r.optString("name").ifBlank { id },
                                itemsCount = r.optInt("itemsCount", 0),
                                description = r.optString("description"),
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
                YuqueConfig(
                    token = o.optString("token"),
                    apiBase = o.optString("apiBase", DEFAULT_API_BASE).ifBlank { DEFAULT_API_BASE },
                    userId = o.optString("userId"),
                    login = o.optString("login"),
                    username = o.optString("username"),
                    cachedRepos = repos,
                    rules = rules,
                    mappings = mappings,
                    lastSyncAt = o.optLong("lastSyncAt", 0L),
                )
            }.getOrDefault(YuqueConfig())
        }
    }
}

object YuqueConfigStore {
    private const val PREFS_NAME = "wantnote_yuque_config"
    private const val KEY_ENC = "yuque_cfg_enc"
    private const val KEY_FALLBACK = "yuque_cfg_json"
    private const val KEYSTORE_ALIAS = "wantnote_yuque_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(YuqueConfig())

    fun observe(context: Context): StateFlow<YuqueConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): YuqueConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun save(context: Context, config: YuqueConfig) {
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
            _state.value = YuqueConfig.fromJson(raw)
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

object YuqueSyncService {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun executeApi(
        apiBase: String,
        token: String,
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
    ): JSONObject {
        val cleanToken = token.trim()
        require(cleanToken.isNotBlank()) { "请先填写语雀 Personal Access Token" }
        val url = "${apiBase.trim().trimEnd('/')}$path"
        val mediaType = "application/json; charset=utf-8".toMediaType()
        var attempt = 0
        while (true) {
            attempt += 1
            val builder = Request.Builder()
                .url(url)
                .header("X-Auth-Token", cleanToken)
                .header("User-Agent", "WantNote/Android")
                .header("Accept", "application/json")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((bodyJson?.toString() ?: "{}").toRequestBody(mediaType))
                "PUT" -> builder.put((bodyJson?.toString() ?: "{}").toRequestBody(mediaType))
                else -> error("Unsupported HTTP method: $method")
            }
            val (code, retryAfter, rawBody) = http.newCall(builder.build()).execute().use { resp ->
                Triple(resp.code, resp.header("Retry-After")?.toLongOrNull() ?: 2L, resp.body?.string().orEmpty())
            }
            if (code == 429 && attempt <= 3) {
                delay(retryAfter.coerceIn(1L, 6L) * 1000L)
                continue
            }
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(rawBody).optString("message") }.getOrDefault("")
                when (code) {
                    401 -> error("语雀 Token 无效或已过期（HTTP 401）${if (msg.isNotBlank()) "：$msg" else ""}")
                    403 -> error("语雀权限不足，请检查 Token 权限范围（HTTP 403）${if (msg.isNotBlank()) "：$msg" else ""}")
                    404 -> error("语雀目标知识库或文档不存在（HTTP 404）")
                    else -> error("语雀接口请求失败（HTTP $code）${if (msg.isNotBlank()) "：$msg" else ""}")
                }
            }
            return JSONObject(rawBody)
        }
    }

    /** 1. 验证 Token 并获取语雀用户信息（GET /user）。 */
    suspend fun verifyTokenAndFetchUser(
        token: String,
        apiBase: String = YuqueConfig.DEFAULT_API_BASE,
    ): Result<YuqueUserInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeApi(apiBase, token, "GET", "/user")
            val data = resp.optJSONObject("data") ?: error("未返回语雀用户信息")
            val login = data.optString("login").trim()
            val id = data.optString("id").trim()
            require(login.isNotBlank() || id.isNotBlank()) { "无法解析语雀用户账号" }
            YuqueUserInfo(
                id = id,
                login = login.ifBlank { id },
                name = data.optString("name").trim().ifBlank { login },
            )
        }
    }

    /** 2. 获取用户的全部文档知识库列表（GET /users/{login}/repos?type=Book）。 */
    suspend fun fetchRepos(
        token: String,
        login: String,
        apiBase: String = YuqueConfig.DEFAULT_API_BASE,
    ): Result<List<YuqueRepo>> = withContext(Dispatchers.IO) {
        runCatching {
            val out = mutableListOf<YuqueRepo>()
            var offset = 0
            while (offset < 500) {
                val resp = executeApi(apiBase, token, "GET", "/users/$login/repos?type=Book&offset=$offset&limit=100")
                val arr = resp.optJSONArray("data") ?: break
                val parsed = parseReposArray(arr)
                out += parsed
                if (arr.length() < 100) break
                offset += 100
                delay(80L)
            }
            out.distinctBy { it.id }
        }
    }

    internal fun parseReposArray(arr: JSONArray?): List<YuqueRepo> {
        if (arr == null) return emptyList()
        val out = mutableListOf<YuqueRepo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val ns = o.optString("namespace").trim()
            val name = o.optString("name").trim()
            if (id.isNotBlank() || ns.isNotBlank()) {
                out += YuqueRepo(
                    id = id.ifBlank { ns },
                    namespace = ns.ifBlank { id },
                    name = name.ifBlank { ns.ifBlank { id } },
                    itemsCount = o.optInt("items_count", 0),
                    description = o.optString("description").trim(),
                )
            }
        }
        return out
    }

    internal fun parseDocSummaryArray(arr: JSONArray?): List<YuqueDocSummary> {
        if (arr == null) return emptyList()
        val out = mutableListOf<YuqueDocSummary>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val slug = o.optString("slug").trim()
            if (id.isNotBlank() || slug.isNotBlank()) {
                out += YuqueDocSummary(
                    id = id.ifBlank { slug },
                    slug = slug.ifBlank { id },
                    title = o.optString("title").trim(),
                    updatedMs = parseIsoTime(o.optString("updated_at")),
                )
            }
        }
        return out
    }

    internal fun parseDocDetail(resp: JSONObject): YuqueDocDetail? {
        val d = resp.optJSONObject("data") ?: return null
        val id = d.optString("id").trim()
        val slug = d.optString("slug").trim()
        if (id.isBlank() && slug.isBlank()) return null
        val rawBody = d.optString("body")
            .replace(Regex("""<a name="[^"]*"></a>"""), "")
            .trim()
        return YuqueDocDetail(
            id = id.ifBlank { slug },
            slug = slug.ifBlank { id },
            title = d.optString("title").trim(),
            bodyMarkdown = rawBody,
            updatedMs = parseIsoTime(d.optString("updated_at")),
        )
    }

    internal fun buildCreateOrUpdateDocPayload(title: String, bodyMarkdown: String): JSONObject =
        JSONObject().apply {
            put("title", title.trim().ifBlank { "无标题笔记" }.take(120))
            put("body", bodyMarkdown.trim())
            put("format", "markdown")
            put("public", 0)
        }

    internal fun parseIsoTime(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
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

    private suspend fun listRepoDocs(apiBase: String, token: String, bookId: String): List<YuqueDocSummary> {
        val out = mutableListOf<YuqueDocSummary>()
        var offset = 0
        while (offset < 1000) {
            val resp = executeApi(apiBase, token, "GET", "/repos/$bookId/docs?offset=$offset&limit=100")
            val arr = resp.optJSONArray("data") ?: break
            out += parseDocSummaryArray(arr)
            if (arr.length() < 100) break
            offset += 100
            delay(80L)
        }
        return out
    }

    /**
     * 3. 手动从语雀某个知识库单向拉取到想记的某个卡片盒。
     */
    suspend fun manualPullFromRepo(
        context: Context,
        repository: NoteRepository,
        repoId: String,
        repoName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_yuque_pull",
            name = "手动拉取：$repoName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = repoId,
            remoteSpaceName = repoName,
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 4. 执行单条语雀同步规则（支持 PULL / PUSH / BIDIRECTIONAL）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YuqueConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置语雀 Token 并完成验证" }
            require(rule.remoteSpaceId.isNotBlank()) { "规则未指定语雀知识库" }

            val apiBase = cfg.resolvedApiBase()
            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes()
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val mappings = cfg.mappings.toMutableList()
            val byRemote = mappings.filter { it.remoteSpaceId == rule.remoteSpaceId }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = mappings.filter { it.remoteSpaceId == rule.remoteSpaceId }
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
                onProgress(0.12f, "正在获取语雀知识库「${rule.remoteSpaceName}」文档列表…")
                val summaries = listRepoDocs(apiBase, cfg.token, rule.remoteSpaceId)
                summaries.forEach { s -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(s.id, s.title) }
                remoteCandidatesLoaded = true
                summaries.forEachIndexed { idx, sum ->
                    val ratio = 0.15f + 0.45f * ((idx + 1).toFloat() / summaries.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取语雀文档 (${idx + 1}/${summaries.size})：${sum.title.take(18)}")

                    val existing = byRemote[sum.id]
                    if (existing != null && sum.updatedMs > 0L && sum.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val detailResp = executeApi(apiBase, cfg.token, "GET", "/repos/${rule.remoteSpaceId}/docs/${sum.id}")
                    val doc = parseDocDetail(detailResp) ?: return@forEachIndexed
                    val rHash = contentHash(doc.title, doc.bodyMarkdown)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(localNote.title, localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || doc.updatedMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, doc.title, doc.bodyMarkdown)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = doc.updatedMs,
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[doc.id] = newMap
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
                        title = doc.title,
                        body = doc.bodyMarkdown,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = doc.id,
                            remoteSpaceId = rule.remoteSpaceId,
                            lastSyncedRemoteUpdatedMs = doc.updatedMs,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[doc.id] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        delay(60L)
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, doc.title, doc.bodyMarkdown) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        repository.addTagToNote(saved.id, rule.tagFilter)
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = doc.id,
                        remoteSpaceId = rule.remoteSpaceId,
                        lastSyncedRemoteUpdatedMs = doc.updatedMs,
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[doc.id] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, doc.bodyMarkdown)
                    pulledNew += 1
                    delay(60L)
                }
            }

            // 阶段 B：推送（PUSH 或 BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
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
                    runCatching { listRepoDocs(apiBase, cfg.token, rule.remoteSpaceId) }
                        .getOrDefault(emptyList())
                        .forEach { s -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(s.id, s.title) }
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
                                remoteSpaceId = rule.remoteSpaceId,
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
                    val payload = buildCreateOrUpdateDocPayload(localNote.title, md)

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            val resp = executeApi(apiBase, cfg.token, "PUT", "/repos/${rule.remoteSpaceId}/docs/${existing.remoteId}", payload)
                            val rTs = parseIsoTime(resp.optJSONObject("data")?.optString("updated_at"))
                                .takeIf { it > 0L } ?: System.currentTimeMillis()
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = rTs,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[existing.remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(80L)
                        }
                    } else {
                        val resp = executeApi(apiBase, cfg.token, "POST", "/repos/${rule.remoteSpaceId}/docs", payload)
                        val data = resp.optJSONObject("data")
                        val remoteId = data?.optString("id").orEmpty().trim()
                        val rTs = parseIsoTime(data?.optString("updated_at")).takeIf { it > 0L } ?: System.currentTimeMillis()
                        if (remoteId.isNotBlank()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = remoteId,
                                remoteSpaceId = rule.remoteSpaceId,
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
                    onProgress(ratio, "正在推送至语雀 (${idx + 1}/${filteredLocals.size})")
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == rule.remoteSpaceId }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else cfg.rules

            YuqueConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("语雀同步"))
            report
        }
    }

    /**
     * 0.37.8：卡片长按「发送到语雀」（支持指定目标知识库）。
     */
    suspend fun sendNoteToRepo(
        context: Context,
        note: Note,
        contentMarkdown: String,
        repoId: String,
        repoName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = YuqueConfigStore.load(context)
        if (!cfg.isConfigured()) {
            return@withContext Result.failure(
                IllegalStateException("请先在「设置 → 生态互联 → 语雀」中配置 Token 并完成验证"),
            )
        }
        val targetRepoId = repoId.trim()
        if (targetRepoId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("请选择目标语雀知识库"))
        }
        if (note.title.isBlank() && contentMarkdown.isBlank()) {
            return@withContext Result.failure(IllegalStateException("笔记内容为空，无法发送到语雀"))
        }
        runCatching {
            val payload = buildCreateOrUpdateDocPayload(note.title, contentMarkdown)
            executeApi(
                apiBase = cfg.resolvedApiBase(),
                token = cfg.token,
                method = "POST",
                path = "/repos/$targetRepoId/docs",
                bodyJson = payload,
            )
            "已发送到语雀「${repoName.ifBlank { targetRepoId }}」"
        }
    }
}
