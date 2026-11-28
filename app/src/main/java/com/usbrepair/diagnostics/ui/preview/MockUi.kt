package com.usbrepair.diagnostics.ui.preview

import com.usbrepair.diagnostics.ui.AppTab
import com.usbrepair.diagnostics.ui.LogLevel
import com.usbrepair.diagnostics.ui.OperationLogEntry
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.usb.FlashZonePoint
import com.usbrepair.diagnostics.usb.PartitionEntry
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.ScanMode
import com.usbrepair.diagnostics.usb.ScsiLogEntry
import com.usbrepair.diagnostics.usb.SectorState
import com.usbrepair.diagnostics.usb.UsbDriveInfo

/** A named mock state and the tab that best shows it. */
data class MockScenario(val name: String, val state: UsbRepairUiState, val tab: AppTab)

/** Realistic fake states for @Preview functions and the in-app "Preview with mock data" menu. */
object MockUi {

    val drive = UsbDriveInfo(
        deviceId = 1002,
        deviceName = "/dev/bus/usb/001/004",
        productName = "SanDisk Ultra Fit",
        manufacturer = "SanDisk",
        vendorId = 0x0781,
        productId = 0x5583,
        serial = "4C530001230512108412",
        interfaceNumber = 0,
        maxPacketIn = 512,
        maxPacketOut = 512,
        blockSize = 512,
        totalBlocks = 60_088_320L,
        capacityLabel = "28.65 GB",
        partitionScheme = "MBR",
        partitions = listOf(PartitionEntry(1, "Primary", "FAT32 (LBA) 0x0C", 2048, 60_086_272L, "28.65 GB")),
        flashZoneProfile = listOf(
            FlashZonePoint("0%", 92.4, 0),
            FlashZonePoint("20%", 88.1, 0),
            FlashZonePoint("40%", 87.6, 0),
            FlashZonePoint("60%", 41.2, 0),
            FlashZonePoint("80%", 0.0, 1),
            FlashZonePoint("100%", 86.9, 0),
        ),
    )

    private fun log(id: Long, t: String, level: LogLevel, msg: String) = OperationLogEntry(id, t, level, msg)

    private val connectLogs = listOf(
        log(3, "14:02:11", LogLevel.SUCCESS, "Connected to SanDisk Ultra Fit (28.65 GB)"),
        log(2, "14:02:10", LogLevel.INFO, "Probing USB Mass Storage..."),
        log(1, "14:02:09", LogLevel.INFO, "Requesting Android USB Host permission for SanDisk Ultra Fit..."),
    )

    private val scsiLogs = listOf(
        ScsiLogEntry(
            id = 12,
            command = "REQUEST SENSE (0x03)",
            cdbHex = "03 00 00 00 12 00",
            cswStatus = "FAILED",
            passed = false,
            rawHex = "70 00 03 00 00 00 00 0A 00 00 00 00 11 00 00 00 00 00",
            parsed = "Sense Key: 0x03 (MEDIUM ERROR) · ASC: 0x11 · ASCQ: 0x00",
            timestamp = "14:05:44",
        ),
        ScsiLogEntry(
            id = 11,
            command = "READ CAPACITY(10) (0x25)",
            cdbHex = "25 00 00 00 00 00 00 00 00 00",
            cswStatus = "PASSED",
            passed = true,
            rawHex = "03 94 E7 FF 00 00 02 00",
            parsed = "Last LBA: 60,088,319 · Block: 512 B · Total: 28.65 GB",
            timestamp = "14:02:10",
        ),
        ScsiLogEntry(
            id = 10,
            command = "INQUIRY (0x12)",
            cdbHex = "12 00 00 00 24 00",
            cswStatus = "PASSED",
            passed = true,
            rawHex = "00 80 06 02 1F 00 00 00 53 61 6E 44 69 73 6B 20 ...",
            parsed = "Vendor: SanDisk · Product: Ultra Fit · Rev: 1.00",
            timestamp = "14:02:10",
        ),
    )

    private fun cells(scanned: Int, bad: Set<Int> = emptySet(), slow: Set<Int> = emptySet()) =
        List(100) { i ->
            when {
                i >= scanned -> SectorState.UNSCANNED
                i in bad -> SectorState.BAD
                i in slow -> SectorState.SLOW
                else -> SectorState.OK
            }
        }

    private const val SCAN_RESULT = "Full Scan finished: 4,096 unreadable LBA(s) in 3 region(s) (2.00 MB)."
    private const val FORMAT_RESULT =
        "FAT32 volume created on SanDisk Ultra Fit: 28.62 GB free, 16.0 KB clusters. Eject to use it in File Manager."

    val disconnected = UsbRepairUiState(
        activityLog = listOf(log(1, "14:01:58", LogLevel.INFO, "Waiting for a USB Mass Storage device on the OTG bus")),
    )

    val connecting = UsbRepairUiState(taskTitle = "Probing USB Mass Storage...", activityLog = connectLogs.drop(1))

    val connectedIdle = UsbRepairUiState(
        activeDrive = drive.copy(flashZoneProfile = emptyList()),
        taskTitle = "Ready for Surface Scan",
        totalScanBlocks = drive.totalBlocks,
        scsiLogs = scsiLogs.drop(1),
        activityLog = connectLogs,
    )

