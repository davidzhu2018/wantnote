package com.davidzhu.wantnote.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.davidzhu.wantnote.data.MediaStorage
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
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * 0.36.9：图片 OCR 识别方案预设（默认使用硅基流动 OCR 模型，支持追加多种主流视觉模型方案）。
 */
enum class OcrProviderPreset(
    val label: String,
    val subtitle: String,
    val defaultEndpoint: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
) {
    SILICONFLOW(
        label = "硅基流动（默认）",
        subtitle = "DeepSeek-OCR / Qwen2.5-VL，国内直连速度快",
        defaultEndpoint = "https://api.siliconflow.cn/v1/chat/completions",
        defaultModel = "deepseek-ai/DeepSeek-OCR",
        suggestedModels = listOf(
            "deepseek-ai/DeepSeek-OCR",
            "Qwen/Qwen2.5-VL-72B-Instruct",
            "Pro/Qwen/Qwen2.5-VL-7B-Instruct",
        ),
    ),
    DASHSCOPE(
        label = "阿里云通义千问 VL",
        subtitle = "DashScope 兼容接口，中文排版识别精准",
        defaultEndpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        defaultModel = "qwen-vl-ocr",
        suggestedModels = listOf("qwen-vl-ocr", "qwen-vl-max", "qwen-vl-plus"),
    ),
    ZHIPU(
        label = "智谱 GLM-4V",
        subtitle = "GLM-4V-Flash 免费额度友好，支持中英文图表",
        defaultEndpoint = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
        defaultModel = "glm-4v-flash",
        suggestedModels = listOf("glm-4v-flash", "glm-4v-plus"),
    ),
    OPENAI(
        label = "OpenAI Vision",
        subtitle = "GPT-4o / GPT-4o-mini 通用高精度 OCR",
        defaultEndpoint = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "gpt-4o"),
    ),
    GEMINI(
        label = "Google Gemini Vision",
        subtitle = "Gemini 2.5 Flash 多语种与公式识别",
        defaultEndpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        defaultModel = "gemini-2.5-flash",
        suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
    ),
    CUSTOM(
        label = "自定义 OpenAI 兼容接口",
        subtitle = "任意支持 Vision / image_url 的自建或中转接口",
        defaultEndpoint = "",
        defaultModel = "",
        suggestedModels = emptyList(),
    );

    companion object {
        fun fromStorage(raw: String?): OcrProviderPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SILICONFLOW
    }
}

data class OcrConfig(
    val provider: OcrProviderPreset = OcrProviderPreset.SILICONFLOW,
    val apiKey: String = "",
    val customEndpoint: String = "",
    val model: String = OcrProviderPreset.SILICONFLOW.defaultModel,
    val prompt: String = DEFAULT_OCR_PROMPT,
) {
    fun resolvedEndpoint(): String =
        customEndpoint.trim().ifBlank { provider.defaultEndpoint }

    fun resolvedModel(): String =
        model.trim().ifBlank { provider.defaultModel }

    fun isConfigured(): Boolean =
        apiKey.trim().isNotBlank() && resolvedEndpoint().isNotBlank() && resolvedModel().isNotBlank()

    fun toJson(): String = JSONObject().apply {
        put("provider", provider.name)
        put("apiKey", apiKey)
        put("customEndpoint", customEndpoint)
        put("model", model)
        put("prompt", prompt)
    }.toString()

    companion object {
        const val DEFAULT_OCR_PROMPT =
            "请准确识别图片中的所有文字内容，按原始段落、列表或表格结构以干净的 Markdown 纯文本输出。不要添加任何开场白、解释或多余注释。"

        fun fromJson(raw: String?): OcrConfig {
            if (raw.isNullOrBlank()) return OcrConfig()
            return runCatching {
                val o = JSONObject(raw)
                val prov = OcrProviderPreset.fromStorage(o.optString("provider"))
                OcrConfig(
                    provider = prov,
                    apiKey = o.optString("apiKey"),
                    customEndpoint = o.optString("customEndpoint"),
                    model = o.optString("model", prov.defaultModel),
                    prompt = o.optString("prompt", DEFAULT_OCR_PROMPT).ifBlank { DEFAULT_OCR_PROMPT },
                )
            }.getOrDefault(OcrConfig())
        }
    }
}

object OcrSettingsStore {
    private const val PREFS_NAME = "wantnote_ocr_settings"
    private const val KEY_JSON = "ocr_config_json"

    @Volatile
    private var loaded = false
    private val _config = MutableStateFlow(OcrConfig())

    fun observe(context: Context): StateFlow<OcrConfig> {
        ensureLoaded(context)
        return _config.asStateFlow()
    }

    fun load(context: Context): OcrConfig {
        ensureLoaded(context)
        return _config.value
    }

