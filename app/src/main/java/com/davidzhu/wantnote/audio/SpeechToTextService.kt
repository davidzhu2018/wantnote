@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.davidzhu.wantnote.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface TranscriptionResult {
    data class Success(val text: String, val providerLabel: String) : TranscriptionResult
    data class Error(val message: String, val needsConfig: Boolean = false) : TranscriptionResult
}

/**
 * 0.24.4：语音转录服务。
 *
 * 支持 4 种提供商：
 * 1. 阿里云 NLS（默认）：遇到错误码 40000010 时自动轮询上海/北京/深圳地域网关，并在测试连接中直接探测一句话识别权限；
 * 2. 硅基流动 SiliconFlow（免费推荐 · FunAudioLLM/SenseVoiceSmall，国内直连）；
 * 3. Groq Whisper（免费高速 · whisper-large-v3-turbo）；
 * 4. OpenAI Whisper 兼容（自建 / 第三方中转）。
 */
object SpeechToTextService {
    private const val SILICONFLOW_ENDPOINT = "https://api.siliconflow.cn/v1/audio/transcriptions"
    private const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
    private const val ALIYUN_FREE_TRIAL_EXPIRED = 40000010
    const val SILICONFLOW_MAX_DURATION_MS = 60L * 60L * 1000L
    val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp", "avi")

    private val ALIYUN_FALLBACK_REGIONS = listOf("cn-shanghai", "cn-beijing", "cn-shenzhen")

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cachedTokenKey: String = ""

    @Volatile
    private var cachedToken: String = ""

    @Volatile
    private var cachedTokenExpireEpochSec: Long = 0L

    val AUDIO_EXTENSIONS: Set<String> = setOf("aac", "mp3", "wav", "m4a", "ogg", "amr", "flac", "opus", "pcm")

    fun isRemoteUrl(path: String): Boolean {
        val trimmed = path.trim()
        return trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
    }

    internal fun cleanExtension(path: String): String {
        val stripped = path.trim().substringBefore('#').substringBefore('?')
        val lastSegment = stripped.substringAfterLast('/')
        return lastSegment.substringAfterLast('.', "").lowercase(Locale.ROOT)
    }

    fun isAudioPath(path: String): Boolean = cleanExtension(path) in AUDIO_EXTENSIONS

    fun isVideoPath(path: String): Boolean = cleanExtension(path) in VIDEO_EXTENSIONS

    /**
     * 0.38.4：统一解析本地相对路径或图床远程 URL（如开启图床后的小宇宙音频、小红书视频）。
     * 返回 `(可用本地文件, 是否为需要调用方清理的临时文件)`。
     */
    suspend fun resolveMediaFileForTranscribe(
        cacheDir: File,
        resolveLocal: (String) -> File,
        pathOrUrl: String,
    ): Pair<File, Boolean>? = withContext(Dispatchers.IO) {
        val trimmed = pathOrUrl.trim()
        if (trimmed.isEmpty()) return@withContext null
        if (!isRemoteUrl(trimmed)) {
            val local = resolveLocal(trimmed)
            return@withContext if (local.exists() && local.length() > 0L) local to false else null
        }
        runCatching {
            val dlClient = http.newBuilder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(180, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
            val req = Request.Builder()
                .url(trimmed)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36")
                .get()
                .build()
            dlClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body ?: return@runCatching null
                val urlExt = cleanExtension(trimmed).takeIf { it in AUDIO_EXTENSIONS || it in VIDEO_EXTENSIONS }
                val mime = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                val ext = urlExt ?: when {
                    "mp4" in mime || "video" in mime -> "mp4"
                    "webm" in mime -> "webm"
                    "mpeg" in mime || "mp3" in mime -> "mp3"
                    "wav" in mime -> "wav"
                    "ogg" in mime -> "ogg"
                    "aac" in mime || "m4a" in mime || "mp4a" in mime -> "m4a"
                    else -> "m4a"
                }
                val tempFile = File.createTempFile("wantnote_stt_remote_", ".$ext", cacheDir)
                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                if (tempFile.exists() && tempFile.length() > 0L) {
                    tempFile to true
                } else {
                    runCatching { tempFile.delete() }
                    null
                }
            }
        }.getOrNull()
    }

