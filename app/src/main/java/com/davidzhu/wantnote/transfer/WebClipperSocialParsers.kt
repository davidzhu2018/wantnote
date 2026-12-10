package com.davidzhu.wantnote.transfer

import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * 0.36.8：YouTube 与 X (Twitter 推文 + X Articles 长文章) 专用剪藏解析器。
 */
internal object WebClipperSocialParsers {

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    data class ParsedSocialPost(
        val title: String,
        val author: String = "",
        val authorAvatarUrl: String? = null,
        val publishedAt: String = "",
        val bodyMarkdown: String = "",
        val coverImageUrl: String? = null,
        val imageUrls: List<String> = emptyList(),
        val videoUrls: List<String> = emptyList(),
        val subtitleUrl: String? = null,
        val durationSec: Long = 0L,
        val canonicalUrl: String,
        val platformLabel: String,
    )

    // ==================== URL 识别 ====================

    fun extractYouTubeVideoId(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri.path.orEmpty()
        val query = uri.rawQuery.orEmpty()
        return when {
            host == "youtu.be" || host.endsWith(".youtu.be") -> {
                path.trim('/').substringBefore('/').takeIf { isValidYouTubeId(it) }
            }
            host == "youtube.com" || host.endsWith(".youtube.com") -> {
                val vParam = query.split('&')
                    .mapNotNull { kv ->
                        val idx = kv.indexOf('=')
                        if (idx > 0 && kv.substring(0, idx) == "v") kv.substring(idx + 1) else null
                    }
                    .firstOrNull()
                if (vParam != null && isValidYouTubeId(vParam)) return vParam
                val segs = path.trim('/').split('/')
                if (segs.size >= 2 && segs[0] in setOf("shorts", "embed", "live", "v")) {
                    segs[1].takeIf { isValidYouTubeId(it) }
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun isValidYouTubeId(id: String): Boolean =
        id.length in 6..20 && id.all { it.isLetterOrDigit() || it == '_' || it == '-' }

    data class XUrlInfo(val user: String, val id: String, val isArticleUrl: Boolean)

    fun extractXUrlInfo(rawUrl: String): XUrlInfo? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val supported = host == "x.com" || host.endsWith(".x.com") ||
            host == "twitter.com" || host.endsWith(".twitter.com") ||
            host == "fxtwitter.com" || host == "vxtwitter.com" || host == "fixupx.com"
        if (!supported) return null
        val segs = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
        // /{user}/status/{id} 或 /i/web/status/{id}
        val statusIdx = segs.indexOfFirst { it.equals("status", ignoreCase = true) || it.equals("statuses", ignoreCase = true) }
        if (statusIdx >= 0 && statusIdx + 1 < segs.size) {
            val id = segs[statusIdx + 1].filter { it.isDigit() }
            if (id.length >= 6) {
                val user = if (statusIdx >= 1 && segs[0] != "i") segs[0] else "i"
                return XUrlInfo(user = user, id = id, isArticleUrl = false)
            }
        }
        // /{user}/article/{id} 或 /i/article/{id}
        val articleIdx = segs.indexOfFirst { it.equals("article", ignoreCase = true) || it.equals("articles", ignoreCase = true) }
        if (articleIdx >= 0 && articleIdx + 1 < segs.size) {
            val id = segs[articleIdx + 1].filter { it.isDigit() }
            if (id.length >= 6) {
                val user = if (articleIdx >= 1 && segs[0] != "i") segs[0] else "i"
                return XUrlInfo(user = user, id = id, isArticleUrl = true)
            }
        }
        return null
    }

    // ==================== YouTube & YouTube Shorts 剪藏 ====================

    fun isYouTubeShortsUrl(rawUrl: String): Boolean =
        "/shorts/" in rawUrl.trim().lowercase(Locale.ROOT)

    fun fetchYouTube(http: OkHttpClient, rawUrl: String, videoId: String): ParsedSocialPost {
        val isShorts = isYouTubeShortsUrl(rawUrl)
        val canonicalUrl = if (isShorts) {
            "https://www.youtube.com/shorts/$videoId"
        } else {
            "https://www.youtube.com/watch?v=$videoId"
        }
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val platformLabel = if (isShorts) "YouTube Shorts" else "YouTube"

        // 1. 优先通过 YouTube InnerTube API 多客户端降级拉取含直链 MP4 的 playerResponse（同时支持普通视频与 Shorts）
        val innerTubePost = fetchYouTubePlayerViaInnerTube(http, videoId, canonicalUrl, platformLabel)

        // 2. 拉取网页 HTML 补充字幕、发布日期或作为降级兜底
        val html = runCatching {
            val pageUrl = if (isShorts) "$canonicalUrl?hl=zh-CN" else "$watchUrl&hl=zh-CN"
            val req = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")

        val parsedFromHtml = extractYouTubePlayerResponseJson(html)?.let { json ->
            parseYouTubePlayerResponse(json, canonicalUrl, videoId, platformLabel)
        }

        // 合并 InnerTube（优先视频流）与 HTML（补充字幕与发布日期）
        val merged = when {
            innerTubePost != null && parsedFromHtml != null -> innerTubePost.copy(
                title = innerTubePost.title.ifBlank { parsedFromHtml.title },
                author = innerTubePost.author.ifBlank { parsedFromHtml.author },
                publishedAt = innerTubePost.publishedAt.ifBlank { parsedFromHtml.publishedAt },
                bodyMarkdown = innerTubePost.bodyMarkdown.ifBlank { parsedFromHtml.bodyMarkdown },
                coverImageUrl = innerTubePost.coverImageUrl ?: parsedFromHtml.coverImageUrl,
                videoUrls = (innerTubePost.videoUrls + parsedFromHtml.videoUrls).distinct(),
                subtitleUrl = innerTubePost.subtitleUrl ?: parsedFromHtml.subtitleUrl,
                durationSec = if (innerTubePost.durationSec > 0L) innerTubePost.durationSec else parsedFromHtml.durationSec,
                canonicalUrl = canonicalUrl,
                platformLabel = platformLabel,
            )
            innerTubePost != null -> innerTubePost
            parsedFromHtml != null -> parsedFromHtml
            else -> fetchYouTubeOEmbed(http, canonicalUrl, videoId, platformLabel)
                ?: ParsedSocialPost(
                    title = "$platformLabel 视频 ($videoId)",
                    coverImageUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                    canonicalUrl = canonicalUrl,
                    platformLabel = platformLabel,
                )
        }

        // 3. 尝试拉取字幕（可选，失败不影响主流程）
        val transcript = merged.subtitleUrl?.let { subUrl ->
            runCatching {
                val req = Request.Builder().url(subUrl).header("User-Agent", DESKTOP_UA).build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) parseYouTubeCaptionXml(resp.body?.string().orEmpty()) else ""
                }
            }.getOrDefault("")
        }.orEmpty()

        val fullBody = buildString {
            if (merged.bodyMarkdown.isNotBlank()) {
                append("## 视频简介\n\n")
                append(merged.bodyMarkdown.trim())
            }
            if (transcript.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append("## 字幕内容\n\n")
                append(transcript.take(12_000))
                if (transcript.length > 12_000) append("\n\n…（字幕较长，已截断）")
            }
        }
        return merged.copy(bodyMarkdown = fullBody)
    }

    private data class InnerTubeClientProfile(
        val name: String,
        val version: String,
        val userAgent: String,
        val extraContext: Map<String, Any> = emptyMap(),
    )

    private fun fetchYouTubePlayerViaInnerTube(
        http: OkHttpClient,
        videoId: String,
        canonicalUrl: String,
        platformLabel: String,
    ): ParsedSocialPost? {
        val clients = listOf(
            InnerTubeClientProfile(
                name = "ANDROID_VR",
                version = "1.60.19",
                userAgent = "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                extraContext = mapOf(
                    "deviceMake" to "Oculus",
                    "deviceModel" to "Quest 3",
                    "osName" to "Android",
                    "osVersion" to "12L",
                    "androidSdkVersion" to 32,
                ),
            ),
            InnerTubeClientProfile(
                name = "IOS",
                version = "19.29.1",
                userAgent = "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)",
                extraContext = mapOf(
                    "deviceMake" to "Apple",
                    "deviceModel" to "iPhone16,2",
                    "osName" to "iPhone",
                    "osVersion" to "17.5.1.21F90",
                ),
            ),
            InnerTubeClientProfile(
                name = "ANDROID",
                version = "19.29.37",
                userAgent = "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip",
                extraContext = mapOf(
                    "osName" to "Android",
                    "osVersion" to "14",
                    "androidSdkVersion" to 34,
                ),
            ),
        )

        var fallbackMeta: ParsedSocialPost? = null
        for (c in clients) {
            val payload = JSONObject().apply {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                put(
                    "context",
                    JSONObject().apply {
                        put(
                            "client",
                            JSONObject().apply {
                                put("clientName", c.name)
                                put("clientVersion", c.version)
                                put("hl", "zh-CN")
                                put("gl", "US")
                                c.extraContext.forEach { (k, v) -> put(k, v) }
                            },
                        )
                    },
                )
            }
            val parsed = runCatching {
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", c.userAgent)
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://www.youtube.com")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    parseYouTubePlayerResponse(body, canonicalUrl, videoId, platformLabel)
                }
            }.getOrNull()
            if (parsed != null) {
                if (parsed.videoUrls.isNotEmpty()) return parsed
                if (fallbackMeta == null) fallbackMeta = parsed
            }
        }
        return fallbackMeta
    }

