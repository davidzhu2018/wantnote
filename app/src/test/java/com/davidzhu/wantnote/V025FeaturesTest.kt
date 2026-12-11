package com.davidzhu.wantnote

import com.davidzhu.wantnote.ai.CardIllustrationStyle
import com.davidzhu.wantnote.ai.CustomIllustrationStyle
import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenConfig
import com.davidzhu.wantnote.ai.ImageGenProviderPreset
import com.davidzhu.wantnote.ai.ImageGenProviderProfile
import com.davidzhu.wantnote.ai.ImageGenService
import com.davidzhu.wantnote.ai.ImageGenStylePreset
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.sync.ExternalSyncDirection
import com.davidzhu.wantnote.sync.ExternalSyncRule
import com.davidzhu.wantnote.sync.GetNoteConfig
import com.davidzhu.wantnote.sync.GetNoteSyncService
import com.davidzhu.wantnote.sync.GetNoteTopic
import com.davidzhu.wantnote.sync.InboxConfig
import com.davidzhu.wantnote.sync.YuqueConfig
import com.davidzhu.wantnote.sync.YuqueRepo
import com.davidzhu.wantnote.sync.YuqueSyncService
import com.davidzhu.wantnote.sync.InboxNoteService
import com.davidzhu.wantnote.sync.WriteathonCardMapping
import com.davidzhu.wantnote.sync.WriteathonConfig
import com.davidzhu.wantnote.sync.WriteathonSyncService
import com.davidzhu.wantnote.transfer.WebClipperCnPlatformParsers
import com.davidzhu.wantnote.transfer.WebClipperSocialParsers
import com.davidzhu.wantnote.ui.editor.EditorToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.37.2 ~ 0.37.3 单元测试：AI 生图多厂商配置、连通性已验证过滤、双内置插图风格、能力开关默认值及工具栏注册。
 */
class V025FeaturesTest {

    @Test
    fun `app settings enable speech-to-text, ocr, and image gen by default`() {
        val d = AppSettings.DEFAULT
        assertTrue(d.aiEnableSpeechToText)
        assertTrue(d.aiEnableOcr)
        assertTrue(d.aiEnableImageGen)
    }

    @Test
    fun `image gen config round-trips verified status and filters unverified providers`() {
        val cfg = ImageGenConfig(
            activeProvider = ImageGenProviderPreset.DOUBAO,
            defaultAspectRatio = ImageGenAspectRatio.LANDSCAPE_4_3,
            defaultCardStyle = CardIllustrationStyle.GENERAL,
        )
            .withProfile(
                ImageGenProviderPreset.SILICONFLOW,
                ImageGenProviderProfile(apiKey = "sf-key", model = "Qwen/Qwen-Image", verified = true),
            )
            .withProfile(
                ImageGenProviderPreset.DOUBAO,
                ImageGenProviderProfile(apiKey = "ark-key", verified = false),
            )
            .withProfile(
                ImageGenProviderPreset.QWEN,
                ImageGenProviderProfile(apiKey = "qwen-key", verified = true),
            )

        val restored = ImageGenConfig.fromJson(cfg.toJson())
        assertEquals(ImageGenProviderPreset.DOUBAO, restored.activeProvider)
        assertEquals(ImageGenAspectRatio.LANDSCAPE_4_3, restored.defaultAspectRatio)
        assertEquals(CardIllustrationStyle.GENERAL, restored.defaultCardStyle)
        assertEquals(3, restored.configuredProviders().size)
        // 仅展示已通过连通性测试的提供商
        assertEquals(
            listOf(ImageGenProviderPreset.SILICONFLOW, ImageGenProviderPreset.QWEN),
            restored.verifiedProviders(),
        )
        assertFalse(restored.isProviderVerified(ImageGenProviderPreset.DOUBAO))
        assertTrue(restored.isProviderVerified(ImageGenProviderPreset.SILICONFLOW))
        assertTrue(ImageGenConfig.DISCLAIMER_TEXT.contains("免责声明"))
    }

    @Test
    fun `buildRequestPayload and deriveModelsEndpoint work across providers`() {
        val sf = ImageGenService.buildRequestPayload(
            provider = ImageGenProviderPreset.SILICONFLOW,
            model = "Kwai-Kolors/Kolors",
            prompt = "test",
            aspectRatio = ImageGenAspectRatio.PORTRAIT_3_4,
        )
        assertEquals("768x1024", sf.getString("image_size"))
        assertFalse(sf.has("size"))

        assertEquals(
            "https://api.siliconflow.cn/v1/models",
            ImageGenService.deriveModelsEndpoint("https://api.siliconflow.cn/v1/images/generations"),
        )
        assertEquals(
            "https://ark.cn-beijing.volces.com/api/v3/models",
            ImageGenService.deriveModelsEndpoint("https://ark.cn-beijing.volces.com/api/v3/images/generations"),
        )
    }

    @Test
    fun `extractImagePayload parses openai data, siliconflow images, and dashscope output formats`() {
        val (u1, b1) = ImageGenService.extractImagePayload("""{"data":[{"url":"https://example.com/a.png"}]}""")
        assertEquals("https://example.com/a.png", u1)
        assertNull(b1)

        val (u2, b2) = ImageGenService.extractImagePayload("""{"data":[{"b64_json":"iVBORw0KGgo="}]}""")
        assertNull(u2)
        assertEquals("iVBORw0KGgo=", b2)

        val (u3, b3) = ImageGenService.extractImagePayload("""{"images":[{"url":"https://sf.example.com/b.png"}]}""")
        assertEquals("https://sf.example.com/b.png", u3)
        assertNull(b3)

        val (u4, b4) = ImageGenService.extractImagePayload("""{"output":{"results":[{"url":"https://dash.example.com/c.png"}]}}""")
        assertEquals("https://dash.example.com/c.png", u4)
        assertNull(b4)
    }

    @Test
    fun `composePrompt supports both built-in illustration styles and always includes note text`() {
        val noteText = "今天在咖啡馆读完了一本关于时间管理的书，收获很大。"
        val comic = ImageGenService.composePrompt(
            noteText,
            ImageGenStylePreset.JAPANESE_COMIC,
            ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT,
        )
        assertTrue(comic.contains("日系半写实插画"))
        assertTrue(comic.contains(noteText))

        val general = ImageGenService.composePrompt(
            noteText,
            ImageGenStylePreset.GENERAL,
            ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT,
        )
        assertTrue(general.contains("根据笔记内容提炼重点内容，然后以重点内容生成插图。"))
        assertTrue(general.contains(noteText))

        val raw = ImageGenService.composePrompt("a minimalist desk", ImageGenStylePreset.NONE, ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT)
        assertEquals("a minimalist desk", raw)
    }

    @Test
    fun `editor toolbar order includes AI_IMAGE and auto-appends it for legacy saved orders`() {
        assertTrue(EditorToolId.DEFAULT_ORDER.contains(EditorToolId.AI_IMAGE))
        val restored = EditorToolId.fromStorageList("gamepad,image,ocr")
        assertTrue(restored.contains(EditorToolId.AI_IMAGE))
    }

    @Test
    fun `siliconflow preset uses four active models and adapts Qwen-Image resolution`() {
        val models = ImageGenProviderPreset.SILICONFLOW.suggestedModels
        assertEquals(
            listOf(
                "Kwai-Kolors/Kolors",
                "Qwen/Qwen-Image",
                "Tongyi-MAI/Z-Image-Turbo",
                "OpenMOSS-Team/MOSS-Image",
            ),
            models,
        )
        val qwenPayload = ImageGenService.buildRequestPayload(
            provider = ImageGenProviderPreset.SILICONFLOW,
            model = "Qwen/Qwen-Image",
            prompt = "test",
            aspectRatio = ImageGenAspectRatio.PORTRAIT_3_4,
        )
        assertEquals("1140x1472", qwenPayload.getString("image_size"))
    }

    @Test
    fun `custom illustration styles persist across json round-trip and include note text`() {
        val custom = CustomIllustrationStyle(
            id = "style-1",
            name = "复古胶片手账",
            prompt = "以复古胶片感绘制温暖手账插图",
            aspectRatio = ImageGenAspectRatio.LANDSCAPE_16_9,
            extraStyleTags = "胶片颗粒、柔光暖调",
        )
        val cfg = ImageGenConfig().addOrUpdateCustomStyle(custom)
        val restored = ImageGenConfig.fromJson(cfg.toJson())
        assertEquals(1, restored.customStyles.size)
        assertEquals("复古胶片手账", restored.customStyles.first().name)
        assertEquals(ImageGenAspectRatio.LANDSCAPE_16_9, restored.customStyles.first().aspectRatio)

        val composed = ImageGenService.composePromptForCustomStyle("今天去公园散步看了夕阳", restored.customStyles.first())
        assertTrue(composed.contains("复古胶片感"))
        assertTrue(composed.contains("胶片颗粒、柔光暖调"))
        assertTrue(composed.contains("今天去公园散步看了夕阳"))

        val removed = restored.removeCustomStyle("style-1")
        assertTrue(removed.customStyles.isEmpty())
    }

    @Test
    fun `youtube player response extracts progressive mp4 video urls and recognizes shorts`() {
        val shortsUrl = "https://www.youtube.com/shorts/abcDEF12345"
        assertTrue(WebClipperSocialParsers.isYouTubeShortsUrl(shortsUrl))
        assertEquals("abcDEF12345", WebClipperSocialParsers.extractYouTubeVideoId(shortsUrl))

        val playerJson = """
            {
              "videoDetails": {"title": "Shorts Demo", "author": "Creator", "shortDescription": "desc", "lengthSeconds": "42"},
              "streamingData": {
                "formats": [
                  {"itag": 18, "height": 360, "mimeType": "video/mp4; codecs=\"avc1\"", "url": "https://rr1.googlevideo.com/videoplayback?itag=18"},
                  {"itag": 22, "height": 720, "mimeType": "video/mp4; codecs=\"avc1\"", "url": "https://rr1.googlevideo.com/videoplayback?itag=22"}
                ]
              }
            }
        """.trimIndent()
        val parsed = WebClipperSocialParsers.parseYouTubePlayerResponse(playerJson, shortsUrl, "abcDEF12345")!!
        assertEquals("YouTube Shorts", parsed.platformLabel)
        assertEquals(2, parsed.videoUrls.size)
        assertTrue(parsed.videoUrls.first().contains("itag=22"))
    }

    @Test
    fun `douyin parser extracts aweme id, watermark-free video url, and note images`() {
        assertTrue(WebClipperCnPlatformParsers.isDouyinUrl("https://v.douyin.com/iRNBho6U/"))
        assertEquals("7312345678901234567" to false, WebClipperCnPlatformParsers.extractDouyinAwemeId("https://www.douyin.com/video/7312345678901234567"))
        assertEquals("7312345678901234568" to true, WebClipperCnPlatformParsers.extractDouyinAwemeId("https://www.douyin.com/note/7312345678901234568"))

        val routerJson = """
            {
              "loaderData": {
                "video_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [{
                      "aweme_id": "7312345678901234567",
                      "desc": "周末去海边看日落 #vlog",
                      "duration": 18000,
                      "author": {"nickname": "海边旅行家"},
                      "video": {
                        "cover": {"url_list": ["https://p3.douyinpic.com/cover.jpg"]},
                        "play_addr": {"url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=abc123"]}
                      }
                    }]
                  }
                }
              }
            }
        """.trimIndent()
        val post = WebClipperCnPlatformParsers.parseDouyinRouterDataJson(routerJson, "https://www.douyin.com/video/7312345678901234567")!!
        assertEquals("抖音", post.platformLabel)
        assertEquals("海边旅行家", post.author)
        assertEquals(18L, post.durationSec)
        assertTrue(post.videoUrls.first().contains("/play/?video_id=abc123"))
    }

    @Test
    fun `wechat channels, zhihu, and douban parsers extract structured content`() {
        assertTrue(WebClipperCnPlatformParsers.isWeChatChannelsUrl("https://weixin.qq.com/sph/AbCdEfGh123"))
        val sphHtml = """
            <html><head>
              <meta property="og:title" content="秋日咖啡手冲教程" />
              <meta property="og:description" content="手冲水温与研磨度要点" />
              <meta property="og:image" content="https://mmbiz.qpic.cn/cover.jpg" />
              <meta property="og:video" content="https://finder.video.qq.com/251/demo.mp4" />
            </head><body></body></html>
        """.trimIndent()
        val sph = WebClipperCnPlatformParsers.parseWeChatChannelsHtml(sphHtml, "https://channels.weixin.qq.com/web/pages/feed?id=1")
        assertEquals("微信视频号", sph.platformLabel)
        assertEquals("秋日咖啡手冲教程", sph.title)
        assertEquals(listOf("https://finder.video.qq.com/251/demo.mp4"), sph.videoUrls)

        assertTrue(WebClipperCnPlatformParsers.isZhihuUrl("https://zhuanlan.zhihu.com/p/123456"))
        val zhihuJson = """{"title":"深入理解协程","author":{"name":"技术作者"},"content":"<p>第一段内容</p><img data-original='https://picx.zhimg.com/a.jpg' />"}"""
        val zhihu = WebClipperCnPlatformParsers.parseZhihuArticleJson(zhihuJson, "https://zhuanlan.zhihu.com/p/123456")!!
        assertEquals("知乎专栏", zhihu.platformLabel)
        assertEquals("深入理解协程", zhihu.title)
        assertEquals(listOf("https://picx.zhimg.com/a.jpg"), zhihu.imageUrls)

        assertTrue(WebClipperCnPlatformParsers.isDoubanUrl("https://book.douban.com/subject/1007305/"))
        val doubanHtml = """
            <html><head>
              <meta property="og:title" content="红楼梦 (豆瓣)" />
              <meta property="og:image" content="https://img1.doubanio.com/book.jpg" />
              <script type="application/ld+json">{"aggregateRating":{"ratingValue":"9.6","ratingCount":"420000"},"author":{"name":"曹雪芹"}}</script>
            </head><body><div id="link-report"><p>中国古典四大名著之首。</p></div></body></html>
        """.trimIndent()
        val douban = WebClipperCnPlatformParsers.parseDoubanHtml(doubanHtml, "https://book.douban.com/subject/1007305/")!!
        assertEquals("豆瓣读书", douban.platformLabel)
        assertEquals("红楼梦", douban.title)
        assertTrue(douban.bodyMarkdown.contains("9.6"))
    }

