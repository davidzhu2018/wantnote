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
 * 0.24.0：语音转录服务。
 *
 * 默认使用阿里云 NLS（智能语音交互）一句话识别 REST API：
 * - 支持自动使用 AccessKey ID / Secret 调用 POP API `CreateToken` 获取并缓存 NLS Token；
 * - 也支持直接填写手动 Token；
 * - 原生支持 aac / mp3 / wav / pcm / opus / amr 等音频格式。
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
            else -> "aac"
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
            val region = config.aliyunRegion.trim().ifBlank { "cn-shanghai" }
            val format = aliyunFormatFor(file.name)
            val gateway = if (region.startsWith("http://") || region.startsWith("https://")) {
                region.trimEnd('/')
            } else {
                "https://nls-gateway-$region.aliyuncs.com/stream/v1/asr"
            }
            val url = buildString {
                append(gateway)
                append("?appkey=").append(percentEncode(config.aliyunAppKey.trim()))
                append("&format=").append(format)
                append("&sample_rate=16000")
                append("&enable_punctuation_prediction=true")
                append("&enable_inverse_text_normalization=true")
            }
            val body = file.asRequestBody("application/octet-stream".toMediaType())
            val req = Request.Builder()
                .url(url)
                .header("X-NLS-Token", token)
                .header("Content-Type", "application/octet-stream")
                .post(body)
                .build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return TranscriptionResult.Error("阿里云 NLS 请求失败（HTTP ${resp.code}）：${raw.take(200)}")
                }
                val json = JSONObject(raw)
                val status = json.optInt("status", -1)
                if (status != 20000000) {
                    val msg = json.optString("message", raw.take(200))
                    return TranscriptionResult.Error("阿里云 NLS 识别失败（$status）：$msg")
                }
                val text = json.optString("result", "").trim()
                if (text.isEmpty()) {
                    TranscriptionResult.Error("未识别到有效语音内容，请确认录音清晰或时长不超过 60 秒")
                } else {
                    TranscriptionResult.Success(text = text, providerLabel = SttProviderType.ALIYUN_NLS.label)
                }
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
