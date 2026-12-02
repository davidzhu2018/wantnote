package com.davidzhu.wantnote.desktop.storage

import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox
import com.davidzhu.wantnote.desktop.model.DesktopSyncConfig
import com.davidzhu.wantnote.desktop.model.DesktopSyncMethod
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DesktopStats(
    val noteCount: Int,
    val boxCount: Int,
    val tagCount: Int,
    val totalChars: Int,
    val starredCount: Int,
)

enum class DesktopSortMode(val label: String) {
    UPDATED_DESC("最近更新"),
    CREATED_DESC("最新创建"),
    TITLE_ASC("按标题"),
}

interface DesktopNoteStore {
    fun listBoxes(): List<DesktopNoteBox>
    fun listNotes(
        boxId: String? = null,
        query: String = "",
        onlyInbox: Boolean = false,
        tagFilter: String? = null,
        sortMode: DesktopSortMode = DesktopSortMode.UPDATED_DESC,
    ): List<DesktopNote>

    fun upsertNote(note: DesktopNote, preserveUpdatedAt: Boolean = false): DesktopNote
    fun deleteNote(noteId: String)
    fun upsertBox(box: DesktopNoteBox): DesktopNoteBox
    fun deleteBox(boxId: String)
    fun listAllTags(): List<Pair<String, Int>>
    fun listDateGroups(): List<Pair<String, List<DesktopNote>>>
    fun computeStats(): DesktopStats
    fun loadSyncConfig(): DesktopSyncConfig
    fun saveSyncConfig(config: DesktopSyncConfig)
}

/**
 * 0.30.1：Windows 桌面端持久化仓库（完整支持标签、自定义属性、来源、摘要、卡片盒与 WebDAV 配置）。
 */
