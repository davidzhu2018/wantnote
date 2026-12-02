package com.davidzhu.wantnote.sync

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class S3Client(
    endpoint: String,
    private val bucket: String,
    region: String,
    private val accessKey: String,
    private val secretKey: String,
    prefix: String,
) {
    private val region = region.trim().ifBlank { "us-east-1" }
    private val prefix = prefix.trim().trim('/')
    private val endpointUrl = normalizeEndpoint(endpoint)
    private val virtualHosted = isAwsHost(endpointUrl.host)
    private val secrets = listOf(accessKey, secretKey).filter { it.isNotBlank() }

    fun objectKey(relative: String): String {
        val name = relative.trim().trimStart('/')
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    fun test() {
        // List a single key under the configured prefix; an empty bucket is still success.
        val response = signedRequest(
            method = "GET",
            key = "",
            query = listOf("list-type" to "2", "max-keys" to "1", "prefix" to (if (prefix.isEmpty()) "" else "$prefix/")),
            body = null,
            contentType = null,
        )
        if (response.code !in 200..299) {
            throw SyncException("无法连接 S3（HTTP ${response.code}）${suffix(response.body)}")
        }
    }

    fun putFile(relative: String, file: File) {
        file.inputStream().use { input ->
            put(relative, input, file.length(), "application/octet-stream")
        }
    }

    fun putText(relative: String, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        put(relative, bytes.inputStream(), bytes.size.toLong(), "application/json; charset=utf-8")
    }

    fun put(relative: String, input: InputStream, length: Long, contentType: String) {
        val payloadHash = "UNSIGNED-PAYLOAD"
        val response = signedRequest(
            method = "PUT",
            key = objectKey(relative),
            query = emptyList(),
            body = input,
            contentType = contentType,
            contentLength = length,
            payloadHash = payloadHash,
        )
        if (response.code !in 200..299) {
            throw SyncException("上传失败（HTTP ${response.code}）${suffix(response.body)}")
        }
    }

    fun getToFile(relative: String, dest: File) {
        if (!getToFileOrNull(relative, dest)) {
            throw SyncException("下载失败（HTTP 404）：远端不存在 $relative")
        }
    }

    /**
     * 0.30.4：流式下载远端文件到本地磁盘（零内存膨胀，避免大 manifest.json 触发 OOM）。
     * 仅在 HTTP 404 时返回 false；对 403/429/503 偶发限流自动退避重试一次，其余错误直接抛出。
     */
    fun getToFileOrNull(relative: String, dest: File): Boolean {
        dest.parentFile?.mkdirs()
        var attempt = 0
        while (true) {
            val built = buildConnection(
                method = "GET",
                key = objectKey(relative),
                query = emptyList(),
                contentType = null,
                contentLength = null,
                payloadHash = emptySha256(),
            )
            try {
                val code = built.responseCode
                if (code == 404) return false
                if (code in setOf(403, 429, 503) && attempt == 0) {
                    attempt += 1
                    runCatching { built.errorStream?.close() }
                    built.disconnect()
                    runCatching { Thread.sleep(800L) }
                    continue
                }
                if (code !in 200..299) {
                    val err = readStream(built.errorStream)
                    throw SyncException("下载失败（HTTP $code）${suffix(err)}")
                }
                built.inputStream.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output, bufferSize = 16 * 1024) }
                }
                return true
            } catch (error: SyncException) {
                throw error
            } catch (error: Exception) {
                throw SyncException(Redacting.message(error, secrets))
            } finally {
                built.disconnect()
            }
        }
    }

    /** 0.30.4：仅读取远端文件前 maxBytes 字节并立即断开，用于轻量探测 manifest.json 的 exportedAt。 */
    fun readHeadText(relative: String, maxBytes: Int = 4096): String? {
        val built = buildConnection(
            method = "GET",
            key = objectKey(relative),
            query = emptyList(),
            contentType = null,
            contentLength = null,
            payloadHash = emptySha256(),
        )
        try {
            val code = built.responseCode
            if (code == 404) return null
            if (code !in 200..299) {
                val err = readStream(built.errorStream)
                throw SyncException("下载失败（HTTP $code）${suffix(err)}")
            }
            val buf = ByteArray(maxBytes)
            var total = 0
            built.inputStream.use { input ->
                while (total < maxBytes) {
                    val n = input.read(buf, total, maxBytes - total)
                    if (n <= 0) break
                    total += n
                }
            }
            return String(buf, 0, total, StandardCharsets.UTF_8)
        } catch (error: SyncException) {
            throw error
        } catch (error: Exception) {
            throw SyncException(Redacting.message(error, secrets))
        } finally {
            built.disconnect()
        }
    }

    /** 0.30.6：删除远端 S3 对象（404 视为已删除成功，幂等）。 */
    fun deleteFile(relative: String) {
        val response = signedRequest(
            method = "DELETE",
            key = objectKey(relative),
            query = emptyList(),
            body = null,
            contentType = null,
        )
        if (response.code !in 200..299 && response.code != 404) {
            throw SyncException("删除远端文件失败（HTTP ${response.code}）：$relative${suffix(response.body)}")
        }
    }

    /** 0.30.6：通过 S3 ListObjectsV2 分页列出指定目录下的文件名与大小映射，用于增量跳过与清理远端未引用附件。 */
    fun listFileSizes(folderRelative: String): Map<String, Long> {
        val dirKey = objectKey(folderRelative).trimEnd('/') + "/"
        val result = HashMap<String, Long>()
        var token: String? = null
        var pages = 0
        while (pages < 50) {
            pages += 1
            val query = ArrayList<Pair<String, String>>(4)
            query += "list-type" to "2"
            query += "prefix" to dirKey
            if (!token.isNullOrBlank()) {
                query += "continuation-token" to token
            }
            val resp = runCatching {
                signedRequest(
                    method = "GET",
                    key = "",
                    query = query,
                    body = null,
                    contentType = null,
                )
            }.getOrNull() ?: break
            if (resp.code !in 200..299) break
            val parsed = parseListObjectsV2(resp.body, dirKey)
            result.putAll(parsed.fileSizes)
            if (!parsed.isTruncated || parsed.nextContinuationToken.isNullOrBlank()) break
            token = parsed.nextContinuationToken
        }
        return result
    }

    fun getText(relative: String): String {
        return getTextOrNull(relative)
            ?: throw SyncException("下载失败（HTTP 404）：远端不存在 $relative")
    }

    /** 0.30.3：仅在 HTTP 404 时返回 null，其余错误直接抛出。 */
    fun getTextOrNull(relative: String): String? {
        val response = signedRequest(
            method = "GET",
            key = objectKey(relative),
            query = emptyList(),
            body = null,
            contentType = null,
        )
        if (response.code == 404) return null
        if (response.code !in 200..299) {
            throw SyncException("下载失败（HTTP ${response.code}）${suffix(response.body)}")
        }
        return response.body
    }

    private data class Response(val code: Int, val body: String)

    private fun signedRequest(
        method: String,
        key: String,
        query: List<Pair<String, String>>,
        body: InputStream?,
        contentType: String?,
        contentLength: Long? = null,
        payloadHash: String = emptySha256(),
    ): Response {
        val connection = buildConnection(method, key, query, contentType, contentLength, payloadHash)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { output -> body.copyTo(output) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            return Response(code, readStream(stream))
        } catch (error: SyncException) {
            throw error
        } catch (error: Exception) {
            throw SyncException(Redacting.message(error, secrets))
        } finally {
            connection.disconnect()
        }
    }

    private fun buildConnection(
        method: String,
        key: String,
        query: List<Pair<String, String>>,
        contentType: String?,
        contentLength: Long?,
        payloadHash: String,
    ): HttpURLConnection {
        val now = Date()
        val amzDate = amzDateFormat.format(now)
        val dateStamp = dateStampFormat.format(now)
        val url = objectUrl(key, query)
        val host = URL(url).host
        val canonicalUri = canonicalUri(key)
        val canonicalQuery = canonicalQuery(query)
        val signedHeaders = if (contentType != null) "content-type;host;x-amz-content-sha256;x-amz-date" else "host;x-amz-content-sha256;x-amz-date"
        val canonicalHeaders = buildString {
            if (contentType != null) append("content-type:").append(contentType.trim()).append('\n')
            append("host:").append(host).append('\n')
            append("x-amz-content-sha256:").append(payloadHash).append('\n')
            append("x-amz-date:").append(amzDate).append('\n')
        }
        val canonicalRequest = listOf(
            method,
            canonicalUri,
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash,
        ).joinToString("\n")
        val scope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            sha256Hex(canonicalRequest.toByteArray(StandardCharsets.UTF_8)),
        ).joinToString("\n")
        val signingKey = signingKey(secretKey, dateStamp, region, "s3")
        val signature = bytesToHex(hmacSha256(signingKey, stringToSign))
        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signedHeaders, Signature=$signature"

        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 120_000
            setRequestProperty("Authorization", authorization)
            setRequestProperty("x-amz-date", amzDate)
            setRequestProperty("x-amz-content-sha256", payloadHash)
            setRequestProperty("Host", host)
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (contentLength != null && contentLength >= 0 && method == "PUT") {
                setFixedLengthStreamingMode(contentLength)
            }
        }
        return connection
    }

    private fun objectUrl(key: String, query: List<Pair<String, String>>): String {
        val path = if (virtualHosted) {
            if (key.isEmpty()) "/" else "/${key.trimStart('/')}"
        } else {
            val suffix = if (key.isEmpty()) "" else "/${key.trimStart('/')}"
            "/$bucket$suffix"
        }
        val base = if (virtualHosted) {
            "${endpointUrl.protocol}://$bucket.${endpointUrl.host}${portSuffix(endpointUrl)}$path"
        } else {
            "${endpointUrl.protocol}://${endpointUrl.host}${portSuffix(endpointUrl)}$path"
        }
        val q = canonicalQuery(query)
        return if (q.isEmpty()) base else "$base?$q"
    }

    private fun canonicalUri(key: String): String {
        val raw = if (virtualHosted) {
            if (key.isEmpty()) "/" else "/${key.trimStart('/')}"
        } else {
            val suffix = if (key.isEmpty()) "" else "/${key.trimStart('/')}"
            "/$bucket$suffix"
        }
        return raw.split('/').joinToString("/") { part ->
            if (part.isEmpty()) "" else uriEncode(part, encodeSlash = true)
        }
    }

    private fun canonicalQuery(query: List<Pair<String, String>>): String {
        return query
            .filterNot { it.first.isBlank() && it.second.isBlank() }
            .sortedBy { it.first }
            .joinToString("&") { (k, v) -> "${uriEncode(k, true)}=${uriEncode(v, true)}" }
    }

    private fun suffix(body: String): String {
        val short = Redacting.message(Exception(body.trim().replace("\\s+".toRegex(), " ").take(160)), secrets)
        return if (short.isBlank()) "" else "：$short"
    }

    private fun readStream(stream: InputStream?): String {
        if (stream == null) return ""
        return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
    }

    companion object {
        private val amzDateFormat = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        private val dateStampFormat = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        fun normalizeEndpoint(raw: String): URL {
            var value = raw.trim()
            if (value.isEmpty()) throw SyncException("请填写 S3 Endpoint")
            if (!value.contains("://")) value = "https://$value"
            return URL(value)
        }

        fun isAwsHost(host: String): Boolean {
            val h = host.lowercase(Locale.US)
            return h == "amazonaws.com" || h.endsWith(".amazonaws.com") || h.endsWith(".amazonaws.com.cn")
        }

        fun portSuffix(url: URL): String {
            return if (url.port == -1 || url.port == url.defaultPort) "" else ":${url.port}"
        }

        fun emptySha256(): String = sha256Hex(ByteArray(0))

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return bytesToHex(digest)
        }

        fun hmacSha256(key: ByteArray, data: String): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
        }

        fun signingKey(secret: String, dateStamp: String, region: String, service: String): ByteArray {
            val kDate = hmacSha256("AWS4$secret".toByteArray(StandardCharsets.UTF_8), dateStamp)
            val kRegion = hmacSha256(kDate, region)
            val kService = hmacSha256(kRegion, service)
            return hmacSha256(kService, "aws4_request")
        }

        internal data class ListObjectsV2Page(
            val fileSizes: Map<String, Long>,
            val isTruncated: Boolean,
            val nextContinuationToken: String?,
        )

        /** 0.30.6：解析 S3 ListObjectsV2 XML 响应（纯函数，便于 JVM 单测）。 */
        internal fun parseListObjectsV2(xml: String, dirPrefix: String): ListObjectsV2Page {
            val out = HashMap<String, Long>()
            val contentsRegex = Regex("""(?is)<Contents>(.*?)</Contents>""")
            val keyRegex = Regex("""(?is)<Key>(.*?)</Key>""")
            val sizeRegex = Regex("""(?is)<Size>(\d+)</Size>""")
            val truncatedRegex = Regex("""(?is)<IsTruncated>(true|false)</IsTruncated>""")
            val tokenRegex = Regex("""(?is)<NextContinuationToken>(.*?)</NextContinuationToken>""")
            val normPrefix = dirPrefix.trimStart('/')
            contentsRegex.findAll(xml).forEach { m ->
                val block = m.groupValues[1]
                val rawKey = keyRegex.find(block)?.groupValues?.get(1)?.trim().orEmpty()
                if (rawKey.isEmpty() || rawKey.endsWith("/")) return@forEach
                val unescapedKey = rawKey
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replace("&apos;", "'")
                val relName = if (unescapedKey.startsWith(normPrefix)) {
                    unescapedKey.removePrefix(normPrefix)
                } else {
                    unescapedKey.substringAfterLast('/')
                }
                if (relName.isBlank() || '/' in relName) return@forEach
                val size = sizeRegex.find(block)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                out[relName] = size
            }
            val truncated = truncatedRegex.find(xml)?.groupValues?.get(1)?.equals("true", ignoreCase = true) == true
            val nextTok = tokenRegex.find(xml)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
            return ListObjectsV2Page(out, truncated, nextTok)
        }

        fun uriEncode(value: String, encodeSlash: Boolean): String {
            val encoded = URLEncoder.encode(value, "UTF-8")
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~")
            return if (encodeSlash) encoded else encoded.replace("%2F", "/")
        }

    }
}

private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
