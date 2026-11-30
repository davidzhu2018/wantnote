package com.davidzhu.wantnote.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ClippedArticle(
    val url: String,
    val title: String,
    val markdown: String,
    val imageCount: Int = 0,
    val audioCount: Int = 0,
    val videoCount: Int = 0,
)

/**
 * 0.25.0：多平台网页剪藏服务与剪贴板链接提取器。
 *
 * 支持微信公众号文章与贴图、小红书、知乎、微博、今日头条、百度百家号、搜狐、酷安、
 * 豆瓣、少数派（自动携带对应平台 Referer 绕过防盗链），并支持抓取页面内的图片、音频与视频附件。
 */
object WebClipperService {
    const val DEFAULT_CLIP_BOX_NAME = "剪藏"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val urlRegex = Regex("""https?://[^\s<>"{}|\\^`\[\]（）【】「」『』《》，。；！？、]+""", RegexOption.IGNORE_CASE)
    private val trailingPunct = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')
    private const val MAX_IMAGES_PER_CLIP = 40
    private const val MAX_AUDIO_PER_CLIP = 10
    private const val MAX_VIDEO_PER_CLIP = 6
    private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
    private const val MAX_AUDIO_BYTES = 30 * 1024 * 1024
    private const val MAX_VIDEO_BYTES = 45 * 1024 * 1024

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** 从任意文本（如剪贴板内容）中提取去重后的 http(s) 链接。 */
    fun extractUrls(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        return urlRegex.findAll(text)
            .map { match ->
                var u = match.value.trim()
                while (u.isNotEmpty() && u.last() in trailingPunct) {
                    u = u.dropLast(1)
                }
                u
            }
            .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            .distinct()
            .toList()
    }

