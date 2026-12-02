package com.davidzhu.wantnote.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.davidzhu.wantnote.WantNoteApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AutoCloudSyncConfig(
    val intervalSyncEnabled: Boolean = false,
    val intervalMinutes: Int = 30,
    val changeSyncEnabled: Boolean = false,
) {
    companion object {
        val INTERVAL_OPTIONS_MINUTES = listOf(15, 30, 60, 180, 360)

        fun intervalLabel(minutes: Int): String = when {
            minutes < 60 -> "${minutes}分钟"
            else -> "${minutes / 60}小时"
        }
    }
}

/**
 * 0.25.5：自动云同步配置持久化（支持「定时自动同步」与「变更检测自动同步」独立开关并存）。
 */
class AutoCloudSyncStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val configFlow: StateFlow<AutoCloudSyncConfig> = _config.asStateFlow()

    fun load(): AutoCloudSyncConfig {
        return AutoCloudSyncConfig(
            intervalSyncEnabled = prefs.getBoolean(KEY_INTERVAL_ENABLED, false),
            intervalMinutes = prefs.getInt(KEY_INTERVAL_MINUTES, 30).coerceIn(15, 1440),
            changeSyncEnabled = prefs.getBoolean(KEY_CHANGE_ENABLED, false),
        )
    }

    fun save(config: AutoCloudSyncConfig) {
        prefs.edit()
            .putBoolean(KEY_INTERVAL_ENABLED, config.intervalSyncEnabled)
            .putInt(KEY_INTERVAL_MINUTES, config.intervalMinutes.coerceIn(15, 1440))
            .putBoolean(KEY_CHANGE_ENABLED, config.changeSyncEnabled)
            .apply()
        _config.value = load()
    }

    fun lastKnownRemoteExportedAt(): Long = prefs.getLong(KEY_LAST_REMOTE_EXPORTED_AT, 0L)

    fun setLastKnownRemoteExportedAt(ts: Long) {
        prefs.edit().putLong(KEY_LAST_REMOTE_EXPORTED_AT, ts).apply()
    }

    fun lastSyncedLocalUpdatedAt(): Long = prefs.getLong(KEY_LAST_LOCAL_UPDATED_AT, 0L)

    fun setLastSyncedLocalUpdatedAt(ts: Long) {
        prefs.edit().putLong(KEY_LAST_LOCAL_UPDATED_AT, ts).apply()
    }

    /** 0.30.6：标记本机刚执行过「清理未引用附件」，下次云同步时同步清理云端未引用附件。 */
    fun isPendingRemoteOrphanCleanup(): Boolean = prefs.getBoolean(KEY_PENDING_ORPHAN_CLEANUP, false)

    fun setPendingRemoteOrphanCleanup(pending: Boolean) {
        prefs.edit().putBoolean(KEY_PENDING_ORPHAN_CLEANUP, pending).apply()
    }

    companion object {
        private const val PREFS_NAME = "wantnote_auto_cloud_sync"
        private const val KEY_INTERVAL_ENABLED = "interval_enabled"
        private const val KEY_INTERVAL_MINUTES = "interval_minutes"
        private const val KEY_CHANGE_ENABLED = "change_enabled"
        private const val KEY_LAST_REMOTE_EXPORTED_AT = "last_remote_exported_at"
        private const val KEY_LAST_LOCAL_UPDATED_AT = "last_local_updated_at"
        private const val KEY_PENDING_ORPHAN_CLEANUP = "pending_remote_orphan_cleanup"
    }
}

/**
 * 0.25.5：全局云同步协调器。
 *
 * - 维护 `isSyncing: StateFlow<Boolean>`，无论是主页下拉刷新触发、定时同步触发还是变更检测触发，
 *   主页右上角的云同步动态图标都会实时旋转；
 * - 使用互斥锁避免并发同步冲突；
 * - 支持「检测云端变更 → 自动下载」「检测本地变更 → 自动上传」双向增量协同。
 */
