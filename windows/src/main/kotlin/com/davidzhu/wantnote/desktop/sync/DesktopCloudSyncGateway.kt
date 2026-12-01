package com.davidzhu.wantnote.desktop.sync

import com.davidzhu.wantnote.desktop.model.DesktopSyncConfig

/**
 * Windows 桌面端云同步契约（与 Android 端 `wantnote/manifest.json` 增量同步协议互通）。
 */
data class DesktopSyncSummary(
    val direction: String,
    val changedNotes: Int,
    val transferredFiles: Int,
    val message: String,
)

interface DesktopCloudSyncGateway {
    suspend fun testConnection(config: DesktopSyncConfig): Result<String>
    suspend fun upload(config: DesktopSyncConfig, forceFull: Boolean = false): Result<DesktopSyncSummary>
    suspend fun download(config: DesktopSyncConfig, forceFull: Boolean = false): Result<DesktopSyncSummary>
}
