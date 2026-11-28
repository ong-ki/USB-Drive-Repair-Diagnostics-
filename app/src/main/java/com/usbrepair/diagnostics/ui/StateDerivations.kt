package com.usbrepair.diagnostics.ui

import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.SectorState
import java.util.Locale

/** UI-only readings of [UsbRepairUiState], shared by the header, navigation and tabs. */

enum class ConnectionPhase { NO_DEVICE, CONNECTING, CONNECTED, EJECTED, FAILED }

val UsbRepairUiState.connectionPhase: ConnectionPhase
    get() = when {
        activeDrive != null -> ConnectionPhase.CONNECTED
        isEjected -> ConnectionPhase.EJECTED
        taskTitle.startsWith("Probing") -> ConnectionPhase.CONNECTING
        taskTitle == "Connection Failed" -> ConnectionPhase.FAILED
        else -> ConnectionPhase.NO_DEVICE
    }

/** True when the progress fields describe [mode]: it is running now, or it was the last operation. */
fun UsbRepairUiState.owns(mode: RunningMode): Boolean =
    runningMode == mode || (runningMode == RunningMode.IDLE && lastMode == mode)

/** True when the sector map reflects a surface read (scan or repair) rather than a format. */
val UsbRepairUiState.hasSurfaceData: Boolean
    get() = (lastMode == RunningMode.SCAN || lastMode == RunningMode.REPAIR) && scannedCount > 0

val BlankCells: List<SectorState> = List(100) { SectorState.UNSCANNED }

fun RunningMode.verb(): String = when (this) {
    RunningMode.SCAN -> "Scanning"
    RunningMode.REPAIR -> "Repairing"
    RunningMode.FORMAT -> "Formatting"
    RunningMode.IDLE -> "Idle"
}

fun plural(count: Int, noun: String): String = "$count $noun${if (count == 1) "" else "s"}"

/** 15_728_640 → "15.7M" so LBA counters keep a short, fixed width. */
fun compactLba(v: Long): String = when {
    v >= 1_000_000_000L -> String.format(Locale.US, "%.2fG", v / 1e9)
    v >= 1_000_000L -> String.format(Locale.US, "%.1fM", v / 1e6)
    v >= 10_000L -> String.format(Locale.US, "%.0fK", v / 1e3)
    else -> v.toString()
}
