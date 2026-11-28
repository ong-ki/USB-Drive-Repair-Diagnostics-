package com.usbrepair.diagnostics.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.random.Random

/**
 * Pure Kotlin raw-block MBR + FAT32 volume formatter.
 *
 * Produces a volume that passes `fsck.fat` / Windows CHKDSK:
 *  - 1 MiB aligned single MBR partition (type 0x0C, FAT32 LBA)
 *  - stale MBR/GPT/boot structures wiped (incl. backup GPT at the end of the disk)
 *  - reserved area zeroed, BPB + FSInfo + backup copies at sectors 6/7
 *  - BOTH FAT copies zeroed over their whole length (not only the first sectors)
 *  - data region aligned to the cluster size, root directory cluster zeroed with a volume label
 *
 * Boot structures are written last so an interrupted format never leaves a valid-looking
 * volume pointing at stale FAT data.
 */
object Fat32Formatter {

    /** FAT32 needs at least 65525 clusters; anything less is FAT12/16 by definition. */
    const val MIN_FAT32_CLUSTERS = 65_525L
    const val MAX_FAT32_CLUSTERS = 0x0FFF_FFF5L
    private const val PARTITION_ALIGN_BYTES = 1L shl 20 // 1 MiB
    private const val WRITE_CHUNK_BYTES = 128 * 1024
    private const val DEFAULT_RESERVED_SECTORS = 32

    data class FormatProgress(
        val stageTitle: String,
        val fraction: Float,
        val currentLba: Long,
        val speedMbSec: Double,
    )

    /** Writes whole blocks at [lba]. Returns null on success or a human-readable error. */
    fun interface SectorWriter {
        fun write(lba: Long, data: ByteArray): String?
    }

    /** Reads [count] blocks at [lba]; returns null on failure. */
    fun interface SectorReader {
        fun read(lba: Long, count: Int): ByteArray?
    }

    data class Layout(
        val blockSize: Int,
        val totalBlocks: Long,
        val partitionStartLba: Long,
        val partitionBlocks: Long,
        val sectorsPerCluster: Int,
        val reservedSectors: Int,
        val fatSizeSectors: Long,
        val clusterCount: Long,
    ) {
        val numFats: Int get() = 2
        val fat1Start: Long get() = partitionStartLba + reservedSectors
        val fat2Start: Long get() = fat1Start + fatSizeSectors
        val dataStart: Long get() = fat2Start + fatSizeSectors
        val rootDirLba: Long get() = dataStart // root = cluster 2 = first data cluster
        val freeClusters: Long get() = clusterCount - 1 // root directory uses one
        val clusterBytes: Int get() = sectorsPerCluster * blockSize
    }

    class FormatCancelledException : RuntimeException("Format cancelled")

    /**
     * Computes a valid FAT32 layout, or fails with a readable reason.
     */
    fun computeLayout(totalBlocks: Long, blockSize: Int): Result<Layout> {
        if (blockSize !in setOf(512, 1024, 2048, 4096)) {
            return Result.failure(IllegalArgumentException("FAT32 supports 512/1024/2048/4096-byte sectors (drive reports $blockSize)"))
        }
        val partitionStart = PARTITION_ALIGN_BYTES / blockSize
        // MBR can only describe 2^32 - 1 sectors.
        val partitionBlocks = (totalBlocks - partitionStart).coerceAtMost(0xFFFF_FFFFL)
        if (partitionBlocks <= 0L) {
            return Result.failure(IllegalArgumentException("Drive too small for FAT32 (${formatCapacityBytes(totalBlocks * blockSize)})"))
        }

        val spc = computeSectorsPerCluster(partitionBlocks, blockSize)

        // FAT size: start from a safe over-estimate and shrink while it still covers every cluster.
        var fat = fatSectorsNeeded((partitionBlocks - DEFAULT_RESERVED_SECTORS) / spc, blockSize)
        while (fat > 1) {
            val candidate = fat - 1
            val clusters = (partitionBlocks - DEFAULT_RESERVED_SECTORS - 2 * candidate) / spc
            if (clusters <= 0 || fatSectorsNeeded(clusters, blockSize) > candidate) break
            fat = candidate
        }

        // Pad reserved sectors so the data region starts on a cluster boundary
        // (partition start is 1 MiB aligned, so data clusters become flash-page aligned).
        var reserved = DEFAULT_RESERVED_SECTORS
        val misalign = ((reserved + 2 * fat) % spc).toInt()
        if (misalign != 0) reserved += spc - misalign

        val clusters = (partitionBlocks - reserved - 2 * fat) / spc
        if (clusters < MIN_FAT32_CLUSTERS) {
            return Result.failure(
                IllegalArgumentException(
                    "Drive too small for FAT32: ${formatCapacityBytes(totalBlocks * blockSize)} gives $clusters clusters (minimum $MIN_FAT32_CLUSTERS, ~33 MB)",
                ),
            )
        }
        if (clusters > MAX_FAT32_CLUSTERS) {
            return Result.failure(IllegalArgumentException("Too many clusters for FAT32 ($clusters)"))
        }
        check(fatSectorsNeeded(clusters, blockSize) <= fat) { "FAT too small" }

        return Result.success(
            Layout(
                blockSize = blockSize,
                totalBlocks = totalBlocks,
                partitionStartLba = partitionStart,
                partitionBlocks = partitionBlocks,
                sectorsPerCluster = spc,
                reservedSectors = reserved,
                fatSizeSectors = fat,
                clusterCount = clusters,
            ),
        )
    }

