package com.usbrepair.diagnostics.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usbrepair.diagnostics.ui.theme.LocalDiagnosticPalette
import com.usbrepair.diagnostics.ui.theme.MonoFont
import com.usbrepair.diagnostics.usb.ActiveRoute
import com.usbrepair.diagnostics.usb.DestructiveAction
import com.usbrepair.diagnostics.usb.Fat32Formatter
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.ScanMode
import com.usbrepair.diagnostics.usb.ScsiCommandType
import com.usbrepair.diagnostics.usb.ScsiLogEntry
import com.usbrepair.diagnostics.usb.UsbDriveInfo
import com.usbrepair.diagnostics.usb.formatCapacityBytes
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsbRepairApp(viewModel: UsbRepairViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = LocalDiagnosticPalette.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        } finally {
            viewModel.consumeSnackbarMessage()
        }
    }

    val subtitle = if (state.activeRoute == ActiveRoute.DASHBOARD) {
        when {
            state.isConnected -> "OTG Host Ready"
            state.isEjected -> "Released to OS"
            else -> "No Device"
        }
    } else {
        state.activeRoute.subtitle
    }

    Scaffold(
        containerColor = palette.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = palette.background,
                    titleContentColor = palette.textPrimary,
                ),
                navigationIcon = {
                    if (state.activeRoute != ActiveRoute.DASHBOARD) {
                        IconButton(onClick = { viewModel.navigateTo(ActiveRoute.DASHBOARD) }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    }
                },
                title = {
                    Column {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = palette.textMuted,
                            lineHeight = 13.sp,
                        )
                        Text(
                            text = state.activeRoute.title,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.toggleHaptics() }) {
                        Icon(
                            Icons.Rounded.Vibration,
                            contentDescription = "Toggle haptics",
                            tint = if (state.hapticsOn) palette.primary else palette.textMuted,
                        )
                    }
                    IconButton(onClick = { viewModel.toggleDarkMode() }) {
                        Icon(
                            if (state.darkMode) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle theme",
                            tint = palette.textPrimary,
                        )
                    }
                    IconButton(onClick = {
                        if (!state.isConnected) {
                            viewModel.openDeviceSheet()
                        } else {
                            viewModel.refreshUsbDevices(autoConnectIfPermitted = false)
                        }
                    }) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = "Refresh USB bus",
                            tint = palette.textPrimary,
                        )
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = palette.surface) {
                val tabs = listOf(
                    Triple(ActiveRoute.DASHBOARD, "Home", Icons.Rounded.Home),
                    Triple(ActiveRoute.SCAN, "Scan", Icons.Rounded.Search),
                    Triple(ActiveRoute.FORMAT, "Format", Icons.Rounded.DeleteForever),
                    Triple(ActiveRoute.INFO, "Info", Icons.Rounded.Info),
                    Triple(ActiveRoute.SCSI, "SCSI", Icons.Rounded.Terminal),
                    Triple(ActiveRoute.HEALTH, "Health", Icons.Rounded.HealthAndSafety),
                )
                tabs.forEach { (route, label, icon) ->
                    val enabled = route == ActiveRoute.DASHBOARD || state.isConnected
                    NavigationBarItem(
                        selected = state.activeRoute == route,
                        onClick = { viewModel.navigateTo(route) },
                        enabled = enabled,
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 10.sp, maxLines = 1) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val activeDrive = state.activeDrive
            state.statusNotice?.let { notice ->
                StatusNoticeBanner(notice = notice, onDismiss = { viewModel.dismissStatusNotice() })
            }
            when {
                state.activeRoute == ActiveRoute.SCAN && activeDrive != null -> {
                    ScanScreen(
                        state = state,
                        onSelectScanMode = { viewModel.selectScanMode(it) },
                        onScan = { viewModel.requestStartScan() },
                        onRequestRepair = { viewModel.requestDestructiveAction(DestructiveAction.REPAIR) },
                        onStop = { viewModel.stopOperation() },
                    )
                }
                state.activeRoute == ActiveRoute.FORMAT && activeDrive != null -> {
                    FormatScreen(
                        state = state,
                        drive = activeDrive,
                        onRequestFormat = { viewModel.requestDestructiveAction(DestructiveAction.FORMAT) },
                        onStop = { viewModel.stopOperation() },
                    )
                }
                state.activeRoute == ActiveRoute.INFO && activeDrive != null -> {
                    UsbInfoScreen(drive = activeDrive)
                }
                state.activeRoute == ActiveRoute.SCSI && activeDrive != null -> {
                    ScsiConsoleScreen(
                        logs = state.scsiLogs,
                        onSendCommand = { viewModel.executeConsoleScsiCommand(it) },
                    )
                }
                state.activeRoute == ActiveRoute.HEALTH && activeDrive != null -> {
                    HealthCheckScreen(
                        drive = activeDrive,
                        probeRunning = state.probeRunning,
                        onRunProbe = { viewModel.runFlashReadProbe() },
                    )
                }
                else -> {
                    DashboardScreen(
                        state = state,
                        onOpenDeviceSheet = { viewModel.openDeviceSheet() },
                        onEject = { viewModel.eject() },
                        onReconnect = { viewModel.reconnect() },
                        onStop = { viewModel.stopOperation() },
                        onNavigate = { viewModel.navigateTo(it) },
                    )
                }
            }
        }
    }

    if (state.deviceSheetOpen) {
        DevicePickerSheet(
            devices = state.attachedDevices,
            activeDeviceId = state.activeDrive?.deviceId,
            onSelect = { viewModel.selectAttachedDevice(it) },
            onDetach = { viewModel.eject() },
            onDismiss = { viewModel.dismissDeviceSheet() },
        )
    }

    val pendingAction = state.pendingDestructiveAction
    val driveForDialog = state.activeDrive
    if (pendingAction != null && driveForDialog != null) {
        DestructiveConfirmDialog(
            action = pendingAction,
            drive = driveForDialog,
            badSectorCount = state.errorCount,
            onDismiss = { viewModel.dismissDestructiveDialog() },
            onConfirm = { viewModel.confirmDestructiveAction(it) },
        )
    }

    if (state.pendingFullScanConfirm && driveForDialog != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissFullScanConfirm() },
            containerColor = palette.surface,
            title = {
                Text(
                    text = "Confirm Full Scan",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Full Scan will read every sector. This may take 10-30 minutes depending on drive size.",
                        fontSize = 13.sp,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Target: %s (%s · %,d LBAs)",
                            driveForDialog.productName,
                            driveForDialog.capacityLabel,
                            driveForDialog.totalBlocks,
                        ),
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        color = palette.textMuted,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissFullScanConfirm() }) {
                    Text("Cancel")
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmFullScan() },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.primary),
                ) {
                    Text("Start Full Scan")
                }
            },
        )
    }
}

