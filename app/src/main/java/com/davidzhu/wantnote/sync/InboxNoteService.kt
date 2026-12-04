package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.37.6：inBox 笔记 API 配置（Keystore AES-256-GCM 加密存储于本机）。
 * 官方文档：https://app.gudong.site/inbox/api.html
 */
data class InboxConfig(
    val apiUrlOrToken: String = "",
) {
    fun resolvedEndpoint(): String = normalizeInboxEndpoint(apiUrlOrToken)

    fun isConfigured(): Boolean = resolvedEndpoint().isNotBlank()

    fun toJson(): String = JSONObject().apply {
        put("apiUrlOrToken", apiUrlOrToken)
    }.toString()

    companion object {
        const val DOCS_URL = "https://app.gudong.site/inbox/api.html"
        const val BASE_PREFIX = "https://api.gudong.site/inbox/"
        const val MAX_CONTENT_LENGTH = 3000

        /**
         * 支持用户直接粘贴完整 API URL（https://api.gudong.site/inbox/<token>）或仅填写 userToken。
         */
        fun normalizeInboxEndpoint(raw: String): String {
            val s = raw.trim()
            if (s.isBlank()) return ""
            if (s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)) {
                return s
            }
            val cleanToken = s.trimStart('/')
            return if (cleanToken.isBlank()) "" else "$BASE_PREFIX$cleanToken"
        }

        fun fromJson(raw: String?): InboxConfig {
            if (raw.isNullOrBlank()) return InboxConfig()
            return runCatching {
                val o = JSONObject(raw)
                InboxConfig(apiUrlOrToken = o.optString("apiUrlOrToken"))
            }.getOrDefault(InboxConfig())
        }
    }
}

object InboxConfigStore {
    private const val PREFS_NAME = "wantnote_inbox_note_config"
    private const val KEY_ENC = "inbox_cfg_enc"
    private const val KEY_FALLBACK = "inbox_cfg_json"
    private const val KEYSTORE_ALIAS = "wantnote_inbox_aes_v1"

    @Volatile
    private var loaded = false
    private val _state = MutableStateFlow(InboxConfig())

    fun observe(context: Context): StateFlow<InboxConfig> {
        ensureLoaded(context)
        return _state.asStateFlow()
    }

    fun load(context: Context): InboxConfig {
        ensureLoaded(context)
        return _state.value
    }

    fun save(context: Context, config: InboxConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = config.toJson()
        val enc = runCatching { encrypt(json) }.getOrNull()
        if (enc != null) {
            prefs.edit().putString(KEY_ENC, enc).remove(KEY_FALLBACK).apply()
        } else {
            prefs.edit().putString(KEY_FALLBACK, json).apply()
        }
        loaded = true
        _state.value = config
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enc = prefs.getString(KEY_ENC, null)
            val raw = if (!enc.isNullOrBlank()) {
                runCatching { decrypt(enc) }.getOrNull()
            } else {
                prefs.getString(KEY_FALLBACK, null)
            }
            _state.value = InboxConfig.fromJson(raw)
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

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val bytes = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + bytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(bytes, 0, combined, 1 + iv.size, bytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val bytes = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }
}

object InboxNoteService {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 组装发送到 inBox 笔记的 JSON 请求体（严格遵循 content ≤ 3000 字符 + 可选 title）。
     */
    internal fun buildPayload(
        title: String,
        bodyMarkdown: String,
        tags: List<Tag> = emptyList(),
    ): JSONObject {
        val cleanTitle = title.trim()
        val tagLine = tags
            .mapNotNull { it.path.trim().takeIf { p -> p.isNotBlank() } }
            .distinct()
            .joinToString(" ") { "#$it" }
        val combined = buildString {
            if (bodyMarkdown.isNotBlank()) {
                append(bodyMarkdown.trim())
            } else if (cleanTitle.isNotBlank()) {
                append(cleanTitle)
            }
            if (tagLine.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(tagLine)
            }
        }.take(InboxConfig.MAX_CONTENT_LENGTH)

        return JSONObject().apply {
            put("content", combined)
            if (cleanTitle.isNotBlank()) {
                put("title", cleanTitle.take(120))
            }
        }
    }

    /**
     * 解析 inBox 笔记响应（code == 0 为成功，非 0 失败）。
     */
    internal fun parseResponse(httpCode: Int, rawBody: String): Result<String> {
        if (httpCode !in 200..299) {
            return Result.failure(IllegalStateException("inBox 接口请求失败（HTTP $httpCode）"))
        }
        return runCatching {
            val obj = JSONObject(rawBody)
            val code = obj.optInt("code", -1)
            val msg = obj.optString("msg").ifBlank { obj.optString("message") }
            if (code == 0) {
                msg.ifBlank { "已提交，请打开 inBox 查看笔记" }
            } else {
                error(msg.ifBlank { "发送失败（错误码：$code）" })
            }
        }
    }

    suspend fun sendNote(
        context: Context,
        note: Note,
        contentMarkdown: String,
        tags: List<Tag>,
    ): Result<String> = withContext(Dispatchers.IO) {
        val cfg = InboxConfigStore.load(context)
        val endpoint = cfg.resolvedEndpoint()
        if (endpoint.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("请先在「设置 → 生态互联 → inBox 笔记」中配置专属 API 地址"),
            )
        }
        val payload = buildPayload(
            title = note.title,
            bodyMarkdown = contentMarkdown,
            tags = tags,
        )
        if (payload.optString("content").isBlank()) {
            return@withContext Result.failure(IllegalStateException("笔记内容为空，无法发送到 inBox 笔记"))
        }
        runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json; charset=utf-8")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                parseResponse(resp.code, body).getOrThrow()
            }
        }
    }
}
