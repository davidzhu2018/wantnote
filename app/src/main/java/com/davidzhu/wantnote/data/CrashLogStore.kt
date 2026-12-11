package com.davidzhu.wantnote.data

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.43.2：轻量级崩溃日志留存器。
 * 发生未捕获异常时将完整堆栈写入应用私有目录 `last_crash.txt`，再交由系统默认处理器，
 * 便于实测定位偶发闪退的精确异常栈。
 */
object CrashLogStore {
    private const val FILE_NAME = "last_crash.txt"

    @Volatile
    private var installed = false

    fun install(context: Context, versionName: String, versionCode: Int) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val appCtx = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val sw = StringWriter()
                    throwable.printStackTrace(PrintWriter(sw))
                    val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                    val report = buildString {
                        appendLine("Time: $ts")
                        appendLine("Version: $versionName ($versionCode)")
                        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
                        appendLine("Thread: ${thread.name}")
                        appendLine("---")
                        append(sw.toString())
                    }
                    File(appCtx.filesDir, FILE_NAME).writeText(report, Charsets.UTF_8)
                }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun readLastCrash(context: Context): String? = runCatching {
        val f = File(context.applicationContext.filesDir, FILE_NAME)
        if (f.exists() && f.length() > 0L) f.readText(Charsets.UTF_8) else null
    }.getOrNull()

    fun clear(context: Context) {
        runCatching { File(context.applicationContext.filesDir, FILE_NAME).delete() }
    }
}
