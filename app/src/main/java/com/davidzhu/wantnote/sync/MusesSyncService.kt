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
 * 0.40.2：缪斯记（Muses）单向推送同步服务（Keystore AES-256-GCM 加密存储）。
 *
 * 接口规范（见官方 Muses API 配置页）：
 * - POST https://muses.fuyuan.tech/muses/{apiKey}（或完整 API 地址）
 * - Content-Type: application/json
 * - Body: { "content": "# 标题\n\n正文", "space": "收集箱", "tags": ["#AI"] }
 *   - space 可选；留空不传，空间不存在时服务端报错
 *   - tags 可选；数组形式写入笔记标签
 */
data class MusesConfig(
    val apiUrlOrKey: String = "",
    val defaultSpace: String = "",
    val cachedSpaces: List<String> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedEndpoint(): String = normalizeEndpoint(apiUrlOrKey)

    fun isConfigured(): Boolean = resolvedEndpoint().isNotBlank()

    companion object {
        const val BASE_PREFIX = "https://muses.fuyuan.tech/muses/"

        fun normalizeEndpoint(raw: String): String {
            val s = raw.trim()
            if (s.isBlank()) return ""
            if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
                return s
            }
            val cleanKey = s.trimStart('/')
            return if (cleanKey.isBlank()) "" else "$BASE_PREFIX$cleanKey"
        }
    }
}

object MusesConfigStore {
    private const val PREFS_NAME = "wantnote_muses_config"
    private const val KEY_ENDPOINT_ENC = "muses_endpoint_enc"
    private const val KEY_META_JSON = "muses_meta_json"
    private const val KEY_ALIAS = "wantnote_muses_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(MusesConfig())

