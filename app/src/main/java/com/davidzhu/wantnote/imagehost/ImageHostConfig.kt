package com.davidzhu.wantnote.imagehost

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 0.36.6：图床类型枚举（覆盖主流对象存储、代码托管、专用图床及 WebDAV）。
 */
enum class ImageHostType(
    val label: String,
    val subtitle: String,
) {
    GITHUB("GitHub", "GitHub 仓库 Contents API + CDN"),
    S3("S3", "AWS S3 / R2 / MinIO 等兼容对象存储"),
    GITEE("码云", "Gitee 仓库 Contents API"),
    S_EE("S.EE", "S.EE (原 SM.MS) 专用图床"),
    ALIYUN_OSS("阿里云", "阿里云 OSS 对象存储"),
    UPYUN("又拍云", "又拍云 USS REST 存储"),
    QINIU("七牛云", "七牛云 Kodo 对象存储"),
    TENCENT_COS("腾讯云", "腾讯云 COS 对象存储"),
    WEBDAV("WebDAV", "WebDAV 目录存储（可配公开反代域名）");

    companion object {
        fun fromStorage(raw: String?): ImageHostType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: S3
    }
}

/** 附件存储位置：本地存储 或 图床存储。 */
enum class AttachmentStorageTarget(val label: String) {
    LOCAL("本地"),
    IMAGE_HOST("图床");

    companion object {
        fun fromStorage(raw: String?): AttachmentStorageTarget =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LOCAL
    }
}

/**
 * 0.36.6：图床全局配置。
 *
 * 支持独立配置 10 种主流图床，也支持直接复用「备份与同步」中的 S3 或 WebDAV 配置。
 */
