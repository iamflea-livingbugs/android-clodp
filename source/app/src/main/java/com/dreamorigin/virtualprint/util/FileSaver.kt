package com.dreamorigin.virtualprint.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FileSaver {

    private const val IMAGE_WIDTH = 1654

    /** 系统保存对话框里建议的文件名 */
    fun suggestedPdfName(displayName: String): String {
        return sanitize(displayName) + "_" + timestamp() + ".pdf"
    }

    /** 写入用户在系统保存对话框中选择的 PDF 文件 */
    fun writePdfToUri(context: Context, source: File, uri: Uri) {
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException("无法写入所选文件")
        output.use { out -> source.inputStream().use { it.copyTo(out) } }
    }

    /** 把每一页写成 PNG，保存到用户选择的文件夹 */
    fun writeImagesToTree(context: Context, source: File, displayName: String, treeUri: Uri): Int {
        val directory = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalStateException("无法访问所选文件夹")

        val descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (t: Throwable) {
            runCatching { descriptor.close() }
            throw t
        }
        var saved = 0
        try {
            val total = renderer.pageCount
            val base = sanitize(displayName) + "_" + timestamp()
            for (index in 0 until total) {
                val page = renderer.openPage(index)
                try {
                    val scale = IMAGE_WIDTH.toFloat() / page.width.toFloat()
                    val width = IMAGE_WIDTH
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    val name = if (total == 1) {
                        base + ".png"
                    } else {
                        base + "_p" + (index + 1) + ".png"
                    }
                    val target = directory.createFile("image/png", name)
                        ?: throw IllegalStateException("无法在所选文件夹创建图片")
                    val output = context.contentResolver.openOutputStream(target.uri, "wt")
                        ?: throw IllegalStateException("无法写入所选文件夹")
                    output.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                    saved++
                } finally {
                    runCatching { page.close() }
                }
            }
        } finally {
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
        return saved
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_')
        return if (cleaned.isEmpty()) "print" else cleaned.take(40)
    }

    private fun timestamp(): String {
        return SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
    }
}
