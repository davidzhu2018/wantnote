package com.davidzhu.wantnote.sync

import android.content.Context
import android.util.Base64
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/**
 * 0.43.9：Linko（https://www.linko.study/mcp）双向同步服务。
 *
 * 接入规范：
 * - 官方 Remote MCP 端点（Streamable HTTP）：`https://mcp.linko.study/mcp`
 * - 官方认证方式：OAuth 2.1 + Dynamic Client Registration（DCR）+ PKCE（S256），
 *   通过本机回环回调 `http://127.0.0.1:<port>/callback` 一键在浏览器完成登录授权并自动续期 Refresh Token；
 *   同时兼容手动填入 Bearer Access Token / MCP 配置 JSON。
 * - 官方 MCP 工具：
 *   - 读取：`list_tags_and_topics`、`search_notes`、`get_note`、`search`、`fetch`
 *   - 写入：`create_note`、`edit_note`
 * - 支持手动单向拉取、单向/双向同步规则、单笔记发送以及跨平台桥接平台池。
 */
data class LinkoSpaceItem(
    val id: String,
    val name: String,
    val kind: String = "topic", // "topic" or "tag"
)

data class LinkoConfig(
    val mcpEndpoint: String = DEFAULT_MCP_ENDPOINT,
    val accessToken: String = "",
    val refreshToken: String = "",
    val tokenExpiresAt: Long = 0L,
    val clientId: String = "",
    val tokenEndpoint: String = DEFAULT_TOKEN_ENDPOINT,
    val cachedSpaces: List<LinkoSpaceItem> = emptyList(),
    val rules: List<ExternalSyncRule> = emptyList(),
    val mappings: List<ExternalNoteMapping> = emptyList(),
    val lastSyncAt: Long = 0L,
) {
    fun isConfigured(): Boolean = resolvedEndpoint().isNotBlank() && (accessToken.isNotBlank() || refreshToken.isNotBlank())

    fun resolvedEndpoint(): String = LinkoSyncService.normalizeEndpoint(mcpEndpoint.ifBlank { DEFAULT_MCP_ENDPOINT })

    companion object {
        const val DEFAULT_MCP_ENDPOINT = "https://mcp.linko.study/mcp"
        const val DEFAULT_AUTH_ENDPOINT = "https://mcp.linko.study/oauth/authorize"
        const val DEFAULT_TOKEN_ENDPOINT = "https://mcp.linko.study/oauth/token"
        const val DEFAULT_REGISTER_ENDPOINT = "https://mcp.linko.study/oauth/register"
        const val DOCS_URL = "https://www.linko.study/mcp"
    }
}

object LinkoConfigStore {
    private const val PREF_NAME = "wantnote_linko_sync"
    private const val KEY_JSON = "config_json"

    @Volatile
    private var stateFlow: MutableStateFlow<LinkoConfig>? = null

    private fun flowFor(context: Context): MutableStateFlow<LinkoConfig> {
        stateFlow?.let { return it }
        return synchronized(this) {
            stateFlow ?: MutableStateFlow(readFromPrefs(context.applicationContext)).also { stateFlow = it }
        }
    }

    fun observe(context: Context): StateFlow<LinkoConfig> = flowFor(context).asStateFlow()

    fun load(context: Context): LinkoConfig = flowFor(context).value

    fun save(context: Context, config: LinkoConfig) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JSON, toJson(config).toString())
            .apply()
        flowFor(appCtx).value = config
    }

    fun clear(context: Context) {
        save(context, LinkoConfig())
    }

    private fun readFromPrefs(context: Context): LinkoConfig {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).getString(KEY_JSON, null)
            ?: return LinkoConfig()
        return runCatching { fromJson(JSONObject(raw)) }.getOrDefault(LinkoConfig())
    }

    private fun toJson(c: LinkoConfig): JSONObject = JSONObject().apply {
        put("mcpEndpoint", c.mcpEndpoint)
        put("accessToken", c.accessToken)
        put("refreshToken", c.refreshToken)
        put("tokenExpiresAt", c.tokenExpiresAt)
        put("clientId", c.clientId)
        put("tokenEndpoint", c.tokenEndpoint)
        put("lastSyncAt", c.lastSyncAt)
        put(
            "cachedSpaces",
            JSONArray().apply {
                c.cachedSpaces.forEach { sp ->
                    put(
                        JSONObject()
                            .put("id", sp.id)
                            .put("name", sp.name)
                            .put("kind", sp.kind),
                    )
                }
            },
        )
        put(
            "rules",
            JSONArray().apply {
                c.rules.forEach { r ->
                    put(
                        JSONObject()
                            .put("id", r.id)
                            .put("name", r.name)
                            .put("remoteSpaceId", r.remoteSpaceId)
                            .put("remoteSpaceName", r.remoteSpaceName)
                            .put("localBoxName", r.localBoxName)
                            .put("direction", r.direction.name)
                            .put("tagFilter", r.tagFilter)
                            .put("enabled", r.enabled)
                            .put("lastRunAt", r.lastRunAt)
                            .put("lastStatus", r.lastStatus),
                    )
                }
            },
        )
        put(
            "mappings",
            JSONArray().apply {
                c.mappings.forEach { m ->
                    put(
                        JSONObject()
                            .put("localNoteId", m.localNoteId)
                            .put("remoteId", m.remoteId)
                            .put("remoteSpaceId", m.remoteSpaceId)
                            .put("lastSyncedLocalUpdatedMs", m.lastSyncedLocalUpdatedMs)
                            .put("contentHash", m.contentHash),
                    )
                }
            },
        )
    }

    private fun fromJson(o: JSONObject): LinkoConfig {
        val spaces = mutableListOf<LinkoSpaceItem>()
        o.optJSONArray("cachedSpaces")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val id = it.optString("id").trim()
                if (id.isNotBlank()) {
                    spaces += LinkoSpaceItem(
                        id = id,
                        name = it.optString("name").trim().ifBlank { id },
                        kind = it.optString("kind").trim().ifBlank { "topic" },
                    )
                }
            }
        }
        val rules = mutableListOf<ExternalSyncRule>()
        o.optJSONArray("rules")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val dir = runCatching { ExternalSyncDirection.valueOf(it.optString("direction")) }
                    .getOrDefault(ExternalSyncDirection.BIDIRECTIONAL)
                rules += ExternalSyncRule(
                    id = it.optString("id").ifBlank { "linko_rule_$i" },
                    name = it.optString("name"),
                    remoteSpaceId = it.optString("remoteSpaceId").ifBlank { LinkoSyncService.ALL_TOPICS_SENTINEL },
                    remoteSpaceName = it.optString("remoteSpaceName").ifBlank { "全部笔记（默认）" },
                    localBoxName = it.optString("localBoxName").ifBlank { "Linko" },
                    direction = dir,
                    tagFilter = it.optString("tagFilter"),
                    enabled = it.optBoolean("enabled", true),
                    lastRunAt = it.optLong("lastRunAt", 0L),
                    lastStatus = it.optString("lastStatus"),
                )
            }
        }
        val mappings = mutableListOf<ExternalNoteMapping>()
        o.optJSONArray("mappings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                val localId = it.optString("localNoteId").trim()
                val remoteId = it.optString("remoteId").trim()
                if (localId.isNotBlank() && remoteId.isNotBlank()) {
                    mappings += ExternalNoteMapping(
                        localNoteId = localId,
                        remoteId = remoteId,
                        remoteSpaceId = it.optString("remoteSpaceId"),
                        lastSyncedLocalUpdatedMs = it.optLong("lastSyncedLocalUpdatedMs", 0L),
                        contentHash = it.optString("contentHash"),
                    )
                }
            }
        }
        return LinkoConfig(
            mcpEndpoint = o.optString("mcpEndpoint").ifBlank { LinkoConfig.DEFAULT_MCP_ENDPOINT },
            accessToken = o.optString("accessToken"),
            refreshToken = o.optString("refreshToken"),
            tokenExpiresAt = o.optLong("tokenExpiresAt", 0L),
            clientId = o.optString("clientId"),
            tokenEndpoint = o.optString("tokenEndpoint").ifBlank { LinkoConfig.DEFAULT_TOKEN_ENDPOINT },
            cachedSpaces = spaces,
            rules = rules,
            mappings = mappings,
            lastSyncAt = o.optLong("lastSyncAt", 0L),
        )
    }
}

