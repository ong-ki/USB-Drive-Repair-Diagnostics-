package com.usbrepair.diagnostics.ui.tabs

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.usbrepair.diagnostics.ui.AppTab
import com.usbrepair.diagnostics.ui.BlankCells
import com.usbrepair.diagnostics.ui.UsbRepairActions
import com.usbrepair.diagnostics.ui.UsbRepairUiState
import com.usbrepair.diagnostics.ui.components.ActionButton
import com.usbrepair.diagnostics.ui.components.FunctionLayout
import com.usbrepair.diagnostics.ui.components.OperationPanel
import com.usbrepair.diagnostics.ui.components.PanelStat
import com.usbrepair.diagnostics.ui.components.TabActionArea
import com.usbrepair.diagnostics.ui.components.Tone
import com.usbrepair.diagnostics.ui.components.positionStat
import com.usbrepair.diagnostics.ui.components.speedStat
import com.usbrepair.diagnostics.ui.components.surfaceLegend
import com.usbrepair.diagnostics.ui.owns
import com.usbrepair.diagnostics.usb.RunningMode
import com.usbrepair.diagnostics.usb.ScanMode

/** Read-only surface scan: choose quick or full, watch the map fill, see the verdict. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanTab(state: UsbRepairUiState, actions: UsbRepairActions, onNavigate: (AppTab) -> Unit) {
    val mine = state.owns(RunningMode.SCAN)
    val quick = state.scanMode == ScanMode.QUICK

    FunctionLayout(
        title = "Surface scan",
        controls = {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ScanMode.entries.forEachIndexed { i, mode ->
                    SegmentedButton(
                        selected = state.scanMode == mode,
                        onClick = { actions.onSelectScanMode(mode) },
                        enabled = !state.isRunning,
                        shape = SegmentedButtonDefaults.itemShape(i, ScanMode.entries.size),
                        // Material's default leaves the disabled, unselected label at full strength,
                        // which makes it look selected; dim both labels the same way.
                        colors = SegmentedButtonDefaults.colors(
                            disabledInactiveContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        ),
                    ) {
                        Text(if (mode == ScanMode.QUICK) "Quick scan" else "Full scan", maxLines = 1)
                    }
                }
            }
            Text(
                text = if (quick) {
                    "Read-only. Samples 100 points across the drive in seconds."
                } else {
                    "Read-only. Reads every LBA — most thorough, 10–30 min."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        panel = { modifier ->
            OperationPanel(
                modifier = modifier,
                title = when {
                    !state.isConnected -> "No drive connected"
                    mine -> state.taskTitle
                    else -> "Ready to scan"
                },
                progress = if (mine) state.progress else 0f,
                active = state.runningMode == RunningMode.SCAN,
                flash = state.badSectorFlash,
                stats = listOf(
                    positionStat(state, mine),
                    speedStat(state, mine),
                    PanelStat(
                        label = "Bad",
                        value = if (mine) state.errorCount.toString() else "—",
                        emphasis = if (mine && state.errorCount > 0) Tone.DANGER else null,
                    ),
                ),
                cells = if (mine) state.sectors else BlankCells,
                legend = surfaceLegend(),
                result = if (mine && !state.isRunning) state.lastResult else null,
            )
        },
        action = {
            TabActionArea(state, RunningMode.SCAN, actions, onNavigate, stopLabel = "Stop scan") {
                ActionButton(
                    text = if (quick) "Start quick scan" else "Start full scan",
                    icon = Icons.Rounded.PlayArrow,
                    onClick = actions.onStartScan,
                )
            }
        },
    )
}
