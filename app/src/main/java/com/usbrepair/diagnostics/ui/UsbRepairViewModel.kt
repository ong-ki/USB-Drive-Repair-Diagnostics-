package com.usbrepair.diagnostics.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usbrepair.diagnostics.usb.BadBlockRange
import com.usbrepair.diagnostics.usb.DestructiveAction
import com.usbrepair.diagnostics.usb.DriveScanner
import com.usbrepair.diagnostics.usb.Fat32Formatter
import com.usbrepair.diagnostics.usb.FlashZonePoint
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.ScanMode
import com.usbrepair.diagnostics.usb.ScsiBotDriver
import com.usbrepair.diagnostics.usb.ScsiCommandType
import com.usbrepair.diagnostics.usb.ScsiLogEntry
import com.usbrepair.diagnostics.usb.SectorState
import com.usbrepair.diagnostics.usb.UsbDriveInfo
import com.usbrepair.diagnostics.usb.UsbHostController
import com.usbrepair.diagnostics.usb.formatCapacityBytes
import com.usbrepair.diagnostics.usb.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class AttachedDeviceItem(
    val device: UsbDevice,
    val isMassStorage: Boolean,
    val hasPermission: Boolean,
    val title: String,
    val subtitle: String,
)

enum class LogLevel { INFO, SUCCESS, WARNING, ERROR }

data class OperationLogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val message: String,
)

data class UsbRepairUiState(
    val darkMode: Boolean = false,
    val hapticsOn: Boolean = true,
    val deviceSheetOpen: Boolean = false,
    val pendingDestructiveAction: DestructiveAction? = null,
    val scanMode: ScanMode = ScanMode.QUICK,
    val pendingFullScanConfirm: Boolean = false,
    val attachedDevices: List<AttachedDeviceItem> = emptyList(),
    val activeDrive: UsbDriveInfo? = null,
    val isEjected: Boolean = false,
    val ejectedDeviceName: String? = null,
    val runningMode: RunningMode = RunningMode.IDLE,
    val taskTitle: String = "Idle",
    val progress: Float = 0f,
    val currentLba: Long = 0L,
    val totalScanBlocks: Long = 0L,
    val badLbaBatchCount: Int = 0,
    val speedMbSec: Double = 0.0,
    val sparkData: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f),
    val sectors: List<SectorState> = List(100) { SectorState.UNSCANNED },
    val scsiLogs: List<ScsiLogEntry> = emptyList(),
    val statusNotice: String? = null,
    val badSectorFlash: Boolean = false,
    val probeRunning: Boolean = false,
    val activityLog: List<OperationLogEntry> = emptyList(),
    /** Operation the progress fields belong to; kept after it finishes so its tab can show the outcome. */
    val lastMode: RunningMode = RunningMode.IDLE,
    /** Outcome message of [lastMode]'s most recent run. */
    val lastResult: String? = null,
) {
    val isRunning: Boolean get() = runningMode != RunningMode.IDLE
    val isConnected: Boolean get() = activeDrive != null
    val errorCount: Int get() = sectors.count { it == SectorState.BAD }
    val scannedCount: Int get() = sectors.count { it != SectorState.UNSCANNED }
    val healthPercent: Int
        get() {
            val scanned = scannedCount
            if (scanned == 0) return if (activeDrive != null) 100 else 0
            val healthy = sectors.count { it == SectorState.OK }
            return ((healthy * 100.0) / scanned).toInt()
        }
}

class UsbRepairViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TOTAL_CELLS = 100
        private const val MAX_ACTIVITY_LOG = 200

        internal fun classifyLog(message: String): LogLevel {
            val m = message.lowercase(Locale.US)
            return when {
                listOf("fail", "denied", "cannot", "permanently damaged", "unreadable", "not usb mass storage")
                    .any { it in m } -> LogLevel.ERROR
                listOf("abort", "cancel", "stopped", "partial", "detached", "no usb mass storage")
                    .any { it in m } -> LogLevel.WARNING
                listOf("complete", "passed", "connected to", "verified", "reallocated", "created", "released")
                    .any { it in m } -> LogLevel.SUCCESS
                else -> LogLevel.INFO
            }
        }
    }

    private val logTimeFormat = java.text.SimpleDateFormat("HH:mm:ss", Locale.US)

    private val controller = UsbHostController(application)
    private val logSeq = AtomicLong(1L)

    private val _uiState = MutableStateFlow(UsbRepairUiState())
    val uiState: StateFlow<UsbRepairUiState> = _uiState.asStateFlow()

    private var activeDriver: ScsiBotDriver? = null
    private var activeConnection: UsbDeviceConnection? = null
    private var activeUsbInterface: UsbInterface? = null
    private var activeUsbDevice: UsbDevice? = null
    private var lastEjectedDevice: UsbDevice? = null
    private var activeTaskJob: Job? = null
    private var lastBadRanges: List<BadBlockRange> = emptyList()
    private var releaseJob: Job? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var usbSessionScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        observeActivity()
        refreshUsbDevices(autoConnectIfPermitted = true)
    }

    /**
     * Builds the human-readable operation log from state transitions, so every task title,
     * status notice and newly detected bad LBA batch is recorded in one place.
     */
    private fun observeActivity() {
        viewModelScope.launch {
            var prevTitle: String? = null
            var prevNotice: String? = null
            var prevBad = 0
            uiState.collect { s ->
                if (s.taskTitle != prevTitle) {
                    if (prevTitle != null && s.taskTitle != "Idle") appendLog(s.taskTitle)
                    prevTitle = s.taskTitle
                }
                if (s.statusNotice != null && s.statusNotice != prevNotice) appendLog(s.statusNotice)
                prevNotice = s.statusNotice
                if (s.badLbaBatchCount > prevBad) {
                    appendLog(
                        String.format(Locale.US, "Unreadable LBA batch near LBA %,d", s.currentLba),
                        LogLevel.ERROR,
                    )
                }
                prevBad = s.badLbaBatchCount
            }
        }
    }

    private fun appendLog(message: String, level: LogLevel = classifyLog(message)) {
        val entry = OperationLogEntry(
            id = logSeq.getAndIncrement(),
            timestamp = logTimeFormat.format(java.util.Date()),
            level = level,
            message = message,
        )
        _uiState.update { it.copy(activityLog = (listOf(entry) + it.activityLog).take(MAX_ACTIVITY_LOG)) }
    }

    fun clearActivityLog() {
        _uiState.update { it.copy(activityLog = emptyList()) }
    }

    fun registerUsbReceiver(): BroadcastReceiver {
        unregisterUsbReceiver()
        val appContext = getApplication<Application>()
        return controller.registerUsbReceiver(
            hostContext = appContext,
            onPermissionResult = ::onUsbPermissionResult,
            onDeviceAttached = ::onUsbDeviceAttached,
            onDeviceDetached = ::onUsbDeviceDetached,
        ).also { usbReceiver = it }
    }

    fun unregisterUsbReceiver() {
        usbReceiver?.let { receiver ->
            runCatching { getApplication<Application>().unregisterReceiver(receiver) }
        }
        usbReceiver = null
    }

    fun toggleDarkMode() {
        hapticTap()
        _uiState.update { it.copy(darkMode = !it.darkMode) }
    }

    fun toggleHaptics() {
        val next = !_uiState.value.hapticsOn
        _uiState.update { it.copy(hapticsOn = next) }
        if (next) hapticTap()
    }

    fun openDeviceSheet() {
        hapticTap()
        refreshUsbDevices(autoConnectIfPermitted = false)
        _uiState.update { it.copy(deviceSheetOpen = true) }
    }

    fun dismissDeviceSheet() {
        _uiState.update { it.copy(deviceSheetOpen = false) }
    }

    fun dismissStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun requestDestructiveAction(action: DestructiveAction) {
        if (_uiState.value.activeDrive == null || _uiState.value.isRunning) return
        hapticHeavy()
        _uiState.update { it.copy(pendingDestructiveAction = action) }
    }

    fun dismissDestructiveDialog() {
        _uiState.update { it.copy(pendingDestructiveAction = null) }
    }

    fun selectScanMode(mode: ScanMode) {
        if (_uiState.value.isRunning) return
        hapticTap()
        _uiState.update { it.copy(scanMode = mode) }
    }

    fun requestStartScan() {
        if (_uiState.value.activeDrive == null || _uiState.value.isRunning) return
        when (_uiState.value.scanMode) {
            ScanMode.QUICK -> startQuickScan()
            ScanMode.FULL -> {
                hapticTap()
                _uiState.update { it.copy(pendingFullScanConfirm = true) }
            }
        }
    }

    fun dismissFullScanConfirm() {
        _uiState.update { it.copy(pendingFullScanConfirm = false) }
    }

    fun confirmFullScan() {
        _uiState.update { it.copy(pendingFullScanConfirm = false) }
        startFullScan()
    }

    fun confirmDestructiveAction(action: DestructiveAction) {
        if (_uiState.value.pendingDestructiveAction != action || _uiState.value.activeDrive == null || _uiState.value.isRunning) {
            return
        }
        _uiState.update { it.copy(pendingDestructiveAction = null) }
        hapticHeavy()
        when (action) {
            DestructiveAction.FORMAT -> startFormatDrive()
            DestructiveAction.REPAIR -> startBadSectorRepair()
        }
    }

    fun refreshUsbDevices(autoConnectIfPermitted: Boolean = false) {
        val devices = controller.listAttachedDevices()
        val items = devices.map { dev ->
            val isMsc = controller.findMassStorageEndpoints(dev) != null
            val permitted = controller.hasPermission(dev)
            val title = dev.productName?.takeIf { it.isNotBlank() } ?: "USB Device #${dev.deviceId}"
            val vidPid = String.format(Locale.US, "%04X:%04X", dev.vendorId, dev.productId)
            val subtitle = buildString {
                append(vidPid)
                append(" · ")
                append(if (isMsc) "Mass Storage BOT" else "Non-MSC")
                if (!permitted) append(" · Tap to authorize")
            }
            AttachedDeviceItem(dev, isMsc, permitted, title, subtitle)
        }
        _uiState.update { it.copy(attachedDevices = items) }

        if (autoConnectIfPermitted && activeDriver == null) {
            val ready = items.firstOrNull { it.isMassStorage && it.hasPermission }
            if (ready != null) {
                connectToDevice(ready.device, permissionGranted = true)
            }
        }
    }

    fun onUsbDeviceAttached(device: UsbDevice) {
        refreshUsbDevices(autoConnectIfPermitted = false)
        if (controller.findMassStorageEndpoints(device) == null) {
            _uiState.update {
                it.copy(statusNotice = "Attached USB device ${device.productName ?: device.deviceName} is not USB Mass Storage (Class 8).")
            }
            return
        }
        if (controller.hasPermission(device)) {
            connectToDevice(device, permissionGranted = true)
        } else {
            _uiState.update {
                it.copy(statusNotice = "Requesting Android USB Host permission for ${device.productName ?: device.deviceName}...")
            }
            controller.requestPermission(device)
        }
    }

    fun onUsbPermissionResult(device: UsbDevice, granted: Boolean) {
        refreshUsbDevices(autoConnectIfPermitted = false)
        if (granted) {
            connectToDevice(device, permissionGranted = true)
        } else {
            _uiState.update {
                it.copy(statusNotice = "USB Host permission denied for ${device.productName ?: device.deviceName}.")
            }
        }
    }

    fun onUsbDeviceDetached(device: UsbDevice) {
        if (activeUsbDevice?.deviceId == device.deviceId) {
            disconnectInternal("USB device detached (ACTION_USB_DEVICE_DETACHED)")
        } else if (lastEjectedDevice?.deviceId == device.deviceId) {
            lastEjectedDevice = null
            _uiState.update {
                it.copy(
                    isEjected = false,
                    ejectedDeviceName = null,
                    taskTitle = "Disconnected",
                    statusNotice = "USB device detached (ACTION_USB_DEVICE_DETACHED)",
                )
            }
        }
        refreshUsbDevices(autoConnectIfPermitted = false)
    }

    fun selectAttachedDevice(item: AttachedDeviceItem) {
        hapticTap()
        _uiState.update { it.copy(deviceSheetOpen = false) }
        if (!item.isMassStorage) {
            _uiState.update {
                it.copy(statusNotice = "${item.title} does not expose a USB Mass Storage Bulk-Only interface.")
            }
            return
        }
        if (controller.hasPermission(item.device)) {
            connectToDevice(item.device, permissionGranted = true)
        } else {
            controller.requestPermission(item.device)
        }
    }

    fun eject() {
        val currentDriver = activeDriver
        val currentConnection = activeConnection
        val currentInterface = activeUsbInterface
        val currentDevice = activeUsbDevice
        val currentDriveName = _uiState.value.activeDrive?.productName
            ?: currentDevice?.productName
            ?: currentDevice?.deviceName
            ?: "USB Drive"

        if (currentDriver == null && currentConnection == null) return

        hapticHeavy()
        lastBadRanges = emptyList()
        activeTaskJob?.cancel()
        activeTaskJob = null
        usbSessionScope.cancel()
        usbSessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        activeDriver = null
        activeConnection = null
        activeUsbInterface = null
        activeUsbDevice = null
        lastEjectedDevice = currentDevice

        releaseJob = viewModelScope.launch(Dispatchers.IO) {
            runCatching { currentDriver?.synchronizeCache10() }
            currentDriver?.markClosed()
            if (currentConnection != null && currentInterface != null) {
                controller.ejectDevice(currentConnection, currentInterface)
            } else {
                runCatching { currentDriver?.close() }
            }
        }

        _uiState.update {
            it.copy(
                activeDrive = null,
                isEjected = true,
                ejectedDeviceName = currentDriveName,
                lastMode = RunningMode.IDLE,
                lastResult = null,
                deviceSheetOpen = false,
                pendingDestructiveAction = null,
                pendingFullScanConfirm = false,
                runningMode = RunningMode.IDLE,
                probeRunning = false,
                taskTitle = "Ejected - Available in File Manager",
                progress = 0f,
                currentLba = 0L,
                totalScanBlocks = 0L,
                badLbaBatchCount = 0,
                speedMbSec = 0.0,
                sparkData = listOf(0f, 0f, 0f, 0f, 0f, 0f),
                sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                scsiLogs = emptyList(),
                statusNotice = "Drive released. Check Android File Manager.",
            )
        }
        refreshUsbDevices(autoConnectIfPermitted = false)
    }

    fun reconnect() {
        hapticTap()
        val massStorageDevices = controller.listMassStorageDevices()
        val previous = lastEjectedDevice
        val target = when {
            previous != null -> massStorageDevices.firstOrNull { it.deviceId == previous.deviceId }
                ?: massStorageDevices.firstOrNull {
                    it.vendorId == previous.vendorId && it.productId == previous.productId
                }
                ?: massStorageDevices.firstOrNull()
            else -> massStorageDevices.firstOrNull()
        }

        if (target == null) {
            lastEjectedDevice = null
            _uiState.update {
                it.copy(
                    isEjected = false,
                    ejectedDeviceName = null,
                    taskTitle = "Disconnected",
                    statusNotice = "No USB Mass Storage drive detected on OTG bus.",
                )
            }
            refreshUsbDevices(autoConnectIfPermitted = false)
            return
        }

        if (controller.hasPermission(target)) {
            connectToDevice(target, permissionGranted = true)
        } else {
            _uiState.update {
                it.copy(
                    statusNotice = "Requesting Android USB Host permission for ${target.productName ?: target.deviceName}...",
                )
            }
            controller.requestPermission(target)
        }
    }

    private fun disconnectInternal(notice: String) {
        lastBadRanges = emptyList()
        activeTaskJob?.cancel()
        activeTaskJob = null
        usbSessionScope.cancel()
        usbSessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val driverToRelease = activeDriver
        val connToRelease = activeConnection
        val ifaceToRelease = activeUsbInterface
        activeDriver = null
        activeConnection = null
        activeUsbInterface = null
        activeUsbDevice = null
        lastEjectedDevice = null

        if (driverToRelease != null || connToRelease != null) {
            releaseJob = viewModelScope.launch(Dispatchers.IO) {
                driverToRelease?.markClosed()
                if (connToRelease != null && ifaceToRelease != null) {
                    controller.ejectDevice(connToRelease, ifaceToRelease)
                } else {
                    runCatching { driverToRelease?.close() }
                }
            }
        }

        _uiState.update {
            it.copy(
                activeDrive = null,
                isEjected = false,
                ejectedDeviceName = null,
                lastMode = RunningMode.IDLE,
                lastResult = null,
                deviceSheetOpen = false,
                pendingDestructiveAction = null,
                pendingFullScanConfirm = false,
                runningMode = RunningMode.IDLE,
                probeRunning = false,
                taskTitle = "Disconnected",
                progress = 0f,
                currentLba = 0L,
                totalScanBlocks = 0L,
                badLbaBatchCount = 0,
                speedMbSec = 0.0,
                sparkData = listOf(0f, 0f, 0f, 0f, 0f, 0f),
                sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                scsiLogs = emptyList(),
                statusNotice = notice,
            )
        }
    }

    private fun connectToDevice(device: UsbDevice, permissionGranted: Boolean) {
        lastBadRanges = emptyList()
        activeTaskJob?.cancel()
        usbSessionScope.cancel()
        usbSessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val prevDriver = activeDriver
        val prevConn = activeConnection
        val prevIface = activeUsbInterface
        activeDriver = null
        activeConnection = null
        activeUsbInterface = null
        activeUsbDevice = null

        activeTaskJob = usbSessionScope.launch {
            releaseJob?.join()
            prevDriver?.markClosed()
            if (prevConn != null && prevIface != null) {
                controller.ejectDevice(prevConn, prevIface)
            } else {
                runCatching { prevDriver?.close() }
            }

            _uiState.update {
                it.copy(
                    taskTitle = "Probing USB Mass Storage...",
                    statusNotice = null,
                )
            }

            val result = controller.openAndProbe(device, permissionGranted) { logSeq.getAndIncrement() }
            result.onSuccess { probe ->
                activeDriver = probe.driver
                activeConnection = probe.connection
                activeUsbInterface = probe.usbInterface
                activeUsbDevice = device
                lastEjectedDevice = null
                _uiState.update {
                    it.copy(
                        activeDrive = probe.info,
                        isEjected = false,
                        ejectedDeviceName = null,
                        lastMode = RunningMode.IDLE,
                        lastResult = null,
                        runningMode = RunningMode.IDLE,
                        taskTitle = "Ready for Surface Scan",
                        progress = 0f,
                        currentLba = 0L,
                        totalScanBlocks = probe.info.totalBlocks,
                        badLbaBatchCount = 0,
                        speedMbSec = 0.0,
                        sparkData = listOf(0f, 0f, 0f, 0f, 0f, 0f),
                        sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                        scsiLogs = probe.initialLogs,
                        statusNotice = "Connected to ${probe.info.productName} (${probe.info.capacityLabel})",
                    )
                }
                refreshUsbDevices(autoConnectIfPermitted = false)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "Connection Failed",
                        statusNotice = "USB probe failed: ${err.message}",
                    )
                }
            }
        }
    }

    /** Applies an operation's final state and keeps its notice as that operation's result. */
    private fun finishOperation(transform: (UsbRepairUiState) -> UsbRepairUiState) {
        _uiState.update { current -> transform(current).let { it.copy(lastResult = it.statusNotice) } }
    }

    fun startQuickScan() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        if (drive.totalBlocks <= 0L) {
            _uiState.update { it.copy(statusNotice = "Drive reports 0 blocks; cannot scan.") }
            return
        }

        hapticTap()
        activeTaskJob?.cancel()
        activeTaskJob = usbSessionScope.launch {
            val spark = mutableListOf<Float>()
            _uiState.update {
                it.copy(
                    lastMode = RunningMode.SCAN,
                    lastResult = null,
                    runningMode = RunningMode.SCAN,
                    taskTitle = "Quick Scan (100 samples)",
                    progress = 0f,
                    currentLba = 0L,
                    totalScanBlocks = drive.totalBlocks,
                    badLbaBatchCount = 0,
                    speedMbSec = 0.0,
                    sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                    statusNotice = null,
                )
            }

            val scanner = DriveScanner(driver, drive.totalBlocks, drive.blockSize, TOTAL_CELLS)
            val report = scanner.quickScan(
                isActive = { isActive },
                onBadSector = ::triggerBadSectorPulse,
            ) { snap ->
                spark += snap.speedMbSec.toFloat()
                if (spark.size > 10) spark.removeAt(0)
                _uiState.update {
                    it.copy(
                        progress = snap.progress,
                        currentLba = snap.currentLba,
                        badLbaBatchCount = snap.badBatches,
                        speedMbSec = snap.speedMbSec,
                        sparkData = spark.toList(),
                        sectors = snap.cells,
                    )
                }
            }
            if (!isActive) return@launch
            lastBadRanges = report.badRanges
            hapticComplete()
            val badCount = report.cells.count { it == SectorState.BAD }
            finishOperation {
                it.copy(
                    runningMode = RunningMode.IDLE,
                    taskTitle = if (report.completed) "Quick Scan Complete (100 samples)" else "Quick Scan Aborted",
                    progress = if (report.completed) 1f else it.progress,
                    currentLba = if (report.completed) drive.totalBlocks else it.currentLba,
                    sectors = report.cells,
                    statusNotice = when {
                        report.abortReason != null -> "Quick Scan aborted: ${report.abortReason}."
                        badCount > 0 -> "Quick Scan (100 samples) found $badCount unreadable LBA sample(s). Run Full Scan to locate all bad sectors."
                        else -> "Quick Scan (100 samples) passed. Run Full Scan to verify every LBA."
                    },
                )
            }
        }
    }

    private fun startFullScan() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        if (drive.totalBlocks <= 0L) {
            _uiState.update { it.copy(statusNotice = "Drive reports 0 blocks; cannot scan.") }
            return
        }

        hapticTap()
        activeTaskJob?.cancel()
        activeTaskJob = usbSessionScope.launch {
            val spark = mutableListOf<Float>()
            val totalBlocks = drive.totalBlocks

            _uiState.update {
                it.copy(
                    lastMode = RunningMode.SCAN,
                    lastResult = null,
                    runningMode = RunningMode.SCAN,
                    taskTitle = "Full Scan (All LBAs)",
                    progress = 0f,
                    currentLba = 0L,
                    totalScanBlocks = totalBlocks,
                    badLbaBatchCount = 0,
                    speedMbSec = 0.0,
                    sparkData = listOf(0f, 0f, 0f, 0f, 0f, 0f),
                    sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                    statusNotice = null,
                )
            }

            val scanner = DriveScanner(driver, totalBlocks, drive.blockSize, TOTAL_CELLS)
            val report = scanner.fullScan(
                isActive = { isActive },
                onBadSector = ::triggerBadSectorPulse,
            ) { snap ->
                spark += snap.speedMbSec.toFloat()
                if (spark.size > 12) spark.removeAt(0)
                _uiState.update {
                    it.copy(
                        progress = snap.progress,
                        currentLba = snap.currentLba,
                        badLbaBatchCount = snap.badBatches,
                        speedMbSec = snap.speedMbSec,
                        sparkData = spark.toList(),
                        sectors = snap.cells,
                    )
                }
            }
            if (!isActive) return@launch
            lastBadRanges = report.badRanges
            hapticComplete()
            finishOperation {
                it.copy(
                    runningMode = RunningMode.IDLE,
                    taskTitle = if (report.completed) "Full Scan Complete" else "Full Scan Aborted",
                    progress = if (report.completed) 1f else it.progress,
                    currentLba = if (report.completed) totalBlocks else it.currentLba,
                    badLbaBatchCount = report.badBatches,
                    speedMbSec = report.speedMbSec,
                    sectors = report.cells,
                    statusNotice = when {
                        report.abortReason != null -> "Full Scan aborted: ${report.abortReason}."
                        report.badRanges.isNotEmpty() -> String.format(
                            Locale.US,
                            "Full Scan finished: %,d unreadable LBA(s) in %d region(s) (%s).",
                            report.badBlocks,
                            report.badRanges.size,
                            formatCapacityBytes(report.badBlocks * drive.blockSize),
                        )
                        else -> String.format(
                            Locale.US,
                            "Full Scan verified all %,d LBAs (avg %.1f MB/s) — 0 bad sectors.",
                            totalBlocks,
                            report.speedMbSec,
                        )
                    },
                )
            }
        }
    }

    private fun startBadSectorRepair() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        val ranges = lastBadRanges
        if (ranges.isEmpty()) {
            _uiState.update {
                it.copy(
                    statusNotice = if (it.errorCount > 0) {
                        "Run a scan again to locate the bad sectors before repairing."
                    } else {
                        "No bad sectors flagged to repair."
                    },
                )
            }
            return
        }

        activeTaskJob?.cancel()
        activeTaskJob = usbSessionScope.launch {
            val spark = _uiState.value.sparkData.toMutableList()
            val scanner = DriveScanner(driver, drive.totalBlocks, drive.blockSize, TOTAL_CELLS)

            _uiState.update {
                it.copy(
                    lastMode = RunningMode.REPAIR,
                    lastResult = null,
                    runningMode = RunningMode.REPAIR,
                    taskTitle = "Zero-Fill & Verify Repair",
                    progress = 0f,
                    statusNotice = null,
                )
            }

            val report = scanner.repair(ranges, isActive = { isActive }) { done, total, lba, speed ->
                spark += speed.toFloat()
                if (spark.size > 10) spark.removeAt(0)
                _uiState.update {
                    it.copy(
                        progress = done.toFloat() / total,
                        currentLba = lba,
                        speedMbSec = speed,
                        sparkData = spark.toList(),
                    )
                }
            }
            if (!isActive) return@launch

            // Re-map cells: a cell stays BAD only if a still-failing range lies in it.
            val stillBadCells = report.failedRanges.flatMap { r ->
                (scanner.cellForLba(r.lba)..scanner.cellForLba(r.endExclusive - 1)).toList()
            }.toSet()
            lastBadRanges = report.failedRanges
            hapticComplete()
            finishOperation { state ->
                state.copy(
                    runningMode = RunningMode.IDLE,
                    taskTitle = if (report.failedRanges.isEmpty()) "Bad Sectors Reallocated" else "Repair Partial",
                    progress = 1f,
                    sectors = state.sectors.mapIndexed { idx, s ->
                        if (s == SectorState.BAD && idx !in stillBadCells) SectorState.OK else s
                    },
                    statusNotice = report.abortReason?.let { "Repair stopped: $it." }
                        ?: "Zero-filled & verified ${report.repairedRanges} / ${report.repairedRanges + report.failedRanges.size} bad region(s)." +
                        if (report.failedRanges.isNotEmpty()) " Remaining regions are permanently damaged — replace the drive." else "",
                )
            }
        }
    }

    private fun startFormatDrive() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        if (drive.totalBlocks <= 0L) {
            _uiState.update { it.copy(statusNotice = "Drive reports 0 blocks; cannot format.") }
            return
        }
        Fat32Formatter.computeLayout(drive.totalBlocks, drive.blockSize).onFailure { err ->
            _uiState.update { it.copy(statusNotice = "Cannot format: ${err.message}") }
            return
        }

        val sectors = MutableList(TOTAL_CELLS) { SectorState.UNSCANNED }
        _uiState.update {
            it.copy(
                lastMode = RunningMode.FORMAT,
                lastResult = null,
                runningMode = RunningMode.FORMAT,
                taskTitle = "Preparing FAT32 Format",
                progress = 0f,
                currentLba = 0L,
                speedMbSec = 0.0,
                sectors = sectors.toList(),
                statusNotice = null,
            )
        }

        activeTaskJob?.cancel()
        activeTaskJob = usbSessionScope.launch {
            val spark = mutableListOf<Float>()
            var lastEmitNs = 0L

            val res = Fat32Formatter.formatFat32(
                driver = driver,
                totalBlocks = drive.totalBlocks,
                blockSize = drive.blockSize,
                isCancelled = { !isActive },
            ) { p ->
                val now = System.nanoTime()
                if (p.fraction < 1f && now - lastEmitNs < 100_000_000L) return@formatFat32
                lastEmitNs = now
                val fillTo = (p.fraction * TOTAL_CELLS).toInt().coerceIn(0, TOTAL_CELLS)
                for (i in 0 until fillTo) sectors[i] = SectorState.OK
                spark += p.speedMbSec.toFloat()
                if (spark.size > 10) spark.removeAt(0)
                _uiState.update {
                    it.copy(
                        taskTitle = p.stageTitle,
                        progress = p.fraction,
                        currentLba = p.currentLba,
                        speedMbSec = p.speedMbSec,
                        sparkData = spark.toList(),
                        sectors = sectors.toList(),
                    )
                }
            }
            if (!isActive) return@launch

            res.onSuccess { layout ->
                lastBadRanges = emptyList()
                val updatedPartTable = driver.readPartitionTable(drive.blockSize)
                hapticComplete()
                finishOperation { state ->
                    state.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "FAT32 Format Complete",
                        progress = 1f,
                        sectors = List(TOTAL_CELLS) { SectorState.UNSCANNED },
                        activeDrive = state.activeDrive?.copy(
                            partitionScheme = updatedPartTable.scheme,
                            diskGuid = updatedPartTable.diskGuid,
                            partitions = updatedPartTable.partitions,
                        ),
                        statusNotice = "FAT32 volume created on ${drive.productName}: " +
                            "${formatCapacityBytes(layout.freeClusters * layout.clusterBytes)} free, " +
                            "${formatCapacityBytes(layout.clusterBytes.toLong())} clusters. Eject to use it in File Manager.",
                    )
                }
            }.onFailure { err ->
                finishOperation {
                    it.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "Format Failed",
                        statusNotice = "FAT32 format failed: ${err.message}",
                    )
                }
            }
        }
    }

    fun stopOperation() {
        hapticHeavy()
        activeTaskJob?.cancel()
        activeTaskJob = null
        finishOperation {
            it.copy(
                runningMode = RunningMode.IDLE,
                taskTitle = "Operation Cancelled",
                statusNotice = if (it.runningMode == RunningMode.FORMAT) {
                    "Format cancelled — the drive has no valid file system now. Run Format again before using it."
                } else {
                    String.format(Locale.US, "Operation cancelled at LBA %,d.", it.currentLba)
                },
            )
        }
    }

    fun executeConsoleScsiCommand(cmd: ScsiCommandType) {
        val driver = activeDriver ?: return
        hapticTap()
        usbSessionScope.launch {
            val entry = when (cmd) {
                ScsiCommandType.INQUIRY -> {
                    val inq = driver.inquiry()
                    ScsiLogEntry(
                        id = logSeq.getAndIncrement(),
                        command = "INQUIRY (0x12)",
                        cdbHex = inq.raw.cdb.toHexString(),
                        cswStatus = inq.raw.cswStatusLabel,
                        passed = inq.raw.passed,
                        rawHex = inq.raw.data.toHexString(36),
                        parsed = "Vendor: ${inq.vendor.ifBlank { "N/A" }} · Product: ${inq.product.ifBlank { "N/A" }} · Rev: ${inq.revision}",
                        timestamp = controller.nowTimestamp(),
                    )
                }
                ScsiCommandType.TEST_UNIT_READY -> {
                    val tur = driver.testUnitReady()
                    ScsiLogEntry(
                        id = logSeq.getAndIncrement(),
                        command = "TEST UNIT READY (0x00)",
                        cdbHex = tur.cdb.toHexString(),
                        cswStatus = tur.cswStatusLabel,
                        passed = tur.passed,
                        rawHex = if (tur.passed) "CSW PASSED · Residue: ${tur.dataResidue}B" else (tur.errorMessage ?: "CHECK CONDITION"),
                        parsed = if (tur.passed) "Media Ready · ${tur.elapsedMs} ms" else "Device reported non-zero CSW status",
                        timestamp = controller.nowTimestamp(),
                    )
                }
                ScsiCommandType.READ_CAPACITY -> {
                    val cap = driver.readCapacity10()
                    ScsiLogEntry(
                        id = logSeq.getAndIncrement(),
                        command = "READ CAPACITY(10) (0x25)",
                        cdbHex = cap.raw.cdb.toHexString(),
                        cswStatus = cap.raw.cswStatusLabel,
                        passed = cap.raw.passed,
                        rawHex = cap.raw.data.toHexString(8),
                        parsed = "Last LBA: %,d · Block: %d B · Total: %s".format(
                            Locale.US,
                            cap.lastLba,
                            cap.blockSize,
                            formatCapacityBytes(cap.totalBlocks * cap.blockSize),
                        ),
                        timestamp = controller.nowTimestamp(),
                    )
                }
                ScsiCommandType.REQUEST_SENSE -> {
                    val sense = driver.requestSense()
                    ScsiLogEntry(
                        id = logSeq.getAndIncrement(),
                        command = "REQUEST SENSE (0x03)",
                        cdbHex = sense.raw.cdb.toHexString(),
                        cswStatus = sense.raw.cswStatusLabel,
                        passed = sense.raw.passed,
                        rawHex = sense.raw.data.toHexString(18),
                        parsed = String.format(
                            Locale.US,
                            "Sense Key: 0x%02X (%s) · ASC: 0x%02X · ASCQ: 0x%02X",
                            sense.senseKey,
                            sense.description,
                            sense.asc,
                            sense.ascq,
                        ),
                        timestamp = controller.nowTimestamp(),
                    )
                }
                ScsiCommandType.START_STOP_UNIT -> {
                    val ssu = driver.startStopUnit(start = true, loadEject = false)
                    ScsiLogEntry(
                        id = logSeq.getAndIncrement(),
                        command = "START STOP UNIT (0x1B)",
                        cdbHex = ssu.cdb.toHexString(),
                        cswStatus = ssu.cswStatusLabel,
                        passed = ssu.passed,
                        rawHex = if (ssu.passed) "CSW PASSED · Start=1 LoEj=0" else (ssu.errorMessage ?: "CHECK CONDITION"),
                        parsed = if (ssu.passed) "Unit Ready / Spun Up (${ssu.elapsedMs} ms)" else "Command rejected by controller",
                        timestamp = controller.nowTimestamp(),
                    )
                }
            }

            _uiState.update { state ->
                state.copy(scsiLogs = (listOf(entry) + state.scsiLogs).take(12))
            }
        }
    }

    fun runFlashReadProbe() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        if (_uiState.value.probeRunning || drive.totalBlocks <= 0L) return

        hapticTap()
        usbSessionScope.launch {
            _uiState.update { it.copy(probeRunning = true) }
            val percents = listOf(0, 20, 40, 60, 80, 99)
            val points = mutableListOf<FlashZonePoint>()
            val probeBlocks = 64 // 32 KB per zone read
            for (pct in percents) {
                val lba = ((drive.totalBlocks - probeBlocks).coerceAtLeast(0L) * pct) / 100L
                val count = minOf(probeBlocks.toLong(), (drive.totalBlocks - lba).coerceAtLeast(1L)).toInt()
                val res = driver.read10(lba, count, drive.blockSize)
                val mb = (count.toDouble() * drive.blockSize) / (1024.0 * 1024.0)
                val speed = if (res.passed) mb / (res.elapsedMs.coerceAtLeast(1L) / 1000.0) else 0.0
                points += FlashZonePoint(
                    zone = if (pct == 99) "100%" else "$pct%",
                    readMbSec = speed,
                    errors = if (res.passed) 0 else 1,
                )
            }
            hapticComplete()
            _uiState.update { state ->
                state.copy(
                    probeRunning = false,
                    activeDrive = state.activeDrive?.copy(flashZoneProfile = points),
                )
            }
        }
    }

    private fun triggerBadSectorPulse() {
        hapticBadSector()
        viewModelScope.launch {
            _uiState.update { it.copy(badSectorFlash = true) }
            delay(240L)
            _uiState.update { it.copy(badSectorFlash = false) }
        }
    }

    private fun vibrator(): Vibrator? {
        val app = getApplication<Application>()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun hapticTap() {
        if (!_uiState.value.hapticsOn) return
        runCatching {
            vibrator()?.vibrate(VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun hapticHeavy() {
        if (!_uiState.value.hapticsOn) return
        runCatching {
            vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 18, 25, 18), -1))
        }
    }

    private fun hapticBadSector() {
        if (!_uiState.value.hapticsOn) return
        runCatching {
            vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 45, 35, 85), -1))
        }
    }

    private fun hapticComplete() {
        if (!_uiState.value.hapticsOn) return
        runCatching {
            vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 15, 40, 25), -1))
        }
    }

    override fun onCleared() {
        super.onCleared()
        usbReceiver?.let { receiver ->
            runCatching { getApplication<Application>().unregisterReceiver(receiver) }
        }
        usbReceiver = null
        activeTaskJob?.cancel()
        activeTaskJob = null
        usbSessionScope.cancel()
        activeDriver?.markClosed()
        val conn = activeConnection
        val iface = activeUsbInterface
        if (conn != null && iface != null) {
            controller.ejectDevice(conn, iface)
        } else {
            runCatching { activeDriver?.close() }
        }
        activeDriver = null
        activeConnection = null
        activeUsbInterface = null
        activeUsbDevice = null
        lastEjectedDevice = null
    }
}
