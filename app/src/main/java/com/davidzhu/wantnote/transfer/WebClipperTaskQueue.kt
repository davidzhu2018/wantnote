package com.davidzhu.wantnote.transfer

import android.content.Context
import android.media.MediaMetadataRetriever
import com.davidzhu.wantnote.audio.SpeechToTextConfigVault
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.audio.TranscriptionResult
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.data.NoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * 0.29.0：剪藏后台任务队列状态，供前台全局进度条实时观察。
 */
data class ClipperQueueState(
    val isRunning: Boolean = false,
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val failedCount: Int = 0,
    val currentTitle: String = "",
    val stageLabel: String = "",
    val lastResultMessage: String? = null,
    val lastResultId: Long = 0L,
)

sealed interface ClipperEnqueueResult {
    data class Accepted(
        val initialCount: Int,
        val hasCollectionUrl: Boolean,
    ) : ClipperEnqueueResult

    data object Disabled : ClipperEnqueueResult
    data object InvalidUrl : ClipperEnqueueResult
}

/**
 * 0.29.0：后台异步剪藏任务队列调度器。
 *
 * - 用户提交链接后立即返回，任务在应用级 IO 协程队列中顺序执行，无需停留在弹窗等待；
 * - 支持小宇宙合集/播客列表链接自动拆解为单集任务队列，挨个剪藏；
 * - 自动遵循「剪藏管理」中的总开关、图片/视频/音频内容控制以及音视频自动转录配置。
 */
