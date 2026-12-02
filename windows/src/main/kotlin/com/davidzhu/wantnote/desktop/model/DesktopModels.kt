package com.davidzhu.wantnote.desktop.model

import java.util.UUID

/**
 * Windows 桌面端核心数据模型（字段语义与 Android 端 Room / SyncSnapshot 保持 100% 对齐）。
 */
data class DesktopNote(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val boxId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val pinned: Boolean = false,
    val starred: Boolean = false,
    val reviewed: Boolean = false,
    val backgroundPattern: String = "",
    val tags: List<String> = emptyList(),
    val noteType: String = "笔记",
    val sourceUrl: String = "",
    val summary: String = "",
    val customProperties: Map<String, String> = emptyMap(),
)

data class DesktopNoteBox(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val backgroundPattern: String = "",
    val sortOrder: Int = 0,
    val pinned: Boolean = false,
)

enum class DesktopSyncMethod {
    WEBDAV,
    S3,
}

data class DesktopSyncConfig(
    val method: DesktopSyncMethod = DesktopSyncMethod.WEBDAV,
    val webdavUrl: String = "",
    val webdavUsername: String = "",
    val webdavPassword: String = "",
    val s3Endpoint: String = "",
    val s3Bucket: String = "",
    val s3Region: String = "",
    val s3AccessKey: String = "",
    val s3SecretKey: String = "",
    val s3Prefix: String = "",
)
