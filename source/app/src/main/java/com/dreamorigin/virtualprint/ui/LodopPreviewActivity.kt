package com.dreamorigin.virtualprint.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dreamorigin.virtualprint.data.LodopJob
import com.dreamorigin.virtualprint.data.LodopJobStore
import com.dreamorigin.virtualprint.data.LodopPage
import com.dreamorigin.virtualprint.ui.theme.VirtualPrintTheme
import com.dreamorigin.virtualprint.util.FileSaver
import com.dreamorigin.virtualprint.util.LodopPdf
import com.dreamorigin.virtualprint.util.Notifier
import com.dreamorigin.virtualprint.util.PdfPrint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * LODOP 网页打印预览：展示网页生成的页面，确认后再决定保存还是打印。
 */
class LodopPreviewActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_PATH = "extra_job_path"

        fun intent(context: Context, file: File): Intent {
            return Intent(context, LodopPreviewActivity::class.java)
                .putExtra(EXTRA_PATH, file.absolutePath)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.dreamorigin.virtualprint.print.LodopBridgeService.dismissBanner(this)

        val path = intent?.getStringExtra(EXTRA_PATH)
        val job = path?.let { LodopJobStore.load(File(it)) }
        if (job == null) {
            finish()
            return
        }

        setContent {
            VirtualPrintTheme {
                LodopPreviewScreen(job = job, onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LodopPreviewScreen(job: LodopJob, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0 to 0) }
    var renderedPdf by remember { mutableStateOf<File?>(null) }

    suspend fun ensurePdf(): File {
        renderedPdf?.takeIf { it.exists() }?.let { return it }
        val target = File(context.cacheDir, "lodop/render_" + System.currentTimeMillis() + ".pdf")
        val activity = context as? ComponentActivity
            ?: throw IllegalStateException("预览页已关闭")
        LodopPdf.render(activity, job, target) { current, total ->
            progress = current to total
        }
        renderedPdf = target
        return target
    }

    fun runTask(successText: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        progress = 0 to job.pages.size
        scope.launch {
            val result = withContext(Dispatchers.Main) {
                runCatching { block() }
            }
            busy = false
            result.onSuccess {
                snackbarHostState.showSnackbar(successText)
            }.onFailure { error ->
                snackbarHostState.showSnackbar("处理失败：" + (error.message ?: "未知错误"))
            }
        }
    }

    val pdfSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            runTask("PDF 已保存") {
                val file = ensurePdf()
                withContext(Dispatchers.IO) { FileSaver.writePdfToUri(context, file, uri) }
                Notifier.notifySaved(context, "打印已完成", "PDF 已保存", uri)
            }
        }
    }

    val imageSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runTask("图片已保存") {
                val file = ensurePdf()
                val count = withContext(Dispatchers.IO) {
                    FileSaver.writeImagesToTree(context, file, job.name, uri)
                }
                Notifier.notifySaved(context, "打印已完成", "已保存 $count 张图片", null)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = job.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "共 " + job.pages.size + " 页 · 来自网页打印",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 900.dp)
                            .padding(16.dp)
                    ) {
                        if (busy) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.size(10.dp))
                                Text(
                                    text = if (progress.second > 0) {
                                        "正在生成第 ${progress.first}/${progress.second} 页…"
                                    } else {
                                        "正在准备…"
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val name = FileSaver.suggestedPdfName(job.name)
                                        pdfSaver.launch(name)
                                    }
                                },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存 PDF", maxLines = 1, style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = { imageSaver.launch(null) },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("保存图片", maxLines = 1, style = MaterialTheme.typography.labelLarge)
                            }
                            OutlinedButton(
                                onClick = {
                                    runTask("已交给系统打印") {
                                        val file = ensurePdf()
                                        PdfPrint.print(context, file, job.name)
                                    }
                                },
                                enabled = !busy,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("打印", maxLines = 1, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(job.pages) { index, page ->
                LodopPageCard(index = index, page = page)
            }
        }
    }
}

@Composable
private fun LodopPageCard(index: Int, page: LodopPage) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(page.widthMm / page.heightMm),
                factory = { context ->
                    WebView(context).apply {
                        setBackgroundColor(Color.WHITE)
                        settings.javaScriptEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false
                        loadDataWithBaseURL(null, page.html, "text/html", "UTF-8", null)
                    }
                }
            )
            Text(
                text = "第 " + (index + 1) + " 页 · " +
                    page.widthMm.toInt() + "×" + page.heightMm.toInt() + "mm",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