    @Test
    fun `inbox config normalizes url or raw token and parses api response`() {
        assertEquals(
            "https://api.gudong.site/inbox/abc123",
            InboxConfig.normalizeInboxEndpoint("abc123"),
        )
        assertEquals(
            "https://api.gudong.site/inbox/abc123",
            InboxConfig.normalizeInboxEndpoint("https://api.gudong.site/inbox/abc123"),
        )
        val payload = InboxNoteService.buildPayload("测试标题", "正文内容")
        assertEquals("测试标题", payload.getString("title"))
        assertEquals("正文内容", payload.getString("content"))

        val okRes = InboxNoteService.parseResponse(200, """{"code":0,"msg":"已提交，请打开inBox查看笔记"}""")
        assertTrue(okRes.isSuccess)
        val errRes = InboxNoteService.parseResponse(200, """{"code":1001,"msg":"token invalid"}""")
        assertTrue(errRes.isFailure)
    }

    @Test
    fun `writeathon config round-trips mappings and builds compliant card payloads`() {
        val cfg = WriteathonConfig(
            token = "wt-token",
            userId = "u123",
            username = "David",
            spaceId = "sp_01",
            spaceTitle = "读书卡片",
            targetBoxName = "写拉松",
            lastSyncAt = 1700000000000L,
            mappings = listOf(
                WriteathonCardMapping("local-1", "remote-1", 100L, 200L, "hash123"),
            ),
        )
        val restored = WriteathonConfig.fromJson(cfg.toJson())
        assertTrue(restored.isConfigured())
        assertEquals("u123", restored.userId)
        assertEquals("sp_01", restored.spaceId)
        assertEquals(1, restored.mappings.size)
        assertEquals("remote-1", restored.mappings.first().remoteCardId)

        val defaultSpacePayload = WriteathonSyncService.buildCreateCardPayload("标题", "内容", "default")
        assertFalse(defaultSpacePayload.has("space"))
        val customSpacePayload = WriteathonSyncService.buildCreateCardPayload("标题", "内容", "sp_01")
        assertEquals("sp_01", customSpacePayload.getString("space"))

        val spaces = WriteathonSyncService.parseSpacesArray(
            org.json.JSONArray("""[{"id":"default","title":"默认空间"},{"_id":"66a1","title":"灵感空间","emojiIcon":"💡"}]"""),
        )
        assertEquals(2, spaces.size)
        assertEquals("default", spaces[0].id)
        assertEquals("66a1", spaces[1].id)
    }

    @Test
    fun `yuque config round-trips repos and sync rules and parses openapi responses`() {
        val rule = ExternalSyncRule(
            id = "yq-r1",
            name = "读书库双向同步",
            direction = ExternalSyncDirection.BIDIRECTIONAL,
            remoteSpaceId = "12345",
            remoteSpaceName = "读书知识库",
            localBoxName = "读书卡片",
            tagFilter = "读书",
        )
        val cfg = YuqueConfig(
            token = "yq-tok",
            userId = "99",
            login = "david",
            username = "David",
            cachedRepos = listOf(YuqueRepo("12345", "david/books", "读书知识库", 12)),
            rules = listOf(rule),
        )
        val restored = YuqueConfig.fromJson(cfg.toJson())
        assertTrue(restored.isConfigured())
        assertEquals(1, restored.cachedRepos.size)
        assertEquals(1, restored.rules.size)
        assertEquals(ExternalSyncDirection.BIDIRECTIONAL, restored.rules.first().direction)

        val repos = YuqueSyncService.parseReposArray(
            org.json.JSONArray("""[{"id":12345,"namespace":"david/books","name":"读书知识库","items_count":12}]"""),
        )
        assertEquals("12345", repos.first().id)
        assertEquals(12, repos.first().itemsCount)

        val detail = YuqueSyncService.parseDocDetail(
            org.json.JSONObject("""{"data":{"id":777,"slug":"doc1","title":"语雀文档","body":"<a name=\"abc\"></a>正文内容","updated_at":"2026-12-01T10:00:00.000Z"}}"""),
        )!!
        assertEquals("777", detail.id)
        assertEquals("正文内容", detail.bodyMarkdown)
    }

    @Test
    fun `getnote config round-trips topics and rules and builds compliant openapi payloads`() {
        val rule = ExternalSyncRule(
            id = "gn-r1",
            name = "得到知识库同步",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = "topic_01",
            remoteSpaceName = "AI 知识库",
            localBoxName = "得到大脑",
        )
        val cfg = GetNoteConfig(
            apiKey = "gk_live_test",
            clientId = "cli_test",
            cachedTopics = listOf(GetNoteTopic("topic_01", "AI 知识库", noteCount = 8)),
            rules = listOf(rule),
        )
        val restored = GetNoteConfig.fromJson(cfg.toJson())
        assertTrue(restored.isConfigured())
        assertEquals(1, restored.cachedTopics.size)
        assertEquals(1, restored.rules.size)

        val savePayload = GetNoteSyncService.buildSaveNotePayload("标题", "Markdown 正文", listOf("AI"), "topic_01")
        assertEquals("plain_text", savePayload.getString("note_type"))
        assertEquals("topic_01", savePayload.getString("topic_id"))

        val updatePayload = GetNoteSyncService.buildUpdateNotePayload("1907975006118548200", "新标题", "新内容", listOf("标签1"))
        assertEquals(1907975006118548200L, updatePayload.getLong("note_id"))

        val (items, hasMore, cursor) = GetNoteSyncService.parseNoteListResponse(
            org.json.JSONObject("""{"success":true,"data":{"notes":[{"note_id":"1001","title":"音频笔记","content":"摘要","audio":{"original":"语音原文"},"tags":["工作"]}],"has_more":true,"cursor":"c2"}}"""),
        )
        assertEquals(1, items.size)
        assertTrue(hasMore)
        assertEquals("c2", cursor)
        assertTrue(items.first().content.contains("语音原文"))
    }

    @Test
    fun `wechat xiaolvshu http image urls upgrade to https before download and image host upload`() {
        assertEquals(
            "https://mmbiz.qpic.cn/sz_mmbiz_jpg/abc/0?wx_fmt=jpeg",
            com.davidzhu.wantnote.transfer.WebClipperPlatformParsers.upgradeWeChatHttps(
                "http://mmbiz.qpic.cn/sz_mmbiz_jpg/abc/0?wx_fmt=jpeg",
            ),
        )
        assertEquals(
            "https://example.com/a.jpg",
            com.davidzhu.wantnote.transfer.WebClipperPlatformParsers.upgradeWeChatHttps("https://example.com/a.jpg"),
        )
    }

