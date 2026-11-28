package com.usbrepair.diagnostics.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ScsiBotDriverTest {

    @Test
    fun buildCbw_10ByteCdb_writesCorrectSignatureAndFields() {
        // READ(10) CDB: opcode 0x28, LBA 0x00000800 (2048), transfer length 8 blocks
        val cdb = byteArrayOf(
            0x28, 0x00,
            0x00, 0x00, 0x08, 0x00,
            0x00,
            0x00, 0x08,
            0x00,
        )
        val cbw = ScsiBotDriver.buildCbw(
            tag = 0x11223344,
            dataLength = 4096,
            directionIn = true,
            lun = 0,
            cdb = cdb,
        )

        assertEquals(ScsiBotDriver.CBW_SIZE, cbw.size)
        // Wire bytes "USBC" = 0x55 0x53 0x42 0x43 (0x55534243 big-endian / 0x43425355 little-endian)
        assertEquals(0x55534243, ByteBuffer.wrap(cbw, 0, 4).order(ByteOrder.BIG_ENDIAN).int)
        assertEquals(ScsiBotDriver.CBW_SIGNATURE_LE, ByteBuffer.wrap(cbw, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)

        val le = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x11223344, le.getInt(4))
        assertEquals(4096, le.getInt(8))
        assertEquals(0x80.toByte(), cbw[12]) // Data-In flag
        assertEquals(0x00.toByte(), cbw[13]) // LUN 0
        assertEquals(10.toByte(), cbw[14])   // CDB length = 10
        assertArrayEquals(cdb, cbw.copyOfRange(15, 25))
        // Remaining CBWCB padding bytes (25..30) must be zero
        for (i in 25 until 31) {
            assertEquals("Padding byte $i should be 0", 0.toByte(), cbw[i])
        }
    }

    @Test
    fun parseCsw_handlesPassedFailedPhaseErrorAndInvalid() {
        fun makeCsw(sig: Int, tag: Int, residue: Int, status: Byte): ByteArray =
            ByteBuffer.allocate(ScsiBotDriver.CSW_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(sig)
                putInt(tag)
                putInt(residue)
                put(status)
            }.array()

        val tag = 42

        val passed = ScsiBotDriver.parseCsw(makeCsw(ScsiBotDriver.CSW_SIGNATURE_LE, tag, 0, 0), tag)
        assertEquals(CswOutcome.PASSED, passed.outcome)
        assertEquals(0, passed.status)
        assertEquals(0, passed.dataResidue)

        val failed = ScsiBotDriver.parseCsw(makeCsw(ScsiBotDriver.CSW_SIGNATURE_LE, tag, 512, 1), tag)
        assertEquals(CswOutcome.FAILED, failed.outcome)
        assertEquals(1, failed.status)
        assertEquals(512, failed.dataResidue)

        val phaseErr = ScsiBotDriver.parseCsw(makeCsw(ScsiBotDriver.CSW_SIGNATURE_LE, tag, 0, 2), tag)
        assertEquals(CswOutcome.PHASE_ERROR, phaseErr.outcome)
        assertEquals(2, phaseErr.status)

        val badTag = ScsiBotDriver.parseCsw(makeCsw(ScsiBotDriver.CSW_SIGNATURE_LE, tag + 1, 0, 0), tag)
        assertEquals(CswOutcome.INVALID, badTag.outcome)

        val badSig = ScsiBotDriver.parseCsw(makeCsw(0xDEADBEEF.toInt(), tag, 0, 0), tag)
        assertEquals(CswOutcome.INVALID, badSig.outcome)
    }

    @Test
    fun parseMbrSector_detectsFat32NtfsAndGptProtective() {
        val mbr = ByteArray(512)
        val buf = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)

        // Slot 0: FAT32 LBA (0x0C) starting at LBA 2048, 2,097,152 sectors (1 GB)
        mbr[446 + 4] = 0x0C
        buf.putInt(446 + 8, 2048)
        buf.putInt(446 + 12, 2_097_152)

        // Slot 1: NTFS / exFAT (0x07) starting at LBA 2,099,200, 4,194,304 sectors (2 GB)
        mbr[462 + 4] = 0x07
        buf.putInt(462 + 8, 2_099_200)
        buf.putInt(462 + 12, 4_194_304)

        mbr[510] = 0x55
        mbr[511] = 0xAA.toByte()

        val result = ScsiBotDriver.parseMbrSector(mbr, blockSize = 512)
        assertTrue(result.hasBootSignature)
        assertFalse(result.isGptProtective)
        assertEquals(2, result.partitions.size)

        assertEquals("FAT32 LBA (0x0C)", result.partitions[0].typeLabel)
        assertEquals(2048L, result.partitions[0].startLba)
        assertEquals(2_097_152L, result.partitions[0].sectorCount)

        assertEquals("NTFS / exFAT (0x07)", result.partitions[1].typeLabel)
        assertEquals(2_099_200L, result.partitions[1].startLba)
        assertEquals(4_194_304L, result.partitions[1].sectorCount)

        // GPT Protective MBR (0xEE)
        val gptMbr = ByteArray(512)
        val gptBuf = ByteBuffer.wrap(gptMbr).order(ByteOrder.LITTLE_ENDIAN)
        gptMbr[446 + 4] = 0xEE.toByte()
        gptBuf.putInt(446 + 8, 1)
        gptBuf.putInt(446 + 12, 0x7FFFFFFF)
        gptMbr[510] = 0x55
        gptMbr[511] = 0xAA.toByte()

        val gptResult = ScsiBotDriver.parseMbrSector(gptMbr, blockSize = 512)
        assertTrue(gptResult.hasBootSignature)
        assertTrue(gptResult.isGptProtective)
        assertEquals(1, gptResult.partitions.size)
        assertEquals("GPT Protective (0xEE)", gptResult.partitions[0].typeLabel)
    }

    @Test
    fun buildRead10Cdb_encodesLbaAndBlockCountBigEndian() {
        val cdb = ScsiBotDriver.buildRead10Cdb(lba = 31_260_672L, blockCount = 128)
        assertEquals(10, cdb.size)
        assertEquals(0x28.toByte(), cdb[0])
        val be = ByteBuffer.wrap(cdb).order(ByteOrder.BIG_ENDIAN)
        assertEquals(31_260_672, be.getInt(2))
        assertEquals(128, be.getShort(7).toInt() and 0xFFFF)
    }
}
