package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.39.2：闪念贝壳（IdeaShell）双向同步服务。
 *
 * 基于闪念贝壳官方 Streamable HTTP MCP + OAuth 2.1 PKCE（参考 RoundRedDot/ideashell-skill）：
 * - 中国大陆：`https://api.ideashell.cn/ideashell/mcp`
 * - 国际版：`https://api.ideashell.com/ideashell/mcp`
 * - OAuth 2.1 动态客户端注册 + PKCE（S256）+ 自动 Refresh Token（同时支持手动粘贴 Bearer Token）
 * - MCP 工具：`folder_list`、`folder_notes`、`unfiled_notes`、`recent_notes`、`note_detail`、`note_create`、`note_update`
 * - 接入 [SyncDeduplicator] 实现拉取与推送双向去重，Token 经 Android Keystore AES-256-GCM 加密存储。
 */
enum class IdeashellRegion(val id: String, val label: String, val baseUrl: String) {
    CN("CN", "中国大陆 (api.ideashell.cn)", "https://api.ideashell.cn"),
    GLOBAL("GLOBAL", "国际版 (api.ideashell.com)", "https://api.ideashell.com");

    val mcpUrl: String get() = "$baseUrl/ideashell/mcp"
    val oauthRegisterUrl: String get() = "$baseUrl/ideashell/oauth/register"
    val oauthAuthorizeUrl: String get() = "$baseUrl/ideashell/oauth/authorize"
    val oauthTokenUrl: String get() = "$baseUrl/ideashell/oauth/token"

    companion object {
        fun fromId(raw: String?): IdeashellRegion =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: CN
    }
}

data class IdeashellFolder(
    val folderId: String,
    val name: String,
    val noteCount: Int = 0,
)

data class IdeashellNoteItem(
    val noteId: String,
    val title: String,
    val content: String,
    val folderId: String = "",
    val tags: List<String> = emptyList(),
    val updatedMs: Long = 0L,
)

data class IdeashellConfig(
    val region: IdeashellRegion = IdeashellRegion.CN,
    val clientId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0L,
    val cachedFolders: List<IdeashellFolder> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = accessToken.trim().isNotBlank()
}

object IdeashellConfigStore {
    private const val PREF_NAME = "wantnote_ideashell_prefs"
    private const val KEY_META = "meta_json"
    private const val KEY_ENC_ACCESS = "enc_access_token"
    private const val KEY_ENC_REFRESH = "enc_refresh_token"
    private const val KEYSTORE_ALIAS = "wantnote_ideashell_token_v1"

    private val stateFlow = MutableStateFlow(IdeashellConfig())
    @Volatile private var loaded = false

    fun observe(context: Context): StateFlow<IdeashellConfig> {
        if (!loaded) {
            stateFlow.value = load(context)
            loaded = true
        }
        return stateFlow.asStateFlow()
    }

    fun load(context: Context): IdeashellConfig {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val rawMeta = sp.getString(KEY_META, null).orEmpty()
        val access = decryptSecret(sp.getString(KEY_ENC_ACCESS, null).orEmpty())
        val refresh = decryptSecret(sp.getString(KEY_ENC_REFRESH, null).orEmpty())
        val cfg = parseMetaJson(rawMeta, access, refresh)
        stateFlow.value = cfg
        loaded = true
        return cfg
    }

