package com.davidzhu.wantnote.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Junction
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class NoteWithBlocks(
    @Embedded val note: Note,
    @Relation(parentColumn = "id", entityColumn = "noteId")
    val blocks: List<NoteBlock>,
)

data class NoteWithDetails(
    @Embedded val note: Note,
    @Relation(parentColumn = "id", entityColumn = "noteId")
    val blocks: List<NoteBlock>,
    @Relation(parentColumn = "boxId", entityColumn = "id")
    val noteBox: NoteBox?,
    @Relation(
        parentColumn = "id",
        entityColumn = "id",
        associateBy = Junction(
            value = NoteTagCrossRef::class,
            parentColumn = "noteId",
            entityColumn = "tagId",
        ),
    )
    val tags: List<Tag>,
) {
    val firstAudioBlock: NoteBlock?
        get() = blocks.asSequence()
            .filter {
                it.blockType == BlockType.FILE && (
                    com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(it.mediaPath) ||
                        com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(it.text)
                    )
            }
            .minByOrNull { it.sortOrder }

    val firstVideoBlock: NoteBlock?
        get() = blocks.asSequence()
            .filter { it.blockType == BlockType.VIDEO && it.mediaPath.isNotBlank() }
            .minByOrNull { it.sortOrder }

    val galleryImagePaths: List<String>
        get() {
            val fromBlocks = blocks.asSequence()
                .filter { it.blockType == BlockType.CODE && com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.isGalleryCodeBlock(it.text) }
                .sortedBy { it.sortOrder }
                .flatMap { com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.parseImagePaths(it.text).asSequence() }
                .toList()
            if (fromBlocks.isNotEmpty()) return fromBlocks.distinct()
            val bodyRegex = Regex("(?s)```gallery\\s*\\n(.*?)\\n```")
            return bodyRegex.findAll(note.body)
                .flatMap { m -> m.groupValues[1].lineSequence().map { it.trim() }.filter { it.isNotEmpty() } }
                .distinct()
                .toList()
        }

    val firstMedia: NoteBlock?
        get() = blocks.asSequence().filter { it.isMedia }.minByOrNull { it.sortOrder }
            ?: galleryImagePaths.firstOrNull()?.let { firstPath ->
                NoteBlock(
                    id = "${note.id}_gallery_cover",
                    noteId = note.id,
                    type = BlockType.IMAGE.name,
                    text = "",
                    indent = 0,
                    checked = false,
                    fontSize = "NORMAL",
                    mediaPath = firstPath,
                    sortOrder = -1,
                )
            }
            ?: firstAudioBlock

    val hasImage: Boolean
        get() = blocks.any {
            (it.blockType == BlockType.IMAGE && it.mediaPath.isNotBlank()) ||
                (it.blockType == BlockType.CODE && com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.isGalleryCodeBlock(it.text))
        }

    val hasVideo: Boolean
        get() = blocks.any { it.blockType == BlockType.VIDEO && it.mediaPath.isNotBlank() }

    val hasAudio: Boolean
        get() = blocks.any {
            it.blockType == BlockType.FILE && (
                com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(it.mediaPath) ||
                    com.davidzhu.wantnote.audio.SpeechToTextService.isAudioPath(it.text)
                )
        }
}

@Dao
interface NoteDao {
    @Query("SELECT MAX(updatedAt) FROM notes")
    suspend fun getLatestUpdatedAt(): Long?

