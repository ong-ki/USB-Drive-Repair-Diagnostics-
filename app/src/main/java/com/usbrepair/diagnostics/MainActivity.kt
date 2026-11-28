package com.usbrepair.diagnostics

import android.content.BroadcastReceiver
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usbrepair.diagnostics.ui.UsbRepairApp
import com.usbrepair.diagnostics.ui.UsbRepairViewModel
import com.usbrepair.diagnostics.ui.theme.UsbRepairTheme

class MainActivity : ComponentActivity() {

    private val viewModel: UsbRepairViewModel by viewModels()
    private var usbReceiver: BroadcastReceiver? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        usbReceiver = viewModel.registerUsbReceiver()
        handleUsbIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            // A scan/format can run for many minutes; don't let the screen sleep and the phone
            // throttle the app (and USB bus) in the middle of it.
            LaunchedEffect(state.isRunning) {
                if (state.isRunning) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            UsbRepairTheme(darkTheme = state.darkMode) {
                UsbRepairApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleUsbIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        usbReceiver?.let { receiver ->
            runCatching { applicationContext.unregisterReceiver(receiver) }
        }
        viewModel.unregisterUsbReceiver()
        usbReceiver = null
    }

    private fun handleUsbIntent(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val device = IntentCompat.getParcelableExtra(
                intent,
                UsbManager.EXTRA_DEVICE,
                UsbDevice::class.java,
            )
            if (device != null) {
                viewModel.onUsbDeviceAttached(device)
            }
        }
    }
}
