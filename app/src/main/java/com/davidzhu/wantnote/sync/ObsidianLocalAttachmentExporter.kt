package com.davidzhu.wantnote.sync

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.davidzhu.wantnote.data.AppStorage
import com.davidzhu.wantnote.data.MediaStorage
import java.io.File
import java.net.URLDecoder
import java.util.Locale

/**
 * 0.39.1：Obsidian / Atomd 本地图片附件同步器。
 *
 * - 推送时扫描笔记 Markdown 中的本地图片附件引用（`![alt](media/...)`、`<img src="media/...">` 等），
 *   将实际本地图片文件复制到目标仓库目录的 `attachments/` 子目录（按文件名去重，不重复创建），
 *   并将笔记中的图片链接改写为仓库内相对路径 `attachments/<filename>`。
 * - 拉取时若笔记中存在 `attachments/<filename>` 且本地 `MediaStorage` 已有 `media/<filename>`，
 *   则反向映射回 `media/<filename>`，保持双向同步内容哈希一致且本机可正常渲染。
 */
internal object ObsidianLocalAttachmentExporter {

    const val ATTACHMENTS_DIR = "attachments"

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg", "avif",
    )

    private val MD_IMAGE_REGEX = Regex("""!\[([^\]]*)\]\(([^)\n]+)\)""")
    private val HTML_IMG_SRC_REGEX = Regex("""(<img\b[^>]*\bsrc=)(["'])([^"']+)(\2[^>]*>)""", RegexOption.IGNORE_CASE)

    data class ExportResult(
        val rewrittenMarkdown: String,
        val exportedCount: Int,
        val referencedAttachmentNames: List<String>,
    )

    class VaultAttachmentSession(
        private val context: Context,
        private val cr: ContentResolver,
        private val treeUri: Uri,
        private val folderRelBase: String,
        private val resolveOrCreateFolder: (relPath: String) -> String?,
        private val listExistingNames: (folderDocId: String) -> Set<String>,
    ) {
        private var initialized = false
        private var attachmentsFolderUri: Uri? = null
        private val existingLowerToName = HashMap<String, String>()

        private fun ensureFolder(): Uri? {
            if (initialized) return attachmentsFolderUri
            initialized = true
            val relAttachments = if (folderRelBase.isBlank()) ATTACHMENTS_DIR else "$folderRelBase/$ATTACHMENTS_DIR"
            val docId = resolveOrCreateFolder(relAttachments) ?: return null
            attachmentsFolderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            listExistingNames(docId).forEach { name ->
                existingLowerToName[name.lowercase(Locale.US)] = name
            }
            return attachmentsFolderUri
        }

        fun exportMarkdown(markdown: String): ExportResult {
            if (markdown.isBlank()) return ExportResult(markdown, 0, emptyList())
            val mediaStorage = MediaStorage(context)
            val baseDirCanonical = runCatching { AppStorage.baseDir(context).canonicalFile }.getOrNull()
            var exportedCount = 0
            val referencedNames = LinkedHashSet<String>()

            val rewritten = rewriteImageReferences(markdown) { rawRef ->
                if (!isLocalImageRef(rawRef)) return@rewriteImageReferences null
                val localFile = resolveLocalImageFile(mediaStorage, baseDirCanonical, rawRef)
                    ?: return@rewriteImageReferences null
                val folderUri = ensureFolder() ?: return@rewriteImageReferences null
                val safeName = sanitizeAttachmentFileName(localFile.name)
                val lower = safeName.lowercase(Locale.US)
                val targetName = existingLowerToName[lower] ?: run {
                    val mime = mimeTypeForImageFileName(safeName)
                    val createdUri = runCatching {
                        DocumentsContract.createDocument(cr, folderUri, mime, safeName)
                    }.getOrNull() ?: return@rewriteImageReferences null
                    val copied = runCatching {
                        localFile.inputStream().use { input ->
                            cr.openOutputStream(createdUri, "wt")?.use { output ->
                                input.copyTo(output)
                            } ?: error("无法打开目标附件输出流")
                        }
                        true
                    }.getOrDefault(false)
                    if (!copied) return@rewriteImageReferences null
                    existingLowerToName[lower] = safeName
                    exportedCount += 1
                    safeName
                }
                referencedNames += targetName
                "$ATTACHMENTS_DIR/$targetName"
            }

            return ExportResult(
                rewrittenMarkdown = rewritten,
                exportedCount = exportedCount,
                referencedAttachmentNames = referencedNames.toList(),
            )
        }
    }

    fun isLocalImageRef(rawRef: String): Boolean {
        val clean = extractPathToken(rawRef)
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.US)
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("data:") || lower.startsWith("blob:") ||
            lower.startsWith("javascript:")
        ) {
            return false
        }
        val withoutQuery = lower.substringBefore('?').substringBefore('#')
        val ext = withoutQuery.substringAfterLast('.', "")
        return ext in IMAGE_EXTENSIONS
    }

    fun extractPathToken(rawRef: String): String {
        var s = rawRef.trim()
        if (s.startsWith("<") && s.endsWith(">") && s.length >= 2) {
            s = s.substring(1, s.length - 1).trim()
        }
        // 兼容 Markdown 可选标题：media/a.jpg "title"
        val spaceQuoteIdx = s.indexOf(" \"")
        if (spaceQuoteIdx > 0) {
            s = s.substring(0, spaceQuoteIdx).trim()
        }
        return runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
    }

    fun sanitizeAttachmentFileName(name: String): String {
        val cleaned = name.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_")
            .trim()
        return cleaned.ifBlank { "image.jpg" }
    }

    fun mimeTypeForImageFileName(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            else -> "image/*"
        }
    }

    fun rewriteImageReferences(
        markdown: String,
        resolver: (rawRef: String) -> String?,
    ): String {
        var out = MD_IMAGE_REGEX.replace(markdown) { m ->
            val alt = m.groupValues[1]
            val inside = m.groupValues[2]
            val titleSuffix = inside.indexOf(" \"").let { idx ->
                if (idx > 0) inside.substring(idx) else ""
            }
            val rawPath = if (titleSuffix.isNotEmpty()) inside.substring(0, inside.length - titleSuffix.length) else inside
            val replacement = resolver(rawPath)
            if (replacement != null) {
                "![$alt]($replacement$titleSuffix)"
            } else {
                m.value
            }
        }
        out = HTML_IMG_SRC_REGEX.replace(out) { m ->
            val prefix = m.groupValues[1]
            val quote = m.groupValues[2]
            val src = m.groupValues[3]
            val suffix = m.groupValues[4]
            val replacement = resolver(src)
            if (replacement != null) {
                "$prefix$quote$replacement$suffix"
            } else {
                m.value
            }
        }
        return out
    }

    fun restoreLocalAttachmentRefsOnPull(
        context: Context,
        markdown: String,
    ): String {
        if (markdown.isBlank() || !markdown.contains(ATTACHMENTS_DIR, ignoreCase = true)) return markdown
        val mediaStorage = MediaStorage(context)
        return rewriteImageReferences(markdown) { rawRef ->
            val clean = extractPathToken(rawRef).removePrefix("./")
            if (clean.startsWith("$ATTACHMENTS_DIR/", ignoreCase = true)) {
                val fileName = clean.substringAfterLast('/')
                val candidate = "media/$fileName"
                val file = mediaStorage.safeFileFor(candidate)
                if (file != null && file.exists() && file.isFile) {
                    candidate
                } else {
                    null
                }
            } else {
                null
            }
        }
    }

    private fun resolveLocalImageFile(
        mediaStorage: MediaStorage,
        baseDirCanonical: File?,
        rawRef: String,
    ): File? {
        val clean = extractPathToken(rawRef)
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        if (clean.isEmpty()) return null

        // 1. file:// 本地路径（仅允许位于应用私有目录内）
        if (clean.startsWith("file://", ignoreCase = true)) {
            val path = runCatching { Uri.parse(clean).path }.getOrNull().orEmpty()
            if (path.isNotBlank() && baseDirCanonical != null) {
                val f = runCatching { File(path).canonicalFile }.getOrNull()
                val basePrefix = baseDirCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
                if (f != null && f.path.startsWith(basePrefix) && f.exists() && f.isFile && f.length() > 0L) {
                    return f
                }
            }
            return null
        }

        // 2. 相对路径（如 media/xxx.jpg 或 ./media/xxx.jpg）
        val rel = clean.removePrefix("./").removePrefix("/")
        val direct = mediaStorage.safeFileFor(rel)
        if (direct != null && direct.exists() && direct.isFile && direct.length() > 0L) {
            return direct
        }
        // 兼容 attachments/xxx.jpg → media/xxx.jpg
        if (rel.startsWith("$ATTACHMENTS_DIR/", ignoreCase = true)) {
            val fallback = mediaStorage.safeFileFor("media/${rel.substringAfterLast('/')}")
            if (fallback != null && fallback.exists() && fallback.isFile && fallback.length() > 0L) {
                return fallback
            }
        }
        return null
    }
}
