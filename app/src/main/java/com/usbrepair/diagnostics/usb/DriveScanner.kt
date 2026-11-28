package com.usbrepair.diagnostics.usb

/** A run of unreadable blocks found by a scan. */
data class BadBlockRange(val lba: Long, val count: Int) {
    val endExclusive: Long get() = lba + count
}

data class ScanSnapshot(
    val cells: List<SectorState>,
    val progress: Float,
    val currentLba: Long,
    val bytesRead: Long,
    val speedMbSec: Double,
    val badBatches: Int,
    val badBlocks: Long,
)

data class ScanReport(
    val completed: Boolean,
    val cells: List<SectorState>,
    val badRanges: List<BadBlockRange>,
    val badBatches: Int,
    val bytesRead: Long,
    val elapsedNs: Long,
    val abortReason: String? = null,
) {
    val badBlocks: Long get() = badRanges.sumOf { it.count.toLong() }
    val speedMbSec: Double get() = DriveScanner.speedMbSec(bytesRead, elapsedNs)
}

data class RepairReport(
    val completed: Boolean,
    val repairedRanges: Int,
    val failedRanges: List<BadBlockRange>,
    val abortReason: String? = null,
)

/**
 * Surface scan / repair engine on top of [ScsiBotDriver], independent of Android UI so it can be
 * unit tested against a simulated Bulk-Only drive.
 */
