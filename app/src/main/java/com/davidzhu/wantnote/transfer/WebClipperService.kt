package com.davidzhu.wantnote.transfer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InputStream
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
    val localAudioPaths: List<String> = emptyList(),
    val localVideoPaths: List<String> = emptyList(),
    val authorName: String = "",
    val authorAvatarPath: String = "",
)

/**
 * 0.25.1：已剪藏链接历史记录（用于进入剪藏界面时不再重复提醒已剪藏过的剪贴板链接）。
 */
class WebClipperHistoryStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isClipped(url: String): Boolean {
        val key = normalizeKey(url)
        if (key.isEmpty()) return false
        val set = prefs.getStringSet(KEY_CLIPPED_URLS, emptySet()).orEmpty()
        return key in set
    }

    fun markClipped(url: String) {
        val key = normalizeKey(url)
        if (key.isEmpty()) return
        val next = prefs.getStringSet(KEY_CLIPPED_URLS, emptySet()).orEmpty().toMutableSet()
        next.add(key)
        // 控制规模上限避免无限增长
        val trimmed = if (next.size > MAX_HISTORY) next.toList().takeLast(MAX_HISTORY).toSet() else next
        prefs.edit().putStringSet(KEY_CLIPPED_URLS, trimmed).apply()
    }

    fun isDismissed(url: String): Boolean {
        val key = normalizeKey(url)
        if (key.isEmpty()) return false
        val set = prefs.getStringSet(KEY_DISMISSED_URLS, emptySet()).orEmpty()
        return key in set
    }

    fun markDismissed(url: String) {
        val key = normalizeKey(url)
        if (key.isEmpty()) return
        val next = prefs.getStringSet(KEY_DISMISSED_URLS, emptySet()).orEmpty().toMutableSet()
        next.add(key)
        val trimmed = if (next.size > MAX_HISTORY) next.toList().takeLast(MAX_HISTORY).toSet() else next
        prefs.edit().putStringSet(KEY_DISMISSED_URLS, trimmed).apply()
    }

    /** 0.29.1：判断该链接是否满足自动弹窗剪藏条件（支持剪藏、未剪藏过且用户未取消忽略）。 */
    fun shouldPromptClipboard(url: String): Boolean {
        if (!WebClipperService.isSupportedClipUrl(url)) return false
        return !isClipped(url) && !isDismissed(url)
    }

    companion object {
        private const val PREFS_NAME = "wantnote_web_clipper_history"
        private const val KEY_CLIPPED_URLS = "clipped_urls"
        private const val KEY_DISMISSED_URLS = "dismissed_urls"
        private const val MAX_HISTORY = 500

        fun normalizeKey(url: String): String {
            return url.trim().substringBefore('#').trimEnd('/')
        }
    }
}

