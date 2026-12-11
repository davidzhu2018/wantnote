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
 * 0.37.6：写拉松 Writeathon API 配置与双向同步映射（Keystore AES-256-GCM 加密保存）。
 * 官方文档：https://guide.writeathon.cn/help/tools/api.html
 */
data class WriteathonSpace(
    val id: String,
    val title: String,
    val emojiIcon: String = "",
)

data class WriteathonCard(
    val id: String,
    val title: String,
    val content: String,
    val createdMs: Long = 0L,
    val updatedMs: Long = 0L,
)

data class WriteathonCardMapping(
    val localNoteId: String,
    val remoteCardId: String,
    val lastSyncedRemoteUpdatedMs: Long = 0L,
    val lastSyncedLocalUpdatedMs: Long = 0L,
    val contentHash: String = "",
)

data class WriteathonConfig(
    val token: String = "",
    val userId: String = "",
    val username: String = "",
    /** 远端空间 ID；"" 或 "default" 表示默认空间。 */
    val spaceId: String = "default",
    val spaceTitle: String = "默认空间",
    /** 本地想记目标卡片盒名称（默认「写拉松」）。 */
    val targetBoxName: String = "写拉松",
    val lastSyncAt: Long = 0L,
    val cachedSpaces: List<WriteathonSpace> = emptyList(),
    val mappings: List<WriteathonCardMapping> = emptyList(),
) {
    fun isConfigured(): Boolean = token.trim().isNotBlank() && userId.trim().isNotBlank()

    fun isDefaultSpace(): Boolean = spaceId.isBlank() || spaceId.equals("default", ignoreCase = true)

    fun toJson(): String = JSONObject().apply {
        put("token", token)
        put("userId", userId)
        put("username", username)
        put("spaceId", spaceId)
        put("spaceTitle", spaceTitle)
        put("targetBoxName", targetBoxName)
        put("lastSyncAt", lastSyncAt)
        val spArr = JSONArray()
        cachedSpaces.forEach { sp ->
            spArr.put(
                JSONObject().apply {
                    put("id", sp.id)
                    put("title", sp.title)
                    put("emojiIcon", sp.emojiIcon)
                },
            )
        }
        put("cachedSpaces", spArr)
        val arr = JSONArray()
        mappings.forEach { m ->
            arr.put(
                JSONObject().apply {
                    put("localNoteId", m.localNoteId)
                    put("remoteCardId", m.remoteCardId)
                    put("lastSyncedRemoteUpdatedMs", m.lastSyncedRemoteUpdatedMs)
                    put("lastSyncedLocalUpdatedMs", m.lastSyncedLocalUpdatedMs)
                    put("contentHash", m.contentHash)
                },
            )
        }
        put("mappings", arr)
    }.toString()

    companion object {
        const val API_BASE = "https://api.writeathon.cn"
        const val DOCS_URL = "https://guide.writeathon.cn/help/tools/api.html"
        const val MAX_TITLE_LENGTH = 100
        const val MAX_CONTENT_LENGTH = 5000

        fun fromJson(raw: String?): WriteathonConfig {
            if (raw.isNullOrBlank()) return WriteathonConfig()
            return runCatching {
                val o = JSONObject(raw)
                val arr = o.optJSONArray("mappings")
                val list = mutableListOf<WriteathonCardMapping>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        val localId = m.optString("localNoteId").trim()
                        val remoteId = m.optString("remoteCardId").trim()
                        if (localId.isNotBlank() && remoteId.isNotBlank()) {
                            list += WriteathonCardMapping(
                                localNoteId = localId,
                                remoteCardId = remoteId,
                                lastSyncedRemoteUpdatedMs = m.optLong("lastSyncedRemoteUpdatedMs", 0L),
                                lastSyncedLocalUpdatedMs = m.optLong("lastSyncedLocalUpdatedMs", 0L),
                                contentHash = m.optString("contentHash"),
                            )
                        }
                    }
                }
                val spArr = o.optJSONArray("cachedSpaces")
                val cachedSpaceList = mutableListOf<WriteathonSpace>()
                if (spArr != null) {
                    for (i in 0 until spArr.length()) {
                        val spObj = spArr.optJSONObject(i) ?: continue
                        val sid = spObj.optString("id").trim()
                        if (sid.isNotBlank()) {
                            cachedSpaceList += WriteathonSpace(
                                id = sid,
                                title = spObj.optString("title").trim().ifBlank { if (sid == "default") "默认空间" else sid },
                                emojiIcon = spObj.optString("emojiIcon").trim(),
                            )
                        }
                    }
                }
                WriteathonConfig(
                    token = o.optString("token"),
                    userId = o.optString("userId"),
                    username = o.optString("username"),
                    spaceId = o.optString("spaceId", "default").ifBlank { "default" },
                    spaceTitle = o.optString("spaceTitle", "默认空间").ifBlank { "默认空间" },
                    targetBoxName = o.optString("targetBoxName", "写拉松").ifBlank { "写拉松" },
                    lastSyncAt = o.optLong("lastSyncAt", 0L),
                    cachedSpaces = cachedSpaceList,
                    mappings = list,
                )
            }.getOrDefault(WriteathonConfig())
        }
    }
}

