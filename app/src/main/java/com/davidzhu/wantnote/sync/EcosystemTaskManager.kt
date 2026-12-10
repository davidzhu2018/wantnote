package com.davidzhu.wantnote.sync

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * 0.41.2：生态互联后台任务完成/失败时的全局 Toast 通知载荷。
 */
data class EcosystemTaskFinishedNotice(
    val eventId: Long,
    val taskId: String,
    val platformLabel: String,
    val title: String,
    val message: String,
    val isError: Boolean,
)

/**
 * 0.41.1：生态互联后台同步任务状态。
 */
enum class EcosystemTaskStatus(val label: String) {
    RUNNING("进行中"),
    SUCCESS("成功"),
    FAILED("失败"),
    ;

    companion object {
        fun fromName(raw: String?): EcosystemTaskStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: FAILED
    }
}

/**
 * 0.41.1：生态互联单次同步/拉取/桥接任务的实时状态与持久化历史记录。
 */
data class EcosystemSyncTaskRecord(
    val id: String = UUID.randomUUID().toString(),
    val platformKey: String,
    val platformLabel: String,
    val taskType: String,
    val title: String,
    val direction: String,
    val contentSummary: String,
    val status: EcosystemTaskStatus = EcosystemTaskStatus.RUNNING,
    val progress: Float = 0.05f,
    val stageMessage: String = "任务已提交，正在后台执行…",
    val resultSummary: String = "",
    val errorMessage: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L,
    val durationMs: Long = 0L,
) {
    fun toJsonObj(): JSONObject = JSONObject().apply {
        put("id", id)
        put("platformKey", platformKey)
        put("platformLabel", platformLabel)
        put("taskType", taskType)
        put("title", title)
        put("direction", direction)
        put("contentSummary", contentSummary)
        put("status", status.name)
        put("progress", progress.toDouble())
        put("stageMessage", stageMessage)
        put("resultSummary", resultSummary)
        put("errorMessage", errorMessage)
        put("startedAt", startedAt)
        put("finishedAt", finishedAt)
        put("durationMs", durationMs)
    }

    companion object {
        fun fromJsonObj(o: JSONObject?): EcosystemSyncTaskRecord? {
            if (o == null) return null
            val id = o.optString("id").trim().ifBlank { UUID.randomUUID().toString() }
            val platformKey = o.optString("platformKey").trim()
            val platformLabel = o.optString("platformLabel").trim().ifBlank { platformKey.ifBlank { "生态互联" } }
            return EcosystemSyncTaskRecord(
                id = id,
                platformKey = platformKey,
                platformLabel = platformLabel,
                taskType = o.optString("taskType", "同步任务").ifBlank { "同步任务" },
                title = o.optString("title", platformLabel).ifBlank { platformLabel },
                direction = o.optString("direction", "同步").ifBlank { "同步" },
                contentSummary = o.optString("contentSummary", ""),
                status = EcosystemTaskStatus.fromName(o.optString("status")),
                progress = o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
                stageMessage = o.optString("stageMessage", ""),
                resultSummary = o.optString("resultSummary", ""),
                errorMessage = o.optString("errorMessage", ""),
                startedAt = o.optLong("startedAt", 0L),
                finishedAt = o.optLong("finishedAt", 0L),
                durationMs = o.optLong("durationMs", 0L),
            )
        }
    }
}

/**
 * 0.41.1：生态互联全局后台任务调度器与同步历史记录管理器。
 *
 * - 使用独立于页面生命周期的应用级后台协程作用域（[SupervisorJob] + [Dispatchers.IO]），
 *   退出平台页面或设置页后任务仍会在后台持续完成。
 * - 实时通过 [StateFlow] 广播任务进度、阶段文案与结果，供生态互联首页、各平台子页与历史记录页订阅展示。
 * - 每次任务（手动单向拉取、同步规则、桥接规则等）均持久化写入历史记录（保留最近 150 条），
 *   完整保留同步方向、同步内容、状态、结果与报错信息。
 */
