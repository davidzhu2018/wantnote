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
 * 0.40.5：Workflowy 单向推送同步服务（想记 → Workflowy）。
 *
 * 参考文档：https://workflowy.com/api-reference/
 * - Base URL：https://workflowy.com/api/v1
 * - Auth：Authorization: Bearer <API Key>
 * - GET /api/v1/targets：获取系统目标（home/inbox）与快捷方式
 * - GET /api/v1/nodes?parent_id=None：获取顶层大纲节点
 * - POST /api/v1/nodes：创建节点（parent_id, name, note, position）
 * - POST /api/v1/nodes/:id：更新已有节点（name, note）
 */
data class WorkflowyTargetItem(
    val id: String,
    val name: String,
)

data class WorkflowyConfig(
    val apiKey: String = "",
    val defaultTargetId: String = DEFAULT_TARGET_HOME,
    val cachedTargets: List<WorkflowyTargetItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = apiKey.trim().isNotBlank()

    companion object {
        const val DEFAULT_TARGET_INBOX = "inbox"
        const val DEFAULT_TARGET_HOME = "None"
    }
}

object WorkflowyConfigStore {
    private const val PREF_NAME = "wantnote_workflowy_prefs"
    private const val KEY_API_KEY_ENC = "workflowy_apikey_enc"
    private const val KEY_META_JSON = "workflowy_meta_json"
    private const val KEY_ALIAS = "wantnote_workflowy_aes_v1"

