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

    internal fun parseSearchNotesResponse(rawBody: String): Result<List<YinxiangNoteItem>> = runCatching {
        val root = JSONObject(rawBody)
        val statusCode = root.optJSONObject("status")?.optInt("code", 0) ?: 0
        if (statusCode == 1107) return@runCatching emptyList()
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
            val updated = item.optLong("updated", 0L)
                .takeIf { it > 0L }
                ?: item.optLong("updateTime", 0L)
                .takeIf { it > 0L }
                ?: item.optLong("created", 0L)
            out += YinxiangNoteItem(
                noteGuid = guid,
                title = title.ifBlank { "印象笔记" },
                content = content,
                notebookGuid = nbGuid,
                notebookName = nbName,
                tags = tags.distinct(),
                updatedMs = updated,
            )
        }
        out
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

    internal fun cleanYinxiangContent(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.contains("<en-note", ignoreCase = true) && !trimmed.contains("<div", ignoreCase = true)) {
            return trimmed
        }
        return trimmed
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|h[1-6]|tr)>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "- ")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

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
    internal fun buildListNotesPayload(notebookGuid: String? = null): JSONObject = JSONObject().apply {
        put("source", "skill")
        val cleanGuid = notebookGuid?.trim().orEmpty()
        if (cleanGuid.isNotEmpty() && !isAllNotebooksKey(cleanGuid)) {
            put("notebookGuid", cleanGuid)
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

    private suspend fun listRemoteNotes(
        token: String,
        notebookGuid: String,
        notebookName: String,
    ): List<YinxiangNoteItem> {
        val isAll = isAllNotebooksKey(notebookGuid)
        if (isAll) {
            val raw = postRaw(
                token,
                "/third/ai-chat-note/grpc-api/search/searchNotesByFilter",
                buildListNotesPayload(null),
            )
            return parseSearchNotesResponse(raw).getOrThrow()
        }

        // 指定笔记本：优先按官方规范仅传 notebookGuid + source="skill" + resultSpec
        val scopedResult = runCatching {
            val raw = postRaw(
                token,
                "/third/ai-chat-note/grpc-api/search/searchNotesByFilter",
                buildListNotesPayload(notebookGuid),
            )
            parseSearchNotesResponse(raw).getOrThrow()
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
        val rawAll = postRaw(
            token,
            "/third/ai-chat-note/grpc-api/search/searchNotesByFilter",
            buildListNotesPayload(null),
        )
        val all = parseSearchNotesResponse(rawAll).getOrThrow()
        val cleanNbName = notebookName.removeSuffix(" [默认]").trim()
        return all.filter { item ->
            item.notebookGuid == notebookGuid ||
                (cleanNbName.isNotBlank() && item.notebookName.equals(cleanNbName, ignoreCase = true))
        }
    }

    private suspend fun fetchNoteDetailContent(token: String, noteGuid: String): String {
        val payload = JSONObject()
            .put("guid", noteGuid)
            .put("source", "skill")
            .put(
                "resultSpec",
                JSONObject()
                    .put("includeContent", true)
                    .put("includeResources", false)
                    .put("includeTags", true)
                    .put("includeResourceContent", false),
            )
        val raw = postRaw(token, "/third/ai-chat-note/grpc-api/search/getNoteDetail", payload)
        val root = JSONObject(raw)
        checkApiStatus(root, allowEmptyResult = true)
        val data = root.optJSONObject("data") ?: return ""
        val detail = data.optJSONObject("dataDetail") ?: data
        val rawContent = detail.optString("content")
            .ifBlank { detail.optString("contentText") }
            .ifBlank { detail.optString("body") }
        return cleanYinxiangContent(rawContent)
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
                onProgress(0.10f, "正在拉取印象笔记「${rule.remoteSpaceName.ifBlank { "全部笔记本" }}」列表…")
                val remoteNotes = listRemoteNotes(cfg.authToken, spaceKey, rule.remoteSpaceName)
                remoteNotes.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteGuid, n.title, n.content)
                }
                remoteCandidatesLoaded = true

                remoteNotes.forEachIndexed { idx, item ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取印象笔记 (${idx + 1}/${remoteNotes.size})：${item.title.take(18)}")

                    val existing = byRemote[item.noteGuid]
                    if (existing != null && item.updatedMs > 0L && item.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val body = item.content.ifBlank {
                        runCatching { fetchNoteDetailContent(cfg.authToken, item.noteGuid) }.getOrDefault("")
                    }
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
