package com.dreamorigin.virtualprint.print

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.provider.Settings
import android.util.Log
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.data.PrintTaskStore
import com.dreamorigin.virtualprint.ui.PreviewActivity
import com.dreamorigin.virtualprint.util.Notifier
import com.dreamorigin.virtualprint.util.PrintLog
import java.io.File

/**
 * 系统级虚拟打印服务。
 *
 * 被打印的内容由系统生成 PDF 后通过 PrintJob.getDocument() 交付，
 * 这里把它复制到应用缓存，然后交给预览界面确认并另存。
 */
class VirtualPrintService : PrintService() {

    private companion object {
        const val TAG = "VirtualPrint"
        const val PRINTER_ID = "virtual_print"
    }

    private var session: PrinterDiscoverySession? = null
    private var cachedPrinterId: PrinterId? = null

    override fun onConnected() {
        PrintLog.append(this, "onConnected 服务已连接")
        // 打印流程开始，拉起前台保活，避免系统在交付前冻结进程
        PrintKeepAliveService.start(this)
    }

    override fun onDisconnected() {
        PrintLog.append(this, "onDisconnected 服务断开")
        session = null
    }

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        PrintLog.append(this, "onCreatePrinterDiscoverySession 创建发现会话")
        val discovery = object : PrinterDiscoverySession() {
            override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
                PrintLog.append(this@VirtualPrintService, "onStartPrinterDiscovery")
                publishPrinter()
            }

            override fun onStopPrinterDiscovery() = Unit

            override fun onValidatePrinters(printerIds: MutableList<PrinterId>) {
                PrintLog.append(this@VirtualPrintService, "onValidatePrinters count=${printerIds.size}")
                publishPrinter()
            }

            override fun onStartPrinterStateTracking(printerId: PrinterId) {
                PrintLog.append(this@VirtualPrintService, "onStartPrinterStateTracking")
                publishPrinter()
            }

            override fun onStopPrinterStateTracking(printerId: PrinterId) = Unit

            override fun onDestroy() = Unit
        }
        session = discovery
        return discovery
    }

    private fun publishPrinter() {
        val discovery = session ?: return
        val printerId = cachedPrinterId
            ?: discovery.printers.firstOrNull()?.id
            ?: generatePrinterId(PRINTER_ID).also { cachedPrinterId = it }

        val capabilities = PrinterCapabilitiesInfo.Builder(printerId)
            .setColorModes(
                PrintAttributes.COLOR_MODE_COLOR,
                PrintAttributes.COLOR_MODE_COLOR
            )
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true)
            .addResolution(
                PrintAttributes.Resolution("r300", "300 dpi", 300, 300),
                true
            )
            .build()

        val printer = PrinterInfo.Builder(
            printerId,
            getString(R.string.printer_name),
            PrinterInfo.STATUS_IDLE
        )
            .setCapabilities(capabilities)
            .build()

        discovery.addPrinters(listOf(printer))
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        runCatching { printJob.cancel() }
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        PrintLog.append(this, "onPrintJobQueued 进入")

        // printJob.document 与 printJob.info 都只能在主线程读取
        val descriptor: ParcelFileDescriptor
        val label: String
        try {
            val started = printJob.start()
            PrintLog.append(this, "start() 返回 $started")
            if (!started) throw IllegalStateException("printJob.start() 返回 false")
            val document = printJob.document
                ?: throw IllegalStateException("打印内容为空")
            descriptor = document.data
                ?: throw IllegalStateException("打印内容为空")
            label = printJob.info?.label?.toString()?.ifEmpty { "打印任务" } ?: "打印任务"
            PrintLog.append(this, "取到文档 label=$label")
        } catch (t: Throwable) {
            PrintLog.append(this, "读取打印内容失败", t)
            runCatching { printJob.fail(t.message ?: "读取打印内容失败") }
                .onFailure { PrintLog.append(this, "fail() 也失败", it) }
            return
        }

        Thread {
            val result = runCatching {
                val jobDir = File(cacheDir, "jobs")
                if (!jobDir.exists()) jobDir.mkdirs()
                val target = File(jobDir, "job_" + System.currentTimeMillis() + ".pdf")

                val input = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                input.use { source ->
                    target.outputStream().use { output -> source.copyTo(output) }
                }

                val task = PrintTask(
                    filePath = target.absolutePath,
                    name = label,
                    createdAt = System.currentTimeMillis(),
                    sizeBytes = target.length()
                )
                PrintTaskStore.add(this, task)
                PrintLog.append(this, "复制完成 size=" + target.length())
                task
            }

            // complete / fail 同样只能在主线程调用，否则任务会一直停在「正在打印」
            Handler(Looper.getMainLooper()).post {
                result.onSuccess { task ->
                    val completed = runCatching { printJob.complete() }
                    PrintLog.append(
                        this,
                        "complete() 返回 " + completed.getOrNull() +
                            (completed.exceptionOrNull()?.let { " 异常=" + it.javaClass.simpleName } ?: "")
                    )

                    if (Settings.canDrawOverlays(this)) {
                        val preview = PreviewActivity.intent(this, task)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { startActivity(preview) }
                    }
                    Notifier.notifyReady(this, task)
                    PrintKeepAliveService.stop(this)
                }.onFailure { error ->
                    PrintLog.append(this, "处理打印内容失败", error)
                    runCatching { printJob.fail(error.message ?: "处理打印内容失败") }
                        .onSuccess { PrintLog.append(this, "fail() 成功") }
                        .onFailure { PrintLog.append(this, "fail() 失败", it) }
                    PrintKeepAliveService.stop(this)
                }
            }
        }.start()
    }
}
