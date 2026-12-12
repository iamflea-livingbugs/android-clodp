package com.dreamorigin.virtualprint.print

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.data.PrintTaskStore
import com.dreamorigin.virtualprint.ui.PreviewActivity
import com.dreamorigin.virtualprint.util.Notifier
import com.dreamorigin.virtualprint.util.PrintLog
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * 本机虚拟打印机：把手机自己伪装成一台 WiFi/IPP 打印机。
 *
 * 荣耀等系统只认 mDNS 广播出来的网络打印机，第三方 PrintService 不会被查询。
 * 这里用 NsdManager 广播 _ipp._tcp，并内置一个最小的 IPP 服务器接收打印内容，
 * 收到文档后保存到应用内、弹出预览并发通知，从而完全不需要电脑参与。
 */
class IppPrinterService : Service() {

    companion object {
        const val PORT = 8636

        private const val CHANNEL_ID = "ipp_printer"
        private const val NOTIFICATION_ID = 0x5053
        private const val SERVICE_TYPE = "_ipp._tcp."
        private const val SERVICE_NAME = "DSG Virtual Printer"
        // 对外声明的机型
        private const val SPOOF_MODEL = "DSG Virtual Printer"
        // mDNS TXT 的 UUID 与 IPP printer-uuid 必须一致，否则 OPPO 会判 UUID mismatch 丢弃打印机
        private const val PRINTER_UUID = "00000001-0000-1000-8000-aabbccddeeff"
        private const val PREFS = "ipp_printer"
        private const val KEY_ENABLED = "enabled"

        fun isEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        }

        fun start(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, true).apply()
            runCatching {
                val intent = Intent(context, IppPrinterService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { PrintLog.append(context, "虚拟打印机服务启动失败", it) }
        }

        fun stop(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, false).apply()
            runCatching {
                context.stopService(Intent(context, IppPrinterService::class.java))
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var registrationListener: NsdManager.RegistrationListener? = null

    private val jobCounter = AtomicInteger(1)

    @Volatile
    private var lastJobId = 1

    @Volatile
    private var currentJobName = "print"

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        startServer()
        registerMdns()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startServer()
        if (registrationListener == null) registerMdns()
        return START_STICKY
    }

    override fun onDestroy() {
        IppPrinterState.running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        registrationListener?.let { listener ->
            runCatching {
                getSystemService(NsdManager::class.java)?.unregisterService(listener)
            }
        }
        registrationListener = null
        PrintLog.append(this, "虚拟打印机服务停止")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- mDNS 广播 ----------------

    private fun registerMdns() {
        if (registrationListener != null) return
        val nsd = getSystemService(NsdManager::class.java) ?: return
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = SERVICE_TYPE
            port = PORT
            val props = mapOf(
                "txtvers" to "1",
                "rp" to "ipp/print",
                "qtotal" to "1",
                "priority" to "40",
                "ty" to SPOOF_MODEL,
                "product" to "($SPOOF_MODEL)",
                "note" to SPOOF_MODEL,
                "pdl" to "application/pdf,image/urf,image/jpeg",
                "adminurl" to "http://${localIp()}:$PORT/",
                "usb_MFG" to "DSG",
                "usb_MDL" to SPOOF_MODEL,
                "Color" to "T",
                "Duplex" to "F",
                "kind" to "document",
                "mopria-certified" to "2.1",
                "URF" to "W8,SRGB24,RS200-600,PQ3-4-5,IS1-4-20,MT1-3-4-5,DM3,CP1,OB9,OFU0,IFU0,V1.5",
                "print_wfds" to "T",
                "UUID" to PRINTER_UUID
            )
            props.forEach { (key, value) ->
                runCatching { setAttribute(key, value) }
            }
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                PrintLog.append(
                    this@IppPrinterService,
                    "mDNS 已注册: ${serviceInfo.serviceName} port=$PORT ip=${localIp()}"
                )
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                PrintLog.append(this@IppPrinterService, "mDNS 注册失败 code=$errorCode")
                registrationListener = null
                if (IppPrinterState.running) {
                    handler.postDelayed({ if (IppPrinterState.running) registerMdns() }, 3000)
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                registrationListener = null
                PrintLog.append(this, "mDNS registerService 异常", it)
            }
    }

    // ---------------- HTTP / IPP 服务器 ----------------

    private fun startServer() {
        if (acceptThread != null) return
        acceptThread = Thread({
            try {
                val socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT), 20)
                }
                serverSocket = socket
                handler.post {
                    IppPrinterState.running = true
                    IppPrinterState.address = "http://${localIp()}:$PORT"
                }
                PrintLog.append(this, "IPP 已监听 0.0.0.0:$PORT")
                while (!socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (t: Throwable) {
                        break
                    }
                    Thread({ handleClient(client) }, "ipp-client").apply { isDaemon = true }.start()
                }
            } catch (t: Throwable) {
                PrintLog.append(this, "IPP 服务启动失败", t)
                handler.post { IppPrinterState.running = false }
                acceptThread = null
            }
        }, "ipp-server").apply { isDaemon = true }
        acceptThread?.start()
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 60_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val headerText = readHeaders(input)
            if (headerText.isEmpty()) return
            PrintLog.append(this, "HTTP 请求: " + headerText.replace("\r\n", " | ").take(500))

