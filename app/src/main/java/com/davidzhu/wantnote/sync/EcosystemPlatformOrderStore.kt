package com.davidzhu.wantnote.sync

import android.content.Context

/**
 * 0.44.1：生态互联页面平台自定义拖拽排序持久化存储。
 * 分别持久化「双向同步」与「单向同步」分组内的平台顺序；若后续版本新增平台，
 * 自动追加到末尾并过滤已移除的旧键。
 */
object EcosystemPlatformOrderStore {
    private const val PREFS_NAME = "wantnote_ecosystem_order"
    private const val KEY_BIDIRECTIONAL = "bidirectional_order"
    private const val KEY_ONEWAY = "oneway_order"

    fun loadBidirectionalOrder(context: Context, defaults: List<String>): List<String> =
        mergeOrder(readList(context, KEY_BIDIRECTIONAL), defaults)

    fun saveBidirectionalOrder(context: Context, order: List<String>) {
        writeList(context, KEY_BIDIRECTIONAL, order)
    }

    fun loadOneWayOrder(context: Context, defaults: List<String>): List<String> =
        mergeOrder(readList(context, KEY_ONEWAY), defaults)

    fun saveOneWayOrder(context: Context, order: List<String>) {
        writeList(context, KEY_ONEWAY, order)
    }

    fun hasCustomOrder(context: Context): Boolean {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !sp.getString(KEY_BIDIRECTIONAL, "").isNullOrBlank() ||
            !sp.getString(KEY_ONEWAY, "").isNullOrBlank()
    }

    fun resetAll(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_BIDIRECTIONAL)
            .remove(KEY_ONEWAY)
            .apply()
    }

    internal fun mergeOrder(saved: List<String>, defaults: List<String>): List<String> {
        if (saved.isEmpty()) return defaults
        val allowed = defaults.toSet()
        val out = LinkedHashSet<String>()
        saved.forEach { key -> if (key in allowed) out += key }
        defaults.forEach { key -> out += key }
        return out.toList()
    }

    private fun readList(context: Context, key: String): List<String> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, "")
            .orEmpty()
            .trim()
        if (raw.isEmpty()) return emptyList()
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun writeList(context: Context, key: String, order: List<String>) {
        val encoded = order.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, encoded)
            .apply()
    }
}