    private fun fatSectorsNeeded(clusters: Long, blockSize: Int): Long =
        ((clusters + 2) * 4 + blockSize - 1) / blockSize

    /** Formats through a [ScsiBotDriver] (WRITE(10/16) + SYNCHRONIZE CACHE). */
    fun formatFat32(
        driver: ScsiBotDriver,
        totalBlocks: Long,
        blockSize: Int,
        volumeLabel: String = "USB_REPAIR",
        isCancelled: () -> Boolean = { false },
        onProgress: (FormatProgress) -> Unit,
    ): Result<Layout> {
        val writer = SectorWriter { lba, data ->
            val r = driver.write10(lba, data, blockSize)
            if (r.passed) {
                null
            } else {
                val sense = if (r.cswStatus == 1) driver.requestSense() else null
                buildString {
                    append(String.format(Locale.US, "WRITE @ LBA %,d failed: %s", lba, r.cswStatusLabel))
                    if (sense != null && sense.senseKey != 0xFF) append(" · ").append(sense.summary)
                    else if (r.errorMessage != null) append(" · ").append(r.errorMessage)
                }
            }
        }
        val reader = SectorReader { lba, count ->
            val r = driver.readBlocks(lba, count, blockSize)
            if (r.passed) r.data else null
        }
        return format(
            writer = writer,
            reader = reader,
            flush = { driver.synchronizeCache10() },
            totalBlocks = totalBlocks,
            blockSize = blockSize,
            volumeLabel = volumeLabel,
            isCancelled = isCancelled,
            onProgress = onProgress,
        )
    }