    private fun fetchYouTubeOEmbed(
        http: OkHttpClient,
        canonicalUrl: String,
        videoId: String,
        platformLabel: String = "YouTube",
    ): ParsedSocialPost? {
        return runCatching {
            val encoded = URLEncoder.encode(canonicalUrl, "UTF-8")
            val req = Request.Builder()
                .url("https://www.youtube.com/oembed?url=$encoded&format=json")
                .header("User-Agent", DESKTOP_UA)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JSONObject(resp.body?.string().orEmpty())
                ParsedSocialPost(
                    title = obj.optString("title").ifBlank { "$platformLabel 视频 ($videoId)" },
                    author = obj.optString("author_name"),
                    coverImageUrl = obj.optString("thumbnail_url")
                        .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
                    canonicalUrl = canonicalUrl,
                    platformLabel = platformLabel,
                )
            }
        }.getOrNull()
    }

    /** 从 YouTube 网页 HTML 中用括号平衡法提取 ytInitialPlayerResponse JSON。 */
    internal fun extractYouTubePlayerResponseJson(html: String): String? {
        if (html.isBlank()) return null
        val markers = listOf("var ytInitialPlayerResponse = ", "ytInitialPlayerResponse = ")
        val startMarker = markers.firstNotNullOfOrNull { m ->
            val idx = html.indexOf(m)
            if (idx >= 0) idx + m.length else null
        } ?: return null
        val braceStart = html.indexOf('{', startMarker)
        if (braceStart < 0) return null
        var depth = 0
        var inStr = false
        var escaped = false
        for (i in braceStart until html.length) {
            val c = html[i]
            if (inStr) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inStr = false
                }
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) return html.substring(braceStart, i + 1)
                    }
                }
            }
        }
        return null
    }

    /**
     * 从 YouTube playerResponse 的 streamingData 提取可直接下载的 MP4 视频直链（优先含音轨的 muxed MP4）。
     */
    internal fun extractYouTubeVideoUrls(root: JSONObject): List<String> {
        val streaming = root.optJSONObject("streamingData") ?: return emptyList()
        val muxed = mutableListOf<Pair<Int, String>>()
        val formats = streaming.optJSONArray("formats")
        if (formats != null) {
            for (i in 0 until formats.length()) {
                val f = formats.optJSONObject(i) ?: continue
                val url = f.optString("url").trim()
                val mime = f.optString("mimeType").lowercase(Locale.ROOT)
                if (url.startsWith("http") && "video/mp4" in mime) {
                    val height = f.optInt("height", 360)
                    // 优先 720p (<=720)，其次 360p，避免单个文件过大超出下载上限
                    val score = when {
                        height in 480..720 -> 1000 + height
                        height in 240..479 -> 500 + height
                        else -> 200
                    }
                    muxed += (score to url)
                }
            }
        }
        val ordered = muxed.sortedByDescending { it.first }.map { it.second }.toMutableList()

        // 兜底：若 muxed formats 为空，尝试 adaptiveFormats 中的 MP4 流
        if (ordered.isEmpty()) {
            val adaptive = streaming.optJSONArray("adaptiveFormats")
            if (adaptive != null) {
                val fallback = mutableListOf<Pair<Int, String>>()
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val url = f.optString("url").trim()
                    val mime = f.optString("mimeType").lowercase(Locale.ROOT)
                    if (url.startsWith("http") && "video/mp4" in mime) {
                        val height = f.optInt("height", 360)
                        val score = if (height in 360..720) 1000 + height else height
                        fallback += (score to url)
                    }
                }
                ordered += fallback.sortedByDescending { it.first }.map { it.second }.take(2)
            }
        }
        return ordered.distinct()
    }

    internal fun parseYouTubePlayerResponse(
        json: String,
        watchUrl: String,
        videoId: String,
        platformLabel: String = if (isYouTubeShortsUrl(watchUrl)) "YouTube Shorts" else "YouTube",
    ): ParsedSocialPost? {
        return runCatching {
            val root = JSONObject(json)
            val details = root.optJSONObject("videoDetails") ?: return null
            val title = details.optString("title").ifBlank { "$platformLabel 视频 ($videoId)" }
            val author = details.optString("author")
            val desc = details.optString("shortDescription")
            val lengthSec = details.optString("lengthSeconds").toLongOrNull() ?: 0L
            val thumbs = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val cover = if (thumbs != null && thumbs.length() > 0) {
                thumbs.optJSONObject(thumbs.length() - 1)?.optString("url")
            } else {
                null
            } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            val publishDate = root.optJSONObject("microformat")
                ?.optJSONObject("playerMicroformatRenderer")
                ?.optString("publishDate")
                .orEmpty()

            val tracks = root.optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")
            val preferredSubUrl = pickBestCaptionTrackUrl(tracks)
            val videoUrls = extractYouTubeVideoUrls(root)

            ParsedSocialPost(
                title = title,
                author = author,
                publishedAt = publishDate,
                bodyMarkdown = desc,
                coverImageUrl = cover,
                videoUrls = videoUrls,
                subtitleUrl = preferredSubUrl,
                durationSec = lengthSec,
                canonicalUrl = watchUrl,
                platformLabel = platformLabel,
            )
        }.getOrNull()
    }

    private fun pickBestCaptionTrackUrl(tracks: JSONArray?): String? {
        if (tracks == null || tracks.length() == 0) return null
        val list = (0 until tracks.length()).mapNotNull { tracks.optJSONObject(it) }
        val chosen = list.firstOrNull { it.optString("languageCode").startsWith("zh-Hans", ignoreCase = true) }
            ?: list.firstOrNull { it.optString("languageCode").startsWith("zh", ignoreCase = true) }
            ?: list.firstOrNull { it.optString("languageCode").startsWith("en", ignoreCase = true) }
            ?: list.firstOrNull()
        return chosen?.optString("baseUrl")?.takeIf { it.startsWith("http") }
    }

    internal fun parseYouTubeCaptionXml(xml: String): String {
        if (xml.isBlank()) return ""
        val regex = Regex("""(?is)<text[^>]*>(.*?)</text>""")
        val lines = regex.findAll(xml).map { m ->
            unescapeHtmlBasic(m.groupValues[1]).replace(Regex("""\s+"""), " ").trim()
        }.filter { it.isNotEmpty() }.toList()
        return lines.joinToString("\n")
    }

    // ==================== X / Twitter（推文 + X Articles 长文章） ====================

    fun fetchXPost(http: OkHttpClient, rawUrl: String, info: XUrlInfo): ParsedSocialPost {
        val canonical = if (info.isArticleUrl) {
            "https://x.com/${info.user}/article/${info.id}"
        } else {
            "https://x.com/${info.user}/status/${info.id}"
        }

        // 1. 优先使用 FixTweet (api.fxtwitter.com)，原生完整支持普通推文、长推文、引用推文与 X Articles 长文章
        val fxEndpoints = if (info.isArticleUrl) {
            listOf(
                "https://api.fxtwitter.com/${info.user}/status/${info.id}",
                "https://api.fxtwitter.com/i/status/${info.id}",
            )
        } else {
            listOf(
                "https://api.fxtwitter.com/${info.user}/status/${info.id}",
            )
        }
        for (ep in fxEndpoints) {
            val parsed = runCatching {
                val req = Request.Builder()
                    .url(ep)
                    .header("User-Agent", "WantNote/0.36.8 (+https://github.com/davidzhu2018/wantnote)")
                    .header("Accept", "application/json")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    parseFxTwitterJson(resp.body?.string().orEmpty(), canonical)
                }
            }.getOrNull()
            if (parsed != null) return parsed
        }

        // 2. 备用：api.vxtwitter.com
        val vxParsed = runCatching {
            val req = Request.Builder()
                .url("https://api.vxtwitter.com/${info.user}/status/${info.id}")
                .header("User-Agent", "WantNote/0.36.8")
                .header("Accept", "application/json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseVxTwitterJson(resp.body?.string().orEmpty(), canonical)
            }
        }.getOrNull()
        if (vxParsed != null) return vxParsed

        // 3. 兜底：Twitter 官方 Syndication JSON
        val syndParsed = runCatching {
            val req = Request.Builder()
                .url("https://cdn.syndication.twimg.com/tweet-result?id=${info.id}&lang=zh-cn")
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "application/json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                parseSyndicationJson(resp.body?.string().orEmpty(), canonical)
            }
        }.getOrNull()
        if (syndParsed != null) return syndParsed

        throw IllegalStateException("无法获取该 X 推文或文章内容，请检查网络/代理连接或确认该内容为公开可见")
    }

    /** 解析 FxTwitter API JSON（同时支持普通推文、引用推文与 X Articles 长文章）。 */
    internal fun parseFxTwitterJson(rawJson: String, canonicalUrl: String): ParsedSocialPost? {
        return runCatching {
            val root = JSONObject(rawJson)
            val tweet = root.optJSONObject("tweet") ?: return null
            val authorObj = tweet.optJSONObject("author")
            val authorName = authorObj?.optString("name").orEmpty()
            val handle = authorObj?.optString("screen_name").orEmpty()
            val authorAvatar = authorObj?.optString("avatar_url").orEmpty().trim().takeIf { it.startsWith("http") }
            val authorLabel = when {
                authorName.isNotBlank() && handle.isNotBlank() -> "$authorName (@$handle)"
                handle.isNotBlank() -> "@$handle"
                else -> authorName
            }
            val createdAt = tweet.optString("created_at")

            // 1) 若包含 X Article（长文章）
            val article = tweet.optJSONObject("article")
            if (article != null) {
                val artTitle = article.optString("title").ifBlank { "${authorLabel.ifBlank { "X" }} 的文章" }
                val coverUrl = article.optJSONObject("cover_media")
                    ?.optJSONObject("media_info")
                    ?.optString("original_img_url")
                    ?.takeIf { it.startsWith("http") }
                val articleImages = mutableListOf<String>()
                val articleMd = renderXArticleContent(article, articleImages)
                return ParsedSocialPost(
                    title = artTitle,
                    author = authorLabel,
                    authorAvatarUrl = authorAvatar,
                    publishedAt = createdAt,
                    bodyMarkdown = articleMd,
                    coverImageUrl = coverUrl,
                    imageUrls = articleImages,
                    canonicalUrl = tweet.optString("url").ifBlank { canonicalUrl },
                    platformLabel = "X 文章",
                )
            }

            // 2) 普通推文 / 长推文 / 引用推文
            val text = tweet.optString("text").trim()
            val images = mutableListOf<String>()
            val videos = mutableListOf<String>()
            val mediaObj = tweet.optJSONObject("media")
            mediaObj?.optJSONArray("photos")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val u = arr.optJSONObject(i)?.optString("url").orEmpty()
                    if (u.startsWith("http")) images += u
                }
            }
            mediaObj?.optJSONArray("videos")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val u = v.optString("url")
                    if (u.startsWith("http")) {
                        videos += u
                    } else {
                        val thumb = v.optString("thumbnail_url")
                        if (thumb.startsWith("http")) images += thumb
                    }
                }
            }

            val body = buildString {
                if (text.isNotBlank()) append(text)
                val quote = tweet.optJSONObject("quote")
                if (quote != null) {
                    val qAuthor = quote.optJSONObject("author")?.let { qa ->
                        val n = qa.optString("name")
                        val h = qa.optString("screen_name")
                        if (h.isNotBlank()) "$n (@$h)" else n
                    }.orEmpty()
                    val qText = quote.optString("text").trim()
                    if (qText.isNotBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        append("> **引用 $qAuthor**：\n")
                        qText.lineSequence().forEach { line ->
                            append("> ").append(line).append('\n')
                        }
                    }
                    quote.optJSONObject("media")?.optJSONArray("photos")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val u = arr.optJSONObject(i)?.optString("url").orEmpty()
                            if (u.startsWith("http")) images += u
                        }
                    }
                }
            }

            val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val title = when {
                firstLine.isNotBlank() -> firstLine.take(48)
                authorLabel.isNotBlank() -> "$authorLabel 的 X 推文"
                else -> "X 推文"
            }

            ParsedSocialPost(
                title = title,
                author = authorLabel,
                authorAvatarUrl = authorAvatar,
                publishedAt = createdAt,
                bodyMarkdown = body,
                imageUrls = images.distinct(),
                videoUrls = videos.distinct(),
                canonicalUrl = tweet.optString("url").ifBlank { canonicalUrl },
                platformLabel = "X 推文",
            )
        }.getOrNull()
    }

    /** 将 FxTwitter 返回的 X Article Draft.js 结构（blocks + entityMap + media_entities）渲染为 Markdown。 */
    private fun renderXArticleContent(article: JSONObject, outImages: MutableList<String>): String {
        val content = article.optJSONObject("content")
        val blocks = content?.optJSONArray("blocks")
        if (blocks == null || blocks.length() == 0) {
            return article.optString("preview_text").trim()
        }

        // 建立 mediaId -> imageUrl 映射（支持 media_entities 数组或对象）
        val mediaById = HashMap<String, String>()
        article.optJSONArray("media_entities")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val mid = item.optString("media_id").ifBlank { item.optString("id_str") }
                val u = item.optJSONObject("media_info")?.optString("original_img_url")
                    ?.ifBlank { item.optString("url") }.orEmpty()
                if (mid.isNotBlank() && u.startsWith("http")) mediaById[mid] = u
            }
        }
        val entityMap = content.optJSONObject("entityMap")
        val entityArr = content.optJSONArray("entityMap")

        fun resolveEntity(key: String): JSONObject? {
            if (entityMap != null) return entityMap.optJSONObject(key)
            if (entityArr != null) {
                for (i in 0 until entityArr.length()) {
                    val entry = entityArr.optJSONObject(i) ?: continue
                    if (entry.optString("key") == key) return entry.optJSONObject("value")
                }
            }
            return null
        }

        val sb = StringBuilder()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            val type = b.optString("type", "unstyled")
            val text = b.optString("text").trim()
            if (type == "atomic") {
                val ranges = b.optJSONArray("entityRanges")
                if (ranges != null && ranges.length() > 0) {
                    val key = ranges.optJSONObject(0)?.opt("key")?.toString().orEmpty()
                    val ent = resolveEntity(key)
                    val data = ent?.optJSONObject("data")
                    val mediaItems = data?.optJSONArray("mediaItems")
                    if (mediaItems != null && mediaItems.length() > 0) {
                        for (j in 0 until mediaItems.length()) {
                            val mid = mediaItems.optJSONObject(j)?.optString("mediaId").orEmpty()
                            val url = mediaById[mid]
                            if (url != null) {
                                outImages += url
                                sb.append("![图片](").append(url).append(")\n\n")
                            }
                        }
                    } else {
                        val directUrl = data?.optString("url").orEmpty()
                        if (directUrl.startsWith("http")) {
                            sb.append(directUrl).append("\n\n")
                        }
                    }
                }
                continue
            }
            if (text.isEmpty()) continue
            when (type) {
                "header-one" -> sb.append("# ").append(text).append("\n\n")
                "header-two" -> sb.append("## ").append(text).append("\n\n")
                "header-three" -> sb.append("### ").append(text).append("\n\n")
                "unordered-list-item" -> sb.append("- ").append(text).append("\n")
                "ordered-list-item" -> sb.append("1. ").append(text).append("\n")
                "blockquote" -> sb.append("> ").append(text).append("\n\n")
                "code-block" -> sb.append("```\n").append(text).append("\n```\n\n")
                else -> sb.append(text).append("\n\n")
            }
        }
        return sb.toString().trim().ifBlank { article.optString("preview_text").trim() }
    }

    private fun parseVxTwitterJson(rawJson: String, canonicalUrl: String): ParsedSocialPost? {
        return runCatching {
            val root = JSONObject(rawJson)
            val text = root.optString("text").trim()
            val name = root.optString("user_name")
            val handle = root.optString("user_screen_name")
            val authorAvatar = root.optString("user_profile_image_url").trim().takeIf { it.startsWith("http") }
            val author = if (handle.isNotBlank()) "$name (@$handle)" else name
            val images = mutableListOf<String>()
            val videos = mutableListOf<String>()
            root.optJSONArray("media_extended")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val u = m.optString("url")
                    if (!u.startsWith("http")) continue
                    if (m.optString("type") == "video" || m.optString("type") == "gif") videos += u else images += u
                }
            }
            val title = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(48)
                ?: "${author.ifBlank { "X" }} 的推文"
            ParsedSocialPost(
                title = title,
                author = author,
                authorAvatarUrl = authorAvatar,
                publishedAt = root.optString("date"),
                bodyMarkdown = text,
                imageUrls = images,
                videoUrls = videos,
                canonicalUrl = canonicalUrl,
                platformLabel = "X 推文",
            )
        }.getOrNull()
    }

    private fun parseSyndicationJson(rawJson: String, canonicalUrl: String): ParsedSocialPost? {
        return runCatching {
            val root = JSONObject(rawJson)
            val text = root.optString("text").trim()
            if (text.isEmpty()) return null
            val user = root.optJSONObject("user")
            val name = user?.optString("name").orEmpty()
            val handle = user?.optString("screen_name").orEmpty()
            val authorAvatar = user?.optString("profile_image_url_https").orEmpty().trim().takeIf { it.startsWith("http") }
            val author = if (handle.isNotBlank()) "$name (@$handle)" else name
            val images = mutableListOf<String>()
            root.optJSONArray("photos")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val u = arr.optJSONObject(i)?.optString("url").orEmpty()
                    if (u.startsWith("http")) images += u
                }
            }
            ParsedSocialPost(
                title = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(48) ?: "X 推文",
                author = author,
                authorAvatarUrl = authorAvatar,
                publishedAt = root.optString("created_at"),
                bodyMarkdown = text,
                imageUrls = images,
                canonicalUrl = canonicalUrl,
                platformLabel = "X 推文",
            )
        }.getOrNull()
    }

    fun formatDuration(sec: Long): String {
        if (sec <= 0L) return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    private fun unescapeHtmlBasic(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace(Regex("""&#(\d+);""")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
}
