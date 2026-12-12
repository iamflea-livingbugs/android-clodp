package com.dreamorigin.virtualprint.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dreamorigin.virtualprint.R
import com.dreamorigin.virtualprint.data.PrintTask
import com.dreamorigin.virtualprint.data.PrintTaskStore
import com.dreamorigin.virtualprint.print.IppPrinterService
import com.dreamorigin.virtualprint.print.IppPrinterState
import com.dreamorigin.virtualprint.print.LodopBridgeService
import com.dreamorigin.virtualprint.print.LodopBridgeState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen() {
    val context = LocalContext.current
    var tasks by remember { mutableStateOf(PrintTaskStore.recent(context)) }
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryUnrestricted by remember { mutableStateOf(isBatteryUnrestricted(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                tasks = PrintTaskStore.recent(context)
                overlayAllowed = Settings.canDrawOverlays(context)
                batteryUnrestricted = isBatteryUnrestricted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("虚拟打印")
                        Text(
                            text = stringResource(R.string.app_version),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        val configuration = LocalConfiguration.current
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            configuration.screenWidthDp >= 600

        if (landscape) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 1200.dp)
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item { StepsCard() }
                        item {
                            WifiPrinterCard(
                                enabled = IppPrinterState.running,
                                onToggle = { enabled ->
                                    if (enabled) {
                                        IppPrinterService.start(context)
                                    } else {
                                        IppPrinterService.stop(context)
                                    }
                                }
                            )
                        }
                        item {
                            LodopCard(
                                running = LodopBridgeState.running,
                                error = LodopBridgeState.error,
                                overlayAllowed = overlayAllowed,
                                batteryUnrestricted = batteryUnrestricted,
                                onToggle = { enabled ->
                                    if (enabled) {
                                        LodopBridgeService.start(context)
                                    } else {
                                        LodopBridgeService.stop(context)
                                    }
                                },
                                onSelfTest = { openLodopSelfTest(context) },
                                onRequestAutoPopup = { requestAutoPopupPermission(context) },
                                onRequestBackground = { requestBackgroundWhitelist(context) }
                            )
                        }
                        item {
                            OverlayCard(
                                allowed = overlayAllowed,
                                onRequest = { requestOverlayPermission(context) }
                            )
                        }
                        item {
                            PrintSettingsCard(onOpen = { openPrintSettings(context) })
                        }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        taskItems(
                            tasks = tasks,
                            onOpen = { task ->
                                context.startActivity(PreviewActivity.intent(context, task))
                            },
                            onDelete = { task ->
                                PrintTaskStore.remove(context, task)
                                tasks = PrintTaskStore.recent(context)
                            }
                        )
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxHeight()
                        .widthIn(max = 720.dp)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item { StepsCard() }
                    item {
                        WifiPrinterCard(
                            enabled = IppPrinterState.running,
                            onToggle = { enabled ->
                                if (enabled) {
                                    IppPrinterService.start(context)
                                } else {
                                    IppPrinterService.stop(context)
                                }
                            }
                        )
                    }
                    item {
                        LodopCard(
                            running = LodopBridgeState.running,
                            error = LodopBridgeState.error,
                            overlayAllowed = overlayAllowed,
                            batteryUnrestricted = batteryUnrestricted,
                            onToggle = { enabled ->
                                if (enabled) {
                                    LodopBridgeService.start(context)
                                } else {
                                    LodopBridgeService.stop(context)
                                }
                            },
                            onSelfTest = { openLodopSelfTest(context) },
                            onRequestAutoPopup = { requestAutoPopupPermission(context) },
                            onRequestBackground = { requestBackgroundWhitelist(context) }
                        )
                    }
                    item {
                        OverlayCard(
                            allowed = overlayAllowed,
                            onRequest = { requestOverlayPermission(context) }
                        )
                    }
                    item {
                        PrintSettingsCard(onOpen = { openPrintSettings(context) })
                    }
                    taskItems(
                        tasks = tasks,
                        onOpen = { task ->
                            context.startActivity(PreviewActivity.intent(context, task))
                        },
                        onDelete = { task ->
                            PrintTaskStore.remove(context, task)
                            tasks = PrintTaskStore.recent(context)
                        }
                    )
                }
            }
        }
    }
}

private fun LazyListScope.taskItems(
    tasks: List<PrintTask>,
    onOpen: (PrintTask) -> Unit,
    onDelete: (PrintTask) -> Unit
) {
    item { SectionTitle("最近任务") }
    if (tasks.isEmpty()) {
        item { EmptyHint() }
    } else {
        items(tasks, key = { it.filePath }) { task ->
            TaskRow(
                task = task,
                onOpen = { onOpen(task) },
                onDelete = { onDelete(task) }
            )
        }
    }
}

@Composable
private fun StepsCard() {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "怎么用",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(8.dp))
            StepRow("1", "在任意 App 中打开内容，点「打印」")
            StepRow("2", "打印机列表选择「DSG Virtual Printer」")
            StepRow("3", "自动弹出预览，确认排版是否正确")
            StepRow("4", "选择 PDF 或图片，保存时选择存放位置")
            StepRow("5", "列表里找不到时，可在其他 App 里「分享」PDF/图片到「虚拟打印」")
        }
    }
}

