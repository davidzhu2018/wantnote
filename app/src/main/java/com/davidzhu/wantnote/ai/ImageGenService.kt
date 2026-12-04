package com.davidzhu.wantnote.ai

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.37.2：AI 生图提供商预设（支持硅基流动、豆包、千问/通义万相、智谱 CogView、OpenAI 及自定义兼容接口）。
 */
enum class ImageGenProviderPreset(
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val defaultEndpoint: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val usesImageSizeField: Boolean = false,
) {
    SILICONFLOW(
        label = "硅基流动（默认）",
        shortLabel = "硅基流动",
        subtitle = "Kolors / Qwen-Image / Z-Image-Turbo / MOSS-Image，国内直连速度快",
        defaultEndpoint = "https://api.siliconflow.cn/v1/images/generations",
        defaultModel = "Kwai-Kolors/Kolors",
        suggestedModels = listOf(
            "Kwai-Kolors/Kolors",
            "Qwen/Qwen-Image",
            "Tongyi-MAI/Z-Image-Turbo",
            "OpenMOSS-Team/MOSS-Image",
        ),
        usesImageSizeField = true,
    ),
    DOUBAO(
        label = "豆包（火山方舟）",
        shortLabel = "豆包",
        subtitle = "Seedream 系列中文手账与插画质感出色",
        defaultEndpoint = "https://ark.cn-beijing.volces.com/api/v3/images/generations",
        defaultModel = "doubao-seedream-3-0-t2i-250415",
        suggestedModels = listOf(
            "doubao-seedream-3-0-t2i-250415",
            "doubao-seedream-4-0-250828",
            "doubao-seedream-4-5-251128",
        ),
    ),
    QWEN(
        label = "千问 / 通义万相",
        shortLabel = "千问",
        subtitle = "阿里云百炼 DashScope 兼容生图接口，中文理解精准",
        defaultEndpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/images/generations",
        defaultModel = "wanx2.1-t2i-turbo",
        suggestedModels = listOf(
            "wanx2.1-t2i-turbo",
            "wanx2.1-t2i-plus",
            "qwen-image",
            "qwen-image-plus",
        ),
    ),
    ZHIPU(
        label = "智谱 CogView",
        shortLabel = "智谱",
        subtitle = "CogView-3-Flash 免费额度友好，支持中文提示词",
        defaultEndpoint = "https://open.bigmodel.cn/api/paas/v4/images/generations",
        defaultModel = "cogview-3-flash",
        suggestedModels = listOf(
            "cogview-3-flash",
            "cogview-4",
            "cogview-3-plus",
        ),
    ),
    OPENAI(
        label = "OpenAI 图像生成",
        shortLabel = "OpenAI",
        subtitle = "GPT-Image-1 / DALL·E 3 通用高细节生图",
        defaultEndpoint = "https://api.openai.com/v1/images/generations",
        defaultModel = "gpt-image-1",
        suggestedModels = listOf("gpt-image-1", "dall-e-3"),
    ),
    CUSTOM(
        label = "自定义兼容接口",
        shortLabel = "自定义",
        subtitle = "任意支持 OpenAI /images/generations 协议的接口",
        defaultEndpoint = "",
        defaultModel = "",
        suggestedModels = emptyList(),
    );

    companion object {
        fun fromStorage(raw: String?): ImageGenProviderPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SILICONFLOW
    }
}

enum class ImageGenAspectRatio(
    val label: String,
    val sizeValue: String,
) {
    SQUARE("1:1 方形", "1024x1024"),
    PORTRAIT_3_4("3:4 竖版", "768x1024"),
    LANDSCAPE_4_3("4:3 横版", "1024x768"),
    PORTRAIT_9_16("9:16 竖屏", "720x1280"),
    LANDSCAPE_16_9("16:9 宽屏", "1280x720");

    companion object {
        fun fromStorage(raw: String?): ImageGenAspectRatio =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: PORTRAIT_3_4
    }
}

