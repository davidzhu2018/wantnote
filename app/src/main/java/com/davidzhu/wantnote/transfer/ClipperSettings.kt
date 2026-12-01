package com.davidzhu.wantnote.transfer

import android.content.Context
import com.davidzhu.wantnote.AppShortcutsManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 0.29.1：剪藏管理配置。
 *
 * - [enabled]：剪藏总开关（关闭后禁止剪藏、其余设置项置灰、长按加号悬浮菜单与桌面 App Shortcuts 隐藏「剪藏」）
 * - [clipImages]/[clipVideos]/[clipAudios]：内容控制（默认全选）
 * - [autoTranscribeAudio]/[autoTranscribeVideo]：音视频自动转录开关
 * - [autoWatchClipboard]：是否自动监听剪贴板并弹窗提示剪藏（默认开启）
 */
data class ClipperSettings(
    val enabled: Boolean = true,
    val clipImages: Boolean = true,
    val clipVideos: Boolean = true,
    val clipAudios: Boolean = true,
    val autoTranscribeAudio: Boolean = false,
    val autoTranscribeVideo: Boolean = false,
    val autoWatchClipboard: Boolean = true,
)

object ClipperSettingsStore {
    private const val PREFS_NAME = "wantnote_clipper_settings"
    private const val KEY_ENABLED = "clipper_enabled"
    private const val KEY_IMAGES = "clip_images"
    private const val KEY_VIDEOS = "clip_videos"
    private const val KEY_AUDIOS = "clip_audios"
    private const val KEY_AUTO_TRANSCRIBE_AUDIO = "auto_transcribe_audio"
    private const val KEY_AUTO_TRANSCRIBE_VIDEO = "auto_transcribe_video"
    private const val KEY_AUTO_WATCH_CLIPBOARD = "auto_watch_clipboard"

    @Volatile
    private var initialized = false
    private val _flow = MutableStateFlow(ClipperSettings())

    fun observe(context: Context): StateFlow<ClipperSettings> {
        ensureLoaded(context)
        return _flow.asStateFlow()
    }

    fun load(context: Context): ClipperSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ClipperSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            clipImages = prefs.getBoolean(KEY_IMAGES, true),
            clipVideos = prefs.getBoolean(KEY_VIDEOS, true),
            clipAudios = prefs.getBoolean(KEY_AUDIOS, true),
            autoTranscribeAudio = prefs.getBoolean(KEY_AUTO_TRANSCRIBE_AUDIO, false),
            autoTranscribeVideo = prefs.getBoolean(KEY_AUTO_TRANSCRIBE_VIDEO, false),
            autoWatchClipboard = prefs.getBoolean(KEY_AUTO_WATCH_CLIPBOARD, true),
        )
    }

    private fun ensureLoaded(context: Context) {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    _flow.value = load(context)
                    initialized = true
                }
            }
        }
    }

    fun save(context: Context, settings: ClipperSettings) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_IMAGES, settings.clipImages)
            .putBoolean(KEY_VIDEOS, settings.clipVideos)
            .putBoolean(KEY_AUDIOS, settings.clipAudios)
            .putBoolean(KEY_AUTO_TRANSCRIBE_AUDIO, settings.autoTranscribeAudio)
            .putBoolean(KEY_AUTO_TRANSCRIBE_VIDEO, settings.autoTranscribeVideo)
            .putBoolean(KEY_AUTO_WATCH_CLIPBOARD, settings.autoWatchClipboard)
            .apply()
        initialized = true
        _flow.value = settings
        // 0.29.1：总开关变更时同步更新桌面 App Shortcuts
        AppShortcutsManager.sync(context, settings.enabled)
    }

    fun update(context: Context, transform: (ClipperSettings) -> ClipperSettings) {
        val current = load(context)
        save(context, transform(current))
    }
}