object WriteathonConfigStore {
    private const val PREFS_NAME = "wantnote_writeathon_config"
    private const val KEY_ENC = "writeathon_cfg_enc"
    private const val KEY_FALLBACK = "writeathon_cfg_json"
    private const val KEYSTORE_ALIAS = "wantnote_writeathon_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(WriteathonConfig())

    fun observe(context: Context): StateFlow<WriteathonConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): WriteathonConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun save(context: Context, config: WriteathonConfig) {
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
            _state.value = WriteathonConfig.fromJson(raw)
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

data class WriteathonUserInfo(
    val id: String,
    val username: String,
    val email: String = "",
)

data class WriteathonSyncReport(
    val pulledNew: Int,
    val pulledUpdated: Int,
    val pushedNew: Int,
    val pushedUpdated: Int,
    val skipped: Int,
) {
    fun summary(): String =
        "写拉松双向同步完成：拉取新增 $pulledNew、更新 $pulledUpdated；推送新增 $pushedNew、更新 $pushedUpdated"
}

object WriteathonSyncService {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private fun friendlyError(errorCode: Int, message: String): String = when (errorCode) {
        1001 -> "当前账号没有写拉松高级版 API 权限"
        1002 -> "未提供写拉松集成 Token"
        1003 -> "写拉松集成 Token 不存在或已失效，请重新生成"
        1004 -> "没有该资源的操作权限"
        1005 -> "目标卡片或空间不存在"
        1011 -> "触发写拉松 API 限流，请稍后重试"
        else -> message.ifBlank { "写拉松接口请求失败（错误码：$errorCode）" }
    }

    /**
     * 统一执行 Writeathon API 请求，自动附带 `x-writeathon-token` 头并处理 HTTP 429 `Retry-After` 退避重试。
     */
    private suspend fun executeApi(
        token: String,
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
    ): JSONObject {
        val cleanToken = token.trim()
        require(cleanToken.isNotBlank()) { "请先填写写拉松集成 Token" }
        val url = "${WriteathonConfig.API_BASE}$path"
        val mediaType = "application/json; charset=utf-8".toMediaType()

        var attempt = 0
        while (true) {
            attempt += 1
            val builder = Request.Builder()
                .url(url)
                .header("x-writeathon-token", cleanToken)
                .header("Accept", "application/json")
            when (method) {
                "GET" -> builder.get()
                "POST" -> builder.post((bodyJson?.toString() ?: "{}").toRequestBody(mediaType))
                "PATCH" -> builder.patch((bodyJson?.toString() ?: "{}").toRequestBody(mediaType))
                else -> error("Unsupported method $method")
            }
            val (code, retryAfterSec, rawBody) = http.newCall(builder.build()).execute().use { resp ->
                val ra = resp.header("Retry-After")?.toLongOrNull() ?: 1L
                Triple(resp.code, ra, resp.body?.string().orEmpty())
            }
            if (code == 429 && attempt <= 3) {
                delay((retryAfterSec.coerceIn(1L, 5L)) * 1000L)
                continue
            }
            val json = runCatching { JSONObject(rawBody) }.getOrNull()
                ?: error("写拉松接口返回格式异常（HTTP $code）")
            if (code in 200..299 && json.optBoolean("success", false)) {
                return json
            }
            val errCode = json.optInt("errorCode", code)
            val errMsg = json.optString("message")
            error(friendlyError(errCode, errMsg))
        }
    }

    /** 1. 获取用户基本信息（自动拿到 userId 和 username，同时完成 Token 连通性验证）。 */
    suspend fun verifyTokenAndFetchMe(token: String): Result<WriteathonUserInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeApi(token, "GET", "/v1/me")
            val data = resp.optJSONObject("data") ?: error("未返回用户信息")
            val id = data.optString("id").ifBlank { data.optString("_id") }.trim()
            require(id.isNotBlank()) { "未能从 /v1/me 解析到用户 ID" }
            WriteathonUserInfo(
                id = id,
                username = data.optString("username").trim(),
                email = data.optString("email").trim(),
            )
        }
    }

    /** 2. 获取空间列表（默认空间 id="default" 始终排第一，非默认空间兼容 _id）。 */
    suspend fun fetchSpaces(token: String, userId: String): Result<List<WriteathonSpace>> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeApi(token, "GET", "/v1/users/$userId/spaces")
            parseSpacesArray(resp.optJSONArray("data"))
        }
    }

    internal fun parseSpacesArray(arr: JSONArray?): List<WriteathonSpace> {
        if (arr == null) return listOf(WriteathonSpace("default", "默认空间"))
        val out = mutableListOf<WriteathonSpace>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim().ifBlank { obj.optString("_id").trim() }
            if (id.isBlank()) continue
            val title = obj.optString("title").trim().ifBlank { if (id == "default") "默认空间" else "未命名空间" }
            out += WriteathonSpace(
                id = id,
                title = title,
                emojiIcon = obj.optString("emojiIcon").trim(),
            )
        }
        return if (out.isEmpty()) listOf(WriteathonSpace("default", "默认空间")) else out
    }

    internal fun parseCardObject(obj: JSONObject): WriteathonCard? {
        val id = obj.optString("_id").trim().ifBlank { obj.optString("id").trim() }
        if (id.isBlank()) return null
        return WriteathonCard(
            id = id,
            title = obj.optString("title").trim(),
            content = obj.optString("content"),
            createdMs = parseIsoDate(obj.optString("created")),
            updatedMs = parseIsoDate(obj.optString("updated")),
        )
    }

    internal fun parseIsoDate(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isBlank()) return 0L
        s.toLongOrNull()?.let { return if (it < 10_000_000_000L) it * 1000L else it }
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd HH:mm:ss",
        )
        for (p in patterns) {
            runCatching {
                val sdf = SimpleDateFormat(p, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                return sdf.parse(s)?.time ?: 0L
            }
        }
        return 0L
    }

    /** 3. 分页拉取指定空间的全部卡片。 */
    suspend fun listAllCards(
        token: String,
        userId: String,
        spaceId: String,
    ): List<WriteathonCard> {
        val all = mutableListOf<WriteathonCard>()
        var page = 1
        while (page <= 30) {
            val spaceQuery = if (spaceId.isBlank() || spaceId.equals("default", ignoreCase = true)) {
                "default"
            } else {
                URLEncoder.encode(spaceId, "UTF-8")
            }
            val resp = executeApi(
                token = token,
                method = "GET",
                path = "/v1/users/$userId/cards?space=$spaceQuery&page=$page&limit=100&sort=-updated",
            )
            val data = resp.optJSONObject("data") ?: break
            val list = data.optJSONArray("list")
            if (list != null) {
                for (i in 0 until list.length()) {
                    list.optJSONObject(i)?.let(::parseCardObject)?.let { all += it }
                }
            }
            if (!data.optBoolean("hasMore", false)) break
            page += 1
            delay(60L)
        }
        return all
    }

    /** 构造创建卡片请求体（POST /v1/users/:id/cards）。 */
    internal fun buildCreateCardPayload(
        title: String,
        content: String,
        spaceId: String,
        tags: List<Tag> = emptyList(),
    ): JSONObject {
        val cleanTitle = title.trim().take(WriteathonConfig.MAX_TITLE_LENGTH)
        val tagLine = tags.mapNotNull { it.path.trim().takeIf { p -> p.isNotBlank() } }
            .distinct()
            .joinToString(" ") { "#$it" }
        val finalContent = buildString {
            if (content.isNotBlank()) append(content.trim())
            if (tagLine.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(tagLine)
            }
        }.ifBlank { cleanTitle }.take(WriteathonConfig.MAX_CONTENT_LENGTH)

        return JSONObject().apply {
            if (cleanTitle.isNotBlank()) put("title", cleanTitle)
            put("content", finalContent)
            if (spaceId.isNotBlank() && !spaceId.equals("default", ignoreCase = true)) {
                put("space", spaceId)
            }
        }
    }

    /** 构造更新卡片请求体（PATCH /v1/users/:id/cards/:cardId，按文档要求不传 "default" 字面值）。 */
    internal fun buildUpdateCardPayload(
        title: String,
        content: String,
    ): JSONObject = JSONObject().apply {
        val cleanTitle = title.trim().take(WriteathonConfig.MAX_TITLE_LENGTH)
        if (cleanTitle.isNotBlank()) put("title", cleanTitle)
        put("content", content.trim().take(WriteathonConfig.MAX_CONTENT_LENGTH))
    }

    internal fun contentHash(title: String, content: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("${title.trim()}\n---\n${content.trim()}".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(24)
    }

    /** 4. 单条卡片长按「发送到写拉松 Writeathon」。 */
    suspend fun sendNoteToWriteathon(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<Tag>,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = WriteathonConfigStore.load(context)
        if (!cfg.isConfigured()) {
            return@withContext Result.failure(
                IllegalStateException("请先在「设置 → 生态互联 → 写拉松 Writeathon」中配置集成 Token 并验证"),
            )
        }
        val payload = buildCreateCardPayload(
            title = note.title,
            content = contentMarkdown,
            spaceId = cfg.spaceId,
            tags = tags,
        )
        if (payload.optString("content").isBlank()) {
            return@withContext Result.failure(IllegalStateException("笔记内容为空，无法发送到写拉松"))
        }
        runCatching {
            val resp = executeApi(
                token = cfg.token,
                method = "POST",
                path = "/v1/users/${cfg.userId}/cards",
                bodyJson = payload,
            )
            val action = resp.optString("action")
            if (action == "append") "已追加到写拉松同名卡片（${cfg.spaceTitle}）" else "已发送到写拉松 Writeathon（${cfg.spaceTitle}）"
        }
    }

    /**
     * 5. 写拉松 ↔ 想记 双向同步：
     * - 拉取远端新增/更新的卡片到本地目标卡片盒；
     * - 推送本地目标卡片盒中新增/更新的笔记到写拉松（新建 POST / 更新 PATCH）；
     * - 维护本地 noteId ↔ 远端 cardId 映射与内容哈希，避免重复导入或死循环推送。
     */
    suspend fun syncBidirectional(
        context: Context,
        repository: NoteRepository,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<WriteathonSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WriteathonConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置写拉松集成 Token 并点击验证" }

            onProgress(0.08f, "正在连接写拉松并拉取卡片列表…")
            val remoteCards = listAllCards(cfg.token, cfg.userId, cfg.spaceId)

            val box = repository.getBoxByName(cfg.targetBoxName)
                ?: repository.createBox(cfg.targetBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes()
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val mappingByRemote = cfg.mappings.associateBy { it.remoteCardId }.toMutableMap()
            val mappingByLocal = cfg.mappings.associateBy { it.localNoteId }.toMutableMap()

            // 0.39.1：使用全局去重索引（优先目标卡片盒，兼顾跨盒与标准化标题/正文指纹）
            val boxNotes = allLocalNotes.filter { it.boxId == box.id }
            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // 阶段 A：远端 -> 本地
            onProgress(0.30f, "正在合并写拉松远端卡片（共 ${remoteCards.size} 条）…")
            for (card in remoteCards) {
                val rHash = contentHash(card.title, card.content)
                val existingMap = mappingByRemote[card.id]
                if (existingMap != null) {
                    val localNote = localById[existingMap.localNoteId]
                    if (localNote != null) {
                        val localMd = repository.loadContent(localNote)
                        val lHash = contentHash(localNote.title, localMd)
                        val remoteChanged = rHash != existingMap.contentHash && card.updatedMs >= existingMap.lastSyncedRemoteUpdatedMs
                        val localChanged = lHash != existingMap.contentHash && localNote.updatedAt > existingMap.lastSyncedLocalUpdatedMs
                        if (remoteChanged && (!localChanged || card.updatedMs >= localNote.updatedAt)) {
                            val updatedNote = repository.saveMarkdown(localNote.id, card.title, card.content)
                            val finalLocalTs = updatedNote?.updatedAt ?: System.currentTimeMillis()
                            val newMap = existingMap.copy(
                                lastSyncedRemoteUpdatedMs = card.updatedMs,
                                lastSyncedLocalUpdatedMs = finalLocalTs,
                                contentHash = rHash,
                            )
                            mappingByRemote[card.id] = newMap
                            mappingByLocal[localNote.id] = newMap
                            if (updatedNote != null) localById[localNote.id] = updatedNote
                            pulledUpdated += 1
                        } else {
                            skipped += 1
                        }
                        continue
                    }
                }

                // 未映射：检查本地目标盒是否已有相同内容的笔记
                val dupNote = localIndex.findDuplicate(
                    title = card.title,
                    body = card.content,
                    preferredBoxId = box.id,
                    excludeNoteIds = mappingByLocal.keys,
                )
                if (dupNote != null) {
                    val newMap = WriteathonCardMapping(
                        localNoteId = dupNote.id,
                        remoteCardId = card.id,
                        lastSyncedRemoteUpdatedMs = card.updatedMs,
                        lastSyncedLocalUpdatedMs = dupNote.updatedAt,
                        contentHash = rHash,
                    )
                    mappingByRemote[card.id] = newMap
                    mappingByLocal[dupNote.id] = newMap
                    skipped += 1
                    continue
                }

                // 新建本地笔记并归入目标卡片盒
                val created = repository.createBlank()
                repository.assignNoteToBox(created.id, box.id)
                val saved = repository.saveMarkdown(created.id, card.title, card.content) ?: created
                val newMap = WriteathonCardMapping(
                    localNoteId = saved.id,
                    remoteCardId = card.id,
                    lastSyncedRemoteUpdatedMs = card.updatedMs,
                    lastSyncedLocalUpdatedMs = saved.updatedAt,
                    contentHash = rHash,
                )
                mappingByRemote[card.id] = newMap
                mappingByLocal[saved.id] = newMap
                localById[saved.id] = saved
                localIndex.register(saved, card.content)
                pulledNew += 1
            }

            // 阶段 B：本地 -> 远端（目标卡片盒中的所有笔记 + 已有映射的笔记）
            val localCandidates = (boxNotes + mappingByLocal.keys.mapNotNull { localById[it] }).distinctBy { it.id }
            onProgress(0.65f, "正在推送本地变更到写拉松（检查 ${localCandidates.size} 条）…")
            var createdAnyRemote = false
            val newlyPushedLocals = mutableListOf<Pair<Note, String>>() // (note, hash)

            for (localNote in localCandidates) {
                val localMd = repository.loadContent(localNote)
                if (localNote.title.isBlank() && localMd.isBlank()) continue
                val lHash = contentHash(localNote.title, localMd)
                val existingMap = mappingByLocal[localNote.id]
                if (existingMap != null) {
                    if (lHash != existingMap.contentHash && localNote.updatedAt > existingMap.lastSyncedLocalUpdatedMs) {
                        val patchPayload = buildUpdateCardPayload(localNote.title, localMd)
                        val resp = executeApi(
                            token = cfg.token,
                            method = "PATCH",
                            path = "/v1/users/${cfg.userId}/cards/${existingMap.remoteCardId}",
                            bodyJson = patchPayload,
                        )
                        val updatedRemoteTs = parseIsoDate(resp.optJSONObject("data")?.optString("updated"))
                            .takeIf { it > 0L } ?: System.currentTimeMillis()
                        val newMap = existingMap.copy(
                            lastSyncedRemoteUpdatedMs = updatedRemoteTs,
                            lastSyncedLocalUpdatedMs = localNote.updatedAt,
                            contentHash = lHash,
                        )
                        mappingByRemote[existingMap.remoteCardId] = newMap
                        mappingByLocal[localNote.id] = newMap
                        pushedUpdated += 1
                        delay(60L)
                    }
                } else {
                    val tags = repository.getTagsForNote(localNote.id)
                    val createPayload = buildCreateCardPayload(localNote.title, localMd, cfg.spaceId, tags)
                    executeApi(
                        token = cfg.token,
                        method = "POST",
                        path = "/v1/users/${cfg.userId}/cards",
                        bodyJson = createPayload,
                    )
                    pushedNew += 1
                    createdAnyRemote = true
                    newlyPushedLocals += (localNote to lHash)
                    delay(60L)
                }
            }

            // 若有新推送卡片，拉取一次最新列表以建立 remoteCardId 映射，防止下次重复拉回
            if (createdAnyRemote) {
                onProgress(0.88f, "正在关联新推送卡片的远端 ID…")
                val refreshed = runCatching { listAllCards(cfg.token, cfg.userId, cfg.spaceId) }.getOrDefault(emptyList())
                for ((localNote, lHash) in newlyPushedLocals) {
                    val matched = refreshed.firstOrNull { rc ->
                        rc.id !in mappingByRemote && (
                            contentHash(rc.title, rc.content) == lHash ||
                                (localNote.title.isNotBlank() && rc.title == localNote.title.trim().take(WriteathonConfig.MAX_TITLE_LENGTH))
                            )
                    }
                    if (matched != null) {
                        val newMap = WriteathonCardMapping(
                            localNoteId = localNote.id,
                            remoteCardId = matched.id,
                            lastSyncedRemoteUpdatedMs = matched.updatedMs,
                            lastSyncedLocalUpdatedMs = localNote.updatedAt,
                            contentHash = contentHash(matched.title, matched.content),
                        )
                        mappingByRemote[matched.id] = newMap
                        mappingByLocal[localNote.id] = newMap
                    }
                }
            }

            val finalCfg = cfg.copy(
                lastSyncAt = System.currentTimeMillis(),
                mappings = mappingByLocal.values.toList(),
            )
            WriteathonConfigStore.save(context, finalCfg)
            onProgress(1.0f, "双向同步完成")

            WriteathonSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
        }
    }

    const val DEFAULT_SPACE_ID = "default"

    fun normalizeSpaceKey(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isBlank() || trimmed.equals("DEFAULT", ignoreCase = true) || trimmed.equals("ALL", ignoreCase = true)) {
            DEFAULT_SPACE_ID
        } else {
            trimmed
        }
    }

    fun availableSpaceOptions(cfg: WriteathonConfig): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val seen = LinkedHashSet<String>()
        fun add(id: String, title: String, emoji: String = "") {
            val cleanId = normalizeSpaceKey(id)
            if (seen.add(cleanId)) {
                val baseTitle = title.trim().ifBlank { if (cleanId == DEFAULT_SPACE_ID) "默认空间" else cleanId }
                val label = if (emoji.isNotBlank()) "$emoji $baseTitle" else baseTitle
                out += (cleanId to label)
            }
        }
        cfg.cachedSpaces.forEach { sp -> add(sp.id, sp.title, sp.emojiIcon) }
        if (cfg.spaceId.isNotBlank()) {
            add(cfg.spaceId, cfg.spaceTitle)
        }
        if (seen.isEmpty() || DEFAULT_SPACE_ID !in seen) {
            add(DEFAULT_SPACE_ID, "默认空间")
        }
        return out
    }

    /**
     * 0.42.8：供跨平台「桥接互联」调用的规则执行入口（支持 PULL / PUSH / BIDIRECTIONAL）。
     * 与中转卡片盒完全隔离，不改动用户在其他卡片盒中的常规写拉松同步映射。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        @Suppress("UNUSED_PARAMETER") persistRuleStatus: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WriteathonConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在生态互联中配置写拉松集成 Token 并验证" }
            val targetSpaceId = normalizeSpaceKey(rule.remoteSpaceId.ifBlank { cfg.spaceId })
            val boxName = rule.localBoxName.trim().ifBlank { cfg.targetBoxName.ifBlank { "写拉松" } }
            val box = repository.getBoxByName(boxName)
                ?: repository.createBox(boxName)
                ?: repository.ensureDefaultBox()
            val cleanTagFilter = rule.tagFilter.trim().removePrefix("#")

            var pulledNew = 0
            var pushedNew = 0
            var skipped = 0

            val doPull = rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL
            val doPush = rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL

            onProgress(0.10f, "正在拉取写拉松空间卡片列表…")
            val remoteCards = listAllCards(cfg.token, cfg.userId, targetSpaceId)

            if (doPull) {
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                val hubFingerprints = HashSet<String>()
                boxNotes.forEach { n ->
                    val md = repository.loadContent(n).ifBlank { n.body }.trim()
                    val t = SearchText.displayTitle(n)
                    hubFingerprints += SyncDeduplicator.fingerprint(t, md)
                }

                remoteCards.forEachIndexed { idx, card ->
                    if (cleanTagFilter.isNotBlank() &&
                        !card.content.contains("#$cleanTagFilter", ignoreCase = true) &&
                        !card.title.contains(cleanTagFilter, ignoreCase = true)
                    ) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val title = card.title.trim().ifBlank { "写拉松卡片" }
                    val md = card.content.trim()
                    if (title.isBlank() && md.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val fp = SyncDeduplicator.fingerprint(title, md)
                    if (!hubFingerprints.add(fp)) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    repository.saveMarkdown(created.id, title, md)
                    pulledNew += 1
                    onProgress(
                        0.15f + 0.35f * (idx + 1).toFloat() / remoteCards.size.coerceAtLeast(1),
                        "正在从写拉松拉取 (${idx + 1}/${remoteCards.size})",
                    )
                }
            }

            if (doPush) {
                val remoteFingerprints = HashSet<String>()
                val remoteHashes = HashSet<String>()
                remoteCards.forEach { rc ->
                    remoteFingerprints += SyncDeduplicator.fingerprint(rc.title, rc.content)
                    remoteHashes += contentHash(
                        rc.title.trim().take(WriteathonConfig.MAX_TITLE_LENGTH),
                        rc.content.trim().take(WriteathonConfig.MAX_CONTENT_LENGTH),
                    )
                }
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                val candidates = if (cleanTagFilter.isBlank()) {
                    boxNotes
                } else {
                    boxNotes.filter { n ->
                        repository.getTagsForNote(n.id).any { it.path.equals(cleanTagFilter, ignoreCase = true) }
                    }
                }
                candidates.forEachIndexed { idx, localNote ->
                    val rawMd = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(localNote)).trim()
                    val title = SearchText.displayTitle(localNote).ifBlank { "想记笔记" }
                    if (title.isBlank() && rawMd.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val fp = SyncDeduplicator.fingerprint(title, rawMd)
                    val hash = contentHash(
                        title.trim().take(WriteathonConfig.MAX_TITLE_LENGTH),
                        rawMd.trim().take(WriteathonConfig.MAX_CONTENT_LENGTH),
                    )
                    if (fp in remoteFingerprints || hash in remoteHashes) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val tags = repository.getTagsForNote(localNote.id)
                    val payload = buildCreateCardPayload(title, rawMd, targetSpaceId, tags)
                    if (payload.optString("content").isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    executeApi(
                        token = cfg.token,
                        method = "POST",
                        path = "/v1/users/${cfg.userId}/cards",
                        bodyJson = payload,
                    )
                    remoteFingerprints += fp
                    remoteHashes += hash
                    pushedNew += 1
                    delay(60L)
                    onProgress(
                        0.55f + 0.42f * (idx + 1).toFloat() / candidates.size.coerceAtLeast(1),
                        "正在推送至写拉松 (${idx + 1}/${candidates.size})",
                    )
                }
            }

            onProgress(1.0f, "写拉松桥接同步完成")
            ExternalSyncReport(
                pulledNew = pulledNew,
                pushedNew = pushedNew,
                skipped = skipped,
            )
        }
    }
}
