package com.usbrepair.diagnostics.usb

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class ScsiTransferResult(
    val cdb: ByteArray,
    val data: ByteArray,
    val cswStatus: Int,
    val dataResidue: Int,
    val elapsedMs: Long,
    val errorMessage: String? = null,
) {
    val passed: Boolean get() = errorMessage == null && cswStatus == 0

    val cswStatusLabel: String
        get() = when {
            errorMessage != null -> "TRANSPORT ERR"
            cswStatus == 0 -> "PASSED (0x00)"
            cswStatus == 1 -> "CHECK CONDITION (0x01)"
            cswStatus == 2 -> "PHASE ERROR (0x02)"
            else -> String.format(Locale.US, "STATUS (0x%02X)", cswStatus)
        }
}

data class InquiryData(
    val peripheralType: Int,
    val removable: Boolean,
    val vendor: String,
    val product: String,
    val revision: String,
    val raw: ScsiTransferResult,
)

data class CapacityData(
    val lastLba: Long,
    val blockSize: Int,
    val totalBlocks: Long,
    val raw: ScsiTransferResult,
)

data class SenseData(
    val senseKey: Int,
    val asc: Int,
    val ascq: Int,
    val description: String,
    val raw: ScsiTransferResult,
)

data class PartitionTableInfo(
    val scheme: String,
    val diskGuid: String?,
    val partitions: List<PartitionEntry>,
)

enum class CswOutcome {
    PASSED,
    FAILED,
    PHASE_ERROR,
    INVALID,
}

data class ParsedCsw(
    val signature: Int,
    val tag: Int,
    val dataResidue: Int,
    val status: Int,
    val outcome: CswOutcome,
)

data class MbrParseResult(
    val hasBootSignature: Boolean,
    val isGptProtective: Boolean,
    val partitions: List<PartitionEntry>,
)

/**
 * Native Android USB Mass Storage Bulk-Only Transport (BOT) SCSI driver
 * built directly on UsbDeviceConnection / UsbInterface / UsbEndpoint bulkTransfer.
 */
