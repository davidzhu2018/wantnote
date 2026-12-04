package com.davidzhu.wantnote.sync

import android.content.Context
import androidx.room.withTransaction
import com.davidzhu.wantnote.data.AiProvider
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.DinoxCachedBox
import com.davidzhu.wantnote.data.DinoxSyncRule
import com.davidzhu.wantnote.data.MediaReferenceScanner
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.data.DeletedNote
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.NoteBlock
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteDatabase
import com.davidzhu.wantnote.data.NoteLink
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.NoteTagCrossRef
import com.davidzhu.wantnote.data.SettingsRepository
import com.davidzhu.wantnote.data.SyncMethod
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.sync.dinox.DinoxBoxSyncWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.StringWriter
import java.io.Writer
import java.nio.charset.StandardCharsets

/**
 * Uploads notes, tags, boxes, links, attachments, custom fonts and all user
 * settings (theme, custom themes, editor preferences, AI providers, Dinox sync
 * rules & cached boxes, sealed Dinox token) to a dedicated `wantnote/` folder
 * on the selected remote (WebDAV or S3), and downloads them back with a
 * last-write merge on [Note.updatedAt].
 *
 * WebDAV / S3 credentials themselves stay in the local Room settings row and
 * are never written to the remote payload or overwritten during download.
 */
