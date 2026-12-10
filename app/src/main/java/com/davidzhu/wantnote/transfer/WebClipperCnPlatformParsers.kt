package com.davidzhu.wantnote.transfer

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.37.5：豆瓣、知乎、微信视频号、抖音四平台专用剪藏解析器。
 * 统一输出 WebClipperSocialParsers.ParsedSocialPost，由 WebClipperService 自动下载图片/视频并落盘或上传图床。
 */
internal object WebClipperCnPlatformParsers {

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val MOBILE_IOS_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
    private const val WECHAT_MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP1A.240505.005; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/122.0.6261.120 Mobile Safari/537.36 XWEB/1220099 MMWEBSDK/20240404 MicroMessenger/8.0.49.2600(0x28003133) WeChat/arm64 Weixin NetType/WIFI Language/zh_CN"

    // ==================== 平台识别 ====================

    fun isDouyinUrl(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl.trim()).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "douyin.com" || host.endsWith(".douyin.com") ||
            host == "iesdouyin.com" || host.endsWith(".iesdouyin.com")
    }

    fun isWeChatChannelsUrl(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase(Locale.ROOT)
        val host = runCatching { URI(rawUrl.trim()).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return "channels.weixin.qq.com" in host ||
            "finder.video.qq.com" in host ||
            ("weixin.qq.com" in host && "/sph/" in lower)
    }

    fun isZhihuUrl(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl.trim()).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "zhihu.com" || host.endsWith(".zhihu.com")
    }

    fun isDoubanUrl(rawUrl: String): Boolean {
        val host = runCatching { URI(rawUrl.trim()).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return host == "douban.com" || host.endsWith(".douban.com")
    }

    // ==================== 1. 抖音（视频 + 图文 + v.douyin.com 短链） ====================

    fun extractDouyinAwemeId(url: String): Pair<String, Boolean>? {
        val clean = url.trim()
        // /note/{id} 或 /share/note/{id}
        Regex("""/(?:share/)?note/(\d{8,24})""").find(clean)?.let {
            return it.groupValues[1] to true
        }
        // /video/{id} 或 /share/video/{id}
        Regex("""/(?:share/)?video/(\d{8,24})""").find(clean)?.let {
            return it.groupValues[1] to false
        }
        // modal_id={id}
        Regex("""[?&]modal_id=(\d{8,24})""").find(clean)?.let {
            return it.groupValues[1] to false
        }
        return null
    }

    fun fetchDouyin(http: OkHttpClient, rawUrl: String): WebClipperSocialParsers.ParsedSocialPost {
        // 1. 解析 v.douyin.com 短链重定向获取最终 URL 与 aweme_id
        var resolvedUrl = rawUrl.trim()
        var firstHtml = ""
        runCatching {
            val req = Request.Builder()
                .url(resolvedUrl)
                .header("User-Agent", MOBILE_IOS_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            http.newCall(req).execute().use { resp ->
                resolvedUrl = resp.request.url.toString()
                if (resp.isSuccessful) firstHtml = resp.body?.string().orEmpty()
            }
        }

        val idInfo = extractDouyinAwemeId(resolvedUrl) ?: extractDouyinAwemeId(rawUrl)
        val awemeId = idInfo?.first
        val isNote = idInfo?.second ?: false

        // 优先从第一次抓取的 HTML 提取 _ROUTER_DATA / RENDER_DATA
        parseDouyinHtml(firstHtml, resolvedUrl, awemeId)?.let { return it }

        // 2. 若未能直接解析，请求移动端分享页 iesdouyin.com/share/video/{id}/ 或 share/note/{id}/
        if (!awemeId.isNullOrBlank()) {
            val shareUrls = if (isNote) {
                listOf(
                    "https://www.iesdouyin.com/share/note/$awemeId/",
                    "https://www.iesdouyin.com/share/video/$awemeId/",
                )
            } else {
                listOf(
                    "https://www.iesdouyin.com/share/video/$awemeId/",
                    "https://www.iesdouyin.com/share/note/$awemeId/",
                )
            }
            for (shareUrl in shareUrls) {
                val html = runCatching {
                    val req = Request.Builder()
                        .url(shareUrl)
                        .header("User-Agent", MOBILE_IOS_UA)
                        .header("Referer", "https://www.douyin.com/")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                    }
                }.getOrDefault("")
                parseDouyinHtml(html, shareUrl, awemeId)?.let { return it }
            }
        }

        // 3. 兜底返回基本元信息
        val title = extractMeta(firstHtml, "og:title")
            ?: extractHtmlTitle(firstHtml)
            ?: "抖音作品${awemeId?.let { " ($it)" }.orEmpty()}"
        val desc = extractMeta(firstHtml, "og:description") ?: extractMeta(firstHtml, "description") ?: ""
        val cover = extractMeta(firstHtml, "og:image")
        return WebClipperSocialParsers.ParsedSocialPost(
            title = title.take(80),
            bodyMarkdown = desc,
            coverImageUrl = cover,
            canonicalUrl = resolvedUrl,
            platformLabel = "抖音",
        )
    }

    internal fun parseDouyinHtml(
        html: String,
        canonicalUrl: String,
        awemeId: String? = null,
    ): WebClipperSocialParsers.ParsedSocialPost? {
        if (html.isBlank()) return null
        // 方式 A：window._ROUTER_DATA = {...}
        extractBalancedJsonAfterMarker(html, "window._ROUTER_DATA = ")
            ?: extractBalancedJsonAfterMarker(html, "window._ROUTER_DATA=")
            ?.let { raw -> parseDouyinRouterDataJson(raw, canonicalUrl, awemeId)?.let { return it } }

        val routerJson = extractBalancedJsonAfterMarker(html, "window._ROUTER_DATA = ")
            ?: extractBalancedJsonAfterMarker(html, "window._ROUTER_DATA=")
        if (!routerJson.isNullOrBlank()) {
            parseDouyinRouterDataJson(routerJson, canonicalUrl, awemeId)?.let { return it }
        }

        // 方式 B：<script id="RENDER_DATA">URL-encoded JSON</script>
        val renderRaw = Regex(
            """<script[^>]+id=["']RENDER_DATA["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(html)?.groupValues?.get(1)?.trim()
        if (!renderRaw.isNullOrBlank()) {
            val decoded = runCatching { URLDecoder.decode(renderRaw, "UTF-8") }.getOrDefault(renderRaw)
            parseDouyinRouterDataJson(decoded, canonicalUrl, awemeId)?.let { return it }
        }
        return null
    }

    internal fun parseDouyinRouterDataJson(
        rawJson: String,
        canonicalUrl: String,
        awemeId: String? = null,
    ): WebClipperSocialParsers.ParsedSocialPost? {
        return runCatching {
            val root = JSONObject(rawJson)
            val item = findDouyinItemObject(root) ?: return null
            val desc = item.optString("desc").trim()
            val authorObj = item.optJSONObject("author")
            val author = authorObj?.optString("nickname").orEmpty().trim()
            val authorAvatar = firstUrlFromList(authorObj?.optJSONObject("avatar_thumb")?.optJSONArray("url_list"))
                ?: firstUrlFromList(authorObj?.optJSONObject("avatar_medium")?.optJSONArray("url_list"))
                ?: firstUrlFromList(authorObj?.optJSONObject("avatar_larger")?.optJSONArray("url_list"))
            val createTimeSec = item.optLong("create_time", 0L)
            val publishedAt = if (createTimeSec > 0L) formatEpochDate(createTimeSec) else ""
            val durationMs = item.optLong("duration", 0L)
                .takeIf { it > 0L }
                ?: item.optJSONObject("video")?.optLong("duration", 0L) ?: 0L
            val durationSec = if (durationMs > 1000L) durationMs / 1000L else durationMs

            val videoObj = item.optJSONObject("video")
            val cover = firstUrlFromList(videoObj?.optJSONObject("origin_cover")?.optJSONArray("url_list"))
                ?: firstUrlFromList(videoObj?.optJSONObject("cover")?.optJSONArray("url_list"))

            // 无水印视频地址优先（/playwm/ -> /play/）
            val rawPlayUrls = mutableListOf<String>()
            val playAddr = videoObj?.optJSONObject("play_addr")
            val urlList = playAddr?.optJSONArray("url_list")
            if (urlList != null) {
                for (i in 0 until urlList.length()) {
                    val u = urlList.optString(i).trim()
                    if (u.startsWith("http")) {
                        val noWm = u.replace("/playwm/", "/play/")
                        if (noWm != u) rawPlayUrls += noWm
                        rawPlayUrls += u
                    }
                }
            }
            val playUri = playAddr?.optString("uri").orEmpty().trim()
            if (playUri.isNotBlank() && !playUri.startsWith("http")) {
                rawPlayUrls += "https://aweme.snssdk.com/aweme/v1/play/?video_id=$playUri&ratio=720p&line=0"
            }

            // 抖音图文（images 数组）
            val imageUrls = mutableListOf<String>()
            val imagesArr = item.optJSONArray("images")
            if (imagesArr != null) {
                for (i in 0 until imagesArr.length()) {
                    val imgObj = imagesArr.optJSONObject(i) ?: continue
                    val u = firstUrlFromList(imgObj.optJSONArray("url_list"))
                        ?: firstUrlFromList(imgObj.optJSONArray("download_url_list"))
                    if (!u.isNullOrBlank()) imageUrls += u
                }
            }

            val title = desc.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(60)
                ?: if (author.isNotBlank()) "${author}的抖音作品" else "抖音作品${awemeId?.let { " ($it)" }.orEmpty()}"

            WebClipperSocialParsers.ParsedSocialPost(
                title = title,
                author = author,
                authorAvatarUrl = authorAvatar,
                publishedAt = publishedAt,
                bodyMarkdown = desc,
                coverImageUrl = cover,
                imageUrls = imageUrls.distinct(),
                videoUrls = rawPlayUrls.distinct(),
                durationSec = durationSec,
                canonicalUrl = canonicalUrl,
                platformLabel = if (imageUrls.isNotEmpty() && rawPlayUrls.isEmpty()) "抖音图文" else "抖音",
            )
        }.getOrNull()
    }

    private fun findDouyinItemObject(node: Any?): JSONObject? {
        when (node) {
            is JSONObject -> {
                // 直接匹配 item_list[0] 或 aweme_detail
                node.optJSONArray("item_list")?.optJSONObject(0)?.let { cand ->
                    if (cand.has("desc") || cand.has("video") || cand.has("images")) return cand
                }
                node.optJSONObject("aweme_detail")?.let { cand ->
                    if (cand.has("desc") || cand.has("video") || cand.has("images")) return cand
                }
                if (node.has("aweme_id") && (node.has("desc") || node.has("video") || node.has("images"))) {
                    return node
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    findDouyinItemObject(node.opt(k))?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findDouyinItemObject(node.opt(i))?.let { return it }
                }
            }
        }
        return null
    }

    // ==================== 2. 微信视频号 ====================

    fun fetchWeChatChannels(http: OkHttpClient, rawUrl: String): WebClipperSocialParsers.ParsedSocialPost {
        var finalUrl = rawUrl.trim()
        var html = ""
        // 优先用微信内置浏览器 UA 请求（支持 /sph/ 短链重定向），失败则回退桌面 UA
        for (ua in listOf(WECHAT_MOBILE_UA, DESKTOP_UA)) {
            val fetched = runCatching {
                val req = Request.Builder()
                    .url(finalUrl)
                    .header("User-Agent", ua)
                    .header("Referer", "https://channels.weixin.qq.com/")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .build()
                http.newCall(req).execute().use { resp ->
                    finalUrl = resp.request.url.toString()
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
            }.getOrDefault("")
            if (fetched.isNotBlank()) {
                html = fetched
                val parsed = parseWeChatChannelsHtml(html, finalUrl)
                if (parsed.videoUrls.isNotEmpty() || parsed.bodyMarkdown.isNotBlank() || parsed.coverImageUrl != null) {
                    return parsed
                }
            }
        }
        return parseWeChatChannelsHtml(html, finalUrl)
    }

    internal fun parseWeChatChannelsHtml(
        rawHtml: String,
        canonicalUrl: String,
    ): WebClipperSocialParsers.ParsedSocialPost {
        val images = mutableListOf<String>()
        val videos = mutableListOf<String>()

        val ogTitle = extractMeta(rawHtml, "og:title")
        val ogDesc = extractMeta(rawHtml, "og:description") ?: extractMeta(rawHtml, "description")
        val htmlTitle = extractHtmlTitle(rawHtml)

        var author = Regex(""""(?:nickname|author|finderNickname)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
            .find(rawHtml)?.groupValues?.get(1)?.let(WebClipperPlatformParsers::unescapeJsString)?.trim().orEmpty()
        if (author.isBlank()) {
            author = extractMeta(rawHtml, "author").orEmpty()
        }
        val authorAvatar = Regex(""""(?:headUrl|headImgUrl|finderHeadUrl|avatarUrl|avatar)"\s*:\s*"(https?:\\?/\\?/[^"\s]+)"""")
            .find(rawHtml)?.groupValues?.get(1)?.let(WebClipperPlatformParsers::unescapeJsString)?.trim()
            ?.takeIf { it.startsWith("http") }

        val jsonDesc = Regex(""""(?:description|desc|content)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
            .find(rawHtml)?.groupValues?.get(1)?.let(WebClipperPlatformParsers::unescapeJsString)?.trim()

        // 提取视频直链
        Regex("""<meta[^>]+(?:property|name)=["']og:video(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .map { WebClipperService.decodeEntities(it.groupValues[1]).trim() }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

        Regex("""['"](https?:\\?/\\?/(?:finder\.video\.qq\.com|mpvideo\.qpic\.cn)[^'"\s\\]+)['"]""")
            .findAll(rawHtml)
            .map { WebClipperPlatformParsers.unescapeJsString(it.groupValues[1]) }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

        Regex(""""(?:video_url|videoUrl|mediaUrl|url)"\s*:\s*"(https?:\\?/\\?/[^"]+(?:\.mp4|finder\.video\.qq\.com|mpvideo\.qpic\.cn)[^"]*)"""")
            .findAll(rawHtml)
            .map { WebClipperPlatformParsers.unescapeJsString(it.groupValues[1]) }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

        // 封面图
        extractMeta(rawHtml, "og:image")?.takeIf { it.startsWith("http") }?.let { images += it }
        Regex(""""(?:coverUrl|thumbUrl|fullThumbUrl|cover_url)"\s*:\s*"(https?:\\?/\\?/[^"]+)"""")
            .findAll(rawHtml)
            .map { WebClipperPlatformParsers.unescapeJsString(it.groupValues[1]) }
            .filter { it.startsWith("http") }
            .forEach { images += it }

        val title = ogTitle?.takeIf { it.isNotBlank() && it != "微信视频号" }
            ?: jsonDesc?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(60)
            ?: htmlTitle?.takeIf { it.isNotBlank() }
            ?: if (author.isNotBlank()) "${author}的微信视频号" else "微信视频号"

        val body = buildString {
            val descText = ogDesc?.takeIf { it.isNotBlank() } ?: jsonDesc.orEmpty()
            if (descText.isNotBlank()) {
                append(descText.trim())
            }
            if (videos.isEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append("> 注：该视频号链接受微信客户端访问限制，未能直接提取无鉴权视频流，已保留封面、简介与原视频链接。")
            }
        }

        return WebClipperSocialParsers.ParsedSocialPost(
            title = title,
            author = author,
            authorAvatarUrl = authorAvatar,
            bodyMarkdown = body,
            coverImageUrl = images.firstOrNull(),
            imageUrls = images.drop(1).distinct(),
            videoUrls = videos.distinct(),
            canonicalUrl = canonicalUrl,
            platformLabel = "微信视频号",
        )
    }

    // ==================== 3. 知乎（专栏文章 / 回答 / 问题 / 想法 / 视频） ====================

    fun fetchZhihu(http: OkHttpClient, rawUrl: String): WebClipperSocialParsers.ParsedSocialPost {
        val cleanUrl = rawUrl.trim()

        // 1. 尝试知乎公开 v4 API（对专栏/回答/想法/视频更稳定，避免登录墙）
        fetchZhihuViaApi(http, cleanUrl)?.let { return it }

        // 2. 回退抓取网页 HTML（优先解析 js-initialData JSON，其次解析 RichText HTML）
        val html = runCatching {
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://www.zhihu.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")

        parseZhihuHtml(html, cleanUrl)?.let { return it }

        return WebClipperSocialParsers.ParsedSocialPost(
            title = extractMeta(html, "og:title") ?: extractHtmlTitle(html) ?: "知乎内容",
            bodyMarkdown = extractMeta(html, "og:description") ?: extractMeta(html, "description") ?: "",
            coverImageUrl = extractMeta(html, "og:image"),
            canonicalUrl = cleanUrl,
            platformLabel = "知乎",
        )
    }

    private fun fetchZhihuViaApi(http: OkHttpClient, url: String): WebClipperSocialParsers.ParsedSocialPost? {
        // 专栏：zhuanlan.zhihu.com/p/{id}
        Regex("""zhuanlan\.zhihu\.com/p/(\d+)""").find(url)?.let { m ->
            val id = m.groupValues[1]
            val json = fetchJson(http, "https://www.zhihu.com/api/v4/articles/$id", "https://zhuanlan.zhihu.com/p/$id")
            if (!json.isNullOrBlank()) {
                parseZhihuArticleJson(json, "https://zhuanlan.zhihu.com/p/$id")?.let { return it }
            }
        }
        // 回答：zhihu.com/question/{qid}/answer/{aid}
        Regex("""zhihu\.com/question/(\d+)/answer/(\d+)""").find(url)?.let { m ->
            val qid = m.groupValues[1]
            val aid = m.groupValues[2]
            val apiUrl = "https://www.zhihu.com/api/v4/answers/$aid?include=content,question,author,created_time,updated_time"
            val json = fetchJson(http, apiUrl, "https://www.zhihu.com/question/$qid/answer/$aid")
            if (!json.isNullOrBlank()) {
                parseZhihuAnswerJson(json, "https://www.zhihu.com/question/$qid/answer/$aid")?.let { return it }
            }
        }
        // 想法：zhihu.com/pin/{id}
        Regex("""zhihu\.com/pin/(\d+)""").find(url)?.let { m ->
            val id = m.groupValues[1]
            val json = fetchJson(http, "https://www.zhihu.com/api/v4/pins/$id", "https://www.zhihu.com/pin/$id")
            if (!json.isNullOrBlank()) {
                parseZhihuPinJson(json, "https://www.zhihu.com/pin/$id")?.let { return it }
            }
        }
        return null
    }

    internal fun parseZhihuArticleJson(rawJson: String, canonicalUrl: String): WebClipperSocialParsers.ParsedSocialPost? {
        return runCatching {
            val obj = JSONObject(rawJson)
            val title = obj.optString("title").trim()
            val contentHtml = obj.optString("content").trim()
            if (title.isBlank() && contentHtml.isBlank()) return null
            val authorObj = obj.optJSONObject("author")
            val author = authorObj?.optString("name").orEmpty().trim()
            val authorAvatar = authorObj?.optString("avatar_url").orEmpty().trim()
                .ifBlank { authorObj?.optString("avatar_url_template").orEmpty().replace("{size}", "xl").trim() }
                .takeIf { it.startsWith("http") }
            val created = obj.optLong("created", 0L)
            val cover = obj.optString("image_url").trim().takeIf { it.startsWith("http") }
            val (md, imgs) = htmlFragmentToMarkdownAndImages(contentHtml)
            WebClipperSocialParsers.ParsedSocialPost(
                title = title.ifBlank { "知乎专栏" },
                author = author,
                authorAvatarUrl = authorAvatar,
                publishedAt = if (created > 0L) formatEpochDate(created) else "",
                bodyMarkdown = md,
                coverImageUrl = cover,
                imageUrls = imgs,
                canonicalUrl = canonicalUrl,
                platformLabel = "知乎专栏",
            )
        }.getOrNull()
    }

    internal fun parseZhihuAnswerJson(rawJson: String, canonicalUrl: String): WebClipperSocialParsers.ParsedSocialPost? {
        return runCatching {
            val obj = JSONObject(rawJson)
            val contentHtml = obj.optString("content").trim()
            if (contentHtml.isBlank()) return null
            val qTitle = obj.optJSONObject("question")?.optString("title").orEmpty().trim()
            val authorObj = obj.optJSONObject("author")
            val author = authorObj?.optString("name").orEmpty().trim()
            val authorAvatar = authorObj?.optString("avatar_url").orEmpty().trim()
                .ifBlank { authorObj?.optString("avatar_url_template").orEmpty().replace("{size}", "xl").trim() }
                .takeIf { it.startsWith("http") }
            val created = obj.optLong("created_time", 0L)
            val (md, imgs) = htmlFragmentToMarkdownAndImages(contentHtml)
            WebClipperSocialParsers.ParsedSocialPost(
                title = qTitle.ifBlank { if (author.isNotBlank()) "${author}的知乎回答" else "知乎回答" },
                author = author,
                authorAvatarUrl = authorAvatar,
                publishedAt = if (created > 0L) formatEpochDate(created) else "",
                bodyMarkdown = md,
                imageUrls = imgs,
                canonicalUrl = canonicalUrl,
                platformLabel = "知乎回答",
            )
        }.getOrNull()
    }

    internal fun parseZhihuPinJson(rawJson: String, canonicalUrl: String): WebClipperSocialParsers.ParsedSocialPost? {
        return runCatching {
            val obj = JSONObject(rawJson)
            val author = obj.optJSONObject("author")?.optString("name").orEmpty().trim()
            val created = obj.optLong("created", 0L)
            val contentArr = obj.optJSONArray("content")
            val textParts = mutableListOf<String>()
            val imgs = mutableListOf<String>()
            if (contentArr != null) {
                for (i in 0 until contentArr.length()) {
                    val item = contentArr.optJSONObject(i) ?: continue
                    when (item.optString("type")) {
                        "text" -> {
                            val raw = item.optString("content").trim()
                            if (raw.isNotBlank()) textParts += htmlFragmentToMarkdownAndImages(raw).first
                        }
                        "image" -> {
                            val u = item.optString("url").trim()
                            if (u.startsWith("http")) imgs += u
                        }
                    }
                }
            }
            val body = textParts.joinToString("\n\n")
            if (body.isBlank() && imgs.isEmpty()) return null
            val title = body.lineSequence().firstOrNull { it.isNotBlank() }?.take(60)
                ?: if (author.isNotBlank()) "${author}的知乎想法" else "知乎想法"
            WebClipperSocialParsers.ParsedSocialPost(
                title = title,
                author = author,
                publishedAt = if (created > 0L) formatEpochDate(created) else "",
                bodyMarkdown = body,
                imageUrls = imgs.distinct(),
                canonicalUrl = canonicalUrl,
                platformLabel = "知乎想法",
            )
        }.getOrNull()
    }

    internal fun parseZhihuHtml(html: String, canonicalUrl: String): WebClipperSocialParsers.ParsedSocialPost? {
        if (html.isBlank()) return null
        // 优先从 <script id="js-initialData"> 解析
        val initRaw = Regex(
            """<script[^>]+id=["']js-initialData["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(html)?.groupValues?.get(1)?.trim()
        if (!initRaw.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(initRaw)
                val entities = root.optJSONObject("initialState")?.optJSONObject("entities")
                if (entities != null) {
                    val articles = entities.optJSONObject("articles")
                    if (articles != null && articles.length() > 0) {
                        val firstKey = articles.keys().next()
                        parseZhihuArticleJson(articles.getJSONObject(firstKey).toString(), canonicalUrl)?.let { return it }
                    }
                    val answers = entities.optJSONObject("answers")
                    if (answers != null && answers.length() > 0) {
                        val firstKey = answers.keys().next()
                        parseZhihuAnswerJson(answers.getJSONObject(firstKey).toString(), canonicalUrl)?.let { return it }
                    }
                }
            }
        }
        // HTML 正文提取兜底
        val contentHtml = WebClipperService.extractDivByClass(html, "Post-RichTextContainer")
            ?: WebClipperService.extractDivByClass(html, "RichContent-inner")
            ?: WebClipperService.extractDivByClass(html, "RichText")
            ?: return null
        val (md, imgs) = htmlFragmentToMarkdownAndImages(contentHtml)
        if (md.isBlank() && imgs.isEmpty()) return null
        val title = (extractMeta(html, "og:title") ?: extractHtmlTitle(html) ?: "知乎内容")
            .replace(Regex("""\s*[-–—|]\s*知乎.*$"""), "")
            .trim()
        return WebClipperSocialParsers.ParsedSocialPost(
            title = title.ifBlank { "知乎内容" },
            bodyMarkdown = md,
            coverImageUrl = extractMeta(html, "og:image"),
            imageUrls = imgs,
            canonicalUrl = canonicalUrl,
            platformLabel = "知乎",
        )
    }

    // ==================== 4. 豆瓣（书影音条目 / 小组 / 长评 / 日记 / 广播） ====================

    fun fetchDouban(http: OkHttpClient, rawUrl: String): WebClipperSocialParsers.ParsedSocialPost {
        val cleanUrl = rawUrl.trim()
        val html = runCatching {
            val req = Request.Builder()
                .url(cleanUrl)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", "https://www.douban.com/")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")

        parseDoubanHtml(html, cleanUrl)?.let { return it }

        // 移动端页面兜底
        val mobileUrl = cleanUrl.replace(Regex("""https?://(?:www|movie|book|music)\.douban\.com"""), "https://m.douban.com")
        if (mobileUrl != cleanUrl) {
            val mHtml = runCatching {
                val req = Request.Builder()
                    .url(mobileUrl)
                    .header("User-Agent", MOBILE_IOS_UA)
                    .header("Referer", "https://m.douban.com/")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
            }.getOrDefault("")
            parseDoubanHtml(mHtml, cleanUrl)?.let { return it }
        }

        return WebClipperSocialParsers.ParsedSocialPost(
            title = (extractMeta(html, "og:title") ?: extractHtmlTitle(html) ?: "豆瓣内容")
                .replace(Regex("""\s*\(豆瓣\)\s*$"""), "").trim(),
            bodyMarkdown = extractMeta(html, "og:description") ?: extractMeta(html, "description") ?: "",
            coverImageUrl = extractMeta(html, "og:image"),
            canonicalUrl = cleanUrl,
            platformLabel = "豆瓣",
        )
    }

    internal fun parseDoubanHtml(html: String, canonicalUrl: String): WebClipperSocialParsers.ParsedSocialPost? {
        if (html.isBlank()) return null

        val lowerUrl = canonicalUrl.lowercase(Locale.ROOT)
        val rawTitle = (extractMeta(html, "og:title") ?: extractHtmlTitle(html) ?: "")
            .replace(Regex("""\s*\(豆瓣\)\s*$"""), "")
            .replace(Regex("""\s*-\s*豆瓣.*$"""), "")
            .trim()
        val cover = extractMeta(html, "og:image")?.takeIf { it.startsWith("http") }

        // 提取 JSON-LD 结构化信息（豆瓣书影音条目与长评通常内置 ld+json）
        var ldRating = ""
        var ldAuthor = ""
        var ldDate = ""
        var ldDesc = ""
        val ldMatches = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).findAll(html)
        for (m in ldMatches) {
            runCatching {
                val obj = JSONObject(m.groupValues[1].trim())
                val ratingVal = obj.optJSONObject("aggregateRating")?.optString("ratingValue").orEmpty().trim()
                val ratingCnt = obj.optJSONObject("aggregateRating")?.optString("ratingCount").orEmpty().trim()
                if (ratingVal.isNotBlank()) {
                    ldRating = if (ratingCnt.isNotBlank()) "豆瓣评分 $ratingVal（$ratingCnt 人评价）" else "豆瓣评分 $ratingVal"
                }
                if (ldAuthor.isBlank()) {
                    val a = obj.opt("author")
                    ldAuthor = when (a) {
                        is JSONObject -> a.optString("name")
                        is JSONArray -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") }
                            .filter { it.isNotBlank() }.joinToString(" / ")
                        else -> ""
                    }.trim()
                }
                if (ldDate.isBlank()) ldDate = obj.optString("datePublished").trim()
                if (ldDesc.isBlank()) ldDesc = obj.optString("description").trim()
            }
        }

        // 正文容器优先级：小组帖子 -> 长评 -> 日记 -> 书影音简介 -> 广播
        val contentHtml = WebClipperService.extractDivByClass(html, "topic-richtext")
            ?: WebClipperService.extractDivByClass(html, "review-content")
            ?: WebClipperService.extractDivById(html, "link-report")
            ?: WebClipperService.extractDivByClass(html, "note")
            ?: WebClipperService.extractDivByClass(html, "status-saying")

        val (bodyMdFromHtml, imgs) = if (!contentHtml.isNullOrBlank()) {
            htmlFragmentToMarkdownAndImages(contentHtml)
        } else {
            "" to emptyList()
        }

        val ogDesc = extractMeta(html, "og:description") ?: extractMeta(html, "description") ?: ""
        val bodyText = bodyMdFromHtml.ifBlank { ldDesc.ifBlank { ogDesc } }
        if (rawTitle.isBlank() && bodyText.isBlank()) return null

        val finalBody = buildString {
            if (ldRating.isNotBlank()) {
                append("**").append(ldRating).append("**\n\n")
            }
            if (bodyText.isNotBlank()) {
                append(bodyText.trim())
            }
        }

        val label = when {
            "/group/topic/" in lowerUrl -> "豆瓣小组"
            "/review/" in lowerUrl -> "豆瓣长评"
            "/note/" in lowerUrl -> "豆瓣日记"
            "book.douban.com" in lowerUrl -> "豆瓣读书"
            "movie.douban.com" in lowerUrl -> "豆瓣电影"
            "music.douban.com" in lowerUrl -> "豆瓣音乐"
            else -> "豆瓣"
        }

        return WebClipperSocialParsers.ParsedSocialPost(
            title = rawTitle.ifBlank { label },
            author = ldAuthor,
            publishedAt = ldDate,
            bodyMarkdown = finalBody,
            coverImageUrl = cover,
            imageUrls = imgs.filterNot { it == cover }.distinct(),
            canonicalUrl = canonicalUrl,
            platformLabel = label,
        )
    }

    // ==================== 公共工具函数 ====================

    private fun fetchJson(http: OkHttpClient, url: String, referer: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DESKTOP_UA)
                .header("Referer", referer)
                .header("Accept", "application/json, text/plain, */*")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string()?.takeIf { it.trimStart().startsWith("{") } else null
            }
        }.getOrNull()
    }

    internal fun extractBalancedJsonAfterMarker(html: String, marker: String): String? {
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        val braceStart = html.indexOf('{', idx + marker.length)
        if (braceStart < 0) return null
        var depth = 0
        var inStr = false
        var escaped = false
        for (i in braceStart until html.length) {
            val c = html[i]
            if (inStr) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inStr = false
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

    private fun firstUrlFromList(arr: JSONArray?): String? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val u = arr.optString(i).trim()
            if (u.startsWith("http")) return u
        }
        return null
    }

    private fun extractMeta(html: String, key: String): String? {
        val patterns = listOf(
            Regex("""<meta[^>]+(?:property|name)=["']${Regex.escape(key)}["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']${Regex.escape(key)}["']""", RegexOption.IGNORE_CASE),
        )
        for (r in patterns) {
            r.find(html)?.groupValues?.get(1)?.let {
                val decoded = WebClipperService.decodeEntities(it).trim()
                if (decoded.isNotBlank()) return decoded
            }
        }
        return null
    }

    private fun extractHtmlTitle(html: String): String? =
        Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)?.let(WebClipperService::decodeEntities)
            ?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf { it.isNotBlank() }

    private fun formatEpochDate(epochSec: Long): String = runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(epochSec * 1000L))
    }.getOrDefault("")

    /**
     * 将 HTML 片段转为干净 Markdown，并提取内嵌图片 URL 列表（保留 img 占位以便 WebClipperService 自动下载替换）。
     */
    internal fun htmlFragmentToMarkdownAndImages(html: String): Pair<String, List<String>> {
        if (html.isBlank()) return "" to emptyList()
        val images = mutableListOf<String>()
        var s = html
            .replace(Regex("""(?is)<script[^>]*>.*?</script>"""), "")
            .replace(Regex("""(?is)<style[^>]*>.*?</style>"""), "")
            .replace(Regex("""(?is)<noscript[^>]*>(.*?)</noscript>"""), "$1")

        // 图片提取与占位
        s = Regex("""(?is)<img[^>]+>""").replace(s) { m ->
            val tag = m.value
            val url = Regex("""(?:data-original|data-actualsrc|data-src|src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(tag)?.groupValues?.get(1)?.let(WebClipperService::decodeEntities)?.trim()
                ?.let { if (it.startsWith("//")) "https:$it" else it }
            if (!url.isNullOrBlank() && url.startsWith("http") && !url.startsWith("data:")) {
                images += url
                "\n\n![图片]($url)\n\n"
            } else {
                ""
            }
        }

        // 标题、引用、列表、段落换行
        s = s
            .replace(Regex("""(?is)<h1[^>]*>(.*?)</h1>"""), "\n\n# $1\n\n")
            .replace(Regex("""(?is)<h2[^>]*>(.*?)</h2>"""), "\n\n## $1\n\n")
            .replace(Regex("""(?is)<h3[^>]*>(.*?)</h3>"""), "\n\n### $1\n\n")
            .replace(Regex("""(?is)<blockquote[^>]*>(.*?)</blockquote>"""), "\n\n> $1\n\n")
            .replace(Regex("""(?is)<li[^>]*>(.*?)</li>"""), "\n- $1")
            .replace(Regex("""(?is)<br\s*/?>"""), "\n")
            .replace(Regex("""(?is)</p\s*>"""), "\n\n")
            .replace(Regex("""(?is)</div\s*>"""), "\n")
            .replace(Regex("""(?is)<strong[^>]*>(.*?)</strong>"""), "**$1**")
            .replace(Regex("""(?is)<b[^>]*>(.*?)</b>"""), "**$1**")
            .replace(Regex("""(?is)<a[^>]+href=["'](https?://[^"']+)["'][^>]*>(.*?)</a>"""), "[$2]($1)")
            .replace(Regex("""(?is)<[^>]+>"""), "")

        val cleaned = WebClipperService.decodeEntities(s)
            .lines()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        return cleaned to images.distinct()
    }
}
