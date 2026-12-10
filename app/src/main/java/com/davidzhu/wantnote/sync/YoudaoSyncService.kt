package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.40.5：有道云笔记双向同步服务（基于有道官方 MCP over SSE 端点）。
 *
 * 参考文档：https://share.note.youdao.com/help-center/cli-install-guide.html
 * - 官方 MCP over SSE 端点：https://open.mail.163.com/api/ynote/mcp/sse
 * - 认证头：x-api-key: <API Key>（可在网易智能开发者平台 https://mopen.163.com/ 获取）
 * - 核心工具：listNotes / searchNotes / getNoteTextContent / createAnyNote / createNote /
 *             updateMarkdownNote / renameNote / createDir
 */
data class YoudaoDirItem(
    val id: String,
    val name: String,
)

data class YoudaoNoteSummary(
    val id: String,
    val title: String,
    val rawName: String,
    val isMarkdown: Boolean,
    val updatedAtMs: Long = 0L,
)

data class YoudaoConfig(
    val mcpUrl: String = DEFAULT_SSE_URL,
    val apiKey: String = "",
    val cachedDirs: List<YoudaoDirItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun resolvedUrl(): String = mcpUrl.trim().ifBlank { DEFAULT_SSE_URL }

    fun isConfigured(): Boolean = resolvedUrl().isNotBlank() && apiKey.trim().isNotBlank()

    companion object {
        const val DEFAULT_SSE_URL = "https://open.mail.163.com/api/ynote/mcp/sse"
    }
}

object YoudaoConfigStore {
    private const val PREF_NAME = "wantnote_youdao_prefs"
    private const val KEY_API_KEY_ENC = "youdao_apikey_enc"
    private const val KEY_META_JSON = "youdao_meta_json"
    private const val KEY_ALIAS = "wantnote_youdao_aes_v1"

