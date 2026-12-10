package com.davidzhu.wantnote.sync

import android.content.Context
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.imagehost.ImageHostService
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale

/**
 * 0.41.8：生态互联通用图片桥接工具。
 *
 * - 推送到外部平台前：自动将笔记中的本地图片（`media/...`、`file://...` 或绝对路径）通过已配置图床上传为公网 `https://...` 链接，
 *   并将 `<img src="...">` / 尖括号链接规范化为标准 Markdown `![alt](https://...)`。
 * - 从外部平台拉取后：将远程图片（含带防盗链 Referer / 短期签名 URL）下载并持久化到本地 `MediaStorage`（`media/xxx.ext`），
 *   确保在想记内稳定显示且不随远端签名过期失效。
 */
object SyncImageResolver {
    private val MD_IMAGE_REGEX = Regex("""!\[([^\]\n]*)]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)""")
    private val HTML_IMAGE_REGEX = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val GALLERY_BLOCK_REGEX = Regex(
        """(?m)^[ \t]*(`{3,}|~{3,})[ \t]*gallery[^\n]*\r?\n([\s\S]*?)^[ \t]*\1[ \t]*$""",
        RegexOption.IGNORE_CASE,
    )

    fun isRemoteUrl(src: String): Boolean {
        val s = src.trim()
        return s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
    }

    /**
     * 0.42.0：将想记自定义图集代码块（```gallery ... ``` / ~~~gallery ... ~~~）展开为标准 Markdown 图片语法，
     * 避免推送到一木笔记、话袋、腾讯文档、Notion、语雀等外部平台时以代码块源码形式展示。
     */
    fun expandGalleryBlocksToMarkdown(markdown: String): String {
        if (markdown.isBlank() || !markdown.contains("gallery", ignoreCase = true)) return markdown
        return GALLERY_BLOCK_REGEX.replace(markdown) { m ->
            val body = m.groupValues[2]
            val items = body.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { line ->
                    when {
                        MD_IMAGE_REGEX.containsMatchIn(line) -> line
                        HTML_IMAGE_REGEX.containsMatchIn(line) -> line
                        else -> "![图片]($line)"
                    }
                }
                .toList()
            if (items.isEmpty()) "" else items.joinToString("\n\n")
        }
    }

    /**
     * 提取 Markdown / HTML / gallery 图集中的全部公网图片 URL（去重保序）。
     */
    fun extractRemoteImageUrls(markdown: String): List<String> {
        val expanded = expandGalleryBlocksToMarkdown(markdown)
        val urls = LinkedHashSet<String>()
        MD_IMAGE_REGEX.findAll(expanded).forEach { m ->
            val src = m.groupValues[2].trim()
            if (isRemoteUrl(src)) urls += src
        }
        HTML_IMAGE_REGEX.findAll(expanded).forEach { m ->
            val src = m.groupValues[1].trim()
            if (isRemoteUrl(src)) urls += src
        }
        return urls.toList()
    }

    private fun resolveLocalImageFile(media: MediaStorage, rawSrc: String): File? {
        val cleaned = rawSrc.trim().removePrefix("file://").substringBefore('?').substringBefore('#')
        if (cleaned.isBlank() || isRemoteUrl(cleaned) || cleaned.startsWith("data:", ignoreCase = true)) {
            return null
        }
        val direct = File(cleaned)
        if (direct.exists() && direct.isFile) return direct
        val resolved = media.safeFileFor(cleaned) ?: runCatching { media.fileFor(cleaned) }.getOrNull()
        if (resolved != null && resolved.exists() && resolved.isFile) return resolved
        if (!cleaned.startsWith("media/")) {
            val rel = "media/${cleaned.substringAfterLast('/')}"
            val underMedia = media.safeFileFor(rel) ?: runCatching { media.fileFor(rel) }.getOrNull()
            if (underMedia != null && underMedia.exists() && underMedia.isFile) return underMedia
        }
        return null
    }