    /** 规范化用户输入的 URL（缺少协议时自动补 https://）。 */
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val extracted = extractUrls(trimmed).firstOrNull()
        if (extracted != null) return extracted
        val candidate = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        return runCatching {
            val uri = URI(candidate)
            if (uri.host.isNullOrBlank()) null else candidate
        }.getOrNull()
    }

    /**
     * 抓取并解析网页；传入 [saveLocalMedia] 后自动携带目标平台防盗链 Referer
     * 下载文章内图片、音频与视频并保存为本机媒体附件。
     */
    suspend fun clipUrl(
        rawUrl: String,
        saveLocalMedia: ((bytes: ByteArray, ext: String) -> String)? = null,
    ): Result<ClippedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeUrl(rawUrl) ?: throw IllegalArgumentException("请输入有效的网页链接（http/https）")
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", WebClipperPlatformParsers.refererForMedia(url, url))
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("抓取网页失败（HTTP ${resp.code}）")
                }
                val bytes = resp.body?.bytes() ?: throw IllegalStateException("网页返回为空")
                val charset = detectCharset(resp.header("Content-Type"), bytes)
                val html = String(bytes, charset)
                val finalUrl = resp.request.url.toString()

                val imgResolver: ((String) -> String?)? = saveLocalMedia?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_IMAGES_PER_CLIP) {
                            downloadBinaryLocally(
                                mediaUrl = mediaUrl,
                                pageUrl = finalUrl,
                                maxBytes = MAX_IMAGE_BYTES,
                                accept = "image/webp,image/apng,image/*,*/*;q=0.8",
                                extGuesser = ::guessImageExtension,
                                saver = saver,
                            )?.also { localPath ->
                                cache[mediaUrl] = localPath
                                count += 1
                            }
                        } else {
                            null
                        }
                    }
                }

                val audioResolver: ((String) -> String?)? = saveLocalMedia?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_AUDIO_PER_CLIP) {
                            downloadBinaryLocally(
                                mediaUrl = mediaUrl,
                                pageUrl = finalUrl,
                                maxBytes = MAX_AUDIO_BYTES,
                                accept = "audio/*,*/*;q=0.8",
                                extGuesser = ::guessAudioExtension,
                                saver = saver,
                            )?.also { localPath ->
                                cache[mediaUrl] = localPath
                                count += 1
                            }
                        } else {
                            null
                        }
                    }
                }

                val videoResolver: ((String) -> String?)? = saveLocalMedia?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_VIDEO_PER_CLIP) {
                            downloadBinaryLocally(
                                mediaUrl = mediaUrl,
                                pageUrl = finalUrl,
                                maxBytes = MAX_VIDEO_BYTES,
                                accept = "video/*,*/*;q=0.8",
                                extGuesser = ::guessVideoExtension,
                                saver = saver,
                            )?.also { localPath ->
                                cache[mediaUrl] = localPath
                                count += 1
                            }
                        } else {
                            null
                        }
                    }
                }

                parseHtmlToClippedArticle(
                    url = finalUrl,
                    html = html,
                    resolveImagePath = imgResolver,
                    resolveAudioPath = audioResolver,
                    resolveVideoPath = videoResolver,
                )
            }
        }
    }

    private fun downloadBinaryLocally(
        mediaUrl: String,
        pageUrl: String,
        maxBytes: Int,
        accept: String,
        extGuesser: (url: String, contentType: String?) -> String,
        saver: (bytes: ByteArray, ext: String) -> String,
    ): String? {
        return runCatching {
            val referer = WebClipperPlatformParsers.refererForMedia(mediaUrl, pageUrl)
            val req = Request.Builder()
                .url(mediaUrl)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", referer)
                .header("Accept", accept)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val contentLength = resp.header("Content-Length")?.toLongOrNull()
                if (contentLength != null && contentLength > maxBytes) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.isEmpty() || bytes.size > maxBytes) return null
                val ext = extGuesser(mediaUrl, resp.header("Content-Type"))
                saver(bytes, ext)
            }
        }.getOrNull()
    }

    internal fun guessImageExtension(url: String, contentType: String?): String {
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        when {
            "png" in ct -> return "png"
            "webp" in ct -> return "webp"
            "gif" in ct -> return "gif"
            "jpeg" in ct || "jpg" in ct -> return "jpg"
        }
        val wxFmt = Regex("""[?&]wx_fmt=([a-zA-Z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        if (wxFmt in setOf("png", "jpg", "jpeg", "gif", "webp")) {
            return if (wxFmt == "jpeg") "jpg" else wxFmt!!
        }
        val pathExt = url.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in setOf("png", "jpg", "jpeg", "gif", "webp")) {
            return if (pathExt == "jpeg") "jpg" else pathExt
        }
        return "jpg"
    }

    internal fun guessAudioExtension(url: String, contentType: String?): String {
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        when {
            "wav" in ct -> return "wav"
            "aac" in ct -> return "aac"
            "mp4" in ct || "m4a" in ct -> return "m4a"
            "ogg" in ct -> return "ogg"
            "mpeg" in ct || "mp3" in ct -> return "mp3"
        }
        val pathExt = url.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in setOf("mp3", "wav", "aac", "m4a", "ogg", "flac", "amr", "opus")) return pathExt
        return "mp3"
    }

    internal fun guessVideoExtension(url: String, contentType: String?): String {
        val ct = contentType?.lowercase(Locale.ROOT).orEmpty()
        when {
            "webm" in ct -> return "webm"
            "quicktime" in ct -> return "mov"
            "mp4" in ct -> return "mp4"
        }
        val pathExt = url.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (pathExt in setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp")) return pathExt
        return "mp4"
    }

    /** 将 HTML 清洗并转换为可读 Markdown（支持多平台贴图、图片、音频与视频，纯函数便于单测）。 */
    fun parseHtmlToClippedArticle(
        url: String,
        html: String,
        clippedAt: Long = System.currentTimeMillis(),
        resolveImagePath: ((resolvedUrl: String) -> String?)? = null,
        resolveAudioPath: ((resolvedUrl: String) -> String?)? = null,
        resolveVideoPath: ((resolvedUrl: String) -> String?)? = null,
    ): ClippedArticle {
        val cleaned = stripNoiseTags(html)
        val platform = WebClipperPlatformParsers.extractPlatformSpecific(url, html, cleaned)
        val title = (platform.title ?: extractTitle(html)).ifBlank {
            runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { "网页剪藏" }
        }
        val bodyHtml = platform.contentHtml?.takeIf { it.isNotBlank() } ?: extractGenericMainHtml(cleaned)

        var imageCount = 0
        var audioCount = 0
        var videoCount = 0
        val seenImages = mutableSetOf<String>()
        val seenAudios = mutableSetOf<String>()
        val seenVideos = mutableSetOf<String>()

        fun emitImage(imgUrl: String, alt: String): String {
            seenImages += imgUrl
            imageCount += 1
            val target = resolveImagePath?.invoke(imgUrl) ?: imgUrl
            return "\n\n![$alt]($target)\n\n"
        }

        fun emitAudio(audioUrl: String, label: String): String {
            seenAudios += audioUrl
            audioCount += 1
            val localPath = resolveAudioPath?.invoke(audioUrl)
            return if (localPath != null) {
                "\n\n${LocalFileImportService.attachmentDoubleLink(localPath, label)}\n\n"
            } else {
                "\n\n[音频: $label]($audioUrl)\n\n"
            }
        }

        fun emitVideo(videoUrl: String): String {
            seenVideos += videoUrl
            videoCount += 1
            val localPath = resolveVideoPath?.invoke(videoUrl)
            return if (localPath != null) {
                "\n\n[视频]($localPath)\n\n"
            } else {
                "\n\n[视频链接]($videoUrl)\n\n"
            }
        }

        val bodyMd = htmlToMarkdown(
            html = bodyHtml,
            baseUrl = url,
            onImage = ::emitImage,
            onAudio = ::emitAudio,
            onVideo = ::emitVideo,
        ).trim()

        val extras = buildString {
            platform.extraImageUrls
                .mapNotNull { resolveUrl(url, it) }
                .filter { it !in seenImages }
                .forEach { append(emitImage(it, "图片")) }

            platform.extraAudioUrls
                .mapNotNull { (u, lbl) -> resolveUrl(url, u)?.let { it to lbl } }
                .filter { it.first !in seenAudios }
                .forEach { (u, lbl) -> append(emitAudio(u, lbl)) }

            platform.extraVideoUrls
                .mapNotNull { resolveUrl(url, it) }
                .filter { it !in seenVideos }
                .forEach { append(emitVideo(it)) }
        }.trim()

        val timeLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(clippedAt))
        val fullMarkdown = buildString {
            append("> 来源：[").append(url).append("](").append(url).append(")\n")
            append("> 剪藏时间：").append(timeLabel).append("\n\n")
            if (bodyMd.isNotBlank()) {
                append(bodyMd)
            }
            if (extras.isNotBlank()) {
                if (bodyMd.isNotBlank()) append("\n\n")
                append(extras)
            }
            if (bodyMd.isBlank() && extras.isBlank()) {
                append("（未能从该网页提取到正文内容，可点击上方来源链接查看原文。）")
            }
        }
        return ClippedArticle(
            url = url,
            title = title,
            markdown = fullMarkdown,
            imageCount = imageCount,
            audioCount = audioCount,
            videoCount = videoCount,
        )
    }

    private fun detectCharset(contentType: String?, bytes: ByteArray): Charset {
        val fromHeader = contentType?.let {
            Regex("""charset=([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)
        }
        val headSnippet = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val fromMeta = Regex("""charset=["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
            .find(headSnippet)?.groupValues?.get(1)
        val name = fromHeader ?: fromMeta ?: "UTF-8"
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    private fun stripNoiseTags(html: String): String {
        return html
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(
                Regex(
                    """<(script|style|noscript|svg|iframe|form|nav|footer|aside)\b[^>]*>.*?</\1>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
                ),
                "",
            )
    }

    private fun extractTitle(html: String): String {
        val wxH1 = Regex(
            """<h1[^>]+id=["']activity-name["'][^>]*>(.*?)</h1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(html)?.groupValues?.get(1)
        if (!wxH1.isNullOrBlank()) {
            val clean = decodeEntities(stripTags(wxH1)).replace(Regex("""\s+"""), " ").trim()
            if (clean.isNotEmpty()) return clean
        }

        val ogTitle = Regex(
            """<meta[^>]+(?:property|name)=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        if (!ogTitle.isNullOrBlank()) return decodeEntities(ogTitle).trim()

        val msgTitle = Regex("""var\s+msg_title\s*=\s*['"]([^'"]+)['"]""")
            .find(html)?.groupValues?.get(1)
        if (!msgTitle.isNullOrBlank()) return decodeEntities(msgTitle).trim()

        val titleTag = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)
        return decodeEntities(titleTag.orEmpty()).replace(Regex("""\s+"""), " ").trim()
    }

    private fun extractGenericMainHtml(cleaned: String): String {
        val article = Regex("""<article\b[^>]*>(.*?)</article>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        if (!article.isNullOrBlank() && stripTags(article).length >= 60) return article

        val main = Regex("""<main\b[^>]*>(.*?)</main>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        if (!main.isNullOrBlank() && stripTags(main).length >= 60) return main

        val body = Regex("""<body\b[^>]*>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        return body ?: cleaned
    }

    /** 按标签深度配对提取 `<div ... id="<id>" ...>...</div>` 内部完整 HTML。 */
    internal fun extractDivById(html: String, id: String): String? {
        val openPattern = Regex("""<div\b[^>]*\bid=["']${Regex.escape(id)}["'][^>]*>""", RegexOption.IGNORE_CASE)
        return extractBalancedDiv(html, openPattern)
    }

    /** 按标签深度配对提取 `<div ... class="...<className>..." ...>...</div>` 内部完整 HTML。 */
    internal fun extractDivByClass(html: String, className: String): String? {
        val openPattern = Regex(
            """<div\b[^>]*\bclass=["'][^"']*\b${Regex.escape(className)}[^"']*["'][^>]*>""",
            RegexOption.IGNORE_CASE,
        )
        return extractBalancedDiv(html, openPattern)
    }

    private fun extractBalancedDiv(html: String, openPattern: Regex): String? {
        val startMatch = openPattern.find(html) ?: return null
        val contentStart = startMatch.range.last + 1
        val tagPattern = Regex("""<(/?)div\b[^>]*>""", RegexOption.IGNORE_CASE)
        var depth = 1
        var cursor = contentStart
        for (m in tagPattern.findAll(html, contentStart)) {
            val isClosing = m.groupValues[1] == "/"
            if (isClosing) {
                depth -= 1
                if (depth == 0) {
                    return html.substring(contentStart, m.range.first)
                }
            } else if (!m.value.endsWith("/>")) {
                depth += 1
            }
            cursor = m.range.last + 1
        }
        return if (cursor > contentStart) html.substring(contentStart) else null
    }

    private fun htmlToMarkdown(
        html: String,
        baseUrl: String,
        onImage: (resolvedUrl: String, alt: String) -> String,
        onAudio: (resolvedUrl: String, label: String) -> String,
        onVideo: (resolvedUrl: String) -> String,
    ): String {
        var text = html

        // Audio tags (<audio src="..."> or <audio><source src="..."></audio>)
        text = text.replace(
            Regex("""<audio\b[^>]*>.*?</audio>|<audio\b[^>]*/?>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { match ->
            val block = match.value
            val rawSrc = extractMediaSrc(block)
            val resolved = rawSrc?.let { resolveUrl(baseUrl, decodeEntities(it)) }
            if (resolved != null) {
                val label = extractHtmlAttr(block, "title")?.trim().orEmpty()
                    .ifBlank { resolved.substringBefore('?').substringAfterLast('/').ifBlank { "网页音频.mp3" } }
                onAudio(resolved, label)
            } else {
                ""
            }
        }

        // Video tags (<video src="..."> or <video><source src="..."></video>)
        text = text.replace(
            Regex("""<video\b[^>]*>.*?</video>|<video\b[^>]*/?>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { match ->
            val block = match.value
            val rawSrc = extractMediaSrc(block)
            val resolved = rawSrc?.let { resolveUrl(baseUrl, decodeEntities(it)) }
            if (resolved != null) onVideo(resolved) else ""
        }

        // Images (支持微信/知乎/少数派等 data-src / data-original / data-actualsrc / src)
        text = text.replace(
            Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE),
        ) { match ->
            val tag = match.value
            val rawSrc = extractImgUrl(tag)
            if (rawSrc.isNullOrBlank()) {
                ""
            } else {
                val resolved = resolveUrl(baseUrl, decodeEntities(rawSrc))
                if (resolved != null) {
                    val alt = extractHtmlAttr(tag, "alt")?.let(::decodeEntities)?.trim().orEmpty().ifBlank { "图片" }
                    onImage(resolved, alt)
                } else {
                    ""
                }
            }
        }

        // Headings
        for (level in 1..6) {
            val prefix = "#".repeat(level)
            text = text.replace(
                Regex("""<h$level\b[^>]*>(.*?)</h$level>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            ) { "\n\n$prefix ${stripTags(it.groupValues[1]).trim()}\n\n" }
        }
        // Links
        text = text.replace(
            Regex("""<a\b[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) {
            val href = it.groupValues[1].trim()
            val label = stripTags(it.groupValues[2]).trim()
            if (label.isNotEmpty() && (href.startsWith("http://") || href.startsWith("https://"))) {
                "[$label]($href)"
            } else {
                label
            }
        }
        // Blockquotes & list items & paragraphs & breaks
        text = text.replace(
            Regex("""<blockquote\b[^>]*>(.*?)</blockquote>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { "\n\n> ${stripTags(it.groupValues[1]).trim().replace("\n", "\n> ")}\n\n" }
        text = text.replace(
            Regex("""<li\b[^>]*>(.*?)</li>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { "\n- ${stripTags(it.groupValues[1]).trim()}" }
        text = text.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        text = text.replace(Regex("""</(p|div|section|tr|pre)>""", RegexOption.IGNORE_CASE), "\n\n")
        text = stripTags(text)
        text = decodeEntities(text)
        val lines = text.lines().map { it.trimEnd() }
        val compacted = buildString {
            var emptyCount = 0
            for (line in lines) {
                if (line.isBlank()) {
                    emptyCount += 1
                    if (emptyCount <= 1) append('\n')
                } else {
                    emptyCount = 0
                    append(line).append('\n')
                }
            }
        }
        return compacted.trim()
    }

    private fun extractMediaSrc(mediaTagBlock: String): String? {
        val candidates = listOf("data-src", "src")
        for (attr in candidates) {
            val v = extractHtmlAttr(mediaTagBlock, attr)?.trim()
            if (!v.isNullOrEmpty() && !v.startsWith("data:", ignoreCase = true) && !v.startsWith("blob:", ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    private fun extractImgUrl(imgTag: String): String? {
        val candidates = listOf("data-original", "data-actualsrc", "data-src", "src")
        for (attr in candidates) {
            val value = extractHtmlAttr(imgTag, attr)?.trim()
            if (!value.isNullOrEmpty() && !value.startsWith("data:", ignoreCase = true)) {
                return value
            }
        }
        return null
    }

    internal fun extractHtmlAttr(tag: String, attrName: String): String? {
        val pattern = Regex(
            """\b${Regex.escape(attrName)}\s*=\s*(?:"([^"]*)"|'([^']*)')""",
            RegexOption.IGNORE_CASE,
        )
        val m = pattern.find(tag) ?: return null
        return m.groupValues[1].ifEmpty { m.groupValues[2] }
    }

    private fun resolveUrl(baseUrl: String, rawRef: String): String? {
        val ref = rawRef.trim()
        if (ref.isEmpty() || ref.startsWith("data:", ignoreCase = true) || ref.startsWith("blob:", ignoreCase = true)) return null
        if (ref.startsWith("//")) return "https:$ref"
        if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
            return ref
        }
        return runCatching { URI(baseUrl).resolve(ref).toString() }.getOrNull()
    }

    private fun stripTags(raw: String): String {
        return raw.replace(Regex("""<[^>]+>"""), "")
    }

    internal fun decodeEntities(raw: String): String {
        return raw
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace(Regex("""&#(\d+);""")) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }
            .replace(Regex("""&#x([0-9a-fA-F]+);""")) { m ->
                m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
            }
    }
}
