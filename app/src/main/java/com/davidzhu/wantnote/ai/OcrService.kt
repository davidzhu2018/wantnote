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
        subtitle = "Qwen2.5-VL / DeepSeek-OCR，国内直连速度快、中英文识别稳",
        defaultEndpoint = "https://api.siliconflow.cn/v1/chat/completions",
        defaultModel = "Qwen/Qwen2.5-VL-72B-Instruct",
        suggestedModels = listOf(
            "Qwen/Qwen2.5-VL-72B-Instruct",
            "Qwen/Qwen2.5-VL-32B-Instruct",
            "Pro/Qwen/Qwen2.5-VL-7B-Instruct",
            "deepseek-ai/DeepSeek-OCR",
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
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(0.08f, "正在校验 OCR 配置…")
            val cfg = configOverride ?: OcrSettingsStore.load(context)
            if (cfg.apiKey.trim().isBlank()) {
                throw IllegalStateException("【未配置 Token】请先在「设置 → AI 设置 → OCR 方案设置」填入 API Key")
            }
            val endpoint = normalizeChatEndpoint(cfg.resolvedEndpoint())
            val model = cfg.resolvedModel()
            if (endpoint.isBlank() || model.isBlank()) {
                throw IllegalStateException("【配置不完整】请先完善 OCR 接口地址与模型名称")
            }

            onProgress(0.22f, "正在读取并优化图片尺寸…")
            val jpegBytes = loadCompressedJpegBytes(media, imagePath)
                ?: throw IllegalStateException("【图片读取失败】无法读取图片内容，请确认图片存在或网络正常")
            val dataUrl = "data:image/jpeg;base64," + Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

            // 0.37.0：DeepSeek-OCR 是专用 OCR 模型，使用长中文指令会触发复读死循环，需自动适配官方简洁指令
            val effectivePrompt = resolvePromptForModel(model, cfg.prompt)

            onProgress(0.45f, "正在上传图片至 ${cfg.provider.label}…")
            val payload = buildVisionRequestPayload(
                model = model,
                prompt = effectivePrompt,
                imageDataUrl = dataUrl,
            )

            val req = Request.Builder()
                .url(endpoint)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer ${cfg.apiKey.trim()}")
                .header("Accept", "application/json")
                .build()

            onProgress(0.68f, "等待模型 $model 识别文字…")
            try {
                http.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException(classifyHttpError(resp.code, body, model))
                    }
                    onProgress(0.92f, "正在整理识别结果…")
                    val text = extractChatCompletionText(body)
                    if (text.isBlank()) {
                        throw IllegalStateException("【无法识别】模型未从图片中提取到任何文字，请确认图片清晰或包含可读文字")
                    }
                    if (isDegenerateOutput(text)) {
                        throw IllegalStateException(
                            "【模型输出异常】当前模型（$model）返回了重复指令/无效内容，建议在「AI 设置 → OCR 方案设置」切换为 Qwen/Qwen2.5-VL-72B-Instruct 后重试",
                        )
                    }
                    onProgress(1f, "识别完成")
                    text
                }
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: java.net.SocketTimeoutException) {
                throw IllegalStateException("【网络超时】连接 OCR 接口超时，请检查网络或代理设置")
            } catch (e: java.io.IOException) {
                throw IllegalStateException("【网络错误】无法连接 OCR 服务：${e.message ?: "请检查网络"}")
            }
        }
    }

    internal fun resolvePromptForModel(model: String, userPrompt: String): String {
        val lower = model.lowercase()
        if ("deepseek-ocr" in lower) {
            return "<image>\nFree OCR."
        }
        return userPrompt.ifBlank { OcrConfig.DEFAULT_OCR_PROMPT }
    }

    internal fun classifyHttpError(code: Int, body: String, model: String): String {
        val rawHint = runCatching {
            val root = JSONObject(body)
            root.optJSONObject("error")?.optString("message")
                ?.ifBlank { root.optString("message") }
                ?: root.optString("message")
        }.getOrNull().orEmpty().trim()
        val lower = rawHint.lowercase()
        val detail = if (rawHint.isNotBlank()) "（${rawHint.take(120)}）" else ""
        return when {
            code == 401 || "invalid api key" in lower || "invalid_api_key" in lower || "unauthorized" in lower ->
                "【Token 不正确】API Key 无效或已过期，请检查 OCR 方案设置$detail"
            code == 402 || "insufficient" in lower || "balance" in lower || "quota" in lower || "credit" in lower ->
                "【余额或额度不足】账户余额不足或免费额度已用完$detail"
            code == 403 ->
                "【模型/接口拒绝访问】当前 Token 无权限访问模型「$model」$detail"
            code == 404 || "model_not_found" in lower || "does not exist" in lower ->
                "【模型不存在】平台未找到模型「$model」，请在 OCR 设置中更换模型$detail"
            code == 429 || "rate limit" in lower ->
                "【请求过于频繁】触发平台限流，请稍后再试$detail"
            code == 400 && ("safety" in lower || "policy" in lower || "content_filter" in lower || "refuse" in lower) ->
                "【模型拒绝识别】图片或请求被平台内容安全策略拦截$detail"
            code == 400 ->
                "【请求参数错误 (HTTP 400)】当前模型「$model」可能不支持图片输入或格式不兼容$detail"
            code in 500..599 ->
                "【服务商异常 (HTTP $code)】OCR 平台暂时不可用，请稍后重试$detail"
            else ->
                "【OCR 识别失败 (HTTP $code)】$detail"
        }
    }

    /** 0.37.0：检测模型退化复读死循环（如连续重复相同短句 ≥ 3 次）。 */
    internal fun isDegenerateOutput(text: String): Boolean {
        val sentences = text.split('。', '\n', '!', '！')
            .map { it.trim() }
            .filter { it.length >= 6 }
        if (sentences.size < 4) return false
        val freq = sentences.groupingBy { it }.eachCount()
        return freq.values.any { it >= 3 }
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
            put("max_tokens", 4096)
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

    /**
     * 0.37.3：OCR 方案连通性检查（验证 API Key、接口可达性与所选模型可用性）。
     */
    suspend fun testConnectivity(config: OcrConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = config.apiKey.trim()
            val endpoint = config.resolvedEndpoint()
            val model = config.resolvedModel()
            require(apiKey.isNotBlank()) { "请先填写 ${config.provider.label} 的 API Key" }
            require(endpoint.startsWith("http://", true) || endpoint.startsWith("https://", true)) {
                "OCR 接口地址无效"
            }
            require(model.isNotBlank()) { "请填写 OCR 模型名称" }

            val body = JSONObject().apply {
                put("model", model)
                put("max_tokens", 8)
                put("temperature", 0.0)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", "OK")
                        },
                    ),
                )
            }
            val req = Request.Builder()
                .url(endpoint)
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                when (resp.code) {
                    in 200..299 -> "${config.provider.label} 连通性验证通过（模型：$model）"
                    401, 403 -> error("API Key 无效、已过期或无权限（HTTP ${resp.code}）")
                    402 -> error("账户余额不足，请检查配额（HTTP 402）")
                    404 -> error("接口地址或模型「$model」不存在（HTTP 404）")
                    400, 422 -> {
                        // 某些纯视觉 OCR 模型（如 DeepSeek-OCR）拒绝纯文本 ping，此时再校验 /models 鉴权
                        val modelsUrl = endpoint.substringBefore("/chat/completions") + "/models"
                        if (modelsUrl != endpoint + "/models") {
                            val mReq = Request.Builder()
                                .url(modelsUrl)
                                .addHeader("Authorization", "Bearer $apiKey")
                                .get()
                                .build()
                            http.newCall(mReq).execute().use { mr ->
                                if (mr.isSuccessful) {
                                    return@runCatching "${config.provider.label} 连通性验证通过（纯视觉模型：$model）"
                                }
                                if (mr.code == 401 || mr.code == 403) {
                                    error("API Key 无效或无权限（HTTP ${mr.code}）")
                                }
                            }
                        }
                        val msg = runCatching {
                            JSONObject(text).optJSONObject("error")?.optString("message")
                        }.getOrNull().orEmpty().take(120)
                        error("模型参数或名称不被支持（HTTP ${resp.code}）${if (msg.isNotBlank()) "：$msg" else ""}")
                    }
                    else -> error("接口响应异常（HTTP ${resp.code}）${text.take(120)}")
                }
            }
        }
    }

}
