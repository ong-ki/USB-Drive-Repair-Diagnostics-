package com.usbrepair.diagnostics.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class Fat32FormatterTest {

    @Test
    fun buildMbrSector_writesBootSignatureAndFat32LbaPartition() {
        val startLba = 2048L
        val totalSectors = 62_521_344L // ~30 GB

        val mbr = Fat32Formatter.buildMbrSector(startLba, totalSectors)
        assertEquals(512, mbr.size)

        // Boot signature 0x55AA at bytes 510-511
        assertEquals(0x55.toByte(), mbr[510])
        assertEquals(0xAA.toByte(), mbr[511])
        assertEquals(0x55AA, ((mbr[510].toInt() and 0xFF) shl 8) or (mbr[511].toInt() and 0xFF))

        // Partition 1 entry at offset 446: type = 0x0C (FAT32 LBA)
        assertEquals(0x0C.toByte(), mbr[446 + 4])

        val le = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(startLba, le.getInt(446 + 8).toLong() and 0xFFFFFFFFL)
        assertEquals(totalSectors, le.getInt(446 + 12).toLong() and 0xFFFFFFFFL)
    }

    @Test
    fun buildBpb_writesOemBytesPerSectorClusterSizeAndTotalSectors() {
        val validClusterSizes = setOf(1, 2, 4, 8, 16, 32, 64, 128)
        val testSizes = listOf(100_000L, 1_000_000L, 20_000_000L, 120_000_000L)

        for (partitionBlocks in testSizes) {
            val spc = Fat32Formatter.computeSectorsPerCluster(partitionBlocks)
            assertTrue("sectorsPerCluster=$spc must be a valid power of two in 1..128", spc in validClusterSizes)

            val bpb = Fat32Formatter.buildBpb(
                partitionStartLba = 2048L,
                partitionBlocks = partitionBlocks,
                sectorsPerCluster = spc,
                reservedSectors = 32,
                fatSizeSectors = 1024,
                volumeLabel = "USB_REPAIR ",
            )
            assertEquals(512, bpb.size)

            val le = ByteBuffer.wrap(bpb).order(ByteOrder.LITTLE_ENDIAN)
            // OEM Name at offset 3..10
            assertEquals("MSDOS5.0", String(bpb, 3, 8, StandardCharsets.US_ASCII))
            // Bytes per sector = 512 at offset 11
            assertEquals(512, le.getShort(11).toInt() and 0xFFFF)
            // Sectors per cluster at offset 13
            val bpbSpc = bpb[13].toInt() and 0xFF
            assertEquals(spc, bpbSpc)
            assertTrue(bpbSpc in validClusterSizes)
            // Hidden sectors (partition start LBA) at offset 28
            assertEquals(2048L, le.getInt(28).toLong() and 0xFFFFFFFFL)
            // Total sectors (BPB_TotSec32) at offset 32 matches input
            assertEquals(partitionBlocks, le.getInt(32).toLong() and 0xFFFFFFFFL)
            // FAT32 filesystem label at offset 82..89
            assertEquals("FAT32   ", String(bpb, 82, 8, StandardCharsets.US_ASCII))
            // VBR boot signature 0x55AA
            assertEquals(0x55.toByte(), bpb[510])
            assertEquals(0xAA.toByte(), bpb[511])
        }
    }

    @Test
    fun buildFsInfo_writesAllThreeRequiredSignatures() {
        val freeClusters = 1_234_567L
        val fsInfo = Fat32Formatter.buildFsInfo(freeClusters)
        assertEquals(512, fsInfo.size)

        val le = ByteBuffer.wrap(fsInfo).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x41615252, le.getInt(0))            // Lead signature
        assertEquals(0x61417272, le.getInt(484))          // Struct signature
        assertEquals(freeClusters.toInt(), le.getInt(488))
        assertEquals(3, le.getInt(492))                   // Next free cluster hint
        assertEquals(0xAA550000.toInt(), le.getInt(508))  // Trail signature
    }

    @Test
    fun buildFatTableAndRootCluster_initializeReservedEntriesAndVolumeLabel() {
        val fat = Fat32Formatter.buildFatTable(blockSize = 512)
        assertEquals(512, fat.size)
        val le = ByteBuffer.wrap(fat).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x0FFFFFF8, le.getInt(0))
        assertEquals(0x0FFFFFFF, le.getInt(4))
        assertEquals(0x0FFFFFFF, le.getInt(8))
        assertEquals(0, le.getInt(12))

        val root = Fat32Formatter.buildRootCluster(sectorsPerCluster = 8, blockSize = 512, volumeLabel = "USB_TEST")
        assertEquals(8 * 512, root.size)
        assertEquals("USB_TEST   ", String(root, 0, 11, StandardCharsets.US_ASCII))
        assertEquals(0x08.toByte(), root[11]) // Volume label attribute
    }
}
