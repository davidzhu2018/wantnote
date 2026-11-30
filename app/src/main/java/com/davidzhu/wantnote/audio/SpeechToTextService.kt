@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.davidzhu.wantnote.audio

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
 * 0.24.1：语音转录服务。
 *
 * 默认使用阿里云 NLS（智能语音交互）一句话识别 RESTful API：
 * - 自动将任意音频（WAV/MP3/AAC/M4A 等）在端侧解码为标准 16kHz 16-bit 单声道 PCM，
 *   并按 50 秒自动分片调用 `format=pcm&sample_rate=16000`；
 * - 显式使用 `ByteArray.toRequestBody(...)` 保证精确 `Content-Length`；
 * - 自动用 AccessKey ID/Secret 调 POP API `CreateToken` 获取并缓存 Token，也支持手动 Token。
 * 同时兼容 OpenAI Whisper `/audio/transcriptions` 接口。
 */
object SpeechToTextService {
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

    fun isAudioPath(path: String): Boolean {
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in AUDIO_EXTENSIONS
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
            SttProviderType.OPENAI_WHISPER -> transcribeWhisper(file, config)
        }
    }

    /** 测试阿里云 NLS 配置（尝试签发或校验 Token）。 */
    suspend fun testAliyunConnection(config: SttConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(config.aliyunAppKey.isNotBlank()) { "请先填写阿里云 NLS AppKey" }
            if (config.aliyunManualToken.isNotBlank()) {
                "已配置 AppKey 与手动 Token（提交录音转录时生效）"
            } else {
                require(config.aliyunAccessKeyId.isNotBlank() && config.aliyunAccessKeySecret.isNotBlank()) {
                    "请填写 AccessKey ID 与 AccessKey Secret，或直接填写手动 Token"
                }
                val token = fetchAliyunToken(
                    region = config.aliyunRegion,
                    accessKeyId = config.aliyunAccessKeyId,
                    accessKeySecret = config.aliyunAccessKeySecret,
                    forceRefresh = true,
                )
                "阿里云 NLS 连接成功，已获取有效 Token（前 8 位：${token.take(8)}…）"
            }
        }
    }

    private fun transcribeAliyunNls(file: File, config: SttConfig): TranscriptionResult {
        return try {
            val token = config.aliyunManualToken.takeIf { it.isNotBlank() } ?: fetchAliyunToken(
                region = config.aliyunRegion,
                accessKeyId = config.aliyunAccessKeyId,
                accessKeySecret = config.aliyunAccessKeySecret,
                forceRefresh = false,
            )
            // 统一解码为 16kHz / 16-bit / 单声道 PCM，并按 50 秒切片，彻底规避格式/采样率/超长引发的 HTTP 400
            val pcmChunks = AudioPcmDecoder.decodeTo16kMonoPcmChunks(file)
            if (pcmChunks.isEmpty()) {
                return TranscriptionResult.Error("音频解码结果为空，请确认文件未损坏")
            }

            val region = config.aliyunRegion.trim().ifBlank { "cn-shanghai" }
            val gateway = if (region.startsWith("http://") || region.startsWith("https://")) {
                region.trimEnd('/')
            } else {
                "https://nls-gateway-$region.aliyuncs.com/stream/v1/asr"
            }
            val url = buildString {
                append(gateway)
                append("?appkey=").append(percentEncode(config.aliyunAppKey.trim()))
                append("&format=pcm")
                append("&sample_rate=").append(AudioPcmDecoder.TARGET_SAMPLE_RATE)
                append("&enable_punctuation_prediction=true")
                append("&enable_inverse_text_normalization=true")
            }

            val results = mutableListOf<String>()
            val octetStream = "application/octet-stream".toMediaType()
            for (chunk in pcmChunks) {
                val body = chunk.toRequestBody(octetStream)
                val req = Request.Builder()
                    .url(url)
                    .header("X-NLS-Token", token)
                    .post(body)
                    .build()
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    val json = runCatching { JSONObject(raw) }.getOrNull()
                    val nlsStatus = json?.optInt("status", -1) ?: -1
                    val nlsMsg = json?.optString("message", "").orEmpty()
                    if (!resp.isSuccessful || nlsStatus != 20000000) {
                        val detail = when {
                            nlsStatus > 0 && nlsMsg.isNotBlank() -> "错误码 $nlsStatus：$nlsMsg"
                            raw.isNotBlank() -> raw.take(220)
                            else -> "无响应正文"
                        }
                        return TranscriptionResult.Error("阿里云 NLS 转录失败（HTTP ${resp.code}）：$detail")
                    }
                    val part = json?.optString("result", "").orEmpty().trim()
                    if (part.isNotEmpty()) {
                        results += part
                    }
                }
            }

            val merged = results.joinToString("\n").trim()
            if (merged.isEmpty()) {
                TranscriptionResult.Error("未识别到有效语音内容，请确认录音清晰")
            } else {
                TranscriptionResult.Success(text = merged, providerLabel = SttProviderType.ALIYUN_NLS.label)
            }
        } catch (e: Exception) {
            TranscriptionResult.Error("阿里云 NLS 转录出错：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun transcribeWhisper(file: File, config: SttConfig): TranscriptionResult {
        return try {
            val base = config.whisperBaseUrl.trim().trimEnd('/')
            val endpoint = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", config.whisperModel.trim().ifBlank { "whisper-1" })
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody("application/octet-stream".toMediaType()),
                )
                .build()
            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer ${config.whisperApiKey.trim()}")
                .post(multipart)
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return TranscriptionResult.Error("语音转录请求失败（HTTP ${resp.code}）：${raw.take(200)}")
                }
                val text = runCatching { JSONObject(raw).optString("text", "") }.getOrDefault(raw).trim()
                if (text.isEmpty()) {
                    TranscriptionResult.Error("未识别到有效语音内容")
                } else {
                    TranscriptionResult.Success(text = text, providerLabel = SttProviderType.OPENAI_WHISPER.label)
                }
            }
        } catch (e: Exception) {
            TranscriptionResult.Error("语音转录出错：${e.message ?: e.javaClass.simpleName}")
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
