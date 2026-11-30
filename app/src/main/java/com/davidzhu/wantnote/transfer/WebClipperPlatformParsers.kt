package com.davidzhu.wantnote.transfer

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal data class PlatformExtractResult(
    val title: String? = null,
    val contentHtml: String? = null,
    val extraImageUrls: List<String> = emptyList(),
    val extraAudioUrls: List<Pair<String, String>> = emptyList(), // (url, label)
    val extraVideoUrls: List<String> = emptyList(),
)

/**
 * 0.25.0：多平台网页剪藏适配与防盗链 Referer 规则。
 *
 * 覆盖：微信公众号文章、微信公众号贴图（小绿书/图片消息）、小红书、知乎、微博、
 * 今日头条、百度百家号、搜狐、酷安、豆瓣、少数派（防盗链），以及音视频直链提取。
 */
internal object WebClipperPlatformParsers {

    /** 针对常见国内内容平台 CDN 的防盗链 Referer 映射。 */
    fun refererForMedia(mediaUrl: String, pageUrl: String): String {
        val host = runCatching { URI(mediaUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val pageHost = runCatching { URI(pageUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return when {
            "sspai.com" in host || "sspai.com" in pageHost -> "https://sspai.com/"
            "qpic.cn" in host || "qlogo.cn" in host || "wx.qq.com" in host || "mp.weixin.qq.com" in pageHost ->
                "https://mp.weixin.qq.com/"
            "zhimg.com" in host || "zhihu.com" in pageHost -> "https://www.zhihu.com/"
            "sinaimg.cn" in host || "weibo.com" in pageHost || "weibo.cn" in pageHost -> "https://weibo.com/"
            "doubanio.com" in host || "douban.com" in pageHost -> "https://www.douban.com/"
            "xhscdn.com" in host || "xiaohongshu.com" in pageHost || "xhslink.com" in pageHost ->
                "https://www.xiaohongshu.com/"
            "coolapk.com" in host || "coolapk.com" in pageHost -> "https://www.coolapk.com/"
            "toutiao" in host || "pstatp.com" in host || "byteimg.com" in host || "toutiao.com" in pageHost ->
                "https://www.toutiao.com/"
            "bdstatic.com" in host || "baidu.com" in host || "baidu.com" in pageHost ->
                "https://baijiahao.baidu.com/"
            "sohu.com" in host || "itc.cn" in host || "sohu.com" in pageHost -> "https://www.sohu.com/"
            else -> pageUrl
        }
    }

    /** 根据页面 URL 分发对应平台的专用正文/贴图/音视频提取器。 */
    fun extractPlatformSpecific(url: String, rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return when {
            "mp.weixin.qq.com" in host -> extractWeChat(rawHtml, cleanedHtml)
            "xiaohongshu.com" in host || "xhslink.com" in host -> extractXiaohongshu(rawHtml, cleanedHtml)
            "zhihu.com" in host -> extractZhihu(cleanedHtml)
            "weibo.com" in host || "weibo.cn" in host -> extractWeibo(rawHtml, cleanedHtml)
            "toutiao.com" in host -> extractToutiao(rawHtml, cleanedHtml)
            "baijiahao.baidu.com" in host || "mbd.baidu.com" in host || "baidu.com" in host -> extractBaijiahao(cleanedHtml)
            "sohu.com" in host -> extractSohu(cleanedHtml)
            "coolapk.com" in host -> extractCoolapk(rawHtml, cleanedHtml)
            "douban.com" in host -> extractDouban(cleanedHtml)
            "sspai.com" in host -> extractSspai(cleanedHtml)
            else -> PlatformExtractResult()
        }
    }

    private fun extractWeChat(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val jsContent = WebClipperService.extractDivById(cleanedHtml, "js_content")
        val extraImages = mutableListOf<String>()
        val extraAudios = mutableListOf<Pair<String, String>>()
        val extraVideos = mutableListOf<String>()

        // 1. 微信公众号贴图（小绿书 / 图片消息）：图片列表存在 window.picture_page_info_list 或 cdn_url 中
        val picListBlock = Regex(
            """picture_page_info_list\s*=\s*\[(.*?)]\s*\.slice|picture_page_info_list\s*=\s*\[(.*?)]\s*;""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        ).find(rawHtml)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        if (!picListBlock.isNullOrBlank()) {
            Regex("""cdn_url\s*:\s*(?:JsDecode\()?['"]([^'"]+)['"]""")
                .findAll(picListBlock)
                .map { unescapeJsString(it.groupValues[1]) }
                .filter { it.startsWith("http") }
                .forEach { extraImages += it }
        }
        // 兜底：部分贴图页只有 msg_cdn_url 或 share_imageinfo
        if (extraImages.isEmpty() && jsContent.isNullOrBlank()) {
            Regex("""(?:cdn_url|msg_cdn_url)\s*[:=]\s*['"](https?://mmbiz\.qpic\.cn[^'"]+)['"]""")
                .findAll(rawHtml)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { extraImages += it }
        }

        // 2. 微信公众号内嵌音频 (<mpvoice> / <mp-common-mpaudio> 的 voice_encode_fileid)
        Regex("""<mp(?:-common-mpaudio|voice)\b[^>]*>""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .forEach { m ->
                val tag = m.value
                val fileId = WebClipperService.extractHtmlAttr(tag, "voice_encode_fileid")?.trim()
                if (!fileId.isNullOrEmpty()) {
                    val name = WebClipperService.extractHtmlAttr(tag, "name")
                        ?.let(WebClipperService::decodeEntities)
                        ?.trim()
                        .orEmpty()
                        .ifBlank { "微信语音.mp3" }
                    val audioName = if (name.endsWith(".mp3", ignoreCase = true)) name else "$name.mp3"
                    extraAudios += ("https://res.wx.qq.com/voice/getvoice?mediaid=$fileId" to audioName)
                }
            }

        // 3. 微信公众号视频直链（若有 mpvideo url）
        Regex("""['"](https?://mpvideo\.qpic\.cn/[^'"]+\.mp4[^'"]*)['"]""")
            .findAll(rawHtml)
            .map { unescapeJsString(it.groupValues[1]) }
            .forEach { extraVideos += it }

        val descHtml = if (jsContent.isNullOrBlank()) {
            Regex("""var\s+msg_desc\s*=\s*['"]([^'"]+)['"]""").find(rawHtml)?.groupValues?.get(1)
                ?.let { "<p>${unescapeJsString(it)}</p>" }
        } else {
            jsContent
        }

        return PlatformExtractResult(
            contentHtml = descHtml,
            extraImageUrls = extraImages.distinct(),
            extraAudioUrls = extraAudios.distinctBy { it.first },
            extraVideoUrls = extraVideos.distinct(),
        )
    }

    private fun extractXiaohongshu(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val images = mutableListOf<String>()
        val videos = mutableListOf<String>()
        var title: String? = null
        var desc: String? = null

        val stateMatch = Regex("""window\.__INITIAL_STATE__\s*=\s*(\{.*?\})\s*</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(rawHtml)?.groupValues?.get(1)
        if (!stateMatch.isNullOrBlank()) {
            title = Regex(""""title"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(stateMatch)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
            desc = Regex(""""desc"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(stateMatch)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
            Regex(""""(?:urlDefault|urlPre|infoListUrl|url)"\s*:\s*"(https?:\\?/\\?/[^"]*xhscdn\.com[^"]+)"""")
                .findAll(stateMatch)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { images += it }
            Regex(""""(?:masterUrl|originVideoKeyUrl|backupUrls)"\s*:\s*"(https?:\\?/\\?/[^"]*\.mp4[^"]*)"""")
                .findAll(stateMatch)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { videos += it }
        }
        if (images.isEmpty()) {
            Regex("""<meta[^>]+(?:property|name)=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .findAll(rawHtml)
                .map { it.groupValues[1].trim() }
                .filter { it.startsWith("http") }
                .forEach { images += it }
        }
        if (desc.isNullOrBlank()) {
            desc = Regex("""<meta[^>]+name=["']description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(rawHtml)?.groupValues?.get(1)
        }
        val contentHtml = desc?.let { "<p>${it.replace("\n", "<br/>")}</p>" }
            ?: WebClipperService.extractDivByClass(cleanedHtml, "note-content")
        return PlatformExtractResult(
            title = title,
            contentHtml = contentHtml,
            extraImageUrls = images.distinct(),
            extraVideoUrls = videos.distinct(),
        )
    }

    private fun extractZhihu(cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivByClass(cleanedHtml, "Post-RichTextContainer")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "RichContent-inner")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "RichText")
        return PlatformExtractResult(contentHtml = content)
    }

    private fun extractWeibo(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val images = mutableListOf<String>()
        val videos = mutableListOf<String>()
        var textHtml: String? = null

        val renderData = Regex("""\${'$'}render_data\s*=\s*\[(.*?)]\[0]""", RegexOption.DOT_MATCHES_ALL)
            .find(rawHtml)?.groupValues?.get(1)
        if (!renderData.isNullOrBlank()) {
            textHtml = Regex(""""text"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(renderData)?.groupValues?.get(1)
                ?.let(::unescapeJsString)
            Regex(""""url"\s*:\s*"(https?:\\?/\\?/[^"]*sinaimg\.cn[^"]+)"""")
                .findAll(renderData)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { images += it }
            Regex(""""(?:mp4_720p_mp4|mp4_hd_mp4|stream_url_hd|stream_url)"\s*:\s*"(https?:\\?/\\?/[^"]+)"""")
                .findAll(renderData)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { videos += it }
        }
        if (textHtml.isNullOrBlank()) {
            textHtml = WebClipperService.extractDivByClass(cleanedHtml, "weibo-text")
                ?: Regex("""<meta[^>]+name=["']description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(rawHtml)?.groupValues?.get(1)?.let { "<p>$it</p>" }
        }
        return PlatformExtractResult(
            contentHtml = textHtml,
            extraImageUrls = images.distinct(),
            extraVideoUrls = videos.distinct(),
        )
    }

    private fun extractToutiao(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivByClass(cleanedHtml, "article-content")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "tt-article-content")
            ?: run {
                val render = Regex("""<script[^>]+id=["']RENDER_DATA["'][^>]*>(.*?)</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(rawHtml)?.groupValues?.get(1)
                render?.let { encoded ->
                    runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()
                }?.let { decoded ->
                    Regex(""""content"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(decoded)?.groupValues?.get(1)
                        ?.let(::unescapeJsString)
                }
            }
        return PlatformExtractResult(contentHtml = content)
    }

    private fun extractBaijiahao(cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivById(cleanedHtml, "article")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "article-content")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "index-module_articleWrap")
        return PlatformExtractResult(contentHtml = content)
    }

    private fun extractSohu(cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivById(cleanedHtml, "mp-editor")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "article")
        return PlatformExtractResult(contentHtml = content)
    }

    private fun extractCoolapk(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivByClass(cleanedHtml, "feed-message")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "article-content")
            ?: Regex("""<meta[^>]+name=["']description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(rawHtml)?.groupValues?.get(1)?.let { "<p>$it</p>" }
        val images = Regex("""<meta[^>]+(?:property|name)=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml).map { it.groupValues[1].trim() }.filter { it.startsWith("http") }.toList()
        return PlatformExtractResult(contentHtml = content, extraImageUrls = images.distinct())
    }

    private fun extractDouban(cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivById(cleanedHtml, "link-report")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "note")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "review-content")
        return PlatformExtractResult(contentHtml = content)
    }

    private fun extractSspai(cleanedHtml: String): PlatformExtractResult {
        val content = WebClipperService.extractDivByClass(cleanedHtml, "article-body")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "content")
            ?: WebClipperService.extractDivByClass(cleanedHtml, "wangEditor-txt")
        return PlatformExtractResult(contentHtml = content)
    }

    internal fun unescapeJsString(raw: String): String {
        return raw
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\x26amp;", "&")
            .replace("\\x26", "&")
            .replace("\\n", "\n")
            .replace("\\r", "")
            .replace("\\\"", "\"")
            .replace("\\'", "'")
            .replace("\\\\", "\\")
            .let(WebClipperService::decodeEntities)
    }
}