    fun save(context: Context, config: OcrConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_JSON, config.toJson()).apply()
        loaded = true
        _config.value = config
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _config.value = OcrConfig.fromJson(prefs.getString(KEY_JSON, null))
            loaded = true
        }
    }
}

/**
 * 0.36.9：多方案图片 OCR 识别服务（支持本地图片与远程图床图片）。
 */
object OcrService {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun recognize(
        context: Context,
        media: MediaStorage,
        imagePath: String,
        configOverride: OcrConfig? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = configOverride ?: OcrSettingsStore.load(context)
            require(cfg.apiKey.trim().isNotBlank()) {
                "请先在「设置 → AI 设置 → OCR 方案设置」填入 API Key"
            }
            val endpoint = normalizeChatEndpoint(cfg.resolvedEndpoint())
            val model = cfg.resolvedModel()
            require(endpoint.isNotBlank() && model.isNotBlank()) {
                "请先完善 OCR 接口地址与模型名称"
            }

            val jpegBytes = loadCompressedJpegBytes(media, imagePath)
                ?: throw IllegalStateException("无法读取图片内容，请确认图片存在或网络正常")
            val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

            val payload = buildVisionRequestPayload(
                model = model,
                prompt = cfg.prompt.ifBlank { OcrConfig.DEFAULT_OCR_PROMPT },
                imageDataUrl = dataUrl,
            )

            val req = Request.Builder()
                .url(endpoint)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer ${cfg.apiKey.trim()}")
                .header("Accept", "application/json")
                .build()

            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val hint = runCatching {
                        JSONObject(body).optJSONObject("error")?.optString("message")
                            ?: JSONObject(body).optString("message")
                    }.getOrNull().orEmpty()
                    throw IllegalStateException(
                        "OCR 识别失败（HTTP ${resp.code}）${if (hint.isNotBlank()) "：$hint" else ""}",
                    )
                }
                val text = extractChatCompletionText(body)
                if (text.isBlank()) {
                    throw IllegalStateException("未从图片中识别到有效文字内容")
                }
                text
            }
        }
    }

    private fun loadCompressedJpegBytes(media: MediaStorage, path: String): ByteArray? {
        val rawBytes = if (media.isRemote(path)) {
            val rb = Request.Builder().url(path.trim())
            media.remoteAuthHeaderProvider?.invoke(path.trim())?.let { rb.header("Authorization", it) }
            http.newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.bytes()
            }
        } else {
            media.safeFileFor(path)?.takeIf { it.exists() }?.readBytes()
        } ?: return null

        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return rawBytes
        val maxSide = 1920
        val longest = maxOf(decoded.width, decoded.height)
        val scaled = if (longest > maxSide) {
            val ratio = maxSide.toFloat() / longest
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * ratio).toInt().coerceAtLeast(1),
                (decoded.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            decoded
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    internal fun normalizeChatEndpoint(raw: String): String {
        val t = raw.trim().trimEnd('/')
        if (t.isEmpty()) return ""
        return when {
            t.endsWith("/chat/completions") -> t
            t.endsWith("/v1") || t.endsWith("/v4") -> "$t/chat/completions"
            else -> t
        }
    }

    internal fun buildVisionRequestPayload(model: String, prompt: String, imageDataUrl: String): String {
        val contentArr = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("type", "image_url")
                    put("image_url", JSONObject().apply { put("url", imageDataUrl) })
                },
            )
            put(
                JSONObject().apply {
                    put("type", "text")
                    put("text", prompt)
                },
            )
        }
        val msg = JSONObject().apply {
            put("role", "user")
            put("content", contentArr)
        }
        return JSONObject().apply {
            put("model", model)
            put("temperature", 0.1)
            put("messages", JSONArray().apply { put(msg) })
        }.toString()
    }

    internal fun extractChatCompletionText(rawJson: String): String {
        val root = JSONObject(rawJson)
        val choice = root.optJSONArray("choices")?.optJSONObject(0) ?: return ""
        val message = choice.optJSONObject("message") ?: return ""
        val contentObj = message.opt("content")
        val rawText = when (contentObj) {
            is String -> contentObj
            is JSONArray -> buildString {
                for (i in 0 until contentObj.length()) {
                    val part = contentObj.optJSONObject(i) ?: continue
                    val t = part.optString("text")
                    if (t.isNotBlank()) {
                        if (isNotEmpty()) append('\n')
                        append(t)
                    }
                }
            }
            else -> ""
        }.trim()
        // 去掉模型偶发包裹的最外层 ```markdown ... ``` 围栏
        val fenceRegex = Regex("""^```(?:markdown|md|text)?\s*\n([\s\S]*?)\n```$""")
        return fenceRegex.find(rawText)?.groupValues?.get(1)?.trim() ?: rawText
    }
}
