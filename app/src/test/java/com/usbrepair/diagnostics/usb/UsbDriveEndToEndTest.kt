package com.usbrepair.diagnostics.usb

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * End-to-end tests: ScsiBotDriver -> BOT wire protocol -> simulated USB stick -> disk image.
 *
 * Set env FAT_IMAGE_DIR to keep the formatted images (verify_fat_images.sh runs fsck.fat / mtools on them).
 */
class UsbDriveEndToEndTest {

    private val drives = mutableListOf<SimulatedBotDrive>()
    private val keepDir: File? = System.getenv("FAT_IMAGE_DIR")?.let { File(it).apply { mkdirs() } }

    private fun newDrive(name: String, bytes: Long, blockSize: Int = 512, configure: SimulatedBotDrive.() -> Unit = {}): SimulatedBotDrive {
        val file = if (keepDir != null) File(keepDir, "$name.img").apply { delete() } else File.createTempFile(name, ".img").apply { deleteOnExit() }
        // Fill with garbage-looking stale data in the regions a formatter must clear.
        val drive = SimulatedBotDrive(file, blockSize, bytes / blockSize).apply(configure)
        drives += drive
        return drive
    }

    @After
    fun tearDown() {
        drives.forEach { it.close() }
        if (keepDir == null) drives.forEach { it.imageFile.delete() }
    }

    private fun stale(drive: SimulatedBotDrive) {
        // Old GPT-ish junk at the start and the end, and garbage across the future FAT area.
        RandomAccessFile(drive.imageFile, "rw").use { raf ->
            val junk = ByteArray(4 * 1024 * 1024) { (it * 31 + 7).toByte() }
            raf.seek(0); raf.write(junk)
            raf.seek(drive.totalBlocks * drive.blockSize - 64 * 1024)
            raf.write(junk, 0, 64 * 1024)
        }
    }

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    private fun formatAndCheck(name: String, bytes: Long, blockSize: Int = 512) {
        val sim = newDrive(name, bytes, blockSize)
        stale(sim)
        val driver = ScsiBotDriver(sim)
        val cap = driver.readCapacity()
        assertTrue(cap.raw.passed)
        assertEquals(sim.totalBlocks, cap.totalBlocks)
        assertEquals(blockSize, cap.blockSize)

        val progress = mutableListOf<Fat32Formatter.FormatProgress>()
        val result = Fat32Formatter.formatFat32(driver, cap.totalBlocks, cap.blockSize, "My Stick") { progress += it }
        assertTrue("format failed: ${result.exceptionOrNull()}", result.isSuccess)
        val layout = result.getOrThrow()
        assertEquals(1.0f, progress.last().fraction)
        assertTrue(progress.zipWithNext().all { (a, b) -> b.fraction >= a.fraction })

        // Partition table as the app re-reads it.
        val pt = driver.readPartitionTable(blockSize)
        assertEquals("MBR", pt.scheme)
        assertEquals(1, pt.partitions.size)
        assertEquals(layout.partitionStartLba, pt.partitions[0].startLba)
        assertEquals("FAT32 LBA (0x0C)", pt.partitions[0].typeLabel)

        // On-disk structure checks.
        val vbr = driver.readBlocks(layout.partitionStartLba, 1, blockSize).data
        val b = le(vbr)
        assertEquals(blockSize, b.getShort(11).toInt() and 0xFFFF)
        assertEquals(layout.sectorsPerCluster, vbr[13].toInt() and 0xFF)
        assertEquals(layout.reservedSectors, b.getShort(14).toInt() and 0xFFFF)
        assertEquals("MY STICK   ", String(vbr, 71, 11, StandardCharsets.US_ASCII))
        assertArrayEquals(vbr, driver.readBlocks(layout.partitionStartLba + 6, 1, blockSize).data)
        assertTrue(layout.clusterCount >= Fat32Formatter.MIN_FAT32_CLUSTERS)
        // Data region must be cluster aligned.
        assertEquals(0L, (layout.dataStart * blockSize) % layout.clusterBytes)

        // FAT fully zeroed except the 3 reserved entries (stale junk must be gone).
        val fatBlocks = layout.fatSizeSectors
        var lba = layout.fat1Start
        while (lba < layout.fat2Start + fatBlocks) {
            val n = minOf(256L, layout.fat2Start + fatBlocks - lba).toInt()
            val data = driver.readBlocks(lba, n, blockSize).data
            for (i in data.indices) {
                val blockLba = lba + i / blockSize
                val headerHere = (blockLba == layout.fat1Start || blockLba == layout.fat2Start) && i % blockSize < 12
                if (!headerHere) assertEquals("FAT byte at LBA ${lba + i / blockSize} off ${i % blockSize}", 0, data[i].toInt())
            }
            lba += n
        }
        // Backup GPT area at the end must be wiped.
        val tail = driver.readBlocks(sim.totalBlocks - 1, 1, blockSize).data
        assertTrue(tail.all { it == 0.toByte() })
        driver.close()
    }