    private val _state = MutableStateFlow(YoudaoConfig())
    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<YoudaoConfig> {
        if (!loaded) load(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): YoudaoConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val key = decryptSecret(prefs.getString(KEY_API_KEY_ENC, "").orEmpty())
        val raw = prefs.getString(KEY_META_JSON, "").orEmpty()
        val cfg = parseMetaJson(raw, key)
        _state.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: YoudaoConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_API_KEY_ENC, encryptSecret(config.apiKey))
            .putString(KEY_META_JSON, toMetaJson(config))
            .apply()
        _state.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, YoudaoConfig())
    }

    internal fun toMetaJson(config: YoudaoConfig): String = JSONObject().apply {
        put("mcpUrl", config.resolvedUrl())
        put("lastSyncAt", config.lastSyncAt)
        put("cachedDirs", JSONArray().apply {
            config.cachedDirs.forEach { d ->
                put(JSONObject().apply {
                    put("id", d.id)
                    put("name", d.name)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, apiKey: String): YoudaoConfig {
        if (raw.isBlank()) return YoudaoConfig(apiKey = apiKey)
        return runCatching {
            val o = JSONObject(raw)
            val dirs = ArrayList<YoudaoDirItem>()
            o.optJSONArray("cachedDirs")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotBlank() && name.isNotBlank()) {
                        dirs += YoudaoDirItem(id = id, name = name)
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
            YoudaoConfig(
                mcpUrl = o.optString("mcpUrl", YoudaoConfig.DEFAULT_SSE_URL)
                    .trim()
                    .ifBlank { YoudaoConfig.DEFAULT_SSE_URL },
                apiKey = apiKey,
                cachedDirs = dirs.distinctBy { it.id },
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { YoudaoConfig(apiKey = apiKey) }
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

object YoudaoSyncService {
    const val ROOT_DIR_ID = "0"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    internal fun normalizeSpaceKey(spaceKey: String?): String {
        val raw = spaceKey?.trim().orEmpty()
        return if (
            raw.isEmpty() ||
            raw == ROOT_DIR_ID ||
            raw.equals("ALL", ignoreCase = true) ||
            raw.equals("__ALL__", ignoreCase = true) ||
            raw.equals("DEFAULT", ignoreCase = true) ||
            raw.equals("__DEFAULT__", ignoreCase = true)
        ) ROOT_DIR_ID else raw
    }

    internal fun availableSpaceOptions(cfg: YoudaoConfig): List<Pair<String, String>> =
        listOf(ROOT_DIR_ID to "根目录 / 默认目录") +
            cfg.cachedDirs.map { it.id to it.name }

    internal fun stripNoteSuffix(name: String): String {
        val n = name.trim()
        return when {
            n.endsWith(".note", ignoreCase = true) -> n.dropLast(5)
            n.endsWith(".md", ignoreCase = true) -> n.dropLast(3)
            else -> n
        }.trim().ifBlank { "有道云笔记" }
    }

    internal fun contentHash(title: String, body: String): String {
        val raw = "${title.trim()}\n---\n${body.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun resolvePostEndpoint(sseUrl: String, endpointData: String): String {
        val clean = endpointData.trim()
        if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
            return clean
        }
        val base = sseUrl.toHttpUrlOrNull() ?: return clean
        return base.resolve(clean)?.toString() ?: clean
    }

    internal fun extractToolPayload(rpcResponse: JSONObject): JSONObject {
        rpcResponse.optJSONObject("error")?.let { err ->
            val msg = err.optString("message", "有道云笔记 MCP 调用失败").ifBlank { "有道云笔记 MCP 调用失败" }
            throw IllegalStateException(msg)
        }
        val result = rpcResponse.optJSONObject("result") ?: return rpcResponse
        if (result.optBoolean("isError", false)) {
            val msg = extractTextFromContent(result).ifBlank { "有道云笔记工具执行出错" }
            throw IllegalStateException(msg)
        }
        result.optJSONObject("structuredContent")?.let { return it }
        val text = extractTextFromContent(result)
        if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()?.let { return it }
        }
        if (text.startsWith("[")) {
            runCatching { JSONArray(text) }.getOrNull()?.let { arr ->
                return JSONObject().apply { put("items", arr) }
            }
        }
        return JSONObject().apply {
            if (text.isNotBlank()) put("rawText", text)
            put("_rawResult", result)
        }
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

    private data class McpToolSchema(
        val name: String,
        val paramNames: List<String>,
    )

    private data class McpSessionContext(
        val tools: Map<String, McpToolSchema>,
        val call: (String, JSONObject) -> JSONObject,
    ) {
        fun firstParam(toolName: String, vararg candidates: String): String {
            val params = tools[toolName]?.paramNames.orEmpty()
            for (c in candidates) {
                if (params.any { it.equals(c, ignoreCase = false) }) return c
            }
            for (c in candidates) {
                params.firstOrNull { it.equals(c, ignoreCase = true) }?.let { return it }
            }
            return candidates.first()
        }
    }

    /**
     * 建立 MCP over SSE 会话，并在偶发网络抖动时自动重连重试一次。
     */
    private suspend fun <T> withMcpSession(
        sseUrl: String,
        apiKey: String,
        block: suspend (McpSessionContext) -> T,
    ): T = withContext(Dispatchers.IO) {
        var lastErr: Throwable? = null
        for (attempt in 1..2) {
            val res = runCatching { runSingleSseSession(sseUrl, apiKey, block) }
            if (res.isSuccess) return@withContext res.getOrThrow()
            lastErr = res.exceptionOrNull()
            val msg = lastErr?.message.orEmpty()
            if (msg.contains("401") || msg.contains("鉴权") || msg.contains("authentication", ignoreCase = true)) {
                throw lastErr!!
            }
            if (attempt == 1) delay(350)
        }
        throw (lastErr ?: IllegalStateException("有道云笔记 MCP 连接失败"))
    }

    private suspend fun <T> runSingleSseSession(
        sseUrl: String,
        apiKey: String,
        block: suspend (McpSessionContext) -> T,
    ): T = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val sseReq = Request.Builder()
            .url(sseUrl)
            .addHeader("x-api-key", cleanKey)
            .addHeader("Accept", "text/event-stream")
            .get()
            .build()

        val call = httpClient.newCall(sseReq)
        val resp = call.execute()
        if (!resp.isSuccessful) {
            val errBody = resp.body?.string().orEmpty()
            resp.close()
            if (resp.code == 401 || resp.code == 403) {
                throw IllegalStateException("有道云笔记 API Key 无效或未绑定手机号（HTTP ${resp.code}）")
            }
            throw IllegalStateException("有道云笔记 SSE 连接失败（HTTP ${resp.code}）：${errBody.take(150)}")
        }

        val endpointDeferred = CompletableDeferred<String>()
        val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
        val readerThread = Thread {
            try {
                val stream = resp.body?.byteStream() ?: return@Thread
                val br = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                var currentEvent = ""
                val dataBuf = StringBuilder()
                while (true) {
                    val line = br.readLine() ?: break
                    if (line.isBlank()) {
                        val data = dataBuf.toString().trim()
                        dataBuf.setLength(0)
                        if (data.isNotBlank()) {
                            if (currentEvent.equals("endpoint", ignoreCase = true) ||
                                (!data.startsWith("{") && !endpointDeferred.isCompleted && (data.startsWith("/") || data.startsWith("http")))
                            ) {
                                endpointDeferred.complete(resolvePostEndpoint(sseUrl, data))
                            } else if (data.startsWith("{")) {
                                runCatching { JSONObject(data) }.getOrNull()?.let { obj ->
                                    val id = obj.optInt("id", -1)
                                    if (id > 0) {
                                        pending.remove(id)?.complete(obj)
                                    }
                                }
                            }
                        }
                        currentEvent = ""
                        continue
                    }
                    when {
                        line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                            dataBuf.append(line.removePrefix("data:").trim())
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!endpointDeferred.isCompleted) endpointDeferred.completeExceptionally(t)
                pending.values.forEach { it.completeExceptionally(t) }
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            val postUrl = withTimeout(15_000L) { endpointDeferred.await() }
            var seq = 1
            fun sendRpc(method: String, params: JSONObject?, expectResponse: Boolean): JSONObject {
                val id = if (expectResponse) seq++ else -1
                val payload = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    if (expectResponse) put("id", id)
                    put("method", method)
                    if (params != null) put("params", params)
                }
                val deferred = if (expectResponse) {
                    CompletableDeferred<JSONObject>().also { pending[id] = it }
                } else null

                val postReq = Request.Builder()
                    .url(postUrl)
                    .addHeader("x-api-key", cleanKey)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json, text/event-stream")
                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                    .build()
                httpClient.newCall(postReq).execute().use { postResp ->
                    val bodyStr = postResp.body?.string().orEmpty().trim()
                    if (!postResp.isSuccessful && postResp.code != 202) {
                        if (id > 0) pending.remove(id)
                        throw IllegalStateException("有道云笔记 MCP 请求失败（HTTP ${postResp.code}）：${bodyStr.take(150)}")
                    }
                    if (!expectResponse) return JSONObject()
                    if (bodyStr.startsWith("{")) {
                        val direct = runCatching { JSONObject(bodyStr) }.getOrNull()
                        if (direct != null && (direct.has("result") || direct.has("error"))) {
                            pending.remove(id)
                            return direct
                        }
                    }
                }
                return runBlocking {
                    withTimeout(25_000L) { deferred!!.await() }
                }
            }

            val initResp = sendRpc(
                "initialize",
                JSONObject().apply {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", JSONObject())
                    put("clientInfo", JSONObject().apply {
                        put("name", "wantnote")
                        put("version", "0.40.5")
                    })
                },
                expectResponse = true,
            )
            initResp.optJSONObject("error")?.let { err ->
                throw IllegalStateException(err.optString("message", "有道云笔记 MCP 初始化失败"))
            }
            runCatching { sendRpc("notifications/initialized", JSONObject(), expectResponse = false) }

            val schemas = LinkedHashMap<String, McpToolSchema>()
            runCatching {
                val listResp = sendRpc("tools/list", JSONObject(), expectResponse = true)
                val toolsArr = listResp.optJSONObject("result")?.optJSONArray("tools")
                if (toolsArr != null) {
                    for (i in 0 until toolsArr.length()) {
                        val tObj = toolsArr.optJSONObject(i) ?: continue
                        val name = tObj.optString("name").trim()
                        val props = tObj.optJSONObject("inputSchema")?.optJSONObject("properties")
                        val pNames = ArrayList<String>()
                        if (props != null) {
                            val keys = props.keys()
                            while (keys.hasNext()) pNames += keys.next()
                        }
                        if (name.isNotBlank()) schemas[name] = McpToolSchema(name, pNames)
                    }
                }
            }

            val ctx = McpSessionContext(schemas) { toolName, args ->
                val respObj = sendRpc(
                    "tools/call",
                    JSONObject().apply {
                        put("name", toolName)
                        put("arguments", args)
                    },
                    expectResponse = true,
                )
                extractToolPayload(respObj)
            }
            block(ctx)
        } finally {
            runCatching { call.cancel() }
            runCatching { resp.close() }
            runCatching { readerThread.interrupt() }
        }
    }

    private fun extractListEntries(data: JSONObject): JSONArray {
        return data.optJSONArray("items")
            ?: data.optJSONArray("entries")
            ?: data.optJSONArray("files")
            ?: data.optJSONArray("notes")
            ?: data.optJSONArray("list")
            ?: data.optJSONObject("data")?.optJSONArray("entries")
            ?: data.optJSONObject("data")?.optJSONArray("items")
            ?: data.optJSONObject("data")?.optJSONArray("files")
            ?: JSONArray()
    }

    private fun isDirectoryEntry(o: JSONObject): Boolean {
        if (o.optBoolean("dir", false) || o.optBoolean("isDir", false) || o.optBoolean("isFolder", false)) return true
        val type = o.optString("type").trim().lowercase()
        return type == "dir" || type == "folder" || type == "directory"
    }

    private fun parseEntryId(o: JSONObject): String =
        o.optString("fileId").trim()
            .ifBlank { o.optString("id").trim() }
            .ifBlank { o.optString("entryId").trim() }
            .ifBlank { o.optString("path").trim() }

    private fun parseEntryName(o: JSONObject): String =
        o.optString("name").trim()
            .ifBlank { o.optString("title").trim() }

    /**
     * 1. 验证有道云笔记连接并拉取目录列表。
     */
    suspend fun verifyAndFetchDirs(
        context: Context,
        mcpUrl: String,
        apiKey: String,
    ): Result<List<YoudaoDirItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanUrl = mcpUrl.trim().ifBlank { YoudaoConfig.DEFAULT_SSE_URL }
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotBlank()) { "请填写有道云笔记 API Key（可在 https://mopen.163.com/ 获取）" }

            val dirs = LinkedHashMap<String, YoudaoDirItem>()
            withMcpSession(cleanUrl, cleanKey) { session ->
                val parentParam = session.firstParam("listNotes", "parentId", "dirId", "folderId")
                val rootData = session.call("listNotes", JSONObject().apply { put(parentParam, ROOT_DIR_ID) })
                val arr = extractListEntries(rootData)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (isDirectoryEntry(o)) {
                        val id = parseEntryId(o)
                        val name = parseEntryName(o)
                        if (id.isNotBlank() && name.isNotBlank()) {
                            dirs[id] = YoudaoDirItem(id = id, name = name)
                        }
                    }
                }
            }
            val list = dirs.values.toList()
            val cur = YoudaoConfigStore.load(context)
            YoudaoConfigStore.save(
                context,
                cur.copy(
                    mcpUrl = cleanUrl,
                    apiKey = cleanKey,
                    cachedDirs = list,
                ),
            )
            list
        }
    }

    private fun fetchNotesInDir(session: McpSessionContext, dirId: String): List<YoudaoNoteSummary> {
        val parentParam = session.firstParam("listNotes", "parentId", "dirId", "folderId")
        val data = session.call("listNotes", JSONObject().apply { put(parentParam, dirId) })
        val arr = extractListEntries(data)
        val notes = ArrayList<YoudaoNoteSummary>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (isDirectoryEntry(o)) continue
            val id = parseEntryId(o)
            val rawName = parseEntryName(o)
            if (id.isBlank() || rawName.isBlank()) continue
            val title = stripNoteSuffix(rawName)
            val isMd = rawName.endsWith(".md", ignoreCase = true)
            val modRaw = o.optLong("modifyTime", o.optLong("modifyTimeForSort", o.optLong("updatedAt", 0L)))
            val modMs = if (modRaw in 1L..9_999_999_999L) modRaw * 1000L else modRaw
            notes += YoudaoNoteSummary(
                id = id,
                title = title,
                rawName = rawName,
                isMarkdown = isMd,
                updatedAtMs = modMs,
            )
        }
        return notes
    }

    private fun readNoteContent(session: McpSessionContext, noteId: String): String {
        val idParam = session.firstParam("getNoteTextContent", "fileId", "id", "noteId", "path")
        val data = session.call("getNoteTextContent", JSONObject().apply { put(idParam, noteId) })
        return data.optString("content").trim()
            .ifBlank { data.optString("text").trim() }
            .ifBlank { data.optString("rawText").trim() }
    }

    private fun createRemoteMarkdownNote(
        session: McpSessionContext,
        title: String,
        body: String,
        dirId: String,
    ): String {
        val mdTitle = if (title.endsWith(".md", ignoreCase = true)) title else "$title.md"
        if ("createAnyNote" in session.tools || session.tools.isEmpty()) {
            val res = runCatching {
                session.call("createAnyNote", JSONObject().apply {
                    put("title", mdTitle)
                    put("type", "md")
                    put("content", body)
                    if (dirId != ROOT_DIR_ID) put("parentId", dirId)
                })
            }.getOrNull()
            val id = res?.optString("fileId")?.trim()
                ?.ifBlank { res.optString("id").trim() }
                .orEmpty()
            if (id.isNotBlank()) return id
        }
        val titleParam = session.firstParam("createNote", "title", "name")
        val contentParam = session.firstParam("createNote", "content", "body", "text")
        val parentParam = session.firstParam("createNote", "parentId", "dirId", "folderId")
        val res = session.call("createNote", JSONObject().apply {
            put(titleParam, title.trim().ifBlank { "想记笔记" })
            put(contentParam, body)
            if (dirId != ROOT_DIR_ID) put(parentParam, dirId)
        })
        return res.optString("fileId").trim()
            .ifBlank { res.optString("id").trim() }
            .ifBlank { res.optString("rawText").trim() }
    }

    /**
     * 2. 手动按目录拉取有道云笔记到指定卡片盒。
     */
    suspend fun manualPullFromDir(
        context: Context,
        repository: NoteRepository,
        dirId: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val spaceKey = normalizeSpaceKey(dirId)
        val cfg = YoudaoConfigStore.load(context)
        val dirName = cfg.cachedDirs.firstOrNull { it.id == spaceKey }?.name ?: "根目录"
        val rule = ExternalSyncRule(
            id = "manual_youdao_pull",
            name = "手动拉取",
            localBoxName = targetBoxName,
            remoteSpaceId = spaceKey,
            remoteSpaceName = dirName,
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, rule, persistRuleStatus = false, onProgress = onProgress)
    }

    /**
     * 3. 执行单条有道云笔记同步规则（支持双向 / 单向拉取 / 单向推送，含统一去重）。
     */
    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YoudaoConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 有道云笔记」完成 API Key 配置" }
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

            withMcpSession(cfg.resolvedUrl(), cfg.apiKey) { session ->
                if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    onProgress(0.1f, "正在拉取有道云笔记目录…")
                    val remoteNotes = fetchNotesInDir(session, spaceKey)
                    remoteNotes.forEachIndexed { idx, summary ->
                        onProgress(0.15f + 0.35f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1)), "正在读取：${summary.title}")
                        val body = readNoteContent(session, summary.id).ifBlank { summary.title }
                        val rHash = contentHash(summary.title, body)
                        val existingMap = byRemote[summary.id]

                        if (existingMap != null) {
                            val localNote = localById[existingMap.localNoteId]
                            if (localNote != null) {
                                val localMd = repository.loadContent(localNote)
                                val lHash = contentHash(localNote.title, localMd)
                                val remoteChanged = rHash != existingMap.contentHash
                                val localChanged = lHash != existingMap.contentHash &&
                                    localNote.updatedAt > existingMap.lastSyncedLocalUpdatedMs
                                if (remoteChanged && !localChanged) {
                                    val updated = repository.saveMarkdown(localNote.id, summary.title, body)
                                    val updatedMap = existingMap.copy(
                                        lastSyncedRemoteUpdatedMs = summary.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                        lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                        contentHash = rHash,
                                    )
                                    byRemote[summary.id] = updatedMap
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
                            title = summary.title,
                            body = body,
                            preferredBoxId = box.id,
                            excludeNoteIds = byLocal.keys,
                        )
                        if (dupLocal != null) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = dupLocal.id,
                                remoteId = summary.id,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = summary.updatedAtMs,
                                lastSyncedLocalUpdatedMs = dupLocal.updatedAt,
                                contentHash = rHash,
                            )
                            byRemote[summary.id] = newMap
                            byLocal[dupLocal.id] = newMap
                            skipped += 1
                            return@forEachIndexed
                        }

                        val created = repository.createBlank()
                        repository.assignNoteToBox(created.id, box.id)
                        val saved = repository.saveMarkdown(created.id, summary.title, body) ?: created
                        val newMap = ExternalNoteMapping(
                            localNoteId = saved.id,
                            remoteId = summary.id,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = summary.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = saved.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[summary.id] = newMap
                        byLocal[saved.id] = newMap
                        localById[saved.id] = saved
                        pulledNew += 1
                    }
                }

                if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                    val tagFilter = rule.tagFilter.trim().trimStart('#')
                    val candidates = localById.values.filter { note ->
                        note.boxId == box.id &&
                            (tagFilter.isEmpty() || repository.getTagsForNote(note.id).any { it.path.equals(tagFilter, ignoreCase = true) })
                    }
                    candidates.forEachIndexed { idx, note ->
                        onProgress(0.55f + 0.4f * ((idx + 1).toFloat() / candidates.size.coerceAtLeast(1)), "正在推送：${note.title}")
                        val localMd = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(note))
                        val title = note.title.trim().ifBlank { "想记笔记" }
                        val lHash = contentHash(title, localMd)
                        val existingMap = byLocal[note.id]

                        if (existingMap != null) {
                            if (lHash == existingMap.contentHash) {
                                skipped += 1
                                return@forEachIndexed
                            }
                            val updateIdParam = session.firstParam("updateMarkdownNote", "fileId", "id", "noteId")
                            val updateContentParam = session.firstParam("updateMarkdownNote", "content", "markdown", "text")
                            val updatedOk = runCatching {
                                session.call("updateMarkdownNote", JSONObject().apply {
                                    put(updateIdParam, existingMap.remoteId)
                                    put(updateContentParam, localMd)
                                })
                            }.isSuccess
                            if (updatedOk) {
                                val newMap = existingMap.copy(
                                    lastSyncedLocalUpdatedMs = note.updatedAt,
                                    lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                    contentHash = lHash,
                                )
                                byLocal[note.id] = newMap
                                byRemote[existingMap.remoteId] = newMap
                                pushedUpdated += 1
                                delay(120)
                                return@forEachIndexed
                            }
                        }

                        val newId = createRemoteMarkdownNote(session, title, localMd, spaceKey)
                        if (newId.isNotBlank()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = note.id,
                                remoteId = newId,
                                remoteSpaceId = spaceKey,
                                lastSyncedLocalUpdatedMs = note.updatedAt,
                                lastSyncedRemoteUpdatedMs = System.currentTimeMillis(),
                                contentHash = lHash,
                            )
                            byLocal[note.id] = newMap
                            byRemote[newId] = newMap
                            pushedNew += 1
                            delay(150)
                        }
                    }
                }
            }

            val mergedMappings = (cfg.mappings.filter { normalizeSpaceKey(it.remoteSpaceId) != spaceKey } + byRemote.values)
                .distinctBy { "${it.remoteSpaceId}::${it.localNoteId}::${it.remoteId}" }
            val report = ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map {
                    if (it.id == rule.id) it.copy(lastRunAt = System.currentTimeMillis(), lastStatus = "拉取 +$pulledNew/↻$pulledUpdated · 推送 +$pushedNew/↻$pushedUpdated · 跳过 $skipped")
                    else it
                }
            } else cfg.rules
            YoudaoConfigStore.save(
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
     * 4. 单条笔记发送到有道云笔记。
     */
    suspend fun pushSingleNote(
        context: Context,
        note: Note,
        bodyMarkdown: String,
        targetDirId: String = ROOT_DIR_ID,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = YoudaoConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → 有道云笔记」完成 API Key 配置" }
            val dirId = normalizeSpaceKey(targetDirId)
            val title = note.title.trim().ifBlank { "想记笔记" }
            var createdId = ""
            withMcpSession(cfg.resolvedUrl(), cfg.apiKey) { session ->
                createdId = createRemoteMarkdownNote(session, title, bodyMarkdown, dirId)
            }
            createdId
        }
    }
}
