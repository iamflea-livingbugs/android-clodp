package com.dreamorigin.virtualprint.print

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.util.PrintLog

/**
 * 打印流程期间的前台保活服务。
 *
 * 部分厂商系统（如 ColorOS）会在打印对话框关闭后立刻冻结/断开打印服务，
 * 导致系统渲染完 PDF 后无法把任务交付给 VirtualPrintService。
 * 这里用一个前台服务把进程保活，保证交付时进程仍在运行、能被立刻唤醒。
 */
class PrintKeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "print_keepalive"
        private const val NOTIFICATION_ID = 0x5052
        private const val TIMEOUT_MS = 120_000L

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, PrintKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { PrintLog.append(context, "保活服务启动失败", it) }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PrintKeepAliveService::class.java))
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopSelf() }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_print)
            .setContentTitle("虚拟打印")
            .setContentText("正在处理打印任务…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        handler.postDelayed(timeout, TIMEOUT_MS)
        PrintLog.append(this, "保活服务启动")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, TIMEOUT_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        PrintLog.append(this, "保活服务停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "打印保活",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "打印进行时保持后台运行"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }
}