class CloudSyncService(
    private val notes: NoteRepository,
    private val settingsRepository: SettingsRepository,
    private val media: MediaStorage,
    private val dinox: com.davidzhu.wantnote.sync.dinox.DinoxSyncService? = null,
    private val db: NoteDatabase? = null,
    private val context: Context? = null,
    private val credentialVault: SyncCredentialVault? = null,
) {
    /** 0.30.2（P1 统一互斥锁）：所有手动/自动上传下载统一串行，避免并发同步写坏状态。 */
    private val syncMutex = Mutex()
    /** 0.23.0（P0 安全）：将 Room settings 表遗留的明文 WebDAV/S3 密码自动迁移到 Android Keystore 并清空明文列。 */
    suspend fun migrateLegacyCredentialsToVault() = withContext(Dispatchers.IO) {
        val vault = credentialVault ?: return@withContext
        val cur = settingsRepository.get()
        var migrated = false
        if (cur.webdavPassword.isNotBlank()) {
            vault.saveWebDavPassword(cur.webdavPassword)
            migrated = true
        }
        if (cur.s3SecretKey.isNotBlank()) {
            vault.saveS3SecretKey(cur.s3SecretKey)
            migrated = true
        }
        if (migrated) {
            settingsRepository.update { it.copy(webdavPassword = "", s3SecretKey = "") }
        }
    }

    /** 读取解密后的完整同步配置（密码优先来自 Android Keystore，兼容老明文回退）。 */
    suspend fun resolvedSettings(): AppSettings {
        val cur = settingsRepository.get()
        val vault = credentialVault ?: return cur
        val wdPass = vault.loadWebDavPassword().ifBlank { cur.webdavPassword }
        val s3Sec = vault.loadS3SecretKey().ifBlank { cur.s3SecretKey }
        return cur.copy(webdavPassword = wdPass, s3SecretKey = s3Sec)
    }

    /** 将凭据加密写入 Keystore，仅把非敏感连接配置写入 Room。 */
    suspend fun saveCredentialsSecurely(draft: AppSettings) {
        credentialVault?.saveWebDavPassword(draft.webdavPassword)
        credentialVault?.saveS3SecretKey(draft.s3SecretKey)
        settingsRepository.update { current ->
            current.copy(
                syncMethod = draft.syncMethod,
                webdavUrl = draft.webdavUrl.trim(),
                webdavUsername = draft.webdavUsername.trim(),
                webdavPassword = if (credentialVault != null) "" else draft.webdavPassword,
                s3Endpoint = draft.s3Endpoint.trim(),
                s3Bucket = draft.s3Bucket.trim(),
                s3Region = draft.s3Region.trim(),
                s3AccessKey = draft.s3AccessKey.trim(),
                s3SecretKey = if (credentialVault != null) "" else draft.s3SecretKey,
                s3Prefix = draft.s3Prefix.trim(),
            )
        }
    }

    /** 0.25.5：校验当前配置是否具备可用的云同步凭据。 */
    fun isConfigured(settings: AppSettings): Boolean = runCatching { validate(settings) }.isSuccess

    /** 0.25.5：轻量拉取云端 wantnote/manifest.json 的 exportedAt 时间戳，用于检测云端变更。 */
    suspend fun fetchRemoteManifestTimestamp(): Long = withContext(Dispatchers.IO) {
        val settings = resolvedSettings()
        if (!isConfigured(settings)) return@withContext 0L
        val backend = clientFor(settings)
        val head = runCatching { backend.readHeadText("wantnote/manifest.json", 4096) }.getOrNull() ?: return@withContext 0L
        CloudSyncCoordinator.parseManifestExportedAt(head)
    }

    suspend fun testAndSave(
        draft: AppSettings,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            onProgress(0.2f, "正在校验配置…")
            validate(draft)
            onProgress(0.55f, "正在测试远程连接…")
            clientFor(draft).test()
            onProgress(0.9f, "正在加密保存凭据到 Keystore…")
            saveCredentialsSecurely(draft)
            "已测试并保存"
        }.recoverCatching { error ->
            throw SyncException(safe(error, draft))
        }
    }

    suspend fun upload(
        forceFull: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            uploadLocked(forceFull = forceFull, onProgress = onProgress)
        }
    }

    private suspend fun uploadLocked(
        forceFull: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> {
        val startedAt = System.currentTimeMillis()
        var contentSummary = "本地快照"
        var directionLabel = if (forceFull) "强制上传" else "上传（增量）"
        val settings = resolvedSettings()
        val result = runCatching {
            onProgress(0.05f, "正在连接云端存储…")
            validate(settings)
            val backend = clientFor(settings)
            backend.ensureAppFolder()
            onProgress(0.12f, "正在整理本地笔记与配置快照…")
            val snapshot = exportSnapshot()

            val plan = if (forceFull) {
                SyncIncrementalPlanner.UploadDiffPlan(
                    isFullUpload = true,
                    hasChanges = true,
                    changedNoteCount = snapshot.notes.size,
                    attachmentsToUpload = snapshot.attachments,
                    fontsToUpload = snapshot.fonts,
                )
            } else {
                onProgress(0.18f, "正在流式拉取云端清单进行增量比对…")
                val tempRemote = File.createTempFile("wantnote-remote-manifest-", ".json", context?.cacheDir)
                val remoteSnapshot = try {
                    val found = backend.getFileOrNull("wantnote/manifest.json", tempRemote)
                    if (!found || tempRemote.length() == 0L) {
                        null
                    } else {
                        SyncSnapshot.fromJsonFile(tempRemote, skipBlocks = true)
                    }
                } finally {
                    runCatching { tempRemote.delete() }
                }
                // 0.37.1（P1-A）：空本地防误删云端护栏
                if (snapshot.notes.isEmpty() && remoteSnapshot != null && remoteSnapshot.notes.isNotEmpty()) {
                    throw SyncException(
                        "安全保护：本机当前无任何笔记，但云端已有 ${remoteSnapshot.notes.size} 篇笔记，已阻止增量上传以防误删云端数据。请先执行「下载（增量）」，如确认要清空云端请使用「强制上传」。",
                    )
                }
                SyncIncrementalPlanner.planUpload(snapshot, remoteSnapshot)
            }

            if (!forceFull && plan.isFullUpload) {
                directionLabel = "上传（全量）"
            }

            val pendingOrphanCleanup = context?.let { AutoCloudSyncStore(it).isPendingRemoteOrphanCleanup() } == true
            val remoteMediaSizes = runCatching { backend.listFileSizes("wantnote/media") }.getOrDefault(emptyMap())
            val remoteFontSizes = runCatching { backend.listFileSizes("wantnote/fonts") }.getOrDefault(emptyMap())

            // 0.30.6：收集需要从云端清理的失效/未引用附件（含删笔记移除的附件 + 云端目录中残留的孤儿文件）。
            val remoteFilesToDelete = LinkedHashSet<String>()
            plan.attachmentsToDelete.forEach { rel ->
                MediaReferenceScanner.sanitizeRelativePath(rel)?.let { remoteFilesToDelete += it }
            }
            plan.fontsToDelete.forEach { rel ->
                MediaReferenceScanner.sanitizeRelativePath(rel)?.let { remoteFilesToDelete += it }
            }
            val allowOrphanScan = snapshot.notes.isNotEmpty() || plan.deletedNoteCount > 0 || pendingOrphanCleanup || forceFull
            if (allowOrphanScan) {
                val localMediaNames = snapshot.attachments.mapTo(HashSet()) { it.relativePath.substringAfterLast('/') }
                remoteMediaSizes.keys.forEach { remoteName ->
                    if (remoteName.isNotBlank() && remoteName !in localMediaNames) {
                        MediaReferenceScanner.sanitizeRelativePath("media/$remoteName")?.let { remoteFilesToDelete += it }
                    }
                }
                val localFontNames = snapshot.fonts.mapTo(HashSet()) { it.relativePath.substringAfterLast('/') }
                remoteFontSizes.keys.forEach { remoteName ->
                    if (remoteName.isNotBlank() && remoteName !in localFontNames) {
                        MediaReferenceScanner.sanitizeRelativePath("fonts/$remoteName")?.let { remoteFilesToDelete += it }
                    }
                }
            }

            if (!forceFull && !plan.hasChanges && remoteFilesToDelete.isEmpty()) {
                context?.let { AutoCloudSyncStore(it).setPendingRemoteOrphanCleanup(false) }
                contentSummary = "增量比对无变更（共 ${snapshot.notes.size} 篇笔记）"
                onProgress(1f, "云端已是最新")
                return@runCatching "云端已是最新（增量比对无变更，跳过上传）"
            }

            val attachmentsToSend = plan.attachmentsToUpload
            val fontsToSend = plan.fontsToUpload
            val totalFiles = (attachmentsToSend.size + fontsToSend.size).coerceAtLeast(1)
            var doneFiles = 0
            var uploadedFiles = 0

            attachmentsToSend.forEach { item ->
                val file = media.safeFileFor(item.relativePath)
                if (file != null && file.exists() && file.length() > 0L) {
                    val remoteSize = remoteMediaSizes[file.name]
                    val shouldSend = forceFull || !plan.isFullUpload || remoteSize == null || remoteSize != file.length()
                    if (shouldSend) {
                        runCatching { backend.putFile("wantnote/${item.relativePath}", file) }
                            .onSuccess { uploadedFiles += 1 }
                            .onFailure { err ->
                                val msg = err.message.orEmpty()
                                if ("403" !in msg && "400" !in msg) throw err
                            }
                    }
                }
                doneFiles += 1
                onProgress(
                    0.22f + 0.55f * (doneFiles.toFloat() / totalFiles),
                    if (forceFull) "正在强制上传附件 ($doneFiles/$totalFiles)…" else "正在增量上传附件 ($doneFiles/$totalFiles)…",
                )
            }
            fontsToSend.forEach { item ->
                val file = media.safeFileFor(item.relativePath)
                if (file != null && file.exists() && file.length() > 0L) {
                    val remoteSize = remoteFontSizes[file.name]
                    val shouldSend = forceFull || !plan.isFullUpload || remoteSize == null || remoteSize != file.length()
                    if (shouldSend) {
                        runCatching { backend.putFile("wantnote/${item.relativePath}", file) }
                            .onSuccess { uploadedFiles += 1 }
                            .onFailure { err ->
                                val msg = err.message.orEmpty()
                                if ("403" !in msg && "400" !in msg) throw err
                            }
                    }
                }
                doneFiles += 1
                onProgress(
                    0.22f + 0.55f * (doneFiles.toFloat() / totalFiles),
                    if (forceFull) "正在强制上传字体 ($doneFiles/$totalFiles)…" else "正在增量上传字体 ($doneFiles/$totalFiles)…",
                )
            }

            var deletedRemoteFiles = 0
            if (remoteFilesToDelete.isNotEmpty()) {
                val totalDel = remoteFilesToDelete.size
                remoteFilesToDelete.forEachIndexed { idx, rel ->
                    runCatching { backend.deleteFile("wantnote/$rel") }
                        .onSuccess { deletedRemoteFiles += 1 }
                    onProgress(
                        0.78f + 0.12f * ((idx + 1).toFloat() / totalDel),
                        "正在清理云端未引用附件 (${idx + 1}/$totalDel)…",
                    )
                }
            }

            if (forceFull || plan.isFullUpload || plan.hasChanges) {
                onProgress(0.92f, "正在流式写入并上传清单 manifest.json…")
                val tempManifest = File.createTempFile("wantnote-manifest-", ".json", context?.cacheDir)
                try {
                    snapshot.writeJsonToFile(tempManifest)
                    backend.putJsonFile("wantnote/manifest.json", tempManifest)
                } finally {
                    runCatching { tempManifest.delete() }
                }
            }
            onProgress(1f, "上传完成")
            contentSummary = if (forceFull || plan.isFullUpload) {
                buildString {
                    append("笔记 ${snapshot.notes.size} 篇 · 卡片盒 ${snapshot.boxes.size} 个 · 上传文件 $uploadedFiles 个")
                    if (deletedRemoteFiles > 0) append(" · 清理云端文件 $deletedRemoteFiles 个")
                }
            } else {
                val parts = mutableListOf<String>()
                if (plan.changedNoteCount > 0) parts += "变更笔记 ${plan.changedNoteCount} 篇"
                if (plan.deletedNoteCount > 0) parts += "删除笔记 ${plan.deletedNoteCount} 篇"
                if (uploadedFiles > 0) parts += "上传文件 $uploadedFiles 个"
                if (deletedRemoteFiles > 0) parts += "清理云端文件 $deletedRemoteFiles 个"
                if (parts.isEmpty()) "同步配置与元数据" else parts.joinToString(" · ")
            }
            context?.let { ctx ->
                val autoStore = AutoCloudSyncStore(ctx)
                if (forceFull || plan.isFullUpload || plan.hasChanges) {
                    autoStore.setLastKnownRemoteExportedAt(snapshot.exportedAt)
                }
                val maxLocal = runCatching { notes.latestLocalChangeAt() }.getOrDefault(
                    snapshot.notes.maxOfOrNull { it.updatedAt } ?: 0L,
                )
                if (maxLocal > 0L) autoStore.setLastSyncedLocalUpdatedAt(maxLocal)
                autoStore.setPendingRemoteOrphanCleanup(false)
            }
            if (forceFull) {
                val delSuffix = if (deletedRemoteFiles > 0) "，清理云端 $deletedRemoteFiles 个未引用文件" else ""
                "已强制全量上传 ${snapshot.notes.size} 条笔记、${snapshot.boxes.size} 个卡片盒与 $uploadedFiles 个附件/字体$delSuffix"
            } else if (plan.isFullUpload) {
                "云端为空，已全量上传 ${snapshot.notes.size} 条笔记、${snapshot.boxes.size} 个卡片盒与 $uploadedFiles 个附件/字体"
            } else if (!plan.hasChanges && deletedRemoteFiles > 0) {
                "已同步清理云端 $deletedRemoteFiles 个未引用附件/字体"
            } else {
                val parts = mutableListOf<String>()
                if (plan.changedNoteCount > 0) parts += "变更 ${plan.changedNoteCount} 条笔记"
                if (plan.deletedNoteCount > 0) parts += "删除 ${plan.deletedNoteCount} 条笔记"
                if (uploadedFiles > 0) parts += "新增/更新 $uploadedFiles 个附件/字体"
                if (deletedRemoteFiles > 0) parts += "清理云端 $deletedRemoteFiles 个附件/字体"
                if (parts.isEmpty()) "已增量上传：同步配置与元数据变更" else "已增量上传：${parts.joinToString("、")}"
            }
        }.recoverCatching { error ->
            if (error is CancellationException) throw error
            throw SyncException(safe(error, settings))
        }
        context?.let { ctx ->
            CloudSyncHistoryStore(ctx).record(
                CloudSyncHistoryRecord(
                    startedAt = startedAt,
                    direction = directionLabel,
                    summary = contentSummary,
                    success = result.isSuccess,
                    resultMessage = result.getOrElse { it.message ?: "上传失败" },
                    durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L),
                ),
            )
        }
        return result
    }

    suspend fun download(
        forceFull: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            downloadLocked(forceFull = forceFull, onProgress = onProgress)
        }
    }

    private suspend fun downloadLocked(
        forceFull: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<String> {
        val startedAt = System.currentTimeMillis()
        var contentSummary = "云端快照"
        var directionLabel = if (forceFull) "强制下载" else "下载（增量）"
        val settings = resolvedSettings()
        val result = runCatching {
            onProgress(0.08f, "正在连接云端读取清单…")
            validate(settings)
            val backend = clientFor(settings)
            val tempRemote = File.createTempFile("wantnote-remote-manifest-", ".json", context?.cacheDir)
            val snapshot = try {
                val found = backend.getFileOrNull("wantnote/manifest.json", tempRemote)
                if (!found || tempRemote.length() == 0L) {
                    throw SyncException("下载失败（HTTP 404）：云端尚未上传过清单 manifest.json")
                }
                onProgress(0.2f, "正在流式解析云端快照…")
                SyncSnapshot.fromJsonFile(tempRemote, skipBlocks = false)
            } finally {
                runCatching { tempRemote.delete() }
            }
            val localNotesNow = notes.getAllNotes()
            val localWasEmpty = localNotesNow.isEmpty()
            if (!forceFull && localWasEmpty) {
                directionLabel = "下载（全量）"
            }
            contentSummary = "笔记 ${snapshot.notes.size} 篇 · 卡片盒 ${snapshot.boxes.size} 个 · 附件 ${snapshot.attachments.size} 个"

            val boxIdMap = mutableMapOf<String, String>()
            var applied = 0
            var deletedLocalCount = 0

            if (forceFull && db != null) {
                onProgress(0.35f, "正在强制清空本地并写入云端全量数据…")
                db.withTransaction {
                    db.tagDao().deleteAllCrossRefs()
                    db.noteLinkDao().deleteAll()
                    db.blockDao().deleteAll()
                    db.noteDao().deleteAll()
                    db.noteBoxDao().deleteAll()
                    db.tagDao().deleteAll()
                    if (snapshot.boxes.isNotEmpty()) db.noteBoxDao().upsertAll(snapshot.boxes)
                    if (snapshot.notes.isNotEmpty()) db.noteDao().upsertAll(snapshot.notes)
                    if (snapshot.blocks.isNotEmpty()) {
                        db.blockDao().upsertAll(
                            snapshot.blocks.mapIndexed { idx, b -> b.copy(sortOrder = idx) },
                        )
                    }
                }
                snapshot.boxes.forEach { boxIdMap[it.id] = it.id }
                if (snapshot.deletedNotes.isNotEmpty()) {
                    runCatching { notes.upsertDeletedNotes(snapshot.deletedNotes) }
                }
                applied = snapshot.notes.size
            } else {
                // 1. 先合并/创建远端卡片盒，建立 remoteBoxId -> localBoxId 映射。
                snapshot.boxes.forEach { remoteBox ->
                    val localBox = notes.mergeRemoteBox(remoteBox)
                    boxIdMap[remoteBox.id] = localBox.id
                }

                onProgress(0.35f, "正在增量比对并合并 ${snapshot.notes.size} 条笔记…")
                // 1.5 0.23.0（P1 Tombstone 同步删除语义）：通过 SyncConflictResolver 传播远端删除墓碑。
                val localTombstones = runCatching { notes.getAllDeletedNotes() }.getOrDefault(emptyList())
                val diffPlan = SyncConflictResolver.computePlan(
                    localNotes = localNotesNow,
                    remoteNotes = snapshot.notes,
                    localTombstones = localTombstones,
                    remoteTombstones = snapshot.deletedNotes,
                )
                diffPlan.toDeleteLocalIds.forEach { delId ->
                    runCatching {
                        notes.deleteNote(delId)
                        deletedLocalCount += 1
                    }
                }
                if (diffPlan.mergedTombstones.isNotEmpty()) {
                    runCatching { notes.upsertDeletedNotes(diffPlan.mergedTombstones) }
                }
                val applyIds = diffPlan.toApplyRemote.mapTo(HashSet()) { it.id }

                // 2. 合并笔记与块（携带映射后的卡片盒归属）。
                val blocksByNote = snapshot.blocks.groupBy { it.noteId }
                snapshot.notes.forEach { remote ->
                    if (remote.id !in applyIds) return@forEach
                    val mappedBoxId = resolveMappedBoxId(
                        rawBoxId = remote.boxId,
                        fallbackName = snapshot.noteBoxNames[remote.id].orEmpty(),
                        boxIdMap = boxIdMap,
                        exportedAt = snapshot.exportedAt,
                    )
                    val used = notes.mergeRemoteNote(
                        remote.copy(boxId = mappedBoxId),
                        blocksByNote[remote.id].orEmpty(),
                    )
                    if (used) applied += 1
                }
            }
            onProgress(0.65f, "正在同步本地 Markdown 文件与双链…")
            runCatching { notes.ensureMarkdownFiles() }

            // 3. 合并双链（note_links）。
            if (snapshot.noteLinks.isNotEmpty() && db != null) {
                val existingIds = notes.getAllNotes().mapTo(HashSet()) { it.id }
                val validLinks = snapshot.noteLinks.filter {
                    it.sourceNoteId in existingIds && it.targetNoteId in existingIds
                }
                if (validLinks.isNotEmpty()) {
                    db.noteLinkDao().insertAll(validLinks)
                }
            }

            onProgress(0.8f, "正在恢复配置与下载附件…")
            // 4. 恢复全部用户配置（主题、自定义主题、字号、日夜、编辑器、字体、压缩、AI 模型选择、Dinox 密文等），
            //    严格保留本机的 WebDAV / S3 连接地址与凭据不被覆盖。
            val remoteSettings = snapshot.userSettings
            if (remoteSettings != null || snapshot.dinoxTokenSealed.isNotBlank()) {
                settingsRepository.update { current ->
                    val merged = if (remoteSettings != null) {
                        remoteSettings.applyOnto(current)
                    } else {
                        current
                    }
                    if (snapshot.dinoxTokenSealed.isNotBlank()) {
                        merged.copy(
                            dinoxTokenSealed = snapshot.dinoxTokenSealed,
                            dinoxSealMethod = snapshot.dinoxSealMethod,
                        )
                    } else {
                        merged
                    }
                }
                if (snapshot.dinoxTokenSealed.isNotBlank()) {
                    runCatching { dinox?.importSealedToken() }
                }
            }

            // 5. 恢复 AI 提供商配置（设置 → AI设置）。
            if (snapshot.aiProviders.isNotEmpty() && db != null) {
                val dao = db.aiProviderDao()
                val localById = dao.getAll().associateBy { it.id }
                snapshot.aiProviders.forEach { provider ->
                    val existing = localById[provider.id]
                    val merged = if (existing != null) {
                        provider.copy(
                            apiKey = existing.apiKey.ifBlank { provider.apiKey },
                            baseUrl = existing.baseUrl.ifBlank { provider.baseUrl },
                        )
                    } else {
                        provider
                    }
                    dao.upsert(merged)
                }
            }

            // 6. 恢复生态互联卡片盒同步规则与 Dinox 卡片盒缓存，并重建自动同步调度。
            if (snapshot.dinoxCachedBoxes.isNotEmpty() && db != null) {
                db.dinoxBoxDao().upsertAll(snapshot.dinoxCachedBoxes)
            }
            if (snapshot.dinoxSyncRules.isNotEmpty() && db != null) {
                val mappedRules = snapshot.dinoxSyncRules.map { rule ->
                    if (rule.followDinoxName) {
                        rule.copy(targetBoxId = "")
                    } else {
                        val mappedTarget = resolveMappedBoxId(
                            rawBoxId = rule.targetBoxId,
                            fallbackName = snapshot.ruleTargetBoxNames[rule.id].orEmpty(),
                            boxIdMap = boxIdMap,
                            exportedAt = snapshot.exportedAt,
                        )
                        rule.copy(targetBoxId = mappedTarget)
                    }
                }
                db.dinoxSyncRuleDao().upsertAll(mappedRules)
                context?.let { ctx ->
                    runCatching {
                        DinoxBoxSyncWorker.syncAllSchedules(ctx, db?.dinoxSyncRuleDao()?.getAll().orEmpty())
                    }
                }
            }

            // 7. 合并标签与笔记-标签关联。
            val idMap = mutableMapOf<String, String>()
            snapshot.tags.forEach { remote ->
                val local = notes.mergeRemoteTag(remote)
                idMap[remote.id] = local.id
            }
            snapshot.noteTags.forEach { ref ->
                val localTagId = idMap[ref.tagId] ?: ref.tagId
                notes.attachTag(ref.noteId, localTagId)
            }

            // 8. 下载附件与自定义字体（强制下载时无视本地缓存全部重下；增量模式跳过大小一致的本地文件）。
            var downloaded = 0
            val allRemoteFiles = snapshot.attachments + snapshot.fonts
            allRemoteFiles.forEachIndexed { idx, item ->
                val safeRel = MediaReferenceScanner.sanitizeRelativePath(item.relativePath)
                val dest = safeRel?.let { media.safeFileFor(it) }
                if (dest != null && safeRel != null) {
                    val hashMismatch = item.sha256.isNotEmpty() &&
                        dest.exists() &&
                        dest.length() == item.size &&
                        runCatching { media.sha256(safeRel) }.getOrNull() != item.sha256
                    val need = forceFull || !dest.exists() || dest.length() != item.size || hashMismatch
                    if (need) {
                        dest.parentFile?.mkdirs()
                        val tmp = File(dest.parentFile, dest.name + ".part")
                        backend.getFile("wantnote/$safeRel", tmp)
                        if (dest.exists()) dest.delete()
                        if (!tmp.renameTo(dest)) {
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                        downloaded += 1
                    }
                }
                if (allRemoteFiles.isNotEmpty()) {
                    onProgress(0.8f + 0.18f * ((idx + 1).toFloat() / allRemoteFiles.size), "正在下载文件 (${idx + 1}/${allRemoteFiles.size})…")
                }
            }
            context?.let { ctx ->
                val autoStore = AutoCloudSyncStore(ctx)
                if (snapshot.exportedAt > 0L) autoStore.setLastKnownRemoteExportedAt(snapshot.exportedAt)
                val maxLocal = runCatching { notes.getAllNotes().maxOfOrNull { it.updatedAt } ?: 0L }.getOrDefault(0L)
                if (maxLocal > 0L) autoStore.setLastSyncedLocalUpdatedAt(maxLocal)
            }
            onProgress(1f, "下载完成")
            when {
                forceFull ->
                    "已强制全量下载覆盖：$applied 条笔记、${snapshot.boxes.size} 个卡片盒、$downloaded 个附件/字体与用户配置"
                localWasEmpty ->
                    "本地为空，已全量下载 $applied 条笔记、${snapshot.boxes.size} 个卡片盒与 $downloaded 个附件/字体"
                applied == 0 && deletedLocalCount == 0 && downloaded == 0 ->
                    "本地已是最新（增量比对无变更）"
                else ->
                    "已增量下载合并：更新或新增 $applied 条笔记，写入 $downloaded 个文件并同步配置"
            }
        }.recoverCatching { error ->
            if (error is CancellationException) throw error
            throw SyncException(safe(error, settings))
        }
        context?.let { ctx ->
            CloudSyncHistoryStore(ctx).record(
                CloudSyncHistoryRecord(
                    startedAt = startedAt,
                    direction = directionLabel,
                    summary = contentSummary,
                    success = result.isSuccess,
                    resultMessage = result.getOrElse { it.message ?: "下载失败" },
                    durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L),
                ),
            )
        }
        return result
    }

    private suspend fun resolveMappedBoxId(
        rawBoxId: String,
        fallbackName: String,
        boxIdMap: MutableMap<String, String>,
        exportedAt: Long,
    ): String {
        val cleanId = rawBoxId.trim()
        val cleanName = fallbackName.trim()
        return when {
            cleanId.isNotEmpty() && boxIdMap.containsKey(cleanId) -> boxIdMap.getValue(cleanId)
            cleanName.isNotEmpty() -> {
                val localBox = notes.mergeRemoteBox(
                    NoteBox(id = cleanId, name = cleanName, createdAt = exportedAt),
                )
                if (cleanId.isNotEmpty()) boxIdMap[cleanId] = localBox.id
                localBox.id
            }
            else -> cleanId
        }
    }

    private suspend fun exportSnapshot(): SyncSnapshot {
        val settings = settingsRepository.get()
        val allNotes = notes.getAllNotes()
        val allBlocks = notes.getAllBlocks()
        val allTags = notes.getAllTags()
        val refs = notes.getAllCrossRefs()
        val allLinks = notes.getAllLinks()
        val allBoxes = notes.getAllBoxes()
        val allDeleted = runCatching { notes.getAllDeletedNotes() }.getOrDefault(emptyList())
        val boxNameById = allBoxes.associate { it.id to it.name }
        val allAiProviders = db?.aiProviderDao()?.getAll().orEmpty()
        val allSyncRules = db?.dinoxSyncRuleDao()?.getAll().orEmpty()
        val allDinoxBoxes = db?.dinoxBoxDao()?.getAll().orEmpty()

        val referenced = MediaReferenceScanner.collectAll(
            notes = allNotes,
            blocks = allBlocks,
            boxes = allBoxes,
            settings = settings,
            fileExists = { rel -> media.safeFileFor(rel)?.exists() == true },
        )
        val attachments = referenced.mapNotNull { path ->
            val file = media.safeFileFor(path) ?: return@mapNotNull null
            if (!file.exists() || !file.isFile) return@mapNotNull null
            SyncAttachment(
                relativePath = path,
                size = file.length(),
                sha256 = media.sha256(path),
            )
        }
        val fontPaths = LinkedHashSet<String>()
        media.fontsDir().listFiles()?.filter { it.isFile }?.forEach { file ->
            fontPaths += "fonts/${file.name}"
        }
        if (settings.customFontPath.isNotBlank()) {
            MediaReferenceScanner.sanitizeRelativePath(settings.customFontPath)?.let { fontPaths += it }
        }
        val fonts = fontPaths.mapNotNull { path ->
            val file = media.safeFileFor(path) ?: return@mapNotNull null
            if (!file.exists() || !file.isFile) return@mapNotNull null
            SyncAttachment(
                relativePath = path,
                size = file.length(),
                sha256 = media.sha256(path),
            )
        }

        return SyncSnapshot(
            exportedAt = System.currentTimeMillis(),
            notes = allNotes,
            blocks = allBlocks,
            tags = allTags,
            noteTags = refs,
            noteLinks = allLinks,
            attachments = attachments,
            fonts = fonts,
            boxes = allBoxes,
            noteBoxNames = allNotes.associate { it.id to boxNameById[it.boxId].orEmpty() },
            aiProviders = allAiProviders.map { it.copy(apiKey = "") },
            dinoxSyncRules = allSyncRules,
            ruleTargetBoxNames = allSyncRules.associate { it.id to boxNameById[it.targetBoxId].orEmpty() },
            dinoxCachedBoxes = allDinoxBoxes,
            userSettings = SyncUserSettings.from(
                settings.copy(
                    mapApiKey = "",
                    flomoMcpToken = "",
                    dedaoMcpToken = "",
                    readwiseToken = "",
                    wereadApiKey = "",
                ),
            ),
            dinoxTokenSealed = settings.dinoxTokenSealed,
            dinoxSealMethod = settings.dinoxSealMethod,
        )
    }

    private fun validate(settings: AppSettings) {
        when (settings.syncMethodOption) {
            SyncMethod.WEBDAV -> {
                if (settings.webdavUrl.isBlank()) throw SyncException("请先填写 WebDAV 服务器地址")
                if (settings.webdavUsername.isBlank() && settings.webdavPassword.isBlank()) {
                    throw SyncException("请先填写 WebDAV 用户名和密码")
                }
            }
            SyncMethod.S3 -> {
                if (settings.s3Endpoint.isBlank()) throw SyncException("请先填写 S3 Endpoint")
                if (settings.s3Bucket.isBlank()) throw SyncException("请先填写 S3 Bucket")
                if (settings.s3AccessKey.isBlank() || settings.s3SecretKey.isBlank()) {
                    throw SyncException("请先填写 S3 Access Key 和 Secret Key")
                }
            }
        }
    }

    private fun clientFor(settings: AppSettings): RemoteBackend {
        return when (settings.syncMethodOption) {
            SyncMethod.WEBDAV -> WebDavBackend(
                WebDavClient(settings.webdavUrl, settings.webdavUsername, settings.webdavPassword),
            )
            SyncMethod.S3 -> S3Backend(
                S3Client(
                    endpoint = settings.s3Endpoint,
                    bucket = settings.s3Bucket,
                    region = settings.s3Region,
                    accessKey = settings.s3AccessKey,
                    secretKey = settings.s3SecretKey,
                    prefix = settings.s3Prefix,
                ),
            )
        }
    }

    private fun safe(error: Throwable, settings: AppSettings): String {
        val secrets = listOf(
            settings.webdavPassword,
            settings.s3AccessKey,
            settings.s3SecretKey,
            settings.webdavUsername,
        )
        return Redacting.message(error, secrets)
    }
}