enum class CardIllustrationStyle(
    val label: String,
    val subtitle: String,
) {
    JAPANESE_COMIC(
        label = "日系漫画插图",
        subtitle = "温暖治愈的日系半写实生活手账插画",
    ),
    GENERAL(
        label = "通用风格",
        subtitle = "根据笔记内容提炼重点内容，再以重点内容生成插图",
    );

    companion object {
        fun fromStorage(raw: String?): CardIllustrationStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: JAPANESE_COMIC
    }
}

/**
 * 0.37.4：用户自定义插图风格（可配置名称、提示词、默认宽高比与附加风格关键词）。
 */
data class CustomIllustrationStyle(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String,
    val aspectRatio: ImageGenAspectRatio = ImageGenAspectRatio.PORTRAIT_3_4,
    val extraStyleTags: String = "",
)

enum class ImageGenStylePreset(
    val label: String,
    val styleInstruction: String,
) {
    JAPANESE_COMIC(
        label = "日系漫画插图",
        styleInstruction = "",
    ),
    GENERAL(
        label = "通用风格",
        styleInstruction = ImageGenConfig.DEFAULT_GENERAL_ILLUSTRATION_PROMPT,
    ),
    WATERCOLOR(
        label = "日系水彩",
        styleInstruction = "风格要求：日系清新水彩插画，柔和笔触与淡雅水彩晕染，轻微手绘水彩纸纹理，温暖自然光，画面干净治愈。",
    ),
    PHOTO_REAL(
        label = "写实胶片",
        styleInstruction = "风格要求：自然生活感写实摄影，柔和清晨或傍晚自然光，浅景深，温暖胶片色调，高细节真实质感。",
    ),
    FLAT_MINIMAL(
        label = "极简扁平",
        styleInstruction = "风格要求：现代杂志极简扁平矢量插画，构图利落，低饱和莫兰迪配色，高级留白感。",
    ),
    CHINESE_INK(
        label = "中国水墨",
        styleInstruction = "风格要求：新中式诗意水墨画风，柔和矿物设色与淡墨晕染，留白雅致，意境宁静。",
    ),
    CYBERPUNK(
        label = "赛博霓虹",
        styleInstruction = "风格要求：电影感赛博朋克插画，丰富霓虹光影反射，未来都市氛围，精细细节层次。",
    ),
    NONE(
        label = "仅用原始提示词",
        styleInstruction = "",
    );
}

data class ImageGenProviderProfile(
    val apiKey: String = "",
    val model: String = "",
    val customEndpoint: String = "",
    val verified: Boolean = false,
)

