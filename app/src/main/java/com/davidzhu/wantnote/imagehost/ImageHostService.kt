package com.davidzhu.wantnote.imagehost

import android.content.Context
import android.util.Base64
import com.davidzhu.wantnote.data.MediaReferenceScanner
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteBlock
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.sync.CloudSyncService
import com.davidzhu.wantnote.sync.S3Client
import com.davidzhu.wantnote.sync.WebDavClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 0.36.6：多图床统一上传与下载引擎。
 *
 * 支持：Dong img、GitHub、S3、码云(Gitee)、S.EE、阿里云 OSS、又拍云、七牛云、腾讯云 COS、WebDAV，
 * 以及直接复用「云同步 → S3 / WebDAV」凭据。
 */
class ImageHostService(
    private val context: Context,
    private val cloudSync: CloudSyncService,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun currentConfig(): ImageHostConfig = ImageHostConfigStore.load(context)

    /** 校验当前图床是否已具备基本上传配置。 */
    suspend fun isReady(config: ImageHostConfig = currentConfig()): Boolean =
        runCatching { validate(config) }.isSuccess

    /** 测试图床连接：上传一张 1×1 透明 PNG 测试图并返回可访问链接。 */
    suspend fun testUpload(config: ImageHostConfig = currentConfig()): Result<String> = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("wantnote-host-test-", ".png", context.cacheDir)
        try {
            tmp.writeBytes(TINY_PNG_BYTES)
            uploadFile(tmp, explicitFileName = "wantnote-test-${System.currentTimeMillis()}.png", configOverride = config)
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 将本地文件上传到当前生效的图床，返回远程访问 URL。 */
    suspend fun uploadFile(
        file: File,
        explicitFileName: String? = null,
        configOverride: ImageHostConfig? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(file.exists() && file.isFile) { "待上传文件不存在" }
            val cfg = configOverride ?: currentConfig()
            validate(cfg)
            val fileName = sanitizeFileName(explicitFileName ?: file.name)
            val objectPath = buildObjectPath(cfg.pathPrefix, fileName)

            when {
                cfg.useSyncS3AsImageHost -> uploadViaSyncS3(file, objectPath, cfg)
                cfg.useSyncWebDavAsImageHost -> uploadViaSyncWebDav(file, objectPath, cfg)
                else -> when (cfg.hostType) {
                    ImageHostType.S3 -> uploadViaS3(
                        file = file,
                        objectPath = objectPath,
                        endpoint = cfg.s3Endpoint,
                        bucket = cfg.s3Bucket,
                        region = cfg.s3Region,
                        accessKey = cfg.s3AccessKey,
                        secretKey = cfg.s3SecretKey,
                        customDomain = cfg.customDomain,
                    )
                    ImageHostType.ALIYUN_OSS -> {
                        val region = cfg.aliyunRegion.trim().ifBlank { "oss-cn-hangzhou" }
                        val ep = if (region.startsWith("http")) region else "https://$region.aliyuncs.com"
                        val defaultDomain = "https://${cfg.aliyunBucket.trim()}.$region.aliyuncs.com"
                        uploadViaS3(
                            file = file,
                            objectPath = objectPath,
                            endpoint = ep,
                            bucket = cfg.aliyunBucket,
                            region = region.removePrefix("oss-").ifBlank { "cn-hangzhou" },
                            accessKey = cfg.aliyunAccessKey,
                            secretKey = cfg.aliyunSecretKey,
                            customDomain = cfg.customDomain.ifBlank { defaultDomain },
                        )
                    }
                    ImageHostType.TENCENT_COS -> {
                        val region = cfg.tencentRegion.trim().ifBlank { "ap-guangzhou" }
                        val ep = if (region.startsWith("http")) region else "https://cos.$region.myqcloud.com"
                        val defaultDomain = "https://${cfg.tencentBucket.trim()}.cos.$region.myqcloud.com"
                        uploadViaS3(
                            file = file,
                            objectPath = objectPath,
                            endpoint = ep,
                            bucket = cfg.tencentBucket,
                            region = region,
                            accessKey = cfg.tencentSecretId,
                            secretKey = cfg.tencentSecretKey,
                            customDomain = cfg.customDomain.ifBlank { defaultDomain },
                        )
                    }
                    ImageHostType.GITHUB -> uploadViaGitHub(file, objectPath, cfg)
                    ImageHostType.GITEE -> uploadViaGitee(file, objectPath, cfg)
                    ImageHostType.S_EE -> uploadViaSee(file, fileName, cfg)
                    ImageHostType.UPYUN -> uploadViaUpyun(file, objectPath, cfg)
                    ImageHostType.QINIU -> uploadViaQiniu(file, objectPath, cfg)
                    ImageHostType.DONG_IMG -> uploadViaDongImg(file, fileName, cfg)
                    ImageHostType.WEBDAV -> uploadViaWebDav(
                        file = file,
                        objectPath = objectPath,
                        url = cfg.webdavUrl,
                        username = cfg.webdavUsername,
                        password = cfg.webdavPassword,
                        publicDomain = cfg.customDomain,
                    )
                }
            }
        }
    }

    /** 将字节流先写临时文件再上传图床，便于剪藏流式调用。 */
    suspend fun uploadStream(
        input: java.io.InputStream,
        extension: String,
        maxBytes: Long,
        configOverride: ImageHostConfig? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val ext = extension.trim().trimStart('.').ifBlank { "bin" }
        val tmp = File.createTempFile("wantnote-clip-", ".$ext", context.cacheDir)
        try {
            var total = 0L
            tmp.outputStream().use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) return@withContext Result.failure(IllegalArgumentException("文件超过大小上限"))
                    out.write(buf, 0, n)
                }
            }
            if (total <= 0L) return@withContext Result.failure(IllegalArgumentException("空文件"))
            val name = "${UUID.randomUUID().toString().replace("-", "").take(16)}.$ext"
            uploadFile(tmp, explicitFileName = name, configOverride = configOverride)
        } finally {
            runCatching { tmp.delete() }
        }
    }

    /** 若该远程链接属于当前已配置的 WebDAV 图床地址，返回对应的 Basic Auth Header，便于本机预览与下载回本地。 */
    suspend fun authHeaderForRemoteUrl(url: String): String? {
        val cfg = currentConfig()
        val (davUrl, user, pass) = if (cfg.useSyncWebDavAsImageHost) {
            val s = runCatching { cloudSync.resolvedSettings() }.getOrNull() ?: return null
            Triple(s.webdavUrl.trim(), s.webdavUsername.trim(), s.webdavPassword)
        } else if (cfg.hostType == ImageHostType.WEBDAV) {
            Triple(cfg.webdavUrl.trim(), cfg.webdavUsername.trim(), cfg.webdavPassword)
        } else {
            return null
        }
        if (davUrl.isBlank() || user.isBlank()) return null
        val normalizedBase = davUrl.trimEnd('/')
        if (url.startsWith(normalizedBase, ignoreCase = true)) {
            return Credentials.basic(user, pass, StandardCharsets.UTF_8)
        }
        return null
    }

    /** 将远程图床链接下载到本地 MediaStorage，返回本地相对路径（media/...）。 */
    suspend fun downloadToLocal(url: String, media: MediaStorage): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val reqBuilder = Request.Builder()
                .url(url.trim())
                .header("User-Agent", "Mozilla/5.0 (Android; WantNote)")
            authHeaderForRemoteUrl(url)?.let { reqBuilder.header("Authorization", it) }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("下载远程附件失败（HTTP ${resp.code}）")
                }
                val stream = resp.body?.byteStream() ?: throw IllegalStateException("远端响应为空")
                val ext = guessExtensionFromUrlAndMime(url, resp.header("Content-Type"))
                media.saveStream(stream, ext, maxBytes = 200L * 1024 * 1024)
                    ?: throw IllegalStateException("保存本地附件失败")
            }
        }
    }

    private suspend fun validate(cfg: ImageHostConfig) {
        when {
            cfg.useSyncS3AsImageHost -> {
                val s = cloudSync.resolvedSettings()
                require(s.s3Endpoint.isNotBlank() && s.s3Bucket.isNotBlank() && s.s3AccessKey.isNotBlank() && s.s3SecretKey.isNotBlank()) {
                    "请先在「备份与同步 → 云同步 → S3」填写完整 S3 凭据"
                }
            }
            cfg.useSyncWebDavAsImageHost -> {
                val s = cloudSync.resolvedSettings()
                require(s.webdavUrl.isNotBlank() && s.webdavUsername.isNotBlank() && s.webdavPassword.isNotBlank()) {
                    "请先在「备份与同步 → 云同步 → WebDAV」填写完整 WebDAV 凭据"
                }
            }
            else -> when (cfg.hostType) {
                ImageHostType.S3 -> require(
                    cfg.s3Endpoint.isNotBlank() && cfg.s3Bucket.isNotBlank() &&
                        cfg.s3AccessKey.isNotBlank() && cfg.s3SecretKey.isNotBlank(),
                ) { "请完整填写 S3 Endpoint、Bucket、Access Key 与 Secret Key" }
                ImageHostType.ALIYUN_OSS -> require(
                    cfg.aliyunBucket.isNotBlank() && cfg.aliyunAccessKey.isNotBlank() && cfg.aliyunSecretKey.isNotBlank(),
                ) { "请完整填写阿里云 OSS Bucket、AccessKey ID 与 AccessKey Secret" }
                ImageHostType.TENCENT_COS -> require(
                    cfg.tencentBucket.isNotBlank() && cfg.tencentSecretId.isNotBlank() && cfg.tencentSecretKey.isNotBlank(),
                ) { "请完整填写腾讯云 COS Bucket、SecretId 与 SecretKey" }
                ImageHostType.GITHUB -> require(
                    cfg.githubRepo.contains('/') && cfg.githubToken.isNotBlank(),
                ) { "请填写 GitHub 仓库（owner/repo）与 Personal Access Token" }
                ImageHostType.GITEE -> require(
                    cfg.giteeRepo.contains('/') && cfg.giteeToken.isNotBlank(),
                ) { "请填写码云仓库（owner/repo）与私人令牌" }
                ImageHostType.S_EE -> require(cfg.seeToken.isNotBlank()) { "请填写 S.EE API Token" }
                ImageHostType.UPYUN -> require(
                    cfg.upyunBucket.isNotBlank() && cfg.upyunOperator.isNotBlank() &&
                        cfg.upyunPassword.isNotBlank() && cfg.customDomain.isNotBlank(),
                ) { "请填写又拍云服务名、操作员、密码与加速域名" }
                ImageHostType.QINIU -> require(
                    cfg.qiniuAccessKey.isNotBlank() && cfg.qiniuSecretKey.isNotBlank() &&
                        cfg.qiniuBucket.isNotBlank() && cfg.customDomain.isNotBlank(),
                ) { "请填写七牛云 AccessKey、SecretKey、存储空间与访问域名" }
                ImageHostType.DONG_IMG -> require(cfg.dongImgEndpoint.isNotBlank()) { "请填写 Dong img 上传接口地址" }
                ImageHostType.WEBDAV -> require(
                    cfg.webdavUrl.isNotBlank() && cfg.webdavUsername.isNotBlank() && cfg.webdavPassword.isNotBlank(),
                ) { "请完整填写 WebDAV 服务器地址、用户名与密码" }
            }
        }
    }

    private suspend fun uploadViaSyncS3(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val s = cloudSync.resolvedSettings()
        val combinedPrefix = listOf(s.s3Prefix.trim('/'), objectPath.trimStart('/'))
            .filter { it.isNotBlank() }
            .joinToString("/")
        return uploadViaS3(
            file = file,
            objectPath = combinedPrefix,
            endpoint = s.s3Endpoint,
            bucket = s.s3Bucket,
            region = s.s3Region,
            accessKey = s.s3AccessKey,
            secretKey = s.s3SecretKey,
            customDomain = cfg.syncS3PublicDomain.ifBlank { cfg.customDomain },
        )
    }

    private suspend fun uploadViaSyncWebDav(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val s = cloudSync.resolvedSettings()
        return uploadViaWebDav(
            file = file,
            objectPath = objectPath,
            url = s.webdavUrl,
            username = s.webdavUsername,
            password = s.webdavPassword,
            publicDomain = cfg.syncWebDavPublicDomain.ifBlank { cfg.customDomain },
        )
    }

    private fun uploadViaS3(
        file: File,
        objectPath: String,
        endpoint: String,
        bucket: String,
        region: String,
        accessKey: String,
        secretKey: String,
        customDomain: String,
    ): String {
        val client = S3Client(
            endpoint = endpoint,
            bucket = bucket.trim(),
            region = region.trim().ifBlank { "us-east-1" },
            accessKey = accessKey.trim(),
            secretKey = secretKey,
            prefix = "",
        )
        val cleanPath = objectPath.trimStart('/')
        client.putFile(cleanPath, file)
        return buildS3PublicUrl(endpoint, bucket.trim(), cleanPath, customDomain)
    }

    private fun uploadViaWebDav(
        file: File,
        objectPath: String,
        url: String,
        username: String,
        password: String,
        publicDomain: String,
    ): String {
        val client = WebDavClient(url.trim(), username.trim(), password)
        val cleanPath = objectPath.trimStart('/')
        val parent = cleanPath.substringBeforeLast('/', "")
        if (parent.isNotBlank()) client.ensureFolder(parent)
        client.put(cleanPath, file)
        return if (publicDomain.isNotBlank()) {
            joinDomainAndPath(publicDomain, cleanPath)
        } else {
            client.join(cleanPath)
        }
    }

    private fun uploadViaGitHub(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val repo = cfg.githubRepo.trim().trim('/')
        val branch = cfg.githubBranch.trim().ifBlank { "main" }
        val cleanPath = objectPath.trimStart('/')
        val encodedPath = cleanPath.split('/').joinToString("/") { encodeSegment(it) }
        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val bodyJson = JSONObject().apply {
            put("message", "upload via WantNote: ${file.name}")
            put("content", b64)
            put("branch", branch)
        }.toString()
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/contents/$encodedPath")
            .put(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Authorization", "Bearer ${cfg.githubToken.trim()}")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "WantNote")
            .build()
        http.newCall(req).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("GitHub 上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            if (cfg.customDomain.isNotBlank()) {
                return joinDomainAndPath(cfg.customDomain, cleanPath)
            }
            val downloadUrl = runCatching {
                JSONObject(respText).optJSONObject("content")?.optString("download_url")
            }.getOrNull()
            return downloadUrl?.takeIf { it.isNotBlank() }
                ?: "https://raw.githubusercontent.com/$repo/$branch/$encodedPath"
        }
    }

    private fun uploadViaGitee(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val repo = cfg.giteeRepo.trim().trim('/')
        val branch = cfg.giteeBranch.trim().ifBlank { "master" }
        val cleanPath = objectPath.trimStart('/')
        val encodedPath = cleanPath.split('/').joinToString("/") { encodeSegment(it) }
        val b64 = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val bodyJson = JSONObject().apply {
            put("access_token", cfg.giteeToken.trim())
            put("content", b64)
            put("message", "upload via WantNote: ${file.name}")
            put("branch", branch)
        }.toString()
        val req = Request.Builder()
            .url("https://gitee.com/api/v5/repos/$repo/contents/$encodedPath")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", "WantNote")
            .build()
        http.newCall(req).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("码云上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            if (cfg.customDomain.isNotBlank()) {
                return joinDomainAndPath(cfg.customDomain, cleanPath)
            }
            val downloadUrl = runCatching {
                JSONObject(respText).optJSONObject("content")?.optString("download_url")
            }.getOrNull()
            return downloadUrl?.takeIf { it.isNotBlank() }
                ?: "https://gitee.com/$repo/raw/$branch/$encodedPath"
        }
    }

    private fun uploadViaSee(file: File, fileName: String, cfg: ImageHostConfig): String {
        val mime = guessMime(fileName)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("smfile", fileName, file.asRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://s.ee/api/v1/file/upload")
            .post(body)
            .header("Authorization", cfg.seeToken.trim())
            .header("User-Agent", "WantNote")
            .build()
        http.newCall(req).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("S.EE 上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            return extractUrlFromJson(respText)
                ?: throw IllegalStateException("S.EE 响应未包含图片链接：${respText.take(160)}")
        }
    }

    private fun uploadViaUpyun(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val bucket = cfg.upyunBucket.trim()
        val cleanPath = objectPath.trimStart('/')
        val encodedPath = cleanPath.split('/').joinToString("/") { encodeSegment(it) }
        val auth = Credentials.basic(cfg.upyunOperator.trim(), cfg.upyunPassword, StandardCharsets.UTF_8)
        val req = Request.Builder()
            .url("https://v0.api.upyun.com/$bucket/$encodedPath")
            .put(file.asRequestBody("application/octet-stream".toMediaType()))
            .header("Authorization", auth)
            .build()
        http.newCall(req).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("又拍云上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            return joinDomainAndPath(cfg.customDomain, cleanPath)
        }
    }

    private fun uploadViaQiniu(file: File, objectPath: String, cfg: ImageHostConfig): String {
        val cleanKey = objectPath.trimStart('/')
        val token = buildQiniuUploadToken(
            accessKey = cfg.qiniuAccessKey.trim(),
            secretKey = cfg.qiniuSecretKey.trim(),
            bucket = cfg.qiniuBucket.trim(),
            key = cleanKey,
        )
        val uploadEndpoint = cfg.qiniuUploadUrl.trim().ifBlank { "https://upload.qiniup.com" }
        val mime = guessMime(file.name)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("token", token)
            .addFormDataPart("key", cleanKey)
            .addFormDataPart("file", file.name, file.asRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url(uploadEndpoint)
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("七牛云上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            val keyFromResp = runCatching { JSONObject(respText).optString("key") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: cleanKey
            return joinDomainAndPath(cfg.customDomain, keyFromResp)
        }
    }

    private fun uploadViaDongImg(file: File, fileName: String, cfg: ImageHostConfig): String {
        val endpoint = cfg.dongImgEndpoint.trim()
        val field = cfg.dongImgFieldName.trim().ifBlank { "file" }
        val mime = guessMime(fileName)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(field, fileName, file.asRequestBody(mime.toMediaType()))
            .build()
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", "WantNote")
        val token = cfg.dongImgToken.trim()
        if (token.isNotBlank()) {
            val headerVal = if (token.startsWith("Bearer ", ignoreCase = true)) token else "Bearer $token"
            reqBuilder.header("Authorization", headerVal)
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            val respText = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Dong img 上传失败（HTTP ${resp.code}）：${respText.take(160)}")
            }
            return extractUrlFromJson(respText)
                ?: throw IllegalStateException("图床响应未解析到访问链接：${respText.take(160)}")
        }
    }

    companion object {
        // 1x1 透明 PNG 测试字节（67 bytes）
        private val TINY_PNG_BYTES = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
            0x42, 0x60, 0x82.toByte(),
        )

        internal fun buildObjectPath(prefix: String, fileName: String): String {
            val ym = SimpleDateFormat("yyyy/MM", Locale.US).format(Date())
            val cleanPrefix = prefix.trim().trim('/')
            val cleanName = sanitizeFileName(fileName)
            return if (cleanPrefix.isEmpty()) "$ym/$cleanName" else "$cleanPrefix/$ym/$cleanName"
        }

        internal fun sanitizeFileName(raw: String): String {
            val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            val cleaned = base.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            return cleaned.ifBlank { "file_${System.currentTimeMillis()}.bin" }
        }

        internal fun joinDomainAndPath(domain: String, path: String): String {
            val base = domain.trim().let {
                if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
            }.trimEnd('/')
            val cleanPath = path.trimStart('/').split('/').joinToString("/") { encodeSegment(it) }
            return "$base/$cleanPath"
        }

        internal fun buildS3PublicUrl(endpoint: String, bucket: String, objectPath: String, customDomain: String): String {
            if (customDomain.isNotBlank()) return joinDomainAndPath(customDomain, objectPath)
            val epUrl = S3Client.normalizeEndpoint(endpoint)
            val cleanPath = objectPath.trimStart('/').split('/').joinToString("/") { encodeSegment(it) }
            val port = S3Client.portSuffix(epUrl)
            return if (S3Client.isAwsHost(epUrl.host)) {
                "${epUrl.protocol}://$bucket.${epUrl.host}$port/$cleanPath"
            } else {
                "${epUrl.protocol}://${epUrl.host}$port/$bucket/$cleanPath"
            }
        }

        /** 兼容 S.EE / Lsky / Chevereto / Dong img 等常见 JSON 响应提取直链。 */
        internal fun extractUrlFromJson(raw: String): String? {
            return runCatching {
                val root = JSONObject(raw)
                val data = root.optJSONObject("data")
                val links = data?.optJSONObject("links")
                listOfNotNull(
                    links?.optString("url"),
                    data?.optString("url"),
                    root.optString("url"),
                    root.optString("images"),
                ).firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            }.getOrNull()
        }

        internal fun buildQiniuUploadToken(
            accessKey: String,
            secretKey: String,
            bucket: String,
            key: String,
            deadlineEpochSec: Long = System.currentTimeMillis() / 1000L + 3600L,
        ): String {
            val putPolicy = JSONObject().apply {
                put("scope", "$bucket:$key")
                put("deadline", deadlineEpochSec)
            }.toString()
            val encodedPolicy = urlSafeBase64(putPolicy.toByteArray(StandardCharsets.UTF_8))
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(secretKey.toByteArray(StandardCharsets.UTF_8), "HmacSHA1"))
            val sign = urlSafeBase64(mac.doFinal(encodedPolicy.toByteArray(StandardCharsets.UTF_8)))
            return "$accessKey:$sign:$encodedPolicy"
        }

        private fun urlSafeBase64(bytes: ByteArray): String =
            java.util.Base64.getUrlEncoder().encodeToString(bytes)

        private fun encodeSegment(seg: String): String =
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20").replace("%7E", "~")

        private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp4", "mov" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            else -> "application/octet-stream"
        }

        private fun guessExtensionFromUrlAndMime(url: String, contentType: String?): String {
            val pathExt = runCatching { URL(url).path }.getOrDefault(url)
                .substringAfterLast('/')
                .substringBefore('?')
                .substringAfterLast('.', "")
                .lowercase(Locale.US)
                .takeIf { it.length in 2..5 && it.all { ch -> ch.isLetterOrDigit() } }
            if (pathExt != null) return pathExt
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                "jpeg" in mime || "jpg" in mime -> "jpg"
                "png" in mime -> "png"
                "webp" in mime -> "webp"
                "gif" in mime -> "gif"
                "mp4" in mime -> "mp4"
                "mpeg" in mime || "mp3" in mime -> "mp3"
                "m4a" in mime || "aac" in mime -> "m4a"
                "wav" in mime -> "wav"
                else -> "bin"
            }
        }
    }
}