private interface RemoteBackend {
    fun test()
    fun ensureAppFolder()
    fun putFile(relative: String, file: File)
    fun putText(relative: String, text: String)
    fun putJsonFile(relative: String, file: File) = putFile(relative, file)
    fun getText(relative: String): String
    fun getTextOrNull(relative: String): String?
    fun getFile(relative: String, dest: File)
    fun getFileOrNull(relative: String, dest: File): Boolean
    fun readHeadText(relative: String, maxBytes: Int = 4096): String?
    fun deleteFile(relative: String)
    fun listFileSizes(folderRelative: String): Map<String, Long> = emptyMap()
}

private class WebDavBackend(private val client: WebDavClient) : RemoteBackend {
    override fun test() = client.test()
    override fun ensureAppFolder() {
        client.ensureFolder("wantnote")
        client.ensureFolder("wantnote/media")
        client.ensureFolder("wantnote/fonts")
    }
    override fun putFile(relative: String, file: File) = client.put(relative, file)
    override fun putText(relative: String, text: String) = client.putText(relative, text)
    override fun putJsonFile(relative: String, file: File) = client.putJsonFile(relative, file)
    override fun getText(relative: String): String = client.getText(relative)
    override fun getTextOrNull(relative: String): String? = client.getTextOrNull(relative)
    override fun getFile(relative: String, dest: File) = client.getToFile(relative, dest)
    override fun getFileOrNull(relative: String, dest: File): Boolean = client.getToFileOrNull(relative, dest)
    override fun readHeadText(relative: String, maxBytes: Int): String? = client.readHeadText(relative, maxBytes)
    override fun deleteFile(relative: String) = client.deleteFile(relative)
    override fun listFileSizes(folderRelative: String): Map<String, Long> = client.listFileSizes(folderRelative)
}

