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
}
