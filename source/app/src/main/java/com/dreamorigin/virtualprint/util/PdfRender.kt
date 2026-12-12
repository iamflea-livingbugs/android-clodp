package com.dreamorigin.virtualprint.util

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File

object PdfRender {

    fun pageCount(file: File): Int {
        val descriptor = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrNull() ?: return 0
        val renderer = runCatching { PdfRenderer(descriptor) }.getOrNull()
        if (renderer == null) {
            runCatching { descriptor.close() }
            return 0
        }
        return try {
            renderer.pageCount
        } catch (t: Throwable) {
            0
        } finally {
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
    }

    fun renderPage(file: File, index: Int, targetWidth: Int): Bitmap? {
        val descriptor = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }.getOrNull() ?: return null
        val renderer = runCatching { PdfRenderer(descriptor) }.getOrNull()
        if (renderer == null) {
            runCatching { descriptor.close() }
            return null
        }
        return try {
            if (index < 0 || index >= renderer.pageCount) {
                null
            } else {
                val page = renderer.openPage(index)
                try {
                    val scale = targetWidth.toFloat() / page.width.toFloat()
                    val width = targetWidth.coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } finally {
                    runCatching { page.close() }
                }
            }
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
    }
}