@Composable
@Composable
private fun DashboardScreen(
    state: UsbRepairUiState,
    onOpenDeviceSheet: () -> Unit,
    onEject: () -> Unit,
    onReconnect: () -> Unit,
    onStop: () -> Unit,
    onNavigate: (ActiveRoute) -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val drive = state.activeDrive

    // Drive identity card / released / empty OTG state
    // 1. Drive Identity Card or Empty OTG State
    if (drive != null) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.heroCardBg,
            border = BorderStroke(1.dp, palette.heroCardBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x402563EB)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Usb, contentDescription = null, tint = Color(0xFF60A5FA))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = drive.productName,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "USB Mass Storage · BOT · ${drive.partitionScheme}",
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenDeviceSheet,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                    ) {
                        Text("Switch", fontSize = 11.sp, color = Color.White)
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                Spacer(Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth()) {
                    HeroMetric("Capacity", drive.capacityLabel, Modifier.weight(1f))
                    HeroMetric(
                        "VID : PID",
                        "${drive.vendorIdHex.removePrefix("0x")}:${drive.productIdHex.removePrefix("0x")}",
                        Modifier.weight(1f),
                    )
                    HeroMetric("Bus Node", drive.shortBusPath, Modifier.weight(1f))
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Attached · ${drive.blockSize}B sectors",
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        color = Color(0xFF34D399),
                    )
                    Button(
                        onClick = onEject,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.12f),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    ) {
                        Text("Release to OS", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Exclusive USB lock active (hidden from File Manager). Release to OS to mount in Android File Manager.",
                    fontSize = 10.sp,
                    color = Color(0xFF94A3B8),
                    lineHeight = 14.sp,
                )
            }
        }
    } else if (state.isEjected) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.primarySoftBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Usb, contentDescription = null, tint = palette.primary)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Drive Released to OS",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${state.ejectedDeviceName ?: "USB drive"} is released for Android File Manager (if it has a valid filesystem). Tap Re-connect to reclaim exclusive USB access.",
                    fontSize = 12.sp,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onReconnect,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.primary),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Re-connect")
                    }
                    OutlinedButton(
                        onClick = onOpenDeviceSheet,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, palette.border),
                    ) {
                        Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Devices (${state.attachedDevices.size})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    } else {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.primarySoftBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Usb, contentDescription = null, tint = palette.primary)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "No USB Drive Attached",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Attach an OTG flash drive or NVMe/SATA USB bridge to run SCSI surface scans, repair bad sectors, or format FAT32.",
                    fontSize = 12.sp,
                    color = palette.textMuted,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onOpenDeviceSheet,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.primary),
                ) {
                    Icon(Icons.Rounded.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan OTG USB Devices (${state.attachedDevices.size})")
                }
            }
        }
    }

    // A running task is summarised here; the full controls live on its own tab (Scan / Format).
    if (drive != null && state.isRunning) {
        RunningTaskSummary(
            state = state,
            onStop = onStop,
            onOpen = {
                onNavigate(if (state.runningMode == RunningMode.FORMAT) ActiveRoute.FORMAT else ActiveRoute.SCAN)
            },
        )
    }
}

