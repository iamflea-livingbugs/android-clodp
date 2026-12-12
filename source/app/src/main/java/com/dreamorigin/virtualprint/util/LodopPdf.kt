package com.dreamorigin.virtualprint.util

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.dreamorigin.virtualprint.data.LodopJob
import com.dreamorigin.virtualprint.data.LodopPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume

/**
 * 把 LODOP 捕获到的页面 HTML 渲染成 PDF。
 *
 * 用离屏 WebView 逐页绘制：页面宽度按 1 CSS px = 1/96 英寸换算，
 * 因此网页里以 px 定位的内容与真实打印位置一致。
 */
object LodopPdf {

    private const val TIMEOUT_MS = 15_000L

    suspend fun render(
        activity: Activity,
        job: LodopJob,
        outFile: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) {
        val document = PdfDocument()
        try {
            job.pages.forEachIndexed { index, page ->
                val bitmap = capturePage(activity, page)
                val pageInfo = PdfDocument.PageInfo.Builder(
                    mmToPoints(page.widthMm),
                    mmToPoints(page.heightMm),
                    index + 1
                ).create()
                val pdfPage = document.startPage(pageInfo)
                pdfPage.canvas.drawBitmap(
                    bitmap,
                    null,
                    RectF(0f, 0f, pageInfo.pageWidth.toFloat(), pageInfo.pageHeight.toFloat()),
                    Paint(Paint.FILTER_BITMAP_FLAG)
                )
                document.finishPage(pdfPage)
                bitmap.recycle()
                onProgress(index + 1, job.pages.size)
            }
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { document.writeTo(it) }
        } finally {
            runCatching { document.close() }
        }
    }

    private fun mmToPoints(mm: Float): Int {
        return (mm * 72f / 25.4f).toInt().coerceAtLeast(1)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun capturePage(activity: Activity, page: LodopPage): Bitmap {
        val density = activity.resources.displayMetrics.density
        val widthPx = (page.widthMm * 96f / 25.4f * density).toInt().coerceAtLeast(1)
        val heightPx = (page.heightMm * 96f / 25.4f * density).toInt().coerceAtLeast(1)

        val root = activity.window.decorView as ViewGroup
        val container = FrameLayout(activity).apply {
            alpha = 0f
            translationX = -20000f
        }
        val webView = WebView(activity).apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            settings.javaScriptEnabled = false
            settings.loadWithOverviewMode = false
            settings.useWideViewPort = false
            setBackgroundColor(Color.WHITE)
        }
        container.addView(webView, ViewGroup.LayoutParams(widthPx, heightPx))
        root.addView(container, ViewGroup.LayoutParams(widthPx, heightPx))

        return try {
            loadAndWait(webView, page.html)
            // 等字体异步加载完成再截图
            delay(600)
            webView.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
            )
            webView.layout(0, 0, widthPx, heightPx)

            val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            webView.draw(canvas)
            bitmap
        } finally {
            runCatching { container.removeAllViews() }
            runCatching { root.removeView(container) }
            runCatching { webView.destroy() }
        }
    }

    private suspend fun loadAndWait(webView: WebView, html: String) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val handler = Handler(Looper.getMainLooper())
            val resumed = arrayOf(false)

            fun finish() {
                if (resumed[0]) return
                resumed[0] = true
                handler.removeCallbacksAndMessages(null)
                if (continuation.isActive) continuation.resume(Unit)
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    handler.postDelayed({ finish() }, 300)
                }
            }
            handler.postDelayed({ finish() }, TIMEOUT_MS)
            webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            continuation.invokeOnCancellation { handler.removeCallbacksAndMessages(null) }
        }
    }
}
