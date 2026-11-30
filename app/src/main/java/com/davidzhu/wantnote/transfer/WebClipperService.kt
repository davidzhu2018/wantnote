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
)

/**
 * 0.24.0：网页剪藏服务与剪贴板链接提取器（纯 JVM 可单测）。
 */
object WebClipperService {
    const val DEFAULT_CLIP_BOX_NAME = "剪藏"

    private val urlRegex = Regex("""https?://[^\s<>"{}|\\^`\[\]（）【】「」『』《》，。；！？、]+""", RegexOption.IGNORE_CASE)
    private val trailingPunct = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')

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

    suspend fun clipUrl(rawUrl: String): Result<ClippedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeUrl(rawUrl) ?: throw IllegalArgumentException("请输入有效的网页链接（http/https）")
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
                )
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
                parseHtmlToClippedArticle(url = resp.request.url.toString(), html = html)
            }
        }
    }

    /** 将 HTML 清洗并转换为可读 Markdown（纯函数，便于单测）。 */
    fun parseHtmlToClippedArticle(url: String, html: String, clippedAt: Long = System.currentTimeMillis()): ClippedArticle {
        val title = extractTitle(html).ifBlank {
            runCatching { URI(url).host }.getOrNull().orEmpty().ifBlank { "网页剪藏" }
        }
        val bodyHtml = extractMainContentHtml(html)
        val bodyMd = htmlToMarkdown(bodyHtml).trim()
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
        return ClippedArticle(url = url, title = title, markdown = fullMarkdown)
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
        val ogTitle = Regex(
            """<meta[^>]+(?:property|name)=["']og:title["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        if (!ogTitle.isNullOrBlank()) return decodeEntities(ogTitle).trim()
        val titleTag = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)
        return decodeEntities(titleTag.orEmpty()).replace(Regex("""\s+"""), " ").trim()
    }

    private fun extractMainContentHtml(html: String): String {
        var cleaned = html
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""<(script|style|noscript|svg|iframe|form|nav|footer|aside)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")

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

    private fun htmlToMarkdown(html: String): String {
        var text = html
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