data class ImageGenConfig(
    val activeProvider: ImageGenProviderPreset = ImageGenProviderPreset.SILICONFLOW,
    val profiles: Map<ImageGenProviderPreset, ImageGenProviderProfile> = emptyMap(),
    val defaultPrompt: String = DEFAULT_ILLUSTRATION_PROMPT,
    val defaultAspectRatio: ImageGenAspectRatio = ImageGenAspectRatio.PORTRAIT_3_4,
    val defaultCardStyle: CardIllustrationStyle = CardIllustrationStyle.JAPANESE_COMIC,
    val customStyles: List<CustomIllustrationStyle> = emptyList(),
) {
    fun profileOf(provider: ImageGenProviderPreset = activeProvider): ImageGenProviderProfile =
        profiles[provider] ?: ImageGenProviderProfile()

    fun resolvedEndpoint(provider: ImageGenProviderPreset = activeProvider): String =
        profileOf(provider).customEndpoint.trim().ifBlank { provider.defaultEndpoint }

    fun resolvedModel(provider: ImageGenProviderPreset = activeProvider): String =
        profileOf(provider).model.trim().ifBlank { provider.defaultModel }

    fun resolvedApiKey(provider: ImageGenProviderPreset = activeProvider): String =
        profileOf(provider).apiKey.trim()

    fun isProviderConfigured(provider: ImageGenProviderPreset = activeProvider): Boolean =
        resolvedApiKey(provider).isNotBlank() &&
            resolvedEndpoint(provider).isNotBlank() &&
            resolvedModel(provider).isNotBlank()

    fun configuredProviders(): List<ImageGenProviderPreset> =
        ImageGenProviderPreset.entries.filter { isProviderConfigured(it) }

    fun isProviderVerified(provider: ImageGenProviderPreset = activeProvider): Boolean =
        isProviderConfigured(provider) && profileOf(provider).verified

    fun verifiedProviders(): List<ImageGenProviderPreset> =
        ImageGenProviderPreset.entries.filter { isProviderVerified(it) }

    fun availableModelsFor(provider: ImageGenProviderPreset): List<String> {
        val list = LinkedHashSet<String>()
        provider.suggestedModels.forEach { if (it.isNotBlank()) list += it }
        val customModel = profileOf(provider).model.trim()
        if (customModel.isNotBlank()) list += customModel
        if (list.isEmpty() && provider.defaultModel.isNotBlank()) list += provider.defaultModel
        return list.toList()
    }

    fun addOrUpdateCustomStyle(style: CustomIllustrationStyle): ImageGenConfig {
        val idx = customStyles.indexOfFirst { it.id == style.id }
        val updated = if (idx >= 0) {
            customStyles.toMutableList().apply { set(idx, style) }
        } else {
            customStyles + style
        }
        return copy(customStyles = updated)
    }

    fun removeCustomStyle(styleId: String): ImageGenConfig =
        copy(customStyles = customStyles.filterNot { it.id == styleId })

    fun withProfile(
        provider: ImageGenProviderPreset,
        profile: ImageGenProviderProfile,
    ): ImageGenConfig = copy(profiles = profiles + (provider to profile))

    fun toJson(): String = JSONObject().apply {
        put("activeProvider", activeProvider.name)
        put("defaultPrompt", defaultPrompt)
        put("defaultAspectRatio", defaultAspectRatio.name)
        put("defaultCardStyle", defaultCardStyle.name)
        val profObj = JSONObject()
        profiles.forEach { (preset, profile) ->
            profObj.put(
                preset.name,
                JSONObject().apply {
                    put("apiKey", profile.apiKey)
                    put("model", profile.model)
                    put("customEndpoint", profile.customEndpoint)
                    put("verified", profile.verified)
                },
            )
        }
        put("profiles", profObj)
        val stylesArr = JSONArray()
        customStyles.forEach { st ->
            stylesArr.put(
                JSONObject().apply {
                    put("id", st.id)
                    put("name", st.name)
                    put("prompt", st.prompt)
                    put("aspectRatio", st.aspectRatio.name)
                    put("extraStyleTags", st.extraStyleTags)
                },
            )
        }
        put("customStyles", stylesArr)
    }.toString()

    companion object {
        const val DEFAULT_GENERAL_ILLUSTRATION_PROMPT =
            "根据笔记内容提炼重点内容，然后以重点内容生成插图。"

        const val DISCLAIMER_TEXT =
            "免责声明：AI 图像生成服务由您自行选择的第三方模型提供商提供，相关 API Key 仅加密保存在本机设备中。生成内容受模型能力及第三方内容安全策略限制，可能存在文字拼写偏差、细节不准确或与预期不符的情况。请勿输入敏感隐私信息，使用与分享生成图片时请遵守当地法律法规及对应模型提供商的服务条款，并注意标注「AI 生成」标识。"

        const val DEFAULT_ILLUSTRATION_PROMPT = """请将输入的笔记内容转化为一幅温暖、治愈、具有生活感和信息叙事感的日系半写实插画。

整体风格：
日系治愈生活方式插画，融合韩系生活杂志插画、手账插画、轻二次元半写实、柔和数字厚涂与水彩质感。
人物和物体具有自然、柔和、精致的插画感，不要过度卡通，也不要接近真实摄影。

视觉关键词：
warm cozy lifestyle illustration,
Japanese lifestyle illustration,
Korean editorial illustration,
semi-realistic anime,
soft anime realism,
journaling aesthetic,
vision board aesthetic,
editorial illustration,
cozy everyday life,
warm hand-painted digital illustration,
soft watercolor texture,
subtle colored-pencil texture,
delicate linework,
soft gradients,
highly detailed,
rich storytelling details.

画面气质：
温暖、安静、松弛、治愈、有陪伴感、有生活气息。
像一本关于“个人生活、成长、思考和日常”的插画杂志页面。
画面不追求宏大场景，而强调日常生活中细小、真实、有温度的瞬间。

构图风格：
采用“中心视觉主体 + 四周信息叙事元素”的构图。
画面中有一个主要视觉焦点，其余内容围绕核心主题自然展开。
不同元素之间存在前后层次、大小变化和空间关系。
整体信息量丰富，但保持清晰、有秩序，不显拥挤。

根据输入笔记内容，自行提取其中最重要的：
人物、事件、地点、情绪、目标、习惯、物品、兴趣、工作、关系、时间、记忆、关键词。
将抽象的笔记内容转化为具体可见的生活场景、物件、便签、书籍、照片、植物、桌面用品、房间陈设、小型插画符号或环境细节。

不要机械地把所有笔记内容变成文字。
优先使用视觉隐喻和生活物件表达笔记内容。
只有最重要的少量关键词、标题或短句可以以手写便签、手账、卡片、书页的方式出现在画面里。

环境设计：
根据笔记内容自动选择最合适的生活场景，例如：
书房、卧室、客厅、咖啡店、窗边、工作桌、旅行途中、街道、公园、校园、工作空间等。
环境中加入适量绿植、书籍、纸张、便签、照片、杯子、灯具、文具等柔和生活化细节。
所有物件必须服务于笔记主题，不要随机堆砌。

色彩：
低饱和、温暖、柔和。
以奶油米色、暖木色、浅棕、柔粉、灰蓝、鼠尾草绿为主。
避免高饱和霓虹色。
整体色彩统一，类似高质量生活杂志插画。

光线：
柔和自然光，偏清晨或傍晚暖光。
窗外自然光进入室内，形成柔和侧光、逆光或局部光斑。
阴影细腻，不要强烈硬阴影。
具有轻微空气感和梦幻感，但保持真实生活氛围。

材质：
数字绘画与水彩、彩铅质感结合。
保留轻微纸张纹理和手绘感。
头发、织物、木材、纸张、植物等材质需要细腻但柔和。
不要塑料感，不要强烈 3D 渲染感。

人物风格：
如果笔记内容包含人物，则使用自然、清秀、柔和的半写实动漫人物。
比例接近真实人物，但面部略有插画化美化。
五官细腻，眼睛自然，不要夸张的大眼动漫风。
姿态自然，强调情绪和生活状态，而不是模特摆拍。

信息排版：
允许少量手写中文、checkbox、便签、照片、手账页、卡片等信息元素。
字体应像自然手写字或手账字体。
文字只是画面的辅助元素，不应成为大面积海报排版。
整体更像“生活记录插画”，而不是信息图。

细节密度：
高细节，但不是杂乱。
画面不同区域都可以发现与笔记有关的小彩蛋。
细节应该让用户产生“这就是我的生活被画出来了”的感觉。

最终效果：
像一页被精心绘制出来的个人生活手账，
既有插画审美，也包含大量来自笔记内容的个人化细节，
温暖、治愈、有故事感、可反复观看。"""

        fun fromJson(raw: String?): ImageGenConfig {
            if (raw.isNullOrBlank()) return ImageGenConfig()
            return runCatching {
                val o = JSONObject(raw)
                val active = ImageGenProviderPreset.fromStorage(o.optString("activeProvider"))
                val prompt = o.optString("defaultPrompt", DEFAULT_ILLUSTRATION_PROMPT)
                    .ifBlank { DEFAULT_ILLUSTRATION_PROMPT }
                val ratio = ImageGenAspectRatio.fromStorage(o.optString("defaultAspectRatio"))
                val cardStyle = CardIllustrationStyle.fromStorage(o.optString("defaultCardStyle"))
                val profilesObj = o.optJSONObject("profiles")
                val map = LinkedHashMap<ImageGenProviderPreset, ImageGenProviderProfile>()
                if (profilesObj != null) {
                    ImageGenProviderPreset.entries.forEach { preset ->
                        val pObj = profilesObj.optJSONObject(preset.name)
                        if (pObj != null) {
                            map[preset] = ImageGenProviderProfile(
                                apiKey = pObj.optString("apiKey"),
                                model = pObj.optString("model"),
                                customEndpoint = pObj.optString("customEndpoint"),
                                verified = pObj.optBoolean("verified", false),
                            )
                        }
                    }
                }
                val stylesArr = o.optJSONArray("customStyles")
                val parsedStyles = mutableListOf<CustomIllustrationStyle>()
                if (stylesArr != null) {
                    for (i in 0 until stylesArr.length()) {
                        val sObj = stylesArr.optJSONObject(i) ?: continue
                        val name = sObj.optString("name").trim()
                        if (name.isBlank()) continue
                        parsedStyles += CustomIllustrationStyle(
                            id = sObj.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = name,
                            prompt = sObj.optString("prompt"),
                            aspectRatio = ImageGenAspectRatio.fromStorage(sObj.optString("aspectRatio")),
                            extraStyleTags = sObj.optString("extraStyleTags"),
                        )
                    }
                }
                ImageGenConfig(
                    activeProvider = active,
                    profiles = map,
                    defaultPrompt = prompt,
                    defaultAspectRatio = ratio,
                    defaultCardStyle = cardStyle,
                    customStyles = parsedStyles,
                )
            }.getOrDefault(ImageGenConfig())
        }
    }
}