            val headers = headerText.split("\r\n").drop(1).mapNotNull { line ->
                val index = line.indexOf(':')
                if (index <= 0) null
                else line.substring(0, index).trim().lowercase() to line.substring(index + 1).trim()
            }.toMap()

            if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                output.flush()
            }

            val body = if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                readChunked(input)
            } else {
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                readExactly(input, length)
            }

            if (body.size < 8) {
                output.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                output.flush()
                return
            }

            val response = buildResponse(body)
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/ipp\r\n" +
                "Content-Length: ${response.size}\r\n" +
                "Connection: close\r\n\r\n"
            PrintLog.append(this, "HTTP 准备响应 ${response.size} 字节")
            output.write(header.toByteArray())
            output.write(response)
            output.flush()
            PrintLog.append(this, "HTTP 响应已发送")
        } catch (t: Throwable) {
            PrintLog.append(this, "IPP 请求处理失败", t)
        } finally {
            runCatching { client.close() }
        }
    }

    /** 读取 HTTP 头（包括结尾的空行），返回原始文本 */
    private fun readHeaders(input: InputStream): String {
        val out = ByteArrayOutputStream()
        var last4 = 0
        while (out.size() < 64 * 1024) {
            val byte = input.read()
            if (byte == -1) break
            out.write(byte)
            last4 = (last4 shl 8) or byte
            if (last4 == 0x0D0A0D0A) break
        }
        return out.toString("ISO-8859-1")
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length <= 1024) {
            val byte = input.read()
            if (byte == -1) return if (sb.isEmpty()) null else sb.toString()
            if (byte == '\n'.code) {
                if (sb.isNotEmpty() && sb.last() == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(byte.toChar())
        }
        return sb.toString()
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readLine(input) ?: break
            val size = line.trim().substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) {
                // 消费 trailer 直到空行
                while (true) {
                    val trailer = readLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            copyExactly(input, out, size)
            readLine(input) // 每块结尾的 CRLF
        }
        return out.toByteArray()
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        val out = ByteArrayOutputStream(length)
        copyExactly(input, out, length)
        return out.toByteArray()
    }

    private fun copyExactly(input: InputStream, out: OutputStream, length: Int) {
        var remaining = length
        val buffer = ByteArray(16 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) break
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    // ---------------- IPP 编解码 ----------------

    private fun buildResponse(body: ByteArray): ByteArray {
        val version = body.copyOfRange(0, 2)
        val op = ((body[2].toInt() and 0xFF) shl 8) or (body[3].toInt() and 0xFF)
        val requestId = body.copyOfRange(4, 8)
        PrintLog.append(this, "IPP op=0x${op.toString(16)} len=${body.size}")

        return when (op) {
            0x000B -> buildGetPrinterAttributes(version, requestId)
            0x0004 -> buildOk(version, requestId)
            0x0002, 0x0006 -> {
                val jobId = jobCounter.getAndIncrement()
                lastJobId = jobId
                val name = findAttribute(body, "job-name")?.let {
                    String(it, Charsets.UTF_8).trim()
                }?.takeIf { it.isNotEmpty() }
                currentJobName = name ?: "print"
                val offset = findDocumentOffset(body)
                if (offset < body.size) {
                    deliverDocument(body.copyOfRange(offset, body.size), name)
                }
                buildJobResponse(version, requestId, jobId, includeDetails = false)
            }
            0x0005 -> {
                val jobId = jobCounter.getAndIncrement()
                lastJobId = jobId
                buildJobResponse(version, requestId, jobId, includeDetails = false)
            }
            0x000A, 0x0009 -> {
                val requested = findAttribute(body, "job-id")?.let { value ->
                    if (value.size >= 4) {
                        ((value[0].toInt() and 0xFF) shl 24) or
                            ((value[1].toInt() and 0xFF) shl 16) or
                            ((value[2].toInt() and 0xFF) shl 8) or
                            (value[3].toInt() and 0xFF)
                    } else null
                }
                buildJobResponse(version, requestId, requested ?: lastJobId, includeDetails = true)
            }
            else -> buildOk(version, requestId)
        }
    }

    /** 从 IPP 属性区找到文档起始位置（0x03 之后） */
    private fun findDocumentOffset(body: ByteArray): Int {
        var i = 8
        while (i < body.size) {
            val tag = body[i].toInt() and 0xFF
            if (tag == 0x03) return i + 1
            if (tag < 0x10) {
                i += 1
                continue
            }
            if (i + 3 > body.size) break
            val nameLength = ((body[i + 1].toInt() and 0xFF) shl 8) or (body[i + 2].toInt() and 0xFF)
            i += 3 + nameLength
            if (i + 2 > body.size) break
            val valueLength = ((body[i].toInt() and 0xFF) shl 8) or (body[i + 1].toInt() and 0xFF)
            i += 2 + valueLength
        }
        return body.size
    }

    /** 在属性区中查找指定属性的值 */
    private fun findAttribute(body: ByteArray, target: String): ByteArray? {
        var i = 8
        var currentName = ""
        while (i < body.size) {
            val tag = body[i].toInt() and 0xFF
            if (tag == 0x03) break
            if (tag < 0x10) {
                i += 1
                continue
            }
            if (i + 3 > body.size) break
            val nameLength = ((body[i + 1].toInt() and 0xFF) shl 8) or (body[i + 2].toInt() and 0xFF)
            i += 3
            if (i + nameLength > body.size) break
            if (nameLength > 0) {
                currentName = String(body, i, nameLength, Charsets.UTF_8)
            }
            i += nameLength
            if (i + 2 > body.size) break
            val valueLength = ((body[i].toInt() and 0xFF) shl 8) or (body[i + 1].toInt() and 0xFF)
            i += 2
            if (i + valueLength > body.size) break
            if (currentName == target) return body.copyOfRange(i, i + valueLength)
            i += valueLength
        }
        return null
    }

    private fun head(version: ByteArray, status: Int, requestId: ByteArray): ByteArray {
        return version + byteArrayOf((status shr 8).toByte(), status.toByte()) + requestId
    }

    private fun attr(tag: Int, name: String, value: ByteArray): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(tag)
        out.write((nameBytes.size shr 8) and 0xFF)
        out.write(nameBytes.size and 0xFF)
        out.write(nameBytes)
        out.write((value.size shr 8) and 0xFF)
        out.write(value.size and 0xFF)
        out.write(value)
        return out.toByteArray()
    }

    private fun attr(tag: Int, name: String, value: String): ByteArray {
        return attr(tag, name, value.toByteArray(Charsets.UTF_8))
    }

    private fun attrMore(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        out.write(0)
        out.write(0)
        out.write((value.size shr 8) and 0xFF)
        out.write(value.size and 0xFF)
        out.write(value)
        return out.toByteArray()
    }

    private fun attrMore(tag: Int, value: String): ByteArray {
        return attrMore(tag, value.toByteArray(Charsets.UTF_8))
    }

    private fun int32(value: Int): ByteArray {
        return byteArrayOf(
            (value shr 24).toByte(),
            (value shr 16).toByte(),
            (value shr 8).toByte(),
            value.toByte()
        )
    }

    private fun operationGroup(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x01)
        out.write(attr(0x47, "attributes-charset", "utf-8"))
        out.write(attr(0x48, "attributes-natural-language", "en"))
        return out.toByteArray()
    }

    private fun printerAttributesGroup(): ByteArray {
        val ip = localIp()
        val out = ByteArrayOutputStream()
        out.write(0x04)
        out.write(attr(0x42, "printer-name", SERVICE_NAME))
        out.write(attr(0x42, "printer-info", SERVICE_NAME))
        out.write(attr(0x42, "printer-make-and-model", SPOOF_MODEL))
        out.write(attr(0x42, "printer-dns-sd-name", SERVICE_NAME))
        out.write(attr(0x42, "printer-location", "DreamOrigin"))
        out.write(attr(0x42, "printer-state-message", "Ready"))
        out.write(attr(0x45, "printer-uuid", "urn:uuid:$PRINTER_UUID"))
        out.write(attr(0x45, "printer-uri-supported", "ipp://$ip:$PORT/ipp/print"))
        out.write(attr(0x45, "printer-more-info", "http://$ip:$PORT/"))
        out.write(attr(0x42, "printer-device-id", "MFG:DSG;MDL:$SPOOF_MODEL;CMD:PDF,URF,JPEG;"))
        out.write(attr(0x44, "uri-security-supported", "none"))
        out.write(attr(0x44, "uri-authentication-supported", "none"))
        out.write(attr(0x23, "printer-state", int32(3)))
        out.write(attr(0x44, "printer-state-reasons", "none"))
        out.write(attr(0x22, "printer-is-accepting-jobs", byteArrayOf(1)))
        out.write(attr(0x21, "queued-job-count", int32(0)))
        out.write(attr(0x21, "printer-up-time", int32(1)))
        out.write(attr(0x44, "ipp-versions-supported", "1.1"))
        out.write(attrMore(0x44, "2.0"))
        out.write(attr(0x47, "charset-configured", "utf-8"))
        out.write(attr(0x47, "charset-supported", "utf-8"))
        out.write(attrMore(0x47, "us-ascii"))
        out.write(attr(0x48, "natural-language-configured", "en"))
        out.write(attr(0x48, "generated-natural-language-supported", "en"))
        out.write(attrMore(0x48, "zh-cn"))
        out.write(attr(0x22, "multiple-document-jobs-supported", byteArrayOf(0)))
        out.write(attr(0x44, "compression-supported", "none"))
        out.write(attr(0x44, "job-creation-attributes-supported", "media"))
        out.write(attrMore(0x44, "copies"))
        out.write(attrMore(0x44, "sides"))
        out.write(attrMore(0x44, "print-color-mode"))
        out.write(attrMore(0x44, "printer-resolution"))
        out.write(attrMore(0x44, "orientation-requested"))

        // 纸张：关键字列表 + 结构化尺寸
        out.write(attr(0x44, "media-supported", "iso_a4_210x297mm"))
        out.write(attrMore(0x44, "na_letter_8.5x11in"))
        out.write(attrMore(0x44, "na_legal_8.5x14in"))
        out.write(attr(0x44, "media-default", "iso_a4_210x297mm"))
        out.write(attr(0x44, "media-ready", "iso_a4_210x297mm"))
        out.write(attr(0x44, "media-source-supported", "auto"))
        out.write(attr(0x44, "media-type-supported", "stationery"))

        // 分辨率 300x300dpi
        val resolution = byteArrayOf(0, 0, 1, 0x2C, 0, 0, 1, 0x2C, 3)
        out.write(attr(0x32, "printer-resolution-supported", resolution))
        out.write(attrMore(0x32, byteArrayOf(0, 0, 2, 0x58, 0, 0, 2, 0x58, 3)))
        out.write(attr(0x32, "printer-resolution-default", resolution))
        // 单双面
        out.write(attr(0x44, "sides-supported", "one-sided"))
        out.write(attrMore(0x44, "two-sided-long-edge"))
        out.write(attr(0x44, "sides-default", "one-sided"))
        // 色彩
        out.write(attr(0x44, "print-color-mode-supported", "color"))
        out.write(attrMore(0x44, "monochrome"))
        out.write(attr(0x44, "print-color-mode-default", "color"))
        out.write(attr(0x22, "color-supported", byteArrayOf(1)))
        // 缩放
        out.write(attr(0x44, "print-scaling-supported", "auto"))
        out.write(attrMore(0x44, "auto-fit"))
        out.write(attrMore(0x44, "fill"))
        out.write(attrMore(0x44, "fit"))
        out.write(attrMore(0x44, "none"))
        out.write(attr(0x44, "print-scaling-default", "auto"))
        // 装订
        // 装订：finishings 是 enum，不是 keyword
        out.write(attr(0x23, "finishings-supported", int32(3)))
        out.write(attr(0x23, "finishings-default", int32(3)))
        // 打印质量
        out.write(attr(0x23, "print-quality-supported", int32(4)))
        out.write(attrMore(0x23, int32(5)))
        out.write(attr(0x23, "print-quality-default", int32(4)))
        // 文档格式
        out.write(attr(0x49, "document-format-default", "application/pdf"))
        out.write(attr(0x49, "document-format-supported", "application/pdf"))
        out.write(attrMore(0x49, "image/urf"))
        out.write(attrMore(0x49, "image/jpeg"))
        // 支持的操作
        out.write(attr(0x23, "operations-supported", int32(0x0002)))
        for (op in intArrayOf(0x0004, 0x0005, 0x0006, 0x0008, 0x0009, 0x000A, 0x000B)) {
            out.write(attrMore(0x23, int32(op)))
        }
        out.write(attr(0x44, "pdl-override-supported", "attempted"))
        return out.toByteArray()
    }

    private fun buildGetPrinterAttributes(version: ByteArray, requestId: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(head(version, 0x0000, requestId))
        out.write(operationGroup())
        out.write(printerAttributesGroup())
        out.write(0x03)
        return out.toByteArray()
    }

    private fun buildOk(version: ByteArray, requestId: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(head(version, 0x0000, requestId))
        out.write(operationGroup())
        out.write(0x03)
        return out.toByteArray()
    }

    private fun buildJobResponse(
        version: ByteArray,
        requestId: ByteArray,
        jobId: Int,
        includeDetails: Boolean
    ): ByteArray {
        val ip = localIp()
        val out = ByteArrayOutputStream()
        out.write(head(version, 0x0000, requestId))
        out.write(operationGroup())
        out.write(0x02)
        out.write(attr(0x21, "job-id", int32(jobId)))
        out.write(attr(0x45, "job-uri", "ipp://$ip:$PORT/ipp/print/$jobId"))
        if (includeDetails) {
            out.write(attr(0x42, "job-name", currentJobName))
        }
        out.write(attr(0x23, "job-state", int32(9)))
        out.write(attr(0x44, "job-state-reasons", "job-completed-successfully"))
        if (includeDetails) {
            out.write(attr(0x49, "document-format", "application/pdf"))
        }
        out.write(0x03)
        return out.toByteArray()
    }

    // ---------------- 收到文档后的处理 ----------------

    private fun deliverDocument(document: ByteArray, jobName: String?) {
        if (document.isEmpty()) return
        val extension = when {
            document.size >= 4 &&
                document[0] == '%'.code.toByte() &&
                document[1] == 'P'.code.toByte() &&
                document[2] == 'D'.code.toByte() &&
                document[3] == 'F'.code.toByte() -> "pdf"
            document.size >= 8 && String(document, 0, 8, Charsets.ISO_8859_1) == "UNIRAST\u0000" -> "urf"
            document.size >= 2 &&
                document[0] == 0xFF.toByte() &&
                document[1] == 0xD8.toByte() -> "jpg"
            document.size >= 4 &&
                document[0] == 0x89.toByte() &&
                document[1] == 'P'.code.toByte() -> "png"
            else -> "bin"
        }

        val directory = File(cacheDir, "jobs").apply { if (!exists()) mkdirs() }
        val target = File(directory, "job_" + System.currentTimeMillis() + "." + extension)
        runCatching { target.writeBytes(document) }.onFailure {
            PrintLog.append(this, "保存打印内容失败", it)
            return
        }

        val displayName = jobName?.takeIf { it.isNotBlank() } ?: "打印任务"
        val task = PrintTask(
            filePath = target.absolutePath,
            name = displayName,
            createdAt = System.currentTimeMillis(),
            sizeBytes = target.length()
        )
        PrintTaskStore.add(this, task)
        PrintLog.append(this, "IPP 收到文档 ${target.name} (${document.size} 字节, $extension)")

        handler.post {
            if (extension == "pdf") {
                Notifier.notifyReady(this, task)
                if (Settings.canDrawOverlays(this)) {
                    val intent = PreviewActivity.intent(this, task)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { startActivity(intent) }
                }
            } else {
                Notifier.notifySaved(
                    this,
                    "已收到打印内容",
                    "格式 $extension，已保存到应用内任务列表",
                    null
                )
            }
        }
    }

    private fun localIp(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                val addresses = networkInterface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (address is Inet4Address && !address.isLoopbackAddress && address.isSiteLocalAddress) {
                        return@runCatching address.hostAddress ?: "127.0.0.1"
                    }
                }
            }
            "127.0.0.1"
        }.getOrDefault("127.0.0.1")
    }

    // ---------------- 前台通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "虚拟打印机",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "在局域网中广播虚拟打印机并接收打印内容"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_print)
        .setContentTitle("虚拟打印机已开启")
        .setContentText("系统打印列表中选择「$SERVICE_NAME」")
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setOngoing(true)
        .build()
}

/** 供界面读取的虚拟打印机状态（Compose 可观察） */
object IppPrinterState {
    var running by mutableStateOf(false)
        internal set

    var address by mutableStateOf("")
        internal set
}