    fun observe(context: Context): StateFlow<MusesConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): MusesConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val endpoint = decryptSecret(prefs.getString(KEY_ENDPOINT_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, endpoint)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: MusesConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_ENDPOINT_ENC, encryptSecret(config.apiUrlOrKey))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, MusesConfig())
    }

    internal fun toMetaJson(config: MusesConfig): String = JSONObject().apply {
        put("defaultSpace", config.defaultSpace)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedSpaces", JSONArray(config.cachedSpaces))
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, endpoint: String): MusesConfig {
        if (raw.isBlank()) return MusesConfig(apiUrlOrKey = endpoint)
        return runCatching {
            val o = JSONObject(raw)
            val spaces = ArrayList<String>()
            o.optJSONArray("cachedSpaces")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotBlank()) spaces += s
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
            MusesConfig(
                apiUrlOrKey = endpoint,
                defaultSpace = o.optString("defaultSpace", "").trim(),
                cachedSpaces = spaces.distinct(),
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { MusesConfig(apiUrlOrKey = endpoint) }
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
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

object MusesSyncService {
    const val DEFAULT_SPACE_SENTINEL = "__DEFAULT__"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    internal fun isNoSpaceSentinel(space: String?): Boolean {
        val raw = space?.trim().orEmpty()
        return raw.equals(DEFAULT_SPACE_SENTINEL, ignoreCase = true) ||
            raw.equals("__ALL__", ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw == "不指定空间（默认）" ||
            raw == "不指定空间"
    }

    internal fun normalizeSpaceKey(space: String?): String {
        val raw = space?.trim().orEmpty()
        return if (raw.isEmpty() || isNoSpaceSentinel(raw)) "" else raw
    }

    internal fun resolveTargetSpace(requestedSpace: String?, defaultSpace: String): String {
        if (isNoSpaceSentinel(requestedSpace)) return ""
        val cleanReq = normalizeSpaceKey(requestedSpace)
        return if (cleanReq.isNotBlank()) cleanReq else normalizeSpaceKey(defaultSpace)
    }

    internal fun contentHash(title: String, body: String, space: String): String {
        val raw = "${space.trim()}\n${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun buildPayload(
        title: String,
        bodyMarkdown: String,
        space: String,
        tags: List<String>,
    ): JSONObject {
        val cleanTitle = title.trim()
        val cleanBody = bodyMarkdown.trim()
        val content = when {
            cleanTitle.isBlank() -> cleanBody.ifBlank { "想记笔记" }
            cleanBody.isBlank() -> "# $cleanTitle"
            cleanBody.startsWith("# $cleanTitle") || cleanBody.startsWith("#$cleanTitle") -> cleanBody
            else -> "# $cleanTitle\n\n$cleanBody"
        }
        val cleanTags = tags.mapNotNull { t ->
            val raw = t.trim().trimStart('#').trim()
            if (raw.isBlank()) null else "#$raw"
        }.distinct()

        return JSONObject().apply {
            put("content", content)
            val cleanSpace = normalizeSpaceKey(space)
            if (cleanSpace.isNotBlank()) {
                put("space", cleanSpace)
            }
            if (cleanTags.isNotEmpty()) {
                put("tags", JSONArray(cleanTags))
            }
        }
    }

    internal fun availableSpaceOptions(cfg: MusesConfig): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>()
        list += DEFAULT_SPACE_SENTINEL to "不指定空间（默认）"
        val extras = LinkedHashSet<String>().apply {
            if (cfg.defaultSpace.isNotBlank()) add(cfg.defaultSpace.trim())
            cfg.cachedSpaces.forEach { if (it.isNotBlank()) add(it.trim()) }
        }
        extras.forEach { s -> list += s to s }
        return list
    }

    private fun postToMuses(endpoint: String, payload: JSONObject) {
        val req = Request.Builder()
            .url(endpoint)
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val parsed = runCatching { JSONObject(raw) }.getOrNull()
            if (!resp.isSuccessful) {
                val msg = parsed?.optString("message")?.ifBlank { parsed.optString("error") }
                    ?: raw.take(180).ifBlank { "HTTP ${resp.code}" }
                throw IllegalStateException("缪斯记推送失败(HTTP ${resp.code}): $msg")
            }
            if (parsed != null) {
                if (parsed.has("success") && !parsed.optBoolean("success", true)) {
                    val msg = parsed.optString("message", parsed.optString("error", "服务端返回失败"))
                    throw IllegalStateException("缪斯记返回失败: $msg")
                }
                if (parsed.has("code")) {
                    val code = parsed.optInt("code", 0)
                    if (code != 0 && code != 200) {
                        val msg = parsed.optString("message", parsed.optString("msg", "code=$code"))
                        throw IllegalStateException("缪斯记返回错误(code=$code): $msg")
                    }
                }
            }
        }
    }

    /**
     * 1. 发送单篇笔记到缪斯记（Muses）。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        spaceName: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = MusesConfigStore.load(context)
            val endpoint = cfg.resolvedEndpoint()
            require(endpoint.isNotBlank()) { "请先在「设置 → 生态互联 → 缪斯记（Muses）」填写 API 地址或 Key" }

            val targetSpace = resolveTargetSpace(spaceName, cfg.defaultSpace)
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val payload = buildPayload(title = title, bodyMarkdown = md, space = targetSpace, tags = tags)
            postToMuses(endpoint, payload)

            val hash = contentHash(title, md, targetSpace)
            val spaceKey = targetSpace.ifBlank { DEFAULT_SPACE_SENTINEL }
            val otherMappings = cfg.mappings.filterNot {
                it.localNoteId == note.id && it.remoteSpaceId == spaceKey
            }
            val now = System.currentTimeMillis()
            val newMap = ExternalNoteMapping(
                localNoteId = note.id,
                remoteId = "${note.id}:$spaceKey",
                remoteSpaceId = spaceKey,
                lastSyncedRemoteUpdatedMs = now,
                lastSyncedLocalUpdatedMs = note.updatedAt,
                contentHash = hash,
            )
            MusesConfigStore.save(context, cfg.copy(mappings = otherMappings + newMap, lastSyncAt = now))
            if (targetSpace.isNotBlank()) "已发送到缪斯记「$targetSpace」" else "已发送到缪斯记（Muses）"
        }
    }

    /**
     * 2. 执行单向推送规则（想记卡片盒 → 缪斯记空间，含去重）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = MusesConfigStore.load(context)
            val endpoint = cfg.resolvedEndpoint()
            require(endpoint.isNotBlank()) { "请先在「设置 → 生态互联 → 缪斯记（Muses）」填写 API 地址或 Key" }

            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val targetSpace = resolveTargetSpace(rule.remoteSpaceId, cfg.defaultSpace)
            val spaceKey = targetSpace.ifBlank { DEFAULT_SPACE_SENTINEL }
            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()

            val notes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                .filter { it.boxId == box.id }
            val tagFilter = rule.tagFilter.trim()
            val filtered = if (tagFilter.isBlank()) {
                notes
            } else {
                notes.filter { n ->
                    repository.getTagsForNote(n.id).any { it.path.equals(tagFilter, ignoreCase = true) }
                }
            }

            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            filtered.forEachIndexed { idx, note ->
                val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note).ifBlank { note.body }.trim())
                val hash = contentHash(title, md, targetSpace)
                val existing = spaceMappings[note.id]
                if (existing != null && existing.contentHash == hash) {
                    skipped += 1
                    return@forEachIndexed
                }

                val tagNames = repository.getTagsForNote(note.id).map { it.path }
                val payload = buildPayload(title = title, bodyMarkdown = md, space = targetSpace, tags = tagNames)
                postToMuses(endpoint, payload)

                val updatedMap = ExternalNoteMapping(
                    localNoteId = note.id,
                    remoteId = "${note.id}:$spaceKey",
                    remoteSpaceId = spaceKey,
                    lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                    lastSyncedLocalUpdatedMs = note.updatedAt,
                    contentHash = hash,
                )
                spaceMappings[note.id] = updatedMap
                if (existing == null) pushedNew += 1 else pushedUpdated += 1
                delay(120L)
                onProgress((idx + 1).toFloat() / filtered.size.coerceAtLeast(1), "正在推送至缪斯记 (${idx + 1}/${filtered.size})")
            }

            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            val now = System.currentTimeMillis()
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) r.copy(
                        lastRunAt = now,
                        lastStatus = "推送 +$pushedNew/↻$pushedUpdated · 跳过 $skipped",
                    ) else r
                }
            } else cfg.rules

            MusesConfigStore.save(
                context,
                cfg.copy(
                    mappings = otherMappings + spaceMappings.values,
                    rules = updatedRules,
                    lastSyncAt = now,
                ),
            )
            ExternalSyncReport(
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
        }
    }
}