private class S3Backend(private val client: S3Client) : RemoteBackend {
    override fun test() = client.test()
    override fun ensureAppFolder() {
        // S3 has no real folders; keys create the prefix on upload.
    }
    override fun putFile(relative: String, file: File) = client.putFile(relative, file)
    override fun putText(relative: String, text: String) = client.putText(relative, text)
    override fun getText(relative: String): String = client.getText(relative)
    override fun getTextOrNull(relative: String): String? = client.getTextOrNull(relative)
    override fun getFile(relative: String, dest: File) = client.getToFile(relative, dest)
    override fun getFileOrNull(relative: String, dest: File): Boolean = client.getToFileOrNull(relative, dest)
    override fun readHeadText(relative: String, maxBytes: Int): String? = client.readHeadText(relative, maxBytes)
    override fun deleteFile(relative: String) = client.deleteFile(relative)
    override fun listFileSizes(folderRelative: String): Map<String, Long> = client.listFileSizes(folderRelative)
}

internal data class SyncAttachment(
    val relativePath: String,
    val size: Long,
    val sha256: String,
)

/**
 * 0.14.0：可随云同步分发的用户设置子集（覆盖通用设置、主题/自建主题、编辑器设置、
 * 附件压缩、AI 默认模型、Dinox 参数），刻意不含 WebDAV/S3 凭据本身。
 */
