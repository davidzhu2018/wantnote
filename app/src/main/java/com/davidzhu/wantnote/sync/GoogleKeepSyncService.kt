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
 * 0.41.7：Google Keep（REST API v1）双向同步服务。
 *
 * 官方 API 文档：https://developers.google.com/workspace/keep/api/reference/rest?hl=zh-cn
 * 参考文档：https://aimitools.com/zh/api/google-keep-api/
 * - API 根地址：`https://keep.googleapis.com/v1`
 * - 认证请求头：`Authorization: Bearer <access_token>`（需 `https://www.googleapis.com/auth/keep`）
 * - 列表：`GET /v1/notes?pageSize=50[&pageToken=...]`
 * - 详情：`GET /v1/{name}`
 * - 新建：`POST /v1/notes`（支持 `body.text` 与 `body.list.listItems` 清单互转）
 * - 删除：`DELETE /v1/{name}`
 */
data class GoogleKeepNoteItem(
    val name: String,
    val title: String,
    val bodyMarkdown: String,
    val isChecklist: Boolean = false,
    val trashed: Boolean = false,
    val updatedAtMs: Long = 0L,
)

data class GoogleKeepConfig(
    val apiOrigin: String = DEFAULT_API_ORIGIN,
    val accessToken: String = "",
    val noteCountHint: Int = 0,
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedOrigin(): String = apiOrigin.trim().trimEnd('/').ifBlank { DEFAULT_API_ORIGIN }

    fun isConfigured(): Boolean = accessToken.trim().isNotBlank()

    companion object {
        const val DEFAULT_API_ORIGIN = "https://keep.googleapis.com"
        const val OFFICIAL_DOCS_URL = "https://developers.google.com/workspace/keep/api/reference/rest?hl=zh-cn"
        const val GUIDE_DOCS_URL = "https://aimitools.com/zh/api/google-keep-api/"
        const val TOKEN_PLAYGROUND_URL = "https://developers.google.com/oauthplayground/"
        const val CLOUD_CREDENTIALS_URL = "https://console.cloud.google.com/apis/credentials"
    }
}

object GoogleKeepConfigStore {
    private const val PREF_NAME = "wantnote_google_keep_prefs"
    private const val KEY_TOKEN_ENC = "gkeep_token_enc"
    private const val KEY_META_JSON = "gkeep_meta_json"
    private const val KEY_ALIAS = "wantnote_gkeep_aes_v1"