object CloudSyncCoordinator {
    /** 0.30.3：应用级同步协程作用域，避免页面切换导致 rememberCoroutineScope 被取消而中断同步。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _lastStatus = MutableStateFlow<String?>(null)
    val lastStatus: StateFlow<String?> = _lastStatus.asStateFlow()

    private val _syncProgress = MutableStateFlow<Pair<Float, String>?>(null)
    val syncProgress: StateFlow<Pair<Float, String>?> = _syncProgress.asStateFlow()

    private const val WORK_NAME = "wantnote_periodic_cloud_sync"

    /** 按当前配置调度或取消 WorkManager 周期同步任务。 */
    fun applySchedule(context: Context, config: AutoCloudSyncConfig) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!config.intervalSyncEnabled) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<CloudAutoSyncWorker>(
            config.intervalMinutes.toLong().coerceAtLeast(15L),
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** 检查是否已配置有效的云同步（WebDAV 或 S3）。 */
    suspend fun isCloudConfigured(sync: CloudSyncService): Boolean {
        val settings = runCatching { sync.resolvedSettings() }.getOrNull() ?: return false
        return sync.isConfigured(settings)
    }

    /**
     * 主动检测云端变更并执行同步（用于主页下拉刷新、定时自动同步、前台恢复检测）。
     *
     * 返回简短中文状态提示；若未配置云同步则返回 null（静默跳过）。
     */
    /**
     * 0.30.3：在应用级协程作用域中执行手动云同步动作，保证离开页面不会中断上传/下载，
     * 同时把进度与运行态同步回主页云同步图标与「备份与同步」页面。
     */
    suspend fun runManualSync(
        initialStage: String,
        action: suspend ((Float, String) -> Unit) -> Result<String>,
    ): Result<String> {
        val job = appScope.async {
            if (!syncMutex.tryLock()) {
                return@async Result.failure<String>(SyncException("云同步正在进行中，请稍候…"))
            }
            _isSyncing.value = true
            _syncProgress.value = 0.05f to initialStage
            try {
                val res = runCatching {
                    action { frac, msg ->
                        _syncProgress.value = frac.coerceIn(0f, 1f) to msg
                    }
                }.getOrElse { Result.failure(it) }
                _lastStatus.value = res.getOrElse { it.message ?: "同步失败" }
                res
            } finally {
                _syncProgress.value = null
                _isSyncing.value = false
                syncMutex.unlock()
            }
        }
        return job.await()
    }

    suspend fun syncIfRemoteOrLocalChanged(
        context: Context,
        sync: CloudSyncService,
        latestLocalUpdatedAt: Long,
        forceCheckRemote: Boolean = true,
    ): String? {
        val appContext = context.applicationContext
        val job = appScope.async {
            if (!isCloudConfigured(sync)) return@async null
            val store = AutoCloudSyncStore(appContext)
            if (!syncMutex.tryLock()) return@async "云同步正在进行中…"
            _isSyncing.value = true
            _syncProgress.value = 0.05f to "正在检测云端变更…"
            try {
            var downloaded = false
            var uploaded = false
            val msgs = mutableListOf<String>()

            if (forceCheckRemote) {
                val remoteTs = runCatching { sync.fetchRemoteManifestTimestamp() }.getOrNull()
                val lastKnownRemote = store.lastKnownRemoteExportedAt()
                if (remoteTs != null && remoteTs > 0L && remoteTs > lastKnownRemote) {
                    val dlRes = sync.download(forceFull = false) { p, stage -> _syncProgress.value = p to stage }
                    if (dlRes.isSuccess) {
                        downloaded = true
                        store.setLastKnownRemoteExportedAt(remoteTs)
                        msgs += "已从云端下载更新"
                    } else {
                        val err = dlRes.exceptionOrNull()?.message ?: "云端下载失败"
                        _lastStatus.value = err
                        return@async err
                    }
                }
            }

            val lastSyncedLocal = store.lastSyncedLocalUpdatedAt()
            val needsOrphanCleanup = store.isPendingRemoteOrphanCleanup()
            if ((latestLocalUpdatedAt > 0L && latestLocalUpdatedAt > lastSyncedLocal) || needsOrphanCleanup) {
                val upRes = sync.upload(forceFull = false) { p, stage -> _syncProgress.value = p to stage }
                if (upRes.isSuccess) {
                    uploaded = true
                    if (latestLocalUpdatedAt > 0L) store.setLastSyncedLocalUpdatedAt(latestLocalUpdatedAt)
                    runCatching { sync.fetchRemoteManifestTimestamp() }.getOrNull()?.let { newRemoteTs ->
                        if (newRemoteTs > 0L) store.setLastKnownRemoteExportedAt(newRemoteTs)
                    }
                    msgs += upRes.getOrNull()?.takeIf { it.isNotBlank() } ?: "已自动上传本地更新"
                } else {
                    val err = upRes.exceptionOrNull()?.message ?: "云端上传失败"
                    _lastStatus.value = err
                    return@async err
                }
            }

            val summary = when {
                msgs.isNotEmpty() -> msgs.joinToString("，")
                downloaded || uploaded -> "云同步完成"
                else -> "云端与本地已是最新"
            }
            _lastStatus.value = summary
            summary
        } finally {
            _syncProgress.value = null
            _isSyncing.value = false
            syncMutex.unlock()
        }
        }
        return job.await()
    }

    /** 仅本地检测到变更时自动上传（变更检测自动同步触发）。 */
    suspend fun autoUploadOnLocalChange(
        context: Context,
        sync: CloudSyncService,
        latestLocalUpdatedAt: Long,
    ): String? = withContext(Dispatchers.IO) {
        val store = AutoCloudSyncStore(context)
        if (!store.load().changeSyncEnabled) return@withContext null
        if (!isCloudConfigured(sync)) return@withContext null
        if (latestLocalUpdatedAt <= store.lastSyncedLocalUpdatedAt()) return@withContext null
        syncIfRemoteOrLocalChanged(
            context = context,
            sync = sync,
            latestLocalUpdatedAt = latestLocalUpdatedAt,
            forceCheckRemote = true,
        )
    }

    /** 纯函数解析 manifest.json 中的 exportedAt 时间戳（便于 JVM 单测）。 */
    internal fun parseManifestExportedAt(manifestJson: String): Long {
        if (manifestJson.isBlank()) return 0L
        val m = Regex(""""exportedAt"\s*:\s*(\d+)""").find(manifestJson)
        m?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        return runCatching { JSONObject(manifestJson).optLong("exportedAt", 0L) }.getOrDefault(0L)
    }
}

/** WorkManager 后台周期云同步 Worker。 */
class CloudAutoSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WantNoteApplication ?: return Result.success()
        val store = AutoCloudSyncStore(applicationContext)
        if (!store.load().intervalSyncEnabled) return Result.success()
        val latestLocal = runCatching {
            app.repository.latestLocalChangeAt()
        }.getOrDefault(0L)
        CloudSyncCoordinator.syncIfRemoteOrLocalChanged(
            context = applicationContext,
            sync = app.cloudSync,
            latestLocalUpdatedAt = latestLocal,
            forceCheckRemote = true,
        )
        return Result.success()
    }
}
