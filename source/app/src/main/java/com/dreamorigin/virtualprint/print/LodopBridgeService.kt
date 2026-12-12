package com.dreamorigin.virtualprint.print

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.data.LodopJobStore
import com.dreamorigin.virtualprint.ui.LodopPreviewActivity
import com.dreamorigin.virtualprint.util.Notifier
import com.dreamorigin.virtualprint.util.PrintLog
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/** 供界面观察的服务状态 */
object LodopBridgeState {
    var running by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var lastJobName by mutableStateOf<String?>(null)
}

/**
 * LODOP 网页打印桥。
 *
 * 网页中的 LodopFuncs.js 在 Chrome/Edge 这类浏览器里会尝试加载
 * http://localhost:8000/CLodopfuncs.js，加载失败就提示「本机未安装Lodop控件」。
 * 这里在手机本地监听 8000 端口，返回自己实现的兼容层 JS，
 * 从而让网页认为打印控件已安装，并把打印内容交给我们预览、保存或打印。
 */
class LodopBridgeService : Service() {

    companion object {
        const val PORT = 8000
        private const val CHANNEL_ID = "lodop_bridge"
        private const val NOTIFICATION_ID = 0x5054
        private const val PREFS = "lodop_bridge"
        private const val KEY_ENABLED = "enabled"
        private const val ASSET_SHIM = "lodop_shim.js"
        private const val ASSET_FONT_DIR = "fonts"

        fun isEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        }

        fun start(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, true).apply()
            runCatching {
                val intent = Intent(context, LodopBridgeService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { PrintLog.append(context, "LODOP 桥启动失败", it) }
        }

        fun stop(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, false).apply()
            runCatching {
                context.stopService(Intent(context, LodopBridgeService::class.java))
            }
        }

        private const val ACTION_DISMISS_BANNER = "com.dreamorigin.virtualprint.DISMISS_BANNER"

