package com.dreamorigin.virtualprint.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.data.PrintTaskStore
import com.dreamorigin.virtualprint.util.PrintLog
import java.io.File

/**
 * 接收其他 App 分享进来的 PDF / 图片。
 *
 * 系统打印面板在部分机型上不认第三方打印机（如 ColorOS），
 * 这里提供一个不依赖打印框架的入口：分享内容 → 预览 → 保存。
 */
class ShareReceiverActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        if (incoming?.action != Intent.ACTION_SEND) {
            finish()
            return
        }
        val uri = incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri == null) {
            toast("没有收到分享内容")
            finish()
            return
        }
        val mime = incoming.type ?: contentResolver.getType(uri).orEmpty()
        val name = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "分享内容"

        Thread {
            val result = runCatching { prepare(uri, mime, name) }
            runOnUiThread {
                result.onSuccess { task ->
                    PrintTaskStore.add(this, task)
                    startActivity(PreviewActivity.intent(this, task))
                    finish()
                }.onFailure { error ->
                    PrintLog.append(this, "分享内容处理失败", error)
                    toast("处理失败：" + (error.message ?: "未知错误"))
                    finish()
                }
            }
        }.start()
    }

    private fun prepare(uri: Uri, mime: String, rawName: String): PrintTask {
        val dir = File(cacheDir, "shared").apply { mkdirs() }
        val base = rawName.substringBeforeLast('.').ifBlank { "分享内容" }
        val stamp = System.currentTimeMillis()
        val target = File(dir, "share_$stamp.pdf")
        val isPdf = mime == "application/pdf" || rawName.endsWith(".pdf", ignoreCase = true)

        val stream = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取分享内容")
        stream.use { input ->
            if (isPdf) {
                target.outputStream().use { output -> input.copyTo(output) }
                val head = ByteArray(4)
                target.inputStream().use { it.read(head) }
                if (String(head) != "%PDF") throw IllegalStateException("文件不是有效的 PDF")
            } else {
                val bitmap = decodeBitmap(input)
                try {
                    writePdf(bitmap, target)
                } finally {
                    bitmap.recycle()
                }
            }
        }
        return PrintTask(target.absolutePath, base, stamp, target.length())
    }

    private fun decodeBitmap(input: java.io.InputStream): Bitmap {
        val bytes = input.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("无法识别图片")
        }
        var sample = 1
        val maxSide = 3000
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IllegalStateException("无法解码图片")
    }

    private fun writePdf(bitmap: Bitmap, target: File) {
        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = doc.startPage(pageInfo)
        val scale = minOf(595f / bitmap.width, 842f / bitmap.height)
        val width = bitmap.width * scale
        val height = bitmap.height * scale
        val left = (595f - width) / 2f
        val top = (842f - height) / 2f
        page.canvas.drawBitmap(
            bitmap,
            null,
            RectF(left, top, left + width, top + height),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        doc.finishPage(page)
        target.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