    /**
     * 将 Markdown 中的本地图片通过已配置图床自动上传为公网 URL，并规范化 `<img>` 语法为标准 Markdown 图片。
     * 返回 `(处理后的 Markdown, 成功上传的本地图片数, 未能上传的本地图片数)`。
     */
    suspend fun prepareMarkdownForRemotePush(
        context: Context,
        markdown: String,
    ): Triple<String, Int, Int> {
        // 0.42.0：先将 ```gallery 图集代码块展开为标准 Markdown 图片，再将 HTML <img src="..."> 统一规范化为 Markdown ![图片](src)
        val galleryExpanded = expandGalleryBlocksToMarkdown(markdown)
        var working = HTML_IMAGE_REGEX.replace(galleryExpanded) { m ->
            val src = m.groupValues[1].trim()
            val alt = Regex("""alt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(m.value)?.groupValues?.get(1)?.trim().orEmpty()
            "![$alt]($src)"
        }

        val matches = MD_IMAGE_REGEX.findAll(working).toList()
        if (matches.isEmpty()) return Triple(working, 0, 0)

        val media = MediaStorage(context)
        val imageHost = (context.applicationContext as? com.davidzhu.wantnote.WantNoteApplication)?.imageHost
        val hostReady = imageHost != null && runCatching { imageHost.isReady() }.getOrDefault(false)
        val uploadCache = HashMap<String, String>()
        var uploaded = 0
        var unresolvedLocal = 0

        val sb = StringBuilder(working.length + 64)
        var cursor = 0
        for (m in matches) {
            sb.append(working, cursor, m.range.first)
            val alt = m.groupValues[1].trim().ifBlank { "图片" }
            val rawSrc = m.groupValues[2].trim()
            if (isRemoteUrl(rawSrc)) {
                sb.append("![$alt]($rawSrc)")
            } else {
                val localFile = resolveLocalImageFile(media, rawSrc)
                if (localFile != null && hostReady && imageHost != null) {
                    val remoteUrl = uploadCache[localFile.absolutePath] ?: run {
                        val up = runCatching { imageHost.uploadFile(localFile).getOrNull() }.getOrNull()
                        if (!up.isNullOrBlank() && isRemoteUrl(up)) {
                            uploadCache[localFile.absolutePath] = up
                            uploaded += 1
                            up
                        } else {
                            null
                        }
                    }
                    if (!remoteUrl.isNullOrBlank()) {
                        sb.append("![$alt]($remoteUrl)")
                    } else {
                        unresolvedLocal += 1
                        sb.append(m.value)
                    }
                } else {
                    if (localFile != null) unresolvedLocal += 1
                    sb.append(m.value)
                }
            }
            cursor = m.range.last + 1
        }
        sb.append(working, cursor, working.length)
        working = sb.toString()
        return Triple(working, uploaded, unresolvedLocal)
    }

    internal fun guessImageExtension(contentType: String?, url: String, bytes: ByteArray): String? {
        if (bytes.size >= 4) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "png"
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "jpg"
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return "gif"
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            ) return "webp"
        }
        val mime = contentType?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        when {
            mime == "image/png" -> return "png"
            mime == "image/jpeg" || mime == "image/jpg" -> return "jpg"
            mime == "image/gif" -> return "gif"
            mime == "image/webp" -> return "webp"
            mime == "image/bmp" -> return "bmp"
            mime == "image/svg+xml" -> return "svg"
        }
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "avif", "heic")) {
            return if (ext == "jpeg") "jpg" else ext
        }
        return if (mime.startsWith("image/")) "jpg" else null
    }

    /**
     * 将拉取到的 Markdown 中的远程图片下载保存到本地 `MediaStorage`，并改写为本地 `media/...` 路径。
     */
    fun localizeRemoteImages(
        context: Context,
        markdown: String,
        httpClient: OkHttpClient,
        extraHeaders: Map<String, String> = emptyMap(),
        authHostHint: String? = null,
        bearerToken: String? = null,
    ): String {
        var working = HTML_IMAGE_REGEX.replace(markdown) { m ->
            val src = m.groupValues[1].trim()
            val alt = Regex("""alt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
                .find(m.value)?.groupValues?.get(1)?.trim().orEmpty()
            "![$alt]($src)"
        }
        val matches = MD_IMAGE_REGEX.findAll(working).toList()
        if (matches.isEmpty()) return working

        val media = MediaStorage(context)
        val cache = HashMap<String, String>()
        val sb = StringBuilder(working.length + 32)
        var cursor = 0

        for (m in matches) {
            sb.append(working, cursor, m.range.first)
            val alt = m.groupValues[1].trim()
            val rawSrc = m.groupValues[2].trim()
            if (isRemoteUrl(rawSrc)) {
                val localized = cache[rawSrc] ?: run {
                    val saved = downloadImageToMedia(
                        url = rawSrc,
                        media = media,
                        httpClient = httpClient,
                        extraHeaders = extraHeaders,
                        authHostHint = authHostHint,
                        bearerToken = bearerToken,
                    )
                    if (!saved.isNullOrBlank()) {
                        cache[rawSrc] = saved
                        saved
                    } else {
                        null
                    }
                }
                sb.append("![$alt](${localized ?: rawSrc})")
            } else {
                sb.append(m.value)
            }
            cursor = m.range.last + 1
        }
        sb.append(working, cursor, working.length)
        working = sb.toString()
        return working
    }

    private fun downloadImageToMedia(
        url: String,
        media: MediaStorage,
        httpClient: OkHttpClient,
        extraHeaders: Map<String, String>,
        authHostHint: String?,
        bearerToken: String?,
    ): String? {
        fun tryFetch(includeAuth: Boolean): Pair<ByteArray, String?>? = runCatching {
            val rb = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            extraHeaders.forEach { (k, v) -> rb.header(k, v) }
            if (includeAuth && !bearerToken.isNullOrBlank()) {
                rb.header("Authorization", "Bearer $bearerToken")
            }
            httpClient.newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val bytes = resp.body?.bytes() ?: return@runCatching null
                if (bytes.isEmpty()) return@runCatching null
                bytes to resp.header("Content-Type")
            }
        }.getOrNull()

        val shouldSendAuthFirst = !authHostHint.isNullOrBlank() && url.contains(authHostHint, ignoreCase = true)
        val fetched = tryFetch(shouldSendAuthFirst) ?: if (shouldSendAuthFirst) tryFetch(false) else tryFetch(true)
        if (fetched == null) return null
        val (bytes, ct) = fetched
        val ext = guessImageExtension(ct, url, bytes) ?: return null
        return runCatching { media.saveBytes(bytes, ext) }.getOrNull()
    }