internal data class SyncUserSettings(
    val themeName: String = AppSettings.DEFAULT.themeName,
    val fontScale: String = AppSettings.DEFAULT.fontScale,
    val dayNight: String = AppSettings.DEFAULT.dayNight,
    val compressImages: Boolean = AppSettings.DEFAULT.compressImages,
    val compressVideos: Boolean = AppSettings.DEFAULT.compressVideos,
    val homeView: String = AppSettings.DEFAULT.homeView,
    val editorFontId: String = AppSettings.DEFAULT.editorFontId,
    val customFontPath: String = AppSettings.DEFAULT.customFontPath,
    val editorMode: String = AppSettings.DEFAULT.editorMode,
    val themeCustomJson: String = AppSettings.DEFAULT.themeCustomJson,
    val aiSummaryProviderId: String = AppSettings.DEFAULT.aiSummaryProviderId,
    val aiSummaryModelId: String = AppSettings.DEFAULT.aiSummaryModelId,
    val aiTitleTagProviderId: String = AppSettings.DEFAULT.aiTitleTagProviderId,
    val aiTitleTagModelId: String = AppSettings.DEFAULT.aiTitleTagModelId,
    val aiSummaryText: String = AppSettings.DEFAULT.aiSummaryText,
    val aiSummaryUpdatedAt: Long = AppSettings.DEFAULT.aiSummaryUpdatedAt,
    val aiSummaryScope: String = AppSettings.DEFAULT.aiSummaryScope,
    val dinoxLastSyncAt: Long = AppSettings.DEFAULT.dinoxLastSyncAt,
    val dinoxSyncBox: String = AppSettings.DEFAULT.dinoxSyncBox,
    val dinoxAutoSyncMinutes: Int = AppSettings.DEFAULT.dinoxAutoSyncMinutes,
    val dinoxBoxesFetchedAt: Long = AppSettings.DEFAULT.dinoxBoxesFetchedAt,
    val aiEnableTitle: Boolean = AppSettings.DEFAULT.aiEnableTitle,
    val aiEnableTag: Boolean = AppSettings.DEFAULT.aiEnableTag,
    val aiEnableBox: Boolean = AppSettings.DEFAULT.aiEnableBox,
    val aiEnableSummary: Boolean = AppSettings.DEFAULT.aiEnableSummary,
    val aiEnableInsight: Boolean = AppSettings.DEFAULT.aiEnableInsight,
    val aiEnableSpeechToText: Boolean = AppSettings.DEFAULT.aiEnableSpeechToText,
    val aiEnableOcr: Boolean = AppSettings.DEFAULT.aiEnableOcr,
    val aiEnableImageGen: Boolean = AppSettings.DEFAULT.aiEnableImageGen,
    val autoCheckUpdate: Boolean = AppSettings.DEFAULT.autoCheckUpdate,
    val profileNickname: String = AppSettings.DEFAULT.profileNickname,
    val profileAvatarPath: String = AppSettings.DEFAULT.profileAvatarPath,
    val heatmapColorHex: String = AppSettings.DEFAULT.heatmapColorHex,
    val uiStyle: String = AppSettings.DEFAULT.uiStyle,
    val mapProvider: String = AppSettings.DEFAULT.mapProvider,
    val mapApiKey: String = AppSettings.DEFAULT.mapApiKey,
    val flomoMcpUrl: String = AppSettings.DEFAULT.flomoMcpUrl,
    val flomoMcpToken: String = AppSettings.DEFAULT.flomoMcpToken,
    val flomoWebhookUrl: String = AppSettings.DEFAULT.flomoWebhookUrl,
    val flomoLastSyncAt: Long = AppSettings.DEFAULT.flomoLastSyncAt,
    val dedaoMcpUrl: String = AppSettings.DEFAULT.dedaoMcpUrl,
    val dedaoMcpToken: String = AppSettings.DEFAULT.dedaoMcpToken,
    val dedaoLastSyncAt: Long = AppSettings.DEFAULT.dedaoLastSyncAt,
    val readwiseToken: String = AppSettings.DEFAULT.readwiseToken,
    val readwiseCategoryBoxesJson: String = AppSettings.DEFAULT.readwiseCategoryBoxesJson,
    val readwiseCategoryTagsJson: String = "{}",
    val readwiseAutoSyncMinutes: Int = AppSettings.DEFAULT.readwiseAutoSyncMinutes,
    val readwiseLastSyncAt: Long = AppSettings.DEFAULT.readwiseLastSyncAt,
    val wereadApiKey: String = AppSettings.DEFAULT.wereadApiKey,
    val wereadBoxId: String = AppSettings.DEFAULT.wereadBoxId,
    val wereadAutoSyncMinutes: Int = AppSettings.DEFAULT.wereadAutoSyncMinutes,
    val wereadLastSyncAt: Long = AppSettings.DEFAULT.wereadLastSyncAt,
) {
    fun applyOnto(local: AppSettings): AppSettings = local.copy(
        themeName = themeName,
        fontScale = fontScale,
        dayNight = dayNight,
        compressImages = compressImages,
        compressVideos = compressVideos,
        homeView = homeView,
        editorFontId = editorFontId,
        customFontPath = customFontPath,
        editorMode = editorMode,
        themeCustomJson = themeCustomJson,
        aiSummaryProviderId = aiSummaryProviderId,
        aiSummaryModelId = aiSummaryModelId,
        aiTitleTagProviderId = aiTitleTagProviderId,
        aiTitleTagModelId = aiTitleTagModelId,
        aiSummaryText = aiSummaryText,
        aiSummaryUpdatedAt = aiSummaryUpdatedAt,
        aiSummaryScope = aiSummaryScope,
        dinoxLastSyncAt = maxOf(local.dinoxLastSyncAt, dinoxLastSyncAt),
        dinoxSyncBox = dinoxSyncBox,
        dinoxAutoSyncMinutes = dinoxAutoSyncMinutes,
        dinoxBoxesFetchedAt = maxOf(local.dinoxBoxesFetchedAt, dinoxBoxesFetchedAt),
        aiEnableTitle = aiEnableTitle,
        aiEnableTag = aiEnableTag,
        aiEnableBox = aiEnableBox,
        aiEnableSummary = aiEnableSummary,
        aiEnableInsight = aiEnableInsight,
        aiEnableSpeechToText = aiEnableSpeechToText,
        aiEnableOcr = aiEnableOcr,
        aiEnableImageGen = aiEnableImageGen,
        autoCheckUpdate = autoCheckUpdate,
        profileNickname = profileNickname,
        profileAvatarPath = profileAvatarPath,
        heatmapColorHex = heatmapColorHex,
        uiStyle = uiStyle,
        mapProvider = local.mapProvider.ifBlank { mapProvider },
        mapApiKey = local.mapApiKey.ifBlank { mapApiKey },
        flomoMcpUrl = local.flomoMcpUrl.ifBlank { flomoMcpUrl },
        flomoMcpToken = local.flomoMcpToken.ifBlank { flomoMcpToken },
        flomoWebhookUrl = local.flomoWebhookUrl.ifBlank { flomoWebhookUrl },
        flomoLastSyncAt = maxOf(local.flomoLastSyncAt, flomoLastSyncAt),
        dedaoMcpUrl = local.dedaoMcpUrl.ifBlank { dedaoMcpUrl },
        dedaoMcpToken = local.dedaoMcpToken.ifBlank { dedaoMcpToken },
        dedaoLastSyncAt = maxOf(local.dedaoLastSyncAt, dedaoLastSyncAt),
        readwiseToken = local.readwiseToken.ifBlank { readwiseToken },
        readwiseCategoryBoxesJson = if (local.readwiseCategoryBoxesJson != "{}" && local.readwiseCategoryBoxesJson.isNotBlank()) local.readwiseCategoryBoxesJson else readwiseCategoryBoxesJson,
        readwiseCategoryTagsJson = if (local.readwiseCategoryTagsJson != "{}" && local.readwiseCategoryTagsJson.isNotBlank()) local.readwiseCategoryTagsJson else readwiseCategoryTagsJson,
        readwiseAutoSyncMinutes = if (local.readwiseAutoSyncMinutes > 0) local.readwiseAutoSyncMinutes else readwiseAutoSyncMinutes,
        readwiseLastSyncAt = maxOf(local.readwiseLastSyncAt, readwiseLastSyncAt),
        wereadApiKey = local.wereadApiKey.ifBlank { wereadApiKey },
        wereadBoxId = local.wereadBoxId.ifBlank { wereadBoxId },
        wereadAutoSyncMinutes = if (local.wereadAutoSyncMinutes > 0) local.wereadAutoSyncMinutes else wereadAutoSyncMinutes,
        wereadLastSyncAt = maxOf(local.wereadLastSyncAt, wereadLastSyncAt),
    )

    fun toJsonObject(): JSONObject = JSONObject()
        .put("themeName", themeName)
        .put("fontScale", fontScale)
        .put("dayNight", dayNight)
        .put("compressImages", compressImages)
        .put("compressVideos", compressVideos)
        .put("homeView", homeView)
        .put("editorFontId", editorFontId)
        .put("customFontPath", customFontPath)
        .put("editorMode", editorMode)
        .put("themeCustomJson", themeCustomJson)
        .put("aiSummaryProviderId", aiSummaryProviderId)
        .put("aiSummaryModelId", aiSummaryModelId)
        .put("aiTitleTagProviderId", aiTitleTagProviderId)
        .put("aiTitleTagModelId", aiTitleTagModelId)
        .put("aiSummaryText", aiSummaryText)
        .put("aiSummaryUpdatedAt", aiSummaryUpdatedAt)
        .put("aiSummaryScope", aiSummaryScope)
        .put("dinoxLastSyncAt", dinoxLastSyncAt)
        .put("dinoxSyncBox", dinoxSyncBox)
        .put("dinoxAutoSyncMinutes", dinoxAutoSyncMinutes)
        .put("dinoxBoxesFetchedAt", dinoxBoxesFetchedAt)
        .put("aiEnableTitle", aiEnableTitle)
        .put("aiEnableTag", aiEnableTag)
        .put("aiEnableBox", aiEnableBox)
        .put("aiEnableSummary", aiEnableSummary)
        .put("aiEnableInsight", aiEnableInsight)
        .put("aiEnableSpeechToText", aiEnableSpeechToText)
        .put("aiEnableOcr", aiEnableOcr)
        .put("aiEnableImageGen", aiEnableImageGen)
        .put("autoCheckUpdate", autoCheckUpdate)
        .put("profileNickname", profileNickname)
        .put("profileAvatarPath", profileAvatarPath)
        .put("heatmapColorHex", heatmapColorHex)
        .put("uiStyle", uiStyle)
        .put("mapProvider", mapProvider)
        .put("mapApiKey", mapApiKey)
        .put("flomoMcpUrl", flomoMcpUrl)
        .put("flomoMcpToken", flomoMcpToken)
        .put("flomoWebhookUrl", flomoWebhookUrl)
        .put("flomoLastSyncAt", flomoLastSyncAt)
        .put("dedaoMcpUrl", dedaoMcpUrl)
        .put("dedaoMcpToken", dedaoMcpToken)
        .put("dedaoLastSyncAt", dedaoLastSyncAt)
        .put("readwiseToken", readwiseToken)
        .put("readwiseCategoryBoxesJson", readwiseCategoryBoxesJson)
        .put("readwiseCategoryTagsJson", readwiseCategoryTagsJson)
        .put("readwiseAutoSyncMinutes", readwiseAutoSyncMinutes)
        .put("readwiseLastSyncAt", readwiseLastSyncAt)
        .put("wereadApiKey", wereadApiKey)
        .put("wereadBoxId", wereadBoxId)
        .put("wereadAutoSyncMinutes", wereadAutoSyncMinutes)
        .put("wereadLastSyncAt", wereadLastSyncAt)

    companion object {
        fun from(settings: AppSettings): SyncUserSettings = SyncUserSettings(
            themeName = settings.themeName,
            fontScale = settings.fontScale,
            dayNight = settings.dayNight,
            compressImages = settings.compressImages,
            compressVideos = settings.compressVideos,
            homeView = settings.homeView,
            editorFontId = settings.editorFontId,
            customFontPath = settings.customFontPath,
            editorMode = settings.editorMode,
            themeCustomJson = settings.themeCustomJson,
            aiSummaryProviderId = settings.aiSummaryProviderId,
            aiSummaryModelId = settings.aiSummaryModelId,
            aiTitleTagProviderId = settings.aiTitleTagProviderId,
            aiTitleTagModelId = settings.aiTitleTagModelId,
            aiSummaryText = settings.aiSummaryText,
            aiSummaryUpdatedAt = settings.aiSummaryUpdatedAt,
            aiSummaryScope = settings.aiSummaryScope,
            dinoxLastSyncAt = settings.dinoxLastSyncAt,
            dinoxSyncBox = settings.dinoxSyncBox,
            dinoxAutoSyncMinutes = settings.dinoxAutoSyncMinutes,
            dinoxBoxesFetchedAt = settings.dinoxBoxesFetchedAt,
            aiEnableTitle = settings.aiEnableTitle,
            aiEnableTag = settings.aiEnableTag,
            aiEnableBox = settings.aiEnableBox,
            aiEnableSummary = settings.aiEnableSummary,
            aiEnableInsight = settings.aiEnableInsight,
            aiEnableSpeechToText = settings.aiEnableSpeechToText,
            aiEnableOcr = settings.aiEnableOcr,
            aiEnableImageGen = settings.aiEnableImageGen,
            autoCheckUpdate = settings.autoCheckUpdate,
            profileNickname = settings.profileNickname,
            profileAvatarPath = settings.profileAvatarPath,
            heatmapColorHex = settings.heatmapColorHex,
            uiStyle = settings.uiStyle,
            mapProvider = settings.mapProvider,
            mapApiKey = settings.mapApiKey,
            flomoMcpUrl = settings.flomoMcpUrl,
            flomoMcpToken = settings.flomoMcpToken,
            flomoWebhookUrl = settings.flomoWebhookUrl,
            flomoLastSyncAt = settings.flomoLastSyncAt,
            dedaoMcpUrl = settings.dedaoMcpUrl,
            dedaoMcpToken = settings.dedaoMcpToken,
            dedaoLastSyncAt = settings.dedaoLastSyncAt,
            readwiseToken = settings.readwiseToken,
            readwiseCategoryBoxesJson = settings.readwiseCategoryBoxesJson,
        readwiseCategoryTagsJson = settings.readwiseCategoryTagsJson,
            readwiseAutoSyncMinutes = settings.readwiseAutoSyncMinutes,
            readwiseLastSyncAt = settings.readwiseLastSyncAt,
            wereadApiKey = settings.wereadApiKey,
            wereadBoxId = settings.wereadBoxId,
            wereadAutoSyncMinutes = settings.wereadAutoSyncMinutes,
            wereadLastSyncAt = settings.wereadLastSyncAt,
        )

        fun fromJsonObject(obj: JSONObject): SyncUserSettings {
            val d = AppSettings.DEFAULT
            return SyncUserSettings(
                themeName = obj.optString("themeName", d.themeName),
                fontScale = obj.optString("fontScale", d.fontScale),
                dayNight = obj.optString("dayNight", d.dayNight),
                compressImages = obj.optBoolean("compressImages", d.compressImages),
                compressVideos = obj.optBoolean("compressVideos", d.compressVideos),
                homeView = obj.optString("homeView", d.homeView),
                editorFontId = obj.optString("editorFontId", d.editorFontId),
                customFontPath = obj.optString("customFontPath", d.customFontPath),
                editorMode = obj.optString("editorMode", d.editorMode),
                themeCustomJson = obj.optString("themeCustomJson", d.themeCustomJson),
                aiSummaryProviderId = obj.optString("aiSummaryProviderId", d.aiSummaryProviderId),
                aiSummaryModelId = obj.optString("aiSummaryModelId", d.aiSummaryModelId),
                aiTitleTagProviderId = obj.optString("aiTitleTagProviderId", d.aiTitleTagProviderId),
                aiTitleTagModelId = obj.optString("aiTitleTagModelId", d.aiTitleTagModelId),
                aiSummaryText = obj.optString("aiSummaryText", d.aiSummaryText),
                aiSummaryUpdatedAt = obj.optLong("aiSummaryUpdatedAt", d.aiSummaryUpdatedAt),
                aiSummaryScope = obj.optString("aiSummaryScope", d.aiSummaryScope),
                dinoxLastSyncAt = obj.optLong("dinoxLastSyncAt", d.dinoxLastSyncAt),
                dinoxSyncBox = obj.optString("dinoxSyncBox", d.dinoxSyncBox),
                dinoxAutoSyncMinutes = obj.optInt("dinoxAutoSyncMinutes", d.dinoxAutoSyncMinutes),
                dinoxBoxesFetchedAt = obj.optLong("dinoxBoxesFetchedAt", d.dinoxBoxesFetchedAt),
                aiEnableTitle = obj.optBoolean("aiEnableTitle", d.aiEnableTitle),
                aiEnableTag = obj.optBoolean("aiEnableTag", d.aiEnableTag),
                aiEnableBox = obj.optBoolean("aiEnableBox", d.aiEnableBox),
                aiEnableSummary = obj.optBoolean("aiEnableSummary", d.aiEnableSummary),
                aiEnableInsight = obj.optBoolean("aiEnableInsight", d.aiEnableInsight),
                aiEnableSpeechToText = obj.optBoolean("aiEnableSpeechToText", d.aiEnableSpeechToText),
                aiEnableOcr = obj.optBoolean("aiEnableOcr", d.aiEnableOcr),
                aiEnableImageGen = obj.optBoolean("aiEnableImageGen", d.aiEnableImageGen),
                autoCheckUpdate = obj.optBoolean("autoCheckUpdate", d.autoCheckUpdate),
                profileNickname = obj.optString("profileNickname", d.profileNickname),
                profileAvatarPath = obj.optString("profileAvatarPath", d.profileAvatarPath),
                heatmapColorHex = obj.optString("heatmapColorHex", d.heatmapColorHex),
                uiStyle = obj.optString("uiStyle", d.uiStyle),
                mapProvider = obj.optString("mapProvider", d.mapProvider),
                mapApiKey = obj.optString("mapApiKey", d.mapApiKey),
                flomoMcpUrl = obj.optString("flomoMcpUrl", d.flomoMcpUrl),
                flomoMcpToken = obj.optString("flomoMcpToken", d.flomoMcpToken),
                flomoWebhookUrl = obj.optString("flomoWebhookUrl", d.flomoWebhookUrl),
                flomoLastSyncAt = obj.optLong("flomoLastSyncAt", d.flomoLastSyncAt),
                dedaoMcpUrl = obj.optString("dedaoMcpUrl", d.dedaoMcpUrl),
                dedaoMcpToken = obj.optString("dedaoMcpToken", d.dedaoMcpToken),
                dedaoLastSyncAt = obj.optLong("dedaoLastSyncAt", d.dedaoLastSyncAt),
                readwiseToken = obj.optString("readwiseToken", d.readwiseToken),
                readwiseCategoryBoxesJson = obj.optString("readwiseCategoryBoxesJson", d.readwiseCategoryBoxesJson),
                readwiseAutoSyncMinutes = obj.optInt("readwiseAutoSyncMinutes", d.readwiseAutoSyncMinutes),
                readwiseLastSyncAt = obj.optLong("readwiseLastSyncAt", d.readwiseLastSyncAt),
                wereadApiKey = obj.optString("wereadApiKey", d.wereadApiKey),
                wereadBoxId = obj.optString("wereadBoxId", d.wereadBoxId),
                wereadAutoSyncMinutes = obj.optInt("wereadAutoSyncMinutes", d.wereadAutoSyncMinutes),
                wereadLastSyncAt = obj.optLong("wereadLastSyncAt", d.wereadLastSyncAt),
            )
        }
    }
}

