package com.davidzhu.wantnote.sync

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTabCompanions
import com.davidzhu.wantnote.data.SearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 0.38.9：Atomd 本地仓库配置存储（与 Obsidian 完全一致的本地 SAF 双向同步方案）。
 */
object AtomdConfigStore {
    private const val PREF_NAME = "wantnote_atomd_prefs"
    private const val KEY_JSON = "atomd_cfg_json"

    private val _state = MutableStateFlow<ObsidianConfig?>(null)

    fun observe(context: Context): StateFlow<ObsidianConfig> {
        if (_state.value == null) {
            _state.value = load(context)
        }
        @Suppress("UNCHECKED_CAST")
        return _state.asStateFlow() as StateFlow<ObsidianConfig>
    }

    fun load(context: Context): ObsidianConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val cfg = ObsidianConfig.fromJson(prefs.getString(KEY_JSON, null))
        _state.value = cfg
        return cfg
    }

    fun save(context: Context, config: ObsidianConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_JSON, config.toJson()).apply()
        _state.value = config
    }

    fun clear(context: Context) {
        save(context, ObsidianConfig())
    }
}

/**
 * 0.38.9：Atomd 本地仓库双向同步服务（与 Obsidian 完全一致：Android SAF 目录授权 + 子目录扫描 + YAML Frontmatter + 自定义同步规则）。
 */
object AtomdSyncService {
    const val ROOT_FOLDER_SENTINEL = ObsidianSyncService.ROOT_FOLDER_SENTINEL
    private const val MIME_DIR = DocumentsContract.Document.MIME_TYPE_DIR

    private data class SafDocEntry(
        val docId: String,
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val lastModified: Long,
        val relativePath: String,
    ) {
        val isDirectory: Boolean get() = mimeType == MIME_DIR
    }

    fun resolveVaultDisplayName(context: Context, treeUri: Uri): String =
        ObsidianSyncService.resolveVaultDisplayName(context, treeUri)
            .replace("Obsidian 仓库", "Atomd 仓库")

    suspend fun scanFolders(context: Context, treeUriStr: String): Result<List<ObsidianFolder>> =
        ObsidianSyncService.scanFolders(context, treeUriStr)

