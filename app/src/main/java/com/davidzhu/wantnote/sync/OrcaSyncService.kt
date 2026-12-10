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
 * 0.40.2：虎鲸笔记（Orca Note）MCP Streamable HTTP 双向同步服务。
 *
 * 参考实现：https://github.com/sethyuan/orca-note-cli
 * - 默认端点：http://127.0.0.1:18672/mcp（局域网跨设备填写桌面端局域网 IP）
 * - 认证头：Authorization: Bearer <token>
 * - 核心工具：get_tags_and_pages / query_blocks / get_page / get_blocks_text /
 *             create_page / insert_markdown / insert_tags / delete_blocks
 */
data class OrcaTagItem(
    val id: Long,
    val name: String,
)

data class OrcaPageSummary(
    val id: Long,
    val name: String,
)

data class OrcaConfig(
    val host: String = "127.0.0.1",
    val port: String = "18672",
    val repoId: String = "",
    val apiToken: String = "",
    val cachedTags: List<OrcaTagItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean =
        host.trim().isNotBlank() && repoId.trim().isNotBlank() && apiToken.trim().isNotBlank()
}

object OrcaConfigStore {
    private const val PREF_NAME = "wantnote_orca_prefs"
    private const val KEY_TOKEN_ENC = "orca_token_enc"
    private const val KEY_META_JSON = "orca_meta_json"
    private const val KEY_ALIAS = "wantnote_orca_token_aes"

