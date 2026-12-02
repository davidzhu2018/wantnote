package com.davidzhu.wantnote.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 0.30.0：自定义 UI 风格配置（参考 awesome-github-android-ui 经典组件分类）。
 * 当用户在「设置 → 通用设置 → UI 风格」选择「自定义风格」时，可按组件独立搭配样式并即时生效。
 */
enum class CustomCardStyle(val label: String) {
    QMUI_FLAT("QMUI 极简描边"),
    LIQUID_GLASS("液态玻璃"),
    COUI_LUMINOUS("凝光投影"),
    MATERIAL_ELEVATED("Material 立体"),
    ;

    companion object {
        fun fromStorage(v: String?): CustomCardStyle =
            entries.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: QMUI_FLAT
    }
}

enum class CustomButtonStyle(val label: String) {
    PILL("胶囊圆角"),
    ROUNDED("标准圆角"),
    SHARP("QMUI 微圆"),
    OUTLINED("描边幽灵"),
    ;

    companion object {
        fun fromStorage(v: String?): CustomButtonStyle =
            entries.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: ROUNDED
    }
}

enum class CustomBarStyle(val label: String) {
    FLOATING_GLASS("悬浮玻璃"),
    SOLID_FLAT("QMUI 纯色"),
    LUMINOUS_BAR("凝光胶囊"),
    MINIMAL_OUTLINE("极简线框"),
    ;

    companion object {
        fun fromStorage(v: String?): CustomBarStyle =
            entries.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: SOLID_FLAT
    }
}

enum class CustomDialogStyle(val label: String) {
    ROUNDED_SOFT("圆润柔角"),
    QMUI_CLEAN("QMUI 利落"),
    GLASS_FROST("毛玻璃质感"),
    ;

    companion object {
        fun fromStorage(v: String?): CustomDialogStyle =
            entries.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: ROUNDED_SOFT
    }
}

enum class CustomChipStyle(val label: String) {
    PILL("圆润胶囊"),
    SOFT_RECT("圆角矩形"),
    OUTLINE_TAG("描边标签"),
    ;

    companion object {
        fun fromStorage(v: String?): CustomChipStyle =
            entries.firstOrNull { it.name.equals(v, ignoreCase = true) } ?: PILL
    }
}

data class CustomUiStyleConfig(
    val cardStyle: CustomCardStyle = CustomCardStyle.QMUI_FLAT,
    val buttonStyle: CustomButtonStyle = CustomButtonStyle.ROUNDED,
    val barStyle: CustomBarStyle = CustomBarStyle.SOLID_FLAT,
    val dialogStyle: CustomDialogStyle = CustomDialogStyle.ROUNDED_SOFT,
    val chipStyle: CustomChipStyle = CustomChipStyle.PILL,
)

object CustomUiStyleStore {
    private const val PREFS_NAME = "wantnote_custom_ui_style"
    private const val KEY_CARD = "card_style"
    private const val KEY_BUTTON = "button_style"
    private const val KEY_BAR = "bar_style"
    private const val KEY_DIALOG = "dialog_style"
    private const val KEY_CHIP = "chip_style"

    @Volatile
    private var initialized = false
    private val _flow = MutableStateFlow(CustomUiStyleConfig())

    fun observe(context: Context): StateFlow<CustomUiStyleConfig> {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    _flow.value = load(context)
                    initialized = true
                }
            }
        }
        return _flow.asStateFlow()
    }

    fun load(context: Context): CustomUiStyleConfig {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return CustomUiStyleConfig(
            cardStyle = CustomCardStyle.fromStorage(prefs.getString(KEY_CARD, null)),
            buttonStyle = CustomButtonStyle.fromStorage(prefs.getString(KEY_BUTTON, null)),
            barStyle = CustomBarStyle.fromStorage(prefs.getString(KEY_BAR, null)),
            dialogStyle = CustomDialogStyle.fromStorage(prefs.getString(KEY_DIALOG, null)),
            chipStyle = CustomChipStyle.fromStorage(prefs.getString(KEY_CHIP, null)),
        )
    }

    fun save(context: Context, config: CustomUiStyleConfig) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CARD, config.cardStyle.name)
            .putString(KEY_BUTTON, config.buttonStyle.name)
            .putString(KEY_BAR, config.barStyle.name)
            .putString(KEY_DIALOG, config.dialogStyle.name)
            .putString(KEY_CHIP, config.chipStyle.name)
            .apply()
        initialized = true
        _flow.value = config
    }

    fun update(context: Context, transform: (CustomUiStyleConfig) -> CustomUiStyleConfig) {
        save(context, transform(load(context)))
    }
}