    private val _state = MutableStateFlow(WorkflowyConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<WorkflowyConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): WorkflowyConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val key = decryptSecret(prefs.getString(KEY_API_KEY_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, key)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: WorkflowyConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY_ENC, encryptSecret(config.apiKey))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, WorkflowyConfig())
    }

    internal fun toMetaJson(config: WorkflowyConfig): String = JSONObject().apply {
        put("defaultTargetId", config.defaultTargetId)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedTargets", JSONArray().apply {
            config.cachedTargets.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiKey: String): WorkflowyConfig {
        if (raw.isBlank()) return WorkflowyConfig(apiKey = apiKey)
        return runCatching {
            val o = JSONObject(raw)
            val targets = ArrayList<WorkflowyTargetItem>()
            o.optJSONArray("cachedTargets")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        targets += WorkflowyTargetItem(id = id, name = name)
                    }
                }
            }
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
            WorkflowyConfig(
                apiKey = apiKey,
                defaultTargetId = o.optString("defaultTargetId", WorkflowyConfig.DEFAULT_TARGET_HOME)
                    .trim()
                    .ifBlank { WorkflowyConfig.DEFAULT_TARGET_INBOX },
                cachedTargets = targets.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { WorkflowyConfig(apiKey = apiKey) }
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
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val encB64 = Base64.encodeToString(enc, Base64.NO_WRAP)
            "gcm:$ivB64:$encB64"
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

object WorkflowySyncService {
    private const val BASE_URL = "https://workflowy.com/api/v1"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanBearerToken(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith("Bearer ", ignoreCase = true)) t.substring(7).trim() else t
    }

    internal fun normalizeSpaceKey(spaceKey: String?): String {
        val raw = spaceKey?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("__ALL__", ignoreCase = true) ||
            raw.equals("home", ignoreCase = true)
        ) WorkflowyConfig.DEFAULT_TARGET_HOME else raw
    }

    internal fun availableSpaceOptions(cfg: WorkflowyConfig): List<Pair<String, String>> {
        // 0.42.4：默认将根目录（Home / parent_id="None"）置顶，避免账号未配置 Inbox 目标时写入不可见
        val defaults = listOf(
            WorkflowyConfig.DEFAULT_TARGET_HOME to "根目录（Home）",
            WorkflowyConfig.DEFAULT_TARGET_INBOX to "收件箱（Inbox）",
        )
        val merged = LinkedHashMap<String, String>()
        defaults.forEach { (k, v) -> merged[k] = v }
        cfg.cachedTargets.forEach { t ->
            if (t.id.isNotBlank() && t.name.isNotBlank() && !merged.containsKey(t.id)) {
                merged[t.id] = t.name
            }
        }
        return merged.entries.map { it.key to it.value }
    }

    internal fun extractCreatedItemId(res: JSONObject): String {
        val err = res.optString("error").ifBlank { res.optString("message") }.trim()
        if (err.isNotBlank() && res.optString("item_id").isBlank() && res.optString("id").isBlank()) {
            throw IllegalStateException("Workflowy 返回错误：$err")
        }
        val dataObj = res.optJSONObject("data") ?: res
        return dataObj.optString("item_id").trim()
            .ifBlank { dataObj.optString("id").trim() }
            .ifBlank { res.optString("item_id").trim() }
            .ifBlank { res.optString("id").trim() }
    }

    private fun createNodeWithFallback(
        apiKey: String,
        targetId: String,
        nodeTitle: String,
        nodeNote: String,
    ): Pair<String, String> {
        val cleanTarget = targetId.trim().ifBlank { WorkflowyConfig.DEFAULT_TARGET_HOME }
        fun tryPost(parent: String): String {
            val res = postJson(
                "$BASE_URL/nodes",
                apiKey,
                JSONObject().apply {
                    put("parent_id", parent)
                    put("name", nodeTitle)
                    if (nodeNote.isNotBlank()) put("note", nodeNote)
                    put("position", "top")
                },
            )
            return extractCreatedItemId(res)
        }
        // 0.42.5：若用户明确指定了具体节点（UUID），绝不静默回退到根目录，避免界面提示成功却未出现在所选节点下；
        // 且若所选节点恰好被标记为已完成（在 Workflowy 默认隐藏），先尝试恢复显示或直接创建。
        if (cleanTarget != WorkflowyConfig.DEFAULT_TARGET_HOME &&
            !cleanTarget.equals(WorkflowyConfig.DEFAULT_TARGET_INBOX, ignoreCase = true)
        ) {
            val parentObj = runCatching { getJson("$BASE_URL/nodes/$cleanTarget", apiKey) }.getOrNull()
            val parentNode = parentObj?.optJSONObject("node") ?: parentObj
            val resolvedParent = parentNode?.optString("origin_id")?.takeIf { it.isNotBlank() && it != "null" }
                ?: cleanTarget
            if (parentNode?.optBoolean("completed", false) == true) {
                runCatching { postJson("$BASE_URL/nodes/$resolvedParent/uncomplete", apiKey, JSONObject()) }
            }
            val createdId = tryPost(resolvedParent)
            if (createdId.isBlank()) {
                throw IllegalStateException("Workflowy 未返回新节点 ID（目标节点：$resolvedParent），请刷新节点列表后重试")
            }
            return createdId to resolvedParent
        }

        val firstTry = runCatching { tryPost(cleanTarget) }
        val firstId = firstTry.getOrNull().orEmpty()
        if (firstId.isNotBlank()) {
            return firstId to cleanTarget
        }
        if (cleanTarget.equals(WorkflowyConfig.DEFAULT_TARGET_INBOX, ignoreCase = true)) {
            val fallbackId = tryPost(WorkflowyConfig.DEFAULT_TARGET_HOME)
            if (fallbackId.isNotBlank()) {
                return fallbackId to WorkflowyConfig.DEFAULT_TARGET_HOME
            }
        }
        firstTry.exceptionOrNull()?.let { throw it }
        throw IllegalStateException("Workflowy 未返回新节点 ID（请确认 API Key 权限或选择「根目录（Home）」重试）")
    }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun formatNodeTitle(title: String): String =
        title.replace(Regex("[\\r\\n]+"), " ").trim().ifBlank { "想记笔记" }

    internal fun formatNodeNote(bodyMarkdown: String, tags: List<String>): String {
        val body = bodyMarkdown.trim()
        val tagLine = tags.map { it.trim().trimStart('#') }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ") { "#$it" }
        return when {
            body.isBlank() && tagLine.isBlank() -> ""
            body.isBlank() -> tagLine
            tagLine.isBlank() -> body
            else -> "$body\n\n$tagLine"
        }
    }

    private fun getJson(url: String, apiKey: String): JSONObject {
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${cleanBearerToken(apiKey)}")
            .addHeader("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Workflowy 请求失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            return JSONObject(raw.ifBlank { "{}" })
        }
    }

    private fun postJson(url: String, apiKey: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${cleanBearerToken(apiKey)}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Workflowy 写入失败（HTTP ${resp.code}）：${raw.take(180)}")
            }
            return JSONObject(raw.ifBlank { "{}" })
        }
    }

    /**
     * 1. 验证 Workflowy API Key 并拉取目标列表（Targets + 顶层节点）。
     */
    suspend fun verifyAndFetchTargets(
        context: Context,
        apiKey: String,
    ): Result<List<WorkflowyTargetItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = cleanBearerToken(apiKey)
            require(cleanKey.isNotBlank()) { "请填写 Workflowy API Key" }

            val collected = LinkedHashMap<String, WorkflowyTargetItem>()
            val targetsJson = getJson("$BASE_URL/targets", cleanKey)
            val targetsArr = targetsJson.optJSONArray("targets")
            if (targetsArr != null) {
                for (i in 0 until targetsArr.length()) {
                    val o = targetsArr.optJSONObject(i) ?: continue
                    val key = o.optString("key").trim()
                    val rawName = if (o.isNull("name")) "" else o.optString("name").trim()
                    val name = rawName.ifBlank { key }
                    if (key.isNotBlank() &&
                        !key.equals("home", ignoreCase = true) &&
                        !key.equals(WorkflowyConfig.DEFAULT_TARGET_INBOX, ignoreCase = true)
                    ) {
                        collected[key] = WorkflowyTargetItem(id = key, name = name)
                    }
                }
            }

            runCatching {
                val nodesJson = getJson("$BASE_URL/nodes?parent_id=None", cleanKey)
                val nodesArr = nodesJson.optJSONArray("nodes")
                if (nodesArr != null) {
                    val rawNodes = ArrayList<Triple<Int, String, String>>()
                    for (i in 0 until nodesArr.length()) {
                        val o = nodesArr.optJSONObject(i) ?: continue
                        if (o.optBoolean("completed", false)) continue
                        val originId = if (o.isNull("origin_id")) "" else o.optString("origin_id").trim()
                        val id = originId.ifBlank { o.optString("id").trim() }
                        val rawName = if (o.isNull("name")) "" else o.optString("name").trim()
                        val name = rawName.replace(Regex("<[^>]+>"), "").trim().take(40)
                        val priority = o.optInt("priority", i * 100)
                        if (id.isNotBlank() && name.isNotBlank()) {
                            rawNodes += Triple(priority, id, name)
                        }
                    }
                    rawNodes.sortedBy { it.first }.take(40).forEach { (_, id, name) ->
                        collected[id] = WorkflowyTargetItem(id = id, name = name)
                    }
                }
            }

            val list = collected.values.toList()
            val cur = WorkflowyConfigStore.load(context)
            WorkflowyConfigStore.save(
                context,
                cur.copy(
                    apiKey = cleanKey,
                    cachedTargets = list,
                ),
            )
            list
        }
    }

    /**
     * 2. 执行单条想记 → Workflowy 同步规则（支持去重与增量更新）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WorkflowyConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Workflowy」完成 API Key 配置" }
            val targetId = normalizeSpaceKey(rule.remoteSpaceId.ifBlank { cfg.defaultTargetId })
            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val byLocal = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == targetId }
                .associateBy { it.localNoteId }.toMutableMap()

            val tagFilter = rule.tagFilter.trim().trimStart('#')
            val candidates = allLocalNotes.filter { note ->
                note.boxId == box.id &&
                    (tagFilter.isEmpty() || repository.getTagsForNote(note.id).any { it.path.equals(tagFilter, ignoreCase = true) })
            }

            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            candidates.forEachIndexed { idx, note ->
                onProgress(0.15f + 0.8f * ((idx + 1).toFloat() / candidates.size.coerceAtLeast(1)), "正在同步：${note.title}")
                val rawMd = repository.loadContent(note).ifBlank { note.body }
                val (localMd, _, _) = SyncImageResolver.prepareMarkdownForRemotePush(context, rawMd)
                val nodeTitle = formatNodeTitle(com.davidzhu.wantnote.data.SearchText.displayTitle(note))
                val nodeTags = repository.getTagsForNote(note.id).map { it.path }
                val nodeNote = formatNodeNote(localMd, nodeTags)
                val lHash = contentHash(nodeTitle, nodeNote)
                val existingMap = byLocal[note.id]

                if (existingMap != null) {
                    if (lHash == existingMap.contentHash) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val updatedOk = runCatching {
                        postJson(
                            "$BASE_URL/nodes/${existingMap.remoteId}",
                            cfg.apiKey,
                            JSONObject().apply {
                                put("name", nodeTitle)
                                put("note", nodeNote)
                            },
                        )
                    }.isSuccess
                    if (updatedOk) {
                        byLocal[note.id] = existingMap.copy(
                            lastSyncedLocalUpdatedMs = note.updatedAt,
                            lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                            contentHash = lHash,
                        )
                        pushedUpdated += 1
                        delay(120)
                        return@forEachIndexed
                    }
                }

                val (newId, _) = createNodeWithFallback(
                    apiKey = cfg.apiKey,
                    targetId = targetId,
                    nodeTitle = nodeTitle,
                    nodeNote = nodeNote,
                )
                if (newId.isNotBlank()) {
                    byLocal[note.id] = ExternalNoteMapping(
                        localNoteId = note.id,
                        remoteId = newId,
                        remoteSpaceId = targetId,
                        lastSyncedLocalUpdatedMs = note.updatedAt,
                        lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                        contentHash = lHash,
                    )
                    pushedNew += 1
                    delay(150)
                }
            }

            val mergedMappings = (cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) != targetId } + byLocal.values)
                .distinctBy { "${it.remoteSpaceId}::${it.localNoteId}::${it.remoteId}" }
            val report = ExternalSyncReport(
                pulledNew = 0,
                pulledUpdated = 0,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map {
                    if (it.id == rule.id) it.copy(lastRunAt = System.currentTimeMillis(), lastStatus = "推送 +$pushedNew/↻$pushedUpdated · 跳过 $skipped")
                    else it
                }
            } else cfg.rules
            WorkflowyConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1f, "同步完成")
            report
        }
    }

    /**
     * 3. 单条笔记发送到 Workflowy。
     */
    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        tags: List<String> = emptyList(),
        targetId: String = WorkflowyConfig.DEFAULT_TARGET_HOME,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = WorkflowyConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Workflowy」完成 API Key 配置" }
            val resolvedTarget = normalizeSpaceKey(targetId.ifBlank { cfg.defaultTargetId })
            val (preparedMd, _, _) = SyncImageResolver.prepareMarkdownForRemotePush(
                context,
                bodyMarkdown.ifBlank { note.body },
            )
            val nodeTitle = formatNodeTitle(com.davidzhu.wantnote.data.SearchText.displayTitle(note))
            val nodeNote = formatNodeNote(preparedMd, tags)
            val (createdId, _) = createNodeWithFallback(
                apiKey = cfg.apiKey,
                targetId = resolvedTarget,
                nodeTitle = nodeTitle,
                nodeNote = nodeNote,
            )
            createdId
        }
    }
}
