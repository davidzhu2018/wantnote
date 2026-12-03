package com.davidzhu.wantnote.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 0.23.0（P1 同步删除语义）：软删除墓碑（Tombstone）记录表。
 * 当用户在某台设备删除一篇笔记时，写入一条带时间戳的墓碑记录；
 * 云同步上传/下载时随 manifest.json 传播到其他设备，避免已删除笔记在多端同步时“死灰复燃”。
 */
@Entity(tableName = "deleted_notes")
data class DeletedNote(
    @PrimaryKey val noteId: String,
    val deletedAt: Long,
)

@Dao
interface DeletedNoteDao {
    @Query("SELECT * FROM deleted_notes ORDER BY deletedAt DESC")
    suspend fun getAll(): List<DeletedNote>

    @Query("SELECT MAX(deletedAt) FROM deleted_notes")
    fun observeLatestDeletedAt(): Flow<Long?>

    @Query("SELECT MAX(deletedAt) FROM deleted_notes")
    suspend fun getLatestDeletedAt(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: DeletedNote)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<DeletedNote>)

    @Query("DELETE FROM deleted_notes WHERE noteId = :noteId")
    suspend fun clear(noteId: String)

    @Query("DELETE FROM deleted_notes WHERE deletedAt < :olderThanMs")
    suspend fun pruneOlderThan(olderThanMs: Long)
}
