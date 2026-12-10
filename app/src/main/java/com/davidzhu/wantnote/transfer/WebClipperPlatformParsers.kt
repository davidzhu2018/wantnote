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
    val authorName: String? = null,
    val authorAvatarUrl: String? = null,
)

/**
 * 0.25.1：多平台网页剪藏适配与防盗链 Referer 规则。
 *
 * 覆盖：微信公众号文章（含语音修复）、微信公众号贴图（小绿书）、微信视频号、小宇宙播客、
 * 小红书、知乎、微博、今日头条、百度百家号、搜狐、酷安、豆瓣、少数派（防盗链）。
 */
internal object WebClipperPlatformParsers {

    /** 0.37.5：已全面支持微信视频号、抖音、知乎、豆瓣、YouTube/Shorts 等主流平台，不再拦截视频号。 */
    fun unsupportedReasonFor(url: String): String? = null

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
            "twimg.com" in host || "x.com" in pageHost || "twitter.com" in pageHost -> "https://x.com/"
            "ytimg.com" in host || "ggpht.com" in host || "googlevideo.com" in host || "youtube.com" in pageHost || "youtu.be" in pageHost -> "https://www.youtube.com/"
            "douyin.com" in host || "iesdouyin.com" in host || "douyinpic.com" in host || "douyinvod.com" in host || "snssdk.com" in host ||
                "douyin.com" in pageHost || "iesdouyin.com" in pageHost -> "https://www.douyin.com/"
            else -> pageUrl
        }
    }

    /** 根据页面 URL 分发对应平台的专用正文/贴图/音视频提取器，并统一提取发布者昵称与头像。 */
    fun extractPlatformSpecific(url: String, rawHtml: String, cleanedHtml: String): PlatformExtractResult {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        val base = when {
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
        val (detectedName, detectedAvatar) = extractAuthorAndAvatar(url, rawHtml)
        return base.copy(
            authorName = base.authorName?.takeIf { it.isNotBlank() } ?: detectedName,
            authorAvatarUrl = base.authorAvatarUrl?.takeIf { it.isNotBlank() } ?: detectedAvatar,
        )
    }

    /**
     * 0.42.5：全平台发布者昵称与头像提取器（覆盖微信公众号、小红书、小宇宙、微博、知乎、头条、百家号、少数派、豆瓣与通用网页）。
     */
    internal fun extractAuthorAndAvatar(url: String, rawHtml: String): Pair<String?, String?> {
        val host = runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }.getOrDefault("")
        fun cleanName(raw: String?): String? = raw
            ?.let(::unescapeJsString)
            ?.let(WebClipperService::decodeEntities)
            ?.replace(Regex("<[^>]+>"), "")
            ?.trim()
            ?.take(60)
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

        fun cleanUrl(raw: String?): String? {
            val u = raw?.let(::unescapeJsString)?.let(WebClipperService::decodeEntities)?.trim().orEmpty()
            if (u.isBlank() || u.startsWith("data:", ignoreCase = true)) return null
            return when {
                u.startsWith("https://", ignoreCase = true) -> u
                u.startsWith("http://", ignoreCase = true) -> "https://" + u.substring(7)
                u.startsWith("//") -> "https:$u"
                else -> null
            }
        }

        var name: String? = null
        var avatar: String? = null

        // 1. 微信公众号专用变量
        if ("mp.weixin.qq.com" in host) {
            name = cleanName(
                Regex("""var\s+nickname\s*=\s*(?:htmlDecode\()?["']([^"']+)["']""").find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""id=["']js_name["'][^>]*>([^<]+)<""", RegexOption.IGNORE_CASE).find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""var\s+msg_author\s*=\s*["']([^"']+)["']""").find(rawHtml)?.groupValues?.get(1),
            )
            avatar = cleanUrl(
                Regex("""var\s+(?:round_head_img|ori_head_img_url|hd_head_img)\s*=\s*["']([^"']+)["']""")
                    .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""["'](?:round_head_img|ori_head_img_url|hd_head_img)["']\s*:\s*["']([^"']+)["']""")
                        .find(rawHtml)?.groupValues?.get(1),
            )
        }

        // 2. 小红书 __INITIAL_STATE__
        if ("xiaohongshu.com" in host || "xhslink.com" in host) {
            if (name == null) {
                name = cleanName(
                    Regex(""""user"\s*:\s*\{[^}]{0,600}?"nickname"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                        .find(rawHtml)?.groupValues?.get(1),
                )
            }
            if (avatar == null) {
                avatar = cleanUrl(
                    Regex(""""user"\s*:\s*\{[^}]{0,600}?"(?:avatar|image)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                        .find(rawHtml)?.groupValues?.get(1),
                )
            }
        }

        // 3. 小宇宙 __NEXT_DATA__ podcast 对象
        if ("xiaoyuzhoufm.com" in host || "xyzfm.link" in host) {
            if (name == null) {
                name = cleanName(
                    Regex(""""podcast"\s*:\s*\{[^}]{0,1200}?"(?:author|title)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                        .find(rawHtml)?.groupValues?.get(1),
                )
            }
            if (avatar == null) {
                avatar = cleanUrl(
                    Regex(""""podcast"\s*:\s*\{[^}]{0,1500}?"picUrl"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                        .find(rawHtml)?.groupValues?.get(1),
                )
            }
        }

        // 4. 通用 JSON-LD / 页面脚本对象 author / nickname / screen_name
        if (name == null) {
            name = cleanName(
                Regex(""""author"\s*:\s*\{[^}]{0,300}?"name"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                    .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""<meta[^>]+(?:name|property)=["'](?:author|article:author|og:article:author|twitter:creator)["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:name|property)=["'](?:author|article:author|og:article:author|twitter:creator)["']""", RegexOption.IGNORE_CASE)
                        .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex(""""(?:screen_name|author_name|authorName|nickname|userName)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""")
                        .find(rawHtml)?.groupValues?.get(1),
            )
        }

        // 5. 通用 JSON / HTML 头像链接提取
        if (avatar == null) {
            avatar = cleanUrl(
                Regex(""""(?:avatar_hd|avatar_url|avatarUrl|author_avatar|authorAvatar|profile_image_url|headimgurl|headUrl|avatar)"\s*:\s*"(https?:\\?/\\?/[^"\s]+|//[^"\s]+)"""")
                    .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""<img\b[^>]{0,220}?(?:class|id)=["'][^"']*(?:avatar|author-img|head-img|user-head)[^"']*["'][^>]{0,220}?(?:data-src|src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(rawHtml)?.groupValues?.get(1)
                    ?: Regex("""<img\b[^>]{0,220}?(?:data-src|src)=["']([^"']+)["'][^>]{0,220}?(?:class|id)=["'][^"']*(?:avatar|author-img|head-img|user-head)[^"']*["']""", RegexOption.IGNORE_CASE)
                        .find(rawHtml)?.groupValues?.get(1),
            )
        }

        return name to avatar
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

        // 1. 微信公众号贴图（小绿书 / 图片消息）：用括号深度配对精确提取 picture_page_info_list 完整数组
        val picListBlock = extractJsBracketArray(rawHtml, "picture_page_info_list")
        if (!picListBlock.isNullOrBlank()) {
            // 仅提取每个顶层元素 depth==1 的主 cdn_url，彻底跳过 watermark_info 等嵌套水印图与首图重复
            extraImages += extractWeChatPictureListUrls(picListBlock)
        }
        if (extraImages.isEmpty() && jsContent.isNullOrBlank()) {
            val cleanedRaw = stripJsObjectProperty(rawHtml, "watermark_info")
            Regex("""(?<![A-Za-z0-9_])cdn_url\s*[:=]\s*(?:JsDecode\()?['"](https?://mmbiz\.qpic\.cn[^'"]+)['"]""")
                .findAll(cleanedRaw)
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
            extraImageUrls = deduplicateWeChatImages(
                extraImages.map { upgradeWeChatHttps(it) },
            ),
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
    /**
     * 0.26.3：按大括号深度提取小绿书 picture_page_info_list 每个顶层对象的主 cdn_url（depth == 1），
     * 彻底避免 watermark_info 等嵌套子对象中的水印图被重复抓取（即使 watermark_info 内还有多层大括号）。
     */
    /** 0.38.2：将微信明文 http:// 图片链接统一升级为 https://，避免 Android 明文流量策略拦截导致首图无法下载与上传图床。 */
    internal fun upgradeWeChatHttps(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) &&
            ("qpic.cn" in trimmed.lowercase(Locale.ROOT) || "qlogo.cn" in trimmed.lowercase(Locale.ROOT) || "wx.qq.com" in trimmed.lowercase(Locale.ROOT))
        ) {
            "https://" + trimmed.substring("http://".length)
        } else {
            trimmed
        }
    }

    internal fun extractWeChatPictureListUrls(picListBlock: String): List<String> {
        val result = mutableListOf<String>()
        var depth = 0
        var inSingle = false
        var inDouble = false
        var escaped = false
        var itemStart = -1

        val topLevelObjects = mutableListOf<String>()
        val topLevelCdnUrlOnly = mutableListOf<String>()
        val topChars = StringBuilder()

        for (i in picListBlock.indices) {
            val c = picListBlock[i]
            if (escaped) {
                if (depth == 1) topChars.append(c)
                escaped = false
                continue
            }
            if ((inSingle || inDouble) && c == '\\') {
                if (depth == 1) topChars.append(c)
                escaped = true
                continue
            }
            if (!inDouble && c == '\'') {
                inSingle = !inSingle
                if (depth == 1) topChars.append(c)
                continue
            }
            if (!inSingle && c == '"') {
                inDouble = !inDouble
                if (depth == 1) topChars.append(c)
                continue
            }
            if (inSingle || inDouble) {
                if (depth == 1) topChars.append(c)
                continue
            }
            when (c) {
                '{' -> {
                    depth += 1
                    if (depth == 1) {
                        itemStart = i
                        topChars.clear()
                    }
                }
                '}' -> {
                    if (depth == 1 && itemStart >= 0) {
                        topLevelObjects += topChars.toString()
                        itemStart = -1
                    }
                    if (depth > 0) depth -= 1
                }
                else -> {
                    if (depth == 1) topChars.append(c)
                }
            }
        }

        val cdnRegex = Regex("""(?<![A-Za-z0-9_])cdn_url\s*:\s*(?:JsDecode\()?['"]([^'"]+)['"]""")
        for (objTopText in topLevelObjects) {
            val url = cdnRegex.find(objTopText)?.groupValues?.get(1)
                ?.let(::unescapeJsString)
                ?.trim()
            if (!url.isNullOrBlank() && url.startsWith("http")) {
                result += url
            }
        }
        return result
    }

    /**
     * 0.26.4：用方括号深度配对精确提取 `varName = [ ... ]` 的完整数组体（避免内部嵌套 `[...]` 导致正则提前截断）。
     */
    internal fun extractJsBracketArray(raw: String, varName: String): String? {
        val m = Regex("""\b$varName\s*=\s*\[""").find(raw) ?: return null
        val start = m.range.last + 1
        var depth = 1
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (escaped) {
                escaped = false
                continue
            }
            if ((inSingle || inDouble) && c == '\\') {
                escaped = true
                continue
            }
            if (!inDouble && c == '\'') {
                inSingle = !inSingle
                continue
            }
            if (!inSingle && c == '"') {
                inDouble = !inDouble
                continue
            }
            if (inSingle || inDouble) continue
            when (c) {
                '[' -> depth += 1
                ']' -> {
                    depth -= 1
                    if (depth == 0) {
                        return raw.substring(start, i)
                    }
                }
            }
        }
        return null
    }

    /** 0.26.4：按大括号深度剥离指定子对象（如 watermark_info: { ... }），支持任意多层嵌套。 */
    internal fun stripJsObjectProperty(raw: String, propName: String): String {
        val regex = Regex("""\b$propName\s*:\s*\{""")
        var current = raw
        while (true) {
            val m = regex.find(current) ?: break
            val openBrace = m.range.last
            var depth = 1
            var inSingle = false
            var inDouble = false
            var escaped = false
            var endIdx = -1
            for (i in (openBrace + 1) until current.length) {
                val c = current[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if ((inSingle || inDouble) && c == '\\') {
                    escaped = true
                    continue
                }
                if (!inDouble && c == '\'') {
                    inSingle = !inSingle
                    continue
                }
                if (!inSingle && c == '"') {
                    inDouble = !inDouble
                    continue
                }
                if (inSingle || inDouble) continue
                when (c) {
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) {
                            endIdx = i
                            break
                        }
                    }
                }
            }
            if (endIdx < 0) break
            current = current.removeRange(m.range.first, endIdx + 1)
        }
        return current
    }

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
            variants.minByOrNull { raw ->
                val l = raw.lowercase(Locale.ROOT)
                val hasWatermark = "wlteh" in l || "watermark" in l || "wm_" in l
                val hasStyle = '!' in l
                when {
                    !hasWatermark && !hasStyle -> 0
                    !hasWatermark && "wgth" in l -> 1
                    !hasWatermark && "nd_prv" in l -> 2
                    !hasWatermark && "nd_dft" in l -> 3
                    !hasWatermark -> 4
                    "nd_prv" in l -> 5
                    else -> 6
                }
            } ?: variants.first()
        }
    }

    /**
     * 0.26.4：为小红书带样式水印的图片 URL 构造无水印原图下载候选列表（先试无水印直链，失败再回退原 URL）。
     */
    internal fun xhsWatermarkFreeCandidates(imgUrl: String): List<String> {
        val lower = imgUrl.lowercase(Locale.ROOT)
        if ("xhscdn.com" !in lower) return listOf(imgUrl)
        val noQuery = imgUrl.substringBefore('?')
        val noStyle = noQuery.substringBefore('!')
        val assetId = noStyle.substringAfterLast('/').trim()
        val out = LinkedHashSet<String>()
        if ("wlteh" in lower || "watermark" in lower) {
            if (noStyle != noQuery) out += noStyle
            if (assetId.isNotBlank()) {
                out += "https://sns-img-bd.xhscdn.com/$assetId"
                out += "https://ci.xiaohongshu.com/$assetId"
            }
        }
        out += imgUrl
        return out.toList()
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
