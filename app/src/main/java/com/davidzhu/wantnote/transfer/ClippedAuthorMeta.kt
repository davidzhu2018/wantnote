package com.davidzhu.wantnote.transfer

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 0.42.5：网页剪藏发布者元信息（昵称与头像路径/URL），以不可见 HTML 注释形式保存在笔记 Markdown 中，
 * 供朋友圈视图展示原作者头像与昵称，同时在正文预览与摘要中自动隐藏。
 */
data class ClippedAuthorInfo(
    val name: String = "",
    val avatarPath: String = "",
)

object ClippedAuthorMeta {
    private val MARKER_REGEX = Regex("""<!--\s*wantnote-author:\s*([^>]*?)\s*-->""")
    private val LEGACY_SOURCE_REGEX = Regex("""(?m)^>\s*来源：([^·\n]+)·\s*([^·\n\[\]]+?)(?:\s*·|\s*$)""")

    fun encodeMarker(name: String, avatarPath: String): String {
        val cleanName = name.trim().take(60)
        val cleanAvatar = avatarPath.trim()
        if (cleanName.isBlank() && cleanAvatar.isBlank()) return ""
        val parts = ArrayList<String>(2)
        if (cleanName.isNotBlank()) {
            parts += "name=${URLEncoder.encode(cleanName, "UTF-8")}"
        }
        if (cleanAvatar.isNotBlank()) {
            parts += "avatar=${URLEncoder.encode(cleanAvatar, "UTF-8")}"
        }
        return "<!-- wantnote-author: ${parts.joinToString(";")} -->"
    }

    fun parse(markdown: String): ClippedAuthorInfo? {
        if (markdown.isBlank()) return null
        val match = MARKER_REGEX.find(markdown)
        if (match != null) {
            var name = ""
            var avatar = ""
            match.groupValues[1].split(';').forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = pair.substring(0, idx).trim().lowercase()
                    val rawVal = pair.substring(idx + 1).trim()
                    val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal).trim()
                    when (key) {
                        "name" -> name = decoded
                        "avatar" -> avatar = decoded
                    }
                }
            }
            if (name.isNotBlank() || avatar.isNotBlank()) {
                return ClippedAuthorInfo(name = name, avatarPath = avatar)
            }
        }
        // 兼容历史已剪藏笔记：从 "> 来源：平台 · 作者 · [查看原文](...)" 提取作者昵称
        val legacy = LEGACY_SOURCE_REGEX.find(markdown)
        if (legacy != null) {
            val candidate = legacy.groupValues[2].trim()
            if (candidate.isNotBlank() &&
                !candidate.startsWith("时长") &&
                !candidate.startsWith("查看原文") &&
                !candidate.startsWith("http", ignoreCase = true) &&
                !Regex("""^\d{4}[-/年]\d{1,2}""").containsMatchIn(candidate)
            ) {
                return ClippedAuthorInfo(name = candidate, avatarPath = "")
            }
        }
        return null
    }

    fun stripMarker(markdown: String): String {
        if (!markdown.contains("wantnote-author")) return markdown
        return MARKER_REGEX.replace(markdown, "").replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
