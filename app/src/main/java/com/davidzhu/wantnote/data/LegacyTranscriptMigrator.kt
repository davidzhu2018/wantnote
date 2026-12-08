package com.davidzhu.wantnote.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class LegacyTranscriptMigrationState(
    val isRunning: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val currentTitle: String = "",
    val migratedCount: Int = 0,
    val lastResultMessage: String? = null,
    val lastResultId: Long = 0L,
) {
    val progress: Float
        get() = if (total <= 0) 0f else (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

data class ExtractedTranscriptResult(
    val cleanedOriginalMarkdown: String,
    val transcriptBodyMarkdown: String,
    val sectionCount: Int,
)

/**
 * 0.38.4：历史音视频笔记内嵌转录内容的纯逻辑剥离器。
 *
 * 将旧版直接追加在原文 Markdown 里的 `## 语音转录…` / `### 语音转录…` 段落剥离出来，
 * 以便迁移为独立的 `CompanionTabKind.TRANSCRIPT` 双链伴生 `.md` 笔记并展示在「转录&笔记」Tab 中。
 */
object LegacyTranscriptExtractor {
    private val TRANSCRIPT_HEADING_REGEX = Regex(
        pattern = """^(#{2,3})\s*语音转录(?:（[^）\n]*）|\([^)\n]*\))?\s*$""",
    )
    private val ANY_HEADING_REGEX = Regex("""^(#{1,6})\s+.*$""")

    fun extract(markdown: String): ExtractedTranscriptResult? {
        if (markdown.isBlank()) return null
        // 伴生 Tab 笔记本身绝不再做剥离
        if (NoteTabCompanions.detectCompanionParent(markdown) != null) return null

        val lines = markdown.replace("\r\n", "\n").split("\n")
        val keptLines = mutableListOf<String>()
        val extractedSections = mutableListOf<String>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val match = TRANSCRIPT_HEADING_REGEX.matchEntire(line.trim())
            if (match != null) {
                val headingLevel = match.groupValues[1].length
                val sectionLines = mutableListOf(line)
                i += 1
                while (i < lines.size) {
                    val nextLine = lines[i]
                    val nextHeading = ANY_HEADING_REGEX.matchEntire(nextLine.trim())
                    if (nextHeading != null && nextHeading.groupValues[1].length <= headingLevel) {
                        break
                    }
                    sectionLines += nextLine
                    i += 1
                }
                val sectionText = sectionLines.joinToString("\n").trim()
                if (sectionText.isNotEmpty()) {
                    extractedSections += sectionText
                }
            } else {
                keptLines += line
                i += 1
            }
        }

        if (extractedSections.isEmpty()) return null

        val cleanedOriginal = keptLines.joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
        val combinedTranscript = extractedSections.joinToString("\n\n").trim()

        return ExtractedTranscriptResult(
            cleanedOriginalMarkdown = cleanedOriginal,
            transcriptBodyMarkdown = combinedTranscript,
            sectionCount = extractedSections.size,
        )
    }
}

/**
 * 0.38.4：冷启动按需后台迁移历史音视频笔记转录内容的协调器。
 *
 * - 先在后台静默扫描是否存在含内嵌转录段的历史笔记；
 * - 若不存在需要迁移的笔记，则直接返回、不展示任何前台进度条；
 * - 若存在需要迁移的笔记，则逐篇剥离原文转录内容并生成双链伴生 `.md` 笔记，同时向前台暴露实时进度。
 */
object LegacyTranscriptMigrationCoordinator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val resultSeq = AtomicLong(0L)

    private val _state = MutableStateFlow(LegacyTranscriptMigrationState())
    val state: StateFlow<LegacyTranscriptMigrationState> = _state.asStateFlow()

    fun runIfNeeded(notes: NoteRepository) {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                val allNotes = notes.getAllNotes()
                if (allNotes.isEmpty()) return@runCatching

                val candidates = mutableListOf<Pair<Note, ExtractedTranscriptResult>>()
                for (note in allNotes) {
                    val md = notes.loadContent(note)
                    val extracted = LegacyTranscriptExtractor.extract(md)
                    if (extracted != null) {
                        candidates += note to extracted
                    }
                }

                // 按需执行：没有历史内嵌转录笔记时不触发任何迁移或前台提示
                if (candidates.isEmpty()) return@runCatching

                val total = candidates.size
                _state.value = LegacyTranscriptMigrationState(
                    isRunning = true,
                    processed = 0,
                    total = total,
                    currentTitle = SearchText.displayTitle(candidates.first().first),
                )

                var migrated = 0
                candidates.forEachIndexed { idx, (note, extracted) ->
                    val parentTitle = SearchText.displayTitle(note)
                    _state.value = _state.value.copy(
                        isRunning = true,
                        processed = idx,
                        total = total,
                        currentTitle = parentTitle,
                    )

                    val created = notes.createBlank()
                    if (note.boxId.isNotBlank()) {
                        notes.assignNoteToBox(created.id, note.boxId)
                    }
                    val companionMd = NoteTabCompanions.buildCompanionMarkdown(
                        kind = CompanionTabKind.TRANSCRIPT,
                        parentNoteId = note.id,
                        parentTitle = parentTitle,
                        bodyMarkdown = extracted.transcriptBodyMarkdown,
                    )
                    notes.saveMarkdown(created.id, "${parentTitle} · 语音转录", companionMd)
                    notes.saveMarkdown(note.id, note.title, extracted.cleanedOriginalMarkdown)

                    migrated += 1
                    _state.value = _state.value.copy(
                        processed = migrated,
                        total = total,
                        migratedCount = migrated,
                    )
                }

                val seq = resultSeq.incrementAndGet()
                _state.value = LegacyTranscriptMigrationState(
                    isRunning = false,
                    processed = total,
                    total = total,
                    migratedCount = migrated,
                    lastResultMessage = "已完成 $migrated 篇历史笔记的语音转录迁移，请在「转录&笔记」Tab 中查看",
                    lastResultId = seq,
                )
            }.onFailure {
                _state.value = _state.value.copy(isRunning = false)
            }
        }
    }
}