data class ImageHostConfig(
    val hostType: ImageHostType = ImageHostType.S3,
    /** 笔记内插入的附件默认存到本地还是上传到图床。 */
    val noteAttachmentTarget: AttachmentStorageTarget = AttachmentStorageTarget.LOCAL,
    /** 剪藏附件（图片 / 音频 / 视频）分别配置存本地还是上传到图床。 */
    val clipperImageTarget: AttachmentStorageTarget = AttachmentStorageTarget.LOCAL,
    val clipperAudioTarget: AttachmentStorageTarget = AttachmentStorageTarget.LOCAL,
    val clipperVideoTarget: AttachmentStorageTarget = AttachmentStorageTarget.LOCAL,
    /** 是否将「云同步 → S3」直接作为图床使用。 */
    val useSyncS3AsImageHost: Boolean = false,
    val syncS3PublicDomain: String = "",
    /** 是否将「云同步 → WebDAV」直接作为图床使用。 */
    val useSyncWebDavAsImageHost: Boolean = false,
    val syncWebDavPublicDomain: String = "",
    // 通用字段
    val customDomain: String = "",
    val pathPrefix: String = "wantnote-media",
    // GitHub
    val githubRepo: String = "",
    val githubBranch: String = "main",
    val githubToken: String = "",
    // 码云 Gitee
    val giteeRepo: String = "",
    val giteeBranch: String = "master",
    val giteeToken: String = "",
    // S.EE
    val seeToken: String = "",
    // S3
    val s3Endpoint: String = "",
    val s3Bucket: String = "",
    val s3Region: String = "us-east-1",
    val s3AccessKey: String = "",
    val s3SecretKey: String = "",
    // 阿里云 OSS
    val aliyunRegion: String = "oss-cn-hangzhou",
    val aliyunBucket: String = "",
    val aliyunAccessKey: String = "",
    val aliyunSecretKey: String = "",
    // 腾讯云 COS
    val tencentRegion: String = "ap-guangzhou",
    val tencentBucket: String = "",
    val tencentSecretId: String = "",
    val tencentSecretKey: String = "",
    // 又拍云
    val upyunBucket: String = "",
    val upyunOperator: String = "",
    val upyunPassword: String = "",
    // 七牛云
    val qiniuAccessKey: String = "",
    val qiniuSecretKey: String = "",
    val qiniuBucket: String = "",
    val qiniuUploadUrl: String = "https://upload.qiniup.com",
    // WebDAV
    val webdavUrl: String = "",
    val webdavUsername: String = "",
    val webdavPassword: String = "",
) {
    /** 当前实际生效的图床类型说明（若勾选了复用云同步 S3/WebDAV，优先展示复用来源）。 */
    fun activeHostSummary(): String = when {
        useSyncS3AsImageHost -> "云同步 S3（复用）"
        useSyncWebDavAsImageHost -> "云同步 WebDAV（复用）"
        else -> hostType.label
    }

    /** 0.36.7：判断独立图床配置是否已填写完整必填项（不含云同步复用校验）。 */
    fun hasStandaloneCredentials(): Boolean = when (hostType) {
        ImageHostType.S3 -> s3Endpoint.isNotBlank() && s3Bucket.isNotBlank() && s3AccessKey.isNotBlank() && s3SecretKey.isNotBlank()
        ImageHostType.ALIYUN_OSS -> aliyunBucket.isNotBlank() && aliyunAccessKey.isNotBlank() && aliyunSecretKey.isNotBlank()
        ImageHostType.TENCENT_COS -> tencentBucket.isNotBlank() && tencentSecretId.isNotBlank() && tencentSecretKey.isNotBlank()
        ImageHostType.GITHUB -> githubRepo.contains('/') && githubToken.isNotBlank()
        ImageHostType.GITEE -> giteeRepo.contains('/') && giteeToken.isNotBlank()
        ImageHostType.S_EE -> seeToken.isNotBlank()
        ImageHostType.UPYUN -> upyunBucket.isNotBlank() && upyunOperator.isNotBlank() && upyunPassword.isNotBlank() && customDomain.isNotBlank()
        ImageHostType.QINIU -> qiniuAccessKey.isNotBlank() && qiniuSecretKey.isNotBlank() && qiniuBucket.isNotBlank() && customDomain.isNotBlank()
        ImageHostType.WEBDAV -> webdavUrl.isNotBlank() && webdavUsername.isNotBlank() && webdavPassword.isNotBlank()
    }

    /** 0.36.7：当图床未配置时，将笔记与剪藏的所有附件存储策略安全回退为「本地」。 */
    fun resetTargetsToLocal(): ImageHostConfig = copy(
        noteAttachmentTarget = AttachmentStorageTarget.LOCAL,
        clipperImageTarget = AttachmentStorageTarget.LOCAL,
        clipperAudioTarget = AttachmentStorageTarget.LOCAL,
        clipperVideoTarget = AttachmentStorageTarget.LOCAL,
    )

    fun toJson(): String = JSONObject().apply {
        put("hostType", hostType.name)
        put("noteAttachmentTarget", noteAttachmentTarget.name)
        put("clipperImageTarget", clipperImageTarget.name)
        put("clipperAudioTarget", clipperAudioTarget.name)
        put("clipperVideoTarget", clipperVideoTarget.name)
        put("useSyncS3AsImageHost", useSyncS3AsImageHost)
        put("syncS3PublicDomain", syncS3PublicDomain)
        put("useSyncWebDavAsImageHost", useSyncWebDavAsImageHost)
        put("syncWebDavPublicDomain", syncWebDavPublicDomain)
        put("customDomain", customDomain)
        put("pathPrefix", pathPrefix)
        put("githubRepo", githubRepo)
        put("githubBranch", githubBranch)
        put("githubToken", githubToken)
        put("giteeRepo", giteeRepo)
        put("giteeBranch", giteeBranch)
        put("giteeToken", giteeToken)
        put("seeToken", seeToken)
        put("s3Endpoint", s3Endpoint)
        put("s3Bucket", s3Bucket)
        put("s3Region", s3Region)
        put("s3AccessKey", s3AccessKey)
        put("s3SecretKey", s3SecretKey)
        put("aliyunRegion", aliyunRegion)
        put("aliyunBucket", aliyunBucket)
        put("aliyunAccessKey", aliyunAccessKey)
        put("aliyunSecretKey", aliyunSecretKey)
        put("tencentRegion", tencentRegion)
        put("tencentBucket", tencentBucket)
        put("tencentSecretId", tencentSecretId)
        put("tencentSecretKey", tencentSecretKey)
        put("upyunBucket", upyunBucket)
        put("upyunOperator", upyunOperator)
        put("upyunPassword", upyunPassword)
        put("qiniuAccessKey", qiniuAccessKey)
        put("qiniuSecretKey", qiniuSecretKey)
        put("qiniuBucket", qiniuBucket)
        put("qiniuUploadUrl", qiniuUploadUrl)
        put("webdavUrl", webdavUrl)
        put("webdavUsername", webdavUsername)
        put("webdavPassword", webdavPassword)
    }.toString()

    companion object {
        fun fromJson(raw: String?): ImageHostConfig {
            if (raw.isNullOrBlank()) return ImageHostConfig()
            return runCatching {
                val o = JSONObject(raw)
                val d = ImageHostConfig()
                ImageHostConfig(
                    hostType = ImageHostType.fromStorage(o.optString("hostType", d.hostType.name)),
                    noteAttachmentTarget = AttachmentStorageTarget.fromStorage(o.optString("noteAttachmentTarget", d.noteAttachmentTarget.name)),
                    clipperImageTarget = AttachmentStorageTarget.fromStorage(o.optString("clipperImageTarget", d.clipperImageTarget.name)),
                    clipperAudioTarget = AttachmentStorageTarget.fromStorage(o.optString("clipperAudioTarget", d.clipperAudioTarget.name)),
                    clipperVideoTarget = AttachmentStorageTarget.fromStorage(o.optString("clipperVideoTarget", d.clipperVideoTarget.name)),
                    useSyncS3AsImageHost = o.optBoolean("useSyncS3AsImageHost", d.useSyncS3AsImageHost),
                    syncS3PublicDomain = o.optString("syncS3PublicDomain", d.syncS3PublicDomain),
                    useSyncWebDavAsImageHost = o.optBoolean("useSyncWebDavAsImageHost", d.useSyncWebDavAsImageHost),
                    syncWebDavPublicDomain = o.optString("syncWebDavPublicDomain", d.syncWebDavPublicDomain),
                    customDomain = o.optString("customDomain", d.customDomain),
                    pathPrefix = o.optString("pathPrefix", d.pathPrefix),
                    githubRepo = o.optString("githubRepo", d.githubRepo),
                    githubBranch = o.optString("githubBranch", d.githubBranch),
                    githubToken = o.optString("githubToken", d.githubToken),
                    giteeRepo = o.optString("giteeRepo", d.giteeRepo),
                    giteeBranch = o.optString("giteeBranch", d.giteeBranch),
                    giteeToken = o.optString("giteeToken", d.giteeToken),
                    seeToken = o.optString("seeToken", d.seeToken),
                    s3Endpoint = o.optString("s3Endpoint", d.s3Endpoint),
                    s3Bucket = o.optString("s3Bucket", d.s3Bucket),
                    s3Region = o.optString("s3Region", d.s3Region),
                    s3AccessKey = o.optString("s3AccessKey", d.s3AccessKey),
                    s3SecretKey = o.optString("s3SecretKey", d.s3SecretKey),
                    aliyunRegion = o.optString("aliyunRegion", d.aliyunRegion),
                    aliyunBucket = o.optString("aliyunBucket", d.aliyunBucket),
                    aliyunAccessKey = o.optString("aliyunAccessKey", d.aliyunAccessKey),
                    aliyunSecretKey = o.optString("aliyunSecretKey", d.aliyunSecretKey),
                    tencentRegion = o.optString("tencentRegion", d.tencentRegion),
                    tencentBucket = o.optString("tencentBucket", d.tencentBucket),
                    tencentSecretId = o.optString("tencentSecretId", d.tencentSecretId),
                    tencentSecretKey = o.optString("tencentSecretKey", d.tencentSecretKey),
                    upyunBucket = o.optString("upyunBucket", d.upyunBucket),
                    upyunOperator = o.optString("upyunOperator", d.upyunOperator),
                    upyunPassword = o.optString("upyunPassword", d.upyunPassword),
                    qiniuAccessKey = o.optString("qiniuAccessKey", d.qiniuAccessKey),
                    qiniuSecretKey = o.optString("qiniuSecretKey", d.qiniuSecretKey),
                    qiniuBucket = o.optString("qiniuBucket", d.qiniuBucket),
                    qiniuUploadUrl = o.optString("qiniuUploadUrl", d.qiniuUploadUrl),
                    webdavUrl = o.optString("webdavUrl", d.webdavUrl),
                    webdavUsername = o.optString("webdavUsername", d.webdavUsername),
                    webdavPassword = o.optString("webdavPassword", d.webdavPassword),
                )
            }.getOrDefault(ImageHostConfig())
        }
    }
}