    /**
     * 0.25.1：时长策略校验。
     * - 硅基流动：单个音频最长支持 1 小时（超过返回错误提示，不超返回提示文案）；
     * - 阿里云 NLS：自动 50 秒切片，不受 1 小时时长限制。
     */
    fun checkDurationPolicy(provider: SttProviderType, durationMs: Long): Pair<Boolean, String?> {
        return when (provider) {
            SttProviderType.SILICONFLOW -> {
                if (durationMs > SILICONFLOW_MAX_DURATION_MS) {
                    false to "当前语音转录服务商为硅基流动，单个音频最长支持 1 小时；该文件已超过 1 小时，请切换为阿里云 NLS（不受 1 小时时长限制）后再转录。"
                } else {
                    true to "正在使用硅基流动转录（提示：单个音频最长支持 1 小时）…"
                }
            }
            SttProviderType.ALIYUN_NLS -> {
                true to "正在使用阿里云 NLS 转录（不受 1 小时时长限制）…"
            }
            else -> true to null
        }
    }

    /** 将文件扩展名映射为阿里云 NLS `format` 参数。 */
    fun aliyunFormatFor(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "wav" -> "wav"
            "mp3" -> "mp3"
            "pcm" -> "pcm"
            "opus" -> "opus"
            "amr" -> "amr"
            "aac", "m4a" -> "aac"
            else -> "pcm"
        }
    }

    /** 遇到 40000010 时的阿里云地域尝试顺序（用户所选地域优先，再尝试其余主流地域）。 */
    internal fun candidateAliyunRegions(configuredRegion: String): List<String> {
        val primary = configuredRegion.trim().ifBlank { "cn-shanghai" }
        if (primary.startsWith("http://") || primary.startsWith("https://")) {
            return listOf(primary)
        }
        return (listOf(primary) + ALIYUN_FALLBACK_REGIONS).distinct()
    }

    suspend fun transcribe(file: File, config: SttConfig): TranscriptionResult = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) {
            return@withContext TranscriptionResult.Error("音频文件不存在或为空")
        }
        if (!config.isConfigured) {
            return@withContext TranscriptionResult.Error(
                message = "尚未配置语音转录服务，请前往「设置 → AI设置 → 语音转录提供商配置」完成配置。",
                needsConfig = true,
            )
        }
        when (config.provider) {
            SttProviderType.ALIYUN_NLS -> transcribeAliyunNls(file, config)
            SttProviderType.SILICONFLOW -> transcribeOpenAiCompatible(
                file = file,
                endpoint = SILICONFLOW_ENDPOINT,
                model = config.siliconflowModel.trim().ifBlank { SttConfig.DEFAULT_SILICONFLOW_MODEL },
                apiKey = config.siliconflowApiKey.trim(),
                providerLabel = SttProviderType.SILICONFLOW.label,
            )
            SttProviderType.GROQ_WHISPER -> transcribeOpenAiCompatible(
                file = file,
                endpoint = GROQ_ENDPOINT,
                model = config.groqModel.trim().ifBlank { SttConfig.DEFAULT_GROQ_MODEL },
                apiKey = config.groqApiKey.trim(),
                providerLabel = SttProviderType.GROQ_WHISPER.label,
            )
            SttProviderType.OPENAI_WHISPER -> {
                val base = config.whisperBaseUrl.trim().trimEnd('/')
                val endpoint = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
                transcribeOpenAiCompatible(
                    file = file,
                    endpoint = endpoint,
                    model = config.whisperModel.trim().ifBlank { "whisper-1" },
                    apiKey = config.whisperApiKey.trim(),
                    providerLabel = SttProviderType.OPENAI_WHISPER.label,
                )
            }
        }
    }

    /**
     * 测试阿里云 NLS 配置：不仅校验 Token 签发，还发送 0.5 秒静音 PCM 真实探测「一句话识别」接口权限，
     * 提前暴露 40000010（地域不匹配或一句话识别未开通商用版）问题。
     */
    /**
     * 0.37.3：统一语音转录提供商连通性检测（支持阿里云 NLS、硅基流动、Groq Whisper、OpenAI Whisper）。
     */
    suspend fun testConnection(config: SttConfig): Result<String> = when (config.provider) {
        SttProviderType.ALIYUN_NLS -> testAliyunConnection(config)
        SttProviderType.SILICONFLOW -> testOpenAiSttConnection(
            baseUrl = "https://api.siliconflow.cn/v1",
            apiKey = config.siliconflowApiKey.trim(),
            model = config.siliconflowModel.trim().ifBlank { "FunAudioLLM/SenseVoiceSmall" },
            providerLabel = SttProviderType.SILICONFLOW.label,
        )
        SttProviderType.GROQ_WHISPER -> testOpenAiSttConnection(
            baseUrl = "https://api.groq.com/openai/v1",
            apiKey = config.groqApiKey.trim(),
            model = config.groqModel.trim().ifBlank { "whisper-large-v3-turbo" },
            providerLabel = SttProviderType.GROQ_WHISPER.label,
        )
        SttProviderType.OPENAI_WHISPER -> testOpenAiSttConnection(
            baseUrl = config.whisperBaseUrl.trim().ifBlank { "https://api.openai.com/v1" },
            apiKey = config.whisperApiKey.trim(),
            model = config.whisperModel.trim().ifBlank { "whisper-1" },
            providerLabel = SttProviderType.OPENAI_WHISPER.label,
        )
    }

    private suspend fun testOpenAiSttConnection(
        baseUrl: String,
        apiKey: String,
        model: String,
        providerLabel: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(apiKey.isNotBlank()) { "请先填写 $providerLabel 的 API Key" }
            val cleanBase = baseUrl.trim().trimEnd('/')
            require(cleanBase.startsWith("http://", true) || cleanBase.startsWith("https://", true)) {
                "接口地址无效：$cleanBase"
            }
            val modelsUrl = if (cleanBase.endsWith("/audio/transcriptions")) {
                cleanBase.removeSuffix("/audio/transcriptions") + "/models"
            } else {
                "$cleanBase/models"
            }
            val req = Request.Builder()
                .url(modelsUrl)
                .addHeader("Authorization", "Bearer $apiKey")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                when (resp.code) {
                    in 200..299 -> "$providerLabel 连通性验证通过（模型：$model）"
                    401, 403 -> error("API Key 无效或无访问权限（HTTP ${resp.code}）")
                    402 -> error("账户余额不足，请检查配额（HTTP 402）")
                    404, 405 -> {
                        // 部分兼容中转不开放 GET /models，回退校验鉴权状态
                        val probeUrl = if (cleanBase.endsWith("/audio/transcriptions")) cleanBase else "$cleanBase/audio/transcriptions"
                        val probeReq = Request.Builder()
                            .url(probeUrl)
                            .addHeader("Authorization", "Bearer $apiKey")
                            .post(ByteArray(0).toRequestBody("application/json".toMediaType()))
                            .build()
                        http.newCall(probeReq).execute().use { pr ->
                            when (pr.code) {
                                401, 403 -> error("API Key 无效或无访问权限（HTTP ${pr.code}）")
                                400, 415, 422 -> "$providerLabel 连通性验证通过（鉴权已接受，模型：$model）"
                                else -> error("接口响应异常（HTTP ${pr.code}）")
                            }
                        }
                    }
                    else -> error("连接失败（HTTP ${resp.code}）${body.take(120)}")
                }
            }
        }
    }

    suspend fun testAliyunConnection(config: SttConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.aliyunAppKey.isNotBlank()) { "请先填写阿里云 NLS AppKey" }
            if (config.aliyunManualToken.isBlank()) {
                require(config.aliyunAccessKeyId.isNotBlank() && config.aliyunAccessKeySecret.isNotBlank()) {
                    "请填写 AccessKey ID 与 AccessKey Secret，或直接填写手动 Token"
                }
            }
            val silentHalfSecPcm = ByteArray(AudioPcmDecoder.TARGET_SAMPLE_RATE) // 0.5s 16kHz 16-bit mono
            val regions = candidateAliyunRegions(config.aliyunRegion)
            var last40000010 = false
            var lastDetail = ""

            for (region in regions) {
                val token = config.aliyunManualToken.takeIf { it.isNotBlank() } ?: fetchAliyunToken(
                    region = region,
                    accessKeyId = config.aliyunAccessKeyId,
                    accessKeySecret = config.aliyunAccessKeySecret,
                    forceRefresh = true,
                )
                val probe = callAliyunAsrChunk(
                    region = region,
                    appKey = config.aliyunAppKey.trim(),
                    token = token,
                    pcmChunk = silentHalfSecPcm,
                )
                if (probe.ok) {
                    val hint = if (region != config.aliyunRegion.trim()) {
                        "（自动探测到可用地域：$region，建议将上方地域改为 $region）"
                    } else {
                        "（地域：$region）"
                    }
                    return@runCatching "阿里云 NLS 连接与一句话识别权限验证通过$hint"
                }
                if (probe.nlsStatus == ALIYUN_FREE_TRIAL_EXPIRED) {
                    last40000010 = true
                    lastDetail = probe.errorDetail
                    continue
                }
                throw IllegalStateException("探测失败（HTTP ${probe.httpCode}）：${probe.errorDetail}")
            }
            if (last40000010) {
                throw IllegalStateException(format40000010Message(lastDetail))
            }
            throw IllegalStateException("阿里云 NLS 连接测试失败：$lastDetail")
        }
    }

    private data class AliyunChunkResp(
        val ok: Boolean,
        val text: String = "",
        val httpCode: Int = 0,
        val nlsStatus: Int = -1,
        val errorDetail: String = "",
    )

    private fun callAliyunAsrChunk(
        region: String,
        appKey: String,
        token: String,
        pcmChunk: ByteArray,
    ): AliyunChunkResp {
        val gateway = if (region.startsWith("http://") || region.startsWith("https://")) {
            region.trimEnd('/')
        } else {
            "https://nls-gateway-$region.aliyuncs.com/stream/v1/asr"
        }
        val url = buildString {
            append(gateway)
            append("?appkey=").append(percentEncode(appKey))
            append("&format=pcm")
            append("&sample_rate=").append(AudioPcmDecoder.TARGET_SAMPLE_RATE)
            append("&enable_punctuation_prediction=true")
            append("&enable_inverse_text_normalization=true")
        }
        val body = pcmChunk.toRequestBody("application/octet-stream".toMediaType())
        val req = Request.Builder()
            .url(url)
            .header("X-NLS-Token", token)
            .post(body)
            .build()
        return http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            val nlsStatus = json?.optInt("status", -1) ?: -1
            val nlsMsg = json?.optString("message", "").orEmpty()
            if (resp.isSuccessful && nlsStatus == 20000000) {
                AliyunChunkResp(
                    ok = true,
                    text = json?.optString("result", "").orEmpty().trim(),
                    httpCode = resp.code,
                    nlsStatus = nlsStatus,
                )
            } else {
                val detail = when {
                    nlsStatus > 0 && nlsMsg.isNotBlank() -> "错误码 $nlsStatus：$nlsMsg"
                    raw.isNotBlank() -> raw.take(220)
                    else -> "无响应正文"
                }
                AliyunChunkResp(
                    ok = false,
                    httpCode = resp.code,
                    nlsStatus = nlsStatus,
                    errorDetail = detail,
                )
            }
        }
    }

    private fun transcribeAliyunNls(file: File, config: SttConfig): TranscriptionResult {
        var chunkFiles: List<File> = emptyList()
        return try {
            val tempDir = file.parentFile?.takeIf { it.exists() && it.canWrite() }
                ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
            chunkFiles = AudioPcmDecoder.decodeTo16kMonoPcmChunkFiles(file, tempDir)
            if (chunkFiles.isEmpty()) {
                return TranscriptionResult.Error("音视频解码结果为空，请确认文件包含有效音轨且未损坏")
            }

            val regions = candidateAliyunRegions(config.aliyunRegion)
            var last40000010Detail: String? = null

            for (region in regions) {
                val token = config.aliyunManualToken.takeIf { it.isNotBlank() } ?: fetchAliyunToken(
                    region = region,
                    accessKeyId = config.aliyunAccessKeyId,
                    accessKeySecret = config.aliyunAccessKeySecret,
                    forceRefresh = false,
                )
                val results = mutableListOf<String>()
                var hit40000010 = false
                var otherError: String? = null

                for (chunkFile in chunkFiles) {
                    val chunkBytes = chunkFile.readBytes()
                    val res = callAliyunAsrChunk(
                        region = region,
                        appKey = config.aliyunAppKey.trim(),
                        token = token,
                        pcmChunk = chunkBytes,
                    )
                    if (res.ok) {
                        if (res.text.isNotEmpty()) results += res.text
                    } else if (res.nlsStatus == ALIYUN_FREE_TRIAL_EXPIRED) {
                        hit40000010 = true
                        last40000010Detail = res.errorDetail
                        break
                    } else {
                        otherError = "阿里云 NLS 转录失败（HTTP ${res.httpCode}）：${res.errorDetail}"
                        break
                    }
                }

                if (hit40000010) {
                    continue
                }
                if (otherError != null) {
                    return TranscriptionResult.Error(otherError)
                }

                val merged = results.joinToString("\n").trim()
                return if (merged.isEmpty()) {
                    TranscriptionResult.Error("未识别到有效语音内容，请确认录音清晰")
                } else {
                    TranscriptionResult.Success(text = merged, providerLabel = SttProviderType.ALIYUN_NLS.label)
                }
            }

            TranscriptionResult.Error(format40000010Message(last40000010Detail.orEmpty()))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            TranscriptionResult.Error("阿里云 NLS 转录出错：${t.message ?: t.javaClass.simpleName}")
        } finally {
            chunkFiles.forEach { runCatching { it.delete() } }
        }
    }

    internal fun format40000010Message(rawDetail: String): String {
        return "阿里云 NLS 返回 40000010（免费试用已到期/未开通商用版）。已自动尝试上海、北京、深圳地域均未通过。" +
            "请前往阿里云「智能语音交互 → 服务管理与开通」确认「一句话识别」子服务已单独升级为商用版且账户无欠费，" +
            "或直接在「语音转录提供商配置」中切换为免费的「硅基流动」/「Groq Whisper」。" +
            if (rawDetail.isNotBlank()) "（原始信息：$rawDetail）" else ""
    }

    private fun transcribeOpenAiCompatible(
        file: File,
        endpoint: String,
        model: String,
        apiKey: String,
        providerLabel: String,
    ): TranscriptionResult {
        var tempWav: File? = null
        return try {
            // 若输入为视频文件（如微信视频号），流式提取音轨直接落盘为 16kHz 单声道 WAV，避免大视频内存溢出闪退
            val uploadFile = if (isVideoPath(file.name)) {
                val tempDir = file.parentFile?.takeIf { it.exists() && it.canWrite() }
                    ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
                val wav = File.createTempFile("wantnote_vid_audio_", ".wav", tempDir)
                tempWav = wav
                val pcmBytes = AudioPcmDecoder.decodeTo16kMonoWavFile(file, wav)
                if (pcmBytes <= 0L) {
                    return TranscriptionResult.Error("未能从视频中提取到有效音轨")
                }
                wav
            } else {
                file
            }
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart(
                    "file",
                    uploadFile.name,
                    uploadFile.asRequestBody("application/octet-stream".toMediaType()),
                )
                .build()
            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .post(multipart)
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return TranscriptionResult.Error("$providerLabel 请求失败（HTTP ${resp.code}）：${raw.take(220)}")
                }
                val text = runCatching { JSONObject(raw).optString("text", "") }.getOrDefault(raw).trim()
                if (text.isEmpty()) {
                    TranscriptionResult.Error("未识别到有效语音内容")
                } else {
                    TranscriptionResult.Success(text = text, providerLabel = providerLabel)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            TranscriptionResult.Error("$providerLabel 转录出错：${t.message ?: t.javaClass.simpleName}")
        } finally {
            runCatching { tempWav?.delete() }
        }
    }

    /**
     * 调用阿里云 POP API `CreateToken` 获取 NLS Token（带内存缓存，提前 5 分钟刷新）。
     */
    internal fun fetchAliyunToken(
        region: String,
        accessKeyId: String,
        accessKeySecret: String,
        forceRefresh: Boolean,
    ): String {
        val cleanRegion = region.trim().ifBlank { "cn-shanghai" }
        val cacheKey = "$cleanRegion:$accessKeyId"
        val nowSec = System.currentTimeMillis() / 1000L
        if (!forceRefresh && cachedTokenKey == cacheKey && cachedToken.isNotBlank() && nowSec + 300 < cachedTokenExpireEpochSec) {
            return cachedToken
        }
        val signedUrl = buildAliyunCreateTokenUrl(
            region = cleanRegion,
            accessKeyId = accessKeyId.trim(),
            accessKeySecret = accessKeySecret.trim(),
        )
        val req = Request.Builder()
            .url(signedUrl)
            .post("".toRequestBody(null))
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("获取阿里云 Token 失败（HTTP ${resp.code}）：${raw.take(200)}")
            }
            val json = JSONObject(raw)
            val tokenObj = json.optJSONObject("Token")
                ?: throw IllegalStateException("阿里云 Token 响应缺少 Token 字段：${raw.take(200)}")
            val tokenId = tokenObj.optString("Id", "").trim()
            val expireTime = tokenObj.optLong("ExpireTime", nowSec + 3600L)
            if (tokenId.isEmpty()) {
                throw IllegalStateException("阿里云返回了空 Token")
            }
            cachedTokenKey = cacheKey
            cachedToken = tokenId
            cachedTokenExpireEpochSec = expireTime
            return tokenId
        }
    }

    /** 构造带标准 POP HMAC-SHA1 签名的 `CreateToken` URL（纯 JVM 可单测）。 */
    internal fun buildAliyunCreateTokenUrl(
        region: String,
        accessKeyId: String,
        accessKeySecret: String,
        timestampUtc: String = currentUtcTimestamp(),
        nonce: String = UUID.randomUUID().toString(),
    ): String {
        val params = TreeMap<String, String>()
        params["AccessKeyId"] = accessKeyId
        params["Action"] = "CreateToken"
        params["Format"] = "JSON"
        params["RegionId"] = region
        params["SignatureMethod"] = "HMAC-SHA1"
        params["SignatureNonce"] = nonce
        params["SignatureVersion"] = "1.0"
        params["Timestamp"] = timestampUtc
        params["Version"] = "2019-02-28"

        val canonicalQuery = params.entries.joinToString("&") { (k, v) ->
            "${percentEncode(k)}=${percentEncode(v)}"
        }
        val stringToSign = "POST&${percentEncode("/")}&${percentEncode(canonicalQuery)}"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec("$accessKeySecret&".toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val signature = kotlin.io.encoding.Base64.Default.encode(mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)))
        val metaHost = "nls-meta.$region.aliyuncs.com"
        return "https://$metaHost/?Signature=${percentEncode(signature)}&$canonicalQuery"
    }

    private fun currentUtcTimestamp(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    internal fun percentEncode(value: String): String {
        return URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
    }
}