class FileDesktopNoteStore(
    private val rootDir: File = WindowsAppPaths.dataRoot(),
) : DesktopNoteStore {
    private val indexFile = File(rootDir, "index.json")
    private val syncConfigFile = File(rootDir, "sync-config.json")
    private val notesDir = WindowsAppPaths.notesDir(rootDir)

    private val boxes = mutableListOf<DesktopNoteBox>()
    private val notes = mutableListOf<DesktopNote>()

    init {
        rootDir.mkdirs()
        loadFromDisk()
    }

    override fun listBoxes(): List<DesktopNoteBox> = boxes.sortedWith(
        compareByDescending<DesktopNoteBox> { it.pinned }.thenBy { it.sortOrder }.thenBy { it.name },
    )

    override fun listNotes(
        boxId: String?,
        query: String,
        onlyInbox: Boolean,
        tagFilter: String?,
        sortMode: DesktopSortMode,
    ): List<DesktopNote> {
        val q = query.trim().lowercase(Locale.ROOT)
        val tf = tagFilter?.trim().orEmpty()
        val filtered = notes.asSequence()
            .filter { !onlyInbox || it.boxId.isBlank() }
            .filter { boxId.isNullOrBlank() || it.boxId == boxId }
            .filter { tf.isEmpty() || it.tags.any { t -> t.equals(tf, ignoreCase = true) } }
            .filter {
                q.isEmpty() ||
                    it.title.lowercase(Locale.ROOT).contains(q) ||
                    it.body.lowercase(Locale.ROOT).contains(q) ||
                    it.tags.any { t -> t.lowercase(Locale.ROOT).contains(q) }
            }
        val comparator = when (sortMode) {
            DesktopSortMode.UPDATED_DESC -> compareByDescending<DesktopNote> { it.pinned }.thenByDescending { it.updatedAt }
            DesktopSortMode.CREATED_DESC -> compareByDescending<DesktopNote> { it.pinned }.thenByDescending { it.createdAt }
            DesktopSortMode.TITLE_ASC -> compareByDescending<DesktopNote> { it.pinned }.thenBy { it.title }
        }
        return filtered.sortedWith(comparator).toList()
    }

    override fun upsertNote(note: DesktopNote, preserveUpdatedAt: Boolean): DesktopNote {
        val updated = if (preserveUpdatedAt) note else note.copy(updatedAt = System.currentTimeMillis())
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

    override fun deleteBox(boxId: String) {
        boxes.removeAll { it.id == boxId }
        for (i in notes.indices) {
            if (notes[i].boxId == boxId) {
                notes[i] = notes[i].copy(boxId = "")
            }
        }
        saveIndexToDisk()
    }

    override fun listAllTags(): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        notes.forEach { n ->
            n.tags.forEach { t ->
                val clean = t.trim()
                if (clean.isNotEmpty()) counts[clean] = (counts[clean] ?: 0) + 1
            }
        }
        return counts.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    override fun listDateGroups(): List<Pair<String, List<DesktopNote>>> {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        return notes
            .sortedByDescending { it.updatedAt }
            .groupBy { fmt.format(Date(it.updatedAt.takeIf { ts -> ts > 0L } ?: System.currentTimeMillis())) }
            .entries
            .map { it.key to it.value }
    }

    override fun computeStats(): DesktopStats {
        val allTags = notes.flatMap { it.tags }.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val chars = notes.sumOf { it.title.length + it.body.length }
        return DesktopStats(
            noteCount = notes.size,
            boxCount = boxes.size,
            tagCount = allTags.size,
            totalChars = chars,
            starredCount = notes.count { it.starred },
        )
    }

    override fun loadSyncConfig(): DesktopSyncConfig {
        if (!syncConfigFile.exists()) return DesktopSyncConfig()
        return runCatching {
            val o = JSONObject(syncConfigFile.readText(Charsets.UTF_8))
            DesktopSyncConfig(
                method = runCatching { DesktopSyncMethod.valueOf(o.optString("method", "WEBDAV")) }
                    .getOrDefault(DesktopSyncMethod.WEBDAV),
                webdavUrl = o.optString("webdavUrl", ""),
                webdavUsername = o.optString("webdavUsername", ""),
                webdavPassword = o.optString("webdavPassword", ""),
                s3Endpoint = o.optString("s3Endpoint", ""),
                s3Bucket = o.optString("s3Bucket", ""),
                s3Region = o.optString("s3Region", ""),
                s3AccessKey = o.optString("s3AccessKey", ""),
                s3SecretKey = o.optString("s3SecretKey", ""),
                s3Prefix = o.optString("s3Prefix", ""),
            )
        }.getOrDefault(DesktopSyncConfig())
    }

    override fun saveSyncConfig(config: DesktopSyncConfig) {
        val o = JSONObject()
            .put("method", config.method.name)
            .put("webdavUrl", config.webdavUrl)
            .put("webdavUsername", config.webdavUsername)
            .put("webdavPassword", config.webdavPassword)
            .put("s3Endpoint", config.s3Endpoint)
            .put("s3Bucket", config.s3Bucket)
            .put("s3Region", config.s3Region)
            .put("s3AccessKey", config.s3AccessKey)
            .put("s3SecretKey", config.s3SecretKey)
            .put("s3Prefix", config.s3Prefix)
        syncConfigFile.writeText(o.toString(2), Charsets.UTF_8)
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
                    pinned = o.optBoolean("pinned", false),
                )
            }
            val noteArr = root.optJSONArray("notes") ?: JSONArray()
            notes.clear()
            for (i in 0 until noteArr.length()) {
                val o = noteArr.getJSONObject(i)
                val tagArr = o.optJSONArray("tags") ?: JSONArray()
                val tags = (0 until tagArr.length()).mapNotNull { tagArr.optString(it).takeIf { t -> t.isNotBlank() } }
                val propsObj = o.optJSONObject("customProperties")
                val props = LinkedHashMap<String, String>()
                if (propsObj != null) {
                    propsObj.keys().forEachRemaining { k -> props[k] = propsObj.optString(k, "") }
                }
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
                    tags = tags,
                    noteType = o.optString("noteType", "笔记"),
                    sourceUrl = o.optString("sourceUrl", ""),
                    summary = o.optString("summary", ""),
                    customProperties = props,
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
                        .put("sortOrder", b.sortOrder)
                        .put("pinned", b.pinned),
                )
            }
        }
        val noteArr = JSONArray().apply {
            notes.forEach { n ->
                val tagArr = JSONArray().apply { n.tags.forEach { put(it) } }
                val propsObj = JSONObject().apply { n.customProperties.forEach { (k, v) -> put(k, v) } }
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
                        .put("backgroundPattern", n.backgroundPattern)
                        .put("tags", tagArr)
                        .put("noteType", n.noteType)
                        .put("sourceUrl", n.sourceUrl)
                        .put("summary", n.summary)
                        .put("customProperties", propsObj),
                )
            }
        }
        val root = JSONObject()
            .put("schemaVersion", 2)
            .put("boxes", boxArr)
            .put("notes", noteArr)
        indexFile.writeText(root.toString(2), Charsets.UTF_8)
    }
}
