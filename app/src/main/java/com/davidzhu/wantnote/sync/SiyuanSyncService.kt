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
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SiyuanNotebook(
    val id: String,
    val name: String,
    val closed: Boolean = false,
)

data class SiyuanDocRow(
    val id: String,
    val boxId: String,
    val hpath: String,
    val title: String,
    val updatedMs: Long = 0L,
    val tags: List<String> = emptyList(),
)

data class SiyuanConfig(
    val host: String = "",
    val port: String = "6806",
    val apiToken: String = "",
    val subNotebookPath: String = "",
    val cachedNotebooks: List<SiyuanNotebook> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = host.trim().isNotBlank() && apiToken.trim().isNotBlank()
}

/**
 * 0.38.9：思源笔记（SiYuan）配置与 API Token 加密存储（Android Keystore AES-256-GCM）。
 */
object SiyuanConfigStore {
    private const val PREF_NAME = "wantnote_siyuan_prefs"
    private const val KEY_TOKEN_ENC = "siyuan_token_enc"
    private const val KEY_META_JSON = "siyuan_meta_json"
    private const val KEY_ALIAS = "wantnote_siyuan_token_aes"

    private val _state = MutableStateFlow<SiyuanConfig?>(null)

    fun observe(context: Context): StateFlow<SiyuanConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<SiyuanConfig>
    }

    fun load(context: Context): SiyuanConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptToken(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: SiyuanConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val encToken = if (config.apiToken.isBlank()) "" else encryptToken(config.apiToken.trim())
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encToken)
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config.copy(apiToken = config.apiToken.trim())
    }

    fun clear(context: Context) {
        save(context, SiyuanConfig())
    }

    internal fun toMetaJson(config: SiyuanConfig): String = JSONObject().apply {
        put("host", config.host)
        put("port", config.port)
        put("subNotebookPath", config.subNotebookPath)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedNotebooks", JSONArray().apply {
            config.cachedNotebooks.forEach { nb ->
                put(JSONObject().put("id", nb.id).put("name", nb.name).put("closed", nb.closed))
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, token: String): SiyuanConfig {
        if (raw.isBlank()) return SiyuanConfig(apiToken = token)
        return runCatching {
            val o = JSONObject(raw)
            val notebooks = mutableListOf<SiyuanNotebook>()
            o.optJSONArray("cachedNotebooks")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val nb = arr.optJSONObject(i) ?: continue
                    val id = nb.optString("id").trim()
                    val name = nb.optString("name").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        notebooks += SiyuanNotebook(id = id, name = name, closed = nb.optBoolean("closed", false))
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
            SiyuanConfig(
                host = o.optString("host").trim(),
                port = o.optString("port", "6806").trim().ifBlank { "6806" },
                apiToken = token,
                subNotebookPath = o.optString("subNotebookPath").trim(),
                cachedNotebooks = notebooks,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { SiyuanConfig(apiToken = token) }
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
 * 0.38.9：思源笔记（SiYuan Kernel HTTP API）双向同步服务。
 *
 * - 支持网络地址（局域网 IP / 域名 / 完整 URL）+ 端口号（默认 6806）+ API token + 可选子笔记本路径
 * - 鉴权头：`Authorization: Token <apiToken>`
 * - 校验并拉取笔记本：`POST /api/notebook/lsNotebooks`
 * - 拉取文档列表：`POST /api/query/sql`
 * - 导出 Markdown：`POST /api/export/exportMdContent`
 * - 创建/更新文档：`POST /api/filetree/createDocWithMd`、`POST /api/filetree/removeDocByID`、`POST /api/attr/setBlockAttrs`
 */
object SiyuanSyncService {
    const val DOCS_URL = "https://docs.xmnote.com/#/export/siyuan"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val INVALID_PATH_CHARS = Regex("""[\\/:*?"<>|\r\n\t]+""")

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    internal fun buildBaseUrl(host: String, port: String): String {
        val cleanHost = host.trim().trimEnd('/')
        require(cleanHost.isNotEmpty()) { "请填写思源笔记网络地址（例如 192.168.3.106）" }
        val cleanPort = port.trim()
        val hasScheme = cleanHost.startsWith("http://", ignoreCase = true) ||
            cleanHost.startsWith("https://", ignoreCase = true)
        val withScheme = if (hasScheme) cleanHost else "http://$cleanHost"
        val afterScheme = withScheme.substringAfter("://")
        val authority = afterScheme.substringBefore("/")
        return if (authority.contains(":") || cleanPort.isEmpty()) {
            withScheme
        } else {
            val scheme = withScheme.substringBefore("://")
            val restPath = afterScheme.substringAfter("/", "")
            if (restPath.isEmpty()) "$scheme://$authority:$cleanPort"
            else "$scheme://$authority:$cleanPort/$restPath"
        }
    }

    internal fun buildDocPath(subNotebookPath: String, title: String, fallbackId: String): String {
        val sub = subNotebookPath.trim().trim('/')
        val cleanTitle = title.trim()
            .replace(INVALID_PATH_CHARS, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(80)
            .ifBlank { "想记笔记-${fallbackId.take(8)}" }
        return if (sub.isEmpty()) "/$cleanTitle" else "/$sub/$cleanTitle"
    }

    internal fun parseSiyuanTimestamp(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.length < 14) return 0L
        return runCatching {
            SimpleDateFormat("yyyyMMddHHmmss", Locale.US).parse(s.take(14))?.time ?: 0L
        }.getOrDefault(0L)
    }

    internal fun parseNotebooks(dataObj: JSONObject?): List<SiyuanNotebook> {
        val arr = dataObj?.optJSONArray("notebooks") ?: return emptyList()
        val out = mutableListOf<SiyuanNotebook>()
        for (i in 0 until arr.length()) {
            val nb = arr.optJSONObject(i) ?: continue
            val id = nb.optString("id").trim()
            val name = nb.optString("name").trim()
            val closed = nb.optBoolean("closed", false)
            if (id.isNotEmpty() && name.isNotEmpty() && !closed) {
                out += SiyuanNotebook(id = id, name = name, closed = false)
            }
        }
        return out
    }

    internal fun parseSqlDocRows(dataArr: JSONArray?): List<SiyuanDocRow> {
        if (dataArr == null) return emptyList()
        val out = mutableListOf<SiyuanDocRow>()
        for (i in 0 until dataArr.length()) {
            val row = dataArr.optJSONObject(i) ?: continue
            val id = row.optString("id").trim()
            val boxId = row.optString("box").trim()
            if (id.isEmpty()) continue
            val hpath = row.optString("hpath").trim()
            val title = row.optString("content").trim()
                .ifBlank { hpath.substringAfterLast('/').trim() }
                .ifBlank { "思源笔记" }
            val rawTag = row.optString("tag").trim()
            val tags = rawTag.split("#", " ", ",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            out += SiyuanDocRow(
                id = id,
                boxId = boxId,
                hpath = hpath,
                title = title,
                updatedMs = parseSiyuanTimestamp(row.optString("updated")),
                tags = tags,
            )
        }
        return out
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun postApi(baseUrl: String, token: String, path: String, bodyJson: JSONObject = JSONObject()): Any? {
        val cleanToken = token.trim()
        require(cleanToken.isNotBlank()) { "请填写思源笔记 API token" }
        val req = Request.Builder()
            .url("$baseUrl$path")
            .header("Authorization", "Token $cleanToken")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
            .build()
        return http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                error("连接思源笔记失败（HTTP ${resp.code}），请检查网络地址、端口与 API token")
            }
            val obj = JSONObject(raw)
            val code = obj.optInt("code", -1)
            if (code != 0) {
                val msg = obj.optString("msg").trim().ifBlank { "思源接口返回错误（code=$code）" }
                error(msg)
            }
            obj.opt("data")
        }
    }

    suspend fun verifyAndFetchNotebooks(
        host: String,
        port: String,
        apiToken: String,
    ): Result<List<SiyuanNotebook>> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = buildBaseUrl(host, port)
            val data = postApi(baseUrl, apiToken, "/api/notebook/lsNotebooks", JSONObject()) as? JSONObject
            parseNotebooks(data)
        }
    }

    suspend fun manualPullFromNotebook(
        context: Context,
        repository: NoteRepository,
        notebookId: String,
        notebookName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_siyuan_pull",
            name = "手动拉取：$notebookName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = notebookId,
            remoteSpaceName = notebookName,
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 执行单条思源笔记同步规则（支持 PULL / PUSH / BIDIRECTIONAL，参考语雀双向同步方案）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = SiyuanConfigStore.load(context)
            require(cfg.isConfigured()) { "请先配置思源笔记网络地址、端口与 API token" }
            val notebookId = rule.remoteSpaceId.trim()
            require(notebookId.isNotEmpty()) { "规则未指定思源笔记本" }

            val baseUrl = buildBaseUrl(cfg.host, cfg.port)
            val subPrefix = cfg.subNotebookPath.trim().trim('/')
            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { it.remoteSpaceId == notebookId }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { it.remoteSpaceId == notebookId }
                .associateBy { it.localNoteId }.toMutableMap()

            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }
            val remoteCandidates = ArrayList<SyncDeduplicator.RemoteDocCandidate>()
            var remoteCandidatesLoaded = false

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // 阶段 A：拉取（思源 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.10f, "正在查询思源笔记本「${rule.remoteSpaceName}」文档列表…")
                val safeNbId = notebookId.replace("'", "''")
                val sql = "SELECT id, box, hpath, content, updated, tag FROM blocks WHERE type = 'd' AND box = '$safeNbId' ORDER BY updated DESC LIMIT 500"
                val rowsArr = postApi(baseUrl, cfg.apiToken, "/api/query/sql", JSONObject().put("stmt", sql)) as? JSONArray
                val docs = parseSqlDocRows(rowsArr).filter { row ->
                    if (subPrefix.isEmpty()) true
                    else row.hpath.startsWith("/$subPrefix/", ignoreCase = true) || row.hpath.equals("/$subPrefix", ignoreCase = true)
                }

                docs.forEach { d -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.id, d.title) }
                remoteCandidatesLoaded = true
                docs.forEachIndexed { idx, doc ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / docs.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取思源文档 (${idx + 1}/${docs.size})：${doc.title.take(18)}")

                    val existing = byRemote[doc.id]
                    if (existing != null && doc.updatedMs > 0L && doc.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val exportData = runCatching {
                        postApi(baseUrl, cfg.apiToken, "/api/export/exportMdContent", JSONObject().put("id", doc.id)) as? JSONObject
                    }.getOrNull()
                    val remoteMd = exportData?.optString("content").orEmpty().trim()
                    if (remoteMd.isBlank() && doc.title.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(doc.title, remoteMd)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || doc.updatedMs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, doc.title, remoteMd)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = doc.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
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
                            delay(50L)
                            return@forEachIndexed
                        }
                    }

                    val dup = localIndex.findDuplicate(
                        title = doc.title,
                        body = remoteMd,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = doc.id,
                            remoteSpaceId = notebookId,
                            lastSyncedRemoteUpdatedMs = doc.updatedMs,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[doc.id] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        delay(50L)
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, doc.title, remoteMd) ?: created
                    doc.tags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = doc.id,
                        remoteSpaceId = notebookId,
                        lastSyncedRemoteUpdatedMs = doc.updatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[doc.id] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, remoteMd)
                    pulledNew += 1
                    delay(50L)
                }
            }

            // 阶段 B：推送（想记 → 思源）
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
                onProgress(0.65f, "正在将卡片盒「${box.name}」推送至思源（共 ${filteredLocals.size} 条）…")

                if (!remoteCandidatesLoaded) {
                    val safeNbId = notebookId.replace("'", "''")
                    val sql = "SELECT id, box, hpath, content, updated, tag FROM blocks WHERE type = 'd' AND box = '$safeNbId' ORDER BY updated DESC LIMIT 500"
                    val rowsArr = runCatching {
                        postApi(baseUrl, cfg.apiToken, "/api/query/sql", JSONObject().put("stmt", sql)) as? JSONArray
                    }.getOrNull()
                    parseSqlDocRows(rowsArr).filter { row ->
                        if (subPrefix.isEmpty()) true
                        else row.hpath.startsWith("/$subPrefix/", ignoreCase = true) || row.hpath.equals("/$subPrefix", ignoreCase = true)
                    }.forEach { d -> remoteCandidates += SyncDeduplicator.RemoteDocCandidate(d.id, d.title) }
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
                                remoteSpaceId = notebookId,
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
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }.filter { it.isNotBlank() }
                    val pushMd = buildString {
                        if (tags.isNotEmpty()) {
                            appendLine(tags.joinToString(" ") { "#$it#" })
                            appendLine()
                        }
                        append(md.ifBlank { title })
                    }

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            runCatching {
                                postApi(baseUrl, cfg.apiToken, "/api/filetree/removeDocByID", JSONObject().put("id", existing.remoteId))
                            }
                            val docPath = buildDocPath(subPrefix, title, localNote.id)
                            val newDocId = postApi(
                                baseUrl,
                                cfg.apiToken,
                                "/api/filetree/createDocWithMd",
                                JSONObject()
                                    .put("notebook", notebookId)
                                    .put("path", docPath)
                                    .put("markdown", pushMd),
                            )?.toString()?.trim().orEmpty().ifBlank { existing.remoteId }
                            runCatching {
                                postApi(
                                    baseUrl,
                                    cfg.apiToken,
                                    "/api/attr/setBlockAttrs",
                                    JSONObject()
                                        .put("id", newDocId)
                                        .put("attrs", JSONObject().put("custom-wantnote-id", localNote.id)),
                                )
                            }
                            val now = System.currentTimeMillis()
                            val newMap = existing.copy(
                                remoteId = newDocId,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote.remove(existing.remoteId)
                            byRemote[newDocId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(60L)
                        } else {
                            skipped += 1
                        }
                    } else {
                        val docPath = buildDocPath(subPrefix, title, localNote.id)
                        val newDocId = postApi(
                            baseUrl,
                            cfg.apiToken,
                            "/api/filetree/createDocWithMd",
                            JSONObject()
                                .put("notebook", notebookId)
                                .put("path", docPath)
                                .put("markdown", pushMd),
                        )?.toString()?.trim().orEmpty()
                        if (newDocId.isNotEmpty()) {
                            runCatching {
                                postApi(
                                    baseUrl,
                                    cfg.apiToken,
                                    "/api/attr/setBlockAttrs",
                                    JSONObject()
                                        .put("id", newDocId)
                                        .put("attrs", JSONObject().put("custom-wantnote-id", localNote.id)),
                                )
                            }
                            val now = System.currentTimeMillis()
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = newDocId,
                                remoteSpaceId = notebookId,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[newDocId] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(newDocId, title, md)
                        }
                        pushedNew += 1
                        delay(60L)
                    }
                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至思源 (${idx + 1}/${filteredLocals.size})")
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == notebookId }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else cfg.rules

            SiyuanConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("思源同步"))
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到思源笔记」——推送单篇笔记到指定思源笔记本。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        notebookId: String,
        notebookName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = SiyuanConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 思源笔记」中配置网络地址、端口与 API token" }
            val nbId = notebookId.trim()
            require(nbId.isNotEmpty()) { "请选择目标思源笔记本" }

            val baseUrl = buildBaseUrl(cfg.host, cfg.port)
            val subPrefix = cfg.subNotebookPath.trim().trim('/')
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)
            val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }
            val pushMd = buildString {
                if (cleanTags.isNotEmpty()) {
                    appendLine(cleanTags.joinToString(" ") { "#$it#" })
                    appendLine()
                }
                append(md.ifBlank { title })
            }

            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == nbId }.associateBy { it.localNoteId }.toMutableMap()
            val existing = spaceMappings[note.id]
            val actionLabel: String
            if (existing != null) {
                runCatching {
                    postApi(baseUrl, cfg.apiToken, "/api/filetree/removeDocByID", JSONObject().put("id", existing.remoteId))
                }
                actionLabel = "已更新"
            } else {
                actionLabel = "已新建"
            }

            val docPath = buildDocPath(subPrefix, title, note.id)
            val newDocId = postApi(
                baseUrl,
                cfg.apiToken,
                "/api/filetree/createDocWithMd",
                JSONObject()
                    .put("notebook", nbId)
                    .put("path", docPath)
                    .put("markdown", pushMd),
            )?.toString()?.trim().orEmpty().ifBlank { existing?.remoteId.orEmpty() }

            if (newDocId.isNotEmpty()) {
                runCatching {
                    postApi(
                        baseUrl,
                        cfg.apiToken,
                        "/api/attr/setBlockAttrs",
                        JSONObject()
                            .put("id", newDocId)
                            .put("attrs", JSONObject().put("custom-wantnote-id", note.id)),
                    )
                }
                val now = System.currentTimeMillis()
                spaceMappings[note.id] = ExternalNoteMapping(
                    localNoteId = note.id,
                    remoteId = newDocId,
                    remoteSpaceId = nbId,
                    lastSyncedRemoteUpdatedMs = now,
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = lHash,
                )
            }

            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == nbId }
            SiyuanConfigStore.save(
                context,
                cfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = System.currentTimeMillis()),
            )
            "已发送到思源笔记「${notebookName.ifBlank { nbId }}」（$actionLabel）"
        }
    }

}