internal data class SyncSnapshot(
    val exportedAt: Long,
    val notes: List<Note>,
    val blocks: List<NoteBlock>,
    val tags: List<Tag>,
    val noteTags: List<NoteTagCrossRef>,
    val attachments: List<SyncAttachment>,
    val noteLinks: List<NoteLink> = emptyList(),
    val fonts: List<SyncAttachment> = emptyList(),
    /** 0.14.0：随 WebDAV / S3 同步的卡片盒清单与笔记盒名兜底映射。 */
    val boxes: List<NoteBox> = emptyList(),
    val noteBoxNames: Map<String, String> = emptyMap(),
    /** 0.14.0：AI 提供商配置、生态互联卡片盒同步规则、Dinox 卡片盒缓存与全部用户设置。 */
    val aiProviders: List<AiProvider> = emptyList(),
    val dinoxSyncRules: List<DinoxSyncRule> = emptyList(),
    val ruleTargetBoxNames: Map<String, String> = emptyMap(),
    val dinoxCachedBoxes: List<DinoxCachedBox> = emptyList(),
    val userSettings: SyncUserSettings? = null,
    /** 0.9.0：Dinox Token 的可同步密文（凭据派生密钥加密；明文绝不入快照）。 */
    val dinoxTokenSealed: String = "",
    val dinoxSealMethod: String = "",
    val deletedNotes: List<DeletedNote> = emptyList(),
) {
    fun toJson(): String {
        val sw = StringWriter()
        writeJsonTo(sw)
        return sw.toString()
    }

    /** 0.21.2：流式写入 manifest.json 到临时文件，避免大库下 JSONObject.toString() 触发 150MB+ OOM。 */
    fun writeJsonToFile(file: File) {
        BufferedWriter(OutputStreamWriter(FileOutputStream(file), StandardCharsets.UTF_8), 32 * 1024).use { w ->
            writeJsonTo(w)
            w.flush()
        }
    }

    fun writeJsonTo(w: Writer) {
        val boxNameById = boxes.associate { it.id to it.name }
        fun q(v: String): String = JSONObject.quote(v)
        fun kv(k: String, v: String, comma: Boolean = true) {
            w.write(q(k)); w.write(":"); w.write(q(v)); if (comma) w.write(",")
        }
        fun kvNum(k: String, v: Number, comma: Boolean = true) {
            w.write(q(k)); w.write(":"); w.write(v.toString()); if (comma) w.write(",")
        }
        fun kvBool(k: String, v: Boolean, comma: Boolean = true) {
            w.write(q(k)); w.write(":"); w.write(if (v) "true" else "false"); if (comma) w.write(",")
        }

        w.write("{")
        kv("format", FORMAT)
        kvNum("exportedAt", exportedAt)
        kv("dinoxTokenSealed", dinoxTokenSealed)
        kv("dinoxSealMethod", dinoxSealMethod)
        if (userSettings != null) {
            w.write("\"userSettings\":")
            w.write(userSettings.toJsonObject().toString())
            w.write(",")
        }

        w.write("\"notes\":[")
        notes.forEachIndexed { i, note ->
            if (i > 0) w.write(",")
            val boxName = noteBoxNames[note.id].orEmpty().ifBlank { boxNameById[note.boxId].orEmpty() }
            w.write("{")
            kv("id", note.id); kv("title", note.title); kv("body", note.body); kv("mdPath", note.mdPath)
            kv("boxId", note.boxId); kv("locationName", note.locationName); kv("locationAddress", note.locationAddress)
            kvNum("locationLat", note.locationLat); kvNum("locationLng", note.locationLng)
            kvBool("pinned", note.pinned); kvBool("starred", note.starred); kvBool("reviewed", note.reviewed)
            kv("backgroundPattern", note.backgroundPattern)
            kv("boxName", boxName); kvNum("createdAt", note.createdAt); kvNum("updatedAt", note.updatedAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"blocks\":[")
        blocks.forEachIndexed { i, block ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("id", block.id); kv("noteId", block.noteId); kv("type", block.type); kv("text", block.text)
            kvNum("indent", block.indent); kvBool("checked", block.checked); kv("fontSize", block.fontSize)
            kv("mediaPath", block.mediaPath); kvNum("sortOrder", block.sortOrder); kvNum("headingLevel", block.headingLevel, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"tags\":[")
        tags.forEachIndexed { i, tag ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("id", tag.id); kv("path", tag.path); kvNum("color", tag.color); kvNum("createdAt", tag.createdAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"noteTags\":[")
        noteTags.forEachIndexed { i, ref ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("noteId", ref.noteId); kv("tagId", ref.tagId, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"noteLinks\":[")
        noteLinks.forEachIndexed { i, link ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("sourceNoteId", link.sourceNoteId); kv("targetNoteId", link.targetNoteId); kvNum("createdAt", link.createdAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"boxes\":[")
        boxes.forEachIndexed { i, box ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("id", box.id); kv("name", box.name); kv("backgroundPattern", box.backgroundPattern); kvNum("createdAt", box.createdAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"aiProviders\":[")
        aiProviders.forEachIndexed { i, p ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("id", p.id); kv("presetId", p.presetId); kv("name", p.name); kv("baseUrl", p.baseUrl)
            kv("apiKey", p.apiKey); kv("availableModelsJson", p.availableModelsJson)
            kv("enabledModelsJson", p.enabledModelsJson); kvNum("updatedAt", p.updatedAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"dinoxSyncRules\":[")
        dinoxSyncRules.forEachIndexed { i, rule ->
            if (i > 0) w.write(",")
            val targetName = ruleTargetBoxNames[rule.id].orEmpty().ifBlank { boxNameById[rule.targetBoxId].orEmpty() }
            w.write("{")
            kv("id", rule.id); kv("ruleType", rule.ruleType); kv("sourceBoxesJson", rule.sourceBoxesJson)
            kv("targetBoxId", rule.targetBoxId); kv("targetBoxName", targetName); kvBool("followDinoxName", rule.followDinoxName)
            kv("syncMode", rule.syncMode); kvNum("autoIntervalMinutes", rule.autoIntervalMinutes)
            kvNum("lastSyncAt", rule.lastSyncAt); kvNum("lastRunAt", rule.lastRunAt); kv("lastStatus", rule.lastStatus)
            kvNum("createdAt", rule.createdAt); kvNum("updatedAt", rule.updatedAt, comma = false)
            w.write("}")
        }
        w.write("],")

        w.write("\"dinoxCachedBoxes\":[")
        dinoxCachedBoxes.forEachIndexed { i, box ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("name", box.name); kvNum("fetchedAt", box.fetchedAt); kv("remoteId", box.remoteId, comma = false)
            w.write("}")
        }
        w.write("],")

        fun writeAttachments(key: String, list: List<SyncAttachment>, comma: Boolean) {
            w.write(q(key)); w.write(":[")
            list.forEachIndexed { i, item ->
                if (i > 0) w.write(",")
                w.write("{")
                kv("relativePath", item.relativePath); kvNum("size", item.size); kv("sha256", item.sha256, comma = false)
                w.write("}")
            }
            w.write("]"); if (comma) w.write(",")
        }
        writeAttachments("attachments", attachments, comma = true)
        writeAttachments("fonts", fonts, comma = true)
        w.write("\"deletedNotes\":[")
        deletedNotes.forEachIndexed { i, d ->
            if (i > 0) w.write(",")
            w.write("{")
            kv("noteId", d.noteId); kvNum("deletedAt", d.deletedAt, comma = false)
            w.write("}")
        }
        w.write("]")
        w.write("}")
    }

    private fun attachmentsToJson(items: List<SyncAttachment>): JSONArray = JSONArray().also { arr ->
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("relativePath", item.relativePath)
                    .put("size", item.size)
                    .put("sha256", item.sha256),
            )
        }
    }

    companion object {
        const val FORMAT = "wantnote-sync-v1"

        /**
         * 0.30.4：从磁盘文件流式解析 SyncSnapshot，不将大 manifest.json 整包读入 String 或 JSONObject DOM，
         * 彻底消除大库（数千篇笔记）在 S3/WebDAV 同步时的 150MB+ OOM。
         * 当 [skipBlocks] 为 true 时（如增量上传比对），直接跳过 blocks 数组以再省一半内存。
         */
        fun fromJsonFile(file: File, skipBlocks: Boolean = false): SyncSnapshot {
            return file.bufferedReader(Charsets.UTF_8).use { reader ->
                fromJsonReader(reader, skipBlocks = skipBlocks)
            }
        }

        fun fromJsonReader(reader: java.io.Reader, skipBlocks: Boolean = false): SyncSnapshot {
            var exportedAt = 0L
            var dinoxTokenSealed = ""
            var dinoxSealMethod = ""
            var userSettings: SyncUserSettings? = null
            val notes = ArrayList<Note>()
            val noteBoxNames = LinkedHashMap<String, String>()
            val blocks = ArrayList<NoteBlock>()
            val tags = ArrayList<Tag>()
            val refs = ArrayList<NoteTagCrossRef>()
            val noteLinks = ArrayList<NoteLink>()
            val boxes = ArrayList<NoteBox>()
            val aiProviders = ArrayList<AiProvider>()
            val dinoxSyncRules = ArrayList<DinoxSyncRule>()
            val ruleTargetBoxNames = LinkedHashMap<String, String>()
            val dinoxCachedBoxes = ArrayList<DinoxCachedBox>()
            val attachments = ArrayList<SyncAttachment>()
            val fonts = ArrayList<SyncAttachment>()
            val deletedNotes = ArrayList<DeletedNote>()

            fun readAttachmentList(r: StreamingJsonReader, out: MutableList<SyncAttachment>) {
                r.readArrayOrNull {
                    var rel = ""
                    var size = 0L
                    var sha = ""
                    r.readObject { k ->
                        when (k) {
                            "relativePath" -> rel = r.nextString()
                            "size" -> size = r.nextLong()
                            "sha256" -> sha = r.nextString()
                            else -> r.skipValue()
                        }
                    }
                    if (rel.isNotEmpty()) out += SyncAttachment(relativePath = rel, size = size, sha256 = sha)
                }
            }

            StreamingJsonReader(reader).use { r ->
                r.readObject { field ->
                    when (field) {
                        "exportedAt" -> exportedAt = r.nextLong()
                        "dinoxTokenSealed" -> dinoxTokenSealed = r.nextString()
                        "dinoxSealMethod" -> dinoxSealMethod = r.nextString()
                        "userSettings" -> {
                            userSettings = r.readJsonObjectOrNull()?.let { SyncUserSettings.fromJsonObject(it) }
                        }
                        "notes" -> r.readArrayOrNull {
                            var id = ""
                            var title = ""
                            var body = ""
                            var createdAt = 0L
                            var updatedAt = 0L
                            var mdPath = ""
                            var boxId = ""
                            var boxName = ""
                            var locationName = ""
                            var locationAddress = ""
                            var locationLat = 0.0
                            var locationLng = 0.0
                            var pinned = false
                            var starred = false
                            var reviewed = false
                            var backgroundPattern = ""
                            r.readObject { k ->
                                when (k) {
                                    "id" -> id = r.nextString()
                                    "title" -> title = r.nextString()
                                    "body" -> body = r.nextString()
                                    "createdAt" -> createdAt = r.nextLong()
                                    "updatedAt" -> updatedAt = r.nextLong()
                                    "mdPath" -> mdPath = r.nextString()
                                    "boxId" -> boxId = r.nextString()
                                    "boxName" -> boxName = r.nextString()
                                    "locationName" -> locationName = r.nextString()
                                    "locationAddress" -> locationAddress = r.nextString()
                                    "locationLat" -> locationLat = r.nextDouble()
                                    "locationLng" -> locationLng = r.nextDouble()
                                    "pinned" -> pinned = r.nextBoolean()
                                    "starred" -> starred = r.nextBoolean()
                                    "reviewed" -> reviewed = r.nextBoolean()
                                    "backgroundPattern" -> backgroundPattern = r.nextString()
                                    else -> r.skipValue()
                                }
                            }
                            if (id.isNotEmpty()) {
                                if (boxName.isNotBlank()) noteBoxNames[id] = boxName
                                notes += Note(
                                    id = id,
                                    title = title,
                                    body = body,
                                    createdAt = createdAt,
                                    updatedAt = updatedAt,
                                    mdPath = mdPath,
                                    boxId = boxId,
                                    locationName = locationName,
                                    locationAddress = locationAddress,
                                    locationLat = locationLat,
                                    locationLng = locationLng,
                                    pinned = pinned,
                                    starred = starred,
                                    reviewed = reviewed,
                                    backgroundPattern = backgroundPattern,
                                )
                            }
                        }
                        "blocks" -> {
                            if (skipBlocks) {
                                r.skipValue()
                            } else {
                                r.readArrayOrNull {
                                    var id = ""
                                    var noteId = ""
                                    var type = ""
                                    var text = ""
                                    var indent = 0
                                    var checked = false
                                    var fontSize = "NORMAL"
                                    var mediaPath = ""
                                    var sortOrder = 0
                                    var headingLevel = 0
                                    r.readObject { k ->
                                        when (k) {
                                            "id" -> id = r.nextString()
                                            "noteId" -> noteId = r.nextString()
                                            "type" -> type = r.nextString()
                                            "text" -> text = r.nextString()
                                            "indent" -> indent = r.nextInt()
                                            "checked" -> checked = r.nextBoolean()
                                            "fontSize" -> fontSize = r.nextString()
                                            "mediaPath" -> mediaPath = r.nextString()
                                            "sortOrder" -> sortOrder = r.nextInt()
                                            "headingLevel" -> headingLevel = r.nextInt()
                                            else -> r.skipValue()
                                        }
                                    }
                                    if (id.isNotEmpty()) {
                                        blocks += NoteBlock(
                                            id = id,
                                            noteId = noteId,
                                            type = type,
                                            text = text,
                                            indent = indent,
                                            checked = checked,
                                            fontSize = fontSize,
                                            mediaPath = mediaPath,
                                            sortOrder = sortOrder,
                                            headingLevel = headingLevel,
                                        )
                                    }
                                }
                            }
                        }
                        "tags" -> r.readArrayOrNull {
                            var id = ""
                            var path = ""
                            var color = Tag.defaultColor()
                            var createdAt = 0L
                            r.readObject { k ->
                                when (k) {
                                    "id" -> id = r.nextString()
                                    "path" -> path = r.nextString()
                                    "color" -> color = r.nextLong(Tag.defaultColor())
                                    "createdAt" -> createdAt = r.nextLong()
                                    else -> r.skipValue()
                                }
                            }
                            if (id.isNotEmpty()) tags += Tag(id = id, path = path, color = color, createdAt = createdAt)
                        }
                        "noteTags" -> r.readArrayOrNull {
                            var noteId = ""
                            var tagId = ""
                            r.readObject { k ->
                                when (k) {
                                    "noteId" -> noteId = r.nextString()
                                    "tagId" -> tagId = r.nextString()
                                    else -> r.skipValue()
                                }
                            }
                            if (noteId.isNotEmpty() && tagId.isNotEmpty()) refs += NoteTagCrossRef(noteId = noteId, tagId = tagId)
                        }
                        "noteLinks" -> r.readArrayOrNull {
                            var sourceNoteId = ""
                            var targetNoteId = ""
                            var createdAt = 0L
                            r.readObject { k ->
                                when (k) {
                                    "sourceNoteId" -> sourceNoteId = r.nextString()
                                    "targetNoteId" -> targetNoteId = r.nextString()
                                    "createdAt" -> createdAt = r.nextLong()
                                    else -> r.skipValue()
                                }
                            }
                            if (sourceNoteId.isNotEmpty() && targetNoteId.isNotEmpty()) {
                                noteLinks += NoteLink(sourceNoteId = sourceNoteId, targetNoteId = targetNoteId, createdAt = createdAt)
                            }
                        }
                        "boxes" -> r.readArrayOrNull {
                            var id = ""
                            var name = ""
                            var createdAt = 0L
                            var backgroundPattern = ""
                            r.readObject { k ->
                                when (k) {
                                    "id" -> id = r.nextString()
                                    "name" -> name = r.nextString()
                                    "createdAt" -> createdAt = r.nextLong()
                                    "backgroundPattern" -> backgroundPattern = r.nextString()
                                    else -> r.skipValue()
                                }
                            }
                            if (id.isNotEmpty()) {
                                boxes += NoteBox(id = id, name = name, createdAt = createdAt, backgroundPattern = backgroundPattern)
                            }
                        }
                        "aiProviders" -> r.readArrayOrNull {
                            var id = ""
                            var presetId = ""
                            var name = ""
                            var baseUrl = ""
                            var apiKey = ""
                            var availableModelsJson = "[]"
                            var enabledModelsJson = "[]"
                            var updatedAt = 0L
                            r.readObject { k ->
                                when (k) {
                                    "id" -> id = r.nextString()
                                    "presetId" -> presetId = r.nextString()
                                    "name" -> name = r.nextString()
                                    "baseUrl" -> baseUrl = r.nextString()
                                    "apiKey" -> apiKey = r.nextString()
                                    "availableModelsJson" -> availableModelsJson = r.nextString()
                                    "enabledModelsJson" -> enabledModelsJson = r.nextString()
                                    "updatedAt" -> updatedAt = r.nextLong()
                                    else -> r.skipValue()
                                }
                            }
                            if (id.isNotEmpty()) {
                                aiProviders += AiProvider(
                                    id = id,
                                    presetId = presetId,
                                    name = name,
                                    baseUrl = baseUrl,
                                    apiKey = apiKey,
                                    availableModelsJson = availableModelsJson,
                                    enabledModelsJson = enabledModelsJson,
                                    updatedAt = updatedAt,
                                )
                            }
                        }
                        "dinoxSyncRules" -> r.readArrayOrNull {
                            var id = ""
                            var ruleType = ""
                            var sourceBoxesJson = "[]"
                            var targetBoxId = ""
                            var targetBoxName = ""
                            var followDinoxName = false
                            var syncMode = ""
                            var autoIntervalMinutes = 0
                            var lastSyncAt = 0L
                            var lastRunAt = 0L
                            var lastStatus = ""
                            var createdAt = 0L
                            var updatedAt = 0L
                            r.readObject { k ->
                                when (k) {
                                    "id" -> id = r.nextString()
                                    "ruleType" -> ruleType = r.nextString()
                                    "sourceBoxesJson" -> sourceBoxesJson = r.nextString()
                                    "targetBoxId" -> targetBoxId = r.nextString()
                                    "targetBoxName" -> targetBoxName = r.nextString()
                                    "followDinoxName" -> followDinoxName = r.nextBoolean()
                                    "syncMode" -> syncMode = r.nextString()
                                    "autoIntervalMinutes" -> autoIntervalMinutes = r.nextInt()
                                    "lastSyncAt" -> lastSyncAt = r.nextLong()
                                    "lastRunAt" -> lastRunAt = r.nextLong()
                                    "lastStatus" -> lastStatus = r.nextString()
                                    "createdAt" -> createdAt = r.nextLong()
                                    "updatedAt" -> updatedAt = r.nextLong()
                                    else -> r.skipValue()
                                }
                            }
                            if (id.isNotEmpty()) {
                                if (targetBoxName.isNotBlank()) ruleTargetBoxNames[id] = targetBoxName
                                dinoxSyncRules += DinoxSyncRule(
                                    id = id,
                                    ruleType = ruleType,
                                    sourceBoxesJson = sourceBoxesJson,
                                    targetBoxId = targetBoxId,
                                    followDinoxName = followDinoxName,
                                    syncMode = syncMode,
                                    autoIntervalMinutes = autoIntervalMinutes,
                                    lastSyncAt = lastSyncAt,
                                    lastRunAt = lastRunAt,
                                    lastStatus = lastStatus,
                                    createdAt = createdAt,
                                    updatedAt = updatedAt,
                                )
                            }
                        }
                        "dinoxCachedBoxes" -> r.readArrayOrNull {
                            var name = ""
                            var fetchedAt = 0L
                            var remoteId = ""
                            r.readObject { k ->
                                when (k) {
                                    "name" -> name = r.nextString()
                                    "fetchedAt" -> fetchedAt = r.nextLong()
                                    "remoteId" -> remoteId = r.nextString()
                                    else -> r.skipValue()
                                }
                            }
                            if (name.isNotEmpty()) {
                                dinoxCachedBoxes += DinoxCachedBox(name = name, fetchedAt = fetchedAt, remoteId = remoteId)
                            }
                        }
                        "attachments" -> readAttachmentList(r, attachments)
                        "fonts" -> readAttachmentList(r, fonts)
                        "deletedNotes" -> r.readArrayOrNull {
                            var noteId = ""
                            var deletedAt = 0L
                            r.readObject { k ->
                                when (k) {
                                    "noteId" -> noteId = r.nextString()
                                    "deletedAt" -> deletedAt = r.nextLong()
                                    else -> r.skipValue()
                                }
                            }
                            if (noteId.isNotBlank() && deletedAt > 0L) {
                                deletedNotes += DeletedNote(noteId = noteId, deletedAt = deletedAt)
                            }
                        }
                        else -> r.skipValue()
                    }
                }
            }
            return SyncSnapshot(
                exportedAt = exportedAt,
                notes = notes,
                blocks = blocks,
                tags = tags,
                noteTags = refs,
                noteLinks = noteLinks,
                attachments = attachments,
                fonts = fonts,
                boxes = boxes,
                noteBoxNames = noteBoxNames,
                aiProviders = aiProviders,
                dinoxSyncRules = dinoxSyncRules,
                ruleTargetBoxNames = ruleTargetBoxNames,
                dinoxCachedBoxes = dinoxCachedBoxes,
                userSettings = userSettings,
                dinoxTokenSealed = dinoxTokenSealed,
                dinoxSealMethod = dinoxSealMethod,
                deletedNotes = deletedNotes,
            )
        }

        fun fromJson(text: String): SyncSnapshot {
            val root = JSONObject(text)
            val noteBoxNames = LinkedHashMap<String, String>()
            val notes = root.optJSONArray("notes").orEmpty().mapObjects { obj ->
                val id = obj.getString("id")
                val boxName = obj.optString("boxName")
                if (boxName.isNotBlank()) noteBoxNames[id] = boxName
                Note(
                    id = id,
                    title = obj.optString("title"),
                    body = obj.optString("body"),
                    createdAt = obj.optLong("createdAt"),
                    updatedAt = obj.optLong("updatedAt"),
                    mdPath = obj.optString("mdPath"),
                    boxId = obj.optString("boxId"),
                    locationName = obj.optString("locationName"),
                    locationAddress = obj.optString("locationAddress"),
                    locationLat = obj.optDouble("locationLat", 0.0),
                    locationLng = obj.optDouble("locationLng", 0.0),
                    pinned = obj.optBoolean("pinned", false),
                    starred = obj.optBoolean("starred", false),
                    reviewed = obj.optBoolean("reviewed", false),
                    backgroundPattern = obj.optString("backgroundPattern"),
                )
            }
            val blocks = root.optJSONArray("blocks").orEmpty().mapObjects { obj ->
                NoteBlock(
                    id = obj.getString("id"),
                    noteId = obj.getString("noteId"),
                    type = obj.optString("type"),
                    text = obj.optString("text"),
                    indent = obj.optInt("indent"),
                    checked = obj.optBoolean("checked"),
                    fontSize = obj.optString("fontSize", "NORMAL"),
                    mediaPath = obj.optString("mediaPath"),
                    sortOrder = obj.optInt("sortOrder"),
                    headingLevel = obj.optInt("headingLevel"),
                )
            }
            val tags = root.optJSONArray("tags").orEmpty().mapObjects { obj ->
                Tag(
                    id = obj.getString("id"),
                    path = obj.optString("path"),
                    color = obj.optLong("color", Tag.defaultColor()),
                    createdAt = obj.optLong("createdAt"),
                )
            }
            val refs = root.optJSONArray("noteTags").orEmpty().mapObjects { obj ->
                NoteTagCrossRef(noteId = obj.getString("noteId"), tagId = obj.getString("tagId"))
            }
            val noteLinks = root.optJSONArray("noteLinks").orEmpty().mapObjects { obj ->
                NoteLink(
                    sourceNoteId = obj.getString("sourceNoteId"),
                    targetNoteId = obj.getString("targetNoteId"),
                    createdAt = obj.optLong("createdAt"),
                )
            }
            val boxes = root.optJSONArray("boxes").orEmpty().mapObjects { obj ->
                NoteBox(
                    id = obj.getString("id"),
                    name = obj.optString("name"),
                    createdAt = obj.optLong("createdAt"),
                    backgroundPattern = obj.optString("backgroundPattern"),
                )
            }
            val aiProviders = root.optJSONArray("aiProviders").orEmpty().mapObjects { obj ->
                AiProvider(
                    id = obj.getString("id"),
                    presetId = obj.optString("presetId"),
                    name = obj.optString("name"),
                    baseUrl = obj.optString("baseUrl"),
                    apiKey = obj.optString("apiKey"),
                    availableModelsJson = obj.optString("availableModelsJson", "[]"),
                    enabledModelsJson = obj.optString("enabledModelsJson", "[]"),
                    updatedAt = obj.optLong("updatedAt"),
                )
            }
            val ruleTargetBoxNames = LinkedHashMap<String, String>()
            val dinoxSyncRules = root.optJSONArray("dinoxSyncRules").orEmpty().mapObjects { obj ->
                val id = obj.getString("id")
                val targetName = obj.optString("targetBoxName")
                if (targetName.isNotBlank()) ruleTargetBoxNames[id] = targetName
                DinoxSyncRule(
                    id = id,
                    ruleType = obj.optString("ruleType"),
                    sourceBoxesJson = obj.optString("sourceBoxesJson", "[]"),
                    targetBoxId = obj.optString("targetBoxId"),
                    followDinoxName = obj.optBoolean("followDinoxName", false),
                    syncMode = obj.optString("syncMode"),
                    autoIntervalMinutes = obj.optInt("autoIntervalMinutes", 0),
                    lastSyncAt = obj.optLong("lastSyncAt", 0L),
                    lastRunAt = obj.optLong("lastRunAt", 0L),
                    lastStatus = obj.optString("lastStatus"),
                    createdAt = obj.optLong("createdAt", 0L),
                    updatedAt = obj.optLong("updatedAt", 0L),
                )
            }
            val dinoxCachedBoxes = root.optJSONArray("dinoxCachedBoxes").orEmpty().mapObjects { obj ->
                DinoxCachedBox(
                    name = obj.getString("name"),
                    fetchedAt = obj.optLong("fetchedAt", 0L),
                    remoteId = obj.optString("remoteId"),
                )
            }
            val attachments = parseAttachments(root.optJSONArray("attachments"))
            val fonts = parseAttachments(root.optJSONArray("fonts"))
            val deletedNotes = root.optJSONArray("deletedNotes").orEmpty().mapObjects { obj ->
                DeletedNote(
                    noteId = obj.optString("noteId"),
                    deletedAt = obj.optLong("deletedAt", 0L),
                )
            }.filter { it.noteId.isNotBlank() && it.deletedAt > 0L }
            val userSettings = root.optJSONObject("userSettings")?.let {
                SyncUserSettings.fromJsonObject(it)
            }
            return SyncSnapshot(
                exportedAt = root.optLong("exportedAt"),
                notes = notes,
                blocks = blocks,
                tags = tags,
                noteTags = refs,
                noteLinks = noteLinks,
                attachments = attachments,
                fonts = fonts,
                boxes = boxes,
                noteBoxNames = noteBoxNames,
                aiProviders = aiProviders,
                dinoxSyncRules = dinoxSyncRules,
                ruleTargetBoxNames = ruleTargetBoxNames,
                dinoxCachedBoxes = dinoxCachedBoxes,
                userSettings = userSettings,
                dinoxTokenSealed = root.optString("dinoxTokenSealed"),
                dinoxSealMethod = root.optString("dinoxSealMethod"),
                deletedNotes = deletedNotes,
            )
        }

        private fun parseAttachments(arr: JSONArray?): List<SyncAttachment> =
            arr.orEmpty().mapObjects { obj ->
                SyncAttachment(
                    relativePath = obj.getString("relativePath"),
                    size = obj.optLong("size"),
                    sha256 = obj.optString("sha256"),
                )
            }

        private fun JSONArray?.orEmpty(): JSONArray = this ?: JSONArray()

        private fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> {
            val out = ArrayList<T>(length())
            for (i in 0 until length()) {
                val obj = optJSONObject(i) ?: continue
                out += transform(obj)
            }
            return out
        }
    }
}


/**
 * 0.29.2：云同步增量上传比对器（同时适用于 WebDAV 与 S3，纯函数便于 JVM 单测）。
 *
 * - 当云端为空（manifest 不存在或无任何笔记/卡片盒/附件）时，自动执行全量上传；
 * - 当云端已有快照时，仅上传新增/更新的附件与字体，若笔记/配置/附件均无变化则跳过上传。
 */
internal object SyncIncrementalPlanner {
    data class UploadDiffPlan(
        val isFullUpload: Boolean,
        val hasChanges: Boolean,
        val changedNoteCount: Int,
        val deletedNoteCount: Int = 0,
        val attachmentsToUpload: List<SyncAttachment>,
        val fontsToUpload: List<SyncAttachment>,
        val attachmentsToDelete: List<String> = emptyList(),
        val fontsToDelete: List<String> = emptyList(),
    )

    fun planUpload(local: SyncSnapshot, remote: SyncSnapshot?): UploadDiffPlan {
        if (remote == null || (remote.notes.isEmpty() && remote.boxes.isEmpty() && remote.attachments.isEmpty())) {
            return UploadDiffPlan(
                isFullUpload = true,
                hasChanges = true,
                changedNoteCount = local.notes.size,
                deletedNoteCount = 0,
                attachmentsToUpload = local.attachments,
                fontsToUpload = local.fonts,
            )
        }

        val remoteNotesById = remote.notes.associateBy { it.id }
        var changedNotes = 0
        local.notes.forEach { n ->
            val r = remoteNotesById[n.id]
            if (r == null ||
                r.updatedAt != n.updatedAt ||
                r.title != n.title ||
                r.body != n.body ||
                r.boxId != n.boxId ||
                r.pinned != n.pinned ||
                r.starred != n.starred ||
                r.reviewed != n.reviewed ||
                r.backgroundPattern != n.backgroundPattern
            ) {
                changedNotes += 1
            }
        }
        val localIdSet = local.notes.mapTo(HashSet(local.notes.size)) { it.id }
        val deletedNoteCount = remote.notes.count { it.id !in localIdSet }

        val remoteAttMap = remote.attachments.associateBy { it.relativePath }
        val attachmentsToUpload = local.attachments.filter { att ->
            val r = remoteAttMap[att.relativePath]
            r == null || r.size != att.size || (att.sha256.isNotEmpty() && r.sha256 != att.sha256)
        }
        val localAttPaths = local.attachments.mapTo(HashSet(local.attachments.size)) { it.relativePath }
        val attachmentsToDelete = remote.attachments
            .map { it.relativePath }
            .filter { it !in localAttPaths }

        val remoteFontMap = remote.fonts.associateBy { it.relativePath }
        val fontsToUpload = local.fonts.filter { f ->
            val r = remoteFontMap[f.relativePath]
            r == null || r.size != f.size || (f.sha256.isNotEmpty() && r.sha256 != f.sha256)
        }
        val localFontPaths = local.fonts.mapTo(HashSet(local.fonts.size)) { it.relativePath }
        val fontsToDelete = remote.fonts
            .map { it.relativePath }
            .filter { it !in localFontPaths }

        val metaChanged = local.boxes != remote.boxes ||
            local.tags != remote.tags ||
            local.noteTags != remote.noteTags ||
            local.noteLinks != remote.noteLinks ||
            local.deletedNotes != remote.deletedNotes ||
            local.userSettings != remote.userSettings ||
            local.aiProviders != remote.aiProviders ||
            local.dinoxSyncRules != remote.dinoxSyncRules

        val hasChanges = changedNotes > 0 ||
            deletedNoteCount > 0 ||
            metaChanged ||
            attachmentsToUpload.isNotEmpty() ||
            fontsToUpload.isNotEmpty() ||
            attachmentsToDelete.isNotEmpty() ||
            fontsToDelete.isNotEmpty()

        return UploadDiffPlan(
            isFullUpload = false,
            hasChanges = hasChanges,
            changedNoteCount = changedNotes,
            deletedNoteCount = deletedNoteCount,
            attachmentsToUpload = attachmentsToUpload,
            fontsToUpload = fontsToUpload,
            attachmentsToDelete = attachmentsToDelete,
            fontsToDelete = fontsToDelete,
        )
    }
}