object WebClipperTaskQueue {
    private data class QueuedClipJob(
        val url: String,
        val targetBoxName: String,
        val targetBoxId: String?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val pendingJobs = ArrayDeque<QueuedClipJob>()
    private val workerMutex = Mutex()
    private val resultSeq = AtomicLong(0L)

    @Volatile
    private var workerActive = false

    @Volatile
    private var batchSuccessCount = 0

    @Volatile
    private var batchFailedCount = 0

    @Volatile
    private var batchTotalCount = 0

    private val _state = MutableStateFlow(ClipperQueueState())
    val state: StateFlow<ClipperQueueState> = _state.asStateFlow()

    fun enqueue(
        context: Context,
        rawInput: String,
        targetBoxName: String,
        targetBoxId: String?,
        notes: NoteRepository,
        media: MediaStorage,
    ): ClipperEnqueueResult {
        val appContext = context.applicationContext
        val currentSettings = ClipperSettingsStore.load(appContext)
        if (!currentSettings.enabled) {
            return ClipperEnqueueResult.Disabled
        }

        val urls = extractTargetUrls(rawInput)
        if (urls.isEmpty()) {
            return ClipperEnqueueResult.InvalidUrl
        }

        val hasCollection = urls.any { WebClipperService.isXiaoyuzhouCollectionUrl(it) }
        val safeBoxName = targetBoxName.trim().ifBlank { WebClipperService.DEFAULT_CLIP_BOX_NAME }

        synchronized(queueLock) {
            if (!workerActive && pendingJobs.isEmpty()) {
                batchSuccessCount = 0
                batchFailedCount = 0
                batchTotalCount = 0
            }
            // 先占位计数，若为小宇宙合集，拆解后会动态更新总任务数
            batchTotalCount += urls.size
            _state.value = _state.value.copy(
                isRunning = true,
                totalCount = batchTotalCount,
                completedCount = batchSuccessCount + batchFailedCount,
                failedCount = batchFailedCount,
                stageLabel = if (hasCollection) "正在解析小宇宙合集任务队列…" else "已加入后台剪藏队列…",
            )
        }

        scope.launch {
            val expanded = mutableListOf<String>()
            var deltaTotal = 0
            for (u in urls) {
                val items = WebClipperService.expandCollectionIfNeeded(u)
                expanded += items
                deltaTotal += (items.size - 1)
            }
            val deduped = expanded.distinct()
            val adjustedDelta = deduped.size - urls.size
            synchronized(queueLock) {
                batchTotalCount = (batchTotalCount + adjustedDelta).coerceAtLeast(1)
                deduped.forEach { itemUrl ->
                    pendingJobs.addLast(
                        QueuedClipJob(
                            url = itemUrl,
                            targetBoxName = safeBoxName,
                            targetBoxId = targetBoxId,
                        ),
                    )
                }
                _state.value = _state.value.copy(
                    isRunning = true,
                    totalCount = batchTotalCount,
                    completedCount = batchSuccessCount + batchFailedCount,
                    failedCount = batchFailedCount,
                    stageLabel = if (deduped.size > 1) {
                        "已创建 ${deduped.size} 条剪藏队列，开始依次剪藏…"
                    } else {
                        "正在后台抓取网页内容…"
                    },
                )
            }
            drainQueue(appContext, notes, media)
        }

        return ClipperEnqueueResult.Accepted(
            initialCount = urls.size,
            hasCollectionUrl = hasCollection,
        )
    }

    internal fun extractTargetUrls(rawInput: String): List<String> {
        val extracted = WebClipperService.extractUrls(rawInput)
        if (extracted.isNotEmpty()) return extracted
        return rawInput.lines()
            .mapNotNull { line -> WebClipperService.normalizeUrl(line) }
            .distinct()
    }

    private suspend fun drainQueue(
        appContext: Context,
        notes: NoteRepository,
        media: MediaStorage,
    ) {
        workerMutex.withLock {
            workerActive = true
            val historyStore = WebClipperHistoryStore(appContext)
            val sttVault = SpeechToTextConfigVault(appContext)
            try {
                while (true) {
                    val job = synchronized(queueLock) {
                        if (pendingJobs.isEmpty()) null else pendingJobs.removeFirst()
                    } ?: break

                    val cfg = ClipperSettingsStore.load(appContext)
                    if (!cfg.enabled) {
                        synchronized(queueLock) { pendingJobs.clear() }
                        val seq = resultSeq.incrementAndGet()
                        _state.value = ClipperQueueState(
                            isRunning = false,
                            completedCount = batchSuccessCount + batchFailedCount,
                            totalCount = batchTotalCount,
                            failedCount = batchFailedCount,
                            lastResultMessage = "剪藏总开关已关闭，剩余任务已停止",
                            lastResultId = seq,
                        )
                        return
                    }

                    val indexNow = batchSuccessCount + batchFailedCount + 1
                    val totalNow = synchronized(queueLock) { batchTotalCount }.coerceAtLeast(indexNow)
                    _state.value = _state.value.copy(
                        isRunning = true,
                        completedCount = batchSuccessCount + batchFailedCount,
                        totalCount = totalNow,
                        failedCount = batchFailedCount,
                        currentTitle = job.url,
                        stageLabel = "正在剪藏 $indexNow/$totalNow · 抓取正文与媒体…",
                    )

                    val hostCfg = com.davidzhu.wantnote.imagehost.ImageHostConfigStore.load(appContext)
                    val hostService = (appContext.applicationContext as? com.davidzhu.wantnote.WantNoteApplication)?.imageHost
                    // 0.38.4：开启图床且开启自动转录时，暂存刚上传的本地音视频副本供本次自动转录复用，转录完成后再清理
                    val deferredDeleteUploadedFiles = mutableMapOf<String, java.io.File>()
                    fun makeClipSaver(
                        target: com.davidzhu.wantnote.imagehost.AttachmentStorageTarget,
                        retainForAutoTranscribe: Boolean = false,
                    ): (java.io.InputStream, String, Long) -> String? =
                        { input, ext, maxBytes ->
                            val localRel = media.saveStream(input, ext, maxBytes)
                            if (localRel != null && target == com.davidzhu.wantnote.imagehost.AttachmentStorageTarget.IMAGE_HOST && hostService != null) {
                                val file = media.safeFileFor(localRel)
                                val uploaded = if (file != null && file.exists()) {
                                    kotlinx.coroutines.runBlocking { hostService.uploadFile(file) }.getOrNull()
                                } else {
                                    null
                                }
                                if (uploaded != null) {
                                    if (retainForAutoTranscribe && file != null && file.exists()) {
                                        deferredDeleteUploadedFiles[uploaded] = file
                                    } else {
                                        runCatching { file?.delete() }
                                    }
                                    uploaded
                                } else {
                                    localRel
                                }
                            } else {
                                localRel
                            }
                        }
                    val clipResult = WebClipperService.clipUrl(
                        rawUrl = job.url,
                        saveLocalStream = { input, ext, maxBytes -> media.saveStream(input, ext, maxBytes) },
                        saveImageStream = makeClipSaver(hostCfg.clipperImageTarget, retainForAutoTranscribe = false),
                        saveAudioStream = makeClipSaver(hostCfg.clipperAudioTarget, retainForAutoTranscribe = cfg.autoTranscribeAudio),
                        saveVideoStream = makeClipSaver(hostCfg.clipperVideoTarget, retainForAutoTranscribe = cfg.autoTranscribeVideo),
                        clipImages = cfg.clipImages,
                        clipVideos = cfg.clipVideos,
                        clipAudios = cfg.clipAudios,
                    )

                    clipResult.onSuccess { article ->
                        historyStore.markClipped(job.url)
                        historyStore.markClipped(article.url)

                        val note = notes.createBlank()
                        var finalMarkdown = article.markdown
                        notes.saveMarkdown(note.id, article.title, finalMarkdown)

                        val resolvedBoxId = resolveOrCreateBoxId(notes, job.targetBoxName, job.targetBoxId)
                        if (!resolvedBoxId.isNullOrBlank()) {
                            notes.assignNoteToBox(note.id, resolvedBoxId)
                        }

                        // 0.29.0：按设置自动转录剪藏下来的音频或视频
                        val transcribeTargets = buildList {
                            if (cfg.autoTranscribeAudio) {
                                article.localAudioPaths.forEach { add(it to "音频") }
                            }
                            if (cfg.autoTranscribeVideo) {
                                article.localVideoPaths.forEach { add(it to "视频") }
                            }
                        }
                        try {
                            if (transcribeTargets.isNotEmpty()) {
                                val sttConfig = sttVault.load()
                                for ((relPath, kindLabel) in transcribeTargets) {
                                    _state.value = _state.value.copy(
                                        currentTitle = article.title,
                                        stageLabel = "正在自动转录${kindLabel}（$indexNow/$totalNow）…",
                                    )
                                    val cachedLocal = deferredDeleteUploadedFiles[relPath]?.takeIf { it.exists() && it.length() > 0L }
                                    val resolved = if (cachedLocal != null) {
                                        cachedLocal to false
                                    } else {
                                        SpeechToTextService.resolveMediaFileForTranscribe(
                                            cacheDir = appContext.cacheDir,
                                            resolveLocal = { media.fileFor(it) },
                                            pathOrUrl = relPath,
                                        )
                                    } ?: continue
                                    val (targetFile, isTempFile) = resolved
                                    try {
                                        val durationMs = readMediaDurationMs(targetFile.absolutePath)
                                        val (allowed, _) = SpeechToTextService.checkDurationPolicy(
                                            sttConfig.provider,
                                            durationMs,
                                        )
                                        if (!allowed) continue
                                        when (val res = SpeechToTextService.transcribe(targetFile, sttConfig)) {
                                            is TranscriptionResult.Success -> {
                                                // 0.38.4：自动转录直接保存为伴生双链 MD 笔记，归入「转录&笔记」Tab
                                                val parentTitle = article.title.ifBlank { "原文" }
                                                val trNote = notes.createBlank()
                                                if (!resolvedBoxId.isNullOrBlank()) {
                                                    notes.assignNoteToBox(trNote.id, resolvedBoxId)
                                                }
                                                val trMd = com.davidzhu.wantnote.data.NoteTabCompanions.buildCompanionMarkdown(
                                                    kind = com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT,
                                                    parentNoteId = note.id,
                                                    parentTitle = parentTitle,
                                                    bodyMarkdown = "## 语音转录（${res.providerLabel}）\n\n${res.text.trim()}",
                                                )
                                                notes.saveMarkdown(trNote.id, "${parentTitle} · 语音转录", trMd)
                                            }
                                            is TranscriptionResult.Error -> Unit
                                        }
                                    } finally {
                                        if (isTempFile) runCatching { targetFile.delete() }
                                    }
                                }
                            }
                        } finally {
                            deferredDeleteUploadedFiles.values.forEach { runCatching { it.delete() } }
                            deferredDeleteUploadedFiles.clear()
                        }

                        batchSuccessCount += 1
                        _state.value = _state.value.copy(
                            completedCount = batchSuccessCount + batchFailedCount,
                            totalCount = synchronized(queueLock) { batchTotalCount }.coerceAtLeast(batchSuccessCount + batchFailedCount),
                            failedCount = batchFailedCount,
                            currentTitle = article.title,
                        )
                    }.onFailure {
                        deferredDeleteUploadedFiles.values.forEach { runCatching { it.delete() } }
                        deferredDeleteUploadedFiles.clear()
                        batchFailedCount += 1
                        _state.value = _state.value.copy(
                            completedCount = batchSuccessCount + batchFailedCount,
                            totalCount = synchronized(queueLock) { batchTotalCount }.coerceAtLeast(batchSuccessCount + batchFailedCount),
                            failedCount = batchFailedCount,
                        )
                    }
                }

                val summary = when {
                    batchSuccessCount > 0 && batchFailedCount == 0 ->
                        "后台剪藏完成：成功 $batchSuccessCount 条"
                    batchSuccessCount > 0 && batchFailedCount > 0 ->
                        "后台剪藏完成：成功 $batchSuccessCount 条，失败 $batchFailedCount 条"
                    batchFailedCount > 0 ->
                        "后台剪藏失败（共 $batchFailedCount 条），请检查网络或链接是否可访问"
                    else -> null
                }
                val seq = resultSeq.incrementAndGet()
                _state.value = ClipperQueueState(
                    isRunning = false,
                    completedCount = batchSuccessCount + batchFailedCount,
                    totalCount = batchTotalCount,
                    failedCount = batchFailedCount,
                    lastResultMessage = summary,
                    lastResultId = seq,
                )
            } finally {
                workerActive = false
            }
        }
    }

    private suspend fun resolveOrCreateBoxId(
        notes: NoteRepository,
        targetBoxName: String,
        targetBoxId: String?,
    ): String? {
        if (!targetBoxId.isNullOrBlank()) return targetBoxId
        val allBoxes = runCatching { notes.getAllBoxes() }.getOrDefault(emptyList())
        val existing = allBoxes.firstOrNull { it.name.trim() == targetBoxName }
        if (existing != null) return existing.id
        return runCatching { notes.createBox(targetBoxName)?.id }.getOrNull()
    }

    private fun readMediaDurationMs(filePath: String): Long {
        return runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(filePath)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                runCatching { r.release() }
            }
        }.getOrDefault(0L)
    }
}
