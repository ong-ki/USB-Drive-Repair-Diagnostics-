package com.usbrepair.diagnostics.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin raw-block MBR + FAT32 volume formatter executed over SCSI WRITE(10).
 */
object Fat32Formatter {

    data class FormatProgress(
        val stageTitle: String,
        val fraction: Float,
        val currentLba: Long,
        val speedMbSec: Double,
    )

    fun formatFat32(
        driver: ScsiBotDriver,
        totalBlocks: Long,
        blockSize: Int,
        volumeLabel: String = "USB_REPAIR ",
        onProgress: (FormatProgress) -> Unit,
    ): Result<Unit> {
        if (blockSize != 512) {
            return Result.failure(IllegalArgumentException("FAT32 formatter requires 512-byte sectors (got $blockSize)"))
        }
        val partitionStartLba = 2048L
        val maxFat32Blocks = 0xFFFFFFFFL
        val partitionBlocks = (totalBlocks - partitionStartLba).coerceAtMost(maxFat32Blocks)
        if (partitionBlocks < 65536L) {
            return Result.failure(IllegalArgumentException("Drive too small for FAT32 ($totalBlocks blocks)"))
        }

        val sectorsPerCluster = computeSectorsPerCluster(partitionBlocks)
        val reservedSectors = 32
        val numFats = 2
        val rootCluster = 2L
        val estClusters = (partitionBlocks - reservedSectors) / sectorsPerCluster
        val fatSizeSectors = (((estClusters + 2) * 4 + blockSize - 1) / blockSize).toInt().coerceAtLeast(1)
        val fat1Start = partitionStartLba + reservedSectors
        val fat2Start = fat1Start + fatSizeSectors
        val dataStart = fat2Start + fatSizeSectors

        // Stage 1: Clean MBR at LBA 0
        onProgress(FormatProgress("Writing Clean MBR (LBA 0)", 0.12f, 0L, 12.0))
        val mbr = buildMbrSector(partitionStartLba, partitionBlocks)
        val r1 = driver.write10(0L, mbr, blockSize)
        if (!r1.passed) return Result.failure(IllegalStateException("MBR write failed: ${r1.cswStatusLabel}"))

        // Stage 2: FAT32 BPB (VBR) + FSInfo + Backup Boot Sector
        onProgress(FormatProgress("Writing FAT32 BPB & FSInfo", 0.35f, partitionStartLba, 18.0))
        val vbr = buildBpb(
            partitionStartLba = partitionStartLba,
            partitionBlocks = partitionBlocks,
            sectorsPerCluster = sectorsPerCluster,
            reservedSectors = reservedSectors,
            fatSizeSectors = fatSizeSectors,
            volumeLabel = volumeLabel,
        )
        val fsInfo = buildFsInfo((partitionBlocks - reservedSectors - numFats * fatSizeSectors) / sectorsPerCluster - 1)
        val r2 = driver.write10(partitionStartLba, vbr, blockSize)
        val r3 = driver.write10(partitionStartLba + 1, fsInfo, blockSize)
        val r4 = driver.write10(partitionStartLba + 6, vbr, blockSize)
        val r5 = driver.write10(partitionStartLba + 7, fsInfo, blockSize)
        if (!r2.passed || !r3.passed || !r4.passed || !r5.passed) {
            return Result.failure(IllegalStateException("FAT32 VBR/FSInfo write failed"))
        }

        // Stage 3: Initialize FAT1 & FAT2 initial sectors
        onProgress(FormatProgress("Initializing FAT1 & FAT2 Tables", 0.62f, fat1Start, 22.0))
        val fatFirstSector = buildFatTable(blockSize)
        val zeroBatch = ByteArray(blockSize * 16)
        val f1 = driver.write10(fat1Start, fatFirstSector, blockSize)
        val f2 = driver.write10(fat2Start, fatFirstSector, blockSize)
        if (!f1.passed || !f2.passed) {
            return Result.failure(IllegalStateException("FAT table header write failed"))
        }
        val clearSectors = minOf(fatSizeSectors - 1, 64)
        if (clearSectors > 0) {
            var cleared = 0
            while (cleared < clearSectors) {
                val count = minOf(16, clearSectors - cleared)
                val buf = if (count == 16) zeroBatch else ByteArray(count * blockSize)
                driver.write10(fat1Start + 1 + cleared, buf, blockSize)
                driver.write10(fat2Start + 1 + cleared, buf, blockSize)
                cleared += count
            }
        }

        // Stage 4: Zero root directory cluster (cluster 2)
        onProgress(FormatProgress("Writing Root Directory Cluster", 0.85f, dataStart, 20.0))
        val rootClusterBytes = buildRootCluster(sectorsPerCluster, blockSize, volumeLabel)
        val rRoot = driver.write10(dataStart + (rootCluster - 2L) * sectorsPerCluster, rootClusterBytes, blockSize)
        if (!rRoot.passed) {
            return Result.failure(IllegalStateException("Root cluster write failed: ${rRoot.cswStatusLabel}"))
        }

        // Stage 5: Flush caches
        onProgress(FormatProgress("Flushing BOT Bulk Buffers", 0.96f, totalBlocks, 15.0))
        driver.synchronizeCache10()
        onProgress(FormatProgress("FAT32 Format Complete", 1.0f, totalBlocks, 15.0))
        return Result.success(Unit)
    }

