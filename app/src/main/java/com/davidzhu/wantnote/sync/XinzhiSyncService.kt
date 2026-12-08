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

data class XinzhiConfig(
    val cliToken: String = "",
    val userId: String = "",
    val username: String = "",
    val defaultContainerId: String = "",
    val defaultContainerTitle: String = "",
    val lastSyncAt: Long = 0L,
    val syncedNoteIds: Set<String> = emptySet(),
    val cachedContainers: List<XinzhiContainer> = emptyList(),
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
 * 0.38.7：新枝（Xinzhi）配置与 CLI AccessToken 加密存储（Android Keystore AES-256-GCM）。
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
            XinzhiConfig(
                cliToken = token,
                userId = obj.optString("userId").trim(),
                username = obj.optString("username").trim(),
                defaultContainerId = obj.optString("defaultContainerId").trim(),
                defaultContainerTitle = obj.optString("defaultContainerTitle").trim(),
                lastSyncAt = obj.optLong("lastSyncAt", 0L),
                syncedNoteIds = synced,
                cachedContainers = containers,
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
 * 0.38.7：新枝（Xinzhi）单向同步与发送服务（基于官方 CLI OpenAPI：`https://api.xinzhi.zone/api`）。
 *
 * - 鉴权头：`X-CLI-Token`、`x-client: CLI`、`x-request-source: xinzhi-cli`
 * - 校验身份：`GET /cli/user/me`
 * - 拉取专辑（合辑）列表：`GET /cli/container/list?pageIndex=1&pageSize=100`
 * - 创建文档笔记：`POST /cli/note/create-document`（支持指定 `containerId` 专辑与 `tagNames` 标签）
 */
object XinzhiSyncService {
    const val BASE_URL = "https://api.xinzhi.zone/api"
    const val WEB_URL = "https://www.xinzhi.zone"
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

    internal fun buildCreateDocumentPayload(
        title: String,
        contentMarkdown: String,
        containerId: String?,
        tagNames: List<String>,
    ): JSONObject {
        val payload = JSONObject()
        payload.put("title", title.trim().ifBlank { "未命名笔记" })
        payload.put("content", contentMarkdown.trim())
        val cid = containerId?.trim().orEmpty()
        if (cid.isNotEmpty()) {
            payload.put("containerId", cid)
        }
        val cleanTags = tagNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanTags.isNotEmpty()) {
            payload.put("tagNames", JSONArray(cleanTags))
        }
        return payload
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
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("发送到新枝失败（HTTP ${resp.code}）")
                }
                parseEnvelopeData(raw).getOrThrow()
            }
            val now = System.currentTimeMillis()
            val updated = cfg.copy(
                lastSyncAt = now,
                syncedNoteIds = cfg.syncedNoteIds + note.id,
            )
            XinzhiConfigStore.save(context, updated)
            val label = containerTitle.trim().ifBlank { "默认暂存箱" }
            "已发送到新枝「$label」"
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
