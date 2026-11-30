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
)

/**
 * 0.24.2：网页剪藏服务与剪贴板链接提取器（含微信公众号文章正文与图片抓取，纯 JVM 可单测）。
 */
object WebClipperService {
    const val DEFAULT_CLIP_BOX_NAME = "剪藏"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val urlRegex = Regex("""https?://[^\s<>"{}|\\^`\[\]（）【】「」『』《》，。；！？、]+""", RegexOption.IGNORE_CASE)
    private val trailingPunct = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')
    private const val MAX_IMAGES_PER_CLIP = 30
    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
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
     * 抓取并解析网页；若提供 [saveLocalImage]，会自动携带 Referer 下载文章内图片
     * （兼容微信公众号 `data-src` 与 `mmbiz.qpic.cn` 防盗链）并落盘为本地媒体附件。
     */
    suspend fun clipUrl(
        rawUrl: String,
        saveLocalImage: ((bytes: ByteArray, ext: String) -> String)? = null,
    ): Result<ClippedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeUrl(rawUrl) ?: throw IllegalArgumentException("请输入有效的网页链接（http/https）")
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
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

                val resolver: ((String) -> String?)? = saveLocalImage?.let { saver ->
                    val downloaded = mutableMapOf<String, String>()
                    var count = 0
                    { imageUrl: String ->
                        downloaded[imageUrl] ?: if (count < MAX_IMAGES_PER_CLIP) {
                            downloadImageLocally(imageUrl, referer = finalUrl, saver = saver)?.also { localPath ->
                                downloaded[imageUrl] = localPath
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
                    resolveImagePath = resolver,
                )
            }
        }
    }

    private fun downloadImageLocally(
        imageUrl: String,
        referer: String,
        saver: (bytes: ByteArray, ext: String) -> String,
    ): String? {
        return runCatching {
            val req = Request.Builder()
                .url(imageUrl)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", referer)
                .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
                val ext = guessImageExtension(imageUrl, resp.header("Content-Type"))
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

    /** 将 HTML 清洗并转换为可读 Markdown（支持微信公众号正文与 `data-src` 图片，纯函数便于单测）。 */
    fun parseHtmlToClippedArticle(
        url: String,
        html: String,
        clippedAt: Long = System.currentTimeMillis(),
        resolveImagePath: ((resolvedUrl: String) -> String?)? = null,
    ): ClippedArticle {
        val title = extractTitle(html).ifBlank {
            runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { "网页剪藏" }
        }
        val bodyHtml = extractMainContentHtml(html)
        var imageCount = 0
        val bodyMd = htmlToMarkdown(
            html = bodyHtml,
            baseUrl = url,
            onImage = { imgUrl ->
                imageCount += 1
                resolveImagePath?.invoke(imgUrl) ?: imgUrl
            },
        ).trim()
        val timeLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(clippedAt))
        val fullMarkdown = buildString {
            append("> 来源：[").append(url).append("](").append(url).append(")\n")
            append("> 剪藏时间：").append(timeLabel).append("\n\n")
            if (bodyMd.isNotBlank()) {
                append(bodyMd)
            } else {
                append("（未能从该网页提取到正文内容，可点击上方来源链接查看原文。）")
            }
        }
        return ClippedArticle(url = url, title = title, markdown = fullMarkdown, imageCount = imageCount)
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

    private fun extractTitle(html: String): String {
        // 1. 微信公众号标题（#activity-name 或 var msg_title）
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

    private fun extractMainContentHtml(html: String): String {
        val cleaned = html
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(
                Regex(
                    """<(script|style|noscript|svg|iframe|form|nav|footer|aside)\b[^>]*>.*?</\1>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
                ),
                "",
            )

        // 1. 微信公众号正文容器 id="js_content"（使用嵌套 div 计数避免提前截断）
        extractDivById(cleaned, "js_content")?.let { wxContent ->
            if (wxContent.isNotBlank()) return wxContent
        }

        val article = Regex("""<article\b[^>]*>(.*?)</article>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        if (!article.isNullOrBlank() && stripTags(article).length >= 80) return article

        val main = Regex("""<main\b[^>]*>(.*?)</main>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        if (!main.isNullOrBlank() && stripTags(main).length >= 80) return main

        val body = Regex("""<body\b[^>]*>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(cleaned)?.groupValues?.get(1)
        return body ?: cleaned
    }

    /** 按标签深度配对提取 `<div ... id="<id>" ...>...</div>` 内部完整 HTML。 */
    internal fun extractDivById(html: String, id: String): String? {
        val openPattern = Regex("""<div\b[^>]*\bid=["']${Regex.escape(id)}["'][^>]*>""", RegexOption.IGNORE_CASE)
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
        onImage: (resolvedUrl: String) -> String,
    ): String {
        var text = html
        // Images (支持微信 data-src / data-original / data-actualsrc 与标准 src)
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
                    val target = onImage(resolved)
                    "\n\n![$alt]($target)\n\n"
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

    private fun extractImgUrl(imgTag: String): String? {
        val candidates = listOf("data-src", "data-original", "data-actualsrc", "src")
        for (attr in candidates) {
            val value = extractHtmlAttr(imgTag, attr)?.trim()
            if (!value.isNullOrEmpty() && !value.startsWith("data:", ignoreCase = true)) {
                return value
            }
        }
        return null
    }

    private fun extractHtmlAttr(tag: String, attrName: String): String? {
        val pattern = Regex(
            """\b${Regex.escape(attrName)}\s*=\s*(?:"([^"]*)"|'([^']*)')""",
            RegexOption.IGNORE_CASE,
        )
        val m = pattern.find(tag) ?: return null
        return m.groupValues[1].ifEmpty { m.groupValues[2] }
    }

    private fun resolveUrl(baseUrl: String, rawRef: String): String? {
        val ref = rawRef.trim()
        if (ref.isEmpty() || ref.startsWith("data:", ignoreCase = true)) return null
        if (ref.startsWith("//")) return "https:$ref"
        if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
            return ref
        }
        return runCatching { URI(baseUrl).resolve(ref).toString() }.getOrNull()
    }

    private fun stripTags(raw: String): String {
        return raw.replace(Regex("""<[^>]+>"""), "")
    }

    private fun decodeEntities(raw: String): String {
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