    @Test fun format_40MB_512() = formatAndCheck("fat32_40MB_512", 40L shl 20)
    @Test fun format_300MB_512() = formatAndCheck("fat32_300MB_512", 300L shl 20)
    @Test fun format_2GB_512() = formatAndCheck("fat32_2GB_512", 2L shl 30)
    @Test fun format_8GB_512() = formatAndCheck("fat32_8GB_512", (8L shl 30) - (13L shl 20))
    @Test fun format_1GB_4096() = formatAndCheck("fat32_1GB_4096", 1L shl 30, 4096)

    @Test
    fun format_tooSmallDrive_isRejectedCleanly() {
        val sim = newDrive("tiny", 16L shl 20)
        val driver = ScsiBotDriver(sim)
        val r = Fat32Formatter.formatFat32(driver, sim.totalBlocks, 512) {}
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message!!.contains("too small"))
        assertEquals(0, sim.readCommands.size)
    }

    @Test
    fun format_writeProtectedDrive_reportsWriteProtect() {
        val sim = newDrive("wp", 64L shl 20) { writeProtected = true }
        val driver = ScsiBotDriver(sim)
        val r = Fat32Formatter.formatFat32(driver, sim.totalBlocks, 512) {}
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()!!.message, r.exceptionOrNull()!!.message!!.contains("Write-protected"))
    }

    @Test
    fun format_cancel_stopsWriting() {
        val sim = newDrive("cancel", 300L shl 20)
        val driver = ScsiBotDriver(sim)
        var calls = 0
        val r = Fat32Formatter.formatFat32(driver, sim.totalBlocks, 512, isCancelled = { ++calls > 3 }) {}
        assertTrue(r.exceptionOrNull() is Fat32Formatter.FormatCancelledException)
        // MBR is written last, so a cancelled format never leaves a partition table behind.
        assertFalse(driver.readPartitionTable(512).scheme == "MBR")
    }

    @Test
    fun probe_survivesUnitAttentionAfterAttach() {
        val sim = newDrive("ua", 64L shl 20) { unitAttentionCount = 3 }
        val driver = ScsiBotDriver(sim)
        val inquiry = driver.inquiry()
        assertEquals("SIMUSB", inquiry.vendor)
        val (tur, _) = driver.waitUntilReady(retryDelayMs = 0)
        assertTrue(tur.passed)
        val cap = driver.readCapacity()
        assertEquals(sim.totalBlocks, cap.totalBlocks)
    }

    private fun scanFindsBadBlocks(style: SimulatedBotDrive.ErrorStyle) {
        val sim = newDrive("scan_$style", 32L shl 20) {
            errorStyle = style
        }
        val total = sim.totalBlocks
        val bad = setOf(5_000L, 5_001L, 40_000L, total - 1)
        sim.badBlocks += bad
        val driver = ScsiBotDriver(sim)
        val scanner = DriveScanner(driver, total, 512)

        val full = scanner.fullScan(isActive = { true }) {}
        assertTrue(full.completed)
        assertEquals(total * 512, full.bytesRead)
        // Every bad LBA is inside a reported range, and ranges are small (pinpointed).
        for (b in bad) assertTrue("LBA $b not reported", full.badRanges.any { b >= it.lba && b < it.endExclusive })
        assertTrue(full.badBlocks <= bad.size * 16L)
        assertEquals(SectorState.BAD, full.cells[scanner.cellForLba(5_000L)])
        assertEquals(SectorState.BAD, full.cells[99])
        assertEquals(SectorState.OK, full.cells[50].let { if (it == SectorState.SLOW) SectorState.OK else it })
        assertTrue(full.cells.none { it == SectorState.UNSCANNED })

        // Driver must still be in sync after errors: a normal read works.
        assertTrue(driver.readBlocks(0, 8, 512).passed)

        // Quick scan samples the first and last LBAs.
        val quick = scanner.quickScan(isActive = { true }) {}
        assertTrue(quick.completed)
        assertEquals(SectorState.BAD, quick.cells[99])
        assertEquals(SectorState.OK, quick.cells[0].let { if (it == SectorState.SLOW) SectorState.OK else it })

        // Repair rewrites the precise ranges; afterwards the full scan is clean.
        val repair = scanner.repair(full.badRanges, isActive = { true }) { _, _, _, _ -> }
        assertTrue(repair.completed)
        assertTrue(repair.failedRanges.isEmpty())
        val after = scanner.fullScan(isActive = { true }) {}
        assertTrue(after.badRanges.isEmpty())
    }

    @Test fun scan_badBlocks_stallStyle() = scanFindsBadBlocks(SimulatedBotDrive.ErrorStyle.STALL)
    @Test fun scan_badBlocks_earlyCswStyle() = scanFindsBadBlocks(SimulatedBotDrive.ErrorStyle.EARLY_CSW)

    @Test
    fun repair_reportsPermanentlyBadBlocks() {
        val sim = newDrive("perm", 32L shl 20) {
            badBlocks += 1234L
            permanentBadBlocks = setOf(1234L)
        }
        val driver = ScsiBotDriver(sim)
        val scanner = DriveScanner(driver, sim.totalBlocks, 512)
        val full = scanner.fullScan({ true }) {}
        assertEquals(1, full.badRanges.size)
        val repair = scanner.repair(full.badRanges, { true }) { _, _, _, _ -> }
        assertEquals(1, repair.failedRanges.size)
    }

    @Test
    fun scan_cancel_stopsEarly() {
        val sim = newDrive("scancancel", 32L shl 20)
        val driver = ScsiBotDriver(sim)
        var n = 0
        val r = DriveScanner(driver, sim.totalBlocks, 512).fullScan({ ++n < 10 }) {}
        assertFalse(r.completed)
        assertTrue(r.bytesRead < sim.totalBlocks * 512)
    }

    @Test
    fun readWrite_largeTransfer_roundTrips() {
        val sim = newDrive("rw", 8L shl 20)
        val driver = ScsiBotDriver(sim)
        val data = ByteArray(128 * 1024) { (it * 7).toByte() }
        assertTrue(driver.write10(100, data, 512).passed)
        val back = driver.readBlocks(100, 256, 512)
        assertTrue(back.passed)
        assertArrayEquals(data, back.data)
        assertNotNull(driver.requestSense())
    }

    @Test
    fun rwCdb_switchesTo16ByteFormBeyond2TB() {
        assertEquals(10, ScsiBotDriver.buildRwCdb(0x28, 0x88, 0xFFFF_FF00L, 0xFF).size)
        val cdb = ScsiBotDriver.buildRwCdb(0x28, 0x88, 0x1_0000_0000L, 8)
        assertEquals(16, cdb.size)
        assertEquals(0x88.toByte(), cdb[0])
        assertEquals(0x1_0000_0000L, ByteBuffer.wrap(cdb, 2, 8).long)
    }

    @Test
    fun scan_controllerHangsPermanently_abortsQuicklyWithMessage() {
        val sim = newDrive("hang_forever", 32L shl 20)
        sim.hangRange = 20_000L..Long.MAX_VALUE
        val driver = ScsiBotDriver(sim)
        val statuses = mutableListOf<String>()
        val r = DriveScanner(driver, sim.totalBlocks, 512).fullScan({ true }, onStatus = { it?.let(statuses::add) }) {}
        assertFalse(r.completed)
        assertNotNull(r.abortReason)
        assertTrue("took ${sim.bulkInTimeouts} timeouts", sim.bulkInTimeouts <= 40)
        assertTrue("UI must be told about the stall", statuses.isNotEmpty())
        assertTrue(r.badRanges.isNotEmpty())
    }

    @Test
    fun scan_controllerHangsOnOneRegion_continuesPastIt() {
        val sim = newDrive("hang_region", 32L shl 20)
        sim.hangRange = 20_000L..20_050L
        val driver = ScsiBotDriver(sim)
        val r = DriveScanner(driver, sim.totalBlocks, 512).fullScan({ true }) {}
        assertTrue(r.abortReason, r.completed)
        assertTrue(r.badRanges.any { 20_000L >= it.lba && 20_000L < it.endExclusive })
        assertTrue("took ${sim.bulkInTimeouts} timeouts", sim.bulkInTimeouts <= 40)
        assertEquals(SectorState.OK, driver.let { _ -> r.cells[99] }.let { if (it == SectorState.SLOW) SectorState.OK else it })
    }
}
