package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.audio.AudioPcmDecoder
import com.davidzhu.wantnote.audio.AudioRecorderManager
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.audio.SttConfig
import com.davidzhu.wantnote.audio.SttProviderType
import com.davidzhu.wantnote.data.BlockType
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteBlock
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteWithDetails
import com.davidzhu.wantnote.transfer.LocalFileImportService
import com.davidzhu.wantnote.transfer.MarkdownCodec
import com.davidzhu.wantnote.transfer.WebClipperService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V024FeaturesTest {

    @Test
    fun sttConfig_defaultsToAliyunNlsAndValidatesCredentials() {
        val defaultCfg = SttConfig()
        assertEquals(SttProviderType.ALIYUN_NLS, defaultCfg.provider)
        assertFalse(defaultCfg.isConfigured)

        val withAk = defaultCfg.copy(
            aliyunAppKey = "app-key-123",
            aliyunAccessKeyId = "ak-id",
            aliyunAccessKeySecret = "ak-secret",
        )
        assertTrue(withAk.isConfigured)

        val withManualToken = defaultCfg.copy(
            aliyunAppKey = "app-key-123",
            aliyunManualToken = "manual-token",
        )
        assertTrue(withManualToken.isConfigured)
    }

    @Test
    fun speechToTextService_detectsAudioAndBuildsAliyunCreateTokenUrl() {
        assertTrue(SpeechToTextService.isAudioPath("media/test.aac"))
        assertTrue(SpeechToTextService.isAudioPath("media/song.MP3"))
        assertTrue(SpeechToTextService.isAudioPath("media/voice.wav"))
        assertFalse(SpeechToTextService.isAudioPath("media/report.pdf"))

        assertEquals("aac", SpeechToTextService.aliyunFormatFor("rec.aac"))
        assertEquals("mp3", SpeechToTextService.aliyunFormatFor("demo.mp3"))
        assertEquals("wav", SpeechToTextService.aliyunFormatFor("clip.wav"))

        val url = SpeechToTextService.buildAliyunCreateTokenUrl(
            region = "cn-shanghai",
            accessKeyId = "LTAI_TEST",
            accessKeySecret = "SECRET_TEST",
            timestampUtc = "2026-11-30T08:00:00Z",
            nonce = "nonce-123",
        )
        assertTrue(url.startsWith("https://nls-meta.cn-shanghai.aliyuncs.com/?Signature="))
        assertTrue(url.contains("Action=CreateToken"))
        assertTrue(url.contains("AccessKeyId=LTAI_TEST"))
        assertTrue(url.contains("SignatureMethod=HMAC-SHA1"))
    }

    @Test
    fun localFileImport_embedsAttachmentDoubleLinkAndParsesAsFileBlock() {
        val pdfNote = LocalFileImportService.buildImportedFileNote("产品规划.pdf", "media/abc123.pdf")
        assertFalse(pdfNote.isAudio)
        assertEquals("产品规划", pdfNote.noteTitle)
        assertTrue(pdfNote.noteMarkdown.contains("[[file:media/abc123.pdf|产品规划.pdf]]"))

        val mp3Note = LocalFileImportService.buildImportedFileNote("会议纪要.mp3", "media/rec999.mp3")
        assertTrue(mp3Note.isAudio)
        assertTrue(mp3Note.noteMarkdown.contains("[[file:media/rec999.mp3|会议纪要.mp3]]"))

        val parsed = MarkdownCodec.parseMarkdown(
            pdfNote.noteMarkdown,
            fallbackTitle = "",
            resolveMedia = { it },
            consumeLeadingTitle = false,
        )
        val fileBlock = parsed.blocks.firstOrNull { it.type == BlockType.FILE }
        assertNotNull(fileBlock)
        assertEquals("media/abc123.pdf", fileBlock!!.mediaPath)
        assertEquals("产品规划.pdf", fileBlock.text)

        val appended = LocalFileImportService.appendTranscription(
            existingMarkdown = mp3Note.noteMarkdown,
            transcriptionText = "今天讨论了 0.24.0 发布计划。",
            providerLabel = "阿里云 NLS",
        )
        assertTrue(appended.contains("### 语音转录（阿里云 NLS）"))
        assertTrue(appended.contains("今天讨论了 0.24.0 发布计划。"))
    }

    @Test
    fun webClipper_extractsClipboardUrlsAndConvertsHtmlToMarkdown() {
        val clip = "推荐阅读这篇文章：https://example.com/articles/wantnote?id=42，非常有启发！"
        val urls = WebClipperService.extractUrls(clip)
        assertEquals(listOf("https://example.com/articles/wantnote?id=42"), urls)

        assertEquals("https://example.com/a", WebClipperService.normalizeUrl("example.com/a"))
        assertEquals("剪藏", WebClipperService.DEFAULT_CLIP_BOX_NAME)

        val html = """
            <html>
              <head><title>想记 0.24.0 设计文档</title></head>
              <body>
                <nav>导航栏忽略</nav>
                <article>
                  <h1>核心特性</h1>
                  <p>支持录音、语音转录与网页剪藏。</p>
                  <ul><li>阿里云 NLS 默认支持</li><li>剪藏默认存入剪藏卡片盒</li></ul>
                </article>
              </body>
            </html>
        """.trimIndent()
        val article = WebClipperService.parseHtmlToClippedArticle("https://example.com/design", html)
        assertEquals("想记 0.24.0 设计文档", article.title)
        assertTrue(article.markdown.contains("> 来源：[https://example.com/design](https://example.com/design)"))
        assertTrue(article.markdown.contains("# 核心特性"))
        assertTrue(article.markdown.contains("- 阿里云 NLS 默认支持"))
        assertFalse(article.markdown.contains("导航栏忽略"))
    }

    @Test
    fun audioPcmDecoder_buildsAndParsesWavResamplesAndChunks() {
        val pcm16kMono = ByteArray(32000) { (it % 127).toByte() } // 1s of 16kHz 16-bit mono
        val wavHeader = AudioPcmDecoder.buildWavHeader(pcm16kMono.size.toLong(), 16000, 1)
        assertEquals(44, wavHeader.size)
        val wavBytes = wavHeader + pcm16kMono

        val parsed = AudioPcmDecoder.parseWavPcmIfStandard(wavBytes)
        assertNotNull(parsed)
        assertEquals(16000, parsed!!.sampleRate)
        assertEquals(1, parsed.channels)
        assertEquals(pcm16kMono.size, parsed.pcm16.size)

        // Stereo 32kHz -> Mono 16kHz should shrink by 4x (2 channels * 2x sample rate)
        val stereo32k = ByteArray(64000)
        val converted = AudioPcmDecoder.convertTo16kMono(stereo32k, 32000, 2)
        assertEquals(16000, converted.size)

        // Chunking 120KB into 50KB chunks -> 3 chunks
        val chunks = AudioPcmDecoder.splitPcmChunks(ByteArray(120_000), maxChunkBytes = 50_000)
        assertEquals(3, chunks.size)
        assertEquals(50_000, chunks[0].size)
        assertEquals(50_000, chunks[1].size)
        assertEquals(20_000, chunks[2].size)
    }

    @Test
    fun webClipper_extractsWeChatJsContentAndDataSrcImages() {
        val wxHtml = """
            <html>
              <head><title></title></head>
              <body>
                <h1 class="rich_media_title" id="activity-name">微信公众号图文测试</h1>
                <div class="rich_media_content" id="js_content">
                  <div class="inner"><p>第一段正文。</p></div>
                  <p><img class="rich_pages wxw-img" data-src="https://mmbiz.qpic.cn/mmbiz_png/demo1/640?wx_fmt=png" alt="配图1" /></p>
                  <p><img data-src="https://mmbiz.qpic.cn/mmbiz_jpg/demo2/640?wx_fmt=jpeg" /></p>
                </div>
                <div id="footer">页脚</div>
              </body>
            </html>
        """.trimIndent()
        val saved = mutableListOf<String>()
        val article = WebClipperService.parseHtmlToClippedArticle(
            url = "https://mp.weixin.qq.com/s/test123",
            html = wxHtml,
            resolveImagePath = { imgUrl ->
                saved += imgUrl
                "media/wx_${saved.size}.png"
            },
        )
        assertEquals("微信公众号图文测试", article.title)
        assertEquals(2, article.imageCount)
        assertEquals(2, saved.size)
        assertTrue(article.markdown.contains("第一段正文。"))
        assertTrue(article.markdown.contains("![配图1](media/wx_1.png)"))
        assertTrue(article.markdown.contains("![图片](media/wx_2.png)"))
        assertFalse(article.markdown.contains("页脚"))
    }

    @Test
    fun audioRecorder_computesLiveSpectrumBarsInRange() {
        val pcm = ByteArray(1600) { idx -> if (idx % 2 == 0) 0 else 40 }
        val bars = AudioRecorderManager.computeSpectrumBars(pcm, pcm.size, 24)
        assertEquals(24, bars.size)
        assertTrue(bars.all { it in 0.12f..1.0f })
        assertTrue(bars.any { it > 0.2f })
    }

    @Test
    fun sttService_supportsFreeProvidersAndAliyunRegionFallback() {
        val sf = SttConfig(provider = SttProviderType.SILICONFLOW, siliconflowApiKey = "sk-test")
        assertTrue(sf.isConfigured)
        val groq = SttConfig(provider = SttProviderType.GROQ_WHISPER, groqApiKey = "gsk-test")
        assertTrue(groq.isConfigured)

        val regions = SpeechToTextService.candidateAliyunRegions("cn-beijing")
        assertEquals(listOf("cn-beijing", "cn-shanghai", "cn-shenzhen"), regions)
        assertTrue(SpeechToTextService.format40000010Message("FREE_TRIAL_EXPIRED").contains("一句话识别"))
    }

    @Test
    fun filterNotes_supportsImageAudioVideoDimensions() {
        fun makeItem(id: String, type: BlockType, mediaPath: String): NoteWithDetails {
            val note = Note(id = id, title = id, body = "", createdAt = 1L, updatedAt = 1L)
            val block = NoteBlock(id = "b-$id", noteId = id, sortOrder = 0, type = type.name, text = "", indent = 0, checked = false, mediaPath = mediaPath, fontSize = "")
            return NoteWithDetails(note = note, blocks = listOf(block), noteBox = null, tags = emptyList())
        }
        val items = listOf(
            makeItem("img", BlockType.IMAGE, "media/a.jpg"),
            makeItem("aud", BlockType.FILE, "media/b.wav"),
            makeItem("vid", BlockType.VIDEO, "media/c.mp4"),
            makeItem("txt", BlockType.PARAGRAPH, ""),
        )
        assertEquals(listOf("img"), NoteRepository.filterNotes(items, hasImageOnly = true).map { it.note.id })
        assertEquals(listOf("aud"), NoteRepository.filterNotes(items, hasAudioOnly = true).map { it.note.id })
        assertEquals(listOf("vid"), NoteRepository.filterNotes(items, hasVideoOnly = true).map { it.note.id })
    }
}
