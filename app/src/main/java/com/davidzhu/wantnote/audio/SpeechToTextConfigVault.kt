@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.davidzhu.wantnote.audio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.24.4：语音转录服务提供商类型（支持 2 套免费方案 + 阿里云 NLS + OpenAI Whisper 兼容）。
 */
enum class SttProviderType(val label: String) {
    ALIYUN_NLS("阿里云 NLS"),
    SILICONFLOW("硅基流动（免费推荐）"),
    GROQ_WHISPER("Groq Whisper（免费）"),
    OPENAI_WHISPER("OpenAI Whisper 兼容"),
    ;

    companion object {
        fun fromStorage(raw: String?): SttProviderType {
            return entries.firstOrNull { it.name == raw } ?: ALIYUN_NLS
        }
    }
}

/**
 * 语音转录配置模型（0.24.4）。
 */
data class SttConfig(
    val provider: SttProviderType = SttProviderType.ALIYUN_NLS,
    // 阿里云 NLS 配置
    val aliyunRegion: String = "cn-shanghai",
    val aliyunAppKey: String = "",
    val aliyunAccessKeyId: String = "",
    val aliyunAccessKeySecret: String = "",
    val aliyunManualToken: String = "",
    // 硅基流动 SiliconFlow（免费 SenseVoiceSmall，国内直连）
    val siliconflowModel: String = DEFAULT_SILICONFLOW_MODEL,
    val siliconflowApiKey: String = "",
    // Groq Whisper（免费高速层）
    val groqModel: String = DEFAULT_GROQ_MODEL,
    val groqApiKey: String = "",
    // OpenAI Whisper 兼容配置
    val whisperBaseUrl: String = "https://api.openai.com/v1",
    val whisperModel: String = "whisper-1",
    val whisperApiKey: String = "",
) {
    val isConfigured: Boolean
        get() = when (provider) {
            SttProviderType.ALIYUN_NLS -> {
                aliyunAppKey.isNotBlank() && (
                    aliyunManualToken.isNotBlank() ||
                        (aliyunAccessKeyId.isNotBlank() && aliyunAccessKeySecret.isNotBlank())
                    )
            }
            SttProviderType.SILICONFLOW -> siliconflowApiKey.isNotBlank()
            SttProviderType.GROQ_WHISPER -> groqApiKey.isNotBlank()
            SttProviderType.OPENAI_WHISPER -> {
                whisperBaseUrl.isNotBlank() && whisperApiKey.isNotBlank()
            }
        }

    fun summaryLabel(): String {
        val status = if (isConfigured) "已配置" else "未配置"
        return "${provider.label} · $status"
    }

    companion object {
        const val DEFAULT_SILICONFLOW_MODEL = "FunAudioLLM/SenseVoiceSmall"
        const val DEFAULT_GROQ_MODEL = "whisper-large-v3-turbo"
    }
}

/**
 * 0.24.4：语音转录提供商配置与密钥安全存储（Android Keystore AES-256-GCM 加密）。
 */