    private fun listChildren(
        cr: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        parentRelPath: String,
    ): List<SafDocEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val out = mutableListOf<SafDocEntry>()
        cr.query(childrenUri, projection, null, null, null)?.use { c ->
            val idxId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val idxName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val idxMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val idxMod = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (c.moveToNext()) {
                val docId = if (idxId >= 0) c.getString(idxId).orEmpty() else continue
                val name = if (idxName >= 0) c.getString(idxName).orEmpty() else continue
                val mime = if (idxMime >= 0) c.getString(idxMime).orEmpty() else ""
                val mod = if (idxMod >= 0 && !c.isNull(idxMod)) c.getLong(idxMod) else 0L
                if (name.startsWith(".")) continue
                val rel = if (parentRelPath.isEmpty()) name else "$parentRelPath/$name"
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                out += SafDocEntry(docId, uri, name, mime, mod, rel)
            }
        }
        return out
    }

    private fun resolveOrCreateFolderDocId(
        cr: ContentResolver,
        treeUri: Uri,
        relativeFolder: String,
        createIfMissing: Boolean,
    ): String? {
        var curDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val clean = relativeFolder.trim().trim('/')
        if (clean.isEmpty() || clean == ROOT_FOLDER_SENTINEL) return curDocId
        val segments = clean.split("/").filter { it.isNotBlank() }
        var curRel = ""
        for (seg in segments) {
            val children = listChildren(cr, treeUri, curDocId, curRel)
            val existing = children.firstOrNull { it.isDirectory && it.name.equals(seg, ignoreCase = true) }
            if (existing != null) {
                curDocId = existing.docId
            } else if (createIfMissing) {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, curDocId)
                val createdUri = DocumentsContract.createDocument(cr, parentUri, MIME_DIR, seg)
                    ?: error("无法在 Atomd 仓库创建目录「$seg」")
                curDocId = DocumentsContract.getDocumentId(createdUri)
            } else {
                return null
            }
            curRel = if (curRel.isEmpty()) seg else "$curRel/$seg"
        }
        return curDocId
    }

    private fun readTextFile(cr: ContentResolver, uri: Uri): String =
        cr.openInputStream(uri)?.use { ins ->
            BufferedReader(InputStreamReader(ins, StandardCharsets.UTF_8)).readText()
        }.orEmpty()

    private fun writeTextFile(cr: ContentResolver, uri: Uri, content: String) {
        val os = runCatching { cr.openOutputStream(uri, "wt") }.getOrNull()
            ?: cr.openOutputStream(uri, "w")
            ?: error("无法写入 Atomd 文件，请重新授权仓库目录权限")
        os.use { out ->
            out.write(content.toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
    }

    suspend fun manualPullFromFolder(
        context: Context,
        repository: NoteRepository,
        folderPath: String,
        folderName: String,
        localBoxName: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> {
        val tempRule = ExternalSyncRule(
            id = "manual_atomd_pull",
            name = "手动拉取：${folderName.ifBlank { "仓库根目录" }}",
            direction = ExternalSyncDirection.PULL,
            remoteSpaceId = folderPath.ifBlank { ROOT_FOLDER_SENTINEL },
            remoteSpaceName = folderName.ifBlank { "仓库根目录" },
            localBoxName = localBoxName,
        )
        return runRule(context, repository, tempRule, persistRuleStatus = false, onProgress = onProgress)
    }

    suspend fun runRule(
        context: Context,
        repository: NoteRepository,
        rule: ExternalSyncRule,
        persistRuleStatus: Boolean = true,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<ExternalSyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = AtomdConfigStore.load(context)
            require(cfg.isConfigured()) { "请先选择本地 Atomd 仓库目录" }
            val treeUri = Uri.parse(cfg.vaultTreeUri)
            val cr = context.contentResolver
            val spaceKey = rule.remoteSpaceId.trim().ifBlank { ROOT_FOLDER_SENTINEL }
            val relBase = if (spaceKey == ROOT_FOLDER_SENTINEL) "" else spaceKey.trim('/')

            val box = repository.getBoxByName(rule.localBoxName)
                ?: repository.createBox(rule.localBoxName)
                ?: repository.ensureDefaultBox()

            val allLocalNotes = repository.getAllNotes()
                .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
            val localById = allLocalNotes.associateBy { it.id }.toMutableMap()
            val byRemote = cfg.mappings.filter { it.remoteSpaceId == spaceKey }
                .associateBy { it.remoteId }.toMutableMap()
            val byLocal = cfg.mappings.filter { it.remoteSpaceId == spaceKey }
                .associateBy { it.localNoteId }.toMutableMap()

            val localIndex = SyncDeduplicator.LocalNoteIndex.build(allLocalNotes) { repository.loadContent(it) }

            var pulledNew = 0
            var pulledUpdated = 0
            var pushedNew = 0
            var pushedUpdated = 0
            var skipped = 0

            // 阶段 A：拉取（Atomd → 想记）
            if (rule.direction == ExternalSyncDirection.PULL || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                onProgress(0.10f, "正在扫描 Atomd 文件夹「${rule.remoteSpaceName.ifBlank { "仓库根目录" }}」…")
                val folderDocId = resolveOrCreateFolderDocId(cr, treeUri, relBase, createIfMissing = false)
                val mdFiles = if (folderDocId != null) {
                    listChildren(cr, treeUri, folderDocId, relBase)
                        .filter { !it.isDirectory && it.name.endsWith(".md", ignoreCase = true) }
                } else {
                    emptyList()
                }
                mdFiles.forEachIndexed { idx, file ->
                    val ratio = 0.14f + 0.44f * ((idx + 1).toFloat() / mdFiles.size.coerceAtLeast(1))
                    onProgress(ratio, "正在拉取 Atomd 笔记 (${idx + 1}/${mdFiles.size})：${file.name.take(18)}")

                    val existing = byRemote[file.relativePath]
                    if (existing != null && file.lastModified > 0L && file.lastModified <= existing.lastSyncedRemoteUpdatedMs) {
                        skipped += 1
                        return@forEachIndexed
                    }

                    val rawMd = readTextFile(cr, file.uri)
                    val decoded = ObsidianMarkdownCodec.decode(file.name, rawMd)
                    val parsed = decoded.copy(
                        body = ObsidianLocalAttachmentExporter.restoreLocalAttachmentRefsOnPull(context, decoded.body),
                    )
                    val rHash = ObsidianSyncService.contentHash(parsed.title, parsed.body)

                    val matchedLocalId = existing?.localNoteId
                        ?: parsed.wantNoteId?.takeIf { it in localById }
                    if (matchedLocalId != null) {
                        val localNote = localById[matchedLocalId]
                        if (localNote != null) {
                            val localMd = repository.loadContent(localNote)
                            val lHash = ObsidianSyncService.contentHash(SearchText.displayTitle(localNote), localMd)
                            val remoteChanged = existing == null || rHash != existing.contentHash
                            val localChanged = existing != null &&
                                lHash != existing.contentHash &&
                                localNote.updatedAt > existing.lastSyncedLocalUpdatedMs
                            if (remoteChanged && (!localChanged || file.lastModified >= localNote.updatedAt)) {
                                val updated = repository.saveMarkdown(localNote.id, parsed.title, parsed.body)
                                val newMap = ExternalNoteMapping(
                                    localNoteId = localNote.id,
                                    remoteId = file.relativePath,
                                    remoteSpaceId = spaceKey,
                                    lastSyncedRemoteUpdatedMs = file.lastModified.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                    lastSyncedLocalUpdatedMs = updated?.updatedAt ?: System.currentTimeMillis(),
                                    contentHash = rHash,
                                )
                                byRemote[file.relativePath] = newMap
                                byLocal[localNote.id] = newMap
                                if (updated != null) localById[localNote.id] = updated
                                pulledUpdated += 1
                            } else {
                                if (existing == null) {
                                    val newMap = ExternalNoteMapping(
                                        localNoteId = localNote.id,
                                        remoteId = file.relativePath,
                                        remoteSpaceId = spaceKey,
                                        lastSyncedRemoteUpdatedMs = file.lastModified,
                                        lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                        contentHash = lHash,
                                    )
                                    byRemote[file.relativePath] = newMap
                                    byLocal[localNote.id] = newMap
                                }
                                skipped += 1
                            }
                            return@forEachIndexed
                        }
                    }

                    val dup = localIndex.findDuplicate(
                        title = parsed.title,
                        body = parsed.body,
                        preferredBoxId = box.id,
                        excludeNoteIds = byLocal.keys,
                    )
                    if (dup != null) {
                        val newMap = ExternalNoteMapping(
                            localNoteId = dup.id,
                            remoteId = file.relativePath,
                            remoteSpaceId = spaceKey,
                            lastSyncedRemoteUpdatedMs = file.lastModified,
                            lastSyncedLocalUpdatedMs = dup.updatedAt,
                            contentHash = rHash,
                        )
                        byRemote[file.relativePath] = newMap
                        byLocal[dup.id] = newMap
                        skipped += 1
                        return@forEachIndexed
                    }

                    val created = repository.createBlank()
                    repository.assignNoteToBox(created.id, box.id)
                    val saved = repository.saveMarkdown(created.id, parsed.title, parsed.body) ?: created
                    parsed.tags.forEach { t -> runCatching { repository.addTagToNote(saved.id, t) } }
                    if (rule.tagFilter.isNotBlank()) {
                        runCatching { repository.addTagToNote(saved.id, rule.tagFilter) }
                    }
                    val newMap = ExternalNoteMapping(
                        localNoteId = saved.id,
                        remoteId = file.relativePath,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = file.lastModified.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        lastSyncedLocalUpdatedMs = saved.updatedAt,
                        contentHash = rHash,
                    )
                    byRemote[file.relativePath] = newMap
                    byLocal[saved.id] = newMap
                    localById[saved.id] = saved
                    localIndex.register(saved, parsed.body)
                    pulledNew += 1
                }
            }

            // 阶段 B：推送（想记 → Atomd）
            if (rule.direction == ExternalSyncDirection.PUSH || rule.direction == ExternalSyncDirection.BIDIRECTIONAL) {
                val folderDocId = resolveOrCreateFolderDocId(cr, treeUri, relBase, createIfMissing = true)
                    ?: error("无法访问或创建 Atomd 目标目录")
                val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folderDocId)
                val existingFilesByRel = listChildren(cr, treeUri, folderDocId, relBase)
                    .filter { !it.isDirectory }
                    .associateBy { it.relativePath }
                    .toMutableMap()
                val existingFilesByLowerName = existingFilesByRel.values
                    .associateBy { it.name.lowercase(Locale.US) }
                    .toMutableMap()

                val refreshedBoxNotes = repository.getAllNotes()
                    .filterNot { NoteTabCompanions.isCompanionMarkdown(it.body) }
                    .filter { it.boxId == box.id }
                val filteredLocals = if (rule.tagFilter.isBlank()) {
                    refreshedBoxNotes
                } else {
                    refreshedBoxNotes.filter { n ->
                        repository.getTagsForNote(n.id).any { it.path.equals(rule.tagFilter, ignoreCase = true) }
                    }
                }
                onProgress(0.65f, "正在将卡片盒「${box.name}」写入 Atomd（共 ${filteredLocals.size} 条）…")

                val attachmentSession = ObsidianLocalAttachmentExporter.VaultAttachmentSession(
                    context = context,
                    cr = cr,
                    treeUri = treeUri,
                    folderRelBase = relBase,
                    resolveOrCreateFolder = { rel -> resolveOrCreateFolderDocId(cr, treeUri, rel, createIfMissing = true) },
                    listExistingNames = { docId ->
                        listChildren(cr, treeUri, docId, "").filter { !it.isDirectory }.map { it.name }.toSet()
                    },
                )
                val seenLocalPushFps = HashSet<String>()

                filteredLocals.forEachIndexed { idx, localNote ->
                    val md = SyncImageResolver.expandGalleryBlocksToMarkdown(repository.loadContent(localNote).ifBlank { localNote.body }.trim())
                    val title = SearchText.displayTitle(localNote).ifBlank { "想记笔记" }
                    if (md.isBlank() && localNote.title.isBlank()) return@forEachIndexed
                    if (!seenLocalPushFps.add(SyncDeduplicator.fingerprint(title, md))) {
                        skipped += 1
                        return@forEachIndexed
                    }
                    val lHash = ObsidianSyncService.contentHash(title, md)
                    val existing = byLocal[localNote.id]
                    val tags = repository.getTagsForNote(localNote.id).map { it.path }

                    fun buildEncodedWithAttachments(): String {
                        val exportRes = attachmentSession.exportMarkdown(md)
                        return ObsidianMarkdownCodec.encode(
                            noteId = localNote.id,
                            title = title,
                            bodyMarkdown = exportRes.rewrittenMarkdown,
                            boxName = box.name,
                            tags = tags,
                            updatedAtMs = localNote.updatedAt,
                        )
                    }

                    if (existing != null) {
                        val targetEntry = existingFilesByRel[existing.remoteId]
                        if (targetEntry != null) {
                            if (lHash != existing.contentHash && localNote.updatedAt > existing.lastSyncedLocalUpdatedMs) {
                                writeTextFile(cr, targetEntry.uri, buildEncodedWithAttachments())
                                val now = System.currentTimeMillis()
                                val newMap = existing.copy(
                                    lastSyncedRemoteUpdatedMs = now,
                                    lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                    contentHash = lHash,
                                )
                                byRemote[existing.remoteId] = newMap
                                byLocal[localNote.id] = newMap
                                pushedUpdated += 1
                            } else {
                                attachmentSession.exportMarkdown(md)
                                skipped += 1
                            }
                            val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                            onProgress(ratio, "正在同步至 Atomd (${idx + 1}/${filteredLocals.size})")
                            return@forEachIndexed
                        }
                    }

                    var fileName = ObsidianMarkdownCodec.sanitizeFileName(title, localNote.id)
                    val sameNameEntry = existingFilesByLowerName[fileName.lowercase(Locale.US)]
                    if (sameNameEntry != null && sameNameEntry.relativePath !in byRemote) {
                        val existingRaw = runCatching { readTextFile(cr, sameNameEntry.uri) }.getOrNull().orEmpty()
                        val existingDecoded = ObsidianMarkdownCodec.decode(sameNameEntry.name, existingRaw)
                        val existingRestoredBody = ObsidianLocalAttachmentExporter.restoreLocalAttachmentRefsOnPull(
                            context,
                            existingDecoded.body,
                        )
                        val normLocalTitle = SyncDeduplicator.normalizeTitle(title)
                        val isDupRemote = existingDecoded.wantNoteId == localNote.id ||
                            SyncDeduplicator.fingerprint(existingDecoded.title, existingRestoredBody) == SyncDeduplicator.fingerprint(title, md) ||
                            (!SyncDeduplicator.isGenericTitle(normLocalTitle) &&
                                SyncDeduplicator.normalizeTitle(existingDecoded.title) == normLocalTitle)
                        if (isDupRemote) {
                            val now = System.currentTimeMillis()
                            val boundMap = ExternalNoteMapping(
                                localNoteId = localNote.id,
                                remoteId = sameNameEntry.relativePath,
                                remoteSpaceId = spaceKey,
                                lastSyncedRemoteUpdatedMs = sameNameEntry.lastModified.takeIf { it > 0L } ?: now,
                                lastSyncedLocalUpdatedMs = localNote.updatedAt,
                                contentHash = lHash,
                            )
                            byRemote[sameNameEntry.relativePath] = boundMap
                            byLocal[localNote.id] = boundMap
                            attachmentSession.exportMarkdown(md)
                            skipped += 1
                            val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                            onProgress(ratio, "正在同步至 Atomd (${idx + 1}/${filteredLocals.size})")
                            return@forEachIndexed
                        }
                    }

                    if (fileName.lowercase(Locale.US) in existingFilesByLowerName) {
                        val base = fileName.removeSuffix(".md")
                        fileName = "${base}-${localNote.id.take(6)}.md"
                    }
                    val createdUri = DocumentsContract.createDocument(cr, folderUri, "text/markdown", fileName)
                        ?: error("无法在 Atomd 仓库创建文件「$fileName」")
                    writeTextFile(cr, createdUri, buildEncodedWithAttachments())
                    val relPath = if (relBase.isEmpty()) fileName else "$relBase/$fileName"
                    val now = System.currentTimeMillis()
                    val newEntry = SafDocEntry(
                        docId = DocumentsContract.getDocumentId(createdUri),
                        uri = createdUri,
                        name = fileName,
                        mimeType = "text/markdown",
                        lastModified = now,
                        relativePath = relPath,
                    )
                    existingFilesByRel[relPath] = newEntry
                    existingFilesByLowerName[fileName.lowercase(Locale.US)] = newEntry
                    val newMap = ExternalNoteMapping(
                        localNoteId = localNote.id,
                        remoteId = relPath,
                        remoteSpaceId = spaceKey,
                        lastSyncedRemoteUpdatedMs = now,
                        lastSyncedLocalUpdatedMs = localNote.updatedAt,
                        contentHash = lHash,
                    )
                    byRemote[relPath] = newMap
                    byLocal[localNote.id] = newMap
                    pushedNew += 1

                    val ratio = 0.68f + 0.30f * ((idx + 1).toFloat() / filteredLocals.size.coerceAtLeast(1))
                    onProgress(ratio, "正在写入 Atomd (${idx + 1}/${filteredLocals.size})")
                }
            }

            val report = ExternalSyncReport(pulledNew, pulledUpdated, pushedNew, pushedUpdated, skipped)
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            val mergedMappings = otherMappings + byLocal.values
            val updatedRules = if (persistRuleStatus) {
                cfg.rules.map { r ->
                    if (r.id == rule.id) {
                        r.copy(lastRunAt = System.currentTimeMillis(), lastStatus = report.summary("同步"))
                    } else r
                }
            } else cfg.rules

            AtomdConfigStore.save(
                context,
                cfg.copy(
                    rules = updatedRules,
                    mappings = mergedMappings,
                    lastSyncAt = System.currentTimeMillis(),
                ),
            )
            onProgress(1.0f, report.summary("Atomd 同步"))
            report
        }
    }

    /**
     * 0.39.3：卡片长按「发送到 Atomd」——导出单篇笔记及本地图片附件至指定仓库目录。
     */
    suspend fun sendSingleNote(
        context: Context,
        note: com.davidzhu.wantnote.data.Note,
        contentMarkdown: String,
        boxName: String,
        tags: List<String>,
        folderRelPath: String,
        folderDisplayName: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = AtomdConfigStore.load(context)
            require(cfg.isConfigured()) { "请先在「设置 → 生态互联 → Atomd」中选择本地仓库目录" }

            val cr = context.applicationContext.contentResolver
            val treeUri = Uri.parse(cfg.vaultTreeUri)
            val spaceKey = folderRelPath.trim().ifBlank { ROOT_FOLDER_SENTINEL }
            val relBase = if (spaceKey == ROOT_FOLDER_SENTINEL) "" else spaceKey.trim('/')
            val folderDocId = resolveOrCreateFolderDocId(cr, treeUri, relBase, createIfMissing = true)
                ?: error("无法访问或创建 Atomd 目标目录，请重新授权仓库目录")
            val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, folderDocId)

            val existingFiles = listChildren(cr, treeUri, folderDocId, relBase).filter { !it.isDirectory }
            val existingByRel = existingFiles.associateBy { it.relativePath }
            val existingByLower = existingFiles.associateBy { it.name.lowercase(Locale.US) }

            val title = SearchText.displayTitle(note).ifBlank { "想记笔记" }
            val md = contentMarkdown.ifBlank { note.body }.trim()
            val lHash = ObsidianSyncService.contentHash(title, md)

            val attachmentSession = ObsidianLocalAttachmentExporter.VaultAttachmentSession(
                context = context,
                cr = cr,
                treeUri = treeUri,
                folderRelBase = relBase,
                resolveOrCreateFolder = { rel -> resolveOrCreateFolderDocId(cr, treeUri, rel, createIfMissing = true) },
                listExistingNames = { docId ->
                    listChildren(cr, treeUri, docId, "").filter { !it.isDirectory }.map { it.name }.toSet()
                },
            )
            val exportRes = attachmentSession.exportMarkdown(md)
            val encoded = ObsidianMarkdownCodec.encode(
                noteId = note.id,
                title = title,
                bodyMarkdown = exportRes.rewrittenMarkdown,
                boxName = boxName,
                tags = tags,
                updatedAtMs = note.updatedAt,
            )

            val spaceMappings = cfg.mappings.filter { it.remoteSpaceId == spaceKey }.associateBy { it.localNoteId }.toMutableMap()
            val existingMap = spaceMappings[note.id]
            val targetEntry = existingMap?.let { existingByRel[it.remoteId] }

            val finalRelPath: String
            val finalFileName: String
            val actionLabel: String
            if (targetEntry != null) {
                writeTextFile(cr, targetEntry.uri, encoded)
                finalRelPath = targetEntry.relativePath
                finalFileName = targetEntry.name
                actionLabel = "已更新"
            } else {
                var fileName = ObsidianMarkdownCodec.sanitizeFileName(title, note.id)
                val sameName = existingByLower[fileName.lowercase(Locale.US)]
                if (sameName != null) {
                    val existingRaw = runCatching { readTextFile(cr, sameName.uri) }.getOrNull().orEmpty()
                    val decoded = ObsidianMarkdownCodec.decode(sameName.name, existingRaw)
                    if (decoded.wantNoteId == note.id) {
                        writeTextFile(cr, sameName.uri, encoded)
                        finalRelPath = sameName.relativePath
                        finalFileName = sameName.name
                        actionLabel = "已更新"
                    } else {
                        val base = fileName.removeSuffix(".md")
                        fileName = "${base}-${note.id.take(6)}.md"
                        val createdUri = DocumentsContract.createDocument(cr, folderUri, "text/markdown", fileName)
                            ?: error("无法在 Atomd 仓库创建文件「$fileName」")
                        writeTextFile(cr, createdUri, encoded)
                        finalRelPath = if (relBase.isEmpty()) fileName else "$relBase/$fileName"
                        finalFileName = fileName
                        actionLabel = "已新建"
                    }
                } else {
                    val createdUri = DocumentsContract.createDocument(cr, folderUri, "text/markdown", fileName)
                        ?: error("无法在 Atomd 仓库创建文件「$fileName」")
                    writeTextFile(cr, createdUri, encoded)
                    finalRelPath = if (relBase.isEmpty()) fileName else "$relBase/$fileName"
                    finalFileName = fileName
                    actionLabel = "已新建"
                }
            }

            val now = System.currentTimeMillis()
            spaceMappings[note.id] = ExternalNoteMapping(
                localNoteId = note.id,
                remoteId = finalRelPath,
                remoteSpaceId = spaceKey,
                lastSyncedRemoteUpdatedMs = now,
                lastSyncedLocalUpdatedMs = note.updatedAt,
                contentHash = lHash,
            )
            val otherMappings = cfg.mappings.filterNot { it.remoteSpaceId == spaceKey }
            AtomdConfigStore.save(
                context,
                cfg.copy(mappings = otherMappings + spaceMappings.values, lastSyncAt = now),
            )
            val label = folderDisplayName.ifBlank { "仓库根目录" }
            "已发送到 Atomd「$label」：$finalFileName（$actionLabel）"
        }
    }

}