object EcosystemTaskManager {
    private const val PREFS_NAME = "wantnote_ecosystem_task_history"
    private const val KEY_RECORDS = "records_json"
    private const val MAX_RECORDS = 150

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val _records = MutableStateFlow<List<EcosystemSyncTaskRecord>>(emptyList())
    private val noticeSeq = AtomicLong(0L)
    private val _lastFinishedNotice = MutableStateFlow<EcosystemTaskFinishedNotice?>(null)
    val lastFinishedNotice: StateFlow<EcosystemTaskFinishedNotice?> = _lastFinishedNotice.asStateFlow()

    @Volatile
    private var loaded = false

    fun observe(context: Context): StateFlow<List<EcosystemSyncTaskRecord>> {
        ensureLoaded(context)
        return _records.asStateFlow()
    }

    fun ensureLoaded(context: Context): List<EcosystemSyncTaskRecord> {
        if (loaded) return _records.value
        synchronized(lock) {
            if (loaded) return _records.value
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_RECORDS, "").orEmpty()
            // 若上次进程被系统杀死留下 RUNNING 记录，自动修正为失败并注明原因
            val parsed = parseRecordsJson(raw).map { rec ->
                if (rec.status == EcosystemTaskStatus.RUNNING) {
                    val now = System.currentTimeMillis()
                    rec.copy(
                        status = EcosystemTaskStatus.FAILED,
                        stageMessage = "任务中断",
                        errorMessage = rec.errorMessage.ifBlank { "应用进程被系统中断，任务未完成" },
                        finishedAt = now,
                        durationMs = (now - rec.startedAt).coerceAtLeast(0L),
                    )
                } else {
                    rec
                }
            }
            _records.value = parsed
            loaded = true
            if (parsed.isNotEmpty() && raw.contains("\"RUNNING\"")) {
                prefs.edit().putString(KEY_RECORDS, encodeRecordsJson(parsed)).apply()
            }
            return parsed
        }
    }

    fun clearFinishedHistory(context: Context) {
        ensureLoaded(context)
        synchronized(lock) {
            val runningOnly = _records.value.filter { it.status == EcosystemTaskStatus.RUNNING }
            _records.value = runningOnly
            persistLocked(context, runningOnly)
        }
    }

    fun directionLabel(direction: ExternalSyncDirection): String = when (direction) {
        ExternalSyncDirection.PULL -> "单向拉取（远端 → 想记）"
        ExternalSyncDirection.PUSH -> "单向推送（想记 → 远端）"
        ExternalSyncDirection.BIDIRECTIONAL -> "双向同步（远端 ↔ 想记）"
    }

    fun bridgeDirectionLabel(direction: BridgeDirection, platformALabel: String, platformBLabel: String): String = when (direction) {
        BridgeDirection.A_TO_B -> "桥接单向（$platformALabel → $platformBLabel）"
        BridgeDirection.B_TO_A -> "桥接单向（$platformBLabel → $platformALabel）"
        BridgeDirection.BIDIRECTIONAL -> "桥接双向（$platformALabel ↔ $platformBLabel）"
    }

    /**
     * 提交一个在后台独立执行的生态互联任务，立即返回 taskId，并实时更新进度与历史记录。
     */
    fun submitTask(
        context: Context,
        platformKey: String,
        platformLabel: String,
        taskType: String,
        title: String,
        direction: String,
        contentSummary: String,
        initialStage: String = "任务已加入后台队列…",
        block: suspend (onProgress: (Float, String) -> Unit) -> Result<String>,
    ): String {
        val appCtx = context.applicationContext
        ensureLoaded(appCtx)
        val now = System.currentTimeMillis()
        val taskId = UUID.randomUUID().toString()
        val initialRecord = EcosystemSyncTaskRecord(
            id = taskId,
            platformKey = platformKey,
            platformLabel = platformLabel,
            taskType = taskType,
            title = title,
            direction = direction,
            contentSummary = contentSummary,
            status = EcosystemTaskStatus.RUNNING,
            progress = 0.05f,
            stageMessage = initialStage,
            startedAt = now,
        )
        upsertRecord(appCtx, initialRecord, persist = true)

        backgroundScope.launch {
            val result = runCatching {
                block { p, stage ->
                    val clamped = p.coerceIn(0.02f, 0.99f)
                    updateRecord(appCtx, taskId, persist = false) { cur ->
                        cur.copy(
                            progress = clamped,
                            stageMessage = stage.ifBlank { cur.stageMessage },
                        )
                    }
                }
            }.fold(
                onSuccess = { it },
                onFailure = { Result.failure(it) },
            )

            val finishedAt = System.currentTimeMillis()
            val durationMs = (finishedAt - now).coerceAtLeast(0L)
            result.onSuccess { summary ->
                val finalSummary = summary.ifBlank { "同步完成" }
                updateRecord(appCtx, taskId, persist = true) { cur ->
                    cur.copy(
                        status = EcosystemTaskStatus.SUCCESS,
                        progress = 1f,
                        stageMessage = "已完成",
                        resultSummary = finalSummary,
                        errorMessage = "",
                        finishedAt = finishedAt,
                        durationMs = durationMs,
                    )
                }
                _lastFinishedNotice.value = EcosystemTaskFinishedNotice(
                    eventId = noticeSeq.incrementAndGet(),
                    taskId = taskId,
                    platformLabel = platformLabel,
                    title = title,
                    message = "$platformLabel：$finalSummary",
                    isError = false,
                )
            }.onFailure { err ->
                val errMsg = err.message?.trim().orEmpty().ifBlank { err.javaClass.simpleName }
                updateRecord(appCtx, taskId, persist = true) { cur ->
                    cur.copy(
                        status = EcosystemTaskStatus.FAILED,
                        stageMessage = "执行失败",
                        resultSummary = cur.resultSummary,
                        errorMessage = errMsg,
                        finishedAt = finishedAt,
                        durationMs = durationMs,
                    )
                }
                _lastFinishedNotice.value = EcosystemTaskFinishedNotice(
                    eventId = noticeSeq.incrementAndGet(),
                    taskId = taskId,
                    platformLabel = platformLabel,
                    title = title,
                    message = "$platformLabel 同步失败：${errMsg.take(60)}",
                    isError = true,
                )
            }
        }
        return taskId
    }

    /**
     * 便捷提交返回 [ExternalSyncReport] 的标准同步/拉取任务。
     */
    fun submitReportTask(
        context: Context,
        platformKey: String,
        platformLabel: String,
        taskType: String,
        title: String,
        direction: String,
        contentSummary: String,
        summaryPrefix: String = "同步",
        initialStage: String = "正在后台启动同步…",
        block: suspend (onProgress: (Float, String) -> Unit) -> Result<ExternalSyncReport>,
    ): String = submitTask(
        context = context,
        platformKey = platformKey,
        platformLabel = platformLabel,
        taskType = taskType,
        title = title,
        direction = direction,
        contentSummary = contentSummary,
        initialStage = initialStage,
    ) { onProgress ->
        block(onProgress).map { report -> report.summary(summaryPrefix) }
    }

    private fun upsertRecord(context: Context, record: EcosystemSyncTaskRecord, persist: Boolean) {
        synchronized(lock) {
            val next = (listOf(record) + _records.value.filterNot { it.id == record.id }).take(MAX_RECORDS)
            _records.value = next
            if (persist) persistLocked(context, next)
        }
    }

    private fun updateRecord(
        context: Context,
        taskId: String,
        persist: Boolean,
        transform: (EcosystemSyncTaskRecord) -> EcosystemSyncTaskRecord,
    ) {
        synchronized(lock) {
            val next = _records.value.map { if (it.id == taskId) transform(it) else it }
            _records.value = next
            if (persist) persistLocked(context, next)
        }
    }

    private fun persistLocked(context: Context, list: List<EcosystemSyncTaskRecord>) {
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_RECORDS, encodeRecordsJson(list.take(MAX_RECORDS))).apply()
        }
    }

    internal fun encodeRecordsJson(records: List<EcosystemSyncTaskRecord>): String = JSONArray().apply {
        records.forEach { put(it.toJsonObj()) }
    }.toString()

    internal fun parseRecordsJson(raw: String): List<EcosystemSyncTaskRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    EcosystemSyncTaskRecord.fromJsonObj(arr.optJSONObject(i))?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun formatDuration(durationMs: Long): String {
        val safe = durationMs.coerceAtLeast(0L)
        return when {
            safe < 1000L -> "${safe}ms"
            safe < 60_000L -> String.format("%.1fs", safe / 1000.0)
            else -> "${safe / 60_000L}m ${(safe % 60_000L) / 1000L}s"
        }
    }
}
