package com.usbrepair.diagnostics.usb

import java.util.Locale

enum class SectorState {
    UNSCANNED,
    OK,
    SLOW,
    BAD,
}

enum class ActiveRoute(val title: String, val subtitle: String) {
    DASHBOARD("USB Repair", "OTG Host Ready"),
    SCAN("Surface Scan", "Read Test"),
    FORMAT("Format Drive", "FAT32 · Erases Data"),
    INFO("USB Drive Info", "Descriptors"),
    SCSI("SCSI Console", "Bulk Transport"),
    HEALTH("Health Check", "Diagnostics"),
}

enum class RunningMode {
    IDLE,
    SCAN,
    REPAIR,
    FORMAT,
}

enum class ScanMode {
    QUICK,
    FULL,
}

enum class DestructiveAction {
    FORMAT,
    REPAIR,
}

enum class ScsiCommandType(val label: String, val opcodeHex: String) {
    INQUIRY("INQUIRY", "0x12"),
    TEST_UNIT_READY("TEST UNIT READY", "0x00"),
    READ_CAPACITY("READ CAPACITY", "0x25"),
    REQUEST_SENSE("REQUEST SENSE", "0x03"),
    START_STOP_UNIT("START STOP UNIT", "0x1B"),
}

data class PartitionEntry(
    val index: Int,
    val name: String,
    val typeLabel: String,
    val startLba: Long,
    val sectorCount: Long,
    val sizeLabel: String,
)

data class SmartAttribute(
    val id: String,
    val name: String,
    val value: Int,
    val worst: Int,
    val threshold: Int,
    val raw: String,
    val warn: Boolean,
)

data class FlashZonePoint(
    val zone: String,
    val readMbSec: Double,
    val errors: Int,
)

data class ScsiLogEntry(
    val id: Long,
    val command: String,
    val cdbHex: String,
    val cswStatus: String,
    val passed: Boolean,
    val rawHex: String,
    val parsed: String,
    val timestamp: String,
)

data class UsbDriveInfo(
    val deviceId: Int,
    val deviceName: String,
    val productName: String,
    val manufacturer: String,
    val vendorId: Int,
    val productId: Int,
    val serial: String,
    val interfaceNumber: Int,
    val maxPacketIn: Int,
    val maxPacketOut: Int,
    val blockSize: Int,
    val totalBlocks: Long,
    val capacityLabel: String,
    val partitionScheme: String,
    val diskGuid: String? = null,
    val partitions: List<PartitionEntry> = emptyList(),
    val supportsSatSmart: Boolean = false,
    val smartAttributes: List<SmartAttribute> = emptyList(),
    val flashZoneProfile: List<FlashZonePoint> = emptyList(),
) {
    val vendorIdHex: String get() = String.format(Locale.US, "0x%04X", vendorId)
    val productIdHex: String get() = String.format(Locale.US, "0x%04X", productId)
    val shortBusPath: String
        get() = if (deviceName.length >= 7) deviceName.takeLast(7) else deviceName.ifEmpty { "---" }
}

fun formatCapacityBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    val tb = gb * 1024.0
    return when {
        bytes >= tb -> String.format(Locale.US, "%.2f TB", bytes / tb)
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.2f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun ByteArray.toHexString(maxBytes: Int = size): String {
    val limit = minOf(size, maxBytes)
    if (limit == 0) return "(no payload)"
    val sb = StringBuilder(limit * 3)
    for (i in 0 until limit) {
        if (i > 0) sb.append(' ')
        sb.append(String.format(Locale.US, "%02X", this[i].toInt() and 0xFF))
    }
    if (size > limit) sb.append(" ...")
    return sb.toString()
}
