package com.davidzhu.wantnote.ui.editor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 0.37.0：编辑器工具栏全部工具项枚举（支持在「设置 → 编辑器设置」中拖拽排序）。
 */
enum class EditorToolId(
    val storageKey: String,
    val label: String,
    val sourceModeSupported: Boolean,
) {
    GAMEPAD("gamepad", "GamePad", true),
    AT("at", "@双链", true),
    LOCATION("location", "位置", true),
    HEADING("heading", "标题", true),
    QUOTE("quote", "引用", true),
    TABLE("table", "表格", false),
    TASK("task", "任务", false),
    ORDERED("ordered", "有序列表", false),
    UNORDERED("unordered", "无序列表", false),
    DIVIDER("divider", "分割线", false),
    FONT_SIZE("font_size", "字号", false),
    INDENT("indent", "缩进", false),
    OUTDENT("outdent", "反缩进", false),
    BOLD("bold", "粗体", true),
    ITALIC("italic", "斜体", true),
    STRIKE("strike", "删除线", true),
    HIGHLIGHT("highlight", "高亮", true),
    IMAGE("image", "图片", true),
    OCR("ocr", "OCR识别", true),
    AI_IMAGE("ai_image", "AI生图", true),
    LIVE_PHOTO("live_photo", "实况照片", true),
    VIDEO("video", "视频", true),
    FILE("file", "文件", true),
    MULTI_SELECT("multi_select", "多选", false);

    companion object {
        val DEFAULT_ORDER: List<EditorToolId> = entries.toList()

        fun fromStorageList(raw: String?): List<EditorToolId> {
            if (raw.isNullOrBlank()) return DEFAULT_ORDER
            val byKey = entries.associateBy { it.storageKey }
            val parsed = LinkedHashSet<EditorToolId>()
            raw.split(',').forEach { token ->
                byKey[token.trim()]?.let { parsed += it }
            }
            // 自动补齐新增但未在旧配置里的工具
            entries.forEach { parsed += it }
            return parsed.toList()
        }

        fun toStorageList(order: List<EditorToolId>): String =
            order.distinct().joinToString(",") { it.storageKey }
    }
}

object EditorToolbarOrderStore {
    private const val PREFS_NAME = "wantnote_editor_toolbar"
    private const val KEY_ORDER = "toolbar_order"

    @Volatile
    private var loaded = false
    private val _order = MutableStateFlow(EditorToolId.DEFAULT_ORDER)

    fun observe(context: Context): StateFlow<List<EditorToolId>> {
        ensureLoaded(context)
        return _order.asStateFlow()
    }

    fun load(context: Context): List<EditorToolId> {
        ensureLoaded(context)
        return _order.value
    }

    fun save(context: Context, order: List<EditorToolId>) {
        val normalized = EditorToolId.fromStorageList(EditorToolId.toStorageList(order))
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_ORDER, EditorToolId.toStorageList(normalized)).apply()
        loaded = true
        _order.value = normalized
    }

    fun reset(context: Context) {
        save(context, EditorToolId.DEFAULT_ORDER)
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _order.value = EditorToolId.fromStorageList(prefs.getString(KEY_ORDER, null))
            loaded = true
        }
    }
}
