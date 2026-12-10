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
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ImaNotebook(
    val folderId: String,
    val name: String,
    val noteNumber: Int = 0,
    val folderType: Int = 0, // 0=USER_CREATE, 1=TOTAL, 2=UN_CATEGORIZED
)

data class ImaNoteInfo(
    val noteId: String,
    val title: String,
    val summary: String = "",
    val createTimeMs: Long = 0L,
    val modifyTimeMs: Long = 0L,
    val folderId: String = "",
    val folderName: String = "",
)

data class ImaConfig(
    val clientId: String = "",
    val apiKey: String = "",
    val cachedNotebooks: List<ImaNotebook> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = clientId.trim().isNotBlank() && apiKey.trim().isNotBlank()
}

/**
 * 0.39.0：腾讯 IMA（ima.qq.com）配置与 OpenAPI 凭证加密存储（Android Keystore AES-256-GCM）。
 */
object ImaConfigStore {
    private const val PREF_NAME = "wantnote_ima_prefs"
    private const val KEY_APIKEY_ENC = "ima_apikey_enc"
    private const val KEY_META_JSON = "ima_meta_json"
    private const val KEY_ALIAS = "wantnote_ima_apikey_aes"

    private val _state = MutableStateFlow<ImaConfig?>(null)

    fun observe(context: Context): StateFlow<ImaConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<ImaConfig>
    }

    fun load(context: Context): ImaConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val apiKey = decryptSecret(prefs.getString(KEY_APIKEY_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, apiKey)
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: ImaConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val encKey = if (config.apiKey.isBlank()) "" else encryptSecret(config.apiKey.trim())
        prefs.edit()
            .putString(KEY_APIKEY_ENC, encKey)
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config.copy(clientId = config.clientId.trim(), apiKey = config.apiKey.trim())
    }

    fun clear(context: Context) {
        save(context, ImaConfig())
    }

    internal fun toMetaJson(config: ImaConfig): String = JSONObject().apply {
        put("clientId", config.clientId)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedNotebooks", JSONArray().apply {
            config.cachedNotebooks.forEach { nb ->
                put(
                    JSONObject()
                        .put("folderId", nb.folderId)
                        .put("name", nb.name)
                        .put("noteNumber", nb.noteNumber)
                        .put("folderType", nb.folderType),
                )
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiKey: String): ImaConfig {
        if (raw.isBlank()) return ImaConfig(apiKey = apiKey)
        return runCatching {
            val o = JSONObject(raw)
            val notebooks = mutableListOf<ImaNotebook>()
            o.optJSONArray("cachedNotebooks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val nb = arr.optJSONObject(i) ?: continue
                    val id = nb.optString("folderId").trim()
                    val name = nb.optString("name").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        notebooks += ImaNotebook(
                            folderId = id,
                            name = name,
                            noteNumber = nb.optInt("noteNumber", 0),
                            folderType = nb.optInt("folderType", 0),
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
            ImaConfig(
                clientId = o.optString("clientId").trim(),
                apiKey = apiKey,
                cachedNotebooks = notebooks,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { ImaConfig(apiKey = apiKey) }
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
                val encrypted = cipher.doFinal(plain.toByteArray(StandardCharsets.UTF_8))
                val combined = ByteArray(iv.size + encrypted.size)
                System.arraycopy(iv, 0, combined, 0, iv.size)
                System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
                return "v1:" + Base64.encodeToString(combined, Base64.NO_WRAP)
            }
        }
        return "b64:" + Base64.encodeToString(plain.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
    }

    private fun decryptSecret(stored: String): String {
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
 * 0.39.0：腾讯 IMA（ima.qq.com）官方 OpenAPI 双向同步服务。
 *
 * - Base URL：`https://ima.qq.com`
 * - 鉴权头：`ima-openapi-clientid`、`ima-openapi-apikey`、`Content-Type: application/json`
 * - 笔记本列表：`POST /openapi/note/v1/list_notebook`
 * - 笔记列表：`POST /openapi/note/v1/list_note`
 * - 读取正文：`POST /openapi/note/v1/get_doc_content`（`target_content_format: 0`）
 * - 新建笔记：`POST /openapi/note/v1/import_doc`（`content_format: 1` Markdown）
 * - 追加更新：`POST /openapi/note/v1/append_doc`（`content_format: 1` Markdown）
 */
object ImaSyncService {
    const val BASE_URL = "https://ima.qq.com"
    const val AGENT_INTERFACE_URL = "https://ima.qq.com/agent-interface"
    const val ALL_NOTES_SENTINEL = "__ALL__"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun parseEnvelope(rawBody: String): Result<JSONObject> = runCatching {
        val obj = JSONObject(rawBody)
        val code = obj.optInt("code", -1)
        if (code != 0) {
            val msg = obj.optString("msg").trim()
            when (code) {
                20004 -> error("IMA 鉴权失败，请检查 Client ID 和 API Key 是否正确${if (msg.isNotBlank()) "（$msg）" else ""}")
                20002 -> error("IMA 接口触发限频，请稍后重试")
                210006 -> error("IMA_NOTE_DELETED")
                else -> error("IMA 接口错误（code=$code）${if (msg.isNotBlank()) "：$msg" else ""}")
            }
        }
        obj.optJSONObject("data") ?: obj
    }

    internal fun parseNotebooks(dataObj: JSONObject?): List<ImaNotebook> {
        val arr = dataObj?.optJSONArray("note_folder_infos") ?: return emptyList()
        val out = mutableListOf<ImaNotebook>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("folder_id").trim()
            val name = item.optString("name").trim()
            if (id.isNotEmpty() && name.isNotEmpty()) {
                out += ImaNotebook(
                    folderId = id,
                    name = name,
                    noteNumber = item.optInt("note_number", 0),
                    folderType = item.optInt("folder_type", 0),
                )
            }
        }
        return out
    }

    internal fun parseNoteList(dataObj: JSONObject?): List<ImaNoteInfo> {
        val arr = dataObj?.optJSONArray("note_book_list") ?: return emptyList()
        val out = mutableListOf<ImaNoteInfo>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("note_id").trim()
            if (id.isEmpty()) continue
            val ext = item.optJSONObject("note_ext_info")
            out += ImaNoteInfo(
                noteId = id,
                title = item.optString("title").trim(),
                summary = item.optString("summary").trim(),
                createTimeMs = item.optLong("create_time", 0L),
                modifyTimeMs = item.optLong("modify_time", 0L),
                folderId = ext?.optString("folder_id").orEmpty().trim(),
                folderName = ext?.optString("folder_name").orEmpty().trim(),
            )
        }
        return out
    }

    internal fun buildImportDocPayload(
        title: String,
        bodyMarkdown: String,
        folderId: String?,
        tags: List<String>,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val cleanBody = bodyMarkdown.trim()
        val md = buildString {
            if (!cleanBody.startsWith("# ")) {
                appendLine("# $cleanTitle")
                appendLine()
            }
            if (tags.isNotEmpty()) {
                appendLine(tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct().joinToString(" ") { "#$it" })
                appendLine()
            }
            append(cleanBody.ifBlank { cleanTitle })
        }
        val payload = JSONObject()
        payload.put("content_format", 1)
        payload.put("content", md)
        val fid = normalizeFolderId(folderId)
        if (fid.isNotEmpty()) {
            payload.put("folder_id", fid)
        }
        return payload
    }

    internal fun buildAppendDocPayload(
        noteId: String,
        updatedMarkdown: String,
    ): JSONObject {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val content = "\n\n---\n\n### 想记同步更新（$ts）\n\n${updatedMarkdown.trim()}"
        return JSONObject()
            .put("note_id", noteId.trim())
            .put("content_format", 1)
            .put("content", content)
    }

    internal fun normalizeFolderId(folderId: String?): String {
        val raw = folderId?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true)
        ) "" else raw
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    private suspend fun postApi(
        clientId: String,
        apiKey: String,
        path: String,
        bodyJson: JSONObject,
    ): JSONObject {
        val cid = clientId.trim()
        val key = apiKey.trim()
        require(cid.isNotBlank() && key.isNotBlank()) { "请先填写 IMA Client ID 和 API Key" }
        var attempt = 0
        while (true) {
            attempt += 1
            val req = Request.Builder()
                .url("$BASE_URL$path")
                .header("ima-openapi-clientid", cid)
                .header("ima-openapi-apikey", key)
                .header("Content-Type", "application/json")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
                .build()
            val (httpCode, rawBody) = http.newCall(req).execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
            if (httpCode == 429 && attempt <= 3) {
                delay(2000L * attempt)
                continue
            }
            if (httpCode !in 200..299) {
                error("连接 IMA 失败（HTTP $httpCode），请检查网络或凭证")
            }
            val parsed = parseEnvelope(rawBody)
            val errMsg = parsed.exceptionOrNull()?.message.orEmpty()
            if (errMsg.contains("限频") && attempt <= 3) {
                delay(2000L * attempt)
                continue
            }
            return parsed.getOrThrow()
        }
    }

    /**
     * 校验 Client ID + API Key 并拉取用户的全部 IMA 笔记本列表。
     */
    suspend fun verifyAndFetchNotebooks(
        clientId: String,
        apiKey: String,
    ): Result<List<ImaNotebook>> = withContext(Dispatchers.IO) {
        runCatching {
            val all = mutableListOf<ImaNotebook>()
            var cursor = "0"
            var page = 0
            while (page < 10) {
                page += 1
                val data = postApi(
                    clientId = clientId,
                    apiKey = apiKey,
                    path = "/openapi/note/v1/list_notebook",
                    bodyJson = JSONObject().put("cursor", cursor).put("limit", 20),
                )
                val batch = parseNotebooks(data)
                all += batch
                val isEnd = data.optBoolean("is_end", true)
                val nextCursor = data.optString("next_cursor").trim()
                if (isEnd || nextCursor.isEmpty() || nextCursor == cursor) break
                cursor = nextCursor
                delay(80L)
            }
            all.distinctBy { it.folderId }
        }
    }

    private suspend fun listRemoteNotes(
        clientId: String,
        apiKey: String,
        folderId: String?,
    ): List<ImaNoteInfo> {
        val all = mutableListOf<ImaNoteInfo>()
        val fid = normalizeFolderId(folderId)
        var cursor = ""
        var page = 0
        while (page < 25) {
            page += 1
            val reqBody = JSONObject()
                .put("folder_id", fid)
                .put("sort_type", 0)
                .put("cursor", cursor)
                .put("limit", 20)
            val data = postApi(clientId, apiKey, "/openapi/note/v1/list_note", reqBody)
            val batch = parseNoteList(data)
            if (batch.isEmpty()) break
            all += batch
            val isEnd = data.optBoolean("is_end", true)
            val nextCursor = data.optString("next_cursor").trim()
                .ifBlank { data.optString("cursor").trim() }
            if (isEnd || nextCursor.isEmpty() || nextCursor == cursor) break
            cursor = nextCursor
            delay(80L)
        }
        return all.distinctBy { it.noteId }
    }

    private suspend fun fetchRemoteNoteContent(
        clientId: String,
        apiKey: String,
        noteId: String,
    ): String {
        val data = postApi(
            clientId = clientId,
            apiKey = apiKey,
            path = "/openapi/note/v1/get_doc_content",
            bodyJson = JSONObject()
                .put("note_id", noteId.trim())
                .put("target_content_format", 0),
        )
        return data.optString("content").trim()
    }

    /**
     * 手动从 IMA 指定笔记本单向拉取到想记卡片盒。
     */
    suspend fun manualPullFromNotebook(
        context: Context,
        repository: NoteRepository,
        folderId: String,
        folderName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_ima_pull",
            name = "手动拉取：${folderName.ifBlank { "全部笔记" }}",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = folderId.trim().ifBlank { ALL_NOTES_SENTINEL },
            remoteSpaceName = folderName.trim().ifBlank { "全部笔记" },
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 执行单条 IMA 同步规则（支持 PULL / PUSH / BIDIRECTIONAL，参考语雀双向同步方案）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = ImaConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置 IMA Client ID 和 API Key" }
            val spaceKey = rule.remoteSpaceId.trim().ifBlank { ALL_NOTES_SENTINEL }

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

            // 阶段 A：拉取（IMA → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.10f, "正在获取 IMA「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」列表…")
                val remoteNotes = listRemoteNotes(cfg.clientId, cfg.apiKey, spaceKey)
                remoteNotes.forEach { n -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteId, n.title, n.summary) }
                remoteCandidatesLoaded = true
                remoteNotes.forEachIndexed { idx, info ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取 IMA 笔记 (${idx + 1}/${remoteNotes.size})：${info.title.ifBlank { "笔记" }.take(18)}")

                    val existing = byRemote[info.noteId]
                    if (existing != null && info.modifyTimeMs > 0L && info.modifyTimeMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val remoteText = runCatching { fetchRemoteNoteContent(cfg.clientId, cfg.apiKey, info.noteId) }
                        .getOrDefault(info.summary)
                        .ifBlank { info.summary }
                    val remoteTitle = info.title.ifBlank { "IMA 笔记" }
                    if (remoteText.isBlank() && info.title.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(remoteTitle, remoteText)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || info.modifyTimeMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, remoteTitle, remoteText)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = info.modifyTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[info.noteId] = newMap
                                byLocal[localNote.id] = newMap
                                if (updated != null) localById[localNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                skipped += 1
                            }
                            delay(70L)
                            return@forEachIndexed
                        }
                    }

                    val dup = localIndex.findDuplicate(
                        title = remoteTitle,
                        body = remoteText,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = info.noteId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = info.modifyTimeMs,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[info.noteId] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        delay(70L)
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, remoteTitle, remoteText) ?: created
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = info.noteId,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = info.modifyTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[info.noteId] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, remoteText)
                    pulledNew += 1
                    delay(70L)
                }
            }

            // 阶段 B：推送（想记 → IMA）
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
                onProgress(0.65f, "正在将卡片盒「${box.name}」推送至 IMA（共 ${filteredLocals.size} 条）…")

                if (!remoteCandidatesLoaded) {
                    runCatching { listRemoteNotes(cfg.clientId, cfg.apiKey, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { n -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteId, n.title, n.summary) }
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
                            skipped += 1
                            return@forEachIndexed
                        }
                    }
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            val appendRes = runCatching {
                                postApi(
                                    cfg.clientId,
                                    cfg.apiKey,
                                    "/openapi/note/v1/append_doc",
                                    buildAppendDocPayload(existing.remoteId, md.ifBlank { title }),
                                )
                            }
                            val finalRemoteId = if (appendRes.isSuccess) {
                                existing.remoteId
                            } else if (appendRes.exceptionOrNull()?.message == "IMA_NOTE_DELETED") {
                                val recreated = postApi(
                                    cfg.clientId,
                                    cfg.apiKey,
                                    "/openapi/note/v1/import_doc",
                                    buildImportDocPayload(title, md, spaceKey, tags),
                                )
                                recreated.optString("note_id").trim().ifBlank { existing.remoteId }
                            } else {
                                throw appendRes.exceptionOrNull()!!
                            }
                            val now = System.currentTimeMillis()
                            val newMap = existing.copy(
                                remoteId = finalRemoteId,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote.remove(existing.remoteId)
                            byRemote[finalRemoteId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(90L)
                        } else {
                            skipped += 1
                        }
                    } else {
                        val created = postApi(
                            cfg.clientId,
                            cfg.apiKey,
                            "/openapi/note/v1/import_doc",
                            buildImportDocPayload(title, md, spaceKey, tags),
                        )
                        val newNoteId = created.optString("note_id").trim()
                        if (newNoteId.isNotEmpty()) {
                            val now = System.currentTimeMillis()
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = newNoteId,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[newNoteId] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(newNoteId, title, md)
                        }
                        pushedNew += 1
                        delay(90L)
                    }
                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至 IMA (${idx + 1}/${filteredLocals.size})")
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

            ImaConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("IMA 同步"))
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到腾讯 IMA」——推送单篇笔记到指定 IMA 笔记本或默认笔记本。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        folderId: String,
        folderName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = ImaConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 腾讯 IMA」中配置 Client ID 与 API Key" }

            val spaceKey = normalizeFolderId(folderId).ifBlank { ALL_NOTES_SENTINEL }
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)

            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == spaceKey }.associateBy { it.localNoteId }.toMutableMap()
            val existing = spaceMappings[note.id]
            val finalRemoteId: String
            val actionLabel: String

            if (existing != null) {
                val appendRes = runCatching {
                    postApi(
                        cfg.clientId,
                        cfg.apiKey,
                        "/openapi/note/v1/append_doc",
                        buildAppendDocPayload(existing.remoteId, md.ifBlank { title }),
                    )
                }
                if (appendRes.isSuccess) {
                    finalRemoteId = existing.remoteId
                    actionLabel = "已追加更新"
                } else if (appendRes.exceptionOrNull()?.message == "IMA_NOTE_DELETED") {
                    val recreated = postApi(
                        cfg.clientId,
                        cfg.apiKey,
                        "/openapi/note/v1/import_doc",
                        buildImportDocPayload(title, md, spaceKey, tags),
                    )
                    finalRemoteId = recreated.optString("note_id").trim().ifBlank { existing.remoteId }
                    actionLabel = "已重新创建"
                } else {
                    throw appendRes.exceptionOrNull()!!
                }
            } else {
                val created = postApi(
                    cfg.clientId,
                    cfg.apiKey,
                    "/openapi/note/v1/import_doc",
                    buildImportDocPayload(title, md, spaceKey, tags),
                )
                finalRemoteId = created.optString("note_id").trim()
                actionLabel = "已新建"
            }

            val now = System.currentTimeMillis()
            if (finalRemoteId.isNotEmpty()) {
                spaceMappings[note.id] = ExternalNoteMapping(
                    localNoteId = note.id,
                    remoteId = finalRemoteId,
                    remoteSpaceId = spaceKey,
                    lastSyncedRemoteUpdatedMs = now,
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = lHash,
                )
            }
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            ImaConfigStore.save(
                context,
                cfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = now),
            )
            val label = folderName.ifBlank { "默认笔记本" }
            "已发送到腾讯 IMA「$label」（$actionLabel）"
        }
    }

}
