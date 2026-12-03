package com.davidzhu.wantnote.desktop.sync

import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox
import com.davidzhu.wantnote.desktop.model.DesktopSyncConfig
import com.davidzhu.wantnote.desktop.storage.DesktopNoteStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * 0.30.1：Windows 桌面端 WebDAV 云同步真实实现（与 Android 端 wantnote/manifest.json 互通）。
 */
class WebDavDesktopSyncGateway(
    private val store: DesktopNoteStore,
) : DesktopCloudSyncGateway {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun testConnection(config: DesktopSyncConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = normalizeBase(config.webdavUrl)
            val auth = Credentials.basic(config.webdavUsername, config.webdavPassword, StandardCharsets.UTF_8)
            val req = Request.Builder()
                .url(base)
                .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .header("Authorization", auth)
                .header("Depth", "0")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code !in 200..299) {
                    throw IllegalStateException("WebDAV 连接失败（HTTP ${resp.code}）")
                }
            }
            "WebDAV 连接测试通过"
        }
    }

    override suspend fun download(config: DesktopSyncConfig, forceFull: Boolean): Result<DesktopSyncSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = normalizeBase(config.webdavUrl)
                val auth = Credentials.basic(config.webdavUsername, config.webdavPassword, StandardCharsets.UTF_8)
                val req = Request.Builder()
                    .url("${base}wantnote/manifest.json")
                    .get()
                    .header("Authorization", auth)
                    .build()
                val text = http.newCall(req).execute().use { resp ->
                    if (resp.code !in 200..299) {
                        throw IllegalStateException("拉取云端清单失败（HTTP ${resp.code}）")
                    }
                    resp.body?.string().orEmpty()
                }
                val root = JSONObject(text)
                val boxArr = root.optJSONArray("boxes") ?: JSONArray()
                for (i in 0 until boxArr.length()) {
                    val o = boxArr.getJSONObject(i)
                    store.upsertBox(
                        DesktopNoteBox(
                            id = o.optString("id"),
                            name = o.optString("name", "未命名"),
                            backgroundPattern = o.optString("backgroundPattern", ""),
                            sortOrder = o.optInt("sortOrder", i),
                        ),
                    )
                }
                val existingById = store.listNotes().associateBy { it.id }
                val noteArr = root.optJSONArray("notes") ?: JSONArray()
                var changed = 0
                for (i in 0 until noteArr.length()) {
                    val o = noteArr.getJSONObject(i)
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    val remoteUpdated = o.optLong("updatedAt", 0L)
                    val local = existingById[id]
                    if (!forceFull && local != null && local.updatedAt >= remoteUpdated) continue
                    store.upsertNote(
                        DesktopNote(
                            id = id,
                            title = o.optString("title", ""),
                            body = o.optString("body", ""),
                            boxId = o.optString("boxId", ""),
                            createdAt = o.optLong("createdAt", remoteUpdated),
                            updatedAt = remoteUpdated,
                            pinned = o.optBoolean("pinned", false),
                            starred = o.optBoolean("starred", false),
                            reviewed = o.optBoolean("reviewed", false),
                            backgroundPattern = o.optString("backgroundPattern", ""),
                            tags = local?.tags.orEmpty(),
                        ),
                        preserveUpdatedAt = true,
                    )
                    changed += 1
                }
                DesktopSyncSummary(
                    direction = if (forceFull) "强制下载" else "增量下载",
                    changedNotes = changed,
                    transferredFiles = 0,
                    message = "云端同步完成：更新或新增 $changed 篇笔记",
                )
            }
        }

    override suspend fun upload(config: DesktopSyncConfig, forceFull: Boolean): Result<DesktopSyncSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = normalizeBase(config.webdavUrl)
                val auth = Credentials.basic(config.webdavUsername, config.webdavPassword, StandardCharsets.UTF_8)
                // 确保 wantnote 目录存在
                runCatching {
                    val mk = Request.Builder()
                        .url("${base}wantnote/")
                        .method("MKCOL", null)
                        .header("Authorization", auth)
                        .build()
                    http.newCall(mk).execute().close()
                }
                val allNotes = store.listNotes()
                val allBoxes = store.listBoxes()
                val manifest = runCatching {
                    val getReq = Request.Builder()
                        .url("${base}wantnote/manifest.json")
                        .get()
                        .header("Authorization", auth)
                        .build()
                    http.newCall(getReq).execute().use { r ->
                        if (r.code in 200..299) JSONObject(r.body?.string().orEmpty()) else JSONObject()
                    }
                }.getOrDefault(JSONObject())
                manifest
                    .put("version", 1)
                    .put("exportedAt", System.currentTimeMillis())
                    .put(
                        "boxes",
                        JSONArray().apply {
                            allBoxes.forEach { b ->
                                put(
                                    JSONObject()
                                        .put("id", b.id)
                                        .put("name", b.name)
                                        .put("backgroundPattern", b.backgroundPattern)
                                        .put("sortOrder", b.sortOrder),
                                )
                            }
                        },
                    )
                    .put(
                        "notes",
                        JSONArray().apply {
                            allNotes.forEach { n ->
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
                        },
                    )
                val body = manifest.toString().toByteArray(StandardCharsets.UTF_8)
                    .toRequestBody("application/octet-stream".toMediaType())
                val putReq = Request.Builder()
                    .url("${base}wantnote/manifest.json")
                    .put(body)
                    .header("Authorization", auth)
                    .header("Overwrite", "T")
                    .build()
                http.newCall(putReq).execute().use { resp ->
                    if (resp.code !in 200..299) {
                        throw IllegalStateException("上传清单失败（HTTP ${resp.code}）")
                    }
                }
                DesktopSyncSummary(
                    direction = if (forceFull) "强制上传" else "增量上传",
                    changedNotes = allNotes.size,
                    transferredFiles = 1,
                    message = "已上传 ${allNotes.size} 篇笔记与 ${allBoxes.size} 个卡片盒至云端",
                )
            }
        }

    private fun normalizeBase(raw: String): String {
        var v = raw.trim()
        require(v.isNotEmpty()) { "请先填写 WebDAV 服务器地址" }
        if (!v.contains("://")) v = "https://$v"
        val lower = v.lowercase()
        if (lower.startsWith("http://")) {
            val host = runCatching { java.net.URI(v).host.orEmpty().lowercase() }.getOrDefault("")
            val isLocal = host == "localhost" || host == "127.0.0.1" || host.startsWith("192.168.") || host.startsWith("10.")
            require(isLocal) { "安全限制：公网 WebDAV 地址必须使用 https:// 加密连接" }
        }
        if (!v.endsWith("/")) v += "/"
        return v
    }

    companion object {
        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>"
    }
}