    private fun isLikelyImageBytes(contentType: String?, bytes: ByteArray): Boolean {
        if (bytes.size >= 4) {
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return true
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return true
            if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()) return true
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() && bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            ) return true
        }
        val mime = contentType?.lowercase(Locale.US)?.substringBefore(';')?.trim().orEmpty()
        return mime.startsWith("image/")
    }

    /**
     * 0.42.0：依次尝试一组候选图片 URL，严格校验图片魔数或图片 MIME Content-Type，
     * 成功后保存到本地 MediaStorage 并返回 `(本地相对路径, 命中的 URL)`。
     */
    fun downloadFirstValidImageToMedia(
        context: Context,
        candidateUrls: List<String>,
        httpClient: OkHttpClient,
        extraHeaders: Map<String, String> = emptyMap(),
        authHostHint: String? = null,
        bearerToken: String? = null,
    ): Pair<String, String>? {
        if (candidateUrls.isEmpty()) return null
        val media = MediaStorage(context)
        for (url in candidateUrls.distinct()) {
            if (!isRemoteUrl(url)) continue
            val shouldSendAuthFirst = !authHostHint.isNullOrBlank() && url.contains(authHostHint, ignoreCase = true)
            val attempts = if (shouldSendAuthFirst) listOf(true, false) else listOf(false, true)
            for (includeAuth in attempts) {
                val fetched = runCatching {
                    val rb = Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                        .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    extraHeaders.forEach { (k, v) -> rb.header(k, v) }
                    if (includeAuth && !bearerToken.isNullOrBlank()) {
                        rb.header("Authorization", "Bearer $bearerToken")
                    }
                    httpClient.newCall(rb.build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching null
                        val bytes = resp.body?.bytes() ?: return@runCatching null
                        val ct = resp.header("Content-Type")
                        if (bytes.isEmpty() || !isLikelyImageBytes(ct, bytes)) return@runCatching null
                        bytes to ct
                    }
                }.getOrNull()
                if (fetched != null) {
                    val (bytes, ct) = fetched
                    val ext = guessImageExtension(ct, url, bytes) ?: "png"
                    val saved = runCatching { media.saveBytes(bytes, ext) }.getOrNull()
                    if (!saved.isNullOrBlank()) {
                        return saved to url
                    }
                }
            }
        }
        return null
    }
}
