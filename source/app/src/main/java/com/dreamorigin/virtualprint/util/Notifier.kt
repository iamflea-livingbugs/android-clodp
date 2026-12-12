package com.dreamorigin.virtualprint.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dreamorigin.virtualprint.MainActivity
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.ui.LodopPreviewActivity
import com.dreamorigin.virtualprint.ui.PreviewActivity
import java.io.File

object Notifier {

    private const val CHANNEL_ID = "print_ready"
    private const val ALERT_CHANNEL_ID = "print_alert"
    private const val LODOP_NOTIFICATION_ID = 0x5055

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "打印任务",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "打印内容就绪时提醒预览"
                }
            )
            // 单独的高优先级通道：保证网页打印就绪时能弹横幅提醒
            manager.createNotificationChannel(
                NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "网页打印提醒",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "网页打印内容就绪时立即提醒"
                    enableVibration(true)
                    setShowBadge(true)
                }
            )
        }
    }

    fun notifyReady(context: Context, task: PrintTask) {
        runCatching {
            ensureChannel(context)
            val pendingIntent = PendingIntent.getActivity(
                context,
                task.filePath.hashCode(),
                PreviewActivity.intent(context, task)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle("打印内容已就绪")
                .setContentText(task.name + " · 点击预览并保存")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(context)
                .notify(task.filePath.hashCode(), notification)
        }
    }

    fun notifyLodopReady(context: Context, jobFile: File, name: String) {
        runCatching {
            ensureChannel(context)
            val intent = LodopPreviewActivity.intent(context, jobFile)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val pendingIntent = PendingIntent.getActivity(
                context,
                jobFile.absolutePath.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle("网页打印内容已就绪")
                .setContentText(name + " · 点击预览并保存")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            // 固定 ID：连续打印只保留最新一条提醒
            NotificationManagerCompat.from(context).notify(LODOP_NOTIFICATION_ID, notification)
        }
    }

    fun notifySaved(context: Context, title: String, text: String, uri: android.net.Uri?) {
        runCatching {
            ensureChannel(context)
            val view = uri?.let {
                android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(it, context.contentResolver.getType(it) ?: "*/*")
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } ?: android.content.Intent(context, MainActivity::class.java)
            view.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

            val pendingIntent = PendingIntent.getActivity(
                context,
                (uri?.toString() ?: title).hashCode(),
                view,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_print)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
            NotificationManagerCompat.from(context)
                .notify((uri?.toString() ?: title + text).hashCode(), notification)
        }.onFailure { android.util.Log.e("VirtualPrint", "notifySaved 失败", it) }
    }
}
