package com.davidzhu.wantnote.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 0.41.4：全局后台笔记删除任务状态，供 WantNoteApp 顶部全局悬浮进度 Toast 实时展示。
 */
data class NoteDeleteTaskState(
    val isRunning: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val stageLabel: String = "",
    val lastResultId: Long = 0L,
    val lastResultMessage: String? = null,
)

/**
 * 0.41.4：笔记删除全局后台任务队列（同时覆盖单条删除与主页多选批量删除）。
 *
 * - 使用应用级后台协程作用域（[SupervisorJob] + [Dispatchers.IO]），脱离页面生命周期，
 *   提交后即可自由切页或继续操作，彻底消除主页多选删除结束时的状态竞争与闪退。
 * - 所有删除请求经单通道串行执行，避免并发写库冲突，并通过 [state] 驱动全局顶部悬浮进度条与完成 Toast。
 */
object NoteDeleteTaskManager {

    private data class DeleteJob(
        val repository: NoteRepository,
        val noteIds: List<String>,
        val label: String,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<DeleteJob>(Channel.UNLIMITED)
    private val resultSeq = AtomicLong(0L)

    private val _state = MutableStateFlow(NoteDeleteTaskState())
    val state: StateFlow<NoteDeleteTaskState> = _state.asStateFlow()

    @Volatile
    private var workerStarted = false

    private fun ensureWorkerStarted() {
        if (workerStarted) return
        synchronized(this) {
            if (workerStarted) return
            workerStarted = true
            scope.launch {
                for (job in queue) {
                    runJob(job)
                }
            }
        }
    }

    fun enqueueSingle(
        repository: NoteRepository,
        noteId: String,
        noteTitle: String = "",
    ) {
        val cleanId = noteId.trim()
        if (cleanId.isEmpty()) return
        val label = noteTitle.trim().take(18).ifBlank { "笔记" }
        enqueueBatch(repository, listOf(cleanId), "正在删除「$label」…")
    }

    fun enqueueBatch(
        repository: NoteRepository,
        noteIds: Collection<String>,
        customLabel: String? = null,
    ) {
        val ids = noteIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) return
        ensureWorkerStarted()
        val label = customLabel ?: if (ids.size == 1) "正在删除笔记…" else "正在批量删除 ${ids.size} 篇笔记…"
        if (!_state.value.isRunning) {
            _state.value = _state.value.copy(
                isRunning = true,
                current = 0,
                total = ids.size,
                stageLabel = label,
            )
        }
        queue.trySend(DeleteJob(repository = repository, noteIds = ids, label = label))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun runJob(job: DeleteJob) {
        val total = job.noteIds.size
        _state.value = _state.value.copy(
            isRunning = true,
            current = 0,
            total = total,
            stageLabel = job.label,
        )
        val (deletedCount, failedCount) = runCatching {
            if (total == 1) {
                val ok = job.repository.deleteNote(job.noteIds.first())
                _state.value = _state.value.copy(current = 1, total = 1)
                if (ok) (1 to 0) else (0 to 0)
            } else {
                job.repository.deleteNotes(job.noteIds) { done, all ->
                    _state.value = _state.value.copy(
                        isRunning = true,
                        current = done,
                        total = all,
                        stageLabel = if (done >= all) "正在清理附件缓存…" else "正在删除笔记（$done/$all）…",
                    )
                }
            }
        }.getOrElse {
            0 to total
        }

        val msg = when {
            total == 1 && deletedCount > 0 -> "已删除笔记"
            total == 1 && failedCount == 0 -> "笔记已不存在"
            failedCount == 0 -> "已删除 $deletedCount 篇笔记"
            deletedCount == 0 -> "删除失败（共 $failedCount 篇），请重试"
            else -> "已删除 $deletedCount 篇笔记，另有 $failedCount 篇删除失败"
        }
        val hasMoreQueued = !queue.isEmpty
        _state.value = NoteDeleteTaskState(
            isRunning = hasMoreQueued,
            current = if (hasMoreQueued) 0 else total,
            total = if (hasMoreQueued) 0 else total,
            stageLabel = if (hasMoreQueued) "准备下一批删除任务…" else "",
            lastResultId = resultSeq.incrementAndGet(),
            lastResultMessage = msg,
        )
    }
}
