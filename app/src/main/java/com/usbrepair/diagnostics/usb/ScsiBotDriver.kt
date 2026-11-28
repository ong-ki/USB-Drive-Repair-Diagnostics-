package com.usbrepair.diagnostics.usb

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
    /** Number of data-stage bytes actually moved over the bulk pipe. */
    val bytesTransferred: Int = 0,
) {
    val passed: Boolean get() = errorMessage == null && cswStatus == 0

    val cswStatusLabel: String
        get() = when {
            errorMessage != null && cswStatus == 0 -> "SHORT TRANSFER"
            errorMessage != null && cswStatus == 1 -> "CHECK CONDITION (0x01)"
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
) {
    val isWriteProtected: Boolean get() = senseKey == 0x07 && asc == 0x27
    val isMediumNotPresent: Boolean get() = senseKey == 0x02 && asc == 0x3A
    val isTransient: Boolean
        get() = senseKey == 0x06 || (senseKey == 0x02 && asc == 0x04) || senseKey == 0x0B

    val summary: String
        get() = when {
            isWriteProtected -> "Write-protected (DATA PROTECT 27h)"
            isMediumNotPresent -> "Medium not present (NOT READY 3Ah)"
            senseKey == 0x03 && asc == 0x11 -> "Unrecovered read error (MEDIUM ERROR 11h)"
            senseKey == 0x03 && asc == 0x0C -> "Write error (MEDIUM ERROR 0Ch)"
            senseKey == 0x05 && asc == 0x21 -> "LBA out of range (ILLEGAL REQUEST 21h)"
            else -> String.format(Locale.US, "%s · ASC 0x%02X · ASCQ 0x%02X", description, asc, ascq)
        }
}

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
 * Raw bulk pipe used by [ScsiBotDriver]. The Android implementation is [UsbBulkTransport];
 * unit tests plug in a simulated Bulk-Only device.
 *
 * bulkIn / bulkOut return the number of bytes transferred, or a negative value on
 * stall / timeout / disconnect (same contract as UsbDeviceConnection.bulkTransfer).
 */
interface BulkTransport : Closeable {
    val maxPacketIn: Int
    val maxPacketOut: Int
    fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    fun clearHalt(directionIn: Boolean)
    fun bulkOnlyMassStorageReset()
}

/**
 * USB Mass Storage Bulk-Only Transport (BOT) SCSI driver.
 * Implements CBW -> Data -> CSW with the error-recovery rules of the BOT 1.0 spec (§5.3, §6.7).
 */
class ScsiBotDriver(
    private val transport: BulkTransport,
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

        /** Max bytes per single bulkTransfer call (Android < 9 hard limit is 16 KB). */
        const val MAX_CHUNK_BYTES = 16384

        /** Largest transfer issued per READ/WRITE command. */
        const val MAX_TRANSFER_BYTES = 128 * 1024

        private const val MAX_LBA_32 = 0xFFFFFFFFL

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

        /** True when [buf] holds a 13-byte CSW for [tag] at [offset]. */
        internal fun looksLikeCsw(buf: ByteArray, offset: Int, length: Int, tag: Int): Boolean {
            if (length != CSW_SIZE || offset + CSW_SIZE > buf.size) return false
            val bb = ByteBuffer.wrap(buf, offset, CSW_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            return bb.int == CSW_SIGNATURE_LE && bb.int == tag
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

        fun buildRead10Cdb(lba: Long, blockCount: Int): ByteArray = buildRw10Cdb(0x28, lba, blockCount)

        /** READ(10)=0x28, WRITE(10)=0x2A, VERIFY(10)=0x2F. */
        fun buildRw10Cdb(opcode: Int, lba: Long, blockCount: Int): ByteArray {
            val clampedCount = blockCount.coerceIn(1, 0xFFFF)
            return ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN).apply {
                put(opcode.toByte())
                put(0x00.toByte())
                putInt((lba and MAX_LBA_32).toInt())
                put(0x00.toByte())
                putShort(clampedCount.toShort())
                put(0x00.toByte())
            }.array()
        }

        /** READ(16)=0x88, WRITE(16)=0x8A, VERIFY(16)=0x8F. */
        fun buildRw16Cdb(opcode: Int, lba: Long, blockCount: Int): ByteArray =
            ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
                put(opcode.toByte())
                put(0x00.toByte())
                putLong(lba)
                putInt(blockCount)
                put(0x00.toByte())
                put(0x00.toByte())
            }.array()

        /** Picks the 10- or 16-byte CDB form depending on whether the range fits in 32-bit LBAs. */
        fun buildRwCdb(op10: Int, op16: Int, lba: Long, blockCount: Int): ByteArray {
            val lastLba = lba + blockCount - 1
            return if (lastLba <= MAX_LBA_32 && blockCount <= 0xFFFF) {
                buildRw10Cdb(op10, lba, blockCount)
            } else {
                buildRw16Cdb(op16, lba, blockCount)
            }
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

        fun parseSense(raw: ScsiTransferResult): SenseData {
            val d = raw.data
            if (!raw.passed || d.size < 8) {
                return SenseData(0xFF, 0, 0, "Sense unavailable", raw)
            }
            val responseCode = d[0].toInt() and 0x7F
            val (key, asc, ascq) = if (responseCode == 0x72 || responseCode == 0x73) {
                // Descriptor format
                Triple(d[1].toInt() and 0x0F, d[2].toInt() and 0xFF, d[3].toInt() and 0xFF)
            } else {
                // Fixed format (0x70 / 0x71)
                Triple(
                    d[2].toInt() and 0x0F,
                    if (d.size > 12) d[12].toInt() and 0xFF else 0,
                    if (d.size > 13) d[13].toInt() and 0xFF else 0,
                )
            }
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
                else -> String.format(Locale.US, "KEY 0x%02X", key)
            }
            return SenseData(key, asc, ascq, desc, raw)
        }
    }

    val isClosed: Boolean get() = closed

    /** BOT Reset Recovery: Bulk-Only Mass Storage Reset + CLEAR_FEATURE(HALT) on both pipes. */
    fun bulkOnlyReset() {
        synchronized(ioLock) { resetRecoveryLocked() }
    }

    private fun resetRecoveryLocked() {
        if (closed) return
        runCatching { transport.bulkOnlyMassStorageReset() }
        runCatching { transport.clearHalt(directionIn = true) }
        runCatching { transport.clearHalt(directionIn = false) }
    }

    fun executeScsi(
        cdb: ByteArray,
        dataLength: Int,
        directionIn: Boolean,
        writeData: ByteArray? = null,
        timeoutMs: Int = 5000,
    ): ScsiTransferResult = transfer(cdb, dataLength, directionIn, writeData, null, requireFullTransfer = false, timeoutMs = timeoutMs)

    /**
     * Core BOT transaction.
     *
     * @param scratch when non-null (data-in only) the payload is streamed through this buffer and
     *                discarded, so surface scans don't allocate per command.
     * @param requireFullTransfer flag a short data stage as an error (used for READ/WRITE).
     */
    private fun transfer(
        cdb: ByteArray,
        dataLength: Int,
        directionIn: Boolean,
        writeData: ByteArray?,
        scratch: ByteArray?,
        requireFullTransfer: Boolean,
        timeoutMs: Int,
    ): ScsiTransferResult = synchronized(ioLock) {
        val startNs = System.nanoTime()
        fun fail(msg: String, data: ByteArray = ByteArray(0), status: Int = -1, residue: Int = dataLength, moved: Int = 0) =
            ScsiTransferResult(cdb, data, status, residue, elapsedSince(startNs), msg, moved)

        if (closed) return@synchronized fail("USB device disconnected")

        val tag = tagCounter.getAndIncrement()
        val cbw = buildCbw(tag, dataLength, directionIn, lun, cdb)

        val cbwSent = transport.bulkOut(cbw, 0, cbw.size, timeoutMs)
        if (cbwSent != CBW_SIZE) {
            resetRecoveryLocked()
            return@synchronized fail("CBW bulkTransfer OUT failed (sent=$cbwSent)")
        }

        val keepData = directionIn && dataLength > 0 && scratch == null
        val payload = if (keepData) ByteArray(dataLength) else ByteArray(0)
        var moved = 0
        var dataStalled = false
        var earlyCsw: ByteArray? = null

        if (dataLength > 0) {
            if (directionIn) {
                val target = scratch ?: payload
                val chunkCap = if (scratch != null) {
                    // Keep chunks a multiple of the max packet size so we never ask for a partial packet.
                    val mps = transport.maxPacketIn.coerceAtLeast(64)
                    ((scratch.size.coerceAtMost(MAX_CHUNK_BYTES) / mps) * mps).coerceAtLeast(mps)
                } else {
                    MAX_CHUNK_BYTES
                }
                while (moved < dataLength && !closed) {
                    val toRead = minOf(chunkCap, dataLength - moved)
                    val off = if (scratch != null) 0 else moved
                    if (scratch != null && scratch.size < toRead) break
                    val read = transport.bulkIn(target, off, toRead, timeoutMs)
                    if (read < 0) {
                        // Data-stage STALL (or timeout): clear the halt, then go read the CSW (BOT §6.7.2).
                        if (!closed) runCatching { transport.clearHalt(directionIn = true) }
                        dataStalled = true
                        break
                    }
                    if (read == CSW_SIZE && toRead != CSW_SIZE && looksLikeCsw(target, off, read, tag)) {
                        // Device ended the data stage early and the CSW arrived in its place.
                        earlyCsw = target.copyOfRange(off, off + CSW_SIZE)
                        if (scratch == null) java.util.Arrays.fill(payload, off, off + CSW_SIZE, 0)
                        break
                    }
                    moved += read
                    if (read < toRead) break // short packet terminates the data stage
                }
            } else {
                val src = writeData ?: ByteArray(dataLength)
                while (moved < dataLength && !closed) {
                    val toWrite = minOf(MAX_CHUNK_BYTES, dataLength - moved)
                    val written = transport.bulkOut(src, moved, toWrite, timeoutMs)
                    if (written < 0) {
                        if (!closed) runCatching { transport.clearHalt(directionIn = false) }
                        dataStalled = true
                        break
                    }
                    moved += written
                    if (written < toWrite) break
                }
            }
        }

        if (closed) return@synchronized fail("USB device disconnected during transfer", payload, moved = moved)

        val csw = earlyCsw ?: run {
            val buf = ByteArray(CSW_SIZE)
            var cswRead = transport.bulkIn(buf, 0, CSW_SIZE, timeoutMs)
            if (cswRead != CSW_SIZE && !closed) {
                // CSW STALL: clear halt and retry once (BOT §5.3.3, Fig. 2).
                runCatching { transport.clearHalt(directionIn = true) }
                cswRead = transport.bulkIn(buf, 0, CSW_SIZE, timeoutMs)
            }
            if (cswRead != CSW_SIZE) null else buf
        }

        if (csw == null) {
            resetRecoveryLocked()
            return@synchronized fail("CSW read failed (dataStalled=$dataStalled)", payload, moved = moved)
        }

        val parsed = parseCsw(csw, expectedTag = tag)
        if (parsed.outcome == CswOutcome.INVALID || parsed.outcome == CswOutcome.PHASE_ERROR) {
            resetRecoveryLocked()
            return@synchronized fail(
                "CSW mismatch or phase error (sig=0x${parsed.signature.toUInt().toString(16)}, status=${parsed.status})",
                payload,
                status = if (parsed.outcome == CswOutcome.PHASE_ERROR) 2 else -1,
                residue = parsed.dataResidue,
                moved = moved,
            )
        }

        val shortTransfer = requireFullTransfer && parsed.outcome == CswOutcome.PASSED &&
            (moved < dataLength || parsed.dataResidue != 0)
        ScsiTransferResult(
            cdb = cdb,
            data = payload,
            cswStatus = parsed.status,
            dataResidue = parsed.dataResidue,
            elapsedMs = elapsedSince(startNs),
            errorMessage = if (shortTransfer) {
                "Short data transfer ($moved of $dataLength bytes, residue=${parsed.dataResidue})"
            } else {
                null
            },
            bytesTransferred = moved,
        )
    }

    fun inquiry(): InquiryData {
        val cdb = byteArrayOf(0x12, 0x00, 0x00, 0x00, 0x24, 0x00)
        val res = executeScsi(cdb, dataLength = 36, directionIn = true)
        val d = res.data
        if (!res.passed || res.bytesTransferred < 8) {
            return InquiryData(0, true, "Unknown", "USB Mass Storage", "", res)
        }
        val peripheralType = d[0].toInt() and 0x1F
        val removable = (d[1].toInt() and 0x80) != 0
        fun ascii(off: Int, len: Int): String =
            if (res.bytesTransferred >= off + len) {
                String(d, off, len, StandardCharsets.US_ASCII).replace('\u0000', ' ').trim()
            } else {
                ""
            }
        return InquiryData(peripheralType, removable, ascii(8, 8), ascii(16, 16), ascii(32, 4), res)
    }

    fun testUnitReady(): ScsiTransferResult {
        val cdb = byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        return executeScsi(cdb, dataLength = 0, directionIn = true)
    }

    /**
     * Polls TEST UNIT READY until the unit is ready, clearing UNIT ATTENTION / BECOMING READY
     * conditions via REQUEST SENSE. Freshly attached flash drives commonly need 2-5 tries.
     */
    fun waitUntilReady(maxAttempts: Int = 8, retryDelayMs: Long = 250L): Pair<ScsiTransferResult, SenseData?> {
        var lastSense: SenseData? = null
        var tur = testUnitReady()
        var attempt = 1
        while (!tur.passed && attempt < maxAttempts && !closed) {
            lastSense = requestSense()
            if (lastSense.isMediumNotPresent) break
            if (!lastSense.isTransient && lastSense.senseKey != 0xFF) {
                // Non-transient error; one more try is enough.
                if (attempt >= 2) break
            }
            if (retryDelayMs > 0) Thread.sleep(retryDelayMs)
            tur = testUnitReady()
            attempt++
        }
        return tur to if (tur.passed) null else lastSense
    }

    fun requestSense(): SenseData {
        val cdb = byteArrayOf(0x03, 0x00, 0x00, 0x00, 0x12, 0x00)
        val res = executeScsi(cdb, dataLength = 18, directionIn = true)
        return parseSense(res)
    }

    fun readCapacity10(): CapacityData {
        val cdb = byteArrayOf(0x25, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        val res = executeScsi(cdb, dataLength = 8, directionIn = true)
        if (!res.passed || res.bytesTransferred < 8) {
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

    /** SERVICE ACTION IN(16) / READ CAPACITY(16) for drives with more than 2^32 blocks. */
    fun readCapacity16(): CapacityData {
        val cdb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN).apply {
            put(0x9E.toByte())
            put(0x10.toByte())
            putLong(0L)
            putInt(32)
            put(0x00.toByte())
            put(0x00.toByte())
        }.array()
        val res = executeScsi(cdb, dataLength = 32, directionIn = true)
        if (!res.passed || res.bytesTransferred < 12) {
            return CapacityData(0L, 512, 0L, res)
        }
        val buf = ByteBuffer.wrap(res.data).order(ByteOrder.BIG_ENDIAN)
        val lastLba = buf.long
        val blockSize = buf.int
        val safeBlockSize = if (blockSize in 512..65536) blockSize else 512
        return CapacityData(lastLba, safeBlockSize, lastLba + 1L, res)
    }

    /**
     * READ CAPACITY with retries (UNIT ATTENTION is common right after attach) and an automatic
     * READ CAPACITY(16) upgrade when (10) reports 0xFFFFFFFF.
     */
    fun readCapacity(maxAttempts: Int = 3): CapacityData {
        var cap = readCapacity10()
        var attempt = 1
        while (!cap.raw.passed && attempt < maxAttempts && !closed) {
            val sense = requestSense()
            if (sense.isMediumNotPresent) break
            Thread.sleep(200L)
            cap = readCapacity10()
            attempt++
        }
        if (cap.raw.passed && cap.lastLba == MAX_LBA_32) {
            val cap16 = readCapacity16()
            if (cap16.raw.passed && cap16.totalBlocks > 0L) return cap16
        }
        return cap
    }

    fun readBlocks(lba: Long, blockCount: Int, blockSize: Int, timeoutMs: Int = 5000): ScsiTransferResult {
        val count = blockCount.coerceAtLeast(1)
        val cdb = buildRwCdb(0x28, 0x88, lba, count)
        return transfer(cdb, count * blockSize, true, null, null, requireFullTransfer = true, timeoutMs = timeoutMs)
    }

    /** Back-compat alias for [readBlocks]. */
    fun read10(lba: Long, blockCount: Int, blockSize: Int, timeoutMs: Int = 5000): ScsiTransferResult =
        readBlocks(lba, blockCount, blockSize, timeoutMs)

    /**
     * Zero-allocation READ designed for Full Surface Scan over millions of LBAs.
     * Streams the payload through caller-provided [scratchBuffer] (>= 16 KB recommended) and
     * discards it while verifying the complete CBW -> Data -> CSW exchange.
     */
    fun read10Scan(
        lba: Long,
        blockCount: Int,
        blockSize: Int,
        scratchBuffer: ByteArray,
        timeoutMs: Int = 5000,
    ): ScsiTransferResult {
        val count = blockCount.coerceAtLeast(1)
        val cdb = buildRwCdb(0x28, 0x88, lba, count)
        return transfer(cdb, count * blockSize, true, null, scratchBuffer, requireFullTransfer = true, timeoutMs = timeoutMs)
    }

    fun write10(lba: Long, data: ByteArray, blockSize: Int, timeoutMs: Int = 10000): ScsiTransferResult {
        val blockCount = ((data.size + blockSize - 1) / blockSize).coerceAtLeast(1)
        val alignedLength = blockCount * blockSize
        val alignedData = if (data.size == alignedLength) data else data.copyOf(alignedLength)
        val cdb = buildRwCdb(0x2A, 0x8A, lba, blockCount)
        return transfer(cdb, alignedLength, false, alignedData, null, requireFullTransfer = true, timeoutMs = timeoutMs)
    }

    fun verify10(lba: Long, blockCount: Int, timeoutMs: Int = 8000): ScsiTransferResult {
        val count = blockCount.coerceAtLeast(1)
        val cdb = buildRwCdb(0x2F, 0x8F, lba, count)
        return executeScsi(cdb = cdb, dataLength = 0, directionIn = true, timeoutMs = timeoutMs)
    }

    fun synchronizeCache10(): ScsiTransferResult {
        val cdb = byteArrayOf(0x35, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
        return executeScsi(cdb = cdb, dataLength = 0, directionIn = true, timeoutMs = 15000)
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
        if (!res.passed || res.bytesTransferred < 362) return emptyList()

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
        runCatching { transport.close() }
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
