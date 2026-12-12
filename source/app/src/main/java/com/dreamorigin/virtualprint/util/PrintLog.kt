package com.dreamorigin.virtualprint.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 把关键步骤写到 cache/print.log，OPPO 过滤 logcat 时也能靠文件取证 */
object PrintLog {

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun append(context: Context, message: String, error: Throwable? = null) {
        runCatching {
            val file = File(context.cacheDir, "print.log")
            if (file.exists() && file.length() > 256 * 1024) {
                file.delete()
            }
            val line = buildString {
                append(timeFormat.format(Date()))
                append(' ')
                append(message)
                if (error != null) {
                    append(" | ")
                    append(error.javaClass.simpleName)
                    append(": ")
                    append(error.message)
                }
                append('\n')
            }
            file.appendText(line)
        }
    }
}