    val fullScanRunning = connectedIdle.copy(
        activeDrive = drive,
        scanMode = ScanMode.FULL,
        runningMode = RunningMode.SCAN,
        lastMode = RunningMode.SCAN,
        taskTitle = "Full Scan (All LBAs)",
        progress = 0.64f,
        currentLba = 38_456_525L,
        badLbaBatchCount = 2,
        speedMbSec = 38.7,
        sectors = cells(scanned = 64, bad = setOf(58, 61), slow = setOf(57, 59, 60)),
        scsiLogs = scsiLogs,
        activityLog = listOf(
            log(7, "14:05:44", LogLevel.ERROR, "Unreadable LBA batch near LBA 36,654,000"),
            log(6, "14:05:12", LogLevel.ERROR, "Unreadable LBA batch near LBA 34,851,000"),
            log(5, "14:03:02", LogLevel.INFO, "Full Scan (All LBAs)"),
            log(4, "14:02:58", LogLevel.SUCCESS, "Quick Scan (100 samples) passed. Run Full Scan to verify every LBA."),
        ) + connectLogs,
    )

    val scanComplete = fullScanRunning.copy(
        runningMode = RunningMode.IDLE,
        taskTitle = "Full Scan Complete",
        progress = 1f,
        currentLba = drive.totalBlocks,
        speedMbSec = 36.2,
        sectors = cells(scanned = 100, bad = setOf(58, 61, 83), slow = setOf(57, 59, 60)),
        statusNotice = SCAN_RESULT,
        lastResult = SCAN_RESULT,
        activityLog = listOf(
            log(9, "14:12:30", LogLevel.ERROR, SCAN_RESULT),
            log(8, "14:12:30", LogLevel.SUCCESS, "Full Scan Complete"),
        ) + fullScanRunning.activityLog,
    )

    val repairing = scanComplete.copy(
        runningMode = RunningMode.REPAIR,
        lastMode = RunningMode.REPAIR,
        taskTitle = "Zero-Fill & Verify Repair",
        progress = 0.45f,
        currentLba = 36_654_120L,
        speedMbSec = 12.4,
        statusNotice = null,
        lastResult = null,
        activityLog = listOf(log(10, "14:13:05", LogLevel.INFO, "Zero-Fill & Verify Repair")) + scanComplete.activityLog,
    )

    val repairComplete = repairing.copy(
        runningMode = RunningMode.IDLE,
        taskTitle = "Repair Partial",
        progress = 1f,
        sectors = cells(scanned = 100, bad = setOf(83), slow = setOf(57, 59, 60)),
        lastResult = "Zero-filled & verified 2 / 3 bad region(s). Remaining regions are permanently damaged — replace the drive.",
    )

    val formatting = connectedIdle.copy(
        runningMode = RunningMode.FORMAT,
        lastMode = RunningMode.FORMAT,
        taskTitle = "Writing FAT #1 (7.33 MB)",
        progress = 0.42f,
        currentLba = 25_237_094L,
        speedMbSec = 61.3,
        activityLog = listOf(
            log(6, "14:20:05", LogLevel.INFO, "Writing FAT #1 (7.33 MB)"),
            log(5, "14:20:01", LogLevel.INFO, "Clearing reserved sectors"),
            log(4, "14:20:00", LogLevel.INFO, "Preparing FAT32 Format"),
        ) + connectLogs,
    )

    val formatComplete = formatting.copy(
        runningMode = RunningMode.IDLE,
        taskTitle = "FAT32 Format Complete",
        progress = 1f,
        currentLba = 0L,
        lastResult = FORMAT_RESULT,
        activityLog = listOf(
            log(8, "14:21:40", LogLevel.SUCCESS, FORMAT_RESULT),
            log(7, "14:21:40", LogLevel.SUCCESS, "FAT32 Format Complete"),
        ) + formatting.activityLog,
    )

    val ejected = UsbRepairUiState(
        isEjected = true,
        ejectedDeviceName = drive.productName,
        taskTitle = "Ejected - Available in File Manager",
        activityLog = listOf(log(10, "14:25:40", LogLevel.SUCCESS, "Drive released. Check Android File Manager.")) + connectLogs,
    )

    val scenarios: List<MockScenario> = listOf(
        MockScenario("No drive", disconnected, AppTab.SCAN),
        MockScenario("Connecting", connecting, AppTab.SCAN),
        MockScenario("Connected · idle", connectedIdle, AppTab.SCAN),
        MockScenario("Full scan running", fullScanRunning, AppTab.SCAN),
        MockScenario("Scan done · bad sectors", scanComplete, AppTab.SCAN),
        MockScenario("Repair ready", scanComplete.copy(statusNotice = null), AppTab.REPAIR),
        MockScenario("Repairing", repairing, AppTab.REPAIR),
        MockScenario("Repair finished", repairComplete, AppTab.REPAIR),
        MockScenario("Formatting", formatting, AppTab.FORMAT),
        MockScenario("Format complete", formatComplete, AppTab.FORMAT),
        MockScenario("Live logs", fullScanRunning, AppTab.LOGS),
        MockScenario("Ejected", ejected, AppTab.SCAN),
    )
}