    /**
     * Transport-independent formatter (used directly by unit tests against a disk image).
     */
    fun format(
        writer: SectorWriter,
        reader: SectorReader?,
        flush: () -> Unit,
        totalBlocks: Long,
        blockSize: Int,
        volumeLabel: String = "USB_REPAIR",
        isCancelled: () -> Boolean = { false },
        onProgress: (FormatProgress) -> Unit = {},
    ): Result<Layout> {
        val layout = computeLayout(totalBlocks, blockSize).getOrElse { return Result.failure(it) }
        val label = sanitizeVolumeLabel(volumeLabel)
        val volumeId = Random.nextInt()

        val tailWipeBlocks = (64L * 1024 / blockSize).coerceAtMost(totalBlocks - layout.dataStart - layout.sectorsPerCluster)
            .coerceAtLeast(0L)
        val plannedBlocks = layout.partitionStartLba + layout.reservedSectors + 2 * layout.fatSizeSectors +
            layout.sectorsPerCluster + tailWipeBlocks
        var writtenBlocks = 0L
        val startNs = System.nanoTime()

        fun speed(): Double {
            val sec = ((System.nanoTime() - startNs) / 1e9).coerceAtLeast(1e-3)
            return writtenBlocks.toDouble() * blockSize / (1024.0 * 1024.0) / sec
        }

        fun report(stage: String, lba: Long) {
            val fraction = (writtenBlocks.toDouble() / plannedBlocks).toFloat().coerceIn(0f, 0.98f)
            onProgress(FormatProgress(stage, fraction, lba, speed()))
        }

        fun writeChecked(lba: Long, data: ByteArray) {
            if (isCancelled()) throw FormatCancelledException()
            writer.write(lba, data)?.let { throw IllegalStateException(it) }
            writtenBlocks += data.size / blockSize
        }

        /** Zero-fills [count] blocks starting at [lba], optionally with a custom first block. */
        fun zeroRange(stage: String, lba: Long, count: Long, firstBlock: ByteArray? = null) {
            val chunkBlocks = (WRITE_CHUNK_BYTES / blockSize).toLong()
            val zero = ByteArray(WRITE_CHUNK_BYTES)
            var done = 0L
            var lastReport = 0L
            while (done < count) {
                val n = minOf(chunkBlocks, count - done).toInt()
                val buf = if (n.toLong() == chunkBlocks && !(done == 0L && firstBlock != null)) {
                    zero
                } else {
                    ByteArray(n * blockSize)
                }
                if (done == 0L && firstBlock != null) System.arraycopy(firstBlock, 0, buf, 0, blockSize)
                writeChecked(lba + done, buf)
                done += n
                val now = System.nanoTime()
                if (now - lastReport > 100_000_000L || done >= count) {
                    lastReport = now
                    report(stage, lba + done)
                }
            }
        }

        return try {
            // 1. Wipe LBA 0 .. partition start (old MBR, primary GPT, boot loaders).
            zeroRange("Wiping old partition table (LBA 0-${layout.partitionStartLba - 1})", 0L, layout.partitionStartLba)

            // 2. Wipe backup GPT at the end of the disk so tools don't resurrect an old GPT.
            if (tailWipeBlocks > 0) {
                zeroRange("Wiping backup GPT", totalBlocks - tailWipeBlocks, tailWipeBlocks)
            }

            // 3. Zero the reserved area (old boot sectors / superblocks).
            zeroRange("Clearing reserved sectors", layout.partitionStartLba, layout.reservedSectors.toLong())

            // 4. FAT1 and FAT2, each fully zeroed with media/EOC entries in the first sector.
            val fatHead = buildFatTable(blockSize)
            zeroRange("Writing FAT #1 (${formatCapacityBytes(layout.fatSizeSectors * blockSize)})", layout.fat1Start, layout.fatSizeSectors, fatHead)
            zeroRange("Writing FAT #2 (${formatCapacityBytes(layout.fatSizeSectors * blockSize)})", layout.fat2Start, layout.fatSizeSectors, fatHead)

            // 5. Root directory cluster.
            report("Writing root directory", layout.rootDirLba)
            writeChecked(layout.rootDirLba, buildRootCluster(layout.sectorsPerCluster, blockSize, label))

            // 6. Boot sector + FSInfo (+ backups at 6/7).
            report("Writing FAT32 boot sector & FSInfo", layout.partitionStartLba)
            val vbr = buildBpb(
                partitionStartLba = layout.partitionStartLba,
                partitionBlocks = layout.partitionBlocks,
                sectorsPerCluster = layout.sectorsPerCluster,
                reservedSectors = layout.reservedSectors,
                fatSizeSectors = layout.fatSizeSectors.toInt(),
                volumeLabel = label,
                blockSize = blockSize,
                volumeId = volumeId,
            )
            val fsInfo = buildFsInfo(layout.freeClusters, blockSize)
            val boot2 = buildBootSector2(blockSize)
            writeChecked(layout.partitionStartLba, vbr + fsInfo + boot2)
            writeChecked(layout.partitionStartLba + 6, vbr + fsInfo + boot2)

            // 7. MBR last.
            report("Writing MBR partition table", 0L)
            writeChecked(0L, buildMbrSector(layout.partitionStartLba, layout.partitionBlocks, blockSize))

            report("Flushing drive cache", totalBlocks)
            runCatching { flush() }

            // 8. Read-back verification of the critical sectors.
            if (reader != null) {
                report("Verifying boot structures", 0L)
                val mbrBack = reader.read(0L, 1)
                val vbrBack = reader.read(layout.partitionStartLba, 1)
                val fatBack = reader.read(layout.fat1Start, 1)
                if (mbrBack == null || vbrBack == null || fatBack == null) {
                    throw IllegalStateException("Read-back after format failed — drive may be failing")
                }
                if (mbrBack.copyOf(512)[510] != 0x55.toByte() || !vbrBack.copyOf(blockSize).contentEquals(vbr) ||
                    !fatBack.copyOf(blockSize).contentEquals(fatHead)
                ) {
                    throw IllegalStateException("Read-back mismatch — drive does not retain written data (fake capacity or failing flash)")
                }
            }

            onProgress(FormatProgress("FAT32 Format Complete", 1.0f, totalBlocks, speed()))
            Result.success(layout)
        } catch (e: FormatCancelledException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        }
    }

