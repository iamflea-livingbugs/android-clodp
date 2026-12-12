package com.dreamorigin.virtualprint

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.dreamorigin.virtualprint.print.IppPrinterService
import com.dreamorigin.virtualprint.print.LodopBridgeService
import com.dreamorigin.virtualprint.ui.HomeScreen
import com.dreamorigin.virtualprint.ui.theme.VirtualPrintTheme

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VirtualPrintTheme {
                HomeScreen()
            }
        }
        requestNotificationPermission()
        if (IppPrinterService.isEnabled(this)) {
            IppPrinterService.start(this)
        }
        if (LodopBridgeService.isEnabled(this)) {
            LodopBridgeService.start(this)
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
