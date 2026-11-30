package com.davidzhu.wantnote.transfer

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

internal data class PlatformExtractResult(
    val title: String? = null,
    val contentHtml: String? = null,
    val extraImageUrls: List<String> = emptyList(),
    val extraAudioUrls: List<Pair<String, String>> = emptyList(), // (url, label)
    val extraVideoUrls: List<String> = emptyList(),
)

/**
 * 0.25.1：多平台网页剪藏适配与防盗链 Referer 规则。
 *
 * 覆盖：微信公众号文章（含语音修复）、微信公众号贴图（小绿书）、微信视频号、小宇宙播客、
 * 小红书、知乎、微博、今日头条、百度百家号、搜狐、酷安、豆瓣、少数派（防盗链）。
 */
internal object WebClipperPlatformParsers {

    /** 0.25.2：检测明确不支持剪藏的链接（如微信视频号），返回中文提示；支持则返回 null。 */
    fun unsupportedReasonFor(url: String): String? {
        val lower = url.trim().lowercase(Locale.ROOT)
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        if ("channels.weixin.qq.com" in host ||
            "finder.video.qq.com" in host ||
            (("weixin.qq.com" in host) && "/sph/" in lower)
        ) {
            return "暂不支持剪藏微信视频号链接"
        }
        return null
    }

