package com.davidzhu.wantnote.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

class MediaStorage(private val context: Context) {
    private val root: File
        get() = AppStorage.baseDir(context)

    private val mediaDir: File
        get() = File(root, "media").apply { mkdirs() }

    private val previewCache = LruCache<String, Bitmap>(32)

    fun fileFor(relativePath: String): File {
        return safeFileFor(relativePath) ?: File(root, relativePath.trimStart('/', '\\'))
    }

    /**
     * 0.30.2（P0 路径穿越防护）：校验相对路径与规范化路径均严格落在 root 目录内，越界返回 null。
     */
    fun safeFileFor(relativePath: String): File? {
        val clean = MediaReferenceScanner.sanitizeRelativePath(relativePath) ?: return null
        val baseCanonical = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val targetCanonical = runCatching { File(baseCanonical, clean).canonicalFile }.getOrNull() ?: return null
        val basePrefix = baseCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
        return if (targetCanonical.path.startsWith(basePrefix)) targetCanonical else null
    }

    fun importImage(uri: Uri, compress: Boolean): String {
        // 0.26.1：先检测是否为实况照片（Motion Photo），若是则提取内嵌 MP4 保存为伴生 .live.mp4
        val embeddedMp4 = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = readBytesBounded(stream, 40L * 1024L * 1024L) ?: return@use null
                com.davidzhu.wantnote.media.LivePhotoHelper.extractEmbeddedMp4(raw)
            }
        }.getOrNull()
        val relPath = if (compress) {
            importCompressedImage(uri)
        } else {
            copyRaw(uri, guessExtension(uri, "jpg"))
        }
        if (embeddedMp4 != null) {
            runCatching {
                val companion = fileFor(com.davidzhu.wantnote.media.LivePhotoHelper.companionVideoPath(relPath))
                companion.parentFile?.mkdirs()
                companion.writeBytes(embeddedMp4)
            }
        }
        return relPath
    }

    private fun readBytesBounded(input: java.io.InputStream, maxBytes: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun importVideo(uri: Uri, compress: Boolean = false): String {
        // Full transcode is not implemented in this package; the flag is
        // accepted so callers honor the setting. The source file is copied.
        return copyRaw(uri, guessExtension(uri, "mp4"))
    }

    fun importFile(uri: Uri): String {
        return copyRaw(uri, guessExtension(uri, "bin"))
    }

    /** 0.24.0：按已知文件名推断扩展名导入本地文件，保留音频/文档后缀。 */
    fun importFileWithName(uri: Uri, displayName: String): String {
        val extFromName = displayName.substringAfterLast('.', "")
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .takeIf { it.isNotBlank() && it.length <= 10 }
        val ext = extFromName ?: guessExtension(uri, "bin")
        return copyRaw(uri, ext)
    }

    /** 0.24.0：为录音等场景分配新的媒体相对路径与目标文件。 */
    fun createNewMediaFile(extension: String): Pair<String, File> {
        val cleanExt = extension.trim().removePrefix(".").lowercase().ifBlank { "aac" }
        val name = "${UUID.randomUUID()}.$cleanExt"
        val dest = File(mediaDir, name)
        return "media/$name" to dest
    }

    /** 0.24.2：将内存中的图片/二进制字节直接保存到媒体目录（用于网页/微信公众号剪藏图片本地化）。 */
    /** 0.36.9：从 Uri 解码并按 EXIF 校正方向、缩放到 maxSide，供裁剪弹窗使用。 */
    fun decodeUriForCrop(uri: Uri, maxSide: Int = 2048): Bitmap? {
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return null
        val rotated = applyExifRotation(uri, raw)
        val scaled = scaleDown(rotated, maxSide)
        if (scaled !== rotated) rotated.recycle()
        return scaled
    }

    /** 0.36.9：将裁剪后的 Bitmap 压缩为 JPEG 并写入 media/ 目录。 */
    fun saveBitmap(bitmap: Bitmap, quality: Int = 90): String {
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return saveBytes(out.toByteArray(), "jpg")
    }

    fun saveBytes(bytes: ByteArray, extension: String): String {
        val (relPath, dest) = createNewMediaFile(extension)
        dest.writeBytes(bytes)
        return relPath
    }

    /** 0.25.1：流式保存大体积音频/视频附件至媒体目录，超出 maxBytes 或为空时自动清理并返回 null。 */
    fun saveStream(input: java.io.InputStream, extension: String, maxBytes: Long): String? {
        val (relPath, dest) = createNewMediaFile(extension)
        var total = 0L
        return try {
            dest.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) {
                        dest.delete()
                        return null
                    }
                    out.write(buf, 0, n)
                }
            }
            if (total <= 0L) {
                dest.delete()
                null
            } else {
                relPath
            }
        } catch (_: Exception) {
            runCatching { dest.delete() }
            null
        }
    }

    private fun copyRaw(uri: Uri, extension: String): String {
        val name = "${UUID.randomUUID()}.$extension"
        val dest = File(mediaDir, name)
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法读取所选文件" }
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        return "media/$name"
    }

    private fun importCompressedImage(uri: Uri): String {
        val source = context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法读取所选图片" }
            BitmapFactory.decodeStream(input)
        }
        requireNotNull(source) { "无法解码所选图片" }
        val rotated = applyExifRotation(uri, source)
        val scaled = scaleDown(rotated, 1600)
        val name = "${UUID.randomUUID()}.jpg"
        val dest = File(mediaDir, name)
        FileOutputStream(dest).use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        }
        if (scaled !== rotated && scaled !== source) scaled.recycle()
        return "media/$name"
    }

    private fun applyExifRotation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val exif = ExifInterface(input)
                exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val scale = maxSide.toFloat() / longest.toFloat()
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    fun decodePreview(relativePath: String, maxSide: Int = 1080): Bitmap? {
        val clean = relativePath.trim()
        if (clean.isEmpty()) return null
        return try {
            val file = safeFileFor(clean) ?: fileFor(clean)
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val longest = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            val safeMax = maxSide.coerceAtLeast(64)
            val sample = Integer.highestOneBit((longest / safeMax).coerceAtLeast(1))
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        } catch (_: Throwable) {
            null
        }
    }

    /** 0.10.0：Markdown 里的远程 http(s) 图片引用。 */
    fun isRemote(path: String): Boolean {
        val lower = path.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private val remoteHttp = okhttp3.OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 0.36.6：可选的远端鉴权头提供器（用于 WebDAV 作为图床时的本机预览鉴权）。 */
    @Volatile
    var remoteAuthHeaderProvider: ((String) -> String?)? = null

    private val remoteFailures = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val remoteFailureBackoffMs = 60_000L

    private fun decodeRemoteBytes(bytes: ByteArray, maxSide: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val longest = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            val safeMax = maxSide.coerceAtLeast(64)
            val sample = Integer.highestOneBit((longest / safeMax).coerceAtLeast(1))
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?.let { scaleDown(it, safeMax) }
                ?.takeIf { !it.isRecycled }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 0.10.0：图片统一入口——本地附件走 [decodePreview]，http(s) URL 走
     * OkHttp 拉取（限 10MB，失败 60 秒内不再重试同一 URL，避免预览反复
     * 打网络）。带 LruCache；必须在工作线程调用。
     */
    fun loadPreview(path: String, maxSide: Int = 1080): Bitmap? {
        if (isRemote(path)) {
            val url = path.trim()
            previewCache.get(url)?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.let { return it }
            remoteFailures[url]?.let { failedAt ->
                if (System.currentTimeMillis() - failedAt < remoteFailureBackoffMs) return null
                remoteFailures.remove(url)
            }
            return try {
                val rb = okhttp3.Request.Builder().url(url)
                remoteAuthHeaderProvider?.invoke(url)?.let { rb.header("Authorization", it) }
                remoteHttp.newCall(rb.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        remoteFailures[url] = System.currentTimeMillis()
                        return null
                    }
                    val bytes = response.body?.bytes()
                    if (bytes == null || bytes.size > 10 * 1024 * 1024) {
                        remoteFailures[url] = System.currentTimeMillis()
                        return null
                    }
                    val bitmap = decodeRemoteBytes(bytes, maxSide)
                    if (bitmap != null) {
                        previewCache.put(url, bitmap)
                    } else {
                        remoteFailures[url] = System.currentTimeMillis()
                    }
                    bitmap
                }
            } catch (_: Throwable) {
                remoteFailures[url] = System.currentTimeMillis()
                null
            }
        }
        return decodePreview(path, maxSide)
    }

    fun decodeThumbnail(relativePath: String, isVideo: Boolean, maxSide: Int = 360): Bitmap? {
        val clean = relativePath.trim()
        if (clean.isEmpty()) return null
        return try {
            if (isRemote(clean)) {
                // 远程图片没有视频帧概念；缩略图 = loadPreview 缩到 maxSide。
                return if (!isVideo) loadPreview(clean, maxSide) else null
            }
            val key = "$clean|$isVideo|$maxSide"
            previewCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
            val decoded = if (isVideo) {
                decodeVideoThumbnail(clean, maxSide)
            } else {
                decodePreview(clean, maxSide)
            }
            if (decoded != null && !decoded.isRecycled) {
                previewCache.put(key, decoded)
                decoded
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun decodeVideoThumbnail(relativePath: String, maxSide: Int = 360): Bitmap? {
        val clean = relativePath.trim()
        if (clean.isEmpty()) return null
        val file = safeFileFor(clean) ?: fileFor(clean)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.frameAtTime
            if (frame == null) null else scaleDown(frame, maxSide)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun guessExtension(uri: Uri, fallback: String): String {
        val type = context.contentResolver.getType(uri).orEmpty().lowercase()
        val fromType = when {
            type.contains("png") -> "png"
            type.contains("jpeg") || type.contains("jpg") -> "jpg"
            type.contains("webp") -> "webp"
            type.contains("gif") -> "gif"
            type.contains("mp4") -> "mp4"
            type.contains("webm") -> "webm"
            type.contains("3gp") -> "3gp"
            type.contains("mkv") -> "mkv"
            else -> null
        }
        if (fromType != null) return fromType
        val path = uri.lastPathSegment.orEmpty()
        val dot = path.lastIndexOf('.')
        if (dot in 0 until path.lastIndex) {
            val ext = path.substring(dot + 1).lowercase().filter { it.isLetterOrDigit() }
            if (ext.isNotEmpty() && ext.length <= 5) return ext
        }
        return fallback
    }

    fun fontsDir(): File = File(root, "fonts").apply { mkdirs() }

    fun importFont(uri: Uri): String {
        val ext = guessExtension(uri, "ttf").lowercase()
        val safeExt = if (ext in setOf("ttf", "otf", "ttc", "otc")) ext else "ttf"
        val name = "${UUID.randomUUID()}.$safeExt"
        val dest = File(fontsDir(), name)
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "无法读取所选字体" }
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        require(dest.length() > 0L) { "字体文件为空" }
        return "fonts/$name"
    }

    fun listMediaFiles(): List<File> {
        val dir = mediaDir
        if (!dir.exists()) return emptyList()
        return dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    }

    fun relativePathOf(file: File): String {
        val root = AppStorage.relativeRoot(context)
        val absolute = file.absolutePath
        return if (absolute.startsWith(root)) absolute.removePrefix(root) else "media/${file.name}"
    }

    fun deleteRelative(relativePath: String): Boolean {
        val file = safeFileFor(relativePath) ?: return false
        return file.exists() && file.delete()
    }

    fun sha256(relativePath: String): String {
        val file = safeFileFor(relativePath) ?: return ""
        if (!file.exists()) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { b -> "%02x".format(b) }
    }

    fun writeIncoming(relativePath: String, input: java.io.InputStream) {
        val dest = safeFileFor(relativePath) ?: throw IllegalArgumentException("非法媒体路径")
        dest.parentFile?.mkdirs()
        dest.outputStream().use { output -> input.copyTo(output) }
    }

    enum class AttachmentKind { FILE, IMAGE, AUDIO, VIDEO }

    data class StoredAttachment(
        val relativePath: String,
        val file: File,
        val kind: AttachmentKind,
        val size: Long,
        val referenced: Boolean,
        val noteIds: List<String>,
        val protectedByProfile: Boolean = false,
    )

    companion object {
        fun kindOf(relativePath: String, blockType: String? = null): AttachmentKind {
            if (blockType == BlockType.IMAGE.name) return AttachmentKind.IMAGE
            if (blockType == BlockType.VIDEO.name) return AttachmentKind.VIDEO
            if (com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(relativePath)) {
                return AttachmentKind.AUDIO
            }
            if (blockType == BlockType.FILE.name) return AttachmentKind.FILE
            val ext = relativePath.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif" -> AttachmentKind.IMAGE
                "mp4", "webm", "3gp", "mkv", "mov", "avi", "m4v" -> AttachmentKind.VIDEO
                else -> AttachmentKind.FILE
            }
        }

        /** 0.25.0：判断某媒体路径是否为用户头像（保护不被「清理未引用附件」误删）。 */
        fun isAvatarProtected(relativePath: String, avatarPath: String): Boolean {
            val cleanAvatar = avatarPath.trim()
            if (cleanAvatar.isEmpty()) return false
            val cleanRel = relativePath.trim()
            if (cleanRel == cleanAvatar) return true
            val relName = cleanRel.substringAfterLast('/')
            val avatarName = cleanAvatar.substringAfterLast('/')
            return relName.isNotEmpty() && relName == avatarName
        }
    }

}
