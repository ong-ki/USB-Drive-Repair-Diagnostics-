package com.usbrepair.diagnostics.ui

import android.content.pm.ApplicationInfo
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.usbrepair.diagnostics.ui.components.DestructiveConfirmDialog
import com.usbrepair.diagnostics.ui.components.DevicePickerSheet
import com.usbrepair.diagnostics.ui.components.DriveDetailsSheet
import com.usbrepair.diagnostics.ui.components.FullScanConfirmDialog
import com.usbrepair.diagnostics.ui.preview.MockScenario
import com.usbrepair.diagnostics.ui.preview.MockScenarioSheet
import com.usbrepair.diagnostics.ui.preview.MockUi
import com.usbrepair.diagnostics.ui.tabs.FormatTab
import com.usbrepair.diagnostics.ui.tabs.LogsTab
import com.usbrepair.diagnostics.ui.tabs.RepairTab
import com.usbrepair.diagnostics.ui.tabs.ScanTab
import com.usbrepair.diagnostics.usb.DestructiveAction
import com.usbrepair.diagnostics.usb.ScanMode
import com.usbrepair.diagnostics.usb.ScsiCommandType

/** Every user intent the UI can raise. Defaults are no-ops, so previews and mock mode need no wiring. */
data class UsbRepairActions(
    val onOpenDevicePicker: () -> Unit = {},
    val onRefreshBus: () -> Unit = {},
    val onEject: () -> Unit = {},
    val onReconnect: () -> Unit = {},
    val onSelectScanMode: (ScanMode) -> Unit = {},
    val onStartScan: () -> Unit = {},
    val onRequestRepair: () -> Unit = {},
    val onRequestFormat: () -> Unit = {},
    val onRunSpeedProbe: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onSendScsi: (ScsiCommandType) -> Unit = {},
    val onClearLog: () -> Unit = {},
    val onToggleTheme: () -> Unit = {},
    val onToggleHaptics: () -> Unit = {},
)

private fun UsbRepairViewModel.toActions() = UsbRepairActions(
    onOpenDevicePicker = ::openDeviceSheet,
    onRefreshBus = { refreshUsbDevices(autoConnectIfPermitted = true) },
    onEject = ::eject,
    onReconnect = ::reconnect,
    onSelectScanMode = ::selectScanMode,
    onStartScan = ::requestStartScan,
    onRequestRepair = { requestDestructiveAction(DestructiveAction.REPAIR) },
    onRequestFormat = { requestDestructiveAction(DestructiveAction.FORMAT) },
    onRunSpeedProbe = ::runFlashReadProbe,
    onStop = ::stopOperation,
    onSendScsi = ::executeConsoleScsiCommand,
    onClearLog = ::clearActivityLog,
    onToggleTheme = ::toggleDarkMode,
    onToggleHaptics = ::toggleHaptics,
)

