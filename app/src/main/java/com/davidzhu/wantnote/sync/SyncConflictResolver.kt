package com.davidzhu.wantnote.sync

import com.davidzhu.wantnote.data.DeletedNote
import com.davidzhu.wantnote.data.Note

/**
 * 0.23.0（P1 同步删除语义 + P2 同步纯逻辑解耦与单测）：
 * 负责分布式多端同步的纯函数冲突合并、墓碑（Tombstone）删除传播与清单 Diff 计算。
 * 不依赖 Android Framework / Room / 网络，100% 可做 JVM 单元测试。
 */
object SyncConflictResolver {

    enum class MergeAction {
        /** 远端更新或本地不存在：用远端覆盖/新增本地笔记。 */
        APPLY_REMOTE,
        /** 远端存在更晚的删除墓碑：删除本地对应笔记并记录墓碑。 */
        DELETE_LOCAL,
        /** 本地更新时间更晚或本地已有更晚删除墓碑：保留本地状态。 */
        KEEP_LOCAL,
    }

    data class SyncDiffPlan(
        val toApplyRemote: List<Note>,
        val toDeleteLocalIds: List<String>,
        val mergedTombstones: List<DeletedNote>,
    )

    /**
     * 针对单篇笔记判定合并动作（Last-Write-Wins + Tombstone 胜出）：
     * - 若存在任意一方的删除墓碑且 `deletedAt >= max(localUpdatedAt, remoteUpdatedAt)`，则删除胜出；
     * - 否则比较 `remote.updatedAt` 与 `local.updatedAt`，较新者胜出。
     */
    fun decideAction(
        localNote: Note?,
        remoteNote: Note?,
        localTombstone: DeletedNote?,
        remoteTombstone: DeletedNote?,
    ): MergeAction {
        val latestDeleteAt = maxOf(localTombstone?.deletedAt ?: -1L, remoteTombstone?.deletedAt ?: -1L)
        val localUpdated = localNote?.updatedAt ?: -1L
        val remoteUpdated = remoteNote?.updatedAt ?: -1L

        if (latestDeleteAt >= 0L && latestDeleteAt >= localUpdated && latestDeleteAt >= remoteUpdated) {
            return if (localNote != null) MergeAction.DELETE_LOCAL else MergeAction.KEEP_LOCAL
        }
        if (remoteNote == null) return MergeAction.KEEP_LOCAL
        if (localNote == null) return MergeAction.APPLY_REMOTE
        return if (remoteNote.updatedAt > localNote.updatedAt) {
            MergeAction.APPLY_REMOTE
        } else {
            MergeAction.KEEP_LOCAL
        }
    }

    /** 基于本地与远端快照生成完整的同步合并计划。 */
    fun computePlan(
        localNotes: List<Note>,
        remoteNotes: List<Note>,
        localTombstones: List<DeletedNote>,
        remoteTombstones: List<DeletedNote>,
    ): SyncDiffPlan {
        val localById = localNotes.associateBy { it.id }
        val remoteById = remoteNotes.associateBy { it.id }
        val localTombById = localTombstones.associateBy { it.noteId }
        val remoteTombById = remoteTombstones.associateBy { it.noteId }

        val allIds = LinkedHashSet<String>().apply {
            addAll(localById.keys)
            addAll(remoteById.keys)
            addAll(localTombById.keys)
            addAll(remoteTombById.keys)
        }

        val toApply = ArrayList<Note>()
        val toDelete = ArrayList<String>()
        val mergedTombs = LinkedHashMap<String, DeletedNote>()

        allIds.forEach { id ->
            val lNote = localById[id]
            val rNote = remoteById[id]
            val lTomb = localTombById[id]
            val rTomb = remoteTombById[id]

            when (decideAction(lNote, rNote, lTomb, rTomb)) {
                MergeAction.APPLY_REMOTE -> if (rNote != null) toApply += rNote
                MergeAction.DELETE_LOCAL -> {
                    toDelete += id
                    val maxDel = maxOf(lTomb?.deletedAt ?: 0L, rTomb?.deletedAt ?: 0L)
                    if (maxDel > 0L) mergedTombs[id] = DeletedNote(id, maxDel)
                }
                MergeAction.KEEP_LOCAL -> {
                    val maxDel = maxOf(lTomb?.deletedAt ?: 0L, rTomb?.deletedAt ?: 0L)
                    if (lNote == null && maxDel > 0L) {
                        mergedTombs[id] = DeletedNote(id, maxDel)
                    }
                }
            }
        }

        return SyncDiffPlan(
            toApplyRemote = toApply,
            toDeleteLocalIds = toDelete,
            mergedTombstones = mergedTombs.values.toList(),
        )
    }
}