/** 笔记附件来源状态（用于长按菜单展示）。 */
enum class NoteAttachmentSourceState(val label: String) {
    NONE("无附件"),
    LOCAL("本地"),
    IMAGE_HOST("图床"),
    MIXED("混合（本地+图床）"),
}

data class NoteAttachmentSummary(
    val state: NoteAttachmentSourceState,
    val localPaths: List<String>,
    val remoteUrls: List<String>,
)

data class NoteAttachmentMigrationResult(
    val convertedCount: Int,
    val failedCount: Int,
    val target: AttachmentStorageTarget,
)

/**
 * 0.36.6：单篇笔记附件来源检测与「本地 ↔ 图床」互转迁移器。
 */
object NoteAttachmentMigrator {
    private val MEDIA_LINK_REGEX = Regex("""(!?\[[^\]]*\]\()([^)\s]+)(\))""")
    private val GALLERY_BLOCK_REGEX = Regex("""```gallery\s*\n([\s\S]*?)```""")

    /** 扫描笔记中的本地附件与图床附件（含 Markdown 媒体引用与 gallery 图集块）。 */
    fun inspect(note: Note, blocks: List<NoteBlock>): NoteAttachmentSummary {
        val locals = LinkedHashSet<String>()
        val remotes = LinkedHashSet<String>()

        fun classify(raw: String) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return
            if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
                remotes += trimmed
            } else {
                MediaReferenceScanner.sanitizeRelativePath(trimmed)?.let { locals += it }
            }
        }

        blocks.forEach { b ->
            if (b.mediaPath.isNotBlank()) classify(b.mediaPath)
            if (b.type == "CODE" && b.text.trimStart().startsWith("gallery")) {
                b.text.lineSequence().drop(1).forEach { line -> classify(line) }
            }
        }
        extractFromMarkdown(note.body).forEach { classify(it) }

        val state = when {
            locals.isEmpty() && remotes.isEmpty() -> NoteAttachmentSourceState.NONE
            locals.isNotEmpty() && remotes.isEmpty() -> NoteAttachmentSourceState.LOCAL
            locals.isEmpty() && remotes.isNotEmpty() -> NoteAttachmentSourceState.IMAGE_HOST
            else -> NoteAttachmentSourceState.MIXED
        }
        return NoteAttachmentSummary(
            state = state,
            localPaths = locals.toList(),
            remoteUrls = remotes.toList(),
        )
    }

    internal fun extractFromMarkdown(markdown: String): List<String> {
        val out = LinkedHashSet<String>()
        MEDIA_LINK_REGEX.findAll(markdown).forEach { m ->
            val prefix = m.groupValues[1]
            val target = m.groupValues[2].trim()
            val isImage = prefix.startsWith("!")
            val isMediaLabel = prefix.startsWith("[视频]") || prefix.startsWith("[音频]") ||
                prefix.startsWith("[录音") || prefix.startsWith("[文件")
            if (isImage || isMediaLabel || target.startsWith("media/")) {
                out += target
            }
        }
        GALLERY_BLOCK_REGEX.findAll(markdown).forEach { m ->
            m.groupValues[1].lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { out += it }
        }
        return out.toList()
    }

    /** 将单篇笔记的所有附件迁移至 [target]（图床或本地），并重写笔记 Markdown 引用。 */
    suspend fun migrate(
        noteId: String,
        target: AttachmentStorageTarget,
        repository: NoteRepository,
        media: MediaStorage,
        imageHost: ImageHostService,
        onProgress: (String) -> Unit = {},
    ): Result<NoteAttachmentMigrationResult> = withContext(Dispatchers.IO) {
        runCatching {
            val note = repository.getById(noteId) ?: throw IllegalStateException("笔记不存在")
            val blocks = repository.getBlocks(noteId)
            val content = repository.loadContent(note)
            val summary = inspect(note.copy(body = content), blocks)

            var updated = content
            var converted = 0
            var failed = 0

            if (target == AttachmentStorageTarget.IMAGE_HOST) {
                val paths = summary.localPaths
                if (paths.isEmpty()) {
                    return@runCatching NoteAttachmentMigrationResult(0, 0, target)
                }
                paths.forEachIndexed { idx, rel ->
                    onProgress("正在上传附件到图床 (${idx + 1}/${paths.size})…")
                    val file = media.safeFileFor(rel)
                    if (file == null || !file.exists()) {
                        failed += 1
                    } else {
                        val up = imageHost.uploadFile(file)
                        val url = up.getOrNull()
                        if (url != null) {
                            updated = updated.replace(rel, url)
                            converted += 1
                        } else {
                            failed += 1
                        }
                    }
                }
            } else {
                val urls = summary.remoteUrls
                if (urls.isEmpty()) {
                    return@runCatching NoteAttachmentMigrationResult(0, 0, target)
                }
                urls.forEachIndexed { idx, url ->
                    onProgress("正在下载图床附件到本地 (${idx + 1}/${urls.size})…")
                    val dl = imageHost.downloadToLocal(url, media)
                    val localRel = dl.getOrNull()
                    if (localRel != null) {
                        updated = updated.replace(url, localRel)
                        converted += 1
                    } else {
                        failed += 1
                    }
                }
            }

            if (converted > 0 && updated != content) {
                repository.saveMarkdown(note.id, note.title, updated)
            }
            NoteAttachmentMigrationResult(converted, failed, target)
        }
    }
}