    /** FAT volume labels: up to 11 chars, upper-case, no `"*+,./:;<=>?[\]|`. */
    fun sanitizeVolumeLabel(label: String): String {
        val cleaned = label.uppercase(Locale.US)
            .filter { it.code in 0x20..0x7E && it !in "\"*+,./:;<=>?[\\]|" }
            .take(11)
            .trimEnd()
        return cleaned.ifEmpty { "NO NAME" }
    }

    /**
     * Cluster size following Microsoft's FAT32 defaults (expressed in bytes so it works for
     * any sector size): <=260 MB 512 B (min 4 KB-ish practical), <8 GB 4 KB, <16 GB 8 KB,
     * <32 GB 16 KB, otherwise 32 KB.
     */
    fun computeSectorsPerCluster(partitionBlocks: Long, blockSize: Int = 512): Int {
        val bytes = partitionBlocks * blockSize
        val mb = 1024L * 1024L
        val clusterBytes = when {
            bytes <= 260L * mb -> 512
            bytes < 8L * 1024 * mb -> 4096
            bytes < 16L * 1024 * mb -> 8192
            bytes < 32L * 1024 * mb -> 16384
            else -> 32768
        }
        return (clusterBytes / blockSize).coerceIn(1, 128)
    }

    fun buildMbrSector(startLba: Long, sectorCount: Long, blockSize: Int = 512): ByteArray {
        val mbr = ByteArray(blockSize)
        val buf = ByteBuffer.wrap(mbr).order(ByteOrder.LITTLE_ENDIAN)
        // Disk signature (Windows uses it to track volumes).
        buf.putInt(440, Random.nextInt().let { if (it == 0) 1 else it })
        val p1 = 446
        mbr[p1] = 0x00 // Non-bootable
        writeChs(mbr, p1 + 1, startLba)
        mbr[p1 + 4] = 0x0C // FAT32 LBA
        writeChs(mbr, p1 + 5, startLba + sectorCount - 1)
        buf.putInt(p1 + 8, startLba.toInt())
        buf.putInt(p1 + 12, sectorCount.toInt())
        mbr[510] = 0x55
        mbr[511] = 0xAA.toByte()
        return mbr
    }

    /** CHS address with 255 heads / 63 sectors geometry; saturates to FE FF FF beyond 8 GB. */
    private fun writeChs(dst: ByteArray, off: Int, lba: Long) {
        val heads = 255L
        val spt = 63L
        val cyl = lba / (heads * spt)
        if (cyl > 1023) {
            dst[off] = 0xFE.toByte()
            dst[off + 1] = 0xFF.toByte()
            dst[off + 2] = 0xFF.toByte()
            return
        }
        val head = (lba / spt) % heads
        val sector = (lba % spt) + 1
        dst[off] = head.toByte()
        dst[off + 1] = ((sector and 0x3F) or ((cyl shr 2) and 0xC0)).toByte()
        dst[off + 2] = (cyl and 0xFF).toByte()
    }