/** 0.36.6：图床配置持久化仓库（全局单例 StateFlow 保证设置页/云同步页/编辑器实时联动）。 */
object ImageHostConfigStore {
    private const val PREFS_NAME = "wantnote_image_host"
    private const val KEY_CONFIG_JSON = "config_json"
    private const val KEY_CONFIG_ENC = "config_json_enc"
    private const val KEY_ALIAS = "wantnote_image_host_aes_v1"

    @Volatile
    private var loaded = false
    private val _config = MutableStateFlow(ImageHostConfig())

    fun observe(context: Context): StateFlow<ImageHostConfig> {
        ensureLoaded(context)
        return _config.asStateFlow()
    }

    fun load(context: Context): ImageHostConfig {
        ensureLoaded(context)
        return _config.value
    }

    fun save(context: Context, config: ImageHostConfig) {
        synchronized(this) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = config.toJson()
            val encrypted = runCatching { encryptWithKeystore(json) }.getOrNull()
            if (encrypted != null) {
                prefs.edit().putString(KEY_CONFIG_ENC, encrypted).remove(KEY_CONFIG_JSON).apply()
            } else {
                prefs.edit().putString(KEY_CONFIG_JSON, json).apply()
            }
            loaded = true
            _config.value = config
        }
    }

    fun update(context: Context, transform: (ImageHostConfig) -> ImageHostConfig): ImageHostConfig {
        synchronized(this) {
            val next = transform(load(context))
            save(context, next)
            return next
        }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val enc = prefs.getString(KEY_CONFIG_ENC, null)
            val rawJson = if (!enc.isNullOrBlank()) {
                runCatching { decryptWithKeystore(enc) }.getOrNull()
            } else {
                prefs.getString(KEY_CONFIG_JSON, null)?.also { legacyPlain ->
                    // 自动迁移旧明文配置到 Keystore 密文
                    runCatching { encryptWithKeystore(legacyPlain) }.getOrNull()?.let { migrated ->
                        prefs.edit().putString(KEY_CONFIG_ENC, migrated).remove(KEY_CONFIG_JSON).apply()
                    }
                }
            }
            _config.value = ImageHostConfig.fromJson(rawJson)
            loaded = true
        }
    }

    private fun getOrCreateKey(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encryptWithKeystore(plain: String): String {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP) + ":" +
            android.util.Base64.encodeToString(ct, android.util.Base64.NO_WRAP)
    }

    private fun decryptWithKeystore(encoded: String): String {
        val parts = encoded.split(':')
        require(parts.size == 2)
        val iv = android.util.Base64.decode(parts[0], android.util.Base64.NO_WRAP)
        val ct = android.util.Base64.decode(parts[1], android.util.Base64.NO_WRAP)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, getOrCreateKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }
}
