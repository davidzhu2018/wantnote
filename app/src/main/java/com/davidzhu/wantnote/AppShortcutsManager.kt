package com.davidzhu.wantnote

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * 0.29.1：动态同步桌面长按 App Shortcuts。
 *
 * 静态 `res/xml/shortcuts.xml` 保留「速记」与「录音」，「剪藏」改为动态快捷方式管理：
 * - 当剪藏总开关开启时，注册「剪藏」动态快捷方式并启用；
 * - 当剪藏总开关关闭时，立即移除并禁用「剪藏」快捷方式，长按桌面图标不再显示「剪藏」。
 */
object AppShortcutsManager {
    const val SHORTCUT_ID_WEB_CLIP = "shortcut_web_clip"

    fun sync(context: Context, clipperEnabled: Boolean) {
        val appContext = context.applicationContext
        runCatching {
            if (clipperEnabled) {
                val intent = Intent(appContext, MainActivity::class.java).apply {
                    action = "com.davidzhu.wantnote.action.SHORTCUT"
                    putExtra(MainActivity.EXTRA_SHORTCUT_ACTION, MainActivity.SHORTCUT_WEB_CLIP)
                }
                val label = appContext.getString(R.string.shortcut_web_clip_label)
                val shortcut = ShortcutInfoCompat.Builder(appContext, SHORTCUT_ID_WEB_CLIP)
                    .setShortLabel(label)
                    .setLongLabel(label)
                    .setIcon(IconCompat.createWithResource(appContext, R.drawable.ic_shortcut_web_clip))
                    .setIntent(intent)
                    .setRank(1)
                    .build()
                ShortcutManagerCompat.setDynamicShortcuts(appContext, listOf(shortcut))
                ShortcutManagerCompat.enableShortcuts(appContext, listOf(shortcut))
            } else {
                ShortcutManagerCompat.removeDynamicShortcuts(appContext, listOf(SHORTCUT_ID_WEB_CLIP))
                ShortcutManagerCompat.disableShortcuts(
                    appContext,
                    listOf(SHORTCUT_ID_WEB_CLIP),
                    "剪藏功能已在设置中关闭",
                )
            }
        }
    }
}
