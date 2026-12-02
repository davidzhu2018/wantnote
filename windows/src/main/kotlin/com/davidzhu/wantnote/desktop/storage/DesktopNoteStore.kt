package com.davidzhu.wantnote.desktop.storage

import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Windows 桌面端本地笔记存储接口（后续 Phase 2 可平滑切换至 SQLite / Room KMP）。
 */
interface DesktopNoteStore {
    fun listBoxes(): List<DesktopNoteBox>
    fun listNotes(boxId: String? = null, query: String = ""): List<DesktopNote>
    fun upsertNote(note: DesktopNote): DesktopNote
    fun deleteNote(noteId: String)
    fun upsertBox(box: DesktopNoteBox): DesktopNoteBox
}

/**
 * 基于 `%APPDATA%\WantNote` 的轻量文件系统实现：
 * 每篇笔记同时落盘可读 `.md` 文件与统一索引 `index.json`，确保数据透明且可与 Android 端互认。
 */
class FileDesktopNoteStore(
    private val rootDir: File = WindowsAppPaths.dataRoot(),
) : DesktopNoteStore {
    private val indexFile = File(rootDir, "index.json")
    private val notesDir = WindowsAppPaths.notesDir(rootDir)

    private val boxes = mutableListOf<DesktopNoteBox>()
    private val notes = mutableListOf<DesktopNote>()

    init {
        rootDir.mkdirs()
        loadFromDisk()
    }

    override fun listBoxes(): List<DesktopNoteBox> = boxes.sortedBy { it.sortOrder }

    override fun listNotes(boxId: String?, query: String): List<DesktopNote> {
        val q = query.trim().lowercase()
        return notes
            .asSequence()
            .filter { boxId.isNullOrBlank() || it.boxId == boxId }
            .filter { q.isEmpty() || it.title.lowercase().contains(q) || it.body.lowercase().contains(q) }
            .sortedWith(compareByDescending<DesktopNote> { it.pinned }.thenByDescending { it.updatedAt })
            .toList()
    }

    override fun upsertNote(note: DesktopNote): DesktopNote {
        val updated = note.copy(updatedAt = System.currentTimeMillis())
        val idx = notes.indexOfFirst { it.id == updated.id }
        if (idx >= 0) notes[idx] = updated else notes.add(0, updated)
        writeMarkdownFile(updated)
        saveIndexToDisk()
        return updated
    }

    override fun deleteNote(noteId: String) {
        notes.removeAll { it.id == noteId }
        File(notesDir, "$noteId.md").delete()
        saveIndexToDisk()
    }

    override fun upsertBox(box: DesktopNoteBox): DesktopNoteBox {
        val idx = boxes.indexOfFirst { it.id == box.id }
        if (idx >= 0) boxes[idx] = box else boxes.add(box)
        saveIndexToDisk()
        return box
    }

    private fun writeMarkdownFile(note: DesktopNote) {
        val md = buildString {
            if (note.title.isNotBlank()) {
                append("# ").append(note.title.trim()).append("\n\n")
            }
            append(note.body)
        }
        File(notesDir, "${note.id}.md").writeText(md, Charsets.UTF_8)
    }

    private fun loadFromDisk() {
        if (!indexFile.exists()) return
        runCatching {
            val root = JSONObject(indexFile.readText(Charsets.UTF_8))
            val boxArr = root.optJSONArray("boxes") ?: JSONArray()
            boxes.clear()
            for (i in 0 until boxArr.length()) {
                val o = boxArr.getJSONObject(i)
                boxes += DesktopNoteBox(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    backgroundPattern = o.optString("backgroundPattern", ""),
                    sortOrder = o.optInt("sortOrder", i),
                )
            }
            val noteArr = root.optJSONArray("notes") ?: JSONArray()
            notes.clear()
            for (i in 0 until noteArr.length()) {
                val o = noteArr.getJSONObject(i)
                notes += DesktopNote(
                    id = o.getString("id"),
                    title = o.optString("title", ""),
                    body = o.optString("body", ""),
                    boxId = o.optString("boxId", ""),
                    createdAt = o.optLong("createdAt", 0L),
                    updatedAt = o.optLong("updatedAt", 0L),
                    pinned = o.optBoolean("pinned", false),
                    starred = o.optBoolean("starred", false),
                    reviewed = o.optBoolean("reviewed", false),
                    backgroundPattern = o.optString("backgroundPattern", ""),
                )
            }
        }
    }

    private fun saveIndexToDisk() {
        val boxArr = JSONArray().apply {
            boxes.forEach { b ->
                put(
                    JSONObject()
                        .put("id", b.id)
                        .put("name", b.name)
                        .put("backgroundPattern", b.backgroundPattern)
                        .put("sortOrder", b.sortOrder),
                )
            }
        }
        val noteArr = JSONArray().apply {
            notes.forEach { n ->
                put(
                    JSONObject()
                        .put("id", n.id)
                        .put("title", n.title)
                        .put("body", n.body)
                        .put("boxId", n.boxId)
                        .put("createdAt", n.createdAt)
                        .put("updatedAt", n.updatedAt)
                        .put("pinned", n.pinned)
                        .put("starred", n.starred)
                        .put("reviewed", n.reviewed)
                        .put("backgroundPattern", n.backgroundPattern),
                )
            }
        }
        val root = JSONObject()
            .put("schemaVersion", 1)
            .put("boxes", boxArr)
            .put("notes", noteArr)
        indexFile.writeText(root.toString(2), Charsets.UTF_8)
    }
}
