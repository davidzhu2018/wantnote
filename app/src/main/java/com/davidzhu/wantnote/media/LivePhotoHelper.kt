package com.davidzhu.wantnote.media

import com.davidzhu.wantnote.data.MediaStorage
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 0.26.1：Android 实况照片（Live Photo / Motion Photo）解析与伴生视频管理。
 *
 * 支持：
 * 1. Google / 小米 / 三星 Motion Photo v1（XMP `MicroVideoOffset`）
 * 2. Android Motion Photo v2（XMP `Item:Mime="video/mp4"` + `Item:Length`）
 * 3. 通用 JPEG EOI (`FF D9`) 后附带标准 ISO BMFF (`ftyp`) MP4 流
 */
object LivePhotoHelper {
    private const val LIVE_SUFFIX = ".live.mp4"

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

        // 扫描前 256KB 中的 XMP 元数据
        val headLen = minOf(bytes.size, 256 * 1024)
        val headText = String(bytes, 0, headLen, StandardCharsets.ISO_8859_1)

        // 1. Motion Photo v1: MicroVideoOffset="123456"
        val v1Offset = Regex("""MicroVideoOffset\s*=\s*["'](\d+)["']""")
            .find(headText)?.groupValues?.get(1)?.toIntOrNull()
        if (v1Offset != null && v1Offset in 32 until bytes.size) {
            val start = bytes.size - v1Offset
            if (isMp4FtypBoxAt(bytes, start)) {
                return bytes.copyOfRange(start, bytes.size)
            }
        }

        // 2. Motion Photo v2: video/mp4 + Item:Length="123456"
        val v2Length = Regex("""video/mp4[^>]{0,200}?Length\s*=\s*["'](\d+)["']|Length\s*=\s*["'](\d+)["'][^>]{0,200}?video/mp4""")
            .find(headText)?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull() }
        if (v2Length != null && v2Length in 32 until bytes.size) {
            val start = bytes.size - v2Length
            if (isMp4FtypBoxAt(bytes, start)) {
                return bytes.copyOfRange(start, bytes.size)
            }
        }

        // 3. 通用兜底：查找 JPEG 结束标记 FF D9 之后的 MP4 ftyp 盒
        var i = 0
        while (i < bytes.size - 16) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                val searchStart = i + 2
                val searchEnd = minOf(bytes.size - 12, searchStart + 4096)
                var pos = searchStart
                while (pos < searchEnd) {
                    if (isMp4FtypBoxAt(bytes, pos)) {
                        return bytes.copyOfRange(pos, bytes.size)
                    }
                    pos += 1
                }
            }
            i += 1
        }
        return null
    }

    private fun isMp4FtypBoxAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 12 > bytes.size) return false
        val boxSize = ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
        if (boxSize !in 12..128 || offset + boxSize > bytes.size) return false
        return bytes[offset + 4] == 'f'.code.toByte() &&
            bytes[offset + 5] == 't'.code.toByte() &&
            bytes[offset + 6] == 'y'.code.toByte() &&
            bytes[offset + 7] == 'p'.code.toByte()
    }

    /** 解析某张笔记图片对应的实况视频文件（若存在伴生 .live.mp4 或原图含内嵌 MP4 则返回该视频文件）。 */
    fun resolveLiveVideoFile(media: MediaStorage, imageRelativePath: String): File? {
        if (imageRelativePath.isBlank() || media.isRemote(imageRelativePath)) return null
        val companionRel = companionVideoPath(imageRelativePath)
        val companionFile = media.fileFor(companionRel)
        if (companionFile.exists() && companionFile.length() > 32L) {
            return companionFile
        }
        // 懒提取：若已保存的静图本身是未拆分的 Motion Photo，则自动拆分缓存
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