class ScsiBotDriver(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    val bulkIn: UsbEndpoint,
    val bulkOut: UsbEndpoint,
    private val lun: Byte = 0,
) : Closeable {

    private val tagCounter = AtomicInteger(1)
    private val ioLock = Any()

    @Volatile
    private var closed = false

    companion object {
        // Wire bytes "USBC" = 55 53 42 43 (0x55534243 big-endian / 0x43425355 little-endian)
        const val CBW_SIGNATURE_BE = 0x55534243
        const val CBW_SIGNATURE_LE = 0x43425355
        // Wire bytes "USBS" = 55 53 42 53 (0x55534253 big-endian / 0x53425355 little-endian)
        const val CSW_SIGNATURE_BE = 0x55534253
        const val CSW_SIGNATURE_LE = 0x53425355
        const val CBW_SIZE = 31
        const val CSW_SIZE = 13
        const val FLAG_DATA_IN = 0x80.toByte()
        const val FLAG_DATA_OUT = 0x00.toByte()
        private const val MAX_CHUNK_BYTES = 16384

        private const val REQ_TYPE_CLASS_IFACE_OUT = 0x21
        private const val REQ_TYPE_STD_ENDPOINT_OUT = 0x02
        private const val REQ_BOT_RESET = 0xFF
        private const val REQ_CLEAR_FEATURE = 0x01
        private const val FEATURE_ENDPOINT_HALT = 0x00

        fun buildCbw(
            tag: Int,
            dataLength: Int,
            directionIn: Boolean,
            lun: Byte = 0,
            cdb: ByteArray,
        ): ByteArray {
            val clampedCdbLen = cdb.size.coerceIn(1, 16)
            return ByteBuffer.allocate(CBW_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(CBW_SIGNATURE_LE)
                putInt(tag)
                putInt(dataLength)
                put(if (directionIn) FLAG_DATA_IN else FLAG_DATA_OUT)
                put((lun.toInt() and 0x0F).toByte())
                put((clampedCdbLen and 0x1F).toByte())
                put(cdb, 0, clampedCdbLen)
            }.array()
        }

        fun parseCsw(csw: ByteArray, expectedTag: Int): ParsedCsw {
            if (csw.size < CSW_SIZE) {
                return ParsedCsw(0, 0, 0, -1, CswOutcome.INVALID)
            }
            val buf = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
            val sig = buf.int
            val tag = buf.int
            val residue = buf.int
            val status = buf.get().toInt() and 0xFF
            if (sig != CSW_SIGNATURE_LE || tag != expectedTag) {
                return ParsedCsw(sig, tag, residue, status, CswOutcome.INVALID)
            }
            val outcome = when (status) {
                0 -> CswOutcome.PASSED
                1 -> CswOutcome.FAILED
                2 -> CswOutcome.PHASE_ERROR
                else -> CswOutcome.INVALID
            }
            return ParsedCsw(sig, tag, residue, status, outcome)
        }

        fun parseMbrSector(mbr: ByteArray, blockSize: Int = 512): MbrParseResult {
            if (mbr.size < 512) {
                return MbrParseResult(hasBootSignature = false, isGptProtective = false, partitions = emptyList())
            }
            val hasBootSig = (mbr[510].toInt() and 0xFF) == 0x55 && (mbr[511].toInt() and 0xFF) == 0xAA
            if (!hasBootSig) {
                return MbrParseResult(hasBootSignature = false, isGptProtective = false, partitions = emptyList())
            }
            val mbrBuf = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
            var isGptProtective = false
            val entries = mutableListOf<PartitionEntry>()

            for (slot in 0 until 4) {
                val base = 446 + slot * 16
                val partType = mbr[base + 4].toInt() and 0xFF
                val startLba = mbrBuf.getInt(base + 8).toLong() and 0xFFFFFFFFL
                val sectorCount = mbrBuf.getInt(base + 12).toLong() and 0xFFFFFFFFL
                if (partType == 0xEE) {
                    isGptProtective = true
                }
                if (partType != 0x00 && sectorCount > 0L) {
                    entries += PartitionEntry(
                        index = slot + 1,
                        name = "Partition ${slot + 1}",
                        typeLabel = mbrPartitionTypeLabel(partType),
                        startLba = startLba,
                        sectorCount = sectorCount,
                        sizeLabel = formatCapacityBytes(sectorCount * blockSize),
                    )
                }
            }
            return MbrParseResult(
                hasBootSignature = true,
                isGptProtective = isGptProtective,
                partitions = entries,
            )
        }

        fun buildRead10Cdb(lba: Long, blockCount: Int): ByteArray {
            val clampedCount = blockCount.coerceIn(1, 0xFFFF)
            return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                put(0x28.toByte())
                put(0x00.toByte())
                putInt((lba and 0xFFFFFFFFL).toInt())
                put(0x00.toByte())
                putShort(clampedCount.toShort())
                put(0x00.toByte())
            }.array()
        }

        internal fun mbrPartitionTypeLabel(type: Int): String = when (type) {
            0x07 -> "NTFS / exFAT (0x07)"
            0x0B -> "FAT32 CHS (0x0B)"
            0x0C -> "FAT32 LBA (0x0C)"
            0x0E -> "FAT16 LBA (0x0E)"
            0x83 -> "Linux Native (0x83)"
            0xEE -> "GPT Protective (0xEE)"
            0xEF -> "EFI System (0xEF)"
            else -> String.format(Locale.US, "Type 0x%02X", type)
        }
    }

    fun bulkOnlyReset() {
        synchronized(ioLock) {
            connection.controlTransfer(
                REQ_TYPE_CLASS_IFACE_OUT,
                REQ_BOT_RESET,
                0,
                usbInterface.id,
                null,
                0,
                2000,
            )
            clearEndpointHalt(bulkIn)
            clearEndpointHalt(bulkOut)
        }
    }

    private fun clearEndpointHalt(endpoint: UsbEndpoint) {
        connection.controlTransfer(
            REQ_TYPE_STD_ENDPOINT_OUT,
            REQ_CLEAR_FEATURE,
            FEATURE_ENDPOINT_HALT,
            endpoint.address,
            null,
            0,
            1000,
        )
    }

    fun executeScsi(
        cdb: ByteArray,
        dataLength: Int,
        directionIn: Boolean,
        writeData: ByteArray? = null,
        timeoutMs: Int = 5000,
    ): ScsiTransferResult = synchronized(ioLock) {
        val startNs = System.nanoTime()
        if (closed) {
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = 0L,
                errorMessage = "USB device disconnected",
            )
        }
        val tag = tagCounter.getAndIncrement()
        val cbw = buildCbw(tag, dataLength, directionIn, lun, cdb)

        val cbwSent = connection.bulkTransfer(bulkOut, cbw, cbw.size, timeoutMs)
        if (cbwSent != CBW_SIZE) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CBW bulkTransfer OUT failed (sent=$cbwSent)",
            )
        }

        val payload = if (directionIn && dataLength > 0) ByteArray(dataLength) else ByteArray(0)
        var dataStalled = false

        if (dataLength > 0) {
            if (directionIn) {
                var offset = 0
                val chunkBuf = ByteArray(minOf(dataLength, MAX_CHUNK_BYTES))
                while (offset < dataLength && !closed) {
                    val toRead = minOf(chunkBuf.size, dataLength - offset)
                    val read = connection.bulkTransfer(bulkIn, chunkBuf, toRead, timeoutMs)
                    if (read < 0) {
                        if (!closed) clearEndpointHalt(bulkIn)
                        dataStalled = true
                        break
                    }
                    System.arraycopy(chunkBuf, 0, payload, offset, read)
                    offset += read
                    if (read < toRead) break
                }
            } else {
                val src = writeData ?: ByteArray(dataLength)
                var offset = 0
                val chunkBuf = ByteArray(minOf(dataLength, MAX_CHUNK_BYTES))
                while (offset < dataLength && !closed) {
                    val toWrite = minOf(chunkBuf.size, dataLength - offset)
                    System.arraycopy(src, offset, chunkBuf, 0, toWrite)
                    val written = connection.bulkTransfer(bulkOut, chunkBuf, toWrite, timeoutMs)
                    if (written < 0) {
                        if (!closed) clearEndpointHalt(bulkOut)
                        dataStalled = true
                        break
                    }
                    offset += written
                    if (written < toWrite) break
                }
            }
        }

        if (closed) {
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = payload,
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "USB device disconnected during transfer",
            )
        }

        val csw = ByteArray(CSW_SIZE)
        var cswRead = connection.bulkTransfer(bulkIn, csw, csw.size, timeoutMs)
        if (cswRead != CSW_SIZE && !closed) {
            clearEndpointHalt(bulkIn)
            cswRead = connection.bulkTransfer(bulkIn, csw, csw.size, timeoutMs)
        }

        if (cswRead != CSW_SIZE) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = payload,
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CSW read failed (read=$cswRead, dataStalled=$dataStalled)",
            )
        }

        val parsed = parseCsw(csw, expectedTag = tag)
        if (parsed.outcome == CswOutcome.INVALID || parsed.outcome == CswOutcome.PHASE_ERROR) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = payload,
                cswStatus = parsed.status,
                dataResidue = parsed.dataResidue,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CSW mismatch or phase error (sig=0x${parsed.signature.toUInt().toString(16)}, status=${parsed.status})",
            )
        }

        ScsiTransferResult(
            cdb = cdb,
            data = payload,
            cswStatus = parsed.status,
            dataResidue = parsed.dataResidue,
            elapsedMs = elapsedSince(startNs),
        )
    }

    fun inquiry(): InquiryData {
        val cdb = byteArrayOf(0x12, 0x00, 0x00, 0x00, 0x24, 0x00)
        val res = executeScsi(cdb, dataLength = 36, directionIn = true)
        val d = res.data
        if (!res.passed || d.size < 36) {
            return InquiryData(0, true, "Unknown", "USB Mass Storage", "", res)
        }
        val peripheralType = d[0].toInt() and 0x1F
        val removable = (d[1].toInt() and 0x80) != 0
        val vendor = String(d, 8, 8, StandardCharsets.US_ASCII).trim()
        val product = String(d, 16, 16, StandardCharsets.US_ASCII).trim()
        val rev = String(d, 32, 4, StandardCharsets.US_ASCII).trim()
        return InquiryData(peripheralType, removable, vendor, product, rev, res)
    }

    fun testUnitReady(): ScsiTransferResult {
        val cdb = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        return executeScsi(cdb, dataLength = 0, directionIn = true)
    }

    fun requestSense(): SenseData {
        val cdb = byteArrayOf(0x03, 0x00, 0x00, 0x00, 0x12, 0x00)
        val res = executeScsi(cdb, dataLength = 18, directionIn = true)
        if (!res.passed || res.data.size < 14) {
            return SenseData(0xFF, 0, 0, "Sense unavailable", res)
        }
        val key = res.data[2].toInt() and 0x0F
        val asc = res.data[12].toInt() and 0xFF
        val ascq = res.data[13].toInt() and 0xFF
        val desc = when (key) {
            0x00 -> "NO SENSE"
            0x01 -> "RECOVERED ERROR"
            0x02 -> "NOT READY"
            0x03 -> "MEDIUM ERROR"
            0x04 -> "HARDWARE ERROR"
            0x05 -> "ILLEGAL REQUEST"
            0x06 -> "UNIT ATTENTION"
            0x07 -> "DATA PROTECT"
            0x0B -> "ABORTED COMMAND"
            else -> "KEY 0x%02X".format(Locale.US, key)
        }
        return SenseData(key, asc, ascq, desc, res)
    }

    fun readCapacity10(): CapacityData {
        val cdb = byteArrayOf(0x25, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        val res = executeScsi(cdb, dataLength = 8, directionIn = true)
        if (!res.passed || res.data.size < 8) {
            return CapacityData(0L, 512, 0L, res)
        }
        val buf = ByteBuffer.wrap(res.data).order(ByteOrder.BIG_ENDIAN)
        val lastLba = buf.int.toLong() and 0xFFFFFFFFL
        val blockSize = buf.int
        val safeBlockSize = if (blockSize in 512..65536) blockSize else 512
        return CapacityData(
            lastLba = lastLba,
            blockSize = safeBlockSize,
            totalBlocks = lastLba + 1L,
            raw = res,
        )
    }

    fun read10(lba: Long, blockCount: Int, blockSize: Int, timeoutMs: Int = 5000): ScsiTransferResult {
        val clampedCount = blockCount.coerceIn(1, 0xFFFF)
        val cdb = buildRead10Cdb(lba, clampedCount)
        return executeScsi(
            cdb = cdb,
            dataLength = clampedCount * blockSize,
            directionIn = true,
            timeoutMs = timeoutMs,
        )
    }

    /**
     * Zero-allocation READ(10) designed for Full Surface Scan over millions of LBAs.
     * Reuses caller-provided [scratchBuffer] (recommended >= 16 KB) and discards payload bytes
     * while verifying complete Bulk-Only CBW -> Data -> CSW integrity.
     */
    fun read10Scan(
        lba: Long,
        blockCount: Int,
        blockSize: Int,
        scratchBuffer: ByteArray,
        timeoutMs: Int = 5000,
    ): ScsiTransferResult = synchronized(ioLock) {
        val startNs = System.nanoTime()
        val clampedCount = blockCount.coerceIn(1, 0xFFFF)
        val dataLength = clampedCount * blockSize
        val cdb = buildRead10Cdb(lba, clampedCount)

        if (closed) {
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = 0L,
                errorMessage = "USB device disconnected",
            )
        }

        val tag = tagCounter.getAndIncrement()
        val cbw = buildCbw(tag, dataLength, directionIn = true, lun = lun, cdb = cdb)
        val cbwSent = connection.bulkTransfer(bulkOut, cbw, cbw.size, timeoutMs)
        if (cbwSent != CBW_SIZE) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = dataLength,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CBW bulkTransfer OUT failed (sent=$cbwSent)",
            )
        }

        var remaining = dataLength
        var dataStalled = false
        val chunkCap = scratchBuffer.size.coerceAtMost(MAX_CHUNK_BYTES).coerceAtLeast(512)
        while (remaining > 0 && !closed) {
            val toRead = minOf(chunkCap, remaining)
            val read = connection.bulkTransfer(bulkIn, scratchBuffer, toRead, timeoutMs)
            if (read < 0) {
                if (!closed) clearEndpointHalt(bulkIn)
                dataStalled = true
                break
            }
            remaining -= read
            if (read < toRead) break
        }

        if (closed) {
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = remaining,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "USB device disconnected during scan",
            )
        }

        val csw = ByteArray(CSW_SIZE)
        var cswRead = connection.bulkTransfer(bulkIn, csw, csw.size, timeoutMs)
        if (cswRead != CSW_SIZE && !closed) {
            clearEndpointHalt(bulkIn)
            cswRead = connection.bulkTransfer(bulkIn, csw, csw.size, timeoutMs)
        }
        if (cswRead != CSW_SIZE) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = -1,
                dataResidue = remaining,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CSW read failed (read=$cswRead, dataStalled=$dataStalled)",
            )
        }

        val parsed = parseCsw(csw, expectedTag = tag)
        if (parsed.outcome == CswOutcome.INVALID || parsed.outcome == CswOutcome.PHASE_ERROR) {
            if (!closed) bulkOnlyReset()
            return@synchronized ScsiTransferResult(
                cdb = cdb,
                data = ByteArray(0),
                cswStatus = parsed.status,
                dataResidue = parsed.dataResidue,
                elapsedMs = elapsedSince(startNs),
                errorMessage = "CSW mismatch or phase error (status=${parsed.status})",
            )
        }

        ScsiTransferResult(
            cdb = cdb,
            data = ByteArray(0),
            cswStatus = parsed.status,
            dataResidue = parsed.dataResidue,
            elapsedMs = elapsedSince(startNs),
        )
    }

    fun write10(lba: Long, data: ByteArray, blockSize: Int, timeoutMs: Int = 8000): ScsiTransferResult {
        val blockCount = (data.size / blockSize).coerceAtLeast(1)
        val alignedLength = blockCount * blockSize
        val alignedData = if (data.size == alignedLength) data else data.copyOf(alignedLength)
        val cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x2A.toByte())
            put(0x00.toByte())
            putInt((lba and 0xFFFFFFFFL).toInt())
            put(0x00.toByte())
            putShort(blockCount.toShort())
            put(0x00.toByte())
        }.array()
        return executeScsi(
            cdb = cdb,
            dataLength = alignedLength,
            directionIn = false,
            writeData = alignedData,
            timeoutMs = timeoutMs,
        )
    }

    fun verify10(lba: Long, blockCount: Int, timeoutMs: Int = 6000): ScsiTransferResult {
        val clampedCount = blockCount.coerceIn(1, 0xFFFF)
        val cdb = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x2F.toByte())
            put(0x00.toByte())
            putInt((lba and 0xFFFFFFFFL).toInt())
            put(0x00.toByte())
            putShort(clampedCount.toShort())
            put(0x00.toByte())
        }.array()
        return executeScsi(cdb = cdb, dataLength = 0, directionIn = true, timeoutMs = timeoutMs)
    }

    fun synchronizeCache10(): ScsiTransferResult {
        val cdb = byteArrayOf(0x35, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        return executeScsi(cdb = cdb, dataLength = 0, directionIn = true, timeoutMs = 8000)
    }

    fun startStopUnit(start: Boolean = false, loadEject: Boolean = true): ScsiTransferResult {
        val flags = ((if (loadEject) 0x02 else 0x00) or (if (start) 0x01 else 0x00)).toByte()
        val cdb = byteArrayOf(0x1B, 0x00, 0x00, 0x00, flags, 0x00)
        return executeScsi(cdb = cdb, dataLength = 0, directionIn = true, timeoutMs = 5000)
    }

    /**
     * Attempts SAT ATA PASS-THROUGH(16) SMART READ DATA (0x85 -> ATA 0xB0 / 0xD0).
     * Returns empty list gracefully on standard USB flash controllers without SAT support.
     */
    fun readSatSmartAttributes(): List<SmartAttribute> {
        val cdb = byteArrayOf(
            0x85.toByte(), // ATA PASS-THROUGH (16)
            0x08.toByte(), // Protocol: PIO Data-In (4 << 1)
            0x0E.toByte(), // T_DIR=1 (from device), BYT_BLOK=1, T_LENGTH=2 (sector count)
            0x00,
            0xD0.toByte(), // Feature: SMART READ DATA
            0x00,
            0x01,          // Sector count = 1
            0x00,
            0x00,          // LBA Low
            0x00,
            0x4F,          // LBA Mid (SMART signature)
            0x00,
            0xC2.toByte(), // LBA High (SMART signature)
            0x00,
            0xB0.toByte(), // ATA Command: SMART
            0x00,
        )
        val res = executeScsi(cdb, dataLength = 512, directionIn = true, timeoutMs = 3000)
        if (!res.passed || res.data.size < 362) return emptyList()

        val d = res.data
        val attrs = mutableListOf<SmartAttribute>()
        var offset = 2
        while (offset + 12 <= 362) {
            val id = d[offset].toInt() and 0xFF
            if (id != 0) {
                val value = d[offset + 3].toInt() and 0xFF
                val worst = d[offset + 4].toInt() and 0xFF
                var rawVal = 0L
                for (b in 0 until 6) {
                    rawVal = rawVal or ((d[offset + 5 + b].toLong() and 0xFFL) shl (b * 8))
                }
                val (name, formattedRaw, warn) = formatSmartAttribute(id, rawVal)
                if (name != null) {
                    attrs += SmartAttribute(
                        id = String.format(Locale.US, "0x%02X", id),
                        name = name,
                        value = value,
                        worst = worst,
                        threshold = 0,
                        raw = formattedRaw,
                        warn = warn,
                    )
                }
            }
            offset += 12
        }
        return attrs
    }

    fun readPartitionTable(blockSize: Int): PartitionTableInfo {
        val lba0 = read10(0L, 1, blockSize)
        if (!lba0.passed || lba0.data.size < 512) {
            return PartitionTableInfo("RAW / Unreadable", null, emptyList())
        }
        val mbrResult = parseMbrSector(lba0.data, blockSize)
        if (!mbrResult.hasBootSignature) {
            return PartitionTableInfo("Unpartitioned / Superfloppy", null, emptyList())
        }

        if (mbrResult.isGptProtective) {
            val lba1 = read10(1L, 1, blockSize)
            if (lba1.passed && lba1.data.size >= 92) {
                val hdr = lba1.data
                val sig = String(hdr, 0, 8, StandardCharsets.US_ASCII)
                if (sig == "EFI PART") {
                    val hdrBuf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                    val diskGuid = parseMixedEndianGuid(hdr, 56)
                    val entriesLba = hdrBuf.getLong(72)
                    val numEntries = hdrBuf.getInt(80).coerceIn(0, 16)
                    val entrySize = hdrBuf.getInt(84).coerceIn(128, 512)
                    val blocksNeeded = ((numEntries * entrySize + blockSize - 1) / blockSize).coerceIn(1, 8)
                    val entriesRes = read10(entriesLba, blocksNeeded, blockSize)
                    val gptParts = mutableListOf<PartitionEntry>()
                    if (entriesRes.passed) {
                        val eb = ByteBuffer.wrap(entriesRes.data).order(ByteOrder.LITTLE_ENDIAN)
                        for (i in 0 until numEntries) {
                            val off = i * entrySize
                            if (off + 128 > entriesRes.data.size) break
                            val allZero = (0 until 16).all { entriesRes.data[off + it].toInt() == 0 }
                            if (allZero) continue
                            val firstLba = eb.getLong(off + 32)
                            val lastLba = eb.getLong(off + 40)
                            val count = (lastLba - firstLba + 1L).coerceAtLeast(0L)
                            val nameBytes = entriesRes.data.copyOfRange(off + 56, off + 128)
                            val name = String(nameBytes, StandardCharsets.UTF_16LE)
                                .substringBefore('\u0000')
                                .ifBlank { "GPT Partition ${gptParts.size + 1}" }
                            val typeGuid = parseMixedEndianGuid(entriesRes.data, off)
                            gptParts += PartitionEntry(
                                index = gptParts.size + 1,
                                name = name,
                                typeLabel = gptTypeLabel(typeGuid),
                                startLba = firstLba,
                                sectorCount = count,
                                sizeLabel = formatCapacityBytes(count * blockSize),
                            )
                        }
                    }
                    return PartitionTableInfo("GPT", diskGuid, gptParts)
                }
            }
        }

        return PartitionTableInfo("MBR", null, mbrResult.partitions)
    }

    fun markClosed() {
        closed = true
    }

    override fun close() {
        closed = true
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    private fun elapsedSince(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)

    private fun formatSmartAttribute(id: Int, raw: Long): Triple<String?, String, Boolean> =
        when (id) {
            0x05 -> Triple("Reallocated Sectors", raw.toString(), raw > 0L)
            0x09 -> Triple("Power-On Hours", "$raw h", false)
            0xC2 -> {
                val tempC = (raw and 0xFFL).toInt()
                Triple("Temperature", "$tempC °C", tempC >= 50)
            }
            0xC5 -> Triple("Current Pending Sector", raw.toString(), raw > 0L)
            0xC6 -> Triple("Offline Uncorrectable", raw.toString(), raw > 0L)
            0xE7 -> Triple("SSD Wear Leveling", "${raw and 0xFFL}%", (raw and 0xFFL) >= 80L)
            0xF1 -> Triple("Total LBAs Written", raw.toString(), false)
            else -> Triple(null, raw.toString(), false)
        }

    private fun gptTypeLabel(guid: String): String = when (guid.uppercase(Locale.US)) {
        "C12A7328-F81F-11D2-BA4B-00A0C93EC93B" -> "EFI System"
        "EBD0A0A2-B9E5-4433-87C0-68B6B72699C7" -> "Basic Data (FAT/exFAT/NTFS)"
        "0FC63DAF-8483-4772-8E79-3D69D8477DE4" -> "Linux Filesystem"
        else -> "GPT ($guid)"
    }

    private fun parseMixedEndianGuid(data: ByteArray, offset: Int): String {
        val buf = ByteBuffer.wrap(data, offset, 16).order(ByteOrder.LITTLE_ENDIAN)
        val d1 = buf.int
        val d2 = buf.short.toInt() and 0xFFFF
        val d3 = buf.short.toInt() and 0xFFFF
        val d4a = ((data[offset + 8].toInt() and 0xFF) shl 8) or (data[offset + 9].toInt() and 0xFF)
        val tail = buildString {
            for (i in 10 until 16) {
                append(String.format(Locale.US, "%02X", data[offset + i].toInt() and 0xFF))
            }
        }
        return String.format(Locale.US, "%08X-%04X-%04X-%04X-%s", d1, d2, d3, d4a, tail)
    }
}