/** Stateful entry point: binds the view model, owns tab selection, dialogs and mock-data mode. */
@Composable
fun UsbRepairApp(viewModel: UsbRepairViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { viewModel.toActions() }
    var tab by rememberSaveable { mutableStateOf(AppTab.SCAN) }

    // Debug builds can swap in mock states from the overflow menu to inspect every screen on a device.
    val context = LocalContext.current
    val isDebuggable = remember { (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    var demoIndex by rememberSaveable { mutableIntStateOf(-1) }
    val demo = MockUi.scenarios.getOrNull(demoIndex)
    val demoScenarios = if (isDebuggable) MockUi.scenarios else emptyList()
    val pickDemo: (Int) -> Unit = { i ->
        demoIndex = i
        MockUi.scenarios.getOrNull(i)?.let { tab = it.tab }
    }

    if (demo != null) {
        UsbRepairScreen(
            state = demo.state.copy(darkMode = state.darkMode, hapticsOn = state.hapticsOn),
            actions = UsbRepairActions(onToggleTheme = actions.onToggleTheme, onToggleHaptics = actions.onToggleHaptics),
            tab = tab,
            onTabChange = { tab = it },
            demoLabel = demo.name,
            demoScenarios = demoScenarios,
            onPickDemo = pickDemo,
        )
        return
    }

    UsbRepairScreen(
        state = state,
        actions = actions,
        tab = tab,
        onTabChange = { tab = it },
        demoScenarios = demoScenarios,
        onPickDemo = pickDemo,
    )

    if (state.deviceSheetOpen) {
        DevicePickerSheet(
            devices = state.attachedDevices,
            activeDeviceId = state.activeDrive?.deviceId,
            onSelect = viewModel::selectAttachedDevice,
            onDismiss = viewModel::dismissDeviceSheet,
        )
    }
    val drive = state.activeDrive
    val pending = state.pendingDestructiveAction
    if (pending != null && drive != null) {
        DestructiveConfirmDialog(
            action = pending,
            drive = drive,
            badSectorCount = state.errorCount,
            onDismiss = viewModel::dismissDestructiveDialog,
            onConfirm = viewModel::confirmDestructiveAction,
        )
    }
    if (state.pendingFullScanConfirm && drive != null) {
        FullScanConfirmDialog(drive, viewModel::dismissFullScanConfirm, viewModel::confirmFullScan)
    }
}

/**
 * Stateless app shell: drive header on top, one function per tab, bottom navigation on phones
 * and a navigation rail from 600 dp wide.
 */
@Composable
fun UsbRepairScreen(
    state: UsbRepairUiState,
    actions: UsbRepairActions,
    tab: AppTab,
    onTabChange: (AppTab) -> Unit,
    modifier: Modifier = Modifier,
    demoLabel: String? = null,
    demoScenarios: List<MockScenario> = emptyList(),
    onPickDemo: (Int) -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    var detailsOpen by rememberSaveable { mutableStateOf(false) }
    var demoPickerOpen by rememberSaveable { mutableStateOf(false) }
    val currentTab by rememberUpdatedState(tab)

    // Outcomes of the operation on the visible tab are already shown in its panel;
    // everything else (connection events, results finishing on another tab) becomes a snackbar.
    LaunchedEffect(state.statusNotice) {
        val notice = state.statusNotice ?: return@LaunchedEffect
        val shownInPanel = notice == state.lastResult && currentTab.mode == state.lastMode
        if (!shownInPanel) snackbar.showSnackbar(notice, withDismissAction = true, duration = SnackbarDuration.Short)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                DriveHeader(
                    state = state,
                    actions = actions,
                    onOpenDetails = { detailsOpen = true },
                    demoLabel = demoLabel,
                    onOpenDemoPicker = if (demoScenarios.isNotEmpty()) {
                        { demoPickerOpen = true }
                    } else {
                        null
                    },
                    onExitDemo = { onPickDemo(-1) },
                )
            },
            bottomBar = { if (!wide) AppBottomBar(tab, state, onTabChange) },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) AppNavRail(tab, state, onTabChange)
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    Crossfade(targetState = tab, animationSpec = tween(180), label = "tab") { shown ->
                        when (shown) {
                            AppTab.SCAN -> ScanTab(state, actions, onTabChange)
                            AppTab.REPAIR -> RepairTab(state, actions, onTabChange)
                            AppTab.FORMAT -> FormatTab(state, actions, onTabChange)
                            AppTab.LOGS -> LogsTab(state, actions)
                        }
                    }
                }
            }
        }
    }

    val drive = state.activeDrive
    if (detailsOpen && drive != null) {
        DriveDetailsSheet(drive, state, actions, onDismiss = { detailsOpen = false })
    }
    if (demoPickerOpen) {
        MockScenarioSheet(
            scenarios = demoScenarios,
            current = demoLabel,
            onPick = { demoPickerOpen = false; onPickDemo(it) },
            onExit = { demoPickerOpen = false; onPickDemo(-1) },
            onDismiss = { demoPickerOpen = false },
        )
    }
}
