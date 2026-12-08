package com.davidzhu.wantnote.data

/**
 * 0.38.3 / 0.38.4：笔记详情五 Tab（原文 / 转录&笔记 / 总结 / 脑图 / 洞察）伴生 MD 笔记标记与解析规范。
 *
 * 每个伴生 Tab（转录、总结、脑图、洞察）均保存为独立的 Markdown 笔记文件，并通过双链 `[[note:parentId]]`
 * 与原文关联；主页删除原文时自动级联删除所有伴生 Tab 的 MD 文件及其引用的附件。
 */
enum class CompanionTabKind(val key: String, val label: String) {
    TRANSCRIPT("transcript", "转录"),
    SUMMARY("summary", "总结"),
    MINDMAP("mindmap", "脑图"),
    INSIGHT("insight", "洞察");

    companion object {
        fun fromKey(raw: String?): CompanionTabKind? =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) }
    }
}

object NoteTabCompanions {
    private val MARKER_REGEX = Regex("""<!--\s*wantnote-tab:(transcript|summary|mindmap|insight):([A-Za-z0-9_-]+)\s*-->""")

    fun markerFor(kind: CompanionTabKind, parentNoteId: String): String =
        "<!-- wantnote-tab:${kind.key}:$parentNoteId -->"

    fun detectCompanionParent(markdown: String?): Pair<CompanionTabKind, String>? {
        if (markdown.isNullOrBlank()) return null
        val m = MARKER_REGEX.find(markdown) ?: return null
        val kind = CompanionTabKind.fromKey(m.groupValues[1]) ?: return null
        val parentId = m.groupValues[2].trim()
        return if (parentId.isNotBlank()) kind to parentId else null
    }

    fun isCompanionOf(markdown: String?, parentNoteId: String, kind: CompanionTabKind? = null): Boolean {
        val detected = detectCompanionParent(markdown) ?: return false
        if (detected.second != parentNoteId) return false
        return kind == null || detected.first == kind
    }

    fun buildCompanionMarkdown(
        kind: CompanionTabKind,
        parentNoteId: String,
        parentTitle: String,
        bodyMarkdown: String,
    ): String {
        val linkToken = NoteLinkCodec.marker(parentNoteId)
        return buildString {
            appendLine(markerFor(kind, parentNoteId))
            appendLine("> 关联原文：$linkToken")
            appendLine()
            append(bodyMarkdown.trim())
            appendLine()
        }
    }

    fun stripCompanionHeader(markdown: String): String {
        return markdown
            .replace(MARKER_REGEX, "")
            .replace(Regex("""^>\s*关联原文：.*$""", RegexOption.MULTILINE), "")
            .trim()
    }

    fun extractMermaidCode(markdown: String): String {
        val body = stripCompanionHeader(markdown)
        val fenced = Regex("""(?is)```mermaid\s*\n(.*?)```""").find(body)?.groupValues?.get(1)?.trim()
        if (!fenced.isNullOrBlank()) return fenced
        val anyFence = Regex("""(?is)```\w*\s*\n(.*?)```""").find(body)?.groupValues?.get(1)?.trim()
        if (!anyFence.isNullOrBlank()) return anyFence
        return body.trim()
    }

    fun wrapMermaidBlock(rawMermaid: String): String {
        val clean = rawMermaid
            .replace(Regex("""(?is)^```mermaid\s*"""), "")
            .replace(Regex("""(?is)^```\s*"""), "")
            .replace(Regex("""(?is)```\s*$"""), "")
            .trim()
        val normalized = if (clean.startsWith("mindmap", ignoreCase = true)) {
            clean
        } else {
            "mindmap\n$clean"
        }
        return "```mermaid\n$normalized\n```"
    }
}
