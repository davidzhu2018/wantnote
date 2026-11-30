package com.davidzhu.wantnote.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * 0.23.0（P1 FTS4 全文检索）：配合自建中文分词（CJK 单字 + 二元词组 + 英文词元）的 FTS4 虚表。
 */
@Fts4
@Entity(tableName = "notes_fts")
data class NoteFts(
    val noteId: String,
    val titleTokens: String,
    val bodyTokens: String,
)

@Dao
interface NoteFtsDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: NoteFts)

    @Query("DELETE FROM notes_fts WHERE noteId = :noteId")
    suspend fun deleteByNoteId(noteId: String)

    @Query("DELETE FROM notes_fts")
    suspend fun clearAll()

    @Query("SELECT noteId FROM notes_fts WHERE notes_fts MATCH :matchQuery")
    suspend fun searchNoteIds(matchQuery: String): List<String>
}

/**
 * 中文与英文混合分词器：
 * - 英文/数字按连续词元保留小写；
 * - 中文（CJK 统一表意文字）按单字 + 相邻二元词组（bigram）切分，
 *   确保 Room FTS4 的默认 simple 分词器能够精准、高速命中中文短语与子串。
 */
object CjkTokenizer {
    fun tokenizeForIndex(text: String): String {
        if (text.isBlank()) return ""
        val tokens = ArrayList<String>()
        val latinBuf = StringBuilder()
        val cjkRun = ArrayList<Char>()

        fun flushLatin() {
            if (latinBuf.isNotEmpty()) {
                tokens += latinBuf.toString().lowercase()
                latinBuf.setLength(0)
            }
        }

        fun flushCjk() {
            if (cjkRun.isEmpty()) return
            for (i in cjkRun.indices) {
                tokens += cjkRun[i].toString()
                if (i + 1 < cjkRun.size) {
                    tokens += "${cjkRun[i]}${cjkRun[i + 1]}"
                }
            }
            cjkRun.clear()
        }

        for (ch in text) {
            when {
                isCjk(ch) -> {
                    flushLatin()
                    cjkRun += ch
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    latinBuf.append(ch)
                }
                else -> {
                    flushLatin()
                    flushCjk()
                }
            }
        }
        flushLatin()
        flushCjk()
        return tokens.joinToString(" ")
    }

    /** 将用户搜索词转换为安全的 FTS4 MATCH 查询串（空格 AND 组合，避免 FTS 特殊符号注入）。 */
    fun buildMatchQuery(rawQuery: String): String {
        val indexed = tokenizeForIndex(rawQuery)
        if (indexed.isBlank()) return ""
        return indexed.split(' ')
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
            .joinToString(" ") { token -> "\"$token\"*" }
    }

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x4E00..0x9FFF) ||
            (code in 0x3400..0x4DBF) ||
            (code in 0xF900..0xFAFF)
    }
}