    fun save(context: Context, config: IdeashellConfig) {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_META, toMetaJson(config))
            .putString(KEY_ENC_ACCESS, encryptSecret(config.accessToken.trim()))
            .putString(KEY_ENC_REFRESH, encryptSecret(config.refreshToken.trim()))
            .apply()
        stateFlow.value = config
        loaded = true
    }

    fun clear(context: Context) {
        save(context, IdeashellConfig())
    }

    internal fun toMetaJson(config: IdeashellConfig): String = JSONObject().apply {
        put("region", config.region.id)
        put("clientId", config.clientId)
        put("expiresAtMs", config.expiresAtMs)
        put("lastSyncAt", config.lastSyncAt)
        put("cachedFolders", JSONArray().apply {
            config.cachedFolders.forEach { f ->
                put(JSONObject().apply {
                    put("folderId", f.folderId)
                    put("name", f.name)
                    put("noteCount", f.noteCount)
                })
            }
        })
        put("rules", JSONArray().apply { config.rules.forEach { put(it.toJsonObj()) } })
        put("mappings", JSONArray().apply { config.mappings.forEach { put(it.toJsonObj()) } })
    }.toString()

    internal fun parseMetaJson(raw: String, accessToken: String, refreshToken: String): IdeashellConfig {
        if (raw.isBlank()) return IdeashellConfig(accessToken = accessToken, refreshToken = refreshToken)
        return runCatching {
            val o = JSONObject(raw)
            val folders = mutableListOf<IdeashellFolder>()
            o.optJSONArray("cachedFolders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("folderId").trim()
                    val name = item.optString("name").trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        folders += IdeashellFolder(
                            folderId = id,
                            name = name,
                            noteCount = item.optInt("noteCount", 0),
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
            IdeashellConfig(
                region = IdeashellRegion.fromId(o.optString("region")),
                clientId = o.optString("clientId").trim(),
                accessToken = accessToken,
                refreshToken = refreshToken,
                expiresAtMs = o.optLong("expiresAtMs", 0L),
                cachedFolders = folders,
                rules = rules,
                mappings = mappings,
                lastSyncAt = o.optLong("lastSyncAt", 0L),
            )
        }.getOrElse { IdeashellConfig(accessToken = accessToken, refreshToken = refreshToken) }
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

object IdeashellSyncService {
    const val ALL_NOTES_SENTINEL = "__ALL__"
    const val UNFILED_SENTINEL = "__UNFILED__"

    private val JSON_MT = "application/json; charset=utf-8".toMediaType()
    private val rpcIdCounter = AtomicInteger(1)
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(40, TimeUnit.SECONDS)
            .build()
    }

    internal fun generatePkcePair(): Pair<String, String> {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = base64UrlNoPad(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = base64UrlNoPad(digest)
        return verifier to challenge
    }

    private fun base64UrlNoPad(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            sb.append(alphabet[b0 ushr 2])
            sb.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (has1) sb.append(alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            if (has2) sb.append(alphabet[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
    }

    internal fun parseMcpPayload(rawBody: String): Result<JSONObject> = runCatching {
        val trimmed = rawBody.trim()
        require(trimmed.isNotEmpty()) { "闪念贝壳 MCP 返回空响应" }
        val jsonText = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            // Streamable HTTP SSE 格式：取最后一条包含 JSON-RPC 结果的 data: 行
            val dataLines = trimmed.lines()
                .map { it.trim() }
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .filter { it.startsWith("{") }
            dataLines.lastOrNull() ?: error("无法解析闪念贝壳 MCP 流式响应")
        }
        val root = JSONObject(jsonText)
        root.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").ifBlank { err.toString() }
            error("闪念贝壳 MCP 错误（${err.optInt("code", -1)}）：$msg")
        }
        root.optJSONObject("result") ?: root
    }

    internal fun extractToolText(resultObj: JSONObject): String {
        val isErr = resultObj.optBoolean("isError", false)
        val contentArr = resultObj.optJSONArray("content")
        val text = buildString {
            if (contentArr != null) {
                for (i in 0 until contentArr.length()) {
                    val item = contentArr.optJSONObject(i) ?: continue
                    val t = item.optString("text")
                    if (t.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(t)
                    }
                }
            }
        }.trim()
        if (isErr) {
            error("闪念贝壳工具调用失败：${text.ifBlank { resultObj.toString().take(180) }}")
        }
        val structured = resultObj.optJSONObject("structuredContent")
        if (structured != null && (!text.startsWith("{") && !text.startsWith("["))) {
            return structured.toString()
        }
        if (text.isNotEmpty()) return text
        structured?.let { return it.toString() }
        return resultObj.toString()
    }

    internal fun parseFoldersFromToolText(rawText: String): List<IdeashellFolder> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val out = LinkedHashMap<String, IdeashellFolder>()

        fun addFolder(idRaw: String, nameRaw: String, count: Int = 0) {
            val id = idRaw.trim().trim('`', '"', '\'', '(', ')', '[', ']')
            val name = nameRaw.trim()
                .removePrefix("-").removePrefix("*").removePrefix("•")
                .trim().trim('*', '`', '"', '\'')
                .trim()
            if (id.isNotEmpty() && name.isNotEmpty() && !out.containsKey(id)) {
                out[id] = IdeashellFolder(folderId = id, name = name, noteCount = count.coerceAtLeast(0))
            }
        }

        fun collectFromJson(node: Any?) {
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        collectFromJson(node.opt(i))
                    }
                }
                is JSONObject -> {
                    val id = node.optString("folder_id")
                        .ifBlank { node.optString("folderId") }
                        .ifBlank { node.optString("id") }
                        .ifBlank { node.optString("uuid") }
                        .ifBlank { node.optString("_id") }
                        .trim()
                    val name = node.optString("name")
                        .ifBlank { node.optString("folder_name") }
                        .ifBlank { node.optString("folderName") }
                        .ifBlank { node.optString("title") }
                        .ifBlank { node.optString("label") }
                        .trim()
                    if (id.isNotEmpty() && name.isNotEmpty()) {
                        val count = node.optInt(
                            "note_count",
                            node.optInt("noteCount", node.optInt("count", node.optInt("total", 0))),
                        )
                        addFolder(id, name, count)
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = node.opt(k)
                        if (v is JSONArray || v is JSONObject) {
                            collectFromJson(v)
                        }
                    }
                }
            }
        }

        // 1. 尝试解析纯 JSON 或 Markdown 代码块内的 JSON
        val jsonCandidates = ArrayList<String>()
        jsonCandidates += trimmed
        val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        fenceRegex.findAll(trimmed).forEach { m ->
            m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { jsonCandidates += it }
        }
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            jsonCandidates += trimmed.substring(firstBrace, lastBrace + 1)
        }
        val firstBracket = trimmed.indexOf('[')
        val lastBracket = trimmed.lastIndexOf(']')
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            jsonCandidates += trimmed.substring(firstBracket, lastBracket + 1)
        }
        for (cand in jsonCandidates.distinct()) {
            val parsed: Any? = when {
                cand.startsWith("[") -> runCatching { JSONArray(cand) }.getOrNull()
                cand.startsWith("{") -> runCatching { JSONObject(cand) }.getOrNull()
                else -> null
            }
            if (parsed != null) {
                collectFromJson(parsed)
                if (out.isNotEmpty()) return out.values.toList()
            }
        }

        // 2. 兼容 Markdown 表格 / 列表 / 键值对纯文本格式（闪念贝壳 folder_id 为 32 位小写十六进制）
        val hexIdRegex = Regex("\\b([a-f0-9]{32})\\b")
        val kvIdRegex = Regex("(?:folder_id|folderId|id)\\s*[:=]\\s*`?([a-zA-Z0-9_-]{8,})`?", RegexOption.IGNORE_CASE)
        val kvNameRegex = Regex("(?:name|folder_name|title)\\s*[:=]\\s*([^,|\\n]+)", RegexOption.IGNORE_CASE)
        val countRegex = Regex("(\\d+)\\s*(?:notes?|篇|条|笔记)", RegexOption.IGNORE_CASE)

        val lines = trimmed.lines()
        var pendingName = ""
        lines.forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            if (line.startsWith("|") && line.endsWith("|")) {
                val cells = line.trim('|').split('|').map { it.trim().trim('`', '*') }
                if (cells.all { it.matches(Regex("^[-: ]+$")) }) return@forEach
                val idIdx = cells.indexOfFirst { hexIdRegex.matches(it) }
                if (idIdx >= 0) {
                    val fid = cells[idIdx]
                    val nameCell = cells.withIndex()
                        .firstOrNull { (i, c) -> i != idIdx && c.isNotBlank() && !c.all { ch -> ch.isDigit() } }
                        ?.value.orEmpty()
                    val cnt = cells.firstNotNullOfOrNull { it.toIntOrNull() } ?: 0
                    addFolder(fid, nameCell, cnt)
                    return@forEach
                }
            }

            val idMatch = kvIdRegex.find(line) ?: hexIdRegex.find(line)
            if (idMatch != null) {
                val fid = idMatch.groupValues[1]
                val cnt = countRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val explicitName = kvNameRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val beforeId = line.substring(0, idMatch.range.first)
                    .replace(Regex("(?:folder_id|folderId|id)\\s*[:=]?\\s*$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("^\\d+[.)、]\\s*"), "")
                    .replace(Regex("^[-*•#]+\\s*"), "")
                    .trim()
                    .trimEnd('(', '[', ':', '：', '-', '—', ',', '，', '|', '`', '*')
                    .trim()
                val chosenName = explicitName.ifBlank { beforeId }.ifBlank { pendingName }
                if (chosenName.isNotBlank()) {
                    addFolder(fid, chosenName, cnt)
                    pendingName = ""
                }
            } else {
                val explicitName = kvNameRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val headerOrBullet = line
                    .replace(Regex("^\\d+[.)、]\\s*"), "")
                    .replace(Regex("^[-*•#]+\\s*"), "")
                    .trim()
                    .trim('*')
                    .trim()
                val candidate = explicitName.ifBlank { headerOrBullet }
                if (candidate.isNotBlank() && candidate.length <= 60 && !candidate.startsWith("total", ignoreCase = true)) {
                    pendingName = candidate
                }
            }
        }
        return out.values.toList()
    }

    internal fun parseNotesFromToolText(rawText: String): List<IdeashellNoteItem> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()

        val byId = LinkedHashMap<String, IdeashellNoteItem>()

        fun addItem(item: IdeashellNoteItem) {
            val existing = byId[item.noteId]
            if (existing == null) {
                byId[item.noteId] = item
            } else {
                byId[item.noteId] = existing.copy(
                    title = existing.title.ifBlank { item.title },
                    content = if (item.content.length > existing.content.length) item.content else existing.content,
                    folderId = existing.folderId.ifBlank { item.folderId },
                    tags = (existing.tags + item.tags).distinct(),
                    updatedMs = maxOf(existing.updatedMs, item.updatedMs),
                )
            }
        }

        fun collectFromJson(node: Any?) {
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        collectFromJson(node.opt(i))
                    }
                }
                is JSONObject -> {
                    val hasNoteKeys = node.has("note_id") || node.has("noteId") ||
                        ((node.has("id") || node.has("uuid") || node.has("_id")) &&
                            (node.has("title") || node.has("content") || node.has("body") ||
                                node.has("summary") || node.has("snippet") || node.has("text") ||
                                node.has("markdown") || node.has("created_at") || node.has("updated_at")))
                    if (hasNoteKeys) {
                        parseSingleNoteObject(node)?.let(::addItem)
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = node.opt(k)
                        if (v is JSONArray || v is JSONObject) {
                            collectFromJson(v)
                        }
                    }
                }
            }
        }

        // 1. 尝试解析纯 JSON、Markdown 代码块内 JSON 或嵌套 JSON
        val jsonCandidates = ArrayList<String>()
        jsonCandidates += trimmed
        val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
        fenceRegex.findAll(trimmed).forEach { m ->
            m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { jsonCandidates += it }
        }
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            jsonCandidates += trimmed.substring(firstBrace, lastBrace + 1)
        }
        val firstBracket = trimmed.indexOf('[')
        val lastBracket = trimmed.lastIndexOf(']')
        if (firstBracket >= 0 && lastBracket > firstBracket) {
            jsonCandidates += trimmed.substring(firstBracket, lastBracket + 1)
        }
        for (cand in jsonCandidates.distinct()) {
            val parsed: Any? = when {
                cand.startsWith("[") -> runCatching { JSONArray(cand) }.getOrNull()
                cand.startsWith("{") -> runCatching { JSONObject(cand) }.getOrNull()
                else -> null
            }
            if (parsed != null) {
                collectFromJson(parsed)
                if (byId.isNotEmpty()) return byId.values.toList()
            }
        }

        // 2. 兼容 Markdown 表格 / 列表 / 标题 + note_id 纯文本格式（闪念贝壳 ID 通常为 32 位十六进制或 UUID）
        val idRegex = Regex("\\b([a-f0-9]{32}|[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})\\b", RegexOption.IGNORE_CASE)
        val kvIdRegex = Regex("(?:note_id|noteId|id)\\s*[:=]\\s*`?([a-zA-Z0-9_-]{8,})`?", RegexOption.IGNORE_CASE)
        val kvTitleRegex = Regex("(?:title|标题)\\s*[:=：]\\s*([^|\\n]+)", RegexOption.IGNORE_CASE)

        var pendingTitle = ""
        trimmed.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            if (line.startsWith("|") && line.endsWith("|")) {
                val cells = line.trim('|').split('|').map { it.trim().trim('`', '*') }
                if (cells.all { it.matches(Regex("^[-: ]+$")) }) return@forEach
                val idIdx = cells.indexOfFirst { idRegex.matches(it) }
                if (idIdx >= 0) {
                    val nid = cells[idIdx]
                    val titleCell = cells.withIndex()
                        .firstOrNull { (i, c) -> i != idIdx && c.isNotBlank() && !c.all { ch -> ch.isDigit() } }
                        ?.value.orEmpty()
                    addItem(IdeashellNoteItem(noteId = nid, title = titleCell, content = ""))
                    return@forEach
                }
            }

            val idMatch = kvIdRegex.find(line) ?: idRegex.find(line)
            if (idMatch != null) {
                val nid = idMatch.groupValues[1].trim()
                val explicitTitle = kvTitleRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val beforeId = line.substring(0, idMatch.range.first)
                    .replace(Regex("(?:note_id|noteId|id)\\s*[:=]?\\s*$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("^\\d+[.)、]\\s*"), "")
                    .replace(Regex("^[-*•#]+\\s*"), "")
                    .trim()
                    .trimEnd('(', '[', ':', '：', '-', '—', ',', '，', '|', '`', '*')
                    .trim()
                val chosenTitle = explicitTitle.ifBlank { beforeId }.ifBlank { pendingTitle }
                addItem(IdeashellNoteItem(noteId = nid, title = chosenTitle, content = ""))
                pendingTitle = ""
            } else {
                val explicitTitle = kvTitleRegex.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val headerOrBullet = line
                    .replace(Regex("^\\d+[.)、]\\s*"), "")
                    .replace(Regex("^[-*•#]+\\s*"), "")
                    .trim()
                    .trim('*')
                    .trim()
                val candidate = explicitTitle.ifBlank { headerOrBullet }
                if (candidate.isNotBlank() && candidate.length <= 120 && !candidate.startsWith("total", ignoreCase = true)) {
                    pendingTitle = candidate
                }
            }
        }
        return byId.values.toList()
    }

    internal fun parseSingleNoteFromToolText(rawText: String, fallbackId: String = ""): IdeashellNoteItem? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        val obj = runCatching {
            val root = JSONObject(trimmed)
            root.optJSONObject("note") ?: root.optJSONObject("data") ?: root
        }.getOrNull()
        if (obj != null) {
            parseSingleNoteObject(obj, fallbackId)?.let { return it }
        }
        if (fallbackId.isNotBlank()) {
            return IdeashellNoteItem(noteId = fallbackId, title = "", content = trimmed)
        }
        return null
    }

    private fun parseSingleNoteObject(obj: JSONObject, fallbackId: String = ""): IdeashellNoteItem? {
        val id = obj.optString("note_id")
            .ifBlank { obj.optString("noteId") }
            .ifBlank { obj.optString("id") }
            .ifBlank { obj.optString("uuid") }
            .ifBlank { obj.optString("_id") }
            .ifBlank { fallbackId }
            .trim()
        if (id.isEmpty()) return null
        val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
        val content = obj.optString("content")
            .ifBlank { obj.optString("markdown") }
            .ifBlank { obj.optString("body") }
            .ifBlank { obj.optString("text") }
            .ifBlank { obj.optString("summary") }
            .ifBlank { obj.optString("snippet") }
            .trim()
        val folderId = obj.optString("folder_id").ifBlank { obj.optString("folderId") }.trim()
        val tags = mutableListOf<String>()
        obj.optJSONArray("tags")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.optString(i).trim()
                if (t.isNotEmpty()) tags += t
            }
        }
        val singleTag = obj.optString("tag").trim()
        if (singleTag.isNotEmpty()) tags += singleTag
        val updated = parseTimestamp(obj.opt("updated_at"))
            .takeIf { it > 0L }
            ?: parseTimestamp(obj.opt("updatedAt"))
            .takeIf { it > 0L }
            ?: parseTimestamp(obj.opt("created_at"))
        return IdeashellNoteItem(
            noteId = id,
            title = title,
            content = content,
            folderId = folderId,
            tags = tags.distinct(),
            updatedMs = updated,
        )
    }

    private fun extractJsonArray(rawText: String, keys: List<String>): JSONArray? {
        val t = rawText.trim()
        if (t.startsWith("[")) return runCatching { JSONArray(t) }.getOrNull()
        if (t.startsWith("{")) {
            val root = runCatching { JSONObject(t) }.getOrNull() ?: return null
            for (k in keys) {
                root.optJSONArray(k)?.let { return it }
            }
            root.optJSONObject("data")?.let { dataObj ->
                for (k in keys) {
                    dataObj.optJSONArray(k)?.let { return it }
                }
            }
        }
        return null
    }

    internal fun buildNoteCreateArgs(
        title: String,
        contentMarkdown: String,
        folderId: String?,
        tags: List<String>,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        return JSONObject().apply {
            put("title", cleanTitle)
            put("content", contentMarkdown.trim().ifBlank { cleanTitle })
            // 注意：闪念贝壳 SKILL.md 明确规定 note_create 使用单字符串 tag，note_update 使用数组 tags
            val firstTag = tags.map { it.trim().removePrefix("#") }.firstOrNull { it.isNotEmpty() }
            if (!firstTag.isNullOrBlank()) {
                put("tag", firstTag)
            }
            val fid = folderId?.trim().orEmpty()
            val isSentinel = fid.isEmpty() ||
                fid.equals(ALL_NOTES_SENTINEL, ignoreCase = true) ||
                fid.equals(UNFILED_SENTINEL, ignoreCase = true) ||
                fid.equals("UNFILED", ignoreCase = true) ||
                fid.equals("ALL", ignoreCase = true) ||
                fid.equals("DEFAULT", ignoreCase = true) ||
                fid.equals("__DEFAULT__", ignoreCase = true)
            if (!isSentinel) {
                put("folder_id", fid)
            }
        }
    }

    internal fun buildNoteUpdateArgs(
        noteId: String,
        title: String,
        contentMarkdown: String,
        tags: List<String>,
    ): JSONObject {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        return JSONObject().apply {
            put("note_id", noteId.trim())
            put("title", cleanTitle)
            put("content", contentMarkdown.trim().ifBlank { cleanTitle })
            val cleanTags = tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
            if (cleanTags.isNotEmpty()) {
                put("tags", JSONArray().apply { cleanTags.forEach { put(it) } })
            }
        }
    }

    internal fun contentHash(title: String, body: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest("${title.trim()}\n---\n${body.trim()}".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    private fun parseTimestamp(raw: Any?): Long {
        if (raw == null) return 0L
        if (raw is Number) {
            val v = raw.toLong()
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        val s = raw.toString().trim()
        if (s.isEmpty()) return 0L
        s.toLongOrNull()?.let { v ->
            return if (v in 1L..9_999_999_999L) v * 1000L else v
        }
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd HH:mm:ss")) {
            runCatching {
                val fmt = SimpleDateFormat(pattern, Locale.US)
                if (pattern.endsWith("'Z'")) fmt.timeZone = TimeZone.getTimeZone("UTC")
                fmt.parse(s)?.time
            }.getOrNull()?.let { return it }
        }
        return 0L
    }

    /**
     * 通过本地回环监听 + 浏览器 OAuth 2.1 PKCE 完成闪念贝壳官方授权。
     */
    suspend fun authorizeViaBrowser(
        context: Context,
        region: IdeashellRegion,
        onLaunchBrowser: (authUrl: String) -> Unit,
    ): Result<List<IdeashellFolder>> = withContext(Dispatchers.IO) {
        runCatching {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            server.soTimeout = 180_000
            val redirectUri = "http://127.0.0.1:${server.localPort}/callback"
            try {
                // 1. RFC 7591 动态客户端注册
                val regPayload = JSONObject().apply {
                    put("client_name", "想记 WantNote")
                    put("redirect_uris", JSONArray().put(redirectUri))
                    put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
                    put("response_types", JSONArray().put("code"))
                    put("token_endpoint_auth_method", "none")
                }
                val regReq = Request.Builder()
                    .url(region.oauthRegisterUrl)
                    .addHeader("Content-Type", "application/json")
                    .post(regPayload.toString().toRequestBody(JSON_MT))
                    .build()
                val clientId = http.newCall(regReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("闪念贝壳 OAuth 客户端注册失败（HTTP ${resp.code}）：${raw.take(160)}")
                    }
                    JSONObject(raw).optString("client_id").trim()
                        .ifBlank { error("OAuth 客户端注册未返回 client_id") }
                }

                // 2. 生成 PKCE 与 state，唤起浏览器
                val (codeVerifier, codeChallenge) = generatePkcePair()
                val state = UUID.randomUUID().toString().replace("-", "")
                val authUrl = buildString {
                    append(region.oauthAuthorizeUrl)
                    append("?response_type=code")
                    append("&client_id=").append(URLEncoder.encode(clientId, "UTF-8"))
                    append("&redirect_uri=").append(URLEncoder.encode(redirectUri, "UTF-8"))
                    append("&code_challenge=").append(URLEncoder.encode(codeChallenge, "UTF-8"))
                    append("&code_challenge_method=S256")
                    append("&state=").append(URLEncoder.encode(state, "UTF-8"))
                    append("&resource=").append(URLEncoder.encode(region.mcpUrl, "UTF-8"))
                }
                withContext(Dispatchers.Main) { onLaunchBrowser(authUrl) }

                // 3. 等待浏览器回环回调
                val authCode = waitForOAuthCode(server, state)

                // 4. 换取 Access Token + Refresh Token
                val tokenBody = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", authCode)
                    .add("redirect_uri", redirectUri)
                    .add("client_id", clientId)
                    .add("code_verifier", codeVerifier)
                    .add("resource", region.mcpUrl)
                    .build()
                val tokenReq = Request.Builder()
                    .url(region.oauthTokenUrl)
                    .addHeader("Accept", "application/json")
                    .post(tokenBody)
                    .build()
                val tokenObj = http.newCall(tokenReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("换取闪念贝壳 Token 失败（HTTP ${resp.code}）：${raw.take(180)}")
                    }
                    JSONObject(raw)
                }
                val accessToken = tokenObj.optString("access_token").trim()
                require(accessToken.isNotEmpty()) { "授权完成但未返回 access_token" }
                val refreshToken = tokenObj.optString("refresh_token").trim()
                val expiresIn = tokenObj.optLong("expires_in", 0L)
                val expiresAt = if (expiresIn > 0L) System.currentTimeMillis() + expiresIn * 1000L else 0L

                val cur = IdeashellConfigStore.load(context)
                IdeashellConfigStore.save(
                    context,
                    cur.copy(
                        region = region,
                        clientId = clientId,
                        accessToken = accessToken,
                        refreshToken = refreshToken,
                        expiresAtMs = expiresAt,
                    ),
                )
                verifyAndFetchFolders(context).getOrThrow()
            } finally {
                runCatching { server.close() }
            }
        }
    }

    private fun waitForOAuthCode(server: ServerSocket, expectedState: String): String {
        val sock = server.accept()
        sock.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val reqLine = reader.readLine().orEmpty()
            val path = reqLine.split(" ").getOrNull(1).orEmpty()
            val query = path.substringAfter('?', "")
            val params = query.split("&").mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null
                else URLDecoder.decode(kv.substring(0, idx), "UTF-8") to URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()

            val err = params["error"].orEmpty()
            val code = params["code"].orEmpty()
            val returnedState = params["state"].orEmpty()

            val html = if (err.isNotEmpty() || code.isEmpty()) {
                "<html><meta charset='utf-8'><body style='font-family:sans-serif;text-align:center;padding:48px'><h2>闪念贝壳授权未完成</h2><p>${err.ifBlank { "未收到授权码" }}，请返回想记重试。</p></body></html>"
            } else {
                "<html><meta charset='utf-8'><body style='font-family:sans-serif;text-align:center;padding:48px'><h2>✅ 闪念贝壳授权成功</h2><p>现在可以切回「想记」App 继续配置同步规则。</p></body></html>"
            }
            val htmlBytes = html.toByteArray(Charsets.UTF_8)
            val httpResp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${htmlBytes.size}\r\nConnection: close\r\n\r\n"
            s.getOutputStream().apply {
                write(httpResp.toByteArray(Charsets.US_ASCII))
                write(htmlBytes)
                flush()
            }

            if (err.isNotEmpty()) error("闪念贝壳授权被取消或失败：$err")
            if (returnedState.isNotEmpty() && returnedState != expectedState) error("OAuth state 校验失败")
            if (code.isEmpty()) error("未收到 OAuth 授权码")
            return code
        }
    }

    private suspend fun ensureFreshConfig(context: Context, forceRefresh: Boolean = false): IdeashellConfig {
        val cfg = IdeashellConfigStore.load(context)
        require(cfg.isConfigured()) { "请先完成闪念贝壳 OAuth 授权或配置 Access Token" }
        val shouldRefresh = cfg.refreshToken.isNotBlank() && cfg.clientId.isNotBlank() && (
            forceRefresh || (cfg.expiresAtMs > 0L && System.currentTimeMillis() > cfg.expiresAtMs - 60_000L)
        )
        if (!shouldRefresh) return cfg

        return runCatching {
            val body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", cfg.refreshToken)
                .add("client_id", cfg.clientId)
                .add("resource", cfg.region.mcpUrl)
                .build()
            val req = Request.Builder()
                .url(cfg.region.oauthTokenUrl)
                .addHeader("Accept", "application/json")
                .post(body)
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("刷新 Token 失败（HTTP ${resp.code}）")
                val obj = JSONObject(raw)
                val newAccess = obj.optString("access_token").trim().ifBlank { cfg.accessToken }
                val newRefresh = obj.optString("refresh_token").trim().ifBlank { cfg.refreshToken }
                val expIn = obj.optLong("expires_in", 0L)
                val nextCfg = cfg.copy(
                    accessToken = newAccess,
                    refreshToken = newRefresh,
                    expiresAtMs = if (expIn > 0L) System.currentTimeMillis() + expIn * 1000L else cfg.expiresAtMs,
                )
                IdeashellConfigStore.save(context, nextCfg)
                nextCfg
            }
        }.getOrElse { cfg }
    }

    private class McpSession(
        private val context: Context,
        private var cfg: IdeashellConfig,
    ) {
        private var sessionId: String? = null

        private fun sendRpc(method: String, params: JSONObject?, retryOnAuth: Boolean = true): JSONObject {
            val rpcBody = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", rpcIdCounter.getAndIncrement())
                put("method", method)
                if (params != null) put("params", params)
            }
            val reqBuilder = Request.Builder()
                .url(cfg.region.mcpUrl)
                .addHeader("Authorization", "Bearer ${cfg.accessToken.trim()}")
                .addHeader("Content-Type", "application/json")
                .addHeader("Accept", "application/json, text/event-stream")
                .post(rpcBody.toString().toRequestBody(JSON_MT))
            sessionId?.takeIf { it.isNotBlank() }?.let {
                reqBuilder.addHeader("Mcp-Session-Id", it)
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                resp.header("Mcp-Session-Id")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    sessionId = it
                }
                val raw = resp.body?.string().orEmpty()
                if (resp.code == 401 || resp.code == 403) {
                    error("AUTH_EXPIRED")
                }
                if (resp.code == 429) {
                    error("闪念贝壳接口限频（HTTP 429），请稍后重试")
                }
                if (!resp.isSuccessful) {
                    error("闪念贝壳 MCP 请求失败（HTTP ${resp.code}）：${raw.take(180)}")
                }
                return parseMcpPayload(raw).getOrThrow()
            }
        }

        suspend fun initialize() {
            val params = JSONObject().apply {
                put("protocolVersion", "2025-03-26")
                put("capabilities", JSONObject())
                put("clientInfo", JSONObject().put("name", "wantnote").put("version", "0.39.2"))
            }
            try {
                sendRpc("initialize", params)
            } catch (e: IllegalStateException) {
                if (e.message == "AUTH_EXPIRED" && cfg.refreshToken.isNotBlank()) {
                    cfg = ensureFreshConfig(context, forceRefresh = true)
                    sendRpc("initialize", params, retryOnAuth = false)
                } else if (e.message == "AUTH_EXPIRED") {
                    error("闪念贝壳授权已过期，请点击「浏览器授权登录」重新授权")
                } else throw e
            }
        }

        suspend fun callTool(name: String, arguments: JSONObject = JSONObject()): String {
            if (sessionId == null) initialize()
            val params = JSONObject()
                .put("name", name)
                .put("arguments", arguments)
            val result = try {
                sendRpc("tools/call", params)
            } catch (e: IllegalStateException) {
                if (e.message == "AUTH_EXPIRED" && cfg.refreshToken.isNotBlank()) {
                    cfg = ensureFreshConfig(context, forceRefresh = true)
                    sessionId = null
                    initialize()
                    sendRpc("tools/call", params, retryOnAuth = false)
                } else if (e.message == "AUTH_EXPIRED") {
                    error("闪念贝壳授权已过期，请重新授权")
                } else throw e
            }
            return extractToolText(result)
        }
    }

    suspend fun saveManualTokenAndFetchFolders(
        context: Context,
        region: IdeashellRegion,
        manualToken: String,
    ): Result<List<IdeashellFolder>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = manualToken.trim().removePrefix("Bearer ").trim()
            require(clean.isNotEmpty()) { "请输入闪念贝壳 Access Token 或使用浏览器授权登录" }
            val cur = IdeashellConfigStore.load(context)
            IdeashellConfigStore.save(
                context,
                cur.copy(region = region, accessToken = clean, refreshToken = "", expiresAtMs = 0L),
            )
            verifyAndFetchFolders(context).getOrThrow()
        }
    }

    suspend fun verifyAndFetchFolders(context: Context): Result<List<IdeashellFolder>> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = ensureFreshConfig(context)
            val session = McpSession(context, cfg)
            session.initialize()
            val text = session.callTool("folder_list", JSONObject())
            val folders = parseFoldersFromToolText(text)
            val latest = IdeashellConfigStore.load(context)
            IdeashellConfigStore.save(context, latest.copy(cachedFolders = folders))
            folders
        }
    }

    private suspend fun fetchRemoteNotesForSpace(
        session: McpSession,
        spaceKey: String,
    ): List<IdeashellNoteItem> {
        val text = when (spaceKey) {
            ALL_NOTES_SENTINEL, "ALL", "DEFAULT", "__DEFAULT__", "" -> session.callTool("recent_notes", JSONObject().put("limit", 50))
            UNFILED_SENTINEL, "UNFILED" -> session.callTool("unfiled_notes", JSONObject().put("limit", 50))
            else -> session.callTool("folder_notes", JSONObject().put("folder_id", spaceKey).put("limit", 50))
        }
        return parseNotesFromToolText(text)
    }

    suspend fun manualPullFromFolder(
        context: Context,
        repository: NoteRepository,
        folderId: String,
        folderName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            name = "手动拉取-$folderName",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = folderId.ifBlank { ALL_NOTES_SENTINEL },
            remoteSpaceName = folderName.ifBlank { "全部笔记" },
            localBoxName = localBoxName.ifBlank { "闪念贝壳" },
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
            val cfg = ensureFreshConfig(context)
            val session = McpSession(context, cfg)
            session.initialize()

            val spaceKey = rule.remoteSpaceId.trim().ifBlank { ALL_NOTES_SENTINEL }
            val targetBoxName = rule.localBoxName.trim().ifBlank { "闪念贝壳" }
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

            // 阶段 A：拉取（闪念贝壳 → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.10f, "正在拉取闪念贝壳「${rule.remoteSpaceName.ifBlank { "全部笔记" }}」列表…")
                val remoteNotes = fetchRemoteNotesForSpace(session, spaceKey)
                remoteNotes.forEach { n ->
                    remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteId, n.title, n.content)
                }
                remoteCandidatesLoaded = true

                remoteNotes.forEachIndexed { idx, item ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / remoteNotes.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取闪念贝壳 (${idx + 1}/${remoteNotes.size})：${item.title.ifBlank { "笔记" }.take(18)}")

                    val existing = byRemote[item.noteId]
                    if (existing != null && item.updatedMs > 0L && item.updatedMs <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val detailed = if (item.content.length < 20) {
                        runCatching {
                            val dText = session.callTool(
                                "note_detail",
                                JSONObject().put("note_id", item.noteId).put("scope", "brief"),
                            )
                            parseSingleNoteFromToolText(dText, item.noteId)
                        }.getOrNull()
                    } else null

                    val remoteTitle = detailed?.title?.ifBlank { item.title }.orEmpty().ifBlank { "闪念贝壳笔记" }
                    val remoteBody = detailed?.content?.ifBlank { item.content }.orEmpty()
                    val remoteTags = (detailed?.tags.orEmpty() + item.tags).distinct()
                    val remoteTs = (detailed?.updatedMs ?: 0L).takeIf { it > 0L } ?: item.updatedMs
                    if (remoteBody.isBlank() && remoteTitle == "闪念贝壳笔记") {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val rHash = contentHash(remoteTitle, remoteBody)

                    if (existing != null) {
                        val localNote = localById[existing.localNoteId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = rHash != existing.contentHash
                            val localChanged = lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || remoteTs >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, remoteTitle, remoteBody)
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = remoteTs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[item.noteId] = newMap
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
                        title = remoteTitle,
                        body = remoteBody,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = item.noteId,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = remoteTs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[item.noteId] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, remoteTitle, remoteBody) ?: created
                    remoteTags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = item.noteId,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = remoteTs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[item.noteId] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, remoteBody)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → 闪念贝壳）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                if (!remoteCandidatesLoaded) {
                    runCatching { fetchRemoteNotesForSpace(session, spaceKey) }
                        .getOrDefault(emptyList())
                        .forEach { n ->
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(n.noteId, n.title, n.content)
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
                onProgress(0.66f, "正在将卡片盒「${box.name}」推送至闪念贝壳（共 ${filteredLocals.size} 条）…")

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
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }
                    val existing = byLocal[localNote.id]

                    if (existing != null) {
                        if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                            val updateArgs = buildNoteUpdateArgs(existing.remoteId, title, md, tags)
                            session.callTool("note_update", updateArgs)
                            val now = System.currentTimeMillis()
                            val newMap = existing.copy(
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[existing.remoteId] = newMap
                            byLocal[localNote.id] = newMap
                            pushedUpdated += 1
                            delay(80L)
                        } else {
                            skipped += 1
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

                        val createArgs = buildNoteCreateArgs(title, md, spaceKey, tags)
                        val respText = session.callTool("note_create", createArgs)
                        val createdId = parseSingleNoteFromToolText(respText)?.noteId.orEmpty()
                            .ifBlank { Regex("[0-9a-f]{32}").find(respText)?.value.orEmpty() }
                        val now = System.currentTimeMillis()
                        if (createdId.isNotEmpty()) {
                            val newMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = createdId,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[createdId] = newMap
                            byLocal[localNote.id] = newMap
                            remoteCandidates += SyncDeduplicator.RemoteDocCandidate(createdId, title, md)
                        }
                        pushedNew += 1
                        delay(80L)
                    }

                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在推送至闪念贝壳 (${idx + 1}/${filteredLocals.size})")
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val latestCfg = IdeashellConfigStore.load(context)
            val otherMappings = latestCfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                latestCfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else latestCfg.rules

            IdeashellConfigStore.save(
                context,
                latestCfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("闪念贝壳同步"))
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到闪念贝壳」——推送单篇笔记到指定文件夹或未归档收件箱。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: com.davidzhu.wantnote.data.Note,
        contentMarkdown: String,
        tags: List<String>,
        folderId: String,
        folderName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = ensureFreshConfig(context)
            val session = McpSession(context, cfg)
            session.initialize()

            val rawFid = folderId.trim()
            val spaceKey = if (rawFid.isBlank() || rawFid.equals("UNFILED", ignoreCase = true)) UNFILED_SENTINEL else rawFid
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = contentHash(title, md)

            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == spaceKey }.associateBy { it.localNoteId }.toMutableMap()
            val existing = spaceMappings[note.id]
            val finalRemoteId: String
            val actionLabel: String

            if (existing != null) {
                val updateArgs = buildNoteUpdateArgs(existing.remoteId, title, md, tags)
                session.callTool("note_update", updateArgs)
                finalRemoteId = existing.remoteId
                actionLabel = "已更新"
            } else {
                val createArgs = buildNoteCreateArgs(title, md, spaceKey, tags)
                val respText = session.callTool("note_create", createArgs)
                finalRemoteId = parseSingleNoteFromToolText(respText)?.noteId.orEmpty()
                    .ifBlank { Regex("[0-9a-f]{32}").find(respText)?.value.orEmpty() }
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
            val latestCfg = IdeashellConfigStore.load(context)
            val otherMappings = latestCfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            IdeashellConfigStore.save(
                context,
                latestCfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = now),
            )
            val label = folderName.ifBlank { "未归档（默认）" }
            "已发送到闪念贝壳「$label」（$actionLabel）"
        }
    }

}