    @Query("SELECT * FROM notes ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<Note>>

    @Transaction
    @Query("SELECT * FROM notes ORDER BY pinned DESC, updatedAt DESC")
    fun observeAllWithBlocks(): Flow<List<NoteWithBlocks>>

    @Transaction
    @Query("SELECT * FROM notes ORDER BY pinned DESC, updatedAt DESC")
    fun observeAllWithDetails(): Flow<List<NoteWithDetails>>
    @Query("SELECT COUNT(*) FROM notes WHERE body NOT LIKE '%<!-- wantnote-tab:%'")
    fun observeTotalCount(): Flow<Int>

    @Transaction
    @Query("SELECT * FROM notes WHERE body NOT LIKE '%<!-- wantnote-tab:%' ORDER BY pinned DESC, updatedAt DESC LIMIT :limit")
    fun observePagedWithDetails(limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query("SELECT * FROM notes WHERE pinned = 1 AND body NOT LIKE '%<!-- wantnote-tab:%' ORDER BY updatedAt DESC LIMIT :limit")
    fun observePinnedWithDetails(limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query("SELECT * FROM notes WHERE starred = 1 AND body NOT LIKE '%<!-- wantnote-tab:%' ORDER BY pinned DESC, updatedAt DESC LIMIT :limit")
    fun observeStarredWithDetails(limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query("SELECT * FROM notes WHERE boxId = :boxId AND body NOT LIKE '%<!-- wantnote-tab:%' ORDER BY pinned DESC, updatedAt DESC LIMIT :limit")
    fun observeByBoxWithDetails(boxId: String, limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query(
        """
        SELECT notes.* FROM notes
        INNER JOIN note_tags ON notes.id = note_tags.noteId
        WHERE note_tags.tagId = :tagId AND notes.body NOT LIKE '%<!-- wantnote-tab:%'
        ORDER BY notes.pinned DESC, notes.updatedAt DESC
        LIMIT :limit
        """,
    )
    fun observeByTagWithDetails(tagId: String, limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query(
        """
        SELECT DISTINCT notes.* FROM notes
        INNER JOIN note_blocks ON notes.id = note_blocks.noteId
        WHERE note_blocks.type = 'IMAGE' AND note_blocks.mediaPath != '' AND notes.body NOT LIKE '%<!-- wantnote-tab:%'
        ORDER BY notes.pinned DESC, notes.updatedAt DESC
        LIMIT :limit
        """,
    )
    fun observeWithImagesDetails(limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query(
        """
        SELECT DISTINCT notes.* FROM notes
        INNER JOIN note_blocks ON notes.id = note_blocks.noteId
        WHERE note_blocks.type = 'VIDEO' AND note_blocks.mediaPath != '' AND notes.body NOT LIKE '%<!-- wantnote-tab:%'
        ORDER BY notes.pinned DESC, notes.updatedAt DESC
        LIMIT :limit
        """,
    )
    fun observeWithVideosDetails(limit: Int): Flow<List<NoteWithDetails>>

    @Transaction
    @Query(
        """
        SELECT DISTINCT notes.* FROM notes
        INNER JOIN note_blocks ON notes.id = note_blocks.noteId
        WHERE notes.body NOT LIKE '%<!-- wantnote-tab:%' AND note_blocks.type = 'FILE' AND (
            LOWER(note_blocks.mediaPath) LIKE '%.wav' OR LOWER(note_blocks.mediaPath) LIKE '%.mp3' OR
            LOWER(note_blocks.mediaPath) LIKE '%.aac' OR LOWER(note_blocks.mediaPath) LIKE '%.m4a' OR
            LOWER(note_blocks.mediaPath) LIKE '%.ogg' OR LOWER(note_blocks.mediaPath) LIKE '%.flac' OR
            LOWER(note_blocks.mediaPath) LIKE '%.amr' OR LOWER(note_blocks.mediaPath) LIKE '%.opus' OR
            LOWER(note_blocks.mediaPath) LIKE '%.pcm'
        )
        ORDER BY notes.pinned DESC, notes.updatedAt DESC
        LIMIT :limit
        """,
    )
    fun observeWithAudioDetails(limit: Int): Flow<List<NoteWithDetails>>


    @Transaction
    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getByIdWithDetails(id: String): NoteWithDetails?

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observeById(id: String): Flow<Note?>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getById(id: String): Note?

    @Query("SELECT id FROM notes WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT * FROM notes ORDER BY pinned DESC, updatedAt DESC")
    suspend fun getAll(): List<Note>

    @Query("SELECT * FROM notes WHERE body LIKE '%<!-- wantnote-tab:%'")
    suspend fun getCompanionCandidates(): List<Note>

    @Query(
        """
        SELECT * FROM notes
        WHERE title LIKE '%' || :q || '%' OR body LIKE '%' || :q || '%'
        ORDER BY pinned DESC, updatedAt DESC
        """,
    )
    fun search(q: String): Flow<List<Note>>

    // NOTE: never use OnConflictStrategy.REPLACE for notes. REPLACE deletes the
    // existing row before inserting; note_tags has ON DELETE CASCADE, so the
    // note's tag associations would be silently wiped on every save. Insert
    // with IGNORE first and UPDATE in place when the row already exists.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(note: Note): Long

    @Query(
        """
        UPDATE notes SET title = :title, body = :body, mdPath = :mdPath,
            createdAt = :createdAt, updatedAt = :updatedAt, boxId = :boxId,
            locationName = :locationName, locationAddress = :locationAddress,
            locationLat = :locationLat, locationLng = :locationLng,
            pinned = :pinned, starred = :starred, reviewed = :reviewed, backgroundPattern = :backgroundPattern
        WHERE id = :id
        """,
    )
    suspend fun updateColumns(
        id: String,
        title: String,
        body: String,
        mdPath: String,
        createdAt: Long,
        updatedAt: Long,
        boxId: String,
        locationName: String,
        locationAddress: String,
        locationLat: Double,
        locationLng: Double,
        pinned: Boolean,
        starred: Boolean,
        reviewed: Boolean,
        backgroundPattern: String,
    )

    @Transaction
    suspend fun upsert(note: Note) {
        if (insertIfAbsent(note) == -1L) {
            updateColumns(
                note.id, note.title, note.body, note.mdPath, note.createdAt, note.updatedAt, note.boxId,
                note.locationName, note.locationAddress, note.locationLat, note.locationLng, note.pinned, note.starred,
                note.reviewed, note.backgroundPattern,
            )
        }
    }

    @Transaction
    suspend fun upsertAll(notes: List<Note>) {
        notes.forEach { note ->
            if (insertIfAbsent(note) == -1L) {
                updateColumns(
                    note.id, note.title, note.body, note.mdPath, note.createdAt, note.updatedAt, note.boxId,
                    note.locationName, note.locationAddress, note.locationLat, note.locationLng, note.pinned, note.starred,
                    note.reviewed, note.backgroundPattern,
                )
            }
        }
    }

    @Query("UPDATE notes SET backgroundPattern = :pattern, updatedAt = :updatedAt WHERE id = :noteId")
    suspend fun updateBackgroundPattern(noteId: String, pattern: String, updatedAt: Long)

    /** 0.18.0：更新笔记的地点 POI（传空串即清除位置）。 */
    @Query(
        """
        UPDATE notes SET locationName = :locationName, locationAddress = :locationAddress,
            locationLat = :locationLat, locationLng = :locationLng
        WHERE id = :noteId
        """,
    )
    suspend fun updateLocation(
        noteId: String,
        locationName: String,
        locationAddress: String,
        locationLat: Double,
        locationLng: Double,
    )

    @Query("UPDATE notes SET pinned = :pinned WHERE id = :noteId")
    suspend fun setPinned(noteId: String, pinned: Boolean)

    @Query("UPDATE notes SET starred = :starred WHERE id = :noteId")
    suspend fun setStarred(noteId: String, starred: Boolean)

    @Query("UPDATE notes SET reviewed = :reviewed WHERE id = :noteId")
    suspend fun setReviewed(noteId: String, reviewed: Boolean)

    @Query("UPDATE notes SET reviewed = 1 WHERE id IN (:noteIds)")
    suspend fun markReviewedBatch(noteIds: List<String>)

    /** 0.10.0：把一篇笔记分配到卡片盒（boxId 传空串 = 取消分配）。 */
    @Query("UPDATE notes SET boxId = :boxId WHERE id = :noteId")
    suspend fun assignBox(noteId: String, boxId: String)

    /** 0.10.0：删除卡片盒时的安全迁移——整盒笔记移入目标盒。 */
    @Query("UPDATE notes SET boxId = :toBoxId WHERE boxId = :fromBoxId")
    suspend fun moveNotes(fromBoxId: String, toBoxId: String)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM notes")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM notes WHERE body LIKE '%' || :needle || '%' OR backgroundPattern = :needle")
    suspend fun countReferencingMedia(needle: String): Int
}