data class LinkoMcpTool(
    val name: String,
    val description: String = "",
    val propertyKeys: Set<String> = emptySet(),
    val requiredKeys: Set<String> = emptySet(),
    val inputSchema: JSONObject? = null,
)

data class LinkoRemoteNote(
    val id: String,
    val title: String,
    val content: String,
    val tags: List<String> = emptyList(),
    val topic: String = "",
    val updatedAtMs: Long = 0L,
)

data class LinkoOAuthMetadata(
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String,
    val scope: String = "user",
)

object LinkoSyncService {
    const val ALL_TOPICS_SENTINEL = "__all__"

    private const val JSON_MIME = "application/json; charset=utf-8"
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 35_000
    private val rpcCounter = AtomicInteger(1)

    internal class McpSession(
        val endpoint: String,
        val token: String,
        var sessionId: String? = null,
        var tools: Map<String, LinkoMcpTool> = emptyMap(),
    )

    internal fun normalizeEndpoint(raw: String): String {
        var s = raw.trim()
        if (s.isBlank()) return LinkoConfig.DEFAULT_MCP_ENDPOINT
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "https://$s"
        }
        s = s.trimEnd('/')
        if (!s.endsWith("/mcp", ignoreCase = true)) {
            s = "$s/mcp"
        }
        return s
    }

    internal fun normalizeToken(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        return when {
            trimmed.startsWith("Bearer ", ignoreCase = true) -> trimmed.substring(7).trim()
            trimmed.startsWith("Authorization:", ignoreCase = true) ->
                trimmed.substringAfter(':').trim().removePrefix("Bearer ").removePrefix("bearer ").trim()
            else -> trimmed
        }
    }

    internal fun parseMcpConfigJson(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val servers = root.optJSONObject("mcpServers") ?: root.optJSONObject("servers")
        val target: JSONObject? = when {
            servers != null -> {
                var picked: JSONObject? = null
                val keys = servers.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = servers.optJSONObject(k) ?: continue
                    if (k.contains("linko", ignoreCase = true) || v.optString("url").contains("linko", ignoreCase = true)) {
                        picked = v
                        break
                    }
                    if (picked == null) picked = v
                }
                picked
            }
            root.has("url") || root.has("serverUrl") || root.has("endpoint") -> root
            else -> null
        }
        if (target == null) return null
        val url = target.optString("url")
            .ifBlank { target.optString("serverUrl") }
            .ifBlank { target.optString("endpoint") }
            .trim()
        val headers = target.optJSONObject("headers")
        var auth = headers?.optString("Authorization").orEmpty()
            .ifBlank { headers?.optString("authorization").orEmpty() }
            .ifBlank { target.optString("token") }
            .ifBlank { target.optString("accessToken") }
        auth = normalizeToken(auth)
        if (url.isBlank() && auth.isBlank()) return null
        return url to auth
    }

    internal fun normalizeSpaceKey(spaceId: String): String {
        val t = spaceId.trim()
        return if (t.isBlank() || t == ALL_TOPICS_SENTINEL) ALL_TOPICS_SENTINEL else t
    }

    fun availableSpaceOptions(cfg: LinkoConfig): List<Pair<String, String>> {
        val out = mutableListOf(ALL_TOPICS_SENTINEL to "全部笔记（默认）")
        cfg.cachedSpaces.forEach { sp ->
            val prefix = if (sp.kind == "tag") "#" else "主题 · "
            val label = if (sp.name.startsWith("#") || sp.name.startsWith("主题")) sp.name else "$prefix${sp.name}"
            out += sp.id to label
        }
        return out
    }

    // ==================== 1. OAuth 2.1 DCR + PKCE 一键授权与自动续期 ====================

    internal fun generatePkcePair(): Pair<String, String> {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = base64UrlNoPad(bytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.US_ASCII))
        val challenge = base64UrlNoPad(digest)
        return verifier to challenge
    }

    private fun generateRandomState(): String {
        val bytes = ByteArray(18)
        SecureRandom().nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    private fun base64UrlNoPad(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun discoverOAuthMetadata(mcpEndpoint: String): LinkoOAuthMetadata {
        val uri = runCatching { URL(mcpEndpoint) }.getOrNull()
        val origin = if (uri != null) {
            val portPart = if (uri.port > 0 && uri.port != uri.defaultPort) ":${uri.port}" else ""
            "${uri.protocol}://${uri.host}$portPart"
        } else {
            "https://mcp.linko.study"
        }
        val metaJson = runCatching {
            httpGetJson("$origin/.well-known/oauth-authorization-server")
        }.getOrNull()
        val authEp = metaJson?.optString("authorization_endpoint").orEmpty().ifBlank { LinkoConfig.DEFAULT_AUTH_ENDPOINT }
        val tokenEp = metaJson?.optString("token_endpoint").orEmpty().ifBlank { LinkoConfig.DEFAULT_TOKEN_ENDPOINT }
        val regEp = metaJson?.optString("registration_endpoint").orEmpty().ifBlank { LinkoConfig.DEFAULT_REGISTER_ENDPOINT }
        val scope = metaJson?.optJSONArray("scopes_supported")?.optString(0)?.takeIf { it.isNotBlank() } ?: "user"
        return LinkoOAuthMetadata(
            authorizationEndpoint = authEp,
            tokenEndpoint = tokenEp,
            registrationEndpoint = regEp,
            scope = scope,
        )
    }

    private fun registerOAuthClient(registrationEndpoint: String, redirectUri: String): String {
        val body = JSONObject()
            .put("client_name", "WantNote Android")
            .put("redirect_uris", JSONArray().put(redirectUri))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
        val resp = httpPostJson(registrationEndpoint, body.toString())
        val clientId = resp.optString("client_id").trim()
        require(clientId.isNotBlank()) { "Linko OAuth 动态客户端注册未返回 client_id" }
        return clientId
    }

    /**
     * 启动 Linko 官方 OAuth 2.1（DCR + PKCE）一键登录流程：
     * 1. 开启本机 `127.0.0.1` 临时回环端口；
     * 2. 向 Linko 动态注册客户端并拼装 PKCE 授权链接；
     * 3. 回调 `onLaunchAuthUrl` 拉起系统浏览器登录 Linko；
     * 4. 捕获回调 `code`，换取 `access_token` 与 `refresh_token`，保存并扫描 Linko 主题与标签。
     */
    suspend fun authorizeWithBrowser(
        context: Context,
        rawEndpoint: String = LinkoConfig.DEFAULT_MCP_ENDPOINT,
        onLaunchAuthUrl: (String) -> Unit,
    ): Result<List<LinkoSpaceItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = normalizeEndpoint(rawEndpoint)
            val meta = discoverOAuthMetadata(endpoint)
            val (verifier, challenge) = generatePkcePair()
            val state = generateRandomState()

            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 180_000
                val port = server.localPort
                val redirectUri = "http://127.0.0.1:$port/callback"
                val clientId = registerOAuthClient(meta.registrationEndpoint, redirectUri)

                val authUrl = buildString {
                    append(meta.authorizationEndpoint)
                    append(if (meta.authorizationEndpoint.contains('?')) '&' else '?')
                    append("response_type=code")
                    append("&client_id=").append(urlEnc(clientId))
                    append("&redirect_uri=").append(urlEnc(redirectUri))
                    append("&scope=").append(urlEnc(meta.scope))
                    append("&state=").append(urlEnc(state))
                    append("&code_challenge=").append(urlEnc(challenge))
                    append("&code_challenge_method=S256")
                    append("&resource=").append(urlEnc(endpoint))
                }

                withContext(Dispatchers.Main) {
                    onLaunchAuthUrl(authUrl)
                }

                var authCode = ""
                var callbackError = ""
                val deadline = System.currentTimeMillis() + 180_000L
                while (System.currentTimeMillis() < deadline && authCode.isBlank() && callbackError.isBlank()) {
                    val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1000)
                    server.soTimeout = remaining
                    val socket = try {
                        server.accept()
                    } catch (_: SocketTimeoutException) {
                        throw IllegalStateException("等待 Linko 浏览器授权超时（3 分钟），请重试")
                    }
                    socket.use { s ->
                        s.soTimeout = 10_000
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine()
                            if (h.isNullOrEmpty()) break
                        }
                        val pathAndQuery = requestLine.split(" ").getOrNull(1).orEmpty()
                        if (!pathAndQuery.startsWith("/callback")) {
                            writeLoopbackHtml(s, 404, "Not Found", "无效的回调路径")
                            return@use
                        }
                        val params = parseQueryParams(pathAndQuery.substringAfter('?', ""))
                        val retState = params["state"].orEmpty()
                        val err = params["error"].orEmpty()
                        val errDesc = params["error_description"].orEmpty()
                        val code = params["code"].orEmpty()
                        when {
                            err.isNotBlank() -> {
                                callbackError = if (errDesc.isNotBlank()) "$err: $errDesc" else err
                                writeLoopbackHtml(s, 200, "授权已取消", "Linko 授权未完成（$callbackError），可返回「想记」重试。")
                            }
                            retState != state -> {
                                callbackError = "state 校验不匹配"
                                writeLoopbackHtml(s, 400, "校验失败", "安全校验失败，请返回「想记」重新发起授权。")
                            }
                            code.isNotBlank() -> {
                                authCode = code
                                writeLoopbackHtml(s, 200, "Linko 授权成功", "已完成 Linko 账号授权，请返回「想记」App 继续使用。")
                            }
                            else -> {
                                callbackError = "未收到授权码 code"
                                writeLoopbackHtml(s, 400, "授权失败", "未收到授权码，请返回「想记」重试。")
                            }
                        }
                    }
                }

                if (callbackError.isNotBlank()) {
                    throw IllegalStateException("Linko 授权失败：$callbackError")
                }
                if (authCode.isBlank()) {
                    throw IllegalStateException("未收到 Linko 授权回调，请重试")
                }

                // 用 code + code_verifier 换取 access_token / refresh_token
                val form = buildString {
                    append("grant_type=authorization_code")
                    append("&code=").append(urlEnc(authCode))
                    append("&redirect_uri=").append(urlEnc(redirectUri))
                    append("&client_id=").append(urlEnc(clientId))
                    append("&code_verifier=").append(urlEnc(verifier))
                    append("&resource=").append(urlEnc(endpoint))
                }
                val tokenResp = httpPostForm(meta.tokenEndpoint, form)
                val accessToken = tokenResp.optString("access_token").trim()
                val refreshToken = tokenResp.optString("refresh_token").trim()
                val expiresIn = tokenResp.optLong("expires_in", 3600L).coerceAtLeast(60L)
                require(accessToken.isNotBlank()) { "Linko 未返回 access_token" }

                val expiresAt = System.currentTimeMillis() + expiresIn * 1000L
                val session = openSession(endpoint, accessToken)
                val spaces = fetchSpaces(session)
                val prev = LinkoConfigStore.load(context)
                LinkoConfigStore.save(
                    context,
                    prev.copy(
                        mcpEndpoint = endpoint,
                        accessToken = accessToken,
                        refreshToken = refreshToken.ifBlank { prev.refreshToken },
                        tokenExpiresAt = expiresAt,
                        clientId = clientId,
                        tokenEndpoint = meta.tokenEndpoint,
                        cachedSpaces = spaces,
                    ),
                )
                spaces
            }
        }
    }

    private fun refreshTokenIfNeeded(context: Context, cfg: LinkoConfig, force: Boolean = false): LinkoConfig {
        val now = System.currentTimeMillis()
        val nearExpiry = cfg.tokenExpiresAt > 0L && now >= cfg.tokenExpiresAt - 60_000L
        if (!force && cfg.accessToken.isNotBlank() && !nearExpiry) return cfg
        if (cfg.refreshToken.isBlank() || cfg.clientId.isBlank()) {
            if (cfg.accessToken.isNotBlank() && !force) return cfg
            throw IllegalStateException("Linko 登录已过期，请在「设置 → 生态互联 → Linko」重新点击「浏览器一键授权登录」")
        }
        val tokenEp = cfg.tokenEndpoint.ifBlank { LinkoConfig.DEFAULT_TOKEN_ENDPOINT }
        val form = buildString {
            append("grant_type=refresh_token")
            append("&refresh_token=").append(urlEnc(cfg.refreshToken))
            append("&client_id=").append(urlEnc(cfg.clientId))
            append("&resource=").append(urlEnc(cfg.resolvedEndpoint()))
        }
        val resp = httpPostForm(tokenEp, form)
        val newAccess = resp.optString("access_token").trim()
        if (newAccess.isBlank()) {
            throw IllegalStateException("Linko 刷新令牌失败，请重新授权登录")
        }
        val newRefresh = resp.optString("refresh_token").trim().ifBlank { cfg.refreshToken }
        val expiresIn = resp.optLong("expires_in", 3600L).coerceAtLeast(60L)
        val updated = cfg.copy(
            accessToken = newAccess,
            refreshToken = newRefresh,
            tokenExpiresAt = System.currentTimeMillis() + expiresIn * 1000L,
        )
        LinkoConfigStore.save(context, updated)
        return updated
    }

    private fun openAuthorizedSession(context: Context): McpSession {
        val initialCfg = LinkoConfigStore.load(context)
        require(initialCfg.isConfigured()) { "请先在「设置 → 生态互联 → Linko」完成浏览器授权登录或配置 Access Token" }
        val cfg = refreshTokenIfNeeded(context, initialCfg, force = false)
        return try {
            openSession(cfg.resolvedEndpoint(), cfg.accessToken)
        } catch (e: Throwable) {
            if (e.message?.contains("401") == true && cfg.refreshToken.isNotBlank()) {
                val refreshed = refreshTokenIfNeeded(context, cfg, force = true)
                openSession(refreshed.resolvedEndpoint(), refreshed.accessToken)
            } else {
                throw e
            }
        }
    }

    // ==================== 2. Streamable HTTP MCP 协议层 ====================

    private fun openSession(endpoint: String, token: String): McpSession {
        val session = McpSession(endpoint = normalizeEndpoint(endpoint), token = normalizeToken(token))
        val initParams = JSONObject()
            .put("protocolVersion", "2025-03-26")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "wantnote-android").put("version", "0.44.1"))
        rpcRequest(session, "initialize", initParams, expectResponse = true)
        runCatching { rpcRequest(session, "notifications/initialized", JSONObject(), expectResponse = false) }
        val toolsResp = rpcRequest(session, "tools/list", JSONObject(), expectResponse = true)
        val toolMap = LinkedHashMap<String, LinkoMcpTool>()
        val toolsArr = toolsResp?.optJSONArray("tools")
        if (toolsArr != null) {
            for (i in 0 until toolsArr.length()) {
                val t = toolsArr.optJSONObject(i) ?: continue
                val name = t.optString("name").trim()
                if (name.isBlank()) continue
                val schema = t.optJSONObject("inputSchema")
                val props = LinkedHashSet<String>()
                schema?.optJSONObject("properties")?.keys()?.forEachRemaining { props += it }
                val reqs = LinkedHashSet<String>()
                schema?.optJSONArray("required")?.let { rArr ->
                    for (j in 0 until rArr.length()) {
                        val rk = rArr.optString(j).trim()
                        if (rk.isNotBlank()) reqs += rk
                    }
                }
                toolMap[name] = LinkoMcpTool(
                    name = name,
                    description = t.optString("description").trim(),
                    propertyKeys = props,
                    requiredKeys = reqs,
                    inputSchema = schema,
                )
            }
        }
        session.tools = toolMap
        return session
    }

    private fun rpcRequest(
        session: McpSession,
        method: String,
        params: JSONObject,
        expectResponse: Boolean = true,
    ): JSONObject? {
        val reqObj = JSONObject().apply {
            put("jsonrpc", "2.0")
            if (expectResponse) put("id", rpcCounter.getAndIncrement())
            put("method", method)
            put("params", params)
        }
        val conn = (URL(session.endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", JSON_MIME)
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("Authorization", "Bearer ${session.token}")
            setRequestProperty("User-Agent", "WantNote-Android/0.44.1")
            session.sessionId?.takeIf { it.isNotBlank() }?.let {
                setRequestProperty("Mcp-Session-Id", it)
            }
        }
        return try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { w ->
                w.write(reqObj.toString())
            }
            val code = conn.responseCode
            conn.getHeaderField("Mcp-Session-Id")?.trim()?.takeIf { it.isNotBlank() }?.let {
                session.sessionId = it
            }
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val rawBody = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code == 401 || code == 403) {
                throw IllegalStateException("Linko 鉴权失败（HTTP $code）：授权令牌无效或已过期，请重新登录")
            }
            if (code !in 200..299) {
                throw IllegalStateException("Linko MCP 请求失败（HTTP $code）：${rawBody.take(200)}")
            }
            if (!expectResponse || rawBody.isBlank()) return null
            val jsonObj = parseMcpResponseBody(rawBody)
                ?: throw IllegalStateException("Linko MCP 返回了无法解析的响应格式")
            jsonObj.optJSONObject("error")?.let { err ->
                val msg = err.optString("message").ifBlank { err.toString() }
                throw IllegalStateException("Linko MCP 返回错误：$msg")
            }
            jsonObj.optJSONObject("result") ?: jsonObj
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseMcpResponseBody(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return runCatching { JSONObject(trimmed) }.getOrNull()
        }
        var lastValid: JSONObject? = null
        trimmed.lines().forEach { line ->
            val l = line.trim()
            if (l.startsWith("data:")) {
                val data = l.removePrefix("data:").trim()
                if (data.startsWith("{")) {
                    runCatching { JSONObject(data) }.getOrNull()?.let { obj ->
                        lastValid = obj
                    }
                }
            }
        }
        return lastValid
    }

    private fun callTool(session: McpSession, toolName: String, arguments: JSONObject = JSONObject()): JSONObject {
        val params = JSONObject()
            .put("name", toolName)
            .put("arguments", arguments)
        val result = rpcRequest(session, "tools/call", params, expectResponse = true) ?: return JSONObject()
        if (result.optBoolean("isError", false)) {
            val errText = extractToolText(result).ifBlank { "Linko 工具 $toolName 调用失败" }
            throw IllegalStateException(errText)
        }
        return unwrapToolPayload(result)
    }

    internal fun extractToolText(result: JSONObject): String {
        val contentArr = result.optJSONArray("content") ?: return result.optString("text")
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val item = contentArr.optJSONObject(i) ?: continue
            val t = item.optString("text")
            if (t.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(t)
            }
        }
        return sb.toString().trim()
    }

    internal fun unwrapToolPayload(result: JSONObject): JSONObject {
        result.optJSONObject("structuredContent")?.let { return it }
        val text = extractToolText(result)
        if (text.startsWith("{")) {
            runCatching { JSONObject(text) }.getOrNull()?.let { return it }
        }
        if (text.startsWith("[")) {
            runCatching { JSONArray(text) }.getOrNull()?.let { arr ->
                return JSONObject().put("items", arr)
            }
        }
        return JSONObject().put("rawText", text)
    }

    // ==================== 3. 连接验证与主题/标签发现 ====================

    suspend fun verifyAndFetchSpaces(
        context: Context,
        rawEndpoint: String = LinkoConfig.DEFAULT_MCP_ENDPOINT,
        rawToken: String = "",
    ): Result<List<LinkoSpaceItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val prev = LinkoConfigStore.load(context)
            val endpoint = normalizeEndpoint(rawEndpoint.ifBlank { prev.mcpEndpoint })
            val suppliedToken = normalizeToken(rawToken)
            val session = if (suppliedToken.isNotBlank()) {
                openSession(endpoint, suppliedToken)
            } else {
                val refreshed = refreshTokenIfNeeded(context, prev.copy(mcpEndpoint = endpoint), force = false)
                openSession(endpoint, refreshed.accessToken)
            }
            val spaces = fetchSpaces(session)
            val latest = LinkoConfigStore.load(context)
            LinkoConfigStore.save(
                context,
                latest.copy(
                    mcpEndpoint = endpoint,
                    accessToken = suppliedToken.ifBlank { latest.accessToken },
                    cachedSpaces = spaces,
                ),
            )
            spaces
        }
    }

    private fun JSONObject.optSafeString(key: String): String {
        if (!has(key) || isNull(key)) return ""
        val v = opt(key) ?: return ""
        if (v === JSONObject.NULL) return ""
        val s = v.toString().trim()
        return if (s.equals("null", ignoreCase = true)) "" else s
    }

    private fun buildDefaultReadArgs(tool: LinkoMcpTool): JSONObject {
        val args = JSONObject()
        val props = tool.inputSchema?.optJSONObject("properties")
        for (rk in tool.requiredKeys) {
            val ps = props?.optJSONObject(rk)
            val enumArr = ps?.optJSONArray("enum")
            when {
                enumArr != null && enumArr.length() > 0 -> {
                    var chosen = enumArr.optString(0)
                    for (i in 0 until enumArr.length()) {
                        val candidate = enumArr.optString(i)
                        if (candidate.equals("all", ignoreCase = true) || candidate.equals("both", ignoreCase = true)) {
                            chosen = candidate
                            break
                        }
                    }
                    args.put(rk, chosen)
                }
                ps?.optString("type") == "integer" || ps?.optString("type") == "number" -> args.put(rk, 100)
                ps?.optString("type") == "boolean" -> args.put(rk, false)
                else -> args.put(rk, "")
            }
        }
        if ("limit" in tool.propertyKeys && !args.has("limit")) args.put("limit", 100)
        if ("page_size" in tool.propertyKeys && !args.has("page_size")) args.put("page_size", 100)
        return args
    }

    /**
     * 0.44.1：全面增强 Linko 标签与主题发现：
     * 1. 排除写操作工具（create/add/edit/delete/update/move/set），枚举调用所有只读标签/主题工具（兼容单工具与拆分 list_tags + list_topics）；
     * 2. 兼容多层嵌套 JSON、{items} 包装以及 Markdown 标题/编号/逗号分隔文本响应；
     * 3. 若专用工具仍为空，自动从用户笔记列表聚合所有 topic 与 tags，确保授权后稳定展示。
     */
    private fun fetchSpaces(session: McpSession): List<LinkoSpaceItem> {
        val merged = LinkedHashMap<String, LinkoSpaceItem>()
        val writeKeywords = listOf("create", "add", "edit", "update", "delete", "remove", "move", "assign", "set", "rename", "merge", "save", "restore", "trash")

        val readSpaceTools = session.tools.values.filter { tool ->
            val n = tool.name.lowercase()
            val d = tool.description.lowercase()
            val isWrite = writeKeywords.any { kw ->
                n.startsWith("${kw}_") || n.contains("_${kw}_") || n.endsWith("_$kw") || n == kw
            }
            if (isWrite) return@filter false
            val matchesName = n.contains("tag") || n.contains("topic") || n.contains("taxonomy") ||
                n.contains("categor") || n.contains("overview") || n.contains("library")
            val matchesDesc = (d.contains("tag") || d.contains("topic")) &&
                (n.startsWith("list") || n.startsWith("get") || n.startsWith("show") || n.startsWith("browse")) &&
                !n.contains("note")
            matchesName || matchesDesc
        }.sortedByDescending { tool ->
            val n = tool.name.lowercase()
            when {
                n == "list_tags_and_topics" || n == "get_tags_and_topics" -> 100
                n.contains("tag") && n.contains("topic") -> 95
                n == "list_topics" || n == "get_topics" || n == "list_tags" || n == "get_tags" -> 90
                n.contains("topic") || n.contains("tag") -> 80
                else -> 60
            }
        }

        for (tool in readSpaceTools) {
            val n = tool.name.lowercase()
            val defaultKind = when {
                n.contains("tag") && !n.contains("topic") -> "tag"
                else -> "topic"
            }
            val args = buildDefaultReadArgs(tool)
            val payload = runCatching { callTool(session, tool.name, args) }.getOrNull() ?: continue
            parseSpacesFromPayload(payload, defaultKind = defaultKind).forEach { item ->
                merged.putIfAbsent(item.id, item)
            }
        }

        // 兜底：若专用标签/主题工具未返回结果，尝试从最近笔记中自动聚合全部主题与标签
        if (merged.isEmpty()) {
            val notes = runCatching { fetchRemoteNotes(session, ALL_TOPICS_SENTINEL) }.getOrDefault(emptyList())
            for (note in notes) {
                val t = note.topic.trim()
                if (t.isNotBlank()) {
                    val id = "topic:$t"
                    merged.putIfAbsent(id, LinkoSpaceItem(id = id, name = t, kind = "topic"))
                }
                for (tag in note.tags) {
                    val clean = tag.trim().removePrefix("#")
                    if (clean.isNotBlank()) {
                        val id = "tag:$clean"
                        merged.putIfAbsent(id, LinkoSpaceItem(id = id, name = clean, kind = "tag"))
                    }
                }
            }
        }

        return merged.values.toList()
    }

    internal fun parseSpacesFromPayload(payload: JSONObject, defaultKind: String = "topic"): List<LinkoSpaceItem> {
        val out = LinkedHashMap<String, LinkoSpaceItem>()

        fun cleanName(raw: String): String = raw
            .trim()
            .removePrefix("#")
            .removePrefix("**").removeSuffix("**")
            .removePrefix("`").removeSuffix("`")
            .replace(Regex("""\s*[(\（]\s*\d+[^)\）]*[)\）]\s*$"""), "")
            .replace(Regex("""\s*[·•—-]\s*\d+\s*(?:notes?|items?|条|篇).*$""", RegexOption.IGNORE_CASE), "")
            .trim()

        fun addItem(nameRaw: String, kind: String, rawId: String = "") {
            val name = cleanName(nameRaw)
            if (name.isBlank() || name.equals("null", ignoreCase = true) || name.equals("none", ignoreCase = true)) return
            val id = if (rawId.isNotBlank()) "$kind:$rawId|$name" else "$kind:$name"
            out.putIfAbsent(id, LinkoSpaceItem(id = id, name = name, kind = kind))
        }

        fun addFromAny(node: Any?, kind: String) {
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        when (val elem = node.opt(i)) {
                            is String -> addItem(elem, kind)
                            is JSONObject -> {
                                val name = elem.optSafeString("name")
                                    .ifBlank { elem.optSafeString("title") }
                                    .ifBlank { elem.optSafeString("label") }
                                    .ifBlank { elem.optSafeString("tag") }
                                    .ifBlank { elem.optSafeString("topic") }
                                    .ifBlank { elem.optSafeString("slug") }
                                val rawId = elem.optSafeString("id")
                                    .ifBlank { elem.optSafeString("topic_id") }
                                    .ifBlank { elem.optSafeString("tag_id") }
                                addItem(name, kind, rawId)
                            }
                        }
                    }
                }
                is JSONObject -> {
                    val innerArr = node.optJSONArray("items")
                        ?: node.optJSONArray("list")
                        ?: node.optJSONArray("results")
                        ?: node.optJSONArray("data")
                    if (innerArr != null) {
                        addFromAny(innerArr, kind)
                    } else {
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (k != "total" && k != "count" && k != "has_more") addItem(k, kind)
                        }
                    }
                }
            }
        }

        fun inspectObj(obj: JSONObject?) {
            if (obj == null) return
            listOf("topics", "topic_list", "topicList", "categories").forEach { k ->
                if (obj.has(k)) addFromAny(obj.opt(k), "topic")
            }
            listOf("tags", "tag_list", "tagList", "labels").forEach { k ->
                if (obj.has(k)) addFromAny(obj.opt(k), "tag")
            }
            listOf("data", "result", "taxonomy", "library", "summary").forEach { nested ->
                obj.optJSONObject(nested)?.let { inspectObj(it) }
            }
        }

        inspectObj(payload)

        if (out.isEmpty()) {
            listOf("items", "results", "list", "data").forEach { k ->
                payload.optJSONArray(k)?.let { addFromAny(it, defaultKind) }
            }
        }

        val raw = payload.optSafeString("rawText")
            .ifBlank { payload.optSafeString("text") }
            .ifBlank { payload.optSafeString("markdown") }
            .ifBlank { payload.optSafeString("content") }
        if (out.isEmpty() && raw.isNotBlank()) {
            var currentKind = defaultKind
            val numberedRegex = Regex("""^\d+[.)、]\s+(.+)$""")
            raw.lines().forEach { line ->
                val l = line.trim()
                if (l.isBlank()) return@forEach
                val low = l.lowercase()
                val headerClean = low.trimStart('#', '*', ' ', '-', '•').trimEnd('*', ':', '：', ' ')
                when {
                    (headerClean.startsWith("tag") || headerClean.startsWith("标签")) &&
                        !l.startsWith("- ") && !l.startsWith("* ") -> {
                        currentKind = "tag"
                        val inline = l.substringAfter(':', l.substringAfter('：', "")).trim()
                        if (inline.isNotBlank() && !inline.startsWith("(") && !inline.startsWith("（")) {
                            inline.split(',', '，', '、', ';', '；').forEach { tok -> addItem(tok, "tag") }
                        }
                    }
                    (headerClean.startsWith("topic") || headerClean.startsWith("主题")) &&
                        !l.startsWith("- ") && !l.startsWith("* ") -> {
                        currentKind = "topic"
                        val inline = l.substringAfter(':', l.substringAfter('：', "")).trim()
                        if (inline.isNotBlank() && !inline.startsWith("(") && !inline.startsWith("（")) {
                            inline.split(',', '，', '、', ';', '；').forEach { tok -> addItem(tok, "topic") }
                        }
                    }
                    l.startsWith("- ") || l.startsWith("* ") || l.startsWith("• ") -> {
                        addItem(l.substring(2), currentKind)
                    }
                    numberedRegex.matches(l) -> {
                        val m = numberedRegex.matchEntire(l)!!
                        addItem(m.groupValues[1], currentKind)
                    }
                    l.startsWith("#") && !l.startsWith("##") && !l.contains(' ') -> {
                        addItem(l, "tag")
                    }
                }
            }
        }
        return out.values.toList()
    }

    private fun parseSpaceFilter(spaceId: String): Pair<String, String>? {
        val norm = normalizeSpaceKey(spaceId)
        if (norm == ALL_TOPICS_SENTINEL) return null
        val kind = norm.substringBefore(':', "topic")
        val rest = norm.substringAfter(':', norm)
        val name = rest.substringAfter('|', rest).trim()
        if (name.isBlank()) return null
        return kind to name
    }

    // ==================== 4. 拉取与推送核心逻辑 ====================

    private fun fetchRemoteNotes(session: McpSession, spaceId: String): List<LinkoRemoteNote> {
        val searchTool = session.tools["search_notes"]
            ?: session.tools.values.firstOrNull {
                val n = it.name.lowercase()
                (n.contains("search") || n.contains("list")) && n.contains("note")
            }
            ?: session.tools["search"]
            ?: return emptyList()

        val getNoteTool = session.tools["get_note"]
            ?: session.tools.values.firstOrNull {
                val n = it.name.lowercase()
                n == "get_note" || (n.contains("get") && n.contains("note"))
            }
            ?: session.tools["fetch"]

        val spaceFilter = parseSpaceFilter(spaceId)
        val args = JSONObject()
        val props = searchTool.propertyKeys
        if ("query" in props) {
            args.put("query", spaceFilter?.second.orEmpty())
        } else if ("q" in props) {
            args.put("q", spaceFilter?.second.orEmpty())
        }
        if (spaceFilter != null) {
            val (kind, name) = spaceFilter
            when {
                kind == "tag" && "tag" in props -> args.put("tag", name)
                kind == "tag" && "tags" in props -> args.put("tags", JSONArray().put(name))
                kind == "topic" && "topic" in props -> args.put("topic", name)
                kind == "topic" && "topics" in props -> args.put("topics", JSONArray().put(name))
            }
        }
        if ("limit" in props) args.put("limit", 50)
        if ("page_size" in props) args.put("page_size", 50)

        val payload = runCatching { callTool(session, searchTool.name, args) }.getOrElse {
            // 若带过滤或空 query 被拒，尝试仅传必填字段
            val minimal = JSONObject()
            searchTool.requiredKeys.forEach { rk ->
                if (rk == "query" || rk == "q") minimal.put(rk, spaceFilter?.second ?: " ")
            }
            callTool(session, searchTool.name, minimal)
        }

        val summaries = parseNotesFromPayload(payload)
        val hydrated = mutableListOf<LinkoRemoteNote>()
        for (item in summaries) {
            if (item.content.isNotBlank() || getNoteTool == null) {
                hydrated += item
                continue
            }
            val detailArgs = JSONObject()
            when {
                "note_id" in getNoteTool.propertyKeys -> detailArgs.put("note_id", item.id)
                "id" in getNoteTool.propertyKeys -> detailArgs.put("id", item.id)
                "noteId" in getNoteTool.propertyKeys -> detailArgs.put("noteId", item.id)
                else -> detailArgs.put("id", item.id)
            }
            val detailPayload = runCatching { callTool(session, getNoteTool.name, detailArgs) }.getOrNull()
            val detailNote = detailPayload?.let { parseSingleNote(it, fallback = item) } ?: item
            hydrated += detailNote
        }
        return hydrated
    }

    internal fun parseNotesFromPayload(payload: JSONObject): List<LinkoRemoteNote> {
        val out = LinkedHashMap<String, LinkoRemoteNote>()
        val arrays = listOfNotNull(
            payload.optJSONArray("notes"),
            payload.optJSONArray("results"),
            payload.optJSONArray("items"),
            payload.optJSONArray("data"),
            payload.optJSONObject("data")?.optJSONArray("notes"),
            payload.optJSONObject("data")?.optJSONArray("results"),
            payload.optJSONObject("data")?.optJSONArray("items"),
        )
        arrays.forEach { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val note = parseSingleNote(obj) ?: continue
                out.putIfAbsent(note.id, note)
            }
        }
        return out.values.toList()
    }

    internal fun parseSingleNote(obj: JSONObject, fallback: LinkoRemoteNote? = null): LinkoRemoteNote? {
        val target = obj.optJSONObject("note") ?: obj.optJSONObject("data") ?: obj
        val id = target.optString("id")
            .ifBlank { target.optString("note_id") }
            .ifBlank { target.optString("noteId") }
            .ifBlank { fallback?.id.orEmpty() }
            .trim()
        if (id.isBlank()) return null
        val title = target.optString("title")
            .ifBlank { target.optString("name") }
            .ifBlank { fallback?.title.orEmpty() }
            .trim()
        val content = target.optString("content")
            .ifBlank { target.optString("body") }
            .ifBlank { target.optString("markdown") }
            .ifBlank { target.optString("text") }
            .ifBlank { target.optString("snippet") }
            .ifBlank { obj.optString("rawText") }
            .ifBlank { fallback?.content.orEmpty() }
            .trim()
        val tags = mutableListOf<String>()
        target.optJSONArray("tags")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = when (val elem = arr.opt(i)) {
                    is String -> elem.trim().removePrefix("#")
                    is JSONObject -> elem.optString("name").ifBlank { elem.optString("tag") }.trim().removePrefix("#")
                    else -> ""
                }
                if (t.isNotBlank()) tags += t
            }
        }
        val topicFromObj = target.optJSONObject("topic")?.let { tObj ->
            tObj.optSafeString("name").ifBlank { tObj.optSafeString("title") }
        }.orEmpty()
        val topicFromArr = target.optJSONArray("topics")?.let { tArr ->
            if (tArr.length() > 0) {
                when (val first = tArr.opt(0)) {
                    is String -> first.trim()
                    is JSONObject -> first.optSafeString("name").ifBlank { first.optSafeString("title") }
                    else -> ""
                }
            } else ""
        }.orEmpty()
        val topicFromStr = if (target.optJSONObject("topic") == null) target.optSafeString("topic") else ""
        val topic = topicFromObj
            .ifBlank { topicFromStr }
            .ifBlank { topicFromArr }
            .ifBlank { fallback?.topic.orEmpty() }
            .trim()
        val updatedMs = target.optLong("updated_at_ms", 0L)
            .takeIf { it > 0L }
            ?: parseIsoTimeMs(target.optString("updated_at").ifBlank { target.optString("updatedAt") })
            ?: fallback?.updatedAtMs
            ?: 0L
        return LinkoRemoteNote(
            id = id,
            title = title,
            content = content,
            tags = if (tags.isNotEmpty()) tags.distinct() else fallback?.tags.orEmpty(),
            topic = topic,
            updatedAtMs = updatedMs,
        )
    }

    private fun pushNoteToLinko(
        session: McpSession,
        spaceId: String,
        title: String,
        markdown: String,
        tags: List<String>,
        existingRemoteId: String? = null,
    ): String {
        val cleanTitle = title.trim().ifBlank { "想记笔记" }
        val spaceFilter = parseSpaceFilter(spaceId)
        val mergedTags = buildList {
            addAll(tags.map { it.trim().removePrefix("#") }.filter { it.isNotBlank() })
            if (spaceFilter?.first == "tag") add(spaceFilter.second)
        }.distinct()
        val topicName = if (spaceFilter?.first == "topic") spaceFilter.second else ""

        if (!existingRemoteId.isNullOrBlank()) {
            val editTool = session.tools["edit_note"]
                ?: session.tools.values.firstOrNull {
                    val n = it.name.lowercase()
                    (n.contains("edit") || n.contains("update")) && n.contains("note")
                }
            if (editTool != null) {
                val args = buildNoteWriteArgs(editTool, existingRemoteId, cleanTitle, markdown, mergedTags, topicName)
                val ok = runCatching { callTool(session, editTool.name, args) }.isSuccess
                if (ok) return existingRemoteId
            }
        }

        val createTool = session.tools["create_note"]
            ?: session.tools.values.firstOrNull {
                val n = it.name.lowercase()
                (n.contains("create") || n.contains("add")) && n.contains("note")
            }
            ?: throw IllegalStateException("Linko MCP 未暴露 create_note 工具，请确认账号授权包含写入权限")

        val args = buildNoteWriteArgs(createTool, null, cleanTitle, markdown, mergedTags, topicName)
        val resp = callTool(session, createTool.name, args)
        val createdId = extractNoteIdFromResponse(resp)
        return createdId.ifBlank { "linko_${System.currentTimeMillis()}" }
    }

    internal fun buildNoteWriteArgs(
        tool: LinkoMcpTool,
        noteId: String?,
        title: String,
        markdown: String,
        tags: List<String>,
        topic: String,
    ): JSONObject {
        val args = JSONObject()
        val props = tool.propertyKeys
        val propSchemas = tool.inputSchema?.optJSONObject("properties")

        if (!noteId.isNullOrBlank()) {
            when {
                "note_id" in props -> args.put("note_id", noteId)
                "noteId" in props -> args.put("noteId", noteId)
                "id" in props -> args.put("id", noteId)
                else -> args.put("id", noteId)
            }
        }

        when {
            "title" in props -> args.put("title", title)
            "name" in props -> args.put("name", title)
            props.isEmpty() -> args.put("title", title)
        }

        val contentKey = listOf("content", "body", "markdown", "text").firstOrNull { it in props } ?: "content"
        args.put(contentKey, markdown)

        if (tags.isNotEmpty()) {
            val tagKey = listOf("tags", "tag_names", "tagNames").firstOrNull { it in props }
            if (tagKey != null) {
                val tType = propSchemas?.optJSONObject(tagKey)?.optString("type").orEmpty()
                if (tType.equals("string", ignoreCase = true)) {
                    args.put(tagKey, tags.joinToString(","))
                } else {
                    args.put(tagKey, JSONArray(tags))
                }
            }
        }

        if (topic.isNotBlank()) {
            val topicKey = listOf("topic", "topic_name", "topicName").firstOrNull { it in props }
            if (topicKey != null) {
                args.put(topicKey, topic)
            }
        }
        return args
    }

    internal fun extractNoteIdFromResponse(resp: JSONObject): String {
        val direct = resp.optString("id")
            .ifBlank { resp.optString("note_id") }
            .ifBlank { resp.optString("noteId") }
            .trim()
        if (direct.isNotBlank()) return direct
        listOf("note", "data", "result").forEach { key ->
            resp.optJSONObject(key)?.let { sub ->
                val subId = sub.optString("id")
                    .ifBlank { sub.optString("note_id") }
                    .ifBlank { sub.optString("noteId") }
                    .trim()
                if (subId.isNotBlank()) return subId
            }
        }
        val raw = resp.optString("rawText").trim()
        val idMatch = Regex("""(?:id|note_id|noteId)["'\s:=]+([A-Za-z0-9_-]{6,64})""").find(raw)
        return idMatch?.groupValues?.getOrNull(1).orEmpty()
    }

    // ==================== 5. 手动单向拉取 / 规则同步 / 单笔记发送 ====================

    suspend fun manualPull(
        context: Context,
        repository: NoteRepository,
        spaceId: String,
        spaceName: String,
        targetBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "linko_manual_pull_${System.currentTimeMillis()}",
            name = "手动拉取 Linko",
            remoteSpaceId = normalizeSpaceKey(spaceId),
            remoteSpaceName = spaceName.ifBlank { "全部笔记（默认）" },
            localBoxName = targetBoxName.trim().ifBlank { "Linko" },
            direction = ExternalSyncDirection.PULL,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    suspend fun sendSingleNote(
        context: Context,
        repository: NoteRepository,
        note: Note,
        spaceId: String,
        spaceName: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val session = openAuthorizedSession(context)
            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val rawMd = SyncImageResolver.prepareMarkdownForRemotePush(context, repository.loadContent(note).ifBlank { note.body }).first
            val tags = extractNoteTags(repository, note.id)
            pushNoteToLinko(session, spaceId, title, rawMd, tags, existingRemoteId = null)
            val targetLabel = spaceName.trim().takeIf { it.isNotBlank() && !it.contains("全部笔记") }
            if (targetLabel != null) {
                "已发送到 Linko「$targetLabel」：《$title》"
            } else {
                "已发送到 Linko：《$title》"
            }
        }
    }

    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val session = openAuthorizedSession(context)
            val cfg = LinkoConfigStore.load(context)
            val normSpace = normalizeSpaceKey(rule.remoteSpaceId)

            val targetBoxName = rule.localBoxName.trim().ifBlank { "Linko" }
            val box = repository.getBoxByName(targetBoxName)
                ?: repository.createBox(targetBoxName)
                ?: repository.ensureDefaultBox()
            val cleanTagFilter = rule.tagFilter.trim().removePrefix("#")

            val allLocalNotes = repository.getAllNotes().filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val mappingByRemote = cfg.mappings.associateBy { it.remoteId }.toMutableMap()
            val mappingByLocal = cfg.mappings.associateBy { it.localNoteId }.toMutableMap()
            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // A. 拉取阶段（PULL / BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.15f, "正在从 Linko 拉取笔记…")
                val remoteNotes = fetchRemoteNotes(session, normSpace)
                val total = remoteNotes.size.coerceAtLeast(1)
                remoteNotes.forEachIndexed { idx, rn ->
                    onProgress(0.15f + 0.4f * ((idx + 1).toFloat() / total), "拉取 Linko (${idx + 1}/${remoteNotes.size})：${rn.title.ifBlank { rn.id }}")
                    val title = rn.title.ifBlank { "Linko 笔记" }
                    val fullBody = buildLocalMarkdownFromRemote(rn)
                    if (fullBody.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    if (cleanTagFilter.isNotBlank() &&
                        rn.tags.none { it.equals(cleanTagFilter, ignoreCase = true) } &&
                        !fullBody.contains("#$cleanTagFilter", ignoreCase = true)
                    ) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val remoteHash = sha256("$title\n$fullBody")
                    val existingMap = mappingByRemote[rn.id]
                    val existingLocal = existingMap?.let { localById[it.localNoteId] }

                    if (existingLocal != null) {
                        if (existingMap.contentHash == remoteHash) {
                            skipped += 1
                        } else {
                            val updatedNote = repository.saveMarkdown(existingLocal.id, title, fullBody) ?: existingLocal
                            localById[existingLocal.id] = updatedNote
                            val m = existingMap.copy(
                                lastSyncedLocalUpdatedMs = updatedNote.updatedAt,
                                contentHash = remoteHash,
                            )
                            mappingByRemote[rn.id] = m
                            mappingByLocal[existingLocal.id] = m
                            pulledUpdated += 1
                        }
                    } else {
                        val dup = localIndex.findDuplicate(
                            title = title,
                            body = fullBody,
                            preferredBoxId = box.id,
                            excludeNoteIds = mappingByLocal.keys,
                        )
                        if (dup != null) {
                            val m = ExternalNoteMapping(
                                localNoteId = dup.id,
                                remoteId = rn.id,
                                remoteSpaceId = normSpace,
                                lastSyncedLocalUpdatedMs = dup.updatedAt,
                                contentHash = remoteHash,
                            )
                            mappingByRemote[rn.id] = m
                            mappingByLocal[dup.id] = m
                            skipped += 1
                        } else {
                            val created = repository.createBlank()
                            repository.assignNoteToBox(created.id, box.id)
                            val saved = repository.saveMarkdown(created.id, title, fullBody) ?: created
                            localById[saved.id] = saved
                            localIndex.register(saved, fullBody)
                            val m = ExternalNoteMapping(
                                localNoteId = saved.id,
                                remoteId = rn.id,
                                remoteSpaceId = normSpace,
                                lastSyncedLocalUpdatedMs = saved.updatedAt,
                                contentHash = remoteHash,
                            )
                            mappingByRemote[rn.id] = m
                            mappingByLocal[saved.id] = m
                            pulledNew += 1
                        }
                    }
                }
            }

            // B. 推送阶段（PUSH / BIDIRECTIONAL）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.6f, "正在推送「$targetBoxName」笔记到 Linko…")
                val boxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                    .filter { n ->
                        if (cleanTagFilter.isBlank()) true
                        else extractNoteTags(repository, n.id).any { it.equals(cleanTagFilter, ignoreCase = true) }
                    }
                val total = boxNotes.size.coerceAtLeast(1)
                boxNotes.forEachIndexed { idx, note ->
                    val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
                    onProgress(0.6f + 0.35f * ((idx + 1).toFloat() / total), "推送到 Linko (${idx + 1}/${boxNotes.size})：$title")
                    val rawMd = SyncImageResolver.prepareMarkdownForRemotePush(context, repository.loadContent(note).ifBlank { note.body }).first
                    if (rawMd.isBlank()) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val hash = sha256("$title\n$rawMd")
                    val existingMap = mappingByLocal[note.id]
                    if (existingMap != null && existingMap.contentHash == hash && existingMap.remoteSpaceId == normSpace) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val tags = extractNoteTags(repository, note.id)
                    val remoteId = pushNoteToLinko(session, normSpace, title, rawMd, tags, existingRemoteId = existingMap?.remoteId)
                    val m = ExternalNoteMapping(
                        localNoteId = note.id,
                        remoteId = remoteId,
                        remoteSpaceId = normSpace,
                        lastSyncedLocalUpdatedMs = note.updatedAt,
                        contentHash = hash,
                    )
                    mappingByRemote[remoteId] = m
                    mappingByLocal[note.id] = m
                    if (existingMap == null) pushedNew += 1 else pushedUpdated += 1
                }
            }

            onProgress(1f, "Linko 同步完成")
            val report = ExternalSyncReport(
                pulledNew = pulledNew,
                pulledUpdated = pulledUpdated,
                pushedNew = pushedNew,
                pushedUpdated = pushedUpdated,
                skipped = skipped,
            )

            val latest = LinkoConfigStore.load(context)
            val updatedRules = if (persistRuleStatus) {
                latest.rules.map { r ->
                    if (r.id == rule.id) r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = "拉取 +$pulledNew/更新 $pulledUpdated，推送 +$pushedNew/更新 $pushedUpdated") else r
                }
            } else {
                latest.rules
            }
            LinkoConfigStore.save(
                context,
                latest.copy(
                    rules = updatedRules,
                    mappings = mappingByLocal.values.toList(),
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            report
        }
    }

    // ==================== 7. 辅助工具 ====================

    private suspend fun extractNoteTags(repository: NoteRepository, noteId: String): List<String> =
        runCatching { repository.getTagsForNote(noteId).map { it.path.trim().removePrefix("#") }.filter { it.isNotBlank() } }.getOrDefault(emptyList())

    private fun buildLocalMarkdownFromRemote(rn: LinkoRemoteNote): String {
        val sb = StringBuilder()
        val cleanContent = rn.content.trim()
        if (rn.title.isNotBlank() && !cleanContent.startsWith("# ${rn.title}")) {
            sb.append("# ").append(rn.title).append("\n\n")
        }
        sb.append(cleanContent)
        val tagLine = rn.tags.map { it.trim().removePrefix("#") }.filter { it.isNotBlank() }
            .filterNot { cleanContent.contains("#$it", ignoreCase = true) }
            .joinToString(" ") { "#$it" }
        if (tagLine.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(tagLine)
        }
        return sb.toString().trim()
    }

    private fun parseIsoTimeMs(iso: String): Long? {
        val s = iso.trim()
        if (s.isBlank()) return null
        s.toLongOrNull()?.let { return if (it > 10_000_000_000L) it else it * 1000L }
        return runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun urlEnc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun parseQueryParams(query: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        query.split("&").forEach { part ->
            if (part.isBlank()) return@forEach
            val idx = part.indexOf('=')
            val k = if (idx >= 0) part.substring(0, idx) else part
            val v = if (idx >= 0) part.substring(idx + 1) else ""
            val dk = runCatching { URLDecoder.decode(k, "UTF-8") }.getOrDefault(k)
            val dv = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            if (dk.isNotBlank()) out[dk] = dv
        }
        return out
    }

    private fun writeLoopbackHtml(socket: java.net.Socket, status: Int, title: String, message: String) {
        val html = """<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title><style>body{font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;background:#f6f7f4;color:#22302a}main{max-width:420px;padding:32px 24px;background:#fff;border-radius:18px;box-shadow:0 8px 30px rgba(0,0,0,.06);text-align:center}h1{font-size:20px;margin:0 0 12px}p{font-size:14px;line-height:1.6;color:#55635d;margin:0}</style></head><body><main><h1>$title</h1><p>$message</p></main></body></html>"""
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $status OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            val os = socket.getOutputStream()
            os.write(header.toByteArray(StandardCharsets.US_ASCII))
            os.write(bytes)
            os.flush()
        }
    }

    private fun httpGetJson(url: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "WantNote-Android/0.44.1")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code: ${body.take(180)}")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(url: String, jsonBody: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", JSON_MIME)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "WantNote-Android/0.44.1")
        }
        return try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(jsonBody) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code: ${body.take(180)}")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostForm(url: String, formBody: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "WantNote-Android/0.44.1")
        }
        return try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(formBody) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream?.use { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code: ${body.take(180)}")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }
}
