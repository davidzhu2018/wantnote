package com.davidzhu.wantnote

import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenConfig
import com.davidzhu.wantnote.ai.ImageGenProviderPreset
import com.davidzhu.wantnote.ai.ImageGenProviderProfile
import com.davidzhu.wantnote.ai.ImageGenService
import com.davidzhu.wantnote.ai.ImageGenStylePreset
import com.davidzhu.wantnote.ui.editor.EditorToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.37.2 单元测试：AI 生图多厂商配置、默认提示词、请求构建、响应解析及工具栏 AI_IMAGE 注册。
 */
class V025FeaturesTest {

    @Test
    fun `image gen config round-trips multiple providers and preserves default prompt`() {
        val cfg = ImageGenConfig(
            activeProvider = ImageGenProviderPreset.DOUBAO,
            defaultAspectRatio = ImageGenAspectRatio.LANDSCAPE_4_3,
        )
            .withProfile(ImageGenProviderPreset.SILICONFLOW, ImageGenProviderProfile(apiKey = "sf-key", model = "Qwen/Qwen-Image"))
            .withProfile(ImageGenProviderPreset.DOUBAO, ImageGenProviderProfile(apiKey = "ark-key"))
            .withProfile(ImageGenProviderPreset.QWEN, ImageGenProviderProfile(apiKey = "qwen-key"))

        val restored = ImageGenConfig.fromJson(cfg.toJson())
        assertEquals(ImageGenProviderPreset.DOUBAO, restored.activeProvider)
        assertEquals(ImageGenAspectRatio.LANDSCAPE_4_3, restored.defaultAspectRatio)
        assertEquals("sf-key", restored.resolvedApiKey(ImageGenProviderPreset.SILICONFLOW))
        assertEquals("Qwen/Qwen-Image", restored.resolvedModel(ImageGenProviderPreset.SILICONFLOW))
        assertEquals(ImageGenProviderPreset.DOUBAO.defaultModel, restored.resolvedModel(ImageGenProviderPreset.DOUBAO))
        assertEquals(3, restored.configuredProviders().size)
        assertTrue(restored.defaultPrompt.contains("日系半写实插画"))
        assertTrue(restored.defaultPrompt.contains("warm cozy lifestyle illustration"))
        assertTrue(ImageGenConfig.DISCLAIMER_TEXT.contains("免责声明"))
    }

    @Test
    fun `buildRequestPayload adapts image_size for siliconflow and size for openai compatible providers`() {
        val sf = ImageGenService.buildRequestPayload(
            provider = ImageGenProviderPreset.SILICONFLOW,
            model = "Kwai-Kolors/Kolors",
            prompt = "test",
            aspectRatio = ImageGenAspectRatio.PORTRAIT_3_4,
        )
        assertEquals("768x1024", sf.getString("image_size"))
        assertFalse(sf.has("size"))

        val doubao = ImageGenService.buildRequestPayload(
            provider = ImageGenProviderPreset.DOUBAO,
            model = "doubao-seedream-3-0-t2i-250415",
            prompt = "test",
            aspectRatio = ImageGenAspectRatio.SQUARE,
        )
        assertEquals("1024x1024", doubao.getString("size"))
        assertEquals(1, doubao.getInt("n"))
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
    fun `composePrompt merges default journal prompt and style presets`() {
        val journal = ImageGenService.composePrompt("今天在咖啡馆读完一本书", ImageGenStylePreset.DEFAULT_JOURNAL, ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT)
        assertTrue(journal.contains("温暖、治愈"))
        assertTrue(journal.contains("今天在咖啡馆读完一本书"))

        val raw = ImageGenService.composePrompt("a minimalist desk", ImageGenStylePreset.NONE, ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT)
        assertEquals("a minimalist desk", raw)
    }

    @Test
    fun `editor toolbar order includes AI_IMAGE and auto-appends it for legacy saved orders`() {
        assertTrue(EditorToolId.DEFAULT_ORDER.contains(EditorToolId.AI_IMAGE))
        val restored = EditorToolId.fromStorageList("gamepad,image,ocr")
        assertTrue(restored.contains(EditorToolId.AI_IMAGE))
    }
}