class SpeechToTextConfigVault(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val configFlow: StateFlow<SttConfig> = _config.asStateFlow()

    fun load(): SttConfig {
        return SttConfig(
            provider = SttProviderType.fromStorage(prefs.getString(KEY_PROVIDER, null)),
            aliyunRegion = prefs.getString(KEY_ALIYUN_REGION, "cn-shanghai").orEmpty().ifBlank { "cn-shanghai" },
            aliyunAppKey = prefs.getString(KEY_ALIYUN_APP_KEY, "").orEmpty(),
            aliyunAccessKeyId = prefs.getString(KEY_ALIYUN_AK_ID, "").orEmpty(),
            aliyunAccessKeySecret = loadSecret(KEY_ALIYUN_AK_SECRET).orEmpty(),
            aliyunManualToken = loadSecret(KEY_ALIYUN_MANUAL_TOKEN).orEmpty(),
            siliconflowModel = prefs.getString(KEY_SILICONFLOW_MODEL, SttConfig.DEFAULT_SILICONFLOW_MODEL)
                .orEmpty().ifBlank { SttConfig.DEFAULT_SILICONFLOW_MODEL },
            siliconflowApiKey = loadSecret(KEY_SILICONFLOW_API_KEY).orEmpty(),
            groqModel = prefs.getString(KEY_GROQ_MODEL, SttConfig.DEFAULT_GROQ_MODEL)
                .orEmpty().ifBlank { SttConfig.DEFAULT_GROQ_MODEL },
            groqApiKey = loadSecret(KEY_GROQ_API_KEY).orEmpty(),
            whisperBaseUrl = prefs.getString(KEY_WHISPER_BASE_URL, "https://api.openai.com/v1")
                .orEmpty().ifBlank { "https://api.openai.com/v1" },
            whisperModel = prefs.getString(KEY_WHISPER_MODEL, "whisper-1")
                .orEmpty().ifBlank { "whisper-1" },
            whisperApiKey = loadSecret(KEY_WHISPER_API_KEY).orEmpty(),
        )
    }

    fun save(config: SttConfig) {
        prefs.edit()
            .putString(KEY_PROVIDER, config.provider.name)
            .putString(KEY_ALIYUN_REGION, config.aliyunRegion.trim().ifBlank { "cn-shanghai" })
            .putString(KEY_ALIYUN_APP_KEY, config.aliyunAppKey.trim())
            .putString(KEY_ALIYUN_AK_ID, config.aliyunAccessKeyId.trim())
            .putString(KEY_SILICONFLOW_MODEL, config.siliconflowModel.trim().ifBlank { SttConfig.DEFAULT_SILICONFLOW_MODEL })
            .putString(KEY_GROQ_MODEL, config.groqModel.trim().ifBlank { SttConfig.DEFAULT_GROQ_MODEL })
            .putString(KEY_WHISPER_BASE_URL, config.whisperBaseUrl.trim().ifBlank { "https://api.openai.com/v1" })
            .putString(KEY_WHISPER_MODEL, config.whisperModel.trim().ifBlank { "whisper-1" })
            .apply()
        saveSecret(KEY_ALIYUN_AK_SECRET, config.aliyunAccessKeySecret.trim())
        saveSecret(KEY_ALIYUN_MANUAL_TOKEN, config.aliyunManualToken.trim())
        saveSecret(KEY_SILICONFLOW_API_KEY, config.siliconflowApiKey.trim())
        saveSecret(KEY_GROQ_API_KEY, config.groqApiKey.trim())
        saveSecret(KEY_WHISPER_API_KEY, config.whisperApiKey.trim())
        _config.value = load()
    }

    private fun saveSecret(prefKey: String, plaintext: String) {
        if (plaintext.isEmpty()) {
            prefs.edit().remove(prefKey).apply()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val payload = ByteArray(iv.size + encrypted.size)
        iv.copyInto(payload)
        encrypted.copyInto(payload, iv.size)
        prefs.edit().putString(prefKey, kotlin.io.encoding.Base64.Default.encode(payload)).apply()
    }

    private fun loadSecret(prefKey: String): String? {
        val stored = prefs.getString(prefKey, null) ?: return null
        val payload = runCatching { kotlin.io.encoding.Base64.Default.decode(stored) }.getOrNull() ?: return null
        if (payload.size <= GCM_IV_BYTES) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(GCM_TAG_BITS, payload.copyOfRange(0, GCM_IV_BYTES)),
            )
            String(cipher.doFinal(payload.copyOfRange(GCM_IV_BYTES, payload.size)), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val CONFIG_GUIDE_URL = "https://app.notion.com/p/WantNote-428f9b57a21781389250e6f2ecc9acd3"

        private const val PREFS_NAME = "wantnote_stt_secure"
        private const val KEY_PROVIDER = "stt_provider"
        private const val KEY_ALIYUN_REGION = "aliyun_region"
        private const val KEY_ALIYUN_APP_KEY = "aliyun_app_key"
        private const val KEY_ALIYUN_AK_ID = "aliyun_ak_id"
        private const val KEY_ALIYUN_AK_SECRET = "aliyun_ak_secret_sealed"
        private const val KEY_ALIYUN_MANUAL_TOKEN = "aliyun_manual_token_sealed"
        private const val KEY_SILICONFLOW_MODEL = "siliconflow_model"
        private const val KEY_SILICONFLOW_API_KEY = "siliconflow_api_key_sealed"
        private const val KEY_GROQ_MODEL = "groq_model"
        private const val KEY_GROQ_API_KEY = "groq_api_key_sealed"
        private const val KEY_WHISPER_BASE_URL = "whisper_base_url"
        private const val KEY_WHISPER_MODEL = "whisper_model"
        private const val KEY_WHISPER_API_KEY = "whisper_api_key_sealed"

        private const val KEY_ALIAS = "wantnote_stt_credentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
