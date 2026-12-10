package com.davidzhu.wantnote.data

import com.davidzhu.wantnote.media.LivePhotoHelper
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
import com.davidzhu.wantnote.ui.components.PhotoGalleryCodec

/**
 * 0.30.2（P1 同步一致性）：统一媒体引用扫描器。
 *
 * 供云同步 `exportSnapshot`、本地备份与附件清理共用，确保以下 5 类媒体均被完整纳入：
 * 1. 普通块附件（`NoteBlock.mediaPath`）
 * 2. 照片图集（```` ```gallery ```` 代码块内所有图片）
 * 3. 笔记与卡片盒的自定义底纹图片（`Note.backgroundPattern` / `NoteBox.backgroundPattern`）
 * 4. 用户自定义头像（`AppSettings.profileAvatarPath`）
 * 5. 实况照片伴生视频（`<base>.live.mp4`，当磁盘存在时一并收集）
 */
object MediaReferenceScanner {
    fun collectAll(
        notes: List<Note>,
        blocks: List<NoteBlock>,
        boxes: List<NoteBox>,
        settings: AppSettings,
        fileExists: (relativePath: String) -> Boolean = { true },
    ): Set<String> {
        val result = LinkedHashSet<String>()

        fun addIfSafe(raw: String) {
            val safe = sanitizeRelativePath(raw) ?: return
            result += safe
            // 检查实况照片伴生 .live.mp4
            val companion = LivePhotoHelper.companionVideoPath(safe)
            val safeComp = sanitizeRelativePath(companion)
            if (safeComp != null && safeComp != safe && fileExists(safeComp)) {
                result += safeComp
            }
        }

        // 1 & 2. 块级媒体 + gallery 图集
        blocks.forEach { block ->
            if (block.mediaPath.isNotBlank()) {
                addIfSafe(block.mediaPath)
            }
            if (block.type == BlockType.CODE.name && PhotoGalleryCodec.isGalleryCodeBlock(block.text)) {
                PhotoGalleryCodec.parseImagePaths(block.text).forEach { addIfSafe(it) }
            }
        }

        // 3. 笔记与卡片盒自定义底纹图片 + 剪藏发布者本地头像
        notes.forEach { n ->
            if (BoxPatternCatalog.isCustomImage(n.backgroundPattern)) {
                addIfSafe(n.backgroundPattern)
            }
            com.davidzhu.wantnote.transfer.ClippedAuthorMeta.parse(n.body)
                ?.avatarPath
                ?.takeIf { it.isNotBlank() }
                ?.let { addIfSafe(it) }
        }
        boxes.forEach { b ->
            if (BoxPatternCatalog.isCustomImage(b.backgroundPattern)) {
                addIfSafe(b.backgroundPattern)
            }
        }

        // 4. 用户头像
        if (settings.profileAvatarPath.isNotBlank()) {
            addIfSafe(settings.profileAvatarPath)
        }

        return result
    }

    /**
     * 0.30.2（P0 路径穿越防护）：规范化相对路径，拒绝 `..`、空字符、绝对路径与越界段。
     */
    fun sanitizeRelativePath(raw: String): String? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || '\u0000' in trimmed) return null
        if (trimmed.startsWith("/") || trimmed.contains("://")) return null
        // 拒绝 Windows 盘符风格路径（如 C:/...）
        if (trimmed.length >= 2 && trimmed[1] == ':') return null
        val segments = trimmed.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }
}
