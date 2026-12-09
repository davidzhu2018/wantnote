package com.davidzhu.wantnote.sync

import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import java.security.MessageDigest
import java.util.Locale

/**
 * 0.39.1：生态互联统一去重引擎（供所有单向与双向同步服务共用）。
 *
 * - 拉取去重（远端 → 想记）：按标准化「标题+正文指纹」→「正文指纹」→「同盒同标题（可选）」多级匹配，
 *   并在同一次同步中实时注册新建笔记，避免跨卡片盒重复、空白/换行差异导致的重复或远端分页重复。
 * - 推送去重（想记 → 远端）：当本地映射缺失或重新配置规则时，先在远端候选文档中按指纹/标题匹配，
 *   命中则绑定映射并按需更新/跳过，避免在远端重复创建同名同内容文档。
 */
object SyncDeduplicator {

    private val GENERIC_TITLES = setOf(
        "",
        "想记笔记",
        "无标题",
        "无标题笔记",
        "untitled",
        "note",
        "新笔记",
    )

    fun normalizeTitle(title: String): String {
        val stripped = title.trim()
            .removePrefix("#").trim()
            .replace(Regex("\\s+"), " ")
        return stripped.lowercase(Locale.ROOT)
    }

    fun isGenericTitle(normalizedTitle: String): Boolean {
        return normalizedTitle.trim().lowercase(Locale.ROOT) in GENERIC_TITLES
    }

    fun normalizeBody(body: String, title: String = ""): String {
        val lines = body.replace("\r\n", "\n").replace("\r", "\n")
            .split('\n')
            .map { it.trimEnd() }
            .toMutableList()
        val normTitle = normalizeTitle(title)
        if (normTitle.isNotEmpty() && lines.isNotEmpty()) {
            val first = lines.first().trim()
            if (first.startsWith("# ")) {
                if (normalizeTitle(first.removePrefix("# ")) == normTitle) {
                    lines.removeAt(0)
                }
            }
        }
        return lines.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun fingerprint(title: String, body: String): String {
        val normTitle = normalizeTitle(title)
        val normBody = normalizeBody(body, title)
        return sha256Hex24("$normTitle\n---\n$normBody")
    }

    fun bodyFingerprint(body: String, title: String = ""): String {
        val normBody = normalizeBody(body, title)
        val compactLen = normBody.count { !it.isWhitespace() }
        if (compactLen < 16) return ""
        return sha256Hex24(normBody)
    }

    private fun sha256Hex24(input: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
    }

    data class RemoteDocCandidate(
        val remoteId: String,
        val title: String,
        val body: String? = null,
    )

    fun findRemoteDuplicate(
        title: String,
        body: String,
        candidates: List<RemoteDocCandidate>,
        excludeRemoteIds: Set<String> = emptySet(),
    ): RemoteDocCandidate? {
        val pool = candidates.filter { it.remoteId.isNotBlank() && it.remoteId !in excludeRemoteIds }
        if (pool.isEmpty()) return null

        val targetFp = fingerprint(title, body)
        val targetBodyFp = bodyFingerprint(body, title)
        val targetNormTitle = normalizeTitle(title)

        // 1. 标题+正文指纹精确命中
        pool.firstOrNull { cand ->
            !cand.body.isNullOrBlank() && fingerprint(cand.title, cand.body) == targetFp
        }?.let { return it }

        // 2. 正文指纹精确命中（兼容不同平台标题字段与首行差异）
        if (targetBodyFp.isNotEmpty()) {
            pool.firstOrNull { cand ->
                !cand.body.isNullOrBlank() && bodyFingerprint(cand.body, cand.title) == targetBodyFp
            }?.let { return it }
        }

        // 3. 非泛用标题精确命中
        if (!isGenericTitle(targetNormTitle)) {
            pool.firstOrNull { cand ->
                normalizeTitle(cand.title) == targetNormTitle
            }?.let { return it }
        }

        return null
    }

    class LocalNoteIndex {
        private val byBoxFp = LinkedHashMap<Pair<String, String>, MutableList<Note>>()
        private val byGlobalFp = LinkedHashMap<String, MutableList<Note>>()
        private val byBoxBodyFp = LinkedHashMap<Pair<String, String>, MutableList<Note>>()
        private val byGlobalBodyFp = LinkedHashMap<String, MutableList<Note>>()
        private val byBoxTitle = LinkedHashMap<Pair<String, String>, MutableList<Note>>()
        private val byGlobalTitle = LinkedHashMap<String, MutableList<Note>>()

        fun register(note: Note, fullMarkdown: String) {
            if (NoteTabCompanions.isCompanionMarkdown(note.body)) return
            val title = SearchText.displayTitle(note).ifBlank { note.title }
            val body = fullMarkdown.ifBlank { note.body }
            val fp = fingerprint(title, body)
            val bodyFp = bodyFingerprint(body, title)
            val normTitle = normalizeTitle(title)
            val boxKey = note.boxId

            byBoxFp.getOrPut(boxKey to fp) { ArrayList() }.add(note)
            byGlobalFp.getOrPut(fp) { ArrayList() }.add(note)
            if (bodyFp.isNotEmpty()) {
                byBoxBodyFp.getOrPut(boxKey to bodyFp) { ArrayList() }.add(note)
                byGlobalBodyFp.getOrPut(bodyFp) { ArrayList() }.add(note)
            }
            if (!isGenericTitle(normTitle)) {
                byBoxTitle.getOrPut(boxKey to normTitle) { ArrayList() }.add(note)
                byGlobalTitle.getOrPut(normTitle) { ArrayList() }.add(note)
            }
        }

        fun findDuplicate(
            title: String,
            body: String,
            preferredBoxId: String? = null,
            excludeNoteIds: Set<String> = emptySet(),
            matchByTitleInBox: Boolean = false,
            matchByTitleGlobally: Boolean = false,
        ): Note? {
            val fp = fingerprint(title, body)
            val bodyFp = bodyFingerprint(body, title)
            val normTitle = normalizeTitle(title)

            fun pick(list: List<Note>?): Note? = list?.firstOrNull { it.id !in excludeNoteIds }

            if (preferredBoxId != null) {
                pick(byBoxFp[preferredBoxId to fp])?.let { return it }
            }
            pick(byGlobalFp[fp])?.let { return it }

            if (bodyFp.isNotEmpty()) {
                if (preferredBoxId != null) {
                    pick(byBoxBodyFp[preferredBoxId to bodyFp])?.let { return it }
                }
                pick(byGlobalBodyFp[bodyFp])?.let { return it }
            }

            if (!isGenericTitle(normTitle)) {
                if (matchByTitleInBox && preferredBoxId != null) {
                    pick(byBoxTitle[preferredBoxId to normTitle])?.let { return it }
                }
                if (matchByTitleGlobally) {
                    pick(byGlobalTitle[normTitle])?.let { return it }
                }
            }
            return null
        }

        companion object {
            suspend fun build(
                notes: List<Note>,
                loadContent: suspend (Note) -> String,
            ): LocalNoteIndex {
                val index = LocalNoteIndex()
                notes.forEach { n ->
                    if (!NoteTabCompanions.isCompanionMarkdown(n.body)) {
                        val content = runCatching { loadContent(n) }.getOrNull().orEmpty().ifBlank { n.body }
                        index.register(n, content)
                    }
                }
                return index
            }
        }
    }
}