    /** 针对常见国内内容平台 CDN 的防盗链 Referer 映射。 */
    fun refererForMedia(mediaUrl: String, pageUrl: String): String {
        val host = runCatching { URI(mediaUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val pageHost = runCatching { URI(pageUrl).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        return when {
            "sspai.com" in host || "sspai.com" in pageHost -> "https://sspai.com/"
            "xyzcdn.net" in host || "xiaoyuzhoufm.com" in pageHost || "xyzfm.link" in pageHost ->
                "https://www.xiaoyuzhoufm.com/"
            "finder.video.qq.com" in host || "channels.weixin.qq.com" in pageHost ->
                "https://channels.weixin.qq.com/"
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
            "xiaoyuzhoufm.com" in host || "xyzfm.link" in host -> extractXiaoyuzhou(rawHtml, cleanedHtml)
            "channels.weixin.qq.com" in host || "finder.video.qq.com" in host ||
                ("weixin.qq.com" in host && "/sph/" in url.lowercase(Locale.ROOT)) ->
                extractWeChatChannels(rawHtml, cleanedHtml)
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

    /** 小宇宙播客单集：从 __NEXT_DATA__ 与 og:audio 提取音频、封面、标题与 Shownotes。 */
    private fun extractXiaoyuzhou(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val images = mutableListOf<String>()
        val audios = mutableListOf<Pair<String, String>>()
        var title: String? = null
        var shownotesHtml: String? = null

        val nextData = Regex(
            """<script[^>]+id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        ).find(rawHtml)?.groupValues?.get(1)

        if (!nextData.isNullOrBlank()) {
            title = Regex(""""title"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(nextData)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
            shownotesHtml = Regex(""""shownotes"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(nextData)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
            if (shownotesHtml.isNullOrBlank()) {
                shownotesHtml = Regex(""""description"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(nextData)?.groupValues?.get(1)
                    ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
                    ?.let { "<p>${it.replace("\n", "<br/>")}</p>" }
            }
            val enclosureUrl = Regex(""""enclosure"\s*:\s*\{[^}]*"url"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(nextData)
                ?.groupValues?.get(1)?.let(::unescapeJsString)
            if (!enclosureUrl.isNullOrBlank() && enclosureUrl.startsWith("http")) {
                val ext = enclosureUrl.substringBefore('?').substringAfterLast('.', "m4a").lowercase(Locale.ROOT)
                val safeExt = if (ext in setOf("m4a", "mp3", "aac", "wav", "ogg")) ext else "m4a"
                val label = (title ?: "小宇宙播客").take(40) + ".$safeExt"
                audios += (enclosureUrl to label)
            }
            Regex(""""(?:picUrl|largePicUrl|middlePicUrl)"\s*:\s*"(https?://[^"]+)"""")
                .find(nextData)?.groupValues?.get(1)?.let(::unescapeJsString)?.let { images += it }
        }

        // 兜底：og:audio / og:image / og:description
        if (audios.isEmpty()) {
            val ogAudio = Regex(
                """<meta[^>]+(?:property|name)=["']og:audio["'][^>]+content=["']([^"']+)["']""",
                RegexOption.IGNORE_CASE,
            ).find(rawHtml)?.groupValues?.get(1)?.let(WebClipperService::decodeEntities)?.trim()
            if (!ogAudio.isNullOrBlank() && ogAudio.startsWith("http")) {
                val ext = ogAudio.substringBefore('?').substringAfterLast('.', "m4a").lowercase(Locale.ROOT)
                val safeExt = if (ext in setOf("m4a", "mp3", "aac", "wav", "ogg")) ext else "m4a"
                val label = (title ?: "小宇宙播客").take(40) + ".$safeExt"
                audios += (ogAudio to label)
            }
        }
        if (images.isEmpty()) {
            Regex("""<meta[^>]+(?:property|name)=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(rawHtml)?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http") }?.let { images += it }
        }
        if (shownotesHtml.isNullOrBlank()) {
            shownotesHtml = Regex("""<meta[^>]+name=["']description["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(rawHtml)?.groupValues?.get(1)?.let { "<p>$it</p>" }
                ?: WebClipperService.extractDivByClass(cleanedHtml, "shownotes")
        }

        return PlatformExtractResult(
            title = title,
            contentHtml = shownotesHtml,
            extraImageUrls = images.distinct(),
            extraAudioUrls = audios.distinctBy { it.first },
        )
    }

    /** 微信视频号分享页提取视频直链、封面与文案。 */
    private fun extractWeChatChannels(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val images = mutableListOf<String>()
        val videos = mutableListOf<String>()
        var title: String? = null
        var desc: String? = null

        title = Regex("""<meta[^>]+(?:property|name)=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(rawHtml)?.groupValues?.get(1)?.let(WebClipperService::decodeEntities)?.trim()
        desc = Regex("""<meta[^>]+(?:property|name)=["'](?:og:description|description)["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(rawHtml)?.groupValues?.get(1)?.let(WebClipperService::decodeEntities)?.trim()

        // 提取视频直链：finder.video.qq.com / og:video / video_url / mp4
        Regex("""<meta[^>]+(?:property|name)=["']og:video(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .map { WebClipperService.decodeEntities(it.groupValues[1]).trim() }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

        Regex("""['"](https?:\\?/\\?/(?:finder\.video\.qq\.com|mpvideo\.qpic\.cn)[^'"\s]+)['"]""")
            .findAll(rawHtml)
            .map { unescapeJsString(it.groupValues[1]) }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

        Regex(""""(?:video_url|videoUrl|url)"\s*:\s*"(https?:\\?/\\?/[^"]+\.mp4[^"]*)"""")
            .findAll(rawHtml)
            .map { unescapeJsString(it.groupValues[1]) }
            .forEach { videos += it }

        Regex("""<meta[^>]+(?:property|name)=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .map { WebClipperService.decodeEntities(it.groupValues[1]).trim() }
            .filter { it.startsWith("http") }
            .forEach { images += it }

        val contentHtml = desc?.takeIf { it.isNotBlank() }?.let { "<p>${it.replace("\n", "<br/>")}</p>" }
            ?: WebClipperService.extractDivByClass(cleanedHtml, "finder-desc")

        return PlatformExtractResult(
            title = title ?: "微信视频号",
            contentHtml = contentHtml,
            extraImageUrls = images.distinct(),
            extraVideoUrls = videos.distinct(),
        )
    }

    /** 微信公众号文章、贴图（小绿书）、内嵌语音与内嵌视频号。 */
    private fun extractWeChat(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val jsContent = WebClipperService.extractDivById(cleanedHtml, "js_content")
        val extraImages = mutableListOf<String>()
        val extraAudios = mutableListOf<Pair<String, String>>()
        val extraVideos = mutableListOf<String>()

        // 1. 微信公众号贴图（小绿书 / 图片消息）
        val picListBlock = Regex(
            """picture_page_info_list\s*=\s*\[(.*?)]\s*\.slice|picture_page_info_list\s*=\s*\[(.*?)]\s*;""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        ).find(rawHtml)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        if (!picListBlock.isNullOrBlank()) {
            // 0.26.1：剔除 watermark_info / 带水印字段，避免每张图重复出现无水印+带水印两份
            val cleanPicBlock = picListBlock
                .replace(Regex("""watermark_info\s*:\s*\{[^{}]*}""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
                .replace(Regex("""(?:cdn_url_with_watermark|watermark_cdn_url|watermark_url)\s*:\s*(?:JsDecode\()?['"][^'"]+['"]\)?""", RegexOption.IGNORE_CASE), "")
            Regex("""(?<![A-Za-z0-9_])cdn_url\s*:\s*(?:JsDecode\()?['"]([^'"]+)['"]""")
                .findAll(cleanPicBlock)
                .map { unescapeJsString(it.groupValues[1]) }
                .filter { it.startsWith("http") }
                .forEach { extraImages += it }
        }
        if (extraImages.isEmpty() && jsContent.isNullOrBlank()) {
            Regex("""(?:cdn_url|msg_cdn_url)\s*[:=]\s*['"](https?://mmbiz\.qpic\.cn[^'"]+)['"]""")
                .findAll(rawHtml)
                .map { unescapeJsString(it.groupValues[1]) }
                .forEach { extraImages += it }
        }

        // 2. 微信公众号内嵌语音修复：同时扫描 <mpvoice>/<mp-common-mpaudio>（支持跨行属性）与 JS voice_in_appmsg
        val seenVoiceIds = mutableSetOf<String>()
        fun registerVoice(rawId: String, rawName: String?) {
            val cleanId = unescapeJsString(rawId).trim()
            if (cleanId.isEmpty() || !seenVoiceIds.add(cleanId)) return
            val encodedId = URLEncoder.encode(cleanId, "UTF-8")
            val baseName = rawName?.let(::unescapeJsString)?.trim().orEmpty().ifBlank { "微信语音" }
            val audioName = if (baseName.endsWith(".mp3", ignoreCase = true)) baseName else "$baseName.mp3"
            extraAudios += ("https://res.wx.qq.com/voice/getvoice?mediaid=$encodedId" to audioName)
        }

        Regex("""<mp(?:-common-mpaudio|voice)\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(rawHtml)
            .forEach { m ->
                val tag = m.value
                val fileId = WebClipperService.extractHtmlAttr(tag, "voice_encode_fileid")
                if (!fileId.isNullOrBlank()) {
                    val name = WebClipperService.extractHtmlAttr(tag, "name")
                        ?: WebClipperService.extractHtmlAttr(tag, "title")
                    registerVoice(fileId, name)
                }
            }
        // JS 对象里的 voice_encode_fileid（如 voice_in_appmsg / appmsg_voice_info）
        Regex("""["']?voice_encode_fileid["']?\s*[:=]\s*(?:JsDecode\()?['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .forEach { m ->
                registerVoice(m.groupValues[1], null)
            }
        // 直接出现的 res.wx.qq.com/voice/getvoice 链接
        Regex("""(https?://res\.wx\.qq\.com/voice/getvoice\?mediaid=[A-Za-z0-9_%+=-]+)""")
            .findAll(rawHtml)
            .forEach { m ->
                val u = unescapeJsString(m.groupValues[1])
                if (extraAudios.none { it.first == u }) {
                    extraAudios += (u to "微信语音.mp3")
                }
            }

        // 3. 微信公众号内嵌视频 / 视频号直链
        Regex("""['"](https?:\\?/\\?/(?:mpvideo\.qpic\.cn|finder\.video\.qq\.com)/[^'"\s]+)['"]""")
            .findAll(rawHtml)
            .map { unescapeJsString(it.groupValues[1]) }
            .filter { it.startsWith("http") }
            .forEach { extraVideos += it }

        val descHtml = if (jsContent.isNullOrBlank()) {
            Regex("""var\s+msg_desc\s*=\s*['"]([^'"]+)['"]""").find(rawHtml)?.groupValues?.get(1)
                ?.let { "<p>${unescapeJsString(it)}</p>" }
        } else {
            jsContent
        }

        return PlatformExtractResult(
            contentHtml = descHtml,
            extraImageUrls = deduplicateWeChatImages(extraImages),
            extraAudioUrls = extraAudios.distinctBy { it.first },
            extraVideoUrls = extraVideos.distinct(),
        )
    }

    private fun extractXiaohongshu(rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val images = mutableListOf<String>()
        val videos = mutableListOf<String>()
        var title: String? = null
        var desc: String? = null

        val rawState = Regex("""window\.__INITIAL_STATE__\s*=\s*(\{.*?\})\s*</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(rawHtml)?.groupValues?.get(1)
        if (!rawState.isNullOrBlank()) {
            // 先解码 \u002F 等 Unicode 转义，避免 URL 与正文无法被正则命中
            val state = decodeUnicodeEscapes(rawState)
            title = Regex(""""title"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(state)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }
            desc = Regex(""""desc"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(state)?.groupValues?.get(1)
                ?.let(::unescapeJsString)?.takeIf { it.isNotBlank() }

            // 1. 优先提取无水印 originVideoKey（直连 sns-video-bd.xhscdn.com）
            Regex(""""originVideoKey"\s*:\s*"([^"\\]+)"""")
                .findAll(state)
                .map { unescapeJsString(it.groupValues[1]).trim().trimStart('/') }
                .filter { it.isNotEmpty() }
                .forEach { key ->
                    videos += if (key.startsWith("http")) key else "https://sns-video-bd.xhscdn.com/$key"
                }

            // 2. 提取 stream 内的 masterUrl（不强依赖 .mp4 后缀，小红书部分直链无后缀）
            Regex(""""(?:masterUrl|originVideoKeyUrl)"\s*:\s*"(https?:\\?/\\?/[^"]+)"""")
                .findAll(state)
                .map { unescapeJsString(it.groupValues[1]) }
                .filter { it.startsWith("http") }
                .forEach { videos += it }

            // 3. 提取 backupUrls 数组中的备用视频直链
            Regex(""""backupUrls"\s*:\s*\[([^\]]+)]""")
                .findAll(state)
                .forEach { arrMatch ->
                    Regex(""""(https?:\\?/\\?/[^"]+)"""")
                        .findAll(arrMatch.groupValues[1])
                        .map { unescapeJsString(it.groupValues[1]) }
                        .filter { it.startsWith("http") }
                        .forEach { videos += it }
                }

            // 4. 提取图片列表（跳过视频直链）
            Regex(""""(?:urlDefault|urlPre|infoListUrl|url)"\s*:\s*"(https?:\\?/\\?/[^"]*xhscdn\.com[^"]+)"""")
                .findAll(state)
                .map { unescapeJsString(it.groupValues[1]) }
                .filter { "sns-video" !in it.lowercase(Locale.ROOT) }
                .forEach { images += it }
        }

        // 兜底 og:video / og:image / description
        Regex("""<meta[^>]+(?:property|name)=["']og:video(?::url|:secure_url)?["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .findAll(rawHtml)
            .map { WebClipperService.decodeEntities(it.groupValues[1]).trim() }
            .filter { it.startsWith("http") }
            .forEach { videos += it }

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
            extraImageUrls = deduplicateXiaohongshuImages(images),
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

    internal fun decodeUnicodeEscapes(raw: String): String {
        var out = Regex("""\\u([0-9a-fA-F]{4})""").replace(raw) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        out = Regex("""\\x([0-9a-fA-F]{2})""").replace(out) { m ->
            m.groupValues[1].toInt(16).toChar().toString()
        }
        return out
    }

    internal fun unescapeJsString(raw: String): String {
        return decodeUnicodeEscapes(raw)
            .replace("\\/", "/")
            .replace("\\n", "\n")
            .replace("\\r", "")
            .replace("\\t", " ")
            .replace("\\\"", "\"")
            .replace("\\'", "'")
            .replace("\\\\", "\\")
            .let(WebClipperService::decodeEntities)
    }

    /**
     * 0.26.1：小红书多图去重并剔除带水印版本。
     * 小红书同一张图在 __INITIAL_STATE__ 中常同时出现无水印（nd_prv / urlPre）与带水印（nd_dft / urlDefault）两份，
     * 按图片核心资产 ID 分组后优先保留无水印版本，每张图仅保留 1 份。
     */
    internal fun deduplicateXiaohongshuImages(urls: List<String>): List<String> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (raw in urls) {
            val u = raw.trim()
            if (!u.startsWith("http")) continue
            val noQuery = u.substringBefore('?')
            val noStyle = noQuery.substringBefore('!')
            val assetId = noStyle.substringAfterLast('/').ifBlank { noStyle }
            groups.getOrPut(assetId) { mutableListOf() } += u
        }
        return groups.values.map { variants ->
            val lowerList = variants.map { it to it.lowercase(Locale.ROOT) }
            // 0.26.2：实测小红书 nd_prv 带小红书字样水印，nd_dft 为无水印原图，优先保留 nd_dft 且剔除带水印版本
            lowerList.firstOrNull { (_, l) -> "nd_dft" in l && "watermark" !in l && "wm_" !in l }?.first
                ?: lowerList.firstOrNull { (_, l) -> "nd_prv" !in l && "watermark" !in l && "wm_" !in l }?.first
                ?: variants.first()
        }
    }

    /**
     * 0.26.1：微信公众号贴图（小绿书）去重并剔除带水印链接。
     */
    internal fun deduplicateWeChatImages(urls: List<String>): List<String> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (raw in urls) {
            val u = raw.trim()
            if (!u.startsWith("http")) continue
            val lower = u.lowercase(Locale.ROOT)
            if ("watermark" in lower) continue
            val noQuery = u.substringBefore('?')
            // mmbiz.qpic.cn/mmbiz_jpg/<hash>/0 与 /640 归为同一张图
            val key = noQuery.replace(Regex("""/(?:0|300|640|1080)$"""), "")
            groups.getOrPut(key) { mutableListOf() } += u
        }
        return groups.values.map { variants ->
            variants.firstOrNull { it.substringBefore('?').endsWith("/0") } ?: variants.first()
        }
    }
}