class DriveScanner(
    private val driver: ScsiBotDriver,
    private val totalBlocks: Long,
    private val blockSize: Int,
    private val cellCount: Int = 100,
) {
    companion object {
        const val QUICK_SCAN_BLOCKS_PER_SAMPLE_BYTES = 16 * 1024
        const val FULL_SCAN_BATCH_BYTES = 64 * 1024
        const val FULL_SCAN_SUBDIVISIONS = 8
        const val SLOW_THRESHOLD_MS = 150L

        /** A healthy flash drive answers a 64 KB read in milliseconds; 3 s means it is hung. */
        const val SCAN_TIMEOUT_MS = 3000
        private const val UI_INTERVAL_NS = 120_000_000L

        /** Give up when this many consecutive batches fail without any CSW (hung controller). */
        private const val MAX_CONSECUTIVE_TRANSPORT_ERRORS = 4

        fun speedMbSec(bytes: Long, elapsedNs: Long): Double {
            if (bytes <= 0L) return 0.0
            val sec = (elapsedNs / 1e9).coerceAtLeast(0.001)
            return bytes / (1024.0 * 1024.0) / sec
        }

        fun mergeSectorState(current: SectorState, incoming: SectorState): SectorState {
            fun rank(s: SectorState) = when (s) {
                SectorState.UNSCANNED -> 0
                SectorState.OK -> 1
                SectorState.SLOW -> 2
                SectorState.BAD -> 3
            }
            return if (rank(incoming) >= rank(current)) incoming else current
        }

        /** Merges adjacent/overlapping ranges. */
        fun coalesce(ranges: List<BadBlockRange>): List<BadBlockRange> {
            if (ranges.isEmpty()) return ranges
            val sorted = ranges.sortedBy { it.lba }
            val out = mutableListOf<BadBlockRange>()
            var cur = sorted.first()
            for (r in sorted.drop(1)) {
                if (r.lba <= cur.endExclusive && (maxOf(cur.endExclusive, r.endExclusive) - cur.lba) <= Int.MAX_VALUE) {
                    cur = BadBlockRange(cur.lba, (maxOf(cur.endExclusive, r.endExclusive) - cur.lba).toInt())
                } else {
                    out += cur
                    cur = r
                }
            }
            out += cur
            return out
        }
    }

    private val safeBlockSize = blockSize.coerceAtLeast(512)

    fun cellForLba(lba: Long): Int =
        ((lba.toDouble() / totalBlocks.toDouble()) * cellCount).toInt().coerceIn(0, cellCount - 1)

    private enum class ReadOutcome { OK, BAD, TRANSPORT }

    private class Attempt(val outcome: ReadOutcome, val elapsedMs: Long)

    /**
     * One READ with sense handling: UNIT ATTENTION / BECOMING READY / ABORTED COMMAND are retried
     * once, so a single bus hiccup doesn't get reported as a bad sector.
     */
    private fun readOnce(lba: Long, count: Int, scratch: ByteArray?, onStatus: (String?) -> Unit = {}): Attempt {
        fun doRead() = if (scratch != null) {
            driver.read10Scan(lba, count, safeBlockSize, scratch, SCAN_TIMEOUT_MS)
        } else {
            driver.readBlocks(lba, count, safeBlockSize, SCAN_TIMEOUT_MS)
        }
        var res = doRead()
        if (res.passed) return Attempt(ReadOutcome.OK, res.elapsedMs)
        if (driver.isClosed) return Attempt(ReadOutcome.TRANSPORT, res.elapsedMs)
        onStatus(String.format(java.util.Locale.US, "Drive slow to respond at LBA %,d — recovering…", lba))

        val sense = if (res.cswStatus == 1) driver.requestSense() else null
        val transient = res.cswStatus != 1 || sense?.isTransient == true
        if (transient) {
            res = doRead()
            if (res.passed) return Attempt(ReadOutcome.OK, res.elapsedMs)
            if (res.cswStatus == 1) driver.requestSense()
        }
        val outcome = if (res.cswStatus == 1 || res.errorMessage?.startsWith("Short") == true) {
            ReadOutcome.BAD
        } else {
            // CBW/CSW failure: the read itself never completed. Still treat the region as bad,
            // but let the caller count consecutive transport failures to detect a hung drive.
            ReadOutcome.TRANSPORT
        }
        return Attempt(outcome, res.elapsedMs)
    }

    /** Samples [cellCount] evenly spaced 16 KB regions. */
    fun quickScan(
        isActive: () -> Boolean,
        onBadSector: () -> Unit = {},
        onStatus: (String?) -> Unit = {},
        onProgress: (ScanSnapshot) -> Unit,
    ): ScanReport {
        val cells = MutableList(cellCount) { SectorState.UNSCANNED }
        val bad = mutableListOf<BadBlockRange>()
        val startNs = System.nanoTime()
        var bytes = 0L
        var badBatches = 0
        var transportErrors = 0
        val sampleBlocks = (QUICK_SCAN_BLOCKS_PER_SAMPLE_BYTES / safeBlockSize).coerceAtLeast(1)

        for (cell in 0 until cellCount) {
            if (!isActive()) return report(false, cells, bad, badBatches, bytes, startNs)
            // Sample the middle of each cell's LBA span (cell 0 starts at LBA 0, last ends at the last LBA).
            val cellStart = (totalBlocks * cell) / cellCount
            val cellEnd = (totalBlocks * (cell + 1)) / cellCount
            val span = (cellEnd - cellStart).coerceAtLeast(1L)
            val count = minOf(sampleBlocks.toLong(), span, totalBlocks - cellStart).toInt().coerceAtLeast(1)
            val lba = when (cell) {
                0 -> 0L
                cellCount - 1 -> (totalBlocks - count).coerceAtLeast(0L)
                else -> cellStart + (span - count) / 2
            }

            val attempt = readOnce(lba, count, null, onStatus)
            bytes += count.toLong() * safeBlockSize
            cells[cell] = when (attempt.outcome) {
                ReadOutcome.OK -> if (attempt.elapsedMs >= SLOW_THRESHOLD_MS) SectorState.SLOW else SectorState.OK
                ReadOutcome.BAD, ReadOutcome.TRANSPORT -> {
                    badBatches++
                    bad += BadBlockRange(lba, count)
                    onBadSector()
                    SectorState.BAD
                }
            }
            transportErrors = if (attempt.outcome == ReadOutcome.TRANSPORT) transportErrors + 1 else 0
            if (driver.isClosed) return report(false, cells, bad, badBatches, bytes, startNs, "USB device disconnected")
            if (transportErrors >= MAX_CONSECUTIVE_TRANSPORT_ERRORS) {
                return report(false, cells, bad, badBatches, bytes, startNs, String.format(java.util.Locale.US, "Drive stopped responding near LBA %,d (controller hung — re-plug the drive)", lba))
            }

            onProgress(
                ScanSnapshot(
                    cells = cells.toList(),
                    progress = (cell + 1).toFloat() / cellCount,
                    currentLba = lba,
                    bytesRead = bytes,
                    speedMbSec = speedMbSec(bytes, System.nanoTime() - startNs),
                    badBatches = badBatches,
                    badBlocks = bad.sumOf { it.count.toLong() },
                ),
            )
        }
        return report(true, cells, bad, badBatches, bytes, startNs)
    }

    /**
     * Reads every LBA in 64 KB batches. A failing batch is re-read in 8 sub-batches so bad
     * regions are pinpointed (to ~8 KB) for the repair step.
     */
    fun fullScan(
        isActive: () -> Boolean,
        onBadSector: () -> Unit = {},
        onStatus: (String?) -> Unit = {},
        onProgress: (ScanSnapshot) -> Unit,
    ): ScanReport {
        val cells = MutableList(cellCount) { SectorState.UNSCANNED }
        val bad = mutableListOf<BadBlockRange>()
        val batchBlocks = (FULL_SCAN_BATCH_BYTES / safeBlockSize).coerceIn(1, 0xFFFF)
        val scratch = ByteArray(16 * 1024)
        val startNs = System.nanoTime()
        var bytes = 0L
        var badBatches = 0
        var transportErrors = 0
        var lastEmitNs = 0L
        var lba = 0L
        var stalled = false

        while (lba < totalBlocks) {
            if (!isActive()) return report(false, cells, bad, badBatches, bytes, startNs)
            val count = minOf(batchBlocks.toLong(), totalBlocks - lba).toInt()
            val attempt = readOnce(lba, count, scratch, onStatus)
            bytes += count.toLong() * safeBlockSize

            val firstCell = cellForLba(lba)
            val lastCell = cellForLba(lba + count - 1)
            val prevStates = (firstCell..lastCell).map { cells[it] }

            if (attempt.outcome == ReadOutcome.OK) {
                val state = if (attempt.elapsedMs >= SLOW_THRESHOLD_MS) SectorState.SLOW else SectorState.OK
                for (c in firstCell..lastCell) cells[c] = mergeSectorState(cells[c], state)
                transportErrors = 0
                if (stalled) { stalled = false; onStatus(null) }
            } else {
                stalled = true
                badBatches++
                onBadSector()
                // CHECK CONDITION = the drive answered, so narrowing the range is cheap.
                // A transport failure means the controller hung; re-reading 8 sub-ranges would
                // just hang 8 more times, so flag the whole batch and move on.
                bad += if (attempt.outcome == ReadOutcome.BAD) {
                    locateBadBlocks(lba, count, scratch, isActive)
                } else {
                    listOf(BadBlockRange(lba, count))
                }
                for (c in firstCell..lastCell) cells[c] = SectorState.BAD
                transportErrors = if (attempt.outcome == ReadOutcome.TRANSPORT) transportErrors + 1 else 0
            }
            lba += count

            if (driver.isClosed) return report(false, cells, bad, badBatches, bytes, startNs, "USB device disconnected")
            if (transportErrors >= MAX_CONSECUTIVE_TRANSPORT_ERRORS) {
                return report(false, cells, bad, badBatches, bytes, startNs, String.format(java.util.Locale.US, "Drive stopped responding near LBA %,d (controller hung — re-plug the drive)", lba))
            }

            val now = System.nanoTime()
            val changed = (firstCell..lastCell).map { cells[it] } != prevStates
            if (changed || lba >= totalBlocks || now - lastEmitNs >= UI_INTERVAL_NS) {
                lastEmitNs = now
                onProgress(
                    ScanSnapshot(
                        cells = cells.toList(),
                        progress = (lba.toDouble() / totalBlocks).toFloat().coerceIn(0f, 1f),
                        currentLba = lba,
                        bytesRead = bytes,
                        speedMbSec = speedMbSec(bytes, now - startNs),
                        badBatches = badBatches,
                        badBlocks = bad.sumOf { it.count.toLong() },
                    ),
                )
            }
        }
        return report(true, cells, bad, badBatches, bytes, startNs)
    }

    private fun locateBadBlocks(lba: Long, count: Int, scratch: ByteArray, isActive: () -> Boolean): List<BadBlockRange> {
        if (count <= FULL_SCAN_SUBDIVISIONS) return listOf(BadBlockRange(lba, count))
        val sub = (count + FULL_SCAN_SUBDIVISIONS - 1) / FULL_SCAN_SUBDIVISIONS
        val found = mutableListOf<BadBlockRange>()
        var off = 0
        while (off < count) {
            val n = minOf(sub, count - off)
            if (!isActive() || driver.isClosed) {
                found += BadBlockRange(lba + off, count - off)
                break
            }
            if (readOnce(lba + off, n, scratch).outcome != ReadOutcome.OK) {
                found += BadBlockRange(lba + off, n)
            }
            off += n
        }
        // A batch failed but every piece read fine on retry -> flag the whole batch (flaky region).
        return found.ifEmpty { listOf(BadBlockRange(lba, count)) }
    }

    /**
     * Rewrites each bad range with zeros (forcing the controller to remap weak pages), then
     * VERIFY + READ it back. DESTRUCTIVE for the data in those ranges.
     */
    fun repair(
        ranges: List<BadBlockRange>,
        isActive: () -> Boolean,
        onProgress: (done: Int, total: Int, lba: Long, speedMbSec: Double) -> Unit,
    ): RepairReport {
        val merged = coalesce(ranges)
        val failed = mutableListOf<BadBlockRange>()
        var repaired = 0
        val maxBlocksPerWrite = (ScsiBotDriver.MAX_TRANSFER_BYTES / safeBlockSize).coerceAtLeast(1)
        val zero = ByteArray(maxBlocksPerWrite * safeBlockSize)
        merged.forEachIndexed { idx, range ->
            if (!isActive()) return RepairReport(false, repaired, failed + merged.drop(idx))
            if (driver.isClosed) return RepairReport(false, repaired, failed + merged.drop(idx), "USB device disconnected")
            val startNs = System.nanoTime()
            var ok = true
            var off = 0
            while (off < range.count && ok) {
                val n = minOf(maxBlocksPerWrite, range.count - off)
                val buf = if (n == maxBlocksPerWrite) zero else ByteArray(n * safeBlockSize)
                val lba = range.lba + off
                val wr = driver.write10(lba, buf, safeBlockSize)
                if (!wr.passed) {
                    val sense = if (wr.cswStatus == 1) driver.requestSense() else null
                    if (sense?.isWriteProtected == true) {
                        return RepairReport(false, repaired, failed + merged.drop(idx), "Drive is write-protected")
                    }
                    ok = false
                    break
                }
                val vr = driver.verify10(lba, n)
                if (!vr.passed) {
                    // Some cheap controllers don't implement VERIFY; fall back to a real read.
                    if (vr.cswStatus == 1) driver.requestSense()
                }
                val rd = driver.readBlocks(lba, n, safeBlockSize)
                if (!rd.passed || rd.data.any { it != 0.toByte() }) {
                    if (rd.cswStatus == 1) driver.requestSense()
                    ok = false
                }
                off += n
            }
            if (ok) repaired++ else failed += range
            onProgress(
                idx + 1,
                merged.size,
                range.lba,
                speedMbSec(range.count.toLong() * safeBlockSize, System.nanoTime() - startNs),
            )
        }
        runCatching { driver.synchronizeCache10() }
        return RepairReport(true, repaired, failed)
    }

    private fun report(
        completed: Boolean,
        cells: List<SectorState>,
        bad: List<BadBlockRange>,
        badBatches: Int,
        bytes: Long,
        startNs: Long,
        reason: String? = null,
    ) = ScanReport(completed, cells.toList(), coalesce(bad), badBatches, bytes, System.nanoTime() - startNs, reason)
}