    fun buildBpb(
        partitionStartLba: Long,
        partitionBlocks: Long,
        sectorsPerCluster: Int,
        reservedSectors: Int = 32,
        fatSizeSectors: Int,
        volumeLabel: String = "USB_REPAIR",
        blockSize: Int = 512,
        volumeId: Int = Random.nextInt(),
    ): ByteArray {
        val vbr = ByteArray(blockSize)
        val buf = ByteBuffer.wrap(vbr).order(ByteOrder.LITTLE_ENDIAN)
        vbr[0] = 0xEB.toByte()
        vbr[1] = 0x58
        vbr[2] = 0x90.toByte()
        System.arraycopy("MSDOS5.0".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 3, 8)
        buf.putShort(11, blockSize.toShort())
        vbr[13] = sectorsPerCluster.toByte()
        buf.putShort(14, reservedSectors.toShort())
        vbr[16] = 2 // NumFATs
        buf.putShort(17, 0) // RootEntCnt (0 for FAT32)
        buf.putShort(19, 0) // TotSec16
        vbr[21] = 0xF8.toByte() // Media
        buf.putShort(22, 0) // FATSz16
        buf.putShort(24, 63) // Sectors per track
        buf.putShort(26, 255) // Heads
        buf.putInt(28, partitionStartLba.toInt())
        buf.putInt(32, partitionBlocks.toInt())
        buf.putInt(36, fatSizeSectors)
        buf.putShort(40, 0) // ExtFlags: FAT mirroring enabled
        buf.putShort(42, 0) // FSVer 0.0
        buf.putInt(44, 2) // RootClus
        buf.putShort(48, 1) // FSInfo sector
        buf.putShort(50, 6) // Backup boot sector
        vbr[64] = 0x80.toByte() // Drive number
        vbr[66] = 0x29 // Extended boot signature
        buf.putInt(67, volumeId)
        val label = sanitizeVolumeLabel(volumeLabel).padEnd(11, ' ').toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(label, 0, vbr, 71, 11)
        System.arraycopy("FAT32   ".toByteArray(StandardCharsets.US_ASCII), 0, vbr, 82, 8)
        // Minimal boot code at 0x5A (jump target): print message, wait for key, INT 19h reboot.
        val msg = "This is not a bootable disk. Remove it and press any key.\r\n"
            .toByteArray(StandardCharsets.US_ASCII)
        val code = byteArrayOf(
            0x0E, 0x1F, // push cs; pop ds
            0xBE.toByte(), 0x77, 0x7C, // mov si, 0x7C77 (message)
            0xAC.toByte(), // lodsb
            0x22, 0xC0.toByte(), // and al, al
            0x74, 0x0B, // jz key
            0x56, // push si
            0xB4.toByte(), 0x0E, // mov ah, 0x0E
            0xBB.toByte(), 0x07, 0x00, // mov bx, 7
            0xCD.toByte(), 0x10, // int 10h
            0x5E, // pop si
            0xEB.toByte(), 0xF0.toByte(), // jmp lodsb
            0x32, 0xE4.toByte(), // key: xor ah, ah
            0xCD.toByte(), 0x16, // int 16h
            0xCD.toByte(), 0x19, // int 19h
            0xEB.toByte(), 0xFE.toByte(), // jmp $
        )
        System.arraycopy(code, 0, vbr, 0x5A, code.size)
        System.arraycopy(msg, 0, vbr, 0x77, msg.size)
        vbr[510] = 0x55
        vbr[511] = 0xAA.toByte()
        return vbr
    }

    fun buildFsInfo(freeClusterCount: Long, blockSize: Int = 512): ByteArray {
        val fsInfo = ByteArray(blockSize)
        val buf = ByteBuffer.wrap(fsInfo).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, 0x41615252) // LeadSig "RRaA"
        buf.putInt(484, 0x61417272) // StrucSig "rrAa"
        buf.putInt(488, freeClusterCount.coerceAtMost(0xFFFFFFFEL).toInt())
        buf.putInt(492, 3) // Next free cluster hint
        buf.putInt(508, 0xAA550000.toInt()) // TrailSig (00 00 55 AA)
        return fsInfo
    }

    /** Third boot sector (sector 2) — empty with the 0x55AA trail signature, as mkfs.fat/Windows write it. */
    fun buildBootSector2(blockSize: Int = 512): ByteArray {
        val s = ByteArray(blockSize)
        s[blockSize - 2] = 0x55
        s[blockSize - 1] = 0xAA.toByte()
        return s
    }

    fun buildFatTable(blockSize: Int = 512): ByteArray {
        val fatFirstSector = ByteArray(blockSize)
        ByteBuffer.wrap(fatFirstSector).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x0FFFFFF8) // FAT[0]: media descriptor
            putInt(0x0FFFFFFF) // FAT[1]: clean shutdown / no I/O errors
            putInt(0x0FFFFFFF) // FAT[2]: root directory, end of chain
        }
        return fatFirstSector
    }

    fun buildRootCluster(
        sectorsPerCluster: Int,
        blockSize: Int = 512,
        volumeLabel: String = "USB_REPAIR",
    ): ByteArray {
        val rootClusterBytes = ByteArray(sectorsPerCluster * blockSize)
        val labelBytes = sanitizeVolumeLabel(volumeLabel).padEnd(11, ' ').toByteArray(StandardCharsets.US_ASCII)
        System.arraycopy(labelBytes, 0, rootClusterBytes, 0, 11)
        rootClusterBytes[11] = 0x08 // Volume Label attribute
        return rootClusterBytes
    }
}
