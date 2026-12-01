package com.davidzhu.wantnote.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class CloudSyncHistoryRecord(
    val startedAt: Long,
    val direction: String,
    val summary: String,
    val success: Boolean,
    val resultMessage: String,
    val durationMs: Long,
)

/**
 * 0.28.1：云同步历史记录持久化（保留最近 50 条记录，含开始时间、同步方向、内容统计、结果与耗时）。
 */
class CloudSyncHistoryStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _records = MutableStateFlow(load())
    val recordsFlow: StateFlow<List<CloudSyncHistoryRecord>> = _records.asStateFlow()

    fun load(): List<CloudSyncHistoryRecord> {
        val raw = prefs.getString(KEY_RECORDS, "").orEmpty()
        return parseRecordsJson(raw)
    }

    fun record(entry: CloudSyncHistoryRecord) {
        val next = (listOf(entry) + load()).take(MAX_RECORDS)
        prefs.edit().putString(KEY_RECORDS, encodeRecordsJson(next)).apply()
        _records.value = next
    }

    fun clear() {
        prefs.edit().remove(KEY_RECORDS).apply()
        _records.value = emptyList()
    }

    companion object {
        private const val PREFS_NAME = "wantnote_cloud_sync_history"
        private const val KEY_RECORDS = "records_json"
        private const val MAX_RECORDS = 50

        fun encodeRecordsJson(records: List<CloudSyncHistoryRecord>): String {
            val arr = JSONArray()
            records.forEach { r ->
                arr.put(
                    JSONObject()
                        .put("startedAt", r.startedAt)
                        .put("direction", r.direction)
                        .put("summary", r.summary)
                        .put("success", r.success)
                        .put("resultMessage", r.resultMessage)
                        .put("durationMs", r.durationMs),
                )
            }
            return arr.toString()
        }

        fun parseRecordsJson(raw: String): List<CloudSyncHistoryRecord> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(
                            CloudSyncHistoryRecord(
                                startedAt = obj.optLong("startedAt"),
                                direction = obj.optString("direction", "同步"),
                                summary = obj.optString("summary"),
                                success = obj.optBoolean("success", true),
                                resultMessage = obj.optString("resultMessage"),
                                durationMs = obj.optLong("durationMs", 0L),
                            ),
                        )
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
}