    fun computeSectorsPerCluster(partitionBlocks: Long): Int = when {
        partitionBlocks >= 67_108_864L -> 64 // >= 32 GB -> 32 KB cluster
        partitionBlocks >= 16_777_216L -> 32 // >= 8 GB  -> 16 KB cluster
        partitionBlocks >= 532_480L -> 8     // >= 260 MB -> 4 KB cluster
        else -> 1
    }

    fun buildMbrSector(startLba: Long, sectorCount: Long): ByteArray {
        val mbr = ByteArray(512)
        val buf = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
        val p1 = 446
        mbr[p1] = 0x00 // Non-bootable
        mbr[p1 + 1] = 0xFE.toByte()
        mbr[p1 + 2] = 0xFF.toByte()
        mbr[p1 + 3] = 0xFF.toByte()
        mbr[p1 + 4] = 0x0C // FAT32 LBA
        mbr[p1 + 5] = 0xFE.toByte()
        mbr[p1 + 6] = 0xFF.toByte()
        mbr[p1 + 7] = 0xFF.toByte()
        buf.putInt(p1 + 8, startLba.toInt())
        buf.putInt(p1 + 12, sectorCount.toInt())
        mbr[510] = 0x55
        mbr[511] = 0xAA.toByte()
        return mbr
    }

    fun buildBpb(
        partitionStartLba: Long,
        partitionBlocks: Long,
        sectorsPerCluster: Int,
        reservedSectors: Int = 32,
        fatSizeSectors: Int,
        volumeLabel: String = "USB_REPAIR ",
    ): ByteArray {
        val vbr = ByteArray(512)
        val buf = ByteBuffer.wrap(vbr).order(ByteOrder.LITTLE_ENDIAN)
        vbr[0] = 0xEB.toByte()
        vbr[1] = 0x58
        vbr[2] = 0x90.toByte()
        System.arraycopy("MSDOS5.0".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 3, 8)
        buf.putShort(11, 512)
        vbr[13] = sectorsPerCluster.toByte()
        buf.putShort(14, reservedSectors.toShort())
        vbr[16] = 2 // NumFATs
        buf.putShort(17, 0)
        buf.putShort(19, 0)
        vbr[21] = 0xF8.toByte() // Media
        buf.putShort(22, 0)
        buf.putShort(24, 63) // Sectors per track
        buf.putShort(26, 255) // Heads
        buf.putInt(28, partitionStartLba.toInt())
        buf.putInt(32, partitionBlocks.toInt())
        buf.putInt(36, fatSizeSectors)
        buf.putShort(40, 0) // ExtFlags
        buf.putShort(42, 0) // FSVer
        buf.putInt(44, 2) // RootClus
        buf.putShort(48, 1) // FSInfo
        buf.putShort(50, 6) // BkBootSec
        vbr[64] = 0x80.toByte()
        vbr[66] = 0x29
        buf.putInt(67, (System.currentTimeMillis() and 0xFFFFFFFFL).toInt())
        val label = volumeLabel.padEnd(11, ' ').take(11).toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(label, 0, vbr, 71, 11)
        System.arraycopy("FAT32   ".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 82, 8)
        vbr[510] = 0x55
        vbr[511] = 0xAA.toByte()
        return vbr
    }

    fun buildFsInfo(freeClusterCount: Long): ByteArray {
        val fsInfo = ByteArray(512)
        val buf = ByteBuffer.wrap(fsInfo).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 0x41615252) // LeadSig "RRaA"
        buf.putInt(484, 0x61417272) // StrucSig "rrAa"
        buf.putInt(488, freeClusterCount.coerceAtMost(0xFFFFFFFEL).toInt())
        buf.putInt(492, 3) // Next free cluster hint
        buf.putInt(508, 0xAA550000.toInt()) // TrailSig (00 00 55 AA)
        return fsInfo
    }

    fun buildFatTable(blockSize: Int = 512): ByteArray {
        val fatFirstSector = ByteArray(blockSize)
        ByteBuffer.wrap(fatFirstSector).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x0FFFFFF8) // Media descriptor + EOC
            putInt(0x0FFFFFFF) // Clean shutdown / EOC
            putInt(0x0FFFFFFF) // Cluster 2 (Root dir) EOC
        }
        return fatFirstSector
    }

    fun buildRootCluster(
        sectorsPerCluster: Int,
        blockSize: Int = 512,
        volumeLabel: String = "USB_REPAIR ",
    ): ByteArray {
        val rootClusterBytes = ByteArray(sectorsPerCluster * blockSize)
        val labelBytes = volumeLabel.padEnd(11, ' ').take(11).toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(labelBytes, 0, rootClusterBytes, 0, 11)
        rootClusterBytes[11] = 0x08 // Volume Label attribute
        return rootClusterBytes
    }
}
