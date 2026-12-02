package com.davidzhu.wantnote.sync

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SyncException(message: String) : Exception(message)

/**
 * Minimal WebDAV client.
 *
 * 0.28.0：
 * - 缓存已确认存在的目录，避免每次 PUT 前重复发 PROPFIND 触发坚果云等 WebDAV 限流 HTTP 403；
 * - 文件上传改回零拷贝流式 `asRequestBody`（不再 readBytes() 避免大视频 OOM），并携带 `Overwrite: T`；
 * - 新增 `listFileSizes(folder)`（单次 `Depth: 1` PROPFIND）供增量上传跳过远端已存在文件；
 * - 对单次偶发 403/423/429 退避重试，不再盲目发 DELETE。
 */
internal class WebDavClient(
    baseUrl: String,
    private val username: String,
    private val password: String,
) {
    private val root = normalizeBase(baseUrl)
    private val secrets = listOf(password, username).filter { it.isNotBlank() }
    private val authorization = Credentials.basic(
        username,
        password,
        StandardCharsets.UTF_8,
    )
    private val verifiedFolders = ConcurrentHashMap.newKeySet<String>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun test() {
        propfind("", depth = 0)
    }

    private fun propfindFailure(code: Int): String = when (code) {
        401 -> "无法连接 WebDAV（HTTP 401）：用户名或密码不正确。" +
            "坚果云需要使用网页端「账户信息 → 安全选项」里生成的「第三方应用密码」，而不是登录密码。"
        403 -> "无法连接 WebDAV（HTTP 403）：服务器拒绝了请求。" +
            "请检查服务器地址是否包含 /dav/（坚果云应填 https://dav.jianguoyun.com/dav/），" +
            "并确认使用的是坚果云「第三方应用密码」而不是网页登录密码。"
        404 -> "无法连接 WebDAV（HTTP 404）：地址不存在。请确认服务器地址和路径是否正确。"
        405 -> "无法连接 WebDAV（HTTP 405）：服务器不允许 PROPFIND 请求，该地址可能不是 WebDAV 目录。" +
            "请确认地址以 /dav/ 结尾。"
        501 -> "无法连接 WebDAV（HTTP 501）：服务器没有识别 PROPFIND 方法（请求未按 WebDAV 发出）。" +
            "请确认地址以 /dav/ 结尾，且服务器支持 WebDAV。"
        in 500..599 -> "无法连接 WebDAV（HTTP $code）：服务器暂时出错，请稍后重试。"
        else -> "无法连接 WebDAV（HTTP $code）"
    }

    fun ensureFolder(relative: String) {
        val parts = relative.trim('/').split('/').filter { it.isNotEmpty() }
        var acc = ""
        for (part in parts) {
            acc = if (acc.isEmpty()) part else "$acc/$part"
            if (acc in verifiedFolders) continue
            val folderPath = "$acc/"
            if (exists(folderPath) || exists(acc)) {
                verifiedFolders += acc
                continue
            }
            val code = execute(
                method = "MKCOL",
                url = join(folderPath),
                body = null,
                extraHeaders = emptyMap(),
            ).code
            if (code in 200..299 || code == 405 || code == 409) {
                verifiedFolders += acc
                continue
            }
            if ((code == 403 || code == 301 || code == 302) && (exists(folderPath) || exists(acc))) {
                verifiedFolders += acc
                continue
            }
            throw SyncException(
                when (code) {
                    401 -> "无法创建远程目录（HTTP 401）：用户名或密码不正确。"
                    403 -> "无法创建远程目录（HTTP 403）：服务器拒绝写入（$folderPath），请检查账号权限或 WebDAV 地址（坚果云需包含 /dav/）。"
                    else -> "无法创建远程目录（HTTP $code）"
                },
            )
        }
    }

    /** 0.28.0：单次 PROPFIND Depth:1 列出远端目录下已有文件名及大小，失败时安全返回空映射。 */
    fun listFileSizes(folderRelative: String): Map<String, Long> {
        val folderPath = folderRelative.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val resp = runCatching {
            execute(
                method = "PROPFIND",
                url = join(folderPath),
                body = body,
                extraHeaders = mapOf("Depth" to "1"),
            )
        }.getOrNull() ?: return emptyMap()
        if (resp.code !in 200..299) return emptyMap()

        return parsePropfindFileSizes(resp.body)
    }

    fun put(relative: String, file: File) {
        val mediaType = "application/octet-stream".toMediaType()
        putWithRetry(relative) { file.asRequestBody(mediaType) }
    }

    fun putJsonFile(relative: String, file: File) {
        val mediaType = "application/octet-stream".toMediaType()
        putWithRetry(relative, allowDeleteFallback = true) { file.asRequestBody(mediaType) }
    }

    fun putText(relative: String, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val mediaType = "application/octet-stream".toMediaType()
        putWithRetry(relative, allowDeleteFallback = true) { bytes.toRequestBody(mediaType) }
    }

    fun put(relative: String, input: InputStream, length: Long, contentType: String) {
        val mediaType = contentType.toMediaType()
        val body = object : RequestBody() {
            override fun contentType() = mediaType
            override fun contentLength(): Long = length
            override fun writeTo(sink: BufferedSink) {
                input.source().use { source -> sink.writeAll(source) }
            }
        }
        val response = execute(
            method = "PUT",
            url = join(relative),
            body = body,
            extraHeaders = mapOf("Overwrite" to "T"),
        )
        if (response.code !in 200..299) {
            throw SyncException("上传失败（HTTP ${response.code}）：$relative${suffix(response.body)}")
        }
    }

    private fun putWithRetry(
        relative: String,
        allowDeleteFallback: Boolean = false,
        bodyFactory: () -> RequestBody,
    ) {
        val parent = relative.trim('/').substringBeforeLast('/', "")
        if (parent.isNotEmpty() && parent !in verifiedFolders) {
            runCatching { ensureFolder(parent) }
        }
        val targetUrl = join(relative)
        var response = execute(
            method = "PUT",
            url = targetUrl,
            body = bodyFactory(),
            extraHeaders = mapOf("Overwrite" to "T"),
        )
        // 第 2 次重试：部分 WebDAV 代理/服务商拒绝 PUT 携带 Overwrite 头或需要重新确认父目录
        if (response.code in setOf(400, 403, 404, 405, 409, 423, 429, 503)) {
            if (parent.isNotEmpty()) {
                verifiedFolders.remove(parent)
                runCatching { ensureFolder(parent) }
            }
            runCatching { Thread.sleep(800L) }
            response = execute(
                method = "PUT",
                url = targetUrl,
                body = bodyFactory(),
                extraHeaders = emptyMap(),
            )
        }
        // 第 3 次兜底（主要针对 manifest.json 等覆盖写文件）：先 DELETE 再 PUT（兼容禁止直接覆盖的 WebDAV 服务）
        if (allowDeleteFallback && response.code in setOf(403, 405, 409, 412, 423, 429, 503)) {
            runCatching {
                execute(
                    method = "DELETE",
                    url = targetUrl,
                    body = null,
                    extraHeaders = emptyMap(),
                )
            }
            runCatching { Thread.sleep(1500L) }
            response = execute(
                method = "PUT",
                url = targetUrl,
                body = bodyFactory(),
                extraHeaders = emptyMap(),
            )
        }
        if (response.code !in 200..299) {
            val hint = if (response.code == 403) {
                "（服务器拒绝写入 $relative，请检查 WebDAV 目录写权限、地址是否指向可写子目录或是否触发服务商限流）"
            } else {
                ""
            }
            throw SyncException("上传失败（HTTP ${response.code}）$hint${suffix(response.body)}")
        }
    }

    fun getToFile(relative: String, dest: File) {
        if (!getToFileOrNull(relative, dest)) {
            throw SyncException("下载失败（HTTP 404）：远端不存在 $relative")
        }
    }

    /**
     * 0.30.4：流式下载远端文件到本地磁盘（避免大 manifest.json 整包读入 String 触发 OOM）。
     * 仅 HTTP 404 返回 false；403/429/503 自动退避重试一次。
     */
    fun getToFileOrNull(relative: String, dest: File): Boolean {
        dest.parentFile?.mkdirs()
        val request = requestBuilder("GET", join(relative), body = null).build()
        var attempt = 0
        while (true) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code == 404) return false
                    if (response.code in setOf(403, 429, 503) && attempt == 0) {
                        attempt += 1
                        runCatching { Thread.sleep(800L) }
                        return@use
                    }
                    if (response.code !in 200..299) {
                        val err = response.body?.string().orEmpty()
                        throw SyncException("下载失败（HTTP ${response.code}）${suffix(err)}")
                    }
                    val stream = response.body?.byteStream()
                        ?: throw SyncException("下载失败：服务器没有返回内容")
                    stream.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output, bufferSize = 16 * 1024) }
                    }
                    return true
                }
            } catch (error: SyncException) {
                throw error
            } catch (error: Exception) {
                throw SyncException(Redacting.message(error, secrets))
            }
        }
    }

    /** 0.30.4：仅读取远端文件前 maxBytes 字节并立即关闭流，用于轻量探测 exportedAt。 */
    fun readHeadText(relative: String, maxBytes: Int = 4096): String? {
        val request = requestBuilder("GET", join(relative), body = null).build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.code == 404) return null
                if (response.code !in 200..299) {
                    val err = response.body?.string().orEmpty()
                    throw SyncException("下载失败（HTTP ${response.code}）${suffix(err)}")
                }
                val stream = response.body?.byteStream() ?: return null
                val buf = ByteArray(maxBytes)
                var total = 0
                stream.use { input ->
                    while (total < maxBytes) {
                        val n = input.read(buf, total, maxBytes - total)
                        if (n <= 0) break
                        total += n
                    }
                }
                return String(buf, 0, total, StandardCharsets.UTF_8)
            }
        } catch (error: SyncException) {
            throw error
        } catch (error: Exception) {
            throw SyncException(Redacting.message(error, secrets))
        }
    }

    fun getText(relative: String): String {
        val text = getTextOrNull(relative)
        if (text == null) {
            throw SyncException("下载失败（HTTP 404）：远端不存在 $relative")
        }
        return text
    }

    /**
     * 0.30.3：读取远端文本文件；仅在 HTTP 404（文件确实不存在）时返回 null，
     * 对 403/429/503 偶发限流做一次退避重试，其余异常直接抛出，避免被误判为「云端为空」。
     */
    fun getTextOrNull(relative: String): String? {
        val targetUrl = join(relative)
        var response = execute(
            method = "GET",
            url = targetUrl,
            body = null,
            extraHeaders = emptyMap(),
        )
        if (response.code in setOf(403, 429, 503)) {
            runCatching { Thread.sleep(800L) }
            response = execute(
                method = "GET",
                url = targetUrl,
                body = null,
                extraHeaders = emptyMap(),
            )
        }
        if (response.code == 404) return null
        if (response.code !in 200..299) {
            throw SyncException("下载失败（HTTP ${response.code}）${suffix(response.body)}")
        }
        return response.body
    }

    /** 0.30.6：删除远端 WebDAV 文件（404 视为已删除成功，幂等）。 */
    fun deleteFile(relative: String) {
        val response = execute(
            method = "DELETE",
            url = join(relative),
            body = null,
            extraHeaders = emptyMap(),
        )
        if (response.code !in 200..299 && response.code != 404) {
            throw SyncException("删除远端文件失败（HTTP ${response.code}）：$relative${suffix(response.body)}")
        }
    }

    fun exists(relative: String): Boolean {
        return propfindCode(relative, depth = 0) in 200..299
    }

    private fun propfind(relative: String, depth: Int) {
        val code = propfindCode(relative, depth)
        if (code !in 200..299) {
            throw SyncException(propfindFailure(code))
        }
    }

    private fun propfindCode(relative: String, depth: Int): Int {
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val response = execute(
            method = "PROPFIND",
            url = join(relative),
            body = body,
            extraHeaders = mapOf("Depth" to depth.toString()),
        )
        return response.code
    }

    private data class Response(val code: Int, val body: String)

    private fun execute(
        method: String,
        url: String,
        body: RequestBody?,
        extraHeaders: Map<String, String>,
    ): Response {
        val request = requestBuilder(method, url, body).apply {
            extraHeaders.forEach { (key, value) -> header(key, value) }
        }.build()
        return try {
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                Response(response.code, text)
            }
        } catch (error: SyncException) {
            throw error
        } catch (error: Exception) {
            throw SyncException(Redacting.message(error, secrets))
        }
    }

    private fun requestBuilder(method: String, url: String, body: RequestBody?): Request.Builder {
        return Request.Builder()
            .url(url)
            .method(method, body)
            .header("Authorization", authorization)
            .header("Accept", "*/*")
            .header("User-Agent", "Mozilla/5.0 (Android; WantNote) WebDAV/1.0")
    }

    internal fun join(relative: String): String {
        val trailingSlash = relative.trim().endsWith("/")
        val rel = relative.trim().trim('/')
        val cleaned = rel.split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/") { seg -> encodePathSegment(seg) }
        if (cleaned.isEmpty()) return root
        return if (trailingSlash) "$root$cleaned/" else "$root$cleaned"
    }

    private fun encodePathSegment(segment: String): String {
        return URLEncoder.encode(segment, "UTF-8")
            .replace("+", "%20")
            .replace("%7E", "~")
    }

    private fun suffix(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("<") || trimmed.startsWith("<?xml")) return ""
        val short = Redacting.message(
            Exception(trimmed.replace("\\s+".toRegex(), " ").take(160)),
            secrets,
        )
        return if (short.isBlank()) "" else "：$short"
    }

    companion object {
        private val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\">" +
                "<d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop>" +
                "</d:propfind>"

        /** 0.29.2：解析 PROPFIND Depth:1 XML 响应中的文件名与大小映射（纯函数，便于单测）。 */
        internal fun parsePropfindFileSizes(xml: String): Map<String, Long> {
            val result = HashMap<String, Long>()
            val responseRegex = Regex("""(?is)<[^>]*:?response(?:\s[^>]*)?>(.*?)</[^>]*:?response>""")
            val hrefRegex = Regex("""(?is)<[^>]*:?href(?:\s[^>]*)?>(.*?)</[^>]*:?href>""")
            val lenRegex = Regex("""(?is)<[^>]*:?getcontentlength(?:\s[^>]*)?>(\d+)</[^>]*:?getcontentlength>""")
            responseRegex.findAll(xml).forEach { m ->
                val block = m.groupValues[1]
                val href = hrefRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty()
                if (href.isEmpty() || href.endsWith("/")) return@forEach
                val decodedName = runCatching {
                    URLDecoder.decode(href.substringAfterLast('/'), "UTF-8")
                }.getOrDefault(href.substringAfterLast('/'))
                if (decodedName.isBlank()) return@forEach
                val size = lenRegex.find(block)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                result[decodedName] = size
            }
            return result
        }

        internal fun isLocalOrPrivateHost(host: String): Boolean {
            val h = host.lowercase()
            return h == "localhost" || h == "127.0.0.1" || h == "10.0.2.2" ||
                h.startsWith("192.168.") || h.startsWith("10.")
        }

        fun normalizeBase(raw: String): String {
            var value = raw.trim()
            if (value.isEmpty()) throw SyncException("请填写 WebDAV 服务器地址")
            if (!value.contains("://")) value = "https://$value"
            if (value.startsWith("http://", ignoreCase = true)) {
                val host = runCatching { java.net.URI(value).host.orEmpty() }.getOrDefault("")
                if (!isLocalOrPrivateHost(host)) {
                    throw SyncException("为保护账号密码安全，公网 WebDAV 必须使用 https:// 地址")
                }
            }
            val schemeEnd = value.indexOf("://") + 3
            val head = value.substring(0, schemeEnd)
            var tail = value.substring(schemeEnd).replace(Regex("/{2,}"), "/")
            val segments = tail.split('/').filter { it.isNotEmpty() && it != "." }
            if (segments.any { it == ".." }) throw SyncException("服务器地址包含不支持的路径")
            tail = segments.joinToString("/")
            if (!tail.endsWith("/")) tail += "/"
            return head + tail
        }
    }
}
