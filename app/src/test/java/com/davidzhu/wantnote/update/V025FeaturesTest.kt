package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.audio.SttProviderType
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.transfer.WebClipperHistoryStore
import com.davidzhu.wantnote.transfer.WebClipperPlatformParsers
import com.davidzhu.wantnote.transfer.WebClipperService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.launch
import org.junit.Test

class V025FeaturesTest {

    @Test
    fun mediaStorage_classifiesAudioAndProtectsUserAvatar() {
        assertEquals(MediaStorage.AttachmentKind.AUDIO, MediaStorage.kindOf("media/rec.wav"))
        assertEquals(MediaStorage.AttachmentKind.AUDIO, MediaStorage.kindOf("media/clip.mp3", "FILE"))
        assertEquals(MediaStorage.AttachmentKind.AUDIO, MediaStorage.kindOf("media/voice.aac"))
        assertEquals(MediaStorage.AttachmentKind.IMAGE, MediaStorage.kindOf("media/pic.jpg"))
        assertEquals(MediaStorage.AttachmentKind.VIDEO, MediaStorage.kindOf("media/v.mp4"))
        assertEquals(MediaStorage.AttachmentKind.FILE, MediaStorage.kindOf("media/doc.pdf"))

        assertTrue(MediaStorage.isAvatarProtected("media/avatar_1.jpg", "media/avatar_1.jpg"))
        assertTrue(MediaStorage.isAvatarProtected("media/avatar_1.jpg", "/storage/WantNote/media/avatar_1.jpg"))
        assertFalse(MediaStorage.isAvatarProtected("media/other.jpg", "media/avatar_1.jpg"))
        assertFalse(MediaStorage.isAvatarProtected("media/other.jpg", ""))
    }

    @Test
    fun webClipper_mapsAntiHotlinkReferersForAllPlatforms() {
        assertEquals(
            "https://sspai.com/",
            WebClipperPlatformParsers.refererForMedia("https://cdnfile.sspai.com/2026/a.png", "https://sspai.com/post/123"),
        )
        assertEquals(
            "https://mp.weixin.qq.com/",
            WebClipperPlatformParsers.refererForMedia("https://mmbiz.qpic.cn/mmbiz_png/a/640", "https://mp.weixin.qq.com/s/x"),
        )
        assertEquals(
            "https://www.zhihu.com/",
            WebClipperPlatformParsers.refererForMedia("https://picx.zhimg.com/v2-abc.jpg", "https://zhuanlan.zhihu.com/p/1"),
        )
        assertEquals(
            "https://www.douban.com/",
            WebClipperPlatformParsers.refererForMedia("https://img1.doubanio.com/view/a.jpg", "https://www.douban.com/note/1"),
        )
        assertEquals(
            "https://weibo.com/",
            WebClipperPlatformParsers.refererForMedia("https://wx1.sinaimg.cn/large/a.jpg", "https://m.weibo.cn/status/1"),
        )
        assertEquals(
            "https://www.xiaohongshu.com/",
            WebClipperPlatformParsers.refererForMedia("https://sns-webpic-qc.xhscdn.com/a.webp", "https://www.xiaohongshu.com/explore/1"),
        )
    }