@Composable
private fun StepRow(index: String, text: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = index,
            modifier = Modifier.width(20.dp),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun WifiPrinterCard(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "本机虚拟打印机（WiFi）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (enabled) {
                        "已开启：打印列表中出现「DSG Virtual Printer」，内容直接存到手机"
                    } else {
                        "开启后不需要电脑，手机自己接收打印内容"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggle
            )
        }
    }
}

@Composable
private fun LodopCard(
    running: Boolean,
    error: String?,
    overlayAllowed: Boolean,
    batteryUnrestricted: Boolean,
    onToggle: (Boolean) -> Unit,
    onSelfTest: () -> Unit,
    onRequestAutoPopup: () -> Unit,
    onRequestBackground: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "网页打印（LODOP）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (running) {
                            "已开启：网页里的打印控件可直接使用，点打印后先在本机预览"
                        } else {
                            "未开启：网页会提示「本机未安装Lodop控件」"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = running, onCheckedChange = onToggle)
            }
            if (error != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "启动失败：" + error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "用法：保持本开关开启 → 在平板浏览器打开使用 LODOP 的网页 → 点打印，内容会先在本机预览，再决定保存或打印。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            if (overlayAllowed) {
                Text(
                    text = "自动弹出：已开启，打印后预览会自动出现。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = "自动弹出：未开启。现在打印后只会发通知，需要点通知才能看预览。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = onRequestAutoPopup) {
                    Text("开启自动弹出预览")
                }
            }
            Spacer(Modifier.height(4.dp))
            if (batteryUnrestricted) {
                Text(
                    text = "后台保活：已允许后台运行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Text(
                    text = "后台保活：未设置。浏览器在前台时系统可能冻结本地服务，导致点打印没反应。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = onRequestBackground) {
                    Text("设置后台保活")
                }
            }
            TextButton(onClick = onSelfTest) {
                Text("打开自检页")
            }
        }
    }
}

@Composable
private fun OverlayCard(allowed: Boolean, onRequest: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "打印后自动弹出预览",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (allowed) {
                        "已授权，打印完成后会直接打开预览"
                    } else {
                        "需要「显示在其他应用上层」权限；不授权时可在通知栏点击任务"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = allowed,
                onCheckedChange = { onRequest() }
            )
        }
    }
}

@Composable
private fun PrintSettingsCard(onOpen: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "打印机列表里看不到「虚拟打印」？",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "到系统打印设置中确认本打印服务已启用。不同品牌的入口位置略有差异，通常在「设置 → 连接与共享 → 打印」中。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onOpen) {
                Text("打开系统打印设置")
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun EmptyHint() {
    Card(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "还没有打印任务。完成一次打印后会出现在这里。",
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TaskRow(task: PrintTask, onOpen: () -> Unit, onDelete: () -> Unit) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = task.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = formatter.format(Date(task.createdAt)) +
                        " · " + (task.sizeBytes / 1024).coerceAtLeast(1) + " KB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onOpen) {
                Text("预览")
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        HorizontalDivider()
    }
}

private fun isBatteryUnrestricted(context: Context): Boolean {
    val power = context.getSystemService(android.os.PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestBackgroundWhitelist(context: Context) {
    if (isBatteryUnrestricted(context)) {
        // 已在系统白名单里，再引导到厂商的省电策略页面
        val miui = Intent().setComponent(
            ComponentName(
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
            )
        ).putExtra("package_name", context.packageName)
            .putExtra("package_label", "虚拟打印")
        if (runCatching { context.startActivity(miui) }.isFailure) {
            requestOverlayPermission(context)
        }
        return
    }
    val intent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:" + context.packageName)
    )
    val opened = runCatching { context.startActivity(intent) }.isSuccess
    if (!opened) {
        val miui = Intent().setComponent(
            ComponentName(
                "com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
            )
        ).putExtra("package_name", context.packageName)
            .putExtra("package_label", "虚拟打印")
        runCatching { context.startActivity(miui) }
    }
}

private fun requestAutoPopupPermission(context: Context) {
    if (!Settings.canDrawOverlays(context)) {
        requestOverlayPermission(context)
        return
    }
    // 已有悬浮窗权限时，MIUI/HyperOS 还可能需要单独打开「后台弹出界面」
    val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
        putExtra("extra_pkgname", context.packageName)
    }
    val opened = runCatching { context.startActivity(miui) }.isSuccess
    if (!opened) requestOverlayPermission(context)
}

private fun openLodopSelfTest(context: Context) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("http://localhost:8000/"))
    runCatching { context.startActivity(intent) }
}

private fun requestOverlayPermission(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:" + context.packageName)
    )
    val result = runCatching { context.startActivity(intent) }
    if (result.isFailure) {
        runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
}

private fun openPrintSettings(context: Context) {
    val candidates = listOf(
        Intent().setComponent(
            ComponentName(
                "com.android.settings",
                "com.android.settings.Settings\$PrintSettingsActivity"
            )
        ),
        Intent("android.settings.PRINT_SETTINGS"),
        Intent(Settings.ACTION_SETTINGS)
    )
    for (intent in candidates) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
}
