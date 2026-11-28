package com.usbrepair.diagnostics.usb

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface

/**
 * Android implementation of [BulkTransport] on top of UsbDeviceConnection bulk/control transfers.
 */
class UsbBulkTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val endpointIn: UsbEndpoint,
    private val endpointOut: UsbEndpoint,
) : BulkTransport {

    private companion object {
        const val REQ_TYPE_CLASS_IFACE_OUT = 0x21
        const val REQ_TYPE_STD_ENDPOINT_OUT = 0x02
        const val REQ_BOT_RESET = 0xFF
        const val REQ_CLEAR_FEATURE = 0x01
        const val FEATURE_ENDPOINT_HALT = 0x00
    }

    override val maxPacketIn: Int get() = endpointIn.maxPacketSize
    override val maxPacketOut: Int get() = endpointOut.maxPacketSize

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        connection.bulkTransfer(endpointIn, buffer, offset, length, timeoutMs)

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int =
        connection.bulkTransfer(endpointOut, buffer, offset, length, timeoutMs)

    override fun clearHalt(directionIn: Boolean) {
        val ep = if (directionIn) endpointIn else endpointOut
        connection.controlTransfer(
            REQ_TYPE_STD_ENDPOINT_OUT,
            REQ_CLEAR_FEATURE,
            FEATURE_ENDPOINT_HALT,
            ep.address,
            null,
            0,
            1000,
        )
    }

    override fun bulkOnlyMassStorageReset() {
        connection.controlTransfer(
            REQ_TYPE_CLASS_IFACE_OUT,
            REQ_BOT_RESET,
            0,
            usbInterface.id,
            null,
            0,
            2000,
        )
    }

    override fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }
}