        /** 预览页打开后收起悬浮提示 */
        fun dismissBanner(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, LodopBridgeService::class.java)
                        .setAction(ACTION_DISMISS_BANNER)
                )
            }
        }
    }

    private val serverSockets = java.util.Collections.synchronizedList(mutableListOf<ServerSocket>())

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    @Volatile
    private var started = false

    @Volatile
    private var shimBytes: ByteArray? = null

    private var bannerView: View? = null
    private var bannerParams: WindowManager.LayoutParams? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISMISS_BANNER) {
            dismissBanner()
            return START_STICKY
        }
        startServer()
        return START_STICKY
    }

    override fun onDestroy() {
        mainHandler.post { LodopBridgeState.running = false }
        mainHandler.post { dismissBanner() }
        synchronized(serverSockets) {
            serverSockets.forEach { runCatching { it.close() } }
            serverSockets.clear()
        }
        started = false
        PrintLog.append(this, "LODOP 桥停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 本地 HTTP 服务 ----------------

    private fun startServer() {
        if (started) return
        started = true
        Thread({
            val bound = ArrayList<ServerSocket>()
            for (address in listOf("127.0.0.1", "::1")) {
                try {
                    val socket = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName(address), PORT), 20)
                    }
                    bound.add(socket)
                    serverSockets.add(socket)
                    Thread({ acceptLoop(socket) }, "lodop-accept").apply { isDaemon = true }.start()
                } catch (t: Throwable) {
                    PrintLog.append(this, "LODOP 监听 $address:$PORT 失败", t)
                }
            }
            if (bound.isEmpty()) {
                started = false
                mainHandler.post {
                    LodopBridgeState.error = "端口 $PORT 被占用"
                    LodopBridgeState.running = false
                }
                return@Thread
            }
            mainHandler.post {
                LodopBridgeState.error = null
                LodopBridgeState.running = true
            }
            PrintLog.append(this, "LODOP 桥已监听端口 $PORT（${bound.size} 个地址）")
        }, "lodop-server").apply { isDaemon = true }.start()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (t: Throwable) {
                break
            }
            Thread({ handleClient(client) }, "lodop-http").apply { isDaemon = true }.start()
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 20_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')

            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val index = line.indexOf(':')
                if (index > 0) {
                    headers[line.substring(0, index).trim().lowercase()] =
                        line.substring(index + 1).trim()
                }
            }

            val body: ByteArray = if (headers["transfer-encoding"]?.contains("chunked", true) == true) {
                readChunked(input)
            } else {
                readExactly(input, headers["content-length"]?.toIntOrNull() ?: 0)
            }

            if (method == "OPTIONS") {
                respond(output, 204, "text/plain; charset=utf-8", ByteArray(0))
                return
            }

            when {
                path.equals("/clodopfuncs.js", ignoreCase = true) -> {
                    val shim = loadShim()
                    if (shim == null) {
                        respondText(output, 500, "shim missing")
                    } else {
                        respond(output, 200, "application/javascript; charset=utf-8", shim)
                    }
                }

                path.equals("/lodop/capture", ignoreCase = true) && method == "POST" -> {
                    handleCapture(output, String(body, Charsets.UTF_8))
                }

                path.equals("/lodop/log", ignoreCase = true) -> {
                    if (method == "POST") {
                        appendCallLog(String(body, Charsets.UTF_8))
                        respondText(output, 200, "ok")
                    } else {
                        respondText(output, 200, readCallLog())
                    }
                }

                path == "/" || path.equals("/status", ignoreCase = true) -> {
                    respond(output, 200, "text/html; charset=utf-8", statusPage().toByteArray())
                }

                path.startsWith("/fonts/", ignoreCase = true) -> {
                    val name = path.substringAfterLast('/')
                    val font = loadFont(name)
                    if (font == null) {
                        respondText(output, 404, "not found")
                    } else {
                        val type = if (name.endsWith(".woff2", ignoreCase = true)) "font/woff2" else "font/ttf"
                        respond(output, 200, type, font)
                    }
                }

                else -> respondText(output, 404, "not found")
            }
        } catch (t: Throwable) {
            PrintLog.append(this, "LODOP 请求处理失败", t)
        } finally {
            runCatching { client.close() }
        }
    }

    private fun handleCapture(output: OutputStream, raw: String) {
        val file = LodopJobStore.save(this, raw)
        if (file == null) {
            PrintLog.append(this, "LODOP 捕获内容为空")
            respondText(output, 400, "empty")
            return
        }
        val job = LodopJobStore.load(file)
        val name = job?.name ?: "网页打印"
        PrintLog.append(this, "LODOP 捕获: $name, ${job?.pages?.size ?: 0} 页, ${raw.length} 字节")

        respondText(output, 200, "ok")
        Notifier.notifyLodopReady(this, file, name)
        mainHandler.post {
            LodopBridgeState.lastJobName = name
            runCatching {
                startActivity(
                    LodopPreviewActivity.intent(this, file)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            // 系统可能禁止后台直接弹 Activity，再补一个悬浮提示，确保用户看得到
            showReadyBanner(file)
        }
    }

    /** 悬浮提示：HTTP 线程调用，内部切主线程 */
    private fun showReadyBanner(file: java.io.File) {
        if (!Settings.canDrawOverlays(this)) return
        mainHandler.post {
            dismissBanner()
            val manager = getSystemService(WindowManager::class.java) ?: return@post
            val view = TextView(this).apply {
                text = "打印内容已就绪，点此预览"
                setTextColor(Color.WHITE)
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(56, 30, 56, 30)
                background = GradientDrawable().apply {
                    cornerRadius = 64f
                    setColor(0xFF2F6FED.toInt())
                }
                elevation = 16f
                setOnClickListener {
                    dismissBanner()
                    runCatching {
                        startActivity(
                            LodopPreviewActivity.intent(this@LodopBridgeService, file)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 140
            }
            runCatching {
                manager.addView(view, params)
                bannerView = view
                bannerParams = params
                mainHandler.postDelayed({ dismissBanner() }, 12_000)
            }
        }
    }

    private fun dismissBanner() {
        val view = bannerView ?: return
        bannerView = null
        runCatching {
            val manager = getSystemService(WindowManager::class.java)
            manager?.removeViewImmediate(view)
        }
        bannerParams = null
    }

    private fun loadShim(): ByteArray? {
        shimBytes?.let { return it }
        return runCatching {
            assets.open(ASSET_SHIM).use { it.readBytes() }.also { shimBytes = it }
        }.getOrNull()
    }

    private val fontCache = HashMap<String, ByteArray>()

    private fun loadFont(name: String): ByteArray? {
        if (name.isEmpty() || !name.matches(Regex("[A-Za-z0-9_.-]+"))) return null
        fontCache[name]?.let { return it }
        return runCatching {
            assets.open("$ASSET_FONT_DIR/$name").use { it.readBytes() }
                .also { bytes -> fontCache[name] = bytes }
        }.getOrNull()
    }

    // ---------------- 日志 ----------------

    private fun logFile(): File = File(cacheDir, "lodop_calls.log")

    private fun appendCallLog(line: String) {
        runCatching {
            val file = logFile()
            if (file.exists() && file.length() > 512 * 1024) file.delete()
            file.appendText(line.take(2000) + "\n")
        }
    }

    private fun readCallLog(): String {
        val file = logFile()
        if (!file.exists()) return "暂无日志"
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        return lines.takeLast(800).joinToString("\n")
    }

    // ---------------- 自检页 ----------------

    private fun statusPage(): String {
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>虚拟打印 · LODOP 通道</title>
<style>
  body{font-family:-apple-system,"Microsoft YaHei",sans-serif;margin:0;padding:20px;background:#f6f7f9;color:#1b1b1f}
  .card{background:#fff;border-radius:12px;padding:18px;margin-bottom:14px;box-shadow:0 1px 4px rgba(0,0,0,.08)}
  h1{font-size:20px;margin:0 0 6px}
  h2{font-size:15px;margin:0 0 8px}
  p,li{font-size:14px;line-height:1.7;color:#444;margin:6px 0}
  code{background:#eef0f4;padding:1px 5px;border-radius:4px}
  button{font-size:15px;padding:10px 16px;border-radius:8px;border:0;background:#2f6fed;color:#fff}
  .ok{color:#1a7f37}
</style>
</head>
<body>
<div class="card">
  <h1>虚拟打印 · LODOP 通道</h1>
  <p class="ok">服务运行中：<code>http://localhost:8000</code></p>
  <p>网页访问这里能打开，说明手机本地服务正常。</p>
</div>
<div class="card">
  <h2>通道自检</h2>
  <p>点下面的按钮会模拟网页打印一张 A4 测试页，随后应弹出自定义预览。</p>
  <button onclick="selfTest()">测试打印</button>
  <p id="hint" style="color:#1a7f37;font-weight:600;margin-top:12px"></p>
  <p style="color:#888;font-size:13px">系统限制 App 在后台直接弹窗，若没有自动打开预览，请下拉通知栏点「网页打印内容已就绪」。</p>
</div>
<div class="card">
  <h2>指令日志</h2>
  <p>网页调用过的 LODOP 指令都会记录。<a href="/lodop/log">查看日志</a></p>
</div>
<script src="/CLodopfuncs.js"></script>
<script>
function selfTest() {
  LODOP.PRINT_INIT('LODOP 自检');
  LODOP.SET_PRINT_PAGESIZE(1, 0, 0, 'A4');
  LODOP.SET_PRINT_STYLE('FontSize', 18);
  LODOP.ADD_PRINT_TEXT(30, 30, 400, 40, '虚拟打印 · LODOP 通道自检');
  LODOP.SET_PRINT_STYLE('FontSize', 10);
  LODOP.ADD_PRINT_TEXT(90, 30, 500, 30, '时间：' + new Date().toLocaleString());
  LODOP.ADD_PRINT_TEXT(120, 30, 500, 30, '如果你看到这一页，说明网页到手机的通道已经打通。');
  LODOP.ADD_PRINT_RECT(25, 25, 540, 130, 0, 1);
  LODOP.PREVIEW();
  document.getElementById('hint').textContent =
    '已捕获到打印内容，请在通知栏点「网页打印内容已就绪」查看预览。';
}
</script>
</body>
</html>
""".trimIndent()
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "LODOP 网页打印",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "保持网页打印通道运行" }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_print)
        .setContentTitle("虚拟打印")
        .setContentText("网页打印通道已开启（localhost:8000）")
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setOngoing(true)
        .build()

    // ---------------- HTTP 工具 ----------------

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (buffer.size() == 0) null else buffer.toString("UTF-8")
            if (byte == '\n'.code) break
            if (byte == '\r'.code) continue
            buffer.write(byte)
        }
        return buffer.toString("UTF-8")
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val data = ByteArrayOutputStream(length)
        val chunk = ByteArray(8192)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(chunk, 0, minOf(chunk.size, remaining))
            if (read <= 0) break
            data.write(chunk, 0, read)
            remaining -= read
        }
        return data.toByteArray()
    }

    private fun readChunked(input: InputStream): ByteArray {
        val data = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: break
            val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
            if (size == 0) {
                readLine(input)
                break
            }
            data.write(readExactly(input, size))
            readLine(input)
        }
        return data.toByteArray()
    }

    private fun respondText(output: OutputStream, code: Int, text: String) {
        respond(output, code, "text/plain; charset=utf-8", text.toByteArray())
    }

    private fun respond(output: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ')
            append(if (code == 204) "No Content" else if (code == 200) "OK" else "Error")
            append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: *\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray())
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }
}
