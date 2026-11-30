package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.transfer.WebClipperPlatformParsers
import com.davidzhu.wantnote.transfer.WebClipperService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
