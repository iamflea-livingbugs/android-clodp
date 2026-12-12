package com.dreamorigin.virtualprint.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.ui.theme.VirtualPrintTheme
import com.dreamorigin.virtualprint.util.FileSaver
import com.dreamorigin.virtualprint.util.Notifier
import com.dreamorigin.virtualprint.util.PdfRender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PreviewActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_PATH = "extra_path"
        private const val EXTRA_NAME = "extra_name"

        fun intent(context: Context, task: PrintTask): Intent {
            return Intent(context, PreviewActivity::class.java)
                .putExtra(EXTRA_PATH, task.filePath)
                .putExtra(EXTRA_NAME, task.name)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent?.getStringExtra(EXTRA_PATH)
        val name = intent?.getStringExtra(EXTRA_NAME).orEmpty().ifEmpty { "打印任务" }
        val file = path?.let { File(it) }

        if (file == null || !file.exists()) {
            finish()
            return
        }

        setContent {
            VirtualPrintTheme {
                PreviewScreen(
                    file = file,
                    displayName = name,
                    onBack = { finish() }
                )
            }
        }
    }
}

private enum class SaveFormat { PDF, IMAGES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewScreen(
    file: File,
    displayName: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var format by remember { mutableStateOf(SaveFormat.PDF) }
    var busy by remember { mutableStateOf(false) }
    var selectedPage by remember { mutableStateOf(0) }
    val pageCount = remember(file) { PdfRender.pageCount(file) }

    fun savePdfTo(uri: android.net.Uri) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    FileSaver.writePdfToUri(context, file, uri)
                    "PDF 已保存"
                }
            }
            busy = false
            result.onSuccess { message ->
                Notifier.notifySaved(context, "打印已完成", message, uri)
                snackbarHostState.showSnackbar(message)
            }.onFailure { error ->
                snackbarHostState.showSnackbar("保存失败：" + (error.message ?: "未知错误"))
            }
        }
    }

    fun saveImagesTo(treeUri: android.net.Uri) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val count = FileSaver.writeImagesToTree(context, file, displayName, treeUri)
                    "已保存 " + count + " 张图片"
                }
            }
            busy = false
            result.onSuccess { message ->
                Notifier.notifySaved(context, "打印已完成", message, null)
                snackbarHostState.showSnackbar(message)
            }.onFailure { error ->
                snackbarHostState.showSnackbar("保存失败：" + (error.message ?: "未知错误"))
            }
        }
    }

    val pdfSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) savePdfTo(uri)
    }

    val imageFolderSaver = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) saveImagesTo(uri)
    }

    fun onSaveClick() {
        if (busy) return
        if (format == SaveFormat.PDF) {
            pdfSaver.launch(FileSaver.suggestedPdfName(displayName))
        } else {
            imageFolderSaver.launch(null)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = displayName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "共 " + pageCount + " 页",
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
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp)
                            .padding(16.dp)
                    ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = format == SaveFormat.PDF,
                            onClick = { format = SaveFormat.PDF },
                            label = { Text("PDF") }
                        )
                        FilterChip(
                            selected = format == SaveFormat.IMAGES,
                            onClick = { format = SaveFormat.IMAGES },
                            label = { Text("图片") }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (format == SaveFormat.PDF) {
                            "整份内容保存为一个 PDF 文件"
                        } else {
                            "每页保存为一张 PNG 图片"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { onSaveClick() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(if (format == SaveFormat.PDF) "保存为 PDF" else "保存为图片")
                        }
                    }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        val configuration = LocalConfiguration.current
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.screenWidthDp >= 600

        if (landscape && pageCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(innerPadding)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .width(160.dp)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(pageCount) { index ->
                        PageIndexItem(
                            index = index,
                            selected = index == selectedPage,
                            onClick = { selectedPage = index }
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    PageFit(
                        file = file,
                        index = selectedPage.coerceIn(0, pageCount - 1),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(innerPadding)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxHeight()
                        .widthIn(max = 720.dp)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(pageCount) { index ->
                        PagePreview(file = file, index = index)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageIndexItem(
    index: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Text(
            text = "第 " + (index + 1) + " 页",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun PageFit(file: File, index: Int, modifier: Modifier = Modifier) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val widthDp = (configuration.screenWidthDp * 0.6f).coerceAtMost(900f)
    val widthPx = with(density) {
        widthDp.dp.toPx().toInt()
    }.coerceAtMost(1600)

    val bitmap by produceState<Bitmap?>(null, file, index, widthPx) {
        value = withContext(Dispatchers.IO) {
            PdfRender.renderPage(file, index, widthPx)
        }
    }

    Box(modifier = modifier.padding(8.dp), contentAlignment = Alignment.Center) {
        val current = bitmap
        if (current != null) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = "第 " + (index + 1) + " 页",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
        } else {
            CircularProgressIndicator(strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun PagePreview(file: File, index: Int) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val contentWidthDp = minOf(configuration.screenWidthDp, 720) - 24
    val widthPx = with(density) {
        contentWidthDp.dp.toPx().toInt()
    }.coerceAtMost(1600)

    val bitmap by produceState<Bitmap?>(null, file, index, widthPx) {
        value = withContext(Dispatchers.IO) {
            PdfRender.renderPage(file, index, widthPx)
        }
    }

    Card(shape = RoundedCornerShape(8.dp)) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp)
            ) {
                val current = bitmap
                if (current != null) {
                    Image(
                        bitmap = current.asImageBitmap(),
                        contentDescription = "第 " + (index + 1) + " 页",
                        modifier = Modifier.fillMaxWidth(),
                        contentScale = ContentScale.FillWidth
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(24.dp),
                        strokeWidth = 2.dp
                    )
                }
            }
            Text(
                text = "第 " + (index + 1) + " 页",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
