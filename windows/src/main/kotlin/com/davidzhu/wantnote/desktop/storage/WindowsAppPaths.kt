package com.davidzhu.wantnote.desktop.storage

import java.io.File

/**
 * Windows 桌面端目录规范解析器：
 * - 数据目录：%APPDATA%\WantNote（非 Windows 回退至 ~/.wantnote）
 * - 缓存目录：%LOCALAPPDATA%\WantNote\cache
 */
object WindowsAppPaths {
    fun dataRoot(
        env: Map<String, String> = System.getenv(),
        userHome: String = System.getProperty("user.home", "."),
        osName: String = System.getProperty("os.name", ""),
    ): File {
        val isWindows = osName.contains("win", ignoreCase = true)
        val base = if (isWindows) {
            val appData = env["APPDATA"]?.takeIf { it.isNotBlank() }
            if (appData != null) File(appData, "WantNote") else File(userHome, "AppData/Roaming/WantNote")
        } else {
            File(userHome, ".wantnote")
        }
        return base
    }

    fun cacheRoot(
        env: Map<String, String> = System.getenv(),
        userHome: String = System.getProperty("user.home", "."),
        osName: String = System.getProperty("os.name", ""),
    ): File {
        val isWindows = osName.contains("win", ignoreCase = true)
        return if (isWindows) {
            val localAppData = env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }
            if (localAppData != null) {
                File(localAppData, "WantNote/cache")
            } else {
                File(userHome, "AppData/Local/WantNote/cache")
            }
        } else {
            File(userHome, ".cache/wantnote")
        }
    }

    fun notesDir(root: File = dataRoot()): File = File(root, "notes").apply { mkdirs() }
    fun mediaDir(root: File = dataRoot()): File = File(root, "media").apply { mkdirs() }
    fun fontsDir(root: File = dataRoot()): File = File(root, "fonts").apply { mkdirs() }
}