    @Test
    fun `note tab companions build markers, strip headers, and parse mermaid mindmaps`() {
        val md = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
            kind = com.davidzhu.wantnote.data.CompanionTabKind.MINDMAP,
            parentNoteId = "note_parent_1",
            parentTitle = "成都街拍",
            bodyMarkdown = com.davidzhu.wantnote.data.NoteTabCompanions.wrapMermaidBlock(
                "mindmap\n  root((成都街拍))\n    地点\n      春熙路\n      宽窄巷子\n    构图\n      自然光",
            ),
        )
        val detected = com.davidzhu.wantnote.data.NoteTabCompanions.detectCompanionParent(md)
        assertEquals(com.davidzhu.wantnote.data.CompanionTabKind.MINDMAP to "note_parent_1", detected)
        val mermaid = com.davidzhu.wantnote.data.NoteTabCompanions.extractMermaidCode(md)
        val root = com.davidzhu.wantnote.ui.components.MermaidMindMapParser.parse(mermaid)!!
        assertEquals("成都街拍", root.text)
        assertEquals(2, root.children.size)
        assertEquals("地点", root.children[0].text)
        assertEquals(2, root.children[0].children.size)
    }

    @Test
    fun v0384_remoteUrlAudioAndVideoDetectionHandlesQueryParams() {
        assertTrue(com.davidzhu.wantnote.audio.SpeechToTextService.isRemoteUrl("https://s3.bitiful.net/bucket/pod.m4a?X-Amz-Signature=abc"))
        assertTrue(com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath("https://s3.bitiful.net/bucket/pod.m4a?X-Amz-Signature=abc"))
        assertTrue(com.davidzhu.wantnote.audio.SpeechToTextService.isVideoPath("https://s3.bitiful.net/bucket/xhs.mp4?token=123#t=1"))
        assertFalse(com.davidzhu.wantnote.audio.SpeechToTextService.isRemoteUrl("media/local_clip.mp4"))
    }

    @Test
    fun v0384_legacyTranscriptExtractorSplitsAndIgnoresCleanOrCompanionNotes() {
        val legacyMd = """
            # 小宇宙播客测试

            [[file:https://s3.bitiful.net/bucket/pod.m4a]]

            ### 语音转录（硅基流动）

            这是第一段语音转录内容。
            包含多行文本。

            ## 后续个人备注
            保留这段内容。
        """.trimIndent()
        val extracted = com.davidzhu.wantnote.data.LegacyTranscriptExtractor.extract(legacyMd)
        org.junit.Assert.assertNotNull(extracted)
        assertEquals(1, extracted!!.sectionCount)
        assertTrue(extracted.transcriptBodyMarkdown.contains("这是第一段语音转录内容"))
        assertFalse(extracted.cleanedOriginalMarkdown.contains("这是第一段语音转录内容"))
        assertTrue(extracted.cleanedOriginalMarkdown.contains("保留这段内容"))

        assertNull(com.davidzhu.wantnote.data.LegacyTranscriptExtractor.extract("# 普通笔记\n正文内容"))

        val companionMd = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
            kind = com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT,
            parentNoteId = "note-1",
            parentTitle = "原文",
            bodyMarkdown = "## 语音转录（硅基流动）\n\n内容",
        )
        assertNull(com.davidzhu.wantnote.data.LegacyTranscriptExtractor.extract(companionMd))
    }

    @Test
    fun v0384_insightTabCompanionMarkerRoundTrip() {
        val md = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
            kind = com.davidzhu.wantnote.data.CompanionTabKind.INSIGHT,
            parentNoteId = "note-abc",
            parentTitle = "商业文章",
            bodyMarkdown = "## 核心商业洞察\n- 要点一",
        )
        val detected = com.davidzhu.wantnote.data.NoteTabCompanions.detectCompanionParent(md)
        assertEquals(com.davidzhu.wantnote.data.CompanionTabKind.INSIGHT to "note-abc", detected)
        assertTrue(md.contains("[[note:note-abc]]"))
        val stripped = com.davidzhu.wantnote.data.NoteTabCompanions.stripCompanionHeader(md)
        assertEquals("## 核心商业洞察\n- 要点一", stripped)
    }


    @Test
    fun v0385_hasAudioOrVideoAndAiSourceMaterialRouting() {
        val textOnlyMd = "这是一篇纯文字笔记，没有音频或视频。"
        assertFalse(com.davidzhu.wantnote.data.NoteTabCompanions.hasAudioOrVideo(textOnlyMd))
        val textMat = com.davidzhu.wantnote.data.NoteTabCompanions.resolveAiSourceMaterial(
            originalTitle = "纯文笔记",
            originalMarkdown = textOnlyMd,
            transcriptMarkdowns = listOf("<!-- wantnote-tab:transcript:n1 -->\n> 关联原文：[[note:n1]]\n\n不应该用到"),
        )
        assertTrue(textMat.contains("纯文字笔记"))
        assertFalse(textMat.contains("不应该用到"))

        val podcastMd = "播客简介\n[[file:https://s3.bitiful.net/bucket/pod.m4a?sig=1|播客.m4a]]"
        assertTrue(com.davidzhu.wantnote.data.NoteTabCompanions.hasAudioOrVideo(podcastMd))
        assertEquals(
            "https://s3.bitiful.net/bucket/pod.m4a?sig=1",
            com.davidzhu.wantnote.data.NoteTabCompanions.extractFirstAudioOrVideoPath(podcastMd),
        )
        val trCompanion = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
            kind = com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT,
            parentNoteId = "n2",
            parentTitle = "播客",
            bodyMarkdown = "## 语音转录\n\n这是完整的播客语音转录全文。",
        )
        assertTrue(com.davidzhu.wantnote.data.NoteTabCompanions.isCompanionMarkdown(trCompanion))
        val withTranscriptMat = com.davidzhu.wantnote.data.NoteTabCompanions.resolveAiSourceMaterial(
            originalTitle = "播客节目",
            originalMarkdown = podcastMd,
            transcriptMarkdowns = listOf(trCompanion),
        )
        assertTrue(withTranscriptMat.contains("这是完整的播客语音转录全文"))
        assertFalse(withTranscriptMat.contains("播客简介"))

        val withoutTranscriptMat = com.davidzhu.wantnote.data.NoteTabCompanions.resolveAiSourceMaterial(
            originalTitle = "播客节目",
            originalMarkdown = podcastMd,
            transcriptMarkdowns = emptyList(),
        )
        assertTrue(withoutTranscriptMat.contains("播客简介"))
    }


    @Test
    fun v0387_xinzhiEnvelopeAndContainerParsingAndPayloadBuild() {
        val rawResp = """
            {"success":true,"data":{"list":[
              {"id":"c1","title":"产品调研","description":"调研资料","custom":true},
              {"id":"c2","title":"暂存箱","custom":false}
            ]}}
        """.trimIndent()
        val data = com.davidzhu.wantnote.sync.XinzhiSyncService.parseEnvelopeData(rawResp).getOrThrow() as org.json.JSONObject
        val containers = com.davidzhu.wantnote.sync.XinzhiSyncService.parseContainerList(data)
        assertEquals(2, containers.size)
        assertEquals("c1", containers[0].id)
        assertEquals("产品调研", containers[0].title)
        assertFalse(containers[1].custom)

        val errResp = """{"success":false,"code":"UNAUTHORIZED","msg":"令牌无效"}"""
        val errRes = com.davidzhu.wantnote.sync.XinzhiSyncService.parseEnvelopeData(errResp)
        assertTrue(errRes.isFailure)
        assertTrue(errRes.exceptionOrNull()?.message?.contains("令牌无效") == true)

        val payload = com.davidzhu.wantnote.sync.XinzhiSyncService.buildCreateDocumentPayload(
            title = "测试笔记",
            contentMarkdown = "正文内容",
            containerId = "c1",
            tagNames = listOf("想记", "阅读", "想记"),
        )
        assertEquals("测试笔记", payload.getString("title"))
        assertEquals("正文内容", payload.getString("content"))
        assertEquals("c1", payload.getString("containerId"))
        assertEquals(2, payload.getJSONArray("tagNames").length())

        val cfg = com.davidzhu.wantnote.sync.XinzhiConfig(
            cliToken = "tok-123",
            userId = "u1",
            username = "朱旋风",
            defaultContainerId = "c1",
            defaultContainerTitle = "产品调研",
            lastSyncAt = 1700000000000L,
            syncedNoteIds = setOf("n1", "n2"),
            cachedContainers = containers,
        )
        val roundTrip = com.davidzhu.wantnote.sync.XinzhiConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.XinzhiConfigStore.toMetaJson(cfg),
            "tok-123",
        )
        assertEquals("朱旋风", roundTrip.username)
        assertEquals("c1", roundTrip.defaultContainerId)
        assertEquals(2, roundTrip.syncedNoteIds.size)
        assertEquals(2, roundTrip.cachedContainers.size)
    }


    @Test
    fun v0388_xinzhiBidirectionalRulesAndNoteListParsing() {
        val listJson = """
            {"success":true,"data":{"list":[
              {"id":"xz1","title":"双链思考","content":"正文A","editTime":1733600000,"tagNames":["阅读","复盘"]},
              {"id":"xz2","title":"第二篇","description":"摘要B","updatedAt":"2026-12-08T10:00:00Z","tags":[{"name":"产品"}]}
            ]}}
        """.trimIndent()
        val data = com.davidzhu.wantnote.sync.XinzhiSyncService.parseEnvelopeData(listJson).getOrThrow()
        val notes = com.davidzhu.wantnote.sync.XinzhiSyncService.parseNoteList(data)
        assertEquals(2, notes.size)
        assertEquals("xz1", notes[0].id)
        assertEquals(1733600000000L, notes[0].updatedMs)
        assertEquals(listOf("阅读", "复盘"), notes[0].tagNames)
        assertEquals(listOf("产品"), notes[1].tagNames)

        val updPayload = com.davidzhu.wantnote.sync.XinzhiSyncService.buildUpdateNotePayload(
            remoteId = "xz1",
            title = "更新标题",
            contentMarkdown = "更新正文",
            containerId = com.davidzhu.wantnote.sync.XinzhiSyncService.DEFAULT_CONTAINER_SENTINEL,
            tagNames = listOf("阅读"),
        )
        assertEquals("xz1", updPayload.getString("id"))
        assertFalse(updPayload.has("containerId"))

        val rule = com.davidzhu.wantnote.sync.ExternalSyncRule(
            id = "r1",
            name = "读书双向",
            direction = com.davidzhu.wantnote.sync.ExternalSyncDirection.BIDIRECTIONAL,
            remoteSpaceId = "c1",
            remoteSpaceName = "产品调研",
            localBoxName = "读书盒",
            tagFilter = "读书",
        )
        val cfg = com.davidzhu.wantnote.sync.XinzhiConfig(
            cliToken = "tok",
            username = "测试",
            rules = listOf(rule),
            mappings = listOf(com.davidzhu.wantnote.sync.ExternalNoteMapping("n1", "xz1", "c1", 10L, 20L, "hash1")),
        )
        val restored = com.davidzhu.wantnote.sync.XinzhiConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.XinzhiConfigStore.toMetaJson(cfg),
            "tok",
        )
        assertEquals(1, restored.rules.size)
        assertEquals(com.davidzhu.wantnote.sync.ExternalSyncDirection.BIDIRECTIONAL, restored.rules[0].direction)
        assertEquals(1, restored.mappings.size)
        assertEquals("xz1", restored.mappings[0].remoteId)
    }

    @Test
    fun v0388_notionPageIdExtractionAndMarkdownToBlocks() {
        val fromUrl = com.davidzhu.wantnote.sync.NotionSyncService.extractNotionPageId(
            "https://www.notion.so/WantNote-Home-1234567890abcdef1234567890abcdef?pvs=4",
        )
        assertEquals("12345678-90ab-cdef-1234-567890abcdef", fromUrl)

        val fromRaw = com.davidzhu.wantnote.sync.NotionSyncService.extractNotionPageId(
            "12345678-90AB-CDEF-1234-567890ABCDEF",
        )
        assertEquals("12345678-90ab-cdef-1234-567890abcdef", fromRaw)

        val md = """
            # 一级标题
            ## 二级标题
            - 列表项
            - [x] 已完成待办
            > 引用一段话
            ```kotlin
            val x = 1
            ```
            普通正文段落
        """.trimIndent()
        val blocks = com.davidzhu.wantnote.sync.NotionSyncService.markdownToNotionBlocks(md)
        val types = blocks.map { it.getString("type") }
        assertEquals(
            listOf("heading_1", "heading_2", "bulleted_list_item", "to_do", "quote", "code", "paragraph"),
            types,
        )
        assertTrue(blocks[3].getJSONObject("to_do").getBoolean("checked"))
        assertEquals("kotlin", blocks[5].getJSONObject("code").getString("language"))

        val nCfg = com.davidzhu.wantnote.sync.NotionConfig(
            token = "ntn_abc",
            rootPageId = "12345678-90ab-cdef-1234-567890abcdef",
            rootPageTitle = "想记总页面",
            boxPageIds = mapOf("box1" to "page1"),
            boxDatabaseIds = mapOf("box1" to "db1"),
        )
        val nRestored = com.davidzhu.wantnote.sync.NotionConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.NotionConfigStore.toMetaJson(nCfg),
            "ntn_abc",
        )
        assertEquals("想记总页面", nRestored.rootPageTitle)
        assertEquals("page1", nRestored.boxPageIds["box1"])
        assertEquals("db1", nRestored.boxDatabaseIds["box1"])
    }

    @Test
    fun v0388_obsidianFrontmatterEncodeDecodeAndConfigRoundTrip() {
        val encoded = com.davidzhu.wantnote.sync.ObsidianMarkdownCodec.encode(
            noteId = "note-42",
            title = "卡片盒笔记",
            bodyMarkdown = "这是正文内容\n\n第二段",
            boxName = "灵感盒",
            tags = listOf("阅读", "#灵感"),
            updatedAtMs = 1733600000000L,
        )
        assertTrue(encoded.startsWith("---"))
        assertTrue(encoded.contains("wantnote_id: \"note-42\""))

        val decoded = com.davidzhu.wantnote.sync.ObsidianMarkdownCodec.decode("卡片盒笔记.md", encoded)
        assertEquals("卡片盒笔记", decoded.title)
        assertEquals("note-42", decoded.wantNoteId)
        assertEquals(listOf("阅读", "灵感"), decoded.tags)
        assertEquals("这是正文内容\n\n第二段", decoded.body)

        val safeName = com.davidzhu.wantnote.sync.ObsidianMarkdownCodec.sanitizeFileName("A/B:C*D?E", "id123")
        assertEquals("A B C D E.md", safeName)

        val oCfg = com.davidzhu.wantnote.sync.ObsidianConfig(
            vaultTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AObsidian",
            vaultDisplayName = "MyVault",
            cachedFolders = listOf(com.davidzhu.wantnote.sync.ObsidianFolder("Inbox", "Inbox")),
            rules = listOf(
                com.davidzhu.wantnote.sync.ExternalSyncRule(
                    id = "ob1",
                    name = "收件箱双向",
                    direction = com.davidzhu.wantnote.sync.ExternalSyncDirection.BIDIRECTIONAL,
                    remoteSpaceId = "Inbox",
                    remoteSpaceName = "Inbox",
                    localBoxName = "默认卡片盒",
                ),
            ),
        )
        val oRestored = com.davidzhu.wantnote.sync.ObsidianConfig.fromJson(oCfg.toJson())
        assertEquals("MyVault", oRestored.vaultDisplayName)
        assertEquals(1, oRestored.cachedFolders.size)
        assertEquals(1, oRestored.rules.size)
    }

    @Test
    fun v0389_notionConvertsImageHostMarkdownAndHtmlToNativeImageBlocks() {
        val md = """
            开篇文字
            ![封面图](https://cdn.example.com/pic/cover.png)
            前文 ![](https://img.example.com/a.jpg) 后文
            <img src="https://img.example.com/html-pic.webp" alt="插图" />
            https://img.example.com/bare.jpeg?v=1
        """.trimIndent()
        val blocks = com.davidzhu.wantnote.sync.NotionSyncService.markdownToNotionBlocks(md)
        val types = blocks.map { it.getString("type") }
        assertEquals(
            listOf("paragraph", "image", "paragraph", "image", "paragraph", "image", "image"),
            types,
        )
        assertEquals(
            "https://cdn.example.com/pic/cover.png",
            blocks[1].getJSONObject("image").getJSONObject("external").getString("url"),
        )
        assertEquals(
            "封面图",
            blocks[1].getJSONObject("image").getJSONArray("caption").getJSONObject(0).getJSONObject("text").getString("content"),
        )
        assertEquals(
            "https://img.example.com/html-pic.webp",
            blocks[5].getJSONObject("image").getJSONObject("external").getString("url"),
        )
        assertEquals(
            "https://img.example.com/bare.jpeg?v=1",
            blocks[6].getJSONObject("image").getJSONObject("external").getString("url"),
        )
    }

    @Test
    fun v0389_siyuanBaseUrlAndDocPathAndConfigRoundTrip() {
        assertEquals("http://192.168.3.106:6806", com.davidzhu.wantnote.sync.SiyuanSyncService.buildBaseUrl("192.168.3.106", "6806"))
        assertEquals("https://siyuan.demo.com", com.davidzhu.wantnote.sync.SiyuanSyncService.buildBaseUrl("https://siyuan.demo.com", ""))
        assertEquals("http://192.168.3.106:6806", com.davidzhu.wantnote.sync.SiyuanSyncService.buildBaseUrl("http://192.168.3.106:6806/", "6806"))

        assertEquals("/书摘批量导出/读书笔记", com.davidzhu.wantnote.sync.SiyuanSyncService.buildDocPath("书摘批量导出", "读书笔记", "id1"))
        assertEquals("/无子路径", com.davidzhu.wantnote.sync.SiyuanSyncService.buildDocPath("", "无子路径", "id1"))

        val ts = com.davidzhu.wantnote.sync.SiyuanSyncService.parseSiyuanTimestamp("20261208205243")
        assertTrue(ts > 0L)

        val nbJson = org.json.JSONObject("""{"notebooks":[{"id":"nb1","name":"日常","closed":false},{"id":"nb2","name":"归档","closed":true}]}""")
        val nbs = com.davidzhu.wantnote.sync.SiyuanSyncService.parseNotebooks(nbJson)
        assertEquals(1, nbs.size)
        assertEquals("日常", nbs[0].name)

        val cfg = com.davidzhu.wantnote.sync.SiyuanConfig(
            host = "192.168.3.106",
            port = "6806",
            apiToken = "tok123",
            subNotebookPath = "书摘批量导出",
            cachedNotebooks = nbs,
        )
        val restored = com.davidzhu.wantnote.sync.SiyuanConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.SiyuanConfigStore.toMetaJson(cfg),
            "tok123",
        )
        assertEquals("192.168.3.106", restored.host)
        assertEquals("6806", restored.port)
        assertEquals("书摘批量导出", restored.subNotebookPath)
        assertEquals(1, restored.cachedNotebooks.size)
    }

    @Test
    fun v0393_bridgeRuleConfigValidationAndPlatformCapabilities() {
        val validBidi = com.davidzhu.wantnote.sync.BridgeRule(
            name = "Obsidian 双向 思源",
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN,
            spaceAId = "__ROOT__",
            spaceAName = "仓库根目录",
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.SIYUAN,
            spaceBId = "nb1",
            spaceBName = "日常",
            direction = com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL,
            bridgeBoxName = "桥接盒",
        )
        assertEquals(null, com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(validBidi))

        val validOneWay = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.WEREAD,
            spaceAId = "WEREAD_ALL",
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.NOTION,
            spaceBId = "NOTION_ROOT",
            direction = com.davidzhu.wantnote.sync.BridgeDirection.A_TO_B,
        )
        assertEquals(null, com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(validOneWay))

        val invalidBidiWithReadOnly = validOneWay.copy(direction = com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL)
        assertTrue(com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(invalidBidiWithReadOnly) != null)

        val invalidPushOnlyAsSource = com.davidzhu.wantnote.sync.BridgeRule(
            platformA = com.davidzhu.wantnote.sync.BridgePlatform.NOTION,
            spaceAId = "NOTION_ROOT",
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN,
            spaceBId = "__ROOT__",
            direction = com.davidzhu.wantnote.sync.BridgeDirection.A_TO_B,
        )
        assertTrue(com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(invalidPushOnlyAsSource) != null)

        val invalidSameSpace = validBidi.copy(
            platformB = com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN,
            spaceBId = "__ROOT__",
        )
        assertTrue(com.davidzhu.wantnote.sync.BridgeSyncService.validateRule(invalidSameSpace) != null)

        val cfg = com.davidzhu.wantnote.sync.BridgeConfig(
            rules = listOf(validBidi, validOneWay),
            pushedExternalKeys = setOf("flomo:n1:1000"),
            lastSyncAt = 123456L,
        )
        val restored = com.davidzhu.wantnote.sync.BridgeConfig.fromJson(cfg.toJson())
        assertEquals(2, restored.rules.size)
        assertEquals("Obsidian 双向 思源", restored.rules[0].name)
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.OBSIDIAN, restored.rules[0].platformA)
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.SIYUAN, restored.rules[0].platformB)
        assertEquals(com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL, restored.rules[0].direction)
        assertTrue("flomo:n1:1000" in restored.pushedExternalKeys)
        assertEquals(123456L, restored.lastSyncAt)
    }

    @Test
    fun v0400_sentinelNormalizationAndBridgeAutoCleanupFlag() {
        // 1. 闪念贝壳：UNFILED / __UNFILED__ / __ALL__ / DEFAULT 均不得作为 folder_id 传入
        val isUnfiled = com.davidzhu.wantnote.sync.IdeashellSyncService.buildNoteCreateArgs("测试", "正文", "UNFILED", emptyList())
        assertTrue(!isUnfiled.has("folder_id"))
        val isSentinel = com.davidzhu.wantnote.sync.IdeashellSyncService.buildNoteCreateArgs("测试", "正文", com.davidzhu.wantnote.sync.IdeashellSyncService.UNFILED_SENTINEL, emptyList())
        assertTrue(!isSentinel.has("folder_id"))
        val isReal = com.davidzhu.wantnote.sync.IdeashellSyncService.buildNoteCreateArgs("测试", "正文", "folder_abc123", emptyList())
        assertEquals("folder_abc123", isReal.optString("folder_id"))

        // 2. 腾讯 IMA：DEFAULT / __ALL__ / ALL 均不得作为 folder_id 传入
        val imaDefault = com.davidzhu.wantnote.sync.ImaSyncService.buildImportDocPayload("测试", "正文", "DEFAULT", emptyList())
        assertTrue(!imaDefault.has("folder_id"))
        val imaAll = com.davidzhu.wantnote.sync.ImaSyncService.buildImportDocPayload("测试", "正文", com.davidzhu.wantnote.sync.ImaSyncService.ALL_NOTES_SENTINEL, emptyList())
        assertTrue(!imaAll.has("folder_id"))
        val imaReal = com.davidzhu.wantnote.sync.ImaSyncService.buildImportDocPayload("测试", "正文", "nb_987", emptyList())
        assertEquals("nb_987", imaReal.optString("folder_id"))

        // 3. 桥接空间哨兵规范化 + autoCleanupHubBox 默认勾选与持久化
        assertEquals(
            com.davidzhu.wantnote.sync.GetNoteConfig.ALL_NOTES_TOPIC_ID,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.GET_NOTE, "ALL"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.ImaSyncService.ALL_NOTES_SENTINEL,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.IMA, "DEFAULT"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.IdeashellSyncService.UNFILED_SENTINEL,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(com.davidzhu.wantnote.sync.BridgePlatform.IDEASHELL, "UNFILED"),
        )

        val defaultRule = com.davidzhu.wantnote.sync.BridgeRule()
        assertTrue(defaultRule.autoCleanupHubBox)
        val keepRule = defaultRule.copy(autoCleanupHubBox = false)
        val restored = com.davidzhu.wantnote.sync.BridgeRule.fromJsonObj(keepRule.toJsonObj())!!
        assertEquals(false, restored.autoCleanupHubBox)
    }

    @Test
    fun v0401_yinxiangCode8200AndSnapNoteServiceRoundTrip() {
        // 1. 印象笔记：0 / 200 / 8200 均为成功状态码
        assertTrue(com.davidzhu.wantnote.sync.YinxiangSyncService.isSuccessCode(0))
        assertTrue(com.davidzhu.wantnote.sync.YinxiangSyncService.isSuccessCode(200))
        assertTrue(com.davidzhu.wantnote.sync.YinxiangSyncService.isSuccessCode(8200))
        assertTrue(!com.davidzhu.wantnote.sync.YinxiangSyncService.isSuccessCode(401))

        // 2. 闪念笔记（SnapNote）：URL 规范化、标签树解析、笔记解析与推送参数构造
        assertEquals(
            "http://192.168.1.10:31090/snapnote/data-source",
            com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrl("192.168.1.10", "31090"),
        )
        assertEquals(
            "http://127.0.0.1:31090/snapnote/data-source",
            com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrl("http://127.0.0.1:31090/snapnote/data-source/", "31090"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.SnapNoteSyncService.ALL_NOTES_SENTINEL,
            com.davidzhu.wantnote.sync.SnapNoteSyncService.normalizeSpaceKey("ALL"),
        )
        assertEquals(
            "工作/项目",
            com.davidzhu.wantnote.sync.SnapNoteSyncService.normalizeSpaceKey("#工作/项目"),
        )

        val tagTreeJson = org.json.JSONObject(
            "{\"structured_data\":{\"items\":[{\"tag_uuid\":\"t1\",\"tag_name\":\"阅读\",\"children\":[{\"tag_uuid\":\"t2\",\"tag_name\":\"书摘\"}]}]}}"
        )
        val parsedTags = com.davidzhu.wantnote.sync.SnapNoteSyncService.parseTagTree(tagTreeJson)
        assertEquals(2, parsedTags.size)
        assertEquals("阅读", parsedTags[0].fullPath)
        assertEquals("阅读/书摘", parsedTags[1].fullPath)

        val memoObj = org.json.JSONObject(
            "{\"uuid\":\"m-001\",\"body\":{\"markdown\":\"# 第一行标题\\n第二行正文\"},\"tag_names\":[\"阅读/书摘\"],\"updated_at\":1700000000000}"
        )
        val parsedMemo = com.davidzhu.wantnote.sync.SnapNoteSyncService.parseMemoItem(memoObj)!!
        assertEquals("m-001", parsedMemo.uuid)
        assertEquals("第一行标题", parsedMemo.title)
        assertTrue(parsedMemo.content.contains("第二行正文"))
        assertEquals(listOf("阅读/书摘"), parsedMemo.tags)

        val createArgs = com.davidzhu.wantnote.sync.SnapNoteSyncService.buildMemoCreateArgs(
            title = "测试笔记",
            bodyMarkdown = "正文内容",
            tags = listOf("灵感"),
            spaceTagPath = "阅读/书摘",
        )
        assertTrue(createArgs.getJSONObject("body").getString("markdown").contains("测试笔记"))
        val tagNames = createArgs.getJSONArray("tag_names")
        assertEquals(2, tagNames.length())
        assertEquals("阅读/书摘", tagNames.getString(0))

        // 3. 桥接平台注册检查
        assertEquals(
            com.davidzhu.wantnote.sync.BridgePlatform.SNAPNOTE,
            com.davidzhu.wantnote.sync.BridgePlatform.fromId("snapnote"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.SnapNoteSyncService.ALL_NOTES_SENTINEL,
            com.davidzhu.wantnote.sync.BridgeSyncService.normalizeSpaceId(
                com.davidzhu.wantnote.sync.BridgePlatform.SNAPNOTE,
                "ALL",
            ),
        )
    }

    @Test
    fun v0402_orcaAndMusesAndSettingsHierarchy() {
        // 1. 虎鲸笔记（Orca Note）URL、SSE/JSON 解析与内容构建
        assertEquals(
            "http://192.168.1.20:18672/mcp",
            com.davidzhu.wantnote.sync.OrcaSyncService.buildMcpUrl("192.168.1.20", "18672"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.OrcaSyncService.ALL_NOTES_SENTINEL,
            com.davidzhu.wantnote.sync.OrcaSyncService.normalizeSpaceKey("ALL"),
        )
        assertEquals(
            "读书",
            com.davidzhu.wantnote.sync.OrcaSyncService.normalizeSpaceKey("#读书"),
        )
        val sseJson = com.davidzhu.wantnote.sync.OrcaSyncService.parseMcpSseOrJson(
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"structuredContent\":{\"success\":true,\"blockId\":123}}}\n\n"
        )
        val payload = com.davidzhu.wantnote.sync.OrcaSyncService.extractToolPayload(sseJson)
        assertEquals(123L, payload.getLong("blockId"))

        // 2. 缪斯记（Muses）Endpoint 规范化与请求体构造
        assertEquals(
            "https://muses.fuyuan.tech/muses/abc123",
            com.davidzhu.wantnote.sync.MusesConfig.normalizeEndpoint("abc123"),
        )
        assertEquals(
            "https://muses.fuyuan.tech/muses/customKey",
            com.davidzhu.wantnote.sync.MusesConfig.normalizeEndpoint("https://muses.fuyuan.tech/muses/customKey"),
        )
        val musesBody = com.davidzhu.wantnote.sync.MusesSyncService.buildPayload(
            title = "笔记",
            bodyMarkdown = "笔记内容",
            space = "收集箱",
            tags = listOf("AI", "#读书"),
        )
        assertEquals("# 笔记\n\n笔记内容", musesBody.getString("content"))
        assertEquals("收集箱", musesBody.getString("space"))
        assertEquals("#AI", musesBody.getJSONArray("tags").getString(0))
        assertEquals("#读书", musesBody.getJSONArray("tags").getString(1))

        val musesNoSpace = com.davidzhu.wantnote.sync.MusesSyncService.buildPayload(
            title = "无空间",
            bodyMarkdown = "正文",
            space = com.davidzhu.wantnote.sync.MusesSyncService.DEFAULT_SPACE_SENTINEL,
            tags = emptyList(),
        )
        assertTrue(!musesNoSpace.has("space"))
        assertTrue(!musesNoSpace.has("tags"))

        // 3. 桥接平台池注册校验
        assertEquals(
            com.davidzhu.wantnote.sync.BridgePlatform.ORCA,
            com.davidzhu.wantnote.sync.BridgePlatform.fromId("orca"),
        )
        assertEquals(
            com.davidzhu.wantnote.sync.BridgePlatform.MUSES,
            com.davidzhu.wantnote.sync.BridgePlatform.fromId("muses"),
        )
    }

    @Test
    fun v0403_ideashellFoldersAndMusesDefaultSpaceAndOrcaUrl() {
        // 1. 闪念贝壳：兼容 Markdown 列表 / 表格 / 嵌套 JSON 文件夹解析
        val mdList = """
            - 📁 工作笔记 (id: 0123456789abcdef0123456789abcdef, 12 notes)
            - 💡 灵感收集 `fedcba9876543210fedcba9876543210`
        """.trimIndent()
        val parsedMd = com.davidzhu.wantnote.sync.IdeashellSyncService.parseFoldersFromToolText(mdList)
        assertEquals(2, parsedMd.size)
        assertEquals("0123456789abcdef0123456789abcdef", parsedMd[0].folderId)
        assertTrue(parsedMd[0].name.contains("工作笔记"))
        assertEquals(12, parsedMd[0].noteCount)
        assertEquals("fedcba9876543210fedcba9876543210", parsedMd[1].folderId)

        val mdTable = """
            | Name | Folder ID | Notes |
            | --- | --- | --- |
            | 读书摘录 | aabbccddeeff00112233445566778899 | 7 |
        """.trimIndent()
        val parsedTable = com.davidzhu.wantnote.sync.IdeashellSyncService.parseFoldersFromToolText(mdTable)
        assertEquals(1, parsedTable.size)
        assertEquals("aabbccddeeff00112233445566778899", parsedTable[0].folderId)
        assertEquals("读书摘录", parsedTable[0].name)

        // 2. 缪斯记（Muses）：显式选择「不指定空间（默认）」时不得回退到 defaultSpace
        assertEquals(
            "",
            com.davidzhu.wantnote.sync.MusesSyncService.resolveTargetSpace(
                com.davidzhu.wantnote.sync.MusesSyncService.DEFAULT_SPACE_SENTINEL,
                "不存在的默认空间",
            ),
        )
        assertEquals(
            "收集箱",
            com.davidzhu.wantnote.sync.MusesSyncService.resolveTargetSpace("", "收集箱"),
        )

        // 3. 虎鲸笔记：可选端口、IP:端口、完整 URL 与 Bearer 前缀清理
        assertEquals(
            "http://192.168.1.20:18672/mcp",
            com.davidzhu.wantnote.sync.OrcaSyncService.buildMcpUrl("192.168.1.20", ""),
        )
        assertEquals(
            "http://192.168.1.20:19000/mcp",
            com.davidzhu.wantnote.sync.OrcaSyncService.buildMcpUrl("192.168.1.20:19000", "18672"),
        )
        assertEquals(
            "http://192.168.1.20:18672/mcp",
            com.davidzhu.wantnote.sync.OrcaSyncService.buildMcpUrl("http://192.168.1.20", ""),
        )
        assertEquals(
            "hdsufyd9sfsdhjfudyf",
            com.davidzhu.wantnote.sync.OrcaSyncService.cleanBearerToken("Bearer hdsufyd9sfsdhjfudyf"),
        )
    }

    @Test
    fun v0405_wpsNoteYoudaoAndWorkflowy_helpersAndRegistration() {
        // 1. WPS笔记：JSON 配置与裸 Key 解析 + XML/Markdown 往返
        val jsonCfg = """{"mcpServers":{"wpsnote":{"url":"https://ainote.kdocs.cn/mcp-svc/mcp","headers":{"X-API-Key":"wps_secret_123"}}}}"""
        val (ep, key) = com.davidzhu.wantnote.sync.WpsNoteSyncService.parseEndpointAndKey("", jsonCfg)
        assertEquals("https://ainote.kdocs.cn/mcp-svc/mcp", ep)
        assertEquals("wps_secret_123", key)

        val xml = com.davidzhu.wantnote.sync.WpsNoteSyncService.markdownToWpsXml("# 标题\n\n正文内容", "读书")
        assertTrue(xml.contains("<h1>标题</h1>"))
        assertTrue(xml.contains("<tag>#读书</tag>"))
        val mdBack = com.davidzhu.wantnote.sync.WpsNoteSyncService.wpsXmlToMarkdown(xml)
        assertTrue(mdBack.contains("# 标题"))
        assertTrue(mdBack.contains("正文内容"))

        val wpsCfg = com.davidzhu.wantnote.sync.WpsNoteConfig(
            apiKey = "k",
            cachedTags = listOf(com.davidzhu.wantnote.sync.WpsTagItem("t1", "灵感")),
        )
        val wpsRestored = com.davidzhu.wantnote.sync.WpsNoteConfigStore.parseMetaJson(
            com.davidzhu.wantnote.sync.WpsNoteConfigStore.toMetaJson(wpsCfg),
            "k",
        )
        assertEquals(1, wpsRestored.cachedTags.size)
        assertEquals("灵感", wpsRestored.cachedTags.first().name)

        // 2. 有道云笔记：后缀清理、SSE Endpoint 解析与配置往返
        assertEquals("周报", com.davidzhu.wantnote.sync.YoudaoSyncService.stripNoteSuffix("周报.note"))
        assertEquals("周报", com.davidzhu.wantnote.sync.YoudaoSyncService.stripNoteSuffix("周报.md"))
        assertEquals(
            "https://open.mail.163.com/api/ynote/mcp/message?sessionId=abc",
            com.davidzhu.wantnote.sync.YoudaoSyncService.resolvePostEndpoint(
                "https://open.mail.163.com/api/ynote/mcp/sse",
                "/api/ynote/mcp/message?sessionId=abc",
            ),
        )

        // 3. Workflowy：节点标题单行化、正文与标签拼接
        assertEquals(
            "第一行 第二行",
            com.davidzhu.wantnote.sync.WorkflowySyncService.formatNodeTitle("第一行\n第二行"),
        )
        val wfNote = com.davidzhu.wantnote.sync.WorkflowySyncService.formatNodeNote("正文", listOf("AI", "#思考"))
        assertTrue(wfNote.contains("正文"))
        assertTrue(wfNote.contains("#AI #思考"))

        // 4. 桥接平台池 & 发送菜单注册校验
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.WPS_NOTE.canPull && com.davidzhu.wantnote.sync.BridgePlatform.WPS_NOTE.canPush)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.YOUDAO.canPull && com.davidzhu.wantnote.sync.BridgePlatform.YOUDAO.canPush)
        assertFalse(com.davidzhu.wantnote.sync.BridgePlatform.WORKFLOWY.canPull)
        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.WORKFLOWY.canPush)

        val sendPlatforms = com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.entries
        assertTrue(com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WPS_NOTE in sendPlatforms)
        assertTrue(com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.YOUDAO in sendPlatforms)
        assertTrue(com.davidzhu.wantnote.ui.components.EcosystemSendPlatform.WORKFLOWY in sendPlatforms)
    }

    @Test
    fun v0406_wpsAuthKeyCleaningAndErrorParsing() {
        assertEquals("abc_key_123", com.davidzhu.wantnote.sync.WpsNoteSyncService.cleanRawKey("X-API-Key: abc_key_123"))
        assertEquals("abc_key_123", com.davidzhu.wantnote.sync.WpsNoteSyncService.cleanRawKey("x-api-key=\"abc_key_123\""))
        assertEquals("abc_key_123", com.davidzhu.wantnote.sync.WpsNoteSyncService.cleanRawKey("Authorization: Bearer abc_key_123"))
        assertEquals(
            "API key is invalid or expired.",
            com.davidzhu.wantnote.sync.WpsNoteSyncService.extractHttpErrorHint(
                """{"code":4018001702,"msg":"API key is invalid or expired."}""",
            ),
        )
    }

    @Test
    fun v0407_wpsStrictContentTypeAndSnapNoteFixes() {
        // 1. WPS笔记 RequestBody 必须严格输出 application/json（不可带 ; charset=utf-8，避免 HTTP 415）
        val body = com.davidzhu.wantnote.sync.WpsNoteSyncService.buildJsonRequestBody(
            org.json.JSONObject().put("jsonrpc", "2.0").put("id", 1),
        )
        assertEquals("application/json", body.contentType().toString())

        // 2. 闪念笔记删空输入框预览不闪退，且支持直接写含端口地址
        val emptyPreview = com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrlPreview("")
        assertTrue(emptyPreview.isNotBlank())
        val partialPreview = com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrlPreview("http://")
        assertTrue(partialPreview.isNotBlank())
        assertEquals(
            "http://192.168.3.106:31090/snapnote/data-source",
            com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrl("http://192.168.3.106:31090"),
        )
        assertEquals(
            "http://192.168.3.106:31090/snapnote/data-source",
            com.davidzhu.wantnote.sync.SnapNoteSyncService.buildDataSourceUrl("192.168.3.106"),
        )

        // 3. 闪念笔记标签树兼容包裹 tag 对象、parent_uuid 扁平列表与纯字符串数组
        val wrappedTree = org.json.JSONObject(
            """{"ok":true,"structured_data":{"items":[{"tag":{"tag_uuid":"t1","tag_name":"工作"},"children":[{"tag":{"tag_uuid":"t2","tag_name":"项目"}}]}]}}""",
        )
        val wrappedTags = com.davidzhu.wantnote.sync.SnapNoteSyncService.parseTagTree(wrappedTree)
        assertEquals(listOf("工作", "工作/项目"), wrappedTags.map { it.fullPath })

        val flatTree = org.json.JSONObject(
            """{"structured_data":{"items":[{"uuid":"p1","title":"学习"},{"uuid":"c1","title":"安卓","parent_uuid":"p1"}]}}""",
        )
        val flatTags = com.davidzhu.wantnote.sync.SnapNoteSyncService.parseTagTree(flatTree)
        assertEquals(listOf("学习", "学习/安卓"), flatTags.map { it.fullPath })

        val stringArrTree = org.json.JSONObject(
            """{"result":{"content":[{"type":"text","text":"{\"tags\":[\"#灵感\",\"读书\"]}"}]}}""",
        )
        val stringTags = com.davidzhu.wantnote.sync.SnapNoteSyncService.parseTagTree(stringArrTree)
        assertEquals(listOf("灵感", "读书"), stringTags.map { it.fullPath })
    }

    @Test
    fun v0408_wpsNoteParsingTagIdResolutionAndFencedJson() {
        // 1. resolveTagIdForQuery 优先匹配缓存的 tag_id
        val cachedTags = listOf(
            com.davidzhu.wantnote.sync.WpsTagItem(id = "tag_12345", name = "工作/周报"),
        )
        assertEquals("tag_12345", com.davidzhu.wantnote.sync.WpsNoteSyncService.resolveTagIdForQuery("工作/周报", cachedTags))
        assertEquals("未缓存标签", com.davidzhu.wantnote.sync.WpsNoteSyncService.resolveTagIdForQuery("#未缓存标签", cachedTags))

        // 2. extractToolPayload 兼容 Markdown ```json 围栏包裹的 JSON
        val fencedRpc = org.json.JSONObject(
            """{"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"```json\n{\"notes\":[{\"note_id\":\"n1\",\"file_name\":\"测试笔记\",\"intro\":\"摘要正文\",\"trash_status\":0}]}\n```"}]}}""",
        )
        val payload = com.davidzhu.wantnote.sync.WpsNoteSyncService.extractToolPayload(fencedRpc)
        val notesArr = com.davidzhu.wantnote.sync.WpsNoteSyncService.extractNoteArray(payload)
        assertEquals(1, notesArr.length())
        val summary = com.davidzhu.wantnote.sync.WpsNoteSyncService.parseNoteSummary(notesArr.getJSONObject(0))!!
        assertEquals("n1", summary.id)
        assertEquals("测试笔记", summary.title)
        assertEquals("摘要正文", summary.intro)

        // 3. 回收站笔记自动跳过
        val trashed = com.davidzhu.wantnote.sync.WpsNoteSyncService.parseNoteSummary(
            org.json.JSONObject("""{"note_id":"n2","title":"已删","trash_status":1}"""),
        )
        assertNull(trashed)
    }

    @Test
    fun v0409_wpsImageSegmentsIdeashellAndYinxiangPullParsing() {
        // 1. WPS笔记含图床图片拆分：正文段 + Image 段 + 后文段，代码块内图片语法保持原样
        val md = """
            # 测试标题
            这是一段**加粗**文字，带[链接](https://example.com)
            ![封面图](https://img.example.com/a.png)
            后文说明
            <img src="https://img.example.com/b.jpg" alt="附图" />
            ```markdown
            ![代码块内不拆](https://img.example.com/ignore.png)
            ```
        """.trimIndent()
        val segs = com.davidzhu.wantnote.sync.WpsNoteSyncService.splitMarkdownIntoWpsSegments(md)
        val imgSegs = segs.filterIsInstance<com.davidzhu.wantnote.sync.WpsNoteSyncService.WpsContentSegment.Image>()
        assertEquals(2, imgSegs.size)
        assertEquals("https://img.example.com/a.png", imgSegs[0].src)
        assertEquals("封面图", imgSegs[0].alt)
        assertEquals("https://img.example.com/b.jpg", imgSegs[1].src)
        assertEquals("附图", imgSegs[1].alt)
        val firstText = segs.filterIsInstance<com.davidzhu.wantnote.sync.WpsNoteSyncService.WpsContentSegment.TextXml>().first().xml
        assertTrue(firstText.contains("<strong>加粗</strong>"))
        assertTrue(firstText.contains("""<a href="https://example.com">链接</a>"""))

        // 2. 闪念贝壳 Markdown 表格 / 列表 / 32位十六进制 ID 笔记解析
        val ideashellMd = """
            | 标题 | note_id |
            | --- | --- |
            | 晨间灵感 | a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4 |
            - 读书摘录 (note_id: 11223344556677889900aabbccddeeff)
        """.trimIndent()
        val isNotes = com.davidzhu.wantnote.sync.IdeashellSyncService.parseNotesFromToolText(ideashellMd)
        assertEquals(2, isNotes.size)
        assertEquals("a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4", isNotes[0].noteId)
        assertEquals("晨间灵感", isNotes[0].title)
        assertEquals("11223344556677889900aabbccddeeff", isNotes[1].noteId)

        // 3. 印象笔记多字段返回解析（notes / wrapped note）
        val yxRaw = """{"status":{"code":0},"data":{"notes":[{"note":{"guid":"g99","title":"复盘","content":"正文内容","notebookGuid":"nb1"}}]}}"""
        val yxNotes = com.davidzhu.wantnote.sync.YinxiangSyncService.parseSearchNotesResponse(yxRaw).getOrThrow()
        assertEquals(1, yxNotes.size)
        assertEquals("g99", yxNotes[0].noteGuid)
        assertEquals("复盘", yxNotes[0].title)
    }

    @Test
    fun v0410_wpsXmlValidationAndYinxiangOfficialSkillPayload() {
        // 1. WPS笔记行内链接 URL 含 * / ~ 不破坏 href，交叉嵌套 Markdown 自动回退合法 XML，控制字符自动清理
        val trickyMd = """
            查看 [示例链接](https://example.com/a*b*c~~d~~) 和 **加粗**
            交叉 **粗体 *斜体** 结束* 与非法控制字符${'\u0007'}
            - [x] 已完成待办
            - [ ] 未完成待办
            - 无序项
            1. 有序项
        """.trimIndent()
        val xml = com.davidzhu.wantnote.sync.WpsNoteSyncService.markdownToWpsXml(trickyMd)
        assertTrue(com.davidzhu.wantnote.sync.WpsNoteSyncService.isWellFormedXmlFragment(xml))
        assertTrue(xml.contains("""<a href="https://example.com/a*b*c~~d~~">示例链接</a>"""))
        assertTrue(xml.contains("""<p listType="todo" listLevel="0" checked="1">已完成待办</p>"""))
        assertTrue(xml.contains("""<p listType="todo" listLevel="0" checked="0">未完成待办</p>"""))
        assertFalse(xml.contains("\u0007"))

        // 2. WPS笔记拆分段自带安全纯段落兜底 plainXml
        val segs = com.davidzhu.wantnote.sync.WpsNoteSyncService.splitMarkdownIntoWpsSegments(trickyMd)
        val textSeg = segs.filterIsInstance<com.davidzhu.wantnote.sync.WpsNoteSyncService.WpsContentSegment.TextXml>().first()
        assertTrue(com.davidzhu.wantnote.sync.WpsNoteSyncService.isWellFormedXmlFragment(textSeg.xml))
        assertTrue(com.davidzhu.wantnote.sync.WpsNoteSyncService.isWellFormedXmlFragment(textSeg.plainXml))
        assertFalse(textSeg.plainXml.contains("listType="))

        // 3. 印象笔记官方 Skill v1.0.4 searchNotesByFilter 请求体：必含 source="skill"、includeContent=false，无未声明 offset/maxNotes
        val allPayload = com.davidzhu.wantnote.sync.YinxiangSyncService.buildListNotesPayload(null)
        assertEquals("skill", allPayload.getString("source"))
        assertFalse(allPayload.has("notebookGuid"))
        assertFalse(allPayload.has("offset"))
        assertFalse(allPayload.has("maxNotes"))
        assertFalse(allPayload.getJSONObject("resultSpec").getBoolean("includeContent"))

        val nbPayload = com.davidzhu.wantnote.sync.YinxiangSyncService.buildListNotesPayload("nb-guid-123")
        assertEquals("skill", nbPayload.getString("source"))
        assertEquals("nb-guid-123", nbPayload.getString("notebookGuid"))

        // 4. 印象笔记创建笔记载荷含 source="skill" 与 tagNames，解析支持 noteId
        val createPayload = com.davidzhu.wantnote.sync.YinxiangSyncService.buildCreateNotePayload(
            title = "测试标题",
            contentMarkdown = "正文",
            notebookGuid = "nb-1",
            tags = listOf("工作", "#复盘"),
        )
        assertEquals("skill", createPayload.getString("source"))
        assertEquals("nb-1", createPayload.getString("notebookGuid"))
        assertEquals(2, createPayload.getJSONArray("tagNames").length())

        val yxNoteIdRaw = """{"status":{"code":8200},"data":{"total":1,"noteDetailList":[{"noteId":"nid-42","noteTitle":"周报"}]}}"""
        val parsed = com.davidzhu.wantnote.sync.YinxiangSyncService.parseSearchNotesResponse(yxNoteIdRaw).getOrThrow()
        assertEquals(1, parsed.size)
        assertEquals("nid-42", parsed[0].noteGuid)
        assertEquals("周报", parsed[0].title)
    }

    @Test
    fun v0411_ecosystemTaskHistoryAndYinxiangEnmlMarkdownWithImages() {
        // 1. 生态互联后台任务历史记录序列化与反序列化（含方向、内容、状态、结果、报错信息）
        val recOk = com.davidzhu.wantnote.sync.EcosystemSyncTaskRecord(
            id = "t1",
            platformKey = "yinxiang",
            platformLabel = "印象笔记",
            taskType = "手动单向拉取",
            title = "拉取「默认笔记本」",
            direction = "单向拉取（印象笔记 → 想记）",
            contentSummary = "印象笔记「默认笔记本」 → 想记「印象笔记」",
            status = com.davidzhu.wantnote.sync.EcosystemTaskStatus.SUCCESS,
            progress = 1f,
            stageMessage = "已完成",
            resultSummary = "拉取完成：新增 8，更新 2，跳过 1",
            errorMessage = "",
            startedAt = 1000L,
            finishedAt = 3500L,
            durationMs = 2500L,
        )
        val recErr = com.davidzhu.wantnote.sync.EcosystemSyncTaskRecord(
            id = "t2",
            platformKey = "bridge",
            platformLabel = "桥接互联",
            taskType = "桥接规则",
            title = "WPS ↔ 印象笔记",
            direction = com.davidzhu.wantnote.sync.EcosystemTaskManager.bridgeDirectionLabel(
                com.davidzhu.wantnote.sync.BridgeDirection.BIDIRECTIONAL,
                "WPS笔记",
                "印象笔记",
            ),
            contentSummary = "WPS笔记「全部」 ↔ 印象笔记「默认」",
            status = com.davidzhu.wantnote.sync.EcosystemTaskStatus.FAILED,
            progress = 0.4f,
            stageMessage = "执行失败",
            resultSummary = "",
            errorMessage = "印象笔记授权已失效",
            startedAt = 4000L,
            finishedAt = 5200L,
            durationMs = 1200L,
        )
        val encoded = com.davidzhu.wantnote.sync.EcosystemTaskManager.encodeRecordsJson(listOf(recOk, recErr))
        val decoded = com.davidzhu.wantnote.sync.EcosystemTaskManager.parseRecordsJson(encoded)
        assertEquals(2, decoded.size)
        assertEquals("单向拉取（印象笔记 → 想记）", decoded[0].direction)
        assertEquals("拉取完成：新增 8，更新 2，跳过 1", decoded[0].resultSummary)
        assertEquals(com.davidzhu.wantnote.sync.EcosystemTaskStatus.FAILED, decoded[1].status)
        assertEquals("印象笔记授权已失效", decoded[1].errorMessage)
        assertEquals("桥接双向（WPS笔记 ↔ 印象笔记）", decoded[1].direction)

        // 2. 印象笔记 Base64 MD5 资源哈希规范化（16字节 MD5 -> 32位小写十六进制）
        val md5Base64 = "1B2M2Y8AsgTpgAmY7PhCfg=="
        assertEquals(
            "d41d8cd98f00b204e9800998ecf8427e",
            com.davidzhu.wantnote.sync.YinxiangSyncService.normalizeResourceHash(md5Base64),
        )

        // 3. 印象笔记 ENML/HTML 转完整 Markdown（保留标题、粗斜体、删除线、待办、有序/无序列表、代码块、引用、表格、链接与图片）
        val enml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE en-note SYSTEM "http://xml.evernote.com/pub/enml2.dtd">
            <en-note>
              <h1>周度复盘</h1>
              <div>这是<strong>重点</strong>和<em>斜体</em>以及<del>旧方案</del>，参考<a href="https://example.com">官方文档</a>。</div>
              <div><en-todo checked="true"/>完成接口联调</div>
              <div><en-todo checked="false"/>补充单测</div>
              <ol><li>第一步</li><li>第二步</li></ol>
              <blockquote>关键结论</blockquote>
              <pre><code>val x = 1</code></pre>
              <table><tr><th>模块</th><th>状态</th></tr><tr><td>同步</td><td>完成</td></tr></table>
              <en-media type="image/png" hash="d41d8cd98f00b204e9800998ecf8427e" alt="架构图" />
              <img src="https://img.example.com/pic.jpg" alt="配图" />
            </en-note>
        """.trimIndent()
        val md = com.davidzhu.wantnote.sync.YinxiangSyncService.enmlToMarkdown(
            raw = enml,
            resourceMap = mapOf("d41d8cd98f00b204e9800998ecf8427e" to "media/yx_arch.png"),
        )
        assertTrue(md.contains("# 周度复盘"))
        assertTrue(md.contains("**重点**"))
        assertTrue(md.contains("*斜体*"))
        assertTrue(md.contains("~~旧方案~~"))
        assertTrue(md.contains("[官方文档](https://example.com)"))
        assertTrue(md.contains("- [x] 完成接口联调"))
        assertTrue(md.contains("- [ ] 补充单测"))
        assertTrue(md.contains("1. 第一步"))
        assertTrue(md.contains("2. 第二步"))
        assertTrue(md.contains("> 关键结论"))
        assertTrue(md.contains("```\nval x = 1\n```"))
        assertTrue(md.contains("| 模块 | 状态 |"))
        assertTrue(md.contains("![架构图](media/yx_arch.png)"))
        assertTrue(md.contains("![配图](https://img.example.com/pic.jpg)"))
    }

    @Test
    fun v0412_yinxiangPaginationShardAndRichFormatExtraction() {
        // 1. 分页列表解析：正确提取 total > 100 与 createdMs
        val pageJson = """
            {
              "status": {"code": 0, "msg": "ok"},
              "data": {
                "total": 245,
                "noteDetailList": [
                  {"noteGuid": "n-1", "noteTitle": "第一篇", "summary": "纯文本摘要", "created": 1700000000000}
                ]
              }
            }
        """.trimIndent()
        val page = com.davidzhu.wantnote.sync.YinxiangSyncService.parseSearchNotesPage(pageJson).getOrThrow()
        assertEquals(245, page.total)
        assertEquals(1, page.items.size)
        assertEquals(1700000000000L, page.items.first().createdMs)

        // 2. startTime / endTime 时间窗口请求体构造
        val payload = com.davidzhu.wantnote.sync.YinxiangSyncService.buildListNotesPayload(
            notebookGuid = "nb-100",
            startTimeMs = 1700000000000L,
            endTimeMs = 1710000000000L,
        )
        assertEquals("skill", payload.getString("source"))
        assertEquals("nb-100", payload.getString("notebookGuid"))
        assertEquals(1700000000000L, payload.getLong("startTime"))
        assertEquals(1710000000000L, payload.getLong("endTime"))

        // 3. Token Shard ID 解析
        assertEquals("s67", com.davidzhu.wantnote.sync.YinxiangSyncService.extractShardIdFromToken("S=s67:U=abc:E=123"))

        // 4. 转义 ENML、视觉大字号标题与外链图片本地化回调
        val escapedEnml = "&lt;en-note&gt;&lt;div style=&quot;font-size: 24px; font-weight: bold;&quot;&gt;章节标题&lt;/div&gt;&lt;p&gt;第一段&lt;/p&gt;&lt;img src=&quot;https://app.yinxiang.com/shard/s67/res/r1&quot; alt=&quot;配图&quot;/&gt;&lt;/en-note&gt;"
        val md = com.davidzhu.wantnote.sync.YinxiangSyncService.enmlToMarkdown(
            raw = escapedEnml,
            downloadRemoteImage = { url -> if (url.contains("/res/r1")) "media/yx_local_1.png" else null },
        )
        assertTrue(md.contains("## 章节标题"))
        assertTrue(md.contains("第一段"))
        assertTrue(md.contains("![配图](media/yx_local_1.png)"))
    }

    @Test
    fun v0414_yinxiangInlineImageOrderAndRichMarkdown() {
        val enml = """
            <en-note>
              <div><span style="font-size: 22px; font-weight: bold;">图文混排标题</span></div>
              <div>第一段包含<b>加粗</b>文字。</div>
              <div><en-media type="image/png" hash="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"/></div>
              <div>第二段在第一张图之后。</div>
              <div><en-media type="image/jpeg" hash="unmatched_hash_fallback"/></div>
              <div>第三段在第二张图之后。</div>
              <ul>
                <li><div><en-todo checked="true"/>已完成项</div></li>
                <li><div>普通列表项</div></li>
              </ul>
            </en-note>
        """.trimIndent()
        val md = com.davidzhu.wantnote.sync.YinxiangSyncService.enmlToMarkdown(
            raw = enml,
            resourceMap = mapOf("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" to "media/img1.png"),
            orderedResourceImages = listOf("图一" to "media/img1.png", "图二" to "media/img2.jpg"),
        )
        assertTrue(md.contains("## 图文混排标题"))
        assertTrue(md.contains("**加粗**"))
        assertTrue(md.contains("- [x] 已完成项"))
        assertFalse(md.contains("- - [x]"))
        val p1 = md.indexOf("第一段")
        val i1 = md.indexOf("media/img1.png")
        val p2 = md.indexOf("第二段")
        val i2 = md.indexOf("media/img2.jpg")
        val p3 = md.indexOf("第三段")
        assertTrue("图片应保持在原有段落之间，而不是堆在文末: $md", p1 in 0 until i1 && i1 < p2 && p2 < i2 && i2 < p3)

        // JSONArray 16字节 bodyHash 解析
        val jsonObj = org.json.JSONObject("""{"bodyHash":[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15]}""")
        assertEquals("000102030405060708090a0b0c0d0e0f", com.davidzhu.wantnote.sync.YinxiangSyncService.extractHashFromJson(jsonObj, "bodyHash"))
    }

    @Test
    fun v0415_yinxiang_edamThriftRoundTrip_andYimuNoteMcpParsingAndBridgePool() {
        // 1. 印象笔记 EDAM Thrift getNoteContent 请求编码与 REPLY 解码验证
        val reqBytes = com.davidzhu.wantnote.sync.YinxiangSyncService.encodeThriftGetNoteContent(
            authToken = "S=s42:U=12345:E=abc",
            noteGuid = "guid-note-001",
            seqId = 7,
        )
        assertTrue(reqBytes.isNotEmpty())
        val reqStr = String(reqBytes, Charsets.UTF_8)
        assertTrue(reqStr.contains("getNoteContent"))
        assertTrue(reqStr.contains("guid-note-001"))

        val sampleEnml = "<?xml version=\"1.0\"?><en-note><h1>主标题</h1><div>段落一</div><en-media hash=\"0123456789abcdef0123456789abcdef\" type=\"image/png\"/><div>段落二</div></en-note>"
        val replyBaos = java.io.ByteArrayOutputStream()
        val replyOut = java.io.DataOutputStream(replyBaos)
        replyOut.writeInt(-2147418112 or 2) // VERSION_1 | REPLY
        val mBytes = "getNoteContent".toByteArray(Charsets.UTF_8)
        replyOut.writeInt(mBytes.size)
        replyOut.write(mBytes)
        replyOut.writeInt(7)
        // field 0: string success
        val enmlBytes = sampleEnml.toByteArray(Charsets.UTF_8)
        replyOut.writeByte(11)
        replyOut.writeShort(0)
        replyOut.writeInt(enmlBytes.size)
        replyOut.write(enmlBytes)
        replyOut.writeByte(0) // STOP
        replyOut.flush()
        val decodedEnml = com.davidzhu.wantnote.sync.YinxiangSyncService.decodeThriftStringReply(replyBaos.toByteArray())
        assertEquals(sampleEnml, decodedEnml)

        // hexToBytes 16字节哈希转换
        val hash16 = com.davidzhu.wantnote.sync.YinxiangSyncService.hexToBytes("0123456789abcdef0123456789abcdef")
        assertTrue(hash16 != null)
        assertEquals(16, hash16!!.size)
        assertEquals(0x01.toByte(), hash16[0])
        assertEquals(0xef.toByte(), hash16[15])

        // 2. 一木笔记 JSON 配置片段解析 + Bearer 令牌解析
        val yimuJson = """
            {
              "mcpServers": {
                "yimu-note": {
                  "type": "streamable-http",
                  "url": "https://yimunote.com/mcp",
                  "headers": {
                    "Authorization": "Bearer yimu_test_token_9988"
                  }
                }
              }
            }
        """.trimIndent()
        val (ep, tok) = com.davidzhu.wantnote.sync.YimuNoteSyncService.parseEndpointAndToken("", yimuJson)
        assertEquals("https://yimunote.com/mcp", ep)
        assertEquals("yimu_test_token_9988", tok)

        val (ep2, tok2) = com.davidzhu.wantnote.sync.YimuNoteSyncService.parseEndpointAndToken(
            "",
            "Authorization: Bearer bare_tok_123",
        )
        assertEquals(com.davidzhu.wantnote.sync.YimuNoteConfig.DEFAULT_ENDPOINT, ep2)
        assertEquals("bare_tok_123", tok2)

        // 3. 一木笔记已加入桥接平台池且支持双向同步
        val yimuBridge = com.davidzhu.wantnote.sync.BridgePlatform.fromId("yimu_note")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.YIMU_NOTE, yimuBridge)
        assertTrue(yimuBridge!!.canPull)
        assertTrue(yimuBridge.canPush)
    }

    @Test
    fun v0416_yimuNoteToolRouting_andHuadaiApiAndBridgePool() {
        // 1. 一木笔记：当 note_get 排在前面时，列表工具绝不能误选 note_get，必须选择 note_recent / note_search
        val mockTools = linkedMapOf(
            "note_get" to com.davidzhu.wantnote.sync.YimuNoteSyncService.YimuMcpTool(
                name = "note_get",
                paramKeys = setOf("noteIds"),
                arrayParamKeys = setOf("noteIds"),
            ),
            "note_search" to com.davidzhu.wantnote.sync.YimuNoteSyncService.YimuMcpTool(
                name = "note_search",
                paramKeys = setOf("keyword", "tag", "folderId", "limit"),
            ),
            "note_recent" to com.davidzhu.wantnote.sync.YimuNoteSyncService.YimuMcpTool(
                name = "note_recent",
                paramKeys = setOf("days", "limit"),
            ),
        )
        assertEquals("note_recent", com.davidzhu.wantnote.sync.YimuNoteSyncService.pickNoteListTool(mockTools, hasFilter = false)?.name)
        assertEquals("note_search", com.davidzhu.wantnote.sync.YimuNoteSyncService.pickNoteListTool(mockTools, hasFilter = true)?.name)
        assertEquals("note_get", com.davidzhu.wantnote.sync.YimuNoteSyncService.pickNoteReadTool(mockTools)?.name)

        // 2. 话袋：Quill Delta JSON 转 Markdown 与 upload-block 载荷构造
        val deltaJson = """[{"insert":"标题行"},{"insert":"\n","attributes":{"header":2}},{"insert":"粗体","attributes":{"bold":true}},{"insert":"正文\n"},{"insert":{"image":"https://cdn.example.com/a.png"}}]"""
        val md = com.davidzhu.wantnote.sync.HuadaiSyncService.quillDeltaOrTextToMarkdown(deltaJson)
        assertTrue(md.contains("## 标题行"))
        assertTrue(md.contains("**粗体**正文"))
        assertTrue(md.contains("![图片](https://cdn.example.com/a.png)"))

        val uploadObj = com.davidzhu.wantnote.sync.HuadaiSyncService.buildUploadBlockPayload(
            title = "测试笔记",
            bodyMarkdown = "内容正文",
            folderId = "12",
            createTimeSec = 1793145600L,
        )
        assertEquals(1, uploadObj.getInt("type"))
        assertEquals(12L, uploadObj.getLong("folder_id"))
        assertEquals(1793145600L, uploadObj.getLong("create_time"))

        // 3. 话袋已加入桥接平台池且支持双向同步
        val hdBridge = com.davidzhu.wantnote.sync.BridgePlatform.fromId("huadai")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.HUADAI, hdBridge)
        assertTrue(hdBridge!!.canPull)
        assertTrue(hdBridge.canPush)
    }

    @Test
    fun v0435_flowUsCreatePageBodyWrapper_andMemosSync() {
        // 1. FlowUs flowus_create_page 使用顶层 required=[body] 对象包裹 parent 与 properties
        val createSchema = org.json.JSONObject(
            """{
              "type": "object",
              "required": ["body"],
              "properties": {
                "body": {
                  "type": "object",
                  "required": ["parent", "properties"],
                  "properties": {
                    "parent": {
                      "type": "object",
                      "properties": { "page_id": { "type": "string" } }
                    },
                    "properties": { "type": "object" }
                  }
                }
              }
            }"""
        )
        val createTool = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_create_page",
            description = "",
            propertyKeys = setOf("body"),
            requiredKeys = setOf("body"),
            inputSchema = createSchema,
        )
        val createArgs = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = createTool,
            targetPageId = null,
            parentSpaceId = "parent-uuid-001",
            title = "领导力就是调动身边资源",
            markdown = "正文第一段",
            isUpdate = false,
            includeContent = false,
        )
        val bodyObj = createArgs.getJSONObject("body")
        assertEquals("parent-uuid-001", bodyObj.getJSONObject("parent").getString("page_id"))
        val titleArr = bodyObj.getJSONObject("properties").getJSONObject("title").getJSONArray("title")
        assertEquals("领导力就是调动身边资源", titleArr.getJSONObject(0).getJSONObject("text").getString("content"))
        assertFalse(bodyObj.has("children"))

        // 2. FlowUs flowus_create_page 匿名 body: {type: "object"} 也应兜底填充 parent + properties
        val opaqueCreateTool = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_create_page",
            description = "",
            propertyKeys = setOf("body"),
            requiredKeys = setOf("body"),
            inputSchema = org.json.JSONObject("""{"type":"object","required":["body"],"properties":{"body":{"type":"object"}}}"""),
        )
        val opaqueArgs = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = opaqueCreateTool,
            targetPageId = null,
            parentSpaceId = "parent-uuid-002",
            title = "匿名 Body 子页",
            markdown = "正文",
            isUpdate = false,
            includeContent = false,
        )
        assertEquals("parent-uuid-002", opaqueArgs.getJSONObject("body").getJSONObject("parent").getString("page_id"))
        assertTrue(opaqueArgs.getJSONObject("body").has("properties"))

        // 3. FlowUs flowus_append_block_children 保持顶层 block_id + body.children
        val appendTool = com.davidzhu.wantnote.sync.FlowUsSyncService.FlowUsMcpTool(
            name = "flowus_append_block_children",
            description = "",
            propertyKeys = setOf("block_id", "body"),
            requiredKeys = setOf("block_id", "body"),
            inputSchema = org.json.JSONObject("""{"type":"object","required":["block_id","body"],"properties":{"block_id":{"type":"string"},"body":{"type":"object","properties":{"children":{"type":"array"}}}}}"""),
        )
        val appendArgs = com.davidzhu.wantnote.sync.FlowUsSyncService.buildWriteArguments(
            tool = appendTool,
            targetPageId = "child-uuid-999",
            parentSpaceId = "parent-uuid-001",
            title = "标题",
            markdown = "第一行\n第二行",
            isUpdate = true,
            includeContent = true,
        )
        assertEquals("child-uuid-999", appendArgs.getString("block_id"))
        assertEquals(2, appendArgs.getJSONObject("body").getJSONArray("children").length())

        // 4. Memos 服务基础解析与桥接平台注册
        assertEquals("https://memos.example.com", com.davidzhu.wantnote.sync.MemosSyncService.normalizeServerUrl("memos.example.com/api/v1/memos/"))
        val formatted = com.davidzhu.wantnote.sync.MemosSyncService.formatNoteForMemos(
            title = "周会复盘",
            markdown = "整理下周重点任务",
            targetTagSpace = "work",
        )
        assertTrue(formatted.contains("# 周会复盘"))
        assertTrue(formatted.contains("#work"))
        val (parsedMemos, nextToken) = com.davidzhu.wantnote.sync.MemosSyncService.parseMemosListResponse(
            """{"memos":[{"name":"memos/42","content":"# 周会复盘\n整理重点 #work","visibility":"PRIVATE","tags":["work"]}],"nextPageToken":"tok_2"}""",
            "https://memos.example.com",
        )
        assertEquals(1, parsedMemos.size)
        assertEquals("memos/42", parsedMemos.first().id)
        assertEquals("tok_2", nextToken)
        assertTrue(parsedMemos.first().tags.contains("work"))

        val memosBridge = com.davidzhu.wantnote.sync.BridgePlatform.fromId("memos")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.MEMOS, memosBridge)
        assertTrue(memosBridge!!.canPull)
        assertTrue(memosBridge.canPush)
    }

    @Test
    fun v0436_edgeEverMcpAndFlowUsImageBlocks() {
        // 1. EdgeEver MCP 配置 JSON 一键解析（标准 mcpServers 格式）
        val sampleJson = """{
          "mcpServers": {
            "edgeever": {
              "url": "https://edgeever.example.workers.dev/mcp",
              "headers": {
                "Authorization": "Bearer test_secret_token_123"
              }
            }
          }
        }"""
        val parsed = com.davidzhu.wantnote.sync.EdgeEverSyncService.parseMcpConfigJson(sampleJson)
        assertTrue(parsed != null)
        assertEquals("https://edgeever.example.workers.dev/mcp", parsed!!.first)
        assertEquals("test_secret_token_123", parsed.second)
        assertEquals(
            "https://edgeever.example.workers.dev/mcp",
            com.davidzhu.wantnote.sync.EdgeEverSyncService.normalizeEndpoint("edgeever.example.workers.dev"),
        )

        // 2. EdgeEver 笔记本与笔记响应解析 + 桥接平台池注册
        val nbs = com.davidzhu.wantnote.sync.EdgeEverSyncService.parseNotebooksResponse(
            org.json.JSONObject("""{"notebooks":[{"id":"nb_1","name":"收件箱"},{"id":"nb_2","name":"读书笔记"}]}"""),
        )
        assertEquals(2, nbs.size)
        assertEquals("nb_1", nbs.first().id)

        val (memos, hasMore) = com.davidzhu.wantnote.sync.EdgeEverSyncService.parseMemosResponse(
            org.json.JSONObject("""{"memos":[{"id":"m_1","title":"测试标题","contentMarkdown":"正文内容","notebookId":"nb_1","tags":["AI"]}],"hasMore":false}"""),
        )
        assertEquals(1, memos.size)
        assertFalse(hasMore)
        assertEquals("m_1", memos.first().id)
        assertEquals("正文内容", memos.first().contentMarkdown)

        val eeBridge = com.davidzhu.wantnote.sync.BridgePlatform.fromId("edgeever")
        assertEquals(com.davidzhu.wantnote.sync.BridgePlatform.EDGEEVER, eeBridge)
        assertTrue(eeBridge!!.canPull)
        assertTrue(eeBridge.canPush)

        // 3. FlowUs markdownToFlowUsBlocks 正确将图床图片转换为原生 image 块
        val mdWithImages = """
            导语文字 ![图床图1](https://img.example.com/a.png) 后续说明
            https://img.example.com/b.jpg
            <img src="https://img.example.com/c.webp" alt="c" />
        """.trimIndent()
        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks(mdWithImages)
        assertEquals(5, blocks.length())
        assertEquals("paragraph", blocks.getJSONObject(0).getString("type"))
        assertEquals("embed", blocks.getJSONObject(1).getString("type"))
        assertEquals("https://img.example.com/a.png", blocks.getJSONObject(1).getJSONObject("data").getString("url"))
        assertEquals("paragraph", blocks.getJSONObject(2).getString("type"))
        assertEquals("embed", blocks.getJSONObject(3).getString("type"))
        assertEquals("https://img.example.com/b.jpg", blocks.getJSONObject(3).getJSONObject("data").getString("url"))
        assertEquals("embed", blocks.getJSONObject(4).getString("type"))
        assertEquals("https://img.example.com/c.webp", blocks.getJSONObject(4).getJSONObject("data").getString("url"))
    }

    @Test
    fun v0437_flowUsRichTextAndFullBlockFormatting() {
        // 1. 行内富文本解析：加粗、斜体、行内代码、删除线、超链接
        val rt = com.davidzhu.wantnote.sync.FlowUsSyncService.buildRichTextArray(
            "普通 **加粗** *斜体* `code` ~~删除~~ [官网](https://flowus.cn)",
        )
        assertTrue(rt.length() >= 6)
        var foundBold = false
        var foundItalic = false
        var foundCode = false
        var foundStrike = false
        var foundLink = false
        for (i in 0 until rt.length()) {
            val item = rt.getJSONObject(i)
            val txt = item.getJSONObject("text")
            val content = txt.getString("content")
            val ann = item.optJSONObject("annotations")
            if (content == "加粗" && ann?.optBoolean("bold") == true) foundBold = true
            if (content == "斜体" && ann?.optBoolean("italic") == true) foundItalic = true
            if (content == "code" && ann?.optBoolean("code") == true) foundCode = true
            if (content == "删除" && ann?.optBoolean("strikethrough") == true) foundStrike = true
            if (content == "官网" && txt.optJSONObject("link")?.optString("url") == "https://flowus.cn") foundLink = true
        }
        assertTrue(foundBold)
        assertTrue(foundItalic)
        assertTrue(foundCode)
        assertTrue(foundStrike)
        assertTrue(foundLink)

        // 2. 完整块级解析：标题、有序列表、无序列表、待办、引用、围栏代码块、分隔线、带链接图片
        val fullMd = """
            ## 二级标题
            1. 第一项 **重点**
            - 无序项
            - [x] 已完成任务
            > 引用一段话
            ```kotlin
            println("hello")
            ```
            ---
            [![封面](https://img.example.com/cover.png)](https://example.com)
        """.trimIndent()
        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks(fullMd)
        val types = List(blocks.length()) { blocks.getJSONObject(it).getString("type") }
        assertEquals(
            listOf("heading_2", "numbered_list_item", "bulleted_list_item", "to_do", "quote", "code", "divider", "embed"),
            types,
        )
        assertEquals("kotlin", blocks.getJSONObject(5).getJSONObject("data").getString("language"))
        assertEquals(
            "https://img.example.com/cover.png",
            blocks.getJSONObject(7).getJSONObject("data").getString("url"),
        )
    }

    @Test
    fun v0438_flowUsBlocksIncludeObjectAndFullAnnotations() {
        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks(
            "## 标题\n包含 **重点** 的段落\n![](https://img.example.com/pic.png)",
        )
        assertEquals(3, blocks.length())
        for (i in 0 until blocks.length()) {
            assertEquals("block", blocks.getJSONObject(i).getString("object"))
            assertTrue(blocks.getJSONObject(i).has("data"))
        }
        val rt = blocks.getJSONObject(1).getJSONObject("data").getJSONArray("rich_text")
        val boldItem = rt.getJSONObject(1)
        val ann = boldItem.getJSONObject("annotations")
        assertTrue(ann.getBoolean("bold"))
        assertFalse(ann.getBoolean("italic"))
        assertFalse(ann.getBoolean("strikethrough"))
        assertFalse(ann.getBoolean("underline"))
        assertFalse(ann.getBoolean("code"))
        assertEquals("default", ann.getString("color"))
    }

    @Test
    fun v0439_linkoMcpAndBridgeSupport() {
        assertEquals("https://mcp.linko.study/mcp", com.davidzhu.wantnote.sync.LinkoSyncService.normalizeEndpoint("https://mcp.linko.study"))
        assertEquals("https://mcp.linko.study/mcp", com.davidzhu.wantnote.sync.LinkoSyncService.normalizeEndpoint(""))
        val json = """
            {
              "mcpServers": {
                "linko": {
                  "url": "https://mcp.linko.study/mcp",
                  "headers": { "Authorization": "Bearer linko_tok_123" }
                }
              }
            }
        """.trimIndent()
        val parsed = com.davidzhu.wantnote.sync.LinkoSyncService.parseMcpConfigJson(json)
        assertTrue(parsed != null)
        assertEquals("https://mcp.linko.study/mcp", parsed!!.first)
        assertEquals("linko_tok_123", parsed.second)

        val spacesPayload = org.json.JSONObject("""{"topics":["Reading","AI"],"tags":["#work","swift"]}""")
        val spaces = com.davidzhu.wantnote.sync.LinkoSyncService.parseSpacesFromPayload(spacesPayload)
        assertEquals(4, spaces.size)
        assertTrue(spaces.any { it.id == "topic:Reading" && it.kind == "topic" })
        assertTrue(spaces.any { it.id == "tag:work" && it.kind == "tag" })

        val noteTool = com.davidzhu.wantnote.sync.LinkoMcpTool(
            name = "create_note",
            propertyKeys = setOf("title", "content", "tags", "topic"),
            requiredKeys = setOf("title", "content"),
        )
        val args = com.davidzhu.wantnote.sync.LinkoSyncService.buildNoteWriteArgs(
            tool = noteTool,
            noteId = null,
            title = "测试笔记",
            markdown = "正文内容",
            tags = listOf("阅读"),
            topic = "AI",
        )
        assertEquals("测试笔记", args.getString("title"))
        assertEquals("正文内容", args.getString("content"))
        assertEquals("AI", args.getString("topic"))
        assertEquals(1, args.getJSONArray("tags").length())

        assertTrue(com.davidzhu.wantnote.sync.BridgePlatform.entries.any { it.id == "linko" && it.canPull && it.canPush })
    }

    @Test
    fun v0439_flowUsDetectsRestErrorsAndEmptyAppendResponses() {
        val errPayload = org.json.JSONObject("""{"object":"error","status":400,"code":"validation_error","message":"请求参数验证失败"}""")
        val errMsg = com.davidzhu.wantnote.sync.FlowUsSyncService.extractErrorMessageFromPayload(errPayload)
        assertTrue(errMsg != null)
        assertTrue(errMsg!!.contains("validation_error"))
        assertFalse(com.davidzhu.wantnote.sync.FlowUsSyncService.isAppendResponseNonEmpty(errPayload))

        val emptyResults = org.json.JSONObject("""{"object":"list","results":[]}""")
        assertFalse(com.davidzhu.wantnote.sync.FlowUsSyncService.isAppendResponseNonEmpty(emptyResults))

        val nonEmptyResults = org.json.JSONObject("""{"object":"list","results":[{"id":"blk-1","type":"paragraph"}]}""")
        assertTrue(com.davidzhu.wantnote.sync.FlowUsSyncService.isAppendResponseNonEmpty(nonEmptyResults))

        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks(
            "普通段落",
            forceUseDataKey = true,
            forceIncludeObject = false,
        )
        assertEquals(1, blocks.length())
        val b0 = blocks.getJSONObject(0)
        assertFalse(b0.has("object"))
        assertEquals("default", b0.getJSONObject("data").getString("text_color"))
        assertEquals("default", b0.getJSONObject("data").getString("background_color"))
    }

    @Test
    fun v0440_flowUsEmbedImageAndRoundTrip() {
        val md = "说明段落\n![示例](https://cdn.example.com/photo.png)"
        val blocks = com.davidzhu.wantnote.sync.FlowUsSyncService.markdownToFlowUsBlocks(
            md,
            forceUseDataKey = true,
            forceIncludeObject = false,
        )
        assertEquals(2, blocks.length())
        val imgBlock = blocks.getJSONObject(1)
        assertEquals("embed", imgBlock.getString("type"))
        assertEquals("https://cdn.example.com/photo.png", imgBlock.getJSONObject("data").getString("url"))

        val roundTrip = com.davidzhu.wantnote.sync.FlowUsSyncService.blocksPayloadToMarkdown(
            org.json.JSONObject().put("results", blocks),
        )
        assertTrue(roundTrip.contains("说明段落"))
        assertTrue(roundTrip.contains("![](https://cdn.example.com/photo.png)"))
    }

    @Test
    fun v0441_edgeEverNullDeletedAtAndLinkoSpacesAndOrderMerge() {
        // 1. EdgeEver: JSON null deletedAt must NOT be treated as deleted
        val eePayload = org.json.JSONObject(
            """{"memos":[{"id":"m1","title":"第一条","content":"正文内容","deletedAt":null,"tags":["阅读"]},{"id":"m2","title":"已删","content":"x","deletedAt":"2026-12-01T00:00:00Z"}],"hasMore":false}""",
        )
        val (memos, hasMore) = com.davidzhu.wantnote.sync.EdgeEverSyncService.parseMemosResponse(eePayload)
        assertFalse(hasMore)
        assertEquals(2, memos.size)
        assertFalse(memos[0].deleted)
        assertTrue(memos[1].deleted)

        // 2. Linko: Markdown / nested payload topic & tag extraction
        val linkoMd = org.json.JSONObject().put(
            "text",
            "## Topics\n- 产品思考 (12)\n- AI 研究\n\n## Tags\n- #复盘\n- 效率工具",
        )
        val spaces = com.davidzhu.wantnote.sync.LinkoSyncService.parseSpacesFromPayload(linkoMd)
        assertTrue(spaces.any { it.kind == "topic" && it.name == "产品思考" })
        assertTrue(spaces.any { it.kind == "topic" && it.name == "AI 研究" })
        assertTrue(spaces.any { it.kind == "tag" && it.name == "复盘" })
        assertTrue(spaces.any { it.kind == "tag" && it.name == "效率工具" })

        // 3. EcosystemPlatformOrderStore.mergeOrder
        val merged = com.davidzhu.wantnote.sync.EcosystemPlatformOrderStore.mergeOrder(
            saved = listOf("LINKO", "UNKNOWN_OLD", "DINOX"),
            defaults = listOf("DINOX", "YUQUE", "LINKO", "EDGEEVER"),
        )
        assertEquals(listOf("LINKO", "DINOX", "YUQUE", "EDGEEVER"), merged)
    }

    @Test
    fun v0442_settingsColorIconsCoverAllEntriesAndSections() {
        val entries = com.davidzhu.wantnote.ui.settings.SettingsEntries
        assertTrue(entries.size >= 14)
        entries.forEach { entry ->
            val spec = com.davidzhu.wantnote.ui.settings.SettingsIcons.forRoute(entry.route)
            assertTrue("Missing dedicated icon for ${entry.route}", spec != com.davidzhu.wantnote.ui.settings.SettingsIcons.DefaultSetting)
        }
        assertEquals("theme", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("主题"))
        assertEquals("daynight", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("日夜"))
        assertEquals("storage", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("数据存储"))
        assertEquals("font", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("界面字体"))
        assertEquals("fontsize", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("字体大小"))
        assertEquals("toolbar", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("工具栏排序"))
        assertEquals("webdav", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("WebDAV"))
        assertEquals("ocr", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("选择 OCR 方案"))
        assertEquals("stt", com.davidzhu.wantnote.ui.settings.SettingsIcons.resolveSectionIconKey("转录服务提供商"))
    }
}
