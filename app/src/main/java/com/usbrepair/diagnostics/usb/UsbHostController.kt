package com.usbrepair.diagnostics.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UsbEndpoints(
    val usbInterface: UsbInterface,
    val bulkIn: UsbEndpoint,
    val bulkOut: UsbEndpoint,
)

data class DeviceProbeResult(
    val driver: ScsiBotDriver,
    val connection: UsbDeviceConnection,
    val usbInterface: UsbInterface,
    val info: UsbDriveInfo,
    val initialLogs: List<ScsiLogEntry>,
)

/**
 * Coordinates Android UsbManager discovery, PendingIntent permission requests,
 * Bulk-Only interface claiming, and initial SCSI device probing.
 */
class UsbHostController(private val context: Context) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.usbrepair.diagnostics.USB_PERMISSION"
        private const val SUBCLASS_SCSI = 6
        private const val PROTOCOL_BOT = 80
    }

    private val usbManager: UsbManager =
        context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun listAttachedDevices(): List<UsbDevice> =
        usbManager.deviceList.values.sortedBy { it.deviceId }

    fun listMassStorageDevices(): List<UsbDevice> =
        listAttachedDevices().filter { findMassStorageEndpoints(it) != null }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, device.deviceId, intent, flags)
        usbManager.requestPermission(device, pendingIntent)
    }

    fun registerUsbReceiver(
        hostContext: Context,
        onPermissionResult: (UsbDevice, Boolean) -> Unit,
        onDeviceAttached: (UsbDevice) -> Unit,
        onDeviceDetached: (UsbDevice) -> Unit,
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val device = IntentCompat.getParcelableExtra(
                    intent,
                    UsbManager.EXTRA_DEVICE,
                    UsbDevice::class.java,
                ) ?: return
                when (intent.action) {
                    ACTION_USB_PERMISSION -> {
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        onPermissionResult(device, granted)
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> onDeviceAttached(device)
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> onDeviceDetached(device)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            hostContext,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return receiver
    }

    fun findMassStorageEndpoints(device: UsbDevice): UsbEndpoints? {
        var fallback: UsbEndpoints? = null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass != UsbConstants.USB_CLASS_MASS_STORAGE) continue
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN && epIn == null) {
                        epIn = ep
                    } else if (ep.direction == UsbConstants.USB_DIR_OUT && epOut == null) {
                        epOut = ep
                    }
                }
            }
            if (epIn != null && epOut != null) {
                val candidate = UsbEndpoints(iface, epIn, epOut)
                if (iface.interfaceSubclass == SUBCLASS_SCSI && iface.interfaceProtocol == PROTOCOL_BOT) {
                    return candidate
                }
                if (fallback == null) fallback = candidate
            }
        }
        return fallback
    }

    fun openAndProbe(
        device: UsbDevice,
        permissionGranted: Boolean,
        nextLogId: () -> Long,
    ): Result<DeviceProbeResult> {
        if (!permissionGranted || !usbManager.hasPermission(device)) {
            return Result.failure(SecurityException("USB permission not granted for ${device.deviceName}"))
        }
        val endpoints = findMassStorageEndpoints(device)
            ?: return Result.failure(IllegalStateException("Device has no USB Mass Storage Bulk-Only interface"))

        val connection = usbManager.openDevice(device)
            ?: return Result.failure(IllegalStateException("UsbManager.openDevice() returned null"))

        // Force-claim (force = true) detaches Android's kernel usb-storage driver (vold)
        // so the File Manager hides the drive while this app holds raw Bulk-Only access.
        if (!usbManager.hasPermission(device) || !connection.claimInterface(endpoints.usbInterface, true)) {
            connection.close()
            return Result.failure(IllegalStateException("Failed to claim USB Mass Storage interface"))
        }

        val driver = ScsiBotDriver(
            UsbBulkTransport(
                connection = connection,
                usbInterface = endpoints.usbInterface,
                endpointIn = endpoints.bulkIn,
                endpointOut = endpoints.bulkOut,
            ),
        )

        val logs = mutableListOf<ScsiLogEntry>()
        val inquiry = driver.inquiry()
        logs += ScsiLogEntry(
            id = nextLogId(),
            command = "INQUIRY (0x12)",
            cdbHex = inquiry.raw.cdb.toHexString(),
            cswStatus = inquiry.raw.cswStatusLabel,
            passed = inquiry.raw.passed,
            rawHex = inquiry.raw.data.toHexString(36),
            parsed = "Type: 0x%02X · %s · Vendor: %s · Product: %s %s".format(
                Locale.US,
                inquiry.peripheralType,
                if (inquiry.removable) "Removable" else "Fixed",
                inquiry.vendor.ifBlank { "N/A" },
                inquiry.product.ifBlank { "N/A" },
                inquiry.revision,
            ).trim(),
            timestamp = nowTimestamp(),
        )

        // Freshly attached drives report UNIT ATTENTION / BECOMING READY for a few commands;
        // poll TEST UNIT READY (clearing sense each time) until the medium is ready.
        val (tur, turSense) = driver.waitUntilReady()
        logs += ScsiLogEntry(
            id = nextLogId(),
            command = "TEST UNIT READY (0x00)",
            cdbHex = tur.cdb.toHexString(),
            cswStatus = tur.cswStatusLabel,
            passed = tur.passed,
            rawHex = if (tur.passed) "CSW OK (residue=${tur.dataResidue}B)" else (tur.errorMessage ?: "CHECK CONDITION"),
            parsed = if (tur.passed) "Media Ready · ${tur.elapsedMs} ms" else "Unit not ready · ${turSense?.summary ?: "no sense"}",
            timestamp = nowTimestamp(),
        )

        val capacity = driver.readCapacity()
        // A drive that can't report capacity stays connected (SCSI console still works) but the
        // failure reason is logged so the user knows why scan/format are unavailable.
        val capacityFailure = if (!capacity.raw.passed || capacity.totalBlocks <= 0L) {
            val sense = driver.requestSense()
            if (sense.senseKey != 0xFF) sense.summary else (capacity.raw.errorMessage ?: capacity.raw.cswStatusLabel)
        } else {
            null
        }
        logs += ScsiLogEntry(
            id = nextLogId(),
            command = if (capacity.raw.cdb[0] == 0x9E.toByte()) "READ CAPACITY(16) (0x9E)" else "READ CAPACITY(10) (0x25)",
            cdbHex = capacity.raw.cdb.toHexString(),
            cswStatus = capacity.raw.cswStatusLabel,
            passed = capacity.raw.passed,
            rawHex = capacity.raw.data.toHexString(8),
            parsed = capacityFailure?.let { "Capacity unavailable · $it" } ?: "Last LBA: %,d · Block: %d B · Total: %s".format(
                Locale.US,
                capacity.lastLba,
                capacity.blockSize,
                formatCapacityBytes(capacity.totalBlocks * capacity.blockSize),
            ),
            timestamp = nowTimestamp(),
        )

        val partTable = driver.readPartitionTable(capacity.blockSize)
        val smartAttrs = driver.readSatSmartAttributes()

        val serial = runCatching { device.serialNumber }.getOrNull().orEmpty().ifBlank { "N/A" }
        val productName = device.productName?.takeIf { it.isNotBlank() }
            ?: inquiry.product.takeIf { it.isNotBlank() }
            ?: "USB Mass Storage"
        val manufacturer = device.manufacturerName?.takeIf { it.isNotBlank() }
            ?: inquiry.vendor.takeIf { it.isNotBlank() }
            ?: "Generic USB"

        val info = UsbDriveInfo(
            deviceId = device.deviceId,
            deviceName = device.deviceName,
            productName = productName,
            manufacturer = manufacturer,
            vendorId = device.vendorId,
            productId = device.productId,
            serial = serial,
            interfaceNumber = endpoints.usbInterface.id,
            maxPacketIn = endpoints.bulkIn.maxPacketSize,
            maxPacketOut = endpoints.bulkOut.maxPacketSize,
            blockSize = capacity.blockSize,
            totalBlocks = capacity.totalBlocks,
            capacityLabel = formatCapacityBytes(capacity.totalBlocks * capacity.blockSize),
            partitionScheme = partTable.scheme,
            diskGuid = partTable.diskGuid,
            partitions = partTable.partitions,
            supportsSatSmart = smartAttrs.isNotEmpty(),
            smartAttributes = smartAttrs,
        )

        return Result.success(
            DeviceProbeResult(
                driver = driver,
                connection = connection,
                usbInterface = endpoints.usbInterface,
                info = info,
                initialLogs = logs.reversed(),
            ),
        )
    }

    /**
     * Releases the claimed USB Mass Storage interface and closes the connection,
     * allowing Android's Volume Daemon (vold) to detect and mount the drive again.
     */
    fun ejectDevice(connection: UsbDeviceConnection, usbInterface: UsbInterface) {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    fun nowTimestamp(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
}
