package com.usbrepair.diagnostics.usb

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A software USB Mass Storage Bulk-Only device (SCSI transparent command set) backed by a
 * sparse disk-image file. It speaks the BOT wire protocol byte-for-byte, so [ScsiBotDriver]
 * runs unmodified against it.
 *
 * Fault injection:
 *  - [badBlocks]: reads touching them fail with MEDIUM ERROR (11h). Writing them heals them
 *    (like a controller remapping a weak page) unless they are in [permanentBadBlocks].
 *  - [writeProtected]: writes fail with DATA PROTECT (27h).
 *  - [unitAttentionCount]: the first N commands fail with UNIT ATTENTION (28h), like a freshly
 *    attached stick.
 *  - [errorStyle]: how failing data-in commands end the data stage.
 */
class SimulatedBotDrive(
    val imageFile: File,
    val blockSize: Int,
    val totalBlocks: Long,
    val badBlocks: MutableSet<Long> = mutableSetOf(),
    var permanentBadBlocks: Set<Long> = emptySet(),
    var writeProtected: Boolean = false,
    var unitAttentionCount: Int = 0,
    var errorStyle: ErrorStyle = ErrorStyle.STALL,
    /** Reads touching these LBAs make the controller hang: no data and no CSW (host sees timeouts). */
    var hangRange: LongRange? = null,
) : BulkTransport {

    enum class ErrorStyle {
        /** Stall bulk-in, host clears halt, then CSW (most common). */
        STALL,
        /** Send the CSW immediately in place of the data (seen on cheap controllers). */
        EARLY_CSW,
    }

    private val raf = RandomAccessFile(imageFile, "rw").apply { setLength(totalBlocks * blockSize) }

    override val maxPacketIn: Int = 512
    override val maxPacketOut: Int = 512

    // --- BOT state ---
    private var tag = 0
    private var expectedLength = 0
    private var dataIn: ByteArray? = null
    private var dataInPos = 0
    private var outBuf: ByteArray? = null
    private var outPos = 0
    private var pendingWrite: ((ByteArray) -> Unit)? = null
    private var status = 0
    private var residue = 0
    private var inHalted = false
    private var cswReady = false
    private var stallDataIn = false
    private var hung = false

    /** Number of bulk-IN transfers that timed out because the controller hung. */
    var bulkInTimeouts = 0
        private set

    // --- sense ---
    private var senseKey = 0
    private var asc = 0
    private var ascq = 0

    var commandsExecuted = 0
        private set
    val readCommands = mutableListOf<Pair<Long, Int>>()

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        val ob = outBuf
        if (ob != null) {
            val n = minOf(length, ob.size - outPos)
            System.arraycopy(buffer, offset, ob, outPos, n)
            outPos += n
            if (outPos == ob.size) {
                pendingWrite?.invoke(ob)
                outBuf = null
                pendingWrite = null
                cswReady = true
            }
            return n
        }
        if (length != ScsiBotDriver.CBW_SIZE) return -1
        val cbw = ByteBuffer.wrap(buffer, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        if (cbw.int != ScsiBotDriver.CBW_SIGNATURE_LE) return -1
        tag = cbw.int
        expectedLength = cbw.int
        val flags = cbw.get().toInt() and 0xFF
        cbw.get() // lun
        val cdbLen = cbw.get().toInt() and 0x1F
        val cdb = ByteArray(cdbLen)
        cbw.get(cdb)
        execute(cdb, directionIn = (flags and 0x80) != 0)
        commandsExecuted++
        return length
    }

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (hung) {
            bulkInTimeouts++
            return -1
        }
        if (inHalted) return -1
        val di = dataIn
        if (stallDataIn) {
            stallDataIn = false
            inHalted = true
            cswReady = true
            return -1
        }
        if (di != null && dataInPos < di.size) {
            val n = minOf(length, di.size - dataInPos)
            System.arraycopy(di, dataInPos, buffer, offset, n)
            dataInPos += n
            if (dataInPos >= di.size) {
                dataIn = null
                cswReady = true
            }
            return n
        }
        if (cswReady) {
            if (length < ScsiBotDriver.CSW_SIZE) return -1
            val csw = ByteBuffer.allocate(ScsiBotDriver.CSW_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(ScsiBotDriver.CSW_SIGNATURE_LE)
                putInt(tag)
                putInt(residue)
                put(status.toByte())
            }.array()
            System.arraycopy(csw, 0, buffer, offset, csw.size)
            cswReady = false
            return csw.size
        }
        return -1 // nothing to send -> timeout
    }

    override fun clearHalt(directionIn: Boolean) {
        if (directionIn) inHalted = false
    }

    override fun bulkOnlyMassStorageReset() {
        hung = false
        dataIn = null
        outBuf = null
        cswReady = false
        inHalted = false
    }

    override fun close() {
        raf.close()
    }

    private fun setSense(key: Int, a: Int, aq: Int) {
        senseKey = key; asc = a; ascq = aq
    }

    private fun ok(data: ByteArray? = null) {
        status = 0
        if (data != null) {
            val n = minOf(data.size, expectedLength)
            dataIn = data.copyOf(n)
            dataInPos = 0
            residue = expectedLength - n
            // Short reply terminates with a short packet; device then sends CSW.
            if (n == 0) cswReady = true
        } else {
            residue = 0
            cswReady = true
        }
        setSense(0, 0, 0)
    }

    private fun fail(key: Int, a: Int, aq: Int, directionIn: Boolean) {
        setSense(key, a, aq)
        status = 1
        residue = expectedLength
        dataIn = null
        if (expectedLength > 0 && directionIn) {
            when (errorStyle) {
                ErrorStyle.STALL -> stallDataIn = true
                ErrorStyle.EARLY_CSW -> cswReady = true
            }
        } else if (expectedLength > 0) {
            // Data-out command rejected: still swallow the host's data, then CSW.
            outBuf = ByteArray(expectedLength)
            outPos = 0
            pendingWrite = null
        } else {
            cswReady = true
        }
    }

    private fun execute(cdb: ByteArray, directionIn: Boolean) {
        val op = cdb[0].toInt() and 0xFF
        if (unitAttentionCount > 0 && op != 0x03 && op != 0x12) {
            unitAttentionCount--
            fail(0x06, 0x28, 0x00, directionIn)
            return
        }
        val be = ByteBuffer.wrap(cdb).order(ByteOrder.BIG_ENDIAN)
        when (op) {
            0x00, 0x1B, 0x35 -> ok()
            0x03 -> {
                val s = ByteArray(18)
                s[0] = 0x70; s[2] = senseKey.toByte(); s[7] = 10; s[12] = asc.toByte(); s[13] = ascq.toByte()
                ok(s)
            }
            0x12 -> {
                val d = ByteArray(36)
                d[1] = 0x80.toByte(); d[2] = 0x06; d[3] = 0x02; d[4] = 31
                "SIMUSB  ".toByteArray().copyInto(d, 8)
                "Virtual Flash   ".toByteArray().copyInto(d, 16)
                "1.00".toByteArray().copyInto(d, 32)
                ok(d)
            }
            0x25 -> {
                val last = (totalBlocks - 1).coerceAtMost(0xFFFFFFFFL)
                ok(ByteBuffer.allocate(8).putInt(last.toInt()).putInt(blockSize).array())
            }
            0x9E -> ok(ByteBuffer.allocate(32).putLong(totalBlocks - 1).putInt(blockSize).array())
            0x28, 0x88 -> {
                val (lba, count) = if (op == 0x28) {
                    (be.getInt(2).toLong() and 0xFFFFFFFFL) to (be.getShort(7).toInt() and 0xFFFF)
                } else {
                    be.getLong(2) to be.getInt(10)
                }
                readCommands += lba to count
                if (hangRange?.let { lba <= it.last && lba + count - 1 >= it.first } == true) {
                    hung = true
                    return
                }
                if (lba + count > totalBlocks) return fail(0x05, 0x21, 0x00, directionIn)
                if ((lba until lba + count).any { it in badBlocks }) return fail(0x03, 0x11, 0x00, directionIn)
                val data = ByteArray(count * blockSize)
                raf.seek(lba * blockSize)
                raf.readFully(data)
                ok(data)
            }
            0x2A, 0x8A -> {
                val (lba, count) = if (op == 0x2A) {
                    (be.getInt(2).toLong() and 0xFFFFFFFFL) to (be.getShort(7).toInt() and 0xFFFF)
                } else {
                    be.getLong(2) to be.getInt(10)
                }
                if (writeProtected) return fail(0x07, 0x27, 0x00, directionIn)
                if (lba + count > totalBlocks) return fail(0x05, 0x21, 0x00, directionIn)
                if ((lba until lba + count).any { it in permanentBadBlocks }) return fail(0x03, 0x0C, 0x00, directionIn)
                status = 0
                residue = 0
                setSense(0, 0, 0)
                outBuf = ByteArray(count * blockSize)
                outPos = 0
                pendingWrite = { buf ->
                    raf.seek(lba * blockSize)
                    raf.write(buf)
                    for (b in lba until lba + count) badBlocks.remove(b)
                }
            }
            0x2F, 0x8F -> ok()
            else -> fail(0x05, 0x20, 0x00, directionIn) // INVALID COMMAND OPERATION CODE
        }
    }
}