/**
 * 0.25.1：多平台网页剪藏服务与剪贴板链接提取器。
 *
 * 支持流式落盘大体积小宇宙音频（最高 120MB）与微信视频号视频（最高 150MB），
 * 覆盖微信公众号文章/语音/贴图、微信视频号、小宇宙、小红书、知乎、微博、头条、百家号、搜狐、酷安、豆瓣、少数派。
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
    private const val MAX_IMAGE_BYTES = 12L * 1024 * 1024
    private const val MAX_AUDIO_BYTES = 120L * 1024 * 1024
    private const val MAX_VIDEO_BYTES = 150L * 1024 * 1024

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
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

    /** 0.29.1：判断链接是否为受支持的可剪藏网页链接（过滤非 http(s) 与明确不支持的平台）。 */
    fun isSupportedClipUrl(rawUrl: String): Boolean {
        val normalized = normalizeUrl(rawUrl) ?: return false
        if (!normalized.startsWith("http://", ignoreCase = true) &&
            !normalized.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        return WebClipperPlatformParsers.unsupportedReasonFor(normalized) == null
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
     * 抓取并解析网页；传入 [saveLocalStream] 后通过流式下载落盘图片、小宇宙音频、微信语音与视频号视频，
     * 避免大体积音频/视频占用过多内存。
     */
    /** 判断是否为小宇宙播客/合集列表页（非单集 /episode/ 链接）。 */
    fun isXiaoyuzhouCollectionUrl(rawUrl: String): Boolean {
        val lower = rawUrl.trim().lowercase(Locale.ROOT)
        if ("xiaoyuzhoufm.com" !in lower) return false
        if ("/episode/" in lower) return false
        return "/podcast/" in lower ||
            "/collection/" in lower ||
            "/episodes" in lower ||
            "/topic/" in lower ||
            "/playlist/" in lower
    }

    /**
     * 0.29.0：从小宇宙合集/播客列表 HTML 中提取去重后的单集链接（纯函数，便于单测）。
     * 兼容 `<a href="/episode/...">`、完整 URL 以及 `__NEXT_DATA__` JSON 中的 `"eid":"..."`。
     */
    fun extractXiaoyuzhouCollectionUrls(
        rawUrl: String,
        html: String,
        maxItems: Int = 50,
    ): List<String> {
        if (!isXiaoyuzhouCollectionUrl(rawUrl) && "xiaoyuzhoufm.com" !in rawUrl.lowercase(Locale.ROOT)) {
            return emptyList()
        }
        val ids = LinkedHashSet<String>()
        val hrefPattern = Regex("""(?:https?://(?:www\.|m\.)?xiaoyuzhoufm\.com)?/episode/([A-Za-z0-9_-]{8,40})""")
        hrefPattern.findAll(html).forEach { m ->
            val id = m.groupValues[1]
            if (id.isNotBlank()) ids.add(id)
        }
        if (ids.isEmpty()) {
            val eidPattern = Regex(""""eid"\s*:\s*"([A-Za-z0-9_-]{8,40})"""")
            eidPattern.findAll(html).forEach { m ->
                val id = m.groupValues[1]
                if (id.isNotBlank()) ids.add(id)
            }
        }
        return ids.take(maxItems).map { "https://www.xiaoyuzhoufm.com/episode/$it" }
    }

    /** 若为小宇宙合集/播客页，抓取页面并拆解为单集链接队列；否则原样返回单条列表。 */
    suspend fun expandCollectionIfNeeded(rawUrl: String): List<String> = withContext(Dispatchers.IO) {
        val normalized = normalizeUrl(rawUrl) ?: return@withContext emptyList()
        if (!isXiaoyuzhouCollectionUrl(normalized)) return@withContext listOf(normalized)
        runCatching {
            val req = Request.Builder()
                .url(normalized)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", WebClipperPlatformParsers.refererForMedia(normalized, normalized))
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use listOf(normalized)
                val bytes = resp.body?.bytes() ?: return@use listOf(normalized)
                val charset = detectCharset(resp.header("Content-Type"), bytes)
                val html = String(bytes, charset)
                val finalUrl = resp.request.url.toString()
                val episodes = extractXiaoyuzhouCollectionUrls(finalUrl, html)
                if (episodes.isNotEmpty()) episodes else listOf(finalUrl)
            }
        }.getOrDefault(listOf(normalized))
    }

    suspend fun clipUrl(
        rawUrl: String,
        saveLocalStream: ((input: InputStream, ext: String, maxBytes: Long) -> String?)? = null,
        saveImageStream: ((input: InputStream, ext: String, maxBytes: Long) -> String?)? = saveLocalStream,
        saveAudioStream: ((input: InputStream, ext: String, maxBytes: Long) -> String?)? = saveLocalStream,
        saveVideoStream: ((input: InputStream, ext: String, maxBytes: Long) -> String?)? = saveLocalStream,
        clipImages: Boolean = true,
        clipVideos: Boolean = true,
        clipAudios: Boolean = true,
    ): Result<ClippedArticle> = withContext(Dispatchers.IO) {
        runCatching {
            val url = normalizeUrl(rawUrl) ?: throw IllegalArgumentException("请输入有效的网页链接（http/https）")
            WebClipperPlatformParsers.unsupportedReasonFor(url)?.let { reason ->
                throw IllegalArgumentException(reason)
            }
            // 0.37.5：YouTube/Shorts、X、抖音、微信视频号、知乎、豆瓣专用剪藏通道
            val ytId = WebClipperSocialParsers.extractYouTubeVideoId(url)
            val xInfo = if (ytId == null) WebClipperSocialParsers.extractXUrlInfo(url) else null
            val isDouyin = ytId == null && xInfo == null && WebClipperCnPlatformParsers.isDouyinUrl(url)
            val isWeChatChannels = ytId == null && xInfo == null && !isDouyin && WebClipperCnPlatformParsers.isWeChatChannelsUrl(url)
            val isZhihu = ytId == null && xInfo == null && !isDouyin && !isWeChatChannels && WebClipperCnPlatformParsers.isZhihuUrl(url)
            val isDouban = ytId == null && xInfo == null && !isDouyin && !isWeChatChannels && !isZhihu && WebClipperCnPlatformParsers.isDoubanUrl(url)
            if (ytId != null || xInfo != null || isDouyin || isWeChatChannels || isZhihu || isDouban) {
                val post = when {
                    ytId != null -> WebClipperSocialParsers.fetchYouTube(http, url, ytId)
                    xInfo != null -> WebClipperSocialParsers.fetchXPost(http, url, xInfo)
                    isDouyin -> WebClipperCnPlatformParsers.fetchDouyin(http, url)
                    isWeChatChannels -> WebClipperCnPlatformParsers.fetchWeChatChannels(http, url)
                    isZhihu -> WebClipperCnPlatformParsers.fetchZhihu(http, url)
                    else -> WebClipperCnPlatformParsers.fetchDouban(http, url)
                }
                val isSingleVideoFallback = ytId != null || isDouyin || isWeChatChannels
                fun saveImg(mediaUrl: String): String {
                    if (!clipImages) return mediaUrl
                    val saver = saveImageStream ?: return mediaUrl
                    return downloadStreamLocally(
                        mediaUrl = mediaUrl,
                        pageUrl = post.canonicalUrl,
                        maxBytes = MAX_IMAGE_BYTES,
                        accept = "image/webp,image/apng,image/*,*/*;q=0.8",
                        extGuesser = ::guessImageExtension,
                        saver = saver,
                    ) ?: mediaUrl
                }
                fun saveVid(mediaUrl: String): String? {
                    if (!clipVideos) return null
                    val saver = saveVideoStream ?: return null
                    return downloadStreamLocally(
                        mediaUrl = mediaUrl,
                        pageUrl = post.canonicalUrl,
                        maxBytes = MAX_VIDEO_BYTES,
                        accept = "video/*,*/*;q=0.8",
                        extGuesser = ::guessVideoExtension,
                        saver = saver,
                    )
                }
                var bodyMd = post.bodyMarkdown
                val savedExtraImages = mutableListOf<String>()
                post.imageUrls.take(MAX_IMAGES_PER_CLIP).forEach { imgUrl ->
                    val resolved = saveImg(imgUrl)
                    if (imgUrl in bodyMd) {
                        bodyMd = bodyMd.replace(imgUrl, resolved)
                    } else if (clipImages) {
                        savedExtraImages += resolved
                    }
                }
                val savedCover = post.coverImageUrl?.let { if (clipImages) saveImg(it) else null }
                val savedAuthorAvatar = post.authorAvatarUrl?.takeIf { it.isNotBlank() }?.let { avUrl ->
                    val saver = saveImageStream ?: saveLocalStream
                    if (saver != null) {
                        downloadStreamLocally(
                            mediaUrl = avUrl,
                            pageUrl = post.canonicalUrl,
                            maxBytes = 4L * 1024 * 1024,
                            accept = "image/webp,image/apng,image/*,*/*;q=0.8",
                            extGuesser = ::guessImageExtension,
                            saver = saver,
                        ) ?: avUrl
                    } else avUrl
                }.orEmpty()
                val savedVideos = if (isSingleVideoFallback) {
                    // YouTube / 抖音 / 微信视频号：videoUrls 为多清晰度/去水印降级候选，成功下载 1 个即止
                    val hit = post.videoUrls.firstNotNullOfOrNull { saveVid(it) }
                    listOfNotNull(hit)
                } else {
                    post.videoUrls.take(MAX_VIDEO_PER_CLIP).mapNotNull { saveVid(it) }
                }
                val finalMd = buildString {
                    val metaParts = mutableListOf<String>()
                    metaParts += post.platformLabel
                    if (post.author.isNotBlank()) metaParts += post.author
                    val dur = WebClipperSocialParsers.formatDuration(post.durationSec)
                    if (dur.isNotBlank()) metaParts += "时长 $dur"
                    if (post.publishedAt.isNotBlank()) metaParts += post.publishedAt
                    append("> 来源：").append(metaParts.joinToString(" · "))
                    append(" · [查看原文](").append(post.canonicalUrl).append(")\n\n")
                    if (!savedCover.isNullOrBlank()) {
                        append("![封面](").append(savedCover).append(")\n\n")
                    }
                    if (bodyMd.isNotBlank()) {
                        append(bodyMd.trim()).append("\n\n")
                    }
                    savedExtraImages.forEach { img ->
                        append("![图片](").append(img).append(")\n\n")
                    }
                    savedVideos.forEach { vid ->
                        append("[视频](").append(vid).append(")\n\n")
                    }
                    val authorMarker = ClippedAuthorMeta.encodeMarker(post.author, savedAuthorAvatar)
                    if (authorMarker.isNotBlank()) {
                        append(authorMarker)
                    }
                }.trim()
                return@runCatching ClippedArticle(
                    title = post.title,
                    url = post.canonicalUrl,
                    markdown = finalMd,
                    imageCount = savedExtraImages.size + (if (!savedCover.isNullOrBlank()) 1 else 0),
                    videoCount = savedVideos.size,
                    localVideoPaths = savedVideos,
                    authorName = post.author,
                    authorAvatarPath = savedAuthorAvatar,
                )
            }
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
                WebClipperPlatformParsers.unsupportedReasonFor(finalUrl)?.let { reason ->
                    throw IllegalArgumentException(reason)
                }

                val imgResolver: ((String) -> String?)? = saveImageStream?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_IMAGES_PER_CLIP) {
                            downloadStreamLocally(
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

                val audioResolver: ((String) -> String?)? = saveAudioStream?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_AUDIO_PER_CLIP) {
                            downloadStreamLocally(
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

                val videoResolver: ((String) -> String?)? = saveVideoStream?.let { saver ->
                    val cache = mutableMapOf<String, String>()
                    var count = 0
                    { mediaUrl: String ->
                        cache[mediaUrl] ?: if (count < MAX_VIDEO_PER_CLIP) {
                            downloadStreamLocally(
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
                    resolveImagePath = if (clipImages) imgResolver else null,
                    resolveAudioPath = if (clipAudios) audioResolver else null,
                    resolveVideoPath = if (clipVideos) videoResolver else null,
                    clipImages = clipImages,
                    clipVideos = clipVideos,
                    clipAudios = clipAudios,
                )
            }
        }
    }

    private fun downloadStreamLocally(
        mediaUrl: String,
        pageUrl: String,
        maxBytes: Long,
        accept: String,
        extGuesser: (url: String, contentType: String?) -> String,
        saver: (input: InputStream, ext: String, maxBytes: Long) -> String?,
    ): String? {
        // 0.38.2：对 http:// 媒体链接优先升级 https://（解决小绿书首图 http://mmbiz.qpic.cn 被明文策略拦截导致未上传图床的问题），并支持失败重试一次
        val candidateUrls = buildList {
            if (mediaUrl.startsWith("http://", ignoreCase = true)) {
                add("https://" + mediaUrl.substring("http://".length))
            }
            add(mediaUrl)
        }.distinct()

        for (candidate in candidateUrls) {
            repeat(2) { attempt ->
                val saved = runCatching {
                    val referer = WebClipperPlatformParsers.refererForMedia(candidate, pageUrl)
                    val req = Request.Builder()
                        .url(candidate)
                        .header("User-Agent", MOBILE_UA)
                        .header("Referer", referer)
                        .header("Accept", accept)
                        .build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching null
                        val contentLength = resp.header("Content-Length")?.toLongOrNull()
                        if (contentLength != null && contentLength > maxBytes) return@runCatching null
                        val bodyStream = resp.body?.byteStream() ?: return@runCatching null
                        val ext = extGuesser(candidate, resp.header("Content-Type"))
                        saver(bodyStream, ext, maxBytes)
                    }
                }.getOrNull()
                if (!saved.isNullOrBlank()) return saved
                if (attempt == 0) runCatching { Thread.sleep(250L) }
            }
        }
        return null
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
        clipImages: Boolean = true,
        clipVideos: Boolean = true,
        clipAudios: Boolean = true,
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
        val savedAudioPaths = mutableListOf<String>()
        val savedVideoPaths = mutableListOf<String>()

        fun resolveBestImage(imgUrl: String): String {
            val resolver = resolveImagePath ?: return imgUrl
            val candidates = WebClipperPlatformParsers.xhsWatermarkFreeCandidates(imgUrl)
            for (cand in candidates) {
                val local = resolver.invoke(cand)
                if (!local.isNullOrBlank()) return local
            }
            return imgUrl
        }

        fun emitImage(imgUrl: String, alt: String): String {
            if (!clipImages) return ""
            seenImages += imgUrl
            imageCount += 1
            val target = resolveBestImage(imgUrl)
            return "\n\n![$alt]($target)\n\n"
        }

        fun emitAudio(audioUrl: String, label: String): String {
            if (!clipAudios) return ""
            seenAudios += audioUrl
            audioCount += 1
            val localPath = resolveAudioPath?.invoke(audioUrl)
            return if (localPath != null) {
                savedAudioPaths += localPath
                "\n\n${LocalFileImportService.attachmentDoubleLink(localPath, label)}\n\n"
            } else {
                "\n\n[音频: $label]($audioUrl)\n\n"
            }
        }

        fun emitVideo(videoUrl: String): String {
            if (!clipVideos) return ""
            seenVideos += videoUrl
            videoCount += 1
            val localPath = resolveVideoPath?.invoke(videoUrl)
            return if (localPath != null) {
                savedVideoPaths += localPath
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

        // 0.26.0：从正文中提升内联音视频到顶部，并与平台提取到的音视频统一置顶
        val videoLineRegex = Regex("""^\[视频(?:链接)?]\([^)]+\)$""")
        val audioMdLineRegex = Regex("""^\[音频:\s*[^\]]+]\([^)]+\)$""")
        val fileDoubleLinkRegex = Regex("""^\[\[file:([^|\]]+)(?:\|([^\]]+))?]]$""")
        val hoistedMediaLines = mutableListOf<String>()
        val cleanedBodyLines = mutableListOf<String>()
        bodyMd.lines().forEach { line ->
            val t = line.trim()
            val isVideoLine = videoLineRegex.matches(t)
            val fileMatch = fileDoubleLinkRegex.matchEntire(t)
            val isAudioLine = audioMdLineRegex.matches(t) || (
                fileMatch != null && (
                    com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(fileMatch.groupValues[1]) ||
                        com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(fileMatch.groupValues[2])
                    )
                )
            if (isVideoLine || isAudioLine) {
                hoistedMediaLines += t
            } else {
                cleanedBodyLines += line
            }
        }
        val bodyWithoutPinnedMedia = cleanedBodyLines.joinToString("\n").trim()

        val pinnedAudioVideoSection = buildString {
            hoistedMediaLines.forEach { append(it).append("\n\n") }
            if (clipAudios) {
                platform.extraAudioUrls
                    .mapNotNull { (u, lbl) -> resolveUrl(url, u)?.let { it to lbl } }
                    .filter { it.first !in seenAudios }
                    .forEach { (u, lbl) -> append(emitAudio(u, lbl)) }
            }

            val candidateVideos = if (clipVideos) {
                platform.extraVideoUrls
                    .mapNotNull { resolveUrl(url, it) }
                    .filter { it !in seenVideos }
            } else {
                emptyList()
            }
            if (candidateVideos.isNotEmpty()) {
                val isSingleVideoHost = "xiaohongshu.com" in url.lowercase(Locale.ROOT) ||
                    "xhslink.com" in url.lowercase(Locale.ROOT)
                if (isSingleVideoHost && resolveVideoPath != null) {
                    var downloadedLocal: String? = null
                    for (cand in candidateVideos) {
                        val local = resolveVideoPath.invoke(cand)
                        if (local != null) {
                            downloadedLocal = local
                            seenVideos += cand
                            videoCount += 1
                            savedVideoPaths += local
                            break
                        }
                    }
                    if (downloadedLocal != null) {
                        append("\n\n[视频](").append(downloadedLocal).append(")\n\n")
                    } else {
                        append(emitVideo(candidateVideos.first()))
                    }
                } else {
                    candidateVideos.forEach { append(emitVideo(it)) }
                }
            }
        }.trim()

        val remainingExtraImgs = if (clipImages) {
            platform.extraImageUrls
                .mapNotNull { resolveUrl(url, it) }
                .filter { it !in seenImages }
        } else {
            emptyList()
        }
        val lowerUrl = url.lowercase(Locale.ROOT)
        val isGalleryPost = remainingExtraImgs.size >= 2 && (
            "mp.weixin.qq.com" in lowerUrl ||
                "xiaohongshu.com" in lowerUrl ||
                "xhslink.com" in lowerUrl
            )
        val gallerySection = if (isGalleryPost) {
            val galleryTargets = remainingExtraImgs.map { imgUrl ->
                seenImages += imgUrl
                imageCount += 1
                resolveBestImage(imgUrl)
            }
            com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.encodeGalleryBlock(galleryTargets)
        } else {
            ""
        }
        val extraStandaloneImages = if (!isGalleryPost) {
            buildString {
                remainingExtraImgs.forEach { append(emitImage(it, "图片")) }
            }.trim()
        } else {
            ""
        }

        val authorName = platform.authorName?.trim().orEmpty()
        val resolvedAuthorAvatar = platform.authorAvatarUrl?.trim()?.takeIf { it.isNotBlank() }?.let { rawAv ->
            val absUrl = resolveUrl(url, rawAv) ?: rawAv
            resolveImagePath?.invoke(absUrl)?.takeIf { it.isNotBlank() } ?: absUrl
        }.orEmpty()
        val authorMarker = ClippedAuthorMeta.encodeMarker(authorName, resolvedAuthorAvatar)

        val timeLabel = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(clippedAt))
        val fullMarkdown = buildString {
            if (gallerySection.isNotBlank()) {
                append(gallerySection).append("\n\n")
            }
            if (pinnedAudioVideoSection.isNotBlank()) {
                append(pinnedAudioVideoSection).append("\n\n")
            }
            append("> 来源：[").append(platformDisplayName(url)).append("](").append(url).append(")")
            if (authorName.isNotBlank()) {
                append(" · ").append(authorName)
            }
            append("\n")
            append("> 剪藏时间：").append(timeLabel).append("\n\n")
            if (bodyWithoutPinnedMedia.isNotBlank()) {
                append(bodyWithoutPinnedMedia)
            }
            if (extraStandaloneImages.isNotBlank()) {
                if (bodyWithoutPinnedMedia.isNotBlank()) append("\n\n")
                append(extraStandaloneImages)
            }
            if (bodyWithoutPinnedMedia.isBlank() && extraStandaloneImages.isBlank() && gallerySection.isBlank() && pinnedAudioVideoSection.isBlank()) {
                append("（未能从该网页提取到正文内容，可点击上方来源链接查看原文。）")
            }
            if (authorMarker.isNotBlank()) {
                append("\n\n").append(authorMarker)
            }
        }
        return ClippedArticle(
            url = url,
            title = title,
            markdown = fullMarkdown,
            imageCount = imageCount,
            audioCount = audioCount,
            videoCount = videoCount,
            localAudioPaths = savedAudioPaths.distinct(),
            localVideoPaths = savedVideoPaths.distinct(),
            authorName = authorName,
            authorAvatarPath = resolvedAuthorAvatar,
        )
    }

    internal fun platformDisplayName(url: String): String {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            "xiaohongshu.com" in lower || "xhslink.com" in lower -> "小红书"
            "mp.weixin.qq.com" in lower -> "微信公众号"
            "zhihu.com" in lower -> "知乎"
            "weibo.com" in lower || "weibo.cn" in lower -> "微博"
            "toutiao.com" in lower -> "今日头条"
            "baijiahao.baidu.com" in lower -> "百度百家号"
            "sohu.com" in lower -> "搜狐"
            "coolapk.com" in lower -> "酷安"
            "douban.com" in lower -> "豆瓣"
            "sspai.com" in lower -> "少数派"
            "xiaoyuzhoufm.com" in lower -> "小宇宙播客"
            "bilibili.com" in lower || "b23.tv" in lower -> "哔哩哔哩"
            "douyin.com" in lower || "iesdouyin.com" in lower -> "抖音"
            "channels.weixin.qq.com" in lower || "finder.video.qq.com" in lower || ("weixin.qq.com" in lower && "/sph/" in lower) -> "微信视频号"
            "youtube.com" in lower || "youtu.be" in lower -> "YouTube"
            "x.com" in lower || "twitter.com" in lower -> "X"
            "github.com" in lower -> "GitHub"
            else -> "原网页"
        }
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

    internal fun extractDivById(html: String, id: String): String? {
        val openPattern = Regex("""<div\b[^>]*\bid=["']${Regex.escape(id)}["'][^>]*>""", RegexOption.IGNORE_CASE)
        return extractBalancedDiv(html, openPattern)
    }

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

        text = text.replace(
            Regex("""<video\b[^>]*>.*?</video>|<video\b[^>]*/?>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { match ->
            val block = match.value
            val rawSrc = extractMediaSrc(block)
            val resolved = rawSrc?.let { resolveUrl(baseUrl, decodeEntities(it)) }
            if (resolved != null) onVideo(resolved) else ""
        }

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

        for (level in 1..6) {
            val prefix = "#".repeat(level)
            text = text.replace(
                Regex("""<h$level\b[^>]*>(.*?)</h$level>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
            ) { "\n\n$prefix ${stripTags(it.groupValues[1]).trim()}\n\n" }
        }
        // Xiaoyuzhou timestamp anchors (<a class="timestamp" data-timestamp="1380">23:00</a>)
        text = text.replace(
            Regex("""<a\b[^>]*class=["'][^"']*timestamp[^"']*["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        ) { "**${stripTags(it.groupValues[1]).trim()}**" }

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