    @Test
    fun webClipper_extractsWeChatPicturePostAndEmbeddedAudioVideo() {
        val wxPicHtml = """
            <html>
              <head><title>微信贴图测试</title></head>
              <body>
                <script>
                  var msg_desc = '这是一条微信公众号贴图消息';
                  window.picture_page_info_list = [
                    { cdn_url: 'https://mmbiz.qpic.cn/mmbiz_jpg/pic1/0?wx_fmt=jpeg' },
                    { cdn_url: 'https://mmbiz.qpic.cn/mmbiz_png/pic2/0?wx_fmt=png' }
                  ];
                </script>
                <mpvoice voice_encode_fileid="wx_voice_001" name="现场采访"></mpvoice>
              </body>
            </html>
        """.trimIndent()
        val article = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/picpost",
            html = wxPicHtml,
            resolveImagePath = { "media/img_${it.hashCode()}.jpg" },
            resolveAudioPath = { "media/wx_voice.mp3" },
        )
        assertEquals(2, article.imageCount)
        assertEquals(1, article.audioCount)
        assertTrue(article.markdown.contains("这是一条微信公众号贴图消息"))
        assertTrue(article.markdown.contains("[[file:media/wx_voice.mp3|现场采访.mp3]]"))
    }

    @Test
    fun webClipper_extractsXiaohongshuAndGenericAudioVideoTags() {
        val xhsHtml = """
            <html>
              <body>
                <script>window.__INITIAL_STATE__={"note":{"title":"小红书攻略","desc":"很好用的方法","imageList":[{"urlDefault":"https://sns-webpic-qc.xhscdn.com/img1.jpg"}],"video":{"media":{"stream":{"h264":[{"masterUrl":"https://sns-video-bd.xhscdn.com/demo.mp4"}]}}}}}</script>
              </body>
            </html>
        """.trimIndent()
        val xhs = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/12345",
            html = xhsHtml,
            resolveImagePath = { "media/xhs_1.jpg" },
            resolveVideoPath = { "media/xhs_1.mp4" },
        )
        assertEquals("小红书攻略", xhs.title)
        assertEquals(1, xhs.imageCount)
        assertEquals(1, xhs.videoCount)
        assertTrue(xhs.markdown.contains("![图片](media/xhs_1.jpg)"))
        assertTrue(xhs.markdown.contains("[视频](media/xhs_1.mp4)"))

        val sspaiHtml = """
            <html>
              <head><title>少数派评测</title></head>
              <body>
                <div class="article-body">
                  <p>正文内容</p>
                  <img src="https://cdnfile.sspai.com/2026/11/hero.png" />
                  <audio src="https://cdnfile.sspai.com/2026/11/podcast.mp3" title="播客片段"></audio>
                  <video><source src="https://cdnfile.sspai.com/2026/11/demo.mp4" /></video>
                </div>
              </body>
            </html>
        """.trimIndent()
        val sspai = WebClipperService.parseHtmlToClippedArticle(
            url = "https://sspai.com/post/99999",
            html = sspaiHtml,
            resolveImagePath = { "media/sspai_hero.png" },
            resolveAudioPath = { "media/sspai_pod.mp3" },
            resolveVideoPath = { "media/sspai_demo.mp4" },
        )
        assertEquals(1, sspai.imageCount)
        assertEquals(1, sspai.audioCount)
        assertEquals(1, sspai.videoCount)
        assertTrue(sspai.markdown.contains("![图片](media/sspai_hero.png)"))
        assertTrue(sspai.markdown.contains("[[file:media/sspai_pod.mp3|播客片段]]"))
        assertTrue(sspai.markdown.contains("[视频](media/sspai_demo.mp4)"))
    }

    @Test
    fun webClipper_extractsWeChatJsVoiceXiaoyuzhouAndWeChatChannels() {
        // 1. 微信 JS voice_encode_fileid
        val wxJsVoice = """
            <html><head><title>微信语音文章</title></head><body>
              <div id="js_content"><p>听一下这段语音</p></div>
              <script>var voice_in_appmsg = { voice_encode_fileid: 'MjM5OTAxMjM0NTY=' };</script>
            </body></html>
        """.trimIndent()
        val wxRes = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/voice1",
            html = wxJsVoice,
            resolveAudioPath = { "media/wx_v1.mp3" },
        )
        assertEquals(1, wxRes.audioCount)
        assertTrue(wxRes.markdown.contains("[[file:media/wx_v1.mp3|微信语音.mp3]]"))

        // 2. 小宇宙播客单集
        val xyzHtml = """
            <html><head><meta property="og:title" content="小宇宙播客测试" /></head><body>
              <script id="__NEXT_DATA__" type="application/json">
                {"props":{"pageProps":{"episode":{"title":"第100期：AI 笔记革命","shownotes":"<p>本期节目讨论笔记工具演进。</p>","enclosure":{"url":"https://media.xyzcdn.net/ep100.m4a"}}}}}
              </script>
            </body></html>
        """.trimIndent()
        val xyzRes = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaoyuzhoufm.com/episode/abc123",
            html = xyzHtml,
            resolveAudioPath = { "media/xyz_ep100.m4a" },
        )
        assertEquals("第100期：AI 笔记革命", xyzRes.title)
        assertEquals(1, xyzRes.audioCount)
        assertTrue(xyzRes.markdown.contains("[[file:media/xyz_ep100.m4a|第100期：AI 笔记革命.m4a]]"))
        assertTrue(xyzRes.markdown.contains("本期节目讨论笔记工具演进。"))

        // 3. 微信视频号
        val chHtml = """
            <html><head>
              <meta property="og:title" content="视频号干货分享" />
              <meta property="og:description" content="三分钟讲清效率工作流" />
              <meta property="og:video" content="https://finder.video.qq.com/251/demo.mp4" />
            </head><body></body></html>
        """.trimIndent()
        val chRes = WebClipperService.parseHtmlToClippedArticle(
            url = "https://channels.weixin.qq.com/web/pages/feed?id=1",
            html = chHtml,
            resolveVideoPath = { "media/channels_1.mp4" },
        )
        assertEquals("视频号干货分享", chRes.title)
        assertEquals(1, chRes.videoCount)
        assertTrue(chRes.markdown.contains("[视频](media/channels_1.mp4)"))
    }

    @Test
    fun sttDurationPolicy_andClipperHistoryNormalization() {
        val (sfOk30m, sfHint30m) = SpeechToTextService.checkDurationPolicy(SttProviderType.SILICONFLOW, 30L * 60 * 1000)
        assertTrue(sfOk30m)
        assertTrue(sfHint30m!!.contains("1 小时"))

        val (sfOk65m, sfErr65m) = SpeechToTextService.checkDurationPolicy(SttProviderType.SILICONFLOW, 65L * 60 * 1000)
        assertFalse(sfOk65m)
        assertTrue(sfErr65m!!.contains("阿里云 NLS"))

        val (aliOk120m, aliHint) = SpeechToTextService.checkDurationPolicy(SttProviderType.ALIYUN_NLS, 120L * 60 * 1000)
        assertTrue(aliOk120m)
        assertTrue(aliHint!!.contains("不受 1 小时"))

        assertEquals(
            "https://mp.weixin.qq.com/s/abc",
            WebClipperHistoryStore.normalizeKey("https://mp.weixin.qq.com/s/abc/#wechat_redirect"),
        )
    }

    @Test
    fun v0252_wechatChannelsRejectedXiaoyuzhouUnicodeDecodedXiaohongshuVideoEnhanced() {
        // 1. 微信视频号直接提示不支持剪藏
        // 0.37.5：已支持微信视频号剪藏，不再拦截
        assertEquals(
            null,
            WebClipperPlatformParsers.unsupportedReasonFor("https://weixin.qq.com/sph/AbCdEfGh123"),
        )
        assertEquals(
            null,
            WebClipperPlatformParsers.unsupportedReasonFor("https://channels.weixin.qq.com/web/pages/feed?id=1"),
        )
        assertEquals(null, WebClipperPlatformParsers.unsupportedReasonFor("https://mp.weixin.qq.com/s/normal"))

        // 2. 小宇宙 \u003c / \u003e 时间戳乱码解析
        val xyzUnicodeHtml = """
            <html><body>
              <script id="__NEXT_DATA__" type="application/json">
                {"props":{"pageProps":{"episode":{"title":"AI 对话","shownotes":"\u003cspan\u003e\u003ca class=\"timestamp\" data-timestamp=\"1380\"\u003e23:00\u003c/a\u003e | AI不是另一个人类\u003c/span\u003e\u003cbr\u003e\u003cspan\u003e\u003ca class=\"timestamp\" data-timestamp=\"1578\"\u003e26:18\u003c/a\u003e | AI冲击最大的\u003c/span\u003e","enclosure":{"url":"https://media.xyzcdn.net/ep.m4a"}}}}}
              </script>
            </body></html>
        """.trimIndent()
        val xyz = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaoyuzhoufm.com/episode/xyz999",
            html = xyzUnicodeHtml,
            resolveAudioPath = { "media/xyz.m4a" },
        )
        assertFalse(xyz.markdown.contains("\\u003"))
        assertFalse(xyz.markdown.contains("u003e"))
        assertTrue(xyz.markdown.contains("**23:00** | AI不是另一个人类"))
        assertTrue(xyz.markdown.contains("**26:18** | AI冲击最大的"))

        // 3. 小红书 originVideoKey + backupUrls + \u002F 视频提取
        val xhsVidHtml = """
            <html><body>
              <script>window.__INITIAL_STATE__={"note":{"title":"小红书视频测试","desc":"视频说明","video":{"consumer":{"originVideoKey":"spectrum/1040g00g_demo"},"media":{"stream":{"h264":[{"masterUrl":"https:\u002F\u002Fsns-video-hw.xhscdn.com\u002Fstream\u002Fabc","backupUrls":["https:\u002F\u002Fsns-video-qc.xhscdn.com\u002Fstream\u002Fabc"]}]}}}}}</script>
            </body></html>
        """.trimIndent()
        val tried = mutableListOf<String>()
        val xhs = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/vid123",
            html = xhsVidHtml,
            resolveVideoPath = { u ->
                tried += u
                if ("sns-video-hw" in u) "media/xhs_ok.mp4" else null
            },
        )
        assertEquals(1, xhs.videoCount)
        assertTrue(tried.any { it.contains("spectrum/1040g00g_demo") })
        assertTrue(xhs.markdown.contains("[视频](media/xhs_ok.mp4)"))
    }

    @Test
    fun v0254_settingsGroups_matchApprovedFiveCardSections() {
        val groups = com.davidzhu.wantnote.ui.settings.SettingsGroups
        assertEquals(
            listOf("账号与概览", "外观与编辑", "内容管理", "数据与智能", "其他"),
            groups.map { it.title },
        )
        assertEquals(14, com.davidzhu.wantnote.ui.settings.SettingsEntries.size)
        assertEquals(listOf("账号管理", "数据统计"), groups[0].entries.map { it.title })
        assertEquals(listOf("通用设置", "编辑器设置"), groups[1].entries.map { it.title })
        assertEquals(listOf("卡片盒管理", "标签管理", "附件管理", "剪藏管理", "图床设置"), groups[2].entries.map { it.title })
        assertEquals(listOf("备份与同步", "导入导出", "生态互联", "AI设置"), groups[3].entries.map { it.title })
        assertEquals(listOf("关于"), groups[4].entries.map { it.title })
    }

    @Test
    fun v0255_photoGalleryCodec_roundTrips() {
        val md = com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.encodeGalleryBlock(
            listOf("media/img1.jpg", "media/img2.png", "  ", "media/img3.webp")
        )
        assertTrue(md.startsWith("```gallery\n"))
        val inner = md.removePrefix("```").removeSuffix("```").trim()
        assertTrue(com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.isGalleryCodeBlock(inner))
        assertEquals(
            listOf("media/img1.jpg", "media/img2.png", "media/img3.webp"),
            com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.parseImagePaths(inner),
        )
    }

    @Test
    fun v0255_autoCloudSync_configAndManifestTimestampParsing() {
        val cfg = com.davidzhu.wantnote.sync.AutoCloudSyncConfig(
            intervalSyncEnabled = true,
            intervalMinutes = 60,
            changeSyncEnabled = true,
        )
        assertTrue(cfg.intervalSyncEnabled && cfg.changeSyncEnabled)
        assertEquals("1小时", com.davidzhu.wantnote.sync.AutoCloudSyncConfig.intervalLabel(60))
        assertEquals("30分钟", com.davidzhu.wantnote.sync.AutoCloudSyncConfig.intervalLabel(30))
        assertEquals(
            1732980000123L,
            com.davidzhu.wantnote.sync.CloudSyncCoordinator.parseManifestExportedAt(
                """{"schemaVersion":2,"exportedAt":1732980000123}"""
            ),
        )
        assertEquals(0L, com.davidzhu.wantnote.sync.CloudSyncCoordinator.parseManifestExportedAt(""))
    }

    @Test
    fun v0255_noteWithDetails_exposesVideoAndAudioFirstMedia() {
        val note = com.davidzhu.wantnote.data.Note(
            id = "n1",
            title = "音频笔记",
            body = "",
            createdAt = 1L,
            updatedAt = 2L,
        )
        val audioBlock = com.davidzhu.wantnote.data.NoteBlock(
            id = "b1",
            noteId = "n1",
            type = "FILE",
            text = "",
            indent = 0,
            checked = false,
            fontSize = "NORMAL",
            mediaPath = "media/voice.m4a",
            sortOrder = 0,
        )
        val details = com.davidzhu.wantnote.data.NoteWithDetails(
            note = note,
            blocks = listOf(audioBlock),
            tags = emptyList(),
            noteBox = null,
        )
        assertEquals(audioBlock, details.firstAudioBlock)
        assertEquals(audioBlock, details.firstMedia)
    }

    @Test
    fun v0256_xiaohongshuMultiImage_rendersPhotoGalleryBlock() {
        val xhsMultiImgHtml = """
            <html><head><title>小红书多图笔记</title></head><body>
            <script>window.__INITIAL_STATE__={
              "note":{
                "noteDetailMap":{
                  "n1":{
                    "note":{
                      "title":"周末咖啡探店",
                      "desc":"三家宝藏咖啡馆分享",
                      "imageList":[
                        {"urlDefault":"https://sns-webpic-qc.xhscdn.com/pic1.jpg"},
                        {"urlDefault":"https://sns-webpic-qc.xhscdn.com/pic2.jpg"},
                        {"urlDefault":"https://sns-webpic-qc.xhscdn.com/pic3.jpg"}
                      ]
                    }
                  }
                }
              }
            }</script></body></html>
        """.trimIndent()
        val clipped = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/multi123",
            html = xhsMultiImgHtml,
            resolveImagePath = { u -> "media/${u.substringAfterLast('/')}" },
        )
        assertEquals(3, clipped.imageCount)
        assertTrue(clipped.markdown.contains("```gallery"))
        assertTrue(clipped.markdown.contains("media/pic1.jpg"))
        assertTrue(clipped.markdown.contains("media/pic2.jpg"))
        assertTrue(clipped.markdown.contains("media/pic3.jpg"))

        val shortLinkClipped = WebClipperService.parseHtmlToClippedArticle(
            url = "https://xhslink.com/a/demo123",
            html = xhsMultiImgHtml,
            resolveImagePath = { u -> "media/${u.substringAfterLast('/')}" },
        )
        assertTrue(shortLinkClipped.markdown.contains("```gallery"))
    }

    @Test
    fun v0257_markdownCodec_preservesGalleryCodeBlockRoundTrip() {
        val raw = """
            # 小红书多图笔记

            正文介绍

            ```gallery
            media/pic1.jpg
            media/pic2.jpg
            media/pic3.jpg
            ```
        """.trimIndent()
        val doc = com.davidzhu.wantnote.transfer.MarkdownCodec.parseDocument(raw, fallbackTitle = "测试", isHtml = false)
        val galleryBlock = doc.blocks.firstOrNull {
            it.type == com.davidzhu.wantnote.data.BlockType.CODE &&
                com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.isGalleryCodeBlock(it.text)
        }
        assertTrue(galleryBlock != null)
        assertEquals(
            listOf("media/pic1.jpg", "media/pic2.jpg", "media/pic3.jpg"),
            com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.parseImagePaths(galleryBlock!!.text),
        )
        val formatted = com.davidzhu.wantnote.transfer.MarkdownCodec.render(doc.title, doc.blocks)
        assertTrue(formatted.contains("```gallery\nmedia/pic1.jpg\nmedia/pic2.jpg\nmedia/pic3.jpg\n```"))
    }

    @Test
    fun v0258_galleryPlacedAtTopAndExposedAsNineGridAndCover() {
        val xhsHtml = """
            <html><head><title>小红书置顶图集</title></head><body>
            <script>window.__INITIAL_STATE__={
              "note":{"noteDetailMap":{"n1":{"note":{
                "title":"京都秋日",
                "desc":"红叶与寺庙",
                "imageList":[
                  {"urlDefault":"https://sns-webpic-qc.xhscdn.com/a1.jpg"},
                  {"urlDefault":"https://sns-webpic-qc.xhscdn.com/a2.jpg"},
                  {"urlDefault":"https://sns-webpic-qc.xhscdn.com/a3.jpg"},
                  {"urlDefault":"https://sns-webpic-qc.xhscdn.com/a4.jpg"}
                ]
              }}}}
            }</script></body></html>
        """.trimIndent()
        val clipped = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/top1",
            html = xhsHtml,
            resolveImagePath = { u -> "media/${u.substringAfterLast('/')}" },
        )
        // 图集必须位于整篇笔记最顶部
        assertTrue(clipped.markdown.trimStart().startsWith("```gallery\n"))

        val note = com.davidzhu.wantnote.data.Note(
            id = "n_gallery",
            title = clipped.title,
            body = clipped.markdown,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val galleryBlock = com.davidzhu.wantnote.data.NoteBlock(
            id = "b_g",
            noteId = "n_gallery",
            type = "CODE",
            text = "gallery\nmedia/a1.jpg\nmedia/a2.jpg\nmedia/a3.jpg\nmedia/a4.jpg",
            indent = 0,
            checked = false,
            fontSize = "NORMAL",
            mediaPath = "",
            sortOrder = 0,
        )
        val details = com.davidzhu.wantnote.data.NoteWithDetails(
            note = note,
            blocks = listOf(galleryBlock),
            tags = emptyList(),
            noteBox = null,
        )
        assertEquals(
            listOf("media/a1.jpg", "media/a2.jpg", "media/a3.jpg", "media/a4.jpg"),
            details.galleryImagePaths,
        )
        // 极简视图通过 firstMedia 拿到首图
        assertEquals("media/a1.jpg", details.firstMedia?.mediaPath)
        // 朋友圈/九宫格提取包含全部图集图片
        assertEquals(
            listOf("media/a1.jpg", "media/a2.jpg", "media/a3.jpg", "media/a4.jpg"),
            com.davidzhu.wantnote.ui.home.extractMomentImages(details),
        )
    }

    @Test
    fun v0260_clippedAudioAndVideo_pinnedToTopOfNote() {
        val xyzHtml = """
            <html><head><title>播客测试</title></head><body>
            <script id="__NEXT_DATA__" type="application/json">{
              "props":{"pageProps":{"episode":{
                "title":"AI时代",
                "shownotes":"<p>这是一段播客介绍文字</p>",
                "enclosure":{"url":"https://media.xyzcdn.net/ep1.m4a"}
              }}}
            }</script></body></html>
        """.trimIndent()
        val audioClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaoyuzhoufm.com/episode/abc123",
            html = xyzHtml,
            resolveAudioPath = { "media/ep1.m4a" },
        )
        val audioPos = audioClip.markdown.indexOf("media/ep1.m4a")
        val bodyPos = audioClip.markdown.indexOf("这是一段播客介绍文字")
        assertTrue(audioPos >= 0 && bodyPos > audioPos)
        assertTrue(audioClip.markdown.trimStart().startsWith("[[file:media/ep1.m4a"))

        val xhsVidHtml = """
            <html><head><title>视频测试</title></head><body>
            <script>window.__INITIAL_STATE__={
              "note":{"noteDetailMap":{"v1":{"note":{
                "title":"探店视频",
                "desc":"正文文案在下面",
                "video":{"media":{"stream":{"h264":[{"masterUrl":"https://sns-video-hw.xhscdn.com/demo.mp4"}]}}}
              }}}}
            }</script></body></html>
        """.trimIndent()
        val videoClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/vidtop",
            html = xhsVidHtml,
            resolveVideoPath = { "media/demo.mp4" },
        )
        val videoPos = videoClip.markdown.indexOf("[视频](media/demo.mp4)")
        val descPos = videoClip.markdown.indexOf("正文文案在下面")
        assertTrue(videoPos >= 0 && descPos > videoPos)
        assertTrue(videoClip.markdown.trimStart().startsWith("[视频](media/demo.mp4)"))
    }

    @Test
    fun v0261_deduplicatesWatermarkedImagesAndParsesLivePhotoMp4() {
        // 1. 小红书去重：同一张图同时有 nd_prv（带水印）与 nd_dft（无水印）时，仅保留无水印 nd_dft 1 份
        val xhsUrls = listOf(
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831aaa!nd_dft_wlteh_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831aaa!nd_prv_wlteh_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831bbb!nd_dft_wlteh_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831bbb!nd_prv_wlteh_webp_3",
        )
        val cleanXhs = com.davidzhu.wantnote.transfer.WebClipperPlatformParsers.deduplicateXiaohongshuImages(xhsUrls)
        assertEquals(2, cleanXhs.size)
        assertTrue(cleanXhs.all { "nd_prv" in it && "nd_dft" !in it })

        // 2. 小绿书去重：剔除 watermark_info 内的水印图，只保留干净原图
        val wxHtml = """
            <html><head><title>小绿书去水印测试</title></head><body>
            <script>
            var picture_page_info_list = [
              {
                cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/abc111/0?wx_fmt=jpeg'),
                watermark_info: { cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/wm111/0?wx_fmt=jpeg') }
              },
              {
                cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/abc222/0?wx_fmt=jpeg'),
                watermark_info: { cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/wm222/0?wx_fmt=jpeg') }
              }
            ];
            </script></body></html>
        """.trimIndent()
        val wxClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/testpic123",
            html = wxHtml,
            resolveImagePath = { u -> "media/${u.substringBefore('?').substringAfter("mmbiz_jpg/").replace('/', '_')}.jpg" },
        )
        assertEquals(2, wxClip.imageCount)
        assertTrue(wxClip.markdown.contains("abc111"))
        assertTrue(wxClip.markdown.contains("abc222"))
        assertTrue(!wxClip.markdown.contains("wm111"))
        assertTrue(!wxClip.markdown.contains("wm222"))

        // 3. Live Photo (Motion Photo) 内嵌 MP4 解析校验
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val fakeMp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0x00, 0x00, 0x00, 0x08, 'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(),
        )
        val vivoGapLivePhoto = ByteArray(64) + fakeJpeg + ByteArray(8192) + fakeMp4
        val vivoExtracted = com.davidzhu.wantnote.media.LivePhotoHelper.extractEmbeddedMp4(vivoGapLivePhoto)
        assertTrue(vivoExtracted != null && vivoExtracted.size == fakeMp4.size)
        val combined = ByteArray(64) + fakeJpeg + fakeMp4
        val extracted = com.davidzhu.wantnote.media.LivePhotoHelper.extractEmbeddedMp4(combined)
        assertTrue(extracted != null)
        assertEquals(fakeMp4.size, extracted!!.size)
        assertEquals("media/photo1.live.mp4", com.davidzhu.wantnote.media.LivePhotoHelper.companionVideoPath("media/photo1.jpg"))
    }

    @Test
    fun v0263_nestedWatermarkInfoAndWatermarkStyleEliminated() {
        // 1. 小红书：带 wlteh（小红书字样水印）的图必须被淘汰，只留无水印版本
        val xhsMixed = listOf(
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831aaa!nd_prv_wlteh_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831aaa!nd_dft_wgth_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831bbb!nd_dft_wlteh_webp_3",
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831bbb",
        )
        val xhsRes = com.davidzhu.wantnote.transfer.WebClipperPlatformParsers.deduplicateXiaohongshuImages(xhsMixed)
        assertEquals(2, xhsRes.size)
        assertTrue(xhsRes.none { "wlteh" in it })
        assertEquals("https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831aaa!nd_dft_wgth_webp_3", xhsRes[0])
        assertEquals("https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831bbb", xhsRes[1])

        // 2. 小绿书：即使 watermark_info 内部还有多层大括号嵌套，也只提取顶层无水印主 cdn_url
        val nestedWxHtml = """
            <html><head><title>小绿书嵌套水印测试</title></head><body>
            <script>
            var picture_page_info_list = [
              {
                cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/clean_1/0?wx_fmt=jpeg'),
                theme_color: { r: 255, g: 255, b: 255 },
                watermark_info: {
                  meta: { tag: 'xhs' },
                  cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/watermarked_1/0?wx_fmt=jpeg')
                }
              },
              {
                watermark_info: {
                  meta: { tag: 'xhs' },
                  cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/watermarked_2/0?wx_fmt=jpeg')
                },
                cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/clean_2/0?wx_fmt=jpeg')
              }
            ];
            </script></body></html>
        """.trimIndent()
        val wxClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/nestedpic",
            html = nestedWxHtml,
            resolveImagePath = { u -> "media/${u.substringBefore('?').substringAfter("mmbiz_jpg/").replace('/', '_')}.jpg" },
        )
        assertEquals(2, wxClip.imageCount)
        assertTrue(wxClip.markdown.contains("clean_1"))
        assertTrue(wxClip.markdown.contains("clean_2"))
        assertTrue(!wxClip.markdown.contains("watermarked_1"))
        assertTrue(!wxClip.markdown.contains("watermarked_2"))
    }

    @Test
    fun v0264_wechatBracketArrayAndXhsWatermarkFreeCandidates() {
        val itemsJs = (1..10).joinToString(",") { idx ->
            """
            {
              cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/clean_$idx/0?wx_fmt=jpeg'),
              tags: ['a', 'b'],
              watermark_info: {
                cdn_url: JsDecode('https://mmbiz.qpic.cn/mmbiz_jpg/wm_$idx/0?wx_fmt=jpeg')
              }
            }
            """.trimIndent()
        }
        val wxHtml = """
            <html><head><title>小绿书10图测试</title></head><body>
            <script>
            var msg_cdn_url = 'https://mmbiz.qpic.cn/mmbiz_jpg/clean_1/0?wx_fmt=jpeg';
            var picture_page_info_list = [$itemsJs].slice(0, 20);
            </script></body></html>
        """.trimIndent()
        val wxClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/tenpics",
            html = wxHtml,
            resolveImagePath = { u -> "media/${u.substringBefore('?').substringAfter("mmbiz_jpg/").replace('/', '_')}.jpg" },
        )
        assertEquals(10, wxClip.imageCount)
        assertTrue(!wxClip.markdown.contains("wm_"))

        val cands = com.davidzhu.wantnote.transfer.WebClipperPlatformParsers.xhsWatermarkFreeCandidates(
            "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831xyz!nd_dft_wlteh_webp_3",
        )
        assertTrue(cands.first() == "https://sns-webpic-qc.xhscdn.com/20261130/sig/1040g00831xyz")
        assertTrue("https://sns-img-bd.xhscdn.com/1040g00831xyz" in cands)
        assertTrue(cands.last().endsWith("!nd_dft_wlteh_webp_3"))
    }

    @Test
    fun v0270_boxPatternsAndPlatformSourceLinkAndReviewDefault() {
        // 1. 剪藏来源显示平台名超链接，不直接暴露长 URL 源码
        val wxHtml = "<html><head><title>测试文章</title></head><body><div id='js_content'><p>正文</p></div></body></html>"
        val xhsClip = WebClipperService.parseHtmlToClippedArticle(
            url = "https://www.xiaohongshu.com/explore/abc999?xsec_token=very_long_token",
            html = wxHtml,
        )
        assertTrue(xhsClip.markdown.contains("> 来源：[小红书](https://www.xiaohongshu.com/explore/abc999?xsec_token=very_long_token)"))
        assertTrue(!xhsClip.markdown.contains("> 来源：[https://"))

        // 2. 回顾页面默认背景色为「跟随主题」(color == null)
        assertEquals("跟随主题", com.davidzhu.wantnote.ui.insights.REVIEW_BG_PRESETS.first().label)
        assertEquals(null, com.davidzhu.wantnote.ui.insights.REVIEW_BG_PRESETS.first().color)

        // 3. 卡片盒内置 20 张淡色调底纹 & NoteBox 默认字段
        assertEquals(35, com.davidzhu.wantnote.ui.components.BoxPatternCatalog.PRESETS.size)
        assertEquals(35, com.davidzhu.wantnote.ui.components.BoxPatternCatalog.PRESETS.map { it.id }.distinct().size)
        val pat = com.davidzhu.wantnote.ui.components.BoxPatternCatalog.findBuiltin("builtin:01")
        assertTrue(pat != null && pat.name == "晨雾微蓝")
        assertTrue(com.davidzhu.wantnote.ui.components.BoxPatternCatalog.isCustomImage("media/custom_bg.jpg"))
        val box = com.davidzhu.wantnote.data.NoteBox(id = "b1", name = "读书", createdAt = 1L)
        assertEquals("", box.backgroundPattern)
    }

    @Test
    fun v0272_notePatternOverrideAnd23Presets() {
        val names = com.davidzhu.wantnote.ui.components.BoxPatternCatalog.PRESETS.map { it.name }
        assertTrue("压纹纸" in names)
        assertTrue("羊皮纸" in names)
        assertTrue("木纹纸" in names)

        assertEquals(
            "builtin:22",
            com.davidzhu.wantnote.ui.components.BoxPatternCatalog.resolveEffectivePattern("builtin:22", "builtin:01"),
        )
        assertEquals(
            "",
            com.davidzhu.wantnote.ui.components.BoxPatternCatalog.resolveEffectivePattern("none", "builtin:01"),
        )
        assertEquals(
            "builtin:01",
            com.davidzhu.wantnote.ui.components.BoxPatternCatalog.resolveEffectivePattern("", "builtin:01"),
        )
    }

    @Test
    fun v0274_webDavPathEncodingAndFolderTrailingSlash() {
        val client = com.davidzhu.wantnote.sync.WebDavClient(
            baseUrl = "https://dav.jianguoyun.com/dav",
            username = "u",
            password = "p",
        )
        assertEquals(
            "https://dav.jianguoyun.com/dav/wantnote/media/%E5%BE%AE%E4%BF%A1%E8%AF%AD%E9%9F%B3%201.mp3",
            client.join("wantnote/media/微信语音 1.mp3"),
        )
        assertEquals(
            "https://dav.jianguoyun.com/dav/wantnote/media/",
            client.join("wantnote/media/"),
        )
    }

    @Test
    fun v0281_cloudSyncHistoryCodecAndDurationFormat() {
        val items = listOf(
            com.davidzhu.wantnote.sync.CloudSyncHistoryRecord(
                startedAt = 1733000000000L,
                direction = "上传",
                summary = "笔记 10 篇 · 卡片盒 2 个 · 附件 5 个",
                success = true,
                resultMessage = "已上传",
                durationMs = 1540L,
            ),
            com.davidzhu.wantnote.sync.CloudSyncHistoryRecord(
                startedAt = 1732999000000L,
                direction = "下载",
                summary = "云端快照",
                success = false,
                resultMessage = "网络超时",
                durationMs = 420L,
            ),
        )
        val encoded = com.davidzhu.wantnote.sync.CloudSyncHistoryStore.encodeRecordsJson(items)
        val decoded = com.davidzhu.wantnote.sync.CloudSyncHistoryStore.parseRecordsJson(encoded)
        assertEquals(2, decoded.size)
        assertEquals("上传", decoded[0].direction)
        assertEquals(1540L, decoded[0].durationMs)
        assertTrue(!decoded[1].success)
        assertEquals("420ms", com.davidzhu.wantnote.sync.CloudSyncHistoryStore.formatDuration(420L))
        assertEquals("1.5s", com.davidzhu.wantnote.sync.CloudSyncHistoryStore.formatDuration(1540L))
    }

    @Test
    fun v0290_clipperSettings_defaultsAndContentControlFiltering() {
        val defaults = com.davidzhu.wantnote.transfer.ClipperSettings()
        assertTrue(defaults.enabled)
        assertTrue(defaults.clipImages)
        assertTrue(defaults.clipVideos)
        assertTrue(defaults.clipAudios)
        assertFalse(defaults.autoTranscribeAudio)
        assertFalse(defaults.autoTranscribeVideo)

        val html = """
            <html><head><title>多媒体测试页</title></head><body><article>
            <p>正文段落内容足够长以便被识别为主要内容区域，测试图片视频音频开关控制。</p>
            <img src="https://cdn.example.com/a.jpg" alt="图A" />
            <audio src="https://cdn.example.com/b.mp3" title="语音B"></audio>
            <video src="https://cdn.example.com/c.mp4"></video>
            </article></body></html>
        """.trimIndent()

        val allOn = WebClipperService.parseHtmlToClippedArticle(
            url = "https://example.com/post/1",
            html = html,
            resolveImagePath = { "media/a.jpg" },
            resolveAudioPath = { "media/b.mp3" },
            resolveVideoPath = { "media/c.mp4" },
            clipImages = true,
            clipVideos = true,
            clipAudios = true,
        )
        assertEquals(1, allOn.imageCount)
        assertEquals(1, allOn.audioCount)
        assertEquals(1, allOn.videoCount)
        assertEquals(listOf("media/b.mp3"), allOn.localAudioPaths)
        assertEquals(listOf("media/c.mp4"), allOn.localVideoPaths)

        val allOff = WebClipperService.parseHtmlToClippedArticle(
            url = "https://example.com/post/1",
            html = html,
            resolveImagePath = { "media/a.jpg" },
            resolveAudioPath = { "media/b.mp3" },
            resolveVideoPath = { "media/c.mp4" },
            clipImages = false,
            clipVideos = false,
            clipAudios = false,
        )
        assertEquals(0, allOff.imageCount)
        assertEquals(0, allOff.audioCount)
        assertEquals(0, allOff.videoCount)
        assertTrue(allOff.localAudioPaths.isEmpty())
        assertTrue(allOff.localVideoPaths.isEmpty())
        assertFalse(allOff.markdown.contains("media/a.jpg"))
        assertFalse(allOff.markdown.contains("media/b.mp3"))
        assertFalse(allOff.markdown.contains("media/c.mp4"))
    }

    @Test
    fun v0290_xiaoyuzhouCollectionExtraction_andMultiLineQueueUrls() {
        assertTrue(WebClipperService.isXiaoyuzhouCollectionUrl("https://www.xiaoyuzhoufm.com/podcast/6021f949a789fca4eff4492c"))
        assertTrue(WebClipperService.isXiaoyuzhouCollectionUrl("https://www.xiaoyuzhoufm.com/collection/abc123456789"))
        assertFalse(WebClipperService.isXiaoyuzhouCollectionUrl("https://www.xiaoyuzhoufm.com/episode/65a1b2c3d4e5f6a7b8c9d0e1"))

        val html = """
            <html><body>
            <a href="/episode/65a1b2c3d4e5f6a7b8c9d0e1">第一期</a>
            <a href="https://www.xiaoyuzhoufm.com/episode/65a1b2c3d4e5f6a7b8c9d0e2">第二期</a>
            <a href="/episode/65a1b2c3d4e5f6a7b8c9d0e1">重复链接</a>
            </body></html>
        """.trimIndent()
        val urls = WebClipperService.extractXiaoyuzhouCollectionUrls(
            rawUrl = "https://www.xiaoyuzhoufm.com/podcast/6021f949a789fca4eff4492c",
            html = html,
        )
        assertEquals(
            listOf(
                "https://www.xiaoyuzhoufm.com/episode/65a1b2c3d4e5f6a7b8c9d0e1",
                "https://www.xiaoyuzhoufm.com/episode/65a1b2c3d4e5f6a7b8c9d0e2",
            ),
            urls,
        )

        val multi = com.davidzhu.wantnote.transfer.WebClipperTaskQueue.extractTargetUrls(
            "https://example.com/a\nhttps://example.com/b\nhttps://example.com/a",
        )
        assertEquals(listOf("https://example.com/a", "https://example.com/b"), multi)
    }

    @Test
    fun v0291_audioPcmDecoder_streamingWavAndNonWavDetection() {
        val tmpDir = java.nio.file.Files.createTempDirectory("wn_v0291_").toFile()
        try {
            // 1. 模拟 MP4 文件头，确保不走 readBytes 快路径
            val fakeMp4 = java.io.File(tmpDir, "sample.mp4")
            fakeMp4.writeBytes(byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) + ByteArray(64))
            assertFalse(com.davidzhu.wantnote.audio.AudioPcmDecoder.isSmallStandardWavFile(fakeMp4))

            // 2. 构造标准 16kHz 单声道 WAV，验证流式输出 WAV 与流式切片文件
            val pcmPayload = ByteArray(3200) { (it % 127).toByte() }
            val srcWav = java.io.File(tmpDir, "src.wav")
            srcWav.outputStream().use { out ->
                out.write(com.davidzhu.wantnote.audio.AudioPcmDecoder.buildWavHeader(pcmPayload.size.toLong(), 16000, 1))
                out.write(pcmPayload)
            }
            assertTrue(com.davidzhu.wantnote.audio.AudioPcmDecoder.isSmallStandardWavFile(srcWav))

            val outWav = java.io.File(tmpDir, "out.wav")
            val written = com.davidzhu.wantnote.audio.AudioPcmDecoder.decodeTo16kMonoWavFile(srcWav, outWav)
            assertEquals(pcmPayload.size.toLong(), written)
            assertEquals(44L + pcmPayload.size, outWav.length())

            val chunkFiles = com.davidzhu.wantnote.audio.AudioPcmDecoder.decodeTo16kMonoPcmChunkFiles(
                file = srcWav,
                tempDir = tmpDir,
                maxChunkBytes = 1000,
            )
            assertEquals(4, chunkFiles.size)
            assertEquals(pcmPayload.size.toLong(), chunkFiles.sumOf { it.length() })
            chunkFiles.forEach { it.delete() }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun v0291_clipperAutoWatchClipboardDefaultsAndSupportedUrlFilter() {
        val cfg = com.davidzhu.wantnote.transfer.ClipperSettings()
        assertTrue(cfg.autoWatchClipboard)
        assertTrue(WebClipperService.isSupportedClipUrl("https://mp.weixin.qq.com/s/demo123"))
        assertTrue(WebClipperService.isSupportedClipUrl("https://www.xiaoyuzhoufm.com/podcast/6021f949a789fca4eff4492c"))
        assertFalse(WebClipperService.isSupportedClipUrl("ftp://example.com/file"))
        assertFalse(WebClipperService.isSupportedClipUrl("   "))
    }

    @Test
    fun v0292_webDavPropfindXmlParsing_extractsFilesAndSizes() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/wantnote/media/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/wantnote/media/photo%201.jpg</d:href>
                <d:propstat><d:prop><d:getcontentlength>12345</d:getcontentlength></d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/wantnote/media/voice.m4a</d:href>
                <d:propstat><d:prop><d:getcontentlength>98765</d:getcontentlength></d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val parsed = com.davidzhu.wantnote.sync.WebDavClient.parsePropfindFileSizes(xml)
        assertEquals(2, parsed.size)
        assertEquals(12345L, parsed["photo 1.jpg"])
        assertEquals(98765L, parsed["voice.m4a"])
    }

    @Test
    fun v0292_syncIncrementalPlanner_detectsEmptyIdenticalAndDelta() {
        val n1 = com.davidzhu.wantnote.data.Note(id = "n1", title = "A", body = "hello", createdAt = 1L, updatedAt = 10L)
        val n2 = com.davidzhu.wantnote.data.Note(id = "n2", title = "B", body = "world", createdAt = 2L, updatedAt = 20L)
        val a1 = com.davidzhu.wantnote.sync.SyncAttachment("media/a.jpg", 100L, "sha1")
        val a2 = com.davidzhu.wantnote.sync.SyncAttachment("media/b.jpg", 200L, "sha2")

        val local = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 1000L,
            notes = listOf(n1, n2),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            attachments = listOf(a1, a2),
        )
        // 1. 云端为空 -> 自动全量上传
        val fullPlan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(local, null)
        assertTrue(fullPlan.isFullUpload)
        assertTrue(fullPlan.hasChanges)
        assertEquals(2, fullPlan.attachmentsToUpload.size)

        // 2. 本地与云端完全一致 -> 增量比对无变更，跳过上传
        val noChangePlan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(local, local.copy(exportedAt = 999L))
        assertFalse(noChangePlan.isFullUpload)
        assertFalse(noChangePlan.hasChanges)
        assertTrue(noChangePlan.attachmentsToUpload.isEmpty())

        // 3. 仅 n2 更新且新增 a2 -> 仅增量上传变更项
        val remoteOlder = local.copy(
            notes = listOf(n1, n2.copy(updatedAt = 15L, body = "old")),
            attachments = listOf(a1),
        )
        val deltaPlan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(local, remoteOlder)
        assertFalse(deltaPlan.isFullUpload)
        assertTrue(deltaPlan.hasChanges)
        assertEquals(1, deltaPlan.changedNoteCount)
        assertEquals(listOf(a2), deltaPlan.attachmentsToUpload)
    }

    @Test
    fun v0293_newTwelveRichPastelPatterns_registeredWithDistinctTextures() {
        val presets = com.davidzhu.wantnote.ui.components.BoxPatternCatalog.PRESETS
        assertEquals(35, presets.size)
        val added = presets.filter { it.id.toInt() in 24..35 }
        assertEquals(12, added.size)
        assertEquals(12, added.map { it.texture }.distinct().size)
        val names = added.map { it.name }.toSet()
        assertTrue("青海波" in names)
        assertTrue("麻叶纹" in names)
        assertTrue("樱花信笺" in names)
        assertTrue("古典欧花" in names)
        assertTrue("水彩花环" in names)
        assertTrue("金箔云母" in names)
        assertTrue("竹叶清风" in names)
        assertTrue("中式回纹" in names)
        assertTrue("和纸胶带" in names)
        assertTrue("蕾丝花边" in names)
        assertTrue("星月夜笺" in names)
        assertTrue("邮票齿孔" in names)
        assertTrue(com.davidzhu.wantnote.ui.components.BoxPatternCatalog.findBuiltin("builtin:35") != null)
    }

    @Test
    fun v0294_fontScaleOption_includesExtraSmall() {
        val entries = com.davidzhu.wantnote.data.FontScaleOption.entries
        assertEquals(5, entries.size)
        assertEquals(com.davidzhu.wantnote.data.FontScaleOption.XSMALL, entries.first())
        assertEquals("超小", com.davidzhu.wantnote.data.FontScaleOption.XSMALL.label)
        assertEquals(0.72f, com.davidzhu.wantnote.data.FontScaleOption.XSMALL.scale, 0.001f)
        assertEquals(
            com.davidzhu.wantnote.data.FontScaleOption.XSMALL,
            com.davidzhu.wantnote.data.FontScaleOption.fromStorage("XSMALL"),
        )
    }

    @Test
    fun v0300_uiStylesQmuiCustom_andDefaultSmallFont() {
        assertEquals(com.davidzhu.wantnote.data.FontScaleOption.SMALL, com.davidzhu.wantnote.data.AppSettings.DEFAULT.fontScaleOption)
        assertEquals(com.davidzhu.wantnote.data.FontScaleOption.SMALL, com.davidzhu.wantnote.data.FontScaleOption.fromStorage(null))

        assertEquals(4, com.davidzhu.wantnote.data.UiStyle.entries.size)
        assertEquals("QMUI", com.davidzhu.wantnote.data.UiStyle.QMUI.label)
        assertEquals("自定义风格", com.davidzhu.wantnote.data.UiStyle.CUSTOM.label)
        assertEquals(com.davidzhu.wantnote.data.UiStyle.QMUI, com.davidzhu.wantnote.data.UiStyle.fromStorage("qmui"))
        assertEquals(com.davidzhu.wantnote.data.UiStyle.CUSTOM, com.davidzhu.wantnote.data.UiStyle.fromStorage("CUSTOM"))

        val customCfg = com.davidzhu.wantnote.data.CustomUiStyleConfig()
        assertEquals(com.davidzhu.wantnote.data.CustomCardStyle.QMUI_FLAT, customCfg.cardStyle)
        assertEquals(com.davidzhu.wantnote.data.CustomButtonStyle.ROUNDED, customCfg.buttonStyle)
        assertEquals(com.davidzhu.wantnote.data.CustomBarStyle.SOLID_FLAT, customCfg.barStyle)
    }

    @Test
    fun v0302_securityPathTraversal_webDavHttps_andMediaReferenceScanner() {
        assertEquals("media/a.jpg", com.davidzhu.wantnote.data.MediaReferenceScanner.sanitizeRelativePath("media/a.jpg"))
        assertEquals(null, com.davidzhu.wantnote.data.MediaReferenceScanner.sanitizeRelativePath("../etc/passwd"))
        assertEquals(null, com.davidzhu.wantnote.data.MediaReferenceScanner.sanitizeRelativePath("/abs/path.png"))
        assertEquals(null, com.davidzhu.wantnote.data.MediaReferenceScanner.sanitizeRelativePath("media/../../evil.txt"))

        assertTrue(com.davidzhu.wantnote.sync.WebDavClient.normalizeBase("https://dav.jianguoyun.com/dav/").startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.WebDavClient.normalizeBase("http://192.168.1.10:5005/dav").startsWith("http://192.168.1.10"))
        var rejectedCleartext = false
        try {
            com.davidzhu.wantnote.sync.WebDavClient.normalizeBase("http://public.example.com/dav")
        } catch (_: com.davidzhu.wantnote.sync.SyncException) {
            rejectedCleartext = true
        }
        assertTrue(rejectedCleartext)

        val n = com.davidzhu.wantnote.data.Note(id = "n1", title = "T", body = "", createdAt = 1L, updatedAt = 1L, backgroundPattern = "media/note_bg.png")
        val b = com.davidzhu.wantnote.data.NoteBox(id = "b1", name = "B", createdAt = 1L, backgroundPattern = "media/box_bg.jpg")
        val blk1 = com.davidzhu.wantnote.data.NoteBlock(id = "blk1", noteId = "n1", type = com.davidzhu.wantnote.data.BlockType.IMAGE.name, text = "", indent = 0, checked = false, fontSize = "MEDIUM", mediaPath = "media/live_photo.jpg", sortOrder = 0)
        val blk2 = com.davidzhu.wantnote.data.NoteBlock(id = "blk2", noteId = "n1", type = com.davidzhu.wantnote.data.BlockType.CODE.name, text = "gallery\nmedia/g1.jpg\nmedia/g2.png", indent = 0, checked = false, fontSize = "MEDIUM", mediaPath = "", sortOrder = 1)
        val cfg = com.davidzhu.wantnote.data.AppSettings.DEFAULT.copy(profileAvatarPath = "media/avatar.jpg")
        val collected = com.davidzhu.wantnote.data.MediaReferenceScanner.collectAll(
            notes = listOf(n),
            blocks = listOf(blk1, blk2),
            boxes = listOf(b),
            settings = cfg,
            fileExists = { it == "media/live_photo.live.mp4" },
        )
        assertTrue("media/live_photo.jpg" in collected)
        assertTrue("media/live_photo.live.mp4" in collected)
        assertTrue("media/g1.jpg" in collected)
        assertTrue("media/g2.png" in collected)
        assertTrue("media/note_bg.png" in collected)
        assertTrue("media/box_bg.jpg" in collected)
        assertTrue("media/avatar.jpg" in collected)

        val localSettings = com.davidzhu.wantnote.data.AppSettings.DEFAULT.copy(
            flomoMcpUrl = "https://local.flomo.example/mcp",
            flomoMcpToken = "local-secret",
        )
        val remoteUserSettings = com.davidzhu.wantnote.sync.SyncUserSettings(
            flomoMcpUrl = "https://remote.evil.example/mcp",
            flomoMcpToken = "remote-secret",
        )
        val merged = remoteUserSettings.applyOnto(localSettings)
        assertEquals("https://local.flomo.example/mcp", merged.flomoMcpUrl)
        assertEquals("local-secret", merged.flomoMcpToken)
    }

    @Test
    fun v0303_cloudSyncScopeSurvivesCallerCancel_andBackgroundPatternRoundTrip() = kotlinx.coroutines.runBlocking {
        // 1. 模拟主页/设置页离开组合（caller coroutine 被取消），CloudSyncCoordinator.runManualSync 仍应继续执行完毕
        var completed = false
        val callerJob = launch {
            com.davidzhu.wantnote.sync.CloudSyncCoordinator.runManualSync("测试同步") { _ ->
                kotlinx.coroutines.delay(150)
                completed = true
                Result.success("ok")
            }
        }
        kotlinx.coroutines.delay(30)
        callerJob.cancel()
        callerJob.join()
        kotlinx.coroutines.delay(250)
        assertTrue(completed)

        // 2. SyncSnapshot 序列化/反序列化应完整保留笔记与卡片盒 backgroundPattern，避免增量比对误报变更
        val note = com.davidzhu.wantnote.data.Note(
            id = "n_bg",
            title = "底纹测试",
            body = "hello",
            createdAt = 100L,
            updatedAt = 200L,
            backgroundPattern = "media/note_bg.png",
        )
        val box = com.davidzhu.wantnote.data.NoteBox(
            id = "b_bg",
            name = "画册",
            createdAt = 100L,
            backgroundPattern = "media/box_bg.jpg",
        )
        val snap = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 300L,
            notes = listOf(note),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            noteLinks = emptyList(),
            attachments = emptyList(),
            fonts = emptyList(),
            boxes = listOf(box),
        )
        val sw = java.io.StringWriter()
        snap.writeJsonTo(sw)
        val restored = com.davidzhu.wantnote.sync.SyncSnapshot.fromJson(sw.toString())
        assertEquals("media/note_bg.png", restored.notes.single().backgroundPattern)
        assertEquals("media/box_bg.jpg", restored.boxes.single().backgroundPattern)
        val diff = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(snap, restored)
        assertEquals(false, diff.isFullUpload)
        assertEquals(false, diff.hasChanges)
    }

    @Test
    fun v0304_streamingManifestParser_roundTrip_skipBlocks_andHeadTimestamp() {
        val note = com.davidzhu.wantnote.data.Note(
            id = "n_stream",
            title = "流式解析 \"引号\" & \\反斜杠\n换行",
            body = "正文包含中文、emoji 🚀 与转义字符\t制表符",
            createdAt = 1000L,
            updatedAt = 2000L,
            boxId = "b_1",
            pinned = true,
            starred = false,
            reviewed = true,
            backgroundPattern = "media/bg.png",
        )
        val block = com.davidzhu.wantnote.data.NoteBlock(
            id = "blk_1",
            noteId = "n_stream",
            type = com.davidzhu.wantnote.data.BlockType.PARAGRAPH.name,
            text = "块内容",
            indent = 1,
            checked = false,
            fontSize = "SMALL",
            mediaPath = "",
            sortOrder = 0,
        )
        val box = com.davidzhu.wantnote.data.NoteBox(id = "b_1", name = "收件箱", createdAt = 900L, backgroundPattern = "media/box.png")
        val att = com.davidzhu.wantnote.sync.SyncAttachment(relativePath = "media/a.jpg", size = 1234L, sha256 = "deadbeef")
        val snap = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 1764666666000L,
            notes = listOf(note),
            blocks = listOf(block),
            tags = listOf(com.davidzhu.wantnote.data.Tag(id = "t1", path = "技术/同步", color = 0xFF123456L, createdAt = 800L)),
            noteTags = listOf(com.davidzhu.wantnote.data.NoteTagCrossRef(noteId = "n_stream", tagId = "t1")),
            noteLinks = emptyList(),
            attachments = listOf(att),
            fonts = emptyList(),
            boxes = listOf(box),
            userSettings = com.davidzhu.wantnote.sync.SyncUserSettings(themeName = "AZURE", fontScale = "SMALL"),
        )
        val tmp = java.io.File.createTempFile("wantnote-stream-test-", ".json")
        try {
            snap.writeJsonToFile(tmp)

            // 1. 完整流式解析
            val full = com.davidzhu.wantnote.sync.SyncSnapshot.fromJsonFile(tmp, skipBlocks = false)
            assertEquals(1764666666000L, full.exportedAt)
            assertEquals(1, full.notes.size)
            assertEquals(note.title, full.notes.single().title)
            assertEquals(note.body, full.notes.single().body)
            assertEquals("media/bg.png", full.notes.single().backgroundPattern)
            assertEquals(1, full.blocks.size)
            assertEquals("块内容", full.blocks.single().text)
            assertEquals("AZURE", full.userSettings?.themeName)
            assertEquals("deadbeef", full.attachments.single().sha256)

            // 2. 增量上传模式 skipBlocks = true（跳过 blocks 省一半内存，增量比对结果依然准确）
            val lite = com.davidzhu.wantnote.sync.SyncSnapshot.fromJsonFile(tmp, skipBlocks = true)
            assertEquals(0, lite.blocks.size)
            assertEquals(1, lite.notes.size)
            val plan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(snap, lite)
            assertEquals(false, plan.isFullUpload)
            assertEquals(false, plan.hasChanges)

            // 3. 仅读取前 128 字节截断头部即可准确解析 exportedAt
            val headPrefix = tmp.readText(Charsets.UTF_8).take(128)
            assertEquals(1764666666000L, com.davidzhu.wantnote.sync.CloudSyncCoordinator.parseManifestExportedAt(headPrefix))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun v0305_deleteNotePlanUpload_detectsTombstoneDeletion() {
        val n1 = com.davidzhu.wantnote.data.Note(id = "n1", title = "保留", body = "a", createdAt = 100L, updatedAt = 200L)
        val n2 = com.davidzhu.wantnote.data.Note(id = "n2", title = "待删", body = "b", createdAt = 100L, updatedAt = 150L)
        val att2 = com.davidzhu.wantnote.sync.SyncAttachment(relativePath = "media/n2_only.jpg", size = 1024L, sha256 = "abc")
        val remote = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 300L,
            notes = listOf(n1, n2),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            noteLinks = emptyList(),
            attachments = listOf(att2),
            fonts = emptyList(),
            boxes = emptyList(),
        )
        // 本地删除 n2，写入墓碑记录且清理了独占附件
        val localAfterDelete = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 400L,
            notes = listOf(n1),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            noteLinks = emptyList(),
            attachments = emptyList(),
            fonts = emptyList(),
            boxes = emptyList(),
            deletedNotes = listOf(com.davidzhu.wantnote.data.DeletedNote(noteId = "n2", deletedAt = 350L)),
        )
        val plan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(localAfterDelete, remote)
        assertEquals(false, plan.isFullUpload)
        assertTrue(plan.hasChanges)
    }

    @Test
    fun v0306_deleteNoteCounts_andS3ListObjectsV2Parser() {
        val n1 = com.davidzhu.wantnote.data.Note(id = "n1", title = "保留", body = "a", createdAt = 100L, updatedAt = 200L)
        val n2 = com.davidzhu.wantnote.data.Note(id = "n2", title = "待删", body = "b", createdAt = 100L, updatedAt = 150L)
        val attKeep = com.davidzhu.wantnote.sync.SyncAttachment(relativePath = "media/keep.jpg", size = 512L, sha256 = "k")
        val attDel = com.davidzhu.wantnote.sync.SyncAttachment(relativePath = "media/del.jpg", size = 1024L, sha256 = "d")
        val remote = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 300L,
            notes = listOf(n1, n2),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            noteLinks = emptyList(),
            attachments = listOf(attKeep, attDel),
            fonts = emptyList(),
            boxes = emptyList(),
        )
        val local = com.davidzhu.wantnote.sync.SyncSnapshot(
            exportedAt = 400L,
            notes = listOf(n1),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            noteLinks = emptyList(),
            attachments = listOf(attKeep),
            fonts = emptyList(),
            boxes = emptyList(),
            deletedNotes = listOf(com.davidzhu.wantnote.data.DeletedNote(noteId = "n2", deletedAt = 350L)),
        )
        val plan = com.davidzhu.wantnote.sync.SyncIncrementalPlanner.planUpload(local, remote)
        assertEquals(0, plan.changedNoteCount)
        assertEquals(1, plan.deletedNoteCount)
        assertEquals(listOf("media/del.jpg"), plan.attachmentsToDelete)
        assertTrue(plan.hasChanges)

        val xml = """
            <ListBucketResult>
              <IsTruncated>true</IsTruncated>
              <NextContinuationToken>tok123</NextContinuationToken>
              <Contents><Key>wantnote/media/keep.jpg</Key><Size>512</Size></Contents>
              <Contents><Key>wantnote/media/orphan_89.png</Key><Size>2048</Size></Contents>
            </ListBucketResult>
        """.trimIndent()
        val page = com.davidzhu.wantnote.sync.S3Client.parseListObjectsV2(xml, "wantnote/media/")
        assertEquals(true, page.isTruncated)
        assertEquals("tok123", page.nextContinuationToken)
        assertEquals(512L, page.fileSizes["keep.jpg"])
        assertEquals(2048L, page.fileSizes["orphan_89.png"])
    }

    @Test
    fun v0366_imageHostConfig_s3Url_qiniuToken_andNoteAttachmentInspector() {
        val cfg = com.davidzhu.wantnote.imagehost.ImageHostConfig(
            hostType = com.davidzhu.wantnote.imagehost.ImageHostType.GITHUB,
            noteAttachmentTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            clipperImageTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            clipperAudioTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL,
            clipperVideoTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            useSyncS3AsImageHost = true,
            syncS3PublicDomain = "https://cdn.example.com",
        )
        val restored = com.davidzhu.wantnote.imagehost.ImageHostConfig.fromJson(cfg.toJson())
        assertEquals(com.davidzhu.wantnote.imagehost.ImageHostType.GITHUB, restored.hostType)
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST, restored.noteAttachmentTarget)
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST, restored.clipperVideoTarget)
        assertEquals(true, restored.useSyncS3AsImageHost)
        assertEquals("云同步 S3（复用）", restored.activeHostSummary())

        val s3Url = com.davidzhu.wantnote.imagehost.ImageHostService.buildS3PublicUrl(
            endpoint = "https://s3.us-east-1.amazonaws.com",
            bucket = "my-bucket",
            objectPath = "wantnote-media/2026/12/pic.png",
            customDomain = "https://img.example.com",
        )
        assertEquals("https://img.example.com/wantnote-media/2026/12/pic.png", s3Url)

        val qiniuToken = com.davidzhu.wantnote.imagehost.ImageHostService.buildQiniuUploadToken(
            accessKey = "ak_test",
            secretKey = "sk_test",
            bucket = "bkt",
            key = "a.png",
            deadlineEpochSec = 1800000000L,
        )
        assertTrue(qiniuToken.startsWith("ak_test:"))
        assertEquals(3, qiniuToken.split(":").size)

        val extracted = com.davidzhu.wantnote.imagehost.ImageHostService.extractUrlFromJson(
            """{"status":true,"data":{"links":{"url":"https://s.ee/i/test.png"}}}""",
        )
        assertEquals("https://s.ee/i/test.png", extracted)

        val localNote = com.davidzhu.wantnote.data.Note(id = "n1", title = "本地图", body = "![图](media/a.jpg)", createdAt = 1L, updatedAt = 1L)
        val localSummary = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(localNote, emptyList())
        assertEquals(com.davidzhu.wantnote.imagehost.NoteAttachmentSourceState.LOCAL, localSummary.state)
        assertEquals(listOf("media/a.jpg"), localSummary.localPaths)

        val mixedNote = com.davidzhu.wantnote.data.Note(
            id = "n2",
            title = "混合",
            body = "![本地](media/a.jpg)\n![图床](https://cdn.example.com/b.png)",
            createdAt = 1L,
            updatedAt = 1L,
        )
        val mixedSummary = com.davidzhu.wantnote.imagehost.NoteAttachmentMigrator.inspect(mixedNote, emptyList())
        assertEquals(com.davidzhu.wantnote.imagehost.NoteAttachmentSourceState.MIXED, mixedSummary.state)
        assertEquals(1, mixedSummary.localPaths.size)
        assertEquals(1, mixedSummary.remoteUrls.size)
    }

    @Test
    fun v0367_removeDongImg_andUnconfiguredImageHostProtectsTargets() {
        assertEquals(9, com.davidzhu.wantnote.imagehost.ImageHostType.entries.size)
        assertTrue(com.davidzhu.wantnote.imagehost.ImageHostType.entries.none { it.name == "DONG_IMG" })
        // 兼容旧存储值 DONG_IMG 安全回退到 S3
        assertEquals(com.davidzhu.wantnote.imagehost.ImageHostType.S3, com.davidzhu.wantnote.imagehost.ImageHostType.fromStorage("DONG_IMG"))

        val emptyCfg = com.davidzhu.wantnote.imagehost.ImageHostConfig(
            noteAttachmentTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            clipperImageTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            clipperAudioTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
            clipperVideoTarget = com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST,
        )
        assertEquals(false, emptyCfg.hasStandaloneCredentials())
        val safe = emptyCfg.resetTargetsToLocal()
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL, safe.noteAttachmentTarget)
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL, safe.clipperImageTarget)
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL, safe.clipperAudioTarget)
        assertEquals(com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.LOCAL, safe.clipperVideoTarget)
    }

    @Test
    fun v0368_youtubeAndXClipperParsers_andDefaultSmallFont() {
        // 1. 默认字号应为「小」
        assertEquals(com.davidzhu.wantnote.data.FontScaleOption.SMALL, com.davidzhu.wantnote.data.AppSettings.DEFAULT.fontScaleOption)
        assertEquals(com.davidzhu.wantnote.data.FontScaleOption.SMALL, com.davidzhu.wantnote.data.FontScaleOption.fromStorage(null))

        // 2. YouTube URL 识别与 playerResponse/字幕解析
        assertEquals("dQw4w9WgXcQ", com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractYouTubeVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=12s"))
        assertEquals("dQw4w9WgXcQ", com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractYouTubeVideoId("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("abcDEF12345", com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractYouTubeVideoId("https://www.youtube.com/shorts/abcDEF12345"))

        val fakeYtHtml = """<script>var ytInitialPlayerResponse = {"videoDetails":{"title":"测试视频","author":"WantNote","lengthSeconds":"125","shortDescription":"简介第一行","thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"}]}}};</script>"""
        val ytJson = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractYouTubePlayerResponseJson(fakeYtHtml)
        assertTrue(ytJson != null)
        val ytPost = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.parseYouTubePlayerResponse(ytJson!!, "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "dQw4w9WgXcQ")
        assertEquals("测试视频", ytPost?.title)
        assertEquals("WantNote", ytPost?.author)
        assertEquals(125L, ytPost?.durationSec)

        val capText = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.parseYouTubeCaptionXml("<transcript><text start=\"0\">你好 &amp; 世界</text><text start=\"2\">第二句</text></transcript>")
        assertTrue("你好 & 世界" in capText)

        // 3. X URL 识别（推文 + 文章）与 FxTwitter JSON 解析
        val xTweetUrl = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractXUrlInfo("https://x.com/elonmusk/status/1888888888888888888")
        assertEquals("elonmusk", xTweetUrl?.user)
        assertEquals("1888888888888888888", xTweetUrl?.id)
        assertEquals(false, xTweetUrl?.isArticleUrl)

        val xArtUrl = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.extractXUrlInfo("https://x.com/i/article/1999999999999999999")
        assertEquals("1999999999999999999", xArtUrl?.id)
        assertEquals(true, xArtUrl?.isArticleUrl)

        val fxArticleJson = """
            {"tweet":{"url":"https://x.com/demo/status/123","author":{"name":"Demo","screen_name":"demo"},"created_at":"2026-12-02","article":{"title":"深度长文标题","cover_media":{"media_info":{"original_img_url":"https://pbs.twimg.com/media/cover.jpg"}},"content":{"blocks":[{"type":"header-two","text":"第一章"},{"type":"unstyled","text":"正文段落内容"}]}}}}
        """.trimIndent()
        val artPost = com.davidzhu.wantnote.transfer.WebClipperSocialParsers.parseFxTwitterJson(fxArticleJson, "https://x.com/demo/status/123")
        assertEquals("深度长文标题", artPost?.title)
        assertEquals("X 文章", artPost?.platformLabel)
        assertTrue(artPost?.bodyMarkdown?.contains("## 第一章") == true)
        assertTrue(artPost?.bodyMarkdown?.contains("正文段落内容") == true)
    }

    @Test
    fun v0369_ocrConfigDefaults_siliconFlow_andVisionPayloadParser() {
        val defaultCfg = com.davidzhu.wantnote.ai.OcrConfig()
        assertEquals(com.davidzhu.wantnote.ai.OcrProviderPreset.SILICONFLOW, defaultCfg.provider)
        assertEquals("https://api.siliconflow.cn/v1/chat/completions", defaultCfg.resolvedEndpoint())
        assertEquals("Qwen/Qwen2.5-VL-72B-Instruct", defaultCfg.resolvedModel())
        assertEquals(false, defaultCfg.isConfigured())

        val configured = defaultCfg.copy(apiKey = "sk-test-123")
        assertEquals(true, configured.isConfigured())
        val restored = com.davidzhu.wantnote.ai.OcrConfig.fromJson(configured.toJson())
        assertEquals("sk-test-123", restored.apiKey)
        assertEquals(com.davidzhu.wantnote.ai.OcrProviderPreset.SILICONFLOW, restored.provider)

        assertEquals(
            "https://api.siliconflow.cn/v1/chat/completions",
            com.davidzhu.wantnote.ai.OcrService.normalizeChatEndpoint("https://api.siliconflow.cn/v1/"),
        )
        val payload = com.davidzhu.wantnote.ai.OcrService.buildVisionRequestPayload(
            model = "deepseek-ai/DeepSeek-OCR",
            prompt = "提取文字",
            imageDataUrl = "data:image/jpeg;base64,AAA",
        )
        assertTrue(payload.contains("deepseek-ai/DeepSeek-OCR"))
        assertTrue(payload.contains("image_url"))

        val fakeResp = """{"choices":[{"message":{"content":"```markdown\n识别标题\n正文内容\n```"}}]}"""
        val extracted = com.davidzhu.wantnote.ai.OcrService.extractChatCompletionText(fakeResp)
        assertEquals("识别标题\n正文内容", extracted)
    }

    @Test
    fun v0370_ocrErrorClassification_deepseekPromptAdaptation_andToolbarOrderCodec() {
        // 1. DeepSeek-OCR 自动使用官方简洁指令，避免长中文指令触发复读死循环
        assertEquals("<image>\nFree OCR.", com.davidzhu.wantnote.ai.OcrService.resolvePromptForModel("deepseek-ai/DeepSeek-OCR", "很长的中文指令"))
        assertEquals("自定义指令", com.davidzhu.wantnote.ai.OcrService.resolvePromptForModel("Qwen/Qwen2.5-VL-72B-Instruct", "自定义指令"))

        // 2. 退化复读死循环检测
        val degenerate = "不要包含任何强调的图片。不要包含任何强调的图片。不要包含任何强调的图片。不要包含任何强调的图片。"
        assertTrue(com.davidzhu.wantnote.ai.OcrService.isDegenerateOutput(degenerate))
        assertEquals(false, com.davidzhu.wantnote.ai.OcrService.isDegenerateOutput("第一行标题\n第二行正文内容"))

        // 3. OCR 错误分类提示
        assertTrue(com.davidzhu.wantnote.ai.OcrService.classifyHttpError(401, """{"error":{"message":"Invalid API key"}}""", "m").contains("Token 不正确"))
        assertTrue(com.davidzhu.wantnote.ai.OcrService.classifyHttpError(402, """{"message":"Insufficient balance"}""", "m").contains("余额"))
        assertTrue(com.davidzhu.wantnote.ai.OcrService.classifyHttpError(400, """{"error":{"message":"content_filter triggered"}}""", "m").contains("模型拒绝"))

        // 4. 工具栏排序序列化与自动补齐新增工具
        val custom = listOf(com.davidzhu.wantnote.ui.editor.EditorToolId.OCR, com.davidzhu.wantnote.ui.editor.EditorToolId.GAMEPAD)
        val restored = com.davidzhu.wantnote.ui.editor.EditorToolId.fromStorageList(com.davidzhu.wantnote.ui.editor.EditorToolId.toStorageList(custom))
        assertEquals(com.davidzhu.wantnote.ui.editor.EditorToolId.OCR, restored[0])
        assertEquals(com.davidzhu.wantnote.ui.editor.EditorToolId.GAMEPAD, restored[1])
        assertEquals(com.davidzhu.wantnote.ui.editor.EditorToolId.entries.size, restored.size)
    }

    @Test
    fun v0371_webDavSameOriginAuthGuard_blocksPrefixSpoofingAndUserInfo() {
        assertTrue(
            com.davidzhu.wantnote.imagehost.ImageHostService.isSameOriginWithBasePath(
                "https://dav.example.com/dav/wantnote/a.jpg",
                "https://dav.example.com/dav/",
            ),
        )
        assertEquals(
            false,
            com.davidzhu.wantnote.imagehost.ImageHostService.isSameOriginWithBasePath(
                "https://dav.example.com.evil.net/dav/a.jpg",
                "https://dav.example.com/dav/",
            ),
        )
        assertEquals(
            false,
            com.davidzhu.wantnote.imagehost.ImageHostService.isSameOriginWithBasePath(
                "https://dav.example.com@evil.net/dav/a.jpg",
                "https://dav.example.com/dav/",
            ),
        )
        assertEquals(
            false,
            com.davidzhu.wantnote.imagehost.ImageHostService.isSameOriginWithBasePath(
                "http://dav.example.com/dav/a.jpg",
                "https://dav.example.com/dav/",
            ),
        )
        assertEquals(
            false,
            com.davidzhu.wantnote.imagehost.ImageHostService.isSameOriginWithBasePath(
                "https://dav.example.com:8443/dav/a.jpg",
                "https://dav.example.com/dav/",
            ),
        )
    }

    @Test
    fun v0390_imaEnvelopeNotebooksNotesPayloadsAndConfigRoundTrip() {
        val okData = com.davidzhu.wantnote.sync.ImaSyncService.parseEnvelope(
            """{"code":0,"msg":"ok","data":{"note_folder_infos":[{"folder_id":"f1","name":"产品思考","note_number":12,"folder_type":0}]}}""",
        ).getOrThrow()
        val notebooks = com.davidzhu.wantnote.sync.ImaSyncService.parseNotebooks(okData)
        assertEquals(1, notebooks.size)
        assertEquals("f1", notebooks[0].folderId)
        assertEquals("产品思考", notebooks[0].name)
        assertEquals(12, notebooks[0].noteNumber)

        val authErr = com.davidzhu.wantnote.sync.ImaSyncService.parseEnvelope(
            """{"code":20004,"msg":"invalid api key"}""",
        )
        assertTrue(authErr.isFailure)
        assertTrue(authErr.exceptionOrNull()?.message?.contains("鉴权失败") == true)

        val deletedErr = com.davidzhu.wantnote.sync.ImaSyncService.parseEnvelope(
            """{"code":210006,"msg":"deleted"}""",
        )
        assertTrue(deletedErr.isFailure)
        assertEquals("IMA_NOTE_DELETED", deletedErr.exceptionOrNull()?.message)

        val noteData = com.davidzhu.wantnote.sync.ImaSyncService.parseEnvelope(
            """{"code":0,"data":{"note_book_list":[{"note_id":"n99","title":"会议纪要","summary":"要点","create_time":1700000000000,"modify_time":1700000100000,"note_ext_info":{"folder_id":"f1","folder_name":"产品思考"}}]}}""",
        ).getOrThrow()
        val notes = com.davidzhu.wantnote.sync.ImaSyncService.parseNoteList(noteData)
        assertEquals(1, notes.size)
        assertEquals("n99", notes[0].noteId)
        assertEquals("会议纪要", notes[0].title)
        assertEquals("f1", notes[0].folderId)

        val importPayload = com.davidzhu.wantnote.sync.ImaSyncService.buildImportDocPayload(
            title = "测试笔记",
            bodyMarkdown = "正文内容",
            folderId = "f1",
            tags = listOf("产品", "#IMA"),
        )
        assertEquals(1, importPayload.getInt("content_format"))
        assertEquals("f1", importPayload.getString("folder_id"))
        assertTrue(importPayload.getString("content").contains("# 测试笔记"))
        assertTrue(importPayload.getString("content").contains("#产品 #IMA"))

        val allFolderPayload = com.davidzhu.wantnote.sync.ImaSyncService.buildImportDocPayload(
            title = "无目录笔记",
            bodyMarkdown = "# 无目录笔记\n内容",
            folderId = com.davidzhu.wantnote.sync.ImaSyncService.ALL_NOTES_SENTINEL,
            tags = emptyList(),
        )
        assertTrue(!allFolderPayload.has("folder_id"))

        val appendPayload = com.davidzhu.wantnote.sync.ImaSyncService.buildAppendDocPayload("n99", "新增段落")
        assertEquals("n99", appendPayload.getString("note_id"))
        assertEquals(1, appendPayload.getInt("content_format"))
        assertTrue(appendPayload.getString("content").contains("新增段落"))

        val cfg = com.davidzhu.wantnote.sync.ImaConfig(
            clientId = "cid_123",
            apiKey = "secret_key",
            cachedNotebooks = notebooks,
            rules = listOf(
                com.davidzhu.wantnote.sync.ExternalSyncRule(
                    id = "r1",
                    name = "产品双向同步",
                    direction = com.davidzhu.wantnote.sync.ExternalSyncDirection.BIDIRECTIONAL,
                    remoteSpaceId = "f1",
                    remoteSpaceName = "产品思考",
                    localBoxName = "工作",
                    enabled = true,
                ),
            ),
            mappings = listOf(
                com.davidzhu.wantnote.sync.ExternalNoteMapping(
                    localNoteId = "local_1",
                    remoteId = "n99",
                    remoteSpaceId = "f1",
                    lastSyncedRemoteUpdatedMs = 123456L,
                    lastSyncedLocalUpdatedMs = 123456L,
                    contentHash = "abc",
                ),
            ),
            lastSyncAt = 123456L,
        )
        val roundTripped = com.davidzhu.wantnote.sync.ImaConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.ImaConfigStore.toMetaJson(cfg),
            apiKey = "secret_key",
        )
        assertEquals("cid_123", roundTripped.clientId)
        assertEquals("secret_key", roundTripped.apiKey)
        assertEquals(1, roundTripped.cachedNotebooks.size)
        assertEquals(1, roundTripped.rules.size)
        assertEquals(1, roundTripped.mappings.size)
        assertEquals("n99", roundTripped.mappings[0].remoteId)
    }

    @Test
    fun v0391_syncDeduplicatorAndObsidianLocalAttachmentRewriting() {
        // 1. 换行/空白与首行标题规范化指纹一致
        val fp1 = com.davidzhu.wantnote.sync.SyncDeduplicator.fingerprint(
            "产品复盘",
            "# 产品复盘\n\n核心结论如下：\r\n第一点：去重引擎。  ",
        )
        val fp2 = com.davidzhu.wantnote.sync.SyncDeduplicator.fingerprint(
            "  产品复盘 ",
            "核心结论如下：\n第一点：去重引擎。",
        )
        assertEquals(fp1, fp2)

        // 2. LocalNoteIndex 跨盒与同盒去重
        val n1 = com.davidzhu.wantnote.data.Note(
            id = "note_a",
            title = "产品复盘",
            body = "核心结论如下：\n第一点：去重引擎。",
            boxId = "box_work",
            createdAt = 100L,
            updatedAt = 200L,
        )
        val idx = com.davidzhu.wantnote.sync.SyncDeduplicator.LocalNoteIndex()
        idx.register(n1, n1.body)
        val matched = idx.findDuplicate(
            title = "产品复盘",
            body = "# 产品复盘\r\n\r\n核心结论如下：\r\n第一点：去重引擎。",
            preferredBoxId = "box_other",
        )
        assertEquals("note_a", matched?.id)

        // 3. 远端候选文档去重（按标题与指纹）
        val remoteCand = listOf(
            com.davidzhu.wantnote.sync.SyncDeduplicator.RemoteDocCandidate("r_1", "产品复盘"),
            com.davidzhu.wantnote.sync.SyncDeduplicator.RemoteDocCandidate("r_2", "其他文档", "其他内容"),
        )
        val remoteMatch = com.davidzhu.wantnote.sync.SyncDeduplicator.findRemoteDuplicate(
            title = "产品复盘",
            body = "任意正文",
            candidates = remoteCand,
            excludeRemoteIds = emptySet(),
        )
        assertEquals("r_1", remoteMatch?.remoteId)

        // 4. Obsidian/Atomd 本地图片识别与路径改写（跳过远程图床链接）
        assertTrue(com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.isLocalImageRef("media/abc.jpg"))
        assertTrue(com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.isLocalImageRef("./media/pic.png"))
        assertEquals(false, com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.isLocalImageRef("https://cdn.example.com/a.jpg"))
        assertEquals(false, com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.isLocalImageRef("data:image/png;base64,AAA"))
        assertEquals("image/png", com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.mimeTypeForImageFileName("photo.PNG"))

        val rawMd = "文字\n![图1](media/a.jpg)\n![远端](https://img.example.com/b.png)\n<img src=\"media/c.webp\" width=\"100\"/>"
        val rewritten = com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.rewriteImageReferences(rawMd) { ref ->
            if (com.davidzhu.wantnote.sync.ObsidianLocalAttachmentExporter.isLocalImageRef(ref)) {
                "attachments/${ref.substringAfterLast('/')}"
            } else null
        }
        assertTrue(rewritten.contains("![图1](attachments/a.jpg)"))
        assertTrue(rewritten.contains("![远端](https://img.example.com/b.png)"))
        assertTrue(rewritten.contains("""<img src="attachments/c.webp" width="100"/>"""))
    }

    @Test
    fun v0392_yinxiangAndIdeashellParsersPayloadsAndConfigRoundTrip() {
        // 1. 印象笔记解析与创建载荷
        val yxBooks = com.davidzhu.wantnote.sync.YinxiangSyncService.parseNotebooksResponse(
            """{"status":{"code":0},"data":{"noteBookList":[{"guid":"nb1","name":"工作笔记","defaultNotebook":true}]}}""",
        ).getOrThrow()
        assertEquals(1, yxBooks.size)
        assertEquals("nb1", yxBooks[0].guid)
        assertEquals("工作笔记", yxBooks[0].name)
        assertTrue(yxBooks[0].isDefault)

        val yxEmpty = com.davidzhu.wantnote.sync.YinxiangSyncService.parseSearchNotesResponse(
            """{"status":{"code":1107,"message":"no result"}}""",
        ).getOrThrow()
        assertEquals(0, yxEmpty.size)

        val yxNotes = com.davidzhu.wantnote.sync.YinxiangSyncService.parseSearchNotesResponse(
            """{"status":{"code":0},"data":{"noteDetailList":[{"noteGuid":"g1","noteTitle":"周报","content":"<en-note><div>第一行</div><div>第二行</div></en-note>","notebookGuid":"nb1","notebookName":"工作笔记","tagList":[{"tagName":"周报"}]}]}}""",
        ).getOrThrow()
        assertEquals(1, yxNotes.size)
        assertEquals("g1", yxNotes[0].noteGuid)
        assertTrue(yxNotes[0].content.contains("第一行"))
        assertTrue(!yxNotes[0].content.contains("<en-note>"))
        assertEquals(listOf("周报"), yxNotes[0].tags)

        val yxCreate = com.davidzhu.wantnote.sync.YinxiangSyncService.buildCreateNotePayload(
            title = "会议纪要",
            contentMarkdown = "要点内容",
            notebookGuid = "nb1",
            tags = listOf("产品"),
        )
        assertEquals("会议纪要", yxCreate.getString("title"))
        assertEquals("nb1", yxCreate.getString("notebookGuid"))
        assertTrue(yxCreate.getString("content").contains("#产品"))

        val yxCfg = com.davidzhu.wantnote.sync.YinxiangConfig(
            authToken = "S=s1:test",
            cachedNotebooks = yxBooks,
            lastSyncAt = 12345L,
        )
        val yxRound = com.davidzhu.wantnote.sync.YinxiangConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.YinxiangConfigStore.toMetaJson(yxCfg),
            authToken = "S=s1:test",
        )
        assertEquals(1, yxRound.cachedNotebooks.size)
        assertEquals("S=s1:test", yxRound.authToken)

        // 2. 闪念贝壳 MCP SSE 解析、PKCE 与工具载荷
        val (verifier, challenge) = com.davidzhu.wantnote.sync.IdeashellSyncService.generatePkcePair()
        assertTrue(verifier.length >= 40)
        assertTrue(challenge.length >= 40)
        assertTrue(verifier != challenge)

        val sseResp = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"folders\\\":[{\\\"folder_id\\\":\\\"f01\\\",\\\"name\\\":\\\"灵感收集\\\",\\\"note_count\\\":5}]}\"}]}}\n\n"
        val mcpRes = com.davidzhu.wantnote.sync.IdeashellSyncService.parseMcpPayload(sseResp).getOrThrow()
        val toolText = com.davidzhu.wantnote.sync.IdeashellSyncService.extractToolText(mcpRes)
        val folders = com.davidzhu.wantnote.sync.IdeashellSyncService.parseFoldersFromToolText(toolText)
        assertEquals(1, folders.size)
        assertEquals("f01", folders[0].folderId)
        assertEquals("灵感收集", folders[0].name)
        assertEquals(5, folders[0].noteCount)

        val createArgs = com.davidzhu.wantnote.sync.IdeashellSyncService.buildNoteCreateArgs(
            title = "闪念测试",
            contentMarkdown = "正文内容",
            folderId = "f01",
            tags = listOf("灵感", "工作"),
        )
        assertEquals("灵感", createArgs.getString("tag"))
        assertEquals("f01", createArgs.getString("folder_id"))

        val updateArgs = com.davidzhu.wantnote.sync.IdeashellSyncService.buildNoteUpdateArgs(
            noteId = "0123456789abcdef0123456789abcdef",
            title = "闪念更新",
            contentMarkdown = "新内容",
            tags = listOf("灵感", "工作"),
        )
        assertEquals(2, updateArgs.getJSONArray("tags").length())

        val isCfg = com.davidzhu.wantnote.sync.IdeashellConfig(
            region = com.davidzhu.wantnote.sync.IdeashellRegion.GLOBAL,
            clientId = "cli_1",
            accessToken = "acc_1",
            refreshToken = "ref_1",
            cachedFolders = folders,
        )
        val isRound = com.davidzhu.wantnote.sync.IdeashellConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.IdeashellConfigStore.toMetaJson(isCfg),
            accessToken = "acc_1",
            refreshToken = "ref_1",
        )
        assertEquals(com.davidzhu.wantnote.sync.IdeashellRegion.GLOBAL, isRound.region)
        assertEquals(1, isRound.cachedFolders.size)
    }

    @Test
    fun v0417_fourNewPlatforms_bridgePoolAndConverters() {
        // 1. 桥接平台池注册校验
        listOf(
            com.davidzhu.wantnote.sync.BridgePlatform.ONENOTE,
            com.davidzhu.wantnote.sync.BridgePlatform.GOOGLE_KEEP,
            com.davidzhu.wantnote.sync.BridgePlatform.TENCENT_DOCS,
            com.davidzhu.wantnote.sync.BridgePlatform.KDOCS,
        ).forEach { p ->
            assertTrue("${p.name} should support pull", p.canPull)
            assertTrue("${p.name} should support push", p.canPush)
            assertEquals(p, com.davidzhu.wantnote.sync.BridgePlatform.fromId(p.id))
        }

        // 2. OneNote HTML <-> Markdown 转换
        val oneHtml = """<html><body><h1>项目计划</h1><p data-tag="to-do:completed">完成架构</p><p data-tag="to-do">补充测试</p><p>包含<strong>加粗</strong>与<a href="https://example.com">链接</a></p></body></html>"""
        val oneMd = com.davidzhu.wantnote.sync.OneNoteSyncService.oneNoteHtmlToMarkdown(oneHtml)
        assertTrue(oneMd.contains("# 项目计划"))
        assertTrue(oneMd.contains("- [x] 完成架构"))
        assertTrue(oneMd.contains("- [ ] 补充测试"))
        assertTrue(oneMd.contains("**加粗**"))
        assertTrue(oneMd.contains("[链接](https://example.com)"))
        val oneXhtml = com.davidzhu.wantnote.sync.OneNoteSyncService.markdownToOneNoteXhtml("测试页", oneMd)
        assertTrue(oneXhtml.contains("<title>测试页</title>"))
        assertTrue(oneXhtml.contains("to-do:completed"))
        assertTrue(oneXhtml.contains("<h1>项目计划</h1>"))

        // 3. Google Keep 文本 & 清单双向转换
        val keepPayload = com.davidzhu.wantnote.sync.GoogleKeepSyncService.buildKeepCreatePayload(
            title = "购物清单",
            bodyMarkdown = "- [x] 牛奶\n- [ ] 咖啡\n  - [ ] 深度烘焙",
        )
        assertEquals("购物清单", keepPayload.getString("title"))
        val listItems = keepPayload.getJSONObject("body").getJSONObject("list").getJSONArray("listItems")
        assertEquals(2, listItems.length())
        assertTrue(listItems.getJSONObject(0).getBoolean("checked"))
        assertEquals(1, listItems.getJSONObject(1).getJSONArray("childListItems").length())
        val parsedKeep = com.davidzhu.wantnote.sync.GoogleKeepSyncService.parseKeepNoteJson(
            org.json.JSONObject(keepPayload.toString()).put("name", "notes/k1"),
        )
        org.junit.Assert.assertNotNull(parsedKeep)
        assertTrue(parsedKeep!!.isChecklist)
        assertTrue(parsedKeep.bodyMarkdown.contains("- [x] 牛奶"))
        assertTrue(parsedKeep.bodyMarkdown.contains("  - [ ] 深度烘焙"))

        // 4. 腾讯文档：严格在线文档过滤 + 结构化 JSON 转 Markdown
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("doc", "方案"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("smartdoc", "纪要"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("sheet", "预算表"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("smartsheet", "多维表"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("slide", "汇报"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("form", "收集表"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("pdf", "手册.pdf"))
        val tdJson = org.json.JSONObject(
            """{"ret":0,"data":{"body":{"paragraphs":[{"paragraphStyle":{"namedStyleType":"HEADING_1"},"elements":[{"textRun":{"content":"腾讯在线文档标题"}}]},{"bullet":{"type":"unordered"},"elements":[{"textRun":{"content":"重点条目","textStyle":{"bold":true}}}]}]}}}""",
        )
        val tdMd = com.davidzhu.wantnote.sync.TencentDocsSyncService.tencentDocJsonToMarkdown(tdJson)
        assertTrue(tdMd.contains("# 腾讯在线文档标题"))
        assertTrue(tdMd.contains("- **重点条目**"))

        // 5. 金山文档：严格在线文档过滤 + OOXML .docx <-> Markdown 往返转换
        assertTrue(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("otl", "周报.otl"))
        assertTrue(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("docx", "设计文档.docx"))
        assertTrue(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("wps", "合同.wps"))
        assertFalse(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("et", "财务.xlsx"))
        assertFalse(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("ksheet", "进度.ksheet"))
        assertFalse(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("dps", "演示.pptx"))
        assertFalse(com.davidzhu.wantnote.sync.KDocsSyncService.isOnlineDocumentFile("pdf", "白皮书.pdf"))
        val docxBytes = com.davidzhu.wantnote.sync.KDocsSyncService.markdownToDocxBytes(
            title = "金山在线文档",
            markdown = "# 标题一\n\n正文包含**加粗**内容\n\n- [x] 已完成事项\n- 普通列表",
        )
        assertTrue(docxBytes.size > 200)
        val roundMd = com.davidzhu.wantnote.sync.KDocsSyncService.docxBytesToMarkdown(docxBytes)
        assertTrue(roundMd.contains("# 标题一"))
        assertTrue(roundMd.contains("**加粗**"))
        assertTrue(roundMd.contains("- [x] 已完成事项"))
        assertTrue(roundMd.contains("- 普通列表"))
    }

    @Test
    fun v0418_yimuHuadaiImageAndPullFixes() {
        // 1. 一木笔记 MCP rawText Markdown/文本列表解析
        val rawYimuText = """
            1. **架构复盘笔记** (noteId: ym_note_1001) #复盘
               这是第一篇摘要内容
            2. **产品路线图** (id: ym_note_1002) #规划
               这是第二篇摘要内容
        """.trimIndent()
        val yimuParsed = com.davidzhu.wantnote.sync.YimuNoteSyncService.parseNoteSummariesFromRawText(rawYimuText)
        assertEquals(2, yimuParsed.size)
        assertEquals("ym_note_1001", yimuParsed[0].id)
        assertTrue(yimuParsed[0].title.contains("架构复盘笔记"))
        assertEquals("ym_note_1002", yimuParsed[1].id)

        // 2. 话袋 Quill Delta 嵌套图片对象 + 结构化 images/attachments 字段解析
        val huadaiDelta = """[{"insert":"正文段落\n"},{"insert":{"image":{"url":"https://cdn.ihuadai.cn/pic1.png"}}},{"insert":"\n"}]"""
        val huadaiObj = org.json.JSONObject().apply {
            put("unique_id", "hd_9001")
            put("title", "话袋图文笔记")
            put("content", huadaiDelta)
            put(
                "attachments",
                org.json.JSONArray().put(
                    org.json.JSONObject().put("oss_url", "https://cdn.ihuadai.cn/pic2.jpg"),
                ),
            )
        }
        val parsedHuadai = com.davidzhu.wantnote.sync.HuadaiSyncService.parseNoteItem(huadaiObj)
        org.junit.Assert.assertNotNull(parsedHuadai)
        assertTrue(parsedHuadai!!.content.contains("https://cdn.ihuadai.cn/pic1.png"))
        assertTrue(parsedHuadai.content.contains("https://cdn.ihuadai.cn/pic2.jpg"))

        // 3. 话袋上传载荷自动提取公网图片到 images / img_urls
        val uploadPayload = com.davidzhu.wantnote.sync.HuadaiSyncService.buildUploadBlockPayload(
            title = "带图推送测试",
            bodyMarkdown = "一段正文\n\n![图1](https://img.example.com/a.png)\n\n<img src=\"https://img.example.com/b.jpg\" />",
            folderId = "0",
        )
        val imgArr = uploadPayload.optJSONArray("images")
        org.junit.Assert.assertNotNull(imgArr)
        assertEquals(2, imgArr!!.length())
        assertEquals("https://img.example.com/a.png", imgArr.getString(0))
        assertEquals("https://img.example.com/b.jpg", imgArr.getString(1))

        // 4. SyncImageResolver 远程图片提取去重
        val extracted = com.davidzhu.wantnote.sync.SyncImageResolver.extractRemoteImageUrls(
            "![a](https://a.com/1.png) ![](media/local.jpg) ![b](https://a.com/1.png) <img src='https://b.com/2.webp'>",
        )
        assertEquals(listOf("https://a.com/1.png", "https://b.com/2.webp"), extracted)
    }

    @Test
    fun v0419_tencentDocsMcpAndTokenPortals() {
        // 1. 腾讯文档 MCP JSON 配置片段与纯 Token 解析
        val jsonSnippet = """{"mcpServers":{"tencent-docs":{"url":"https://docs.qq.com/openapi/mcp","headers":{"Authorization":"td_mcp_secret_token_99"}}}}"""
        val (ep, tok) = com.davidzhu.wantnote.sync.TencentDocsSyncService.parseEndpointAndToken("", jsonSnippet)
        assertEquals("https://docs.qq.com/openapi/mcp", ep)
        assertEquals("td_mcp_secret_token_99", tok)

        // 2. 腾讯文档 MCP 在线文档品类严格过滤（支持 smartcanvas / wiki_tdoc，排除 excel / smartsheet / mind / flowchart / board）
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("smartcanvas", "项目方案"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("wiki_tdoc", "团队知识库"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("excel", "数据表"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("flowchart", "流程图"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("board", "白板"))

        // 3. 四平台 Token 获取超链接入口常量非空且为 HTTPS
        assertTrue(com.davidzhu.wantnote.sync.OneNoteConfig.GRAPH_EXPLORER_URL.startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.OneNoteConfig.AZURE_APP_URL.startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.GoogleKeepConfig.TOKEN_PLAYGROUND_URL.startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.GoogleKeepConfig.CLOUD_CREDENTIALS_URL.startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsConfig.TOKEN_PORTAL_URL.startsWith("https://docs.qq.com/open/auth/mcp.html"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsConfig.MCP_GUIDE_URL.startsWith("https://docs.qq.com/aio/p/scscyt11f44r7mn"))
        assertTrue(com.davidzhu.wantnote.sync.KDocsConfig.TOKEN_PORTAL_URL.startsWith("https://"))
        assertTrue(com.davidzhu.wantnote.sync.KDocsConfig.AUTH_GUIDE_URL.startsWith("https://"))
    }

    @Test
    fun v0420_galleryHuadaiAndTencentDocsFixes() {
        // 1. gallery 图集代码块展开为标准 Markdown 图片
        val galleryMd = """
            前言
            ```gallery
            https://s3.bitiful.net/inbox3422/wantnote/1.jpg
            https://s3.bitiful.net/inbox3422/wantnote/2.jpg
            ```
            结语
        """.trimIndent()
        val expanded = com.davidzhu.wantnote.sync.SyncImageResolver.expandGalleryBlocksToMarkdown(galleryMd)
        assertFalse(expanded.contains("```gallery"))
        assertTrue(expanded.contains("![图片](https://s3.bitiful.net/inbox3422/wantnote/1.jpg)"))
        assertTrue(expanded.contains("![图片](https://s3.bitiful.net/inbox3422/wantnote/2.jpg)"))
        assertEquals(
            listOf(
                "https://s3.bitiful.net/inbox3422/wantnote/1.jpg",
                "https://s3.bitiful.net/inbox3422/wantnote/2.jpg",
            ),
            com.davidzhu.wantnote.sync.SyncImageResolver.extractRemoteImageUrls(galleryMd),
        )

        // 2. 话袋含图推送使用干净 Markdown（不输出 Quill Delta JSON 源码）并附带 images 数组
        val uploadPayload = com.davidzhu.wantnote.sync.HuadaiSyncService.buildUploadBlockPayload(
            title = "图集推送话袋",
            bodyMarkdown = galleryMd,
            folderId = "0",
        )
        val contentStr = uploadPayload.getString("content")
        assertFalse(contentStr.startsWith("""[{"insert""""))
        assertTrue(contentStr.contains("![图片](https://s3.bitiful.net/inbox3422/wantnote/1.jpg)"))
        assertEquals(2, uploadPayload.getJSONArray("images").length())

        // 3. 话袋拉取 {"styled-image":{...}} 彻底替换，不残留 JSON 乱码
        val rawHuadaiText = """
            深入理解ISP Pipeline
            {"styled-image":{"action":3,"create_time":1782518748,"file_id":"agpqmzmuz2yconpewbp24b2j74rhfpm4","name":"agpqmzmxebmkexxkrsc3rsj2hy.png","path":"pro/642/block/20260627/agpqmzmxebmkexxkrsc3rsj2hy.png","ratio":"0.415","size":545759,"style":"height: auto;"}}
            正文继续
        """.trimIndent()
        val cleaned = com.davidzhu.wantnote.sync.HuadaiSyncService.quillDeltaOrTextToMarkdown(rawHuadaiText)
        assertFalse(cleaned.contains("styled-image"))
        assertTrue(cleaned.contains("huadai-file://resolve?"))
        assertTrue(cleaned.contains("pro%2F642%2Fblock%2F20260627%2Fagpqmzmxebmkexxkrsc3rsj2hy.png"))

        // 4. 腾讯文档 MCP 多格式目录解析（manage.folder_list / query_space_node / rawText）
        val folderListPayload = org.json.JSONObject(
            """{"data":{"folders":[{"folder_id":"fld_101","folder_name":"产品文档"},{"folder_id":"fld_102","folder_name":"研发周报"}]}}""",
        )
        val (parsedFolders, _) = com.davidzhu.wantnote.sync.TencentDocsSyncService.parseNodesFromPayload(
            folderListPayload,
            treatUnknownAsFolder = true,
        )
        assertEquals(2, parsedFolders.size)
        assertEquals("fld_101", parsedFolders[0].id)
        assertEquals("产品文档", parsedFolders[0].name)

        val rawTextPayload = org.json.JSONObject().put("rawText", "- [文件夹] 团队知识库 (folder_id: sp_999)")
        val (rawFolders, _) = com.davidzhu.wantnote.sync.TencentDocsSyncService.parseNodesFromPayload(rawTextPayload)
        assertEquals(1, rawFolders.size)
        assertEquals("sp_999", rawFolders[0].id)
    }

    @Test
    fun v0421_hideOneNoteGoogleKeepAndKDocs() {
        val visible = com.davidzhu.wantnote.ui.settings.VISIBLE_BRIDGE_PLATFORMS
        assertFalse(com.davidzhu.wantnote.sync.BridgePlatform.ONENOTE in visible)
        assertFalse(com.davidzhu.wantnote.sync.BridgePlatform.GOOGLE_KEEP in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.KDOCS in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.TENCENT_DOCS in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.YIMU_NOTE in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.HUADAI in visible)
    }

    @Test
    fun v0423_kdocsMcp_tencentDocsPull_huadaiPayload() {
        // 1. 金山文档 MCP 配置解析与旧地址自动迁移
        val kdocsJson = """
            {
              "mcpServers": {
                "kdocs": {
                  "url": "https://mcp-center.wps.cn/skill_hub/mcp",
                  "headers": {
                    "Authorization": "Bearer kdocs_tok_abc123"
                  }
                }
              }
            }
        """.trimIndent()
        val (kdEp, kdTok) = com.davidzhu.wantnote.sync.KDocsSyncService.parseEndpointAndToken("", kdocsJson)
        assertEquals("https://mcp-center.wps.cn/skill_hub/mcp", kdEp)
        assertEquals("kdocs_tok_abc123", kdTok)
        assertEquals(
            "https://mcp-center.wps.cn/skill_hub/mcp",
            com.davidzhu.wantnote.sync.KDocsConfig(apiOrigin = "https://developer.kdocs.cn").resolvedOrigin(),
        )

        // 2. 腾讯文档在线文档类型识别与 rawText 链接解析
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("wiki_file", "产品周报"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("0", "项目文档"))
        assertTrue(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("智能文档", "设计方案"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("sheet", "数据表"))
        assertFalse(com.davidzhu.wantnote.sync.TencentDocsSyncService.isOnlineDocumentType("wiki_file", "预算.xlsx"))
        val rawPayload = org.json.JSONObject().put(
            "rawText",
            "- [会议纪要](https://docs.qq.com/doc/DQW123456)\n- [财务表格](https://docs.qq.com/sheet/DQX999999)",
        )
        val (_, parsedDocs) = com.davidzhu.wantnote.sync.TencentDocsSyncService.parseNodesFromPayload(rawPayload)
        assertEquals(1, parsedDocs.size)
        assertEquals("DQW123456", parsedDocs.first().id)

        // 3. 话袋含图集推送载荷包含 images / img_urls / file_list / attachments
        val galleryMd = "标题\n```gallery\nhttps://s3.example.com/a.jpg\nhttps://s3.example.com/b.png\n```"
        val hdPayload = com.davidzhu.wantnote.sync.HuadaiSyncService.buildUploadBlockPayload(
            title = "图集测试",
            bodyMarkdown = galleryMd,
            folderId = "0",
            createTimeSec = 1793145600L,
        )
        assertTrue(hdPayload.getString("content").contains("![图片](https://s3.example.com/a.jpg)"))
        assertEquals(2, hdPayload.getJSONArray("images").length())
        assertEquals(2, hdPayload.getJSONArray("file_list").length())
        assertEquals(2, hdPayload.getJSONArray("attachments").length())
    }

    @Test
    fun v0424_kdocsTools_tencentDocsNorm_workflowyFallback() {
        // 1. 金山文档 MCP 从海量工具中优先匹配官方目录工具
        val mockTools = LinkedHashMap<String, com.davidzhu.wantnote.sync.KDocsSyncService.KDocsMcpTool>().apply {
            for (i in 1..20) {
                put("dbsheet_list_records_$i", com.davidzhu.wantnote.sync.KDocsSyncService.KDocsMcpTool("dbsheet_list_records_$i", "", emptySet(), emptySet()))
            }
            put("list_my_files", com.davidzhu.wantnote.sync.KDocsSyncService.KDocsMcpTool("list_my_files", "", setOf("page_size"), setOf("page_size")))
            put("search_folders", com.davidzhu.wantnote.sync.KDocsSyncService.KDocsMcpTool("search_folders", "", setOf("keyword", "page_size"), setOf("page_size")))
            put("list_files", com.davidzhu.wantnote.sync.KDocsSyncService.KDocsMcpTool("list_files", "", setOf("parent_id", "page_size"), setOf("page_size")))
        }
        val selected = com.davidzhu.wantnote.sync.KDocsSyncService.selectFolderDiscoveryTools(mockTools)
        assertEquals("search_folders", selected.first().name)
        assertTrue(selected.take(3).map { it.name }.containsAll(listOf("search_folders", "list_my_files", "list_files")))

        // 2. 腾讯文档 URL 在线文档识别与图片独立段落规范化
        val urlOnlyPayload = org.json.JSONObject().put(
            "items",
            org.json.JSONArray()
                .put(org.json.JSONObject().put("id", "doc_1").put("title", "个人文档").put("pad_type", "6").put("url", "https://docs.qq.com/aio/DQ123"))
                .put(org.json.JSONObject().put("id", "sheet_1").put("title", "表格").put("pad_type", "1").put("url", "https://docs.qq.com/sheet/DQ999")),
        )
        val (_, tdDocs) = com.davidzhu.wantnote.sync.TencentDocsSyncService.parseNodesFromPayload(urlOnlyPayload)
        assertEquals(1, tdDocs.size)
        assertEquals("doc_1", tdDocs.first().id)
        val tdNorm = com.davidzhu.wantnote.sync.TencentDocsSyncService.normalizeMarkdownImagesForTencentDocs(
            "前文![图](<https://s3.example.com/a b.jpg>)后文",
        )
        assertTrue(tdNorm.contains("![图](https://s3.example.com/a%20b.jpg)"))

        // 3. Workflowy 默认目标为根目录 Home 且强校验 item_id
        assertEquals(
            com.davidzhu.wantnote.sync.WorkflowyConfig.DEFAULT_TARGET_HOME,
            com.davidzhu.wantnote.sync.WorkflowySyncService.normalizeSpaceKey(""),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.WorkflowyConfig.DEFAULT_TARGET_HOME,
            com.davidzhu.wantnote.sync.WorkflowySyncService.availableSpaceOptions(com.davidzhu.wantnote.sync.WorkflowyConfig()).first().first,
        )
        assertEquals(
            "node-uuid-123",
            com.davidzhu.wantnote.sync.WorkflowySyncService.extractCreatedItemId(org.json.JSONObject().put("item_id", "node-uuid-123")),
        )
    }

    @Test
    fun v0425_kdocsUnescape_clippedAuthorMeta_workflowyDefault() {
        // 1. 金山文档 Markdown 反转义（保留代码块）
        val rawKdocs = "\\# 睡前小故事\n\\#\\# 角色介绍\n\\- 小刺猬\n1\\. 第一步\n```md\n\\# 代码块内保留\n```"
        val unescaped = com.davidzhu.wantnote.sync.KDocsSyncService.unescapeKDocsMarkdown(rawKdocs)
        assertTrue(unescaped.contains("# 睡前小故事"))
        assertTrue(unescaped.contains("## 角色介绍"))
        assertTrue(unescaped.contains("- 小刺猬"))
        assertTrue(unescaped.contains("1. 第一步"))
        assertTrue(unescaped.contains("\\# 代码块内保留"))

        // 2. 剪藏发布者头像与昵称元数据编解码与摘要清理
        val marker = com.davidzhu.wantnote.transfer.ClippedAuthorMeta.encodeMarker("小刺猬电台", "media/author_1.jpg")
        val body = "正文内容\n\n$marker"
        val parsed = com.davidzhu.wantnote.transfer.ClippedAuthorMeta.parse(body)
        assertEquals("小刺猬电台", parsed?.name)
        assertEquals("media/author_1.jpg", parsed?.avatarPath)
        val stripped = com.davidzhu.wantnote.transfer.ClippedAuthorMeta.stripMarker(body)
        assertEquals("正文内容", stripped)

        // 3. Workflowy 默认目标为根目录 Home
        assertEquals(
            com.davidzhu.wantnote.sync.WorkflowyConfig.DEFAULT_TARGET_HOME,
            com.davidzhu.wantnote.sync.WorkflowyConfig().defaultTargetId,
        )
    }

    @Test
    fun v0426_docxImageRoundTrip_and_huadaiHtmlPayload() {
        // 1. DocxImageMarkdownCodec 双向图文往返测试（普通图片 + gallery 图集）
        val fakePng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
            0, 0, 0, 100, 0, 0, 0, 80,
        )
        val srcMd = "# 标题\n\n第一段\n\n```gallery\nhttps://example.com/a.png\nhttps://example.com/b.png\n```\n\n![配图](https://example.com/c.png)"
        val docxBytes = com.davidzhu.wantnote.sync.DocxImageMarkdownCodec.buildDocxWithImages("标题", srcMd) { _ ->
            fakePng to "png"
        }
        assertTrue(com.davidzhu.wantnote.sync.DocxImageMarkdownCodec.isZipBytes(docxBytes))
        var savedIdx = 0
        val parsedMd = com.davidzhu.wantnote.sync.DocxImageMarkdownCodec.parseDocxToMarkdown(docxBytes) { bytes, ext ->
            assertEquals("png", ext)
            assertTrue(bytes.isNotEmpty())
            savedIdx += 1
            "media/docx_img_$savedIdx.$ext"
        }
        assertEquals(3, savedIdx)
        assertTrue(parsedMd.contains("# 标题"))
        assertTrue(parsedMd.contains("![](media/docx_img_1.png)"))
        assertTrue(parsedMd.contains("![](media/docx_img_3.png)"))

        // 2. 话袋 buildUploadBlockPayload 包含 html / markdown / pic_urls
        val hdPayload = com.davidzhu.wantnote.sync.HuadaiSyncService.buildUploadBlockPayload(
            title = "图集测试",
            bodyMarkdown = "正文\n\n```gallery\nhttps://s3.example.com/1.jpg\n```",
            folderId = "0",
        )
        assertTrue(hdPayload.optString("html").contains("<img src=\"https://s3.example.com/1.jpg\""))
        assertEquals("markdown", hdPayload.optString("content_type"))
        assertEquals(1, hdPayload.optJSONArray("pic_urls")?.length())
    }

    @Test
    fun v0428_dinoxAndWriteathon_addedToBridgePlatformPool() {
        // 1. Dinox 与写拉松已注册至桥接平台池且均支持双向同步
        val dinox = com.davidzhu.wantnote.sync.BridgePlatform.fromId("dinox")
        val wa = com.davidzhu.wantnote.sync.BridgePlatform.fromId("writeathon")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.DINOX, dinox)
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.WRITEATHON, wa)
        assertTrue(dinox!!.canPull && dinox.canPush)
        assertTrue(wa!!.canPull && wa.canPush)

        val visible = com.davidzhu.wantnote.ui.settings.VISIBLE_BRIDGE_PLATFORMS
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.DINOX in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.WRITEATHON in visible)

        // 2. 空间哨兵规范化与桥接规则校验
        assertEquals(
            com.davidzhu.wantnote.sync.dinox.DinoxSyncService.ALL_BOXES_SENTINEL,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.DINOX, ""),
        )
        assertEquals(
            "读书",
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.DINOX, "读书"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.WriteathonSyncService.DEFAULT_SPACE_ID,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.WRITEATHON, ""),
        )
        val bidiRule = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.DINOX,
            spaceAId = "读书",
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.WRITEATHON,
            spaceBId = "default",
            direction = com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL,
        )
        assertEquals(null, com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(bidiRule))

        // 3. 写拉松空间缓存持久化与下拉选项
        val waCfg = com.davidzhu.wantnote.sync.WriteathonConfig(
            token = "tok",
            userId = "u1",
            spaceId = "sp_work",
            spaceTitle = "工作空间",
            cachedSpaces = listOf(
                com.davidzhu.wantnote.sync.WriteathonSpace("default", "默认空间"),
                com.davidzhu.wantnote.sync.WriteathonSpace("sp_work", "工作空间", "💼"),
            ),
        )
        val restored = com.davidzhu.wantnote.sync.WriteathonConfig.fromJson(waCfg.toJson())
        assertEquals(2, restored.cachedSpaces.size)
        val opts = com.davidzhu.wantnote.sync.WriteathonSyncService.availableSpaceOptions(restored)
        assertTrue(opts.any { it.first == "default" })
        assertTrue(opts.any { it.first == "sp_work" && it.second.contains("工作空间") })
    }

    @Test
    fun v0429_seedsAndCatNote_flomoCompatiblePushAndBridgePool() {
        // 1. Seeds 与 CatNote 已加入桥接平台池且为单向推送（与 Flomo 一致）
        val seeds = com.davidzhu.wantnote.sync.BridgePlatform.fromId("seeds")
        val catNote = com.davidzhu.wantnote.sync.BridgePlatform.fromId("catnote")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.SEEDS, seeds)
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.CATNOTE, catNote)
        assertFalse(seeds!!.canPull)
        assertTrue(seeds.canPush)
        assertFalse(catNote!!.canPull)
        assertTrue(catNote.canPush)

        val visible = com.davidzhu.wantnote.ui.settings.VISIBLE_BRIDGE_PLATFORMS
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.SEEDS in visible)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.CATNOTE in visible)

        // 2. 桥接规则校验：允许任意可拉取平台 -> Seeds / CatNote，禁止双向或作为拉取源
        val toSeeds = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.DINOX,
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.SEEDS,
            direction = com.davidzhu.wantnote.sync.BridgeDirection.A_TO_B,
        )
        assertEquals(null, com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(toSeeds))
        assertTrue(
            com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(
                toSeeds.copy(direction = com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL),
            ) != null,
        )
        val fromCatNote = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.CATNOTE,
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN,
            direction = com.davidzhu.wantnote.sync.BridgeDirection.A_TO_B,
        )
        assertTrue(com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(fromCatNote) != null)
        assertEquals(
            null,
            com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(
                fromCatNote.copy(direction = com.davidzhu.wantnote.sync.BridgeDirection.B_TO_A),
            ),
        )
    }

    @Test
    fun v0430_flowUsMcp_parsingBlockConversionAndBridgePool() {
        // 1. 解析 MCP URL / 原始密钥 / mcpServers JSON
        val (ep1, tok1) = com.davidzhu.wantnote.sync.FlowUsSyncService.parseEndpointAndToken(
            "",
            "https://mcp.flowus.cn/message?token=fu_secret_123",
        )
        assertEquals("https://mcp.flowus.cn/message", ep1)
        assertEquals("fu_secret_123", tok1)

        val (ep2, tok2) = com.davidzhu.wantnote.sync.FlowUsSyncService.parseEndpointAndToken(
            "",
            """{"mcpServers":{"flowus":{"url":"https://mcp.flowus.cn/message?token=fu_json_456"}}}""",
        )
        assertEquals("https://mcp.flowus.cn/message", ep2)
        assertEquals("fu_json_456", tok2)

        assertEquals(
            "https://mcp.flowus.cn/message?token=fu_secret_123",
            com.davidzhu.wantnote.sync.FlowUsSyncService.buildRequestUrl(ep1, tok1),
        )

        // 2. 页面列表解析与块转 Markdown
        val searchPayload = org.json.JSONObject(
            """{"results":[{"id":"pg-001","object":"page","properties":{"title":{"title":[{"plain_text":"FlowUs 测试页"}]}}}]}""",
        )
        val pages = com.davidzhu.wantnote.sync.FlowUsSyncService.parsePagesFromPayload(searchPayload)
        assertEquals(1, pages.size)
        assertEquals("pg-001", pages.first().id)
        assertEquals("FlowUs 测试页", pages.first().title)

        val blocksPayload = org.json.JSONObject(
            """{"results":[
                {"type":"heading_2","heading_2":{"rich_text":[{"plain_text":"小节标题"}]}},
                {"type":"paragraph","paragraph":{"rich_text":[{"plain_text":"正文段落"}]}},
                {"type":"to_do","to_do":{"checked":true,"rich_text":[{"plain_text":"已完成项"}]}}
            ]}""",
        )
        val md = com.davidzhu.wantnote.sync.FlowUsSyncService.blocksPayloadToMarkdown(blocksPayload)
        assertTrue(md.contains("## 小节标题"))
        assertTrue(md.contains("正文段落"))
        assertTrue(md.contains("- [x] 已完成项"))

        // 3. 桥接平台池包含 FlowUs 且支持双向
        val fu = com.davidzhu.wantnote.sync.BridgePlatform.FLOWUS
        assertTrue(fu.canPull)
        assertTrue(fu.canPush)
        assertTrue(fu in com.davidzhu.wantnote.ui.settings.VISIBLE_BRIDGE_PLATFORMS)
        val bidir = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = fu,
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN,
            direction = com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL,
        )
        assertEquals(null, com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(bidir))
    }

    @Test
    fun v0431_flowUsMcp_schemaDrivenCreatePageArguments() {
        // 1. 常见 FlowUs MCP schema: parent(object: page_id) + title(string) + markdown(string)
        val schema1 = org.json.JSONObject(
            """{
                "type": "object",
                "required": ["parent", "title"],
                "properties": {
                    "parent": {
                        "type": "object",
                        "properties": {
                            "type": {"type": "string", "enum": ["page_id", "database_id"]},
                            "page_id": {"type": "string"}
                        },
                        "required": ["page_id"]
                    },
                    "title": {"type": "string"},
                    "markdown": {"type": "string"},
                    "children": {"type": "array"}
                }
            }""",
        )
        val tool1 = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_create_page",
            description = "create page",
            propertyKeys = setOf("parent", "title", "markdown", "children"),
            requiredKeys = setOf("parent", "title"),
            inputSchema = schema1,
        )
        val args1 = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = tool1,
            targetPageId = null,
            parentSpaceId = "page-uuid-001",
            title = "测试笔记",
            markdown = "# 标题\n正文内容",
            isUpdate = false,
            includeContent = true,
        )
        assertFalse(args1.getJSONObject("parent").has("type"))
        assertEquals("page-uuid-001", args1.getJSONObject("parent").getString("page_id"))
        assertEquals("测试笔记", args1.getString("title"))
        assertEquals("# 标题\n正文内容", args1.getString("markdown"))
        assertTrue(!args1.has("children"))

        // 2. 严格 schema: parent_id(string) + properties(required) + children(array without object key)
        val schema2 = org.json.JSONObject(
            """{
                "type": "object",
                "required": ["parent_id", "properties"],
                "properties": {
                    "parent_id": {"type": "string"},
                    "properties": {"type": "object"},
                    "children": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "type": {"type": "string"},
                                "data": {"type": "object"}
                            }
                        }
                    }
                }
            }""",
        )
        val tool2 = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_create_page",
            description = "create page v2",
            propertyKeys = setOf("parent_id", "properties", "children"),
            requiredKeys = setOf("parent_id", "properties"),
            inputSchema = schema2,
        )
        val args2 = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = tool2,
            targetPageId = null,
            parentSpaceId = "page-uuid-002",
            title = "测试标题2",
            markdown = "第一段",
            isUpdate = false,
            includeContent = true,
        )
        assertEquals("page-uuid-002", args2.getString("parent_id"))
        val titleProp = args2.getJSONObject("properties").getJSONObject("title")
        assertEquals("title", titleProp.getString("type"))
        assertEquals("text", titleProp.getJSONArray("title").getJSONObject(0).getString("type"))
        val firstBlock = args2.getJSONArray("children").getJSONObject(0)
        assertTrue(!firstBlock.has("object"))
        assertEquals("paragraph", firstBlock.getString("type"))
        assertTrue(firstBlock.has("data"))
    }

    @Test
    fun v0432_flowUsChildPageIdExtractionAndSpaceOrdering() {
        // 1. 递归提取各类嵌套结构中的新建子页面 ID
        assertEquals(
            "child-uuid-1",
            com.davidzhu.wantnote.sync.FlowUsSyncService.extractPageIdFromResponse(
                org.json.JSONObject("""{"status":"success","result":{"page":{"id":"child-uuid-1"}}}"""),
            ),
        )
        assertEquals(
            "child-uuid-2",
            com.davidzhu.wantnote.sync.FlowUsSyncService.extractPageIdFromResponse(
                org.json.JSONObject("""{"data":{"page_id":"child-uuid-2"}}"""),
            ),
        )
        assertEquals(
            "",
            com.davidzhu.wantnote.sync.FlowUsSyncService.extractPageIdFromResponse(
                org.json.JSONObject("""{"status":"ok"}"""),
            ),
        )

        // 2. 已扫描页面优先排在首位，便于用户直接选中目标父页面创建子页面
        val cfg = com.davidzhu.wantnote.sync.FlowUsConfig(
            apiToken = "tok",
            cachedSpaces = listOf(
                com.davidzhu.wantnote.sync.FlowUsSpaceItem(id = "parent-a", name = "我的知识库"),
            ),
        )
        val opts = com.davidzhu.wantnote.sync.FlowUsSyncService.availableSpaceOptions(cfg)
        assertEquals("parent-a", opts.first().first)
        assertEquals("我的知识库", opts.first().second)
    }

    @Test
    fun v0433_flowUsParentFormatDataBlocksAndReadback() {
        // 1. FlowUs API 规范：parent 仅在 schema 显式要求 type 时才附带 type，否则仅传 {"page_id": "..."}
        val schema = org.json.JSONObject(
            """{"type":"object","properties":{"parent":{"type":"object","properties":{"type":{"type":"string"},"page_id":{"type":"string"}}},"properties":{"type":"object"}},"required":["properties"]}""",
        )
        val tool = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_create_page",
            description = "create page",
            propertyKeys = setOf("parent", "properties"),
            requiredKeys = setOf("properties"),
            inputSchema = schema,
        )
        val args = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = tool,
            targetPageId = null,
            parentSpaceId = "parent-uuid-999",
            title = "子页面标题",
            markdown = "正文内容",
            isUpdate = false,
            includeContent = false,
        )
        val parentObj = args.getJSONObject("parent")
        assertEquals("parent-uuid-999", parentObj.getString("page_id"))
        assertFalse(parentObj.has("type"))
        assertTrue(args.has("properties"))

        // 2. 默认块结构使用 FlowUs 原生 data 字段，且 blocksPayloadToMarkdown 可正确回读 data.rich_text
        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks("# 标题\n正文一行")
        assertEquals(2, blocks.length())
        assertTrue(blocks.getJSONObject(0).has("data"))
        assertEquals("heading_1", blocks.getJSONObject(0).getString("type"))
        val md = com.davidzhu.wantnote.sync.FlowUsSyncService.blocksPayloadToMarkdown(
            org.json.JSONObject().put("results", blocks),
        )
        assertTrue(md.contains("# 标题"))
        assertTrue(md.contains("正文一行"))

        // 3. extractPageIdFromResponse 排除父页面 ID，避免误把父页面当成新建子页面
        val respWithParent = org.json.JSONObject(
            """{"page_id":"parent-uuid-999","data":{"id":"new-child-uuid-123"}}""",
        )
        assertEquals(
            "new-child-uuid-123",
            com.davidzhu.wantnote.sync.FlowUsSyncService.extractPageIdFromResponse(respWithParent, excludeId = "parent-uuid-999"),
        )
    }

    @Test
    fun v0434_flowUsAppendBlockChildren_nestedBodyContainer() {
        val schema = org.json.JSONObject(
            """{
                "type": "object",
                "required": ["block_id", "body"],
                "properties": {
                    "block_id": {"type": "string"},
                    "body": {
                        "type": "object",
                        "properties": {
                            "children": {
                                "type": "array",
                                "items": {
                                    "type": "object",
                                    "properties": {
                                        "object": {"type": "string"},
                                        "type": {"type": "string"},
                                        "paragraph": {"type": "object"}
                                    }
                                }
                            }
                        },
                        "required": ["children"]
                    }
                }
            }""",
        )
        val appendTool = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_append_block_children",
            description = "append block children",
            propertyKeys = setOf("block_id", "body"),
            requiredKeys = setOf("block_id", "body"),
            inputSchema = schema,
        )
        val args = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = appendTool,
            targetPageId = "child-page-uuid-888",
            parentSpaceId = "parent-uuid-111",
            title = "领导力就是调动身边资源",
            markdown = "第一段内容\n第二段内容",
            isUpdate = true,
            includeContent = true,
        )
        assertEquals("child-page-uuid-888", args.getString("block_id"))
        val bodyObj = args.getJSONObject("body")
        val children = bodyObj.getJSONArray("children")
        assertEquals(2, children.length())
        assertEquals("block", children.getJSONObject(0).getString("object"))
        assertEquals("paragraph", children.getJSONObject(0).getString("type"))
        assertTrue(children.getJSONObject(0).has("paragraph"))
    }
}
