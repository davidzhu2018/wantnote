package com.davidzhu.wantnote.media

import com.davidzhu.wantnote.data.MediaStorage
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 0.26.2：Android 实况照片（Live Photo / Motion Photo）解析与伴生视频管理。
 *
 * 兼容：
 * 1. Google / 小米 / 三星 Motion Photo v1（XMP `MicroVideoOffset`）
 * 2. Android / VIVO Motion Photo v2（XMP `Item:Mime="video/mp4"` + `Item:Length`）
 * 3. VIVO / OPPO / 华为等私有尾部附加 MP4 流（全文件扫描视频 `ftyp` 盒，不受 4KB 偏移限制）
 */
object LivePhotoHelper {
    private const val LIVE_SUFFIX = ".live.mp4"
    private val VIDEO_FTYP_BRANDS = setOf(
        "isom", "iso2", "mp41", "mp42", "avc1", "m4v ", "qt  ", "3gp4", "3gp5", "3gp6", "mp71", "vivo",
    )

    fun companionVideoPath(imageRelativePath: String): String {
        val clean = imageRelativePath.trim()
        val dot = clean.lastIndexOf('.')
        val base = if (dot > clean.lastIndexOf('/')) clean.substring(0, dot) else clean
        return "$base$LIVE_SUFFIX"
    }

    fun isLiveCompanion(relativePath: String): Boolean {
        return relativePath.trim().endsWith(LIVE_SUFFIX, ignoreCase = true)
    }

    /** 从实况照片原始字节中提取内嵌 MP4 视频字节；若为普通静图则返回 null。 */
    fun extractEmbeddedMp4(bytes: ByteArray): ByteArray? {
        if (bytes.size < 64) return null

        // 1. 扫描文件前 512KB 与后 512KB 中的 XMP 元数据
        val headText = String(bytes, 0, minOf(bytes.size, 512 * 1024), StandardCharsets.ISO_8859_1)
        val tailStart = (bytes.size - 512 * 1024).coerceAtLeast(0)
        val tailText = if (tailStart > 0) {
            String(bytes, tailStart, bytes.size - tailStart, StandardCharsets.ISO_8859_1)
        } else {
            ""
        }
        val metaTexts = listOf(headText, tailText)

        // Motion Photo v1: MicroVideoOffset="123456"
        for (meta in metaTexts) {
            val v1Offset = Regex("""MicroVideoOffset\s*=\s*["'](\d+)["']""")
                .find(meta)?.groupValues?.get(1)?.toIntOrNull()
            if (v1Offset != null && v1Offset in 32 until bytes.size) {
                val start = bytes.size - v1Offset
                if (isVideoFtypBoxAt(bytes, start)) {
                    return bytes.copyOfRange(start, bytes.size)
                }
            }
        }

        // Motion Photo v2: video/mp4 + Item:Length="123456"
        for (meta in metaTexts) {
            val v2Length = Regex("""video/mp4[^>]{0,240}?Length\s*=\s*["'](\d+)["']|Length\s*=\s*["'](\d+)["'][^>]{0,240}?video/mp4""")
                .find(meta)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() }
            if (v2Length != null && v2Length in 32 until bytes.size) {
                val start = bytes.size - v2Length
                if (isVideoFtypBoxAt(bytes, start)) {
                    return bytes.copyOfRange(start, bytes.size)
                }
            }
        }

        // 2. 通用扫描（兼容 VIVO / OPPO / 华为等）：跳过文件开头 32 字节（避免 HEIC 自身主 ftyp），
        //    查找内嵌的视频 MP4 `ftyp` 盒（不限制 FF D9 后的距离）。
        var pos = 32
        while (pos <= bytes.size - 16) {
            if (bytes[pos + 4] == 'f'.code.toByte() &&
                bytes[pos + 5] == 't'.code.toByte() &&
                bytes[pos + 6] == 'y'.code.toByte() &&
                bytes[pos + 7] == 'p'.code.toByte() &&
                isVideoFtypBoxAt(bytes, pos)
            ) {
                return bytes.copyOfRange(pos, bytes.size)
            }
            pos += 1
        }
        return null
    }

    private fun isVideoFtypBoxAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 12 > bytes.size) return false
        val boxSize = ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
        if (boxSize !in 16..512 || offset + boxSize > bytes.size) return false
        if (bytes[offset + 4] != 'f'.code.toByte() ||
            bytes[offset + 5] != 't'.code.toByte() ||
            bytes[offset + 6] != 'y'.code.toByte() ||
            bytes[offset + 7] != 'p'.code.toByte()
        ) {
            return false
        }
        val brand = String(bytes, offset + 8, 4, StandardCharsets.US_ASCII).lowercase()
        return brand in VIDEO_FTYP_BRANDS
    }

    /** 解析某张笔记图片对应的实况视频文件（若存在伴生 .live.mp4 或原图含内嵌 MP4 则返回该视频文件）。 */
    fun resolveLiveVideoFile(media: MediaStorage, imageRelativePath: String): File? {
        if (imageRelativePath.isBlank() || media.isRemote(imageRelativePath)) return null
        val companionRel = companionVideoPath(imageRelativePath)
        val companionFile = media.fileFor(companionRel)
        if (companionFile.exists() && companionFile.length() > 32L) {
            return companionFile
        }
        val imgFile = media.fileFor(imageRelativePath)
        if (!imgFile.exists() || imgFile.length() <= 64L || imgFile.length() > 40L * 1024L * 1024L) {
            return null
        }
        val mp4 = runCatching { extractEmbeddedMp4(imgFile.readBytes()) }.getOrNull() ?: return null
        return runCatching {
            companionFile.parentFile?.mkdirs()
            companionFile.writeBytes(mp4)
            companionFile
        }.getOrNull()
    }
}