    private val _state = MutableStateFlow(OrcaConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<OrcaConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): OrcaConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val token = decryptSecret(prefs.getString(KEY_TOKEN_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, token)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: OrcaConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_TOKEN_ENC, encryptSecret(config.apiToken))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, OrcaConfig())
    }

    internal fun toMetaJson(config: OrcaConfig): String = JSONObject().apply {
        put("host", config.host)
        put("port", config.port)
        put("repoId", config.repoId)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedTags", JSONArray().apply {
            config.cachedTags.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id)
                    put("name", t.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, token: String): OrcaConfig {
        if (raw.isBlank()) return OrcaConfig(apiToken = token)
        return runCatching {
            val o = JSONObject(raw)
            val tags = ArrayList<OrcaTagItem>()
            o.optJSONArray("cachedTags")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name").trim()
                    if (name.isNotBlank()) {
                        tags += OrcaTagItem(id = item.optLong("id", 0L), name = name)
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
            OrcaConfig(
                host = o.optString("host", "127.0.0.1").ifBlank { "127.0.0.1" },
                port = o.optString("port", "18672").ifBlank { "18672" },
                repoId = o.optString("repoId", ""),
                apiToken = token,
                cachedTags = tags,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { OrcaConfig(apiToken = token) }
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

object OrcaSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun cleanBearerToken(raw: String): String {
        val t = raw.trim()
        return if (t.startsWith("Bearer ", ignoreCase = true)) t.substring(7).trim() else t
    }

    internal fun buildMcpUrl(host: String, port: String): String {
        val raw = host.trim().trimEnd('/')
        val p = port.trim().ifBlank { "18672" }
        if (raw.isBlank()) return "http://127.0.0.1:$p/mcp"
        val withScheme = if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            raw
        } else {
            "http://$raw"
        }
        val schemeEnd = withScheme.indexOf("://") + 3
        val pathStart = withScheme.indexOf('/', schemeEnd)
        val authority = if (pathStart >= 0) withScheme.substring(schemeEnd, pathStart) else withScheme.substring(schemeEnd)
        val path = if (pathStart >= 0) withScheme.substring(pathStart).trimEnd('/') else ""
        val scheme = withScheme.substring(0, schemeEnd)
        val finalAuthority = if (authority.contains(':')) authority else "$authority:$p"
        val finalPath = when {
            path.isEmpty() -> "/mcp"
            path.endsWith("/mcp", ignoreCase = true) -> path
            else -> "$path/mcp"
        }
        return "$scheme$finalAuthority$finalPath"
    }

    internal fun normalizeSpaceKey(spaceKey: String?): String {
        val raw = spaceKey?.trim()?.trimStart('#')?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true)
        ) ALL_NOTES_SENTINEL else raw
    }

    internal fun parseMcpSseOrJson(rawBody: String): JSONObject {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) return JSONObject()
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrDefault(JSONObject())
        }
        var lastJson = JSONObject()
        trimmed.lines().forEach { line ->
            val l = line.trim()
            if (l.startsWith("data:")) {
                val payload = l.removePrefix("data:").trim()
                if (payload.startsWith("{")) {
                    runCatching { JSONObject(payload) }.getOrNull()?.let { lastJson = it }
                }
            }
        }
        return lastJson
    }

    internal fun extractToolPayload(rpcResponse: JSONObject): JSONObject {
        rpcResponse.optJSONObject("error")?.let { err ->
            val msg = err.optString("message", "虎鲸笔记 MCP 调用失败").ifBlank { "虎鲸笔记 MCP 调用失败" }
            throw IllegalStateException(msg)
        }
        val result = rpcResponse.optJSONObject("result") ?: return rpcResponse
        if (result.optBoolean("isError", false)) {
            val msg = extractTextFromContent(result).ifBlank { "虎鲸笔记工具执行出错" }
            throw IllegalStateException(msg)
        }
        result.optJSONObject("structuredContent")?.let { sc ->
            if (sc.has("success") && !sc.optBoolean("success", true)) {
                throw IllegalStateException(sc.optString("error", "虎鲸笔记返回失败"))
            }
            return sc
        }
        val text = extractTextFromContent(result)
        if (text.startsWith("{")) {
            val parsed = runCatching { JSONObject(text) }.getOrNull()
            if (parsed != null) {
                if (parsed.has("success") && !parsed.optBoolean("success", true)) {
                    throw IllegalStateException(parsed.optString("error", "虎鲸笔记返回失败"))
                }
                return parsed
            }
        }
        return result
    }

    private fun extractTextFromContent(result: JSONObject): String {
        val arr = result.optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val t = item.optString("text")
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(t)
            }
        }
        return sb.toString().trim()
    }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun buildInsertMarkdownText(title: String, bodyMarkdown: String): String {
        val t = title.trim().ifBlank { "想记笔记" }
        val b = bodyMarkdown.trim()
        return when {
            b.isBlank() -> t
            b.startsWith("# $t") || b.startsWith("$t\n") -> b
            else -> "$t\n$b"
        }
    }

    internal fun parseBlocksTextToContent(blocks: JSONArray?): Pair<String, String> {
        if (blocks == null || blocks.length() == 0) return "" to ""
        val lines = ArrayList<String>()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            val text = b.optString("text").trimEnd()
            if (text.isNotBlank()) lines += text
        }
        if (lines.isEmpty()) return "" to ""
        val title = lines.first().removePrefix("#").trim().ifBlank { "虎鲸笔记" }
        val body = if (lines.size > 1) lines.drop(1).joinToString("\n") else ""
        return title to body
    }

    private fun postRpc(
        mcpUrl: String,
        token: String,
        sessionId: String?,
        payload: JSONObject,
    ): Pair<String?, JSONObject> {
        val reqBuilder = Request.Builder()
            .url(mcpUrl)
            .addHeader("Authorization", "Bearer ${cleanBearerToken(token)}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json, text/event-stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.addHeader("Mcp-Session-Id", sessionId)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val sid = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() } ?: sessionId
            if (!resp.isSuccessful) {
                val hint = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                    ?: raw.take(180)
                throw IllegalStateException("虎鲸笔记 MCP 错误(HTTP ${resp.code}): $hint")
            }
            return sid to parseMcpSseOrJson(raw)
        }
    }

    private suspend fun <T> withMcpSession(
        mcpUrl: String,
        token: String,
        block: suspend (callTool: (String, JSONObject) -> JSONObject) -> T,
    ): T = withContext(Dispatchers.IO) {
        val initPayload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "initialize")
            put("params", JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().apply {
                    put("name", "wantnote")
                    put("version", "0.40.2")
                })
            })
        }
        val (sid, initResp) = postRpc(mcpUrl, token, null, initPayload)
        initResp.optJSONObject("error")?.let { err ->
            throw IllegalStateException(err.optString("message", "虎鲸笔记 MCP 初始化失败"))
        }
        runCatching {
            val notif = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }
            postRpc(mcpUrl, token, sid, notif)
        }
        var seq = 2
        val caller: (String, JSONObject) -> JSONObject = { toolName, args ->
            val callPayload = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", seq++)
                put("method", "tools/call")
                put("params", JSONObject().apply {
                    put("name", toolName)
                    put("arguments", args)
                })
            }
            val (_, resp) = postRpc(mcpUrl, token, sid, callPayload)
            extractToolPayload(resp)
        }
        block(caller)
    }

    /**
     * 1. 验证连接并拉取虎鲸笔记标签列表。
     */
    suspend fun verifyAndFetchTags(
        context: Context,
        host: String,
        port: String,
        repoId: String,
        apiToken: String,
    ): Result<List<OrcaTagItem>> = withContext(Dispatchers.IO) {
        runCatching {
            require(host.trim().isNotBlank()) { "请填写虎鲸笔记服务地址（本地 127.0.0.1 或桌面端局域网 IP）" }
            require(repoId.trim().isNotBlank()) { "请填写虎鲸笔记仓库 ID（repoId）" }
            require(apiToken.trim().isNotBlank()) { "请填写虎鲸笔记 MCP Token" }
            val mcpUrl = buildMcpUrl(host, port)
            val tags = ArrayList<OrcaTagItem>()
            withMcpSession(mcpUrl, apiToken) { call ->
                var page = 1
                var totalPages = 1
                while (page <= totalPages && page <= 10) {
                    val data = call("get_tags_and_pages", JSONObject().apply {
                        put("repoId", repoId.trim())
                        put("pageNum", page)
                        put("pageSize", 200)
                    })
                    val tagsObj = data.optJSONObject("tags")
                    val items = tagsObj?.optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) {
                            val t = items.optJSONObject(i) ?: continue
                            val name = t.optString("name").trim()
                            if (name.isNotBlank()) {
                                tags += OrcaTagItem(id = t.optLong("id", 0L), name = name)
                            }
                        }
                    }
                    totalPages = tagsObj?.optInt("totalPages", 1)?.coerceAtLeast(1) ?: 1
                    page += 1
                }
            }
            val deduped = tags.distinctBy { it.name.lowercase() }
            val prev = OrcaConfigStore.load(context)
            OrcaConfigStore.save(
                context,
                prev.copy(
                    host = host.trim(),
                    port = port.trim(),
                    repoId = repoId.trim(),
                    apiToken = cleanBearerToken(apiToken),
                    cachedTags = deduped,
                ),
            )
            deduped
        }
    }

    private fun fetchPagesForSpace(
        call: (String, JSONObject) -> JSONObject,
        repoId: String,
        spaceKey: String,
    ): List<OrcaPageSummary> {
        val normalized = normalizeSpaceKey(spaceKey)
        if (normalized == ALL_NOTES_SENTINEL) {
            val pages = ArrayList<OrcaPageSummary>()
            var page = 1
            var totalPages = 1
            while (page <= totalPages && page <= 20) {
                val data = call("get_tags_and_pages", JSONObject().apply {
                    put("repoId", repoId)
                    put("pageNum", page)
                    put("pageSize", 200)
                })
                val pagesObj = data.optJSONObject("pages")
                val items = pagesObj?.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val p = items.optJSONObject(i) ?: continue
                        val id = p.optLong("id", 0L)
                        val name = p.optString("name").trim()
                        if (id > 0L && name.isNotBlank()) {
                            pages += OrcaPageSummary(id = id, name = name)
                        }
                    }
                }
                totalPages = pagesObj?.optInt("totalPages", 1)?.coerceAtLeast(1) ?: 1
                page += 1
            }
            return pages.distinctBy { it.id }
        }

        val blockIds = ArrayList<Long>()
        var page = 1
        while (page <= 10) {
            val qData = call("query_blocks", JSONObject().apply {
                put("repoId", repoId)
                put("description", JSONObject().apply {
                    put("q", JSONObject().apply {
                        put("kind", 100)
                        put("conditions", JSONArray().put(JSONObject().apply {
                            put("kind", 4)
                            put("name", normalized)
                        }))
                    })
                    put("page", page)
                    put("pageSize", 50)
                })
            })
            val resultIds = qData.optJSONArray("resultIds") ?: break
            if (resultIds.length() == 0) break
            for (i in 0 until resultIds.length()) {
                val bid = resultIds.optLong(i, 0L)
                if (bid > 0L) blockIds += bid
            }
            if (resultIds.length() < 50) break
            page += 1
        }
        if (blockIds.isEmpty()) return emptyList()

        val pages = LinkedHashMap<Long, OrcaPageSummary>()
        blockIds.distinct().chunked(50).forEach { batch ->
            val pData = call("get_page", JSONObject().apply {
                put("repoId", repoId)
                put("blockIds", JSONArray(batch))
            })
            val results = pData.optJSONArray("results") ?: return@forEach
            for (i in 0 until results.length()) {
                val r = results.optJSONObject(i) ?: continue
                val pageId = r.optLong("pageId", 0L)
                val pageName = r.optString("pageName").trim()
                if (pageId > 0L && pageName.isNotBlank()) {
                    pages[pageId] = OrcaPageSummary(id = pageId, name = pageName)
                }
            }
        }
        return pages.values.toList()
    }

    /**
     * 2. 手动按标签（或全部页面）拉取虎鲸笔记到指定卡片盒。
     */
    suspend fun manualPullFromTag(
        context: Context,
        repository: NoteRepository,
        tagPath: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val rule = ExternalSyncRule(
            id = "manual_orca_pull",
            name = "手动拉取",
            localBoxName = targetBoxName,
            remoteSpaceId = normalizeSpaceKey(tagPath),
            remoteSpaceName = if (normalizeSpaceKey(tagPath) == ALL_NOTES_SENTINEL) "全部页面" else tagPath,
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, rule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 3. 执行单条虎鲸笔记同步规则（支持双向 / 单向拉取 / 单向推送，含去重）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = OrcaConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 虎鲸笔记」中完成连接配置" }
            val mcpUrl = buildMcpUrl(cfg.host, cfg.port)
            val repoId = cfg.repoId.trim()
            val spaceKey = normalizeSpaceKey(rule.remoteSpaceId)

            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()
            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            withMcpSession(mcpUrl, cfg.apiToken) { call ->
                // ---------- A. 拉取方向 ----------
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.1f, "正在拉取虎鲸笔记页面列表…")
                    val remotePages = fetchPagesForSpace(call, repoId, spaceKey)
                    val batches = remotePages.chunked(20)
                    val fetchedItems = ArrayList<Pair<OrcaPageSummary, Pair<String, String>>>()

                    batches.forEachIndexed { bIdx, batch ->
                        val textData = call("get_blocks_text", JSONObject().apply {
                            put("repoId", repoId)
                            put("blockIds", JSONArray(batch.map { it.id }))
                        })
                        val resArr = textData.optJSONArray("results")
                        val byId = HashMap<Long, JSONArray>()
                        if (resArr != null) {
                            for (i in 0 until resArr.length()) {
                                val r = resArr.optJSONObject(i) ?: continue
                                val bid = r.optLong("blockId", 0L)
                                val blocks = r.optJSONArray("blocks")
                                if (bid > 0L && blocks != null) byId[bid] = blocks
                            }
                        }
                        batch.forEach { p ->
                            val parsed = parseBlocksTextToContent(byId[p.id])
                            val title = parsed.first.ifBlank { p.name }
                            val body = parsed.second
                            fetchedItems += p to (title to body)
                        }
                        onProgress(0.15f + 0.3f * ((bIdx + 1).toFloat() / batches.size.coerceAtLeast(1)), "正在读取虎鲸笔记内容…")
                    }

                    fetchedItems.forEachIndexed { idx, (page, contentPair) ->
                        val remoteId = page.id.toString()
                        val title = contentPair.first
                        val body = contentPair.second.ifBlank { title }
                        val rHash = contentHash(title, body)
                        val existingMap = byRemote[remoteId]

                        if (existingMap != null) {
                            val localNote = localById[existingMap.localNoteId]
                            if (localNote != null) {
                                val localMd = repository.loadContent(localNote)
                                val lHash = contentHash(localNote.title, localMd)
                                val remoteChanged = rHash != existingMap.contentHash
                                val localChanged = lHash != existingMap.contentHash && localNote.updatedAt > existingMap.lastSyncedLocalUpdatedMs
                                if (remoteChanged && !localChanged) {
                                    val updated = repository.saveMarkdown(localNote.id, title, body)
                                    val updatedMap = existingMap.copy(
                                        lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                        lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                        contentHash = rHash,
                                    )
                                    byRemote[remoteId] = updatedMap
                                    byLocal[localNote.id] = updatedMap
                                    if (updated != null) localById[localNote.id] = updated
                                    pulledUpdated += 1
                                } else {
                                    skipped += 1
                                }
                                return@forEachIndexed
                            }
                        }

                        val dupLocal = localIndex.findDuplicate(
                            title = title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = byLocal.keys,
                        )
                        if (dupLocal != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dupLocal.id,
                                remoteId = remoteId,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                lastSyncedLocalUpdatedMs = dupLocal.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[remoteId] = newMap
                            byLocal[dupLocal.id] = newMap
                            skipped += 1
                            return@forEachIndexed
                        }

                        val created = repository.createBlank()
                        repository.assignNoteToBox(created.id, box.id)
                        val saved = repository.saveMarkdown(created.id, title, body) ?: created
                        if (spaceKey != ALL_NOTES_SENTINEL) {
                            runCatching { repository.addTagToNote(saved.id, spaceKey) }
                        }
                        if (rule.tagFilter.isNotBlank()) {
                            runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                        }
                        val newMap = ExternalNoteMapping(
                            localNoteId = saved.id,
                            remoteId = remoteId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[remoteId] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        pulledNew += 1
                        onProgress(0.45f + 0.15f * ((idx + 1).toFloat() / fetchedItems.size.coerceAtLeast(1)), "已拉取 ${idx + 1}/${fetchedItems.size}")
                    }
                }

                // ---------- B. 推送方向 ----------
                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    val refreshedNotes = repository.getAllNotes()
                        .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                        .filter { it.boxId == box.id }
                    val tagFilter = rule.tagFilter.trim()
                    val toPush = if (tagFilter.isBlank()) {
                        refreshedNotes
                    } else {
                        refreshedNotes.filter { n ->
                            repository.getTagsForNote(n.id).any { it.path.equals(tagFilter, ignoreCase = true) }
                        }
                    }

                    toPush.forEachIndexed { idx, note ->
                        val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                        val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note).ifBlank { note.body }.trim())
                        val lHash = contentHash(title, md)
                        val existingMap = byLocal[note.id]
                        if (existingMap != null && existingMap.contentHash == lHash) {
                            skipped += 1
                            return@forEachIndexed
                        }

                        val tagNames = LinkedHashSet<String>().apply {
                            if (spaceKey != ALL_NOTES_SENTINEL) add(spaceKey)
                            repository.getTagsForNote(note.id).forEach { t ->
                                val clean = t.path.trim().trimStart('#').trim()
                                if (clean.isNotBlank() && !clean.startsWith("_")) add(clean)
                            }
                        }.toList()

                        val finalBlockId = pushSingleToOrca(
                            call = call,
                            repoId = repoId,
                            existingBlockId = existingMap?.remoteId?.toLongOrNull(),
                            title = title,
                            md = md,
                            tagNames = tagNames,
                        )
                        val updatedMap = ExternalNoteMapping(
                            localNoteId = note.id,
                            remoteId = finalBlockId.toString(),
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = note.updatedAt,
                            contentHash = lHash,
                        )
                        byLocal[note.id] = updatedMap
                        byRemote[finalBlockId.toString()] = updatedMap
                        if (existingMap == null) pushedNew += 1 else pushedUpdated += 1
                        delay(80L)
                        onProgress(0.65f + 0.35f * ((idx + 1).toFloat() / toPush.size.coerceAtLeast(1)), "正在推送 ${idx + 1}/${toPush.size}")
                    }
                }
            }

            val otherMappings = cfg.mappings.filterNot { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
            val mergedMappings = otherMappings + byLocal.values.distinctBy { "${it.localNoteId}:${it.remoteId}" }
            val now = System.currentTimeMillis()
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) r.copy(
                        lastRunAt = now,
                        lastStatus = "拉取 +$pulledNew/↻$pulledUpdated · 推送 +$pushedNew/↻$pushedUpdated · 跳过 $skipped",
                    ) else r
                }
            } else cfg.rules
            OrcaConfigStore.save(
                context,
                cfg.copy(
                    mappings = mergedMappings,
                    rules = updatedRules,
                    lastSyncAt = now,
                ),
            )
            ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
        }
    }

    private fun pushSingleToOrca(
        call: (String, JSONObject) -> JSONObject,
        repoId: String,
        existingBlockId: Long?,
        title: String,
        md: String,
        tagNames: List<String>,
    ): Long {
        val textToInsert = buildInsertMarkdownText(title, md)
        if (existingBlockId != null && existingBlockId > 0L) {
            val existingRes = runCatching {
                call("get_blocks_text", JSONObject().apply {
                    put("repoId", repoId)
                    put("blockIds", JSONArray().put(existingBlockId))
                })
            }.getOrNull()
            val blocksArr = existingRes?.optJSONArray("results")?.optJSONObject(0)?.optJSONArray("blocks")
            if (blocksArr != null && blocksArr.length() > 0) {
                val childIds = ArrayList<Long>()
                for (i in 0 until blocksArr.length()) {
                    val bid = blocksArr.optJSONObject(i)?.optLong("id", 0L) ?: 0L
                    if (bid > 0L && bid != existingBlockId) childIds += bid
                }
                if (childIds.isNotEmpty()) {
                    runCatching {
                        call("delete_blocks", JSONObject().apply {
                            put("repoId", repoId)
                            put("blockIds", JSONArray(childIds))
                        })
                    }
                }
                call("insert_markdown", JSONObject().apply {
                    put("repoId", repoId)
                    put("refBlockId", existingBlockId)
                    put("position", "lastChild")
                    put("text", md.ifBlank { title })
                })
                if (tagNames.isNotEmpty()) {
                    runCatching {
                        call("insert_tags", JSONObject().apply {
                            put("repoId", repoId)
                            put("blockIds", JSONArray().put(existingBlockId))
                            put("tags", JSONArray(tagNames))
                        })
                    }
                }
                return existingBlockId
            }
        }

        var createdId = 0L
        val safeTitle = title.trim().removePrefix("_").ifBlank { "想记笔记" }
        val firstTry = runCatching {
            call("create_page", JSONObject().apply {
                put("repoId", repoId)
                put("name", safeTitle)
            })
        }
        if (firstTry.isSuccess) {
            createdId = firstTry.getOrThrow().optLong("blockId", 0L)
        } else {
            val suffix = (System.currentTimeMillis() % 100000L).toString()
            val retry = call("create_page", JSONObject().apply {
                put("repoId", repoId)
                put("name", "$safeTitle ($suffix)")
            })
            createdId = retry.optLong("blockId", 0L)
        }
        require(createdId > 0L) { "虎鲸笔记创建页面失败，未返回有效 blockId" }

        val bodyToInsert = md.ifBlank { textToInsert }
        call("insert_markdown", JSONObject().apply {
            put("repoId", repoId)
            put("refBlockId", createdId)
            put("position", "lastChild")
            put("text", bodyToInsert)
        })
        if (tagNames.isNotEmpty()) {
            runCatching {
                call("insert_tags", JSONObject().apply {
                    put("repoId", repoId)
                    put("blockIds", JSONArray().put(createdId))
                    put("tags", JSONArray(tagNames))
                })
            }
        }
        return createdId
    }

    /**
     * 4. 卡片长按「发送到虎鲸笔记」单篇推送。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<String>,
        tagPath: String,
        tagDisplayName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = OrcaConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 虎鲸笔记」中完成连接配置" }
            val mcpUrl = buildMcpUrl(cfg.host, cfg.port)
            val spaceKey = normalizeSpaceKey(tagPath)

            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)

            val spaceMappings = cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()
            val existing = spaceMappings[note.id]
            val finalTagNames = LinkedHashSet<String>().apply {
                if (spaceKey != ALL_NOTES_SENTINEL) add(spaceKey)
                tags.forEach { t ->
                    val clean = t.trim().trimStart('#').trim()
                    if (clean.isNotBlank() && !clean.startsWith("_")) add(clean)
                }
            }.toList()

            val finalId = withMcpSession(mcpUrl, cfg.apiToken) { call ->
                pushSingleToOrca(
                    call = call,
                    repoId = cfg.repoId.trim(),
                    existingBlockId = existing?.remoteId?.toLongOrNull(),
                    title = title,
                    md = md,
                    tagNames = finalTagNames,
                )
            }

            val otherMappings = cfg.mappings.filterNot {
                normalizeSpaceKey(it.remoteSpaceId) == spaceKey && it.localNoteId == note.id
            }
            val newMap = ExternalNoteMapping(
                localNoteId = note.id,
                remoteId = finalId.toString(),
                remoteSpaceId = spaceKey,
                lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                lastSyncedLocalUpdatedMs = note.updatedAt,
                contentHash = lHash,
            )
            OrcaConfigStore.save(context, cfg.copy(mappings = otherMappings + newMap))
            val action = if (existing == null) "已发送到" else "已更新到"
            "${action}虎鲸笔记「${tagDisplayName.ifBlank { "默认仓库" }}」"
        }
    }
}