object ImageGenSettingsStore {
    private const val PREFS_NAME = "wantnote_image_gen_settings"
    private const val KEY_CONFIG_ENC = "image_gen_config_enc"
    private const val KEY_CONFIG_FALLBACK = "image_gen_config_json"
    private const val KEYSTORE_ALIAS = "wantnote_image_gen_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(ImageGenConfig())

    fun observe(context: Context): StateFlow<ImageGenConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): ImageGenConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun save(context: Context, config: ImageGenConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = config.toJson()
        val encrypted = runCatching { encryptWithKeystore(json) }.getOrNull()
        if (encrypted != null) {
            prefs.edit().putString(KEY_CONFIG_ENC, encrypted).remove(KEY_CONFIG_FALLBACK).apply()
        } else {
            prefs.edit().putString(KEY_CONFIG_FALLBACK, json).apply()
        }
        loaded = true
        _state.value = config
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enc = prefs.getString(KEY_CONFIG_ENC, null)
            val raw = if (!enc.isNullOrBlank()) {
                runCatching { decryptWithKeystore(enc) }.getOrNull()
            } else {
                prefs.getString(KEY_CONFIG_FALLBACK, null)
            }
            _state.value = ImageGenConfig.fromJson(raw)
            loaded = true
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun encryptWithKeystore(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptWithKeystore(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherBytes = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}

data class GeneratedImageResult(
    val bytes: ByteArray,
    val bitmap: Bitmap,
    val extension: String,
    val finalPrompt: String,
    val providerLabel: String,
    val model: String,
)

object ImageGenService {
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 组合最终提示词（纯函数，便于单元测试）。
     */
    fun composePrompt(
        userContent: String,
        style: ImageGenStylePreset,
        defaultIllustrationPrompt: String,
    ): String {
        val content = userContent.trim().take(2400)
        return when (style) {
            ImageGenStylePreset.JAPANESE_COMIC -> {
                val base = defaultIllustrationPrompt.trim().ifBlank { ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT }
                if (content.isBlank()) base else "$base\n\n【笔记文字内容】：\n$content"
            }
            ImageGenStylePreset.GENERAL -> {
                val base = ImageGenConfig.DEFAULT_GENERAL_ILLUSTRATION_PROMPT
                if (content.isBlank()) base else "$base\n\n【笔记文字内容】：\n$content"
            }
            ImageGenStylePreset.NONE -> content
            else -> {
                if (content.isBlank()) style.styleInstruction else "${style.styleInstruction}\n\n【笔记文字内容】：\n$content"
            }
        }
    }

    /**
     * 构建各厂商兼容的生图请求体（纯函数，便于单元测试）。
     */
    /**
     * 组合用户自定义风格提示词（始终附带笔记文字内容）。
     */
    fun composePromptForCustomStyle(
        userContent: String,
        customStyle: CustomIllustrationStyle,
    ): String {
        val content = userContent.trim().take(2400)
        val header = buildString {
            val p = customStyle.prompt.trim()
            val tags = customStyle.extraStyleTags.trim()
            if (p.isNotBlank()) append(p)
            if (tags.isNotBlank()) {
                if (isNotEmpty()) append("\n")
                append("附加风格要求：").append(tags)
            }
        }
        return when {
            header.isBlank() -> content
            content.isBlank() -> header
            else -> "$header\n\n【笔记文字内容】：\n$content"
        }
    }

    fun buildRequestPayload(
        provider: ImageGenProviderPreset,
        model: String,
        prompt: String,
        aspectRatio: ImageGenAspectRatio,
    ): JSONObject = JSONObject().apply {
        put("model", model)
        put("prompt", prompt)
        if (provider.usesImageSizeField) {
            val sizeStr = if (model.contains("Qwen-Image", ignoreCase = true)) {
                when (aspectRatio) {
                    ImageGenAspectRatio.SQUARE -> "1328x1328"
                    ImageGenAspectRatio.PORTRAIT_3_4 -> "1140x1472"
                    ImageGenAspectRatio.LANDSCAPE_4_3 -> "1472x1140"
                    ImageGenAspectRatio.PORTRAIT_9_16 -> "928x1664"
                    ImageGenAspectRatio.LANDSCAPE_16_9 -> "1664x928"
                }
            } else {
                aspectRatio.sizeValue
            }
            put("image_size", sizeStr)
            put("batch_size", 1)
        } else {
            put("size", aspectRatio.sizeValue)
            put("n", 1)
        }
    }

    /**
     * 从主流厂商生图 JSON 响应中提取图片 URL 或 Base64 数据（纯函数，便于单元测试）。
     * 返回 Pair(url?, b64Json?)。
     */
    fun extractImagePayload(rawJson: String): Pair<String?, String?> {
        val obj = JSONObject(rawJson)
        // 1. OpenAI / Doubao / Zhipu / Qwen compatible-mode: data[0].b64_json or data[0].url
        val dataArr = obj.optJSONArray("data")
        if (dataArr != null && dataArr.length() > 0) {
            val first = dataArr.optJSONObject(0)
            if (first != null) {
                val b64 = first.optString("b64_json").trim().takeIf { it.isNotBlank() }
                val url = first.optString("url").trim().takeIf { it.isNotBlank() }
                if (b64 != null || url != null) return url to b64
            }
        }
        // 2. SiliconFlow: images[0].url or images[0].b64_json
        val imagesArr = obj.optJSONArray("images")
        if (imagesArr != null && imagesArr.length() > 0) {
            val first = imagesArr.optJSONObject(0)
            if (first != null) {
                val b64 = first.optString("b64_json").trim().takeIf { it.isNotBlank() }
                val url = first.optString("url").trim().takeIf { it.isNotBlank() }
                if (b64 != null || url != null) return url to b64
            }
        }
        // 3. DashScope native style: output.results[0].url
        val resultsArr = obj.optJSONObject("output")?.optJSONArray("results")
        if (resultsArr != null && resultsArr.length() > 0) {
            val url = resultsArr.optJSONObject(0)?.optString("url")?.trim()?.takeIf { it.isNotBlank() }
            if (url != null) return url to null
        }
        return null to null
    }

    private fun friendlyHttpError(code: Int, body: String): String {
        val detail = runCatching {
            val o = JSONObject(body)
            o.optJSONObject("error")?.optString("message")
                ?.ifBlank { o.optString("message") }
                ?: o.optString("message")
        }.getOrDefault("").trim().take(160)
        val suffix = if (detail.isNotBlank()) "（$detail）" else ""
        return when (code) {
            401, 403 -> "API Key 无效、已过期或无生图模型权限$suffix"
            402 -> "账户余额不足，请前往模型提供商充值$suffix"
            429 -> "请求过于频繁或额度已达上限，请稍后重试$suffix"
            400, 422 -> "请求参数或提示词被模型拒绝（可能触发安全审核或模型名不匹配）$suffix"
            404 -> "接口地址或模型不存在，请检查生图模型设置$suffix"
            in 500..599 -> "生图服务暂时不可用（HTTP $code），请稍后重试$suffix"
            else -> "生图请求失败（HTTP $code）$suffix"
        }
    }

    suspend fun generate(
        context: Context,
        userContent: String,
        providerOverride: ImageGenProviderPreset? = null,
        modelOverride: String? = null,
        aspectRatio: ImageGenAspectRatio? = null,
        style: ImageGenStylePreset = ImageGenStylePreset.JAPANESE_COMIC,
        customStyleOverride: CustomIllustrationStyle? = null,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<GeneratedImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(0.08f, "正在读取生图配置…")
            val cfg = ImageGenSettingsStore.load(context)
            val provider = providerOverride ?: cfg.activeProvider
            val apiKey = cfg.resolvedApiKey(provider)
            val endpoint = cfg.resolvedEndpoint(provider)
            val model = modelOverride?.trim()?.ifBlank { null } ?: cfg.resolvedModel(provider)
            val ratio = aspectRatio ?: cfg.defaultAspectRatio

            if (apiKey.isBlank()) {
                error("请先在「设置 → AI 设置 → 图像生成模型设置」中填写 ${provider.shortLabel} 的 API Key")
            }
            if (endpoint.isBlank() || !endpoint.startsWith("http", ignoreCase = true)) {
                error("生图接口地址无效，请检查「图像生成模型设置」")
            }
            if (model.isBlank()) {
                error("未配置生图模型名称，请检查「图像生成模型设置」")
            }

            val finalPrompt = if (customStyleOverride != null) {
                composePromptForCustomStyle(userContent, customStyleOverride)
            } else {
                composePrompt(userContent, style, cfg.defaultPrompt)
            }
            if (finalPrompt.isBlank()) {
                error("提示词为空，请输入描述或选择包含内容的笔记")
            }

            onProgress(0.22f, "正在向 ${provider.shortLabel} 发送生图请求…")
            val payload = buildRequestPayload(provider, model, finalPrompt, ratio)
            val req = Request.Builder()
                .url(endpoint)
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            onProgress(0.45f, "AI 正在绘制插画，通常需要 8~25 秒…")
            val respBody = client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error(friendlyHttpError(resp.code, text))
                }
                text
            }

            onProgress(0.72f, "正在解析并获取生成的图片…")
            val (imageUrl, b64Json) = extractImagePayload(respBody)
            val (bytes, ext) = when {
                !b64Json.isNullOrBlank() -> {
                    val clean = b64Json.substringAfter("base64,", b64Json)
                    Base64.decode(clean, Base64.DEFAULT) to "png"
                }
                !imageUrl.isNullOrBlank() -> {
                    onProgress(0.84f, "正在下载生成的图片…")
                    val imgReq = Request.Builder().url(imageUrl).get().build()
                    client.newCall(imgReq).execute().use { imgResp ->
                        if (!imgResp.isSuccessful) {
                            error("图片下载失败（HTTP ${imgResp.code}）")
                        }
                        val data = imgResp.body?.bytes() ?: error("返回的图片数据为空")
                        val ct = imgResp.header("Content-Type").orEmpty().lowercase()
                        val extension = when {
                            ct.contains("jpeg") || ct.contains("jpg") -> "jpg"
                            ct.contains("webp") -> "webp"
                            else -> "png"
                        }
                        data to extension
                    }
                }
                else -> error("接口已响应，但未返回图片链接或 Base64 数据")
            }

            onProgress(0.95f, "正在解码图片预览…")
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: error("返回的数据无法解码为有效图片")

            onProgress(1.0f, "生成完成")
            GeneratedImageResult(
                bytes = bytes,
                bitmap = bmp,
                extension = ext,
                finalPrompt = finalPrompt,
                providerLabel = provider.shortLabel,
                model = model,
            )
        }
    }

    /**
     * 将生成的图片保存到系统相册（Pictures/WantNote）。
     */
    /**
     * 从生图接口地址推导 /models 探针地址（纯函数，便于单元测试）。
     */
    fun deriveModelsEndpoint(endpoint: String): String {
        val clean = endpoint.trim().trimEnd('/')
        return when {
            clean.endsWith("/images/generations") -> clean.removeSuffix("/images/generations") + "/models"
            clean.endsWith("/generations") -> clean.removeSuffix("/generations") + "/models"
            else -> "$clean/models"
        }
    }

    /**
     * 0.37.3：图像生成模型连通性测试（验证 API Key、接口可达性与鉴权有效性）。
     */
    suspend fun testConnectivity(
        config: ImageGenConfig,
        provider: ImageGenProviderPreset = config.activeProvider,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = config.resolvedApiKey(provider)
            val endpoint = config.resolvedEndpoint(provider)
            val model = config.resolvedModel(provider)
            require(apiKey.isNotBlank()) { "请先填写 ${provider.shortLabel} 的 API Key" }
            require(endpoint.startsWith("http://", true) || endpoint.startsWith("https://", true)) {
                "生图接口地址无效"
            }
            require(model.isNotBlank()) { "请填写生图模型名称" }

            val modelsUrl = deriveModelsEndpoint(endpoint)
            val req = Request.Builder()
                .url(modelsUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                when (resp.code) {
                    in 200..299 -> "${provider.shortLabel} 连通性验证通过（模型：$model）"
                    401, 403 -> error("API Key 无效、已过期或无生图权限（HTTP ${resp.code}）")
                    402 -> error("账户余额不足，请检查配额（HTTP 402）")
                    404, 405 -> {
                        // 部分厂商（如火山方舟、智谱、中转站）不提供 GET /models，向生图端点发送空提示词轻量探针校验鉴权
                        val probePayload = JSONObject().apply {
                            put("model", model)
                            put("prompt", "")
                        }
                        val probeReq = Request.Builder()
                            .url(endpoint)
                            .addHeader("Authorization", "Bearer $apiKey")
                            .addHeader("Content-Type", "application/json")
                            .post(probePayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        client.newCall(probeReq).execute().use { pr ->
                            val pBody = pr.body?.string().orEmpty()
                            when (pr.code) {
                                in 200..299 -> "${provider.shortLabel} 连通性验证通过（模型：$model）"
                                401, 403 -> error("API Key 无效或无访问权限（HTTP ${pr.code}）")
                                402 -> error("账户余额不足（HTTP 402）")
                                400, 422 -> "${provider.shortLabel} 连通性验证通过（鉴权有效，模型：$model）"
                                else -> error(friendlyHttpError(pr.code, pBody))
                            }
                        }
                    }
                    else -> error(friendlyHttpError(resp.code, resp.body?.string().orEmpty()))
                }
            }
        }
    }

    suspend fun saveToGallery(
        context: Context,
        bytes: ByteArray,
        extension: String = "png",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeExt = extension.lowercase().takeIf { it in setOf("png", "jpg", "jpeg", "webp") } ?: "png"
            val mime = when (safeExt) {
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                else -> "image/png"
            }
            val fileName = "WantNote_AI_$stamp.$safeExt"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/WantNote")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("无法创建相册图片条目")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: error("无法写入相册文件")
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Throwable) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                "Pictures/WantNote/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "WantNote",
                ).apply { mkdirs() }
                val target = File(dir, fileName)
                FileOutputStream(target).use { it.write(bytes) }
                target.absolutePath
            }
        }
    }
}
