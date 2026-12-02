package com.davidzhu.wantnote.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.Reader

/**
 * 0.30.4：零依赖纯 JVM/Android 流式 JSON 读取器（RFC 8259）。
 *
 * 用于逐条流式解析大体积 `wantnote/manifest.json`（数千篇笔记、数十 MB），
 * 避免 `readText()` 分配上百 MB `String` 与 `JSONObject` DOM 树导致的 OOM。
 */
internal class StreamingJsonReader(reader: Reader) : AutoCloseable {
    private val br: BufferedReader = if (reader is BufferedReader) reader else BufferedReader(reader, 32 * 1024)
    private var pushed: Int = -2 // -2 = empty, -1 = EOF, >=0 = char code

    private fun readChar(): Int {
        if (pushed != -2) {
            val c = pushed
            pushed = -2
            return c
        }
        return br.read()
    }

    private fun unreadChar(c: Int) {
        if (pushed != -2) throw IOException("Pushback buffer overflow")
        pushed = c
    }

    private fun nextNonWhitespace(): Int {
        while (true) {
            val c = readChar()
            if (c == -1) return -1
            if (c != ' '.code && c != '\n'.code && c != '\r'.code && c != '\t'.code) {
                return c
            }
        }
    }

    fun peekChar(): Char {
        val c = nextNonWhitespace()
        if (c == -1) return '\u0000'
        unreadChar(c)
        return c.toChar()
    }

    private fun expect(expected: Char) {
        val c = nextNonWhitespace()
        if (c != expected.code) {
            throw IOException("Expected '$expected' but got '${if (c == -1) "EOF" else c.toChar().toString()}'")
        }
    }

    /** 遍历 JSON 对象的所有键值；对每个字段调用 [onField]，调用方必须消费掉该字段的值（或调用 [skipValue]）。 */
    fun readObject(onField: (String) -> Unit) {
        expect('{')
        var first = true
        while (true) {
            val c = nextNonWhitespace()
            if (c == '}'.code) return
            if (!first) {
                if (c != ','.code) throw IOException("Expected ',' or '}' in object, got '${c.toChar()}'")
            } else {
                unreadChar(c)
                first = false
            }
            val name = nextString()
            expect(':')
            onField(name)
        }
    }

    /** 遍历 JSON 数组的所有元素；若为 null 则直接跳过。 */
    fun readArrayOrNull(onElement: () -> Unit) {
        if (peekChar() == 'n') {
            nextNull()
            return
        }
        expect('[')
        var first = true
        while (true) {
            val c = nextNonWhitespace()
            if (c == ']'.code) return
            if (!first) {
                if (c != ','.code) throw IOException("Expected ',' or ']' in array, got '${c.toChar()}'")
            } else {
                unreadChar(c)
                first = false
            }
            onElement()
        }
    }

    fun nextString(): String {
        val c = nextNonWhitespace()
        if (c == 'n'.code) {
            unreadChar(c)
            nextNull()
            return ""
        }
        if (c != '"'.code) throw IOException("Expected '\"' for string, got '${if (c == -1) "EOF" else c.toChar().toString()}'")
        val sb = StringBuilder(64)
        while (true) {
            val ch = readChar()
            if (ch == -1) throw IOException("Unterminated string")
            if (ch == '"'.code) return sb.toString()
            if (ch == '\\'.code) {
                when (val esc = readChar()) {
                    '"'.code -> sb.append('"')
                    '\\'.code -> sb.append('\\')
                    '/'.code -> sb.append('/')
                    'b'.code -> sb.append('\b')
                    'f'.code -> sb.append('\u000C')
                    'n'.code -> sb.append('\n')
                    'r'.code -> sb.append('\r')
                    't'.code -> sb.append('\t')
                    'u'.code -> {
                        var code = 0
                        for (i in 0 until 4) {
                            val h = readChar()
                            if (h == -1) throw IOException("Unterminated unicode escape")
                            val digit = Character.digit(h, 16)
                            if (digit < 0) throw IOException("Invalid hex digit '${h.toChar()}'")
                            code = (code shl 4) or digit
                        }
                        sb.append(code.toChar())
                    }
                    else -> throw IOException("Invalid escape '\\${esc.toChar()}'")
                }
            } else {
                sb.append(ch.toChar())
            }
        }
    }

    private fun readRawToken(): String {
        val first = nextNonWhitespace()
        if (first == -1) throw IOException("Unexpected EOF")
        val sb = StringBuilder(24)
        sb.append(first.toChar())
        while (true) {
            val c = readChar()
            if (c == -1) break
            if (c == ','.code || c == '}'.code || c == ']'.code ||
                c == ' '.code || c == '\n'.code || c == '\r'.code || c == '\t'.code
            ) {
                unreadChar(c)
                break
            }
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    fun nextLong(default: Long = 0L): Long {
        if (peekChar() == '"') return nextString().toLongOrNull() ?: default
        val tok = readRawToken()
        if (tok == "null") return default
        return tok.toLongOrNull() ?: tok.toDoubleOrNull()?.toLong() ?: default
    }

    fun nextInt(default: Int = 0): Int = nextLong(default.toLong()).toInt()

    fun nextDouble(default: Double = 0.0): Double {
        if (peekChar() == '"') return nextString().toDoubleOrNull() ?: default
        val tok = readRawToken()
        if (tok == "null") return default
        return tok.toDoubleOrNull() ?: default
    }

    fun nextBoolean(default: Boolean = false): Boolean {
        if (peekChar() == '"') return nextString().equals("true", ignoreCase = true)
        val tok = readRawToken()
        return when (tok) {
            "true" -> true
            "false" -> false
            else -> default
        }
    }

    fun nextNull() {
        val tok = readRawToken()
        if (tok != "null") throw IOException("Expected null, got '$tok'")
    }

    fun skipValue() {
        when (peekChar()) {
            '{' -> readObject { skipValue() }
            '[' -> readArrayOrNull { skipValue() }
            '"' -> nextString()
            else -> readRawToken()
        }
    }

    /** 将较小的子对象（如 userSettings）读取为 JSONObject，便于复用已有字段映射。 */
    fun readJsonObjectOrNull(): JSONObject? {
        if (peekChar() == 'n') {
            nextNull()
            return null
        }
        val obj = JSONObject()
        readObject { key ->
            obj.put(key, readAnyJsonValue())
        }
        return obj
    }

    private fun readAnyJsonValue(): Any {
        return when (peekChar()) {
            '{' -> readJsonObjectOrNull() ?: JSONObject.NULL
            '[' -> {
                val arr = JSONArray()
                readArrayOrNull { arr.put(readAnyJsonValue()) }
                arr
            }
            '"' -> nextString()
            else -> {
                val tok = readRawToken()
                when {
                    tok == "null" -> JSONObject.NULL
                    tok == "true" -> true
                    tok == "false" -> false
                    tok.contains('.') || tok.contains('e') || tok.contains('E') -> tok.toDoubleOrNull() ?: tok
                    else -> tok.toLongOrNull() ?: tok
                }
            }
        }
    }

    override fun close() {
        br.close()
    }
}
