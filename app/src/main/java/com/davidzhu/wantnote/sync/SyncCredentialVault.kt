@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package com.davidzhu.wantnote.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 0.23.0（P0 安全加固）：WebDAV 密码与 S3 Secret Key 的 Android Keystore 加密存储。
 *
 * 与 [com.davidzhu.wantnote.sync.dinox.DinoxTokenVault] 保持一致的安全标准：
 * - 使用 Android Keystore 内不可导出的 AES-256-GCM 密钥加密；
 * - 私有 SharedPreferences 中仅保存 IV + GCM 密文（Base64），Room `settings` 表不再明文落盘；
 * - 兼容旧版本升级：自动把 Room 中遗留的明文密码迁移进 Keystore 并清空 Room 明文列。
 */
class SyncCredentialVault(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveWebDavPassword(password: String) = saveSecret(KEY_WEBDAV_PASSWORD, password)

    fun loadWebDavPassword(): String = loadSecret(KEY_WEBDAV_PASSWORD).orEmpty()

    fun saveS3SecretKey(secretKey: String) = saveSecret(KEY_S3_SECRET, secretKey)

    fun loadS3SecretKey(): String = loadSecret(KEY_S3_SECRET).orEmpty()

    fun clearAll() {
        prefs.edit().remove(KEY_WEBDAV_PASSWORD).remove(KEY_S3_SECRET).apply()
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
        private const val PREFS_NAME = "wantnote_sync_secure"
        private const val KEY_WEBDAV_PASSWORD = "webdav_password_sealed"
        private const val KEY_S3_SECRET = "s3_secret_sealed"
        private const val KEY_ALIAS = "wantnote_sync_credentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