@Composable
private fun StatusNoticeBanner(notice: String, onDismiss: () -> Unit) {
    val palette = LocalDiagnosticPalette.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = notice,
                fontSize = 12.sp,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = palette.textMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Compact progress card shown on Home while a scan/repair/format is running. */
@Composable
private fun RunningTaskSummary(
    state: UsbRepairUiState,
    onStop: () -> Unit,
    onOpen: () -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val isDestructive = state.runningMode == RunningMode.FORMAT || state.runningMode == RunningMode.REPAIR
    val accent = if (isDestructive) palette.bad else palette.primary
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.taskTitle,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = String.format(Locale.US, "%.1f%%", state.progress * 100f),
                    fontFamily = MonoFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }
            LinearProgressIndicator(
                progress = { state.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                color = accent,
                trackColor = palette.unscanned,
                strokeCap = StrokeCap.Round,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpen,
                    modifier = Modifier.weight(1f).height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Text("View Details", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.weight(1f).height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, palette.destructiveBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = palette.destructiveSoftBg,
                        contentColor = palette.destructiveText,
                    ),
                ) {
                    Text("Stop", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Live task + telemetry card. [showSurfaceStats] adds the health ring and bad-sector count
 * (scan/repair); format only needs progress and speed.
 */
@Composable
private fun TaskProgressCard(
    state: UsbRepairUiState,
    onStop: () -> Unit,
    showSurfaceStats: Boolean,
) {
    val palette = LocalDiagnosticPalette.current
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(
            width = if (state.badSectorFlash) 1.5.dp else 1.dp,
            color = if (state.badSectorFlash) palette.bad else palette.border,
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            val isDestructive = state.lastRunMode == RunningMode.FORMAT || state.lastRunMode == RunningMode.REPAIR
            val accent = if (isDestructive) palette.bad else palette.primary

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.taskTitle,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (state.lastRunMode == RunningMode.SCAN && state.scanMode == ScanMode.FULL) {
                        String.format(Locale.US, "%.1f%%", state.progress * 100f)
                    } else {
                        "${(state.progress * 100).toInt()}%"
                    },
                    fontFamily = MonoFont,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (state.totalScanBlocks > 0L) {
                        String.format(Locale.US, "%,d / %,d LBA", state.currentLba, state.totalScanBlocks)
                    } else {
                        String.format(Locale.US, "%,d LBA", state.currentLba)
                    },
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    color = palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)),
                    color = accent,
                    trackColor = palette.unscanned,
                    strokeCap = StrokeCap.Round,
                )
            }

            if (state.isRunning) {
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.fillMaxWidth().height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, palette.destructiveBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = palette.destructiveSoftBg,
                        contentColor = palette.destructiveText,
                    ),
                ) {
                    Text("Cancel Operation", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = palette.border)
            Spacer(Modifier.height(14.dp))

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (showSurfaceStats) Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SurfaceHealthRing(
                        healthPercent = state.healthPercent,
                        hasErrors = state.errorCount > 0,
                    )
                    Column {
                        Text("Surface", fontSize = 11.sp, color = palette.textMuted)
                        Text(
                            text = "${state.errorCount} bad",
                            fontFamily = MonoFont,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (state.errorCount > 0) palette.bad else palette.textPrimary,
                        )
                        Text(
                            text = "${state.scannedCount}% mapped",
                            fontSize = 10.sp,
                            color = palette.textMuted,
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Speed", fontSize = 11.sp, color = palette.textMuted)
                        Text(
                            text = String.format(Locale.US, "%.1f MB/s", state.speedMbSec),
                            fontFamily = MonoFont,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    MiniSpeedSparkline(data = state.sparkData)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Scan tab

@Composable
private fun ScanScreen(
    state: UsbRepairUiState,
    onSelectScanMode: (ScanMode) -> Unit,
    onScan: () -> Unit,
    onRequestRepair: () -> Unit,
    onStop: () -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val drive = state.activeDrive
    // Scan mode selector
    val canOperate = state.isConnected && !state.isRunning
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val quickSelected = state.scanMode == ScanMode.QUICK
                val fullSelected = state.scanMode == ScanMode.FULL
                OutlinedButton(
                    onClick = { onSelectScanMode(ScanMode.QUICK) },
                    enabled = !state.isRunning,
                    modifier = Modifier.weight(1f).height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    border = BorderStroke(1.dp, if (quickSelected) palette.primary else palette.border),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (quickSelected) palette.primarySoftBg else palette.surfaceSubtle,
                        contentColor = if (quickSelected) palette.primary else palette.textMuted,
                    ),
                ) {
                    Text(
                        text = "Quick Scan (100 samples)",
                        fontSize = 11.sp,
                        fontWeight = if (quickSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                OutlinedButton(
                    onClick = { onSelectScanMode(ScanMode.FULL) },
                    enabled = !state.isRunning,
                    modifier = Modifier.weight(1f).height(38.dp),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    border = BorderStroke(1.dp, if (fullSelected) palette.primary else palette.border),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (fullSelected) palette.primarySoftBg else palette.surfaceSubtle,
                        contentColor = if (fullSelected) palette.primary else palette.textMuted,
                    ),
                ) {
                    Text(
                        text = "Full Scan (All LBAs)",
                        fontSize = 11.sp,
                        fontWeight = if (fullSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                text = if (state.scanMode == ScanMode.QUICK) {
                    "Quick Scan only checks 100 random samples and may miss bad sectors."
                } else {
                    "Full Scan will read every sector. This may take 10-30 minutes depending on drive size."
                },
                fontSize = 11.sp,
                color = if (state.scanMode == ScanMode.QUICK) palette.slow else palette.textMuted,
            )
        }
    }

    Button(
        onClick = onScan,
        enabled = canOperate,
        modifier = Modifier.fillMaxWidth().height(46.dp),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = palette.primary),
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (state.scanMode == ScanMode.QUICK) "Start Quick Scan" else "Start Full Scan",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }

    if (state.lastRunMode == RunningMode.SCAN || state.lastRunMode == RunningMode.REPAIR) {
        TaskProgressCard(state = state, onStop = onStop, showSurfaceStats = true)
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, if (state.badSectorFlash) palette.bad else palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            SectorGrid(
                sectors = state.sectors,
                totalBlocks = drive?.totalBlocks ?: 0L,
            )

            if (!state.isRunning && state.isConnected && state.errorCount > 0) {
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onRequestRepair,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.destructive,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Rounded.Warning, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Repair ${state.errorCount} Bad Sector(s)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Format tab

@Composable
private fun FormatScreen(
    state: UsbRepairUiState,
    drive: UsbDriveInfo,
    onRequestFormat: () -> Unit,
    onStop: () -> Unit,
) {
    val palette = LocalDiagnosticPalette.current
    val canOperate = state.isConnected && !state.isRunning
    val layout = remember(drive.totalBlocks, drive.blockSize) {
        Fat32Formatter.computeLayout(drive.totalBlocks, drive.blockSize)
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Format as FAT32",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Text(
                text = "Erases everything on ${drive.productName} and writes a fresh MBR partition table with one FAT32 volume.",
                fontSize = 12.sp,
                color = palette.textMuted,
            )
            HorizontalDivider(color = palette.border)
            val rows = buildList {
                add("Target" to "${drive.productName} · ${drive.capacityLabel}")
                add("Partition table" to "MBR (1 partition, 1 MiB aligned)")
                add("File system" to "FAT32")
                layout.onSuccess {
                    add("Cluster size" to formatCapacityBytes(it.clusterBytes.toLong()))
                    add("Usable space" to formatCapacityBytes(it.freeClusters * it.clusterBytes))
                }
            }
            rows.forEach { (label, value) ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(label, fontSize = 12.sp, color = palette.textMuted)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = value,
                        fontFamily = MonoFont,
                        fontSize = 12.sp,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val layoutError = layout.exceptionOrNull()
            if (layoutError != null) {
                Text(
                    text = "Cannot format: ${layoutError.message}",
                    fontSize = 12.sp,
                    color = palette.bad,
                )
            }
        }
    }

    val canFormat = canOperate && layout.isSuccess
    OutlinedButton(
        onClick = onRequestFormat,
        enabled = canFormat,
        modifier = Modifier.fillMaxWidth().height(46.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (canFormat) palette.destructiveBorder else palette.border),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (canFormat) palette.destructiveSoftBg else palette.surface,
            contentColor = if (canFormat) palette.destructiveText else palette.textMuted,
        ),
    ) {
        Icon(Icons.Rounded.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Format Drive", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }

    if (state.lastRunMode == RunningMode.FORMAT) {
        TaskProgressCard(state = state, onStop = onStop, showSurfaceStats = false)
    }
}


@Composable
private fun HeroMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = label, fontSize = 10.sp, color = Color(0xFF94A3B8))
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = MonoFont,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun UsbInfoScreen(drive: UsbDriveInfo) {
    val palette = LocalDiagnosticPalette.current
    val rows = listOf(
        "VID / PID" to "${drive.vendorIdHex} / ${drive.productIdHex}",
        "Manufacturer" to drive.manufacturer,
        "Product" to drive.productName,
        "Serial Number" to drive.serial,
        "Device Path" to drive.deviceName,
        "Interface" to "Mass Storage #${drive.interfaceNumber}",
        "Bulk MaxPacket" to "IN ${drive.maxPacketIn}B · OUT ${drive.maxPacketOut}B",
        "Block Size" to "${drive.blockSize} bytes",
        "Total Blocks" to String.format(Locale.US, "%,d", drive.totalBlocks),
        "Total Capacity" to drive.capacityLabel,
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = "Hardware & Bus Descriptors",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )
            Spacer(Modifier.height(10.dp))
            rows.forEachIndexed { idx, (label, value) ->
                if (idx > 0) HorizontalDivider(color = palette.border)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(label, fontSize = 12.sp, color = palette.textMuted)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = value,
                        fontFamily = MonoFont,
                        fontSize = 12.sp,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Partition Table · ${drive.partitionScheme}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "${drive.partitions.size} entries",
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    color = palette.textMuted,
                )
            }

            drive.diskGuid?.let { guid ->
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.surfaceSubtle,
                    border = BorderStroke(1.dp, palette.border),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                        Text("Disk GUID", fontSize = 10.sp, color = palette.textMuted)
                        Text(guid, fontFamily = MonoFont, fontSize = 11.sp, color = palette.textPrimary)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            if (drive.partitions.isEmpty()) {
                Text(
                    text = "No MBR/GPT partition entries detected on LBA 0.",
                    fontSize = 12.sp,
                    color = palette.textMuted,
                )
            } else {
                drive.partitions.forEachIndexed { i, part ->
                    if (i > 0) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = palette.border)
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "#${part.index} ${part.name}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        Text(
                            text = part.sizeLabel,
                            fontFamily = MonoFont,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                    }
                    Text(part.typeLabel, fontSize = 11.sp, color = palette.textMuted)
                    Text(
                        text = String.format(
                            Locale.US,
                            "LBA %,d .. %,d",
                            part.startLba,
                            part.startLba + part.sectorCount - 1L,
                        ),
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        color = palette.textMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScsiConsoleScreen(
    logs: List<ScsiLogEntry>,
    onSendCommand: (ScsiCommandType) -> Unit,
) {
    val palette = LocalDiagnosticPalette.current

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Bulk-Only SCSI CDB", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary)
                Text("USB BOT", fontFamily = MonoFont, fontSize = 10.sp, color = palette.textMuted)
            }

            val cmds = ScsiCommandType.entries
            cmds.chunked(2).forEach { pair ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { cmd ->
                        OutlinedButton(
                            onClick = { onSendCommand(cmd) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, palette.border),
                            colors = ButtonDefaults.outlinedButtonColors(containerColor = palette.surfaceSubtle),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = cmd.label,
                                    fontFamily = MonoFont,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "CDB ${cmd.opcodeHex}",
                                    fontFamily = MonoFont,
                                    fontSize = 10.sp,
                                    color = palette.textMuted,
                                )
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    logs.forEach { entry ->
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = entry.command,
                        fontFamily = MonoFont,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = entry.cswStatus,
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (entry.passed) palette.ok else palette.bad,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "CDB: ${entry.cdbHex} · ${entry.timestamp}",
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    color = palette.textMuted,
                )
                Spacer(Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (palette.dark) Color(0xFF0B0E14) else Color(0xFF0F172A))
                        .padding(10.dp),
                ) {
                    Text(
                        text = entry.rawHex,
                        fontFamily = MonoFont,
                        fontSize = 10.sp,
                        color = Color(0xFF93C5FD),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(entry.parsed, fontSize = 11.sp, color = palette.textMuted)
            }
        }
    }
}

@Composable
private fun HealthCheckScreen(
    drive: UsbDriveInfo,
    probeRunning: Boolean,
    onRunProbe: () -> Unit,
) {
    val palette = LocalDiagnosticPalette.current

    if (drive.supportsSatSmart) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = palette.surface,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "SAT S.M.A.R.T. Attributes",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = "ATA_PT_16 OK",
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.ok,
                    )
                }
                Spacer(Modifier.height(10.dp))
                drive.smartAttributes.forEachIndexed { idx, attr ->
                    if (idx > 0) HorizontalDivider(color = palette.border)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(attr.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                            Text(
                                text = "ID ${attr.id} · Val ${attr.value} / Worst ${attr.worst}",
                                fontFamily = MonoFont,
                                fontSize = 10.sp,
                                color = palette.textMuted,
                            )
                        }
                        Text(
                            text = attr.raw,
                            fontFamily = MonoFont,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (attr.warn) palette.slow else palette.ok,
                        )
                    }
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = palette.surface,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Flash Health Probe",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = if (drive.supportsSatSmart) "SAT Supported" else "SAT Unsupported",
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (drive.supportsSatSmart) palette.ok else palette.slow,
                )
            }

            Text(
                text = if (drive.supportsSatSmart) {
                    "Samples non-destructive SCSI READ(10) sequential read speed across 6 drive zones (0% to 100%)."
                } else {
                    "SMART unavailable on this bridge — using read-latency probe"
                },
                fontSize = 12.sp,
                color = palette.textMuted,
            )

            if (drive.flashZoneProfile.isNotEmpty()) {
                FlashReadSpeedChart(profile = drive.flashZoneProfile)
                val avg = drive.flashZoneProfile.map { it.readMbSec }.average()
                val errZones = drive.flashZoneProfile.sumOf { it.errors }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceSubtle,
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Avg Seq Read", fontSize = 10.sp, color = palette.textMuted)
                            Text(
                                text = String.format(Locale.US, "%.1f MB/s", avg),
                                fontFamily = MonoFont,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.textPrimary,
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.surfaceSubtle,
                        border = BorderStroke(1.dp, palette.border),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Zone Read Check", fontSize = 10.sp, color = palette.textMuted)
                            Text(
                                text = if (errZones == 0) "Passed" else "$errZones error(s)",
                                fontFamily = MonoFont,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (errZones == 0) palette.ok else palette.bad,
                            )
                        }
                    }
                }
            }

            Button(
                onClick = onRunProbe,
                enabled = !probeRunning,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = palette.primary),
            ) {
                if (probeRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                    Text("Probing Zones...")
                } else {
                    Text(if (drive.flashZoneProfile.isEmpty()) "Run Flash Read Probe" else "Re-run Flash Read Probe")
                }
            }
        }
    }
}