    private val _state = MutableStateFlow(GoogleKeepConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<GoogleKeepConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): GoogleKeepConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: GoogleKeepConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.accessToken.trim()))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, GoogleKeepConfig())
    }

    internal fun toMetaJson(config: GoogleKeepConfig): String = JSONObject().apply {
        put("apiOrigin", config.resolvedOrigin())
        put("noteCountHint", config.noteCountHint)
        put("lastSyncAt", config.lastSyncAt)
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, accessToken: String): GoogleKeepConfig {
        if (raw.isBlank()) return GoogleKeepConfig(accessToken = accessToken)
        return runCatching {
            val o = JSONObject(raw)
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
            GoogleKeepConfig(
                apiOrigin = o.optString("apiOrigin", GoogleKeepConfig.DEFAULT_API_ORIGIN)
                    .trim()
                    .ifBlank { GoogleKeepConfig.DEFAULT_API_ORIGIN },
                accessToken = accessToken,
                noteCountHint = o.optInt("noteCountHint", 0),
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { GoogleKeepConfig(accessToken = accessToken) }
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

object GoogleKeepSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    const val TEXT_ONLY_SENTINEL = "TEXT_ONLY"
    const val LIST_ONLY_SENTINEL = "LIST_ONLY"

    private val JSON_MT = "application/json; charset=utf-8".toMediaType()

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
                raw.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
                raw.equals("ALL", ignoreCase = true) ||
                raw.equals("DEFAULT", ignoreCase = true) ||
                raw.equals("__DEFAULT__", ignoreCase = true) -> ALL_NOTES_SENTINEL
            raw.equals(TEXT_ONLY_SENTINEL, ignoreCase = true) -> TEXT_ONLY_SENTINEL
            raw.equals(LIST_ONLY_SENTINEL, ignoreCase = true) -> LIST_ONLY_SENTINEL
            else -> ALL_NOTES_SENTINEL
        }
    }

    fun availableSpaceOptions(): List<Pair<String, String>> = listOf(
        ALL_NOTES_SENTINEL to "全部记事",
        TEXT_ONLY_SENTINEL to "仅文本记事",
        LIST_ONLY_SENTINEL to "仅清单记事",
    )

    private fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun parseIsoTimeMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val cleaned = raw.trim().replace(Regex("\\.\\d{4,}Z$"), "Z")
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val d = sdf.parse(cleaned)
                if (d != null) return d.time
            }
        }
        return 0L
    }

    /**
     * 将 Google Keep REST API v1 的 Note JSON 转换为想记 Markdown（支持文本记事与嵌套清单）。
     */
    internal fun parseKeepNoteJson(obj: JSONObject): GoogleKeepNoteItem? {
        val name = obj.optString("name").trim()
        if (name.isBlank()) return null
        val trashed = obj.optBoolean("trashed", false)
        val rawTitle = obj.optString("title").trim()
        val bodyObj = obj.optJSONObject("body")
        val listObj = bodyObj?.optJSONObject("list")
        val textObj = bodyObj?.optJSONObject("text")

        val isChecklist = listObj != null && (listObj.optJSONArray("listItems")?.length() ?: 0) > 0
        val bodyMd = if (isChecklist) {
            val sb = StringBuilder()
            val items = listObj?.optJSONArray("listItems") ?: JSONArray()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val checked = item.optBoolean("checked", false)
                val txt = item.optJSONObject("text")?.optString("text")?.trim().orEmpty()
                if (txt.isNotEmpty()) {
                    sb.append(if (checked) "- [x] " else "- [ ] ").append(txt).append('\n')
                }
                val children = item.optJSONArray("childListItems")
                if (children != null) {
                    for (j in 0 until children.length()) {
                        val child = children.optJSONObject(j) ?: continue
                        val cChecked = child.optBoolean("checked", false)
                        val cTxt = child.optJSONObject("text")?.optString("text")?.trim().orEmpty()
                        if (cTxt.isNotEmpty()) {
                            sb.append(if (cChecked) "  - [x] " else "  - [ ] ").append(cTxt).append('\n')
                        }
                    }
                }
            }
            sb.toString().trim()
        } else {
            textObj?.optString("text")?.trim().orEmpty()
        }

        val title = rawTitle.ifBlank {
            bodyMd.lineSequence()
                .map { it.trim().removePrefix("- [x] ").removePrefix("- [ ] ").removePrefix("#").trim() }
                .firstOrNull { it.isNotBlank() }
                ?.take(36)
                ?: "Google Keep 记事"
        }
        val updatedMs = parseIsoTimeMs(obj.optString("updateTime"))
            .takeIf { it > 0L }
            ?: parseIsoTimeMs(obj.optString("createTime"))

        return GoogleKeepNoteItem(
            name = name,
            title = title,
            bodyMarkdown = bodyMd,
            isChecklist = isChecklist,
            trashed = trashed,
            updatedAtMs = updatedMs,
        )
    }

    /**
     * 将想记 Markdown 转换为 Google Keep REST API v1 的 Note 创建 JSON（自动识别待办清单）。
     */
    internal fun buildKeepCreatePayload(title: String, bodyMarkdown: String): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val nonBlankLines = bodyMarkdown.replace("\r\n", "\n").lines().filter { it.isNotBlank() }
        val taskRegex = Regex("^(\\s*)[-*+]\\s+\\[([ xX])]\\s+(.+)$")
        val allTasks = nonBlankLines.isNotEmpty() && nonBlankLines.all { taskRegex.matches(it) }

        val bodyObj = JSONObject()
        if (allTasks) {
            val listItems = JSONArray()
            var currentParent: JSONObject? = null
            for (line in nonBlankLines) {
                val m = taskRegex.matchEntire(line) ?: continue
                val indent = m.groupValues[1].length
                val checked = m.groupValues[2].equals("x", ignoreCase = true)
                val text = m.groupValues[3].trim()
                val itemObj = JSONObject().apply {
                    put("checked", checked)
                    put("text", JSONObject().put("text", text))
                }
                if (indent >= 2 && currentParent != null) {
                    val children = currentParent.optJSONArray("childListItems") ?: JSONArray().also {
                        currentParent.put("childListItems", it)
                    }
                    children.put(itemObj)
                } else {
                    listItems.put(itemObj)
                    currentParent = itemObj
                }
            }
            bodyObj.put("list", JSONObject().put("listItems", listItems))
        } else {
            bodyObj.put("text", JSONObject().put("text", bodyMarkdown.trim().ifBlank { cleanTitle }))
        }

        return JSONObject().apply {
            put("title", cleanTitle)
            put("body", bodyObj)
        }
    }

    private fun extractGoogleError(body: String, code: Int): String {
        val msg = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message")?.trim().orEmpty()
        }.getOrDefault("")
        return when {
            code == 401 -> "Google OAuth Access Token 无效或已过期（HTTP 401）"
            code == 403 -> "权限不足（HTTP 403），请确认已启用 Google Keep API 并授权 keep scope"
            msg.isNotBlank() -> "Google Keep 接口错误（HTTP $code）：$msg"
            else -> "Google Keep 请求失败（HTTP $code）"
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
            if (!resp.isSuccessful) error(extractGoogleError(raw, resp.code))
            return JSONObject(raw.ifBlank { "{}" })
        }
    }

    private fun postJson(url: String, token: String, payload: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON_MT))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error(extractGoogleError(raw, resp.code))
            return JSONObject(raw.ifBlank { "{}" })
        }
    }

    private fun deleteNoteBestEffort(origin: String, token: String, noteName: String) {
        if (noteName.isBlank()) return
        val path = noteName.trimStart('/')
        runCatching {
            val req = Request.Builder()
                .url("$origin/v1/$path")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            httpClient.newCall(req).execute().use { }
        }
    }

    suspend fun verifyConnection(
        context: Context,
        rawToken: String,
        origin: String = GoogleKeepConfig.DEFAULT_API_ORIGIN,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val token = cleanToken(rawToken)
            require(token.isNotBlank()) { "请先填写 Google Keep OAuth Access Token" }
            val resolvedOrigin = origin.trim().trimEnd('/').ifBlank { GoogleKeepConfig.DEFAULT_API_ORIGIN }
            val root = getJson("$resolvedOrigin/v1/notes?pageSize=25", token)
            val arr = root.optJSONArray("notes") ?: JSONArray()
            var activeCount = 0
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (!o.optBoolean("trashed", false)) activeCount += 1
            }
            val prev = GoogleKeepConfigStore.load(context)
            GoogleKeepConfigStore.save(
                context,
                prev.copy(
                    apiOrigin = resolvedOrigin,
                    accessToken = token,
                    noteCountHint = activeCount,
                ),
            )
            activeCount
        }
    }

    private fun listRemoteNotes(
        origin: String,
        token: String,
        spaceKey: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): List<GoogleKeepNoteItem> {
        val norm = normalizeSpaceKey(spaceKey)
        val collected = LinkedHashMap<String, GoogleKeepNoteItem>()
        var pageToken = ""
        var page = 0
        while (page < 20) {
            page += 1
            onProgress(
                (0.06f + 0.14f * (page / 20f)).coerceAtMost(0.20f),
                "正在拉取 Google Keep 记事（第 $page 页，已发现 ${collected.size} 条）…",
            )
            val url = buildString {
                append("$origin/v1/notes?pageSize=50")
                if (pageToken.isNotBlank()) {
                    append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val root = getJson(url, token)
            val arr = root.optJSONArray("notes") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val item = parseKeepNoteJson(obj) ?: continue
                if (item.trashed) continue
                val match = when (norm) {
                    TEXT_ONLY_SENTINEL -> !item.isChecklist
                    LIST_ONLY_SENTINEL -> item.isChecklist
                    else -> true
                }
                if (match) collected[item.name] = item
            }
            val next = root.optString("nextPageToken").trim()
            if (next.isBlank() || next == pageToken) break
            pageToken = next
        }
        return collected.values.toList()
    }

    private fun createOrReplaceRemoteNote(
        origin: String,
        token: String,
        existingName: String?,
        title: String,
        bodyMarkdown: String,
        tags: List<String>,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val finalBody = buildString {
            append(bodyMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().trimStart('#').trim() }.filter { it.isNotBlank() }.distinct()
            val missingTags = cleanTags.filter { t -> !bodyMarkdown.contains("#$t", ignoreCase = true) }
            if (missingTags.isNotEmpty() && !bodyMarkdown.trimStart().startsWith("- [")) {
                append("\n\n").append(missingTags.joinToString(" ") { "#$it" })
            }
        }
        val payload = buildKeepCreatePayload(cleanTitle, finalBody)
        val resp = postJson("$origin/v1/notes", token, payload)
        val newName = resp.optString("name").trim().ifBlank { "notes/keep_${System.currentTimeMillis()}" }
        // Google Keep REST API v1 无 PATCH 接口：若属于已有映射更新，创建新版本后尝试清理旧版本
        if (!existingName.isNullOrBlank() && existingName != newName) {
            deleteNoteBestEffort(origin, token, existingName)
        }
        return newName
    }

    suspend fun manualPull(
        context: Context,
        repository: NoteRepository,
        spaceId: String,
        spaceName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$spaceName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = normalizeSpaceKey(spaceId),
            remoteSpaceName = spaceName.ifBlank { "全部记事" },
            localBoxName = targetBoxName.ifBlank { "Google Keep" },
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
            val cfg = GoogleKeepConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在 Google Keep 页面配置并验证 Access Token" }

            val origin = cfg.resolvedOrigin()
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)
            val targetBoxName = rule.localBoxName.trim().ifBlank { "Google Keep" }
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

            // 阶段 A：拉取（Google Keep → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.05f, "正在拉取 Google Keep「${rule.remoteSpaceName.ifBlank { "全部记事" }}」…")
                val remoteNotes = listRemoteNotes(origin, cfg.accessToken, spaceKey, onProgress)
                remoteNotes.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.name, n.title, n.bodyMarkdown)
                }
                remoteCandidatesLoaded = true

                remoteNotes.forEachIndexed { idx, item ->
                    val ratio = 0.22f + 0.38f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在导入 Google Keep 记事 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                    val existing = byRemote[item.name]
                    val existingLocalNote = existing?.let { localById[it.localNoteId] }
                    if (existing != null && existingLocalNote != null &&
                        item.updatedAtMs > 0L && item.updatedAtMs <= existing.lastSyncedRemoteUpdatedMs
                    ) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val body = item.bodyMarkdown.trim()
                    if (item.title.isBlank() && body.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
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
                            byRemote[item.name] = newMap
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
                            remoteId = item.name,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.name] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, item.title, body) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = item.name,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = item.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.name] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, body)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → Google Keep）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteNotes(origin, cfg.accessToken, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { n ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.name, n.title, n.bodyMarkdown)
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
                onProgress(0.64f, "正在将卡片盒「${box.name}」推送至 Google Keep（共 ${filteredLocals.size} 条）…")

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
                    val remoteId = createOrReplaceRemoteNote(
                        origin = origin,
                        token = cfg.accessToken,
                        existingName = existing?.remoteId,
                        title = title,
                        bodyMarkdown = md,
                        tags = tags,
                    )
                    val now = System.currentTimeMillis()
                    if (existing != null && existing.remoteId != remoteId) {
                        byRemote.remove(existing.remoteId)
                    }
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
                    onProgress(ratio, "正在推送至 Google Keep (${idx + 1}/${filteredLocals.size})")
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

            GoogleKeepConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("Google Keep 同步"))
            report
        }
    }

    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = GoogleKeepConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Google Keep」中配置 Access Token" }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = bodyMarkdown.ifBlank { note.body }.trim()
            createOrReplaceRemoteNote(
                origin = cfg.resolvedOrigin(),
                token = cfg.accessToken,
                existingName = null,
                title = title,
                bodyMarkdown = md,
                tags = tags,
            )
        }
    }
}
