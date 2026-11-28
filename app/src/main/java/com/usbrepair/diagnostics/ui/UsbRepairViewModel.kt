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
import com.usbrepair.diagnostics.usb.ActiveRoute
import com.usbrepair.diagnostics.usb.DestructiveAction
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

data class UsbRepairUiState(
    val darkMode: Boolean = false,
    val hapticsOn: Boolean = true,
    val activeRoute: ActiveRoute = ActiveRoute.DASHBOARD,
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
    val snackbarMessage: String? = null,
    val badSectorFlash: Boolean = false,
    val probeRunning: Boolean = false,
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
        private const val QUICK_SCAN_BLOCKS_PER_SAMPLE = 32 // 16 KB per Quick Scan sample
        private const val FULL_SCAN_MAX_BATCH_BYTES = 65_536 // 64 KB (128 x 512B LBAs) per READ(10)
        private const val SLOW_THRESHOLD_MS = 150L
        private const val FULL_SCAN_UI_UPDATE_INTERVAL_MS = 120L

        internal fun computeDynamicSpeedMbSec(totalBytesRead: Long, elapsedNs: Long): Double {
            if (totalBytesRead <= 0L) return 0.0
            val elapsedSec = (elapsedNs / 1_000_000_000.0).coerceAtLeast(0.001)
            return (totalBytesRead / (1024.0 * 1024.0)) / elapsedSec
        }

        internal fun mergeSectorState(current: SectorState, incoming: SectorState): SectorState {
            fun rank(state: SectorState): Int = when (state) {
                SectorState.UNSCANNED -> 0
                SectorState.OK -> 1
                SectorState.SLOW -> 2
                SectorState.BAD -> 3
            }
            return if (rank(incoming) >= rank(current)) incoming else current
        }
    }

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
    private var releaseJob: Job? = null
    private var usbReceiver: BroadcastReceiver? = null
    private var usbSessionScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        refreshUsbDevices(autoConnectIfPermitted = true)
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

    fun navigateTo(route: ActiveRoute) {
        if (route != ActiveRoute.DASHBOARD && _uiState.value.activeDrive == null) return
        hapticTap()
        _uiState.update { it.copy(activeRoute = route) }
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

    fun consumeSnackbarMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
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
                activeRoute = ActiveRoute.DASHBOARD,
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
                snackbarMessage = "Drive released. Check Android File Manager.",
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
                activeRoute = ActiveRoute.DASHBOARD,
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
                    snackbarMessage = null,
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
                        activeRoute = ActiveRoute.DASHBOARD,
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
            val sectors = MutableList(TOTAL_CELLS) { SectorState.UNSCANNED }
            val spark = mutableListOf<Float>()
            val scanStartNs = System.nanoTime()
            var totalBytesRead = 0L
            var badBatches = 0

            _uiState.update {
                it.copy(
                    activeRoute = ActiveRoute.DASHBOARD,
                    runningMode = RunningMode.SCAN,
                    taskTitle = "Quick Scan (100 samples)",
                    progress = 0f,
                    currentLba = 0L,
                    totalScanBlocks = drive.totalBlocks,
                    badLbaBatchCount = 0,
                    speedMbSec = 0.0,
                    sectors = sectors.toList(),
                    statusNotice = null,
                )
            }

            val chunkSpan = (drive.totalBlocks / TOTAL_CELLS).coerceAtLeast(1L)
            for (cell in 0 until TOTAL_CELLS) {
                if (!isActive) break
                val startLba = (cell * chunkSpan).coerceAtMost((drive.totalBlocks - 1L).coerceAtLeast(0L))
                val readBlocks = minOf(
                    QUICK_SCAN_BLOCKS_PER_SAMPLE.toLong(),
                    (drive.totalBlocks - startLba).coerceAtLeast(1L),
                ).toInt()

                val res = driver.read10(startLba, readBlocks, drive.blockSize)
                if (!isActive) break

                totalBytesRead += readBlocks.toLong() * drive.blockSize
                val dynamicSpeed = computeDynamicSpeedMbSec(totalBytesRead, System.nanoTime() - scanStartNs)

                val cellState = when {
                    !res.passed -> {
                        badBatches += 1
                        driver.requestSense()
                        triggerBadSectorPulse()
                        SectorState.BAD
                    }
                    res.elapsedMs >= SLOW_THRESHOLD_MS -> SectorState.SLOW
                    else -> SectorState.OK
                }
                sectors[cell] = cellState
                spark += dynamicSpeed.toFloat()
                if (spark.size > 10) spark.removeAt(0)

                val pct = (cell + 1).toFloat() / TOTAL_CELLS
                _uiState.update {
                    it.copy(
                        progress = pct,
                        currentLba = startLba,
                        badLbaBatchCount = badBatches,
                        speedMbSec = dynamicSpeed,
                        sparkData = spark.toList(),
                        sectors = sectors.toList(),
                    )
                }
            }

            if (isActive) {
                hapticComplete()
                val badCount = sectors.count { it == SectorState.BAD }
                _uiState.update {
                    it.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "Quick Scan Complete (100 samples)",
                        progress = 1f,
                        currentLba = drive.totalBlocks,
                        statusNotice = if (badCount > 0) {
                            "Quick Scan (100 samples) found $badCount unreadable LBA sample(s)."
                        } else {
                            "Quick Scan (100 samples) passed. Run Full Scan to verify every LBA."
                        },
                    )
                }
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
            val sectors = MutableList(TOTAL_CELLS) { SectorState.UNSCANNED }
            val spark = mutableListOf<Float>()
            val totalBlocks = drive.totalBlocks
            val blockSize = drive.blockSize.coerceAtLeast(512)
            val batchBlocks = (FULL_SCAN_MAX_BATCH_BYTES / blockSize).coerceIn(1, 256)
            val scratchBuf = ByteArray(16_384)

            val scanStartNs = System.nanoTime()
            var totalBytesRead = 0L
            var badBatches = 0
            var lastUiEmitMs = 0L
            var lba = 0L

            _uiState.update {
                it.copy(
                    activeRoute = ActiveRoute.DASHBOARD,
                    runningMode = RunningMode.SCAN,
                    taskTitle = "Full Scan (All LBAs)",
                    progress = 0f,
                    currentLba = 0L,
                    totalScanBlocks = totalBlocks,
                    badLbaBatchCount = 0,
                    speedMbSec = 0.0,
                    sparkData = listOf(0f, 0f, 0f, 0f, 0f, 0f),
                    sectors = sectors.toList(),
                    statusNotice = null,
                )
            }

            while (lba < totalBlocks && isActive) {
                val readCount = minOf(batchBlocks.toLong(), totalBlocks - lba).toInt()
                val res = driver.read10Scan(lba, readCount, blockSize, scratchBuf)
                if (!isActive) break

                totalBytesRead += readCount.toLong() * blockSize
                val cellIdx = ((lba * TOTAL_CELLS) / totalBlocks).toInt().coerceIn(0, TOTAL_CELLS - 1)

                val batchState = when {
                    !res.passed -> {
                        badBatches += 1
                        driver.requestSense()
                        triggerBadSectorPulse()
                        SectorState.BAD
                    }
                    res.elapsedMs >= SLOW_THRESHOLD_MS -> SectorState.SLOW
                    else -> SectorState.OK
                }

                val prevCellState = sectors[cellIdx]
                val mergedState = mergeSectorState(prevCellState, batchState)
                sectors[cellIdx] = mergedState
                lba += readCount

                val nowMs = System.nanoTime() / 1_000_000L
                val forceEmit = batchState == SectorState.BAD || mergedState != prevCellState || lba >= totalBlocks
                if (forceEmit || nowMs - lastUiEmitMs >= FULL_SCAN_UI_UPDATE_INTERVAL_MS) {
                    lastUiEmitMs = nowMs
                    val dynamicSpeed = computeDynamicSpeedMbSec(totalBytesRead, System.nanoTime() - scanStartNs)
                    spark += dynamicSpeed.toFloat()
                    if (spark.size > 12) spark.removeAt(0)
                    val pct = (lba.toDouble() / totalBlocks.toDouble()).toFloat().coerceIn(0f, 1f)

                    _uiState.update {
                        it.copy(
                            progress = pct,
                            currentLba = lba,
                            badLbaBatchCount = badBatches,
                            speedMbSec = dynamicSpeed,
                            sparkData = spark.toList(),
                            sectors = sectors.toList(),
                        )
                    }
                }
            }

            if (isActive) {
                hapticComplete()
                val badRegions = sectors.count { it == SectorState.BAD }
                val finalSpeed = computeDynamicSpeedMbSec(totalBytesRead, System.nanoTime() - scanStartNs)
                _uiState.update {
                    it.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "Full Scan Complete",
                        progress = 1f,
                        currentLba = totalBlocks,
                        badLbaBatchCount = badBatches,
                        speedMbSec = finalSpeed,
                        sectors = sectors.toList(),
                        statusNotice = if (badBatches > 0) {
                            "Full Scan finished: $badBatches bad read batch(es) across $badRegions map region(s)."
                        } else {
                            String.format(
                                Locale.US,
                                "Full Scan verified all %,d LBAs (avg %.1f MB/s) — 0 bad sectors.",
                                totalBlocks,
                                finalSpeed,
                            )
                        },
                    )
                }
            }
        }
    }

    private fun startBadSectorRepair() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return
        val badIndices = _uiState.value.sectors.mapIndexedNotNull { idx, state ->
            if (state == SectorState.BAD) idx else null
        }
        if (badIndices.isEmpty()) {
            _uiState.update { it.copy(statusNotice = "No bad sectors flagged to repair.") }
            return
        }

        activeTaskJob?.cancel()
        activeTaskJob = usbSessionScope.launch {
            val sectors = _uiState.value.sectors.toMutableList()
            val spark = _uiState.value.sparkData.toMutableList()
            val chunkSpan = (drive.totalBlocks / TOTAL_CELLS).coerceAtLeast(1L)

            _uiState.update {
                it.copy(
                    activeRoute = ActiveRoute.DASHBOARD,
                    runningMode = RunningMode.REPAIR,
                    taskTitle = "Zero-Fill & VERIFY(10) Repair",
                    progress = 0f,
                    statusNotice = null,
                )
            }

            var repaired = 0
            badIndices.forEachIndexed { step, cellIdx ->
                if (!isActive) return@forEachIndexed
                val targetLba = (cellIdx * chunkSpan).coerceAtMost((drive.totalBlocks - 1L).coerceAtLeast(0L))
                val writeBlocks = minOf(
                    QUICK_SCAN_BLOCKS_PER_SAMPLE.toLong(),
                    (drive.totalBlocks - targetLba).coerceAtLeast(1L),
                ).toInt()
                val zeroBuf = ByteArray(writeBlocks * drive.blockSize)

                val wr = driver.write10(targetLba, zeroBuf, drive.blockSize)
                val vr = if (wr.passed) driver.verify10(targetLba, writeBlocks) else wr
                if (vr.passed) {
                    sectors[cellIdx] = SectorState.OK
                    repaired += 1
                } else {
                    driver.requestSense()
                }

                val mbPerSec = (zeroBuf.size / (1024.0 * 1024.0)) / (wr.elapsedMs.coerceAtLeast(1L) / 1000.0)
                spark += mbPerSec.toFloat()
                if (spark.size > 10) spark.removeAt(0)

                _uiState.update {
                    it.copy(
                        progress = (step + 1).toFloat() / badIndices.size,
                        currentLba = targetLba,
                        speedMbSec = mbPerSec,
                        sparkData = spark.toList(),
                        sectors = sectors.toList(),
                    )
                }
            }

            driver.synchronizeCache10()
            if (isActive) {
                hapticComplete()
                _uiState.update {
                    it.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = if (repaired == badIndices.size) "Bad Sectors Reallocated" else "Repair Partial",
                        statusNotice = "Zero-filled & verified $repaired / ${badIndices.size} bad LBA cluster(s).",
                    )
                }
            }
        }
    }

    private fun startFormatDrive() {
        val drive = _uiState.value.activeDrive ?: return
        val driver = activeDriver ?: return

        val sectors = MutableList(TOTAL_CELLS) { SectorState.UNSCANNED }
        _uiState.update {
            it.copy(
                activeRoute = ActiveRoute.DASHBOARD,
                runningMode = RunningMode.FORMAT,
                taskTitle = "Preparing Raw FAT32 Format",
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

            val res = Fat32Formatter.formatFat32(
                driver = driver,
                totalBlocks = drive.totalBlocks,
                blockSize = drive.blockSize,
            ) { p ->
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

            res.onSuccess {
                val updatedPartTable = driver.readPartitionTable(drive.blockSize)
                hapticComplete()
                _uiState.update { state ->
                    state.copy(
                        runningMode = RunningMode.IDLE,
                        taskTitle = "FAT32 Format Complete",
                        progress = 1f,
                        activeDrive = state.activeDrive?.copy(
                            partitionScheme = updatedPartTable.scheme,
                            diskGuid = updatedPartTable.diskGuid,
                            partitions = updatedPartTable.partitions,
                        ),
                        statusNotice = "Clean MBR + FAT32 volume written to ${drive.productName}.",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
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
        _uiState.update {
            it.copy(
                runningMode = RunningMode.IDLE,
                taskTitle = "Operation Cancelled",
                statusNotice = String.format(
                    Locale.US,
                    "Operation cancelled at LBA %,d.",
                    it.currentLba,
                ),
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
